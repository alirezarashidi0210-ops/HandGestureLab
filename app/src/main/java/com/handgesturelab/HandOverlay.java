package com.handgesturelab;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.View;

public class HandOverlay extends View {
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pointPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Object lock = new Object();

    private final float[] from = new float[42];
    private final float[] target = new float[42];
    private boolean hasPoints = false;
    private long animationStart = 0L;
    private static final long ANIMATION_DURATION_MS = 65L;

    private static final int[][] LINKS = {
        {0,1},{1,2},{2,3},{3,4},{0,5},{5,6},{6,7},{7,8},
        {5,9},{9,10},{10,11},{11,12},{9,13},{13,14},{14,15},{15,16},
        {13,17},{17,18},{18,19},{19,20},{0,17}
    };

    public HandOverlay(Context context) {
        super(context);
        setWillNotDraw(false);
        linePaint.setColor(0xFF00E5FF);
        linePaint.setStrokeWidth(5f);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);
        linePaint.setStyle(Paint.Style.STROKE);
        pointPaint.setColor(0xFFFFD740);
        pointPaint.setStyle(Paint.Style.FILL);
    }

    public void setPoints(float[] newPoints) {
        if (newPoints == null || newPoints.length != 42) return;

        synchronized (lock) {
            long now = SystemClock.uptimeMillis();
            float progress = Math.min(1f, (now - animationStart) / (float) ANIMATION_DURATION_MS);

            if (hasPoints) {
                for (int i = 0; i < 42; i++) {
                    from[i] = from[i] + (target[i] - from[i]) * progress;
                }
            } else {
                System.arraycopy(newPoints, 0, from, 0, 42);
                hasPoints = true;
            }

            System.arraycopy(newPoints, 0, target, 0, 42);
            animationStart = now;
        }
        postInvalidateOnAnimation();
    }

    public void clear() {
        synchronized (lock) {
            hasPoints = false;
        }
        postInvalidateOnAnimation();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        synchronized (lock) {
            if (!hasPoints) return;

            long elapsed = SystemClock.uptimeMillis() - animationStart;
            float progress = Math.min(1f, elapsed / (float) ANIMATION_DURATION_MS);
            float sx = getWidth();
            float sy = getHeight();

            for (int[] link : LINKS) {
                int a = link[0] * 2;
                int b = link[1] * 2;
                float ax = (from[a] + (target[a] - from[a]) * progress) * sx;
                float ay = (from[a + 1] + (target[a + 1] - from[a + 1]) * progress) * sy;
                float bx = (from[b] + (target[b] - from[b]) * progress) * sx;
                float by = (from[b + 1] + (target[b + 1] - from[b + 1]) * progress) * sy;
                canvas.drawLine(ax, ay, bx, by, linePaint);
            }

            for (int i = 0; i < 42; i += 2) {
                float x = (from[i] + (target[i] - from[i]) * progress) * sx;
                float y = (from[i + 1] + (target[i + 1] - from[i + 1]) * progress) * sy;
                canvas.drawCircle(x, y, 8f, pointPaint);
            }

            if (progress < 1f) postInvalidateOnAnimation();
        }
    }
}
