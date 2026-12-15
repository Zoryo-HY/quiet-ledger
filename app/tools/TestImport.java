import com.zoryo.quietledger.Import;
import com.zoryo.quietledger.Rules;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;

/**
 * 桌面端的解析自测。App 跑在手机上、adb 又连不上，
 * 但账单解析是纯字符串处理，<b>不依赖 android.*</b>，所以可以直接用 javac 跑一遍。
 * 归类和金额算错比崩溃更麻烦——崩了看得见，算错了要好几个月后翻账才发觉。
 */
public class TestImport {

    public static void main(String[] args) throws Exception {
        int fail = 0;
        fail += checkWechat();
        fail += checkAlipay("UTF-8", StandardCharsets.UTF_8);
        fail += checkAlipay("GBK", Charset.forName("GBK"));
        fail += checkXlsx();
        fail += checkZipCsv();
        fail += checkSameMerchant();
        fail += checkBrandOf();
        fail += checkUnknownMerchant();
        fail += checkBackfillRule();
        fail += checkMerchantQuality();
        fail += checkCategoryRule();
        System.out.println(fail == 0 ? "\nALL PASS" : "\n" + fail + " FAILED");
        if (fail > 0) System.exit(1);
    }

    /** L2 的商户条件：只有两边都有实义名字时才生效，通知侧那种「微信支付」不当证据 */
    private static int checkSameMerchant() {
        System.out.println("=== 商户比较（L2 去重条件）===");
        int fail = 0;
        fail += expect("两边同名", true, Import.sameMerchant("星巴克", "星巴克"));
        fail += expect("账单名更长", true, Import.sameMerchant("瑞幸", "瑞幸咖啡(焦作店)"));
        fail += expect("根本是两家", false, Import.sameMerchant("星巴克咖啡", "瑞幸咖啡店"));
        fail += expect("通知侧无信息量", true, Import.sameMerchant("微信支付", "星巴克"));
        fail += expect("银行兜底名", true, Import.sameMerchant("银行卡消费", "某某超市"));
        fail += expect("空的那边不比", true, Import.sameMerchant("", "某某超市"));
        fail += expect("短名不比", true, Import.sameMerchant("星巴克", "肯德基"));
        return fail;
    }

    /** 商户归一：门店信息该砍，品牌该留，跨类目的一句话不能合并 */
    private static int checkBrandOf() {
        System.out.println("=== 商户归一（小额高频的分组）===");
        int fail = 0;
        fail += expect("门店括号砍掉", "星巴克", Rules.brandOf("星巴克(万达店)"));
        fail += expect("中文括号也砍", "瑞幸咖啡", Rules.brandOf("瑞幸咖啡（郑州二七店）"));
        fail += expect("公司后缀砍掉", "某某商贸", Rules.brandOf("某某商贸有限公司"));
        fail += expect("横杠不动", "京东-自营", Rules.brandOf("京东-自营"));
        fail += expect("没括号原样返回", "沙县小吃", Rules.brandOf("沙县小吃"));
        fail += expect("空串不炸", "", Rules.brandOf(""));
        return fail;
    }

    /**
     * 「微信支付」是渠道，不是商户。
     * 这里最怕的是反过来——把「京东」「淘宝」这种两三个字的真商户判成未知。
     */
    private static int checkUnknownMerchant() {
        System.out.println("=== 未知商户（不把渠道当店名）===");
        int fail = 0;
        fail += expect("微信支付", true, Rules.merchantUnknown("微信支付"));
        fail += expect("支付宝", true, Rules.merchantUnknown("支付宝"));
        fail += expect("云闪付", true, Rules.merchantUnknown("云闪付"));
        fail += expect("银行卡消费", true, Rules.merchantUnknown("银行卡消费"));
        fail += expect("银行名（无收款方）", true, Rules.merchantUnknown("中国农业银行"));
        fail += expect("空", true, Rules.merchantUnknown(""));
        fail += expect("两字真商户（京东）", false, Rules.merchantUnknown("京东"));
        fail += expect("两字真商户（淘宝）", false, Rules.merchantUnknown("淘宝"));
        fail += expect("三字真商户（美团）", false, Rules.merchantUnknown("美团"));
        fail += expect("带后缀的真商户", false, Rules.merchantUnknown("瑞幸咖啡(焦作万达店)"));
        fail += expect("列表显示：未知", "商户未知", Rules.merchantLabel("微信支付"));
        fail += expect("列表显示：原名", "瑞幸咖啡", Rules.merchantLabel("瑞幸咖啡"));
        return fail;
    }

