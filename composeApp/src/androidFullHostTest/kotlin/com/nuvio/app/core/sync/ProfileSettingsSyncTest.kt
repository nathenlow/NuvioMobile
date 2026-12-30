package com.nuvio.app.core.sync

import android.content.Context
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.ServerCapabilities
import com.nuvio.app.core.network.ServerConfiguration
import com.nuvio.app.core.network.ServerConfigurationRepository
import com.nuvio.app.core.network.ServerConfigurationStorage
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.PlayerSettingsStorage
import com.nuvio.app.features.player.PlayerShortcutAction
import com.nuvio.app.features.player.PlayerShortcuts
import com.nuvio.app.features.settings.ThemeSettingsRepository
import com.nuvio.app.features.settings.ThemeSettingsStorage
import com.russhwolf.settings.SettingsInitializer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProfileSettingsSyncTest {
    private val server = MockWebServer()
    private val calls = CopyOnWriteArrayList<String>()
    private var answer = MockResponse()
    private var authStateBefore: AuthState = AuthState.Loading

    @Suppress("UNCHECKED_CAST")
    private val authState: MutableStateFlow<AuthState>
        get() = AuthRepository::class.java.getDeclaredField("_state").apply { isAccessible = true }
            .get(AuthRepository) as MutableStateFlow<AuthState>

    @Before
    fun setUp(): Unit = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        SettingsInitializer().create(context)
        ThemeSettingsStorage.initialize(context)
        context.getSharedPreferences("nuvio_player_settings", Context.MODE_PRIVATE).edit().clear().commit()
        PlayerSettingsStorage.initialize(context)
        PlayerSettingsRepository.onProfileChanged()
        SyncMarkerStorage.initialize(context)
        SyncClientIdentityStorage.initialize(context)
        ServerConfigurationStorage.initialize(context)
        // Signing in starts other requests too, so answers go by address and not by turn.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val name = request.requestUrl?.pathSegments?.last().orEmpty()
                if (!name.endsWith("profile_settings_blob")) return MockResponse().setResponseCode(404)
                calls += name
                return answer
            }
        }
        server.start()
        assertTrue(
            ServerConfigurationRepository.saveCustom(
                ServerConfiguration(
                    backendUrl = server.url("/").toString(),
                    publishableKey = "test-key",
                    capabilities = ServerCapabilities(emailPasswordAuth = true, tvLogin = false),
                    isCustom = true,
                ),
            ),
        )
        SupabaseProvider.reset()
        authStateBefore = authState.value
        authState.value = AuthState.Authenticated(userId = USER, email = "a@example.com", isAnonymous = false)
        ThemeSettingsRepository.onProfileChanged()
        ThemeSettingsRepository.setAmoled(true)
    }

    @After
    fun tearDown(): Unit = runBlocking {
        ThemeSettingsRepository.setAmoled(false)
        PlayerSettingsRepository.clearLocalState()
        authState.value = authStateBefore
        SupabaseProvider.reset()
        ServerConfigurationRepository.useOfficial()
        server.shutdown()
    }

    @Test
    fun aChangeMadeOfflineIsUploadedInsteadOfReverted(): Unit = runBlocking {
        save(DocumentSyncMarker(syncedUserId = USER, unsent = true))
        respond("null")

        assertFalse(ProfileSettingsSync.pull(1))

        assertEquals(listOf("sync_push_profile_settings_blob"), calls.toList())
        assertTrue(ThemeSettingsRepository.amoledEnabled.value)
        assertEquals(DocumentSyncMarker(syncedUserId = USER), load())
    }

    @Test
    fun theAccountsSettingsAreTakenOverWhenNothingWaits(): Unit = runBlocking {
        save(DocumentSyncMarker())
        respond("""[{"profile_id":1,"settings_json":{"version":4,"features":{}}}]""")

        assertTrue(ProfileSettingsSync.pull(1))

        assertEquals(listOf("sync_pull_profile_settings_blob"), calls.toList())
        assertFalse(ThemeSettingsRepository.amoledEnabled.value)
        assertEquals(DocumentSyncMarker(syncedUserId = USER), load())
    }

    @Test
    fun shortcutsThatAnOlderVersionLeftOutArePutBack(): Unit = runBlocking {
        val shortcuts = PlayerShortcuts().withKey(PlayerShortcutAction.Mute, "x")
        PlayerSettingsRepository.updateShortcuts { it.copy(universal = shortcuts) }
        save(DocumentSyncMarker(syncedUserId = USER))
        respond("""[{"profile_id":1,"settings_json":{"version":4,"features":{}}}]""")

        assertTrue(ProfileSettingsSync.pull(1))

        assertEquals(listOf("sync_pull_profile_settings_blob", "sync_push_profile_settings_blob"), calls.toList())
        assertEquals(shortcuts, PlayerSettingsRepository.uiState.value.shortcuts.universal)
    }

    @Test
    fun aFailedDownloadIsReportedAndKeepsTheSettings(): Unit = runBlocking {
        save(DocumentSyncMarker())
        answer = MockResponse().setResponseCode(403).setBody("""{"message":"Forbidden"}""")

        assertFails { ProfileSettingsSync.pull(1) }

        assertTrue(ThemeSettingsRepository.amoledEnabled.value)
        assertEquals(DocumentSyncMarker(), load())
    }

    private fun respond(body: String) {
        answer = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
    }

    private fun save(marker: DocumentSyncMarker) = SyncMarkerStorage.save("settings_sync_marker", 1, marker.encode())

    private fun load() = DocumentSyncMarker.decode(SyncMarkerStorage.load("settings_sync_marker", 1))

    private companion object {
        const val USER = "user-1"
    }
}
