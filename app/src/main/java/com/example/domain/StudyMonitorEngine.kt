package com.example.domain

import com.example.vision.CameraHealth
import com.example.vision.FaceDetectionSnapshot
import kotlin.math.abs

data class PermissionReturnRecord(
    val reason: String,
    val startedAtMs: Long,
    val returnedAtMs: Long,
    val allowedSec: Long,
    val actualSec: Long,
    val overtimeSec: Long,
    val exceededLimit: Boolean,
    val event: EngineEvent,
)

/**
 * Pure Kotlin state machine for Canh Học offline monitoring.
 * Manages:
 * - 2-second face presence confirmation (hysteresis)
 * - Configurable absent siren delay & duration cap
 * - Master posture toggle (head down, too close, head tilt, drowsiness)
 * - Dedicated Break Mode (camera off -> 30s pre-alert ramp bell + camera on -> 10s overdue -> siren)
 * - Permission Requests (XIN PHÉP): max 10 min/request, max 30 min/session cumulative, overtime tracked
 * - Auto-alternating study/break cycle (preserved)
 * - Water & eye-break reminders suppressed during break/permission/pause
 * - Parent manual break priority
 */
class StudyMonitorEngine {

    companion object {
        const val PERMISSION_MAX_SINGLE_MS = 10L * 60_000L   // 10 minutes
        const val PERMISSION_MAX_SESSION_MS = 30L * 60_000L  // 30 minutes
        const val BREAK_PRE_ALERT_MS = 30_000L               // 30 seconds before break ends
        const val BREAK_OVERDUE_COUNTDOWN_MS = 10_000L       // 10 seconds after break ends before siren
    }

    var phase: MonitorPhase = MonitorPhase.IDLE
        private set
    var sessionActive: Boolean = false
        private set
    var sessionAutoStarted: Boolean = false
        private set
    var sirenMutedByUser: Boolean = false
        private set
    var facePresenceState: FacePresenceState = FacePresenceState.CONFIRMING
        private set

    var studyDurationMs: Long = 0L
        private set
    var breakDurationMs: Long = 0L
        private set
    var absentDurationMs: Long = 0L
        private set
    var absentAlertCount: Int = 0
        private set
    var postureAlertCount: Int = 0
        private set
    var headDownCount: Int = 0
        private set
    var tooCloseCount: Int = 0
        private set
    var headTiltCount: Int = 0
        private set
    var drowsyCount: Int = 0
        private set
    var lowLightCount: Int = 0
        private set
    var breakReminderCount: Int = 0
        private set
    var cameraInterruptCount: Int = 0
        private set

    // Permission request (XIN PHÉP) state — cumulative per session!
    var permissionActiveReason: String? = null
        private set
    var permissionStartedAtMs: Long = 0L
        private set
    var permissionAllowedMs: Long = 0L
        private set
    var permissionElapsedMs: Long = 0L
        private set
    var permissionUsedTotalMs: Long = 0L
        private set
    var permissionCount: Int = 0
        private set
    private var permissionExpiredAlerted = false

    // Dedicated Break Mode state
    private var restBreakDurationMs: Long = 10L * 60_000L
    private var restBreakElapsedMs: Long = 0L
    private var breakOverdueElapsedMs: Long = 0L
    private var breakAlarmElapsedMs: Long = 0L
    private var preAlertCueFired: Boolean = false
    private var breakAlarmEventLogged: Boolean = false

    // Absent alarm elapsed duration cap
    private var absentAlarmElapsedMs: Long = 0L

    private var autoStartAccumMs: Long = 0L
    private var absentAccumMs: Long = 0L
    private var faceConfirmAccumMs: Long = 0L
    private var pendingTargetPresence: FacePresenceState? = null
    private var faceInitializedInSession: Boolean = false
    private var headDownAccumMs: Long = 0L
    private var tooCloseAccumMs: Long = 0L
    private var headTiltAccumMs: Long = 0L
    private var drowsyAccumMs: Long = 0L
    private var lowLightAccumMs: Long = 0L
    private var coveredAccumMs: Long = 0L
    private var cycleStudyAccumMs: Long = 0L
    private var cycleBreakAccumMs: Long = 0L

    private var nextEyeBreakAtMs: Long = 0L
    private var nextWaterAtMs: Long = 0L
    private var lastPostureChimeMs: Long = 0L
    private var lastVoiceMs: Long = 0L

    private var absentAlertedThisEpisode = false
    private var headDownAlertedThisEpisode = false
    private var tooCloseAlertedThisEpisode = false
    private var headTiltAlertedThisEpisode = false
    private var drowsyAlertedThisEpisode = false
    private var lowLightAlertedThisEpisode = false
    private var cameraInterruptedLogged = false
    private var goalReachedLogged = false
    private var postureAlert: PostureAlert = PostureAlert.NONE

    private val autoStartThresholdMs = 2000L
    private val coveredDebounceMs = 1500L
    private val lowLightDebounceMs = 4000L
    private val postureChimeCooldownMs = 12_000L
    private val voiceCooldownMs = 14_000L

    fun permissionQuotaRemainingMs(): Long =
        (PERMISSION_MAX_SESSION_MS - permissionUsedTotalMs).coerceAtLeast(0L)

    fun canRequestPermission(): Boolean =
        sessionActive &&
            phase != MonitorPhase.IDLE &&
            phase != MonitorPhase.PERMISSION_AWAY &&
            permissionQuotaRemainingMs() > 0L

    fun isInBreakMode(): Boolean =
        phase == MonitorPhase.REST_BREAK ||
            phase == MonitorPhase.BREAK_PRE_ALERT ||
            phase == MonitorPhase.BREAK_OVERDUE_COUNTDOWN ||
            phase == MonitorPhase.BREAK_ALARM

    fun startManual(nowMs: Long): EngineEvent {
        resetCounters()
        sessionActive = true
        sessionAutoStarted = false
        phase = MonitorPhase.STUDYING
        facePresenceState = FacePresenceState.CONFIRMING
        faceInitializedInSession = false
        return EngineEvent(MonitorEventType.SESSION_START, "Phụ huynh/bé nhấn Bắt đầu", nowMs)
    }

    fun pauseByParent(nowMs: Long): EngineEvent? {
        if (!sessionActive || phase == MonitorPhase.PAUSED_BY_PARENT) return null
        if (phase == MonitorPhase.PERMISSION_AWAY) return null
        phase = MonitorPhase.PAUSED_BY_PARENT
        postureAlert = PostureAlert.NONE
        clearEpisodeAccumulators()
        clearRestBreakState()
        return EngineEvent(MonitorEventType.SESSION_PAUSE, "Phụ huynh cho tạm nghỉ", nowMs)
    }

    fun resumeByParent(nowMs: Long): EngineEvent? {
        if (!sessionActive || phase != MonitorPhase.PAUSED_BY_PARENT) return null
        phase = MonitorPhase.STUDYING
        sirenMutedByUser = false
        facePresenceState = FacePresenceState.CONFIRMING
        faceInitializedInSession = false
        clearEpisodeAccumulators()
        return EngineEvent(MonitorEventType.SESSION_RESUME, "Tiếp tục tính giờ học", nowMs)
    }

    /** Dedicated Break Mode (Section V): pauses study clock, turns camera off. */
    fun startRestBreak(nowMs: Long, durationMinutes: Int): EngineEvent? {
        if (!sessionActive || phase == MonitorPhase.IDLE || phase == MonitorPhase.PERMISSION_AWAY || isInBreakMode()) {
            return null
        }
        val safeMin = durationMinutes.coerceIn(1, 60)
        restBreakDurationMs = safeMin * 60_000L
        restBreakElapsedMs = 0L
        breakOverdueElapsedMs = 0L
        breakAlarmElapsedMs = 0L
        preAlertCueFired = false
        breakAlarmEventLogged = false
        sirenMutedByUser = false
        postureAlert = PostureAlert.NONE
        clearEpisodeAccumulators()
        phase = MonitorPhase.REST_BREAK
        return EngineEvent(
            MonitorEventType.REST_BREAK_START,
            "Nghỉ giải lao $safeMin phút (tắt camera)",
            nowMs
        )
    }

    fun endRestBreakEarly(nowMs: Long): EngineEvent? {
        if (!isInBreakMode()) return null
        val tookSec = restBreakElapsedMs / 1000L
        clearRestBreakState()
        phase = MonitorPhase.STUDYING
        sirenMutedByUser = false
        facePresenceState = FacePresenceState.CONFIRMING
        faceInitializedInSession = false
        clearEpisodeAccumulators()
        return EngineEvent(
            MonitorEventType.REST_BREAK_END,
            "Kết thúc nghỉ giải lao sớm (đã nghỉ ${tookSec}s)",
            nowMs
        )
    }

