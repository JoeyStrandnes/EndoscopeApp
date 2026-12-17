package org.endoscope.viewer;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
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
        void onFrame(Wf150Stream source, Bitmap frame, Bitmap previewFrame);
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
                    listener.onFrame(this, bitmap, previewFrame);
                }
            } finally {
                framePending.set(false);
            }
        });
    }

    private static Bitmap upscale(Bitmap frame, Size previewSize) {
        int width = frame.getWidth();
        int height = frame.getHeight();
        if (width < 3 || height < 3 || Math.max(width, height) > MAX_UPSCALED_EDGE
                || Math.min(width, height) > MAX_UPSCALED_SHORT_EDGE) {
            return frame;
        }
        float displayScale = Math.min((float) previewSize.getWidth() / width,
                (float) previewSize.getHeight() / height);
        float boundedScale = Math.min(MAX_SOFTWARE_UPSCALE, Math.min(
                (float) MAX_UPSCALED_EDGE / Math.max(width, height),
                (float) MAX_UPSCALED_SHORT_EDGE / Math.min(width, height)));
        float scale = Math.max(1f, Math.min(displayScale, boundedScale));
        int outputWidth = Math.round(width * scale);
        int outputHeight = Math.round(height * scale);
        Bitmap output = Bitmap.createBitmap(outputWidth, outputHeight, Bitmap.Config.RGB_565);
        new Canvas(output).drawBitmap(frame, null, new Rect(0, 0, outputWidth, outputHeight),
                new Paint(Paint.FILTER_BITMAP_FLAG));
        sharpen(output);
        return output;
    }

    private static void sharpen(Bitmap frame) {
        int width = frame.getWidth();
        int height = frame.getHeight();
        int[] previous = new int[width];
        int[] row = new int[width];
        int[] next = new int[width];
        int[] result = new int[width];
        frame.getPixels(row, 0, width, 0, 0, width, 1);
        frame.getPixels(next, 0, width, 0, 1, width, 1);
        for (int y = 1; y < height - 1; y++) {
            int[] spare = previous;
            previous = row;
            row = next;
            next = spare;
            frame.getPixels(next, 0, width, 0, y + 1, width, 1);
            result[0] = row[0];
            result[width - 1] = row[width - 1];
            for (int x = 1; x < width - 1; x++) {
                int pixel = row[x];
                int left = row[x - 1];
                int right = row[x + 1];
                int top = previous[x];
                int bottom = next[x];
                int green = channel(pixel, 8);
                int a = channel(left, 8);
                int b = channel(right, 8);
                int c = channel(top, 8);
                int d = channel(bottom, 8);
                int low = Math.min(green, Math.min(Math.min(a, b), Math.min(c, d)));
                int high = Math.max(green, Math.max(Math.max(a, b), Math.max(c, d)));
                int gain = Math.max(0, Math.min(24, high - low - 8));
                int detail = (green * 4 - a - b - c - d) * gain / 160;
                int change = Math.max(-14, Math.min(14, detail));
                result[x] = change == 0 ? pixel : 0xff000000
                        | boundedChannel(pixel, left, right, top, bottom, 16, change) << 16
                        | Math.max(low, Math.min(high, green + change)) << 8
                        | boundedChannel(pixel, left, right, top, bottom, 0, change);
            }
            frame.setPixels(result, 0, width, 0, y, width, 1);
        }
    }

    private static int channel(int pixel, int shift) {
        return pixel >>> shift & 255;
    }

    private static int boundedChannel(int pixel, int left, int right, int top, int bottom,
                                      int shift, int change) {
        int center = channel(pixel, shift);
        int a = channel(left, shift);
        int b = channel(right, shift);
        int c = channel(top, shift);
        int d = channel(bottom, shift);
        int low = Math.min(center, Math.min(Math.min(a, b), Math.min(c, d)));
        int high = Math.max(center, Math.max(Math.max(a, b), Math.max(c, d)));
        return Math.max(low, Math.min(high, center + change));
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
