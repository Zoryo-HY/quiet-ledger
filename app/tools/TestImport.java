import com.zoryo.quietledger.Import;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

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
        System.out.println(fail == 0 ? "\nALL PASS" : "\n" + fail + " FAILED");
        if (fail > 0) System.exit(1);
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
        fail += expect("将新增", 4, r.willAdd);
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