package com.qimu.guide.service;

import org.junit.Test;
import static org.junit.Assert.*;

public class ShutterTrialScopeTest {
    private final ShutterTrialScope scope = new ShutterTrialScope();
    private final Object tour = new Object(), glasses = new Object();

    private boolean press(long now) {
        return scope.requestVision(now, false, () -> true);
    }

    @Test public void supportedAndroidBindsWithoutWaitingForFirmware() {
        assertTrue(scope.bind(31, tour, glasses));
        assertTrue(scope.matches(tour, glasses));
        assertTrue(press(0));
        scope.clear();
        assertTrue(scope.bind(35, tour, glasses));
        assertTrue(press(0));
    }

    @Test public void olderAndroidCannotArmTheShutterRoute() {
        assertFalse(scope.bind(30, tour, glasses));
        assertFalse(scope.isBound());
        assertFalse(press(0));
    }

    @Test public void replacingGlassesInvalidatesOldBindingAndDebounce() {
        assertTrue(scope.bind(31, tour, glasses));
        assertTrue(press(0));
        Object replacement = new Object();
        assertTrue(scope.bind(31, tour, replacement));
        assertFalse(scope.matches(tour, glasses));
        assertTrue(scope.matches(tour, replacement));
        assertTrue(press(500));
        assertFalse(scope.bind(31, tour, null));
        assertFalse(press(10_000));
    }

    @Test public void resumeKeepsDebounceButNewTourGetsFreshState() {
        assertTrue(scope.bind(31, tour, glasses));
        assertTrue(press(0));
        assertFalse(scope.bind(31, tour, glasses));
        assertFalse(press(500));
        Object newTour = new Object();
        assertTrue(scope.bind(31, newTour, glasses));
        assertFalse(scope.matches(tour, glasses));
        assertTrue(press(501));
        assertTrue(scope.bind(31, newTour, new Object()));
        assertFalse(scope.matches(newTour, glasses));
    }

    @Test public void noTourOrMissingConnectionCannotArm() {
        assertFalse(scope.matches(null, null));
        assertFalse(press(500_000));
        scope.bind(31, tour, null);
        assertFalse(scope.isBound());
        scope.bind(31, null, glasses);
        assertFalse(scope.isBound());
    }

    @Test public void sameTourAndBleSurviveExpiredOldWindowAndLinkRecreation() {
        scope.bind(31, tour, glasses);
        assertTrue(scope.matches(tour, glasses));
        assertTrue(press(0));
        assertTrue(press(95_000));
        assertTrue(scope.matches(tour, glasses));
        assertTrue(press(1_000_000));
        assertFalse(scope.matches(new Object(), glasses));
        assertFalse(scope.matches(tour, new Object()));
        scope.clear();
        assertFalse(scope.matches(tour, glasses));
        assertFalse(press(1_100_000));
    }

    @Test public void busyVisionNeverQueuesASecondShotEvenAfterFiveSeconds() {
        scope.bind(31, tour, glasses);
        int[] captures = {0};
        ShutterTrialScope.VisionRequest request = () -> { captures[0]++; return true; };
        assertTrue(scope.requestVision(0, false, request));
        assertFalse(scope.requestVision(6_000, true, request));
        assertFalse(scope.requestVision(29_000, true, request));
        assertEquals(1, captures[0]);
        assertTrue(scope.requestVision(29_001, false, request));
        assertEquals(2, captures[0]);
    }

    @Test public void noGalleryNotificationNeededForNextVisionTurn() {
        scope.bind(31, tour, glasses);
        assertTrue(press(0));
        assertFalse(press(999));
        assertTrue(press(1000));
    }

    @Test public void rejectedRequestIsNotRetriedAndDoesNotConsumeNextPress() {
        scope.bind(31, tour, glasses);
        assertFalse(scope.requestVision(0, false, () -> false));
        assertTrue(press(1));
        scope.clear();
        assertFalse(scope.requestVision(10_000, false, () -> {
            throw new AssertionError("cleared tour must not trigger capture");
        }));
    }
}
