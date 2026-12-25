/**
 * ESPium Media Detector - DASH Parser
 */

/*
 * Espium Universal Media Engine
 * Core Module: Media Selector
 * Version: 1.0.0
 *
 * Responsibilities:
 * - Build accurate selectable media options.
 * - Separate video, audio, manifests and unsupported entries.
 * - Rank actual available qualities using MediaRanker.
 * - Filter invalid and protected media using MediaValidation.
 * - Preserve original URLs and source metadata.
 * - Support explicit video/audio pairing only.
 * - Avoid fabricated quality, bitrate, size and format values.
 * - Keep selection separate from actual download execution.
 *
 * Optional dependencies:
 *   media_model.js
 *   media_normalizer.js
 *   media_ranker.js
 *   media_validation.js
 *
 * Browser global:
 *   Espium.MediaSelector
 *
 * CommonJS:
 *   require("./media_selector.js")
 */
(function universalMediaSelector(root, factory) {
  "use strict";

  const api = factory(root);

  if (typeof module === "object" && module && module.exports) {
    module.exports = api;
  }

  if (root) {
    root.EspiumMediaSelector = api;
    root.Espium = root.Espium || {};
    root.Espium.MediaSelector = api;
    root.Espium.createMediaSelector = api.createMediaSelector;
  }
})(
  typeof globalThis !== "undefined" ? globalThis : this,
  function createMediaSelectorModule(root) {
    "use strict";

    const VERSION = "1.0.0";

    const TYPE = Object.freeze({
      VIDEO: "video",
      AUDIO: "audio",
      COMBINED: "combined",
      MANIFEST: "manifest",
      OTHER: "other",
      SEGMENT: "segment"
    });

    const STATUS = Object.freeze({
      READY: "ready",
      CANDIDATE: "candidate",
      NEEDS_RESOLUTION: "needs_resolution",
      NEEDS_SELECTION: "needs_selection",
      NEEDS_PROTECTION_CHECK: "needs_protection_check",
      BLOCKED: "blocked",
      INVALID: "invalid"
    });

    const MAX_INPUT_ITEMS = 2000;
    const MAX_OUTPUT_ITEMS = 1000;
    const MAX_PAIR_CANDIDATES = 200;
    const MAX_LABEL_LENGTH = 128;

    const VIDEO_FORMATS = new Set([
      "MP4", "M4V", "WEBM", "MKV", "MOV",
      "AVI", "3GP", "3G2", "MPEG", "MPG",
      "OGV", "FLV", "WMV", "TS", "M2TS"
    ]);

    const AUDIO_FORMATS = new Set([
      "MP3", "M4A", "AAC", "OGG",
      "OGA", "FLAC", "WAV"
    ]);

    const MANIFEST_FORMATS = new Set([
      "HLS", "DASH"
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

    function text(value, max = MAX_LABEL_LENGTH) {
      if (!hasValue(value)) return null;

      const result = String(value)
        .replace(/[\u0000-\u001F\u007F]/g, " ")
        .trim();

      if (!result) return null;

      return result.length > max
        ? result.slice(0, max)
        : result;
    }

    function number(value) {
      if (!hasValue(value)) return null;

      const result = Number(value);

      return Number.isFinite(result) && result > 0
        ? result
        : null;
    }

    function cloneRecord(record) {
      if (!isObject(record)) return null;

      return {
        ...record,
        sources: Array.isArray(record.sources)
          ? record.sources.slice()
          : record.sources,
        externalIds: Array.isArray(record.externalIds)
          ? record.externalIds.slice()
          : record.externalIds,
        warnings: Array.isArray(record.warnings)
          ? record.warnings.slice()
          : record.warnings,
        fieldSources: isObject(record.fieldSources)
          ? { ...record.fieldSources }
          : record.fieldSources
      };
    }

    function unique(list) {
      return [...new Set(list)];
    }

    function resultObject(data) {
      return {
        version: VERSION,
        ...data
      };
    }

    // --------------------------------------------------
    // DEPENDENCY RESOLUTION
    // --------------------------------------------------

    function resolveDependency(globalName, nestedName, path) {
      const globalApi =
        root?.Espium?.[nestedName] ||
        root?.[globalName];

      if (globalApi) return globalApi;

      if (typeof require === "function" && path) {
        try {
          return require(path);
        } catch (_) {}
      }

      return null;
    }

    function resolveRanker(explicit) {
      if (explicit && typeof explicit.sort === "function") {
        return explicit;
      }

      return resolveDependency(
        "EspiumMediaRanker",
        "MediaRanker",
        "./media_ranker.js"
      );
    }

    function resolveValidator(explicit) {
      if (
        explicit &&
        typeof explicit.validateRecord === "function"
      ) {
        return explicit;
      }

      return resolveDependency(
        "EspiumMediaValidation",
        "MediaValidation",
        "./media_validation.js"
      );
    }

    function resolveNormalizer(explicit) {
      if (
        explicit &&
        typeof explicit.normalize === "function"
      ) {
        return explicit;
      }

      return resolveDependency(
        "EspiumMediaNormalizer",
        "MediaNormalizer",
        "./media_normalizer.js"
      );
    }

    // --------------------------------------------------
    // MEDIA CLASSIFICATION
    // --------------------------------------------------

    function getFormat(record) {
      return text(record.format, 40)?.toUpperCase() || null;
    }

    function getMime(record) {
      return text(
        record.mimeType || record.mime,
        256
      )?.split(";", 1)[0].trim().toLowerCase() || null;
    }

    function getKind(record) {
      return text(record.kind, 32)?.toLowerCase() || "unknown";
    }

    function getProtection(record) {
      const value = text(record.protection, 32)?.toLowerCase();

      if (
        value === "protected" ||
        value === "drm" ||
        value === "encrypted"
      ) {
        return "protected";
      }

      if (value === "clear" || value === "unprotected") {
        return "clear";
      }

      if (value === "checking" || value === "pending") {
        return "checking";
      }

      return "unknown";
    }

    function getStreamType(record) {
      const explicit = text(
        record.streamType || record.trackType,
        32
      )?.toLowerCase();

      if (
        explicit === "video" ||
        explicit === "audio" ||
        explicit === "combined"
      ) {
        return explicit;
      }

      if (
        record.hasVideo === true &&
        record.hasAudio === true
      ) {
        return TYPE.COMBINED;
      }

      if (
        record.hasVideo === true &&
        record.hasAudio === false
      ) {
        return TYPE.VIDEO;
      }

      if (
        record.hasAudio === true &&
        record.hasVideo === false
      ) {
        return TYPE.AUDIO;
      }

      const mime = getMime(record);

      if (mime?.startsWith("audio/")) return TYPE.AUDIO;
      if (mime?.startsWith("video/")) return TYPE.VIDEO;

      return TYPE.OTHER;
    }

    function classify(record) {
      if (!isObject(record)) return TYPE.OTHER;

      const kind = getKind(record);
      const format = getFormat(record);
      const streamType = getStreamType(record);

      if (kind === "segment" || format === "M4S") {
        return TYPE.SEGMENT;
      }

      if (
        kind === "manifest" ||
        MANIFEST_FORMATS.has(format)
      ) {
        return TYPE.MANIFEST;
      }

      if (streamType === TYPE.COMBINED) {
        return TYPE.COMBINED;
      }

      if (streamType === TYPE.VIDEO) {
        return TYPE.VIDEO;
      }

      if (streamType === TYPE.AUDIO) {
        return TYPE.AUDIO;
      }

      if (VIDEO_FORMATS.has(format)) {
        return TYPE.VIDEO;
      }

      if (AUDIO_FORMATS.has(format)) {
        return TYPE.AUDIO;
      }

      return TYPE.OTHER;
    }

    // --------------------------------------------------
    // URL AND IDENTITY
    // --------------------------------------------------

    function isValidMediaUrl(value) {
      const url = text(value, 16384);

      if (!url) return false;

      try {
        const parsed = new URL(url);

        return (
          (
            parsed.protocol === "http:" ||
            parsed.protocol === "https:" ||
            parsed.protocol === "blob:"
          ) &&
          !parsed.username &&
          !parsed.password &&
          (
            parsed.protocol === "blob:" ||
            Boolean(parsed.hostname)
          )
        );
      } catch (_) {
        return false;
      }
    }

    function getIdentity(record) {
      if (hasValue(record.id)) {
        return String(record.id);
      }

      if (hasValue(record.representationId)) {
        return String(record.representationId);
      }

      if (hasValue(record.variantId)) {
        return String(record.variantId);
      }

      if (hasValue(record.itag)) {
        return "itag:" + String(record.itag);
      }

      return null;
    }

    function getStableKey(record) {
      const identity = getIdentity(record);

      if (identity) return "id:" + identity;

      const url = text(record.url, 16384);

      if (url) return "url:" + url;

      return null;
    }

    // --------------------------------------------------
    // VALIDATION
    // --------------------------------------------------

    function isFatalValidation(result) {
      if (!result || typeof result !== "object") return true;

      if (result.valid === false) return true;

      return (
        result.status === "blocked" ||
        result.status === "invalid" ||
        result.status === "unavailable" ||
        result.status === "unsupported"
      );
    }

    function validateCandidate(record, validator, options) {
      if (!isObject(record)) {
        return {
          valid: false,
          status: STATUS.INVALID,
          errors: ["invalid_media_record"]
        };
      }

      if (!isValidMediaUrl(record.url)) {
        return {
          valid: false,
          status: STATUS.INVALID,
          errors: ["invalid_media_url"]
        };
      }

      if (validator) {
        try {
          const validation = validator.validateRecord(
            record,
            options.context,
            options.validationOptions
          );

          if (isFatalValidation(validation)) {
            return {
              valid: false,
              status: validation.status || STATUS.INVALID,
              errors: validation.errors || ["media_validation_failed"],
              warnings: validation.warnings || [],
              validation
            };
          }

          return {
            valid: true,
            status: validation.status || STATUS.CANDIDATE,
            errors: [],
            warnings: validation.warnings || [],
            validation
          };
        } catch (error) {
          return {
            valid: false,
            status: STATUS.INVALID,
            errors: [
              error?.message || "media_validation_exception"
            ]
          };
        }
      }

      /*
      if (getProtection(record) === "protected") {
        return {
          valid: false,
          status: STATUS.BLOCKED,
          errors: ["protected_media"]
        };
      }
      */

      if (
        getKind(record) === "segment" ||
        getFormat(record) === "M4S"
      ) {
        return {
          valid: false,
          status: STATUS.INVALID,
          errors: ["standalone_segment_not_selectable"]
        };
      }

      return {
        valid: true,
        status: STATUS.CANDIDATE,
        errors: [],
        warnings: ["full_media_validator_unavailable"]
      };
    }

    // --------------------------------------------------
    // RANKING
    // --------------------------------------------------

    function rankRecords(records, ranker, options) {
      if (ranker && typeof ranker.sort === "function") {
        try {
          const sorted = ranker.sort(
            records,
            options.rankingOptions || {}
          );

          if (Array.isArray(sorted)) return sorted;
        } catch (_) {}
      }

      // Conservative fallback:
      // Sort only using explicit numeric metadata.
      return records.slice().sort((a, b) => {
        const aPixels =
          (number(a.width) || 0) *
          (number(a.height) || 0);

        const bPixels =
          (number(b.width) || 0) *
          (number(b.height) || 0);

        if (aPixels !== bPixels) {
          return bPixels - aPixels;
        }

        const aFps = number(a.fps) || 0;
        const bFps = number(b.fps) || 0;

        if (aFps !== bFps) {
          return bFps - aFps;
        }

        const aBitrate = number(a.bitrate) || 0;
        const bBitrate = number(b.bitrate) || 0;

        return bBitrate - aBitrate;
      });
    }

    // --------------------------------------------------
    // QUALITY LABELS
    // --------------------------------------------------

    function getQualityLabel(record) {
      const supplied = text(
        record.qualityLabel ||
        record.quality ||
        record.label,
        MAX_LABEL_LENGTH
      );

      if (supplied) return supplied;

      const width = number(record.width);
      const height = number(record.height);

      if (height && width) {
        return Math.round(height) + "p";
      }

      if (height) {
        return Math.round(height) + "p";
      }

      return "Unknown quality";
    }

    function getResolution(record) {
      const width = number(record.width);
      const height = number(record.height);

      if (!width && !height) return null;

      return {
        width: width ? Math.round(width) : null,
        height: height ? Math.round(height) : null,
        label: width && height
          ? Math.round(width) + " × " + Math.round(height)
          : height
            ? Math.round(height) + "p"
            : "Width " + Math.round(width)
      };
    }

    function getBitrate(record) {
      const bps = number(record.bitrate);

      if (bps) {
        return {
          value: bps,
          unit: "bps",
          source: "record.bitrate"
        };
      }

      const kbps = number(record.bitrateKbps);

      if (kbps) {
        return {
          value: kbps * 1000,
          unit: "bps",
          source: "record.bitrateKbps"
        };
      }

      return null;
    }

    // --------------------------------------------------
    // OPTION CREATION
    // --------------------------------------------------

    function createOption(record, validation, category) {
      const output = cloneRecord(record);

      const resolution = getResolution(record);
      const bitrate = getBitrate(record);

      return {
        id: getIdentity(record),
        key: getStableKey(record),
        category,
        status: validation.status || STATUS.CANDIDATE,

        title: getQualityLabel(record),

        format: getFormat(record),
        mimeType: getMime(record),

        streamType: getStreamType(record),

        resolution,
        bitrate,

        sizeBytes: number(record.sizeBytes),
        durationSeconds: number(record.durationSeconds),
        fps: number(record.fps),

        videoCodec: text(record.videoCodec, 256),
        audioCodec: text(record.audioCodec, 256),

        platform: text(record.platform, 64),
        source: text(record.source, 64),

        videoId: text(record.videoId, 256),
        representationId: text(record.representationId, 256),
        variantId: text(record.variantId, 256),
        itag: hasValue(record.itag)
          ? String(record.itag)
          : null,

        protection: getProtection(record),

        downloadable: record.downloadable === true,
        eligible: validation.valid === true,

        validationWarnings: validation.warnings || [],

        // Original record is retained for the download layer.
        media: output
      };
    }

    // --------------------------------------------------
    // FILTERS
    // --------------------------------------------------

    function matchesFilters(record, filters) {
      if (!isObject(filters)) return true;

      const format = getFormat(record);
      const streamType = getStreamType(record);

      if (
        Array.isArray(filters.formats) &&
        filters.formats.length > 0 &&
        !filters.formats.map(String).some(
          item => item.toUpperCase() === format
        )
      ) {
        return false;
      }

      if (
        Array.isArray(filters.streamTypes) &&
        filters.streamTypes.length > 0 &&
        !filters.streamTypes.includes(streamType)
      ) {
        return false;
      }

      const minHeight = number(filters.minHeight);
      const maxHeight = number(filters.maxHeight);
      const height = number(record.height);

      if (minHeight && (!height || height < minHeight)) {
        return false;
      }

      if (maxHeight && (!height || height > maxHeight)) {
        return false;
      }

      const minBitrate = number(filters.minBitrate);
      const maxBitrate = number(filters.maxBitrate);
      const bitrate = number(record.bitrate);

      if (minBitrate && (!bitrate || bitrate < minBitrate)) {
        return false;
      }

      if (maxBitrate && (!bitrate || bitrate > maxBitrate)) {
        return false;
      }

      if (
        filters.requireAudio === true &&
        record.hasAudio !== true
      ) {
        return false;
      }

      if (
        filters.requireVideo === true &&
        record.hasVideo !== true
      ) {
        return false;
      }

      if (
        filters.excludeUnknownResolution === true &&
        !height
      ) {
        return false;
      }

      if (
        filters.excludeUnknownBitrate === true &&
        !bitrate
      ) {
        return false;
      }

      return true;
    }

    // --------------------------------------------------
    // PAIRING RELATIONSHIPS
    // --------------------------------------------------

    function pairIds(record) {
      const fields = [
        "pairingGroupId",
        "selectionGroupId",
        "groupId",
        "audioGroupId",
        "videoGroupId"
      ];

      return fields
        .map(field => text(record[field], 256))
        .filter(Boolean);
    }

    function samePage(a, b) {
      if (!a.pageUrl || !b.pageUrl) return false;

      try {
        const first = new URL(a.pageUrl);
        const second = new URL(b.pageUrl);

        first.hash = "";
        second.hash = "";

        return first.href === second.href;
      } catch (_) {
        return false;
      }
    }

    function findExplicitPair(video, audio) {
      if (!isObject(video) || !isObject(audio)) {
        return {
          compatible: false,
          reason: "invalid_pair_records"
        };
      }

      const videoIds = pairIds(video);
      const audioIds = pairIds(audio);

      const common = videoIds.find(
        id => audioIds.includes(id)
      );

      if (common) {
        return {
          compatible: true,
          relationship: "explicit_group",
          groupId: common
        };
      }

      const sameVideoId =
        hasValue(video.videoId) &&
        hasValue(audio.videoId) &&
        String(video.videoId) === String(audio.videoId);

      const samePlatform =
        hasValue(video.platform) &&
        hasValue(audio.platform) &&
        String(video.platform).toLowerCase() ===
        String(audio.platform).toLowerCase();

      if (
        sameVideoId &&
        samePlatform &&
        samePage(video, audio)
      ) {
        return {
          compatible: true,
          relationship: "same_media_page",
          groupId: null
        };
      }

      return {
        compatible: false,
        reason: "no_explicit_pairing_relationship"
      };
    }

    // --------------------------------------------------
    // SELECTOR CLASS
    // --------------------------------------------------

    class MediaSelector {
      constructor(options) {
        const supplied = isObject(options)
          ? options
          : {};

        this.ranker = resolveRanker(supplied.ranker);
        this.validator = resolveValidator(supplied.validator);
        this.normalizer = resolveNormalizer(supplied.normalizer);

        this.options = {
          includeManifests: supplied.includeManifests !== false,
          includeUnknown: supplied.includeUnknown === true,
          includeCandidates: supplied.includeCandidates !== false,
          includeProtectionUnknown: supplied.includeProtectionUnknown !== false,
          maxInputItems: Math.min(
            number(supplied.maxInputItems) || MAX_INPUT_ITEMS,
            MAX_INPUT_ITEMS
          ),
          maxOutputItems: Math.min(
            number(supplied.maxOutputItems) || MAX_OUTPUT_ITEMS,
            MAX_OUTPUT_ITEMS
          ),
          context: supplied.context || null,
          validationOptions: supplied.validationOptions || {},
          rankingOptions: supplied.rankingOptions || {}
        };
      }

      // ----------------------------------------------
      // NORMALIZE INPUT
      // ----------------------------------------------

      normalizeInput(items, context) {
        if (!Array.isArray(items)) return [];

        const bounded = items.slice(
          0,
          this.options.maxInputItems
        );

        const normalized = [];

        for (const item of bounded) {
          if (!isObject(item)) continue;

          let record = cloneRecord(item);

          if (this.normalizer) {
            try {
              record = this.normalizer.normalize(
                item,
                context || this.options.context
              );
            } catch (_) {
              // Keep the original record for validation.
              record = cloneRecord(item);
            }
          }

          if (isObject(record)) {
            normalized.push(record);
          }
        }

        return normalized;
      }

      // ----------------------------------------------
      // BUILD ALL SELECTABLE OPTIONS
      // ----------------------------------------------

      buildOptions(items, filters, context) {
        const records = this.normalizeInput(items, context);

        const groups = {
          video: [],
          audio: [],
          combined: [],
          manifests: [],
          other: [],
          rejected: []
        };

        const seen = new Set();

        for (const record of records) {
          const key = getStableKey(record);

          if (key && seen.has(key)) {
            continue;
          }

          if (key) seen.add(key);

          const category = classify(record);

          if (category === TYPE.SEGMENT) {
            groups.rejected.push({
              record,
              reason: "standalone_segment_not_selectable"
            });
            continue;
          }

          if (
            category === TYPE.MANIFEST &&
            !this.options.includeManifests
          ) {
            continue;
          }

          if (
            category === TYPE.OTHER &&
            !this.options.includeUnknown
          ) {
            continue;
          }

          const validation = validateCandidate(
            record,
            this.validator,
            {
              context: context || this.options.context,
              validationOptions: this.options.validationOptions
            }
          );

          if (!validation.valid) {
            groups.rejected.push({
              record,
              reason: validation.status,
              errors: validation.errors
            });
            continue;
          }

          if (
            !this.options.includeProtectionUnknown &&
            getProtection(record) === "unknown"
          ) {
            continue;
          }

          if (!matchesFilters(record, filters)) {
            continue;
          }

          if (
            !this.options.includeCandidates &&
            validation.status !== STATUS.READY
          ) {
            continue;
          }

          const option = createOption(
            record,
            validation,
            category
          );

          switch (category) {
            case TYPE.VIDEO:
              groups.video.push(option);
              break;

            case TYPE.AUDIO:
              groups.audio.push(option);
              break;

            case TYPE.COMBINED:
              groups.combined.push(option);
              break;

            case TYPE.MANIFEST:
              groups.manifests.push(option);
              break;

            default:
              groups.other.push(option);
              break;
          }
        }

        groups.video = rankRecords(
          groups.video,
          this.ranker,
          this.options
        );

        groups.combined = rankRecords(
          groups.combined,
          this.ranker,
          this.options
        );

        groups.audio = rankRecords(
          groups.audio,
          this.ranker,
          this.options
        );

        const all = [
          ...groups.video,
          ...groups.combined,
          ...groups.audio,
          ...groups.manifests,
          ...groups.other
        ].slice(0, this.options.maxOutputItems);

        return resultObject({
          groups,
          options: all,
          total: records.length,
          selectable: all.length,
          rejected: groups.rejected.length,
          truncated: Math.max(
            0,
            records.length - this.options.maxInputItems
          )
        });
      }

      // ----------------------------------------------
      // VIDEO OPTIONS
      // ----------------------------------------------

      getVideoOptions(items, filters, context) {
        const result = this.buildOptions(
          items,
          filters,
          context
        );

        return resultObject({
          options: [
            ...result.groups.combined,
            ...result.groups.video
          ],
          total: result.groups.combined.length +
            result.groups.video.length
        });
      }

      // ----------------------------------------------
      // AUDIO OPTIONS
      // ----------------------------------------------

      getAudioOptions(items, filters, context) {
        const result = this.buildOptions(
          items,
          filters,
          context
        );

        return resultObject({
          options: result.groups.audio,
          total: result.groups.audio.length
        });
      }

      // ----------------------------------------------
      // MANIFEST OPTIONS
      // ----------------------------------------------

      getManifestOptions(items, context) {
        const result = this.buildOptions(
          items,
          null,
          context
        );

        return resultObject({
          options: result.groups.manifests,
          total: result.groups.manifests.length
        });
      }

      // ----------------------------------------------
      // EXPLICIT AUDIO MATCHING
      // ----------------------------------------------

      findCompatibleAudio(videoRecord, audioRecords) {
        if (!isObject(videoRecord) || !Array.isArray(audioRecords)) {
          return resultObject({
            compatible: false,
            matches: [],
            reason: "invalid_pairing_input"
          });
        }

        const matches = [];

        for (
          const audioRecord of audioRecords.slice(
            0,
            MAX_PAIR_CANDIDATES
          )
        ) {
          if (!isObject(audioRecord)) continue;

          if (classify(audioRecord) !== TYPE.AUDIO) {
            continue;
          }

          const relationship = findExplicitPair(
            videoRecord,
            audioRecord
          );

          if (!relationship.compatible) continue;

          const validation = this.validator?.validatePair
            ? this.validator.validatePair(
                videoRecord,
                audioRecord,
                this.options.validationOptions
              )
            : null;

          if (validation && validation.valid === false) {
            continue;
          }

          matches.push({
            audio: cloneRecord(audioRecord),
            relationship,
            validation
          });
        }

        const sorted = matches.sort((a, b) => {
          const aBitrate = number(a.audio.bitrate) || 0;
          const bBitrate = number(b.audio.bitrate) || 0;

          return bBitrate - aBitrate;
        });

        return resultObject({
          compatible: sorted.length > 0,
          matches: sorted,
          total: sorted.length,
          reason: sorted.length > 0
            ? "explicit_audio_matches_found"
            : "no_verified_audio_match"
        });
      }

      // ----------------------------------------------
      // BUILD VIDEO + AUDIO SELECTION
      // ----------------------------------------------

      createPairSelection(videoRecord, audioRecord) {
        if (!isObject(videoRecord) || !isObject(audioRecord)) {
          return resultObject({
            valid: false,
            status: STATUS.INVALID,
            errors: ["video_and_audio_records_required"]
          });
        }

        const relationship = findExplicitPair(
          videoRecord,
          audioRecord
        );

        if (!relationship.compatible) {
          return resultObject({
            valid: false,
            status: STATUS.INVALID,
            errors: [relationship.reason]
          });
        }

        if (!this.validator?.validatePair) {
          return resultObject({
            valid: true,
            status: STATUS.CANDIDATE,
            eligible: false,
            ready: false,
            errors: [],
            warnings: [
              "pair_validation_dependency_unavailable"
            ],
            video: cloneRecord(videoRecord),
            audio: cloneRecord(audioRecord),
            relationship
          });
        }

        const validation = this.validator.validatePair(
          videoRecord,
          audioRecord,
          this.options.validationOptions
        );

        if (!validation.valid) {
          return resultObject({
            valid: false,
            status: STATUS.INVALID,
            errors: validation.errors || ["pair_validation_failed"],
            warnings: validation.warnings || [],
            relationship
          });
        }

        return resultObject({
          valid: true,
          status: validation.status || STATUS.CANDIDATE,
          eligible: validation.eligible === true,
          ready: false,
          errors: [],
          warnings: validation.warnings || [],
          video: cloneRecord(videoRecord),
          audio: cloneRecord(audioRecord),
          relationship,
          validation
        });
      }

      // ----------------------------------------------
      // SELECT A SPECIFIC OPTION
      // ----------------------------------------------

      selectById(options, id) {
        if (!Array.isArray(options) || !hasValue(id)) {
          return resultObject({
            found: false,
            option: null,
            reason: "invalid_selection_id"
          });
        }

        const selected = options.find(option =>
          option &&
          (
            String(option.id) === String(id) ||
            String(option.key) === String(id) ||
            String(option.representationId) === String(id) ||
            String(option.variantId) === String(id) ||
            String(option.itag) === String(id)
          )
        );

        if (!selected) {
          return resultObject({
            found: false,
            option: null,
            reason: "selected_media_option_not_found"
          });
        }

        return resultObject({
          found: true,
          option: selected,
          reason: "media_option_selected"
        });
      }

      // ----------------------------------------------
      // SELECT HIGHEST ACTUAL AVAILABLE QUALITY
      // ----------------------------------------------

      selectBestVideo(items, filters, context) {
        const result = this.getVideoOptions(
          items,
          filters,
          context
        );

        const options = result.options;

        if (options.length === 0) {
          return resultObject({
            found: false,
            selected: null,
            reason: "no_valid_video_options"
          });
        }

        // Combined streams are preferred only when the ranker
        // has already placed them at the top of this list.
        const selected = options[0];

        return resultObject({
          found: true,
          selected,
          options,
          reason: "highest_ranked_available_video"
        });
      }

      // ----------------------------------------------
      // SELECT HIGHEST ACTUAL AUDIO QUALITY
      // ----------------------------------------------

      selectBestAudio(items, filters, context) {
        const result = this.getAudioOptions(
          items,
          filters,
          context
        );

        if (result.options.length === 0) {
          return resultObject({
            found: false,
            selected: null,
            reason: "no_valid_audio_options"
          });
        }

        return resultObject({
          found: true,
          selected: result.options[0],
          options: result.options,
          reason: "highest_ranked_available_audio"
        });
      }

      // ----------------------------------------------
      // GROUP OPTIONS FOR UI
      // ----------------------------------------------

      groupForDisplay(items, filters, context) {
        const result = this.buildOptions(
          items,
          filters,
          context
        );

        return resultObject({
          video: result.groups.video,
          combined: result.groups.combined,
          audio: result.groups.audio,
          manifests: result.groups.manifests,
          other: result.groups.other,
          rejected: result.groups.rejected,
          total: result.total,
          selectable: result.selectable
        });
      }

      // ----------------------------------------------
      // SELECTION SUMMARY
      // ----------------------------------------------

      getSummary(items, filters, context) {
        const result = this.buildOptions(
          items,
          filters,
          context
        );

        return {
          version: VERSION,
          totalDetected: result.total,
          totalSelectable: result.selectable,

          video: result.groups.video.length,
          combined: result.groups.combined.length,
          audio: result.groups.audio.length,
          manifests: result.groups.manifests.length,
          other: result.groups.other.length,

          rejected: result.rejected,

          highestVideo: result.groups.combined[0] ||
            result.groups.video[0] ||
            null,

          highestAudio: result.groups.audio[0] || null
        };
      }
    }

    // --------------------------------------------------
    // FACTORY
    // --------------------------------------------------

    function createMediaSelector(options) {
      return new MediaSelector(options);
    }

    // --------------------------------------------------
    // DEFAULT API
    // --------------------------------------------------

    function buildOptions(items, filters, context, options) {
      return createMediaSelector(options).buildOptions(
        items,
        filters,
        context
      );
    }

    function selectBestVideo(items, filters, context, options) {
      return createMediaSelector(options).selectBestVideo(
        items,
        filters,
        context
      );
    }

    function selectBestAudio(items, filters, context, options) {
      return createMediaSelector(options).selectBestAudio(
        items,
        filters,
        context
      );
    }

    function validatePair(video, audio, options) {
      return createMediaSelector(options).createPairSelection(
        video,
        audio
      );
    }

    // --------------------------------------------------
    // PUBLIC EXPORTS
    // --------------------------------------------------

    return Object.freeze({
      VERSION,

      TYPE,
      STATUS,

      createMediaSelector,

      buildOptions,
      selectBestVideo,
      selectBestAudio,
      validatePair,

      classify,
      getStreamType,
      getQualityLabel,
      getResolution,
      getBitrate,

      isValidMediaUrl,
      findExplicitPair
    });
  }
);
