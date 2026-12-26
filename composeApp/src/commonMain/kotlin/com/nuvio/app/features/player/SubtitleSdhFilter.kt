package com.nuvio.app.features.player

internal object SubtitleSdhFilter {
    private val squareBrackets = Regex("\\[[^]]*][ \\t]*")
    private val parentheses = Regex(
        "(?:\\((?=[A-Za-z0-9 '#.,\\\"\\\\\\-\\r\\n]*\\))(?![0-9]*\\))[^)]*\\)|" +
            "（(?=[A-Za-z0-9 '#.,\\\"\\\\\\-\\r\\n]*）)(?![0-9]*）)[^）]*）)[ \\t]*",
    )
    // A speaker is named in capitals ("NARRATOR:"), as a name of several words ("Man 1:") or in brackets.
    // One word in sentence case ("Listen: ...") or a phrase is dialogue and stays.
    private val speakerLabel = Regex(
        "(?m)^([ \\t]*-[ \\t]*)?(?:(?=[^:\\r\\n]*[A-Z])[A-Z0-9 ()'#.,&/-]+|[A-Z][A-Za-z'.]*(?: (?:[A-Z][A-Za-z'.]*|#?[0-9]+)){1,2}|\\[[^]\\r\\n]*]):(?=\\s|$)[ \\t]*",
    )

    fun filter(text: String): String? {
        var filtered = speakerLabel.replace(text) { match -> match.groups[1]?.value.orEmpty() }
        filtered = squareBrackets.replace(filtered, "")
        filtered = parentheses.replace(filtered, "")
        return filtered.lines()
            .filter { line -> line.any { !it.isWhitespace() && it != '-' } }
            .joinToString("\n")
            .takeIf(String::isNotBlank)
    }
}
