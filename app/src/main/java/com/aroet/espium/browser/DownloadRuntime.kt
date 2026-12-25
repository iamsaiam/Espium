package com.aroet.espium.browser

import android.util.Log
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Process-owned transfers survive Activity closure; unfinished work is recovered after process death. */
object DownloadRuntime {
    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error ->
            Log.e("EspiumDownloads", "A download task stopped unexpectedly (${error::class.java.simpleName})")
        },
    )
    val jobs = ConcurrentHashMap<String, Job>()
    val calls = ConcurrentHashMap<String, MutableSet<okhttp3.Call>>()
    val bodies = ConcurrentHashMap<String, MutableSet<InputStream>>()
    private val gracefulStopRequests = ConcurrentHashMap.newKeySet<String>()

    private val recoveryMutex = Mutex()
    private var recovered = false

    suspend fun recoverOnce(block: suspend () -> Unit) {
        recoveryMutex.withLock {
            if (recovered) return
            block()
            recovered = true
        }
    }

    fun pause(taskId: String) {
        jobs[taskId]?.cancel(CancellationException("Download paused"))
        calls.remove(taskId)?.forEach { it.cancel() }
        bodies.remove(taskId)?.forEach { runCatching { it.close() } }
    }

    fun requestGracefulStop(taskId: String) {
        gracefulStopRequests += taskId
    }

    fun shouldStopGracefully(taskId: String): Boolean = taskId in gracefulStopRequests

    fun clearGracefulStop(taskId: String) {
        gracefulStopRequests.remove(taskId)
    }
}
