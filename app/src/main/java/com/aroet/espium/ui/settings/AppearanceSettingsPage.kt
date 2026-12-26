package com.aroet.espium.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private data class AppearanceToggle(val key: String, val title: String, val description: String? = null, val default: Boolean = true)

@Composable
internal fun AppearanceSettingsPage(
    preferences: android.content.SharedPreferences,
    searchPreferences: android.content.SharedPreferences,
    homepagePreferences: android.content.SharedPreferences,
) {
    var revision by remember { mutableIntStateOf(0) }
    val prefListener = remember(preferences) {
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
    }
    DisposableEffect(preferences) {
        preferences.registerOnSharedPreferenceChangeListener(prefListener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(prefListener) }
    }
    val homePrefListener = remember(homepagePreferences) {
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
    }
    DisposableEffect(homepagePreferences) {
        homepagePreferences.registerOnSharedPreferenceChangeListener(homePrefListener)
        onDispose { homepagePreferences.unregisterOnSharedPreferenceChangeListener(homePrefListener) }
    }
    val themeMode = remember(revision) { preferences.getString("theme_mode", "system") ?: "system" }
    val dynamicColors = remember(revision) { preferences.getBoolean("dynamic_colors", false) }
    val appFontStyle = remember(revision) { preferences.getString("app_font_style", "claude") ?: "claude" }
    val bottomToolbarEnabled = remember(revision) { preferences.getBoolean("bottom_toolbar_enabled", true) }
    val autoHideBrowserBars = remember(revision) { preferences.getBoolean("auto_hide_browser_bars", true) }
    val addressBarAtBottom = remember(revision) { preferences.getBoolean("address_bar_bottom", true) }
    var activeDialog by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(top = 12.dp, bottom = 24.dp)) {
        SettingsGroupTitle("Navigation")
        SettingsCardGroup(cornerRadius = 10.dp) {
            AppearanceActionRow(Icons.Default.Brightness6, "Theme", when (themeMode) {
                "light" -> "Light"
                "dark" -> "Dark"
                else -> "System default"
            }) { activeDialog = "theme" }
            AppearanceDivider()
            AppearanceActionRow(Icons.Default.FontDownload, "App font style", if (appFontStyle == "sans") "Standard Sans-Serif" else "Editorial Serif") {
                activeDialog = "font_style"
            }
            AppearanceDivider()
            AppearanceSwitchRow(Icons.Default.ColorLens, "Dynamic colors", "Use colors from your device wallpaper.", dynamicColors) {
                preferences.edit().putBoolean("dynamic_colors", it).apply()
            }
            AppearanceDivider()
            AppearanceActionRow(Icons.Default.Build, "Customize menu") { activeDialog = "menu" }
            AppearanceDivider()
            AppearanceActionRow(Icons.Default.Bolt, "Toolbar shortcuts") { activeDialog = "toolbar" }
            AppearanceDivider()
            AppearanceActionRow(Icons.Default.Search, "Address bar") { activeDialog = "address" }
            AppearanceDivider()
            AppearanceSwitchRow(
                Icons.Default.PhoneAndroid,
                "Bottom navigation toolbar",
                "Show quick navigation and tab controls at the bottom.",
                bottomToolbarEnabled,
            ) { preferences.edit().putBoolean("bottom_toolbar_enabled", it).apply() }
            AppearanceDivider()
            AppearanceSwitchRow(
                Icons.Default.SwapVert,
                "Auto-hide browser bars",
                "Hide while scrolling down; show when scrolling up or at the top of a page.",
                autoHideBrowserBars,
            ) { preferences.edit().putBoolean("auto_hide_browser_bars", it).apply() }
        }

        Spacer(Modifier.height(2.dp))
        SettingsCardGroup(cornerRadius = 10.dp) {
            AppearanceActionRow(Icons.Default.Search, "Address bar position", if (addressBarAtBottom) "Bottom" else "Top") {
                activeDialog = "address_position"
            }
            AppearanceDivider()
            AppearanceSwitchRow(
                Icons.Default.Wallpaper,
                "Homepage wallpaper",
                "Show rotating Unsplash photo backgrounds on the home page.",
                homepagePreferences.getBoolean("wallpapers_enabled", false),
            ) { homepagePreferences.edit().putBoolean("wallpapers_enabled", it).apply() }
            AppearanceDivider()
            AppearanceSwitchRow(
                Icons.Default.Shield,
                "Privacy stats",
                "Show blocked trackers and savings on the home page.",
                homepagePreferences.getBoolean("privacy_report_enabled", true),
            ) { homepagePreferences.edit().putBoolean("privacy_report_enabled", it).apply() }
        }
    }

    when (activeDialog) {
        "address_position" -> AlertDialog(
            onDismissRequest = { activeDialog = null },
            title = { Text("Address bar position") },
            text = {
                Column {
                    listOf(false to "Top", true to "Bottom").forEach { (atBottom, label) ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                preferences.edit().putBoolean("address_bar_bottom", atBottom).apply()
                                activeDialog = null
                            }.padding(vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = addressBarAtBottom == atBottom,
                                onClick = {
                                    preferences.edit().putBoolean("address_bar_bottom", atBottom).apply()
                                    activeDialog = null
                                },
                            )
                            Text(label, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { activeDialog = null }) { Text("Done") } },
        )
        "theme" -> AlertDialog(
            onDismissRequest = { activeDialog = null },
            title = { Text("Theme") },
            text = {
                Column {
                    listOf("system" to "System default", "light" to "Light", "dark" to "Dark").forEach { (value, title) ->
                        Row(Modifier.fillMaxWidth().clickable { preferences.edit().putString("theme_mode", value).apply(); activeDialog = null }.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = themeMode == value, onClick = { preferences.edit().putString("theme_mode", value).apply(); activeDialog = null })
                            Text(title, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { activeDialog = null }) { Text("Done") } },
        )
        "font_style" -> AlertDialog(
            onDismissRequest = { activeDialog = null },
            title = { Text("App font style") },
            text = {
                Column {
                    listOf("claude" to "Editorial Serif", "sans" to "Standard Sans-Serif").forEach { (value, title) ->
                        Row(Modifier.fillMaxWidth().clickable { preferences.edit().putString("app_font_style", value).apply(); activeDialog = null }.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = appFontStyle == value, onClick = { preferences.edit().putString("app_font_style", value).apply(); activeDialog = null })
                            Text(title, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { activeDialog = null }) { Text("Done") } },
        )
        "menu", "toolbar", "address" -> {
            val (title, toggles, togglePreferences) = when (activeDialog) {
                "menu" -> Triple("Customize menu", listOf(
                    AppearanceToggle("menu_new_tab", "New tab"), AppearanceToggle("menu_new_private_tab", "New Incognito tab"),
                    AppearanceToggle("menu_tabs", "Tabs"), AppearanceToggle("menu_detected_videos", "Detected videos"),
                    AppearanceToggle("menu_bookmarks", "Bookmarks"),
                    AppearanceToggle("menu_desktop_site", "Desktop site"), AppearanceToggle("menu_downloads", "Downloads"),
                    AppearanceToggle("menu_history", "History"), AppearanceToggle("menu_settings", "Settings"),
                    AppearanceToggle("menu_clear_data", "Clear browsing data"),
                ), preferences)
                "toolbar" -> Triple("Toolbar shortcuts", listOf(
                    AppearanceToggle("toolbar_home", "Home"),
                    AppearanceToggle("toolbar_back", "Back", default = true),
                    AppearanceToggle("toolbar_new_tab", "Add page", default = true),
                    AppearanceToggle("toolbar_videos", "Detected videos", default = false),
                    AppearanceToggle("toolbar_tabs", "Tabs"),
                    AppearanceToggle("toolbar_menu", "More options"),
                ), preferences)
                else -> Triple("Address bar", listOf(
                    AppearanceToggle("show_browser_suggestions", "Browser suggestions", "Show history and bookmark suggestions."),
                    AppearanceToggle("show_search_suggestions", "Search suggestions", "Show suggestions from the selected search engine."),
                    AppearanceToggle("suggest_voice_search", "Voice search", "Show the microphone button while typing."),
                    AppearanceToggle("autocomplete_urls", "Autocomplete URLs", "Complete known addresses as you type."),
                    AppearanceToggle("suggest_clipboard", "Clipboard suggestions", "Suggest a copied web address." , false),
                ), searchPreferences)
            }
            AlertDialog(
                onDismissRequest = { activeDialog = null },
                title = { Text(title) },
                text = {
                    Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                        toggles.forEachIndexed { index, toggle ->
                            if (index > 0) AppearanceDivider()
                            SearchPreferenceSwitch(toggle.title, toggle.description, togglePreferences, toggle.key, toggle.default)
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { activeDialog = null }) { Text("Done") } },
            )
        }
    }
}

