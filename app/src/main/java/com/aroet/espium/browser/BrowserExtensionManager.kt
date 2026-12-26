package com.aroet.espium.browser

import android.net.Uri
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController

data class ExtensionItem(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val enabled: Boolean,
    val allowedInPrivateBrowsing: Boolean,
    val geckoExtension: WebExtension,
)

data class RecommendedAddon(
    val id: String,
    val name: String,
    val developer: String,
    val description: String,
    val downloadUrl: String,
    val category: String,
    val userCount: String = "",
    val rating: String = "",
)

internal class BrowserExtensionManager(private val viewModel: BrowserViewModel) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val _installedExtensions = MutableStateFlow<List<ExtensionItem>>(emptyList())
    val installedExtensions: StateFlow<List<ExtensionItem>> = _installedExtensions.asStateFlow()

    private val _isInstalling = MutableStateFlow(false)
    val isInstalling: StateFlow<Boolean> = _isInstalling.asStateFlow()

    val recommendedAddons = listOf(
        RecommendedAddon(
            id = "ublock-origin",
            name = "uBlock Origin",
            developer = "Raymond Hill",
            description = "An efficient ad & tracker blocker. Easy on memory and CPU.",
            downloadUrl = "https://addons.mozilla.org/firefox/downloads/latest/ublock-origin/addon-607454-latest.xpi",
            category = "Privacy & Security",
            userCount = "5,000,000+ users",
            rating = "4.8 ★",
        ),
        RecommendedAddon(
            id = "darkreader",
            name = "Dark Reader",
            developer = "Alexander Shutov",
            description = "Inverts bright colors and creates an elegant dark mode for every website.",
            downloadUrl = "https://addons.mozilla.org/firefox/downloads/latest/darkreader/addon-872412-latest.xpi",
            category = "Appearance",
            userCount = "4,000,000+ users",
            rating = "4.7 ★",
        ),
        RecommendedAddon(
            id = "privacy-badger",
            name = "Privacy Badger",
            developer = "EFF",
            description = "Automatically learns to block invisible trackers.",
            downloadUrl = "https://addons.mozilla.org/firefox/downloads/latest/privacy-badger17/addon-506646-latest.xpi",
            category = "Privacy",
            userCount = "1,000,000+ users",
            rating = "4.6 ★",
        ),
        RecommendedAddon(
            id = "tampermonkey",
            name = "Tampermonkey",
            developer = "Jan Biniok",
            description = "The most popular userscript manager for custom web page enhancements.",
            downloadUrl = "https://addons.mozilla.org/firefox/downloads/latest/tampermonkey/addon-6805-latest.xpi",
            category = "Utilities",
            userCount = "10,000,000+ users",
            rating = "4.7 ★",
        ),
        RecommendedAddon(
            id = "decentraleyes",
            name = "Decentraleyes",
            developer = "Thomas Rientjes",
            description = "Emulates content delivery networks locally to protect privacy.",
            downloadUrl = "https://addons.mozilla.org/firefox/downloads/latest/decentraleyes/addon-656814-latest.xpi",
            category = "Privacy",
            userCount = "300,000+ users",
            rating = "4.6 ★",
        ),
    )

    fun refreshInstalledExtensions() {
        if (!viewModel.runtimeHolder.isInitialized()) return
        runCatching {
            viewModel.runtime.webExtensionController.list().accept(
                { list ->
                    val userExtensions = list.orEmpty()
                        .filterNot { it.id == BrowserViewModel.MEDIA_DETECTOR_ID }
                        .map { ext ->
                            val metaName = ext.metaData.name.orEmpty()
                            val name = if (metaName.isNotBlank()) metaName else ext.id
                            val disabled = (ext.flags and 2L) != 0L
                            val allowedPrivate = (ext.flags and 1L) != 0L
                            ExtensionItem(
                                id = ext.id,
                                name = name,
                                version = ext.metaData.version.orEmpty(),
                                description = ext.metaData.description.orEmpty(),
                                enabled = !disabled,
                                allowedInPrivateBrowsing = allowedPrivate,
                                geckoExtension = ext,
                            )
                        }
                    mainHandler.post { _installedExtensions.value = userExtensions }
                },
                { error ->
                    android.util.Log.w("EspiumExtensions", "Could not list installed WebExtensions", error)
                },
            )
        }
    }

    fun installExtensionFromUrl(rawUrl: String) {
        val url = rawUrl.trim()
        if (url.isBlank() || (!url.startsWith("http://", true) && !url.startsWith("https://", true))) {
            viewModel._downloadMessage.value = "Enter a valid extension XPI URL."
            return
        }
        _isInstalling.value = true
        runCatching {
            viewModel.runtime.webExtensionController.install(url).accept(
                { ext ->
                    mainHandler.post {
                        _isInstalling.value = false
                        viewModel._downloadMessage.value = "Extension installed: ${ext?.metaData?.name ?: "WebExtension"}"
                        refreshInstalledExtensions()
                    }
                },
                { error ->
                    mainHandler.post {
                        _isInstalling.value = false
                        viewModel._downloadMessage.value = "Extension installation failed: ${error?.message ?: "invalid extension"}"
                    }
                },
            )
        }.onFailure { error ->
            _isInstalling.value = false
            viewModel._downloadMessage.value = "Could not install extension: ${error.message}"
        }
    }

    fun installExtensionFromFile(uri: Uri) {
        _isInstalling.value = true
        runCatching {
            viewModel.runtime.webExtensionController.install(uri.toString()).accept(
                { ext ->
                    mainHandler.post {
                        _isInstalling.value = false
                        viewModel._downloadMessage.value = "Extension installed: ${ext?.metaData?.name ?: "WebExtension"}"
                        refreshInstalledExtensions()
                    }
                },
                { error ->
                    mainHandler.post {
                        _isInstalling.value = false
                        viewModel._downloadMessage.value = "Extension installation failed: ${error?.message ?: "invalid file"}"
                    }
                },
            )
        }.onFailure { error ->
            _isInstalling.value = false
            viewModel._downloadMessage.value = "Could not install file: ${error.message}"
        }
    }

    fun toggleExtensionEnabled(item: ExtensionItem, enabled: Boolean) {
        runCatching {
            if (enabled) {
                viewModel.runtime.webExtensionController.enable(item.geckoExtension, WebExtensionController.EnableSource.USER).accept(
                    { refreshInstalledExtensions() },
                    { refreshInstalledExtensions() },
                )
            } else {
                viewModel.runtime.webExtensionController.disable(item.geckoExtension, WebExtensionController.EnableSource.USER).accept(
                    { refreshInstalledExtensions() },
                    { refreshInstalledExtensions() },
                )
            }
        }
    }

    fun togglePrivateBrowsingAllowed(item: ExtensionItem, allowed: Boolean) {
        runCatching {
            viewModel.runtime.webExtensionController.setAllowedInPrivateBrowsing(item.geckoExtension, allowed).accept(
                { refreshInstalledExtensions() },
                { refreshInstalledExtensions() },
            )
        }
    }

    fun uninstallExtension(item: ExtensionItem) {
        runCatching {
            viewModel.runtime.webExtensionController.uninstall(item.geckoExtension).accept(
                {
                    mainHandler.post {
                        viewModel._downloadMessage.value = "Uninstalled ${item.name}"
                        refreshInstalledExtensions()
                    }
                },
                { error ->
                    mainHandler.post {
                        viewModel._downloadMessage.value = "Could not uninstall ${item.name}: ${error?.message}"
                    }
                },
            )
        }
    }
}
