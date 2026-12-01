package com.maxrave.simpmusic.live

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalUriHandler
import com.maxrave.domain.live.LiveConfig
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.simpmusic.ui.theme.typo
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/** This build's number. Bump it with every release; the live config's latestBuild is compared to it. */
object AppBuild {
    const val NUMBER = 2
}

/**
 * Starts the live-config fetch and shows what it brings: a one-off announcement, and "a new
 * version is available" when the published latest build is newer than this one ("Later" hides it
 * until the next newer build).
 */
@Composable
fun LiveNoticesHost() {
    val store = koinInject<DataStoreManager>()
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    val config by LiveConfigManager.config.collectAsState()
    var announcement by remember { mutableStateOf<LiveConfig.Announcement?>(null) }
    var update by remember { mutableStateOf<LiveConfig.LatestBuild?>(null) }

    LaunchedEffect(Unit) { LiveConfigManager.start(store) }
    LaunchedEffect(config) {
        val c = config ?: return@LaunchedEffect
        announcement = LiveConfigManager.pendingAnnouncement(store)
        val latest = c.latestBuild
        val dismissed = store.getString(DISMISSED_BUILD).firstOrNull()?.toIntOrNull() ?: 0
        update = latest?.takeIf { it.build > AppBuild.NUMBER && it.build > dismissed }
    }

    update?.let { u ->
        AlertDialog(
            onDismissRequest = { update = null },
            title = { Text("New version available", style = typo().titleMedium) },
            text = {
                Text(
                    (if (u.name.isNotBlank()) u.name + "\n\n" else "") + u.notes.ifBlank { "A newer SimpMusic build is ready." },
                    style = typo().bodyMedium,
                )
            },
            confirmButton = {
                if (u.url.isNotBlank()) {
                    TextButton(onClick = {
                        update = null
                        runCatching { uri.openUri(u.url) }
                    }) { Text("Get it") }
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    update = null
                    scope.launch { store.putString(DISMISSED_BUILD, u.build.toString()) }
                }) { Text("Later") }
            },
        )
        return
    }

    announcement?.let { a ->
        fun close() {
            announcement = null
            scope.launch { LiveConfigManager.markAnnouncementSeen(store, a.id) }
        }
        AlertDialog(
            onDismissRequest = { close() },
            title = { Text(a.title, style = typo().titleMedium) },
            text = { Text(a.text, style = typo().bodyMedium) },
            confirmButton = {
                val link = a.url
                if (!link.isNullOrBlank()) {
                    TextButton(onClick = {
                        close()
                        runCatching { uri.openUri(link) }
                    }) { Text("Open") }
                }
                TextButton(onClick = { close() }) { Text("OK") }
            },
        )
    }
}

private const val DISMISSED_BUILD = "live_update_dismissed_build"
