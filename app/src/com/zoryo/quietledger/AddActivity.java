package com.zoryo.quietledger;

import android.app.DatePickerDialog;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 手动补一笔。
 *
 * <p>为什么要有这一页：这个 App 是靠通知记账的，而通知本身就不全——微信在前台扫码不弹、
 * 花呗白条根本不产生银行扣款、不少银行小额动账不发短信。既然承认采不全，就得给用户一个
 * 自己补的口子，否则所有缺口最后都变成「这软件不准」。
 *
 * <p>所以这里只有四个必填：金额、商户、日期、分类。备注选填，日期默认今天，
 * 商户可以留空（记成「手动记账」）。补出来的账来源标 manual，将来导账单对上是同一笔，
 * 会被认成「已存在」，不会记两遍。
 */
public class AddActivity extends BaseActivity {

    private EditText amount, merchant, note;
    private TextView dateView;
    private LinearLayout catBox;

    private long ts = System.currentTimeMillis();
    private String category = Rules.OTHER;

    private final Calendar cal = Calendar.getInstance();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_add);

        findViewById(R.id.back).setOnClickListener(v -> finish());
        amount = findViewById(R.id.amount);
        merchant = findViewById(R.id.merchant);
        note = findViewById(R.id.note);
        dateView = findViewById(R.id.date);
        catBox = findViewById(R.id.catBox);

        cal.setTimeInMillis(ts);
        dateView.setText(dateText());
        dateView.setOnClickListener(v -> pickDate());

        buildCats();

        // 商户名边打边猜分类：用户打了「便利店」就不该再自己去点「日用」
        merchant.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                String m = s.toString().trim();
                if (m.length() < 2) return;
                if (touchedCat) return;   // 用户已经自己选过了，别抢
                String guess = Rules.classify(m, "手动");
                if (!guess.equals(category)) {
                    category = guess;
                    refreshCats();
                }
            }
        });

        findViewById(R.id.btnSave).setOnClickListener(v -> save());

        amount.requestFocus();
    }

    /** 用户手动点过分类之后，就不再用商户名自动猜 */
    private boolean touchedCat = false;

    private void buildCats() {
        String[] names = Rules.names();
        LinearLayout row = null;
        for (int i = 0; i < names.length; i++) {
            if (i % 4 == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                rp.bottomMargin = dp(8);
                catBox.addView(row, rp);
            }
            TextView chip = new TextView(this);
            chip.setText(names[i]);
            chip.setGravity(Gravity.CENTER);
            chip.setTextSize(12);
            chip.setTag(names[i]);
            chip.setOnClickListener(v -> {
                category = (String) v.getTag();
                touchedCat = true;
                refreshCats();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i % 4 != 3) lp.rightMargin = dp(8);
            row.addView(chip, lp);
        }
        refreshCats();
    }

    private void refreshCats() {
        for (int i = 0; i < catBox.getChildCount(); i++) {
            LinearLayout row = (LinearLayout) catBox.getChildAt(i);
            for (int j = 0; j < row.getChildCount(); j++) {
                TextView chip = (TextView) row.getChildAt(j);
                boolean on = category.equals(chip.getTag());
                chip.setBackgroundResource(on ? R.drawable.ql_chip_on : R.drawable.ql_chip_off);
                chip.setTextColor(getColor(on ? R.color.bg : R.color.ink2));
                chip.setPadding(0, dp(9), 0, dp(9));
            }
        }
    }

    private void pickDate() {
        new DatePickerDialog(this, (view, y, m, d) -> {
            cal.set(Calendar.YEAR, y);
            cal.set(Calendar.MONTH, m);
            cal.set(Calendar.DAY_OF_MONTH, d);
            // 保留原来的时刻，只换日子：补账一般就记「那天什么时候」，不折腾用户。
            // 但补的是以前的账时，把时间归到中午，免得落在深夜/凌晨造成时段统计失真。
            Calendar now = Calendar.getInstance();
            if (y == now.get(Calendar.YEAR) && m == now.get(Calendar.MONTH)
                    && d == now.get(Calendar.DAY_OF_MONTH)) {
                ts = System.currentTimeMillis();
            } else {
                cal.set(Calendar.HOUR_OF_DAY, 12);
                cal.set(Calendar.MINUTE, 0);
                cal.set(Calendar.SECOND, 0);
                ts = cal.getTimeInMillis();
            }
            dateView.setText(dateText());
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show();
    }

    private String dateText() {
        SimpleDateFormat f = new SimpleDateFormat("M月d日 EEEE", Locale.CHINA);
        Calendar today = Calendar.getInstance();
        Calendar target = Calendar.getInstance();
        target.setTimeInMillis(ts);
        if (sameDay(today, target)) return "今天 · " + f.format(new Date(ts));
        today.add(Calendar.DAY_OF_MONTH, -1);
        if (sameDay(today, target)) return "昨天 · " + f.format(new Date(ts));
        return f.format(new Date(ts));
    }

    private boolean sameDay(Calendar a, Calendar b) {
        return a.get(Calendar.YEAR) == b.get(Calendar.YEAR)
                && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR);
    }

    private void save() {
        String a = amount.getText().toString().trim();
        if (a.isEmpty() || a.equals(".")) {
            Toast.makeText(this, "先填金额", Toast.LENGTH_SHORT).show();
            amount.requestFocus();
            return;
        }
        double yuan;
        try {
            yuan = Double.parseDouble(a);
        } catch (Exception e) {
            Toast.makeText(this, "金额看不懂", Toast.LENGTH_SHORT).show();
            return;
        }
        int cents = (int) Math.round(yuan * 100);
        if (cents <= 0) {
            Toast.makeText(this, "金额要大于 0", Toast.LENGTH_SHORT).show();
            return;
        }
        String m = merchant.getText().toString().trim();
        if (m.isEmpty()) m = "手动记账";

        long id = Ledger.get(this).addManual(ts, cents, m, category, note.getText().toString().trim());
        if (id <= 0) {
            Toast.makeText(this, "没写进去，再试一次", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "记下了", Toast.LENGTH_SHORT).show();
        setResult(RESULT_OK);
        finish();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}