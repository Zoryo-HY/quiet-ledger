package com.zoryo.quietledger;

import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.os.Bundle;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * 首页 · 账目。
 * 金额是这一页的重心，其余一切都退到后面去。
 */
public class MainActivity extends BaseActivity {

    private TextView monthLabel, total, subtitle, todayTotal, monthCount, statusChip, prevMonth, nextMonth;
    private LinearLayout list, warnBanner;
    /** 0 是本月，-1 是上月 */
    private int monthOffset;

    private final SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.CHINA);
    private final SimpleDateFormat dayHead = new SimpleDateFormat("M 月 d 日", Locale.CHINA);
    private static final String[] WEEK = {"", "周日", "周一", "周二", "周三", "周四", "周五", "周六"};

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        monthLabel = findViewById(R.id.monthLabel);
        prevMonth = findViewById(R.id.prevMonth);
        nextMonth = findViewById(R.id.nextMonth);
        total = findViewById(R.id.total);
        subtitle = findViewById(R.id.subtitle);
        todayTotal = findViewById(R.id.todayTotal);
        monthCount = findViewById(R.id.monthCount);
        statusChip = findViewById(R.id.statusChip);
        list = findViewById(R.id.list);
        warnBanner = findViewById(R.id.warnBanner);

        monthOffset = prefs().getInt("month_offset", 0);
        if (monthOffset > 0) monthOffset = 0;

        prevMonth.setOnClickListener(v -> shiftMonth(-1));
        nextMonth.setOnClickListener(v -> shiftMonth(1));

        findViewById(R.id.openSettings).setOnClickListener(v -> openSettings());
        findViewById(R.id.tabSettings).setOnClickListener(v -> openSettings());
        findViewById(R.id.tabCategory).setOnClickListener(v ->
                startActivity(new Intent(this, CategoryActivity.class)));

        warnBanner.setOnClickListener(v -> openListenerSettings());
    }

    @Override
    protected void onResume() {
        super.onResume();
        applySecure();
        int off = prefs().getInt("month_offset", monthOffset);
        monthOffset = Math.min(0, off);
        refresh();
    }

    private void openSettings() {
        startActivity(new Intent(this, SettingsActivity.class));
    }

    private boolean listenerOn() {
        String flat = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        return flat != null && flat.contains(getPackageName());
    }

    private void openListenerSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        } catch (Exception ignored) {
        }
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
        long from = Range.start(monthOffset);
        long to = Range.end(monthOffset);

        Ledger db = Ledger.get(this);
        long sum = db.sumCents(from, to);
        int count = db.countRange(from, to);

        monthLabel.setText(Range.title(monthOffset));
        nextMonth.setEnabled(monthOffset < 0);
        nextMonth.setAlpha(monthOffset < 0 ? 1f : 0.3f);
        total.setText(money(sum));
        monthCount.setText(String.valueOf(count));

        // 今天花了多少；翻到别的月份就没意义了
        if (monthOffset == 0) {
            Calendar c = Calendar.getInstance();
            c.set(Calendar.HOUR_OF_DAY, 0);
            c.set(Calendar.MINUTE, 0);
            c.set(Calendar.SECOND, 0);
            c.set(Calendar.MILLISECOND, 0);
            long dayStart = c.getTimeInMillis();
            todayTotal.setText(money(db.sumCents(dayStart, dayStart + 86_400_000L)));
        } else {
            todayTotal.setText("—");
        }

        boolean on = listenerOn();
        warnBanner.setVisibility(on ? View.GONE : View.VISIBLE);

        long last = db.lastCapturedTs();
        if (!on) {
            statusChip.setText("未授权");
        } else if (last <= 0) {
            statusChip.setText("等第一笔");
        } else {
            statusChip.setText(ago(last) + "记下");
        }

        String label = Range.label(monthOffset);
        if (count == 0) {
            subtitle.setText(label + "还没有记录");
        } else {
            subtitle.setText(label + " " + count + " 笔 · 自动记录");
        }

        list.removeAllViews();
        Cursor cur = db.recentInRange(from, to, 400);
        int rows = 0;
        String lastDay = null;
        try {
            while (cur.moveToNext()) {
                long id = cur.getLong(0);
                long ts = cur.getLong(1);
                int cents = cur.getInt(2);
                String channel = cur.getString(3);
                String rawMerchant = Crypto.decrypt(cur.getString(4));
                String merchant = rawMerchant == null ? "已加密" : rawMerchant;
                String category = cur.getString(5);
                int kind = cur.getInt(6);
                boolean suspect = cur.getInt(7) == 1;
                String note = Crypto.decrypt(cur.getString(8));
                boolean inExpense = cur.getInt(9) == 1;

                Date d = new Date(ts);
                String dayKey = dayHead.format(d);
                if (!dayKey.equals(lastDay)) {
                    addDayHeader(dayKey, ts);
                    lastDay = dayKey;
                }
                addRow(id, merchant, d, category, cents, kind, suspect, note, inExpense);
                rows++;
            }
        } finally {
            cur.close();
        }

        if (rows == 0) {
            addEmpty();
        }
    }

    private void addDayHeader(String day, long ts) {
        TextView tv = new TextView(this);
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ts);
        String week = WEEK[c.get(Calendar.DAY_OF_WEEK)];
        tv.setText(day + " · " + week);
        tv.setTextSize(10f);
        tv.setTextColor(getColor(R.color.ink3));
        tv.setLetterSpacing(0.14f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(20);
        lp.bottomMargin = dp(2);
        tv.setLayoutParams(lp);
        list.addView(tv);
    }

    private void addRow(final long id, final String merchant, Date d, final String category,
                        int cents, int kind, boolean suspect, final String note, final boolean inExpense) {
        View row = LayoutInflater.from(this).inflate(R.layout.item_txn, list, false);
        TextView glyph = row.findViewById(R.id.icon);
        TextView m = row.findViewById(R.id.merchant);
        TextView meta = row.findViewById(R.id.meta);
        TextView amt = row.findViewById(R.id.amount);

        String cat = category == null || category.isEmpty() ? Rules.OTHER : category;
        glyph.setText(Rules.glyph(cat));

        StringBuilder sb = new StringBuilder();
        sb.append(cat).append(" · ").append(hm.format(d));
        if (kind == 2) sb.append(" · 退款");
        if (!inExpense && kind != 2) sb.append(" · 不计入");
        if (suspect) sb.append(" · 疑似重复");
        if (note != null && !note.isEmpty()) sb.append(" · ").append(note);

        m.setText(merchant);
        meta.setText(sb.toString());

        if (kind == 2) {
            // 退款是钱回来了，符号和颜色都跟支出反着来，一眼能区分
            amt.setText("+" + money(cents));
            amt.setTextColor(getColor(R.color.ink2));
        } else if (!inExpense) {
            amt.setText(money(cents));
            amt.setTextColor(getColor(R.color.ink3));
        } else {
            amt.setText("−" + money(cents));
            amt.setTextColor(getColor(R.color.ink));
        }

        row.setOnClickListener(v -> {
            Intent i = new Intent(MainActivity.this, DetailActivity.class);
            i.putExtra("id", id);
            startActivity(i);
        });
        row.setOnLongClickListener(v -> {
            EditPanel.show(MainActivity.this, id, merchant, category, note, inExpense, this::refresh);
            return true;
        });
        list.addView(row);
    }

    private void addEmpty() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(44), 0, dp(24));

        TextView t = new TextView(this);
        t.setText("这里还没有记录");
        t.setTextSize(14f);
        t.setTextColor(getColor(R.color.ink2));
        box.addView(t);

        TextView d = new TextView(this);
        d.setText("当符合条件的消费通知出现时，记录会自动保存在这里。\n想先看看效果，可以去设置里插几条示例。");
        d.setTextSize(12f);
        d.setTextColor(getColor(R.color.ink3));
        d.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        d.setLayoutParams(lp);
        box.addView(d);

        list.addView(box);
    }

    /** 把时间差说成人话 */
    static String ago(long ts) {
        if (ts <= 0) return "还没";
        long d = System.currentTimeMillis() - ts;
        if (d < 0) d = 0;
        if (d < 60_000L) return "刚刚";
        if (d < 3_600_000L) return (d / 60_000L) + " 分钟前";
        if (d < 86_400_000L) return (d / 3_600_000L) + " 小时前";
        return (d / 86_400_000L) + " 天前";
    }

    static String money(long cents) {
        return String.format(Locale.CHINA, "%,.2f", cents / 100.0);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}