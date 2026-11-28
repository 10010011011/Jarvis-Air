package com.example.ui.screens

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.CameraFront
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.outlined.PanTool
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.GestureType
import com.example.model.ModelDownloadState
import com.example.model.ServiceRuntimeState
import com.example.ui.PermissionSnapshot
import com.example.ui.theme.ClutchCrimson
import com.example.ui.theme.HudCyan
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TelemetryAmber
import com.example.ui.theme.VoiceViolet

@Composable
fun ControlScreen(
    runtimeState: ServiceRuntimeState,
    permissions: PermissionSnapshot,
    modelState: ModelDownloadState,
    enabledGestures: Set<GestureType>,
    onToggleTracking: () -> Unit,
    onToggleClutch: () -> Unit,
    onRequestCamera: () -> Unit,
    onRequestMic: () -> Unit,
    onRequestNotifications: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onFetchModel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "hero_card") {
                HudControlHeroCard(
                    runtimeState = runtimeState,
                    coreReady = permissions.coreReady,
                    onToggleTracking = onToggleTracking,
                    onToggleClutch = onToggleClutch,
                )
            }

            if (!runtimeState.statusError.isNullOrBlank()) {
                item(key = "error_banner") {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, ClutchCrimson.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = runtimeState.statusError,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }
            }

            item(key = "readiness_header") {
                SectionLabel(text = stringResource(R.string.section_permissions))
            }

            item(key = "perm_camera") {
                ReadinessItemCard(
                    icon = Icons.Filled.CameraFront,
                    title = stringResource(R.string.perm_camera_title),
                    description = stringResource(R.string.perm_camera_desc),
                    isReady = permissions.cameraGranted,
                    actionLabel = stringResource(R.string.btn_grant),
                    testTag = "grant_camera_button",
                    onAction = onRequestCamera,
                )
            }

            item(key = "perm_accessibility") {
                ReadinessItemCard(
                    icon = Icons.Filled.AccessibilityNew,
                    title = stringResource(R.string.perm_accessibility_title),
                    description = stringResource(R.string.perm_accessibility_desc),
                    isReady = permissions.accessibilityEnabled,
                    actionLabel = stringResource(R.string.btn_enable),
                    testTag = "enable_accessibility_button",
                    onAction = onOpenAccessibilitySettings,
                )
            }

            item(key = "perm_mic") {
                ReadinessItemCard(
                    icon = Icons.Filled.Mic,
                    title = stringResource(R.string.perm_mic_title),
                    description = stringResource(R.string.perm_mic_desc),
                    isReady = permissions.micGranted,
                    actionLabel = stringResource(R.string.btn_grant),
                    testTag = "grant_mic_button",
                    onAction = onRequestMic,
                )
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                item(key = "perm_notifications") {
                    ReadinessItemCard(
                        icon = Icons.Filled.Notifications,
                        title = stringResource(R.string.perm_notification_title),
                        description = stringResource(R.string.perm_notification_desc),
                        isReady = permissions.notificationsGranted,
                        actionLabel = stringResource(R.string.btn_grant),
                        testTag = "grant_notifications_button",
                        onAction = onRequestNotifications,
                    )
                }
            }

            item(key = "perm_overlay") {
                ReadinessItemCard(
                    icon = Icons.Filled.Layers,
                    title = stringResource(R.string.perm_overlay_title),
                    description = stringResource(R.string.perm_overlay_desc),
                    isReady = permissions.overlayGranted || permissions.accessibilityEnabled,
                    actionLabel = stringResource(R.string.btn_enable),
                    testTag = "enable_overlay_button",
                    onAction = onOpenOverlaySettings,
                )
            }

            item(key = "perm_model") {
                ModelReadinessCard(
                    modelState = modelState,
                    onFetchModel = onFetchModel,
                )
            }

            item(key = "voice_header") {
                Spacer(modifier = Modifier.height(4.dp))
                SectionLabel(text = stringResource(R.string.section_voice_commands))
            }

            item(key = "voice_card") {
                VoiceCommandReferenceCard(
                    lastTranscript = runtimeState.lastVoiceTranscript,
                    lastAction = runtimeState.lastVoiceAction,
                )
            }

            item(key = "gestures_header") {
                Spacer(modifier = Modifier.height(4.dp))
                SectionLabel(text = stringResource(R.string.section_gestures))
            }

            items(GestureType.entries, key = { it.name }) { gesture ->
                GestureReferenceRow(
                    gesture = gesture,
                    enabled = gesture in enabledGestures,
                )
            }

            item(key = "bottom_spacer") {
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun HudControlHeroCard(
    runtimeState: ServiceRuntimeState,
    coreReady: Boolean,
    onToggleTracking: () -> Unit,
    onToggleClutch: () -> Unit,
) {
    val accentColor = when {
        runtimeState.isVoiceListening -> VoiceViolet
        runtimeState.isPausedByClutch -> ClutchCrimson
        runtimeState.isTrackingActive -> HudCyan
        else -> MaterialTheme.colorScheme.outline
    }

    val statusLabel = when {
        runtimeState.isPausedByClutch -> stringResource(R.string.status_engine_paused)
        runtimeState.isTrackingActive -> stringResource(R.string.status_engine_online)
        else -> stringResource(R.string.status_engine_standby)
    }

    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.radialGradient(
                        colors = listOf(accentColor.copy(alpha = 0.14f), Color.Transparent),
                        radius = 520f,
                    ),
                )
                .padding(18.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(accentColor),
                        )
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = accentColor,
                        )
                    }

                    if (runtimeState.isTrackingActive) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Text(
                                text = "${runtimeState.fps} FPS",
                                style = MaterialTheme.typography.labelMedium,
                                color = HudCyan,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = if (runtimeState.isTrackingActive) {
                            "Active state: ${runtimeState.activeGestureLabel}"
                        } else {
                            stringResource(R.string.app_tagline)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // HUD Color Legend strip (minimal, zero clutter)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    HudDotLegend(color = HudCyan, label = "Hover")
                    HudDotLegend(color = SignalEmerald, label = "Grab")
                    HudDotLegend(color = TelemetryAmber, label = "Scroll")
                    HudDotLegend(color = VoiceViolet, label = "Voice")
                    HudDotLegend(color = ClutchCrimson, label = "Paused")
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onToggleTracking,
                        enabled = runtimeState.isTrackingActive || coreReady,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (runtimeState.isTrackingActive) ClutchCrimson else HudCyan,
                            contentColor = if (runtimeState.isTrackingActive) {
                                MaterialTheme.colorScheme.onError
                            } else {
                                MaterialTheme.colorScheme.onPrimary
                            },
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .testTag("toggle_tracking_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PowerSettingsNew,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (runtimeState.isTrackingActive) {
                                stringResource(R.string.action_stop_tracking)
                            } else {
                                stringResource(R.string.action_engage_tracking)
                            },
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }

                    AnimatedVisibility(
                        visible = runtimeState.isTrackingActive,
                        enter = fadeIn(spring(stiffness = Spring.StiffnessMediumLow)),
                    ) {
                        OutlinedButton(
                            onClick = onToggleClutch,
                            border = BorderStroke(1.dp, accentColor.copy(alpha = 0.6f)),
                            modifier = Modifier
                                .height(50.dp)
                                .testTag("toggle_clutch_button"),
                        ) {
                            Icon(
                                imageVector = if (runtimeState.isPausedByClutch) {
                                    Icons.Filled.PlayArrow
                                } else {
                                    Icons.Filled.Pause
                                },
                                contentDescription = null,
                                tint = accentColor,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (runtimeState.isPausedByClutch) {
                                    stringResource(R.string.notification_action_resume)
                                } else {
                                    stringResource(R.string.notification_action_pause)
                                },
                                color = accentColor,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HudDotLegend(color: Color, label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = HudCyan,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}

@Composable
private fun ReadinessItemCard(
    icon: ImageVector,
    title: String,
    description: String,
    isReady: Boolean,
    actionLabel: String,
    testTag: String,
    onAction: () -> Unit,
) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(
            width = 1.dp,
            color = if (isReady) SignalEmerald.copy(alpha = 0.28f) else MaterialTheme.colorScheme.outline,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                color = if (isReady) {
                    MaterialTheme.colorScheme.secondaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.size(42.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (isReady) SignalEmerald else HudCyan,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (isReady) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = stringResource(R.string.btn_ready),
                        tint = SignalEmerald,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.btn_ready),
                        style = MaterialTheme.typography.labelMedium,
                        color = SignalEmerald,
                    )
                }
            } else {
                OutlinedButton(
                    onClick = onAction,
                    border = BorderStroke(1.dp, HudCyan.copy(alpha = 0.6f)),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag(testTag),
                ) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = HudCyan,
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelReadinessCard(
    modelState: ModelDownloadState,
    onFetchModel: () -> Unit,
) {
    val isReady = modelState is ModelDownloadState.Ready
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(
            width = 1.dp,
            color = if (isReady) SignalEmerald.copy(alpha = 0.28f) else TelemetryAmber.copy(alpha = 0.4f),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    color = if (isReady) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.tertiaryContainer
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.size(42.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.Memory,
                            contentDescription = null,
                            tint = if (isReady) SignalEmerald else TelemetryAmber,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.perm_model_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    val subtitle = when (modelState) {
                        ModelDownloadState.Checking -> "Inspecting local hand model..."
                        is ModelDownloadState.Ready -> modelState.sourceLabel
                        ModelDownloadState.Missing -> stringResource(R.string.perm_model_desc)
                        is ModelDownloadState.Downloading ->
                            "Downloading hand_landmarker.task (${(modelState.progress * 100).toInt()}%)"
                        is ModelDownloadState.Error -> modelState.message
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                when (modelState) {
                    is ModelDownloadState.Ready -> {
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = stringResource(R.string.btn_ready),
                            tint = SignalEmerald,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    is ModelDownloadState.Downloading -> Unit
                    else -> {
                        OutlinedButton(
                            onClick = onFetchModel,
                            border = BorderStroke(1.dp, TelemetryAmber.copy(alpha = 0.65f)),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("fetch_model_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Download,
                                contentDescription = null,
                                tint = TelemetryAmber,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.btn_fetch),
                                color = TelemetryAmber,
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }

            if (modelState is ModelDownloadState.Downloading) {
                LinearProgressIndicator(
                    progress = { modelState.progress },
                    color = HudCyan,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                )
            }
        }
    }
}

@Composable
private fun VoiceCommandReferenceCard(
    lastTranscript: String,
    lastAction: String,
) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, VoiceViolet.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.RecordVoiceOver,
                    contentDescription = null,
                    tint = VoiceViolet,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Hold Shaka 0.3s, then speak:",
                    style = MaterialTheme.typography.titleSmall,
                    color = VoiceViolet,
                )
            }
            VoiceCommandBullet("\"Jarvis\"", "Releases mic (200ms) -> Launches Gemini listening mode")
            VoiceCommandBullet("\"Open [App / Alias]\"", "Fuzzy-matches custom nicknames & installed apps")
            VoiceCommandBullet("\"Clear background\"", "Opens Recents -> Clear All -> Relaunches current app")

            if (lastTranscript.isNotBlank() || lastAction.isNotBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        if (lastTranscript.isNotBlank()) {
                            Text(
                                text = "HEARD: \"$lastTranscript\"",
                                style = MaterialTheme.typography.labelMedium,
                                color = VoiceViolet,
                            )
                        }
                        if (lastAction.isNotBlank()) {
                            Text(
                                text = lastAction,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceCommandBullet(command: String, detail: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = command,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.width(142.dp),
        )
        Text(
            text = detail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun GestureReferenceRow(
    gesture: GestureType,
    enabled: Boolean,
) {
    val dotColor = when (gesture) {
        GestureType.INDEX_POINT, GestureType.PALM_PUSH_HOME, GestureType.PALM_SWIPE_RECENTS,
        GestureType.THUMB_FLICK_BACK -> HudCyan
        GestureType.QUICK_PINCH, GestureType.PINCH_LONG_PRESS, GestureType.CLOSED_FIST_DRAG,
        GestureType.OK_SCREENSHOT -> SignalEmerald
        GestureType.TWO_FINGER_SCROLL, GestureType.THREE_FINGER_VOLUME -> TelemetryAmber
        GestureType.SHAKA_VOICE -> VoiceViolet
        GestureType.PALM_CLUTCH -> ClutchCrimson
    }

    Card(
        shape = MaterialTheme.shapes.small,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer.copy(
                alpha = if (enabled) 1f else 0.45f,
            ),
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(if (enabled) dotColor else MaterialTheme.colorScheme.outline),
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = gesture.gestureCue,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (gesture.isExtraPractical) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                text = "PLUS",
                                style = MaterialTheme.typography.labelSmall,
                                color = HudCyan,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
                Text(
                    text = "${gesture.displayName} — ${gesture.actionSummary}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = Icons.Outlined.PanTool,
                contentDescription = null,
                tint = if (enabled) dotColor.copy(alpha = 0.8f) else MaterialTheme.colorScheme.outline,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
