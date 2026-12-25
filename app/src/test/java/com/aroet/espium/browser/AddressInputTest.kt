package com.aroet.espium.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AddressInputTest {
    @Test
    fun normalizesWebAddresses() {
        assertEquals("https://example.com/path", AddressInput.normalize("example.com/path"))
        assertEquals("http://example.com", AddressInput.normalize("http://example.com"))
        assertEquals("https://localhost:8080", AddressInput.normalize("localhost:8080"))
    }

    @Test
    fun searchesPlainTextWithDuckDuckGo() {
        assertEquals(
            "https://duckduckgo.com/?q=hello%20world",
            AddressInput.normalize("hello world", SearchEngine.DUCKDUCKGO),
        )
        assertEquals("https://duckduckgo.com/?q=weather", AddressInput.normalize("weather", SearchEngine.DUCKDUCKGO))
    }

    @Test
    fun rejectsEmptyAndUnsupportedSchemes() {
        assertNull(AddressInput.normalize("  "))
        assertNull(AddressInput.normalize("javascript:alert(1)"))
    }
}
