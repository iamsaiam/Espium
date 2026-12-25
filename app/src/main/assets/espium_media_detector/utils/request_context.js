/**
 * ESPium Media Detector - Request Context
 */

(function (root, factory) {
  "use strict";

  const api = factory();

  if (typeof module === "object" && module.exports) {
    module.exports = api;
  }

  root.Espium = root.Espium || {};
  root.Espium.RequestContext = api;
})(typeof globalThis !== "undefined" ? globalThis : this, function () {
  "use strict";

  const DEFAULTS = Object.freeze({
    maxEntries: 2000,
    maxAgeMs: 30 * 60 * 1000,
    cleanupIntervalMs: 60 * 1000,
    maxHeaderLength: 8192,
    maxUrlLength: 16384,
    maxStringLength: 2048
  });

  const SENSITIVE_HEADERS = new Set([
    "authorization",
    "proxy-authorization",
    "cookie",
    "set-cookie",
    "x-api-key"
  ]);

  const ALLOWED_REQUEST_TYPES = new Set([
    "main_frame",
    "sub_frame",
    "stylesheet",
    "script",
    "image",
    "font",
    "object",
    "xmlhttprequest",
    "ping",
    "media",
    "websocket",
    "other"
  ]);

  function now() {
    return Date.now();
  }

  function isObject(value) {
    return value !== null &&
      typeof value === "object" &&
      !Array.isArray(value);
  }

  function toSafeString(value, maxLength) {
    if (value === null || value === undefined) {
      return "";
    }

    const result = String(value).trim();

    return result.slice(0, maxLength || DEFAULTS.maxStringLength);
  }

  function toSafeNumber(value, fallback) {
    const number = Number(value);

    return Number.isFinite(number) ? number : fallback;
  }

  function normalizeUrl(value) {
    const input = toSafeString(value, DEFAULTS.maxUrlLength);

    if (!input) {
      return "";
    }

    try {
      const parsed = new URL(input);

      if (!["http:", "https:"].includes(parsed.protocol)) {
        return "";
      }

      return parsed.href;
    } catch (_) {
      return "";
    }
  }

  function normalizeRequestType(value) {
    const type = toSafeString(value, 64).toLowerCase();

    return ALLOWED_REQUEST_TYPES.has(type) ? type : "other";
  }

  function normalizeHeaders(headers, options) {
    const result = {};
    const source = headers || {};
    const maxLength = options.maxHeaderLength;

    try {
      if (Array.isArray(source)) {
        for (const header of source) {
          if (!header || !header.name) {
            continue;
          }

          const name = toSafeString(header.name, 256).toLowerCase();

          if (!name || SENSITIVE_HEADERS.has(name)) {
            continue;
          }

          result[name] = toSafeString(header.value, maxLength);
        }
      } else if (isObject(source)) {
        for (const [rawName, rawValue] of Object.entries(source)) {
          const name = toSafeString(rawName, 256).toLowerCase();

          if (!name || SENSITIVE_HEADERS.has(name)) {
            continue;
          }

          result[name] = toSafeString(rawValue, maxLength);
        }
      }
    } catch (_) {
      return {};
    }

    return result;
  }

  function normalizePlatform(value) {
    const platform = toSafeString(value, 64).toLowerCase();

    const supported = new Set([
      "facebook",
      "instagram",
      "tiktok",
      "vimeo",
      "x",
      "twitter",
      "reddit",
      "generic",
      "unknown"
    ]);

    if (!supported.has(platform)) {
      return "unknown";
    }

    return platform === "twitter" ? "x" : platform;
  }

  function inferPlatform(url) {
    if (!url) {
      return "unknown";
    }

    try {
      const hostname = new URL(url).hostname.toLowerCase();

      if (
        hostname === "facebook.com" ||
        hostname.endsWith(".facebook.com") ||
        hostname === "fb.watch"
      ) return "facebook";

      if (
        hostname === "instagram.com" ||
        hostname.endsWith(".instagram.com")
      ) return "instagram";

      if (
        hostname === "tiktok.com" ||
        hostname.endsWith(".tiktok.com")
      ) return "tiktok";

      if (
        hostname === "vimeo.com" ||
        hostname.endsWith(".vimeo.com")
      ) return "vimeo";

      if (
        hostname === "x.com" ||
        hostname.endsWith(".x.com") ||
        hostname === "twitter.com" ||
        hostname.endsWith(".twitter.com")
      ) return "x";

      if (
        hostname === "reddit.com" ||
        hostname.endsWith(".reddit.com") ||
        hostname === "redd.it"
      ) return "reddit";

      return "generic";
    } catch (_) {
      return "unknown";
    }
  }

  function createContextId() {
    if (
      typeof crypto !== "undefined" &&
      typeof crypto.randomUUID === "function"
    ) {
      return crypto.randomUUID();
    }

    return [
      now().toString(36),
      Math.random().toString(36).slice(2, 12)
    ].join("-");
  }

  function createRequestContextManager(options) {
    const config = Object.assign({}, DEFAULTS, options || {});

    const entries = new Map();
    const listeners = new Set();

    let destroyed = false;
    let cleanupTimer = null;

    function emit(eventName, payload) {
      for (const listener of listeners) {
        try {
          listener({
            type: eventName,
            payload: payload || null,
            timestamp: now()
          });
        } catch (_) {
          // One listener must not break other listeners.
        }
      }
    }

    function makeKey(requestId, tabId, frameId) {
      if (requestId !== undefined && requestId !== null) {
        return "request:" + String(requestId);
      }

      return [
        "context",
        tabId === undefined ? "na" : String(tabId),
        frameId === undefined ? "na" : String(frameId)
      ].join(":") + ":" + createContextId();
    }

    function normalizeInput(input) {
      const raw = isObject(input) ? input : {};

      const pageUrl = normalizeUrl(
        raw.pageUrl ||
        raw.documentUrl ||
        raw.originUrl ||
        raw.initiator
      );

      const requestUrl = normalizeUrl(
        raw.requestUrl ||
        raw.url ||
        raw.mediaUrl
      );

      const platform = normalizePlatform(raw.platform) !== "unknown"
        ? normalizePlatform(raw.platform)
        : inferPlatform(pageUrl || requestUrl);

      const tabId = toSafeNumber(raw.tabId, -1);
      const frameId = toSafeNumber(raw.frameId, -1);
      const parentFrameId = toSafeNumber(raw.parentFrameId, -1);

      return {
        requestId: toSafeString(raw.requestId, 256) || null,
        tabId,
        frameId,
        parentFrameId,

        pageUrl,
        requestUrl,

        originUrl: normalizeUrl(raw.originUrl),
        documentUrl: normalizeUrl(raw.documentUrl),

        method: toSafeString(raw.method, 16).toUpperCase() || "GET",
        requestType: normalizeRequestType(
          raw.requestType || raw.type
        ),

        platform,

        resourceType: toSafeString(raw.resourceType, 64).toLowerCase(),
        mimeType: toSafeString(raw.mimeType || raw.mime, 256).toLowerCase(),

        headers: normalizeHeaders(raw.headers, config),

        statusCode: toSafeNumber(raw.statusCode, null),
        responseHeaders: normalizeHeaders(raw.responseHeaders, config),

        isMainFrame: raw.isMainFrame === true,
        isThirdParty: raw.isThirdParty === true,

        initiator: toSafeString(raw.initiator, 512),
        referrer: normalizeUrl(raw.referrer),

        createdAt: toSafeNumber(raw.createdAt, now()),
        updatedAt: now(),
        lastSeenAt: now(),

        metadata: isObject(raw.metadata)
          ? Object.assign({}, raw.metadata)
          : {}
      };
    }

    function cloneContext(context) {
      if (!context) {
        return null;
      }

      return {
        ...context,
        headers: { ...context.headers },
        responseHeaders: { ...context.responseHeaders },
        metadata: { ...context.metadata }
      };
    }

    function enforceCapacity() {
      const maxEntries = Math.max(
        1,
        Math.floor(toSafeNumber(config.maxEntries, DEFAULTS.maxEntries))
      );

      while (entries.size > maxEntries) {
        const oldestKey = entries.keys().next().value;

        if (oldestKey === undefined) {
          break;
        }

        const removed = entries.get(oldestKey);

        entries.delete(oldestKey);
        emit("evicted", cloneContext(removed));
      }
    }

    function cleanupExpired() {
      if (destroyed) {
        return 0;
      }

      const maxAge = Math.max(
        1000,
        toSafeNumber(config.maxAgeMs, DEFAULTS.maxAgeMs)
      );

      const cutoff = now() - maxAge;
      let removedCount = 0;

      for (const [key, context] of entries.entries()) {
        if (context.lastSeenAt < cutoff) {
          entries.delete(key);
          removedCount++;

          emit("expired", cloneContext(context));
        }
      }

      return removedCount;
    }

    function ensureActive() {
      if (destroyed) {
        throw new Error("RequestContextManager has been destroyed.");
      }
    }

    function create(input) {
      ensureActive();

      const context = normalizeInput(input);
      const key = makeKey(
        context.requestId,
        context.tabId,
        context.frameId
      );

      entries.set(key, context);

      enforceCapacity();

      emit("created", cloneContext(context));

      return cloneContext(context);
    }

    function update(keyOrRequestId, changes) {
      ensureActive();

      const key = entries.has(keyOrRequestId)
        ? keyOrRequestId
        : "request:" + String(keyOrRequestId);

      const existing = entries.get(key);

      if (!existing || !isObject(changes)) {
        return null;
      }

      const updated = normalizeInput(
        Object.assign({}, existing, changes)
      );

      updated.createdAt = existing.createdAt;
      updated.updatedAt = now();
      updated.lastSeenAt = now();

      entries.set(key, updated);

      emit("updated", cloneContext(updated));

      return cloneContext(updated);
    }

    function get(keyOrRequestId) {
      if (destroyed) {
        return null;
      }

      const key = entries.has(keyOrRequestId)
        ? keyOrRequestId
        : "request:" + String(keyOrRequestId);

      return cloneContext(entries.get(key));
    }

    function getByRequestId(requestId) {
      return get("request:" + String(requestId));
    }

    function touch(keyOrRequestId) {
      ensureActive();

      const key = entries.has(keyOrRequestId)
        ? keyOrRequestId
        : "request:" + String(keyOrRequestId);

      const context = entries.get(key);

      if (!context) {
        return false;
      }

      context.lastSeenAt = now();
      context.updatedAt = now();

      return true;
    }

    function remove(keyOrRequestId) {
      ensureActive();

      const key = entries.has(keyOrRequestId)
        ? keyOrRequestId
        : "request:" + String(keyOrRequestId);

      const context = entries.get(key);

      if (!context) {
        return false;
      }

      entries.delete(key);

      emit("removed", cloneContext(context));

      return true;
    }

    function findByUrl(url) {
      if (destroyed) {
        return [];
      }

      const normalized = normalizeUrl(url);

      if (!normalized) {
        return [];
      }

      const results = [];

      for (const context of entries.values()) {
        if (
          context.requestUrl === normalized ||
          context.pageUrl === normalized
        ) {
          results.push(cloneContext(context));
        }
      }

      return results;
    }

    function findByTab(tabId) {
      if (destroyed) {
        return [];
      }

      const id = toSafeNumber(tabId, -1);
      const results = [];

      for (const context of entries.values()) {
        if (context.tabId === id) {
          results.push(cloneContext(context));
        }
      }

      return results;
    }

    function findByPlatform(platform) {
      if (destroyed) {
        return [];
      }

      const normalized = normalizePlatform(platform);

      return Array.from(entries.values())
        .filter(context => context.platform === normalized)
        .map(cloneContext);
    }

    function clearTab(tabId) {
      ensureActive();

      const id = toSafeNumber(tabId, -1);
      let removedCount = 0;

      for (const [key, context] of entries.entries()) {
        if (context.tabId === id) {
          entries.delete(key);
          removedCount++;

          emit("removed", cloneContext(context));
        }
      }

      return removedCount;
    }

    function clearFrame(tabId, frameId) {
      ensureActive();

      const tab = toSafeNumber(tabId, -1);
      const frame = toSafeNumber(frameId, -1);

      let removedCount = 0;

      for (const [key, context] of entries.entries()) {
        if (
          context.tabId === tab &&
          context.frameId === frame
        ) {
          entries.delete(key);
          removedCount++;

          emit("removed", cloneContext(context));
        }
      }

      return removedCount;
    }

    function clear() {
      ensureActive();

      const count = entries.size;

      entries.clear();

      emit("cleared", { count });

      return count;
    }

    function subscribe(listener) {
      ensureActive();

      if (typeof listener !== "function") {
        throw new TypeError("Listener must be a function.");
      }

      listeners.add(listener);

      return function unsubscribe() {
        listeners.delete(listener);
      };
    }

    function snapshot() {
      return {
        size: entries.size,
        destroyed,
        contexts: Array.from(entries.values()).map(cloneContext)
      };
    }

    function startCleanup() {
      ensureActive();

      stopCleanup();

      const interval = Math.max(
        1000,
        toSafeNumber(
          config.cleanupIntervalMs,
          DEFAULTS.cleanupIntervalMs
        )
      );

      cleanupTimer = setInterval(cleanupExpired, interval);

      return true;
    }

    function stopCleanup() {
      if (cleanupTimer !== null) {
        clearInterval(cleanupTimer);
        cleanupTimer = null;
      }

      return true;
    }

    function destroy() {
      if (destroyed) {
        return false;
      }

      stopCleanup();

      entries.clear();

      emit("destroyed", null);

      listeners.clear();

      destroyed = true;

      return true;
    }

    return Object.freeze({
      create,
      update,
      get,
      getByRequestId,
      touch,
      remove,
      findByUrl,
      findByTab,
      findByPlatform,
      clearTab,
      clearFrame,
      clear,
      cleanupExpired,
      subscribe,
      snapshot,
      startCleanup,
      stopCleanup,
      destroy
    });
  }

  return Object.freeze({
    createRequestContextManager,
    normalizeUrl,
    normalizePlatform,
    inferPlatform,
    normalizeRequestType
  });
});
