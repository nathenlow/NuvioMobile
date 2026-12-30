@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.nuvio.app.core.storage

import platform.Foundation.NSUserDefaults
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import com.nuvio.app.features.debrid.DebridSettingsStorage
import com.nuvio.app.features.profiles.MAX_PROFILES

internal actual object PlatformLocalAccountDataCleaner {
    private val plainKeys = listOf(
        "profile_payload",
        "avatar_catalog_payload",
        "anonymous_user_id",
        "member_access_payload",
        "nuvio_resume_prompt_was_in_player",
        "nuvio_resume_prompt_last_player_video_id",
    )
    private val profilePinCachePrefixes = listOf("profile_pin_cache_")
    private val profileIndexedPrefixes = listOf(
        "installed_manifest_urls_",
        "installed_manifest_enabled_states_",
        "pending_addon_edits_",
        "plugins_state_",
        "library_payload_",
        "watched_payload_",
        "watch_progress_payload_",
    )
    private val profileScopedBaseKeys = listOf(
        "episode_shuffle",
        "catalog_settings_payload",
        "catalog_settings_sync_marker",
        "discover_catalog_key",
        "continue_watching_preferences_payload",
        "poster_card_style_payload",
        "episode_release_notifications_payload",
        "episode_release_notification_scheduled_ids",
        "calendar_payload",
        "calendar_view_mode",
        "selected_theme",
        "amoled_enabled",
        "show_loading_overlay",
        "player_shortcuts",
        "player_shortcut_profiles",
        "player_shortcut_devices",
        "preferred_audio_language",
        "secondary_preferred_audio_language",
        "preferred_subtitle_language",
        "secondary_preferred_subtitle_language",
        "subtitle_text_color",
        "subtitle_outline_enabled",
        "subtitle_font_size_sp",
        "subtitle_bottom_offset",
        "stream_reuse_last_link_enabled",
        "stream_reuse_last_link_cache_hours",
        "stream_badge_rules",
        "show_file_size_badges",
        "stream_badge_placement",
        "debrid_stream_badge_rules",
        "p2p_enabled",
        "enable_upload",
        "hide_torrent_stats",
        "mdblist_enabled",
        "mdblist_api_key",
        "mdblist_use_imdb",
        "mdblist_use_tmdb",
        "mdblist_use_tomatoes",
        "mdblist_use_metacritic",
        "mdblist_use_trakt",
        "mdblist_use_letterboxd",
        "mdblist_use_audience",
        "mdblist_use_mal",
        "trakt_auth_payload",
        "trakt_pending_writes",
        "trakt_sync_snapshot",
        "trakt_sync_playback",
        "trakt_episode_mappings",
        "simkl_auth_metadata",
        "simkl_sync_snapshot",
        "trakt_library_payload",
        "trakt_settings_payload",
        "library_display_settings_payload",
        "pending_watch_progress_source",
        "collection_mobile_settings_payload",
        "collections_payload",
        "collections_sync_marker",
        "search_history_payload",
        "recent_searches_enabled",
        "custom_poster_url_pattern",
        "custom_poster_enabled_screens",
        "meta_screen_settings_payload",
        "card_depth_style_payload",
        "comments_enabled",
        "settings_sync_marker",
        "credentials_sync_marker",
        "tmdb_enabled",
        "tmdb_api_key",
        "tmdb_language",
        "tmdb_use_trailers",
        "tmdb_use_artwork",
        "tmdb_use_basic_info",
        "tmdb_use_details",
        "tmdb_use_credits",
        "tmdb_use_productions",
        "tmdb_use_networks",
        "tmdb_use_episodes",
        "tmdb_use_season_posters",
        "tmdb_use_more_like_this",
        "tmdb_use_collections",
    )

    /** Track choices, whose keys also name the title: "audio_language|tt123_1". */
    private val trackPreferencePrefixes = listOf("subtitle_", "addon_subtitle_", "audio_")

    actual fun wipeProfile(profileId: Int) {
        val defaults = NSUserDefaults.standardUserDefaults
        defaults.dictionaryRepresentation().keys
            .filterIsInstance<String>()
            .filter { it.endsWith("_$profileId") && !it.startsWith("downloads_") }
            .forEach(defaults::removeObjectForKey)
    }

    actual fun wipe() {
        val defaults = NSUserDefaults.standardUserDefaults

        plainKeys.forEach(defaults::removeObjectForKey)
        val scopedBaseKeys = profileScopedBaseKeys + DebridSettingsStorage.baseKeys()

        (1..MAX_PROFILES).forEach { profileId ->
            profileIndexedPrefixes.forEach { prefix ->
                defaults.removeObjectForKey("$prefix$profileId")
            }
            profilePinCachePrefixes.forEach { prefix ->
                defaults.removeObjectForKey("$prefix$profileId")
            }
            scopedBaseKeys.forEach { baseKey ->
                defaults.removeObjectForKey("${baseKey}_$profileId")
            }
        }

        for (key in defaults.dictionaryRepresentation().keys) {
            val keyString = key as? String ?: continue
            if (
                keyString.startsWith("stream_link_") ||
                keyString.startsWith("cw_enrichment_cache_") ||
                ('|' in keyString && trackPreferencePrefixes.any(keyString::startsWith))
            ) {
                defaults.removeObjectForKey(keyString)
            }
        }

        val scraperCodePath = "${NSHomeDirectory()}/Library/Application Support/nuvio_plugin_scrapers"
        if (NSFileManager.defaultManager.fileExistsAtPath(scraperCodePath)) {
            NSFileManager.defaultManager.removeItemAtPath(scraperCodePath, null)
        }
        val membershipPath = "${NSHomeDirectory()}/Library/Application Support/NuvioMembership"
        if (NSFileManager.defaultManager.fileExistsAtPath(membershipPath)) {
            NSFileManager.defaultManager.removeItemAtPath(membershipPath, null)
        }
    }
}
