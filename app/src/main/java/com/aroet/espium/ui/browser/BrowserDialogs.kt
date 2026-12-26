package com.aroet.espium.ui.browser

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoSession
import com.aroet.espium.browser.SearchEngine
import com.aroet.espium.browser.BrowserTab
import com.aroet.espium.data.BrowserPrivacySettings
import com.aroet.espium.data.DeniedAndroidPermission
import com.aroet.espium.data.HistoryEntry
import java.util.Locale
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.aroet.espium.ui.common.SearchEngineIcon
import com.aroet.espium.ui.downloads.defaultDownloadLocationLabel
import com.aroet.espium.ui.settings.SettingsGroupTitle
import com.aroet.espium.ui.settings.SiteSettingsSwitchCard
import com.aroet.espium.ui.settings.settingsItemShape

@Composable
internal fun PrivacySettingsDialog(
    settings: BrowserPrivacySettings,
    searchEngine: SearchEngine,
    askDownloadLocation: Boolean,
    onSearchEngineChange: (SearchEngine) -> Unit,
    onAskDownloadLocationChange: (Boolean) -> Unit,
    onTrackingProtectionChange: (Boolean) -> Unit,
    onCookieBehaviorChange: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var showSearchEngines by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Settings") },
        text = {
            Column(Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState())) {
                Text("Search", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Default search engine", fontWeight = FontWeight.Medium)
                        Text("Used when you search from the address bar.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    Box {
                        TextButton(onClick = { showSearchEngines = true }) {
                            Text(searchEngine.shortLabel)
                            Icon(Icons.Default.ArrowDropDown, null)
                        }
                        DropdownMenu(expanded = showSearchEngines, onDismissRequest = { showSearchEngines = false }) {
                            SearchEngine.entries.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(option.label) },
                                    leadingIcon = { SearchEngineIcon(option, 24.dp) },
                                    onClick = { onSearchEngineChange(option); showSearchEngines = false },
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 14.dp))
                Text("Privacy & security", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Tracking iluvu", fontWeight = FontWeight.Medium)
                        Text(
                            "Block known ad, analytics, and social trackers, plus fingerprinting and crypto-mining scripts.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(
                        checked = settings.trackingProtectionEnabled,
                        onCheckedChange = onTrackingProtectionChange,
                    )
                }
                Spacer(Modifier.height(18.dp))
                Text("Cookie iluvu", fontWeight = FontWeight.Medium)
                Text(
                    "These choices apply to regular tabs. Private tabs always isolate third-party cookies.",
                    Modifier.padding(top = 2.dp, bottom = 4.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
                CookieBehaviorOption(
                    title = "Block known trackers",
                    description = "Accept first-party and non-tracker cookies.",
                    selected = settings.cookieBehavior == ContentBlocking.CookieBehavior.ACCEPT_NON_TRACKERS,
                    onClick = { onCookieBehaviorChange(ContentBlocking.CookieBehavior.ACCEPT_NON_TRACKERS) },
                )
                CookieBehaviorOption(
                    title = "Isolate third-party cookies",
                    description = "Keep third-party site data separated.",
                    selected = settings.cookieBehavior == ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS,
                    onClick = { onCookieBehaviorChange(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS) },
                )
                CookieBehaviorOption(
                    title = "Allow all cookies",
                    description = "Sites may use cross-site cookies.",
                    selected = settings.cookieBehavior == ContentBlocking.CookieBehavior.ACCEPT_ALL,
                    onClick = { onCookieBehaviorChange(ContentBlocking.CookieBehavior.ACCEPT_ALL) },
                )
                HorizontalDivider(Modifier.padding(vertical = 14.dp))
                Text("Downloads", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Ask where to save each file", fontWeight = FontWeight.Medium)
                        Text(
                            if (askDownloadLocation) "Choose a folder every time you save."
                            else "Default folder: ${defaultDownloadLocationLabel()}",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(checked = askDownloadLocation, onCheckedChange = onAskDownloadLocationChange)
                }
                Text(
                    "If turned off, downloads use ${defaultDownloadLocationLabel()}.",
                    Modifier.padding(top = 4.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

@Composable
internal fun SiteSecurityDialog(tab: BrowserTab, onDismiss: () -> Unit) {
    val isHttps = tab.url.startsWith("https://", ignoreCase = true)
    val status = when {
        tab.securityException -> "A certificate exception is active for this page."
        tab.securityVerified -> "GeckoView reports a verified HTTPS connection."
        isHttps -> "GeckoView has not reported a verified HTTPS connection yet."
        else -> "This page uses an unencrypted HTTP connection."
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (tab.securityVerified) "Secure connection" else "Connection information") },
        text = {
            Column {
                Text(status)
                Text(
                    tab.url,
                    Modifier.padding(top = 10.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

@Composable
internal fun SiteSettingsDialog(
    history: List<HistoryEntry>,
    openTabCount: Int,
    permissions: List<GeckoSession.PermissionDelegate.ContentPermission>,
    deniedAndroidPermissions: Set<DeniedAndroidPermission>,
    privacySettings: BrowserPrivacySettings,
    allowJavascript: Boolean,
    desktopMode: Boolean,
    askDownloadLocation: Boolean,
    siteSettingsPreferences: android.content.SharedPreferences,
    accessibilityPreferences: android.content.SharedPreferences,
    currentSiteHost: String,
    onJavascriptChange: (String, Boolean) -> Unit,
    onDesktopModeChange: () -> Unit,
    onAskDownloadLocationChange: (Boolean) -> Unit,
    onSiteTextZoomChange: (String, Int) -> Unit,
    onCookieBehaviorChange: (Int) -> Unit,
    onRevoke: (GeckoSession.PermissionDelegate.ContentPermission) -> Unit,
    onResetAndroidDenial: (DeniedAndroidPermission) -> Unit,
    onClearSiteData: (String) -> Unit,
    onClearRequest: (ClearBrowsingDataOptions) -> Unit,
    onDismiss: () -> Unit,
) {
    var page by remember { mutableStateOf("settings") }
    var selectedHost by remember { mutableStateOf<String?>(null) }
    var selectedCategory by remember { mutableStateOf<String?>(null) }
    var showCookieChoices by remember { mutableStateOf(false) }
    var showSiteClearConfirmation by remember { mutableStateOf(false) }
    var rangeIndex by remember { mutableIntStateOf(0) }
    var clearHistory by remember { mutableStateOf(true) }
    var clearSiteData by remember { mutableStateOf(true) }
    var clearCache by remember { mutableStateOf(true) }
    var clearTabs by remember { mutableStateOf(false) }
    var clearSiteSettings by remember { mutableStateOf(false) }
    var showRangeChoices by remember { mutableStateOf(false) }
    var showSiteZoomDialog by remember { mutableStateOf(false) }
    var siteSettingsRevision by remember { mutableIntStateOf(0) }
    val siteSettingsListener = remember(siteSettingsPreferences) {
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> siteSettingsRevision++ }
    }
    DisposableEffect(siteSettingsPreferences) {
        siteSettingsPreferences.registerOnSharedPreferenceChangeListener(siteSettingsListener)
        onDispose { siteSettingsPreferences.unregisterOnSharedPreferenceChangeListener(siteSettingsListener) }
    }
    val siteZoomValues = remember(accessibilityPreferences.getString("site_text_zooms", "{}")) {
        runCatching { org.json.JSONObject(accessibilityPreferences.getString("site_text_zooms", "{}").orEmpty()) }
            .getOrDefault(org.json.JSONObject())
    }
    val normalizedSiteHost = currentSiteHost.lowercase(Locale.ROOT).removePrefix("www.")
    val popupAllowed = remember(siteSettingsRevision, normalizedSiteHost) {
        normalizedSiteHost.isNotBlank() && siteSettingsPreferences.getBoolean("popup_allowed.$normalizedSiteHost", false)
    }
    val siteMuted = remember(siteSettingsRevision, normalizedSiteHost) {
        normalizedSiteHost.isNotBlank() && siteSettingsPreferences.getBoolean("mute_audio.$normalizedSiteHost", false)
    }
    val siteJavascriptEnabled = remember(siteSettingsRevision, normalizedSiteHost, allowJavascript) {
        if (normalizedSiteHost.isBlank()) allowJavascript
        else siteSettingsPreferences.getBoolean("javascript_enabled.$normalizedSiteHost", allowJavascript)
    }
    var siteZoomDraft by remember(normalizedSiteHost, siteZoomValues) {
        mutableIntStateOf(siteZoomValues.optInt(normalizedSiteHost, accessibilityPreferences.getInt("default_text_zoom", 100)).coerceIn(50, 200))
    }
    val ranges = listOf("Last hour", "Last 24 hours", "Last 7 days", "Last 4 weeks", "All time")
    val knownSites = remember(history, permissions, deniedAndroidPermissions) {
        buildSet {
            history.forEach { Uri.parse(it.url).host?.lowercase()?.let(::add) }
            permissions.forEach { runCatching { Uri.parse(it.uri).host?.lowercase() }.getOrNull()?.let(::add) }
            deniedAndroidPermissions.forEach { it.site.lowercase().takeIf(String::isNotBlank)?.let(::add) }
        }.sorted()
    }
    val categories = listOf("Location", "Camera", "Microphone")
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = {
                        when (page) {
                            "settings" -> onDismiss()
                            "delete_data" -> page = "all_sites"
                            else -> { page = "settings"; selectedHost = null; selectedCategory = null }
                        }
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                    Text(
                        when (page) {
                            "all_sites" -> "All sites"
                            "delete_data" -> "Delete browsing data"
                            "site" -> selectedHost ?: "Site"
                            "permission" -> selectedCategory ?: "Permission"
                            else -> "Site settings"
                        },
                        Modifier.weight(1f).padding(start = 8.dp),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                when (page) {
                    "settings" -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(top = 12.dp, bottom = 24.dp)) {
                        SiteSettingsCard(Icons.Default.Language, "All sites", "${knownSites.size} sites with saved activity") { page = "all_sites" }
                        SettingsGroupTitle("Permissions")
                        categories.forEachIndexed { categoryIndex, category ->
                            val deniedCount = deniedAndroidPermissions.count { androidPermissionLabel(it.permission) == category }
                            val deniedGeckoCount = permissions.count { geckoPermissionMatchesCategory(it.permission, category) && it.value == GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY }
                            val grantedCount = permissions.count { geckoPermissionMatchesCategory(it.permission, category) && it.value == GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW }
                            val status = when {
                                deniedCount + deniedGeckoCount > 0 -> "${deniedCount + deniedGeckoCount} not allowed"
                                grantedCount > 0 -> "$grantedCount allowed"
                                category !in setOf("Location", "Camera", "Microphone") -> "Blocked in Espium"
                                else -> "Ask first"
                            }
                            SiteSettingsCard(permissionIcon(category), category, status, itemIndex = categoryIndex, itemCount = categories.size) { selectedCategory = category; page = "permission" }
                        }
                        SettingsGroupTitle("Content")
                        Box {
                            SiteSettingsCard(Icons.Default.Cookie, "Third-party cookies", cookieBehaviorLabel(privacySettings.cookieBehavior), itemIndex = 0, itemCount = 10) { showCookieChoices = true }
                            DropdownMenu(expanded = showCookieChoices, onDismissRequest = { showCookieChoices = false }) {
                                listOf(
                                    ContentBlocking.CookieBehavior.ACCEPT_NON_TRACKERS to "Block third-party tracking cookies",
                                    ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS to "Block third-party cookies",
                                    ContentBlocking.CookieBehavior.ACCEPT_ALL to "Allow all cookies",
                                ).forEach { (value, label) ->
                                    DropdownMenuItem(text = { Text(label) }, onClick = { onCookieBehaviorChange(value); showCookieChoices = false })
                                }
                            }
                        }
                        Surface(shape = settingsItemShape(1, 10), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.padding(bottom = 2.dp)) {
                            Row(Modifier.fillMaxWidth().clickable { onJavascriptChange(normalizedSiteHost, !siteJavascriptEnabled) }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Code, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                                Column(Modifier.weight(1f).padding(start = 18.dp, end = 10.dp)) {
                                    Text("JavaScript", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                                    Text(if (siteJavascriptEnabled) "Allowed" else "Not allowed", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(checked = siteJavascriptEnabled, onCheckedChange = { onJavascriptChange(normalizedSiteHost, it) })
                            }
                        }
                        if (normalizedSiteHost.isNotBlank()) {
                            SiteSettingsSwitchCard(Icons.Default.OpenInBrowser, "Pop-up windows", if (popupAllowed) "Allowed for $normalizedSiteHost" else "Blocked for $normalizedSiteHost", popupAllowed, itemIndex = 2, itemCount = 9) {
                                siteSettingsPreferences.edit().putBoolean("popup_allowed.$normalizedSiteHost", it).apply()
                            }
                            SiteSettingsSwitchCard(Icons.AutoMirrored.Filled.VolumeUp, "Media audio", if (siteMuted) "Muted for $normalizedSiteHost" else "Allowed for $normalizedSiteHost", !siteMuted, itemIndex = 3, itemCount = 9) {
                                siteSettingsPreferences.edit().putBoolean("mute_audio.$normalizedSiteHost", !it).apply()
                            }
                        } else {
                            SiteSettingsCard(Icons.Default.OpenInBrowser, "Pop-up windows", "Open a website to change this setting", itemIndex = 2, itemCount = 9) { }
                            SiteSettingsCard(Icons.AutoMirrored.Filled.VolumeUp, "Media audio", "Open a website to change this setting", itemIndex = 3, itemCount = 9) { }
                        }
                        SiteSettingsSwitchCard(Icons.Default.DesktopWindows, "Desktop site", if (desktopMode) "On for the current site" else "Off", desktopMode, itemIndex = 4, itemCount = 9) { onDesktopModeChange() }
                        SiteSettingsSwitchCard(Icons.Default.FileDownload, "Automatic downloads", if (askDownloadLocation) "Ask first" else "Allowed", askDownloadLocation, itemIndex = 5, itemCount = 9, onCheckedChange = onAskDownloadLocationChange)
                        SiteSettingsCard(Icons.Default.Storage, "On-device site data", "Sites can save data on your device", itemIndex = 6, itemCount = 9) { page = "all_sites" }
                        SiteSettingsCard(Icons.Default.ZoomIn, "Saved zoom for sites", if (normalizedSiteHost.isBlank()) "Open a site to set its zoom" else "$normalizedSiteHost · ${siteZoomDraft}%", itemIndex = 7, itemCount = 9) {
                            showSiteZoomDialog = true
                        }
                        val autoplayPermissions = permissions.filter { geckoPermissionLabel(it.permission) == "Autoplay" }
                        val autoplayStatus = when {
                            autoplayPermissions.any { it.value == GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY } -> "Not allowed"
                            autoplayPermissions.any { it.value == GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW } -> "Allowed"
                            else -> "Ask first"
                        }
                        SiteSettingsCard(Icons.Default.PlayCircle, "Autoplay", autoplayStatus, itemIndex = 8, itemCount = 9) { selectedCategory = "Autoplay"; page = "permission" }
                        if (permissions.isEmpty() && deniedAndroidPermissions.isEmpty()) {
                            Text("Site permission choices will appear here when a site asks for access.", Modifier.padding(horizontal = 8.dp, vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    "all_sites" -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(top = 12.dp, bottom = 24.dp)) {
                        SiteSettingsCard(Icons.Default.DeleteSweep, "Delete browsing data…", "Choose what to remove and for which time range", itemIndex = 0, itemCount = knownSites.size + 1) { page = "delete_data" }
                        if (knownSites.isEmpty()) {
                            Text("No sites have saved activity yet.", Modifier.padding(18.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        knownSites.forEachIndexed { siteIndex, host ->
                            val visitCount = history.count { Uri.parse(it.url).host.equals(host, true) }
                            val decisionCount = permissions.count { runCatching { Uri.parse(it.uri).host.equals(host, true) }.getOrDefault(false) } + deniedAndroidPermissions.count { it.site.equals(host, true) }
                            SiteSettingsCard(Icons.Default.Language, host, buildString {
                                if (visitCount > 0) append("$visitCount visits")
                                if (decisionCount > 0) { if (isNotEmpty()) append(" · "); append("$decisionCount permission choices") }
                                if (isEmpty()) append("No saved permissions")
                            }, itemIndex = siteIndex + 1, itemCount = knownSites.size + 1) { selectedHost = host; page = "site" }
                        }
                    }
                    "site" -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(top = 12.dp, bottom = 24.dp)) {
                        val host = selectedHost.orEmpty()
                        val sitePermissions = permissions.filter { runCatching { Uri.parse(it.uri).host.equals(host, true) }.getOrDefault(false) }
                        val siteDenials = deniedAndroidPermissions.filter { it.site.equals(host, true) }
                        SiteSettingsCard(Icons.Default.DeleteSweep, "Clear site data", "Remove cookies, storage, and saved permissions for $host") { showSiteClearConfirmation = true }
                        Text("Permissions", Modifier.padding(start = 12.dp, top = 14.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmall)
                        val decisionCount = sitePermissions.size + siteDenials.size
                        sitePermissions.forEachIndexed { index, permission ->
                            val label = geckoPermissionLabel(permission.permission)
                            val allowed = permission.value == GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                            SiteDecisionCard(label, if (allowed) "Allowed" else "Not allowed", allowed, "Reset", itemIndex = index, itemCount = decisionCount) { onRevoke(permission) }
                        }
                        siteDenials.forEachIndexed { index, denial ->
                            SiteDecisionCard(androidPermissionLabel(denial.permission), "Not allowed", false, "Reset", itemIndex = sitePermissions.size + index, itemCount = decisionCount) { onResetAndroidDenial(denial) }
                        }
                        if (sitePermissions.isEmpty() && siteDenials.isEmpty()) Text("No saved permission choices for this site.", Modifier.padding(18.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    "permission" -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(top = 12.dp, bottom = 24.dp)) {
                        val category = selectedCategory.orEmpty()
                        val siteDenials = deniedAndroidPermissions.filter { androidPermissionLabel(it.permission) == category }
                        val sitePermissions = permissions.filter { geckoPermissionMatchesCategory(it.permission, category) }
                        val decisionCount = siteDenials.size + sitePermissions.size
                        siteDenials.forEachIndexed { index, denial -> SiteDecisionCard(denial.site, "Not allowed · $category", false, "Reset", itemIndex = index, itemCount = decisionCount) { onResetAndroidDenial(denial) } }
                        sitePermissions.forEachIndexed { index, permission ->
                            val host = Uri.parse(permission.uri).host.orEmpty()
                            val allowed = permission.value == GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                            SiteDecisionCard(host, "${if (allowed) "Allowed" else "Not allowed"} · $category", allowed, "Reset", itemIndex = siteDenials.size + index, itemCount = decisionCount) { onRevoke(permission) }
                        }
                        if (siteDenials.isEmpty() && sitePermissions.isEmpty()) Text("No saved choices for $category. Sites will ask before using it.", Modifier.padding(18.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    "delete_data" -> Column(Modifier.fillMaxSize().padding(horizontal = 14.dp).padding(top = 12.dp, bottom = 24.dp)) {
                        Row(Modifier.fillMaxWidth().clickable { showRangeChoices = true }.padding(horizontal = 12.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Time range", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text("Applies to browsing history", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(ranges[rangeIndex], color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
                            Icon(Icons.Default.ArrowDropDown, null, tint = MaterialTheme.colorScheme.primary)
                            DropdownMenu(expanded = showRangeChoices, onDismissRequest = { showRangeChoices = false }) {
                                ranges.forEachIndexed { index, label -> DropdownMenuItem(text = { Text(label) }, onClick = { rangeIndex = index; showRangeChoices = false }) }
                            }
                        }
                        val rangeStart = when (rangeIndex) {
                            0 -> System.currentTimeMillis() - 60L * 60L * 1000L
                            1 -> System.currentTimeMillis() - 24L * 60L * 60L * 1000L
                            2 -> System.currentTimeMillis() - 7L * 24L * 60L * 60L * 1000L
                            3 -> System.currentTimeMillis() - 28L * 24L * 60L * 60L * 1000L
                            else -> Long.MIN_VALUE
                        }
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                            Column(Modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(4.dp)) {
                                ClearDataChoice(Icons.Default.History, "Browsing history", "${history.count { it.visitedAt >= rangeStart }} entries in this time range", clearHistory) { clearHistory = it }
                                HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f))
                                ClearDataChoice(Icons.Default.Cookie, "Cookies and site data", "Sign out of sites and clear saved site data", clearSiteData) { clearSiteData = it }
                                HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f))
                                ClearDataChoice(Icons.Default.Image, "Cached images and files", "Sites may load more slowly next time", clearCache) { clearCache = it }
                                HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f))
                                ClearDataChoice(Icons.Default.Tab, "Tabs", "$openTabCount tabs on this device", clearTabs) { clearTabs = it }
                                HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f))
                                ClearDataChoice(Icons.Default.Settings, "Site settings", "Saved site permissions and choices", clearSiteSettings) { clearSiteSettings = it }
                            }
                        }
                        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.End) {
                            Button(
                                enabled = clearHistory || clearSiteData || clearCache || clearTabs || clearSiteSettings,
                                onClick = {
                                    val selectedRange = when (rangeIndex) {
                                        0 -> System.currentTimeMillis() - 60L * 60L * 1000L
                                        1 -> System.currentTimeMillis() - 24L * 60L * 60L * 1000L
                                        2 -> System.currentTimeMillis() - 7L * 24L * 60L * 60L * 1000L
                                        3 -> System.currentTimeMillis() - 28L * 24L * 60L * 60L * 1000L
                                        else -> Long.MIN_VALUE
                                    }
                                    onClearRequest(ClearBrowsingDataOptions(clearHistory, clearSiteData, clearCache, clearTabs, clearSiteSettings, selectedRange))
                                    onDismiss()
                                },
                            ) { Text("Delete data") }
                        }
                    }
                }
            }
            if (showSiteClearConfirmation) {
                AlertDialog(
                    onDismissRequest = { showSiteClearConfirmation = false },
                    title = { Text("Clear data for ${selectedHost.orEmpty()}?") },
                    text = { Text("This removes saved site data and permission choices. You may be signed out of this site. Other sites are not affected.") },
                    confirmButton = {
                        TextButton(onClick = {
                            selectedHost?.let(onClearSiteData)
                            showSiteClearConfirmation = false
                        }) { Text("Clear site data") }
                    },
                    dismissButton = { TextButton(onClick = { showSiteClearConfirmation = false }) { Text("Cancel") } },
                )
            }
            if (showSiteZoomDialog) {
                AlertDialog(
                    onDismissRequest = { showSiteZoomDialog = false },
                    title = { Text("Saved zoom for sites") },
                    text = {
                        Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                            if (normalizedSiteHost.isNotBlank()) {
                                Text("Zoom for $normalizedSiteHost", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Text("$siteZoomDraft%", Modifier.fillMaxWidth().padding(top = 8.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                Slider(value = siteZoomDraft.toFloat(), onValueChange = { siteZoomDraft = it.toInt() / 10 * 10 }, valueRange = 50f..200f, steps = 14)
                            } else {
                                Text("Open a website first to set a saved zoom level for it.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (siteZoomValues.length() > 0) {
                                Text("Saved sites", Modifier.padding(top = 14.dp, bottom = 6.dp), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                siteZoomValues.keys().asSequence().sorted().forEach { host ->
                                    Text("$host · ${siteZoomValues.optInt(host)}%", Modifier.fillMaxWidth().padding(vertical = 5.dp), style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(enabled = normalizedSiteHost.isNotBlank(), onClick = {
                            onSiteTextZoomChange(currentSiteHost, siteZoomDraft)
                            showSiteZoomDialog = false
                        }) { Text("Save") }
                    },
                    dismissButton = { TextButton(onClick = { showSiteZoomDialog = false }) { Text("Done") } },
                )
            }
        }
    }
}

internal data class ClearBrowsingDataOptions(
    val history: Boolean = true,
    val siteData: Boolean = true,
    val cache: Boolean = true,
    val tabs: Boolean = false,
    val siteSettings: Boolean = false,
    val historySince: Long = System.currentTimeMillis() - 60L * 60L * 1000L,
)

@Composable
private fun ClearDataChoice(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable { onCheckedChange(!checked) }.padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
        Column(Modifier.weight(1f).padding(start = 18.dp, end = 10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SiteSettingsCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    itemIndex: Int = 0,
    itemCount: Int = 1,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp).clickable(onClick = onClick),
        shape = settingsItemShape(itemIndex, itemCount),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(Modifier.heightIn(min = 58.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
            Column(Modifier.weight(1f).padding(start = 18.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun SiteDecisionCard(
    title: String,
    subtitle: String,
    allowed: Boolean,
    actionLabel: String,
    itemIndex: Int = 0,
    itemCount: Int = 1,
    onAction: () -> Unit,
) {
    Surface(Modifier.fillMaxWidth().padding(bottom = 2.dp), shape = settingsItemShape(itemIndex, itemCount), color = MaterialTheme.colorScheme.surfaceVariant) {
        Row(Modifier.heightIn(min = 52.dp).padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (allowed) Icons.Default.CheckCircle else Icons.Default.Block, null, tint = if (allowed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, modifier = Modifier.size(23.dp))
            Column(Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 5.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = onAction) { Text(actionLabel) }
        }
    }
}

private fun androidPermissionLabel(permission: String): String = when (permission) {
    android.Manifest.permission.ACCESS_COARSE_LOCATION, android.Manifest.permission.ACCESS_FINE_LOCATION -> "Location"
    android.Manifest.permission.CAMERA -> "Camera"
    android.Manifest.permission.RECORD_AUDIO -> "Microphone"
    android.Manifest.permission.POST_NOTIFICATIONS -> "Notifications"
    else -> "Device access"
}

private fun geckoPermissionLabel(permission: Int): String = when (permission) {
    GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION -> "Location"
    GeckoSession.PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION -> "Notifications"
    GeckoSession.PermissionDelegate.PERMISSION_LOCAL_NETWORK_ACCESS -> "Local network"
    GeckoSession.PermissionDelegate.PERMISSION_LOCAL_DEVICE_ACCESS -> "Apps on device"
    GeckoSession.PermissionDelegate.PERMISSION_XR -> "Augmented reality"
    GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE,
    GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE -> "Autoplay"
    GeckoSession.PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS -> "Protected content"
    GeckoSession.PermissionDelegate.PERMISSION_PERSISTENT_STORAGE -> "On-device site data"
    GeckoSession.PermissionDelegate.PERMISSION_STORAGE_ACCESS -> "Third-party cookies"
    else -> "Website access"
}

private fun geckoPermissionMatchesCategory(permission: Int, category: String): Boolean =
    geckoPermissionLabel(permission) == category ||
            (permission == GeckoSession.PermissionDelegate.PERMISSION_XR && category == "Virtual reality")

private fun permissionIcon(label: String) = when (label) {
    "Location" -> Icons.Default.LocationOn
    "Camera" -> Icons.Default.Videocam
    "Microphone" -> Icons.Default.Mic
    "Notifications" -> Icons.Default.Notifications
    else -> Icons.Default.Security
}

internal fun cookieBehaviorLabel(value: Int): String = when (value) {
    ContentBlocking.CookieBehavior.ACCEPT_ALL -> "Allowed"
    ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS -> "Third-party cookies blocked"
    else -> "Third-party tracking cookies blocked"
}

@Composable
private fun CookieBehaviorOption(
    title: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(Modifier.padding(start = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    }
}

