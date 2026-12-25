
(() => {
  "use strict";

  const VERSION = "2.0.0";
  const STYLE_ID = "espium-youtube-filters";
  const HIDDEN_ATTRIBUTE = "data-espium-filter-hidden";
  const HIDDEN_CLASS = "espium-filter-hidden";

  const CARD_SELECTOR = [
    "ytd-rich-item-renderer",
    "ytd-video-renderer",
    "ytd-grid-video-renderer",
    "ytd-compact-video-renderer",
    "ytd-playlist-renderer"
  ].join(",");

  const SHORTS_LINK = 'a[href*="/shorts/"]';
  const PLAYABLES_LINK = 'a[href*="/playables/"]';

  const DEFAULT_SETTINGS = {
    shorts: false,
    playables: false,
    recommended: false,
    distractions: false,
    thumbnails: false,
    dubbed: false,
    membersOnly: false
  };

  let settings = { ...DEFAULT_SETTINGS };
  let observer = null;
  let scanTimer = null;
  let started = false;
  let lastUrl = location.href;
  let styleElement = null;

  const hiddenCards = new Set();

  // --------------------------------------------------
  // SETTINGS
  // --------------------------------------------------

  function normalizeSettings(input) {
    if (!input || typeof input !== "object") {
      return { ...DEFAULT_SETTINGS };
    }

    const result = { ...DEFAULT_SETTINGS };

    for (const key of Object.keys(DEFAULT_SETTINGS)) {
      result[key] = input[key] === true;
    }

    return result;
  }

  function updateSettings(input) {
    settings = normalizeSettings(input);

    updateStyles();
    scheduleScan();
  }

  // --------------------------------------------------
  // CSS FILTERS
  // --------------------------------------------------

  function buildCSS() {
    const rules = [];

    rules.push(`
      [${HIDDEN_ATTRIBUTE}="true"] {
        display: none !important;
      }
    `);

    if (settings.shorts) {
      rules.push(`
        ytd-reel-shelf-renderer,
        ytd-reel-video-renderer,
        ytd-rich-shelf-renderer[is-shorts],
        ytd-guide-entry-renderer:has(${SHORTS_LINK}),
        ytd-mini-guide-entry-renderer:has(${SHORTS_LINK}),
        ytd-rich-item-renderer:has(${SHORTS_LINK}),
        ytd-video-renderer:has(${SHORTS_LINK}),
        ytd-grid-video-renderer:has(${SHORTS_LINK}),
        ytd-compact-video-renderer:has(${SHORTS_LINK}) {
          display: none !important;
        }
      `);
    }

    if (settings.playables) {
      rules.push(`
        ytd-rich-section-renderer:has(${PLAYABLES_LINK}),
        ytd-rich-item-renderer:has(${PLAYABLES_LINK}),
        ytd-video-renderer:has(${PLAYABLES_LINK}),
        ytd-guide-entry-renderer:has(${PLAYABLES_LINK}),
        ytd-mini-guide-entry-renderer:has(${PLAYABLES_LINK}) {
          display: none !important;
        }
      `);
    }

    if (settings.recommended) {
      rules.push(`
        ytd-watch-next-secondary-results-renderer,
        #related,
        .ytp-endscreen-content,
        .ytp-ce-element,
        .ytp-show-tiles,
        .ytp-pause-overlay {
          display: none !important;
        }
      `);
    }

    if (settings.distractions) {
      rules.push(`
        ytd-comments,
        #comments,
        #top-level-buttons-computed,
        ytd-menu-renderer#menu,
        #info-container,
        ytd-watch-metadata #description,
        #clarify-box {
          display: none !important;
        }

        a[href*="ServiceLogin"],
        ytd-button-renderer[aria-label*="Sign in"],
        ytd-button-renderer[aria-label*="sign in"] {
          display: none !important;
        }
      `);
    }

    if (settings.thumbnails) {
      rules.push(`
        ytd-thumbnail,
        yt-thumbnail-view-model,
        .ytp-videowall-still,
        .ytp-cued-thumbnail-overlay {
          visibility: hidden !important;
        }
      `);
    }

    return rules.join("\n");
  }

  function updateStyles() {
    if (!document.documentElement) return;

    if (!styleElement || !styleElement.isConnected) {
      styleElement = document.getElementById(STYLE_ID);

      if (!styleElement) {
        styleElement = document.createElement("style");
        styleElement.id = STYLE_ID;
        (document.head || document.documentElement)
          .appendChild(styleElement);
      }
    }

    styleElement.textContent = buildCSS();
  }

  // --------------------------------------------------
  // CARD LABEL DETECTION
  // --------------------------------------------------

  function getCardText(card) {
    const selectors = [
      "#metadata-line",
      "#video-title",
      "h3",
      "#badge",
      "ytd-badge-supported-renderer",
      "yt-content-metadata-view-model",
      ".badge-style-type-members-only",
      ".badge-style-type-live-now"
    ];

    const parts = [];

    for (const selector of selectors) {
      card.querySelectorAll(selector).forEach(element => {
        const value = element.innerText ||
          element.textContent ||
          "";

        if (value) parts.push(value);
      });
    }

    return parts.join(" ").toLowerCase();
  }

  function isAutoDubbed(card, text) {
    if (!settings.dubbed) return false;

    const explicitSelectors = [
      '[aria-label*="Auto-dubbed"]',
      '[aria-label*="auto-dubbed"]',
      '[aria-label*="Dubbed"]',
      '[aria-label*="dubbed"]',
      '[title*="Auto-dubbed"]',
      '[title*="auto-dubbed"]'
    ];

    for (const selector of explicitSelectors) {
      if (card.querySelector(selector)) return true;
    }

    return /auto[\s-]*dubbed/.test(text);
  }

  function isMembersOnly(card, text) {
    if (!settings.membersOnly) return false;

    const explicitSelectors = [
      ".badge-style-type-members-only",
      '[aria-label*="Members only"]',
      '[aria-label*="members only"]',
      '[aria-label*="Members-only"]',
      '[title*="Members only"]',
      '[title*="members only"]'
    ];

    for (const selector of explicitSelectors) {
      if (card.querySelector(selector)) return true;
    }

    return /members[\s-]*only|join to watch|members-only video/.test(text);
  }

  function shouldHideCard(card) {
    if (!card || !card.isConnected) return false;

    const text = getCardText(card);

    return (
      isAutoDubbed(card, text) ||
      isMembersOnly(card, text)
    );
  }

  // --------------------------------------------------
  // REVERSIBLE HIDING
  // --------------------------------------------------

  function hideCard(card) {
    if (!card || !card.isConnected) return;

    if (card.getAttribute(HIDDEN_ATTRIBUTE) === "true") {
      hiddenCards.add(card);
      return;
    }

    card.setAttribute(HIDDEN_ATTRIBUTE, "true");
    hiddenCards.add(card);
  }

  function restoreCard(card) {
    if (!card) return;

    if (card.getAttribute(HIDDEN_ATTRIBUTE) === "true") {
      card.removeAttribute(HIDDEN_ATTRIBUTE);
    }

    hiddenCards.delete(card);
  }

  function restoreAllCards() {
    hiddenCards.forEach(card => {
      if (card && card.isConnected) {
        restoreCard(card);
      }
    });

    hiddenCards.clear();

    document.querySelectorAll(
      `[${HIDDEN_ATTRIBUTE}="true"]`
    ).forEach(restoreCard);
  }

  // --------------------------------------------------
  // FILTER SCANNING
  // --------------------------------------------------

  function inspectCard(card) {
    if (!card || !card.isConnected) return;

    const labelFilteringEnabled =
      settings.dubbed || settings.membersOnly;

    if (!labelFilteringEnabled) {
      restoreCard(card);
      return;
    }

    if (shouldHideCard(card)) {
      hideCard(card);
    } else {
      restoreCard(card);
    }
  }

  function inspectAllCards() {
    if (!document.body) return;

    const labelFilteringEnabled =
      settings.dubbed || settings.membersOnly;

    if (!labelFilteringEnabled) {
      restoreAllCards();
      return;
    }

    document.querySelectorAll(CARD_SELECTOR).forEach(inspectCard);

    // Restore removed or no-longer-matching cards.
    for (const card of Array.from(hiddenCards)) {
      if (!card.isConnected) {
        hiddenCards.delete(card);
      }
    }
  }

  // --------------------------------------------------
  // PERFORMANCE / DEBOUNCING
  // --------------------------------------------------

  function scheduleScan() {
    if (scanTimer !== null) {
      clearTimeout(scanTimer);
    }

    scanTimer = setTimeout(() => {
      scanTimer = null;
      inspectAllCards();
    }, 200);
  }

  // --------------------------------------------------
  // MUTATION OBSERVER
  // --------------------------------------------------

  function handleMutations(mutations) {
    let shouldScan = false;

    for (const mutation of mutations) {
      if (mutation.type === "childList") {
        for (const node of mutation.addedNodes) {
          if (node.nodeType !== Node.ELEMENT_NODE) continue;

          if (node.matches?.(CARD_SELECTOR)) {
            inspectCard(node);
            continue;
          }

          if (node.querySelector?.(CARD_SELECTOR)) {
            shouldScan = true;
          }
        }

        if (mutation.removedNodes.length > 0) {
          shouldScan = true;
        }
      }

      if (mutation.type === "characterData") {
        const parent = mutation.target.parentElement;
        const card = parent?.closest(CARD_SELECTOR);

        if (card) {
          inspectCard(card);
        }
      }

      if (mutation.type === "attributes") {
        const target = mutation.target;

        if (target instanceof Element) {
          const card = target.closest(CARD_SELECTOR);

          if (card) inspectCard(card);
        }
      }
    }

    if (shouldScan) scheduleScan();
  }

  function startObserver() {
    if (observer || !document.body) return;

    observer = new MutationObserver(handleMutations);

    observer.observe(document.body, {
      childList: true,
      subtree: true,
      characterData: true,
      attributes: true,
      attributeFilter: [
        "aria-label",
        "title",
        "class",
        "href"
      ]
    });
  }

  // --------------------------------------------------
  // YOUTUBE SPA NAVIGATION
  // --------------------------------------------------

  function handleNavigation() {
    if (location.href === lastUrl) return;

    lastUrl = location.href;

    scheduleScan();
    updateStyles();
  }

  function installNavigationListeners() {
    document.addEventListener(
      "yt-navigate-finish",
      handleNavigation,
      true
    );

    document.addEventListener(
      "yt-page-data-updated",
      handleNavigation,
      true
    );

    window.addEventListener("popstate", handleNavigation);

    window.addEventListener("pageshow", () => {
      handleNavigation();
      scheduleScan();
    });

    // Fallback for navigation events not exposed by YouTube.
    setInterval(handleNavigation, 1500);
  }

  // --------------------------------------------------
  // LIVE SETTINGS UPDATES
  // --------------------------------------------------

  function installMessageListener() {
    if (!browser?.runtime?.onMessage) return;

    browser.runtime.onMessage.addListener(message => {
      if (!message || typeof message !== "object") return;

      if (
        message.type === "espium-youtube-filter-settings-updated" ||
        message.type === "espium-youtube-filter-settings"
      ) {
        updateSettings(message.settings || message);
      }
    });
  }

  // --------------------------------------------------
  // INITIAL SETTINGS
  // --------------------------------------------------

  async function loadSettings() {
    try {
      const response = await browser.runtime.sendNativeMessage(
        "espium.media",
        {
          type: "espium-youtube-filter-settings"
        }
      );

      if (response && typeof response === "object") {
        updateSettings(response.settings || response);
      }
    } catch (error) {
      // Keep default settings if native messaging is unavailable.
      console.warn(
        "[Espium] YouTube filter settings unavailable:",
        error
      );
    }
  }

  // --------------------------------------------------
  // INITIALIZATION
  // --------------------------------------------------

  function initialize() {
    if (started) return;
    started = true;

    updateStyles();
    startObserver();

    installNavigationListeners();
    installMessageListener();

    if (document.readyState === "loading") {
      document.addEventListener(
        "DOMContentLoaded",
        () => {
          updateStyles();
          startObserver();
          scheduleScan();
        },
        { once: true }
      );
    } else {
      scheduleScan();
    }

    loadSettings();

    console.info(
      `[Espium] YouTube filters initialized (v${VERSION})`
    );
  }

  initialize();
})();
