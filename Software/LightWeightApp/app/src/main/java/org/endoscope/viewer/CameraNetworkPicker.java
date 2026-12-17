package org.endoscope.viewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

final class CameraNetworkPicker {
    private static final long SCAN_TIMEOUT_MS = 8_000;

    record NetworkChoice(String ssid, String bssid, boolean protectedByWpa2) {}

    private enum Security { OPEN, WPA2, UNSUPPORTED }

    @SuppressWarnings("deprecation") // startScan is the foreground Wi-Fi scan API.
    static AlertDialog show(Activity activity, WifiManager wifi, Consumer<NetworkChoice> select) {
        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        LayoutInflater inflater = LayoutInflater.from(builder.getContext());
        View content = inflater.inflate(R.layout.dialog_network_picker, null);
        ListView list = content.findViewById(R.id.networks);
        NetworkRows rows = new NetworkRows(inflater);
        list.setAdapter(rows);
        Handler main = new Handler(Looper.getMainLooper());
        Runnable finishScan = () -> refresh(wifi, rows, content, false);

        AlertDialog dialog = builder
                .setTitle(R.string.choose_network)
                .setView(content)
                .setNeutralButton(R.string.scan_again, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        list.setOnItemClickListener((parent, view, position, id) -> {
            NetworkChoice choice = rows.getItem(position);
            dialog.dismiss();
            select.accept(choice);
        });

        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                main.removeCallbacks(finishScan);
                finishScan.run();
            }
        };
        IntentFilter filter = new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        if (Build.VERSION.SDK_INT >= 33) {
            activity.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            activity.registerReceiver(receiver, filter);
        }
        dialog.setOnDismissListener(ignored -> {
            main.removeCallbacks(finishScan);
            activity.unregisterReceiver(receiver);
        });

        Runnable scan = () -> {
            main.removeCallbacks(finishScan);
            boolean scanning;
            try {
                scanning = wifi.startScan();
            } catch (SecurityException error) {
                scanning = false;
            }
            refresh(wifi, rows, content, scanning);
            if (scanning) {
                main.postDelayed(finishScan, SCAN_TIMEOUT_MS);
            }
        };
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> scan.run());
        scan.run();
        return dialog;
    }

    @SuppressWarnings("deprecation") // ScanResult.SSID also supports Android 10–12.
    private static void refresh(WifiManager wifi, NetworkRows rows, View content, boolean scanning) {
        List<ScanResult> results;
        try {
            results = new ArrayList<>(wifi.getScanResults());
        } catch (SecurityException error) {
            rows.clear();
            showResults(content, 0, R.string.location_permission_missing, false);
            return;
        }
        results.sort(Comparator.comparingInt((ScanResult result) -> result.level).reversed());
        Map<String, NetworkChoice> strongestBySsid = new LinkedHashMap<>();
        for (ScanResult result : results) {
            if (result.SSID == null || result.SSID.trim().isEmpty()) {
                continue;
            }
            Security security = securityType(result);
            if (security != Security.UNSUPPORTED) {
                strongestBySsid.putIfAbsent(result.SSID, new NetworkChoice(result.SSID, result.BSSID,
                        security == Security.WPA2));
            }
        }
        List<NetworkChoice> choices = new ArrayList<>(strongestBySsid.values());
        choices.sort(Comparator.comparing(choice -> !choice.ssid().toLowerCase(Locale.ROOT)
                .startsWith("wifi cam")));
        rows.setNotifyOnChange(false);
        rows.clear();
        rows.addAll(choices);
        rows.notifyDataSetChanged();
        showResults(content, choices.size(),
                scanning ? R.string.scanning_networks : R.string.empty_networks, scanning);
    }

    private static void showResults(View content, int count, int message, boolean scanning) {
        ListView list = content.findViewById(R.id.networks);
        View panel = content.findViewById(R.id.scan_status_panel);
        View progress = content.findViewById(R.id.scan_progress);
        TextView status = content.findViewById(R.id.scan_status);
        int screenHeight = content.getResources().getConfiguration().screenHeightDp;
        int maxHeight = Math.min(289, Math.max(100, screenHeight / 2));
        list.getLayoutParams().height = Math.round(Math.min(maxHeight, count * 73)
                * content.getResources().getDisplayMetrics().density);
        list.setVisibility(count == 0 ? View.GONE : View.VISIBLE);
        list.requestLayout();
        panel.setVisibility(scanning || count == 0 ? View.VISIBLE : View.GONE);
        progress.setVisibility(scanning ? View.VISIBLE : View.GONE);
        status.setText(message);
    }

    private static final class NetworkRows extends ArrayAdapter<NetworkChoice> {
        private final LayoutInflater inflater;

        NetworkRows(LayoutInflater inflater) {
            super(inflater.getContext(), R.layout.row_wifi_network);
            this.inflater = inflater;
        }

        @Override
        public View getView(int position, View recycled, ViewGroup parent) {
            View row = recycled != null ? recycled : inflater.inflate(R.layout.row_wifi_network, parent, false);
            NetworkChoice choice = getItem(position);
            TextView name = row.findViewById(R.id.network_name);
            TextView security = row.findViewById(R.id.network_security);
            name.setText(choice.ssid());
            security.setText(choice.protectedByWpa2() ? R.string.network_wpa2 : R.string.network_open);
            return row;
        }
    }

    private static Security securityType(ScanResult result) {
        if (Build.VERSION.SDK_INT >= 33) {
            int[] types = result.getSecurityTypes();
            if (Arrays.stream(types).anyMatch(type -> type == WifiInfo.SECURITY_TYPE_PSK)) {
                return Security.WPA2;
            }
            if (Arrays.stream(types).anyMatch(type -> type == WifiInfo.SECURITY_TYPE_OPEN)) {
                return Security.OPEN;
            }
            return Security.UNSUPPORTED;
        }
        String capabilities = result.capabilities;
        if (capabilities.contains("WPA2-PSK") || capabilities.contains("RSN-PSK")) {
            return Security.WPA2;
        }
        return capabilities.matches("(?:\\[(?:ESS|WPS)\\])*")
                ? Security.OPEN : Security.UNSUPPORTED;
    }
}
