package com.nuvio.app.features.downloads

private const val INVALID_URL_CHARACTERS = " \"<>\\^`{|}"
private const val HEX_DIGITS = "0123456789ABCDEF"

/** Percent-encodes what may not stand in a URL as it is, leaving the parts already encoded alone. */
internal fun percentEncodeInvalidUrlCharacters(url: String): String = buildString {
    // Brackets are only valid around an IPv6 host.
    val hostEnd = url.indexOf("://").let { scheme ->
        if (scheme < 0) 0 else url.indexOfAny(charArrayOf('/', '?', '#'), scheme + 3).takeIf { it >= 0 } ?: url.length
    }
    append(url, 0, hostEnd)
    val bytes = url.substring(hostEnd).encodeToByteArray()
    bytes.forEachIndexed { index, byte ->
        val code = byte.toInt() and 0xFF
        val char = code.toChar()
        val valid = when {
            code <= 0x20 || code >= 0x7F || char in INVALID_URL_CHARACTERS || char == '[' || char == ']' -> false
            char == '%' -> bytes.isHexDigit(index + 1) && bytes.isHexDigit(index + 2)
            else -> true
        }
        if (valid) append(char) else append('%').append(HEX_DIGITS[code shr 4]).append(HEX_DIGITS[code and 0xF])
    }
}

private fun ByteArray.isHexDigit(index: Int): Boolean =
    getOrNull(index)?.toInt()?.toChar()?.let { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } == true
