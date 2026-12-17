package org.endoscope.viewer;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaRecorder;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

final class CaptureFile {
    private final Context context;
    private final String mime;
    private final Uri uri;
    private final File file;

    @SuppressWarnings("deprecation") // Android 8 and 9 use the public DCIM directory.
    static CaptureFile create(Context context, boolean video) throws IOException {
        String mime = video ? "video/mp4" : "image/jpeg";
        String extension = video ? ".mp4" : ".jpg";
        String time = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.ROOT).format(new Date());
        String name = "WF150_" + time + extension;
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DCIM + "/WF150");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri collection = video ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            Uri uri = context.getContentResolver().insert(collection, values);
            if (uri == null) {
                throw new IOException("Could not create a gallery entry");
            }
            return new CaptureFile(context, mime, uri, null);
        }
        File directory = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
                "WF150");
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Could not create the WF150 media directory");
        }
        File file = File.createTempFile("WF150_" + time + "_", extension, directory);
        return new CaptureFile(context, mime, null, file);
    }

    private CaptureFile(Context context, String mime, Uri uri, File file) {
        this.context = context;
        this.mime = mime;
        this.uri = uri;
        this.file = file;
    }

    OutputStream openPhoto() throws IOException {
        OutputStream stream = uri == null ? new FileOutputStream(file)
                : context.getContentResolver().openOutputStream(uri);
        if (stream == null) {
            throw new IOException("Could not open the gallery entry");
        }
        return stream;
    }

    void prepareVideo(MediaRecorder recorder) throws IOException {
        if (uri == null) {
            recorder.setOutputFile(file.getAbsolutePath());
            recorder.prepare();
        } else {
            try (ParcelFileDescriptor descriptor = context.getContentResolver().openFileDescriptor(uri, "w")) {
                if (descriptor == null) {
                    throw new IOException("Could not open the gallery entry");
                }
                recorder.setOutputFile(descriptor.getFileDescriptor());
                recorder.prepare();
            }
        }
    }

    void publish() throws IOException {
        if (uri != null && Build.VERSION.SDK_INT >= 29) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.IS_PENDING, 0);
            ContentResolver resolver = context.getContentResolver();
            if (resolver.update(uri, values, null, null) != 1) {
                throw new IOException("Could not publish the gallery entry");
            }
        } else if (file != null) {
            MediaScannerConnection.scanFile(context, new String[]{file.getAbsolutePath()},
                    new String[]{mime}, null);
        }
    }

    void discard() {
        if (uri != null) {
            context.getContentResolver().delete(uri, null, null);
        } else if (file != null && file.exists() && !file.delete()) {
            Log.w("WF150", "Could not remove incomplete capture");
        }
    }
}
