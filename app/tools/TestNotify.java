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