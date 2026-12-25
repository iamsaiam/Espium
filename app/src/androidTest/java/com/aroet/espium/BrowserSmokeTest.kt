package com.aroet.espium

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aroet.espium.browser.BrowserViewModel
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises real Gecko child processes against deterministic local web pages. */
@RunWith(AndroidJUnit4::class)
class BrowserSmokeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private lateinit var model: BrowserViewModel
    private lateinit var server: ServerSocket
    private lateinit var baseUrl: String

    @Before fun startFixtureServer() {
        server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        baseUrl = "http://127.0.0.1:${server.localPort}"
        thread(isDaemon = true, name = "Espium fixture server") {
            while (!server.isClosed) {
                runCatching {
                    server.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val reader = socket.getInputStream().bufferedReader()
                        val path = reader.readLine().orEmpty().split(' ').getOrElse(1) { "/" }
                        while (!reader.readLine().isNullOrEmpty()) { /* consume headers */ }
                        val title = when (path) {
                            "/second" -> "Second fixture"
                            "/private" -> "Private fixture"
                            else -> "First fixture"
                        }
                        val body = "<!doctype html><html><head><title>$title</title></head><body><h1>$title</h1><p>Gecko rendering smoke test.</p></body></html>".toByteArray()
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(body)
                            flush()
                        }
                    }
                }
            }
        }
        rule.runOnIdle { model = ViewModelProvider(rule.activity)[BrowserViewModel::class.java] }
    }

    @After fun removeOnlyFixtureData() {
        if (::model.isInitialized) {
            rule.runOnIdle {
                model.history.value.filter { it.url.startsWith(baseUrl) }.forEach { model.removeHistoryEntry(it.id) }
                model.bookmarks.value.filter { it.startsWith(baseUrl) }.forEach(model::toggleBookmark)
            }
            rule.waitUntil(10_000) {
                model.history.value.none { it.url.startsWith(baseUrl) } &&
                    model.bookmarks.value.none { it.startsWith(baseUrl) }
            }
        }
        if (::server.isInitialized) server.close()
    }

    @Test fun geckoNavigationTabsAndPrivateHistorySurviveEngineStartup() {
        // Exercise the same ViewModel navigation path used by the address bar, while avoiding
        // dependence on a device-specific IME implementation in this engine lifecycle smoke test.
        rule.runOnIdle { model.navigate("$baseUrl/first") }
        rule.waitUntil(30_000) { model.activeTab?.title == "First fixture" && model.activeTab?.loading == false }
        val first = model.activeTab!!
        rule.waitUntil(10_000) { model.history.value.any { it.url == "$baseUrl/first" } }
        rule.runOnIdle {
            model.toggleBookmark(first.url)
            model.createTab(url = "$baseUrl/second")
        }
        rule.waitUntil(30_000) { model.activeTab?.title == "Second fixture" && model.activeTab?.loading == false }
        rule.runOnIdle {
            model.selectTab(first.id)
            assertSame(first.session, model.activeTab?.session)
            assertTrue(model.activeTab?.title == "First fixture")
            model.createTab(privateMode = true, url = "$baseUrl/private")
        }
        rule.waitUntil(30_000) { model.activeTab?.title == "Private fixture" && model.activeTab?.loading == false }
        assertTrue(model.activeTab?.privateMode == true)
        assertTrue(model.bookmarks.value.contains("$baseUrl/first"))
        // Previously a child process starting terminated the main process within ~10 s.
        Thread.sleep(12_000)
        rule.runOnIdle {
            assertFalse(model.history.value.any { it.url == "$baseUrl/private" })
            assertTrue(model.activeTab?.title == "Private fixture")
            assertTrue(model.activeTab?.session?.isOpen == true)
        }
    }
}
