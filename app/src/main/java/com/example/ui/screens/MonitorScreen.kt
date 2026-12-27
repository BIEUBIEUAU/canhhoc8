package com.example.ui.screens

import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChildCare
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Coffee
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.local.ChildProfileEntity
import com.example.domain.CameraSize
import com.example.domain.MonitorPhase
import com.example.domain.MonitorUiState
import com.example.domain.PermissionReason
import com.example.domain.StudySettings
import com.example.domain.StudySubjects
import com.example.domain.ThemeMode
import com.example.ui.components.CameraPreviewPanel
import com.example.ui.components.MetricChip
import com.example.ui.components.MonitorStatusPillStrip
import com.example.ui.components.StatusBannerCard
import com.example.ui.theme.JetBrainsMono
import com.example.util.Formatters
import kotlin.math.abs

@Composable
fun MonitorScreen(
    state: MonitorUiState,
    settings: StudySettings,
    profiles: List<ChildProfileEntity>,
    previewView: PreviewView,
    onRequestPermission: () -> Unit,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onEnd: () -> Unit,
    onStartRestBreak: () -> Unit,
    onEndRestBreakEarly: () -> Unit,
    onStartPermissionRequest: (String) -> Unit,
    onConfirmPermissionReturn: () -> Unit,
    onToggleMute: () -> Unit,
    onTestSiren5s: () -> Unit,
    onCalibratePosture: () -> Unit,
    onToggleNightMode: () -> Unit,
    onCycleThemeMode: () -> Unit,
    onRequestTouchUnlock: () -> Unit,
    onToggleTouchLock: () -> Unit,
    onSelectProfile: (Long) -> Unit,
    onSelectSubject: (String) -> Unit,
    onSelectTargetMinutes: (Int) -> Unit,
    onDismissSavedBanner: () -> Unit,
    onDismissReminderBanner: () -> Unit,
    onDismissCalibration: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isSessionActive = state.phase != MonitorPhase.IDLE
    val isPaused = state.phase == MonitorPhase.PAUSED_BY_PARENT
    val isAutoBreak = state.phase == MonitorPhase.AUTO_BREAK
    val isBreakMode = state.phase == MonitorPhase.REST_BREAK ||
        state.phase == MonitorPhase.BREAK_PRE_ALERT ||
        state.phase == MonitorPhase.BREAK_OVERDUE_COUNTDOWN ||
        state.phase == MonitorPhase.BREAK_ALARM
    val isPermissionAway = state.phase == MonitorPhase.PERMISSION_AWAY

    val activeProfile = profiles.firstOrNull { it.id == settings.activeProfileId } ?: profiles.firstOrNull()
    var showProfileMenu by remember { mutableStateOf(false) }
    var showPermissionDialog by remember { mutableStateOf(false) }

    val cameraHeight = when (settings.cameraSize) {
        CameraSize.SMALL -> 136.dp
        CameraSize.MEDIUM -> 192.dp
        CameraSize.LARGE -> 264.dp
    }

    val permissionQuotaMin = (state.permissionQuotaRemainingSec / 60L).coerceAtLeast(0L)
    val canAskPermission = isSessionActive && !isPermissionAway && state.permissionQuotaRemainingSec > 0L

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 8.dp)
                .padding(bottom = if (state.touchLocked) 64.dp else 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
            ) {
                // Compact Top Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Box {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier
                                    .clickable(enabled = !state.touchLocked) { showProfileMenu = true }
                                    .testTag("active_profile_chip")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ChildCare,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = activeProfile?.name ?: "Bé học chăm",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        maxLines = 1
                                    )
                                }
                            }
                            DropdownMenu(
                                expanded = showProfileMenu,
                                onDismissRequest = { showProfileMenu = false }
                            ) {
                                profiles.forEach { profile ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = profile.name,
                                                fontWeight = if (profile.id == activeProfile?.id) FontWeight.Bold else FontWeight.Normal
                                            )
                                        },
                                        leadingIcon = { Icon(Icons.Rounded.ChildCare, contentDescription = null) },
                                        onClick = {
                                            onSelectProfile(profile.id)
                                            showProfileMenu = false
                                        }
                                    )
                                }
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                        IconButton(
                            onClick = onCycleThemeMode,
                            enabled = !state.touchLocked,
                            modifier = Modifier.testTag("theme_toggle_button")
                        ) {
                            Icon(
                                imageVector = when (settings.themeMode) {
                                    ThemeMode.LIGHT -> Icons.Rounded.LightMode
                                    ThemeMode.DARK -> Icons.Rounded.DarkMode
                                    ThemeMode.SYSTEM -> Icons.Rounded.BrightnessAuto
                                },
                                contentDescription = "Đổi giao diện: ${settings.themeMode.labelVi}",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        IconButton(
                            onClick = onToggleNightMode,
                            enabled = !state.touchLocked,
                            modifier = Modifier.testTag("night_mode_button")
                        ) {
                            Icon(
                                imageVector = if (settings.nightFocusMode) Icons.Rounded.LightMode else Icons.Rounded.Pause,
                                contentDescription = "Chế độ màn hình đêm",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = onToggleMute,
                            enabled = !state.touchLocked,
                            modifier = Modifier.testTag("header_siren_mute_button")
                        ) {
                            Icon(
                                imageVector = if (state.sirenMutedByUser) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                                contentDescription = stringResource(R.string.cd_siren_status),
                                tint = if (state.sirenActive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                // Active schedule pill
                AnimatedVisibility(visible = state.activeScheduleLabel != null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Schedule,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Lịch học: ${state.activeScheduleLabel.orEmpty()}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                }

                // Reminder / Water / Break toast banner
                AnimatedVisibility(visible = state.reminderBannerVi != null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 12.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = state.reminderBannerVi.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = onDismissReminderBanner) {
                                Icon(Icons.Rounded.Close, "Đóng", tint = MaterialTheme.colorScheme.onTertiaryContainer)
                            }
                        }
                    }
                }

                // Saved session confirmation banner
                AnimatedVisibility(visible = state.lastSessionSavedBanner != null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 12.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = state.lastSessionSavedBanner.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = onDismissSavedBanner) {
                                Icon(Icons.Rounded.Close, "Đóng", tint = MaterialTheme.colorScheme.onPrimaryContainer)
                            }
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))

                // Resizable Camera Preview Panel (shows "Cô Sương đang xem" badge)
                if (!isBreakMode && !isPermissionAway) {
                    CameraPreviewPanel(
                        state = state,
                        previewView = previewView,
                        onRequestPermission = onRequestPermission,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(cameraHeight)
                    )
                }

                Spacer(Modifier.height(8.dp))

                // Compact Hero Timer + Status Banner combined so everything fits on one screen
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 2.dp
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = when {
                                        isPaused -> "ĐANG TẠM NGHỈ"
                                        isAutoBreak -> "NGHỈ TỰ ĐỘNG"
                                        isSessionActive -> "${state.facePresenceState.labelVi.uppercase()} • ${settings.lastSubject.uppercase()}"
                                        else -> "SẴN SÀNG • ${settings.lastSubject.uppercase()}"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = when {
                                        state.phase == MonitorPhase.ABSENT_ALARM -> MaterialTheme.colorScheme.error
                                        state.phase == MonitorPhase.ABSENT_WARNING -> MaterialTheme.colorScheme.tertiary
                                        isAutoBreak -> MaterialTheme.colorScheme.secondary
                                        isSessionActive -> MaterialTheme.colorScheme.primary
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = Formatters.formatClock(state.studyDurationSec),
                                    fontFamily = JetBrainsMono,
                                    fontSize = 38.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = when {
                                        isPaused -> MaterialTheme.colorScheme.onSurfaceVariant
                                        isAutoBreak -> MaterialTheme.colorScheme.secondary
                                        else -> MaterialTheme.colorScheme.primary
                                    }
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Rounded.Star, null, tint = Color(0xFFF59E0B), modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(3.dp))
                                    Text(
                                        text = "${state.starsPreview} sao",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Text(
                                    text = "Quét ${"%.1f".format(settings.faceScanIntervalSec)}s/lần",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (settings.targetMinutes > 0) {
                                    Text(
                                        text = "Mục tiêu ${state.studyDurationSec / 60}/${settings.targetMinutes}p",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (state.goalReached) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        if (settings.targetMinutes > 0) {
                            Spacer(Modifier.height(4.dp))
                            val goalSec = settings.targetMinutes * 60f
                            LinearProgressIndicator(
                                progress = { (state.studyDurationSec / goalSec).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                                color = if (state.goalReached) Color(0xFF10B981) else MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.surfaceVariant
                            )
                        }

                        if (state.cycleModeActive || settings.autoCycleEnabled) {
                            Spacer(Modifier.height(5.dp))
                            Text(
                                text = if (isAutoBreak) {
                                    "Nghỉ tự động còn: ${Formatters.formatClock(state.cycleRemainingSec)}"
                                } else {
                                    "Chu kỳ học còn: ${Formatters.formatClock(state.cycleRemainingSec)} (nghỉ ${settings.cycleBreakMinutes}p)"
                                },
                                fontFamily = JetBrainsMono,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.secondary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            MetricChip("Nghỉ", Formatters.formatCompactDuration(state.breakDurationSec), Modifier.weight(1f))
                            MetricChip("Rời chỗ", "${state.absentAlertCount}", Modifier.weight(1f), highlight = state.absentAlertCount > 0)
                            MetricChip("Xin phép", "${state.permissionCount}", Modifier.weight(1f))
                            MetricChip("Che cam", "${state.cameraInterruptCount}", Modifier.weight(1f))
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))

                // PRIMARY ACTION BUTTONS (ALWAYS ABOVE THE FOLD)
                if (!isSessionActive) {
                    Button(
                        onClick = onStart,
                        enabled = !state.touchLocked,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .testTag("start_session_button"),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, null, Modifier.size(24.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.btn_start),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                } else {
                    // Prominent Xin phép + Nghỉ giải lao row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { showPermissionDialog = true },
                            enabled = !state.touchLocked && canAskPermission,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.tertiary,
                                contentColor = MaterialTheme.colorScheme.onTertiary
                            ),
                            modifier = Modifier
                                .weight(1.15f)
                                .height(50.dp)
                                .testTag("permission_request_button"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Rounded.DirectionsWalk, null, Modifier.size(20.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = if (state.permissionQuotaRemainingSec <= 0L) "Hết lượt xin phép" else "XIN PHÉP (${permissionQuotaMin}p)",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        FilledTonalButton(
                            onClick = onStartRestBreak,
                            enabled = !state.touchLocked && !isBreakMode && !isPermissionAway,
                            modifier = Modifier
                                .weight(1f)
                                .height(50.dp)
                                .testTag("start_rest_break_button"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Rounded.Coffee, null, Modifier.size(19.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = "Nghỉ ${settings.breakDurationMinutes}p",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    // Pause / Resume + End row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (isPaused) {
                            Button(
                                onClick = onResume,
                                enabled = !state.touchLocked,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("resume_session_button"),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.btn_resume), style = MaterialTheme.typography.labelLarge)
                            }
                        } else {
                            OutlinedButton(
                                onClick = onPause,
                                enabled = !state.touchLocked,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("pause_session_button"),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Rounded.Pause, null, Modifier.size(20.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.btn_pause), style = MaterialTheme.typography.labelLarge)
                            }
                        }

                        Button(
                            onClick = onEnd,
                            enabled = !state.touchLocked,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("end_session_button"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Rounded.Stop, null, Modifier.size(20.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.btn_end), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))

                // Detailed Status Banner & Pill Strip
                StatusBannerCard(state = state, settings = settings)

                Spacer(Modifier.height(8.dp))

                MonitorStatusPillStrip(state = state)

                Spacer(Modifier.height(8.dp))

                // Secondary Controls Row (includes subtle non-intrusive Touch Lock trigger!)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onToggleMute,
                        enabled = !state.touchLocked,
                        modifier = Modifier.weight(1f).height(48.dp).testTag("mute_siren_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(
                            if (state.sirenMutedByUser) Icons.Rounded.VolumeUp else Icons.Rounded.VolumeOff,
                            null,
                            Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            if (state.sirenMutedByUser) "Bật còi" else "Tắt còi",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1
                        )
                    }
                    OutlinedButton(
                        onClick = onTestSiren5s,
                        enabled = !state.touchLocked,
                        modifier = Modifier.weight(1f).height(48.dp).testTag("test_siren_5s_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.NotificationsActive, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            if (state.sirenTestSecondsLeft > 0) "Dừng (${state.sirenTestSecondsLeft}s)" else "Thử còi",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1
                        )
                    }
                    OutlinedButton(
                        onClick = onToggleTouchLock,
                        enabled = !state.touchLocked,
                        modifier = Modifier.weight(1f).height(48.dp).testTag("touch_lock_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.Lock, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Khóa chạm", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                }

                Spacer(Modifier.height(10.dp))

                // Quick Subject & Goal Picker chips (scrollable below fold)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StudySubjects.defaults.forEach { subject ->
                        FilterChip(
                            selected = settings.lastSubject == subject,
                            enabled = !state.touchLocked,
                            onClick = { onSelectSubject(subject) },
                            label = { Text(subject, style = MaterialTheme.typography.labelMedium) }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(0 to "Không giới hạn", 25 to "25 phút", 45 to "45 phút", 60 to "60 phút", 90 to "90 phút").forEach { (mins, label) ->
                        FilterChip(
                            selected = settings.targetMinutes == mins,
                            enabled = !state.touchLocked,
                            onClick = { onSelectTargetMinutes(mins) },
                            label = { Text(label, style = MaterialTheme.typography.labelMedium) }
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))

                // Posture & Eye Telemetry Card (clearly indicates toggle status!)
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 1.dp
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Rounded.AccessibilityNew,
                                    stringResource(R.string.cd_posture_status),
                                    tint = if (settings.postureMonitoringEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = if (settings.postureMonitoringEnabled) "Tư thế & mắt (Đang bật)" else "Tư thế & mắt (Đang tắt)",
                                    style = MaterialTheme.typography.titleSmall
                                )
                            }
                            if (settings.postureMonitoringEnabled) {
                                TextButton(
                                    onClick = onCalibratePosture,
                                    enabled = !state.touchLocked,
                                    modifier = Modifier.testTag("calibrate_posture_button")
                                ) {
                                    Icon(Icons.Rounded.Tune, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.btn_calibrate_posture))
                                }
                            }
                        }

                        if (!settings.postureMonitoringEnabled) {
                            Text(
                                text = "Đang tắt để tiết kiệm pin. Phụ huynh có thể bật trong Cài đặt → Giám sát tư thế.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            val snap = state.latestSnapshot
                            val pitchDrop = (activeProfile?.calibratedPitchOffsetDeg ?: settings.calibratedPitchOffsetDeg) - snap.headEulerAngleX
                            val rollAbs = abs(snap.headEulerAngleZ)
                            val distPercent = (snap.largestFaceWidthRatio * 100f).toInt()
                            val eyesAvg = if (snap.leftEyeOpenProb != null && snap.rightEyeOpenProb != null) {
                                (((snap.leftEyeOpenProb + snap.rightEyeOpenProb) / 2f) * 100f).toInt()
                            } else null

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TelemetryMiniTile("Cúi đầu", if (snap.faceCount > 0) "${pitchDrop.toInt()}°" else "--", Modifier.weight(1f))
                                TelemetryMiniTile("Nghiêng", if (snap.faceCount > 0) "${rollAbs.toInt()}°" else "--", Modifier.weight(1f))
                                TelemetryMiniTile("Gần cam", if (snap.faceCount > 0) "$distPercent%" else "--", Modifier.weight(1f))
                                TelemetryMiniTile("Mở mắt", if (snap.faceCount > 0 && eyesAvg != null) "$eyesAvg%" else "--", Modifier.weight(1f))
                            }

                            AnimatedVisibility(visible = state.calibrationMessage != null) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = state.calibrationMessage.orEmpty(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(onClick = onDismissCalibration) { Text("OK") }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
            }
        }

        // DEDICATED FULL-SCREEN BREAK MODE (Section V)
        if (isBreakMode) {
            RestBreakOverlay(
                state = state,
                settings = settings,
                previewView = previewView,
                onRequestPermission = onRequestPermission,
                onEndEarly = onEndRestBreakEarly,
            )
        }

        // DEDICATED FULL-SCREEN PERMISSION AWAY (Section VI)
        if (isPermissionAway) {
            PermissionAwayOverlay(
                state = state,
                onConfirmReturn = onConfirmPermissionReturn,
            )
        }

        // Night Focus Mode ultra-low-glare overlay (preserved)
        if (settings.nightFocusMode && !isBreakMode && !isPermissionAway) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF050808))
                    .padding(28.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    val dotColor = when {
                        state.phase == MonitorPhase.ABSENT_ALARM -> Color(0xFFEF4444)
                        state.phase == MonitorPhase.CAMERA_INTERRUPTED -> Color(0xFFA78BFA)
                        state.phase == MonitorPhase.ABSENT_WARNING -> Color(0xFFF59E0B)
                        state.phase == MonitorPhase.STUDYING -> Color(0xFF14B8A6)
                        else -> Color(0xFF64748B)
                    }
                    Box(modifier = Modifier.size(18.dp).clip(CircleShape).background(dotColor))
                    Spacer(Modifier.height(18.dp))
                    Text(
                        text = Formatters.formatClock(state.studyDurationSec),
                        fontFamily = JetBrainsMono,
                        fontSize = 54.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF94A3B8)
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = state.statusHeadlineVi,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color(0xFF64748B),
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(32.dp))
                    OutlinedButton(
                        onClick = onToggleNightMode,
                        modifier = Modifier.height(48.dp).testTag("exit_night_mode_button")
                    ) {
                        Icon(Icons.Rounded.LightMode, null, tint = Color(0xFF94A3B8))
                        Spacer(Modifier.width(8.dp))
                        Text("Thoát chế độ đêm", color = Color(0xFF94A3B8))
                    }
                }
            }
        }

        // THIN NON-INTRUSIVE TOUCH LOCK BAR (keeps camera & clock 100% visible, NO center popup!)
        if (state.touchLocked && !isBreakMode && !isPermissionAway) {
            // Invisible click absorber leaving the locked bar clickable
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() },
                        onClick = {}
                    )
            )
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.inverseSurface,
                tonalElevation = 6.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(
                            Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.inverseOnSurface,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Đã khóa cảm ứng • Giám sát vẫn chạy",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.inverseOnSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    TextButton(
                        onClick = onRequestTouchUnlock,
                        modifier = Modifier.height(48.dp).testTag("unlock_touch_button")
                    ) {
                        Icon(
                            Icons.Rounded.LockOpen,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.inversePrimary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (settings.isPinEnabled) "Mở khóa (PIN)" else "Mở khóa",
                            color = MaterialTheme.colorScheme.inversePrimary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }

    // 5-Reason Permission Request Modal
    if (showPermissionDialog) {
        AlertDialog(
            onDismissRequest = { showPermissionDialog = false },
            title = {
                Text(
                    text = "Xin phép rời bàn học",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Tối đa 10 phút/lần • Còn $permissionQuotaMin phút trong hạn mức 30 phút buổi này.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    PermissionReason.entries.forEach { reason ->
                        FilledTonalButton(
                            onClick = {
                                showPermissionDialog = false
                                onStartPermissionRequest(reason.labelVi)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("permission_reason_${reason.code}"),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text(
                                text = reason.labelVi,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showPermissionDialog = false }) { Text("Đóng") }
            }
        )
    }
}

@Composable
private fun RestBreakOverlay(
    state: MonitorUiState,
    settings: StudySettings,
    previewView: PreviewView,
    onRequestPermission: () -> Unit,
    onEndEarly: () -> Unit,
) {
    val isPreAlert = state.phase == MonitorPhase.BREAK_PRE_ALERT
    val isOverdue = state.phase == MonitorPhase.BREAK_OVERDUE_COUNTDOWN
    val isAlarm = state.phase == MonitorPhase.BREAK_ALARM
    val showCamera = isPreAlert || isOverdue || isAlarm

    val bgColor = when {
        isAlarm -> MaterialTheme.colorScheme.errorContainer
        isOverdue || isPreAlert -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.secondaryContainer
    }
    val fgColor = when {
        isAlarm -> MaterialTheme.colorScheme.onErrorContainer
        isOverdue || isPreAlert -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onSecondaryContainer
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = bgColor
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = if (isAlarm || isOverdue) Icons.Rounded.NotificationsActive else Icons.Rounded.Coffee,
                contentDescription = null,
                tint = fgColor,
                modifier = Modifier.size(44.dp)
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = when {
                    isAlarm -> "HẾT GIỜ NGHỈ!"
                    isOverdue -> "ĐÃ HẾT GIỜ NGHỈ!"
                    isPreAlert -> "CHUẨN BỊ QUAY LẠI HỌC"
                    else -> "NGHỈ GIẢI LAO"
                },
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.ExtraBold,
                color = fgColor,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("rest_break_title")
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = if (isOverdue) {
                    "${state.breakOverdueRemainingSec}s"
                } else {
                    Formatters.formatClock(state.restBreakRemainingSec)
                },
                fontFamily = JetBrainsMono,
                fontSize = 64.sp,
                fontWeight = FontWeight.Bold,
                color = fgColor,
                modifier = Modifier.testTag("rest_break_countdown")
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = when {
                    isAlarm -> "Chưa thấy con quay lại bàn học — ngồi vào khung hình để tắt còi ngay."
                    isOverdue -> "Đang đếm thêm 10 giây trước khi hú còi. Con ngồi vào bàn để tự tắt chuông!"
                    isPreAlert -> "Chuông đang tăng dần âm lượng. Camera đã bật — thấy mặt con là tiếp tục học ngay!"
                    else -> "Camera đang tắt để tiết kiệm pin. Thư giãn mắt và nghỉ ngơi nhé."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = fgColor.copy(alpha = 0.88f),
                textAlign = TextAlign.Center
            )

            if (showCamera) {
                Spacer(Modifier.height(18.dp))
                CameraPreviewPanel(
                    state = state,
                    previewView = previewView,
                    onRequestPermission = onRequestPermission,
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 360.dp)
                        .height(190.dp)
                )
            }

            if (settings.allowEarlyBreakEnd || isAlarm) {
                Spacer(Modifier.height(28.dp))
                Button(
                    onClick = onEndEarly,
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 320.dp)
                        .height(54.dp)
                        .testTag("end_break_early_button"),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Icon(Icons.Rounded.PlayArrow, null, Modifier.size(22.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (isAlarm) "Quay lại học ngay" else "Kết thúc nghỉ sớm",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun PermissionAwayOverlay(
    state: MonitorUiState,
    onConfirmReturn: () -> Unit,
) {
    val expired = state.permissionExpired
    val bgColor = if (expired) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.tertiaryContainer
    val fgColor = if (expired) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = bgColor
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = if (expired) Icons.Rounded.NotificationsActive else Icons.Rounded.DirectionsWalk,
                contentDescription = null,
                tint = fgColor,
                modifier = Modifier.size(48.dp)
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = if (expired) "Đã hết thời gian xin phép!" else "ĐANG XIN PHÉP",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.ExtraBold,
                color = fgColor,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("permission_overlay_title")
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = state.permissionActiveReason.orEmpty(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = fgColor.copy(alpha = 0.9f),
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(16.dp))
            Text(
                text = if (expired) {
                    "+${Formatters.formatClock(state.permissionOvertimeSec)}"
                } else {
                    Formatters.formatClock(state.permissionRemainingSec)
                },
                fontFamily = JetBrainsMono,
                fontSize = 62.sp,
                fontWeight = FontWeight.Bold,
                color = fgColor,
                modifier = Modifier.testTag("permission_countdown")
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (expired) {
                    "Quá hạn — đồng hồ học vẫn đang tạm dừng. Toàn bộ thời gian thực tế sẽ được lưu lại."
                } else {
                    "Camera đang tắt • Đã dùng ${state.permissionUsedTotalSec / 60L}/30 phút hạn mức buổi học"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = fgColor.copy(alpha = 0.85f),
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(34.dp))
            Button(
                onClick = onConfirmReturn,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 340.dp)
                    .height(64.dp)
                    .testTag("permission_returned_button"),
                shape = RoundedCornerShape(20.dp)
            ) {
                Icon(Icons.Rounded.CheckCircle, null, Modifier.size(28.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "ĐÃ QUAY LẠI",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold
                )
            }
        }
    }
}

@Composable
private fun TelemetryMiniTile(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
            Text(
                text = value,
                fontFamily = JetBrainsMono,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
