package org.endoscope.viewer;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.location.Location;
import android.media.ExifInterface;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

/** The UI owns capture state; file and encoder operations run on a single worker. */
final class CameraCapture {
    record PhotoOptions(boolean mirror, Uri folder, String project, boolean timestamp,
                        boolean geotag, Location location, long capturedAt) {}

    record VideoOptions(Uri folder, String project, boolean audio, boolean geotag, Location location) {}

    private static final String TAG = "WF150";
    private static final int VIDEO_FPS = 20;
    private static final long FRAME_INTERVAL_NS = 1_000_000_000L / VIDEO_FPS;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "WF150 capture"));

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable stateChanged;
    private final BiConsumer<Integer, SavedCapture> notifyResult;
    private VideoSession video;
    private boolean finishing;
    private boolean savingPhoto;

    CameraCapture(Context context, Runnable stateChanged, BiConsumer<Integer, SavedCapture> notifyResult) {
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

    void takePhoto(Bitmap frame, PhotoOptions options) {
        if (frame == null || savingPhoto) {
            return;
        }
        savingPhoto = true;
        stateChanged.run();
        WORKER.execute(() -> {
            SavedCapture saved = savePhoto(frame, options);
            int message = resultMessage(saved, options.geotag(), options.location(),
                    R.string.photo_failed, R.string.photo_saved, R.string.photo_saved_with_location,
                    R.string.photo_saved_without_location);
            main.post(() -> {
                savingPhoto = false;
                stateChanged.run();
                notifyResult.accept(message, saved);
            });
        });
    }

    @SuppressLint("ExifInterface") // The platform can write these JPEG GPS tags on API 26+.
    private SavedCapture savePhoto(Bitmap frame, PhotoOptions options) {
        CaptureFile output = null;
        File tagged = null;
        Bitmap photo = frame;
        try {
            if (options.mirror()) {
                Matrix flip = new Matrix();
                flip.setScale(1f, -1f);
                photo = Bitmap.createBitmap(frame, 0, 0, frame.getWidth(), frame.getHeight(), flip, false);
            }
            if (options.timestamp() || !options.project().isEmpty()) {
                if (photo == frame || !photo.isMutable()) {
                    Bitmap mutable = photo.copy(Bitmap.Config.ARGB_8888, true);
                    if (photo != frame) {
                        photo.recycle();
                    }
                    photo = mutable;
                }
                String timestamp = options.timestamp()
                        ? new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
                            .format(new Date(options.capturedAt())) : "";
                new CaptureOverlay().draw(new Canvas(photo), photo.getWidth(), photo.getHeight(),
                        options.project(), timestamp);
            }
            if (options.location() != null) {
                tagged = File.createTempFile("wf150_photo_", ".jpg", context.getCacheDir());
                try (OutputStream stream = new FileOutputStream(tagged)) {
                    writeJpeg(photo, stream);
                }
                ExifInterface exif = new ExifInterface(tagged.getAbsolutePath());
                double latitude = options.location().getLatitude();
                double longitude = options.location().getLongitude();
                exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE, gpsCoordinate(latitude));
                exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, latitude < 0 ? "S" : "N");
                exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE, gpsCoordinate(longitude));
                exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, longitude < 0 ? "W" : "E");
                exif.saveAttributes();
            }
            output = CaptureFile.create(context, false, options.folder(), options.capturedAt());
            try (OutputStream stream = output.openPhoto()) {
                if (tagged != null) {
                    try (FileInputStream source = new FileInputStream(tagged)) {
                        CaptureFile.copy(source, stream);
                    }
                } else {
                    writeJpeg(photo, stream);
                }
            }
            return output.publish();
        } catch (IOException | RuntimeException error) {
            Log.w(TAG, "Photo capture failed", error);
            discard(output);
            return null;
        } finally {
            if (photo != null && photo != frame) {
                photo.recycle();
            }
            if (tagged != null && !tagged.delete()) {
                Log.w(TAG, "Could not remove temporary photo");
            }
        }
    }

    private static void writeJpeg(Bitmap photo, OutputStream stream) throws IOException {
        if (!photo.compress(Bitmap.CompressFormat.JPEG, 95, stream)) {
            throw new IOException("Could not encode the photo");
        }
    }

    private static String gpsCoordinate(double coordinate) {
        long microseconds = Math.round(Math.abs(coordinate) * 3_600_000_000L);
        return (microseconds / 3_600_000_000L) + "/1,"
                + ((microseconds / 60_000_000L) % 60) + "/1,"
                + (microseconds % 60_000_000L) + "/1000000";
    }

    void startVideo(Bitmap firstFrame, boolean mirror, VideoOptions options) {
        if (video != null || firstFrame == null) {
            return;
        }
        VideoSession session = new VideoSession(firstFrame, options);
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
        SavedCapture saved = null;
        try {
            if (publish && session.frames > 0) {
                session.recorder.stop();
                saved = session.output.publish();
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
            if (saved == null) {
                discard(session.output);
            }
        }
        SavedCapture published = saved;
        int message = resultMessage(published, session.options.geotag(), session.options.location(),
                R.string.video_failed, R.string.video_saved, R.string.video_saved_with_location,
                R.string.video_saved_without_location);
        main.post(() -> {
            if (video == session) {
                video = null;
                finishing = false;
                stateChanged.run();
                notifyResult.accept(message, published);
            }
        });
    }

    private static int resultMessage(SavedCapture saved, boolean geotag, Location location,
                                     int failed, int plain, int withLocation, int withoutLocation) {
        if (saved == null) {
            return failed;
        }
        if (!geotag) {
            return plain;
        }
        return location != null ? withLocation : withoutLocation;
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
        final VideoOptions options;
        final long capturedAt = System.currentTimeMillis();
        final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        final RectF bounds = new RectF();
        final CaptureOverlay overlay = new CaptureOverlay();
        long nextFrame;
        int frames;
        boolean ended;
        MediaRecorder recorder;
        CaptureFile output;
        Surface input;

        VideoSession(Bitmap firstFrame, VideoOptions options) {
            this.options = options;
            int frameWidth = firstFrame.getWidth();
            int frameHeight = firstFrame.getHeight();
            float scale = Math.min(1f, Math.min(1280f / Math.max(frameWidth, frameHeight),
                    720f / Math.min(frameWidth, frameHeight)));
            width = Math.max(16, ((int) (frameWidth * scale) / 2) * 2);
            height = Math.max(16, ((int) (frameHeight * scale) / 2) * 2);
        }

        @SuppressWarnings("deprecation") // The Context constructor was added in Android 12.
        void start() throws IOException {
            output = CaptureFile.create(context, true, options.folder(), capturedAt);
            recorder = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(context) : new MediaRecorder();
            recorder.setOnErrorListener((ignored, what, extra) -> WORKER.execute(() -> {
                Log.w(TAG, "Recording encoder error " + what + "/" + extra);
                finish(this, false);
            }));
            if (options.audio()) {
                recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            }
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            recorder.setVideoSize(width, height);
            recorder.setVideoFrameRate(VIDEO_FPS);
            recorder.setVideoEncodingBitRate(4_000_000);
            if (options.audio()) {
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                recorder.setAudioChannels(1);
                recorder.setAudioSamplingRate(44_100);
                recorder.setAudioEncodingBitRate(96_000);
            }
            Location location = options.location();
            if (location != null) {
                recorder.setLocation((float) location.getLatitude(), (float) location.getLongitude());
            }
            output.prepareVideo(recorder);
            input = recorder.getSurface();
            recorder.start();
        }

        void draw(Bitmap frame, boolean mirror) {
            Canvas canvas = input.lockHardwareCanvas();
            try {
                canvas.drawColor(Color.BLACK);
                int saved = canvas.save();
                if (mirror) {
                    canvas.scale(1f, -1f, width / 2f, height / 2f);
                }
                float scale = Math.min((float) width / frame.getWidth(),
                        (float) height / frame.getHeight());
                float left = (width - frame.getWidth() * scale) / 2f;
                float top = (height - frame.getHeight() * scale) / 2f;
                bounds.set(left, top, width - left, height - top);
                canvas.drawBitmap(frame, null, bounds, paint);
                canvas.restoreToCount(saved);
                if (!options.project().isEmpty()) {
                    overlay.draw(canvas, width, height, options.project(), "");
                }
            } finally {
                input.unlockCanvasAndPost(canvas);
            }
            frames++;
        }
    }
}
