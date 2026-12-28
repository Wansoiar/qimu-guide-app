package com.qimu.guide.service;

import static com.qimu.guide.service.TourPlaybackGate.Action.*;
import static org.junit.Assert.*;
import org.junit.Test;

public class TourPlaybackGateTest {
    @Test public void earpieceTransitionDoesNotStartTheGreeting() {
        boolean interim = ScoMicAudioSource.photoRouteReady(true, true, false);
        assertEquals(WAIT, TourPlaybackGate.next(true, true, interim, 700));
        boolean sco = ScoMicAudioSource.photoRouteReady(true, true, true);
        assertEquals(REQUEST_RTC, TourPlaybackGate.next(true, true, sco, 1090));
    }

    @Test public void staleTourCannotStartOrFailANewTour() {
        assertEquals(CANCEL, TourPlaybackGate.next(false, true, true, 1000));
        assertEquals(CANCEL, TourPlaybackGate.next(false, false, false, 6000));
    }

    @Test public void lossOfOriginalGlassesFailsEvenWithScoOn() {
        assertEquals(FAIL, TourPlaybackGate.next(true, false, true, 500));
    }

    @Test public void noRouteHasABoundedWaitAndNeverFallsBackToPhone() {
        assertEquals(WAIT, TourPlaybackGate.next(true, true, false, 3999));
        assertEquals(FAIL, TourPlaybackGate.next(true, true, false, 4000));
    }

    @Test public void connectedRoomStillNeedsExplicitMicIntent() {
        RtcRecoveryController recovery = new RtcRecoveryController();
        recovery.start();
        assertEquals(REQUEST_RTC, TourPlaybackGate.next(true, true, true, 790));
        recovery.interrupt(RtcRecoveryController.Cause.AGENT,
                RtcRecoveryController.Intent.READY, 800);
        recovery.connected();
        assertFalse(recovery.isListeningDesired());
        assertFalse(recovery.shouldResumeAudio(true, true, false));
        recovery.setIntent(RtcRecoveryController.Intent.LISTENING);
        assertTrue(recovery.isListeningDesired());
    }
}
