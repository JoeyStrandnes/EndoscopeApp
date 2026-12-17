package org.endoscope.viewer;

import android.annotation.SuppressLint;
import android.content.Context;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

final class CaptureLocation {
    private static final long MAX_AGE_NS = TimeUnit.SECONDS.toNanos(60);
    private final LocationManager manager;
    private final Map<String, Location> fixes = new HashMap<>();
    private final Runnable onChange;
    private boolean listening;
    private final LocationListener listener = new LocationListener() {
        @Override
        public void onLocationChanged(Location location) {
            if (listening) {
                fixes.put(location.getProvider(), location);
                onChange.run();
            }
        }

        @Override
        public void onProviderDisabled(String provider) {
            fixes.remove(provider);
            onChange.run();
        }

        @Override
        public void onProviderEnabled(String provider) {
            onChange.run();
        }

        @Override
        @SuppressWarnings("deprecation") // Required by LocationListener on Android 8 and 9.
        public void onStatusChanged(String provider, int status, Bundle extras) {}
    };

    CaptureLocation(Context context, Runnable onChange) {
        manager = context.getSystemService(LocationManager.class);
        this.onChange = onChange;
    }

    void start() {
        if (manager == null || listening) {
            return;
        }
        listenTo(LocationManager.GPS_PROVIDER);
        listenTo(LocationManager.NETWORK_PROVIDER);
        if (Build.VERSION.SDK_INT >= 31) {
            listenTo(LocationManager.FUSED_PROVIDER);
        }
        onChange.run();
    }

    @SuppressLint("MissingPermission") // The activity checks precise location and the opt-in.
    private void listenTo(String provider) {
        if (!manager.getAllProviders().contains(provider)) {
            return;
        }
        try {
            manager.requestLocationUpdates(provider, 2_000, 0, listener, Looper.getMainLooper());
            listening = true;
            if (manager.isProviderEnabled(provider)) {
                Location cached = manager.getLastKnownLocation(provider);
                if (cached != null) {
                    fixes.put(provider, cached);
                }
            }
        } catch (IllegalArgumentException | SecurityException error) {
            Log.d("WF150", "Location provider unavailable: " + provider, error);
        }
    }

    void stop() {
        if (listening) {
            listening = false;
            manager.removeUpdates(listener);
        }
        fixes.clear();
    }

    boolean enabled() {
        if (manager == null) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= 28) {
            return manager.isLocationEnabled();
        }
        return manager.isProviderEnabled(LocationManager.GPS_PROVIDER)
                || manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
    }

    Location snapshot() {
        if (!enabled()) {
            return null;
        }
        long now = SystemClock.elapsedRealtimeNanos();
        double bestScore = Double.POSITIVE_INFINITY;
        Location best = null;
        for (Location fix : fixes.values()) {
            long age = now - fix.getElapsedRealtimeNanos();
            if (age < 0 || age > MAX_AGE_NS) {
                continue;
            }
            // Prefer a precise fix while allowing a newer fix to win as the phone moves.
            double accuracy = fix.hasAccuracy() ? fix.getAccuracy() : 1_000.0;
            double score = accuracy + 3.0 * age / TimeUnit.SECONDS.toNanos(1);
            if (score < bestScore) {
                bestScore = score;
                best = fix;
            }
        }
        return best == null ? null : new Location(best);
    }
}
