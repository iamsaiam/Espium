/*
 * ====================================================================================
 * CRITICAL INSTAGRAM PLATFORM ADAPTER - DO NOT MODIFY WITHOUT EXPLICIT USER PERMISSION
 * ====================================================================================
 * Normalizes Instagram video streams, Reels, multi-quality URLs, and metadata/thumbnails.
 * ====================================================================================
 */

(function (root, factory) {
    "use strict";

    const api = factory();

    if (typeof module === "object" && module.exports) {
        module.exports = api;
    }

    root.Espium = root.Espium || {};
    root.Espium.InstagramAdapter = api;

})(typeof globalThis !== "undefined" ? globalThis : this, function () {
    "use strict";

    const DEFAULT_CONFIG = {
        maxCandidates: 500,
        maxUrlLength: 8192,
        acceptUnknownMimeWithKnownVideoExtension: true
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

    const MIME_KIND = {
        "video/mp4": "video",
        "video/webm": "video",
        "video/quicktime": "video",
        "video/x-matroska": "video",
        "audio/mp4": "audio",
        "audio/mpeg": "audio",
        "audio/aac": "audio",
        "audio/ogg": "audio",
        "audio/webm": "audio"
    };

    function createInstagramAdapter(options) {
        const config = Object.assign({}, DEFAULT_CONFIG, options || {});

        function adapt(input, context) {
            const source = input || {};
            const ctx = context || {};

            if (!isInstagramContext(source, ctx)) {
                return [];
            }

            const candidates = [];
            const seen = new Set();

            collectArray(source.networkCandidates, candidates);
            collectArray(source.domCandidates, candidates);
            collectArray(source.mediaCandidates, candidates);
            collectArray(source.candidates, candidates);

            collectMediaData(source.mediaData, candidates);
            collectMediaData(source.videoData, candidates);
            if (Array.isArray(source.embeddedData)) {
                source.embeddedData.slice(0, 12).forEach(function (root) {
                    collectMediaData(root, candidates);
                });
            }
            collectMediaData(source, candidates);

            const results = [];

            for (const raw of candidates) {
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

            const kind = determineKind(raw, mime, urlInfo);

            if (!kind) {
                return null;
            }

            const width = positiveInteger(
                raw.width ||
                raw.videoWidth ||
                raw.displayWidth
            );

            const height = positiveInteger(
                raw.height ||
                raw.videoHeight ||
                raw.displayHeight
            );

            const bitrate = positiveNumber(
                raw.bitrate ||
                raw.bitrateBps ||
                raw.averageBitrate
            );

            const sizeBytes = positiveInteger(
                raw.sizeBytes ||
                raw.contentLength ||
                raw.fileSize
            );

            const durationSeconds = positiveNumber(
                raw.durationSeconds ||
                raw.duration
            );

            const format = getFormatLabel(
                raw,
                mime,
                urlInfo.extension,
                width,
                height
            );

            const protection = getProtection(raw);

            const isManifest = MANIFEST_EXTENSIONS.has(
                urlInfo.extension
            ) || isManifestMime(mime);

            const result = {
                source: "instagram",
                platform: "instagram",
                url: url,
                kind: isManifest ? "manifest" : kind,
                mime: mime || null,
                format: format,
                extension: urlInfo.extension || null,

                width: width,
                height: height,
                bitrate: bitrate,
                sizeBytes: sizeBytes,
                durationSeconds: durationSeconds,

                videoId: getVideoId(raw, context),
                thumbnailUrl: getThumbnail(raw, context),

                protection: protection,
                downloadable: !isManifest,

                manifestType: isManifest
                    ? getManifestType(urlInfo.extension, mime)
                    : null,

                qualityLabel: getQualityLabel(
                    raw,
                    width,
                    height
                ),

                audioOnly: kind === "audio",
                videoOnly: kind === "video",

                metadataSource: getMetadataSource(raw),
                availability: "detected"
            };

            return result;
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

        function collectMediaData(value, output) {
            if (!value || typeof value !== "object") {
                return;
            }

            if (Array.isArray(value)) {
                collectArray(value, output);
                return;
            }

            const directUrl = getCandidateUrl(value);

            if (directUrl) {
                output.push(value);
            }

            const nestedKeys = [
                "video_versions",
                "videoVersions",
                "video_resources",
                "videoResources",
                "clips",
                "items",
                "media",
                "sources",
                "variants",
                "formats",
                "adaptiveFormats",
                "video_dash_manifest",
                "video_dash_manifest_url",
                "playback_url",
                "playbackUrl"
            ];

            for (const key of nestedKeys) {
                const nested = value[key];

                if (Array.isArray(nested)) {
                    collectArray(nested, output);
                } else if (
                    nested &&
                    typeof nested === "object"
                ) {
                    collectMediaData(nested, output);
                } else if (
                    typeof nested === "string" &&
                    isValidMediaUrl(nested)
                ) {
                    output.push({
                        url: nested,
                        metadataSource: key
                    });
                }
            }
        }

        function getCandidateUrl(raw) {
            const possible = [
                raw.url,
                raw.src,
                raw.uri,
                raw.playbackUrl,
                raw.playback_url,
                raw.downloadUrl,
                raw.download_url,
                raw.videoUrl,
                raw.video_url
            ];

            for (const value of possible) {
                if (typeof value === "string" && value.trim()) {
                    return value.trim();
                }
            }

            return null;
        }

        function isInstagramContext(source, context) {
            const explicit = String(
                source.platform ||
                context.platform ||
                ""
            ).toLowerCase();

            if (explicit === "instagram") {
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

            return urls.some(isInstagramUrl);
        }

        function isInstagramUrl(value) {
            if (typeof value !== "string") {
                return false;
            }

            try {
                const host = new URL(value).hostname
                    .toLowerCase()
                    .replace(/^www\./, "");

                return host === "instagram.com" ||
                    host.endsWith(".instagram.com");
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

                if (
                    parsed.protocol !== "https:" &&
                    parsed.protocol !== "http:"
                ) {
                    return false;
                }

                if (
                    parsed.username ||
                    parsed.password
                ) {
                    return false;
                }

                return true;
            } catch (_) {
                return false;
            }
        }

        function inspectUrl(value) {
            try {
                const parsed = new URL(value);
                const path = parsed.pathname.toLowerCase();
                const match = path.match(/\.([a-z0-9]+)$/);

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

            if (!mime.includes("/")) {
                return null;
            }

            return mime;
        }

        function determineKind(raw, mime, urlInfo) {
            const explicit = String(
                raw.kind ||
                raw.mediaKind ||
                ""
            ).toLowerCase();

            if (
                explicit === "audio" ||
                explicit === "video"
            ) {
                return explicit;
            }

            if (mime && MIME_KIND[mime]) {
                return MIME_KIND[mime];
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
                config.acceptUnknownMimeWithKnownVideoExtension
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

        function isManifestMime(mime) {
            return mime === "application/vnd.apple.mpegurl" ||
                mime === "application/x-mpegurl" ||
                mime === "application/dash+xml";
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

        function getFormatLabel(
            raw,
            mime,
            extension,
            width,
            height
        ) {
            const explicit = firstString([
                raw.format,
                raw.formatName,
                raw.quality
            ]);

            if (explicit) {
                return explicit;
            }

            if (width && height) {
                return width + "x" + height;
            }

            if (mime) {
                return mime;
            }

            return extension
                ? extension.toUpperCase()
                : null;
        }

        function getQualityLabel(raw, width, height) {
            const explicit = firstString([
                raw.qualityLabel,
                raw.quality_label,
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

        function getVideoId(raw, context) {
            const explicit = firstString([
                raw.videoId,
                raw.video_id,
                raw.mediaId,
                raw.pk,
                raw.id
            ]);

            if (explicit) {
                return explicit;
            }

            const urls = [
                context.pageUrl,
                context.documentUrl,
                raw.pageUrl
            ];

            for (const value of urls) {
                if (typeof value !== "string") {
                    continue;
                }

                try {
                    const parsed = new URL(value);
                    const match = parsed.pathname.match(
                        /\/(?:p|reel|reels|tv)\/([^/?#]+)/
                    );

                    if (match) {
                        return match[1];
                    }
                } catch (_) {
                    // Ignore invalid page URLs.
                }
            }

            return null;
        }

        function getThumbnail(raw, context) {
            const openGraph = (context && (context.openGraph || context.meta)) || (raw && (raw.openGraph || raw.meta)) || {};
            const fallbackThumbnail = firstValidUrl([
                openGraph["og:image:secure_url"],
                openGraph["og:image"],
                openGraph["twitter:image"],
                context && context.thumbnailUrl
            ]);

            return firstValidUrl([
                raw.thumbnailUrl,
                raw.thumbnail_url,
                raw.thumbnail,
                raw.displayUrl,
                raw.display_url,
                raw.imageUrl,
                raw.image_url,
                fallbackThumbnail
            ]);
        }

        function getProtection(raw) {
            if (
                raw.protection === "drm" ||
                raw.isDrm === true ||
                raw.drm === true ||
                raw.encrypted === true ||
                raw.isEncrypted === true
            ) {
                return "drm";
            }

            if (
                raw.protection === "unknown" ||
                raw.protection === "protected"
            ) {
                return "unknown";
            }

            return "none";
        }

        function getMetadataSource(raw) {
            return firstString([
                raw.metadataSource,
                raw.sourceType,
                raw.discoveryMethod
            ]) || "instagram-adapter";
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
            const heightA = a.height || 0;
            const heightB = b.height || 0;

            if (heightA !== heightB) {
                return heightB - heightA;
            }

            const bitrateA = a.bitrate || 0;
            const bitrateB = b.bitrate || 0;

            if (bitrateA !== bitrateB) {
                return bitrateB - bitrateA;
            }

            return (b.sizeBytes || 0) - (a.sizeBytes || 0);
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

        function positiveInteger(value) {
            const number = Number(value);

            return Number.isSafeInteger(number) && number > 0
                ? number
                : null;
        }

        function positiveNumber(value) {
            const number = Number(value);

            return Number.isFinite(number) && number > 0
                ? number
                : null;
        }

        return {
            adapt: adapt,
            normalizeCandidate: normalizeCandidate,
            isInstagramContext: isInstagramContext,
            isValidMediaUrl: isValidMediaUrl
        };
    }

    return {
        createInstagramAdapter: createInstagramAdapter
    };
});
