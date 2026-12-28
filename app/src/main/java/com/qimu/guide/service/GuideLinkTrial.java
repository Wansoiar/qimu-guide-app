package com.qimu.guide.service;

import android.app.KeyguardManager;
import android.bluetooth.BluetoothDevice;
import android.content.ComponentName;
import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.telecom.CallAudioState;
import android.telecom.Connection;
import android.telecom.ConnectionRequest;
import android.telecom.ConnectionService;
import android.telecom.DisconnectCause;
import android.telecom.PhoneAccount;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;
import android.util.Log;

import androidx.annotation.RequiresApi;

import com.moyoung.glasses.conn.CRPBleConnection;
import com.moyoung.glasses.conn.protos.TakePhoto;
import com.qimu.guide.net.TourSessionManager;

import java.util.Collections;

/** Local experiment only. Telecom does not identify the origin of a disconnect. */
@RequiresApi(31)
public final class GuideLinkTrial extends ConnectionService {
    private static final String TAG = "GuideLinkTrial";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Trial owner;
    private Link ownLink;

    static final class Trial {
        final Context context;
        final Runnable lost;
        final PhoneAccountHandle id;
        final CRPBleConnection ble;
        final String address;
        final Uri local = Uri.fromParts("qimuguide", "local", null);
        Link link;
        Link retiring;
        boolean active;
        boolean bt;
        boolean focused = true;

        Trial(Context ctx, Runnable lost) {
            this.context = ctx;
            this.lost = lost;
            id = new PhoneAccountHandle(new ComponentName(ctx, GuideLinkTrial.class), "qimu-audio-test");
            ble = BleService.getInstance().getConnection();
            address = BleService.getInstance().getConnectedAddress();
        }

        boolean ready() {
            return this == owner && active && bt && focused;
        }

        void cancel() {
            if (this != owner) return;
            owner = null;
            if (link != null) link.finishLocal();
            if (retiring != null && retiring != link) retiring.finishLocal();
            try {
                context.getSystemService(TelecomManager.class).unregisterPhoneAccount(id);
            } catch (RuntimeException e) {
                Log.w(TAG, "Could not remove trial account");
            }
            Log.i(TAG, "closed");
        }

        void interrupted() {
            if (owner != this) return;
            lost.run();
            cancel();
        }

        // Telecom marks the original call DISCONNECTING, suppressing subsequent
        // requests. Keep the same RTC room and SCO while its local handle changes.
        void rotate(Link previous) {
            if (owner != this || link != previous || retiring != null) return;
            TelecomManager telecom = context.getSystemService(TelecomManager.class);
            try {
                if (!telecom.isOutgoingCallPermitted(id)) {
                    interrupted();
                    return;
                }
                retiring = previous;
                Bundle options = new Bundle();
                options.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, id);
                telecom.placeCall(local, options);
                MAIN.postDelayed(() -> {
                    if (owner == this && retiring == previous) interrupted();
                }, 2500);
            } catch (RuntimeException e) {
                interrupted();
            }
        }

