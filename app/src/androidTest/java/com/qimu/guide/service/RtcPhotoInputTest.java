package com.qimu.guide.service;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Queue;

@RunWith(AndroidJUnit4.class)
public final class RtcPhotoInputTest {
    private static final int FRAME_BYTES = 320; // 10 ms, 16 kHz, mono, PCM16

    // 不调用 start()，不创建 RTC 引擎，也没有发送线程消费待测帧。
    private final RtcVoiceChatManager rtc = new RtcVoiceChatManager(
            InstrumentationRegistry.getInstrumentation().getTargetContext());

    @Test public void firstPhotoInputQueuesBothTenMsFramesInOrder() throws Exception {
        assertFalse(rtc.isInputEnabled());
        rtc.enablePhotoInput();
        assertTrue(rtc.isInputEnabled());
        assertFirstPacketIntact();
    }

    @Test public void closingDropsQueuedPartialAndLatePcmBeforeResume() throws Exception {
        rtc.setInputEnabled(true);
        byte[] previous = new byte[FRAME_BYTES + 96];
        Arrays.fill(previous, (byte) 0x11);
        rtc.pushExternalPcm(previous);
        assertEquals(1, frames().size());
        assertEquals(96, pendingBytes());

        rtc.setInputEnabled(false);
        assertFalse(rtc.isInputEnabled());
        assertTrue(frames().isEmpty());
        assertEquals(0, pendingBytes());

        byte[] late = new byte[2 * FRAME_BYTES + 48];
        Arrays.fill(late, (byte) 0x22);
        assertFalse(rtc.pushExternalPcm(late));
        assertTrue(frames().isEmpty());
        assertEquals(0, pendingBytes());

        rtc.enablePhotoInput();
        assertFirstPacketIntact();
    }

    @Test public void partialPacketAloneMustNotSignalFollowupReady() throws Exception {
        rtc.enablePhotoInput();
        assertFalse(rtc.pushExternalPcm(new byte[FRAME_BYTES - 1]));
        assertTrue(frames().isEmpty());
        assertTrue(rtc.pushExternalPcm(new byte[1]));
        assertEquals(1, frames().size());
    }

    private void assertFirstPacketIntact() throws Exception {
        byte[] packet = new byte[2 * FRAME_BYTES];
        for (int i = 0; i < packet.length; i++) packet[i] = (byte) (i * 7 + 3);
        assertTrue(rtc.pushExternalPcm(packet));

        Queue<byte[]> queue = frames();
        assertEquals(2, queue.size());
        assertArrayEquals(Arrays.copyOfRange(packet, 0, FRAME_BYTES), queue.remove());
        assertArrayEquals(Arrays.copyOfRange(packet, FRAME_BYTES, packet.length), queue.remove());
        assertEquals(0, pendingBytes());
    }

    @SuppressWarnings("unchecked")
    private Queue<byte[]> frames() throws Exception {
        Field field = RtcVoiceChatManager.class.getDeclaredField("pcmFrames");
        field.setAccessible(true);
        return (Queue<byte[]>) field.get(rtc);
    }

    private int pendingBytes() throws Exception {
        Field field = RtcVoiceChatManager.class.getDeclaredField("pendingPcmSize");
        field.setAccessible(true);
        return field.getInt(rtc);
    }
}
