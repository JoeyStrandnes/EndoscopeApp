package org.endoscope.viewer;

import android.Manifest;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Insets;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.MacAddress;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Size;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

public final class MainActivity extends Activity {
    private static final long MAX_RETRY_MS = 8_000;
    private static final int WIFI_PERMISSION_REQUEST = 1;
    private static final int SCAN_PERMISSION_REQUEST = 2;
    private static final int CAPTURE_PERMISSION_REQUEST = 3;
    private static final int WIFI_REQUEST_TIMEOUT_MS = 30_000;
    private static final String VERTICAL_MIRROR = "vertical_mirror";
    private static final String UPSCALE_PREVIEW = "upscale_preview";
    private static final String DOUBLE_PRESS_RECORDS = "double_press_records";
    private static final long DOUBLE_PRESS_WINDOW_MS = 650;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<Network> cameraNetworks = new LinkedHashSet<>();
    private final Runnable retry = this::connect;
    private final Runnable pendingCameraPhoto = this::savePendingCameraPhoto;
    private final Runnable releaseWifi = this::stopWifi;
    private final Runnable rejoin = () -> resetWifi(false);
    private ConnectivityManager connectivity;
    private ConnectivityManager.NetworkCallback wifiCallback;
    private SavedCamera savedCamera;
    private SharedPreferences viewerSettings;
    private AlertDialog networkPicker;
    private boolean mirrorVertical;
    private boolean upscalePreview;
    private boolean doublePressRecords;
    private boolean started;
    private boolean manualWifi;
    private boolean savedRequest;
    private boolean savedRequestFailed;
    private boolean wifiPermissionPending;
    private boolean capturePermissionPending;
    private Network cameraNetwork;
    private Wf150Stream stream;
    private Wf150Buttons cameraButtons;
    private CameraCapture capture;
    private Bitmap latestFrame;
    private Bitmap cameraPhotoFrame;
    private boolean cameraPhotoMirror;
    private long cameraPhotoDeadline;
    private Button photoButton;
    private Button videoButton;
    private boolean preferTcp;
    private boolean receivedFrame;
    private long retryDelayMs = 1_000;
    private PreviewView preview;
    private TextView status;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_main);
        View screen = findViewById(R.id.screen);
        if (Build.VERSION.SDK_INT >= 30) {
            screen.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return insets;
            });
        }
        connectivity = getSystemService(ConnectivityManager.class);
        savedCamera = new SavedCamera(this);
        if (state != null) {
            manualWifi = state.getBoolean("manual_wifi");
            wifiPermissionPending = state.getBoolean("wifi_permission_pending");
        }
        preview = findViewById(R.id.preview);
        status = findViewById(R.id.status);
        photoButton = findViewById(R.id.take_photo);
        videoButton = findViewById(R.id.record_video);
        capture = new CameraCapture(this, this::updateCaptureButtons, message -> {
            if (started && !isDestroyed()) {
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
            }
        });
        photoButton.setOnClickListener(view -> takePhoto());
        videoButton.setOnClickListener(view -> toggleVideo());
        viewerSettings = getPreferences(MODE_PRIVATE);
        mirrorVertical = viewerSettings.getBoolean(VERTICAL_MIRROR, false);
        upscalePreview = viewerSettings.getBoolean(UPSCALE_PREVIEW, false);
        doublePressRecords = viewerSettings.getBoolean(DOUBLE_PRESS_RECORDS, true);
        applyMirroring();
        applyUpscaling();
        if (Build.VERSION.SDK_INT < 33) {
            preview.addOnLayoutChangeListener((view, left, top, right, bottom,
                                               oldLeft, oldTop, oldRight, oldBottom) -> adjustSoftwareUpscale());
        }
        View addSensor = findViewById(R.id.add_sensor);
        addSensor.setVisibility(Build.VERSION.SDK_INT >= 29 ? View.VISIBLE : View.GONE);
        addSensor.setOnClickListener(view -> openNetworkPicker());
        findViewById(R.id.settings).setOnClickListener(this::showSettings);
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("manual_wifi", manualWifi);
        state.putBoolean("wifi_permission_pending", wifiPermissionPending);
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        main.removeCallbacks(releaseWifi);
        if (wifiCallback == null && !savedRequestFailed) {
            startWifi(false);
        } else if (cameraNetwork != null) {
            restart();
        }
    }

    @Override
    protected void onStop() {
        started = false;
        if (networkPicker != null) {
            networkPicker.dismiss();
            networkPicker = null;
        }
        if (savedRequest && cameraNetwork == null) {
            // The system Wi-Fi approval screen may cover this activity.
            stopStream();
            main.postDelayed(releaseWifi, WIFI_REQUEST_TIMEOUT_MS);
        } else {
            stopWifi();
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        stopWifi();
        super.onDestroy();
    }

    private void startWifi(boolean requestPermission) {
        String ssid = savedCamera.ssid();
        if (manualWifi || ssid.isEmpty() || Build.VERSION.SDK_INT < 29) {
            watchManualWifi();
        } else if (checkSelfPermission(wifiPermission()) == PackageManager.PERMISSION_GRANTED) {
            requestSavedWifi(ssid);
        } else {
            status.setText(R.string.wifi_permission_required);
            if (requestPermission && !wifiPermissionPending) {
                wifiPermissionPending = true;
                String[] permissions = Build.VERSION.SDK_INT >= 33
                        ? new String[]{Manifest.permission.NEARBY_WIFI_DEVICES}
                        : new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION};
                requestPermissions(permissions, WIFI_PERMISSION_REQUEST);
            }
        }
    }

    private static String wifiPermission() {
        return Build.VERSION.SDK_INT >= 33 ? Manifest.permission.NEARBY_WIFI_DEVICES
                : Manifest.permission.ACCESS_FINE_LOCATION;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == WIFI_PERMISSION_REQUEST) {
            wifiPermissionPending = false;
            resetWifi(false);
        } else if (requestCode == SCAN_PERMISSION_REQUEST) {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                    == PackageManager.PERMISSION_GRANTED) {
                openNetworkPicker();
            } else {
                showScanMessage(R.string.location_permission_missing, R.string.wifi_settings,
                        this::openWifiSettings);
            }
        } else if (requestCode == CAPTURE_PERMISSION_REQUEST) {
            capturePermissionPending = false;
            boolean granted = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
            Toast.makeText(this, granted ? R.string.capture_permission_granted
                    : R.string.capture_permission_required, Toast.LENGTH_LONG).show();
        }
    }

    private void watchManualWifi() {
        wifiCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
                if (wifiCallback != this) {
                    return;
                }
                if (hasCameraRoute(properties)) {
                    cameraNetworks.add(network);
                } else {
                    cameraNetworks.remove(network);
                }
                selectNetwork();
            }

            @Override
            public void onLost(Network network) {
                if (wifiCallback == this) {
                    cameraNetworks.remove(network);
                    selectNetwork();
                }
            }
        };
        NetworkRequest wifi = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build();
        connectivity.registerNetworkCallback(wifi, wifiCallback, main);
        status.setText(R.string.waiting_wifi);
    }

    @TargetApi(29)
    private void requestSavedWifi(String ssid) {
        NetworkRequest request;
        try {
            WifiNetworkSpecifier.Builder specifier = new WifiNetworkSpecifier.Builder().setSsid(ssid);
            String bssid = savedCamera.bssid();
            if (!bssid.isEmpty()) {
                specifier.setBssid(MacAddress.fromString(bssid));
            }
            String password = savedCamera.password(ssid);
            if (!password.isEmpty()) {
                specifier.setWpa2Passphrase(password);
            }
            request = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .setNetworkSpecifier(specifier.build())
                    .build();
        } catch (GeneralSecurityException | IOException | IllegalArgumentException error) {
            status.setText(R.string.profile_read_failed);
            return;
        }
        wifiCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
                if (wifiCallback != this) {
                    return;
                }
                main.removeCallbacks(rejoin);
                boolean reachable = hasCameraRoute(properties);
                setCameraNetwork(reachable ? network : null);
                if (!reachable) {
                    status.setText(getString(R.string.device_missing_route, ssid));
                }
            }

            @Override
            public void onLost(Network network) {
                if (wifiCallback == this) {
                    setCameraNetwork(null);
                    status.setText(getString(R.string.finding_device, ssid));
                    if (started) {
                        main.removeCallbacks(rejoin);
                        main.postDelayed(rejoin, 2_000);
                    }
                }
            }

            @Override
            public void onUnavailable() {
                if (wifiCallback == this) {
                    // Android releases a timed-out or rejected request.
                    wifiCallback = null;
                    savedRequest = false;
                    savedRequestFailed = true;
                    main.removeCallbacks(rejoin);
                    status.setText(getString(R.string.device_unavailable, ssid));
                }
            }
        };
        savedRequest = true;
        status.setText(getString(R.string.finding_device, ssid));
        try {
            connectivity.requestNetwork(request, wifiCallback, main, WIFI_REQUEST_TIMEOUT_MS);
        } catch (SecurityException | IllegalArgumentException error) {
            wifiCallback = null;
            savedRequest = false;
            savedRequestFailed = true;
            status.setText(getString(R.string.device_unavailable, ssid));
        }
    }

    private static boolean hasCameraRoute(LinkProperties properties) {
        return properties.getRoutes().stream().anyMatch(
                route -> !route.isDefaultRoute() && route.matches(Wf150Stream.CAMERA_ADDRESS));
    }

    private void resetWifi(boolean requestPermission) {
        stopWifi();
        savedRequestFailed = false;
        if (started) {
            startWifi(requestPermission);
        }
    }

    private void stopWifi() {
        main.removeCallbacks(releaseWifi);
        main.removeCallbacks(rejoin);
        ConnectivityManager.NetworkCallback callback = wifiCallback;
        wifiCallback = null;
        savedRequest = false;
        if (callback != null) {
            connectivity.unregisterNetworkCallback(callback);
        }
        cameraNetworks.clear();
        cameraNetwork = null;
        stopStream();
    }

    private void selectNetwork() {
        if (cameraNetwork != null && cameraNetworks.contains(cameraNetwork)) {
            return;
        }
        Network selected = cameraNetworks.isEmpty() ? null : cameraNetworks.iterator().next();
        setCameraNetwork(selected);
    }

    private void setCameraNetwork(Network selected) {
        if (!Objects.equals(cameraNetwork, selected)) {
            cameraNetwork = selected;
            preferTcp = false;
            if (started) {
                restart();
            }
        }
    }

    private void showSettings(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.inflate(R.menu.viewer_settings);
        menu.getMenu().findItem(R.id.mirror_vertical).setChecked(mirrorVertical);
        menu.getMenu().findItem(R.id.upscale_preview).setChecked(upscalePreview);
        menu.getMenu().findItem(R.id.double_press_records).setChecked(doublePressRecords);
        menu.getMenu().findItem(R.id.forget_device).setVisible(!savedCamera.ssid().isEmpty());
        menu.setOnMenuItemClickListener(item -> {
            int action = item.getItemId();
            if (action == R.id.mirror_vertical) {
                mirrorVertical = !mirrorVertical;
                viewerSettings.edit().putBoolean(VERTICAL_MIRROR, mirrorVertical).apply();
                applyMirroring();
            } else if (action == R.id.upscale_preview) {
                upscalePreview = !upscalePreview;
                viewerSettings.edit().putBoolean(UPSCALE_PREVIEW, upscalePreview).apply();
                applyUpscaling();
            } else if (action == R.id.double_press_records) {
                doublePressRecords = !doublePressRecords;
                viewerSettings.edit().putBoolean(DOUBLE_PRESS_RECORDS, doublePressRecords).apply();
                cancelPendingCameraPhoto();
            } else if (action == R.id.reconnect) {
                if (cameraNetwork != null) {
                    restart();
                } else {
                    resetWifi(true);
                }
            } else if (action == R.id.wifi_settings) {
                openWifiSettings();
            } else if (action == R.id.forget_device) {
                if (savedCamera.forget()) {
                    resetWifi(false);
                } else {
                    showSaveError();
                }
            }
            return true;
        });
        menu.show();
    }

    private void applyMirroring() {
        preview.setScaleY(mirrorVertical ? -1f : 1f);
    }

    private void applyUpscaling() {
        preview.setUpscale(upscalePreview);
        adjustSoftwareUpscale();
    }

    private void adjustSoftwareUpscale() {
        if (stream != null) {
            Size targetSize = upscalePreview && Build.VERSION.SDK_INT < 33
                    ? new Size(preview.getWidth(), preview.getHeight()) : null;
            stream.setSoftwareUpscaleSize(targetSize);
        }
    }

    private boolean canSaveCapture() {
        if (Build.VERSION.SDK_INT >= 29 || checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED) {
            return true;
        }
        if (!capturePermissionPending) {
            capturePermissionPending = true;
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, CAPTURE_PERMISSION_REQUEST);
        }
        return false;
    }

    private void takePhoto() {
        takePhoto(latestFrame, mirrorVertical);
    }

    private void takePhoto(Bitmap frame, boolean mirror) {
        if (started && frame != null && !capture.savingPhoto() && canSaveCapture()) {
            capture.takePhoto(frame, mirror);
        }
    }

    private void toggleVideo() {
        if (capture.recording()) {
            capture.stopVideo();
        } else if (started && latestFrame != null && !capture.finishing() && canSaveCapture()) {
            capture.startVideo(latestFrame, mirrorVertical);
        }
    }

    private void onCameraButton(int key) {
        switch (key) {
            case Wf150Buttons.PHOTO -> onCameraPhotoPress();
            case Wf150Buttons.VIDEO -> {
                cancelPendingCameraPhoto();
                toggleVideo();
            }
        }
    }

    private void onCameraPhotoPress() {
        if (!doublePressRecords) {
            takePhoto();
            return;
        }
        if (!started || latestFrame == null) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (cameraPhotoFrame != null) {
            if (now < cameraPhotoDeadline) {
                cancelPendingCameraPhoto();
                toggleVideo();
                return;
            }
            savePendingCameraPhoto();
        }
        // Keep the frame visible at the first press while waiting for a second.
        cameraPhotoFrame = latestFrame;
        cameraPhotoMirror = mirrorVertical;
        cameraPhotoDeadline = now + DOUBLE_PRESS_WINDOW_MS;
        main.postAtTime(pendingCameraPhoto, cameraPhotoDeadline);
    }

    private void savePendingCameraPhoto() {
        Bitmap frame = cameraPhotoFrame;
        boolean mirror = cameraPhotoMirror;
        cancelPendingCameraPhoto();
        takePhoto(frame, mirror);
    }

    private void cancelPendingCameraPhoto() {
        main.removeCallbacks(pendingCameraPhoto);
        cameraPhotoFrame = null;
    }

    private void updateCaptureButtons() {
        boolean recording = capture.recording();
        photoButton.setEnabled(latestFrame != null && !capture.savingPhoto());
        videoButton.setEnabled((latestFrame != null || recording) && !capture.finishing());
        videoButton.setText(recording ? R.string.stop_recording
                : capture.finishing() ? R.string.saving_video : R.string.record_video);
    }

    private void openWifiSettings() {
        manualWifi = true;
        resetWifi(false);
        startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
    }

    private void openNetworkPicker() {
        if (Build.VERSION.SDK_INT < 29 || isFinishing() || isDestroyed()) {
            return;
        }
        WifiManager wifi = getApplicationContext().getSystemService(WifiManager.class);
        if (wifi == null || !wifi.isWifiEnabled()) {
            showScanMessage(R.string.wifi_disabled, R.string.wifi_settings, this::openWifiSettings);
            return;
        }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, SCAN_PERMISSION_REQUEST);
            return;
        }
        if (!getSystemService(LocationManager.class).isLocationEnabled()) {
            showScanMessage(R.string.location_disabled, R.string.location_settings,
                    () -> startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)));
            return;
        }
        networkPicker = CameraNetworkPicker.show(this, wifi, this::connectToPickedNetwork);
    }

    private void showScanMessage(int message, int actionLabel, Runnable action) {
        new AlertDialog.Builder(this)
                .setMessage(message)
                .setPositiveButton(actionLabel, (dialog, button) -> action.run())
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void connectToPickedNetwork(CameraNetworkPicker.NetworkChoice choice) {
        networkPicker = null;
        if (!choice.protectedByWpa2()) {
            savePickedNetwork(choice, "");
            return;
        }
        View fields = getLayoutInflater().inflate(R.layout.dialog_saved_camera, null);
        EditText password = fields.findViewById(R.id.camera_password);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(choice.ssid())
                .setView(fields)
                .setPositiveButton(R.string.save_device, null)
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String secret = password.getText().toString();
            if (secret.length() < 8 || secret.length() > 63
                    || !secret.chars().allMatch(character -> character >= 32 && character <= 126)) {
                password.setError(getText(R.string.invalid_password));
                return;
            }
            if (savePickedNetwork(choice, secret)) {
                dialog.dismiss();
            }
        });
    }

    private boolean savePickedNetwork(CameraNetworkPicker.NetworkChoice choice, String password) {
        try {
            String bssid = choice.bssid() == null ? "" : choice.bssid();
            if (!savedCamera.save(choice.ssid(), bssid, password)) {
                showSaveError();
                return false;
            }
        } catch (GeneralSecurityException | IOException error) {
            showSaveError();
            return false;
        }
        manualWifi = false;
        resetWifi(true);
        return true;
    }

    private void showSaveError() {
        Toast.makeText(this, R.string.profile_save_failed, Toast.LENGTH_LONG).show();
    }

    private void restart() {
        stopStream();
        retryDelayMs = 1_000;
        connect();
    }

    private void connect() {
        if (cameraNetwork == null) {
            status.setText(R.string.waiting_wifi);
            return;
        }
        receivedFrame = false;
        status.setText(R.string.connecting);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        stream = new Wf150Stream(cameraNetwork, main, new Wf150Stream.Listener() {
            @Override
            public void onFrame(Wf150Stream source, Bitmap frame, Bitmap previewFrame) {
                if (stream == source) {
                    latestFrame = frame;
                    preview.setFrame(previewFrame);
                    capture.offerFrame(frame, mirrorVertical);
                    if (!receivedFrame) {
                        status.setText(R.string.live);
                        receivedFrame = true;
                        updateCaptureButtons();
                        cameraButtons = new Wf150Buttons(cameraNetwork, main, MainActivity.this::onCameraButton);
                        cameraButtons.start();
                    }
                    retryDelayMs = 1_000;
                }
            }

            @Override
            public void onDisconnected(Wf150Stream source) {
                if (stream == source) {
                    if (!receivedFrame) {
                        preferTcp = !source.tcp;
                    }
                    stopStream();
                    status.setText(R.string.retrying);
                    main.postDelayed(retry, retryDelayMs);
                    retryDelayMs = Math.min(MAX_RETRY_MS, retryDelayMs * 2);
                }
            }
        }, preferTcp);
        adjustSoftwareUpscale();
        stream.start();
    }

    private void stopStream() {
        main.removeCallbacks(retry);
        cancelPendingCameraPhoto();
        if (cameraButtons != null) {
            cameraButtons.close();
            cameraButtons = null;
        }
        if (stream != null) {
            stream.close();
            stream = null;
        }
        preview.setFrame(null);
        latestFrame = null;
        capture.stopVideo();
        updateCaptureButtons();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
}
