package org.endoscope.viewer;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;

/** The UI owns capture state; file and encoder operations run on a single worker. */
final class CameraCapture {
    private static final String TAG = "WF150";
    private static final int VIDEO_FPS = 20;
    private static final long FRAME_INTERVAL_NS = 1_000_000_000L / VIDEO_FPS;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "WF150 capture"));

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable stateChanged;
    private final IntConsumer notifyResult;
    private VideoSession video;
    private boolean finishing;
    private boolean savingPhoto;

    CameraCapture(Context context, Runnable stateChanged, IntConsumer notifyResult) {
        this.context = context.getApplicationContext();
        this.stateChanged = stateChanged;
        this.notifyResult = notifyResult;
    }

    boolean recording() {
        return video != null && !finishing;
    }

    boolean finishing() {
        return finishing;
    }

    boolean savingPhoto() {
        return savingPhoto;
    }

    void takePhoto(Bitmap frame, boolean mirror) {
        if (frame == null || savingPhoto) {
            return;
        }
        savingPhoto = true;
        stateChanged.run();
        WORKER.execute(() -> {
            int message = savePhoto(frame, mirror) ? R.string.photo_saved : R.string.photo_failed;
            main.post(() -> {
                savingPhoto = false;
                stateChanged.run();
                notifyResult.accept(message);
            });
        });
    }

    private boolean savePhoto(Bitmap frame, boolean mirror) {
        CaptureFile output = null;
        Bitmap photo = frame;
        try {
            output = CaptureFile.create(context, false);
            if (mirror) {
                Matrix flip = new Matrix();
                flip.setScale(1f, -1f);
                photo = Bitmap.createBitmap(frame, 0, 0, frame.getWidth(), frame.getHeight(), flip, false);
            }
            try (OutputStream stream = output.openPhoto()) {
                if (!photo.compress(Bitmap.CompressFormat.JPEG, 95, stream)) {
                    throw new IOException("Could not encode the photo");
                }
            }
            output.publish();
            return true;
        } catch (IOException | RuntimeException error) {
            Log.w(TAG, "Photo capture failed", error);
            discard(output);
            return false;
        } finally {
            if (photo != frame) {
                photo.recycle();
            }
        }
    }

    void startVideo(Bitmap firstFrame, boolean mirror) {
        if (video != null || firstFrame == null) {
            return;
        }
        VideoSession session = new VideoSession(firstFrame);
        video = session;
        stateChanged.run();
        WORKER.execute(() -> {
            try {
                session.start();
            } catch (IOException | RuntimeException error) {
                Log.w(TAG, "Could not start recording", error);
                finish(session, false);
            }
        });
        offerFrame(firstFrame, mirror);
    }

    void offerFrame(Bitmap frame, boolean mirror) {
        VideoSession session = video;
        long now = SystemClock.elapsedRealtimeNanos();
        if (session == null || finishing || now < session.nextFrame
                || !session.pending.compareAndSet(false, true)) {
            return;
        }
        long due = session.nextFrame + FRAME_INTERVAL_NS;
        session.nextFrame = due <= now ? now + FRAME_INTERVAL_NS : due;
        WORKER.execute(() -> {
            try {
                if (!session.ended) {
                    session.draw(frame, mirror);
                }
            } catch (RuntimeException error) {
                Log.w(TAG, "Could not draw a recording frame", error);
                finish(session, false);
            } finally {
                session.pending.set(false);
            }
        });
    }

    void stopVideo() {
        VideoSession session = video;
        if (session == null || finishing) {
            return;
        }
        finishing = true;
        stateChanged.run();
        WORKER.execute(() -> finish(session, true));
    }

    private void finish(VideoSession session, boolean publish) {
        if (session.ended) {
            return;
        }
        session.ended = true;
        boolean saved = false;
        try {
            if (publish && session.frames > 0) {
                session.recorder.stop();
                session.output.publish();
                saved = true;
            }
        } catch (IOException | RuntimeException error) {
            Log.w(TAG, "Could not finalize recording", error);
        } finally {
            if (session.input != null) {
                session.input.release();
            }
            if (session.recorder != null) {
                session.recorder.release();
            }
            if (!saved) {
                discard(session.output);
            }
        }
        int message = saved ? R.string.video_saved : R.string.video_failed;
        main.post(() -> {
            if (video == session) {
                video = null;
                finishing = false;
                stateChanged.run();
                notifyResult.accept(message);
            }
        });
    }

    private static void discard(CaptureFile file) {
        if (file != null) {
            try {
                file.discard();
            } catch (RuntimeException error) {
                Log.w(TAG, "Could not remove incomplete capture", error);
            }
        }
    }

    private final class VideoSession {
        final AtomicBoolean pending = new AtomicBoolean();
        final int width;
        final int height;
        final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        final RectF bounds = new RectF();
        long nextFrame;
        int frames;
        boolean ended;
        MediaRecorder recorder;
        CaptureFile output;
        Surface input;

        VideoSession(Bitmap firstFrame) {
            int frameWidth = firstFrame.getWidth();
            int frameHeight = firstFrame.getHeight();
            float scale = Math.min(1f, Math.min(1280f / Math.max(frameWidth, frameHeight),
                    720f / Math.min(frameWidth, frameHeight)));
            width = Math.max(16, ((int) (frameWidth * scale) / 2) * 2);
            height = Math.max(16, ((int) (frameHeight * scale) / 2) * 2);
        }

        @SuppressWarnings("deprecation") // The Context constructor was added in Android 12.
        void start() throws IOException {
            output = CaptureFile.create(context, true);
            recorder = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(context) : new MediaRecorder();
            recorder.setOnErrorListener((ignored, what, extra) -> WORKER.execute(() -> {
                Log.w(TAG, "Recording encoder error " + what + "/" + extra);
                finish(this, false);
            }));
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            recorder.setVideoSize(width, height);
            recorder.setVideoFrameRate(VIDEO_FPS);
            recorder.setVideoEncodingBitRate(4_000_000);
            output.prepareVideo(recorder);
            input = recorder.getSurface();
            recorder.start();
        }

        void draw(Bitmap frame, boolean mirror) {
            Canvas canvas = input.lockHardwareCanvas();
            try {
                canvas.drawColor(Color.BLACK);
                if (mirror) {
                    canvas.scale(1f, -1f, width / 2f, height / 2f);
                }
                float scale = Math.min((float) width / frame.getWidth(),
                        (float) height / frame.getHeight());
                float left = (width - frame.getWidth() * scale) / 2f;
                float top = (height - frame.getHeight() * scale) / 2f;
                bounds.set(left, top, width - left, height - top);
                canvas.drawBitmap(frame, null, bounds, paint);
            } finally {
                input.unlockCanvasAndPost(canvas);
            }
            frames++;
        }
    }
}
