package com.qimu.guide.service;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import com.google.gson.JsonObject;
import com.qimu.guide.net.ApiConfig;
import com.qimu.guide.net.AppAuthInterceptor;
import com.qimu.guide.net.AppContextHeaders;
import com.qimu.guide.net.TourSessionManager;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** Process lifetime, independent of the current tab, listening state and RTC recovery. */
public final class IdleTourSync implements TourSessionManager.Listener {
    private static final long INTERVAL_MS = 30_000L;
    private static final IdleTourSync INSTANCE = new IdleTourSync();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final TourSessionManager sessions = TourSessionManager.get();
    private final Runnable poll = this::checkNow;
    private final OkHttpClient http = new OkHttpClient.Builder()
            .addInterceptor(AppAuthInterceptor.INSTANCE)
            .followRedirects(false).callTimeout(8, TimeUnit.SECONDS).build();
    private Call pending;

    private IdleTourSync() { }

    public static IdleTourSync get() { return INSTANCE; }

    @Override public void onTourSessionChanged(boolean active) {
        main.post(() -> {
            if (pending != null) pending.cancel();
            pending = null;
            checkNow();
        });
    }

    private String sessionId(TourSessionManager.TourSession current) {
        if (current != null) return current.sessionId;
        return sessions.hasCleanupWarning() ? sessions.lastSessionId() : null;
    }

    /** Called on the main thread at session changes, app foreground and scheduled checks. */
    public void checkNow() {
        main.removeCallbacks(poll);
        if (pending != null) return;
        TourSessionManager.TourSession tour = sessions.current();
        String id = sessionId(tour);
        if (id == null || id.isEmpty() || !sessions.maySyncIdleReturn(id)) return;
        if (TourReturnCoordinator.get().isInProgress()) {
            main.postDelayed(poll, INTERVAL_MS);
            return;
        }
        Map<String, String> headers = AppContextHeaders.dialogue();
        String phoneDevice = headers.get("X-Device-Id");
        String glasses = headers.get("X-Glasses-Sn");
        if (phoneDevice == null || glasses == null) return;
        // After process death wait for the paired device. Never act on an
        // interrupted tour with another pair or before the initial BLE reconnect.
        if (tour == null && !isConnected(glasses)) {
            main.postDelayed(poll, INTERVAL_MS);
            return;
        }
        IdleTourCheck check = new IdleTourCheck(id, tour, phoneDevice, glasses,
                SystemClock.elapsedRealtime());
        JsonObject body = new JsonObject();
        body.addProperty("session_id", id);
        try {
            Request request = new Request.Builder().url(ApiConfig.sessionStatus())
                    .header("X-Device-Id", phoneDevice).header("X-Glasses-Sn", glasses)
                    .post(RequestBody.create(body.toString(), MediaType.get("application/json")))
                    .build();
            pending = http.newCall(request);
            pending.enqueue(new Callback() {
                @Override public void onFailure(Call call, IOException failure) {
                    main.post(() -> finish(call, check, false, INTERVAL_MS));
                }

                @Override public void onResponse(Call call, Response response) {
                    boolean confirmed = false;
                    try (Response closed = response) {
                        confirmed = closed.isSuccessful() && closed.body() != null
                                && check.confirmed(closed.code(), closed.body().string());
                    } catch (IOException ignored) {
                        // A partial reply is never a reason to end a tour.
                    }
                    boolean ended = confirmed;
                    long delay = response.code() == 404 || response.code() == 401
                            ? 300_000L : INTERVAL_MS;
                    main.post(() -> finish(call, check, ended, delay));
                }
            });
        } catch (RuntimeException failure) {
            pending = null;
            main.postDelayed(poll, INTERVAL_MS);
            Log.w("IdleTourSync", "Unable to start status check");
        }
    }

    private boolean isConnected(String glasses) {
        BleService ble = BleService.getInstance();
        return ble.canResetForReturn()
                && IdleTourCheck.matchesGlasses(glasses, ble.getConnectedAddress());
    }

    private void finish(Call call, IdleTourCheck check, boolean ended, long delay) {
        if (call != pending) return;
        pending = null;
        main.postDelayed(poll, delay);
        if (!ended) return;
        TourSessionManager.TourSession current = sessions.current();
        Map<String, String> headers = AppContextHeaders.dialogue();
        if (!check.stillCurrent(sessionId(current), current, headers.get("X-Device-Id"),
                headers.get("X-Glasses-Sn"), SystemClock.elapsedRealtime())) return;
        if (current == null && !isConnected(check.glassesId)) return;
        TourReturnCoordinator.get().beginIdleReturn(check.sessionId, current, check.glassesId);
    }
}
