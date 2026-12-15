package com.zoryo.quietledger;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;

import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 把流水导成文件。写完由系统选择器落到用户挑的位置，App 自己不占存储、不留副本。
 * 商户名在这里被解密成明文——导出文件是明文的，别乱传。
 */
public final class Export {

    private static final SimpleDateFormat STAMP = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA);
    private static final SimpleDateFormat STAMPSHORT = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.CHINA);

    private Export() {
    }

    public static String fileName(String ext) {
        return "无感记账-" + STAMPSHORT.format(new Date()) + "." + ext;
    }

    /**
     * @return 写出去的记录条数
     */
    public static int write(Context ctx, Uri uri, boolean csv) throws Exception {
        Cursor c = Ledger.get(ctx).recent(1000000);
        StringBuilder sb = new StringBuilder();
        int n = 0;
        if (csv) {
            // BOM，不然 Excel / WPS 打开中文是乱码
            sb.append('\uFEFF').append("时间,类型,金额,渠道,商户,分类,计入支出,备注\n");
        } else {
            sb.append("{\n  \"app\": \"无感记账\",\n  \"exported_at\": \"")
                    .append(STAMP.format(new Date())).append("\",\n  \"records\": [\n");
        }
        try {
            while (c.moveToNext()) {
                long ts = c.getLong(1);
                int cents = c.getInt(2);
                String channel = c.getString(3);
                String merchant = Crypto.decrypt(c.getString(4));
                if (merchant == null) merchant = "";
                String category = c.getString(5);
                int kind = c.getInt(6);
                int suspect = c.getInt(7);
                String note = Crypto.decrypt(c.getString(8));
                if (note == null) note = "";
                boolean inExpense = c.getInt(9) == 1;
                long refundOf = c.getLong(10);
                String amount = String.format(Locale.CHINA, "%.2f", cents / 100.0);
                String time = STAMP.format(new Date(ts));
                // 退款在导出里带负号，别人拿 Excel 一求和就能对上 App 里的净支出
                String signed = kind == 2 ? "-" + amount : amount;

                if (csv) {
                    sb.append(q(time)).append(',')
                            .append(kind == 1 ? "往来" : kind == 2 ? "退款" : "支出").append(',')
                            .append(signed).append(',')
                            .append(q(channel == null ? "" : channel)).append(',')
                            .append(q(merchant)).append(',')
                            .append(q(category == null ? "" : category)).append(',')
                            .append(kind == 2 ? "冲减" : (inExpense ? "是" : "否")).append(',')
                            .append(q(note)).append('\n');
                } else {
                    if (n > 0) sb.append(",\n");
                    sb.append("    {\"time\": \"").append(js(time))
                            .append("\", \"amount\": ").append(signed)
                            .append(", \"channel\": \"").append(js(channel == null ? "" : channel))
                            .append("\", \"merchant\": \"").append(js(merchant))
                            .append("\", \"category\": \"").append(js(category == null ? "" : category))
                            .append("\", \"kind\": ").append(kind)
                            .append(", \"refund_of\": ").append(refundOf)
                            .append(", \"in_expense\": ").append(inExpense)
                            .append(", \"note\": \"").append(js(note))
                            .append("\", \"suspect\": ").append(suspect == 1).append('}');
                }
                n++;
            }
        } finally {
            c.close();
        }
        if (!csv) sb.append("\n  ],\n  \"count\": ").append(n).append("\n}\n");

        OutputStream os = ctx.getContentResolver().openOutputStream(uri, "wt");
        if (os == null) throw new Exception("目标文件打不开");
        try {
            os.write(sb.toString().getBytes("UTF-8"));
            os.flush();
        } finally {
            os.close();
        }
        return n;
    }

    private static String q(String s) {
        return "\"" + (s == null ? "" : s.replace("\"", "\"\"")) + "\"";
    }

    private static String js(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ");
    }
}