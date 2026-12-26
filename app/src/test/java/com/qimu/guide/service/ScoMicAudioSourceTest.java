package com.qimu.guide.service;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.media.AudioManager;

import org.junit.Test;

public class ScoMicAudioSourceTest {

    @Test public void releaseWaitsForBothFlagAndPhysicalRoute() {
        assertFalse(ScoMicAudioSource.photoRouteReady(false, true, true));
        assertFalse(ScoMicAudioSource.photoRouteReady(false, false, true));
        assertFalse(ScoMicAudioSource.photoRouteReady(false, true, false));
        assertTrue(ScoMicAudioSource.photoRouteReady(false, false, false));
    }

    @Test public void restoreWaitsForBothFlagAndPhysicalRoute() {
        assertFalse(ScoMicAudioSource.photoRouteReady(true, false, false));
        assertFalse(ScoMicAudioSource.photoRouteReady(true, false, true));
        assertFalse(ScoMicAudioSource.photoRouteReady(true, true, false));
        assertTrue(ScoMicAudioSource.photoRouteReady(true, true, true));
    }

    @Test
    public void transientAndDuckLossRemainRecoverable() {
        assertTrue(ScoMicAudioSource.isTransientFocusLoss(
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT));
        assertTrue(ScoMicAudioSource.isTransientFocusLoss(
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK));
    }

    @Test
    public void permanentLossIsNotRecoverable() {
        assertFalse(ScoMicAudioSource.isTransientFocusLoss(AudioManager.AUDIOFOCUS_LOSS));
        assertFalse(ScoMicAudioSource.isTransientFocusLoss(AudioManager.AUDIOFOCUS_GAIN));
    }
}
