@file:Suppress("DEPRECATION", "OPT_IN_USAGE", "OPT_IN_USAGE_ERROR", "OPT_IN_IS_NOT_ENABLED")

package com.aroet.espium.browser

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.aroet.espium.EspiumApplication
import com.aroet.espium.browser.SearchEngine
import com.aroet.espium.data.BrowserPrivacySettings
import com.aroet.espium.data.BrowserRepository
import com.aroet.espium.data.AutofillRepository
import com.aroet.espium.data.DownloadEntry
import com.aroet.espium.data.DownloadStatus
import com.aroet.espium.data.TorrentDownloadEntry
import com.aroet.espium.data.DeniedAndroidPermission
import com.aroet.espium.data.HistoryEntry
import com.aroet.espium.engine.SecurePermissionDelegate
import com.aroet.espium.download.DownloadFileManager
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
import okhttp3.OkHttpClient
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.Autofill
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse
import org.mozilla.geckoview.TranslationsController
import java.io.File
import java.util.UUID
import java.util.Locale
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

internal data class PendingMediaStoreDelete(
    val entries: List<DownloadEntry>,
    val alreadyDeletedCount: Int,
    val failedFileNames: List<String>,
)

class BrowserViewModel(application: Application) : AndroidViewModel(application) {
    internal val repository = BrowserRepository(application)
    internal val autofillRepository = AutofillRepository(application)
    internal val runtimeHolder = lazy {
        getApplication<EspiumApplication>().geckoRuntime.also {
            configurePrivacySettings(it, _privacySettings.value)
            val automaticFontSize = accessibilityPreferences.getBoolean("automatic_font_size", true)
            it.settings.setAutomaticFontSizeAdjustment(automaticFontSize)
            if (!automaticFontSize) it.settings.setFontSizeFactor(accessibilityPreferences.getInt("default_text_zoom", 100).coerceIn(50, 200) / 100f)
            it.settings.setFontInflationEnabled(accessibilityPreferences.getBoolean("font_inflation", false))
            it.settings.setForceUserScalableEnabled(accessibilityPreferences.getBoolean("force_enable_zoom", false))
        }
    }
    internal val runtime get() = runtimeHolder.value
    private val mediaDetectorManager by lazy { BrowserMediaDetectorManager(this) }
    internal val extensionManager by lazy { BrowserExtensionManager(this) }
    val installedExtensions get() = extensionManager.installedExtensions
    val isExtensionInstalling get() = extensionManager.isInstalling
    val recommendedAddons get() = extensionManager.recommendedAddons
    fun refreshInstalledExtensions() = extensionManager.refreshInstalledExtensions()
    fun installExtensionFromUrl(url: String) = extensionManager.installExtensionFromUrl(url)
    fun installExtensionFromFile(uri: Uri) = extensionManager.installExtensionFromFile(uri)
    fun toggleExtensionEnabled(item: ExtensionItem, enabled: Boolean) = extensionManager.toggleExtensionEnabled(item, enabled)
    fun togglePrivateBrowsingAllowed(item: ExtensionItem, allowed: Boolean) = extensionManager.togglePrivateBrowsingAllowed(item, allowed)
    fun uninstallExtension(item: ExtensionItem) = extensionManager.uninstallExtension(item)

    internal val _tabs = MutableStateFlow<List<BrowserTab>>(emptyList())
    val tabs: StateFlow<List<BrowserTab>> = _tabs.asStateFlow()
    internal val _activeTabId = MutableStateFlow(0L)
    val activeTabId: StateFlow<Long> = _activeTabId.asStateFlow()
    internal val _detectedMediaSelection = MutableStateFlow<DetectedMediaSelection?>(null)
    val detectedMediaSelection: StateFlow<DetectedMediaSelection?> = _detectedMediaSelection.asStateFlow()
    internal val _mediaPreparation = MutableStateFlow<String?>(null)
    val mediaPreparation: StateFlow<String?> = _mediaPreparation.asStateFlow()
    internal var mediaPreparationJob: Job? = null
    internal var mediaPreparationRevision = 0L
    internal val _bookmarks = MutableStateFlow<Set<String>>(emptySet())
    val bookmarks: StateFlow<Set<String>> = _bookmarks.asStateFlow()
    internal val _history = MutableStateFlow<List<HistoryEntry>>(emptyList())
    val history: StateFlow<List<HistoryEntry>> = _history.asStateFlow()
    internal val _downloads = MutableStateFlow<List<DownloadEntry>>(emptyList())
    val downloads: StateFlow<List<DownloadEntry>> = _downloads.asStateFlow()
    internal val _openDownloadsRequest = MutableStateFlow<OpenDownloadsRequest?>(null)
    val openDownloadsRequest: StateFlow<OpenDownloadsRequest?> = _openDownloadsRequest.asStateFlow()
    private var downloadsRequestSequence = 0L
    private val _torrentDownloads = MutableStateFlow<List<TorrentDownloadEntry>>(emptyList())
    val torrentDownloads: StateFlow<List<TorrentDownloadEntry>> = _torrentDownloads.asStateFlow()
    val torrentStorageOptions: List<TorrentStorageOption> = TorrentDownloadService.storageOptions(application)
    private val _torrentStorageRoot = MutableStateFlow("")
    val torrentStorageRoot: StateFlow<String> = _torrentStorageRoot.asStateFlow()
    internal val _desktopMode = MutableStateFlow(false)
    val desktopMode: StateFlow<Boolean> = _desktopMode.asStateFlow()
    internal var completedDownloadEntries: List<DownloadEntry> = emptyList()
    internal var activeDownloadEntries: List<DownloadEntry> = emptyList()
    internal var torrentDownloadEntries: List<DownloadEntry> = emptyList()
    internal val downloadJobs get() = DownloadRuntime.jobs
    internal val downloadCalls get() = DownloadRuntime.calls
    internal val downloadBodies get() = DownloadRuntime.bodies
    internal val downloadHttpClient = OkHttpClient.Builder().retryOnConnectionFailure(true).build()
    internal val _askDownloadLocation = MutableStateFlow(false)
    val askDownloadLocation: StateFlow<Boolean> = _askDownloadLocation.asStateFlow()
    private val _contextTarget = MutableStateFlow<Pair<GeckoSession, GeckoSession.ContentDelegate.ContextElement>?>(null)
    val contextTarget = _contextTarget.asStateFlow()
    fun dismissContextMenu() { _contextTarget.value = null }
    fun isPrivateSession(session: GeckoSession) = _tabs.value.firstOrNull { it.session === session }?.privateMode == true
    fun downloadFromContextMenu(session: GeckoSession, url: String, referrer: String?) {
        val flags = if (isPrivateSession(session)) org.mozilla.geckoview.GeckoWebExecutor.FETCH_FLAGS_PRIVATE else org.mozilla.geckoview.GeckoWebExecutor.FETCH_FLAGS_NONE
        org.mozilla.geckoview.GeckoWebExecutor(runtime).fetch(org.mozilla.geckoview.WebRequest.Builder(url).referrer(referrer).build(), flags).accept(
            { response -> if (response != null) receiveDownload(session, response) },
            { _downloadMessage.value = "Couldn't download this file." },
        )
    }
    internal val _pendingDownload = MutableStateFlow<PendingBrowserDownload?>(null)
    val pendingDownload: StateFlow<PendingBrowserDownload?> = _pendingDownload.asStateFlow()
    internal val _hlsVariantPrompt = MutableStateFlow<HlsVariantPrompt?>(null)
    val hlsVariantPrompt: StateFlow<HlsVariantPrompt?> = _hlsVariantPrompt.asStateFlow()
    internal val _pendingHlsDownload = MutableStateFlow<PendingHlsDownload?>(null)
    val pendingHlsDownload: StateFlow<PendingHlsDownload?> = _pendingHlsDownload.asStateFlow()
    internal val _dashQualityPrompt = MutableStateFlow<DashQualityPrompt?>(null)
    val dashQualityPrompt: StateFlow<DashQualityPrompt?> = _dashQualityPrompt.asStateFlow()
    internal val _pendingDashDownload = MutableStateFlow<PendingDashDownload?>(null)
    val pendingDashDownload: StateFlow<PendingDashDownload?> = _pendingDashDownload.asStateFlow()
    internal val _socialMediaDownloadPrompt = MutableStateFlow<SocialMediaDownloadPrompt?>(null)
    val socialMediaDownloadPrompt: StateFlow<SocialMediaDownloadPrompt?> = _socialMediaDownloadPrompt.asStateFlow()
    internal val _websiteVideoDownloadPrompt = MutableStateFlow<WebsiteVideoDownloadPrompt?>(null)
    val websiteVideoDownloadPrompt: StateFlow<WebsiteVideoDownloadPrompt?> = _websiteVideoDownloadPrompt.asStateFlow()
    internal val _activePlayerMedia = MutableStateFlow<ActivePlayerMedia?>(null)
    val activePlayerMedia: StateFlow<ActivePlayerMedia?> = _activePlayerMedia.asStateFlow()
    internal val _downloadMessage = MutableStateFlow<String?>(null)
    val downloadMessage: StateFlow<String?> = _downloadMessage.asStateFlow()
    internal val _downloadDeleteApproval = MutableStateFlow<DownloadDeleteApprovalRequest?>(null)
    val downloadDeleteApproval: StateFlow<DownloadDeleteApprovalRequest?> = _downloadDeleteApproval.asStateFlow()
    internal var pendingMediaStoreDelete: PendingMediaStoreDelete? = null
    internal var downloadDeleteApprovalSequence = 0L
    internal val _translationOffer = MutableStateFlow<TranslationOffer?>(null)
    val translationOffer: StateFlow<TranslationOffer?> = _translationOffer.asStateFlow()
    internal val _translatedTabIds = MutableStateFlow<Set<Long>>(emptySet())
    val translatedTabIds: StateFlow<Set<Long>> = _translatedTabIds.asStateFlow()
    internal val _autofillPrompt = MutableStateFlow<BrowserAutofillPrompt?>(null)
    val autofillPrompt: StateFlow<BrowserAutofillPrompt?> = _autofillPrompt.asStateFlow()
    internal val _browserFilePrompt = MutableStateFlow<BrowserFilePrompt?>(null)
    val browserFilePrompt: StateFlow<BrowserFilePrompt?> = _browserFilePrompt.asStateFlow()
    internal val dismissedTranslationPages = mutableSetOf<String>()
    internal val translationPreferences = application.getSharedPreferences("browser_language_settings", Application.MODE_PRIVATE)
    internal val accessibilityPreferences = application.getSharedPreferences("browser_accessibility", Application.MODE_PRIVATE)
    internal val mediaSettingsPreferences = application.getSharedPreferences("browser_media_settings", Application.MODE_PRIVATE)
    internal val browserDownloadPreferences = application.getSharedPreferences("browser_download_settings", Application.MODE_PRIVATE)

