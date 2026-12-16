package com.zoryo.quietledger;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 本机数据库。数据只落在应用私有目录里，没有云备份。
 */
public class Ledger extends SQLiteOpenHelper {

    private static final String DB_NAME = "q.db";
    private static final int DB_VER = 13;
    /**
     * 同渠道、同金额、这个窗口内又来了第二条——不再当成重复丢掉，只是标成「疑似重复」。
     * 连买两杯同价咖啡就是这种情况，替用户删掉才是真丢账。
     * 真正重复投递的同一条通知靠 sig 唯一索引挡；而 sig 里已经带了这个宽度的时间桶
     * （见 Notify.fingerprint），所以这里是同一个数字，不会出现「指纹认新账、窗口还当旧账」的错位。
     */
    private static final long DEDUP_WINDOW_MS = Notify.DEDUP_BUCKET_MS;
    private static final long CROSS_WINDOW_MS = 60000L;  // 一分钟内跨渠道同金额，标成疑似重复
    private static final int PROBE_KEEP = 200;           // 自检日志只留最近 200 条

    private static Ledger instance;
    /** 只用来读「要不要留通知原文」这个开关，不参与数据库路径 */
    private final Context appCtx;

    public static synchronized Ledger get(Context ctx) {
        if (instance == null) {
            instance = new Ledger(ctx.getApplicationContext());
        }
        return instance;
    }

