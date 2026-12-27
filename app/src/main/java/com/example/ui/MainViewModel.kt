package com.example.ui

import android.app.Application
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.CanhHocApplication
import com.example.audio.AlarmStyle
import com.example.audio.AlertAudioManager
import com.example.audio.VietnameseVoiceManager
import com.example.audio.VoiceEngineStatus
import com.example.data.local.ChildProfileEntity
import com.example.data.local.DailySummary
import com.example.data.local.PermissionRequestEntity
import com.example.data.local.StudyEventEntity
import com.example.data.local.StudyScheduleEntity
import com.example.data.local.StudySessionEntity
import com.example.domain.DiagnosticItem
import com.example.domain.DiagnosticsRunner
import com.example.domain.EngineEvent
import com.example.domain.MonitorEventType
import com.example.domain.MonitorPhase
import com.example.domain.MonitorUiState
import com.example.domain.StudyMonitorEngine
import com.example.domain.StudySettings
import com.example.domain.VoiceCueType
import com.example.util.CsvExporter
import com.example.util.Formatters
import com.example.util.SecurityUtil
import com.example.vision.CameraHealth
import com.example.vision.FaceDetectionSnapshot
import com.example.vision.SceneMonitor
import com.example.vision.SceneStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Calendar

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as CanhHocApplication
    private val repository = app.studyRepository
    private val settingsStore = app.settingsDataStore
    private val audioManager = AlertAudioManager(application)
    private val voiceManager = VietnameseVoiceManager(application)
    private val engine = StudyMonitorEngine()
    private val sceneMonitor = SceneMonitor()

    val settings: StateFlow<StudySettings> = settingsStore.settingsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, StudySettings())

    val allSessions: StateFlow<List<StudySessionEntity>> = repository.allSessions
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val dailySummaries: StateFlow<List<DailySummary>> = repository.dailySummaries
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentEvents: StateFlow<List<StudyEventEntity>> = repository.recentEvents
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val profiles: StateFlow<List<ChildProfileEntity>> = repository.allProfiles
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val schedules: StateFlow<List<StudyScheduleEntity>> = repository.allSchedules
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val allPermissionRequests: StateFlow<List<PermissionRequestEntity>> = repository.allPermissionRequests
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val voiceStatus: StateFlow<VoiceEngineStatus> = voiceManager.status
    val voiceStatusTextVi: StateFlow<String> = voiceManager.statusTextVi

    private val _monitorState = MutableStateFlow(MonitorUiState())
    val monitorState: StateFlow<MonitorUiState> = _monitorState.asStateFlow()

    private val _diagnostics = MutableStateFlow<List<DiagnosticItem>>(emptyList())
    val diagnostics: StateFlow<List<DiagnosticItem>> = _diagnostics.asStateFlow()

    @Volatile private var liveSawFace = false
    @Volatile private var liveSawCovered = false
    @Volatile private var liveSawHeadDown = false
    @Volatile private var liveSawTooClose = false

    @Volatile private var latestSnapshot = FaceDetectionSnapshot()
    @Volatile private var cameraHealth = CameraHealth.WAITING_PERMISSION
    @Volatile private var cameraErrorMessage: String? = null
    @Volatile private var lastFrameReceivedElapsedMs = 0L

    private var lastTickElapsedMs = SystemClock.elapsedRealtime()
    private var lastPersistElapsedMs = 0L
    private var activeSessionId: Long? = null
    private var activeSessionDateKey: String = Formatters.todayKey()
    private var activeSessionStartMs: Long = 0L
    private var activeSessionAutoStarted: Boolean = false
    private var activeSessionProfileId: Long = 1L
    private var activeSessionSubject: String = "Tự do"
    private var activeSessionTargetMin: Int = 0
    private var lastSirenState = false
    private var lastBellState = false
    private var lastCameraShouldRun = false
    private var endedExplicitly = false
    private var activePermissionRecordId: Long? = null
    private var activePermissionStartWallMs = 0L
    private var activePermissionAllowedSec = 600L
    private var isSirenTestActive = false
    private var reminderBannerClearAtMs = 0L

    init {
        viewModelScope.launch { repository.ensureDefaultProfile() }
        refreshPermissionFlag()
        startTickerLoop()
        runDiagnostics()
    }

    fun effectiveSettings(): StudySettings {
        val base = settings.value
        val activeProfile = profiles.value.firstOrNull { it.id == base.activeProfileId }
            ?: profiles.value.firstOrNull()
        return if (activeProfile != null) {
            base.copy(calibratedPitchOffsetDeg = activeProfile.calibratedPitchOffsetDeg)
        } else {
            base
        }
    }

    fun activeProfile(): ChildProfileEntity? {
        val id = settings.value.activeProfileId
        return profiles.value.firstOrNull { it.id == id } ?: profiles.value.firstOrNull()
    }

    fun refreshPermissionFlag() {
        val granted = ContextCompat.checkSelfPermission(
            app, android.Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        _monitorState.update {
            it.copy(
                hasCameraPermission = granted,
                cameraHealth = if (granted) {
                    if (cameraHealth == CameraHealth.WAITING_PERMISSION) CameraHealth.STARTING else cameraHealth
                } else {
                    CameraHealth.WAITING_PERMISSION
                }
            )
        }
        if (granted && cameraHealth == CameraHealth.WAITING_PERMISSION) {
            cameraHealth = CameraHealth.STARTING
        } else if (!granted) {
            cameraHealth = CameraHealth.WAITING_PERMISSION
        }
    }

    fun onCameraHealthChanged(health: CameraHealth, errorMessage: String?) {
        cameraHealth = health
        cameraErrorMessage = errorMessage
        if (health == CameraHealth.ACTIVE) {
            lastFrameReceivedElapsedMs = SystemClock.elapsedRealtime()
        }
        _monitorState.update {
            it.copy(cameraHealth = health, cameraErrorMessage = errorMessage)
        }
    }

    fun shouldCaptureSceneFrame(): Boolean {
        val currentSettings = effectiveSettings()
        val isActivelyStudying = engine.sessionActive && engine.phase == MonitorPhase.STUDYING
        return sceneMonitor.shouldCaptureFrame(
            nowMs = SystemClock.elapsedRealtime(),
            isActivelyStudying = isActivelyStudying,
            enabled = currentSettings.sceneScanEnabled,
            intervalMs = currentSettings.sceneScanIntervalMin.coerceIn(1, 30) * 60_000L,
        )
    }

    fun onFaceSnapshot(snapshot: FaceDetectionSnapshot) {
        latestSnapshot = snapshot
        val nowElapsed = SystemClock.elapsedRealtime()
        lastFrameReceivedElapsedMs = nowElapsed
        val currentSettings = effectiveSettings()

        if (snapshot.faceCount > 0) {
            liveSawFace = true
            val pitchDrop = currentSettings.calibratedPitchOffsetDeg - snapshot.headEulerAngleX
            if (pitchDrop >= currentSettings.headDownAngleDeg) liveSawHeadDown = true
            if (snapshot.largestFaceWidthRatio >= currentSettings.tooCloseRatio) liveSawTooClose = true
        }
        if (snapshot.isLikelyCovered) liveSawCovered = true

        // Process periodic/calibration scene descriptor strictly in memory
        val descriptor = snapshot.sceneDescriptor
        if (descriptor != null && engine.sessionActive && engine.phase == MonitorPhase.STUDYING) {
            val result = sceneMonitor.onDescriptorCaptured(
                descriptor = descriptor,
                nowMs = nowElapsed,
                enabled = currentSettings.sceneScanEnabled,
                intervalMs = currentSettings.sceneScanIntervalMin.coerceIn(1, 30) * 60_000L,
            )
            if (result != null) {
                val nowWall = System.currentTimeMillis()
                if (result.calibratedNow) {
                    persistEvents(
                        listOf(
                            EngineEvent(
                                MonitorEventType.SCENE_CALIBRATED,
                                "Đã lưu mốc khung cảnh (quét lại mỗi ${currentSettings.sceneScanIntervalMin} phút)",
                                nowWall
                            )
                        )
                    )
                } else if (result.changedNow) {
                    val pct = (result.diffScore * 100f).toInt().coerceIn(0, 100)
                    persistEvents(
                        listOf(
                            EngineEvent(
                                MonitorEventType.SCENE_MOVED,
                                "Khung cảnh thay đổi $pct% — có thể điện thoại đã bị di chuyển",
                                nowWall
                            )
                        )
                    )
                    val phrase = currentSettings.voiceSceneMovedPhrase
                    reminderBannerClearAtMs = nowElapsed + 12_000L
                    _monitorState.update { it.copy(reminderBannerVi = phrase) }
                    val spoken = if (currentSettings.voiceEnabled) {
                        voiceManager.speak(
                            text = phrase,
                            rate = currentSettings.voiceRate,
                            pitch = currentSettings.voicePitch
                        )
                    } else false
                    if (!spoken) {
                        audioManager.playPostureChime(
                            volume = currentSettings.postureVolume,
                            vibrate = currentSettings.vibrationEnabled
                        )
                    }
                }
            }
        }
    }

    fun recalibrateScene() {
        val s = effectiveSettings()
        if (!s.sceneScanEnabled) {
            _monitorState.update {
                it.copy(calibrationMessage = "Hãy bật Quét khung cảnh trong Cài đặt trước.")
            }
            return
        }
        sceneMonitor.recalibrate(SystemClock.elapsedRealtime(), enabled = true)
        _monitorState.update {
            it.copy(
                sceneStatus = SceneStatus.CALIBRATING,
                sceneDiffPercent = 0,
                sceneCalibSecondsLeft = 5,
                calibrationMessage = "Đang quét lại khung cảnh mốc trong 5 giây..."
            )
        }
    }

    fun onAppBackgrounded() {
        // Keep lastTickElapsedMs anchored so real elapsed time is caught up on resume
    }

    fun onAppResumed() {
        // Refresh permission state in case parent changed it in system settings
        refreshPermissionFlag()
    }

    private fun startTickerLoop() {
        viewModelScope.launch {
            while (isActive) {
                delay(250L)
                val nowElapsed = SystemClock.elapsedRealtime()
                val rawDeltaMs = (nowElapsed - lastTickElapsedMs).coerceAtLeast(0L)
                lastTickElapsedMs = nowElapsed
                val deltaMs = if (
                    engine.phase == MonitorPhase.PERMISSION_AWAY ||
                    engine.isInBreakMode() ||
                    engine.phase == MonitorPhase.PAUSED_BY_PARENT
                ) {
                    rawDeltaMs
                } else {
                    rawDeltaMs.coerceAtMost(1500L)
                }
                val nowWall = System.currentTimeMillis()
                val currentSettings = effectiveSettings()

                // Check active study schedule window
                val cal = Calendar.getInstance()
                val activeSchedule = schedules.value.firstOrNull {
                    it.isActiveNow(
                        cal.get(Calendar.DAY_OF_WEEK),
                        cal.get(Calendar.HOUR_OF_DAY),
                        cal.get(Calendar.MINUTE)
                    )
                }

                // Dynamic stale frame threshold coupled to user-configured scan interval
                val scanMs = (currentSettings.faceScanIntervalSec * 1000f).toLong().coerceIn(300L, 10_000L)
                val staleThresholdMs = maxOf(3500L, (scanMs * 2.5f).toLong() + 1500L)
                val expectFrames = lastCameraShouldRun && cameraHealth == CameraHealth.ACTIVE
                val frameStale = expectFrames &&
                    lastFrameReceivedElapsedMs > 0L &&
                    nowElapsed - lastFrameReceivedElapsedMs > staleThresholdMs

                val effectiveHealth = when {
                    !_monitorState.value.hasCameraPermission -> CameraHealth.WAITING_PERMISSION
                    !lastCameraShouldRun -> CameraHealth.STARTING
                    frameStale -> CameraHealth.NO_FRAMES
                    cameraHealth == CameraHealth.ACTIVE && latestSnapshot.isLikelyCovered && latestSnapshot.faceCount == 0 ->
                        CameraHealth.COVERED
                    else -> cameraHealth
                }

                val out = engine.tick(
                    nowMs = nowWall,
                    deltaMs = deltaMs,
                    snapshot = latestSnapshot,
                    cameraHealth = effectiveHealth,
                    settings = currentSettings,
                    frameStale = frameStale,
                    allowIdleAutoStartCamera = currentSettings.autoStartEnabled && !endedExplicitly,
                )

                // Reset frame timestamp when camera powers back on so warm-up never trips NO_FRAMES
                if (out.shouldCameraBeActive && !lastCameraShouldRun) {
                    lastFrameReceivedElapsedMs = 0L
                    cameraHealth = if (_monitorState.value.hasCameraPermission) CameraHealth.STARTING else CameraHealth.WAITING_PERMISSION
                }
                lastCameraShouldRun = out.shouldCameraBeActive

                sceneMonitor.setEnabled(currentSettings.sceneScanEnabled)

                // Handle auto-started session DB creation
                if (out.events.any { it.type == MonitorEventType.SESSION_START } && activeSessionId == null) {
                    activeSessionAutoStarted = engine.sessionAutoStarted
                    activeSessionStartMs = nowWall
                    activeSessionDateKey = Formatters.todayKey(nowWall)
                    activeSessionProfileId = activeProfile()?.id ?: 1L
                    activeSessionSubject = activeSchedule?.subject ?: currentSettings.lastSubject
                    activeSessionTargetMin = currentSettings.targetMinutes
                    sceneMonitor.startSession(nowElapsed, currentSettings.sceneScanEnabled)
                    createSessionInDb(out.events)
                } else if (out.events.isNotEmpty()) {
                    persistEvents(out.events)
                }

                // Periodic DB snapshot every 8s
                if (activeSessionId != null && nowElapsed - lastPersistElapsedMs >= 8000L) {
                    lastPersistElapsedMs = nowElapsed
                    updateActiveSessionInDb(endedAtMs = null)
                }

                // Audio siren & ramping pre-break bell handling
                audioManager.updateSirenVolume(currentSettings.alarmVolume)
                if (!isSirenTestActive) {
                    if (out.sirenShouldRing && !lastSirenState) {
                        audioManager.stopRampBell()
                        lastBellState = false
                        audioManager.startSiren(
                            volume = currentSettings.alarmVolume,
                            vibrate = currentSettings.vibrationEnabled,
                            style = currentSettings.alarmStyle
                        )
                    } else if (!out.sirenShouldRing && lastSirenState) {
                        audioManager.stopSiren()
                    }
                    lastSirenState = out.sirenShouldRing

                    val rampVol = (0.12f + 0.85f * out.breakPreAlertRampFraction) * currentSettings.alarmVolume
                    if (out.preBreakBellShouldRing && !lastBellState) {
                        audioManager.startRampBell(rampVol, currentSettings.vibrationEnabled)
                    } else if (out.preBreakBellShouldRing) {
                        audioManager.updateRampBellVolume(rampVol)
                    } else if (!out.preBreakBellShouldRing && lastBellState) {
                        audioManager.stopRampBell()
                    }
                    lastBellState = out.preBreakBellShouldRing
                }

                // Vietnamese voice cue (or gentle chime fallback)
                val cue = out.voiceCue
                var newBanner: String? = _monitorState.value.reminderBannerVi
                if (reminderBannerClearAtMs > 0L && nowElapsed >= reminderBannerClearAtMs) {
                    newBanner = null
                    reminderBannerClearAtMs = 0L
                }
                if (cue != null) {
                    val phrase = phraseForCue(cue, currentSettings)
                    if (cue == VoiceCueType.EYE_BREAK || cue == VoiceCueType.WATER_STRETCH ||
                        cue == VoiceCueType.GOAL_REACHED || cue == VoiceCueType.LOW_LIGHT ||
                        cue == VoiceCueType.SCENE_MOVED || cue == VoiceCueType.CYCLE_BREAK_START ||
                        cue == VoiceCueType.CYCLE_STUDY_START || cue == VoiceCueType.BREAK_PRE_ALERT ||
                        cue == VoiceCueType.PERMISSION_EXPIRED
                    ) {
                        newBanner = phrase
                        reminderBannerClearAtMs = nowElapsed + 9000L
                    }
                    var spoken = false
                    val shouldSpeak = currentSettings.voiceEnabled &&
                        (cue != VoiceCueType.WATER_STRETCH || currentSettings.waterReminderVoiceEnabled)
                    if (shouldSpeak) {
                        spoken = voiceManager.speak(
                            text = phrase,
                            rate = currentSettings.voiceRate,
                            pitch = currentSettings.voicePitch
                        )
                    }
                    if (!spoken && out.postureChimeTrigger && !out.goalChimeTrigger && !out.waterChimeTrigger) {
                        audioManager.playPostureChime(
                            volume = currentSettings.postureVolume,
                            vibrate = currentSettings.vibrationEnabled
                        )
                    }
                } else if (out.postureChimeTrigger) {
                    audioManager.playPostureChime(
                        volume = currentSettings.postureVolume,
                        vibrate = currentSettings.vibrationEnabled
                    )
                }

                if (out.waterChimeTrigger) {
                    audioManager.playWaterReminderSound(
                        styleCode = currentSettings.waterReminderSoundStyleCode,
                        volume = currentSettings.postureVolume,
                        vibrate = currentSettings.vibrationEnabled
                    )
                }

                if (out.permissionExpiredAlertTrigger) {
                    audioManager.playPermissionExpiredChime(
                        volume = currentSettings.alarmVolume,
                        vibrate = currentSettings.vibrationEnabled
                    )
                }

                if (out.goalChimeTrigger) {
                    audioManager.playGoalCelebrationChime(
                        volume = currentSettings.postureVolume,
                        vibrate = currentSettings.vibrationEnabled
                    )
                }

                _monitorState.update { prev ->
                    prev.copy(
                        phase = out.phase,
                        postureAlert = out.postureAlert,
                        cameraHealth = effectiveHealth,
                        cameraErrorMessage = cameraErrorMessage,
                        cameraShouldRun = out.shouldCameraBeActive,
                        latestSnapshot = latestSnapshot,
                        currentSessionId = activeSessionId,
                        sessionStartedAtMs = activeSessionStartMs,
                        sessionAutoStarted = activeSessionAutoStarted,
                        studyDurationSec = out.studyDurationMs / 1000L,
                        breakDurationSec = out.breakDurationMs / 1000L,
                        absentDurationSec = out.absentDurationMs / 1000L,
                        absentAlertCount = out.absentAlertCount,
                        postureAlertCount = out.postureAlertCount,
                        headDownCount = out.headDownCount,
                        tooCloseCount = out.tooCloseCount,
                        headTiltCount = out.headTiltCount,
                        drowsyCount = out.drowsyCount,
                        lowLightCount = out.lowLightCount,
                        breakReminderCount = out.breakReminderCount,
                        cameraInterruptCount = out.cameraInterruptCount,
                        absentElapsedSec = out.absentCountdownMs / 1000f,
                        sirenRemainingSec = out.sirenRemainingMs / 1000f,
                        facePresenceState = out.facePresenceState,
                        faceConfirmProgress = out.faceConfirmProgress,
                        sceneStatus = sceneMonitor.currentStatus(),
                        sceneDiffPercent = (sceneMonitor.currentDiffScore() * 100f).toInt().coerceIn(0, 100),
                        sceneCalibSecondsLeft = sceneMonitor.calibrationSecondsLeft(nowElapsed),
                        cycleRemainingSec = out.cycleRemainingMs / 1000L,
                        cycleModeActive = out.cycleModeActive,
                        restBreakRemainingSec = out.restBreakRemainingMs / 1000L,
                        breakOverdueRemainingSec = out.breakOverdueRemainingMs / 1000L,
                        breakPreAlertRampFraction = out.breakPreAlertRampFraction,
                        permissionActiveReason = out.permissionActiveReason,
                        permissionRemainingSec = out.permissionRemainingMs / 1000L,
                        permissionOvertimeSec = out.permissionOvertimeMs / 1000L,
                        permissionElapsedSec = out.permissionElapsedMs / 1000L,
                        permissionUsedTotalSec = out.permissionUsedTotalMs / 1000L,
                        permissionQuotaRemainingSec = out.permissionQuotaRemainingMs / 1000L,
                        permissionExpired = out.permissionExpired,
                        permissionCount = out.permissionCount,
                        headDownElapsedSec = out.headDownElapsedMs / 1000f,
                        tooCloseElapsedSec = out.tooCloseElapsedMs / 1000f,
                        headTiltElapsedSec = out.headTiltElapsedMs / 1000f,
                        drowsyElapsedSec = out.drowsyElapsedMs / 1000f,
                        autoStartProgress = out.autoStartProgress,
                        lowLightActive = out.lowLightActive,
                        goalReached = out.goalReached,
                        sirenActive = out.sirenShouldRing || isSirenTestActive,
                        sirenMutedByUser = engine.sirenMutedByUser,
                        activeScheduleLabel = activeSchedule?.let { "${it.label} (${it.subject})" },
                        reminderBannerVi = newBanner,
                        statusHeadlineVi = out.statusHeadlineVi,
                        statusDetailVi = out.statusDetailVi,
                        starsPreview = engine.computeStarsEarned(currentSettings.targetMinutes),
                    )
                }
            }
        }
    }

    private fun phraseForCue(cue: VoiceCueType, s: StudySettings): String = when (cue) {
        VoiceCueType.ABSENT -> s.voiceAbsentPhrase
        VoiceCueType.HEAD_DOWN -> s.voiceHeadDownPhrase
        VoiceCueType.TOO_CLOSE -> s.voiceTooClosePhrase
        VoiceCueType.HEAD_TILT -> s.voiceHeadTiltPhrase
        VoiceCueType.DROWSY -> s.voiceDrowsyPhrase
        VoiceCueType.LOW_LIGHT -> s.voiceLowLightPhrase
        VoiceCueType.EYE_BREAK -> s.voiceBreakPhrase
        VoiceCueType.WATER_STRETCH -> s.voiceWaterPhrase
        VoiceCueType.GOAL_REACHED -> s.voiceGoalPhrase
        VoiceCueType.SCENE_MOVED -> s.voiceSceneMovedPhrase
        VoiceCueType.CYCLE_BREAK_START -> s.voiceCycleBreakStartPhrase
        VoiceCueType.CYCLE_STUDY_START -> s.voiceCycleStudyStartPhrase
        VoiceCueType.BREAK_PRE_ALERT -> "Sắp hết giờ nghỉ giải lao rồi, con chuẩn bị quay lại bàn học nhé!"
        VoiceCueType.PERMISSION_EXPIRED -> "Đã hết thời gian xin phép! Con quay lại bàn học và nhấn Đã quay lại nhé!"
    }

    fun startSessionManual() {
        val nowWall = System.currentTimeMillis()
        val s = settings.value
        endedExplicitly = false
        val ev = engine.startManual(nowWall)
        activeSessionStartMs = nowWall
        activeSessionDateKey = Formatters.todayKey(nowWall)
        activeSessionAutoStarted = false
        activeSessionProfileId = activeProfile()?.id ?: 1L
        activeSessionSubject = s.lastSubject
        activeSessionTargetMin = s.targetMinutes
        activePermissionRecordId = null
        lastFrameReceivedElapsedMs = 0L
        sceneMonitor.startSession(SystemClock.elapsedRealtime(), s.sceneScanEnabled)
        _monitorState.update { it.copy(lastSessionSavedBanner = null, cameraShouldRun = true) }
        createSessionInDb(listOf(ev))
    }

    fun startRestBreak() {
        val ev = engine.startRestBreak(System.currentTimeMillis(), settings.value.breakDurationMinutes) ?: return
        audioManager.stopAll()
        voiceManager.stop()
        lastSirenState = false
        lastBellState = false
        persistEvents(listOf(ev))
        updateActiveSessionInDb(endedAtMs = null)
    }

    fun endRestBreakEarly() {
        val ev = engine.endRestBreakEarly(System.currentTimeMillis()) ?: return
        audioManager.stopAll()
        voiceManager.stop()
        lastSirenState = false
        lastBellState = false
        lastFrameReceivedElapsedMs = 0L
        persistEvents(listOf(ev))
        updateActiveSessionInDb(endedAtMs = null)
    }

    fun startPermissionRequest(reason: String) {
        val nowWall = System.currentTimeMillis()
        val ev = engine.startPermissionRequest(reason, nowWall) ?: return
        audioManager.stopAll()
        voiceManager.stop()
        lastSirenState = false
        lastBellState = false
        val allowedSec = (engine.permissionAllowedMs / 1000L).coerceAtLeast(1L)
        activePermissionStartWallMs = nowWall
        activePermissionAllowedSec = allowedSec
        val sessionId = activeSessionId
        persistEvents(listOf(ev))
        updateActiveSessionInDb(endedAtMs = null)
        if (sessionId != null) {
            viewModelScope.launch {
                val id = repository.insertPermissionRequest(
                    PermissionRequestEntity(
                        sessionId = sessionId,
                        dateKey = activeSessionDateKey,
                        reason = reason,
                        startedAtMs = nowWall,
                        returnedAtMs = null,
                        allowedSec = allowedSec,
                        actualSec = 0L,
                        overtimeSec = 0L,
                        exceededLimit = false,
                    )
                )
                activePermissionRecordId = id
            }
        }
    }

    fun confirmPermissionReturn() {
        val nowWall = System.currentTimeMillis()
        val record = engine.confirmPermissionReturn(nowWall) ?: return
        audioManager.stopAll()
        voiceManager.stop()
        lastSirenState = false
        lastBellState = false
        lastFrameReceivedElapsedMs = 0L
        val recordId = activePermissionRecordId
        activePermissionRecordId = null
        val sessionId = activeSessionId
        persistEvents(listOf(record.event))
        updateActiveSessionInDb(endedAtMs = null)
        if (sessionId != null) {
            viewModelScope.launch {
                if (recordId != null) {
                    repository.updatePermissionRequest(
                        PermissionRequestEntity(
                            id = recordId,
                            sessionId = sessionId,
                            dateKey = activeSessionDateKey,
                            reason = record.reason,
                            startedAtMs = record.startedAtMs,
                            returnedAtMs = record.returnedAtMs,
                            allowedSec = record.allowedSec,
                            actualSec = record.actualSec,
                            overtimeSec = record.overtimeSec,
                            exceededLimit = record.exceededLimit,
                        )
                    )
                } else {
                    repository.insertPermissionRequest(
                        PermissionRequestEntity(
                            sessionId = sessionId,
                            dateKey = activeSessionDateKey,
                            reason = record.reason,
                            startedAtMs = record.startedAtMs,
                            returnedAtMs = record.returnedAtMs,
                            allowedSec = record.allowedSec,
                            actualSec = record.actualSec,
                            overtimeSec = record.overtimeSec,
                            exceededLimit = record.exceededLimit,
                        )
                    )
                }
            }
        }
    }

    fun pauseByParent() {
        val ev = engine.pauseByParent(System.currentTimeMillis()) ?: return
        audioManager.stopAll()
        voiceManager.stop()
        lastSirenState = false
        lastBellState = false
        persistEvents(listOf(ev))
        updateActiveSessionInDb(endedAtMs = null)
    }

    fun resumeByParent() {
        val ev = engine.resumeByParent(System.currentTimeMillis()) ?: return
        lastFrameReceivedElapsedMs = 0L
        persistEvents(listOf(ev))
        updateActiveSessionInDb(endedAtMs = null)
    }

    fun endSession() {
        val nowWall = System.currentTimeMillis()
        // Close any open permission request before ending the session
        val pendingPerm = if (engine.phase == MonitorPhase.PERMISSION_AWAY) {
            engine.confirmPermissionReturn(nowWall)
        } else null
        val stars = engine.computeStarsEarned(activeSessionTargetMin)
        val studySec = engine.studyDurationMs / 1000L
        val goalDone = _monitorState.value.goalReached
        val ev = engine.endSession(nowWall) ?: return
        endedExplicitly = true
        audioManager.stopAll()
        voiceManager.stop()
        sceneMonitor.reset(settings.value.sceneScanEnabled)
        lastSirenState = false
        lastBellState = false
        val sessionIdToFinish = activeSessionId
        val permRecordIdToFinish = activePermissionRecordId
        activeSessionId = null
        activePermissionRecordId = null
        viewModelScope.launch {
            if (sessionIdToFinish != null) {
                if (pendingPerm != null) {
                    repository.insertEvent(
                        StudyEventEntity(
                            sessionId = sessionIdToFinish,
                            timestampMs = pendingPerm.event.timestampMs,
                            eventType = pendingPerm.event.type.code,
                            detail = pendingPerm.event.detail,
                        )
                    )
                    val entity = PermissionRequestEntity(
                        id = permRecordIdToFinish ?: 0L,
                        sessionId = sessionIdToFinish,
                        dateKey = activeSessionDateKey,
                        reason = pendingPerm.reason,
                        startedAtMs = pendingPerm.startedAtMs,
                        returnedAtMs = pendingPerm.returnedAtMs,
                        allowedSec = pendingPerm.allowedSec,
                        actualSec = pendingPerm.actualSec,
                        overtimeSec = pendingPerm.overtimeSec,
                        exceededLimit = pendingPerm.exceededLimit,
                    )
                    if (permRecordIdToFinish != null) repository.updatePermissionRequest(entity)
                    else repository.insertPermissionRequest(entity)
                }
                repository.updateSession(
                    buildSessionEntity(sessionIdToFinish, nowWall, studySec, goalDone, stars)
                )
                repository.insertEvent(
                    StudyEventEntity(
                        sessionId = sessionIdToFinish,
                        timestampMs = ev.timestampMs,
                        eventType = ev.type.code,
                        detail = ev.detail,
                    )
                )
            }
            val label = Formatters.formatCompactDuration(studySec)
            val starText = if (stars > 0) " • +$stars ★" else ""
            _monitorState.update {
                it.copy(
                    currentSessionId = null,
                    cameraShouldRun = false,
                    touchLocked = false,
                    lastSessionSavedBanner = "Đã lưu buổi học ($label$starText)"
                )
            }
        }
    }

    fun dismissSavedBanner() = _monitorState.update { it.copy(lastSessionSavedBanner = null) }
    fun dismissReminderBanner() {
        reminderBannerClearAtMs = 0L
        _monitorState.update { it.copy(reminderBannerVi = null) }
    }

    fun toggleTouchLock() = _monitorState.update { it.copy(touchLocked = !it.touchLocked) }
    fun setTouchLock(locked: Boolean) = _monitorState.update { it.copy(touchLocked = locked) }

    fun toggleNightFocusMode() = updateSettings { it.copy(nightFocusMode = !it.nightFocusMode) }

    fun testWaterSound() {
        val s = settings.value
        audioManager.playWaterReminderSound(
            styleCode = s.waterReminderSoundStyleCode,
            volume = s.postureVolume,
            vibrate = s.vibrationEnabled
        )
    }

    fun toggleSirenMute() {
        val nextMuted = !engine.sirenMutedByUser
        engine.setSirenMuted(nextMuted)
        if (nextMuted) {
            isSirenTestActive = false
            audioManager.stopAll()
            voiceManager.stop()
            lastSirenState = false
            lastBellState = false
            _monitorState.update { it.copy(sirenMutedByUser = true, sirenActive = false, sirenTestSecondsLeft = 0) }
        } else {
            _monitorState.update { it.copy(sirenMutedByUser = false) }
        }
    }

    fun startSirenTest5s(styleOverride: AlarmStyle? = null) {
        if (isSirenTestActive) {
            isSirenTestActive = false
            audioManager.stopTest()
            audioManager.stopSiren()
            _monitorState.update { it.copy(sirenTestSecondsLeft = 0, sirenActive = false) }
            return
        }
        val currentSettings = settings.value
        val style = styleOverride ?: currentSettings.alarmStyle
        isSirenTestActive = true
        _monitorState.update { it.copy(sirenTestSecondsLeft = 5, sirenActive = true) }
        audioManager.testSiren5s(
            volume = currentSettings.alarmVolume,
            vibrate = currentSettings.vibrationEnabled,
            style = style,
            onSecondsLeft = { sec ->
                _monitorState.update { it.copy(sirenTestSecondsLeft = sec, sirenActive = sec > 0) }
            },
            onFinished = {
                isSirenTestActive = false
                lastSirenState = false
                _monitorState.update { it.copy(sirenTestSecondsLeft = 0, sirenActive = false) }
            }
        )
    }

    fun testPostureChime() {
        val s = settings.value
        audioManager.playPostureChime(s.postureVolume, s.vibrationEnabled)
    }

    fun testVietnameseVoice(sampleText: String? = null) {
        val s = settings.value
        val text = sampleText ?: "Xin chào! Canh Học đang sử dụng giọng nói tiếng Việt để nhắc nhở con học tập tốt hơn."
        val ok = voiceManager.speak(text, rate = s.voiceRate, pitch = s.voicePitch)
        if (!ok) {
            audioManager.playPostureChime(s.postureVolume, s.vibrationEnabled)
        }
    }

    fun openSystemTtsSettings() = voiceManager.openTtsSettings()

    fun calibrateNormalPosture() {
        val snap = latestSnapshot
        if (snap.faceCount == 0) {
            _monitorState.update {
                it.copy(calibrationMessage = "Chưa thấy khuôn mặt để hiệu chuẩn góc ngồi chuẩn.")
            }
            return
        }
        val pitch = snap.headEulerAngleX.coerceIn(-35f, 35f)
        updateSettings { it.copy(calibratedPitchOffsetDeg = pitch) }
        val profile = activeProfile()
        if (profile != null) {
            viewModelScope.launch {
                repository.updateProfile(profile.copy(calibratedPitchOffsetDeg = pitch))
            }
        }
        val nameLabel = profile?.name ?: "bé"
        _monitorState.update {
            it.copy(calibrationMessage = "Đã lưu góc ngồi chuẩn cho $nameLabel (${"%.1f".format(pitch)}°)")
        }
    }

    fun clearCalibrationMessage() = _monitorState.update { it.copy(calibrationMessage = null) }

    fun updateSettings(transform: (StudySettings) -> StudySettings) {
        viewModelScope.launch { settingsStore.updateSettings(transform) }
    }

    // Parent PIN helpers
    fun setParentPin(pin: String) {
        val hash = if (pin.isBlank()) "" else SecurityUtil.hashPin(pin)
        updateSettings { it.copy(parentPinHash = hash) }
    }

    fun verifyParentPin(inputPin: String): Boolean =
        SecurityUtil.verifyPin(inputPin, settings.value.parentPinHash)

    // Multi-child profile CRUD
    fun selectProfile(profileId: Long) {
        updateSettings { it.copy(activeProfileId = profileId) }
    }

    fun addProfile(name: String, colorIndex: Int) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            val newId = repository.insertProfile(
                ChildProfileEntity(name = trimmed, colorIndex = colorIndex)
            )
            settingsStore.updateSettings { it.copy(activeProfileId = newId) }
        }
    }

    fun renameProfile(profile: ChildProfileEntity, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            repository.updateProfile(profile.copy(name = trimmed))
        }
    }

    fun deleteProfile(profile: ChildProfileEntity) {
        if (profiles.value.size <= 1) return
        viewModelScope.launch {
            repository.deleteProfile(profile.id)
            val fallback = profiles.value.firstOrNull { it.id != profile.id }?.id ?: 1L
            if (settings.value.activeProfileId == profile.id) {
                settingsStore.updateSettings { it.copy(activeProfileId = fallback) }
            }
        }
    }

    // Study Schedule CRUD
    fun addSchedule(schedule: StudyScheduleEntity) {
        viewModelScope.launch { repository.insertSchedule(schedule) }
    }

    fun toggleSchedule(schedule: StudyScheduleEntity, enabled: Boolean) {
        viewModelScope.launch { repository.updateSchedule(schedule.copy(enabled = enabled)) }
    }

    fun deleteSchedule(id: Long) {
        viewModelScope.launch { repository.deleteSchedule(id) }
    }

    // History management & CSV export
    fun deleteSession(sessionId: Long) {
        viewModelScope.launch { repository.deleteSession(sessionId) }
    }

    fun deleteAllSessions() {
        viewModelScope.launch { repository.deleteAllSessions() }
    }

    fun exportCsvToUri(uri: Uri, onResult: (String) -> Unit) {
        viewModelScope.launch {
            val content = CsvExporter.buildCsvContent(allSessions.value, profiles.value)
            val result = CsvExporter.writeToUri(app, uri, content)
            if (result.isSuccess) {
                onResult("Đã xuất báo cáo CSV (${allSessions.value.size} buổi học)")
            } else {
                onResult("Lỗi xuất file: ${result.exceptionOrNull()?.localizedMessage ?: "Không xác định"}")
            }
        }
    }

    fun runDiagnostics() {
        viewModelScope.launch {
            val hasInternetDeclared = try {
                val pkgInfo = app.packageManager.getPackageInfo(
                    app.packageName,
                    PackageManager.GET_PERMISSIONS
                )
                pkgInfo.requestedPermissions?.contains(android.Manifest.permission.INTERNET) == true
            } catch (_: Throwable) {
                false
            }
            val dbCount = runCatching { repository.countSessions() }.getOrNull()
            val results = DiagnosticsRunner.runAllChecks(
                hasCameraPermission = _monitorState.value.hasCameraPermission,
                cameraHealth = _monitorState.value.cameraHealth,
                latestSnapshot = latestSnapshot,
                hasInternetPermissionDeclared = hasInternetDeclared,
                localDbRowCount = dbCount,
                settings = effectiveSettings(),
                voiceStatus = voiceManager.status.value,
                liveSawFace = liveSawFace,
                liveSawCovered = liveSawCovered,
                liveSawHeadDown = liveSawHeadDown,
                liveSawTooClose = liveSawTooClose,
            )
            _diagnostics.value = results
        }
    }

    private fun buildSessionEntity(
        id: Long,
        endedAtMs: Long?,
        studySec: Long,
        goalDone: Boolean,
        stars: Int,
    ): StudySessionEntity = StudySessionEntity(
        id = id,
        dateKey = activeSessionDateKey,
        startedAtMs = activeSessionStartMs,
        endedAtMs = endedAtMs,
        studyDurationSec = studySec,
        breakDurationSec = engine.breakDurationMs / 1000L,
        absentDurationSec = engine.absentDurationMs / 1000L,
        absentAlertCount = engine.absentAlertCount,
        postureAlertCount = engine.postureAlertCount,
        headDownCount = engine.headDownCount,
        tooCloseCount = engine.tooCloseCount,
        headTiltCount = engine.headTiltCount,
        drowsyCount = engine.drowsyCount,
        lowLightCount = engine.lowLightCount,
        breakReminderCount = engine.breakReminderCount,
        cameraInterruptCount = engine.cameraInterruptCount,
        autoStarted = activeSessionAutoStarted,
        profileId = activeSessionProfileId,
        subject = activeSessionSubject,
        targetMinutes = activeSessionTargetMin,
        goalReached = goalDone,
        starsEarned = stars,
    )

    private fun createSessionInDb(events: List<EngineEvent>) {
        viewModelScope.launch {
            val newId = repository.insertSession(
                buildSessionEntity(0L, null, 0L, false, 0)
            )
            activeSessionId = newId
            events.forEach { ev ->
                repository.insertEvent(
                    StudyEventEntity(
                        sessionId = newId,
                        timestampMs = ev.timestampMs,
                        eventType = ev.type.code,
                        detail = ev.detail,
                    )
                )
            }
            _monitorState.update { it.copy(currentSessionId = newId) }
        }
    }

    private fun persistEvents(events: List<EngineEvent>) {
        val sessionId = activeSessionId ?: return
        viewModelScope.launch {
            events.forEach { ev ->
                repository.insertEvent(
                    StudyEventEntity(
                        sessionId = sessionId,
                        timestampMs = ev.timestampMs,
                        eventType = ev.type.code,
                        detail = ev.detail,
                    )
                )
            }
        }
    }

    private fun updateActiveSessionInDb(endedAtMs: Long?) {
        val sessionId = activeSessionId ?: return
        val studySec = engine.studyDurationMs / 1000L
        val stars = engine.computeStarsEarned(activeSessionTargetMin)
        val goalDone = _monitorState.value.goalReached
        viewModelScope.launch {
            repository.updateSession(buildSessionEntity(sessionId, endedAtMs, studySec, goalDone, stars))
        }
    }

    override fun onCleared() {
        super.onCleared()
        audioManager.release()
        voiceManager.release()
    }
}
