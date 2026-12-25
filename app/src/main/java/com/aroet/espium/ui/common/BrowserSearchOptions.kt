package com.aroet.espium.ui.common

import com.aroet.espium.browser.SearchEngine

internal val SEARCH_BAR_ENGINES = listOf(SearchEngine.DUCKDUCKGO, SearchEngine.GOOGLE, SearchEngine.BING)

internal fun searchEngineDisplayName(engine: SearchEngine, customName: String): String =
    if (engine == SearchEngine.CUSTOM) customName.ifBlank { "Custom search" } else engine.label
