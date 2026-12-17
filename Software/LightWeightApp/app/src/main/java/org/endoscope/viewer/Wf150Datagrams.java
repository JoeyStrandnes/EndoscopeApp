package org.endoscope.viewer;

import java.util.Arrays;

/** Reassembles the two JPEG fragment layouts accepted by the WF150 viewer. */
final class Wf150Datagrams {
    static final int MAX_FRAME = 1 << 20;
    private static final int MAX_FRAGMENTS = 1024;
    private static final long FRAME_TIMEOUT_MS = 500;

    private final Frame[] frames = {new Frame(), new Frame()};

    Frame accept(byte[] packet, int length, long now) {
        if (length < 24) {
            return null;
        }
        if (u8(packet, 0) == 0x66) {
            int total = le32(packet, 4);
            int index = le16(packet, 12);
            int payload = le16(packet, 14);
            if (index >= MAX_FRAGMENTS || total < 4 || total > MAX_FRAME
                    || payload == 0 || payload > length - 24) {
                return null;
            }
            int id = u8(packet, 3);
            Frame frame = find(false, id, now);
            if (frame == null && index != 0) {
                return null;
            }
            if (frame == null) {
                frame = begin(false, id, total, payload, now);
            }
            return append(frame, packet, 24, index, payload, total, false);
        }

        if (length < 51 || le16(packet, 2) != 3) {
            return null;
        }
        int id = le32(packet, 25);
        int total = le32(packet, 29);
        int index = le16(packet, 33) - 1;
        int count = le16(packet, 35);
        int payload = le16(packet, 37);
        if (total < 4 || total > MAX_FRAME || count > MAX_FRAGMENTS
                || index < 0 || index >= count || payload == 0 || payload > length - 51) {
            return null;
        }
        // A final packet can arrive first. Its length and the advertised total
        // still give the spacing between all full-size fragments.
        int stride = index == count - 1 && count > 1 ? (total - payload) / (count - 1) : payload;
        if (stride <= 0 || stride > 3_151 || count != (total + stride - 1) / stride
                || payload != Math.min(stride, total - index * stride)) {
            return null;
        }
        Frame frame = find(true, id, now);
        if (frame == null) {
            frame = begin(true, id, total, stride, now);
        }
        if (frame.stride != stride) {
            return null;
        }
        return append(frame, packet, 51, index, payload, total, le32(packet, 16) == 0);
    }

    private Frame find(boolean extended, int id, long now) {
        for (Frame frame : frames) {
            if (frame.active && frame.extended == extended && frame.id == id
                    && now - frame.started < FRAME_TIMEOUT_MS) {
                return frame;
            }
        }
        return null;
    }

    private Frame begin(boolean extended, int id, int total, int stride, long now) {
        Frame frame = !frames[0].active || (frames[1].active && frames[0].started <= frames[1].started)
                ? frames[0] : frames[1];
        frame.active = true;
        frame.extended = extended;
        frame.id = id;
        frame.total = total;
        frame.stride = stride;
        frame.started = now;
        frame.received = 0;
        Arrays.fill(frame.fragments, false);
        return frame;
    }

    private static Frame append(Frame frame, byte[] packet, int header, int index, int size,
                                int total, boolean invert) {
        int offset = index * frame.stride;
        if (frame.total != total || offset >= total || size != Math.min(frame.stride, total - offset)
                || frame.fragments[index]) {
            return null;
        }
        System.arraycopy(packet, header, frame.bytes, offset, size);
        frame.fragments[index] = true;
        frame.received += size;
        if (frame.received != total) {
            return null;
        }
        frame.active = false;
        if (invert) {
            int key = index + 1;
            int position = (((total ^ key) + total + (~total & 1)) ^ total) % total;
            frame.bytes[position] ^= (byte) 0xff;
        }
        return frame;
    }

    static int jpegLength(byte[] bytes, int size) {
        if (size >= 4 && u8(bytes, 0) == 0xff && u8(bytes, 1) == 0xd8) {
            // Some firmware includes padding after the JPEG end marker.
            for (int end = size - 1; end >= Math.max(3, size - 16); end--) {
                if (u8(bytes, end - 1) == 0xff && u8(bytes, end) == 0xd9) {
                    return end + 1;
                }
            }
        }
        return 0;
    }

    static int u8(byte[] bytes, int offset) {
        return bytes[offset] & 0xff;
    }

    private static int le16(byte[] bytes, int offset) {
        return u8(bytes, offset) | u8(bytes, offset + 1) << 8;
    }

    static int le32(byte[] bytes, int offset) {
        return le16(bytes, offset) | le16(bytes, offset + 2) << 16;
    }

    static final class Frame {
        final byte[] bytes = new byte[MAX_FRAME];
        final boolean[] fragments = new boolean[MAX_FRAGMENTS];
        int total;
        private int id;
        private int stride;
        private int received;
        private long started;
        private boolean extended;
        private boolean active;
    }
}
