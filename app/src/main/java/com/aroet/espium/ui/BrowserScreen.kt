@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.aroet.espium.ui

import androidx.compose.ui.draw.alpha
import com.aroet.espium.ui.browser.PrivacySettingsDialog
import com.aroet.espium.ui.browser.SiteSecurityDialog
import com.aroet.espium.ui.browser.SiteSettingsDialog

import com.aroet.espium.ui.settings.SettingsHome

import com.aroet.espium.ui.media.InAppVideoPlayerModal
import com.aroet.espium.ui.media.UniversalMediaDownloadBottomSheet
import com.aroet.espium.ui.media.WebsiteVideoDownloadBottomSheet
import com.aroet.espium.ui.media.showRewardedAd

import com.aroet.espium.ui.history.BookmarksOverview
import com.aroet.espium.ui.history.HistoryOverview

import com.aroet.espium.ui.common.SearchEngineIcon
import com.aroet.espium.ui.common.SEARCH_BAR_ENGINES
import com.aroet.espium.ui.common.searchEngineDisplayName
import com.aroet.espium.ui.browser.ClearBrowsingDataOptions
import com.aroet.espium.ui.home.HomePage
import com.aroet.espium.ui.home.FocusHomeColors
import com.aroet.espium.ui.home.TabOverview

import com.aroet.espium.ui.downloads.DownloadFilter
import com.aroet.espium.ui.downloads.DownloadSaveDialog
import com.aroet.espium.ui.downloads.DownloadSettingsDialog
import com.aroet.espium.ui.downloads.DownloadsOverview
import com.aroet.espium.ui.downloads.formatDownloadSize
import com.aroet.espium.ui.downloads.isRunningDownloadStatus
import com.aroet.espium.ui.downloads.openDownloadedFile

import com.aroet.espium.ui.downloads.defaultDownloadLocationLabel
import com.aroet.espium.ui.settings.SiteSettingsSwitchCard
import com.aroet.espium.ui.settings.settingsItemShape

import com.aroet.espium.ui.settings.AccessibilitySettingsPage
import com.aroet.espium.ui.settings.BrowserDownloadsSettingsPage
import com.aroet.espium.ui.settings.DefaultBrowserSettingsPage
import com.aroet.espium.ui.settings.HomepageSettingsPage
import com.aroet.espium.ui.settings.LanguageSettingsPage
import com.aroet.espium.ui.settings.TabSettingsPage

import com.aroet.espium.ui.settings.AddressesSettingsPage
import com.aroet.espium.ui.settings.AutofillSettingsPage
import com.aroet.espium.ui.settings.PaymentMethodsSettingsPage

import com.aroet.espium.ui.settings.MediaSettingsPage

import com.aroet.espium.ui.settings.AppearanceActionRow
import com.aroet.espium.ui.settings.AppearanceDivider
import com.aroet.espium.ui.settings.AppearanceSettingsPage
import com.aroet.espium.ui.settings.AppearanceSwitchRow
import com.aroet.espium.ui.settings.SearchPreferenceSwitch
import com.aroet.espium.ui.settings.SettingsCardGroup
import com.aroet.espium.ui.settings.SettingsGroupTitle

import android.app.Activity
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.IntentSenderRequest
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.runtime.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.animation.core.tween
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.core.content.FileProvider
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoSession
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.aroet.espium.browser.SocialMediaFormat
import com.aroet.espium.browser.SocialMediaDownloadPrompt
import com.aroet.espium.browser.SearchEngine
import com.aroet.espium.browser.SearchSuggestionService
import com.aroet.espium.browser.UnsplashWallpaper
import coil.compose.AsyncImage
import com.aroet.espium.browser.UnsplashWallpaperSource
import com.aroet.espium.browser.BrowserPrivacyStats
import com.aroet.espium.browser.BrowserTab
import com.aroet.espium.browser.BrowserAutofillPrompt
import com.aroet.espium.browser.TorrentStorageOption
import com.aroet.espium.browser.TorrentDownloadService
import com.aroet.espium.browser.TorrentProxyCredentialStore
import com.aroet.espium.browser.BrowserViewModel
import com.aroet.espium.browser.DetectedMedia
import com.aroet.espium.browser.DetectedMediaSelection
import com.aroet.espium.browser.HlsVariantPrompt
import com.aroet.espium.browser.DashQualityOption
import com.aroet.espium.browser.DashQualityPrompt
import com.aroet.espium.browser.WebsiteVideoDownloadPrompt
import com.aroet.espium.data.BrowserPrivacySettings
import com.aroet.espium.data.DeniedAndroidPermission
import com.aroet.espium.data.HistoryEntry
import com.aroet.espium.data.DownloadEntry
import com.aroet.espium.data.DownloadStatus
import com.aroet.espium.data.TorrentDownloadEntry
import com.aroet.espium.data.AddressProfile
import com.aroet.espium.data.AutofillRepository
import com.aroet.espium.data.PaymentCard
import com.aroet.espium.ui.theme.EspiumPalette
import com.aroet.espium.ui.theme.EspiumSpacing
import com.aroet.espium.R
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Calendar
import java.util.Locale
import kotlin.random.Random
import kotlinx.coroutines.delay

private val RECENT_SEARCH_WHITESPACE = Regex("\\s+")

private fun normalizeRecentSearchQuery(query: String): String =
    query.trim().replace(RECENT_SEARCH_WHITESPACE, " ")

private fun recentSearchKey(query: String): String =
    normalizeRecentSearchQuery(query).lowercase(Locale.ROOT)

private sealed interface SearchSuggestionItem {
    val id: String

    data class EngineSearch(
        val query: String,
        val engineName: String,
    ) : SearchSuggestionItem {
        override val id: String get() = "enginesearch:$query"
    }

    data class RecentSearch(
        val query: String,
    ) : SearchSuggestionItem {
        override val id: String get() = "recent:$query"
    }

    data class OnlineSuggestion(
        val suggestion: String,
        val engineName: String,
    ) : SearchSuggestionItem {
        override val id: String get() = "online:$suggestion"
    }

    data class HistoryItem(
        val title: String,
        val url: String,
    ) : SearchSuggestionItem {
        override val id: String get() = "history:$url"
    }

    data class BookmarkItem(
        val title: String,
        val url: String,
    ) : SearchSuggestionItem {
        override val id: String get() = "bookmark:$url"
    }

    data class ClipboardLink(
        val rawUrl: String,
        val host: String,
    ) : SearchSuggestionItem {
        override val id: String get() = "clipboard:$rawUrl"
    }

    data class AutoUrl(
        val rawQuery: String,
        val fullUrl: String,
    ) : SearchSuggestionItem {
        override val id: String get() = "autourl:$fullUrl"
    }
}

