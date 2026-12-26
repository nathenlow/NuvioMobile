package com.nuvio.app.features.downloads

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL

/** The folder beside a downloaded video that holds what was saved with it. Its name is the video's plus [suffix]. */
@OptIn(ExperimentalForeignApi::class)
internal class DownloadSideFolder(localVideoUri: String, suffix: String) {
    private val directory = requireNotNull(NSURL(string = localVideoUri).path) + suffix

    fun create() {
        check(NSFileManager.defaultManager.createDirectoryAtPath(directory, true, null, null))
    }

    fun path(fileName: String): String {
        require(fileName.isNotBlank() && '/' !in fileName && fileName != "." && fileName != "..")
        return "$directory/$fileName"
    }

    fun localFileUri(fileName: String): String? =
        path(fileName).takeIf { NSFileManager.defaultManager.fileExistsAtPath(it) }
            ?.let { NSURL.fileURLWithPath(it).absoluteString }

    fun remove() {
        NSFileManager.defaultManager.removeItemAtPath(directory, null)
    }
}
