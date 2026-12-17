package org.endoscope.viewer;

import android.net.Network;
import android.os.Handler;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntConsumer;

final class Wf150Buttons implements AutoCloseable {
    static final int PHOTO = 1;
    static final int VIDEO = 2;
    private static final int COMMAND_PORT = 50_000;
    private static final int POLL_DELAY_MS = 200;
    private static final int RESPONSE_TIMEOUT_MS = 250;
    private static final ExecutorService RECEIVER = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "WF150 buttons"));

    private final Network network;
    private final Handler main;
    private final IntConsumer listener;
    private volatile boolean closed;
    private Future<?> job;

    Wf150Buttons(Network network, Handler main, IntConsumer listener) {
        this.network = network;
        this.main = main;
        this.listener = listener;
    }

    void start() {
        job = RECEIVER.submit(this::poll);
    }

    private void poll() {
        KeyEvents events = new KeyEvents();
        ByteBuffer request = newRequest();
        DatagramPacket query = new DatagramPacket(request.array(), request.capacity(),
                Wf150Stream.CAMERA_ADDRESS, COMMAND_PORT);
        byte[] incoming = new byte[1024];
        DatagramPacket reply = new DatagramPacket(incoming, incoming.length);
        int sequence = 0;
        while (!closed && !Thread.currentThread().isInterrupted()) {
            request.putInt(6, ++sequence);
            try (DatagramSocket socket = new DatagramSocket(null)) {
                network.bindSocket(socket);
                socket.setSoTimeout(RESPONSE_TIMEOUT_MS);
                socket.send(query);
                reply.setLength(incoming.length);
                socket.receive(reply);
                if (Wf150Stream.CAMERA_ADDRESS.equals(reply.getAddress())) {
                    int event = events.read(incoming, reply.getLength());
                    if (event != 0) {
                        main.post(() -> {
                            if (!closed) {
                                listener.accept(event);
                            }
                        });
                    }
                }
            } catch (IOException ignored) {
                // Some firmware does not answer key queries, even while preview works.
            }
            try {
                Thread.sleep(POLL_DELAY_MS);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    static ByteBuffer newRequest() {
        ByteBuffer request = ByteBuffer.allocate(18).order(ByteOrder.LITTLE_ENDIAN);
        request.put("SETCMD".getBytes(StandardCharsets.US_ASCII));
        request.putShort(10, (short) 0x90);
        request.putShort(12, (short) 4);
        return request;
    }

    @Override
    public void close() {
        closed = true;
        if (job != null) {
            job.cancel(true);
        }
    }

    static final class KeyEvents {
        private static final byte[] REPLY = "RETCMD".getBytes(StandardCharsets.US_ASCII);
        private int lastEvent = -1;

        int read(byte[] packet, int length) {
            if (length < 19 || packet[10] != (byte) 0x90 || packet[11] != 0) {
                return 0;
            }
            for (int i = 0; i < REPLY.length; i++) {
                if (packet[i] != REPLY[i]) {
                    return 0;
                }
            }
            int current = packet[18] & 0xff;
            int previous = lastEvent;
            lastEvent = current;
            if (previous < 0 || current == previous) {
                return 0;
            }
            int key = packet[15] & 0xff;
            return key == PHOTO || key == VIDEO ? key : 0;
        }
    }
}
