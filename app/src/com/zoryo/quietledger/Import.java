package com.zoryo.quietledger;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 把微信、支付宝导出的账单 CSV 读进来。
 *
 * <p>通知只能记「从今往后」的账，装 App 之前的那些是空着的。账单能把这段补回来——
 * 但账单里一个付款可能被记成好几行（退款、拆分、优惠），所以这里的重点是<b>别把同一笔钱记两遍</b>。
 *
 * <p>三步：解析（只认得出格式、不碰数据库）→ 对账（拿订单号和金额时间去库里比）→ 落库。
 * 中间那步的结果要先给用户看，点确认才写。
 */
public final class Import {

    public static final String FMT_WECHAT = "微信支付账单";
    public static final String FMT_ALIPAY = "支付宝账单";
    public static final String FMT_UNKNOWN = "认不出来的文件";

    /** 一条账单记录 */
    public static final class Item {
        public long ts;
        public int cents;
        public String merchant = "";
        public String goods = "";
        public String category = Rules.OTHER;
        public String channel = "";
        public String orderNo = "";
        /** 0 支出，1 收入，2 不计收支 */
        public int dir;
        /** 是退款：账单里记成「收入」，但它要冲减原支出，不能当收入丢掉 */
        public boolean refund;
        /** 0 待新增，1 库里已有同一笔（只补来源），2 疑似重复仍会导入，3 不收这种 */
        public int state;
        /** 给人看的说明 */
        public String why = "";
        /** 库里已存在时对应的 id */
        public long existId;
        /**
         * 这个 existId 是不是**唯一**能对上的。
         *
         * <p>合并（state=1）只需要「像」，但回填商户名需要「确定」：
         * 同一小时里两笔一样的钱、两家不同的店，合并时挑最近那笔没关系（账没多没少），
         * 但拿账单的「瑞幸」去改那笔「隔壁便利店」就是错的。所以只有订单号命中、
         * 或同窗口候选恰好一笔时，才允许回填。
         */
        public boolean existCertain;
        /**
         * 回填预览：「微信支付 → 瑞幸咖啡」。只有确定要改时才填，导入确认页据此列明细。
         * 预览和真正写库用的是同一套规则（{@link #needBackfill}），预览说会改就一定会改。
         */
        public String fillFrom = "";
        public String fillTo = "";
        /** 分类会不会跟着变，同样只在确定时填 */
        public String catFrom = "";
        public String catTo = "";

        /** 这一笔凭什么认为能对上：给预览显示「订单号」或「金额+时间唯一」 */
        public String certBy = "";

        /** 这一笔身上有没有可展示的补全 */
        public boolean hasFill() {
            return !fillTo.isEmpty() || !catTo.isEmpty();
        }
    }

    public static final class Result {
        public String format = FMT_UNKNOWN;
        public String encoding = "UTF-8";
        /** 文件是从压缩包里拆出来的（邮箱收到的账单都是打包的） */
        public boolean fromZip;
        public int rows;          // 有效数据行
        public int expense;
        public int income;
        public int neutral;
        public int willAdd;
        public int willMerge;
        public int suspect;
        /** 退款笔数：不新增消费，只冲减 */
        public int refund;
        public int badAmount;
        public int badTime;
        /** 这次回填了多少笔的商户名（都是原来只写着「微信支付」的那种） */
        public int backfilled;
        /** 这次顺手补了多少笔的分类（其他 → 具体类目）。和商户名分开数，免得混在一起说不清 */
        public int catFilled;
        public long fromTs, toTs;
        public final List<Item> items = new ArrayList<>();
        public String error;

        /** 这次核对的是哪家：微信 / 支付宝，写进核对记录用 */
        public String source() {
            if (FMT_WECHAT.equals(format)) return "微信";
            if (FMT_ALIPAY.equals(format)) return "支付宝";
            return "未知来源";
        }

        /** 只留需要用户做决定的：会新增的、会合并的 */
        public List<Item> changers() {
            List<Item> out = new ArrayList<>();
            for (Item it : items) {
                if (it.state == 0 || it.state == 2 || it.state == 1) out.add(it);
            }
            return out;
        }

        /** 只列「会被补字段」的那几笔，导入确认页的明细就取自这里 */
        public List<Item> fills() {
            List<Item> out = new ArrayList<>();
            for (Item it : items) {
                if (it.state == 1 && it.hasFill()) out.add(it);
            }
            return out;
        }
    }

