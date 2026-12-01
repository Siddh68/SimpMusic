package com.maxrave.simpmusic.ui.component

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.maxrave.domain.data.entities.DownloadState
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.repository.SongRepository
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.ui.theme.typo
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import org.koin.compose.koinInject
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * "You love this song": after [PLAYS] plays (each [PLAY_SECONDS] s of actual listening) within
 * [WINDOW_DAYS] days of a song that is not downloaded, asks whether to download it.
 * Download / Not now (asks again after [SNOOZE_DAYS] days) / Never for this song.
 * A song already downloaded — on its own or with a playlist — is never offered: the song row's
 * download state is checked, and the downloader itself skips files it already has.
 */
@Composable
fun DownloadSuggestionHost() {
    val handler = koinInject<MediaPlayerHandler>()
    val store = koinInject<DataStoreManager>()
    val songs = koinInject<SongRepository>()
    val downloads = koinInject<DownloadHandler>()
    val scope = rememberCoroutineScope()
    var offer by remember { mutableStateOf<Pair<SongEntity, Int>?>(null) }

    LaunchedEffect(Unit) {
        handler.nowPlaying
            .map { it?.mediaId }
            .distinctUntilChanged()
            .collectLatest { id ->
                if (id == null) return@collectLatest
                var listened = 0
                while (listened < PLAY_SECONDS) {
                    delay(1000)
                    if (handler.controlState.value.isPlaying) listened++
                }
                val state = PlayCounter.load(store)
                val today = today()
                val plays = state.record(id, today)
                PlayCounter.save(store, state)
                if (plays < PLAYS || id in state.never || (state.snoozed[id] ?: Int.MIN_VALUE) > today) return@collectLatest
                val song = songs.getSongById(id).firstOrNull() ?: return@collectLatest
                if (song.downloadState != DownloadState.STATE_NOT_DOWNLOADED) return@collectLatest
                Logger.i("DownloadSuggestion", "$id played $plays times in $WINDOW_DAYS days, offering a download")
                offer = song to plays
            }
    }

    val current = offer ?: return
    val (song, plays) = current
    fun answer(action: suspend (PlayCounter.State) -> Unit) {
        offer = null
        scope.launch {
            val state = PlayCounter.load(store)
            action(state)
            PlayCounter.save(store, state)
        }
    }
    AlertDialog(
        onDismissRequest = { answer { it.snoozed[song.videoId] = today() + SNOOZE_DAYS } },
        title = { Text("You love this song", style = typo().titleMedium) },
        text = {
            Text(
                "You've played “${song.title}” $plays times lately. Download it to listen offline?",
                style = typo().bodyMedium,
            )
        },
        confirmButton = {
            TextButton(onClick = {
                answer { downloads.downloadTrack(song.videoId, song.title, song.thumbnails.orEmpty()) }
            }) { Text("Download") }
        },
        dismissButton = {
            TextButton(onClick = { answer { it.snoozed[song.videoId] = today() + SNOOZE_DAYS } }) { Text("Not now") }
            TextButton(onClick = { answer { it.never += song.videoId } }) { Text("Never for this song") }
        },
    )
}

@OptIn(ExperimentalTime::class)
private fun today(): Int = (Clock.System.now().toEpochMilliseconds() / 86_400_000L).toInt()

private const val PLAYS = 5
private const val PLAY_SECONDS = 30
private const val WINDOW_DAYS = 14
private const val SNOOZE_DAYS = 7

/** Plays per song (as days), kept small: only the last [WINDOW_DAYS] days and the 300 newest songs. */
internal object PlayCounter {
    private const val KEY = "download_suggestion_state"
    private val json = Json { ignoreUnknownKeys = true }

    @kotlinx.serialization.Serializable
    class State(
        val plays: MutableMap<String, MutableList<Int>> = mutableMapOf(),
        val snoozed: MutableMap<String, Int> = mutableMapOf(),
        val never: MutableSet<String> = mutableSetOf(),
    ) {
        /** Records a play today and returns the song's plays inside the window. */
        fun record(
            id: String,
            today: Int,
        ): Int {
            val days = plays.getOrPut(id) { mutableListOf() }
            days += today
            days.removeAll { it <= today - WINDOW_DAYS }
            plays.entries.removeAll { (_, d) -> d.isEmpty() || d.last() <= today - WINDOW_DAYS }
            if (plays.size > 300) {
                plays.entries.sortedBy { it.value.last() }.take(plays.size - 300).forEach { plays.remove(it.key) }
            }
            return days.size
        }
    }

    suspend fun load(store: DataStoreManager): State =
        store.getString(KEY).firstOrNull()?.let { runCatching { json.decodeFromString(State.serializer(), it) }.getOrNull() } ?: State()

    suspend fun save(
        store: DataStoreManager,
        state: State,
    ) {
        store.putString(KEY, json.encodeToString(State.serializer(), state))
    }
}
