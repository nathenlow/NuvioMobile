package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlayerShortcutSetupTest {
    private val films = PlayerShortcutProfile("films", "Films", mapOf(PlayerShortcutAction.PlayPause to listOf("button_a")))
    private val series = PlayerShortcutProfile("series", "Series", mapOf(PlayerShortcutAction.NextEpisode to listOf("button_a")))
    private val setup = PlayerShortcutSetup()
        .withProfile(films)
        .withProfile(series)
        .withSeenDevices(listOf(ConnectedShortcutDevice("pad", "Pad"), ConnectedShortcutDevice("remote", "Remote")))

    private fun PlayerShortcutSetup.activeOf(deviceId: String) = device(deviceId)?.activeProfileId

    @Test
    fun everyDeviceUsesTheUniversalProfileUntilItHasItsOwn() {
        val changed = setup
            .withShortcuts(null, PlayerShortcuts().withKey(PlayerShortcutAction.Mute, "x"))
            .activate("pad", "films")
        assertEquals(PlayerShortcutAction.Mute, changed.shortcutsFor("remote").tapActionFor("x"))
        assertEquals(PlayerShortcutAction.Mute, changed.shortcutsFor(null).tapActionFor("x"))
        assertEquals(PlayerShortcutAction.Mute, changed.shortcutsFor("pad").tapActionFor("x"))
        assertEquals(PlayerShortcutAction.PlayPause, changed.shortcutsFor("pad").tapActionFor("button_a"))
        assertNull(changed.shortcutsFor("remote").tapActionFor("button_a"))
    }

    @Test
    fun aProfileKeyWinsOverTheUniversalOneAndGivesItBack() {
        val muteOnN = setup.shortcutsOf("films").withKey(PlayerShortcutAction.Mute, "n")
        val changed = setup.withShortcuts("films", muteOnN).activate("pad", "films")
        assertEquals(PlayerShortcutAction.Mute, changed.shortcutsFor("pad").tapActionFor("n"))
        assertEquals(PlayerShortcutAction.NextEpisode, changed.shortcutsFor("remote").tapActionFor("n"))
        assertEquals(PlayerShortcutAction.NextEpisode, muteOnN.withoutKey(PlayerShortcutAction.Mute, "n").tapActionFor("n"))
    }

    @Test
    fun profilesAndDevicesAreManyToMany() {
        val linked = setup.activate("pad", "films").activate("pad", "series").activate("remote", "films")
        assertEquals(listOf("films", "series"), linked.device("pad")?.profileIds)
        assertEquals("series", linked.activeOf("pad"))
        assertEquals("films", linked.activeOf("remote"))

        val withoutFilms = linked.withoutProfile("films")
        assertEquals("series", withoutFilms.activeOf("pad"))
        assertNull(withoutFilms.activeOf("remote"))
        assertEquals("films", linked.unlink("pad", "series").activeOf("pad"))
    }

    @Test
    fun switchingGoesThroughTheProfilesOfOneDevice() {
        val linked = setup.activate("pad", "films").activate("pad", "series").activate("remote", "films")
        val switched = linked.switchProfile("pad")!!
        assertEquals("films", switched.activeOf("pad"))
        assertEquals("series", switched.switchProfile("pad")!!.activeOf("pad"))

        val back = linked.switchProfile("remote")!!
        assertNull(back.activeOf("remote"))
        assertEquals("films", back.switchProfile("remote")!!.activeOf("remote"))
        assertNull(setup.switchProfile("pad"))
        assertNull(setup.switchProfile(null))
    }

    @Test
    fun aSwitchButtonOfOneProfileAlsoLeadsBackToIt() {
        val switch = PlayerShortcutAction.SwitchProfile
        val linked = setup
            .withShortcuts("films", setup.shortcutsOf("films").withKey(switch, "button_x").withKey(switch, "n"))
            .activate("pad", "films")
        val universal = linked.switchProfile("pad")!!
        assertNull(universal.activeOf("pad"))
        assertEquals(switch, universal.shortcutsFor("pad").tapActionFor("button_x"))
        assertEquals(PlayerShortcutAction.NextEpisode, universal.shortcutsFor("pad").tapActionFor("n"))
        assertNull(universal.shortcutsFor("remote").tapActionFor("button_x"))
    }

    @Test
    fun seenDevicesKeepTheirLinks() {
        val linked = setup.activate("pad", "films")
        assertEquals(linked, linked.withSeenDevices(listOf(ConnectedShortcutDevice("pad", "Pad"))))
        assertEquals("films", linked.withSeenDevices(listOf(ConnectedShortcutDevice("pad", "New name"))).activeOf("pad"))
    }

    @Test
    fun setupSurvivesARoundTripAndBadData() {
        val linked = setup.activate("pad", "films")
            .withShortcuts(null, PlayerShortcuts().withKey(PlayerShortcutAction.Mute, "x"))
        assertEquals(linked, PlayerShortcutSetup.decode(linked.universal.encode(), linked.encodeProfiles(), linked.encodeDevices()))
        assertEquals(PlayerShortcutSetup(), PlayerShortcutSetup.decode("{", "[1]", "oops"))
        // A profile that has not synced yet leaves the device on the universal one.
        assertEquals(PlayerShortcuts(), PlayerShortcutSetup.decode(null, null, linked.encodeDevices()).shortcutsFor("pad"))
    }
}
