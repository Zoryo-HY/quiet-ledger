package com.zoryo.quietledger;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 导入前的对账页：写库之前先把「会多出几笔、会合掉几笔、跳过了几笔」摆出来。
 *
 * <p>账单导入这种事最怕的不是漏，是把同一笔钱记两遍——用户看一眼总数就知道不对，
 * 但要一笔笔找回来非常痛苦。所以宁可在这里多停一步。
 */
public class ImportActivity extends BaseActivity {

    /** 设置页解析完把结果放这儿，这一页取走就清空，避免转屏或重进拿到旧数据 */
    static Import.Result pending;

    private Import.Result result;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        result = pending;
        if (result == null || result.items.isEmpty()) {
            Toast.makeText(this, "没有可导入的记录", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        setContentView(R.layout.activity_import);

        findViewById(R.id.back).setOnClickListener(v -> finish());
        findViewById(R.id.btnCancel).setOnClickListener(v -> finish());

        ((TextView) findViewById(R.id.fmt)).setText(result.format);
        ((TextView) findViewById(R.id.range)).setText(rangeText());
        ((TextView) findViewById(R.id.numAdd)).setText(String.valueOf(result.willAdd));
        ((TextView) findViewById(R.id.numMerge)).setText(String.valueOf(result.willMerge));
        ((TextView) findViewById(R.id.numSkip)).setText(String.valueOf(result.neutral + result.income));
        ((TextView) findViewById(R.id.explain)).setText(explain());

        buildPreview();

        TextView confirm = findViewById(R.id.btnConfirm);
        if (result.willAdd + result.willMerge == 0) {
            confirm.setEnabled(false);
            confirm.setAlpha(0.35f);
            confirm.setText("没有需要导入的");
        } else {
            confirm.setText(result.willAdd > 0 ? "导入 " + result.willAdd + " 笔" : "只补来源记录");
            // 分开数：新增了几笔、会改动已有的几笔。用户点之前得知道到底动了什么
            int fills = result.fills().size();
            if (fills > 0) {
                confirm.setText(result.willAdd > 0
                        ? "导入 " + result.willAdd + " 笔 · 补全 " + fills + " 笔"
                        : "补全 " + fills + " 笔");
            }
            confirm.setOnClickListener(v -> doImport());
        }
    }

    private String rangeText() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy年M月d日", Locale.CHINA);
        String a = f.format(new Date(result.fromTs));
        String b = f.format(new Date(result.toTs));
        StringBuilder sb = new StringBuilder(a + " — " + b + " · 读到 " + result.rows + " 条");
        if (result.fromZip) sb.append(" · 压缩包内");
        if ("GBK".equals(result.encoding)) sb.append(" · 旧版编码");
        return sb.toString();
    }

    private String explain() {
        StringBuilder sb = new StringBuilder();
        sb.append("只收支出。收入 ").append(result.income).append(" 笔、转账还款这类不计收支的 ")
                .append(result.neutral).append(" 笔都跳过了——这个 App 记的是花出去的钱，不是流水。");
        if (result.willMerge > 0) {
            sb.append("\n\n有 ").append(result.willMerge)
                    .append(" 笔库里已经有了（订单号或金额时间对得上），不会重复记，只是补一条「账单也确认过」。");
            sb.append("\n\n这次会改动已有账目：商户名 ")
                    .append(result.fills().size()).append(" 笔")
                    .append("、分类 ").append(countCatFill()).append(" 笔。")
                    .append("\n只有证据确定（订单号对得上，或同一时间只可能是这一笔）时才补；")
                    .append("补的名字必须比原来的更可信——「微信支付」能换成「瑞幸咖啡」，"
                            + "但「瑞幸咖啡」不会被换成「财付通-瑞幸咖啡」。")
                    .append("\n你自己改过的商户名和分类，一律不动。");
        }
        if (result.suspect > 0) {
            sb.append("\n\n另有 ").append(result.suspect)
                    .append(" 笔同一天出现过一样的金额，可能是同一笔但时间差得远。照常导进来，标成「疑似重复」，你自己看一眼就知道。");
        }
        if (result.badAmount > 0 || result.badTime > 0) {
            sb.append("\n\n还有 ").append(result.badAmount + result.badTime)
                    .append(" 行读不懂（金额或时间格式不对），已经跳过。");
        }
        return sb.toString();
    }

    /** 这次会顺手改掉多少笔分类。单独数出来，免得和商户名的数字混在一起说不清 */
    private int countCatFill() {
        int n = 0;
        for (Import.Item it : result.items) {
            if (!it.catTo.isEmpty()) n++;
        }
        return n;
    }

