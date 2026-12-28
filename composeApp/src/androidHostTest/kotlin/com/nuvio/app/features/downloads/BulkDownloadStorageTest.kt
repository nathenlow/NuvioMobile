package com.nuvio.app.features.downloads

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.streams.StreamItem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp")
class BulkDownloadStorageTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var cardId: String

    @BeforeTest
    fun connectCard() {
        val context = CardContext()
        DownloadsStorage.initialize(context)
        DownloadsPlatformDownloader.initialize(context)
        cardId = AndroidDownloadStorage.volumes(context).last().id
    }

    @AfterTest
    fun reset() {
        DownloadsRepository.uiState.value.items.map { it.id }.forEach(DownloadsRepository::cancelDownload)
        DownloadsStorage.saveStorageVolumeId(AndroidDownloadStorage.INTERNAL_ID)
    }

    private fun open(episodes: List<BulkEpisodeRef> = emptyList()): BulkDownloadSession {
        val session = BulkDownloadSession(
            BulkDownloadRequest(
                metaType = "series",
                metaId = "show",
                title = "Show",
                logo = null,
                poster = null,
                background = null,
                scopeLabel = "Season 1",
                episodes = episodes,
            ),
        )
        episodes.forEach { episode ->
            session.select(
                episode.videoId,
                StreamItem(name = "Stream", url = "http://127.0.0.1:1/video.mkv", addonName = "Test", addonId = "test"),
            )
        }
        compose.setContent {
            NuvioTheme { BulkDownloadScreen(session = session, onBack = {}, onPlayStream = { _, _ -> }) }
        }
        return session
    }

    private val episode = BulkEpisodeRef("show:1:1", 1, 1, "Pilot", null, null)

    /** Presses Download and returns what was queued. */
    private fun download(): DownloadItem {
        compose.onNodeWithText("Download 1").performClick()
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            queued() != null
        }
        return queued()!!
    }

    private fun queued() = DownloadsRepository.uiState.value.items.firstOrNull { it.videoId == episode.videoId }

    @Test
    fun theChosenStorageReachesTheDownload() {
        open(listOf(episode))
        compose.onNodeWithText("App storage").performClick()
        compose.onNodeWithText("External storage").performClick()
        compose.waitForIdle()

        assertEquals(cardId, download().chosenStorageId)
        assertEquals(AndroidDownloadStorage.INTERNAL_ID, DownloadsRepository.selectedStorageVolumeId())
    }

    @Test
    fun withoutAChoiceTheDownloadFollowsTheSetting() {
        DownloadsRepository.selectStorageVolume(cardId)
        open(listOf(episode))
        val item = download()

        assertNull(item.chosenStorageId)
        val connected = DownloadsRepository.storageVolumes().mapTo(hashSetOf()) { it.id }
        assertEquals(cardId, DownloadsRepository.storageBoundFor(item, connected))
        assertEquals("internal", DownloadsRepository.storageBoundFor(item.copy(chosenStorageId = "volume:gone"), connected))
    }

    @Test
    fun nothingIsAddedOnceAnotherProfileIsActive() = runBlocking {
        val session = open(listOf(episode))
        val added = session.download(listOf(episode.videoId), profileId = ProfileRepository.activeProfileId + 1)

        assertEquals(0, added)
        assertNull(queued())
    }

    @Test
    fun opensOnTheStorageFromTheSetting() {
        DownloadsRepository.selectStorageVolume(cardId)
        val session = open()
        compose.onNodeWithText("External storage").assertIsDisplayed()
        assertNull(session.chosenStorageId.value)
    }

    @Test
    fun aChoiceStaysOnThePageAndLeavesTheSettingAlone() {
        val session = open()
        compose.onNodeWithText("App storage").performClick()
        compose.onNodeWithText("External storage").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("External storage").assertIsDisplayed()
        assertEquals(cardId, session.chosenStorageId.value)
        assertEquals(AndroidDownloadStorage.INTERNAL_ID, DownloadsRepository.selectedStorageVolumeId())
    }
}
