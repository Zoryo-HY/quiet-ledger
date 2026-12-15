package com.zoryo.quietledger;

import android.os.Bundle;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 单笔详情。这一页要回答的不是"多少钱"，而是"这笔是怎么来的、存哪了、算不算数"。
 */
public class DetailActivity extends BaseActivity {

    private final SimpleDateFormat full = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA);

    private TextView amount, merchant, rowTime, rowCategory, rowSource, rowStatus, rowPlace, hint, btnEdit;
    private long id = -1;
    private Ledger.Row current;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_detail);

        id = getIntent().getLongExtra("id", -1);

        amount = findViewById(R.id.amount);
        merchant = findViewById(R.id.merchant);
        rowTime = findViewById(R.id.rowTime);
        rowCategory = findViewById(R.id.rowCategory);
        rowSource = findViewById(R.id.rowSource);
        rowStatus = findViewById(R.id.rowStatus);
        rowPlace = findViewById(R.id.rowPlace);
        hint = findViewById(R.id.hint);
        btnEdit = findViewById(R.id.btnEdit);

        findViewById(R.id.back).setOnClickListener(v -> finish());
        btnEdit.setOnClickListener(v -> {
            if (current == null) return;
            EditPanel.show(this, current.id, current.merchant, current.category,
                    current.note, current.inExpense, this::bind);
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        applySecure();
        bind();
    }

    private void bind() {
        Ledger.Row r = Ledger.get(this).row(id);
        if (r == null) {
            finish();
            return;
        }
        current = r;

        String ch = r.channel == null || r.channel.isEmpty() ? "系统" : r.channel;
        String cat = r.category == null || r.category.isEmpty() ? Rules.OTHER : r.category;

        amount.setText(MainActivity.money(r.cents));
        merchant.setText(r.merchant);
        rowTime.setText(full.format(new Date(r.ts)));
        rowCategory.setText(cat + (Rules.isNeed(cat) ? " · 躲不掉" : " · 非必需"));
        rowSource.setText(ch + " · 付款通知");

        StringBuilder st = new StringBuilder();
        st.append(r.inExpense ? "已保存，计入支出" : "已保存，不计入支出");
        if (r.suspect) st.append(" · 疑似跨渠道重复");
        if (r.note != null && !r.note.isEmpty()) st.append(" · 有备注");
        rowStatus.setText(st.toString());

        rowPlace.setText("本机 · 商户名已加密");

        hint.setText("这笔是从「" + r.channel + "」的付款通知里读出来的，通知到达的那一刻自动记下，"
                + "不需要你打开这个 App。\n"
                + "商户名和备注用系统密钥库加密后存在这台手机上，没有上传到任何服务器。\n"
                + "如果分类不对，下面可以改；同类商户下次会自动归到一起。");
    }
}