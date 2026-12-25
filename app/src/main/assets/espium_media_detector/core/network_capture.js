/**
 * ESPium Media Detector
 */

(function (root, factory) {
    "use strict";

    const api = factory();

    if (typeof module === "object" && module.exports) {
        module.exports = api;
    }

    root.Espium = root.Espium || {};
    root.Espium.NetworkCapture = api;

})(typeof globalThis !== "undefined" ? globalThis : this, function () {
    "use strict";

    const DEFAULTS = {
        maxPendingRequests: 1500,
        maxRecentCaptures: 2000,
        requestTtlMs: 120000,
        captureTtlMs: 900000,
        includeSegments: false,
        captureUnknownMime: false
    };

    const MEDIA_EXTENSIONS = {
        mp4: "video",
        m4v: "video",
        webm: "video",
        mov: "video",
        mkv: "video",
        avi: "video",
        mpeg: "video",
        mpg: "video",
        "3gp": "video",
        ts: "video",
        m3u8: "manifest",
        mpd: "manifest",
        mp3: "audio",
        m4a: "audio",
        aac: "audio",
        ogg: "audio",
        oga: "audio",
        opus: "audio",
        wav: "audio",
        flac: "audio",
        wma: "audio"
    };

    const MIME_TYPES = {
        "application/vnd.apple.mpegurl": "manifest",
        "application/x-mpegurl": "manifest",
        "application/dash+xml": "manifest",
        "audio/mpegurl": "manifest",
        "audio/x-mpegurl": "manifest",
        "video/mp2t": "video",
        "video/mp4": "video",
        "video/webm": "video",
        "video/quicktime": "video",
        "video/x-matroska": "video",
        "audio/mp4": "audio",
        "audio/mpeg": "audio",
        "audio/aac": "audio",
        "audio/ogg": "audio",
        "audio/opus": "audio",
        "audio/wav": "audio",
        "audio/flac": "audio"
    };

    const SEGMENT_EXTENSIONS = new Set([
        "ts", "m4s", "cmfv", "cmfa", "aac", "mp4",
        "m4a", "webm", "vtt", "jpg", "jpeg", "png"
    ]);

    function now() {
        return Date.now();
    }

    function asString(value) {
        return typeof value === "string" ? value.trim() : "";
    }

    function positiveInteger(value) {
        const number = Number(value);

        return Number.isSafeInteger(number) && number > 0
            ? number
            : null;
    }

    function parseUrl(value) {
        try {
            const url = new URL(value);

            if (url.protocol !== "http:" && url.protocol !== "https:") {
                return null;
            }

            return url;
        } catch (_) {
            return null;
        }
    }

    function getPathExtension(url) {
        if (!url) return "";

        const pathname = url.pathname || "";
        const match = pathname.match(/\.([a-z0-9]{1,8})$/i);

        return match ? match[1].toLowerCase() : "";
    }

    function normalizeMime(value) {
        return asString(value)
            .split(";")[0]
            .trim()
            .toLowerCase();
    }

    function getHeader(headers, name) {
        if (!Array.isArray(headers)) return null;

        const target = name.toLowerCase();

        for (let i = 0; i < headers.length; i++) {
            const header = headers[i];

            if (
                header &&
                typeof header.name === "string" &&
                header.name.toLowerCase() === target
            ) {
                return asString(header.value) || null;
            }
        }

        return null;
    }

    function parseContentRange(value) {
        if (!value) return null;

        const match = String(value).match(
            /^bytes\s+(\d+)-(\d+)\/(\d+|\*)$/i
        );

        if (!match) return null;

        const start = Number(match[1]);
        const end = Number(match[2]);
        const total = match[3] === "*" ? null : Number(match[3]);

        if (
            !Number.isSafeInteger(start) ||
            !Number.isSafeInteger(end) ||
            end < start
        ) {
            return null;
        }

        return {
            start: start,
            end: end,
            total: Number.isSafeInteger(total) && total > 0
                ? total
                : null
        };
    }

    function getPlatform(url) {
        if (!url) return "unknown";

        const host = url.hostname.toLowerCase();

        if (
            host === "facebook.com" ||
            host.endsWith(".facebook.com") ||
            host === "fb.watch" ||
            host.endsWith(".fbcdn.net")
        ) {
            return "facebook";
        }

        if (
            host === "instagram.com" ||
            host.endsWith(".instagram.com") ||
            host.endsWith(".cdninstagram.com")
        ) {
            return "instagram";
        }

        if (
            host === "tiktok.com" ||
            host.endsWith(".tiktok.com") ||
            host.endsWith(".tiktokcdn.com")
        ) {
            return "tiktok";
        }

        if (
            host === "vimeo.com" ||
            host.endsWith(".vimeo.com") ||
            host.endsWith(".vimeocdn.com")
        ) {
            return "vimeo";
        }

        if (
            host === "x.com" ||
            host.endsWith(".x.com") ||
            host === "twitter.com" ||
            host.endsWith(".twitter.com") ||
            host.endsWith(".twimg.com")
        ) {
            return "x";
        }

        if (
            host === "reddit.com" ||
            host.endsWith(".reddit.com") ||
            host.endsWith(".redd.it")
        ) {
            return "reddit";
        }

        return "generic";
    }

    function getRequestKey(details) {
        const requestId = asString(details.requestId);

        if (!requestId) return null;

        return [
            details.tabId == null ? "tab?" : details.tabId,
            details.frameId == null ? "frame?" : details.frameId,
            requestId
        ].join(":");
    }

    function getMediaKind(mime, extension) {
        if (MIME_TYPES[mime]) {
            return MIME_TYPES[mime];
        }

        if (mime.indexOf("video/") === 0) {
            return "video";
        }

        if (mime.indexOf("audio/") === 0) {
            return "audio";
        }

        if (MEDIA_EXTENSIONS[extension]) {
            return MEDIA_EXTENSIONS[extension];
        }

        return null;
    }

    function isSegment(extension, url) {
        if (extension === "m4s" || extension === "cmfv" ||
            extension === "cmfa") {
            return true;
        }

        if (extension === "ts") {
            return true;
        }

        if (url && /\/segment[s]?\//i.test(url.pathname)) {
            return true;
        }

        return false;
    }

    function getFormat(mime, extension) {
        if (extension) {
            return extension.toUpperCase();
        }

        const subtype = mime.split("/")[1] || "";

        if (!subtype) return null;

        return subtype
            .split(";")[0]
            .replace(/^x-/, "")
            .toUpperCase();
    }

    function safeInvoke(callback, args) {
        if (typeof callback !== "function") return;

        try {
            callback.apply(null, args);
        } catch (error) {
            // Consumer errors must not interrupt network observation.
        }
    }

    function createNetworkCapture(options) {
        options = options || {};

        const config = Object.assign({}, DEFAULTS, options);

        const pending = new Map();
        const recentCaptures = new Map();
        const listeners = new Set();

        let registry = options.registry || null;
        let normalizer = typeof options.normalize === "function"
            ? options.normalize
            : null;

        let destroyed = false;

        function emit(eventName, payload) {
            listeners.forEach(function (listener) {
                safeInvoke(listener, [eventName, payload]);
            });

            safeInvoke(config.onEvent, [eventName, payload]);
        }

        function pruneMap(map, maxItems, ttl) {
            const currentTime = now();

            map.forEach(function (value, key) {
                if (
                    !value ||
                    currentTime - value.timestamp > ttl
                ) {
                    map.delete(key);
                }
            });

            while (map.size > maxItems) {
                const firstKey = map.keys().next().value;
                map.delete(firstKey);
            }
        }

        function getOrCreateRequest(details) {
            const key = getRequestKey(details);

            if (!key) return null;

            let entry = pending.get(key);

            if (!entry) {
                entry = {
                    key: key,
                    requestId: asString(details.requestId),
                    tabId: details.tabId == null ? null : details.tabId,
                    frameId: details.frameId == null ? null : details.frameId,
                    url: asString(details.url),
                    method: asString(details.method) || "GET",
                    type: asString(details.type) || "other",
                    documentUrl: asString(
                        details.documentUrl || details.originUrl
                    ) || null,
                    requestHeaders: [],
                    responseHeaders: [],
                    statusCode: null,
                    timestamp: now(),
                    updatedAt: now(),
                    completed: false,
                    error: null
                };

                pending.set(key, entry);
            }

            entry.updatedAt = now();

            if (details.url) {
                entry.url = asString(details.url);
            }

            if (details.method) {
                entry.method = asString(details.method);
            }

            if (details.type) {
                entry.type = asString(details.type);
            }

            if (details.documentUrl || details.originUrl) {
                entry.documentUrl = asString(
                    details.documentUrl || details.originUrl
                );
            }

            pruneMap(
                pending,
                config.maxPendingRequests,
                config.requestTtlMs
            );

            return entry;
        }

        function observeRequest(details) {
            if (destroyed || !details) return null;

            const entry = getOrCreateRequest(details);

            if (!entry) return null;

            entry.requestHeaders = Array.isArray(details.requestHeaders)
                ? details.requestHeaders.slice()
                : entry.requestHeaders;

            entry.requestTimestamp = details.timeStamp || now();

            emit("request", {
                requestId: entry.requestId,
                tabId: entry.tabId,
                frameId: entry.frameId,
                url: entry.url,
                method: entry.method,
                type: entry.type
            });

            return entry;
        }

        function buildCandidate(entry, details) {
            const url = parseUrl(entry.url);

            if (!url) return null;

            const responseHeaders = entry.responseHeaders || [];
            const mime = normalizeMime(
                getHeader(responseHeaders, "content-type") || ""
            );

            const extension = getPathExtension(url);
            const kind = getMediaKind(mime, extension);

            const manifest = kind === "manifest";
            const segment = isSegment(extension, url);

            if (segment && !config.includeSegments) {
                return null;
            }

            if (!kind && !config.captureUnknownMime) {
                return null;
            }

            if (
                !kind &&
                config.captureUnknownMime &&
                !/\.(mp4|webm|mov|mkv|mp3|m4a|m3u8|mpd)(?:$|\/)/i.test(
                    url.pathname
                )
            ) {
                return null;
            }

            const statusCode = positiveInteger(entry.statusCode);

            if (
                statusCode &&
                (statusCode < 200 || statusCode >= 300)
            ) {
                return null;
            }

            const contentLength = positiveInteger(
                getHeader(responseHeaders, "content-length")
            );

            const contentRangeHeader = getHeader(
                responseHeaders,
                "content-range"
            );

            const contentRange = parseContentRange(contentRangeHeader);

            let sizeBytes = null;

            if (contentRange && contentRange.total) {
                sizeBytes = contentRange.total;
            } else if (
                statusCode !== 206 &&
                contentLength
            ) {
                sizeBytes = contentLength;
            }

            const isPartial = statusCode === 206 ||
                !!contentRange;

            const platform = getPlatform(url);

            const candidate = {
                url: entry.url,
                kind: kind || null,
                mime: mime || null,
                format: getFormat(mime, extension),
                source: "network",
                platform: platform,
                requestId: entry.requestId,
                tabId: entry.tabId,
                frameId: entry.frameId,
                documentUrl: entry.documentUrl,
                method: entry.method,
                statusCode: statusCode,
                sizeBytes: sizeBytes,
                contentLength: contentLength,
                contentRange: contentRangeHeader || null,
                isPartial: isPartial,
                isManifest: manifest,
                isSegment: segment,
                width: null,
                height: null,
                bitrate: null,
                durationSeconds: null,
                thumbnailUrl: null,
                protection: null,
                availability: "available",
                capturedAt: now()
            };

            const requestHeadersMap = {};
            if (Array.isArray(entry.requestHeaders)) {
                entry.requestHeaders.forEach(function (h) {
                    if (h && h.name && h.value) {
                        const nameLower = h.name.toLowerCase();
                        if (["cookie", "authorization", "user-agent", "origin", "referer", "x-requested-with", "x-csrf-token"].includes(nameLower)) {
                            requestHeadersMap[h.name] = h.value;
                        }
                    }
                });
            }
            if (Object.keys(requestHeadersMap).length > 0) {
                candidate.requestHeadersJson = JSON.stringify(requestHeadersMap);
            }

            return candidate;
        }

        function getCaptureIdentity(candidate) {
            return [
                candidate.tabId,
                candidate.frameId,
                candidate.url,
                candidate.kind || "unknown",
                candidate.mime || ""
            ].join("|");
        }

        function publishCandidate(candidate) {
            if (!candidate || destroyed) return null;

            const identity = getCaptureIdentity(candidate);
            const previous = recentCaptures.get(identity);

            if (previous) {
                const age = now() - previous.timestamp;

                if (age < config.captureTtlMs) {
                    emit("duplicate", candidate);
                    return null;
                }
            }

            recentCaptures.set(identity, {
                timestamp: now(),
                url: candidate.url
            });

            pruneMap(
                recentCaptures,
                config.maxRecentCaptures,
                config.captureTtlMs
            );

            let result = candidate;

            if (normalizer) {
                try {
                    const normalized = normalizer(candidate, {
                        source: "network",
                        tabId: candidate.tabId,
                        frameId: candidate.frameId
                    });

                    if (normalized) {
                        result = normalized;
                    }
                } catch (error) {
                    emit("normalization-error", {
                        error: String(error),
                        candidate: candidate
                    });
                }
            }

            if (registry && typeof registry.register === "function") {
                try {
                    registry.register(result, {
                        source: "network",
                        tabId: candidate.tabId,
                        frameId: candidate.frameId
                    });
                } catch (error) {
                    emit("registry-error", {
                        error: String(error),
                        candidate: result
                    });
                }
            }

            safeInvoke(config.onMedia, [result]);

            emit("media", result);

            return result;
        }

        function observeResponse(details) {
            if (destroyed || !details) return null;

            const entry = getOrCreateRequest(details);

            if (!entry) return null;

            entry.statusCode = details.statusCode || null;
            entry.responseHeaders = Array.isArray(details.responseHeaders)
                ? details.responseHeaders.slice()
                : [];

            entry.fromCache = !!details.fromCache;
            entry.responseTimestamp = details.timeStamp || now();
            entry.updatedAt = now();

            const candidate = buildCandidate(entry, details);

            if (!candidate) {
                emit("response-ignored", {
                    requestId: entry.requestId,
                    url: entry.url,
                    statusCode: entry.statusCode
                });

                return null;
            }

            return publishCandidate(candidate);
        }

        function observeCompleted(details) {
            if (destroyed || !details) return false;

            const key = getRequestKey(details);

            if (!key) return false;

            const entry = pending.get(key);

            if (!entry) return false;

            entry.completed = true;
            entry.updatedAt = now();

            if (details.statusCode) {
                entry.statusCode = details.statusCode;
            }

            emit("completed", {
                requestId: entry.requestId,
                tabId: entry.tabId,
                frameId: entry.frameId,
                url: entry.url,
                statusCode: entry.statusCode
            });

            pending.delete(key);

            return true;
        }

        function observeError(details) {
            if (destroyed || !details) return false;

            const key = getRequestKey(details);

            if (!key) return false;

            const entry = pending.get(key);

            if (entry) {
                entry.error = asString(details.error) || "request-failed";

                emit("request-error", {
                    requestId: entry.requestId,
                    tabId: entry.tabId,
                    frameId: entry.frameId,
                    url: entry.url,
                    error: entry.error
                });

                pending.delete(key);
            }

            return !!entry;
        }

        function ingest(event) {
            if (!event || typeof event !== "object") {
                return null;
            }

            switch (event.event || event.type) {
                case "request":
                case "onBeforeRequest":
                    return observeRequest(event);

                case "response":
                case "onHeadersReceived":
                    return observeResponse(event);

                case "completed":
                case "onCompleted":
                    return observeCompleted(event);

                case "error":
                case "onErrorOccurred":
                    return observeError(event);

                default:
                    return null;
            }
        }

        function clearTab(tabId) {
            pending.forEach(function (entry, key) {
                if (entry.tabId === tabId) {
                    pending.delete(key);
                }
            });

            recentCaptures.forEach(function (entry, key) {
                if (key.indexOf(String(tabId) + "|") === 0) {
                    recentCaptures.delete(key);
                }
            });

            emit("tab-cleared", { tabId: tabId });
        }

        function clearFrame(tabId, frameId) {
            pending.forEach(function (entry, key) {
                if (
                    entry.tabId === tabId &&
                    entry.frameId === frameId
                ) {
                    pending.delete(key);
                }
            });

            recentCaptures.forEach(function (entry, key) {
                const prefix = String(tabId) + "|" +
                    String(frameId) + "|";

                if (key.indexOf(prefix) === 0) {
                    recentCaptures.delete(key);
                }
            });

            emit("frame-cleared", {
                tabId: tabId,
                frameId: frameId
            });
        }

        function subscribe(listener) {
            if (typeof listener !== "function") {
                return function () {};
            }

            listeners.add(listener);

            return function unsubscribe() {
                listeners.delete(listener);
            };
        }

        function setRegistry(value) {
            registry = value || null;
        }

        function setNormalizer(callback) {
            normalizer = typeof callback === "function"
                ? callback
                : null;
        }

        function snapshot() {
            return {
                pendingRequests: pending.size,
                recentCaptures: recentCaptures.size,
                destroyed: destroyed
            };
        }

        function destroy() {
            if (destroyed) return;

            destroyed = true;

            pending.clear();
            recentCaptures.clear();
            listeners.clear();

            registry = null;
            normalizer = null;
        }

        return {
            observeRequest: observeRequest,
            observeResponse: observeResponse,
            observeCompleted: observeCompleted,
            observeError: observeError,
            ingest: ingest,
            subscribe: subscribe,
            setRegistry: setRegistry,
            setNormalizer: setNormalizer,
            clearTab: clearTab,
            clearFrame: clearFrame,
            snapshot: snapshot,
            destroy: destroy
        };
    }

    return {
        createNetworkCapture: createNetworkCapture,
        getPlatform: getPlatform,
        getMediaKind: getMediaKind,
        parseContentRange: parseContentRange
    };
});
