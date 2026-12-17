package org.endoscope.viewer;

import android.Manifest;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Insets;
import android.location.Location;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.MacAddress;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.provider.DocumentsContract;
import android.text.TextUtils;
import android.util.Size;
import android.util.Log;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final long MAX_RETRY_MS = 8_000;
    private static final int WIFI_PERMISSION_REQUEST = 1;
    private static final int SCAN_PERMISSION_REQUEST = 2;
    private static final int CAPTURE_PERMISSION_REQUEST = 3;
    private static final int GEOTAG_PERMISSION_REQUEST = 4;
    private static final int AUDIO_PERMISSION_REQUEST = 5;
    private static final int CHOOSE_FOLDER_REQUEST = 6;
    private static final int GEOTAG_AND_AUDIO_PERMISSION_REQUEST = 7;
    private static final int COPY_ORIGINAL_REQUEST = 8;
    private static final Executor MEDIA_FILES = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "WF150 saved media"));
    private static final int WIFI_REQUEST_TIMEOUT_MS = 30_000;
    private static final long INITIAL_WIFI_RETRY_MS = 3_000;
    private static final long MAX_WIFI_RETRY_MS = 15_000;
    private static final String VERTICAL_MIRROR = "vertical_mirror";
    private static final String UPSCALE_PREVIEW = "upscale_preview";
    private static final String DOUBLE_PRESS_RECORDS = "double_press_records";
    private static final String CAPTURE_GEOTAG = "capture_geotag";
    private static final String OLD_PHOTO_GEOTAG = "photo_geotag";
    private static final String OLD_VIDEO_GEOTAG = "video_geotag";
    private static final String LAST_CAPTURE_URI = "last_capture_uri";
    private static final String LAST_CAPTURE_NAME = "last_capture_name";
    private static final String LAST_CAPTURE_MIME = "last_capture_mime";
    private static final String PHOTO_TIMESTAMP = "photo_timestamp";
    private static final String PROJECT_OVERLAY = "project_overlay";
    private static final String CAPTURE_FOLDER = "capture_folder";
    private static final String MICROPHONE_AUDIO = "microphone_audio";
    private static final long DOUBLE_PRESS_WINDOW_MS = 650;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<Network> cameraNetworks = new LinkedHashSet<>();
    private final Runnable retry = this::connect;
    private final Runnable pendingCameraPhoto = this::savePendingCameraPhoto;
    private final Runnable releaseWifi = this::stopWifi;
    private final Runnable rejoin = this::retrySavedWifi;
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
    private long nextSavedWifiRequest;
    private long savedWifiRetryDelay = INITIAL_WIFI_RETRY_MS;
    private boolean wifiPermissionPending;
    private boolean capturePermissionPending;
    private Network cameraNetwork;
    private Wf150Stream stream;
    private Wf150Buttons cameraButtons;
    private Wf150DeviceInfo deviceInfo;
    private List<Wf150DeviceInfo.Mode> resolutions;
    private Size streamSize;
    private CameraCapture capture;
    private CaptureLocation captureLocation;
    private SavedCapture lastCapture;
    private Uri originalCopySource;
    private AlertDialog captureSettings;
    private AlertDialog cameraInfoDialog;
    private Bitmap latestFrame;
    private Bitmap cameraPhotoFrame;
    private CameraCapture.PhotoOptions cameraPhotoOptions;
    private long cameraPhotoDeadline;
    private Button photoButton;
    private Button videoButton;
    private boolean preferTcp;
    private boolean receivedFrame;
    private long retryDelayMs = 1_000;
    private PreviewView preview;
    private TextView status;
    private View connectionProgress;
    private BatteryView batteryIcon;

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
            String pendingCopy = state.getString("original_copy_source");
            originalCopySource = pendingCopy == null ? null : Uri.parse(pendingCopy);
        }
        preview = findViewById(R.id.preview);
        findViewById(R.id.preview_panel).setClipToOutline(true);
        status = findViewById(R.id.status);
        connectionProgress = findViewById(R.id.connection_progress);
        batteryIcon = findViewById(R.id.battery);
        photoButton = findViewById(R.id.take_photo);
        videoButton = findViewById(R.id.record_video);
        captureLocation = new CaptureLocation(this, this::updateLocationSummary);
        capture = new CameraCapture(this, this::updateCaptureButtons, (message, saved) -> {
            if (saved != null) {
                lastCapture = saved;
                viewerSettings.edit()
                        .putString(LAST_CAPTURE_URI, saved.uri().toString())
                        .putString(LAST_CAPTURE_NAME, saved.name())
                        .putString(LAST_CAPTURE_MIME, saved.mime())
                        .apply();
            }
            releaseUnusedFolderGrants();
            if (started && !isDestroyed()) {
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
            }
        });
        photoButton.setOnClickListener(view -> takePhoto());
        videoButton.setOnClickListener(view -> toggleVideo());
        viewerSettings = getPreferences(MODE_PRIVATE);
        if (!viewerSettings.contains(CAPTURE_GEOTAG)) {
            // A single old opt-in must not add location to the other type without consent.
            boolean optedIntoBoth = viewerSettings.getBoolean(OLD_PHOTO_GEOTAG, false)
                    && viewerSettings.getBoolean(OLD_VIDEO_GEOTAG, false);
            viewerSettings.edit().putBoolean(CAPTURE_GEOTAG, optedIntoBoth)
                    .remove(OLD_PHOTO_GEOTAG).remove(OLD_VIDEO_GEOTAG).apply();
        }
        String lastUri = viewerSettings.getString(LAST_CAPTURE_URI, null);
        if (lastUri != null) {
            lastCapture = new SavedCapture(Uri.parse(lastUri),
                    viewerSettings.getString(LAST_CAPTURE_NAME, ""),
                    viewerSettings.getString(LAST_CAPTURE_MIME, ""));
        }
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
        if (originalCopySource != null) {
            state.putString("original_copy_source", originalCopySource.toString());
        }
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        updateCaptureLocation();
        releaseUnusedFolderGrants();
        main.removeCallbacks(releaseWifi);
        if (cameraNetwork != null) {
            restart();
        } else if (nextSavedWifiRequest != 0 && !manualWifi) {
            resumeSavedWifiRetry();
        } else if (wifiCallback == null) {
            startWifi(false);
        }
    }

    @Override
    protected void onStop() {
        started = false;
        captureLocation.stop();
        main.removeCallbacks(rejoin);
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
            showConnection(R.string.wifi_permission_required, false);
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
        if (requestCode == GEOTAG_PERMISSION_REQUEST || requestCode == GEOTAG_AND_AUDIO_PERMISSION_REQUEST) {
            if (!preciseLocationAllowed()) {
                viewerSettings.edit().putBoolean(CAPTURE_GEOTAG, false).apply();
                showMessage(R.string.geotag_permission_required);
            }
            updateCaptureLocation();
        }
        if (requestCode == AUDIO_PERMISSION_REQUEST || requestCode == GEOTAG_AND_AUDIO_PERMISSION_REQUEST) {
            boolean granted = microphoneAllowed();
            viewerSettings.edit().putBoolean(MICROPHONE_AUDIO, granted).apply();
            if (!granted) {
                showMessage(R.string.audio_permission_required);
            }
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
        showConnection(R.string.waiting_wifi, false);
        waitForManualCameraRoute();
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
            showConnection(R.string.profile_read_failed, false);
            return;
        }
        wifiCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
                if (wifiCallback != this) {
                    return;
                }
                boolean reachable = hasCameraRoute(properties);
                setCameraNetwork(reachable ? network : null);
                if (reachable) {
                    clearSavedWifiRetry();
                } else if (nextSavedWifiRequest == 0) {
                    scheduleSavedWifiRetry(R.string.device_missing_route, ssid);
                }
            }

            @Override
            public void onLost(Network network) {
                if (wifiCallback == this) {
                    setCameraNetwork(null);
                    scheduleSavedWifiRetry(R.string.finding_device, ssid);
                }
            }

            @Override
            public void onUnavailable() {
                if (wifiCallback == this) {
                    // Android releases a timed-out or rejected request.
                    wifiCallback = null;
                    savedRequest = false;
                    scheduleSavedWifiRetry(R.string.finding_device_again, ssid);
                }
            }
        };
        savedRequest = true;
        showConnection(R.string.finding_device, true, ssid);
        try {
            connectivity.requestNetwork(request, wifiCallback, main, WIFI_REQUEST_TIMEOUT_MS);
        } catch (SecurityException | IllegalArgumentException error) {
            wifiCallback = null;
            savedRequest = false;
            clearSavedWifiRetry();
            showConnection(R.string.device_unavailable, false, ssid);
        }
    }

    private static boolean hasCameraRoute(LinkProperties properties) {
        return properties.getRoutes().stream().anyMatch(
                route -> !route.isDefaultRoute() && route.matches(Wf150Stream.CAMERA_ADDRESS));
    }

    private void resetWifi(boolean requestPermission) {
        stopWifi();
        clearSavedWifiRetry();
        if (started) {
            startWifi(requestPermission);
        }
    }

    private void scheduleSavedWifiRetry(int message, String ssid) {
        nextSavedWifiRequest = SystemClock.uptimeMillis() + savedWifiRetryDelay;
        savedWifiRetryDelay = Math.min(MAX_WIFI_RETRY_MS, savedWifiRetryDelay * 2);
        showConnection(message, true, ssid);
        if (started) {
            resumeSavedWifiRetry();
        }
    }

    private void resumeSavedWifiRetry() {
        main.removeCallbacks(rejoin);
        main.postAtTime(rejoin, nextSavedWifiRequest);
    }

    private void retrySavedWifi() {
        if (started && cameraNetwork == null) {
            manualWifi = false;
            stopWifi();
            nextSavedWifiRequest = 0;
            startWifi(false);
        }
    }

    private void clearSavedWifiRetry() {
        main.removeCallbacks(rejoin);
        nextSavedWifiRequest = 0;
        savedWifiRetryDelay = INITIAL_WIFI_RETRY_MS;
    }

    private void stopWifi() {
        main.removeCallbacks(releaseWifi);
        main.removeCallbacks(rejoin);
        ConnectivityManager.NetworkCallback callback = wifiCallback;
        wifiCallback = null;
        savedRequest = false;
        if (callback != null) {
            try {
                connectivity.unregisterNetworkCallback(callback);
            } catch (IllegalArgumentException ignored) {
                // Android may have released a timed-out request before delivering onUnavailable.
            }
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
        waitForManualCameraRoute();
    }

    private void waitForManualCameraRoute() {
        if (started && manualWifi && cameraNetwork == null && Build.VERSION.SDK_INT >= 29
                && !savedCamera.ssid().isEmpty() && !main.hasCallbacks(rejoin)) {
            // Give a manually joined camera time to acquire its route, then resume automatic joining.
            main.postDelayed(rejoin, INITIAL_WIFI_RETRY_MS);
        }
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
        PopupMenu menu = new PopupMenu(this, anchor, Gravity.END);
        menu.inflate(R.menu.viewer_settings);
        if (Build.VERSION.SDK_INT >= 28) {
            menu.getMenu().setGroupDividerEnabled(true);
        }
        menu.getMenu().findItem(R.id.mirror_vertical).setChecked(mirrorVertical);
        menu.getMenu().findItem(R.id.upscale_preview).setChecked(upscalePreview);
        menu.getMenu().findItem(R.id.double_press_records).setChecked(doublePressRecords);
        menu.getMenu().findItem(R.id.forget_device).setVisible(!savedCamera.ssid().isEmpty());
        menu.getMenu().findItem(R.id.last_capture).setVisible(lastCapture != null);
        menu.setOnMenuItemClickListener(item -> {
            int action = item.getItemId();
            if (action == R.id.capture_settings) {
                showCaptureSettings();
            } else if (action == R.id.camera_info) {
                showCameraInfo();
            } else if (action == R.id.last_capture) {
                showLastCapture();
            } else if (action == R.id.mirror_vertical) {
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
                    manualWifi = false;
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

    private void showCaptureSettings() {
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        View settings = LayoutInflater.from(builder.getContext())
                .inflate(R.layout.dialog_capture_settings, null);
        EditText project = settings.findViewById(R.id.project_overlay);
        project.setText(viewerSettings.getString(PROJECT_OVERLAY, ""));
        CompoundButton timestamp = settings.findViewById(R.id.photo_timestamp);
        timestamp.setChecked(viewerSettings.getBoolean(PHOTO_TIMESTAMP, false));
        CompoundButton geotag = settings.findViewById(R.id.capture_geotag);
        geotag.setChecked(geotaggingEnabled());
        geotag.setOnCheckedChangeListener((button, checked) -> updateLocationSummary());
        CompoundButton audio = settings.findViewById(R.id.microphone_audio);
        audio.setChecked(viewerSettings.getBoolean(MICROPHONE_AUDIO, false));
        settings.findViewById(R.id.choose_folder).setOnClickListener(view -> chooseFolder());
        settings.findViewById(R.id.reset_folder).setOnClickListener(view -> {
            if (captureBusy()) {
                showMessage(R.string.folder_capture_busy);
            } else {
                changeFolder(null);
            }
        });
        captureSettings = builder
                .setTitle(R.string.capture_settings)
                .setView(settings)
                .setPositiveButton(R.string.save, (dialog, which) -> {
                    boolean requestLocation = geotag.isChecked() && !preciseLocationAllowed();
                    boolean requestAudio = audio.isChecked() && !microphoneAllowed();
                    viewerSettings.edit()
                            .putString(PROJECT_OVERLAY, project.getText().toString().trim())
                            .putBoolean(PHOTO_TIMESTAMP, timestamp.isChecked())
                            .putBoolean(CAPTURE_GEOTAG, geotag.isChecked())
                            .putBoolean(MICROPHONE_AUDIO, audio.isChecked() && !requestAudio)
                            .apply();
                    updateCaptureLocation();
                    if (requestLocation && requestAudio) {
                        requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.RECORD_AUDIO},
                                GEOTAG_AND_AUDIO_PERMISSION_REQUEST);
                    } else if (requestLocation) {
                        requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION}, GEOTAG_PERMISSION_REQUEST);
                    } else if (requestAudio) {
                        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, AUDIO_PERMISSION_REQUEST);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        captureSettings.setOnDismissListener(dialog -> captureSettings = null);
        captureSettings.show();
        updateFolderSummary();
        updateLocationSummary();
    }

    @SuppressWarnings("deprecation") // Activity result callbacks are part of the platform Activity.
    private void chooseFolder() {
        if (captureBusy()) {
            showMessage(R.string.folder_capture_busy);
            return;
        }
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        try {
            startActivityForResult(pick, CHOOSE_FOLDER_REQUEST);
        } catch (android.content.ActivityNotFoundException error) {
            showMessage(R.string.folder_unavailable);
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == COPY_ORIGINAL_REQUEST) {
            Uri source = originalCopySource;
            originalCopySource = null;
            if (source != null && resultCode == RESULT_OK && data != null && data.getData() != null) {
                copyOriginal(source, data.getData());
            }
            return;
        }
        if (requestCode != CHOOSE_FOLDER_REQUEST || resultCode != RESULT_OK || data == null) {
            return;
        }
        Uri chosen = data.getData();
        if (chosen == null || !DocumentsContract.isTreeUri(chosen)) {
            showMessage(R.string.folder_unavailable);
            return;
        }
        int granted = data.getFlags();
        if ((granted & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == 0) {
            showMessage(R.string.folder_unavailable);
            return;
        }
        int flags = (granted & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0
                ? Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                : Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        try {
            getContentResolver().takePersistableUriPermission(chosen, flags);
            changeFolder(chosen);
        } catch (SecurityException | IllegalArgumentException error) {
            showMessage(R.string.folder_unavailable);
        }
    }

    private boolean captureBusy() {
        return capture.recording() || capture.finishing() || capture.savingPhoto() || cameraPhotoFrame != null;
    }

    private Uri captureFolder() {
        String uri = viewerSettings.getString(CAPTURE_FOLDER, "");
        return uri.isEmpty() ? null : Uri.parse(uri);
    }

    private void changeFolder(Uri folder) {
        viewerSettings.edit().putString(CAPTURE_FOLDER, folder == null ? "" : folder.toString()).apply();
        releaseUnusedFolderGrants();
        updateFolderSummary();
    }

    private void releaseUnusedFolderGrants() {
        if (captureBusy()) {
            return;
        }
        Uri selected = captureFolder();
        for (android.content.UriPermission permission : getContentResolver().getPersistedUriPermissions()) {
            if (DocumentsContract.isTreeUri(permission.getUri()) && !permission.getUri().equals(selected)) {
                int flags = (permission.isReadPermission() ? Intent.FLAG_GRANT_READ_URI_PERMISSION : 0)
                        | (permission.isWritePermission() ? Intent.FLAG_GRANT_WRITE_URI_PERMISSION : 0);
                try {
                    getContentResolver().releasePersistableUriPermission(permission.getUri(), flags);
                } catch (SecurityException ignored) {
                    // The provider may have already revoked this grant.
                }
            }
        }
    }

    private void updateFolderSummary() {
        if (captureSettings == null) {
            return;
        }
        Uri folder = captureFolder();
        TextView summary = captureSettings.findViewById(R.id.folder_summary);
        if (folder == null) {
            summary.setText(R.string.default_folder);
        } else {
            String label = DocumentsContract.getTreeDocumentId(folder);
            summary.setText(label.startsWith("primary:") ? label.substring("primary:".length()) : label);
        }
        captureSettings.findViewById(R.id.reset_folder).setEnabled(folder != null);
    }

    private boolean microphoneAllowed() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean preciseLocationAllowed() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean geotaggingEnabled() {
        return viewerSettings.getBoolean(CAPTURE_GEOTAG, false);
    }

    private void updateCaptureLocation() {
        if (started && geotaggingEnabled() && preciseLocationAllowed()) {
            captureLocation.start();
        } else {
            captureLocation.stop();
        }
        updateLocationSummary();
    }

    private void updateLocationSummary() {
        if (captureSettings == null) {
            return;
        }
        TextView summary = captureSettings.findViewById(R.id.capture_location_summary);
        CompoundButton geotag = captureSettings.findViewById(R.id.capture_geotag);
        boolean selected = geotag.isChecked();
        summary.setVisibility(selected ? View.VISIBLE : View.GONE);
        if (!selected) {
            return;
        }
        if (!captureLocation.enabled()) {
            summary.setText(R.string.capture_location_disabled);
        } else if (!geotaggingEnabled() || !preciseLocationAllowed()) {
            summary.setText(R.string.capture_location_save);
        } else {
            Location fix = captureLocation.snapshot();
            if (fix == null) {
                summary.setText(R.string.capture_location_waiting);
            } else if (fix.hasAccuracy()) {
                summary.setText(getString(R.string.capture_location_accuracy, Math.round(fix.getAccuracy())));
            } else {
                summary.setText(R.string.capture_location_ready);
            }
        }
    }

    private Location locationForCapture(boolean geotag) {
        return geotag && preciseLocationAllowed() ? captureLocation.snapshot() : null;
    }

    private void showMessage(int message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void showLastCapture() {
        SavedCapture saved = lastCapture;
        if (saved == null) {
            return;
        }
        AlertDialog details = new AlertDialog.Builder(this)
                .setTitle(R.string.last_capture)
                .setMessage(getString(R.string.saved_capture_details, saved.name(),
                        getString(R.string.saved_location_checking)))
                .setPositiveButton(R.string.save_original_copy, (dialog, button) -> chooseOriginalCopy(saved))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        Context context = getApplicationContext();
        MEDIA_FILES.execute(() -> {
            String locationDetails;
            try {
                String coordinates = saved.readLocation(context);
                locationDetails = coordinates == null ? getString(R.string.saved_location_absent)
                        : getString(R.string.saved_location_coordinates, coordinates);
            } catch (IOException | RuntimeException error) {
                Log.w("WF150", "Could not read the saved capture location", error);
                locationDetails = getString(R.string.saved_location_unavailable);
            }
            String message = getString(R.string.saved_capture_details, saved.name(), locationDetails);
            main.post(() -> {
                if (!isDestroyed() && details.isShowing()) {
                    details.setMessage(message);
                }
            });
        });
    }

    @SuppressWarnings("deprecation") // Activity provides the system document-picker callback.
    private void chooseOriginalCopy(SavedCapture saved) {
        Intent pick = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(saved.mime())
                .putExtra(Intent.EXTRA_TITLE, saved.name());
        originalCopySource = saved.uri();
        try {
            startActivityForResult(pick, COPY_ORIGINAL_REQUEST);
        } catch (android.content.ActivityNotFoundException error) {
            originalCopySource = null;
            showMessage(R.string.original_copy_failed);
        }
    }

    private void copyOriginal(Uri source, Uri destination) {
        Context context = getApplicationContext();
        MEDIA_FILES.execute(() -> {
            int message;
            try {
                SavedCapture.exportOriginal(context, source, destination);
                message = R.string.original_copy_saved;
            } catch (IOException | RuntimeException error) {
                Log.w("WF150", "Could not save an original copy", error);
                message = R.string.original_copy_failed;
            }
            int result = message;
            main.post(() -> {
                if (started && !isDestroyed()) {
                    showMessage(result);
                }
            });
        });
    }

    private void showConnection(int message, boolean loading, Object... args) {
        status.setText(getString(message, args));
        status.setTextColor(getColor(message == R.string.live ? R.color.aqua : R.color.text_secondary));
        connectionProgress.setVisibility(loading ? View.VISIBLE : View.GONE);
    }

    private void showCameraInfo() {
        cameraInfoDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.camera_info)
                .setView(R.layout.dialog_camera_info)
                .setPositiveButton(android.R.string.ok, null)
                .create();
        cameraInfoDialog.setOnDismissListener(dialog -> cameraInfoDialog = null);
        cameraInfoDialog.show();
        updateCameraInfo();
    }

    private void updateCameraInfo() {
        if (cameraInfoDialog == null) {
            return;
        }
        String current = streamSize == null ? getString(R.string.camera_info_waiting)
                : getString(R.string.frame_size, streamSize.getWidth(), streamSize.getHeight());
        String modes = getString(deviceInfo != null && resolutions == null
                ? R.string.camera_modes_pending : R.string.camera_modes_unavailable);
        if (resolutions != null && !resolutions.isEmpty()) {
            List<String> sizes = new ArrayList<>();
            for (Wf150DeviceInfo.Mode mode : resolutions) {
                sizes.add(getString(R.string.frame_size, mode.width(), mode.height()));
            }
            modes = TextUtils.join(getString(R.string.camera_modes_separator), sizes);
        }
        TextView streamValue = cameraInfoDialog.findViewById(R.id.current_frame_size);
        TextView modesValue = cameraInfoDialog.findViewById(R.id.current_modes);
        TextView batteryValue = cameraInfoDialog.findViewById(R.id.current_battery);
        streamValue.setText(current);
        modesValue.setText(modes);
        batteryValue.setText(batteryIcon.getContentDescription());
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

    private boolean canSaveCapture(Uri folder) {
        if (folder != null || Build.VERSION.SDK_INT >= 29 || checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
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
        if (latestFrame != null) {
            takePhoto(latestFrame, photoOptions());
        }
    }

    private CameraCapture.PhotoOptions photoOptions() {
        boolean geotag = geotaggingEnabled();
        return new CameraCapture.PhotoOptions(mirrorVertical, captureFolder(),
                viewerSettings.getString(PROJECT_OVERLAY, ""),
                viewerSettings.getBoolean(PHOTO_TIMESTAMP, false), geotag,
                locationForCapture(geotag), System.currentTimeMillis());
    }

    private void takePhoto(Bitmap frame, CameraCapture.PhotoOptions options) {
        if (started && frame != null && !capture.savingPhoto() && canSaveCapture(options.folder())) {
            capture.takePhoto(frame, options);
        }
    }

    private void toggleVideo() {
        if (capture.recording()) {
            capture.stopVideo();
        } else if (started && latestFrame != null && !capture.finishing()) {
            Uri folder = captureFolder();
            if (!canSaveCapture(folder)) {
                return;
            }
            boolean audio = viewerSettings.getBoolean(MICROPHONE_AUDIO, false);
            if (audio && !microphoneAllowed()) {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, AUDIO_PERMISSION_REQUEST);
                return;
            }
            boolean geotag = geotaggingEnabled();
            capture.startVideo(latestFrame, mirrorVertical, new CameraCapture.VideoOptions(
                    folder, viewerSettings.getString(PROJECT_OVERLAY, ""), audio,
                    geotag, locationForCapture(geotag)));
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
        cameraPhotoOptions = photoOptions();
        cameraPhotoDeadline = now + DOUBLE_PRESS_WINDOW_MS;
        main.postAtTime(pendingCameraPhoto, cameraPhotoDeadline);
    }

    private void savePendingCameraPhoto() {
        Bitmap frame = cameraPhotoFrame;
        CameraCapture.PhotoOptions options = cameraPhotoOptions;
        cancelPendingCameraPhoto();
        takePhoto(frame, options);
        releaseUnusedFolderGrants();
    }

    private void cancelPendingCameraPhoto() {
        main.removeCallbacks(pendingCameraPhoto);
        cameraPhotoFrame = null;
        cameraPhotoOptions = null;
    }

    private void updateCaptureButtons() {
        boolean recording = capture.recording();
        photoButton.setEnabled(latestFrame != null && !capture.savingPhoto());
        videoButton.setEnabled((latestFrame != null || recording) && !capture.finishing());
        videoButton.setText(recording ? R.string.stop_recording
                : capture.finishing() ? R.string.saving_video : R.string.record_video);
        videoButton.setActivated(recording);
        videoButton.setCompoundDrawablesRelativeWithIntrinsicBounds(recording ? R.drawable.ic_capture_stop
                : R.drawable.ic_capture_record, 0, 0, 0);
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
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        View fields = LayoutInflater.from(builder.getContext()).inflate(R.layout.dialog_saved_camera, null);
        EditText password = fields.findViewById(R.id.camera_password);
        AlertDialog dialog = builder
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
            showConnection(R.string.waiting_wifi, false);
            return;
        }
        receivedFrame = false;
        showConnection(R.string.connecting, true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        stream = new Wf150Stream(cameraNetwork, main, new Wf150Stream.Listener() {
            @Override
            public void onFrame(Wf150Stream source, Bitmap frame, Bitmap previewFrame) {
                if (stream == source) {
                    latestFrame = frame;
                    preview.setFrame(previewFrame);
                    capture.offerFrame(frame, mirrorVertical);
                    if (streamSize == null || streamSize.getWidth() != frame.getWidth()
                            || streamSize.getHeight() != frame.getHeight()) {
                        streamSize = new Size(frame.getWidth(), frame.getHeight());
                        updateCameraInfo();
                    }
                    if (!receivedFrame) {
                        showConnection(R.string.live, false);
                        receivedFrame = true;
                        updateCaptureButtons();
                        cameraButtons = new Wf150Buttons(cameraNetwork, main, MainActivity.this::onCameraButton);
                        cameraButtons.start();
                        startCameraInfo();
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
                    showConnection(R.string.retrying, true);
                    main.postDelayed(retry, retryDelayMs);
                    retryDelayMs = Math.min(MAX_RETRY_MS, retryDelayMs * 2);
                }
            }
        }, preferTcp);
        adjustSoftwareUpscale();
        stream.start();
    }

    private void startCameraInfo() {
        batteryIcon.show(null, true);
        deviceInfo = new Wf150DeviceInfo(cameraNetwork, main, new Wf150DeviceInfo.Listener() {
            @Override
            public void onBattery(Wf150DeviceInfo.Battery value) {
                batteryIcon.show(value, true);
                updateCameraInfo();
            }

            @Override
            public void onResolutions(List<Wf150DeviceInfo.Mode> modes) {
                resolutions = modes;
                updateCameraInfo();
            }
        });
        deviceInfo.start();
        updateCameraInfo();
    }

    private void stopStream() {
        main.removeCallbacks(retry);
        cancelPendingCameraPhoto();
        if (cameraButtons != null) {
            cameraButtons.close();
            cameraButtons = null;
        }
        if (deviceInfo != null) {
            deviceInfo.close();
            deviceInfo = null;
        }
        streamSize = null;
        resolutions = null;
        batteryIcon.show(null, false);
        updateCameraInfo();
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
