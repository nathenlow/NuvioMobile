package com.nuvio.app.features.downloads

import android.app.job.JobInfo
import android.content.Context
import org.robolectric.RuntimeEnvironment
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 36])
class AndroidDownloadLifecycleTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun scheduledDownloadsArePersistedUserInitiatedTransfers() {
        val context = RuntimeEnvironment.getApplication()
        val scheduler = AndroidDownloadScheduler(context)
        val transfer = AndroidDownloadStore(temporary.newFolder()).begin(downloadItem())

        val job = scheduler.buildJob(transfer)

        assertTrue(job.isUserInitiated)
        assertTrue(job.isPersisted)
        assertNotNull(job.requiredNetwork)
        assertEquals(JobInfo.NETWORK_BYTES_UNKNOWN.toLong(), job.estimatedNetworkDownloadBytes)
        assertEquals(transfer.generation, job.extras.getString(AndroidDownloadScheduler.GENERATION))
        assertEquals(transfer.item.fileName, job.extras.getString(AndroidDownloadScheduler.FILE_NAME))
        assertEquals(DownloadsTransferJobService::class.java.name, job.service.className)
        assertEquals(2, job.extras.size())
    }

    @Test
    fun transferStateAndCredentialsSurviveProcessRecreation() {
        val directory = temporary.newFolder()
        val store = AndroidDownloadStore(directory)
        val transfer = store.begin(downloadItem())
        store.update(transfer.item.fileName, transfer.generation) {
            it.copy(validator = "\"v1\"", item = it.item.copy(downloadedBytes = 12L, totalBytes = 100L))
        }

        val restored = assertNotNull(AndroidDownloadStore(directory).get(transfer.item.fileName))

        assertEquals(DownloadStatus.Downloading, restored.item.status)
        assertEquals(12L, restored.item.downloadedBytes)
        assertEquals(transfer.item.sourceHeaders, restored.item.sourceHeaders)
        assertEquals("\"v1\"", restored.validator)
        assertEquals(transfer.generation, restored.generation)
        assertEquals(transfer.jobId, restored.jobId)
    }

    @Test
    fun missingSystemJobIsPausedInsteadOfSilentlyRescheduling() {
        val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
        val transfer = scheduler.store.begin(downloadItem().copy(fileName = "stopped.mkv"))

        assertEquals(DownloadStatus.Paused, scheduler.restore(transfer.item).status)
    }

    @Test
    fun staleWorkerCannotOverwriteAResumedTransfer() {
        val store = AndroidDownloadStore(temporary.newFolder())
        val first = store.begin(downloadItem())
        store.update(first.item.fileName, first.generation) { it.copy(item = it.item.copy(status = DownloadStatus.Paused)) }
        val resumed = store.begin(first.item)

        store.update(first.item.fileName, first.generation) { it.copy(item = it.item.copy(status = DownloadStatus.Failed)) }

        assertNotEquals(first.generation, resumed.generation)
        assertEquals(resumed, store.get(first.item.fileName))
    }

    @Test
    fun backgroundExecutionDoesNotNeedRepositoryOrActivityCallbacks(): Unit = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("complete video"))
            val scheduler = AndroidDownloadScheduler(context)
            val item = downloadItem(server.url("/video").toString(), "background").copy(fileName = "background.mkv")
            val transfer = scheduler.store.begin(item)

            assertFalse(scheduler.execute(transfer) { })

            val recreated = AndroidDownloadScheduler(context)
            val restored = recreated.restore(item)
            assertEquals(DownloadStatus.Completed, restored.status)
            assertEquals("complete video", File(recreated.directory, item.fileName).readText())
            assertEquals(14L, restored.downloadedBytes)
            assertNotNull(restored.localFileUri)
        }
    }

    @Test
    fun waitingDownloadStartsWhenAnotherFinishesWithNoAppOpen(): Unit = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        DownloadsStorage.initialize(context)
        DownloadsStorage.saveMaxConcurrentDownloads(1)
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("first"))
            val scheduler = AndroidDownloadScheduler(context)
            val first = downloadItem(server.url("/a").toString(), "a").copy(fileName = "a.mkv")
            val second = downloadItem(server.url("/b").toString(), "b").copy(fileName = "b.mkv")

            val firstTransfer = scheduler.enqueue(first)
            scheduler.enqueue(second)
            assertFalse(scheduler.isQueued("a.mkv"))
            assertTrue(scheduler.isQueued("b.mkv"))

            // The first finishes inside a background job: no repository and no screen is involved.
            assertFalse(scheduler.execute(firstTransfer) { })

            assertFalse(scheduler.isQueued("b.mkv"))
        }
    }

    @Test
    fun waitingLineFollowsTheRequestedOrder(): Unit = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        DownloadsStorage.initialize(context)
        DownloadsStorage.saveMaxConcurrentDownloads(1)
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("first"))
            val scheduler = AndroidDownloadScheduler(context)
            val names = listOf("a", "b", "c")
            val transfers = names.map { name ->
                scheduler.enqueue(downloadItem(server.url("/$name").toString(), name).copy(fileName = "$name.mkv"))
            }
            scheduler.reprioritize(listOf("a.mkv", "c.mkv", "b.mkv"))

            assertFalse(scheduler.execute(transfers.first()) { })

            assertFalse(scheduler.isQueued("c.mkv"))
            assertTrue(scheduler.isQueued("b.mkv"))
        }
    }

    @Test
    fun pausedTransferIsNotRestartedBySystemRedelivery(): Unit = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val scheduler = AndroidDownloadScheduler(context)
        val transfer = scheduler.store.begin(downloadItem().copy(fileName = "paused.mkv"))
        scheduler.store.update(transfer.item.fileName, transfer.generation) {
            it.copy(item = it.item.copy(status = DownloadStatus.Paused))
        }

        assertFalse(scheduler.execute(transfer) { error("Paused download must not transfer data") })
        assertEquals(DownloadStatus.Paused, scheduler.restore(transfer.item).status)
    }

    @Test
    fun completedRenameIsRecoveredAfterProcessDeathBeforeStateCommit(): Unit = runBlocking {
        val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
        val transfer = scheduler.store.begin(downloadItem().copy(fileName = "finalized.mkv"))
        scheduler.directory.mkdirs()
        File(scheduler.directory, transfer.item.fileName).writeText("final data")

        assertFalse(scheduler.execute(transfer) { })

        assertEquals(DownloadStatus.Completed, scheduler.store.get(transfer.item.fileName)?.item?.status)
        assertEquals(10L, scheduler.store.get(transfer.item.fileName)?.item?.downloadedBytes)
    }

    /** One download finished and its job, [AndroidDownloadTransfer.jobId], went on with a waiting one. */
    private fun schedulerWithCarriedDownload(): Triple<AndroidDownloadScheduler, AndroidDownloadTransfer, AndroidDownloadTransfer> {
        val context = RuntimeEnvironment.getApplication()
        DownloadsStorage.initialize(context)
        DownloadsStorage.saveMaxConcurrentDownloads(1)
        val scheduler = AndroidDownloadScheduler(context)
        val first = scheduler.enqueue(downloadItem().copy(id = "first", fileName = "first.mkv"))
        scheduler.enqueue(downloadItem().copy(id = "second", fileName = "second.mkv"))
        scheduler.store.update("first.mkv", first.generation) {
            it.copy(item = it.item.copy(status = DownloadStatus.Completed))
        }
        return Triple(scheduler, first, assertNotNull(scheduler.claimNext(first.jobId)))
    }

    @Test
    fun aJobStartedAgainGoesOnWithTheDownloadItCarried() {
        val (scheduler, first, second) = schedulerWithCarriedDownload()

        assertEquals("second.mkv", second.item.fileName)
        assertEquals(second, scheduler.transferOfJob(first.jobId, "first.mkv", first.generation))
        assertEquals(DownloadStatus.Downloading, scheduler.restore(second.item).status)
    }

    @Test
    fun pausingACarriedDownloadStopsTheJobCarryingIt() {
        val (scheduler, first, _) = schedulerWithCarriedDownload()
        assertNotNull(scheduler.jobScheduler.getPendingJob(first.jobId))

        scheduler.pause("second.mkv")

        assertNull(scheduler.jobScheduler.getPendingJob(first.jobId))
        assertNull(scheduler.transferOfJob(first.jobId, "first.mkv", first.generation))
        assertEquals(DownloadStatus.Paused, scheduler.store.get("second.mkv")?.item?.status)
    }

    @Test
    fun deletingAFinishedDownloadLeavesItsJobToTheOneItCarries() {
        val (scheduler, first, second) = schedulerWithCarriedDownload()

        scheduler.remove("first.mkv")

        assertNotNull(scheduler.jobScheduler.getPendingJob(first.jobId))
        assertEquals(second, scheduler.transferOfJob(first.jobId, "first.mkv", first.generation))
        val third = scheduler.enqueue(downloadItem().copy(id = "third", fileName = "third.mkv"))
        assertNotEquals(first.jobId, third.jobId)
    }

    @Test
    fun aFinishedDownloadKeepsWhatTheListKnowsAboutIt() {
        val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
        val transfer = scheduler.store.begin(downloadItem().copy(fileName = "moved.mkv", driveId = "drive:1234-ABCD"))
        scheduler.store.update("moved.mkv", transfer.generation) {
            it.copy(item = it.item.copy(status = DownloadStatus.Completed, localFileUri = "content://drive/moved.mkv"))
        }
        val listed = transfer.item.copy(
            status = DownloadStatus.Completed,
            driveId = null,
            localFileUri = "file:///device/moved.mkv",
        )

        assertEquals(listed, scheduler.restore(listed))
    }

    @Test
    fun verifyingLeavesTheDownloadsOfOtherProfilesAlone(): Unit = runBlocking {
        forgetDevice()
        val context = RuntimeEnvironment.getApplication()
        DownloadsPlatformDownloader.initialize(context)
        val scheduler = DownloadsPlatformDownloader.scheduler(context)
        val folder = scheduler.directory.apply { mkdirs() }
        val unfinished = downloadItem().copy(id = "theirs", fileName = "theirs.mkv", status = DownloadStatus.Paused)
        val finished = downloadItem().copy(id = "done", fileName = "done.mkv", status = DownloadStatus.Completed)
        context.getSharedPreferences("nuvio_downloads", Context.MODE_PRIVATE).edit()
            .putString("downloads_payload_2", """{"items":${Json.encodeToString(listOf(unfinished, finished))}}""")
            .commit()
        File(folder, "theirs.mkv.part").writeText("partial")
        File(folder, "leftover.mkv.part").writeText("partial")
        val video = File(folder, "done.mkv").apply { writeText("video") }
        DownloadSubtitleStorage(video.toURI().toString()).write("record.json", Json.encodeToString(finished))
        DownloadsRepository.onProfileChanged()

        val result = DownloadsRepository.verifyAgainstDisk()

        assertEquals(1, result.cleanedLeftovers)
        assertEquals(0, result.restoredRecords)
        withTimeout(5_000) { while (File(folder, "leftover.mkv.part").exists()) delay(20) }
        assertTrue(File(folder, "theirs.mkv.part").exists())
    }
}
