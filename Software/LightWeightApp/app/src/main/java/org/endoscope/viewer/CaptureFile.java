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
import android.provider.DocumentsContract;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

final class CaptureFile {
    private final Context context;
    private final String mime;
    private final Uri uri;
    private final File file;
    private final Uri folder;
    private final String name;

    @SuppressWarnings("deprecation") // Android 8 and 9 use the public DCIM directory.
    static CaptureFile create(Context context, boolean video, Uri folder, long capturedAt)
            throws IOException {
        String mime = video ? "video/mp4" : "image/jpeg";
        String extension = video ? ".mp4" : ".jpg";
        String time = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.ROOT).format(new Date(capturedAt));
        String name = "WF150_" + time + extension;
        if (folder != null) {
            // A DocumentsProvider may return a pipe. Record locally so the MP4 muxer can seek.
            File stagedVideo = video ? File.createTempFile("wf150_video_", ".mp4", context.getCacheDir()) : null;
            if (video) {
                return new CaptureFile(context, mime, null, stagedVideo, folder, name);
            }
            Uri document = createDocument(context.getContentResolver(), folder, mime, name);
            return new CaptureFile(context, mime, document, null, folder, name);
        }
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
            return new CaptureFile(context, mime, uri, null, null, name);
        }
        File directory = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
                "WF150");
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Could not create the WF150 media directory");
        }
        File file = File.createTempFile("WF150_" + time + "_", extension, directory);
        return new CaptureFile(context, mime, null, file, null, name);
    }

    private CaptureFile(Context context, String mime, Uri uri, File file, Uri folder, String name) {
        this.context = context;
        this.mime = mime;
        this.uri = uri;
        this.file = file;
        this.folder = folder;
        this.name = name;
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

    SavedCapture publish() throws IOException {
        if (folder != null) {
            Uri document = file == null ? uri : publishToFolder();
            return new SavedCapture(document, name, mime);
        } else if (uri != null && Build.VERSION.SDK_INT >= 29) {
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
        return uri == null ? new SavedCapture(Uri.fromFile(file), file.getName(), mime)
                : new SavedCapture(uri, name, mime);
    }

    void discard() {
        if (uri != null && folder != null) {
            removeDocument(context.getContentResolver(), uri);
        } else if (uri != null) {
            context.getContentResolver().delete(uri, null, null);
        }
        removeFile();
    }

    private Uri publishToFolder() throws IOException {
        ContentResolver resolver = context.getContentResolver();
        Uri destination = createDocument(resolver, folder, mime, name);
        try (FileInputStream source = new FileInputStream(file);
             OutputStream target = resolver.openOutputStream(destination)) {
            if (target == null) {
                throw new IOException("Could not open the chosen folder's file");
            }
            copy(source, target);
        } catch (IOException | RuntimeException error) {
            removeDocument(resolver, destination);
            throw error;
        }
        removeFile();
        return destination;
    }

    static void copy(InputStream source, OutputStream target) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        int read;
        while ((read = source.read(buffer)) != -1) {
            target.write(buffer, 0, read);
        }
    }

    private static Uri createDocument(ContentResolver resolver, Uri folder, String mime, String name)
            throws IOException {
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder));
        Uri document = DocumentsContract.createDocument(resolver, parent, mime, name);
        if (document == null) {
            throw new IOException("Could not create a file in the chosen folder");
        }
        return document;
    }

    static void removeDocument(ContentResolver resolver, Uri document) {
        try {
            if (!DocumentsContract.deleteDocument(resolver, document)) {
                Log.w("WF150", "Could not remove incomplete capture");
            }
        } catch (IOException | RuntimeException error) {
            Log.w("WF150", "Could not remove incomplete capture", error);
        }
    }

    private void removeFile() {
        if (file != null && file.exists() && !file.delete()) {
            Log.w("WF150", "Could not remove incomplete capture");
        }
    }
}
