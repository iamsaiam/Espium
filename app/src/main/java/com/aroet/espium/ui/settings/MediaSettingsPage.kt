package com.aroet.espium.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun MediaSettingsPage(preferences: android.content.SharedPreferences) {
    var revision by remember { mutableIntStateOf(0) }
    val preferenceListener = remember(preferences) {
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
    }
    DisposableEffect(preferences) {
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener) }
    }
    val general = listOf(
        MediaSetting("background_play", "Background play", "Keep audio playing when you switch tabs or turn off the screen.", true),
    )
    val youtube = listOf(
        MediaSetting("open_youtube_in_espium", "Open YouTube links in Espium", "Open YouTube links from other apps in Espium instead of the YouTube app.", true),
        MediaSetting("youtube_block_shorts", "Block YouTube Shorts", "Hide Shorts shelves and videos from YouTube pages and search results."),
        MediaSetting("youtube_block_playables", "Block YouTube Playables", "Hide Playables links and game shelves on YouTube."),
        MediaSetting("youtube_block_recommended", "Block YouTube recommended content", "Hide suggested videos, Up next, and end-screen recommendations."),
        MediaSetting("youtube_block_distractions", "Block YouTube distracting elements", "Hide comments, sign-in prompts, video information, and player menus."),
        MediaSetting("youtube_block_thumbnails", "Block YouTube thumbnails", "Hide video thumbnails on YouTube pages and search results."),
        MediaSetting("youtube_block_dubbed", "Block auto-dubbed videos", "Hide videos labelled as auto-dubbed in YouTube lists."),
        MediaSetting("youtube_block_members_only", "Block members-only videos", "Hide members-only videos from YouTube lists."),
    )

    key(revision) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(top = 12.dp, bottom = 24.dp)) {
            SettingsGroupTitle("General")
            SettingsCardGroup(cornerRadius = 10.dp) {
                general.forEachIndexed { index, setting ->
                    if (index > 0) AppearanceDivider()
                    MediaSettingRow(setting, preferences.getBoolean(setting.key, setting.default)) {
                        preferences.edit().putBoolean(setting.key, it).apply()
                    }
                }
            }
            SettingsGroupTitle("YouTube")
            SettingsCardGroup(cornerRadius = 10.dp) {
                youtube.forEachIndexed { index, setting ->
                    if (index > 0) AppearanceDivider()
                    MediaSettingRow(setting, preferences.getBoolean(setting.key, setting.default)) {
                        preferences.edit().putBoolean(setting.key, it).apply()
                    }
                }
            }
            SettingsGroupTitle("Download policy")
            SettingsCardGroup(cornerRadius = 10.dp) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Text(
                        "YouTube downloads are restricted",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "To comply with YouTube's Terms of Service, Espium does not detect YouTube media or show download controls on YouTube pages.",
                        Modifier.padding(top = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private data class MediaSetting(val key: String, val title: String, val description: String, val default: Boolean = false)

@Composable
private fun MediaSettingRow(setting: MediaSetting, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onCheckedChange(!checked) }.heightIn(min = 58.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(setting.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (setting.description.isNotBlank()) Text(setting.description, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

