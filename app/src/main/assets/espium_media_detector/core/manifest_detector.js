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
    root.Espium.ManifestDetector = api;

})(typeof globalThis !== "undefined" ? globalThis : this, function () {
    "use strict";

    const DEFAULTS = {
        maxManifests: 500,
        manifestTtlMs: 900000
    };

    const HLS_MIMES = new Set([
        "application/vnd.apple.mpegurl",
        "application/x-mpegurl",
        "audio/mpegurl",
        "audio/x-mpegurl",
        "application/mpegurl"
    ]);

    const DASH_MIMES = new Set([
        "application/dash+xml",
        "video/vnd.3gpp.mpd"
    ]);

    const HLS_EXTENSIONS = new Set(["m3u8"]);
    const DASH_EXTENSIONS = new Set(["mpd"]);

    function asString(value) {
        return typeof value === "string" ? value.trim() : "";
    }

    function normalizeMime(value) {
        return asString(value)
            .split(";")[0]
            .trim()
            .toLowerCase();
    }

    function parseUrl(value, baseUrl) {
        try {
            const url = new URL(value, baseUrl);

            if (
                url.protocol !== "http:" &&
                url.protocol !== "https:"
            ) {
                return null;
            }

            return url;
        } catch (_) {
            return null;
        }
    }

    function getExtension(url) {
        if (!url) return "";

        const match = url.pathname.match(/\.([a-z0-9]{1,8})$/i);

        return match ? match[1].toLowerCase() : "";
    }

    function getPlatform(url) {
        if (!url) return "unknown";

        const host = url.hostname.toLowerCase();

        if (
            host === "facebook.com" ||
            host.endsWith(".facebook.com") ||
            host === "fb.watch" ||
            host.endsWith(".fbcdn.net")
        ) return "facebook";

        if (
            host === "instagram.com" ||
            host.endsWith(".instagram.com") ||
            host.endsWith(".cdninstagram.com")
        ) return "instagram";

        if (
            host === "tiktok.com" ||
            host.endsWith(".tiktok.com") ||
            host.endsWith(".tiktokcdn.com")
        ) return "tiktok";

        if (
            host === "vimeo.com" ||
            host.endsWith(".vimeo.com") ||
            host.endsWith(".vimeocdn.com")
        ) return "vimeo";

        if (
            host === "x.com" ||
            host.endsWith(".x.com") ||
            host === "twitter.com" ||
            host.endsWith(".twitter.com") ||
            host.endsWith(".twimg.com")
        ) return "x";

        if (
            host === "reddit.com" ||
            host.endsWith(".reddit.com") ||
            host.endsWith(".redd.it")
        ) return "reddit";

        return "generic";
    }

    function getManifestType(url, mime) {
        const extension = getExtension(url);
        const normalizedMime = normalizeMime(mime);

        if (
            HLS_EXTENSIONS.has(extension) ||
            HLS_MIMES.has(normalizedMime)
        ) {
            return "hls";
        }

        if (
            DASH_EXTENSIONS.has(extension) ||
            DASH_MIMES.has(normalizedMime)
        ) {
            return "dash";
        }

        return null;
    }

    function safeCallback(callback, args) {
        if (typeof callback !== "function") return;

        try {
            callback.apply(null, args);
        } catch (_) {
            // Consumer callback errors must not stop manifest detection.
        }
    }

    function createManifestDetector(options) {
        options = options || {};

        const config = Object.assign({}, DEFAULTS, options);

        const manifests = new Map();
        const listeners = new Set();

        let destroyed = false;
        let detectedCount = 0;
        let rejectedCount = 0;

        function emit(eventName, payload) {
            listeners.forEach(function (listener) {
                safeCallback(listener, [eventName, payload]);
            });

            safeCallback(config.onEvent, [eventName, payload]);
        }

        function prune() {
            const currentTime = Date.now();

            manifests.forEach(function (entry, key) {
                if (
                    !entry ||
                    currentTime - entry.timestamp > config.manifestTtlMs
                ) {
                    manifests.delete(key);
                }
            });

            while (manifests.size > config.maxManifests) {
                const firstKey = manifests.keys().next().value;
                manifests.delete(firstKey);
            }
        }

        function createIdentity(url, type, tabId, frameId) {
            return [
                tabId == null ? "tab?" : tabId,
                frameId == null ? "frame?" : frameId,
                type,
                url
            ].join("|");
        }

        function validateResponse(details) {
            if (!details) {
                return {
                    valid: false,
                    reason: "missing-response-details"
                };
            }

            const status = Number(details.statusCode);

            if (
                Number.isFinite(status) &&
                (status < 200 || status >= 300)
            ) {
                return {
                    valid: false,
                    reason: "http-status-not-successful"
                };
            }

            if (details.isPartial === true || status === 206) {
                return {
                    valid: false,
                    reason: "partial-response-not-accepted"
                };
            }

            return {
                valid: true,
                reason: null
            };
        }

        function inspect(input) {
            if (destroyed || !input || typeof input !== "object") {
                return null;
            }

            const rawUrl = asString(input.url);

            if (!rawUrl) {
                rejectedCount++;

                emit("rejected", {
                    reason: "missing-url"
                });

                return null;
            }

            const url = parseUrl(rawUrl, input.baseUrl);

            if (!url) {
                rejectedCount++;

                emit("rejected", {
                    url: rawUrl,
                    reason: "invalid-or-unsupported-url"
                });

                return null;
            }

            const responseValidation = validateResponse(input);

            if (!responseValidation.valid) {
                rejectedCount++;

                emit("rejected", {
                    url: rawUrl,
                    reason: responseValidation.reason
                });

                return null;
            }

            const type = getManifestType(url, input.mime);

            if (!type) {
                rejectedCount++;

                return null;
            }

            const identity = createIdentity(
                rawUrl,
                type,
                input.tabId,
                input.frameId
            );

            const existing = manifests.get(identity);

            if (existing) {
                existing.lastSeen = Date.now();

                emit("duplicate", existing.record);

                return Object.assign({}, existing.record);
            }

            const record = {
                url: rawUrl,
                type: type,
                kind: "manifest",
                format: type === "hls" ? "M3U8" : "MPD",

                mime: normalizeMime(input.mime) || null,

                source: input.source || "network",
                platform: getPlatform(url),

                tabId: input.tabId == null ? null : input.tabId,
                frameId: input.frameId == null ? null : input.frameId,

                documentUrl: input.documentUrl || null,
                requestId: input.requestId || null,

                statusCode: input.statusCode || null,
                contentLength: Number.isSafeInteger(
                    Number(input.contentLength)
                ) && Number(input.contentLength) > 0
                    ? Number(input.contentLength)
                    : null,

                sizeBytes: Number.isSafeInteger(
                    Number(input.sizeBytes)
                ) && Number(input.sizeBytes) > 0
                    ? Number(input.sizeBytes)
                    : null,

                contentValidated: false,
                contentProtectionDetected: false,

                isLive: null,
                variantCount: null,

                availability: "unknown",
                detectedAt: Date.now()
            };

            manifests.set(identity, {
                record: record,
                timestamp: Date.now(),
                lastSeen: Date.now()
            });

            prune();

            detectedCount++;

            emit("manifest-detected", Object.assign({}, record));

            return Object.assign({}, record);
        }

        function ingest(candidate) {
            if (!candidate || typeof candidate !== "object") {
                return null;
            }

            return inspect({
                url: candidate.url,
                mime: candidate.mime,
                statusCode: candidate.statusCode,
                contentLength: candidate.contentLength,
                sizeBytes: candidate.sizeBytes,
                isPartial: candidate.isPartial,
                source: candidate.source || "network",
                tabId: candidate.tabId,
                frameId: candidate.frameId,
                documentUrl: candidate.documentUrl,
                requestId: candidate.requestId
            });
        }

        function getManifests(filters) {
            filters = filters || {};

            const result = [];

            manifests.forEach(function (entry) {
                const record = entry.record;

                if (
                    filters.type &&
                    record.type !== filters.type
                ) return;

                if (
                    filters.tabId != null &&
                    record.tabId !== filters.tabId
                ) return;

                if (
                    filters.frameId != null &&
                    record.frameId !== filters.frameId
                ) return;

                result.push(Object.assign({}, record));
            });

            return result;
        }

        function clearTab(tabId) {
            manifests.forEach(function (entry, identity) {
                if (entry.record.tabId === tabId) {
                    manifests.delete(identity);
                }
            });

            emit("tab-cleared", {
                tabId: tabId
            });
        }

        function clearFrame(tabId, frameId) {
            manifests.forEach(function (entry, identity) {
                if (
                    entry.record.tabId === tabId &&
                    entry.record.frameId === frameId
                ) {
                    manifests.delete(identity);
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

        function getStats() {
            return {
                manifestCount: manifests.size,
                detectedCount: detectedCount,
                rejectedCount: rejectedCount,
                destroyed: destroyed
            };
        }

        function destroy() {
            if (destroyed) return;

            destroyed = true;

            manifests.clear();
            listeners.clear();

        }

        return {
            inspect: inspect,
            ingest: ingest,
            getManifests: getManifests,
            clearTab: clearTab,
            clearFrame: clearFrame,
            subscribe: subscribe,
            getStats: getStats,
            destroy: destroy
        };
    }

    return {
        createManifestDetector: createManifestDetector,
        getManifestType: getManifestType
    };
});
