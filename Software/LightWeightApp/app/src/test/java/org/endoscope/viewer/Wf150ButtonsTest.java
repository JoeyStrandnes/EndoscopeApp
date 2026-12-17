package org.endoscope.viewer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

public class Wf150ButtonsTest {
    @Test
    public void statusRequestMatchesVendorLayout() {
        ByteBuffer request = Wf150Buttons.newRequest();
        request.putInt(6, 0x01020304);
        assertArrayEquals(new byte[]{'S', 'E', 'T', 'C', 'M', 'D', 4, 3, 2, 1,
                (byte) 0x90, 0, 4, 0, 0, 0, 0, 0}, request.array());
    }

    @Test
    public void usesFirstCounterAsBaselineAndSuppressesDuplicates() {
        Wf150Buttons.KeyEvents keys = new Wf150Buttons.KeyEvents();
        assertEquals(0, keys.read(reply(1, 254), 19));
        assertEquals(Wf150Buttons.PHOTO, keys.read(reply(1, 255), 19));
        assertEquals(0, keys.read(reply(1, 255), 19));
        assertEquals(Wf150Buttons.VIDEO, keys.read(reply(2, 0), 19));
    }

    @Test
    public void malformedAndOtherKeyRepliesCannotTriggerCapture() {
        Wf150Buttons.KeyEvents keys = new Wf150Buttons.KeyEvents();
        assertEquals(0, keys.read(reply(1, 7), 19));
        assertEquals(0, keys.read(reply(2, 8), 18));
        byte[] invalid = reply(2, 8);
        invalid[0] = 0;
        assertEquals(0, keys.read(invalid, 19));
        invalid = reply(2, 8);
        invalid[11] = 1;
        assertEquals(0, keys.read(invalid, 19));
        assertEquals(Wf150Buttons.VIDEO, keys.read(reply(2, 8), 19));
        assertEquals(0, keys.read(reply(3, 9), 19));
        assertEquals(0, keys.read(reply(1, 9), 19));
    }

    @Test
    public void holdingTheVideoEventDoesNotProduceASecondToggle() {
        Wf150Buttons.KeyEvents keys = new Wf150Buttons.KeyEvents();
        assertEquals(0, keys.read(reply(0, 100), 19));
        assertEquals(Wf150Buttons.VIDEO, keys.read(reply(2, 101), 19));
        assertEquals(0, keys.read(reply(2, 101), 19));
        assertEquals(0, keys.read(reply(0, 102), 19));
        assertEquals(Wf150Buttons.VIDEO, keys.read(reply(2, 103), 19));
        assertEquals(Wf150Buttons.PHOTO, keys.read(reply(1, 104), 19));
    }

    @Test
    public void twoSeparatePhotoPressesAreDeliveredOnceEach() {
        Wf150Buttons.KeyEvents keys = new Wf150Buttons.KeyEvents();
        assertEquals(0, keys.read(reply(0, 0), 19));
        assertEquals(Wf150Buttons.PHOTO, keys.read(reply(1, 1), 19));
        assertEquals(0, keys.read(reply(1, 1), 19));
        assertEquals(Wf150Buttons.PHOTO, keys.read(reply(1, 2), 19));
        assertEquals(0, keys.read(reply(1, 2), 19));
    }

    private static byte[] reply(int key, int event) {
        byte[] packet = new byte[19];
        System.arraycopy("RETCMD".getBytes(StandardCharsets.US_ASCII), 0, packet, 0, 6);
        packet[10] = (byte) 0x90;
        packet[15] = (byte) key;
        packet[18] = (byte) event;
        return packet;
    }
}
