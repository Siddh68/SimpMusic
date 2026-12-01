package com.maxrave.simpmusic.live

import com.maxrave.domain.live.LiveConfig
import com.maxrave.domain.live.LiveConfigSignature
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.expect.platformHttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

/**
 * Live content without reinstalling: at launch the app fetches `live/config.json` and its detached
 * signature `live/config.json.sig` from the GitHub repository, applies the file only when the
 * Ed25519 signature verifies (LiveConfigSignature, CryptoKit on iOS) and it is newer than the one
 * it has, and keeps it in the settings store so it also holds offline and for the player and DJ.
 * Publish a new file with scripts/live/publish.sh. Nothing is executed: the file is data.
 */
object LiveConfigManager {
    private const val BASE = "https://raw.githubusercontent.com/Siddh68/SimpMusic/ios/live/"
    private const val SEEN_ANNOUNCEMENT = "live_seen_announcement"
    private const val THEME_MARKER = "live_theme_applied"
    private const val TAG = "LiveConfig"

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val _config = MutableStateFlow<LiveConfig?>(null)

    /** The config in force (last verified one), or null before any. */
    val config: StateFlow<LiveConfig?> get() = _config

    private var started = false

    fun start(store: DataStoreManager) {
        if (started) return
        started = true
        scope.launch {
            LiveConfig.decode(store.getString(LiveConfig.STORE_KEY).firstOrNull())?.let { _config.value = it }
            refresh(store)
        }
    }

    private suspend fun refresh(store: DataStoreManager) {
        if (LiveConfigSignature.verify == null) return // no verifier on this platform: never trust unsigned data
        val client = platformHttpClient()
        try {
            val stamp = (0..Int.MAX_VALUE).random() // defeats stale CDN copies between the two files
            val textResponse = client.get(BASE + "config.json?v=$stamp")
            val sigResponse = client.get(BASE + "config.json.sig?v=$stamp")
            if (!textResponse.status.isSuccess() || !sigResponse.status.isSuccess()) {
                Logger.d(TAG, "no live config published (${textResponse.status.value}/${sigResponse.status.value})")
                return
            }
            val text = textResponse.bodyAsText()
            val signature = sigResponse.bodyAsText()
            if (!LiveConfigSignature.isValid(text, signature)) {
                Logger.w(TAG, "live config signature did not verify, ignored")
                return
            }
            val config = LiveConfig.decode(text) ?: return Logger.w(TAG, "live config unreadable, ignored")
            val current = _config.value
            if (current != null && config.version <= current.version) {
                Logger.d(TAG, "live config v${config.version} already in force")
                return
            }
            store.putString(LiveConfig.STORE_KEY, text)
            _config.value = config
            Logger.i(TAG, "live config v${config.version} applied")
            applyTheme(store, config)
        } catch (e: Exception) {
            Logger.d(TAG, "live config fetch failed: ${e.message}")
        } finally {
            client.close()
        }
    }

    /** The pushed colour, only while the user is on the default theme or on a colour we pushed before. */
    private suspend fun applyTheme(
        store: DataStoreManager,
        config: LiveConfig,
    ) {
        val color = config.theme?.color?.uppercase()?.takeIf { Regex("[0-9A-F]{8}").matches(it) } ?: return
        val source = store.themeColorSource.firstOrNull()
        val marker = store.getString(THEME_MARKER).firstOrNull()
        val ours = source == DataStoreManager.THEME_COLOR_CUSTOM && marker != null && store.customThemeColor.firstOrNull()?.uppercase() == marker
        if (source != DataStoreManager.THEME_COLOR_DEFAULT && !ours) return
        store.setCustomThemeColor(color)
        store.setThemeColorSource(DataStoreManager.THEME_COLOR_CUSTOM)
        store.putString(THEME_MARKER, color)
    }

    /** The announcement to show now (not seen before), or null. */
    suspend fun pendingAnnouncement(store: DataStoreManager): LiveConfig.Announcement? {
        val a = _config.value?.announcement ?: return null
        return if (store.getString(SEEN_ANNOUNCEMENT).firstOrNull() == a.id) null else a
    }

    suspend fun markAnnouncementSeen(
        store: DataStoreManager,
        id: String,
    ) = store.putString(SEEN_ANNOUNCEMENT, id)
}
