package com.handgesturelab;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PointF;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

public class HandOverlay extends View {
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pointPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private List<PointF> points = new ArrayList<>();
    private static final int[][] LINKS = {
        {0,1},{1,2},{2,3},{3,4},{0,5},{5,6},{6,7},{7,8},
        {5,9},{9,10},{10,11},{11,12},{9,13},{13,14},{14,15},{15,16},
        {13,17},{17,18},{18,19},{19,20},{0,17}
    };

    public HandOverlay(Context context) {
        super(context);
        linePaint.setColor(0xFF00E5FF);
        linePaint.setStrokeWidth(5f);
        linePaint.setStyle(Paint.Style.STROKE);
        pointPaint.setColor(0xFFFFD740);
        pointPaint.setStyle(Paint.Style.FILL);
    }

    public void setPoints(List<PointF> newPoints) {
        points = new ArrayList<>(newPoints);
        postInvalidate();
    }

    public void clear() {
        points.clear();
        postInvalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (points.size() != 21) return;
        float sx = getWidth(), sy = getHeight();
        for (int[] link : LINKS) {
            PointF a = points.get(link[0]);
            PointF b = points.get(link[1]);
            canvas.drawLine(a.x * sx, a.y * sy, b.x * sx, b.y * sy, linePaint);
        }
        for (PointF p : points) canvas.drawCircle(p.x * sx, p.y * sy, 8f, pointPaint);
    }
}
