package com.zoryo.quietledger;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 加密备份：把库解成明文，再用用户口令重新加密。
 *
 * 为什么不能直接拷数据库：商户名是 Android Keystore 里的密钥加密的，钥匙跟着设备走，
 * 拷到新手机也解不开。所以备份时先在本机解密成明文，再用「口令派生的密钥」加密——
 * 口令在用户脑子里，不绑任何设备。
 *
 * 文件布局（大端）：
 *   "QLBK1\0"   6 字节  魔数 + 格式版本
 *   salt       16 字节  PBKDF2 盐，每次备份都是新的
 *   iter        4 字节  迭代次数
 *   iv         12 字节  GCM 随机 IV，每次备份都是新的
 *   密文        剩余      AES-256-GCM，tag 在末尾
 *
 * 全程只用框架自带的 javax.crypto 和 org.json，不引任何库。
 */
public final class Backup {

    private static final byte[] MAGIC = {'Q', 'L', 'B', 'K', '2', 0};
    /** 1.6.3 产的文件没有 AAD，留着能读，别让已经导出的备份作废 */
    private static final byte[] MAGIC_V1 = {'Q', 'L', 'B', 'K', '1', 0};
    private static final int SALT_LEN = 16;
    private static final int IV_LEN = 12;
    private static final int TAG_BITS = 128;
    /** 20 万次。6 万是十年前的默认值，对离线爆破太便宜；再高就会让老机器解锁明显变慢 */
    private static final int ITER = 200000;
    private static final int ITER_MIN = 10000;
    /** 上限必须有：恶意文件可以把迭代次数写成十亿，让手机卡死在这儿 */
    private static final int ITER_MAX = 500000;

    private Backup() {
    }

    public static void export(Context ctx, OutputStream out, String password) throws Exception {
        Ledger db = Ledger.get(ctx);
        List<Ledger.Row> rows = db.allRows();
        List<String[]> learned = db.allLearned();

        JSONArray ra = new JSONArray();
        for (Ledger.Row r : rows) {
            JSONObject o = new JSONObject();
            o.put("t", r.ts);
            o.put("c", r.cents);
            o.put("ch", r.channel == null ? "" : r.channel);
            o.put("m", r.merchant == null ? "" : r.merchant);
            o.put("g", r.category == null ? "" : r.category);
            o.put("k", r.kind);
            o.put("s", r.suspect ? 1 : 0);
            o.put("n", r.note == null ? "" : r.note);
            o.put("e", r.inExpense ? 1 : 0);
            // i 是原库里的 id，r 是退款指向的原账 id。恢复时 id 会重排，靠这两个字段把关联接回去
            o.put("i", r.id);
            o.put("r", r.refundOf);
            // 商户名的来历：0 自动解析、1 账单回填、2 用户手改。不带上它，
            // 恢复后账单回填会把用户自己写的名字盖掉
            o.put("ms", r.merchantSrc);
            o.put("cs", r.categorySrc);
            ra.put(o);
        }
        JSONArray la = new JSONArray();
        for (String[] p : learned) {
            JSONObject o = new JSONObject();
            o.put("m", p[0]);
            o.put("g", p[1]);
            la.put(o);
        }
        JSONObject root = new JSONObject();
        root.put("format", 1);
        root.put("at", System.currentTimeMillis());
        root.put("rows", ra);
        root.put("learn", la);

        byte[] plain = root.toString().getBytes(StandardCharsets.UTF_8);

        byte[] salt = new byte[SALT_LEN];
        new SecureRandom().nextBytes(salt);
        SecretKeySpec key = derive(password, salt, ITER);

        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key);
        byte[] iv = c.getIV();

        // 文件头整段作为 AAD 参与认证：盐、迭代次数、IV 但凡被改一个字节，解密就失败。
        // 否则攻击者可以把迭代次数改小来降低爆破成本，还不用付代价。
        byte[] header = new byte[MAGIC.length + SALT_LEN + 4 + IV_LEN];
        int p = 0;
        System.arraycopy(MAGIC, 0, header, p, MAGIC.length);
        p += MAGIC.length;
        System.arraycopy(salt, 0, header, p, SALT_LEN);
        p += SALT_LEN;
        System.arraycopy(int2bytes(ITER), 0, header, p, 4);
        p += 4;
        System.arraycopy(iv, 0, header, p, IV_LEN);

