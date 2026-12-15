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
    private TextView deltaBig, deltaUnit, coverageText;
    private DayChart chart;
    private LinearLayout catList, merchantList, habitCard, weekdayBox, periodBox, smallCard, smallList;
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
        deltaBig = findViewById(R.id.deltaBig);
        deltaUnit = findViewById(R.id.deltaUnit);
        coverageText = findViewById(R.id.coverageText);
        chart = findViewById(R.id.chart);
        catList = findViewById(R.id.catList);
        merchantList = findViewById(R.id.merchantList);
        habitCard = findViewById(R.id.habitCard);
        weekdayBox = findViewById(R.id.weekdayBox);
        periodBox = findViewById(R.id.periodBox);
        smallCard = findViewById(R.id.smallCard);
        smallList = findViewById(R.id.smallList);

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
        // 占比的分母只用正数分类：被退款冲成负数的分类，算进去会让所有百分比一起膨胀
        long posSum = 0;
        for (Ledger.Stat s : stats) {
            sum += s.cents;
            count += s.count;
            if (s.cents > 0) posSum += s.cents;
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

        // 本月只算到今天的日均，否则月初那几天会被整月天数摊薄，看着像「这个月特别省」
        int elapsed = monthOffset == 0
                ? Math.min(days, Calendar.getInstance().get(Calendar.DAY_OF_MONTH))
                : days;

        // 和上月比：本月只比到同一个时点，理由同上
        long prevFrom = Range.start(monthOffset - 1);
        long prevTo = monthOffset == 0
                ? Math.min(prevFrom + Math.max(0, Math.min(System.currentTimeMillis(), to) - from),
                Range.end(monthOffset - 1))
                : Range.end(monthOffset - 1);
        long prevSum = db.sumCents(prevFrom, prevTo);
        List<Ledger.Delta> deltas = db.categoryDelta(from, to, prevFrom, prevTo);
        showDelta(sum, prevSum, deltas);

        String cov = coverageText(db);
        coverageText.setText(cov);

        if (count == 0) {
            subtitle.setText(label + "还没有记录");
            addHint(catList, "等消费通知进来，这里会长出分类排行。");
            addHint(merchantList, "还没有可排的商户。");
            habitCard.setVisibility(View.GONE);
            smallCard.setVisibility(View.GONE);
            return;
        }

        long avg = sum / Math.max(1, elapsed);
        subtitle.setText(count + " 笔 · 日均 " + MainActivity.money(avg));

        for (int i = 0; i < stats.size(); i++) {
            addCatRow(stats.get(i), posSum, i == 0, deltaOf(deltas, stats.get(i).category));
        }

        showHabit(db);
        showSmall(db);

        List<Ledger.MerchantStat> tops = db.merchantsOf(null, from, to, 5);
        for (int i = 0; i < tops.size(); i++) {
            addMerchantRow(tops.get(i), i == 0);
        }
        if (tops.isEmpty()) addHint(merchantList, "还没有可排的商户。");
    }

    private static Ledger.Delta deltaOf(List<Ledger.Delta> list, String category) {
        for (Ledger.Delta d : list) {
            if (d.category.equals(category)) return d;
        }
        return null;
    }

    /**
     * 「多花了多少、因为什么」。
     * 大字只放百分比，归因放在下面一行：变化最大的一两个分类。
     */
    private void showDelta(long sum, long prev, List<Ledger.Delta> deltas) {
        String when = monthOffset == 0 ? "较上月同期" : "较上月";
        if (prev <= 0) {
            deltaBig.setText("—");
            deltaUnit.setText(monthOffset == 0 ? "上月同期还没有记录" : "上月还没有记录");
            compareText.setText("上个月没有账，这份没有办法比较。等用过一个月，这里就会有变化可看。");
            return;
        }

        long diff = sum - prev;
        double pct = diff * 100.0 / prev;
        if (Math.abs(pct) < 0.5) {
            deltaBig.setText("持平");
            deltaUnit.setText(when);
        } else {
            deltaBig.setText(String.format(Locale.CHINA, "%s%.1f%%", diff > 0 ? "+" : "−", Math.abs(pct)));
            deltaUnit.setText(when + " · " + (diff > 0 ? "多花" : "少花")
                    + " ¥" + MainActivity.money(Math.abs(diff)));
        }

        StringBuilder sb = new StringBuilder();
        sb.append("上月 ¥").append(MainActivity.money(prev))
                .append(" → 这个月 ¥").append(MainActivity.money(sum));

        int shown = 0;
        for (Ledger.Delta d : deltas) {
            if (d.diff() == 0) continue;
            if (shown == 0) sb.append("\n主要变化：");
            if (shown > 0) sb.append("、");
            sb.append(d.category).append(' ')
                    .append(d.diff() > 0 ? "+" : "−").append("¥")
                    .append(MainActivity.money(Math.abs(d.diff())));
            shown++;
            if (shown >= 2) break;
        }
        if (shown == 0) sb.append("\n各类都没怎么变。");
        compareText.setText(sb.toString());
    }

    /** 工作日 / 周末、一天四个时段。只说明事实，不评价 */
    private void showHabit(Ledger db) {
        long[] w = db.weekdaySplit(from, to);
        long[] p = db.periodSplit(from, to);
        boolean any = w[0] != 0 || w[1] != 0 || p[0] != 0 || p[1] != 0 || p[2] != 0 || p[3] != 0;
        if (!any) {
            habitCard.setVisibility(View.GONE);
            return;
        }
        habitCard.setVisibility(View.VISIBLE);

        weekdayBox.removeAllViews();
        // 笔数多的那边才是「平时」，用它当分母；两边都是 0 就不比
        if (w[2] > 0 && w[3] > 0) {
            long a = w[0] / w[2];
            long b = w[1] / w[3];
            addHabitLine("工作日", a, a >= b, false);
            addHabitLine("周末", b, b > a, false);
        } else if (w[2] > 0) {
            addHabitLine("工作日", w[0] / w[2], true, false);
        } else if (w[3] > 0) {
            addHabitLine("周末", w[1] / w[3], true, false);
        }

        periodBox.removeAllViews();
        String[] names = {"凌晨", "上午", "下午", "晚上"};
        long pmax = 0;
        for (long v : p) pmax = Math.max(pmax, v);
        for (int i = 0; i < p.length; i++) {
            // 某一段只有退款、净额是负的，跳过——显示「¥-20.00」不如不显示
            if (p[i] <= 0) continue;
            addHabitLine(names[i], p[i], p[i] == pmax, true);
        }
    }

    private void addHabitLine(String name, long cents, boolean top, boolean toPeriod) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(7), 0, dp(7));

        TextView n = new TextView(this);
        n.setText(name);
        n.setTextSize(12f);
        n.setTextColor(getColor(R.color.ink2));
        n.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(n);

        TextView v = new TextView(this);
        v.setText("¥" + MainActivity.money(cents));
        v.setTextSize(12f);
        v.setTextColor(getColor(top ? R.color.gold : R.color.ink2));
        row.addView(v);

        (toPeriod ? periodBox : weekdayBox).addView(row);
    }

    /** 一笔没多少钱但去了很多次的商户 */
    private void showSmall(Ledger db) {
        // 均价 50 元以内、一个月去 3 次以上
        List<Ledger.FreqStat> list = db.frequentSmall(from, to, 5000, 3, 5);
        smallList.removeAllViews();
        if (list.isEmpty()) {
            smallCard.setVisibility(View.GONE);
            return;
        }
        smallCard.setVisibility(View.VISIBLE);
        int i = 0;
        for (Ledger.FreqStat f : list) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, dp(8), 0, dp(8));

            LinearLayout left = new LinearLayout(this);
            left.setOrientation(LinearLayout.VERTICAL);
            left.setLayoutParams(new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView name = new TextView(this);
            name.setText(f.name);
            name.setTextSize(12f);
            name.setTextColor(getColor(R.color.ink));
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            left.addView(name);

            TextView meta = new TextView(this);
            meta.setText(f.count + " 笔 · 均 ¥" + MainActivity.money(f.avg()));
            meta.setTextSize(10f);
            meta.setTextColor(getColor(R.color.ink3));
            meta.setPadding(0, dp(3), 0, 0);
            left.addView(meta);

            row.addView(left);

            TextView num = new TextView(this);
            num.setText(MainActivity.money(f.cents));
            num.setTextSize(12f);
            num.setTextColor(getColor(i == 0 ? R.color.gold : R.color.ink2));
            row.addView(num);

            smallList.addView(row);
        }
    }

    /**
     * 数据从哪来、核到哪一天、哪里可能是空的。给状态，不给百分比——
     * 我们不知道用户实际花了几笔，任何精确到个位的「覆盖率」都是编的。
     */
    private String coverageText(Ledger db) {
        int cov = db.coverage(from, to);
        int bill = db.billBackedCount(from, to);
        int pending = db.refundPendingCount(from, to);
        StringBuilder sb = new StringBuilder();

        if (cov == 2) {
            sb.append("这个月有 ").append(bill).append(" 笔同时被官方账单确认过，其余来自付款通知。\n")
                    .append("账单覆盖到的地方，金额是平台自己的流水，比通知准。");
        } else if (cov == 1) {
            sb.append("这个月全部来自付款通知，还没有用官方账单校准。\n")
                    .append("微信前台扫码、花呗白条这类不弹通知的支出不会出现在这里。");
        } else {
            sb.append("这个月还没有可统计的记录。");
        }

        // 核对范围：说清楚「哪家核到哪天」，而不是含糊地说「已校准」
        List<Ledger.Recon> rs = db.latestRecon();
        if (rs.isEmpty()) {
            sb.append("\n\n还没有导入过官方账单，所以这个月可能少了通知不弹的那几笔。")
                    .append("设置 → 导入平台账单可以补。");
        } else {
            sb.append("\n\n核对范围：");
            for (int i = 0; i < rs.size(); i++) {
                Ledger.Recon r = rs.get(i);
                if (i > 0) sb.append("；");
                sb.append(r.source).append("账单核到 ").append(dayText(r.periodEnd));
                if (System.currentTimeMillis() - r.periodEnd > 35L * 24 * 3600 * 1000) {
                    sb.append("（有点旧了）");
                }
            }
            sb.append("。这段时间以外的，只有通知记下的部分。");
        }

        if (pending > 0) {
            sb.append("\n\n另有 ").append(pending).append(" 笔退款没挂上原消费——")
                    .append("通知里没带商户名，不好猜是哪一单。导一次账单能让它们对上。");
        }
        return sb.toString();
    }

    private String dayText(long ts) {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy.M.d", Locale.CHINA);
        return f.format(new java.util.Date(ts));
    }

    private void addCatRow(final Ledger.Stat s, long sum, boolean top, Ledger.Delta delta) {
        View row = LayoutInflater.from(this).inflate(R.layout.item_cat, catList, false);
        TextView name = row.findViewById(R.id.name);
        TextView amount = row.findViewById(R.id.amount);
        TextView pctv = row.findViewById(R.id.pct);
        TextView deltaView = row.findViewById(R.id.delta);
        View fill = row.findViewById(R.id.fill);
        View rest = row.findViewById(R.id.rest);

        name.setText(s.category);
        amount.setText(MainActivity.money(s.cents));
        amount.setTextColor(getColor(top ? R.color.gold : R.color.ink));
        // 全额退完的分类金额会是 0 或负数，比例条按绝对值画，否则条会反向或者消失
        long mag = Math.abs(s.cents);
        pctv.setText(pct(mag, sum));

        if (delta != null && delta.diff() != 0) {
            String what = delta.diff() > 0 ? "比上月多" : "比上月少";
            deltaView.setText(what + " ¥" + MainActivity.money(Math.abs(delta.diff())));
            deltaView.setVisibility(View.VISIBLE);
        } else {
            deltaView.setVisibility(View.GONE);
        }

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