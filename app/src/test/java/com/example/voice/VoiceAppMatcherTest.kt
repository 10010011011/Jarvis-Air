package com.example.voice

import com.example.model.InstalledAppInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceAppMatcherTest {

    private val sampleApps = listOf(
        InstalledAppInfo(
            packageName = "com.android.chrome",
            label = "Google Chrome",
            customAliases = listOf("browser", "web"),
        ),
        InstalledAppInfo(
            packageName = "com.google.android.youtube",
            label = "YouTube",
            customAliases = listOf("videos"),
        ),
        InstalledAppInfo(
            packageName = "com.whatsapp",
            label = "WhatsApp",
            customAliases = listOf("chat"),
        ),
        InstalledAppInfo(
            packageName = "com.spotify.music",
            label = "Spotify",
            customAliases = listOf("music"),
        ),
    )

    @Test
    fun openBrouserFuzzyMatchesCustomAliasBrowserForChrome() {
        val result = VoiceAppMatcher.matchBestApp("open brouser", sampleApps)
        assertNotNull("Expected a match for 'open brouser'", result)
        assertEquals("com.android.chrome", result!!.app.packageName)
        assertTrue("Should match via custom alias", result.matchedViaAlias)
        assertTrue("Confidence should be high, got ${result.score}", result.score >= 0.80f)
    }

    @Test
    fun openYouTubeWithSpacingFuzzyMatchesYouTube() {
        val result = VoiceAppMatcher.matchBestApp("open you tube", sampleApps)
        assertNotNull(result)
        assertEquals("com.google.android.youtube", result!!.app.packageName)
    }

    @Test
    fun jarvisAndClearBackgroundDetectorsWork() {
        assertTrue(VoiceCommandController.isJarvisWakeCommand("Jarvis"))
        assertTrue(VoiceCommandController.isJarvisWakeCommand("Hey Jarvis"))
        assertTrue(VoiceCommandController.isClearBackgroundCommand("clear background"))
        assertTrue(VoiceCommandController.isClearBackgroundCommand("please clear background apps"))
    }
}
