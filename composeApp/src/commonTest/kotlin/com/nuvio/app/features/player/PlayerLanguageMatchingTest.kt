package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerLanguageMatchingTest {
    private fun track(index: Int, label: String, language: String?, forced: Boolean = false) =
        SubtitleTrack(index = index, id = "$index", label = label, language = language, isForced = forced)

    private fun pick(tracks: List<SubtitleTrack>, vararg targets: String) =
        findBestInternalSubtitleTrackIndex(tracks, targets.toList(), normalOnly = true)

    @Test
    fun regionalSpellingsShareOneCode() {
        for (normalize in listOf<(String) -> String?>(::normalizeLanguageCode, SubtitleLanguageMatching::normalizeLanguageCode)) {
            assertEquals("es", normalize("es-ES"))
            assertEquals("es-419", normalize("es-MX"))
            assertEquals("zh-tw", normalize("zh-Hant-HK"))
            assertEquals("zh-cn", normalize("zh-Hans-CN"))
            assertEquals("pt-br", normalize("pt-BR"))
            assertEquals("en-us", normalize("en-US"))
        }
        assertEquals("es", SubtitleLanguageMatching.normalizeLanguageCode("Spanish (Castellano)"))
    }

    @Test
    fun deviceLanguagesLoseARegionThatDoesNotMatter() {
        assertEquals(
            listOf("en", "es-419", "es", "de"),
            resolvePreferredSubtitleLanguageTargets("device", "de", listOf("en-us", "en", "es-mx", "es")),
        )
    }

    @Test
    fun castilianAddonSubtitleCountsAsSpanish() {
        assertTrue(SubtitleLanguageMatching.matchesLanguageCode("es-ES", "es"))
        assertFalse(SubtitleLanguageMatching.matchesLanguageCode("es-MX", "es"))
    }

    @Test
    fun chineseScriptBreaksTheTie() {
        val tracks = listOf(track(0, "Chinese (Simplified)", "zh"), track(1, "Chinese (Traditional)", "zh"))
        assertEquals(1, pick(tracks, "zh-tw"))
        assertEquals(0, pick(tracks, "zh-cn"))
    }

    @Test
    fun secondaryLanguageIsUsedWhenARegionalPrimaryIsMissing() {
        val tracks = listOf(track(0, "English", "en"))
        assertEquals(0, pick(tracks, "pt-br", "en"))
        assertEquals(0, pick(tracks, "es-419", "en"))
    }

    @Test
    fun labelDoesNotOverrideTheLanguageTag() {
        assertFalse(subtitleTrackMatchesLanguage(track(0, "English [HI]", "en"), "hi"))
        assertFalse(subtitleTrackMatchesLanguage(track(0, "Malayalam", null), "ms"))
        assertTrue(subtitleTrackMatchesLanguage(track(0, "Hindi", null), "hi"))
        assertTrue(subtitleTrackMatchesLanguage(track(0, "Indonesian", "may"), "id"))
    }

    @Test
    fun rememberedTrackIdNeedsTheSameLanguageAndForcedState() {
        val tracks = listOf(
            track(0, "English Forced", "en", forced = true),
            track(1, "English SDH", "en"),
            track(2, "French", "fr"),
            track(3, "English", "en"),
        )
        val saved = PersistedPlayerTrackPreference(
            subtitleTrackId = "2",
            subtitleLanguage = "en",
            subtitleName = "English",
            subtitleIsForced = false,
        )
        assertEquals(3, findPersistedSubtitleTrackIndex(tracks, saved))
        assertEquals(1, findPersistedSubtitleTrackIndex(tracks, saved.copy(subtitleName = "English SDH")))
        assertEquals(-1, findPersistedSubtitleTrackIndex(tracks.take(1), saved))
    }

    @Test
    fun strippingSdhKeepsDialogue() {
        assertEquals("Remember this: never go back", SubtitleSdhFilter.filter("Remember this: never go back"))
        assertEquals("Hello", SubtitleSdhFilter.filter("JOHN: Hello"))
        assertEquals("- Hello", SubtitleSdhFilter.filter("- Man 1: Hello"))
    }

    @Test
    fun externalPlayerSubtitlesFollowTheTargetOrder() {
        assertEquals(
            listOf("en", "fr"),
            listOf("fr", "de", "en").inPreferredLanguages(listOf("en", "fr")) { it },
        )
    }
}
