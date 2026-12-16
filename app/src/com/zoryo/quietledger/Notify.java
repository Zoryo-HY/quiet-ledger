package com.zoryo.quietledger;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 通知内容的解析。**这个类不碰 android.***，所以能在电脑上直接跑测试。
 *
 * <p>拆出来是有原因的：账单解析那边有四十多项断言，通知解析这边只有一笔真实数据
 * （0.10 元的农行扣款），两个入口的测试成熟度差得离谱。而通知是主力入口——
 * 这里的正则错一个字符，用户就会少记一个月的账，还看不出来。
 *
 * <p>调用方负责把 StatusBarNotification 拍平成一段文本（{@link Snapshot}），
 * 剩下的判断全在这儿。这样换任何一台手机，逻辑都能在 PC 上复现。
 */
public final class Notify {

    /** 一条通知拍平后的样子：哪个渠道、正文、什么时候到的 */
    public static final class Snapshot {
        public final String channel;
        public final String body;
        public final long postTime;

        public Snapshot(String channel, String body, long postTime) {
            this.channel = channel;
            this.body = body == null ? "" : body;
            this.postTime = postTime;
        }
    }

    /** 解析结论 */
    public static final class Parsed {
        /** 这条通知跟钱有关吗。false 时其余字段都不用看 */
        public boolean hit;
        public int cents;
        public String merchant = "";
        /** 收款、到账、退款——不是花出去的钱 */
        public boolean incoming;
        /** 是退款：钱退回来了，要冲减原来那笔支出，而不是简单丢掉 */
        public boolean refund;
        /** 转账、还款、提现这类资金往来 */
        public boolean transfer;
        /** 按关键词判出来的分类，调用方可以再用「学到的分类」覆盖 */
        public String category = Rules.OTHER;
        /** 不能记账时给人看的原因 */
        public String reason = "";
        public String raw = "";
    }

    /** 金额可能是 1,280.00 这种带千分位的，银行文案尤其常见——不单独处理会把 1,280 读成 280 */
    private static final Pattern P_YUAN = Pattern.compile(
            "([0-9]{1,3}(?:,[0-9]{3})+(?:\\.[0-9]{1,2})?|[0-9]{1,6}(?:\\.[0-9]{1,2})?)\\s*(?:元|块)");
    private static final Pattern P_SYM = Pattern.compile(
            "[¥￥]\\s*([0-9]{1,3}(?:,[0-9]{3})+(?:\\.[0-9]{1,2})?|[0-9]{1,6}(?:\\.[0-9]{1,2})?)");
    private static final Pattern P_TO = Pattern.compile("向(.{1,40}?)(?:付款|转账|支付)");
    private static final Pattern P_SHOP = Pattern.compile("商户(?:名称)?[:：]?\\s*(.{1,24})");
    /** 退款通知的写法是「某某旗舰店 已退款50.00元」，商户名在动词前面，和付款的方向相反 */
    private static final Pattern P_REFUND_SHOP = Pattern.compile("(.{2,20}?)[ \\t]*已?退款");
    /** 银行文案常见：「在XX消费」「收款方：XX」 */
    private static final Pattern P_AT = Pattern.compile("在(.{1,24}?)(?:消费|支付|付款|扣款)");
    private static final Pattern P_PAYEE = Pattern.compile("(?:收款方|对方户名|户名)[:：]?\\s*(.{1,20})");
    /** 余额、尾号这些片段会干扰金额和商户的提取，先剔掉 */
    private static final Pattern P_BAL = Pattern.compile("(?:可用)?余额[:：]?\\s*[¥￥]?\\s*[0-9,]+(?:\\.[0-9]{1,2})?\\s*元?");
    private static final Pattern P_TAIL = Pattern.compile("(?:尾号|卡号|账号)\\s*[0-9*]{3,}");
    /**
     * 通知聚合的前缀。小米、OPPO 这些系统会把同一 App 的多条通知折叠成一条摘要，
     * 正文变成「[2条]微信支付: 已支付¥299.50」。这个方括号不影响金额，但会混进商户名，
     * 所以在解析之前统一剥掉。{@code MULTILINE} 是必要的——聚合标签可能出现在第二行。
     */
    private static final Pattern P_GROUP = Pattern.compile("^\\[\\s*\\d+\\s*条\\s*\\]\\s*", Pattern.MULTILINE);

