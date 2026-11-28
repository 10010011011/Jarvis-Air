package com.example.voice

import com.example.model.InstalledAppInfo
import com.example.model.VoiceMatchResult
import kotlin.math.max
import kotlin.math.min

/**
 * High-accuracy fuzzy voice app matcher combining exact, prefix/token, normalized Levenshtein,
 * Jaro-Winkler, and phonetic consonant skeleton similarity.
 * Custom user-defined aliases (e.g. "browser" -> Google Chrome) receive priority boost so
 * phonetic speech recognition slips like "open brouser" reliably launch Chrome.
 */
object VoiceAppMatcher {

    private val OPEN_PREFIX_REGEX = Regex(
        "^(?:hey\\s+jarvis\\s+|jarvis\\s+)?(?:please\\s+)?(?:open|launch|start|run)\\s+",
        RegexOption.IGNORE_CASE,
    )

    fun extractAppQuery(spokenText: String): String? {
        val trimmed = spokenText.trim()
        if (!OPEN_PREFIX_REGEX.containsMatchIn(trimmed)) return null
        val target = trimmed.replaceFirst(OPEN_PREFIX_REGEX, "").trim()
        return target.ifEmpty { null }
    }

    fun matchBestApp(
        rawQuery: String,
        apps: List<InstalledAppInfo>,
        minScore: Float = 0.58f,
    ): VoiceMatchResult? {
        val query = normalize(extractAppQuery(rawQuery) ?: rawQuery)
        if (query.isEmpty() || apps.isEmpty()) return null

        var best: VoiceMatchResult? = null
        for (app in apps) {
            // 1. Score all user-defined custom aliases (with slight priority tie-breaker)
            for (alias in app.customAliases) {
                val normAlias = normalize(alias)
                if (normAlias.isEmpty()) continue
                val rawScore = similarityScore(query, normAlias)
                val boosted = (rawScore + 0.04f).coerceAtMost(1f)
                if (boosted >= minScore && (best == null || boosted > best.score)) {
                    best = VoiceMatchResult(
                        app = app,
                        matchedTerm = alias,
                        score = boosted,
                        matchedViaAlias = true,
                    )
                }
            }

            // 2. Score the app's official launcher label
            val normLabel = normalize(app.label)
            if (normLabel.isNotEmpty()) {
                val labelScore = similarityScore(query, normLabel)
                if (labelScore >= minScore && (best == null || labelScore > best.score)) {
                    best = VoiceMatchResult(
                        app = app,
                        matchedTerm = app.label,
                        score = labelScore,
                        matchedViaAlias = false,
                    )
                }
            }
        }
        return best
    }

    fun similarityScore(query: String, candidate: String): Float {
        if (query == candidate) return 1.0f

        val compactQuery = query.replace(" ", "")
        val compactCand = candidate.replace(" ", "")
        if (compactQuery == compactCand) return 0.99f

        // Direct token match (e.g. "chrome" in "google chrome")
        val candTokens = candidate.split(" ").filter { it.isNotEmpty() }
        val queryTokens = query.split(" ").filter { it.isNotEmpty() }
        var tokenBest = 0f
        if (candTokens.size > 1 && queryTokens.size == 1) {
            for (token in candTokens) {
                if (token == query) {
                    tokenBest = max(tokenBest, 0.94f)
                } else {
                    tokenBest = max(tokenBest, combinedEditScore(query, token) * 0.93f)
                }
            }
        }

        val fullEdit = combinedEditScore(compactQuery, compactCand)
        val phonetic = combinedEditScore(phoneticKey(compactQuery), phoneticKey(compactCand)) * 0.95f
        val prefixBonus = if (compactCand.startsWith(compactQuery) && compactQuery.length >= 3) 0.90f else 0f

        return max(max(fullEdit, phonetic), max(tokenBest, prefixBonus))
    }

    private fun combinedEditScore(a: String, b: String): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        if (a == b) return 1f
        val lev = normalizedLevenshtein(a, b)
        val jw = jaroWinkler(a, b)
        return (lev * 0.55f + jw * 0.45f).coerceIn(0f, 1f)
    }

    private fun normalizedLevenshtein(a: String, b: String): Float {
        val m = a.length
        val n = b.length
        val prev = IntArray(n + 1) { it }
        val curr = IntArray(n + 1)
        for (i in 1..m) {
            curr[0] = i
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(
                    min(curr[j - 1] + 1, prev[j] + 1),
                    prev[j - 1] + cost,
                )
            }
            System.arraycopy(curr, 0, prev, 0, n + 1)
        }
        val maxLen = max(m, n).coerceAtLeast(1)
        return 1f - (prev[n].toFloat() / maxLen.toFloat())
    }

    private fun jaroWinkler(s1: String, s2: String): Float {
        val len1 = s1.length
        val len2 = s2.length
        if (len1 == 0 || len2 == 0) return 0f
        val matchDist = max(0, max(len1, len2) / 2 - 1)
        val s1Matches = BooleanArray(len1)
        val s2Matches = BooleanArray(len2)
        var matches = 0
        for (i in 0 until len1) {
            val start = max(0, i - matchDist)
            val end = min(i + matchDist + 1, len2)
            for (j in start until end) {
                if (s2Matches[j] || s1[i] != s2[j]) continue
                s1Matches[i] = true
                s2Matches[j] = true
                matches++
                break
            }
        }
        if (matches == 0) return 0f
        var transpositions = 0
        var k = 0
        for (i in 0 until len1) {
            if (!s1Matches[i]) continue
            while (!s2Matches[k]) k++
            if (s1[i] != s2[k]) transpositions++
            k++
        }
        val m = matches.toFloat()
        val jaro = (m / len1 + m / len2 + (m - transpositions / 2f) / m) / 3f
        var prefix = 0
        val maxPrefix = min(4, min(len1, len2))
        while (prefix < maxPrefix && s1[prefix] == s2[prefix]) prefix++
        return jaro + prefix * 0.1f * (1f - jaro)
    }

    private fun phoneticKey(input: String): String {
        val sb = StringBuilder(input.length)
        val normalized = input
            .replace("ph", "f")
            .replace("ou", "o")
            .replace("ow", "o")
            .replace("ck", "k")
            .replace("c", "k")
            .replace("z", "s")
            .replace("y", "i")
        var prev = '\u0000'
        for (ch in normalized) {
            if (ch != prev) {
                sb.append(ch)
                prev = ch
            }
        }
        return sb.toString()
    }

    fun normalize(raw: String): String {
        return raw.lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
