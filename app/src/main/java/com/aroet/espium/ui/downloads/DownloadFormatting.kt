package com.aroet.espium.ui.downloads

internal fun defaultDownloadLocationLabel(): String = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
    "Downloads/Espium"
} else "App storage/Download/Espium"

