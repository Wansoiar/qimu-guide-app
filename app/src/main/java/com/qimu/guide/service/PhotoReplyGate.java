package com.qimu.guide.service;

import java.util.concurrent.atomic.AtomicReference;

/** Only the first audible PCM16 write from the armed playback generation counts. */
final class PhotoReplyGate {
    private final AtomicReference<Runnable> pending = new AtomicReference<>();

    void arm(Runnable callback) {
        pending.set(callback);
    }

    Runnable beforePull() {
        return pending.get();
    }

    void afterWrite(Runnable expected, byte[] pcm, int written) {
        if (expected == null || pending.get() != expected) return;
        // 16-bit little endian. Ignore silence and the low-level noise floor.
        for (int i = 1; i < written; i += 2) {
            int sample = (pcm[i] << 8) | (pcm[i - 1] & 0xff);
            if (Math.abs(sample) >= 64) {
                if (pending.compareAndSet(expected, null)) expected.run();
                return;
            }
        }
    }
}
