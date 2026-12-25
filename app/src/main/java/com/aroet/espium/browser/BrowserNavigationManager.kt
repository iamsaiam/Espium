package com.aroet.espium.browser

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession

/** Navigation actions delegated from the ViewModel while tab and Gecko ownership stays there. */
internal class BrowserNavigationManager(
    private val currentTab: () -> BrowserTab?,
    private val runtime: () -> GeckoRuntime,
    private val updateSession: (GeckoSession, (BrowserTab) -> BrowserTab) -> Unit,
    private val loadWithMediaDetector: (GeckoSession, String) -> Unit,
    private val refreshPrivacyStats: () -> Unit,
    private val addTorrentMagnet: (String) -> Unit,
    private val createTab: (String) -> Unit,
    private val goHomeAction: () -> Unit,
    private val scope: CoroutineScope,
) {
    fun navigate(input: String, searchEngine: SearchEngine, customSearchTemplate: String?) {
        if (input.trim().startsWith("magnet:", ignoreCase = true)) {
            addTorrentMagnet(input.trim())
            return
        }
        val url = AddressInput.normalize(input, searchEngine, customSearchTemplate) ?: return
        currentTab()?.session?.let { session ->
            updateSession(session) { it.copy(errorMessage = null) }
            loadWithMediaDetector(session, url)
            refreshPrivacyStats()
        }
    }

    fun openExternalUrl(url: String) {
        if (currentTab()?.url.isNullOrBlank() || currentTab()?.url == "about:blank") navigate(url, SearchEngine.ESPIUM, null)
        else createTab(url)
    }

    fun goHome() {
        currentTab()?.session?.let { session ->
            if (currentTab()?.url.isNullOrBlank() || currentTab()?.url == "about:blank") return
            if (!session.isOpen) session.open(runtime())
            updateSession(session) { it.copy(errorMessage = null) }
            session.loadUri("about:blank")
        }
    }

    fun goBack() {
        currentTab()?.let { tab -> if (tab.canGoBack) tab.session.goBack() }
    }

    fun goBackOrHome() {
        val tab = currentTab() ?: return
        if (tab.canGoBack) {
            tab.session.goBack()
            return
        }
        val tabId = tab.id
        val startingUrl = tab.url
        tab.session.goBack()
        scope.launch {
            delay(350)
            val current = currentTab()
            if (current?.id == tabId && current.url == startingUrl && !current.canGoBack) goHomeAction()
        }
    }

    fun goForward() {
        currentTab()?.let { tab -> if (tab.canGoForward) tab.session.goForward() }
    }

    fun reloadPage() {
        currentTab()?.let { tab ->
            updateSession(tab.session) { it.copy(errorMessage = null) }
            if (!tab.session.isOpen) {
                tab.session.open(runtime())
                tab.session.loadUri(tab.url.ifBlank { "about:blank" })
            } else {
                tab.session.reload()
            }
        }
    }

    fun refreshOrStop() {
        currentTab()?.let { tab ->
            if (!tab.session.isOpen) {
                tab.session.open(runtime())
                updateSession(tab.session) { it.copy(errorMessage = null) }
                tab.session.loadUri(tab.url.ifBlank { "about:blank" })
            } else if (tab.loading) tab.session.stop() else tab.session.reload()
        }
    }
}
