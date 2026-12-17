package org.endoscope.viewer;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Insets;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.LinkedHashSet;
import java.util.Set;

public final class MainActivity extends Activity {
    private static final long MAX_RETRY_MS = 8_000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<Network> cameraNetworks = new LinkedHashSet<>();
    private final Runnable retry = this::connect;
    private ConnectivityManager connectivity;
    private ConnectivityManager.NetworkCallback wifiCallback;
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
        preview = findViewById(R.id.preview);
        status = findViewById(R.id.status);
        findViewById(R.id.wifi_settings).setOnClickListener(
                view -> startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS)));
        findViewById(R.id.reconnect).setOnClickListener(view -> restart());
    }

    @Override
    protected void onStart() {
        super.onStart();
        wifiCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
                if (wifiCallback != this) {
                    return;
                }
                boolean canReachCamera = properties.getRoutes().stream().anyMatch(
                        route -> !route.isDefaultRoute() && route.matches(Wf150Stream.CAMERA_ADDRESS));
                if (canReachCamera) {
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

    @Override
    protected void onStop() {
        ConnectivityManager.NetworkCallback callback = wifiCallback;
        wifiCallback = null;
        connectivity.unregisterNetworkCallback(callback);
        cameraNetworks.clear();
        cameraNetwork = null;
        stopStream();
        super.onStop();
    }

    private void selectNetwork() {
        if (cameraNetwork != null && cameraNetworks.contains(cameraNetwork)) {
            return;
        }
        Network selected = cameraNetworks.isEmpty() ? null : cameraNetworks.iterator().next();
        if (cameraNetwork != selected) {
            cameraNetwork = selected;
            preferTcp = false;
            restart();
        }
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
