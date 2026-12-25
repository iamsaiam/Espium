/*
 * ====================================================================================
 * CRITICAL TIKTOK PLATFORM ADAPTER - DO NOT MODIFY WITHOUT EXPLICIT USER PERMISSION
 * ====================================================================================
 * Normalizes TikTok video streams, multi-quality URLs, and metadata/thumbnails.
 * ====================================================================================
 */

(function (root, factory) {
    "use strict";

    const api = factory();

    if (typeof module === "object" && module.exports) {
        module.exports = api;
    }

    root.Espium = root.Espium || {};
    root.Espium.TikTokAdapter = api;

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

    const VIDEO_MIMES = new Set([
        "video/mp4",
        "video/webm",
        "video/quicktime",
        "video/x-matroska",
        "video/3gpp"
    ]);

    const AUDIO_MIMES = new Set([
        "audio/mp4",
        "audio/mpeg",
        "audio/aac",
        "audio/ogg",
        "audio/webm"
    ]);

    function createTikTokAdapter(options) {
        const config = Object.assign({}, DEFAULT_CONFIG, options || {});

        function adapt(input, context) {
            const source = input || {};
            const ctx = context || {};

            if (!isTikTokContext(source, ctx)) {
                return [];
            }

            const rawCandidates = [];
            const seenObjects = new WeakSet();

            collectArray(source.networkCandidates, rawCandidates);
            collectArray(source.domCandidates, rawCandidates);
            collectArray(source.mediaCandidates, rawCandidates);
            collectArray(source.candidates, rawCandidates);

            const roots = [
                source.playerData,
                source.player_data,
                source.itemInfo,
                source.item_info,
                source.awemeDetail,
                source.aweme_detail,
                source.videoData,
                source.video_data,
                source.item,
                source.data,
                source.video,
                source.embeddedData,
                source
            ];

            const traversal = {
                visited: 0,
                candidates: rawCandidates,
                seen: seenObjects
            };

            for (const value of roots) {
                if (!value || typeof value !== "object") {
                    continue;
                }

                walkObject(value, traversal, 0);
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

            const directUrls = getDirectUrls(value);

            for (const entry of directUrls) {
                state.candidates.push({
                    url: entry.url,
                    metadataSource: entry.source,
                    parentMetadata: value
                });
            }

            for (const key of Object.keys(value)) {
                if (state.visited >= config.maxTraversalNodes) {
                    break;
                }

                const child = value[key];

                if (!child || typeof child !== "object") {
                    continue;
                }

                walkObject(child, state, depth + 1);
            }
        }

        function getDirectUrls(value) {
            const fields = [
                ["playAddr", "playAddr"],
                ["play_addr", "play_addr"],
                ["downloadAddr", "downloadAddr"],
                ["download_addr", "download_addr"],
                ["playbackUrl", "playbackUrl"],
                ["playback_url", "playback_url"],
                ["url", "url"],
                ["src", "src"],
                ["uri", "uri"]
            ];

            const output = [];

            for (const pair of fields) {
                const candidate = value[pair[0]];

                if (
                    typeof candidate === "string" &&
                    candidate.trim()
                ) {
                    output.push({
                        url: candidate.trim(),
                        source: pair[1]
                    });
                }
            }

            return output;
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
                parent.mimeType ||
                parent.mime_type ||
                parent.mime
            );

            const kind = determineKind(raw, parent, mime, urlInfo);

            if (!kind) {
                return null;
            }

            const width = firstPositiveInteger([
                raw.width,
                raw.videoWidth,
                raw.displayWidth,
                parent.width,
                parent.videoWidth
            ]);

            const height = firstPositiveInteger([
                raw.height,
                raw.videoHeight,
                raw.displayHeight,
                parent.height,
                parent.videoHeight
            ]);

            const bitrate = firstPositiveNumber([
                raw.bitrate,
                raw.bitrateBps,
                raw.bitrate_bps,
                raw.bitRate,
                raw.bit_rate,
                parent.bitrate,
                parent.bitRate
            ]);

            const sizeBytes = firstPositiveInteger([
                raw.sizeBytes,
                raw.contentLength,
                raw.fileSize,
                raw.file_size,
                parent.sizeBytes
            ]);

            const durationSeconds = firstPositiveNumber([
                raw.durationSeconds,
                raw.duration_seconds,
                parent.durationSeconds,
                parent.duration_seconds
            ]);

            const format = firstString([
                raw.format,
                raw.formatName,
                raw.codecType,
                raw.codec_type,
                parent.format,
                mime,
                urlInfo.extension
                    ? urlInfo.extension.toUpperCase()
                    : null
            ]);

            const protection = getProtection(raw, parent);

            const manifestType = getManifestType(
                urlInfo.extension,
                mime
            );

            const isManifest = manifestType !== null;

            const videoId = getVideoId(
                raw,
                parent,
                context
            );

            const qualityLabel = getQualityLabel(
                raw,
                parent,
                width,
                height
            );

            return {
                source: "tiktok",
                platform: "tiktok",

                url: url,
                kind: isManifest ? "manifest" : kind,
                mime: mime,
                format: format,
                extension: urlInfo.extension,

                width: width,
                height: height,
                bitrate: bitrate,
                sizeBytes: sizeBytes,
                durationSeconds: durationSeconds,

                videoId: videoId,
                thumbnailUrl: getThumbnail(raw, parent, context),

                qualityLabel: qualityLabel,

                manifestType: manifestType,

                protection: protection,
                downloadable: !isManifest,

                audioOnly: kind === "audio",
                videoOnly: kind === "video",

                codec: firstString([
                    raw.codec,
                    raw.codecType,
                    raw.codec_type,
                    parent.codec
                ]),

                metadataSource: firstString([
                    raw.metadataSource,
                    raw.sourceType,
                    raw.discoveryMethod
                ]) || "tiktok-adapter",

                availability: "detected"
            };
        }

        function getCandidateUrl(raw) {
            const candidates = [
                raw.url,
                raw.src,
                raw.uri,
                raw.playAddr,
                raw.play_addr,
                raw.downloadAddr,
                raw.download_addr,
                raw.playbackUrl,
                raw.playback_url,
                raw.videoUrl,
                raw.video_url
            ];

            for (const candidate of candidates) {
                if (
                    typeof candidate === "string" &&
                    candidate.trim()
                ) {
                    return candidate.trim();
                }
            }

            return null;
        }

        function determineKind(raw, parent, mime, urlInfo) {
            const explicit = firstString([
                raw.kind,
                raw.mediaKind,
                parent.kind,
                parent.mediaKind
            ]);

            if (
                explicit &&
                ["video", "audio"].includes(explicit.toLowerCase())
            ) {
                return explicit.toLowerCase();
            }

            if (mime && VIDEO_MIMES.has(mime)) {
                return "video";
            }

            if (mime && AUDIO_MIMES.has(mime)) {
                return "audio";
            }

            if (mime && mime.startsWith("video/")) {
                return "video";
            }

            if (mime && mime.startsWith("audio/")) {
                return "audio";
            }

            if (urlInfo.extension &&
                VIDEO_EXTENSIONS.has(urlInfo.extension)) {
                return "video";
            }

            if (urlInfo.extension &&
                AUDIO_EXTENSIONS.has(urlInfo.extension)) {
                return "audio";
            }

            if (urlInfo.extension &&
                MANIFEST_EXTENSIONS.has(urlInfo.extension)) {
                return "video";
            }

            return null;
        }

        function isTikTokContext(source, context) {
            const explicit = firstString([
                source.platform,
                context.platform
            ]);

            if (
                explicit &&
                explicit.toLowerCase() === "tiktok"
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

            return urls.some(isTikTokUrl);
        }

        function isTikTokUrl(value) {
            if (typeof value !== "string") {
                return false;
            }

            try {
                const host = new URL(value).hostname
                    .toLowerCase()
                    .replace(/^www\./, "");

                return host === "tiktok.com" ||
                    host.endsWith(".tiktok.com");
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

                if (parsed.username || parsed.password) {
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

        function getVideoId(raw, parent, context) {
            const explicit = firstString([
                raw.videoId,
                raw.video_id,
                raw.awemeId,
                raw.aweme_id,
                raw.itemId,
                raw.item_id,
                parent.videoId,
                parent.awemeId,
                parent.aweme_id,
                parent.itemId,
                parent.id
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
                        /\/(?:video|photo)\/(\d+)/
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

        function getThumbnail(raw, parent, context) {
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
                raw.originCover,
                raw.origin_cover,
                raw.cover,
                raw.coverUrl,
                raw.cover_url,
                parent.thumbnailUrl,
                parent.cover,
                fallbackThumbnail
            ]);
        }

        function getQualityLabel(raw, parent, width, height) {
            const explicit = firstString([
                raw.qualityLabel,
                raw.quality_label,
                raw.quality,
                raw.gearName,
                raw.gear_name,
                parent.qualityLabel,
                parent.gearName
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

        function getProtection(raw, parent) {
            const values = [
                raw.protection,
                parent.protection
            ];

            if (
                raw.isDrm === true ||
                raw.drm === true ||
                raw.encrypted === true ||
                parent.isDrm === true ||
                parent.drm === true
            ) {
                return "drm";
            }

            for (const value of values) {
                if (typeof value !== "string") {
                    continue;
                }

                const normalized = value.toLowerCase();

                if (
                    normalized === "drm" ||
                    normalized === "protected"
                ) {
                    return "drm";
                }

                if (normalized === "unknown") {
                    return "unknown";
                }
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

        return {
            adapt: adapt,
            normalizeCandidate: normalizeCandidate,
            isTikTokContext: isTikTokContext,
            isValidMediaUrl: isValidMediaUrl
        };
    }

    return {
        createTikTokAdapter: createTikTokAdapter
    };
});
