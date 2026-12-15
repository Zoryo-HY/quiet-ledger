package com.zoryo.quietledger;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * 统计。数据自己说话：一根每日柱状、一张分类排行、一张商户排行、一句和上月的对比。
 * 全程黑白，赭金只落在最高值和今天。
 */
public class CategoryActivity extends BaseActivity {

    private TextView monthLabel, total, subtitle, prevMonth, nextMonth, compareText;
    private DayChart chart;
    private LinearLayout catList, merchantList;
    private int monthOffset;
    private long from, to;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_category);

        monthLabel = findViewById(R.id.monthLabel);
        total = findViewById(R.id.total);
        subtitle = findViewById(R.id.subtitle);
        prevMonth = findViewById(R.id.prevMonth);
        nextMonth = findViewById(R.id.nextMonth);
        compareText = findViewById(R.id.compareText);
        chart = findViewById(R.id.chart);
        catList = findViewById(R.id.catList);
        merchantList = findViewById(R.id.merchantList);

        findViewById(R.id.back).setOnClickListener(v -> finish());
        findViewById(R.id.tabLedger).setOnClickListener(v -> finish());
        findViewById(R.id.tabSettings).setOnClickListener(v ->
                startActivity(new Intent(this, SettingsActivity.class)));

        prevMonth.setOnClickListener(v -> shiftMonth(-1));
        nextMonth.setOnClickListener(v -> shiftMonth(1));
    }

    @Override
    protected void onResume() {
        super.onResume();
        applySecure();
        refresh();
    }

    private SharedPreferences prefs() {
        return getSharedPreferences("app", MODE_PRIVATE);
    }

    private void shiftMonth(int delta) {
        int next = monthOffset + delta;
        if (next > 0) return;
        monthOffset = next;
        prefs().edit().putInt("month_offset", monthOffset).apply();
        refresh();
    }

    private void refresh() {
        monthOffset = prefs().getInt("month_offset", 0);
        if (monthOffset > 0) monthOffset = 0;

        from = Range.start(monthOffset);
        to = Range.end(monthOffset);
        String label = Range.label(monthOffset);

        monthLabel.setText(Range.title(monthOffset));
        nextMonth.setEnabled(monthOffset < 0);
        nextMonth.setAlpha(monthOffset < 0 ? 1f : 0.3f);

        Ledger db = Ledger.get(this);
        List<Ledger.Stat> stats = db.stats(from, to);
        long sum = 0;
        int count = 0;
        for (Ledger.Stat s : stats) {
            sum += s.cents;
            count += s.count;
        }

        total.setText(MainActivity.money(sum));
        catList.removeAllViews();
        merchantList.removeAllViews();

        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(from);
        int days = cal.getActualMaximum(Calendar.DAY_OF_MONTH);

        long[] daily = db.dailyTotals(from, to, days);
        int todayIdx = -1;
        if (monthOffset == 0) {
            todayIdx = Calendar.getInstance().get(Calendar.DAY_OF_MONTH) - 1;
        }
        chart.setData(daily, todayIdx);

        // 和上月比
        long prevSum = db.sumCents(Range.start(monthOffset - 1), Range.end(monthOffset - 1));
        compareText.setText(compareText(prevSum, sum, label));

        if (count == 0) {
            subtitle.setText(label + "还没有记录");
            addHint(catList, "等消费通知进来，这里会长出分类排行。");
            addHint(merchantList, "还没有可排的商户。");
            return;
        }

        long avg = sum / Math.max(1, days);
        subtitle.setText(count + " 笔 · 日均 " + MainActivity.money(avg));

        for (int i = 0; i < stats.size(); i++) {
            addCatRow(stats.get(i), sum, i == 0);
        }

        List<Ledger.MerchantStat> tops = db.merchantsOf(null, from, to, 5);
        for (int i = 0; i < tops.size(); i++) {
            addMerchantRow(tops.get(i), i == 0);
        }
        if (tops.isEmpty()) addHint(merchantList, "还没有可排的商户。");
    }

    private String compareText(long prev, long cur, String label) {
        if (prev <= 0) {
            return label + " ¥" + MainActivity.money(cur) + "。上月还没有记录，这个月是第一份。";
        }
        long diff = cur - prev;
        double pct = diff * 100.0 / prev;
        String arrow = diff >= 0 ? "多花" : "少花";
        return "上月 ¥" + MainActivity.money(prev)
                + "\n" + label + " ¥" + MainActivity.money(cur)
                + "\n" + arrow + " ¥" + MainActivity.money(Math.abs(diff))
                + String.format(Locale.CHINA, "（%+.1f%%）", pct);
    }

    private void addCatRow(final Ledger.Stat s, long sum, boolean top) {
        View row = LayoutInflater.from(this).inflate(R.layout.item_cat, catList, false);
        TextView name = row.findViewById(R.id.name);
        TextView amount = row.findViewById(R.id.amount);
        TextView pctv = row.findViewById(R.id.pct);
        View fill = row.findViewById(R.id.fill);
        View rest = row.findViewById(R.id.rest);

        name.setText(s.category);
        amount.setText(MainActivity.money(s.cents));
        amount.setTextColor(getColor(top ? R.color.gold : R.color.ink));
        // 全额退完的分类金额会是 0 或负数，比例条按绝对值画，否则条会反向或者消失
        long mag = Math.abs(s.cents);
        pctv.setText(pct(mag, sum));

        fill.setBackgroundResource(top ? R.drawable.ql_bar_gold : R.drawable.ql_bar_fill);
        int w = Math.max(8, (int) Math.round(mag * 1000.0 / Math.max(1, sum)));
        setWeight(fill, w);
        setWeight(rest, Math.max(1, 1000 - w));

        row.setOnClickListener(v -> showMerchants(s.category));
        catList.addView(row);
    }

    private void addMerchantRow(final Ledger.MerchantStat m, boolean top) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(9), 0, dp(9));

        TextView name = new TextView(this);
        name.setText(m.name);
        name.setTextSize(12f);
        name.setTextColor(getColor(R.color.ink2));
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(name);

        TextView num = new TextView(this);
        num.setText(MainActivity.money(m.cents));
        num.setTextSize(12f);
        num.setTextColor(getColor(top ? R.color.gold : R.color.ink2));
        row.addView(num);

        merchantList.addView(row);
    }

    private void addHint(LinearLayout box, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(11f);
        tv.setTextColor(getColor(R.color.ink3));
        tv.setPadding(0, dp(8), 0, dp(10));
        box.addView(tv);
    }

    private void showMerchants(String category) {
        List<Ledger.MerchantStat> list = Ledger.get(this).merchantsOf(category, from, to, 8);
        if (list.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        int i = 1;
        for (Ledger.MerchantStat m : list) {
            sb.append(i).append(". ").append(m.name)
                    .append("  ¥").append(MainActivity.money(m.cents))
                    .append("（").append(m.count).append(" 笔）\n");
            i++;
        }
        sb.append("\n商户名是加密存的，只有这台手机能看懂。");
        new android.app.AlertDialog.Builder(this)
                .setTitle(category + " · 商户排行")
                .setMessage(sb.toString().trim())
                .setPositiveButton("知道了", null)
                .show();
    }

    private void setWeight(View v, int w) {
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) v.getLayoutParams();
        lp.weight = w;
        lp.width = 0;
        v.setLayoutParams(lp);
    }

    private static String pct(long part, long whole) {
        if (whole <= 0) return "0%";
        return String.format(Locale.CHINA, "%.1f%%", part * 100.0 / whole);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}