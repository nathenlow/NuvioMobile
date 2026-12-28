package com.nuvio.app.features.downloads

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.nuvio.app.core.ui.NuvioTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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
    fun resetSetting() = DownloadsStorage.saveStorageVolumeId(AndroidDownloadStorage.INTERNAL_ID)

    private fun open(): BulkDownloadSession {
        val session = BulkDownloadSession(
            BulkDownloadRequest(
                metaType = "series",
                metaId = "show",
                title = "Show",
                logo = null,
                poster = null,
                background = null,
                scopeLabel = "Season 1",
                episodes = emptyList(),
            ),
        )
        compose.setContent {
            NuvioTheme { BulkDownloadScreen(session = session, onBack = {}, onPlayStream = { _, _ -> }) }
        }
        return session
    }

    @Test
    fun opensOnTheStorageFromTheSetting() {
        DownloadsRepository.selectStorageVolume(cardId)
        val session = open()
        compose.onNodeWithText("Save to: External storage", substring = true).assertIsDisplayed()
        assertNull(session.chosenStorageId.value)
    }

    @Test
    fun aChoiceStaysOnThePageAndLeavesTheSettingAlone() {
        val session = open()
        compose.onNodeWithText("Save to: App storage", substring = true).performClick()
        compose.onNodeWithText("External storage").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Save to: External storage", substring = true).assertIsDisplayed()
        assertEquals(cardId, session.chosenStorageId.value)
        assertEquals(AndroidDownloadStorage.INTERNAL_ID, DownloadsRepository.selectedStorageVolumeId())
    }
}
