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

/** Privacy preferences, history, translation, and browsing-data cleanup operations. */
internal fun BrowserViewModel.coordinateRefreshPrivacyStats() {
    if (!runtimeHolder.isInitialized()) return
    runCatching {
        runtime.contentBlockingController
            .getTrackingDbEventsByDateRange(0L, System.currentTimeMillis())
            .accept(
                { events ->
                    val evList = events.orEmpty()
                    val trackers = evList.filter {
                        it.type == ContentBlockingController.TrackingDbEvent.TRACKERS_ID
                    }.sumOf { it.count }

                    val cookies = evList.filter {
                        it.type == ContentBlockingController.TrackingDbEvent.TRACKING_COOKIES_ID
                    }.sumOf { it.count }

                    val fingerprinters = evList.filter {
                        it.type == ContentBlockingController.TrackingDbEvent.FINGERPRINTERS_ID
                    }.sumOf { it.count }

                    val totalEvents = evList.sumOf { it.count }
                    val ads = (totalEvents - (trackers + cookies + fingerprinters)).coerceAtLeast(0)

                    _privacyStats.value = BrowserPrivacyStats(
                        trackersBlocked = trackers,
                        adsBlocked = ads,
                        cookiesBlocked = cookies,
                        fingerprintersBlocked = fingerprinters,
                    )
                },
                { /* Keep the last known counts if GeckoView cannot read its stat's database. */ },
            )
    }
}

internal fun BrowserViewModel.coordinateSetTranslationEnabled(enabled: Boolean) {
    translationPreferences.edit().putBoolean("translate_enabled", enabled).apply()
    if (!enabled) _translationOffer.value = null
}

internal fun BrowserViewModel.coordinateDismissTranslationOffer() {
    _translationOffer.value?.let { offer ->
        val host = runCatching { Uri.parse(offer.pageUrl).host.orEmpty() }.getOrDefault("")
        if (host.isNotBlank()) dismissedTranslationPages += host
        dismissedTranslationPages += "${offer.tabId}|${offer.pageUrl}"
    }
    _translationOffer.value = null
}

internal fun BrowserViewModel.coordinateTranslateOfferedPage() {
    val offer = _translationOffer.value ?: return
    val tab = _tabs.value.firstOrNull { it.id == offer.tabId && it.url == offer.pageUrl }
    if (tab == null) {
        _translationOffer.value = null
        return
    }
    val translation = tab.session.sessionTranslation
    if (translation == null) {
        _translationOffer.value = null
        _downloadMessage.value = "Translation isn't available for this page."
        return
    }
    val host = runCatching { Uri.parse(offer.pageUrl).host.orEmpty() }.getOrDefault("")
    if (host.isNotBlank()) dismissedTranslationPages += host
    dismissedTranslationPages += "${offer.tabId}|${offer.pageUrl}"
    _translationOffer.value = null
    val options = TranslationsController.SessionTranslation.TranslationOptions.Builder()
        .downloadModel(true)
        .build()
    translation.translate(offer.fromLanguage, offer.toLanguage, options).accept(
        { _downloadMessage.value = "Translation started." },
        { error -> _downloadMessage.value = "Couldn't translate this page: ${error?.message ?: "translation unavailable"}" },
    )
}

internal fun BrowserViewModel.coordinateRestoreTranslatedPage(tabId: Long) {
    val tab = _tabs.value.firstOrNull { it.id == tabId } ?: return
    val translation = tab.session.sessionTranslation ?: return
    translation.restoreOriginalPage().accept(
        { _translatedTabIds.value = _translatedTabIds.value - tabId },
        { error -> _downloadMessage.value = "Couldn't restore the original page: ${error?.message ?: "translation unavailable"}" },
    )
}

internal fun BrowserViewModel.coordinateOfferTranslationIfNeeded(
    session: GeckoSession,
    detected: TranslationsController.SessionTranslation.DetectedLanguages,
) {
    if (!translationPreferences.getBoolean("translate_enabled", false)) return
    val tab = _tabs.value.firstOrNull { it.session === session } ?: return
    val sourceLanguage = detected.docLangTag?.takeIf { it.isNotBlank() && !it.equals("und", true) } ?: return
    if (!detected.isDocLangTagSupported) return
    val storedTarget = translationPreferences.getString("current_language_tag", Locale.getDefault().toLanguageTag()).orEmpty()
    val targetLanguage = Locale.forLanguageTag(storedTarget).language.ifBlank { Locale.getDefault().language }
    if (targetLanguage.isBlank() || sourceLanguage.substringBefore('-').equals(targetLanguage, true)) return
    val pageKey = "${tab.id}|${tab.url}"
    val host = runCatching { Uri.parse(tab.url).host.orEmpty() }.getOrDefault("")
    if (pageKey in dismissedTranslationPages || host in dismissedTranslationPages) return
    _translationOffer.value = TranslationOffer(tab.id, tab.url, tab.title, sourceLanguage, targetLanguage)
}

internal fun BrowserViewModel.coordinateToggleBookmark(url: String) {
    viewModelScope.launch { repository.toggleBookmark(url) }
}

internal fun BrowserViewModel.coordinateSetTrackingProtectionEnabled(enabled: Boolean) {
    val updated = _privacySettings.value.copy(trackingProtectionEnabled = enabled)
    _privacySettings.value = updated
    applyPrivacySettings(updated)
    viewModelScope.launch { repository.setTrackingProtectionEnabled(enabled) }
}

internal fun BrowserViewModel.coordinateSetCookieBehavior(behavior: Int) {
    if (behavior !in setOf(
            ContentBlocking.CookieBehavior.ACCEPT_NON_TRACKERS,
            ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS,
            ContentBlocking.CookieBehavior.ACCEPT_ALL,
        )
    ) return
    val updated = _privacySettings.value.copy(cookieBehavior = behavior)
    _privacySettings.value = updated
    applyPrivacySettings(updated)
    viewModelScope.launch { repository.setCookieBehavior(behavior) }
}

