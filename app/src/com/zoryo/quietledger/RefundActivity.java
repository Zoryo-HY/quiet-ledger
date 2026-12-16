package com.zoryo.quietledger;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 退款待关联。
 *
 * <p>为什么要有这一页：退款通知里常常只有「微信支付」四个字，没有商户名、没有订单号。
 * 这种情况下自动挂原账就是替用户猜——对方分三笔退同一单时，猜错一次要翻一个月账才看得出来。
 * 所以自动挂账只认硬证据，认不准就空着。空着的那些攒到哪儿去了？以前只有详情页里一句话，
 * 等于没有出口。这一页就是那个出口：把所有没挂上的退款排出来，让用户自己指认。
 *
 * <p>这一页不做任何自动判断：不推荐、不预选、不显示"猜一个"。只按金额和 180 天窗口
 * 给出候选，选错了也允许重选。
 */
public class RefundActivity extends BaseActivity {

    private static final int LIMIT = 50;
    private static final int MAX_CANDIDATES = 8;

    private LinearLayout list;
    private TextView head, empty;

    private final SimpleDateFormat day = new SimpleDateFormat("M月d日 HH:mm", Locale.CHINA);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_refund);

        list = findViewById(R.id.refundList);
        head = findViewById(R.id.refundHead);
        empty = findViewById(R.id.refundEmpty);

        findViewById(R.id.back).setOnClickListener(v -> finish());
    }

    @Override
    protected void onResume() {
        super.onResume();
        applySecure();
        bind();
    }

    private void bind() {
        list.removeAllViews();
        List<Ledger.Row> rows = Ledger.get(this).pendingRefunds(LIMIT);

        if (rows.isEmpty()) {
            head.setText("没有待关联的退款");
            empty.setVisibility(View.VISIBLE);
            return;
        }
        head.setText(rows.size() + " 笔退款还没对上是哪一次消费");
        empty.setVisibility(View.GONE);

        for (Ledger.Row r : rows) list.addView(refundRow(r));
    }

    private View refundRow(final Ledger.Row r) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(16), 0, dp(16));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView name = new TextView(this);
        name.setText(Rules.merchantLabel(r.merchant));
        name.setTextSize(14f);
        name.setTextColor(getColor(R.color.ink));
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(name);

        TextView amount = new TextView(this);
        amount.setText("+" + MainActivity.money(r.cents));
        amount.setTextSize(15f);
        amount.setTextColor(getColor(R.color.ink2));
        top.addView(amount);
        box.addView(top);

        TextView meta = new TextView(this);
        String ch = r.channel == null || r.channel.isEmpty() ? "系统" : r.channel;
        meta.setText(day.format(new Date(r.ts)) + " · " + ch + " · 退款通知");
        meta.setTextSize(11f);
        meta.setTextColor(getColor(R.color.ink3));
        meta.setPadding(0, dp(5), 0, 0);
        box.addView(meta);

        TextView action = new TextView(this);
        action.setText("选原单 ›");
        action.setTextSize(12f);
        action.setTextColor(getColor(R.color.gold));
        action.setPadding(0, dp(10), 0, 0);
        box.addView(action);

        box.setOnClickListener(v -> pickTarget(this, r, this::bind));
        return box;
    }

    /**
     * 挑一笔原账挂上去。列表页和详情页共用这一个入口，免得两处各写一套候选逻辑。
     *
     * @param after 挂好之后要做什么（刷新列表 / 重画详情）
     */
    static void pickTarget(final Context ctx, final Ledger.Row refund, final Runnable after) {
        final Ledger db = Ledger.get(ctx);
        final List<Ledger.Row> cands = db.refundCandidates(refund.cents, refund.ts, refund.merchant,
                MAX_CANDIDATES);

        if (cands.isEmpty()) {
            new AlertDialog.Builder(ctx)
                    .setTitle("没找到可选的消费")
                    .setMessage("180 天里没有金额不小过这笔退款、又还没退满的消费。\n\n"
                            + "常见原因：那笔消费没被记下来（微信前台扫码、花呗白条这类不弹通知），"
                            + "或者退款金额比消费还大。可以去补记一笔，再回来关联。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }

        String[] labels = new String[cands.size()];
        final SimpleDateFormat f = new SimpleDateFormat("M月d日 HH:mm", Locale.CHINA);
        for (int i = 0; i < cands.size(); i++) {
            Ledger.Row c = cands.get(i);
            long paired = db.refundedOf(c.id);
            labels[i] = f.format(new Date(c.ts)) + "  " + Rules.merchantLabel(c.merchant)
                    + "  −¥" + MainActivity.money(c.cents)
                    + (paired > 0 ? "（已退 ¥" + MainActivity.money(paired) + "）" : "");
        }

        new AlertDialog.Builder(ctx)
                .setTitle("退款 ¥" + MainActivity.money(refund.cents) + " 退的是哪一笔？")
                .setItems(labels, (d, which) -> {
                    if (db.linkRefund(refund.id, cands.get(which).id)) {
                        Toast.makeText(ctx, "已关联", Toast.LENGTH_SHORT).show();
                        if (after != null) after.run();
                    } else {
                        Toast.makeText(ctx, "没关联上，再试一次", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("先不选", null)
                .show();
    }

    /** 详情页那个「关联原单 ›」按钮也走这里 */
    static void open(Context ctx) {
        ctx.startActivity(new Intent(ctx, RefundActivity.class));
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}