/**
 * ESPium Media Detector - Media Model
 */

/*
 * Espium Universal Media Engine
 * Core Module: Media Model
 * Version: 1.0.0
 *
 * Responsibilities:
 * - Define a single canonical media-record schema.
 * - Normalize metadata from network, player, manifest and platform adapters.
 * - Validate media URLs, MIME types, formats and technical metadata.
 * - Preserve unknown values instead of inventing specifications.
 * - Preserve exact source URLs, including signed query parameters.
 * - Track metadata provenance and source confidence.
 * - Distinguish direct files, manifests, segments and browser blob resources.
 * - Represent progressive, video-only, audio-only and combined streams.
 * - Provide safe serialization and cloning helpers.
 *
 * This module does NOT:
 * - Discover media.
 * - Parse HLS or DASH manifests.
 * - Download, decrypt or convert media.
 * - Estimate file sizes, bitrates, resolutions or durations.
 *
 * Browser and Node.js compatible.
 * No network, DOM, timer or storage dependencies.
 *
 * CommonJS:
 *   const MediaModel = require("./media_model.js");
 *
 * Browser:
 *   window.Espium.MediaModel
 *   window.EspiumMediaModel
 */
(function universalMediaModel(root, factory) {
  "use strict";

  const api = factory();

  if (typeof module === "object" && module && module.exports) {
    module.exports = api;
  }

  if (root) {
    root.EspiumMediaModel = api;

    root.Espium = root.Espium || {};
    root.Espium.MediaModel = api;
    root.Espium.createMediaRecord = api.create;
  }
})(
  typeof globalThis !== "undefined" ? globalThis : this,
  function createMediaModelModule() {
    "use strict";

    const VERSION = "1.0.0";
    const SCHEMA_VERSION = 1;

    // --------------------------------------------------
    // FORMAT DEFINITIONS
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

      M4S: "M4S",
      UNKNOWN: "UNKNOWN"
    });

    const SUPPORTED_FORMATS = new Set(
      Object.values(FORMAT)
    );

    const FORMAT_ALIASES = Object.freeze({
      "M3U8": "HLS",
      "APPLICATION/VND.APPLE.MPEGURL": "HLS",
      "APPLICATION/X-MPEGURL": "HLS",
      "MPD": "DASH",
      "DASH+XML": "DASH",

      "MP4V": "MP4",
      "MPEG4": "MP4",
      "M4A AUDIO": "M4A",
      "MP4 AUDIO": "MP4",

      "MATROSKA": "MKV",
      "X-MATROSKA": "MKV",
      "QUICKTIME": "MOV",
      "OGG VIDEO": "OGV",

      "3GPP": "3GP",
      "3GPP2": "3G2",

      "MPEG-TS": "TS",
      "MPEGTS": "TS",
      "MPEG-2 TS": "M2TS",

      "MPEG AUDIO": "MP3",
      "X-FLAC": "FLAC",
      "X-WAV": "WAV",
      "WAVE": "WAV"
    });

    const EXTENSION_TO_FORMAT = Object.freeze({
      mp4: "MP4",
      m4v: "M4V",
      webm: "WEBM",
      mkv: "MKV",
      mov: "MOV",
      avi: "AVI",
      "3gp": "3GP",
      "3g2": "3G2",
      mpg: "MPG",
      mpeg: "MPEG",
      mpe: "MPEG",
      mpv: "MPEG",
      ogv: "OGV",
      ogx: "OGV",
      flv: "FLV",
      wmv: "WMV",
      ts: "TS",
      m2ts: "M2TS",

      m3u8: "HLS",
      mpd: "DASH",

      mp3: "MP3",
      m4a: "M4A",
      aac: "AAC",
      ogg: "OGG",
      oga: "OGA",
      flac: "FLAC",
      wav: "WAV",

      m4s: "M4S"
    });

    // --------------------------------------------------
    // MIME DEFINITIONS
    // --------------------------------------------------

    const MIME_TO_FORMAT = Object.freeze({
      "video/mp4": "MP4",
      "application/mp4": "MP4",
      "video/x-m4v": "M4V",
      "video/webm": "WEBM",
      "audio/webm": "WEBM",
      "video/x-matroska": "MKV",
      "video/matroska": "MKV",
      "video/quicktime": "MOV",
      "video/x-msvideo": "AVI",
      "video/avi": "AVI",
      "video/3gpp": "3GP",
      "video/3gpp2": "3G2",
      "video/mpeg": "MPEG",
      "video/ogg": "OGV",
      "audio/ogg": "OGG",
      "application/ogg": "OGG",
      "video/x-flv": "FLV",
      "video/x-ms-wmv": "WMV",
      "video/mp2t": "TS",

      "application/vnd.apple.mpegurl": "HLS",
      "application/x-mpegurl": "HLS",
      "application/dash+xml": "DASH",

      "audio/mpeg": "MP3",
      "audio/mp3": "MP3",
      "audio/aac": "AAC",
      "audio/flac": "FLAC",
      "audio/x-flac": "FLAC",
      "audio/wav": "WAV",
      "audio/x-wav": "WAV",

      "audio/x-m4a": "M4A"
    });

    const VALID_MIME_PATTERN =
      /^(?:video\/[a-z0-9.+-]+|audio\/[a-z0-9.+-]+|application\/(?:vnd\.apple\.mpegurl|x-mpegurl|dash\+xml|mp4|ogg))(?:$)/i;

    const NON_MEDIA_MIME_PATTERN =
      /^(?:text\/|image\/|font\/|application\/(?:json|javascript|xml|pdf|zip|x-www-form-urlencoded))/i;

    // --------------------------------------------------
    // ENUMS
    // --------------------------------------------------

    const SOURCE = Object.freeze({
      NETWORK: "network",
      PLAYER: "player",
      MANIFEST: "manifest",
      PLATFORM: "platform",
      DOM: "dom",
      JSONLD: "jsonld",
      MANUAL: "manual",
      UNKNOWN: "unknown"
    });

    const KIND = Object.freeze({
      FILE: "file",
      MANIFEST: "manifest",
      SEGMENT: "segment",
      BLOB: "blob",
      STREAM: "stream",
      UNKNOWN: "unknown"
    });

    const STREAM_TYPE = Object.freeze({
      COMBINED: "combined",
      VIDEO: "video",
      AUDIO: "audio",
      UNKNOWN: "unknown"
    });

    const PROTECTION = Object.freeze({
      UNKNOWN: "unknown",
      CHECKING: "checking",
      CLEAR: "clear",
      PROTECTED: "protected"
    });

    const AVAILABILITY = Object.freeze({
      UNKNOWN: "unknown",
      DISCOVERED: "discovered",
      RESOLVING: "resolving",
      READY: "ready",
      UNAVAILABLE: "unavailable",
      PROTECTED: "protected"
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

    const PROTECTION_ALIASES = Object.freeze({
      drm: "protected",
      encrypted: "protected",
      protected: "protected",
      clear: "clear",
      unprotected: "clear",
      none: "clear",
      checking: "checking",
      pending: "checking",
      unknown: "unknown"
    });

    // --------------------------------------------------
    // LIMITS
    // --------------------------------------------------

    const LIMITS = Object.freeze({
      URL_LENGTH: 16384,
      TEXT_LENGTH: 1024,
      ID_LENGTH: 256,
      CODEC_LENGTH: 256,
      PLATFORM_LENGTH: 64,
      MAX_WIDTH: 16384,
      MAX_HEIGHT: 16384,
      MAX_FPS: 1000,
      MAX_BITRATE: 1000000000000,
      MAX_SIZE_BYTES: Number.MAX_SAFE_INTEGER,
      MAX_DURATION_SECONDS: 7 * 24 * 60 * 60,
      MAX_SAMPLE_RATE: 768000,
      MAX_CHANNELS: 64,
      MAX_EXTERNAL_IDS: 32,
      MAX_FIELD_SOURCES: 64,
      MAX_WARNINGS: 32
    });

    const FIELD_SOURCE_NAMES = new Set([
      "network",
      "player",
      "manifest",
      "platform",
      "dom",
      "jsonld",
      "manual",
      "unknown"
    ]);

    const FIELD_NAMES = Object.freeze([
      "url",
      "platform",
      "source",
      "format",
      "mimeType",
      "container",
      "kind",
      "streamType",
      "trackType",

      "width",
      "height",
      "fps",
      "bitrate",
      "averageBitrate",
      "bandwidth",

      "videoCodec",
      "audioCodec",
      "codecString",

      "hasVideo",
      "hasAudio",

      "sizeBytes",
      "durationSeconds",

      "sampleRate",
      "channels",
      "channelLayout",
      "language",

      "itag",
      "representationId",
      "variantId",
      "trackId",
      "streamId",
      "formatId",
      "adaptationSetId",

      "groupId",
      "pairingGroupId",
      "audioGroupId",
      "videoGroupId",
      "selectionGroupId",

      "videoId",
      "title",
      "thumbnailUrl",

      "protection",
      "downloadable",
      "availability",

      "isLive",
      "isDefault",
      "isForced",
      "isExternalAudio",

      "colorSpace",
      "dynamicRange",

      "manifestType",
      "manifestIsMaster",
      "manifestVariantCount",

      "tabId",
      "frameId",
      "documentId",
      "pageUrl",

      "requiresPageContext",

      "observedAt",
      "expiresAt"
    ]);

    // --------------------------------------------------
    // BASIC HELPERS
    // --------------------------------------------------

    function isObject(value) {
      return (
        value !== null &&
        typeof value === "object" &&
        !Array.isArray(value)
      );
    }

    function hasValue(value) {
      return (
        value !== null &&
        value !== undefined &&
        value !== ""
      );
    }

    function firstDefined(...values) {
      for (const value of values) {
        if (value !== undefined && value !== null && value !== "") {
          return value;
        }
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

    function safeInteger(value, min, max) {
      if (!hasValue(value)) return null;

      const number = typeof value === "number"
        ? value
        : Number(value);

      if (
        !Number.isSafeInteger(number) ||
        number < min ||
        number > max
      ) {
        return null;
      }

      return number;
    }

    function safePositiveNumber(value, max) {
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

    function safeBoolean(value) {
      return typeof value === "boolean"
        ? value
        : null;
    }

    function normalizeSource(value) {
      const raw = safeText(
        value || SOURCE.UNKNOWN,
        64
      ).toLowerCase();

      return SOURCE_ALIASES[raw] || raw || SOURCE.UNKNOWN;
    }

    function normalizePlatform(value) {
      return (
        safeText(value || "generic", LIMITS.PLATFORM_LENGTH)
          .toLowerCase()
          .replace(/[^a-z0-9._-]/g, "") ||
        "generic"
      );
    }

    function normalizeMimeType(value) {
      const mime = safeText(value, 160);

      if (!mime) return null;

      const normalized = mime
        .split(";", 1)[0]
        .trim()
        .toLowerCase();

      if (
        normalized === "application/octet-stream" ||
        normalized === "binary/octet-stream" ||
        normalized === "application/binary"
      ) {
        return null;
      }

      if (NON_MEDIA_MIME_PATTERN.test(normalized)) {
        return null;
      }

      if (!VALID_MIME_PATTERN.test(normalized)) {
        return null;
      }

      return normalized;
    }

    function normalizeFormat(value) {
      const raw = safeText(value, 64);

      if (!raw) return null;

      const upper = raw.toUpperCase().trim();

      const canonical = FORMAT_ALIASES[upper] || upper;

      return SUPPORTED_FORMATS.has(canonical)
        ? canonical
        : null;
    }

    function normalizeCodec(value) {
      return safeText(value, LIMITS.CODEC_LENGTH)
        ?.toLowerCase() || null;
    }

    function normalizeLanguage(value) {
      const language = safeText(value, 64);

      if (!language) return null;

      return language.replace(/_/g, "-").toLowerCase();
    }

    function normalizeProtection(value) {
      if (!hasValue(value)) return PROTECTION.UNKNOWN;

      const raw = String(value).trim().toLowerCase();

      return PROTECTION_ALIASES[raw] || PROTECTION.UNKNOWN;
    }

    function normalizeAvailability(value) {
      if (!hasValue(value)) return AVAILABILITY.UNKNOWN;

      const normalized = String(value).trim().toLowerCase();

      return Object.values(AVAILABILITY).includes(normalized)
        ? normalized
        : AVAILABILITY.UNKNOWN;
    }

    // --------------------------------------------------
    // URL VALIDATION
    // --------------------------------------------------

    function validateMediaUrl(raw) {
      const errors = [];

      const url = safeText(raw, LIMITS.URL_LENGTH);

      if (!url) {
        return {
          valid: false,
          url: null,
          protocol: null,
          errors: ["missing_url"]
        };
      }

      if (url.length >= LIMITS.URL_LENGTH) {
        return {
          valid: false,
          url: null,
          protocol: null,
          errors: ["url_too_long"]
        };
      }

      let parsed;

      try {
        parsed = new URL(url);
      } catch (_) {
        return {
          valid: false,
          url: null,
          protocol: null,
          errors: ["invalid_absolute_url"]
        };
      }

      const protocol = parsed.protocol.toLowerCase();

      if (
        protocol !== "http:" &&
        protocol !== "https:" &&
        protocol !== "blob:"
      ) {
        errors.push("unsupported_url_scheme");
      }

      if (
        (protocol === "http:" || protocol === "https:") &&
        !parsed.hostname
      ) {
        errors.push("missing_url_hostname");
      }

      if (errors.length > 0) {
        return {
          valid: false,
          url: null,
          protocol,
          errors
        };
      }

      // Preserve the exact original URL. Never strip signed parameters.
      return {
        valid: true,
        url,
        protocol,
        errors: []
      };
    }

    function getPathExtension(url) {
      try {
        const parsed = new URL(url);

        const path = parsed.pathname || "";
        const lastPart = path.split("/").pop() || "";
        const match = /\.([a-z0-9]{1,8})$/i.exec(lastPart);

        return match ? match[1].toLowerCase() : null;
      } catch (_) {
        return null;
      }
    }

    function formatFromExtension(url) {
      const extension = getPathExtension(url);

      return extension
        ? EXTENSION_TO_FORMAT[extension] || null
        : null;
    }

    function formatFromMime(mimeType) {
      if (!mimeType) return null;

      return MIME_TO_FORMAT[mimeType] || null;
    }

    function inferFormat(input, url, mimeType) {
      const explicit = normalizeFormat(input.format);

      if (explicit) return explicit;

      const fromMime = formatFromMime(mimeType);

      if (fromMime) return fromMime;

      return formatFromExtension(url);
    }

    function inferKind(input, format, protocol) {
      const explicit = safeText(input.kind, 32)?.toLowerCase();

      if (explicit && Object.values(KIND).includes(explicit)) {
        return explicit;
      }

      if (format === FORMAT.HLS || format === FORMAT.DASH) {
        return KIND.MANIFEST;
      }

      if (format === FORMAT.M4S) {
        return KIND.SEGMENT;
      }

      if (protocol === "blob:") {
        return KIND.BLOB;
      }

      if (format) {
        return KIND.FILE;
      }

      return KIND.UNKNOWN;
    }

    // --------------------------------------------------
    // STREAM CLASSIFICATION
    // --------------------------------------------------

    function normalizeTrackType(value) {
      const raw = safeText(value, 32)?.toLowerCase();

      if (!raw) return null;

      const aliases = {
        muxed: "combined",
        combined: "combined",
        video: "video",
        audio: "audio",
        text: "text",
        subtitle: "text",
        subtitles: "text"
      };

      return aliases[raw] || null;
    }

    function inferTrackPresence(input, mimeType, trackType) {
      let hasVideo = safeBoolean(input.hasVideo);
      let hasAudio = safeBoolean(input.hasAudio);

      const normalizedType = trackType;

      if (normalizedType === STREAM_TYPE.COMBINED) {
        hasVideo = true;
        hasAudio = true;
      } else if (normalizedType === STREAM_TYPE.VIDEO) {
        hasVideo = true;
        if (hasAudio === null) hasAudio = false;
      } else if (normalizedType === STREAM_TYPE.AUDIO) {
        hasAudio = true;
        if (hasVideo === null) hasVideo = false;
      }

      if (mimeType?.startsWith("video/") && hasVideo === null) {
        hasVideo = true;
      }

      if (mimeType?.startsWith("audio/") && hasAudio === null) {
        hasAudio = true;
      }

      // A video MIME type alone does NOT prove that the stream has audio.
      // A generic video file may be video-only or muxed.

      return { hasVideo, hasAudio };
    }

    function inferStreamType(hasVideo, hasAudio) {
      if (hasVideo === true && hasAudio === true) {
        return STREAM_TYPE.COMBINED;
      }

      if (hasVideo === true && hasAudio === false) {
        return STREAM_TYPE.VIDEO;
      }

      if (hasVideo === false && hasAudio === true) {
        return STREAM_TYPE.AUDIO;
      }

      return STREAM_TYPE.UNKNOWN;
    }

    // --------------------------------------------------
    // PROVENANCE / FIELD SOURCES
    // --------------------------------------------------

    function normalizeFieldSources(input, defaultSource) {
      const result = Object.create(null);

      const supplied = isObject(input.fieldSources)
        ? input.fieldSources
        : {};

      let count = 0;

      for (const [field, source] of Object.entries(supplied)) {
        if (count >= LIMITS.MAX_FIELD_SOURCES) break;

        if (!FIELD_NAMES.includes(field)) continue;

        const normalized = normalizeSource(source);

        if (FIELD_SOURCE_NAMES.has(normalized)) {
          result[field] = normalized;
          count += 1;
        }
      }

      // Mark explicitly supplied fields with their observing source.
      for (const field of FIELD_NAMES) {
        if (count >= LIMITS.MAX_FIELD_SOURCES) break;

        if (
          result[field] ||
          !hasValue(input[field])
        ) {
          continue;
        }

        result[field] = defaultSource;
        count += 1;
      }

      return result;
    }

    function normalizeExternalIds(input) {
      const result = [];
      const values = [];

      if (Array.isArray(input.externalIds)) {
        values.push(...input.externalIds);
      }

      for (const key of [
        "externalId",
        "sourceId",
        "providerId"
      ]) {
        if (hasValue(input[key])) values.push(input[key]);
      }

      for (const value of values) {
        const id = safeText(value, LIMITS.ID_LENGTH);

        if (id && !result.includes(id)) {
          result.push(id);
        }

        if (result.length >= LIMITS.MAX_EXTERNAL_IDS) {
          break;
        }
      }

      return result;
    }

    // --------------------------------------------------
    // METADATA VALIDATION
    // --------------------------------------------------

    function normalizeNumericFields(input) {
      const bitrate = firstDefined(
        input.bitrate,
        input.bandwidth,
        input.averageBitrate,
        input.bitrateBps
      );

      let normalizedBitrate = safePositiveNumber(
        bitrate,
        LIMITS.MAX_BITRATE
      );

      // Conversion is performed only when the input explicitly says kbps.
      if (
        normalizedBitrate === null &&
        hasValue(input.bitrateKbps)
      ) {
        const kbps = safePositiveNumber(
          input.bitrateKbps,
          LIMITS.MAX_BITRATE / 1000
        );

        if (kbps !== null) {
          normalizedBitrate = kbps * 1000;
        }
      }

      return {
        width: safeInteger(
          input.width,
          1,
          LIMITS.MAX_WIDTH
        ),

        height: safeInteger(
          input.height,
          1,
          LIMITS.MAX_HEIGHT
        ),

        fps: safePositiveNumber(
          firstDefined(input.fps, input.frameRate),
          LIMITS.MAX_FPS
        ),

        bitrate: normalizedBitrate,

        averageBitrate: safePositiveNumber(
          input.averageBitrate,
          LIMITS.MAX_BITRATE
        ),

        bandwidth: safePositiveNumber(
          input.bandwidth,
          LIMITS.MAX_BITRATE
        ),

        sizeBytes: safeInteger(
          firstDefined(
            input.sizeBytes,
            input.contentLength
          ),
          1,
          LIMITS.MAX_SIZE_BYTES
        ),

        durationSeconds: safePositiveNumber(
          firstDefined(
            input.durationSeconds,
            input.duration
          ),
          LIMITS.MAX_DURATION_SECONDS
        ),

        sampleRate: safeInteger(
          input.sampleRate,
          1,
          LIMITS.MAX_SAMPLE_RATE
        ),

        channels: safeInteger(
          input.channels,
          1,
          LIMITS.MAX_CHANNELS
        ),

        manifestVariantCount: safeInteger(
          input.manifestVariantCount,
          0,
          100000
        ),

        observedAt: safePositiveNumber(
          input.observedAt,
          Number.MAX_SAFE_INTEGER
        ),

        expiresAt: safePositiveNumber(
          input.expiresAt,
          Number.MAX_SAFE_INTEGER
        )
      };
    }

    function normalizeIdentifiers(input) {
      const result = {};

      for (const field of [
        "itag",
        "representationId",
        "variantId",
        "trackId",
        "streamId",
        "formatId",
        "adaptationSetId",
        "groupId",
        "pairingGroupId",
        "audioGroupId",
        "videoGroupId",
        "selectionGroupId",
        "videoId",
        "documentId"
      ]) {
        result[field] = safeText(
          input[field],
          LIMITS.ID_LENGTH
        );
      }

      return result;
    }

    function normalizeContext(input, context) {
      const supplied = isObject(context) ? context : {};

      const tabId = safeInteger(
        firstDefined(supplied.tabId, input.tabId),
        0,
        Number.MAX_SAFE_INTEGER
      );

      const frameId = safeInteger(
        firstDefined(supplied.frameId, input.frameId),
        0,
        Number.MAX_SAFE_INTEGER
      );

      const documentId = safeText(
        firstDefined(supplied.documentId, input.documentId),
        LIMITS.ID_LENGTH
      );

      const pageUrlValue = firstDefined(
        supplied.pageUrl,
        input.pageUrl,
        input.documentUrl
      );

      let pageUrl = null;

      if (hasValue(pageUrlValue)) {
        const validated = validateMediaUrl(pageUrlValue);

        // A page URL must be HTTP(S), not blob.
        if (
          validated.valid &&
          (
            validated.protocol === "http:" ||
            validated.protocol === "https:"
          )
        ) {
          pageUrl = validated.url;
        }
      }

      return {
        tabId,
        frameId,
        documentId,
        pageUrl
      };
    }

    // --------------------------------------------------
    // NORMALIZATION
    // --------------------------------------------------

    function normalize(input, options) {
      if (!isObject(input)) {
        throw new TypeError(
          "MediaModel.normalize expects a media record object."
        );
      }

      const settings = isObject(options) ? options : {};

      const urlResult = validateMediaUrl(
        firstDefined(input.url, input.rawUrl)
      );

      if (!urlResult.valid) {
        throw new TypeError(
          `Invalid media URL: ${urlResult.errors.join(", ")}`
        );
      }

      const url = urlResult.url;
      const protocol = urlResult.protocol;

      const suppliedMime = firstDefined(
        input.mimeType,
        input.mime,
        input.contentType
      );

      const mimeType = normalizeMimeType(suppliedMime);

      const warnings = [];

      if (hasValue(suppliedMime) && !mimeType) {
        const rawMime = String(suppliedMime).toLowerCase();

        if (NON_MEDIA_MIME_PATTERN.test(rawMime)) {
          throw new TypeError(
            "The supplied MIME type is not a media MIME type."
          );
        }

        warnings.push("mime_type_unrecognized");
      }

      const explicitFormat = normalizeFormat(input.format);

      if (hasValue(input.format) && !explicitFormat) {
        warnings.push("format_unrecognized");
      }

      const format = inferFormat(
        input,
        url,
        mimeType
      );

      const kind = inferKind(
        input,
        format,
        protocol
      );

      const trackType = normalizeTrackType(
        input.trackType ||
        input.streamType
      );

      const trackPresence = inferTrackPresence(
        input,
        mimeType,
        trackType
      );

      const hasMediaEvidence =
        Boolean(format) ||
        Boolean(mimeType) ||
        trackPresence.hasVideo === true ||
        trackPresence.hasAudio === true ||
        kind === KIND.MANIFEST ||
        kind === KIND.SEGMENT ||
        kind === KIND.BLOB;

      if (!hasMediaEvidence) {
        throw new TypeError(
          "The record does not contain enough evidence to identify media."
        );
      }

      if (
        kind === KIND.MANIFEST &&
        format !== FORMAT.HLS &&
        format !== FORMAT.DASH
      ) {
        warnings.push("manifest_format_not_hls_or_dash");
      }

      if (format === FORMAT.HLS || format === FORMAT.DASH) {
        if (kind !== KIND.MANIFEST) {
          warnings.push("manifest_kind_normalized");
        }
      }

      if (
        explicitFormat &&
        format &&
        explicitFormat !== format
      ) {
        warnings.push("format_source_disagreement");
      }

      const numeric = normalizeNumericFields(input);
      const identifiers = normalizeIdentifiers(input);

      const source = normalizeSource(
        input.source ||
        input.sourceType ||
        input.detector
      );

      const platform = normalizePlatform(input.platform);

      const protection = normalizeProtection(
        input.protection
      );

      const explicitDownloadable = safeBoolean(
        input.downloadable
      );

      const downloadable = explicitDownloadable;

      let availability = normalizeAvailability(
        input.availability
      );

      if (downloadable === true) {
        availability = AVAILABILITY.READY;
      } else if (downloadable === false) {
        availability = AVAILABILITY.UNAVAILABLE;
      }

      const isLive = safeBoolean(input.isLive);
      const isDefault = safeBoolean(input.isDefault);
      const isForced = safeBoolean(input.isForced);
      const isExternalAudio = safeBoolean(input.isExternalAudio);

      const inferredStreamType = inferStreamType(
        trackPresence.hasVideo,
        trackPresence.hasAudio
      );

      const finalStreamType =
        trackType || inferredStreamType;

      const sourceList = [source];

      if (Array.isArray(input.sources)) {
        for (const value of input.sources) {
          const normalized = normalizeSource(value);

          if (
            normalized !== SOURCE.UNKNOWN &&
            !sourceList.includes(normalized)
          ) {
            sourceList.push(normalized);
          }

          if (sourceList.length >= LIMITS.MAX_EXTERNAL_IDS) {
            break;
          }
        }
      }

      const title = safeText(
        input.title || input.name,
        LIMITS.TEXT_LENGTH
      );

      const thumbnailUrl = hasValue(input.thumbnailUrl)
        ? validateMediaUrl(input.thumbnailUrl)
        : null;

      const validThumbnail =
        thumbnailUrl?.valid &&
        (
          thumbnailUrl.protocol === "http:" ||
          thumbnailUrl.protocol === "https:"
        )
          ? thumbnailUrl.url
          : null;

      if (
        hasValue(input.thumbnailUrl) &&
        !validThumbnail
      ) {
        warnings.push("thumbnail_url_invalid");
      }

      const normalized = {
        schemaVersion: SCHEMA_VERSION,
        modelVersion: VERSION,

        // Original exact source URL. Do not modify signed URL parameters.
        url,

        platform,
        source,
        sources: sourceList,

        format: format || null,
        mimeType: mimeType || null,
        container: safeText(input.container, 64)?.toLowerCase() ||
          null,

        kind,
        streamType: finalStreamType,

        trackType: trackType ||
          (
            finalStreamType !== STREAM_TYPE.UNKNOWN
              ? finalStreamType
              : null
          ),

        width: numeric.width,
        height: numeric.height,
        fps: numeric.fps,
        bitrate: numeric.bitrate,
        averageBitrate: numeric.averageBitrate,
        bandwidth: numeric.bandwidth,

        videoCodec: normalizeCodec(
          input.videoCodec || input.codecVideo
        ),

        audioCodec: normalizeCodec(
          input.audioCodec || input.codecAudio
        ),

        codecString: safeText(
          input.codecString ||
          input.codecs,
          LIMITS.CODEC_LENGTH
        ),

        hasVideo: trackPresence.hasVideo,
        hasAudio: trackPresence.hasAudio,

        sizeBytes: numeric.sizeBytes,
        durationSeconds: numeric.durationSeconds,

        sampleRate: numeric.sampleRate,
        channels: numeric.channels,

        channelLayout: safeText(
          input.channelLayout,
          128
        ),

        language: normalizeLanguage(input.language),

        ...identifiers,

        title,
        thumbnailUrl: validThumbnail,

        protection,
        downloadable,
        availability,

        isLive,
        isDefault,
        isForced,
        isExternalAudio,

        colorSpace: safeText(input.colorSpace, 64),
        dynamicRange: safeText(input.dynamicRange, 64),

        manifestType: format === FORMAT.HLS
          ? "hls"
          : format === FORMAT.DASH
            ? "dash"
            : null,

        manifestIsMaster: safeBoolean(
          input.manifestIsMaster
        ),

        manifestVariantCount: numeric.manifestVariantCount,

        ...normalizeContext(input, settings.context),

        requiresPageContext: safeBoolean(
          input.requiresPageContext
        ),

        observedAt: numeric.observedAt ||
          Date.now(),

        expiresAt: numeric.expiresAt,

        fieldSources: normalizeFieldSources(
          input,
          source
        ),

        externalIds: normalizeExternalIds(input),

        warnings: warnings.slice(0, LIMITS.MAX_WARNINGS)
      };

      // Do not infer file sizes or missing technical specifications.
      // Keep all unavailable metadata as null.
      return normalized;
    }

    // --------------------------------------------------
    // VALIDATION
    // --------------------------------------------------

    function validate(input, options) {
      const errors = [];
      const warnings = [];

      try {
        const record = normalize(input, options);

        warnings.push(...record.warnings);

        if (!record.format) {
          warnings.push("format_unknown");
        }

        if (record.width === null || record.height === null) {
          warnings.push("resolution_not_fully_known");
        }

        if (record.sizeBytes === null) {
          warnings.push("file_size_unknown");
        }

        if (record.durationSeconds === null) {
          warnings.push("duration_unknown");
        }

        if (
          record.kind === KIND.BLOB &&
          !record.downloadable
        ) {
          warnings.push("blob_source_requires_resolution");
        }

        if (record.protection === PROTECTION.CHECKING) {
          warnings.push("protection_check_pending");
        }

        return {
          valid: true,
          errors,
          warnings,
          record
        };
      } catch (error) {
        errors.push(
          error instanceof Error
            ? error.message
            : "media_validation_failed"
        );

        return {
          valid: false,
          errors,
          warnings,
          record: null
        };
      }
    }

    function isValid(input, options) {
      return validate(input, options).valid;
    }

    // --------------------------------------------------
    // DISPLAY HELPERS
    // --------------------------------------------------

    function getResolutionLabel(record) {
      if (!isObject(record)) return null;

      const height = safeInteger(
        record.height,
        1,
        LIMITS.MAX_HEIGHT
      );

      if (height === null) return null;

      return `${height}p`;
    }

    function getDimensionsLabel(record) {
      if (!isObject(record)) return null;

      const width = safeInteger(
        record.width,
        1,
        LIMITS.MAX_WIDTH
      );

      const height = safeInteger(
        record.height,
        1,
        LIMITS.MAX_HEIGHT
      );

      if (width === null || height === null) {
        return null;
      }

      return `${width} × ${height}`;
    }

    function getFrameRateLabel(record) {
      if (!isObject(record)) return null;

      const fps = safePositiveNumber(
        record.fps,
        LIMITS.MAX_FPS
      );

      if (fps === null) return null;

      return `${Number.isInteger(fps) ? fps : fps.toFixed(2)} FPS`;
    }

    function getFileSizeLabel(record) {
      if (!isObject(record)) return null;

      const bytes = safeInteger(
        record.sizeBytes,
        1,
        LIMITS.MAX_SIZE_BYTES
      );

      if (bytes === null) return null;

      const units = ["B", "KB", "MB", "GB", "TB"];

      let value = bytes;
      let unitIndex = 0;

      while (
        value >= 1024 &&
        unitIndex < units.length - 1
      ) {
        value /= 1024;
        unitIndex += 1;
      }

      const digits = unitIndex === 0 ? 0 : 2;

      return `${value.toFixed(digits)} ${units[unitIndex]}`;
    }

    function getStreamLabel(record) {
      if (!isObject(record)) return "Unknown stream";

      const type = record.streamType;

      switch (type) {
        case STREAM_TYPE.COMBINED:
          return "Video + Audio";

        case STREAM_TYPE.VIDEO:
          return "Video only";

        case STREAM_TYPE.AUDIO:
          return "Audio only";

        default:
          return "Unknown stream";
      }
    }

    // --------------------------------------------------
    // CLONING & SERIALIZATION
    // --------------------------------------------------

    function clone(record) {
      if (!isObject(record)) return null;

      return {
        ...record,

        sources: Array.isArray(record.sources)
          ? record.sources.slice()
          : [],

        externalIds: Array.isArray(record.externalIds)
          ? record.externalIds.slice()
          : [],

        warnings: Array.isArray(record.warnings)
          ? record.warnings.slice()
          : [],

        fieldSources: isObject(record.fieldSources)
          ? { ...record.fieldSources }
          : {},

        context: isObject(record.context)
          ? { ...record.context }
          : undefined
      };
    }

    function serialize(record) {
      if (!isObject(record)) {
        throw new TypeError(
          "MediaModel.serialize expects a media record."
        );
      }

      const normalized = normalize(record);

      return JSON.stringify(normalized);
    }

    function deserialize(json, options) {
      let input;

      try {
        input = typeof json === "string"
          ? JSON.parse(json)
          : json;
      } catch (_) {
        throw new TypeError(
          "Invalid media JSON."
        );
      }

      return normalize(input, options);
    }

    function create(input, options) {
      return normalize(input, options);
    }

    function createMany(items, options) {
      if (!Array.isArray(items)) {
        throw new TypeError(
          "MediaModel.createMany expects an array."
        );
      }

      const result = [];
      const errors = [];

      for (let index = 0; index < items.length; index += 1) {
        try {
          result.push(create(items[index], options));
        } catch (error) {
          errors.push({
            index,
            message: error.message || "invalid_media_record"
          });
        }
      }

      return {
        records: result,
        errors,
        total: items.length,
        accepted: result.length,
        rejected: errors.length
      };
    }

    // --------------------------------------------------
    // PUBLIC API
    // --------------------------------------------------

    return Object.freeze({
      VERSION,
      SCHEMA_VERSION,

      FORMAT,
      SOURCE,
      KIND,
      STREAM_TYPE,
      PROTECTION,
      AVAILABILITY,

      SUPPORTED_FORMATS,
      LIMITS,
      FIELD_NAMES,

      normalize,
      create,
      createMany,

      validate,
      isValid,

      normalizeMimeType,
      normalizeFormat,
      normalizeSource,
      normalizeProtection,

      validateMediaUrl,
      formatFromExtension,
      formatFromMime,

      getResolutionLabel,
      getDimensionsLabel,
      getFrameRateLabel,
      getFileSizeLabel,
      getStreamLabel,

      clone,
      serialize,
      deserialize
    });
  }
);
