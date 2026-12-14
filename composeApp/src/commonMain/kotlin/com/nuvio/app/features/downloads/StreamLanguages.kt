package com.nuvio.app.features.downloads

import com.nuvio.app.features.player.normalizeLanguageCode
import com.nuvio.app.features.streams.StreamItem

/**
 * What a profile needs to know about the title being downloaded, beyond the stream itself.
 * [originalLanguage] is TMDB's original language code, or null when it could not be found.
 */
internal data class ProfileTitle(val originalLanguage: String?, val name: String)

/** One language as release names write it: words and three letter codes, plus country flags. */
private class ReleaseLanguage(val code: String, val words: String, val flags: List<String> = emptyList()) {
    val regex = Regex("(?<![a-z0-9])(?:$words)(?![a-z0-9])")
}

// Three letter codes that are also common words (tel, ben, tam, dan, nor, per, fin) are left out.
private val releaseLanguages = listOf(
    ReleaseLanguage("en", "english|eng", listOf("🇬🇧", "🇺🇸")),
    ReleaseLanguage("ja", "japanese|jpn|jap", listOf("🇯🇵")),
    ReleaseLanguage("ko", "korean|kor", listOf("🇰🇷")),
    ReleaseLanguage("zh", "chinese|mandarin|cantonese|chi|zho", listOf("🇨🇳", "🇭🇰", "🇹🇼")),
    ReleaseLanguage("fr", "french|truefrench|fre|fra|vff", listOf("🇫🇷")),
    ReleaseLanguage("de", "german|ger|deu", listOf("🇩🇪")),
    ReleaseLanguage("es", "spanish|latino|castellano|español|spa", listOf("🇪🇸", "🇲🇽")),
    ReleaseLanguage("it", "italian|ita", listOf("🇮🇹")),
    ReleaseLanguage("ru", "russian|rus", listOf("🇷🇺")),
    ReleaseLanguage("pt", "portuguese|dublado|por", listOf("🇵🇹", "🇧🇷")),
    ReleaseLanguage("hi", "hindi|hin", listOf("🇮🇳")),
    // The Indian flag stands for any of the country's languages.
    ReleaseLanguage("ta", "tamil", listOf("🇮🇳")),
    ReleaseLanguage("te", "telugu", listOf("🇮🇳")),
    ReleaseLanguage("ml", "malayalam", listOf("🇮🇳")),
    ReleaseLanguage("kn", "kannada", listOf("🇮🇳")),
    ReleaseLanguage("bn", "bengali", listOf("🇮🇳")),
    ReleaseLanguage("th", "thai|tha", listOf("🇹🇭")),
    ReleaseLanguage("tr", "turkish|tur", listOf("🇹🇷")),
    ReleaseLanguage("pl", "polish|pol", listOf("🇵🇱")),
    ReleaseLanguage("nl", "dutch|nld", listOf("🇳🇱")),
    ReleaseLanguage("sv", "swedish|swe", listOf("🇸🇪")),
    ReleaseLanguage("no", "norwegian", listOf("🇳🇴")),
    ReleaseLanguage("da", "danish", listOf("🇩🇰")),
    ReleaseLanguage("fi", "finnish", listOf("🇫🇮")),
    ReleaseLanguage("ar", "arabic|ara", listOf("🇸🇦")),
    ReleaseLanguage("vi", "vietnamese|vie", listOf("🇻🇳")),
    ReleaseLanguage("id", "indonesian", listOf("🇮🇩")),
    ReleaseLanguage("uk", "ukrainian|ukr", listOf("🇺🇦")),
    ReleaseLanguage("cs", "czech|cze", listOf("🇨🇿")),
    ReleaseLanguage("hu", "hungarian|hun", listOf("🇭🇺")),
    ReleaseLanguage("el", "greek", listOf("🇬🇷")),
    ReleaseLanguage("he", "hebrew|heb", listOf("🇮🇱")),
    ReleaseLanguage("fa", "persian|farsi", listOf("🇮🇷")),
    ReleaseLanguage("ro", "romanian", listOf("🇷🇴")),
)

private val languageWords = releaseLanguages.joinToString("|") { it.words }

private fun token(pattern: String) = Regex("(?<![a-z0-9])(?:$pattern)(?![a-z0-9])")

private const val SUBS = "sub(?:s|bed|titles?|titled)?"

