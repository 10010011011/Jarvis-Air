package com.example.ui.tutorial

import com.example.engine.GestureEvent
import com.example.engine.HandGestureClassifier
import com.example.model.LandmarkPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

/**
 * The tutorial must teach exactly what the app recognises. Each lesson hand is fed through the real
 * classifier here, from the front, from behind and from the side (using 3D world landmarks).
 */
class TutorialPoseTest {

    private val aspect = 0.75f
    private val handScale = 0.28f // palm length as a fraction of frame height

    private fun lesson(id: String) = TutorialLessons.all.first { it.id == id }

    private class Frame(val flat: List<LandmarkPoint>, val world: List<LandmarkPoint>)

    private fun frame(spec: HandPoseSpec, yaw: Float = 0f, pitch: Float = 0f): Frame {
        val local = HandRig3D.build(spec)
        val center = Vec3(0f, 0.55f, 0f)
        val view = local.map {
            HandRig3D.rotateX(HandRig3D.rotateY(it - center, yaw), pitch) + Vec3(spec.offsetX, spec.offsetY, 0f)
        }
        val flat = view.map {
            LandmarkPoint(0.5f + it.x * handScale / aspect, 0.55f - it.y * handScale, -it.z * handScale / aspect)
        }
        val world = view.map { LandmarkPoint(it.x * 0.09f, -it.y * 0.09f, -it.z * 0.09f) }
        return Frame(flat, world)
    }

    private fun play(
        id: String,
        loops: Int = 2,
        yaw: Float = 0f,
        pitch: Float = 0f,
    ): List<GestureEvent> {
        val classifier = HandGestureClassifier()
        val l = lesson(id)
        val loopSeconds = l.loopSeconds
        val events = mutableListOf<GestureEvent>()
        val frames = (loops * loopSeconds / 0.033f).toInt()
        var t = 10_000L
        for (i in 0 until frames) {
            val phase = ((i * 0.033f) / loopSeconds) % 1f
            val f = frame(l.pose(phase), yaw, pitch)
            events += classifier.processFrame(f.flat, t, 1080, 2400, aspect, 2.75f, f.world).events
            t += 33L
        }
        return events
    }

    private fun hold(id: String, yaw: Float = 0f, pitch: Float = 0f, frames: Int = 60): List<GestureEvent> {
        val classifier = HandGestureClassifier()
        val l = lesson(id)
        val f = frame(l.pose(l.keyPhase), yaw, pitch)
        val events = mutableListOf<GestureEvent>()
        var t = 10_000L
        for (i in 0 until frames) {
            events += classifier.processFrame(f.flat, t, 1080, 2400, aspect, 2.75f, f.world).events
            t += 33L
        }
        return events
    }

    private val sideYaw = (PI / 2.0 * 0.8).toFloat() // nearly edge-on
    private val backYaw = PI.toFloat()

    @Test
    fun airMouseOnlyMovesTheCursor() {
        val events = play("air_mouse")
        assertTrue("Pointing must not fire anything, got $events", events.isEmpty())
    }

    @Test
    fun tapLessonProducesTapsAndNoLongPress() {
        val events = play("tap")
        assertTrue("tap lesson should click", events.any { it is GestureEvent.Tap })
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
        assertTrue("got ${events.map { it::class.simpleName }}", events.any { it is GestureEvent.VolumeStep })
    }

    @Test
    fun homeLessonGoesHome() {
        val events = play("home")
        assertTrue("got ${events.map { it::class.simpleName }}", events.any { it is GestureEvent.Home })
    }

    @Test
    fun appSwitcherLessonFlicksUpAndSideways() {
        val events = play("app_switcher")
        assertTrue("got ${events.map { it::class.simpleName }}", events.any { it is GestureEvent.AppSwitcherFlick })
        assertTrue(events.any { it is GestureEvent.SwitchRecentApp })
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
        assertTrue(hold("back", yaw = backYaw).any { it is GestureEvent.SystemBack })
        assertTrue(hold("screenshot", yaw = backYaw).any { it is GestureEvent.TakeScreenshot })
        assertTrue(hold("voice", yaw = backYaw).any { it is GestureEvent.ActivateVoice })
    }

    @Test
    fun staticGesturesAreRecognisedFromTheSide() {
        assertTrue("back (side)", hold("back", yaw = sideYaw).any { it is GestureEvent.SystemBack })
        assertTrue("screenshot (side)", hold("screenshot", yaw = sideYaw).any { it is GestureEvent.TakeScreenshot })
        assertTrue("voice (side)", hold("voice", yaw = sideYaw).any { it is GestureEvent.ActivateVoice })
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
            val spec = HandPoseSpec(flex = floatArrayOf(flex, flex, flex, flex), thumbOut = 0.3f)
            val f = frame(spec)
            var t = 10_000L
            val events = mutableListOf<GestureEvent>()
            // start from an open pointing hand so grab is armed, then relax
            val open = frame(HandPoseSpec(flex = floatArrayOf(0f, 0.95f, 0.95f, 0.95f)))
            for (i in 0 until 6) {
                events += classifier.processFrame(open.flat, t, 1080, 2400, aspect, 2.75f, open.world).events
                t += 33L
            }
            for (i in 0 until 90) {
                events += classifier.processFrame(f.flat, t, 1080, 2400, aspect, 2.75f, f.world).events
                t += 33L
            }
            assertTrue("loose hand (flex=$flex) must be inert, got ${events.map { it::class.simpleName }}", events.isEmpty())
        }
    }
}