    /**
     * 回填规则。这是 v1.8.3 最容易出错的地方：
     * 补错了没人发现，所以每条规则都要有一个反例守着。
     */
    private static int checkBackfillRule() {
        System.out.println("=== 回填规则（宁可少补，不可补错）===");
        int fail = 0;
        // src: 0 自动解析、1 账单回填、2 用户手改
        fail += expect("未知名可以被账单补", true,
                Import.needBackfill("微信支付", 0, "瑞幸咖啡"));
        fail += expect("用户手改的不许覆盖", false,
                Import.needBackfill("楼下那家咖啡", 2, "瑞幸咖啡"));
        fail += expect("已有实义名不覆盖", false,
                Import.needBackfill("星巴克", 0, "瑞幸咖啡"));
        fail += expect("账单名也是渠道名", false,
                Import.needBackfill("微信支付", 0, "支付宝"));
        fail += expect("账单名为空", false,
                Import.needBackfill("微信支付", 0, ""));
        fail += expect("同上一次（幂等）", false,
                Import.needBackfill("瑞幸咖啡", 1, "瑞幸咖啡"));
        fail += expect("同店更完整的写法可以更新", true,
                Import.needBackfill("瑞幸", 1, "瑞幸咖啡(焦作万达店)"));
        // 这条是刻意的：v1.8.3 允许同级覆盖，结果「瑞幸咖啡 → 星巴克」也能改，
        // 等于把一笔账改成另一家店。现在要求两个名字归一后是同一家才许更新。
        fail += expect("改成另一家店 不行", false,
                Import.needBackfill("瑞幸咖啡", 1, "星巴克"));
        fail += expect("京东和淘宝不是一家", false,
                Import.needBackfill("京东", 1, "淘宝"));
        return fail;
    }

    /** 商户名质量：只判断「未知」不够，还得挡住「看着像名字其实没信息量」的 */
    private static int checkMerchantQuality() {
        System.out.println("=== 商户名质量（三档）===");
        int fail = 0;
        fail += expect("未知级", Rules.Q_UNKNOWN, Rules.merchantQuality("微信支付"));
        fail += expect("低质量：财付通", Rules.Q_WEAK, Rules.merchantQuality("财付通-瑞幸咖啡"));
        fail += expect("低质量：网络技术", Rules.Q_WEAK, Rules.merchantQuality("某某网络技术有限公司"));
        fail += expect("低质量：只剩两个字", Rules.Q_WEAK, Rules.merchantQuality("某某有限公司"));
        fail += expect("有效：真商户", Rules.Q_OK, Rules.merchantQuality("瑞幸咖啡"));
        fail += expect("有效：带门店", Rules.Q_OK, Rules.merchantQuality("瑞幸咖啡(焦作万达店)"));
        fail += expect("有效：京东", Rules.Q_OK, Rules.merchantQuality("京东"));
        fail += expect("有效：淘宝", Rules.Q_OK, Rules.merchantQuality("淘宝"));
        fail += expect("低质量不覆盖有效名", false,
                Import.needBackfill("瑞幸咖啡", 0, "财付通-瑞幸咖啡"));
        fail += expect("有效名可以覆盖未知", true,
                Import.needBackfill("微信支付", 0, "蜜雪冰城"));
        return fail;
    }

    /** 分类独立判断：只认「其他 → 具体」这一种升级 */
    private static int checkCategoryRule() {
        System.out.println("=== 分类回填（其他 → 具体 才算升级）===");
        int fail = 0;
        fail += expect("其他→餐饮 可以", true,
                Import.needCategoryBackfill("其他", 0, "吃饭"));
        fail += expect("餐饮→其他 不行", false,
                Import.needCategoryBackfill("吃饭", 0, "其他"));
        fail += expect("餐饮→交通 不动", false,
                Import.needCategoryBackfill("吃饭", 0, "交通"));
        fail += expect("用户选的分类不动", false,
                Import.needCategoryBackfill("其他", 2, "吃饭"));
        fail += expect("账单分类为空", false,
                Import.needCategoryBackfill("其他", 0, ""));
        fail += expect("账单不会知道资金往来", false,
                Import.needCategoryBackfill("其他", 0, "资金往来"));
        fail += expect("同值幂等", false,
                Import.needCategoryBackfill("其他", 0, "其他"));
        return fail;
    }

