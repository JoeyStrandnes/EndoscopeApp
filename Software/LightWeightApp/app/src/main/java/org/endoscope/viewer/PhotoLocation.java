package org.endoscope.viewer;

import android.annotation.SuppressLint;
import android.content.Context;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.util.concurrent.TimeUnit;

final class PhotoLocation {
    private static final long MAX_AGE_NS = TimeUnit.SECONDS.toNanos(30);
    private final LocationManager manager;
    private Location fix;
    private boolean listening;
    private final LocationListener listener = new LocationListener() {
        @Override
        public void onLocationChanged(Location location) {
            if (listening) {
                fix = location;
            }
        }

        @Override
        public void onProviderDisabled(String provider) {
            fix = null;
        }

        @Override
        public void onProviderEnabled(String provider) {}

        @Override
        @SuppressWarnings("deprecation") // Required by LocationListener on Android 8 and 9.
        public void onStatusChanged(String provider, int status, Bundle extras) {}
    };

    PhotoLocation(Context context) {
        manager = context.getSystemService(LocationManager.class);
    }

    @SuppressLint("MissingPermission") // The activity checks precise location and the opt-in.
    void start() {
        if (manager == null || listening) {
            return;
        }
        try {
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2_000, 0,
                    listener, Looper.getMainLooper());
            listening = true;
            if (manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                fix = manager.getLastKnownLocation(LocationManager.GPS_PROVIDER);
            }
        } catch (IllegalArgumentException | SecurityException error) {
            Log.d("WF150", "Phone GPS is unavailable", error);
        }
    }

    void stop() {
        if (listening) {
            listening = false;
            manager.removeUpdates(listener);
        }
        fix = null;
    }

    Location snapshot() {
        if (fix == null) {
            return null;
        }
        long age = SystemClock.elapsedRealtimeNanos() - fix.getElapsedRealtimeNanos();
        return age >= 0 && age <= MAX_AGE_NS ? new Location(fix) : null;
    }
}
