package com.zoryo.quietledger;

import android.app.Notification;
import android.content.ComponentName;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/**
 * 系统通知的适配层。只做三件事：认渠道、把通知拍平成一段文本、把结果写进库。
 *
 * <p>所有「这段话里金额是多少、商户是谁、算不算支出」的判断都在 {@link Notify} 里，
 * 那个类不碰 Android，所以能在电脑上跑测试。这里越薄越好——薄到没有 logic 可错。
 */
public class PayListener extends NotificationListenerService {

    /**
     * onNotificationPosted 跑在系统主线程上，卡住它等于卡住整个通知栏。
     * 主线程只做最少的活（认渠道、拿通知对象、拿时间戳），解析和写库全丢到这个单线程队列里。
     * 单线程而不是线程池：保证同一时刻只有一个通知在写库，重复判定的查询和插入不会交错。
     */
    private static final java.util.concurrent.ExecutorService WORKER =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    /**
     * 服务当前有没有被系统挂上。
     *
     * <p>这个标志是「通知能不能收到」的唯一真相：{@code onListenerConnected} 里置真、
     * 断开时置假。设置页拿它显示真实状态，{@link ListenerGuard} 拿它决定要不要重绑。
     * 不能靠「权限勾没勾」代替——那个开关和真实绑定会脱钩。
     */
    private static volatile boolean CONNECTED;

