package com.nuvio.app.features.downloads

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

@OptIn(ExperimentalForeignApi::class)
internal actual class DownloadSubtitleStorage actual constructor(localVideoUri: String) {
    private val folder = DownloadSideFolder(localVideoUri, ".subtitles")

    actual fun read(fileName: String): String? =
        NSString.stringWithContentsOfFile(folder.path(fileName), NSUTF8StringEncoding, null)

    actual fun write(fileName: String, text: String) {
        folder.create()
        check(NSString.create(string = text).writeToFile(folder.path(fileName), true, NSUTF8StringEncoding, null))
    }

    actual fun localFileUri(fileName: String): String? = folder.localFileUri(fileName)

    actual fun remove() = folder.remove()
}
