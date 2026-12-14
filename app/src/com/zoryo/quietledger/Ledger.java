package com.zoryo.quietledger;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

/**
 * 本机数据库。没有网络权限，也没有云备份，数据只落在应用私有目录里。
 */
public class Ledger extends SQLiteOpenHelper {

    private static final String DB_NAME = "q.db";
    private static final int DB_VER = 1;
    private static final long DEDUP_WINDOW_MS = 180000L; // 三分钟内同渠道同金额视为同一笔

    private static Ledger instance;

    public static synchronized Ledger get(Context ctx) {
        if (instance == null) {
            instance = new Ledger(ctx.getApplicationContext());
        }
        return instance;
    }

    private Ledger(Context ctx) {
        super(ctx, DB_NAME, null, DB_VER);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE txn (" +
                "_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "ts INTEGER NOT NULL," +
                "cents INTEGER NOT NULL," +
                "channel TEXT," +
                "merchant TEXT," +
                "category TEXT," +
                "kind INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE INDEX idx_ts ON txn(ts)");
        db.execSQL("CREATE INDEX idx_dedup ON txn(cents, channel, ts)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // v1 不涉及迁移
    }

    /**
     * @param kind 0 消费，1 资金往来（转账、还款、退款等，不计入支出）
     * @return true 表示真的记了一笔，false 表示判定为重复或无效而跳过
     */
    public synchronized boolean add(long ts, int cents, String channel, String merchant, String category, int kind) {
        if (cents <= 0) return false;
        SQLiteDatabase db = getWritableDatabase();

        Cursor c = db.rawQuery(
                "SELECT _id FROM txn WHERE cents=? AND channel IS ? AND ts BETWEEN ? AND ? LIMIT 1",
                new String[]{String.valueOf(cents), channel, String.valueOf(ts - DEDUP_WINDOW_MS), String.valueOf(ts + DEDUP_WINDOW_MS)});
        boolean dup = c.moveToFirst();
        c.close();
        if (dup) return false;

        ContentValues v = new ContentValues();
        v.put("ts", ts);
        v.put("cents", cents);
        v.put("channel", channel);
        v.put("merchant", Crypto.encrypt(merchant));
        v.put("category", category);
        v.put("kind", kind);
        return db.insert("txn", null, v) > 0;
    }

    public long sumCents(long fromTs, long toTs) {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery("SELECT SUM(cents) FROM txn WHERE kind=0 AND ts>=? AND ts<?",
                new String[]{String.valueOf(fromTs), String.valueOf(toTs)});
        long s = 0;
        if (c.moveToFirst() && !c.isNull(0)) s = c.getLong(0);
        c.close();
        return s;
    }

    public int countRange(long fromTs, long toTs) {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery("SELECT COUNT(*) FROM txn WHERE kind=0 AND ts>=? AND ts<?",
                new String[]{String.valueOf(fromTs), String.valueOf(toTs)});
        int n = 0;
        if (c.moveToFirst()) n = c.getInt(0);
        c.close();
        return n;
    }

    public int total() {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery("SELECT COUNT(*) FROM txn", null);
        int n = 0;
        if (c.moveToFirst()) n = c.getInt(0);
        c.close();
        return n;
    }

    public Cursor recent(int limit) {
        SQLiteDatabase db = getReadableDatabase();
        return db.rawQuery(
                "SELECT _id, ts, cents, channel, merchant, category, kind FROM txn ORDER BY ts DESC LIMIT ?",
                new String[]{String.valueOf(limit)});
    }

    public void clearAll() {
        getWritableDatabase().delete("txn", null, null);
    }
}