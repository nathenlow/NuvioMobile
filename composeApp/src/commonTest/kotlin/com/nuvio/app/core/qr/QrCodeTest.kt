package com.nuvio.app.core.qr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QrCodeTest {
    @Test
    fun shortTextUsesSmallVersion() {
        val qr = assertNotNull(QrCode.encodeText("nuvio://profile?d=abc"))
        assertEquals(qr.version * 4 + 17, qr.size)
        // The top-left finder pattern: dark corner, light ring, dark centre.
        assertTrue(qr[0, 0])
        assertTrue(!qr[1, 1])
        assertTrue(qr[3, 3])
    }

    @Test
    fun tooLongTextIsRejected() {
        assertNull(QrCode.encodeText("a".repeat(3000)))
    }

    @Test
    fun longTextFallsBackToLowerErrorCorrection() {
        val qr = assertNotNull(QrCode.encodeText("a".repeat(2800)))
        assertTrue(qr.version in 36..40)
    }
}
