package com.nuvio.tv.ui.components

import com.nuvio.tv.domain.model.AddonStreams

/** Empty diagnostic groups carry provider state, never selectable source rows. */
internal fun sourceChipsForGroups(existing: List<SourceChipItem>, groups: List<AddonStreams>): List<SourceChipItem> {
    val statuses = groups.groupBy { it.addonName }.mapValues { (_, sameName) ->
        when {
            sameName.any { it.streams.isNotEmpty() } -> SourceChipStatus.SUCCESS
            sameName.any { it.searchDiagnostics?.complete == false } -> SourceChipStatus.LOADING
            sameName.any { it.searchDiagnostics?.hasSearchFailure == true } -> SourceChipStatus.ERROR
            else -> SourceChipStatus.EMPTY
        }
    }
    val names = (existing.map { it.name } + statuses.keys).distinct()
    return names.map { name -> SourceChipItem(name, statuses[name] ?: existing.first { it.name == name }.status) }
}
