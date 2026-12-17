package org.endoscope.viewer;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Network;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import android.util.Size;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.PushbackInputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

final class Wf150Stream implements AutoCloseable {
    static final InetAddress CAMERA_ADDRESS = cameraAddress();
    private static final int UDP_PORT = 8030;
    private static final int TCP_PORT = 7060;
    private static final int KEEPALIVE_MS = 600;
    private static final int FRAME_TIMEOUT_MS = 4_000;
    private static final int MAX_TCP_FRAME = 2 << 20;
    private static final float MAX_SOFTWARE_UPSCALE = 1.5f;
    private static final int MAX_UPSCALED_EDGE = 1920;
    private static final int MAX_UPSCALED_SHORT_EDGE = 1080;
    private static final byte[] FRAME_START = "BoundaryS".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] FRAME_END = "BoundaryE".getBytes(StandardCharsets.US_ASCII);
    private static final ExecutorService RECEIVER = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "WF150 preview"));

    interface Listener {
        void onFrame(Wf150Stream source, Bitmap frame);
        void onDisconnected(Wf150Stream source);
    }

    private final Network network;
    private final Handler main;
    private final Listener listener;
    private final AtomicBoolean framePending = new AtomicBoolean();
    private volatile Socket tcpSocket;
    private volatile boolean closed;
    private volatile Size softwareUpscaleSize;
    private long lastFrame;
    final boolean tcp;

    Wf150Stream(Network network, Handler main, Listener listener, boolean tcp) {
        this.network = network;
        this.main = main;
        this.listener = listener;
        this.tcp = tcp;
    }

    void setSoftwareUpscaleSize(Size previewSize) {
        softwareUpscaleSize = previewSize;
    }

    void start() {
        RECEIVER.execute(() -> {
            if (closed) {
                return;
            }
            lastFrame = SystemClock.elapsedRealtime();
            try {
                if (tcp) {
                    receiveTcp();
                } else {
                    receiveUdp();
                }
            } catch (IOException | SecurityException error) {
                if (!closed) {
                    Log.d("WF150", tcp ? "TCP preview ended" : "UDP preview ended", error);
                }
            } finally {
                if (!closed) {
                    main.post(() -> listener.onDisconnected(this));
                }
            }
        });
    }

    private void receiveUdp() throws IOException {
        try (DatagramSocket socket = new DatagramSocket(null)) {
            network.bindSocket(socket);
            socket.bind(new InetSocketAddress(0));
            socket.setSoTimeout(200);
            socket.setReceiveBufferSize(256 * 1024);
            byte[] data = new byte[3_152];
            DatagramPacket packet = new DatagramPacket(data, data.length);
            Wf150Datagrams frames = new Wf150Datagrams();
            int port = UDP_PORT;
            long nextKeepalive = 0;
            try {
                while (!closed) {
                    long now = SystemClock.elapsedRealtime();
                    checkFrameTimeout(now);
                    if (now >= nextKeepalive) {
                        command(socket, port, 1);
                        nextKeepalive = now + KEEPALIVE_MS;
                    }
                    packet.setLength(data.length);
                    try {
                        socket.receive(packet);
                    } catch (SocketTimeoutException ignored) {
                        continue;
                    }
                    if (!CAMERA_ADDRESS.equals(packet.getAddress())) {
                        continue;
                    }
                    port = packet.getPort();
                    Wf150Datagrams.Frame frame = frames.accept(data, packet.getLength(), now);
                    if (frame != null) {
                        decode(frame.bytes, frame.total);
                    }
                }
            } finally {
                try {
                    command(socket, port, 2);
                } catch (IOException ignored) {
                    // The camera network may have disappeared.
                }
            }
        }
    }

    private static void command(DatagramSocket socket, int port, int operation) throws IOException {
        byte[] data = new byte[24];
        data[0] = (byte) 0x99;
        data[1] = (byte) 0x99;
        data[2] = (byte) operation;
        socket.send(new DatagramPacket(data, data.length, CAMERA_ADDRESS, port));
    }

    private void receiveTcp() throws IOException {
        try (Socket socket = new Socket()) {
            tcpSocket = socket;
            if (closed) {
                return;
            }
            network.bindSocket(socket);
            socket.connect(new InetSocketAddress(CAMERA_ADDRESS, TCP_PORT), 2_000);
            socket.setSoTimeout(FRAME_TIMEOUT_MS);
            try (PushbackInputStream input = new PushbackInputStream(
                    new BufferedInputStream(socket.getInputStream(), 32 * 1024), FRAME_START.length)) {
                byte[] prefix = new byte[FRAME_START.length];
                readFully(input, prefix, prefix.length);
                input.unread(prefix);
                if (Arrays.equals(prefix, FRAME_START)) {
                    receiveWrappedJpeg(input);
                } else {
                    receiveRawJpeg(input);
                }
            }
        } finally {
            tcpSocket = null;
        }
    }

    private void receiveWrappedJpeg(PushbackInputStream input) throws IOException {
        byte[] frame = new byte[MAX_TCP_FRAME];
        byte[] boundary = new byte[FRAME_START.length];
        byte[] header = new byte[32];
        while (!closed) {
            checkFrameTimeout(SystemClock.elapsedRealtime());
            readFully(input, boundary, boundary.length);
            if (!Arrays.equals(boundary, FRAME_START)) {
                throw new IOException("Unexpected TCP frame start");
            }
            readFully(input, header, header.length);
            int size = 0;
            for (int i = 0; i < 4; i++) {
                size |= Wf150Datagrams.u8(header, i + 4) << (i * 8);
            }
            if (size <= 0 || size > frame.length) {
                throw new IOException("Invalid TCP frame length");
            }
            readFully(input, frame, size);
            readFully(input, boundary, boundary.length);
            if (!Arrays.equals(boundary, FRAME_END)) {
                throw new IOException("Unexpected TCP frame end");
            }
            if (header[1] == 0) {
                frame[size / 2] ^= (byte) 0xff;
                decode(frame, size);
            }
        }
    }

    private void receiveRawJpeg(PushbackInputStream input) throws IOException {
        byte[] frame = new byte[MAX_TCP_FRAME];
        byte[] chunk = new byte[32 * 1024];
        int size = 0;
        int previous = 0;
        while (!closed) {
            checkFrameTimeout(SystemClock.elapsedRealtime());
            int read = input.read(chunk);
            if (read < 0) {
                throw new EOFException("Camera closed the preview");
            }
            for (int i = 0; i < read; i++) {
                int next = Wf150Datagrams.u8(chunk, i);
                if (size == 0) {
                    if (previous == 0xff && next == 0xd8) {
                        frame[0] = (byte) 0xff;
                        frame[1] = (byte) 0xd8;
                        size = 2;
                    }
                } else {
                    frame[size++] = chunk[i];
                    if (previous == 0xff && next == 0xd9) {
                        decode(frame, size);
                        size = 0;
                    } else if (size == frame.length) {
                        size = 0;
                    }
                }
                previous = next;
            }
        }
    }

    private void readFully(PushbackInputStream input, byte[] bytes, int size) throws IOException {
        int offset = 0;
        while (offset < size) {
            checkFrameTimeout(SystemClock.elapsedRealtime());
            int read = input.read(bytes, offset, size - offset);
            if (read < 0) {
                throw new EOFException("Camera closed the preview");
            }
            offset += read;
        }
    }

    private void decode(byte[] jpeg, int size) {
        int length = Wf150Datagrams.jpegLength(jpeg, size);
        if (closed || length == 0 || !framePending.compareAndSet(false, true)) {
            return;
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(jpeg, 0, length, options);
        if (options.outWidth < 1 || options.outWidth > 4096
                || options.outHeight < 1 || options.outHeight > 4096
                || options.outWidth * options.outHeight > 9_000_000) {
            framePending.set(false);
            return;
        }
        options.inJustDecodeBounds = false;
        options.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap bitmap = BitmapFactory.decodeByteArray(jpeg, 0, length, options);
        if (bitmap == null) {
            framePending.set(false);
            return;
        }
        Size previewSize = softwareUpscaleSize;
        Bitmap previewFrame = previewSize == null ? bitmap : upscale(bitmap, previewSize);
        lastFrame = SystemClock.elapsedRealtime();
        main.post(() -> {
            try {
                if (!closed) {
                    listener.onFrame(this, previewFrame);
                }
            } finally {
                framePending.set(false);
            }
        });
    }

    private static Bitmap upscale(Bitmap frame, Size previewSize) {
        int width = frame.getWidth();
        int height = frame.getHeight();
        float displayScale = Math.min((float) previewSize.getWidth() / width,
                (float) previewSize.getHeight() / height);
        float boundedScale = Math.min(MAX_SOFTWARE_UPSCALE, Math.min(
                (float) MAX_UPSCALED_EDGE / Math.max(width, height),
                (float) MAX_UPSCALED_SHORT_EDGE / Math.min(width, height)));
        float scale = Math.min(displayScale, boundedScale);
        if (scale <= 1f) {
            return frame;
        }
        return Bitmap.createScaledBitmap(frame, Math.round(width * scale),
                Math.round(height * scale), true);
    }

    private void checkFrameTimeout(long now) throws SocketTimeoutException {
        if (now - lastFrame >= FRAME_TIMEOUT_MS) {
            throw new SocketTimeoutException("No complete JPEG from the WF150");
        }
    }

    @Override
    public void close() {
        closed = true;
        Socket socket = tcpSocket;
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // Closing still invalidates this session and its callbacks.
            }
        }
    }

    private static InetAddress cameraAddress() {
        try {
            return InetAddress.getByAddress(new byte[]{(byte) 192, (byte) 168, 10, 123});
        } catch (UnknownHostException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
