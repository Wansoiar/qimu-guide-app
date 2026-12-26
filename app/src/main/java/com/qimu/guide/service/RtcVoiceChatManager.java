package com.qimu.guide.service;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;

import com.qimu.guide.net.GuideApiClient;
import com.ss.bytertc.engine.RTCEngine;
import com.ss.bytertc.engine.RTCRoom;
import com.ss.bytertc.engine.RTCRoomConfig;
import com.ss.bytertc.engine.UserInfo;
import com.ss.bytertc.engine.data.AudioChannel;
import com.ss.bytertc.engine.data.AudioPropertiesConfig;
import com.ss.bytertc.engine.data.AudioRenderType;
import com.ss.bytertc.engine.data.AudioRoute;
import com.ss.bytertc.engine.data.AudioSampleRate;
import com.ss.bytertc.engine.data.RemoteAudioPropertiesInfo;
import com.ss.bytertc.engine.data.AudioSourceType;
import com.ss.bytertc.engine.data.EngineConfig;
import com.ss.bytertc.engine.handler.IRTCEngineEventHandler;
import com.ss.bytertc.engine.handler.IRTCRoomEventHandler;
import com.ss.bytertc.engine.type.AudioScenarioType;
import com.ss.bytertc.engine.type.ChannelProfile;
import com.ss.bytertc.engine.type.ConnectionState;
import com.ss.bytertc.engine.type.RoomState;
import com.ss.bytertc.engine.type.RoomStateChangeReason;
import com.ss.bytertc.engine.type.SubtitleMessage;
import com.ss.bytertc.engine.utils.AudioFrame;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 火山 RTC 纯音频房间。
 *
 * 本端不打开手机麦克风。眼镜 Translation 回调给出的 16 kHz/mono/PCM16 会先重帧为
 * 10 ms，再通过 ByteRTC external audio source 注入；AI 下行音频仍由 SDK 自动订阅播放。
 */
public class RtcVoiceChatManager {

    private static final String TAG = "RtcVoiceChat";
    private static final int PCM_FRAME_BYTES = 320; // 10 ms, 16kHz, mono, PCM16
    private static final int PCM_FRAME_SAMPLES = 160;
    private static final int PCM_QUEUE_CAPACITY = 50; // 最多缓存 500 ms，避免延迟无限增长

    public interface Listener {
        void onRoomJoined(boolean success, String reason);
        default void onRoomInterrupted(boolean recoverable, String reason) { }
        default void onTokenWillExpire() { }
        default void onTokenRejected() { }
        default void onNetworkStateChanged(boolean connected) { }
        void onAgentJoined(String uid);
        void onUserLeave(String uid);
        void onSubtitle(boolean fromSelf, String text, boolean definite, int sequence,
                        int roundId, SubtitleTranscript.Source source);
        default void onCommand(String senderUid, String payload) { }
        /**
         * 火山 client-side Function Calling：模型下发工具调用指令（如 take_photo）。
         * 端侧执行后需调 {@link #sendFunctionResult} 把结果回填给模型继续讲解。
         */
        default void onFunctionCall(String senderUid, String toolCallId, String functionName,
                                    int roundId) { }
        void onError(int code, String desc);
    }

    private final Context appContext;
    private final Object pcmLock = new Object();
    private final ArrayBlockingQueue<byte[]> pcmFrames =
            new ArrayBlockingQueue<>(PCM_QUEUE_CAPACITY);
    private final byte[] pendingPcm = new byte[PCM_FRAME_BYTES];

    private volatile RTCEngine engine;
    private RTCRoom room;
    private volatile Listener listener;
    private volatile boolean inputEnabled;
    private int pendingPcmSize;
    // 仅记录恢复后的首帧时序，不记录音频内容。由 pcmLock 保护。
    private long photoInputStart;
    private boolean firstPhotoFrameQueued;
    private String selfUid;
    private String botUid;
    private volatile long photoInterruptId = -1;
    private volatile boolean roomInterrupted;
    private ScheduledExecutorService framePump;
    // 下行外部渲染播放器：走 VOICE_CALL 通话流，替代 RTC 内部媒体流渲染（见类注释）。
    private volatile RtcDownlinkVoicePlayer downlinkPlayer;
    private final BinarySubtitleTracker binarySubtitles = new BinarySubtitleTracker();
    // 最近一次游客语音分片的 roundId；FC take_photo 缺少 roundId 时精确关联图片。
    private volatile int lastUserRoundId;