    private Import() {
    }

    // ---------------- 第一步：解析 ----------------

    public static Result parse(byte[] raw) {
        Result r = new Result();
        if (raw == null || raw.length == 0) {
            r.error = "文件是空的";
            return r;
        }
        List<List<String>> rows = loadRows(raw, r);
        if (rows == null || rows.isEmpty()) {
            if (r.error == null) r.error = "文件里没有内容";
            return r;
        }

        // 找表头：账单前面有十几行说明文字，真正的表头是同时含「交易」和「金额」的那一行
        int headIdx = -1;
        for (int i = 0; i < Math.min(rows.size(), 60); i++) {
            List<String> row = rows.get(i);
            String joined = join(row);
            if (joined.contains("金额") && (joined.contains("交易时间") || joined.contains("交易创建时间")
                    || joined.contains("付款时间") || joined.contains("交易号"))) {
                headIdx = i;
                break;
            }
        }
        if (headIdx < 0) {
            r.error = "没找到账单表头。微信在「钱包 → 账单 → 右上角··· → 下载账单 → 用于个人对账」，选 Excel；"
                    + "支付宝在网页版「交易记录 → 下载」";
            return r;
        }

        List<String> head = rows.get(headIdx);
        r.format = detect(head);

        int cTime = firstOf(head, "交易时间", "交易创建时间");
        int cPay = indexOf(head, "付款时间");
        int cPeer = indexOf(head, "交易对方");
        int cGoods = firstOf(head, "商品名称", "商品");
        int cDir = indexOf(head, "收/支");
        int cAmt = startsWith(head, "金额");
        int cOrder = firstOf(head, "交易单号", "交易号");

        if (cTime < 0 || cAmt < 0) {
            r.error = "账单缺了时间或金额列，这个版本可能改了格式";
            return r;
        }

        SimpleDateFormat[] fmts = {
                new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA),
                new SimpleDateFormat("yyyy/MM/dd HH:mm:ss", Locale.CHINA),
                new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA),
        };

        r.fromTs = Long.MAX_VALUE;
        r.toTs = 0;

        for (int i = headIdx + 1; i < rows.size(); i++) {
            List<String> row = rows.get(i);
            if (row.size() <= Math.max(cTime, cAmt)) continue;
            String timeRaw = cell(row, cTime);
            if (timeRaw.isEmpty()) continue;

            Item it = new Item();
            it.ts = parseTime(fmts, timeRaw);
            if (it.ts <= 0) {
                // 微信账单结尾有一行「共 x 笔」之类的统计，解析不了很正常，不算错
                if (looksLikeData(timeRaw)) r.badTime++;
                continue;
            }
            String amtRaw = cell(row, cAmt);
            it.cents = parseCents(amtRaw);
            if (it.cents <= 0) {
                r.badAmount++;
                continue;
            }

            it.merchant = cell(row, cPeer);
            it.goods = cell(row, cGoods);
            if (it.merchant.isEmpty()) it.merchant = it.goods;
            if (it.merchant.isEmpty()) it.merchant = "未识别商户";
            it.orderNo = cell(row, cOrder);
            it.dir = dirOf(cell(row, cDir));
            // 支付宝把退款单列成「类型=退款」，微信则记成「收/支=收入」、商品或备注里写退款。
            // 两种都是「收入行 + 带退款字样」，所以用这个组合去认，不额外依赖列位置
            it.refund = it.dir == 1 && (join(row).contains("退款") || join(row).contains("退回"));

            // 支付宝的付款时间为空时说明这单没真正付出去，用创建时间兜底
            if (cPay >= 0) {
                long paid = parseTime(fmts, cell(row, cPay));
                if (paid > 0) it.ts = paid;
            }

            String cat = Rules.classify(it.merchant, r.format);
            if (Rules.OTHER.equals(cat) && !it.goods.isEmpty()) cat = Rules.classify(it.goods, r.format);
            it.category = cat;
            it.channel = FMT_WECHAT.equals(r.format) ? "微信" : "支付宝";

            r.rows++;
            if (it.dir == 0) r.expense++;
            else if (it.dir == 1) r.income++;
            else r.neutral++;

            if (it.ts < r.fromTs) r.fromTs = it.ts;
            if (it.ts > r.toTs) r.toTs = it.ts;
            r.items.add(it);
        }

        if (r.items.isEmpty()) {
            r.error = "表头认出来了，但一行数据也没读出来";
        }
        return r;
    }

    /** 第二步：和库里已有的账对一遍 */
    public static void match(Ledger db, Result r) {
        if (r == null || r.items.isEmpty()) return;
        for (Item it : r.items) {
            if (it.refund) {
                // 退款：不新增一笔消费，而是给原账记一笔负数。找原单只是为了让详情页能说清「退的是哪一笔」
                it.existId = db.findRefundTarget(it.cents, it.merchant, it.ts);
                it.state = 0;
                it.why = it.existId > 0 ? "退款，冲减原来的支出" : "退款，没找到原单，直接冲减当月";
                r.refund++;
                r.willAdd++;
                continue;
            }
            if (it.dir != 0) {
                it.state = 3;
                it.why = it.dir == 1 ? "收入，不收" : "不计收支（转账/还款等），不收";
                continue;
            }
            // L1：订单号是硬证据，同一个订单号导过就是导过
            long byOrder = db.idByOrderNo(it.orderNo);
            if (byOrder > 0) {
                it.state = 1;
                it.existId = byOrder;
                it.existCertain = true;          // 订单号唯一，回填商户名不需要再犹豫
                it.why = "这笔已经在了（订单号对得上）";
                it.certBy = "订单号";
                preview(db, it);
                r.willMerge++;
                continue;
            }
            // L2：金额相同、时间在 5 分钟内。这时候还要看两家店对不对得上——
            // 同一个 5 分钟里，18 块的奶茶和 18 块的打车完全可能是两笔。
            long near = db.idNear(it.cents, it.ts - 5 * 60 * 1000L, it.ts + 5 * 60 * 1000L);
            if (near > 0 && sameMerchant(db.merchantById(near), it.merchant)) {
                it.state = 1;
                it.existId = near;
                // 合并可以「像」，回填必须「确定」：这一窗口里如果不止一笔，就不许改名字
                it.existCertain = db.idNearCount(it.cents,
                        it.ts - 5 * 60 * 1000L, it.ts + 5 * 60 * 1000L) == 1;
                it.why = "库里已经有一笔金额时间都对得上的";
                it.certBy = "金额+时间（同窗口唯一）";
                preview(db, it);
                r.willMerge++;
                continue;
            }
            // L3：金额相同、前后半天内，可能是同一笔但时间差得多（通知延迟、跨零点），
            // 也可能是完全不同的两笔。不替用户决定，导进去并标成「疑似重复」，界面上能看见
            long sameDay = db.idNear(it.cents, it.ts - 12 * 3600 * 1000L, it.ts + 12 * 3600 * 1000L);
            if (sameDay > 0) {
                it.state = 2;
                it.why = "同一天有一样的金额，先导进来并标成疑似重复";
                r.suspect++;
                r.willAdd++;
                continue;
            }
            it.state = 0;
            r.willAdd++;
        }
    }

    /**
     * 算一遍「这笔会被补成什么」，只往 Item 上写预览，不动数据库。
     *
     * <p>和 {@link #commit} 用的是同一对规则函数，所以预览说会改、提交后就一定改，
     * 不会出现「预览说补了、实际没补」的错位。
     */
    private static void preview(Ledger db, Item it) {
        if (!it.existCertain) return;
        Ledger.Row cur = db.row(it.existId);
        if (cur == null) return;

        // 硬性排除：这笔已经被**另一个**账单订单号认领过，说明它对上的是另一份账单。
        // 再拿这份的商户名去改，等于用后面的账改前面的账。
        java.util.List<String> claimed = db.orderNosOf(it.existId);
        if (!claimed.isEmpty() && (it.orderNo == null || !claimed.contains(it.orderNo))) return;

        if (needBackfill(cur.merchant, cur.merchantSrc, it.merchant)) {
            it.fillFrom = cur.merchant == null ? "" : cur.merchant;
            it.fillTo = it.merchant.trim();
        }
        if (needCategoryBackfill(cur.category, cur.categorySrc, it.category)) {
            it.catFrom = cur.category;
            it.catTo = it.category.trim();
        }
    }

    /**
     * 库里那笔和账单这条是不是同一家店。
     *
     * <p>不能一刀切要求商户相同：通知侧取到的商户名经常是「微信支付」「银行卡消费」
     * 这种毫无信息量的词，跟账单里的「星巴克」永远对不上，严格比较会让 L2 几乎不命中，
     * 全部滑到「疑似重复」。所以只在两边都有实义商户名时才认这个条件。
     */
    public static boolean sameMerchant(String a, String b) {
        String x = a == null ? "" : a.trim();
        String y = b == null ? "" : b.trim();
        if (x.isEmpty() || y.isEmpty()) return true;
        if (weakMerchant(x) || weakMerchant(y)) return true;
        return x.contains(y) || y.contains(x);
    }

    /** 这个名字有信息量吗。「微信支付」「云闪付」以及两三个字的短名，都当作没法比 */
    static boolean weakMerchant(String s) {
        if (s == null || s.trim().isEmpty()) return true;
        if (s.length() <= 3) return true;
        return s.contains("支付") || s.contains("银行卡") || s.contains("消费")
                || s.contains("转账") || s.contains("微信") || s.contains("支付宝") || s.contains("云闪付");
    }

    /**
     * 要不要用账单里的商户名补这一笔。
     *
     * <p>这条规则是 v1.8.3 的核心，所以单独拎出来做成纯函数——它能被桌面测试直接覆盖，
     * 不用起 SQLite。所有「该不该覆盖」的判断只有这一份，{@link Ledger#backfillFromBill} 也调它。
     *
     * @param cur     库里现在的商户名
     * @param src     现在名字的来历（0 自动解析、1 账单回填、2 用户手改）
     * @param bill    账单给的名字
     */
    public static boolean needBackfill(String cur, int src, String bill) {
        if (src == 2) return false;                                  // 人写的，机器不动
        String next = bill == null ? "" : bill.trim();
        String now = cur == null ? "" : cur.trim();
        if (next.equals(now)) return false;                           // 没变化＝不写，幂等

        // 光看「是不是未知」不够：账单里也有「财付通-某某」这种看着像名字、其实没信息量的。
        // 换成更没用的名字，比不改更糟，所以要求新名字真的比旧名字更可靠。
        int nq = Rules.merchantQuality(next);
        if (nq < Rules.Q_OK) return false;
        int cq = Rules.merchantQuality(now);
        if (nq > cq) return true;
        // 同等级时只允许一种情况：上次也是账单补的（src=1），而且**两家名是同一家**。
        // 「瑞幸」→「瑞幸咖啡(焦作店)」这种更完整的写法可以更新；
        // 但「瑞幸咖啡」→「星巴克」绝对不行——那不是更新，是把一笔账改成另一家店。
        return src == 1 && nq == cq && sameShop(now, next);
    }

    /**
     * 两个名字是不是同一家的不同写法。只用于「同等级要不要更新」这一个判断。
     *
     * <p>只看包含关系，不看长度：`瑞幸` 和 `瑞幸咖啡(焦作店)` 归一后互相包含，是同一家；
     * `京东` 和 `淘宝` 谁都不包含谁，不是同一家。
     */
    static boolean sameShop(String a, String b) {
        String x = Rules.brandOf(a);
        String y = Rules.brandOf(b);
        if (x.isEmpty() || y.isEmpty()) return false;
        return x.equals(y) || x.contains(y) || y.contains(x);
    }

    /**
     * 要不要用账单里的分类补这一笔。
     *
     * <p>和商户名分开判断：只改商户名不代表用户确认了分类，反之亦然。
     * 分类只认一种升级——从「其他」变成具体类目。具体→其他（信息变少）、
     * 具体→具体（两个都对，没必要动）都不碰。
     */
    public static boolean needCategoryBackfill(String cur, int src, String bill) {
        if (src == 2) return false;                                  // 人选的，机器不动
        String next = bill == null ? "" : bill.trim();
        if (next.isEmpty()) return false;
        if (Rules.TRANSFER.equals(next)) return false;                // 账单不会知道这是资金往来
        String now = cur == null ? "" : cur.trim();
        if (next.equals(now)) return false;
        return Rules.OTHER.equals(now) && !Rules.OTHER.equals(next);
    }

    /** 第三步：按用户确认的结果写库 */
    public static int commit(Ledger db, Result r, int batchId) {
        if (r == null) return 0;
        int n = 0;
        for (Item it : r.items) {
            if (it.state == 1) {
                // 已经有的那笔，补一条来源，让它知道「账单也确认过」
                if (it.orderNo != null && !it.orderNo.isEmpty()) {
                    db.markSeenInBill(it.existId, it.orderNo, batchId, it.ts);
                }
                // 顺带把商户名/分类补全：通知只留了「微信支付」，账单里才有「瑞幸咖啡」。
                // 只有证据确定（订单号命中，或同窗口唯一候选）才动，宁少不补错。
                if (it.existCertain && it.hasFill() && db.backfillFromBill(it.existId, it.merchant, it.category)) {
                    if (!it.fillTo.isEmpty()) r.backfilled++;
                    if (!it.catTo.isEmpty()) r.catFilled++;
                }
                continue;
            }
            if (it.state != 0 && it.state != 2) continue;
            if (it.refund) {
                // 归到原账的分类，这样分类排行里能看见「吃饭」被退回去一部分
                String cat = it.category;
                if (it.existId > 0) {
                    Ledger.Row orig = db.row(it.existId);
                    if (orig != null && orig.category != null && !orig.category.isEmpty()) cat = orig.category;
                }
                if (db.addRefund(it.ts, it.cents, it.channel, it.merchant, cat, it.existId) > 0) n++;
                continue;
            }
            long id = db.addImported(it.ts, it.cents, it.channel, it.merchant, it.category,
                    it.dir == 0 ? 0 : 1, it.state == 2, it.orderNo, batchId);
            if (id > 0) n++;
        }
        // 账单里带商户名，是给「待关联」的退款补证据的最好时机
        if (n > 0) db.relinkRefunds();
        return n;
    }

    // ---------------- 细节 ----------------

    /**
     * 拿到「行 × 列」的文本。微信「用于个人对账」给的是 xlsx，支付宝给的是 csv，
     * 两家都装在带密码的 zip 里发到邮箱——用户在手机上解压出来的那一个才有用。
     */
    private static List<List<String>> loadRows(byte[] raw, Result r) {
        if (raw.length > 4 && raw[0] == '%' && raw[1] == 'P' && raw[2] == 'D' && raw[3] == 'F') {
            r.error = "这是 PDF。PDF 里那些字是按坐标散落的排版碎片，抽出来行列全乱——"
                    + "金额和商户只要错位一格，记进去的就是别人的账。\n\n"
                    + "要往里补账，请在微信「钱包 → 账单 → 右上角··· → 下载账单 → 用于个人对账」"
                    + "选 Excel，或者支付宝网页版「交易记录 → 下载」拿 CSV。"
                    + "这两个都是给对账用的结构化文件，PDF 那份是盖章的证明材料，用途不一样。";
            return null;
        }
        if (Xlsx.looksLikeZip(raw)) {
            r.fromZip = true;
            try {
                List<List<String>> rows = Xlsx.read(raw);
                r.encoding = "Excel";
                return rows;
            } catch (Exception xlsxFail) {
                // 不是 xlsx，那就看看压缩包里是不是装着 csv（未加密的包能直接拆）
                byte[] csv = null;
                for (String name : Xlsx.entries(raw)) {
                    if (name.toLowerCase().endsWith(".csv")) {
                        try {
                            csv = Xlsx.entryBytes(raw, name);
                        } catch (Exception ignored) {
                        }
                        if (csv != null) break;
                    }
                }
                if (csv == null) {
                    r.error = "这个压缩包打不开。微信发来的是带解压码的 zip，"
                            + "先用微信消息里那串 6 位数字解压，再把里面的 Excel 或 CSV 选进来。";
                    return null;
                }
                return rowsFromText(csv, r);
            }
        }
        return rowsFromText(raw, r);
    }

    private static List<List<String>> rowsFromText(byte[] raw, Result r) {
        String text;
        try {
            text = decodeStrict(raw, "UTF-8");
            if (r.encoding == null) r.encoding = "UTF-8";
        } catch (CharacterCodingException e) {
            try {
                text = decodeStrict(raw, "GBK");
                r.encoding = "GBK";
            } catch (CharacterCodingException e2) {
                r.error = "这个文件的编码认不出来，可能不是账单";
                return null;
            }
        }
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        return split(text);
    }

    private static String decodeStrict(byte[] raw, String charset) throws CharacterCodingException {
        Charset cs = Charset.forName(charset);
        return cs.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(raw))
                .toString();
    }

    private static String detect(List<String> head) {
        String h = join(head);
        if (h.contains("交易单号") || h.contains("商户单号")) return FMT_WECHAT;
        if (h.contains("交易号") || h.contains("商家订单号")) return FMT_ALIPAY;
        return FMT_UNKNOWN;
    }

    private static String join(List<String> row) {
        StringBuilder sb = new StringBuilder();
        for (String s : row) sb.append(s).append(' ');
        return sb.toString();
    }

    private static String cell(List<String> row, int idx) {
        if (idx < 0 || idx >= row.size()) return "";
        String s = row.get(idx);
        if (s == null) return "";
        s = s.trim();
        if (s.equals("/") || s.equals("\\") || s.equals("-")) return "";
        return s;
    }

    private static int indexOf(List<String> head, String name) {
        for (int i = 0; i < head.size(); i++) {
            if (head.get(i) != null && head.get(i).trim().equals(name)) return i;
        }
        return -1;
    }

    private static int startsWith(List<String> head, String name) {
        for (int i = 0; i < head.size(); i++) {
            if (head.get(i) != null && head.get(i).trim().startsWith(name)) return i;
        }
        return -1;
    }

    private static int firstOf(List<String> head, String a, String b) {
        int i = indexOf(head, a);
        return i >= 0 ? i : indexOf(head, b);
    }

    private static int dirOf(String s) {
        if (s.isEmpty()) return 2;
        if (s.contains("支出")) return 0;
        if (s.contains("收入")) return 1;
        return 2;
    }

    private static long parseTime(SimpleDateFormat[] fmts, String s) {
        if (s == null) return 0;
        s = s.trim();
        if (s.isEmpty()) return 0;
        for (SimpleDateFormat f : fmts) {
            try {
                Date d = f.parse(s);
                if (d != null) return d.getTime();
            } catch (Exception ignored) {
            }
        }
        // Excel 把日期存成数字（1900-01-01 起的第几天）。账单里时间一般是文本，
        // 但用户拿 Excel 另存过一次就可能变成数字，认不出来会整表丢行，所以兜一层。
        if (s.matches("\\d{5}(\\.\\d+)?")) {
            try {
                double v = Double.parseDouble(s);
                if (v > 20000 && v < 80000) {
                    long ms = Math.round((v - 25569.0) * 86400000.0);
                    return ms - java.util.TimeZone.getDefault().getOffset(ms);
                }
            } catch (Exception ignored) {
            }
        }
        return 0;
    }

    private static boolean looksLikeData(String s) {
        return s.length() >= 4 && Character.isDigit(s.charAt(0));
    }

    /** 金额可能带 ¥、￥、千分位逗号，也可能是负数；返回分 */
    static int parseCents(String s) {
        if (s == null) return 0;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9' || c == '.' || c == '-') sb.append(c);
        }
        if (sb.length() == 0) return 0;
        try {
            BigDecimal bd = new BigDecimal(sb.toString());
            if (bd.signum() < 0) bd = bd.negate();
            return bd.multiply(BigDecimal.valueOf(100)).setScale(0, BigDecimal.ROUND_HALF_UP).intValue();
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * CSV 拆行。备注里会有逗号和换行，所以不能按行简单切。
     */
    static List<List<String>> split(String text) {
        List<List<String>> out = new ArrayList<>();
        List<String> cur = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        sb.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    sb.append(c);
                }
            } else {
                if (c == '"') {
                    quoted = true;
                } else if (c == ',') {
                    cur.add(sb.toString());
                    sb.setLength(0);
                } else if (c == '\n') {
                    cur.add(sb.toString());
                    sb.setLength(0);
                    out.add(cur);
                    cur = new ArrayList<>();
                } else if (c == '\r') {
                    // 忽略，等 \n
                } else {
                    sb.append(c);
                }
            }
        }
        if (sb.length() > 0 || !cur.isEmpty()) {
            cur.add(sb.toString());
            out.add(cur);
        }
        return out;
    }
}