package com.maxrave.simpmusic.ui.screen.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.maxrave.domain.data.type.PlaylistType
import com.maxrave.domain.utils.LocalResource
import com.maxrave.simpmusic.ui.component.HomeItemContentPlaylist
import com.maxrave.simpmusic.ui.component.openLibraryPlaylist
import com.maxrave.simpmusic.ui.theme.typo

/**
 * One row of the one-page Library: a title with "See all" (which opens the full grid) above a
 * sideways list of the first playlists. Hidden while it has nothing to show, unless [onCreate] is
 * given (then it shows a "New playlist" button so an empty Library still offers the first step).
 */
@Composable
fun LibraryShelf(
    title: String,
    data: LocalResource<out List<*>>,
    navController: NavController,
    onSeeAll: () -> Unit,
    onCreate: (() -> Unit)? = null,
) {
    val items = ((data as? LocalResource.Success<*>)?.data as? List<*>).orEmpty().filterIsInstance<PlaylistType>()
    if (items.isEmpty() && onCreate == null) return
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = typo().titleMedium, modifier = Modifier.weight(1f))
            if (onCreate != null) {
                TextButton(onClick = onCreate) { Text("New", style = typo().labelMedium) }
            }
            if (items.isNotEmpty()) {
                TextButton(onClick = onSeeAll) { Text("See all", style = typo().labelMedium) }
            }
        }
        if (items.isEmpty()) {
            Text(
                "No playlists yet",
                style = typo().bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        } else {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 6.dp),
            ) {
                items(items.take(SHELF_ITEMS)) { item ->
                    HomeItemContentPlaylist(
                        onClick = { openLibraryPlaylist(navController, item) },
                        data = item,
                        thumbSize = 132.dp,
                    )
                }
            }
        }
    }
}

/** The less-used Library lists, as one row of small buttons at the bottom of the page. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LibraryMoreRow(entries: List<Pair<String, () -> Unit>>) {
    if (entries.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("More", style = typo().titleMedium)
        // Wraps onto a second line instead of squeezing a chip until its label breaks one
        // letter per line (which "Favorite podcasts" did on a phone).
        FlowRow(
            Modifier.padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            entries.forEach { (label, onClick) ->
                AssistChip(
                    onClick = onClick,
                    label = { Text(label, style = typo().labelMedium, maxLines = 1, softWrap = false) },
                )
            }
        }
    }
}

private const val SHELF_ITEMS = 12