    public RtcVoiceChatManager(@NonNull Context context) {
        appContext = context.getApplicationContext();
    }

    /** 创建引擎并进房；默认保持静音，调用 setInputEnabled(true) 后才会注入眼镜 PCM。 */
    public void start(@NonNull GuideApiClient.RtcSessionInfo session,
                      @NonNull Listener listener) {
        stop();
        this.listener = listener;
        selfUid = session.uid;
        botUid = session.botUid;
        roomInterrupted = false;
        resetBinarySubtitleSequences();

        if (session.appId == null || session.appId.isEmpty()) {
            listener.onError(-100, "appId 为空（后端返回异常）");
            return;
        }

        EngineConfig config = new EngineConfig();
        config.context = appContext;
        config.appID = session.appId;
        RTCEngine created = RTCEngine.createRTCEngine(config, engineHandler);
        if (created == null) {
            listener.onError(-101, "RTC 引擎创建失败");
            return;
        }
        engine = created;
        created.setAudioScenario(AudioScenarioType.AICLIENT);
        // 方案 D（2026-08-16）：下行改「外部渲染」。RTC 内部渲染实测把下行钉在媒体流
        // (mStreamType=3)，通话模式下被压到 tVol~0.0075。改 EXTERNAL 后 RTC 不再自己播，
        // 由 RtcDownlinkVoicePlayer 拉流并用 VOICE_CALL 通话流 AudioTrack 播出 → 像打电话一样不被压低。
        int renderRet = created.setAudioRenderType(AudioRenderType.AUDIO_RENDER_TYPE_EXTERNAL);
        Log.i(TAG, "setAudioRenderType(EXTERNAL) ret=" + renderRet);
        // setPlaybackVolume 是远端混音增益(100=原始，最大 400)，外部渲染前的混音阶段仍生效，作为额外放大。
        int volRet = created.setPlaybackVolume(400);
        Log.i(TAG, "setPlaybackVolume(400) ret=" + volRet);
        int sourceResult = created.setAudioSourceType(
                AudioSourceType.AUDIO_SOURCE_TYPE_EXTERNAL);
        if (sourceResult != 0) {
            listener.onError(sourceResult, "RTC 外部音频源初始化失败");
            stop();
            return;
        }

        // 【诊断探针，非解法，保留备用】每 500ms 报一次远端实际音量（linearVolume 0~255）。
        // 作用是把「音量感觉小」变成数字，切开「RTC 混音电平低」vs「系统输出被压低」两种可能。
        // 本次定位音量问题时靠它证明 RTC 电平正常(峰值 200)、真因在 stream type。日常可留，排障重开。
        try {
            created.enableAudioPropertiesReport(new AudioPropertiesConfig(500));
        } catch (RuntimeException e) {
            Log.w(TAG, "enableAudioPropertiesReport 失败", e);
        }
        startFramePump();
        // 外部渲染播放器随引擎启动；它内部拉流线程在有下行数据时才出声（无数据=静默），
        // 早启动不影响，且能确保 AI 首帧就有播放通道。
        downlinkPlayer = new RtcDownlinkVoicePlayer(created);
        downlinkPlayer.start();
        room = created.createRTCRoom(session.roomId);
        if (room == null) {
            listener.onError(-102, "RTC 房间创建失败");
            stop();
            return;
        }
        room.setRTCRoomEventHandler(roomHandler);
        UserInfo userInfo = new UserInfo(session.uid, "");
        RTCRoomConfig roomConfig = new RTCRoomConfig(
                ChannelProfile.CHANNEL_PROFILE_CHAT_ROOM,
                true,
                false,
                true,
                false);
        int joinResult = room.joinRoom(session.token, userInfo, true, roomConfig);
        Log.d(TAG, "joinRoom ret=" + joinResult + " room=" + session.roomId);
        if (joinResult != 0) {
            markRoomInterrupted();
            if (RtcFailurePolicy.isTokenError(joinResult)) listener.onTokenRejected();
            else listener.onRoomInterrupted(!RtcFailurePolicy.isPermanent(joinResult), "joinRoom=" + joinResult);
        }
    }

