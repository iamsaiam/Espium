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
    root.Espium.PlatformDetector = api;

})(typeof globalThis !== "undefined" ? globalThis : this, function () {
    "use strict";

    const DEFAULTS = {
        maxCacheEntries: 2000,
        cacheTtlMs: 600000,
        enableGenericFallback: true,
        enableAdapterRouting: true
    };

    const PLATFORM_DEFINITIONS = {
        facebook: {
            domains: [
                "facebook.com",
                "fb.watch",
                "fbcdn.net",
                "fbsbx.com"
            ],
            adapterName: "facebook"
        },

        instagram: {
            domains: [
                "instagram.com",
                "cdninstagram.com"
            ],
            adapterName: "instagram"
        },

        tiktok: {
            domains: [
                "tiktok.com",
                "tiktokcdn.com",
                "tiktokv.com",
                "byteoversea.com",
                "ibytedtos.com"
            ],
            adapterName: "tiktok"
        },

        vimeo: {
            domains: [
                "vimeo.com",
                "vimeocdn.com",
                "akamaized.net"
            ],
            adapterName: "vimeo",
            ambiguousDomains: ["akamaized.net"]
        },

        x: {
            domains: [
                "x.com",
                "twitter.com",
                "twimg.com",
                "t.co"
            ],
            adapterName: "x"
        },

        reddit: {
            domains: [
                "reddit.com",
                "redd.it",
                "redditmedia.com",
                "redditstatic.com"
            ],
            adapterName: "reddit"
        }
    };

    const PLATFORM_ALIASES = {
        twitter: "x",
        fb: "facebook",
        insta: "instagram"
    };

    function asString(value) {
        return typeof value === "string" ? value.trim() : "";
    }

    function safeUrl(value, baseUrl) {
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

    function hostnameMatches(hostname, domain) {
        hostname = hostname.toLowerCase();
        domain = domain.toLowerCase();

        return hostname === domain ||
            hostname.endsWith("." + domain);
    }

    function normalizePlatform(value) {
        const platform = asString(value).toLowerCase();

        if (!platform) return null;

        return PLATFORM_ALIASES[platform] || platform;
    }

    function createPlatformDetector(options) {
        options = options || {};

        const config = Object.assign({}, DEFAULTS, options);

        const definitions = Object.assign(
            {},
            PLATFORM_DEFINITIONS,
            options.platformDefinitions || {}
        );

        const adapters = new Map();
        const cache = new Map();
        const listeners = new Set();

        let destroyed = false;

        const stats = {
            inspected: 0,
            identified: 0,
            unknown: 0,
            adapterRouted: 0,
            adapterMissing: 0,
            adapterErrors: 0,
            cacheHits: 0
        };

        function emit(eventName, payload) {
            listeners.forEach(function (listener) {
                try {
                    listener(eventName, payload);
                } catch (_) {
                    // Listener errors must not interrupt detection.
                }
            });

            if (typeof config.onEvent === "function") {
                try {
                    config.onEvent(eventName, payload);
                } catch (_) {
                    // Consumer errors are isolated.
                }
            }
        }

        function pruneCache() {
            const currentTime = Date.now();

            cache.forEach(function (entry, key) {
                if (
                    !entry ||
                    currentTime - entry.timestamp > config.cacheTtlMs
                ) {
                    cache.delete(key);
                }
            });

            while (cache.size > config.maxCacheEntries) {
                const firstKey = cache.keys().next().value;
                cache.delete(firstKey);
            }
        }

        function getCandidateUrls(record, context) {
            const urls = [];

            if (record && record.url) {
                urls.push({
                    value: record.url,
                    source: "media-url"
                });
            }

            if (record && record.pageUrl) {
                urls.push({
                    value: record.pageUrl,
                    source: "page-url"
                });
            }

            if (record && record.documentUrl) {
                urls.push({
                    value: record.documentUrl,
                    source: "document-url"
                });
            }

            if (context && context.pageUrl) {
                urls.push({
                    value: context.pageUrl,
                    source: "context-page-url"
                });
            }

            if (context && context.documentUrl) {
                urls.push({
                    value: context.documentUrl,
                    source: "context-document-url"
                });
            }

            return urls;
        }

        function matchHostname(hostname) {
            const matches = [];

            Object.keys(definitions).forEach(function (platform) {
                const definition = definitions[platform];

                if (!definition || !Array.isArray(definition.domains)) {
                    return;
                }

                for (
                    let i = 0;
                    i < definition.domains.length;
                    i++
                ) {
                    const domain = definition.domains[i];

                    if (!hostnameMatches(hostname, domain)) {
                        continue;
                    }

                    const ambiguous = Array.isArray(
                        definition.ambiguousDomains
                    ) && definition.ambiguousDomains.some(
                        function (item) {
                            return item.toLowerCase() ===
                                domain.toLowerCase();
                        }
                    );

                    if (ambiguous) continue;

                    matches.push({
                        platform: platform,
                        matchedDomain: domain
                    });

                    break;
                }
            });

            return matches;
        }

        function inspectHost(value, baseUrl) {
            const url = safeUrl(value, baseUrl);

            if (!url) return null;

            const matches = matchHostname(url.hostname);

            if (!matches.length) return null;

            return {
                platform: matches[0].platform,
                hostname: url.hostname,
                matchedDomain: matches[0].matchedDomain,
                url: url.href
            };
        }

        function getExplicitPlatform(record, context) {
            const candidates = [
                record && record.platform,
                record && record.sourcePlatform,
                context && context.platform
            ];

            for (let i = 0; i < candidates.length; i++) {
                const platform = normalizePlatform(candidates[i]);

                if (
                    platform &&
                    (
                        definitions[platform] ||
                        platform === "generic"
                    )
                ) {
                    return platform;
                }
            }

            return null;
        }

        function identify(record, context) {
            record = record || {};
            context = context || {};

            const explicit = getExplicitPlatform(record, context);

            if (explicit) {
                return {
                    platform: explicit,
                    confidence: "explicit",
                    matchedBy: "provided-metadata",
                    hostname: null,
                    matchedDomain: null
                };
            }

            const urls = getCandidateUrls(record, context);

            // Prefer the page/document origin over a CDN media URL.
            const orderedSources = [
                "page-url",
                "document-url",
                "context-page-url",
                "context-document-url",
                "media-url"
            ];

            for (let i = 0; i < orderedSources.length; i++) {
                const source = orderedSources[i];

                const candidate = urls.find(function (item) {
                    return item.source === source;
                });

                if (!candidate) continue;

                const match = inspectHost(
                    candidate.value,
                    context.baseUrl
                );

                if (match) {
                    return {
                        platform: match.platform,
                        confidence: source === "media-url"
                            ? "host-match"
                            : "page-origin-match",
                        matchedBy: source,
                        hostname: match.hostname,
                        matchedDomain: match.matchedDomain
                    };
                }
            }

            return {
                platform: config.enableGenericFallback
                    ? "generic"
                    : "unknown",
                confidence: "fallback",
                matchedBy: null,
                hostname: null,
                matchedDomain: null
            };
        }

        function getCacheKey(record, context) {
            return [
                record && record.tabId != null
                    ? record.tabId
                    : "?",
                record && record.frameId != null
                    ? record.frameId
                    : "?",
                record && record.url
                    ? record.url
                    : "",
                record && record.pageUrl
                    ? record.pageUrl
                    : "",
                record && record.platform
                    ? record.platform
                    : "",
                context && context.platform
                    ? context.platform
                    : ""
            ].join("|");
        }

        function registerAdapter(platform, adapter) {
            if (destroyed) {
                throw new Error("Platform detector has been destroyed.");
            }

            platform = normalizePlatform(platform);

            if (!platform) {
                throw new Error("A valid platform name is required.");
            }

            if (!adapter || typeof adapter !== "object") {
                throw new Error("Adapter must be an object.");
            }

            adapters.set(platform, adapter);

            emit("adapter-registered", {
                platform: platform
            });

            return true;
        }

        function unregisterAdapter(platform) {
            platform = normalizePlatform(platform);

            if (!platform) return false;

            const removed = adapters.delete(platform);

            if (removed) {
                emit("adapter-unregistered", {
                    platform: platform
                });
            }

            return removed;
        }

        function getAdapter(platform) {
            platform = normalizePlatform(platform);

            return platform
                ? adapters.get(platform) || null
                : null;
        }

        function route(record, identification, context) {
            const platform = identification.platform;

            if (
                !config.enableAdapterRouting ||
                platform === "unknown"
            ) {
                return {
                    routed: false,
                    reason: "adapter-routing-not-applicable",
                    platform: platform
                };
            }

            const adapter = getAdapter(platform);

            if (!adapter) {
                stats.adapterMissing++;

                emit("adapter-unavailable", {
                    platform: platform,
                    record: record
                });

                return {
                    routed: false,
                    reason: "adapter-not-registered",
                    platform: platform
                };
            }

            const adapterContext = {
                platform: platform,
                identification: identification,
                tabId: record.tabId == null ? null : record.tabId,
                frameId: record.frameId == null ? null : record.frameId,
                pageUrl: record.pageUrl || context && context.pageUrl || null,
                documentUrl: record.documentUrl || context && context.documentUrl || null,
                url: record.url || null,
                source: record.source || null
            };

            try {
                let result;

                if (typeof adapter.detectMedia === "function") {
                    result = adapter.detectMedia(record, adapterContext);
                } else if (typeof adapter.detect === "function") {
                    result = adapter.detect(record, adapterContext);
                } else if (typeof adapter.inspect === "function") {
                    result = adapter.inspect(record, adapterContext);
                } else {
                    return {
                        routed: false,
                        reason: "unsupported-adapter-interface",
                        platform: platform
                    };
                }

                stats.adapterRouted++;

                emit("adapter-routed", {
                    platform: platform,
                    record: record,
                    result: result == null ? null : result
                });

                return {
                    routed: true,
                    platform: platform,
                    result: result == null ? null : result
                };

            } catch (error) {
                stats.adapterErrors++;

                emit("adapter-error", {
                    platform: platform,
                    error: String(error),
                    record: record
                });

                return {
                    routed: false,
                    reason: "adapter-execution-error",
                    platform: platform,
                    error: String(error)
                };
            }
        }

        function detect(record, context) {
            if (destroyed) {
                return {
                    success: false,
                    reason: "detector-destroyed"
                };
            }

            if (!record || typeof record !== "object") {
                return {
                    success: false,
                    reason: "invalid-record"
                };
            }

            context = context || {};

            stats.inspected++;

            const cacheKey = getCacheKey(record, context);
            const cached = cache.get(cacheKey);

            let identification;

            if (
                cached &&
                Date.now() - cached.timestamp < config.cacheTtlMs
            ) {
                stats.cacheHits++;

                identification = Object.assign({}, cached.identification);
            } else {
                identification = identify(record, context);

                cache.set(cacheKey, {
                    identification: identification,
                    timestamp: Date.now()
                });

                pruneCache();
            }

            const enrichedRecord = Object.assign({}, record, {
                platform: identification.platform,
                platformConfidence: identification.confidence,
                platformMatchedBy: identification.matchedBy
            });

            if (
                identification.platform === "unknown" ||
                identification.platform === "generic"
            ) {
                stats.unknown++;
            } else {
                stats.identified++;
            }

            emit("platform-detected", {
                platform: identification.platform,
                confidence: identification.confidence,
                matchedBy: identification.matchedBy,
                record: enrichedRecord
            });

            const routing = route(
                enrichedRecord,
                identification,
                context
            );

            return {
                success: true,
                platform: identification.platform,
                confidence: identification.confidence,
                matchedBy: identification.matchedBy,
                hostname: identification.hostname,
                matchedDomain: identification.matchedDomain,
                record: enrichedRecord,
                routing: routing
            };
        }

        function detectUrl(url, context) {
            context = context || {};

            return detect({
                url: asString(url),
                source: "platform-url-inspection",
                platform: context.platform || null,
                pageUrl: context.pageUrl || null,
                documentUrl: context.documentUrl || null,
                tabId: context.tabId,
                frameId: context.frameId
            }, context);
        }

        function addPlatformDefinition(platform, definition) {
            if (destroyed) return false;

            platform = normalizePlatform(platform);

            if (
                !platform ||
                !definition ||
                !Array.isArray(definition.domains) ||
                !definition.domains.length
            ) {
                return false;
            }

            const domains = definition.domains
                .map(function (domain) {
                    return asString(domain).toLowerCase();
                })
                .filter(function (domain) {
                    return !!domain &&
                        !domain.includes("/") &&
                        !domain.includes(":") &&
                        !domain.includes("*");
                });

            if (!domains.length) return false;

            definitions[platform] = {
                domains: domains,
                adapterName: definition.adapterName || platform,
                ambiguousDomains: Array.isArray(
                    definition.ambiguousDomains
                )
                    ? definition.ambiguousDomains.slice()
                    : []
            };

            cache.clear();

            emit("platform-definition-added", {
                platform: platform,
                domains: domains
            });

            return true;
        }

        function getSupportedPlatforms() {
            return Object.keys(definitions);
        }

        function getRegisteredAdapters() {
            return Array.from(adapters.keys());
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

        function clearCache() {
            cache.clear();
        }

        function clearTab(tabId) {
            const prefix = String(tabId) + "|";

            cache.forEach(function (_, key) {
                if (key.indexOf(prefix) === 0) {
                    cache.delete(key);
                }
            });
        }

        function getStats() {
            return {
                destroyed: destroyed,
                cacheEntries: cache.size,
                registeredAdapters: getRegisteredAdapters(),
                supportedPlatforms: getSupportedPlatforms(),
                counters: Object.assign({}, stats)
            };
        }

        function destroy() {
            if (destroyed) return;

            destroyed = true;

            cache.clear();
            adapters.clear();
            listeners.clear();
        }

        return {
            detect: detect,
            detectUrl: detectUrl,
            identify: identify,

            registerAdapter: registerAdapter,
            unregisterAdapter: unregisterAdapter,
            getAdapter: getAdapter,

            addPlatformDefinition: addPlatformDefinition,
            getSupportedPlatforms: getSupportedPlatforms,
            getRegisteredAdapters: getRegisteredAdapters,

            subscribe: subscribe,
            clearCache: clearCache,
            clearTab: clearTab,
            getStats: getStats,
            destroy: destroy
        };
    }

    return {
        createPlatformDetector: createPlatformDetector,
        normalizePlatform: normalizePlatform,
        hostnameMatches: hostnameMatches,
        getDefaultDefinitions: function () {
            return Object.assign({}, PLATFORM_DEFINITIONS);
        }
    };
});
