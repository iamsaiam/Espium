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

/** Site permission prompts, Android permission flow, and per-site settings operations. */
internal fun BrowserViewModel.coordinateDismissClearBrowsingDataMessage() {
    _clearBrowsingDataMessage.value = null
}

internal fun BrowserViewModel.coordinateRespondToSitePermissionPrompt(promptId: String, allow: Boolean) {
    val (prompt, result) = pendingSitePermission ?: return
    if (prompt.id != promptId) return
    pendingSitePermission = null
    _sitePermissionPrompt.value = null
    result.complete(
        if (allow) GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
        else GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY,
    )
}

internal fun BrowserViewModel.coordinateRefreshSavedSitePermissions() {
    runtime.storageController.allPermissions.accept(
        { permissions ->
            _savedSitePermissions.value = permissions.orEmpty().filter {
                !it.privateMode && it.value != GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT
            }
        },
        { _savedSitePermissions.value = emptyList() },
    )
}

internal fun BrowserViewModel.coordinateRevokeSitePermission(permission: GeckoSession.PermissionDelegate.ContentPermission) {
    runtime.storageController.setPermission(
        permission,
        GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT,
    )
    refreshSavedSitePermissions()
}

internal fun BrowserViewModel.coordinateClearSiteData(host: String) {
    val normalizedHost = host.lowercase(Locale.ROOT).removePrefix("www.")
    viewModelScope.launch {
        val affected = _tabs.value.filter {
            runCatching { Uri.parse(it.url).host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.") == normalizedHost }
                .getOrDefault(false)
        }
        val tabsToRestore = affected.map { it.privateMode to it.url }
        affected.forEach { if (it.session.isOpen) it.session.close() }
        _tabs.value = _tabs.value - affected.toSet()
        if (_activeTabId.value in affected.map { it.id }) {
            if (_tabs.value.isEmpty()) createTab() else selectTab(_tabs.value.last().id)
        }
        val result = runCatching {
            suspendCancellableCoroutine { continuation ->
                runtime.storageController.clearDataFromHost(
                    normalizedHost,
                    StorageController.ClearFlags.SITE_DATA or StorageController.ClearFlags.SITE_SETTINGS,
                ).accept(
                    { if (continuation.isActive) continuation.resume(Unit) },
                    { error -> if (continuation.isActive) continuation.resumeWithException(error ?: IllegalStateException("Could not clear site data.")) },
                )
            }
            clearCustomSiteSettings(normalizedHost)
            repository.clearSiteMetadata(normalizedHost)
            refreshSavedSitePermissions()
        }
        if (result.isFailure) {
            tabsToRestore.forEach { (privateMode, url) -> createTab(privateMode, url) }
        }
        _clearBrowsingDataMessage.value = if (result.isSuccess) {
            "Site data for $normalizedHost cleared."
        } else {
            "Espium could not confirm that all data for $normalizedHost was removed."
        }
    }
}

internal fun BrowserViewModel.coordinateResetAndroidPermissionDenial(denial: DeniedAndroidPermission) {
    viewModelScope.launch { repository.clearAndroidPermissionDenial(denial.site, denial.permission) }
}

internal fun BrowserViewModel.coordinateClearCustomSiteSettings(host: String? = null) {
    val normalizedHost = host?.lowercase(Locale.ROOT)?.removePrefix("www.")
    val keysToRemove = siteSettingsPreferences.all.keys.filter { key ->
        val isPerSiteKey = key.startsWith("popup_allowed.") || key.startsWith("mute_audio.") || key.startsWith("javascript_enabled.") || key.startsWith("desktop_mode.")
        isPerSiteKey && (normalizedHost == null || key.endsWith(".$normalizedHost", true))
    }
    if (keysToRemove.isNotEmpty()) siteSettingsPreferences.edit().also { editor ->
        keysToRemove.forEach(editor::remove)
    }.apply()
}

internal fun BrowserViewModel.coordinateRespondToAndroidPermissionPrompt(promptId: String, continueToSystemPrompt: Boolean) {
    val (prompt, callback) = pendingAndroidPermission ?: return
    if (prompt.id != promptId) return
    if (!continueToSystemPrompt) {
        pendingAndroidPermission = null
        _androidPermissionPrompt.value = null
        callback.reject()
        rememberAndroidPermissionDenials(prompt, prompt.permissions)
        return
    }

    val context = getApplication<Application>()
    val alreadyGranted = prompt.permissions.all { permission ->
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }
    _androidPermissionPrompt.value = null
    if (alreadyGranted) {
        pendingAndroidPermission = null
        callback.grant()
    } else {
        _runtimePermissionLaunch.value = RuntimePermissionLaunch(prompt.id, prompt.permissions)
    }
}

internal fun BrowserViewModel.coordinateCompleteAndroidPermissionRequest(results: Map<String, Boolean>) {
    val launch = _runtimePermissionLaunch.value ?: return
    val (prompt, callback) = pendingAndroidPermission ?: return
    if (prompt.id != launch.id) return
    pendingAndroidPermission = null
    _runtimePermissionLaunch.value = null
    if (_androidPermissionPrompt.value?.id == launch.id) _androidPermissionPrompt.value = null
    val allGranted = prompt.permissions.all { permission ->
        results[permission] == true || ContextCompat.checkSelfPermission(getApplication(), permission) == PackageManager.PERMISSION_GRANTED
    }
    if (allGranted) callback.grant() else callback.reject()
    if (!allGranted) {
        rememberAndroidPermissionDenials(prompt, prompt.permissions.filter {
            results[it] != true && ContextCompat.checkSelfPermission(getApplication(), it) != PackageManager.PERMISSION_GRANTED
        })
    }
}

internal fun BrowserViewModel.coordinateRememberAndroidPermissionDenials(prompt: AndroidPermissionPrompt, permissions: List<String>) {
    val denials = permissions.map { DeniedAndroidPermission(prompt.site.lowercase(), it) }.toSet()
    if (prompt.privateMode) {
        if (_tabs.value.any { it.id == prompt.tabId }) {
            privateAndroidPermissionDenials[prompt.tabId] = privateAndroidPermissionDenials[prompt.tabId].orEmpty() + denials
        }
    } else {
        _deniedAndroidPermissions.value += denials
        viewModelScope.launch { repository.recordAndroidPermissionDenials(prompt.site, permissions) }
    }
}

internal fun BrowserViewModel.coordinateRespondToMediaPermissionPrompt(promptId: String, allow: Boolean) {
    val (prompt, pending) = pendingMediaPermission ?: return
    if (prompt.id != promptId) return
    pendingMediaPermission = null
    _mediaPermissionPrompt.value = null
    if (allow) pending.callback.grant(pending.video, pending.audio) else pending.callback.reject()
}

internal fun BrowserViewModel.coordinateRequestSitePermission(
    session: GeckoSession,
    permission: GeckoSession.PermissionDelegate.ContentPermission,
): GeckoResult<Int> {
    if (permission.permission == GeckoSession.PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS) {
        // Espium has no content decryption module, so protected-media playback stays disabled.
        return GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
    }
    val isAutoplayPermission = permission.permission == GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE ||
            permission.permission == GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE
    // Web notifications need a WebNotificationDelegate; do not grant an unsupported feature.
    if (permission.permission != GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION && !isAutoplayPermission) {
        return GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
    }
    if (permission.value != GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT) {
        return GeckoResult.fromValue(permission.value)
    }

    val label = if (isAutoplayPermission) "autoplay" else "your location"
    val host = Uri.parse(permission.uri).host ?: permission.uri
    val tab = _tabs.value.firstOrNull { it.session === session }
    val prompt = SitePermissionPrompt(
        id = UUID.randomUUID().toString(),
        site = host,
        permissionLabel = label,
        privateMode = permission.privateMode || tab?.privateMode == true,
    )
    pendingSitePermission?.second?.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
    val result = GeckoResult<Int>()
    pendingSitePermission = prompt to result
    runCatching { permission.javaClass.getMethod("notifyShown").invoke(permission) }
    _sitePermissionPrompt.value = prompt
    return result
}

internal fun BrowserViewModel.coordinateRequestAndroidPermissions(
    session: GeckoSession,
    requestedPermissions: Array<out String>?,
    callback: GeckoSession.PermissionDelegate.Callback,
) {
    val supportedPermissions = setOf(
        android.Manifest.permission.ACCESS_COARSE_LOCATION,
        android.Manifest.permission.ACCESS_FINE_LOCATION,
        android.Manifest.permission.CAMERA,
        android.Manifest.permission.RECORD_AUDIO,
    )
    val permissions = requestedPermissions?.distinct().orEmpty()
    if (permissions.isEmpty() || permissions.any { it !in supportedPermissions }) {
        callback.reject()
        return
    }

    pendingAndroidPermission?.second?.reject()
    val tab = _tabs.value.firstOrNull { it.session === session } ?: run { callback.reject(); return }
    val site = Uri.parse(tab.url).host ?: "This website"
    val deniedPermissions = (if (tab.privateMode) privateAndroidPermissionDenials[tab.id].orEmpty() else _deniedAndroidPermissions.value)
        .filter { it.site.equals(site, ignoreCase = true) }
        .map { it.permission }
        .toSet()
    if (permissions.any { it in deniedPermissions }) {
        callback.reject()
        return
    }
    val labels = buildList {
        if (permissions.any { it == android.Manifest.permission.ACCESS_COARSE_LOCATION || it == android.Manifest.permission.ACCESS_FINE_LOCATION }) add("location")
        if (android.Manifest.permission.CAMERA in permissions) add("camera")
        if (android.Manifest.permission.RECORD_AUDIO in permissions) add("microphone")
    }.distinct().joinToString(", ")
    val prompt = AndroidPermissionPrompt(UUID.randomUUID().toString(), site, permissions, labels, tab.id, tab.privateMode)
    pendingAndroidPermission = prompt to callback
    _androidPermissionPrompt.value = prompt
}

internal fun BrowserViewModel.coordinateRequestMediaPermission(
    session: GeckoSession,
    uri: String,
    video: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
    audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
    callback: GeckoSession.PermissionDelegate.MediaCallback,
) {
    val camera = video?.firstOrNull {
        it.source == GeckoSession.PermissionDelegate.MediaSource.SOURCE_CAMERA
    }
    val microphone = audio?.firstOrNull {
        it.source == GeckoSession.PermissionDelegate.MediaSource.SOURCE_MICROPHONE ||
                it.source == GeckoSession.PermissionDelegate.MediaSource.SOURCE_AUDIOCAPTURE
    }
    if ((video != null && camera == null) || (audio != null && microphone == null)) {
        callback.reject()
        return
    }

    pendingMediaPermission?.second?.callback?.reject()
    val site = Uri.parse(uri).host
        ?: _tabs.value.firstOrNull { it.session === session }?.url?.let { Uri.parse(it).host }
        ?: "This website"
    val requested = buildList {
        if (camera != null) add("camera")
        if (microphone != null) add("microphone")
    }.joinToString(" and ")
    val prompt = MediaPermissionPrompt(UUID.randomUUID().toString(), site, requested)
    pendingMediaPermission = prompt to BrowserViewModel.PendingMediaPermission(callback, camera, microphone)
    _mediaPermissionPrompt.value = prompt
}
