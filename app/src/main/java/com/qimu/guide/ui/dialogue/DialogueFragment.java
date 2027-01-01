package com.qimu.guide.ui.dialogue;

import android.Manifest;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.moyoung.glasses.conn.CRPBleConnection;
import com.moyoung.glasses.conn.listener.CRPAiDialogueListener;
import com.moyoung.glasses.conn.protos.TakePhoto;
import com.qimu.guide.R;
import com.qimu.guide.model.DialogueMessage;
import com.qimu.guide.net.TourSessionManager;
import com.qimu.guide.service.BleService;
import com.qimu.guide.service.CapturedJpeg;
import com.qimu.guide.service.GuideForegroundService;
import com.qimu.guide.service.MoyoungAiImageReceiver;
import com.qimu.guide.service.RealtimeGuideManager;
import com.qimu.guide.service.SubtitleTranscript;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 智能导览对话页。
 *
 * RTC 房间属于整次游览：进入游览后常驻，页面销毁或暂停收音都不会退房。
 * 对话按钮控制眼镜 SCO 收音是否上行；结束游览才停止 Agent 并销毁 RTC。
 */
public class DialogueFragment extends Fragment {

    private static final String TAG = "DialogueFragment";
    // Slow BLE links can deliver every frame correctly but need more than 10 seconds.
    // A captured failure took 13.154s: the old deadline discarded frames 27–38.
    // Allow larger photos on the same slow link, while keeping capture/cleanup bounded.
    private static final long VISION_CAPTURE_TIMEOUT_MS = 30_000L;
    private static final ExecutorService JPEG_CHECK = Executors.newSingleThreadExecutor(
            runnable -> new Thread(runnable, "photo-jpeg-check"));

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<DialogueMessage> messages = new ArrayList<>();
    private final RealtimeGuideManager guideManager = RealtimeGuideManager.get();

    private volatile boolean viewActive;
    private RecyclerView recyclerMessages;
    private MessageAdapter messageAdapter;
    private MaterialButton dialogueButton;
    private MaterialButton photoButton;
    private TextView rtcStatusText;
    private View rtcControlStatusDot;
    private boolean startGuidanceAfterAudioPermission;
    private boolean waitingForAudioPermissionSettings;

