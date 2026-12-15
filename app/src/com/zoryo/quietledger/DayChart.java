package com.zoryo.quietledger;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/**
 * 每日支出的柱状图。纯黑白：最高的那天用赭金，其余全是灰墨。
 * 不用第三方图表库，几十行 onDraw 就够了。
 */
public class DayChart extends View {

    private long[] data = new long[0];
    /** 今天是这个月的第几天（0 基），-1 表示不标 */
    private int todayIdx = -1;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    public DayChart(Context c, AttributeSet a) {
        super(c, a);
        paint.setStyle(Paint.Style.FILL);
    }

    public void setData(long[] values, int today) {
        data = values == null ? new long[0] : values;
        todayIdx = today;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0 || data.length == 0) return;

        float baseY = h - dp(14);
        long max = 0;
        int maxIdx = -1;
        for (int i = 0; i < data.length; i++) {
            if (data[i] > max) {
                max = data[i];
                maxIdx = i;
            }
        }

        float slot = (float) w / data.length;
        float bw = Math.max(dp(2), slot - dp(2));

        for (int i = 0; i < data.length; i++) {
            if (data[i] <= 0) continue;
            float ratio = max <= 0 ? 0f : (float) data[i] / max;
            float barH = Math.max(dp(2), ratio * (baseY - dp(6)));
            float left = i * slot + (slot - bw) / 2f;
            rect.set(left, baseY - barH, left + bw, baseY);
            boolean gold = (i == maxIdx) || (i == todayIdx);
            paint.setColor(getContext().getColor(gold ? R.color.gold : R.color.ink3));
            canvas.drawRoundRect(rect, dp(1.5f), dp(1.5f), paint);
        }

        paint.setColor(getContext().getColor(R.color.line));
        canvas.drawRect(0, baseY, w, baseY + dp(1), paint);

        paint.setColor(getContext().getColor(R.color.ink3));
        paint.setTextSize(dp(8));
        paint.setTextAlign(Paint.Align.CENTER);
        for (int i = 0; i < data.length; i += 5) {
            canvas.drawText(String.valueOf(i + 1), i * slot + slot / 2f, h - dp(2), paint);
        }
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}