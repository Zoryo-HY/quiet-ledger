package com.zoryo.quietledger;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/** 支出结构：一眼看出这个月的钱主要花在哪类上 */
public class CategoryActivity extends Activity {

    private TextView monthLabel, total, subtitle, legendNeed, legendFlex, insight, prevMonth, nextMonth;
    private View segNeed, segFlex;
    private LinearLayout catList;
    private int monthOffset;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_category);

        monthLabel = findViewById(R.id.monthLabel);
        prevMonth = findViewById(R.id.prevMonth);
        nextMonth = findViewById(R.id.nextMonth);
        total = findViewById(R.id.total);
        subtitle = findViewById(R.id.subtitle);
        legendNeed = findViewById(R.id.legendNeed);
        legendFlex = findViewById(R.id.legendFlex);
        insight = findViewById(R.id.insight);
        segNeed = findViewById(R.id.segNeed);
        segFlex = findViewById(R.id.segFlex);
        catList = findViewById(R.id.catList);

        findViewById(R.id.tabDetail).setOnClickListener(v -> finish());
        findViewById(R.id.tabSettings).setOnClickListener(v ->
                startActivity(new Intent(this, SettingsActivity.class)));

        prevMonth.setOnClickListener(v -> shiftMonth(-1));
        nextMonth.setOnClickListener(v -> shiftMonth(1));
    }

    private void shiftMonth(int delta) {
        int next = monthOffset + delta;
        if (next > 0) return;
        monthOffset = next;
        getSharedPreferences("app", MODE_PRIVATE).edit().putInt("month_offset", monthOffset).apply();
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        SharedPreferences sp = getSharedPreferences("app", MODE_PRIVATE);
        if (sp.getBoolean("secure", true)) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }
        refresh();
    }

    private void refresh() {
        monthOffset = getSharedPreferences("app", MODE_PRIVATE).getInt("month_offset", 0);
        if (monthOffset > 0) monthOffset = 0;

        long from = Range.start(monthOffset);
        long to = Range.end(monthOffset);
        String label = Range.label(monthOffset);

        monthLabel.setText(Range.title(monthOffset) + " · 支出结构");
        nextMonth.setEnabled(monthOffset < 0);
        nextMonth.setAlpha(monthOffset < 0 ? 1f : 0.35f);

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

        if (sum <= 0) {
            subtitle.setText(label + "还没有记录");
            legendNeed.setText("必需 0.00");
            legendFlex.setText("非必需 0.00");
            insight.setText("等微信、支付宝付几笔，这里就会出现分类占比。");
            setWeight(segNeed, 1);
            setWeight(segFlex, 1);
            return;
        }

        subtitle.setText(stats.size() + " 个分类 · 共 " + count + " 笔");

        long need = 0, flex = 0;
        for (Ledger.Stat s : stats) {
            if (Rules.isNeed(s.category)) need += s.cents;
            else flex += s.cents;
        }
        setWeight(segNeed, Math.max(1, (int) Math.round(need * 1000.0 / sum)));
        setWeight(segFlex, Math.max(1, (int) Math.round(flex * 1000.0 / sum)));
        legendNeed.setText("必需 ¥" + MainActivity.money(need) + " · " + pct(need, sum));
        legendFlex.setText("非必需 ¥" + MainActivity.money(flex) + " · " + pct(flex, sum));

        Ledger.Stat top = stats.get(0);
        StringBuilder sb = new StringBuilder();
        sb.append(top.category).append(" ¥").append(MainActivity.money(top.cents))
                .append("，占 ").append(pct(top.cents, sum)).append("，是最大的一头。");
        if (flex > 0 && need > 0) {
            sb.append("\n躲不掉的部分占 ").append(pct(need, sum))
                    .append("，剩下 ").append(pct(flex, sum)).append(" 是自己花掉的。");
        }
        insight.setText(sb.toString());

        for (int i = 0; i < stats.size(); i++) {
            addCatRow(stats.get(i), sum, i == 0, from, to);
        }
    }

    private void addCatRow(final Ledger.Stat s, final long sum, boolean first, final long from, final long to) {
        View row = LayoutInflater.from(this).inflate(R.layout.item_cat, catList, false);
        TextView icon = row.findViewById(R.id.icon);
        TextView name = row.findViewById(R.id.name);
        TextView sub = row.findViewById(R.id.sub);
        TextView amount = row.findViewById(R.id.amount);
        TextView pctv = row.findViewById(R.id.pct);
        View fill = row.findViewById(R.id.fill);
        View rest = row.findViewById(R.id.rest);

        boolean need = Rules.isNeed(s.category);
        icon.setText(Rules.glyph(s.category));
        icon.setTextColor(Rules.colorOfGlyph(s.category));
        if (icon.getBackground() instanceof GradientDrawable) {
            GradientDrawable g = (GradientDrawable) icon.getBackground().mutate();
            g.setColor(Rules.color(s.category));
            icon.setBackground(g);
        }

        name.setText(s.category);
        sub.setText(s.count + " 笔 · " + (need ? "躲不掉" : "非必需"));
        amount.setText(MainActivity.money(s.cents));
        pctv.setText(pct(s.cents, sum));

        fill.setBackgroundResource(need ? R.drawable.bg_bar_need : R.drawable.bg_bar_flex);
        int w = Math.max(1, (int) Math.round(s.cents * 1000.0 / sum));
        setWeight(fill, w);
        setWeight(rest, Math.max(1, 1000 - w));

        row.setOnClickListener(v -> showMerchants(s.category, from, to));
        catList.addView(row);
    }

    private void showMerchants(String category, long from, long to) {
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
        new AlertDialog.Builder(this)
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

    private static int monthOf(long ts) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ts);
        return c.get(Calendar.MONTH) + 1;
    }

    private static long monthStart(long ts) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ts);
        c.set(Calendar.DAY_OF_MONTH, 1);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }
}