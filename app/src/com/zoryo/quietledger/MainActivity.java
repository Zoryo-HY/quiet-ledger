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
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

public class MainActivity extends Activity {

    private TextView monthLabel, total, subtitle, statusChip, listHint;
    private LinearLayout list, warnBanner;

    private final SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.CHINA);
    private final SimpleDateFormat dayHead = new SimpleDateFormat("M 月 d 日", Locale.CHINA);
    private static final String[] WEEK = {"", "周日", "周一", "周二", "周三", "周四", "周五", "周六"};

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        monthLabel = findViewById(R.id.monthLabel);
        total = findViewById(R.id.total);
        subtitle = findViewById(R.id.subtitle);
        statusChip = findViewById(R.id.statusChip);
        listHint = findViewById(R.id.listHint);
        list = findViewById(R.id.list);
        warnBanner = findViewById(R.id.warnBanner);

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

    private void refresh() {
        long now = System.currentTimeMillis();
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(now);
        int month = c.get(Calendar.MONTH) + 1;
        c.set(Calendar.DAY_OF_MONTH, 1);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        long from = c.getTimeInMillis();

        Ledger db = Ledger.get(this);
        long sum = db.sumCents(from, now);
        int count = db.countRange(from, now);

        monthLabel.setText(month + " 月");
        total.setText(money(sum));

        boolean on = listenerOn();
        statusChip.setText(on ? "自动采集中" : "未开启");
        warnBanner.setVisibility(on ? View.GONE : View.VISIBLE);

        if (count == 0) {
            subtitle.setText("本月还没有记录");
        } else {
            subtitle.setText("本月 " + count + " 笔 · 全部自动采集");
        }

        list.removeAllViews();
        Cursor cur = db.recent(120);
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

                Date d = new Date(ts);
                String dayKey = dayHead.format(d);
                if (!dayKey.equals(lastDay)) {
                    addDayHeader(dayKey, d.getDay() == 0 ? 7 : d.getDay() + 0, ts);
                    lastDay = dayKey;
                }
                addRow(id, merchant, hm.format(d) + " · " + category + " · " + channel, cents, category, kind);
                rows++;
            }
        } finally {
            cur.close();
        }

        if (rows == 0) {
            addEmpty();
            listHint.setText("");
        } else {
            listHint.setText(rows + " 条 · 长按可改分类");
        }
    }

    private void addDayHeader(String day, int age, long ts) {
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

    private void addRow(final long id, final String merchant, String meta, int cents, String category, int kind) {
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

        m.setText(merchant);
        me.setText(meta);
        if (kind == 1) {
            amt.setText(money(cents));
            amt.setTextColor(getColor(R.color.ink3));
        } else {
            amt.setText("-" + money(cents));
            amt.setTextColor(getColor(R.color.ink));
            row.setOnLongClickListener(v -> {
                fixCategory(id, merchant, category);
                return true;
            });
        }
        list.addView(row);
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

    static String money(long cents) {
        return String.format(Locale.CHINA, "%,.2f", cents / 100.0);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}