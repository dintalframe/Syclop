package com.nuvio.tv.ui.screens.settings

internal enum class SettingsCategory {
    ACCOUNTS,
    APP,
    SOURCES,
    APPEARANCE_GROUP,
    LIBRARY,
    ADVANCED_GROUP,
    ACCOUNT,
    PROFILES,
    WATCH_PARTY,
    APPEARANCE,
    LAYOUT,
    CONTENT_DISCOVERY,
    PLAYBACK,
    INTEGRATION,
    STREAMING_SERVICES,
    PLUGINS,
    TRACKING,
    ADVANCED,
    ABOUT,
    DEBUG,
    EXPERIENCE
}

internal fun visibleSettingsCategories(): List<SettingsCategory> =
    listOf(SettingsCategory.PLAYBACK, SettingsCategory.APPEARANCE_GROUP, SettingsCategory.ACCOUNTS, SettingsCategory.APP)

internal fun availableSettingsCategories(
    isPrimaryProfile: Boolean,
    isEssentialMode: Boolean,
    isDebugBuild: Boolean,
    isWatchPartyAvailable: Boolean = false,
    pluginsEnabled: Boolean = true,
    localOnlyBuild: Boolean = false
): List<SettingsCategory> = SettingsCategory.entries.filter { category ->
    when (category) {
        SettingsCategory.ACCOUNT -> isPrimaryProfile && !localOnlyBuild
        SettingsCategory.PROFILES -> isPrimaryProfile
        SettingsCategory.WATCH_PARTY -> isWatchPartyAvailable
        SettingsCategory.PLUGINS -> pluginsEnabled && !isEssentialMode
        SettingsCategory.DEBUG -> isDebugBuild && !isEssentialMode
        SettingsCategory.SOURCES, SettingsCategory.ADVANCED_GROUP, SettingsCategory.EXPERIENCE -> false
        else -> true
    }
}

/** Leaf pages keep their existing identity; the rail shows the everyday task that owns them. */
internal fun settingsRailCategory(category: SettingsCategory): SettingsCategory = when (category) {
    SettingsCategory.ACCOUNT, SettingsCategory.PROFILES, SettingsCategory.WATCH_PARTY,
    SettingsCategory.ABOUT, SettingsCategory.ADVANCED, SettingsCategory.DEBUG,
    SettingsCategory.ADVANCED_GROUP, SettingsCategory.EXPERIENCE -> SettingsCategory.APP
    SettingsCategory.TRACKING, SettingsCategory.CONTENT_DISCOVERY, SettingsCategory.STREAMING_SERVICES,
    SettingsCategory.SOURCES, SettingsCategory.LIBRARY, SettingsCategory.INTEGRATION,
    SettingsCategory.PLUGINS -> SettingsCategory.ACCOUNTS
    SettingsCategory.APPEARANCE, SettingsCategory.LAYOUT -> SettingsCategory.APPEARANCE_GROUP
    else -> category
}

internal fun settingsSubcategories(
    category: SettingsCategory,
    isPrimaryProfile: Boolean,
    isEssentialMode: Boolean,
    isDebugBuild: Boolean,
    isWatchPartyAvailable: Boolean = false,
    pluginsEnabled: Boolean = true,
    localOnlyBuild: Boolean = false
): List<SettingsCategory> {
    val available = availableSettingsCategories(isPrimaryProfile, isEssentialMode, isDebugBuild,
        isWatchPartyAvailable, pluginsEnabled, localOnlyBuild)
    val entries = when (category) {
        SettingsCategory.ACCOUNTS -> listOf(SettingsCategory.CONTENT_DISCOVERY, SettingsCategory.STREAMING_SERVICES,
            SettingsCategory.TRACKING, SettingsCategory.LIBRARY, SettingsCategory.INTEGRATION, SettingsCategory.PLUGINS)
        SettingsCategory.APPEARANCE_GROUP -> listOf(SettingsCategory.APPEARANCE, SettingsCategory.LAYOUT)
        SettingsCategory.APP -> listOf(SettingsCategory.ABOUT, SettingsCategory.ACCOUNT, SettingsCategory.PROFILES,
            SettingsCategory.WATCH_PARTY, SettingsCategory.ADVANCED, SettingsCategory.DEBUG)
        else -> emptyList()
    }
    return entries.filter { it in available }
}

/** Returning focus to the same group must not replace an open page after the rail's delay. */
internal fun settingsCategoryOnRailFocus(current: SettingsCategory, focused: SettingsCategory): SettingsCategory =
    if (settingsRailCategory(current) == focused) current else focused

internal fun settingsBackTarget(current: SettingsCategory): SettingsCategory? =
    settingsRailCategory(current).takeIf { it != current }

internal fun settingsMenuFocusTarget(entries: List<SettingsCategory>, preferred: SettingsCategory?): SettingsCategory? =
    preferred?.takeIf { it in entries } ?: entries.firstOrNull()
