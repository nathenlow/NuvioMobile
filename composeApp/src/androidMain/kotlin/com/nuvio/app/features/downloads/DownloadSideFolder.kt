package com.nuvio.app.features.downloads

import android.util.AtomicFile
import java.io.File

/** The folder beside a downloaded video that holds what was saved with it. Its name is the video's plus [suffix]. */
internal class DownloadSideFolder(localVideoUri: String, suffix: String) {
    private val directory = File(DownloadsDrive.sidecarBase(localVideoUri).path + suffix)

    fun file(fileName: String): File {
        require(fileName.isNotBlank() && File(fileName).name == fileName && fileName != "." && fileName != "..")
        return File(directory, fileName)
    }

    fun write(fileName: String, bytes: ByteArray) {
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create ${directory.name}" }
        val file = AtomicFile(file(fileName))
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (error: Throwable) {
            file.failWrite(output)
            throw error
        }
    }

    fun remove() {
        directory.deleteRecursively()
    }
}
