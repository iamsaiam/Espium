package com.aroet.espium.ui.home

import com.aroet.espium.ui.common.RecentFaviconCache
import com.aroet.espium.ui.browser.cookieBehaviorLabel

import android.net.Uri
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.AdView
import com.aroet.espium.browser.UnsplashWallpaper
import com.aroet.espium.browser.UnsplashWallpaperSource
import com.aroet.espium.browser.BrowserPrivacyStats
import com.aroet.espium.browser.BrowserTab
import com.aroet.espium.data.BrowserPrivacySettings
import com.aroet.espium.data.HistoryEntry
import com.aroet.espium.R
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshotFlow
import com.aroet.espium.ui.common.loadRecentFavicon
import com.aroet.espium.ui.common.rememberPageFavicon

private data class HomeShortcut(val id: String, val name: String, val url: String)

private const val MAX_HOME_SHORTCUTS = 15
private const val HOME_SHORTCUTS_KEY = "saved_home_shortcuts"
private const val DISMISSED_AUTO_SHORTCUTS_KEY = "dismissed_auto_shortcut_hosts"
private const val CONTINUE_DISMISSED_THROUGH_KEY = "continue_dismissed_through"

internal object FocusHomeColors {
    val Background = Color(0xFF262624)
    val Surface = Color(0xFF30302E)
    val Border = Color(0xFF454542)
    val Text = Color(0xFFF5F4EE)
    val Muted = Color(0xFFC2C0B6)
    val Dim = Color(0xFF6B6A64)
    val Accent = Color(0xFFE58B6D)
    val Violet = Color(0xFFD9B8A0)
    val Chip = Color(0xFF393937)
}

private fun loadHomeShortcuts(preferences: android.content.SharedPreferences): List<HomeShortcut> = runCatching {
    val saved = org.json.JSONArray(preferences.getString(HOME_SHORTCUTS_KEY, "[]") ?: "[]")
    (0 until saved.length()).mapNotNull { index ->
        saved.optJSONObject(index)?.let { item ->
            val name = item.optString("name").trim()
            val url = item.optString("url").trim()
            if (name.isBlank() || normalizeHomeShortcutUrl(url) == null) null
            else HomeShortcut(item.optString("id").ifBlank { java.util.UUID.randomUUID().toString() }, name, url)
        }
    }.take(MAX_HOME_SHORTCUTS)
}.getOrDefault(emptyList())

private fun saveHomeShortcuts(
    preferences: android.content.SharedPreferences,
    shortcuts: List<HomeShortcut>,
) {
    val saved = org.json.JSONArray()
    shortcuts.take(MAX_HOME_SHORTCUTS).forEach { shortcut ->
        saved.put(org.json.JSONObject().apply {
            put("id", shortcut.id)
            put("name", shortcut.name)
            put("url", shortcut.url)
        })
    }
    preferences.edit().putString(HOME_SHORTCUTS_KEY, saved.toString()).apply()
}

