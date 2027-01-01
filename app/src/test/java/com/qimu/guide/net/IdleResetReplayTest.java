package com.qimu.guide.net;

import static org.junit.Assert.*;

import android.content.SharedPreferences;

import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

/** Multiple manager instances share only the simulated durable preference file. */
public final class IdleResetReplayTest {
    private final Map<String, Object> stored = new HashMap<>();
    private boolean failCommit;

    private TourSessionManager launch() {
        SharedPreferences prefs = (SharedPreferences) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getString":
                        case "getBoolean":
                            return stored.get(args[0]) != null ? stored.get(args[0]) : args[1];
                        case "edit": return editor();
                        default: throw new AssertionError(method.getName());
                    }
                });
        TourSessionManager manager = new TourSessionManager();
        manager.initialize(prefs);
        return manager;
    }

    private SharedPreferences.Editor editor() {
        Map<String, Object> changes = new HashMap<>();
        return (SharedPreferences.Editor) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{SharedPreferences.Editor.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "putString":
                        case "putBoolean":
                        case "remove":
                            changes.put((String) args[0], args.length == 2 ? args[1] : null);
                            return proxy;
                        case "commit":
                            if (failCommit) return false;
                            stored.putAll(changes);
                            return true;
                        case "apply":
                            stored.putAll(changes);
                            return null;
                        default: throw new AssertionError(method.getName());
                    }
                });
    }

    private TourSessionManager start() {
        TourSessionManager manager = launch();
        assertTrue(manager.beginSession(manager.beginSessionRequest(), "first", "", "v", "venue", "AB:CD"));
        return manager;
    }

    @Test public void manualReturnDoesNotTrustTheGlassesConnectedWhenOpeningTheDialog() {
        TourSessionManager active = start();
        assertTrue(active.matchesTourGlasses("first", "ab:cd"));
        assertFalse(active.matchesTourGlasses("first", "AB:CE"));
        assertFalse(active.matchesTourGlasses("first", null));
        assertFalse(active.matchesTourGlasses("another", "AB:CD"));
        assertTrue(active.completeSession("first", true));
        assertNull(active.boundGlasses("first"));
    }

    @Test public void onlyTheOriginalGlassesMayCompleteAnInterruptedReturn() {
        assertTrue(start().completeSession("first", false, true));
        TourSessionManager afterRestart = launch();
        assertTrue(afterRestart.matchesTourGlasses("first", "AB:CD"));
        assertFalse(afterRestart.matchesTourGlasses("first", "AB:CE"));
        assertTrue(afterRestart.forgetLastSession("first", true));
        assertNull(afterRestart.boundGlasses("first"));
    }

    @Test public void crashAfterResetDispatchCannotSendAnotherReset() {
        TourSessionManager first = start();
        assertTrue(first.markIdleResetSent("first"));
        assertFalse(first.markIdleResetSent("first"));
        TourSessionManager next = launch();
        assertTrue(next.hasCleanupWarning());
        assertFalse(next.maySyncIdleReturn("first"));
        assertFalse(next.markIdleResetSent("first"));
        assertEquals(-1, next.beginSessionRequest());
        next.clearCleanupWarning();
        assertNull(next.lastSessionId());
        assertTrue(next.beginSession(next.beginSessionRequest(), "second", "", "v", "venue"));
        assertFalse(next.markIdleResetSent("first"));
        assertTrue(next.markIdleResetSent("second"));
    }

    @Test public void noResetAttemptKeepsAnOfflineReturnRetryableUntilConfirmed() {
        TourSessionManager first = start();
        assertTrue(first.completeSession("first", false, true));
        TourSessionManager next = launch();
        assertFalse(next.isActive());
        assertTrue(next.hasCleanupWarning());
        assertFalse(next.forgetLastSession("other", true));
        assertTrue(next.hasCleanupWarning());
        assertTrue(next.maySyncIdleReturn("first"));
        assertTrue(next.markIdleResetSent("first"));
        assertTrue(next.forgetLastSession("first", true));
        assertFalse(next.hasCleanupWarning());
        assertNull(next.lastSessionId());
        assertFalse(next.maySyncIdleReturn("first"));
    }

    @Test public void upgradedTourWithAlbumRequiresExplicitManualReturn() {
        stored.put("active_marker", true);
        stored.put("session_id", "old");
        TourSessionManager legacy = launch();
        assertTrue(legacy.isLegacyExportTour("old"));
        assertFalse(legacy.maySyncIdleReturn("old"));
        assertTrue(legacy.forgetLastSession("old", true));
        assertTrue(legacy.beginSession(legacy.beginSessionRequest(), "new", "", "v", "venue"));
        assertFalse(legacy.isLegacyExportTour("new"));
        assertTrue(legacy.maySyncIdleReturn("new"));
    }

    @Test public void storageFailureAndLateCleanupAreNotAuthorizations() {
        TourSessionManager first = start();
        failCommit = true;
        assertFalse(first.markIdleResetSent("first"));
        first.clearCleanupWarning();
        assertFalse(first.forgetLastSession("first", true));
        assertTrue(first.isActive());
        assertEquals("first", first.lastSessionId());
        assertFalse(first.completeSession("other", true));
        assertTrue(first.completeSession("first", true));
        assertFalse(first.maySyncIdleReturn("first"));
    }
}
