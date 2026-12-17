package org.endoscope.viewer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

public class Wf150DeviceInfoTest {
    @Test
    public void readsVoltageAndChargingFromBatteryReply() {
        ByteBuffer reply = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
        reply.putInt(0, 0x10179999);
        reply.putInt(8, 0x10000 | 3900);
        Wf150DeviceInfo.Battery battery = Wf150DeviceInfo.parseBattery(reply.array());
        assertEquals(new Wf150DeviceInfo.Battery(3900, true), battery);
        assertEquals(3, battery.bars());
        assertNull(Wf150DeviceInfo.parseBattery(Arrays.copyOf(reply.array(), 11)));
        reply.putInt(0, 0x10189999);
        assertNull(Wf150DeviceInfo.parseBattery(reply.array()));
    }

    @Test
    public void readsResolutionModesWithTheirFullUnsignedDimensions() {
        ByteBuffer reply = ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN);
        reply.put("RETCMD".getBytes(StandardCharsets.US_ASCII));
        reply.putShort(10, (short) 9);
        reply.putShort(13, (short) 16);
        reply.position(15);
        reply.put((byte) 3);
        addMode(reply, 640, 480, 1);
        addMode(reply, 1280, 720, 1);
        addMode(reply, 1280, 720, 2);

        assertEquals(List.of(new Wf150DeviceInfo.Mode(640, 480), new Wf150DeviceInfo.Mode(1280, 720)),
                Wf150DeviceInfo.parseResolutions(reply.array()));
        assertTrue(Wf150DeviceInfo.parseResolutions(Arrays.copyOf(reply.array(), 30)).isEmpty());
        reply.putShort(10, (short) 10);
        assertTrue(Wf150DeviceInfo.parseResolutions(reply.array()).isEmpty());
    }

    private static void addMode(ByteBuffer reply, int width, int height, int type) {
        reply.putShort((short) width).putShort((short) height).put((byte) type);
    }
}
