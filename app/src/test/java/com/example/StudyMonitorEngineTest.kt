package com.example

import com.example.domain.FacePresenceState
import com.example.domain.MonitorPhase
import com.example.domain.PostureAlert
import com.example.domain.StudyMonitorEngine
import com.example.domain.StudySettings
import com.example.domain.VoiceCueType
import com.example.vision.CameraHealth
import com.example.vision.FaceDetectionSnapshot
import com.example.vision.SceneDescriptor
import com.example.vision.SceneMonitor
import com.example.vision.SceneStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StudyMonitorEngineTest {

    private val defaultSettings = StudySettings(
        autoStartEnabled = true,
        faceConfirmSec = 2,
        sirenEnabled = true,
        absentTimeoutSec = 10,
        headDownTimeoutSec = 15,
        headDownAngleDeg = 20f,
        calibratedPitchOffsetDeg = 0f,
        tooCloseTimeoutSec = 5,
        tooCloseRatio = 0.52f,
        postureMonitoringEnabled = true,
        postureSoundEnabled = true,
        sceneScanEnabled = true,
        sceneScanIntervalMin = 5,
    )

    @Test
    fun sittingStillCountsAsStudying() {
        val engine = StudyMonitorEngine()
        engine.startManual(0L)
        val stillFace = FaceDetectionSnapshot(faceCount = 1, headEulerAngleX = 0f, largestFaceWidthRatio = 0.28f)
        var out = engine.tick(1000L, 1000L, stillFace, CameraHealth.ACTIVE, defaultSettings, false)
        repeat(19) { i ->
            out = engine.tick((i + 2) * 1000L, 1000L, stillFace, CameraHealth.ACTIVE, defaultSettings, false)
        }
        assertEquals(MonitorPhase.STUDYING, out.phase)
        assertEquals(FacePresenceState.PRESENT, out.facePresenceState)
        assertEquals(20_000L, out.studyDurationMs)
        assertEquals(0, out.absentAlertCount)
        assertFalse(out.sirenShouldRing)
    }

    @Test
    fun scenario1And2_briefLookDownAndHeadTiltMovementNoFalseAlarm() {
        val engine = StudyMonitorEngine()
        engine.startManual(0L)
        val normalFace = FaceDetectionSnapshot(faceCount = 1, headEulerAngleX = 0f, headEulerAngleZ = 0f, largestFaceWidthRatio = 0.30f)
        val noFace = FaceDetectionSnapshot(faceCount = 0, avgLuma = 120f, lumaStdDev = 30f, isLikelyCovered = false)
        val downFace = FaceDetectionSnapshot(faceCount = 1, headEulerAngleX = -26f, largestFaceWidthRatio = 0.30f)
        val tiltFace = FaceDetectionSnapshot(faceCount = 1, headEulerAngleZ = 25f, largestFaceWidthRatio = 0.30f)

        var t = 0L
        engine.tick(t + 500L, 500L, normalFace, CameraHealth.ACTIVE, defaultSettings, false).also { t += 500L }

        // Brief look down (3s) -> no posture warning
        repeat(3) {
            t += 1000L
            val o = engine.tick(t, 1000L, downFace, CameraHealth.ACTIVE, defaultSettings, false)
            assertEquals(0, o.headDownCount)
            assertTrue(o.postureAlert != PostureAlert.HEAD_DOWN_WARNING)
        }

        // Brief loss of face during head tilt/movement (1.5s < 2s) -> CONFIRMING only, 0 absence!
        repeat(3) {
            t += 500L
            val o = engine.tick(t, 500L, noFace, CameraHealth.ACTIVE, defaultSettings, false)
            assertEquals(FacePresenceState.CONFIRMING, o.facePresenceState)
            assertEquals(MonitorPhase.STUDYING, o.phase)
            assertEquals(0L, o.absentDurationMs)
            assertFalse(o.sirenShouldRing)
        }

        // Face returns inside 2s -> cancelled cleanly, 0 absence recorded
        t += 500L
        val recovered = engine.tick(t, 500L, tiltFace, CameraHealth.ACTIVE, defaultSettings, false)
        assertEquals(FacePresenceState.PRESENT, recovered.facePresenceState)
        assertEquals(MonitorPhase.STUDYING, recovered.phase)
        assertEquals(0L, recovered.absentDurationMs)
        assertEquals(0, recovered.absentAlertCount)
    }

    @Test
    fun scenario3_4_5_confirm2sThenSirenAtConfiguredDelayThenConfirm2sStopSiren() {
        val customSettings = defaultSettings.copy(absentTimeoutSec = 30, faceConfirmSec = 2, sirenEnabled = true)
        val engine = StudyMonitorEngine()
        engine.startManual(0L)
        val face = FaceDetectionSnapshot(faceCount = 1, avgLuma = 120f, lumaStdDev = 30f)
        val noFace = FaceDetectionSnapshot(faceCount = 0, avgLuma = 120f, lumaStdDev = 30f)

        var t = 0L
        t += 500L
        engine.tick(t, 500L, face, CameraHealth.ACTIVE, customSettings, false)

        // First 1.5s without face -> CONFIRMING, no warning yet
        repeat(3) {
            t += 500L
            val o = engine.tick(t, 500L, noFace, CameraHealth.ACTIVE, customSettings, false)
            assertEquals(FacePresenceState.CONFIRMING, o.facePresenceState)
            assertEquals(MonitorPhase.STUDYING, o.phase)
            assertFalse(o.sirenShouldRing)
        }

        // At 2.0s -> confirmed ABSENT, screen warning visible, siren NOT ringing yet (28s left)
        t += 500L
        val warn2s = engine.tick(t, 500L, noFace, CameraHealth.ACTIVE, customSettings, false)
        assertEquals(FacePresenceState.ABSENT, warn2s.facePresenceState)
        assertEquals(MonitorPhase.ABSENT_WARNING, warn2s.phase)
        assertEquals(28_000L, warn2s.sirenRemainingMs)
        assertFalse(warn2s.sirenShouldRing)

        // Advance to 29.5s total absence -> still warning, no siren
        repeat(55) {
            t += 500L
            val o = engine.tick(t, 500L, noFace, CameraHealth.ACTIVE, customSettings, false)
            assertEquals(MonitorPhase.ABSENT_WARNING, o.phase)
            assertFalse(o.sirenShouldRing)
        }

        // At 30.0s -> siren rings!
        t += 500L
        val alarm = engine.tick(t, 500L, noFace, CameraHealth.ACTIVE, customSettings, false)
        assertEquals(MonitorPhase.ABSENT_ALARM, alarm.phase)
        assertTrue(alarm.sirenShouldRing)
        assertEquals(1, alarm.absentAlertCount)

        // Child returns: 1.5s stable face -> still CONFIRMING return
        repeat(3) {
            t += 500L
            val o = engine.tick(t, 500L, face, CameraHealth.ACTIVE, customSettings, false)
            assertEquals(FacePresenceState.CONFIRMING, o.facePresenceState)
        }

        // At 2.0s stable face -> confirmed PRESENT and siren stops!
        t += 500L
        val backConfirmed = engine.tick(t, 500L, face, CameraHealth.ACTIVE, customSettings, false)
        assertEquals(FacePresenceState.PRESENT, backConfirmed.facePresenceState)
        assertEquals(MonitorPhase.STUDYING, backConfirmed.phase)
        assertFalse(backConfirmed.sirenShouldRing)
    }

    @Test
    fun sirenDisabledNeverRingsEvenAfterDelay() {
        val mutedSettings = defaultSettings.copy(sirenEnabled = false, absentTimeoutSec = 5)
        val engine = StudyMonitorEngine()
        engine.startManual(0L)
        val noFace = FaceDetectionSnapshot(faceCount = 0, avgLuma = 120f, lumaStdDev = 30f)
        var t = 0L
        var out = engine.tick(500L, 500L, noFace, CameraHealth.ACTIVE, mutedSettings, false)
        t = 500L
        repeat(15) {
            t += 500L
            out = engine.tick(t, 500L, noFace, CameraHealth.ACTIVE, mutedSettings, false)
        }
        assertEquals(MonitorPhase.ABSENT_ALARM, out.phase)
        assertFalse(out.sirenShouldRing)
    }

    @Test
    fun scenario6_coveredAndDisconnectedCameraNotCountedAsAbsent() {
        val engine = StudyMonitorEngine()
        engine.startManual(0L)
        val covered = FaceDetectionSnapshot(faceCount = 0, avgLuma = 5f, lumaStdDev = 2f, isLikelyCovered = true)
        var t = 0L
        var out = engine.tick(1000L, 1000L, covered, CameraHealth.ACTIVE, defaultSettings, false)
        repeat(14) {
            t += 1000L
            out = engine.tick(t + 1000L, 1000L, covered, CameraHealth.ACTIVE, defaultSettings, false)
        }
        assertEquals(MonitorPhase.CAMERA_INTERRUPTED, out.phase)
        assertEquals(0, out.absentAlertCount)
        assertEquals(0L, out.absentDurationMs)
        assertEquals(1, out.cameraInterruptCount)
        assertFalse(out.sirenShouldRing)

        // Lost frame / disconnected camera also must not count as absent
        val staleOut = engine.tick(t + 2000L, 1000L, FaceDetectionSnapshot(faceCount = 0), CameraHealth.NO_FRAMES, defaultSettings, true)
        assertEquals(MonitorPhase.CAMERA_INTERRUPTED, staleOut.phase)
        assertEquals(0L, staleOut.absentDurationMs)
        assertFalse(staleOut.sirenShouldRing)
    }

    @Test
    fun scenario7_sceneScanDetectsPhoneMovedAndIgnoresCenterAndLighting() {
        val sm = SceneMonitor(calibrationDurationMs = 5_000L, diffThreshold = 0.26f)
        val baseRoom = SceneDescriptor(FloatArray(SceneDescriptor.CELL_COUNT) { idx ->
            val x = idx % SceneDescriptor.GRID_WIDTH
            val y = idx / SceneDescriptor.GRID_WIDTH
            when {
                x < 4 -> 35f + y * 2f
                x > 11 -> 195f - y * 2f
                else -> 110f
            }
        })
        // Brighter lamp + child moved in center area -> should remain NORMAL
        val shiftedLightAndChild = SceneDescriptor(FloatArray(SceneDescriptor.CELL_COUNT) { idx ->
            val x = idx % SceneDescriptor.GRID_WIDTH
            val y = idx / SceneDescriptor.GRID_WIDTH
            val isCenter = x in 3..12 && y in 4..10
            if (isCenter) 220f else (baseRoom.grid[idx] + 35f).coerceAtMost(255f)
        })
        // Completely different room/wall background -> should trigger CHANGED
        val movedRoom = SceneDescriptor(FloatArray(SceneDescriptor.CELL_COUNT) { idx ->
            val x = idx % SceneDescriptor.GRID_WIDTH
            when {
                x < 4 -> 220f
                x > 11 -> 30f
                else -> 130f
            }
        })

        sm.startSession(0L, enabled = true)
        assertTrue(sm.shouldCaptureFrame(0L, isActivelyStudying = true, enabled = true, intervalMs = 300_000L))
        sm.onDescriptorCaptured(baseRoom, 0L, enabled = true, intervalMs = 300_000L)
        val calib = sm.onDescriptorCaptured(baseRoom, 5_000L, enabled = true, intervalMs = 300_000L)
        assertTrue(calib?.calibratedNow == true)

        // Between 5s and 5min: must NOT capture frames continuously!
        assertFalse(sm.shouldCaptureFrame(60_000L, isActivelyStudying = true, enabled = true, intervalMs = 300_000L))
        assertFalse(sm.shouldCaptureFrame(299_000L, isActivelyStudying = true, enabled = true, intervalMs = 300_000L))

        // At 5min (305_000ms): triggers single check frame
        assertTrue(sm.shouldCaptureFrame(305_000L, isActivelyStudying = true, enabled = true, intervalMs = 300_000L))
        val lightCheck = sm.onDescriptorCaptured(shiftedLightAndChild, 305_000L, enabled = true, intervalMs = 300_000L)
        assertEquals(SceneStatus.NORMAL, lightCheck?.status)

        // Next 5min check with phone moved to another room
        assertTrue(sm.shouldCaptureFrame(605_000L, isActivelyStudying = true, enabled = true, intervalMs = 300_000L))
        val movedCheck = sm.onDescriptorCaptured(movedRoom, 605_000L, enabled = true, intervalMs = 300_000L)
        assertEquals(SceneStatus.CHANGED, movedCheck?.status)
        assertTrue(movedCheck?.changedNow == true)
    }

    @Test
    fun scenario8And9_autoCycleSwitchesToBreakThenBackToStudy() {
        val cycleSettings = defaultSettings.copy(
            autoCycleEnabled = true,
            cycleStudyMinutes = 1,
            cycleBreakMinutes = 1,
        )
        val engine = StudyMonitorEngine()
        engine.startManual(0L)
        val face = FaceDetectionSnapshot(faceCount = 1, avgLuma = 120f, lumaStdDev = 30f)
        val noFace = FaceDetectionSnapshot(faceCount = 0, avgLuma = 120f, lumaStdDev = 30f)

        var t = 0L
        var out = engine.tick(1000L, 1000L, face, CameraHealth.ACTIVE, cycleSettings, false)
        t = 1000L
        repeat(59) {
            t += 1000L
            out = engine.tick(t, 1000L, face, CameraHealth.ACTIVE, cycleSettings, false)
        }
        assertEquals(MonitorPhase.AUTO_BREAK, out.phase)
        assertEquals(VoiceCueType.CYCLE_BREAK_START, out.voiceCue)
        assertFalse(out.sirenShouldRing)
        assertEquals(60_000L, out.studyDurationMs)

        // During AUTO_BREAK, child leaving desk MUST NOT ring siren or count absent time!
        repeat(59) {
            t += 1000L
            out = engine.tick(t, 1000L, noFace, CameraHealth.ACTIVE, cycleSettings, false)
            assertEquals(MonitorPhase.AUTO_BREAK, out.phase)
            assertFalse(out.sirenShouldRing)
            assertEquals(0L, out.absentDurationMs)
            assertEquals(60_000L, out.studyDurationMs)
        }

        // Break ends -> automatically back to STUDYING!
        t += 1000L
        out = engine.tick(t, 1000L, face, CameraHealth.ACTIVE, cycleSettings, false)
        assertEquals(MonitorPhase.STUDYING, out.phase)
        assertEquals(VoiceCueType.CYCLE_STUDY_START, out.voiceCue)
        assertEquals(60_000L, out.studyDurationMs)
        assertEquals(60_000L, out.breakDurationMs)
    }

    @Test
    fun scenario10_pauseAndResumePreserveStatistics() {
        val engine = StudyMonitorEngine()
        engine.startManual(0L)
        val face = FaceDetectionSnapshot(faceCount = 1, headEulerAngleX = 0f, largestFaceWidthRatio = 0.30f)
        repeat(5) { i ->
            engine.tick((i + 1) * 1000L, 1000L, face, CameraHealth.ACTIVE, defaultSettings, false)
        }
        assertEquals(5_000L, engine.studyDurationMs)

        engine.pauseByParent(5_000L)
        var out = engine.tick(6_000L, 1000L, face, CameraHealth.ACTIVE, defaultSettings, false)
        repeat(19) { i ->
            out = engine.tick(6_000L + (i + 1) * 1000L, 1000L, face, CameraHealth.ACTIVE, defaultSettings, false)
        }
        assertEquals(MonitorPhase.PAUSED_BY_PARENT, out.phase)
        assertEquals(5_000L, out.studyDurationMs)
        assertEquals(20_000L, out.breakDurationMs)
        assertFalse(out.sirenShouldRing)

        // Resume and study 3 more seconds -> totals must accumulate cleanly
        engine.resumeByParent(25_000L)
        repeat(3) { i ->
            out = engine.tick(25_000L + (i + 1) * 1000L, 1000L, face, CameraHealth.ACTIVE, defaultSettings, false)
        }
        assertEquals(MonitorPhase.STUDYING, out.phase)
        assertEquals(8_000L, out.studyDurationMs)
        assertEquals(20_000L, out.breakDurationMs)
    }

    @Test
    fun briefBookGlanceIgnoredWhileSustainedHeadDownWarns() {
        val engine = StudyMonitorEngine()
        engine.startManual(0L)
        val down = FaceDetectionSnapshot(faceCount = 1, headEulerAngleX = -28f, largestFaceWidthRatio = 0.30f)
        val up = FaceDetectionSnapshot(faceCount = 1, headEulerAngleX = 0f, largestFaceWidthRatio = 0.30f)
        var t = 0L
        repeat(4) {
            t += 1000L
            val o = engine.tick(t, 1000L, down, CameraHealth.ACTIVE, defaultSettings, false)
            assertEquals(0, o.headDownCount)
            assertTrue(o.postureAlert != PostureAlert.HEAD_DOWN_WARNING)
        }
        repeat(3) {
            t += 1000L
            engine.tick(t, 1000L, up, CameraHealth.ACTIVE, defaultSettings, false)
        }
        var longOut = engine.tick(t + 1000L, 1000L, down, CameraHealth.ACTIVE, defaultSettings, false)
        repeat(14) {
            t += 1000L
            longOut = engine.tick(t + 1000L, 1000L, down, CameraHealth.ACTIVE, defaultSettings, false)
        }
        assertEquals(PostureAlert.HEAD_DOWN_WARNING, longOut.postureAlert)
        assertEquals(1, longOut.headDownCount)
        assertTrue(longOut.postureChimeTrigger)
    }

    @Test
    fun tooCloseAndHeadTiltAndDrowsyAndLowLightStillWork() {
        val engine = StudyMonitorEngine()
        engine.startManual(0L)
        val close = FaceDetectionSnapshot(faceCount = 1, headEulerAngleX = 0f, largestFaceWidthRatio = 0.62f)
        var t = 0L
        var out = engine.tick(1000L, 1000L, close, CameraHealth.ACTIVE, defaultSettings, false)
        t = 1000L
        repeat(4) {
            t += 1000L
            out = engine.tick(t, 1000L, close, CameraHealth.ACTIVE, defaultSettings, false)
        }
        assertEquals(PostureAlert.TOO_CLOSE_WARNING, out.postureAlert)
        assertEquals(1, out.tooCloseCount)

        val tiltFace = FaceDetectionSnapshot(faceCount = 1, headEulerAngleZ = 28f, largestFaceWidthRatio = 0.30f)
        repeat(12) {
            t += 1000L
            out = engine.tick(t, 1000L, tiltFace, CameraHealth.ACTIVE, defaultSettings, false)
        }
        assertEquals(PostureAlert.HEAD_TILT_WARNING, out.postureAlert)
        assertEquals(1, out.headTiltCount)

        val drowsyFace = FaceDetectionSnapshot(
            faceCount = 1, leftEyeOpenProb = 0.1f, rightEyeOpenProb = 0.08f, largestFaceWidthRatio = 0.30f,
            avgLuma = 30f, lumaStdDev = 18f, isLowLight = true, isLikelyCovered = false
        )
        repeat(4) {
            t += 1000L
            out = engine.tick(t, 1000L, drowsyFace, CameraHealth.ACTIVE, defaultSettings, false)
        }
        assertEquals(PostureAlert.DROWSY_WARNING, out.postureAlert)
        assertEquals(1, out.drowsyCount)
        assertTrue(out.lowLightActive)
        assertEquals(1, out.lowLightCount)
    }

    @Test
    fun pinHashingVerifiesCorrectly() {
        val hash = com.example.util.SecurityUtil.hashPin("2580")
        assertTrue(com.example.util.SecurityUtil.verifyPin("2580", hash))
        assertFalse(com.example.util.SecurityUtil.verifyPin("1234", hash))
    }

    @Test
    fun postureMonitoringDisabledSkipsPostureAlerts() {
        val offSettings = defaultSettings.copy(postureMonitoringEnabled = false)
        val engine = StudyMonitorEngine()
        engine.startManual(0L)
        val badPosture = FaceDetectionSnapshot(
            faceCount = 1,
            headEulerAngleX = -35f,
            headEulerAngleZ = 30f,
            largestFaceWidthRatio = 0.72f,
            leftEyeOpenProb = 0.05f,
            rightEyeOpenProb = 0.05f,
        )
        var out = engine.tick(1000L, 1000L, badPosture, CameraHealth.ACTIVE, offSettings, false)
        repeat(20) { i ->
            out = engine.tick((i + 2) * 1000L, 1000L, badPosture, CameraHealth.ACTIVE, offSettings, false)
        }
        assertEquals(PostureAlert.NONE, out.postureAlert)
        assertEquals(0, out.postureAlertCount)
        assertFalse(out.postureChimeTrigger)
    }

    @Test
    fun restBreakTurnsCameraOffThenPreAlert30sThenOverdue10sThenAlarm() {
        val breakSettings = defaultSettings.copy(breakDurationMinutes = 5, sirenDurationSec = 30)
        val engine = StudyMonitorEngine()
        engine.startManual(0L)
        val noFace = FaceDetectionSnapshot(faceCount = 0, avgLuma = 120f, lumaStdDev = 30f)

        engine.startRestBreak(0L, 5)
        // At 120s (180s left) -> still REST_BREAK, camera OFF, no bell, no siren
        val restOut = engine.tick(120_000L, 120_000L, noFace, CameraHealth.STARTING, breakSettings, false)
        assertEquals(MonitorPhase.REST_BREAK, restOut.phase)
        assertFalse(restOut.shouldCameraBeActive)
        assertFalse(restOut.preBreakBellShouldRing)
        assertFalse(restOut.sirenShouldRing)
        assertEquals(0L, restOut.studyDurationMs)

        // At 270s (30s left) -> enters BREAK_PRE_ALERT, camera ON, ramping bell starts
        val preOut = engine.tick(270_000L, 150_000L, noFace, CameraHealth.ACTIVE, breakSettings, false)
        assertEquals(MonitorPhase.BREAK_PRE_ALERT, preOut.phase)
        assertTrue(preOut.shouldCameraBeActive)
        assertTrue(preOut.preBreakBellShouldRing)
        assertEquals(VoiceCueType.BREAK_PRE_ALERT, preOut.voiceCue)

        // Halfway through last 30s -> ramp fraction increased
        val preMid = engine.tick(285_000L, 15_000L, noFace, CameraHealth.ACTIVE, breakSettings, false)
        assertTrue(preMid.breakPreAlertRampFraction > preOut.breakPreAlertRampFraction)

        // At 300s (0s left) -> enters 10s BREAK_OVERDUE_COUNTDOWN, siren NOT ringing yet
        val overdueStart = engine.tick(300_000L, 15_000L, noFace, CameraHealth.ACTIVE, breakSettings, false)
        assertEquals(MonitorPhase.BREAK_OVERDUE_COUNTDOWN, overdueStart.phase)
        assertEquals(10_000L, overdueStart.breakOverdueRemainingMs)
        assertFalse(overdueStart.sirenShouldRing)

        // After 10s overdue -> BREAK_ALARM rings siren
        val alarmOut = engine.tick(310_000L, 10_000L, noFace, CameraHealth.ACTIVE, breakSettings, false)
        assertEquals(MonitorPhase.BREAK_ALARM, alarmOut.phase)
        assertTrue(alarmOut.sirenShouldRing)
        assertEquals(1, alarmOut.absentAlertCount)
    }

    @Test
    fun restBreakFaceReturnDuringPreAlertStopsBellAndResumesStudy() {
        val engine = StudyMonitorEngine()
        engine.startManual(0L)
        val noFace = FaceDetectionSnapshot(faceCount = 0, avgLuma = 120f, lumaStdDev = 30f)
        val face = FaceDetectionSnapshot(faceCount = 1, avgLuma = 120f, lumaStdDev = 30f)

        engine.startRestBreak(0L, 2)
        engine.tick(95_000L, 95_000L, noFace, CameraHealth.ACTIVE, defaultSettings, false)
        val resumed = engine.tick(96_000L, 1000L, face, CameraHealth.ACTIVE, defaultSettings, false)
        assertEquals(MonitorPhase.STUDYING, resumed.phase)
        assertFalse(resumed.preBreakBellShouldRing)
        assertFalse(resumed.sirenShouldRing)
        assertTrue(resumed.shouldCameraBeActive)
    }

    @Test
    fun permissionRequestCumulativeQuota5_8_7_10ThenBlockedAndResetsOnNewSession() {
        val engine = StudyMonitorEngine()
        engine.startManual(0L)
        val empty = FaceDetectionSnapshot()

        // Request 1: 5 minutes used -> 25 remaining
        engine.startPermissionRequest("Xin phép uống nước", 0L)
        engine.tick(5L * 60_000L, 5L * 60_000L, empty, CameraHealth.STARTING, defaultSettings, false)
        val r1 = engine.confirmPermissionReturn(5L * 60_000L)
        assertEquals(300L, r1?.actualSec)
        assertFalse(r1!!.exceededLimit)
        assertEquals(25L * 60_000L, engine.permissionQuotaRemainingMs())

        // Request 2: 8 minutes used -> 17 remaining
        engine.startPermissionRequest("Xin phép đi vệ sinh", 10L * 60_000L)
        engine.tick(18L * 60_000L, 8L * 60_000L, empty, CameraHealth.STARTING, defaultSettings, false)
        engine.confirmPermissionReturn(18L * 60_000L)
        assertEquals(17L * 60_000L, engine.permissionQuotaRemainingMs())

        // Request 3: 7 minutes used -> 10 remaining
        engine.startPermissionRequest("Xin phép nghỉ một chút", 20L * 60_000L)
        engine.tick(27L * 60_000L, 7L * 60_000L, empty, CameraHealth.STARTING, defaultSettings, false)
        engine.confirmPermissionReturn(27L * 60_000L)
        assertEquals(10L * 60_000L, engine.permissionQuotaRemainingMs())

        // Request 4: 10 minutes used -> 0 remaining (total = 30 min!)
        engine.startPermissionRequest("Xin phép đi hỏi bố/mẹ", 30L * 60_000L)
        engine.tick(40L * 60_000L, 10L * 60_000L, empty, CameraHealth.STARTING, defaultSettings, false)
        engine.confirmPermissionReturn(40L * 60_000L)
        assertEquals(0L, engine.permissionQuotaRemainingMs())
        assertFalse(engine.canRequestPermission())
        assertEquals(null, engine.startPermissionRequest("Xin phép uống nước", 45L * 60_000L))

        // Starting a new session resets quota back to 30 min
        engine.endSession(50L * 60_000L)
        engine.startManual(60L * 60_000L)
        assertEquals(30L * 60_000L, engine.permissionQuotaRemainingMs())
        assertTrue(engine.canRequestPermission())
    }

    @Test
    fun permissionRequestCapsAtRemainingQuotaAndTracksOvertime() {
        val engine = StudyMonitorEngine()
        engine.startManual(0L)
        val empty = FaceDetectionSnapshot()

        // Spend 10 + 10 + 5 = 25 min -> 5 min remaining
        repeat(2) { idx ->
            val start = idx * 12L * 60_000L
            engine.startPermissionRequest("Xin phép uống nước", start)
            engine.tick(start + 10L * 60_000L, 10L * 60_000L, empty, CameraHealth.STARTING, defaultSettings, false)
            engine.confirmPermissionReturn(start + 10L * 60_000L)
        }
        engine.startPermissionRequest("Xin phép đi vệ sinh", 25L * 60_000L)
        engine.tick(30L * 60_000L, 5L * 60_000L, empty, CameraHealth.STARTING, defaultSettings, false)
        engine.confirmPermissionReturn(30L * 60_000L)
        assertEquals(5L * 60_000L, engine.permissionQuotaRemainingMs())

        // Next request must be capped to 5 min (300s), NOT 10 min!
        engine.startPermissionRequest("Xin phép đi lấy đồ dùng học tập", 35L * 60_000L)
        assertEquals(5L * 60_000L, engine.permissionAllowedMs)

        // Stay away 7 min (2 min overtime) -> alert triggers, study stays paused, full 7 min recorded!
        val expiredOut = engine.tick(42L * 60_000L, 7L * 60_000L, empty, CameraHealth.STARTING, defaultSettings, false)
        assertTrue(expiredOut.permissionExpired)
        assertTrue(expiredOut.permissionExpiredAlertTrigger)
        assertEquals(VoiceCueType.PERMISSION_EXPIRED, expiredOut.voiceCue)
        assertEquals(0L, expiredOut.studyDurationMs)
        assertEquals(120_000L, expiredOut.permissionOvertimeMs)

        val record = engine.confirmPermissionReturn(42L * 60_000L)
        assertEquals(420L, record?.actualSec)
        assertEquals(300L, record?.allowedSec)
        assertEquals(120L, record?.overtimeSec)
        assertTrue(record!!.exceededLimit)
    }

    @Test
    fun waterReminderSuppressedDuringBreakPermissionAndPause() {
        val waterSettings = defaultSettings.copy(
            waterReminderEnabled = true,
            waterReminderIntervalMin = 1,
            waterReminderSoundEnabled = true,
            waterReminderVoiceEnabled = true,
        )
        val engine = StudyMonitorEngine()
        engine.startManual(0L)
        val face = FaceDetectionSnapshot(faceCount = 1, avgLuma = 120f, lumaStdDev = 30f)

        // Study 50s (just under 60s water reminder)
        repeat(50) { i ->
            val o = engine.tick((i + 1) * 1000L, 1000L, face, CameraHealth.ACTIVE, waterSettings, false)
            assertFalse(o.waterChimeTrigger)
        }

        // Enter REST_BREAK -> must never trigger water reminder even after 3 min
        engine.startRestBreak(50_000L, 5)
        val breakOut = engine.tick(180_000L, 130_000L, face, CameraHealth.STARTING, waterSettings, false)
        assertFalse(breakOut.waterChimeTrigger)
        engine.endRestBreakEarly(180_000L)

        // Enter PERMISSION_AWAY -> must never trigger water reminder
        engine.startPermissionRequest("Xin phép uống nước", 180_000L)
        val permOut = engine.tick(240_000L, 60_000L, face, CameraHealth.STARTING, waterSettings, false)
        assertFalse(permOut.waterChimeTrigger)
        engine.confirmPermissionReturn(240_000L)

        // Resume studying 12s -> now studyDurationMs hits 62s -> triggers water reminder!
        var triggered = false
        repeat(12) { i ->
            val o = engine.tick(240_000L + (i + 1) * 1000L, 1000L, face, CameraHealth.ACTIVE, waterSettings, false)
            if (o.waterChimeTrigger) triggered = true
        }
        assertTrue(triggered)
    }

    @Test
    fun sirenDurationCapStopsSirenWhileKeepingStudyClockPaused() {
        val capSettings = defaultSettings.copy(absentTimeoutSec = 5, sirenDurationSec = 10, faceConfirmSec = 2)
        val engine = StudyMonitorEngine()
        engine.startManual(0L)
        val noFace = FaceDetectionSnapshot(faceCount = 0, avgLuma = 120f, lumaStdDev = 30f)

        var t = 0L
        var alarmOut = engine.tick(1000L, 1000L, noFace, CameraHealth.ACTIVE, capSettings, false)
        t = 1000L
        repeat(5) {
            t += 1000L
            alarmOut = engine.tick(t, 1000L, noFace, CameraHealth.ACTIVE, capSettings, false)
        }
        assertEquals(MonitorPhase.ABSENT_ALARM, alarmOut.phase)
        assertTrue(alarmOut.sirenShouldRing)
        val studyAtAlarm = alarmOut.studyDurationMs

        // Advance 12s past alarm start -> siren duration cap (10s) silences siren, study still paused!
        repeat(12) {
            t += 1000L
            alarmOut = engine.tick(t, 1000L, noFace, CameraHealth.ACTIVE, capSettings, false)
        }
        assertEquals(MonitorPhase.ABSENT_ALARM, alarmOut.phase)
        assertFalse(alarmOut.sirenShouldRing)
        assertEquals(studyAtAlarm, alarmOut.studyDurationMs)
    }
}
