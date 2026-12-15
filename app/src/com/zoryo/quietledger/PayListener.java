package com.zoryo.quietledger;

import android.app.Notification;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 只在通知到达的瞬间读一次内容，提取金额、商户、时间，
 * 然后丢掉原文，不落盘、不上传。
 */
public class PayListener extends NotificationListenerService {

    private static final String WECHAT = "com.tencent.mm";
    private static final String ALIPAY = "com.eg.android.AlipayGphone";
    private static final String UNIONPAY = "com.unionpay";

    private static final Pattern P_YUAN = Pattern.compile("([0-9]{1,6}(?:\\.[0-9]{1,2})?)\\s*(?:元|块)");
    private static final Pattern P_SYM = Pattern.compile("[¥￥]\\s*([0-9]{1,6}(?:\\.[0-9]{1,2})?)");
    private static final Pattern P_TO = Pattern.compile("向(.{1,24}?)(?:付款|转账|支付)");
    private static final Pattern P_SHOP = Pattern.compile("商户(?:名称)?[:：]?\\s*(.{1,24})");
    /** 银行文案常见：「在XX消费」「收款方：XX」 */
    private static final Pattern P_AT = Pattern.compile("在(.{1,24}?)(?:消费|支付|付款|扣款)");
    private static final Pattern P_PAYEE = Pattern.compile("(?:收款方|对方户名|户名)[:：]?\\s*(.{1,20})");
    /** 余额、尾号这些片段会干扰金额和商户的提取，先剔掉 */
    private static final Pattern P_BAL = Pattern.compile("(?:可用)?余额[:：]?\\s*[¥￥]?\\s*[0-9,]+(?:\\.[0-9]{1,2})?\\s*元?");
    private static final Pattern P_TAIL = Pattern.compile("(?:尾号|卡号|账号)\\s*[0-9*]{3,}");

