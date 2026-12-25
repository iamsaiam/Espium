package com.aroet.espium

import android.app.Application
import androidx.datastore.preferences.preferencesDataStore
import com.aroet.espium.engine.GeckoRuntimeFactory
import com.google.android.gms.ads.MobileAds
import org.mozilla.geckoview.GeckoRuntime

val android.content.Context.espiumDataStore by preferencesDataStore(name = "espium")

class EspiumApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        runCatching {
            if (Application.getProcessName() == packageName) {
                Thread { MobileAds.initialize(this) {} }.start()
            }
        }.onFailure {
            Thread { MobileAds.initialize(this) {} }.start()
        }
    }

    // Android also creates this Application in Gecko's content/GPU processes.
    // Those services initialize Gecko themselves. Starting another runtime there
    // corrupts child-process startup and can terminate the browser process.
    // Only the browser ViewModel accesses this process-lifetime singleton.
    val geckoRuntime: GeckoRuntime by lazy {
        GeckoRuntimeFactory.create(this)
    }
}
