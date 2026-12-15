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
import android.util.Log;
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
            Log.w(TAG, "offerManual: " + reason);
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
    cleanupOld(act);
    tryAt(act, urls, 0, new java.util.ArrayList<String>());
}

/**
 * 清掉一小时前留下的安装包。
 *
 * <p>以前所有下载都写进同一个文件名，DownloadManager 遇到「目标文件已存在」会直接返回
 * ERROR_FILE_ALREADY_EXISTS（1001），于是第二次更新一定失败——第一次从应用内更新成功之后，
 * 这条路就永久堵死了。现在文件名带时间戳，不会再撞，但会堆垃圾，所以顺手清。
 */
private static void cleanupOld(Context c) {
    try {
        java.io.File dir = c.getExternalFilesDir(null);
        if (dir == null) return;
        java.io.File[] fs = dir.listFiles();
        if (fs == null) return;
        long now = System.currentTimeMillis();
        for (java.io.File f : fs) {
            String n = f.getName();
            if (n.startsWith("quietledger-update-") && n.endsWith(".apk")
                    && now - f.lastModified() > 3600_000L) {
                f.delete();
            }
        }
    } catch (Exception ignored) {
    }
}

/**
 * 备用下载地址，按「实测能通并且快」排序。
 *
 * <p>2026-12-15 在本机（同一家宽）逐条实测 182KB 的包：
 * gcore 1.1s、fastly 1.3s、testingcf 1.1s、cdn 1.9s、gh-proxy 3.3s、官方 3.6s，都能完整拉下来。
 * ghfast.top 25 秒超时、ghproxy.net 和 raw.gitmirror.com 的 TLS 握手直接失败——这三个都踢掉了。
 *
 * <p>jsDelivr 有多个 CDN 节点，走的线路不一样，国内哪条通要看运营商。三个都列上，
 * 前一个 25 秒内没下完就换下一个，最多等到 125 秒。
 */
static java.util.List<String> sources(String tag, String official) {
    java.util.List<String> out = new java.util.ArrayList<>();
    // 仓库里留了一份 dist/quietledger.apk，jsDelivr 三个节点读的是同一份
    if (tag != null && !tag.isEmpty()) {
        String path = "/gh/" + OWNER + "/" + REPO + "@" + tag + "/dist/quietledger.apk";
        out.add("https://gcore.jsdelivr.net" + path);
        out.add("https://fastly.jsdelivr.net" + path);
        out.add("https://cdn.jsdelivr.net" + path);
    }
    if (official != null && official.startsWith("https://github.com/")) {
        out.add("https://gh-proxy.com/" + official);
    }
    if (official != null && !official.isEmpty()) out.add(official);
    return out;
}

