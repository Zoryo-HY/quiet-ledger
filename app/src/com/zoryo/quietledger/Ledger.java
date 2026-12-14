package com.zoryo.quietledger;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 本机数据库。数据只落在应用私有目录里，没有云备份。
 */
public class Ledger extends SQLiteOpenHelper {

    private static final String DB_NAME = "q.db";
    private static final int DB_VER = 2;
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

    /** 一个分类的合计 */
    public static final class Stat {
        public final String category;
        public final long cents;
        public final int count;

        Stat(String category, long cents, int count) {
            this.category = category;
            this.cents = cents;
            this.count = count;
        }
    }

    /** 某个分类下的商户合计 */
    public static final class MerchantStat {
        public final String name;
        public final long cents;
        public final int count;

        MerchantStat(String name, long cents, int count) {
            this.name = name;
            this.cents = cents;
            this.count = count;
        }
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
        db.execSQL("CREATE INDEX idx_cat ON txn(category, ts)");
        createLearn(db);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            createLearn(db);
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_cat ON txn(category, ts)");
            // 老的「餐饮」统一改叫「吃饭」，和新的分类名对齐
            db.execSQL("UPDATE txn SET category='吃饭' WHERE category='餐饮'");
        }
    }

    private void createLearn(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS learn (" +
                "merchant TEXT PRIMARY KEY," +
                "category TEXT NOT NULL)");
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

    /** 按分类汇总，金额从大到小 */
    public List<Stat> stats(long fromTs, long toTs) {
        List<Stat> out = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(
                "SELECT category, SUM(cents), COUNT(*) FROM txn WHERE kind=0 AND ts>=? AND ts<? GROUP BY category",
                new String[]{String.valueOf(fromTs), String.valueOf(toTs)});
        try {
            while (c.moveToNext()) {
                String cat = c.getString(0);
                if (cat == null || cat.isEmpty()) cat = Rules.OTHER;
                out.add(new Stat(cat, c.getLong(1), c.getInt(2)));
            }
        } finally {
            c.close();
        }
        Collections.sort(out, new Comparator<Stat>() {
            @Override
            public int compare(Stat a, Stat b) {
                return Long.compare(b.cents, a.cents);
            }
        });
        return out;
    }

    /** 某个分类下花钱最多的几个商户（商户名是加密存的，所以取出来在内存里合并） */
    public List<MerchantStat> merchantsOf(String category, long fromTs, long toTs, int limit) {
        Map<String, long[]> map = new HashMap<>();
        Map<String, Integer> counts = new HashMap<>();
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(
                "SELECT merchant, cents FROM txn WHERE kind=0 AND category=? AND ts>=? AND ts<?",
                new String[]{category, String.valueOf(fromTs), String.valueOf(toTs)});
        try {
            while (c.moveToNext()) {
                String m = Crypto.decrypt(c.getString(0));
                if (m == null || m.isEmpty()) m = "未识别商户";
                long[] v = map.get(m);
                if (v == null) {
                    map.put(m, new long[]{c.getLong(1)});
                    counts.put(m, 1);
                } else {
                    v[0] += c.getLong(1);
                    counts.put(m, counts.get(m) + 1);
                }
            }
        } finally {
            c.close();
        }
        List<MerchantStat> out = new ArrayList<>();
        for (Map.Entry<String, long[]> e : map.entrySet()) {
            out.add(new MerchantStat(e.getKey(), e.getValue()[0], counts.get(e.getKey())));
        }
        Collections.sort(out, new Comparator<MerchantStat>() {
            @Override
            public int compare(MerchantStat a, MerchantStat b) {
                return Long.compare(b.cents, a.cents);
            }
        });
        if (out.size() > limit) out = new ArrayList<>(out.subList(0, limit));
        return out;
    }

    /** 手工改过的分类会被记住，下次同一商户自动归类 */
    public String learnedCategory(String merchant) {
        if (merchant == null) return null;
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery("SELECT category FROM learn WHERE merchant=? LIMIT 1",
                new String[]{merchant.trim().toLowerCase()});
        String cat = null;
        try {
            if (c.moveToFirst()) cat = c.getString(0);
        } finally {
            c.close();
        }
        return cat;
    }

    public void remember(String merchant, String category) {
        if (merchant == null || merchant.trim().isEmpty()) return;
        ContentValues v = new ContentValues();
        v.put("merchant", merchant.trim().toLowerCase());
        v.put("category", category);
        getWritableDatabase().insertWithOnConflict("learn", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public void setCategory(long id, String category) {
        ContentValues v = new ContentValues();
        v.put("category", category);
        getWritableDatabase().update("txn", v, "_id=?", new String[]{String.valueOf(id)});
    }

    public void clearAll() {
        getWritableDatabase().delete("txn", null, null);
        getWritableDatabase().delete("learn", null, null);
    }
}