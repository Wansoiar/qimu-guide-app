package com.qimu.guide.service;

/** Main-thread photo lifecycle. A connected SCO output is not permission to record. */
final class PhotoAudioTurn {
    enum Phase { IDLE, CAPTURING, RECOGNIZING, WAITING_FOR_SPEECH, RESUMING }

    private int generation;
    private Phase phase = Phase.IDLE;

    int begin() {
        phase = Phase.CAPTURING;
        return ++generation;
    }

    int ticket() { return generation; }
    Phase phase() { return phase; }
    boolean active() { return phase != Phase.IDLE; }

    boolean imageReceived() {
        if (phase != Phase.CAPTURING) return false;
        phase = Phase.RECOGNIZING;
        return true;
    }

    void waitForSpeech() {
        if (phase == Phase.RECOGNIZING) phase = Phase.WAITING_FOR_SPEECH;
    }

    boolean waitingForSpeech(int ticket) {
        return generation == ticket && phase == Phase.WAITING_FOR_SPEECH;
    }

    /** Called on first speech, or on failure/timeout when no reply can be expected. */
    boolean resume(boolean listening, boolean stillDesired) {
        if (!active() || phase == Phase.RESUMING) return false;
        phase = listening && stillDesired ? Phase.RESUMING : Phase.IDLE;
        return phase == Phase.RESUMING;
    }

    void finish() {
        ++generation;
        phase = Phase.IDLE;
    }
}