    private Ledger(Context ctx) {
        super(ctx, DB_NAME, null, DB_VER);
        this.appCtx = ctx.getApplicationContext();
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
                "kind INTEGER NOT NULL DEFAULT 0," +
                "suspect INTEGER NOT NULL DEFAULT 0," +
                "note TEXT," +
                "in_expense INTEGER NOT NULL DEFAULT 1," +
                "refund_of INTEGER NOT NULL DEFAULT 0," +
                "merchant_src INTEGER NOT NULL DEFAULT 0," +
                "category_src INTEGER NOT NULL DEFAULT 0," +
                "sig TEXT)");
        db.execSQL("CREATE INDEX idx_ts ON txn(ts)");
        db.execSQL("CREATE INDEX idx_dedup ON txn(cents, channel, ts)");
        db.execSQL("CREATE INDEX idx_cat ON txn(category, ts)");
        db.execSQL("CREATE UNIQUE INDEX idx_sig ON txn(sig)");
        createLearn(db);
        createProbe(db);
        createSources(db);
        createRecon(db);
        createFixed(db);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            createLearn(db);
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_cat ON txn(category, ts)");
            // 老的「餐饮」统一改叫「吃饭」，和新的分类名对齐
            db.execSQL("UPDATE txn SET category='吃饭' WHERE category='餐饮'");
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE txn ADD COLUMN suspect INTEGER NOT NULL DEFAULT 0");
            createProbe(db);
        }
        if (oldVersion < 4) {
            // 每一笔由用户自己决定算不算支出：转账这类默认不算，但可以手动打勾
            db.execSQL("ALTER TABLE txn ADD COLUMN note TEXT");
            db.execSQL("ALTER TABLE txn ADD COLUMN in_expense INTEGER NOT NULL DEFAULT 1");
            db.execSQL("UPDATE txn SET in_expense=0 WHERE kind=1");
        }
        if (oldVersion < 5) {
            // sig = 这条通知的内容指纹。同一条通知被系统重复投递时 sig 相同，
            // 靠唯一索引挡在数据库层，比「先查后写」可靠（进程重启也不怕）。
            // 老数据 sig 为 NULL，SQLite 的唯一索引允许多个 NULL，不影响。
            db.execSQL("ALTER TABLE txn ADD COLUMN sig TEXT");
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_sig ON txn(sig)");
            createSources(db);
        }
        if (oldVersion < 6) {
            // 同一个订单号在同一来源里只能出现一次，防止把同一份账单连导两遍。
            // 先删普通索引再建唯一索引：老库里如果已经有重复行，建索引会失败，
            // 所以先清掉重复的（保留最早的一条），再建。
            db.execSQL("DROP INDEX IF EXISTS idx_src_order");
            db.execSQL("DELETE FROM transaction_sources WHERE order_no IS NOT NULL AND _id NOT IN " +
                    "(SELECT MIN(_id) FROM transaction_sources WHERE order_no IS NOT NULL GROUP BY source, order_no)");
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_src_order ON transaction_sources(source, order_no)");
        }
        if (oldVersion < 7) {
            // 退款不再当收入丢掉，而是记成一行 kind=2 的负数事件，挂在原账上。
            // refund_of 指向原账 _id，0 表示没找到原单（跨月太久、或通知里没有商户口径）。
            db.execSQL("ALTER TABLE txn ADD COLUMN refund_of INTEGER NOT NULL DEFAULT 0");
        }
        if (oldVersion < 8) {
            // 记「哪个来源的哪一段账单核对过」。以前只有一句话说数据来自通知还是账单，
            // 用户三个月不导账单，缺口就又变隐形了。有了这张表，能明确说「微信核到 11 月 30 日」。
            createRecon(db);
        }
        if (oldVersion < 9) {
            // 商户名是从哪来的：0 自动解析（通知/账单新增）、1 账单回填、2 用户手改。
            // 加这一列是为了让「账单回填」不会覆盖用户自己打的名字——那是人写的，机器不该改。
            db.execSQL("ALTER TABLE txn ADD COLUMN merchant_src INTEGER NOT NULL DEFAULT 0");
        }
        if (oldVersion < 10) {
            // 分类单独有自己的来源，和商户名互不牵连。
            // 只改商户名不代表用户确认了分类，所以不能整笔冻结；反过来也一样。
            // 0 自动解析、1 账单回填、2 用户手改（2 永不被覆盖）。
            db.execSQL("ALTER TABLE txn ADD COLUMN category_src INTEGER NOT NULL DEFAULT 0");
        }
        if (oldVersion < 11) {
            // 固定支出候选。纯新增一张表，txn 一个字节都不动
            createFixed(db);
        }
        if (oldVersion >= 11 && oldVersion < 12) {
            // 11 版的 fixed 直接拿密文商户名当唯一键。txn 的商户名是逐条加密的，
            // 同一个「房租」每次密文都不一样，于是三个月被拆成三条互不相干的行，
            // 永远凑不够「连续三个月」。12 版加一列 mkey 专供分组和唯一索引，
            // merchant 仍然只存密文。fixed 是纯派生数据，重建不影响任何账目。
            db.execSQL("DROP TABLE IF EXISTS fixed");
            createFixed(db);
        }
        if (oldVersion < 13) {
            // 12 版的 mkey 存的是明文商户名，等于把 merchant 那列的加密绕开了。
            // 13 版改成 HMAC-SHA256(设备密钥, 归一化商户名) 的十六进制，64 个字符，
            // 既稳定可分组，又推不回原名。表结构没变，但已有的行全是明文，只能重建。
            // 依然是纯派生数据：删掉重扫，账目一个字节不动。
            db.execSQL("DROP TABLE IF EXISTS fixed");
            createFixed(db);
        }
    }

    /**
     * 账单核对记录。**只存核对结果和范围，不存账单内容**。
     * 一条记录 = 某次导入：哪个来源、覆盖哪段时间、匹配上几笔、新增几笔、几笔待确认、跳过几笔。
     * 有了它，Data 页能说清「微信核对到哪天、支付宝停在哪个月」，而不是假装知道缺了多少。
     */
    private void createRecon(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS recon (" +
                "_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "source TEXT NOT NULL," +
                "period_start INTEGER NOT NULL," +
                "period_end INTEGER NOT NULL," +
                "imported_at INTEGER NOT NULL," +
                "matched INTEGER NOT NULL DEFAULT 0," +
                "added INTEGER NOT NULL DEFAULT 0," +
                "ambiguous INTEGER NOT NULL DEFAULT 0," +
                "skipped INTEGER NOT NULL DEFAULT 0," +
                "unmatched INTEGER NOT NULL DEFAULT 0," +
                "batch_id INTEGER)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_recon ON recon(source, period_end)");
    }

    /**
     * 固定支出候选。**只存识别结果，txn 一个字节都不动**。
     *
     * <p>房租、物业费、话费、视频会员这些每个月准时来的钱，和一杯咖啡混在同一个总额里，
     * 看不出结构。这张表给它们单独一个身份，但说到底只是「换个角度看同一批账」：
     * 总支出、分类占比、月度对比的算法一行都没改，误判也不会让任何数字出错，
     * 最坏情况是某一项被归错了栏，用户点一下就能改回来。
     */
    private void createFixed(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS fixed (" +
                "_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                // mkey：分组键 = HMAC-SHA256(设备密钥, 归一化商户名)，64 位十六进制。
                // 不能拿 txn.merchant 分组——那是逐条加密的，同一商户每次密文都不同；
                // 也不能存明文商户名，那等于把 merchant 那列的加密绕开。
                "mkey TEXT NOT NULL," +
                // merchant：密文，和 txn 表一样只落密文，界面显示时才解
                "merchant TEXT NOT NULL," +
                "category TEXT," +
                "cents INTEGER NOT NULL," +
                "first_ts INTEGER NOT NULL," +
                "last_ts INTEGER NOT NULL," +
                "months INTEGER NOT NULL," +
                "hits INTEGER NOT NULL," +
                "state INTEGER NOT NULL DEFAULT 0)");
        // 同一商户、同一金额只算一项。换了套餐涨价，会形成新的一项，而不是覆盖旧的
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_fixed_key ON fixed(mkey, cents)");
    }

    /** 候选状态：等用户表态 / 用户确认 / 用户排除 */
    public static final int FIXED_PENDING = 0;
    public static final int FIXED_CONFIRMED = 1;
    public static final int FIXED_REJECTED = 2;

    /** 天生随机的分类，凑够三个月纯属巧合，不参与识别 */
    private static final String FIXED_SKIP = "吃饭";

    /** 一项固定支出 */
    public static final class Fixed {
        public final long id;
        public final String merchant;
        public final String category;
        public final long cents;
        public final long lastTs;
        public final int months;
        public final int state;

        Fixed(long id, String merchant, String category, long cents,
              long lastTs, int months, int state) {
            this.id = id;
            this.merchant = merchant;
            this.category = category;
            this.cents = cents;
            this.lastTs = lastTs;
            this.months = months;
            this.state = state;
        }
    }

    /** 扫描用的中间结果 */
    private static final class Acc {
        final String merchant;
        final long cents;
        String category;
        final java.util.TreeSet<String> months = new java.util.TreeSet<>();
        long first;
        long last;
        int hits;

        Acc(String merchant, long cents, String category) {
            this.merchant = merchant;
            this.cents = cents;
            this.category = category;
        }

        void add(long ts) {
            if (hits == 0) first = ts;
            last = ts;
            hits++;
            Calendar cal = Calendar.getInstance();
            cal.setTimeInMillis(ts);
            months.add(String.format(Locale.CHINA, "%04d-%02d",
                    cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1));
        }
    }

    /**
     * 扫一遍历史，重算固定支出候选，返回新增了几项。
     *
     * <p>规则刻意保守，四条同时成立才算候选：同一商户、同一金额、出现在至少 3 个不同的
     * 自然月、首末两笔相隔不超过 150 天。
     *
     * <p>宁可漏认。「吃饭」直接不参与——外卖和咖啡跨三个月重复同一个金额太正常了。
     * 多认一项，用户得手动排除一次；漏认一项，它只是暂时留在日常消费里，账面没有任何损失。
     *
     * <p>用户已经确认或排除的项不删，那是他的决定，下次扫描不会又冒出来。
     */
    public int scanFixed() {
        // 分组键先探一下。设备不支持 HMAC 密钥时直接退出：宁可这个功能不出候选，
        // 也绝不退回去把明文商户名写进库里。
        if (Crypto.mkey("probe") == null) return 0;
        SQLiteDatabase db = getWritableDatabase();
        Map<String, Acc> map = new LinkedHashMap<>();
        Cursor c = db.rawQuery(
                "SELECT merchant, cents, category, ts FROM txn " +
                        "WHERE in_expense=1 AND kind<>2 AND merchant IS NOT NULL AND merchant<>'' " +
                        "AND ts>0 ORDER BY ts", null);
        try {
            while (c.moveToNext()) {
                // 解密后才是真正的商户名。不这么做，「房租」三个月的三条密文互不相等，
                // 会被当成三个只出现过一次的商户，候选永远是零
                String m = Crypto.decrypt(c.getString(0));
                if (m == null) continue;
                m = m.trim();
                if (m.isEmpty()) continue;
                long cents = c.getLong(1);
                String cat = c.getString(2);
                long ts = c.getLong(3);
                String key = m + "\u0001" + cents;
                Acc a = map.get(key);
                if (a == null) {
                    a = new Acc(m, cents, cat);
                    map.put(key, a);
                } else if (cat != null) {
                    // 同一商户可能被改过分类，以最新一笔为准（按 ts 升序扫）
                    a.category = cat;
                }
                a.add(ts);
            }
        } finally {
            c.close();
        }

        int n = 0;
        db.beginTransaction();
        try {
            // 账被删掉之后（删示例、清空、恢复备份），对应的识别结果就成了幽灵：
            // 账里根本没有这笔，卡上还写着「每月 ¥1,200」。以 txn 里真实存在的
            // 「商户 + 金额」组合为准，对不上的行一律删掉——已确认的也删，
            // 它指向的那笔账已经不存在了，留着只是在骗人。
            // 幽灵判定的键必须和写进去的键一模一样，否则每一条都会被判成幽灵。
            // fixed 里存的是 HMAC，这里就不能拿明文商户名去比。
            java.util.Set<String> alive = new java.util.HashSet<>();
            for (Acc a : map.values()) {
                String mk = Crypto.mkey(a.merchant);
                if (mk != null) alive.add(mk + "\u0001" + a.cents);
            }
            List<Long> dead = new ArrayList<>();
            Cursor fc = db.rawQuery("SELECT _id, mkey, cents FROM fixed", null);
            try {
                while (fc.moveToNext()) {
                    if (!alive.contains(fc.getString(1) + "\u0001" + fc.getLong(2))) {
                        dead.add(fc.getLong(0));
                    }
                }
            } finally {
                fc.close();
            }
            for (long id : dead) db.delete("fixed", "_id=?", new String[]{String.valueOf(id)});

            db.delete("fixed", "state=?", new String[]{String.valueOf(FIXED_PENDING)});
            for (Acc a : map.values()) {
                if (a.months.size() < 3) continue;
                if (a.last - a.first > 150L * 86_400_000L) continue;
                if (FIXED_SKIP.equals(a.category)) continue;
                String mk = Crypto.mkey(a.merchant);
                if (mk == null) continue;
                ContentValues v = new ContentValues();
                v.put("mkey", mk);
                v.put("merchant", Crypto.encrypt(a.merchant));
                v.put("category", a.category);
                v.put("cents", a.cents);
                v.put("first_ts", a.first);
                v.put("last_ts", a.last);
                v.put("months", a.months.size());
                v.put("hits", a.hits);
                v.put("state", FIXED_PENDING);
                if (db.insertWithOnConflict("fixed", null, v, SQLiteDatabase.CONFLICT_IGNORE) > 0) n++;
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return n;
    }

    /** 待确认的候选，金额大的在前 */
    public List<Fixed> pendingFixed() {
        return fixedQuery(FIXED_PENDING);
    }

    /** 用户确认过的固定支出，金额大的在前 */
    public List<Fixed> confirmedFixed() {
        return fixedQuery(FIXED_CONFIRMED);
    }

    private List<Fixed> fixedQuery(int state) {
        List<Fixed> out = new ArrayList<>();
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT _id, merchant, category, cents, last_ts, months, state FROM fixed " +
                        "WHERE state=? ORDER BY cents DESC", new String[]{String.valueOf(state)});
        try {
            while (c.moveToNext()) {
                out.add(new Fixed(c.getLong(0), Crypto.decrypt(c.getString(1)), c.getString(2),
                        c.getLong(3), c.getLong(4), c.getInt(5), c.getInt(6)));
            }
        } finally {
            c.close();
        }
        return out;
    }

    /** 已确认的固定支出合计。只是「其中的多少」，不是另一个总额 */
    public long sumConfirmedFixed() {
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT IFNULL(SUM(cents),0) FROM fixed WHERE state=?",
                new String[]{String.valueOf(FIXED_CONFIRMED)});
        long n = 0;
        try {
            if (c.moveToFirst()) n = c.getLong(0);
        } finally {
            c.close();
        }
        return n;
    }

    public void setFixedState(long id, int state) {
        ContentValues v = new ContentValues();
        v.put("state", state);
        getWritableDatabase().update("fixed", v, "_id=?", new String[]{String.valueOf(id)});
    }

    /** 识别过没有。只要有记录（不管什么状态）就算识别过，不再自动重扫 */
    public boolean hasFixed() {
        Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM fixed", null);
        boolean n = false;
        try {
            if (c.moveToFirst()) n = c.getInt(0) > 0;
        } finally {
            c.close();
        }
        return n;
    }

    /** 一次核对的结论 */
    public static final class Recon {
        public final String source;
        public final long periodStart;
        public final long periodEnd;
        public final long importedAt;
        public final int matched;
        public final int added;
        public final int ambiguous;
        public final int skipped;
        public final int unmatched;

        Recon(String source, long periodStart, long periodEnd, long importedAt,
              int matched, int added, int ambiguous, int skipped, int unmatched) {
            this.source = source;
            this.periodStart = periodStart;
            this.periodEnd = periodEnd;
            this.importedAt = importedAt;
            this.matched = matched;
            this.added = added;
            this.ambiguous = ambiguous;
            this.skipped = skipped;
            this.unmatched = unmatched;
        }
    }

    public void addRecon(String source, long periodStart, long periodEnd,
                         int matched, int added, int ambiguous, int skipped, int unmatched, int batchId) {
        ContentValues v = new ContentValues();
        v.put("source", source == null || source.isEmpty() ? "未知来源" : source);
        v.put("period_start", periodStart);
        v.put("period_end", periodEnd);
        v.put("imported_at", System.currentTimeMillis());
        v.put("matched", matched);
        v.put("added", added);
        v.put("ambiguous", ambiguous);
        v.put("skipped", skipped);
        v.put("unmatched", unmatched);
        v.put("batch_id", batchId);
        getWritableDatabase().insert("recon", null, v);
    }

    /** 每个来源最近的一次核对，新的在前 */
    public java.util.List<Recon> latestRecon() {
        java.util.List<Recon> out = new java.util.ArrayList<>();
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT source, period_start, period_end, imported_at, matched, added, ambiguous,"
                        + " skipped, unmatched FROM recon r"
                        + " WHERE _id = (SELECT MAX(_id) FROM recon WHERE source = r.source)"
                        + " ORDER BY imported_at DESC", null);
        try {
            while (c.moveToNext()) {
                out.add(new Recon(c.getString(0), c.getLong(1), c.getLong(2), c.getLong(3),
                        c.getInt(4), c.getInt(5), c.getInt(6), c.getInt(7), c.getInt(8)));
            }
        } finally {
            c.close();
        }
        return out;
    }

    /**
     * 一笔账可以有多个来源：通知记一次，官方账单又对上一次。
     * txn 仍然是唯一的事实表，统计 SQL 全都只看 txn，这里只负责「这钱是从哪知道的」。
     */
    private void createSources(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS transaction_sources (" +
                "_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "txn_id INTEGER NOT NULL," +
                "source TEXT NOT NULL," +
                "batch_id INTEGER," +
                "order_no TEXT," +
                "seen_at INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_src_txn ON transaction_sources(txn_id)");
        // 唯一：(同一来源 + 同一订单号) 只该有一条。重复导入同一份账单时靠它兜底，
        // 而不是靠上层每次都记得先查一遍。order_no 为空的行 SQLite 不管，正好——通知记的账没有订单号。
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_src_order ON transaction_sources(source, order_no)");
    }

    private void createLearn(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS learn (" +
                "merchant TEXT PRIMARY KEY," +
                "category TEXT NOT NULL)");
    }

    private void createProbe(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS probe (" +
                "_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "ts INTEGER NOT NULL," +
                "channel TEXT," +
                "cents INTEGER NOT NULL DEFAULT 0," +
                "merchant TEXT," +
                "category TEXT," +
                "ok INTEGER NOT NULL DEFAULT 0," +
                "reason TEXT," +
                "raw TEXT)");
    }

    /**
     * @param kind 0 消费，1 资金往来（转账、还款、退款等，不计入支出）
     * @param sig  通知内容指纹，用来挡「同一条通知重复投递」；手工补的不传，传 null
     * @return 0 同一条通知已经记过；1 正常记账；2 记了但疑似重复（同金额、时间挨得近）
     */
    public synchronized int add(long ts, int cents, String channel, String merchant, String category, int kind, String sig) {
        if (cents <= 0) return 0;
        SQLiteDatabase db = getWritableDatabase();

        // 先挡真重复：同一条通知被系统重投时内容指纹一样。
        // 用查询 + 唯一索引双保险，索引那边是最后一道闸，进程重启也不会漏。
        if (sig != null) {
            Cursor cs = db.rawQuery("SELECT _id FROM txn WHERE sig=? LIMIT 1", new String[]{sig});
            boolean seen = cs.moveToFirst();
            cs.close();
            if (seen) return 0;
        }

        // 同渠道、同金额、90 秒内又来一条：不丢了，只标「疑似重复」让用户自己看。
        // 连买两杯同价咖啡就是这种，替用户删掉就是真丢账。
        int suspect = 0;
        Cursor c = db.rawQuery(
                "SELECT _id FROM txn WHERE cents=? AND channel IS ? AND ts BETWEEN ? AND ? LIMIT 1",
                new String[]{String.valueOf(cents), channel, String.valueOf(ts - DEDUP_WINDOW_MS), String.valueOf(ts + DEDUP_WINDOW_MS)});
        if (c.moveToFirst()) suspect = 1;
        c.close();

        // 同金额、一分钟内、来自别的渠道：多半是支付宝和银行各弹了一条，同样只标记不合并
        if (suspect == 0) {
            Cursor c2 = db.rawQuery(
                    "SELECT _id FROM txn WHERE cents=? AND channel IS NOT ? AND ts BETWEEN ? AND ? LIMIT 1",
                    new String[]{String.valueOf(cents), channel, String.valueOf(ts - CROSS_WINDOW_MS), String.valueOf(ts + CROSS_WINDOW_MS)});
            if (c2.moveToFirst()) suspect = 1;
            c2.close();
        }

        ContentValues v = new ContentValues();
        v.put("ts", ts);
        v.put("cents", cents);
        v.put("channel", channel);
        v.put("merchant", Crypto.encrypt(merchant));
        v.put("category", category);
        v.put("kind", kind);
        v.put("suspect", suspect);
        // 转账、还款这类先默认不算支出，用户想算可以自己改
        v.put("in_expense", kind == 1 ? 0 : 1);
        if (sig != null) v.put("sig", sig);
        long id = db.insert("txn", null, v);
        if (id <= 0) return 0;

        addSource(db, id, "notification", null, ts);
        return suspect == 1 ? 2 : 1;
    }

    /** 记一笔来源。txn 是事实，这里是「这份事实是从哪知道的」，一笔可以有很多条 */
    public void addSource(SQLiteDatabase db, long txnId, String source, Integer batchId, long seenAt) {
        addSource(db, txnId, source, batchId, null, seenAt);
    }

    /** 带订单号的来源：账单导入时用它做「这一笔是不是已经在库里」的硬证据 */
    public void addSource(SQLiteDatabase db, long txnId, String source, Integer batchId, String orderNo, long seenAt) {
        ContentValues v = new ContentValues();
        v.put("txn_id", txnId);
        v.put("source", source);
        if (batchId != null) v.put("batch_id", batchId);
        if (orderNo != null && !orderNo.isEmpty()) v.put("order_no", orderNo);
        v.put("seen_at", seenAt);
        db.insertWithOnConflict("transaction_sources", null, v, SQLiteDatabase.CONFLICT_IGNORE);
    }

    /** 这个订单号以前导过吗，返回对应的 txn id，没有返回 0 */
    public long idByOrderNo(String orderNo) {
        if (orderNo == null || orderNo.isEmpty()) return 0;
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT txn_id FROM transaction_sources WHERE order_no=? LIMIT 1", new String[]{orderNo});
        long id = 0;
        try {
            if (c.moveToFirst()) id = c.getLong(0);
        } finally {
            c.close();
        }
        return id;
    }

    /**
     * 找一笔「金额相同、时间挨得近」的已有记录，用来判断账单里的这条是不是通知已经记过的那笔。
     * 通知里的时间可能和账单差几十秒，所以给一个窗口，宁可多认一分，也别把同一笔钱记两遍。
     */
    public long idNear(int cents, long fromTs, long toTs) {
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT _id FROM txn WHERE cents=? AND ts BETWEEN ? AND ? ORDER BY ABS(ts-?) LIMIT 1",
                new String[]{String.valueOf(cents), String.valueOf(fromTs), String.valueOf(toTs),
                        String.valueOf((fromTs + toTs) / 2)});
        long id = 0;
        try {
            if (c.moveToFirst()) id = c.getLong(0);
        } finally {
            c.close();
        }
        return id;
    }

    /**
     * 同样的窗口里有几笔候选。
     *
     * <p>判断「是不是同一笔」时用 {@link #idNear}（宁可多认一分，别记两遍）；
     * 但**回填商户名**必须看这个数：候选不唯一就说明不知道是哪一笔，不许挑一个改。
     */
    public int idNearCount(int cents, long fromTs, long toTs) {
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM txn WHERE cents=? AND ts BETWEEN ? AND ?",
                new String[]{String.valueOf(cents), String.valueOf(fromTs), String.valueOf(toTs)});
        int n = 0;
        try {
            if (c.moveToFirst()) n = c.getInt(0);
        } finally {
            c.close();
        }
        return n;
    }

    /**
     * 用官方账单里的商户名/分类补全一笔通知记下的账。返回是否真的写了。
     *
     * <p>这是 v1.8.3 的核心：通知只能给出「微信支付」，账单才有「瑞幸咖啡」。
     * 但补全比合并危险——合错了多一笔，数得出来；补错了一整个月都不会有人发现。所以规则一路往保守走：
     *
     * <ul>
     *   <li>用户自己改过的字段（*_src=2）永远不动，而且两个字段各管各的</li>
     *   <li>账单给的必须真的更可靠：未知 → 有效可以，有效 → 财付通-某某 不行</li>
     *   <li>分类只在「其他 → 具体」这一种升级时改，具体 → 其他 不动</li>
     * </ul>
     *
     * <p>幂等：没变化就不写。同一份账单导十次，结果和第一次一样。
     */
    public boolean backfillFromBill(long id, String billMerchant, String billCategory) {
        if (id <= 0) return false;
        Row r = row(id);
        if (r == null) return false;

        ContentValues v = new ContentValues();
        boolean touched = false;

        // 商户名：人写的永不动，账单名必须真的更可靠
        if (Import.needBackfill(r.merchant, r.merchantSrc, billMerchant)) {
            String next = billMerchant.trim();
            if (!next.equals(r.merchant == null ? "" : r.merchant.trim())) {
                v.put("merchant", Crypto.encrypt(next));
                v.put("merchant_src", 1);
                touched = true;
            }
        }

        // 分类：独立来源、独立判断。只补名字的时候不该顺手把 category_src 也改了
        if (Import.needCategoryBackfill(r.category, r.categorySrc, billCategory)) {
            v.put("category", billCategory.trim());
            v.put("category_src", 1);
            touched = true;
        }

        if (!touched) return false;                               // 幂等的关键：没变化就不写
        return getWritableDatabase().update("txn", v, "_id=?",
                new String[]{String.valueOf(id)}) > 0;
    }

    /** 用户自己改商户名。改完打上 src=2，以后账单回填一律绕开它 */
    public void setMerchant(long id, String name, String category) {
        if (id <= 0) return;
        String m = name == null ? "" : name.trim();
        if (m.isEmpty()) return;
        ContentValues v = new ContentValues();
        v.put("merchant", Crypto.encrypt(m));
        v.put("merchant_src", 2);
        if (category != null && !category.isEmpty()) {
            v.put("category", category);
            v.put("category_src", 2);
        }
        getWritableDatabase().update("txn", v, "_id=?", new String[]{String.valueOf(id)});
        if (!Rules.merchantUnknown(m)) remember(m, category);
    }

    /** 取一笔账的商户名（已解密）。账单对账时用来判断「同金额的那笔是不是同一家店」 */
    public String merchantById(long id) {
        if (id <= 0) return "";
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT merchant FROM txn WHERE _id=? LIMIT 1", new String[]{String.valueOf(id)});
        String m = "";
        try {
            if (c.moveToFirst()) m = Crypto.decrypt(c.getString(0));
        } finally {
            c.close();
        }
        return m == null ? "" : m;
    }

    /**
     * 账单导入落一笔。和 add() 的区别：suspect 由调用方定（导入侧的证据是订单号，不是时间窗），
     * 并且要把账单里的订单号一起写进 transaction_sources。
     */
    public long addImported(long ts, int cents, String channel, String merchant, String category,
                           int kind, boolean suspect, String orderNo, int batchId) {
        if (cents <= 0) return 0;
        SQLiteDatabase db = getWritableDatabase();
        ContentValues v = new ContentValues();
        v.put("ts", ts);
        v.put("cents", cents);
        v.put("channel", channel);
        v.put("merchant", Crypto.encrypt(merchant == null ? "" : merchant));
        v.put("category", category);
        v.put("kind", kind);
        v.put("suspect", suspect ? 1 : 0);
        v.put("in_expense", kind == 1 ? 0 : 1);
        // 这个名字来自官方账单，是可信的
        v.put("merchant_src", 1);
        long id = db.insert("txn", null, v);
        if (id <= 0) return 0;
        addSource(db, id, "bill", batchId, orderNo, ts);
        return id;
    }

    /**
     * 记一笔退款。cents 存正数，统计时才取负——存负数会让「求和」和「显示」两处都要记得取绝对值，
     * 迟早有一处忘掉。
     *
     * <p>refund_of 指向原账；找不到原单时传 0，这笔仍然冲减当月支出，只是详情页看不到「原单是哪一笔」。
     */
    public long addRefund(long ts, int cents, String channel, String merchant, String category,
                          long refundOf) {
        if (cents <= 0) return 0;
        SQLiteDatabase db = getWritableDatabase();
        ContentValues v = new ContentValues();
        v.put("ts", ts);
        v.put("cents", cents);
        v.put("channel", channel);
        v.put("merchant", Crypto.encrypt(merchant == null ? "" : merchant));
        v.put("category", category == null || category.isEmpty() ? Rules.OTHER : category);
        v.put("kind", 2);
        v.put("suspect", 0);
        // 退款要参与统计（按负数），所以 in_expense 是 1，和「不计支出」的往来不是一回事
        v.put("in_expense", 1);
        v.put("refund_of", refundOf);
        long id = db.insert("txn", null, v);
        if (id <= 0) return 0;
        addSource(db, id, "refund", null, null, ts);
        return id;
    }

    /**
     * 给一笔退款找它的原账。**证据不足就不关联**——这是 v1.8.2 改的口径。
     *
     * <p>以前的写法是「商户对不上就取时间最近那个候选当原单」。听着聪明，实际是替用户猜：
     * 对方分三笔退同一单时，每一笔都会重新找一笔 500 的消费，很容易挂到别人的账上。
     * 账目错一次，用户要翻一个月才看得出来。所以现在只认证据：
     *
     * <ul>
     *   <li>原账金额不小于退款金额，且「已退 + 这次」没超过原账（同单多次退款不会超退）</li>
     *   <li>商户名有信息量、且两边对得上——「微信支付」这种不算证据</li>
     *   <li>时间在原账之后、180 天以内</li>
     * </ul>
     *
     * <p>找不到就返回 0，退款照记、refund_of=0，详情页写「待关联原消费」。
     * 等导入了官方账单，{@link #relinkRefunds} 会再试一次。
     */
    public long findRefundTarget(int cents, String merchant, long refundTs) {
        if (cents <= 0) return 0;
        // 商户没信息量（通知里常见「微信支付」）就不猜了，直接留待关联
        if (merchant == null || merchant.trim().isEmpty() || Import.weakMerchant(merchant.trim())) return 0;

        long floor = refundTs - 180L * 24 * 3600 * 1000;
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT _id, merchant, cents FROM txn"
                        + " WHERE kind=0 AND in_expense=1 AND cents>=? AND ts<? AND ts>=?"
                        + " ORDER BY ABS(ts-?) LIMIT 40",
                new String[]{String.valueOf(cents), String.valueOf(refundTs),
                        String.valueOf(floor), String.valueOf(refundTs)});
        try {
            while (c.moveToNext()) {
                long id = c.getLong(0);
                String m = Crypto.decrypt(c.getString(1));
                if (m == null || Import.weakMerchant(m)) continue;
                if (!Import.sameMerchant(m, merchant)) continue;
                // 同一单退了好几笔时，别让退款总额超过原账
                if (refundedOf(id) + cents > c.getLong(2)) continue;
                return id;
            }
        } finally {
            c.close();
        }
        return 0;
    }

    /**
     * 回头再认一遍「待关联」的退款。
     * 通知里的退款常常没有商户名（只有「微信支付」），刚记下来时挂不上；
     * 等用户导入账单、账上多了带商户名的消费，再试一次就可能对上了。
     * 返回这次新认出来的笔数。
     */
    public int relinkRefunds() {
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT _id, cents, merchant, ts FROM txn WHERE kind=2 AND refund_of=0", null);
        java.util.List<long[]> todo = new java.util.ArrayList<>();
        java.util.List<String> names = new java.util.ArrayList<>();
        try {
            while (c.moveToNext()) {
                todo.add(new long[]{c.getLong(0), c.getLong(1), c.getLong(3)});
                names.add(Crypto.decrypt(c.getString(2)));
            }
        } finally {
            c.close();
        }
        int fixed = 0;
        for (int i = 0; i < todo.size(); i++) {
            long[] t = todo.get(i);
            long target = findRefundTarget((int) t[1], names.get(i), t[2]);
            if (target > 0) {
                ContentValues v = new ContentValues();
                v.put("refund_of", target);
                // 分类跟着原账走，这样分类排行里能看见「吃饭」被退回去一部分
                Row orig = row(target);
                if (orig != null && orig.category != null && !orig.category.isEmpty()) {
                    v.put("category", orig.category);
                    // 这是系统照原账推的，不是用户选的，也不是账单给的——来源归回自动
                    v.put("category_src", 0);
                }
                if (getWritableDatabase().update("txn", v, "_id=?",
                        new String[]{String.valueOf(t[0])}) > 0) {
                    fixed++;
                }
            }
        }
        return fixed;
    }

    /** 还没挂上原账的退款有几笔，用来在分析页提示「有 N 笔退款待关联」 */
    public int refundPendingCount(long fromTs, long toTs) {
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM txn WHERE kind=2 AND refund_of=0 AND ts>=? AND ts<?",
                new String[]{String.valueOf(fromTs), String.valueOf(toTs)});
        int n = 0;
        try {
            if (c.moveToFirst()) n = c.getInt(0);
        } finally {
            c.close();
        }
        return n;
    }

    /** 全时段还没挂上原账的退款几笔。分析页那个入口要一直亮着，不能只按当月算 */
    public int refundPendingTotal() {
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM txn WHERE kind=2 AND refund_of=0", null);
        int n = 0;
        try {
            if (c.moveToFirst()) n = c.getInt(0);
        } finally {
            c.close();
        }
        return n;
    }

    /**
     * 还没挂上原账的退款，集中页用。按时间倒序，最近的排前面。
     * 全时段取，不按月份切——一笔没对上的退款可能拖了两个月，按月翻就找不到了。
     */
    public List<Row> pendingRefunds(int limit) {
        List<Row> out = new ArrayList<>();
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT " + COLS + " FROM txn WHERE kind=2 AND refund_of=0 ORDER BY ts DESC LIMIT ?",
                new String[]{String.valueOf(limit)});
        try {
            while (c.moveToNext()) {
                out.add(rowOf(c));
            }
        } finally {
            c.close();
        }
        return out;
    }

    /**
     * 给一笔退款列候选原账。
     *
     * <p>和 {@link #findRefundTarget} 的分工要说清楚：那边是<b>自动</b>挂，只认硬证据，
     * 商户名对不上就宁可空着；这边是把候选摆出来给<b>用户认</b>，所以不要求商户名对上，
     * 只保证三条：金额够、时间在原账之后、180 天以内。
     * 商户名对得上的排最前——那是人最好认的线索。
     *
     * <p>已经退满的消费不进候选：把它挂上去只会让两笔退款叠在同一单上。
     */
    public List<Row> refundCandidates(int refundCents, long refundTs, String merchant, int limit) {
        List<Row> out = new ArrayList<>();
        if (refundCents <= 0) return out;

        // 一次把「每笔原账已经退过多少」取出来，别在循环里一条条查
        Map<Long, Long> paired = new HashMap<>();
        Cursor p = getReadableDatabase().rawQuery(
                "SELECT refund_of, SUM(cents) FROM txn WHERE kind=2 AND refund_of>0 GROUP BY refund_of", null);
        try {
            while (p.moveToNext()) paired.put(p.getLong(0), p.getLong(1));
        } finally {
            p.close();
        }

        long floor = refundTs - 180L * 24 * 3600 * 1000;
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT " + COLS + " FROM txn"
                        + " WHERE kind=0 AND in_expense=1 AND cents>=? AND ts<? AND ts>=?"
                        + " ORDER BY ts DESC LIMIT 120",
                new String[]{String.valueOf(refundCents), String.valueOf(refundTs),
                        String.valueOf(floor)});
        try {
            while (c.moveToNext()) {
                Row r = rowOf(c);
                Long done = paired.get(r.id);
                if (done != null && r.cents - done < refundCents) continue;
                out.add(r);
            }
        } finally {
            c.close();
        }

        final String m = merchant == null ? "" : merchant.trim();
        Collections.sort(out, new Comparator<Row>() {
            @Override
            public int compare(Row a, Row b) {
                boolean sa = !m.isEmpty() && Import.sameMerchant(a.merchant, m);
                boolean sb = !m.isEmpty() && Import.sameMerchant(b.merchant, m);
                if (sa != sb) return sa ? -1 : 1;
                return Long.compare(b.ts, a.ts);
            }
        });
        return out.size() > limit ? new ArrayList<>(out.subList(0, limit)) : out;
    }

    /**
     * 手动把一笔退款挂到某笔消费上。
     *
     * <p>这是全项目唯一允许"凭人判断改账"的地方——自动挂账宁可空着都不猜，
     * 但用户自己知道退的是哪一单，他说了算。分类跟着原账走，好让分类排行里
     * 看得见「吃饭被退回去一部分」。
     */
    public boolean linkRefund(long refundId, long targetId) {
        if (refundId <= 0 || targetId <= 0 || refundId == targetId) return false;
        Row r = row(refundId);
        Row t = row(targetId);
        if (r == null || t == null) return false;
        if (r.kind != 2 || t.kind != 0 || !t.inExpense) return false;

        ContentValues v = new ContentValues();
        v.put("refund_of", targetId);
        if (t.category != null && !t.category.isEmpty()) {
            v.put("category", t.category);
            // 系统照原账推的，不是用户选的，也不是账单给的
            v.put("category_src", 0);
        }
        return getWritableDatabase().update("txn", v, "_id=?",
                new String[]{String.valueOf(refundId)}) > 0;
    }

    /** 手动补一笔。用户明确知道漏了哪一笔时的唯一出口，来源记成 manual，以后导账单也不会重复 */
    public long addManual(long ts, int cents, String merchant, String category, String note) {
        if (cents <= 0) return 0;
        String m = merchant == null ? "" : merchant.trim();
        String cat = category == null || category.isEmpty() ? Rules.classify(m, "手动") : category;
        SQLiteDatabase db = getWritableDatabase();
        ContentValues v = new ContentValues();
        v.put("ts", ts);
        v.put("cents", cents);
        v.put("channel", "手动");
        v.put("merchant", Crypto.encrypt(m));
        v.put("category", cat);
        v.put("kind", 0);
        v.put("suspect", 0);
        v.put("note", note == null || note.isEmpty() ? null : Crypto.encrypt(note));
        v.put("in_expense", 1);
        v.put("refund_of", 0);
        // 用户自己打的，最高优先级：以后账单回填不许覆盖
        v.put("merchant_src", 2);
        // 分类是用户在下拉里选的才算「他定的」，自动猜出来的仍然允许账单以后纠正
        v.put("category_src", category != null && !category.isEmpty() ? 2 : 0);
        long id = db.insert("txn", null, v);
        if (id <= 0) return 0;
        addSource(db, id, "manual", null, ts);
        // 手工补的商户名多半是准的，顺手记住它的分类，下次通知进来就能归对
        if (!m.isEmpty()) remember(m, cat);
        return id;
    }

    /** 这笔原账被退回来多少（refund_of 指向它的退款之和），详情页用来说明「其中已退 X」 */
    public long refundedOf(long txnId) {
        if (txnId <= 0) return 0;
        return scalar("SELECT SUM(cents) FROM txn WHERE kind=2 AND refund_of=" + txnId);
    }

    /** 某个订单号对应的那笔，补记一条「账单也确认过」的来源 */
    public void markSeenInBill(long txnId, String orderNo, int batchId, long seenAt) {
        addSource(getWritableDatabase(), txnId, "bill", batchId, orderNo, seenAt);
    }

    /**
     * 这笔账已经被哪些账单订单号认领过。
     *
     * <p>用来挡一种情况：同一笔通知先后被两份账单匹配上（比如用户又导了一遍上个月的），
     * 后一份账单不该拿它的商户名去改前一份已经确认过的记录。
     */
    public java.util.List<String> orderNosOf(long txnId) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (txnId <= 0) return out;
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT order_no FROM transaction_sources WHERE txn_id=? AND order_no IS NOT NULL",
                new String[]{String.valueOf(txnId)});
        try {
            while (c.moveToNext()) {
                String s = c.getString(0);
                if (s != null && !s.isEmpty()) out.add(s);
            }
        } finally {
            c.close();
        }
        return out;
    }

    /** 某笔账有几个来源，详情页用来说明「这钱是从哪知道的」 */
    public java.util.List<String> sourcesOf(long txnId) {
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT source, batch_id FROM transaction_sources WHERE txn_id=? ORDER BY _id", 
                new String[]{String.valueOf(txnId)});
        java.util.List<String> out = new java.util.ArrayList<>();
        try {
            while (c.moveToNext()) {
                String s = c.getString(0);
                if (s == null) continue;
                out.add(s);
            }
        } finally {
            c.close();
        }
        return out;
    }

    /**
     * 这个区间实际花掉多少。退款行（kind=2）按负数计入，所以是净支出。
     * 跨月退款会落到退款那个月，把那天的账拉低——这是现金流口径，不是「这笔消费最终花了多少」。
     * 要看后者，得追 refund_of 指回原账，那是详情页的事。
     */
    public long sumCents(long fromTs, long toTs) {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(
                "SELECT SUM(CASE WHEN kind=2 THEN -cents ELSE cents END) FROM txn"
                        + " WHERE in_expense=1 AND ts>=? AND ts<?",
                new String[]{String.valueOf(fromTs), String.valueOf(toTs)});
        long s = 0;
        if (c.moveToFirst() && !c.isNull(0)) s = c.getLong(0);
        c.close();
        return s;
    }

    /** 这个区间记了几笔。退款不是一笔新的消费，不计数 */
    public int countRange(long fromTs, long toTs) {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery("SELECT COUNT(*) FROM txn WHERE in_expense=1 AND kind<>2 AND ts>=? AND ts<?",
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

    private static final String COLS =
            "_id, ts, cents, channel, merchant, category, kind, suspect, note, in_expense, refund_of"
                    + ", merchant_src, category_src";

    /** 从一行 txn（列序必须和 {@link #COLS} 一致）读出 Row，商户名与备注解密 */
    private static Row rowOf(Cursor c) {
        String m = Crypto.decrypt(c.getString(4));
        return new Row(c.getLong(0), c.getLong(1), c.getInt(2), c.getString(3),
                m == null ? "已加密" : m, c.getString(5), c.getInt(6), c.getInt(7) == 1,
                Crypto.decrypt(c.getString(8)), c.getInt(9) == 1, c.getLong(10),
                c.getInt(11), c.getInt(12));
    }

    public Cursor recent(int limit) {
        SQLiteDatabase db = getReadableDatabase();
        return db.rawQuery(
                "SELECT " + COLS + " FROM txn ORDER BY ts DESC LIMIT ?",
                new String[]{String.valueOf(limit)});
    }

    /** 某个月份区间的明细，左闭右开 */
    public Cursor recentInRange(long fromTs, long toTs, int limit) {
        SQLiteDatabase db = getReadableDatabase();
        return db.rawQuery(
                "SELECT " + COLS + " FROM txn WHERE ts>=? AND ts<? ORDER BY ts DESC LIMIT ?",
                new String[]{String.valueOf(fromTs), String.valueOf(toTs), String.valueOf(limit)});
    }

    /**
     * 搜索。
     *
     * <p>商户名和备注在库里是密文，SQL 的 LIKE 用不上，关键词只能先拉进内存再逐个解密比对。
     * 其余条件（时间、金额、分类、是否待关联退款）全部交给 SQL，能少拉一条是一条。
     * 账目在几千笔量级，这个折中是划算的；真到十万笔再考虑建一张搜索用的派生表。
     *
     * @param fromTs      起点（含），0 表示不限
     * @param toTs        终点（不含），0 或 Long.MAX_VALUE 表示不限
     * @param minCents    金额下限（含），负数表示不限
     * @param maxCents    金额上限（含），负数表示不限
     * @param category    分类，null 或空表示不限
     * @param keyword     关键词，匹配商户名或备注，null 或空表示不限
     * @param pendingOnly 只看待关联原单的退款
     */
    public List<Row> search(long fromTs, long toTs, long minCents, long maxCents,
                            String category, String keyword, boolean pendingOnly, int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + COLS + " FROM txn WHERE 1=1");
        List<String> args = new ArrayList<>();
        if (fromTs > 0) {
            sql.append(" AND ts>=?");
            args.add(String.valueOf(fromTs));
        }
        if (toTs > 0 && toTs != Long.MAX_VALUE) {
            sql.append(" AND ts<?");
            args.add(String.valueOf(toTs));
        }
        if (minCents >= 0) {
            sql.append(" AND cents>=?");
            args.add(String.valueOf(minCents));
        }
        if (maxCents >= 0) {
            sql.append(" AND cents<=?");
            args.add(String.valueOf(maxCents));
        }
        if (category != null && !category.isEmpty()) {
            sql.append(" AND category=?");
            args.add(category);
        }
        if (pendingOnly) {
            // 退款行里 refund_of=0 的就是还没对上原单的那些
            sql.append(" AND kind=2 AND refund_of=0");
        }
        sql.append(" ORDER BY ts DESC LIMIT ?");
        args.add(String.valueOf(limit));

        String kw = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        List<Row> out = new ArrayList<>();
        Cursor c = getReadableDatabase().rawQuery(sql.toString(), args.toArray(new String[0]));
        try {
            while (c.moveToNext()) {
                String m = Crypto.decrypt(c.getString(4));
                String n = Crypto.decrypt(c.getString(8));
                String merchant = m == null ? "已加密" : m;
                if (!kw.isEmpty()) {
                    String hay = (merchant + "\u0001" + (n == null ? "" : n)).toLowerCase(Locale.ROOT);
                    if (!hay.contains(kw)) continue;
                }
                out.add(new Row(c.getLong(0), c.getLong(1), c.getInt(2), c.getString(3), merchant,
                        c.getString(5), c.getInt(6), c.getInt(7) == 1, n,
                        c.getInt(9) == 1, c.getLong(10), c.getInt(11), c.getInt(12)));
            }
        } finally {
            c.close();
        }
        return out;
    }

    /** 一笔的完整内容，商户与备注已解密 */
    public static final class Row {
        public final long id;
        public final long ts;
        public final int cents;
        public final String channel;
        public final String merchant;
        public final String category;
        public final int kind;
        public final boolean suspect;
        public final String note;
        public final boolean inExpense;
        /** 退款行指向的原账 id，0 表示没找到原单 */
        public final long refundOf;
        /** 商户名从哪来：0 自动解析、1 账单回填、2 用户手改 */
        public final int merchantSrc;
        /** 分类从哪来：0 自动解析、1 账单回填、2 用户手改。和商户名互不牵连 */
        public final int categorySrc;

        Row(long id, long ts, int cents, String channel, String merchant, String category,
            int kind, boolean suspect, String note, boolean inExpense, long refundOf,
            int merchantSrc, int categorySrc) {
            this.id = id;
            this.ts = ts;
            this.cents = cents;
            this.channel = channel;
            this.merchant = merchant;
            this.category = category;
            this.kind = kind;
            this.suspect = suspect;
            this.note = note;
            this.inExpense = inExpense;
            this.refundOf = refundOf;
            this.merchantSrc = merchantSrc;
            this.categorySrc = categorySrc;
        }

        /** 这个名字可不可信：用户打的、账单给的都是可信的，通知里猜出来的不算 */
        public boolean merchantTrusted() {
            return merchantSrc == 1 || merchantSrc == 2;
        }

        /** 这个分类可不可信，规则同上 */
        public boolean categoryTrusted() {
            return categorySrc == 1 || categorySrc == 2;
        }
    }

    /** 按 id 取一笔，取不到返回 null */
    public Row row(long id) {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery("SELECT " + COLS + " FROM txn WHERE _id=?",
                new String[]{String.valueOf(id)});
        Row r = null;
        try {
            if (c.moveToNext()) {
                String m = Crypto.decrypt(c.getString(4));
                String n = Crypto.decrypt(c.getString(8));
                r = new Row(c.getLong(0), c.getLong(1), c.getInt(2), c.getString(3),
                        m == null ? "已加密" : m, c.getString(5), c.getInt(6),
                        c.getInt(7) == 1, n, c.getInt(9) == 1, c.getLong(10), c.getInt(11), c.getInt(12));
            }
        } finally {
            c.close();
        }
        return r;
    }

    /**
     * 按月聚合每天花了多少，下标 0 是 1 号。
     * 只算计入支出的，转账还款不掺进来。
     */
    public long[] dailyTotals(long fromTs, long toTs, int days) {
        long[] out = new long[Math.max(days, 1)];
        SQLiteDatabase db = getReadableDatabase();
        Calendar cal = Calendar.getInstance();
        Cursor c = db.rawQuery(
                "SELECT ts, cents, kind FROM txn WHERE in_expense=1 AND ts>=? AND ts<?",
                new String[]{String.valueOf(fromTs), String.valueOf(toTs)});
        try {
            while (c.moveToNext()) {
                cal.setTimeInMillis(c.getLong(0));
                int d = cal.get(Calendar.DAY_OF_MONTH) - 1;
                // 退款在它发生的那天扣减，柱子可能是负的（当天只退款没消费）
                long v = c.getInt(2) == 2 ? -c.getInt(1) : c.getInt(1);
                if (d >= 0 && d < out.length) out[d] += v;
            }
        } finally {
            c.close();
        }
        return out;
    }

    /** 自检日志的一条：抓到了什么、成没成 */
    public static final class Probe {
        public final long ts;
        public final String channel;
        public final int cents;
        public final String merchant;
        public final String category;
        public final boolean ok;
        public final String reason;
        public final String raw;

        Probe(long ts, String channel, int cents, String merchant, String category, boolean ok, String reason, String raw) {
            this.ts = ts;
            this.channel = channel;
            this.cents = cents;
            this.merchant = merchant;
            this.category = category;
            this.ok = ok;
            this.reason = reason;
            this.raw = raw;
        }
    }

    public void logProbe(long ts, String channel, int cents, String merchant, String category, boolean ok, String reason, String raw) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues v = new ContentValues();
        v.put("ts", ts);
        v.put("channel", channel);
        v.put("cents", cents);
        v.put("merchant", Crypto.encrypt(merchant));
        v.put("category", category);
        v.put("ok", ok ? 1 : 0);
        v.put("reason", reason);
        String brief = raw == null ? "" : raw.replace('\n', ' ').trim();
        if (brief.length() > 60) brief = brief.substring(0, 60);
        // 默认不落原文：只有用户自己打开「保存通知原文」才写，其余时候只留判定要素
        boolean keepRaw = false;
        try {
            keepRaw = appCtx.getSharedPreferences("app", Context.MODE_PRIVATE)
                    .getBoolean("probe_raw", false);
        } catch (Throwable ignored) {
        }
        v.put("raw", Crypto.encrypt(keepRaw ? brief : ""));
        db.insert("probe", null, v);
        // 只留最近若干条，别让日志无上限地长
        db.execSQL("DELETE FROM probe WHERE _id NOT IN (SELECT _id FROM probe ORDER BY _id DESC LIMIT " + PROBE_KEEP + ")");
    }

    public List<Probe> recentProbes(int limit) {
        List<Probe> out = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(
                "SELECT ts, channel, cents, merchant, category, ok, reason, raw FROM probe ORDER BY _id DESC LIMIT ?",
                new String[]{String.valueOf(limit)});
        try {
            while (c.moveToNext()) {
                String m = Crypto.decrypt(c.getString(3));
                String raw = Crypto.decrypt(c.getString(7));
                out.add(new Probe(c.getLong(0), c.getString(1), c.getInt(2),
                        m == null ? "" : m, c.getString(4), c.getInt(5) == 1, c.getString(6),
                        raw == null ? "" : raw));
            }
        } finally {
            c.close();
        }
        return out;
    }

    /** 最近一次成功记账的时间，没有则 0 */
    public long lastCapturedTs() {
        return scalar("SELECT MAX(ts) FROM probe WHERE ok=1");
    }

    /** 最近一次收到目标 App 通知的时间 */
    public long lastNotificationTs() {
        return scalar("SELECT MAX(ts) FROM probe");
    }

    /** 最近一次解析失败的时间。0 表示从来没失败过（或还没收到过通知） */
    public long lastFailTs() {
        return scalar("SELECT MAX(ts) FROM probe WHERE ok=0");
    }

    /** 最近一次失败的原因，没失败过返回空串。自检页用来指着说「就这一条读不出来」 */
    public String lastFailReason() {
        String s = "";
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT reason FROM probe WHERE ok=0 ORDER BY _id DESC LIMIT 1", null);
        try {
            if (c.moveToFirst()) s = c.getString(0);
        } finally {
            c.close();
        }
        return s == null ? "" : s;
    }

    /** 今天收到几条通知、其中记成几笔 */
    public int[] todayCounts(long todayStart) {
        SQLiteDatabase db = getReadableDatabase();
        int[] r = new int[]{0, 0};
        Cursor c = db.rawQuery(
                "SELECT COUNT(*), SUM(ok) FROM probe WHERE ts>=?",
                new String[]{String.valueOf(todayStart)});
        try {
            if (c.moveToFirst()) {
                r[0] = c.getInt(0);
                r[1] = c.isNull(1) ? 0 : c.getInt(1);
            }
        } finally {
            c.close();
        }
        return r;
    }

    private long scalar(String sql) {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(sql, null);
        long v = 0;
        try {
            if (c.moveToFirst() && !c.isNull(0)) v = c.getLong(0);
        } finally {
            c.close();
        }
        return v;
    }

    /** 按分类汇总，金额从大到小 */
    public List<Stat> stats(long fromTs, long toTs) {
        List<Stat> out = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(
                "SELECT category, SUM(CASE WHEN kind=2 THEN -cents ELSE cents END),"
                        + " COUNT(CASE WHEN kind=2 THEN NULL ELSE 1 END)"
                        + " FROM txn WHERE in_expense=1 AND ts>=? AND ts<? GROUP BY category",
                new String[]{String.valueOf(fromTs), String.valueOf(toTs)});
        try {
            while (c.moveToNext()) {
                String cat = c.getString(0);
                if (cat == null || cat.isEmpty()) cat = Rules.OTHER;
                // 退款可能把某个分类冲成负数，也可能是 0（全额退完），都留着——用户要看见它归零了
                if (c.getLong(1) == 0 && c.getInt(2) == 0) continue;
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

    /** 某个分类下花钱最多的几个商户（商户名是加密存的，所以取出来在内存里合并）；category 传 null 表示不限分类 */
    public List<MerchantStat> merchantsOf(String category, long fromTs, long toTs, int limit) {
        Map<String, long[]> map = new HashMap<>();
        Map<String, Integer> counts = new HashMap<>();
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = category == null
                ? db.rawQuery("SELECT merchant, cents FROM txn WHERE in_expense=1 AND kind<>2 AND ts>=? AND ts<? ORDER BY cents DESC",
                        new String[]{String.valueOf(fromTs), String.valueOf(toTs)})
                : db.rawQuery("SELECT merchant, cents FROM txn WHERE in_expense=1 AND kind<>2 AND category=? AND ts>=? AND ts<?",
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

    // ────────── 分析：从「记了多少」转向「花成什么样」 ──────────
    // 下面这些都只在内存里算。商户名是加密存的，SQL 没法 GROUP BY，只能取出来在 Java 里合并。
    // 一个月几百条，内存算得过来，也就不必为此改动表结构。

    /** 小额高频里的一个商户 */
    public static final class FreqStat {
        public final String name;
        public final long cents;
        public final int count;

        FreqStat(String name, long cents, int count) {
            this.name = name;
            this.cents = cents;
            this.count = count;
        }

        /** 单笔均价，用来判断「一笔没多少钱」 */
        public long avg() {
            return count > 0 ? cents / count : 0;
        }
    }

    /** 一个分类这个月和上月的差 */
    public static final class Delta {
        public final String category;
        public final long cur;
        public final long prev;

        Delta(String category, long cur, long prev) {
            this.category = category;
            this.cur = cur;
            this.prev = prev;
        }

        public long diff() {
            return cur - prev;
        }
    }

    /**
     * 工作日和周末各花了多少：{工作日金额, 周末金额, 工作日笔数, 周末笔数}。
     * 周末按周六周日算，没有调休概念——调休那几天会把结论带偏一点，认了。
     */
    public long[] weekdaySplit(long fromTs, long toTs) {
        long[] out = new long[4];
        Calendar cal = Calendar.getInstance();
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(
                "SELECT ts, cents, kind FROM txn WHERE in_expense=1 AND ts>=? AND ts<?",
                new String[]{String.valueOf(fromTs), String.valueOf(toTs)});
        try {
            while (c.moveToNext()) {
                cal.setTimeInMillis(c.getLong(0));
                int dow = cal.get(Calendar.DAY_OF_WEEK);
                boolean weekend = dow == Calendar.SATURDAY || dow == Calendar.SUNDAY;
                int k = weekend ? 1 : 0;
                // 退款是钱回来，把这个时段的支出往下压
                out[k] += c.getInt(2) == 2 ? -c.getLong(1) : c.getLong(1);
                if (c.getInt(2) != 2) out[k + 2]++;
            }
        } finally {
            c.close();
        }
        return out;
    }

    /** 一天切成四段：凌晨 0–6 / 上午 6–11 / 下午 11–17 / 晚上 17–24。返回各段金额 */
    public long[] periodSplit(long fromTs, long toTs) {
        long[] out = new long[4];
        Calendar cal = Calendar.getInstance();
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(
                "SELECT ts, cents, kind FROM txn WHERE in_expense=1 AND ts>=? AND ts<?",
                new String[]{String.valueOf(fromTs), String.valueOf(toTs)});
        try {
            while (c.moveToNext()) {
                cal.setTimeInMillis(c.getLong(0));
                int h = cal.get(Calendar.HOUR_OF_DAY);
                int idx = h < 6 ? 0 : h < 11 ? 1 : h < 17 ? 2 : 3;
                out[idx] += c.getInt(2) == 2 ? -c.getLong(1) : c.getLong(1);
            }
        } finally {
            c.close();
        }
        return out;
    }

    /**
     * 高频小额：同一个月里去了很多次、但每笔都不大的商户。
     * 「小额」按均价判断而不是每笔，因为同一家店有时会连着刷两笔，卡死单笔会把它们全筛掉。
     */
    public List<FreqStat> frequentSmall(long fromTs, long toTs, int maxAvgCents, int minCount, int limit) {
        Map<String, long[]> sum = new HashMap<>();
        Map<String, Integer> cnt = new HashMap<>();
        Map<String, String> disp = new HashMap<>();
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(
                "SELECT merchant, cents FROM txn WHERE in_expense=1 AND kind<>2 AND ts>=? AND ts<?",
                new String[]{String.valueOf(fromTs), String.valueOf(toTs)});
        try {
            while (c.moveToNext()) {
                String raw = Crypto.decrypt(c.getString(0));
                if (raw == null || raw.isEmpty()) continue;
                // 同一家店的不同门店合并着算，否则「美团外卖-肯德基」一个月刷二十次也凑不出一行
                String key = Rules.brandOf(raw);
                String old = disp.get(key);
                if (old == null || raw.length() < old.length()) disp.put(key, raw);
                long[] v = sum.get(key);
                if (v == null) {
                    sum.put(key, new long[]{c.getLong(1)});
                    cnt.put(key, 1);
                } else {
                    v[0] += c.getLong(1);
                    cnt.put(key, cnt.get(key) + 1);
                }
            }
        } finally {
            c.close();
        }
        List<FreqStat> out = new ArrayList<>();
        for (Map.Entry<String, long[]> e : sum.entrySet()) {
            int n = cnt.get(e.getKey());
            long total = e.getValue()[0];
            if (n < minCount) continue;
            if (total / n > maxAvgCents) continue;
            String name = disp.get(e.getKey());
            out.add(new FreqStat(name == null ? e.getKey() : name, total, n));
        }
        Collections.sort(out, new Comparator<FreqStat>() {
            @Override
            public int compare(FreqStat a, FreqStat b) {
                if (b.cents != a.cents) return Long.compare(b.cents, a.cents);
                return Integer.compare(b.count, a.count);
            }
        });
        if (out.size() > limit) out = new ArrayList<>(out.subList(0, limit));
        return out;
    }

    /**
     * 分类环比：这个区间和上一个区间比，哪些分类变了、变了多少。
     * 只返回有变化的，按变化幅度从大到小——用来回答「这个月为什么多花了」。
     */
    public List<Delta> categoryDelta(long curFrom, long curTo, long prevFrom, long prevTo) {
        Map<String, long[]> cur = new HashMap<>();
        Map<String, long[]> prev = new HashMap<>();
        collectByCategory(cur, curFrom, curTo);
        collectByCategory(prev, prevFrom, prevTo);

        Set<String> keys = new LinkedHashSet<>(cur.keySet());
        keys.addAll(prev.keySet());

        List<Delta> out = new ArrayList<>();
        for (String k : keys) {
            long a = cur.containsKey(k) ? cur.get(k)[0] : 0;
            long b = prev.containsKey(k) ? prev.get(k)[0] : 0;
            if (a == b) continue;
            out.add(new Delta(k, a, b));
        }
        Collections.sort(out, new Comparator<Delta>() {
            @Override
            public int compare(Delta x, Delta y) {
                return Long.compare(Math.abs(y.diff()), Math.abs(x.diff()));
            }
        });
        return out;
    }

    private void collectByCategory(Map<String, long[]> into, long fromTs, long toTs) {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(
                "SELECT category, SUM(CASE WHEN kind=2 THEN -cents ELSE cents END) FROM txn"
                        + " WHERE in_expense=1 AND ts>=? AND ts<? GROUP BY category",
                new String[]{String.valueOf(fromTs), String.valueOf(toTs)});
        try {
            while (c.moveToNext()) {
                String cat = c.getString(0);
                if (cat == null || cat.isEmpty()) cat = Rules.OTHER;
                into.put(cat, new long[]{c.getLong(1)});
            }
        } finally {
            c.close();
        }
    }

    /**
     * 这个月的数据靠谱到什么程度。不编百分比——我们并不知道用户实际花了几笔，
     * 任何「覆盖率 87%」都是凭空造出来的数字。
     * 0 = 没记录，1 = 只有通知，2 = 已被官方账单校准过。账单是平台自己的流水，比通知可信。
     */
    public int coverage(long fromTs, long toTs) {
        SQLiteDatabase db = getReadableDatabase();
        // 手记（manual）和恢复（restored）也算有账。只认通知的话，一个全是手记的月份
        // 会被说成「还没有可统计的记录」——账就在眼前，那句话是错的
        Cursor c = db.rawQuery(
                "SELECT SUM(CASE WHEN s.source='bill' THEN 1 ELSE 0 END),"
                        + " SUM(CASE WHEN s.source<>'bill' THEN 1 ELSE 0 END)"
                        + " FROM transaction_sources s JOIN txn t ON t._id=s.txn_id"
                        + " WHERE t.ts>=? AND t.ts<?",
                new String[]{String.valueOf(fromTs), String.valueOf(toTs)});
        int bill = 0, noti = 0;
        try {
            if (c.moveToFirst()) {
                if (!c.isNull(0)) bill = c.getInt(0);
                if (!c.isNull(1)) noti = c.getInt(1);
            }
        } finally {
            c.close();
        }
        if (bill > 0) return 2;
        if (noti > 0) return 1;
        return 0;
    }

    /** 这个月有几笔是靠账单补上来的，写进说明里。同一笔账可能被同一份账单对上两次，所以要 DISTINCT */
    public int billBackedCount(long fromTs, long toTs) {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(
                "SELECT COUNT(DISTINCT s.txn_id) FROM transaction_sources s JOIN txn t ON t._id=s.txn_id"
                        + " WHERE s.source='bill' AND t.ts>=? AND t.ts<?",
                new String[]{String.valueOf(fromTs), String.valueOf(toTs)});
        int n = 0;
        try {
            if (c.moveToFirst()) n = c.getInt(0);
        } finally {
            c.close();
        }
        return n;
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
        // 这是用户自己选的：打上 src=2，以后导入账单不许再改它
        v.put("category_src", 2);
        getWritableDatabase().update("txn", v, "_id=?", new String[]{String.valueOf(id)});
    }

    /** 备注跟商户名一样加密，库里不留明文 */
    public void setNote(long id, String note) {
        String s = note == null ? "" : note.trim();
        ContentValues v = new ContentValues();
        if (s.isEmpty()) {
            v.putNull("note");
        } else {
            if (s.length() > 60) s = s.substring(0, 60);
            v.put("note", Crypto.encrypt(s));
        }
        getWritableDatabase().update("txn", v, "_id=?", new String[]{String.valueOf(id)});
    }

    public void setInExpense(long id, boolean in) {
        ContentValues v = new ContentValues();
        v.put("in_expense", in ? 1 : 0);
        getWritableDatabase().update("txn", v, "_id=?", new String[]{String.valueOf(id)});
    }

    /**
     * 删掉单独一笔。没有回收站，删了就是删了，所以调用方必须先确认。
     *
     * <p>以前只有「清空全部」这一条路：示例数据里混了一条真账，想删那条就只能连真账一起清掉。
     * 指纹不单独存表，删了这笔等于把指纹也放开了——同一条通知再被投递一次会重新记上，
     * 这个行为是对的，那本来就是一笔真实的账。
     */
    public void remove(long id) {
        getWritableDatabase().delete("txn", "_id=?", new String[]{String.valueOf(id)});
    }

    /** 只清诊断日志，不动任何一笔账 */
    public void clearProbe() {
        getWritableDatabase().delete("probe", null, null);
    }

    /** 只清已保存的通知原文，判定记录（渠道、结果、原因）全部保留 */
    public void clearProbeRaw() {
        getWritableDatabase().execSQL("UPDATE probe SET raw = ''");
    }

    public void clearAll() {
        SQLiteDatabase db = getWritableDatabase();
        db.delete("txn", null, null);
        db.delete("learn", null, null);
        db.delete("probe", null, null);
        // 账都清空了，识别结果必须跟着清。留着会让分析页挂一张「还没账就先说有固定支出」的卡
        db.delete("fixed", null, null);
    }

    /** 示例记录的指纹前缀。只认这个前缀，碰不到任何真实账 */
    public static final String DEMO_SIG = "demo-";

    /**
     * 旧版示例留下的商户名清单。那时候插入还不带标记，只能靠特征认。
     * 只列商户名不列金额：旧版 seed 改过几次（中国移动一度是 50.00，后来是 58.00），
     * 拿金额当条件必然漏。
     */
    private static final String[] LEGACY_DEMO_NAMES = {
            "瑞幸咖啡", "美团外卖", "蜜雪冰城", "郑州地铁", "滴滴出行", "校园超市",
            "淘宝", "京东", "奥斯卡影城", "张仲景大药房", "当当图书", "海底捞",
            "房租", "中国移动", "爱奇艺会员",
    };

    /** 一条待删的示例 */
    public static final class DemoHit {
        public final long id;
        public final String merchant;
        public final long cents;
        public final long ts;

        DemoHit(long id, String merchant, long cents, long ts) {
            this.id = id;
            this.merchant = merchant;
            this.cents = cents;
            this.ts = ts;
        }
    }

    /**
     * 找出现在算示例的记录：新版带 demo- 前缀，旧版靠「没有内容指纹 + 只被通知见过」认。
     *
     * <p>这个判据是有原因的。真实通知入库时一定带内容指纹（sig），恢复备份的账来源是
     * restored、手记是 manual、账单是 bill——三者都不满足「sig 为空且只有 notification
     * 一条来源」。旧版示例正是走 add() 插进去的，所以刚好落在这个缝里。
     *
     * <p>列表里最早用的是「sig 为空 + 商户金额命中清单」，那是错的：恢复备份不恢复 sig，
     * 用户从旧手机带过来的真实账全是空 sig，一旦商户金额撞上清单就会被当成示例删掉。
     * 换成来源判据之后，再叠一层商户名清单兜底，防极早期版本没有指纹的真实通知被误认。
     */
    public List<DemoHit> findDemo() {
        List<DemoHit> out = new ArrayList<>();
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT t._id, t.merchant, t.cents, t.ts, t.sig FROM txn t "
                        + "WHERE t.sig LIKE ? "
                        + "   OR (t.sig IS NULL "
                        + "       AND EXISTS (SELECT 1 FROM transaction_sources s "
                        + "                   WHERE s.txn_id=t._id AND s.source='notification') "
                        + "       AND NOT EXISTS (SELECT 1 FROM transaction_sources s "
                        + "                       WHERE s.txn_id=t._id AND s.source<>'notification'))",
                new String[]{DEMO_SIG + "%"});
        try {
            while (c.moveToNext()) {
                long id = c.getLong(0);
                long cents = c.getLong(2);
                // sig 有值就说明是带前缀的那批（查询已经把范围限住了）
                boolean hit = c.getString(4) != null;
                String m = Crypto.decrypt(c.getString(1));
                if (!hit && m != null) {
                    // 来源已经限死在「只有通知见过」，这里再用商户名兜一层，
                    // 防止极早期版本签名机制还没上线时的真实通知被误认
                    for (String p : LEGACY_DEMO_NAMES) {
                        if (p.equals(m)) {
                            hit = true;
                            break;
                        }
                    }
                }
                if (hit) out.add(new DemoHit(id, m == null ? "" : m, cents, c.getLong(3)));
            }
        } finally {
            c.close();
        }
        return out;
    }

    /**
     * 只删掉示例记录，真实的账一笔不动。
     *
     * <p>示例是用来试功能的，用户试完就该能把它们扫干净。以前只能整库清空，
     * 等于「想扔掉一张草稿纸得把整本书烧了」。
     *
     * <p>删完重扫一次固定支出：示例里那几笔房租话费本来会被认成候选，
     * 账删了候选还挂着就成了幽灵（卡上写着「每月 ¥1,200」，账里根本没这笔）。
     */
    public int purgeDemo() {
        List<DemoHit> hits = findDemo();
        if (hits.isEmpty()) return 0;

        StringBuilder in = new StringBuilder();
        for (int i = 0; i < hits.size(); i++) {
            if (i > 0) in.append(',');
            in.append(hits.get(i).id);
        }
        String ids = in.toString();

        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            // 来源记录跟着删，否则表里留一堆指向空账的孤儿行
            db.execSQL("DELETE FROM transaction_sources WHERE txn_id IN (" + ids + ")");
            db.execSQL("DELETE FROM txn WHERE _id IN (" + ids + ")");
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        scanFixed();
        return hits.size();
    }

    // ---- 备份与恢复用 ----

    /** 全量导出，商户与备注已解密成明文，交给 Backup 重新加密 */
    public java.util.List<Row> allRows() {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery("SELECT " + COLS + " FROM txn ORDER BY ts ASC", null);
        java.util.List<Row> out = new java.util.ArrayList<>();
        try {
            while (c.moveToNext()) {
                String m = Crypto.decrypt(c.getString(4));
                String nt = Crypto.decrypt(c.getString(8));
                out.add(new Row(c.getLong(0), c.getLong(1), c.getInt(2), c.getString(3),
                        m == null ? "" : m, c.getString(5), c.getInt(6),
                        c.getInt(7) == 1, nt == null ? "" : nt, c.getInt(9) == 1,
                        c.getLong(10), c.getInt(11), c.getInt(12)));
            }
        } finally {
            c.close();
        }
        return out;
    }

    /** 学到的分类，merchant 本来就是明文小写，直接搬 */
    public java.util.List<String[]> allLearned() {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery("SELECT merchant, category FROM learn", null);
        java.util.List<String[]> out = new java.util.ArrayList<>();
        try {
            while (c.moveToNext()) out.add(new String[]{c.getString(0), c.getString(1)});
        } finally {
            c.close();
        }
        return out;
    }

    /**
     * 恢复：整库替换。走一个事务，中途出错就全部回滚，不会留下半套账。
     * 商户名和备注在这里重新用本机的 Keystore 密钥加密——备份文件里是明文（整体加密过），
     * 换到新手机上也能被新手机的密钥重新封上。
     */
    /** 恢复备份时插一行。kind=2 的退款传 refundOf（已翻译成新 id），其余传 0 */
    private long insertRestored(SQLiteDatabase db, Row r, long refundOf) {
        ContentValues v = new ContentValues();
        v.put("ts", r.ts);
        v.put("cents", r.cents);
        v.put("channel", r.channel);
        v.put("merchant", Crypto.encrypt(r.merchant == null ? "" : r.merchant));
        v.put("category", r.category);
        v.put("kind", r.kind);
        v.put("suspect", r.suspect ? 1 : 0);
        v.put("note", r.note == null || r.note.isEmpty() ? null : Crypto.encrypt(r.note));
        v.put("in_expense", r.inExpense ? 1 : 0);
        v.put("refund_of", refundOf);
        // 商户名的来历要跟着恢复：不恢复的话，用户手改过的名字会退回成「自动解析」，
        // 下次导入账单就被机器盖掉了
        v.put("merchant_src", r.merchantSrc);
        // 分类的来源同样要恢复，理由一样
        v.put("category_src", r.categorySrc);
        // sig 不恢复：它指向的是「某条通知」，换了设备那条通知的上下文已经不存在了，
        // 恢复过来的记录不该再挡住以后真的新通知
        long id = db.insert("txn", null, v);
        if (id > 0) addSource(db, id, "restored", null, r.ts);
        return id;
    }

    public void replaceAll(java.util.List<Row> rows, java.util.List<String[]> learned) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("txn", null, null);
            db.delete("learn", null, null);
            db.delete("transaction_sources", null, null);
            // 恢复的是一整套新账，旧的识别结果对不上新账，一并清掉，进分析页会重扫
            db.delete("fixed", null, null);
            // 退款行记着它退的是哪一笔，而恢复出来的 _id 会重排。所以分两遍：
            // 先把消费/往来插进去并记下「旧 id → 新 id」，再把退款插进去时把 refund_of 翻译过去。
            // 不这么做的话，退款会挂到一条根本不存在的账上（或者更糟，挂到别人账上）。
            Map<Long, Long> idMap = new HashMap<>();
            for (Row r : rows) {
                if (r.kind == 2) continue;
                long id = insertRestored(db, r, 0);
                if (id > 0 && r.id > 0) idMap.put(r.id, id);
            }
            for (Row r : rows) {
                if (r.kind != 2) continue;
                Long mapped = r.refundOf > 0 ? idMap.get(r.refundOf) : null;
                insertRestored(db, r, mapped == null ? 0 : mapped);
            }
            for (String[] p : learned) {
                ContentValues v = new ContentValues();
                v.put("merchant", p[0]);
                v.put("category", p[1]);
                db.insertWithOnConflict("learn", null, v, SQLiteDatabase.CONFLICT_REPLACE);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }
}