    /**
     * 收款类的词。这里刻意不收裸的「收款」——付款回执里常写「收款方：某某店」，
     * 一收就会把花出去的钱当成收进来的钱，直接不记账。
     */
    static final String[] INCOMING = {"收款成功", "已收款", "收到", "到账", "入账", "退款", "退回", "已收钱", "收钱"};
    static final String[] TRANSFER = {"转账", "红包", "还款", "提现", "充值到", "零钱通", "余额宝", "亲属卡"};
    /** 兜底判据：正文里出现这些词，才认为这条通知跟钱有关，聊天消息不会进自检日志 */
    static final String[] PAY_HINT = {"支付", "付款", "消费", "扣款", "已扣", "转账", "收款", "到账", "入账", "账单", "退款", "退回"};
    /**
     * 跟钱沾边但不是花出去的钱：理财收益、积分、额度提醒。
     * 这类文案里也有「0.12元」，不过滤就会被记成一笔支出。
     */
    static final String[] NOT_SPEND = {"收益", "利息", "积分", "额度", "提额", "优惠券", "立减", "签到", "理财"};
    /** 真的花出去了的动作。用来把「余额宝收益」和「余额宝消费」区分开——两者的关键词都命中「余额宝」 */
    static final String[] SPEND_ACTION = {"消费", "付款", "扣款", "已支付"};
    /** 退款类。这类不是「又收到一笔钱」，是把原来的支出退回来，要单独记一笔负数 */
    static final String[] REFUND = {"退款", "退回", "已退"};

    /**
     * 营销 / 红包广告的特征。这类通知金额「看着像」，但从来不是一笔真实交易：
     * 「你有淘宝闪购满35减12元红包今晚失效」曾被当成「资金往来 12.00」记进账单。
     * 挡在解析最前面，比在词表里逐个堵漏可靠。
     */
    static final Pattern P_AD = Pattern.compile(
            "满\\s*\\d+(\\.\\d+)?\\s*(元)?\\s*(减|立减)"
                    + "|\\d+(\\.\\d+)?\\s*元红包"
                    + "|红包[^，。；]{0,12}(失效|过期|可用|领取|限时|抢|活动|闪购|券|雨)");

    private Notify() {
    }

    public static String channelOf(String pkg) {
        if (pkg == null) return null;
        if ("com.tencent.mm".equals(pkg)) return "微信";
        if ("com.eg.android.AlipayGphone".equals(pkg)) return "支付宝";
        if ("com.unionpay".equals(pkg)) return "云闪付";
        if (pkg.contains("bank")) return "银行";
        return null;
    }

    public static Parsed parse(Snapshot s) {
        Parsed p = new Parsed();
        String body = s.body.trim();
        p.raw = body;
        if (body.isEmpty()) return p;

        // 先剥掉聚合摘要的前缀，再进正题：「[2条]微信支付: 已支付¥299.50」
        body = P_GROUP.matcher(body).replaceAll("").trim();
        if (body.isEmpty()) return p;

        // 营销广告挡在最前面：它们金额和词表都能骗过解析，但从来不是一笔真交易
        if (P_AD.matcher(body).find()) {
            p.reason = "营销/红包广告，不算账";
            return p;
        }

        // 银行推送里「余额」「尾号」会抢走金额和商户，先洗一遍再解析
        String text = "银行".equals(s.channel) ? cleanBank(body) : body;

        p.cents = amountCents(text);
        p.incoming = containsAny(body, INCOMING);
        // 微信的聊天消息也从 com.tencent.mm 来，这里必须先挡掉，否则自检日志会被聊天刷满
        if (p.cents <= 0 && !p.incoming && !containsAny(body, PAY_HINT)) {
            p.reason = "没读到金额，也不像支付文案";
            return p;
        }
        // 「余额宝昨日收益 0.12 元」这类不是消费，但它金额正、也在支付宝里，不挡就会被记成支出
        if (containsAny(body, NOT_SPEND) && !containsAny(body, SPEND_ACTION)) {
            p.reason = "收益/额度类，不算支出";
            return p;
        }

        p.hit = true;
        p.refund = p.incoming && containsAny(body, REFUND);
        p.transfer = containsAny(body, TRANSFER);
        p.merchant = merchantOf(text, s.channel);
        p.category = p.transfer ? Rules.TRANSFER : Rules.classify(p.merchant, s.channel);

        if (p.incoming) {
            p.reason = "收款/退款，不算支出";
        } else if (p.cents <= 0) {
            p.reason = "没读到金额";
        }
        return p;
    }

