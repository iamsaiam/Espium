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
    root.Espium.DetectionCoordinator = api;

})(typeof globalThis !== "undefined" ? globalThis : this, function () {
    "use strict";

    const DEFAULTS = {
        autoCreateModules: true,
        autoStartDomDetector: true,
        maxProcessedRecords: 3000,
        processedRecordTtlMs: 900000,
        enableManifestDetection: true,
        enablePlatformRouting: true
    };

    function safeCallback(callback, args) {
        if (typeof callback !== "function") return;

        try {
            callback.apply(null, args);
        } catch (_) {
            // Consumer callbacks must not interrupt detection.
        }
    }

    function asString(value) {
        return typeof value === "string" ? value.trim() : "";
    }

    function validObject(value) {
        return !!value &&
            typeof value === "object" &&
            !Array.isArray(value);
    }

    function createDetectionCoordinator(options) {
        options = options || {};

        const config = Object.assign({}, DEFAULTS, options);

        const espium = options.Espium ||
            (typeof globalThis !== "undefined"
                ? globalThis.Espium
                : null) || {};

        const listeners = new Set();
        const processedRecords = new Map();
        const subscriptions = [];

        let registry = options.registry || null;
        let normalizer = options.normalizer || null;
        let validator = options.validator || null;
        let platformDetector = options.platformDetector || null;

        let networkCapture = options.networkCapture || null;
        let domDetector = options.domDetector || null;
        let manifestDetector = options.manifestDetector || null;

        let started = false;
        let destroyed = false;

        let ownedNetworkCapture = false;
        let ownedDomDetector = false;
        let ownedManifestDetector = false;

        const stats = {
            received: 0,
            accepted: 0,
            duplicates: 0,
            rejected: 0,
            normalized: 0,
            validationFailed: 0,
            registryErrors: 0,
            manifestCandidates: 0,
            platformCandidates: 0
        };

        function emit(eventName, payload) {
            listeners.forEach(function (listener) {
                safeCallback(listener, [eventName, payload]);
            });

            safeCallback(config.onEvent, [eventName, payload]);
        }

        function pruneProcessedRecords() {
            const currentTime = Date.now();

            processedRecords.forEach(function (entry, key) {
                if (
                    !entry ||
                    currentTime - entry.timestamp >
                        config.processedRecordTtlMs
                ) {
                    processedRecords.delete(key);
                }
            });

            while (
                processedRecords.size > config.maxProcessedRecords
            ) {
                const firstKey = processedRecords.keys().next().value;
                processedRecords.delete(firstKey);
            }
        }

        function getRecordIdentity(record) {
            const representation = [
                record.representationId,
                record.formatId,
                record.variantId,
                record.trackId,
                record.streamId,
                record.itag
            ].find(function (value) {
                return value !== null && value !== undefined &&
                    String(value).trim() !== "";
            });

            return [
                record.tabId == null ? "tab?" : record.tabId,
                record.frameId == null ? "frame?" : record.frameId,
                record.pageUrl || record.documentUrl || "page?",
                record.kind || "unknown",
                record.url || "",
                representation == null
                    ? (record.trackType || record.streamType || record.mimeType || record.mime || "")
                    : "representation:" + String(representation)
            ].join("|");
        }

        function getRecordFingerprint(record) {
            const fields = [
                "format", "mime", "mimeType", "container", "kind",
                "streamType", "trackType", "width", "height", "fps",
                "frameRate", "bitrate", "averageBitrate", "bandwidth",
                "videoCodec", "audioCodec", "codecString", "codecs",
                "hasVideo", "hasAudio", "sizeBytes", "durationSeconds",
                "sampleRate", "channels", "language", "itag",
                "representationId", "variantId", "trackId", "streamId",
                "formatId", "videoId", "title", "thumbnailUrl",
                "protection", "downloadable", "availability", "isLive",
                "audioGroupId", "videoGroupId", "pairingGroupId"
            ];

            return fields.map(function (field) {
                const value = record[field];
                return field + ":" + (
                    value === undefined || value === null
                        ? ""
                        : typeof value === "object"
                            ? JSON.stringify(value)
                            : String(value)
                );
            }).join("\u001f");
        }

        function isDuplicate(record) {
            const identity = getRecordIdentity(record);
            const previous = processedRecords.get(identity);
            const fingerprint = getRecordFingerprint(record);

            processedRecords.set(identity, {
                timestamp: Date.now(),
                fingerprint: fingerprint
            });

            pruneProcessedRecords();

            return !!previous && previous.fingerprint === fingerprint;
        }

        function normalizeCandidate(candidate, context) {
            if (!normalizer) {
                return candidate;
            }

            try {
                let result = null;

                if (typeof normalizer === "function") {
                    result = normalizer(candidate, context);
                } else if (
                    typeof normalizer.normalize === "function"
                ) {
                    result = normalizer.normalize(candidate, context);
                }

                if (validObject(result)) {
                    stats.normalized++;
                    return result;
                }

                return candidate;

            } catch (error) {
                emit("normalization-error", {
                    error: String(error),
                    candidate: candidate
                });

                return candidate;
            }
        }

        function validateCandidate(candidate, context) {
            if (!validator) {
                return {
                    valid: true,
                    record: candidate
                };
            }

            try {
                let result = null;

                if (typeof validator === "function") {
                    result = validator(candidate, context);
                } else if (
                    typeof validator.validateRecord === "function"
                ) {
                    result = validator.validateRecord(
                        candidate,
                        context
                    );
                }

                if (result === true) {
                    return {
                        valid: true,
                        record: candidate
                    };
                }

                if (result === false || result == null) {
                    return {
                        valid: false,
                        reason: "validation-rejected"
                    };
                }

                if (validObject(result)) {
                    if (result.valid === false) {
                        return {
                            valid: false,
                            reason: result.reason ||
                                "validation-rejected",
                            details: result
                        };
                    }

                    return {
                        valid: true,
                        record: result.record || candidate,
                        details: result
                    };
                }

                return {
                    valid: true,
                    record: candidate
                };

            } catch (error) {
                return {
                    valid: false,
                    reason: "validation-error",
                    error: String(error)
                };
            }
        }

        function registerCandidate(candidate, context) {
            if (!validObject(candidate) || destroyed) {
                stats.rejected++;
                return null;
            }

            if (!asString(candidate.url)) {
                stats.rejected++;

                emit("candidate-rejected", {
                    reason: "missing-media-url",
                    candidate: candidate
                });

                return null;
            }

            stats.received++;

            const normalized = normalizeCandidate(
                candidate,
                context || {}
            );

            if (!validObject(normalized)) {
                stats.rejected++;
                return null;
            }

            const validation = validateCandidate(
                normalized,
                context || {}
            );

            if (!validation.valid) {
                stats.rejected++;
                stats.validationFailed++;

                emit("candidate-rejected", {
                    reason: validation.reason,
                    details: validation.details || null,
                    candidate: normalized
                });

                return null;
            }

            const record = validation.record || normalized;

            if (!validObject(record) || !asString(record.url)) {
                stats.rejected++;
                return null;
            }

            let registeredRecord = record;

            if (registry) {
                try {
                    if (typeof registry.register === "function") {
                        const result = registry.register(record, {
                            source: record.source || "unknown",
                            tabId: record.tabId,
                            frameId: record.frameId,
                            platform: record.platform
                        });

                        if (result && result.accepted === false) {
                            stats.rejected++;
                            return null;
                        }

                        if (validObject(result)) {
                            registeredRecord = validObject(result.record)
                                ? result.record
                                : result;
                        }
                    } else if (
                        typeof registry.add === "function"
                    ) {
                        const result = registry.add(record);

                        if (validObject(result)) {
                            registeredRecord = result;
                        }
                    }
                } catch (error) {
                    stats.registryErrors++;

                    emit("registry-error", {
                        error: String(error),
                        candidate: record
                    });
                }
            }

            stats.accepted++;

            if (isDuplicate(registeredRecord)) {
                stats.duplicates++;
                return registeredRecord;
            }

            emit("media-detected", {
                record: registeredRecord,
                context: context || {}
            });

            if (
                config.enableManifestDetection &&
                manifestDetector &&
                typeof manifestDetector.ingest === "function"
            ) {
                try {
                    const manifest = manifestDetector.ingest(
                        registeredRecord
                    );

                    if (manifest) {
                        stats.manifestCandidates++;

                        emit("manifest-detected", manifest);
                    }
                } catch (error) {
                    emit("manifest-error", {
                        error: String(error),
                        candidate: registeredRecord
                    });
                }
            }

            routePlatform(registeredRecord, context || {});

            safeCallback(config.onMedia, [
                registeredRecord,
                context || {}
            ]);

            return registeredRecord;
        }

        function routePlatform(record, context) {
            if (
                !config.enablePlatformRouting ||
                !platformDetector ||
                (context && context.skipPlatformRouting)
            ) {
                return;
            }

            if (typeof platformDetector.detect !== "function") {
                emit("platform-routing-unavailable", {
                    reason: "detector-interface-not-supported",
                    candidate: record
                });

                return;
            }

            try {
                const result = platformDetector.detect(record);

                stats.platformCandidates++;

                emit("platform-detection-request", {
                    candidate: record,
                    result: result || null
                });

            } catch (error) {
                emit("platform-detection-error", {
                    error: String(error),
                    candidate: record
                });
            }
        }

        function ingestNetworkEvent(event) {
            if (destroyed || !networkCapture) return null;

            if (typeof networkCapture.ingest !== "function") {
                emit("network-ingest-unavailable", {});
                return null;
            }

            try {
                return networkCapture.ingest(event);
            } catch (error) {
                emit("network-error", {
                    error: String(error)
                });

                return null;
            }
        }

        function ingestDomCandidate(candidate, context) {
            return registerCandidate(
                Object.assign({}, candidate, {
                    source: candidate.source || "dom"
                }),
                context || { source: "dom" }
            );
        }

        function ingestMedia(candidate, context) {
            return registerCandidate(candidate, context || {});
        }

        function ingestPlatformData(input, context) {
            if (destroyed || !platformDetector ||
                typeof platformDetector.detect !== "function" ||
                !validObject(input)) {
                return { success: false, reason: "platform-scan-unavailable", accepted: 0 };
            }

            context = context || {};
            const pageUrl = asString(
                input.pageUrl || input.documentUrl || context.pageUrl ||
                context.documentUrl || input.url
            );
            if (!pageUrl) {
                return { success: false, reason: "missing-page-url", accepted: 0 };
            }

            const structuredInput = Object.assign({}, input, {
                url: input.url || pageUrl,
                pageUrl: input.pageUrl || pageUrl,
                documentUrl: input.documentUrl || pageUrl
            });
            let detection;

            try {
                detection = platformDetector.detect(structuredInput, context);
            } catch (error) {
                emit("platform-scan-error", {
                    error: String(error),
                    pageUrl: pageUrl
                });
                return { success: false, reason: "platform-scan-error", accepted: 0 };
            }

            const routed = detection && detection.routing
                ? detection.routing.result
                : null;
            let candidates = [];

            if (Array.isArray(routed)) {
                candidates = routed;
            } else if (validObject(routed)) {
                ["formats", "manifests", "media", "candidates", "items"].forEach(function (key) {
                    if (Array.isArray(routed[key])) candidates = candidates.concat(routed[key]);
                });
            }

            let accepted = 0;
            const platform = detection && detection.platform || input.platform || "generic";

            candidates.forEach(function (candidate) {
                if (!validObject(candidate)) return;

                const kind = candidate.kind || "";
                const type = String(candidate.type || candidate.manifestType || "").toLowerCase();
                const format = String(candidate.format || "").toLowerCase();
                const manifestFormat = kind === "manifest" ||
                    type === "hls" || type === "dash" ||
                    format === "m3u8" || format === "mpd";

                const normalizedCandidate = Object.assign({}, candidate, {
                    platform: candidate.platform || platform,
                    source: candidate.source || "platform-player",
                    pageUrl: candidate.pageUrl || pageUrl,
                    documentUrl: candidate.documentUrl || pageUrl,
                    kind: manifestFormat ? "manifest" : candidate.kind,
                    format: type === "hls" || format === "m3u8"
                        ? "HLS"
                        : type === "dash" || format === "mpd"
                            ? "DASH"
                            : candidate.format
                });

                const registered = registerCandidate(normalizedCandidate, Object.assign({}, context, {
                    source: normalizedCandidate.source,
                    pageUrl: pageUrl,
                    skipPlatformRouting: true
                }));
                if (registered) accepted++;
            });

            const result = {
                success: true,
                platform: platform,
                accepted: accepted,
                candidateCount: candidates.length,
                reason: routed && routed.success === false ? routed.reason || null : null
            };
            emit("platform-scan-completed", result);
            return result;
        }

        function connectModule(module, moduleName) {
            if (
                !module ||
                typeof module.subscribe !== "function"
            ) {
                return false;
            }

            const unsubscribe = module.subscribe(
                function (eventName, payload) {
                    if (destroyed) return;

                    if (
                        moduleName === "network" &&
                        eventName === "media"
                    ) {
                        registerCandidate(payload, {
                            source: "network"
                        });
                    }

                    if (
                        moduleName === "dom" &&
                        eventName === "media"
                    ) {
                        registerCandidate(payload, {
                            source: "dom"
                        });
                    }

                    if (
                        moduleName === "manifest" &&
                        eventName === "manifest-detected"
                    ) {
                        emit("manifest-detected", payload);
                    }

                    if (
                        moduleName === "manifest" &&
                        eventName === "parser-result"
                    ) {
                        emit("manifest-parser-result", payload);
                    }

                    emit(moduleName + ":" + eventName, payload);
                }
            );

            if (typeof unsubscribe === "function") {
                subscriptions.push(unsubscribe);
            }

            return true;
        }

        function createModules() {
            if (!config.autoCreateModules) return;

            if (
                !networkCapture &&
                espium.NetworkCapture &&
                typeof espium.NetworkCapture.createNetworkCapture ===
                    "function"
            ) {
                networkCapture =
                    espium.NetworkCapture.createNetworkCapture();

                ownedNetworkCapture = true;
            }

            if (
                !domDetector &&
                espium.DomMediaDetector &&
                typeof espium.DomMediaDetector.createDomMediaDetector ===
                    "function"
            ) {
                domDetector =
                    espium.DomMediaDetector.createDomMediaDetector(
                        options.domOptions || {}
                    );

                ownedDomDetector = true;
            }

            if (
                !manifestDetector &&
                espium.ManifestDetector &&
                typeof espium.ManifestDetector.createManifestDetector ===
                    "function"
            ) {
                manifestDetector =
                    espium.ManifestDetector.createManifestDetector(
                        options.manifestOptions || {}
                    );

                ownedManifestDetector = true;
            }
        }

        function connectModules() {
            connectModule(networkCapture, "network");
            connectModule(domDetector, "dom");
            connectModule(manifestDetector, "manifest");

        }

        function start() {
            if (destroyed || started) return false;

            createModules();
            connectModules();

            started = true;

            if (
                config.autoStartDomDetector &&
                domDetector &&
                typeof domDetector.start === "function"
            ) {
                try {
                    domDetector.start();
                } catch (error) {
                    emit("dom-start-error", {
                        error: String(error)
                    });
                }
            }

            emit("started", {
                networkCaptureAvailable: !!networkCapture,
                domDetectorAvailable: !!domDetector,
                manifestDetectorAvailable: !!manifestDetector,
                registryAvailable: !!registry
            });

            return true;
        }

        function stop() {
            if (!started) return false;

            started = false;

            if (
                domDetector &&
                typeof domDetector.stop === "function"
            ) {
                try {
                    domDetector.stop();
                } catch (_) {
                    // Continue stopping other modules.
                }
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

        function setRegistry(value) {
            registry = value || null;
        }

        function setNormalizer(value) {
            normalizer = value || null;
        }

        function setValidator(value) {
            validator = value || null;
        }

        function setPlatformDetector(value) {
            platformDetector = value || null;
        }

        function setModules(modules) {
            if (started) {
                throw new Error(
                    "Stop coordinator before replacing modules."
                );
            }

            modules = modules || {};

            if (modules.networkCapture) {
                networkCapture = modules.networkCapture;
                ownedNetworkCapture = false;
            }

            if (modules.domDetector) {
                domDetector = modules.domDetector;
                ownedDomDetector = false;
            }

            if (modules.manifestDetector) {
                manifestDetector = modules.manifestDetector;
                ownedManifestDetector = false;
            }

            if (modules.registry) {
                registry = modules.registry;
            }

            if (modules.normalizer) {
                normalizer = modules.normalizer;
            }

            if (modules.validator) {
                validator = modules.validator;
            }

            if (modules.platformDetector) {
                platformDetector = modules.platformDetector;
            }
        }

        function clearTab(tabId) {
            if (
                networkCapture &&
                typeof networkCapture.clearTab === "function"
            ) {
                networkCapture.clearTab(tabId);
            }

            if (
                domDetector &&
                typeof domDetector.clear === "function"
            ) {
                // DOM candidates are page-scoped; clear local cache.
                domDetector.clear();
            }

            if (
                manifestDetector &&
                typeof manifestDetector.clearTab === "function"
            ) {
                manifestDetector.clearTab(tabId);
            }

            if (
                registry &&
                typeof registry.clearTab === "function"
            ) {
                registry.clearTab(tabId);
            }

            processedRecords.forEach(function (_, key) {
                if (key.indexOf(String(tabId) + "|") === 0) {
                    processedRecords.delete(key);
                }
            });

            emit("tab-cleared", { tabId: tabId });
        }

        function clearFrame(tabId, frameId) {
            if (
                networkCapture &&
                typeof networkCapture.clearFrame === "function"
            ) {
                networkCapture.clearFrame(tabId, frameId);
            }

            if (
                manifestDetector &&
                typeof manifestDetector.clearFrame === "function"
            ) {
                manifestDetector.clearFrame(tabId, frameId);
            }

            if (
                registry &&
                typeof registry.clearFrame === "function"
            ) {
                registry.clearFrame(tabId, frameId);
            }

            const prefix = [
                tabId,
                frameId
            ].join("|") + "|";

            processedRecords.forEach(function (_, key) {
                if (key.indexOf(prefix) === 0) {
                    processedRecords.delete(key);
                }
            });

            emit("frame-cleared", {
                tabId: tabId,
                frameId: frameId
            });
        }

        function getMedia(filters) {
            filters = filters || {};

            if (!registry) return [];

            try {
                let records = [];

                if (
                    filters.tabId != null &&
                    typeof registry.getByTab === "function"
                ) {
                    records = registry.getByTab(filters.tabId);
                } else if (
                    typeof registry.getAll === "function"
                ) {
                    records = registry.getAll();
                } else if (
                    typeof registry.getAllMedia === "function"
                ) {
                    records = registry.getAllMedia();
                }

                if (!Array.isArray(records)) return [];

                return records.filter(function (record) {
                    if (
                        filters.kind &&
                        record.kind !== filters.kind
                    ) return false;

                    if (
                        filters.platform &&
                        record.platform !== filters.platform
                    ) return false;

                    if (
                        filters.tabId != null &&
                        record.tabId !== filters.tabId
                    ) return false;

                    return true;
                });

            } catch (error) {
                emit("registry-read-error", {
                    error: String(error)
                });

                return [];
            }
        }

        function getStats() {
            return {
                started: started,
                destroyed: destroyed,
                modules: {
                    networkCapture: !!networkCapture,
                    domDetector: !!domDetector,
                    manifestDetector: !!manifestDetector,
                    registry: !!registry,
                    normalizer: !!normalizer,
                    validator: !!validator,
                    platformDetector: !!platformDetector
                },
                processedRecordCount: processedRecords.size,
                counters: Object.assign({}, stats)
            };
        }

        function destroy() {
            if (destroyed) return;

            stop();

            destroyed = true;

            for (let i = 0; i < subscriptions.length; i++) {
                safeCallback(subscriptions[i], []);
            }

            subscriptions.length = 0;

            if (ownedNetworkCapture && networkCapture &&
                typeof networkCapture.destroy === "function") {
                networkCapture.destroy();
            }

            if (ownedDomDetector && domDetector &&
                typeof domDetector.destroy === "function") {
                domDetector.destroy();
            }

            if (ownedManifestDetector && manifestDetector &&
                typeof manifestDetector.destroy === "function") {
                manifestDetector.destroy();
            }

            listeners.clear();
            processedRecords.clear();

            networkCapture = null;
            domDetector = null;
            manifestDetector = null;
            registry = null;
            normalizer = null;
            validator = null;
            platformDetector = null;
        }

        return {
            start: start,
            stop: stop,
            subscribe: subscribe,

            ingest: ingestMedia,
            ingestMedia: ingestMedia,
            ingestDomCandidate: ingestDomCandidate,
            ingestNetworkEvent: ingestNetworkEvent,
            ingestPlatformData: ingestPlatformData,

            registerCandidate: registerCandidate,

            setRegistry: setRegistry,
            setNormalizer: setNormalizer,
            setValidator: setValidator,
            setPlatformDetector: setPlatformDetector,
            setModules: setModules,

            getMedia: getMedia,
            getStats: getStats,

            clearTab: clearTab,
            clearFrame: clearFrame,

            destroy: destroy
        };
    }

    return {
        createDetectionCoordinator: createDetectionCoordinator
    };
});
