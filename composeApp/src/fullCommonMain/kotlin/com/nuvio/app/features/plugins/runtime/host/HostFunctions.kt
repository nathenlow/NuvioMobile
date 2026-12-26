package com.nuvio.app.features.plugins.runtime.host

import co.touchlab.kermit.Logger
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.define
import com.dokar.quickjs.binding.function
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

private const val MAX_PLUGIN_TIMER_DELAY_MS = 60_000L

internal class HostFunctions(
    private val scraperId: String,
    private val scraperSettingsJson: String,
    private val callArgsJson: String = "{}",
    private val onResult: (String) -> Unit,
) : HostModule {
    private val log = Logger.withTag("PluginRuntime")
    private val sleeps = PluginSleeps()

    override fun register(runtime: QuickJs) {
        runtime.asyncFunction("__plugin_sleep") { args: Array<Any?> ->
            val durationMs = (args.getOrNull(0) as? Number)
                ?.toLong()
                ?.coerceIn(0L, MAX_PLUGIN_TIMER_DELAY_MS)
                ?: 0L
            val timerId = (args.getOrNull(1) as? Number)?.toLong()
            if (timerId == null) delay(durationMs) else sleeps.sleep(timerId, durationMs)
            null
        }
        runtime.function("__plugin_cancel_sleep") { args ->
            (args.getOrNull(0) as? Number)?.toLong()?.let(sleeps::cancel)
            null
        }

        runtime.define("console") {
            function("log") { args ->
                log.d { "Plugin:$scraperId ${args.joinToString(" ") { it?.toString() ?: "null" }}" }
                null
            }
            function("error") { args ->
                log.e { "Plugin:$scraperId ${args.joinToString(" ") { it?.toString() ?: "null" }}" }
                null
            }
            function("warn") { args ->
                log.w { "Plugin:$scraperId ${args.joinToString(" ") { it?.toString() ?: "null" }}" }
                null
            }
            function("info") { args ->
                log.i { "Plugin:$scraperId ${args.joinToString(" ") { it?.toString() ?: "null" }}" }
                null
            }
            function("debug") { args ->
                log.d { "Plugin:$scraperId ${args.joinToString(" ") { it?.toString() ?: "null" }}" }
                null
            }
        }

        runtime.function("__get_scraper_id") { scraperId }
        runtime.function("__get_scraper_settings") { scraperSettingsJson }
        runtime.function("__get_tmdb_api_key") { TmdbSettingsRepository.effectiveApiKey() }
        runtime.function("__get_call_args") { callArgsJson }
        runtime.function("__capture_result") { args ->
            onResult(args.getOrNull(0)?.toString() ?: "[]")
            null
        }
    }
}

/** The waits behind a plugin's timers, which end early once the timer is cleared. */
internal class PluginSleeps {
    private val lock = SynchronizedObject()
    private val wakeUps = mutableMapOf<Long, CompletableDeferred<Unit>>()

    suspend fun sleep(timerId: Long, durationMs: Long) {
        val wakeUp = wakeUp(timerId)
        try {
            withTimeoutOrNull(durationMs) { wakeUp.await() }
        } finally {
            synchronized(lock) { if (wakeUps[timerId] === wakeUp) wakeUps.remove(timerId) }
        }
    }

    /** Also covers a timer cleared before its wait began. */
    fun cancel(timerId: Long) {
        wakeUp(timerId).complete(Unit)
    }

    private fun wakeUp(timerId: Long): CompletableDeferred<Unit> =
        synchronized(lock) { wakeUps.getOrPut(timerId) { CompletableDeferred() } }
}
