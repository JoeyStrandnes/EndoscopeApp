package org.endoscope.viewer;

import android.net.Network;
import android.os.Handler;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** The read-only status queries run independently of preview and capture. */
final class Wf150DeviceInfo implements AutoCloseable {
    private static final int PORT = 50_000;
    private static final int BATTERY_HEADER = 0x10179999;
    private static final int RESOLUTIONS_COMMAND = 9;
    private static final AtomicInteger SEQUENCE = new AtomicInteger(1);
    private static final ScheduledExecutorService WORKER = Executors.newSingleThreadScheduledExecutor(
            task -> new Thread(task, "WF150 device info"));

    record Battery(int millivolts, boolean charging) {
        int bars() {
            if (millivolts >= 4025) return 4;
            if (millivolts >= 3817) return 3;
            if (millivolts >= 3609) return 2;
            return millivolts >= 3500 ? 1 : 0;
        }
    }

    record Mode(int width, int height) {}

    interface Listener {
        void onBattery(Battery battery);
        void onResolutions(List<Mode> sizes);
    }

    private final Network network;
    private final Handler main;
    private final Listener listener;
    private volatile boolean closed;
    private ScheduledFuture<?> batteryJob;
    private ScheduledFuture<?> resolutionJob;

    Wf150DeviceInfo(Network network, Handler main, Listener listener) {
        this.network = network;
        this.main = main;
        this.listener = listener;
    }

    void start() {
        batteryJob = WORKER.scheduleWithFixedDelay(this::pollBattery, 0, 60, TimeUnit.SECONDS);
        resolutionJob = WORKER.schedule(this::readResolutions, 1, TimeUnit.SECONDS);
    }

    private void pollBattery() {
        ByteBuffer request = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        request.putInt(BATTERY_HEADER).putInt(SEQUENCE.getAndIncrement());
        Battery battery = parseBattery(query(request.array(), 400));
        main.post(() -> {
            if (!closed) {
                listener.onBattery(battery);
            }
        });
    }

    private void readResolutions() {
        ByteBuffer request = ByteBuffer.allocate(14).order(ByteOrder.LITTLE_ENDIAN);
        request.put(new byte[]{'S', 'E', 'T', 'C', 'M', 'D'});
        request.putInt(SEQUENCE.getAndIncrement()).putShort((short) RESOLUTIONS_COMMAND);
        List<Mode> modes = parseResolutions(query(request.array(), 500));
        if (modes.isEmpty() && !closed) {
            modes = parseResolutions(query(request.array(), 500));
        }
        List<Mode> reported = modes;
        main.post(() -> {
            if (!closed) {
                listener.onResolutions(reported);
            }
        });
    }

    private byte[] query(byte[] request, int timeout) {
        if (closed) {
            return new byte[0];
        }
        try (DatagramSocket socket = new DatagramSocket(null)) {
            network.bindSocket(socket);
            socket.setSoTimeout(timeout);
            socket.send(new DatagramPacket(request, request.length, Wf150Stream.CAMERA_ADDRESS, PORT));
            DatagramPacket reply = new DatagramPacket(new byte[1024], 1024);
            socket.receive(reply);
            return Wf150Stream.CAMERA_ADDRESS.equals(reply.getAddress())
                    ? java.util.Arrays.copyOf(reply.getData(), reply.getLength()) : new byte[0];
        } catch (IOException | SecurityException error) {
            return new byte[0];
        }
    }

    static Battery parseBattery(byte[] reply) {
        ByteBuffer packet = ByteBuffer.wrap(reply).order(ByteOrder.LITTLE_ENDIAN);
        if (reply.length < 12 || packet.getInt(0) != BATTERY_HEADER) {
            return null;
        }
        int raw = packet.getInt(8);
        int voltage = raw & 0xFFFF;
        return voltage >= 2500 && voltage <= 5500 ? new Battery(voltage, (raw & 0x10000) != 0) : null;
    }

    static List<Mode> parseResolutions(byte[] reply) {
        ByteBuffer packet = ByteBuffer.wrap(reply).order(ByteOrder.LITTLE_ENDIAN);
        if (reply.length < 16 || reply[0] != 'R' || reply[1] != 'E' || reply[2] != 'T'
                || reply[3] != 'C' || reply[4] != 'M' || reply[5] != 'D'
                || packet.getShort(10) != RESOLUTIONS_COMMAND) {
            return Collections.emptyList();
        }
        int length = packet.getShort(13) & 0xFFFF;
        int count = reply[15] & 0xFF;
        if (length > reply.length - 15 || length < 1 + 5 * count) {
            return Collections.emptyList();
        }
        List<Mode> modes = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int offset = 16 + 5 * i;
            int width = packet.getShort(offset) & 0xFFFF;
            int height = packet.getShort(offset + 2) & 0xFFFF;
            if (width > 0 && height > 0) {
                Mode size = new Mode(width, height);
                if (!modes.contains(size)) {
                    modes.add(size);
                }
            }
        }
        return Collections.unmodifiableList(modes);
    }

    @Override
    public void close() {
        closed = true;
        if (batteryJob != null) {
            batteryJob.cancel(false);
        }
        if (resolutionJob != null) {
            resolutionJob.cancel(false);
        }
    }
}
