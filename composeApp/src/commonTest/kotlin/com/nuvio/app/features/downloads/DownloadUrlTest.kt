package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals

class DownloadUrlTest {
    @Test
    fun encodesWhatIsNotAllowedInAUrl() {
        assertEquals(
            "https://host/My%20Show%20%5B1080p%5D%7Cweb/%C3%A9.mkv?name=a%20b",
            percentEncodeInvalidUrlCharacters("https://host/My Show [1080p]|web/é.mkv?name=a b"),
        )
    }

    @Test
    fun leavesValidUrlsAlone() {
        val url = "http://[::1]:8080/a%20b/c.mkv?token=x%2Fy&z=1#t"
        assertEquals(url, percentEncodeInvalidUrlCharacters(url))
    }

    @Test
    fun encodesAPercentSignThatStandsAlone() {
        assertEquals("https://host/100%25/a%252", percentEncodeInvalidUrlCharacters("https://host/100%/a%2"))
        assertEquals("https://host/50%25", percentEncodeInvalidUrlCharacters("https://host/50%"))
    }
}
