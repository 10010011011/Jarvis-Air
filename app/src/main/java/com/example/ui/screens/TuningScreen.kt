package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.GestureType
import com.example.model.TrackingSettings
import com.example.ui.theme.CarbonOutline
import com.example.ui.theme.HudCyan
import com.example.ui.theme.SignalEmerald
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@Composable
fun TuningScreen(
    settings: TrackingSettings,
    onUpdateSettings: ((TrackingSettings) -> TrackingSettings) -> Unit,
    onToggleGesture: (GestureType, Boolean) -> Unit,
    onResetDefaults: () -> Unit,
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
            item(key = "header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.tuning_title),
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.tuning_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(
                        onClick = onResetDefaults,
                        modifier = Modifier.testTag("reset_tuning_button"),
                    ) {
                        Text(stringResource(R.string.tuning_reset))
                    }
                }
            }

            item(key = "ergonomic_box") {
                TuningCard(title = "ERGONOMIC INNER BOX MAPPING") {
                    InnerBoxVisualizer(
                        insetX = settings.innerBoxInsetX,
                        insetY = settings.innerBoxInsetY,
                    )
                    LabeledSlider(
                        label = "Horizontal Margin (Reach Gain)",
                        valueLabel = "${(settings.innerBoxInsetX * 100).toInt()}%",
                        value = settings.innerBoxInsetX,
                        valueRange = 0.08f..0.34f,
                        onValueChange = { v -> onUpdateSettings { it.copy(innerBoxInsetX = v) } },
                    )
                    LabeledSlider(
                        label = "Vertical Margin (Reach Gain)",
                        valueLabel = "${(settings.innerBoxInsetY * 100).toInt()}%",
                        value = settings.innerBoxInsetY,
                        valueRange = 0.08f..0.34f,
                        onValueChange = { v -> onUpdateSettings { it.copy(innerBoxInsetY = v) } },
                    )
                }
            }

            item(key = "stability") {
                TuningCard(title = "STABILITY (ANTI-SHAKE)") {
                    Text(
                        text = "Stability Radius is a soft leash: the cursor stays perfectly still until " +
                            "your hand moves further than the radius, then glides along. It removes shake " +
                            "without snapping to a grid, so precision is kept.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    LabeledSlider(
                        label = "Stability Radius",
                        valueLabel = if (settings.stickyRadiusDp < 0.5f) {
                            "Off"
                        } else {
                            String.format(Locale.US, "%.0f dp", settings.stickyRadiusDp)
                        },
                        value = settings.stickyRadiusDp,
                        valueRange = 0f..16f,
                        onValueChange = { v -> onUpdateSettings { it.copy(stickyRadiusDp = v) } },
                    )
                }
            }

            item(key = "one_euro") {
                TuningCard(title = "ONE EURO FILTER SMOOTHING") {
                    LabeledSlider(
                        label = "Jitter Damping (Min Cutoff)",
                        valueLabel = String.format(Locale.US, "%.2f Hz", settings.oneEuroMinCutoff),
                        value = settings.oneEuroMinCutoff,
                        valueRange = 0.3f..3.0f,
                        onValueChange = { v -> onUpdateSettings { it.copy(oneEuroMinCutoff = v) } },
                    )
                    LabeledSlider(
                        label = "Fast-Flick Responsiveness (Beta)",
                        valueLabel = String.format(Locale.US, "%.0f", settings.oneEuroBeta),
                        value = settings.oneEuroBeta,
                        valueRange = 2f..40f,
                        onValueChange = { v -> onUpdateSettings { it.copy(oneEuroBeta = v) } },
                    )
                }
            }

            item(key = "range_and_click") {
                TuningCard(title = "DETECTION RANGE & CLICKING") {
                    LabeledSlider(
                        label = "Close-Range Detection (hand near screen)",
                        valueLabel = if (settings.closeRangePadding < 0.02f) {
                            "Off"
                        } else {
                            "${(settings.closeRangePadding * 100).roundToInt()}%"
                        },
                        value = settings.closeRangePadding,
                        valueRange = 0f..0.45f,
                        onValueChange = { v -> onUpdateSettings { it.copy(closeRangePadding = v) } },
                    )
                    LabeledSlider(
                        label = "Dwell Click (hold pointing still to click)",
                        valueLabel = if (settings.dwellClickMs <= 0L) {
                            "Off"
                        } else {
                            String.format(Locale.US, "%.1f s", settings.dwellClickMs / 1000f)
                        },
                        value = settings.dwellClickMs.toFloat(),
                        valueRange = 0f..2500f,
                        onValueChange = { v ->
                            onUpdateSettings {
                                it.copy(dwellClickMs = if (v < 400f) 0L else v.roundToLong().coerceAtLeast(500L))
                            }
                        },
                    )
                }
            }

            item(key = "timers") {
                TuningCard(title = "HOLD & COOLDOWN TIMERS") {
                    LabeledSlider(
                        label = "Pinch Long-Press Hold",
                        valueLabel = "${settings.pinchLongPressMs} ms",
                        value = settings.pinchLongPressMs.toFloat(),
                        valueRange = 300f..800f,
                        onValueChange = { v ->
                            onUpdateSettings { it.copy(pinchLongPressMs = v.roundToLong()) }
                        },
                    )
                    LabeledSlider(
                        label = "OK Sign Screenshot Hold",
                        valueLabel = "${settings.okHoldMs} ms",
                        value = settings.okHoldMs.toFloat(),
                        valueRange = 300f..1000f,
                        onValueChange = { v ->
                            onUpdateSettings { it.copy(okHoldMs = v.roundToLong()) }
                        },
                    )
                    LabeledSlider(
                        label = "Shaka Voice Trigger Hold",
                        valueLabel = "${settings.shakaHoldMs} ms",
                        value = settings.shakaHoldMs.toFloat(),
                        valueRange = 200f..700f,
                        onValueChange = { v ->
                            onUpdateSettings { it.copy(shakaHoldMs = v.roundToLong()) }
                        },
                    )
                    LabeledSlider(
                        label = "Open Palm Clutch Hold",
                        valueLabel = String.format(Locale.US, "%.1f s", settings.clutchHoldMs / 1000f),
                        value = settings.clutchHoldMs.toFloat(),
                        valueRange = 900f..2200f,
                        onValueChange = { v ->
                            onUpdateSettings { it.copy(clutchHoldMs = v.roundToLong()) }
                        },
                    )
                    LabeledSlider(
                        label = "Action Cooldown",
                        valueLabel = "${settings.gestureCooldownMs} ms",
                        value = settings.gestureCooldownMs.toFloat(),
                        valueRange = 300f..1000f,
                        onValueChange = { v ->
                            onUpdateSettings { it.copy(gestureCooldownMs = v.roundToLong()) }
                        },
                    )
                }
            }

            item(key = "battery") {
                SwitchCard(
                    title = "Battery Saver",
                    subtitle = "Scans slowly while no hand is visible and turns the camera off with the screen",
                    checked = settings.batterySaver,
                    onCheckedChange = { enabled -> onUpdateSettings { it.copy(batterySaver = enabled) } },
                    tag = "battery_saver_switch",
                )
            }

            item(key = "haptics") {
                SwitchCard(
                    title = "Tactile Haptic Pulses",
                    subtitle = "Subtle vibration confirmation when gestures commit",
                    checked = settings.hapticsEnabled,
                    onCheckedChange = { enabled -> onUpdateSettings { it.copy(hapticsEnabled = enabled) } },
                    tag = "haptics_switch",
                )
            }

            item(key = "gesture_toggles_header") {
                Text(
                    text = "INDIVIDUAL GESTURE SWITCHES",
                    style = MaterialTheme.typography.labelMedium,
                    color = HudCyan,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            items(GestureType.entries, key = { "toggle_${it.name}" }) { gesture ->
                val enabled = gesture in settings.enabledGestures
                Card(
                    shape = MaterialTheme.shapes.small,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = gesture.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = gesture.gestureCue,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = enabled,
                            onCheckedChange = { onToggleGesture(gesture, it) },
                            modifier = Modifier.testTag("gesture_switch_${gesture.name.lowercase()}"),
                        )
                    }
                }
            }

            item(key = "bottom_pad") {
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun SwitchCard(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String,
) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                modifier = Modifier.testTag(tag),
            )
        }
    }
}

