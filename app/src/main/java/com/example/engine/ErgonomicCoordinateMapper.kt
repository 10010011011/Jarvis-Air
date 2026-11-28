package com.example.engine

/**
 * Maps normalized front-camera hand coordinates (0..1) to full display pixels using
 * an Ergonomic Inner Box so users can comfortably reach all 4 screen corners with
 * minimal wrist travel. Front camera X is mirrored so moving your hand right moves
 * the cursor right.
 */
class ErgonomicCoordinateMapper(
    var insetX: Float = 0.22f,
    var insetY: Float = 0.20f,
    var mirrorX: Boolean = true,
) {
    fun mapToScreen(
        normalizedX: Float,
        normalizedY: Float,
        screenWidthPx: Int,
        screenHeightPx: Int,
    ): Pair<Float, Float> {
        val effectiveX = if (mirrorX) 1f - normalizedX else normalizedX
        val clampedInsetX = insetX.coerceIn(0.02f, 0.38f)
        val clampedInsetY = insetY.coerceIn(0.02f, 0.38f)

        val spanX = (1f - 2f * clampedInsetX).coerceAtLeast(0.15f)
        val spanY = (1f - 2f * clampedInsetY).coerceAtLeast(0.15f)

        val remappedX = ((effectiveX - clampedInsetX) / spanX).coerceIn(0f, 1f)
        val remappedY = ((normalizedY - clampedInsetY) / spanY).coerceIn(0f, 1f)

        val pxX = remappedX * screenWidthPx.coerceAtLeast(1).toFloat()
        val pxY = remappedY * screenHeightPx.coerceAtLeast(1).toFloat()
        return pxX to pxY
    }
}
