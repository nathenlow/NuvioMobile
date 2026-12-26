package com.nuvio.app.features.downloads

internal actual class DownloadArtworkStorage actual constructor(localVideoUri: String) {
    private val folder = DownloadSideFolder(localVideoUri, ".artwork")

    actual fun write(fileName: String, bytes: ByteArray) = folder.write(fileName, bytes)

    actual fun localFileUri(fileName: String): String? =
        folder.file(fileName).takeIf { it.isFile && it.length() > 0L }?.toURI()?.toString()

    actual fun remove() = folder.remove()
}