    /** Permission Request (Section VI): max 10 min/request, max 30 min/session cumulative. */
    fun startPermissionRequest(reason: String, nowMs: Long): EngineEvent? {
        if (!canRequestPermission()) return null
        val remaining = permissionQuotaRemainingMs()
        if (remaining <= 0L) return null
        val allowed = minOf(PERMISSION_MAX_SINGLE_MS, remaining)

        clearRestBreakState()
        clearEpisodeAccumulators()
        postureAlert = PostureAlert.NONE
        sirenMutedByUser = false
        permissionActiveReason = reason
        permissionStartedAtMs = nowMs
        permissionAllowedMs = allowed
        permissionElapsedMs = 0L
        permissionExpiredAlerted = false
        permissionCount++
        phase = MonitorPhase.PERMISSION_AWAY

        val allowedMin = (allowed + 59_999L) / 60_000L
        return EngineEvent(
            MonitorEventType.PERMISSION_START,
            "$reason (tối đa ${allowedMin}p, còn ${remaining / 60_000L}p hạn mức buổi)",
            nowMs
        )
    }

    /** Confirms child returned from permission request and computes exact actual/overtime seconds. */
    fun confirmPermissionReturn(nowMs: Long): PermissionReturnRecord? {
        if (phase != MonitorPhase.PERMISSION_AWAY || permissionActiveReason == null) return null
        val reason = permissionActiveReason.orEmpty()
        val startedAt = permissionStartedAtMs
        val elapsedMs = permissionElapsedMs.coerceAtLeast(0L)
        val allowedMs = permissionAllowedMs.coerceAtLeast(0L)
        val overtimeMs = (elapsedMs - allowedMs).coerceAtLeast(0L)
        val exceeded = overtimeMs > 0L

        // Cumulative update — NEVER resets 30 min quota in this session!
        permissionUsedTotalMs += elapsedMs

        val actualSec = elapsedMs / 1000L
        val allowedSec = allowedMs / 1000L
        val overtimeSec = overtimeMs / 1000L
        val detail = if (exceeded) {
            "$reason • thực tế ${actualSec}s (vượt ${overtimeSec}s)"
        } else {
            "$reason • thực tế ${actualSec}s / ${allowedSec}s"
        }

        permissionActiveReason = null
        permissionStartedAtMs = 0L
        permissionAllowedMs = 0L
        permissionElapsedMs = 0L
        permissionExpiredAlerted = false
        phase = MonitorPhase.STUDYING
        sirenMutedByUser = false
        facePresenceState = FacePresenceState.CONFIRMING
        faceInitializedInSession = false
        clearEpisodeAccumulators()

        return PermissionReturnRecord(
            reason = reason,
            startedAtMs = startedAt,
            returnedAtMs = nowMs,
            allowedSec = allowedSec,
            actualSec = actualSec,
            overtimeSec = overtimeSec,
            exceededLimit = exceeded,
            event = EngineEvent(MonitorEventType.PERMISSION_RETURN, detail, nowMs),
        )
    }

    fun endSession(nowMs: Long): EngineEvent? {
        if (!sessionActive) return null
        val event = EngineEvent(
            MonitorEventType.SESSION_END,
            "Học ${studyDurationMs / 1000}s • Nghỉ ${breakDurationMs / 1000}s • Rời vị trí $absentAlertCount lần",
            nowMs
        )
        sessionActive = false
        phase = MonitorPhase.IDLE
        postureAlert = PostureAlert.NONE
        facePresenceState = FacePresenceState.CONFIRMING
        faceInitializedInSession = false
        clearEpisodeAccumulators()
        clearRestBreakState()
        permissionActiveReason = null
        permissionElapsedMs = 0L
        permissionAllowedMs = 0L
        permissionExpiredAlerted = false
        cycleStudyAccumMs = 0L
        cycleBreakAccumMs = 0L
        coveredAccumMs = 0L
        sirenMutedByUser = false
        cameraInterruptedLogged = false
        goalReachedLogged = false
        return event
    }

    fun setSirenMuted(muted: Boolean) {
        sirenMutedByUser = muted
    }

    fun computeStarsEarned(targetMinutes: Int): Int {
        val studyMin = studyDurationMs / 60_000L
        var stars = (studyMin / 15L).toInt()
        if (targetMinutes > 0 && goalReachedLogged) stars += 1
        if (studyMin >= 15L && absentAlertCount <= 1) stars += 1
        return stars
    }

    private fun clearRestBreakState() {
        restBreakElapsedMs = 0L
        breakOverdueElapsedMs = 0L
        breakAlarmElapsedMs = 0L
        preAlertCueFired = false
        breakAlarmEventLogged = false
    }

    private fun clearEpisodeAccumulators() {
        autoStartAccumMs = 0L
        absentAccumMs = 0L
        absentAlarmElapsedMs = 0L
        faceConfirmAccumMs = 0L
        pendingTargetPresence = null
        headDownAccumMs = 0L
        tooCloseAccumMs = 0L
        headTiltAccumMs = 0L
        drowsyAccumMs = 0L
        lowLightAccumMs = 0L
        absentAlertedThisEpisode = false
        headDownAlertedThisEpisode = false
        tooCloseAlertedThisEpisode = false
        headTiltAlertedThisEpisode = false
        drowsyAlertedThisEpisode = false
        lowLightAlertedThisEpisode = false
    }

    fun resetCounters() {
        studyDurationMs = 0L
        breakDurationMs = 0L
        absentDurationMs = 0L
        absentAlertCount = 0
        postureAlertCount = 0
        headDownCount = 0
        tooCloseCount = 0
        headTiltCount = 0
        drowsyCount = 0
        lowLightCount = 0
        breakReminderCount = 0
        cameraInterruptCount = 0
        permissionActiveReason = null
        permissionStartedAtMs = 0L
        permissionAllowedMs = 0L
        permissionElapsedMs = 0L
        permissionUsedTotalMs = 0L
        permissionCount = 0
        permissionExpiredAlerted = false
        coveredAccumMs = 0L
        cycleStudyAccumMs = 0L
        cycleBreakAccumMs = 0L
        cameraInterruptedLogged = false
        goalReachedLogged = false
        nextEyeBreakAtMs = 0L
        nextWaterAtMs = 0L
        sirenMutedByUser = false
        postureAlert = PostureAlert.NONE
        facePresenceState = FacePresenceState.CONFIRMING
        faceInitializedInSession = false
        clearRestBreakState()
        clearEpisodeAccumulators()
    }