    /** 微信「用于个人对账」给的是 xlsx，这条路径必须能跑 */
    private static int checkXlsx() throws Exception {
        System.out.println("=== 微信账单（xlsx）===");
        String[][] data = {
                {"交易时间", "交易类型", "交易对方", "商品", "收/支", "金额(元)", "支付方式", "当前状态", "交易单号", "商户单号", "备注"},
                {"2026-11-02 12:31:44", "商户消费", "沙县小吃", "拌面", "支出", "18.00", "零钱", "支付成功", "4200X1", "M1", "/"},
                {"2026-11-03 08:12:03", "商户消费", "郑州地铁", "乘车码", "支出", "3.00", "零钱", "支付成功", "4200X2", "M2", "/"},
                {"2026-11-04 21:30:55", "微信红包", "张三", "/", "收入", "50.00", "零钱", "已存入零钱", "4200X3", "M3", "/"},
                {"2026-11-06 13:44:20", "商户消费", "瑞幸咖啡", "生椰拿铁", "支出", "13.90", "零钱", "支付成功", "4200X4", "M4", "加浓"},
        };
        Import.Result r = Import.parse(buildXlsx(data));
        int fail = 0;
        if (r.error != null) {
            System.out.println("  ERROR " + r.error);
            return 1;
        }
        fail += expect("格式", "微信支付账单", r.format);
        fail += expect("来源", "Excel", r.encoding);
        fail += expect("总行数", 4, r.rows);
        fail += expect("支出", 3, r.expense);
        dump(r);
        Import.Item it = r.items.get(0);
        fail += expect("金额", 1800, it.cents);
        fail += expect("分类", "吃饭", it.category);
        fail += expect("订单号", "4200X1", it.orderNo);
        return fail;
    }

    /** 支付宝网页版下载的是 zip，里面装着 csv；未加密的包应当能直接读 */
    private static int checkZipCsv() throws Exception {
        System.out.println("=== 支付宝账单（zip 里的 csv）===");
        String text = new String(Files.readAllBytes(Paths.get("app/tools/sample-alipay.csv")), StandardCharsets.UTF_8);
        Import.Result r = Import.parse(zip("alipay.csv", text.getBytes(Charset.forName("GBK"))));
        int fail = 0;
        if (r.error != null) {
            System.out.println("  ERROR " + r.error);
            return 1;
        }
        fail += expect("格式", "支付宝账单", r.format);
        fail += expect("来源", true, r.fromZip);
        fail += expect("总行数", 7, r.rows);
        return fail;
    }

