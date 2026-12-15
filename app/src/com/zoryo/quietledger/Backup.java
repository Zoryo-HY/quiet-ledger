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

    private static final byte[] MAGIC = {'Q', 'L', 'B', 'K', '1', 0};
    private static final int SALT_LEN = 16;
    private static final int IV_LEN = 12;
    private static final int TAG_BITS = 128;
    private static final int ITER = 60000;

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
        byte[] ct = c.doFinal(plain);

        out.write(MAGIC);
        out.write(salt);
        out.write(int2bytes(ITER));
        out.write(iv);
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
        for (int i = 0; i < MAGIC.length; i++) {
            if (all[i] != MAGIC[i]) throw new IllegalArgumentException("这不是无感记账的备份文件");
        }

        int p = MAGIC.length;
        byte[] salt = Arrays.copyOfRange(all, p, p + SALT_LEN);
        p += SALT_LEN;
        int iter = bytes2int(all, p);
        p += 4;
        byte[] iv = Arrays.copyOfRange(all, p, p + IV_LEN);
        p += IV_LEN;
        byte[] ct = Arrays.copyOfRange(all, p, all.length);

        if (iter < 10000 || iter > 1000000) throw new IllegalArgumentException("备份文件版本不认识");

        SecretKeySpec key = derive(password, salt, iter);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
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
                rows.add(new Ledger.Row(0,
                        o.optLong("t"),
                        o.optInt("c"),
                        o.optString("ch", ""),
                        o.optString("m", ""),
                        o.optString("g", Rules.OTHER),
                        o.optInt("k", 0),
                        o.optInt("s", 0) == 1,
                        o.optString("n", ""),
                        o.optInt("e", 1) == 1));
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

    private static int bytes2int(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }
}