private fun normalizeHomeShortcutUrl(rawUrl: String): String? {
    val trimmed = rawUrl.trim()
    if (trimmed.isBlank()) return null
    val candidate = if (trimmed.contains("://")) trimmed else "https://$trimmed"
    val uri = Uri.parse(candidate)
    return candidate.takeIf {
        uri.scheme in setOf("http", "https") && !uri.host.isNullOrBlank()
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun HomePage(
    bookmarks: Set<String>,
    history: List<HistoryEntry>,
    privacyStats: BrowserPrivacyStats,
    privacySettings: BrowserPrivacySettings,
    tabId: String,
    privateMode: Boolean,
    wallpapersEnabled: Boolean,
    shortcutsEnabled: Boolean,
    privacyReportEnabled: Boolean,
    continueEnabled: Boolean,
    recentlyVisitedEnabled: Boolean,
    bookmarkLanding: Boolean,
    onRemoveBookmark: (String) -> Unit,
    onShowAll: () -> Unit,
    onOpenPrivate: (HistoryEntry) -> Unit,
    onEditRecent: (String, String, String) -> Unit,
    onDeleteRecent: (String) -> Unit,
    onNavigate: (String) -> Unit,
    autoHideBottomToolbar: Boolean,
    bottomContentPadding: androidx.compose.ui.unit.Dp = 0.dp,
    onBottomToolbarVisibilityChange: (Boolean) -> Unit,
) {
    var editingRecent by remember { mutableStateOf<HistoryEntry?>(null) }
    val homeScrollState = rememberScrollState()
    val latestVisibilityCallback by rememberUpdatedState(onBottomToolbarVisibilityChange)
    LaunchedEffect(homeScrollState, autoHideBottomToolbar) {
        if (!autoHideBottomToolbar) {
            latestVisibilityCallback(true)
        } else {
            var lastTogglePosition = homeScrollState.value
            snapshotFlow { homeScrollState.value to homeScrollState.isScrollInProgress }.collect { (scrollY, scrolling) ->
                if (!scrolling) {
                    lastTogglePosition = scrollY
                    if (scrollY == 0) latestVisibilityCallback(true)
                } else {
                    val delta = scrollY - lastTogglePosition
                    when {
                        scrollY <= 0 -> {
                            latestVisibilityCallback(true)
                            lastTogglePosition = scrollY
                        }
                        delta >= 24 -> {
                            latestVisibilityCallback(false)
                            lastTogglePosition = scrollY
                        }
                        delta <= -24 -> {
                            latestVisibilityCallback(true)
                            lastTogglePosition = scrollY
                        }
                    }
                }
            }
        }
    }
    val context = LocalContext.current
    val useWallpaper = wallpapersEnabled && !bookmarkLanding && !privateMode
    var wallpaper by remember(tabId) { mutableStateOf<UnsplashWallpaper?>(null) }
    LaunchedEffect(tabId, useWallpaper) {
        wallpaper = if (useWallpaper) UnsplashWallpaperSource.load(context) else null
    }
    val wallpaperBitmap by produceState<Bitmap?>(initialValue = null, wallpaper?.imageUrl) {
        val imageUrl = wallpaper?.imageUrl ?: return@produceState
        value = UnsplashWallpaperSource.loadImage(context, imageUrl)
    }
    val showWallpaper = useWallpaper && wallpaperBitmap != null
    val baseColorScheme = MaterialTheme.colorScheme
    val useFocusPalette = !privateMode && !bookmarkLanding && !showWallpaper &&
        baseColorScheme.background.luminance() < 0.5f
    val focusColorScheme = if (useFocusPalette) baseColorScheme.copy(
        primary = FocusHomeColors.Accent,
        onPrimary = FocusHomeColors.Background,
        primaryContainer = FocusHomeColors.Chip,
        onPrimaryContainer = FocusHomeColors.Text,
        secondary = FocusHomeColors.Violet,
        onSecondary = FocusHomeColors.Background,
        secondaryContainer = FocusHomeColors.Surface,
        onSecondaryContainer = FocusHomeColors.Text,
        tertiary = FocusHomeColors.Accent,
        onTertiary = FocusHomeColors.Background,
        tertiaryContainer = FocusHomeColors.Chip,
        onTertiaryContainer = FocusHomeColors.Text,
        background = FocusHomeColors.Background,
        onBackground = FocusHomeColors.Text,
        surface = FocusHomeColors.Surface,
        onSurface = FocusHomeColors.Text,
        surfaceVariant = FocusHomeColors.Chip,
        onSurfaceVariant = FocusHomeColors.Muted,
        outline = FocusHomeColors.Border,
        outlineVariant = FocusHomeColors.Border,
    ) else baseColorScheme
    val homeTextColor = if (showWallpaper) Color.White else focusColorScheme.onSurface
    val homeSecondaryTextColor = if (showWallpaper) Color.White.copy(alpha = .82f) else focusColorScheme.onSurfaceVariant
    val recentPages = if (privateMode) emptyList() else history.filter { entry ->
        entry.url.startsWith("https://", ignoreCase = true) || entry.url.startsWith("http://", ignoreCase = true)
    }
    val shortcutPreferences = remember(context) {
        context.getSharedPreferences("browser_home", android.content.Context.MODE_PRIVATE)
    }
    var continueDismissedThrough by remember(shortcutPreferences) {
        mutableLongStateOf(shortcutPreferences.getLong(CONTINUE_DISMISSED_THROUGH_KEY, 0L))
    }
    val continueEntry = recentPages.firstOrNull { it.visitedAt > continueDismissedThrough }
        .takeIf { continueEnabled && !bookmarkLanding && !privateMode }
    var showContinueMenu by remember(continueEntry?.id, continueEntry?.visitedAt) { mutableStateOf(false) }
    val continueFavicon = rememberPageFavicon(continueEntry?.url.orEmpty())
    val recentlyVisitedPages = if (continueEntry != null) recentPages.filterNot { it.id == continueEntry.id } else recentPages
    var homeShortcuts by remember(shortcutPreferences) {
        mutableStateOf(loadHomeShortcuts(shortcutPreferences))
    }
    fun movePinnedShortcut(id: String, direction: Int) {
        val from = homeShortcuts.indexOfFirst { it.id == id }
        val to = from + direction
        if (from < 0 || to !in homeShortcuts.indices) return
        homeShortcuts = homeShortcuts.toMutableList().apply { add(to, removeAt(from)) }
        saveHomeShortcuts(shortcutPreferences, homeShortcuts)
    }
    var showShortcutEditor by remember { mutableStateOf(false) }
    var showPrivacyDetails by remember { mutableStateOf(false) }
    var editingShortcut by remember { mutableStateOf<HomeShortcut?>(null) }
    var dismissedAutoHosts by remember(shortcutPreferences) {
        mutableStateOf(shortcutPreferences.getStringSet(DISMISSED_AUTO_SHORTCUTS_KEY, emptySet())?.toSet().orEmpty())
    }
    val automaticShortcuts = remember(recentPages, homeShortcuts, dismissedAutoHosts) {
        val pinnedHosts = homeShortcuts.mapNotNull { Uri.parse(it.url).host?.lowercase(Locale.ROOT)?.removePrefix("www.") }.toSet()
        recentPages.asSequence()
            .mapNotNull { entry ->
                val host = Uri.parse(entry.url).host?.lowercase(Locale.ROOT)?.removePrefix("www.")
                    ?: return@mapNotNull null
                if (host in pinnedHosts || host in dismissedAutoHosts) return@mapNotNull null
                HomeShortcut("auto:$host", host, entry.url)
            }
            .distinctBy { Uri.parse(it.url).host?.lowercase(Locale.ROOT)?.removePrefix("www.") }
            .take(12)
            .toList()
    }
    MaterialTheme(colorScheme = focusColorScheme) {
    Box(Modifier.fillMaxSize()) {
        if (showWallpaper) {
            Image(
                bitmap = wallpaperBitmap!!.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        }
        if (showWallpaper) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .48f)))
        Column(
            Modifier.fillMaxSize().verticalScroll(homeScrollState)
                .widthIn(max = 640.dp).padding(horizontal = 16.dp).padding(top = 12.dp, bottom = bottomContentPadding),
        ) {

            if (privateMode) {
                Column(
                    Modifier.fillMaxWidth().padding(top = 54.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        ImageVector.vectorResource(R.drawable.ic_incognito),
                        contentDescription = null,
                        modifier = Modifier.size(48.dp),
                        tint = MaterialTheme.colorScheme.tertiary,
                    )
                    Text(
                        "Incognito mode",
                        Modifier.padding(top = 22.dp),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        "Leave no traces",
                        Modifier.padding(top = 6.dp),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                    Surface(
                        Modifier.fillMaxWidth().padding(top = 22.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                    ) {
                        Column(Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
                            Text(
                                "Your private session",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                "Pages you visit and searches you make in Incognito tabs won't be added to your browsing history. Close your Incognito tabs when you're finished.",
                                Modifier.padding(top = 7.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {

                if (!bookmarkLanding) {
                    Text(
                        "Espium",
                        Modifier.fillMaxWidth().padding(top = 48.dp, bottom = 18.dp),
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Serif,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                            fontSize = 44.sp,
                            lineHeight = 50.sp,
                            letterSpacing = (-0.5).sp,
                        ),
                        color = homeTextColor,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }

                if (!bookmarkLanding) {
                    var homeQuery by remember(tabId) { mutableStateOf("") }
                    androidx.compose.material3.OutlinedTextField(
                        value = homeQuery,
                        onValueChange = { homeQuery = it },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 16.dp),
                        singleLine = true,
                        shape = RoundedCornerShape(28.dp),
                        placeholder = { Text("Search or type web address", color = homeSecondaryTextColor) },
                        leadingIcon = { Icon(androidx.compose.material.icons.Icons.Default.Search, null, tint = MaterialTheme.colorScheme.primary) },
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                            onSearch = { if (homeQuery.isNotBlank()) onNavigate(homeQuery.trim()) },
                        ),
                        colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                            focusedTextColor = homeTextColor,
                            unfocusedTextColor = homeTextColor,
                            unfocusedBorderColor = homeSecondaryTextColor.copy(alpha = .35f),
                        ),
                    )
                }

                if (shortcutsEnabled && !bookmarkLanding && !privateMode) {
                    val shortcutIconSurface = when {
                        showWallpaper -> Color.White.copy(alpha = .10f)
                        useFocusPalette -> FocusHomeColors.Chip
                        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .28f)
                    }
                    val addShortcutOutline = if (useFocusPalette) FocusHomeColors.Border else MaterialTheme.colorScheme.outlineVariant
                    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                        val contentWidth = maxWidth.coerceAtLeast(0.dp)
                        val itemCount = 1 + homeShortcuts.size + automaticShortcuts.size
                        val visibleSlotCount = itemCount.coerceAtMost(4).coerceAtLeast(1)
                        val shortcutWidth = if (itemCount > 4) {
                            64.dp
                        } else {
                            ((contentWidth - 10.dp * (visibleSlotCount - 1)) / visibleSlotCount).coerceIn(60.dp, 88.dp)
                        }
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                                item(key = "add-home-shortcut") {
                                    val canAddShortcut = homeShortcuts.size < MAX_HOME_SHORTCUTS
                                    Column(
                                        Modifier.width(shortcutWidth).height(90.dp)
                                            .clickable(
                                                enabled = canAddShortcut,
                                                interactionSource = remember { MutableInteractionSource() },
                                                indication = null,
                                            ) {
                                                editingShortcut = null
                                                showShortcutEditor = true
                                            }
                                            .padding(horizontal = 4.dp, vertical = 4.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Top,
                                    ) {
                                        Box(
                                            modifier = Modifier.size(48.dp).drawBehind {
                                                drawRoundRect(
                                                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(18.dp.toPx()),
                                                    color = addShortcutOutline,
                                                    style = Stroke(
                                                        width = 1.3.dp.toPx(),
                                                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(7f, 6f)),
                                                    ),
                                                )
                                            },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Surface(
                                                modifier = Modifier.size(40.dp),
                                                shape = RoundedCornerShape(14.dp),
                                                color = shortcutIconSurface,
                                            ) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    Icon(Icons.Default.Add, "Add shortcut", modifier = Modifier.size(22.dp), tint = if (canAddShortcut) homeTextColor else homeSecondaryTextColor)
                                                }
                                            }
                                        }
                                        Text(
                                            if (canAddShortcut) "Add" else "15 / 15",
                                            Modifier.fillMaxWidth().padding(top = 5.dp),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = homeTextColor,
                                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                        )
                                    }
                                }
                                items(homeShortcuts, key = { "pinned-${it.id}" }) { shortcut ->
                                    val index = homeShortcuts.indexOfFirst { it.id == shortcut.id }
                                    HomeShortcutRailTile(
                                        shortcut = shortcut,
                                        width = shortcutWidth,
                                        pinned = true,
                                        textColor = homeTextColor,
                                        iconSurface = shortcutIconSurface,
                                        onOpen = { onNavigate(shortcut.url) },
                                        onEdit = { editingShortcut = shortcut; showShortcutEditor = true },
                                        onRemove = {
                                            homeShortcuts = homeShortcuts.filterNot { it.id == shortcut.id }
                                            saveHomeShortcuts(shortcutPreferences, homeShortcuts)
                                        },
                                        onPin = null,
                                        onMoveLeft = if (index > 0) {
                                            { movePinnedShortcut(shortcut.id, -1) }
                                        } else null,
                                        onMoveRight = if (index >= 0 && index < homeShortcuts.lastIndex) {
                                            { movePinnedShortcut(shortcut.id, 1) }
                                        } else null,
                                    )
                                }
                                items(automaticShortcuts, key = { it.id }) { shortcut ->
                                    val host = Uri.parse(shortcut.url).host?.lowercase(Locale.ROOT)?.removePrefix("www.").orEmpty()
                                    HomeShortcutRailTile(
                                        shortcut = shortcut,
                                        width = shortcutWidth,
                                        pinned = false,
                                        textColor = homeTextColor,
                                        iconSurface = shortcutIconSurface,
                                        onOpen = { onNavigate(shortcut.url) },
                                        onEdit = null,
                                        onRemove = {
                                            dismissedAutoHosts = dismissedAutoHosts + host
                                            shortcutPreferences.edit().putStringSet(DISMISSED_AUTO_SHORTCUTS_KEY, dismissedAutoHosts).apply()
                                        },
                                        onPin = if (homeShortcuts.size < MAX_HOME_SHORTCUTS) {
                                            {
                                                homeShortcuts = (homeShortcuts + shortcut.copy(id = java.util.UUID.randomUUID().toString())).take(MAX_HOME_SHORTCUTS)
                                                saveHomeShortcuts(shortcutPreferences, homeShortcuts)
                                            }
                                        } else null,
                                        removeLabel = "Remove from suggestions",
                                    )
                                }
                        }
                    }
                }

                if (privacyReportEnabled && !bookmarkLanding && !privateMode) {
                    val privacyCardShape = RoundedCornerShape(20.dp)
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 14.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { showPrivacyDetails = true },
                        shape = privacyCardShape,
                        color = if (showWallpaper) Color.Black.copy(alpha = .38f) else MaterialTheme.colorScheme.surface,
                        border = null,
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                privacyStats.trackersBlocked.toString(),
                                color = if (showWallpaper) Color.White else MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.displaySmall.copy(fontSize = 38.sp),
                                fontWeight = FontWeight.Bold,
                            )
                            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                                Text(
                                    "Trackers & ads blocked",
                                    color = homeTextColor,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    if (privacyStats.adsBlocked > 0) "${privacyStats.adsBlocked} ads blocked · Tap for details" else "Tap for protection details",
                                    Modifier.padding(top = 3.dp),
                                    color = homeSecondaryTextColor,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = "Protection details",
                                tint = homeSecondaryTextColor,
                                modifier = Modifier.padding(start = 8.dp).size(19.dp),
                            )
                        }
                    }
                }

                if (continueEntry != null) {
                    Text("Continue browsing", Modifier.padding(top = 20.dp, bottom = 8.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = homeTextColor)
                    Box(Modifier.fillMaxWidth()) {
                        Surface(
                            modifier = Modifier.fillMaxWidth().combinedClickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { onNavigate(continueEntry.url) },
                                onLongClick = { showContinueMenu = true },
                            ),
                            shape = RoundedCornerShape(18.dp),
                            color = if (showWallpaper) Color.Black.copy(alpha = .34f) else MaterialTheme.colorScheme.surface,
                            border = null,
                        ) {
                            Row(Modifier.padding(horizontal = 12.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                                Surface(
                                    modifier = Modifier.size(44.dp),
                                    shape = CircleShape,
                                    color = if (showWallpaper) Color.White.copy(alpha = .10f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .28f),
                                ) {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        if (continueFavicon != null) {
                                            Image(
                                                bitmap = continueFavicon.asImageBitmap(),
                                                contentDescription = null,
                                                modifier = Modifier.size(28.dp).clip(RoundedCornerShape(7.dp)),
                                                contentScale = ContentScale.Fit,
                                            )
                                        } else {
                                            Icon(
                                                Icons.Default.History,
                                                null,
                                                modifier = Modifier.size(22.dp),
                                                tint = if (showWallpaper) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                                Column(Modifier.weight(1f).padding(start = 11.dp)) {
                                    Text(continueEntry.title.ifBlank { continueEntry.url }, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = homeTextColor)
                                    Text(runCatching { java.net.URI(continueEntry.url).host.orEmpty() }.getOrDefault(continueEntry.url), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, color = homeSecondaryTextColor)
                                }
                            }
                        }
                        DropdownMenu(
                            expanded = showContinueMenu,
                            onDismissRequest = { showContinueMenu = false },
                            shape = RoundedCornerShape(14.dp),
                            containerColor = MaterialTheme.colorScheme.surface,
                        ) {
                            DropdownMenuItem(
                                text = { Text("Hide from homepage") },
                                leadingIcon = { Icon(Icons.Default.VisibilityOff, null) },
                                onClick = {
                                    showContinueMenu = false
                                    continueDismissedThrough = maxOf(continueDismissedThrough, continueEntry.visitedAt)
                                    shortcutPreferences.edit().putLong(CONTINUE_DISMISSED_THROUGH_KEY, continueDismissedThrough).apply()
                                },
                            )
                        }
                    }
                }

                if (recentlyVisitedEnabled && !bookmarkLanding && (recentPages.isEmpty() || recentlyVisitedPages.isNotEmpty())) {
                    Row(Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Recently visited", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        if (recentlyVisitedPages.isNotEmpty()) {
                            TextButton(onClick = onShowAll, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                                Text("See all")
                                Icon(Icons.AutoMirrored.Filled.ArrowForward, null, modifier = Modifier.padding(start = 3.dp).size(15.dp))
                            }
                        }
                    }
                    if (recentlyVisitedPages.isEmpty()) {
                        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.History, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    if (privateMode) "Private pages won't appear in recent history." else "Pages you visit will appear here.",
                                    Modifier.padding(start = 11.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else {
                        recentlyVisitedPages.take(8).chunked(4).forEach { rowPages ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                rowPages.forEach { entry ->
                                    RecentPageTile(
                                        entry = entry,
                                        modifier = Modifier.weight(1f),
                                        onClick = { onNavigate(entry.url) },
                                        onOpenPrivate = { onOpenPrivate(entry) },
                                        onEdit = { editingRecent = entry },
                                        onDelete = { onDeleteRecent(entry.id) },
                                    )
                                }
                                repeat(4 - rowPages.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }

                if (bookmarkLanding) {
                    Text("Bookmarks", Modifier.padding(top = 18.dp, bottom = 6.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = homeTextColor)
                    if (bookmarks.isEmpty()) {
                        Surface(shape = RoundedCornerShape(14.dp), color = if (showWallpaper) Color.Black.copy(alpha = .34f) else MaterialTheme.colorScheme.surfaceVariant) {
                            Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.BookmarkBorder, null, tint = homeSecondaryTextColor)
                                Text("Your saved pages will appear here.", Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodySmall, color = homeSecondaryTextColor)
                            }
                        }
                    } else {
                        bookmarks.sorted().forEach { url ->
                            HomeBookmarkRow(
                                url = url,
                                textColor = homeTextColor,
                                secondaryTextColor = homeSecondaryTextColor,
                                onOpen = { onNavigate(url) },
                                onRemove = { onRemoveBookmark(url) },
                            )
                        }
                    }
                }

                if (!privateMode && !bookmarkLanding) {
                    HomeAdMobBanner()
                }

            }
        }
        wallpaper?.takeIf { showWallpaper }?.let { credit ->
            Surface(
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 16.dp, bottom = 16.dp),
                shape = RoundedCornerShape(9.dp),
                color = Color.Black.copy(alpha = .30f),
            ) {
                Row(
                    Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Photo by", color = Color.White, style = MaterialTheme.typography.labelMedium)
                    Text(
                        credit.photographer,
                        Modifier.padding(start = 4.dp).widthIn(max = 140.dp)
                            .clickable { onNavigate(credit.photographerUrl) },
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(" on ", Modifier.padding(horizontal = 2.dp), color = Color.White, style = MaterialTheme.typography.labelMedium)
                    Text(
                        "Unsplash",
                        Modifier.clickable { onNavigate(credit.unsplashUrl) },
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
    editingRecent?.let { entry ->
        EditRecentDialog(
            entry = entry,
            onDismiss = { editingRecent = null },
            onSave = { title, url ->
                onEditRecent(entry.id, title, url)
                editingRecent = null
            },
        )
    }
    if (showPrivacyDetails) {
        ModalBottomSheet(
            onDismissRequest = { showPrivacyDetails = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                        Icon(Icons.Default.Shield, null, Modifier.padding(10.dp).size(24.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text("Privacy protection", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text("All-time protection totals", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text(
                    "Tracker totals include known ad, analytics, and social trackers.",
                    Modifier.padding(top = 10.dp, bottom = 14.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                PrivacyDetailRow(Icons.Default.Shield, "Trackers blocked", privacyStats.trackersBlocked, "Known tracking requests blocked")
                PrivacyDetailRow(Icons.Default.Block, "Ads blocked", privacyStats.adsBlocked, "Annoying ads & popup requests blocked")
                PrivacyDetailRow(Icons.Default.Cookie, "Cross-site tracking cookies", privacyStats.cookiesBlocked, "Tracking cookies blocked")
                PrivacyDetailRow(Icons.Default.Fingerprint, "Fingerprinters", privacyStats.fingerprintersBlocked, "Fingerprinting attempts blocked")
                HorizontalDivider(Modifier.padding(vertical = 14.dp))
                Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Security, null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                    Text("Tracking protection", Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium)
                    Text(if (privacySettings.trackingProtectionEnabled) "On" else "Off", style = MaterialTheme.typography.labelLarge, color = if (privacySettings.trackingProtectionEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Cookie, null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                    Text("Cookie protection", Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium)
                    Text(cookieBehaviorLabel(privacySettings.cookieBehavior), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.End)
                }
            }
        }
    }
    if (showShortcutEditor) {
        HomeShortcutEditorDialog(
            shortcut = editingShortcut,
            onDismiss = { showShortcutEditor = false },
            onSave = { name, url ->
                val current = editingShortcut
                homeShortcuts = if (current == null) {
                    (homeShortcuts + HomeShortcut(java.util.UUID.randomUUID().toString(), name, url)).take(MAX_HOME_SHORTCUTS)
                } else {
                    homeShortcuts.map { if (it.id == current.id) it.copy(name = name, url = url) else it }
                }
                saveHomeShortcuts(shortcutPreferences, homeShortcuts)
                showShortcutEditor = false
            },
        )
    }
    }
}

@Composable
private fun HomeShortcutRailTile(
    shortcut: HomeShortcut,
    pinned: Boolean,
    textColor: Color,
    iconSurface: Color,
    onOpen: () -> Unit,
    onEdit: (() -> Unit)?,
    onRemove: (() -> Unit)?,
    onPin: (() -> Unit)?,
    removeLabel: String = "Remove shortcut",
    width: androidx.compose.ui.unit.Dp = 76.dp,
    onMoveLeft: (() -> Unit)? = null,
    onMoveRight: (() -> Unit)? = null,
) {
    var menuExpanded by remember(shortcut.id) { mutableStateOf(false) }
    val host = Uri.parse(shortcut.url).host?.lowercase(Locale.ROOT)?.removePrefix("www.").orEmpty()
    val normalizedHost = host.removePrefix("m.")
    val normalizedName = shortcut.name.trim().lowercase(Locale.ROOT).removePrefix("www.").removePrefix("m.")
    val normalizedHostName = normalizedHost.substringBefore('.')
    val displayName = when {
        normalizedName in setOf("newhdmovie", "newhdmovies", "newhdmovie2") ||
            normalizedHostName in setOf("newhdmovie", "newhdmovies", "newhdmovie2") -> "NewHD Movies"
        normalizedName == normalizedHost -> when (normalizedHost) {
            "google.com" -> "Google"
            "youtube.com" -> "YouTube"
            "x.com", "twitter.com" -> "X"
            "facebook.com" -> "Facebook"
            "xvideos.com" -> "XVideos"
            else -> normalizedHostName.replaceFirstChar { it.uppercase(Locale.ROOT) }.ifBlank { shortcut.name }
        }
        else -> shortcut.name
    }
    val faviconKey = "shortcut:$host"
    var favicon by remember(faviconKey) { mutableStateOf(RecentFaviconCache.icon(faviconKey)) }
    LaunchedEffect(faviconKey, shortcut.url) {
        if (favicon == null && !RecentFaviconCache.isUnavailable(faviconKey)) {
            val loaded = withContext(Dispatchers.IO) { loadRecentFavicon(shortcut.url) }
            if (loaded != null) {
                RecentFaviconCache.cacheIcon(faviconKey, loaded)
                favicon = loaded
            } else {
                RecentFaviconCache.markUnavailable(faviconKey)
            }
        }
    }
    Box(Modifier.width(width).height(90.dp)) {
        Column(
            Modifier.fillMaxSize().combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onOpen,
                onLongClick = { menuExpanded = true },
            ).padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Top,
        ) {
            Box(Modifier.size(48.dp)) {
                Surface(shape = RoundedCornerShape(16.dp), color = iconSurface, modifier = Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (favicon != null) {
                            Image(
                                bitmap = favicon!!.asImageBitmap(),
                                contentDescription = "$host icon",
                                modifier = Modifier.size(28.dp).clip(RoundedCornerShape(7.dp)),
                                contentScale = ContentScale.Fit,
                            )
                        } else {
                            Text(
                                host.take(2).uppercase(Locale.ROOT).ifBlank { "↗" },
                                style = MaterialTheme.typography.titleMedium,
                                color = if (textColor == Color.White) Color.White else MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
                if (pinned) {
                    Surface(
                        modifier = Modifier.align(Alignment.BottomEnd).offset(x = 1.dp, y = 1.dp),
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Icon(
                            Icons.Default.PushPin,
                            "Pinned shortcut",
                            modifier = Modifier.padding(3.dp).size(12.dp),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
            }
            Text(
                displayName,
                Modifier.fillMaxWidth().padding(top = 5.dp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall.copy(lineHeight = 13.sp),
                color = textColor,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            shape = RoundedCornerShape(14.dp),
            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = .90f),
            tonalElevation = 3.dp,
            shadowElevation = 8.dp,
        ) {
            onPin?.let { action -> DropdownMenuItem(
                text = { Text("Pin shortcut") },
                leadingIcon = { Icon(Icons.Default.PushPin, null) },
                onClick = { menuExpanded = false; action() },
            ) }
            onEdit?.let { action -> DropdownMenuItem(
                text = { Text("Edit") },
                leadingIcon = { Icon(Icons.Default.Edit, null) },
                onClick = { menuExpanded = false; action() },
            ) }
            onMoveLeft?.let { action -> DropdownMenuItem(
                text = { Text("Move left") },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) },
                onClick = { menuExpanded = false; action() },
            ) }
            onMoveRight?.let { action -> DropdownMenuItem(
                text = { Text("Move right") },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.ArrowForward, null) },
                onClick = { menuExpanded = false; action() },
            ) }
            onRemove?.let { action -> DropdownMenuItem(
                text = { Text(removeLabel) },
                leadingIcon = { Icon(Icons.Default.Delete, null) },
                onClick = { menuExpanded = false; action() },
            ) }
        }
    }
}

@Composable
private fun HomeShortcutEditorDialog(
    shortcut: HomeShortcut?,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit,
) {
    var name by remember(shortcut?.id) { mutableStateOf(shortcut?.name.orEmpty()) }
    var url by remember(shortcut?.id) { mutableStateOf(shortcut?.url.orEmpty()) }
    var error by remember(shortcut?.id) { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (shortcut == null) "Add shortcut" else "Edit shortcut") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(50); error = null },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it.take(2048); error = null },
                    label = { Text("Website URL") },
                    placeholder = { Text("example.com") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                )
                error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val cleanName = name.trim()
                val normalizedUrl = normalizeHomeShortcutUrl(url)
                when {
                    cleanName.isBlank() -> error = "Enter a name for this shortcut."
                    normalizedUrl == null -> error = "Enter a valid website address."
                    else -> onSave(cleanName, normalizedUrl)
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun HomeAdMobBanner() {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val adWidthDp = maxWidth.value.toInt().coerceAtLeast(1)
        val adSize = remember(adWidthDp) {
            AdSize.getInlineAdaptiveBannerAdSize(adWidthDp, 100)
        }
        var reservedHeightDp by remember(adWidthDp) { mutableIntStateOf(50) }
        var isAdLoaded by remember(adWidthDp) { mutableStateOf(false) }
        var failedToLoad by remember(adWidthDp) { mutableStateOf(false) }
        if (!failedToLoad && isAdLoaded) {
            val adShape = RoundedCornerShape(14.dp)
            Column(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 12.dp)) {
                Text(
                    "ADVERTISEMENT",
                    Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    letterSpacing = 1.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                AndroidView(
                    modifier = Modifier.fillMaxWidth().height(reservedHeightDp.dp)
                        .clip(adShape)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .72f), adShape),
                    factory = { viewContext ->
                        AdView(viewContext).apply {
                            adUnitId = viewContext.getString(R.string.admob_home_banner_unit_id)
                            setAdSize(adSize)
                            adListener = object : AdListener() {
                                override fun onAdLoaded() {
                                    val heightPx = adSize.getHeightInPixels(viewContext)
                                    val density = viewContext.resources.displayMetrics.density
                                    if (heightPx > 0 && density > 0f) {
                                        reservedHeightDp = (heightPx / density).toInt().coerceIn(50, 100)
                                    }
                                    isAdLoaded = true
                                }

                                override fun onAdFailedToLoad(error: LoadAdError) {
                                    failedToLoad = true
                                }
                            }
                            loadAd(AdRequest.Builder().build())
                        }
                    },
                    update = {},
                    onRelease = { it.destroy() },
                )
            }
        }
    }
}

@Composable
private fun PrivacyDetailRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    count: Int,
    detail: String,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .72f),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, modifier = Modifier.size(21.dp), tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(count.toString(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun HomeBookmarkRow(
    url: String,
    textColor: Color,
    secondaryTextColor: Color,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
) {
    val host = runCatching { java.net.URI(url).host?.removePrefix("www.") }.getOrNull().orEmpty()
    val favicon = rememberPageFavicon(url)
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            modifier = Modifier.size(40.dp),
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            if (favicon != null) {
                Image(
                    bitmap = favicon.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize().padding(5.dp).clip(RoundedCornerShape(5.dp)),
                    contentScale = ContentScale.Fit,
                )
            } else {
                Icon(Icons.Default.Language, null, modifier = Modifier.padding(9.dp).size(22.dp), tint = MaterialTheme.colorScheme.primary)
            }
        }
        Column(Modifier.weight(1f).padding(start = 11.dp)) {
            Text(host.ifBlank { url }, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium, color = textColor)
            Text(url, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = secondaryTextColor)
        }
        IconButton(onClick = onRemove) { Icon(Icons.Default.Close, "Remove bookmark", modifier = Modifier.size(18.dp), tint = secondaryTextColor) }
    }
}

@Composable
private fun RecentPageTile(
    entry: HistoryEntry,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onOpenPrivate: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val host = runCatching { java.net.URI(entry.url).host?.removePrefix("www.") }.getOrNull().orEmpty()
    val title = entry.title.ifBlank { host }.takeIf { it.isNotBlank() } ?: entry.url
    var favicon by remember(entry.url) { mutableStateOf(RecentFaviconCache.icon(entry.url)) }
    var showMenu by remember { mutableStateOf(false) }
    LaunchedEffect(entry.url) {
        if (favicon == null && !RecentFaviconCache.isUnavailable(entry.url)) {
            val loaded = withContext(Dispatchers.IO) { loadRecentFavicon(entry.url) }
            if (loaded != null) {
                RecentFaviconCache.cacheIcon(entry.url, loaded)
                favicon = loaded
            } else {
                RecentFaviconCache.markUnavailable(entry.url)
            }
        }
    }
    Box(modifier) {
        Column(
            Modifier.fillMaxWidth().combinedClickable(
                onClick = onClick,
                onLongClick = { showMenu = true },
            ).padding(horizontal = 2.dp, vertical = 5.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant) {
                if (favicon != null) {
                    Image(
                        bitmap = favicon!!.asImageBitmap(),
                        contentDescription = "$host icon",
                        modifier = Modifier.size(54.dp).clip(CircleShape),
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Box(Modifier.size(54.dp), contentAlignment = Alignment.Center) {
                        Text(host.take(2).uppercase().ifBlank { "↗" }, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Text(title, Modifier.padding(top = 7.dp), style = MaterialTheme.typography.labelSmall, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
            DropdownMenuItem(
                text = { Text("Open in private tab") },
                leadingIcon = { Icon(ImageVector.vectorResource(R.drawable.ic_incognito), null) },
                onClick = { showMenu = false; onOpenPrivate() },
            )
            DropdownMenuItem(
                text = { Text("Edit") },
                leadingIcon = { Icon(Icons.Default.Edit, null) },
                onClick = { showMenu = false; onEdit() },
            )
            DropdownMenuItem(
                text = { Text("Delete from history") },
                leadingIcon = { Icon(Icons.Default.Delete, null) },
                onClick = { showMenu = false; onDelete() },
            )
        }
    }
}

@Composable
private fun EditRecentDialog(
    entry: HistoryEntry,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit,
) {
    var title by remember(entry.id) { mutableStateOf(entry.title) }
    var url by remember(entry.id) { mutableStateOf(entry.url) }
    val isValidUrl = url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit recent page") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Address") },
                    singleLine = true,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
        },
        confirmButton = { TextButton(enabled = isValidUrl, onClick = { onSave(title, url) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun TabOverview(
    tabs: List<BrowserTab>,
    activeTabId: Long,
    layout: String,
    inactiveTabsEnabled: Boolean,
    tabGroupsEnabled: Boolean,
    groupNames: List<String>,
    onAssignGroup: (Long, String?) -> Unit,
    onSaveGroup: (String) -> Unit,
    onSelect: (Long) -> Unit,
    onClose: (Long) -> Unit,
    onCreate: () -> Unit,
    onCreatePrivate: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        com.aroet.espium.ui.common.EspiumAdManager.preloadInterstitialAd(context)
    }
    val tabNativeAdState = com.aroet.espium.ui.common.rememberNativeAd()
    var selectedTabIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    fun toggleTabSelection(tabId: Long) {
        selectedTabIds = if (tabId in selectedTabIds) selectedTabIds - tabId else selectedTabIds + tabId
    }

    Dialog(
        onDismissRequest = {
            if (selectedTabIds.isNotEmpty()) selectedTabIds = emptySet() else onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val view = LocalView.current
        val dialogWindow = (view as? DialogWindowProvider)?.window
            ?: (view.parent as? DialogWindowProvider)?.window
            ?: (view.context as? android.app.Activity)?.window
        val overviewBackground = MaterialTheme.colorScheme.background
        val isDarkTheme = androidx.compose.foundation.isSystemInDarkTheme()
        SideEffect {
            dialogWindow?.let { window ->
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
                window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
                @Suppress("DEPRECATION")
                window.statusBarColor = android.graphics.Color.TRANSPARENT
                @Suppress("DEPRECATION")
                window.navigationBarColor = android.graphics.Color.TRANSPARENT
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    @Suppress("DEPRECATION")
                    window.isStatusBarContrastEnforced = false
                    @Suppress("DEPRECATION")
                    window.isNavigationBarContrastEnforced = false
                }
                androidx.core.view.WindowInsetsControllerCompat(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !isDarkTheme
                    isAppearanceLightNavigationBars = !isDarkTheme
                }
            }
        }
        Surface(Modifier.fillMaxSize(), color = overviewBackground) {
            var groupMenuTabId by remember { mutableStateOf<Long?>(null) }
            var createGroupForTab by remember { mutableStateOf<Long?>(null) }
            var newGroupName by remember { mutableStateOf("") }
            var tabSearchQuery by remember { mutableStateOf("") }
            var showInactiveSection by remember { mutableStateOf(false) }
            var clockTick by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(inactiveTabsEnabled) {
                if (inactiveTabsEnabled) while (true) { kotlinx.coroutines.delay(60_000L); clockTick = System.currentTimeMillis() }
            }
            val inactiveAfter = 7L * 24L * 60L * 60L * 1000L
            val duplicateUrls = remember(tabs) {
                tabs.mapNotNull { it.url.takeIf { u -> u.isNotBlank() && u != "about:blank" } }
                    .groupingBy { it }.eachCount().filter { it.value > 1 }.keys
            }
            val inactiveOrDuplicateTabs = remember(tabs, clockTick, inactiveAfter, duplicateUrls, inactiveTabsEnabled) {
                tabs.filter { tab ->
                    tab.id != activeTabId && (
                        (inactiveTabsEnabled && clockTick - tab.lastViewedAt >= inactiveAfter) ||
                        tab.url in duplicateUrls
                    )
                }
            }
            val orderedTabs = remember(tabs, tabSearchQuery, showInactiveSection, inactiveOrDuplicateTabs) {
                var list = tabs
                if (!showInactiveSection && inactiveOrDuplicateTabs.isNotEmpty() && tabSearchQuery.isBlank()) {
                    list = list.filterNot { it in inactiveOrDuplicateTabs }
                }
                if (tabSearchQuery.isNotBlank()) {
                    val query = tabSearchQuery.trim().lowercase(Locale.ROOT)
                    list = list.filter {
                        it.title.lowercase(Locale.ROOT).contains(query) || it.url.lowercase(Locale.ROOT).contains(query)
                    }
                }
                list.sortedWith(compareBy({ it.groupName.orEmpty() }))
            }
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (selectedTabIds.isEmpty()) {
                        Text("Tabs", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    } else {
                        Text(
                            "${selectedTabIds.size} selected",
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (selectedTabIds.size == 1 && tabGroupsEnabled) {
                            val selectedTabId = selectedTabIds.single()
                            Box {
                                IconButton(onClick = { groupMenuTabId = selectedTabId }) {
                                    Icon(Icons.Default.Folder, "Organize selected tab")
                                }
                                DropdownMenu(
                                    expanded = groupMenuTabId == selectedTabId,
                                    onDismissRequest = { groupMenuTabId = null },
                                ) {
                                    DropdownMenuItem(text = { Text("No group") }, onClick = { onAssignGroup(selectedTabId, null); groupMenuTabId = null })
                                    groupNames.forEach { group ->
                                        DropdownMenuItem(text = { Text(group) }, onClick = { onAssignGroup(selectedTabId, group); groupMenuTabId = null })
                                    }
                                    DropdownMenuItem(text = { Text("Create group…") }, onClick = {
                                        createGroupForTab = selectedTabId
                                        newGroupName = ""
                                        groupMenuTabId = null
                                    })
                                }
                            }
                        }
                        IconButton(onClick = {
                            val tabsToClose = selectedTabIds.toList()
                            selectedTabIds = emptySet()
                            tabsToClose.forEach(onClose)
                        }) {
                            Icon(Icons.Default.Delete, "Close selected tabs")
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                if (tabs.size > 2) {
                    OutlinedTextField(
                        value = tabSearchQuery,
                        onValueChange = { tabSearchQuery = it },
                        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                        placeholder = { Text("Search your tabs", style = MaterialTheme.typography.bodyMedium) },
                        leadingIcon = {
                            Icon(
                                Icons.Default.Search,
                                contentDescription = "Search tabs",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        trailingIcon = {
                            if (tabSearchQuery.isNotEmpty()) {
                                IconButton(onClick = { tabSearchQuery = "" }, modifier = Modifier.size(20.dp)) {
                                    Icon(Icons.Default.Close, "Clear search", modifier = Modifier.size(16.dp))
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(24.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            focusedBorderColor = Color.Transparent,
                            unfocusedBorderColor = Color.Transparent,
                        ),
                    )
                }
                if (inactiveOrDuplicateTabs.isNotEmpty() && tabSearchQuery.isBlank()) {
                    Surface(
                        onClick = { showInactiveSection = !showInactiveSection },
                        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    ) {
                        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.tertiaryContainer,
                                ) {
                                    Icon(
                                        Icons.Default.HourglassEmpty,
                                        null,
                                        modifier = Modifier.padding(8.dp).size(20.dp),
                                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                    )
                                }
                                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                    Text(
                                        "(${inactiveOrDuplicateTabs.size}) inactive items",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        "Unused or duplicate tabs and groups",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Icon(
                                    if (showInactiveSection) Icons.Default.KeyboardArrowUp else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = if (showInactiveSection) "Collapse" else "Expand",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (showInactiveSection) {
                                HorizontalDivider(Modifier.padding(vertical = 10.dp))
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        "Tabs not viewed in 7+ days or duplicate",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    TextButton(onClick = {
                                        com.aroet.espium.ui.common.EspiumAdManager.checkAndShowInterstitialAd(context) {
                                            inactiveOrDuplicateTabs.forEach { onClose(it.id) }
                                            showInactiveSection = false
                                        }
                                    }) {
                                        Text("Close all")
                                    }
                                }
                            }
                        }
                    }
                }
                if (orderedTabs.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Column(
                            Modifier.fillMaxWidth().padding(horizontal = 34.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant) {
                                Icon(
                                    Icons.Default.Tab,
                                    contentDescription = null,
                                    modifier = Modifier.padding(20.dp).size(32.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Text(
                                "You'll find your tabs here",
                                Modifier.padding(top = 18.dp),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                            Text(
                                "Open a new tab to start browsing.",
                                Modifier.padding(top = 6.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                        }
                    }
                } else LazyVerticalGrid(
                    columns = GridCells.Fixed(if (layout == "list") 1 else 2),
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (!tabNativeAdState.failedToLoad && !tabNativeAdState.isLoading && tabNativeAdState.nativeAd != null && tabSearchQuery.isBlank() && selectedTabIds.isEmpty()) {
                        item(key = "native-ad-tab-tile") {
                            com.aroet.espium.ui.common.TabGridNativeAdTile(
                                nativeAdState = tabNativeAdState,
                                layout = layout,
                            )
                        }
                    }
                    items(orderedTabs, key = { it.id }) { tab ->
                        val active = tab.id == activeTabId
                        val markedForClose = tab.id in selectedTabIds
                        val selectionMode = selectedTabIds.isNotEmpty()
                        val isInactive = inactiveTabsEnabled && !active && clockTick - tab.lastViewedAt >= inactiveAfter
                        val homeTab = tab.url.isBlank() || tab.url == "about:blank"
                        val host = remember(tab.url) {
                            runCatching { Uri.parse(tab.url).host.orEmpty() }.getOrDefault("")
                        }
                        val title = when {
                            homeTab -> "Home"
                            tab.title.isNotBlank() && tab.title != "New tab" -> tab.title
                            host.isNotBlank() -> host
                            else -> "New tab"
                        }
                        var favicon by remember(tab.url) { mutableStateOf(RecentFaviconCache.icon(tab.url)) }
                        LaunchedEffect(tab.url) {
                            if (favicon == null && tab.url.startsWith("http") && !RecentFaviconCache.isUnavailable(tab.url)) {
                                val loaded = withContext(Dispatchers.IO) { loadRecentFavicon(tab.url) }
                                if (loaded != null) {
                                    RecentFaviconCache.cacheIcon(tab.url, loaded)
                                    favicon = loaded
                                } else {
                                    RecentFaviconCache.markUnavailable(tab.url)
                                }
                            }
                        }
                        val statusLabel = when {
                            isInactive -> "Inactive tab" to MaterialTheme.colorScheme.onSurfaceVariant
                            tab.groupName != null -> tab.groupName to MaterialTheme.colorScheme.tertiary
                            tab.privateMode -> "Private" to MaterialTheme.colorScheme.tertiary
                            else -> null
                        }
                        Surface(
                            modifier = Modifier.fillMaxWidth()
                                .then(if (layout == "list") Modifier.height(132.dp) else Modifier.aspectRatio(.82f))
                                .combinedClickable(
                                    onClick = { if (selectionMode) toggleTabSelection(tab.id) else onSelect(tab.id) },
                                    onLongClick = { toggleTabSelection(tab.id) },
                                ),
                            shape = RoundedCornerShape(16.dp),
                            color = if (active) MaterialTheme.colorScheme.surfaceVariant
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .62f),
                        ) {
                            Column(Modifier.fillMaxSize().padding(4.dp)) {
                                Row(
                                    Modifier.fillMaxWidth().height(39.dp).padding(start = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (favicon != null && !tab.privateMode) {
                                        Image(
                                            bitmap = favicon!!.asImageBitmap(),
                                            contentDescription = if (host.isBlank()) null else "$host icon",
                                            modifier = Modifier.size(18.dp).clip(CircleShape),
                                            contentScale = ContentScale.Fit,
                                        )
                                    } else {
                                        Icon(
                                            if (tab.privateMode) ImageVector.vectorResource(R.drawable.ic_incognito) else if (homeTab) Icons.Default.Home else Icons.Default.Language,
                                            null,
                                            tint = if (tab.privateMode) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(17.dp),
                                        )
                                    }
                                    Text(
                                        title,
                                        Modifier.weight(1f).padding(start = 6.dp),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    IconButton(
                                        onClick = { if (selectionMode) toggleTabSelection(tab.id) else onClose(tab.id) },
                                        modifier = Modifier.size(34.dp),
                                    ) {
                                        if (selectionMode) {
                                            Icon(
                                                if (markedForClose) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                                if (markedForClose) "Deselect $title" else "Select $title",
                                                modifier = Modifier.size(20.dp),
                                            )
                                        } else {
                                            Icon(Icons.Default.Close, "Close $title", modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                                Box(
                                    Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                        .background(MaterialTheme.colorScheme.surface),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    tab.previewBitmap?.let { preview ->
                                        Image(
                                            bitmap = preview.asImageBitmap(),
                                            contentDescription = "Preview of $title",
                                            modifier = Modifier.fillMaxSize(),
                                            alignment = Alignment.TopCenter,
                                            contentScale = ContentScale.Crop,
                                        )
                                    } ?: Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Icon(
                                            if (homeTab) Icons.Default.Home else Icons.Default.Language,
                                            null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .6f),
                                            modifier = Modifier.size(30.dp),
                                        )
                                        Text(
                                            if (homeTab) "Espium start page" else if (tab.loading) "Loading page…" else "Page preview appears after visit",
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (tab.loading) {
                                        LinearProgressIndicator(Modifier.align(Alignment.TopCenter).fillMaxWidth(), color = MaterialTheme.colorScheme.secondary)
                                    }
                                }
                                statusLabel?.let { (label, color) ->
                                    Text(
                                        label,
                                        Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 5.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = color,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
                createGroupForTab?.let { tabId ->
                    AlertDialog(
                        onDismissRequest = { createGroupForTab = null },
                        title = { Text("Create tab group") },
                        text = { OutlinedTextField(value = newGroupName, onValueChange = { newGroupName = it }, label = { Text("Group name") }, singleLine = true) },
                        confirmButton = { TextButton(onClick = {
                            val name = newGroupName.trim()
                            if (name.isNotBlank()) { onSaveGroup(name); onAssignGroup(tabId, name); createGroupForTab = null }
                        }) { Text("Save") } },
                        dismissButton = { TextButton(onClick = { createGroupForTab = null }) { Text("Cancel") } },
                    )
                }
                Box(Modifier.fillMaxWidth().padding(top = 10.dp, end = 4.dp, bottom = 4.dp), contentAlignment = Alignment.CenterEnd) {
                    FloatingActionButton(
                        onClick = onCreate,
                        shape = RoundedCornerShape(20.dp),
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ) {
                        Icon(Icons.Default.Add, "New tab", Modifier.size(26.dp))
                    }
                }
            }
        }
    }
}

