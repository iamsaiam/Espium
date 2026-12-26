package com.aroet.espium.browser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.StatFs
import android.os.PowerManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aroet.espium.R
import com.aroet.espium.data.DownloadDatabase
import com.aroet.espium.data.TorrentDownloadEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import org.libtorrent4j.AlertListener
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.Priority
import org.libtorrent4j.AnnounceEntry
import org.libtorrent4j.alerts.AddTorrentAlert
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.SaveResumeDataAlert
import org.libtorrent4j.alerts.TorrentAlert
import org.libtorrent4j.alerts.TrackerAnnounceAlert
import org.libtorrent4j.alerts.TrackerErrorAlert
import org.libtorrent4j.alerts.ListenFailedAlert
import org.libtorrent4j.alerts.TrackerReplyAlert
import org.libtorrent4j.swig.torrent_flags_t
import org.libtorrent4j.Vectors
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.libtorrent
import org.json.JSONArray
import org.json.JSONObject
import com.aroet.espium.data.BrowserRepository
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

data class TorrentStorageOption(
    val directory: String,
    val label: String,
    val availableBytes: Long,
)

/** Runs the libtorrent session and writes transfer state to Room for the Downloads screen. */
class TorrentDownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val engineMutex = Mutex()
    private val handleMutex = Mutex()
    private val queueMutex = Mutex()
    private val taskDao by lazy { DownloadDatabase.get(this).torrentDownloadDao() }
    private val repository by lazy { BrowserRepository(this) }
    private val handles = ConcurrentHashMap<String, TorrentHandle>()
    private val pendingAddIds = ConcurrentLinkedQueue<String>()
    private val storageCheckedIds = ConcurrentHashMap.newKeySet<String>()
    private val pendingResumeHashes = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var lastResumeCheckpointAt = 0L
    @Volatile private var sessionManager: SessionManager? = null
    @Volatile private var isStopping = false
    @Volatile private var monitorJob: Job? = null
    private var transferWakeLock: PowerManager.WakeLock? = null
    @Volatile private var lastAppliedSettingsKey = ""

    private val alertListener = object : AlertListener {
        override fun types(): IntArray = intArrayOf(
            AlertType.ADD_TORRENT.swig(),
            AlertType.TRACKER_ANNOUNCE.swig(),
            AlertType.TRACKER_REPLY.swig(),
            AlertType.TRACKER_ERROR.swig(),
            AlertType.LISTEN_FAILED.swig(),
            AlertType.SAVE_RESUME_DATA.swig(),
            AlertType.SAVE_RESUME_DATA_FAILED.swig(),
        )

        override fun alert(alert: Alert<*>) {
            if (alert.type() == AlertType.SAVE_RESUME_DATA) {
                val torrentAlert = alert as? TorrentAlert<*> ?: return
                val handle = runCatching { torrentAlert.handle() }.getOrNull() ?: return
                val hash = runCatching { handle.infoHash().toHex() }.getOrNull() ?: return
                try {
                    val params = (alert as SaveResumeDataAlert).params().swig()
                    val bytes = Vectors.byte_vector2bytes(libtorrent.write_resume_data_buf_ex(params))
                    val resumeDir = File(filesDir, "torrent-resume").apply { mkdirs() }
                    val target = File(resumeDir, "$hash.fastresume")
                    val temporary = File(resumeDir, "$hash.fastresume.tmp")
                    FileOutputStream(temporary).use { output ->
                        output.write(bytes)
                        output.fd.sync()
                    }
                    runCatching { Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
                        .getOrElse {
                            if (target.exists() && !target.delete()) throw it
                            if (!temporary.renameTo(target)) throw it
                        }
                } catch (error: Throwable) {
                    Log.w(TAG, "Couldn't save fast-resume checkpoint for $hash", error)
                } finally {
                    pendingResumeHashes.remove(hash)
                }
                return
            }
            if (alert.type() == AlertType.SAVE_RESUME_DATA_FAILED) {
                val handle = (alert as? TorrentAlert<*>)?.let { runCatching { it.handle() }.getOrNull() }
                handle?.let { runCatching { it.infoHash().toHex() }.getOrNull() }?.let(pendingResumeHashes::remove)
                return
            }
            when (alert) {
                is TrackerAnnounceAlert -> Log.i(TAG, "announce ${alert.trackerUrl()} ${alert.getEvent()}")
                is TrackerReplyAlert -> Log.i(TAG, "tracker ${alert.trackerUrl()} returned ${alert.numPeers()} peers")
                is TrackerErrorAlert -> Log.w(TAG, "tracker ${alert.trackerUrl()} error: ${alert.errorMessage()}")
                is ListenFailedAlert -> Log.e(
                    TAG,
                    "listen failed on ${alert.listenInterface()} (${alert.operation()}, ${alert.socketType()}): ${alert.error().message}",
                )
            }
            val addAlert = alert as? AddTorrentAlert ?: return
            val taskId = pendingAddIds.poll() ?: return
            if (addAlert.error().isError) {
                scope.launch { markFailed(taskId, addAlert.error().message) }
                return
            }
            val alertHandle = addAlert.handle()
            if (!alertHandle.isValid) {
                scope.launch { markFailed(taskId, "libtorrent could not create a torrent handle") }
                return
            }
            // Alert-owned handles are tied to the alert's native lifetime. Find
            // the torrent again through the live session and retain that handle.
            val handle = sessionManager?.find(alertHandle.infoHash())
            if (handle == null || !handle.isValid) {
                scope.launch { markFailed(taskId, "libtorrent could not retain the torrent handle") }
                return
            }
            handles[taskId] = handle
            scope.launch {
                val saved = taskDao.getById(taskId) ?: return@launch
                if (saved.sequentialDownload && handle.isValid) runCatching { handle.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD) }
                if (handle.isValid) runCatching {
                    handle.downloadLimit = saved.downloadLimitKbps.toLong().times(1024L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    handle.uploadLimit = saved.uploadLimitKbps.toLong().times(1024L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                }
                if (handle.isValid && handle.status().hasMetadata()) runCatching {
                    val savedFiles = JSONArray(saved.filesJson)
                    for (index in 0 until savedFiles.length()) {
                        val file = savedFiles.optJSONObject(index) ?: continue
                        val fileIndex = file.optInt("index", -1)
                        val priority = runCatching { Priority.valueOf(file.optString("priority", "DEFAULT")) }.getOrDefault(Priority.DEFAULT)
                        if (fileIndex >= 0) {
                            handle.filePriority(fileIndex, priority)
                            val savedPath = file.optString("path")
                            val currentPath = handle.torrentFile()?.files()?.filePath(fileIndex)
                            if (savedPath.isNotBlank() && currentPath != null && savedPath != currentPath) {
                                handle.swig().rename_file(fileIndex, savedPath)
                            }
                        }
                    }
                }
                if (handle.isValid) runCatching {
                    val savedTrackers = JSONArray(saved.trackersJson)
                    val restoredTrackers = (0 until savedTrackers.length()).mapNotNull { index ->
                        val item = savedTrackers.opt(index)
                        if (item is JSONObject && item.optBoolean("managedEmpty")) return@mapNotNull null
                        val url = if (item is JSONObject) item.optString("url") else item?.toString().orEmpty()
                        url.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) || it.startsWith("udp://", true) }
                            ?.let(::AnnounceEntry)
                    }
                    if (saved.trackersJson != "[]") handle.replaceTrackers(restoredTrackers)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Torrent downloads", NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        isStopping = false
        try {
            startForeground(NOTIFICATION_ID, notification("Starting torrent engine"))
        } catch (error: Exception) {
            Log.w(TAG, "Android refused the torrent foreground service", error)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        scope.launch {
            try {
                if (intent?.action !in setOf(ACTION_ADD_MAGNET, ACTION_ADD_FILE)) ensureEngine()
                when (intent?.action) {
                    ACTION_ADD_MAGNET -> addMagnet(intent.getStringExtra(EXTRA_SOURCE).orEmpty())
                    ACTION_ADD_FILE -> addTorrentFile(Uri.parse(intent.getStringExtra(EXTRA_SOURCE).orEmpty()))
                    ACTION_TOGGLE -> toggleTorrent(intent.getStringExtra(EXTRA_ID).orEmpty())
                    ACTION_SET_PRIORITY -> setFilePriority(
                        intent.getStringExtra(EXTRA_ID).orEmpty(),
                        intent.getIntExtra(EXTRA_FILE_INDEX, -1),
                        intent.getStringExtra(EXTRA_PRIORITY).orEmpty(),
                    )
                    ACTION_SET_SEQUENTIAL -> setSequentialDownload(
                        intent.getStringExtra(EXTRA_ID).orEmpty(),
                        intent.getBooleanExtra(EXTRA_ENABLED, false),
                    )
                    ACTION_SET_TORRENT_LIMIT -> setTorrentSpeedLimits(
                        intent.getStringExtra(EXTRA_ID).orEmpty(),
                        intent.getIntExtra(EXTRA_DOWNLOAD_LIMIT, 0),
                        intent.getIntExtra(EXTRA_UPLOAD_LIMIT, 0),
                    )
                    ACTION_RENAME_FILE -> renameTorrentFile(
                        intent.getStringExtra(EXTRA_ID).orEmpty(),
                        intent.getIntExtra(EXTRA_FILE_INDEX, -1),
                        intent.getStringExtra(EXTRA_FILE_NAME).orEmpty(),
                    )
                    ACTION_ADD_TRACKER -> addTracker(intent.getStringExtra(EXTRA_ID).orEmpty(), intent.getStringExtra(EXTRA_TRACKER).orEmpty())
                    ACTION_REMOVE_TRACKER -> removeTracker(intent.getStringExtra(EXTRA_ID).orEmpty(), intent.getStringExtra(EXTRA_TRACKER).orEmpty())
                    ACTION_PAUSE_ALL -> pauseAllTorrents()
                    ACTION_RESUME_ALL -> resumeAllTorrents()
                    ACTION_UPDATE_SETTINGS -> applySessionPreferences()
                    ACTION_REMOVE -> removeTorrent(intent.getStringExtra(EXTRA_ID).orEmpty(), deleteFiles = false)
                    ACTION_DELETE -> removeTorrent(intent.getStringExtra(EXTRA_ID).orEmpty(), deleteFiles = true)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.e(TAG, "Torrent action failed: ${intent?.action}", error)
                if (intent?.action == ACTION_ADD_MAGNET) {
                    runCatching { recordMagnetFailure(intent.getStringExtra(EXTRA_SOURCE).orEmpty(), error) }
                        .onFailure { Log.e(TAG, "Couldn't persist a visible failed torrent task", it) }
                }
                updateNotification("Torrent error: ${error.message ?: "could not start"}")
            }
            if (monitorJob?.isActive != true) {
                monitorJob = scope.launch { monitorProgress() }
            }
        }
        return START_STICKY
    }

    private suspend fun ensureEngine(recoverExisting: Boolean = true) = engineMutex.withLock {
        val running = sessionManager
        if (running?.isRunning != true) {
        cleanupOrphanedTorrentMetadata()
        val settings = SettingsPack()
            .connectionsLimit(getSharedPreferences(TORRENT_PREFERENCES, MODE_PRIVATE).getInt(PREF_MAX_CONNECTIONS, TORRENT_CONNECTION_LIMIT).coerceIn(50, 1000))
            .maxPeerlistSize(TORRENT_PEER_LIST_LIMIT)
            .maxQueuedDiskBytes(torrentDiskQueueBudgetBytes())
            .alertQueueSize(TORRENT_ALERT_QUEUE_SIZE)
            .activeDownloads(getSharedPreferences(TORRENT_PREFERENCES, MODE_PRIVATE).getInt(PREF_MAX_ACTIVE_DOWNLOADS, TORRENT_ACTIVE_DOWNLOADS).coerceIn(1, 20))
            .activeSeeds(getSharedPreferences(TORRENT_PREFERENCES, MODE_PRIVATE).getInt(PREF_MAX_ACTIVE_SEEDS, TORRENT_ACTIVE_SEEDS).coerceIn(1, 20))
            .activeLimit(
                (getSharedPreferences(TORRENT_PREFERENCES, MODE_PRIVATE).getInt(PREF_MAX_ACTIVE_DOWNLOADS, TORRENT_ACTIVE_DOWNLOADS).coerceIn(1, 20) +
                    getSharedPreferences(TORRENT_PREFERENCES, MODE_PRIVATE).getInt(PREF_MAX_ACTIVE_SEEDS, TORRENT_ACTIVE_SEEDS).coerceIn(1, 20)).coerceAtMost(MAX_MANAGED_TORRENTS),
            )
            .downloadRateLimit(rateLimitBytesPerSecond(PREF_DOWNLOAD_LIMIT))
            .uploadRateLimit(rateLimitBytesPerSecond(PREF_UPLOAD_LIMIT))
        val manager = SessionManager()
        manager.addListener(alertListener)
        val sessionParams = SessionParams(settings)
        sessionParams.getSettings().setMaxMetadataSize(MAX_METADATA_SIZE_BYTES)
        val nativeSettings = sessionParams.getSettings().swig()
        // Keep large torrents within a known memory ceiling and use libtorrent's
        // mmap path for large files, matching the proven settings in Zentorrent.
        runCatching {
            nativeSettings.set_int(
                org.libtorrent4j.swig.settings_pack.int_types.max_piece_count.swigValue(),
                MAX_TORRENT_PIECE_COUNT,
            )
        }
        runCatching {
            nativeSettings.set_int(
                org.libtorrent4j.swig.settings_pack.int_types.mmap_file_size_cutoff.swigValue(),
                MMAP_FILE_SIZE_CUTOFF_BLOCKS,
            )
        }
        // Improve the initial peer-discovery burst. The swarm and network still
        // determine the actual transfer rate.
        runCatching {
            nativeSettings.set_int(
                org.libtorrent4j.swig.settings_pack.int_types.connection_speed.swigValue(),
                INITIAL_CONNECTION_SPEED,
            )
            nativeSettings.set_int(
                org.libtorrent4j.swig.settings_pack.int_types.torrent_connect_boost.swigValue(),
                INITIAL_TORRENT_CONNECT_BOOST,
            )
        }
        manager.start(sessionParams)
        sessionManager = manager
        }
        applySessionPreferences()
        val prefs = getSharedPreferences(TORRENT_PREFERENCES, MODE_PRIVATE)
        if (prefs.getBoolean(PREF_FORCE_PROXY, false) && !validProxyConfigured(prefs)) return@withLock
        val scheduledIds = getSharedPreferences(TORRENT_PREFERENCES, MODE_PRIVATE)
            .getStringSet(PREF_AUTO_PAUSED_IDS, emptySet()).orEmpty()
        if (recoverExisting) {
            taskDao.getAll().filter {
                it.status == TorrentState.DOWNLOADING || it.status == TorrentState.QUEUED ||
                    it.status == TorrentState.METADATA || it.status == TorrentState.SEEDING || it.id in scheduledIds
            }.filter { !handles.containsKey(it.id) && it.id !in pendingAddIds }
                .forEach { startExisting(it, seedWhenComplete = it.status == TorrentState.SEEDING) }
        }
        Unit
    }

    private suspend fun addMagnet(magnet: String) {
        val clean = magnet.trim()
        require(clean.startsWith("magnet:?", true)) { "Enter a valid magnet link." }
        require(taskDao.getAll().none { it.sourceUri == clean }) { "This magnet is already in Downloads." }
        val task = newTask(
            name = magnetDisplayName(clean),
            sourceUri = clean,
            sourceType = SOURCE_MAGNET,
            torrentFilePath = "",
        )
        taskDao.upsert(task)
        try {
            ensureEngine(recoverExisting = false)
            startExisting(task, seedWhenComplete = false)
        } catch (error: Exception) {
            markFailed(task.id, error.message ?: "Torrent engine couldn't start.")
            throw error
        }
    }

    private suspend fun recordMagnetFailure(magnet: String, error: Exception) {
        val clean = magnet.trim()
        if (!clean.startsWith("magnet:", ignoreCase = true)) return
        val existing = runCatching { taskDao.getAll().firstOrNull { it.sourceUri == clean } }.getOrNull()
        if (existing != null) return
        val id = UUID.randomUUID().toString()
        val fallbackDirectory = File(filesDir, "Download/Espium/Torrents/$id").absolutePath
        taskDao.upsert(
            TorrentDownloadEntry(
                id = id,
                name = magnetDisplayName(clean),
                sourceUri = clean,
                sourceType = SOURCE_MAGNET,
                torrentFilePath = "",
                saveDirectory = fallbackDirectory,
                infoHash = "",
                status = TorrentState.FAILED,
                totalBytes = 0L,
                downloadedBytes = 0L,
                uploadedBytes = 0L,
                downloadRate = 0L,
                uploadRate = 0L,
                seeds = 0,
                createdAt = System.currentTimeMillis(),
                errorMessage = error.message ?: "Torrent couldn't start.",
            ),
        )
    }

    private suspend fun addTorrentFile(uri: Uri) {
        val id = UUID.randomUUID().toString()
        val torrentFile = File(filesDir, "torrents/$id.torrent").apply { parentFile?.mkdirs() }
        var taskPersisted = false
        try {
            val input = contentResolver.openInputStream(uri) ?: throw IllegalArgumentException("Could not read this torrent file.")
            input.use { source ->
                torrentFile.outputStream().use { target ->
                    val buffer = ByteArray(32 * 1024)
                    var totalBytes = 0L
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        if (totalBytes + count > MAX_TORRENT_FILE_BYTES) {
                            throw IllegalArgumentException("Torrent file is too large. The maximum supported size is 64 MB.")
                        }
                        target.write(buffer, 0, count)
                        totalBytes += count
                    }
                }
            }
            val info = TorrentInfo(torrentFile)
            require(info.isValid) { "This .torrent file is invalid." }
            val task = newTask(
                id = id,
                name = info.name().ifBlank { torrentFile.nameWithoutExtension },
                sourceUri = uri.toString(),
                sourceType = SOURCE_FILE,
                torrentFilePath = torrentFile.absolutePath,
            )
            taskDao.upsert(task)
            taskPersisted = true
            ensureEngine(recoverExisting = false)
            startExisting(task, seedWhenComplete = false, torrentInfo = info)
        } catch (error: Exception) {
            if (taskPersisted) markFailed(id, error.message ?: "Torrent engine couldn't start.")
            else torrentFile.delete()
            throw error
        }
    }

    private suspend fun newTask(
        id: String = UUID.randomUUID().toString(),
        name: String,
        sourceUri: String,
        sourceType: String,
        torrentFilePath: String,
    ): TorrentDownloadEntry {
        val options = storageOptions(this)
        val selectedRoot = repository.state.first().torrentStorageRoot
        val root = options.firstOrNull { it.directory == selectedRoot }
            ?: options.maxByOrNull { it.availableBytes }
            ?: TorrentStorageOption(File(filesDir, "Download").absolutePath, "Internal storage", 0L)
        val preferredDirectory = File(root.directory, "Espium/Torrents/$id")
        val directory = if (preferredDirectory.mkdirs() || preferredDirectory.isDirectory) {
            preferredDirectory
        } else {
            File(filesDir, "Download/Espium/Torrents/$id").apply {
                check(mkdirs() || isDirectory) { "Couldn't create the Espium/Torrents download folder." }
            }
        }
        val torrentPrefs = getSharedPreferences(TORRENT_PREFERENCES, MODE_PRIVATE)
        return TorrentDownloadEntry(
            id = id,
            name = name,
            sourceUri = sourceUri,
            sourceType = sourceType,
            torrentFilePath = torrentFilePath,
            saveDirectory = directory.absolutePath,
            infoHash = "",
            status = TorrentState.QUEUED,
            totalBytes = 0L,
            downloadedBytes = 0L,
            uploadedBytes = 0L,
            downloadRate = 0L,
            uploadRate = 0L,
            seeds = 0,
            createdAt = System.currentTimeMillis(),
            errorMessage = "",
            sequentialDownload = torrentPrefs.getBoolean(PREF_DEFAULT_SEQUENTIAL, false),
        )
    }

    private suspend fun startExisting(
        original: TorrentDownloadEntry,
        seedWhenComplete: Boolean,
        torrentInfo: TorrentInfo? = null,
    ): Unit = queueMutex.withLock {
        val prefs = getSharedPreferences(TORRENT_PREFERENCES, MODE_PRIVATE)
        require(!prefs.getBoolean(PREF_FORCE_PROXY, false) || validProxyConfigured(prefs)) {
            "Configure a valid proxy before starting torrents while Force Proxy is enabled."
        }
        val manager = sessionManager ?: throw IllegalStateException("Torrent engine is not running")
        val task = original.copy(status = if (seedWhenComplete) TorrentState.SEEDING else TorrentState.QUEUED, errorMessage = "")
        val nativeTorrentLimit = configuredNativeTorrentLimit(prefs)
        if (handles.size + pendingAddIds.size >= nativeTorrentLimit) {
            taskDao.upsert(task.copy(status = TorrentState.QUEUED))
            return@withLock
        }
        taskDao.upsert(task)
        File(task.saveDirectory).mkdirs()
        if (!seedWhenComplete && task.infoHash.isNotBlank()) {
            val resumeFile = File(File(filesDir, "torrent-resume"), "${task.infoHash}.fastresume")
            if (resumeFile.isFile && restoreFromResumeData(manager, task, resumeFile)) return
        }
        if (torrentInfo != null && !seedWhenComplete) {
            val storageError = insufficientSpaceMessage(task.saveDirectory, torrentInfo.totalSize())
            if (storageError != null) {
                taskDao.upsert(task.copy(status = TorrentState.FAILED, totalBytes = torrentInfo.totalSize(), errorMessage = storageError))
                return
            }
        }
        pendingAddIds.add(task.id)
        // STOP_WHEN_READY pauses a torrent as soon as it transitions into
        // payload transfer. Normal downloads must remain active after metadata.
        val flags = when {
            seedWhenComplete -> torrent_flags_t()
            task.sequentialDownload -> TorrentFlags.SEQUENTIAL_DOWNLOAD
            else -> torrent_flags_t()
        }
        try {
            when {
                torrentInfo != null -> manager.download(torrentInfo, File(task.saveDirectory), null, null, null, flags)
                task.sourceType == SOURCE_FILE -> manager.download(TorrentInfo(File(task.torrentFilePath)), File(task.saveDirectory), null, null, null, flags)
                else -> manager.download(task.sourceUri, File(task.saveDirectory), flags)
            }
        } catch (error: Exception) {
            pendingAddIds.remove(task.id)
            markFailed(task.id, error.message ?: "Could not add torrent")
        }
    }

    private fun configuredNativeTorrentLimit(prefs: android.content.SharedPreferences = getSharedPreferences(TORRENT_PREFERENCES, MODE_PRIVATE)): Int =
        (prefs.getInt(PREF_MAX_ACTIVE_DOWNLOADS, TORRENT_ACTIVE_DOWNLOADS).coerceIn(1, 20) +
            prefs.getInt(PREF_MAX_ACTIVE_SEEDS, TORRENT_ACTIVE_SEEDS).coerceIn(1, 20)).coerceAtMost(MAX_MANAGED_TORRENTS)

    private fun torrentDiskQueueBudgetBytes(): Int {
        // libtorrent stops reading peers when this queued-write ceiling is reached.
        // It is a cap, not a preallocation; scale it with the device memory class.
        val activityManager = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memoryClassMb = activityManager?.memoryClass ?: 256
        val megabytes = when {
            activityManager?.isLowRamDevice == true || memoryClassMb < 192 -> 32
            memoryClassMb < 384 -> 64
            else -> 128
        }
        return megabytes * 1024 * 1024
    }

    private suspend fun cleanupOrphanedTorrentMetadata() {
        val tasks = taskDao.getAll()
        val retainedTorrentFiles = tasks.mapNotNull { task ->
            task.torrentFilePath.takeIf(String::isNotBlank)
                ?.let { runCatching { File(it).canonicalPath }.getOrNull() }
        }.toSet()
        File(filesDir, "torrents").listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".torrent", ignoreCase = true) }
            .filterNot { runCatching { it.canonicalPath in retainedTorrentFiles }.getOrDefault(false) }
            .forEach { runCatching { it.delete() } }

        val retainedHashes = tasks.mapNotNull { task ->
            task.infoHash.takeIf { it.matches(Regex("[A-Fa-f0-9]{40,64}")) }
                ?.lowercase(java.util.Locale.ROOT)
        }.toSet()
        val staleTemporaryCutoff = System.currentTimeMillis() - RESUME_TEMP_TTL_MS
        File(filesDir, "torrent-resume").listFiles().orEmpty().filter { it.isFile }.forEach { file ->
            val hash = file.name.substringBefore(".fastresume").lowercase(java.util.Locale.ROOT)
            when {
                file.name.endsWith(".fastresume", true) && hash !in retainedHashes -> runCatching { file.delete() }
                file.name.endsWith(".fastresume.tmp", true) && file.lastModified() < staleTemporaryCutoff -> runCatching { file.delete() }
            }
        }
    }

    private suspend fun startQueuedTorrents() {
        val prefs = getSharedPreferences(TORRENT_PREFERENCES, MODE_PRIVATE)
        var availableSlots = configuredNativeTorrentLimit(prefs) - handles.size - pendingAddIds.size
        if (availableSlots <= 0) return
        val queued = taskDao.getAll().filter {
            it.status == TorrentState.QUEUED && !handles.containsKey(it.id) && it.id !in pendingAddIds
        }
        for (task in queued) {
            if (availableSlots <= 0) break
            val completed = task.downloadedBytes >= task.totalBytes && task.totalBytes > 0L
            startExisting(task, seedWhenComplete = completed)
            availableSlots = configuredNativeTorrentLimit(prefs) - handles.size - pendingAddIds.size
        }
    }

    private suspend fun toggleTorrent(id: String) {
        if (transferPolicyBlocked()) return
        getSharedPreferences(TORRENT_PREFERENCES, MODE_PRIVATE).edit().apply {
            val scheduled = getSharedPreferences(TORRENT_PREFERENCES, MODE_PRIVATE)
                .getStringSet(PREF_AUTO_PAUSED_IDS, emptySet()).orEmpty().toMutableSet()
            scheduled.remove(id)
            putStringSet(PREF_AUTO_PAUSED_IDS, scheduled)
        }.apply()
        handleMutex.withLock {
        if (id.isBlank()) return@withLock
        val task = taskDao.getById(id) ?: return@withLock
        val handle = handles[id]
        if (handle != null && handle.isValid) {
            val isPaused = task.status == TorrentState.PAUSED || task.status == TorrentState.COMPLETED || task.status == TorrentState.FAILED
            if (isPaused) {
                val currentStatus = handle.status()
                val completed = currentStatus.totalWanted() > 0L && currentStatus.totalWantedDone() >= currentStatus.totalWanted()
                if (!completed) {
                    val storageError = insufficientSpaceMessage(
                        task.saveDirectory,
                        (currentStatus.totalWanted() - currentStatus.totalWantedDone()).coerceAtLeast(0L),
                    )
                    if (storageError != null) {
                        taskDao.upsert(task.copy(status = TorrentState.FAILED, errorMessage = storageError))
                        return@withLock
                    }
                }
                storageCheckedIds.add(task.id)
                handle.resume()
                taskDao.upsert(task.copy(status = if (completed) TorrentState.SEEDING else TorrentState.DOWNLOADING, errorMessage = ""))
            } else {
                handle.pause()
                storageCheckedIds.remove(task.id)
                taskDao.upsert(task.copy(status = TorrentState.PAUSED, downloadRate = 0L, uploadRate = 0L))
            }
        } else if (task.status == TorrentState.PAUSED || task.status == TorrentState.COMPLETED || task.status == TorrentState.FAILED) {
            startExisting(task.copy(status = if (task.downloadedBytes >= task.totalBytes && task.totalBytes > 0L) TorrentState.SEEDING else TorrentState.DOWNLOADING), seedWhenComplete = task.downloadedBytes >= task.totalBytes && task.totalBytes > 0L)
        } else if (task.status == TorrentState.QUEUED) {
            taskDao.upsert(task.copy(status = TorrentState.PAUSED, downloadRate = 0L, uploadRate = 0L))
        }
        }
    }

    private suspend fun setFilePriority(id: String, index: Int, value: String) {
        if (id.isBlank() || index < 0) return
        val task = taskDao.getById(id) ?: return
        val priority = when (value) {
            "IGNORE" -> Priority.IGNORE
            "LOW" -> Priority.LOW
            "HIGH" -> Priority.TOP_PRIORITY
            else -> Priority.DEFAULT
        }
        val files = runCatching { JSONArray(task.filesJson) }.getOrDefault(JSONArray())
        for (filePosition in 0 until files.length()) {
            val file = files.optJSONObject(filePosition) ?: continue
            if (file.optInt("index", -1) == index) file.put("priority", priority.name)
        }
        taskDao.upsert(task.copy(filesJson = files.toString()))
        val handle = handles[id] ?: return
        if (handle.isValid && handle.status().hasMetadata()) {
            runCatching { handle.filePriority(index, priority); updateTorrentDetails(id) }
                .onFailure { Log.w(TAG, "Could not change file priority for $id", it) }
        }
    }

    private suspend fun setSequentialDownload(id: String, enabled: Boolean) {
        val task = taskDao.getById(id) ?: return
        taskDao.upsert(task.copy(sequentialDownload = enabled))
        val handle = handles[id] ?: return
        if (!handle.isValid) return
        runCatching {
            if (enabled) handle.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
            else handle.unsetFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
        }.onFailure { Log.w(TAG, "Could not set sequential mode for $id", it) }
    }

    private suspend fun setTorrentSpeedLimits(id: String, downloadKbps: Int, uploadKbps: Int) {
        val task = taskDao.getById(id) ?: return
        val safeDownload = downloadKbps.coerceAtLeast(0)
        val safeUpload = uploadKbps.coerceAtLeast(0)
        taskDao.upsert(task.copy(downloadLimitKbps = safeDownload, uploadLimitKbps = safeUpload))
        val handle = handles[id] ?: return
        if (!handle.isValid) return
        val download = safeDownload.toLong().times(1024L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val upload = safeUpload.toLong().times(1024L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        runCatching {
            handle.downloadLimit = download
            handle.uploadLimit = upload
        }.onFailure { Log.w(TAG, "Could not set per-torrent speed limit for $id", it) }
    }

    private suspend fun addTracker(id: String, rawUrl: String) {
        val url = rawUrl.trim()
        if (url.isBlank() || !url.startsWith("http://", true) && !url.startsWith("https://", true) && !url.startsWith("udp://", true)) return
        val task = taskDao.getById(id) ?: return
        val trackers = runCatching { JSONArray(task.trackersJson) }.getOrDefault(JSONArray())
        val updated = JSONArray()
        for (index in 0 until trackers.length()) {
            val item = trackers.opt(index)
            if (item is JSONObject && item.optBoolean("managedEmpty")) continue
            val existingUrl = if (item is JSONObject) item.optString("url") else item?.toString().orEmpty()
            if (!existingUrl.equals(url, true)) updated.put(item)
        }
        updated.put(JSONObject().put("url", url).put("tier", 0).put("verified", false))
        taskDao.upsert(task.copy(trackersJson = updated.toString()))
        val handle = handles[id] ?: return
        if (handle.isValid) runCatching {
            handle.addTracker(AnnounceEntry(url))
            handle.forceReannounce()
            updateTorrentDetails(id)
        }.onFailure { Log.w(TAG, "Could not add tracker to $id", it) }
    }

    private suspend fun removeTracker(id: String, url: String) {
        val task = taskDao.getById(id) ?: return
        val trackers = runCatching { JSONArray(task.trackersJson) }.getOrDefault(JSONArray())
        val updated = JSONArray()
        for (index in 0 until trackers.length()) {
            val item = trackers.opt(index)
            if (item is JSONObject && item.optBoolean("managedEmpty")) continue
            val existingUrl = if (item is JSONObject) item.optString("url") else item?.toString().orEmpty()
            if (!existingUrl.equals(url, true)) updated.put(item)
        }
        if (updated.length() == 0) updated.put(JSONObject().put("managedEmpty", true))
        taskDao.upsert(task.copy(trackersJson = updated.toString()))
        val handle = handles[id] ?: return
        if (handle.isValid) runCatching {
            handle.replaceTrackers(handle.trackers().filterNot { it.url().equals(url, ignoreCase = true) })
            updateTorrentDetails(id)
        }.onFailure { Log.w(TAG, "Could not remove tracker from $id", it) }
    }

    private suspend fun renameTorrentFile(id: String, index: Int, requestedName: String) {
        val task = taskDao.getById(id) ?: return
        val handle = handles[id]
        val name = requestedName.trim().replace('/', '_').replace('\\', '_').take(180)
        if (index < 0 || name.isBlank() || name == "." || name == "..") return
        val currentPath = if (handle?.isValid == true) handle.torrentFile()?.files()?.filePath(index) else null
        val files = runCatching { JSONArray(task.filesJson) }.getOrDefault(JSONArray())
        val jsonRow = (0 until files.length()).mapNotNull { files.optJSONObject(it) }.firstOrNull { it.optInt("index", -1) == index }
        val oldPath = currentPath ?: jsonRow?.optString("path")?.takeIf(String::isNotBlank) ?: return
        val parent = oldPath.substringBeforeLast('/', "")
        val newPath = if (parent.isBlank()) name else "$parent/$name"
        jsonRow?.put("path", newPath)
        taskDao.upsert(task.copy(filesJson = files.toString()))
        if (handle?.isValid == true) runCatching { handle.swig().rename_file(index, newPath); updateTorrentDetails(id) }
            .onFailure { Log.w(TAG, "Could not rename torrent file $index in $id", it) }
    }

    private suspend fun pauseAllTorrents() {
        val prefs = getSharedPreferences(TORRENT_PREFERENCES, MODE_PRIVATE)
        prefs.edit().putStringSet(PREF_AUTO_PAUSED_IDS, emptySet()).apply()
        taskDao.getAll().filter { it.status in setOf(TorrentState.DOWNLOADING, TorrentState.METADATA, TorrentState.SEEDING, TorrentState.QUEUED) }.forEach { task ->
            handles[task.id]?.takeIf { it.isValid }?.pause()
            taskDao.upsert(task.copy(status = TorrentState.PAUSED, downloadRate = 0L, uploadRate = 0L))
        }
    }

    private suspend fun resumeAllTorrents() {
        if (transferPolicyBlocked()) return
        val tasks = taskDao.getAll().filter { it.status == TorrentState.PAUSED }
        for (task in tasks) {
            val handle = handles[task.id]
            if (handle?.isValid == true) {
                val status = handle.status()
                val completed = status.totalWanted() > 0L && status.totalWantedDone() >= status.totalWanted()
                if (!completed) {
                    val error = insufficientSpaceMessage(task.saveDirectory, (status.totalWanted() - status.totalWantedDone()).coerceAtLeast(0L))
                    if (error != null) {
                        taskDao.upsert(task.copy(status = TorrentState.FAILED, errorMessage = error))
                        continue
                    }
                }
                handle.resume()
                taskDao.upsert(task.copy(status = if (completed) TorrentState.SEEDING else TorrentState.DOWNLOADING, errorMessage = ""))
            } else {
                val completed = task.downloadedBytes >= task.totalBytes && task.totalBytes > 0L
                startExisting(task, seedWhenComplete = completed)
            }
        }
    }

    private fun rateLimitBytesPerSecond(key: String): Int {
        val kbps = getSharedPreferences(TORRENT_PREFERENCES, MODE_PRIVATE).getInt(key, 0)
        return (kbps.toLong().coerceAtLeast(0L) * 1024L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun applySessionPreferences(scheduler: SchedulerPolicy = evaluateScheduler()) {
        val manager = sessionManager ?: return
        if (!manager.isRunning) return
        val prefs = getSharedPreferences(TORRENT_PREFERENCES, MODE_PRIVATE)
        val maxConnections = prefs.getInt(PREF_MAX_CONNECTIONS, TORRENT_CONNECTION_LIMIT).coerceIn(50, 1000)
        val listenPort = prefs.getInt(PREF_LISTEN_PORT, 6881).coerceIn(1024, 65535)
        val proxyType = prefs.getString(PREF_PROXY_TYPE, "None") ?: "None"
        val proxyHost = prefs.getString(PREF_PROXY_HOST, "")?.trim().orEmpty()
        val proxyPort = prefs.getInt(PREF_PROXY_PORT, 1080).coerceIn(1, 65535)
        val proxyUser = prefs.getString(PREF_PROXY_USERNAME, "")?.trim().orEmpty()
        val proxyPassword = TorrentProxyCredentialStore.decrypt(prefs.getString(PREF_PROXY_PASSWORD, "") ?: "")
        val forceProxy = prefs.getBoolean(PREF_FORCE_PROXY, false)
        val validProxy = proxyType != "None" && proxyHost.isNotBlank() && proxyPort in 1..65535 && (proxyUser.isBlank() || proxyPassword.isNotBlank())
        val useProxy = validProxy
        val useAlternateSpeed = scheduler.useAlternateSpeed
        val settingsKey = listOf(
            prefs.getInt(PREF_DOWNLOAD_LIMIT, 0), prefs.getInt(PREF_UPLOAD_LIMIT, 0), useAlternateSpeed,
            prefs.getInt(PREF_ALT_DOWNLOAD_LIMIT, 1024), prefs.getInt(PREF_ALT_UPLOAD_LIMIT, 256),
            maxConnections, listenPort, proxyType, proxyHost, proxyPort, proxyUser, prefs.getString(PREF_PROXY_PASSWORD, ""),
            forceProxy, prefs.getBoolean(PREF_PROXY_PEERS, true), prefs.getBoolean(PREF_PROXY_TRACKERS, true),
            prefs.getBoolean(PREF_PROXY_HOSTNAMES, true), prefs.getBoolean(PREF_UPNP, true),
            prefs.getBoolean(PREF_LSD, true), prefs.getBoolean(PREF_ANONYMOUS_MODE, false),
            prefs.getString(PREF_ENCRYPTION, "Prefer"), prefs.getBoolean(PREF_DHT, true), prefs.getBoolean(PREF_PEX, true),
            prefs.getInt(PREF_MAX_ACTIVE_DOWNLOADS, TORRENT_ACTIVE_DOWNLOADS), prefs.getInt(PREF_MAX_ACTIVE_SEEDS, TORRENT_ACTIVE_SEEDS),
            scheduler.shouldPause,
        ).joinToString("|")
        if (settingsKey == lastAppliedSettingsKey) return
        lastAppliedSettingsKey = settingsKey
        val downloadRate = if (useAlternateSpeed) rateLimitBytesPerSecond(PREF_ALT_DOWNLOAD_LIMIT) else rateLimitBytesPerSecond(PREF_DOWNLOAD_LIMIT)
        val uploadRate = if (useAlternateSpeed) rateLimitBytesPerSecond(PREF_ALT_UPLOAD_LIMIT) else rateLimitBytesPerSecond(PREF_UPLOAD_LIMIT)
        val settings = SettingsPack()
            .downloadRateLimit(downloadRate)
            .uploadRateLimit(uploadRate)
            .connectionsLimit(maxConnections)
            .activeDownloads(prefs.getInt(PREF_MAX_ACTIVE_DOWNLOADS, TORRENT_ACTIVE_DOWNLOADS).coerceIn(1, 20))
            .activeSeeds(prefs.getInt(PREF_MAX_ACTIVE_SEEDS, TORRENT_ACTIVE_SEEDS).coerceIn(1, 20))
            .activeLimit(
                (prefs.getInt(PREF_MAX_ACTIVE_DOWNLOADS, TORRENT_ACTIVE_DOWNLOADS).coerceIn(1, 20) +
                    prefs.getInt(PREF_MAX_ACTIVE_SEEDS, TORRENT_ACTIVE_SEEDS).coerceIn(1, 20)).coerceAtMost(MAX_MANAGED_TORRENTS),
            )
            .listenInterfaces(if (forceProxy) "127.0.0.1:$listenPort" else "0.0.0.0:$listenPort,[::]:$listenPort")
        val native = settings.swig()
        runCatching { native.set_bool(org.libtorrent4j.swig.settings_pack.bool_types.enable_upnp.swigValue(), prefs.getBoolean(PREF_UPNP, true) && !forceProxy) }
        runCatching { native.set_bool(org.libtorrent4j.swig.settings_pack.bool_types.enable_natpmp.swigValue(), prefs.getBoolean(PREF_UPNP, true) && !forceProxy) }
        runCatching { native.set_bool(org.libtorrent4j.swig.settings_pack.bool_types.enable_lsd.swigValue(), prefs.getBoolean(PREF_LSD, true) && !forceProxy) }
        runCatching { native.set_bool(org.libtorrent4j.swig.settings_pack.bool_types.anonymous_mode.swigValue(), prefs.getBoolean(PREF_ANONYMOUS_MODE, false)) }
        runCatching { native.set_str(org.libtorrent4j.swig.settings_pack.string_types.outgoing_interfaces.swigValue(), "") }
        if (useProxy) {
            val hasAuth = proxyUser.isNotBlank()
            val proxyId = when (proxyType.uppercase()) {
                "HTTP" -> if (hasAuth) 5 else 4
                "SOCKS4" -> 1
                "SOCKS5" -> if (hasAuth) 3 else 2
                else -> 0
            }
            runCatching { native.set_int(org.libtorrent4j.swig.settings_pack.int_types.proxy_type.swigValue(), proxyId) }
            runCatching { native.set_str(org.libtorrent4j.swig.settings_pack.string_types.proxy_hostname.swigValue(), proxyHost) }
            runCatching { native.set_int(org.libtorrent4j.swig.settings_pack.int_types.proxy_port.swigValue(), proxyPort) }
            runCatching { native.set_str(org.libtorrent4j.swig.settings_pack.string_types.proxy_username.swigValue(), proxyUser) }
            runCatching { native.set_str(org.libtorrent4j.swig.settings_pack.string_types.proxy_password.swigValue(), proxyPassword) }
            runCatching { native.set_bool(org.libtorrent4j.swig.settings_pack.bool_types.proxy_peer_connections.swigValue(), forceProxy || prefs.getBoolean(PREF_PROXY_PEERS, true)) }
            runCatching { native.set_bool(org.libtorrent4j.swig.settings_pack.bool_types.proxy_tracker_connections.swigValue(), forceProxy || prefs.getBoolean(PREF_PROXY_TRACKERS, true)) }
            runCatching { native.set_bool(org.libtorrent4j.swig.settings_pack.bool_types.proxy_hostnames.swigValue(), forceProxy || prefs.getBoolean(PREF_PROXY_HOSTNAMES, true)) }
        } else {
            runCatching { native.set_int(org.libtorrent4j.swig.settings_pack.int_types.proxy_type.swigValue(), 0) }
        }
        val encryption = when ((prefs.getString(PREF_ENCRYPTION, "Prefer") ?: "Prefer").lowercase()) {
            "require" -> org.libtorrent4j.swig.settings_pack.enc_policy.pe_forced.swigValue()
            "disable" -> org.libtorrent4j.swig.settings_pack.enc_policy.pe_disabled.swigValue()
            else -> org.libtorrent4j.swig.settings_pack.enc_policy.pe_enabled.swigValue()
        }
        runCatching { native.set_int(org.libtorrent4j.swig.settings_pack.int_types.out_enc_policy.swigValue(), encryption) }
        runCatching { native.set_int(org.libtorrent4j.swig.settings_pack.int_types.in_enc_policy.swigValue(), encryption) }
        runCatching {
            val torrentHandles = manager.swig().get_torrents()
            for (index in 0 until torrentHandles.size) {
                val handle = TorrentHandle(torrentHandles.get(index))
                if (!handle.isValid) continue
                if (prefs.getBoolean(PREF_PEX, true)) handle.unsetFlags(TorrentFlags.DISABLE_PEX)
                else handle.setFlags(TorrentFlags.DISABLE_PEX)
            }
        }
        runCatching {
            if (prefs.getBoolean(PREF_DHT, true) && !forceProxy) manager.startDht() else manager.stopDht()
        }
        runCatching { manager.applySettings(settings) }
            .onFailure { lastAppliedSettingsKey = ""; Log.w(TAG, "Could not apply torrent engine settings", it) }
        if (forceProxy && !validProxy) {
            handles.values.forEach { handle -> if (handle.isValid) runCatching { handle.pause() } }
        }
    }

    private data class SchedulerPolicy(
        val enabled: Boolean = false,
        val inWindow: Boolean = false,
        val shouldPause: Boolean = false,
        val useAlternateSpeed: Boolean = false,
        val shouldResumeAll: Boolean = false,
        val blockedByBattery: Boolean = false,
        val chargingRequired: Boolean = false,
    )

    private fun evaluateScheduler(): SchedulerPolicy {
        val prefs = getSharedPreferences(TORRENT_PREFERENCES, MODE_PRIVATE)
        if (!prefs.getBoolean(PREF_SCHEDULE_ENABLED, false)) return SchedulerPolicy()
        val now = java.util.Calendar.getInstance()
        val minuteOfDay = now.get(java.util.Calendar.HOUR_OF_DAY) * 60 + now.get(java.util.Calendar.MINUTE)
        val start = prefs.getInt(PREF_SCHEDULE_START_MINUTE, 120).coerceIn(0, 1439)
        val end = prefs.getInt(PREF_SCHEDULE_END_MINUTE, 420).coerceIn(0, 1439)
        val inTime = when {
            start == end -> true
            start < end -> minuteOfDay in start..end
            else -> minuteOfDay >= start || minuteOfDay <= end
        }
        val mode = prefs.getString(PREF_SCHEDULE_DAYS, "Everyday") ?: "Everyday"
        val day = now.get(java.util.Calendar.DAY_OF_WEEK)
        val isWeekend = day == java.util.Calendar.SATURDAY || day == java.util.Calendar.SUNDAY
        val dayMatches = when (mode) {
            "Weekdays" -> !isWeekend
            "Weekends" -> isWeekend
            else -> true
        }
        val inWindow = dayMatches && inTime
        val batteryIntent = registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) ?: 100
        val scale = batteryIntent?.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1) ?: 100
        val batteryPct = if (scale > 0) level * 100 / scale else 100
        val status = batteryIntent?.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == android.os.BatteryManager.BATTERY_STATUS_CHARGING || status == android.os.BatteryManager.BATTERY_STATUS_FULL
        val lowBattery = batteryPct < prefs.getInt(PREF_BATTERY_PAUSE_LEVEL, 20).coerceIn(0, 100)
        val chargingOnly = prefs.getBoolean(PREF_SCHEDULE_CHARGING_ONLY, false) && !charging
        val action = prefs.getString(PREF_SCHEDULE_ACTION, "Alternative Speeds") ?: "Alternative Speeds"
        return SchedulerPolicy(
            enabled = true,
            inWindow = inWindow,
            shouldPause = lowBattery || chargingOnly || (inWindow && action == "Pause All"),
            useAlternateSpeed = inWindow && action == "Alternative Speeds",
            shouldResumeAll = inWindow && action == "Resume All" && !lowBattery && !chargingOnly,
            blockedByBattery = lowBattery,
            chargingRequired = chargingOnly,
        )
    }

    private fun validProxyConfigured(prefs: android.content.SharedPreferences): Boolean {
        val type = prefs.getString(PREF_PROXY_TYPE, "None") ?: "None"
        val host = prefs.getString(PREF_PROXY_HOST, "")?.trim().orEmpty()
        val port = prefs.getInt(PREF_PROXY_PORT, 1080)
        val username = prefs.getString(PREF_PROXY_USERNAME, "")?.trim().orEmpty()
        val password = TorrentProxyCredentialStore.decrypt(prefs.getString(PREF_PROXY_PASSWORD, "") ?: "")
        return type != "None" && host.isNotBlank() && port in 1..65535 && (username.isBlank() || password.isNotBlank())
    }

    private fun transferPolicyBlocked(): Boolean {
        val prefs = getSharedPreferences(TORRENT_PREFERENCES, MODE_PRIVATE)
        return (prefs.getBoolean(PREF_FORCE_PROXY, false) && !validProxyConfigured(prefs)) ||
            (prefs.getBoolean(PREF_WIFI_ONLY, true) && !isOnUnmeteredNetwork()) || evaluateScheduler().shouldPause
    }

    private fun updateEngineDiagnostics() {
        val manager = sessionManager ?: return
        if (!manager.isRunning) return
        val prefs = getSharedPreferences(TORRENT_PREFERENCES, MODE_PRIVATE)
        val all = runCatching { manager.swig().get_torrents() }.getOrNull()
        var peers = 0
        var downloadRate = 0L
        var uploadRate = 0L
        if (all != null) for (index in 0 until all.size) {
            val handle = runCatching { TorrentHandle(all.get(index)) }.getOrNull() ?: continue
            if (!handle.isValid) continue
            runCatching {
                val status = handle.status()
                peers += status.numPeers().coerceAtLeast(0)
                downloadRate += status.downloadPayloadRate().toLong().coerceAtLeast(0L)
                uploadRate += status.uploadPayloadRate().toLong().coerceAtLeast(0L)
            }
        }
        val endpoints = runCatching { manager.listenEndpoints() }.getOrDefault(emptyList())
        val json = JSONObject()
            .put("available", true)
            .put("connectedPeers", peers)
            .put("dhtNodes", runCatching { manager.dhtNodes() }.getOrDefault(0L))
            .put("downloadRate", downloadRate)
            .put("uploadRate", uploadRate)
            .put("maxConnections", runCatching { manager.settings().connectionsLimit() }.getOrDefault(prefs.getInt(PREF_MAX_CONNECTIONS, TORRENT_CONNECTION_LIMIT)))
            .put("listenPort", prefs.getInt(PREF_LISTEN_PORT, 6881))
            .put("dhtEnabled", manager.isDhtRunning())
            .put("routerFirewalled", manager.isFirewalled())
            .put("endpoints", JSONArray(endpoints))
            .put("globalDownloadLimit", prefs.getInt(PREF_DOWNLOAD_LIMIT, 0))
            .put("globalUploadLimit", prefs.getInt(PREF_UPLOAD_LIMIT, 0))
        prefs.edit().putString(PREF_ENGINE_DIAGNOSTICS, json.toString()).apply()
    }

    private suspend fun updateTorrentDetails(id: String) = handleMutex.withLock {
        val task = taskDao.getById(id) ?: return@withLock
        val handle = handles[id] ?: return@withLock
        if (!handle.isValid) return@withLock
        val status = handle.status()
        val info = if (status.hasMetadata()) handle.torrentFile() else null
        val files = JSONArray()
        if (info != null) {
            val storage = info.files()
            val totalFileCount = storage.numFiles()
            val displayedFileCount = minOf(totalFileCount, MAX_TORRENT_DETAIL_FILES)
            val previousFiles = runCatching { JSONArray(task.filesJson) }.getOrDefault(JSONArray())
            // fileProgress() allocates an array for every file in the torrent. Skip
            // that large allocation for huge multi-file torrents and keep the UI
            // snapshot bounded instead of building an unbounded JSON record.
            val progress = if (totalFileCount <= MAX_TORRENT_DETAIL_FILES) {
                runCatching { handle.fileProgress() }.getOrDefault(LongArray(displayedFileCount))
            } else LongArray(0)
            for (index in 0 until displayedFileCount) {
                files.put(JSONObject()
                    .put("index", index)
                    .put("path", storage.filePath(index))
                    .put("size", storage.fileSize(index))
                    .put("done", progress.getOrElse(index) { 0L })
                    .put("priority", handle.filePriority(index).name))
            }
            if (totalFileCount > displayedFileCount) {
                files.put(JSONObject()
                    .put("truncated", true)
                    .put("shown", displayedFileCount)
                    .put("total", totalFileCount))
                // Keep previously saved non-default priorities and renamed paths
                // for files beyond the visible preview so a refresh doesn't erase
                // user choices when their task is restored later.
                for (position in 0 until previousFiles.length()) {
                    val previous = previousFiles.optJSONObject(position) ?: continue
                    if (previous.optBoolean("truncated")) continue
                    val index = previous.optInt("index", -1)
                    if (index < displayedFileCount || index >= totalFileCount) continue
                    val priority = runCatching { handle.filePriority(index).name }.getOrDefault("DEFAULT")
                    val currentPath = runCatching { storage.filePath(index) }.getOrDefault("")
                    val savedPath = previous.optString("path")
                    if (priority != "DEFAULT" || (savedPath.isNotBlank() && savedPath != currentPath)) {
                        files.put(JSONObject()
                            .put("index", index)
                            .put("path", savedPath.ifBlank { currentPath })
                            .put("size", storage.fileSize(index))
                            .put("done", 0L)
                            .put("priority", priority)
                            .put("override", true))
                    }
                }
            }
        }
        // Keep tracker and peer diagnostics available while a magnet is still
        // fetching metadata, so a stalled peer search can be diagnosed.
        val trackers = JSONArray()
        handle.trackers().forEach { tracker ->
            trackers.put(JSONObject().put("url", tracker.url()).put("tier", tracker.tier()).put("verified", tracker.isVerified()))
        }
        // Keep an explicitly empty tracker list distinguishable from "not edited".
        // This lets a user remove every tracker and retain that choice across restart.
        val trackersJson = if (trackers.length() == 0 && runCatching {
                val previous = JSONArray(task.trackersJson)
                previous.length() == 1 && previous.optJSONObject(0)?.optBoolean("managedEmpty") == true
            }.getOrDefault(false)
        ) {
            JSONArray().put(JSONObject().put("managedEmpty", true)).toString()
        } else {
            trackers.toString()
        }
        val peers = JSONArray()
        handle.peerInfo().take(MAX_TORRENT_DETAIL_PEERS).forEach { peer ->
            peers.put(JSONObject()
                .put("ip", peer.ip())
                .put("client", runCatching { peer.client() }.getOrDefault("").ifBlank { "Unknown" })
                .put("progress", peer.progress().toDouble())
                .put("downloadRate", peer.downSpeed())
                .put("uploadRate", peer.upSpeed()))
        }
        taskDao.upsert(task.copy(
            peers = status.numPeers(),
            filesJson = files.toString(),
            trackersJson = trackersJson,
            peersJson = peers.toString(),
            downloadLimitKbps = (handle.downloadLimit / 1024).coerceAtLeast(0),
            uploadLimitKbps = (handle.uploadLimit / 1024).coerceAtLeast(0),
            sequentialDownload = runCatching { status.flags().and_(TorrentFlags.SEQUENTIAL_DOWNLOAD).non_zero() }.getOrDefault(false),
        ))
    }

    private suspend fun removeTorrent(id: String, deleteFiles: Boolean) {
        val task = taskDao.getById(id) ?: return
        handleMutex.withLock {
            handles.remove(id)?.let { handle -> if (handle.isValid) sessionManager?.remove(handle) }
        }
        taskDao.deleteById(id)
        cleanupAppOwnedTorrentMetadata(task)
        if (deleteFiles) {
            File(task.saveDirectory).deleteRecursively()
        }
    }

    private fun cleanupAppOwnedTorrentMetadata(task: TorrentDownloadEntry) {
        runCatching {
            val torrentDirectory = File(filesDir, "torrents").canonicalFile
            val torrentFile = task.torrentFilePath.takeIf { it.isNotBlank() }?.let(::File)?.canonicalFile
            if (torrentFile?.parentFile == torrentDirectory && torrentFile.name == "${task.id}.torrent") {
                torrentFile.delete()
            }
        }
        runCatching {
            if (!task.infoHash.matches(Regex("[A-Fa-f0-9]{40,64}"))) return@runCatching
            val resumeDirectory = File(filesDir, "torrent-resume").canonicalFile
            val resumeFile = File(resumeDirectory, "${task.infoHash}.fastresume").canonicalFile
            if (resumeFile.parentFile == resumeDirectory) resumeFile.delete()
        }
    }

    private suspend fun monitorProgress() {
        try {
            var lastDetailsRefreshAt = 0L
            while (scope.coroutineContext[kotlinx.coroutines.Job]?.isActive == true && !isStopping) {
                val tasks = taskDao.getAll()
                val prefs = getSharedPreferences(TORRENT_PREFERENCES, MODE_PRIVATE)
                val scheduler = evaluateScheduler()
                applySessionPreferences(scheduler)
                val wifiOnly = prefs.getBoolean(PREF_WIFI_ONLY, true)
                val networkHold = wifiOnly && !isOnUnmeteredNetwork()
                val proxyConfigured = validProxyConfigured(prefs)
                val forceProxyHold = prefs.getBoolean(PREF_FORCE_PROXY, false) && !proxyConfigured
                val shouldHold = networkHold || scheduler.shouldPause || forceProxyHold
                if (!shouldHold) startQueuedTorrents()
                val autoPaused = prefs.getStringSet(PREF_AUTO_PAUSED_IDS, emptySet())?.toMutableSet() ?: mutableSetOf()
                if (shouldHold) {
                    tasks.filter { it.status in setOf(TorrentState.DOWNLOADING, TorrentState.SEEDING, TorrentState.METADATA, TorrentState.QUEUED) }.forEach { task ->
                        handles[task.id]?.takeIf { it.isValid }?.let { handle ->
                            handle.pause()
                            autoPaused.add(task.id)
                            taskDao.upsert(task.copy(status = TorrentState.PAUSED, downloadRate = 0L, uploadRate = 0L))
                        }
                    }
                } else if (autoPaused.isNotEmpty()) {
                    autoPaused.toList().forEach { id ->
                        val task = taskDao.getById(id)
                        val handle = handles[id]
                        if (task != null && handle?.isValid == true && task.status == TorrentState.PAUSED) {
                            handle.resume()
                            taskDao.upsert(task.copy(status = if (task.downloadedBytes >= task.totalBytes && task.totalBytes > 0) TorrentState.SEEDING else TorrentState.DOWNLOADING))
                        }
                        autoPaused.remove(id)
                    }
                }
                prefs.edit().putStringSet(PREF_AUTO_PAUSED_IDS, autoPaused).apply()
                if (scheduler.shouldResumeAll && !shouldHold && !prefs.getBoolean(PREF_SCHEDULE_RESUME_DONE, false)) {
                    resumeAllTorrents()
                    prefs.edit().putBoolean(PREF_SCHEDULE_RESUME_DONE, true).apply()
                } else if (!scheduler.inWindow || !scheduler.enabled || !scheduler.shouldResumeAll) {
                    prefs.edit().putBoolean(PREF_SCHEDULE_RESUME_DONE, false).apply()
                }
                val seedRatio = prefs.getString(PREF_SEED_RATIO, "0")?.toDoubleOrNull()?.takeIf { it > 0.0 }
                if (System.currentTimeMillis() - lastResumeCheckpointAt >= RESUME_CHECKPOINT_INTERVAL_MS) {
                    checkpointResumeData()
                    lastResumeCheckpointAt = System.currentTimeMillis()
                }
                var activeName: String? = null
                for (task in tasks) {
                    if (!handles.containsKey(task.id)) continue
                    val currentActiveName = handleMutex.withLock {
                        val handle = handles[task.id] ?: return@withLock null
                        if (!handle.isValid) return@withLock null
                        val status = handle.status()
                        if (
                            status.hasMetadata() && task.status !in setOf(TorrentState.PAUSED, TorrentState.FAILED, TorrentState.COMPLETED) &&
                            status.state() != org.libtorrent4j.TorrentStatus.State.CHECKING_FILES &&
                            status.state() != org.libtorrent4j.TorrentStatus.State.CHECKING_RESUME_DATA &&
                            storageCheckedIds.add(task.id)
                        ) {
                            val requiredBytes = (status.totalWanted() - status.totalWantedDone()).coerceAtLeast(0L)
                            val storageError = insufficientSpaceMessage(task.saveDirectory, requiredBytes)
                            if (storageError != null) {
                                handle.pause()
                                handles.remove(task.id, handle)
                                storageCheckedIds.remove(task.id)
                                sessionManager?.remove(handle)
                                taskDao.upsert(task.copy(
                                    name = status.name().ifBlank { task.name },
                                    infoHash = handle.infoHash().toHex(),
                                    totalBytes = status.total(),
                                    downloadedBytes = status.totalDone(),
                                    status = TorrentState.FAILED,
                                    errorMessage = storageError,
                                ))
                                return@withLock null
                            }
                        }
                        val complete = status.isFinished() || (status.total() > 0L && status.totalWantedDone() >= status.totalWanted())
                        val reachedSeedRatio = complete && seedRatio != null && status.totalDone() > 0L &&
                            status.totalUpload().toDouble() / status.totalDone().toDouble() >= seedRatio
                        val enginePaused = runCatching {
                            status.flags().and_(TorrentFlags.PAUSED).non_zero()
                        }.getOrDefault(false)
                        val state = when {
                            task.id in autoPaused || (task.status == TorrentState.PAUSED && enginePaused) -> TorrentState.PAUSED
                            reachedSeedRatio -> TorrentState.COMPLETED
                            task.status == TorrentState.SEEDING -> TorrentState.SEEDING
                            complete -> TorrentState.COMPLETED
                            status.hasMetadata() -> TorrentState.DOWNLOADING
                            else -> TorrentState.METADATA
                        }
                        val wasAlreadyCompleted = task.status == TorrentState.COMPLETED || task.status == TorrentState.SEEDING
                        val updated = task.copy(
                            name = status.name().ifBlank { task.name },
                            infoHash = handle.infoHash().toHex(),
                            status = state,
                            totalBytes = status.total(),
                            downloadedBytes = status.totalDone(),
                            uploadedBytes = status.totalUpload(),
                            downloadRate = status.downloadRate().toLong(),
                            uploadRate = status.uploadRate().toLong(),
                            seeds = status.numSeeds(),
                            errorMessage = "",
                        )
                        if (updated != task) taskDao.upsert(updated)
                        if (complete && !wasAlreadyCompleted) {
                            scanCompletedFiles(updated.saveDirectory)
                        }
                        if (complete && state == TorrentState.COMPLETED) {
                            handle.pause()
                            handles.remove(task.id, handle)
                            storageCheckedIds.remove(task.id)
                            sessionManager?.remove(handle)
                        }
                        if (state == TorrentState.DOWNLOADING || state == TorrentState.SEEDING || state == TorrentState.METADATA) updated.name else null
                    }
                    if (currentActiveName != null) activeName = currentActiveName
                }
                if (System.currentTimeMillis() - lastDetailsRefreshAt >= DETAILS_REFRESH_MS) {
                    handles.keys.toList().forEach { updateTorrentDetails(it) }
                    updateEngineDiagnostics()
                    lastDetailsRefreshAt = System.currentTimeMillis()
                }
                updateTransferWakeLock(tasks.any { it.id !in autoPaused && it.status in setOf(TorrentState.DOWNLOADING, TorrentState.METADATA, TorrentState.SEEDING) })
                if (activeName == null) {
                    val waitingForPolicy = (scheduler.enabled || wifiOnly || prefs.getBoolean(PREF_FORCE_PROXY, false)) && autoPaused.isNotEmpty()
                    val stillStarting = waitingForPolicy || tasks.any {
                        it.status == TorrentState.QUEUED || it.status == TorrentState.METADATA ||
                            it.status == TorrentState.DOWNLOADING || it.status == TorrentState.SEEDING
                    }
                    if (!stillStarting) {
                        stopEngineAndService()
                        return
                    }
                }
                updateNotification(activeName ?: "Waiting for peers")
                delay(PROGRESS_REFRESH_MS)
            }
        } finally {
            updateTransferWakeLock(false)
        }
    }

    private fun isOnUnmeteredNetwork(): Boolean {
        val connectivity = getSystemService(ConnectivityManager::class.java) ?: return false
        val network = connectivity.activeNetwork ?: return false
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun updateTransferWakeLock(shouldHold: Boolean) {
        if (shouldHold) {
            val lock = transferWakeLock ?: getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:TorrentTransfer")
                .also { transferWakeLock = it }
            if (!lock.isHeld) runCatching { lock.acquire(TRANSFER_WAKE_LOCK_TIMEOUT_MS) }
        } else {
            transferWakeLock?.let { lock -> if (lock.isHeld) runCatching { lock.release() } }
        }
    }

    private fun restoreFromResumeData(manager: SessionManager, task: TorrentDownloadEntry, file: File): Boolean = runCatching {
        val ec = error_code()
        val params = libtorrent.read_resume_data_ex(Vectors.bytes2byte_vector(file.readBytes()), ec)
        if (ec.value() != 0) return false
        params.setSave_path(task.saveDirectory)
        val flags = params.getFlags()
            .and_(TorrentFlags.PAUSED.inv())
            .and_(TorrentFlags.STOP_WHEN_READY.inv())
        params.setFlags(flags)
        pendingAddIds.add(task.id)
        manager.swig().async_add_torrent(params)
        true
    }.onFailure { Log.w(TAG, "Fast resume failed for ${task.id}; falling back to source", it) }.getOrDefault(false)

    private fun checkpointResumeData() {
        val manager = sessionManager ?: return
        if (!manager.isRunning) return
        runCatching {
            val handles = manager.swig().get_torrents()
            for (index in 0 until handles.size) {
                val handle = TorrentHandle(handles.get(index))
                if (!handle.isValid || !handle.needSaveResumeData()) continue
                val hash = handle.infoHash().toHex()
                if (!pendingResumeHashes.add(hash)) continue
                runCatching { handle.saveResumeData(TorrentHandle.SAVE_INFO_DICT) }
                    .onFailure { pendingResumeHashes.remove(hash) }
            }
        }.onFailure { Log.w(TAG, "Could not checkpoint torrent resume data", it) }
    }

    private suspend fun markFailed(id: String, message: String) {
        val task = taskDao.getById(id) ?: return
        taskDao.upsert(task.copy(status = TorrentState.FAILED, errorMessage = message))
    }

    private fun insufficientSpaceMessage(directory: String, remainingBytes: Long): String? {
        if (remainingBytes <= 0L) return null
        val available = runCatching { StatFs(directory).availableBytes }.getOrDefault(0L)
        val reserve = maxOf(MIN_FREE_SPACE_RESERVE, minOf(MAX_FREE_SPACE_RESERVE, remainingBytes / 100L))
        val required = if (remainingBytes > Long.MAX_VALUE - reserve) Long.MAX_VALUE else remainingBytes + reserve
        if (available >= required) return null
        return "Not enough free space. Need about ${formatBytes(required)} including reserve; ${formatBytes(available)} is available. Choose storage with more space and retry."
    }

    private fun scanCompletedFiles(directoryPath: String) {
        runCatching {
            val folder = File(directoryPath)
            if (!folder.exists()) return
            folder.walkTopDown().filter { it.isFile }.forEach { file ->
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase(java.util.Locale.ROOT))
                MediaScannerConnection.scanFile(this, arrayOf(file.absolutePath), if (mime != null) arrayOf(mime) else null) { _, _ -> }
            }
        }
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(java.util.Locale.ROOT, "%.1f KB", bytes / 1024.0)
        bytes < 1024L * 1024L * 1024L -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
        else -> String.format(java.util.Locale.ROOT, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    }

    private suspend fun stopEngineAndService() {
        isStopping = true
        updateTransferWakeLock(false)
        val manager = sessionManager
        if (manager?.isRunning == true) {
            checkpointResumeData()
            withContext(Dispatchers.IO) {
                val until = System.currentTimeMillis() + RESUME_SHUTDOWN_WAIT_MS
                while (pendingResumeHashes.isNotEmpty() && System.currentTimeMillis() < until) delay(40)
            }
        }
        sessionManager = null
        withContext(Dispatchers.IO) { manager?.stop() }
        withContext(Dispatchers.Main) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun notification(name: String): Notification = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_stat_espium)
        .setContentTitle("Espium torrent · $name")
        .setContentText("Torrent transfer is active")
        .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .build()

    @android.annotation.SuppressLint("MissingPermission")
    private fun updateNotification(name: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(name))
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Android data-sync foreground-service limit reached; saving torrent state")
        isStopping = true
        monitorJob?.cancel()
        checkpointResumeData()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onDestroy() {
        isStopping = true
        updateTransferWakeLock(false)
        val managerToStop = sessionManager
        if (managerToStop?.isRunning == true) checkpointResumeData()
        scope.cancel()
        managerToStop?.let { manager ->
            CoroutineScope(Dispatchers.IO).launch {
                val until = System.currentTimeMillis() + RESUME_SHUTDOWN_WAIT_MS
                while (pendingResumeHashes.isNotEmpty() && System.currentTimeMillis() < until) delay(40)
                runCatching { manager.stop() }
            }
        }
        sessionManager = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val SOURCE_MAGNET = "MAGNET"
        const val SOURCE_FILE = "TORRENT_FILE"
        private const val STATE_PREFIX = "com.aroet.espium.torrent."
        private const val TAG = "EspiumTorrent"
        private const val ACTION_RECOVER = STATE_PREFIX + "RECOVER"
        private const val ACTION_ADD_MAGNET = STATE_PREFIX + "ADD_MAGNET"
        private const val ACTION_ADD_FILE = STATE_PREFIX + "ADD_FILE"
        private const val ACTION_TOGGLE = STATE_PREFIX + "TOGGLE"
        private const val ACTION_REMOVE = STATE_PREFIX + "REMOVE"
        private const val ACTION_DELETE = STATE_PREFIX + "DELETE"
        private const val ACTION_SET_PRIORITY = STATE_PREFIX + "SET_PRIORITY"
        private const val ACTION_UPDATE_SETTINGS = STATE_PREFIX + "UPDATE_SETTINGS"
        private const val ACTION_SET_SEQUENTIAL = STATE_PREFIX + "SET_SEQUENTIAL"
        private const val ACTION_SET_TORRENT_LIMIT = STATE_PREFIX + "SET_TORRENT_LIMIT"
        private const val ACTION_ADD_TRACKER = STATE_PREFIX + "ADD_TRACKER"
        private const val ACTION_REMOVE_TRACKER = STATE_PREFIX + "REMOVE_TRACKER"
        private const val ACTION_RENAME_FILE = STATE_PREFIX + "RENAME_FILE"
        private const val ACTION_PAUSE_ALL = STATE_PREFIX + "PAUSE_ALL"
        private const val ACTION_RESUME_ALL = STATE_PREFIX + "RESUME_ALL"
        private const val EXTRA_SOURCE = "source"
        private const val EXTRA_ID = "id"
        private const val EXTRA_FILE_INDEX = "file_index"
        private const val EXTRA_PRIORITY = "priority"
        private const val EXTRA_ENABLED = "enabled"
        private const val EXTRA_DOWNLOAD_LIMIT = "download_limit"
        private const val EXTRA_UPLOAD_LIMIT = "upload_limit"
        private const val EXTRA_TRACKER = "tracker"
        private const val EXTRA_FILE_NAME = "file_name"
        const val TORRENT_PREFERENCES = "torrent_manager_settings"
        const val PREF_DOWNLOAD_LIMIT = "download_limit_kbps"
        const val PREF_UPLOAD_LIMIT = "upload_limit_kbps"
        const val PREF_SEED_RATIO = "seed_ratio"
        const val PREF_SCHEDULE_START = "schedule_start_hour"
        const val PREF_SCHEDULE_END = "schedule_end_hour"
        const val PREF_WIFI_ONLY = "wifi_only_downloads"
        const val PREF_DEFAULT_SEQUENTIAL = "default_sequential_download"
        const val PREF_SCHEDULE_ENABLED = "schedule_enabled"
        const val PREF_SCHEDULE_START_MINUTE = "schedule_start_minute"
        const val PREF_SCHEDULE_END_MINUTE = "schedule_end_minute"
        const val PREF_SCHEDULE_DAYS = "schedule_days"
        const val PREF_SCHEDULE_ACTION = "schedule_action"
        const val PREF_BATTERY_PAUSE_LEVEL = "schedule_battery_pause_level"
        const val PREF_SCHEDULE_CHARGING_ONLY = "schedule_charging_only"
        const val PREF_ALT_DOWNLOAD_LIMIT = "alternate_download_limit_kbps"
        const val PREF_ALT_UPLOAD_LIMIT = "alternate_upload_limit_kbps"
        const val PREF_SCHEDULE_RESUME_DONE = "schedule_resume_done"
        const val PREF_DHT = "torrent_dht_enabled"
        const val PREF_PEX = "torrent_pex_enabled"
        const val PREF_LSD = "torrent_lsd_enabled"
        const val PREF_UPNP = "torrent_upnp_enabled"
        const val PREF_ANONYMOUS_MODE = "torrent_anonymous_mode"
        const val PREF_ENCRYPTION = "torrent_encryption_mode"
        const val PREF_LISTEN_PORT = "torrent_listen_port"
        const val PREF_MAX_CONNECTIONS = "torrent_max_connections"
        const val PREF_MAX_ACTIVE_DOWNLOADS = "torrent_max_active_downloads"
        const val PREF_MAX_ACTIVE_SEEDS = "torrent_max_active_seeds"
        const val PREF_PROXY_TYPE = "torrent_proxy_type"
        const val PREF_PROXY_HOST = "torrent_proxy_host"
        const val PREF_PROXY_PORT = "torrent_proxy_port"
        const val PREF_PROXY_USERNAME = "torrent_proxy_username"
        const val PREF_PROXY_PASSWORD = "torrent_proxy_password_encrypted"
        const val PREF_PROXY_PEERS = "torrent_proxy_peers"
        const val PREF_PROXY_TRACKERS = "torrent_proxy_trackers"
        const val PREF_PROXY_HOSTNAMES = "torrent_proxy_hostnames"
        const val PREF_FORCE_PROXY = "torrent_force_proxy"
        const val PREF_ENGINE_DIAGNOSTICS = "torrent_engine_diagnostics"
        const val PREF_DIAGNOSTICS_REFRESH_TOKEN = "torrent_diagnostics_refresh_token"
        private const val PREF_AUTO_PAUSED_IDS = "schedule_auto_paused_ids"
        private const val CHANNEL_ID = "espium_torrent_downloads"
        private const val NOTIFICATION_ID = 4103
        private const val PROGRESS_REFRESH_MS = 1000L
        private const val TRANSFER_WAKE_LOCK_TIMEOUT_MS = 10 * 60 * 1000L
        private const val DETAILS_REFRESH_MS = 10_000L
        private const val MAX_TORRENT_DETAIL_FILES = 2_000
        private const val MAX_TORRENT_DETAIL_PEERS = 200
        private const val TORRENT_CONNECTION_LIMIT = 500
        private const val TORRENT_PEER_LIST_LIMIT = 4_000
        // libtorrent warns that a too-small write queue can throttle peers; keep
        // enough headroom for fast mobile storage while bounding memory use.
        private const val TORRENT_ALERT_QUEUE_SIZE = 2_048
        private const val TORRENT_ACTIVE_DOWNLOADS = 3
        private const val TORRENT_ACTIVE_SEEDS = 2
        private const val MAX_MANAGED_TORRENTS = 10
        private const val MAX_METADATA_SIZE_BYTES = 64 * 1024 * 1024
        private const val MAX_TORRENT_FILE_BYTES = 64L * 1024L * 1024L
        // Four million pieces still supports multi-terabyte torrents at common
        // piece sizes, without allowing unbounded metadata memory use on phones.
        private const val MAX_TORRENT_PIECE_COUNT = 4 * 1024 * 1024
        private const val MMAP_FILE_SIZE_CUTOFF_BLOCKS = 40
        private const val INITIAL_CONNECTION_SPEED = 40
        private const val INITIAL_TORRENT_CONNECT_BOOST = 50
        private const val RESUME_CHECKPOINT_INTERVAL_MS = 60_000L
        private const val RESUME_SHUTDOWN_WAIT_MS = 2_000L
        private const val RESUME_TEMP_TTL_MS = 24L * 60L * 60L * 1000L
        private const val MIN_FREE_SPACE_RESERVE = 256L * 1024L * 1024L
        private const val MAX_FREE_SPACE_RESERVE = 2L * 1024L * 1024L * 1024L

        fun storageOptions(context: Context): List<TorrentStorageOption> {
            // libtorrent writes via native file paths. Public Downloads is not a
            // reliable writable path under scoped storage, so only offer folders
            // that the app can write directly without broad storage permission.
            val list = context.getExternalFilesDirs(Environment.DIRECTORY_DOWNLOADS)
                .filterNotNull()
                .toMutableList()
            list.add(File(context.filesDir, Environment.DIRECTORY_DOWNLOADS))

            val uniqueDirectories = list.distinctBy { directory ->
                runCatching { directory.canonicalPath }.getOrDefault(directory.absolutePath)
            }.ifEmpty { listOf(File(context.filesDir, "Download")) }

            return uniqueDirectories.mapIndexed { index, directory ->
                val statsDirectory = generateSequence(directory) { it.parentFile }
                    .firstOrNull(File::exists)
                    ?: context.filesDir
                val free = runCatching { StatFs(statsDirectory.absolutePath).availableBytes }.getOrDefault(0L)
                val isRemovable = runCatching { Environment.isExternalStorageRemovable(directory) }.getOrDefault(false)
                TorrentStorageOption(
                    directory = directory.absolutePath,
                    label = if (index == 0) "App storage" else if (isRemovable) "Removable storage $index" else "Internal app storage",
                    availableBytes = free,
                )
            }
        }

        object TorrentState {
            const val QUEUED = "QUEUED"
            const val METADATA = "METADATA"
            const val DOWNLOADING = "DOWNLOADING"
            const val PAUSED = "PAUSED"
            const val COMPLETED = "COMPLETED"
            const val SEEDING = "SEEDING"
            const val FAILED = "FAILED"
        }

        fun addMagnet(context: Context, magnet: String) = send(context, ACTION_ADD_MAGNET, EXTRA_SOURCE, magnet)
        fun addTorrentFile(context: Context, uri: Uri) = send(context, ACTION_ADD_FILE, EXTRA_SOURCE, uri.toString())
        fun toggle(context: Context, id: String) = send(context, ACTION_TOGGLE, EXTRA_ID, id)
        fun recover(context: Context) {
            startSafely(context, Intent(context, TorrentDownloadService::class.java).setAction(ACTION_RECOVER))
        }
        fun remove(context: Context, id: String) = send(context, ACTION_REMOVE, EXTRA_ID, id)
        fun delete(context: Context, id: String) = send(context, ACTION_DELETE, EXTRA_ID, id)
        fun setFilePriority(context: Context, id: String, index: Int, priority: String) {
            val intent = Intent(context, TorrentDownloadService::class.java).setAction(ACTION_SET_PRIORITY)
                .putExtra(EXTRA_ID, id).putExtra(EXTRA_FILE_INDEX, index).putExtra(EXTRA_PRIORITY, priority)
            startSafely(context, intent)
        }
        fun updateSettings(context: Context) {
            startSafely(context, Intent(context, TorrentDownloadService::class.java).setAction(ACTION_UPDATE_SETTINGS))
        }
        fun setSequential(context: Context, id: String, enabled: Boolean) = send(context, ACTION_SET_SEQUENTIAL, EXTRA_ID, id) {
            putExtra(EXTRA_ENABLED, enabled)
        }
        fun setTorrentSpeedLimits(context: Context, id: String, downloadKbps: Int, uploadKbps: Int) {
            val intent = Intent(context, TorrentDownloadService::class.java).setAction(ACTION_SET_TORRENT_LIMIT)
                .putExtra(EXTRA_ID, id).putExtra(EXTRA_DOWNLOAD_LIMIT, downloadKbps).putExtra(EXTRA_UPLOAD_LIMIT, uploadKbps)
            startSafely(context, intent)
        }
        fun addTracker(context: Context, id: String, tracker: String) = send(context, ACTION_ADD_TRACKER, EXTRA_ID, id) { putExtra(EXTRA_TRACKER, tracker) }
        fun removeTracker(context: Context, id: String, tracker: String) = send(context, ACTION_REMOVE_TRACKER, EXTRA_ID, id) { putExtra(EXTRA_TRACKER, tracker) }
        fun renameFile(context: Context, id: String, index: Int, name: String) = send(context, ACTION_RENAME_FILE, EXTRA_ID, id) {
            putExtra(EXTRA_FILE_INDEX, index).putExtra(EXTRA_FILE_NAME, name)
        }
        fun pauseAll(context: Context) { startSafely(context, Intent(context, TorrentDownloadService::class.java).setAction(ACTION_PAUSE_ALL)) }
        fun resumeAll(context: Context) { startSafely(context, Intent(context, TorrentDownloadService::class.java).setAction(ACTION_RESUME_ALL)) }

        /** Android may refuse a foreground start (background app or daily limit); don't crash. */
        private fun startSafely(context: Context, intent: Intent) {
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { Log.w(TAG, "Torrent service start refused", it) }
        }

        private fun send(context: Context, action: String, key: String, value: String, extras: Intent.() -> Unit = {}) {
            val intent = Intent(context, TorrentDownloadService::class.java).setAction(action).putExtra(key, value).apply(extras)
            startSafely(context, intent)
        }

        private fun magnetDisplayName(magnet: String): String {
            // magnet: URIs are opaque Android Uris, so getQueryParameter() throws.
            // Parse the query from the scheme-specific text instead.
            val displayName = magnet.substringAfter('?', "")
                .split('&')
                .firstNotNullOfOrNull { parameter ->
                    val key = parameter.substringBefore('=')
                    val decodedKey = runCatching { java.net.URLDecoder.decode(key, "UTF-8") }.getOrDefault(key)
                    if (!decodedKey.equals("dn", ignoreCase = true)) return@firstNotNullOfOrNull null
                    val value = parameter.substringAfter('=', "")
                    runCatching { java.net.URLDecoder.decode(value, "UTF-8") }.getOrNull()
                }
            return displayName?.takeIf { it.isNotBlank() }?.take(160) ?: "Magnet torrent"
        }
    }
}
