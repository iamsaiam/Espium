package com.aroet.espium.download

import android.net.Uri
import android.provider.DocumentsContract
import com.aroet.espium.data.DownloadEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.util.Locale

/** Owns Espium download naming, directory classification and destination labels. */
internal object DownloadFileManager {
    fun isEspiumDownloadsEntry(entry: DownloadEntry): Boolean {
        val location = entry.storageLocation.trimEnd('/')
        return entry.fileName.isNotBlank() &&
                '/' !in entry.fileName && '\\' !in entry.fileName &&
                (location == "Downloads/Espium" || location.startsWith("Downloads/Espium/"))
    }

    fun isEspiumDownloadsLocation(location: String): Boolean =
        location == "Downloads/Espium" || location.startsWith("Downloads/Espium/")

    fun espiumDownloadFolder(mimeType: String, fileName: String): String {
        val mime = mimeType.lowercase(Locale.ROOT)
        val extension = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            mime.contains("bittorrent") || extension == "torrent" -> "Torrents"
            mime.startsWith("audio/") -> "Audio"
            mime.startsWith("video/") || extension in setOf("mp4", "mkv", "webm", "mov", "avi", "3gp", "3g2", "m4v", "ts", "mpeg", "mpg", "mpe", "mpv", "ogv", "flv", "wmv") -> "Videos"
            extension in setOf("mp3", "m4a", "aac", "ogg", "wav", "flac", "opus", "wma", "m4b") -> "Audio"
            mime.startsWith("image/") || extension in setOf("jpg", "jpeg", "png", "webp", "gif", "svg", "bmp", "ico", "heic") -> "Images"
            mime.startsWith("text/") || mime == "application/pdf" || mime.contains("document") ||
                    mime.contains("spreadsheet") || mime.contains("presentation") ||
                    extension in setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "rtf", "epub", "odt", "ods", "odp") -> "Documents"
            mime.contains("zip") || mime.contains("compressed") || mime.contains("tar") ||
                    extension in setOf("zip", "rar", "7z", "tar", "gz", "apk", "bz2", "xz") -> "Archives"
            else -> "Other"
        }
    }

    fun downloadFileName(
        contentDisposition: String,
        url: String,
        mimeType: String,
        detectedFormat: String? = null,
        mediaFormat: (String, String) -> String?,
    ): String {
        val encoded = Regex("filename\\*\\s*=\\s*UTF-8''([^;]+)", RegexOption.IGNORE_CASE)
            .find(contentDisposition)?.groupValues?.getOrNull(1)?.trim()?.trim('"')
        val quoted = Regex("filename\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
            .find(contentDisposition)?.groupValues?.getOrNull(1)
        val plain = Regex("filename\\s*=\\s*([^;]+)", RegexOption.IGNORE_CASE)
            .find(contentDisposition)?.groupValues?.getOrNull(1)?.trim()?.trim('"')
        val fromUrl = runCatching { Uri.parse(url).lastPathSegment }.getOrNull()
        val candidate = encoded?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrNull() }
            ?: quoted ?: plain ?: fromUrl ?: "download"
        val safe = candidate.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[\\p{Cntrl}<>:\"|?*]"), "_")
            .trim().take(160)
        val name = safe.ifBlank { "download" }
        val expectedExtension = when (detectedFormat ?: mediaFormat(url, mimeType)) {
            "MP4" -> "mp4"
            "WebM" -> "webm"
            "MKV" -> "mkv"
            "MOV" -> "mov"
            "AVI" -> "avi"
            "3GP" -> if (mimeType.contains("3gpp2", true) || Uri.parse(url).lastPathSegment?.endsWith(".3g2", true) == true) "3g2" else "3gp"
            "MPEG" -> "mpg"
            "OGV" -> "ogv"
            "FLV" -> "flv"
            "WMV" -> "wmv"
            else -> null
        }
        val currentExtension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            expectedExtension == null -> name
            currentExtension.isBlank() -> "$name.$expectedExtension"
            currentExtension in setOf("bin", "dat", "download") -> name.substringBeforeLast('.') + ".$expectedExtension"
            else -> name
        }
    }

    fun downloadLocationLabel(uri: Uri): String = runCatching {
        if (uri.scheme == "file") {
            uri.path.orEmpty().substringBeforeLast('/').ifBlank { "Selected folder" }
        } else {
            val documentId = DocumentsContract.getDocumentId(uri)
            documentId.substringAfter(':', documentId).substringBeforeLast('/').ifBlank { "Selected folder" }
        }
    }.getOrDefault("Selected folder")

}

internal fun checkAvailableDiskSpace(file: java.io.File, requiredBytes: Long) {
    val targetDir = if (file.exists()) file else file.parentFile ?: file
    targetDir.mkdirs()
    val stats = android.os.StatFs(targetDir.absolutePath)
    val availableBytes = stats.availableBlocksLong * stats.blockSizeLong
    val needed = (requiredBytes * 2).coerceAtLeast(30L * 1024L * 1024L)
    if (availableBytes < needed && availableBytes > 0L) {
        throw java.io.IOException("Insufficient storage space: available ${availableBytes / (1024 * 1024)}MB, required ~${needed / (1024 * 1024)}MB")
    }
}

internal suspend fun copyFileToOutputCancellable(sourceFile: File, output: OutputStream): Long =
    withContext(Dispatchers.IO) {
        sourceFile.inputStream().use { input ->
            output.use { sink ->
                val buffer = ByteArray(64 * 1024)
                var copied = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    sink.write(buffer, 0, count)
                    copied += count
                }
                copied
            }
        }
    }

internal fun applyRequestHeadersFromJson(builder: okhttp3.Request.Builder, requestHeadersJson: String) {
    if (requestHeadersJson.isBlank()) return
    runCatching {
        val json = org.json.JSONObject(requestHeadersJson)
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = json.optString(key)
            if (key.isNotBlank() && value.isNotBlank()) {
                val lowerKey = key.lowercase(Locale.ROOT)
                if (lowerKey !in setOf("host", "content-length", "accept-encoding", "connection")) {
                    builder.header(key, value)
                }
            }
        }
    }
}
