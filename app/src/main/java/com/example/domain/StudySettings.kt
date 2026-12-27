package com.example.domain

import com.example.audio.AlarmStyle

enum class CameraSize(val code: String, val labelVi: String) {
    LARGE("LARGE", "Lớn"),
    MEDIUM("MEDIUM", "Vừa"),
    SMALL("SMALL", "Nhỏ");

    companion object {
        fun fromCode(code: String): CameraSize =
            entries.firstOrNull { it.code == code } ?: MEDIUM
    }
}

enum class ThemeMode(val code: String, val labelVi: String) {
    SYSTEM("SYSTEM", "Theo máy"),
    LIGHT("LIGHT", "Sáng"),
    DARK("DARK", "Tối");

    companion object {
        fun fromCode(code: String): ThemeMode =
            entries.firstOrNull { it.code == code } ?: SYSTEM
    }
}

enum class WaterSoundStyle(val code: String, val labelVi: String) {
    DROP("DROP", "Giọt nước"),
    SOFT_CHIME("SOFT_CHIME", "Chuông dịu"),
    DOUBLE_DING("DOUBLE_DING", "Đinh đong");

    companion object {
        fun fromCode(code: String): WaterSoundStyle =
            entries.firstOrNull { it.code == code } ?: DROP
    }
}

enum class PermissionReason(val code: String, val labelVi: String) {
    DRINK_WATER("DRINK_WATER", "Xin phép uống nước"),
    ASK_PARENT("ASK_PARENT", "Xin phép đi hỏi bố/mẹ"),
    GET_SUPPLIES("GET_SUPPLIES", "Xin phép đi lấy đồ dùng học tập"),
    SHORT_REST("SHORT_REST", "Xin phép nghỉ một chút"),
    RESTROOM("RESTROOM", "Xin phép đi vệ sinh");

    companion object {
        fun fromLabel(label: String): PermissionReason =
            entries.firstOrNull { it.labelVi == label } ?: DRINK_WATER
    }
}

data class StudySettings(
    val autoStartEnabled: Boolean = false,
    val faceScanIntervalSec: Float = 1.0f,
    val faceConfirmSec: Int = 2,
    val sirenEnabled: Boolean = true,
    val absentTimeoutSec: Int = 10,
    val sirenDurationSec: Int = 30, // 0 = continuous until face detected
    // Camera preview sizing & app theme
    val cameraSizeCode: String = CameraSize.MEDIUM.code,
    val themeModeCode: String = ThemeMode.SYSTEM.code,
    // Dedicated Break Mode (CHẾ ĐỘ NGHỈ GIẢI LAO)
    val breakDurationMinutes: Int = 10,
    val allowEarlyBreakEnd: Boolean = true,
    // Master posture monitoring toggle (default off to save battery)
    val postureMonitoringEnabled: Boolean = false,
    val headDownTimeoutSec: Int = 15,
    val headDownAngleDeg: Float = 20f,
    val calibratedPitchOffsetDeg: Float = 0f,
    val tooCloseTimeoutSec: Int = 5,
    val tooCloseRatio: Float = 0.52f,
    // Scene scan anti-move settings
    val sceneScanEnabled: Boolean = true,
    val sceneScanIntervalMin: Int = 5,
    // Auto-alternating study & break cycle
    val autoCycleEnabled: Boolean = false,
    val cycleStudyMinutes: Int = 25,
    val cycleBreakMinutes: Int = 5,
    // Posture & environment detection
    val headTiltEnabled: Boolean = true,
    val headTiltAngleDeg: Float = 20f,
    val headTiltTimeoutSec: Int = 12,
    val drowsyDetectionEnabled: Boolean = true,
    val drowsyTimeoutSec: Int = 4,
    val lowLightWarningEnabled: Boolean = true,
    // Audio & alarm styles
    val alarmStyleCode: String = AlarmStyle.CLASSIC_SIREN.code,
    val alarmVolume: Float = 0.85f,
    val postureSoundEnabled: Boolean = true,
    val postureVolume: Float = 0.55f,
    val vibrationEnabled: Boolean = true,
    // Vietnamese Voice (TextToSpeech)
    val voiceEnabled: Boolean = true,
    val voiceRate: Float = 0.96f,
    val voicePitch: Float = 1.05f,
    val voiceAbsentPhrase: String = "Con đi đâu rồi, quay lại bàn học nhé!",
    val voiceHeadDownPhrase: String = "Con ngồi thẳng lưng và ngẩng đầu lên nhé!",
    val voiceTooClosePhrase: String = "Con ngồi xa màn hình một chút để bảo vệ mắt nhé!",
    val voiceHeadTiltPhrase: String = "Con giữ thẳng đầu khi viết bài nhé!",
    val voiceDrowsyPhrase: String = "Con hơi buồn ngủ rồi, hít thở sâu hoặc nghỉ một chút nhé!",
    val voiceLowLightPhrase: String = "Phòng hơi tối rồi, con nhờ ba mẹ bật thêm đèn bàn nhé!",
    val voiceBreakPhrase: String = "Con học rất tốt rồi, đến giờ nghỉ giải lao thư giãn mắt nhé!",
    val voiceWaterPhrase: String = "Con nhớ uống một ngụm nước và vươn vai cho thoải mái nhé!",
    val voiceGoalPhrase: String = "Chúc mừng con đã hoàn thành mục tiêu buổi học hôm nay!",
    val voiceSceneMovedPhrase: String = "Khung cảnh có thay đổi, có thể điện thoại đã bị di chuyển!",
    val voiceCycleBreakStartPhrase: String = "Hết giờ học rồi, đến giờ nghỉ giải lao theo chu kỳ nhé!",
    val voiceCycleStudyStartPhrase: String = "Hết giờ nghỉ giải lao rồi, con quay lại bàn học tiếp nhé!",
    // Study rhythm reminders
    val targetMinutes: Int = 0, // 0 = unlimited, else 25/45/60/90
    val eyeBreakIntervalMin: Int = 25,
    val eyeBreakEnabled: Boolean = true,
    val waterReminderIntervalMin: Int = 35,
    val waterReminderEnabled: Boolean = true,
    val waterReminderSoundEnabled: Boolean = true,
    val waterReminderVoiceEnabled: Boolean = true,
    val waterReminderSoundStyleCode: String = WaterSoundStyle.DROP.code,
    // Power & display
    val powerSaverMode: Boolean = true,
    val keepScreenOn: Boolean = true,
    val nightFocusMode: Boolean = false,
    // Parent security
    val parentPinHash: String = "",
    // Active child profile
    val activeProfileId: Long = 1L,
    val lastSubject: String = "Tự do",
) {
    val isPinEnabled: Boolean get() = parentPinHash.isNotBlank()
    val alarmStyle: AlarmStyle get() = AlarmStyle.fromCode(alarmStyleCode)
    val cameraSize: CameraSize get() = CameraSize.fromCode(cameraSizeCode)
    val themeMode: ThemeMode get() = ThemeMode.fromCode(themeModeCode)
    val waterSoundStyle: WaterSoundStyle get() = WaterSoundStyle.fromCode(waterReminderSoundStyleCode)
}

object StudySubjects {
    val defaults = listOf(
        "Tự do",
        "Toán",
        "Tiếng Việt",
        "Tiếng Anh",
        "Đọc sách",
        "Khoa học",
        "Luyện chữ",
    )
}
