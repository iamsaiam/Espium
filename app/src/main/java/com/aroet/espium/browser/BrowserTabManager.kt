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

/** Tab creation, restoration, activation, grouping, preview, and closure operations. */
internal fun BrowserViewModel.coordinateCreateTab(privateMode: Boolean = false, url: String = "") {
    if (_tabs.value.size >= BrowserViewModel.MAX_TABS) {
        val oldestInactive = _tabs.value.filter { it.id != _activeTabId.value && !it.privateMode }
            .minByOrNull { it.lastViewedAt }
        if (oldestInactive != null) {
            closeTab(oldestInactive.id)
        } else {
            _downloadMessage.value = "Maximum tab limit reached (${BrowserViewModel.MAX_TABS}). Close a tab to open a new one."
            return
        }
    }
    val desktopMode = defaultDesktopMode
    val session = createTabSession(privateMode = privateMode, desktopMode = desktopMode)
    if (url.isNotBlank()) {
        loadWithMediaDetector(session, url)
    }
}

internal fun BrowserViewModel.coordinateRestoreRegularTabs(urls: List<String>, selectedIndex: Int) {
    val restorableUrls = urls.filter { url ->
        url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)
    }.take(BrowserViewModel.MAX_RESTORED_TABS)
    if (restorableUrls.isEmpty()) return

    val initialBlankTab = _tabs.value.singleOrNull()?.takeIf {
        !it.privateMode && (it.url.isBlank() || it.url == "about:blank")
    }
    val restoredTabs = restorableUrls.mapIndexed { index, url ->
        val tab = if (index == 0 && initialBlankTab != null) {
            initialBlankTab
        } else {
            val session = createTabSession(desktopMode = defaultDesktopMode)
            _tabs.value.first { it.session === session }
        }
        loadWithMediaDetector(tab.session, url)
        tab
    }
    selectTab(restoredTabs[selectedIndex.coerceIn(restoredTabs.indices)].id)
}

internal fun BrowserViewModel.coordinateSelectTab(id: Long) {
    if (_tabs.value.none { it.id == id }) return
    _autofillPrompt.value = null
    _tabs.value = _tabs.value.map { if (it.id == id) it.copy(lastViewedAt = System.currentTimeMillis()) else it }
    _tabs.value.forEach { it.session.setActive(browserForeground && it.id == id) }
    _activeTabId.value = id
    activeTab?.let { tab ->
        val desiredDesktopMode = siteSettingsPreferences.getBoolean(siteSettingKey("desktop_mode", tab.url), defaultDesktopMode)
        _desktopMode.value = desiredDesktopMode
        if (tab.desktopMode != desiredDesktopMode) applyDesktopModeToTab(tab, desiredDesktopMode, reload = true)
        applySavedTextZoom(tab.session, tab.url)
    }
}

internal fun BrowserViewModel.coordinateCloseExpiredTabs(maxAgeMillis: Long) {
    if (maxAgeMillis <= 0L) return
    val now = System.currentTimeMillis()
    val expired = _tabs.value.filter { it.id != _activeTabId.value && now - it.lastViewedAt >= maxAgeMillis }
    if (expired.isEmpty()) return
    expired.forEach {
        if (it.session.isOpen) it.session.close()
        privateAndroidPermissionDenials.remove(it.id)
    }
    val remaining = _tabs.value - expired.toSet()
    _tabs.value = remaining
    if (_activeTabId.value in expired.map { it.id }.toSet()) {
        if (remaining.isEmpty()) createTab() else selectTab(remaining.last().id)
    }
}

internal fun BrowserViewModel.coordinateAssignTabGroup(id: Long, groupName: String?) {
    _tabs.value = _tabs.value.map { if (it.id == id) it.copy(groupName = groupName) else it }
}

internal fun BrowserViewModel.coordinateUpdateTabPreview(id: Long, bitmap: Bitmap) {
    _tabs.value = _tabs.value.map { tab ->
        if (tab.id == id) tab.copy(previewBitmap = bitmap) else tab
    }
}

internal fun BrowserViewModel.coordinateSetBrowserForeground(foreground: Boolean) {
    browserForeground = foreground
    _tabs.value.forEach { it.session.setActive(foreground && it.id == _activeTabId.value) }
}

internal fun BrowserViewModel.coordinateCloseTab(id: Long) {
    val closing = _tabs.value.firstOrNull { it.id == id } ?: return
    if (closing.session.isOpen) closing.session.close()
    privateAndroidPermissionDenials.remove(id)
    val remaining = _tabs.value.filterNot { it.id == id }
    _tabs.value = remaining
    if (_activeTabId.value == id) {
        if (remaining.isEmpty()) {
            _activeTabId.value = 0L
            _autofillPrompt.value = null
        } else {
            selectTab(remaining.last().id)
        }
    }
}

internal fun BrowserViewModel.coordinateCloseAllTabs() {
    val closingTabs = _tabs.value
    closingTabs.forEach { tab ->
        if (tab.session.isOpen) tab.session.close()
        privateAndroidPermissionDenials.remove(tab.id)
    }
    _tabs.value = emptyList()
    _activeTabId.value = 0L
    _autofillPrompt.value = null
}
