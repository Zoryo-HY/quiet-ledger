package com.zoryo.quietledger;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class SettingsActivity extends BaseActivity {

    private static final int REQ_CSV = 1001;
    private static final int REQ_JSON = 1002;
    private static final int REQ_BACKUP = 1003;
    private static final int REQ_RESTORE = 1004;
    private static final int REQ_IMPORT = 1005;

    private TextView chanBadge, dbInfo, verText, verBadge, btnCheck, lastNotif, todayStat;
    private TextView lastOkText, lastFailText;
    private Switch swSecure, swRaw;
    /** 备份口令只在这一小段时间里拿着，写完文件立刻清掉 */
    private String pendingPwd;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        chanBadge = findViewById(R.id.chanBadge);
        dbInfo = findViewById(R.id.dbInfo);
        swSecure = findViewById(R.id.swSecure);
        swRaw = findViewById(R.id.swRaw);
        verText = findViewById(R.id.verText);
        verBadge = findViewById(R.id.verBadge);
        btnCheck = findViewById(R.id.btnCheck);
        lastNotif = findViewById(R.id.lastNotif);
        todayStat = findViewById(R.id.todayStat);
        lastOkText = findViewById(R.id.lastOk);
        lastFailText = findViewById(R.id.lastFail);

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
        swSecure.setChecked(sp.getBoolean("secure", false));
        // 开关可用：截图与否交给用户自己决定，而不是写死在代码里。
        // 默认「允许截图」——FLAG_SECURE 会连 adb 截图一起挡，反馈问题时等于瞎的。
        // 想让任务切换器里不露账目的人，自己在这里打开。
        swSecure.setEnabled(true);
        swSecure.setOnCheckedChangeListener((btn, checked) -> {
            sp.edit().putBoolean("secure", checked).apply();
            applySecure();
            Toast.makeText(this, checked ? "已禁止截屏" : "已允许截屏（反馈完记得开回来）",
                    Toast.LENGTH_SHORT).show();
        });

        // 排查用：默认不保存通知原文。开了才会把原文前 60 字加密存下来，最多 200 条
        swRaw.setChecked(sp.getBoolean("probe_raw", false));
        swRaw.setOnCheckedChangeListener((btn, checked) -> {
            sp.edit().putBoolean("probe_raw", checked).apply();
            if (checked) {
                Toast.makeText(this, "已开启，之后的通知原文会加密留一份", Toast.LENGTH_SHORT).show();
                return;
            }
            Toast.makeText(this, "已关闭，不再记录新的通知原文", Toast.LENGTH_SHORT).show();
            // 关掉之后旧原文还躺在库里。清不清由用户决定，绝不替用户删
            new AlertDialog.Builder(this)
                    .setTitle("要清掉已经存下的原文吗？")
                    .setMessage("之后不再记录新的通知原文。已经存下的历史原文要不要一起清掉？\n\n只清正文，不动任何一笔账，也不删判定记录。")
                    .setPositiveButton("清除历史原文", (d, w) -> {
                        Ledger.get(this).clearProbeRaw();
                        Toast.makeText(this, "历史原文已清除", Toast.LENGTH_SHORT).show();
                        refresh();
                    })
                    .setNegativeButton("保留", null)
                    .show();
        });

        findViewById(R.id.btnClearProbe).setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("清除诊断记录？")
                .setMessage("只清解析日志，不动任何一笔账。")
                .setPositiveButton("清除", (d, w) -> {
                    Ledger.get(this).clearProbe();
                    Toast.makeText(this, "诊断记录已清除", Toast.LENGTH_SHORT).show();
                    refresh();
                })
                .setNegativeButton("算了", null)
                .show());

        findViewById(R.id.btnExportCsv).setOnClickListener(v -> startExport(true));
        findViewById(R.id.btnExportJson).setOnClickListener(v -> startExport(false));

        findViewById(R.id.btnBackup).setOnClickListener(v -> askExportPassword());
        findViewById(R.id.btnRestore).setOnClickListener(v -> pickRestoreFile());
        findViewById(R.id.btnImport).setOnClickListener(v -> pickImportFile());

        findViewById(R.id.btnSeed).setOnClickListener(v -> {
            seed();
            Toast.makeText(this, "已插入示例记录", Toast.LENGTH_SHORT).show();
            setResult(RESULT_OK);
            finish();
        });

        findViewById(R.id.btnPurgeDemo).setOnClickListener(v -> {
            Ledger db = Ledger.get(this);
            java.util.List<Ledger.DemoHit> hits = db.findDemo();
            if (hits.isEmpty()) {
                Toast.makeText(this, "没有示例记录", Toast.LENGTH_SHORT).show();
                return;
            }
            // 把要删的逐条列出来。旧版示例没有标记，只能按「商户 + 金额」认，
            // 万一认重了用户能当场看出来，而不是删完才发现
            StringBuilder msg = new StringBuilder();
            int show = Math.min(hits.size(), 8);
            for (int i = 0; i < show; i++) {
                Ledger.DemoHit h = hits.get(i);
                msg.append(h.merchant).append("  ¥").append(MainActivity.money(h.cents));
                if (i < show - 1) msg.append('\n');
            }
            if (hits.size() > show) msg.append("\n… 等共 ").append(hits.size()).append(" 条");
            msg.append("\n\n只删这些，你自己记的账一笔不动。");

            new AlertDialog.Builder(this)
                    .setTitle("删掉这 " + hits.size() + " 条示例？")
                    .setMessage(msg.toString())
                    .setNegativeButton("取消", null)
                    .setPositiveButton("删掉", (d, w) -> {
                        int n = Ledger.get(this).purgeDemo();
                        refresh();
                        Toast.makeText(this, "已删掉 " + n + " 条示例", Toast.LENGTH_SHORT).show();
                    })
                    .show();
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
        // 只读状态。这里不再主动求重绑：断开时界面如实写「待连接」，由用户决定去不去系统设置里处理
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

    /** 系统设置里那个开关有没有勾上。只读，不做任何修改 */
    private boolean notifGranted() {
        try {
            String flat = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
            return flat != null && flat.contains(getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    private void refresh() {
        boolean on = notifGranted();
        boolean live = PayListener.isConnected();
        // 「开关勾上了」和「服务真的在跑」是两件事。覆盖安装或系统清后台之后，
        // 前者还在、后者已经没了，界面上写「已授权」等于骗人——所以分三态显示。
        if (!on) {
            chanBadge.setText("未授权");
            chanBadge.setTextColor(getColor(R.color.warn_ink));
        } else if (!live) {
            chanBadge.setText("已授权·待连接");
            chanBadge.setTextColor(getColor(R.color.warn_ink));
        } else {
            chanBadge.setText("运行中");
            chanBadge.setTextColor(getColor(R.color.gold));
        }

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

        // 授权只是第一道门。「收到了通知」和「把它读成了账」是两件事，分开说，
        // 免得用户看到「已授权」就以为一切正常，其实每条都解析失败。
        long lastOk = db.lastCapturedTs();
        lastOkText.setText(lastOk <= 0
                ? "最近一次记成账：还没有"
                : "最近一次记成账：" + MainActivity.ago(lastOk));

        long lastFail = db.lastFailTs();
        if (lastFail <= 0) {
            lastFailText.setText("最近一次读不出来：没有");
        } else {
            String why = db.lastFailReason();
            lastFailText.setText("最近一次读不出来：" + MainActivity.ago(lastFail)
                    + (why.isEmpty() ? "" : "（" + why + "）"));
        }

        // 「服务没挂上」比「一条没收到」更具体，先说这个
        if (on && !live) {
            lastNotif.setText("最后一条通知：" + (lastAny <= 0 ? "还没有" : MainActivity.ago(lastAny))
                    + "\n权限还在，但系统没把监听服务挂上，正在自动重连。"
                    + "一直这样就把上面的开关关掉再打开一次");
        } else if (on && lastAny <= 0) {
            lastNotif.setText("最后一条通知：一条都没收到过。授权了却收不到，"
                    + "通常是被系统「省电策略」停掉了，去电池设置里允许后台运行");
        }
    }

    private String probeText() {
        // 50 条而不是 20：真实通知样本现在只有一两笔，解析规则改一句就得让用户重新截图，
        // 一次多带点回去，能少来回几轮
        List<Ledger.Probe> list = Ledger.get(this).recentProbes(50);
        if (list.isEmpty()) return "还没有任何记录。";
        SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);
        StringBuilder sb = new StringBuilder();
        for (Ledger.Probe p : list) {
            sb.append(f.format(new Date(p.ts))).append(' ').append(p.channel).append(' ');
            sb.append(p.cents > 0 ? "¥" + MainActivity.money(p.cents) : "金额未知");
            if (p.merchant != null && !p.merchant.isEmpty()) sb.append(' ').append(p.merchant);
            if (p.category != null && !p.category.isEmpty()) sb.append("（").append(p.category).append("）");
            sb.append(" → ").append(p.reason).append('\n');
            // 原文只在用户主动打开「保存通知原文」时才显示，之后关掉也不再往外露
            boolean showRaw = getSharedPreferences("app", MODE_PRIVATE)
                    .getBoolean("probe_raw", false);
            if (showRaw && p.raw != null && !p.raw.isEmpty()) {
                sb.append("    原文：").append(p.raw).append('\n');
            }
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
                        .setPositiveButton("下载并安装", (d, w) -> Update.downloadAndInstall(SettingsActivity.this, version, url))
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
                new AlertDialog.Builder(SettingsActivity.this)
                        .setTitle("没能连上 GitHub")
                        .setMessage(reason + "\n\n检查更新需要访问 GitHub，国内网络时通时断，这不是 App 本身的问题。"
                                + "\n\n可以直接打开的下载页，看最新一版的安装包。")
                        .setNegativeButton("知道了", null)
                        .setPositiveButton("打开下载页", (d, w) -> {
                            try {
                                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(Update.RELEASES_URL)));
                            } catch (Exception ignored) {
                                Toast.makeText(SettingsActivity.this, "没有可用的浏览器", Toast.LENGTH_SHORT).show();
                            }
                        })
                        .show();
            }
        });
    }

    // ---- 加密备份：换手机用 ----

    /** 导出前先要口令，输两遍。少打一个字符，这个备份以后就再也打不开了 */
    private void askExportPassword() {
        if (Ledger.get(this).total() == 0) {
            Toast.makeText(this, "还没有记录可以备份", Toast.LENGTH_SHORT).show();
            return;
        }
        LinearLayout box = passwordBox(2);
        EditText p1 = (EditText) box.getChildAt(0);
        EditText p2 = (EditText) box.getChildAt(1);
        new AlertDialog.Builder(this)
                .setTitle("给备份设一个口令")
                .setMessage("换手机时要用它打开，忘了就真的打不开了，请记牢。")
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("下一步", (d, w) -> {
                    String a = p1.getText().toString();
                    String b = p2.getText().toString();
                    if (a.length() < 6) {
                        Toast.makeText(this, "口令至少 6 位", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (!a.equals(b)) {
                        Toast.makeText(this, "两次输入不一致", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    pendingPwd = a;
                    pickBackupTarget();
                })
                .show();
    }

    private void pickBackupTarget() {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/octet-stream");
        i.putExtra(Intent.EXTRA_TITLE,
                "quietledger-" + new SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(new Date()) + ".qlb");
        try {
            startActivityForResult(i, REQ_BACKUP);
        } catch (Exception e) {
            pendingPwd = null;
            Toast.makeText(this, "这台手机没有文件保存器，装个文件管理再试", Toast.LENGTH_LONG).show();
        }
    }

    private void writeBackup(Uri uri) {
        final String pwd = pendingPwd;
        pendingPwd = null;
        if (pwd == null) return;
        Toast.makeText(this, "正在加密…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String err = null;
            try (OutputStream os = getContentResolver().openOutputStream(uri, "wt")) {
                if (os == null) throw new IllegalStateException("打不开文件");
                Backup.export(SettingsActivity.this, os, pwd);
            } catch (Exception e) {
                err = e.getClass().getSimpleName();
            }
            final String m = err;
            runOnUiThread(() -> Toast.makeText(this,
                    m == null ? "备份已保存，口令记牢" : "备份失败：" + m, Toast.LENGTH_LONG).show());
        }).start();
    }

    private void pickRestoreFile() {
        new AlertDialog.Builder(this)
                .setTitle("从备份恢复")
                .setMessage("会用备份里的账目替换掉这台手机上现有的全部记录，分类改动和备注也一起换。")
                .setNegativeButton("取消", null)
                .setPositiveButton("选择文件", (d, w) -> {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("*/*");
                    try {
                        startActivityForResult(i, REQ_RESTORE);
                    } catch (Exception e) {
                        Toast.makeText(this, "这台手机没有文件选择器", Toast.LENGTH_LONG).show();
                    }
                })
                .show();
    }

    private void askRestorePassword(Uri uri) {
        LinearLayout box = passwordBox(1);
        EditText p1 = (EditText) box.getChildAt(0);
        new AlertDialog.Builder(this)
                .setTitle("输入备份口令")
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("恢复", (d, w) -> doRestore(uri, p1.getText().toString()))
                .show();
    }

    private void doRestore(Uri uri, String pwd) {
        Toast.makeText(this, "正在解密…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            int n = -1;
            String err = null;
            try (InputStream is = getContentResolver().openInputStream(uri)) {
                if (is == null) throw new IllegalStateException("打不开文件");
                n = Backup.restore(SettingsActivity.this, is, pwd);
            } catch (Exception e) {
                err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            final int cnt = n;
            final String m = err;
            runOnUiThread(() -> {
                if (m != null) {
                    Toast.makeText(this, "恢复失败：" + m, Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(this, "已恢复 " + cnt + " 条记录", Toast.LENGTH_LONG).show();
                    setResult(RESULT_OK);
                    recreate();
                }
            });
        }).start();
    }

    private LinearLayout passwordBox(int count) {
        float d = getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding((int) (20 * d), (int) (8 * d), (int) (20 * d), 0);
        for (int i = 0; i < count; i++) {
            EditText e = new EditText(this);
            e.setHint(i == 0 ? "口令，至少 6 位" : "再输一次");
            e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            e.setSingleLine(true);
            box.addView(e, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return box;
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

    /**
     * 选账单文件。微信导出来的 csv 在有的机型上报 text/csv，有的报 octet-stream，
     * 所以这里不按类型过滤死，交给用户自己挑。
     */
    private void pickImportFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        try {
            startActivityForResult(i, REQ_IMPORT);
        } catch (Exception e) {
            Toast.makeText(this, "这台手机没有文件选择器", Toast.LENGTH_LONG).show();
        }
    }

    /** 读文件、解析、对账都放后台：一份年度账单几千行，在主线程里会直接卡住界面 */
    private void readBill(final android.net.Uri uri) {
        Toast.makeText(this, "正在读账单…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                java.io.InputStream in = getContentResolver().openInputStream(uri);
                if (in == null) throw new IllegalStateException("文件打不开");
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                in.close();

                final Import.Result r = Import.parse(bos.toByteArray());
                runOnUiThread(() -> {
                    if (r.error != null) {
                        new AlertDialog.Builder(this)
                                .setTitle("这份账单读不了")
                                .setMessage(r.error)
                                .setPositiveButton("知道了", null)
                                .show();
                        return;
                    }
                    Import.match(Ledger.get(this), r);
                    ImportActivity.pending = r;
                    startActivity(new Intent(this, ImportActivity.class));
                });
            } catch (Exception e) {
                final String msg = e.getClass().getSimpleName();
                runOnUiThread(() -> Toast.makeText(this, "读取失败：" + msg, Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        final android.net.Uri uri = data.getData();

        if (req == REQ_BACKUP) {
            writeBackup(uri);
            return;
        }
        if (req == REQ_RESTORE) {
            askRestorePassword(uri);
            return;
        }
        if (req == REQ_IMPORT) {
            readBill(uri);
            return;
        }

        final boolean csv = req == REQ_CSV;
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

        // 重复插入只会累积出一堆重复账，而且示例本来就不该有第二个版本。
        // 先把这个前缀的旧样本扫掉，再重新插一套
        db.purgeDemo();

        // 一笔一笔都是常见商户，用来演示分类效果
        put(db, 1, now - 2 * h, 990, "微信", "瑞幸咖啡");
        put(db, 2, now - 5 * h, 2350, "支付宝", "美团外卖");
        put(db, 3, now - 7 * h, 500, "微信", "蜜雪冰城");
        put(db, 4, now - 24 * h, 400, "支付宝", "郑州地铁");
        put(db, 5, now - 26 * h, 1860, "支付宝", "滴滴出行");
        put(db, 6, now - 28 * h, 3600, "微信", "校园超市");
        put(db, 7, now - 30 * h, 12900, "支付宝", "淘宝");
        put(db, 8, now - 34 * h, 7900, "微信", "京东");
        put(db, 9, now - 60 * h, 4500, "支付宝", "奥斯卡影城");
        put(db, 10, now - 76 * h, 3850, "微信", "张仲景大药房");
        put(db, 11, now - 100 * h, 6800, "支付宝", "当当图书");
        put(db, 12, now - 120 * h, 16800, "微信", "海底捞");

        // 每月准时来的三笔：房租、话费、视频会员。
        // 同一个商户、同一个金额、跨三个自然月——正好是「固定支出」识别的样本。
        // 日期取当月 3 号，今天还没到 3 号的话就落在今天，不会插到未来去
        int day = Math.min(3, Calendar.getInstance().get(Calendar.DAY_OF_MONTH));
        int k = 12;
        for (int back = 0; back < 3; back++) {
            Calendar c = Calendar.getInstance();
            c.add(Calendar.MONTH, -back);
            c.set(Calendar.DAY_OF_MONTH, day);
            c.set(Calendar.HOUR_OF_DAY, 9);
            c.set(Calendar.MINUTE, 30);
            c.set(Calendar.SECOND, 0);
            c.set(Calendar.MILLISECOND, 0);
            long t = c.getTimeInMillis();
            put(db, ++k, t, 120000, "银行", "房租");
            put(db, ++k, t + h, 5800, "微信", "中国移动");
            put(db, ++k, t + 2 * h, 2500, "支付宝", "爱奇艺会员");
        }
    }

    /** 示例记录带 demo- 前缀入库，用户随时能单独扫掉，真实账一笔不动 */
    private void put(Ledger db, int seq, long ts, int cents, String channel, String merchant) {
        db.add(ts, cents, channel, merchant, Rules.classify(merchant, channel), 0,
                Ledger.DEMO_SIG + seq);
    }
}