package com.zoryo.quietledger;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * 商户名的字段级加密，以及固定支出用的分组键。
 * 密钥由 Android Keystore 生成并保管，生命周期内不出安全硬件，
 * 即使拿到数据库文件，没有设备也解不开。
 */
public final class Crypto {

    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String ALIAS = "quiet_ledger_merchant_v1";
    private static final String MKEY_ALIAS = "quiet_ledger_mkey_v1";
    private static final String TRANSFORM = "AES/GCM/NoPadding";
    private static final int TAG_BITS = 128;

    private Crypto() {
    }

    private static SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance(KEYSTORE);
        ks.load(null);
        if (!ks.containsAlias(ALIAS)) {
            KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
            KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                    ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .build();
            kg.init(spec);
            kg.generateKey();
        }
        return (SecretKey) ks.getKey(ALIAS, null);
    }

    /** 返回 iv 与密文的 base64 拼串，解密失败时返回 null，界面显示为“已加密” */
    public static String encrypt(String plain) {
        if (plain == null) return null;
        try {
            Cipher c = Cipher.getInstance(TRANSFORM);
            c.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = c.getIV();
            byte[] ct = c.doFinal(plain.getBytes("UTF-8"));
            return Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP);
        } catch (Exception e) {
            return null;
        }
    }

    public static String decrypt(String stored) {
        if (stored == null) return null;
        int i = stored.indexOf(':');
        if (i <= 0) return null;
        try {
            byte[] iv = Base64.decode(stored.substring(0, i), Base64.NO_WRAP);
            byte[] ct = Base64.decode(stored.substring(i + 1), Base64.NO_WRAP);
            Cipher c = Cipher.getInstance(TRANSFORM);
            c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(TAG_BITS, iv));
            return new String(c.doFinal(ct), "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 分组键：HMAC-SHA256(设备密钥, 归一化商户名)，输出 64 位十六进制。
     *
     * <p>存在的理由：固定支出要判断「三个月里是不是同一家店」，可 merchant 列是逐条
     * 加密的，同一家店每条密文都不同，拿它分组永远凑不够。最早的办法是另存一列明文商户名
     * 当键——那等于把加密又绕开了，属于自己拆自己的台。
     *
     * <p>为什么不是裸 SHA-256：常见商户就那么几百家，拿到库之后逐个算一遍就能反查出原名，
     * 加固定盐也一样，盐得跟着库一起走，能拿到库的人也拿得到盐。所以要一把只活在系统
     * 钥匙串里、用途只有签名的密钥。
     *
     * <p>换机会怎样：这把密钥跟着设备走，换台机器算出来的值全变。但 fixed 表本来就不进
     * 备份，换机后是空表重新扫描，天然对得上，不需要迁移。
     *
     * @return 失败（设备不支持 HMAC 密钥）时返回 null，调用方应当跳过该项——宁可这个功能
     * 用不了，也不退回去存明文
     */
    public static String mkey(String merchant) {
        if (merchant == null) return null;
        String norm = normalize(merchant);
        if (norm.isEmpty()) return null;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(mkeyKey());
            return hex(mac.doFinal(norm.getBytes("UTF-8")));
        } catch (Exception e) {
            return null;
        }
    }

    /** 归一化：首尾空白去掉，中间的连续空白压成一个空格。「房租 」和「房租」要算同一家 */
    static String normalize(String s) {
        if (s == null) return "";
        return s.trim().replaceAll("\\s+", " ");
    }

    static String hex(byte[] b) {
        char[] set = "0123456789abcdef".toCharArray();
        char[] out = new char[b.length * 2];
        for (int i = 0; i < b.length; i++) {
            int v = b[i] & 0xFF;
            out[i * 2] = set[v >>> 4];
            out[i * 2 + 1] = set[v & 0x0F];
        }
        return new String(out);
    }

    private static SecretKey mkeyKey() throws Exception {
        KeyStore ks = KeyStore.getInstance(KEYSTORE);
        ks.load(null);
        if (!ks.containsAlias(MKEY_ALIAS)) {
            KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, KEYSTORE);
            kg.init(new KeyGenParameterSpec.Builder(MKEY_ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build());
            kg.generateKey();
        }
        return (SecretKey) ks.getKey(MKEY_ALIAS, null);
    }
}