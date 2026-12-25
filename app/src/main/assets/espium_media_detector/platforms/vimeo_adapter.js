/**
 * ESPium Media Detector - Vimeo Platform Adapter
 */

(function (root, factory) {
    "use strict";

    const api = factory();

    if (typeof module === "object" && module.exports) {
        module.exports = api;
    }

    root.Espium = root.Espium || {};
    root.Espium.VimeoAdapter = api;

})(typeof globalThis !== "undefined" ? globalThis : this, function () {
    "use strict";

    const DEFAULT_CONFIG = {
        maxCandidates: 500,
        maxTraversalNodes: 5000,
        maxTraversalDepth: 12,
        maxUrlLength: 8192
    };

    const VIDEO_EXTENSIONS = new Set([
        "mp4", "m4v", "webm", "mov", "mkv", "3gp"
    ]);

    const AUDIO_EXTENSIONS = new Set([
        "mp3", "m4a", "aac", "ogg", "opus", "wav"
    ]);

    const MANIFEST_EXTENSIONS = new Set([
        "m3u8", "mpd"
    ]);

    function createVimeoAdapter(options) {
        const config = Object.assign({}, DEFAULT_CONFIG, options || {});

        function adapt(input, context) {
            const source = input || {};
            const ctx = context || {};

            if (!isVimeoContext(source, ctx)) {
                return [];
            }

            const rawCandidates = [];
            const seenObjects = new WeakSet();

            collectArray(source.networkCandidates, rawCandidates);
            collectArray(source.domCandidates, rawCandidates);
            collectArray(source.mediaCandidates, rawCandidates);
            collectArray(source.candidates, rawCandidates);

            const roots = [
                source.playerConfig,
                source.player_config,
                source.config,
                source.request,
                source.videoData,
                source.video_data,
                source.player,
                source.files,
                source.embeddedData,
                source
            ];

            const traversal = {
                visited: 0,
                candidates: rawCandidates,
                seen: seenObjects
            };

            for (const value of roots) {
                if (value && typeof value === "object") {
                    walkObject(value, traversal, 0);
                }
            }

            const results = [];
            const seen = new Set();

            for (const raw of rawCandidates) {
                if (results.length >= config.maxCandidates) {
                    break;
                }

                const normalized = normalizeCandidate(raw, ctx);

                if (!normalized) {
                    continue;
                }

                const identity = createIdentity(normalized);

                if (seen.has(identity)) {
                    continue;
                }

                seen.add(identity);
                results.push(normalized);
            }

            results.sort(compareCandidates);

            return results;
        }

        function walkObject(value, state, depth) {
            if (
                !value ||
                typeof value !== "object" ||
                depth > config.maxTraversalDepth ||
                state.visited >= config.maxTraversalNodes
            ) {
                return;
            }

            if (state.seen.has(value)) {
                return;
            }

            state.seen.add(value);
            state.visited++;

            if (Array.isArray(value)) {
                for (const item of value) {
                    walkObject(item, state, depth + 1);
                }
                return;
            }

            if (isProgressiveCollection(value)) {
                collectArray(value.progressive, state.candidates);
            }

            if (isHlsCollection(value)) {
                collectManifestSources(value.hls, state.candidates);
            }

            if (isDashCollection(value)) {
                collectManifestSources(value.dash, state.candidates);
            }

            if (isFileLike(value)) {
                state.candidates.push(value);
            }

            for (const key of Object.keys(value)) {
                if (state.visited >= config.maxTraversalNodes) {
                    break;
                }

                const child = value[key];

                if (child && typeof child === "object") {
                    walkObject(child, state, depth + 1);
                }
            }
        }

        function isProgressiveCollection(value) {
            return Array.isArray(value.progressive);
        }

        function isHlsCollection(value) {
            return Boolean(
                value.hls &&
                typeof value.hls === "object"
            );
        }

        function isDashCollection(value) {
            return Boolean(
                value.dash &&
                typeof value.dash === "object"
            );
        }

        function isFileLike(value) {
            if (!value || typeof value !== "object") {
                return false;
            }

            return Boolean(
                value.url ||
                value.link ||
                value.src ||
                value.playbackUrl ||
                value.playback_url
            );
        }

        function collectArray(value, output) {
            if (!Array.isArray(value)) {
                return;
            }

            for (const item of value) {
                if (item && typeof item === "object") {
                    output.push(item);
                }
            }
        }

        function collectManifestSources(value, output) {
            if (!value || typeof value !== "object") {
                return;
            }

            const candidates = [];

            if (typeof value.url === "string") {
                candidates.push(value.url);
            }

            if (typeof value.link === "string") {
                candidates.push(value.link);
            }

            if (Array.isArray(value.default_cdn)) {
                for (const item of value.default_cdn) {
                    if (item && typeof item === "object") {
                        candidates.push(item.url, item.link);
                    }
                }
            }

            if (value.cdns && typeof value.cdns === "object") {
                for (const cdn of Object.values(value.cdns)) {
                    if (cdn && typeof cdn === "object") {
                        candidates.push(cdn.url, cdn.link);
                    }
                }
            }

            for (const url of candidates) {
                if (typeof url === "string" && url.trim()) {
                    output.push({
                        url: url.trim(),
                        kind: "manifest",
                        metadataSource: "vimeo-manifest"
                    });
                }
            }
        }

        function normalizeCandidate(raw, context) {
            if (!raw || typeof raw !== "object") {
                return null;
            }

            const url = getCandidateUrl(raw);

            if (!isValidMediaUrl(url)) {
                return null;
            }

            const urlInfo = inspectUrl(url);

            const mime = normalizeMime(
                raw.mime ||
                raw.mimeType ||
                raw.contentType ||
                raw.type
            );

            const manifestType = getManifestType(
                urlInfo.extension,
                mime
            );

            const isManifest = manifestType !== null;

            const kind = isManifest
                ? "manifest"
                : determineKind(raw, mime, urlInfo);

            if (!kind) {
                return null;
            }

            const width = firstPositiveInteger([
                raw.width,
                raw.videoWidth,
                raw.displayWidth
            ]);

            const height = firstPositiveInteger([
                raw.height,
                raw.videoHeight,
                raw.displayHeight
            ]);

            const bitrate = firstPositiveNumber([
                raw.bitrate,
                raw.bitrateBps,
                raw.bitrate_bps,
                raw.avgBitrate,
                raw.averageBitrate
            ]);

            const sizeBytes = firstPositiveInteger([
                raw.sizeBytes,
                raw.contentLength,
                raw.fileSize,
                raw.size
            ]);

            const durationSeconds = firstPositiveNumber([
                raw.durationSeconds,
                raw.duration
            ]);

            const protection = getProtection(raw);

            return {
                source: "vimeo",
                platform: "vimeo",

                url: url,
                kind: kind,
                mime: mime,
                format: getFormat(raw, mime, urlInfo.extension),

                extension: urlInfo.extension,

                width: width,
                height: height,
                bitrate: bitrate,
                sizeBytes: sizeBytes,
                durationSeconds: durationSeconds,

                videoId: getVideoId(raw, context),

                thumbnailUrl: firstValidUrl([
                    raw.thumbnailUrl,
                    raw.thumbnail_url,
                    raw.thumbnail,
                    raw.picture
                ]),

                qualityLabel: getQualityLabel(
                    raw,
                    width,
                    height
                ),

                manifestType: manifestType,

                protection: protection,

                downloadable: !isManifest &&
                    protection !== "drm",

                audioOnly: kind === "audio",
                videoOnly: kind === "video",

                fps: firstPositiveNumber([
                    raw.fps,
                    raw.frameRate,
                    raw.frame_rate
                ]),

                codec: firstString([
                    raw.codec,
                    raw.codecs
                ]),

                metadataSource: firstString([
                    raw.metadataSource,
                    raw.sourceType,
                    raw.discoveryMethod
                ]) || "vimeo-adapter",

                availability: "detected"
            };
        }

        function getCandidateUrl(raw) {
            const values = [
                raw.url,
                raw.link,
                raw.src,
                raw.uri,
                raw.playbackUrl,
                raw.playback_url,
                raw.downloadUrl,
                raw.download_url
            ];

            for (const value of values) {
                if (
                    typeof value === "string" &&
                    value.trim()
                ) {
                    return value.trim();
                }
            }

            return null;
        }

        function determineKind(raw, mime, urlInfo) {
            const explicit = firstString([
                raw.kind,
                raw.mediaKind
            ]);

            if (
                explicit &&
                ["video", "audio"].includes(explicit.toLowerCase())
            ) {
                return explicit.toLowerCase();
            }

            if (mime && mime.startsWith("video/")) {
                return "video";
            }

            if (mime && mime.startsWith("audio/")) {
                return "audio";
            }

            if (
                urlInfo.extension &&
                VIDEO_EXTENSIONS.has(urlInfo.extension)
            ) {
                return "video";
            }

            if (
                urlInfo.extension &&
                AUDIO_EXTENSIONS.has(urlInfo.extension)
            ) {
                return "audio";
            }

            return null;
        }

        function isVimeoContext(source, context) {
            const explicit = firstString([
                source.platform,
                context.platform
            ]);

            if (explicit && explicit.toLowerCase() === "vimeo") {
                return true;
            }

            const urls = [
                source.pageUrl,
                source.documentUrl,
                context.pageUrl,
                context.documentUrl,
                context.originUrl,
                source.url
            ];

            return urls.some(isVimeoUrl);
        }

        function isVimeoUrl(value) {
            if (typeof value !== "string") {
                return false;
            }

            try {
                const host = new URL(value).hostname
                    .toLowerCase()
                    .replace(/^www\./, "");

                return host === "vimeo.com" ||
                    host.endsWith(".vimeo.com");
            } catch (_) {
                return false;
            }
        }

        function isValidMediaUrl(value) {
            if (
                typeof value !== "string" ||
                value.length > config.maxUrlLength
            ) {
                return false;
            }

            try {
                const parsed = new URL(value);

                return (
                    (parsed.protocol === "https:" ||
                     parsed.protocol === "http:") &&
                    !parsed.username &&
                    !parsed.password
                );
            } catch (_) {
                return false;
            }
        }

        function inspectUrl(value) {
            try {
                const parsed = new URL(value);
                const match = parsed.pathname
                    .toLowerCase()
                    .match(/\.([a-z0-9]+)$/);

                return {
                    hostname: parsed.hostname,
                    extension: match ? match[1] : null
                };
            } catch (_) {
                return {
                    hostname: null,
                    extension: null
                };
            }
        }

        function normalizeMime(value) {
            if (typeof value !== "string") {
                return null;
            }

            const mime = value
                .split(";")[0]
                .trim()
                .toLowerCase();

            return mime.includes("/") ? mime : null;
        }

        function getManifestType(extension, mime) {
            if (
                extension === "m3u8" ||
                mime === "application/vnd.apple.mpegurl" ||
                mime === "application/x-mpegurl"
            ) {
                return "hls";
            }

            if (
                extension === "mpd" ||
                mime === "application/dash+xml"
            ) {
                return "dash";
            }

            return null;
        }

        function getFormat(raw, mime, extension) {
            return firstString([
                raw.format,
                raw.formatName,
                raw.mimeType,
                mime,
                extension ? extension.toUpperCase() : null
            ]);
        }

        function getQualityLabel(raw, width, height) {
            const explicit = firstString([
                raw.qualityLabel,
                raw.quality_label,
                raw.quality,
                raw.publicName
            ]);

            if (explicit) {
                return explicit;
            }

            if (height) {
                return height + "p";
            }

            if (width) {
                return width + "w";
            }

            return null;
        }

        function getVideoId(raw, context) {
            const explicit = firstString([
                raw.videoId,
                raw.video_id,
                raw.clipId,
                raw.clip_id,
                raw.id,
                context.videoId
            ]);

            if (explicit) {
                return explicit;
            }

            const urls = [
                context.pageUrl,
                context.documentUrl
            ];

            for (const value of urls) {
                if (typeof value !== "string") {
                    continue;
                }

                try {
                    const parsed = new URL(value);
                    const match = parsed.pathname.match(
                        /\/(?:video\/)?(\d+)(?:\/|$)/
                    );

                    if (match) {
                        return match[1];
                    }
                } catch (_) {
                    // Ignore invalid URLs.
                }
            }

            return null;
        }

        function getProtection(raw) {
            if (
                raw.isDrm === true ||
                raw.drm === true ||
                raw.encrypted === true ||
                raw.protection === "drm" ||
                raw.protection === "protected"
            ) {
                return "drm";
            }

            if (raw.protection === "unknown") {
                return "unknown";
            }

            return "none";
        }

        function firstString(values) {
            for (const value of values) {
                if (
                    typeof value === "string" &&
                    value.trim()
                ) {
                    return value.trim();
                }

                if (
                    typeof value === "number" &&
                    Number.isFinite(value)
                ) {
                    return String(value);
                }
            }

            return null;
        }

        function firstPositiveInteger(values) {
            for (const value of values) {
                const number = Number(value);

                if (
                    Number.isSafeInteger(number) &&
                    number > 0
                ) {
                    return number;
                }
            }

            return null;
        }

        function firstPositiveNumber(values) {
            for (const value of values) {
                const number = Number(value);

                if (Number.isFinite(number) && number > 0) {
                    return number;
                }
            }

            return null;
        }

        function firstValidUrl(values) {
            for (const value of values) {
                if (
                    typeof value === "string" &&
                    isValidMediaUrl(value)
                ) {
                    return value;
                }
            }

            return null;
        }

        function createIdentity(item) {
            return [
                item.url,
                item.kind,
                item.mime || "",
                item.width || "",
                item.height || ""
            ].join("|");
        }

        function compareCandidates(a, b) {
            if ((a.height || 0) !== (b.height || 0)) {
                return (b.height || 0) - (a.height || 0);
            }

            if ((a.bitrate || 0) !== (b.bitrate || 0)) {
                return (b.bitrate || 0) - (a.bitrate || 0);
            }

            return (b.sizeBytes || 0) - (a.sizeBytes || 0);
        }

        return {
            adapt: adapt,
            normalizeCandidate: normalizeCandidate,
            isVimeoContext: isVimeoContext,
            isValidMediaUrl: isValidMediaUrl
        };
    }

    return {
        createVimeoAdapter: createVimeoAdapter
    };
});
