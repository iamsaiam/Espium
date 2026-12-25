/**
 * ESPium Media Detector - Reddit Platform Adapter
 */

(function (root, factory) {
    "use strict";

    const api = factory();

    if (typeof module === "object" && module.exports) {
        module.exports = api;
    }

    root.Espium = root.Espium || {};
    root.Espium.RedditAdapter = api;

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

    function createRedditAdapter(options) {
        const config = Object.assign({}, DEFAULT_CONFIG, options || {});

        function adapt(input, context) {
            const source = input || {};
            const ctx = context || {};

            if (!isRedditContext(source, ctx)) {
                return [];
            }

            const rawCandidates = [];
            const seenObjects = new WeakSet();

            collectArray(source.networkCandidates, rawCandidates);
            collectArray(source.domCandidates, rawCandidates);
            collectArray(source.mediaCandidates, rawCandidates);
            collectArray(source.candidates, rawCandidates);

            const roots = [
                source.post,
                source.postData,
                source.post_data,
                source.submission,
                source.media,
                source.secure_media,
                source.secureMedia,
                source.mediaMetadata,
                source.media_metadata,
                source.preview,
                source.embeddedData,
                source.data,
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

            collectRedditVideo(value, state.candidates);
            collectRedditGallery(value, state.candidates);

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

        function collectRedditVideo(value, output) {
            const video = value.reddit_video ||
                value.redditVideo;

            if (!video || typeof video !== "object") {
                return;
            }

            const entries = [
                {
                    url: video.fallback_url,
                    source: "reddit-fallback-url"
                },
                {
                    url: video.dash_url,
                    source: "reddit-dash-url"
                },
                {
                    url: video.hls_url,
                    source: "reddit-hls-url"
                }
            ];

            for (const entry of entries) {
                if (
                    typeof entry.url === "string" &&
                    entry.url.trim()
                ) {
                    output.push({
                        url: entry.url.trim(),
                        kind: "manifest",
                        width: video.width,
                        height: video.height,
                        durationSeconds: video.duration,
                        metadataSource: entry.source,
                        parentMetadata: video
                    });
                }
            }
        }

        function collectRedditGallery(value, output) {
            const gallery = value.gallery_data ||
                value.galleryData;

            const metadata = value.media_metadata ||
                value.mediaMetadata;

            if (
                !gallery ||
                !Array.isArray(gallery.items) ||
                !metadata ||
                typeof metadata !== "object"
            ) {
                return;
            }

            for (const item of gallery.items) {
                if (!item || !item.media_id) {
                    continue;
                }

                const media = metadata[item.media_id];

                if (!media || typeof media !== "object") {
                    continue;
                }

                const source = media.s ||
                    media.source ||
                    {};

                const url = source.u ||
                    source.url;

                if (typeof url === "string" && url.trim()) {
                    output.push({
                        url: decodeHtmlEntities(url.trim()),
                        kind: "image",
                        metadataSource: "reddit-gallery"
                    });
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
                mime,
                raw
            );

            const isManifest = manifestType !== null;

            const kind = isManifest
                ? "manifest"
                : determineKind(raw, mime, urlInfo);

            if (!kind || kind === "image") {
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
                raw.averageBitrate,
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
                raw.duration,
                parent.durationSeconds,
                parent.duration
            ]);

            const protection = getProtection(raw, parent);

            return {
                source: "reddit",
                platform: "reddit",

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

                videoId: getPostId(raw, parent, context),

                thumbnailUrl: firstValidUrl([
                    raw.thumbnailUrl,
                    raw.thumbnail_url,
                    raw.thumbnail,
                    raw.poster,
                    parent.thumbnailUrl
                ]),

                qualityLabel: getQualityLabel(
                    raw,
                    width,
                    height
                ),

                manifestType: manifestType,

                protection: protection,
                downloadable: !isManifest,

                audioOnly: kind === "audio",
                videoOnly: kind === "video",

                metadataSource: firstString([
                    raw.metadataSource,
                    raw.sourceType,
                    raw.discoveryMethod
                ]) || "reddit-adapter",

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

        function getManifestType(extension, mime, raw) {
            const source = String(
                raw.metadataSource || ""
            ).toLowerCase();

            if (
                extension === "m3u8" ||
                mime === "application/vnd.apple.mpegurl" ||
                mime === "application/x-mpegurl" ||
                source.includes("hls-url")
            ) {
                return "hls";
            }

            if (
                extension === "mpd" ||
                mime === "application/dash+xml" ||
                source.includes("dash-url")
            ) {
                return "dash";
            }

            return null;
        }

        function isRedditContext(source, context) {
            const explicit = firstString([
                source.platform,
                context.platform
            ]);

            if (explicit && explicit.toLowerCase() === "reddit") {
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

            return urls.some(isRedditUrl);
        }

        function isRedditUrl(value) {
            if (typeof value !== "string") {
                return false;
            }

            try {
                const host = new URL(value).hostname
                    .toLowerCase()
                    .replace(/^www\./, "");

                return host === "reddit.com" ||
                    host.endsWith(".reddit.com") ||
                    host === "redd.it";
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

        function getPostId(raw, parent, context) {
            const explicit = firstString([
                raw.postId,
                raw.post_id,
                raw.videoId,
                raw.video_id,
                raw.id,
                parent.postId,
                parent.id,
                context.postId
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
                        /\/comments\/([a-z0-9]+)/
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

        function decodeHtmlEntities(value) {
            return value
                .replace(/&amp;/g, "&")
                .replace(/&#x([0-9a-f]+);/gi, function (_, hex) {
                    return String.fromCodePoint(parseInt(hex, 16));
                })
                .replace(/&#([0-9]+);/g, function (_, decimal) {
                    return String.fromCodePoint(parseInt(decimal, 10));
                })
                .replace(/&quot;/g, '"')
                .replace(/&#39;/g, "'");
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
            isRedditContext: isRedditContext,
            isValidMediaUrl: isValidMediaUrl
        };
    }

    return {
        createRedditAdapter: createRedditAdapter
    };
});
