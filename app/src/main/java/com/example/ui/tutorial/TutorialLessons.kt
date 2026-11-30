package com.example.ui.tutorial

import kotlin.math.PI
import kotlin.math.sin

/** One animated lesson in the 3D tutorial tab. [pose] maps loop phase (0..1) to a hand pose. */
data class Lesson(
    val id: String,
    val title: String,
    val cue: String,
    val steps: List<String>,
    val mistake: String,
    /** Landmarks that glow during the lesson (the fingertips / knuckles that matter). */
    val highlight: Set<Int>,
    /** Loop phase that shows the defining pose (used for static previews and tests). */
    val keyPhase: Float,
    /** Duration of one animation loop. Quick gestures loop fast, hold gestures need longer. */
    val loopSeconds: Float = 2.6f,
    val pose: (Float) -> HandPoseSpec,
)

private fun ramp(p: Float, from: Float, to: Float): Float {
    val t = ((p - from) / (to - from)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun curled(index: Float, middle: Float, ring: Float, pinky: Float) =
    floatArrayOf(index, middle, ring, pinky)

private const val FIST = 0.95f
private const val HALF_BEND = 0.55f
private const val TWO_PI_F = (2.0 * PI).toFloat()

object TutorialLessons {

    val all: List<Lesson> = listOf(
        Lesson(
            id = "air_mouse",
            title = "Air Mouse",
            cue = "Point with your index finger",
            steps = listOf(
                "Raise your hand about 20-40 cm from the screen.",
                "Straighten ONLY your index finger. The others can stay loosely curled.",
                "Move your hand: the cursor follows the fingertip.",
            ),
            mistake = "Keep the finger straight. A half-bent finger reads as a relaxed hand and the cursor freezes on purpose.",
            highlight = setOf(8),
            keyPhase = 0f,
            pose = { p ->
                HandPoseSpec(
                    flex = curled(0f, FIST, FIST, FIST),
                    offsetX = 0.35f * sin(p * TWO_PI_F),
                    offsetY = 0.22f * sin(p * 2f * TWO_PI_F),
                )
            },
        ),
        Lesson(
            id = "tap",
            title = "Tap / Click",
            cue = "Open thumb and index, then snap them together",
            steps = listOf(
                "Aim with your index finger and keep the thumb OPEN, away from the finger.",
                "Snap thumb and index together quickly, like pinching a grain of rice.",
                "Open again. The click lands where you were aiming BEFORE the pinch, so shaky closing does not miss.",
            ),
            mistake = "A thumb that rests against the index finger never clicks. The fingers must open first, then close.",
            highlight = setOf(4, 8),
            keyPhase = 0.355f,
            pose = { p ->
                // A real tap: fingers snap together and open again in roughly 0.2 s
                val close = ramp(p, 0.30f, 0.335f) - ramp(p, 0.39f, 0.43f)
                HandPoseSpec(
                    flex = curled(0.1f + (HALF_BEND - 0.1f) * close, FIST, FIST, FIST),
                    thumbOut = 0.7f,
                    thumbFinger = 0,
                    thumbToFinger = close,
                )
            },
        ),
        Lesson(
            id = "long_press",
            title = "Long Press",
            cue = "Pinch and hold for half a second",
            steps = listOf(
                "Open thumb and index, then pinch them together.",
                "Keep holding. A ring fills on the cursor.",
                "At 0.45 s the long press fires. Open your fingers to finish.",
            ),
            mistake = "Releasing early turns it into a normal tap.",
            highlight = setOf(4, 8),
            keyPhase = 0.6f,
            loopSeconds = 3.2f,
            pose = { p ->
                val close = ramp(p, 0.15f, 0.20f) - ramp(p, 0.85f, 0.90f)
                HandPoseSpec(
                    flex = curled(0.1f + (HALF_BEND - 0.1f) * close, FIST, FIST, FIST),
                    thumbOut = 0.7f,
                    thumbFinger = 0,
                    thumbToFinger = close,
                )
            },
        ),
        Lesson(
            id = "grab",
            title = "Grab & Drag",
            cue = "Open hand, then close into a TIGHT fist",
            steps = listOf(
                "Start with an open hand or a pointing finger. This arms the grab.",
                "Close ALL fingers into a tight fist and hold for a quarter of a second.",
                "Move your fist to drag. Open your hand to drop.",
            ),
            mistake = "A loose or resting fist is ignored on purpose, so you can relax your hand without grabbing things.",
            highlight = setOf(5, 9, 13, 17),
            keyPhase = 0.55f,
            loopSeconds = 3.2f,
            pose = { p ->
                val close = ramp(p, 0.22f, 0.34f) - ramp(p, 0.78f, 0.88f)
                val travel = ramp(p, 0.45f, 0.75f)
                HandPoseSpec(
                    flex = floatArrayOf(close * FIST, close * FIST, close * FIST, close * FIST),
                    thumbOut = 0.55f * (1f - close),
                    offsetX = 0.55f * travel,
                    offsetY = -0.35f * travel,
                )
            },
        ),
        Lesson(
            id = "swipe",
            title = "Swipe Pages",
            cue = "Two fingers pointing UP, flick sideways",
            steps = listOf(
                "Raise index and middle finger, pointing up.",
                "Flick your hand quickly left or right.",
                "One flick = one page swipe. Pause before the next one.",
            ),
            mistake = "Fingers pointing down scroll instead. Up = swipe, down = scroll.",
            highlight = setOf(8, 12),
            keyPhase = 0.1f,
            pose = { p ->
                val move = ramp(p, 0.30f, 0.42f) - ramp(p, 0.72f, 0.95f)
                HandPoseSpec(
                    flex = curled(0f, 0f, FIST, FIST),
                    spread = 0.2f,
                    offsetX = -0.5f + 1.0f * move,
                )
            },
        ),
        Lesson(
            id = "scroll",
            title = "Scroll",
            cue = "Two fingers pointing DOWN, move up or down",
            steps = listOf(
                "Turn your hand so index and middle finger point down.",
                "Slide your hand up or down: the page scrolls with you.",
                "Stop moving to stop scrolling.",
            ),
            mistake = "Keep ring and pinky folded. Three fingers down is not recognised.",
            highlight = setOf(8, 12),
            keyPhase = 0f,
            pose = { p ->
                HandPoseSpec(
                    flex = curled(0f, 0f, FIST, FIST),
                    spread = 0.2f,
                    rollZ = PI.toFloat(),
                    offsetY = 0.45f * sin(p * TWO_PI_F),
                )
            },
        ),
        Lesson(
            id = "volume",
            title = "Volume",
            cue = "Three fingers, slide up or down",
            steps = listOf(
                "Raise index, middle and ring finger. Fold the pinky.",
                "Slide your hand up for louder, down for quieter.",
            ),
            mistake = "A fourth finger up becomes an open palm (pause / app gestures).",
            highlight = setOf(8, 12, 16),
            keyPhase = 0f,
            pose = { p ->
                HandPoseSpec(
                    flex = curled(0f, 0f, 0f, FIST),
                    spread = 0.25f,
                    offsetY = 0.40f * sin(p * TWO_PI_F),
                )
            },
        ),
        Lesson(
            id = "home",
            title = "Home",
            cue = "Open palm, quick push DOWN",
            steps = listOf(
                "Hold an open palm in view for a moment.",
                "Push it down quickly. You go Home.",
            ),
            mistake = "Lowering your hand out of view slowly does nothing. The palm must already be open before the push.",
            highlight = setOf(0, 9),
            keyPhase = 0f,
            pose = { p ->
                val down = ramp(p, 0.45f, 0.55f) - ramp(p, 0.80f, 0.95f)
                HandPoseSpec(
                    flex = curled(0f, 0f, 0f, 0f),
                    spread = 0.8f,
                    thumbOut = 0.6f,
                    offsetY = 0.30f - 1.2f * down,
                )
            },
        ),
        Lesson(
            id = "app_switcher",
            title = "App Switcher",
            cue = "Open palm: flick UP, or LEFT / RIGHT",
            steps = listOf(
                "Flick up: opens the app switcher.",
                "Flick left / right: step through your apps.",
                "Flick up AGAIN inside the switcher: closes only the centered app. All other apps stay open.",
            ),
            mistake = "Flick from a held-open palm. Raising your hand into view is ignored.",
            highlight = setOf(0, 9),
            keyPhase = 0f,
            loopSeconds = 3.2f,
            pose = { p ->
                val up = ramp(p, 0.20f, 0.28f) - ramp(p, 0.34f, 0.46f)
                val side = ramp(p, 0.58f, 0.66f) - ramp(p, 0.72f, 0.82f)
                HandPoseSpec(
                    flex = curled(0f, 0f, 0f, 0f),
                    spread = 0.8f,
                    thumbOut = 0.6f,
                    offsetX = 0.9f * side,
                    offsetY = 0.9f * up,
                )
            },
        ),
        Lesson(
            id = "back",
            title = "Back",
            cue = "Touch thumb to MIDDLE fingertip",
            steps = listOf(
                "Keep index, ring and pinky up.",
                "Bend the middle finger and touch it with your thumb tip.",
                "It fires right away. Open your hand to finish.",
            ),
            mistake = "Thumb touching the index finger is the OK sign (screenshot), not Back.",
            highlight = setOf(4, 12),
            keyPhase = 0.47f,
            pose = { p ->
                val close = ramp(p, 0.30f, 0.38f) - ramp(p, 0.58f, 0.68f)
                HandPoseSpec(
                    flex = curled(0f, 0.65f, 0f, 0f),
                    spread = 0.55f,
                    thumbOut = 0.6f,
                    thumbFinger = 1,
                    thumbToFinger = close,
                )
            },
        ),
        Lesson(
            id = "screenshot",
            title = "Screenshot",
            cue = "OK sign, hold half a second",
            steps = listOf(
                "Touch thumb and index fingertip to make a circle.",
                "Keep middle, ring and pinky straight.",
                "Hold for half a second.",
            ),
            mistake = "If the other three fingers curl, it becomes a pinch (tap) instead.",
            highlight = setOf(4, 8),
            keyPhase = 0.5f,
            pose = { p ->
                val close = ramp(p, 0.10f, 0.22f) - ramp(p, 0.85f, 0.95f)
                HandPoseSpec(
                    flex = curled(HALF_BEND, 0f, 0f, 0f),
                    spread = 0.5f,
                    thumbOut = 0.6f,
                    thumbFinger = 0,
                    thumbToFinger = close,
                )
            },
        ),
        Lesson(
            id = "voice",
            title = "Voice",
            cue = "Shaka: thumb and pinky out, hold 0.3 s",
            steps = listOf(
                "Fold index, middle and ring finger.",
                "Stretch thumb and pinky out, like a phone call.",
                "Hold briefly, then speak a command.",
            ),
            mistake = "Keep the thumb really stretched out, not resting on the fingers.",
            highlight = setOf(4, 20),
            keyPhase = 0f,
            pose = { p ->
                HandPoseSpec(
                    flex = curled(FIST, FIST, FIST, 0f),
                    thumbOut = 1f,
                    rollZ = 0.12f * sin(p * 2f * TWO_PI_F),
                )
            },
        ),
        Lesson(
            id = "pause",
            title = "Pause / Wake",
            cue = "Open palm, hold still for 1.5 s",
            steps = listOf(
                "Show an open palm and keep it still.",
                "A ring fills. Tracking pauses (or wakes up).",
                "Use this to rest your hand without triggering anything.",
            ),
            mistake = "Moving during the hold restarts the timer.",
            highlight = setOf(0, 5, 9, 13, 17),
            keyPhase = 0f,
            pose = { p ->
                HandPoseSpec(
                    flex = curled(0f, 0f, 0f, 0f),
                    spread = 0.5f + 0.1f * sin(p * TWO_PI_F),
                    thumbOut = 0.6f,
                )
            },
        ),
    )
}
