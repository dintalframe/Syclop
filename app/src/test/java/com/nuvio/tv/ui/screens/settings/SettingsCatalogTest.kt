package com.nuvio.tv.ui.screens.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsCatalogTest {
    @Test
    fun `Settings opens Playback directly with four everyday destinations`() {
        assertEquals(
            listOf(SettingsCategory.PLAYBACK, SettingsCategory.APPEARANCE_GROUP, SettingsCategory.ACCOUNTS, SettingsCategory.APP),
            visibleSettingsCategories()
        )
        assertTrue(settingsSubcategories(SettingsCategory.PLAYBACK, true, false, false).isEmpty())
    }

    @Test
    fun `sources and accounts keeps all service preferences together`() {
        for (primary in listOf(true, false)) {
            assertEquals(
                listOf(SettingsCategory.CONTENT_DISCOVERY, SettingsCategory.STREAMING_SERVICES, SettingsCategory.TRACKING,
                    SettingsCategory.LIBRARY, SettingsCategory.INTEGRATION),
                settingsSubcategories(SettingsCategory.ACCOUNTS, primary, false, false, pluginsEnabled = false)
            )
        }
    }

    @Test
    fun `app tools keep primary profile and watch party access gates`() {
        val app = SettingsCategory.APP
        assertEquals(listOf(SettingsCategory.ABOUT, SettingsCategory.ACCOUNT, SettingsCategory.PROFILES, SettingsCategory.WATCH_PARTY, SettingsCategory.ADVANCED),
            settingsSubcategories(app, true, true, false, isWatchPartyAvailable = true))
        assertEquals(listOf(SettingsCategory.ABOUT, SettingsCategory.PROFILES, SettingsCategory.ADVANCED),
            settingsSubcategories(app, true, true, false, localOnlyBuild = true))
        assertEquals(listOf(SettingsCategory.ABOUT, SettingsCategory.ADVANCED),
            settingsSubcategories(app, false, true, false))
        assertEquals(listOf(SettingsCategory.ABOUT, SettingsCategory.WATCH_PARTY, SettingsCategory.ADVANCED),
            settingsSubcategories(app, false, true, false, isWatchPartyAvailable = true))
    }

    @Test
    fun `appearance has its own entry in either experience`() {
        for (essential in listOf(true, false)) {
            assertEquals(listOf(SettingsCategory.APPEARANCE, SettingsCategory.LAYOUT),
                settingsSubcategories(SettingsCategory.APPEARANCE_GROUP, true, essential, false))
        }
    }

    @Test
    fun `diagnostics and plugins retain their build and experience gates`() {
        assertTrue(SettingsCategory.DEBUG in settingsSubcategories(SettingsCategory.APP, true, false, true))
        assertTrue(SettingsCategory.PLUGINS in settingsSubcategories(SettingsCategory.ACCOUNTS, true, false, true))
        for ((essential, debug) in listOf(false to false, true to true)) {
            assertFalse(SettingsCategory.DEBUG in settingsSubcategories(SettingsCategory.APP, true, essential, debug))
        }
        assertFalse(SettingsCategory.PLUGINS in settingsSubcategories(SettingsCategory.ACCOUNTS, true, true, true))
        assertFalse(SettingsCategory.PLUGINS in settingsSubcategories(SettingsCategory.ACCOUNTS, true, false, true,
            pluginsEnabled = false))
    }

    @Test
    fun `every available page has one route from the new Settings rail`() {
        for (primary in listOf(true, false)) for (essential in listOf(true, false)) {
            for (localOnly in listOf(true, false)) for (plugins in listOf(true, false)) {
                val rail = visibleSettingsCategories()
                val subcategories = rail.flatMap {
                    settingsSubcategories(it, primary, essential, true, true, plugins, localOnly)
                }
                val reachable = rail + subcategories
                assertEquals(reachable.size, reachable.toSet().size)
                assertEquals(availableSettingsCategories(primary, essential, true, true, plugins, localOnly).toSet(), reachable.toSet())
                for (child in subcategories) assertTrue(settingsRailCategory(child) in rail)
            }
        }
    }
}
