package com.example.engine

import com.example.model.CursorMode
import com.example.model.LandmarkPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandGestureClassifierTest {

    /**
     * Builds an anatomically consistent 21-landmark hand where individual fingers can be extended
     * upward or curled inward, and the thumb can extend outward (left or right) or pinch the index.
     */
    private fun syntheticHand(
        wristX: Float = 0.5f,
        wristY: Float = 0.72f,
        indexUp: Boolean = false,
        middleUp: Boolean = false,
        ringUp: Boolean = false,
        pinkyUp: Boolean = false,
        thumbOut: Boolean = false,
        thumbOutMirroredLeft: Boolean = false,
        pinchThumbIndex: Boolean = false,
    ): List<LandmarkPoint> {
        val pts = MutableList(21) { LandmarkPoint(wristX, wristY) }
        pts[0] = LandmarkPoint(wristX, wristY) // wrist

        // MCP joints along knuckles (palmScale = 0.18f)
        pts[5] = LandmarkPoint(wristX - 0.05f, wristY - 0.16f)
        pts[9] = LandmarkPoint(wristX, wristY - 0.18f)
        pts[13] = LandmarkPoint(wristX + 0.04f, wristY - 0.17f)
        pts[17] = LandmarkPoint(wristX + 0.08f, wristY - 0.15f)

        fun setFinger(mcpIdx: Int, pipIdx: Int, dipIdx: Int, tipIdx: Int, up: Boolean) {
            val mcp = pts[mcpIdx]
            if (up) {
                pts[pipIdx] = LandmarkPoint(mcp.x, mcp.y - 0.07f)
                pts[dipIdx] = LandmarkPoint(mcp.x, mcp.y - 0.12f)
                pts[tipIdx] = LandmarkPoint(mcp.x, mcp.y - 0.17f)
            } else {
                pts[pipIdx] = LandmarkPoint(mcp.x, mcp.y - 0.04f)
                pts[dipIdx] = LandmarkPoint(mcp.x, mcp.y + 0.01f)
                pts[tipIdx] = LandmarkPoint(mcp.x, mcp.y + 0.04f)
            }
        }

        setFinger(5, 6, 7, 8, indexUp)
        setFinger(9, 10, 11, 12, middleUp)
        setFinger(13, 14, 15, 16, ringUp)
        setFinger(17, 18, 19, 20, pinkyUp)

        when {
            pinchThumbIndex -> {
                pts[1] = LandmarkPoint(wristX - 0.04f, wristY - 0.05f)
                pts[2] = LandmarkPoint(wristX - 0.07f, wristY - 0.10f)
                pts[3] = LandmarkPoint(wristX - 0.06f, wristY - 0.12f)
                pts[4] = LandmarkPoint(pts[8].x + 0.01f, pts[8].y + 0.01f)
            }
            thumbOutMirroredLeft -> {
                // In raw camera coordinates, +X maps to mirrored LEFT (1f - x decreases)
                pts[1] = LandmarkPoint(wristX + 0.03f, wristY - 0.06f)
                pts[2] = LandmarkPoint(wristX + 0.07f, wristY - 0.09f)
                pts[3] = LandmarkPoint(wristX + 0.12f, wristY - 0.11f)
                pts[4] = LandmarkPoint(wristX + 0.18f, wristY - 0.13f)
            }
            thumbOut -> {
                // Extended thumb away from index MCP
                pts[1] = LandmarkPoint(wristX - 0.05f, wristY - 0.06f)
                pts[2] = LandmarkPoint(wristX - 0.09f, wristY - 0.10f)
                pts[3] = LandmarkPoint(wristX - 0.14f, wristY - 0.12f)
                pts[4] = LandmarkPoint(wristX - 0.19f, wristY - 0.14f)
            }
            else -> {
                // Tucked near palm
                pts[1] = LandmarkPoint(wristX - 0.04f, wristY - 0.05f)
                pts[2] = LandmarkPoint(wristX - 0.06f, wristY - 0.09f)
                pts[3] = LandmarkPoint(wristX - 0.05f, wristY - 0.12f)
                pts[4] = LandmarkPoint(wristX - 0.02f, wristY - 0.13f)
            }
        }

        return pts
    }

    /** A loose, resting hand: every finger half-bent (about 120 degrees at the PIP joint). */
    private fun looseHand(wristX: Float = 0.5f, wristY: Float = 0.72f): List<LandmarkPoint> {
        val pts = syntheticHand(wristX, wristY).toMutableList()
        for ((mcpIdx, pipIdx) in listOf(5 to 6, 9 to 10, 13 to 14, 17 to 18)) {
            val mcp = pts[mcpIdx]
            val pip = LandmarkPoint(mcp.x, mcp.y - 0.07f)
            pts[pipIdx] = pip
            pts[pipIdx + 1] = LandmarkPoint(pip.x + 0.05f, pip.y - 0.045f)
            pts[pipIdx + 2] = LandmarkPoint(pip.x + 0.0866f, pip.y - 0.05f)
        }
        return pts
    }

    private fun flipVertically(hand: List<LandmarkPoint>, pivotY: Float): List<LandmarkPoint> =
        hand.map { LandmarkPoint(it.x, 2f * pivotY - it.y, it.z) }

    private fun feed(
        classifier: HandGestureClassifier,
        hand: List<LandmarkPoint>,
        startMs: Long,
        frames: Int,
        stepMs: Long = 40L,
    ): List<GestureEvent> {
        val events = mutableListOf<GestureEvent>()
        for (i in 0 until frames) {
            events += classifier.processFrame(hand, startMs + i * stepMs, 1080, 2400).events
        }
        return events
    }

    @Test
    fun okSignHoldHalfSecondTriggersScreenshot() {
        val classifier = HandGestureClassifier()
        val okHand = syntheticHand(
            indexUp = false,
            middleUp = true,
            ringUp = true,
            pinkyUp = true,
            pinchThumbIndex = true,
        )
        val events = feed(classifier, okHand, 1000L, 21)
        assertTrue("OK sign held >= 500ms should trigger screenshot", events.any { it is GestureEvent.TakeScreenshot })
    }

    @Test
    fun shakaHoldTriggersVoiceActivation() {
        val classifier = HandGestureClassifier()
        val shakaHand = syntheticHand(pinkyUp = true, thumbOut = true)
        val events = feed(classifier, shakaHand, 2000L, 15)
        assertTrue("Shaka sign held >= 300ms should activate voice listener", events.any { it is GestureEvent.ActivateVoice })
    }

    @Test
    fun thumbFlickLeftTriggersSystemBack() {
        val classifier = HandGestureClassifier()
        var backFired = false
        // Flick mirrored left means raw wristX increases across frames (1f - x moves left)
        val rawXs = listOf(0.42f, 0.43f, 0.48f, 0.56f, 0.64f)
        rawXs.forEachIndexed { idx, x ->
            val hand = syntheticHand(wristX = x, thumbOutMirroredLeft = true)
            val out = classifier.processFrame(hand, 3000L + idx * 35L, 1080, 2400)
            if (out.events.any { it is GestureEvent.SystemBack }) backFired = true
        }
        assertTrue("Thumb flick left should trigger SystemBack", backFired)
    }

    @Test
    fun thumbTouchingMiddleFingertipTriggersBackAndNothingElseDoes() {
        val classifier = HandGestureClassifier()
        // Index, ring, pinky up; middle bent down to meet the thumb tip
        val hand = syntheticHand(indexUp = true, middleUp = false, ringUp = true, pinkyUp = true).toMutableList()
        hand[4] = LandmarkPoint(hand[12].x + 0.005f, hand[12].y - 0.005f)
        val events = feed(classifier, hand, 5000L, 8)
        assertEquals(1, events.count { it is GestureEvent.SystemBack })
        assertFalse(events.any { it is GestureEvent.Tap || it is GestureEvent.TakeScreenshot })
    }

    @Test
    fun threeFingersSlideAdjustsVolume() {
        val classifier = HandGestureClassifier()
        var volumeUpFired = false
        val ys = listOf(0.75f, 0.75f, 0.73f, 0.68f, 0.62f)
        ys.forEachIndexed { idx, y ->
            val hand = syntheticHand(wristY = y, indexUp = true, middleUp = true, ringUp = true, pinkyUp = false)
            val out = classifier.processFrame(hand, 4000L + idx * 70L, 1080, 2400)
            if (out.events.any { it is GestureEvent.VolumeStep && it.direction > 0 }) volumeUpFired = true
        }
        assertTrue("Three fingers sliding upward should trigger VolumeStep(+1)", volumeUpFired)
    }

    @Test
    fun openPalmStillClutchPausesAndWakesTracking() {
        val classifier = HandGestureClassifier()
        val openPalm = syntheticHand(indexUp = true, middleUp = true, ringUp = true, pinkyUp = true)

        var pausedEvent = false
        var lastMode = CursorMode.HOVER
        for (i in 0..45) {
            val out = classifier.processFrame(openPalm, 5000L + i * 45L, 1080, 2400)
            lastMode = out.cursorMode
            if (out.events.any { it is GestureEvent.ClutchToggled && it.paused }) pausedEvent = true
        }
        assertTrue("Open palm held still 1.5s should pause tracking", pausedEvent)
        assertEquals(CursorMode.PAUSED, lastMode)
    }

    @Test
    fun quickPinchAfterOpenFingersTapsAtAimPointAndHoldTriggersLongPress() {
        val classifier = HandGestureClassifier()
        val pointHand = syntheticHand(indexUp = true)
        val pinchHand = syntheticHand(indexUp = true, pinchThumbIndex = true)

        val events = mutableListOf<GestureEvent>()
        events += feed(classifier, pointHand, 100L, 2)
        events += feed(classifier, pinchHand, 200L, 3, stepMs = 40L)
        events += feed(classifier, pointHand, 370L, 3)
        assertEquals("Quick pinch should dispatch exactly one Tap", 1, events.count { it is GestureEvent.Tap })

        val hold = mutableListOf<GestureEvent>()
        hold += feed(classifier, pointHand, 900L, 2)
        hold += feed(classifier, pinchHand, 1000L, 17, stepMs = 45L)
        assertTrue("Pinch-and-hold >= 450ms should dispatch LongPress", hold.any { it is GestureEvent.LongPress })
        assertFalse("A long press must not also tap", hold.any { it is GestureEvent.Tap })
    }

    @Test
    fun restingThumbNearIndexNeverClicks() {
        val classifier = HandGestureClassifier()
        // Hand enters the frame with thumb and index already together (e.g. relaxed loop) and just stays there
        val resting = syntheticHand(indexUp = true, pinchThumbIndex = true)
        val events = feed(classifier, resting, 1000L, 40)
        assertFalse("A pinch that was never opened first must not click", events.any { it is GestureEvent.Tap })
    }

    @Test
    fun looseRelaxedHandNeverTriggersAnything() {
        val classifier = HandGestureClassifier()
        val point = syntheticHand(indexUp = true)
        // Warm up with an open pointing hand (so the grab is "armed"), then relax the hand
        feed(classifier, point, 100L, 6)
        val events = feed(classifier, looseHand(), 400L, 60)
        assertTrue("Loose hand must be inert, got $events", events.isEmpty())
    }

    @Test
    fun tightFistOnlyGrabsAfterAnOpenHandAndRestingFistIsIgnored() {
        // Never opened first: resting fist must not grab
        val resting = HandGestureClassifier()
        val restEvents = feed(resting, syntheticHand(), 1000L, 60)
        assertFalse(restEvents.any { it is GestureEvent.DragStart })

        // Open hand first, then fist and hold: grab
        val armed = HandGestureClassifier()
        feed(armed, syntheticHand(indexUp = true, middleUp = true, ringUp = true, pinkyUp = true), 100L, 6)
        val grabEvents = feed(armed, syntheticHand(), 400L, 20)
        assertTrue(grabEvents.any { it is GestureEvent.DragStart })
    }

    @Test
    fun handLostMidDragReleasesTheDragAfterGrace() {
        val classifier = HandGestureClassifier()
        feed(classifier, syntheticHand(indexUp = true, middleUp = true, ringUp = true, pinkyUp = true), 100L, 6)
        val grab = feed(classifier, syntheticHand(), 400L, 20)
        assertTrue(grab.any { it is GestureEvent.DragStart })

        val t0 = 400L + 20 * 40L
        val shortDrop = classifier.onHandLost(t0)
        assertTrue("A very short drop-out must be bridged", shortDrop.events.isEmpty())
        assertTrue(shortDrop.cursorMode != CursorMode.HIDDEN)

        val longDrop = classifier.onHandLost(t0 + 400L)
        assertTrue("Drag must be released once the grace period is over", longDrop.events.any { it is GestureEvent.DragEnd })
        assertEquals(CursorMode.HIDDEN, longDrop.cursorMode)
    }

    @Test
    fun twoFingersUpFlickSwipesPages() {
        val classifier = HandGestureClassifier()
        val xs = listOf(0.62f, 0.58f, 0.52f, 0.46f, 0.40f)
        var swipe: GestureEvent.Scroll? = null
        xs.forEachIndexed { idx, x ->
            val hand = syntheticHand(wristX = x, indexUp = true, middleUp = true)
            val out = classifier.processFrame(hand, 7000L + idx * 60L, 1080, 2400)
            out.events.filterIsInstance<GestureEvent.Scroll>().firstOrNull()?.let { swipe = it }
        }
        val s = swipe
        assertTrue("Flicking two upright fingers sideways should swipe", s != null)
        assertTrue("Hand moved to the user's right so the page swipe moves right", s!!.dx > 0f)
        assertEquals(0f, s.dy, 0.001f)
    }

    @Test
    fun twoFingersPointingDownScrollVertically() {
        val classifier = HandGestureClassifier()
        val ys = listOf(0.30f, 0.30f, 0.34f, 0.40f, 0.46f)
        var scroll: GestureEvent.Scroll? = null
        ys.forEachIndexed { idx, y ->
            val hand = flipVertically(syntheticHand(wristY = y, indexUp = true, middleUp = true), y)
            val out = classifier.processFrame(hand, 8000L + idx * 70L, 1080, 2400)
            out.events.filterIsInstance<GestureEvent.Scroll>().firstOrNull()?.let { scroll = it }
        }
        val s = scroll
        assertTrue("Two fingers pointing down moving down should scroll", s != null)
        assertTrue(s!!.dy > 0f)
        assertEquals(0f, s.dx, 0.001f)
    }

    @Test
    fun openPalmFlickUpOpensAppSwitcherButLiftingHandIntoViewDoesNot() {
        // Deliberate: palm held open for a while, then flicked up
        val deliberate = HandGestureClassifier()
        var fired = false
        val ys = listOf(0.80f, 0.80f, 0.80f, 0.80f, 0.80f, 0.80f, 0.80f, 0.80f, 0.80f, 0.80f, 0.70f, 0.58f, 0.46f)
        ys.forEachIndexed { idx, y ->
            val hand = syntheticHand(wristY = y, indexUp = true, middleUp = true, ringUp = true, pinkyUp = true)
            val out = deliberate.processFrame(hand, 9000L + idx * 50L, 1080, 2400)
            if (out.events.any { it is GestureEvent.AppSwitcherFlick }) fired = true
        }
        assertTrue("Open palm flicked up should open the app switcher", fired)

        // Hand rises into view already moving: must not fire
        val entering = HandGestureClassifier()
        var firedEntering = false
        listOf(1.0f, 0.88f, 0.76f, 0.64f).forEachIndexed { idx, y ->
            val hand = syntheticHand(wristY = y, indexUp = true, middleUp = true, ringUp = true, pinkyUp = true)
            val out = entering.processFrame(hand, 12000L + idx * 50L, 1080, 2400)
            if (out.events.any { it is GestureEvent.AppSwitcherFlick }) firedEntering = true
        }
        assertFalse("Raising a hand into view must not fire a flick", firedEntering)
    }

    @Test
    fun poseRecognitionUsesWorldLandmarksSoSideViewsStillWork() {
        val classifier = HandGestureClassifier()
        val okHand = syntheticHand(middleUp = true, ringUp = true, pinkyUp = true, pinchThumbIndex = true)
        // Side view: the image-plane hand is squashed to 30% width, but metric 3D landmarks are intact
        val squashed = okHand.map { LandmarkPoint(0.5f + (it.x - 0.5f) * 0.3f, it.y) }
        var fired = false
        for (i in 0..20) {
            val out = classifier.processFrame(
                squashed,
                1000L + i * 40L,
                1080,
                2400,
                worldLandmarks = okHand,
            )
            if (out.events.any { it is GestureEvent.TakeScreenshot }) fired = true
        }
        assertTrue("OK sign must still be recognised from the side", fired)
    }
}
