package com.aroet.espium.browser

import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

enum class SearchEngine(val label: String, val shortLabel: String) {
    ESPIUM("Espium Search", "Espium"),
    DUCKDUCKGO("DuckDuckGo", "DuckDuckGo"),
    GOOGLE("Google", "Google"),
    BING("Bing", "Bing"),
    WIKIPEDIA("Wikipedia", "Wiki"),
    BRAVE("Brave Search", "Brave"),
    CUSTOM("Custom search", "Custom"),
}

/** Turns the address field into a validated web URL or a search URL. */
object AddressInput {
    private val explicitScheme = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    private val ipv4Address = Regex("^(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d+)?(?:/.*)?$")
    private val hostAndPort = Regex("^[a-zA-Z0-9.-]+:\\d+(?:/.*)?$")

    fun normalize(input: String, searchEngine: SearchEngine = SearchEngine.ESPIUM, customSearchTemplate: String? = null): String? {
        val value = input.trim()
        if (value.isEmpty()) return null

        val lowerCase = value.lowercase()
        if (lowerCase.startsWith("https://") || lowerCase.startsWith("http://")) {
            return value.takeIf { parseHost(it).isNotBlank() }
        }

        if (value.startsWith("//")) return "https:$value"
        if (explicitScheme.containsMatchIn(value) && !hostAndPort.matches(value)) return null

        val candidate = "https://$value"
        val host = parseHost(candidate)
        val looksLikeAddress = value.none(Char::isWhitespace) &&
            (host.contains('.') || host.equals("localhost", ignoreCase = true) ||
                value.startsWith("www.", ignoreCase = true) || ipv4Address.matches(value))

        return if (looksLikeAddress) candidate else searchUrl(value, searchEngine, customSearchTemplate)
    }

    private fun parseHost(value: String): String =
        runCatching { URI(value).host.orEmpty() }.getOrDefault("")

    private fun searchUrl(query: String, engine: SearchEngine, customSearchTemplate: String?): String {
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name()).replace("+", "%20")
        return when (engine) {
            SearchEngine.ESPIUM -> "https://www.google.com/search?q=$encoded"
            SearchEngine.DUCKDUCKGO -> "https://duckduckgo.com/?q=$encoded"
            SearchEngine.GOOGLE -> "https://www.google.com/search?q=$encoded"
            SearchEngine.BING -> "https://www.bing.com/search?q=$encoded"
            SearchEngine.WIKIPEDIA -> "https://en.wikipedia.org/w/index.php?search=$encoded"
            SearchEngine.BRAVE -> "https://search.brave.com/search?q=$encoded"
            SearchEngine.CUSTOM -> customSearchTemplate?.takeIf { it.contains("%s") }?.replace("%s", encoded) ?: "https://www.google.com/search?q=$encoded"
        }
    }
}