// "Eng Subs", "Multi-Subs", "Subtitles: English": these name subtitle languages, not audio ones.
private val subtitlePhrases = token(
    "(?:(?:$languageWords|multi|multiple)[ ._-]*)+$SUBS" +
        "|$SUBS(?:[ ._:-]+(?:$languageWords))+" +
        "|[em][ ._-]?subs?|softsubs?|$SUBS",
)

private val noSubtitle = token("(?:no|without)[ ._-]?$SUBS|hard[ ._-]?(?:coded[ ._-]?)?subs?|hc")

// Formatters such as AIOStreams list subtitle languages after a speech bubble: "[💬 🇬🇧]".
private val subtitleList = Regex("(?:💬|📝)[^\\]\n|»]*")

private fun String.namesLanguage(): Boolean =
    releaseLanguages.any { language -> language.regex.containsMatchIn(this) || language.flags.any { it in this } }

// Fansub tags for "original audio with French or Spanish subtitles".
private val originalWithSubtitles = token("vostfr|vose|subfrench")

private val originalAudio = token("original[ ._-]?audio")
private val dualAudio = token("dual(?:[ ._-]?audio)?")
private val multiAudio = token("multi(?:[ ._-]?audio)?")

/** Removes the title, so "The French Dispatch" or "The Italian Job" do not read as a language. */
private fun String.withoutTitle(title: String): String {
    val words = title.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return this
    return replace(Regex(words.joinToString("[^\\p{L}\\p{N}|]+") { Regex.escape(it) }), " ")
}

private fun baseLanguage(code: String?): String? {
    val base = normalizeLanguageCode(code)?.substringBefore('-') ?: return null
    // TMDB writes Cantonese as "cn".
    return if (base == "cn" || base == "yue" || base == "cmn") "zh" else base
}

/** True when the stream's name or description says it carries subtitles inside the file. */
internal fun StreamItem.saysEmbeddedSubtitle(): Boolean {
    val text = searchableText()
    if (noSubtitle.containsMatchIn(text)) return false
    return subtitlePhrases.containsMatchIn(text) || originalWithSubtitles.containsMatchIn(text) ||
        subtitleList.findAll(text).any { it.value.namesLanguage() }
}

/** The audio language choice that stands for the language the title was made in. */
internal const val LANGUAGE_ORIGINAL = "original"

/** The audio language choice for streams that name no audio language at all. */
internal const val LANGUAGE_NOT_STATED = "unstated"

/** The languages an audio language condition can name, as ISO 639-1 codes. */
internal val audioLanguageCodes: List<String> = releaseLanguages.map { it.code }

/**
 * Whether the stream's audio is one of [choices] (language codes, [LANGUAGE_ORIGINAL] or
 * [LANGUAGE_NOT_STATED]), judged from what it says about itself. Null when that cannot be told:
 * the original language was asked for and is unknown, and no other choice matched.
 */
internal fun StreamItem.matchesAudioLanguages(choices: List<String>, title: ProfileTitle?): Boolean? {
    val full = searchableText().let { if (title != null) it.withoutTitle(title.name) else it }
    val saysOriginal = originalWithSubtitles.containsMatchIn(full) || originalAudio.containsMatchIn(full)
    val text = full.replace(subtitleList, " ").replace(subtitlePhrases, " ")
    val stated = buildSet {
        releaseLanguages.forEach { language ->
            if (language.regex.containsMatchIn(text) || language.flags.any { it in text }) add(language.code)
        }
        clientResolve?.stream?.raw?.parsed?.languages.orEmpty()
            .mapNotNullTo(this) { reported -> baseLanguage(reported)?.takeIf { it in audioLanguageCodes } }
    }
    val multi = multiAudio.containsMatchIn(text)
    val dual = dualAudio.containsMatchIn(text)
    val original = baseLanguage(title?.originalLanguage)

    // Multi audio releases keep the original, and "dual audio" with one language named means that one
    // plus the original.
    val hasOriginal = original != null &&
        (saysOriginal || original in stated || multi || (dual && stated.size < 2))
    val notStated = stated.isEmpty() && !saysOriginal && !multi && !dual

    val matched = choices.any { choice ->
        when (choice) {
            LANGUAGE_ORIGINAL -> hasOriginal
            LANGUAGE_NOT_STATED -> notStated
            else -> choice in stated
        }
    }
    return if (!matched && original == null && LANGUAGE_ORIGINAL in choices) null else matched
}
