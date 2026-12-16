package com.zoryo.quietledger;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 长按任何一笔弹出的编辑面板：改分类、写备注、决定算不算支出。
 * 首页、分析页、搜索页共用同一套，避免几份行为跑偏。
 */
final class EditPanel {

    interface OnChange {
        void onChanged();
    }

    private EditPanel() {
    }

    /**
     * 面板用自定义 View 画，不用 {@code setItems}。
     *
     * <p>原来用的是 {@code setMessage} + {@code setItems}：摘要和四个操作项本该一上一下
     * 摆在同一个对话框里，实测下面那一摞被挤成零高度——对话框只剩摘要和「关闭」，
     * 改分类、改商户名一个都点不到。这是 AlertDialog 内部两个控件抢同一份高度导致的，
     * 换主题也救不回来。自己画一列，谁也挤不着谁。
     */
    static void show(final Activity act, final long id, final String merchant, final String category,
                     final String note, final boolean inExpense, final OnChange cb) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(act, 22);
        box.setPadding(pad, dp(act, 6), pad, 0);

        TextView state = new TextView(act);
        state.setText("分类：" + category
                + "\n商户：" + (Rules.merchantUnknown(merchant) ? "还没认出来" : merchant)
                + "\n备注：" + (note == null || note.isEmpty() ? "（空）" : note)
                + "\n计入支出：" + (inExpense ? "是" : "否"));
        state.setTextSize(13f);
        state.setTextColor(act.getColor(R.color.ink2));
        state.setLineSpacing(dp(act, 4), 1f);
        box.addView(state);

        final String[] items = {"改分类", "改商户名", "写备注", inExpense ? "不算支出" : "算作支出", "删除这笔"};
        final Runnable[] actions = {
                () -> fixCategory(act, id, merchant, category, cb),
                () -> fixMerchant(act, id, merchant, cb),
                () -> editNote(act, id, note, cb),
                () -> {
                    Ledger.get(act).setInExpense(id, !inExpense);
                    cb.onChanged();
                    Toast.makeText(act, inExpense ? "已设为不计入支出" : "已设为计入支出",
                            Toast.LENGTH_SHORT).show();
                },
                () -> confirmDelete(act, id, cb),
        };

        final AlertDialog[] ref = new AlertDialog[1];
        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            // 删除是不可逆的，色彩上先跟其他几项区分开，别让手指顺手点错
            boolean danger = "删除这笔".equals(items[i]);
            LinearLayout row = actionRow(act, items[i], danger, v -> {
                ref[0].dismiss();
                actions[idx].run();
            });
            box.addView(row);
        }

        ref[0] = new AlertDialog.Builder(act)
                .setTitle(Rules.merchantLabel(merchant))
                .setView(box)
                .setNegativeButton("关闭", null)
                .create();
        ref[0].show();
    }

    /**
     * 一行可点的操作 + 上方那条发丝线。
     *
     * <p>返回的是这一整行的外层容器，不是里面的文字控件——文字控件已经挂在这个容器上了，
     * 再往外层 box 里 addView 一次会抛「child already has a parent」，
     * 长按直接把整个 Activity 崩掉。颜色在外层做，别把子控件递出去。
     */
    private static LinearLayout actionRow(Activity act, String text, boolean danger,
                                          View.OnClickListener click) {
        LinearLayout wrap = new LinearLayout(act);
        wrap.setOrientation(LinearLayout.VERTICAL);

        View line = new View(act);
        line.setBackgroundColor(act.getColor(R.color.line));
        wrap.addView(line, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 1));

        TextView t = new TextView(act);
        t.setText(text);
        t.setTextSize(15f);
        t.setTextColor(act.getColor(danger ? R.color.red : R.color.ink));
        t.setPadding(0, dp(act, 14), 0, dp(act, 14));
        wrap.addView(t);

        wrap.setOnClickListener(click);
        return wrap;
    }

    private static int dp(Activity act, int v) {
        return Math.round(v * act.getResources().getDisplayMetrics().density);
    }

    /**
     * 补商户名。通知里常常只有「微信支付」，用户自己知道那是楼下的瑞幸。
     *
     * <p>写了之后这件事就归人管了：{@code merchant_src=2}，
     * 以后导多少次账单都不会把它盖掉——机器不该改人写的东西。
     */
    private static void fixMerchant(final Activity act, final long id, String current,
                                    final OnChange cb) {
        final EditText et = new EditText(act);
        et.setText(Rules.merchantUnknown(current) ? "" : current);
        et.setHint("比如：楼下的瑞幸");
        et.setSingleLine(true);
        FrameLayout box = new FrameLayout(act);
        int pad = Math.round(22 * act.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 4, pad, 0);
        box.addView(et);
        new AlertDialog.Builder(act)
                .setTitle("这家店叫什么")
                .setMessage("写了以后，导账单也不会再改它。分类还是自己选，两件事分开。")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    String name = et.getText().toString().trim();
                    if (name.isEmpty()) return;
                    Ledger.get(act).setMerchant(id, name, null);
                    cb.onChanged();
                    Toast.makeText(act, "已改成「" + name + "」", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void fixCategory(final Activity act, final long id, final String merchant,
                                    final String current, final OnChange cb) {
        final String[] names = Rules.names();
        int checked = 0;
        for (int i = 0; i < names.length; i++) {
            if (names[i].equals(current)) checked = i;
        }
        new AlertDialog.Builder(act)
                .setTitle("这笔算哪类？")
                .setSingleChoiceItems(names, checked, (d, which) -> {
                    String cat = names[which];
                    Ledger db = Ledger.get(act);
                    db.setCategory(id, cat);
                    // 只有实义商户名才值得记住：「微信支付」这种渠道名记住了，
                    // 以后所有微信付款都会被归到同一个分类，等于教坏了学习表
                    if (!Rules.merchantUnknown(merchant)) db.remember(merchant, cat);
                    d.dismiss();
                    cb.onChanged();
                    Toast.makeText(act, "已改成「" + cat + "」，同类商户下次自动归这里",
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void confirmDelete(final Activity act, final long id, final OnChange cb) {
        new AlertDialog.Builder(act)
                .setTitle("删掉这一笔？")
                .setMessage("删了就找不回来了，也没有回收站。只想让它不影响统计的话，用「不算支出」更稳妥。")
                .setPositiveButton("删除", (d, w) -> {
                    Ledger.get(act).remove(id);
                    cb.onChanged();
                    Toast.makeText(act, "已删除", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("算了", null)
                .show();
    }

    private static void editNote(final Activity act, final long id, String current, final OnChange cb) {
        final EditText et = new EditText(act);
        et.setText(current == null ? "" : current);
        et.setHint("比如：给妹妹的生活费、公司能报");
        et.setMaxLines(3);
        FrameLayout box = new FrameLayout(act);
        int pad = Math.round(22 * act.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 4, pad, 0);
        box.addView(et);
        new AlertDialog.Builder(act)
                .setTitle("备注")
                .setMessage("只有这台手机能看懂，会跟商户名一起加密。")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    Ledger.get(act).setNote(id, et.getText().toString());
                    cb.onChanged();
                })
                .setNegativeButton("取消", null)
                .show();
    }
}