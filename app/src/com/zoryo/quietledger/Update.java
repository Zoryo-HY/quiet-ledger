package com.zoryo.quietledger;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 检查 GitHub Releases 上有没有新版本。
 * 只在用户主动点「检查更新」时联网，不做后台轮询。
 */
public final class Update {

    /** 仓库信息，公开仓库才能被 App 直接读取 */
    private static final String OWNER = "OWNER_PLACEHOLDER";
    private static final String REPO = "quiet-ledger";
    private static final String API = "https://api.github.com/repos/" + OWNER + "/" + REPO + "/releases/latest";

    public interface Callback {
        void onNewer(String version, String url, String notes);

        void onLatest(String version);

        void onFail(String reason);
    }

    private Update() {
    }

    public static String versionName(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "1.0";
        }
    }

    private static long versionCode(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= 28) return pi.getLongVersionCode();
            return pi.versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    /** v1.2.3 这样的标签转成数字，方便比大小 */
    static long parseCode(String tag) {
        if (tag == null) return 0;
        String s = tag.trim().toLowerCase().replace("v", "");
        String[] parts = s.split("\\.");
        long code = 0;
        for (int i = 0; i < 3; i++) {
            long n = 0;
            if (i < parts.length) {
                String p = parts[i].replaceAll("[^0-9]", "");
                if (!p.isEmpty()) {
                    try {
                        n = Long.parseLong(p);
                    } catch (Exception ignored) {
                    }
                }
            }
            code = code * 100 + n;
        }
        return code;
    }

    public static void check(final Activity act, final Callback cb) {
        final long local = versionCode(act);
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL u = new URL(API);
                conn = (HttpURLConnection) u.openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                conn.setRequestProperty("Accept", "application/vnd.github+json");
                conn.setRequestProperty("User-Agent", "QuietLedger");
                int code = conn.getResponseCode();
                if (code == 404) {
                    post(act, () -> cb.onFail("还没发布过版本"));
                    return;
                }
                if (code != 200) {
                    post(act, () -> cb.onFail("服务器返回 " + code));
                    return;
                }
                StringBuilder sb = new StringBuilder();
                BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();

                JSONObject o = new JSONObject(sb.toString());
                String tag = o.optString("tag_name", "");
                String notes = o.optString("body", "");
                String url = null;
                JSONArray assets = o.optJSONArray("assets");
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject a = assets.getJSONObject(i);
                        String name = a.optString("name", "");
                        if (name.endsWith(".apk")) {
                            url = a.optString("browser_download_url");
                            break;
                        }
                    }
                }
                final String fUrl = url;
                final String fTag = tag;
                final String fNotes = notes;
                long remote = parseCode(tag);
                if (remote > local && fUrl != null) {
                    post(act, () -> cb.onNewer(fTag, fUrl, fNotes));
                } else {
                    post(act, () -> cb.onLatest(fTag));
                }
            } catch (Exception e) {
                final String msg = e.getClass().getSimpleName();
                post(act, () -> cb.onFail(msg));
            } finally {
                if (conn != null) conn.disconnect();
            }
        }).start();
    }

    private static void post(Activity act, Runnable r) {
        act.runOnUiThread(r);
    }

    /** 下载后用系统安装器打开，需要用户点一次「安装」 */
    public static void downloadAndInstall(final Activity act, String url) {
        DownloadManager dm = (DownloadManager) act.getSystemService(Context.DOWNLOAD_SERVICE);
        if (dm == null) {
            Toast.makeText(act, "系统下载服务不可用", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
            req.setTitle("无感记账 更新");
            req.setMimeType("application/vnd.android.package-archive");
            req.setDestinationInExternalFilesDir(act, null, "quietledger-update.apk");
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            final long id = dm.enqueue(req);
            Toast.makeText(act, "开始下载，完成后会自动弹出安装", Toast.LENGTH_SHORT).show();
            poll(act, dm, id, 0);
        } catch (Exception e) {
            Toast.makeText(act, "下载失败：" + e.getClass().getSimpleName(), Toast.LENGTH_LONG).show();
        }
    }

    private static void poll(final Activity act, final DownloadManager dm, final long id, final int tries) {
        if (tries > 300) {
            Toast.makeText(act, "下载太久，去通知栏看看进度", Toast.LENGTH_LONG).show();
            return;
        }
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            DownloadManager.Query q = new DownloadManager.Query().setFilterById(id);
            android.database.Cursor c = null;
            try {
                c = dm.query(q);
                if (c != null && c.moveToFirst()) {
                    int status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                    if (status == DownloadManager.STATUS_SUCCESSFUL) {
                        install(act, dm, id);
                        return;
                    }
                    if (status == DownloadManager.STATUS_FAILED) {
                        Toast.makeText(act, "下载失败，稍后再试", Toast.LENGTH_LONG).show();
                        return;
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (c != null) c.close();
            }
            poll(act, dm, id, tries + 1);
        }, 800);
    }

    private static void install(Activity act, DownloadManager dm, long id) {
        try {
            if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
                Toast.makeText(act, "请允许本项目安装应用，再回来点一次检查更新", Toast.LENGTH_LONG).show();
                Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + act.getPackageName()));
                act.startActivity(i);
                return;
            }
            Uri apk = dm.getUriForDownloadedFile(id);
            if (apk == null) {
                Toast.makeText(act, "找不到下载好的安装包", Toast.LENGTH_LONG).show();
                return;
            }
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(apk, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(i);
        } catch (Exception e) {
            Toast.makeText(act, "打不开安装器：" + e.getClass().getSimpleName(), Toast.LENGTH_LONG).show();
        }
    }
}