/**
 * ESPium Media Detector - MIME Utils
 */

(function (root, factory) {
    "use strict";

    const api = factory();

    if (typeof module === "object" && module.exports) {
        module.exports = api;
    }

    root.Espium = root.Espium || {};
    root.Espium.MimeUtils = api;

})(typeof globalThis !== "undefined" ? globalThis : this, function () {
    "use strict";

    const MIME_TYPES = Object.freeze({
        "mp4": "video/mp4",
        "m4v": "video/x-m4v",
        "webm": "video/webm",
        "mkv": "video/x-matroska",
        "mov": "video/quicktime",
        "avi": "video/x-msvideo",
        "mpeg": "video/mpeg",
        "mpg": "video/mpeg",
        "ts": "video/mp2t",
        "3gp": "video/3gpp",
        "ogv": "video/ogg",

        "mp3": "audio/mpeg",
        "m4a": "audio/mp4",
        "aac": "audio/aac",
        "wav": "audio/wav",
        "ogg": "audio/ogg",
        "oga": "audio/ogg",
        "opus": "audio/opus",
        "flac": "audio/flac",
        "weba": "audio/webm",

        "m3u8": "application/vnd.apple.mpegurl",
        "m3u": "application/vnd.apple.mpegurl",
        "mpd": "application/dash+xml",

        "jpg": "image/jpeg",
        "jpeg": "image/jpeg",
        "png": "image/png",
        "gif": "image/gif",
        "webp": "image/webp",
        "avif": "image/avif",
        "svg": "image/svg+xml"
    });

    const MIME_EXTENSIONS = Object.freeze({
        "video/mp4": "mp4",
        "video/x-m4v": "m4v",
        "video/webm": "webm",
        "video/x-matroska": "mkv",
        "video/quicktime": "mov",
        "video/x-msvideo": "avi",
        "video/mpeg": "mpeg",
        "video/mp2t": "ts",
        "video/3gpp": "3gp",
        "video/ogg": "ogv",

        "audio/mpeg": "mp3",
        "audio/mp4": "m4a",
        "audio/aac": "aac",
        "audio/wav": "wav",
        "audio/x-wav": "wav",
        "audio/ogg": "ogg",
        "audio/opus": "opus",
        "audio/flac": "flac",
        "audio/webm": "weba",

        "application/vnd.apple.mpegurl": "m3u8",
        "application/x-mpegurl": "m3u8",
        "audio/mpegurl": "m3u8",
        "audio/x-mpegurl": "m3u8",
        "application/dash+xml": "mpd"
    });

    const MANIFEST_MIMES = new Set([
        "application/vnd.apple.mpegurl",
        "application/x-mpegurl",
        "audio/mpegurl",
        "audio/x-mpegurl",
        "application/dash+xml"
    ]);

    const GENERIC_MIMES = new Set([
        "",
        "application/octet-stream",
        "binary/octet-stream",
        "application/binary",
        "application/unknown"
    ]);

    function normalizeMimeType(value) {
        if (!value || typeof value !== "string") {
            return "";
        }

        return value
            .split(";")[0]
            .trim()
            .toLowerCase();
    }

    function parseContentType(value) {
        if (!value || typeof value !== "string") {
            return {
                mimeType: "",
                parameters: {}
            };
        }

        const parts = value.split(";");
        const mimeType = normalizeMimeType(parts.shift());

        const parameters = {};

        parts.forEach(function (part) {
            const separator = part.indexOf("=");

            if (separator <= 0) {
                return;
            }

            const key = part
                .slice(0, separator)
                .trim()
                .toLowerCase();

            const parameterValue = part
                .slice(separator + 1)
                .trim()
                .replace(/^["']|["']$/g, "");

            if (key) {
                parameters[key] = parameterValue;
            }
        });

        return {
            mimeType: mimeType,
            parameters: parameters
        };
    }

    function getExtensionFromUrl(url) {
        if (!url || typeof url !== "string") {
            return "";
        }

        try {
            const parsed = new URL(
                url,
                "https://espium.invalid"
            );

            const pathname = parsed.pathname;

            const match = pathname.match(
                /\.([a-zA-Z0-9]{1,10})$/
            );

            return match
                ? match[1].toLowerCase()
                : "";
        } catch (_) {
            return "";
        }
    }

    function getMimeFromExtension(extension) {
        if (!extension || typeof extension !== "string") {
            return "";
        }

        const normalized = extension
            .trim()
            .toLowerCase()
            .replace(/^\./, "");

        return MIME_TYPES[normalized] || "";
    }

    function getExtensionFromMime(mimeType) {
        const mime = normalizeMimeType(mimeType);

        return MIME_EXTENSIONS[mime] || "";
    }

    function getMimeFromUrl(url) {
        const extension = getExtensionFromUrl(url);

        return getMimeFromExtension(extension);
    }

    function classifyMime(mimeType, options) {
        const settings = options || {};
        const mime = normalizeMimeType(mimeType);

        if (!mime || GENERIC_MIMES.has(mime)) {
            return {
                category: "unknown",
                mimeType: mime,
                isMedia: false,
                isManifest: false,
                isGeneric: true
            };
        }

        if (MANIFEST_MIMES.has(mime)) {
            return {
                category: "manifest",
                mimeType: mime,
                isMedia: true,
                isManifest: true,
                manifestType: mime.includes("dash")
                    ? "dash"
                    : "hls",
                isGeneric: false
            };
        }

        if (mime.startsWith("video/")) {
            return {
                category: "video",
                mimeType: mime,
                isMedia: true,
                isManifest: false,
                isGeneric: false
            };
        }

        if (mime.startsWith("audio/")) {
            return {
                category: "audio",
                mimeType: mime,
                isMedia: true,
                isManifest: false,
                isGeneric: false
            };
        }

        if (
            settings.includeImages === true &&
            mime.startsWith("image/")
        ) {
            return {
                category: "image",
                mimeType: mime,
                isMedia: false,
                isManifest: false,
                isGeneric: false
            };
        }

        return {
            category: "other",
            mimeType: mime,
            isMedia: false,
            isManifest: false,
            isGeneric: false
        };
    }

    function detectMediaType(input) {
        const value = input || {};

        const mime = normalizeMimeType(
            value.mimeType ||
            value.mime ||
            value.contentType
        );

        const url = value.url || value.src || "";

        const extension = getExtensionFromUrl(url);

        const mimeClassification = classifyMime(mime);

        if (
            mimeClassification.category !== "unknown"
        ) {
            return Object.assign(
                {},
                mimeClassification,
                {
                    extension: extension,
                    source: "mime"
                }
            );
        }

        const extensionMime = getMimeFromExtension(
            extension
        );

        if (extensionMime) {
            return Object.assign(
                {},
                classifyMime(extensionMime),
                {
                    extension: extension,
                    source: "extension"
                }
            );
        }

        return {
            category: "unknown",
            mimeType: "",
            extension: extension,
            isMedia: false,
            isManifest: false,
            source: "unknown"
        };
    }

    function isVideoMime(mimeType) {
        return classifyMime(mimeType).category === "video";
    }

    function isAudioMime(mimeType) {
        return classifyMime(mimeType).category === "audio";
    }

    function isManifestMime(mimeType) {
        return MANIFEST_MIMES.has(
            normalizeMimeType(mimeType)
        );
    }

    function isImageMime(mimeType) {
        return normalizeMimeType(mimeType)
            .startsWith("image/");
    }

    function isGenericMime(mimeType) {
        return GENERIC_MIMES.has(
            normalizeMimeType(mimeType)
        );
    }

    function getCodecParameters(mimeType) {
        const parsed = parseContentType(mimeType);

        const rawCodecs = parsed.parameters.codecs;

        if (!rawCodecs) {
            return [];
        }

        return rawCodecs
            .split(",")
            .map(function (codec) {
                return codec.trim();
            })
            .filter(Boolean);
    }

    function getContainerFromMime(mimeType) {
        const mime = normalizeMimeType(mimeType);

        if (
            mime === "video/mp4" ||
            mime === "audio/mp4" ||
            mime === "application/mp4"
        ) {
            return "mp4";
        }

        if (
            mime === "video/webm" ||
            mime === "audio/webm"
        ) {
            return "webm";
        }

        if (mime === "video/x-matroska") {
            return "matroska";
        }

        if (
            mime === "application/vnd.apple.mpegurl" ||
            mime === "application/x-mpegurl" ||
            mime === "audio/mpegurl" ||
            mime === "audio/x-mpegurl"
        ) {
            return "hls";
        }

        if (mime === "application/dash+xml") {
            return "dash";
        }

        if (mime === "audio/mpeg") {
            return "mp3";
        }

        return "unknown";
    }

    function compareMimeAndExtension(mimeType, url) {
        const mime = normalizeMimeType(mimeType);
        const extension = getExtensionFromUrl(url);

        const extensionMime = getMimeFromExtension(
            extension
        );

        if (!mime || !extension) {
            return {
                matches: null,
                mimeType: mime,
                extension: extension,
                extensionMime: extensionMime
            };
        }

        if (!extensionMime) {
            return {
                matches: null,
                mimeType: mime,
                extension: extension,
                extensionMime: ""
            };
        }

        const matches = mime === extensionMime;

        return {
            matches: matches,
            mimeType: mime,
            extension: extension,
            extensionMime: extensionMime
        };
    }

    function getSuggestedExtension(mimeType, fallback) {
        return getExtensionFromMime(mimeType) ||
            String(fallback || "").replace(/^\./, "");
    }

    return Object.freeze({
        MIME_TYPES: MIME_TYPES,
        MIME_EXTENSIONS: MIME_EXTENSIONS,
        MANIFEST_MIMES: MANIFEST_MIMES,

        normalizeMimeType: normalizeMimeType,
        parseContentType: parseContentType,

        getExtensionFromUrl: getExtensionFromUrl,
        getMimeFromExtension: getMimeFromExtension,
        getExtensionFromMime: getExtensionFromMime,
        getMimeFromUrl: getMimeFromUrl,

        classifyMime: classifyMime,
        detectMediaType: detectMediaType,

        isVideoMime: isVideoMime,
        isAudioMime: isAudioMime,
        isManifestMime: isManifestMime,
        isImageMime: isImageMime,
        isGenericMime: isGenericMime,

        getCodecParameters: getCodecParameters,
        getContainerFromMime: getContainerFromMime,
        compareMimeAndExtension: compareMimeAndExtension,
        getSuggestedExtension: getSuggestedExtension
    });
});