        boolean eligible() {
            RealtimeGuideManager guide = RealtimeGuideManager.get();
            BleService svc = BleService.getInstance();
            AudioManager audio = context.getSystemService(AudioManager.class);
            AudioDeviceInfo device = audio.getCommunicationDevice();
            return ready() && guide.shutterTrialInView()
                    && context.getSystemService(PowerManager.class).isInteractive()
                    && !context.getSystemService(KeyguardManager.class).isKeyguardLocked()
                    && audio.getMode() != AudioManager.MODE_IN_CALL
                    && device != null && device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                    && audio.isBluetoothScoOn() && !audio.isMicrophoneMute()
                    && ((guide.getState() == RealtimeGuideManager.State.LISTENING && guide.isListeningDesired())
                    || ((guide.getState() == RealtimeGuideManager.State.READY
                    || guide.getState() == RealtimeGuideManager.State.PAUSED) && !guide.isListeningDesired()))
                    && guide.hasVisionSession()
                    && TourSessionManager.get().isActive() && !guide.isRecovering()
                    && !guide.isPhotoAudioSwitching() && !guide.isVisionOperationInProgress()
                    && svc.isConnected() && svc.getConnection() == ble && !svc.isMediaDownloadActive()
                    && svc.getAudioConnectionState() == BleService.AUDIO_STATE_CONNECTED
                    && address.equalsIgnoreCase(svc.getConnectedAddress());
        }
    }

    static Trial open(Context ctx, Runnable lost) {
        if (owner != null || !RealtimeGuideManager.get().shutterTrialSelected())
            return null;
        Trial t = new Trial(ctx, lost);
        AudioManager audio = ctx.getSystemService(AudioManager.class);
        if (t.ble == null || t.address == null || audio.isBluetoothScoOn()
                || audio.getMode() == AudioManager.MODE_IN_CALL) return null;
        owner = t;
        try {
            TelecomManager telecom = ctx.getSystemService(TelecomManager.class);
            Bundle meta = new Bundle();
            meta.putBoolean(PhoneAccount.EXTRA_LOG_SELF_MANAGED_CALLS, false);
            telecom.registerPhoneAccount(PhoneAccount.builder(t.id, "齐目导览语音测试")
                    .setCapabilities(PhoneAccount.CAPABILITY_SELF_MANAGED)
                    .setSupportedUriSchemes(Collections.singletonList(t.local.getScheme()))
                    .setExtras(meta).build());
            if (!telecom.isOutgoingCallPermitted(t.id)) {
                t.cancel();
                return null;
            }
            Bundle options = new Bundle();
            options.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, t.id);
            telecom.placeCall(t.local, options);
            Log.i(TAG, "opening");
            return t;
        } catch (RuntimeException e) {
            Log.w(TAG, "trial unavailable " + e.getClass().getSimpleName());
            t.cancel();
            return null;
        }
    }

    @Override public Connection onCreateOutgoingConnection(PhoneAccountHandle h, ConnectionRequest r) {
        Trial t = owner;
        if (t == null || t.link != t.retiring || !t.id.equals(r.getAccountHandle()) || !t.local.equals(r.getAddress()))
            return Connection.createFailedConnection(new DisconnectCause(DisconnectCause.ERROR));
        Link link = new Link(t);
        ownLink = link;
        t.link = link;
        link.setConnectionProperties(Connection.PROPERTY_SELF_MANAGED);
        link.setConnectionCapabilities(Connection.CAPABILITY_SUPPORT_HOLD | Connection.CAPABILITY_HOLD);
        link.setAudioModeIsVoip(true);
        link.setAddress(t.local, TelecomManager.PRESENTATION_RESTRICTED);
        link.setInitializing();
        link.setDialing();
        MAIN.postDelayed(() -> {
            if (owner != t || t.link != link) return;
            link.setActive();
            t.active = true;
            Link old = t.retiring;
            if (old != null) {
                MAIN.postDelayed(() -> {
                    if (owner != t || t.retiring != old || t.link != link) return;
                    old.finishLocal();
                    t.retiring = null;
                    Log.i(TAG, "next key ready");
                }, 450);
            }
        }, 200);
        MAIN.postDelayed(() -> {
            if (owner == t && t.link == link && !t.bt) link.setAudioRoute(CallAudioState.ROUTE_BLUETOOTH);
        }, 1100);
        return link;
    }

    @Override public void onCreateOutgoingConnectionFailed(PhoneAccountHandle h, ConnectionRequest r) {
        Trial t = owner;
        if (t != null && t.local.equals(r.getAddress())) t.interrupted();
    }

    @Override public void onConnectionServiceFocusLost() {
        if (ownLink != null) {
            ownLink.trial.focused = false;
            ownLink.trial.interrupted();
        }
        connectionServiceFocusReleased();
    }

    private static final class Link extends Connection {
        final Trial trial;
        Link(Trial t) { this.trial = t; }

        void finishLocal() {
            setDisconnected(new DisconnectCause(DisconnectCause.LOCAL));
            destroy();
        }
        @Override public void onCallAudioStateChanged(CallAudioState a) {
            if (owner != trial || trial.link != this) return;
            BluetoothDevice d = a.getActiveBluetoothDevice();
            boolean wasBt = trial.bt;
            trial.bt = a.getRoute() == CallAudioState.ROUTE_BLUETOOTH && !a.isMuted()
                    && d != null && trial.address.equalsIgnoreCase(d.getAddress())
                    && a.getSupportedBluetoothDevices().size() == 1;
            Log.i(TAG, "target=" + trial.bt + " route=" + a.getRoute());
            if (wasBt && !trial.bt) {
                if (trial.retiring == null || (d != null && !trial.address.equalsIgnoreCase(d.getAddress()))) {
                    trial.interrupted();
                } else {
                    MAIN.postDelayed(() -> {
                        if (trial.link == this && !trial.bt) trial.interrupted();
                    }, 1000);
                }
            }
        }

        @Override public void onDisconnect() {
            if (trial != owner || trial.link != this || trial.retiring != null) return;
            long now = SystemClock.elapsedRealtime();
            if (!trial.eligible()) {
                trial.interrupted();
                return;
            }
            // HFP disconnect carries no left/right key identity. Only handle this
            // foreground guide link, never infer a press from loss of SCO.
            MAIN.postDelayed(() -> trial.rotate(this), 90);
            if (!RealtimeGuideManager.get().shutterTrial.accept(now)) {
                Log.i(TAG, "ignored while saving");
                android.widget.Toast.makeText(trial.context, "上一张照片还在保存，请稍后再按",
                        android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            try {
                trial.ble.takePhoto(TakePhoto.PhotoMode.ModeNormal);
                Log.i(TAG, "trial key -> ModeNormal");
            } catch (RuntimeException failure) {
                Log.w(TAG, "capture failed");
            }
        }

        @Override public void onHold() {
            if (trial.retiring == this) setOnHold();
            else if (trial.link == this) trial.interrupted();
        }
        @Override public void onAbort() { if (trial.link == this) trial.interrupted(); }
        @Override public void onReject() { if (trial.link == this) trial.interrupted(); }
    }
}
