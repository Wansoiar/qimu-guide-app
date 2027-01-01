package com.qimu.guide.service;

import org.junit.Test;
import static org.junit.Assert.*;

public class ShutterTrialScopeTest {
    private final ShutterTrialScope scope = new ShutterTrialScope();
    private final Object tour = new Object(), glasses = new Object();

    @Test public void supportedAndroidBindsWithoutWaitingForFirmware() {
        assertTrue(scope.bind(31, tour, glasses));
        assertTrue(scope.matches(tour, glasses));
        assertTrue(scope.accept(0));
        scope.clear();
        assertTrue(scope.bind(35, tour, glasses));
        assertTrue(scope.accept(0));
    }

    @Test public void olderAndroidCannotArmTheShutterRoute() {
        assertFalse(scope.bind(30, tour, glasses));
        assertFalse(scope.isBound());
        assertFalse(scope.accept(0));
    }

    @Test public void replacingGlassesInvalidatesOldBindingAndPendingSave() {
        assertTrue(scope.bind(31, tour, glasses));
        assertTrue(scope.accept(0));
        Object replacement = new Object();
        assertTrue(scope.bind(31, tour, replacement));
        assertFalse(scope.matches(tour, glasses));
        assertTrue(scope.matches(tour, replacement));
        assertTrue(scope.accept(500));
        assertFalse(scope.bind(31, tour, null));
        assertFalse(scope.accept(10_000));
    }

    @Test public void resumeKeepsPendingSaveButNewTourGetsFreshState() {
        assertTrue(scope.bind(31, tour, glasses));
        assertTrue(scope.accept(0));
        assertFalse(scope.bind(31, tour, glasses));
        assertFalse(scope.accept(2_000));
        Object newTour = new Object();
        assertTrue(scope.bind(31, newTour, glasses));
        assertFalse(scope.matches(tour, glasses));
        assertTrue(scope.accept(2_001));
        assertTrue(scope.bind(31, newTour, new Object()));
        assertFalse(scope.matches(newTour, glasses));
    }

    @Test public void noTourOrMissingConnectionCannotArm() {
        assertFalse(scope.matches(null, null));
        assertFalse(scope.accept(500_000));
        scope.bind(31, tour, null);
        assertFalse(scope.isBound());
        scope.bind(31, null, glasses);
        assertFalse(scope.isBound());
    }

    @Test public void sameTourAndBleSurviveExpiredOldWindowAndLinkRecreation() {
        scope.bind(31, tour, glasses);
        assertTrue(scope.matches(tour, glasses));
        assertTrue(scope.accept(0));
        scope.mediaChanged(1);
        assertTrue(scope.accept(95_000));
        assertTrue(scope.matches(tour, glasses));
        assertTrue(scope.accept(1_000_000));
        assertFalse(scope.matches(new Object(), glasses));
        assertFalse(scope.matches(tour, new Object()));
        scope.clear();
        assertFalse(scope.matches(tour, glasses));
        assertFalse(scope.accept(1_100_000));
    }

    @Test public void repeatedCountDoesNotFinishOrQueueAnotherShot() {
        scope.bind(31, tour, glasses);
        scope.mediaChanged(4);
        assertTrue(scope.accept(1_000));
        scope.mediaChanged(4);
        assertFalse(scope.accept(3_725));
        scope.mediaChanged(5);
        assertTrue(scope.accept(3_900));
        assertFalse(scope.accept(4_500));
    }

    @Test public void noImmediateDoubleCaptureAndRecoveryAfterMissingNotification() {
        scope.bind(31, tour, glasses);
        assertTrue(scope.accept(0));
        scope.mediaChanged(1);
        assertFalse(scope.accept(999));
        assertTrue(scope.accept(1200));
        assertFalse(scope.accept(6199));
        assertTrue(scope.accept(6200));
    }
}