@Composable
private fun SearchOverlay(
    visible: Boolean,
    suggestionItems: List<SearchSuggestionItem>,
    focusHomeChrome: Boolean,
    onNavigate: (String) -> Unit,
    onPopulateAddress: (String) -> Unit,
    onRemoveRecentSearch: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = tween(180)),
        exit = fadeOut(animationSpec = tween(150)),
        modifier = modifier,
    ) {
        val bgColor = if (focusHomeChrome) FocusHomeColors.Surface else MaterialTheme.colorScheme.surface
        val textColor = if (focusHomeChrome) FocusHomeColors.Text else MaterialTheme.colorScheme.onSurface
        val mutedColor = if (focusHomeChrome) FocusHomeColors.Muted else MaterialTheme.colorScheme.onSurfaceVariant
        val chipBg = if (focusHomeChrome) FocusHomeColors.Chip else MaterialTheme.colorScheme.surfaceVariant

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(bgColor)
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { onDismiss() })
                },
        ) {
            if (suggestionItems.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 40.dp),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Text(
                        text = "Start typing to search or enter address",
                        style = MaterialTheme.typography.bodyMedium,
                        color = mutedColor,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .imePadding(),
                    contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp, start = 12.dp, end = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val hasRecentSearches = suggestionItems.any { it is SearchSuggestionItem.RecentSearch }
                    if (hasRecentSearches) {
                        item(key = "header_recent") {
                            Text(
                                text = "Recent searches",
                                style = MaterialTheme.typography.labelLarge,
                                color = mutedColor,
                                modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 4.dp),
                            )
                        }
                    }

                    items(
                        items = suggestionItems,
                        key = { it.id },
                    ) { item ->
                        when (item) {
                            is SearchSuggestionItem.EngineSearch -> {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onNavigate(item.query) }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Default.Search,
                                        contentDescription = null,
                                        tint = if (focusHomeChrome) FocusHomeColors.Accent else MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Text(
                                        text = "Search ${item.engineName} for ‘${item.query}’",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = textColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .padding(start = 12.dp)
                                            .weight(1f),
                                    )
                                    Icon(
                                        Icons.AutoMirrored.Filled.ArrowForward,
                                        contentDescription = null,
                                        tint = mutedColor,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }

                            is SearchSuggestionItem.RecentSearch -> {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onNavigate(item.query) }
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Default.History,
                                        contentDescription = null,
                                        tint = mutedColor,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Column(
                                        modifier = Modifier
                                            .padding(start = 12.dp)
                                            .weight(1f),
                                    ) {
                                        Text(
                                            text = item.query,
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = textColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    IconButton(
                                        onClick = { onPopulateAddress(item.query) },
                                        modifier = Modifier.size(36.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.NorthWest,
                                            contentDescription = "Fill in search bar",
                                            tint = mutedColor.copy(alpha = 0.75f),
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    IconButton(
                                        onClick = { onRemoveRecentSearch(item.query) },
                                        modifier = Modifier.size(36.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = "Remove recent search",
                                            tint = mutedColor.copy(alpha = 0.75f),
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }

                            is SearchSuggestionItem.OnlineSuggestion -> {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onNavigate(item.suggestion) }
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Default.Search,
                                        contentDescription = null,
                                        tint = mutedColor,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Column(
                                        modifier = Modifier
                                            .padding(start = 12.dp)
                                            .weight(1f),
                                    ) {
                                        Text(
                                            text = item.suggestion,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = textColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "Suggestion from ${item.engineName}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = mutedColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    IconButton(
                                        onClick = { onPopulateAddress(item.suggestion) },
                                        modifier = Modifier.size(36.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.NorthWest,
                                            contentDescription = "Fill in search bar",
                                            tint = mutedColor.copy(alpha = 0.75f),
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }

                            is SearchSuggestionItem.HistoryItem -> {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onNavigate(item.url) }
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Default.History,
                                        contentDescription = null,
                                        tint = mutedColor,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Column(
                                        modifier = Modifier
                                            .padding(start = 12.dp)
                                            .weight(1f),
                                    ) {
                                        Text(
                                            text = item.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = textColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = item.url,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = mutedColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }

                            is SearchSuggestionItem.BookmarkItem -> {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onNavigate(item.url) }
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Default.BookmarkBorder,
                                        contentDescription = null,
                                        tint = mutedColor,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Column(
                                        modifier = Modifier
                                            .padding(start = 12.dp)
                                            .weight(1f),
                                    ) {
                                        Text(
                                            text = item.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = textColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = item.url,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = mutedColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }

                            is SearchSuggestionItem.ClipboardLink -> {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onPopulateAddress(item.rawUrl) }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Default.Link,
                                        contentDescription = null,
                                        tint = if (focusHomeChrome) FocusHomeColors.Accent else MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Column(
                                        modifier = Modifier
                                            .padding(start = 12.dp)
                                            .weight(1f),
                                    ) {
                                        Text(
                                            text = "Fill link from clipboard",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = textColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = item.host.ifBlank { item.rawUrl },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = mutedColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }

                            is SearchSuggestionItem.AutoUrl -> {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onNavigate(item.fullUrl) }
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Default.Language,
                                        contentDescription = null,
                                        tint = mutedColor,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Column(
                                        modifier = Modifier
                                            .padding(start = 12.dp)
                                            .weight(1f),
                                    ) {
                                        Text(
                                            text = "Open ${item.fullUrl}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = textColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "Web address",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = mutedColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun extractClipboardWebAddress(rawText: String): String? {
    val text = rawText.trim()
    val candidate = Regex("https?://\\S+", RegexOption.IGNORE_CASE).find(text)?.value ?: text
    val cleaned = candidate.trim().trimEnd('.', ',', ';', '!', '?', ')', ']', '}', '"', '\'')
    val uri = runCatching { Uri.parse(cleaned) }.getOrNull() ?: return null
    return cleaned.takeIf {
        (uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) && !uri.host.isNullOrBlank()
    }
}

@Composable
fun BrowserScreen(model: BrowserViewModel = viewModel()) {
    val tabs by model.tabs.collectAsState()
    val activeId by model.activeTabId.collectAsState()
    val bookmarks by model.bookmarks.collectAsState()
    val history by model.history.collectAsState()
    val downloads by model.downloads.collectAsState()
    val openDownloadsRequest by model.openDownloadsRequest.collectAsState()
    val torrentDownloads by model.torrentDownloads.collectAsState()
    val askDownloadLocation by model.askDownloadLocation.collectAsState()
    val torrentStorageRoot by model.torrentStorageRoot.collectAsState()
    val pendingDownload by model.pendingDownload.collectAsState()
    com.aroet.espium.ui.browser.LongPressMenu(model)
    val hlsVariantPrompt by model.hlsVariantPrompt.collectAsState()
    val detectedMediaSelection by model.detectedMediaSelection.collectAsState()
    val mediaPreparation by model.mediaPreparation.collectAsState()
    val pendingHlsDownload by model.pendingHlsDownload.collectAsState()
    val dashQualityPrompt by model.dashQualityPrompt.collectAsState()
    val pendingDashDownload by model.pendingDashDownload.collectAsState()
    val socialMediaDownloadPrompt by model.socialMediaDownloadPrompt.collectAsState()
    val websiteVideoDownloadPrompt by model.websiteVideoDownloadPrompt.collectAsState()
    val activePlayerMedia by model.activePlayerMedia.collectAsState()
    val downloadMessage by model.downloadMessage.collectAsState()
    val downloadDeleteApproval by model.downloadDeleteApproval.collectAsState()
    val privacySettings by model.privacySettings.collectAsState()
    val allowJavascript by model.allowJavascript.collectAsState()
    val privacyStats by model.privacyStats.collectAsState()
    val translationOffer by model.translationOffer.collectAsState()
    val translatedTabIds by model.translatedTabIds.collectAsState()
    val autofillPrompt by model.autofillPrompt.collectAsState()
    val browserFilePrompt by model.browserFilePrompt.collectAsState()
    val desktopMode by model.desktopMode.collectAsState()
    val sitePermissionPrompt by model.sitePermissionPrompt.collectAsState()
    val androidPermissionPrompt by model.androidPermissionPrompt.collectAsState()
    val runtimePermissionLaunch by model.runtimePermissionLaunch.collectAsState()
    val mediaPermissionPrompt by model.mediaPermissionPrompt.collectAsState()
    val savedSitePermissions by model.savedSitePermissions.collectAsState()
    val deniedAndroidPermissions by model.deniedAndroidPermissions.collectAsState()
    val isClearingBrowsingData by model.isClearingBrowsingData.collectAsState()
    val clearBrowsingDataMessage by model.clearBrowsingDataMessage.collectAsState()
    val tab = tabs.firstOrNull { it.id == activeId }
    var address by remember(activeId, tab?.url) {
        mutableStateOf(TextFieldValue(displayAddressFor(tab?.url.takeUnless { it == "about:blank" }.orEmpty())))
    }
    var showTabs by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var showBookmarks by remember { mutableStateOf(false) }
    var showDownloads by remember { mutableStateOf(false) }
    var downloadsInitialFilter by remember { mutableStateOf<DownloadFilter>(DownloadFilter.ALL) }
    var showAddTorrent by remember { mutableStateOf(false) }
    var magnetInput by remember { mutableStateOf("") }
    var showPrivacySettings by remember { mutableStateOf(false) }
    var settingsCategory by remember { mutableStateOf<String?>(null) }
    var settingsQuery by remember { mutableStateOf("") }
    var showDownloadSettings by remember { mutableStateOf(false) }
    var showSitePermissions by remember { mutableStateOf(false) }
    var returnToSettingsAfterSiteSettings by remember { mutableStateOf(false) }
    var showClearBrowsingDataConfirmation by remember { mutableStateOf(false) }
    var pendingClearOptions by remember { mutableStateOf(ClearBrowsingDataOptions()) }
    var showSiteSecurityInfo by remember(activeId) { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var addressFocused by remember { mutableStateOf(false) }
    var tabPreviewView by remember { mutableStateOf<GeckoView?>(null) }
    var startupHandled by remember { mutableStateOf(false) }
    var startupRestoringLastTab by remember { mutableStateOf(false) }
    var pendingTabRestore by remember { mutableStateOf<List<String>?>(null) }
    val context = LocalContext.current
    val clipboardManager = remember(context) {
        context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
    }
    var clipboardAddress by remember { mutableStateOf<String?>(null) }
    DisposableEffect(clipboardManager, addressFocused) {
        if (!addressFocused || clipboardManager == null) {
            clipboardAddress = null
            onDispose { }
        } else {
            fun updateClipboardAddress() {
                clipboardAddress = runCatching {
                    clipboardManager.primaryClip
                        ?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)
                        ?.coerceToText(context)
                        ?.toString()
                        ?.let(::extractClipboardWebAddress)
                }.getOrNull()
            }
            val listener = android.content.ClipboardManager.OnPrimaryClipChangedListener {
                updateClipboardAddress()
            }
            clipboardManager.addPrimaryClipChangedListener(listener)
            updateClipboardAddress()
            onDispose {
                clipboardManager.removePrimaryClipChangedListener(listener)
                clipboardAddress = null
            }
        }
    }
    val siteSettingsPreferences = remember(context) { context.getSharedPreferences("browser_site_settings", android.content.Context.MODE_PRIVATE) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val homePreferences = remember(context) {
        context.getSharedPreferences("browser_home", android.content.Context.MODE_PRIVATE)
    }
    var homePreferencesRevision by remember { mutableIntStateOf(0) }
    val homepagePreferenceKeys = remember {
        setOf(
            "homepage_enabled", "homepage_destination", "homepage_custom_url", "wallpapers_enabled",
            "shortcuts_enabled", "saved_home_shortcuts", "privacy_report_enabled", "continue_enabled",
            "recently_visited_enabled", "opening_screen", "tab_layout", "close_tabs_after",
            "inactive_tabs_enabled", "tab_groups_enabled",
        )
    }
    val homePreferenceListener = remember(homePreferences) {
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in homepagePreferenceKeys || key == "tab_group_names") homePreferencesRevision++
        }
    }
    DisposableEffect(homePreferences) {
        homePreferences.registerOnSharedPreferenceChangeListener(homePreferenceListener)
        onDispose { homePreferences.unregisterOnSharedPreferenceChangeListener(homePreferenceListener) }
    }
    val homepageEnabled = remember(homePreferencesRevision) { homePreferences.getBoolean("homepage_enabled", true) }
    val homepageDestination = remember(homePreferencesRevision) { homePreferences.getString("homepage_destination", "espium") ?: "espium" }
    val homepageCustomUrl = remember(homePreferencesRevision) { homePreferences.getString("homepage_custom_url", "").orEmpty() }
    val wallpaperEnabled = remember(homePreferencesRevision) { homePreferences.getBoolean("wallpapers_enabled", false) }
    val shortcutsEnabled = remember(homePreferencesRevision) { homePreferences.getBoolean("shortcuts_enabled", true) }
    val privacyReportEnabled = remember(homePreferencesRevision) { homePreferences.getBoolean("privacy_report_enabled", true) }
    val continueEnabled = remember(homePreferencesRevision) { homePreferences.getBoolean("continue_enabled", true) }
    val recentlyVisitedEnabled = remember(homePreferencesRevision) { homePreferences.getBoolean("recently_visited_enabled", false) }
    val openingScreen = remember(homePreferencesRevision) { homePreferences.getString("opening_screen", "last_tab") ?: "last_tab" }
    val closeTabsAfter = remember(homePreferencesRevision) { homePreferences.getString("close_tabs_after", "never") ?: "never" }
    val inactiveTabsEnabled = remember(homePreferencesRevision) { homePreferences.getBoolean("inactive_tabs_enabled", true) }
    val tabGroupsEnabled = remember(homePreferencesRevision) { homePreferences.getBoolean("tab_groups_enabled", true) }
    val tabGroupNames = remember(homePreferencesRevision) { homePreferences.getStringSet("tab_group_names", emptySet()).orEmpty().toList().sorted() }
    val browserDownloadPreferences = remember(context) { context.getSharedPreferences("browser_download_settings", android.content.Context.MODE_PRIVATE) }
    val languagePreferences = remember(context) { context.getSharedPreferences("browser_language_settings", android.content.Context.MODE_PRIVATE) }
    val appearancePreferences = remember(context) { context.getSharedPreferences("browser_appearance", android.content.Context.MODE_PRIVATE) }
    val accessibilityPreferences = remember(context) { context.getSharedPreferences("browser_accessibility", android.content.Context.MODE_PRIVATE) }
    var appearancePreferencesRevision by remember { mutableIntStateOf(0) }
    val appearancePreferenceListener = remember(appearancePreferences) {
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> appearancePreferencesRevision++ }
    }
    DisposableEffect(appearancePreferences) {
        appearancePreferences.registerOnSharedPreferenceChangeListener(appearancePreferenceListener)
        onDispose { appearancePreferences.unregisterOnSharedPreferenceChangeListener(appearancePreferenceListener) }
    }
    val bottomToolbarEnabled = remember(appearancePreferencesRevision) { appearancePreferences.getBoolean("bottom_toolbar_enabled", true) }
    val autoHideBrowserBars = remember(appearancePreferencesRevision) { appearancePreferences.getBoolean("auto_hide_browser_bars", true) }
    val addressBarAtBottom = remember(appearancePreferencesRevision) { appearancePreferences.getBoolean("address_bar_bottom", true) }
    val showToolbarHome = remember(appearancePreferencesRevision) { appearancePreferences.getBoolean("toolbar_home", true) }
    val showToolbarBack = remember(appearancePreferencesRevision) { appearancePreferences.getBoolean("toolbar_back", true) }
    val showToolbarNewTab = remember(appearancePreferencesRevision) { appearancePreferences.getBoolean("toolbar_new_tab", true) }
    val showToolbarVideos = remember(appearancePreferencesRevision) { appearancePreferences.getBoolean("toolbar_videos", false) }
    val showToolbarTabs = remember(appearancePreferencesRevision) { appearancePreferences.getBoolean("toolbar_tabs", true) }
    val showToolbarMenu = remember(appearancePreferencesRevision) { appearancePreferences.getBoolean("toolbar_menu", true) }
    val showMenuItem: (String) -> Boolean = { key -> appearancePreferences.getBoolean("menu_$key", true) }
    var downloadPreferencesRevision by remember { mutableIntStateOf(0) }
    val downloadPreferenceListener = remember(browserDownloadPreferences) {
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> downloadPreferencesRevision++ }
    }
    DisposableEffect(browserDownloadPreferences) {
        browserDownloadPreferences.registerOnSharedPreferenceChangeListener(downloadPreferenceListener)
        onDispose { browserDownloadPreferences.unregisterOnSharedPreferenceChangeListener(downloadPreferenceListener) }
    }
    val autoOpenDownloads = remember(downloadPreferencesRevision) { browserDownloadPreferences.getBoolean("auto_open_completed", false) }
    val searchPreferences = remember(context) {
        context.getSharedPreferences("browser_search", android.content.Context.MODE_PRIVATE)
    }
    var searchEngine by remember(searchPreferences) {
        val savedEngine = searchPreferences.getString("default_engine", SearchEngine.GOOGLE.name)
            ?.let { saved -> SearchEngine.entries.firstOrNull { it.name == saved } }
        val customConfigured = !searchPreferences.getString("custom_engine_template", "").isNullOrBlank()
        mutableStateOf(savedEngine?.takeIf { it in SEARCH_BAR_ENGINES || (it == SearchEngine.CUSTOM && customConfigured) } ?: SearchEngine.GOOGLE)
    }
    var privateSearchEngine by remember(searchPreferences) {
        val savedEngine = searchPreferences.getString("private_engine", SearchEngine.GOOGLE.name)
            ?.let { saved -> SearchEngine.entries.firstOrNull { it.name == saved } }
        val customConfigured = !searchPreferences.getString("custom_engine_template", "").isNullOrBlank()
        mutableStateOf(savedEngine?.takeIf { it in SEARCH_BAR_ENGINES || (it == SearchEngine.CUSTOM && customConfigured) } ?: SearchEngine.GOOGLE)
    }
    var customEngineName by remember(searchPreferences) { mutableStateOf(searchPreferences.getString("custom_engine_name", "").orEmpty()) }
    var customSearchTemplate by remember(searchPreferences) { mutableStateOf(searchPreferences.getString("custom_engine_template", "")) }
    var customSuggestionTemplate by remember(searchPreferences) { mutableStateOf(searchPreferences.getString("custom_suggestion_template", "")) }
    var onlineSearchSuggestions by remember { mutableStateOf(emptyList<String>()) }
    val availableSearchEngines = remember(customSearchTemplate) {
        SEARCH_BAR_ENGINES + listOfNotNull(
            SearchEngine.CUSTOM.takeIf { !customSearchTemplate.isNullOrBlank() },
        )
    }
    val searchEngineForTab = if (tab?.privateMode == true) privateSearchEngine else searchEngine
    var suggestionPreferencesRevision by remember { mutableIntStateOf(0) }
    val searchPreferenceListener = remember(searchPreferences) {
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in setOf("show_browser_suggestions", "show_search_suggestions", "show_suggestions_private", "show_recent_searches", "suggest_history", "suggest_bookmarks", "suggest_clipboard", "suggest_voice_search", "autocomplete_urls", "recent_search_queries")) {
                suggestionPreferencesRevision++
            }
        }
    }
    DisposableEffect(searchPreferences) {
        searchPreferences.registerOnSharedPreferenceChangeListener(searchPreferenceListener)
        onDispose { searchPreferences.unregisterOnSharedPreferenceChangeListener(searchPreferenceListener) }
    }
    val browserSuggestionsEnabled = remember(suggestionPreferencesRevision) { searchPreferences.getBoolean("show_browser_suggestions", true) }
    val historySuggestionsEnabled = remember(suggestionPreferencesRevision) { searchPreferences.getBoolean("suggest_history", true) }
    val bookmarkSuggestionsEnabled = remember(suggestionPreferencesRevision) { searchPreferences.getBoolean("suggest_bookmarks", true) }
    val privateSuggestionsEnabled = remember(suggestionPreferencesRevision) { searchPreferences.getBoolean("show_suggestions_private", false) }
    val searchSuggestionsEnabled = remember(suggestionPreferencesRevision) { searchPreferences.getBoolean("show_search_suggestions", true) }
    val recentSearchesEnabled = remember(suggestionPreferencesRevision) { searchPreferences.getBoolean("show_recent_searches", true) }
    val clipboardSuggestionsEnabled = remember(suggestionPreferencesRevision) { searchPreferences.getBoolean("suggest_clipboard", false) }
    val voiceSearchEnabled = remember(suggestionPreferencesRevision) { searchPreferences.getBoolean("suggest_voice_search", true) }
    val autocompleteUrlsEnabled = remember(suggestionPreferencesRevision) { searchPreferences.getBoolean("autocomplete_urls", true) }
    var showSearchEngineMenu by remember { mutableStateOf(false) }
    val isHome = tab == null || tab.url.isBlank() || tab.url == "about:blank"
    val focusHomeChrome = isHome && tab?.privateMode != true &&
        !(homepageEnabled && homepageDestination == "bookmarks") &&
        MaterialTheme.colorScheme.background.luminance() < 0.5f
    var bottomChromeVisible by remember(tab?.id) { mutableStateOf(true) }
    val scrollTracker = remember(tab?.id) { BrowserChromeGestureTracker(context) }
    val chromeViewport = remember(tab?.id) { BrowserChromeViewport() }
    val currentPageScrollY = remember(tab?.id) { java.util.concurrent.atomic.AtomicInteger(0) }
    var pullRefreshInProgress by remember(tab?.id) { mutableStateOf(false) }
    var pullRefreshStartGeneration by remember(tab?.id) { mutableIntStateOf(tab?.pageLoadGeneration ?: 0) }
    val pullToRetryThresholdPx = with(LocalDensity.current) { 72.dp.toPx() }
    fun updateBottomChromeVisibility(visible: Boolean) {
        if (bottomChromeVisible != visible) bottomChromeVisible = visible
    }
    val chromeTouchHandler by rememberUpdatedState<(android.view.MotionEvent) -> Unit> { event ->
        val canHide = autoHideBrowserBars && !isHome && !addressFocused && !pullRefreshInProgress &&
                tab.errorMessage == null && !showMenu
        if (tabPreviewView?.shouldPinOnScreen() != true) {
            if (!canHide) updateBottomChromeVisibility(true)
            scrollTracker.onTouch(event, canHide, currentPageScrollY.get(), ::updateBottomChromeVisibility)
        }
    }
    val requestPullRefresh by rememberUpdatedState<() -> Boolean> {
        val currentTab = tab
        if (currentTab != null &&
            (currentTab.url.startsWith("http://", true) || currentTab.url.startsWith("https://", true)) &&
            !addressFocused && !pullRefreshInProgress
        ) {
            updateBottomChromeVisibility(true)
            pullRefreshStartGeneration = currentTab.pageLoadGeneration
            pullRefreshInProgress = true
            model.reloadPage()
            true
        } else false
    }
    DisposableEffect(tab?.id, tab?.session) {
        val session = tab?.session
        val scrollDelegate = object : GeckoSession.ScrollDelegate {
            override fun onScrollChanged(session: GeckoSession, scrollX: Int, scrollY: Int) {
                currentPageScrollY.set(scrollY.coerceAtLeast(0))
                // Geometry/DOM changes also emit these callbacks; never use them to toggle toolbars.
            }
        }
        session?.setScrollDelegate(scrollDelegate)
        onDispose {
            if (session?.scrollDelegate === scrollDelegate) session.setScrollDelegate(null)
        }
    }
    LaunchedEffect(tab?.id, addressFocused, isHome, addressBarAtBottom, autoHideBrowserBars, pullRefreshInProgress, showMenu, tab?.errorMessage) {
        if (addressFocused || !autoHideBrowserBars || pullRefreshInProgress || showMenu || tab?.errorMessage != null) {
            updateBottomChromeVisibility(true)
        }
    }
    LaunchedEffect(tab?.id, tab?.url) {
        currentPageScrollY.set(0)
        updateBottomChromeVisibility(true)
    }
    LaunchedEffect(tab?.id, tab?.pageLoadGeneration, tab?.loading, pullRefreshInProgress, pullRefreshStartGeneration) {
        if (pullRefreshInProgress && tab != null &&
            tab.pageLoadGeneration > pullRefreshStartGeneration && !tab.loading
        ) {
            pullRefreshInProgress = false
        }
    }
    fun isSearchQuery(input: String): Boolean {
        val value = input.trim()
        if (value.isEmpty() || value.startsWith("magnet:", true) || value.contains("://")) return false
        val host = runCatching { java.net.URI("https://$value").host }.getOrNull().orEmpty()
        return value.any(Char::isWhitespace) || host.isBlank() || (!host.contains('.') && host != "localhost")
    }
    fun recordSearchQuery(input: String) {
        val query = normalizeRecentSearchQuery(input)
        if (query.isBlank() || tab?.privateMode == true || !isSearchQuery(query)) return
        runCatching {
            val recent = org.json.JSONArray(searchPreferences.getString("recent_search_queries", "[]"))
            val previous = (0 until recent.length())
                .mapNotNull { recent.optString(it).takeIf(String::isNotBlank) }
                .map(::normalizeRecentSearchQuery)
            val updated = (listOf(query) + previous.filterNot { recentSearchKey(it) == recentSearchKey(query) })
                .distinctBy(::recentSearchKey)
                .take(30)
            searchPreferences.edit()
                .putString("recent_search_queries", org.json.JSONArray(updated).toString())
                .apply()
        }
    }
    fun removeRecentSearchQuery(queryToRemove: String) {
        val keyToRemove = recentSearchKey(queryToRemove)
        runCatching {
            val recent = org.json.JSONArray(searchPreferences.getString("recent_search_queries", "[]"))
            val previous = (0 until recent.length())
                .mapNotNull { recent.optString(it).takeIf(String::isNotBlank) }
                .map(::normalizeRecentSearchQuery)
            val updated = previous.filterNot { recentSearchKey(it) == keyToRemove }
            searchPreferences.edit()
                .putString("recent_search_queries", org.json.JSONArray(updated).toString())
                .apply()
            suggestionPreferencesRevision++
        }
    }
    fun navigateAddress(input: String) {
        recordSearchQuery(input)
        model.navigate(input, searchEngineForTab, customSearchTemplate?.takeIf { it.isNotBlank() })
    }
    fun createConfiguredTab(privateMode: Boolean = false) {
        val customUrl = homepageCustomUrl.trim()
        if (!privateMode && homepageEnabled && homepageDestination == "custom" && (customUrl.startsWith("https://", true) || customUrl.startsWith("http://", true))) {
            model.createTab(url = customUrl)
        } else {
            model.createTab(privateMode = privateMode)
        }
    }
    fun openTabOverview() {
        val previewView = tabPreviewView
        val previewTabId = activeId
        if (previewView != null && previewTabId != 0L) {
            runCatching { previewView.capturePixels() }.onSuccess { capture ->
                capture.accept(
                    { bitmap ->
                        if (bitmap != null) {
                            val scale = minOf(1f, 360f / bitmap.width, 560f / bitmap.height)
                            val preview = if (scale < 1f) {
                                val scaled = Bitmap.createScaledBitmap(
                                    bitmap,
                                    (bitmap.width * scale).toInt().coerceAtLeast(1),
                                    (bitmap.height * scale).toInt().coerceAtLeast(1),
                                    true,
                                )
                                if (scaled !== bitmap) {
                                    runCatching { bitmap.recycle() }
                                }
                                scaled
                            } else bitmap
                            model.updateTabPreview(previewTabId, preview)
                        }
                    },
                    { /* Keep the last preview if GeckoView cannot capture this page. */ },
                )
            }
        }
        showTabs = true
    }
    fun dismissTabOverview() {
        if (tabs.isEmpty()) createConfiguredTab()
        showTabs = false
    }
    val focus = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val runtimePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
        onResult = model::completeAndroidPermissionRequest,
    )
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
        onResult = { /* The user can change this later in Android settings. */ },
    )
    val downloadDeleteApprovalLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        model.completeDownloadDeleteApproval(result.resultCode == Activity.RESULT_OK)
    }
    LaunchedEffect(downloadDeleteApproval?.requestId) {
        downloadDeleteApproval?.let { request ->
            model.consumeDownloadDeleteApproval(request.requestId)
            runCatching {
                downloadDeleteApprovalLauncher.launch(
                    IntentSenderRequest.Builder(request.intentSender).build(),
                )
            }.onFailure {
                model.completeDownloadDeleteApproval(approved = false)
            }
        }
    }
    val hasActiveDownloads = downloads.any {
        isRunningDownloadStatus(it.status)
    } || torrentDownloads.any {
        it.status in setOf(DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED, DownloadStatus.METADATA, DownloadStatus.SEEDING)
    }
    LaunchedEffect(hasActiveDownloads) {
        if (
            hasActiveDownloads &&
            android.os.Build.VERSION.SDK_INT >= 33 &&
            browserDownloadPreferences.getBoolean("show_progress_notifications", true) &&
            androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.POST_NOTIFICATIONS,
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    var activeBrowserFilePromptId by remember { mutableStateOf<String?>(null) }
    val singleFilePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        activeBrowserFilePromptId?.let { model.completeBrowserFilePrompt(it, listOfNotNull(uri)) }
        activeBrowserFilePromptId = null
    }
    val multipleFilePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        activeBrowserFilePromptId?.let { model.completeBrowserFilePrompt(it, uris) }
        activeBrowserFilePromptId = null
    }
    val folderPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        activeBrowserFilePromptId?.let { model.completeBrowserFilePrompt(it, listOfNotNull(uri)) }
        activeBrowserFilePromptId = null
    }
    LaunchedEffect(browserFilePrompt?.id) {
        browserFilePrompt?.let { prompt ->
            activeBrowserFilePromptId = prompt.id
            when {
                prompt.folder -> folderPickerLauncher.launch(null)
                prompt.multiple -> multipleFilePickerLauncher.launch(prompt.mimeTypes.ifEmpty { listOf("*/*") }.toTypedArray())
                else -> singleFilePickerLauncher.launch(prompt.mimeTypes.ifEmpty { listOf("*/*") }.toTypedArray())
            }
        }
    }
    val voiceSearchLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { query ->
                address = TextFieldValue(query)
                navigateAddress(query)
                focus.clearFocus()
                keyboardController?.hide()
            }
        }
    }
    val createDocumentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            val flags = result.data?.flags ?: 0
            val persistableFlags = flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            if (persistableFlags != 0) {
                @android.annotation.SuppressLint("WrongConstant")
                fun retainCreatedDocumentPermission() {
                    context.contentResolver.takePersistableUriPermission(uri, persistableFlags)
                }
                runCatching(::retainCreatedDocumentPermission)
            }
            when {
                pendingDashDownload != null -> model.savePendingDashDownload(uri)
                pendingHlsDownload != null -> model.savePendingHlsDownload(uri)
                else -> model.savePendingDownload(uri)
            }
            showDownloads = true
        } else when {
            pendingDashDownload != null -> model.cancelPendingDashDownload()
            pendingHlsDownload != null -> model.cancelPendingHlsDownload()
            else -> model.cancelPendingDownload()
        }
    }
    val torrentFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            model.addTorrentFile(uri)
            showDownloads = true
        }
    }
    LaunchedEffect(runtimePermissionLaunch?.id) {
        runtimePermissionLaunch?.let { runtimePermissionLauncher.launch(it.permissions.toTypedArray()) }
    }
    BackHandler(enabled = addressFocused || showHistory || showBookmarks || showDownloads || showPrivacySettings || detectedMediaSelection != null || showTabs || !isHome) {
        when {
            addressFocused -> {
                addressFocused = false
                focus.clearFocus()
                keyboardController?.hide()
            }
            showHistory -> showHistory = false
            showBookmarks -> showBookmarks = false
            showDownloads -> showDownloads = false
            showPrivacySettings -> if (settingsCategory != null) settingsCategory = null else showPrivacySettings = false
            detectedMediaSelection != null -> model.dismissDetectedMediaSelection()
            showTabs -> dismissTabOverview()
            !isHome -> model.goBackOrHome()
        }
    }
    DisposableEffect(lifecycleOwner, homePreferences, startupHandled, openingScreen, homepageEnabled, homepageDestination, homepageCustomUrl, closeTabsAfter) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                homePreferences.edit().putLong("last_background_at", System.currentTimeMillis()).apply()
            } else if (event == Lifecycle.Event.ON_START && startupHandled && openingScreen == "after_four_hours") {
                val lastBackground = homePreferences.getLong("last_background_at", 0L)
                val awayForFourHours = lastBackground > 0L && System.currentTimeMillis() - lastBackground >= 4L * 60L * 60L * 1000L
                if (awayForFourHours && homepageEnabled) {
                    if (homepageDestination == "custom" && homepageCustomUrl.isNotBlank()) model.navigate(homepageCustomUrl)
                    else model.goHome()
                }
            }
            if (event == Lifecycle.Event.ON_START && closeTabsAfter != "never") {
                model.closeExpiredTabs(closeTabsAfter.toTabAgeMillis())
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(activeId, isHome, openingScreen) {
        if (!startupHandled && activeId != 0L) {
            startupHandled = true
            if (isHome) {
                val lastUrl = homePreferences.getString("last_tab_url", "").orEmpty()
                val lastBackground = homePreferences.getLong("last_background_at", 0L)
                val inactiveForFourHours = lastBackground > 0L && System.currentTimeMillis() - lastBackground >= 4L * 60L * 60L * 1000L
                val openHomepage = openingScreen == "homepage" || (openingScreen == "after_four_hours" && inactiveForFourHours)
                if (openHomepage && homepageEnabled && homepageDestination == "custom" && homepageCustomUrl.isNotBlank()) {
                    model.navigate(homepageCustomUrl)
                } else if (!openHomepage) {
                    val savedTabs = runCatching {
                        val stored = org.json.JSONArray(homePreferences.getString("regular_tabs", "[]"))
                        (0 until stored.length()).mapNotNull { index ->
                            stored.optJSONObject(index)?.optString("url")
                                ?.takeIf { it.startsWith("https://", true) || it.startsWith("http://", true) }
                        }
                    }.getOrDefault(emptyList())
                    if (savedTabs.isNotEmpty()) {
                        startupRestoringLastTab = true
                        pendingTabRestore = savedTabs
                        model.restoreRegularTabs(
                            savedTabs,
                            homePreferences.getInt("selected_regular_tab", 0),
                        )
                    } else if (lastUrl.startsWith("https://", true) || lastUrl.startsWith("http://", true)) {
                        startupRestoringLastTab = true
                        model.navigate(lastUrl)
                    }
                }
            }
        }
    }
    LaunchedEffect(tabs, pendingTabRestore) {
        val expected = pendingTabRestore ?: return@LaunchedEffect
        val loadedUrls = tabs.mapNotNull { tab ->
            tab.url.takeIf { it.startsWith("https://", true) || it.startsWith("http://", true) }
        }.toMutableList()
        val allRestored = expected.all { expectedUrl -> loadedUrls.remove(expectedUrl) }
        if (allRestored) pendingTabRestore = null
    }
    LaunchedEffect(tabs, activeId, startupHandled, pendingTabRestore) {
        if (!startupHandled || pendingTabRestore != null) return@LaunchedEffect
        val regularTabs = tabs.filter { tab ->
            !tab.privateMode && (tab.url.startsWith("https://", true) || tab.url.startsWith("http://", true))
        }
        val selectedIndex = regularTabs.indexOfFirst { it.id == activeId }.coerceAtLeast(0)
        val savedTabs = org.json.JSONArray().apply {
            regularTabs.forEach { tab -> put(org.json.JSONObject().put("url", tab.url)) }
        }
        homePreferences.edit()
            .putString("regular_tabs", savedTabs.toString())
            .putInt("selected_regular_tab", selectedIndex)
            .apply()
    }
    LaunchedEffect(tab?.id, tab?.url, tab?.privateMode, startupHandled) {
        val currentUrl = tab?.url.orEmpty()
        if (startupHandled && tab != null && tab.privateMode.not() && (!startupRestoringLastTab || currentUrl.isNotBlank())) {
            val resumableUrl = currentUrl.takeIf { it.startsWith("https://", true) || it.startsWith("http://", true) }.orEmpty()
            homePreferences.edit().putString("last_tab_url", resumableUrl).apply()
            if (currentUrl.isNotBlank()) startupRestoringLastTab = false
        }
    }
    LaunchedEffect(isHome) {
        if (isHome) model.refreshPrivacyStats()
    }
    LaunchedEffect(downloadMessage) {
        downloadMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
            model.dismissDownloadMessage()
        }
    }
    LaunchedEffect(openDownloadsRequest) {
        val req = openDownloadsRequest
        if (req != null && req.id != 0L) {
            downloadsInitialFilter = when (req.category?.lowercase(Locale.ROOT)) {
                "video", "videos" -> DownloadFilter.VIDEO
                "audio", "music", "mp3" -> DownloadFilter.AUDIO
                else -> DownloadFilter.ALL
            }
            showDownloads = true
            model.consumeOpenDownloadsRequest(req.id)
        }
    }
    var previousDownloadStates by remember { mutableStateOf<Map<String, String>?>(null) }
    LaunchedEffect(downloads, autoOpenDownloads) {
        val prior = previousDownloadStates
        if (prior != null && autoOpenDownloads) {
            val activeStatuses = setOf(
                DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING, DownloadStatus.METADATA,
                DownloadStatus.PAUSED, DownloadStatus.CONNECTING, DownloadStatus.WAITING_FOR_SEGMENTS,
                DownloadStatus.RECORDING, DownloadStatus.RECONNECTING, DownloadStatus.FINALIZING,
                DownloadStatus.CONVERTING_AUDIO,
            )
            downloads.filter { entry -> entry.status == DownloadStatus.COMPLETED && prior[entry.id] in activeStatuses }
                .forEach { openDownloadedFile(context, it) }
        }
        previousDownloadStates = downloads.associate { it.id to it.status }
    }

    translationOffer?.takeIf { it.tabId == activeId }?.let { offer ->
        val displayLocale = LocalConfiguration.current.locales[0]
        val sourceName = Locale.forLanguageTag(offer.fromLanguage).getDisplayLanguage(displayLocale).ifBlank { offer.fromLanguage }
        val targetName = Locale.forLanguageTag(offer.toLanguage).getDisplayLanguage(displayLocale).ifBlank { offer.toLanguage }
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.Translate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Translate from $sourceName to $targetName?",
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = model::translateOfferedPage) {
                        Text("Translate")
                    }
                    IconButton(
                        onClick = model::dismissTranslationOffer,
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Dismiss",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }

    if (showAddTorrent) {
        AlertDialog(
            onDismissRequest = { showAddTorrent = false },
            title = { Text("Add torrent") },
            text = {
                Column {
                    OutlinedTextField(value = magnetInput, onValueChange = { magnetInput = it },
                        label = { Text("Magnet link") }, placeholder = { Text("magnet:?xt=urn:btih:…") }, singleLine = true)
                    TextButton(onClick = {
                        showAddTorrent = false
                        torrentFileLauncher.launch(arrayOf("application/x-bittorrent", "application/octet-stream", "*/*"))
                    }) {
                        Icon(Icons.Default.FolderOpen, null, Modifier.padding(end = 8.dp))
                        Text("Choose .torrent file")
                    }
                    Text("Torrent data is saved in Espium app storage under Downloads/Espium/Torrents.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                TextButton(enabled = magnetInput.trim().startsWith("magnet:", true), onClick = {
                    model.addTorrentMagnet(magnetInput.trim())
                    magnetInput = ""
                    showAddTorrent = false
                    showDownloads = true
                }) { Text("Add magnet") }
            },
            dismissButton = { TextButton(onClick = { showAddTorrent = false }) { Text("Cancel") } },
        )
    }

    if (showHistory) {
        HistoryOverview(
            history = history,
            onOpen = { entry -> model.navigate(entry.url); showHistory = false },
            onDeleteSelected = model::removeHistoryEntries,
            onDismiss = { showHistory = false },
        )
    } else if (showBookmarks) {
        BookmarksOverview(
            bookmarks = bookmarks,
            onOpen = { url -> model.navigate(url); showBookmarks = false },
            onRemove = model::toggleBookmark,
            onDismiss = { showBookmarks = false },
        )
    } else if (showDownloads) {
        DownloadsOverview(
            downloads = downloads,
            torrentDownloads = torrentDownloads,
            initialFilter = downloadsInitialFilter,
            onOpen = { openDownloadedFile(context, it) },
            onToggleDownload = model::toggleDownload,
            onStopRecording = model::stopLiveRecording,
            onRemoveFromHistory = model::removeDownloadFromHistory,
            onDeleteSelected = model::deleteDownloadsFromDevice,
            onSettings = { showDownloadSettings = true },
            onAddTorrent = { showAddTorrent = true },
            onPauseResumeTorrents = {
                if (torrentDownloads.any { it.status in setOf(DownloadStatus.DOWNLOADING, DownloadStatus.METADATA, DownloadStatus.SEEDING, DownloadStatus.QUEUED) }) TorrentDownloadService.pauseAll(context)
                else TorrentDownloadService.resumeAll(context)
            },
            onDismiss = { showDownloads = false },
        )
    } else if (showPrivacySettings) {
        SettingsHome(
            category = settingsCategory,
            query = settingsQuery,
            homepagePreferences = homePreferences,
            browserDownloadPreferences = browserDownloadPreferences,
            languagePreferences = languagePreferences,
            appearancePreferences = appearancePreferences,
            searchPreferences = searchPreferences,
            homePreferencesForAppearance = homePreferences,
            browserViewModel = model,
            onTranslateEnabledChange = model::setTranslationEnabled,
            accessibilityPreferences = accessibilityPreferences,
            onDefaultTextZoomChange = model::setDefaultTextZoom,
            onAutomaticFontSizeChange = model::setAutomaticFontSizeAdjustment,
            onForceEnableZoomChange = model::setForceEnableZoom,
            onFontInflationChange = model::setFontInflationEnabled,
            currentSiteHost = Uri.parse(tab?.url).host.orEmpty(),
            onSiteTextZoomChange = model::setSiteTextZoom,
            askDownloadLocation = askDownloadLocation,
            searchEngine = searchEngine,
            privateSearchEngine = privateSearchEngine,
            customEngineName = customEngineName,
            customSearchTemplate = customSearchTemplate,
            customSuggestionTemplate = customSuggestionTemplate,
            availableSearchEngines = availableSearchEngines,
            onSaveCustomEngine = { name, template ->
                customEngineName = name
                customSearchTemplate = template
                searchPreferences.edit().putString("custom_engine_name", name).putString("custom_engine_template", template).apply()
            },
            onSaveCustomSuggestionTemplate = { template ->
                customSuggestionTemplate = template
                searchPreferences.edit().putString("custom_suggestion_template", template).apply()
            },
            onRemoveCustomEngine = {
                customEngineName = ""
                customSearchTemplate = null
                customSuggestionTemplate = null
                searchPreferences.edit().remove("custom_engine_name").remove("custom_engine_template").remove("custom_suggestion_template").apply()
                if (searchEngine == SearchEngine.CUSTOM) { searchEngine = SearchEngine.GOOGLE; searchPreferences.edit().putString("default_engine", searchEngine.name).apply() }
                if (privateSearchEngine == SearchEngine.CUSTOM) { privateSearchEngine = SearchEngine.BRAVE; searchPreferences.edit().putString("private_engine", privateSearchEngine.name).apply() }
            },
            onSearchEngineChange = { engine ->
                searchEngine = engine
                searchPreferences.edit().putString("default_engine", engine.name).apply()
            },
            onPrivateSearchEngineChange = { engine ->
                privateSearchEngine = engine
                searchPreferences.edit().putString("private_engine", engine.name).apply()
            },
            onOpenUrl = { url ->
                showPrivacySettings = false
                settingsCategory = null
                model.navigate(url)
            },
            onAskDownloadLocationChange = model::setAskDownloadLocation,
            onQueryChange = { settingsQuery = it },
            onCategorySelected = { selected ->
                when (selected) {
                    "Site settings" -> {
                        model.refreshSavedSitePermissions()
                        settingsCategory = null
                        showPrivacySettings = false
                        returnToSettingsAfterSiteSettings = true
                        showSitePermissions = true
                    }
                    "Clear browsing data" -> {
                        pendingClearOptions = ClearBrowsingDataOptions()
                        settingsCategory = null
                        showPrivacySettings = false
                        showClearBrowsingDataConfirmation = true
                    }
                    else -> settingsCategory = selected
                }
            },
            onBack = { if (settingsCategory != null) settingsCategory = null else showPrivacySettings = false },
        )
    } else {
        val addressBarContent: @Composable () -> Unit = {
            Row(
                Modifier.fillMaxWidth().padding(
                    horizontal = if (addressBarAtBottom) 8.dp else 6.dp,
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = address,
                    onValueChange = { address = it },
                    // Home has its own search box, so the bar stays invisible there until tapped.
                    modifier = Modifier.weight(1f).height(48.dp).alpha(if (isHome && !addressFocused) 0f else 1f).semantics {
                        contentDescription = "Address and search"
                    }.onFocusChanged {
                        if (it.isFocused && !addressFocused) address = address.copy(selection = TextRange(0, address.text.length))
                        addressFocused = it.isFocused
                    },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                    keyboardActions = KeyboardActions(onGo = {
                        navigateAddress(address.text)
                        focus.clearFocus()
                        keyboardController?.hide()
                    }),
                    decorationBox = { innerTextField ->
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            val searchShape = RoundedCornerShape(26.dp)
                            Surface(
                                modifier = Modifier.fillMaxWidth().height(48.dp),
                                shape = searchShape,
                                border = if (addressFocused) androidx.compose.foundation.BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
                                color = if (tab?.privateMode == true) androidx.compose.ui.graphics.Color(0xFF7E57C2).copy(alpha = .28f) else if (focusHomeChrome) FocusHomeColors.Surface else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f),
                                tonalElevation = 0.dp,
                            ) {}
                            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 48.dp) {
                                Row(
                                    Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (addressFocused) {
                                        SearchEnginePicker(
                                            engine = searchEngineForTab,
                                            engines = SEARCH_BAR_ENGINES,
                                            expanded = showSearchEngineMenu,
                                            onExpandedChange = { showSearchEngineMenu = it },
                                            onSelect = {
                                                if (tab?.privateMode == true) {
                                                    privateSearchEngine = it
                                                    searchPreferences.edit().putString("private_engine", it.name).apply()
                                                } else {
                                                    searchEngine = it
                                                    searchPreferences.edit().putString("default_engine", it.name).apply()
                                                }
                                                showSearchEngineMenu = false
                                            },
                                        )
                                    } else {
                                        IconButton(onClick = { showSiteSecurityInfo = true }) {
                                            Icon(
                                                if (tab?.securityVerified == true) Icons.Default.Lock else Icons.Default.Info,
                                                "Site information",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                    }
                                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                        if (address.text.isEmpty()) {
                                            Text("Search or enter address", maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
                                        }
                                        innerTextField()
                                    }
                                    if (addressFocused) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            if (address.text.isBlank()) IconButton(onClick = {
                                                runCatching {
                                                    GmsBarcodeScanning.getClient(context).startScan()
                                                        .addOnSuccessListener { barcode ->
                                                            barcode.rawValue?.takeIf { it.isNotBlank() }?.let { value ->
                                                                address = TextFieldValue(value)
                                                                navigateAddress(value)
                                                                focus.clearFocus()
                                                                keyboardController?.hide()
                                                            }
                                                        }
                                                        .addOnFailureListener {
                                                            Toast.makeText(context, "Couldn't scan a code", Toast.LENGTH_SHORT).show()
                                                        }
                                                }.onFailure {
                                                    Toast.makeText(context, "Code scanner is unavailable", Toast.LENGTH_SHORT).show()
                                                }
                                            }) {
                                                Icon(
                                                    Icons.Default.QrCodeScanner,
                                                    "Scan code",
                                                    tint = if (focusHomeChrome) FocusHomeColors.Muted else MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            if (voiceSearchEnabled) IconButton(onClick = {
                                                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                                    putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to search")
                                                }
                                                runCatching { voiceSearchLauncher.launch(intent) }.onFailure {
                                                    Toast.makeText(context, "Voice search is unavailable", Toast.LENGTH_SHORT).show()
                                                }
                                            }) {
                                                Icon(
                                                    Icons.Default.Mic,
                                                    "Voice search",
                                                    tint = if (focusHomeChrome) FocusHomeColors.Muted else MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            if (address.text.isNotBlank()) {
                                                IconButton(onClick = {
                                                    navigateAddress(address.text)
                                                    focus.clearFocus()
                                                    keyboardController?.hide()
                                                }) {
                                                    Icon(
                                                        Icons.AutoMirrored.Filled.ArrowForward,
                                                        "Go",
                                                        tint = if (focusHomeChrome) FocusHomeColors.Accent else MaterialTheme.colorScheme.primary,
                                                    )
                                                }
                                            }
                                        }
                                    } else if (addressFocused && address.text.isEmpty() && voiceSearchEnabled) {
                                        IconButton(onClick = {
                                            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                                putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to search")
                                            }
                                            runCatching { voiceSearchLauncher.launch(intent) }.onFailure {
                                                Toast.makeText(context, "Voice search is unavailable", Toast.LENGTH_SHORT).show()
                                            }
                                        }) {
                                            Icon(
                                                Icons.Default.Mic,
                                                "Voice search",
                                                tint = if (focusHomeChrome) FocusHomeColors.Muted else MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    } else if (!isHome) {
                                        IconButton(onClick = model::refreshOrStop) {
                                            Icon(
                                                if (tab.loading) Icons.Default.Close else Icons.Default.Refresh,
                                                if (tab.loading) "Stop loading" else "Reload page",
                                                tint = if (focusHomeChrome) FocusHomeColors.Text else MaterialTheme.colorScheme.onSurface,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    },
                )
            }
        }
        val typedQuery = address.text.trim()
        val allowPrivateSuggestions = tab?.privateMode != true || privateSuggestionsEnabled
        LaunchedEffect(addressFocused, typedQuery, searchEngineForTab, searchSuggestionsEnabled, allowPrivateSuggestions, customSuggestionTemplate) {
            onlineSearchSuggestions = emptyList()
            if (addressFocused && searchSuggestionsEnabled && allowPrivateSuggestions && typedQuery.length >= 2 && isSearchQuery(typedQuery)) {
                delay(250)
                onlineSearchSuggestions = SearchSuggestionService.fetch(
                    searchEngineForTab,
                    typedQuery,
                    customSuggestionTemplate?.takeIf { it.isNotBlank() },
                )
            }
        }
        val suggestionItems = remember(
            addressFocused,
            typedQuery,
            allowPrivateSuggestions,
            onlineSearchSuggestions,
            browserSuggestionsEnabled,
            historySuggestionsEnabled,
            bookmarkSuggestionsEnabled,
            searchSuggestionsEnabled,
            recentSearchesEnabled,
            autocompleteUrlsEnabled,
            clipboardSuggestionsEnabled,
            suggestionPreferencesRevision,
            history,
            bookmarks,
        ) {
            if (!addressFocused) return@remember emptyList<SearchSuggestionItem>()
            val items = mutableListOf<SearchSuggestionItem>()

            if (typedQuery.isNotEmpty() && autocompleteUrlsEnabled && typedQuery.contains('.') && !typedQuery.any(Char::isWhitespace) && !typedQuery.contains("://")) {
                items.add(
                    SearchSuggestionItem.AutoUrl(
                        rawQuery = typedQuery,
                        fullUrl = "https://$typedQuery",
                    ),
                )
            }

            if (clipboardSuggestionsEnabled) {
                val clipboard = runCatching {
                    val manager = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                    manager?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
                }.getOrNull()?.takeIf { it.isNotBlank() && (typedQuery.isEmpty() || it.contains(typedQuery, ignoreCase = true)) }
                if (clipboard != null && clipboard != address.text.trim()) {
                    val host = runCatching { Uri.parse(clipboard).host.orEmpty().removePrefix("www.") }.getOrDefault("")
                    items.add(SearchSuggestionItem.ClipboardLink(rawUrl = clipboard, host = host))
                }
            }

            if (typedQuery.isNotEmpty() && searchSuggestionsEnabled && allowPrivateSuggestions) {
                onlineSearchSuggestions.forEach { online ->
                    items.add(
                        SearchSuggestionItem.OnlineSuggestion(
                            suggestion = online,
                            engineName = searchEngineDisplayName(searchEngineForTab, customEngineName),
                        ),
                    )
                }
            }

            if (browserSuggestionsEnabled && typedQuery.isNotEmpty()) {
                if (historySuggestionsEnabled && allowPrivateSuggestions) {
                    history.asSequence()
                        .filter { entry ->
                            val titleMatch = entry.title.contains(typedQuery, ignoreCase = true)
                            val urlMatch = autocompleteUrlsEnabled && entry.url.contains(typedQuery, ignoreCase = true)
                            val urlCompletion = autocompleteUrlsEnabled && entry.url.substringAfter("://", entry.url).startsWith(typedQuery, ignoreCase = true)
                            titleMatch || urlMatch || urlCompletion
                        }
                        .take(5)
                        .forEach { entry ->
                            items.add(SearchSuggestionItem.HistoryItem(title = entry.title.ifBlank { entry.url }, url = entry.url))
                        }
                }
                if (bookmarkSuggestionsEnabled && allowPrivateSuggestions) {
                    bookmarks.asSequence()
                        .filter { url -> url.contains(typedQuery, ignoreCase = true) }
                        .filterNot { url -> items.any { (it as? SearchSuggestionItem.HistoryItem)?.url == url || (it as? SearchSuggestionItem.BookmarkItem)?.url == url } }
                        .take(5)
                        .forEach { url ->
                            val host = runCatching { java.net.URI(url).host }.getOrNull() ?: url
                            items.add(SearchSuggestionItem.BookmarkItem(title = host, url = url))
                        }
                }
            } else if (browserSuggestionsEnabled && recentSearchesEnabled && allowPrivateSuggestions && typedQuery.isEmpty()) {
                val recent = runCatching {
                    val json = org.json.JSONArray(searchPreferences.getString("recent_search_queries", "[]"))
                    (0 until json.length())
                        .mapNotNull { json.optString(it).takeIf(String::isNotBlank) }
                        .map(::normalizeRecentSearchQuery)
                        .distinctBy(::recentSearchKey)
                }.getOrDefault(emptyList())

                recent.take(15).forEach { query ->
                    items.add(SearchSuggestionItem.RecentSearch(query = query))
                }
            }

            items.distinctBy { it.id.lowercase(Locale.ROOT) }
        }

        BrowserChromeLayout(
            barsVisible = bottomChromeVisible,
            dynamicPage = !isHome && tab.errorMessage == null,
            dynamicBottomBar = (!isHome && tab.errorMessage == null) || (isHome && autoHideBrowserBars),
            viewport = chromeViewport,
            modifier = Modifier.fillMaxSize().background(
                if (focusHomeChrome) FocusHomeColors.Background else MaterialTheme.colorScheme.background,
            )
                .windowInsetsPadding(WindowInsets.safeDrawing),
            topBar = {
                Column(
                    Modifier.fillMaxWidth().background(
                        if (focusHomeChrome) FocusHomeColors.Background else MaterialTheme.colorScheme.background,
                    ),
                ) {
                    if (isHome && tab?.privateMode != true) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (addressBarAtBottom) {
                                Spacer(Modifier.weight(1f))
                            } else {
                                Box(Modifier.weight(1f)) { addressBarContent() }
                            }
                            IconButton(
                                onClick = { createConfiguredTab(privateMode = true) },
                                modifier = Modifier.size(40.dp),
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = if (focusHomeChrome) FocusHomeColors.Chip else MaterialTheme.colorScheme.surfaceVariant,
                                ),
                            ) {
                                Icon(
                                    ImageVector.vectorResource(R.drawable.ic_incognito),
                                    contentDescription = "Open private tab",
                                    tint = if (focusHomeChrome) FocusHomeColors.Text else MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    } else if (!addressBarAtBottom) {
                        addressBarContent()
                    }
                }
            },
            content = {
                Box(Modifier.fillMaxSize()) {
                    if (tab?.errorMessage != null) {
                        Column(
                            Modifier.fillMaxSize()
                                .pointerInput(tab.id, tab.errorMessage, pullRefreshInProgress, addressFocused) {
                                    var pullDistance = 0f
                                    detectVerticalDragGestures(
                                        onVerticalDrag = { change, dragAmount ->
                                            if (dragAmount > 0f) {
                                                pullDistance += dragAmount
                                                if (pullDistance >= pullToRetryThresholdPx) {
                                                    pullDistance = 0f
                                                    requestPullRefresh()
                                                }
                                            } else {
                                                pullDistance = 0f
                                            }
                                            change.consume()
                                        },
                                        onDragEnd = { pullDistance = 0f },
                                        onDragCancel = { pullDistance = 0f },
                                    )
                                }
                                .padding(32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Icon(Icons.Default.CloudOff, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(42.dp))
                            Spacer(Modifier.height(16.dp))
                            Text("Page didn't load", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                            Text(tab.errorMessage, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("Swipe down or tap below to retry.", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = model::reloadPage, modifier = Modifier.padding(top = 8.dp)) { Text("Try again") }
                        }
                    } else if (isHome) {
                        HomePage(
                            bookmarks = bookmarks,
                            history = history,
                            privacyStats = privacyStats,
                            privacySettings = privacySettings,
                            tabId = tab?.id?.toString().orEmpty(),
                            privateMode = tab?.privateMode == true,
                            wallpapersEnabled = wallpaperEnabled,
                            shortcutsEnabled = shortcutsEnabled,
                            privacyReportEnabled = privacyReportEnabled,
                            continueEnabled = continueEnabled,
                            recentlyVisitedEnabled = recentlyVisitedEnabled,
                            bookmarkLanding = homepageEnabled && homepageDestination == "bookmarks",
                            onRemoveBookmark = model::toggleBookmark,
                            onShowAll = { showHistory = true },
                            onOpenPrivate = { entry -> model.createTab(privateMode = true, url = entry.url) },
                            onEditRecent = model::editHistoryEntry,
                            onDeleteRecent = model::removeHistoryEntry,
                            onNavigate = { address = TextFieldValue(it); navigateAddress(it) },
                            autoHideBottomToolbar = autoHideBrowserBars && !addressFocused && !pullRefreshInProgress && !showMenu,
                            bottomContentPadding = 0.dp,
                            onBottomToolbarVisibilityChange = { updateBottomChromeVisibility(it) },
                        )
                    } else {
                        key(tab.id) {
                            val canPullToRefresh = tab.url.startsWith("http://", true) || tab.url.startsWith("https://", true)
                            val refreshIndicatorColor = MaterialTheme.colorScheme.primary.toArgb()
                            val refreshIndicatorBackground = MaterialTheme.colorScheme.surface.toArgb()
                            AndroidView(
                                modifier = Modifier.fillMaxSize(),
                                factory = {
                                    val geckoView = GeckoView(context).apply {
                                        releaseSession()
                                        setSession(tab.session)
                                        tabPreviewView = this
                                        chromeViewport.attach(this)
                                    }
                                    BrowserRefreshLayout(context).apply {
                                        setColorSchemeColors(refreshIndicatorColor)
                                        setProgressBackgroundColorSchemeColor(refreshIndicatorBackground)
                                        isEnabled = canPullToRefresh && !addressFocused
                                        onPageTouch = { chromeTouchHandler(it) }
                                        pageCanScrollUp = { currentPageScrollY.get() > 0 }
                                        canStartRefresh = {
                                            currentPageScrollY.get() == 0 && !addressFocused
                                        }
                                        setOnRefreshListener {
                                            if (!requestPullRefresh()) isRefreshing = false
                                        }
                                        addView(
                                            geckoView,
                                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                                        )
                                    }
                                },
                                update = { refreshLayout ->
                                    refreshLayout.setColorSchemeColors(refreshIndicatorColor)
                                    refreshLayout.setProgressBackgroundColorSchemeColor(refreshIndicatorBackground)
                                    refreshLayout.onPageTouch = { chromeTouchHandler(it) }
                                    refreshLayout.pageCanScrollUp = { currentPageScrollY.get() > 0 }
                                    refreshLayout.canStartRefresh = { currentPageScrollY.get() == 0 && !addressFocused }
                                    refreshLayout.isEnabled = canPullToRefresh && !addressFocused
                                    refreshLayout.isRefreshing = pullRefreshInProgress
                                    val geckoView = refreshLayout.getChildAt(0) as? GeckoView ?: return@AndroidView
                                    if (geckoView.session !== tab.session) {
                                        geckoView.releaseSession()
                                        geckoView.setSession(tab.session)
                                        chromeViewport.attach(geckoView)
                                    }
                                },
                                onRelease = { refreshLayout ->
                                    val geckoView = refreshLayout.getChildAt(0) as? GeckoView ?: return@AndroidView
                                    chromeViewport.detach(geckoView)
                                    if (tabPreviewView === geckoView) tabPreviewView = null
                                    geckoView.releaseSession()
                                },
                            )
                        }
                    }
                    if (tab?.loading == true && !isHome) {
                        LinearProgressIndicator(
                            progress = { (tab.progress) / 100f },
                            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().height(2.dp),
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }

                    SearchOverlay(
                        visible = addressFocused,
                        suggestionItems = suggestionItems,
                        focusHomeChrome = focusHomeChrome,
                        onNavigate = { queryOrUrl ->
                            when {
                                queryOrUrl.startsWith("http://", ignoreCase = true) || queryOrUrl.startsWith("https://", ignoreCase = true) -> model.navigate(queryOrUrl)
                                else -> navigateAddress(queryOrUrl)
                            }
                            focus.clearFocus()
                            keyboardController?.hide()
                        },
                        onPopulateAddress = { text ->
                            address = TextFieldValue(text = text, selection = TextRange(text.length))
                        },
                        onRemoveRecentSearch = { query ->
                            removeRecentSearchQuery(query)
                        },
                        onDismiss = {
                            focus.clearFocus()
                            keyboardController?.hide()
                            addressFocused = false
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            },
            bottomBar = {
                if (!addressFocused && (addressBarAtBottom || bottomToolbarEnabled)) Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(0.dp),
                    color = if (focusHomeChrome) FocusHomeColors.Background else MaterialTheme.colorScheme.background,
                    contentColor = if (focusHomeChrome) FocusHomeColors.Text else MaterialTheme.colorScheme.onSurface,
                    tonalElevation = 0.dp,
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = if (addressBarAtBottom) 2.dp else 0.dp),
                    ) {
                        if (addressBarAtBottom) {
                            addressBarContent()
                        }
                        if (bottomToolbarEnabled) {
                            val toolbarIconTint = if (focusHomeChrome) FocusHomeColors.Text else MaterialTheme.colorScheme.onSurface
                            val disabledToolbarIconTint = if (focusHomeChrome) FocusHomeColors.Muted.copy(alpha = 0.5f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .height(if (addressBarAtBottom) 42.dp else 48.dp)
                                    .padding(horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (showToolbarHome) Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                    IconButton(onClick = model::goHome, modifier = Modifier.size(40.dp)) {
                                        Icon(
                                            Icons.Default.Home,
                                            "Home",
                                            tint = toolbarIconTint,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                                if (showToolbarBack) Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                    IconButton(onClick = model::goBack, enabled = tab?.canGoBack == true, modifier = Modifier.size(40.dp)) {
                                        Icon(
                                            Icons.AutoMirrored.Filled.ArrowBack,
                                            "Back",
                                            tint = if (tab?.canGoBack == true) toolbarIconTint else disabledToolbarIconTint,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                                if (showToolbarNewTab) Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                    IconButton(
                                        onClick = { createConfiguredTab() },
                                        modifier = Modifier.size(40.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.Add,
                                            "New tab",
                                            tint = toolbarIconTint,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                }
                                if (showToolbarVideos) Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                    val detectedVideoCount = tab?.detectedMedia.orEmpty()
                                        .filter { media ->
                                            model.isDirectVideoMedia(media) ||
                                                (media.hasVideo != false && (media.format == "HLS" || media.format == "DASH"))
                                        }
                                        .distinctBy { it.videoId.ifBlank { it.url } }
                                        .size
                                    Box(contentAlignment = Alignment.Center) {
                                        IconButton(onClick = model::showDetectedMediaForActiveTab, modifier = Modifier.size(40.dp)) {
                                            Icon(
                                                Icons.Default.VideoLibrary,
                                                "Videos detected on this page",
                                                tint = toolbarIconTint,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                        if (detectedVideoCount > 0) {
                                            Box(
                                                modifier = Modifier.align(Alignment.TopEnd).offset(x = 2.dp, y = (-2).dp)
                                                    .background(MaterialTheme.colorScheme.primary, CircleShape)
                                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    if (detectedVideoCount > 999) "999+" else detectedVideoCount.toString(),
                                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                                    color = MaterialTheme.colorScheme.onPrimary,
                                                )
                                            }
                                        }
                                    }
                                }
                                if (showToolbarTabs) Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                    IconButton(onClick = ::openTabOverview, modifier = Modifier.size(40.dp)) {
                                        Box(
                                            Modifier.size(width = 20.dp, height = 16.dp)
                                                .border(1.5.dp, toolbarIconTint, RoundedCornerShape(4.dp)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                if (tabs.size > 99) "99+" else tabs.size.toString(),
                                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                                fontWeight = FontWeight.SemiBold,
                                                color = toolbarIconTint,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                                if (showToolbarMenu) Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                    IconButton(onClick = { showMenu = true }, modifier = Modifier.size(40.dp)) {
                                        Icon(
                                            Icons.Default.MoreVert,
                                            "More options",
                                            tint = toolbarIconTint,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                    if (showMenu) androidx.compose.material3.ModalBottomSheet(
                                        onDismissRequest = { showMenu = false },
                                        containerColor = MaterialTheme.colorScheme.surface,
                                    ) {
                                        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp).padding(bottom = 16.dp)) {
                                        if (showMenuItem("new_tab")) BrowserMenuItem("New tab", Icons.Default.Add) { showMenu = false; createConfiguredTab() }
                                        if (showMenuItem("new_private_tab")) BrowserMenuItem("New Incognito tab", ImageVector.vectorResource(R.drawable.ic_incognito)) { showMenu = false; createConfiguredTab(privateMode = true) }
                                        if (showMenuItem("tabs")) BrowserMenuItem("Tabs", Icons.Default.Tab) { showMenu = false; openTabOverview() }
                                        if (showMenuItem("detected_videos") && tab?.detectedMedia.orEmpty().isNotEmpty()) {
                                            BrowserMenuItem("Detected videos", Icons.Default.VideoLibrary) {
                                                showMenu = false
                                                model.showDetectedMediaForActiveTab()
                                            }
                                        }
                                        HorizontalDivider(Modifier.padding(vertical = 4.dp))
                                        val currentPageUrl = tab?.url.orEmpty()
                                        val isCurrentPageBookmarked = currentPageUrl in bookmarks
                                        val canBookmarkCurrentPage = !isHome && (currentPageUrl.startsWith("https://", true) || currentPageUrl.startsWith("http://", true))
                                        if (showMenuItem("bookmarks")) BrowserMenuItem(
                                            if (isHome) "Bookmarks" else if (isCurrentPageBookmarked) "Remove bookmark" else "Bookmark page",
                                            if (isHome) Icons.Default.Bookmarks else if (isCurrentPageBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                            enabled = isHome || canBookmarkCurrentPage,
                                        ) {
                                            showMenu = false
                                            if (isHome) {
                                                showBookmarks = true
                                            } else if (canBookmarkCurrentPage) {
                                                model.toggleBookmark(currentPageUrl)
                                                Toast.makeText(
                                                    context,
                                                    if (isCurrentPageBookmarked) "Bookmark removed" else "Bookmark saved",
                                                    Toast.LENGTH_SHORT,
                                                ).show()
                                            }
                                        }
                                        if (showMenuItem("desktop_site")) BrowserMenuItem(
                                            "Desktop site",
                                            Icons.Default.DesktopWindows,
                                            checked = desktopMode,
                                        ) { showMenu = false; model.toggleDesktopSite() }
                                        if (tab != null && tab.id in translatedTabIds) {
                                            BrowserMenuItem("Show original page", Icons.Default.Translate) {
                                                showMenu = false
                                                model.restoreTranslatedPage(tab.id)
                                            }
                                        }
                                        if (appearancePreferences.getBoolean("show_zoom_in_menu", true) && !isHome) {
                                            HorizontalDivider(Modifier.padding(vertical = 4.dp))
                                            val accessibilityPrefs = context.getSharedPreferences("browser_accessibility", android.content.Context.MODE_PRIVATE)
                                            val zoomPercent = accessibilityPrefs.getInt("default_text_zoom", 100).coerceIn(50, 200)
                                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Icon(Icons.Default.ZoomIn, null, tint = MaterialTheme.colorScheme.primary)
                                                Text("Text size · $zoomPercent%", Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium)
                                                IconButton(onClick = { model.setDefaultTextZoom(zoomPercent - 10) }, enabled = zoomPercent > 50) { Icon(Icons.Default.Remove, "Decrease text size") }
                                                IconButton(onClick = { model.setDefaultTextZoom(zoomPercent + 10) }, enabled = zoomPercent < 200) { Icon(Icons.Default.Add, "Increase text size") }
                                            }
                                        }
                                        HorizontalDivider(Modifier.padding(vertical = 4.dp))
                                        if (showMenuItem("downloads")) BrowserMenuItem("Downloads", Icons.Default.FileDownload) { showMenu = false; showDownloads = true }
                                        if (showMenuItem("history")) BrowserMenuItem("History", Icons.Default.History) { showMenu = false; showHistory = true }
                                        BrowserMenuItem("Extensions", Icons.Default.Extension) { showMenu = false; settingsCategory = "Extensions"; showPrivacySettings = true }
                                        HorizontalDivider(Modifier.padding(vertical = 4.dp))
                                        if (showMenuItem("settings")) BrowserMenuItem("Settings", Icons.Default.Settings) { showMenu = false; showPrivacySettings = true }
                                        if (showMenuItem("clear_data")) BrowserMenuItem("Clear browsing data", Icons.Default.DeleteSweep) { showMenu = false; showClearBrowsingDataConfirmation = true }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else if (addressFocused && addressBarAtBottom) Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(0.dp),
                    color = if (focusHomeChrome) FocusHomeColors.Background else MaterialTheme.colorScheme.background,
                    contentColor = if (focusHomeChrome) FocusHomeColors.Muted else MaterialTheme.colorScheme.onSurface,
                    tonalElevation = 0.dp,
                ) {
                    addressBarContent()
                }
            },
        )
    }

    LaunchedEffect(showTabs, closeTabsAfter) {
        if (showTabs && closeTabsAfter != "never") model.closeExpiredTabs(closeTabsAfter.toTabAgeMillis())
    }
    if (showTabs) {
        TabOverview(
            tabs = tabs,
            activeTabId = activeId,
            onSelect = { model.selectTab(it); showTabs = false },
            onClose = model::closeTab,
            onCreate = { createConfiguredTab(); showTabs = false },
            onCreatePrivate = { createConfiguredTab(privateMode = true); showTabs = false },
            layout = homePreferences.getString("tab_layout", "grid") ?: "grid",
            inactiveTabsEnabled = inactiveTabsEnabled,
            tabGroupsEnabled = tabGroupsEnabled,
            groupNames = tabGroupNames,
            onAssignGroup = model::assignTabGroup,
            onSaveGroup = { name ->
                val existing = homePreferences.getStringSet("tab_group_names", emptySet()).orEmpty()
                homePreferences.edit().putStringSet("tab_group_names", (existing + name).toMutableSet()).apply()
            },
            onDismiss = ::dismissTabOverview,
        )
    }
    socialMediaDownloadPrompt?.let { prompt ->
        UniversalMediaDownloadBottomSheet(
            prompt = prompt,
            isResolvingStreams = mediaPreparation != null,
            onWatchAdAndDownload = { format ->
                showRewardedAd(context) {
                    model.downloadSocialMediaFormat(prompt, format)
                }
            },
            onDirectDownload = { format ->
                model.downloadSocialMediaFormat(prompt, format)
            },
            onDismiss = model::dismissSocialMediaDownloadPrompt,
        )
    }
    activePlayerMedia?.let { media ->
        InAppVideoPlayerModal(
            media = media,
            onDownload = { model.showSocialMediaDownloadPromptForTab() },
            onDismiss = model::dismissInAppPlayer,
        )
    }
    pendingHlsDownload?.let { pending ->
        val chooseLocation = askDownloadLocation || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q
        DownloadSaveDialog(
            fileName = pending.fileName,
            isVideo = true,
            estimatedSizeBytes = pending.estimatedSizeBytes,
            destination = model.defaultDownloadDestination(pending.mimeType, pending.fileName),
            chooseLocation = chooseLocation,
            confirmLabel = if (pending.isLiveRecording) "Start recording" else "Download",
            details = if (pending.isLiveRecording) {
                "Records complete MPEG-TS or CMAF segments, including clear HLS AES-128 encryption and discontinuities. Separate audio needs aligned PROGRAM-DATE-TIME. It waits for complete parent segments instead of stitching standalone low-latency parts. GAP or lost segments produce a Partial file. DRM-protected streams are unavailable. The 2-hour or 2 GiB safety limit also saves a Partial file."
            } else null,
            onDismiss = model::cancelPendingHlsDownload,
            onSave = {
                if (chooseLocation) {
                    createDocumentLauncher.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = pending.mimeType
                        putExtra(Intent.EXTRA_TITLE, pending.fileName)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    })
                } else {
                    model.savePendingHlsDownload()
                    showDownloads = true
                }
            },
        )
    }
    pendingDashDownload?.let { pending ->
        val chooseLocation = askDownloadLocation || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q
        DownloadSaveDialog(
            fileName = pending.fileName,
            isVideo = true,
            estimatedSizeBytes = pending.estimatedSizeBytes,
            destination = model.defaultDownloadDestination("video/mp4", pending.fileName),
            chooseLocation = chooseLocation,
            confirmLabel = if (pending.isLiveRecording) "Start recording" else "Download",
            details = when {
                pending.isLiveRecording -> "Refreshes the Dynamic MPD and records available segments across its Periods, including refreshable hierarchical SIDX indexes. Separate audio is matched by presentation time. Incompatible codec changes stop finalization safely. The 2-hour or 2 GiB safety limit saves a Partial file."
                pending.periodCount > 1 -> "This file joins ${pending.periodCount} DASH periods. Espium follows the selected quality across Periods; codec or track changes that cannot be joined safely stop with an explicit error."
                else -> null
            },
            onDismiss = model::cancelPendingDashDownload,
            onSave = {
                if (chooseLocation) {
                    createDocumentLauncher.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "video/mp4"
                        putExtra(Intent.EXTRA_TITLE, pending.fileName)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    })
                } else {
                    model.savePendingDashDownload()
                    showDownloads = true
                }
            },
        )
    }
    mediaPreparation?.takeIf { socialMediaDownloadPrompt == null }?.let { message ->
        AlertDialog(
            onDismissRequest = model::cancelMediaPreparation,
            shape = RoundedCornerShape(12.dp),
            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = .94f),
            tonalElevation = 0.dp,
            title = { Text("Preparing video", style = MaterialTheme.typography.titleLarge) },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    Text(message, Modifier.padding(start = 14.dp), style = MaterialTheme.typography.bodyMedium)
                }
            },
            confirmButton = { TextButton(onClick = model::cancelMediaPreparation) { Text("Cancel") } },
        )
    }
    if (showDownloadSettings) {
        DownloadSettingsDialog(
            askDownloadLocation = askDownloadLocation,
            onAskDownloadLocationChange = model::setAskDownloadLocation,
            torrentStorageOptions = model.torrentStorageOptions,
            torrentStorageRoot = torrentStorageRoot,
            onTorrentStorageRootChange = model::setTorrentStorageRoot,
            onDismiss = { showDownloadSettings = false },
        )
    }
    if (showSitePermissions) {
        SiteSettingsDialog(
            history = history,
            openTabCount = tabs.size,
            permissions = savedSitePermissions,
            deniedAndroidPermissions = deniedAndroidPermissions,
            privacySettings = privacySettings,
            allowJavascript = allowJavascript,
            desktopMode = desktopMode,
            askDownloadLocation = askDownloadLocation,
            siteSettingsPreferences = siteSettingsPreferences,
            accessibilityPreferences = accessibilityPreferences,
            currentSiteHost = Uri.parse(tab?.url).host.orEmpty(),
            onJavascriptChange = { host, enabled -> model.setSiteJavascriptEnabled(host, enabled) },
            onDesktopModeChange = model::toggleDesktopSite,
            onAskDownloadLocationChange = model::setAskDownloadLocation,
            onSiteTextZoomChange = model::setSiteTextZoom,
            onCookieBehaviorChange = model::setCookieBehavior,
            onRevoke = model::revokeSitePermission,
            onResetAndroidDenial = model::resetAndroidPermissionDenial,
            onClearSiteData = model::clearSiteData,
            onClearRequest = { options -> pendingClearOptions = options; showClearBrowsingDataConfirmation = true },
            onDismiss = {
                showSitePermissions = false
                if (returnToSettingsAfterSiteSettings) {
                    returnToSettingsAfterSiteSettings = false
                    showPrivacySettings = true
                }
            },
        )
    }
    if (showSiteSecurityInfo && tab != null) {
        SiteSecurityDialog(tab = tab, onDismiss = { showSiteSecurityInfo = false })
    }
    if (showClearBrowsingDataConfirmation) {
        AlertDialog(
            onDismissRequest = { showClearBrowsingDataConfirmation = false },
            title = { Text("Clear browsing data?") },
            text = { Text(
                buildString {
                    append(when {
                        pendingClearOptions.tabs -> "Your selected browsing data will be deleted and all open tabs will close. Bookmarks will stay."
                        pendingClearOptions.siteData || pendingClearOptions.cache || pendingClearOptions.siteSettings -> "Your selected browsing data will be deleted. Open tabs will briefly close and then reopen so sites cannot restore cleared data. Bookmarks will stay."
                        else -> "Your selected browsing data will be deleted. Open tabs and bookmarks will stay open."
                    })
                    if (pendingClearOptions.siteData || pendingClearOptions.cache || pendingClearOptions.siteSettings) {
                        append(" The selected time range applies to browsing history; GeckoView clears selected site data and cache for all time.")
                    }
                },
            ) },
            confirmButton = {
                TextButton(onClick = {
                    showClearBrowsingDataConfirmation = false
                    com.aroet.espium.ui.common.EspiumAdManager.checkAndShowInterstitialAd(context) {
                        model.clearBrowsingData(
                            clearHistory = pendingClearOptions.history,
                            clearSiteData = pendingClearOptions.siteData,
                            clearCache = pendingClearOptions.cache,
                            clearTabs = pendingClearOptions.tabs,
                            clearSiteSettings = pendingClearOptions.siteSettings,
                            historySince = pendingClearOptions.historySince,
                        )
                    }
                }) { Text("Clear data") }
            },
            dismissButton = {
                TextButton(onClick = { showClearBrowsingDataConfirmation = false }) { Text("Cancel") }
            },
        )
    }
    if (isClearingBrowsingData) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Clearing browsing data") },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.secondary) },
            confirmButton = {},
        )
    }
    clearBrowsingDataMessage?.let { message ->
        AlertDialog(
            onDismissRequest = model::dismissClearBrowsingDataMessage,
            title = { Text("Browsing data") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = model::dismissClearBrowsingDataMessage) { Text("Done") }
            },
        )
    }
    pendingDownload?.let { pending ->
        val chooseLocation = askDownloadLocation || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q
        DownloadSaveDialog(
            fileName = pending.fileName,
            isVideo = pending.mimeType.startsWith("video/"),
            estimatedSizeBytes = null,
            destination = model.defaultDownloadDestination(pending.mimeType, pending.fileName),
            chooseLocation = chooseLocation,
            onDismiss = model::cancelPendingDownload,
            onSave = {
                if (chooseLocation) {
                    createDocumentLauncher.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = pending.mimeType
                        putExtra(Intent.EXTRA_TITLE, pending.fileName)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    })
                } else {
                    model.savePendingDownload()
                    showDownloads = true
                }
            },
        )
    }
    autofillPrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = model::dismissAutofillPrompt,
            title = { Text(if (prompt.paymentCard) "Fill payment method?" else "Fill address?", fontWeight = FontWeight.SemiBold) },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    Text(
                        "Choose saved information to fill matching fields on ${prompt.domain}. Review it before submitting the form.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    prompt.choices.forEachIndexed { index, choice ->
                        if (index > 0) AppearanceDivider()
                        Row(
                            Modifier.fillMaxWidth().clickable { model.fillAutofillEntry(choice.id) }.padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(if (prompt.paymentCard) Icons.Default.CreditCard else Icons.Default.LocationOn, null, tint = MaterialTheme.colorScheme.primary)
                            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                                Text(choice.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Text(choice.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = model::dismissAutofillPrompt) { Text("Cancel") } },
        )
    }
    sitePermissionPrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = { model.respondToSitePermissionPrompt(prompt.id, allow = false) },
            title = { Text("Allow ${prompt.permissionLabel}?") },
            text = {
                Column {
                    Text("${prompt.site} is asking for access to ${prompt.permissionLabel}.")
                    if (prompt.privateMode) {
                        Text(
                            "This request came from a private tab.",
                            Modifier.padding(top = 8.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { model.respondToSitePermissionPrompt(prompt.id, allow = true) }) {
                    Text("Allow")
                }
            },
            dismissButton = {
                TextButton(onClick = { model.respondToSitePermissionPrompt(prompt.id, allow = false) }) {
                    Text("Block")
                }
            },
        )
    }
    androidPermissionPrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = { model.respondToAndroidPermissionPrompt(prompt.id, continueToSystemPrompt = false) },
            title = { Text("Allow ${prompt.permissionLabels}?") },
            text = { Text("${prompt.site} is requesting ${prompt.permissionLabels}. Espium will also ask Android for this access.") },
            confirmButton = {
                TextButton(onClick = { model.respondToAndroidPermissionPrompt(prompt.id, continueToSystemPrompt = true) }) {
                    Text("Continue")
                }
            },
            dismissButton = {
                TextButton(onClick = { model.respondToAndroidPermissionPrompt(prompt.id, continueToSystemPrompt = false) }) {
                    Text("Block")
                }
            },
        )
    }
    mediaPermissionPrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = { model.respondToMediaPermissionPrompt(prompt.id, allow = false) },
            title = { Text("Allow camera or microphone?") },
            text = { Text("${prompt.site} wants to use your ${prompt.permissionLabels}.") },
            confirmButton = {
                TextButton(onClick = { model.respondToMediaPermissionPrompt(prompt.id, allow = true) }) {
                    Text("Allow")
                }
            },
            dismissButton = {
                TextButton(onClick = { model.respondToMediaPermissionPrompt(prompt.id, allow = false) }) {
                    Text("Block")
                }
            },
        )
    }
}

private fun displayAddressFor(url: String): String {
    val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return url
    val host = uri.host?.lowercase(Locale.ROOT) ?: return url
    val queryKey = when (host) {
        "duckduckgo.com", "www.duckduckgo.com", "google.com", "www.google.com", "bing.com", "www.bing.com" -> "q"
        "en.wikipedia.org" -> "search"
        "search.brave.com" -> "q"
        else -> return url
    }
    val rawValue = uri.rawQuery.orEmpty().split('&')
        .firstOrNull { it.substringBefore('=') == queryKey }
        ?.substringAfter('=', missingDelimiterValue = "")
        ?.takeIf { it.isNotEmpty() }
        ?: return url
    return runCatching { java.net.URLDecoder.decode(rawValue, "UTF-8") }.getOrDefault(url)
}

@Composable
private fun SearchEnginePicker(
    engine: SearchEngine,
    engines: List<SearchEngine>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (SearchEngine) -> Unit,
) {
    Box {
        TextButton(
            onClick = { onExpandedChange(true) },
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
            modifier = Modifier.height(48.dp),
        ) {
            SearchEngineIcon(engine, 26.dp)
            Icon(Icons.Default.ArrowDropDown, "Choose search engine", modifier = Modifier.size(18.dp))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { onExpandedChange(false) }) {
            engines.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label) },
                    leadingIcon = { SearchEngineIcon(option, 24.dp) },
                    onClick = { onSelect(option) },
                )
            }
        }
    }
}


@Composable
private fun BrowserMenuItem(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean = true,
    checked: Boolean = false,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(icon, null) },
        trailingIcon = if (checked) ({ Icon(Icons.Default.Check, "Enabled", tint = MaterialTheme.colorScheme.primary) }) else null,
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.height(50.dp),
    )
}

private fun String.toTabAgeMillis(): Long = when (this) {
    "one_day" -> 24L * 60L * 60L * 1000L
    "one_week" -> 7L * 24L * 60L * 60L * 1000L
    "one_month" -> 30L * 24L * 60L * 60L * 1000L
    else -> 0L
}