    /** Refresh credentials in the existing room; never joins or starts a new Agent. */
    public int updateToken(String token) {
        RTCRoom current = room;
        return current == null ? -1 : current.updateToken(token);
    }

    private synchronized void markRoomInterrupted() {
        setInputEnabled(false);
        if (!roomInterrupted) resetBinarySubtitleSequences();
        roomInterrupted = true;
    }

    /** 只有至少一帧完整的 10 ms 音频进入 RTC 队列，才返回 true。 */
    public boolean pushExternalPcm(byte[] pcm) {
        if (!inputEnabled || pcm == null || pcm.length == 0) return false;
        synchronized (pcmLock) {
            if (!inputEnabled) return false;
            boolean queued = false;
            int offset = 0;
            while (offset < pcm.length) {
                int copyLength = Math.min(PCM_FRAME_BYTES - pendingPcmSize,
                        pcm.length - offset);
                System.arraycopy(pcm, offset, pendingPcm, pendingPcmSize, copyLength);
                pendingPcmSize += copyLength;
                offset += copyLength;
                if (pendingPcmSize == PCM_FRAME_BYTES) {
                    byte[] frame = pendingPcm.clone();
                    if (!pcmFrames.offer(frame)) {
                        pcmFrames.poll();
                        pcmFrames.offer(frame);
                        Log.w(TAG, "PCM 队列已满，丢弃最旧 10 ms 音频");
                    }
                    if (photoInputStart != 0 && !firstPhotoFrameQueued) {
                        firstPhotoFrameQueued = true;
                        Log.i(TAG, "photo RTC frame queued elapsedMs="
                                + (SystemClock.elapsedRealtime() - photoInputStart));
                    }
                    queued = true;
                    pendingPcmSize = 0;
                }
            }
            return queued;
        }
    }

    /** 开关外部 PCM gate。关闭时立即丢弃尚未发送的数据，避免暂停后迟到音频上送。 */
    public void setInputEnabled(boolean enabled) {
        synchronized (pcmLock) {
            inputEnabled = enabled;
            if (!enabled) {
                photoInputStart = 0;
                clearPcmQueueLocked();
            }
        }
    }

    void enablePhotoInput() {
        synchronized (pcmLock) {
            photoInputStart = SystemClock.elapsedRealtime();
            firstPhotoFrameQueued = false;
            inputEnabled = true;
        }
    }

    void setPhotoPlaybackMuted(boolean muted) {
        RtcDownlinkVoicePlayer player = downlinkPlayer;
        if (player != null) player.setPhotoMuted(muted);
    }

    void playPhotoReply(Runnable onFirstAudio) {
        RtcDownlinkVoicePlayer player = downlinkPlayer;
        if (player != null) player.playPhotoReply(onFirstAudio);
    }

    static byte[] photoInterruptFrame() {
        return buildTlv("ctrl", "{\"Command\":\"interrupt\"}");
    }

    /** A button press starts a new turn. A model-initiated tool call must stay alive. */
    void interruptForPhoto() {
        RTCRoom current = room;
        if (current == null || botUid == null || botUid.isEmpty()) {
            Log.w(TAG, "photo interrupt unavailable");
            return;
        }
        try {
            photoInterruptId = current.sendUserBinaryMessage(botUid, photoInterruptFrame(),
                    com.ss.bytertc.engine.type.MessageConfig.RELIABLE_ORDERED);
            Log.i(TAG, "photo interrupt queued=" + (photoInterruptId >= 0));
        } catch (RuntimeException e) {
            Log.w(TAG, "photo interrupt failed", e);
        }
    }

    public boolean isInputEnabled() {
        return inputEnabled;
    }

