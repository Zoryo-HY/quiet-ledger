package com.zoryo.quietledger;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

public class MainActivity extends Activity {

    private TextView monthLabel, total, subtitle, statusChip, listHint, prevMonth, nextMonth;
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
        statusChip = findViewById(R.id.statusChip);
        listHint = findViewById(R.id.listHint);
        list = findViewById(R.id.list);
        warnBanner = findViewById(R.id.warnBanner);

        monthOffset = prefs().getInt("month_offset", 0);
        if (monthOffset > 0) monthOffset = 0;

        prevMonth.setOnClickListener(v -> shiftMonth(-1));
        nextMonth.setOnClickListener(v -> shiftMonth(1));

        findViewById(R.id.tabSettings).setOnClickListener(v ->
                startActivity(new Intent(MainActivity.this, SettingsActivity.class)));

        findViewById(R.id.tabCategory).setOnClickListener(v ->
                startActivity(new Intent(MainActivity.this, CategoryActivity.class)));

        warnBanner.setOnClickListener(v -> openListenerSettings());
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
        int off = prefs().getInt("month_offset", monthOffset);
        monthOffset = Math.min(0, off);
        refresh();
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
        if (next > 0) return;   // 还没到的月份没必要翻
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
        nextMonth.setAlpha(monthOffset < 0 ? 1f : 0.35f);
        total.setText(money(sum));

        boolean on = listenerOn();
        warnBanner.setVisibility(on ? View.GONE : View.VISIBLE);

        long last = db.lastCapturedTs();
        if (!on) {
            statusChip.setText("未开启");
        } else if (last <= 0) {
            statusChip.setText("等第一笔");
        } else {
            statusChip.setText(ago(last) + "抓到");
        }

        String label = Range.label(monthOffset);
        if (count == 0) {
            subtitle.setText(label + "还没有记录");
        } else {
            subtitle.setText(label + " " + count + " 笔 · 全部自动采集");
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
                addRow(id, merchant, d, category, channel, cents, kind, suspect, note, inExpense);
                rows++;
            }
        } finally {
            cur.close();
        }

        if (rows == 0) {
            addEmpty();
            listHint.setText("");
        } else {
            listHint.setText(rows + " 条 · 长按可改");
        }
    }

    private void addDayHeader(String day, long ts) {
        TextView tv = new TextView(this);
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ts);
        String week = WEEK[c.get(Calendar.DAY_OF_WEEK)];
        tv.setText(day + " · " + week);
        tv.setTextSize(11f);
        tv.setTextColor(getColor(R.color.ink3));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(16);
        lp.bottomMargin = dp(2);
        lp.leftMargin = dp(6);
        tv.setLayoutParams(lp);
        list.addView(tv);
    }

    private void addRow(final long id, final String merchant, Date d, String category, String channel,
                        int cents, int kind, boolean suspect, String note, boolean inExpense) {
        View row = LayoutInflater.from(this).inflate(R.layout.item_txn, list, false);
        TextView icon = row.findViewById(R.id.icon);
        TextView m = row.findViewById(R.id.merchant);
        TextView me = row.findViewById(R.id.meta);
        TextView amt = row.findViewById(R.id.amount);

        icon.setText(Rules.glyph(category));
        icon.setTextColor(Rules.colorOfGlyph(category));
        if (icon.getBackground() instanceof GradientDrawable) {
            GradientDrawable g = (GradientDrawable) icon.getBackground().mutate();
            g.setColor(Rules.color(category));
            icon.setBackground(g);
        }

        StringBuilder meta = new StringBuilder();
        meta.append(hm.format(d)).append(" · ").append(category).append(" · ").append(channel);
        if (suspect) meta.append(" · 疑似重复");
        if (!inExpense) meta.append(" · 不计入");
        if (note != null && !note.isEmpty()) meta.append(" · ").append(note);

        m.setText(merchant);
        me.setText(meta.toString());
        if (suspect) {
            me.setTextColor(getColor(R.color.amber));
        }
        if (!inExpense || kind == 1) {
            amt.setText(money(cents));
            amt.setTextColor(getColor(R.color.ink3));
        } else {
            amt.setText("-" + money(cents));
            amt.setTextColor(getColor(R.color.ink));
        }
        row.setOnLongClickListener(v -> {
            edit(id, merchant, category, note, inExpense);
            return true;
        });
        list.addView(row);
    }

    /** 长按一笔：改分类、写备注、决定算不算支出 */
    private void edit(final long id, final String merchant, final String category,
                      final String note, final boolean inExpense) {
        String state = "分类：" + category
                + "\n备注：" + (note == null || note.isEmpty() ? "（空）" : note)
                + "\n计入支出：" + (inExpense ? "是" : "否");
        String[] items = {"改分类", "写备注", inExpense ? "不算支出" : "算作支出"};
        new AlertDialog.Builder(this)
                .setTitle(merchant)
                .setMessage(state)
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        fixCategory(id, merchant, category);
                    } else if (which == 1) {
                        editNote(id, note);
                    } else {
                        Ledger.get(this).setInExpense(id, !inExpense);
                        refresh();
                        Toast.makeText(this, inExpense ? "已设为不计入支出" : "已设为计入支出",
                                Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void editNote(final long id, String current) {
        final EditText et = new EditText(this);
        et.setText(current == null ? "" : current);
        et.setHint("比如：给妹妹的生活费、公司能报");
        et.setMaxLines(3);
        et.setPadding(dp(4), dp(4), dp(4), dp(4));
        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(22), dp(6), dp(22), 0);
        box.addView(et);
        new AlertDialog.Builder(this)
                .setTitle("备注")
                .setMessage("只有这台手机能看懂，会跟商户名一起加密。")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    Ledger.get(this).setNote(id, et.getText().toString());
                    refresh();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 长按一笔改分类，改过的商户名会被记住 */
    private void fixCategory(final long id, final String merchant, final String current) {
        final String[] names = Rules.names();
        int checked = 0;
        for (int i = 0; i < names.length; i++) {
            if (names[i].equals(current)) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle("这笔算哪类？")
                .setSingleChoiceItems(names, checked, (d, which) -> {
                    String cat = names[which];
                    Ledger db = Ledger.get(this);
                    db.setCategory(id, cat);
                    db.remember(merchant, cat);
                    d.dismiss();
                    refresh();
                    Toast.makeText(this, "已改成「" + cat + "」，同类商户下次自动归这里", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void addEmpty() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(40), dp(22), dp(20));

        TextView t = new TextView(this);
        t.setText("还没有记录");
        t.setTextSize(15f);
        t.setTextColor(getColor(R.color.ink2));
        t.getPaint().setFakeBoldText(true);
        box.addView(t);

        TextView d = new TextView(this);
        d.setText("去微信付一笔，几秒后账就会自己出现在这里。\n想先看看界面，可以去设置里插几条示例。");
        d.setTextSize(12f);
        d.setTextColor(getColor(R.color.ink3));
        d.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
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