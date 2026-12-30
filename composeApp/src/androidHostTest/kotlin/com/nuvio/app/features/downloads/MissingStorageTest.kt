package com.nuvio.app.features.downloads

import android.os.Looper
import androidx.work.Configuration
import androidx.work.WorkManager
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.streams.StreamItem
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A download whose SD card is taken out waits for it, and only that one does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MissingStorageTest {
    private val context by lazy { CardContext() }
    private val server = MockWebServer()
    private lateinit var scheduler: AndroidDownloadScheduler
    private lateinit var card: AndroidStorageVolume

    private val internal get() = AndroidDownloadStorage.volumes(context).first().directory
    private val url get() = server.url("/video.mkv").toString()

    @Before
    fun connectCard() {
        connectFreshly(context)
        scheduler = DownloadsPlatformDownloader.scheduler(context)
        card = AndroidDownloadStorage.volumes(context).last()
        DownloadsStorage.saveStorageVolumeId(card.id)
    }

    @After
    fun reset() {
        context.connect(true)
        DownloadsRepository.cancelUnfinishedDownloads()
        DownloadsStorage.saveStorageVolumeId(AndroidDownloadStorage.INTERNAL_ID)
        server.shutdown()
    }

    private fun item(name: String, chosen: String? = null) =
        downloadItem(url, name).copy(fileName = "$name.mkv", chosenStorageId = chosen)

    private fun run(item: DownloadItem): DownloadItem = runBlocking {
        scheduler.execute(scheduler.store.begin(item)) { }
        scheduler.store.get(item.fileName)!!.item
    }

    /** Receives part of a video on the card, which is then pulled. */
    private fun halfOnCard(item: DownloadItem) {
        server.enqueue(MockResponse().setBody("x".repeat(200_000)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        run(item)
        assertTrue(File(card.directory, item.fileName + ".part").length() > 0L)
        scheduler.pause(item.fileName)
        context.connect(false)
    }

    @Test
    fun aDownloadWaitsForItsCardWhileOthersGoOn() {
        context.connect(false)
        val waiting = run(item("setting"))
        assertEquals(DownloadStatus.Paused, waiting.status)
        assertTrue(waiting.waitingForDrive)
        assertTrue(run(item("chosen", chosen = card.id)).waitingForDrive)

        server.enqueue(MockResponse().setBody("complete video"))
        val other = run(item("phone", chosen = AndroidDownloadStorage.INTERNAL_ID))
        assertEquals(DownloadStatus.Completed, other.status)
        assertEquals("complete video", File(internal, "phone.mkv").readText())
        assertFalse(File(internal, "setting.mkv.part").exists())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun aHalfDoneDownloadWaitsEvenWhenTheSettingChanges() {
        val item = item("half")
        halfOnCard(item)
        DownloadsStorage.saveStorageVolumeId(AndroidDownloadStorage.INTERNAL_ID)

        assertTrue(run(item).waitingForDrive)
        assertFalse(File(internal, "half.mkv.part").exists())

        context.connect(true)
        server.enqueue(MockResponse().setBody("complete video"))
        assertEquals(DownloadStatus.Completed, run(item).status)
        assertTrue(File(card.directory, "half.mkv").exists())
        // It asked for the rest, not for all of it again.
        server.takeRequest()
        assertTrue(server.takeRequest().getHeader("Range")!!.startsWith("bytes="))
    }

    @Test
    fun anotherStorageStartsFromTheBeginningAndIsKept() {
        val item = item("changed")
        halfOnCard(item)
        run(item)

        val changed = item.copy(chosenStorageId = AndroidDownloadStorage.INTERNAL_ID)
        // The card with the first half comes back before the download gets its turn.
        val transfer = scheduler.store.begin(changed)
        context.connect(true)
        server.enqueue(MockResponse().setBody("complete video"))
        runBlocking { scheduler.execute(transfer) { } }
        assertEquals("complete video", File(internal, "changed.mkv").readText())
    }

    @Test
    fun aChoiceTakenBackBeforeTheDownloadStartedIsForgotten() {
        DownloadsStorage.saveStorageVolumeId(AndroidDownloadStorage.INTERNAL_ID)
        val chosen = item("queued", chosen = card.id)
        scheduler.store.begin(chosen)
        scheduler.pause(chosen.fileName)

        server.enqueue(MockResponse().setBody("complete video"))
        run(chosen.copy(chosenStorageId = null))
        assertTrue(File(internal, "queued.mkv").exists())
    }

    @Test
    fun whatIsLeftOnTheCardIsDeletedWhenItIsBack() {
        val cancelled = item("cancelled")
        halfOnCard(cancelled)
        run(cancelled)
        scheduler.remove(cancelled.fileName)

        context.connect(true)
        val sentElsewhere = item("elsewhere")
        halfOnCard(sentElsewhere)
        run(sentElsewhere)
        server.enqueue(MockResponse().setBody("complete video"))
        scheduler.enqueue(sentElsewhere.copy(chosenStorageId = AndroidDownloadStorage.INTERNAL_ID))

        val left = listOf("cancelled.mkv.part", "elsewhere.mkv.part").map { File(card.directory, it) }
        context.connect(true)
        runBlocking { scheduler.deleteAbandoned() }
        assertTrue(left.none { it.exists() })
    }

    @Test
    fun movingToAnotherProfileDuringAMoveKeepsTheVideo() {
        val video = File(internal, "moving.mkv").apply {
            parentFile!!.mkdirs()
            writeText("video")
        }
        val item = item("moving").copy(status = DownloadStatus.Completed, localFileUri = video.toURI().toString())
        scheduler.store.begin(item)
        scheduler.store.update(item.fileName, scheduler.store.get(item.fileName)!!.generation) { it.copy(item = item) }
        DownloadsStorage.savePayload(1, """{"items":[${Json.encodeToString(item)}]}""")
        ProfileRepository.clearInMemory()
        DownloadsRepository.onProfileChanged()
        runCatching { WorkManager.initialize(context, Configuration.Builder().build()) }
        val result = CompletableFuture<StorageMoveResult>()
        val storeLock = scheduler.store.javaClass.getDeclaredField("lock").apply { isAccessible = true }.get(scheduler.store)!!
        try {
            // The move stops right after the files, before the list is updated.
            synchronized(storeLock) {
                DownloadsRepository.startMoveToStorage(card.id, { result.complete(it) })
                val moved = File(card.directory, video.name)
                val deadline = System.currentTimeMillis() + 5_000
                while (!moved.exists() && System.currentTimeMillis() < deadline) Thread.sleep(5)
                assertTrue(moved.exists())
                ProfileRepository.selectProfile(2)
                DownloadsRepository.onProfileChanged()
            }
            assertEquals(StorageMoveResult.Done(moved = 1, failed = 0), result.get(5, TimeUnit.SECONDS))
            assertTrue(File(card.directory, video.name).exists())
            assertTrue(DownloadsRepository.uiState.value.items.isEmpty())

            ProfileRepository.selectProfile(1)
            DownloadsRepository.onProfileChanged()
            val listed = DownloadsRepository.uiState.value.items.single()
            assertEquals(File(card.directory, video.name).toURI().toString(), listed.localFileUri)
        } finally {
            ProfileRepository.clearInMemory()
            DownloadsStorage.savePayload(1, null)
            DownloadsStorage.savePayload(2, null)
            DownloadsRepository.onProfileChanged()
        }
    }

    @Test
    fun theListOffersAWayOutAndStartsAgainWhenTheCardIsBack() {
        fun enqueue(id: String) = DownloadsRepository.enqueueFromStream(
            contentType = "movie", videoId = id, parentMetaId = id, parentMetaType = "movie", title = id,
            logo = null, poster = null, background = null, seasonNumber = null, episodeNumber = null,
            episodeTitle = null, episodeThumbnail = null,
            stream = StreamItem(name = "Stream", url = url, addonName = "Test", addonId = "test"),
        )
        fun listed(id: String) = DownloadsRepository.uiState.value.items.first { it.videoId == id }
        fun settle() = shadowOf(Looper.getMainLooper()).idle()

        enqueue("stays")
        enqueue("changes")
        settle()
        context.connect(false)
        listOf("stays", "changes").forEach { id ->
            runBlocking { scheduler.execute(scheduler.store.get(listed(id).fileName)!!) { } }
            settle()
            assertTrue(DownloadsRepository.needsMissingStorage(listed(id)), id)
        }

        // "Resume all" leaves them alone.
        DownloadsRepository.resumePausedDownloads()
        assertEquals(DownloadStatus.Paused, listed("stays").status)

        DownloadsRepository.changeStorageOfWaiting(setOf(listed("changes").id), AndroidDownloadStorage.INTERNAL_ID)
        assertEquals(DownloadStatus.Downloading, listed("changes").status)
        assertEquals(AndroidDownloadStorage.INTERNAL_ID, DownloadsRepository.storageBoundFor(listed("changes")))
        assertTrue(listed("stays").waitingForDrive)

        // Queued with the card already out: it goes where the app says it will.
        enqueue("later")
        assertEquals(AndroidDownloadStorage.INTERNAL_ID, listed("later").chosenStorageId)

        DownloadsDrive.refresh()
        settle()
        context.connect(true)
        DownloadsDrive.refresh()
        val deadline = System.currentTimeMillis() + 5_000
        while (listed("stays").status != DownloadStatus.Downloading && System.currentTimeMillis() < deadline) {
            settle()
            Thread.sleep(10)
        }
        assertEquals(DownloadStatus.Downloading, listed("stays").status)
        assertFalse(listed("stays").waitingForDrive)
    }
}
