package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.ui.theme.HudCyan
import com.example.ui.theme.SignalEmerald
import com.example.ui.tutorial.HandPoseSpec
import com.example.ui.tutorial.HandRig3D
import com.example.ui.tutorial.Lesson
import com.example.ui.tutorial.TutorialLessons
import com.example.ui.tutorial.Vec3

private enum class HandView(val label: String, val yaw: Float, val pitch: Float) {
    FRONT("Palm side", 0f, 0f),
    BACK("Back of hand", 3.1416f, 0f),
    SIDE("Side", 1.35f, 0f),
    TILT("Tilted", 0.55f, -0.55f),
}

private val FingerColors = listOf(
    Color(0xFFFFA45B), // thumb
    HudCyan, // index
    SignalEmerald, // middle
    Color(0xFFB38CFF), // ring
    Color(0xFFFF7AA8), // pinky
)
private val FingerNames = listOf("Thumb", "Index", "Middle", "Ring", "Pinky")
private val PalmColor = Color(0xFFB8C4CC)
private val PalmTint = Color(0x2200E5FF)
private val BackTint = Color(0x22FFB74D)

/**
 * 3D tutorial: an animated, rotatable hand for every gesture. Drag the hand to look at it from any
 * side; the same gestures are recognised from the palm side, the back of the hand and from the side.
 */
