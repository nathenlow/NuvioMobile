package com.nuvio.app.features.tmdb

import com.nuvio.app.core.cache.ExpiringCache
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Notes whether a TMDB request failed while something was put together, so that it is not kept for long. */
internal class TmdbFetchTracker(private val parent: TmdbFetchTracker?) : AbstractCoroutineContextElement(TmdbFetchTracker) {
    private val failed = atomic(false)
    val complete: Boolean get() = !failed.value

    fun fail() {
        failed.value = true
        parent?.fail()
    }

    companion object Key : CoroutineContext.Key<TmdbFetchTracker>
}

internal class TrackedTmdbResult<T>(val value: T, val complete: Boolean)

internal suspend fun <T> trackTmdbFetches(block: suspend () -> T): TrackedTmdbResult<T> {
    val tracker = TmdbFetchTracker(currentCoroutineContext()[TmdbFetchTracker])
    val value = withContext(tracker) { block() }
    return TrackedTmdbResult(value, tracker.complete)
}

internal suspend fun noteTmdbFailure() {
    currentCoroutineContext()[TmdbFetchTracker]?.fail()
}

/** TMDB has no such page, which is an answer and not a failure. */
internal fun Throwable.isTmdbNotFound(): Boolean = "HTTP 404" in message.orEmpty()

internal suspend fun <V : Any> ExpiringCache<String, V>.getOrFetch(key: String, load: suspend () -> V?): V? {
    get(key)?.let { return it }
    val result = trackTmdbFetches(load)
    val value = result.value ?: return null
    if (result.complete) set(key, value) else put(key, value, TMDB_INCOMPLETE_TTL_MS)
    return value
}

internal const val TMDB_CACHE_TTL_MS = 60L * 60L * 1_000L

/** How long a result with a failed part is used before it is tried again. */
internal const val TMDB_INCOMPLETE_TTL_MS = 2L * 60L * 1_000L
