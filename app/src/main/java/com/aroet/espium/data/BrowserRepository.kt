package com.aroet.espium.data

import android.content.Context
import android.net.Uri
import androidx.room.Entity
import androidx.room.ColumnInfo
import androidx.room.PrimaryKey
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.aroet.espium.espiumDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.ContentBlocking
import java.util.UUID

data class HistoryEntry(
    val id: String,
    val url: String,
    val title: String,
    val visitedAt: Long,
)

@Entity(tableName = "download_tasks")
data class DownloadEntry(
    @PrimaryKey val id: String,
    val fileName: String,
    val mimeType: String,
    val uri: String,
    val storageLocation: String,
    val sourceUrl: String,
    val sizeBytes: Long,
    val downloadedAt: Long,
    val status: String = DownloadStatus.COMPLETED,
    val totalBytes: Long = sizeBytes,
    val temporaryPath: String = "",
    val supportsResume: Boolean = false,
    val etag: String = "",
    val lastModified: String = "",
    val errorMessage: String = "",
    @ColumnInfo(defaultValue = "0") val privateMode: Boolean = false,
    @ColumnInfo(defaultValue = "0") val useGeckoForResume: Boolean = false,
    @ColumnInfo(defaultValue = "1") val segmentCount: Int = 1,
    @ColumnInfo(defaultValue = "0") val progressPercent: Int = 0,
    @ColumnInfo(defaultValue = "''") val requestReferer: String = "",
    @ColumnInfo(defaultValue = "''") val requestHeadersJson: String = "",
    @ColumnInfo(defaultValue = "0") val audioConversionBitrateKbps: Int = 0,
)

@Entity(tableName = "torrent_downloads")
data class TorrentDownloadEntry(
    @PrimaryKey val id: String,
    val name: String,
    val sourceUri: String,
    val sourceType: String,
    val torrentFilePath: String,
    val saveDirectory: String,
    val infoHash: String,
    val status: String,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val uploadedBytes: Long,
    val downloadRate: Long,
    val uploadRate: Long,
    val seeds: Int,
    val createdAt: Long,
    val errorMessage: String,
    @ColumnInfo(defaultValue = "0") val peers: Int = 0,
    @ColumnInfo(defaultValue = "'[]'") val filesJson: String = "[]",
    @ColumnInfo(defaultValue = "'[]'") val trackersJson: String = "[]",
    @ColumnInfo(defaultValue = "'[]'") val peersJson: String = "[]",
    @ColumnInfo(defaultValue = "0") val downloadLimitKbps: Int = 0,
    @ColumnInfo(defaultValue = "0") val uploadLimitKbps: Int = 0,
    @ColumnInfo(defaultValue = "0") val sequentialDownload: Boolean = false,
)

object DownloadStatus {
    const val QUEUED = "QUEUED"
    const val DOWNLOADING = "DOWNLOADING"
    const val PAUSED = "PAUSED"
    const val COMPLETED = "COMPLETED"
    const val FAILED = "FAILED"
    const val SEEDING = "SEEDING"
    const val METADATA = "METADATA"
    const val CONNECTING = "CONNECTING"
    const val WAITING_FOR_SEGMENTS = "WAITING_FOR_SEGMENTS"
    const val RECORDING = "RECORDING"
    const val RECONNECTING = "RECONNECTING"
    const val FINALIZING = "FINALIZING"
    const val CONVERTING_AUDIO = "CONVERTING_AUDIO"
    const val PARTIAL = "PARTIAL"
    const val CANCELLED = "CANCELLED"
}

internal fun DownloadEntry.networkStageProgressPercent(percent: Int): Int =
    percent.coerceIn(0, 100).let { if (audioConversionBitrateKbps > 0) it * 80 / 100 else it }

internal fun DownloadEntry.audioStageProgressPercent(percent: Int): Int =
    percent.coerceIn(0, 100).let { if (audioConversionBitrateKbps > 0) 80 + it * 19 / 100 else it }

data class BrowserPrivacySettings(
    val trackingProtectionEnabled: Boolean = true,
    val cookieBehavior: Int = ContentBlocking.CookieBehavior.ACCEPT_NON_TRACKERS,
)

