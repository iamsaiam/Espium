/*
 * ====================================================================================
 * CRITICAL FACEBOOK PLATFORM ADAPTER - DO NOT MODIFY WITHOUT EXPLICIT USER PERMISSION
 * ====================================================================================
 * Normalizes Facebook HD & SD stream formats, multi-quality URLs, and metadata.
 * ====================================================================================
 */

(function (root, factory) {
    "use strict";

    const api = factory();

    if (typeof module === "object" && module.exports) {
        module.exports = api;
    }

    root.Espium = root.Espium || {};
    root.Espium.FacebookAdapter = api;

})(typeof globalThis !== "undefined" ? globalThis : this, function () {
    "use strict";

    const DEFAULTS = {
        maxCandidates: 500,
        maxJsonLdNodes: 1000,
        includeUnknownQuality: true
    };

    const FACEBOOK_HOSTS = [
        "facebook.com",
        "www.facebook.com",
        "m.facebook.com",
        "web.facebook.com",
        "fb.watch",
        "www.fb.watch"
    ];

    function str(value) {
        return typeof value === "string" ? value.trim() : "";
    }

    function positiveNumber(value) {
        if (value === null || value === undefined || value === "") {
            return null;
        }

        const number = Number(value);

        return Number.isFinite(number) && number > 0
            ? number
            : null;
    }

    function safeUrl(value) {
        value = str(value);

        if (!value) return null;

        try {
            const url = new URL(value);

            if (
                url.protocol !== "https:" &&
                url.protocol !== "http:"
            ) {
                return null;
            }

            return url.href;
        } catch (_) {
            return null;
        }
    }

    function hostname(value) {
        try {
            return new URL(value).hostname.toLowerCase();
        } catch (_) {
            return "";
        }
    }

    function isFacebookHost(value) {
        const host = hostname(value);

        return FACEBOOK_HOSTS.some(function (domain) {
            return host === domain ||
                host.endsWith("." + domain);
        });
    }

    function isFacebookContext(input, context) {
        const urls = [
            context && context.pageUrl,
            context && context.documentUrl,
            context && context.url,
            input && input.pageUrl,
            input && input.documentUrl,
            input && input.url
        ];

        for (let i = 0; i < urls.length; i++) {
            if (urls[i] && isFacebookHost(urls[i])) {
                return true;
            }
        }

        return str(
            (context && context.platform) ||
            (input && input.platform)
        ).toLowerCase() === "facebook";
    }

    function parseMime(value) {
        const mime = str(value).split(";")[0].toLowerCase();

        if (!mime) return null;

        return mime;
    }

    function classifyUrl(url, mime) {
        const normalizedMime = parseMime(mime);

        if (normalizedMime && normalizedMime.startsWith("video/")) {
            return "video";
        }

        if (normalizedMime && normalizedMime.startsWith("audio/")) {
            return "audio";
        }

        const path = (() => {
            try {
                return new URL(url).pathname.toLowerCase();
            } catch (_) {
                return "";
            }
        })();

        if (/\.(mp4|m4v|webm|mov|m3u8|mpd)$/i.test(path)) {
            return "video";
        }

        if (/\.(mp3|m4a|aac|opus|ogg|wav)$/i.test(path)) {
            return "audio";
        }

        return "unknown";
    }

    function inferQualityFromExplicitLabel(label) {
        label = str(label).toLowerCase();

        const match = label.match(
            /(?:^|\D)(\d{3,4})\s*p(?:\D|$)/
        );

        return match ? positiveNumber(match[1]) : null;
    }

    function getQualityLabel(height, explicitLabel) {
        if (explicitLabel) return explicitLabel;

        return height ? height + "p" : null;
    }

    function getFacebookVideoId(input, context) {
        const supplied = str(
            (input && input.videoId) ||
            (context && context.videoId)
        );

        if (supplied) return supplied;

        const urls = [
            context && context.pageUrl,
            context && context.documentUrl,
            input && input.pageUrl,
            input && input.url
        ];

        for (let i = 0; i < urls.length; i++) {
            if (!urls[i]) continue;

            try {
                const url = new URL(urls[i]);

                const keys = [
                    "v",
                    "story_fbid",
                    "video_id"
                ];

                for (let j = 0; j < keys.length; j++) {
                    const value = url.searchParams.get(keys[j]);

                    if (value) return value;
                }

                const pathMatch = url.pathname.match(
                    /\/(?:videos|reel|watch)\/(?:[^/]+\/)?(\d+)/
                );

                if (pathMatch) return pathMatch[1];
            } catch (_) {
                // Ignore malformed page URL.
            }
        }

        return null;
    }

    function makeCandidates(data, source, context) {
        if (!data || typeof data !== "object") return [];

        const urls = [];
        const hdUrl = safeUrl(data.hd_src || data.playable_url_quality_hd || data.browser_native_hd_url);
        const sdUrl = safeUrl(data.sd_src || data.playable_url || data.browser_native_sd_url);
        const genericUrl = safeUrl(data.url || data.src || data.contentUrl || data.videoUrl);

        if (hdUrl) urls.push({ url: hdUrl, qualityLabel: "HD (720p)", explicitHeight: 720 });
        if (sdUrl && sdUrl !== hdUrl) urls.push({ url: sdUrl, qualityLabel: "SD (360p)", explicitHeight: 360 });
        if (genericUrl && genericUrl !== hdUrl && genericUrl !== sdUrl) urls.push({ url: genericUrl, qualityLabel: null, explicitHeight: null });

        if (urls.length === 0) return [];

        const mime = parseMime(
            data.mime ||
            data.mimeType ||
            data.type
        );

        const width = positiveNumber(
            data.width ||
            data.videoWidth
        );

        const height = positiveNumber(
            data.height ||
            data.videoHeight
        );

        const bitrate = positiveNumber(
            data.bitrate ||
            data.bit_rate ||
            data.bandwidth
        );

        const sizeBytes = positiveNumber(
            data.sizeBytes ||
            data.contentLength ||
            data.fileSize ||
            data.filesize
        );

        const explicitQuality = str(
            data.qualityLabel ||
            data.quality ||
            data.label
        );

        const thumbnailUrl = safeUrl(
            data.thumbnailUrl ||
            data.thumbnail ||
            data.poster
        );

        return urls.map(entry => {
            const kind = classifyUrl(entry.url, mime);
            if (kind !== "video" && kind !== "audio") return null;

            const qualityHeight =
                entry.explicitHeight ||
                height ||
                inferQualityFromExplicitLabel(explicitQuality);

            const quality = entry.qualityLabel || getQualityLabel(
                qualityHeight,
                explicitQuality || null
            );

            return {
                id: null,
                platform: "facebook",
                source: source,
                url: entry.url,
                kind: kind,
                streamType: kind,
                mime: mime,
                mimeType: mime,
                container: mime && mime.includes("/") ? mime.split("/")[1] : null,
                width: width,
                height: qualityHeight || height,
                resolution: width && qualityHeight ? width + "x" + qualityHeight : null,
                quality: quality,
                qualityLabel: quality,
                bitrate: bitrate,
                sizeBytes: sizeBytes,
                durationSeconds: positiveNumber(data.durationSeconds || data.duration),
                codecs: str(data.codecs) || null,
                hasAudio: typeof data.hasAudio === "boolean" ? data.hasAudio : null,
                hasVideo: data.hasVideo === true || kind === "video",
                isAdaptive: data.isAdaptive === true,
                isDrmProtected: data.isDrmProtected === true,
                protection: data.protection || null,
                videoId: getFacebookVideoId(data, context),
                downloadable: true,
                thumbnailUrl: thumbnailUrl,
                metadata: {
                    explicitQuality: explicitQuality || null,
                    source: source
                }
            };
        }).filter(Boolean);
    }

    function parseJsonLd(value, output, maxNodes) {
        if (!value || typeof value !== "object") return;

        const queue = [value];
        let visited = 0;

        while (queue.length && visited < maxNodes) {
            const current = queue.shift();

            if (!current || typeof current !== "object") continue;

            visited++;

            if (Array.isArray(current)) {
                for (let i = 0; i < current.length; i++) {
                    queue.push(current[i]);
                }

                continue;
            }

            const type = current["@type"];

            const isVideo = (
                type === "VideoObject" ||
                (Array.isArray(type) && type.includes("VideoObject"))
            );

            if (isVideo) {
                output.push({
                    url: current.contentUrl || current.embedUrl,
                    thumbnailUrl: Array.isArray(current.thumbnailUrl)
                        ? current.thumbnailUrl[0]
                        : current.thumbnailUrl,
                    duration: current.duration,
                    width: current.width,
                    height: current.height,
                    name: current.name,
                    description: current.description
                });
            }

            const values = Object.values(current);

            for (let i = 0; i < values.length; i++) {
                if (values[i] && typeof values[i] === "object") {
                    queue.push(values[i]);
                }
            }
        }
    }

    function collectJsonLd(input, options) {
        const output = [];

        const entries = Array.isArray(input.jsonLd)
            ? input.jsonLd
            : input.jsonLd
                ? [input.jsonLd]
                : [];

        for (let i = 0; i < entries.length; i++) {
            if (output.length >= options.maxJsonLdNodes) break;

            let parsed = entries[i];

            if (typeof parsed === "string") {
                try {
                    parsed = JSON.parse(parsed);
                } catch (_) {
                    continue;
                }
            }

            parseJsonLd(
                parsed,
                output,
                options.maxJsonLdNodes
            );
        }

        return output;
    }

    function collectOpenGraph(input) {
        const metadata = input.openGraph || input.meta || {};

        if (!metadata || typeof metadata !== "object") {
            return [];
        }

        const url =
            metadata["og:video:secure_url"] ||
            metadata["og:video:url"] ||
            metadata["og:video"] ||
            metadata.video;

        if (!url) return [];

        return [{
            url: url,
            mime: metadata["og:video:type"] || null,
            thumbnailUrl:
                metadata["og:image:secure_url"] ||
                metadata["og:image"] ||
                null
        }];
    }

    function collectNetworkCandidates(input, options) {
        const network = Array.isArray(input.networkCandidates)
            ? input.networkCandidates
            : [];

        return network.slice(0, options.maxCandidates);
    }

    function collectDomCandidates(input, options) {
        const dom = Array.isArray(input.domCandidates)
            ? input.domCandidates
            : [];

        return dom.slice(0, options.maxCandidates);
    }

    function deduplicate(candidates) {
        const seen = new Set();
        const result = [];

        for (let i = 0; i < candidates.length; i++) {
            const item = candidates[i];

            if (!item || !item.url) continue;

            const key = [
                item.url,
                item.kind,
                item.mimeType || ""
            ].join("|");

            if (seen.has(key)) continue;

            seen.add(key);
            result.push(item);
        }

        return result;
    }

    function rankCandidates(items) {
        return items.slice().sort(function (a, b) {
            if (a.kind !== b.kind) {
                return a.kind === "video" ? -1 : 1;
            }

            const aPixels = (a.width || 0) * (a.height || 0);
            const bPixels = (b.width || 0) * (b.height || 0);

            if (aPixels !== bPixels) {
                return bPixels - aPixels;
            }

            return (b.bitrate || 0) - (a.bitrate || 0);
        });
    }

    function createFacebookAdapter(options) {
        const config = Object.assign({}, DEFAULTS, options || {});

        function detect(input, context) {
            input = input || {};
            context = context || {};

            if (!isFacebookContext(input, context)) {
                return {
                    success: false,
                    platform: "facebook",
                    reason: "not-facebook-context",
                    formats: []
                };
            }

            const raw = [];

            const network = collectNetworkCandidates(
                input,
                config
            );

            const dom = collectDomCandidates(
                input,
                config
            );

            const embedded = Array.isArray(input.embeddedData)
                ? input.embeddedData.slice(0, 12)
                : [];

            for (let i = 0; i < network.length; i++) {
                raw.push({
                    data: network[i],
                    source: "network"
                });
            }

            for (let i = 0; i < dom.length; i++) {
                raw.push({
                    data: dom[i],
                    source: "dom"
                });
            }

            // Walk bounded player JSON only through known video-oriented
            // structures; arbitrary URLs in page JSON are not candidates.
            const embeddedCandidates = collectJsonLd({ jsonLd: embedded }, config);
            for (let i = 0; i < embeddedCandidates.length; i++) {
                raw.push({
                    data: embeddedCandidates[i],
                    source: "embedded-json"
                });
            }

            const jsonLd = collectJsonLd(input, config);

            for (let i = 0; i < jsonLd.length; i++) {
                raw.push({
                    data: jsonLd[i],
                    source: "json-ld"
                });
            }

            const openGraph = collectOpenGraph(input);

            for (let i = 0; i < openGraph.length; i++) {
                raw.push({
                    data: openGraph[i],
                    source: "open-graph"
                });
            }

            const formats = [];

            for (let i = 0; i < raw.length; i++) {
                const candidates = makeCandidates(
                    raw[i].data,
                    raw[i].source,
                    context
                );

                for (let j = 0; j < candidates.length; j++) {
                    formats.push(candidates[j]);
                }
            }

            const unique = rankCandidates(
                deduplicate(formats)
            );

            const videoId = getFacebookVideoId(
                input,
                context
            );

            for (let i = 0; i < unique.length; i++) {
                unique[i].videoId = videoId;
            }

            return {
                success: unique.length > 0,
                platform: "facebook",
                videoId: videoId,
                formats: unique,

                summary: {
                    formatCount: unique.length,
                    videoCount: unique.filter(function (item) {
                        return item.kind === "video";
                    }).length,
                    audioCount: unique.filter(function (item) {
                        return item.kind === "audio";
                    }).length
                },

                warnings: unique.length
                    ? []
                    : [
                        "No accessible Facebook video source was found. Some Facebook streams require page-specific player metadata or authenticated access."
                    ]
            };
        }

        return {
            detect: detect,
            isFacebookHost: isFacebookHost,
            rankCandidates: rankCandidates
        };
    }

    return {
        createFacebookAdapter: createFacebookAdapter,
        isFacebookHost: isFacebookHost,
        rankCandidates: rankCandidates
    };
});
