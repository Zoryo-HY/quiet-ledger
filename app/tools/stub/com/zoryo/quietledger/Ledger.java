package com.zoryo.quietledger;

/**
 * 桌面自测用的 Ledger 桩。真实那个是 SQLiteOpenHelper，拉到 PC 上编译不了；
 * 而账单解析里真正容易错的是「金额、时间、收支方向」，不是 SQL。所以这里只留签名、返回空结果，
 * 让 match() 走「一笔都没有」的冷启动分支——那正好是新用户第一次导入的场景。
 *
 * 这个文件只在 app/tools 的自测里参与编译，不进 APK。
 */
public class Ledger {

    public long idByOrderNo(String orderNo) {
        return 0;
    }

    public long idNear(int cents, long fromTs, long toTs) {
        return 0;
    }

    public String merchantById(long id) {
        return "";
    }

    public long addImported(long ts, int cents, String channel, String merchant, String category,
                            int kind, boolean suspect, String orderNo, int batchId) {
        return 1;
    }

    public void markSeenInBill(long txnId, String orderNo, int batchId, long seenAt) {
    }

    /** 找退款的原账。桩里一律「没找到」，正好走「退款但无原单」这条分支 */
    public long findRefundTarget(int cents, String merchant, long refundTs) {
        return 0;
    }

    public long addRefund(long ts, int cents, String channel, String merchant, String category,
                          long refundOf) {
        return 1;
    }

    /** 导入后回头认「待关联」退款。桩里没有库，认不出任何一笔 */
    public int relinkRefunds() {
        return 0;
    }

    public void addRecon(String source, long periodStart, long periodEnd,
                         int matched, int added, int ambiguous, int skipped, int unmatched, int batchId) {
    }

    /** 只声明 commit() 用到的那几个字段，够编译就行 */
    public static class Row {
        public String category = "";
    }

    public Row row(long id) {
        return null;
    }
}