data class BrowserStoredData(
    val bookmarks: Set<String> = emptySet(),
    val history: List<HistoryEntry> = emptyList(),
    val privacySettings: BrowserPrivacySettings = BrowserPrivacySettings(),
    val deniedAndroidPermissions: Set<DeniedAndroidPermission> = emptySet(),
    val downloads: List<DownloadEntry> = emptyList(),
    val askDownloadLocation: Boolean = false,
    val torrentStorageRoot: String = "",
    val desktopMode: Boolean = false,
)

data class DeniedAndroidPermission(val site: String, val permission: String)

class BrowserRepository(context: Context) {
    private val store = context.espiumDataStore
    private val database = DownloadDatabase.get(context)
    private val downloadDao = database.downloadDao()
    private val torrentDownloadDao = database.torrentDownloadDao()
    private val historyMutex = Mutex()

    val activeDownloads: Flow<List<DownloadEntry>> = downloadDao.observeActiveDownloads()
    val torrentDownloads: Flow<List<TorrentDownloadEntry>> = torrentDownloadDao.observeAll()

    suspend fun getTorrentDownload(id: String) = torrentDownloadDao.getById(id)

    suspend fun removeTorrentDownload(id: String) = torrentDownloadDao.deleteById(id)

    suspend fun upsertDownloadTask(entry: DownloadEntry) = downloadDao.upsert(entry)

    suspend fun getDownloadTask(id: String): DownloadEntry? = downloadDao.getById(id)

    suspend fun getAllDownloadTasks(): List<DownloadEntry> = downloadDao.getAllDownloadTasks()

    suspend fun updateDownloadTask(entry: DownloadEntry) = downloadDao.upsert(entry)

    suspend fun removeDownloadTask(id: String) = downloadDao.deleteById(id)

    suspend fun recoverInterruptedDownloads() {
        downloadDao.markInterruptedAsPaused()
    }

    val state: Flow<BrowserStoredData> = store.data.map { preferences ->
        BrowserStoredData(
            bookmarks = preferences[BOOKMARKS] ?: emptySet(),
            history = decodeHistory(preferences[HISTORY]),
            privacySettings = BrowserPrivacySettings(
                trackingProtectionEnabled = preferences[TRACKING_PROTECTION] ?: true,
                cookieBehavior = preferences[COOKIE_BEHAVIOR]
                    ?: ContentBlocking.CookieBehavior.ACCEPT_NON_TRACKERS,
            ),
            deniedAndroidPermissions = (preferences[ANDROID_PERMISSION_DENIALS] ?: emptySet())
                .mapNotNull(::decodeDenialKey)
                .toSet(),
            downloads = decodeDownloads(preferences[DOWNLOADS]),
            askDownloadLocation = preferences[ASK_DOWNLOAD_LOCATION] ?: false,
            torrentStorageRoot = preferences[TORRENT_STORAGE_ROOT] ?: "",
            desktopMode = preferences[DESKTOP_MODE] ?: false,
        )
    }

    suspend fun setAskDownloadLocation(ask: Boolean) {
        store.edit { it[ASK_DOWNLOAD_LOCATION] = ask }
    }

    suspend fun setTorrentStorageRoot(path: String) {
        store.edit { it[TORRENT_STORAGE_ROOT] = path }
    }

    suspend fun setDesktopMode(enabled: Boolean) {
        store.edit { it[DESKTOP_MODE] = enabled }
    }

    suspend fun recordDownload(entry: DownloadEntry) {
        store.edit { preferences ->
            val old = decodeDownloads(preferences[DOWNLOADS]).filterNot { it.uri == entry.uri }
            preferences[DOWNLOADS] = encodeDownloads((listOf(entry) + old).take(MAX_DOWNLOADS))
        }
    }

    suspend fun removeDownloadFromHistory(id: String) {
        store.edit { preferences ->
            preferences[DOWNLOADS] = encodeDownloads(decodeDownloads(preferences[DOWNLOADS]).filterNot { it.id == id })
        }
    }

    suspend fun removeDownloadHistory() {
        store.edit { it.remove(DOWNLOADS) }
    }

