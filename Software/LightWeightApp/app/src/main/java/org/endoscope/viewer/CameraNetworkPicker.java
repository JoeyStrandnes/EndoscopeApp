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
import android.view.View;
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
        View content = activity.getLayoutInflater().inflate(R.layout.dialog_network_picker, null);
        ListView list = content.findViewById(R.id.networks);
        TextView status = content.findViewById(R.id.scan_status);
        int screenHeight = activity.getResources().getConfiguration().screenHeightDp;
        int height = Math.min(280, Math.max(100, screenHeight / 2));
        list.getLayoutParams().height = Math.round(
                height * activity.getResources().getDisplayMetrics().density);
        list.setEmptyView(status);
        ArrayAdapter<String> rows = new ArrayAdapter<>(activity, android.R.layout.simple_list_item_1);
        list.setAdapter(rows);
        List<NetworkChoice> choices = new ArrayList<>();
        Handler main = new Handler(Looper.getMainLooper());
        Runnable finishScan = () -> refresh(activity, wifi, choices, rows, status, false);

        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.choose_network)
                .setView(content)
                .setNeutralButton(R.string.scan_again, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        list.setOnItemClickListener((parent, view, position, id) -> {
            NetworkChoice choice = choices.get(position);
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
            refresh(activity, wifi, choices, rows, status, scanning);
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
    private static void refresh(Activity activity, WifiManager wifi, List<NetworkChoice> choices,
                                ArrayAdapter<String> rows, TextView status, boolean scanning) {
        List<ScanResult> results;
        try {
            results = new ArrayList<>(wifi.getScanResults());
        } catch (SecurityException error) {
            choices.clear();
            rows.clear();
            status.setText(R.string.location_permission_missing);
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
        choices.clear();
        choices.addAll(strongestBySsid.values());
        choices.sort(Comparator.comparing(choice -> !choice.ssid().toLowerCase(Locale.ROOT)
                .startsWith("wifi cam")));
        List<String> labels = new ArrayList<>();
        for (NetworkChoice choice : choices) {
            labels.add(choice.protectedByWpa2()
                    ? activity.getString(R.string.secured_network, choice.ssid()) : choice.ssid());
        }
        rows.setNotifyOnChange(false);
        rows.clear();
        rows.addAll(labels);
        rows.notifyDataSetChanged();
        status.setText(scanning ? R.string.scanning_networks : R.string.empty_networks);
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
