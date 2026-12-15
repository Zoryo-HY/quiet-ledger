import com.zoryo.quietledger.Notify;
import com.zoryo.quietledger.Rules;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 通知解析的桌面自测。用法见 app\tools\run-notify-test.ps1。
 *
 * <p>它读 fixtures\notify.txt，逐条跑 Notify.parse，比对期望值。
 * 不连手机、不需要 Android SDK——因为 Notify 不 import 任何 android.*。
 */
public class TestNotify {

    private static int pass = 0;
    private static int fail = 0;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws IOException {
        String path = args.length > 0 ? args[0] : "app/tools/fixtures/notify.txt";
        String text = new String(Files.readAllBytes(new File(path).toPath()), StandardCharsets.UTF_8);

        List<Case> cases = parseFile(text);
        System.out.println("样本 " + cases.size() + " 条");
        System.out.println("----------------------------------------");

        for (Case c : cases) {
            runOne(c);
        }

        fingerprintChecks();

        System.out.println("----------------------------------------");
        System.out.println("通过 " + pass + "，失败 " + fail);
        if (fail > 0) {
            System.out.println("\n失败明细：");
            for (String f : failures) System.out.println("  · " + f);
            System.exit(1);
        }
    }

    private static void runOne(Case c) {
        Notify.Snapshot snap = new Notify.Snapshot(c.channel, c.body, System.currentTimeMillis());
        Notify.Parsed p = Notify.parse(snap);
        String where = c.name;

        check(where, "hit", String.valueOf(c.hit == 1), String.valueOf(p.hit));
        if (c.hit == 0) {
            // 不该命中的样本只验 hit，其余字段没意义
            return;
        }
        if (c.cents >= 0) check(where, "cents", String.valueOf(c.cents), String.valueOf(p.cents));
        if (c.merchant != null) {
            String got = p.merchant == null ? "" : p.merchant;
            boolean ok = got.equals(c.merchant) || got.contains(c.merchant) || c.merchant.contains(got);
            if (ok) {
                pass++;
            } else {
                fail(where + " merchant 期望「" + c.merchant + "」实际「" + got + "」");
            }
        }
        if (c.incoming >= 0) check(where, "incoming", String.valueOf(c.incoming == 1), String.valueOf(p.incoming));
        if (c.refund >= 0) check(where, "refund", String.valueOf(c.refund == 1), String.valueOf(p.refund));
        if (c.transfer >= 0) check(where, "transfer", String.valueOf(c.transfer == 1), String.valueOf(p.transfer));
        if (c.category != null) check(where, "category", c.category, p.category);

        // 不该记账的样本，必须有给人看的原因
        if (p.incoming || p.cents <= 0) {
            if (p.reason == null || p.reason.isEmpty()) {
                fail(where + " 不该记账但没有 reason");
            } else {
                pass++;
            }
        }
    }

    /**
     * 指纹的语义断言。
     *
     * <p>这一组是补一个真机事故：微信「已支付¥4.00」正文固定，不含单号。
     * 指纹如果只算「渠道+金额+正文」，那么所有 4.00 元的微信支付指纹都一样，
     * 第二笔起会被 Ledger.add() 当成「重复投递」永久丢掉。
     */
    private static void fingerprintChecks() {
        System.out.println("== 通知指纹 ==");
        String body = "微信支付\n已支付¥4.00";
        long t0 = 1_767_000_000_000L;

        // 同一条通知在桶内被重投：指纹必须一样，否则会重复记账
        String a = Notify.fingerprint("微信", 400, body, t0);
        String b = Notify.fingerprint("微信", 400, body, t0 + 5_000);
        System.out.println("  同桶内重投（相差 5 秒）指纹相同：" + (a.equals(b)));
        check("指纹", "同桶重投", "true", String.valueOf(a.equals(b)));

        // 隔了一天再付同样 4 元：这是另一笔账，指纹必须不同
        String c = Notify.fingerprint("微信", 400, body, t0 + 86_400_000L);
        System.out.println("  隔一天同金额指纹不同：" + (!a.equals(c)));
        check("指纹", "跨天同金额", "true", String.valueOf(!a.equals(c)));

        // 跨一个桶边界（91 秒后）也必须算新账
        String d = Notify.fingerprint("微信", 400, body, t0 + Notify.DEDUP_BUCKET_MS + 1_000);
        System.out.println("  跨桶边界指纹不同：" + (!a.equals(d)));
        check("指纹", "跨桶", "true", String.valueOf(!a.equals(d)));

        // 金额不同当然不同
        String e = Notify.fingerprint("微信", 401, body, t0);
        check("指纹", "金额不同", "true", String.valueOf(!a.equals(e)));

        // ts 缺失（0）也不能崩
        String f = Notify.fingerprint("微信", 400, body, 0);
        check("指纹", "ts=0 可算", "true", String.valueOf(f != null && f.length() == 24));
        System.out.println();
    }

    private static void check(String where, String field, String expect, String actual) {
        if (expect.equals(actual)) {
            pass++;
        } else {
            fail(where + " " + field + " 期望 " + expect + " 实际 " + actual);
        }
    }

    private static void fail(String msg) {
        fail++;
        failures.add(msg);
    }

    // ---------------- fixtures 解析 ----------------

    private static class Case {
        String name = "";
        String channel = "微信";
        String body = "";
        int hit = 1;
        int cents = -1;
        int incoming = -1;
        int transfer = -1;
        int refund = -1;
        String merchant = null;
        String category = null;
    }

    private static List<Case> parseFile(String text) {
        List<Case> out = new ArrayList<>();
        String[] lines = text.split("\n", -1);
        Case cur = null;
        boolean inBody = false;
        StringBuilder body = null;

        for (String raw : lines) {
            String line = raw;
            if (line.startsWith("### ")) {
                if (cur != null) {
                    cur.body = body.toString().trim();
                    out.add(cur);
                }
                cur = new Case();
                cur.name = line.substring(4).trim();
                inBody = false;
                body = new StringBuilder();
                continue;
            }
            if (cur == null) continue;
            if (!inBody) {
                if (line.startsWith("#")) continue;
                String t = line.trim();
                if (t.isEmpty()) continue;
                if (t.equals("---")) {
                    inBody = true;
                    continue;
                }
                int eq = t.indexOf('=');
                if (eq < 0) continue;
                String k = t.substring(0, eq).trim();
                String v = t.substring(eq + 1).trim();
                switch (k) {
                    case "channel": cur.channel = v; break;
                    case "hit": cur.hit = Integer.parseInt(v); break;
                    case "cents": cur.cents = Integer.parseInt(v); break;
                    case "incoming": cur.incoming = Integer.parseInt(v); break;
                    case "transfer": cur.transfer = Integer.parseInt(v); break;
                    case "refund": cur.refund = Integer.parseInt(v); break;
                    case "merchant": cur.merchant = v; break;
                    case "category": cur.category = v; break;
                    default: break;
                }
            } else {
                body.append(raw).append('\n');
            }
        }
        if (cur != null) {
            cur.body = body.toString().trim();
            out.add(cur);
        }
        return out;
    }
}