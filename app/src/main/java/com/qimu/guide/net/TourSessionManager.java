package com.qimu.guide.net;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Nullable;

import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/** Owns the distinction between a connected pair of glasses and an active visitor tour. */
public final class TourSessionManager {

    private static final String PREFS = "tour_session_state";
    private static final String KEY_ACTIVE_MARKER = "active_marker";
    private static final String KEY_SESSION_ID = "session_id";
    private static final String KEY_SESSION_ROOM_ID = "session_room_id";
    private static final String KEY_SESSION_TASK_ID = "session_task_id";
    private static final String KEY_TOUR_GLASSES = "tour_glasses";
    private static final String KEY_VISION_ONLY_SESSION = "vision_only_session";
    private static final String KEY_RESET_SENT = "reset_sent";
    private static final String KEY_CLEANUP_WARNING = "cleanup_warning";
    private static final TourSessionManager INSTANCE = new TourSessionManager();

    public interface Listener {
        void onTourSessionChanged(boolean active);
    }

    public static TourSessionManager get() {
        return INSTANCE;
    }

    private final Set<Listener> listeners = new CopyOnWriteArraySet<>();
    private SharedPreferences preferences;
    private volatile TourSession session;
    private volatile boolean cleanupWarning;
    private boolean tutorialShown;
    private int sessionRequestGeneration;

    TourSessionManager() {
    }

