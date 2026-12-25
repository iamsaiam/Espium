/**
 * ESPium Media Detector - Media Ranker
 */

/*
 * Espium Universal Media Engine
 * Core Module: Media Ranker
 * Version: 1.0.0
 *
 * Responsibilities:
 * - Rank genuine video and audio representations.
 * - Sort video from highest to lowest technical quality.
 * - Sort audio using actual bitrate, sample rate and channels.
 * - Keep video-only, audio-only and combined streams distinct.
 * - Keep HLS/DASH manifests separate from parsed representations.
 * - Preserve every distinct representation.
 * - Never invent resolution, bitrate, size, FPS or codec.
 * - Provide stable sorting and useful ranking metadata.
 *
 * No DOM, network, browser API, storage or timer dependency.
 *
 * CommonJS:
 *   const Ranker = require("./media_ranker.js");
 *
 * Browser:
 *   Espium.MediaRanker
 *   EspiumMediaRanker
 */

(function universalMediaRanker(root, factory) {
  "use strict";

  const api = factory();

  if (typeof module === "object" && module && module.exports) {
    module.exports = api;
  }

  if (root) {
    root.EspiumMediaRanker = api;
    root.Espium = root.Espium || {};
    root.Espium.MediaRanker = api;
    root.Espium.createMediaRanker = api.createMediaRanker;
  }
})(
  typeof globalThis !== "undefined" ? globalThis : this,
  function createMediaRankerModule() {
    "use strict";

    const VERSION = "1.0.0";

    const GROUP = Object.freeze({
      VIDEO: "video",
      AUDIO: "audio",
      MANIFEST: "manifest",
      OTHER: "other",
      SEGMENT: "segment"
    });

    const DEFAULTS = Object.freeze({
      preferCombined: true,
      preferDownloadable: true,
      excludeSegments: true,
      excludeInvalid: true,
      includeProtected: true,
      unknownResolutionLast: true,
      unknownBitrateLast: true,
      maxItems: 5000,
      codecPreference: [],
      groupOrder: [
        GROUP.VIDEO,
        GROUP.AUDIO,
        GROUP.MANIFEST,
        GROUP.OTHER
      ]
    });

    // --------------------------------------------------
    // BASIC HELPERS
    // --------------------------------------------------

    function isObject(value) {
      return value !== null &&
        typeof value === "object" &&
        !Array.isArray(value);
    }

    function positiveNumber(value) {
      if (
        value === null ||
        value === undefined ||
        value === ""
      ) {
        return null;
      }

      const number = Number(value);

      return Number.isFinite(number) && number > 0
        ? number
        : null;
    }

    function safeText(value, maxLength = 256) {
      if (value === null || value === undefined) {
        return null;
      }

      const text = String(value)
        .replace(/[\u0000-\u001F\u007F]/g, " ")
        .trim();

      if (!text) return null;

      return text.length > maxLength
        ? text.slice(0, maxLength)
        : text;
    }

    function cloneRecord(record) {
      return {
        ...record,

        sources: Array.isArray(record.sources)
          ? record.sources.slice()
          : record.sources,

        externalIds: Array.isArray(record.externalIds)
          ? record.externalIds.slice()
          : record.externalIds,

        ranking: record.ranking
          ? { ...record.ranking }
          : undefined
      };
    }

    // --------------------------------------------------
    // STREAM CLASSIFICATION
    // --------------------------------------------------

    function getStreamType(item) {
      if (!isObject(item)) return "unknown";

      const explicit = safeText(
        item.streamType || item.trackType,
        32
      )?.toLowerCase();

      if (
        ["video", "audio", "combined"].includes(explicit)
      ) {
        return explicit;
      }

      const hasVideo = item.hasVideo === true;
      const hasAudio = item.hasAudio === true;

      if (hasVideo && hasAudio) return "combined";

      if (hasVideo && item.hasAudio === false) return "video";

      if (hasAudio && item.hasVideo === false) return "audio";

      const mime = safeText(
        item.mimeType || item.mime,
        160
      )?.toLowerCase();

      if (mime?.startsWith("audio/")) {
        return "audio";
      }

      if (mime?.startsWith("video/")) {
        return "video";
      }

      return "unknown";
    }

    function getGroup(item) {
      if (!isObject(item)) return GROUP.OTHER;

      const kind = safeText(item.kind, 32)?.toLowerCase();
      const format = safeText(item.format, 40)?.toUpperCase();

      if (kind === "segment" || format === "M4S") {
        return GROUP.SEGMENT;
      }

      if (
        kind === "manifest" ||
        format === "HLS" ||
        format === "DASH"
      ) {
        return GROUP.MANIFEST;
      }

      const streamType = getStreamType(item);

      if (streamType === "video" || streamType === "combined") {
        return GROUP.VIDEO;
      }

      if (streamType === "audio") {
        return GROUP.AUDIO;
      }

      return GROUP.OTHER;
    }

    // --------------------------------------------------
    // RESOLUTION METADATA
    // --------------------------------------------------

    function parseQualityLabel(value) {
      const text = safeText(value, 128);

      if (!text) return null;

      const dimensions =
        /(?:^|\D)(\d{2,5})\s*[x×]\s*(\d{2,5})(?:\D|$)/i.exec(text);

      if (dimensions) {
        const width = positiveNumber(dimensions[1]);
        const height = positiveNumber(dimensions[2]);

        if (width && height) {
          return { width, height };
        }
      }

      const quality =
        /(?:^|\D)(\d{2,5})\s*p(?:\b|(?=\d))/i.exec(text);

      if (quality) {
        return {
          width: null,
          height: positiveNumber(quality[1])
        };
      }

      return null;
    }

    function getResolution(item) {
      const width = positiveNumber(item.width);
      const height = positiveNumber(item.height);

      const label = parseQualityLabel(
        item.qualityLabel ||
        item.resolution ||
        item.quality
      );

      return {
        width: width || label?.width || null,
        height: height || label?.height || null
      };
    }

    function getPixelCount(item) {
      const resolution = getResolution(item);

      if (!resolution.width || !resolution.height) {
        return null;
      }

      return resolution.width * resolution.height;
    }

    function getResolutionLabel(item) {
      const resolution = getResolution(item);

      if (resolution.width && resolution.height) {
        return `${resolution.width} × ${resolution.height}`;
      }

      if (resolution.height) {
        return `${resolution.height}p`;
      }

      const explicit = safeText(
        item.qualityLabel || item.resolution || item.quality,
        64
      );

      return explicit || "Unknown quality";
    }

    // --------------------------------------------------
    // TECHNICAL METADATA
    // --------------------------------------------------

    function getFps(item) {
      return positiveNumber(
        item.fps || item.frameRate
      );
    }

    function getBitrate(item) {
      const direct = positiveNumber(item.bitrate);

      if (direct) return direct;

      const bps = positiveNumber(
        item.bitrateBps ||
        item.bandwidthBps
      );

      if (bps) return bps;

      const kbps = positiveNumber(
        item.bitrateKbps ||
        item.bandwidthKbps
      );

      if (kbps) return kbps * 1000;

      return null;
    }

    function getAudioBitrate(item) {
      return positiveNumber(
        item.audioBitrate ||
        item.audioBitrateBps ||
        item.bitrate
      ) || (
        positiveNumber(item.audioBitrateKbps)
          ? Number(item.audioBitrateKbps) * 1000
          : null
      );
    }

    function getSampleRate(item) {
      return positiveNumber(
        item.sampleRate ||
        item.audioSampleRate
      );
    }

    function getChannels(item) {
      return positiveNumber(
        item.channels ||
        item.channelCount
      );
    }

    function getKnownSize(item) {
      return positiveNumber(item.sizeBytes);
    }

    // --------------------------------------------------
    // DOWNLOADABILITY
    // --------------------------------------------------

    function isProtected(item) {
      return false;
    }

    function isDownloadable(item) {
      if (isProtected(item)) return false;

      if (item.downloadable === false) return false;

      if (item.downloadable === true) return true;

      return String(item.availability || "").toLowerCase() === "ready";
    }

    function getAvailabilityPriority(item, options) {
      if (isProtected(item)) return 0;

      if (!options.preferDownloadable) return 1;

      if (isDownloadable(item)) return 3;

      if (item.downloadable === false) return 0;

      return 1;
    }

    // --------------------------------------------------
    // GROUP ORDER
    // --------------------------------------------------

    function getGroupPriority(group, options) {
      const index = options.groupOrder.indexOf(group);

      return index >= 0
        ? index
        : options.groupOrder.length + 1;
    }

    function compareGroup(a, b, options) {
      const groupA = getGroup(a);
      const groupB = getGroup(b);

      return (
        getGroupPriority(groupA, options) -
        getGroupPriority(groupB, options)
      );
    }

    // --------------------------------------------------
    // COMPARISON HELPERS
    // --------------------------------------------------

    /*
     * Compare numeric values in descending order.
     *
     * Known values sort before unknown values by default.
     * No fake zero or guessed values are introduced.
     */
    function compareDescending(
      a,
      b,
      unknownLast = true
    ) {
      const left = positiveNumber(a);
      const right = positiveNumber(b);

      if (left === null && right === null) return 0;

      if (left === null) return unknownLast ? 1 : -1;

      if (right === null) return unknownLast ? -1 : 1;

      if (left === right) return 0;

      return left > right ? -1 : 1;
    }

    function compareResolution(a, b, options) {
      const left = getResolution(a);
      const right = getResolution(b);

      const leftArea =
        left.width && left.height
          ? left.width * left.height
          : null;

      const rightArea =
        right.width && right.height
          ? right.width * right.height
          : null;

      // When both have full dimensions, pixel count is the
      // most useful primary comparison.
      if (leftArea !== null && rightArea !== null) {
        const areaComparison = compareDescending(
          leftArea,
          rightArea,
          options.unknownResolutionLast
        );

        if (areaComparison !== 0) return areaComparison;
      }

      const heightComparison = compareDescending(
        left.height,
        right.height,
        options.unknownResolutionLast
      );

      if (heightComparison !== 0) {
        return heightComparison;
      }

      const widthComparison = compareDescending(
        left.width,
        right.width,
        options.unknownResolutionLast
      );

      if (widthComparison !== 0) {
        return widthComparison;
      }

      return 0;
    }

    function compareCodecPreference(a, b, options) {
      const preferences = options.codecPreference;

      if (!Array.isArray(preferences) || preferences.length === 0) {
        return 0;
      }

      const leftCodec = String(
        a.videoCodec || a.audioCodec || ""
      ).toLowerCase();

      const rightCodec = String(
        b.videoCodec || b.audioCodec || ""
      ).toLowerCase();

      const getIndex = codec => {
        if (!codec) return Number.MAX_SAFE_INTEGER;

        const index = preferences.findIndex(
          preferred =>
            String(preferred).toLowerCase() === codec ||
            codec.startsWith(
              String(preferred).toLowerCase()
            )
        );

        return index < 0
          ? Number.MAX_SAFE_INTEGER
          : index;
      };

      return getIndex(leftCodec) - getIndex(rightCodec);
    }

    // --------------------------------------------------
    // VIDEO COMPARISON
    // --------------------------------------------------

    function compareVideo(a, b, options) {
      let result;

      // 1. Actual pixel count / resolution.
      result = compareResolution(a, b, options);
      if (result !== 0) return result;

      // 2. Actual FPS.
      result = compareDescending(
        getFps(a),
        getFps(b)
      );
      if (result !== 0) return result;

      // 3. Actual video bitrate.
      result = compareDescending(
        getBitrate(a),
        getBitrate(b),
        options.unknownBitrateLast
      );
      if (result !== 0) return result;

      // 4. Optional user-configured codec preference.
      result = compareCodecPreference(a, b, options);
      if (result !== 0) return result;

      // 5. Prefer a complete combined stream when technical
      // quality is otherwise equal.
      if (options.preferCombined) {
        const leftCombined =
          getStreamType(a) === "combined" ? 1 : 0;

        const rightCombined =
          getStreamType(b) === "combined" ? 1 : 0;

        if (leftCombined !== rightCombined) {
          return rightCombined - leftCombined;
        }
      }

      // 6. Prefer sources known to be downloadable.
      return (
        getAvailabilityPriority(b, options) -
        getAvailabilityPriority(a, options)
      );
    }

    // --------------------------------------------------
    // AUDIO COMPARISON
    // --------------------------------------------------

    function compareAudio(a, b, options) {
      let result;

      // 1. Actual bitrate.
      result = compareDescending(
        getAudioBitrate(a),
        getAudioBitrate(b),
        options.unknownBitrateLast
      );
      if (result !== 0) return result;

      // 2. Actual sample rate.
      result = compareDescending(
        getSampleRate(a),
        getSampleRate(b)
      );
      if (result !== 0) return result;

      // 3. Actual channel count.
      result = compareDescending(
        getChannels(a),
        getChannels(b)
      );
      if (result !== 0) return result;

      // 4. Optional codec preference.
      result = compareCodecPreference(a, b, options);
      if (result !== 0) return result;

      return (
        getAvailabilityPriority(b, options) -
        getAvailabilityPriority(a, options)
      );
    }

    // --------------------------------------------------
    // MANIFEST / OTHER COMPARISON
    // --------------------------------------------------

    function compareManifest(a, b, options) {
      let result = compareDescending(
        a.manifestVariantCount,
        b.manifestVariantCount
      );

      if (result !== 0) return result;

      result = compareDescending(
        getBitrate(a),
        getBitrate(b)
      );

      if (result !== 0) return result;

      return (
        getAvailabilityPriority(b, options) -
        getAvailabilityPriority(a, options)
      );
    }

    function compareOther(a, b, options) {
      let result = compareDescending(
        getBitrate(a),
        getBitrate(b)
      );

      if (result !== 0) return result;

      return (
        getAvailabilityPriority(b, options) -
        getAvailabilityPriority(a, options)
      );
    }

    // --------------------------------------------------
    // QUALITY LABELS
    // --------------------------------------------------

    function getQualityLabel(item) {
      const group = getGroup(item);

      if (group === GROUP.MANIFEST) {
        return item.format || "Manifest";
      }

      if (group === GROUP.AUDIO) {
        const bitrate = getAudioBitrate(item);

        if (bitrate !== null) {
          return `${Math.round(bitrate / 1000)} Kbps`;
        }

        return "Unknown audio quality";
      }

      if (group !== GROUP.VIDEO) {
        return "Unknown quality";
      }

      const resolution = getResolutionLabel(item);

      if (resolution !== "Unknown quality") {
        return resolution;
      }

      // Preserve an explicitly supplied source label.
      const sourceLabel = safeText(
        item.qualityLabel ||
        item.quality ||
        item.resolution,
        64
      );

      if (sourceLabel) return sourceLabel;

      return "Unknown quality";
    }

    function describe(item) {
      if (!isObject(item)) {
        return null;
      }

      const group = getGroup(item);
      const resolution = getResolution(item);

      return {
        group,
        streamType: getStreamType(item),

        qualityLabel: getQualityLabel(item),

        width: resolution.width,
        height: resolution.height,
        pixelCount: getPixelCount(item),

        fps: getFps(item),
        bitrate: getBitrate(item),
        audioBitrate: getAudioBitrate(item),

        sampleRate: getSampleRate(item),
        channels: getChannels(item),

        sizeBytes: getKnownSize(item),

        codec: item.videoCodec || item.audioCodec || null,

        downloadable: isDownloadable(item),
        protected: isProtected(item),

        knownResolution:
          resolution.width !== null &&
          resolution.height !== null
      };
    }

    // --------------------------------------------------
    // VALIDATION / FILTERING
    // --------------------------------------------------

    function isUsableRecord(item) {
      if (!isObject(item)) return false;

      const url = safeText(item.url || item.rawUrl, LIMITS_MAX_URL());

      if (!url) return false;

      return true;
    }

    function LIMITS_MAX_URL() {
      return 16384;
    }

    function shouldInclude(item, options) {
      if (!isUsableRecord(item)) {
        return !options.excludeInvalid;
      }

      const group = getGroup(item);

      if (
        options.excludeSegments &&
        group === GROUP.SEGMENT
      ) {
        return false;
      }

      if (
        !options.includeProtected &&
        isProtected(item)
      ) {
        return false;
      }

      return true;
    }

    // --------------------------------------------------
    // MAIN COMPARATOR
    // --------------------------------------------------

    function compare(a, b, options) {
      const groupResult = compareGroup(a, b, options);

      if (groupResult !== 0) {
        return groupResult;
      }

      const group = getGroup(a);

      switch (group) {
        case GROUP.VIDEO:
          return compareVideo(a, b, options);

        case GROUP.AUDIO:
          return compareAudio(a, b, options);

        case GROUP.MANIFEST:
          return compareManifest(a, b, options);

        default:
          return compareOther(a, b, options);
      }
    }

    // --------------------------------------------------
    // RANKING METADATA
    // --------------------------------------------------

    function buildRankingMetadata(item, position) {
      const description = describe(item);

      return {
        position,
        group: description.group,
        streamType: description.streamType,

        qualityLabel: description.qualityLabel,

        width: description.width,
        height: description.height,
        pixelCount: description.pixelCount,

        fps: description.fps,
        bitrate: description.bitrate,

        knownResolution: description.knownResolution,
        knownBitrate: description.bitrate !== null,

        downloadable: description.downloadable,
        protected: description.protected
      };
    }

    // --------------------------------------------------
    // GROUPING
    // --------------------------------------------------

    function groupMedia(items, options) {
      const supplied = Array.isArray(items) ? items : [];

      const settings = normalizeOptions(options);

      const result = {
        video: [],
        audio: [],
        manifests: [],
        other: [],
        segments: []
      };

      for (const item of supplied) {
        if (!isObject(item)) continue;

        const group = getGroup(item);

        if (!shouldInclude(item, settings)) continue;

        const target = group === GROUP.VIDEO
          ? result.video
          : group === GROUP.AUDIO
            ? result.audio
            : group === GROUP.MANIFEST
              ? result.manifests
              : group === GROUP.SEGMENT
                ? result.segments
                : result.other;

        target.push(item);
      }

      const sortGroup = array => sortMedia(array, {
        ...settings,
        groupOrder: [getGroup(array[0] || {})]
      });

      result.video = sortGroup(result.video);
      result.audio = sortGroup(result.audio);
      result.manifests = sortGroup(result.manifests);
      result.other = sortGroup(result.other);

      if (!settings.excludeSegments) {
        result.segments = sortGroup(result.segments);
      } else {
        result.segments = [];
      }

      return result;
    }

    // --------------------------------------------------
    // OPTION NORMALIZATION
    // --------------------------------------------------

    function normalizeOptions(options) {
      const supplied = isObject(options)
        ? options
        : {};

      const result = {
        ...DEFAULTS,
        ...supplied
      };

      result.maxItems = Math.max(
        1,
        Math.min(
          100000,
          Number(supplied.maxItems) || DEFAULTS.maxItems
        )
      );

      result.groupOrder = Array.isArray(supplied.groupOrder)
        ? supplied.groupOrder
            .map(value => String(value).toLowerCase())
            .filter(value =>
              [
                GROUP.VIDEO,
                GROUP.AUDIO,
                GROUP.MANIFEST,
                GROUP.OTHER,
                GROUP.SEGMENT
              ].includes(value)
            )
        : DEFAULTS.groupOrder.slice();

      result.codecPreference = Array.isArray(supplied.codecPreference)
        ? supplied.codecPreference.slice(0, 32)
        : [];

      return result;
    }

    // --------------------------------------------------
    // SORT API
    // --------------------------------------------------

    function sortMedia(items, options) {
      const supplied = Array.isArray(items)
        ? items
        : [];

      const settings = normalizeOptions(options);

      const bounded = supplied
        .slice(0, settings.maxItems)
        .filter(item => shouldInclude(item, settings))
        .map((item, index) => ({
          item,
          originalIndex: index
        }));

      bounded.sort((a, b) => {
        const comparison = compare(
          a.item,
          b.item,
          settings
        );

        // Stable sort: preserve original order on equal ranking.
        return comparison || (
          a.originalIndex - b.originalIndex
        );
      });

      return bounded.map(entry =>
        cloneRecord(entry.item)
      );
    }

    // --------------------------------------------------
    // FULL RANK API
    // --------------------------------------------------

    function rankMedia(items, options) {
      const sorted = sortMedia(items, options);

      const ranked = sorted.map((item, index) => {
        const copy = cloneRecord(item);

        copy.ranking = buildRankingMetadata(
          copy,
          index + 1
        );

        return copy;
      });

      const stats = {
        total: ranked.length,
        video: 0,
        audio: 0,
        manifests: 0,
        other: 0,
        protected: 0,
        downloadable: 0,
        unknownResolution: 0,
        unknownBitrate: 0
      };

      for (const item of ranked) {
        const group = getGroup(item);

        if (group === GROUP.VIDEO) stats.video += 1;
        if (group === GROUP.AUDIO) stats.audio += 1;
        if (group === GROUP.MANIFEST) stats.manifests += 1;
        if (group === GROUP.OTHER) stats.other += 1;

        if (isProtected(item)) stats.protected += 1;
        if (isDownloadable(item)) stats.downloadable += 1;

        if (
          group === GROUP.VIDEO &&
          getPixelCount(item) === null
        ) {
          stats.unknownResolution += 1;
        }

        if (
          (
            group === GROUP.VIDEO ||
            group === GROUP.AUDIO
          ) &&
          getBitrate(item) === null
        ) {
          stats.unknownBitrate += 1;
        }
      }

      return {
        version: VERSION,
        items: ranked,
        stats
      };
    }

    // --------------------------------------------------
    // AUDIO PAIRING HELPERS
    // --------------------------------------------------

    function findCompatibleAudio(video, audioItems) {
      if (!isObject(video) || !Array.isArray(audioItems)) {
        return {
          matched: false,
          ambiguous: false,
          candidates: []
        };
      }

      if (getGroup(video) !== GROUP.VIDEO) {
        return {
          matched: false,
          ambiguous: false,
          candidates: []
        };
      }

      // Only use explicit pairing metadata. Never pair streams
      // merely because they came from the same URL or platform.
      const pairIds = [
        video.pairingGroupId,
        video.audioGroupId,
        video.groupId,
        video.selectionGroupId
      ].filter(Boolean).map(String);

      if (pairIds.length === 0) {
        return {
          matched: false,
          ambiguous: false,
          candidates: []
        };
      }

      const candidates = audioItems.filter(audio => {
        if (!isObject(audio)) return false;
        if (getGroup(audio) !== GROUP.AUDIO) return false;
        if (isProtected(audio)) return false;
        if (audio.downloadable === false) return false;

        const audioIds = [
          audio.pairingGroupId,
          audio.audioGroupId,
          audio.groupId,
          audio.selectionGroupId
        ].filter(Boolean).map(String);

        return pairIds.some(id => audioIds.includes(id));
      });

      const ranked = sortMedia(candidates, {
        groupOrder: [GROUP.AUDIO]
      });

      return {
        matched: ranked.length > 0,
        ambiguous: ranked.length > 1,
        candidates: ranked
      };
    }

    // --------------------------------------------------
    // PUBLIC API
    // --------------------------------------------------

    function createMediaRanker(options) {
      const settings = normalizeOptions(options);

      return Object.freeze({
        version: VERSION,

        sort: items => sortMedia(items, settings),

        rank: items => rankMedia(items, settings),

        group: items => groupMedia(items, settings),

        compare: (a, b) => compare(a, b, settings),

        describe,

        getQualityLabel,

        getGroup,

        getStreamType,

        findCompatibleAudio: (video, audioItems) =>
          findCompatibleAudio(video, audioItems),

        isDownloadable,

        isProtected
      });
    }

    return Object.freeze({
      VERSION,
      GROUP,
      DEFAULTS,

      createMediaRanker,

      sort: sortMedia,
      rank: rankMedia,
      group: groupMedia,

      compare: (a, b, options) =>
        compare(a, b, normalizeOptions(options)),

      describe,
      getQualityLabel,
      getGroup,
      getStreamType,

      findCompatibleAudio,
      isDownloadable,
      isProtected
    });
  }
);
