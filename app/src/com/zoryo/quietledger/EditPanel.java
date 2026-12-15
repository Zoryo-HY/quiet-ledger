package com.zoryo.quietledger;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Toast;

/**
 * 长按任何一笔弹出的编辑面板：改分类、写备注、决定算不算支出。
 * 首页和详情页共用同一套，避免两份行为跑偏。
 */
final class EditPanel {

    interface OnChange {
        void onChanged();
    }

    private EditPanel() {
    }

    static void show(final Activity act, final long id, final String merchant, final String category,
                     final String note, final boolean inExpense, final OnChange cb) {
        String state = "分类：" + category
                + "\n备注：" + (note == null || note.isEmpty() ? "（空）" : note)
                + "\n计入支出：" + (inExpense ? "是" : "否");
        String[] items = {"改分类", "写备注", inExpense ? "不算支出" : "算作支出"};
        new AlertDialog.Builder(act)
                .setTitle(merchant)
                .setMessage(state)
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        fixCategory(act, id, merchant, category, cb);
                    } else if (which == 1) {
                        editNote(act, id, note, cb);
                    } else {
                        Ledger.get(act).setInExpense(id, !inExpense);
                        cb.onChanged();
                        Toast.makeText(act, inExpense ? "已设为不计入支出" : "已设为计入支出",
                                Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("关闭", null)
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
                    db.remember(merchant, cat);
                    d.dismiss();
                    cb.onChanged();
                    Toast.makeText(act, "已改成「" + cat + "」，同类商户下次自动归这里",
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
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