    public synchronized void initialize(Context context) {
        initialize(context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE));
    }

    synchronized void initialize(SharedPreferences store) {
        if (preferences != null) return;
        preferences = store;
        boolean interruptedSession = preferences.getBoolean(KEY_ACTIVE_MARKER, false);
        cleanupWarning = preferences.getBoolean(KEY_CLEANUP_WARNING, false)
                || interruptedSession;
        preferences.edit()
                .putBoolean(KEY_ACTIVE_MARKER, false)
                .putBoolean(KEY_CLEANUP_WARNING, cleanupWarning)
                .apply();
    }

    /** The device sent in /session/start. Never select a reset target from a later scan. */
    @Nullable
    public synchronized String boundGlasses(String id) {
        if (preferences == null || id == null || !id.equals(lastSessionId())) return null;
        return preferences.getString(KEY_TOUR_GLASSES, null);
    }

    public synchronized boolean matchesTourGlasses(String id, @Nullable String address) {
        String expected = boundGlasses(id);
        return expected != null && !expected.isEmpty() && expected.equalsIgnoreCase(address);
    }

    /** Only an interrupted pre-upgrade tour could have published photos to MediaStore. */
    public synchronized boolean isLegacyExportTour(String id) {
        return preferences != null && id != null && id.equals(lastSessionId())
                && !id.equals(preferences.getString(KEY_VISION_ONLY_SESSION, null));
    }

    /** If the process died during a reset, require a human to verify the outcome. */
    public synchronized boolean maySyncIdleReturn(String id) {
        return preferences != null && id != null && id.equals(lastSessionId())
                && !isLegacyExportTour(id) && !preferences.getBoolean(KEY_RESET_SENT, false);
    }

    /** Persist BEFORE issuing the destructive BLE command. Only a new tour can re-arm it. */
    public synchronized boolean markIdleResetSent(String id) {
        return maySyncIdleReturn(id) && preferences.edit().putBoolean(KEY_RESET_SENT, true).commit();
    }

    public void addListener(Listener listener) {
        if (listener != null) listeners.add(listener);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public boolean isActive() {
        return session != null;
    }

    @Nullable
    public TourSession current() {
        return session;
    }

    public boolean hasCleanupWarning() {
        return cleanupWarning;
    }

    /** Starts a new create request and invalidates any older response still in flight. */
    public synchronized int beginSessionRequest() {
        if (session != null || cleanupWarning) return -1;
        return ++sessionRequestGeneration;
    }

    public synchronized boolean isSessionRequestCurrent(int requestGeneration) {
        return requestGeneration > 0
                && requestGeneration == sessionRequestGeneration
                && session == null && !cleanupWarning;
    }

    public synchronized void invalidatePendingSessionRequests() {
        sessionRequestGeneration++;
    }

    public synchronized boolean beginSession(int requestGeneration,
                                             String sessionId, String phoneNumber,
                                             String venueId, String venueName) {
        return beginSession(requestGeneration, sessionId, phoneNumber, venueId, venueName, null);
    }

    public synchronized boolean beginSession(int requestGeneration,
                                             String sessionId, String phoneNumber,
                                             String venueId, String venueName,
                                             @Nullable String glassesId) {
        if (!isSessionRequestCurrent(requestGeneration)) return false;
        sessionRequestGeneration++;
        session = new TourSession(sessionId, phoneNumber, venueId, venueName,
                System.currentTimeMillis());
        tutorialShown = false;
        cleanupWarning = false;
        if (preferences != null) {
            preferences.edit()
                    .putBoolean(KEY_ACTIVE_MARKER, true)
                    .remove(KEY_RESET_SENT)
                    .putString(KEY_SESSION_ID, sessionId)
                    .putString(KEY_VISION_ONLY_SESSION, sessionId)
                    .putString(KEY_TOUR_GLASSES, glassesId)
                    .putBoolean(KEY_CLEANUP_WARNING, false)
                    .remove(KEY_SESSION_ROOM_ID)
                    .remove(KEY_SESSION_TASK_ID)
                    .apply();
        }
        notifyListeners(true);
        return true;
    }

    public synchronized boolean completeSession(@Nullable String expectedSessionId,
                                                boolean cleanupConfirmed) {
        return completeSession(expectedSessionId, cleanupConfirmed, false);
    }

    /** Keep the interrupted tour ID only if no reset could be attempted on its original device. */
    public synchronized boolean completeSession(@Nullable String expectedSessionId,
                                                boolean cleanupConfirmed, boolean waitForGlasses) {
        TourSession current = session;
        if (current == null || expectedSessionId == null
                || !expectedSessionId.equals(current.sessionId)) {
            return false;
        }
        session = null;
        sessionRequestGeneration++;
        tutorialShown = false;
        cleanupWarning = !cleanupConfirmed;
        if (preferences != null) {
            String pending = waitForGlasses && !cleanupConfirmed ? expectedSessionId : null;
            preferences.edit()
                    .putBoolean(KEY_ACTIVE_MARKER, false)
                    .putString(KEY_SESSION_ID, pending)
                    .putString(KEY_VISION_ONLY_SESSION, pending)
                    .putString(KEY_TOUR_GLASSES, pending == null ? null : boundGlasses(pending))
                    .remove(KEY_SESSION_ROOM_ID)
                    .remove(KEY_SESSION_TASK_ID)
                    .putBoolean(KEY_CLEANUP_WARNING, cleanupWarning)
                    .apply();
        }
        notifyListeners(false);
        return true;
    }

    public synchronized void clearCleanupWarning() {
        if (session != null) return;
        cleanupWarning = false;
        if (preferences != null) {
            preferences.edit()
                    .putBoolean(KEY_CLEANUP_WARNING, false)
                    .remove(KEY_SESSION_ID)
                    .remove(KEY_VISION_ONLY_SESSION)
                    .remove(KEY_TOUR_GLASSES)
                    .remove(KEY_SESSION_ROOM_ID)
                    .remove(KEY_SESSION_TASK_ID)
                    .apply();
        }
        notifyListeners(isActive());
    }

    /** 上次异常退出遗留的会话 id（仅用于清理收尾，不恢复到活动会话）。 */
    @Nullable
    public String lastSessionId() {
        return preferences == null ? null : preferences.getString(KEY_SESSION_ID, null);
    }

    /** 留存当前会话的火山 RTC 房间/任务 id，供异常退出后「结束上次订单」能带齐参数停 RTC。 */
    public synchronized void rememberRtcIds(@Nullable String sessionId,
                                            @Nullable String roomId,
                                            @Nullable String taskId) {
        if (preferences == null || sessionId == null || sessionId.trim().isEmpty()) return;
        String stored = preferences.getString(KEY_SESSION_ID, null);
        if (!sessionId.trim().equals(stored)) return;  // 会话已结束/更换则不写，避免串会话
        preferences.edit()
                .putString(KEY_SESSION_ROOM_ID, roomId == null ? "" : roomId.trim())
                .putString(KEY_SESSION_TASK_ID, taskId == null ? "" : taskId.trim())
                .apply();
    }

    /** 上次遗留会话的 RTC 房间 id（可为空：建了会话但从未进过 RTC）。 */
    @Nullable
    public String lastSessionRoomId() {
        return preferences == null ? "" : preferences.getString(KEY_SESSION_ROOM_ID, "");
    }

    /** 上次遗留会话的 RTC 任务 id（可为空：建了会话但从未进过 RTC）。 */
    @Nullable
    public String lastSessionTaskId() {
        return preferences == null ? "" : preferences.getString(KEY_SESSION_TASK_ID, "");
    }

    /** 结束上次遗留订单后的收尾：清除清理告警并移除遗留的 session id。 */
    public synchronized boolean forgetLastSession(@Nullable String expectedSessionId,
                                                  boolean cleanupConfirmed) {
        if (session != null || expectedSessionId == null || expectedSessionId.trim().isEmpty()
                || !expectedSessionId.equals(lastSessionId())) return false;
        cleanupWarning = !cleanupConfirmed;
        if (preferences != null) {
            preferences.edit()
                    .putBoolean(KEY_ACTIVE_MARKER, false)
                    .putBoolean(KEY_CLEANUP_WARNING, cleanupWarning)
                    .remove(KEY_SESSION_ID)
                    .remove(KEY_VISION_ONLY_SESSION)
                    .remove(KEY_TOUR_GLASSES)
                    .remove(KEY_SESSION_ROOM_ID)
                    .remove(KEY_SESSION_TASK_ID)
                    .apply();
        }
        notifyListeners(isActive());
        return true;
    }

    /** Returns true exactly once for each newly started tour. */
    public synchronized boolean consumeFirstTutorial() {
        if (session == null || tutorialShown) return false;
        tutorialShown = true;
        return true;
    }

    private void notifyListeners(boolean active) {
        for (Listener listener : listeners) listener.onTourSessionChanged(active);
    }

    public static final class TourSession {
        public final String sessionId;
        public final String phoneNumber;
        public final String venueId;
        public final String venueName;
        public final long startedAt;
        // 学会话全部走服务端 rentals/start + rtc/session，mock 由后端决定，App 恒为服务端会话。
        public final boolean serverBacked = true;
        public final boolean demoMode = false;

        TourSession(String sessionId, String phoneNumber, String venueId, String venueName,
                    long startedAt) {
            this.sessionId = sessionId;
            this.phoneNumber = phoneNumber;
            this.venueId = venueId;
            this.venueName = venueName;
            this.startedAt = startedAt;
        }
    }
}
