package com.example.ui.tutorial

import com.example.engine.GestureEvent
import com.example.engine.HandGestureClassifier
import com.example.model.LandmarkPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.ceil

/**
 * Cross-checks the animated lesson poses against the real gesture classifier.
 *
 * Image landmarks are a 2D projection of the same model. World landmarks retain full 3D geometry,
 * matching the pair emitted by MediaPipe's image and world landmark streams.
 */
class TutorialGestureParityTest {

    private data class PoseFrame(
        val flat: List<LandmarkPoint>,
        val world: List<LandmarkPoint>,
    )

    private companion object {
        const val SCREEN_WIDTH = 1080
        const val SCREEN_HEIGHT = 2400
        const val ASPECT = 1f
        const val DENSITY = 2.75f
        const val STEP_MS = 33L
        const val IMAGE_SCALE = 0.35f
        val BACK_YAW = PI.toFloat()
        const val SIDE_YAW = 1.35f
    }

    private fun frame(
        spec: HandPoseSpec,
        yaw: Float = 0f,
        pitch: Float = 0f,
    ): PoseFrame {
        val local = HandRig3D.build(spec)
        val center = Vec3(0f, 0.55f, 0f)
        val cameraPoints = Array(HandRig3D.LANDMARK_COUNT) { i ->
            HandRig3D.rotateX(
                HandRig3D.rotateY(local[i] - center, yaw),
                pitch,
            ) + Vec3(spec.offsetX, spec.offsetY, 0f)
        }

        val world = cameraPoints.map { LandmarkPoint(it.x, it.y, it.z) }
        val flat = cameraPoints.map {
            LandmarkPoint(
                x = 0.5f + it.x * IMAGE_SCALE,
                y = 0.58f - it.y * IMAGE_SCALE,
            )
        }
        return PoseFrame(flat = flat, world = world)
    }

    private fun play(id: String): List<GestureEvent> {
        val lesson = TutorialLessons.all.first { it.id == id }
        val classifier = HandGestureClassifier()
        val events = mutableListOf<GestureEvent>()
        val loopMs = lesson.loopSeconds * 1000f
        val frames = ceil(loopMs / STEP_MS).toInt() + 2

        for (i in 0 until frames) {
            val phase = ((i * STEP_MS) / loopMs) % 1f
            val pose = frame(lesson.pose(phase))
            events += classifier.processFrame(
                pose.flat,
                10_000L + i * STEP_MS,
                SCREEN_WIDTH,
                SCREEN_HEIGHT,
                ASPECT,
                DENSITY,
                pose.world,
            ).events
        }
        return events
    }

    private fun hold(
        id: String,
        yaw: Float = 0f,
        pitch: Float = 0f,
        frames: Int = 36,
    ): List<GestureEvent> {
        val lesson = TutorialLessons.all.first { it.id == id }
        val classifier = HandGestureClassifier()
        val pose = frame(lesson.pose(lesson.keyPhase), yaw, pitch)
        val events = mutableListOf<GestureEvent>()

        repeat(frames) { i ->
            events += classifier.processFrame(
                pose.flat,
                20_000L + i * STEP_MS,
                SCREEN_WIDTH,
                SCREEN_HEIGHT,
                ASPECT,
                DENSITY,
                pose.world,
            ).events
        }
        return events
    }

    @Test
    fun airMouseOnlyMovesTheCursor() {
        val events = play("air_mouse")
        assertTrue("Pointing must not fire anything, got $events", events.isEmpty())
    }

    @Test
    fun tapLessonProducesTapsAndNoLongPress() {
        val events = play("tap")
        assertTrue("tap lesson should click, got $events", events.any { it is GestureEvent.Tap })
        assertFalse(events.any { it is GestureEvent.LongPress })
    }

    @Test
    fun longPressLessonProducesLongPressAndNoTap() {
        val events = play("long_press")
        assertTrue("long press lesson should long-press, got $events", events.any { it is GestureEvent.LongPress })
        assertFalse(events.any { it is GestureEvent.Tap })
    }

    @Test
    fun grabLessonGrabsAndDrops() {
        val events = play("grab")
        assertTrue("grab lesson should start a drag, got ${events.map { it::class.simpleName }}", events.any { it is GestureEvent.DragStart })
        assertTrue(events.any { it is GestureEvent.DragEnd })
    }

