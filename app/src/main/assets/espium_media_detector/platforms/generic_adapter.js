/*
 * ====================================================================================
 * CRITICAL GENERIC WEBSITES PLATFORM ADAPTER - DO NOT MODIFY WITHOUT EXPLICIT USER PERMISSION
 * ====================================================================================
 * Normalizes direct video, audio, HLS (.m3u8), and DASH (.mpd) media streams
 * for Generic Websites, web pages, news sites, blogs, and general video streaming domains.
 * ====================================================================================
 */

(function (root, factory) {
    "use strict";

    const api = factory();

    if (typeof module === "object" && module.exports) {
        module.exports = api;
    }

    root.Espium = root.Espium || {};
    root.Espium.GenericAdapter = api;

})(typeof globalThis !== "undefined" ? globalThis : this, function () {
    "use strict";

    const DEFAULT_CONFIG = {
        maxCandidates: 1000,
        maxUrlLength: 8192,
        acceptUnknownMimeWithKnownExtension: true,
        allowHttp: true,
        allowBlob: false,
        allowData: false
    };

    const VIDEO_EXTENSIONS = new Set([
        "mp4",
        "m4v",
        "webm",
        "mov",
        "mkv",
        "3gp",
        "ogv",
        "avi",
        "ts",
        "m2ts"
    ]);

    const AUDIO_EXTENSIONS = new Set([
        "mp3",
        "m4a",
        "aac",
        "ogg",
        "oga",
        "opus",
        "wav",
        "flac",
        "weba"
    ]);

    const MANIFEST_EXTENSIONS = new Set([
        "m3u8",
        "mpd"
    ]);

    const IMAGE_EXTENSIONS = new Set([
        "jpg",
        "jpeg",
        "png",
        "gif",
        "webp",
        "svg",
        "avif",
        "bmp"
    ]);

    function createGenericAdapter(options) {
        const config = Object.assign({}, DEFAULT_CONFIG, options || {});

        function adapt(input, context) {
            const source = input || {};
            const ctx = context || {};

            const rawCandidates = [];

            collectArray(source.networkCandidates, rawCandidates);
            collectArray(source.domCandidates, rawCandidates);
            collectArray(source.mediaCandidates, rawCandidates);
            collectArray(source.candidates, rawCandidates);
            collectArray(source.performanceEntries, rawCandidates);

            collectDirectSource(source, rawCandidates);
            collectDirectSource(source.media, rawCandidates);
            collectDirectSource(source.video, rawCandidates);
            collectDirectSource(source.audio, rawCandidates);
            if (Array.isArray(source.embeddedData)) {
                source.embeddedData.slice(0, 12).forEach(function (root) {
                    collectDirectSource(root, rawCandidates);
                });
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

        function collectDirectSource(value, output) {
            if (!value || typeof value !== "object") {
                return;
            }

            if (Array.isArray(value)) {
                collectArray(value, output);
                return;
            }

            const url = getCandidateUrl(value);

            if (url) {
                output.push(value);
            }

            const nestedKeys = [
                "sources",
                "source",
                "formats",
                "variants",
                "representations",
                "streams",
                "items"
            ];

            for (const key of nestedKeys) {
                const nested = value[key];

                if (Array.isArray(nested)) {
                    collectArray(nested, output);
                } else if (
                    nested &&
                    typeof nested === "object"
                ) {
                    collectDirectSource(nested, output);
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
                raw.content_type ||
                raw.type
            );

            if (mime && isImageMime(mime)) {
                return null;
            }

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
                raw.naturalWidth
            ]);

            const height = firstPositiveInteger([
                raw.height,
                raw.videoHeight,
                raw.displayHeight,
                raw.naturalHeight
            ]);

            const bitrate = firstPositiveNumber([
                raw.bitrate,
                raw.bitrateBps,
                raw.bitrate_bps,
                raw.averageBitrate,
                raw.average_bitrate,
                raw.bandwidth
            ]);

            const sizeBytes = firstPositiveInteger([
                raw.sizeBytes,
                raw.contentLength,
                raw.content_length,
                raw.fileSize,
                raw.file_size,
                raw.size
            ]);

            const durationSeconds = firstPositiveNumber([
                raw.durationSeconds,
                raw.duration_seconds,
                raw.duration
            ]);

            const protection = getProtection(raw);

            const isEncrypted = protection === "drm";

            return {
                source: "generic",
                platform: "generic",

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

                videoId: firstString([
                    raw.videoId,
                    raw.video_id,
                    raw.mediaId,
                    raw.media_id
                ]),

                thumbnailUrl: firstValidUrl([
                    raw.thumbnailUrl,
                    raw.thumbnail_url,
                    raw.thumbnail,
                    raw.poster
                ]),

                qualityLabel: getQualityLabel(
                    raw,
                    width,
                    height
                ),

                manifestType: manifestType,

                protection: protection,

                downloadable: !isManifest && !isEncrypted,

                audioOnly: kind === "audio",
                videoOnly: kind === "video",

                codec: firstString([
                    raw.codec,
                    raw.codecs
                ]),

                fps: firstPositiveNumber([
                    raw.fps,
                    raw.frameRate,
                    raw.frame_rate
                ]),

                metadataSource: firstString([
                    raw.metadataSource,
                    raw.sourceType,
                    raw.discoveryMethod
                ]) || "generic-adapter",

                availability: "detected"
            };
        }

        function getCandidateUrl(raw) {
            const values = [
                raw.url,
                raw.src,
                raw.uri,
                raw.currentSrc,
                raw.current_src,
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
                VIDEO_EXTENSIONS.has(urlInfo.extension) &&
                config.acceptUnknownMimeWithKnownExtension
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

        function isImageMime(mime) {
            return mime.startsWith("image/") ||
                mime === "application/svg+xml";
        }

        function isValidMediaUrl(value) {
            if (
                typeof value !== "string" ||
                !value ||
                value.length > config.maxUrlLength
            ) {
                return false;
            }

            if (value.startsWith("blob:")) {
                return config.allowBlob;
            }

            if (value.startsWith("data:")) {
                return config.allowData;
            }

            try {
                const parsed = new URL(value);

                if (parsed.username || parsed.password) {
                    return false;
                }

                if (parsed.protocol === "https:") {
                    return true;
                }

                return (
                    config.allowHttp &&
                    parsed.protocol === "http:"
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

        function getFormat(raw, mime, extension) {
            return firstString([
                raw.format,
                raw.formatName,
                raw.quality,
                mime,
                extension ? extension.toUpperCase() : null
            ]);
        }

        function getQualityLabel(raw, width, height) {
            const explicit = firstString([
                raw.qualityLabel,
                raw.quality_label,
                raw.quality,
                raw.resolution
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

        function getProtection(raw) {
            if (
                raw.isDrm === true ||
                raw.drm === true ||
                raw.encrypted === true ||
                raw.isEncrypted === true ||
                raw.protection === "drm" ||
                raw.protection === "protected"
            ) {
                return "drm";
            }

            if (
                raw.protection === "unknown" ||
                raw.protection === "unknown-protection"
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
            isValidMediaUrl: isValidMediaUrl
        };
    }

    return {
        createGenericAdapter: createGenericAdapter
    };
});
