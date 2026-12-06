package com.nuvio.tv.ui.screens.library

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nuvio.tv.R
import com.nuvio.tv.ui.components.EmptyScreenState

@Composable
internal fun LibraryEmptySavedState(title: String, subtitle: String, onFindTitle: () -> Unit) {
    EmptyScreenState(
        title = title,
        subtitle = subtitle,
        icon = Icons.Default.BookmarkBorder,
        height = 260.dp,
        actionLabel = stringResource(R.string.nav_search),
        onAction = onFindTitle
    )
}
