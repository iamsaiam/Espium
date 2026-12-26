package com.aroet.espium.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aroet.espium.browser.SearchEngine
import com.aroet.espium.data.AutofillRepository
import java.net.URL
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.aroet.espium.ui.common.SearchEngineIcon
import com.aroet.espium.ui.common.SEARCH_BAR_ENGINES
import com.aroet.espium.ui.common.searchEngineDisplayName

@Composable
internal fun SettingsHome(
    category: String?, query: String, homepagePreferences: android.content.SharedPreferences,
    browserDownloadPreferences: android.content.SharedPreferences,
    languagePreferences: android.content.SharedPreferences,
    appearancePreferences: android.content.SharedPreferences,
    searchPreferences: android.content.SharedPreferences,
    homePreferencesForAppearance: android.content.SharedPreferences,
    browserViewModel: com.aroet.espium.browser.BrowserViewModel,
    onTranslateEnabledChange: (Boolean) -> Unit,
    accessibilityPreferences: android.content.SharedPreferences,
    onDefaultTextZoomChange: (Int) -> Unit,
    onAutomaticFontSizeChange: (Boolean) -> Unit,
    onForceEnableZoomChange: (Boolean) -> Unit,
    onFontInflationChange: (Boolean) -> Unit,
    currentSiteHost: String,
    onSiteTextZoomChange: (String, Int) -> Unit,
    askDownloadLocation: Boolean,
    onAskDownloadLocationChange: (Boolean) -> Unit, onQueryChange: (String) -> Unit,
    searchEngine: SearchEngine, privateSearchEngine: SearchEngine,
    customEngineName: String, customSearchTemplate: String?, customSuggestionTemplate: String?, availableSearchEngines: List<SearchEngine>,
    onSaveCustomEngine: (String, String) -> Unit, onSaveCustomSuggestionTemplate: (String?) -> Unit, onRemoveCustomEngine: () -> Unit,
    onSearchEngineChange: (SearchEngine) -> Unit,
    onPrivateSearchEngineChange: (SearchEngine) -> Unit,
    onOpenUrl: (String) -> Unit = {},
    onCategorySelected: (String) -> Unit, onBack: () -> Unit,
) {
    var searchExpanded by remember { mutableStateOf(query.isNotBlank()) }
    val searchFocusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(category, searchExpanded) {
        if (category == null && searchExpanded) runCatching { searchFocusRequester.requestFocus() }
    }
    val context = LocalContext.current
    val autofillRepository = remember(context) { AutofillRepository(context) }
    val sections = listOf(
        "Display" to listOf("Media" to Icons.Default.VideoLibrary, "Appearance" to Icons.Default.Palette, "Accessibility" to Icons.Default.Accessibility),
        "General" to listOf("Search engine" to Icons.Default.Search, "Homepage" to Icons.Default.Home, "Tabs" to Icons.Default.Tab, "Language" to Icons.Default.Language, "Extensions" to Icons.Default.Extension, "Default browser" to Icons.Default.OpenInBrowser, "Site settings" to Icons.Default.SettingsApplications, "Downloads" to Icons.Default.FileDownload, "Clear browsing data" to Icons.Default.DeleteSweep),
        "Privacy and security" to listOf("Autofill" to Icons.Default.Password, "Payment methods" to Icons.Default.CreditCard, "Addresses and more" to Icons.Default.LocationOn),
    )
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = {
                if (category == null && searchExpanded) {
                    onQueryChange("")
                    searchExpanded = false
                    focusManager.clearFocus()
                } else {
                    onBack()
                }
            }) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    if (category == null && searchExpanded) "Close settings search" else "Back",
                )
            }
            if (category == null && searchExpanded) {
                Row(
                    Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Search, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        modifier = Modifier.weight(1f).padding(start = 10.dp).focusRequester(searchFocusRequester),
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        decorationBox = { inner ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (query.isEmpty()) Text("Search settings", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                inner()
                            }
                        },
                    )
                }
            } else {
                Text(
                    if (category == "Language") "Languages" else category ?: "Settings",
                    Modifier.weight(1f).padding(start = 8.dp),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (category != null || !searchExpanded) {
                IconButton(onClick = {
                    if (category != null) onBack()
                    searchExpanded = true
                }) { Icon(Icons.Default.Search, "Search settings") }
            }
        }
        if (category == null) {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(top = 12.dp, bottom = 16.dp)) {
                var matchCount = 0
                sections.forEach { (section, entries) ->
                    val visible = entries.filter { (title, _) -> query.isBlank() || title.contains(query, true) || section.contains(query, true) }
                    if (visible.isNotEmpty()) {
                        matchCount += visible.size
                        Text(section, Modifier.padding(start = 13.dp, top = 16.dp, bottom = 12.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                        Column {
                            visible.forEachIndexed { index, (title, icon) ->
                                val shape = settingsItemShape(index, visible.size)
                                Row(Modifier.fillMaxWidth().padding(bottom = 2.dp).clip(shape).background(MaterialTheme.colorScheme.surfaceVariant).clickable { onCategorySelected(title) }.heightIn(min = 58.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                                    Text(title, Modifier.padding(start = 18.dp), style = MaterialTheme.typography.titleMedium)
                                }
                            }
                        }
                    }
                }
                if (matchCount == 0) Text("No matching settings", Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else if (category == "Tabs") {
            Box(Modifier.fillMaxWidth().weight(1f)) { TabSettingsPage(homepagePreferences) }
        } else if (category == "Homepage") {
            Box(Modifier.fillMaxWidth().weight(1f)) { HomepageSettingsPage(homepagePreferences) }
        } else if (category == "Search engine") {
            Box(Modifier.fillMaxWidth().weight(1f)) {
                SearchEngineSettingsPage(
                    standardEngine = searchEngine,
                    privateEngine = privateSearchEngine,
                    customEngineName = customEngineName,
                    customSearchTemplate = customSearchTemplate,
                    customSuggestionTemplate = customSuggestionTemplate,
                    availableEngines = availableSearchEngines,
                    onStandardEngineChange = onSearchEngineChange,
                    onPrivateEngineChange = onPrivateSearchEngineChange,
                    onSaveCustomEngine = onSaveCustomEngine,
                    onSaveCustomSuggestionTemplate = onSaveCustomSuggestionTemplate,
                    onRemoveCustomEngine = onRemoveCustomEngine,
                )
            }
        } else if (category == "Extensions") {
            Box(Modifier.fillMaxWidth().weight(1f)) {
                ExtensionsSettingsPage(model = browserViewModel, onOpenUrl = { url ->
                    onBack()
                    onOpenUrl(url)
                })
            }
        } else if (category == "Default browser") {
            Box(Modifier.fillMaxWidth().weight(1f)) { DefaultBrowserSettingsPage() }
        } else if (category == "Media") {
            Box(Modifier.fillMaxWidth().weight(1f)) { MediaSettingsPage(context.getSharedPreferences("browser_media_settings", android.content.Context.MODE_PRIVATE)) }
        } else if (category == "Autofill") {
            Box(Modifier.fillMaxWidth().weight(1f)) { AutofillSettingsPage(autofillRepository) }
        } else if (category == "Payment methods") {
            Box(Modifier.fillMaxWidth().weight(1f)) { PaymentMethodsSettingsPage(autofillRepository) }
        } else if (category == "Addresses and more") {
            Box(Modifier.fillMaxWidth().weight(1f)) { AddressesSettingsPage(autofillRepository) }
        } else if (category == "Downloads") {
            Box(Modifier.fillMaxWidth().weight(1f)) {
                BrowserDownloadsSettingsPage(
                    askDownloadLocation = askDownloadLocation,
                    onAskDownloadLocationChange = onAskDownloadLocationChange,
                    preferences = browserDownloadPreferences,
                )
            }
        } else if (category == "Language") {
            Box(Modifier.fillMaxWidth().weight(1f)) { LanguageSettingsPage(languagePreferences, onTranslateEnabledChange) }
        } else if (category == "Appearance") {
            Box(Modifier.fillMaxWidth().weight(1f)) {
                AppearanceSettingsPage(appearancePreferences, searchPreferences, homePreferencesForAppearance)
            }
        } else if (category == "Accessibility") {
            Box(Modifier.fillMaxWidth().weight(1f)) {
                AccessibilitySettingsPage(accessibilityPreferences, appearancePreferences, currentSiteHost, onDefaultTextZoomChange, onAutomaticFontSizeChange, onForceEnableZoomChange, onFontInflationChange, onSiteTextZoomChange)
            }
        } else {
            Column(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text("This setting is unavailable.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SearchEngineSettingsPage(
    standardEngine: SearchEngine,
    privateEngine: SearchEngine,
    customEngineName: String,
    customSearchTemplate: String?,
    customSuggestionTemplate: String?,
    availableEngines: List<SearchEngine>,
    onStandardEngineChange: (SearchEngine) -> Unit,
    onPrivateEngineChange: (SearchEngine) -> Unit,
    onSaveCustomEngine: (String, String) -> Unit,
    onSaveCustomSuggestionTemplate: (String?) -> Unit,
    onRemoveCustomEngine: () -> Unit,
) {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("browser_search", android.content.Context.MODE_PRIVATE) }
    var recentSearchRevision by remember { mutableIntStateOf(0) }
    val searchPrefListener = remember(preferences) {
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "recent_search_queries") recentSearchRevision++
        }
    }
    DisposableEffect(preferences) {
        preferences.registerOnSharedPreferenceChangeListener(searchPrefListener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(searchPrefListener) }
    }
    val recentSearchCount = remember(recentSearchRevision) {
        runCatching { org.json.JSONArray(preferences.getString("recent_search_queries", "[]")).length() }.getOrDefault(0)
    }
    var showCustomDialog by remember { mutableStateOf(false) }
    var draftEngineName by remember(customEngineName) { mutableStateOf(customEngineName) }
    var draftEngineTemplate by remember(customSearchTemplate) { mutableStateOf(customSearchTemplate.orEmpty()) }
    var draftSuggestionTemplate by remember(customSuggestionTemplate) { mutableStateOf(customSuggestionTemplate.orEmpty()) }
    var customEngineError by remember { mutableStateOf<String?>(null) }
    Column(
        Modifier.fillMaxWidth().fillMaxHeight().verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp).padding(top = 12.dp, bottom = 24.dp),
    ) {
        SettingsGroupTitle("Currently used search engines")
        Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            Column {
                EngineSettingRow("Standard tab", standardEngine, customEngineName, availableEngines, onStandardEngineChange)
                HorizontalDivider(Modifier.padding(start = 18.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f))
                EngineSettingRow("Private tab", privateEngine, customEngineName, availableEngines, onPrivateEngineChange)
            }
        }

        SettingsGroupTitle("Quick search engines")
        Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                Text("Tap to set the standard tab engine. DuckDuckGo, Google, and Bing are the three address-bar choices.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                SEARCH_BAR_ENGINES.chunked(3).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { engine ->
                            FilterChip(
                                selected = engine == standardEngine,
                                onClick = { onStandardEngineChange(engine) },
                                label = { Text(searchEngineDisplayName(engine, customEngineName), maxLines = 1) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                if (!customSearchTemplate.isNullOrBlank()) {
                    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(customEngineName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(customSearchTemplate, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { draftEngineName = customEngineName; draftEngineTemplate = customSearchTemplate; draftSuggestionTemplate = customSuggestionTemplate.orEmpty(); showCustomDialog = true }) { Text("Edit") }
                        IconButton(onClick = onRemoveCustomEngine) { Icon(Icons.Default.DeleteOutline, "Remove custom engine") }
                    }
                }
                TextButton(onClick = { customEngineError = null; showCustomDialog = true }, modifier = Modifier.padding(top = 4.dp)) {
                    Icon(if (customSearchTemplate.isNullOrBlank()) Icons.Default.Add else Icons.Default.Edit, null, modifier = Modifier.size(18.dp))
                    Text(if (customSearchTemplate.isNullOrBlank()) "Add a custom search engine" else "Add or edit custom search engine", Modifier.padding(start = 8.dp))
                }
            }
        }

        if ((standardEngine == SearchEngine.CUSTOM || privateEngine == SearchEngine.CUSTOM) && customSuggestionTemplate.isNullOrBlank()) {
            Text(
                "Add a suggestion URL to the custom engine to receive live suggestions when it is selected.",
                Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SettingsGroupTitle("Search suggestions")
        Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            Column {
                SearchPreferenceSwitch("Show browser suggestions", "Use browsing history, bookmarks, and recent searches in the address bar.", preferences, "show_browser_suggestions", true)
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f))
                SearchPreferenceSwitch("Show search suggestions", "Send text to the selected engine and show its live suggestions as you type.", preferences, "show_search_suggestions", true)
                SearchPreferenceSwitch("Show in private sessions", "Allow browser and online search suggestions in private tabs.", preferences, "show_suggestions_private", false)
                SearchPreferenceSwitch("Show recent searches", "Show your recent searches when the address bar is empty.", preferences, "show_recent_searches", true)
                if (recentSearchCount > 0) {
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f))
                    TextButton(
                        onClick = { preferences.edit().putString("recent_search_queries", "[]").apply() },
                        modifier = Modifier.padding(start = 8.dp),
                    ) {
                        Icon(Icons.Default.DeleteSweep, null, modifier = Modifier.size(18.dp))
                        Text("Clear recent searches", Modifier.padding(start = 8.dp))
                    }
                }
            }
        }

        SettingsGroupTitle("Address bar · Espium Suggest")
        Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            Column {
                SearchPreferenceSwitch("Search browsing history", "Suggest matching pages from your browsing history.", preferences, "suggest_history", true)
                SearchPreferenceSwitch("Search bookmarks", "Suggest saved bookmarks when you type in the address bar.", preferences, "suggest_bookmarks", true)
            }
        }

        SettingsGroupTitle("Address bar preferences")
        Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            Column {
                SearchPreferenceSwitch("Show clipboard suggestions", "Suggest matching text or links from your clipboard.", preferences, "suggest_clipboard", false)
                SearchPreferenceSwitch("Show voice search", "Show the microphone button while the address bar is focused.", preferences, "suggest_voice_search", true)
                SearchPreferenceSwitch("Autocomplete URLs", "Suggest opening a website when you type a domain or URL prefix.", preferences, "autocomplete_urls", true)
            }
        }
    }
    if (showCustomDialog) {
        AlertDialog(
            onDismissRequest = { showCustomDialog = false },
            title = { Text(if (customSearchTemplate.isNullOrBlank()) "Add search engine" else "Edit search engine") },
            text = {
                Column {
                    OutlinedTextField(value = draftEngineName, onValueChange = { draftEngineName = it; customEngineError = null }, label = { Text("Name") }, singleLine = true)
                    OutlinedTextField(value = draftEngineTemplate, onValueChange = { draftEngineTemplate = it; customEngineError = null }, label = { Text("Search URL") }, supportingText = { Text("Include %s where the search terms go.") }, singleLine = true, modifier = Modifier.padding(top = 10.dp))
                    OutlinedTextField(value = draftSuggestionTemplate, onValueChange = { draftSuggestionTemplate = it; customEngineError = null }, label = { Text("Suggestion URL (optional)") }, supportingText = { Text("Include %s for live suggestions from this engine.") }, singleLine = true, modifier = Modifier.padding(top = 10.dp))
                    customEngineError?.let { Text(it, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val template = draftEngineTemplate.trim()
                    val valid = runCatching { java.net.URI(template.replace("%s", "search")).let { it.scheme in setOf("http", "https") && !it.host.isNullOrBlank() } }.getOrDefault(false)
                    when {
                        draftEngineName.isBlank() -> customEngineError = "Enter a name for this search engine."
                        !template.contains("%s") -> customEngineError = "The URL must contain %s as the query placeholder."
                        !valid -> customEngineError = "Enter a valid http or https search URL."
                        draftSuggestionTemplate.isNotBlank() && !runCatching { java.net.URI(draftSuggestionTemplate.trim().replace("%s", "search")).let { it.scheme in setOf("http", "https") && !it.host.isNullOrBlank() && draftSuggestionTemplate.contains("%s") } }.getOrDefault(false) -> customEngineError = "Enter a valid suggestion URL with %s, or leave it blank."
                        else -> {
                            onSaveCustomEngine(draftEngineName.trim(), template)
                            onSaveCustomSuggestionTemplate(draftSuggestionTemplate.trim().takeIf { it.isNotBlank() })
                            showCustomDialog = false
                        }
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showCustomDialog = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun EngineSettingRow(title: String, engine: SearchEngine, customName: String, engines: List<SearchEngine>, onEngineChange: (SearchEngine) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().clickable { expanded = true }.heightIn(min = 58.dp).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(searchEngineDisplayName(engine, customName), Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SearchEngineIcon(engine, 28.dp)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            engines.forEach { option ->
                DropdownMenuItem(
                    text = { Text(searchEngineDisplayName(option, customName)) },
                    leadingIcon = { SearchEngineIcon(option, 22.dp) },
                    trailingIcon = if (option == engine) ({ Icon(Icons.Default.Check, null) }) else null,
                    onClick = { onEngineChange(option); expanded = false },
                )
            }
        }
    }
}


