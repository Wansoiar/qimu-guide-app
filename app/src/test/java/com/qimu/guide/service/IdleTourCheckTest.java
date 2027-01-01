package com.qimu.guide.service;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class IdleTourCheckTest {
    private final Object tour = new Object();
    private final IdleTourCheck check = new IdleTourCheck("same", tour, "p", "g", 100);
    private final String confirmed = "{\"code\":0,\"data\":{\"session_id\":\"same\",\"idle_ended\":true}}";

    @Test public void requiresSuccessfulMatchingServerResponse() {
        assertTrue(check.confirmed(200, confirmed));
        assertFalse(check.confirmed(404, confirmed));
        assertFalse(check.confirmed(200, confirmed.replace("same", "other")));
        assertFalse(check.confirmed(200, confirmed.replace(":0", ":40310")));
        assertFalse(check.confirmed(200, confirmed.replace("true", "false")));
    }

    @Test public void neverCoerceAStringAnErrorOrAnIncompleteResponse() {
        assertFalse(check.confirmed(200, null));
        assertFalse(check.confirmed(200, "{"));
        assertFalse(check.confirmed(200, "{}"));
        assertFalse(check.confirmed(200, confirmed.replace("true", "\"true\"")));
        assertFalse(check.confirmed(200, confirmed.replace("true", "1")));
        assertFalse(check.confirmed(200, confirmed.replace("true", "null")));
        assertFalse(check.confirmed(200, confirmed.replace("idle_ended", "ended")));
        assertFalse(check.confirmed(200, confirmed.replace(":0", ":\"0\"")));
    }

    @Test public void rejectsLateResponseEvenIfAnOrderIdWasReused() {
        assertTrue(check.stillCurrent("same", tour, "p", "g", 400));
        assertFalse(check.stillCurrent("same", new Object(), "p", "g", 400));
        assertFalse(check.stillCurrent("same", null, "p", "g", 400));
        assertFalse(check.stillCurrent("other", tour, "p", "g", 400));
        assertFalse(check.stillCurrent("same", tour, "p", "g", 10_101));
        assertFalse(check.stillCurrent("same", tour, "q", "g", 400));
        assertFalse(check.stillCurrent("same", tour, "p", "other", 400));
    }

    @Test public void interruptedTourCannotResetANewVisitor() {
        IdleTourCheck previous = new IdleTourCheck("same", null, "p", "g", 0);
        assertTrue(previous.stillCurrent("same", null, "p", "g", 10));
        assertFalse(previous.stillCurrent(null, null, "p", "g", 10));
        assertFalse(previous.stillCurrent("same", tour, "p", "g", 10));
    }

    @Test public void hardwareAddressMustMatchEvenWhenTheServerConfirmed() {
        assertTrue(IdleTourCheck.matchesGlasses("AB:CD", "ab:cd"));
        assertFalse(IdleTourCheck.matchesGlasses("AB:CD", "AB:CE"));
        assertFalse(IdleTourCheck.matchesGlasses("AB:CD", null));
        assertFalse(IdleTourCheck.matchesGlasses(null, null));
        assertFalse(IdleTourCheck.matchesGlasses("", ""));
    }
}
