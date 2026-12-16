package com.zoryo.quietledger;

import android.content.ComponentName;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;

/**
 * 通知监听服务的「生命维持」。
 *
 * <p>「通知使用权已授权」和「服务真的在跑」是两件事，会脱钩。
 *
 * <p>脱钩的典型场景：App 覆盖安装、系统清理后台、厂商省电把进程杀掉。这时系统设置里
 * 那个开关还勾着，界面上一切正常，但系统内部的活跃监听器列表里已经没有我们了——
 * 通知照样弹出来给用户看，只是没人往 App 里送。用户看到的现象是「通知确实有，就是记不上」，
 * 而 App 自己还以为自己活着。
 *
 * <p>脱钩之后系统不会自动把服务挂回来。这里准备了两把工具，一轻一重：
 *
 * <ol>
 *   <li><b>requestRebind</b>：官方接口，轻。实测在小米 HyperOS 上无效——调了没反应，
 *       服务依旧不在活跃列表里。</li>
 *   <li><b>改写 enabled_notification_listeners</b>：把系统里那条授权记录先摘掉再写回，
 *       等价于用户在设置页手动「关掉再打开」。实测有效，但需要 WRITE_SECURE_SETTINGS，
 *       普通 App 拿不到，得用 adb 授权一次（覆盖安装会保留，卸载才丢）。</li>
 * </ol>
 *
 * <p>策略是先用轻的试，连不上再上重的。重的那个有风险：写回失败就等于自己把授权弄没了，
 * 所以写回部分带重试，而且全程只动自己那一条，不碰别人的。
 */
public final class ListenerGuard {

    private static final String KEY = "enabled_notification_listeners";
    /** 轻量请求的冷却：onResume 会频繁触发，系统那边也需要时间完成绑定 */
    private static final long LIGHT_COOLDOWN_MS = 10000L;
    /** 重量手段的冷却：这是改系统设置，不能频繁做 */
    private static final long HEAVY_COOLDOWN_MS = 60000L;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static long lastLight;
    private static long lastHeavy;

    private ListenerGuard() {
    }

    private static ComponentName me(Context c) {
        return new ComponentName(c.getApplicationContext(), PayListener.class);
    }

    /** 系统设置里那个开关有没有勾上 */
    public static boolean granted(Context c) {
        try {
            String flat = Settings.Secure.getString(c.getContentResolver(), KEY);
            if (flat == null) return false;
            // 各家 ROM 存法不一：pkg/pkg.Cls 或 pkg/.Cls，按包名宽松比就够
            return flat.contains(c.getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 能不能尝试自愈。只要系统里还保留着授权就有戏——没授权的话任何手段都无意义 */
    public static boolean canHeal(Context c) {
        return granted(c);
    }

    /**
     * 体检一次并按需修复。轻的先上，还不行就升级到重手段。
     *
     * @return true 表示这次做了动作
     */
    public static boolean ensureBound(Context c) {
        if (c == null) return false;
        if (!granted(c)) return false;
        if (PayListener.isConnected()) return false;

        long now = System.currentTimeMillis();
        if (now - lastLight < LIGHT_COOLDOWN_MS) return false;
        lastLight = now;

        try {
            NotificationListenerService.requestRebind(me(c));
            android.util.Log.i("QuietLedger", "requestRebind 已发出");
        } catch (Throwable t) {
            android.util.Log.i("QuietLedger", "requestRebind 失败: " + t);
        }
        return true;
    }

    /**
     * 重手段：把监听服务这个组件禁用一下再启用，逼系统重新解析它。
     *
     * <p>为什么不用更直观的「改写 enabled_notification_listeners」：那个需要
     * WRITE_SECURE_SETTINGS，而 Android 17 上连 adb 的 pm grant 和 appops 都授不了这个权限
     * （要系统签名）。改自己的组件状态不需要任何特权，是剩下唯一能试的路。
     *
     * <p>危险点在中间那 500 毫秒：组件处于禁用状态时，系统可能顺手把授权记到别处去。
     * 所以启用那一半必须保证执行，失败就重试。
     */
    public static boolean heavyHeal(Context c) {
        if (c == null) return false;
        if (!granted(c)) return false;
        if (PayListener.isConnected()) return false;

        long now = System.currentTimeMillis();
        if (now - lastHeavy < HEAVY_COOLDOWN_MS) return false;
        lastHeavy = now;

        final Context app = c.getApplicationContext();
        final ComponentName cn = me(app);
        try {
            app.getPackageManager().setComponentEnabledSetting(cn,
                    android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    android.content.pm.PackageManager.DONT_KILL_APP);
        } catch (Throwable t) {
            android.util.Log.i("QuietLedger", "heavyHeal 禁用组件失败: " + t);
            return false;
        }
        android.util.Log.i("QuietLedger", "heavyHeal 已禁用组件，500ms 后启用");
        reEnable(app, cn, 0);
        return true;
    }

    private static void reEnable(Context app, ComponentName cn, int attempt) {
        MAIN.postDelayed(() -> {
            boolean ok = false;
            try {
                app.getPackageManager().setComponentEnabledSetting(cn,
                        android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        android.content.pm.PackageManager.DONT_KILL_APP);
                ok = true;
            } catch (Throwable ignored) {
            }
            android.util.Log.i("QuietLedger", "heavyHeal 重新启用组件 attempt=" + attempt + " ok=" + ok);
            if (!ok && attempt < 3) {
                reEnable(app, cn, attempt + 1);
            }
        }, 500L);
    }
}