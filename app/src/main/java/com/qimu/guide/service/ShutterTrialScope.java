package com.qimu.guide.service;

/** Main-thread state scoped to one active tour and BLE connection, not a Telecom link. */
final class ShutterTrialScope {
    private Object tour;
    private Object connection;
    private long lastAccepted = -1;

    interface VisionRequest {
        boolean start();
    }

    // GuideLinkTrial uses Android 12 communication routing. Firmware reporting
    // is asynchronous and must not determine the route for an entire tour.
    static boolean supported(int sdk) {
        return sdk >= 31;
    }

    /** Return true only for a new tour or device binding. */
    boolean bind(int sdk, Object currentTour, Object currentConnection) {
        if (!supported(sdk) || currentTour == null || currentConnection == null) {
            clear();
            return false;
        }
        if (matches(currentTour, currentConnection)) return false;
        clear();
        tour = currentTour;
        connection = currentConnection;
        return true;
    }

    boolean matches(Object currentTour, Object currentConnection) {
        return tour != null && tour == currentTour && connection == currentConnection;
    }

    boolean isBound() { return tour != null; }

    void clear() {
        tour = connection = null;
        lastAccepted = -1;
    }

    // AI photos return over BLE and do not require a gallery count change.
    // The shared capture reservation, not a timer, owns the lifetime of a turn.
    boolean requestVision(long now, boolean busy, VisionRequest request) {
        if (!isBound() || busy || (lastAccepted >= 0 && now - lastAccepted < 1000L)) {
            return false;
        }
        if (!request.start()) return false;
        lastAccepted = now;
        return true;
    }
}
