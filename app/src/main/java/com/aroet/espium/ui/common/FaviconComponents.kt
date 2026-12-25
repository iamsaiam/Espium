package com.aroet.espium.ui.common

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.aroet.espium.browser.SearchEngine
import com.aroet.espium.R
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*

@Composable
internal fun SearchEngineIcon(engine: SearchEngine, size: androidx.compose.ui.unit.Dp) {
    val iconOrigin = when (engine) {
        SearchEngine.ESPIUM -> null
        SearchEngine.DUCKDUCKGO -> "https://duckduckgo.com"
        SearchEngine.GOOGLE -> "https://www.google.com"
        SearchEngine.BING -> "https://www.bing.com"
        SearchEngine.WIKIPEDIA -> "https://en.wikipedia.org"
        SearchEngine.BRAVE -> "https://search.brave.com"
        SearchEngine.CUSTOM -> null
    }
    var engineIcon by remember(engine) { mutableStateOf(iconOrigin?.let { RecentFaviconCache.icon(it) }) }
    LaunchedEffect(iconOrigin) {
        val origin = iconOrigin ?: return@LaunchedEffect
        if (engineIcon == null && !RecentFaviconCache.isUnavailable(origin)) {
            val loaded = withContext(Dispatchers.IO) { loadRecentFavicon(origin) }
            if (loaded != null) {
                RecentFaviconCache.cacheIcon(origin, loaded)
                engineIcon = loaded
            } else {
                RecentFaviconCache.markUnavailable(origin)
            }
        }
    }
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.size(size),
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (engine == SearchEngine.ESPIUM) {
                Image(
                    painter = painterResource(R.drawable.espium_search),
                    contentDescription = "Espium Search icon",
                    modifier = Modifier.size(size - 4.dp).clip(CircleShape),
                    contentScale = ContentScale.Fit,
                )
            } else if (engineIcon != null) {
                Image(
                    bitmap = engineIcon!!.asImageBitmap(),
                    contentDescription = "${engine.label} icon",
                    modifier = Modifier.size(size - 4.dp).clip(CircleShape),
                    contentScale = ContentScale.Fit,
                )
            } else {
                Text(
                    engine.shortLabel.take(1),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
    }
}


internal object RecentFaviconCache {
    private const val MAX_UNAVAILABLE_KEYS = 512
    private val icons = object : android.util.LruCache<String, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }
    private val unavailable = LinkedHashSet<String>()

    @Synchronized fun icon(key: String): Bitmap? = icons.get(key)
    @Synchronized fun cacheIcon(key: String, bitmap: Bitmap) { icons.put(key, bitmap) }
    @Synchronized fun isUnavailable(key: String): Boolean = key in unavailable
    @Synchronized fun markUnavailable(key: String) {
        unavailable += key
        while (unavailable.size > MAX_UNAVAILABLE_KEYS) {
            unavailable.iterator().run { next(); remove() }
        }
    }
}

private fun readFaviconBytes(connection: HttpURLConnection): ByteArray? {
    if (connection.contentLength > 512 * 1024) return null
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    var total = 0
    connection.inputStream.use { input ->
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > 512 * 1024) return null
            output.write(buffer, 0, count)
        }
    }
    return output.toByteArray()
}

private fun sameOrigin(first: URL, second: URL): Boolean =
    first.protocol.equals(second.protocol, ignoreCase = true) &&
            first.host.equals(second.host, ignoreCase = true) &&
            effectivePort(first) == effectivePort(second)

private fun effectivePort(url: URL): Int = if (url.port >= 0) url.port else url.defaultPort

private fun fetchFavicon(candidate: URL, allowedOrigin: URL): Bitmap? {
    var current = candidate
    repeat(4) {
        val connection = runCatching { current.openConnection() as? HttpURLConnection }.getOrNull() ?: return null
        try {
            connection.connectTimeout = 1_500
            connection.readTimeout = 1_500
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "image/*")
            val status = connection.responseCode
            if (status in 300..399) {
                val location = connection.getHeaderField("Location") ?: return null
                val next = runCatching { URL(current, location) }.getOrNull() ?: return null
                if (!sameOrigin(next, allowedOrigin)) return null
                current = next
                return@repeat
            }
            if (status !in 200..299) return null
            val bytes = readFaviconBytes(connection) ?: return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth > 2048 || bounds.outHeight > 2048) return null
            val sampleSize = (maxOf(bounds.outWidth, bounds.outHeight) / 96).coerceAtLeast(1)
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sampleSize })
        } catch (_: Exception) {
            return null
        } finally {
            connection.disconnect()
        }
    }
    return null
}

internal fun loadRecentFavicon(pageUrl: String): Bitmap? {
    val page = runCatching { java.net.URI(pageUrl) }.getOrNull() ?: return null
    val host = page.host ?: return null
    val scheme = page.scheme?.lowercase()?.takeIf { it == "http" || it == "https" } ?: return null
    val port = if (page.port >= 0) ":${page.port}" else ""
    val origin = runCatching { URL("$scheme://$host$port") }.getOrNull() ?: return null
    val candidates = listOf("favicon.ico", "favicon.png", "apple-touch-icon.png", "favicon-32x32.png")
    for (path in candidates) {
        val candidate = runCatching { URL(origin, "/$path") }.getOrNull() ?: continue
        val icon = fetchFavicon(candidate, origin)
        if (icon != null) return icon
    }
    return null
}

@Composable
internal fun rememberPageFavicon(pageUrl: String): Bitmap? {
    var favicon by remember(pageUrl) { mutableStateOf(RecentFaviconCache.icon(pageUrl)) }
    LaunchedEffect(pageUrl) {
        val isWebUrl = pageUrl.startsWith("https://", ignoreCase = true) || pageUrl.startsWith("http://", ignoreCase = true)
        if (isWebUrl && favicon == null && !RecentFaviconCache.isUnavailable(pageUrl)) {
            val loaded = withContext(Dispatchers.IO) { loadRecentFavicon(pageUrl) }
            if (loaded != null) {
                RecentFaviconCache.cacheIcon(pageUrl, loaded)
                favicon = loaded
            } else {
                RecentFaviconCache.markUnavailable(pageUrl)
            }
        }
    }
    return favicon
}

