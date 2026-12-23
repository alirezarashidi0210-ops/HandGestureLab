package com.handgesturelab;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;
import android.view.View;

public class HandOverlay extends View {
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pointPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rectanglePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Object lock = new Object();
    private final float[] from = new float[84];
    private final float[] target = new float[84];
    // Temporal filter to suppress small frame-to-frame landmark jitter.
    private final float[] filtered = new float[84];
    private boolean filterInitialized = false;
    private boolean hasPoints = false;
    private int handCount = 0;
    private boolean rectangleVisible = false;
    private long animationStart = 0L;
    private int sourceWidth = 0;
    private int sourceHeight = 0;
    private static final long ANIMATION_DURATION_MS = 180L;

    private static final int[][] LINKS = {
        {0,1},{1,2},{2,3},{3,4},{0,5},{5,6},{6,7},{7,8},
        {5,9},{9,10},{10,11},{11,12},{9,13},{13,14},{14,15},{15,16},
        {13,17},{17,18},{18,19},{19,20},{0,17}
    };

    public HandOverlay(Context context) {
        super(context);
        setWillNotDraw(false);
        linePaint.setColor(0xFF00E5FF);
        linePaint.setStrokeWidth(4.5f);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);
        linePaint.setStyle(Paint.Style.STROKE);
        pointPaint.setColor(0xFFFFD740);
        pointPaint.setStyle(Paint.Style.FILL);
        rectanglePaint.setColor(0xFFFF4081);
        rectanglePaint.setStrokeWidth(5f);
        rectanglePaint.setStrokeCap(Paint.Cap.ROUND);
        rectanglePaint.setStrokeJoin(Paint.Join.ROUND);
        rectanglePaint.setStyle(Paint.Style.STROKE);
    }

    public void setPoints(float[] newPoints, int imageWidth, int imageHeight, boolean showRectangle) {
        if (newPoints == null || (newPoints.length != 42 && newPoints.length != 84) || imageWidth <= 0 || imageHeight <= 0) return;
        int newHandCount = newPoints.length / 42;
        float[] expandedPoints = new float[84];
        System.arraycopy(newPoints, 0, expandedPoints, 0, newPoints.length);
        synchronized (lock) {
            long now = SystemClock.uptimeMillis();
            float progress = Math.min(1f, (now - animationStart) / (float) ANIMATION_DURATION_MS);
            if (hasPoints) {
                for (int i = 0; i < 84; i++) {
                    from[i] = from[i] + (target[i] - from[i]) * progress;
                }
            } else {
                System.arraycopy(expandedPoints, 0, from, 0, 84);
                System.arraycopy(expandedPoints, 0, filtered, 0, 84);
                filterInitialized = true;
                hasPoints = true;
            }

            // Ignore tiny coordinate changes (camera/model noise), but follow real movement quickly.
            if (!filterInitialized) {
                System.arraycopy(newPoints, 0, filtered, 0, 84);
                filterInitialized = true;
            } else {
                for (int i = 0; i < 84; i++) {
                    float delta = expandedPoints[i] - filtered[i];
                    float magnitude = Math.abs(delta);
                    if (magnitude < 0.0022f) continue;
                    float alpha = magnitude > 0.025f ? 0.72f : 0.28f;
                    filtered[i] += delta * alpha;
                }
            }
            System.arraycopy(filtered, 0, target, 0, 84);
            handCount = newHandCount;
            if (handCount == 1) rectangleVisible = false;
            sourceWidth = imageWidth;
            sourceHeight = imageHeight;
            rectangleVisible = showRectangle;
            animationStart = now;
        }
        postInvalidateOnAnimation();
    }

    public void clear() {
        synchronized (lock) {
            hasPoints = false;
            handCount = 0;
            filterInitialized = false;
            rectangleVisible = false;
        }
        postInvalidateOnAnimation();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        synchronized (lock) {
            if (!hasPoints || sourceWidth <= 0 || sourceHeight <= 0) return;
            long elapsed = SystemClock.uptimeMillis() - animationStart;
            float progress = Math.min(1f, elapsed / (float) ANIMATION_DURATION_MS);

            float scale = Math.max(getWidth() / (float) sourceWidth,
                                   getHeight() / (float) sourceHeight);
            float offsetX = (getWidth() - sourceWidth * scale) * 0.5f;
            float offsetY = (getHeight() - sourceHeight * scale) * 0.5f;

            // Draw both 21-point hand skeletons.
            for (int hand = 0; hand < handCount; hand++) {
                int base = hand * 42;
                for (int[] link : LINKS) {
                    int a = base + link[0] * 2;
                    int b = base + link[1] * 2;
                    float ax = offsetX + (from[a] + (target[a] - from[a]) * progress) * sourceWidth * scale;
                    float ay = offsetY + (from[a + 1] + (target[a + 1] - from[a + 1]) * progress) * sourceHeight * scale;
                    float bx = offsetX + (from[b] + (target[b] - from[b]) * progress) * sourceWidth * scale;
                    float by = offsetY + (from[b + 1] + (target[b + 1] - from[b + 1]) * progress) * sourceHeight * scale;
                    canvas.drawLine(ax, ay, bx, by, linePaint);
                }
                for (int i = 0; i < 42; i += 2) {
                    float x = offsetX + (from[base + i] + (target[base + i] - from[base + i]) * progress) * sourceWidth * scale;
                    float y = offsetY + (from[base + i + 1] + (target[base + i + 1] - from[base + i + 1]) * progress) * sourceHeight * scale;
                    canvas.drawCircle(x, y, 6.5f, pointPaint);
                }
            }

            // The four corners follow the thumb and index fingertips of both hands.
            if (rectangleVisible && handCount == 2) {
                int[] anchors = {8, 16, 58, 50};
                Path path = new Path();
                for (int i = 0; i < anchors.length; i++) {
                    int index = anchors[i];
                    float x = offsetX + (from[index] + (target[index] - from[index]) * progress) * sourceWidth * scale;
                    float y = offsetY + (from[index + 1] + (target[index + 1] - from[index + 1]) * progress) * sourceHeight * scale;
                    if (i == 0) path.moveTo(x, y);
                    else path.lineTo(x, y);
                }
                path.close();
                canvas.drawPath(path, rectanglePaint);
            }
            if (progress < 1f) postInvalidateOnAnimation();
        }
    }
}
