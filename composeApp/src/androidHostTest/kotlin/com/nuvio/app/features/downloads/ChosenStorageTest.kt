package com.nuvio.app.features.downloads

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A storage picked for one download wins over the setting, and only for that download. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChosenStorageTest {
    private val context by lazy { CardContext() }
    private lateinit var card: AndroidStorageVolume

    @Before
    fun connectCard() {
        DownloadsStorage.initialize(context)
        card = AndroidDownloadStorage.volumes(context).last()
        assertTrue(card.removable)
    }

    @After
    fun resetSetting() = DownloadsStorage.saveStorageVolumeId(AndroidDownloadStorage.INTERNAL_ID)

    private fun directoryFor(chosen: String?, name: String = "chosen.mkv"): File? = AndroidDownloadStorage
        .volumeFor(context, downloadItem().copy(fileName = name, chosenStorageId = chosen), startedOn = null)?.directory

    private val internal get() = AndroidDownloadStorage.volumes(context).first().directory

    @Test
    fun withoutAChoiceTheSettingDecides() {
        assertEquals(internal, directoryFor(null))
        DownloadsStorage.saveStorageVolumeId(card.id)
        assertEquals(card.directory, directoryFor(null))
    }

    @Test
    fun theChoiceWinsOverTheSettingBothWays() {
        assertEquals(card.directory, directoryFor(card.id))
        DownloadsStorage.saveStorageVolumeId(card.id)
        assertEquals(internal, directoryFor(AndroidDownloadStorage.INTERNAL_ID))
        assertEquals(card.id, DownloadsStorage.loadStorageVolumeId())
    }

    @Test
    fun aStartedDownloadStaysWhereItsFileIs() {
        internal.mkdirs()
        File(internal, "started.mkv.part").writeText("half")
        assertEquals(internal, directoryFor(card.id, name = "started.mkv"))
    }

    @Test
    fun theTransferWritesToTheChosenStorage(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("complete video"))
            val scheduler = AndroidDownloadScheduler(context)
            val item = downloadItem(server.url("/video").toString(), "card")
                .copy(fileName = "card.mkv", chosenStorageId = card.id)
            scheduler.execute(scheduler.store.begin(item)) { }
            assertEquals("complete video", File(card.directory, "card.mkv").readText())
        }
    }
}
