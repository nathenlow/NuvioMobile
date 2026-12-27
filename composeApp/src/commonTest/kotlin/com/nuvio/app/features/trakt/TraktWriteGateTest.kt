package com.nuvio.app.features.trakt

import com.nuvio.app.features.addons.RawHttpResponse
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class TraktWriteGateTest {
    private fun response(status: Int, headers: Map<String, String> = emptyMap()) =
        RawHttpResponse(status = status, statusText = "", url = "", body = "", headers = headers)

    @Test
    fun writesAreASecondApartAndALimitIsWaitedOut() = runTest {
        val gate = TraktWriteGate(testTimeSource) { 0L }
        val sentAt = mutableListOf<Long>()
        val answers = mutableListOf(response(201), response(429, mapOf("Retry-After" to "5")), response(201))
        suspend fun send() = gate.send {
            sentAt += currentTime
            answers.removeAt(0)
        }

        assertEquals(201, send().status)
        assertEquals(201, send().status)
        assertEquals(listOf(0L, 1_000L, 6_000L), sentAt)
    }

    @Test
    fun aLongLimitIsHandedBackAtOnce() = runTest {
        val gate = TraktWriteGate(testTimeSource) { 0L }
        assertEquals(429, gate.send { response(429, mapOf("Retry-After" to "3600")) }.status)
        assertEquals(0L, currentTime)
    }
}
