package com.zoryo.quietledger;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 统计。数据自己说话：一根每日柱状、一张分类排行、一张商户排行、一句和上月的对比。
 * 全程黑白，赭金只落在最高值和今天。
 */
public class CategoryActivity extends BaseActivity {

    private TextView monthLabel, total, subtitle, prevMonth, nextMonth;
    private TextView coverageText, evidenceToggle, linkPendingRefunds;
    private android.widget.ScrollView scroll;
    private LinearLayout insightBox, cardCat, cardMerchant, cardChart, gapActions;
    private DayChart chart;
    private LinearLayout catList, merchantList, habitCard, weekdayBox, periodBox, smallCard, smallList;
    private LinearLayout fixedCard, fixedList;
    /** 依据默认收起：第一屏只有月报，点结论或点「展开依据」才看到数据 */
    private boolean evidenceOpen;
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
        scroll = findViewById(R.id.scroll);
        insightBox = findViewById(R.id.insightBox);
        cardCat = findViewById(R.id.cardCat);
        cardMerchant = findViewById(R.id.cardMerchant);
        cardChart = findViewById(R.id.cardChart);
        coverageText = findViewById(R.id.coverageText);
        gapActions = findViewById(R.id.gapActions);
        linkPendingRefunds = findViewById(R.id.linkPendingRefunds);
        evidenceToggle = findViewById(R.id.evidenceToggle);
        evidenceToggle.setOnClickListener(v -> toggleEvidence());
        chart = findViewById(R.id.chart);
        catList = findViewById(R.id.catList);
        merchantList = findViewById(R.id.merchantList);
        habitCard = findViewById(R.id.habitCard);
        weekdayBox = findViewById(R.id.weekdayBox);
        periodBox = findViewById(R.id.periodBox);
        smallCard = findViewById(R.id.smallCard);
        smallList = findViewById(R.id.smallList);
        fixedCard = findViewById(R.id.fixedCard);
        fixedList = findViewById(R.id.fixedList);

        findViewById(R.id.back).setOnClickListener(v -> finish());
        findViewById(R.id.tabLedger).setOnClickListener(v -> finish());
        findViewById(R.id.tabSettings).setOnClickListener(v ->
                startActivity(new Intent(this, SettingsActivity.class)));

        prevMonth.setOnClickListener(v -> shiftMonth(-1));
        nextMonth.setOnClickListener(v -> shiftMonth(1));

        // 缺口要有出口：一个去认领退款，一个去补记漏掉的那笔
        linkPendingRefunds.setOnClickListener(v -> RefundActivity.open(this));
        findViewById(R.id.linkAddMissing).setOnClickListener(v ->
                startActivity(new Intent(this, AddActivity.class)));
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
        showInsights(db, prevFrom, prevTo);

        String cov = coverageText(db);
        coverageText.setText(cov);
        // 有待关联的退款才给这个入口；没有就别在版面上留一个点了没反应的字
        linkPendingRefunds.setVisibility(
                db.refundPendingTotal() > 0 ? View.VISIBLE : View.GONE);

        if (count == 0) {
            subtitle.setText(label + "还没有记录");
            addHint(catList, "等消费通知进来，这里会长出分类排行。");
            addHint(merchantList, "还没有可排的商户。");
            habitCard.setVisibility(View.GONE);
            smallCard.setVisibility(View.GONE);
            applyEvidenceState();
            return;
        }

        long avg = sum / Math.max(1, elapsed);
        subtitle.setText(count + " 笔 · 日均 " + MainActivity.money(avg));

        // 分类行不是每个都配一句环比。上月整月没账时，五个分类全会写成「比上月多」，
        // 等于把「从 0 到有」当成增长，读起来像五条一样的噪音。
        // 只挑变化最明显的两条说，其余只留金额和占比。
        java.util.Set<String> notable = notableDeltas(prevSum, deltas);
        for (int i = 0; i < stats.size(); i++) {
            String cat = stats.get(i).category;
            addCatRow(stats.get(i), posSum, i == 0, notable.contains(cat) ? deltaOf(deltas, cat) : null);
        }

