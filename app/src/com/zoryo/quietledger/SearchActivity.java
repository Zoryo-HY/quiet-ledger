package com.zoryo.quietledger;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 搜索。
 *
 * <p>商户名是加密存的，SQL 的 LIKE 用不上，所以关键词只能拉进内存比（见 Ledger.search）。
 * 其余条件都压到 SQL 里，能少拉一条是一条。
 *
 * <p>条件一改就重查，但键盘每敲一下都查一遍太浪费，所以加了 250ms 的防抖：
 * 手停下来才真去查。
 */
public class SearchActivity extends BaseActivity {

    private static final long DEBOUNCE_MS = 250L;
    /** 结果上限。宁可提示「只显示前 500 笔」，也不要一次往 ScrollView 里塞几千行 */
    private static final int LIMIT = 500;

    private static final String[] RANGE_LABEL = {"全部", "本月", "上月", "近三月"};

    private EditText kw, minYuan, maxYuan;
    private LinearLayout rangeChips, catChips, results;
    private TextView pendingMark, summary;
    private final List<TextView> rangePills = new ArrayList<>();
    private final List<TextView> catPills = new ArrayList<>();

    private int rangeIndex;
    private String category;
    private boolean pendingOnly;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable query = this::runQuery;
    private final SimpleDateFormat stamp = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_search);

        kw = findViewById(R.id.kw);
        minYuan = findViewById(R.id.minYuan);
        maxYuan = findViewById(R.id.maxYuan);
        rangeChips = findViewById(R.id.rangeChips);
        catChips = findViewById(R.id.catChips);
        results = findViewById(R.id.results);
        pendingMark = findViewById(R.id.pendingMark);
        summary = findViewById(R.id.summary);

        findViewById(R.id.back).setOnClickListener(v -> finish());
        findViewById(R.id.clearAllFilters).setOnClickListener(v -> clearFilters());
        findViewById(R.id.pendingRow).setOnClickListener(v -> {
            pendingOnly = !pendingOnly;
            paintPending();
            schedule();
        });

        buildRangeChips();
        buildCatChips();

        TextWatcher w = new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                schedule();
            }
        };
        kw.addTextChangedListener(w);
        minYuan.addTextChangedListener(w);
        maxYuan.addTextChangedListener(w);

        paintPending();
        // 进来先给一屏最近的钱，别让人对着空白猜这里能搜什么
        runQuery();
    }

    @Override
    protected void onResume() {
        super.onResume();
        applySecure();
    }

    /** 打字停下来再查，别每敲一个字扫一遍库 */
    private void schedule() {
        handler.removeCallbacks(query);
        handler.postDelayed(query, DEBOUNCE_MS);
    }

    private void buildRangeChips() {
        for (int i = 0; i < RANGE_LABEL.length; i++) {
            final int idx = i;
            TextView t = chip(RANGE_LABEL[i]);
            t.setOnClickListener(v -> {
                rangeIndex = idx;
                paintRange();
                schedule();
            });
            rangeChips.addView(t);
            rangePills.add(t);
        }
        paintRange();
    }

    /** 分类芯片按近半年的实际花销排序，不列那些一次都没出现过的 */
    private void buildCatChips() {
        catPills.clear();
        catChips.removeAllViews();

        TextView none = chip("不限");
        none.setOnClickListener(v -> {
            category = null;
            paintCat();
            schedule();
        });
        catChips.addView(none);
        catPills.add(none);

        long from = Range.start(-5);
        long to = Range.end(0);
        List<Ledger.Stat> stats = Ledger.get(this).stats(from, to);
        int n = 0;
        for (Ledger.Stat s : stats) {
            if (n >= 8) break;
            if (s.category == null || s.category.isEmpty()) continue;
            final String c = s.category;
            TextView t = chip(c);
            t.setOnClickListener(v -> {
                category = c;
                paintCat();
                schedule();
            });
            catChips.addView(t);
            catPills.add(t);
            n++;
        }
        paintCat();
    }

    private TextView chip(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(12);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(11), dp(5), dp(11), dp(5));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(6);
        t.setLayoutParams(lp);
        return t;
    }

    private void paintRange() {
        for (int i = 0; i < rangePills.size(); i++) {
            boolean on = i == rangeIndex;
            paintChip(rangePills.get(i), on);
        }
    }

    private void paintCat() {
        for (TextView t : catPills) {
            boolean on = category == null
                    ? "不限".contentEquals(t.getText())
                    : category.contentEquals(t.getText());
            paintChip(t, on);
        }
    }

    private void paintChip(TextView t, boolean on) {
        t.setBackgroundResource(on ? R.drawable.ql_chip_on : R.drawable.ql_chip_off);
        t.setTextColor(getColor(on ? R.color.bg : R.color.ink2));
    }

    private void paintPending() {
        pendingMark.setText(pendingOnly ? "开" : "关");
        pendingMark.setTextColor(getColor(pendingOnly ? R.color.ink : R.color.ink3));
        findViewById(R.id.pendingText).setAlpha(pendingOnly ? 1f : 0.75f);
    }

    private void clearFilters() {
        kw.setText("");
        minYuan.setText("");
        maxYuan.setText("");
        rangeIndex = 0;
        category = null;
        pendingOnly = false;
        paintRange();
        paintCat();
        paintPending();
        schedule();
    }

    private long[] range() {
        switch (rangeIndex) {
            case 1:
                return new long[]{Range.start(0), Range.end(0)};
            case 2:
                return new long[]{Range.start(-1), Range.end(-1)};
            case 3:
                return new long[]{Range.start(-2), Range.end(0)};
            default:
                return new long[]{0, 0};
        }
    }

    /** 「12」当 12 元、「12.5」当 12.5 元；空或写错返回 -1，表示不限 */
    private long yuan(EditText e) {
        String s = e.getText().toString().trim();
        if (s.isEmpty()) return -1;
        try {
            return Math.round(Double.parseDouble(s) * 100);
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    private void runQuery() {
        long[] r = range();
        long min = yuan(minYuan);
        long max = yuan(maxYuan);
        String text = kw.getText().toString();

        List<Ledger.Row> rows = Ledger.get(this).search(
                r[0], r[1], min, max, category, text, pendingOnly, LIMIT);
        render(rows);
    }

    private void render(List<Ledger.Row> rows) {
        results.removeAllViews();

        long spend = 0;
        long refund = 0;
        int counted = 0;
        for (Ledger.Row row : rows) {
            if (row.kind == 2) {
                refund += row.cents;
            } else if (row.inExpense) {
                spend += row.cents;
                counted++;
            }
        }

        if (rows.isEmpty()) {
            summary.setText("没有符合条件的记录。条件放宽松一点再试试。");
            return;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("找到 ").append(rows.size()).append(" 笔");
        if (spend > 0) sb.append(" · 支出 ¥").append(MainActivity.money(spend));
        if (refund > 0) sb.append(" · 退款 ¥").append(MainActivity.money(refund));
        if (rows.size() >= LIMIT) sb.append("（只显示最近 ").append(LIMIT).append(" 笔）");
        summary.setText(sb.toString());

        for (Ledger.Row row : rows) {
            results.addView(resultRow(row));
        }
        // 排序说明放在最后，避免开头堆太多字
        TextView note = new TextView(this);
        note.setText("按时间倒序。点一笔看详情，长按可以改分类和备注。");
        note.setTextSize(11f);
        note.setTextColor(getColor(R.color.ink3));
        note.setPadding(0, dp(10), 0, 0);
        results.addView(note);
    }

    private View resultRow(final Ledger.Row row) {
        View v = LayoutInflater.from(this).inflate(R.layout.item_txn, results, false);
        TextView glyph = v.findViewById(R.id.icon);
        TextView merchant = v.findViewById(R.id.merchant);
        TextView meta = v.findViewById(R.id.meta);
        TextView amount = v.findViewById(R.id.amount);

        String cat = row.category == null || row.category.isEmpty() ? Rules.OTHER : row.category;
        glyph.setText(Rules.glyph(cat));

        StringBuilder sb = new StringBuilder();
        sb.append(cat).append(" · ").append(stamp.format(new Date(row.ts)));
        if (row.kind == 2) sb.append(row.refundOf > 0 ? " · 退款（已关联原账）" : " · 退款（待关联）");
        // 和首页同一套标记规则：只标手打的和账单核对过的
        if ("手动".equals(row.channel)) {
            sb.append(" · 手动");
        } else if (row.merchantSrc == 1) {
            sb.append(" · 已对账单");
        }
        if (!row.inExpense && row.kind != 2) sb.append(" · 不计入");
        if (row.suspect) sb.append(" · 疑似重复");
        if (row.note != null && !row.note.isEmpty()) sb.append(" · ").append(row.note);

        merchant.setText(Rules.merchantLabel(row.merchant));
        meta.setText(sb.toString());

        if (row.kind == 2) {
            amount.setText("+" + MainActivity.money(row.cents));
            amount.setTextColor(getColor(R.color.ink2));
        } else if (!row.inExpense) {
            amount.setText(MainActivity.money(row.cents));
            amount.setTextColor(getColor(R.color.ink3));
        } else {
            amount.setText("−" + MainActivity.money(row.cents));
            amount.setTextColor(getColor(R.color.ink));
        }

        v.setOnClickListener(x -> {
            Intent i = new Intent(this, DetailActivity.class);
            i.putExtra("id", row.id);
            startActivity(i);
        });
        v.setOnLongClickListener(x -> {
            EditPanel.show(this, row.id, row.merchant, row.category, row.note, row.inExpense, this::runQuery);
            return true;
        });
        return v;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}