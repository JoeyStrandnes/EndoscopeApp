package org.endoscope.viewer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

public class Wf150DatagramsTest {
    private static final byte[] JPEG = {(byte) 0xff, (byte) 0xd8, 1, 2, 3, 4, 5, 6,
            (byte) 0xff, (byte) 0xd9};

    @Test
    public void compactReassemblesInterleavedAndOutOfOrderFragments() {
        Wf150Datagrams receiver = new Wf150Datagrams();
        byte[] first = compact(255, 0, 0, 4);
        assertNull(receiver.accept(first, first.length, 0));
        byte[] other = compact(0, 0, 0, 4);
        assertNull(receiver.accept(other, other.length, 1));
        byte[] last = compact(255, 2, 8, 2);
        assertNull(receiver.accept(last, last.length, 2));
        assertNull(receiver.accept(last, last.length, 3));
        byte[] middle = compact(255, 1, 4, 4);
        Wf150Datagrams.Frame result = receiver.accept(middle, middle.length, 4);
        assertNotNull(result);
        assertArrayEquals(JPEG, Arrays.copyOf(result.bytes, result.total));
    }

    @Test
    public void extendedReassemblesWhenLastFragmentArrivesFirst() {
        Wf150Datagrams receiver = new Wf150Datagrams();
        byte[] last = extended(2, 8, 2);
        assertNull(receiver.accept(last, last.length, 0));
        byte[] middle = extended(1, 4, 4);
        assertNull(receiver.accept(middle, middle.length, 1));
        byte[] first = extended(0, 0, 4);
        Wf150Datagrams.Frame result = receiver.accept(first, first.length, 2);
        assertNotNull(result);
        assertArrayEquals(JPEG, Arrays.copyOf(result.bytes, result.total));
    }

    @Test
    public void rejectsTruncatedFragmentsAndExpiresIncompleteFrames() {
        Wf150Datagrams receiver = new Wf150Datagrams();
        byte[] first = compact(12, 0, 0, 4);
        assertNull(receiver.accept(first, first.length - 1, 0));
        assertNull(receiver.accept(first, first.length, 1));
        byte[] middle = compact(12, 1, 4, 4);
        assertNull(receiver.accept(middle, middle.length, 1_000));
        byte[] last = compact(12, 2, 8, 2);
        assertNull(receiver.accept(last, last.length, 1_001));
    }

    @Test
    public void jpegLengthTrimsPadding() {
        assertEquals(JPEG.length, Wf150Datagrams.jpegLength(Arrays.copyOf(JPEG, 16), 16));
        assertEquals(0, Wf150Datagrams.jpegLength(JPEG, JPEG.length - 2));
    }

    private static byte[] compact(int id, int index, int start, int count) {
        ByteBuffer packet = packet(24 + count);
        packet.put(0, (byte) 0x66);
        packet.put(3, (byte) id);
        packet.putInt(4, JPEG.length);
        packet.putShort(12, (short) index);
        packet.putShort(14, (short) count);
        packet.position(24);
        packet.put(JPEG, start, count);
        return packet.array();
    }

    private static byte[] extended(int index, int start, int count) {
        ByteBuffer packet = packet(51 + count);
        packet.putShort(2, (short) 3);
        packet.putInt(16, 1);
        packet.putInt(25, 23);
        packet.putInt(29, JPEG.length);
        packet.putShort(33, (short) (index + 1));
        packet.putShort(35, (short) 3);
        packet.putShort(37, (short) count);
        packet.position(51);
        packet.put(JPEG, start, count);
        return packet.array();
    }

    private static ByteBuffer packet(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }
}