    /**
     * 让 SDK 感知当前走蓝牙路由，在 SCO 建立后调用。
     *
     * <p>【历史/弯路，非音量解法】曾以为下行音量小是「SDK 没认蓝牙路由、把内部 track 音量
     * 掐到 ~0.0075」导致，故加此调用。真机验证：setAudioRoute ret=0 路由确实切到蓝牙，
     * 但音量依旧小 —— 说明这不是真因。真因是「下行走了媒体流(STREAM_MUSIC)被通话模式压低」，
     * 由 {@link RtcDownlinkVoicePlayer}（外部渲染 + VOICE_CALL 流）真正解决。
     * 本方法保留：它无害，且能让 SDK 正确记录路由；但要清楚它<b>不是</b>音量修复手段。
     * 详见 打断实现-原理与踩坑全记录.md 第 6 节弯路表。
     */
    public void routeToBluetooth() {
        RTCEngine currentEngine = engine;
        if (currentEngine == null) return;
        try {
            int ret = currentEngine.setAudioRoute(AudioRoute.AUDIO_ROUTE_HEADSET_BLUETOOTH);
            Log.i(TAG, "setAudioRoute(BLUETOOTH) ret=" + ret
                    + " now=" + currentEngine.getAudioRoute());
        } catch (RuntimeException e) {
            Log.w(TAG, "setAudioRoute 失败", e);
        }
    }

    /** 退房并销毁引擎。后端 VoiceChat Agent 仍需由 API 显式停止。 */
    public void stop() {
        // 先切断回调，再触发 leave/destroy。部分 RTC 实现会在 leaveRoom 期间同步回调，
        // 若此时新会话已经开始，旧会话事件不能再污染新的游览状态。
        listener = null;
        setInputEnabled(false);
        stopFramePump();
        RtcDownlinkVoicePlayer player = downlinkPlayer;
        downlinkPlayer = null;
        if (player != null) player.stop();
        RTCRoom currentRoom = room;
        room = null;
        if (currentRoom != null) {
            try {
                currentRoom.leaveRoom();
            } catch (RuntimeException e) {
                Log.w(TAG, "leaveRoom 失败", e);
            }
            try {
                currentRoom.destroy();
            } catch (RuntimeException e) {
                Log.w(TAG, "destroy room 失败", e);
            }
        }
        if (engine != null) {
            engine = null;
            try {
                RTCEngine.destroyRTCEngine();
            } catch (RuntimeException e) {
                Log.w(TAG, "destroy engine 失败", e);
            }
        }
        selfUid = null;
        resetBinarySubtitleSequences();
    }

