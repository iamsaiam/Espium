package com.aroet.espium.ui.downloads

import android.app.Activity
import android.net.Uri
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.aroet.espium.browser.TorrentStorageOption
import com.aroet.espium.browser.TorrentDownloadService
import com.aroet.espium.browser.TorrentProxyCredentialStore
import com.aroet.espium.data.DownloadEntry
import com.aroet.espium.data.DownloadStatus
import com.aroet.espium.data.TorrentDownloadEntry
import java.net.URL
import java.util.Locale
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*

@Composable
internal fun DownloadSaveDialog(
    fileName: String,
    isVideo: Boolean,
    estimatedSizeBytes: Long?,
    destination: String,
    chooseLocation: Boolean,
    confirmLabel: String = "Download",
    details: String? = null,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = .94f),
        tonalElevation = 0.dp,
        title = { Text(if (confirmLabel == "Start recording") "Record live video" else if (isVideo) "Download video" else "Download file", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold) },
        text = {
            Column {
                Row(verticalAlignment = Alignment.Top) {
                    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                        Icon(if (isVideo) Icons.Default.Movie else Icons.AutoMirrored.Filled.InsertDriveFile,
                            null, Modifier.padding(12.dp).size(24.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(fileName, fontWeight = FontWeight.Medium, maxLines = 4, overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurface)
                        val format = fileName.substringAfterLast('.', "").uppercase(Locale.ROOT)
                        Text(
                            listOfNotNull(format.takeIf { it.isNotBlank() }, estimatedSizeBytes?.let { "~" + formatDownloadSize(it) }).joinToString(" · "),
                            Modifier.padding(top = 5.dp), style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (!details.isNullOrBlank()) {
                    Text(details, Modifier.padding(top = 14.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider(Modifier.padding(vertical = 18.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f))
                Row(verticalAlignment = Alignment.Top) {
                    Icon(Icons.Default.FolderOpen, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Column(Modifier.padding(start = 10.dp)) {
                        Text("Save to", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(if (chooseLocation) "Choose a location in the next step" else destination,
                            Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onSave, shape = RoundedCornerShape(8.dp)) {
                Icon(Icons.Default.FileDownload, null, Modifier.size(18.dp))
                Text(confirmLabel, Modifier.padding(start = 7.dp))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

internal enum class DownloadFilter(val label: String) {
    ALL("All"),
    VIDEO("Videos"),
    AUDIO("Audio / MP3"),
    OTHER("Others"),
}

private fun downloadFilterFor(entry: DownloadEntry): DownloadFilter {
    val mime = entry.mimeType.lowercase(Locale.ROOT)
    val extension = entry.fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
    return when {
        mime.startsWith("video/") || extension in setOf("mp4", "mkv", "webm", "mov", "avi", "3gp", "3g2", "m4v", "ts", "mpeg", "mpg", "mpe", "mpv", "ogv", "flv", "wmv") -> DownloadFilter.VIDEO
        mime.startsWith("audio/") || extension in setOf("mp3", "m4a", "aac", "ogg", "wav", "flac", "opus", "wma", "m4r") -> DownloadFilter.AUDIO
        else -> DownloadFilter.OTHER
    }
}

internal fun formatDownloadSize(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024L * 1024L -> String.format(Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes < 1024L * 1024L * 1024L * 1024L -> String.format(Locale.getDefault(), "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    else -> String.format(Locale.getDefault(), "%.2f TB", bytes / (1024.0 * 1024.0 * 1024.0 * 1024.0))
}

private fun formatElapsedDuration(durationMs: Long): String {
    val totalSeconds = durationMs / 1_000L
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) "${hours}h ${minutes}m" else "${minutes}m ${seconds.toString().padStart(2, '0')}s"
}

private fun formatDownloadSpeed(bytesPerSecond: Long): String = when {
    bytesPerSecond < 1024L -> "$bytesPerSecond B/s"
    bytesPerSecond < 1024L * 1024L -> String.format(Locale.getDefault(), "%.1f KB/s", bytesPerSecond / 1024.0)
    else -> String.format(Locale.getDefault(), "%.1f MB/s", bytesPerSecond / (1024.0 * 1024.0))
}

internal fun isRunningDownloadStatus(status: String): Boolean = status in setOf(
    DownloadStatus.DOWNLOADING,
    DownloadStatus.QUEUED,
    DownloadStatus.METADATA,
    DownloadStatus.SEEDING,
    DownloadStatus.CONNECTING,
    DownloadStatus.WAITING_FOR_SEGMENTS,
    DownloadStatus.RECORDING,
    DownloadStatus.RECONNECTING,
    DownloadStatus.FINALIZING,
    DownloadStatus.CONVERTING_AUDIO,
)

private fun downloadStatusLabel(status: String): String = when (status) {
    com.aroet.espium.data.DownloadStatus.QUEUED -> "Queued"
    com.aroet.espium.data.DownloadStatus.DOWNLOADING -> "Downloading"
    com.aroet.espium.data.DownloadStatus.PAUSED -> "Paused"
    com.aroet.espium.data.DownloadStatus.FAILED -> "Failed · tap to retry"
    com.aroet.espium.data.DownloadStatus.SEEDING -> "Seeding"
    com.aroet.espium.data.DownloadStatus.METADATA -> "Finding peers"
    com.aroet.espium.data.DownloadStatus.CONNECTING -> "Connecting"
    com.aroet.espium.data.DownloadStatus.WAITING_FOR_SEGMENTS -> "Waiting for segments"
    com.aroet.espium.data.DownloadStatus.RECORDING -> "Recording"
    com.aroet.espium.data.DownloadStatus.RECONNECTING -> "Reconnecting"
    com.aroet.espium.data.DownloadStatus.FINALIZING -> "Finalizing"
    com.aroet.espium.data.DownloadStatus.CONVERTING_AUDIO -> "Converting audio"
    com.aroet.espium.data.DownloadStatus.PARTIAL -> "Partial recording"
    com.aroet.espium.data.DownloadStatus.CANCELLED -> "Cancelled"
    else -> "Completed"
}

@Composable
internal fun DownloadSettingsDialog(
    askDownloadLocation: Boolean,
    onAskDownloadLocationChange: (Boolean) -> Unit,
    torrentStorageOptions: List<TorrentStorageOption>,
    torrentStorageRoot: String,
    onTorrentStorageRootChange: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val browserDownloadPrefs = remember { context.getSharedPreferences("browser_download_settings", android.content.Context.MODE_PRIVATE) }
    var downloadWifiOnly by remember { mutableStateOf(browserDownloadPrefs.getBoolean("download_wifi_only", false)) }
    val torrentPrefs = remember { context.getSharedPreferences(TorrentDownloadService.TORRENT_PREFERENCES, android.content.Context.MODE_PRIVATE) }
    var downloadLimit by remember { mutableStateOf(torrentPrefs.getInt(TorrentDownloadService.PREF_DOWNLOAD_LIMIT, 0).takeIf { it > 0 }?.toString().orEmpty()) }
    var uploadLimit by remember { mutableStateOf(torrentPrefs.getInt(TorrentDownloadService.PREF_UPLOAD_LIMIT, 0).takeIf { it > 0 }?.toString().orEmpty()) }
    var seedRatio by remember { mutableStateOf(torrentPrefs.getString(TorrentDownloadService.PREF_SEED_RATIO, "0") ?: "0") }
    var wifiOnly by remember { mutableStateOf(torrentPrefs.getBoolean(TorrentDownloadService.PREF_WIFI_ONLY, true)) }
    var sequentialByDefault by remember { mutableStateOf(torrentPrefs.getBoolean(TorrentDownloadService.PREF_DEFAULT_SEQUENTIAL, false)) }
    var scheduleEnabled by remember { mutableStateOf(torrentPrefs.getBoolean(TorrentDownloadService.PREF_SCHEDULE_ENABLED, false)) }
    var scheduleStartMinute by remember { mutableIntStateOf(torrentPrefs.getInt(TorrentDownloadService.PREF_SCHEDULE_START_MINUTE, 120)) }
    var scheduleEndMinute by remember { mutableIntStateOf(torrentPrefs.getInt(TorrentDownloadService.PREF_SCHEDULE_END_MINUTE, 420)) }
    var scheduleDays by remember { mutableStateOf(torrentPrefs.getString(TorrentDownloadService.PREF_SCHEDULE_DAYS, "Everyday") ?: "Everyday") }
    var scheduleAction by remember { mutableStateOf(torrentPrefs.getString(TorrentDownloadService.PREF_SCHEDULE_ACTION, "Alternative Speeds") ?: "Alternative Speeds") }
    var batteryPauseLevel by remember { mutableStateOf(torrentPrefs.getInt(TorrentDownloadService.PREF_BATTERY_PAUSE_LEVEL, 20).toString()) }
    var chargingOnly by remember { mutableStateOf(torrentPrefs.getBoolean(TorrentDownloadService.PREF_SCHEDULE_CHARGING_ONLY, false)) }
    var dhtEnabled by remember { mutableStateOf(torrentPrefs.getBoolean(TorrentDownloadService.PREF_DHT, true)) }
    var pexEnabled by remember { mutableStateOf(torrentPrefs.getBoolean(TorrentDownloadService.PREF_PEX, true)) }
    var lsdEnabled by remember { mutableStateOf(torrentPrefs.getBoolean(TorrentDownloadService.PREF_LSD, true)) }
    var upnpEnabled by remember { mutableStateOf(torrentPrefs.getBoolean(TorrentDownloadService.PREF_UPNP, true)) }
    var anonymousMode by remember { mutableStateOf(torrentPrefs.getBoolean(TorrentDownloadService.PREF_ANONYMOUS_MODE, false)) }
    var encryptionMode by remember { mutableStateOf(torrentPrefs.getString(TorrentDownloadService.PREF_ENCRYPTION, "Prefer") ?: "Prefer") }
    var listenPort by remember { mutableStateOf(torrentPrefs.getInt(TorrentDownloadService.PREF_LISTEN_PORT, 6881).toString()) }
    var maxConnections by remember { mutableStateOf(torrentPrefs.getInt(TorrentDownloadService.PREF_MAX_CONNECTIONS, 500).toString()) }
    var maxActiveDownloads by remember { mutableStateOf(torrentPrefs.getInt(TorrentDownloadService.PREF_MAX_ACTIVE_DOWNLOADS, 3).toString()) }
    var maxActiveSeeds by remember { mutableStateOf(torrentPrefs.getInt(TorrentDownloadService.PREF_MAX_ACTIVE_SEEDS, 2).toString()) }
    var altDownloadLimit by remember { mutableStateOf(torrentPrefs.getInt(TorrentDownloadService.PREF_ALT_DOWNLOAD_LIMIT, 1024).toString()) }
    var altUploadLimit by remember { mutableStateOf(torrentPrefs.getInt(TorrentDownloadService.PREF_ALT_UPLOAD_LIMIT, 256).toString()) }
    var proxyType by remember { mutableStateOf(torrentPrefs.getString(TorrentDownloadService.PREF_PROXY_TYPE, "None") ?: "None") }
    var proxyHost by remember { mutableStateOf(torrentPrefs.getString(TorrentDownloadService.PREF_PROXY_HOST, "") ?: "") }
    var proxyPort by remember { mutableStateOf(torrentPrefs.getInt(TorrentDownloadService.PREF_PROXY_PORT, 1080).toString()) }
    var proxyUsername by remember { mutableStateOf(torrentPrefs.getString(TorrentDownloadService.PREF_PROXY_USERNAME, "") ?: "") }
    var proxyPassword by remember { mutableStateOf(TorrentProxyCredentialStore.decrypt(torrentPrefs.getString(TorrentDownloadService.PREF_PROXY_PASSWORD, "") ?: "")) }
    var proxyPeers by remember { mutableStateOf(torrentPrefs.getBoolean(TorrentDownloadService.PREF_PROXY_PEERS, true)) }
    var proxyTrackers by remember { mutableStateOf(torrentPrefs.getBoolean(TorrentDownloadService.PREF_PROXY_TRACKERS, true)) }
    var proxyHostnames by remember { mutableStateOf(torrentPrefs.getBoolean(TorrentDownloadService.PREF_PROXY_HOSTNAMES, true)) }
    var forceProxy by remember { mutableStateOf(torrentPrefs.getBoolean(TorrentDownloadService.PREF_FORCE_PROXY, false)) }
    var diagnosticsJson by remember { mutableStateOf(torrentPrefs.getString(TorrentDownloadService.PREF_ENGINE_DIAGNOSTICS, "") ?: "") }
    LaunchedEffect(Unit) {
        while (true) {
            diagnosticsJson = torrentPrefs.getString(TorrentDownloadService.PREF_ENGINE_DIAGNOSTICS, "") ?: ""
            delay(2000)
        }
    }
    var storageMenuExpanded by remember { mutableStateOf(false) }
    val selectedTorrentStorage = torrentStorageOptions.firstOrNull { it.directory == torrentStorageRoot }
        ?: torrentStorageOptions.maxByOrNull { it.availableBytes }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Download settings") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                TorrentDiagnosticsCard(diagnosticsJson)
                if (android.os.Build.VERSION.SDK_INT >= 35) {
                    Text(
                        "Android may pause long background transfers after its daily limit. Open Espium to resume them.",
                        Modifier.padding(bottom = 10.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Ask where to save each file", fontWeight = FontWeight.Medium)
                        Text(
                            "Choose the folder in Android's save dialog for every download.",
                            Modifier.padding(top = 4.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(checked = askDownloadLocation, onCheckedChange = onAskDownloadLocationChange)
                }
                HorizontalDivider(Modifier.padding(vertical = 14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Download over Wi-Fi only", fontWeight = FontWeight.Medium)
                        Text(
                            "Automatically pause active downloads when on cellular data and resume when connected to Wi-Fi.",
                            Modifier.padding(top = 4.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(
                        checked = downloadWifiOnly,
                        onCheckedChange = { checked ->
                            downloadWifiOnly = checked
                            browserDownloadPrefs.edit().putBoolean("download_wifi_only", checked).apply()
                        }
                    )
                }
                HorizontalDivider(Modifier.padding(vertical = 14.dp))
                Text("Default storage location", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Text(
                    if (askDownloadLocation) "Selected each time in the save dialog."
                    else defaultDownloadLocationLabel(),
                    Modifier.padding(top = 5.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                HorizontalDivider(Modifier.padding(vertical = 14.dp))
                Text("Torrent storage", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Text("Torrent data is saved in Espium app storage and counts toward device storage. ‘Remove from download history’ keeps it; use ‘Delete from device’ to free space.", Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                Box {
                    TextButton(onClick = { storageMenuExpanded = true }, enabled = selectedTorrentStorage != null) {
                        Text(selectedTorrentStorage?.let { "${it.label} · ${formatDownloadSize(it.availableBytes)} free" } ?: "Storage unavailable", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    DropdownMenu(expanded = storageMenuExpanded, onDismissRequest = { storageMenuExpanded = false }) {
                        torrentStorageOptions.forEach { option ->
                            DropdownMenuItem(
                                text = { Text("${option.label} · ${formatDownloadSize(option.availableBytes)} free") },
                                onClick = { onTorrentStorageRootChange(option.directory); storageMenuExpanded = false },
                            )
                        }
                    }
                }
                Text("Applies to new torrents. Existing downloads stay in their current folder.", Modifier.padding(top = 2.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                HorizontalDivider(Modifier.padding(vertical = 14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Wi-Fi / unmetered network only", fontWeight = FontWeight.Medium)
                        Text("Pause torrents on metered or unavailable connections; resume when an unmetered network returns.", Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = wifiOnly, onCheckedChange = { wifiOnly = it })
                }
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Sequential download by default", fontWeight = FontWeight.Medium)
                        Text("Prioritize files from beginning to end for earlier playback. This can reduce swarm efficiency.", Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = sequentialByDefault, onCheckedChange = { sequentialByDefault = it })
                }
                HorizontalDivider(Modifier.padding(vertical = 14.dp))
                Text("Torrent transfer limits", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Text("Set 0 or leave blank for unlimited speed. Limits apply to all torrents.", Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(downloadLimit, { downloadLimit = it.filter(Char::isDigit).take(7) }, Modifier.weight(1f), label = { Text("Download KB/s") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(uploadLimit, { uploadLimit = it.filter(Char::isDigit).take(7) }, Modifier.weight(1f), label = { Text("Upload KB/s") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                OutlinedTextField(seedRatio, { seedRatio = it.filter { ch -> ch.isDigit() || ch == '.' }.take(5) }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text("Stop seeding at ratio (0 = off)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                HorizontalDivider(Modifier.padding(vertical = 14.dp))
                HorizontalDivider(Modifier.padding(vertical = 14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Smart schedule", fontWeight = FontWeight.Medium)
                        Text("Apply time, day, battery and charging rules to torrent transfers.", Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(scheduleEnabled, { scheduleEnabled = it })
                }
                if (scheduleEnabled) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            val hour = scheduleStartMinute / 60
                            val minute = scheduleStartMinute % 60
                            android.app.TimePickerDialog(context, { _, h, m -> scheduleStartMinute = h * 60 + m }, hour, minute, android.text.format.DateFormat.is24HourFormat(context)).show()
                        }, modifier = Modifier.weight(1f)) { Text("Start · ${formatTorrentTime(scheduleStartMinute)}") }
                        TextButton(onClick = {
                            val hour = scheduleEndMinute / 60
                            val minute = scheduleEndMinute % 60
                            android.app.TimePickerDialog(context, { _, h, m -> scheduleEndMinute = h * 60 + m }, hour, minute, android.text.format.DateFormat.is24HourFormat(context)).show()
                        }, modifier = Modifier.weight(1f)) { Text("End · ${formatTorrentTime(scheduleEndMinute)}") }
                    }
                    TorrentSettingDropdown("Days", scheduleDays, listOf("Everyday", "Weekdays", "Weekends")) { scheduleDays = it }
                    TorrentSettingDropdown("Schedule action", scheduleAction, listOf("Alternative Speeds", "Pause All", "Resume All")) { scheduleAction = it }
                    if (scheduleAction == "Alternative Speeds") {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(altDownloadLimit, { altDownloadLimit = it.filter(Char::isDigit).take(7) }, Modifier.weight(1f), label = { Text("Alt download KB/s") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                            OutlinedTextField(altUploadLimit, { altUploadLimit = it.filter(Char::isDigit).take(7) }, Modifier.weight(1f), label = { Text("Alt upload KB/s") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        }
                    }
                    OutlinedTextField(batteryPauseLevel, { batteryPauseLevel = it.filter(Char::isDigit).take(3) }, Modifier.fillMaxWidth().padding(top = 6.dp), label = { Text("Pause below battery percent (0–100)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Only run while charging", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        Switch(chargingOnly, { chargingOnly = it })
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 14.dp))
                Text("BitTorrent network", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Text("DHT, peer exchange and local discovery help find peers. Disabling them may reduce swarm reach.", Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                TorrentSettingSwitch("DHT", "Distributed peer discovery", dhtEnabled) { dhtEnabled = it }
                TorrentSettingSwitch("Peer exchange (PEX)", "Find peers through connected peers", pexEnabled) { pexEnabled = it }
                TorrentSettingSwitch("Local peer discovery", "Find peers on your local network", lsdEnabled) { lsdEnabled = it }
                TorrentSettingSwitch("UPnP / NAT-PMP", "Ask the router to map the listening port", upnpEnabled) { upnpEnabled = it }
                TorrentSettingSwitch("Anonymous mode", "Reduce identifying information in BitTorrent messages", anonymousMode) { anonymousMode = it }
                TorrentSettingDropdown("Encryption", encryptionMode, listOf("Prefer", "Require", "Disable")) { encryptionMode = it }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(listenPort, { listenPort = it.filter(Char::isDigit).take(5) }, Modifier.weight(1f), label = { Text("Listen port") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(maxConnections, { maxConnections = it.filter(Char::isDigit).take(4) }, Modifier.weight(1f), label = { Text("Max connections") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(maxActiveDownloads, { maxActiveDownloads = it.filter(Char::isDigit).take(2) }, Modifier.weight(1f), label = { Text("Active downloads") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(maxActiveSeeds, { maxActiveSeeds = it.filter(Char::isDigit).take(2) }, Modifier.weight(1f), label = { Text("Active seeds") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                HorizontalDivider(Modifier.padding(vertical = 14.dp))
                Text("Proxy", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                TorrentSettingDropdown("Proxy type", proxyType, listOf("None", "HTTP", "SOCKS4", "SOCKS5")) { proxyType = it }
                if (proxyType != "None") {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(proxyHost, { proxyHost = it.take(255) }, Modifier.weight(2f), label = { Text("Host") }, singleLine = true)
                        OutlinedTextField(proxyPort, { proxyPort = it.filter(Char::isDigit).take(5) }, Modifier.weight(1f), label = { Text("Port") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    }
                    OutlinedTextField(proxyUsername, { proxyUsername = it.take(128) }, Modifier.fillMaxWidth().padding(top = 6.dp), label = { Text("Username (optional)") }, singleLine = true)
                    OutlinedTextField(proxyPassword, { proxyPassword = it.take(256) }, Modifier.fillMaxWidth().padding(top = 6.dp), label = { Text("Password (encrypted on device)") }, singleLine = true, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
                    TorrentSettingSwitch("Proxy peer connections", "Route peer traffic through the proxy", proxyPeers) { proxyPeers = it }
                    TorrentSettingSwitch("Proxy tracker connections", "Route tracker requests through the proxy", proxyTrackers) { proxyTrackers = it }
                    TorrentSettingSwitch("Resolve hostnames through proxy", "Avoid local DNS lookups for remote hosts", proxyHostnames) { proxyHostnames = it }
                }
                TorrentSettingSwitch("Force proxy (kill switch)", "Pause torrents unless a valid proxy is configured", forceProxy) { forceProxy = it }
                Text(
                    "In Downloads, choose ‘Remove from download history’ to keep the file, or ‘Delete from device’ to remove the file too.",
                    Modifier.padding(top = 12.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton(onClick = {
            val start = scheduleStartMinute / 60
            val end = scheduleEndMinute / 60
            torrentPrefs.edit()
                .putInt(TorrentDownloadService.PREF_DOWNLOAD_LIMIT, downloadLimit.toIntOrNull() ?: 0)
                .putInt(TorrentDownloadService.PREF_UPLOAD_LIMIT, uploadLimit.toIntOrNull() ?: 0)
                .putString(TorrentDownloadService.PREF_SEED_RATIO, seedRatio.toDoubleOrNull()?.takeIf { it >= 0 }?.toString() ?: "0")
                .putInt(TorrentDownloadService.PREF_SCHEDULE_START, start)
                .putInt(TorrentDownloadService.PREF_SCHEDULE_END, end)
                .putBoolean(TorrentDownloadService.PREF_SCHEDULE_ENABLED, scheduleEnabled)
                .putInt(TorrentDownloadService.PREF_SCHEDULE_START_MINUTE, scheduleStartMinute)
                .putInt(TorrentDownloadService.PREF_SCHEDULE_END_MINUTE, scheduleEndMinute)
                .putString(TorrentDownloadService.PREF_SCHEDULE_DAYS, scheduleDays)
                .putString(TorrentDownloadService.PREF_SCHEDULE_ACTION, scheduleAction)
                .putInt(TorrentDownloadService.PREF_BATTERY_PAUSE_LEVEL, batteryPauseLevel.toIntOrNull()?.coerceIn(0, 100) ?: 20)
                .putBoolean(TorrentDownloadService.PREF_SCHEDULE_CHARGING_ONLY, chargingOnly)
                .putBoolean(TorrentDownloadService.PREF_WIFI_ONLY, wifiOnly)
                .putBoolean(TorrentDownloadService.PREF_DEFAULT_SEQUENTIAL, sequentialByDefault)
                .putBoolean(TorrentDownloadService.PREF_DHT, dhtEnabled)
                .putBoolean(TorrentDownloadService.PREF_PEX, pexEnabled)
                .putBoolean(TorrentDownloadService.PREF_LSD, lsdEnabled)
                .putBoolean(TorrentDownloadService.PREF_UPNP, upnpEnabled)
                .putBoolean(TorrentDownloadService.PREF_ANONYMOUS_MODE, anonymousMode)
                .putString(TorrentDownloadService.PREF_ENCRYPTION, encryptionMode)
                .putInt(TorrentDownloadService.PREF_LISTEN_PORT, listenPort.toIntOrNull()?.coerceIn(1024, 65535) ?: 6881)
                .putInt(TorrentDownloadService.PREF_MAX_CONNECTIONS, maxConnections.toIntOrNull()?.coerceIn(50, 1000) ?: 500)
                .putInt(TorrentDownloadService.PREF_MAX_ACTIVE_DOWNLOADS, maxActiveDownloads.toIntOrNull()?.coerceIn(1, 20) ?: 3)
                .putInt(TorrentDownloadService.PREF_MAX_ACTIVE_SEEDS, maxActiveSeeds.toIntOrNull()?.coerceIn(1, 20) ?: 2)
                .putInt(TorrentDownloadService.PREF_ALT_DOWNLOAD_LIMIT, altDownloadLimit.toIntOrNull()?.coerceAtLeast(0) ?: 1024)
                .putInt(TorrentDownloadService.PREF_ALT_UPLOAD_LIMIT, altUploadLimit.toIntOrNull()?.coerceAtLeast(0) ?: 256)
                .putString(TorrentDownloadService.PREF_PROXY_TYPE, proxyType)
                .putString(TorrentDownloadService.PREF_PROXY_HOST, proxyHost.trim())
                .putInt(TorrentDownloadService.PREF_PROXY_PORT, proxyPort.toIntOrNull()?.coerceIn(1, 65535) ?: 1080)
                .putString(TorrentDownloadService.PREF_PROXY_USERNAME, proxyUsername.trim())
                .putString(TorrentDownloadService.PREF_PROXY_PASSWORD, TorrentProxyCredentialStore.encrypt(proxyPassword))
                .putBoolean(TorrentDownloadService.PREF_PROXY_PEERS, proxyPeers)
                .putBoolean(TorrentDownloadService.PREF_PROXY_TRACKERS, proxyTrackers)
                .putBoolean(TorrentDownloadService.PREF_PROXY_HOSTNAMES, proxyHostnames)
                .putBoolean(TorrentDownloadService.PREF_FORCE_PROXY, forceProxy)
                .putBoolean(TorrentDownloadService.PREF_SCHEDULE_RESUME_DONE, false)
                .apply()
            TorrentDownloadService.updateSettings(context)
            onDismiss()
        }) { Text("Save") } },
    )
}

@Composable
private fun TorrentSettingSwitch(title: String, description: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(description, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, onCheckedChange)
    }
}

@Composable
private fun TorrentSettingDropdown(label: String, value: String, options: List<String>, onSelected: (String) -> Unit) {
    var expanded by remember(label) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Box {
            TextButton(onClick = { expanded = true }) {
                Text(value)
                Icon(Icons.Default.ArrowDropDown, null)
            }
            DropdownMenu(expanded, { expanded = false }) {
                options.forEach { option ->
                    DropdownMenuItem(text = { Text(option) }, onClick = { onSelected(option); expanded = false })
                }
            }
        }
    }
}

@Composable
private fun TorrentDiagnosticsCard(jsonText: String) {
    val data = remember(jsonText) { runCatching { org.json.JSONObject(jsonText) }.getOrNull() }
    Surface(Modifier.fillMaxWidth().padding(bottom = 14.dp), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.NetworkCheck, null, tint = MaterialTheme.colorScheme.primary)
                Text("Live torrent engine", Modifier.padding(start = 8.dp).weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(if (data?.optBoolean("available") == true) "ACTIVE" else "IDLE", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            if (data == null || !data.optBoolean("available")) {
                Text("Connection and DHT details appear while the torrent engine is running.", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Row(Modifier.fillMaxWidth().padding(top = 9.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TorrentMetric("${data.optInt("connectedPeers")}", "Peers")
                    TorrentMetric("${data.optLong("dhtNodes")}", "DHT nodes")
                    TorrentMetric("${formatDownloadSize(data.optLong("downloadRate"))}/s", "↓ Speed")
                    TorrentMetric("${formatDownloadSize(data.optLong("uploadRate"))}/s", "↑ Speed")
                }
                Text(
                    "Port ${data.optInt("listenPort")} · ${data.optInt("maxConnections")} max connections · DHT ${if (data.optBoolean("dhtEnabled")) "on" else "off"} · Router ${if (data.optBoolean("routerFirewalled")) "not mapped" else "reachable"}",
                    Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val endpoints = data.optJSONArray("endpoints")
                if (endpoints != null && endpoints.length() > 0) Text(
                    "Listening at ${endpoints.optString(0)}", Modifier.padding(top = 3.dp),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun formatTorrentTime(minutes: Int): String = String.format(java.util.Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60)

@Composable
internal fun LiveDownloadControls(
    status: String,
    onToggleDownload: () -> Unit,
    onStopRecording: () -> Unit,
) {
    val isActive = status in setOf(
        com.aroet.espium.data.DownloadStatus.QUEUED,
        com.aroet.espium.data.DownloadStatus.DOWNLOADING,
        com.aroet.espium.data.DownloadStatus.PAUSED,
        com.aroet.espium.data.DownloadStatus.CONNECTING,
        com.aroet.espium.data.DownloadStatus.WAITING_FOR_SEGMENTS,
        com.aroet.espium.data.DownloadStatus.RECORDING,
        com.aroet.espium.data.DownloadStatus.RECONNECTING,
        com.aroet.espium.data.DownloadStatus.FINALIZING,
        com.aroet.espium.data.DownloadStatus.CONVERTING_AUDIO,
    )
    if (!isActive) return
    IconButton(onClick = onToggleDownload) {
        val isRunning = isRunningDownloadStatus(status)
        Icon(if (isRunning) Icons.Default.Pause else Icons.Default.PlayArrow,
            if (isRunning) "Pause download" else "Resume download")
    }
    if (status != com.aroet.espium.data.DownloadStatus.FINALIZING) {
        IconButton(
            onClick = onStopRecording,
            modifier = Modifier.semantics { contentDescription = "Stop live recording" },
        ) {
            Icon(Icons.Default.Stop, null, tint = MaterialTheme.colorScheme.error)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DownloadRetryMenuItem(onRetry: () -> Unit) {
    DropdownMenuItem(
        text = { Text("Retry") },
        leadingIcon = { Icon(Icons.Default.Refresh, null) },
        onClick = onRetry,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DownloadsOverview(
    downloads: List<DownloadEntry>,
    torrentDownloads: List<TorrentDownloadEntry>,
    initialFilter: DownloadFilter,
    onOpen: (DownloadEntry) -> Unit,
    onToggleDownload: (String) -> Unit,
    onStopRecording: (String) -> Unit,
    onRemoveFromHistory: (String) -> Unit,
    onDeleteSelected: (List<DownloadEntry>) -> Unit,
    onSettings: () -> Unit,
    onAddTorrent: () -> Unit,
    onPauseResumeTorrents: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val nativeAdState = com.aroet.espium.ui.common.rememberNativeAd()
    var selectedFilter by remember(initialFilter) { mutableStateOf(initialFilter) }
    var openMenuFor by remember { mutableStateOf<String?>(null) }
    var topMenuExpanded by remember { mutableStateOf(false) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedFileIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pendingDelete by remember { mutableStateOf<List<DownloadEntry>?>(null) }
    var detailsTorrent by remember { mutableStateOf<TorrentDownloadEntry?>(null) }

    LaunchedEffect(torrentDownloads) {
        detailsTorrent?.let { selected ->
            detailsTorrent = torrentDownloads.firstOrNull { it.id == selected.id } ?: selected
        }
    }

    val filtered = remember(downloads, selectedFilter) {
        downloads.filter { it.mimeType != "application/x-bittorrent" }
            .let { files ->
                when (selectedFilter) {
                    DownloadFilter.ALL -> files
                    else -> files.filter { downloadFilterFor(it) == selectedFilter }
                }
            }
            .sortedWith(compareBy<DownloadEntry>({ if (it.status in setOf(DownloadStatus.COMPLETED, DownloadStatus.PARTIAL)) 1 else 0 }, { -it.downloadedAt }))
    }

    val visibleTorrents = remember(torrentDownloads, selectedFilter) {
        if (selectedFilter != DownloadFilter.ALL) emptyList()
        else torrentDownloads.sortedWith(compareBy<TorrentDownloadEntry>(
            {
                when (it.status) {
                    DownloadStatus.DOWNLOADING, DownloadStatus.METADATA, DownloadStatus.QUEUED, DownloadStatus.SEEDING -> 0
                    DownloadStatus.PAUSED -> 1
                    DownloadStatus.FAILED -> 2
                    DownloadStatus.COMPLETED -> 3
                    else -> 2
                }
            },
            { -it.createdAt },
        ))
    }

    val selectableFiles = filtered.filter {
        it.status in setOf(com.aroet.espium.data.DownloadStatus.COMPLETED, com.aroet.espium.data.DownloadStatus.PARTIAL)
    }
    val selectedFiles = selectableFiles.filter { it.id in selectedFileIds }
    val allFilesSelected = selectableFiles.isNotEmpty() && selectedFiles.size == selectableFiles.size

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selectionMode) {
                IconButton(onClick = { selectionMode = false; selectedFileIds = emptySet() }) {
                    Icon(Icons.Default.Close, "Exit selection")
                }
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Text("${selectedFiles.size} selected", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                }
                IconButton(
                    onClick = { selectedFileIds = if (allFilesSelected) emptySet() else selectableFiles.map { it.id }.toSet() },
                    enabled = selectableFiles.isNotEmpty(),
                ) { Icon(if (allFilesSelected) Icons.Default.Deselect else Icons.Default.SelectAll, if (allFilesSelected) "Deselect all" else "Select all") }
                if (selectedFiles.size == 1) {
                    IconButton(onClick = { shareDownloadedFile(context, selectedFiles.first()) }) {
                        Icon(Icons.Default.Share, "Share file")
                    }
                }
                IconButton(
                    onClick = {
                        val idsToRemove = selectedFiles.map { it.id }
                        idsToRemove.forEach { onRemoveFromHistory(it) }
                        selectionMode = false
                        selectedFileIds = emptySet()
                    },
                    enabled = selectedFiles.isNotEmpty(),
                ) {
                    Icon(Icons.Default.History, "Remove from history")
                }
                IconButton(onClick = { if (selectedFiles.isNotEmpty()) pendingDelete = selectedFiles }, enabled = selectedFiles.isNotEmpty()) {
                    Icon(Icons.Default.Delete, "Delete selected files", tint = if (selectedFiles.isNotEmpty()) MaterialTheme.colorScheme.error else LocalContentColor.current)
                }
            } else {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                }
                Row(
                    modifier = Modifier.weight(1f).padding(start = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Downloads",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        " · ${downloads.size} files",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Box {
                    IconButton(onClick = { topMenuExpanded = true }) {
                        Icon(Icons.Default.Menu, "Download options")
                    }
                    DropdownMenu(
                        expanded = topMenuExpanded,
                        onDismissRequest = { topMenuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Add torrent") },
                            leadingIcon = { Icon(Icons.Default.Add, null) },
                            onClick = { topMenuExpanded = false; onAddTorrent() },
                        )
                        DropdownMenuItem(
                            text = { Text("Select files") },
                            leadingIcon = { Icon(Icons.Default.Checklist, null) },
                            onClick = { topMenuExpanded = false; selectionMode = true },
                        )
                        DropdownMenuItem(
                            text = { Text("Clear download history") },
                            leadingIcon = { Icon(Icons.Default.DeleteSweep, null) },
                            onClick = {
                                topMenuExpanded = false
                                downloads.forEach { onRemoveFromHistory(it.id) }
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Torrent settings") },
                            leadingIcon = { Icon(Icons.Default.CloudDownload, null) },
                            onClick = { topMenuExpanded = false; onSettings() },
                        )
                    }
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            DownloadFilter.entries.forEach { filter ->
                val selected = selectedFilter == filter
                Box(
                    modifier = Modifier.height(40.dp).clickable {
                        selectedFilter = filter
                        selectedFileIds = emptySet()
                        selectionMode = false
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        modifier = Modifier.height(34.dp),
                        shape = RoundedCornerShape(6.dp),
                        color = if (selected) MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent,
                    ) {
                        Box(Modifier.padding(horizontal = 13.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
                            Text(
                                filter.label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        if (filtered.isEmpty() && visibleTorrents.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.Default.FileDownload, null, modifier = Modifier.size(42.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    if (downloads.isEmpty()) "No downloads yet" else "No ${selectedFilter.label.lowercase()} downloads",
                    Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium,
                )
                Text("Files you save from Espium will appear here.", Modifier.padding(top = 5.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
                if (visibleTorrents.isNotEmpty()) {
                    if (selectedFilter == DownloadFilter.ALL) item(key = "torrent-section-title") {
                        Text("Torrent transfers", Modifier.padding(top = 4.dp, bottom = 8.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    }
                    items(visibleTorrents, key = { "torrent-${it.id}" }) { torrent ->
                        val mappedEntry = downloads.firstOrNull { it.id == "torrent:${torrent.id}" }
                        TorrentDownloadCard(
                            torrent = torrent,
                            onDetails = { detailsTorrent = torrent },
                            onToggle = { onToggleDownload("torrent:${torrent.id}") },
                            onCancel = { onRemoveFromHistory("torrent:${torrent.id}") },
                            onRemove = { onRemoveFromHistory("torrent:${torrent.id}") },
                            onDelete = { mappedEntry?.let { pendingDelete = listOf(it) } },
                        )
                    }
                }
                if (filtered.isNotEmpty() && selectedFilter == DownloadFilter.ALL) item(key = "file-section-title") {
                    Text("File downloads", Modifier.padding(top = 12.dp, bottom = 8.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                if (!nativeAdState.failedToLoad && !nativeAdState.isLoading && nativeAdState.nativeAd != null) {
                    item(key = "native-ad-download-row") {
                        com.aroet.espium.ui.common.DownloadRowNativeAd(nativeAdState = nativeAdState)
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                    }
                }
                items(filtered, key = { it.id }) { entry ->
                    val isChunkedMedia = entry.mimeType == "application/x-espium-hls" || entry.mimeType == "application/x-espium-dash"
                    val isLiveRecording = remember(entry.id, entry.sourceUrl, entry.mimeType) {
                        entry.mimeType in setOf("application/x-espium-hls", "application/x-espium-dash") &&
                            runCatching { org.json.JSONObject(entry.sourceUrl).optString("mode") == "live" }.getOrDefault(false)
                    }
                    val isActive = entry.status in setOf(
                        com.aroet.espium.data.DownloadStatus.QUEUED,
                        com.aroet.espium.data.DownloadStatus.DOWNLOADING,
                        com.aroet.espium.data.DownloadStatus.PAUSED,
                        com.aroet.espium.data.DownloadStatus.METADATA,
                        com.aroet.espium.data.DownloadStatus.SEEDING,
                        com.aroet.espium.data.DownloadStatus.CONNECTING,
                        com.aroet.espium.data.DownloadStatus.WAITING_FOR_SEGMENTS,
                        com.aroet.espium.data.DownloadStatus.RECORDING,
                        com.aroet.espium.data.DownloadStatus.RECONNECTING,
                        com.aroet.espium.data.DownloadStatus.FINALIZING,
                        com.aroet.espium.data.DownloadStatus.CONVERTING_AUDIO,
                    )
                    val isCompleted = entry.status in setOf(
                        com.aroet.espium.data.DownloadStatus.COMPLETED,
                        com.aroet.espium.data.DownloadStatus.PARTIAL,
                    )
                    val isSelected = entry.id in selectedFileIds
                    var liveElapsedMs by remember(entry.id, isLiveRecording) { mutableLongStateOf(0L) }
                    var liveSpeedBps by remember(entry.id, isLiveRecording) { mutableLongStateOf(0L) }
                    val latestDownloadBytes by rememberUpdatedState(entry.sizeBytes)
                    LaunchedEffect(entry.id, isLiveRecording, isActive, entry.downloadedAt) {
                        if (isLiveRecording && isActive) {
                            var previousBytes = latestDownloadBytes
                            var previousTime = System.currentTimeMillis()
                            while (true) {
                                kotlinx.coroutines.delay(1_000L)
                                val now = System.currentTimeMillis()
                                val currentBytes = latestDownloadBytes
                                liveElapsedMs = (now - entry.downloadedAt).coerceAtLeast(0L)
                                liveSpeedBps = ((currentBytes - previousBytes).coerceAtLeast(0L) * 1_000L /
                                    (now - previousTime).coerceAtLeast(1L))
                                previousBytes = currentBytes
                                previousTime = now
                            }
                        }
                    }

                    val sizeToShow = if (entry.sizeBytes > 0L) {
                        entry.sizeBytes
                    } else if (entry.totalBytes > 0L) {
                        entry.totalBytes
                    } else {
                        runCatching {
                            val uri = Uri.parse(entry.uri)
                            val file = if (uri.scheme == "file") uri.path?.let { java.io.File(it) } else null
                            file?.length()?.takeIf { it > 0L } ?: 0L
                        }.getOrDefault(0L)
                    }
                    val sizeFormatted = if (sizeToShow > 0L) formatDownloadSize(sizeToShow) else "Completed"

                    Row(
                        Modifier.fillMaxWidth()
                            .then(
                                Modifier.combinedClickable(
                                    onClick = {
                                        if (selectionMode) {
                                            if (isCompleted) {
                                                selectedFileIds = if (isSelected) selectedFileIds - entry.id else selectedFileIds + entry.id
                                            }
                                        } else {
                                            if (isCompleted) onOpen(entry)
                                        }
                                    },
                                    onLongClick = {
                                        if (isCompleted) {
                                            if (!selectionMode) selectionMode = true
                                            selectedFileIds = if (isSelected) selectedFileIds - entry.id else selectedFileIds + entry.id
                                        }
                                    },
                                )
                            )
                            .padding(vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val kind = downloadFilterFor(entry)
                        val icon = when (kind) {
                            DownloadFilter.VIDEO -> Icons.Default.Movie
                            DownloadFilter.AUDIO -> Icons.Default.MusicNote
                            else -> Icons.AutoMirrored.Filled.InsertDriveFile
                        }
                        if (selectionMode && isCompleted) {
                            Checkbox(checked = isSelected, onCheckedChange = {
                                selectedFileIds = if (it) selectedFileIds + entry.id else selectedFileIds - entry.id
                            })
                        } else Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                            Icon(icon, null, modifier = Modifier.padding(11.dp).size(22.dp), tint = MaterialTheme.colorScheme.primary)
                        }
                        Column(Modifier.weight(1f).padding(start = 12.dp, end = 4.dp)) {
                            Text(entry.fileName, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(
                                when {
                                    isLiveRecording && isActive -> "${formatElapsedDuration(liveElapsedMs)} · ${formatDownloadSize(entry.sizeBytes)}${if (liveSpeedBps > 0L) " · ${formatDownloadSpeed(liveSpeedBps)}" else ""} · ${downloadStatusLabel(entry.status)}"
                                    entry.status == com.aroet.espium.data.DownloadStatus.PARTIAL -> "Partial recording · ${formatDownloadSize(entry.sizeBytes)} · ${android.text.format.DateUtils.getRelativeTimeSpanString(entry.downloadedAt)}"
                                    isActive -> {
                                    if (entry.audioConversionBitrateKbps > 0 || isChunkedMedia) "${entry.progressPercent}% · ${downloadStatusLabel(entry.status)}"
                                    else {
                                        val total = if (entry.totalBytes > 0L) " / ${formatDownloadSize(entry.totalBytes)}" else ""
                                        "${formatDownloadSize(entry.sizeBytes)}$total · ${downloadStatusLabel(entry.status)}"
                                    }
                                    }
                                    entry.status == com.aroet.espium.data.DownloadStatus.FAILED || entry.status == com.aroet.espium.data.DownloadStatus.CANCELLED -> downloadStatusLabel(entry.status)
                                    else -> "$sizeFormatted · ${android.text.format.DateUtils.getRelativeTimeSpanString(entry.downloadedAt)}"
                                },
                                maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (isActive) {
                                if (isLiveRecording) {
                                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 5.dp), color = MaterialTheme.colorScheme.error)
                                } else if (entry.audioConversionBitrateKbps > 0 || isChunkedMedia) {
                                    LinearProgressIndicator(
                                        progress = { entry.progressPercent.coerceIn(0, 100) / 100f },
                                        modifier = Modifier.fillMaxWidth().padding(top = 5.dp),
                                        color = MaterialTheme.colorScheme.secondary,
                                    )
                                } else if (entry.totalBytes > 0L) {
                                    LinearProgressIndicator(
                                        progress = { (entry.sizeBytes.toFloat() / entry.totalBytes).coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth().padding(top = 5.dp),
                                        color = MaterialTheme.colorScheme.secondary,
                                    )
                                } else LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 5.dp), color = MaterialTheme.colorScheme.secondary)
                            }
                            if ((entry.status == com.aroet.espium.data.DownloadStatus.FAILED || entry.status == com.aroet.espium.data.DownloadStatus.PARTIAL) && entry.errorMessage.isNotBlank()) {
                                Text(entry.errorMessage, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                            }
                            Text(entry.storageLocation, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (isActive) {
                            if (isLiveRecording) LiveDownloadControls(
                                status = entry.status,
                                onToggleDownload = { onToggleDownload(entry.id) },
                                onStopRecording = { onStopRecording(entry.id) },
                            ) else IconButton(onClick = { onToggleDownload(entry.id) }) {
                                Icon(
                                    if (isRunningDownloadStatus(entry.status)) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    if (isRunningDownloadStatus(entry.status)) "Pause download" else "Resume download",
                                )
                            }
                        }
                        if (!selectionMode || !isCompleted) Box {
                            IconButton(onClick = { openMenuFor = entry.id }) { Icon(Icons.Default.MoreVert, "${entry.fileName} options") }
                            DropdownMenu(expanded = openMenuFor == entry.id, onDismissRequest = { openMenuFor = null }) {
                                if (isActive) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(when {
                                                isLiveRecording && entry.status == com.aroet.espium.data.DownloadStatus.FINALIZING -> "Finalizing recording"
                                                isLiveRecording -> "Stop recording"
                                                else -> "Cancel download"
                                            })
                                        },
                                        enabled = !isLiveRecording || entry.status != com.aroet.espium.data.DownloadStatus.FINALIZING,
                                        leadingIcon = { Icon(if (isLiveRecording) Icons.Default.Stop else Icons.Default.Close, null) },
                                        onClick = {
                                            openMenuFor = null
                                            if (isLiveRecording) onStopRecording(entry.id) else onRemoveFromHistory(entry.id)
                                        },
                                    )
                                } else {
                                    if (isCompleted) {
                                        DropdownMenuItem(
                                            text = { Text("Open file") },
                                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, null) },
                                            onClick = { openMenuFor = null; onOpen(entry) },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Share file") },
                                            leadingIcon = { Icon(Icons.Default.Share, null) },
                                            onClick = { openMenuFor = null; shareDownloadedFile(context, entry) },
                                        )
                                    }
                                    if (entry.status == com.aroet.espium.data.DownloadStatus.FAILED) {
                                        DownloadRetryMenuItem {
                                            openMenuFor = null
                                            onToggleDownload(entry.id)
                                        }
                                    }
                                    DropdownMenuItem(
                                        text = { Text("Remove from history") },
                                        leadingIcon = { Icon(Icons.Default.History, null) },
                                        onClick = { openMenuFor = null; onRemoveFromHistory(entry.id) },
                                    )
                                    if (isCompleted) {
                                        DropdownMenuItem(
                                            text = { Text("Delete from device") },
                                            leadingIcon = { Icon(Icons.Default.Delete, null) },
                                            onClick = { openMenuFor = null; pendingDelete = listOf(entry) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f))
                }
            }
        }
    }

    pendingDelete?.let { entries ->
        val title = if (entries.size == 1) "Delete file from device?" else "Delete ${entries.size} files from device?"
        val description = if (entries.size == 1) {
            "${entries.first().fileName} will be deleted from ${entries.first().storageLocation}. This also removes it from download history."
        } else "The selected files will be deleted from this device and removed from download history."
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(title) },
            text = { Text(description) },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteSelected(entries)
                    selectedFileIds = selectedFileIds - entries.map { it.id }.toSet()
                    if (selectedFileIds.isEmpty()) selectionMode = false
                    pendingDelete = null
                }) { Text(if (entries.size == 1) "Delete file" else "Delete files") }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } },
        )
    }
    detailsTorrent?.let { torrent ->
        TorrentDetailsDialog(
            torrent = torrent,
            onPriority = { index, priority -> TorrentDownloadService.setFilePriority(context, torrent.id, index, priority) },
            onSequential = { enabled -> TorrentDownloadService.setSequential(context, torrent.id, enabled) },
            onSpeedLimit = { download, upload -> TorrentDownloadService.setTorrentSpeedLimits(context, torrent.id, download, upload) },
            onAddTracker = { url -> TorrentDownloadService.addTracker(context, torrent.id, url) },
            onRemoveTracker = { url -> TorrentDownloadService.removeTracker(context, torrent.id, url) },
            onRenameFile = { index, name -> TorrentDownloadService.renameFile(context, torrent.id, index, name) },
            onDismiss = { detailsTorrent = null },
        )
    }
}

@Composable
private fun TorrentDownloadCard(
    torrent: TorrentDownloadEntry,
    onDetails: () -> Unit,
    onToggle: () -> Unit,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuExpanded by remember(torrent.id) { mutableStateOf(false) }
    val active = torrent.status in setOf(
        com.aroet.espium.data.DownloadStatus.QUEUED,
        com.aroet.espium.data.DownloadStatus.METADATA,
        com.aroet.espium.data.DownloadStatus.DOWNLOADING,
        com.aroet.espium.data.DownloadStatus.SEEDING,
    )
    val progress = if (torrent.totalBytes > 0L) (torrent.downloadedBytes.toDouble() / torrent.totalBytes.toDouble()).coerceIn(0.0, 1.0).toFloat() else 0f
    val statusText = when (torrent.status) {
        com.aroet.espium.data.DownloadStatus.QUEUED -> "Queued"
        com.aroet.espium.data.DownloadStatus.METADATA -> "Finding peers"
        com.aroet.espium.data.DownloadStatus.DOWNLOADING -> "Downloading"
        com.aroet.espium.data.DownloadStatus.PAUSED -> "Paused"
        com.aroet.espium.data.DownloadStatus.COMPLETED -> "Complete"
        com.aroet.espium.data.DownloadStatus.SEEDING -> "Seeding"
        com.aroet.espium.data.DownloadStatus.FAILED -> "Needs attention"
        else -> torrent.status.lowercase().replaceFirstChar { it.uppercase() }
    }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp).clickable(onClick = onDetails),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.primary.copy(alpha = .14f)) {
                    Icon(Icons.Default.Share, null, Modifier.padding(10.dp).size(22.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Column(Modifier.weight(1f).padding(horizontal = 11.dp)) {
                    Text(torrent.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                    Text("TORRENT · $statusText", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                }
                IconButton(onClick = onToggle) {
                    Icon(if (active) Icons.Default.Pause else Icons.Default.PlayArrow, if (active) "Pause torrent" else "Resume torrent")
                }
                Box {
                    IconButton(onClick = { menuExpanded = true }) { Icon(Icons.Default.MoreVert, "Torrent options") }
                    DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                        if (active) DropdownMenuItem(text = { Text("Cancel torrent") }, leadingIcon = { Icon(Icons.Default.Close, null) }, onClick = { menuExpanded = false; onCancel() })
                        else {
                            DropdownMenuItem(text = { Text("Remove from download history") }, leadingIcon = { Icon(Icons.Default.History, null) }, onClick = { menuExpanded = false; onRemove() })
                            DropdownMenuItem(text = { Text("Delete torrent files") }, leadingIcon = { Icon(Icons.Default.Delete, null) }, onClick = { menuExpanded = false; onDelete() })
                        }
                    }
                }
            }
            if (torrent.totalBytes > 0L) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp), color = MaterialTheme.colorScheme.secondary)
                Text("${formatDownloadSize(torrent.downloadedBytes)} / ${formatDownloadSize(torrent.totalBytes)} · ${(progress * 100).toInt()}%", modifier = Modifier.padding(top = 5.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (active) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 10.dp), color = MaterialTheme.colorScheme.secondary)
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("↓ ${formatDownloadSize(torrent.downloadRate)}/s", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("↑ ${formatDownloadSize(torrent.uploadRate)}/s", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("${torrent.seeds} seeds · ${torrent.peers} peers", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.FolderOpen, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Espium / Torrents", modifier = Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (torrent.errorMessage.isNotBlank()) Text(torrent.errorMessage, modifier = Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

private data class TorrentFileRowData(
    val index: Int,
    val path: String,
    val size: Long,
    val done: Long,
    val priority: String,
    val isNotice: Boolean = false,
)

private data class TorrentPeerRowData(
    val ip: String,
    val client: String,
    val progress: Float,
    val downloadRate: Long,
    val uploadRate: Long,
)

private data class TorrentTrackerRowData(val url: String, val tier: Int, val verified: Boolean)

@Composable
private fun TorrentDetailsDialog(
    torrent: TorrentDownloadEntry,
    onPriority: (Int, String) -> Unit,
    onSequential: (Boolean) -> Unit,
    onSpeedLimit: (Int, Int) -> Unit,
    onAddTracker: (String) -> Unit,
    onRemoveTracker: (String) -> Unit,
    onRenameFile: (Int, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedTab by remember { mutableStateOf("Files") }
    var downloadLimitText by remember(torrent.id) { mutableStateOf(torrent.downloadLimitKbps.takeIf { it > 0 }?.toString().orEmpty()) }
    var uploadLimitText by remember(torrent.id) { mutableStateOf(torrent.uploadLimitKbps.takeIf { it > 0 }?.toString().orEmpty()) }
    var newTracker by remember(torrent.id) { mutableStateOf("") }
    val files = remember(torrent.filesJson) {
        runCatching {
            val json = org.json.JSONArray(torrent.filesJson)
            buildList {
                for (index in 0 until json.length()) {
                    val item = json.getJSONObject(index)
                    if (item.optBoolean("override")) continue
                    if (item.optBoolean("truncated")) {
                        add(TorrentFileRowData(
                            index = -1,
                            path = "Showing first ${item.optInt("shown")} of ${item.optInt("total")} files. Per-file progress is hidden for large torrents to limit memory use.",
                            size = 0L,
                            done = 0L,
                            priority = "",
                            isNotice = true,
                        ))
                    } else {
                        add(TorrentFileRowData(
                            index = item.optInt("index", index),
                            path = item.optString("path", "File ${index + 1}"),
                            size = item.optLong("size"),
                            done = item.optLong("done"),
                            priority = item.optString("priority", "DEFAULT"),
                        ))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }
    val trackers = remember(torrent.trackersJson) {
        runCatching {
            val json = org.json.JSONArray(torrent.trackersJson)
            List(json.length()) { index ->
                val item = json.opt(index)
                if (item is org.json.JSONObject) TorrentTrackerRowData(
                    url = item.optString("url"), tier = item.optInt("tier"), verified = item.optBoolean("verified"),
                ) else TorrentTrackerRowData(url = item?.toString().orEmpty(), tier = 0, verified = false)
            }.filter { it.url.isNotBlank() }
        }.getOrDefault(emptyList())
    }
    val peers = remember(torrent.peersJson) {
        runCatching {
            val json = org.json.JSONArray(torrent.peersJson)
            List(json.length()) { index ->
                val item = json.getJSONObject(index)
                TorrentPeerRowData(
                    ip = item.optString("ip"), client = item.optString("client", "Unknown"),
                    progress = item.optDouble("progress").toFloat().coerceIn(0f, 1f),
                    downloadRate = item.optLong("downloadRate"), uploadRate = item.optLong("uploadRate"),
                )
            }
        }.getOrDefault(emptyList())
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.fillMaxWidth(.94f).fillMaxHeight(.88f),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(Modifier.fillMaxSize().padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(torrent.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("Torrent details · ${torrent.status.lowercase().replaceFirstChar { it.uppercase() }}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Close torrent details") }
                }
                Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TorrentMetric("↓ ${formatDownloadSize(torrent.downloadRate)}/s", "Download")
                    TorrentMetric("↑ ${formatDownloadSize(torrent.uploadRate)}/s", "Upload")
                    TorrentMetric("${torrent.peers} / ${torrent.seeds}", "Peers / seeds")
                }
                Text("Ratio ${if (torrent.downloadedBytes > 0) String.format(java.util.Locale.ROOT, "%.2f", torrent.uploadedBytes.toDouble() / torrent.downloadedBytes) else "0.00"} · ${files.size} files", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 10.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Files", "Peers", "Trackers", "Speed").forEach { tab ->
                        FilterChip(selected = selectedTab == tab, onClick = { selectedTab = tab }, label = { Text(tab) })
                    }
                }
                when (selectedTab) {
                    "Files" -> {
                        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Download sequentially", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            Switch(checked = torrent.sequentialDownload, onCheckedChange = onSequential)
                        }
                        if (files.isEmpty()) TorrentEmptyDetails("File list appears when torrent metadata is available")
                        else LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 12.dp)) {
                            items(files, key = { "${it.index}-${it.path}" }) { file ->
                                TorrentFileRow(file, onPriority, onRenameFile)
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .35f))
                            }
                        }
                    }
                    "Peers" -> if (peers.isEmpty()) TorrentEmptyDetails("No connected peers right now") else LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 12.dp)) {
                        items(peers, key = { it.ip }) { peer ->
                            Column(Modifier.fillMaxWidth().padding(vertical = 9.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Computer, null, Modifier.padding(end = 9.dp).size(19.dp), tint = MaterialTheme.colorScheme.primary)
                                    Column(Modifier.weight(1f)) {
                                        Text(peer.client, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                                        Text(peer.ip, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Text("${(peer.progress * 100).toInt()}%", style = MaterialTheme.typography.labelMedium)
                                }
                                Text("↓ ${formatDownloadSize(peer.downloadRate)}/s   ↑ ${formatDownloadSize(peer.uploadRate)}/s", Modifier.padding(start = 28.dp, top = 4.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .35f))
                        }
                    }
                    "Trackers" -> {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(newTracker, { newTracker = it.take(400) }, Modifier.weight(1f), label = { Text("Tracker URL") }, placeholder = { Text("https:// or udp://") }, singleLine = true)
                            IconButton(enabled = newTracker.startsWith("http://", true) || newTracker.startsWith("https://", true) || newTracker.startsWith("udp://", true), onClick = { onAddTracker(newTracker.trim()); newTracker = "" }) { Icon(Icons.Default.Add, "Add tracker") }
                        }
                        if (trackers.isEmpty()) TorrentEmptyDetails("No tracker listed. DHT or peer exchange may still find peers.")
                        else LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 12.dp)) {
                            items(trackers, key = { it.url }) { tracker ->
                                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(if (tracker.verified) Icons.Default.CheckCircle else Icons.Default.Sync, null, Modifier.padding(end = 9.dp).size(18.dp), tint = if (tracker.verified) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                                    Column(Modifier.weight(1f)) {
                                        Text(tracker.url, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                                        Text("Tier ${tracker.tier} · ${if (tracker.verified) "Responded" else "Waiting"}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    IconButton(onClick = { onRemoveTracker(tracker.url) }) { Icon(Icons.Default.Close, "Remove tracker") }
                                }
                            }
                        }
                    }
                    else -> {
                        Text("Per-torrent speed limits · 0 = unlimited", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(downloadLimitText, { downloadLimitText = it.filter(Char::isDigit).take(7) }, Modifier.weight(1f), label = { Text("Download KB/s") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                            OutlinedTextField(uploadLimitText, { uploadLimitText = it.filter(Char::isDigit).take(7) }, Modifier.weight(1f), label = { Text("Upload KB/s") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        }
                        Button(onClick = { onSpeedLimit(downloadLimitText.toIntOrNull() ?: 0, uploadLimitText.toIntOrNull() ?: 0) }, modifier = Modifier.align(Alignment.End).padding(top = 8.dp)) { Text("Apply limits") }
                        Spacer(Modifier.weight(1f))
                        Text("Global limits, seeding ratio, and download schedule are in Download settings.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text("Espium / Torrents", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
}

@Composable
private fun ColumnScope.TorrentEmptyDetails(message: String) {
    Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(Icons.Default.Sync, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
        Text(message, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun RowScope.TorrentMetric(value: String, label: String) {
    Surface(Modifier.weight(1f), shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun TorrentFileRow(file: TorrentFileRowData, onPriority: (Int, String) -> Unit, onRename: (Int, String) -> Unit) {
    if (file.isNotice) {
        Text(
            file.path,
            Modifier.fillMaxWidth().padding(vertical = 10.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    var menuExpanded by remember(file.index) { mutableStateOf(false) }
    var renameDialog by remember(file.index) { mutableStateOf(false) }
    var newName by remember(file.index) { mutableStateOf(file.path.substringAfterLast('/')) }
    val percent = if (file.size > 0L) (file.done.toDouble() / file.size).coerceIn(0.0, 1.0).toFloat() else 0f
    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.AutoMirrored.Filled.InsertDriveFile, null, Modifier.padding(end = 10.dp).size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(file.path, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            Text("${formatDownloadSize(file.done)} / ${formatDownloadSize(file.size)} · ${file.priority.lowercase()}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            LinearProgressIndicator(progress = { percent }, Modifier.fillMaxWidth().padding(top = 5.dp), color = MaterialTheme.colorScheme.secondary)
        }
        Box {
            IconButton(onClick = { menuExpanded = true }) { Icon(Icons.Default.Tune, "Change file priority") }
            DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                DropdownMenuItem(text = { Text("Rename file") }, leadingIcon = { Icon(Icons.Default.Edit, null) }, onClick = { menuExpanded = false; renameDialog = true })
                listOf("DEFAULT" to "Normal", "HIGH" to "High", "LOW" to "Low", "IGNORE" to "Skip file").forEach { (priority, label) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = { menuExpanded = false; onPriority(file.index, priority) })
                }
            }
        }
    }
    if (renameDialog) AlertDialog(
        onDismissRequest = { renameDialog = false },
        title = { Text("Rename torrent file") },
        text = { OutlinedTextField(newName, { newName = it.take(180) }, label = { Text("File name") }, singleLine = true) },
        confirmButton = { TextButton(enabled = newName.isNotBlank() && newName != "." && newName != "..", onClick = { onRename(file.index, newName); renameDialog = false }) { Text("Rename") } },
        dismissButton = { TextButton(onClick = { renameDialog = false }) { Text("Cancel") } },
    )
}

internal fun openDownloadedFile(context: android.content.Context, entry: DownloadEntry) {
    if (entry.status !in setOf(DownloadStatus.COMPLETED, DownloadStatus.PARTIAL)) {
        Toast.makeText(context, "Finish downloading this file before opening it.", Toast.LENGTH_SHORT).show()
        return
    }
    val storedUri = runCatching { Uri.parse(entry.uri) }.getOrNull() ?: return
    val contentUri = try {
        when (storedUri.scheme) {
            "file" -> {
                val file = java.io.File(storedUri.path ?: throw java.io.FileNotFoundException())
                if (!file.isFile) throw java.io.FileNotFoundException()
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            }
            "content" -> {
                context.contentResolver.openAssetFileDescriptor(storedUri, "r")?.use { } ?: throw java.io.FileNotFoundException()
                storedUri
            }
            else -> throw java.io.FileNotFoundException()
        }
    } catch (_: Exception) {
        Toast.makeText(context, "This file was moved, deleted, or is no longer accessible.", Toast.LENGTH_LONG).show()
        return
    }
    val extension = entry.fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
    val inferredMime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
        ?: when (extension) { "mkv" -> "video/x-matroska"; "ts" -> "video/mp2t"; else -> null }
    val storedMime = entry.mimeType.takeUnless { it.startsWith("application/x-espium-") || it == "application/octet-stream" }
    val mime = storedMime ?: inferredMime ?: "*/*"
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(contentUri, mime)
        clipData = android.content.ClipData.newUri(context.contentResolver, entry.fileName, contentUri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(intent, if (mime.startsWith("video/")) "Play video with" else "Open with").apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(chooser) }.onFailure {
        Toast.makeText(context, "No compatible app is installed to open this file.", Toast.LENGTH_LONG).show()
    }
}

private fun shareDownloadedFile(context: android.content.Context, entry: DownloadEntry) {
    val storedUri = runCatching { Uri.parse(entry.uri) }.getOrNull() ?: return
    val contentUri = try {
        when (storedUri.scheme) {
            "file" -> {
                val file = java.io.File(storedUri.path ?: throw java.io.FileNotFoundException())
                if (!file.isFile) throw java.io.FileNotFoundException()
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            }
            "content" -> storedUri
            else -> throw java.io.FileNotFoundException()
        }
    } catch (_: Exception) {
        Toast.makeText(context, "File is not accessible for sharing.", Toast.LENGTH_SHORT).show()
        return
    }
    val extension = entry.fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
    val inferredMime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
    val storedMime = entry.mimeType.takeUnless { it.startsWith("application/x-espium-") || it == "application/octet-stream" }
    val mime = storedMime ?: inferredMime ?: "*/*"
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, contentUri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(intent, "Share file").apply {
        if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(chooser) }
}