internal fun BrowserViewModel.coordinateApplyPrivacySettings(settings: BrowserPrivacySettings) {
    if (runtimeHolder.isInitialized()) configurePrivacySettings(runtime, settings)
    _tabs.value.forEach { it.session.settings.setUseTrackingProtection(settings.trackingProtectionEnabled) }
}

internal fun BrowserViewModel.coordinateConfigurePrivacySettings(runtime: GeckoRuntime, settings: BrowserPrivacySettings) {
    runtime.settings.contentBlocking.apply {
        setEnhancedTrackingProtectionLevel(
            if (settings.trackingProtectionEnabled) ContentBlocking.EtpLevel.STRICT
            else ContentBlocking.EtpLevel.DEFAULT
        )
        setCookieBehavior(settings.cookieBehavior)
        setCookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
        setAntiTracking(
            if (settings.trackingProtectionEnabled) {
                ContentBlocking.AntiTracking.DEFAULT or
                    ContentBlocking.AntiTracking.FINGERPRINTING or
                    ContentBlocking.AntiTracking.CRYPTOMINING
            } else ContentBlocking.AntiTracking.NONE,
        )
        setSafeBrowsing(
            ContentBlocking.SafeBrowsing.DEFAULT or
                ContentBlocking.SafeBrowsing.MALWARE or
                ContentBlocking.SafeBrowsing.PHISHING,
        )
    }
}

internal fun BrowserViewModel.coordinateRemoveHistoryEntry(id: String) {
    viewModelScope.launch { repository.removeHistoryEntry(id) }
}

internal fun BrowserViewModel.coordinateRemoveHistoryEntries(ids: Set<String>) {
    if (ids.isEmpty()) return
    viewModelScope.launch { repository.removeHistoryEntries(ids) }
}

internal fun BrowserViewModel.coordinateEditHistoryEntry(id: String, title: String, url: String) {
    viewModelScope.launch { repository.editHistoryEntry(id, title.trim(), url.trim()) }
}

internal fun BrowserViewModel.coordinateClearHistory() {
    viewModelScope.launch { repository.clearHistory() }
}

internal fun BrowserViewModel.coordinateClearHistorySince(startTimeMillis: Long) {
    viewModelScope.launch { repository.clearHistorySince(startTimeMillis) }
}

internal fun BrowserViewModel.coordinateClearBrowsingData(
    clearHistory: Boolean = true,
    clearSiteData: Boolean = true,
    clearCache: Boolean = true,
    clearTabs: Boolean = true,
    clearSiteSettings: Boolean = true,
    historySince: Long = Long.MIN_VALUE,
) {
    if (_isClearingBrowsingData.value) return
    if (!clearHistory && !clearSiteData && !clearCache && !clearTabs && !clearSiteSettings) return
    viewModelScope.launch {
        _isClearingBrowsingData.value = true
        val shouldCloseTabs = clearTabs || clearSiteData || clearCache || clearSiteSettings
        val tabsToRestore = if (!shouldCloseTabs || clearTabs) emptyList() else _tabs.value.map { it.privateMode to it.url }
        val result = runCatching {
            pendingSitePermission?.second?.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
            pendingSitePermission = null
            _sitePermissionPrompt.value = null
            pendingAndroidPermission?.second?.reject()
            pendingAndroidPermission = null
            _androidPermissionPrompt.value = null
            pendingMediaPermission?.second?.callback?.reject()
            pendingMediaPermission = null
            _mediaPermissionPrompt.value = null
            if (shouldCloseTabs) {
                _tabs.value.forEach { if (it.session.isOpen) it.session.close() }
                _tabs.value = emptyList()
                _activeTabId.value = 0L
            }
            if (clearHistory) {
                if (historySince == Long.MIN_VALUE) repository.clearHistory() else repository.clearHistorySince(historySince)
            }
            if (clearSiteSettings) {
                privateAndroidPermissionDenials.clear()
                repository.clearAndroidPermissionDenials()
            }
            var flags = 0L
            if (clearSiteData) flags = flags or StorageController.ClearFlags.SITE_DATA
            if (clearCache) flags = flags or StorageController.ClearFlags.ALL_CACHES
            if (clearSiteSettings) flags = flags or StorageController.ClearFlags.SITE_SETTINGS
            if (flags != 0L) suspendCancellableCoroutine { continuation ->
                runtime.storageController.clearData(flags).accept(
                    { if (continuation.isActive) continuation.resume(Unit) },
                    { error ->
                        if (continuation.isActive) {
                            continuation.resumeWithException(error ?: IllegalStateException("GeckoView could not clear browser data."))
                        }
                    },
                )
            }
        }

        if (clearHistory && result.isSuccess) {
            _history.value = if (historySince == Long.MIN_VALUE) emptyList() else _history.value.filter { it.visitedAt < historySince }
        }
        if (result.isSuccess && shouldCloseTabs) {
            if (_tabs.value.isEmpty()) {
                if (tabsToRestore.isEmpty()) createTab()
                else tabsToRestore.forEach { (privateMode, url) -> createTab(privateMode, url) }
            }
        } else if (_tabs.value.isEmpty()) createTab()
        if (clearSiteSettings && result.isSuccess) {
            clearCustomSiteSettings()
            refreshSavedSitePermissions()
        }
        _clearBrowsingDataMessage.value = if (result.isSuccess) {
            "Browsing data cleared. Bookmarks were kept."
        } else {
            "Local history was cleared, but GeckoView could not confirm that all site data was removed."
        }
        _isClearingBrowsingData.value = false
    }
}
