package com.zoryo.quietledger;

import java.util.Calendar;

/**
 * 月份区间。offset 0 是本个月，-1 是上个月，以此类推。
 * 所有「这个月花了多少」的统计都走这里，避免各页面各算一套。
 */
public final class Range {

    private Range() {
    }

    private static Calendar base(int offset) {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.DAY_OF_MONTH, 1);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        c.add(Calendar.MONTH, offset);
        return c;
    }

    /** 这个月 1 号 0 点 */
    public static long start(int offset) {
        return base(offset).getTimeInMillis();
    }

    /** 下个月 1 号 0 点，查询一律区间左闭右开 */
    public static long end(int offset) {
        Calendar c = base(offset);
        c.add(Calendar.MONTH, 1);
        return c.getTimeInMillis();
    }

    /** 头部标题：2026 年 12 月 */
    public static String title(int offset) {
        Calendar c = base(offset);
        return c.get(Calendar.YEAR) + " 年 " + (c.get(Calendar.MONTH) + 1) + " 月";
    }

    /** 句子里的说法：本月 / 上月 / 7 月 */
    public static String label(int offset) {
        if (offset == 0) return "本月";
        if (offset == -1) return "上月";
        Calendar c = base(offset);
        return (c.get(Calendar.MONTH) + 1) + " 月";
    }
}