    fun tick(
        nowMs: Long,
        deltaMs: Long,
        snapshot: FaceDetectionSnapshot,
        cameraHealth: CameraHealth,
        settings: StudySettings,
        frameStale: Boolean,
        allowIdleAutoStartCamera: Boolean = settings.autoStartEnabled,
    ): EngineOutput {
        // Clamp negative delta; allow catch-up deltas during Break/Permission when app returns from background
        val safeRawDt = deltaMs.coerceAtLeast(0L)
        val dt = if (phase == MonitorPhase.PERMISSION_AWAY || isInBreakMode() || phase == MonitorPhase.PAUSED_BY_PARENT) {
            safeRawDt
        } else {
            safeRawDt.coerceAtMost(2500L)
        }

        val events = mutableListOf<EngineEvent>()
        var triggerPostureChime = false
        var triggerWaterChime = false
        var triggerGoalChime = false
        var voiceCue: VoiceCueType? = null

        val hasFace = snapshot.faceCount > 0
        val confirmThresholdMs = settings.faceConfirmSec.coerceIn(1, 10) * 1000L
        val absentTimeoutMs = settings.absentTimeoutSec.coerceIn(2, 3600) * 1000L
        val sirenDurationCapMs = settings.sirenDurationSec.coerceIn(0, 600) * 1000L
        val cycleStudyLimitMs = settings.cycleStudyMinutes.coerceIn(1, 180) * 60_000L
        val cycleBreakLimitMs = settings.cycleBreakMinutes.coerceIn(1, 60) * 60_000L

        // Rule 0: PERMISSION_AWAY (XIN PHÉP) — camera OFF, study paused, water reminder suppressed
        if (phase == MonitorPhase.PERMISSION_AWAY) {
            permissionElapsedMs += dt
            breakDurationMs += dt
            var expiredTrigger = false
            val expiredNow = permissionElapsedMs >= permissionAllowedMs
            if (expiredNow && !permissionExpiredAlerted) {
                permissionExpiredAlerted = true
                expiredTrigger = true
                voiceCue = VoiceCueType.PERMISSION_EXPIRED
                events.add(
                    EngineEvent(
                        MonitorEventType.PERMISSION_EXPIRED,
                        "Đã hết thời gian xin phép (${permissionActiveReason.orEmpty()})",
                        nowMs
                    )
                )
            }
            val remMs = (permissionAllowedMs - permissionElapsedMs).coerceAtLeast(0L)
            val overMs = (permissionElapsedMs - permissionAllowedMs).coerceAtLeast(0L)
            return buildOutput(
                sirenShouldRing = false,
                preBreakBellShouldRing = false,
                postureChimeTrigger = false,
                waterChimeTrigger = false,
                goalChimeTrigger = false,
                voiceCue = voiceCue,
                events = events,
                headline = if (expiredNow) "Đã hết thời gian xin phép!" else "Đang xin phép rời bàn",
                detail = if (expiredNow) {
                    "Quá hạn ${overMs / 1000L}s — nhấn ĐÃ QUAY LẠI để tiếp tục học"
                } else {
                    "${permissionActiveReason.orEmpty()} — còn ${remMs / 60_000L}:${"%02d".format((remMs % 60_000L) / 1000L)}"
                },
                confirmThresholdMs = confirmThresholdMs,
                absentTimeoutMs = absentTimeoutMs,
                cycleRemainingMs = 0L,
                cycleModeActive = settings.autoCycleEnabled,
                shouldCameraBeActive = false,
                permissionExpiredAlertTrigger = expiredTrigger,
            )
        }

        // Rule 0b: Dedicated Break Mode (REST_BREAK -> BREAK_PRE_ALERT -> BREAK_OVERDUE_COUNTDOWN -> BREAK_ALARM)
        if (isInBreakMode()) {
            breakDurationMs += dt
            postureAlert = PostureAlert.NONE

            val isCameraError = cameraHealth == CameraHealth.COVERED ||
                cameraHealth == CameraHealth.ERROR

            when (phase) {
                MonitorPhase.REST_BREAK -> {
                    restBreakElapsedMs += dt
                    val remMs = (restBreakDurationMs - restBreakElapsedMs).coerceAtLeast(0L)
                    if (remMs <= BREAK_PRE_ALERT_MS) {
                        phase = MonitorPhase.BREAK_PRE_ALERT
                        if (!preAlertCueFired) {
                            preAlertCueFired = true
                            voiceCue = VoiceCueType.BREAK_PRE_ALERT
                        }
                        val ramp = ((BREAK_PRE_ALERT_MS - remMs).toFloat() / BREAK_PRE_ALERT_MS).coerceIn(0.1f, 1f)
                        return buildOutput(
                            sirenShouldRing = false,
                            preBreakBellShouldRing = !sirenMutedByUser,
                            postureChimeTrigger = false,
                            waterChimeTrigger = false,
                            goalChimeTrigger = false,
                            voiceCue = voiceCue,
                            events = events,
                            headline = "Chuẩn bị quay lại học!",
                            detail = "Camera đã bật — còn ${remMs / 1000L}s hết giờ nghỉ giải lao",
                            confirmThresholdMs = confirmThresholdMs,
                            absentTimeoutMs = absentTimeoutMs,
                            cycleRemainingMs = 0L,
                            cycleModeActive = settings.autoCycleEnabled,
                            restBreakRemainingMs = remMs,
                            breakPreAlertRampFraction = ramp,
                            shouldCameraBeActive = true,
                        )
                    }
                    return buildOutput(
                        sirenShouldRing = false,
                        preBreakBellShouldRing = false,
                        postureChimeTrigger = false,
                        waterChimeTrigger = false,
                        goalChimeTrigger = false,
                        voiceCue = null,
                        events = events,
                        headline = "NGHỈ GIẢI LAO",
                        detail = "Camera đang tắt để tiết kiệm pin",
                        confirmThresholdMs = confirmThresholdMs,
                        absentTimeoutMs = absentTimeoutMs,
                        cycleRemainingMs = 0L,
                        cycleModeActive = settings.autoCycleEnabled,
                        restBreakRemainingMs = remMs,
                        shouldCameraBeActive = false,
                    )
                }

                MonitorPhase.BREAK_PRE_ALERT -> {
                    restBreakElapsedMs += dt
                    // Face detected -> stop bell immediately, end break, resume study!
                    if (hasFace && !isCameraError) {
                        val tookSec = restBreakElapsedMs / 1000L
                        clearRestBreakState()
                        phase = MonitorPhase.STUDYING
                        facePresenceState = FacePresenceState.PRESENT
                        faceInitializedInSession = true
                        clearEpisodeAccumulators()
                        events.add(
                            EngineEvent(
                                MonitorEventType.REST_BREAK_END,
                                "Đã quay lại đúng giờ (nghỉ ${tookSec}s)",
                                nowMs
                            )
                        )
                        return buildOutput(
                            sirenShouldRing = false,
                            preBreakBellShouldRing = false,
                            postureChimeTrigger = false,
                            waterChimeTrigger = false,
                            goalChimeTrigger = false,
                            voiceCue = VoiceCueType.CYCLE_STUDY_START,
                            events = events,
                            headline = "Chào mừng quay lại học!",
                            detail = "Đã tắt chuông báo và tiếp tục đồng hồ học",
                            confirmThresholdMs = confirmThresholdMs,
                            absentTimeoutMs = absentTimeoutMs,
                            cycleRemainingMs = 0L,
                            cycleModeActive = settings.autoCycleEnabled,
                            shouldCameraBeActive = true,
                        )
                    }
                    val remMs = (restBreakDurationMs - restBreakElapsedMs).coerceAtLeast(0L)
                    if (remMs <= 0L) {
                        phase = MonitorPhase.BREAK_OVERDUE_COUNTDOWN
                        breakOverdueElapsedMs = 0L
                        return buildOutput(
                            sirenShouldRing = false,
                            preBreakBellShouldRing = !sirenMutedByUser,
                            postureChimeTrigger = false,
                            waterChimeTrigger = false,
                            goalChimeTrigger = false,
                            voiceCue = null,
                            events = events,
                            headline = "Đã hết giờ nghỉ!",
                            detail = "Quay lại bàn học trong 10 giây trước khi hú còi",
                            confirmThresholdMs = confirmThresholdMs,
                            absentTimeoutMs = absentTimeoutMs,
                            cycleRemainingMs = 0L,
                            cycleModeActive = settings.autoCycleEnabled,
                            restBreakRemainingMs = 0L,
                            breakOverdueRemainingMs = BREAK_OVERDUE_COUNTDOWN_MS,
                            breakPreAlertRampFraction = 1f,
                            shouldCameraBeActive = true,
                        )
                    }
                    val ramp = ((BREAK_PRE_ALERT_MS - remMs).toFloat() / BREAK_PRE_ALERT_MS).coerceIn(0.1f, 1f)
                    return buildOutput(
                        sirenShouldRing = false,
                        preBreakBellShouldRing = !sirenMutedByUser,
                        postureChimeTrigger = false,
                        waterChimeTrigger = false,
                        goalChimeTrigger = false,
                        voiceCue = null,
                        events = events,
                        headline = "Chuẩn bị quay lại học!",
                        detail = "Đang bật camera — vào bàn học để tắt chuông báo",
                        confirmThresholdMs = confirmThresholdMs,
                        absentTimeoutMs = absentTimeoutMs,
                        cycleRemainingMs = 0L,
                        cycleModeActive = settings.autoCycleEnabled,
                        restBreakRemainingMs = remMs,
                        breakPreAlertRampFraction = ramp,
                        shouldCameraBeActive = true,
                    )
                }

                MonitorPhase.BREAK_OVERDUE_COUNTDOWN -> {
                    if (hasFace && !isCameraError) {
                        clearRestBreakState()
                        phase = MonitorPhase.STUDYING
                        facePresenceState = FacePresenceState.PRESENT
                        faceInitializedInSession = true
                        clearEpisodeAccumulators()
                        events.add(
                            EngineEvent(
                                MonitorEventType.REST_BREAK_END,
                                "Đã quay lại trong 10 giây chờ",
                                nowMs
                            )
                        )
                        return buildOutput(
                            sirenShouldRing = false,
                            preBreakBellShouldRing = false,
                            postureChimeTrigger = false,
                            waterChimeTrigger = false,
                            goalChimeTrigger = false,
                            voiceCue = VoiceCueType.CYCLE_STUDY_START,
                            events = events,
                            headline = "Chào mừng quay lại học!",
                            detail = "Đã tắt chuông báo và tiếp tục đồng hồ học",
                            confirmThresholdMs = confirmThresholdMs,
                            absentTimeoutMs = absentTimeoutMs,
                            cycleRemainingMs = 0L,
                            cycleModeActive = settings.autoCycleEnabled,
                            shouldCameraBeActive = true,
                        )
                    }
                    breakOverdueElapsedMs += dt
                    val overRem = (BREAK_OVERDUE_COUNTDOWN_MS - breakOverdueElapsedMs).coerceAtLeast(0L)
                    if (overRem <= 0L) {
                        phase = MonitorPhase.BREAK_ALARM
                        breakAlarmElapsedMs = 0L
                        if (!breakAlarmEventLogged) {
                            breakAlarmEventLogged = true
                            absentAlertCount++
                            events.add(
                                EngineEvent(
                                    MonitorEventType.ABSENT_ALERT,
                                    "Hết giờ nghỉ & quá 10s vẫn chưa có mặt",
                                    nowMs
                                )
                            )
                        }
                        val withinCap = sirenDurationCapMs == 0L || breakAlarmElapsedMs < sirenDurationCapMs
                        return buildOutput(
                            sirenShouldRing = settings.sirenEnabled && !sirenMutedByUser && withinCap,
                            preBreakBellShouldRing = false,
                            postureChimeTrigger = false,
                            waterChimeTrigger = false,
                            goalChimeTrigger = false,
                            voiceCue = VoiceCueType.ABSENT,
                            events = events,
                            headline = "CẢNH BÁO: Hết giờ nghỉ!",
                            detail = "Chưa thấy bé quay lại bàn học — còi đang hú!",
                            confirmThresholdMs = confirmThresholdMs,
                            absentTimeoutMs = absentTimeoutMs,
                            cycleRemainingMs = 0L,
                            cycleModeActive = settings.autoCycleEnabled,
                            breakOverdueRemainingMs = 0L,
                            breakPreAlertRampFraction = 1f,
                            shouldCameraBeActive = true,
                        )
                    }
                    return buildOutput(
                        sirenShouldRing = false,
                        preBreakBellShouldRing = !sirenMutedByUser,
                        postureChimeTrigger = false,
                        waterChimeTrigger = false,
                        goalChimeTrigger = false,
                        voiceCue = null,
                        events = events,
                        headline = "Đã hết giờ nghỉ!",
                        detail = "Còn ${(overRem + 999L) / 1000L}s trước khi hú còi báo động",
                        confirmThresholdMs = confirmThresholdMs,
                        absentTimeoutMs = absentTimeoutMs,
                        cycleRemainingMs = 0L,
                        cycleModeActive = settings.autoCycleEnabled,
                        breakOverdueRemainingMs = overRem,
                        breakPreAlertRampFraction = 1f,
                        shouldCameraBeActive = true,
                    )
                }

                MonitorPhase.BREAK_ALARM -> {
                    if (hasFace && !isCameraError) {
                        clearRestBreakState()
                        phase = MonitorPhase.STUDYING
                        facePresenceState = FacePresenceState.PRESENT
                        faceInitializedInSession = true
                        clearEpisodeAccumulators()
                        events.add(
                            EngineEvent(
                                MonitorEventType.ABSENT_RECOVERED,
                                "Đã phát hiện mặt sau giờ nghỉ — tắt còi và học tiếp",
                                nowMs
                            )
                        )
                        return buildOutput(
                            sirenShouldRing = false,
                            preBreakBellShouldRing = false,
                            postureChimeTrigger = false,
                            waterChimeTrigger = false,
                            goalChimeTrigger = false,
                            voiceCue = null,
                            events = events,
                            headline = "Đã quay lại bàn học!",
                            detail = "Còi đã tắt — tiếp tục đồng hồ học",
                            confirmThresholdMs = confirmThresholdMs,
                            absentTimeoutMs = absentTimeoutMs,
                            cycleRemainingMs = 0L,
                            cycleModeActive = settings.autoCycleEnabled,
                            shouldCameraBeActive = true,
                        )
                    }
                    breakAlarmElapsedMs += dt
                    val withinCap = sirenDurationCapMs == 0L || breakAlarmElapsedMs < sirenDurationCapMs
                    val shouldRing = settings.sirenEnabled && !sirenMutedByUser && withinCap
                    return buildOutput(
                        sirenShouldRing = shouldRing,
                        preBreakBellShouldRing = false,
                        postureChimeTrigger = false,
                        waterChimeTrigger = false,
                        goalChimeTrigger = false,
                        voiceCue = null,
                        events = events,
                        headline = "CẢNH BÁO: Hết giờ nghỉ!",
                        detail = if (shouldRing) {
                            "Quay lại bàn học để tự động tắt còi"
                        } else if (!withinCap) {
                            "Đã hết thời lượng còi hú — chờ bé quay lại bàn học"
                        } else {
                            "Còi đang tắt — quay lại bàn học để tiếp tục"
                        },
                        confirmThresholdMs = confirmThresholdMs,
                        absentTimeoutMs = absentTimeoutMs,
                        cycleRemainingMs = 0L,
                        cycleModeActive = settings.autoCycleEnabled,
                        shouldCameraBeActive = true,
                    )
                }

                else -> Unit
            }
        }

        // Debounce covered camera frame detection (unless a face is actively visible)
        if (!hasFace && snapshot.isLikelyCovered && cameraHealth == CameraHealth.ACTIVE) {
            coveredAccumMs += dt
        } else if (hasFace || !snapshot.isLikelyCovered) {
            coveredAccumMs = 0L
        }

        val isCameraInterrupted =
            cameraHealth == CameraHealth.COVERED ||
                cameraHealth == CameraHealth.NO_FRAMES ||
                cameraHealth == CameraHealth.ERROR ||
                frameStale ||
                coveredAccumMs >= coveredDebounceMs

        // Rule 1: Parent manual break ALWAYS wins (never auto-resumes, freezes cycle timers)
        if (phase == MonitorPhase.PAUSED_BY_PARENT) {
            breakDurationMs += dt
            val remainCycle = if (settings.autoCycleEnabled) {
                (cycleStudyLimitMs - cycleStudyAccumMs).coerceAtLeast(0L)
            } else 0L
            return buildOutput(
                sirenShouldRing = false,
                preBreakBellShouldRing = false,
                postureChimeTrigger = false,
                waterChimeTrigger = false,
                goalChimeTrigger = false,
                voiceCue = null,
                events = events,
                headline = "Đang tạm nghỉ",
                detail = "Phụ huynh cho phép nghỉ — không tính giờ học và không tự động bắt đầu lại",
                confirmThresholdMs = confirmThresholdMs,
                absentTimeoutMs = absentTimeoutMs,
                cycleRemainingMs = remainCycle,
                cycleModeActive = settings.autoCycleEnabled,
                shouldCameraBeActive = false,
            )
        }

        // Rule 2: Idle state (camera OFF unless auto-start explicitly enabled & active)
        if (!sessionActive || phase == MonitorPhase.IDLE) {
            if (allowIdleAutoStartCamera && !isCameraInterrupted && hasFace && settings.autoStartEnabled) {
                autoStartAccumMs += dt
                if (autoStartAccumMs >= autoStartThresholdMs) {
                    resetCounters()
                    sessionActive = true
                    sessionAutoStarted = true
                    phase = MonitorPhase.STUDYING
                    facePresenceState = FacePresenceState.PRESENT
                    faceInitializedInSession = true
                    events.add(
                        EngineEvent(
                            MonitorEventType.SESSION_START,
                            "Tự động bắt đầu khi phát hiện khuôn mặt",
                            nowMs
                        )
                    )
                }
            } else {
                autoStartAccumMs = 0L
            }

            facePresenceState = when {
                !allowIdleAutoStartCamera -> FacePresenceState.CONFIRMING
                isCameraInterrupted -> FacePresenceState.CONFIRMING
                hasFace -> FacePresenceState.PRESENT
                else -> FacePresenceState.CONFIRMING
            }

            val (headline, detail) = when {
                !allowIdleAutoStartCamera -> "Sẵn sàng giám sát" to "Nhấn Bắt đầu để bật camera trước và tính giờ học"
                isCameraInterrupted -> "Camera bị gián đoạn" to "Kiểm tra ống kính có bị che hoặc mất tín hiệu không"
                cameraHealth == CameraHealth.WAITING_PERMISSION -> "Chờ cấp quyền camera" to "Cấp quyền camera trước để bắt đầu giám sát"
                cameraHealth == CameraHealth.STARTING -> "Đang mở camera trước..." to "Vui lòng chờ trong giây lát"
                hasFace && settings.autoStartEnabled -> "Đã phát hiện khuôn mặt" to "Tự động bắt đầu buổi học sau giây lát..."
                else -> "Sẵn sàng giám sát" to "Đưa khuôn mặt vào khung hình hoặc nhấn Bắt đầu"
            }

            return buildOutput(
                sirenShouldRing = false,
                preBreakBellShouldRing = false,
                postureChimeTrigger = false,
                waterChimeTrigger = false,
                goalChimeTrigger = false,
                voiceCue = null,
                events = events,
                headline = headline,
                detail = detail,
                confirmThresholdMs = confirmThresholdMs,
                absentTimeoutMs = absentTimeoutMs,
                cycleRemainingMs = if (settings.autoCycleEnabled) cycleStudyLimitMs else 0L,
                cycleModeActive = settings.autoCycleEnabled,
                shouldCameraBeActive = allowIdleAutoStartCamera,
            )
        }

        // Rule 2b: Auto-alternating break phase (preserved)
        if (phase == MonitorPhase.AUTO_BREAK) {
            if (!settings.autoCycleEnabled) {
                phase = MonitorPhase.STUDYING
                cycleBreakAccumMs = 0L
                cycleStudyAccumMs = 0L
                facePresenceState = if (hasFace) FacePresenceState.PRESENT else FacePresenceState.CONFIRMING
                faceInitializedInSession = hasFace
                clearEpisodeAccumulators()
            } else {
                breakDurationMs += dt
                cycleBreakAccumMs += dt
                postureAlert = PostureAlert.NONE
                sirenMutedByUser = false
                facePresenceState = if (isCameraInterrupted) FacePresenceState.CONFIRMING
                else if (hasFace) FacePresenceState.PRESENT
                else FacePresenceState.ABSENT

                if (cycleBreakAccumMs >= cycleBreakLimitMs) {
                    phase = MonitorPhase.STUDYING
                    cycleBreakAccumMs = 0L
                    cycleStudyAccumMs = 0L
                    clearEpisodeAccumulators()
                    facePresenceState = if (hasFace) FacePresenceState.PRESENT else FacePresenceState.CONFIRMING
                    faceInitializedInSession = hasFace
                    events.add(
                        EngineEvent(
                            MonitorEventType.AUTO_BREAK_END,
                            "Hết ${settings.cycleBreakMinutes} phút nghỉ, tự quay lại học",
                            nowMs
                        )
                    )
                    lastVoiceMs = nowMs
                    return buildOutput(
                        sirenShouldRing = false,
                        preBreakBellShouldRing = false,
                        postureChimeTrigger = true,
                        waterChimeTrigger = false,
                        goalChimeTrigger = false,
                        voiceCue = VoiceCueType.CYCLE_STUDY_START,
                        events = events,
                        headline = "Hết giờ nghỉ — quay lại học!",
                        detail = "Chu kỳ học ${settings.cycleStudyMinutes} phút bắt đầu lại",
                        confirmThresholdMs = confirmThresholdMs,
                        absentTimeoutMs = absentTimeoutMs,
                        cycleRemainingMs = cycleStudyLimitMs,
                        cycleModeActive = true,
                        shouldCameraBeActive = true,
                    )
                }

                val remainBreakMs = (cycleBreakLimitMs - cycleBreakAccumMs).coerceAtLeast(0L)
                val remMin = remainBreakMs / 60_000L
                val remSec = (remainBreakMs % 60_000L) / 1000L
                return buildOutput(
                    sirenShouldRing = false,
                    preBreakBellShouldRing = false,
                    postureChimeTrigger = false,
                    waterChimeTrigger = false,
                    goalChimeTrigger = false,
                    voiceCue = null,
                    events = events,
                    headline = "Nghỉ giải lao tự động",
                    detail = "Còn ${"%02d:%02d".format(remMin, remSec)} — tạm dừng theo dõi rời vị trí, không hú còi",
                    confirmThresholdMs = confirmThresholdMs,
                    absentTimeoutMs = absentTimeoutMs,
                    cycleRemainingMs = remainBreakMs,
                    cycleModeActive = true,
                    shouldCameraBeActive = false,
                )
            }
        }

        // Rule 3: Camera interruption is strictly separate from leaving seat
        if (isCameraInterrupted) {
            if (!cameraInterruptedLogged) {
                cameraInterruptedLogged = true
                cameraInterruptCount++
                events.add(
                    EngineEvent(
                        MonitorEventType.CAMERA_INTERRUPTED,
                        when {
                            coveredAccumMs >= coveredDebounceMs || cameraHealth == CameraHealth.COVERED ->
                                "Camera bị che hoặc quá tối"
                            frameStale || cameraHealth == CameraHealth.NO_FRAMES ->
                                "Mất khung hình từ camera"
                            else -> "Lỗi kết nối camera"
                        },
                        nowMs
                    )
                )
            }
            phase = MonitorPhase.CAMERA_INTERRUPTED
            postureAlert = PostureAlert.NONE
            facePresenceState = FacePresenceState.CONFIRMING
            faceConfirmAccumMs = 0L
            pendingTargetPresence = null
            absentAccumMs = 0L
            absentAlarmElapsedMs = 0L
            headDownAccumMs = 0L
            tooCloseAccumMs = 0L
            headTiltAccumMs = 0L
            drowsyAccumMs = 0L

            val detail = when {
                coveredAccumMs >= coveredDebounceMs || cameraHealth == CameraHealth.COVERED ->
                    "Camera đang bị che hoặc quá tối — KHÔNG tính là rời vị trí"
                frameStale || cameraHealth == CameraHealth.NO_FRAMES ->
                    "Camera không trả khung hình mới — KHÔNG tính là rời vị trí"
                else -> "Camera gặp sự cố tạm thời — KHÔNG tính là rời vị trí"
            }
            val remainCycle = if (settings.autoCycleEnabled) {
                (cycleStudyLimitMs - cycleStudyAccumMs).coerceAtLeast(0L)
            } else 0L
            return buildOutput(
                sirenShouldRing = false,
                preBreakBellShouldRing = false,
                postureChimeTrigger = false,
                waterChimeTrigger = false,
                goalChimeTrigger = false,
                voiceCue = null,
                events = events,
                headline = "Camera gián đoạn",
                detail = detail,
                confirmThresholdMs = confirmThresholdMs,
                absentTimeoutMs = absentTimeoutMs,
                cycleRemainingMs = remainCycle,
                cycleModeActive = settings.autoCycleEnabled,
                shouldCameraBeActive = true,
            )
        }

        if (cameraInterruptedLogged) {
            cameraInterruptedLogged = false
            events.add(EngineEvent(MonitorEventType.CAMERA_RECOVERED, "Camera đã hoạt động bình thường", nowMs))
        }

        // Low-light warning (separate from camera interruption!)
        if (settings.lowLightWarningEnabled && snapshot.isLowLight) {
            lowLightAccumMs += dt
            if (lowLightAccumMs >= lowLightDebounceMs && !lowLightAlertedThisEpisode) {
                lowLightAlertedThisEpisode = true
                lowLightCount++
                events.add(
                    EngineEvent(
                        MonitorEventType.LOW_LIGHT_WARNING,
                        "Độ sáng thấp (${snapshot.avgLuma.toInt()}/255)",
                        nowMs
                    )
                )
                if (nowMs - lastVoiceMs >= voiceCooldownMs) {
                    lastVoiceMs = nowMs
                    voiceCue = VoiceCueType.LOW_LIGHT
                }
            }
        } else {
            lowLightAccumMs = (lowLightAccumMs - dt * 2).coerceAtLeast(0L)
            if (lowLightAccumMs == 0L) lowLightAlertedThisEpisode = false
        }

        // Rule 4: Face presence stabilization (hysteresis)
        var recoveredJustNow = false
        var confirmingAbsence = false
        var confirmingReturn = false
        var justConfirmedAbsent = false

        if (!faceInitializedInSession) {
            faceInitializedInSession = true
            if (hasFace) {
                facePresenceState = FacePresenceState.PRESENT
                pendingTargetPresence = null
                faceConfirmAccumMs = 0L
            } else {
                facePresenceState = FacePresenceState.CONFIRMING
                pendingTargetPresence = FacePresenceState.ABSENT
                faceConfirmAccumMs = dt
                if (faceConfirmAccumMs >= confirmThresholdMs) {
                    facePresenceState = FacePresenceState.ABSENT
                    pendingTargetPresence = null
                    absentAccumMs = faceConfirmAccumMs
                    faceConfirmAccumMs = 0L
                    justConfirmedAbsent = true
                } else {
                    confirmingAbsence = true
                }
            }
        } else {
            when (facePresenceState) {
                FacePresenceState.PRESENT -> {
                    if (hasFace) {
                        faceConfirmAccumMs = 0L
                        pendingTargetPresence = null
                    } else {
                        facePresenceState = FacePresenceState.CONFIRMING
                        pendingTargetPresence = FacePresenceState.ABSENT
                        faceConfirmAccumMs = dt
                        if (faceConfirmAccumMs >= confirmThresholdMs) {
                            facePresenceState = FacePresenceState.ABSENT
                            pendingTargetPresence = null
                            absentAccumMs = faceConfirmAccumMs
                            faceConfirmAccumMs = 0L
                            justConfirmedAbsent = true
                        } else {
                            confirmingAbsence = true
                        }
                    }
                }
                FacePresenceState.ABSENT -> {
                    if (!hasFace) {
                        faceConfirmAccumMs = 0L
                        pendingTargetPresence = null
                    } else {
                        facePresenceState = FacePresenceState.CONFIRMING
                        pendingTargetPresence = FacePresenceState.PRESENT
                        faceConfirmAccumMs = dt
                        if (faceConfirmAccumMs >= confirmThresholdMs) {
                            facePresenceState = FacePresenceState.PRESENT
                            pendingTargetPresence = null
                            faceConfirmAccumMs = 0L
                            recoveredJustNow = true
                        } else {
                            confirmingReturn = true
                        }
                    }
                }
                FacePresenceState.CONFIRMING -> {
                    if (pendingTargetPresence == FacePresenceState.PRESENT) {
                        if (!hasFace) {
                            facePresenceState = FacePresenceState.ABSENT
                            pendingTargetPresence = null
                            faceConfirmAccumMs = 0L
                        } else {
                            faceConfirmAccumMs += dt
                            if (faceConfirmAccumMs >= confirmThresholdMs) {
                                facePresenceState = FacePresenceState.PRESENT
                                pendingTargetPresence = null
                                faceConfirmAccumMs = 0L
                                recoveredJustNow = true
                            } else {
                                confirmingReturn = true
                            }
                        }
                    } else {
                        if (hasFace) {
                            facePresenceState = FacePresenceState.PRESENT
                            pendingTargetPresence = null
                            faceConfirmAccumMs = 0L
                        } else {
                            faceConfirmAccumMs += dt
                            if (faceConfirmAccumMs >= confirmThresholdMs) {
                                facePresenceState = FacePresenceState.ABSENT
                                pendingTargetPresence = null
                                absentAccumMs = faceConfirmAccumMs
                                faceConfirmAccumMs = 0L
                                justConfirmedAbsent = true
                            } else {
                                confirmingAbsence = true
                            }
                        }
                    }
                }
            }
        }

        // Case 4a: Confirmed PRESENT (or briefly confirming possible absence)
        if (facePresenceState == FacePresenceState.PRESENT || confirmingAbsence) {
            if (recoveredJustNow && (phase == MonitorPhase.ABSENT_ALARM || absentAlertedThisEpisode)) {
                events.add(EngineEvent(MonitorEventType.ABSENT_RECOVERED, "Đã xác nhận quay lại, còi tự động tắt", nowMs))
            }
            phase = MonitorPhase.STUDYING
            studyDurationMs += dt
            if (!confirmingAbsence) {
                absentAccumMs = 0L
                absentAlarmElapsedMs = 0L
                absentAlertedThisEpisode = false
                sirenMutedByUser = false
            }

            // Auto-alternating cycle countdown (only while actively studying)
            if (settings.autoCycleEnabled) {
                cycleStudyAccumMs += dt
                if (cycleStudyAccumMs >= cycleStudyLimitMs) {
                    phase = MonitorPhase.AUTO_BREAK
                    cycleStudyAccumMs = 0L
                    cycleBreakAccumMs = 0L
                    clearEpisodeAccumulators()
                    postureAlert = PostureAlert.NONE
                    events.add(
                        EngineEvent(
                            MonitorEventType.AUTO_BREAK_START,
                            "Hoàn thành ${settings.cycleStudyMinutes} phút học — chuyển sang nghỉ ${settings.cycleBreakMinutes} phút",
                            nowMs
                        )
                    )
                    lastVoiceMs = nowMs
                    return buildOutput(
                        sirenShouldRing = false,
                        preBreakBellShouldRing = false,
                        postureChimeTrigger = true,
                        waterChimeTrigger = false,
                        goalChimeTrigger = false,
                        voiceCue = VoiceCueType.CYCLE_BREAK_START,
                        events = events,
                        headline = "Đến giờ nghỉ giải lao!",
                        detail = "Nghỉ ${settings.cycleBreakMinutes} phút — không tính rời vị trí và không hú còi",
                        confirmThresholdMs = confirmThresholdMs,
                        absentTimeoutMs = absentTimeoutMs,
                        cycleRemainingMs = cycleBreakLimitMs,
                        cycleModeActive = true,
                        shouldCameraBeActive = false,
                    )
                }
            }

            // Goal check
            if (settings.targetMinutes > 0 && !goalReachedLogged &&
                studyDurationMs >= settings.targetMinutes * 60_000L
            ) {
                goalReachedLogged = true
                triggerGoalChime = true
                voiceCue = VoiceCueType.GOAL_REACHED
                lastVoiceMs = nowMs
                events.add(
                    EngineEvent(
                        MonitorEventType.GOAL_REACHED,
                        "Đạt mục tiêu ${settings.targetMinutes} phút",
                        nowMs
                    )
                )
            }

            // Eye-rest reminder
            if (settings.eyeBreakEnabled && settings.eyeBreakIntervalMin > 0) {
                val intervalMs = settings.eyeBreakIntervalMin * 60_000L
                if (nextEyeBreakAtMs == 0L) nextEyeBreakAtMs = intervalMs
                if (studyDurationMs >= nextEyeBreakAtMs) {
                    nextEyeBreakAtMs = studyDurationMs + intervalMs
                    breakReminderCount++
                    events.add(
                        EngineEvent(
                            MonitorEventType.EYE_BREAK_REMINDER,
                            "Học liên tục ${settings.eyeBreakIntervalMin} phút",
                            nowMs
                        )
                    )
                    if (voiceCue == null && nowMs - lastVoiceMs >= voiceCooldownMs) {
                        lastVoiceMs = nowMs
                        voiceCue = VoiceCueType.EYE_BREAK
                    }
                    triggerPostureChime = true
                }
            }

            // Water & stretch reminder (ONLY runs while actively STUDYING!)
            if (settings.waterReminderEnabled && settings.waterReminderIntervalMin > 0) {
                val intervalMs = settings.waterReminderIntervalMin * 60_000L
                if (nextWaterAtMs == 0L) nextWaterAtMs = intervalMs
                if (studyDurationMs >= nextWaterAtMs) {
                    nextWaterAtMs = studyDurationMs + intervalMs
                    events.add(
                        EngineEvent(
                            MonitorEventType.WATER_REMINDER,
                            "Nhắc uống nước & vươn vai",
                            nowMs
                        )
                    )
                    if (settings.waterReminderSoundEnabled) {
                        triggerWaterChime = true
                    }
                    if (settings.waterReminderVoiceEnabled && voiceCue == null && nowMs - lastVoiceMs >= voiceCooldownMs) {
                        lastVoiceMs = nowMs
                        voiceCue = VoiceCueType.WATER_STRETCH
                    }
                }
            }

            // Master posture toggle (Section IV: off by default to save battery!)
            if (!settings.postureMonitoringEnabled) {
                headDownAccumMs = 0L
                tooCloseAccumMs = 0L
                headTiltAccumMs = 0L
                drowsyAccumMs = 0L
                postureAlert = PostureAlert.NONE
            } else {
                val rollAbs = abs(snapshot.headEulerAngleZ)
                val pitchDropDeg = settings.calibratedPitchOffsetDeg - snapshot.headEulerAngleX

                if (hasFace) {
                    val isHeadDownNow = pitchDropDeg >= settings.headDownAngleDeg
                    if (isHeadDownNow) headDownAccumMs += dt else {
                        headDownAccumMs = (headDownAccumMs - dt * 2).coerceAtLeast(0L)
                        if (headDownAccumMs == 0L) headDownAlertedThisEpisode = false
                    }

                    val isTooCloseNow = snapshot.largestFaceWidthRatio >= settings.tooCloseRatio
                    if (isTooCloseNow) tooCloseAccumMs += dt else {
                        tooCloseAccumMs = (tooCloseAccumMs - dt * 2).coerceAtLeast(0L)
                        if (tooCloseAccumMs == 0L) tooCloseAlertedThisEpisode = false
                    }

                    val isHeadTiltNow = settings.headTiltEnabled && rollAbs >= settings.headTiltAngleDeg
                    if (isHeadTiltNow) headTiltAccumMs += dt else {
                        headTiltAccumMs = (headTiltAccumMs - dt * 2).coerceAtLeast(0L)
                        if (headTiltAccumMs == 0L) headTiltAlertedThisEpisode = false
                    }

                    val leftEye = snapshot.leftEyeOpenProb
                    val rightEye = snapshot.rightEyeOpenProb
                    val bothEyesClosed = settings.drowsyDetectionEnabled &&
                        leftEye != null && rightEye != null &&
                        leftEye < 0.25f && rightEye < 0.25f
                    if (bothEyesClosed) drowsyAccumMs += dt else {
                        drowsyAccumMs = (drowsyAccumMs - dt * 2).coerceAtLeast(0L)
                        if (drowsyAccumMs == 0L) drowsyAlertedThisEpisode = false
                    }
                }

                val headDownLimitMs = settings.headDownTimeoutSec * 1000L
                val tooCloseLimitMs = settings.tooCloseTimeoutSec * 1000L
                val headTiltLimitMs = settings.headTiltTimeoutSec * 1000L
                val drowsyLimitMs = settings.drowsyTimeoutSec * 1000L

                postureAlert = if (confirmingAbsence) {
                    postureAlert
                } else when {
                    drowsyAccumMs >= drowsyLimitMs -> {
                        if (!drowsyAlertedThisEpisode) {
                            drowsyAlertedThisEpisode = true
                            drowsyCount++
                            postureAlertCount++
                            events.add(EngineEvent(MonitorEventType.POSTURE_DROWSY, "Nhắm mắt liên tục ${settings.drowsyTimeoutSec}s", nowMs))
                            if (settings.postureSoundEnabled && nowMs - lastPostureChimeMs >= postureChimeCooldownMs) {
                                lastPostureChimeMs = nowMs
                                triggerPostureChime = true
                            }
                            if (voiceCue == null && nowMs - lastVoiceMs >= voiceCooldownMs) {
                                lastVoiceMs = nowMs
                                voiceCue = VoiceCueType.DROWSY
                            }
                        }
                        PostureAlert.DROWSY_WARNING
                    }
                    headDownAccumMs >= headDownLimitMs -> {
                        if (!headDownAlertedThisEpisode) {
                            headDownAlertedThisEpisode = true
                            headDownCount++
                            postureAlertCount++
                            events.add(EngineEvent(MonitorEventType.POSTURE_HEAD_DOWN, "Cúi đầu liên tục ${settings.headDownTimeoutSec}s (${pitchDropDeg.toInt()}°)", nowMs))
                            if (settings.postureSoundEnabled && nowMs - lastPostureChimeMs >= postureChimeCooldownMs) {
                                lastPostureChimeMs = nowMs
                                triggerPostureChime = true
                            }
                            if (voiceCue == null && nowMs - lastVoiceMs >= voiceCooldownMs) {
                                lastVoiceMs = nowMs
                                voiceCue = VoiceCueType.HEAD_DOWN
                            }
                        }
                        PostureAlert.HEAD_DOWN_WARNING
                    }
                    tooCloseAccumMs >= tooCloseLimitMs -> {
                        if (!tooCloseAlertedThisEpisode) {
                            tooCloseAlertedThisEpisode = true
                            tooCloseCount++
                            postureAlertCount++
                            events.add(EngineEvent(MonitorEventType.POSTURE_TOO_CLOSE, "Ngồi quá gần (${(snapshot.largestFaceWidthRatio * 100).toInt()}% khung hình)", nowMs))
                            if (settings.postureSoundEnabled && nowMs - lastPostureChimeMs >= postureChimeCooldownMs) {
                                lastPostureChimeMs = nowMs
                                triggerPostureChime = true
                            }
                            if (voiceCue == null && nowMs - lastVoiceMs >= voiceCooldownMs) {
                                lastVoiceMs = nowMs
                                voiceCue = VoiceCueType.TOO_CLOSE
                            }
                        }
                        PostureAlert.TOO_CLOSE_WARNING
                    }
                    headTiltAccumMs >= headTiltLimitMs -> {
                        if (!headTiltAlertedThisEpisode) {
                            headTiltAlertedThisEpisode = true
                            headTiltCount++
                            postureAlertCount++
                            events.add(EngineEvent(MonitorEventType.POSTURE_HEAD_TILT, "Nghiêng đầu ${rollAbs.toInt()}° trong ${settings.headTiltTimeoutSec}s", nowMs))
                            if (settings.postureSoundEnabled && nowMs - lastPostureChimeMs >= postureChimeCooldownMs) {
                                lastPostureChimeMs = nowMs
                                triggerPostureChime = true
                            }
                            if (voiceCue == null && nowMs - lastVoiceMs >= voiceCooldownMs) {
                                lastVoiceMs = nowMs
                                voiceCue = VoiceCueType.HEAD_TILT
                            }
                        }
                        PostureAlert.HEAD_TILT_WARNING
                    }
                    drowsyAccumMs >= 1000L -> PostureAlert.DROWSY_PENDING
                    headDownAccumMs >= 1000L -> PostureAlert.HEAD_DOWN_PENDING
                    tooCloseAccumMs >= 800L -> PostureAlert.TOO_CLOSE_PENDING
                    headTiltAccumMs >= 1200L -> PostureAlert.HEAD_TILT_PENDING
                    else -> PostureAlert.NONE
                }
            }

            val (headline, detail) = if (confirmingAbsence) {
                val remSec = ((confirmThresholdMs - faceConfirmAccumMs) / 1000f).coerceAtLeast(0f)
                "Đang xác nhận khuôn mặt..." to "Chờ ${"%.1f".format(remSec)}s để tránh báo nhầm khi cúi hoặc nghiêng đầu"
            } else when (postureAlert) {
                PostureAlert.DROWSY_WARNING ->
                    "Nhắc nhở: Con hơi buồn ngủ" to "Nhắm mắt lâu ${settings.drowsyTimeoutSec}s — nghỉ nhẹ hoặc rửa mặt nhé"
                PostureAlert.HEAD_DOWN_WARNING ->
                    "Nhắc nhở: Ngẩng đầu lên nhé" to "Đã cúi đầu quá ${settings.headDownTimeoutSec} giây liên tục"
                PostureAlert.TOO_CLOSE_WARNING ->
                    "Nhắc nhở: Ngồi xa hơn một chút" to "Khuôn mặt đang quá gần camera trước"
                PostureAlert.HEAD_TILT_WARNING ->
                    "Nhắc nhở: Giữ thẳng đầu nhé" to "Đang nghiêng đầu quá ${settings.headTiltTimeoutSec} giây"
                PostureAlert.DROWSY_PENDING ->
                    "Đang học • Lưu ý mắt nhắm" to "Mắt nhắm ${drowsyAccumMs / 1000}s / ${settings.drowsyTimeoutSec}s"
                PostureAlert.HEAD_DOWN_PENDING ->
                    "Đang học • Lưu ý cúi đầu" to "Cúi ${headDownAccumMs / 1000}s / ${settings.headDownTimeoutSec}s"
                PostureAlert.TOO_CLOSE_PENDING ->
                    "Đang học • Hơi gần camera" to "Giữ khoảng cách ${tooCloseAccumMs / 1000}s / ${settings.tooCloseTimeoutSec}s"
                PostureAlert.HEAD_TILT_PENDING ->
                    "Đang học • Lưu ý nghiêng đầu" to "Nghiêng ${headTiltAccumMs / 1000}s / ${settings.headTiltTimeoutSec}s"
                PostureAlert.NONE -> if (lowLightAlertedThisEpisode) {
                    "Đang học • Phòng hơi tối" to "Nên bật thêm đèn bàn để bảo vệ mắt cho bé"
                } else {
                    "Đang học tập trung" to "Phát hiện khuôn mặt ổn định — đồng hồ học đang chạy"
                }
            }

            val remainCycle = if (settings.autoCycleEnabled) {
                (cycleStudyLimitMs - cycleStudyAccumMs).coerceAtLeast(0L)
            } else 0L

            return buildOutput(
                sirenShouldRing = false,
                preBreakBellShouldRing = false,
                postureChimeTrigger = triggerPostureChime,
                waterChimeTrigger = triggerWaterChime,
                goalChimeTrigger = triggerGoalChime,
                voiceCue = voiceCue,
                events = events,
                headline = headline,
                detail = detail,
                confirmThresholdMs = confirmThresholdMs,
                absentTimeoutMs = absentTimeoutMs,
                cycleRemainingMs = remainCycle,
                cycleModeActive = settings.autoCycleEnabled,
                shouldCameraBeActive = true,
            )
        }

        // Rule 5: Confirmed ABSENT (study clock strictly paused!)
        if (!confirmingReturn) {
            if (!justConfirmedAbsent) {
                absentAccumMs += dt
            }
            absentDurationMs += dt
        }
        headDownAccumMs = 0L
        tooCloseAccumMs = 0L
        headTiltAccumMs = 0L
        drowsyAccumMs = 0L
        postureAlert = PostureAlert.NONE

        val remainCycle = if (settings.autoCycleEnabled) {
            (cycleStudyLimitMs - cycleStudyAccumMs).coerceAtLeast(0L)
        } else 0L

        if (absentAccumMs >= absentTimeoutMs) {
            phase = MonitorPhase.ABSENT_ALARM
            if (!absentAlertedThisEpisode && !confirmingReturn) {
                absentAlertedThisEpisode = true
                absentAlertCount++
                absentAlarmElapsedMs = 0L
                events.add(
                    EngineEvent(
                        MonitorEventType.ABSENT_ALERT,
                        "Không thấy khuôn mặt liên tục ${settings.absentTimeoutSec} giây",
                        nowMs
                    )
                )
                voiceCue = VoiceCueType.ABSENT
                lastVoiceMs = nowMs
            } else if (!confirmingReturn) {
                absentAlarmElapsedMs += dt
            }
            val withinCap = sirenDurationCapMs == 0L || absentAlarmElapsedMs < sirenDurationCapMs
            val shouldRing = settings.sirenEnabled && !sirenMutedByUser && withinCap
            val detail = when {
                confirmingReturn -> {
                    val rem = ((confirmThresholdMs - faceConfirmAccumMs) / 1000f).coerceAtLeast(0f)
                    "Đang xác nhận có mặt lại (${"%.1f".format(rem)}s) để tắt còi"
                }
                !settings.sirenEnabled ->
                    "Đã đến mốc cảnh báo — còi báo động đang tắt trong Cài đặt"
                !withinCap ->
                    "Đã hú hết thời lượng cài đặt — đồng hồ học vẫn đang tạm dừng"
                shouldRing ->
                    "Còi đang kêu — quay lại bàn học ổn định ${settings.faceConfirmSec}s để tự tắt"
                else ->
                    "Còi đang tạm tắt thủ công — quay lại bàn học để tiếp tục"
            }
            return buildOutput(
                sirenShouldRing = shouldRing,
                preBreakBellShouldRing = false,
                postureChimeTrigger = false,
                waterChimeTrigger = false,
                goalChimeTrigger = false,
                voiceCue = voiceCue,
                events = events,
                headline = "CẢNH BÁO: Rời vị trí!",
                detail = detail,
                confirmThresholdMs = confirmThresholdMs,
                absentTimeoutMs = absentTimeoutMs,
                cycleRemainingMs = remainCycle,
                cycleModeActive = settings.autoCycleEnabled,
                shouldCameraBeActive = true,
            )
        }

        phase = MonitorPhase.ABSENT_WARNING
        val remainSec = ((absentTimeoutMs - absentAccumMs) / 1000f).coerceAtLeast(0f)
        val detail = when {
            confirmingReturn -> {
                val rem = ((confirmThresholdMs - faceConfirmAccumMs) / 1000f).coerceAtLeast(0f)
                "Đang xác nhận khuôn mặt trở lại (${"%.1f".format(rem)}s)..."
            }
            !settings.sirenEnabled ->
                "Xác nhận không có mặt (còi báo động đang tắt)"
            else ->
                "Còn ${"%.1f".format(remainSec)} giây trước khi hú còi rời vị trí"
        }
        return buildOutput(
            sirenShouldRing = false,
            preBreakBellShouldRing = false,
            postureChimeTrigger = false,
            waterChimeTrigger = false,
            goalChimeTrigger = false,
            voiceCue = null,
            events = events,
            headline = "Cảnh báo: Không có mặt!",
            detail = detail,
            confirmThresholdMs = confirmThresholdMs,
            absentTimeoutMs = absentTimeoutMs,
            cycleRemainingMs = remainCycle,
            cycleModeActive = settings.autoCycleEnabled,
            shouldCameraBeActive = true,
        )
    }

