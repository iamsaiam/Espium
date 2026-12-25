package com.aroet.espium.browser

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Fetches live suggestions from the currently selected search provider. */
object SearchSuggestionService {
    private val client = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .callTimeout(3, TimeUnit.SECONDS)
        .build()

    suspend fun fetch(
        engine: SearchEngine,
        query: String,
        customSuggestionTemplate: String? = null,
    ): List<String> {
        val url = suggestionUrl(engine, query, customSuggestionTemplate) ?: return emptyList()
        val body = request(url) ?: return emptyList()
        return parse(engine, body)
            .asSequence()
            .map(String::trim)
            .filter { it.isNotEmpty() && !it.equals(query, ignoreCase = true) }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .take(8)
            .toList()
    }

    private fun suggestionUrl(engine: SearchEngine, query: String, customTemplate: String?): String? {
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name()).replace("+", "%20")
        return when (engine) {
            SearchEngine.ESPIUM, SearchEngine.GOOGLE ->
                "https://suggestqueries.google.com/complete/search?client=firefox&q=$encoded"
            SearchEngine.DUCKDUCKGO ->
                "https://duckduckgo.com/ac/?q=$encoded&type=list"
            SearchEngine.BING ->
                "https://api.bing.com/osjson.aspx?query=$encoded"
            SearchEngine.WIKIPEDIA ->
                "https://en.wikipedia.org/w/api.php?action=opensearch&search=$encoded&limit=8&namespace=0&format=json"
            SearchEngine.BRAVE ->
                "https://search.brave.com/api/suggest?q=$encoded&rich=false"
            SearchEngine.CUSTOM ->
                customTemplate?.takeIf { it.contains("%s") }?.replace("%s", encoded)
        }
    }

    private suspend fun request(url: String): String? {
        val request = runCatching {
            Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "EspiumBrowser/1.0 (Android)")
            .build()
        }.getOrNull() ?: return null
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: java.io.IOException) {
                    if (continuation.isActive) runCatching { continuation.resume(null) }
                }

                override fun onResponse(call: Call, response: Response) {
                    val body = runCatching { response.use { if (it.isSuccessful) it.body.string() else null } }.getOrNull()
                    if (continuation.isActive) runCatching { continuation.resume(body) }
                }
            })
        }
    }

    private fun parse(engine: SearchEngine, body: String): List<String> = runCatching {
        if (body.trimStart().startsWith("{")) {
            val results = JSONObject(body).optJSONArray("results") ?: return@runCatching emptyList()
            return@runCatching (0 until results.length()).mapNotNull { index ->
                val item = results.optJSONObject(index) ?: return@mapNotNull null
                (item.optString("query").takeIf { it.isNotBlank() }
                    ?: item.optString("phrase").takeIf { it.isNotBlank() })
            }
        }

        val json = JSONArray(body)
        val candidates = if (engine == SearchEngine.DUCKDUCKGO) json else json.optJSONArray(1) ?: return@runCatching emptyList()
        (0 until candidates.length()).mapNotNull { index ->
            val item = candidates.opt(index)
            when (item) {
                is JSONObject -> item.optString("query").takeIf { it.isNotBlank() }
                    ?: item.optString("phrase").takeIf { it.isNotBlank() }
                is String -> item.takeIf { it.isNotBlank() }
                else -> null
            }
        }
    }.getOrDefault(emptyList())
}
