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
    root.Espium.DomMediaDetector = api;

})(typeof globalThis !== "undefined" ? globalThis : this, function () {
    "use strict";

    const DEFAULTS = {
        scanIntervalMs: 0,
        maxCandidates: 1500,
        includeDataAttributes: true,
        scanPerformanceEntries: true,
        observeMutations: true,
        observeShadowRoots: true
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
        flac: "audio"
    };

    const MANIFEST_MIMES = new Set([
        "application/vnd.apple.mpegurl",
        "application/x-mpegurl",
        "application/dash+xml",
        "audio/mpegurl",
        "audio/x-mpegurl"
    ]);

    function asString(value) {
        return typeof value === "string" ? value.trim() : "";
    }

    function isFinitePositive(value) {
        return typeof value === "number" &&
            Number.isFinite(value) &&
            value > 0;
    }

    function safeNumber(value) {
        const number = Number(value);

        return Number.isFinite(number) && number > 0
            ? number
            : null;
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

    function classify(url, mime, tagName) {
        const normalizedMime = normalizeMime(mime);

        if (MANIFEST_MIMES.has(normalizedMime)) {
            return "manifest";
        }

        if (normalizedMime.indexOf("video/") === 0) {
            return "video";
        }

        if (normalizedMime.indexOf("audio/") === 0) {
            return "audio";
        }

        const extension = getExtension(url);

        if (MEDIA_EXTENSIONS[extension]) {
            return MEDIA_EXTENSIONS[extension];
        }

        if (tagName === "VIDEO") return "video";
        if (tagName === "AUDIO") return "audio";

        return null;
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

    function createDomMediaDetector(options) {
        options = options || {};

        const config = Object.assign({}, DEFAULTS, options);

        const documentRef = options.document ||
            (typeof document !== "undefined" ? document : null);

        const windowRef = options.window ||
            (typeof window !== "undefined" ? window : null);

        const candidates = new Map();
        const listeners = new Set();
        const encryptedElements = new WeakSet();
        const observedElements = new WeakSet();
        const observedRoots = new WeakSet();

        let observer = null;
        let started = false;
        let destroyed = false;
        let scannedElements = 0;
        let emittedCandidates = 0;
        let ignoredCandidates = 0;

        function emit(eventName, payload) {
            listeners.forEach(function (listener) {
                try {
                    listener(eventName, payload);
                } catch (_) {
                    // A consumer callback must not break detection.
                }
            });

            if (typeof config.onEvent === "function") {
                try {
                    config.onEvent(eventName, payload);
                } catch (_) {
                    // Ignore consumer callback errors.
                }
            }
        }

        function getBaseUrl(element) {
            if (element && element.baseURI) {
                return element.baseURI;
            }

            return documentRef && documentRef.baseURI
                ? documentRef.baseURI
                : windowRef && windowRef.location
                    ? windowRef.location.href
                    : undefined;
        }

        function getPageUrl() {
            try {
                return windowRef && windowRef.location
                    ? windowRef.location.href
                    : null;
            } catch (_) {
                return null;
            }
        }

        function getElementMime(element) {
            if (!element) return null;

            return normalizeMime(
                element.getAttribute("type") ||
                element.type ||
                ""
            ) || null;
        }

        function getElementDuration(element) {
            if (!element) return null;

            const duration = Number(element.duration);

            return Number.isFinite(duration) &&
                duration > 0 &&
                duration !== Infinity
                ? duration
                : null;
        }

        function getProtection(element) {
            if (!element) return null;

            if (encryptedElements.has(element)) {
                return "encrypted-media-detected";
            }

            try {
                if (element.mediaKeys) {
                    return "encrypted-media-detected";
                }
            } catch (_) {
                // Some browser implementations restrict mediaKeys access.
            }

            return null;
        }

        function getCandidateKey(candidate) {
            return [
                candidate.url,
                candidate.kind,
                candidate.mime || "",
                candidate.tagName || ""
            ].join("|");
        }

        function createCandidate(rawUrl, context) {
            if (destroyed || !rawUrl) return null;

            const url = parseUrl(rawUrl, context.baseUrl);

            if (!url) {
                ignoredCandidates++;
                return null;
            }

            const mime = normalizeMime(context.mime || "");
            const kind = classify(url, mime, context.tagName);

            if (!kind) {
                ignoredCandidates++;
                return null;
            }

            const extension = getExtension(url);

            const width = safeNumber(context.width);
            const height = safeNumber(context.height);
            const durationSeconds = safeNumber(context.durationSeconds);

            const candidate = {
                url: url.href,
                kind: kind,
                mime: mime || null,
                format: extension
                    ? extension.toUpperCase()
                    : mime
                        ? mime.split("/")[1].toUpperCase()
                        : null,

                source: "dom",
                platform: getPlatform(url),

                pageUrl: getPageUrl(),
                tagName: context.tagName || null,
                elementId: context.elementId || null,

                width: width,
                height: height,
                durationSeconds: durationSeconds,

                sizeBytes: null,
                bitrate: null,
                frameRate: null,
                thumbnailUrl: null,

                protection: context.protection || null,
                availability: "unknown",

                isManifest: kind === "manifest",
                isLive: context.isLive === true,

                capturedAt: Date.now()
            };

            return candidate;
        }

        function publish(rawUrl, context) {
            const candidate = createCandidate(rawUrl, context || {});

            if (!candidate) return null;

            const key = getCandidateKey(candidate);

            if (candidates.has(key)) {
                return null;
            }

            candidates.set(key, {
                candidate: candidate,
                timestamp: Date.now()
            });

            while (candidates.size > config.maxCandidates) {
                const firstKey = candidates.keys().next().value;
                candidates.delete(firstKey);
            }

            emittedCandidates++;

            if (typeof config.onMedia === "function") {
                try {
                    config.onMedia(candidate);
                } catch (_) {
                    // Do not interrupt DOM scanning.
                }
            }

            emit("media", candidate);

            return candidate;
        }

        function getMediaElementUrls(element) {
            const results = [];

            if (!element) return results;

            const tagName = element.tagName;

            if (tagName === "VIDEO" || tagName === "AUDIO") {
                const currentSrc = asString(element.currentSrc);
                const src = asString(element.getAttribute("src"));

                if (currentSrc) {
                    results.push({
                        url: currentSrc,
                        mime: element.getAttribute("type") || "",
                        tagName: tagName,
                        width: element.videoWidth,
                        height: element.videoHeight,
                        durationSeconds: getElementDuration(element),
                        protection: getProtection(element),
                        isLive: element.duration === Infinity
                    });
                }

                if (src && src !== currentSrc) {
                    results.push({
                        url: src,
                        mime: element.getAttribute("type") || "",
                        tagName: tagName,
                        width: element.videoWidth,
                        height: element.videoHeight,
                        durationSeconds: getElementDuration(element),
                        protection: getProtection(element),
                        isLive: element.duration === Infinity
                    });
                }
            }

            if (tagName === "SOURCE") {
                const src = asString(element.getAttribute("src"));

                if (src) {
                    const parent = element.parentElement;
                    const parentTag = parent && parent.tagName;

                    results.push({
                        url: src,
                        mime: element.getAttribute("type") || "",
                        tagName: parentTag === "VIDEO" ||
                            parentTag === "AUDIO"
                            ? parentTag
                            : null,
                        width: parent && parent.videoWidth,
                        height: parent && parent.videoHeight,
                        durationSeconds: parent
                            ? getElementDuration(parent)
                            : null,
                        protection: parent
                            ? getProtection(parent)
                            : null
                    });
                }
            }

            if (config.includeDataAttributes) {
                const attributes = [
                    "data-src",
                    "data-video-src",
                    "data-audio-src",
                    "data-stream-url"
                ];

                for (let i = 0; i < attributes.length; i++) {
                    const value = asString(
                        element.getAttribute(attributes[i])
                    );

                    if (value) {
                        results.push({
                            url: value,
                            mime: element.getAttribute("type") || "",
                            tagName: tagName === "VIDEO" ||
                                tagName === "AUDIO"
                                ? tagName
                                : null,
                            width: element.videoWidth,
                            height: element.videoHeight,
                            durationSeconds: getElementDuration(element),
                            protection: getProtection(element)
                        });
                    }
                }
            }

            return results;
        }

        function processElement(element) {
            if (
                destroyed ||
                !element ||
                element.nodeType !== 1
            ) {
                return 0;
            }

            scannedElements++;

            const entries = getMediaElementUrls(element);
            let count = 0;

            for (let i = 0; i < entries.length; i++) {
                const entry = entries[i];

                const result = publish(entry.url, {
                    baseUrl: getBaseUrl(element),
                    mime: entry.mime,
                    tagName: entry.tagName,
                    width: entry.width,
                    height: entry.height,
                    durationSeconds: entry.durationSeconds,
                    protection: entry.protection,
                    isLive: entry.isLive
                });

                if (result) count++;
            }

            if (
                element.tagName === "VIDEO" ||
                element.tagName === "AUDIO"
            ) {
                observeMediaEvents(element);
            }

            if (config.observeShadowRoots && element.shadowRoot) {
                observeRoot(element.shadowRoot);
            }

            return count;
        }

        function observeMediaEvents(element) {
            if (observedElements.has(element)) return;

            observedElements.add(element);

            element.addEventListener("loadedmetadata", function () {
                processElement(element);
            });

            element.addEventListener("loadstart", function () {
                processElement(element);
            });

            element.addEventListener("encrypted", function () {
                encryptedElements.add(element);

                emit("encrypted-media-detected", {
                    tagName: element.tagName,
                    currentSrc: asString(element.currentSrc) || null
                });

                processElement(element);
            });
        }

        function scanPerformanceEntries() {
            if (
                !config.scanPerformanceEntries ||
                !windowRef ||
                !windowRef.performance ||
                typeof windowRef.performance.getEntriesByType !== "function"
            ) {
                return 0;
            }

            let entries = [];

            try {
                entries = windowRef.performance.getEntriesByType("resource");
            } catch (_) {
                return 0;
            }

            let count = 0;

            for (let i = 0; i < entries.length; i++) {
                const entry = entries[i];

                if (!entry || !entry.name) continue;

                const url = parseUrl(
                    entry.name,
                    getPageUrl()
                );

                if (!url) continue;

                const extension = getExtension(url);

                if (!MEDIA_EXTENSIONS[extension]) continue;

                const result = publish(entry.name, {
                    baseUrl: getPageUrl(),
                    mime: "",
                    tagName: null
                });

                if (result) count++;
            }

            return count;
        }

        function scanRoot(rootNode) {
            if (!rootNode || typeof rootNode.querySelectorAll !== "function") {
                return 0;
            }

            let count = 0;

            const elements = rootNode.querySelectorAll(
                "video, audio, source"
            );

            for (let i = 0; i < elements.length; i++) {
                count += processElement(elements[i]);
            }

            return count;
        }

        function scan() {
            if (
                destroyed ||
                !documentRef ||
                !documentRef.documentElement
            ) {
                return 0;
            }

            let count = scanRoot(documentRef);

            count += scanPerformanceEntries();

            emit("scan-complete", {
                found: count,
                scannedElements: scannedElements
            });

            return count;
        }

        function observeRoot(rootNode) {
            if (
                !config.observeMutations ||
                !rootNode ||
                observedRoots.has(rootNode) ||
                typeof MutationObserver === "undefined"
            ) {
                return;
            }

            observedRoots.add(rootNode);

            if (!observer) {
                observer = new MutationObserver(function (mutations) {
                    for (let i = 0; i < mutations.length; i++) {
                        const mutation = mutations[i];

                        if (mutation.type === "childList") {
                            for (
                                let j = 0;
                                j < mutation.addedNodes.length;
                                j++
                            ) {
                                const node = mutation.addedNodes[j];

                                if (node.nodeType !== 1) continue;

                                processElement(node);

                                if (
                                    typeof node.querySelectorAll === "function"
                                ) {
                                    scanRoot(node);
                                }
                            }
                        }

                        if (mutation.type === "attributes") {
                            processElement(mutation.target);
                        }
                    }
                });
            }

            try {
                observer.observe(rootNode, {
                    childList: true,
                    subtree: true,
                    attributes: true,
                    attributeFilter: [
                        "src",
                        "type",
                        "data-src",
                        "data-video-src",
                        "data-audio-src",
                        "data-stream-url"
                    ]
                });
            } catch (_) {
                emit("observer-error", {
                    message: "Unable to observe DOM root"
                });
            }
        }

        function start() {
            if (destroyed || started || !documentRef) {
                return false;
            }

            started = true;

            scan();

            if (config.observeMutations) {
                observeRoot(documentRef.documentElement);
            }

            if (config.scanIntervalMs > 0) {
                // The caller may supply its own scheduler if required.
                // No automatic timer is created here.
            }

            emit("started", {
                pageUrl: getPageUrl()
            });

            return true;
        }

        function stop() {
            if (!started) return false;

            started = false;

            if (observer) {
                observer.disconnect();
                observer = null;
            }

            emit("stopped", {});

            return true;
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

        function getCandidates() {
            return Array.from(candidates.values()).map(function (entry) {
                return Object.assign({}, entry.candidate);
            });
        }

        function clear() {
            candidates.clear();

            emit("cleared", {});
        }

        function getStats() {
            return {
                started: started,
                destroyed: destroyed,
                candidateCount: candidates.size,
                scannedElements: scannedElements,
                emittedCandidates: emittedCandidates,
                ignoredCandidates: ignoredCandidates
            };
        }

        function destroy() {
            if (destroyed) return;

            stop();

            destroyed = true;

            candidates.clear();
            listeners.clear();
        }

        return {
            start: start,
            stop: stop,
            scan: scan,
            scanRoot: scanRoot,
            processElement: processElement,
            subscribe: subscribe,
            getCandidates: getCandidates,
            getStats: getStats,
            clear: clear,
            destroy: destroy
        };
    }

    return {
        createDomMediaDetector: createDomMediaDetector,
        classify: classify,
        getPlatform: getPlatform
    };
});
