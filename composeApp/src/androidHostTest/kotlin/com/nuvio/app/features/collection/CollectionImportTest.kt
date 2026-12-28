package com.nuvio.app.features.collection

import com.nuvio.app.core.sync.DocumentSyncMarker
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CollectionImportTest {
    @Before
    fun setUp() {
        CollectionStorage.initialize(RuntimeEnvironment.getApplication())
        CollectionRepository.clearLocalState()
        CollectionRepository.setCollections(listOf(Collection(id = "own", title = "Own")))
    }

    @After
    fun tearDown() {
        CollectionRepository.setCollections(emptyList())
        CollectionRepository.clearLocalState()
    }

    @Test
    fun importingReplacesTheCollections() {
        assertTrue(CollectionRepository.importFromJson("""[{"id":"new","title":"New"}]""").isSuccess)

        assertEquals(listOf("new"), storedIds())
    }

    @Test
    fun anImportAlsoReplacesTheAccountsCollections() {
        CollectionStorage.saveSyncMarker(1, DocumentSyncMarker(syncedUserId = "account").encode())
        assertTrue(CollectionRepository.importFromJson("""[{"id":"new","title":"New"}]""").isSuccess)

        // Unsent changes for a known account are uploaded as they are instead of being combined with its copy.
        assertEquals(
            DocumentSyncMarker(syncedUserId = "account", unsent = true),
            DocumentSyncMarker.decode(CollectionStorage.loadSyncMarker(1)),
        )
    }

    @Test
    fun aFailedImportKeepsTheCollections() {
        assertTrue(CollectionRepository.importFromJson("[]").isFailure)

        assertEquals(listOf("own"), storedIds())
    }

    private fun storedIds(): List<String> {
        CollectionRepository.clearLocalState()
        CollectionRepository.initialize()
        return CollectionRepository.collections.value.map { it.id }
    }
}
