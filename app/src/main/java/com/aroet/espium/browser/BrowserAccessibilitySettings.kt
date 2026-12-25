@file:Suppress("DEPRECATION", "OPT_IN_USAGE", "OPT_IN_USAGE_ERROR", "OPT_IN_IS_NOT_ENABLED")

package com.aroet.espium.browser

import android.app.Application
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.content.ContentValues
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.DocumentsContract
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.aroet.espium.EspiumApplication
import com.aroet.espium.browser.SearchEngine
import com.aroet.espium.data.BrowserPrivacySettings
import com.aroet.espium.data.BrowserRepository
import com.aroet.espium.data.AddressProfile
import com.aroet.espium.data.AutofillRepository
import com.aroet.espium.data.PaymentCard
import com.aroet.espium.data.DownloadEntry
import com.aroet.espium.data.DownloadStatus
import com.aroet.espium.data.TorrentDownloadEntry
import com.aroet.espium.data.DeniedAndroidPermission
import com.aroet.espium.data.HistoryEntry
import com.aroet.espium.engine.SecurePermissionDelegate
import com.aroet.espium.download.DownloadFileManager
import com.aroet.espium.download.deleteSegments
import com.aroet.espium.download.transferDirectDownload
import com.aroet.espium.download.cleanupHlsParts
import com.aroet.espium.download.hlsSegmentFile
import com.aroet.espium.download.transferHlsDownloadEngine
import com.aroet.espium.download.cleanupDashParts
import com.aroet.espium.download.dashSegmentFile
import com.aroet.espium.download.transferDashDownloadEngine
import com.aroet.espium.download.transferLiveDashRecordingEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.ContentBlockingController
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.Autofill
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoWebExecutor
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.TranslationsController
import java.io.File
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.Locale
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import android.util.SparseArray
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** BrowserAccessibilitySettings operations. */
internal fun BrowserViewModel.coordinateToggleDesktopSite() {
    val tab = activeTab
    val host = tab?.url?.let { runCatching { Uri.parse(it).host.orEmpty() }.getOrDefault("") }
        ?.lowercase(Locale.ROOT)?.removePrefix("www.").orEmpty()
    if (tab != null && host.isNotBlank()) {
        val key = "desktop_mode.$host"
        val enabled = !siteSettingsPreferences.getBoolean(key, tab.desktopMode)
        siteSettingsPreferences.edit().putBoolean(key, enabled).apply()
        _desktopMode.value = enabled
        _tabs.value.filter { siteSettingKey("desktop_mode", it.url) == key }.forEach { matchingTab ->
            applyDesktopModeToTab(matchingTab, enabled, reload = true)
        }
    } else {
        val enabled = !defaultDesktopMode
        defaultDesktopMode = enabled
        _desktopMode.value = enabled
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { repository.setDesktopMode(enabled) }
        tab?.let { applyDesktopModeToTab(it, enabled, reload = true) }
    }
}

internal fun BrowserViewModel.coordinateSetJavascriptEnabled(enabled: Boolean) {
    _allowJavascript.value = enabled
    siteSettingsPreferences.edit().putBoolean("javascript_enabled", enabled).apply()
    _tabs.value.forEach { it.session.settings.setAllowJavascript(enabled) }
}

internal fun BrowserViewModel.coordinateSetSiteJavascriptEnabled(host: String, enabled: Boolean) {
    val normalizedHost = host.trim().lowercase(Locale.ROOT).removePrefix("www.")
    if (normalizedHost.isBlank()) {
        setJavascriptEnabled(enabled)
        return
    }
    siteSettingsPreferences.edit().putBoolean("javascript_enabled.$normalizedHost", enabled).apply()
}

internal fun BrowserViewModel.coordinateSetDefaultTextZoom(percent: Int) {
    val normalized = percent.coerceIn(50, 200)
    accessibilityPreferences.edit().putInt("default_text_zoom", normalized).putBoolean("automatic_font_size", false).apply()
    if (runtimeHolder.isInitialized()) {
        runtime.settings.setAutomaticFontSizeAdjustment(false)
        runtime.settings.setFontSizeFactor(normalized / 100f)
        _tabs.value.filter { it.url.startsWith("http://") || it.url.startsWith("https://") }.forEach { it.session.reload() }
    }
}

internal fun BrowserViewModel.coordinateSetSiteTextZoom(host: String, percent: Int) {
    val normalizedHost = host.trim().lowercase(Locale.ROOT).removePrefix("www.")
    if (normalizedHost.isBlank()) return
    val normalized = percent.coerceIn(50, 200)
    val saved = runCatching { org.json.JSONObject(accessibilityPreferences.getString("site_text_zooms", "{}").orEmpty()) }.getOrDefault(org.json.JSONObject())
    saved.put(normalizedHost, normalized)
    accessibilityPreferences.edit()
        .putString("site_text_zooms", saved.toString())
        .putBoolean("automatic_font_size", false)
        .apply()
    val tab = _tabs.value.firstOrNull {
        it.id == _activeTabId.value &&
                Uri.parse(it.url).host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.") == normalizedHost
    }
    if (runtimeHolder.isInitialized()) {
        runtime.settings.setAutomaticFontSizeAdjustment(false)
        runtime.settings.setFontSizeFactor(normalized / 100f)
        tab?.session?.reload()
    }
}

internal fun BrowserViewModel.coordinateSetAutomaticFontSizeAdjustment(enabled: Boolean) {
    accessibilityPreferences.edit().putBoolean("automatic_font_size", enabled).apply()
    if (runtimeHolder.isInitialized()) {
        runtime.settings.setAutomaticFontSizeAdjustment(enabled)
        if (!enabled) runtime.settings.setFontSizeFactor(accessibilityPreferences.getInt("default_text_zoom", 100) / 100f)
        _tabs.value.filter { it.url.startsWith("http://") || it.url.startsWith("https://") }.forEach { it.session.reload() }
    }
}

internal fun BrowserViewModel.coordinateSetForceEnableZoom(enabled: Boolean) {
    accessibilityPreferences.edit().putBoolean("force_enable_zoom", enabled).apply()
    if (runtimeHolder.isInitialized()) {
        runtime.settings.setForceUserScalableEnabled(enabled)
    }
}

internal fun BrowserViewModel.coordinateSetFontInflationEnabled(enabled: Boolean) {
    accessibilityPreferences.edit().putBoolean("font_inflation", enabled).apply()
    if (runtimeHolder.isInitialized()) {
        runtime.settings.setFontInflationEnabled(enabled)
        _tabs.value.filter { it.url.startsWith("http://") || it.url.startsWith("https://") }.forEach { it.session.reload() }
    }
}