private static void tryAt(final Activity act, final java.util.List<String> urls, final int idx,
                          final java.util.List<String> fails) {
    if (idx >= urls.size()) {
        Log.w(TAG, "all " + urls.size() + " sources failed, showing dialog");
        StringBuilder sb = new StringBuilder("试了 " + urls.size() + " 个地址都没下成。");
        if (!fails.isEmpty()) {
            sb.append("\n\n每个地址的结果：");
            for (String f : fails) sb.append("\n· ").append(f);
        }
        offerManual(act, sb.toString());
        return;
    }
    DownloadManager dm = (DownloadManager) act.getSystemService(Context.DOWNLOAD_SERVICE);
    if (dm == null) {
        Toast.makeText(act, "系统下载服务不可用", Toast.LENGTH_LONG).show();
        return;
    }
    // 文件名每次都不一样：撞上同名文件时 DownloadManager 会直接判失败，不覆盖
    final String name = "quietledger-update-" + System.currentTimeMillis() + "-" + idx + ".apk";
    final String src = urls.get(idx);
    try {
        DownloadManager.Request req = new DownloadManager.Request(Uri.parse(src));
        req.setTitle("无感记账 更新");
        req.setMimeType("application/vnd.android.package-archive");
        req.setDestinationInExternalFilesDir(act, null, name);
        req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
        final long id = dm.enqueue(req);
        Log.i(TAG, "enqueue #" + idx + " id=" + id + " -> " + src);
        if (idx == 0) {
            Toast.makeText(act, "正在下载，完成后会自动弹出安装", Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(act, "换到 " + label(src) + " 继续下", Toast.LENGTH_SHORT).show();
        }
        poll(act, dm, id, name, 0, why -> {
            Log.w(TAG, "fail #" + idx + ": " + why);
            fails.add(label(src) + "：" + why);
            dm.remove(id);
            tryAt(act, urls, idx + 1, fails);
        });
    } catch (Exception e) {
        Log.w(TAG, "enqueue threw #" + idx + ": " + e);
        fails.add(label(src) + "：" + e.getClass().getSimpleName());
        tryAt(act, urls, idx + 1, fails);
    }
}

private static final String TAG = "QLUpdate";

private static String label(String url) {
    if (url.contains("gcore.jsdelivr")) return "jsDelivr（gcore 节点）";
    if (url.contains("fastly.jsdelivr")) return "jsDelivr（fastly 节点）";
    if (url.contains("cdn.jsdelivr")) return "jsDelivr（cloudflare 节点）";
    if (url.contains("gh-proxy.com")) return "gh-proxy 代理";
    return "GitHub 官方";
}

/** 一个源没下成时，把原因说清楚：是超时、是系统判失败、还是包本身不对 */
private interface Fail {
    void run(String why);
}

private static void poll(final Activity act, final DownloadManager dm, final long id,
                         final String name, final int tries, final Fail onFail) {
    // 182KB 实测 1-4 秒下完。等 25 秒还没好，这条线路基本就是废的，赶紧换下一条
    if (tries > 31) {
        onFail.run("等了 25 秒还没下完");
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
                    java.io.File dir = act.getExternalFilesDir(null);
                    java.io.File f = dir == null ? null : new java.io.File(dir, name);
                    String bad = verify(act, f);
                    if (bad != null) {
                        if (f != null) f.delete();
                        dm.remove(id);
                        onFail.run(bad);
                        return;
                    }
                    if (install(act, dm, id)) return;
                    onFail.run("下载好了但打不开安装器");
                    return;
                }
                if (status == DownloadManager.STATUS_FAILED) {
                    // 1001 = 目标文件已存在（老版本就是这么永久卡死的）
                    // 1006 = 连不上服务器，1007 = HTTP 错误，1008 = 数据不足（下到一半断）
                    // 1010 = 存储不足，1013 = 无网络，其他见 DownloadManager 文档
                    int reason = -1;
                    try {
                        reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON));
                    } catch (Exception ignored) {
                    }
                    onFail.run("系统判失败，错误码 " + reason + hintOf(reason));
                    return;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        poll(act, dm, id, name, tries + 1, onFail);
    }, 800);
}

private static String hintOf(int reason) {
    switch (reason) {
        case 1001: return "（目标文件已存在）";
        case 1004: return "（下载地址有问题）";
        case 1006: return "（连不上服务器）";
        case 1007: return "（服务器返回错误）";
        case 1008: return "（数据只下了一半）";
        case 1009: return "（写不进文件）";
        case 1010: return "（存储空间不足）";
        case 1013: return "（没有网络）";
        default: return "";
    }
}

/**
 * 校验下到的文件是不是「能装上去的新版本」。返回 null 表示可以用，否则返回给人看的原因。
 *
 * <p>这一步以前没有，是致命的：镜像返回一个 HTML 错误页时，DownloadManager 照样算
 * 「下载成功」，App 乐呵呵地把它交给安装器，用户看到的是「解析软件包时出现问题」。
 * 更糟的是下到旧包时装不上（降级被拒），用户只看到「应用未安装」。
 * 两种情况 App 都不知道，也就不会去换下一个源。
 */
private static String verify(Activity act, java.io.File f) {
    if (f == null || !f.exists()) return "文件不存在";
    if (f.length() < 10 * 1024) return "文件只有 " + f.length() + " 字节，不是完整安装包";
    try {
        android.content.pm.PackageInfo pi = act.getPackageManager()
                .getPackageArchiveInfo(f.getAbsolutePath(), 0);
        if (pi == null) return "内容不是安装包（多半是网页或错误页）";
        if (!act.getPackageName().equals(pi.packageName)) return "包名不对：" + pi.packageName;
        android.content.pm.PackageInfo cur = act.getPackageManager()
                .getPackageInfo(act.getPackageName(), 0);
        if (pi.versionCode <= cur.versionCode) {
            return "下到的是 " + pi.versionName + "，不比当前的 " + cur.versionName + " 新";
        }
    } catch (Exception e) {
        return "读不出包信息（" + e.getClass().getSimpleName() + "）";
    }
    return null;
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