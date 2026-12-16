package com.zoryo.quietledger;

import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 首页 · 账目。
 * 金额是这一页的重心，其余一切都退到后面去。
 */
public class MainActivity extends BaseActivity {

    private TextView monthLabel, total, subtitle, todayTotal, monthCount, statusChip, prevMonth, nextMonth;
    private TextView compareLine, structText;
    private LinearLayout list, warnBanner, structCard, structBar;
    private TextView warnTitle, warnBody;
    /** 0 是本月，-1 是上月 */
    private int monthOffset;
    /** 断线横幅还剩几次复查机会 */
    private int recheckLeft;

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
        warnTitle = findViewById(R.id.warnTitle);
        warnBody = findViewById(R.id.warnBody);
        compareLine = findViewById(R.id.compareLine);
        structCard = findViewById(R.id.structCard);
        structBar = findViewById(R.id.structBar);
        structText = findViewById(R.id.structText);

        monthOffset = prefs().getInt("month_offset", 0);
        if (monthOffset > 0) monthOffset = 0;

        prevMonth.setOnClickListener(v -> shiftMonth(-1));
        nextMonth.setOnClickListener(v -> shiftMonth(1));

        findViewById(R.id.openSettings).setOnClickListener(v -> openSettings());
        findViewById(R.id.openSearch).setOnClickListener(v ->
                startActivity(new Intent(this, SearchActivity.class)));
        findViewById(R.id.tabSettings).setOnClickListener(v -> openSettings());
        findViewById(R.id.tabCategory).setOnClickListener(v ->
                startActivity(new Intent(this, CategoryActivity.class)));

        // 漏记的那笔自己补。自动采集认不全这件事，产品已经承认了，就得有地方补
        findViewById(R.id.addManual).setOnClickListener(v ->
                startActivity(new Intent(this, AddActivity.class)));

