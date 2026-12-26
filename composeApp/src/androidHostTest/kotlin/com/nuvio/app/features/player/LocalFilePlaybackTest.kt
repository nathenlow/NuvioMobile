@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.app.features.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalFilePlaybackTest {

    @Test
    fun `a downloaded file starts and seeks with one second buffered`() {
        assertFalse(startsPlayback(bufferedMs = 900, rebuffering = false))
        assertTrue(startsPlayback(bufferedMs = 1_000, rebuffering = false))
    }

    @Test
    fun `a downloaded file that stalled waits for three seconds`() {
        assertFalse(startsPlayback(bufferedMs = 2_900, rebuffering = true))
        assertTrue(startsPlayback(bufferedMs = 3_000, rebuffering = true))
    }

    @Test
    fun `buffered reads return the same bytes as the file from any position`() {
        val content = Random(7).nextBytes(300_000)
        val file = File.createTempFile("local", ".mkv").apply { writeBytes(content); deleteOnExit() }
        val source = BufferedReadDataSource(FileDataSource())
        for (position in listOf(0, 1, 65_535, 65_536, 200_001, 299_999)) {
            assertContentEquals(
                content.copyOfRange(position, content.size),
                source.readFrom(Uri.fromFile(file), position.toLong()),
            )
        }
    }

    private fun startsPlayback(bufferedMs: Long, rebuffering: Boolean): Boolean {
        val loadControl = NuvioExoPlayerPerformanceHelper.buildLoadControl(
            context = ApplicationProvider.getApplicationContext(),
            localFileSource = true,
        )
        loadControl.onPrepared(PlayerId.UNSET)
        return loadControl.shouldStartPlayback(
            LoadControl.Parameters(
                PlayerId.UNSET,
                Timeline.EMPTY,
                MediaSource.MediaPeriodId(Any()),
                0L,
                bufferedMs * 1_000L,
                1f,
                true,
                rebuffering,
                C.TIME_UNSET,
                C.TIME_UNSET,
            ),
        )
    }

    /** Mixes the tiny and large reads that extractors make. */
    private fun DataSource.readFrom(uri: Uri, position: Long): ByteArray {
        val output = ByteArrayOutputStream()
        val chunk = ByteArray(100_000)
        val sizes = intArrayOf(1, 8, 1_000, 100_000)
        var turn = 0
        open(DataSpec.Builder().setUri(uri).setPosition(position).build())
        while (true) {
            val count = read(chunk, 0, sizes[turn++ % sizes.size])
            if (count == C.RESULT_END_OF_INPUT) break
            output.write(chunk, 0, count)
        }
        close()
        return output.toByteArray()
    }
}