    private static final String[] INCOMING = {"收款", "到账", "入账", "退款", "退回", "已收钱", "收钱"};
    private static final String[] TRANSFER = {"转账", "红包", "还款", "提现", "充值到", "零钱通", "余额宝", "亲属卡"};
    /** 兜底判据：正文里出现这些词，才认为这条通知跟钱有关，聊天消息不会进自检日志 */
    private static final String[] PAY_HINT = {"支付", "付款", "消费", "扣款", "已扣", "转账", "收款", "到账", "入账", "账单", "退款", "退回"};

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
        String channel = channelOf(sbn.getPackageName());
        if (channel == null) return;
        // 通知对象只是数据，跨线程读是安全的；这里不做任何字符串处理和数据库操作
        final Notification n = sbn.getNotification();
        final long postTime = sbn.getPostTime();
        WORKER.execute(() -> handle(channel, n, postTime));
    }

    private void handle(String channel, Notification n, long postTime) {
        String body = flatten(n);
        if (body.isEmpty()) return;

        // 银行推送里「余额」「尾号」会抢走金额和商户，先洗一遍再解析
        String parsed = "银行".equals(channel) ? cleanBank(body) : body;

        int cents = amountCents(parsed);
        boolean incoming = containsAny(body, INCOMING);
        // 微信的聊天消息也从 com.tencent.mm 来，这里必须先挡掉，否则自检日志会被聊天刷满
        if (cents <= 0 && !incoming && !containsAny(body, PAY_HINT)) return;

        long ts = postTime;
        if (ts <= 0) ts = System.currentTimeMillis();

        Ledger db = Ledger.get(this);

        if (incoming) {
            db.logProbe(ts, channel, 0, "", "", false, "收款/退款，不算支出", body);
            return;
        }
        if (cents <= 0) {
            db.logProbe(ts, channel, 0, merchantOf(parsed, channel), "", false, "没读到金额", body);
            return;
        }

        int kind = containsAny(body, TRANSFER) ? 1 : 0;
        String merchant = merchantOf(parsed, channel);
        String category;
        if (kind == 1) {
            category = Rules.TRANSFER;
        } else {
            // 你手工改过的商户优先，其次才走关键词规则
            String learned = db.learnedCategory(merchant);
            category = learned != null ? learned : Rules.classify(merchant, channel);
        }

        // 同一条通知被系统重投时，渠道、金额、正文完全一样；换个金额或换句话就不一样了
        String sig = fingerprint(channel, cents, body);
        int r = db.add(ts, cents, channel, merchant, category, kind, sig);
        if (r == 0) {
            db.logProbe(ts, channel, cents, merchant, category, false, "同一条通知重复投递，已跳过", body);
        } else if (r == 1) {
            db.logProbe(ts, channel, cents, merchant, category, true, kind == 1 ? "记为往来" : "已记账", body);
        } else {
            db.logProbe(ts, channel, cents, merchant, category, true, "已记账（疑似重复）", body);
        }
    }

    private String channelOf(String pkg) {
        if (WECHAT.equals(pkg)) return "微信";
        if (ALIPAY.equals(pkg)) return "支付宝";
        if (UNIONPAY.equals(pkg)) return "云闪付";
        if (pkg != null && pkg.contains("bank")) return "银行";
        return null;
    }

    /**
     * 内容指纹，只用来识别「同一条通知被重复投递」这一种情况。
     * 取渠道、金额、正文三个要素做 SHA-256，截前 12 字节。
     * 注意它不能用来判「是不是同一笔交易」——两杯同样的咖啡，指纹就是一样的，
     * 那种情况交给 add() 里的时间窗去标「疑似重复」，不在这里丢数据。
     */
    private String fingerprint(String channel, int cents, String body) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            md.update((channel + "|" + cents + "|" + body).getBytes("UTF-8"));
            byte[] h = md.digest();
            StringBuilder sb = new StringBuilder(24);
            for (int i = 0; i < 12; i++) {
                sb.append(Character.forDigit((h[i] >> 4) & 0xF, 16));
                sb.append(Character.forDigit(h[i] & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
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

    private boolean containsAny(String s, String[] keys) {
        for (String k : keys) {
            if (s.contains(k)) return true;
        }
        return false;
    }

    private int amountCents(String body) {
        Matcher m = P_YUAN.matcher(body);
        if (!m.find()) {
            m = P_SYM.matcher(body);
            if (!m.find()) return 0;
        }
        try {
            return (int) Math.round(Double.parseDouble(m.group(1)) * 100);
        } catch (Exception e) {
            return 0;
        }
    }

    private String merchantOf(String body, String channel) {
        Matcher m = P_TO.matcher(body);
        if (m.find()) return clean(m.group(1));

        m = P_SHOP.matcher(body);
        if (m.find()) return clean(m.group(1));

        m = P_AT.matcher(body);
        if (m.find()) {
            String s = clean(m.group(1));
            if (s.length() >= 2) return s;
        }

        m = P_PAYEE.matcher(body);
        if (m.find()) {
            String s = clean(m.group(1));
            if (s.length() >= 2) return s;
        }

        // 退一步：取最长的一段不含数字的中文，通常是商户名
        String best = null;
        List<String> junk = new ArrayList<>();
        junk.add("支付");
        junk.add("付款");
        junk.add("成功");
        junk.add("通知");
        junk.add("凭证");
        junk.add("账单");
        for (String line : body.split("\\n")) {
            String s = line.trim();
            if (s.length() < 2 || s.length() > 20) continue;
            if (s.matches(".*[0-9].*")) continue;
            boolean skip = false;
            for (String j : junk) {
                if (s.contains(j)) { skip = true; break; }
            }
            if (skip) continue;
            if (best == null || s.length() > best.length()) best = s;
        }
        if (best != null) return clean(best);
        return "银行".equals(channel) ? "银行卡消费" : channel + "支付";
    }

    /** 银行的动账推送：去掉余额、尾号、人民币这些噪声，只留「什么时间、什么地方、花了多少」 */
    private String cleanBank(String s) {
        String r = P_BAL.matcher(s).replaceAll(" ");
        r = P_TAIL.matcher(r).replaceAll(" ");
        r = r.replace("人民币", " ").replace("RMB", " ");
        r = r.replaceAll("[ \\t]{2,}", " ").replaceAll("\\n{2,}", "\n");
        return r.trim();
    }

    private String clean(String s) {
        if (s == null) return "";
        String r = s.trim().replaceAll("[,，。.、:：\\s]+$", "");
        if (r.length() > 20) r = r.substring(0, 20);
        return r;
    }
}