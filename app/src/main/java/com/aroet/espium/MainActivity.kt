package com.aroet.espium

import android.os.Bundle
import android.os.Build
import android.content.Intent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowInsetsControllerCompat
import com.aroet.espium.browser.BrowserViewModel
import com.aroet.espium.browser.DownloadForegroundService
import com.aroet.espium.ui.BrowserScreen
import com.aroet.espium.ui.theme.EspiumTheme

class MainActivity : ComponentActivity() {
    private val browserViewModel: BrowserViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val appearancePreferences = remember { getSharedPreferences("browser_appearance", MODE_PRIVATE) }
            var appearanceRevision by remember { mutableIntStateOf(0) }
            val preferenceListener = remember(appearancePreferences) {
                android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> appearanceRevision++ }
            }
            DisposableEffect(appearancePreferences) {
                appearancePreferences.registerOnSharedPreferenceChangeListener(preferenceListener)
                onDispose { appearancePreferences.unregisterOnSharedPreferenceChangeListener(preferenceListener) }
            }
            val themeMode = remember(appearanceRevision) { appearancePreferences.getString("theme_mode", "system") ?: "system" }
            val dynamicColors = remember(appearanceRevision) { appearancePreferences.getBoolean("dynamic_colors", false) }
            val appFontStyle = remember(appearanceRevision) { appearancePreferences.getString("app_font_style", "claude") ?: "claude" }
            val useDarkSystemBars = when (themeMode) {
                "dark" -> true
                "light" -> false
                else -> isSystemInDarkTheme()
            }
            SideEffect {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    window.isNavigationBarContrastEnforced = false
                }
                WindowInsetsControllerCompat(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !useDarkSystemBars
                    isAppearanceLightNavigationBars = !useDarkSystemBars
                }
            }
            EspiumTheme(themeMode = themeMode, dynamicColors = dynamicColors, appFontStyle = appFontStyle) {
                Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onSurface) {
                    BrowserScreen(browserViewModel)
                }
            }
        }
        if (savedInstanceState == null) {
            window.decorView.post { openIntentUrl(intent) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openIntentUrl(intent)
    }

    private fun openIntentUrl(intent: Intent?) {
        if (intent?.action == DownloadForegroundService.ACTION_OPEN_DOWNLOADS) {
            browserViewModel.requestOpenDownloads()
            return
        }
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT) ?: intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            val extractedUrl = sharedText?.let { extractUrlFromText(it) }
            if (!extractedUrl.isNullOrBlank()) {
                browserViewModel.openSharedMediaUrl(extractedUrl)
                return
            }
        }
        val uri = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data
        if (uri != null) {
            if (uri.scheme.equals("magnet", ignoreCase = true)) {
                browserViewModel.addTorrentMagnet(uri.toString())
                return
            }
            if (uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank()) {
                val host = uri.host.orEmpty().lowercase().removePrefix("www.")
                val isYouTube = host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be"
                val openYouTubeInEspium = getSharedPreferences("browser_media_settings", MODE_PRIVATE)
                    .getBoolean("open_youtube_in_espium", true)
                if (isYouTube && !openYouTubeInEspium) {
                    val youtubeIntent = Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.youtube")
                    if (runCatching { startActivity(youtubeIntent) }.isSuccess) return
                }
                browserViewModel.openSharedMediaUrl(uri.toString())
                return
            }
        }
    }

    private fun extractUrlFromText(text: String): String? {
        val pattern = java.util.regex.Pattern.compile("https?://\\S+", java.util.regex.Pattern.CASE_INSENSITIVE)
        val matcher = pattern.matcher(text)
        val candidate = if (matcher.find()) matcher.group(0) else text.trim()
        val cleaned = candidate.trim().trimEnd('.', ',', ';', '!', '?', ')', ']', '}', '"', '\'')
        val uri = runCatching { android.net.Uri.parse(cleaned) }.getOrNull() ?: return null
        return cleaned.takeIf { uri.scheme.equals("http", true) || uri.scheme.equals("https", true) }
            ?.takeIf { !uri.host.isNullOrBlank() }
    }

    override fun onStart() {
        super.onStart()
        browserViewModel.setBrowserForeground(true)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (browserViewModel.activePlayerMedia.value != null) {
            runCatching {
                val params = android.app.PictureInPictureParams.Builder()
                    .setAspectRatio(android.util.Rational(16, 9))
                    .build()
                enterPictureInPictureMode(params)
            }
        }
    }

    override fun onStop() {
        browserViewModel.setBrowserForeground(false)
        super.onStop()
    }
}