        warnBanner.setOnClickListener(v -> openListenerSettings());
    }

    @Override
    protected void onResume() {
        super.onResume();
        applySecure();
        // 回到首页只做检查，不做任何修复动作：授权状态和绑定状态是什么就显示什么。
        int off = prefs().getInt("month_offset", monthOffset);
        monthOffset = Math.min(0, off);
        // 系统重绑是异步的，通常几秒内完成。横幅先按当前真实状态画，
        // 连上之后再刷新一次让它自己消失——只刷界面，不主动求重绑。
        recheckLeft = 6;
        refresh();
    }

    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable recheck = new Runnable() {
        @Override
        public void run() {
            refresh();
        }
    };

    @Override
    protected void onPause() {
        super.onPause();
        // 页面不可见了就停复查，别在后台空转
        ui.removeCallbacks(recheck);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // 兜一道：销毁之后即使有排队中的复查也一定不会再跑
        ui.removeCallbacks(recheck);
    }

    private void openSettings() {
        startActivity(new Intent(this, SettingsActivity.class));
    }

    /** 系统设置里那个「通知使用权」有没有勾上。只读，不改任何系统设置 */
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
        boolean live = PayListener.isConnected();
        // 两种故障分开说：没授权是「永远收不到」，已授权但没连上「系统把服务摘了」。
        // 后者以前完全不可见——界面写着已授权，实际一条都进不来。
        if (!on) {
            warnTitle.setText("通知读取还没授权");
            warnBody.setText("不开这一项，App 收不到微信和支付宝的付款通知，账就进不来。点这里去打开。");
            warnBanner.setVisibility(View.VISIBLE);
        } else if (!live) {
            warnTitle.setText("通知监听没有连上");
            warnBody.setText("授权还在，但系统没有把监听服务挂上，这期间的支付通知会漏。"
                    + "点这里去把「通知使用权」关掉再打开一次。");
            warnBanner.setVisibility(View.VISIBLE);
        } else {
            warnBanner.setVisibility(View.GONE);
        }

        // 断线期间每隔几秒自己复查一次。系统重绑通常三五秒内完成，连上了横幅就该消失；
        // 次数有上限，免得真坏的时候一直空转
        if (on && !live && recheckLeft > 0) {
            recheckLeft--;
            ui.removeCallbacks(recheck);
            ui.postDelayed(recheck, 3000L);
        }

        long last = db.lastCapturedTs();
        if (!on) {
            statusChip.setText("未授权");
        } else if (last > 0) {
            statusChip.setText(ago(last) + "记下");
        } else if (db.total() > 0) {
            // 账是导入或手记来的，一条通知都没收到过。
            // 这里以前写「等第一笔」，但账面上明明已经有 15 笔，等于在说谎
            statusChip.setText("还没自动记过");
        } else {
            statusChip.setText("等第一笔");
        }

        String label = Range.label(monthOffset);
        if (count == 0) {
            subtitle.setText(label + "还没有记录");
        } else {
            // 只在真的自动记过账时才敢这么写。全是导入或手记的账，写「自动记录」是在冒认
            subtitle.setText(label + " " + count + " 笔" + (db.lastCapturedTs() > 0 ? " · 自动记录" : ""));
        }

        showCompare(db, sum, count);
        showStructure(db, from, to, sum, count);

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
                addRow(id, merchant, d, category, cents, kind, suspect, note, inExpense,
                        channel, cur.getInt(11));
                rows++;
            }
        } finally {
            cur.close();
        }

        if (rows == 0) {
            addEmpty();
        }
    }

    /**
     * 和上个月同一个时点比。
     * 本月只比到今天——拿半个月的账去比上个月整月，得出来的「下降了」是假的。
     */
    private void showCompare(Ledger db, long sum, int count) {
        compareLine.setVisibility(View.GONE);
        if (count == 0) return;

        long from = Range.start(monthOffset);
        long to = Range.end(monthOffset);
        long now = System.currentTimeMillis();
        long curTo = monthOffset == 0 ? Math.min(now, to) : to;
        long prevFrom = Range.start(monthOffset - 1);
        long prevTo = monthOffset == 0
                ? Math.min(prevFrom + Math.max(0, curTo - from), Range.end(monthOffset - 1))
                : Range.end(monthOffset - 1);

        long prev = db.sumCents(prevFrom, prevTo);
        String when = monthOffset == 0 ? "上月同期" : "上月";
        if (prev <= 0) {
            compareLine.setText(when + "还没有记录，这份没法比。");
            compareLine.setVisibility(View.VISIBLE);
            return;
        }

        long diff = sum - prev;
        double pct = diff * 100.0 / prev;
        if (Math.abs(pct) < 0.5) {
            compareLine.setText("和" + when + "基本持平");
        } else {
            compareLine.setText(String.format(Locale.CHINA, "比%s%s %.1f%%，%s ¥%s",
                    when, diff > 0 ? "多花" : "少花", Math.abs(pct),
                    diff > 0 ? "多" : "少", money(Math.abs(diff))));
        }
        compareLine.setVisibility(View.VISIBLE);
    }

    /** 消费结构：一条横条 + 前四类的占比。横条比六个百分号好读 */
    private void showStructure(Ledger db, long from, long to, long sum, int count) {
        structBar.removeAllViews();
        if (count == 0 || sum <= 0) {
            structCard.setVisibility(View.GONE);
            return;
        }

        List<Ledger.Stat> stats = db.stats(from, to);
        long pos = 0;
        for (Ledger.Stat s : stats) {
            // 被退款冲成负数或零的分类不参与画条，画出来是负宽度
            if (s.cents > 0) pos += s.cents;
        }
        if (pos <= 0) {
            structCard.setVisibility(View.GONE);
            return;
        }
        structCard.setVisibility(View.VISIBLE);

        StringBuilder sb = new StringBuilder();
        long top = 0;
        int n = 0;
        for (Ledger.Stat s : stats) {
            if (s.cents <= 0) continue;
            if (n >= 4) break;
            addSegment(s.cents, pos, n);
            if (sb.length() > 0) sb.append(" · ");
            sb.append(s.category).append(' ').append(pct(s.cents, pos));
            top += s.cents;
            n++;
        }
        long rest = pos - top;
        if (rest > 0) {
            addSegment(rest, pos, 4);
            sb.append(" · 其余 ").append(pct(rest, pos));
        }
        structText.setText(sb.toString());
    }

    private void addSegment(long part, long whole, int order) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.MATCH_PARENT,
                Math.max(1, (int) Math.round(part * 1000.0 / whole))));
        if (order == 0) {
            v.setBackgroundColor(getColor(R.color.gold));
        } else {
            v.setBackgroundColor(getColor(R.color.ink2));
            v.setAlpha(order == 1 ? 0.62f : order == 2 ? 0.40f : order == 3 ? 0.24f : 0.13f);
        }
        structBar.addView(v);
    }

    private static String pct(long part, long whole) {
        if (whole <= 0) return "0%";
        return String.format(Locale.CHINA, "%.1f%%", part * 100.0 / whole);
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
                        int cents, int kind, boolean suspect, final String note, final boolean inExpense,
                        String channel, int merchantSrc) {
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
        // 来源标记只标「不正常默认」的两种：手打的、账单核对过的。
        // 通知记下的是这个 App 的常态，每条都标一遍等于没标
        if ("手动".equals(channel)) {
            sb.append(" · 手动");
        } else if (merchantSrc == 1) {
            sb.append(" · 已对账单");
        }
        if (!inExpense && kind != 2) sb.append(" · 不计入");
        if (suspect) sb.append(" · 疑似重复");
        if (note != null && !note.isEmpty()) sb.append(" · ").append(note);

        m.setText(Rules.merchantLabel(merchant));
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