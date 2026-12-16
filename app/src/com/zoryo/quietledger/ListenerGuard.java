package com.zoryo.quietledger;

import android.content.ComponentName;
import android.content.Context;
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
 * <p>Android 不会自动把服务挂回来，只能由 App 主动请求重绑。
 */
public final class ListenerGuard {

    private ListenerGuard() {
    }

    /** 重绑请求不要打得太密：onResume 会频繁触发，系统那边也需要时间完成绑定 */
    private static long lastTry;

    /** 系统设置里那个开关有没有勾上 */
    public static boolean granted(Context c) {
        try {
            String flat = Settings.Secure.getString(c.getContentResolver(),
                    "enabled_notification_listeners");
            if (flat == null) return false;
            // 各家 ROM 存法不一：pkg/pkg.Cls 或 pkg/.Cls，按包名宽松比就够
            return flat.contains(c.getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 已授权、但服务没连上时，请求系统重绑一次。
     *
     * @return true 表示这次确实发出了重绑请求
     */
    public static boolean ensureBound(Context c) {
        if (c == null) return false;
        if (!granted(c)) return false;
        if (PayListener.isConnected()) return false;
        long now = System.currentTimeMillis();
        if (now - lastTry < 10000L) return false;
        lastTry = now;
        try {
            NotificationListenerService.requestRebind(
                    new ComponentName(c.getApplicationContext(), PayListener.class));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}