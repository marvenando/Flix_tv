package pk.cinejoy.tv;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

public class CursorOverlayView extends View {
    private float cursorX = 320f;
    private float cursorY = 240f;
    private boolean cursorVisible = false;
    private boolean clicking = false;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arrowPath = new Path();
    private final float density;

    public CursorOverlayView(Context context) {
        super(context);
        this.density = context.getResources().getDisplayMetrics().density;

        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(Color.WHITE);

        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setColor(Color.BLACK);
        strokePaint.setStrokeWidth(2.2f * density);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);

        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setColor(Color.parseColor("#95FF50"));
        ringPaint.setStrokeWidth(2.5f * density);

        setClickable(false);
        setFocusable(false);
    }

    public boolean isCursorVisible() {
        return cursorVisible;
    }

    public void setCursorVisible(boolean visible) {
        this.cursorVisible = visible;
        if (visible && getWidth() > 0 && getHeight() > 0) {
            cursorX = getWidth() / 2f;
            cursorY = getHeight() / 2f;
        }
        invalidate();
    }

    public float getCursorX() {
        return cursorX;
    }

    public float getCursorY() {
        return cursorY;
    }

    public void moveBy(float dx, float dy) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        cursorX = Math.max(4f, Math.min(w - 4f, cursorX + dx));
        cursorY = Math.max(4f, Math.min(h - 4f, cursorY + dy));
        invalidate();
    }

    public void flashClick() {
        clicking = true;
        invalidate();
        postDelayed(new Runnable() {
            @Override
            public void run() {
                clicking = false;
                invalidate();
            }
        }, 160);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!cursorVisible) return;

        float s = 18f * density;
        if (clicking) {
            canvas.drawCircle(cursorX, cursorY, 14f * density, ringPaint);
        }

        arrowPath.reset();
        arrowPath.moveTo(cursorX, cursorY);
        arrowPath.lineTo(cursorX, cursorY + s);
        arrowPath.lineTo(cursorX + s * 0.28f, cursorY + s * 0.72f);
        arrowPath.lineTo(cursorX + s * 0.50f, cursorY + s * 1.12f);
        arrowPath.lineTo(cursorX + s * 0.66f, cursorY + s * 1.04f);
        arrowPath.lineTo(cursorX + s * 0.44f, cursorY + s * 0.65f);
        arrowPath.lineTo(cursorX + s * 0.78f, cursorY + s * 0.65f);
        arrowPath.close();

        canvas.drawPath(arrowPath, fillPaint);
        canvas.drawPath(arrowPath, strokePaint);
    }
}
