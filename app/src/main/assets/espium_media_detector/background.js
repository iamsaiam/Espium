
/*
 * Espium Media Detection Background
 * Version: 1.3.0
 *
 * Responsibilities:
 * - Observe media-like HTTP responses without modifying requests or URLs.
 * - Forward verified response metadata to the matching content-script frame.
 * - Keep a small, short-lived replay cache for detector.js.
 * - Preserve the existing GeckoView native-message contract.
 *
 * Kotlin is the only manifest parser and download authority. This worker
 * forwards observed manifest URLs and media metadata to the content pipeline.
 */
(() => {
  "use strict";

  const VERSION = "1.3.0";
  const CACHE_LIFETIME_MS = 5 * 60 * 1000;
  const MAX_CACHED_MEDIA_PER_TAB = 192;
  const MAX_CACHED_TABS = 64;
  const MAX_REPLAY_ITEMS = 192;
  const MAX_NATIVE_ITEMS = 256;
  const MAX_NATIVE_DEDUPE_KEYS = 512;
  const NATIVE_DEDUPE_TTL_MS = 30 * 1000;
  const GLOBAL_PRUNE_INTERVAL_MS = 30 * 1000;

  const MEDIA_URL_RE = /\.(?:mp4|m4v|webm|mkv|mov|avi|3gp|3g2|mpg|mpeg|mpe|mpv|ogv|flv|wmv|m3u8|mpd|mp3|m4a|aac|ogg|oga|flac|wav)(?:$|[?#])/i;
  const MANIFEST_URL_RE = /\.(?:m3u8|mpd)(?:$|[?#])/i;
  const SEGMENT_PATH_RE = /\.(?:m4s|cmfv|cmfa|fmp4|ts|m2ts)$/i;
  const SEGMENT_NAME_RE = /(?:^|[\/_-])(?:seg(?:ment)?|chunk|fragment|init)(?:[-_.]|\d)[^/]*\.(?:mp4|m4v|m4a)$/i;
  const BYTE_RANGE_QUERY_RE = /^(?:range|byterange|byte_range|byte_start|byte_end|bytestart|byteend|startbyte|endbyte)$/i;
  const MEDIA_MIME_RE = /^(?:video\/[^;]+|audio\/[^;]+|application\/(?:vnd\.apple\.mpegurl|x-mpegurl|dash\+xml))(?:$|;)/i;

  // Keep these maps aligned with detector.js and BrowserViewModel.kt.
  const MIME_BY_EXTENSION = Object.freeze({
    mp4: "video/mp4",
    m4v: "video/mp4",
    webm: "video/webm",
    mkv: "video/x-matroska",
    mov: "video/quicktime",
    avi: "video/x-msvideo",
    "3gp": "video/3gpp",
    "3g2": "video/3gpp2",
    mpg: "video/mpeg",
    mpeg: "video/mpeg",
    mpe: "video/mpeg",
    mpv: "video/mpeg",
    ogv: "video/ogg",
    flv: "video/x-flv",
    wmv: "video/x-ms-wmv",
    m3u8: "application/vnd.apple.mpegurl",
    mpd: "application/dash+xml",
    mp3: "audio/mpeg",
    m4a: "audio/mp4",
    aac: "audio/aac",
    ogg: "audio/ogg",
    oga: "audio/ogg",
    flac: "audio/flac",
    wav: "audio/wav"
  });

  // This cache is deliberately an optimization, not the source of truth.
  // detector.js also maintains a page/frame-local resource cache.
  const recentMedia = new Map();
  const nativeMediaSeen = new Map();
  let lastGlobalPruneAt = 0;

  function isHttpUrl(raw) {
    if (typeof raw !== "string" || raw.length === 0) return false;

    try {
      const parsed = new URL(raw);
      return parsed.protocol === "http:" || parsed.protocol === "https:";
    } catch (_) {
      return false;
    }
  }

  function parseUrl(raw) {
    try {
      return new URL(raw);
    } catch (_) {
      return null;
    }
  }

  function isYouTubePageUrl(raw) {
    const parsed = parseUrl(raw);
    if (!parsed) return false;
    const host = parsed.hostname.toLowerCase();
    return host === "youtu.be" || host.endsWith(".youtu.be") ||
      host === "youtube.com" || host.endsWith(".youtube.com") ||
      host === "youtube-nocookie.com" || host.endsWith(".youtube-nocookie.com") ||
      host === "youtube.googleapis.com" || host.endsWith(".youtube.googleapis.com") ||
      host === "googlevideo.com" || host.endsWith(".googlevideo.com");
  }

  function getHeader(headers, name) {
    if (!Array.isArray(headers)) return "";

    const wanted = name.toLowerCase();

    const entry = headers.find(header =>
      typeof header?.name === "string" &&
      header.name.toLowerCase() === wanted
    );

    return typeof entry?.value === "string"
      ? entry.value.trim()
      : "";
  }

  function stripMimeParameters(value) {
    return String(value || "")
      .split(";", 1)[0]
      .trim()
      .toLowerCase();
  }

  function isSupportedMediaMime(value) {
    return MEDIA_MIME_RE.test(stripMimeParameters(value));
  }

  function extensionFromName(name) {
    if (typeof name !== "string" || !name) return "";

    const cleanName = name
      .split(/[\\/]/)
      .pop()
      .split(/[?#]/, 1)[0];

    const match = /\.([a-z0-9]{2,8})$/i.exec(cleanName);

    return match ? match[1].toLowerCase() : "";
  }

  function filenameFromContentDisposition(value) {
    if (!value) return "";

    // RFC 5987 filename*=UTF-8''... has precedence over filename=...
    const extended =
      /(?:^|;)\s*filename\*\s*=\s*(?:UTF-8'')?([^;]+)/i.exec(value);

    if (extended?.[1]) {
      let candidate = extended[1]
        .trim()
        .replace(/^"|"$/g, "");

      try {
        candidate = decodeURIComponent(candidate);
      } catch (_) {}

      return candidate;
    }

    const regular =
      /(?:^|;)\s*filename\s*=\s*(?:"([^"]+)"|([^;]+))/i.exec(value);

    return (regular?.[1] || regular?.[2] || "").trim();
  }

  function inferResponseMime(responseMime, contentDisposition) {
    const actualMime = stripMimeParameters(responseMime);

    if (isSupportedMediaMime(actualMime)) {
      return actualMime;
    }

    const dispositionExtension = extensionFromName(
      filenameFromContentDisposition(contentDisposition)
    );
    // A URL suffix alone does not prove that its response is media. Trust the
    // server's declared filename only when it is present; otherwise retain the
    // actual response MIME and let DOM/player evidence classify the resource.
    return MIME_BY_EXTENSION[dispositionExtension] || actualMime;
  }

  function isSegmentUrl(rawUrl) {
    const parsed = parseUrl(rawUrl);
    if (!parsed) return true;

    const path = parsed.pathname.toLowerCase();

    return (
      SEGMENT_PATH_RE.test(path) ||
      SEGMENT_NAME_RE.test(path)
    );
  }

  function hasByteRangeQuery(rawUrl) {
    const parsed = parseUrl(rawUrl);

    if (!parsed) {
      return false;
    }

    for (const key of parsed.searchParams.keys()) {
      if (BYTE_RANGE_QUERY_RE.test(key)) {
        return true;
      }
    }

    return false;
  }

  function isManifest(rawUrl, mime) {
    return (
      MANIFEST_URL_RE.test(rawUrl) ||
      /^(?:application\/vnd\.apple\.mpegurl|application\/x-mpegurl|application\/dash\+xml)$/i
        .test(stripMimeParameters(mime))
    );
  }

  function parsePositiveNumber(value) {
    if (value === null || value === undefined || value === "") {
      return 0;
    }

    const parsed = Number(value);

    return Number.isFinite(parsed) && parsed > 0
      ? parsed
      : 0;
  }

  function getTotalFromContentRange(value) {
    if (!value) return 0;

    const match = /^bytes\s+\d+-\d+\/(\d+)$/i.exec(value.trim());

    return match ? parsePositiveNumber(match[1]) : 0;
  }

  function getReliableSizeBytes(details, headers, manifest) {
    if (manifest) return 0;

    const totalFromRange = getTotalFromContentRange(
      getHeader(headers, "content-range")
    );

    if (totalFromRange > 0) {
      return totalFromRange;
    }

    const contentLength = parsePositiveNumber(
      getHeader(headers, "content-length")
    );

    // A 200 response without Content-Range is the complete response body.
    // A 206 Content-Length is only the returned range, not the full resource.
    if (details.statusCode !== 206 && contentLength > 0) {
      return contentLength;
    }

    return 0;
  }

  function getDocumentKey(rawUrl) {
    if (!rawUrl) return "";

    const hashIndex = rawUrl.indexOf("#");

    return hashIndex >= 0
      ? rawUrl.slice(0, hashIndex)
      : rawUrl;
  }

  function pruneTabCache(tabId, now = Date.now()) {
    const cache = recentMedia.get(tabId);
    if (!cache) return;

    for (const [key, entry] of cache) {
      if (!entry || now - entry.at > CACHE_LIFETIME_MS) {
        cache.delete(key);
      }
    }

    if (cache.size === 0) {
      recentMedia.delete(tabId);
    }
  }

  function pruneCaches(now = Date.now()) {
    if (now - lastGlobalPruneAt < GLOBAL_PRUNE_INTERVAL_MS) {
      return;
    }

    lastGlobalPruneAt = now;

    for (const tabId of recentMedia.keys()) {
      pruneTabCache(tabId, now);
    }

    while (recentMedia.size > MAX_CACHED_TABS) {
      const oldestTabId = recentMedia.keys().next().value;
      recentMedia.delete(oldestTabId);
    }
  }

  function rememberMedia(tabId, frameId, item, documentUrl) {
    const now = Date.now();

    pruneCaches(now);
    pruneTabCache(tabId, now);

    let cache = recentMedia.get(tabId);

    if (!cache) {
      cache = new Map();
      recentMedia.set(tabId, cache);
    }

    const safeFrameId = Number.isInteger(frameId)
      ? frameId
      : 0;

    const documentKey = getDocumentKey(documentUrl || "");

    const key = `${safeFrameId}|${documentKey}|${item.url}`;

    const previous = cache.get(key);

    // Retain better metadata if the same resource is observed more than once.
    const mergedItem = {
      ...previous?.item,
      ...item,
      sizeBytes:
        item.sizeBytes > 0
          ? item.sizeBytes
          : (previous?.item?.sizeBytes || 0),
      durationSeconds:
        item.durationSeconds ||
        previous?.item?.durationSeconds
    };

    cache.delete(key);

    cache.set(key, {
      frameId: safeFrameId,
      item: mergedItem,
      documentUrl: documentKey,
      at: now
    });

    while (cache.size > MAX_CACHED_MEDIA_PER_TAB) {
      cache.delete(cache.keys().next().value);
    }

    // Keep the most recently active tabs at the end of the Map (LRU order).
    recentMedia.delete(tabId);
    recentMedia.set(tabId, cache);
  }

  function sendToFrame(tabId, frameId, message) {
    if (!Number.isInteger(tabId) || tabId < 0) {
      return Promise.resolve(null);
    }

    const options = Number.isInteger(frameId)
      ? { frameId }
      : undefined;

    try {
      const result = options
        ? browser.tabs.sendMessage(tabId, message, options)
        : browser.tabs.sendMessage(tabId, message);

      return result && typeof result.then === "function"
        ? result.catch(() => null)
        : Promise.resolve(result || null);
    } catch (_) {
      // The frame may have navigated or its content script may not be ready.
      // The short-lived cache allows detector.js to request a replay later.
      return Promise.resolve(null);
    }
  }

  function onMainFrameRequest(details) {
    if (!details || details.tabId < 0) {
      return;
    }

    // A new top-level document invalidates the previous page's resources.
    recentMedia.delete(details.tabId);

    pruneCaches();
  }

  const pendingRequestHeaders = new Map();
  const REQUEST_HEADERS_TTL_MS = 60000;
  const MAX_REQUEST_HEADERS_CACHE = 1000;

  function pruneRequestHeadersCache() {
    const cutoff = Date.now() - REQUEST_HEADERS_TTL_MS;
    for (const [key, val] of pendingRequestHeaders.entries()) {
      if (val.timestamp < cutoff) pendingRequestHeaders.delete(key);
    }
  }

  function onMediaRequestHeaders(details) {
    try {
      if (!details || !details.url || !Array.isArray(details.requestHeaders)) return;
      if (details.tabId < 0) return;
      pruneRequestHeadersCache();

      const headersMap = {};
      let capturedReferer = "";

      details.requestHeaders.forEach(h => {
        if (h && h.name && h.value) {
          const lower = h.name.toLowerCase();
          if (["cookie", "authorization", "user-agent", "origin", "referer", "x-requested-with", "x-csrf-token", "sec-fetch-mode", "sec-fetch-site", "sec-fetch-dest"].includes(lower)) {
            headersMap[h.name] = h.value;
          }
          if (lower === "referer") capturedReferer = h.value;
        }
      });

      if (Object.keys(headersMap).length > 0 || capturedReferer) {
        const cacheEntry = {
          headersJson: Object.keys(headersMap).length > 0 ? JSON.stringify(headersMap) : "",
          referer: capturedReferer,
          timestamp: Date.now()
        };
        if (details.requestId) {
          pendingRequestHeaders.set(String(details.tabId) + ":" + String(details.requestId), cacheEntry);
        }
        pendingRequestHeaders.set(String(details.tabId) + ":" + details.url, cacheEntry);
        if (pendingRequestHeaders.size > MAX_REQUEST_HEADERS_CACHE) {
          const oldest = pendingRequestHeaders.keys().next().value;
          if (oldest) pendingRequestHeaders.delete(oldest);
        }
      }
    } catch (_) {}
  }

  function onMediaResponseHeaders(details) {
    try {
      if (!details || details.tabId < 0) return;
      if (isYouTubePageUrl(details.documentUrl || details.originUrl || "")) return;

      if (
        details.statusCode < 200 ||
        details.statusCode >= 300
      ) {
        return;
      }

      if (!isHttpUrl(details.url) || isSegmentUrl(details.url)) {
        return;
      }

      const headers = Array.isArray(details.responseHeaders)
        ? details.responseHeaders
        : [];

      const responseMime = stripMimeParameters(
        getHeader(headers, "content-type")
      );

      const contentDisposition = getHeader(
        headers,
        "content-disposition"
      );

      const mime = inferResponseMime(responseMime, contentDisposition);

      const knownByUrl =
        MEDIA_URL_RE.test(details.url) ||
        Boolean(
          extensionFromName(
            filenameFromContentDisposition(contentDisposition)
          )
        );

      const knownByMime = isSupportedMediaMime(mime);

      if (!knownByUrl && !knownByMime) return;

      const manifest = isManifest(details.url, mime);

      // A manifest may be served with a generic MIME type. Its body parser
      // performs content validation after the bounded fetch.
      if (!knownByMime && !manifest) return;

      const sizeBytes = getReliableSizeBytes(details, headers, manifest);

      const headerKeyReq = String(details.tabId) + ":" + String(details.requestId);
      const headerKeyUrl = String(details.tabId) + ":" + details.url;
      const cachedHeaders = pendingRequestHeaders.get(headerKeyReq) || pendingRequestHeaders.get(headerKeyUrl);

      const requestHeadersJson = cachedHeaders ? cachedHeaders.headersJson : "";
      const requestReferer = (cachedHeaders && cachedHeaders.referer)
        ? cachedHeaders.referer
        : (details.documentUrl || details.originUrl || "");

      const item = {
        type: "espium-network-media",
        url: details.url,       // Exact URL: never strip or reorder signed query parameters.
        rawUrl: details.url,
        mime,
        kind: manifest ? "manifest" : "file",
        documentUrl: details.documentUrl || details.originUrl || "",
        requestReferer: requestReferer,
        requestHeadersJson: requestHeadersJson,
        rangedQuery: !manifest && hasByteRangeQuery(details.url),
        sizeBytes
      };

      rememberMedia(
        details.tabId,
        details.frameId,
        item,
        details.documentUrl || details.originUrl || ""
      );

      sendToFrame(
        details.tabId,
        details.frameId,
        item
      );
    } catch (_) {
      // A malformed response or unexpected browser detail must not break
      // other background listeners or page loading.
    }
  }

  function positiveSafeInteger(value, maximum = Number.MAX_SAFE_INTEGER) {
    const number = typeof value === "number" ? value : Number(value);
    return Number.isSafeInteger(number) && number > 0 && number <= maximum
      ? number
      : null;
  }

  function cleanNativeItem(candidate) {
    if (!candidate || typeof candidate !== "object" || Array.isArray(candidate)) return null;
    const url = typeof candidate.url === "string" ? candidate.url : "";
    if (!isHttpUrl(url) || url.length > 8192 || isSegmentUrl(url)) return null;

    const rawMime = typeof (candidate.mime || candidate.mimeType) === "string"
      ? String(candidate.mime || candidate.mimeType).split(";", 1)[0].trim().toLowerCase()
      : "";
    let format = typeof candidate.format === "string" ? candidate.format.trim().slice(0, 48).toUpperCase() : "";
    if (rawMime === "application/vnd.apple.mpegurl" || rawMime === "application/x-mpegurl" || /\.m3u8(?:$|[?#])/i.test(url)) format = "HLS";
    else if (rawMime === "application/dash+xml" || /\.mpd(?:$|[?#])/i.test(url)) format = "DASH";
    else if (!format) {
      const byMime = {
        "video/mp4": "MP4", "video/webm": "WebM", "video/quicktime": "MOV",
        "video/x-matroska": "MKV", "video/x-msvideo": "AVI", "video/3gpp": "3GP",
        "video/mpeg": "MPEG", "video/ogg": "OGV", "video/x-flv": "FLV",
        "video/x-ms-wmv": "WMV", "audio/mpeg": "MP3", "audio/mp4": "M4A",
        "audio/aac": "AAC", "audio/ogg": "OGG", "audio/flac": "FLAC",
        "audio/wav": "WAV", "audio/webm": "WebM Audio"
      };
      const extension = extensionFromName(parseUrl(url)?.pathname || "");
      format = byMime[rawMime] || ({ m4v: "MP4", mp4: "MP4", webm: "WebM", mov: "MOV", mkv: "MKV", avi: "AVI", "3gp": "3GP", mpg: "MPEG", mpeg: "MPEG", ogv: "OGV", flv: "FLV", wmv: "WMV", mp3: "MP3", m4a: "M4A", aac: "AAC", ogg: "OGG", oga: "OGG", flac: "FLAC", wav: "WAV" })[extension] || "";
    }
    if (!format) return null;

    const item = {
      url: url,
      kind: typeof candidate.kind === "string" ? candidate.kind.slice(0, 32) : "unknown",
      mime: rawMime || null,
      format: format,
      width: positiveSafeInteger(candidate.width, 16384) || 0,
      height: positiveSafeInteger(candidate.height, 16384) || 0,
      sizeBytes: positiveSafeInteger(candidate.sizeBytes),
      durationSeconds: positiveSafeInteger(candidate.durationSeconds, 31536000),
      videoId: typeof candidate.videoId === "string" ? candidate.videoId.slice(0, 256) : "",
      requestReferer: typeof candidate.requestReferer === "string" && candidate.requestReferer.length <= 8192 && isHttpUrl(candidate.requestReferer)
        ? candidate.requestReferer
        : typeof candidate.documentUrl === "string" && candidate.documentUrl.length <= 8192 && isHttpUrl(candidate.documentUrl)
          ? candidate.documentUrl
          : "",
      thumbnailUrl: typeof candidate.thumbnailUrl === "string" && isHttpUrl(candidate.thumbnailUrl) && candidate.thumbnailUrl.length <= 8192
        ? candidate.thumbnailUrl
        : null,
    };

    ["formatId", "representationId", "streamType", "videoCodec", "audioCodec", "codecString", "author", "title", "audioGroupId", "videoGroupId", "pairingGroupId", "audioQuality", "language", "audioTrackId"].forEach(function (key) {
      if (typeof candidate[key] === "string" && candidate[key].length <= 256) item[key] = candidate[key];
    });
    if (typeof candidate.requestHeadersJson === "string" && candidate.requestHeadersJson.length <= 4096) {
      item.requestHeadersJson = candidate.requestHeadersJson;
    }
    ["itag", "bitrate", "fps"].forEach(function (key) {
      item[key] = positiveSafeInteger(candidate[key]);
    });
    ["hasAudio", "hasVideo"].forEach(function (key) {
      if (typeof candidate[key] === "boolean") item[key] = candidate[key];
    });
    ["isAdaptive", "isLive"].forEach(function (key) {
      if (typeof candidate[key] === "boolean") item[key] = candidate[key];
    });
    return item;
  }

  function pruneNativeSeen(now = Date.now()) {
    for (const [key, entry] of nativeMediaSeen) {
      if (!entry || now - entry.at > NATIVE_DEDUPE_TTL_MS) nativeMediaSeen.delete(key);
    }
    while (nativeMediaSeen.size > MAX_NATIVE_DEDUPE_KEYS) {
      nativeMediaSeen.delete(nativeMediaSeen.keys().next().value);
    }
  }

  function nativeItemIdentity(item, documentUrl, frameId, tabId) {
    return [
      Number.isInteger(tabId) ? tabId : "tab?",
      getDocumentKey(documentUrl || ""),
      Number.isInteger(frameId) ? frameId : 0,
      item.url,
      item.videoId,
      item.formatId || item.representationId || item.itag || "",
      item.streamType || "",
      item.mime || "",
      item.width || 0,
      item.height || 0
    ].join("|");
  }

  function nativeItemFingerprint(item) {
    return [
      item.kind, item.format, item.mime, item.sizeBytes || "",
      item.durationSeconds || "", item.bitrate || "",
      item.fps || "", item.videoCodec || "", item.audioCodec || "",
      item.codecString || "", item.thumbnailUrl || "", item.title || "",
      item.hasAudio, item.hasVideo, item.audioGroupId || "", item.videoGroupId || "",
      item.pairingGroupId || "", item.audioQuality || "", item.language || "",
      item.audioTrackId || "", item.isAdaptive, item.isLive, item.requestReferer || ""
    ].join("|");
  }

  function sendNativeMediaMessage(message, sender) {
    const open = message.type === "espium-media-open";
    const isEngineRecord = message.type === "espium-media-engine-record";
    const documentUrl = isHttpUrl(sender && sender.url)
      ? sender.url
      : (isHttpUrl(message.pageUrl) ? message.pageUrl : "");
    const frameId = Number.isInteger(sender && sender.frameId) ? sender.frameId : 0;
    const tabId = sender && sender.tab && sender.tab.id;
    if (!Number.isInteger(tabId) || tabId < 0 || !documentUrl) return Promise.resolve();
    const topPageUrl = isHttpUrl(sender && sender.tab && sender.tab.url)
      ? sender.tab.url
      : documentUrl;
    if (isYouTubePageUrl(documentUrl) || isYouTubePageUrl(topPageUrl)) return Promise.resolve();
    const rawItems = isEngineRecord
      ? [message.item]
      : (Array.isArray(message.items) ? message.items.slice(0, MAX_NATIVE_ITEMS) : []);
    const items = rawItems.map(cleanNativeItem).filter(Boolean);
    const now = Date.now();
    pruneNativeSeen(now);

    const fresh = open ? items : items.filter(function (item) {
      const identity = nativeItemIdentity(item, documentUrl, frameId, tabId);
      const fingerprint = nativeItemFingerprint(item);
      const previous = nativeMediaSeen.get(identity);
      nativeMediaSeen.set(identity, { fingerprint: fingerprint, at: now });
      return !previous || previous.fingerprint !== fingerprint;
    });

    if (!open && fresh.length === 0) return Promise.resolve();

    const payload = {
      type: open ? "espium-media-open" : "espium-media",
      pageUrl: topPageUrl,
      frameId: frameId,
      items: fresh
    };
    if (typeof message.videoId === "string") payload.videoId = message.videoId.slice(0, 256);

    // GeckoView associates a GeckoSession with content-script native messages;
    // background-script messages have sender.session == null on the Android side.
    return sendToFrame(tabId, 0, {
      type: "espium-native-media-forward",
      payload: payload
    });
  }

  function forwardPlatformSnapshot(message, sender) {
    const tabId = sender && sender.tab && sender.tab.id;
    const frameId = Number.isInteger(sender && sender.frameId) ? sender.frameId : 0;
    const pageUrl = sender && typeof sender.url === "string" ? sender.url : "";
    if (!Number.isInteger(tabId) || tabId < 0 || frameId !== 0 || !isHttpUrl(pageUrl) || isYouTubePageUrl(pageUrl)) return Promise.resolve();
    if (!message.data || typeof message.data !== "object" || Array.isArray(message.data)) return Promise.resolve();
    let serializedLength = 0;
    try { serializedLength = JSON.stringify(message.data).length; } catch (_) { return Promise.resolve(); }
    if (serializedLength > 512 * 1024) return Promise.resolve();
    sendToFrame(tabId, 0, {
      type: "espium-platform-data",
      data: message.data,
      pageUrl: pageUrl,
      tabId: tabId,
      frameId: 0
    });
    return Promise.resolve();
  }

  function replayFrameMedia(sender) {
    const tabId = sender?.tab?.id;

    if (!Number.isInteger(tabId) || tabId < 0) {
      return Promise.resolve();
    }

    const frameId = Number.isInteger(sender.frameId)
      ? sender.frameId
      : 0;

    const senderDocument = getDocumentKey(sender.url || "");
    if (isYouTubePageUrl(senderDocument)) return Promise.resolve();

    const now = Date.now();

    pruneCaches(now);
    pruneTabCache(tabId, now);

    const cache = recentMedia.get(tabId);

    if (!cache) {
      return Promise.resolve();
    }

    const pending = [];
    let replayed = 0;

    for (const [key, entry] of cache) {
      if (now - entry.at > CACHE_LIFETIME_MS) {
        cache.delete(key);
        continue;
      }

      if (entry.frameId !== frameId) continue;

      if (
        entry.documentUrl &&
        senderDocument &&
        entry.documentUrl !== senderDocument
      ) {
        continue;
      }

      if (replayed >= MAX_REPLAY_ITEMS) {
        break;
      }

      replayed += 1;

      pending.push(new Promise(resolve => {
        try {
          const result = browser.tabs.sendMessage(
            tabId,
            {
              ...entry.item,
              replayed: true
            },
            { frameId }
          );

          if (result && typeof result.then === "function") {
            result.then(resolve, resolve);
          } else {
            resolve();
          }
        } catch (_) {
          resolve();
        }
      }));
    }

    return Promise.all(pending).then(() => undefined);
  }

  // Register listeners synchronously at module load so Gecko can wake an
  // event background page for the relevant events.
  if (
    typeof browser === "undefined" ||
    !browser.webRequest ||
    !browser.runtime ||
    !browser.tabs
  ) {
    console.error("[Espium] Required WebExtension APIs are unavailable.");
    return;
  }

  browser.webRequest.onBeforeRequest.addListener(
    onMainFrameRequest,
    {
      urls: ["<all_urls>"],
      types: ["main_frame"]
    }
  );

  try {
    if (browser.webRequest.onBeforeSendHeaders) {
      browser.webRequest.onBeforeSendHeaders.addListener(
        onMediaRequestHeaders,
        {
          urls: ["<all_urls>"],
          types: ["media", "xmlhttprequest", "other"]
        },
        ["requestHeaders"]
      );
    }
  } catch (err) {
    console.warn("[Espium] Failed to register onBeforeSendHeaders listener:", err);
  }

  browser.webRequest.onHeadersReceived.addListener(
    onMediaResponseHeaders,
    {
      urls: ["<all_urls>"],
      types: ["media", "xmlhttprequest", "other"]
    },
    ["responseHeaders"]
  );

  browser.runtime.onMessage.addListener((message, sender) => {
    if (
      message?.type === "espium-media-open" ||
      message?.type === "espium-media" ||
      message?.type === "espium-media-engine-record"
    ) {
      return sendNativeMediaMessage(message, sender);
    }

    if (message?.type === "espium-platform-snapshot") {
      return forwardPlatformSnapshot(message, sender);
    }

    if (message?.type === "espium-media-rescan") {
      return replayFrameMedia(sender);
    }

    return undefined;
  });

  if (browser.tabs.onRemoved) {
    browser.tabs.onRemoved.addListener(tabId => {
      recentMedia.delete(tabId);
      for (const key of nativeMediaSeen.keys()) {
        if (key.startsWith(String(tabId) + "|")) nativeMediaSeen.delete(key);
      }
    });
  }

  console.info(
    `[Espium] Media background initialized (v${VERSION}).`
  );
})();
