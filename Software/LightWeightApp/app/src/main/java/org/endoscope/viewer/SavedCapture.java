package org.endoscope.viewer;

import android.annotation.SuppressLint;
import android.content.ContentResolver;
import android.content.Context;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A published file created by this viewer, with no imported or picker-granted media URI. */
record SavedCapture(Uri uri, String name, String mime) {
    private static final Pattern MP4_LOCATION = Pattern.compile(
            "([+-]\\d+(?:\\.\\d+)?)([+-]\\d+(?:\\.\\d+)?)(?:[+-]\\d+(?:\\.\\d+)?)?/?");

    String readLocation(Context context) throws IOException {
        if ("image/jpeg".equals(mime)) {
            return readJpegLocation(context);
        }
        String metadata = readMp4Location(context);
        Matcher point = MP4_LOCATION.matcher(metadata == null ? "" : metadata);
        return point.matches() ? coordinates(Double.parseDouble(point.group(1)),
                Double.parseDouble(point.group(2))) : null;
    }

    @SuppressLint("ExifInterface") // The viewer uses Android's EXIF reader for its own JPEGs.
    private String readJpegLocation(Context context) throws IOException {
        try (InputStream input = openOriginal(context.getContentResolver(), uri)) {
            ExifInterface exif = new ExifInterface(input);
            float[] point = new float[2];
            return exif.getLatLong(point) ? coordinates(point[0], point[1]) : null;
        }
    }

    private String readMp4Location(Context context) throws IOException {
        try {
            return readVideoMetadata(context, originalUri(uri));
        } catch (IllegalArgumentException error) {
            // Some document providers expose a pipe, but the MP4 reader needs a seekable input.
            File local = File.createTempFile("wf150_details_", ".mp4", context.getCacheDir());
            try {
                try (InputStream source = openOriginal(context.getContentResolver(), uri);
                     OutputStream target = new FileOutputStream(local)) {
                    CaptureFile.copy(source, target);
                }
                return readVideoMetadata(context, Uri.fromFile(local));
            } finally {
                if (!local.delete()) {
                    Log.w("WF150", "Could not remove temporary video details file");
                }
            }
        }
    }

    private static String readVideoMetadata(Context context, Uri source) throws IOException {
        MediaMetadataRetriever media = new MediaMetadataRetriever();
        try {
            media.setDataSource(context, source);
            return media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION);
        } finally {
            media.release();
        }
    }

    static void exportOriginal(Context context, Uri original, Uri destination) throws IOException {
        if (original.equals(destination)) {
            throw new IOException("The destination is the original capture");
        }
        ContentResolver resolver = context.getContentResolver();
        try (InputStream source = openOriginal(resolver, original);
             OutputStream target = resolver.openOutputStream(destination, "wt")) {
            if (target == null) {
                throw new IOException("Could not open the copy destination");
            }
            CaptureFile.copy(source, target);
        } catch (IOException | RuntimeException error) {
            CaptureFile.removeDocument(resolver, destination);
            throw error;
        }
    }

    private static InputStream openOriginal(ContentResolver resolver, Uri uri) throws IOException {
        InputStream input = resolver.openInputStream(originalUri(uri));
        if (input == null) {
            throw new IOException("Could not open the saved capture");
        }
        return input;
    }

    private static Uri originalUri(Uri uri) {
        if (Build.VERSION.SDK_INT >= 29 && MediaStore.AUTHORITY.equals(uri.getAuthority())) {
            return MediaStore.setRequireOriginal(uri);
        }
        return uri;
    }

    private static String coordinates(double latitude, double longitude) {
        if (!Double.isFinite(latitude) || !Double.isFinite(longitude)
                || Math.abs(latitude) > 90 || Math.abs(longitude) > 180) {
            return null;
        }
        return String.format(Locale.ROOT, "%.6f, %.6f", latitude, longitude);
    }
}
