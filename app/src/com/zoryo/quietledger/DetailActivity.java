package com.zoryo.quietledger;

import android.os.Bundle;
import android.view.View;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 单笔详情。这一页要回答的不是"多少钱"，而是"这笔是怎么来的、存哪了、算不算数"。
 */
public class DetailActivity extends BaseActivity {

    private final SimpleDateFormat full = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA);

    private TextView amount, merchant, rowTime, rowCategory, rowSource, rowStatus, rowPlace, hint, btnEdit;
    private TextView linkRefund;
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
        linkRefund = findViewById(R.id.linkRefund);

        findViewById(R.id.back).setOnClickListener(v -> finish());
        // 待关联的退款在这里就该能直接认领，不必先绕去集中页
        linkRefund.setOnClickListener(v -> {
            if (current == null) return;
            RefundActivity.pickTarget(this, current, this::bind);
        });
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
        // 来源不写死成「付款通知」：一笔记可能先是通知记下的，后来又被官方账单认领过，
        // 这两件事都是真的，一起说出来才叫交代来路
        String from = sourceText(Ledger.get(this).sourcesOf(r.id), ch, isRefund);
        // 认不出来时把原文留在这一行——「微信支付」是证据，不是商户，但不能丢
        rowSource.setText(from + (unknownName && r.merchant != null && !r.merchant.trim().isEmpty()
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

        // 退款一律给这个按钮：没挂上的叫「关联」，挂过的叫「重选」——选错了得有路退回来，
// 不让人只能靠「清掉重导」这种自罚式操作纠正一笔错挂
        boolean refundRow = isRefund;
        linkRefund.setVisibility(refundRow ? View.VISIBLE : View.GONE);
        if (refundRow) linkRefund.setText(r.refundOf > 0 ? "重选原单 ›" : "关联原单 ›");

        if (isRefund) {
            hint.setText(r.refundOf > 0
                    ? "这是一笔退款，已经挂到它退回来的那笔消费上。列表里它单独一行（带 + 号），"
                    + "统计时按负数计入，所以「本月花了多少」不会被多算。\n"
                    + "如果原账找错了，下面可以重选。"
                    : "这是一笔退款，但还没能确认是哪一笔消费退回来的。\n"
                    + "通知里常常只有「微信支付」四个字，没有商户名——这种情况下硬猜一个原账，"
                    + "比不猜更坏。它仍然会冲减当月支出合计，只是详情页暂时没挂到具体那一笔。\n"
                    + "导一次官方账单，带上商户名，它会自己重新对一遍。");
        } else if ("手动".equals(r.channel)) {
            // 手打的账不能套「通知读出来的」那套话——那样等于在撒谎
            hint.setText("这笔是你自己补记的，不是从通知里读出来的。\n"
                    + "通知不弹的那几种消费（微信前台扫码、花呗白条）只能这样补，补上就不会从统计里漏掉。\n"
                    + "来源记成「手动补记」；以后导入官方账单，认出是同一笔就不会记两遍。");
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

    /**
     * 把 sourcesOf 那串内部代号翻成人话，去重、保持出现顺序。
     * 一笔账可能既有通知又有账单，两件事都是真的，一起说出来才叫交代来路。
     */
    private String sourceText(List<String> sources, String channel, boolean isRefund) {
        List<String> labels = new ArrayList<>();
        for (String s : sources) {
            String label = "notify".equals(s) ? "通知监听"
                    : "bill".equals(s) ? "官方账单"
                    : "manual".equals(s) ? "手动补记"
                    : "refund".equals(s) ? "退款通知"
                    : s;
            if (!labels.contains(label)) labels.add(label);
        }
        if (labels.isEmpty()) {
            // 老账和恢复的备份可能没有来源记录，按渠道说个大概，但不装作很确定
            labels.add(isRefund ? "退款通知" : "付款通知");
        }
        StringBuilder sb = new StringBuilder();
        if (channel != null && !channel.isEmpty() && !"手动".equals(channel)) {
            sb.append(channel).append(" · ");
        }
        for (int i = 0; i < labels.size(); i++) {
            if (i > 0) sb.append(" + ");
            sb.append(labels.get(i));
        }
        return sb.toString();
    }
}