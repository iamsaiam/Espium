/**
 * ESPium Media Detector - Media Validation
 */

/*
 * Espium Universal Media Engine
 * Core Module: Media Validation
 * Version: 1.0.0
 *
 * Responsibilities:
 * - Validate normalized media records.
 * - Validate HTTP(S) and blob media URLs.
 * - Check MIME, format, kind and stream consistency.
 * - Detect invalid, expired, protected and unsupported streams.
 * - Validate HLS/DASH manifest descriptors and representations.
 * - Validate explicit video/audio pairing relationships.
 * - Validate selected download requests before transfer.
 * - Distinguish structural validity from actual download readiness.
 * - Preserve unknown metadata without inventing values.
 *
 * Dependencies:
 *   core/media_model.js
 *   core/media_normalizer.js
 *
 * CommonJS and browser global compatible.
 *
 * Browser globals:
 *   Espium.MediaModel
 *   Espium.MediaNormalizer
 *
 * CommonJS:
 *   require("./media_model.js")
 *   require("./media_normalizer.js")
 */
(function universalMediaValidation(root, factory) {
  "use strict";

  const api = factory(root);

  if (typeof module === "object" && module && module.exports) {
    module.exports = api;
  }

  if (root) {
    root.EspiumMediaValidation = api;
    root.Espium = root.Espium || {};
    root.Espium.MediaValidation = api;
    root.Espium.createMediaValidator = api.createMediaValidator;
  }
})(
  typeof globalThis !== "undefined" ? globalThis : this,
  function createMediaValidationModule(root) {
    "use strict";

    const VERSION = "1.0.0";

    // --------------------------------------------------
    // CONSTANTS
    // --------------------------------------------------

    const STATUS = Object.freeze({
      INVALID: "invalid",
      BLOCKED: "blocked",
      CANDIDATE: "candidate",
      READY: "ready",
      REQUIRES_RESOLUTION: "requires_resolution",
      REQUIRES_SELECTION: "requires_selection",
      REQUIRES_PROTECTION_CHECK: "requires_protection_check",
      UNAVAILABLE: "unavailable",
      UNSUPPORTED: "unsupported"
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
      VIDEO: "video",
      AUDIO: "audio",
      COMBINED: "combined",
      UNKNOWN: "unknown"
    });

    const PROTECTION = Object.freeze({
      UNKNOWN: "unknown",
      CHECKING: "checking",
      CLEAR: "clear",
      PROTECTED: "protected"
    });

    const MAX_BATCH_SIZE = 1000;
    const MAX_MANIFEST_VARIANTS = 4096;
    const MAX_URL_LENGTH = 16384;
    const MAX_ID_LENGTH = 256;
    const MAX_CODEC_LENGTH = 256;
    const MAX_TEXT_LENGTH = 1024;

    const SUPPORTED_PROTOCOLS = new Set([
      "http:",
      "https:",
      "blob:"
    ]);

    const VIDEO_FORMATS = new Set([
      "MP4",
      "M4V",
      "WEBM",
      "MKV",
      "MOV",
      "AVI",
      "3GP",
      "3G2",
      "MPEG",
      "MPG",
      "OGV",
      "FLV",
      "WMV",
      "TS",
      "M2TS"
    ]);

    const AUDIO_FORMATS = new Set([
      "MP3",
      "M4A",
      "AAC",
      "OGG",
      "OGA",
      "FLAC",
      "WAV"
    ]);

    const MANIFEST_FORMATS = new Set([
      "HLS",
      "DASH"
    ]);

    const SUPPORTED_FORMATS = new Set([
      ...VIDEO_FORMATS,
      ...AUDIO_FORMATS,
      ...MANIFEST_FORMATS
    ]);

    const VIDEO_MIME_PREFIX = "video/";
    const AUDIO_MIME_PREFIX = "audio/";

    const SEGMENT_EXTENSION_RE =
      /\.(?:m4s|cmfv|cmfa|fmp4)$/i;

    const SEGMENT_NAME_RE =
      /(?:^|[\/_-])(?:seg(?:ment)?|chunk|fragment|init)(?:[-_.]|\d)[^/]*\.(?:mp4|m4v|m4a)$/i;

    const MIME_ALIASES = Object.freeze({
      "application/x-mpegurl": "application/vnd.apple.mpegurl",
      "application/vnd.apple.mpegurl": "application/vnd.apple.mpegurl",
      "application/dash+xml": "application/dash+xml",
      "audio/x-m4a": "audio/mp4",
      "audio/x-wav": "audio/wav",
      "audio/x-flac": "audio/flac",
      "video/matroska": "video/x-matroska"
    });

    const PAIR_ID_FIELDS = Object.freeze([
      "pairingGroupId",
      "selectionGroupId",
      "groupId"
    ]);

    const AUDIO_GROUP_FIELDS = Object.freeze([
      "audioGroupId",
      "groupId",
      "pairingGroupId",
      "selectionGroupId"
    ]);

    const VIDEO_GROUP_FIELDS = Object.freeze([
      "videoGroupId",
      "groupId",
      "pairingGroupId",
      "selectionGroupId"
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

    function safeText(value, maxLength = MAX_TEXT_LENGTH) {
      if (!hasValue(value)) return null;

      const text = String(value)
        .replace(/[\u0000-\u001F\u007F]/g, " ")
        .trim();

      if (!text) return null;

      return text.length > maxLength
        ? text.slice(0, maxLength)
        : text;
    }

    function positiveNumber(value) {
      if (!hasValue(value)) return null;

      const number = Number(value);

      return Number.isFinite(number) && number > 0
        ? number
        : null;
    }

    function safeInteger(value) {
      if (!hasValue(value)) return null;

      const number = Number(value);

      return Number.isSafeInteger(number) && number >= 0
        ? number
        : null;
    }

    function addUnique(list, value) {
      if (!list.includes(value)) {
        list.push(value);
      }
    }

    function clone(value) {
      if (!isObject(value)) return value;

      return {
        ...value,
        sources: Array.isArray(value.sources)
          ? value.sources.slice()
          : value.sources,
        externalIds: Array.isArray(value.externalIds)
          ? value.externalIds.slice()
          : value.externalIds,
        fieldSources: isObject(value.fieldSources)
          ? { ...value.fieldSources }
          : value.fieldSources,
        warnings: Array.isArray(value.warnings)
          ? value.warnings.slice()
          : value.warnings
      };
    }

    function makeResult({
      valid = false,
      status = STATUS.INVALID,
      errors = [],
      warnings = [],
      record = null,
      checks = {},
      eligible = false,
      ready = false,
      retryable = false,
      reason = null
    } = {}) {
      return {
        version: VERSION,
        valid,
        status,
        eligible,
        ready,
        retryable,
        reason,
        errors,
        warnings,
        checks,
        record: record ? clone(record) : null
      };
    }

    // --------------------------------------------------
    // DEPENDENCY RESOLUTION
    // --------------------------------------------------

    function resolveModel(explicit) {
      if (
        explicit &&
        typeof explicit.normalize === "function" &&
        typeof explicit.validate === "function"
      ) {
        return explicit;
      }

      const globalModel =
        root?.Espium?.MediaModel ||
        root?.EspiumMediaModel;

      if (
        globalModel &&
        typeof globalModel.normalize === "function" &&
        typeof globalModel.validate === "function"
      ) {
        return globalModel;
      }

      if (typeof require === "function") {
        try {
          const required = require("./media_model.js");

          if (
            typeof required.normalize === "function" &&
            typeof required.validate === "function"
          ) {
            return required;
          }
        } catch (_) {}
      }

      return null;
    }

    function resolveNormalizer(explicit) {
      if (
        explicit &&
        typeof explicit.normalize === "function"
      ) {
        return explicit;
      }

      const globalNormalizer =
        root?.Espium?.MediaNormalizer ||
        root?.EspiumMediaNormalizer;

      if (
        globalNormalizer &&
        typeof globalNormalizer.normalize === "function"
      ) {
        return globalNormalizer;
      }

      if (typeof require === "function") {
        try {
          const required = require("./media_normalizer.js");

          if (typeof required.normalize === "function") {
            return required;
          }
        } catch (_) {}
      }

      return null;
    }

    function createValidator(options) {
      const supplied = isObject(options)
        ? options
        : {};

      const model = resolveModel(supplied.model);
      const normalizer = resolveNormalizer(supplied.normalizer);

      return new MediaValidator({
        ...supplied,
        model,
        normalizer
      });
    }

    // --------------------------------------------------
    // URL VALIDATION
    // --------------------------------------------------

    function inspectUrl(raw) {
      const errors = [];
      const warnings = [];

      const url = safeText(raw, MAX_URL_LENGTH);

      if (!url) {
        errors.push("missing_media_url");

        return {
          valid: false,
          url: null,
          protocol: null,
          errors,
          warnings,
          isBlob: false
        };
      }

      if (url.length >= MAX_URL_LENGTH) {
        errors.push("media_url_too_long");

        return {
          valid: false,
          url: null,
          protocol: null,
          errors,
          warnings,
          isBlob: false
        };
      }

      let parsed;

      try {
        parsed = new URL(url);
      } catch (_) {
        errors.push("invalid_absolute_media_url");

        return {
          valid: false,
          url: null,
          protocol: null,
          errors,
          warnings,
          isBlob: false
        };
      }

      const protocol = parsed.protocol.toLowerCase();

      if (!SUPPORTED_PROTOCOLS.has(protocol)) {
        errors.push("unsupported_media_url_scheme");
      }

      if (
        (protocol === "http:" || protocol === "https:") &&
        !parsed.hostname
      ) {
        errors.push("media_url_host_missing");
      }

      if (parsed.username || parsed.password) {
        errors.push("embedded_url_credentials_not_allowed");
      }

      if (
        protocol === "blob:" &&
        !parsed.origin &&
        !url.startsWith("blob:null/")
      ) {
        warnings.push("blob_origin_unavailable");
      }

      if (
        protocol === "http:" &&
        parsed.hostname !== "localhost" &&
        !/^(?:127\.|10\.|192\.168\.|172\.(?:1[6-9]|2\d|3[01])\.)/.test(parsed.hostname)
      ) {
        warnings.push("insecure_http_media_source");
      }

      return {
        valid: errors.length === 0,
        url,
        protocol,
        hostname: parsed.hostname || null,
        pathname: parsed.pathname || "",
        errors,
        warnings,
        isBlob: protocol === "blob:"
      };
    }

    function getExtension(pathname) {
      const name = String(pathname || "")
        .split("/")
        .pop() || "";

      const match = /\.([a-z0-9]{1,8})$/i.exec(name);

      return match ? match[1].toLowerCase() : null;
    }

    function isSegmentPath(pathname) {
      const path = String(pathname || "").toLowerCase();

      return (
        SEGMENT_EXTENSION_RE.test(path) ||
        SEGMENT_NAME_RE.test(path)
      );
    }

    // --------------------------------------------------
    // MIME / FORMAT VALIDATION
    // --------------------------------------------------

    function normalizeMime(value) {
      const raw = safeText(value, 256);

      if (!raw) return null;

      const mime = raw.split(";", 1)[0]
        .trim()
        .toLowerCase();

      return MIME_ALIASES[mime] || mime;
    }

    function isMediaMime(value) {
      const mime = normalizeMime(value);

      if (!mime) return false;

      return (
        mime.startsWith(VIDEO_MIME_PREFIX) ||
        mime.startsWith(AUDIO_MIME_PREFIX) ||
        mime === "application/vnd.apple.mpegurl" ||
        mime === "application/dash+xml" ||
        mime === "application/mp4" ||
        mime === "application/ogg"
      );
    }

    function isManifestMime(value) {
      const mime = normalizeMime(value);

      return (
        mime === "application/vnd.apple.mpegurl" ||
        mime === "application/dash+xml"
      );
    }

    function validateFormatConsistency(record, warnings, errors) {
      const format = safeText(record.format, 40)?.toUpperCase();
      const mime = normalizeMime(record.mimeType);

      if (!format) {
        warnings.push("media_format_unknown");
        return;
      }

      if (!SUPPORTED_FORMATS.has(format)) {
        errors.push("unsupported_media_format");
        return;
      }

      if (MANIFEST_FORMATS.has(format)) {
        if (record.kind !== KIND.MANIFEST) {
          warnings.push("manifest_kind_inconsistent");
        }

        if (
          mime &&
          !isManifestMime(mime)
        ) {
          warnings.push("manifest_mime_disagreement");
        }

        return;
      }

      if (format === "M4S") {
        errors.push("standalone_media_segment_not_downloadable");
        return;
      }

      if (
        mime &&
        !isMediaMime(mime)
      ) {
        errors.push("non_media_mime_type");
        return;
      }

      if (
        format === "MP3" ||
        format === "M4A" ||
        format === "AAC" ||
        format === "OGG" ||
        format === "OGA" ||
        format === "FLAC" ||
        format === "WAV"
      ) {
        if (
          mime &&
          mime.startsWith(VIDEO_MIME_PREFIX)
        ) {
          warnings.push("audio_format_video_mime_disagreement");
        }
      }

      if (
        VIDEO_FORMATS.has(format) &&
        mime &&
        mime.startsWith(AUDIO_MIME_PREFIX)
      ) {
        // MP4/M4A and some containers can carry audio or video.
        // Do not reject solely on extension or container label.
        if (format !== "MP4" && format !== "M4V") {
          warnings.push("container_audio_mime_disagreement");
        }
      }
    }

    // --------------------------------------------------
    // TRACK VALIDATION
    // --------------------------------------------------

    function getStreamType(record) {
      const explicit = safeText(
        record.streamType || record.trackType,
        32
      )?.toLowerCase();

      if (
        Object.values(STREAM_TYPE).includes(explicit)
      ) {
        return explicit;
      }

      if (
        record.hasVideo === true &&
        record.hasAudio === true
      ) {
        return STREAM_TYPE.COMBINED;
      }

      if (
        record.hasVideo === true &&
        record.hasAudio === false
      ) {
        return STREAM_TYPE.VIDEO;
      }

      if (
        record.hasAudio === true &&
        record.hasVideo === false
      ) {
        return STREAM_TYPE.AUDIO;
      }

      const mime = normalizeMime(record.mimeType);

      if (mime?.startsWith("audio/")) {
        return STREAM_TYPE.AUDIO;
      }

      if (mime?.startsWith("video/")) {
        return STREAM_TYPE.VIDEO;
      }

      return STREAM_TYPE.UNKNOWN;
    }

    function validateTrackConsistency(record, warnings, errors) {
      const streamType = getStreamType(record);

      if (
        record.hasVideo === true &&
        record.hasAudio === false &&
        streamType === STREAM_TYPE.AUDIO
      ) {
        errors.push("contradictory_audio_video_track_metadata");
      }

      if (
        record.hasAudio === true &&
        record.hasVideo === false &&
        streamType === STREAM_TYPE.VIDEO
      ) {
        errors.push("contradictory_video_audio_track_metadata");
      }

      const mime = normalizeMime(record.mimeType);

      if (
        mime?.startsWith("audio/") &&
        record.hasVideo === true &&
        record.hasAudio === false
      ) {
        errors.push("audio_mime_video_only_conflict");
      }

      if (
        mime?.startsWith("video/") &&
        record.hasAudio === true &&
        record.hasVideo === false
      ) {
        warnings.push("video_mime_audio_only_representation");
      }

      if (streamType === STREAM_TYPE.UNKNOWN) {
        warnings.push("stream_track_type_unknown");
      }

      return streamType;
    }

    // --------------------------------------------------
    // TECHNICAL METADATA VALIDATION
    // --------------------------------------------------

    function validateTechnicalMetadata(record, warnings, errors) {
      const width = positiveNumber(record.width);
      const height = positiveNumber(record.height);
      const fps = positiveNumber(record.fps);
      const bitrate = positiveNumber(record.bitrate);
      const size = positiveNumber(record.sizeBytes);
      const duration = positiveNumber(record.durationSeconds);

      if (
        record.width !== null &&
        record.width !== undefined &&
        width === null
      ) {
        errors.push("invalid_video_width");
      }

      if (
        record.height !== null &&
        record.height !== undefined &&
        height === null
      ) {
        errors.push("invalid_video_height");
      }

      if (
        width !== null &&
        width > 16384
      ) {
        errors.push("video_width_out_of_supported_bounds");
      }

      if (
        height !== null &&
        height > 16384
      ) {
        errors.push("video_height_out_of_supported_bounds");
      }

      if (
        width && height &&
        width * height > 16384 * 16384
      ) {
        errors.push("video_dimensions_exceed_safe_limit");
      }

      if (
        record.fps !== null &&
        record.fps !== undefined &&
        fps === null
      ) {
        errors.push("invalid_frame_rate");
      }

      if (fps !== null && fps > 1000) {
        errors.push("frame_rate_out_of_supported_bounds");
      }

      if (
        record.bitrate !== null &&
        record.bitrate !== undefined &&
        bitrate === null
      ) {
        errors.push("invalid_bitrate");
      }

      if (bitrate !== null && bitrate > 1e12) {
        errors.push("bitrate_out_of_supported_bounds");
      }

      if (
        record.sizeBytes !== null &&
        record.sizeBytes !== undefined &&
        (
          size === null ||
          !Number.isSafeInteger(size)
        )
      ) {
        errors.push("invalid_file_size");
      }

      if (
        record.durationSeconds !== null &&
        record.durationSeconds !== undefined &&
        duration === null
      ) {
        errors.push("invalid_media_duration");
      }

      if (
        duration !== null &&
        duration > 7 * 24 * 60 * 60
      ) {
        errors.push("media_duration_exceeds_limit");
      }

      if (width === null || height === null) {
        warnings.push("resolution_not_fully_known");
      }

      if (bitrate === null) {
        warnings.push("bitrate_unknown");
      }

      if (size === null) {
        warnings.push("file_size_unknown");
      }

      if (duration === null) {
        warnings.push("duration_unknown");
      }

      const sampleRate = positiveNumber(record.sampleRate);
      const channels = positiveNumber(record.channels);

      if (
        record.sampleRate !== null &&
        record.sampleRate !== undefined &&
        (
          sampleRate === null ||
          sampleRate > 768000
        )
      ) {
        errors.push("invalid_audio_sample_rate");
      }

      if (
        record.channels !== null &&
        record.channels !== undefined &&
        (
          channels === null ||
          channels > 64
        )
      ) {
        errors.push("invalid_audio_channel_count");
      }

      if (record.videoCodec && String(record.videoCodec).length > MAX_CODEC_LENGTH) {
        errors.push("video_codec_metadata_too_long");
      }

      if (record.audioCodec && String(record.audioCodec).length > MAX_CODEC_LENGTH) {
        errors.push("audio_codec_metadata_too_long");
      }
    }

    // --------------------------------------------------
    // HTTP RESPONSE VALIDATION
    // --------------------------------------------------

    function validateResponseMetadata(input, warnings, errors) {
      const status = safeInteger(input.statusCode);

      if (status === null) {
        return {
          known: false,
          statusCode: null,
          retryable: false,
          unavailable: false
        };
      }

      if (status >= 200 && status < 300) {
        if (status === 206) {
          const contentRange = safeText(
            input.contentRange,
            512
          );

          if (!contentRange) {
            warnings.push("partial_response_without_content_range");
          } else if (
            !/^bytes\s+\d+-\d+\/(?:\d+|\*)$/i.test(contentRange)
          ) {
            warnings.push("malformed_content_range");
          }
        }

        return {
          known: true,
          statusCode: status,
          retryable: false,
          unavailable: false
        };
      }

      if (status === 401 || status === 403) {
        errors.push("media_requires_authorized_access");

        return {
          known: true,
          statusCode: status,
          retryable: false,
          unavailable: true
        };
      }

      if (status === 404 || status === 410) {
        errors.push("media_resource_no_longer_available");

        return {
          known: true,
          statusCode: status,
          retryable: false,
          unavailable: true
        };
      }

      if (status === 408 || status === 425 || status === 429) {
        warnings.push("temporary_http_response");

        return {
          known: true,
          statusCode: status,
          retryable: true,
          unavailable: false
        };
      }

      if (status >= 500) {
        warnings.push("upstream_server_error");

        return {
          known: true,
          statusCode: status,
          retryable: true,
          unavailable: false
        };
      }

      if (status >= 300 && status < 400) {
        warnings.push("redirect_not_yet_resolved");

        return {
          known: true,
          statusCode: status,
          retryable: false,
          unavailable: false
        };
      }

      errors.push("unsuccessful_media_http_response");

      return {
        known: true,
        statusCode: status,
        retryable: false,
        unavailable: true
      };
    }

    // --------------------------------------------------
    // SIZE / RANGE CONSISTENCY
    // --------------------------------------------------

    function validateSizeMetadata(input, warnings, errors) {
      const status = safeInteger(input.statusCode);

      const contentLength = positiveNumber(
        input.contentLength
      );

      const sizeBytes = positiveNumber(
        input.sizeBytes
      );

      const contentRange = safeText(
        input.contentRange,
        512
      );

      if (
        status === 206 &&
        contentLength !== null &&
        sizeBytes !== null &&
        contentLength > sizeBytes
      ) {
        warnings.push("partial_response_length_differs_from_total_size");
      }

      if (
        contentRange &&
        status === 206
      ) {
        const match =
          /^bytes\s+(\d+)-(\d+)\/(\d+|\*)$/i.exec(contentRange);

        if (match) {
          const start = Number(match[1]);
          const end = Number(match[2]);
          const total = match[3] === "*"
            ? null
            : Number(match[3]);

          if (
            !Number.isSafeInteger(start) ||
            !Number.isSafeInteger(end) ||
            end < start ||
            (
              total !== null &&
              (!Number.isSafeInteger(total) || total <= end)
            )
          ) {
            errors.push("invalid_content_range_bounds");
          }
        }
      }

      if (
        input.contentLengthIsTotal !== true &&
        status === 206 &&
        contentLength !== null &&
        input.sizeBytes === contentLength
      ) {
        warnings.push("partial_content_length_must_not_be_treated_as_total_size");
      }
    }

    // --------------------------------------------------
    // EXPIRY / PROTECTION
    // --------------------------------------------------

    function validateExpiry(record, options, warnings, errors) {
      const now = Number(options.now?.() ?? Date.now());

      if (!Number.isFinite(now)) {
        warnings.push("clock_unavailable");
        return false;
      }

      const expiresAt = positiveNumber(record.expiresAt);

      if (expiresAt === null) return false;

      if (expiresAt <= now) {
        errors.push("media_source_expired");
        return true;
      }

      return false;
    }

    function getProtection(record) {
      const value = safeText(
        record.protection,
        32
      )?.toLowerCase();

      if (
        value === "protected" ||
        value === "drm" ||
        value === "encrypted"
      ) {
        return PROTECTION.PROTECTED;
      }

      if (value === "clear" || value === "unprotected") {
        return PROTECTION.CLEAR;
      }

      if (value === "checking" || value === "pending") {
        return PROTECTION.CHECKING;
      }

      return PROTECTION.UNKNOWN;
    }

    // --------------------------------------------------
    // MANIFEST VALIDATION
    // --------------------------------------------------

    function validateManifest(record, input, warnings, errors) {
      const format = safeText(record.format, 40)?.toUpperCase();

      if (!MANIFEST_FORMATS.has(format)) {
        errors.push("record_is_not_an_hls_or_dash_manifest");

        return {
          valid: false,
          format: null,
          variantCount: 0
        };
      }

      if (record.kind !== KIND.MANIFEST) {
        warnings.push("manifest_record_kind_inconsistent");
      }

      const mime = normalizeMime(record.mimeType);

      if (
        mime &&
        !isManifestMime(mime)
      ) {
        warnings.push("manifest_content_type_disagreement");
      }

      const variants = Array.isArray(input.variants)
        ? input.variants
        : [];

      if (variants.length > MAX_MANIFEST_VARIANTS) {
        errors.push("manifest_variant_count_exceeds_limit");

        return {
          valid: false,
          format,
          variantCount: variants.length
        };
      }

      const declaredCount = safeInteger(
        record.manifestVariantCount
      );

      if (variants.length > 0) {
        if (
          declaredCount !== null &&
          declaredCount !== variants.length
        ) {
          warnings.push("manifest_variant_count_disagreement");
        }
      } else if (
        declaredCount === null ||
        declaredCount === 0
      ) {
        warnings.push("manifest_not_yet_parsed");
      }

      for (let index = 0; index < variants.length; index += 1) {
        const variant = variants[index];

        if (!isObject(variant)) {
          errors.push("manifest_contains_invalid_variant");
          continue;
        }

        const url = inspectUrl(variant.url);

        if (!url.valid) {
          errors.push("manifest_variant_url_invalid");
          continue;
        }

        if (url.isBlob) {
          warnings.push("manifest_variant_requires_page_context");
        }

        if (
          variant.protection === "protected" ||
          variant.protection === "drm"
        ) {
          warnings.push("manifest_contains_protected_variant");
        }
      }

      return {
        valid: errors.length === 0,
        format,
        variantCount: variants.length
      };
    }

    // --------------------------------------------------
    // REPRESENTATION VALIDATION
    // --------------------------------------------------

    function validateRepresentation(record, warnings, errors) {
      if (record.kind === KIND.SEGMENT) {
        errors.push("media_segment_cannot_be_selected_as_standalone_file");
        return;
      }

      if (
        record.kind === KIND.MANIFEST ||
        MANIFEST_FORMATS.has(record.format)
      ) {
        warnings.push("manifest_requires_variant_selection");
        return;
      }

      if (record.kind === KIND.BLOB) {
        warnings.push("blob_media_requires_original_stream_resolution");
        return;
      }

      if (
        record.format === "M4S" ||
        record.format === "UNKNOWN"
      ) {
        errors.push("unsupported_standalone_media_representation");
        return;
      }

      if (
        !record.format &&
        !record.mimeType
      ) {
        warnings.push("media_representation_not_fully_identified");
      }
    }

    // --------------------------------------------------
    // PAIRING HELPERS
    // --------------------------------------------------

    function getPairIds(record, fields) {
      const ids = [];

      for (const field of fields) {
        const value = safeText(record[field], MAX_ID_LENGTH);

        if (value && !ids.includes(value)) {
          ids.push(value);
        }
      }

      return ids;
    }

    function getPageIdentity(value) {
      const text = safeText(value, MAX_URL_LENGTH);

      if (!text) return null;

      try {
        const parsed = new URL(text);

        parsed.hash = "";

        return parsed.href;
      } catch (_) {
        return null;
      }
    }

    function sameKnownValue(a, b) {
      return (
        hasValue(a) &&
        hasValue(b) &&
        String(a) === String(b)
      );
    }

    function validateStreamPair(video, audio, options) {
      const errors = [];
      const warnings = [];

      if (!isObject(video) || !isObject(audio)) {
        return makeResult({
          status: STATUS.INVALID,
          errors: ["video_and_audio_records_required"]
        });
      }

      const videoType = getStreamType(video);
      const audioType = getStreamType(audio);

      if (
        videoType !== STREAM_TYPE.VIDEO &&
        videoType !== STREAM_TYPE.COMBINED
      ) {
        errors.push("first_record_is_not_a_video_stream");
      }

      if (audioType !== STREAM_TYPE.AUDIO) {
        errors.push("second_record_is_not_an_audio_only_stream");
      }

      if (
        video.downloadable === false ||
        audio.downloadable === false
      ) {
        errors.push("one_or_more_streams_are_not_downloadable");
      }

      // Explicit media identity must never conflict.
      if (
        sameKnownValue(video.videoId, audio.videoId) === false &&
        hasValue(video.videoId) &&
        hasValue(audio.videoId)
      ) {
        errors.push("video_audio_media_identity_mismatch");
      }

      if (
        video.platform &&
        audio.platform &&
        String(video.platform).toLowerCase() !==
        String(audio.platform).toLowerCase()
      ) {
        errors.push("video_audio_platform_mismatch");
      }

      const videoPage = getPageIdentity(video.pageUrl);
      const audioPage = getPageIdentity(audio.pageUrl);

      if (
        videoPage &&
        audioPage &&
        videoPage !== audioPage
      ) {
        errors.push("video_audio_page_context_mismatch");
      }

      const videoGroups = getPairIds(
        video,
        VIDEO_GROUP_FIELDS
      );

      const audioGroups = getPairIds(
        audio,
        AUDIO_GROUP_FIELDS
      );

      const commonGroup = videoGroups.find(
        id => audioGroups.includes(id)
      );

      const explicitGroupConflict =
        videoGroups.length > 0 &&
        audioGroups.length > 0 &&
        !commonGroup;

      if (explicitGroupConflict) {
        errors.push("video_audio_pairing_group_mismatch");
      }

      const sameVideoId =
        sameKnownValue(video.videoId, audio.videoId);

      const samePage =
        videoPage !== null &&
        audioPage !== null &&
        videoPage === audioPage;

      const samePlatform =
        String(video.platform || "").toLowerCase() ===
        String(audio.platform || "").toLowerCase();

      const hasExplicitRelationship =
        Boolean(commonGroup) ||
        (
          sameVideoId &&
          samePage &&
          samePlatform
        );

      if (!hasExplicitRelationship && errors.length === 0) {
        warnings.push("video_audio_pairing_relationship_unverified");
        warnings.push("explicit_pairing_metadata_required");
      }

      // Do not claim container/codec compatibility without checking the
      // eventual muxer capability and actual bitstream initialization data.
      warnings.push("final_container_codec_compatibility_requires_muxer_validation");

      if (errors.length > 0) {
        return makeResult({
          valid: false,
          status: STATUS.INVALID,
          errors,
          warnings,
          checks: {
            videoType,
            audioType,
            commonPairingGroup: commonGroup || null,
            sameVideoId,
            samePage
          }
        });
      }

      if (!hasExplicitRelationship) {
        return makeResult({
          valid: true,
          status: STATUS.REQUIRES_RESOLUTION,
          eligible: false,
          ready: false,
          errors: [],
          warnings,
          checks: {
            videoType,
            audioType,
            commonPairingGroup: null,
            sameVideoId,
            samePage
          },
          reason: "pairing_relationship_unverified"
        });
      }

      return makeResult({
        valid: true,
        status: STATUS.CANDIDATE,
        eligible: true,
        ready: false,
        errors: [],
        warnings,
        checks: {
          videoType,
          audioType,
          commonPairingGroup: commonGroup || null,
          sameVideoId,
          samePage,
          requiresMuxerValidation: true
        },
        reason: "pairing_relationship_validated"
      });
    }

    // --------------------------------------------------
    // MAIN VALIDATOR
    // --------------------------------------------------

    class MediaValidator {
      constructor(options) {
        const supplied = isObject(options)
          ? options
          : {};

        this.model = supplied.model || resolveModel(null);
        this.normalizer = supplied.normalizer || resolveNormalizer(null);

        this.options = {
          requireExplicitProtectionClear:
            supplied.requireExplicitProtectionClear !== false,

          allowBlobCandidates:
            supplied.allowBlobCandidates === true,

          requirePageContextForBlob:
            supplied.requirePageContextForBlob !== false,

          rejectHttp:
            supplied.rejectHttp === true,

          now: typeof supplied.now === "function"
            ? supplied.now
            : () => Date.now(),

          requireKnownFormat:
            supplied.requireKnownFormat !== false
        };
      }

      _normalize(input, context) {
        if (!this.normalizer) {
          throw new Error(
            "MediaNormalizer dependency is unavailable."
          );
        }

        return this.normalizer.normalize(
          input,
          context,
          {
            model: this.model
          }
        );
      }

      // ----------------------------------------------
      // RECORD VALIDATION
      // ----------------------------------------------

      validateRecord(input, context, options) {
        const settings = {
          ...this.options,
          ...(isObject(options) ? options : {})
        };

        const errors = [];
        const warnings = [];

        const checks = {
          url: false,
          format: false,
          mime: false,
          tracks: false,
          metadata: false,
          protection: false,
          expiry: false,
          response: false,
          representation: false,
          context: false
        };

        if (!isObject(input)) {
          return makeResult({
            status: STATUS.INVALID,
            errors: ["media_record_must_be_an_object"]
          });
        }

        let record;

        try {
          record = this._normalize(input, context);
        } catch (error) {
          return makeResult({
            status: STATUS.INVALID,
            errors: [
              error?.message || "media_normalization_failed"
            ]
          });
        }

        // URL validation.
        const urlResult = inspectUrl(record.url);

        checks.url = urlResult.valid;

        errors.push(...urlResult.errors);
        warnings.push(...urlResult.warnings);

        if (
          settings.rejectHttp &&
          urlResult.protocol === "http:"
        ) {
          errors.push("http_media_source_disallowed_by_policy");
        }

        // MIME validation.
        if (record.mimeType) {
          checks.mime = isMediaMime(record.mimeType);

          if (!checks.mime) {
            errors.push("mime_type_not_supported");
          }
        } else {
          warnings.push("mime_type_unknown");
        }

        // Format validation.
        const format = safeText(record.format, 40)?.toUpperCase();

        if (!format) {
          if (settings.requireKnownFormat) {
            warnings.push("known_format_required_before_transfer");
          }
        } else {
          checks.format = SUPPORTED_FORMATS.has(format);

          if (!checks.format) {
            errors.push("unsupported_media_format");
          }
        }

        validateFormatConsistency(
          record,
          warnings,
          errors
        );

        // Track consistency.
        validateTrackConsistency(
          record,
          warnings,
          errors
        );

        checks.tracks = !errors.some(error =>
          error.includes("track") ||
          error.includes("audio_video")
        );

        // Technical metadata.
        validateTechnicalMetadata(
          record,
          warnings,
          errors
        );

        checks.metadata = !errors.some(error =>
          error.includes("resolution") ||
          error.includes("bitrate") ||
          error.includes("duration") ||
          error.includes("file_size") ||
          error.includes("frame_rate") ||
          error.includes("video_width") ||
          error.includes("video_height")
        );

        // Representation structure.
        validateRepresentation(
          record,
          warnings,
          errors
        );

        checks.representation = !errors.includes(
          "standalone_media_segment_not_downloadable"
        );

        const isManifest =
          record.kind === KIND.MANIFEST ||
          MANIFEST_FORMATS.has(format);

        const manifestInfo = isManifest
          ? validateManifest(
              record,
              input,
              warnings,
              errors
            )
          : null;

        if (isManifest) {
          checks.representation = manifestInfo.valid;
        }

        // Protection state.
        const protection = getProtection(record);

        checks.protection = protection !== PROTECTION.UNKNOWN &&
          protection !== PROTECTION.CHECKING;

        // Expiry state.
        const expired = validateExpiry(
          record,
          settings,
          warnings,
          errors
        );

        checks.expiry = !expired;

        // HTTP response state.
        const response = validateResponseMetadata(
          input,
          warnings,
          errors
        );

        checks.response = !response.unavailable;

        validateSizeMetadata(
          input,
          warnings,
          errors
        );

        // Browser context validation.
        if (record.requiresPageContext === true) {
          const hasContext =
            Boolean(record.pageUrl) ||
            (
              Number.isInteger(record.tabId) &&
              Number.isInteger(record.frameId)
            );

          checks.context = hasContext;

          if (!hasContext) {
            warnings.push("required_page_context_missing");
          }
        } else {
          checks.context = true;
        }

        // Explicit false means do not download.
        if (record.downloadable === false) {
          errors.push("source_marked_not_downloadable");
        }

        // Explicitly unavailable representation.
        if (record.availability === "unavailable") {
          errors.push("media_marked_unavailable");
        }

        const fatal = errors.length > 0;

        if (fatal) {
          const status = response.unavailable
            ? STATUS.UNAVAILABLE
            : STATUS.INVALID;

          return makeResult({
            valid: false,
            status,
            errors: uniqueErrors(errors),
            warnings: uniqueErrors(warnings),
            record,
            checks,
            eligible: false,
            ready: false,
            retryable: response.retryable,
            reason: response.unavailable
              ? "source_unavailable"
              : "validation_failed"
          });
        }

        // No valid downloadable URL may be inferred from a blob URL.
        if (urlResult.isBlob) {
          const pageContextAvailable =
            Boolean(record.pageUrl) ||
            (
              Number.isInteger(record.tabId) &&
              Number.isInteger(record.frameId)
            );

          const allowedCandidate =
            settings.allowBlobCandidates &&
            (
              !settings.requirePageContextForBlob ||
              pageContextAvailable
            );

          return makeResult({
            valid: true,
            status: STATUS.REQUIRES_RESOLUTION,
            errors: [],
            warnings: uniqueErrors(warnings),
            record,
            checks,
            eligible: allowedCandidate,
            ready: false,
            reason: "blob_url_requires_original_media_resolution"
          });
        }

        // Manifest is a discovery source, not a selected output variant.
        if (isManifest) {
          const variantCount =
            manifestInfo?.variantCount || 0;

          return makeResult({
            valid: true,
            status: variantCount > 0
              ? STATUS.REQUIRES_SELECTION
              : STATUS.REQUIRES_RESOLUTION,
            errors: [],
            warnings: uniqueErrors(warnings),
            record,
            checks,
            eligible: false,
            ready: false,
            reason: variantCount > 0
              ? "manifest_variants_require_user_selection"
              : "manifest_must_be_parsed"
          });
        }

        if (
          protection === PROTECTION.UNKNOWN ||
          protection === PROTECTION.CHECKING
        ) {
          warnings.push("protection_status_not_confirmed");

          return makeResult({
            valid: true,
            status: STATUS.REQUIRES_PROTECTION_CHECK,
            errors: [],
            warnings: uniqueErrors(warnings),
            record,
            checks,
            eligible: false,
            ready: false,
            reason: "protection_status_must_be_checked"
          });
        }

        if (record.downloadable !== true) {
          return makeResult({
            valid: true,
            status: STATUS.CANDIDATE,
            errors: [],
            warnings: uniqueErrors(warnings),
            record,
            checks,
            eligible: true,
            ready: false,
            reason: "media_candidate_requires_download_preflight"
          });
        }

        return makeResult({
          valid: true,
          status: STATUS.READY,
          errors: [],
          warnings: uniqueErrors(warnings),
          record,
          checks,
          eligible: true,
          ready: true,
          reason: "media_validated_for_download"
        });
      }

      // ----------------------------------------------
      // BATCH VALIDATION
      // ----------------------------------------------

      validateBatch(items, context, options) {
        if (!Array.isArray(items)) {
          return {
            version: VERSION,
            valid: false,
            results: [],
            accepted: 0,
            rejected: 1,
            total: 0,
            omitted: 0
          };
        }

        const bounded = items.slice(0, MAX_BATCH_SIZE);
        const results = [];

        let accepted = 0;
        let rejected = 0;
        let ready = 0;
        let candidates = 0;
        let blocked = 0;

        for (const item of bounded) {
          const result = this.validateRecord(
            item,
            context,
            options
          );

          results.push(result);

          if (result.valid) {
            accepted += 1;
          } else {
            rejected += 1;
          }

          if (result.ready) ready += 1;

          if (result.status === STATUS.CANDIDATE) {
            candidates += 1;
          }

          if (
            result.status === STATUS.BLOCKED ||
            result.status === STATUS.UNAVAILABLE
          ) {
            blocked += 1;
          }
        }

        const omitted = items.length - bounded.length;

        return {
          version: VERSION,
          valid: rejected === 0 && omitted === 0,
          results,
          accepted,
          rejected: rejected + omitted,
          ready,
          candidates,
          blocked,
          total: items.length,
          omitted
        };
      }

      // ----------------------------------------------
      // MANIFEST VARIANT VALIDATION
      // ----------------------------------------------

      validateManifest(input, context, options) {
        const result = this.validateRecord(
          input,
          context,
          options
        );

        if (!result.valid) return result;

        const variants = Array.isArray(input?.variants)
          ? input.variants
          : [];

        const variantResults = [];

        for (
          let index = 0;
          index < Math.min(variants.length, MAX_MANIFEST_VARIANTS);
          index += 1
        ) {
          const variant = variants[index];

          variantResults.push(
            this.validateRecord(
              {
                ...variant,
                source: variant.source || "manifest",
                platform: variant.platform || result.record.platform,
                videoId: variant.videoId || result.record.videoId,
                pageUrl: variant.pageUrl || result.record.pageUrl
              },
              context,
              options
            )
          );
        }

        return {
          ...result,
          manifest: {
            format: result.record.format,
            variantCount: variants.length,
            variants: variantResults
          }
        };
      }

      // ----------------------------------------------
      // AUDIO / VIDEO PAIR VALIDATION
      // ----------------------------------------------

      validatePair(video, audio, options) {
        return validateStreamPair(
          video,
          audio,
          options || {}
        );
      }

      // ----------------------------------------------
      // DOWNLOAD REQUEST VALIDATION
      // ----------------------------------------------

      validateDownloadRequest(selection, options) {
        const settings = isObject(options)
          ? options
          : {};

        if (!isObject(selection)) {
          return makeResult({
            status: STATUS.INVALID,
            errors: ["download_selection_required"]
          });
        }

        const video = selection.video || null;
        const audio = selection.audio || null;
        const selected = selection.media || selection.record || null;

        if (video && audio) {
          const pairResult = this.validatePair(
            video,
            audio,
            settings
          );

          if (!pairResult.valid) return pairResult;

          if (
            pairResult.status === STATUS.REQUIRES_RESOLUTION
          ) {
            return pairResult;
          }

          return makeResult({
            valid: true,
            status: STATUS.CANDIDATE,
            eligible: true,
            ready: false,
            warnings: pairResult.warnings.concat([
              "selected_pair_requires_muxer_preflight"
            ]),
            checks: {
              pairing: true,
              muxer: false
            },
            reason: "video_audio_pair_requires_muxer_validation"
          });
        }

        if (!selected) {
          return makeResult({
            status: STATUS.INVALID,
            errors: ["selected_media_record_missing"]
          });
        }

        const validation = this.validateRecord(
          selected,
          settings.context,
          settings
        );

        if (!validation.valid) {
          return validation;
        }

        if (
          validation.status === STATUS.REQUIRES_SELECTION ||
          validation.status === STATUS.REQUIRES_RESOLUTION ||
          validation.status === STATUS.REQUIRES_PROTECTION_CHECK
        ) {
          return validation;
        }

        if (
          validation.status === STATUS.BLOCKED ||
          validation.status === STATUS.UNAVAILABLE
        ) {
          return validation;
        }

        if (settings.requireReady === true && !validation.ready) {
          return makeResult({
            valid: true,
            status: STATUS.CANDIDATE,
            eligible: false,
            ready: false,
            errors: [],
            warnings: validation.warnings,
            record: validation.record,
            checks: validation.checks,
            reason: "download_preflight_not_complete"
          });
        }

        return validation;
      }

      // ----------------------------------------------
      // SUMMARY
      // ----------------------------------------------

      getSummary(results) {
        const list = Array.isArray(results)
          ? results
          : [];

        const summary = {
          total: list.length,
          valid: 0,
          invalid: 0,
          ready: 0,
          candidates: 0,
          requiresResolution: 0,
          requiresSelection: 0,
          requiresProtectionCheck: 0,
          blocked: 0,
          unavailable: 0,
          unsupported: 0
        };

        for (const result of list) {
          if (result.valid) summary.valid += 1;
          else summary.invalid += 1;

          if (result.ready) summary.ready += 1;

          switch (result.status) {
            case STATUS.CANDIDATE:
              summary.candidates += 1;
              break;

            case STATUS.REQUIRES_RESOLUTION:
              summary.requiresResolution += 1;
              break;

            case STATUS.REQUIRES_SELECTION:
              summary.requiresSelection += 1;
              break;

            case STATUS.REQUIRES_PROTECTION_CHECK:
              summary.requiresProtectionCheck += 1;
              break;

            case STATUS.BLOCKED:
              summary.blocked += 1;
              break;

            case STATUS.UNAVAILABLE:
              summary.unavailable += 1;
              break;

            case STATUS.UNSUPPORTED:
              summary.unsupported += 1;
              break;
          }
        }

        return summary;
      }
    }

    // --------------------------------------------------
    // UTILITY FUNCTIONS
    // --------------------------------------------------

    function uniqueErrors(items) {
      return [...new Set(items)];
    }

    // --------------------------------------------------
    // DEFAULT PUBLIC FUNCTIONS
    // --------------------------------------------------

    function defaultValidator(options) {
      return createValidator(options);
    }

    function validateRecord(input, context, options) {
      return defaultValidator(options).validateRecord(
        input,
        context,
        options
      );
    }

    function validateBatch(items, context, options) {
      return defaultValidator(options).validateBatch(
        items,
        context,
        options
      );
    }

    function validatePair(video, audio, options) {
      return validateStreamPair(
        video,
        audio,
        options || {}
      );
    }

    function validateDownloadRequest(selection, options) {
      return defaultValidator(options).validateDownloadRequest(
        selection,
        options
      );
    }

    // --------------------------------------------------
    // EXPORT
    // --------------------------------------------------

    return Object.freeze({
      VERSION,

      STATUS,
      KIND,
      STREAM_TYPE,
      PROTECTION,

      SUPPORTED_FORMATS,
      VIDEO_FORMATS,
      AUDIO_FORMATS,
      MANIFEST_FORMATS,

      createValidator,

      validateRecord,
      validateBatch,
      validatePair,
      validateDownloadRequest,

      inspectUrl,
      isMediaMime,
      isManifestMime,
      isSegmentPath,

      getStreamType,
      getProtection
    });
  }
);