    private static byte[] zip(String name, byte[] data) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(bos);
        zos.putNextEntry(new java.util.zip.ZipEntry(name));
        zos.write(data);
        zos.closeEntry();
        zos.close();
        return bos.toByteArray();
    }

    /**
     * 手搓一个最小 xlsx：只有 sharedStrings + sheet1 两张 XML，够 Xlsx.read 用。
     * 金额列故意写成数字单元格（无 t 属性），其余用共享字符串，两条读取路径都过一遍。
     */
    private static byte[] buildXlsx(String[][] data) throws Exception {
        List<String> shared = new java.util.ArrayList<>();
        java.util.Map<String, Integer> idx = new java.util.HashMap<>();
        StringBuilder sheet = new StringBuilder(
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?><worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheetData>");

        for (int r = 0; r < data.length; r++) {
            sheet.append("<row r=\"").append(r + 1).append("\">");
            for (int c = 0; c < data[r].length; c++) {
                String v = data[r][c];
                String ref = colName(c) + (r + 1);
                if (c == 5 && v.matches("\\d+(\\.\\d+)?")) {
                    sheet.append("<c r=\"").append(ref).append("\"><v>").append(v).append("</v></c>");
                } else {
                    Integer si = idx.get(v);
                    if (si == null) {
                        si = shared.size();
                        idx.put(v, si);
                        shared.add(v);
                    }
                    sheet.append("<c r=\"").append(ref).append("\" t=\"s\"><v>").append(si).append("</v></c>");
                }
            }
            sheet.append("</row>");
        }
        sheet.append("</sheetData></worksheet>");

        StringBuilder sst = new StringBuilder(
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?><sst xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">");
        for (String s : shared) {
            sst.append("<si><t>").append(esc(s)).append("</t></si>");
        }
        sst.append("</sst>");

        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(bos);
        put(zos, "xl/worksheets/sheet1.xml", sheet.toString().getBytes(StandardCharsets.UTF_8));
        put(zos, "xl/sharedStrings.xml", sst.toString().getBytes(StandardCharsets.UTF_8));
        put(zos, "[Content_Types].xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"/>".getBytes(StandardCharsets.UTF_8));
        zos.close();
        return bos.toByteArray();
    }

    private static void put(java.util.zip.ZipOutputStream zos, String name, byte[] data) throws Exception {
        zos.putNextEntry(new java.util.zip.ZipEntry(name));
        zos.write(data);
        zos.closeEntry();
    }

    private static String colName(int c) {
        StringBuilder sb = new StringBuilder();
        int n = c + 1;
        while (n > 0) {
            int m = (n - 1) % 26;
            sb.insert(0, (char) ('A' + m));
            n = (n - 1) / 26;
        }
        return sb.toString();
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static int checkWechat() throws Exception {
        System.out.println("=== 微信账单 ===");
        byte[] raw = Files.readAllBytes(Paths.get("app/tools/sample-wechat.csv"));
        Import.Result r = Import.parse(raw);
        int fail = 0;
        if (r.error != null) {
            System.out.println("  ERROR " + r.error);
            return 1;
        }
        fail += expect("格式", "微信支付账单", r.format);
        fail += expect("总行数", 9, r.rows);
        fail += expect("支出", 7, r.expense);
        fail += expect("收入", 1, r.income);
        fail += expect("不计收支", 1, r.neutral);
        dump(r);
        // 第一条：18.00 元的沙县，应该落成 1800 分、吃饭
        Import.Item it = r.items.get(0);
        fail += expect("金额", 1800, it.cents);
        fail += expect("分类", "吃饭", it.category);
        fail += expect("渠道", "微信", it.channel);
        fail += expect("订单号", "4200001234202611020001", it.orderNo);
        // 美团单车应该是交通，不能被「美团」抢成吃饭
        Import.Item bike = find(r, "美团单车");
        fail += expect("单车分类", "交通", bike == null ? "(没找到)" : bike.category);

        // 末条商户名里带逗号和括号，且在引号里——用来确认 CSV 没被简单按逗号切错位
        Import.Item shop = r.items.get(r.items.size() - 1);
        fail += expect("带逗号的商户", true, shop.merchant.contains("火车站店"));
        fail += expect("带逗号的金额", 1800, shop.cents);

        // 冷启动对账：库里一笔都没有，7 笔支出应当全部待新增
        Import.match(new com.zoryo.quietledger.Ledger(), r);
        fail += expect("将新增", 7, r.willAdd);
        return fail;
    }

    private static int checkAlipay(String label, Charset cs) throws Exception {
        System.out.println("=== 支付宝账单（" + label + "）===");
        String text = new String(Files.readAllBytes(Paths.get("app/tools/sample-alipay.csv")), StandardCharsets.UTF_8);
        byte[] raw = text.getBytes(cs);
        Import.Result r = Import.parse(raw);
        int fail = 0;
        if (r.error != null) {
            System.out.println("  ERROR " + r.error);
            return 1;
        }
        fail += expect("格式", "支付宝账单", r.format);
        fail += expect("编码", label, r.encoding);
        fail += expect("总行数", 7, r.rows);
        fail += expect("支出", 4, r.expense);
        fail += expect("收入", 1, r.income);
        fail += expect("不计收支", 2, r.neutral);
        dump(r);
        Import.Item kfc = r.items.get(0);
        fail += expect("金额", 3500, kfc.cents);
        fail += expect("分类", "吃饭", kfc.category);
        fail += expect("渠道", "支付宝", kfc.channel);
        Import.match(new com.zoryo.quietledger.Ledger(), r);
        // 4 笔支出 + 1 笔退款。退款不新增消费，但要生成一条冲减记录，所以计入「将新增」
        fail += expect("将新增", 5, r.willAdd);
        fail += expect("退款笔数", 1, r.refund);
        Import.Item refund = find(r, "退款");
        fail += expect("退款行被认出", true, refund != null && refund.refund);
        fail += expect("退款不按收入丢弃", true, refund != null && refund.state == 0);
        return fail;
    }

    private static Import.Item find(Import.Result r, String merchant) {
        for (Import.Item it : r.items) {
            if (it.merchant != null && it.merchant.contains(merchant)) return it;
        }
        return null;
    }

    private static void dump(Import.Result r) {
        for (Import.Item it : r.items) {
            System.out.println(String.format("  dir=%d %s  %-22s %8.2f  %s  %s",
                    it.dir, fmt(it.ts), it.merchant, it.cents / 100.0, it.category, it.orderNo));
        }
    }

    private static String fmt(long ts) {
        return new java.text.SimpleDateFormat("MM-dd HH:mm").format(new java.util.Date(ts));
    }

    private static int expect(String what, Object want, Object got) {
        boolean ok = want == null ? got == null : want.equals(got);
        System.out.println((ok ? "  OK   " : "  FAIL ") + what + " = " + got + (ok ? "" : "  (期望 " + want + ")"));
        return ok ? 0 : 1;
    }
}