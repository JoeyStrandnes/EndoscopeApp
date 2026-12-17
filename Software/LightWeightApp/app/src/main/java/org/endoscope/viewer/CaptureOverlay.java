package org.endoscope.viewer;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.text.TextUtils;
import android.text.TextPaint;

final class CaptureOverlay {
    private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint background = new Paint(Paint.ANTI_ALIAS_FLAG);

    CaptureOverlay() {
        textPaint.setColor(Color.WHITE);
        background.setColor(0xDB0A1726);
    }

    void draw(Canvas canvas, int width, int height, String project, String timestamp) {
        float margin = Math.max(4f, Math.min(width, height) * 0.026f);
        textPaint.setTextSize(Math.max(8f, Math.min(width, height) * 0.037f));
        float bottom = height - margin;
        if (!timestamp.isEmpty()) {
            bottom = drawLine(canvas, timestamp, width, margin, bottom);
        }
        if (!project.isEmpty()) {
            drawLine(canvas, project, width, margin, bottom);
        }
    }

    private float drawLine(Canvas canvas, String line, int width, float margin, float bottom) {
        float pad = margin * 0.65f;
        float available = width - 2 * (margin + pad);
        if (available < textPaint.getTextSize()) {
            return bottom;
        }
        String text = TextUtils.ellipsize(line, textPaint, available, TextUtils.TruncateAt.END).toString();
        float top = bottom - (textPaint.descent() - textPaint.ascent()) - 2 * pad;
        if (top < 0f) {
            return bottom;
        }
        float right = margin + 2 * pad + textPaint.measureText(text);
        canvas.drawRoundRect(margin, top, right, bottom, pad, pad, background);
        canvas.drawText(text, margin + pad, bottom - pad - textPaint.descent(), textPaint);
        return top - pad * 0.5f;
    }
}
