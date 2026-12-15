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

    /**
 * 下载。**一个地址不够**：GitHub 的 release 文件走 objects.githubusercontent.com，
 * 国内网络经常连不上，用户看到的就是「下载不动」。
 * 所以按 jsDelivr（国内 CDN，读仓库里的 dist/quietledger.apk）→ 代理 → 官方 的顺序挨个试，
 * 前一个失败立刻换下一个，全失败才让用户手动下。
 */
public static void downloadAndInstall(final Activity act, final String tag, final String officialUrl) {
    final java.util.List<String> urls = sources(tag, officialUrl);
    tryAt(act, urls, 0);
}

/** 备用下载地址，按「国内可用的可能性」排序 */
static java.util.List<String> sources(String tag, String official) {
    java.util.List<String> out = new java.util.ArrayList<>();
    // 仓库里留了一份 dist/quietledger.apk，jsDelivr 走国内 CDN，比 GitHub 稳
    if (tag != null && !tag.isEmpty()) {
        out.add("https://cdn.jsdelivr.net/gh/" + OWNER + "/" + REPO + "@" + tag + "/dist/quietledger.apk");
    }
    if (official != null && official.startsWith("https://github.com/")) {
        out.add("https://ghfast.top/" + official);
    }
    if (official != null && !official.isEmpty()) out.add(official);
    return out;
}

private static void tryAt(final Activity act, final java.util.List<String> urls, final int idx) {
    if (idx >= urls.size()) {
        offerManual(act, "试了 " + urls.size() + " 个地址都没下成，网络可能把 GitHub 和镜像一起挡了。");
        return;
    }
    DownloadManager dm = (DownloadManager) act.getSystemService(Context.DOWNLOAD_SERVICE);
    if (dm == null) {
        Toast.makeText(act, "系统下载服务不可用", Toast.LENGTH_LONG).show();
        return;
    }
    try {
        DownloadManager.Request req = new DownloadManager.Request(Uri.parse(urls.get(idx)));
        req.setTitle("无感记账 更新");
        req.setMimeType("application/vnd.android.package-archive");
        // 每个源的临时文件分开存，免得上一半的残包被当成下好的
        req.setDestinationInExternalFilesDir(act, null, "quietledger-update-" + idx + ".apk");
        req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
        final long id = dm.enqueue(req);
        if (idx == 0) {
            Toast.makeText(act, "开始下载，完成后会自动弹出安装", Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(act, "这个地址不行，换一个继续下", Toast.LENGTH_SHORT).show();
        }
        poll(act, dm, id, 0, () -> {
            dm.remove(id);
            tryAt(act, urls, idx + 1);
        });
    } catch (Exception e) {
        tryAt(act, urls, idx + 1);
    }
}

private static void poll(final Activity act, final DownloadManager dm, final long id,
                         final int tries, final Runnable onFail) {
    // 一百多 KB 正常几秒就完。等到 60 秒还没好，多半是连上了但不给数据，别耗着
    if (tries > 75) {
        onFail.run();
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
                    if (install(act, dm, id)) return;
                    onFail.run();
                    return;
                }
                if (status == DownloadManager.STATUS_FAILED) {
                    onFail.run();
                    return;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        poll(act, dm, id, tries + 1, onFail);
    }, 800);
}

/** 打开系统安装器。返回 false 表示这个包没法用，该换个源重下 */
private static boolean install(Activity act, DownloadManager dm, long id) {
    try {
        if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(act, "请允许本项目安装应用，再回来点一次检查更新", Toast.LENGTH_LONG).show();
            Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + act.getPackageName()));
            act.startActivity(i);
            return true;
        }
        Uri apk = dm.getUriForDownloadedFile(id);
        if (apk == null) {
            return false;
        }
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(apk, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        act.startActivity(i);
        return true;
    } catch (Exception e) {
        Toast.makeText(act, "打不开安装器：" + e.getClass().getSimpleName(), Toast.LENGTH_LONG).show();
        return false;
    }
}
}