    public static boolean isConnected() {
        return CONNECTED;
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        CONNECTED = true;
        // 补漏：服务断开期间到达的通知，如果还挂在通知栏里，这里一次性补上。
        // 通知监听没有「历史记录」这种东西，错过了就是错过了——但通知栏里还留着的能捞回来。
        WORKER.execute(() -> {
            try {
                // 刚连上时系统的通知缓存可能还没同步完，稍等一下再读
                Thread.sleep(1200L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                return;
            }
            catchUp();
        });
    }

    /**
     * 扫一遍当前还挂在通知栏里的通知，把错过的补记上。
     *
     * <p>去重靠的是指纹里带的时间桶，而这里用的是通知的原始投递时间，
     * 和实时收到时算出来的指纹完全一致——已经记过的会被 {@code db.add} 判为重复跳过，
     * 不会因为重连一次就多出一笔账。
     */
    private void catchUp() {
        android.util.Log.i("QuietLedger", "补漏扫描开始");
        StatusBarNotification[] list;
        try {
            list = getActiveNotifications();
        } catch (Throwable t) {
            android.util.Log.i("QuietLedger", "补漏扫描失败: " + t);
            return;
        }
        if (list == null || list.length == 0) {
            android.util.Log.i("QuietLedger", "补漏扫描：通知栏是空的");
            return;
        }
        android.util.Log.i("QuietLedger", "补漏扫描：通知栏里还有 " + list.length + " 条");
        int handled = 0;
        for (StatusBarNotification sbn : list) {
            if (sbn == null || sbn.getNotification() == null) continue;
            String channel = Notify.channelOf(sbn.getPackageName());
            if (channel == null) continue;
            handled++;
            try {
                android.os.Bundle ex = sbn.getNotification().extras;
                android.util.Log.i("QuietLedger", "补漏候选 " + channel
                        + " :: " + ex.getCharSequence("android.title")
                        + " :: " + ex.getCharSequence("android.text"));
                handleSafely(channel, sbn.getNotification(), sbn.getPostTime());
            } catch (Throwable ignored) {
                // 单条失败不影响后面的
            }
        }
        android.util.Log.i("QuietLedger", "补漏扫描：其中 " + handled + " 条属于可记录渠道");
    }

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        CONNECTED = false;
        // 断开之后系统不会自己挂回来，必须主动求一次；不求就是永久静默
        try {
            NotificationListenerService.requestRebind(new ComponentName(this, PayListener.class));
        } catch (Throwable ignored) {
            // 老系统或厂商阉割了这个调用，只能等下次打开 App 时再试
        }
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null || sbn.getNotification() == null) return;
        String channel = Notify.channelOf(sbn.getPackageName());
        if (channel == null) return;
        // 通知对象只是数据，跨线程读是安全的；这里不做任何字符串处理和数据库操作
        final Notification n = sbn.getNotification();
        final long postTime = sbn.getPostTime();
        WORKER.execute(() -> handle(channel, n, postTime));
    }

    /**
     * 外层兜一层：解析或写库过程中任何意外抛出，都不能把这条队列带崩。
     * 单线程队列一旦抛未被捕获的异常，线程会重建，正在排队的通知就整批丢掉了。
     */
    private void handle(String channel, Notification n, long postTime) {
        try {
            handleSafely(channel, n, postTime);
        } catch (Throwable t) {
            try {
                Ledger.get(this).logProbe(postTime, channel, 0, "", "", false,
                        "处理异常：" + t, flatten(n));
            } catch (Throwable ignored) {
            }
        }
    }

    private void handleSafely(String channel, Notification n, long postTime) {
        String body = flatten(n);
        if (body.isEmpty()) return;

        Notify.Parsed p = Notify.parse(new Notify.Snapshot(channel, body, postTime));
        if (!p.hit) {
            // 以前这里直接 return，导致「收到了但没认出来」和「根本没收到」在自检里
            // 长得一模一样，排查时只能干瞪眼。凡是读到了金额的，都留一行原文。
            if (p.cents > 0) {
                Ledger.get(this).logProbe(postTime, channel, p.cents, p.merchant, "",
                        false, p.reason == null || p.reason.isEmpty() ? "未命中消费规则" : p.reason,
                        body);
            }
            return;
        }

        long ts = postTime;
        if (ts <= 0) ts = System.currentTimeMillis();

        Ledger db = Ledger.get(this);

        if (p.refund && p.cents > 0) {
            // 退款不是收入，是把原来那笔支出退回来：记一笔负数，挂在原账上
            long orig = db.findRefundTarget(p.cents, p.merchant, ts);
            String cat = p.category;
            if (orig > 0) {
                Ledger.Row r = db.row(orig);
                if (r != null && r.category != null && !r.category.isEmpty()) cat = r.category;
            }
            long id = db.addRefund(ts, p.cents, channel, p.merchant, cat, orig);
            db.logProbe(ts, channel, p.cents, p.merchant, cat, id > 0,
                    orig > 0 ? "退款，已挂到原账" : "退款，但没找到原单", body);
            return;
        }
        if (p.incoming || p.cents <= 0) {
            db.logProbe(ts, channel, p.cents, p.merchant, "", false, p.reason, body);
            return;
        }

        int kind = p.transfer ? 1 : 0;
        // 你手工改过的商户优先，其次才走关键词规则
        String learned = db.learnedCategory(p.merchant);
        String category = kind == 1 ? Rules.TRANSFER : (learned != null ? learned : p.category);

        // 同一条通知被系统重投时，渠道、金额、正文、还有投递的那个 90 秒桶都一样；
        // 换个金额、换句话、或者隔了很久再付一次同样的钱，指纹就不同了
        String sig = Notify.fingerprint(channel, p.cents, body, ts);
        int r = db.add(ts, p.cents, channel, p.merchant, category, kind, sig);
        if (r == 0) {
            db.logProbe(ts, channel, p.cents, p.merchant, category, false, "同一条通知重复投递，已跳过", body);
        } else if (r == 1) {
            db.logProbe(ts, channel, p.cents, p.merchant, category, true, kind == 1 ? "记为往来" : "已记账", body);
        } else {
            db.logProbe(ts, channel, p.cents, p.merchant, category, true, "已记账（疑似重复）", body);
        }
    }

    /** 把标题、正文、大文本、多行文本拼成一段，供统一解析 */
    private String flatten(Notification n) {
        StringBuilder sb = new StringBuilder();
        Bundle e = n.extras;
        if (e == null) return "";
        append(sb, e.getCharSequence(Notification.EXTRA_TITLE));
        append(sb, e.getCharSequence(Notification.EXTRA_TEXT));
        append(sb, e.getCharSequence(Notification.EXTRA_BIG_TEXT));
        append(sb, e.getCharSequence(Notification.EXTRA_SUB_TEXT));
        CharSequence[] lines = e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        if (lines != null) {
            for (CharSequence l : lines) append(sb, l);
        }
        return sb.toString().trim();
    }

    private void append(StringBuilder sb, CharSequence cs) {
        if (cs == null) return;
        String s = cs.toString().trim();
        if (s.isEmpty()) return;
        if (sb.indexOf(s) >= 0) return;
        if (sb.length() > 0) sb.append('\n');
        sb.append(s);
    }
}