package org.endoscope.viewer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

public final class BatteryView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Wf150DeviceInfo.Battery battery;

    public BatteryView(Context context, AttributeSet attributes) {
        super(context, attributes);
    }

    void show(Wf150DeviceInfo.Battery value, boolean connected) {
        battery = value;
        setVisibility(connected ? VISIBLE : GONE);
        setContentDescription(value == null ? getContext().getString(R.string.battery_unavailable)
                : getContext().getString(value.charging()
                    ? R.string.battery_charging : R.string.battery_level, value.millivolts()));
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.save();
        canvas.scale(getWidth() / 24f, getHeight() / 18f);
        paint.setColor(getContext().getColor(R.color.text_secondary));
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.3f);
        canvas.drawRoundRect(1, 4, 20, 14, 2, 2, paint);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawRoundRect(21, 7, 23, 11, 0.8f, 0.8f, paint);
        if (battery != null) {
            if (battery.charging()) {
                paint.setColor(getContext().getColor(R.color.aqua));
                paint.setStrokeWidth(1.8f);
                canvas.drawLine(13, 5.5f, 8, 9.5f, paint);
                canvas.drawLine(8, 9.5f, 12, 9.5f, paint);
                canvas.drawLine(12, 9.5f, 9, 12.5f, paint);
            } else {
                int bars = battery.bars();
                paint.setColor(getContext().getColor(bars <= 1 ? R.color.recording_red : R.color.aqua));
                canvas.drawRoundRect(3, 6, 3 + Math.max(2f, bars * 3.75f), 12, 1, 1, paint);
            }
        } else {
            canvas.drawCircle(10.5f, 9, 1.2f, paint);
        }
        canvas.restore();
    }
}