    val hlsMaxParallelSegments: Int
        get() = mediaSettingsPreferences.getInt("hls_parallel_segments", DEFAULT_HLS_PARALLEL_SEGMENTS)
            .coerceIn(1, MAX_HLS_PARALLEL_SEGMENTS)

    fun setHlsParallelSegments(count: Int) {
        mediaSettingsPreferences.edit().putInt("hls_parallel_segments", count.coerceIn(1, MAX_HLS_PARALLEL_SEGMENTS)).apply()
    }

    val downloadSpeedLimitBytesPerSec: Long
        get() {
            val limitKb = mediaSettingsPreferences.getInt("download_speed_limit_kb", 0)
            return if (limitKb > 0) limitKb * 1024L else 0L
        }

    fun setDownloadSpeedLimitKb(limitKb: Int) {
        mediaSettingsPreferences.edit().putInt("download_speed_limit_kb", limitKb.coerceAtLeast(0)).apply()
    }
    private val activeMediaSessions = mutableMapOf<GeckoSession, org.mozilla.geckoview.MediaSession>()
    private val mediaPlaybackStates = mutableMapOf<GeckoSession, Boolean>()
    private val mediaSettingsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when {
            key == "background_play" -> {
                val suspendWhenInactive = !mediaSettingsPreferences.getBoolean("background_play", true)
                _tabs.value.forEach { it.session.settings.setSuspendMediaWhenInactive(suspendWhenInactive) }
                val activeMedia = activeMediaSessions.entries.firstOrNull()
                if (suspendWhenInactive || activeMedia == null) {
                    WebMediaPlaybackService.stop(getApplication())
                } else {
                    WebMediaPlaybackBridge.currentSession = activeMedia.value
                    val tab = _tabs.value.firstOrNull { it.session === activeMedia.key }
                    WebMediaPlaybackService.start(getApplication(), tab?.title ?: "Espium", Uri.parse(tab?.url.orEmpty()).host.orEmpty())
                }
            }
            key?.startsWith("youtube_block_") == true -> _tabs.value
                .filter { isYouTubeUrl(it.url) }
                .forEach { it.session.reload() }
        }
    }
    private val siteSettingsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key?.startsWith("mute_audio.") == true) {
            _tabs.value.filter { siteSettingKey("mute_audio", it.url) == key }.forEach { tab ->
                activeMediaSessions[tab.session]?.muteAudio(siteSettingsPreferences.getBoolean(key, false))
            }
        }
        if (key?.startsWith("javascript_enabled.") == true) {
            _tabs.value.filter { siteSettingKey("javascript_enabled", it.url) == key }.forEach { tab ->
                tab.session.settings.setAllowJavascript(siteSettingsPreferences.getBoolean(key, _allowJavascript.value))
                if (tab.url.startsWith("http://") || tab.url.startsWith("https://")) tab.session.reload()
            }
        }
    }
    internal val _sitePermissionPrompt = MutableStateFlow<SitePermissionPrompt?>(null)
    val sitePermissionPrompt: StateFlow<SitePermissionPrompt?> = _sitePermissionPrompt.asStateFlow()
    internal val _savedSitePermissions = MutableStateFlow<List<GeckoSession.PermissionDelegate.ContentPermission>>(emptyList())
    val savedSitePermissions: StateFlow<List<GeckoSession.PermissionDelegate.ContentPermission>> = _savedSitePermissions.asStateFlow()
    internal val _deniedAndroidPermissions = MutableStateFlow<Set<DeniedAndroidPermission>>(emptySet())
    val deniedAndroidPermissions: StateFlow<Set<DeniedAndroidPermission>> = _deniedAndroidPermissions.asStateFlow()
    internal val _privacySettings = MutableStateFlow(BrowserPrivacySettings())
    val privacySettings: StateFlow<BrowserPrivacySettings> = _privacySettings.asStateFlow()
    internal val siteSettingsPreferences = application.getSharedPreferences("browser_site_settings", Application.MODE_PRIVATE)
    internal val _allowJavascript = MutableStateFlow(siteSettingsPreferences.getBoolean("javascript_enabled", true))
    val allowJavascript: StateFlow<Boolean> = _allowJavascript.asStateFlow()
    internal val _privacyStats = MutableStateFlow(BrowserPrivacyStats())
    val privacyStats: StateFlow<BrowserPrivacyStats> = _privacyStats.asStateFlow()
    internal val _androidPermissionPrompt = MutableStateFlow<AndroidPermissionPrompt?>(null)
    val androidPermissionPrompt: StateFlow<AndroidPermissionPrompt?> = _androidPermissionPrompt.asStateFlow()
    internal val _runtimePermissionLaunch = MutableStateFlow<RuntimePermissionLaunch?>(null)
    val runtimePermissionLaunch: StateFlow<RuntimePermissionLaunch?> = _runtimePermissionLaunch.asStateFlow()
    internal val _mediaPermissionPrompt = MutableStateFlow<MediaPermissionPrompt?>(null)
    val mediaPermissionPrompt: StateFlow<MediaPermissionPrompt?> = _mediaPermissionPrompt.asStateFlow()
    internal val _isClearingBrowsingData = MutableStateFlow(false)
    val isClearingBrowsingData: StateFlow<Boolean> = _isClearingBrowsingData.asStateFlow()
    internal val _clearBrowsingDataMessage = MutableStateFlow<String?>(null)
    val clearBrowsingDataMessage: StateFlow<String?> = _clearBrowsingDataMessage.asStateFlow()
    internal var pendingSitePermission: Pair<SitePermissionPrompt, GeckoResult<Int>>? = null
    internal var pendingAndroidPermission: Pair<AndroidPermissionPrompt, GeckoSession.PermissionDelegate.Callback>? = null
    internal var pendingMediaPermission: Pair<MediaPermissionPrompt, PendingMediaPermission>? = null
    internal data class PendingBrowserFilePrompt(
        val state: BrowserFilePrompt,
        val prompt: GeckoSession.PromptDelegate.FilePrompt,
        val result: GeckoResult<GeckoSession.PromptDelegate.PromptResponse>,
    )
    internal var pendingBrowserFilePrompt: PendingBrowserFilePrompt? = null
    internal val privateAndroidPermissionDenials = mutableMapOf<Long, Set<DeniedAndroidPermission>>()
    internal var defaultDesktopMode = false
    private var nextId = 1L
    internal var browserForeground = true

    internal data class PendingMediaPermission(
        val callback: GeckoSession.PermissionDelegate.MediaCallback,
        val video: GeckoSession.PermissionDelegate.MediaSource?,
        val audio: GeckoSession.PermissionDelegate.MediaSource?,
    )

    private data class DownloadRangeResponse(
        val statusCode: Int,
        val headers: Map<String, String>,
        val body: InputStream?,
        val close: () -> Unit,
    ) {
        fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, true) }?.value
    }




    init {
        if (mediaSettingsPreferences.contains("widevine_drm")) {
            mediaSettingsPreferences.edit().remove("widevine_drm").apply()
        }
        mediaSettingsPreferences.registerOnSharedPreferenceChangeListener(mediaSettingsListener)
        siteSettingsPreferences.registerOnSharedPreferenceChangeListener(siteSettingsListener)
        createTab()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.Main) {
            startMediaDetectorInstall()
        }
        setupNetworkMonitoring()
        cleanOrphanedCacheAndTempFiles()
        viewModelScope.launch {
            repository.state.collect { storedData ->
                _bookmarks.value = storedData.bookmarks
                _history.value = storedData.history
                completedDownloadEntries = storedData.downloads
                publishDownloads()
                _askDownloadLocation.value = storedData.askDownloadLocation
                _torrentStorageRoot.value = storedData.torrentStorageRoot
                defaultDesktopMode = storedData.desktopMode
                activeTab?.let { tab ->
                    val desired = siteSettingsPreferences.getBoolean(siteSettingKey("desktop_mode", tab.url), defaultDesktopMode)
                    _desktopMode.value = desired
                    if (tab.desktopMode != desired) applyDesktopModeToTab(tab, desired, reload = false)
                } ?: run { _desktopMode.value = defaultDesktopMode }
                _deniedAndroidPermissions.value = storedData.deniedAndroidPermissions
                if (_privacySettings.value != storedData.privacySettings) {
                    _privacySettings.value = storedData.privacySettings
                    applyPrivacySettings(storedData.privacySettings)
                }
            }
        }
        viewModelScope.launch {
            DownloadRuntime.recoverOnce { repository.recoverInterruptedDownloads() }
            repository.activeDownloads.collect { active ->
                activeDownloadEntries = active
                publishDownloads()
            }
        }
        viewModelScope.launch {
            var initialEmission = true
            repository.torrentDownloads.collect { entries ->
                _torrentDownloads.value = entries
                torrentDownloadEntries = entries.map(::toDownloadEntry)
                publishDownloads()
                if (initialEmission) {
                    initialEmission = false
                    if (entries.any { it.status in setOf(DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED, DownloadStatus.METADATA, DownloadStatus.SEEDING) }) {
                        TorrentDownloadService.recover(getApplication())
                    }
                }
            }
        }
    }

    val activeTab: BrowserTab? get() = _tabs.value.firstOrNull { it.id == _activeTabId.value }

    private val navigationManager: BrowserNavigationManager by lazy {
        BrowserNavigationManager(
            currentTab = { activeTab },
            runtime = { runtime },
            updateSession = { session, change -> updateSession(session, change) },
            loadWithMediaDetector = { session, url -> loadWithMediaDetector(session, url) },
            refreshPrivacyStats = { refreshPrivacyStats() },
            addTorrentMagnet = { magnet -> addTorrentMagnet(magnet) },
            createTab = { url -> createTab(url = url) },
            goHomeAction = { goHome() },
            scope = viewModelScope,
        )
    }

    fun toggleDesktopSite() = this.coordinateToggleDesktopSite()
    fun setJavascriptEnabled(enabled: Boolean) = this.coordinateSetJavascriptEnabled(enabled)
    fun setSiteJavascriptEnabled(host: String, enabled: Boolean) = this.coordinateSetSiteJavascriptEnabled(host, enabled)
    fun setDefaultTextZoom(percent: Int) = this.coordinateSetDefaultTextZoom(percent)
    fun setSiteTextZoom(host: String, percent: Int) = this.coordinateSetSiteTextZoom(host, percent)

    internal fun applySavedTextZoom(session: GeckoSession, url: String) {
        if (!runtimeHolder.isInitialized() || accessibilityPreferences.getBoolean("automatic_font_size", true)) return
        if (_tabs.value.firstOrNull { it.session === session }?.id != _activeTabId.value) return
        val host = Uri.parse(url).host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.")
        val saved = runCatching { org.json.JSONObject(accessibilityPreferences.getString("site_text_zooms", "{}").orEmpty()) }.getOrNull()
        val percent = saved?.optInt(host, -1)?.takeIf { it in 50..200 }
            ?: accessibilityPreferences.getInt("default_text_zoom", 100).coerceIn(50, 200)
        runtime.settings.setFontSizeFactor(percent / 100f)
    }

    fun setAutomaticFontSizeAdjustment(enabled: Boolean) = this.coordinateSetAutomaticFontSizeAdjustment(enabled)
    fun setForceEnableZoom(enabled: Boolean) = this.coordinateSetForceEnableZoom(enabled)
    fun setFontInflationEnabled(enabled: Boolean) = this.coordinateSetFontInflationEnabled(enabled)

    fun dismissAutofillPrompt() = this.coordinateDismissAutofillPrompt()
    fun fillAutofillEntry(choiceId: String) = this.coordinateFillAutofillEntry(choiceId)
    internal fun showAutofillPrompt(session: GeckoSession, node: Autofill.Node) = this.coordinateShowAutofillPrompt(session, node)
    internal fun autofillField(node: Autofill.Node): String? = this.coordinateAutofillField(node)

    private fun applyDesktopMode(session: GeckoSession, desktopMode: Boolean) {
        session.settings.setUserAgentMode(
            if (desktopMode) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE,
        )
        session.settings.setViewportMode(
            if (desktopMode) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE,
        )
    }

    private fun configureDesktopModeForUrl(session: GeckoSession, url: String): Boolean {
        val desired = siteSettingsPreferences.getBoolean(siteSettingKey("desktop_mode", url), defaultDesktopMode)
        val current = _tabs.value.firstOrNull { it.session === session }?.desktopMode ?: false
        if (current != desired) {
            applyDesktopMode(session, desired)
            updateSession(session) { it.copy(desktopMode = desired, detectedMedia = emptyList()) }
            return true
        }
        return false
    }

    internal fun applyDesktopModeToTab(tab: BrowserTab, desktopMode: Boolean, reload: Boolean) {
        applyDesktopMode(tab.session, desktopMode)
        updateSession(tab.session) { it.copy(desktopMode = desktopMode, detectedMedia = emptyList()) }
        if (reload && (tab.url.startsWith("http://") || tab.url.startsWith("https://"))) {
            tab.session.loadUri(tab.url)
        }
    }

    fun createTab(privateMode: Boolean = false, url: String = "") = this.coordinateCreateTab(privateMode, url)
    fun restoreRegularTabs(urls: List<String>, selectedIndex: Int) = this.coordinateRestoreRegularTabs(urls, selectedIndex)

    internal fun createTabSession(privateMode: Boolean = false, desktopMode: Boolean = false): GeckoSession {
        val session = GeckoSession(
            GeckoSessionSettings.Builder()
                .usePrivateMode(privateMode)
                .useTrackingProtection(_privacySettings.value.trackingProtectionEnabled)
                .allowJavascript(_allowJavascript.value)
                .userAgentMode(if (desktopMode) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                .viewportMode(if (desktopMode) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
                .suspendMediaWhenInactive(!mediaSettingsPreferences.getBoolean("background_play", true))
                .build()
        )
        session.setContentBlockingDelegate(object : ContentBlocking.Delegate {
            override fun onContentBlocked(session: GeckoSession, event: ContentBlocking.BlockEvent) {
                refreshPrivacyStats()
            }
        })
        session.setTranslationsSessionDelegate(object : TranslationsController.SessionTranslation.Delegate {
            override fun onOfferTranslate(session: GeckoSession) = Unit

            override fun onTranslationStateChange(
                session: GeckoSession,
                translationState: TranslationsController.SessionTranslation.TranslationState?,
            ) {
                val tab = _tabs.value.firstOrNull { it.session === session }
                if (tab != null && translationState != null) {
                    _translatedTabIds.value = if (translationState.hasVisibleChange) {
                        _translatedTabIds.value + tab.id
                    } else {
                        _translatedTabIds.value - tab.id
                    }
                }
                translationState?.detectedLanguages?.let { offerTranslationIfNeeded(session, it) }
            }
        })
        session.setMediaSessionDelegate(object : org.mozilla.geckoview.MediaSession.Delegate {
            override fun onActivated(session: GeckoSession, mediaSession: org.mozilla.geckoview.MediaSession) {
                activeMediaSessions[session] = mediaSession
                mediaPlaybackStates.putIfAbsent(session, false)
                WebMediaPlaybackBridge.currentSession = mediaSession
                val pageUrl = _tabs.value.firstOrNull { it.session === session }?.url.orEmpty()
                mediaSession.muteAudio(siteSettingsPreferences.getBoolean(siteSettingKey("mute_audio", pageUrl), false))
                if (mediaSettingsPreferences.getBoolean("background_play", true)) {
                    val tab = _tabs.value.firstOrNull { it.session === session }
                    WebMediaPlaybackService.start(getApplication(), tab?.title ?: "Espium", Uri.parse(pageUrl).host.orEmpty())
                }
            }

            override fun onMetadata(session: GeckoSession, mediaSession: org.mozilla.geckoview.MediaSession, metadata: org.mozilla.geckoview.MediaSession.Metadata) {
                if (mediaSettingsPreferences.getBoolean("background_play", true)) {
                    val tab = _tabs.value.firstOrNull { it.session === session }
                    WebMediaPlaybackService.update(
                        getApplication(),
                        metadata.title.orEmpty().ifBlank { tab?.title ?: "Espium" },
                        metadata.artist.orEmpty().ifBlank { Uri.parse(tab?.url.orEmpty()).host.orEmpty() },
                        mediaPlaybackStates[session] == true,
                    )
                }
            }

            override fun onPlay(session: GeckoSession, mediaSession: org.mozilla.geckoview.MediaSession) {
                WebMediaPlaybackBridge.currentSession = mediaSession
                mediaPlaybackStates[session] = true
                if (mediaSettingsPreferences.getBoolean("background_play", true)) {
                    val tab = _tabs.value.firstOrNull { it.session === session }
                    WebMediaPlaybackService.update(getApplication(), tab?.title ?: "Espium", Uri.parse(tab?.url.orEmpty()).host.orEmpty(), true)
                }
            }

            override fun onPause(session: GeckoSession, mediaSession: org.mozilla.geckoview.MediaSession) {
                mediaPlaybackStates[session] = false
                if (mediaSettingsPreferences.getBoolean("background_play", true)) {
                    val tab = _tabs.value.firstOrNull { it.session === session }
                    WebMediaPlaybackService.update(getApplication(), tab?.title ?: "Espium", Uri.parse(tab?.url.orEmpty()).host.orEmpty(), false)
                }
            }

            override fun onStop(session: GeckoSession, mediaSession: org.mozilla.geckoview.MediaSession) {
                mediaPlaybackStates[session] = false
            }

            override fun onDeactivated(session: GeckoSession, mediaSession: org.mozilla.geckoview.MediaSession) {
                if (activeMediaSessions[session] === mediaSession) activeMediaSessions.remove(session)
                mediaPlaybackStates.remove(session)
                if (WebMediaPlaybackBridge.currentSession === mediaSession) {
                    WebMediaPlaybackBridge.currentSession = activeMediaSessions.values.lastOrNull()
                }
                if (activeMediaSessions.isEmpty()) WebMediaPlaybackService.stop(getApplication())
            }
        })
        session.permissionDelegate = SecurePermissionDelegate(
            ::requestSitePermission,
            ::requestAndroidPermissions,
            ::requestMediaPermission,
        )
        session.promptDelegate = object : GeckoSession.PromptDelegate {
            override fun onFilePrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.FilePrompt,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                pendingBrowserFilePrompt?.let { pending ->
                    pending.result.complete(pending.prompt.dismiss())
                }
                val state = BrowserFilePrompt(
                    id = UUID.randomUUID().toString(),
                    title = prompt.title?.takeIf(String::isNotBlank) ?: "Choose a file",
                    multiple = prompt.type == GeckoSession.PromptDelegate.FilePrompt.Type.MULTIPLE,
                    folder = prompt.type == GeckoSession.PromptDelegate.FilePrompt.Type.FOLDER,
                    mimeTypes = prompt.mimeTypes?.filter(String::isNotBlank).orEmpty(),
                )
                val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                pendingBrowserFilePrompt = PendingBrowserFilePrompt(state, prompt, result)
                _browserFilePrompt.value = state
                return result
            }
        }
        session.autofillDelegate = object : Autofill.Delegate {
            override fun onNodeFocus(session: GeckoSession, focused: Autofill.Node, data: Autofill.NodeData) {
                showAutofillPrompt(session, focused)
            }

            override fun onSessionCancel(session: GeckoSession) {
                if (_tabs.value.firstOrNull { it.session === session }?.id == _activeTabId.value) _autofillPrompt.value = null
            }
        }
        session.setContentDelegate(object : GeckoSession.ContentDelegate {
            override fun onContextMenu(session: GeckoSession, screenX: Int, screenY: Int, element: GeckoSession.ContentDelegate.ContextElement) {
                if (element.linkUri != null || element.srcUri != null) _contextTarget.value = session to element
            }

            override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                receiveDownload(session, response)
            }

            override fun onTitleChange(session: GeckoSession, title: String?) {
                val pageTitle = title.orEmpty()
                updateSession(session) { it.copy(title = pageTitle.ifBlank { it.url.ifBlank { "New tab" } }) }
                val tab = _tabs.value.firstOrNull { it.session === session }
                if (tab != null && !tab.privateMode) updateHistoryTitle(tab.url, pageTitle)
                val prompt = _socialMediaDownloadPrompt.value
                if (tab != null && prompt != null && prompt.pageUrl == tab.url && pageTitle.isNotBlank() && !pageTitle.startsWith("http", true)) {
                    val cleanTitle = cleanMediaDisplayTitle(
                        pageTitle.removeSuffix(" - YouTube").removeSuffix(" | Facebook").removeSuffix(" • Instagram"),
                    )
                    if (cleanTitle.isNotBlank() && cleanTitle != "YouTube Video") {
                        _socialMediaDownloadPrompt.value = prompt.copy(title = cleanTitle)
                    }
                }
            }

            override fun onCrash(session: GeckoSession) {
                updateSession(session) {
                    it.copy(
                        loading = false,
                        errorMessage = "The web page crashed unexpectedly. Try reloading the page.",
                    )
                }
            }

            override fun onKill(session: GeckoSession) {
                updateSession(session) {
                    it.copy(
                        loading = false,
                        errorMessage = "The web page was closed because device memory was low. Try reloading.",
                    )
                }
            }
        })
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                if (_tabs.value.firstOrNull { it.session === session }?.id == _activeTabId.value) _autofillPrompt.value = null
                applySavedTextZoom(session, url)
                val tabId = _tabs.value.firstOrNull { it.session === session }?.id
                if (tabId != null) {
                    dismissedTranslationPages.removeAll { it.startsWith("$tabId|") }
                    if (_translationOffer.value?.tabId == tabId) _translationOffer.value = null
                }
                updateSession(session) {
                    it.copy(
                        url = url,
                        loading = true,
                        progress = 0,
                        pageLoadGeneration = it.pageLoadGeneration + 1,
                        detectedMedia = emptyList(),
                        errorMessage = null,
                        securityVerified = false,
                        securityException = false,
                    )
                }
            }
            override fun onProgressChange(session: GeckoSession, progress: Int) {
                updateSession(session) { it.copy(progress = progress) }
            }
            override fun onPageStop(session: GeckoSession, success: Boolean) {
                updateSession(session) { tab ->
                    val keepErrorMessage = if (tab.detectedMedia.isNotEmpty() || (tab.title.isNotBlank() && tab.title != "New tab" && tab.progress > 50)) {
                        null
                    } else if (!success && tab.errorMessage == null) {
                        "This page could not be loaded. Check the address or try again."
                    } else tab.errorMessage
                    tab.copy(
                        loading = false,
                        progress = 100,
                        errorMessage = keepErrorMessage,
                    )
                }
                refreshPrivacyStats()
            }

            override fun onSecurityChange(
                session: GeckoSession,
                securityInfo: GeckoSession.ProgressDelegate.SecurityInformation,
            ) {
                updateSession(session) {
                    it.copy(
                        securityVerified = securityInfo.isSecure && !securityInfo.isException,
                        securityException = securityInfo.isException,
                    )
                }
            }
        }
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny>? {
                if (Uri.parse(request.uri).scheme.equals("magnet", ignoreCase = true)) {
                    addTorrentMagnet(request.uri)
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                if (request.uri.contains(".xpi", ignoreCase = true) ||
                    (request.uri.contains("addons.mozilla.org", ignoreCase = true) && request.uri.contains("/downloads/file/", ignoreCase = true))
                ) {
                    installExtensionFromUrl(request.uri)
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                val intentAction = handleIntentUriNavigation(session, request.uri, getApplication<Application>())
                if (intentAction != null) {
                    return GeckoResult.fromValue(intentAction)
                }
                session.settings.setAllowJavascript(
                    siteSettingsPreferences.getBoolean(siteSettingKey("javascript_enabled", request.uri), _allowJavascript.value),
                )
                configureDesktopModeForUrl(session, request.uri)
                return null
            }

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                val parent = _tabs.value.firstOrNull { it.session === session }
                val host = Uri.parse(parent?.url.orEmpty()).host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.")
                if (host.isBlank() || !siteSettingsPreferences.getBoolean("popup_allowed.$host", false)) return null
                val desktopMode = parent?.desktopMode ?: defaultDesktopMode
                val newSession = createTabSession(privateMode = parent?.privateMode == true, desktopMode = desktopMode)
                return GeckoResult.fromValue(newSession)
            }

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: WebRequestError,
            ): GeckoResult<String>? {
                val tab = _tabs.value.firstOrNull { it.session === session }
                val scheme = uri?.let { runCatching { Uri.parse(it).scheme?.lowercase(Locale.ROOT) }.getOrNull() }
                if (scheme != null && scheme !in setOf("http", "https", "about", "data")) {
                    return null
                }
                if (tab != null) {
                    if (uri != null && tab.url.isNotBlank() && !BrowserMediaCoordinator.sameMediaPage(uri, tab.url)) {
                        return null
                    }
                    if (tab.detectedMedia.isNotEmpty() || (tab.progress > 50 && tab.title.isNotBlank() && tab.title != "New tab")) {
                        return null
                    }
                }
                val message = when (error.code) {
                    WebRequestError.ERROR_UNKNOWN_HOST -> "This website address could not be found."
                    WebRequestError.ERROR_OFFLINE -> "Espium is offline. Check your internet connection."
                    WebRequestError.ERROR_NET_TIMEOUT -> "The website took too long to respond."
                    WebRequestError.ERROR_CONNECTION_REFUSED -> "The website refused the connection."
                    WebRequestError.ERROR_SECURITY_SSL,
                    WebRequestError.ERROR_SECURITY_BAD_CERT,
                    WebRequestError.ERROR_BAD_HSTS_CERT -> "The secure connection could not be verified."
                    else -> "This page could not be loaded. Check the address or try again."
                }
                updateSession(session) { it.copy(loading = false, errorMessage = message) }
                return null
            }

            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                val pageUrl = url.orEmpty()
                val desktopMode = siteSettingsPreferences.getBoolean(siteSettingKey("desktop_mode", pageUrl), defaultDesktopMode)
                updateSession(session) { it.copy(url = pageUrl, desktopMode = desktopMode) }
                if (_tabs.value.firstOrNull { it.session === session }?.id == _activeTabId.value) {
                    _desktopMode.value = desktopMode
                }
                val tab = _tabs.value.firstOrNull { it.session === session }
                if (tab != null && !tab.privateMode) {
                    recordHistory(pageUrl, tab.title)
                }
                if (pageUrl.isNotBlank() && isYouTubeUrl(pageUrl) &&
                    _tabs.value.firstOrNull { it.session === session }?.id == _activeTabId.value
                ) {
                    cancelMediaPreparation()
                    _websiteVideoDownloadPrompt.value = null
                    _socialMediaDownloadPrompt.value = null
                }
            }
            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                updateSession(session) { it.copy(canGoBack = canGoBack) }
            }
            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                updateSession(session) { it.copy(canGoForward = canGoForward) }
            }
        }
        _tabs.value.forEach { it.session.setActive(false) }
        session.setActive(browserForeground)
        val tab = BrowserTab(nextId++, session, privateMode, desktopMode, lastViewedAt = System.currentTimeMillis())
        _tabs.value = _tabs.value + tab
        _activeTabId.value = tab.id
        _autofillPrompt.value = null
        return session
    }

    fun selectTab(id: Long) = this.coordinateSelectTab(id)
    fun closeExpiredTabs(maxAgeMillis: Long) = this.coordinateCloseExpiredTabs(maxAgeMillis)
    fun assignTabGroup(id: Long, groupName: String?) = this.coordinateAssignTabGroup(id, groupName)

    fun showDetectedMediaForActiveTab() = this.coordinateShowDetectedMediaForActiveTab()
    internal fun showWebsiteVideoDownloadPrompt(tab: BrowserTab, detectedItems: List<DetectedMedia>) = this.coordinateShowWebsiteVideoDownloadPrompt(tab, detectedItems)
    fun dismissWebsiteVideoDownloadPrompt() = this.coordinateDismissWebsiteVideoDownloadPrompt()
    fun downloadWebsiteVideoMedia(media: DetectedMedia) = this.coordinateDownloadWebsiteVideoMedia(media)
    fun downloadWebsiteHlsVariant(variant: HlsVariant) = this.coordinateDownloadWebsiteHlsVariant(variant)
    fun downloadWebsiteDashQuality(option: DashQualityOption) = this.coordinateDownloadWebsiteDashQuality(option)
    fun dismissDetectedMediaSelection() = this.coordinateDismissDetectedMediaSelection()
    fun openSharedMediaUrl(url: String) = this.coordinateOpenSharedMediaUrl(url)
    internal fun resolveSharedMediaStreams(pageUrl: String, tabId: Long) = this.coordinateResolveSharedMediaStreams(pageUrl, tabId)
    internal fun isDownloadableDirectMedia(media: DetectedMedia, pageUrl: String): Boolean = this.coordinateIsDownloadableDirectMedia(media, pageUrl)
    internal fun isDirectVideoMedia(media: DetectedMedia): Boolean = this.coordinateIsDirectVideoMedia(media)
    fun playInAppVideo(url: String, title: String) = this.coordinatePlayInAppVideo(url, title)
    fun dismissInAppPlayer() = this.coordinateDismissInAppPlayer()
    fun showSocialMediaDownloadPromptForTab() = this.coordinateShowSocialMediaDownloadPromptForTab()
    internal fun extractResolutionHeight(label: String): Int = this.coordinateExtractResolutionHeight(label)
    internal fun extractBitrateKbps(label: String): Int = this.coordinateExtractBitrateKbps(label)
    internal fun actualFormatBitrate(format: SocialMediaFormat): Long = this.coordinateActualFormatBitrate(format)
    fun buildAndShowSocialMediaPrompt(
        title: String,
        pageUrl: String,
        detectedMediaList: List<DetectedMedia> = emptyList(),
        hlsPrompt: HlsVariantPrompt? = null,
        dashPrompt: DashQualityPrompt? = null,
        thumbnailUrl: String? = null,
        sourceName: String? = null,
        isResolving: Boolean = false,
        resolutionMessage: String? = null,
        prepareAdaptiveStreams: Boolean = true,
    ) = this.coordinateBuildAndShowSocialMediaPrompt(title, pageUrl, detectedMediaList, hlsPrompt, dashPrompt, thumbnailUrl, sourceName, isResolving, resolutionMessage, prepareAdaptiveStreams)
    internal fun probeMediaSizeAsync(pageUrl: String, mediaUrl: String, privateMode: Boolean, requestReferer: String = "", requestHeadersJson: String = "") = this.coordinateProbeMediaSizeAsync(pageUrl, mediaUrl, privateMode, requestReferer, requestHeadersJson)
    fun dismissSocialMediaDownloadPrompt() = this.coordinateDismissSocialMediaDownloadPrompt()
    fun downloadSocialMediaFormat(prompt: SocialMediaDownloadPrompt, format: SocialMediaFormat) = this.coordinateDownloadSocialMediaFormat(prompt, format)
    internal fun startDirectMediaDownloadTask(
        fileName: String,
        mimeType: String,
        format: SocialMediaFormat,
        prompt: SocialMediaDownloadPrompt,
    ) = this.coordinateStartDirectMediaDownloadTask(fileName, mimeType, format, prompt)
    internal suspend fun executeStreamDownload(
        task: DownloadEntry,
        isPendingMediaStore: Boolean,
    ) = this.coordinateExecuteStreamDownload(task, isPendingMediaStore)

    fun requestOpenDownloads(category: String? = null) {
        _openDownloadsRequest.value = OpenDownloadsRequest(
            id = ++downloadsRequestSequence,
            category = category,
        )
    }

    fun defaultDownloadDestination(mimeType: String, fileName: String): String {
        val root = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "Downloads/Espium" else "App storage/Download/Espium"
        return "$root/${DownloadFileManager.espiumDownloadFolder(mimeType, fileName)}/$fileName"
    }

    fun updateTabPreview(id: Long, bitmap: Bitmap) = this.coordinateUpdateTabPreview(id, bitmap)
    fun setBrowserForeground(foreground: Boolean) = this.coordinateSetBrowserForeground(foreground)
    fun closeTab(id: Long) = this.coordinateCloseTab(id)
    fun closeAllTabs() = this.coordinateCloseAllTabs()

    fun navigate(input: String, searchEngine: SearchEngine = SearchEngine.ESPIUM, customSearchTemplate: String? = null) {
        navigationManager.navigate(input, searchEngine, customSearchTemplate)
    }

    internal fun loadWithMediaDetector(session: GeckoSession, url: String) = mediaDetectorManager.loadWithMediaDetector(session, url)
    private fun startMediaDetectorInstall() = mediaDetectorManager.startMediaDetectorInstall()

    fun downloadDetectedMedia(media: DetectedMedia, privateMode: Boolean) = this.coordinateDownloadDetectedMedia(media, privateMode)
    fun cancelMediaPreparation() = this.coordinateCancelMediaPreparation()
    fun prepareHlsDownload(media: DetectedMedia, privateMode: Boolean, websiteCornerFlow: Boolean = false, requestRefererOverride: String? = null, fallbackMediaCandidates: List<DetectedMedia> = emptyList(), fallbackDashCandidate: DetectedMedia? = null) = this.coordinatePrepareHlsDownload(media, privateMode, websiteCornerFlow, requestRefererOverride, fallbackMediaCandidates, fallbackDashCandidate)
    fun dismissHlsVariantPrompt() = this.coordinateDismissHlsVariantPrompt()
    fun chooseHlsVariant(
        prompt: HlsVariantPrompt,
        variant: HlsVariant,
        audio: HlsAudioVariant? = null,
        audioConversionBitrateKbps: Int = 0,
    ) = this.coordinateChooseHlsVariant(prompt, variant, audio, audioConversionBitrateKbps)
    fun cancelPendingHlsDownload() = this.coordinateCancelPendingHlsDownload()
    fun prepareDashDownload(media: DetectedMedia, privateMode: Boolean, websiteCornerFlow: Boolean = false, requestRefererOverride: String? = null) = this.coordinatePrepareDashDownload(media, privateMode, websiteCornerFlow, requestRefererOverride)
    fun cancelDashQualityPrompt() = this.coordinateCancelDashQualityPrompt()
    fun chooseDashQuality(
        prompt: DashQualityPrompt,
        video: DashQualityOption?,
        audio: DashQualityOption?,
        audioConversionBitrateKbps: Int = 0,
    ) = this.coordinateChooseDashQuality(prompt, video, audio, audioConversionBitrateKbps)
    fun cancelPendingDashDownload() = this.coordinateCancelPendingDashDownload()
    fun savePendingDashDownload(destination: Uri? = null) = this.coordinateSavePendingDashDownload(destination)
    fun savePendingHlsDownload(destination: Uri? = null) = this.coordinateSavePendingHlsDownload(destination)

    fun refreshPrivacyStats() = this.coordinateRefreshPrivacyStats()
    fun setTranslationEnabled(enabled: Boolean) = this.coordinateSetTranslationEnabled(enabled)
    fun dismissTranslationOffer() = this.coordinateDismissTranslationOffer()
    fun translateOfferedPage() = this.coordinateTranslateOfferedPage()
    fun restoreTranslatedPage(tabId: Long) = this.coordinateRestoreTranslatedPage(tabId)
    internal fun offerTranslationIfNeeded(
        session: GeckoSession,
        detected: TranslationsController.SessionTranslation.DetectedLanguages,
    ) = this.coordinateOfferTranslationIfNeeded(session, detected)

    fun openExternalUrl(url: String) {
        navigationManager.openExternalUrl(url)
    }

    internal fun isYouTubeUrl(url: String): Boolean {
        val host = runCatching { Uri.parse(url).host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.") }.getOrDefault("")
        return host == "youtu.be" || host.endsWith(".youtu.be") ||
            host == "youtube.com" || host.endsWith(".youtube.com") ||
            host == "youtube-nocookie.com" || host.endsWith(".youtube-nocookie.com") ||
            host == "youtube.googleapis.com" || host.endsWith(".youtube.googleapis.com") ||
            host == "googlevideo.com" || host.endsWith(".googlevideo.com")
    }

    internal fun siteSettingKey(name: String, url: String): String {
        val host = runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("")
            .lowercase(Locale.ROOT).removePrefix("www.")
        return "$name.$host"
    }

    fun goHome() = navigationManager.goHome()

    fun goBack() = navigationManager.goBack()

    fun goBackOrHome() = navigationManager.goBackOrHome()

    fun goForward() = navigationManager.goForward()

    fun reloadPage() = navigationManager.reloadPage()

    fun refreshOrStop() = navigationManager.refreshOrStop()

    fun toggleBookmark(url: String) = this.coordinateToggleBookmark(url)
    fun setTrackingProtectionEnabled(enabled: Boolean) = this.coordinateSetTrackingProtectionEnabled(enabled)
    fun setCookieBehavior(behavior: Int) = this.coordinateSetCookieBehavior(behavior)
    internal fun applyPrivacySettings(settings: BrowserPrivacySettings) = this.coordinateApplyPrivacySettings(settings)
    internal fun configurePrivacySettings(runtime: GeckoRuntime, settings: BrowserPrivacySettings) = this.coordinateConfigurePrivacySettings(runtime, settings)
    fun removeHistoryEntry(id: String) = this.coordinateRemoveHistoryEntry(id)
    fun removeHistoryEntries(ids: Set<String>) = this.coordinateRemoveHistoryEntries(ids)
    fun editHistoryEntry(id: String, title: String, url: String) = this.coordinateEditHistoryEntry(id, title, url)
    fun clearHistory() = this.coordinateClearHistory()
    fun clearHistorySince(startTimeMillis: Long) = this.coordinateClearHistorySince(startTimeMillis)

    fun setAskDownloadLocation(ask: Boolean) {
        viewModelScope.launch { repository.setAskDownloadLocation(ask) }
    }

    fun setTorrentStorageRoot(path: String) {
        if (torrentStorageOptions.none { it.directory == path }) return
        _torrentStorageRoot.value = path
        viewModelScope.launch { repository.setTorrentStorageRoot(path) }
    }

    fun completeBrowserFilePrompt(id: String, uris: List<Uri>) = this.coordinateCompleteBrowserFilePrompt(id, uris)
    fun dismissDownloadMessage() = this.coordinateDismissDownloadMessage()
    internal fun publishDownloads() = this.coordinatePublishDownloads()
    fun addTorrentMagnet(magnet: String) = this.coordinateAddTorrentMagnet(magnet)
    fun consumeOpenDownloadsRequest(request: Long) = this.coordinateConsumeOpenDownloadsRequest(request)
    fun addTorrentFile(uri: Uri) = this.coordinateAddTorrentFile(uri)
    internal fun toDownloadEntry(entry: TorrentDownloadEntry): DownloadEntry = this.coordinateToDownloadEntry(entry)

    internal fun receiveDownload(session: GeckoSession, response: WebResponse, detectedFormat: String? = null) = this.coordinateReceiveDownload(session, response, detectedFormat)
    fun cancelPendingDownload() = this.coordinateCancelPendingDownload()
    fun savePendingDownload(destination: Uri? = null) = this.coordinateSavePendingDownload(destination)

    fun pauseDownload(id: String) = this.coordinatePauseDownload(id)
    fun stopLiveRecording(id: String) = this.coordinateStopLiveRecording(id)
    fun resumeDownload(id: String) = this.coordinateResumeDownload(id)
    fun refreshDownloadUrl(id: String, newSourceUrl: String, newReferer: String = "", newHeadersJson: String = "") =
        this.coordinateRefreshDownloadUrl(id, newSourceUrl, newReferer, newHeadersJson)
    internal suspend fun persistCancelledDownload(entry: DownloadEntry) = this.coordinatePersistCancelledDownload(entry)

    internal suspend fun transferDownload(
        original: DownloadEntry,
        fallbackStream: InputStream?,
        mediaStorePending: Boolean,
    ) = transferDirectDownload(original, fallbackStream, mediaStorePending)

    internal suspend fun fetchGeckoRange(task: DownloadEntry, range: String): WebResponse = this.coordinateFetchGeckoRange(task, range)
    internal suspend fun fetchGeckoResource(
        url: String,
        privateMode: Boolean,
        referer: String,
        range: String? = null,
        requestHeadersJson: String = "",
    ): WebResponse = this.coordinateFetchGeckoResource(url, privateMode, referer, range, requestHeadersJson)
    internal suspend fun fetchGeckoResourceOnce(
        url: String,
        privateMode: Boolean,
        referer: String,
        range: String? = null,
        requestHeadersJson: String = "",
    ): WebResponse = this.coordinateFetchGeckoResourceOnce(url, privateMode, referer, range, requestHeadersJson)
    internal fun readBoundedMediaManifest(body: java.io.InputStream): String = this.coordinateReadBoundedMediaManifest(body)
    internal suspend fun fetchLiveHlsPlaylist(
        playlistUrl: String,
        task: DownloadEntry,
        referer: String,
        previous: HlsLivePlaylistSnapshot?,
    ): HlsLivePlaylistSnapshot = this.coordinateFetchLiveHlsPlaylist(playlistUrl, task, referer, previous)
    internal fun withoutHlsDeltaRequestParameters(url: String): String = this.coordinateWithoutHlsDeltaRequestParameters(url)
    internal fun parseHlsMediaPlaylist(text: String, baseUrl: String): HlsMediaPlaylist = this.coordinateParseHlsMediaPlaylist(text, baseUrl)
    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    internal suspend fun resolveDashClockOffsetUs(
        manifest: androidx.media3.exoplayer.dash.manifest.DashManifest,
        manifestUrl: String,
        privateMode: Boolean,
        referer: String,
        requestHeadersJson: String = "",
    ): Long = this.coordinateResolveDashClockOffsetUs(manifest, manifestUrl, privateMode, referer, requestHeadersJson)

    internal fun suppressNestedHlsVariants(session: GeckoSession, media: DetectedMedia, privateMode: Boolean) = this.coordinateSuppressNestedHlsVariants(session, media, privateMode)
    internal fun rememberSuppressedHlsVariantUrls(urls: Set<String>) = this.coordinateRememberSuppressedHlsVariantUrls(urls)
    internal fun isSuppressedHlsVariantUrl(url: String): Boolean = this.coordinateIsSuppressedHlsVariantUrl(url)

    internal suspend fun transferHlsDownload(original: DownloadEntry, mediaStorePending: Boolean) =
        transferHlsDownloadEngine(original, mediaStorePending)

    internal fun validateMediaOutput(file: File, requireVideo: Boolean, requireAudio: Boolean = false) {
        val extractor = android.media.MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val videoTracks = mutableSetOf<Int>()
            val audioTracks = mutableSetOf<Int>()
            val mediaTracks = mutableSetOf<Int>()
            for (index in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(index).getString(android.media.MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) videoTracks += index
                if (mime.startsWith("audio/")) audioTracks += index
                if (mime.startsWith("video/") || mime.startsWith("audio/")) mediaTracks += index
                extractor.selectTrack(index)
            }
            require(mediaTracks.isNotEmpty()) { "Final media output has no readable audio or video track." }
            require(!requireVideo || videoTracks.isNotEmpty()) { "Final media output has no readable video track." }
            require(!requireAudio || audioTracks.isNotEmpty()) { "Final media output has no readable audio track." }
            val samples = LongArray(extractor.trackCount)
            val lastTimestamp = mutableMapOf<Int, Long>()
            while (true) {
                val track = extractor.sampleTrackIndex
                if (track < 0) break
                require(extractor.sampleFlags and android.media.MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0) {
                    "Final live MPEG-TS file contains encrypted samples that can't be verified."
                }
                val timestamp = extractor.sampleTime
                require(timestamp >= 0L && timestamp >= (lastTimestamp[track] ?: -1L)) {
                    "Final live MPEG-TS file has invalid or decreasing sample timestamps."
                }
                require(extractor.sampleSize > 0L) { "Final live MPEG-TS file contains an empty sample." }
                samples[track]++
                lastTimestamp[track] = timestamp
                extractor.advance()
            }
            require(mediaTracks.any { samples[it] > 0L }) { "Final media output contains no audio or video samples." }
            require(!requireVideo || videoTracks.any { samples[it] > 0L }) { "Final media output contains no video samples." }
            require(!requireAudio || audioTracks.any { samples[it] > 0L }) { "Final media output contains no audio samples." }
        } finally {
            runCatching { extractor.release() }
        }
    }

    internal fun requireAvailableStorage(path: String, bytesNeeded: Long) {
        require(bytesNeeded >= 0L) { "Invalid output size" }
        val available = android.os.StatFs(path).availableBytes
        require(available >= bytesNeeded + LIVE_HLS_STORAGE_RESERVE_BYTES) {
            "Not enough free storage to safely finalize this recording. Free some space and retry."
        }
    }

    internal suspend fun transferLiveDashRecording(original: DownloadEntry, mediaStorePending: Boolean) =
        transferLiveDashRecordingEngine(original, mediaStorePending)

    internal suspend fun transferDashDownload(original: DownloadEntry, mediaStorePending: Boolean) =
        transferDashDownloadEngine(original, mediaStorePending)

    internal fun prepareResourceRange(resource: MediaResource, partial: File): ResourceRangeState {
        var existingBytes = partial.takeIf { it.exists() }?.length() ?: 0L
        if (resource.rangeLength != null && existingBytes > resource.rangeLength) {
            partial.delete()
            existingBytes = 0L
        }
        val baseStart = resource.rangeStart ?: 0L
        val absoluteStart = baseStart + existingBytes
        val shouldRequestRange = resource.rangeStart != null || existingBytes > 0L
        val end = resource.rangeLength?.let { baseStart + it - 1L }
        return ResourceRangeState(
            requestHeader = if (shouldRequestRange) "bytes=$absoluteStart-${end ?: ""}" else null,
            absoluteStart = absoluteStart,
            existingBytes = existingBytes,
            append = existingBytes > 0L,
            remainingBytes = resource.rangeLength?.minus(existingBytes),
        )
    }

    internal fun verifyPartialContentRange(response: WebResponse, state: ResourceRangeState, rangeLength: Long?) {
        val value = response.headers.entries.firstOrNull { it.key.equals("content-range", true) }?.value.orEmpty()
        val match = Regex("bytes\\s+(\\d+)-(\\d+)/(?:\\d+|\\*)", RegexOption.IGNORE_CASE).matchEntire(value)
            ?: throw java.io.IOException("Server returned HTTP 206 without a valid Content-Range")
        val returnedStart = match.groupValues[1].toLongOrNull()
            ?: throw java.io.IOException("Server returned an invalid Content-Range start")
        val returnedEnd = match.groupValues[2].toLongOrNull()
            ?: throw java.io.IOException("Server returned an invalid Content-Range end")
        if (returnedStart != state.absoluteStart) throw java.io.IOException("Server returned the wrong byte range")
        val expectedEnd = rangeLength?.let { (state.absoluteStart - state.existingBytes) + it - 1L }
        if (expectedEnd != null && returnedEnd != expectedEnd) throw java.io.IOException("Server returned an incomplete byte range")
        if (returnedEnd < returnedStart) throw java.io.IOException("Server returned an empty byte range")
    }

    internal fun fingerprintManifests(texts: List<String>): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        texts.forEach { value ->
            digest.update(value.toByteArray(Charsets.UTF_8))
            digest.update(0.toByte())
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(Locale.ROOT, byte.toInt() and 0xff) }
    }

    internal fun reconcileChunkManifest(task: DownloadEntry, kind: String, fingerprint: String): Boolean {
        val marker = File("${task.temporaryPath}.manifest.sha256")
        val existing = marker.takeIf { it.isFile }?.let { runCatching { it.readText() }.getOrNull() }
        if (existing == fingerprint) return false
        val hasSavedChunks = (0 until task.segmentCount.coerceAtLeast(0)).any { index ->
            val segment = if (kind == "hls") hlsSegmentFile(task, index) else dashSegmentFile(task, index)
            segment.exists() || File("${segment.absolutePath}.part").exists()
        }
        val reset = existing != null || hasSavedChunks
        if (reset) {
            if (kind == "hls") cleanupHlsParts(task) else cleanupDashParts(task)
        }
        val pending = File("${marker.absolutePath}.part")
        pending.writeText(fingerprint)
        marker.delete()
        if (!pending.renameTo(marker)) throw java.io.IOException("Couldn't store media manifest fingerprint for safe resume.")
        return reset
    }

    internal companion object {
        const val HLS_DOWNLOAD_MIME = "application/x-espium-hls"
        const val DASH_DOWNLOAD_MIME = "application/x-espium-dash"
        const val DEFAULT_HLS_PARALLEL_SEGMENTS = 16
        const val MAX_HLS_PARALLEL_SEGMENTS = 32
        const val HLS_MAX_PARALLEL_SEGMENTS = 16
        const val MAX_MEDIA_MANIFEST_BYTES = 4 * 1024 * 1024
        const val MAX_HLS_VARIANTS = 256
        const val MAX_SUPPRESSED_HLS_VARIANT_URLS = 512
        const val MAX_DASH_SEGMENTS = 30_000
        const val MAX_DASH_PERIODS = 64
        const val MAX_LIVE_HLS_DURATION_MS = 2L * 60L * 60L * 1_000L
        const val MAX_LIVE_HLS_BYTES = 2L * 1024L * 1024L * 1024L
        const val LIVE_HLS_STORAGE_RESERVE_BYTES = 32L * 1024L * 1024L
        const val MAX_LIVE_HLS_RETRIES = 5
        const val MAX_DETECTED_MEDIA = 256
        const val MAX_RESTORED_TABS = 50
        const val MAX_TABS = 100
        const val MEDIA_DETECTOR_URI = "resource://android/assets/espium_media_detector/"
        const val MEDIA_DETECTOR_ID = "media-detector@espium.browser"
        const val MEDIA_DETECTOR_NATIVE_APP = "espium.media"
        val DIRECT_MEDIA_FORMATS = setOf("MP4", "WebM", "MKV", "MOV", "AVI", "3GP", "MPEG", "OGV", "FLV", "WMV", "MP3", "M4A", "AAC", "OGG", "FLAC", "WAV", "VTT", "SRT")

        fun isMediaFragmentUrl(url: String): Boolean {
            val path = runCatching { Uri.parse(url).path.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
            return listOf(".m4s", ".cmfv", ".cmfa", ".fmp4").any { path.endsWith(it) } ||
                    Regex("""(?:^|[/_-])(?:seg(?:ment)?|chunk|fragment|init)(?:[-_.]|\d)[^/]*\.(?:mp4|m4v)$""").containsMatchIn(path)
        }

        fun mediaFormat(url: String, mimeType: String): String? {
            if (isMediaFragmentUrl(url)) return null
            val path = runCatching { Uri.parse(url).lastPathSegment.orEmpty().lowercase() }.getOrDefault("")
            val mime = mimeType.lowercase()
            return when {
                mime.contains("mpegurl") || path.endsWith(".m3u8") -> "HLS"
                mime.contains("dash+xml") || path.endsWith(".mpd") -> "DASH"
                mime.contains("webm") || path.endsWith(".webm") -> "WebM"
                mime.contains("mp3") || mime.contains("audio/mpeg") || path.endsWith(".mp3") -> "MP3"
                mime.contains("m4a") || mime.contains("audio/mp4") || path.endsWith(".m4a") -> "M4A"
                mime.contains("aac") || path.endsWith(".aac") -> "AAC"
                mime.contains("ogg") || path.endsWith(".ogg") || path.endsWith(".oga") -> "OGG"
                mime.contains("flac") || path.endsWith(".flac") -> "FLAC"
                mime.contains("wav") || path.endsWith(".wav") -> "WAV"
                mime.startsWith("video/mp4") || mime.contains("mp4") || path.endsWith(".mp4") || path.endsWith(".m4v") -> "MP4"
                mime.contains("matroska") || path.endsWith(".mkv") -> "MKV"
                mime.contains("quicktime") || path.endsWith(".mov") -> "MOV"
                mime.contains("msvideo") || mime == "video/avi" || path.endsWith(".avi") -> "AVI"
                mime.contains("3gpp") || path.endsWith(".3gp") || path.endsWith(".3g2") -> "3GP"
                mime == "video/mpeg" || listOf(".mpg", ".mpeg", ".mpe", ".mpv").any { path.endsWith(it) } -> "MPEG"
                mime == "video/ogg" || path.endsWith(".ogv") -> "OGV"
                mime.contains("x-flv") || path.endsWith(".flv") -> "FLV"
                mime.contains("x-ms-wmv") || path.endsWith(".wmv") -> "WMV"
                else -> null
            }
        }

    }

    internal fun registerDownloadCall(id: String, call: okhttp3.Call) {
        downloadCalls.computeIfAbsent(id) { ConcurrentHashMap.newKeySet() }.add(call)
    }

    internal fun unregisterDownloadCall(id: String, call: okhttp3.Call) {
        val calls = downloadCalls[id] ?: return
        calls.remove(call)
        if (calls.isEmpty()) downloadCalls.remove(id, calls)
    }

    internal fun registerDownloadBody(id: String, body: InputStream) {
        downloadBodies.computeIfAbsent(id) { ConcurrentHashMap.newKeySet() }.add(body)
    }

    internal fun unregisterDownloadBody(id: String, body: InputStream) {
        val bodies = downloadBodies[id] ?: return
        bodies.remove(body)
        if (bodies.isEmpty()) downloadBodies.remove(id, bodies)
    }

    fun removeDownloadFromHistory(id: String) = this.coordinateRemoveDownloadFromHistory(id)
    fun toggleDownload(id: String) = this.coordinateToggleDownload(id)
    fun deleteDownloadsFromDevice(entries: List<DownloadEntry>) = this.coordinateDeleteDownloadsFromDevice(entries)
    fun consumeDownloadDeleteApproval(requestId: Long) = this.coordinateConsumeDownloadDeleteApproval(requestId)
    fun completeDownloadDeleteApproval(approved: Boolean) = this.coordinateCompleteDownloadDeleteApproval(approved)
    internal suspend fun deleteEntriesDirectly(context: Context, entries: List<DownloadEntry>) = this.coordinateDeleteEntriesDirectly(context, entries)
    internal fun deleteDownloadedFile(context: Context, entry: DownloadEntry): Boolean = this.coordinateDeleteDownloadedFile(context, entry)
    internal fun findMediaStoreDeleteUri(context: Context, entry: DownloadEntry): Uri? = this.coordinateFindMediaStoreDeleteUri(context, entry)

    fun clearBrowsingData(
        clearHistory: Boolean = true,
        clearSiteData: Boolean = true,
        clearCache: Boolean = true,
        clearTabs: Boolean = true,
        clearSiteSettings: Boolean = true,
        historySince: Long = Long.MIN_VALUE,
    ) = this.coordinateClearBrowsingData(clearHistory, clearSiteData, clearCache, clearTabs, clearSiteSettings, historySince)

    fun dismissClearBrowsingDataMessage() = this.coordinateDismissClearBrowsingDataMessage()
    fun respondToSitePermissionPrompt(promptId: String, allow: Boolean) = this.coordinateRespondToSitePermissionPrompt(promptId, allow)
    fun refreshSavedSitePermissions() = this.coordinateRefreshSavedSitePermissions()
    fun revokeSitePermission(permission: GeckoSession.PermissionDelegate.ContentPermission) = this.coordinateRevokeSitePermission(permission)
    fun clearSiteData(host: String) = this.coordinateClearSiteData(host)
    fun resetAndroidPermissionDenial(denial: DeniedAndroidPermission) = this.coordinateResetAndroidPermissionDenial(denial)
    internal fun clearCustomSiteSettings(host: String? = null) = this.coordinateClearCustomSiteSettings(host)
    fun respondToAndroidPermissionPrompt(promptId: String, continueToSystemPrompt: Boolean) = this.coordinateRespondToAndroidPermissionPrompt(promptId, continueToSystemPrompt)
    fun completeAndroidPermissionRequest(results: Map<String, Boolean>) = this.coordinateCompleteAndroidPermissionRequest(results)
    internal fun rememberAndroidPermissionDenials(prompt: AndroidPermissionPrompt, permissions: List<String>) = this.coordinateRememberAndroidPermissionDenials(prompt, permissions)
    fun respondToMediaPermissionPrompt(promptId: String, allow: Boolean) = this.coordinateRespondToMediaPermissionPrompt(promptId, allow)
    internal fun requestSitePermission(
        session: GeckoSession,
        permission: GeckoSession.PermissionDelegate.ContentPermission,
    ): GeckoResult<Int> = this.coordinateRequestSitePermission(session, permission)
    internal fun requestAndroidPermissions(
        session: GeckoSession,
        requestedPermissions: Array<out String>?,
        callback: GeckoSession.PermissionDelegate.Callback,
    ) = this.coordinateRequestAndroidPermissions(session, requestedPermissions, callback)
    internal fun requestMediaPermission(
        session: GeckoSession,
        uri: String,
        video: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
        audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
        callback: GeckoSession.PermissionDelegate.MediaCallback,
    ) = this.coordinateRequestMediaPermission(session, uri, video, audio, callback)

    private fun recordHistory(url: String, title: String) {
        viewModelScope.launch { repository.recordVisit(url, title) }
    }

    private fun updateHistoryTitle(url: String, title: String) {
        viewModelScope.launch { repository.updateHistoryTitle(url, title) }
    }

    internal fun updateSession(session: GeckoSession, change: (BrowserTab) -> BrowserTab) {
        _tabs.value = _tabs.value.map { if (it.session === session) change(it) else it }
        val updatedTab = _tabs.value.firstOrNull { it.session === session } ?: return
        val selection = _detectedMediaSelection.value ?: return
        if (selection.tabId != updatedTab.id) return
        val items = updatedTab.detectedMedia.filter {
            (selection.targetVideoId.isBlank() || it.videoId == selection.targetVideoId) &&
                    !isMediaFragmentUrl(it.url) && !(it.format == "HLS" && isSuppressedHlsVariantUrl(it.url))
        }.sortedWith(compareByDescending<DetectedMedia> { it.height }.thenByDescending { it.sizeBytes ?: 0L })
        if (selection.items != items) _detectedMediaSelection.value = selection.copy(items = items)
    }

    internal var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null
    internal val wifiAutoPausedTaskIds = mutableSetOf<String>()

    internal fun setupNetworkMonitoring() = this.coordinateSetupNetworkMonitoring()
    internal fun pauseActiveDownloadsForWifi() = this.coordinatePauseActiveDownloadsForWifi()
    internal fun resumeAutoPausedDownloadsForWifi() = this.coordinateResumeAutoPausedDownloadsForWifi()
    internal fun cleanOrphanedCacheAndTempFiles() = this.coordinateCleanOrphanedCacheAndTempFiles()

    override fun onCleared() {
        networkCallback?.let { callback ->
            val connectivityManager = getApplication<Application>().getSystemService(Application.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            runCatching { connectivityManager?.unregisterNetworkCallback(callback) }
        }
        _pendingDownload.value?.response?.body?.let { runCatching { it.close() } }
        mediaSettingsPreferences.unregisterOnSharedPreferenceChangeListener(mediaSettingsListener)
        siteSettingsPreferences.unregisterOnSharedPreferenceChangeListener(siteSettingsListener)
        WebMediaPlaybackService.stop(getApplication())
        WebMediaPlaybackBridge.currentSession = null
        activeMediaSessions.clear()
        mediaPlaybackStates.clear()
        pendingSitePermission?.second?.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
        pendingAndroidPermission?.second?.reject()
        pendingMediaPermission?.second?.callback?.reject()
        pendingBrowserFilePrompt?.let { pending -> pending.result.complete(pending.prompt.dismiss()) }
        _tabs.value.forEach { if (it.session.isOpen) it.session.close() }
        super.onCleared()
    }
}

internal fun handleIntentUriNavigation(session: GeckoSession, uriString: String, context: Context): AllowOrDeny? {
    val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null

    if (scheme in setOf("http", "https", "about", "data", "blob", "javascript", "file")) {
        return null
    }

    if (scheme.equals("magnet", ignoreCase = true)) {
        return AllowOrDeny.DENY
    }

    if (scheme == "intent") {
        val fallbackUrl = extractIntentFallbackUrl(uriString)
        if (!fallbackUrl.isNullOrBlank()) {
            session.loadUri(fallbackUrl)
            return AllowOrDeny.DENY
        }
    }

    val intent = runCatching { android.content.Intent.parseUri(uriString, android.content.Intent.URI_INTENT_SCHEME) }.getOrNull()
    if (intent != null) {
        intent.addCategory(android.content.Intent.CATEGORY_BROWSABLE)
        intent.component = null
        intent.selector = null
        if (runCatching { context.startActivity(intent) }.isSuccess) {
            return AllowOrDeny.DENY
        }
    }

    return AllowOrDeny.DENY
}

internal fun extractIntentFallbackUrl(intentUriString: String): String? {
    val fallbackIndex = intentUriString.indexOf("S.browser_fallback_url=")
    if (fallbackIndex < 0) return null
    val substring = intentUriString.substring(fallbackIndex + "S.browser_fallback_url=".length)
    val end = substring.indexOf(';').takeIf { it >= 0 } ?: substring.length
    val encodedUrl = substring.substring(0, end)
    return runCatching { Uri.decode(encodedUrl) }
        .getOrNull()
        ?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
}
