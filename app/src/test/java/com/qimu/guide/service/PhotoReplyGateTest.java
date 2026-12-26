package com.qimu.guide.service;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class PhotoReplyGateTest {
    private final PhotoReplyGate gate = new PhotoReplyGate();
    private final AtomicInteger starts = new AtomicInteger();

    @Test public void silenceAndUnwrittenTailDoNotStartTheMic() {
        gate.arm(starts::incrementAndGet);
        Runnable frame = gate.beforePull();
        byte[] pcm = {0, 0, 63, 0, -63, -1, 0, 1};
        gate.afterWrite(frame, pcm, -1);
        gate.afterWrite(frame, pcm, 0);
        gate.afterWrite(frame, pcm, 7);
        assertEquals(0, starts.get());
        gate.afterWrite(frame, pcm, 8);
        gate.afterWrite(frame, pcm, 8);
        assertEquals(1, starts.get());
        assertNull(gate.beforePull());
    }

    @Test public void cancelledAndPreviousTurnsCannotUnpauseANewCapture() {
        byte[] speech = {0, -128};
        Runnable before = gate.beforePull();
        gate.arm(starts::incrementAndGet);
        Runnable stale = gate.beforePull();
        gate.arm(null);
        gate.afterWrite(stale, speech, 2);
        gate.arm(starts::incrementAndGet);
        gate.afterWrite(before, speech, 2);
        gate.afterWrite(stale, speech, 2);
        assertEquals(0, starts.get());
        gate.afterWrite(gate.beforePull(), speech, 2);
        assertEquals(1, starts.get());
    }

    @Test public void manualInterruptMatchesVoiceChatControlProtocol() {
        ByteBuffer frame = ByteBuffer.wrap(RtcVoiceChatManager.photoInterruptFrame());
        assertEquals(0x6374726c, frame.getInt()); // ctrl, big-endian
        int length = frame.getInt();
        assertEquals(length, frame.remaining());
        assertEquals("{\"Command\":\"interrupt\"}", StandardCharsets.UTF_8.decode(frame).toString());
    }
}
