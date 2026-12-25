/**
 * ESPium Media Detector - Media Normalizer
 */

/*
 * Espium Universal Media Engine
 * Core Module: Media Normalizer
 * Version: 1.0.0
 *
 * Responsibilities:
 * - Normalize observations from network, player, manifest and platform adapters.
 * - Standardize URL, MIME, format, codec and stream metadata.
 * - Preserve exact signed URLs.
 * - Interpret only explicit technical metadata.
 * - Keep unknown values null instead of guessing.
 * - Preserve field-level provenance.
 * - Delegate final schema validation to MediaModel.
 *
 * Dependencies:
 *   core/media_model.js
 *
 * Optional:
 *   No dependency on media_registry.js or media_deduplicator.js.
 *
 * CommonJS:
 *   const Normalizer = require("./media_normalizer.js");
 *
 * Browser:
 *   Espium.MediaNormalizer
 *   EspiumMediaNormalizer
 */
(function universalMediaNormalizer(root, factory) {
  "use strict";

  const api = factory(root);

  if (typeof module === "object" && module && module.exports) {
    module.exports = api;
  }

  if (root) {
    root.EspiumMediaNormalizer = api;
    root.Espium = root.Espium || {};
    root.Espium.MediaNormalizer = api;
    root.Espium.normalizeMedia = api.normalize;
  }
})(
  typeof globalThis !== "undefined" ? globalThis : this,
  function createMediaNormalizerModule(root) {
    "use strict";

    const VERSION = "1.0.0";

    const LIMITS = Object.freeze({
      MAX_URL_LENGTH: 16384,
      MAX_TEXT_LENGTH: 1024,
      MAX_ID_LENGTH: 256,
      MAX_CODEC_LENGTH: 256,
      MAX_BATCH_SIZE: 1000,
      MAX_WARNINGS: 32,
      MAX_WIDTH: 16384,
      MAX_HEIGHT: 16384,
      MAX_FPS: 1000,
      MAX_BITRATE: 1000000000000,
      MAX_SIZE_BYTES: Number.MAX_SAFE_INTEGER,
      MAX_DURATION_SECONDS: 604800,
      MAX_CHANNELS: 64,
      MAX_SAMPLE_RATE: 768000
    });

    // --------------------------------------------------
    // CANONICAL FORMAT MAP
    // --------------------------------------------------

    const FORMAT = Object.freeze({
      MP4: "MP4",
      M4V: "M4V",
      WEBM: "WEBM",
      MKV: "MKV",
      MOV: "MOV",
      AVI: "AVI",
      THREE_GP: "3GP",
      THREE_G2: "3G2",
      MPEG: "MPEG",
      MPG: "MPG",
      OGV: "OGV",
      FLV: "FLV",
      WMV: "WMV",
      TS: "TS",
      M2TS: "M2TS",

      HLS: "HLS",
      DASH: "DASH",

      MP3: "MP3",
      M4A: "M4A",
      AAC: "AAC",
      OGG: "OGG",
      OGA: "OGA",
      FLAC: "FLAC",
      WAV: "WAV",

      M4S: "M4S"
    });

    const EXTENSION_FORMATS = Object.freeze({
      mp4: FORMAT.MP4,
      m4v: FORMAT.M4V,
      webm: FORMAT.WEBM,
      mkv: FORMAT.MKV,
      mov: FORMAT.MOV,
      avi: FORMAT.AVI,
      "3gp": FORMAT.THREE_GP,
      "3g2": FORMAT.THREE_G2,
      mpg: FORMAT.MPG,
      mpeg: FORMAT.MPEG,
      mpe: FORMAT.MPEG,
      mpv: FORMAT.MPEG,
      ogv: FORMAT.OGV,
      ogx: FORMAT.OGV,
      flv: FORMAT.FLV,
      wmv: FORMAT.WMV,
      ts: FORMAT.TS,
      m2ts: FORMAT.M2TS,
      m3u8: FORMAT.HLS,
      mpd: FORMAT.DASH,
      mp3: FORMAT.MP3,
      m4a: FORMAT.M4A,
      aac: FORMAT.AAC,
      ogg: FORMAT.OGG,
      oga: FORMAT.OGA,
      flac: FORMAT.FLAC,
      wav: FORMAT.WAV,
      m4s: FORMAT.M4S
    });

    const MIME_FORMATS = Object.freeze({
      "video/mp4": FORMAT.MP4,
      "application/mp4": FORMAT.MP4,
      "video/x-m4v": FORMAT.M4V,
      "video/webm": FORMAT.WEBM,
      "audio/webm": FORMAT.WEBM,
      "video/x-matroska": FORMAT.MKV,
      "video/matroska": FORMAT.MKV,
      "video/quicktime": FORMAT.MOV,
      "video/x-msvideo": FORMAT.AVI,
      "video/avi": FORMAT.AVI,
      "video/3gpp": FORMAT.THREE_GP,
      "video/3gpp2": FORMAT.THREE_G2,
      "video/mpeg": FORMAT.MPEG,
      "video/ogg": FORMAT.OGV,
      "audio/ogg": FORMAT.OGG,
      "application/ogg": FORMAT.OGG,
      "video/x-flv": FORMAT.FLV,
      "video/x-ms-wmv": FORMAT.WMV,
      "video/mp2t": FORMAT.TS,

      "application/vnd.apple.mpegurl": FORMAT.HLS,
      "application/x-mpegurl": FORMAT.HLS,
      "application/dash+xml": FORMAT.DASH,

      "audio/mpeg": FORMAT.MP3,
      "audio/mp3": FORMAT.MP3,
      "audio/aac": FORMAT.AAC,
      "audio/flac": FORMAT.FLAC,
      "audio/x-flac": FORMAT.FLAC,
      "audio/wav": FORMAT.WAV,
      "audio/x-wav": FORMAT.WAV,
      "audio/x-m4a": FORMAT.M4A
    });

    const SOURCE_ALIASES = Object.freeze({
      "network-response": "network",
      webrequest: "network",
      "web-request": "network",
      html5: "dom",
      video: "dom",
      "video-element": "dom",
      "audio-element": "dom",
      "player-config": "player",
      "player-metadata": "player",
      "hls-manifest": "manifest",
      "dash-manifest": "manifest",
      facebook: "platform",
      instagram: "platform",
      tiktok: "platform",
      vimeo: "platform",
      reddit: "platform",
      twitter: "platform",
      x: "platform"
    });

    const FORMAT_ALIASES = Object.freeze({
      "M3U8": "HLS",
      "MPD": "DASH",
      "MATROSKA": "MKV",
      "X-MATROSKA": "MKV",
      "QUICKTIME": "MOV",
      "MPEG-TS": "TS",
      "MPEGTS": "TS",
      "MPEG AUDIO": "MP3",
      "WAVE": "WAV",
      "X-FLAC": "FLAC",
      "X-WAV": "WAV"
    });

    const PROTECTION_ALIASES = Object.freeze({
      drm: "protected",
      encrypted: "protected",
      protected: "protected",
      clear: "clear",
      none: "clear",
      unprotected: "clear",
      checking: "checking",
      pending: "checking",
      unknown: "unknown"
    });

    const VIDEO_CODEC_PREFIXES = Object.freeze([
      "avc1",
      "avc3",
      "vp8",
      "vp9",
      "vp09",
      "av01",
      "hev1",
      "hvc1",
      "theora"
    ]);

    const AUDIO_CODEC_PREFIXES = Object.freeze([
      "mp4a",
      "aac",
      "opus",
      "vorbis",
      "mp3",
      "flac",
      "ac-3",
      "ec-3",
      "alac"
    ]);

    // --------------------------------------------------
    // BASIC HELPERS
    // --------------------------------------------------

    function isObject(value) {
      return value !== null &&
        typeof value === "object" &&
        !Array.isArray(value);
    }

    function hasValue(value) {
      return value !== null &&
        value !== undefined &&
        value !== "";
    }

    function firstDefined(...values) {
      for (const value of values) {
        if (hasValue(value)) return value;
      }

      return null;
    }

    function safeText(value, maxLength) {
      if (!hasValue(value)) return null;

      const text = String(value)
        .replace(/[\u0000-\u001F\u007F]/g, " ")
        .trim();

      if (!text) return null;

      return text.length > maxLength
        ? text.slice(0, maxLength)
        : text;
    }

    function positiveNumber(value, max) {
      if (!hasValue(value)) return null;

      const number = typeof value === "number"
        ? value
        : Number(value);

      if (
        !Number.isFinite(number) ||
        number <= 0 ||
        number > max
      ) {
        return null;
      }

      return number;
    }

    function positiveInteger(value, max) {
      const number = positiveNumber(value, max);

      if (number === null) return null;

      return Number.isSafeInteger(number)
        ? number
        : null;
    }

    function safeBoolean(value) {
      return typeof value === "boolean"
        ? value
        : null;
    }

    function addWarning(warnings, warning) {
      if (
        typeof warning === "string" &&
        warning &&
        !warnings.includes(warning) &&
        warnings.length < LIMITS.MAX_WARNINGS
      ) {
        warnings.push(warning);
      }
    }

    // --------------------------------------------------
    // MODEL DEPENDENCY
    // --------------------------------------------------

    function resolveModel(explicitModel) {
      if (
        explicitModel &&
        typeof explicitModel.normalize === "function"
      ) {
        return explicitModel;
      }

      const globalModel =
        root?.Espium?.MediaModel ||
        root?.EspiumMediaModel;

      if (
        globalModel &&
        typeof globalModel.normalize === "function"
      ) {
        return globalModel;
      }

      if (typeof require === "function") {
        try {
          const model = require("./media_model.js");

          if (typeof model?.normalize === "function") {
            return model;
          }
        } catch (_) {}
      }

      throw new Error(
        "MediaNormalizer requires core/media_model.js. Load the model first or pass options.model."
      );
    }

    // --------------------------------------------------
    // INPUT SHAPE ADAPTER
    // --------------------------------------------------

    function flattenInput(input) {
      if (!isObject(input)) {
        throw new TypeError(
          "MediaNormalizer expects a media object."
        );
      }

      const nested = [
        input.media,
        input.stream,
        input.representation,
        input.formatInfo
      ].filter(isObject);

      const result = {};

      // Nested metadata provides defaults. Top-level values take precedence.
      for (const item of nested) {
        Object.assign(result, item);
      }

      Object.assign(result, input);

      return result;
    }

    function getUrl(input) {
      return firstDefined(
        input.url,
        input.rawUrl,
        input.sourceUrl,
        input.directUrl,
        input.src,
        input.fileUrl,
        input.manifestUrl
      );
    }

    // --------------------------------------------------
    // URL HANDLING
    // --------------------------------------------------

    function validateUrl(raw) {
      const url = safeText(raw, LIMITS.MAX_URL_LENGTH);

      if (!url || url.length >= LIMITS.MAX_URL_LENGTH) {
        throw new TypeError(
          "Missing or oversized media URL."
        );
      }

      let parsed;

      try {
        parsed = new URL(url);
      } catch (_) {
        throw new TypeError(
          "Media URL must be an absolute URL."
        );
      }

      const protocol = parsed.protocol.toLowerCase();

      if (
        protocol !== "https:" &&
        protocol !== "http:" &&
        protocol !== "blob:"
      ) {
        throw new TypeError(
          "Unsupported media URL protocol."
        );
      }

      if (
        (protocol === "https:" || protocol === "http:") &&
        !parsed.hostname
      ) {
        throw new TypeError(
          "Media URL has no hostname."
        );
      }

      return {
        url,
        parsed,
        protocol
      };
    }

    function getExtension(parsed) {
      const path = parsed.pathname || "";
      const name = path.split("/").pop() || "";
      const match = /\.([a-z0-9]{1,8})$/i.exec(name);

      return match ? match[1].toLowerCase() : null;
    }

    // --------------------------------------------------
    // MIME / FORMAT NORMALIZATION
    // --------------------------------------------------

    function normalizeMime(value) {
      const raw = safeText(value, 256);

      if (!raw) return null;

      const mime = raw
        .split(";", 1)[0]
        .trim()
        .toLowerCase();

      if (
        mime === "application/octet-stream" ||
        mime === "binary/octet-stream" ||
        mime === "application/binary"
      ) {
        return null;
      }

      if (
        mime.startsWith("image/") ||
        mime.startsWith("text/") ||
        mime.startsWith("font/")
      ) {
        return null;
      }

      if (
        !/^(?:video\/[a-z0-9.+-]+|audio\/[a-z0-9.+-]+|application\/(?:vnd\.apple\.mpegurl|x-mpegurl|dash\+xml|mp4|ogg))$/i.test(mime)
      ) {
        return null;
      }

      return mime;
    }

    function normalizeFormat(value) {
      const raw = safeText(value, 64);

      if (!raw) return null;

      const upper = raw.toUpperCase();

      const aliases = FORMAT_ALIASES[upper] || upper;

      return Object.values(FORMAT).includes(aliases)
        ? aliases
        : null;
    }

    function resolveFormat(input, parsed, mime, warnings) {
      const explicit = normalizeFormat(
        firstDefined(
          input.format,
          input.containerFormat,
          input.fileFormat
        )
      );

      if (hasValue(input.format) && !explicit) {
        addWarning(warnings, "explicit_format_unrecognized");
      }

      if (explicit) return explicit;

      if (mime && MIME_FORMATS[mime]) {
        return MIME_FORMATS[mime];
      }

      const extension = getExtension(parsed);

      if (extension && EXTENSION_FORMATS[extension]) {
        return EXTENSION_FORMATS[extension];
      }

      if (parsed.protocol === "blob:") {
        addWarning(warnings, "blob_container_unknown");
      }

      return null;
    }

    // --------------------------------------------------
    // SOURCE / PLATFORM
    // --------------------------------------------------

    function normalizeSource(value) {
      const raw = safeText(value || "unknown", 64)
        .toLowerCase();

      return SOURCE_ALIASES[raw] || raw || "unknown";
    }

    function detectPlatform(input, pageUrl, mediaUrl) {
      const explicit = safeText(
        input.platform || input.sourcePlatform,
        64
      );

      if (explicit) {
        return explicit.toLowerCase();
      }

      const candidates = [pageUrl, mediaUrl];

      for (const candidate of candidates) {
        if (!candidate) continue;

        let hostname;

        try {
          hostname = new URL(candidate).hostname
            .toLowerCase()
            .replace(/^www\./, "");
        } catch (_) {
          continue;
        }

        if (
          hostname === "facebook.com" ||
          hostname.endsWith(".facebook.com") ||
          hostname === "fb.watch"
        ) return "facebook";

        if (
          hostname === "instagram.com" ||
          hostname.endsWith(".instagram.com")
        ) return "instagram";

        if (
          hostname === "tiktok.com" ||
          hostname.endsWith(".tiktok.com")
        ) return "tiktok";

        if (
          hostname === "vimeo.com" ||
          hostname.endsWith(".vimeo.com")
        ) return "vimeo";

        if (
          hostname === "reddit.com" ||
          hostname.endsWith(".reddit.com") ||
          hostname === "redd.it"
        ) return "reddit";

        if (
          hostname === "x.com" ||
          hostname.endsWith(".x.com") ||
          hostname === "twitter.com" ||
          hostname.endsWith(".twitter.com")
        ) return "x";
      }

      return "generic";
    }

    // --------------------------------------------------
    // EXPLICIT RESOLUTION PARSING
    // --------------------------------------------------

    function parseResolutionLabel(value) {
      const text = safeText(value, 128);

      if (!text) {
        return {
          width: null,
          height: null,
          fps: null
        };
      }

      // Example: 1920x1080, 1920×1080.
      const dimensions =
        /(?:^|\D)(\d{2,5})\s*[x×]\s*(\d{2,5})(?:\D|$)/i.exec(text);

      if (dimensions) {
        const width = positiveInteger(
          dimensions[1],
          LIMITS.MAX_WIDTH
        );

        const height = positiveInteger(
          dimensions[2],
          LIMITS.MAX_HEIGHT
        );

        return {
          width,
          height,
          fps: parseFpsLabel(text)
        };
      }

      // Example: 1080p, 720p60, 1080p 60fps.
      const quality =
        /(?:^|\D)(\d{2,5})\s*p(?:\s*(\d{2,3})\s*(?:fps)?\b)?/i.exec(text);

      if (quality) {
        return {
          width: null,
          height: positiveInteger(
            quality[1],
            LIMITS.MAX_HEIGHT
          ),
          fps: quality[2]
            ? positiveNumber(quality[2], LIMITS.MAX_FPS)
            : parseFpsLabel(text)
        };
      }

      // Labels such as HD, Full HD, 2K and 4K are not converted
      // to fabricated dimensions. The actual dimensions remain unknown.
      return {
        width: null,
        height: null,
        fps: parseFpsLabel(text)
      };
    }

    function parseFpsLabel(value) {
      const text = String(value || "");

      const match =
        /(?:^|\D)(\d{2,3}(?:\.\d+)?)\s*(?:fps|frame(?:s)?\/s)\b/i.exec(text);

      if (!match) {
        return null;
      }

      return positiveNumber(
        match[1],
        LIMITS.MAX_FPS
      );
    }

    function resolveDimensions(input) {
      const explicitWidth = positiveInteger(
        input.width,
        LIMITS.MAX_WIDTH
      );

      const explicitHeight = positiveInteger(
        input.height,
        LIMITS.MAX_HEIGHT
      );

      const label = firstDefined(
        input.resolution,
        input.qualityLabel,
        input.quality,
        input.videoQuality,
        input.displayResolution
      );

      const parsed = parseResolutionLabel(label);

      return {
        width: explicitWidth || parsed.width,
        height: explicitHeight || parsed.height,
        fps: positiveNumber(
          firstDefined(
            input.fps,
            input.frameRate,
            input.framesPerSecond
          ),
          LIMITS.MAX_FPS
        ) || parsed.fps
      };
    }

    // --------------------------------------------------
    // BITRATE NORMALIZATION
    // --------------------------------------------------

    function resolveBitrate(input) {
      const explicitlyBps = positiveNumber(
        firstDefined(
          input.bitrateBps,
          input.bandwidthBps,
          input.averageBitrateBps,
          input.bitrate
        ),
        LIMITS.MAX_BITRATE
      );

      if (explicitlyBps !== null) {
        return explicitlyBps;
      }

      // Convert only explicitly labelled Kbps fields.
      const explicitlyKbps = positiveNumber(
        firstDefined(
          input.bitrateKbps,
          input.bandwidthKbps,
          input.averageBitrateKbps
        ),
        LIMITS.MAX_BITRATE / 1000
      );

      if (explicitlyKbps !== null) {
        return explicitlyKbps * 1000;
      }

      // HLS BANDWIDTH and AVERAGE-BANDWIDTH values are in bits per second.
      const manifestBandwidth = positiveNumber(
        input.bandwidth,
        LIMITS.MAX_BITRATE
      );

      if (manifestBandwidth !== null) {
        return manifestBandwidth;
      }

      return null;
    }

    // --------------------------------------------------
    // CODEC NORMALIZATION
    // --------------------------------------------------

    function normalizeCodec(value) {
      return safeText(
        value,
        LIMITS.MAX_CODEC_LENGTH
      )?.toLowerCase() || null;
    }

    function parseCodecList(value) {
      if (!hasValue(value)) {
        return {
          codecString: null,
          videoCodec: null,
          audioCodec: null
        };
      }

      const raw = safeText(
        value,
        LIMITS.MAX_CODEC_LENGTH
      );

      if (!raw) {
        return {
          codecString: null,
          videoCodec: null,
          audioCodec: null
        };
      }

      const codecs = raw
        .split(",")
        .map(item => item.trim().toLowerCase())
        .filter(Boolean);

      let videoCodec = null;
      let audioCodec = null;

      for (const codec of codecs) {
        const prefix = codec.split(".")[0];

        if (
          !videoCodec &&
          VIDEO_CODEC_PREFIXES.includes(prefix)
        ) {
          videoCodec = codec;
          continue;
        }

        if (
          !audioCodec &&
          AUDIO_CODEC_PREFIXES.includes(prefix)
        ) {
          audioCodec = codec;
        }
      }

      return {
        codecString: raw,
        videoCodec,
        audioCodec
      };
    }

    // --------------------------------------------------
    // TRACK NORMALIZATION
    // --------------------------------------------------

    function normalizeTrackType(value) {
      const raw = safeText(value, 64)?.toLowerCase();

      if (!raw) return null;

      const aliases = {
        audio: "audio",
        "audio-only": "audio",
        audioonly: "audio",
        video: "video",
        "video-only": "video",
        videoonly: "video",
        combined: "combined",
        muxed: "combined",
        "audio-video": "combined",
        audiovisual: "combined"
      };

      return aliases[raw] || null;
    }

    function resolveTrackInfo(input, mime) {
      const explicitVideo = safeBoolean(
        firstDefined(input.hasVideo, input.videoTrack)
      );

      const explicitAudio = safeBoolean(
        firstDefined(input.hasAudio, input.audioTrack)
      );

      const explicitType = normalizeTrackType(
        firstDefined(input.streamType, input.trackType, input.type)
      );

      let hasVideo = explicitVideo;
      let hasAudio = explicitAudio;

      if (mime?.startsWith("video/")) {
        if (hasVideo === null) hasVideo = true;
      }

      if (mime?.startsWith("audio/")) {
        if (hasAudio === null) hasAudio = true;
        if (hasVideo === null) hasVideo = false;
      }

      if (explicitType === "video") {
        hasVideo = true;
        if (hasAudio === null) hasAudio = false;
      } else if (explicitType === "audio") {
        hasAudio = true;
        if (hasVideo === null) hasVideo = false;
      } else if (explicitType === "combined") {
        hasVideo = true;
        hasAudio = true;
      }

      let streamType = explicitType;

      if (!streamType) {
        if (hasVideo === true && hasAudio === true) {
          streamType = "combined";
        } else if (hasVideo === true && hasAudio === false) {
          streamType = "video";
        } else if (hasVideo === false && hasAudio === true) {
          streamType = "audio";
        } else {
          streamType = "unknown";
        }
      }

      return {
        hasVideo,
        hasAudio,
        streamType,
        trackType: streamType === "unknown"
          ? null
          : streamType
      };
    }

    // --------------------------------------------------
    // SIZE / DURATION
    // --------------------------------------------------

    function resolveSize(input) {
      // contentLength can refer to a partial HTTP range.
      // Only accept it when the source explicitly confirms it is total size.
      const direct = positiveNumber(
        firstDefined(
          input.sizeBytes,
          input.totalBytes,
          input.fileSizeBytes
        ),
        LIMITS.MAX_SIZE_BYTES
      );

      if (direct !== null) {
        return Number.isSafeInteger(direct) ? direct : null;
      }

      if (input.contentLengthIsTotal === true) {
        const contentLength = positiveNumber(
          input.contentLength,
          LIMITS.MAX_SIZE_BYTES
        );

        return contentLength !== null &&
          Number.isSafeInteger(contentLength)
            ? contentLength
            : null;
      }

      return null;
    }

    function resolveDuration(input) {
      const duration = positiveNumber(
        firstDefined(
          input.durationSeconds,
          input.duration,
          input.videoDuration
        ),
        LIMITS.MAX_DURATION_SECONDS
      );

      return duration;
    }

    // --------------------------------------------------
    // ID / CONTEXT NORMALIZATION
    // --------------------------------------------------

    function normalizeIdentifier(value) {
      return safeText(value, LIMITS.MAX_ID_LENGTH);
    }

    function normalizePageUrl(value) {
      if (!hasValue(value)) return null;

      try {
        const parsed = new URL(String(value));

        if (
          parsed.protocol !== "https:" &&
          parsed.protocol !== "http:"
        ) {
          return null;
        }

        // Keep the page URL as supplied; do not remove query parameters.
        return String(value);
      } catch (_) {
        return null;
      }
    }

    function normalizeContext(input, context) {
      const supplied = isObject(context) ? context : {};

      return {
        tabId: Number.isSafeInteger(
          firstDefined(supplied.tabId, input.tabId)
        ) && Number(
          firstDefined(supplied.tabId, input.tabId)
        ) >= 0
          ? Number(firstDefined(supplied.tabId, input.tabId))
          : null,

        frameId: Number.isSafeInteger(
          firstDefined(supplied.frameId, input.frameId)
        ) && Number(
          firstDefined(supplied.frameId, input.frameId)
        ) >= 0
          ? Number(firstDefined(supplied.frameId, input.frameId))
          : null,

        documentId: normalizeIdentifier(
          firstDefined(supplied.documentId, input.documentId)
        ),

        pageUrl: normalizePageUrl(
          firstDefined(
            supplied.pageUrl,
            input.pageUrl,
            input.documentUrl
          )
        )
      };
    }

    // --------------------------------------------------
    // EXPIRY NORMALIZATION
    // --------------------------------------------------

    function normalizeTimestamp(value) {
      if (!hasValue(value)) return null;

      if (typeof value === "number") {
        return positiveNumber(
          value,
          Number.MAX_SAFE_INTEGER
        );
      }

      // Parse only explicit ISO-like date strings.
      const text = String(value).trim();

      if (!/^\d{4}-\d{2}-\d{2}T/.test(text)) {
        return null;
      }

      const timestamp = Date.parse(text);

      return Number.isFinite(timestamp) && timestamp > 0
        ? timestamp
        : null;
    }

    // --------------------------------------------------
    // FIELD PROVENANCE
    // --------------------------------------------------

    function buildFieldSources(input, source) {
      const result = Object.create(null);

      if (isObject(input.fieldSources)) {
        for (const [field, value] of Object.entries(input.fieldSources)) {
          const normalized = normalizeSource(value);

          if (normalized) {
            result[field] = normalized;
          }
        }
      }

      const tracked = [
        "url",
        "format",
        "mimeType",
        "width",
        "height",
        "fps",
        "bitrate",
        "sizeBytes",
        "durationSeconds",
        "videoCodec",
        "audioCodec",
        "hasVideo",
        "hasAudio",
        "protection",
        "downloadable",
        "videoId",
        "title",
        "language"
      ];

      for (const field of tracked) {
        if (
          !Object.prototype.hasOwnProperty.call(result, field) &&
          hasValue(input[field])
        ) {
          result[field] = source;
        }
      }

      // Also recognize aliases used by the source adapters.
      const aliasFields = {
        format: ["containerFormat", "fileFormat"],
        mimeType: ["mime", "contentType"],
        fps: ["frameRate", "framesPerSecond"],
        bitrate: ["bitrateBps", "bandwidth", "bitrateKbps"],
        sizeBytes: ["totalBytes", "fileSizeBytes"],
        durationSeconds: ["duration", "videoDuration"]
      };

      for (const [canonical, aliases] of Object.entries(aliasFields)) {
        if (result[canonical]) continue;

        if (aliases.some(alias => hasValue(input[alias]))) {
          result[canonical] = source;
        }
      }

      return result;
    }

    // --------------------------------------------------
    // PLATFORM-SPECIFIC FIELD EXTRACTION
    // --------------------------------------------------

    function normalizeProtection(value) {
      if (!hasValue(value)) return "unknown";

      const raw = String(value).trim().toLowerCase();

      return PROTECTION_ALIASES[raw] || "unknown";
    }

    function resolveIdentifiers(input) {
      return {
        itag: normalizeIdentifier(
          firstDefined(input.itag, input.itagId)
        ),

        representationId: normalizeIdentifier(
          firstDefined(
            input.representationId,
            input.representation_id
          )
        ),

        variantId: normalizeIdentifier(
          firstDefined(input.variantId, input.variant_id)
        ),

        trackId: normalizeIdentifier(
          firstDefined(input.trackId, input.track_id)
        ),

        streamId: normalizeIdentifier(
          firstDefined(input.streamId, input.stream_id)
        ),

        formatId: normalizeIdentifier(
          firstDefined(input.formatId, input.format_id)
        ),

        adaptationSetId: normalizeIdentifier(
          firstDefined(
            input.adaptationSetId,
            input.adaptation_set_id
          )
        ),

        videoId: normalizeIdentifier(
          firstDefined(
            input.videoId,
            input.video_id,
            input.mediaId
          )
        ),

        groupId: normalizeIdentifier(
          firstDefined(input.groupId, input.group_id)
        ),

        pairingGroupId: normalizeIdentifier(
          firstDefined(
            input.pairingGroupId,
            input.pairing_group_id
          )
        ),

        audioGroupId: normalizeIdentifier(
          firstDefined(input.audioGroupId, input.audio_group_id)
        ),

        videoGroupId: normalizeIdentifier(
          firstDefined(input.videoGroupId, input.video_group_id)
        ),

        selectionGroupId: normalizeIdentifier(
          firstDefined(
            input.selectionGroupId,
            input.selection_group_id
          )
        )
      };
    }

    // --------------------------------------------------
    // MODEL OUTPUT
    // --------------------------------------------------

    function buildCanonicalInput(input, context, warnings) {
      const urlResult = validateUrl(getUrl(input));
      const url = urlResult.url;
      const parsed = urlResult.parsed;

      const mime = normalizeMime(
        firstDefined(
          input.mimeType,
          input.mime,
          input.contentType
        )
      );

      const format = resolveFormat(
        input,
        parsed,
        mime,
        warnings
      );

      if (!format) {
        addWarning(warnings, "format_unknown");
      }

      const source = normalizeSource(
        firstDefined(
          input.source,
          input.sourceType,
          input.detector,
          input.origin
        )
      );

      const pageUrl = normalizePageUrl(
        firstDefined(
          context?.pageUrl,
          input.pageUrl,
          input.documentUrl
        )
      );

      const platform = normalizePlatformForOutput(
        detectPlatform(input, pageUrl, url)
      );

      const dimensions = resolveDimensions(input);

      const codecList = parseCodecList(
        firstDefined(
          input.codecs,
          input.codecString,
          input.mimeCodecs
        )
      );

      const videoCodec = normalizeCodec(
        firstDefined(input.videoCodec, codecList.videoCodec)
      );

      const audioCodec = normalizeCodec(
        firstDefined(input.audioCodec, codecList.audioCodec)
      );

      const track = resolveTrackInfo(input, mime);

      const kind = resolveKind(input, format, parsed.protocol);

      const protection = normalizeProtection(
        firstDefined(
          input.protection,
          input.drmStatus,
          input.contentProtection
        )
      );

      const downloadable = protection === "protected"
        ? false
        : safeBoolean(input.downloadable);

      const streamType =
        track.streamType;

      if (
        format === FORMAT.HLS ||
        format === FORMAT.DASH
      ) {
        if (kind !== "manifest") {
          addWarning(warnings, "manifest_kind_normalized");
        }
      }

      if (parsed.protocol === "blob:") {
        addWarning(warnings, "blob_url_requires_original_resource_resolution");
      }

      if (
        input.rangedQuery === true ||
        input.isPartialResponse === true ||
        input.statusCode === 206
      ) {
        addWarning(warnings, "range_response_size_not_assumed");
      }

      if (
        input.mime &&
        !mime &&
        input.mime !== "application/octet-stream"
      ) {
        addWarning(warnings, "mime_unrecognized");
      }

      const bitrate = resolveBitrate(input);
      const sizeBytes = resolveSize(input);
      const durationSeconds = resolveDuration(input);

      const identifiers = resolveIdentifiers(input);
      const normalizedContext = normalizeContext(
        input,
        context
      );

      const fieldSources = buildFieldSources(
        input,
        source
      );

      const normalized = {
        url,

        platform,
        source,

        format,
        mimeType: mime,

        container: safeText(
          firstDefined(input.container, format),
          64
        )?.toLowerCase() || null,

        kind,

        streamType,
        trackType: track.trackType,

        width: dimensions.width,
        height: dimensions.height,
        fps: dimensions.fps,

        bitrate,
        averageBitrate: positiveNumber(
          firstDefined(
            input.averageBitrateBps,
            input.averageBitrate
          ),
          LIMITS.MAX_BITRATE
        ),

        bandwidth: positiveNumber(
          input.bandwidth,
          LIMITS.MAX_BITRATE
        ),

        videoCodec,
        audioCodec,

        codecString: codecList.codecString ||
          safeText(input.codecString, LIMITS.MAX_CODEC_LENGTH),

        hasVideo: track.hasVideo,
        hasAudio: track.hasAudio,

        sizeBytes,
        durationSeconds,

        sampleRate: positiveInteger(
          firstDefined(
            input.sampleRate,
            input.audioSampleRate
          ),
          LIMITS.MAX_SAMPLE_RATE
        ),

        channels: positiveInteger(
          firstDefined(
            input.channels,
            input.channelCount
          ),
          LIMITS.MAX_CHANNELS
        ),

        channelLayout: safeText(
          input.channelLayout,
          128
        ),

        language: normalizeLanguage(
          firstDefined(
            input.language,
            input.audioLanguage,
            input.lang
          )
        ),

        ...identifiers,

        title: safeText(
          firstDefined(input.title, input.name),
          LIMITS.MAX_TEXT_LENGTH
        ),

        thumbnailUrl: normalizeThumbnail(
          firstDefined(input.thumbnailUrl, input.thumbnail)
        ),

        protection,
        downloadable,

        availability: resolveAvailability(
          input,
          protection,
          downloadable
        ),

        isLive: safeBoolean(
          firstDefined(input.isLive, input.live)
        ),

        isDefault: safeBoolean(
          firstDefined(input.isDefault, input.default)
        ),

        isForced: safeBoolean(input.isForced),

        isExternalAudio: safeBoolean(
          firstDefined(
            input.isExternalAudio,
            input.externalAudio
          )
        ),

        colorSpace: safeText(
          firstDefined(input.colorSpace, input.color_primaries),
          64
        ),

        dynamicRange: safeText(
          firstDefined(input.dynamicRange, input.hdr),
          64
        ),

        manifestType: format === FORMAT.HLS
          ? "hls"
          : format === FORMAT.DASH
            ? "dash"
            : null,

        manifestIsMaster: safeBoolean(
          firstDefined(
            input.manifestIsMaster,
            input.isMasterPlaylist
          )
        ),

        manifestVariantCount: positiveInteger(
          input.manifestVariantCount,
          100000
        ),

        tabId: normalizedContext.tabId,
        frameId: normalizedContext.frameId,
        documentId: normalizedContext.documentId,
        pageUrl: normalizedContext.pageUrl,

        requiresPageContext: safeBoolean(
          input.requiresPageContext
        ),

        observedAt: normalizeTimestamp(
          firstDefined(
            input.observedAt,
            input.timestamp
          )
        ) || Date.now(),

        expiresAt: normalizeTimestamp(
          firstDefined(
            input.expiresAt,
            input.expiry,
            input.expirationTime
          )
        ),

        fieldSources,

        sources: normalizeSources(input.sources, source),

        externalIds: normalizeExternalIds(input),

        warnings: warnings.slice(0, LIMITS.MAX_WARNINGS)
      };

      return normalized;
    }

    function normalizePlatformForOutput(platform) {
      return safeText(platform || "generic", 64)
        .toLowerCase() || "generic";
    }

    function resolveKind(input, format, protocol) {
      const explicit = safeText(input.kind, 32)?.toLowerCase();

      if (
        ["file", "manifest", "segment", "blob", "stream", "unknown"]
          .includes(explicit)
      ) {
        return explicit;
      }

      if (format === FORMAT.HLS || format === FORMAT.DASH) {
        return "manifest";
      }

      if (format === FORMAT.M4S) {
        return "segment";
      }

      if (protocol === "blob:") {
        return "blob";
      }

      if (format) {
        return "file";
      }

      return "unknown";
    }

    function normalizeLanguage(value) {
      const language = safeText(value, 64);

      return language
        ? language.replace(/_/g, "-").toLowerCase()
        : null;
    }

    function normalizeThumbnail(value) {
      if (!hasValue(value)) return null;

      try {
        const url = new URL(String(value));

        if (
          url.protocol !== "https:" &&
          url.protocol !== "http:"
        ) {
          return null;
        }

        return String(value);
      } catch (_) {
        return null;
      }
    }

    function resolveAvailability(input, protection, downloadable) {
      if (protection === "protected") {
        return "protected";
      }

      const explicit = safeText(
        input.availability,
        32
      )?.toLowerCase();

      const accepted = [
        "unknown",
        "discovered",
        "resolving",
        "ready",
        "unavailable",
        "protected"
      ];

      if (accepted.includes(explicit)) {
        return explicit;
      }

      if (downloadable === true) return "ready";
      if (downloadable === false) return "unavailable";

      return "unknown";
    }

    function normalizeSources(inputSources, source) {
      const result = [source];

      if (Array.isArray(inputSources)) {
        for (const item of inputSources) {
          const normalized = normalizeSource(item);

          if (
            normalized !== "unknown" &&
            !result.includes(normalized)
          ) {
            result.push(normalized);
          }

          if (result.length >= 32) break;
        }
      }

      return result;
    }

    function normalizeExternalIds(input) {
      const result = [];

      for (const value of [
        ...(Array.isArray(input.externalIds) ? input.externalIds : []),
        input.externalId,
        input.sourceId,
        input.providerId
      ]) {
        const id = safeText(value, LIMITS.MAX_ID_LENGTH);

        if (id && !result.includes(id)) {
          result.push(id);
        }

        if (result.length >= 32) break;
      }

      return result;
    }

    // --------------------------------------------------
    // PUBLIC NORMALIZE API
    // --------------------------------------------------

    function normalize(input, context, options) {
      const suppliedOptions = isObject(options)
        ? options
        : {};

      const model = resolveModel(suppliedOptions.model);

      const flattened = flattenInput(input);
      const warnings = [];

      const canonical = buildCanonicalInput(
        flattened,
        context,
        warnings
      );

      // MediaModel owns the final canonical schema and validation.
      const record = model.normalize(canonical, {
        context: {
          tabId: canonical.tabId,
          frameId: canonical.frameId,
          documentId: canonical.documentId,
          pageUrl: canonical.pageUrl
        },
        ...(suppliedOptions.modelOptions || {})
      });

      // Preserve normalization warnings without duplicates.
      const combinedWarnings = Array.isArray(record.warnings)
        ? record.warnings.slice()
        : [];

      for (const warning of warnings) {
        addWarning(combinedWarnings, warning);
      }

      record.warnings = combinedWarnings;
      record.sources = normalizeSources(
        flattened.sources,
        canonical.source
      );

      record.fieldSources = {
        ...canonical.fieldSources,
        ...(record.fieldSources || {})
      };

      if (record.protection === "protected") {
        record.downloadable = false;
        record.availability = "protected";
      }

      return record;
    }

    function safeNormalize(input, context, options) {
      try {
        return {
          valid: true,
          record: normalize(input, context, options),
          errors: [],
          warnings: []
        };
      } catch (error) {
        return {
          valid: false,
          record: null,
          errors: [
            error?.message || "media_normalization_failed"
          ],
          warnings: []
        };
      }
    }

    function normalizeBatch(items, context, options) {
      if (!Array.isArray(items)) {
        return {
          valid: false,
          records: [],
          errors: [
            {
              index: -1,
              message: "Input must be an array."
            }
          ],
          total: 0,
          accepted: 0,
          rejected: 1,
          omitted: 0
        };
      }

      const maxBatchSize = Math.max(
        1,
        Math.min(
          10000,
          Number(options?.maxBatchSize) || LIMITS.MAX_BATCH_SIZE
        )
      );

      const bounded = items.slice(0, maxBatchSize);

      const records = [];
      const errors = [];

      for (let index = 0; index < bounded.length; index += 1) {
        const result = safeNormalize(
          bounded[index],
          context,
          options
        );

        if (result.valid) {
          records.push(result.record);
        } else {
          errors.push({
            index,
            message: result.errors[0]
          });
        }
      }

      const omitted = items.length - bounded.length;

      return {
        valid: errors.length === 0 && omitted === 0,
        records,
        errors,
        total: items.length,
        accepted: records.length,
        rejected: errors.length + omitted,
        omitted
      };
    }

    // --------------------------------------------------
    // UTILITY API
    // --------------------------------------------------

    function detectFormat(input) {
      if (!isObject(input)) return null;

      try {
        const flattened = flattenInput(input);
        const url = getUrl(flattened);

        if (!url) return null;

        const validated = validateUrl(url);

        const mime = normalizeMime(
          firstDefined(
            flattened.mimeType,
            flattened.mime,
            flattened.contentType
          )
        );

        const warnings = [];

        return resolveFormat(
          flattened,
          validated.parsed,
          mime,
          warnings
        );
      } catch (_) {
        return null;
      }
    }

    function getSourcePriority(source) {
      const priorities = {
        unknown: 10,
        dom: 35,
        jsonld: 40,
        network: 65,
        manual: 70,
        manifest: 90,
        player: 95,
        platform: 100
      };

      return priorities[normalizeSource(source)] ?? 45;
    }

    function getCapabilities(record) {
      const item = isObject(record) ? record : {};

      return Object.freeze({
        hasVideo: item.hasVideo === true,
        hasAudio: item.hasAudio === true,

        hasKnownResolution:
          Number(item.width) > 0 ||
          Number(item.height) > 0,

        hasKnownFps: Number(item.fps) > 0,
        hasKnownBitrate: Number(item.bitrate) > 0,
        hasKnownSize: Number(item.sizeBytes) > 0,
        hasKnownDuration: Number(item.durationSeconds) > 0,

        isManifest:
          item.kind === "manifest" ||
          item.format === FORMAT.HLS ||
          item.format === FORMAT.DASH,

        isBlob: item.kind === "blob",
        isProtected: item.protection === "protected",

        isExplicitlyDownloadable:
          item.downloadable === true &&
          item.protection !== "protected"
      });
    }

    // --------------------------------------------------
    // EXPORT
    // --------------------------------------------------

    return Object.freeze({
      VERSION,
      LIMITS,

      FORMAT,

      normalize,
      safeNormalize,
      normalizeBatch,

      normalizeMime,
      normalizeFormat,
      normalizeSource,
      normalizeProtection,

      validateUrl,
      detectFormat,

      parseResolutionLabel,
      parseCodecList,

      getSourcePriority,
      getCapabilities
    });
  }
);
