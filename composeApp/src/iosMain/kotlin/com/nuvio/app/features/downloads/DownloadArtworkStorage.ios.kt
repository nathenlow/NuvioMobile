package com.nuvio.app.features.downloads

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.create
import platform.Foundation.writeToFile

@OptIn(ExperimentalForeignApi::class)
internal actual class DownloadArtworkStorage actual constructor(localVideoUri: String) {
    private val folder = DownloadSideFolder(localVideoUri, ".artwork")

    actual fun write(fileName: String, bytes: ByteArray) {
        folder.create()
        val data = bytes.usePinned { pinned ->
            NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong())
        }
        check(data.writeToFile(folder.path(fileName), true))
    }

    actual fun localFileUri(fileName: String): String? = folder.localFileUri(fileName)

    actual fun remove() = folder.remove()
}
