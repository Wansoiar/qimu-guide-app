package com.qimu.guide.service;

/** Main-thread state scoped to one active tour and BLE connection, not a Telecom link. */
final class ShutterTrialScope {
    private Object tour;
    private Object connection;
    private long sent = -1;
    private int photoCount = -1;
    private boolean saving;

    // GuideLinkTrial uses Android 12 communication routing. Firmware reporting
    // is asynchronous and must not determine the route for an entire tour.
    static boolean supported(int sdk) {
        return sdk >= 31;
    }

    /** Return true only when a fresh media count is needed. */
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
        sent = -1;
        photoCount = -1;
        saving = false;
    }

    void mediaChanged(int count) {
        if (count > photoCount) saving = false;
        photoCount = count;
    }

    // Never queue a photograph to be taken later. A new notification normally
    // arrives in 2–3.4 s. Allow another press after 5 s if the SDK lost it.
    boolean accept(long now) {
        if (!isBound()) return false;
        if (sent >= 0 && now - sent < (saving ? 5000 : 1000)) return false;
        sent = now;
        saving = true;
        return true;
    }
}
