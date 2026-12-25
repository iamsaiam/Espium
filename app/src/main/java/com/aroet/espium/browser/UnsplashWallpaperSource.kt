package com.aroet.espium.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.aroet.espium.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

internal data class UnsplashWallpaper(
    val imageUrl: String,
    val photographer: String,
    val photographerUrl: String,
    val photoUrl: String,
    val unsplashUrl: String,
)

internal object UnsplashWallpaperSource {
    private const val PREFS = "unsplash_home_wallpaper"
    private const val CACHE_JSON = "photo"
    private const val CACHE_TIME = "saved_at"
    private const val CACHE_DURATION_MS = 6 * 60 * 60 * 1000L
    private const val REFERRAL = "?utm_source=espium&utm_medium=referral"

    private val client = OkHttpClient.Builder()
        .callTimeout(20, TimeUnit.SECONDS)
        .build()
    @Volatile private var imageClient: OkHttpClient? = null

    private fun imageClient(context: Context): OkHttpClient = imageClient ?: synchronized(this) {
        imageClient ?: OkHttpClient.Builder()
            .cache(Cache(File(context.cacheDir, "unsplash-home-images"), 32L * 1024L * 1024L))
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .build()
            .also { imageClient = it }
    }

    suspend fun loadImage(context: Context, imageUrl: String): Bitmap? = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(imageUrl).build()
        runCatching {
            imageClient(context).newCall(request).execute().use { response ->
                if (!response.isSuccessful) null else BitmapFactory.decodeStream(response.body.byteStream())
            }
        }.getOrNull()
    }

    suspend fun load(context: Context): UnsplashWallpaper? = withContext(Dispatchers.IO) {
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val savedPhoto = preferences.getString(CACHE_JSON, null)
        if (savedPhoto != null && System.currentTimeMillis() - preferences.getLong(CACHE_TIME, 0L) < CACHE_DURATION_MS) {
            parsePhoto(savedPhoto)?.let { return@withContext it }
        }

        val accessKey = BuildConfig.UNSPLASH_ACCESS_KEY
        if (accessKey.isBlank()) return@withContext parsePhoto(savedPhoto)

        val request = Request.Builder()
            .url("https://api.unsplash.com/photos/random?query=nature,landscape&orientation=landscape&content_filter=high")
            .header("Authorization", "Client-ID $accessKey")
            .header("Accept-Version", "v1")
            .build()

        runCatching {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val json = response.body.string()
                val wallpaper = parsePhoto(json) ?: return@use null
                preferences.edit()
                    .putString(CACHE_JSON, json)
                    .putLong(CACHE_TIME, System.currentTimeMillis())
                    .apply()
                trackWallpaperUse(json, accessKey)
                wallpaper
            }
        }.getOrNull() ?: parsePhoto(savedPhoto)
    }

    private fun parsePhoto(json: String?): UnsplashWallpaper? = runCatching {
        val photo = JSONObject(json ?: return null)
        val user = photo.getJSONObject("user")
        val links = photo.getJSONObject("links")
        val rawImageUrl = photo.getJSONObject("urls").getString("raw")
        val imageUrl = rawImageUrl + if (rawImageUrl.contains("?")) {
            "&w=1080&fit=crop&auto=format&q=76"
        } else {
            "?w=1080&fit=crop&auto=format&q=76"
        }
        val username = user.getString("username")
        val photoId = photo.getString("id")
        UnsplashWallpaper(
            imageUrl = imageUrl,
            photographer = user.getString("name"),
            photographerUrl = "https://unsplash.com/@$username$REFERRAL",
            photoUrl = "https://unsplash.com/photos/$photoId$REFERRAL",
            unsplashUrl = "https://unsplash.com/$REFERRAL",
        )
    }.getOrNull()

    private fun trackWallpaperUse(json: String, accessKey: String) {
        val downloadLocation = runCatching {
            JSONObject(json).getJSONObject("links").getString("download_location")
        }.getOrNull() ?: return
        val request = Request.Builder()
            .url(downloadLocation)
            .header("Authorization", "Client-ID $accessKey")
            .header("Accept-Version", "v1")
            .build()
        runCatching { client.newCall(request).execute().close() }
    }
}
