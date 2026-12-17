package org.endoscope.viewer;

import android.annotation.TargetApi;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.util.AttributeSet;
import android.view.View;

public final class PreviewView extends View {
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF bounds = new RectF();
    private Bitmap frame;
    private EnhancementShader filter;
    private boolean upscale;

    public PreviewView(Context context, AttributeSet attributes) {
        super(context, attributes);
    }

    void setFrame(Bitmap frame) {
        this.frame = frame;
        updateFilter();
        invalidate();
    }

    void setUpscale(boolean upscale) {
        this.upscale = upscale;
        updateFilter();
        invalidate();
    }

    private void updateFilter() {
        if (Build.VERSION.SDK_INT >= 33 && upscale && frame != null) {
            if (filter == null) {
                filter = new EnhancementShader();
            }
            filter.setFrame(frame);
        } else {
            filter = null;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (frame == null) {
            return;
        }
        float width = frame.getWidth();
        float height = frame.getHeight();
        float scale = Math.min(getWidth() / width, getHeight() / height);
        float left = (getWidth() - width * scale) / 2f;
        float top = (getHeight() - height * scale) / 2f;
        if (Build.VERSION.SDK_INT >= 33 && filter != null
                && canvas.isHardwareAccelerated()) {
            int saved = canvas.save();
            canvas.translate(left, top);
            canvas.scale(scale, scale);
            paint.setShader(filter.shader);
            canvas.drawRect(0f, 0f, width, height, paint);
            paint.setShader(null);
            canvas.restoreToCount(saved);
        } else {
            bounds.set(left, top, left + width * scale, top + height * scale);
            canvas.drawBitmap(frame, null, bounds, paint);
        }
    }

    @TargetApi(33)
    private static final class EnhancementShader {
        // Leave low-contrast texture alone and prevent overshoot at hard edges.
        private final RuntimeShader shader = new RuntimeShader("""
                uniform shader video;
                half4 main(float2 pixel) {
                    half4 center = video.eval(pixel);
                    half3 left = video.eval(pixel - float2(1.0, 0.0)).rgb;
                    half3 right = video.eval(pixel + float2(1.0, 0.0)).rgb;
                    half3 top = video.eval(pixel - float2(0.0, 1.0)).rgb;
                    half3 bottom = video.eval(pixel + float2(0.0, 1.0)).rgb;
                    half3 low = min(center.rgb, min(min(left, right), min(top, bottom)));
                    half3 high = max(center.rgb, max(max(left, right), max(top, bottom)));
                    half3 luma = half3(0.2126, 0.7152, 0.0722);
                    half contrast = dot(high - low, luma);
                    half gain = 0.6 * smoothstep(0.031, 0.125, contrast);
                    half detail = dot(center.rgb - (left + right + top + bottom) * 0.25, luma);
                    half adjustment = clamp(detail * gain, -0.055, 0.055);
                    return half4(clamp(center.rgb + adjustment, low, high), center.a);
                }
                """);

        void setFrame(Bitmap frame) {
            BitmapShader source = new BitmapShader(frame, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            source.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
            shader.setInputShader("video", source);
        }
    }
}