    @Test
    fun swipeLessonSwipesSideways() {
        val events = play("swipe")
        val scrolls = events.filterIsInstance<GestureEvent.Scroll>()
        assertTrue("swipe lesson should swipe, got ${events.map { it::class.simpleName }}", scrolls.isNotEmpty())
        assertTrue(scrolls.all { it.dy == 0f && it.dx != 0f })
    }

    @Test
    fun scrollLessonScrollsVertically() {
        val events = play("scroll")
        val scrolls = events.filterIsInstance<GestureEvent.Scroll>()
        assertTrue("scroll lesson should scroll, got ${events.map { it::class.simpleName }}", scrolls.isNotEmpty())
        assertTrue(scrolls.all { it.dx == 0f && it.dy != 0f })
    }

    @Test
    fun volumeLessonChangesVolume() {
        val events = play("volume")
        assertTrue("volume lesson should change volume, got ${events.map { it::class.simpleName }}", events.any { it is GestureEvent.VolumeStep })
    }

    @Test
    fun homeLessonGoesHome() {
        val events = play("home")
        assertTrue("home lesson should go home, got ${events.map { it::class.simpleName }}", events.any { it is GestureEvent.Home })
    }

    @Test
    fun appSwitcherLessonFlicksUpAndSideways() {
        val events = play("app_switcher")
        assertTrue("app switcher lesson should flick up, got ${events.map { it::class.simpleName }}", events.any { it is GestureEvent.AppSwitcherFlick })
        assertTrue("app switcher lesson should switch sideways", events.any { it is GestureEvent.SwitchRecentApp })
    }

    @Test
    fun backScreenshotVoicePauseHoldsWorkFromFront() {
        assertEquals(1, hold("back").count { it is GestureEvent.SystemBack })
        assertTrue(hold("screenshot").any { it is GestureEvent.TakeScreenshot })
        assertTrue(hold("voice").any { it is GestureEvent.ActivateVoice })
        assertTrue(hold("pause", frames = 80).any { it is GestureEvent.ClutchToggled })
    }

    @Test
    fun staticGesturesAreRecognisedFromTheBackOfTheHand() {
        assertTrue(hold("back", yaw = BACK_YAW).any { it is GestureEvent.SystemBack })
        assertTrue(hold("screenshot", yaw = BACK_YAW).any { it is GestureEvent.TakeScreenshot })
        assertTrue(hold("voice", yaw = BACK_YAW).any { it is GestureEvent.ActivateVoice })
    }

    @Test
    fun staticGesturesAreRecognisedFromTheSide() {
        assertTrue("back (side)", hold("back", yaw = SIDE_YAW).any { it is GestureEvent.SystemBack })
        assertTrue("screenshot (side)", hold("screenshot", yaw = SIDE_YAW).any { it is GestureEvent.TakeScreenshot })
        assertTrue("voice (side)", hold("voice", yaw = SIDE_YAW).any { it is GestureEvent.ActivateVoice })
    }

    @Test
    fun staticGesturesTolerateATiltedHand() {
        val pitch = 0.5f
        assertTrue("back (tilt)", hold("back", pitch = pitch).any { it is GestureEvent.SystemBack })
        assertTrue("screenshot (tilt)", hold("screenshot", pitch = pitch).any { it is GestureEvent.TakeScreenshot })
    }

    @Test
    fun aLooseHandInEveryPartialCurlTriggersNothing() {
        for (flex in listOf(0.3f, 0.45f, 0.6f)) {
            val classifier = HandGestureClassifier()
            val relaxed = frame(
                HandPoseSpec(
                    flex = floatArrayOf(flex, flex, flex, flex),
                    thumbOut = 0.3f,
                ),
            )
            val open = frame(HandPoseSpec(flex = floatArrayOf(0f, 0.95f, 0.95f, 0.95f)))
            val events = mutableListOf<GestureEvent>()
            var time = 30_000L

            // Begin with an index-pointing hand so the drag state is armed, then relax it.
            repeat(6) {
                events += classifier.processFrame(
                    open.flat, time, SCREEN_WIDTH, SCREEN_HEIGHT, ASPECT, DENSITY, open.world,
                ).events
                time += STEP_MS
            }
            repeat(90) {
                events += classifier.processFrame(
                    relaxed.flat, time, SCREEN_WIDTH, SCREEN_HEIGHT, ASPECT, DENSITY, relaxed.world,
                ).events
                time += STEP_MS
            }

            assertTrue(
                "loose hand (flex=$flex) must be inert, got ${events.map { it::class.simpleName }}",
                events.isEmpty(),
            )
        }
    }
}