    private void startFramePump() {
        stopFramePump();
        framePump = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "rtc-pcm-pump");
            thread.setDaemon(true);
            return thread;
        });
        // fixed-delay 避免 App 从 cached 状态恢复时补跑积压 tick，形成旧音频突发上送。
        framePump.scheduleWithFixedDelay(this::pushNextFrame, 0, 10, TimeUnit.MILLISECONDS);
    }

    private void stopFramePump() {
        ScheduledExecutorService pump = framePump;
        framePump = null;
        if (pump != null) pump.shutdownNow();
        clearPcmQueue();
    }

    private void clearPcmQueue() {
        synchronized (pcmLock) {
            clearPcmQueueLocked();
        }
    }

    private void clearPcmQueueLocked() {
        pendingPcmSize = 0;
        pcmFrames.clear();
    }

    private void pushNextFrame() {
        synchronized (pcmLock) {
            if (!inputEnabled) return;
            byte[] pcm = pcmFrames.poll();
            RTCEngine currentEngine = engine;
            if (pcm == null || currentEngine == null) return;
            try {
                AudioFrame frame = new AudioFrame(
                        pcm,
                        PCM_FRAME_SAMPLES,
                        AudioSampleRate.AUDIO_SAMPLE_RATE_16000,
                        AudioChannel.AUDIO_CHANNEL_MONO);
                int result = currentEngine.pushExternalAudioFrame(frame);
                if (result != 0) Log.w(TAG, "pushExternalAudioFrame ret=" + result);
                else if (photoInputStart != 0) {
                    Log.i(TAG, "photo RTC SDK accepted elapsedMs="
                            + (SystemClock.elapsedRealtime() - photoInputStart));
                    photoInputStart = 0;
                }
            } catch (RuntimeException e) {
                Log.e(TAG, "外部 PCM 注入失败", e);
            }
        }
    }

    private final IRTCEngineEventHandler engineHandler = new IRTCEngineEventHandler() {
        @Override
        public void onConnectionStateChanged(int state, int reason) {
            Listener current = listener;
            if (current == null) return;
            ConnectionState connection = ConnectionState.fromId(state);
            if (connection == ConnectionState.CONNECTION_STATE_CONNECTED
                    || connection == ConnectionState.CONNECTION_STATE_RECONNECTED) {
                current.onNetworkStateChanged(true);
            } else if (connection == ConnectionState.CONNECTION_STATE_RECONNECTING
                    || connection == ConnectionState.CONNECTION_STATE_DISCONNECTED
                    || connection == ConnectionState.CONNECTION_STATE_LOST
                    || connection == ConnectionState.CONNECTION_STATE_FAILED) {
                markRoomInterrupted();
                current.onNetworkStateChanged(false);
            }
        }

        @Override
        public void onError(int errorCode) {
            markRoomInterrupted();
            Listener current = listener;
            if (current != null) current.onError(errorCode, "engine error");
        }

        @Override
        public void onRemoteAudioPropertiesReport(
                RemoteAudioPropertiesInfo[] infos, int totalRemoteVolume) {
            // 下行电平探针：linearVolume 0~255。若这里数值正常(几十~上百)但耳朵仍小，
            // 说明 SDK 混音后电平是够的，小在系统 SCO 输出端(瓶颈在系统层非 RTC 层)；
            // 若这里本身就极小，说明瓶颈在 RTC 场景/路由映射(改 scenario 有救)。
            if (infos == null || infos.length == 0) return;
            int v = infos[0].audioPropertiesInfo != null
                    ? infos[0].audioPropertiesInfo.linearVolume : -1;
            Log.i(TAG, "下行音量探针 linearVolume=" + v
                    + " totalRemote=" + totalRemoteVolume + " streams=" + infos.length);
        }
    };

    private final IRTCRoomEventHandler roomHandler = new IRTCRoomEventHandler() {
        @Override
        public void onUserMessageSendResult(long messageId, int errorCode) {
            if (messageId >= 0 && messageId == photoInterruptId) {
                Log.i(TAG, "photo interrupt result=" + errorCode);
            }
        }

        @Override
        public void onRoomStateChanged(String roomId, String uid,
                                       int state, String extraInfo) {
            // 兼容仍通过旧回调报告进房结果的 ByteRTC SDK/服务组合。
            Listener current = listener;
            if (current == null) return;
            if (state == 0) {
                roomInterrupted = false;
                current.onRoomJoined(true, null);
            } else if (RtcFailurePolicy.isTokenError(state)) {
                markRoomInterrupted();
                current.onTokenRejected();
            } else {
                markRoomInterrupted();
                current.onRoomInterrupted(!RtcFailurePolicy.isPermanent(state), "state=" + state);
            }
        }

        @Override
        public void onRoomStateChangedWithReason(String roomId, String uid,
                                                 RoomState state,
                                                 RoomStateChangeReason reason) {
            Listener current = listener;
            if (current == null) return;
            String name = reason == null ? "UNKNOWN" : reason.name();
            if (name.contains("TOKEN")) {
                markRoomInterrupted();
                current.onTokenRejected();
                return;
            }
            if (RtcFailurePolicy.isPermanentReason(name)) {
                markRoomInterrupted();
                current.onRoomInterrupted(false, name);
                return;
            }
            if (state == RoomState.JOIN_SUCCESS) {
                roomInterrupted = false;
                current.onRoomJoined(true, null);
                return;
            }
            markRoomInterrupted();
            current.onRoomInterrupted(!RtcFailurePolicy.isPermanentReason(name), name);
        }

        @Override
        public void onTokenWillExpire() {
            Listener current = listener;
            if (current != null) current.onTokenWillExpire();
        }

        @Override
        public void onUserJoined(UserInfo userInfo) {
            Listener current = listener;
            if (current != null) {
                current.onAgentJoined(userInfo == null ? "" : userInfo.getUid());
            }
        }

        @Override
        public void onUserLeave(String uid, int reason) {
            if (botUid != null && botUid.equals(uid)) markRoomInterrupted();
            Listener current = listener;
            if (current != null) current.onUserLeave(uid);
        }

        @Override
        public void onSubtitleMessageReceived(SubtitleMessage[] subtitles) {
            Listener current = listener;
            if (current == null || subtitles == null) return;
            for (SubtitleMessage subtitle : subtitles) {
                if (subtitle == null || subtitle.text == null || subtitle.text.isEmpty()) continue;
                boolean fromSelf = selfUid != null && selfUid.equals(subtitle.userId);
                if (!fromSelf && botUid != null && botUid.equals(subtitle.userId)) {
                    current.onAgentJoined(botUid); // fresh activity also confirms presence after recovery
                }
                current.onSubtitle(fromSelf, subtitle.text, subtitle.definite,
                        subtitle.sequence, 0, SubtitleTranscript.Source.SDK);
            }
        }

        @Override
        public void onRoomBinaryMessageReceived(String uid, java.nio.ByteBuffer message) {
            parseAigcBinary(uid, message);
        }

        @Override
        public void onUserMessageReceived(String uid, String message) {
            dispatchCommand(uid, message);
        }

        @Override
        public void onUserMessageReceived(long messageId, String uid, String message) {
            dispatchCommand(uid, message);
        }

        @Override
        public void onRoomMessageReceived(String uid, String message) {
            dispatchCommand(uid, message);
        }

        @Override
        public void onRoomMessageReceived(long messageId, String uid, String message) {
            dispatchCommand(uid, message);
        }

        private void dispatchCommand(String uid, String message) {
            Listener current = listener;
            if (current == null || message == null || message.trim().isEmpty()) return;
            current.onCommand(uid, message);
        }
    };

    /**
     * 火山 VoiceChat 的 AIGC 字幕通过「subv + JSON」房间二进制消息下发，
     * 并不会稳定进入 onSubtitleMessageReceived。这里将它归一成同一字幕回调，
     * 非字幕消息仍交给控制命令解析，不把调试 payload 暴露到用户气泡。
     */
    private void parseAigcBinary(String uid, java.nio.ByteBuffer message) {
        Listener current = listener;
        if (current == null || message == null) return;
        try {
            byte[] bytes = new byte[message.remaining()];
            message.get(bytes);
            String raw = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
            int jsonStart = raw.indexOf('{');
            if (jsonStart < 0) return;
            String magic = raw.substring(0, Math.min(4, jsonStart));
            String payload = raw.substring(jsonStart);
            // 火山 client-side Function Calling 二进制 TLV：magic=info(通知)/tool(指令)/func(结果)。
            // tool 指令里含 tool_calls，需解析出 function.name + id 交给上层执行拍照等本地动作。
            if (magic.contains("tool")) {
                handleFunctionCallTool(uid, payload);
                return;
            }
            if (magic.contains("info")) {
                Log.d(TAG, "FC info 通知: " + payload);
                return;
            }
            if (!magic.contains("subv")) {
                Log.d(TAG, "AIGC event magic=" + magic);
                current.onCommand(uid, payload);
                return;
            }

            org.json.JSONObject root = new org.json.JSONObject(payload);
            org.json.JSONArray data = root.optJSONArray("data");
            if (data == null) return;
            for (int i = 0; i < data.length(); i++) {
                org.json.JSONObject item = data.optJSONObject(i);
                if (item == null) continue;
                String text = item.optString("text", "").trim();
                if (text.isEmpty()) continue;
                String speaker = item.optString(
                        "userId", item.optString("user_id", ""));
                boolean fromSelf = speaker.isEmpty()
                        ? selfUid != null && selfUid.equals(uid)
                        : selfUid != null && selfUid.equals(speaker);
                boolean definite = item.optBoolean(
                        "definite", item.optBoolean("paragraph", false));
                if (!fromSelf && botUid != null && botUid.equals(speaker.isEmpty() ? uid : speaker)) {
                    current.onAgentJoined(botUid);
                }
                int itemRoundId = item.optInt("roundId", item.optInt("round_id", 0));
                int explicitSequence = item.optInt("sequence", item.optInt("seq", -1));
                String owner = speaker.isEmpty() ? uid : speaker;
                if (definite && !binarySubtitles.rememberFinal(
                        owner + '\u0000' + item.toString(),
                        itemRoundId > 0 || explicitSequence >= 0, SystemClock.elapsedRealtime())) {
                    continue;
                }
                int sequence = binarySubtitles.sequence(
                        fromSelf, explicitSequence, itemRoundId, definite);
                if (fromSelf && itemRoundId > 0) lastUserRoundId = itemRoundId;
                current.onSubtitle(fromSelf, text, definite, sequence,
                        itemRoundId, SubtitleTranscript.Source.BINARY);
            }
        } catch (Exception error) {
            Log.d(TAG, "忽略无法解析的 AIGC 二进制消息", error);
        }
    }

    /**
     * 解析火山 FC `tool` 指令 payload（JSON，含 tool_calls 数组），取第一个函数调用的
     * id + name 交给上层执行。arguments 当前工具（take_photo）无参数，暂不解析。
     */
    private void handleFunctionCallTool(String uid, String payload) {
        Listener current = listener;
        if (current == null) return;
        try {
            org.json.JSONObject root = new org.json.JSONObject(payload);
            org.json.JSONArray calls = root.optJSONArray("tool_calls");
            if (calls == null || calls.length() == 0) {
                Log.w(TAG, "FC tool payload 无 tool_calls: " + payload);
                return;
            }
            org.json.JSONObject call = calls.optJSONObject(0);
            if (call == null) return;
            String toolCallId = call.optString("id", "");
            org.json.JSONObject fn = call.optJSONObject("function");
            String name = fn != null ? fn.optString("name", "") : "";
            // 触发轮次 roundId：优先取 tool 指令自带；缺失时兜底最近一次游客语音分片的 roundId。
            int roundId = root.optInt("roundId", 0);
            if (roundId <= 0) roundId = lastUserRoundId;
            Log.i(TAG, "FC tool 指令: name=" + name + " id=" + toolCallId
                    + " roundId=" + roundId);
            if (name.isEmpty() || toolCallId.isEmpty()) return;
            current.onFunctionCall(uid, toolCallId, name, roundId);
        } catch (Exception e) {
            Log.w(TAG, "解析 FC tool 指令失败: " + payload, e);
        }
    }

    /**
     * 回填 FC 执行结果给模型（magic=func TLV），模型据此继续用同一把 TTS 讲解。
     * @param botUid AI Bot 的 UserId（AgentConfig.UserId）
     * @param toolCallId 必须与收到的 tool 指令 id 一致
     * @param content 函数执行结果（如识图讲解素材 / 重拍提示）
     */
    public void sendFunctionResult(String botUid, String toolCallId, String content) {
        RTCRoom current = room;
        if (current == null || botUid == null || botUid.isEmpty()) {
            Log.w(TAG, "sendFunctionResult 跳过：room/botUid 为空");
            return;
        }
        try {
            org.json.JSONObject msg = new org.json.JSONObject();
            msg.put("ToolCallID", toolCallId);
            msg.put("Content", content);
            byte[] buf = buildTlv("func", msg.toString());
            long ret = current.sendUserBinaryMessage(
                    botUid, buf, com.ss.bytertc.engine.type.MessageConfig.RELIABLE_ORDERED);
            // 注：content 过长时火山虽发送成功(sendRet>0)也不生成讲解，长度由后端控制。
            Log.i(TAG, "FC func 结果已回填 id=" + toolCallId + " len=" + content.length()
                    + " bytes=" + buf.length + " sendRet=" + ret);
        } catch (Exception e) {
            Log.w(TAG, "sendFunctionResult 失败 id=" + toolCallId, e);
        }
    }

    /** 构造火山二进制 TLV：[4B magic ascii][4B big-endian length][UTF-8 payload]。 */
    private static byte[] buildTlv(String magic, String content) {
        byte[] magicBytes = magic.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] contentBytes = content.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        java.nio.ByteBuffer buffer =
                java.nio.ByteBuffer.allocate(magicBytes.length + 4 + contentBytes.length);
        buffer.order(java.nio.ByteOrder.BIG_ENDIAN);
        buffer.put(magicBytes);
        buffer.putInt(contentBytes.length);
        buffer.put(contentBytes);
        return buffer.array();
    }

    private void resetBinarySubtitleSequences() {
        binarySubtitles.reset();
        lastUserRoundId = 0;
    }
}