@Composable
private fun TuningCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = HudCyan,
            )
            content()
        }
    }
}

@Composable
private fun InnerBoxVisualizer(
    insetX: Float,
    insetY: Float,
) {
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(104.dp),
    ) {
        val outerStroke = Stroke(width = 2f)
        drawRoundRect(
            color = CarbonOutline,
            topLeft = Offset.Zero,
            size = size,
            cornerRadius = CornerRadius(18f, 18f),
            style = outerStroke,
        )
        val left = size.width * insetX
        val top = size.height * insetY
        val innerW = (size.width * (1f - 2f * insetX)).coerceAtLeast(10f)
        val innerH = (size.height * (1f - 2f * insetY)).coerceAtLeast(10f)

        drawRoundRect(
            color = HudCyan.copy(alpha = 0.14f),
            topLeft = Offset(left, top),
            size = Size(innerW, innerH),
            cornerRadius = CornerRadius(12f, 12f),
        )
        drawRoundRect(
            color = HudCyan,
            topLeft = Offset(left, top),
            size = Size(innerW, innerH),
            cornerRadius = CornerRadius(12f, 12f),
            style = Stroke(
                width = 3f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f),
            ),
        )
        // Center wrist reference dot
        drawCircle(
            color = SignalEmerald,
            radius = 5f,
            center = Offset(size.width * 0.5f, size.height * 0.5f),
        )
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.labelMedium,
                color = HudCyan,
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = HudCyan,
                activeTrackColor = HudCyan,
                inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
        )
    }
}