    private final ActivityResultLauncher<String> recordAudioPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) {
                    boolean shouldStart = startGuidanceAfterAudioPermission;
                    startGuidanceAfterAudioPermission = false;
                    if (shouldStart) startGuidanceIfReady();
                    return;
                }
                startGuidanceAfterAudioPermission = false;
                if (!isAdded()) return;
                if (ActivityCompat.shouldShowRequestPermissionRationale(
                        requireActivity(), Manifest.permission.RECORD_AUDIO)) {
                    Toast.makeText(requireContext(), R.string.audio_permission_denied,
                            Toast.LENGTH_LONG).show();
                } else {
                    showAudioPermissionSettingsDialog();
                }
            });

    private String dialogueTourSessionId;

    private enum VisionTrigger { PAGE, VOICE, GLASSES }

    private int visionGeneration;
    private boolean visionBusy;
    private boolean visionImageAccepted;
    private boolean visionHardwareStageActive;
    private String visionCommandId;
    private CRPBleConnection visionConnection;
    private Runnable visionTimeout;
    private long visionCaptureStartedAt;

    private final RealtimeGuideManager.Listener realtimeListener =
            new RealtimeGuideManager.Listener() {
                @Override
                public void onStateChanged(RealtimeGuideManager.State state, String message) {
                    postUi(() -> {
                        if (!isVisionReadyState(state) || !guideManager.hasVisionSession()) {
                            // Manager 负责取消自己的 reservation/HTTP；这里只立即释放
                            // Fragment 的延迟拍照、BLE listener 和硬件阶段。
                            cancelVisionCapture(false);
                        }
                        renderState(state, message);
                    });
                }

                @Override
                public void onSubtitle(SubtitleTranscript.Entry entry) {
                    postUi(() -> renderTimeline());
                }

                @Override
                public boolean onVisionCaptureRequested(String commandId) {
                    if (!viewActive || getActivity() == null || getView() == null) return false;
                    return requestVisionCapture(commandId, VisionTrigger.VOICE);
                }

                @Override
                public boolean onGlassesShutter(@NonNull View foreground) {
                    if (foreground != getView() || !canUseGlassesShutter()) return false;
                    return requestVisionCapture(null, VisionTrigger.GLASSES);
                }

                @Override
                public void onVisionOperationChanged(boolean inProgress, String message) {
                    postUi(() -> {
                        if (inProgress) {
                            visionBusy = true;
                        } else if (visionHardwareStageActive) {
                            cancelVisionCapture(false);
                        } else {
                            visionBusy = false;
                        }
                        renderState(guideManager.getState(), inProgress
                                ? message : guideManager.getStateMessage());
                    });
                }
            };

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater,
                             @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_dialogue, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        viewActive = true;
        TourSessionManager.TourSession tour = TourSessionManager.get().current();
        dialogueTourSessionId = tour == null ? null : tour.sessionId;

        recyclerMessages = view.findViewById(R.id.recycler_messages);
        recyclerMessages.setLayoutManager(new LinearLayoutManager(requireContext()));
        messageAdapter = new MessageAdapter(messages);
        recyclerMessages.setAdapter(messageAdapter);

        dialogueButton = view.findViewById(R.id.btn_push_text);
        photoButton = view.findViewById(R.id.btn_take_photo);
        rtcStatusText = view.findViewById(R.id.tv_rtc_status);
        rtcControlStatusDot = view.findViewById(R.id.rtc_control_status_dot);

        dialogueButton.setOnClickListener(clicked -> handleDialogueButton());
        photoButton.setOnClickListener(clicked -> requestVisionCapture(null, VisionTrigger.PAGE));

        // The manager retains the full tour history before dispatching UI callbacks.
        // Recreating this page must restore photos/status as well as subtitles.
        guideManager.addListener(realtimeListener);
        renderTimeline();

        renderState(guideManager.getState(), guideManager.getStateMessage());

        if (getChildFragmentManager().findFragmentByTag(TourTutorialDialogFragment.TAG) == null
                && TourSessionManager.get().consumeFirstTutorial()) {
            new TourTutorialDialogFragment().show(
                    getChildFragmentManager(), TourTutorialDialogFragment.TAG);
        }
    }

    private void handleDialogueButton() {
        if (guideManager.getState() == RealtimeGuideManager.State.PAUSED
                && guideManager.isListeningDesired()) {
            // 暂时失去 BLE/焦点时，用户仍可取消自动续接。
            guideManager.pauseGuidance();
            return;
        }
        if (guideManager.isRecovering()) {
            if (guideManager.wantsAudioAfterRecovery()) guideManager.pauseGuidance();
            else startGuidanceWithAudioPermission();
            return;
        }
        switch (guideManager.getState()) {
            case READY:
            case PAUSED:
                startGuidanceWithAudioPermission();
                break;
            case LISTENING:
            case AUDIO_LINK_STARTING:
                guideManager.pauseGuidance();
                break;
            case ERROR:
                if (guideManager.requiresTourRestart()) {
                    com.google.android.material.bottomnavigation.BottomNavigationView navigation =
                            requireActivity().findViewById(R.id.bottom_navigation);
                    if (navigation != null) navigation.setSelectedItemId(R.id.nav_end_tour);
                } else {
                    guideManager.retryCurrentTour();
                }
                break;
            default:
                break;
        }
    }

    private void startGuidanceWithAudioPermission() {
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED) {
            startGuidanceInForeground();
            return;
        }

        startGuidanceAfterAudioPermission = true;
        if (ActivityCompat.shouldShowRequestPermissionRationale(
                requireActivity(), Manifest.permission.RECORD_AUDIO)) {
            new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.audio_permission_title)
                    .setMessage(R.string.audio_permission_rationale)
                    .setNegativeButton(R.string.cancel, (dialog, which) ->
                            startGuidanceAfterAudioPermission = false)
                    .setPositiveButton(R.string.audio_permission_continue, (dialog, which) ->
                            recordAudioPermissionLauncher.launch(
                                    Manifest.permission.RECORD_AUDIO))
                    .show();
        } else {
            recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO);
        }
    }

    private void startGuidanceIfReady() {
        if (!isAdded() || !viewActive) return;
        RealtimeGuideManager.State state = guideManager.getState();
        if (guideManager.isRecovering() || state == RealtimeGuideManager.State.READY
                || state == RealtimeGuideManager.State.PAUSED) {
            startGuidanceInForeground();
        }
    }

    private void startGuidanceInForeground() {
        if (!GuideForegroundService.startListening()) {
            showToast("无法开启后台收音，请保持 App 在前台并重试");
        }
    }

    private void showAudioPermissionSettingsDialog() {
        if (!isAdded()) return;
        new AlertDialog.Builder(requireContext())
                .setTitle(R.string.audio_permission_settings_title)
                .setMessage(R.string.audio_permission_settings_body)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.audio_permission_open_settings, (dialog, which) -> {
                    waitingForAudioPermissionSettings = true;
                    Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", requireContext().getPackageName(), null));
                    startActivity(intent);
                })
                .show();
    }

    private void renderState(RealtimeGuideManager.State state, String message) {
        if (!viewActive || dialogueButton == null) return;

        String safeMessage = message == null || message.trim().isEmpty()
                ? getString(R.string.dialogue_preparing) : message;
        rtcStatusText.setText(safeMessage);

        boolean roomOnline = state == RealtimeGuideManager.State.READY
                || state == RealtimeGuideManager.State.AUDIO_LINK_STARTING
                || state == RealtimeGuideManager.State.LISTENING
                || state == RealtimeGuideManager.State.PAUSED;
        int dot = roomOnline ? R.drawable.dot_status_connected
                : R.drawable.dot_status_disconnected;
        rtcControlStatusDot.setBackgroundResource(dot);

        switch (state) {
            case READY:
                dialogueButton.setText(R.string.dialogue_action_start);
                dialogueButton.setEnabled(true);
                break;
            case AUDIO_LINK_STARTING:
                dialogueButton.setText(R.string.dialogue_connecting);
                dialogueButton.setEnabled(false);
                break;
            case LISTENING:
                dialogueButton.setText(R.string.dialogue_action_pause);
                dialogueButton.setEnabled(true);
                break;
            case PAUSED:
                dialogueButton.setText(guideManager.isListeningDesired()
                        ? R.string.dialogue_action_pause : R.string.dialogue_action_continue);
                dialogueButton.setEnabled(true);
                break;
            case ERROR:
                if (guideManager.requiresTourRestart()) dialogueButton.setText("前往结束游览");
                else dialogueButton.setText(R.string.dialogue_action_retry);
                dialogueButton.setEnabled(true);
                break;
            case RTC_CONNECTING:
                dialogueButton.setText(R.string.dialogue_connecting);
                dialogueButton.setEnabled(false);
                break;
            case STOPPING:
                dialogueButton.setText(R.string.dialogue_action_stopping);
                dialogueButton.setEnabled(false);
                break;
            case IDLE:
            default:
                dialogueButton.setText(R.string.dialogue_action_waiting);
                dialogueButton.setEnabled(false);
                break;
        }

        if (guideManager.isRecovering()) {
            dialogueButton.setText(guideManager.wantsAudioAfterRecovery()
                    ? R.string.dialogue_action_pause : R.string.dialogue_action_continue);
            dialogueButton.setEnabled(true);
        }

        boolean switching = guideManager.isPhotoAudioSwitching();
        boolean effectiveVisionBusy = visionBusy || guideManager.isVisionOperationInProgress() || switching;
        if (switching) {
            rtcStatusText.setText(guideManager.getStateMessage());
            // 允许用户取消自动恢复。识图期间不能主动提前开麦。
            boolean autoResume = guideManager.isListeningDesired();
            dialogueButton.setText(autoResume ? "保持暂停" : "收音已暂停");
            dialogueButton.setEnabled(autoResume);
        }

        boolean photoAvailable = !effectiveVisionBusy
                && guideManager.hasVisionSession()
                && (state == RealtimeGuideManager.State.READY
                || state == RealtimeGuideManager.State.PAUSED
                || state == RealtimeGuideManager.State.LISTENING);
        photoButton.setEnabled(photoAvailable);
        photoButton.setText(!effectiveVisionBusy ? R.string.photo_hint : visionHardwareStageActive
                ? R.string.dialogue_action_photo_busy : R.string.dialogue_action_vision_busy);
    }

    private boolean glassesPageVisible() {
        View view = getView();
        if (!viewActive || !isResumed() || !isVisible() || view == null
                || !view.isShown() || !view.hasWindowFocus()) return false;
        Context context = view.getContext();
        PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        KeyguardManager lock = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
        return power != null && power.isInteractive() && lock != null && !lock.isKeyguardLocked();
    }

    private boolean canUseGlassesShutter() {
        return glassesPageVisible() && photoButton != null && photoButton.isEnabled();
    }

    /** 页面、实体键与语音共用同一预留、音频切换、拍照和识图流程。 */
    private boolean requestVisionCapture(@Nullable String commandId,
                                         VisionTrigger trigger) {
        boolean showFailure = trigger != VisionTrigger.VOICE;
        if (visionBusy || guideManager.isVisionOperationInProgress()) return false;
        if (!guideManager.hasVisionSession()) {
            if (showFailure) showToast(getString(R.string.dialogue_not_ready));
            return false;
        }
        RealtimeGuideManager.State state = guideManager.getState();
        if (state != RealtimeGuideManager.State.READY
                && state != RealtimeGuideManager.State.PAUSED
                && state != RealtimeGuideManager.State.LISTENING) {
            if (showFailure) showToast(getString(R.string.dialogue_not_ready));
            return false;
        }

        BleService bleService = BleService.getInstance();
        CRPBleConnection connection = bleService.getConnection();
        if (!bleService.isConnected() || connection == null) {
            if (showFailure) showToast("拍照需要先连接眼镜");
            return false;
        }
        if (!guideManager.reserveVisionCapture(commandId)) {
            if (showFailure) showToast("已有识图任务，请稍候");
            return false;
        }

        visionBusy = true;
        visionImageAccepted = false;
        visionHardwareStageActive = true;
        visionCommandId = commandId;
        int operation = ++visionGeneration;
        visionConnection = connection;
        // 拍照发起即落一条状态气泡，作为对话时间轴锚点，确保后续 AI 识图讲解
        // （走 RTC 字幕通道）不会抢在“拍照—照片—讲解”之前。
        // 照片/状态消息在统一投影中自然形成边界，后续字幕不能合并到照片上方。
        appendMessageDirect(new DialogueMessage(
                DialogueMessage.Type.STATUS_HINT,
                "正在拍照",
                System.currentTimeMillis()));
        renderState(guideManager.getState(), "正在准备眼镜拍照…");

        Log.i(TAG, "vision request: operation=" + operation
                + " source=" + trigger.name().toLowerCase(java.util.Locale.ROOT));
        guideManager.preparePhotoAudio(
                () -> beginVisionCapture(operation, connection, trigger),
                () -> failVisionCapture(operation, "暂时无法释放眼镜音频，请稍后重试", false));
        return true;
    }

    private void beginVisionCapture(int operation, CRPBleConnection connection, VisionTrigger trigger) {
        if (!viewActive || !visionBusy || operation != visionGeneration
                || connection != visionConnection) {
            return;
        }
        // Recheck after SCO teardown. Never use an old press on a hidden page or a new device.
        if (trigger == VisionTrigger.GLASSES && (!glassesPageVisible()
                || BleService.getInstance().getConnection() != connection)) {
            cancelVisionCapture();
            return;
        }
        RealtimeGuideManager.State currentState = guideManager.getState();
        boolean reservationActive = guideManager.isVisionCaptureReserved(visionCommandId);
        if (!isVisionReadyState(currentState)
                || !TourSessionManager.get().isActive()
                || !reservationActive) {
            // 状态失效时 Manager 的状态机会取消 reservation；如果只是 tour
            // 已失效但房间状态尚未来得及变化，则主动归还仍存在的预留。
            cancelVisionCapture(isVisionReadyState(currentState) && reservationActive);
            return;
        }
        try {
            MoyoungAiImageReceiver.attach(connection, new CRPAiDialogueListener() {
                @Override public void onDialogueStart() { }
                @Override public void onDialogueAudioChange(byte[] audioBytes) { }

                @Override
                public void onDialogueImageChange(File imageFile) {
                    if (imageFile == null) return;
                    Log.i(TAG, "vision image callback: operation=" + operation);
                    postUi(() -> onVisionImage(operation, imageFile, trigger, connection));
                }

                @Override public void onDialogueStop(boolean isTimeout) { }
            });
            visionCaptureStartedAt = SystemClock.elapsedRealtime();
            Log.i(TAG, "vision capture start: operation=" + operation);
            visionTimeout = () -> {
                Log.w(TAG, "vision capture timeout: operation=" + operation
                        + ", elapsedMs=" + (SystemClock.elapsedRealtime() - visionCaptureStartedAt));
                failVisionCapture(operation, "眼镜图片接收超时，请重试", true);
            };
            mainHandler.postDelayed(visionTimeout, VISION_CAPTURE_TIMEOUT_MS);
            connection.takePhoto(TakePhoto.PhotoMode.ModeAIRecognition);
            renderState(guideManager.getState(), "正在等待眼镜返回图片…");
        } catch (RuntimeException error) {
            Log.e(TAG, "触发 AI 识图拍照失败", error);
            failVisionCapture(operation, "眼镜拍照启动失败", true);
        }
    }

    private void onVisionImage(int operation, File imageFile, VisionTrigger trigger,
                               CRPBleConnection connection) {
        if (!viewActive || !visionBusy || visionImageAccepted
                || operation != visionGeneration) return;
        // Release the BLE listener once, then restore SCO in parallel with JPEG
        // validation. A stale worker must never upload into a later operation.
        visionImageAccepted = true;
        clearVisionHardwareListener();
        guideManager.restorePhotoAudio();
        Log.i(TAG, "vision image returned: operation=" + operation
                + ", elapsedMs=" + (SystemClock.elapsedRealtime() - visionCaptureStartedAt));
        JPEG_CHECK.execute(() -> {
            boolean complete = CapturedJpeg.isComplete(imageFile);
            mainHandler.post(() -> finishImageCheck(operation, imageFile, complete, trigger, connection));
        });
    }

    private void finishImageCheck(int operation, File imageFile, boolean complete,
                                  VisionTrigger trigger, CRPBleConnection connection) {
        if (!viewActive || operation != visionGeneration || !visionBusy || !visionHardwareStageActive
                || !guideManager.isVisionCaptureReserved(visionCommandId)) return;
        // The user may have left the page or locked the phone during BLE transfer.
        if (trigger == VisionTrigger.GLASSES && (!glassesPageVisible()
                || !BleService.getInstance().isConnected()
                || BleService.getInstance().getConnection() != connection)) {
            failVisionCapture(operation, "对话页或眼镜连接已变化，已取消本次按键识图", false);
            return;
        }
        if (!complete) {
            Log.w(TAG, "vision image incomplete: operation=" + operation + ", bytes=" + imageFile.length());
            failVisionCapture(operation, "眼镜图片传输不完整，请重试", true);
            return;
        }
        Log.i(TAG, "vision image received: operation=" + operation
                + ", elapsedMs=" + (SystemClock.elapsedRealtime() - visionCaptureStartedAt)
                + ", bytes=" + imageFile.length());
        visionHardwareStageActive = false;

        DialogueMessage photo = new DialogueMessage(
                DialogueMessage.Type.PHOTO, "眼镜拍照", System.currentTimeMillis());
        photo.setImageFile(imageFile);
        appendMessageDirect(photo);
        appendMessageDirect(new DialogueMessage(
                DialogueMessage.Type.STATUS_HINT,
                "照片已收到，正在交给 AI 导览员讲解",
                System.currentTimeMillis()));

        String commandId = visionCommandId;
        guideManager.injectVisionImage(imageFile, commandId,
                (success, message) -> {
                    if (operation != visionGeneration) return;
                    visionBusy = false;
                    visionImageAccepted = false;
                    visionHardwareStageActive = false;
                    visionCommandId = null;
                    renderState(guideManager.getState(), guideManager.getStateMessage());
                    if (!success) {
                        appendMessageDirect(new DialogueMessage(
                                DialogueMessage.Type.AI_REPLY,
                                message,
                                System.currentTimeMillis()));
                    }
                });
    }

    private void failVisionCapture(int operation, String message, boolean retryRemote) {
        if (operation != visionGeneration || !visionBusy || !visionHardwareStageActive) return;
        String failedCommandId = visionCommandId;
        clearVisionHardwareListener();
        visionBusy = false;
        visionImageAccepted = false;
        visionHardwareStageActive = false;
        visionCommandId = null;
        guideManager.abandonVisionCapture(
                failedCommandId, retryRemote, message);
        renderState(guideManager.getState(), guideManager.getStateMessage());
        appendMessageDirect(new DialogueMessage(
                DialogueMessage.Type.AI_REPLY, message, System.currentTimeMillis()));
    }

    private void clearVisionHardwareListener() {
        Runnable timeout = visionTimeout;
        visionTimeout = null;
        if (timeout != null) mainHandler.removeCallbacks(timeout);

        CRPBleConnection connection = visionConnection;
        visionConnection = null;
        if (connection != null) {
            try {
                MoyoungAiImageReceiver.detach(connection);
            } catch (RuntimeException error) {
                Log.w(TAG, "释放 AI 图片监听器失败", error);
            }
        }
    }

    private void cancelVisionCapture() {
        cancelVisionCapture(true);
    }

    private void cancelVisionCapture(boolean abandonManagerReservation) {
        boolean abandonHardwareStage = visionHardwareStageActive;
        String cancelledCommandId = visionCommandId;
        ++visionGeneration;
        visionBusy = false;
        visionImageAccepted = false;
        visionHardwareStageActive = false;
        visionCommandId = null;
        clearVisionHardwareListener();
        if (abandonManagerReservation && abandonHardwareStage) {
            guideManager.abandonVisionCapture(
                    cancelledCommandId, true, "拍照流程已取消");
        }
    }

    private boolean isVisionReadyState(RealtimeGuideManager.State state) {
        return state == RealtimeGuideManager.State.READY
                || state == RealtimeGuideManager.State.PAUSED
                || state == RealtimeGuideManager.State.LISTENING;
    }

    private void appendMessageDirect(DialogueMessage message) {
        if (!viewActive) return;
        guideManager.appendDialogueMessage(dialogueTourSessionId, message);
        renderTimeline();
    }

    private void renderTimeline() {
        if (!viewActive || messageAdapter == null || recyclerMessages == null) return;
        messages.clear();
        messages.addAll(guideManager.getDialogueSnapshot(dialogueTourSessionId));
        messageAdapter.notifyDataSetChanged();
        if (!messages.isEmpty()) recyclerMessages.smoothScrollToPosition(messages.size() - 1);
    }

    private void postUi(Runnable action) {
        if (!viewActive) return;
        FragmentActivity activity = getActivity();
        if (activity == null) return;
        activity.runOnUiThread(() -> {
            if (!viewActive || getView() == null) return;
            action.run();
        });
    }

    private void showToast(String text) {
        postUi(() -> Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show());
    }

    @Override
    public void onResume() {
        super.onResume();
        guideManager.setDialogueView(getView());
        if (!waitingForAudioPermissionSettings) return;
        waitingForAudioPermissionSettings = false;
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED) {
            startGuidanceIfReady();
        }
    }

    @Override
    public void onPause() {
        guideManager.setDialogueView(null);
        super.onPause();
    }

    @Override
    public void onDestroyView() {
        guideManager.removeListener(realtimeListener);
        cancelVisionCapture();
        mainHandler.removeCallbacksAndMessages(null);
        viewActive = false;
        dialogueButton = null;
        photoButton = null;
        rtcStatusText = null;
        rtcControlStatusDot = null;
        recyclerMessages = null;
        messageAdapter = null;
        super.onDestroyView();
    }
}
