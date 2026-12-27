package com.nuvio.app.features.autosync

import com.nuvio.app.features.addons.AddonHttpClientProvider
import com.nuvio.app.features.player.PlayerPlaybackNetworking
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Container index range requests: share PlayerPlaybackNetworking's warm connection pool,
 * dispatcher, IPv4-first DNS, HTTP/2 + HTTP/1.1 negotiation, and self-signed server fallback,
 * with tight per-request timeouts.
 */
private val containerIndexHttpClient: OkHttpClient by lazy {
    PlayerPlaybackNetworking.playbackHttpClient.newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
}

internal actual suspend fun <T> autoSyncHttpGet(
    url: String,
    headers: Map<String, String>,
    kind: AutoSyncHttpClientKind,
    timeoutMs: Long?,
    block: suspend (AutoSyncHttpResponse) -> T,
): T {
    val requestBuilder = Request.Builder().url(url).get()
    headers.forEach { (name, value) -> requestBuilder.header(name, value) }

    val client = when (kind) {
        AutoSyncHttpClientKind.CONTAINER_INDEX -> containerIndexHttpClient
        AutoSyncHttpClientKind.SUBTITLE -> AddonHttpClientProvider.get()
    }
    val call = client.newCall(requestBuilder.build())
    if (timeoutMs != null) call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)

    // OkHttp's async API lets coroutine cancellation interrupt DNS/connect/headers immediately
    // instead of waiting for a blocking execute() to return.
    val response = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWith(Result.failure(e))
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    if (continuation.isActive) {
                        continuation.resumeWith(Result.success(response))
                    } else {
                        response.close()
                    }
                }
            },
        )
    }

    val job = currentCoroutineContext().job
    // Cancelling the caller while the body is read cancels the call, which aborts the read. The
    // caller can't complete before that read ends, so a child of it watches for the cancellation.
    val bodyRead = AtomicBoolean(false)
    val cancelWatcher = CoroutineScope(job + Dispatchers.Default).launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            if (!bodyRead.get()) call.cancel()
        }
    }
    return try {
        response.use { current ->
            val stream: InputStream? = current.body?.byteStream()
            val wrapped = AutoSyncHttpResponse(
                status = current.code,
                statusText = current.message,
                finalUrl = current.request.url.toString(),
                headers = current.headers
                    .toMultimap()
                    .mapValues { (_, values) -> values.joinToString(",") }
                    .mapKeys { (name, _) -> name.lowercase() },
                body = object : AutoSyncHttpBody {
                    override suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                        stream?.read(buffer, offset, length) ?: -1
                },
            )
            withContext(Dispatchers.IO) { block(wrapped) }
        }
    } catch (error: IOException) {
        // A cancelled call is a cancellation only when the caller was cancelled: OkHttp also cancels
        // the call when it takes too long, and that is an ordinary failure.
        job.ensureActive()
        throw error
    } finally {
        bodyRead.set(true)
        cancelWatcher.cancel()
    }
}

internal actual fun autoSyncIsCharsetSupported(charsetName: String): Boolean =
    try {
        Charset.isSupported(charsetName)
    } catch (_: Exception) {
        false
    }

internal actual fun autoSyncDecodeBytes(
    bytes: ByteArray,
    offset: Int,
    length: Int,
    charsetName: String,
    strict: Boolean,
): String? {
    val charset = try {
        Charset.forName(charsetName)
    } catch (_: Exception) {
        return null
    }
    if (!strict) return String(bytes, offset, length, charset)
    return try {
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, offset, length))
            .toString()
    } catch (_: Exception) {
        null
    }
}

internal actual fun autoSyncReadLocalFile(url: String, maxBytes: Int): ByteArray? =
    runCatching {
        java.io.File(java.net.URI(url)).inputStream().use { input ->
            val buffer = ByteArray(maxBytes.coerceAtLeast(0))
            var total = 0
            while (total < buffer.size) {
                val read = input.read(buffer, total, buffer.size - total)
                if (read < 0) break
                total += read
            }
            buffer.copyOf(total)
        }
    }.getOrNull()

internal actual fun autoSyncReadLocalFileRange(url: String, start: Long, length: Int): AutoSyncLocalRange? =
    runCatching {
        java.io.RandomAccessFile(java.io.File(java.net.URI(url)), "r").use { file ->
            val total = file.length()
            if (start < 0L || start >= total || length <= 0) return@use null
            val buffer = ByteArray(minOf(length.toLong(), total - start).toInt())
            file.seek(start)
            file.readFully(buffer)
            AutoSyncLocalRange(buffer, total)
        }
    }.getOrNull()
