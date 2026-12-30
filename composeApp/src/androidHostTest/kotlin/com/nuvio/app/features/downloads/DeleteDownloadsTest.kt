package com.nuvio.app.features.downloads

import com.nuvio.app.features.profiles.ProfileRepository
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Deleting leaves the list at once and the files in the background, however slow the storage is. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeleteDownloadsTest {
    private val context by lazy { CardContext() }
    private val folder get() = AndroidDownloadStorage.volumes(context).last().directory

    @Before
    fun connect() {
        ProfileRepository.clearInMemory()
        connectFreshly(context)
    }

    @After
    fun reset() {
        // One test leaves a video waiting for a drive.
        (DownloadsRepository.javaClass.getDeclaredField("pendingDeletes").apply { isAccessible = true }
            .get(DownloadsRepository) as MutableMap<*, *>).clear()
        DownloadsStorage.savePayload(1, null)
        DownloadsStorage.savePendingDeletes(null)
        DownloadsRepository.onProfileChanged()
    }

    private fun finished(name: String): DownloadItem {
        val video = File(folder.apply { mkdirs() }, "$name.mkv").apply { writeText("video") }
        return downloadItem(id = name).copy(
            parentMetaId = name, fileName = video.name, status = DownloadStatus.Completed,
            downloadedBytes = MIN_VIDEO_BYTES, localFileUri = video.toURI().toString(),
        )
    }

    private fun list(items: List<DownloadItem>) {
        DownloadsStorage.savePayload(1, """{"items":${Json.encodeToString(items)}}""")
        DownloadsRepository.onProfileChanged()
        assertEquals(items.size, DownloadsRepository.uiState.value.items.size)
    }

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertTrue(condition())
    }

    /** Runs [block] while the thread that deletes files is held up, as by a slow drive. */
    private fun whileStorageIsSlow(block: () -> Unit) {
        val store = DownloadsPlatformDownloader.scheduler(context).store
        val lock = store.javaClass.getDeclaredField("lock").apply { isAccessible = true }.get(store)!!
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = thread { synchronized(lock) { held.countDown(); release.await(10, TimeUnit.SECONDS) } }
        held.await()
        try {
            block()
        } finally {
            release.countDown()
            holder.join()
        }
    }

    @Test
    fun aSlowStorageHoldsUpNeitherTheCallerNorTheList() {
        val items = (1..5).map { finished("slow$it") }
        list(items)
        whileStorageIsSlow {
            val startedAt = System.currentTimeMillis()
            assertEquals(4, DownloadsRepository.deleteDownloads(items.drop(1).mapTo(hashSetOf()) { it.id }))
            assertEquals(listOf("slow1"), DownloadsRepository.uiState.value.items.map { it.id })
            // What every screen calls, and what used to wait for the files.
            DownloadsRepository.ensureLoaded()
            assertTrue(System.currentTimeMillis() - startedAt < 3_000)
            // The rest is still there, and written down in case the app is closed now.
            assertTrue(File(folder, "slow5.mkv").exists())
            assertTrue(DownloadsStorage.loadPendingDeletes().orEmpty().contains("slow5.mkv"))
        }
        waitUntil { DownloadsStorage.loadPendingDeletes() == null }
        assertTrue(File(folder, "slow1.mkv").exists())
        assertTrue((2..5).none { File(folder, "slow$it.mkv").exists() })
    }

    @Test
    fun checkingTheFilesDoesNotBringBackOneThatIsBeingDeleted() {
        val items = listOf(finished("checked1"), finished("checked2"))
        list(items)
        items.forEach { DownloadSubtitleStorage(it.localFileUri!!).write("record.json", Json.encodeToString(it)) }
        whileStorageIsSlow {
            DownloadsRepository.deleteDownloads(items.mapTo(hashSetOf()) { it.id })
            assertEquals(0, runBlocking { DownloadsRepository.verifyAgainstDisk() }.restoredRecords)
        }
        waitUntil { DownloadsStorage.loadPendingDeletes() == null }
        assertTrue(DownloadsRepository.uiState.value.items.isEmpty())
    }

    @Test
    fun deletingGoesOnAfterTheAppWasClosedMidway() {
        val left = finished("left")
        DownloadsStorage.savePendingDeletes(
            DownloadsCodec.encodePendingDeletes(listOf(PendingDelete(left.localFileUri!!, left.fileName))),
        )
        DownloadsRepository.javaClass.getDeclaredField("pendingDeletesRead").apply { isAccessible = true }
            .setBoolean(DownloadsRepository, false)
        DownloadsRepository.onProfileChanged()
        waitUntil { DownloadsStorage.loadPendingDeletes() == null }
        assertFalse(File(folder, "left.mkv").exists())
    }

    @Test
    fun aVideoOnADriveThatIsGoneIsDeletedWhenItIsBack() {
        val onDrive = PendingDelete("content://${context.packageName}.drive/ABCD/gone.mkv", "gone.mkv", "drive:ABCD")
        assertEquals(listOf(onDrive), DownloadsCodec.decodePendingDeletes(DownloadsCodec.encodePendingDeletes(listOf(onDrive))!!))
        assertNull(DownloadsCodec.encodePendingDeletes(emptyList()))
        DownloadsStorage.savePendingDeletes(DownloadsCodec.encodePendingDeletes(listOf(onDrive)))
        DownloadsRepository.javaClass.getDeclaredField("pendingDeletesRead").apply { isAccessible = true }
            .setBoolean(DownloadsRepository, false)
        val job = DownloadsRepository.javaClass.getDeclaredField("deleteJob").apply { isAccessible = true }
        DownloadsRepository.onProfileChanged()
        waitUntil { job.get(DownloadsRepository) == null }
        // Not given up on.
        assertTrue(DownloadsStorage.loadPendingDeletes().orEmpty().contains("gone.mkv"))
    }

    @Test
    fun deletingAProfileDeletesItsVideos() {
        val item = finished("profile")
        DownloadsStorage.savePayload(2, """{"items":${Json.encodeToString(listOf(item))}}""")
        DownloadsRepository.removeProfile(2)
        assertNull(DownloadsStorage.loadPayload(2))
        waitUntil { !File(folder, "profile.mkv").exists() }
    }
}
