package com.aroet.espium.ui.settings

import com.aroet.espium.ui.downloads.defaultDownloadLocationLabel

import android.net.Uri
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.net.URL
import java.util.Locale
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*

@Composable
internal fun DefaultBrowserSettingsPage() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val roleManager = remember(context) {
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            context.getSystemService(android.app.role.RoleManager::class.java)
        } else null
    }
    var isDefault by remember(roleManager) { mutableStateOf(isEspiumDefaultBrowser(context, roleManager)) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    val roleRequestLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        isDefault = isEspiumDefaultBrowser(context, roleManager)
        statusMessage = if (isDefault) "Espium is now your default browser." else "Espium was not selected as the default browser."
    }
    DisposableEffect(lifecycleOwner, roleManager) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) isDefault = isEspiumDefaultBrowser(context, roleManager)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(top = 12.dp, bottom = 24.dp)) {
        SettingsGroupTitle("Default browser")
        SettingsCardGroup(cornerRadius = 10.dp) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(52.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Language, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(28.dp))
                    }
                }
                Column(Modifier.weight(1f).padding(start = 16.dp)) {
                    Text("Espium", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (isDefault) "Your default browser" else "Not your default browser",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isDefault) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (isDefault) Icon(Icons.Default.CheckCircle, "Default browser", tint = MaterialTheme.colorScheme.primary)
            }
            AppearanceDivider()
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp)) {
                Text(
                    "Open web links in Espium by making it your default browser. Android will ask you to confirm the change.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = {
                        val manager = roleManager
                        if (android.os.Build.VERSION.SDK_INT >= 29 && manager?.isRoleAvailable(android.app.role.RoleManager.ROLE_BROWSER) == true) {
                            if (isEspiumDefaultBrowser(context, manager)) {
                                openDefaultAppsSettings(context)
                            } else {
                                roleRequestLauncher.launch(manager.createRequestRoleIntent(android.app.role.RoleManager.ROLE_BROWSER))
                            }
                        } else {
                            openDefaultAppsSettings(context)
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                ) {
                    Icon(if (isDefault) Icons.Default.Settings else Icons.Default.OpenInBrowser, null, modifier = Modifier.size(18.dp))
                    Text(if (isDefault) "Manage default apps" else "Set as default browser", Modifier.padding(start = 8.dp))
                }
                statusMessage?.let { Text(it, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }

        SettingsGroupTitle("About default browsers")
        Text(
            "Android controls which app opens web links. You can change your choice later in system settings.",
            Modifier.padding(horizontal = 12.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun isEspiumDefaultBrowser(context: android.content.Context, roleManager: android.app.role.RoleManager?): Boolean {
    if (android.os.Build.VERSION.SDK_INT >= 29 && roleManager?.isRoleAvailable(android.app.role.RoleManager.ROLE_BROWSER) == true) {
        return roleManager.isRoleHeld(android.app.role.RoleManager.ROLE_BROWSER)
    }
    val testUrl = android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(android.content.Intent.CATEGORY_BROWSABLE)
    return runCatching {
        context.packageManager.resolveActivity(testUrl, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName == context.packageName
    }.getOrDefault(false)
}

private fun openDefaultAppsSettings(context: android.content.Context) {
    val intent = android.content.Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
    runCatching { context.startActivity(intent) }.onFailure {
        context.startActivity(android.content.Intent(android.provider.Settings.ACTION_SETTINGS))
    }
}

private data class BrowserLanguage(val tag: String, val name: String, val nativeName: String)

private val availableBrowserLanguages: List<BrowserLanguage> by lazy {
    Locale.getAvailableLocales()
        .filter { it.language.isNotBlank() && it.language != "und" }
        .groupBy { it.language }
        .mapNotNull { (languageCode, locales) ->
            val locale = if (languageCode == "en") Locale.US else {
                locales.firstOrNull { it.country.isBlank() && it.script.isBlank() }
                    ?: locales.minByOrNull { it.toLanguageTag() }
                    ?: return@mapNotNull null
            }
            val name = locale.getDisplayLanguage(Locale.ENGLISH)
            if (name.isBlank()) return@mapNotNull null
            BrowserLanguage(locale.toLanguageTag(), name, locale.getDisplayLanguage(locale))
        }
        .distinctBy { it.name.lowercase(Locale.ROOT) }
        .sortedBy { it.name.lowercase(Locale.ROOT) }
}

@Composable
internal fun LanguageSettingsPage(preferences: android.content.SharedPreferences, onTranslateEnabledChange: (Boolean) -> Unit) {
    var translateEnabled by remember(preferences) { mutableStateOf(preferences.getBoolean("translate_enabled", true)) }
    var currentLanguageTag by remember(preferences) {
        mutableStateOf(preferences.getString("current_language_tag", Locale.getDefault().toLanguageTag()) ?: Locale.getDefault().toLanguageTag())
    }
    var pickerMode by remember { mutableStateOf<String?>(null) }
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    val currentLocale = Locale.forLanguageTag(currentLanguageTag)
    val currentLanguageDisplay = currentLocale.getDisplayName(Locale.ENGLISH).ifBlank { currentLanguageTag }

    fun chooseLanguage(language: BrowserLanguage) {
        currentLanguageTag = language.tag
        preferences.edit().putString("current_language_tag", language.tag).apply()
        pickerMode = null
        searchOpen = false
        searchQuery = ""
    }

    fun updateTranslateEnabled(enabled: Boolean) {
        translateEnabled = enabled
        preferences.edit().putBoolean("translate_enabled", enabled).apply()
        onTranslateEnabledChange(enabled)
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(top = 12.dp, bottom = 24.dp)) {
        SettingsGroupTitle("Page translation")
        Surface(shape = settingsItemShape(0, 2), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp).clickable { pickerMode = "target" }) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text("Translate pages into", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(currentLanguageDisplay, Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Surface(shape = settingsItemShape(1, 2), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Offer page translation", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("Show a translation prompt when a page is in another language.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = translateEnabled, onCheckedChange = ::updateTranslateEnabled)
            }
        }
    }

    if (pickerMode != null) {
        Dialog(
            onDismissRequest = { pickerMode = null; searchOpen = false; searchQuery = "" },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { pickerMode = null; searchOpen = false; searchQuery = "" }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to languages")
                        }
                        Text("Select language", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                        IconButton(onClick = { searchOpen = !searchOpen; searchQuery = "" }) {
                            Icon(Icons.Default.Search, "Search languages")
                        }
                    }
                    if (searchOpen) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                            singleLine = true,
                            placeholder = { Text("Search languages") },
                            leadingIcon = { Icon(Icons.Default.Search, null) },
                        )
                    }
                    val displayLanguages = availableBrowserLanguages.filter { language ->
                        searchQuery.isBlank() || language.name.contains(searchQuery, true) || language.nativeName.contains(searchQuery, true)
                    }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp)) {
                        displayLanguages.forEach { language ->
                            Column(
                                Modifier.fillMaxWidth().clickable { chooseLanguage(language) }.padding(horizontal = 13.dp, vertical = 17.dp),
                            ) {
                                Text(language.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                if (language.nativeName.isNotBlank() && !language.nativeName.equals(language.name, true)) {
                                    Text(language.nativeName, Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f))
                        }
                        if (displayLanguages.isEmpty()) Text("No matching languages", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
internal fun AccessibilitySettingsPage(
    preferences: android.content.SharedPreferences,
    appearancePreferences: android.content.SharedPreferences,
    currentSiteHost: String,
    onDefaultTextZoomChange: (Int) -> Unit,
    onAutomaticFontSizeChange: (Boolean) -> Unit,
    onForceEnableZoomChange: (Boolean) -> Unit,
    onFontInflationChange: (Boolean) -> Unit,
    onSiteTextZoomChange: (String, Int) -> Unit,
) {
    val context = LocalContext.current
    var revision by remember { mutableIntStateOf(0) }
    val preferenceListener = remember(preferences) {
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
    }
    DisposableEffect(preferences) {
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener) }
    }
    val automaticFontSize = remember(revision) { preferences.getBoolean("automatic_font_size", true) }
    val textZoom = remember(revision) { preferences.getInt("default_text_zoom", 100).coerceIn(50, 200) }
    val forceZoom = remember(revision) { preferences.getBoolean("force_enable_zoom", false) }
    var zoomInMenu by remember { mutableStateOf(appearancePreferences.getBoolean("show_zoom_in_menu", true)) }
    var showSiteZoomDialog by remember { mutableStateOf(false) }
    val siteZooms = remember(revision) {
        runCatching { org.json.JSONObject(preferences.getString("site_text_zooms", "{}").orEmpty()) }
            .getOrDefault(org.json.JSONObject())
    }
    var siteZoomDraft by remember(currentSiteHost, revision) {
        mutableIntStateOf(siteZooms.optInt(currentSiteHost.lowercase(Locale.ROOT).removePrefix("www."), textZoom).coerceIn(50, 200))
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(top = 12.dp, bottom = 24.dp)) {
        SettingsCardGroup(cornerRadius = 10.dp) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp)) {
                Text("Default zoom", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("Make text and images larger or smaller for sites you visit.", Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("$textZoom%", Modifier.fillMaxWidth().padding(top = 14.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { onDefaultTextZoomChange(textZoom - 10) }, enabled = !automaticFontSize && textZoom > 50) { Icon(Icons.Default.Remove, "Decrease default zoom") }
                    Slider(
                        value = textZoom.toFloat(),
                        onValueChange = { onDefaultTextZoomChange(it.toInt() / 10 * 10) },
                        valueRange = 50f..200f,
                        steps = 14,
                        enabled = !automaticFontSize,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { onDefaultTextZoomChange(textZoom + 10) }, enabled = !automaticFontSize && textZoom < 200) { Icon(Icons.Default.Add, "Increase default zoom") }
                }
            }
        }

        SettingsGroupTitle("Preview")
        SettingsCardGroup(cornerRadius = 10.dp) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp)) {
                Icon(Icons.Default.Web, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                Text("The Wonderful Wizard of Oz", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, fontSize = (20 * textZoom / 100f).sp)
                Text("Chapter 11: The Wonderful Emerald City of Oz", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium, fontSize = (16 * textZoom / 100f).sp)
                Text("Even with eyes protected by the green spectacles Dorothy and her friends were at first dazzled by the city.", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, fontSize = (14 * textZoom / 100f).sp)
            }
        }

        SettingsGroupTitle("Page display")
        SettingsCardGroup(cornerRadius = 10.dp) {
            AppearanceActionRow(Icons.Default.ZoomIn, "Saved zoom for sites", "Review zoom levels saved for individual sites.") {
                showSiteZoomDialog = true
            }
            AppearanceDivider()
            AppearanceSwitchRow(Icons.Default.ZoomIn, "Show zoom option in main menu", "Adjust text size while browsing.", zoomInMenu) {
                appearancePreferences.edit().putBoolean("show_zoom_in_menu", it).apply()
                zoomInMenu = it
            }
            AppearanceDivider()
            AppearanceSwitchRow(Icons.Default.Pin, "Force enable zoom", "Allow pinch zoom on pages that disable it.", forceZoom, onForceEnableZoomChange)
        }

        SettingsGroupTitle("Font size")
        SettingsCardGroup(cornerRadius = 10.dp) {
            AppearanceSwitchRow(
                Icons.Default.TextFields,
                "Automatic font sizing",
                "Match web text size to Android’s font size setting. Turn off to adjust text size here.",
                automaticFontSize,
                onAutomaticFontSizeChange,
            )
            AppearanceDivider()
            AppearanceSwitchRow(
                Icons.Default.FormatSize,
                "Font inflation",
                "Enlarge text on pages that are not optimized for mobile screens.",
                preferences.getBoolean("font_inflation", false),
                onFontInflationChange,
            )
        }
    }

    if (showSiteZoomDialog) {
        AlertDialog(
            onDismissRequest = { showSiteZoomDialog = false },
            title = { Text("Saved zoom for sites") },
            text = {
                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                    if (currentSiteHost.isNotBlank()) {
                        Text("Zoom for $currentSiteHost", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text("${siteZoomDraft}%", Modifier.fillMaxWidth().padding(top = 8.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        Slider(value = siteZoomDraft.toFloat(), onValueChange = { siteZoomDraft = it.toInt() / 10 * 10 }, valueRange = 50f..200f, steps = 14)
                    } else {
                        Text("Open a website first to set a saved zoom level for it.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (siteZooms.length() > 0) {
                        Text("Saved sites", Modifier.padding(top = 14.dp, bottom = 6.dp), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        siteZooms.keys().asSequence().sorted().forEach { host ->
                            Text("$host · ${siteZooms.optInt(host)}%", Modifier.fillMaxWidth().padding(vertical = 5.dp), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = currentSiteHost.isNotBlank(),
                    onClick = {
                        onSiteTextZoomChange(currentSiteHost, siteZoomDraft)
                        showSiteZoomDialog = false
                    },
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showSiteZoomDialog = false }) { Text("Done") } },
        )
    }
}


@Composable
internal fun BrowserDownloadsSettingsPage(
    askDownloadLocation: Boolean,
    onAskDownloadLocationChange: (Boolean) -> Unit,
    preferences: android.content.SharedPreferences,
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(top = 12.dp, bottom = 24.dp)) {
        Surface(shape = settingsItemShape(0, 5), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.padding(bottom = 2.dp)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text("Download location", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(defaultDownloadLocationLabel(), Modifier.padding(top = 5.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Downloads are saved in Espium's Downloads folder unless you choose a location each time.", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        SiteSettingsSwitchCard(Icons.Default.FolderOpen, "Ask where to save files", if (askDownloadLocation) "On · choose a location for each file" else "Off · save to ${defaultDownloadLocationLabel()}", askDownloadLocation, itemIndex = 1, itemCount = 5, onCheckedChange = onAskDownloadLocationChange)
        DownloadPreferenceSwitchCard(preferences, "auto_open_completed", false, Icons.AutoMirrored.Filled.OpenInNew, "Automatically open when possible", "Open a file after it finishes downloading when Android has a compatible app.", itemIndex = 2, itemCount = 5)
        DownloadPreferenceSwitchCard(preferences, "show_progress_notifications", true, Icons.Default.NotificationsActive, "Show download progress notifications", "Pause progress updates when off. Android may still show the required notification while a download is active.", itemIndex = 3, itemCount = 5)
        DownloadPreferenceSwitchCard(preferences, "parallel_downloads", true, Icons.Default.Speed, "Parallel downloading", "Use multiple connections for large files when the server supports it.", itemIndex = 4, itemCount = 5)
    }
}

@Composable
private fun DownloadPreferenceSwitchCard(
    preferences: android.content.SharedPreferences,
    key: String,
    default: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    description: String,
    itemIndex: Int,
    itemCount: Int,
) {
    var checked by remember(preferences, key) { mutableStateOf(preferences.getBoolean(key, default)) }
    SiteSettingsSwitchCard(icon, title, description, checked, itemIndex = itemIndex, itemCount = itemCount) { value ->
        checked = value
        preferences.edit().putBoolean(key, value).apply()
    }
}

@Composable
internal fun HomepageSettingsPage(preferences: android.content.SharedPreferences) {
    val homepageEnabled = preferences.getBoolean("homepage_enabled", true)
    val destination = preferences.getString("homepage_destination", "espium") ?: "espium"
    var customUrl by remember(preferences) { mutableStateOf(preferences.getString("homepage_custom_url", "").orEmpty()) }
    val customUrlValid = customUrl.isBlank() || runCatching {
        val uri = java.net.URI(customUrl.trim())
        (uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) && !uri.host.isNullOrBlank()
    }.getOrDefault(false)

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp).padding(top = 12.dp, bottom = 24.dp),
    ) {
        Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            SearchPreferenceSwitch("On", "Use your selected homepage when opening a new tab.", preferences, "homepage_enabled", true)
        }

        SettingsGroupTitle("Wallpapers")
        Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            SearchPreferenceSwitch("Show wallpapers", "Show rotating photo backgrounds from Unsplash on your homepage.", preferences, "wallpapers_enabled", false)
        }

        SettingsGroupTitle("Shortcuts")
        Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            SearchPreferenceSwitch(
                "Shortcuts",
                "Show your saved website shortcuts on the homepage. Add up to 15 with a custom name and URL.",
                preferences,
                "shortcuts_enabled",
                true,
            )
        }

        SettingsGroupTitle("Homepage content")
        Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            Column {
                SearchPreferenceSwitch("Privacy report", "Show blocked tracker and fingerprinting counts.", preferences, "privacy_report_enabled", true)
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f))
                SearchPreferenceSwitch("Continue", "Show a quick link to your most recently visited page.", preferences, "continue_enabled", true)
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f))
                SearchPreferenceSwitch("Recently visited", "Show your recent pages on the homepage.", preferences, "recently_visited_enabled", false)
            }
        }

        SettingsGroupTitle("Open this page")
        Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            Column(Modifier.padding(vertical = 6.dp)) {
                HomepageRadioChoice("Espium homepage", "Your personalized browser start page.", destination == "espium", homepageEnabled) {
                    preferences.edit().putString("homepage_destination", "espium").apply()
                }
                HomepageRadioChoice("Mobile bookmarks", "Open your saved bookmarks in a mobile-friendly list.", destination == "bookmarks", homepageEnabled) {
                    preferences.edit().putString("homepage_destination", "bookmarks").apply()
                }
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp), verticalAlignment = Alignment.Top) {
                    RadioButton(
                        selected = destination == "custom",
                        onClick = { preferences.edit().putString("homepage_destination", "custom").apply() },
                        enabled = homepageEnabled,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    Column(Modifier.weight(1f).padding(start = 10.dp, top = 7.dp)) {
                        Text("Enter custom web address", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = if (homepageEnabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedTextField(
                            value = customUrl,
                            onValueChange = { value ->
                                customUrl = value
                                preferences.edit().putString("homepage_custom_url", value.trim()).putString("homepage_destination", "custom").apply()
                            },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            enabled = homepageEnabled,
                            singleLine = true,
                            placeholder = { Text("https://example.com") },
                            isError = !customUrlValid,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                        )
                        if (!customUrlValid) Text("Enter a valid http:// or https:// address.", Modifier.padding(start = 4.dp, top = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }

        SettingsGroupTitle("Opening screen")
        Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            Column(Modifier.padding(vertical = 6.dp)) {
                HomepageRadioChoice("Homepage", "Start with the selected homepage every time.", preferences.getString("opening_screen", "last_tab") == "homepage", true) {
                    preferences.edit().putString("opening_screen", "homepage").apply()
                }
                HomepageRadioChoice("Last tab", "Return to the last standard tab you were viewing.", preferences.getString("opening_screen", "last_tab") == "last_tab", true) {
                    preferences.edit().putString("opening_screen", "last_tab").apply()
                }
                HomepageRadioChoice("Homepage after four hours of inactivity", "Resume your last tab unless Espium was away for four hours.", preferences.getString("opening_screen", "last_tab") == "after_four_hours", true) {
                    preferences.edit().putString("opening_screen", "after_four_hours").apply()
                }
            }
        }
    }
}

@Composable
internal fun TabSettingsPage(preferences: android.content.SharedPreferences) {
    var revision by remember { mutableIntStateOf(0) }
    val tabPrefListener = remember(preferences) {
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in setOf("tab_layout", "close_tabs_after", "inactive_tabs_enabled", "tab_groups_enabled")) revision++
        }
    }
    DisposableEffect(preferences) {
        preferences.registerOnSharedPreferenceChangeListener(tabPrefListener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(tabPrefListener) }
    }
    val layout = remember(revision) { preferences.getString("tab_layout", "grid") ?: "grid" }
    val closeAfter = remember(revision) { preferences.getString("close_tabs_after", "never") ?: "never" }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(top = 12.dp, bottom = 24.dp)) {
        SettingsGroupTitle("Tab layout")
        Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            Column {
                TabRadioChoice("List", layout == "list") { preferences.edit().putString("tab_layout", "list").apply() }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f))
                TabRadioChoice("Grid", layout == "grid") { preferences.edit().putString("tab_layout", "grid").apply() }
            }
        }
        SettingsGroupTitle("Close tabs")
        Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            Column {
                listOf("never" to "Never", "one_day" to "After one day", "one_week" to "After one week", "one_month" to "After one month").forEachIndexed { index, (value, label) ->
                    if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f))
                    TabRadioChoice(label, closeAfter == value) { preferences.edit().putString("close_tabs_after", value).apply() }
                }
            }
        }
        SettingsGroupTitle("Tab organization")
        Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            Column {
                SearchPreferenceSwitch("Inactive tabs", "Move tabs you haven’t viewed for two weeks to the inactive section.", preferences, "inactive_tabs_enabled", true)
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f))
                SearchPreferenceSwitch("Tab groups", "Organize your tabs into groups you can name and save.", preferences, "tab_groups_enabled", true)
            }
        }
    }
}

@Composable
private fun TabRadioChoice(title: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 58.dp).padding(horizontal = 16.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onClick)
        Text(title, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun HomepageRadioChoice(title: String, description: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).heightIn(min = 58.dp).padding(horizontal = 16.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick, enabled = enabled)
        Column(Modifier.padding(start = 10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

