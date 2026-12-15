package com.zoryo.quietledger;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class SettingsActivity extends BaseActivity {

    private static final int REQ_CSV = 1001;
    private static final int REQ_JSON = 1002;

    private TextView chanBadge, dbInfo, verText, verBadge, btnCheck, lastNotif, todayStat;
    private Switch swSecure;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        chanBadge = findViewById(R.id.chanBadge);
        dbInfo = findViewById(R.id.dbInfo);
        swSecure = findViewById(R.id.swSecure);
        verText = findViewById(R.id.verText);
        verBadge = findViewById(R.id.verBadge);
        btnCheck = findViewById(R.id.btnCheck);
        lastNotif = findViewById(R.id.lastNotif);
        todayStat = findViewById(R.id.todayStat);

        findViewById(R.id.btnProbe).setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("最近解析明细")
                .setMessage(probeText())
                .setPositiveButton("知道了", null)
                .show());
        findViewById(R.id.btnCopyProbe).setOnClickListener(v -> copyProbe());

        verText.setText("当前版本 " + Update.versionName(this));
        btnCheck.setOnClickListener(v -> checkUpdate());

        findViewById(R.id.back).setOnClickListener(v -> finish());

        findViewById(R.id.btnOpenPerm).setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            } catch (Exception e) {
                Toast.makeText(this, "这台手机上找不到开关，去系统设置里搜「通知使用权」", Toast.LENGTH_LONG).show();
            }
        });

        SharedPreferences sp = getSharedPreferences("app", MODE_PRIVATE);
        swSecure.setChecked(sp.getBoolean("secure", true));
        // 1.6.1 暂时开放截屏，这一项先置灰，恢复时把这几行连同 BaseActivity 的
        // ALLOW_SCREENSHOT 一起改回去即可
        swSecure.setEnabled(false);
        swSecure.setOnCheckedChangeListener((btn, checked) -> {
            sp.edit().putBoolean("secure", checked).apply();
            applySecure();
        });

        findViewById(R.id.btnExportCsv).setOnClickListener(v -> startExport(true));
        findViewById(R.id.btnExportJson).setOnClickListener(v -> startExport(false));

        findViewById(R.id.btnSeed).setOnClickListener(v -> {
            seed();
            Toast.makeText(this, "已插入示例记录", Toast.LENGTH_SHORT).show();
            setResult(RESULT_OK);
            finish();
        });

        findViewById(R.id.btnClear).setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("清空全部记录？")
                .setMessage("本机所有流水都会删掉，删了找不回来。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空", (d, w) -> {
                    Ledger.get(this).clearAll();
                    refresh();
                    Toast.makeText(this, "已清空", Toast.LENGTH_SHORT).show();
                })
                .show());

        bindTheme();
    }

    @Override
    protected void onResume() {
        super.onResume();
        applySecure();
        refresh();
    }

    /** 外观三选一：跟随系统 / 固定浅 / 固定深 */
    private void bindTheme() {
        int mode = getSharedPreferences("app", MODE_PRIVATE).getInt("theme", THEME_FOLLOW);
        tint(R.id.themeFollowMark, mode == THEME_FOLLOW);
        tint(R.id.themeLightMark, mode == THEME_LIGHT);
        tint(R.id.themeDarkMark, mode == THEME_DARK);

        findViewById(R.id.themeFollow).setOnClickListener(v -> {
            if (mode != THEME_FOLLOW) setThemeMode(THEME_FOLLOW);
        });
        findViewById(R.id.themeLight).setOnClickListener(v -> {
            if (mode != THEME_LIGHT) setThemeMode(THEME_LIGHT);
        });
        findViewById(R.id.themeDark).setOnClickListener(v -> {
            if (mode != THEME_DARK) setThemeMode(THEME_DARK);
        });
    }

    private void tint(int id, boolean on) {
        findViewById(id).setVisibility(on ? View.VISIBLE : View.INVISIBLE);
    }

    private void refresh() {
        String flat = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        boolean on = flat != null && flat.contains(getPackageName());
        chanBadge.setText(on ? "已授权" : "未授权");
        chanBadge.setTextColor(getColor(on ? R.color.gold : R.color.warn_ink));

        int n = Ledger.get(this).total();
        dbInfo.setText(n == 0 ? "还没有任何记录" : "已有 " + n + " 条记录");

        Ledger db = Ledger.get(this);
        long lastAny = db.lastNotificationTs();
        lastNotif.setText(lastAny <= 0 ? "最后一条通知：还没有" : "最后一条通知：" + MainActivity.ago(lastAny));
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        int[] t = db.todayCounts(c.getTimeInMillis());
        if (t[0] == 0) {
            todayStat.setText("今天还没收到支付类通知");
        } else {
            todayStat.setText("今天收到 " + t[0] + " 条支付类通知，记成 " + t[1] + " 笔");
        }
    }

    private String probeText() {
        List<Ledger.Probe> list = Ledger.get(this).recentProbes(20);
        if (list.isEmpty()) return "还没有任何记录。";
        SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);
        StringBuilder sb = new StringBuilder();
        for (Ledger.Probe p : list) {
            sb.append(f.format(new Date(p.ts))).append(' ').append(p.channel).append(' ');
            sb.append(p.cents > 0 ? "¥" + MainActivity.money(p.cents) : "金额未知");
            if (p.merchant != null && !p.merchant.isEmpty()) sb.append(' ').append(p.merchant);
            if (p.category != null && !p.category.isEmpty()) sb.append("（").append(p.category).append("）");
            sb.append(" → ").append(p.reason).append('\n');
            if (p.raw != null && !p.raw.isEmpty()) sb.append("    原文：").append(p.raw).append('\n');
        }
        return sb.toString().trim();
    }

    private void copyProbe() {
        Ledger db = Ledger.get(this);
        String head = "无感记账 v" + Update.versionName(this)
                + "\n最后通知：" + MainActivity.ago(db.lastNotificationTs())
                + "\n已有记录：" + db.total() + " 条\n\n";
        String text = head + probeText();
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) {
            Toast.makeText(this, "剪贴板不可用", Toast.LENGTH_SHORT).show();
            return;
        }
        cm.setPrimaryClip(ClipData.newPlainText("无感记账诊断", text));
        Toast.makeText(this, "已复制，直接粘贴发我", Toast.LENGTH_SHORT).show();
    }

    private void checkUpdate() {
        btnCheck.setEnabled(false);
        btnCheck.setText("检查中…");
        verBadge.setText("");
        Update.check(this, new Update.Callback() {
            @Override
            public void onNewer(String version, String url, String notes) {
                btnCheck.setEnabled(true);
                btnCheck.setText("检查更新");
                verBadge.setText(version + " 可用");
                String msg = (notes == null || notes.trim().isEmpty()) ? "有新版本可以装。" : notes.trim();
                new AlertDialog.Builder(SettingsActivity.this)
                        .setTitle("发现新版本 " + version)
                        .setMessage(msg + "\n\n下载后系统会弹出安装界面，点一下「安装」即可覆盖旧版，账不会丢。")
                        .setNegativeButton("以后再说", null)
                        .setPositiveButton("下载并安装", (d, w) -> Update.downloadAndInstall(SettingsActivity.this, url))
                        .show();
            }

            @Override
            public void onLatest(String version) {
                btnCheck.setEnabled(true);
                btnCheck.setText("检查更新");
                verBadge.setText("已是最新");
                Toast.makeText(SettingsActivity.this, "已经是最新版本", Toast.LENGTH_SHORT).show();
            }

            @Override
            public void onFail(String reason) {
                btnCheck.setEnabled(true);
                btnCheck.setText("检查更新");
                verBadge.setText("检查失败");
                Toast.makeText(SettingsActivity.this, "检查失败：" + reason, Toast.LENGTH_LONG).show();
            }
        });
    }

    private void startExport(boolean csv) {
        if (Ledger.get(this).total() == 0) {
            Toast.makeText(this, "还没有记录可以导出", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(csv ? "text/csv" : "application/json");
        i.putExtra(Intent.EXTRA_TITLE, Export.fileName(csv ? "csv" : "json"));
        try {
            startActivityForResult(i, csv ? REQ_CSV : REQ_JSON);
        } catch (Exception e) {
            Toast.makeText(this, "这台手机没有文件保存器，装个文件管理再试", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        final boolean csv = req == REQ_CSV;
        final android.net.Uri uri = data.getData();
        Toast.makeText(this, "正在导出…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                final int n = Export.write(SettingsActivity.this, uri, csv);
                runOnUiThread(() -> Toast.makeText(this, "已导出 " + n + " 条记录", Toast.LENGTH_LONG).show());
            } catch (Exception e) {
                final String msg = e.getClass().getSimpleName();
                runOnUiThread(() -> Toast.makeText(this, "导出失败：" + msg, Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    private void seed() {
        long now = System.currentTimeMillis();
        long h = 3600_000L;
        Ledger db = Ledger.get(this);

        // 一笔一笔都是常见商户，用来演示分类效果
        put(db, now - 2 * h, 990, "微信", "瑞幸咖啡");
        put(db, now - 5 * h, 2350, "支付宝", "美团外卖");
        put(db, now - 7 * h, 500, "微信", "蜜雪冰城");
        put(db, now - 24 * h, 400, "支付宝", "郑州地铁");
        put(db, now - 26 * h, 1860, "支付宝", "滴滴出行");
        put(db, now - 28 * h, 3600, "微信", "校园超市");
        put(db, now - 30 * h, 12900, "支付宝", "淘宝");
        put(db, now - 34 * h, 7900, "微信", "京东");
        put(db, now - 50 * h, 5000, "微信", "中国移动");
        put(db, now - 53 * h, 2500, "支付宝", "爱奇艺会员");
        put(db, now - 60 * h, 4500, "支付宝", "奥斯卡影城");
        put(db, now - 76 * h, 3850, "微信", "张仲景大药房");
        put(db, now - 100 * h, 6800, "支付宝", "当当图书");
        put(db, now - 120 * h, 16800, "微信", "海底捞");
        put(db, now - 200 * h, 120000, "银行", "房租");
    }

    private void put(Ledger db, long ts, int cents, String channel, String merchant) {
        db.add(ts, cents, channel, merchant, Rules.classify(merchant, channel), 0);
    }
}