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
    private static final float MAX_UPSCALE = 1.5f;

    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF bounds = new RectF();
    private Bitmap frame;
    private UpscaleShader filter;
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
                filter = new UpscaleShader();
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
            paint.setShader(filter.atScale(Math.max(1f, Math.min(scale, MAX_UPSCALE))));
            canvas.drawRect(0f, 0f, width, height, paint);
            paint.setShader(null);
            canvas.restoreToCount(saved);
        } else {
            bounds.set(left, top, left + width * scale, top + height * scale);
            canvas.drawBitmap(frame, null, bounds, paint);
        }
    }

    @TargetApi(33)
    private static final class UpscaleShader {
        // Sharpen local luminance while keeping color shifts and halos bounded.
        private final RuntimeShader shader = new RuntimeShader("""
                uniform shader video;
                uniform float stretch;

                half4 main(float2 pixel) {
                    float2 texel = pixel - 0.5;
                    float2 blend = clamp((fract(texel) - 0.5) * stretch + 0.5, 0.0, 1.0);
                    float2 at = floor(texel) + 0.5 + blend;
                    half4 center = video.eval(at);
                    half3 neighbors = (video.eval(at + float2(1.25, 0.0)).rgb
                        + video.eval(at - float2(1.25, 0.0)).rgb
                        + video.eval(at + float2(0.0, 1.25)).rgb
                        + video.eval(at - float2(0.0, 1.25)).rgb) * 0.25;
                    half detail = dot(center.rgb - neighbors, half3(0.2126, 0.7152, 0.0722));
                    half adjustment = clamp(detail * 1.25, -0.22, 0.22);
                    return half4(clamp(center.rgb + adjustment, 0.0, 1.0), center.a);
                }
                """);

        void setFrame(Bitmap frame) {
            BitmapShader source = new BitmapShader(frame, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            source.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
            shader.setInputShader("video", source);
        }

        Shader atScale(float scale) {
            shader.setFloatUniform("stretch", scale);
            return shader;
        }
    }
}
