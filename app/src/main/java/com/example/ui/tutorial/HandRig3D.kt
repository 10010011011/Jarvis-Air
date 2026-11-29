package com.example.ui.tutorial

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A tiny forward-kinematics hand model used by the 3D tutorial.
 *
 * Model space: x = right, y = up, z = towards the viewer. The default view is the PALM side facing the
 * viewer with the fingers pointing up and the thumb on the left. One unit = one palm length
 * (wrist -> middle finger knuckle), exactly the unit the gesture classifier measures with, so the
 * tutorial poses are the same poses the app recognises (verified by unit tests).
 *
 * Landmark indices match MediaPipe: 0 wrist, 1-4 thumb, 5-8 index, 9-12 middle, 13-16 ring, 17-20 pinky.
 */
data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
    fun length(): Float = sqrt(x * x + y * y + z * z)
    fun normalized(): Vec3 {
        val l = length()
        return if (l < 1e-6f) this else Vec3(x / l, y / l, z / l)
    }

    companion object {
        val ZERO = Vec3(0f, 0f, 0f)
        fun lerp(a: Vec3, b: Vec3, t: Float) = Vec3(
            a.x + (b.x - a.x) * t,
            a.y + (b.y - a.y) * t,
            a.z + (b.z - a.z) * t,
        )
    }
}

/**
 * One frame of the hand.
 * @param flex curl of index, middle, ring, pinky: 0 = straight, 1 = tight fist finger.
 * @param thumbOut 0 = thumb folded over the palm, 1 = thumb stretched out to the side.
 * @param thumbFinger finger (0 index .. 3 pinky) the thumb tip should touch, or -1.
 * @param thumbToFinger how much of the way the thumb tip travels from its rest position to that fingertip.
 * @param rollZ rotation of the whole hand around the viewing axis (PI = fingers point down).
 * @param offsetX screen-space translation used to animate motion (palm lengths).
 */
data class HandPoseSpec(
    val flex: FloatArray = floatArrayOf(0f, 0f, 0f, 0f),
    val spread: Float = 0.35f,
    val thumbOut: Float = 0f,
    val thumbFinger: Int = -1,
    val thumbToFinger: Float = 0f,
    val rollZ: Float = 0f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
)

object HandRig3D {

    private val MCP = arrayOf(
        Vec3(-0.30f, 0.95f, 0f), // index
        Vec3(0.00f, 1.00f, 0f), // middle
        Vec3(0.28f, 0.95f, 0f), // ring
        Vec3(0.52f, 0.80f, 0f), // pinky
    )
    private val SEGMENTS = arrayOf(
        floatArrayOf(0.45f, 0.28f, 0.22f),
        floatArrayOf(0.50f, 0.32f, 0.24f),
        floatArrayOf(0.45f, 0.30f, 0.23f),
        floatArrayOf(0.35f, 0.22f, 0.20f),
    )
    private val SPLAY = floatArrayOf(-0.10f, -0.01f, 0.07f, 0.16f)
    private val THUMB_CMC = Vec3(-0.25f, 0.25f, 0.10f)
    private val THUMB_OUT = Vec3(-1.02f, 0.62f, 0.12f)
    private val THUMB_FOLDED = Vec3(-0.05f, 0.50f, 0.30f)

    const val LANDMARK_COUNT = 21
    val BONES: List<Pair<Int, Int>> = listOf(
        0 to 1, 1 to 2, 2 to 3, 3 to 4,
        0 to 5, 5 to 6, 6 to 7, 7 to 8,
        0 to 9, 9 to 10, 10 to 11, 11 to 12,
        0 to 13, 13 to 14, 14 to 15, 15 to 16,
        0 to 17, 17 to 18, 18 to 19, 19 to 20,
        5 to 9, 9 to 13, 13 to 17,
    )

    /** Which finger (0 thumb .. 4 pinky) a landmark belongs to, for colouring. */
    fun fingerOf(landmark: Int): Int = if (landmark == 0) -1 else (landmark - 1) / 4

    private fun fingerDir(finger: Int, angle: Float, spread: Float): Vec3 {
        val sx = SPLAY[finger] * (0.3f + spread * 1.4f)
        return Vec3(sx, cos(angle), sin(angle)).normalized()
    }

    private fun fingerJoints(finger: Int, flex: Float, spread: Float): Array<Vec3> {
        val f = flex.coerceIn(0f, 1f)
        val a1 = f * (80f * PI.toFloat() / 180f)
        val a2 = a1 + f * (100f * PI.toFloat() / 180f)
        val a3 = a2 + f * (70f * PI.toFloat() / 180f)
        val seg = SEGMENTS[finger]
        val mcp = MCP[finger]
        val pip = mcp + fingerDir(finger, a1, spread) * seg[0]
        val dip = pip + fingerDir(finger, a2, spread) * seg[1]
        val tip = dip + fingerDir(finger, a3, spread) * seg[2]
        return arrayOf(mcp, pip, dip, tip)
    }

    /** Builds the 21 landmarks of [spec] in hand-local model space (offset not applied). */
    fun build(spec: HandPoseSpec): Array<Vec3> {
        val pts = Array(LANDMARK_COUNT) { Vec3.ZERO }
        val tips = Array(4) { Vec3.ZERO }
        for (finger in 0 until 4) {
            val j = fingerJoints(finger, spec.flex[finger], spec.spread)
            val base = 5 + finger * 4
            pts[base] = j[0]
            pts[base + 1] = j[1]
            pts[base + 2] = j[2]
            pts[base + 3] = j[3]
            tips[finger] = j[3]
        }

        var target = Vec3.lerp(THUMB_FOLDED, THUMB_OUT, spec.thumbOut.coerceIn(0f, 1f))
        if (spec.thumbFinger in 0..3 && spec.thumbToFinger > 0f) {
            target = Vec3.lerp(target, tips[spec.thumbFinger], spec.thumbToFinger.coerceIn(0f, 1f))
        }
        val d = target - THUMB_CMC
        val bow = Vec3(0f, 0f, 1f) * (d.length() * 0.10f)
        pts[1] = THUMB_CMC
        pts[2] = THUMB_CMC + d * 0.36f + bow
        pts[3] = THUMB_CMC + d * 0.70f + bow
        pts[4] = target

        if (spec.rollZ != 0f) {
            val c = cos(spec.rollZ)
            val s = sin(spec.rollZ)
            val pivot = Vec3(0f, 0.55f, 0f)
            for (i in pts.indices) {
                val p = pts[i] - pivot
                pts[i] = Vec3(p.x * c - p.y * s, p.x * s + p.y * c, p.z) + pivot
            }
        }
        return pts
    }

    fun rotateY(v: Vec3, yaw: Float): Vec3 {
        val c = cos(yaw)
        val s = sin(yaw)
        return Vec3(v.x * c + v.z * s, v.y, -v.x * s + v.z * c)
    }

    fun rotateX(v: Vec3, pitch: Float): Vec3 {
        val c = cos(pitch)
        val s = sin(pitch)
        return Vec3(v.x, v.y * c - v.z * s, v.y * s + v.z * c)
    }
}