        c.updateAAD(header);
        byte[] ct = c.doFinal(plain);

        out.write(header);
        out.write(ct);
        out.flush();
    }

    /** @return 恢复的记录条数；口令错或文件坏会抛异常，调用方据此提示 */
    public static int restore(Context ctx, InputStream in, String password) throws Exception {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] tmp = new byte[8192];
        int n;
        while ((n = in.read(tmp)) > 0) buf.write(tmp, 0, n);
        byte[] all = buf.toByteArray();

        int head = MAGIC.length + SALT_LEN + 4 + IV_LEN;
        if (all.length <= head + TAG_BITS / 8) throw new IllegalArgumentException("文件太短，不是备份文件");

        boolean withAad;
        if (startsWith(all, MAGIC)) {
            withAad = true;
        } else if (startsWith(all, MAGIC_V1)) {
            withAad = false;
        } else {
            throw new IllegalArgumentException("这不是无感记账的备份文件");
        }

        int p = MAGIC.length;
        byte[] salt = Arrays.copyOfRange(all, p, p + SALT_LEN);
        p += SALT_LEN;
        int iter = bytes2int(all, p);
        p += 4;
        byte[] iv = Arrays.copyOfRange(all, p, p + IV_LEN);
        p += IV_LEN;
        byte[] ct = Arrays.copyOfRange(all, p, all.length);

        // 迭代次数夹在合理区间里：太小是文件被做了手脚，太大能把手机卡死几分钟
        if (iter < ITER_MIN || iter > ITER_MAX) throw new IllegalArgumentException("备份文件的加密参数不可信");

        SecretKeySpec key = derive(password, salt, iter);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
        if (withAad) c.updateAAD(Arrays.copyOfRange(all, 0, head));
        byte[] plain;
        try {
            plain = c.doFinal(ct);
        } catch (AEADBadTagException e) {
            throw new IllegalArgumentException("口令不对，或者文件被改过");
        }

        JSONObject root = new JSONObject(new String(plain, StandardCharsets.UTF_8));
        JSONArray ra = root.optJSONArray("rows");
        JSONArray la = root.optJSONArray("learn");

        List<Ledger.Row> rows = new ArrayList<>();
        if (ra != null) {
            for (int i = 0; i < ra.length(); i++) {
                JSONObject o = ra.getJSONObject(i);
                rows.add(new Ledger.Row(o.optLong("i", 0),
                        o.optLong("t"),
                        o.optInt("c"),
                        o.optString("ch", ""),
                        o.optString("m", ""),
                        o.optString("g", Rules.OTHER),
                        o.optInt("k", 0),
                        o.optInt("s", 0) == 1,
                        o.optString("n", ""),
                        o.optInt("e", 1) == 1,
                        o.optLong("r", 0),
                        // 老备份里没有这个字段，默认 0（自动解析）——宁可标错来源，
                        // 也不要把用户手改过的名字当成可被账单覆盖的
                        o.optInt("ms", 0),
                        // 同理，分类的来源；老备份默认 0
                        o.optInt("cs", 0)));
            }
        }
        List<String[]> learned = new ArrayList<>();
        if (la != null) {
            for (int i = 0; i < la.length(); i++) {
                JSONObject o = la.getJSONObject(i);
                learned.add(new String[]{o.optString("m", ""), o.optString("g", Rules.OTHER)});
            }
        }

        Ledger.get(ctx).replaceAll(rows, learned);
        return rows.size();
    }

    private static SecretKeySpec derive(String password, byte[] salt, int iter) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iter, 256);
        SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        byte[] raw = f.generateSecret(spec).getEncoded();
        spec.clearPassword();
        return new SecretKeySpec(raw, "AES");
    }

    private static byte[] int2bytes(int v) {
        return new byte[]{(byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v};
    }

    private static boolean startsWith(byte[] data, byte[] prefix) {
        if (data.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) {
            if (data[i] != prefix[i]) return false;
        }
        return true;
    }

    private static int bytes2int(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }
}