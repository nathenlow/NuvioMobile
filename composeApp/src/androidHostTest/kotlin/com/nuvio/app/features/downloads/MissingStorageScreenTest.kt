package com.nuvio.app.features.downloads

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.streams.StreamItem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The downloads page offers the ways out when the SD card of a download is gone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h800dp")
class MissingStorageScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val context by lazy { CardContext() }
    private val waiting get() = DownloadsRepository.uiState.value.items.single()

    @BeforeTest
    fun waitForACard() {
        connectFreshly(context)
        DownloadsStorage.saveStorageVolumeId(AndroidDownloadStorage.volumes(context).last().id)
        DownloadsRepository.enqueueFromStream(
            contentType = "movie", videoId = "film", parentMetaId = "film", parentMetaType = "movie", title = "Film",
            logo = null, poster = null, background = null, seasonNumber = null, episodeNumber = null,
            episodeTitle = null, episodeThumbnail = null,
            stream = StreamItem(name = "Stream", url = "http://127.0.0.1:1/video.mkv", addonName = "Test", addonId = "test"),
        )
        context.connect(false)
        val scheduler = DownloadsPlatformDownloader.scheduler(context)
        runBlocking { scheduler.execute(scheduler.store.get(waiting.fileName)!!) { } }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(DownloadsRepository.needsMissingStorage(waiting))
        compose.setContent { NuvioTheme { DownloadsScreen(onBack = {}, onOpenDownload = {}, onOpenDetails = {}) } }
    }

    @AfterTest
    fun reset() {
        DownloadsRepository.cancelUnfinishedDownloads()
        DownloadsStorage.saveStorageVolumeId(AndroidDownloadStorage.INTERNAL_ID)
    }

    @Test
    fun anotherStorageCanBePicked() {
        compose.onNodeWithText("Storage not connected").assertIsDisplayed()
        compose.onNodeWithText("Change storage").performClick()
        compose.onNodeWithText("App storage").performClick()
        compose.waitForIdle()
        assertEquals(DownloadStatus.Downloading, waiting.status)
        assertEquals(AndroidDownloadStorage.INTERNAL_ID, waiting.chosenStorageId)
    }

    @Test
    fun theWaitingDownloadsCanBeCancelled() {
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Yes").performClick()
        compose.waitForIdle()
        assertTrue(DownloadsRepository.uiState.value.items.isEmpty())
    }
}
