package com.qimu.guide.service;

import org.junit.Test;

import static org.junit.Assert.*;

public class PhotoAudioTurnTest {
    private final PhotoAudioTurn turn = new PhotoAudioTurn();

    @Test public void imageReceiptAndSubmittingResultDoNotResumeListening() {
        int id = turn.begin();
        assertEquals(PhotoAudioTurn.Phase.CAPTURING, turn.phase());
        assertFalse(turn.waitingForSpeech(id));
        assertTrue(turn.imageReceived());
        assertFalse(turn.imageReceived());
        assertEquals(PhotoAudioTurn.Phase.RECOGNIZING, turn.phase());
        assertFalse(turn.waitingForSpeech(id));
        turn.waitForSpeech();
        assertTrue(turn.waitingForSpeech(id));
        assertEquals(PhotoAudioTurn.Phase.WAITING_FOR_SPEECH, turn.phase());
        assertTrue(turn.resume(true, true));
        assertFalse(turn.waitingForSpeech(id));
        assertFalse(turn.resume(true, true));
        turn.finish();
        assertFalse(turn.active());
    }

    @Test public void pausedBeforeCaptureOrDuringRecognitionStaysPaused() {
        turn.begin();
        turn.imageReceived();
        turn.waitForSpeech();
        assertFalse(turn.resume(false, false));
        assertFalse(turn.active());
        turn.begin();
        turn.imageReceived();
        assertFalse(turn.resume(true, false));
        assertFalse(turn.active());
    }

    @Test public void failureCanRestoreListeningWithoutWaitingForAReply() {
        turn.begin();
        turn.imageReceived();
        assertTrue(turn.resume(true, true));
        turn.finish();
        assertFalse(turn.resume(true, true));
    }

    @Test public void lateSpeechAndTimeoutCannotRestartAReplacedOrCancelledTurn() {
        int first = turn.begin();
        turn.imageReceived();
        turn.waitForSpeech();
        turn.finish();
        int second = turn.begin();
        turn.imageReceived();
        turn.waitForSpeech();
        assertFalse(turn.waitingForSpeech(first));
        assertTrue(turn.waitingForSpeech(second));
        turn.finish();
        assertFalse(turn.waitingForSpeech(second));
    }
}
