package com.example.engine

import com.example.model.CursorMode
import com.example.model.LandmarkPoint
import org.junit.Assert.assertEquals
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

        var screenshotFired = false
        for (i in 0..20) {
            val out = classifier.processFrame(okHand, 1000L + i * 40L, 1080, 2400)
            if (out.events.any { it is GestureEvent.TakeScreenshot }) {
                screenshotFired = true
            }
        }
        assertTrue("OK sign held >= 500ms should trigger screenshot", screenshotFired)
    }

    @Test
    fun shakaHoldTriggersVoiceActivation() {
        val classifier = HandGestureClassifier()
        val shakaHand = syntheticHand(
            indexUp = false,
            middleUp = false,
            ringUp = false,
            pinkyUp = true,
            thumbOut = true,
        )

        var voiceFired = false
        for (i in 0..14) {
            val out = classifier.processFrame(shakaHand, 2000L + i * 40L, 1080, 2400)
            if (out.events.any { it is GestureEvent.ActivateVoice }) {
                voiceFired = true
            }
        }
        assertTrue("Shaka sign held >= 300ms should activate voice listener", voiceFired)
    }

    @Test
    fun thumbFlickLeftTriggersSystemBack() {
        val classifier = HandGestureClassifier()
        var backFired = false
        // Flick mirrored left means raw wristX increases across frames (1f - x moves left)
        val rawXs = listOf(0.42f, 0.43f, 0.48f, 0.56f, 0.64f)
        rawXs.forEachIndexed { idx, x ->
            val hand = syntheticHand(
                wristX = x,
                thumbOutMirroredLeft = true,
            )
            val out = classifier.processFrame(hand, 3000L + idx * 35L, 1080, 2400)
            if (out.events.any { it is GestureEvent.SystemBack }) {
                backFired = true
            }
        }
        assertTrue("Thumb flick left should trigger SystemBack", backFired)
    }

    @Test
    fun threeFingersSlideAdjustsVolume() {
        val classifier = HandGestureClassifier()
        var volumeUpFired = false
        val ys = listOf(0.75f, 0.75f, 0.73f, 0.68f, 0.62f)
        ys.forEachIndexed { idx, y ->
            val hand = syntheticHand(
                wristY = y,
                indexUp = true,
                middleUp = true,
                ringUp = true,
                pinkyUp = false,
            )
            val out = classifier.processFrame(hand, 4000L + idx * 70L, 1080, 2400)
            if (out.events.any { it is GestureEvent.VolumeStep && it.direction > 0 }) {
                volumeUpFired = true
            }
        }
        assertTrue("Three fingers sliding upward should trigger VolumeStep(+1)", volumeUpFired)
    }

    @Test
    fun openPalmStillClutchPausesAndWakesTracking() {
        val classifier = HandGestureClassifier()
        val openPalm = syntheticHand(
            indexUp = true,
            middleUp = true,
            ringUp = true,
            pinkyUp = true,
        )

        var pausedEvent = false
        var lastMode = CursorMode.HOVER
        for (i in 0..45) {
            val out = classifier.processFrame(openPalm, 5000L + i * 45L, 1080, 2400)
            lastMode = out.cursorMode
            if (out.events.any { it is GestureEvent.ClutchToggled && it.paused }) {
                pausedEvent = true
            }
        }
        assertTrue("Open palm held still 1.5s should pause tracking", pausedEvent)
        assertEquals(CursorMode.PAUSED, lastMode)
    }

    @Test
    fun pinchQuickTriggersTapAndPinchHoldTriggersLongPress() {
        val classifier = HandGestureClassifier()
        val pointHand = syntheticHand(indexUp = true)
        val pinchHand = syntheticHand(indexUp = false, pinchThumbIndex = true)

        classifier.processFrame(pointHand, 100L, 1080, 2400)
        classifier.processFrame(pointHand, 140L, 1080, 2400)

        classifier.processFrame(pinchHand, 200L, 1080, 2400)
        classifier.processFrame(pinchHand, 240L, 1080, 2400)
        classifier.processFrame(pinchHand, 320L, 1080, 2400)
        classifier.processFrame(pointHand, 370L, 1080, 2400)
        val releaseOut = classifier.processFrame(pointHand, 410L, 1080, 2400)
        assertTrue(
            "Quick pinch release should dispatch Tap",
            releaseOut.events.any { it is GestureEvent.Tap },
        )

        var longPressFired = false
        for (i in 0..16) {
            val out = classifier.processFrame(pinchHand, 1000L + i * 45L, 1080, 2400)
            if (out.events.any { it is GestureEvent.LongPress }) {
                longPressFired = true
            }
        }
        assertTrue("Pinch-and-hold >= 450ms should dispatch LongPress", longPressFired)
    }
}
