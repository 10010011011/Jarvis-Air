package com.example.ui.tutorial

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TutorialLessonsTest {

    @Test
    fun lessonCatalogHasUniqueIdsAndValidAnimationDurations() {
        val lessons = TutorialLessons.all

        assertFalse("Tutorial lesson catalog must not be empty", lessons.isEmpty())
        assertEquals(
            "Lesson IDs must be unique",
            lessons.size,
            lessons.map { it.id }.toSet().size,
        )

        lessons.forEach { lesson ->
            assertTrue("${lesson.id}: loopSeconds must be positive", lesson.loopSeconds > 0f)
            assertTrue("${lesson.id}: keyPhase must be in [0, 1]", lesson.keyPhase in 0f..1f)
            assertFalse("${lesson.id}: lesson steps must not be empty", lesson.steps.isEmpty())
            assertTrue(
                "${lesson.id}: every highlighted point must be a MediaPipe landmark",
                lesson.highlight.all { it in 0 until HandRig3D.LANDMARK_COUNT },
            )
        }
    }

    @Test
    fun everyLessonProducesFiniteMediaPipeLandmarksAcrossItsAnimation() {
        val phases = listOf(0f, 0.1f, 0.25f, 0.5f, 0.75f, 0.9f, 0.999f)

        TutorialLessons.all.forEach { lesson ->
            phases.forEach { phase ->
                val points = HandRig3D.build(lesson.pose(phase))

                assertEquals(
                    "${lesson.id} at phase $phase must produce exactly 21 landmarks",
                    HandRig3D.LANDMARK_COUNT,
                    points.size,
                )
                points.forEachIndexed { index, point ->
                    assertTrue(
                        "${lesson.id} landmark $index has non-finite x at phase $phase",
                        point.x.isFinite(),
                    )
                    assertTrue(
                        "${lesson.id} landmark $index has non-finite y at phase $phase",
                        point.y.isFinite(),
                    )
                    assertTrue(
                        "${lesson.id} landmark $index has non-finite z at phase $phase",
                        point.z.isFinite(),
                    )
                }
            }
        }
    }
}
