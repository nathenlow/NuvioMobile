package com.nuvio.app.core.text

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TokenSearchTest {
    @Test
    fun findsWholeTokensOnly() {
        assertTrue("show.dts.mkv".containsToken("dts"))
        assertTrue("dts".containsToken("dts"))
        assertTrue("xdts dts".containsToken("dts"))
        assertTrue("🎧dts🎧".containsToken("dts"))
        assertFalse("dtsx".containsToken("dts"))
        assertFalse("xdts".containsToken("dts"))
        assertFalse("".containsToken("dts"))
    }

    @Test
    fun agreesWithTheRegexItReplaces() {
        val random = Random(7)
        val tokens = listOf("aa", "a", "5.1", "dd+", "a a", "é")
        val alphabet = listOf("a", "a", "5", ".", "1", "d", "+", " ", "\n", "é", "🎧", "aa")
        repeat(20_000) {
            val text = List(random.nextInt(9)) { alphabet.random(random) }.joinToString("")
            tokens.forEach { token ->
                val regex = Regex("(^|[^a-z0-9])${Regex.escape(token)}([^a-z0-9]|\$)")
                assertEquals(regex.containsMatchIn(text), text.containsToken(token), "'$token' in '$text'")
            }
        }
    }

    @Test
    fun joinsTwoWordsInEveryWayReleaseNamesDo() {
        listOf("dolby vision", "dolby.vision", "dolby_vision", "dolby-vision", "dolbyvision").forEach { text ->
            assertTrue("show $text 2160p".containsAnyToken(joinedTokens("dolby", "vision")), text)
        }
        assertFalse("dolby digital vision".containsAnyToken(joinedTokens("dolby", "vision")))
    }
}
