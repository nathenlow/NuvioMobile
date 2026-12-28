package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.assertNull
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame

class DownloadsDriveTest {
    private fun item(
        id: String,
        episode: Int,
        driveId: String? = null,
        status: DownloadStatus = DownloadStatus.Completed,
    ) = DownloadItem(
        id = id,
        contentType = "series",
        parentMetaId = "show",
        parentMetaType = "series",
        videoId = "show:1:$episode",
        title = "Show",
        seasonNumber = 1,
        episodeNumber = episode,
        streamTitle = "1080p",
        providerName = "Addon",
        providerAddonId = "addon:x:https://example.com/secret-token/manifest.json",
        sourceUrl = "https://example.com/video?key=secret",
        sourceHeaders = mapOf("Authorization" to "secret-header"),
        fileName = "$id.mkv",
        status = status,
        createdAtEpochMs = 1L,
        updatedAtEpochMs = 1L,
        driveId = driveId,
    )

    @Test
    fun withoutADriveTheLibraryIsUnchanged() {
        val local = listOf(item("a", 1), item("b", 2, status = DownloadStatus.Paused))
        assertSame(local, mergeDriveLibrary(local, emptyList()))
    }

    @Test
    fun anEpisodeFinishedOnBothIsListedOnceFromTheDevice() {
        val drive = listOf(item("d1", 1, "drive:x"), item("d2", 2, "drive:x"))
        val merged = mergeDriveLibrary(listOf(item("a", 1)), drive)
        assertEquals(listOf("a", "d2"), merged.map { it.id })
    }

    @Test
    fun anUnfinishedDeviceDownloadDoesNotHideTheDriveCopy() {
        val local = listOf(item("a", 1, status = DownloadStatus.Downloading))
        val merged = mergeDriveLibrary(local, listOf(item("d1", 1, "drive:x")))
        assertEquals(listOf("a", "d1"), merged.map { it.id })
    }

    @Test
    fun anOlderCopyOnTheSameDriveIsReplacedAndOnesElsewhereAreNot() {
        val old = item("old", 1, "drive:x")
        val elsewhere = item("elsewhere", 1, "drive:y")
        val finished = item("new", 1, "drive:x").copy(createdAtEpochMs = 2L)
        assertEquals(listOf("old"), replacedCopies(listOf(finished, old, elsewhere), finished).map { it.id })
    }

    @Test
    fun downloadsWaitingToMoveToADriveTakeRoomThere() {
        val done = item("done", 1).copy(totalBytes = 100L, downloadedBytes = 100L, moveToDriveId = "drive:x")
        val half = item("half", 2, status = DownloadStatus.Downloading)
            .copy(totalBytes = 100L, downloadedBytes = 50L, moveToDriveId = "drive:x")
        val device = item("device", 3, status = DownloadStatus.Downloading).copy(totalBytes = 100L, downloadedBytes = 50L)
        val items = listOf(done, half, device)
        assertEquals(200L, pendingBytes(items, "drive:x") { "internal" })
        assertEquals(100L, pendingBytes(items, "internal") { "internal" })
    }

    @Test
    fun theDriveRecordHoldsNoStreamAddressOrHeaders() {
        val record = encodeDriveRecord(item("a", 1, "drive:x"))
        assertFalse("secret" in record)
        assertEquals("show:1:1", decodeDriveRecord(record)?.videoId)
    }

    @Test
    fun sideFilesGoToTheDriveWithoutAddresses() {
        assertNull(driveSideFile("record.json", "{}".encodeToByteArray()))
        val manifest = """{"complete":true,"tracks":[{"sourceUrl":"https://x/secret-token/a.srt","fileName":"0.srt","language":"en"}]}"""
        val written = driveSideFile("manifest.json", manifest.encodeToByteArray())!!.decodeToString()
        assertFalse("secret-token" in written)
        assertTrue("0.srt" in written)
    }
}

class EffectiveStorageTest {
    private fun volume(id: String) =
        DownloadStorageVolume(id = id, label = id, removable = id != "internal", freeBytes = 1L, totalBytes = 2L)

    private val volumes = listOf(volume("internal"), volume("volume:sd"))

    @Test
    fun followsTheSettingUntilAStorageIsChosen() {
        assertEquals("volume:sd", effectiveStorageId(null, volumes, settingId = "volume:sd"))
        assertEquals("internal", effectiveStorageId("internal", volumes, settingId = "volume:sd"))
    }

    @Test
    fun aChosenDriveStaysChosenWhileUnpluggedButAMissingCardDoesNot() {
        assertEquals("drive:x", effectiveStorageId("drive:x", volumes, settingId = "internal"))
        assertEquals("internal", effectiveStorageId("volume:gone", volumes, settingId = "internal"))
    }

    @Test
    fun aChosenCardIsStillChosenOnceItIsListedAsADrive() {
        val listed = listOf(volume("internal"), volume("drive:sd"))
        assertEquals("drive:sd", effectiveStorageId("volume:sd", listed, settingId = "internal"))
    }
}

class DownloadSpaceTest {
    @Test
    fun unknownSizesAreTakenToBeLikeTheKnownOnes() {
        assertEquals(listOf(100L, 200L, 300L), estimateDownloadSizes(listOf(100L, null, 300L)))
    }

    @Test
    fun whatFitsIsTakenInWatchingOrderAndStopsAtTheFirstThatDoesNot() {
        assertEquals(2, countThatFit(listOf(4L, 4L, 9L, 1L), free = 10L))
        assertEquals(0, countThatFit(listOf(4L), free = 3L))
    }
}
