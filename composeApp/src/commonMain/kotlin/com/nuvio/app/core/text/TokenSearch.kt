package com.nuvio.app.core.text

/**
 * True when [token] stands on its own in this text: no a-z or 0-9 right before or after it. Both must
 * already be lowercase. Finds what the regex `(?<![a-z0-9])token(?![a-z0-9])` finds, but stream lists
 * run dozens of these on every stream and a plain search is many times faster than a regex.
 */
internal fun String.containsToken(token: String): Boolean {
    if (token.isEmpty()) return false
    var start = indexOf(token)
    while (start >= 0) {
        val end = start + token.length
        if ((start == 0 || !this[start - 1].isTokenChar()) && (end == length || !this[end].isTokenChar())) return true
        start = indexOf(token, start + 1)
    }
    return false
}

/** True when any of [tokens] stands on its own in this text. See [containsToken]. */
internal fun String.containsAnyToken(tokens: List<String>): Boolean = tokens.any { containsToken(it) }

/** The ways release names join two words: "dolby vision", "dolby.vision", "dolby_vision", "dolby-vision", "dolbyvision". */
internal fun joinedTokens(first: String, second: String): List<String> =
    listOf(" ", ".", "_", "-", "").map { separator -> first + separator + second }

private fun Char.isTokenChar(): Boolean = this in 'a'..'z' || this in '0'..'9'
