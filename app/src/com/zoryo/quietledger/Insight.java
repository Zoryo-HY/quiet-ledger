package com.zoryo.quietledger;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 结论层：把统计结果压成最多三句话。
 *
 * <p>原则（产品规范第一条）：
 * <ul>
 *   <li>先结论，后证据。这里只产出句子，不产出图表；图表在下面的证据区。</li>
 *   <li>没有足够证据就不生成结论。样本太少、上月没账、退款没挂上原消费，
 *       都直接说「暂时无法比较」，而不是硬凑一条看着聪明的洞察。</li>
 *   <li>每条结论都必须能追溯：{@link Line#target} 指向支撑它的那一段证据，
 *       点进去能看到对比的两个月、涉及的分类、商户和笔数。</li>
 * </ul>
 *
 * <p>三句话回答三个不同的问题：变了什么 / 为什么变 / 哪里可能记漏了。
 * 第三句和另外两句同样重要——数据完整度是分析体验的一部分，不是设置页里的技术说明。
 */
public final class Insight {

    /** 三句话分别指向的证据块 */
    public static final int T_CHANGE = 1;   // → 分类排行（含环比）
    public static final int T_WHY = 2;      // → 商户排行
    public static final int T_DATA = 3;     // → 数据完整度

    /** 少于这个笔数，任何「习惯」「趋势」的判断都不作数 */
    private static final int MIN_SAMPLE = 3;
    /** 总额变化小于这个比例，算持平，不硬说「涨了」 */
    private static final double FLAT_PCT = 3.0;

    private Insight() {
    }

    /** 一句话。gated 表示这条因为数据不足而没有生成结论。 */
    public static final class Line {
        public final int target;
        public final String label;
        public final String body;
        public final String action;
        public final boolean gated;

        Line(int target, String label, String body, String action, boolean gated) {
            this.target = target;
            this.label = label;
            this.body = body;
            this.action = action;
            this.gated = gated;
        }

        /** 导航按钮上的字，给人的动作对应得上 */
        public String actionText() {
            switch (target) {
                case T_CHANGE:
                    return "查看分类与趋势 ›";
                case T_WHY:
                    return "查看商户明细 ›";
                default:
                    return "检查数据完整度 ›";
            }
        }
    }

    /**
     * @param samePoint 本月只和上月同期比（跨月才比整月），避免月初看着像省钱了
     */
    public static List<Line> build(Ledger db, long from, long to,
                                   long prevFrom, long prevTo, boolean samePoint) {
        List<Line> out = new ArrayList<>(3);

        long sum = 0;
        int count = 0;
        for (Ledger.Stat s : db.stats(from, to)) {
            sum += s.cents;
            count += s.count;
        }
        long prevSum = db.sumCents(prevFrom, prevTo);
        int prevCount = 0;
        for (Ledger.Stat s : db.stats(prevFrom, prevTo)) {
            prevCount += s.count;
        }

        List<Ledger.Delta> deltas = db.categoryDelta(from, to, prevFrom, prevTo);
        String when = samePoint ? "上月同期" : "上月";

        // ---- 第一句：变了什么 ----
        Line change;
        Ledger.Delta top = null;
        double pct = 0;
        if (count == 0) {
            change = new Line(T_CHANGE, "变了什么",
                    "这个月还没有记录，等消费通知进来再看。", null, true);
        } else if (prevSum <= 0 || prevCount < MIN_SAMPLE) {
            change = new Line(T_CHANGE, "变了什么",
                    "当前记录不足，暂时无法比较——" + when + "只有 " + prevCount
                            + " 笔、¥" + MainActivity.money(prevSum) + "。", null, true);
        } else {
            long diff = sum - prevSum;
            pct = diff * 100.0 / prevSum;
            if (Math.abs(pct) < FLAT_PCT) {
                change = new Line(T_CHANGE, "变了什么",
                        "这个月 ¥" + MainActivity.money(sum) + "，和" + when + "基本持平，结构上没有明显变化。",
                        null, false);
            } else {
                top = biggestMove(deltas, diff > 0);
                StringBuilder sb = new StringBuilder();
                sb.append("比").append(when).append(diff > 0 ? "多花 ¥" : "少花 ¥")
                        .append(MainActivity.money(Math.abs(diff)))
                        .append("（").append(diff > 0 ? "+" : "−")
                        .append(String.format(Locale.CHINA, "%.1f%%", Math.abs(pct))).append("）");
                if (top != null) {
                    sb.append("，主要").append(diff > 0 ? "来自" : "少在").append(top.category);
                    // 上月这一类一分钱都没有，那是「新增」，不是「增长」。混着说会觉得什么都涨了
                    if (top.prev <= 0) sb.append("（上月没有这一类，属新增支出）");
                    sb.append("。");
                } else {
                    sb.append("，分散在多个分类里，没有哪一类单独占大头。");
                }
                change = new Line(T_CHANGE, "变了什么", sb.toString(), null, false);
            }
        }
        out.add(change);

        // ---- 第二句：为什么变 ----
        Line why;
        if (change.gated) {
            why = new Line(T_WHY, "为什么变",
                    "先要有两个月可比的数据，才谈得上原因。", null, true);
        } else if (top == null) {
            why = new Line(T_WHY, "为什么变",
                    "各类的变化都不大，没有哪一个分类能单独解释这个月的差别。", null, true);
        } else {
            why = explain(db, top.category, from, to, prevFrom, prevTo, pct < 0);
        }
        out.add(why);

        // ---- 第三句：哪里可能记漏了 ----
        out.add(dataGap(db, from, to));

        return out;
    }

    /**
     * 变化最大的那个分类。要求金额变化够大才有资格当「主要原因」：
     * 至少 20 块，或者相当于该分类本月金额的四分之一。
     */
    private static Ledger.Delta biggestMove(List<Ledger.Delta> deltas, boolean up) {
        Ledger.Delta best = null;
        for (Ledger.Delta d : deltas) {
            long diff = d.diff();
            if (up ? diff <= 0 : diff >= 0) continue;
            long bar = Math.max(2000, Math.abs(d.cur) / 4);
            if (Math.abs(diff) < bar) continue;
            if (best == null || Math.abs(diff) > Math.abs(best.diff())) best = d;
        }
        return best;
    }

    /**
     * 归因：只在这一个分类内部找它的头号商户，再看「次数」和「单次金额」谁在变。
     *
     * <p>不做跨商户的名称猜测——商户名识别不准的时候，猜错比不说更糟。
     */
    private static Line explain(Ledger db, String category, long from, long to,
                                long prevFrom, long prevTo, boolean down) {
        List<Ledger.MerchantStat> cur = db.merchantsOf(category, from, to, 3);
        if (cur.isEmpty()) {
            return new Line(T_WHY, "为什么变",
                    "「" + category + "」这一类的商户名还没识别出来，不好判断是笔数还是单价变了。", null, true);
        }
        Ledger.MerchantStat m = cur.get(0);
        if (m.count < 2) {
            return new Line(T_WHY, "为什么变",
                    "「" + category + "」这个月只有 " + m.count + " 笔，还看不出规律。", null, true);
        }

        long avgCur = m.cents / Math.max(1, m.count);
        Ledger.MerchantStat p = null;
        for (Ledger.MerchantStat x : db.merchantsOf(category, prevFrom, prevTo, 8)) {
            if (x.name != null && x.name.equals(m.name)) {
                p = x;
                break;
            }
        }

        if (p == null || p.count == 0) {
            // 上月找不到同一个商户：只陈述事实，不编原因
            return new Line(T_WHY, "为什么变",
                    "多出来的钱主要在「" + m.name + "」：本月 " + m.count + " 笔、¥"
                            + MainActivity.money(m.cents) + "，单次均 ¥" + MainActivity.money(avgCur)
                            + "。上月这个商户没有可对照的记录。", null, false);
        }

        long avgPrev = p.cents / Math.max(1, p.count);
        int countDiff = m.count - p.count;
        double avgMove = avgPrev > 0 ? (avgCur - avgPrev) * 100.0 / avgPrev : 0;

        String body;
        if (countDiff >= 2 && Math.abs(avgMove) <= 8) {
            body = "「" + m.name + "」去了 " + m.count + " 次（" + (p.count) + " 次），单次均 ¥"
                    + MainActivity.money(avgCur) + "，基本没变——" + (down ? "少花的" : "多花的")
                    + "是次数，不是单笔变贵。";
        } else if (Math.abs(countDiff) <= 1 && avgMove > 8) {
            body = "「" + m.name + "」次数差不多（" + p.count + " → " + m.count + " 次），单次从 ¥"
                    + MainActivity.money(avgPrev) + " 涨到 ¥" + MainActivity.money(avgCur) + "。";
        } else if (Math.abs(countDiff) <= 1 && avgMove < -8) {
            body = "「" + m.name + "」次数差不多（" + p.count + " → " + m.count + " 次），单次从 ¥"
                    + MainActivity.money(avgPrev) + " 降到 ¥" + MainActivity.money(avgCur) + "。";
        } else {
            body = "「" + m.name + "」本月 " + m.count + " 笔共 ¥" + MainActivity.money(m.cents)
                    + "，上月 " + p.count + " 笔共 ¥" + MainActivity.money(p.cents) + "。";
        }
        return new Line(T_WHY, "为什么变", body, null, false);
    }

    /**
     * 数据完整度。只报能确认的缺口，不编覆盖率百分比。
     * 没有缺口时也不吹「数据完整」，只说这次核了多少笔。
     */
    private static Line dataGap(Ledger db, long from, long to) {
        List<String> issues = new ArrayList<>();

        int pending = db.refundPendingCount(from, to);
        if (pending > 0) {
            issues.add("有 " + pending + " 笔退款还没挂上原消费，这部分净支出还不确定");
        }

        int cov = db.coverage(from, to);
        int bill = db.billBackedCount(from, to);
        if (cov == 1 && bill == 0) {
            issues.add("这个月还没和官方账单核对过，通知不弹的支出可能没记上");
        }

        List<Ledger.Recon> rs = db.latestRecon();
        if (rs.isEmpty()) {
            issues.add("还没导入过平台账单");
        } else {
            Ledger.Recon last = rs.get(rs.size() - 1);
            long age = System.currentTimeMillis() - last.periodEnd;
            if (age > 35L * 24 * 3600 * 1000) {
                issues.add("账单只核到 " + day(last.periodEnd) + "，之后的只有通知记录");
            }
        }

        StringBuilder sb = new StringBuilder();
        if (issues.isEmpty()) {
            sb.append("这个月没有发现明显缺口");
            if (bill > 0) sb.append("，其中 ").append(bill).append(" 笔已与账单核对");
            sb.append("。");
            return new Line(T_DATA, "哪里可能记漏了", sb.toString(), null, false);
        }
        int n = 0;
        for (String s : issues) {
            if (n == 2) break;
            if (n > 0) sb.append("；");
            sb.append(s);
            n++;
        }
        sb.append("。");
        return new Line(T_DATA, "哪里可能记漏了", sb.toString(), null, false);
    }

    private static String day(long ts) {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy.M.d", Locale.CHINA);
        return f.format(new java.util.Date(ts));
    }
}