    suspend fun toggleBookmark(url: String) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        store.edit { preferences ->
            val next = (preferences[BOOKMARKS] ?: emptySet()).toMutableSet()
            if (!next.add(url)) next.remove(url)
            preferences[BOOKMARKS] = next
        }
    }

    suspend fun setTrackingProtectionEnabled(enabled: Boolean) {
        store.edit { it[TRACKING_PROTECTION] = enabled }
    }

    suspend fun setCookieBehavior(behavior: Int) {
        if (behavior !in COOKIE_BEHAVIORS) return
        store.edit { it[COOKIE_BEHAVIOR] = behavior }
    }

    suspend fun recordVisit(url: String, title: String) {
        val scheme = Uri.parse(url).scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return
        historyMutex.withLock {
            store.edit { preferences ->
                val previous = decodeHistory(preferences[HISTORY])
                val now = System.currentTimeMillis()
                val latestVisit = previous.firstOrNull()?.takeIf {
                    it.url == url && now - it.visitedAt < 3_000L
                }
                val entry = HistoryEntry(
                    id = latestVisit?.id ?: UUID.randomUUID().toString(),
                    url = url,
                    title = title.ifBlank { url },
                    visitedAt = now,
                )
                val updated = if (latestVisit != null) listOf(entry) + previous.drop(1) else listOf(entry) + previous
                preferences[HISTORY] = encodeHistory(updated.take(MAX_HISTORY_ENTRIES))
            }
        }
    }

    suspend fun updateHistoryTitle(url: String, title: String) {
        if (url.isBlank() || title.isBlank()) return
        historyMutex.withLock {
            store.edit { preferences ->
                val entries = decodeHistory(preferences[HISTORY])
                val visit = entries.firstOrNull { it.url == url } ?: return@edit
                preferences[HISTORY] = encodeHistory(
                    entries.map { if (it.id == visit.id) it.copy(title = title) else it },
                )
            }
        }
    }

    suspend fun removeHistoryEntry(id: String) {
        historyMutex.withLock {
            store.edit { preferences ->
                preferences[HISTORY] = encodeHistory(decodeHistory(preferences[HISTORY]).filterNot { it.id == id })
            }
        }
    }

    suspend fun removeHistoryEntries(ids: Set<String>) {
        if (ids.isEmpty()) return
        historyMutex.withLock {
            store.edit { preferences ->
                preferences[HISTORY] = encodeHistory(decodeHistory(preferences[HISTORY]).filterNot { it.id in ids })
            }
        }
    }

    suspend fun editHistoryEntry(id: String, title: String, url: String) {
        if (!url.startsWith("https://", ignoreCase = true) && !url.startsWith("http://", ignoreCase = true)) return
        historyMutex.withLock {
            store.edit { preferences ->
                val entries = decodeHistory(preferences[HISTORY])
                if (entries.none { it.id == id }) return@edit
                preferences[HISTORY] = encodeHistory(
                    entries.map { entry ->
                        if (entry.id == id) entry.copy(title = title.ifBlank { url }, url = url) else entry
                    },
                )
            }
        }
    }

    suspend fun clearHistory() {
        historyMutex.withLock { store.edit { it.remove(HISTORY) } }
    }

    suspend fun clearHistorySince(startTimeMillis: Long) {
        historyMutex.withLock {
            store.edit { preferences ->
                preferences[HISTORY] = encodeHistory(
                    decodeHistory(preferences[HISTORY]).filter { it.visitedAt < startTimeMillis },
                )
            }
        }
    }

    suspend fun recordAndroidPermissionDenials(site: String, permissions: List<String>) {
        val keys = permissions.map { denialKey(site, it) }.toSet()
        store.edit { preferences ->
            preferences[ANDROID_PERMISSION_DENIALS] =
                (preferences[ANDROID_PERMISSION_DENIALS] ?: emptySet()) + keys
        }
    }

    suspend fun clearAndroidPermissionDenial(site: String, permission: String) {
        store.edit { preferences ->
            preferences[ANDROID_PERMISSION_DENIALS] =
                (preferences[ANDROID_PERMISSION_DENIALS] ?: emptySet()) - denialKey(site, permission)
        }
    }

    suspend fun clearBrowsingDataMetadata() {
        historyMutex.withLock {
            store.edit {
                it.remove(HISTORY)
                it.remove(ANDROID_PERMISSION_DENIALS)
            }
        }
    }

    suspend fun clearAndroidPermissionDenials() {
        store.edit { it.remove(ANDROID_PERMISSION_DENIALS) }
    }

    suspend fun clearSiteMetadata(host: String) {
        val normalizedHost = host.lowercase().removePrefix("www.")
        historyMutex.withLock {
            store.edit { preferences ->
                preferences[HISTORY] = encodeHistory(decodeHistory(preferences[HISTORY]).filterNot { entry ->
                    val entryHost = Uri.parse(entry.url).host.orEmpty().lowercase().removePrefix("www.")
                    entryHost == normalizedHost
                })
                preferences[ANDROID_PERMISSION_DENIALS] = (preferences[ANDROID_PERMISSION_DENIALS] ?: emptySet())
                    .filterNot { it.substringBefore('|').lowercase().removePrefix("www.") == normalizedHost }
                    .toSet()
            }
        }
    }

    private fun decodeHistory(encoded: String?): List<HistoryEntry> {
        if (encoded.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(encoded)
            List(array.length()) { index ->
                val item = array.getJSONObject(index)
                HistoryEntry(
                    id = item.getString("id"),
                    url = item.getString("url"),
                    title = item.optString("title").ifBlank { item.getString("url") },
                    visitedAt = item.optLong("visitedAt"),
                )
            }.sortedByDescending { it.visitedAt }
        }.getOrDefault(emptyList())
    }

    private fun encodeHistory(entries: List<HistoryEntry>): String = JSONArray().apply {
        entries.forEach { entry ->
            put(JSONObject().apply {
                put("id", entry.id)
                put("url", entry.url)
                put("title", entry.title)
                put("visitedAt", entry.visitedAt)
            })
        }
    }.toString()

    private fun decodeDownloads(encoded: String?): List<DownloadEntry> {
        if (encoded.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(encoded)
            List(array.length()) { index ->
                val item = array.getJSONObject(index)
                DownloadEntry(
                    id = item.getString("id"),
                    fileName = item.getString("fileName"),
                    mimeType = item.optString("mimeType", "application/octet-stream"),
                    uri = item.getString("uri"),
                    storageLocation = item.optString("storageLocation", "Selected location"),
                    sourceUrl = item.optString("sourceUrl"),
                    sizeBytes = item.optLong("sizeBytes"),
                    downloadedAt = item.optLong("downloadedAt"),
                )
            }.sortedByDescending { it.downloadedAt }
        }.getOrDefault(emptyList())
    }

    private fun encodeDownloads(entries: List<DownloadEntry>): String = JSONArray().apply {
        entries.forEach { entry ->
            put(JSONObject().apply {
                put("id", entry.id)
                put("fileName", entry.fileName)
                put("mimeType", entry.mimeType)
                put("uri", entry.uri)
                put("storageLocation", entry.storageLocation)
                put("sourceUrl", entry.sourceUrl)
                put("sizeBytes", entry.sizeBytes)
                put("downloadedAt", entry.downloadedAt)
            })
        }
    }.toString()

    companion object {
        private fun denialKey(site: String, permission: String): String =
            "${site.lowercase()}|$permission"

        private fun decodeDenialKey(value: String): DeniedAndroidPermission? {
            val separator = value.indexOf('|')
            if (separator <= 0 || separator == value.lastIndex) return null
            return DeniedAndroidPermission(value.substring(0, separator), value.substring(separator + 1))
        }

        val BOOKMARKS = stringSetPreferencesKey("bookmarks")
        val HISTORY = stringPreferencesKey("history")
        val DOWNLOADS = stringPreferencesKey("downloads")
        val ASK_DOWNLOAD_LOCATION = booleanPreferencesKey("ask_download_location")
        val TORRENT_STORAGE_ROOT = stringPreferencesKey("torrent_storage_root")
        val DESKTOP_MODE = booleanPreferencesKey("desktop_mode")
        val TRACKING_PROTECTION = booleanPreferencesKey("tracking_protection")
        val COOKIE_BEHAVIOR = intPreferencesKey("cookie_behavior")
        val ANDROID_PERMISSION_DENIALS = stringSetPreferencesKey("android_permission_denials")
        const val MAX_HISTORY_ENTRIES = 500
        const val MAX_DOWNLOADS = 500
        val COOKIE_BEHAVIORS = setOf(
            ContentBlocking.CookieBehavior.ACCEPT_NON_TRACKERS,
            ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS,
            ContentBlocking.CookieBehavior.ACCEPT_ALL,
        )
    }
}