    private fun buildOutput(
        sirenShouldRing: Boolean,
        preBreakBellShouldRing: Boolean,
        postureChimeTrigger: Boolean,
        waterChimeTrigger: Boolean,
        goalChimeTrigger: Boolean,
        voiceCue: VoiceCueType?,
        events: List<EngineEvent>,
        headline: String,
        detail: String,
        confirmThresholdMs: Long,
        absentTimeoutMs: Long,
        cycleRemainingMs: Long,
        cycleModeActive: Boolean,
        shouldCameraBeActive: Boolean,
        restBreakRemainingMs: Long = (restBreakDurationMs - restBreakElapsedMs).coerceAtLeast(0L),
        breakOverdueRemainingMs: Long = 0L,
        breakPreAlertRampFraction: Float = 0f,
        permissionExpiredAlertTrigger: Boolean = false,
    ): EngineOutput {
        val sirenRemain = if (phase == MonitorPhase.ABSENT_WARNING) {
            (absentTimeoutMs - absentAccumMs).coerceAtLeast(0L)
        } else 0L
        val confirmProgress = if (facePresenceState == FacePresenceState.CONFIRMING && confirmThresholdMs > 0L) {
            (faceConfirmAccumMs.toFloat() / confirmThresholdMs).coerceIn(0f, 1f)
        } else 0f
        val permRem = (permissionAllowedMs - permissionElapsedMs).coerceAtLeast(0L)
        val permOver = (permissionElapsedMs - permissionAllowedMs).coerceAtLeast(0L)
        return EngineOutput(
            phase = phase,
            postureAlert = postureAlert,
            studyDurationMs = studyDurationMs,
            breakDurationMs = breakDurationMs,
            absentDurationMs = absentDurationMs,
            absentAlertCount = absentAlertCount,
            postureAlertCount = postureAlertCount,
            headDownCount = headDownCount,
            tooCloseCount = tooCloseCount,
            headTiltCount = headTiltCount,
            drowsyCount = drowsyCount,
            lowLightCount = lowLightCount,
            breakReminderCount = breakReminderCount,
            cameraInterruptCount = cameraInterruptCount,
            absentCountdownMs = absentAccumMs,
            sirenRemainingMs = sirenRemain,
            facePresenceState = facePresenceState,
            faceConfirmProgress = confirmProgress,
            cycleRemainingMs = cycleRemainingMs,
            cycleModeActive = cycleModeActive,
            restBreakRemainingMs = restBreakRemainingMs,
            breakOverdueRemainingMs = breakOverdueRemainingMs,
            breakPreAlertRampFraction = breakPreAlertRampFraction,
            permissionActiveReason = permissionActiveReason,
            permissionRemainingMs = permRem,
            permissionOvertimeMs = permOver,
            permissionElapsedMs = permissionElapsedMs,
            permissionUsedTotalMs = permissionUsedTotalMs + if (phase == MonitorPhase.PERMISSION_AWAY) permissionElapsedMs else 0L,
            permissionQuotaRemainingMs = (PERMISSION_MAX_SESSION_MS - permissionUsedTotalMs - if (phase == MonitorPhase.PERMISSION_AWAY) permissionElapsedMs else 0L).coerceAtLeast(0L),
            permissionExpired = phase == MonitorPhase.PERMISSION_AWAY && permissionElapsedMs >= permissionAllowedMs,
            permissionCount = permissionCount,
            permissionExpiredAlertTrigger = permissionExpiredAlertTrigger,
            shouldCameraBeActive = shouldCameraBeActive,
            headDownElapsedMs = headDownAccumMs,
            tooCloseElapsedMs = tooCloseAccumMs,
            headTiltElapsedMs = headTiltAccumMs,
            drowsyElapsedMs = drowsyAccumMs,
            autoStartProgress = (autoStartAccumMs.toFloat() / autoStartThresholdMs).coerceIn(0f, 1f),
            lowLightActive = lowLightAlertedThisEpisode,
            goalReached = goalReachedLogged,
            sirenShouldRing = sirenShouldRing,
            preBreakBellShouldRing = preBreakBellShouldRing,
            postureChimeTrigger = postureChimeTrigger,
            waterChimeTrigger = waterChimeTrigger,
            goalChimeTrigger = goalChimeTrigger,
            voiceCue = voiceCue,
            events = events,
            statusHeadlineVi = headline,
            statusDetailVi = detail,
        )
    }
}
