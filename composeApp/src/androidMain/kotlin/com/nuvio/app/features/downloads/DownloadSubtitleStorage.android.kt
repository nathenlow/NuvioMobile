package com.nuvio.app.features.downloads

import android.util.AtomicFile

internal actual class DownloadSubtitleStorage actual constructor(localVideoUri: String) {
    private val folder = DownloadSideFolder(localVideoUri, ".subtitles")

    actual fun read(fileName: String): String? =
        runCatching { AtomicFile(folder.file(fileName)).readFully().decodeToString() }.getOrNull()

    actual fun write(fileName: String, text: String) = folder.write(fileName, text.encodeToByteArray())

    actual fun localFileUri(fileName: String): String? =
        folder.file(fileName).takeIf { it.isFile }?.toURI()?.toString()

    actual fun remove() = folder.remove()
}
