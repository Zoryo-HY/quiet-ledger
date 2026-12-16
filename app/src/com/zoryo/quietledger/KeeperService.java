package com.zoryo.quietledger;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * 常驻在前台的守夜人。
 *
 * <p>为什么需要它：通知监听服务的绑定会随进程被清掉而消失，而系统不会自己挂回来。
 * 已经验证过——被 force-stop 之后绑定没了、权限还在，此时只有 App 被重新打开才会恢复。
 * 也就是说「进程活着」就是「能不能收到通知」。
 *
 * <p>普通后台服务在小米这类系统上活不过几分钟，前台服务（带一条常驻通知）是唯一
 * 能让进程长期不被回收的手段。代价是通知栏会一直挂一条，所以做得尽量安静：
 * 最低优先级、无声、无震动、不显示角标。
 *
 * <p>顺带每 30 秒摸一次绑定状态，掉了就地请求重绑——不等用户发现。
 */
public class KeeperService extends Service {

    private static final String CH_ID = "ql_keeper";
    private static final int NOTI_ID = 9001;
    /** 一切正常时的巡检间隔：五分钟一次就够，没必要一直醒着 */
    private static final long TICK_HEALTHY = 5 * 60 * 1000L;
    /** 断开时盯紧一点；连续几次都救不回来就放弃高频，退回常规节奏 */
    private static final long TICK_BROKEN = 15 * 1000L;
    private static final int BROKEN_RETRY_LIMIT = 8;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private int failStreak;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (PayListener.isConnected()) {
                failStreak = 0;
            } else {
                failStreak++;
            }
            ListenerGuard.ensureBound(KeeperService.this);
            // 轻手段连着三次都没把绑定拉回来，才动重手段（禁用再启用组件）。
            // 它不是没代价的操作，失败一次就够，不要反复折腾系统
            if (failStreak == 3) {
                ListenerGuard.heavyHeal(KeeperService.this);
            }
            long next = (failStreak > 0 && failStreak <= BROKEN_RETRY_LIMIT)
                    ? TICK_BROKEN : TICK_HEALTHY;
            handler.postDelayed(this, next);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        try {
            makeChannel();
            startForeground(NOTI_ID, buildNotification());
        } catch (Throwable ignored) {
            // 厂商系统拒绝前台化时不能崩，否则连通知监听都一起没了
        }
        handler.postDelayed(tick, 3000L);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // 被系统重建时立刻试一次，不必等第一个巡检周期
        if (!PayListener.isConnected()) {
            handler.postDelayed(() -> ListenerGuard.ensureBound(this), 1500L);
        }
        // 被杀之后让系统尽量把服务重建起来；重建时 onCreate 会再挂一次前台
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(tick);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void makeChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CH_ID, "后台常驻",
                NotificationManager.IMPORTANCE_MIN);
        ch.setShowBadge(false);
        ch.enableVibration(false);
        ch.setSound(null, null);
        ch.setDescription("保持监听支付通知所需的常驻进程");
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH_ID)
                : new Notification.Builder(this);
        b.setContentTitle("无感记账")
                .setContentText(PayListener.isConnected() ? "正在监听支付通知" : "正在连接系统通知服务")
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setOngoing(true)
                .setShowWhen(false)
                .setContentIntent(pi)
                .setPriority(Notification.PRIORITY_MIN);
        return b.build();
    }

    /** 从现在开始常驻，已启动时重复调用无副作用 */
    public static void start(android.content.Context c) {
        try {
            Intent i = new Intent(c, KeeperService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable ignored) {
            // Android 12+ 从后台起前台服务会抛，只有在 App 可见时调用才安全
        }
    }

    public static void stop(android.content.Context c) {
        try {
            c.stopService(new Intent(c, KeeperService.class));
        } catch (Throwable ignored) {
        }
    }
}