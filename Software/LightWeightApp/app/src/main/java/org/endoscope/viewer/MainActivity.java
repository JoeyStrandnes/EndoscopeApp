package org.endoscope.viewer;

import android.Manifest;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Insets;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

public final class MainActivity extends Activity {
    private static final long MAX_RETRY_MS = 8_000;
    private static final int WIFI_PERMISSION_REQUEST = 1;
    private static final int WIFI_REQUEST_TIMEOUT_MS = 30_000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<Network> cameraNetworks = new LinkedHashSet<>();
    private final Runnable retry = this::connect;
    private final Runnable releaseWifi = this::stopWifi;
    private final Runnable rejoin = () -> resetWifi(false);
    private ConnectivityManager connectivity;
    private ConnectivityManager.NetworkCallback wifiCallback;
    private SavedCamera savedCamera;
    private Button deviceButton;
    private boolean started;
    private boolean manualWifi;
    private boolean savedRequest;
    private boolean savedRequestFailed;
    private boolean wifiPermissionPending;
    private Network cameraNetwork;
    private Wf150Stream stream;
    private boolean preferTcp;
    private boolean receivedFrame;
    private long retryDelayMs = 1_000;
    private ImageView preview;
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
        deviceButton = findViewById(R.id.saved_device);
        deviceButton.setVisibility(Build.VERSION.SDK_INT >= 29 ? View.VISIBLE : View.GONE);
        deviceButton.setOnClickListener(view -> editDevice());
        updateDeviceButton();
        findViewById(R.id.wifi_settings).setOnClickListener(view -> {
            manualWifi = true;
            resetWifi(false);
            startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
        });
        findViewById(R.id.reconnect).setOnClickListener(view -> {
            if (cameraNetwork != null) {
                restart();
            } else {
                resetWifi(true);
            }
        });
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
        String password;
        try {
            password = savedCamera.password(ssid);
        } catch (GeneralSecurityException | IOException error) {
            status.setText(R.string.profile_read_failed);
            return;
        }
        WifiNetworkSpecifier.Builder specifier = new WifiNetworkSpecifier.Builder().setSsid(ssid);
        if (!password.isEmpty()) {
            specifier.setWpa2Passphrase(password);
        }
        NetworkRequest request = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(specifier.build())
                .build();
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

    private void updateDeviceButton() {
        deviceButton.setText(savedCamera.ssid().isEmpty() ? R.string.add_device : R.string.edit_device);
    }

    private void editDevice() {
        String savedSsid = savedCamera.ssid();
        View fields = getLayoutInflater().inflate(R.layout.dialog_saved_camera, null);
        EditText ssid = fields.findViewById(R.id.camera_ssid);
        EditText password = fields.findViewById(R.id.camera_password);
        ssid.setText(savedSsid);
        try {
            password.setText(savedCamera.password(savedSsid));
        } catch (GeneralSecurityException | IOException error) {
            password.setError(getText(R.string.profile_read_failed));
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(savedSsid.isEmpty() ? R.string.add_device : R.string.edit_device)
                .setView(fields)
                .setPositiveButton(R.string.save_device, null)
                .setNegativeButton(android.R.string.cancel, null);
        if (!savedSsid.isEmpty()) {
            builder.setNeutralButton(R.string.forget_device, (dialog, button) -> {
                if (savedCamera.forget()) {
                    updateDeviceButton();
                    resetWifi(false);
                } else {
                    showSaveError();
                }
            });
        }
        AlertDialog dialog = builder.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String name = ssid.getText().toString();
            String secret = password.getText().toString();
            if (name.trim().isEmpty() || !StandardCharsets.UTF_8.newEncoder().canEncode(name)
                    || name.getBytes(StandardCharsets.UTF_8).length > 32) {
                ssid.setError(getText(R.string.invalid_ssid));
                return;
            }
            if (!secret.isEmpty() && (secret.length() < 8 || secret.length() > 63
                    || !secret.chars().allMatch(character -> character >= 32 && character <= 126))) {
                password.setError(getText(R.string.invalid_password));
                return;
            }
            try {
                if (!savedCamera.save(name, secret)) {
                    showSaveError();
                    return;
                }
            } catch (GeneralSecurityException | IOException error) {
                showSaveError();
                return;
            }
            dialog.dismiss();
            manualWifi = false;
            updateDeviceButton();
            resetWifi(true);
        });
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
            public void onFrame(Wf150Stream source, Bitmap frame) {
                if (stream == source) {
                    preview.setImageBitmap(frame);
                    if (!receivedFrame) {
                        status.setText(R.string.live);
                        receivedFrame = true;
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
        stream.start();
    }

    private void stopStream() {
        main.removeCallbacks(retry);
        if (stream != null) {
            stream.close();
            stream = null;
        }
        preview.setImageDrawable(null);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
}
