package ru.atdl;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

/**
 * Кольцевая диаграмма «доли целого»: сегменты по часовой стрелке с 12 часов,
 * между сегментами — небольшой зазор, в центре — итог и подпись.
 * Подписи и проценты — в легенде рядом (цвет никогда не единственный носитель смысла).
 */
public class DonutView extends View {

    private long[] values = new long[0];
    private int[] colors = new int[0];
    private String centerTop = "", centerBottom = "";

    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint big = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint small = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();

    public DonutView(Context c) {
        this(c, null);
    }

    public DonutView(Context c, AttributeSet a) {
        super(c, a);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeCap(Paint.Cap.BUTT);
        track.setStyle(Paint.Style.STROKE);
        track.setColor(c.getColor(R.color.surface_variant));
        big.setColor(c.getColor(R.color.text_primary));
        big.setTextAlign(Paint.Align.CENTER);
        big.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        small.setColor(c.getColor(R.color.text_secondary));
        small.setTextAlign(Paint.Align.CENTER);
    }

    void setData(long[] values, int[] colors, String centerTop, String centerBottom) {
        this.values = values;
        this.colors = colors;
        this.centerTop = centerTop;
        this.centerBottom = centerBottom;
        setContentDescription(centerTop + " " + centerBottom);
        invalidate();
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private float sp(float v) {
        return v * getResources().getDisplayMetrics().scaledDensity;
    }

    private static void fitText(Paint paint, String label, float size, float width) {
        paint.setTextSize(size);
        float measured = paint.measureText(label);
        if (measured > width && measured > 0) paint.setTextSize(size * width / measured);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float stroke = dp(18);
        float size = Math.min(getWidth(), getHeight());
        float r = size / 2f - stroke / 2f;
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        box.set(cx - r, cy - r, cx + r, cy + r);
        ring.setStrokeWidth(stroke);
        track.setStrokeWidth(stroke);

        long total = 0;
        int parts = 0;
        for (long v : values) {
            total += v;
            if (v > 0) parts++;
        }
        if (total <= 0) {
            canvas.drawArc(box, 0, 360, false, track);
        } else {
            // Зазор 2dp между сегментами (по окружности), если сегментов больше одного
            float gap = parts > 1 ? (float) Math.toDegrees(dp(2) / r) : 0f;
            float start = -90f;
            for (int i = 0; i < values.length; i++) {
                if (values[i] <= 0) continue;
                float sweep = 360f * values[i] / total;
                float draw = Math.max(sweep - gap, 0.8f); // крошечная доля всё равно видна
                ring.setColor(colors[i]);
                canvas.drawArc(box, start + gap / 2f, draw, false, ring);
                start += sweep;
            }
        }
        // Даже при крупном системном шрифте обе строки должны помещаться внутри кольца.
        float inner = Math.max(0f, size - 2 * stroke);
        fitText(big, centerTop, Math.min(sp(20), inner * 0.21f), inner * 0.86f);
        fitText(small, centerBottom, Math.min(sp(12), inner * 0.14f), inner * 0.86f);
        float h = big.getTextSize() + dp(4) + small.getTextSize();
        float top = cy - h / 2f;
        canvas.drawText(centerTop, cx, top + big.getTextSize() - dp(2), big);
        canvas.drawText(centerBottom, cx, top + big.getTextSize() + dp(4) + small.getTextSize() - dp(2), small);
    }
}
