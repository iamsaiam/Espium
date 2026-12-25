/*
 * ====================================================================================
 * CRITICAL X (TWITTER) PLATFORM ADAPTER - DO NOT MODIFY WITHOUT EXPLICIT USER PERMISSION
 * ====================================================================================
 * Normalizes X/Twitter video streams, multi-bitrate variants, and metadata/thumbnails.
 * ====================================================================================
 */

(function (root, factory) {
    "use strict";

    const api = factory();

    if (typeof module === "object" && module.exports) {
        module.exports = api;
    }

    root.Espium = root.Espium || {};
    root.Espium.XAdapter = api;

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

    function createXAdapter(options) {
        const config = Object.assign({}, DEFAULT_CONFIG, options || {});

        function adapt(input, context) {
            const source = input || {};
            const ctx = context || {};

            if (!isXContext(source, ctx)) {
                return [];
            }

            const rawCandidates = [];
            const seenObjects = new WeakSet();

            collectArray(source.networkCandidates, rawCandidates);
            collectArray(source.domCandidates, rawCandidates);
            collectArray(source.mediaCandidates, rawCandidates);
            collectArray(source.candidates, rawCandidates);

            const roots = [
                source.tweet,
                source.tweetResult,
                source.tweet_result,
                source.result,
                source.data,
                source.legacy,
                source.videoInfo,
                source.video_info,
                source.extendedEntities,
                source.extended_entities,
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

                    if (state.visited >= config.maxTraversalNodes) {
                        break;
                    }
                }

                return;
            }

            collectVideoInfo(value, state.candidates);

            if (isDirectMediaObject(value)) {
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

        function collectVideoInfo(value, output) {
            const videoInfo = value.video_info ||
                value.videoInfo;

            if (!videoInfo || typeof videoInfo !== "object") {
                return;
            }

            if (Array.isArray(videoInfo.variants)) {
                for (const variant of videoInfo.variants) {
                    if (variant && typeof variant === "object") {
                        output.push({
                            ...variant,
                            metadataSource: "x-video-info-variant",
                            parentMetadata: videoInfo
                        });
                    }
                }
            }
        }

        function isDirectMediaObject(value) {
            return Boolean(
                value.url ||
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

        function normalizeCandidate(raw, context) {
            if (!raw || typeof raw !== "object") {
                return null;
            }

            const parent = raw.parentMetadata || {};
            const url = getCandidateUrl(raw);

            if (!isValidMediaUrl(url)) {
                return null;
            }

            const urlInfo = inspectUrl(url);

            const mime = normalizeMime(
                raw.mime ||
                raw.mimeType ||
                raw.contentType ||
                raw.content_type ||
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
                raw.displayWidth,
                parent.width
            ]);

            const height = firstPositiveInteger([
                raw.height,
                raw.videoHeight,
                raw.displayHeight,
                parent.height
            ]);

            const bitrate = firstPositiveNumber([
                raw.bitrate,
                raw.bitrateBps,
                raw.bitrate_bps,
                raw.averageBitrate,
                raw.average_bitrate,
                parent.bitrate
            ]);

            const sizeBytes = firstPositiveInteger([
                raw.sizeBytes,
                raw.contentLength,
                raw.fileSize,
                raw.size
            ]);

            const durationSeconds = firstPositiveNumber([
                raw.durationSeconds,
                raw.duration_seconds,
                parent.durationSeconds
            ]);

            const protection = getProtection(raw, parent);
            const openGraph = (context && (context.openGraph || context.meta)) || (raw && (raw.openGraph || raw.meta)) || {};
            const fallbackThumbnail = firstValidUrl([
                openGraph["og:image:secure_url"],
                openGraph["og:image"],
                openGraph["twitter:image"],
                context && context.thumbnailUrl
            ]);

            return {
                source: "x",
                platform: "x",

                url: url,
                kind: kind,
                mime: mime,

                format: getFormat(
                    raw,
                    mime,
                    urlInfo.extension
                ),

                extension: urlInfo.extension,

                width: width,
                height: height,
                bitrate: bitrate,
                sizeBytes: sizeBytes,
                durationSeconds: durationSeconds,

                videoId: getTweetId(raw, parent, context),

                thumbnailUrl: firstValidUrl([
                    raw.thumbnailUrl,
                    raw.thumbnail_url,
                    raw.thumbnail,
                    raw.poster,
                    parent.thumbnailUrl,
                    fallbackThumbnail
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

                codec: firstString([
                    raw.codec,
                    raw.codecs
                ]),

                metadataSource: firstString([
                    raw.metadataSource,
                    raw.sourceType,
                    raw.discoveryMethod
                ]) || "x-adapter",

                availability: "detected"
            };
        }

        function getCandidateUrl(raw) {
            const values = [
                raw.url,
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

            if (
                urlInfo.extension &&
                MANIFEST_EXTENSIONS.has(urlInfo.extension)
            ) {
                return "video";
            }

            return null;
        }

        function isXContext(source, context) {
            const explicit = firstString([
                source.platform,
                context.platform
            ]);

            if (
                explicit &&
                ["x", "twitter"].includes(explicit.toLowerCase())
            ) {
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

            return urls.some(isXUrl);
        }

        function isXUrl(value) {
            if (typeof value !== "string") {
                return false;
            }

            try {
                const host = new URL(value).hostname
                    .toLowerCase()
                    .replace(/^www\./, "");

                return host === "x.com" ||
                    host.endsWith(".x.com") ||
                    host === "twitter.com" ||
                    host.endsWith(".twitter.com");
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
                raw.quality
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

        function getTweetId(raw, parent, context) {
            const explicit = firstString([
                raw.tweetId,
                raw.tweet_id,
                raw.videoId,
                raw.video_id,
                raw.id,
                parent.tweetId,
                parent.id,
                context.tweetId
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
                        /\/status\/(\d+)/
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

        function getProtection(raw, parent) {
            if (
                raw.isDrm === true ||
                raw.drm === true ||
                raw.encrypted === true ||
                raw.protection === "drm" ||
                raw.protection === "protected" ||
                parent.isDrm === true ||
                parent.drm === true
            ) {
                return "drm";
            }

            if (
                raw.protection === "unknown" ||
                parent.protection === "unknown"
            ) {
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

                if (
                    Number.isFinite(number) &&
                    number > 0
                ) {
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
            isXContext: isXContext,
            isValidMediaUrl: isValidMediaUrl
        };
    }

    return {
        createXAdapter: createXAdapter
    };
});