    private void buildPreview() {
        LinearLayout box = findViewById(R.id.previewBox);
        List<Import.Item> list = result.changers();
        // 会改已有账目的排最前面：这些是这次导入真正动了数据的部分，比新增的更值得看一眼
        list.sort((x, y) -> Boolean.compare(y.hasFill(), x.hasFill()));
        int show = Math.min(list.size(), 40);
        SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);

        for (int i = 0; i < show; i++) {
            Import.Item it = list.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, dp(9), 0, dp(9));

            TextView t = new TextView(this);
            t.setText(f.format(new Date(it.ts)));
            t.setTextColor(getColor(R.color.ink3));
            t.setTextSize(11);
            row.addView(t, new LinearLayout.LayoutParams(dp(64), LinearLayout.LayoutParams.WRAP_CONTENT));

            TextView m = new TextView(this);
            String name = it.state == 1 ? it.merchant + "  ·  已存在" : it.merchant;
            if (it.refund) name = it.merchant + "  ·  退款";
            // 补全预览：旧名 → 新名。这一行是这次导入里唯一会改已有数据的地方，必须写清楚
            if (!it.fillTo.isEmpty()) {
                name = (it.fillFrom.isEmpty() ? "无商户名" : it.fillFrom) + " → " + it.fillTo;
            }
            if (!it.catTo.isEmpty()) {
                name += "  ·  分类→" + it.catTo;
            }
            m.setText(name);
            m.setTextColor(it.state == 1 ? getColor(R.color.ink3) : getColor(R.color.ink));
            m.setTextSize(13);
            m.setSingleLine(true);
            m.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            row.addView(m, mp);

            TextView a = new TextView(this);
            a.setText((it.refund ? "+¥" : "¥") + String.format(Locale.CHINA, "%.2f", it.cents / 100.0));
            a.setTextColor(it.refund ? getColor(R.color.ink3) : getColor(R.color.ink2));
            a.setTextSize(13);
            row.addView(a, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            box.addView(row);

            if (i < show - 1) {
                View line = new View(this);
                line.setBackgroundColor(getColor(R.color.line));
                box.addView(line, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1));
            }
        }

        if (list.size() > show) {
            ((TextView) findViewById(R.id.previewMore)).setText("还有 " + (list.size() - show) + " 笔，导入后在账目里看");
        } else {
            findViewById(R.id.previewMore).setVisibility(View.GONE);
        }
        if (list.isEmpty()) {
            ((TextView) findViewById(R.id.previewTitle)).setVisibility(View.GONE);
        }
    }

    private void doImport() {
        TextView confirm = findViewById(R.id.btnConfirm);
        confirm.setEnabled(false);
        confirm.setText("正在写入…");

        int batch = (int) (System.currentTimeMillis() / 1000);
        Ledger db = Ledger.get(this);
        int added;
        try {
            added = Import.commit(db, result, batch);
        } catch (Exception e) {
            confirm.setEnabled(true);
            confirm.setText("重试");
            Toast.makeText(this, "写入失败：" + e.getClass().getSimpleName(), Toast.LENGTH_LONG).show();
            return;
        }
        pending = null;
        // 把这次核对的结论记下来：哪个来源、覆盖哪一段、匹配几笔、新增几笔、几笔待确认、跳过几笔。
        // 不记这一笔，用户过两周就说不清「微信到底核到哪天了」。
        try {
            db.addRecon(result.source(), result.fromTs, result.toTs,
                    result.willMerge, added, result.suspect,
                    result.income + result.neutral, result.badAmount + result.badTime, batch);
        } catch (Exception ignore) {
            // 核对记录写失败不影响账目本身
        }

        new android.app.AlertDialog.Builder(this)
                .setTitle("导入完成")
                .setMessage("新加了 " + added + " 笔"
                        + (result.willMerge > 0 ? "，另有 " + result.willMerge + " 笔补了来源记录" : "")
                        + (result.backfilled > 0 ? "，其中 " + result.backfilled + " 笔补上了真实商户名" : "")
                        + (result.catFilled > 0 ? "、" + result.catFilled + " 笔补上了分类" : "")
                        + "。\n\n账目页的金额和统计已经把它们算进去了。"
                        + "\n" + result.source() + "这段账已记为「已核对」，"
                        + "分析页底部能看到核对到哪天。")
                .setNegativeButton("留在这页", null)
                .setPositiveButton("去看账目", (d, w) -> {
                    Intent i = new Intent(this, MainActivity.class);
                    i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    startActivity(i);
                    finish();
                })
                .show();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}