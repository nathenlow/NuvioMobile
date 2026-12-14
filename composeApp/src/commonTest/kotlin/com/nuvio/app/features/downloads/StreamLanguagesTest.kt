package com.nuvio.app.features.downloads

import com.nuvio.app.features.streams.StreamItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StreamLanguagesTest {
    private fun stream(name: String, description: String? = null) = StreamItem(
        name = name,
        description = description,
        url = "https://cdn.example/a.mkv",
        addonName = "AIOStreams",
        addonId = "addon:aio",
    )

    private fun original(language: String, name: String, title: String = "Show") =
        stream(name).matchesAudioLanguages(listOf(LANGUAGE_ORIGINAL), ProfileTitle(language, title)) == true

    private fun notStated(name: String) =
        stream(name).matchesAudioLanguages(listOf(LANGUAGE_NOT_STATED), ProfileTitle("ja", "Show")) == true

    @Test
    fun untaggedReleasesAreNotStated() {
        listOf("Show.S01E01.1080p.WEB-DL.x264", "[SubsPlease] Show - 01 (1080p)", "Show.S01E01.1080p.Eng.Subs").forEach {
            assertTrue(notStated(it), it)
            assertFalse(original("ja", it), it)
        }
        listOf("Show 01 VOSTFR", "Show 01 MULTi", "Show 01 Dual Audio", "Show 01 Hindi").forEach {
            assertFalse(notStated(it), it)
        }
        assertTrue(original("ja", "Show 01 VOSTFR"))
    }

    @Test
    fun severalChoicesMatchAnyOfThem() {
        val condition = ProfileCondition(
            type = ProfileConditionType.Language,
            values = listOf(LANGUAGE_ORIGINAL, LANGUAGE_NOT_STATED),
        )
        val title = ProfileTitle("ja", "Show")
        assertTrue(condition.matches(stream("Show 1080p"), 1080, title))
        assertTrue(condition.matches(stream("Show Japanese"), 1080, title))
        assertFalse(condition.matches(stream("Show Hindi"), 1080, title))
        val english = ProfileCondition(type = ProfileConditionType.Language, values = listOf("en"))
        assertTrue(english.matches(stream("Show 🇬🇧"), 1080, null))
        assertFalse(english.matches(stream("Show Eng Subs"), 1080, null))
    }

    @Test
    fun wordsFromTheOlderConditionStillMatch() {
        val condition = ProfileCondition(type = ProfileConditionType.Language, text = "ita, multi")
        assertTrue(condition.matches(stream("Show MULTi"), 1080))
        assertFalse(condition.matches(stream("Show 1080p"), 1080))
    }

    @Test
    fun dubsInOtherLanguagesDoNotCount() {
        assertFalse(original("en", "Show.S01E01.1080p.Hindi.Dubbed"))
        assertFalse(original("ja", "Show 01 English Dub"))
        assertFalse(original("ko", "Show.S01E01.FRENCH.1080p"))
        assertFalse(original("en", "Show.S01E01 🇮🇹"))
        assertFalse(original("en", "Show 01 Dubbed"))
    }

    @Test
    fun namedOrExtraTracksCount() {
        assertTrue(original("ja", "Show 01 Japanese 1080p"))
        assertTrue(original("ja", "Show 01 🇯🇵 / 🇬🇧"))
        assertTrue(original("en", "Show.S01E01.Hindi.Dual.Audio"))
        assertTrue(original("en", "Show.S01E01.MULTi.1080p"))
        assertTrue(original("cn", "Show.S01E01.Cantonese"))
    }

    @Test
    fun flagsAfterASpeechBubbleAreSubtitles() {
        val formatted = "⚡ FHD\n🔉 🇯🇵 [💬 🇬🇧] » [BEST]"
        assertTrue(original("ja", formatted))
        assertFalse(original("en", formatted))
        assertTrue(stream(formatted).saysEmbeddedSubtitle())
    }

    @Test
    fun wordsOfTheTitleAreNotLanguages() {
        val untagged = stream("The.French.Dispatch.2021.1080p")
        val title = ProfileTitle("en", "The French Dispatch")
        assertTrue(untagged.matchesAudioLanguages(listOf(LANGUAGE_NOT_STATED), title) == true)
        assertFalse(untagged.matchesAudioLanguages(listOf("fr"), title) == true)
        assertFalse(original("en", "The.French.Dispatch.2021.German.1080p", title = "The French Dispatch"))
    }

    @Test
    fun unknownOriginalLanguageMatchesNeitherWay() {
        val is_ = ProfileCondition(type = ProfileConditionType.Language, values = listOf(LANGUAGE_ORIGINAL))
        val isNot = is_.copy(negate = true)
        val unknown = ProfileTitle(null, "Show")
        assertFalse(is_.matches(stream("Show 1080p"), 1080, unknown))
        assertFalse(isNot.matches(stream("Show 1080p"), 1080, unknown))
        assertTrue(isNot.matches(stream("Show Hindi"), 1080, ProfileTitle("en", "Show")))
    }

    @Test
    fun embeddedSubtitlesAreReadFromTheName() {
        listOf("Show Eng Subs", "Show ESub", "Show Multi-Subs", "Show [Multiple Subtitle]", "Show VOSTFR").forEach {
            assertTrue(stream(it).saysEmbeddedSubtitle(), it)
        }
        listOf("[SubsPlease] Show", "Show 1080p", "Show no subs", "Show HardSub").forEach {
            assertFalse(stream(it).saysEmbeddedSubtitle(), it)
        }
        assertEquals(true, stream("Show", description = "Subtitles: English").saysEmbeddedSubtitle())
    }
}
