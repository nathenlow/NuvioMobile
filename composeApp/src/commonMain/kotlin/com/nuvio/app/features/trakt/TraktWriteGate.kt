package com.nuvio.app.features.trakt

import com.nuvio.app.core.network.retryAfterDelayMillis
import com.nuvio.app.features.addons.RawHttpResponse
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Trakt takes one write per second from a user. Keeps to that, and waits when told to slow down. */
internal class TraktWriteGate(
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val nowEpochMs: () -> Long = TraktPlatformClock::nowEpochMs,
) {
    private val mutex = Mutex()
    private var lastWrite: TimeMark? = null

    suspend fun send(request: suspend () -> RawHttpResponse): RawHttpResponse = mutex.withLock {
        var response = spaced(request)
        repeat(RATE_LIMIT_RETRIES) {
            if (response.status != 429) return@withLock response
            val wait = retryAfterDelayMillis(
                retryAfterHeader = response.headers.entries
                    .firstOrNull { (name, _) -> name.equals("retry-after", ignoreCase = true) }
                    ?.value,
                nowEpochMs = nowEpochMs(),
            ).milliseconds
            if (wait > MAX_RATE_LIMIT_WAIT) return@withLock response
            delay(wait)
            response = spaced(request)
        }
        response
    }

    private suspend fun spaced(request: suspend () -> RawHttpResponse): RawHttpResponse {
        lastWrite?.let { delay(WRITE_INTERVAL - it.elapsedNow()) }
        return try {
            request()
        } finally {
            lastWrite = timeSource.markNow()
        }
    }

    companion object {
        val shared = TraktWriteGate()
        private const val RATE_LIMIT_RETRIES = 2
        private val WRITE_INTERVAL = 1.seconds
        private val MAX_RATE_LIMIT_WAIT = 30.seconds
    }
}

/** Whether the same write may well succeed later. */
internal fun RawHttpResponse.isTemporaryTraktFailure(): Boolean = status == 429 || status in 500..599
