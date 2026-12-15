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
        boolean isRefund = r.kind == 2;

        amount.setText((isRefund ? "+" : "") + MainActivity.money(r.cents));
        boolean unknownName = Rules.merchantUnknown(r.merchant);
        merchant.setText(Rules.merchantLabel(r.merchant));
        rowTime.setText(full.format(new Date(r.ts)));
        rowCategory.setText(cat + (Rules.isNeed(cat) ? " · 躲不掉" : " · 非必需"));
        // 认不出来时把原文留在这一行——「微信支付」是证据，不是商户，但不能丢
        rowSource.setText(ch + (isRefund ? " · 退款通知" : " · 付款通知")
                + (unknownName && r.merchant != null && !r.merchant.trim().isEmpty()
                ? " · 原文「" + r.merchant.trim() + "」" : ""));

        StringBuilder st = new StringBuilder();
        if (isRefund) {
            st.append(r.refundOf > 0 ? "退款，已挂到原账" : "退款，待关联原消费");
            st.append(" · 冲减当月支出");
        } else {
            st.append(r.inExpense ? "已保存，计入支出" : "已保存，不计入支出");
            long refunded = Ledger.get(this).refundedOf(r.id);
            if (refunded > 0) st.append(" · 其中已退 ").append(MainActivity.money(refunded));
        }
        if (r.merchantSrc == 1 && !unknownName) st.append(" · 商户名来自官方账单");
        if (r.merchantSrc == 2) st.append(" · 商户名是手动写的");
        // 分类有自己的来源，独立说明——改了名字不等于确认了分类
        if (r.categorySrc == 1) st.append(" · 分类来自官方账单");
        if (r.categorySrc == 2) st.append(" · 分类是手动选的");
        if (r.suspect) st.append(" · 疑似跨渠道重复");
        if (r.note != null && !r.note.isEmpty()) st.append(" · 有备注");
        rowStatus.setText(st.toString());

        rowPlace.setText("本机 · 商户名已加密");

        if (isRefund) {
            hint.setText(r.refundOf > 0
                    ? "这是一笔退款，已经挂到它退回来的那笔消费上。列表里它单独一行（带 + 号），"
                    + "统计时按负数计入，所以「本月花了多少」不会被多算。\n"
                    + "如果原账找错了，可以在设置里清掉重导。"
                    : "这是一笔退款，但还没能确认是哪一笔消费退回来的。\n"
                    + "通知里常常只有「微信支付」四个字，没有商户名——这种情况下硬猜一个原账，"
                    + "比不猜更坏。它仍然会冲减当月支出合计，只是详情页暂时没挂到具体那一笔。\n"
                    + "导一次官方账单，带上商户名，它会自己重新对一遍。");
        } else if (unknownName) {
            hint.setText("这条通知里没有商户名，只写了「" + (r.merchant == null ? "" : r.merchant.trim())
                    + "」——那是付款渠道，不是这家店。\n"
                    + "所以这里显示「商户未知」，而不是把那四个字当成一家店名。\n"
                    + "长按这一笔可以自己填商户名；或者导一次官方账单，账单里有真实商户名，会自动补上。");
        } else {
            hint.setText("这笔是从「" + r.channel + "」的付款通知里读出来的，通知到达的那一刻自动记下，"
                    + "不需要你打开这个 App。\n"
                    + "商户名和备注用系统密钥库加密后存在这台手机上，没有上传到任何服务器。\n"
                    + "如果分类不对，下面可以改；同类商户下次会自动归到一起。");
        }
    }
}