        showFixed(db);
        showHabit(db);
        showSmall(db);

        List<Ledger.MerchantStat> tops = db.merchantsOf(null, from, to, 5);
        for (int i = 0; i < tops.size(); i++) {
            addMerchantRow(tops.get(i), i == 0);
        }
        if (tops.isEmpty()) addHint(merchantList, "还没有可排的商户。");
        applyEvidenceState();
    }

    /**
     * 依据区的开合。
     *
     * <p>默认收起——第一屏只留月报，这是"先结论后证据"的界面形态：
     * 想知道依据，点结论那句话，或者点下面那行"展开依据"。
     * 展开时重新跑一遍 refresh，让固定支出、什么时候花这些区块按自己的规则决定显示与否；
     * 收起时统一 GONE，不再逐个记账谁本来该显示。
     */
    private void applyEvidenceState() {
        // 每次都现取字段，不要在 onCreate 里预先存一份数组——
        // 那份数组是在 findViewById 还没跑完时建的，固定支出这些会是 null 被静默跳过
        View[] always = {cardCat, cardChart, cardMerchant, coverageText, gapActions};
        // 固定支出 / 什么时候花 / 小额高频有没有内容，由各自的 show 方法判定，这里不去覆盖
        View[] conditional = {fixedCard, habitCard, smallCard};
        if (!evidenceOpen) {
            for (View v : always) if (v != null) v.setVisibility(View.GONE);
            for (View v : conditional) if (v != null) v.setVisibility(View.GONE);
            evidenceToggle.setText("展开依据：分类 · 每日 · 商户 · 数据完整度 ⌄");
            return;
        }
        // 展开时必须显式恢复：这几个区块没有自己的显示逻辑，只被这里 GONE 过
        for (View v : always) if (v != null) v.setVisibility(View.VISIBLE);
        evidenceToggle.setText("收起依据 ⌃");
    }

    private void toggleEvidence() {
        evidenceOpen = !evidenceOpen;
        if (evidenceOpen) {
            refresh();
        } else {
            applyEvidenceState();
            scroll.smoothScrollTo(0, 0);
        }
    }

    /**
     * 固定支出卡片。
     *
     * <p>它是「换个角度看同一批账」，不是另一个总额。卡片上写的是「这些钱是每月固定要花的」，
     * 上面的总支出和分类排行照旧把它们算在里面。所以识别错了也不会让任何数字出错，
     * 最坏情况是某一项归错了栏，点一下就能改回来。
     *
     * <p>三种状态：待确认（列出来问一句）、已确认（计入合计）、已排除（以后不再问）。
     * 排除是永久的——同一个商户同一个金额不会再冒出来烦人。
     */
    private void showFixed(Ledger db) {
        fixedList.removeAllViews();

        // 第一次进分析页、账本刚建立时先算一遍。有结论之后就不再自动重扫，
        // 免得每次翻页都在后台扫全表；数据变了走卡片右下角的「重新识别」
        if (!db.hasFixed() && db.total() > 0) db.scanFixed();

        List<Ledger.Fixed> done = db.confirmedFixed();
        List<Ledger.Fixed> todo = db.pendingFixed();
        android.util.Log.i("QLFixed", "showFixed: hasFixed=" + db.hasFixed()
                + " done=" + done.size() + " todo=" + todo.size() + " total=" + db.total());
        if (done.isEmpty() && todo.isEmpty()) {
            fixedCard.setVisibility(View.GONE);
            return;
        }
        fixedCard.setVisibility(View.VISIBLE);

        if (!done.isEmpty()) {
            fixedList.addView(fixedHead("每月固定 ¥" + MainActivity.money(db.sumConfirmedFixed())));
            for (Ledger.Fixed f : done) fixedList.addView(fixedRow(db, f));
        }
        if (!todo.isEmpty()) {
            long sum = 0;
            for (Ledger.Fixed f : todo) sum += f.cents;
            fixedList.addView(fixedHead("还有 " + todo.size() + " 项待确认 · 合计 ¥"
                    + MainActivity.money(sum)));
            for (Ledger.Fixed f : todo) fixedList.addView(fixedRow(db, f));
        }
        fixedList.addView(fixedFoot(db));
    }

    private View fixedHead(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(12);
        t.setTextColor(getColor(R.color.ink3));
        t.setPadding(0, dp(5), 0, dp(3));
        return t;
    }

    private View fixedRow(final Ledger db, final Ledger.Fixed f) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        row.addView(left, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView name = new TextView(this);
        name.setText(f.merchant);
        name.setTextSize(14);
        name.setTextColor(getColor(R.color.ink));
        left.addView(name);

        StringBuilder sb = new StringBuilder();
        if (f.category != null && !f.category.isEmpty()) sb.append(f.category).append(" · ");
        sb.append("连续 ").append(f.months).append(" 个月 · ¥").append(MainActivity.money(f.cents));
        TextView meta = new TextView(this);
        meta.setText(sb.toString());
        meta.setTextSize(11);
        meta.setTextColor(getColor(R.color.ink3));
        meta.setPadding(0, dp(2), 0, 0);
        left.addView(meta);

        if (f.state == Ledger.FIXED_PENDING) {
            row.addView(pill("确认", v -> {
                db.setFixedState(f.id, Ledger.FIXED_CONFIRMED);
                Toast.makeText(this, "已计入固定支出，总额不变", Toast.LENGTH_SHORT).show();
                refresh();
            }));
            row.addView(pill("不是", v -> {
                db.setFixedState(f.id, Ledger.FIXED_REJECTED);
                Toast.makeText(this, "已排除，以后不再问", Toast.LENGTH_SHORT).show();
                refresh();
            }));
        } else if (f.state == Ledger.FIXED_CONFIRMED) {
            // 认错了能改回来。人总会手滑，不给退路的确认算不上确认
            row.addView(pill("撤回", v -> {
                db.setFixedState(f.id, Ledger.FIXED_PENDING);
                Toast.makeText(this, "已撤回，重新放回待确认", Toast.LENGTH_SHORT).show();
                refresh();
            }));
        }
        return row;
    }

    private View fixedFoot(final Ledger db) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(2));

        TextView note = new TextView(this);
        note.setText("只是分类视角，总额不变");
        note.setTextSize(10);
        note.setTextColor(getColor(R.color.ink3));
        row.addView(note, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView again = new TextView(this);
        again.setText("重新识别");
        again.setTextSize(11);
        again.setTextColor(getColor(R.color.gold));
        again.setPadding(dp(8), dp(4), 0, dp(4));
        again.setOnClickListener(v -> {
            int n = db.scanFixed();
            Toast.makeText(this, n > 0 ? "找到 " + n + " 项新的" : "没有新的候选",
                    Toast.LENGTH_SHORT).show();
            refresh();
        });
        row.addView(again);
        return row;
    }

    private TextView pill(String text, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(12);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(11), dp(5), dp(11), dp(5));
        t.setTextColor(getColor(R.color.ink));
        t.setBackgroundResource(R.drawable.ql_pill);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(6);
        t.setLayoutParams(lp);
        t.setOnClickListener(l);
        return t;
    }

    private static Ledger.Delta deltaOf(List<Ledger.Delta> list, String category) {
        for (Ledger.Delta d : list) {
            if (d.category.equals(category)) return d;
        }
        return null;
    }

    /**
     * 哪些分类配得上一句环比说明。
     *
     * <p>两个门槛都是必要的：上月整月没账的时候（prevSum &lt;= 0）一句都不给，
     * 因为「从 0 到有」不是增长，只是刚开始用；有上月数据时，也要变化够大才算数，
     * 一块钱的波动不值得占一行。
     */
    private static java.util.Set<String> notableDeltas(long prevSum, List<Ledger.Delta> deltas) {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (prevSum <= 0) return out;
        List<Ledger.Delta> tmp = new java.util.ArrayList<>(deltas);
        Collections.sort(tmp, (a, b) -> Long.compare(Math.abs(b.diff()), Math.abs(a.diff())));
        for (Ledger.Delta d : tmp) {
            if (out.size() >= 2) break;
            // 变化至少 20 块，或者相当于这个分类本月金额的四分之一，才值得说一句
            long bar = Math.max(2000, Math.abs(d.cur) / 4);
            if (Math.abs(d.diff()) >= bar) out.add(d.category);
        }
        return out;
    }

    /**
     * 第一层：三句话。变了什么 / 为什么变 / 哪里可能记漏了。
     *
     * <p>不套卡片、不加色块：靠字号层级和细线分隔把结论立起来。
     * 结论由 {@link Insight} 算，算不出来就直接写「暂时无法比较」，
     * 绝不为填满版面造一条洞察。
     */
    private void showInsights(Ledger db, long prevFrom, long prevTo) {
        insightBox.removeAllViews();
        List<Insight.Line> lines = Insight.build(db, from, to, prevFrom, prevTo, monthOffset == 0);
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) insightBox.addView(hairline());
            insightBox.addView(insightRow(lines.get(i)));
        }
    }

    private View hairline() {
        View v = new View(this);
        v.setBackgroundColor(getColor(R.color.line));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 1);
        v.setLayoutParams(lp);
        return v;
    }

    private View insightRow(final Insight.Line l) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(18), 0, dp(18));

        TextView label = new TextView(this);
        label.setText(l.label);
        label.setTextSize(10f);
        label.setTextColor(getColor(R.color.ink3));
        label.setLetterSpacing(0.24f);
        box.addView(label);

        TextView body = new TextView(this);
        body.setText(l.body);
        // 结论是主角：17sp，行距拉开；不足样本的那句用次一级的墨色，避免和真结论抢注意力
        body.setTextSize(17f);
        body.setTextColor(getColor(l.gated ? R.color.ink2 : R.color.ink));
        body.setLineSpacing(dp(8), 1f);
        body.setPadding(0, dp(11), 0, 0);
        box.addView(body);

        if (!l.gated) {
            TextView action = new TextView(this);
            action.setText(l.actionText());
            action.setTextSize(12f);
            action.setTextColor(getColor(R.color.gold));
            action.setLetterSpacing(0.02f);
            action.setPadding(0, dp(11), 0, 0);
            box.addView(action);

            // 结论必须能追溯：点进去就是支撑这句话的那一段证据
            box.setOnClickListener(v -> jumpTo(l.target));
        }
        return box;
    }

    /** 滚到证据区。依据还收着就先展开；展开后等一帧再算坐标，否则拿到的是收起时的位置 */
    private void jumpTo(int target) {
        boolean needExpand = !evidenceOpen;
        if (needExpand) {
            evidenceOpen = true;
            refresh();
            scroll.post(() -> scrollToTarget(target));
        } else {
            scrollToTarget(target);
        }
    }

    /** offset 用窗口坐标算，避免逐层累加 getTop() 出错 */
    private void scrollToTarget(int target) {
        View v = target == Insight.T_CHANGE ? cardCat
                : target == Insight.T_WHY ? cardMerchant : coverageText;
        if (v == null) return;
        int[] a = new int[2];
        scroll.getLocationInWindow(a);
        int[] b = new int[2];
        v.getLocationInWindow(b);
        scroll.smoothScrollTo(0, Math.max(0, scroll.getScrollY() + (b[1] - a[1]) - dp(14)));
        v.animate().alpha(0.5f).setDuration(120).withEndAction(
                () -> v.animate().alpha(1f).setDuration(320).start()).start();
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
            sb.append("这个月有 ").append(bill).append(" 笔同时被官方账单确认过，其余来自付款通知或手记。\n")
                    .append("账单覆盖到的地方，金额是平台自己的流水，比通知准。");
        } else if (cov == 1) {
            sb.append("这个月还没用官方账单校准过。\n")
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
            String text;
            if (delta.prev <= 0) {
                // 上月这个分类一分钱都没有。写「比上月多」是在把「从无到有」当增长，
                // 五个分类齐刷刷这么写，看着像系统在夸你多花了钱
                text = "上月没有";
            } else if (delta.diff() > 0) {
                text = "比上月多 ¥" + MainActivity.money(delta.diff());
            } else {
                text = "比上月少 ¥" + MainActivity.money(-delta.diff());
            }
            deltaView.setText(text);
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