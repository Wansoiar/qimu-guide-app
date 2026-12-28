package com.qimu.guide.service;

/** No RTC greeting until the active tour owns a working headset route. */
final class TourPlaybackGate {
    enum Action { CANCEL, FAIL, WAIT, REQUEST_RTC }

    static Action next(boolean currentTour, boolean ownsTarget, boolean ready, long elapsedMs) {
        if (!currentTour) return Action.CANCEL;
        if (!ownsTarget) return Action.FAIL;
        if (ready) return Action.REQUEST_RTC;
        return elapsedMs >= 4_000L ? Action.FAIL : Action.WAIT;
    }

    private TourPlaybackGate() {}
}
