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
    private static final String OWNER = "Zoryo-HY";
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

    /** 下载页，检查更新连不上时给用户一个手动出路 */
    public static final String RELEASES_URL = "https://github.com/" + OWNER + "/" + REPO + "/releases/latest";

    /**
     * 系统下载器走的是 objects.githubusercontent.com，比 github.com 更容易被卡。
     * 下载失败时别只弹个 Toast 就完了，给一个能点开浏览器自己下的出口。
     */
    static void offerManual(final Activity act, String reason) {
        try {
            new android.app.AlertDialog.Builder(act)
                    .setTitle("自动下载没成功")
                    .setMessage(reason + "\n\n可以打开下载页手动装一次，装完之后的更新就能走外面这套流程了。")
                    .setNegativeButton("知道了", null)
                    .setPositiveButton("打开下载页", (d, w) -> {
                        try {
                            act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES_URL)));
                        } catch (Exception ignored) {
                            Toast.makeText(act, "没有可用的浏览器", Toast.LENGTH_SHORT).show();
                        }
                    })
                    .show();
        } catch (Exception e) {
            Toast.makeText(act, reason, Toast.LENGTH_LONG).show();
        }
    }

    /**
     * 逐段比较版本号，返回负数表示 a 更旧。
     *
     * <p>这里刻意不拿 versionCode 比大小。versionCode 是构建脚本算出来的，算法规矩一改
     * （xv 位从两位放大到三位那次），老包的 code 就反过来比新包大，更新检查会永远
     * 认为「已是最新」。版本名 1.6.4 这种写法是发给用户看的，不会跟着构建脚本漂。
     */
    static int compare(String a, String b) {
        String[] x = norm(a);
        String[] y = norm(b);
        int n = Math.max(x.length, y.length);
        for (int i = 0; i < n; i++) {
            long p = i < x.length ? num(x[i]) : 0;
            long q = i < y.length ? num(y[i]) : 0;
            if (p != q) return p < q ? -1 : 1;
        }
        return 0;
    }

    private static String[] norm(String v) {
        String s = v == null ? "0" : v.trim().toLowerCase();
        if (s.startsWith("v")) s = s.substring(1);
        // 去掉 -beta 之类的尾巴，只留数字段
        s = s.replaceAll("[^0-9.]", "");
        if (s.isEmpty()) s = "0";
        return s.split("\\.");
    }

    private static long num(String s) {
        if (s == null || s.isEmpty()) return 0;
        try {
            return Long.parseLong(s);
        } catch (Exception e) {
            return 0;
        }
    }

    public static void check(final Activity act, final Callback cb) {
        final String localName = versionName(act);
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL u = new URL(API);
                conn = (HttpURLConnection) u.openConnection();
                conn.setConnectTimeout(12000);
                conn.setReadTimeout(12000);
                conn.setRequestProperty("Accept", "application/vnd.github+json");
                conn.setRequestProperty("User-Agent", "QuietLedger");
                int code = conn.getResponseCode();
                if (code == 404) {
                    post(act, () -> cb.onFail("还没发布过版本"));
                    return;
                }
                if (code == 403 || code == 429) {
                    post(act, () -> cb.onFail("GitHub 今天给这个网络的查询次数用完了，过一会儿再试"));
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
                if (compare(fTag, localName) > 0 && fUrl != null) {
                    post(act, () -> cb.onNewer(fTag, fUrl, fNotes));
                } else {
                    post(act, () -> cb.onLatest(fTag));
                }
            } catch (Exception e) {
                // 连不上 api.github.com 在国内很常见，把话说清楚，别只丢个 UnknownHostException
                final String msg;
                if (e instanceof java.net.SocketTimeoutException) {
                    msg = "连 GitHub 超时了，网络可能不太通";
                } else if (e instanceof java.net.UnknownHostException) {
                    msg = "解析不到 GitHub 的地址，可能是网络限制";
                } else {
                    msg = "连不上 GitHub（" + e.getClass().getSimpleName() + "）";
                }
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
            offerManual(act, "下载没能开始（" + e.getClass().getSimpleName() + "）");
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
                        offerManual(act, "系统下载器报告失败，通常是网络把 GitHub 的下载域名挡了。");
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