    /**
     * 指纹的时间桶宽度。系统把同一条通知重复投递，间隔都在几秒内；90 秒足够宽。
     *
     * <p>为什么指纹里必须带时间：微信「已支付¥4.00」这条通知，正文是固定的，
     * 不含时间也不含单号。如果指纹只算「渠道+金额+正文」，那么今天付一次 4 元、
     * 明天再付一次 4 元，两笔的指纹一模一样，第二笔会被当成「重复投递」永久丢掉。
     * 小额高频（地铁 3 元、便利店 4 元、豆浆 2 元）会成片丢账，而且账面上看不出异常。
     */
    public static final long DEDUP_BUCKET_MS = 90000L;

    /**
     * 内容指纹，只用来识别「同一条通知被重复投递」这一种情况。
     *
     * <p>注意它不能用来判「是不是同一笔交易」——两杯同样的咖啡，指纹就是一样的，
     * 那种情况交给 Ledger.add() 里的时间窗去标「疑似重复」，不在这里丢数据。
     * 所以指纹里必须带上时间桶：同桶内重投才算同一条。
     */
    public static String fingerprint(String channel, int cents, String body) {
        return fingerprint(channel, cents, body, System.currentTimeMillis());
    }

    /**
     * @param ts 通知的投递时间，用来算时间桶。同一个 90 秒桶内重投 → 指纹相同 → 挡住；
     *           跨桶就是另一笔账，正常入库。
     */
    public static String fingerprint(String channel, int cents, String body, long ts) {
        long bucket = ts <= 0 ? 0 : ts / DEDUP_BUCKET_MS;
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            md.update((channel + "|" + cents + "|" + body + "|" + bucket).getBytes("UTF-8"));
            byte[] h = md.digest();
            StringBuilder sb = new StringBuilder(24);
            for (int i = 0; i < 12; i++) {
                sb.append(Character.forDigit((h[i] >> 4) & 0xF, 16));
                sb.append(Character.forDigit(h[i] & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------- 下面都是纯函数 ----------------

    static int amountCents(String body) {
        Matcher m = P_YUAN.matcher(body);
        if (!m.find()) {
            m = P_SYM.matcher(body);
            if (!m.find()) return 0;
        }
        try {
            return (int) Math.round(Double.parseDouble(m.group(1).replace(",", "")) * 100);
        } catch (Exception e) {
            return 0;
        }
    }

    static String merchantOf(String body, String channel) {
        Matcher m = P_TO.matcher(body);
        if (m.find()) return clean(m.group(1));

        m = P_SHOP.matcher(body);
        if (m.find()) return clean(m.group(1));

        m = P_REFUND_SHOP.matcher(body);
        if (m.find()) {
            String s = clean(m.group(1));
            if (s.length() >= 2) return s;
        }

        m = P_AT.matcher(body);
        if (m.find()) {
            String s = clean(m.group(1));
            if (s.length() >= 2) return s;
        }

        m = P_PAYEE.matcher(body);
        if (m.find()) {
            String s = clean(m.group(1));
            if (s.length() >= 2) return s;
        }

        // 退一步：取最长的一段不含数字的中文，通常是商户名
        String best = null;
        List<String> junk = new ArrayList<>();
        junk.add("支付");
        junk.add("付款");
        junk.add("成功");
        junk.add("通知");
        junk.add("凭证");
        junk.add("账单");
        for (String line : body.split("\\n")) {
            String s = line.trim();
            if (s.length() < 2 || s.length() > 20) continue;
            if (s.matches(".*[0-9].*")) continue;
            boolean skip = false;
            for (String j : junk) {
                if (s.contains(j)) {
                    skip = true;
                    break;
                }
            }
            if (skip) continue;
            if (best == null || s.length() > best.length()) best = s;
        }
        if (best != null) return clean(best);
        return "银行".equals(channel) ? "银行卡消费" : channel + "支付";
    }

    /** 银行的动账推送：去掉余额、尾号、人民币这些噪声，只留「什么时间、什么地方、花了多少」 */
    static String cleanBank(String s) {
        String r = P_BAL.matcher(s).replaceAll(" ");
        r = P_TAIL.matcher(r).replaceAll(" ");
        r = r.replace("人民币", " ").replace("RMB", " ");
        r = r.replaceAll("[ \\t]{2,}", " ").replaceAll("\\n{2,}", "\n");
        return r.trim();
    }

    static String clean(String s) {
        if (s == null) return "";
        String r = s.trim().replaceAll("[,，。.、:：\\s]+$", "");
        if (r.length() > 20) r = r.substring(0, 20);
        return r;
    }

    static boolean containsAny(String s, String[] keys) {
        for (String k : keys) {
            if (s.contains(k)) return true;
        }
        return false;
    }
}