@Composable
fun TutorialScreen(modifier: Modifier = Modifier) {
    val lessons = TutorialLessons.all
    var lessonIndex by rememberSaveable { mutableStateOf(0) }
    var viewName by rememberSaveable { mutableStateOf(HandView.FRONT.name) }
    var yaw by remember { mutableStateOf(HandView.FRONT.yaw) }
    var pitch by remember { mutableStateOf(HandView.FRONT.pitch) }
    var playing by remember { mutableStateOf(true) }
    var phase by remember { mutableStateOf(0f) }

    val lesson = lessons[lessonIndex.coerceIn(0, lessons.lastIndex)]

    LaunchedEffect(lessonIndex, playing) {
        if (!playing) return@LaunchedEffect
        val loopNanos = lesson.loopSeconds * 1_000_000_000f
        val startOffset = phase * loopNanos
        var t0 = -1L
        while (true) {
            withFrameNanos { now ->
                if (t0 < 0L) t0 = now
                phase = (((now - t0) + startOffset) / loopNanos) % 1f
            }
        }
    }

    val facingPalm = isPalmFacingViewer(yaw, pitch)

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
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "3D Gesture Tutorial",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Pick a gesture, then drag the hand to turn it. Gestures work from the palm side, " +
                            "the back of the hand and from the side.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item(key = "lesson_picker") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(lessons, key = { _, l -> l.id }) { index, l ->
                        ChoiceButton(
                            text = l.title,
                            selected = index == lessonIndex,
                            tag = "lesson_${l.id}",
                            onClick = {
                                lessonIndex = index
                                phase = 0f
                                playing = true
                            },
                        )
                    }
                }
            }

            item(key = "hand_view") {
                Card(
                    shape = MaterialTheme.shapes.medium,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = lesson.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = if (facingPalm) "Palm side" else "Back of hand",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (facingPalm) HudCyan else Color(0xFFFFB74D),
                            )
                        }

                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(300.dp)
                                .pointerInput(Unit) {
                                    detectDragGestures(
                                        onDragStart = { viewName = "FREE" },
                                    ) { change, dragAmount ->
                                        change.consume()
                                        yaw += dragAmount.x * 0.012f
                                        pitch = (pitch + dragAmount.y * 0.012f).coerceIn(-1.3f, 1.3f)
                                    }
                                }
                                .testTag("tutorial_canvas"),
                        ) {
                            drawRoundRect(
                                color = Color(0x1AFFFFFF),
                                cornerRadius = CornerRadius(24f, 24f),
                            )
                            drawHand(
                                spec = lesson.pose(phase),
                                yaw = yaw,
                                pitch = pitch,
                                highlight = lesson.highlight,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            HandView.entries.forEach { v ->
                                ChoiceButton(
                                    text = v.label,
                                    selected = viewName == v.name,
                                    tag = "view_${v.name.lowercase()}",
                                    onClick = {
                                        viewName = v.name
                                        yaw = v.yaw
                                        pitch = v.pitch
                                    },
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = { playing = !playing },
                                modifier = Modifier.testTag("tutorial_play_pause"),
                            ) {
                                Text(if (playing) "Pause" else "Play")
                            }
                            Slider(
                                value = phase,
                                onValueChange = {
                                    playing = false
                                    phase = it
                                },
                                valueRange = 0f..0.999f,
                                colors = SliderDefaults.colors(
                                    thumbColor = HudCyan,
                                    activeTrackColor = HudCyan,
                                    inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                ),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            item(key = "how_to") {
                InfoCard(title = "HOW TO: ${lesson.cue.uppercase()}") {
                    lesson.steps.forEachIndexed { i, step ->
                        Text(
                            text = "${i + 1}. $step",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }

            item(key = "mistake") {
                InfoCard(title = "COMMON MISTAKE", accent = Color(0xFFFFB74D)) {
                    Text(
                        text = lesson.mistake,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            item(key = "anatomy") {
                InfoCard(title = "HAND ANATOMY") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FingerNames.forEachIndexed { i, name ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .background(FingerColors[i], CircleShape),
                                )
                                Text(
                                    text = name,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    Text(
                        text = "Jarvis measures how far each finger is bent in 3D, so a gesture looks the same " +
                            "from the palm side, the back of the hand or the side. Glowing joints show which " +
                            "fingertips matter for the current gesture.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item(key = "relaxed_hand") {
                InfoCard(title = "KEEPING YOUR HAND LOOSE", accent = SignalEmerald) {
                    Text(
                        text = "A loose, half-curled hand is ignored on purpose: the cursor pauses and nothing " +
                            "fires. Gestures need a clear shape. Clicks need open fingers that then close. " +
                            "A grab needs an open hand first, then a tight fist. Open palm held still pauses " +
                            "everything.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            item(key = "bottom_pad") {
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun ChoiceButton(
    text: String,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
            contentColor = if (selected) HudCyan else MaterialTheme.colorScheme.onSurfaceVariant,
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        modifier = Modifier.testTag(tag),
    ) {
        Text(text = text, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun InfoCard(
    title: String,
    accent: Color = HudCyan,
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
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = accent,
            )
            content()
        }
    }
}

private fun viewPoints(spec: HandPoseSpec, yaw: Float, pitch: Float): Array<Vec3> {
    val local = HandRig3D.build(spec)
    val center = Vec3(0f, 0.55f, 0f)
    return Array(HandRig3D.LANDMARK_COUNT) { i ->
        HandRig3D.rotateX(HandRig3D.rotateY(local[i] - center, yaw), pitch) +
            Vec3(spec.offsetX, spec.offsetY, 0f)
    }
}

/** True when the palm (not the back of the hand) faces the viewer for the given camera angles. */
private fun isPalmFacingViewer(yaw: Float, pitch: Float): Boolean {
    val p = viewPoints(HandPoseSpec(), yaw, pitch)
    val normalZ = (p[5].x - p[0].x) * (p[17].y - p[0].y) - (p[5].y - p[0].y) * (p[17].x - p[0].x)
    return normalZ < 0f
}

private fun DrawScope.drawHand(
    spec: HandPoseSpec,
    yaw: Float,
    pitch: Float,
    highlight: Set<Int>,
) {
    val pts = viewPoints(spec, yaw, pitch)
    val unit = size.height * 0.30f
    val cx = size.width * 0.5f
    val cy = size.height * 0.55f
    val camDist = 5f

    fun scaleAt(v: Vec3): Float = camDist / (camDist - v.z).coerceAtLeast(0.6f)
    fun project(v: Vec3): Offset {
        val s = scaleAt(v)
        return Offset(cx + v.x * unit * s, cy - v.y * unit * s)
    }

    val screen = Array(pts.size) { project(pts[it]) }
    val normalZ = (pts[5].x - pts[0].x) * (pts[17].y - pts[0].y) - (pts[5].y - pts[0].y) * (pts[17].x - pts[0].x)

    // Palm surface (cyan = palm side, amber = back of hand)
    val palm = Path().apply {
        moveTo(screen[0].x, screen[0].y)
        for (i in intArrayOf(1, 5, 9, 13, 17)) {
            lineTo(screen[i].x, screen[i].y)
        }
        close()
    }
    drawPath(palm, color = if (normalZ < 0f) PalmTint else BackTint)

    // Bones, far to near
    val bones = HandRig3D.BONES.sortedBy { (a, b) -> (pts[a].z + pts[b].z) * 0.5f }
    for ((a, b) in bones) {
        val fa = HandRig3D.fingerOf(a)
        val fb = HandRig3D.fingerOf(b)
        val color = if (a != 0 && fa == fb) FingerColors[fa] else PalmColor
        val s = (scaleAt(pts[a]) + scaleAt(pts[b])) * 0.5f
        val depthFade = (0.7f + 0.3f * ((pts[a].z + pts[b].z) * 0.25f + 0.5f)).coerceIn(0.45f, 1f)
        drawLine(
            color = color,
            start = screen[a],
            end = screen[b],
            strokeWidth = 5.dp.toPx() * s,
            cap = StrokeCap.Round,
            alpha = depthFade,
        )
    }

    // Joints, far to near
    val order = (0 until HandRig3D.LANDMARK_COUNT).sortedBy { pts[it].z }
    for (i in order) {
        val finger = HandRig3D.fingerOf(i)
        val color = if (finger >= 0) FingerColors[finger] else PalmColor
        val s = scaleAt(pts[i])
        if (i in highlight) {
            drawCircle(
                color = Color.White,
                radius = 11.dp.toPx() * s,
                center = screen[i],
                alpha = 0.28f,
            )
        }
        drawCircle(
            color = color,
            radius = (if (i in highlight) 5.5.dp else 3.5.dp).toPx() * s,
            center = screen[i],
        )
    }
}
