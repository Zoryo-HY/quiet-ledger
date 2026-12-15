package com.zoryo.quietledger;

import android.app.Notification;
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

    private void handle(String channel, Notification n, long postTime) {
        String body = flatten(n);
        if (body.isEmpty()) return;

        Notify.Parsed p = Notify.parse(new Notify.Snapshot(channel, body, postTime));
        if (!p.hit) return;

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