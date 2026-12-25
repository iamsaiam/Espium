/**
 * ESPium Media Detector - Media Deduplicator
 */

/*
 * Espium Universal Media Engine
 * Core module: Media Deduplicator
 * Version: 1.0.0
 *
 * Purpose
 * -------
 * Merge repeated observations of the SAME media representation without
 * accidentally collapsing different qualities, tracks, codecs or formats.
 *
 * Design guarantees
 * -----------------
 * - Never rewrites, sorts, strips or otherwise mutates a media URL.
 * - Only removes a URL fragment when creating an internal identity key
 *   (fragments are not sent in HTTP requests). The original URL is retained.
 * - Does not merge records with conflicting explicit representation identity
 *   or contradictory, known stream characteristics.
 * - Sparse observations may enrich a uniquely matching richer observation.
 * - Ambiguous observations are kept separately rather than guessed together.
 * - Keeps source/provenance information and records metadata conflicts.
 * - Bounds record count, URL/text sizes, candidate fan-out and cache lifetime.
 * - Uses no network, DOM, browser API, timer, storage or platform-specific API.
 *
 * Loading
 * -------
 * Classic-script compatible. It exposes:
 *   globalThis.EspiumMediaDeduplicator
 *   globalThis.Espium.MediaDeduplicator
 *   globalThis.Espium.createMediaDeduplicator
 * It also supports CommonJS for unit tests/tooling.
 *
 * Expected record shape (all fields except url are optional):
 * {
 *   url, platform, source, format, mimeType, kind,
 *   width, height, fps, bitrate, videoCodec, audioCodec,
 *   hasVideo, hasAudio, sizeBytes, durationSeconds,
 *   itag, representationId, variantId, trackId, adaptationSetId,
 *   videoId, title, thumbnailUrl, protection, downloadable,
 *   tabId, frameId, documentId, pageUrl, observedAt,
 *   fieldSources: { width: "manifest", sizeBytes: "network", ... }
 * }
 */
(function universalMediaDeduplicator(root, factory) {
  "use strict";

  const api = factory();

  if (typeof module === "object" && module && module.exports) {
    module.exports = api;
  }

  if (root) {
    root.EspiumMediaDeduplicator = api;
    root.Espium = root.Espium || {};
    root.Espium.MediaDeduplicator = api.MediaDeduplicator;
    root.Espium.createMediaDeduplicator = api.createMediaDeduplicator;
  }
})(typeof globalThis !== "undefined" ? globalThis : this, function createModule() {
  "use strict";

  const VERSION = "1.0.0";

  const DEFAULTS = Object.freeze({
    maxRecords: 500,
    maxCandidatesPerIdentity: 16,
    maxBatchSize: 1000,
    ttlMs: 15 * 60 * 1000,
    pruneIntervalMs: 10 * 1000,
    maxUrlLength: 16 * 1024,
    maxTextLength: 512,
    conflictHistoryLimit: 12,
    sourceHistoryLimit: 12,
    now: null,
    onError: null
  });

  const REPRESENTATION_ID_FIELDS = Object.freeze([
    "itag",
    "adaptationSetId",
    "representationId",
    "variantId",
    "trackId",
    "streamId",
    "formatId"
  ]);

  const QUALITY_FIELDS = Object.freeze([
    "width",
    "height",
    "fps",
    "bitrate",
    "videoCodec",
    "audioCodec",
    "hasVideo",
    "hasAudio",
    "kind",
    "format",
    "mimeType",
    "container"
  ]);

  const TEXT_FIELDS = Object.freeze([
    "platform",
    "source",
    "format",
    "mimeType",
    "kind",
    "videoCodec",
    "audioCodec",
    "container",
    "title",
    "thumbnailUrl",
    "language",
    "itag",
    "representationId",
    "variantId",
    "trackId",
    "streamId",
    "formatId",
    "adaptationSetId",
    "videoId",
    "documentId",
    "pageUrl"
  ]);

  const NUMERIC_FIELDS = Object.freeze([
    "width",
    "height",
    "fps",
    "bitrate",
    "sizeBytes",
    "durationSeconds",
    "observedAt",
    "expiresAt"
  ]);

  const BOOLEAN_FIELDS = Object.freeze([
    "hasVideo",
    "hasAudio",
    "downloadable"
  ]);

  const FIELD_SOURCE_PRIORITY = Object.freeze({
    platform: Object.freeze({
      platform: 100,
      player: 95,
      manifest: 75,
      network: 20,
      dom: 60,
      jsonld: 60,
      unknown: 10
    }),
    container: Object.freeze({
      manifest: 100,
      player: 95,
      platform: 95,
      network: 90,
      dom: 40,
      jsonld: 40,
      unknown: 10
    }),
    language: Object.freeze({
      manifest: 100,
      player: 100,
      platform: 95,
      network: 20,
      dom: 30,
      jsonld: 30,
      unknown: 10
    }),
    videoId: Object.freeze({
      player: 100,
      platform: 100,
      manifest: 80,
      network: 40,
      dom: 55,
      jsonld: 60,
      unknown: 10
    }),
    url: Object.freeze({
      platform: 90,
      player: 90,
      manifest: 85,
      network: 100,
      dom: 50,
      jsonld: 40,
      unknown: 10
    }),
    mimeType: Object.freeze({
      network: 100,
      manifest: 90,
      player: 85,
      platform: 85,
      dom: 50,
      jsonld: 40,
      unknown: 10
    }),
    format: Object.freeze({
      manifest: 100,
      player: 95,
      platform: 95,
      network: 90,
      dom: 55,
      jsonld: 45,
      unknown: 10
    }),
    width: Object.freeze({
      manifest: 100,
      player: 100,
      platform: 95,
      network: 35,
      dom: 55,
      jsonld: 50,
      unknown: 10
    }),
    height: Object.freeze({
      manifest: 100,
      player: 100,
      platform: 95,
      network: 35,
      dom: 55,
      jsonld: 50,
      unknown: 10
    }),
    fps: Object.freeze({
      manifest: 100,
      player: 100,
      platform: 95,
      network: 20,
      dom: 30,
      jsonld: 30,
      unknown: 10
    }),
    bitrate: Object.freeze({
      manifest: 100,
      player: 100,
      platform: 95,
      network: 65,
      dom: 15,
      jsonld: 35,
      unknown: 10
    }),
    sizeBytes: Object.freeze({
      network: 100,
      player: 65,
      platform: 60,
      manifest: 20,
      dom: 10,
      jsonld: 10,
      unknown: 5
    }),
    durationSeconds: Object.freeze({
      player: 100,
      manifest: 95,
      platform: 90,
      dom: 65,
      network: 40,
      jsonld: 45,
      unknown: 10
    }),
    videoCodec: Object.freeze({
      manifest: 100,
      player: 100,
      platform: 95,
      network: 30,
      dom: 30,
      jsonld: 35,
      unknown: 10
    }),
    audioCodec: Object.freeze({
      manifest: 100,
      player: 100,
      platform: 95,
      network: 30,
      dom: 30,
      jsonld: 35,
      unknown: 10
    }),
    hasVideo: Object.freeze({
      manifest: 100,
      player: 100,
      platform: 95,
      network: 70,
      dom: 60,
      jsonld: 45,
      unknown: 10
    }),
    hasAudio: Object.freeze({
      manifest: 100,
      player: 100,
      platform: 95,
      network: 70,
      dom: 60,
      jsonld: 45,
      unknown: 10
    }),
    protection: Object.freeze({
      player: 100,
      manifest: 100,
      platform: 100,
      network: 85,
      dom: 40,
      jsonld: 20,
      unknown: 10
    }),
    downloadable: Object.freeze({
      player: 100,
      manifest: 95,
      platform: 95,
      network: 85,
      dom: 40,
      jsonld: 20,
      unknown: 10
    }),
    title: Object.freeze({
      player: 85,
      platform: 85,
      dom: 75,
      manifest: 65,
      jsonld: 65,
      network: 10,
      unknown: 10
    }),
    thumbnailUrl: Object.freeze({
      player: 85,
      platform: 85,
      dom: 65,
      jsonld: 65,
      manifest: 30,
      network: 10,
      unknown: 10
    })
  });

  const SOURCE_ALIASES = Object.freeze({
    "network-response": "network",
    webrequest: "network",
    "web-request": "network",
    html5: "dom",
    video: "dom",
    "video-element": "dom",
    "player-config": "player",
    facebook: "platform",
    instagram: "platform",
    tiktok: "platform",
    vimeo: "platform",
    reddit: "platform",
    twitter: "platform",
    x: "platform",
    "hls-manifest": "manifest",
    "dash-manifest": "manifest",
    unknown: "unknown"
  });

  const PROTECTION_RANK = Object.freeze({
    unknown: 0,
    clear: 1,
    unprotected: 1,
    checking: 2,
    protected: 3
  });

  function isObject(value) {
    return value !== null &&
      typeof value === "object" &&
      !Array.isArray(value);
  }

  function safeText(value, maxLength) {
    if (value === null || value === undefined) return "";

    const text = String(value)
      .replace(/[\u0000-\u001F\u007F]/g, " ")
      .trim();

    return text.length > maxLength
      ? text.slice(0, maxLength)
      : text;
  }

  function positiveNumber(value, maxValue) {
    if (
      value === null ||
      value === undefined ||
      value === ""
    ) {
      return null;
    }

    const number = typeof value === "number"
      ? value
      : Number(value);

    if (
      !Number.isFinite(number) ||
      number <= 0 ||
      number > maxValue
    ) {
      return null;
    }

    return number;
  }

  function finiteTimestamp(value) {
    const number = Number(value);

    return Number.isFinite(number) && number > 0
      ? number
      : null;
  }

  function normalizeBoolean(value) {
    return typeof value === "boolean" ? value : null;
  }

  function normalizeSource(value) {
    const raw = safeText(value || "unknown", 64).toLowerCase();

    return SOURCE_ALIASES[raw] || raw || "unknown";
  }

  function normalizeMime(value) {
    const mime = safeText(value, 160)
      .split(";", 1)[0]
      .trim()
      .toLowerCase();

    // Generic binary types carry no useful media identity.
    if (
      mime === "application/octet-stream" ||
      mime === "binary/octet-stream"
    ) {
      return "";
    }

    return mime;
  }

  function normalizeFormat(value) {
    return safeText(value, 40).toUpperCase();
  }

  function normalizeCodec(value) {
    return safeText(value, 120).toLowerCase();
  }

  function normalizeKind(value, format) {
    const kind = safeText(value, 32).toLowerCase();

    if (kind) return kind;

    if (format === "HLS" || format === "DASH") {
      return "manifest";
    }

    return null;
  }

  function normalizeProtection(value) {
    const status = safeText(value || "unknown", 32).toLowerCase();

    if (
      status === "drm" ||
      status === "encrypted" ||
      status === "protected"
    ) {
      return "protected";
    }

    if (
      status === "unprotected" ||
      status === "clear"
    ) {
      return "clear";
    }

    if (status === "checking") return "checking";

    return "unknown";
  }

  function parseSafeUrl(raw, maxLength) {
    const url = safeText(raw, maxLength);

    if (!url || url.length >= maxLength) {
      throw new TypeError(
        "Media record requires a valid URL within the configured length limit."
      );
    }

    let parsed;

    try {
      parsed = new URL(url);
    } catch (_) {
      throw new TypeError(
        "Media record URL must be an absolute URL."
      );
    }

    if (!["http:", "https:", "blob:"].includes(parsed.protocol)) {
      throw new TypeError("Unsupported media URL scheme.");
    }

    return { url, parsed };
  }

  // Internal comparison only. Never use this value for downloading.
  function urlIdentity(url, parsed) {
    if (
      parsed.protocol === "http:" ||
      parsed.protocol === "https:"
    ) {
      return url.split("#", 1)[0];
    }

    return url;
  }

  function normalizeContext(item, context) {
    const ctx = isObject(context) ? context : {};

    const tabId = Number.isInteger(ctx.tabId)
      ? ctx.tabId
      : (Number.isInteger(item.tabId) ? item.tabId : null);

    const frameId = Number.isInteger(ctx.frameId)
      ? ctx.frameId
      : (Number.isInteger(item.frameId) ? item.frameId : null);

    const documentId = safeText(
      ctx.documentId || item.documentId,
      180
    );

    const pageUrl = safeText(
      ctx.pageUrl || item.pageUrl || item.documentUrl,
      2048
    );

    let scope;

    if (documentId) {
      scope =
        `doc:${documentId}` +
        `|tab:${tabId === null ? "?" : tabId}` +
        `|frame:${frameId === null ? "?" : frameId}`;
    } else if (tabId !== null || frameId !== null) {
      scope =
        `tab:${tabId === null ? "?" : tabId}` +
        `|frame:${frameId === null ? "?" : frameId}` +
        `|page:${pageUrl}`;
    } else if (pageUrl) {
      scope = `page:${pageUrl.split("#", 1)[0]}`;
    } else {
      scope = "global";
    }

    return {
      tabId,
      frameId,
      documentId: documentId || null,
      pageUrl: pageUrl || null,
      scope
    };
  }

  function normalizeFieldSources(item, defaultSource) {
    const fieldSources = Object.create(null);
    const incoming = isObject(item.fieldSources)
      ? item.fieldSources
      : {};

    const fields = TEXT_FIELDS.concat(
      NUMERIC_FIELDS,
      BOOLEAN_FIELDS,
      ["protection", "downloadable"]
    );

    for (const field of fields) {
      if (incoming[field] !== undefined) {
        fieldSources[field] = normalizeSource(incoming[field]);
      } else if (
        item[field] !== undefined &&
        item[field] !== null &&
        item[field] !== ""
      ) {
        fieldSources[field] = defaultSource;
      }
    }

    return fieldSources;
  }

  function normalizeRecord(input, context, options, now) {
    if (!isObject(input)) {
      throw new TypeError("Media record must be an object.");
    }

    const { url, parsed } = parseSafeUrl(
      input.url || input.rawUrl,
      options.maxUrlLength
    );

    const format = normalizeFormat(input.format);

    const source = normalizeSource(
      input.source ||
      input.sourceType ||
      input.detector
    );

    const mimeType = normalizeMime(
      input.mimeType || input.mime
    );

    const kind = normalizeKind(input.kind, format);

    const record = {
      url,
      urlIdentity: urlIdentity(url, parsed),

      platform: safeText(
        input.platform || "generic",
        64
      ).toLowerCase() || "generic",

      source,
      sources: [source],

      format: format || null,
      mimeType: mimeType || null,
      kind,

      width: positiveNumber(input.width, 100000),
      height: positiveNumber(input.height, 100000),
      fps: positiveNumber(
        input.fps || input.frameRate,
        1000
      ),
      bitrate: positiveNumber(
        input.bitrate || input.bitrateBps,
        10 ** 12
      ),

      videoCodec: normalizeCodec(
        input.videoCodec || input.codecVideo
      ) || null,

      audioCodec: normalizeCodec(
        input.audioCodec || input.codecAudio
      ) || null,

      container: safeText(
        input.container,
        40
      ).toLowerCase() || null,

      hasVideo: normalizeBoolean(input.hasVideo),
      hasAudio: normalizeBoolean(input.hasAudio),

      sizeBytes: positiveNumber(
        input.sizeBytes || input.contentLength,
        Number.MAX_SAFE_INTEGER
      ),

      durationSeconds: positiveNumber(
        input.durationSeconds || input.duration,
        7 * 24 * 60 * 60
      ),

      itag: safeText(input.itag, 64) || null,
      representationId: safeText(input.representationId, 128) || null,
      variantId: safeText(input.variantId, 128) || null,
      trackId: safeText(input.trackId, 128) || null,
      streamId: safeText(input.streamId, 128) || null,
      formatId: safeText(input.formatId, 128) || null,
      adaptationSetId: safeText(input.adaptationSetId, 128) || null,

      videoId: safeText(input.videoId, 180) || null,
      title: safeText(input.title, options.maxTextLength) || null,
      thumbnailUrl: safeText(
        input.thumbnailUrl,
        options.maxUrlLength
      ) || null,
      language: safeText(input.language, 32) || null,

      protection: normalizeProtection(input.protection),
      downloadable: normalizeBoolean(input.downloadable),

      observedAt: finiteTimestamp(input.observedAt) || now,
      firstSeenAt: now,
      lastSeenAt: now,
      expiresAt: finiteTimestamp(input.expiresAt),

      fieldSources: null,
      externalIds: [],
      metadataConflicts: [],
      ambiguous: false,

      tabId: null,
      frameId: null,
      documentId: null,
      pageUrl: null
    };

    const externalId = safeText(input.id, 180);

    if (externalId) {
      record.externalIds.push(externalId);
    }

    record.fieldSources = normalizeFieldSources(
      input,
      source
    );

    record.context = normalizeContext(input, context);

    record.tabId = record.context.tabId;
    record.frameId = record.context.frameId;
    record.documentId = record.context.documentId;
    record.pageUrl = record.context.pageUrl;

    // A confirmed protected status always overrides generic availability.
    if (record.protection === "protected") {
      record.downloadable = false;
    }

    return record;
  }

  function stableHash(value) {
    // Internal non-cryptographic identifier; not a security primitive.
    let a = 0x811c9dc5;
    let b = 0x9e3779b9;

    for (let i = 0; i < value.length; i += 1) {
      const code = value.charCodeAt(i);

      a ^= code;
      a = Math.imul(a, 0x01000193);

      b ^= code + ((i + 1) & 0xff);
      b = Math.imul(b, 0x85ebca6b);
    }

    return (
      (a >>> 0).toString(16).padStart(8, "0") +
      (b >>> 0).toString(16).padStart(8, "0")
    );
  }

  function sourcePriority(field, source) {
    const table = FIELD_SOURCE_PRIORITY[field];

    if (!table) {
      return source === "unknown" ? 10 : 50;
    }

    return table[source] === undefined
      ? 40
      : table[source];
  }

  function meaningfulValue(value) {
    return (
      value !== null &&
      value !== undefined &&
      value !== ""
    );
  }

  function addUniqueBounded(array, value, limit) {
    if (!meaningfulValue(value)) return;

    if (!array.includes(value)) {
      array.push(value);
    }

    while (array.length > limit) {
      array.shift();
    }
  }

  function conflictValueEqual(a, b, field) {
    if (typeof a === "string" && typeof b === "string") {
      if (
        [
          "format",
          "kind",
          "videoCodec",
          "audioCodec"
        ].includes(field)
      ) {
        return a.toLowerCase() === b.toLowerCase();
      }

      return a === b;
    }

    if (typeof a === "number" && typeof b === "number") {
      if (field === "bitrate") {
        return Math.abs(a - b) <= Math.max(
          16000,
          Math.max(a, b) * 0.05
        );
      }

      if (field === "fps") {
        return Math.abs(a - b) <= 0.5;
      }

      if (field === "durationSeconds") {
        return Math.abs(a - b) <= Math.max(
          2,
          Math.max(a, b) * 0.02
        );
      }

      return a === b;
    }

    return a === b;
  }

  function explicitRepresentationConflict(a, b) {
    for (const field of REPRESENTATION_ID_FIELDS) {
      if (
        a[field] &&
        b[field] &&
        String(a[field]) !== String(b[field])
      ) {
        return {
          field,
          left: a[field],
          right: b[field]
        };
      }
    }

    return null;
  }

  function streamCharacteristicConflict(a, b) {
    // Never collapse records with contradictory known stream properties.
    for (const field of QUALITY_FIELDS) {
      const left = a[field];
      const right = b[field];

      if (
        !meaningfulValue(left) ||
        !meaningfulValue(right)
      ) {
        continue;
      }

      if (!conflictValueEqual(left, right, field)) {
        return {
          field,
          left,
          right
        };
      }
    }

    return null;
  }

  function candidateMatchScore(existing, incoming) {
    let score = 0;

    for (const field of REPRESENTATION_ID_FIELDS) {
      if (
        existing[field] &&
        incoming[field] &&
        String(existing[field]) === String(incoming[field])
      ) {
        score += 100;
      }
    }

    for (const field of QUALITY_FIELDS) {
      if (
        meaningfulValue(existing[field]) &&
        meaningfulValue(incoming[field]) &&
        conflictValueEqual(existing[field], incoming[field], field)
      ) {
        score += 10;
      } else if (
        !meaningfulValue(existing[field]) ||
        !meaningfulValue(incoming[field])
      ) {
        score += 1;
      }
    }

    if (existing.source !== incoming.source) {
      score += 2;
    }

    return score;
  }

  function chooseCompatibleCandidate(candidates, incoming) {
    const compatible = [];

    for (const candidate of candidates) {
      const idConflict = explicitRepresentationConflict(
        candidate.record,
        incoming
      );

      if (idConflict) continue;

      const characteristicConflict = streamCharacteristicConflict(
        candidate.record,
        incoming
      );

      if (characteristicConflict) continue;

      compatible.push({
        candidate,
        score: candidateMatchScore(
          candidate.record,
          incoming
        )
      });
    }

    if (compatible.length === 0) {
      return {
        candidate: null,
        ambiguous: false
      };
    }

    if (compatible.length === 1) {
      return {
        candidate: compatible[0].candidate,
        ambiguous: false
      };
    }

    compatible.sort((a, b) => b.score - a.score);

    if (compatible[0].score === compatible[1].score) {
      return {
        candidate: null,
        ambiguous: true
      };
    }

    return {
      candidate: compatible[0].candidate,
      ambiguous: false
    };
  }

  function mergeMetadata(existing, incoming, options) {
    const merged = { ...existing };

    const conflicts = existing.metadataConflicts.slice();

    merged.sources = existing.sources.slice();

    addUniqueBounded(
      merged.sources,
      incoming.source,
      options.sourceHistoryLimit
    );

    merged.externalIds = existing.externalIds.slice();

    for (const id of incoming.externalIds) {
      addUniqueBounded(
        merged.externalIds,
        id,
        options.sourceHistoryLimit
      );
    }

    merged.fieldSources = {
      ...existing.fieldSources
    };

    const fields = TEXT_FIELDS.concat(
      NUMERIC_FIELDS,
      BOOLEAN_FIELDS,
      ["protection", "downloadable"]
    );

    for (const field of fields) {
      const incomingValue = incoming[field];

      if (!meaningfulValue(incomingValue)) continue;

      const existingValue = existing[field];

      const incomingSource =
        incoming.fieldSources[field] || incoming.source;

      const existingSource =
        existing.fieldSources[field] || existing.source;

      if (!meaningfulValue(existingValue)) {
        merged[field] = incomingValue;
        merged.fieldSources[field] = incomingSource;
        continue;
      }

      if (conflictValueEqual(existingValue, incomingValue, field)) {
        if (
          sourcePriority(field, incomingSource) >
          sourcePriority(field, existingSource)
        ) {
          merged[field] = incomingValue;
          merged.fieldSources[field] = incomingSource;
        }

        continue;
      }

      const incomingPriority = sourcePriority(
        field,
        incomingSource
      );

      const existingPriority = sourcePriority(
        field,
        existingSource
      );

      addUniqueBounded(
        conflicts,
        {
          field,
          kept: existingPriority >= incomingPriority
            ? existingValue
            : incomingValue,
          alternate: existingPriority >= incomingPriority
            ? incomingValue
            : existingValue,
          keptSource: existingPriority >= incomingPriority
            ? existingSource
            : incomingSource,
          alternateSource: existingPriority >= incomingPriority
            ? incomingSource
            : existingSource,
          at: incoming.lastSeenAt
        },
        options.conflictHistoryLimit
      );

      if (incomingPriority > existingPriority) {
        merged[field] = incomingValue;
        merged.fieldSources[field] = incomingSource;
      }
    }

    // Security state is conservative: a confirmed protected result is sticky.
    if (
      existing.protection === "protected" ||
      incoming.protection === "protected"
    ) {
      merged.protection = "protected";
      merged.downloadable = false;
      merged.fieldSources.protection = "platform";
      merged.fieldSources.downloadable = "platform";
    } else if (
      PROTECTION_RANK[incoming.protection] >
      PROTECTION_RANK[existing.protection]
    ) {
      merged.protection = incoming.protection;

      merged.fieldSources.protection =
        incoming.fieldSources.protection.protection ||
        incoming.source;
    }

    if (merged.protection === "protected") {
      merged.downloadable = false;
    }

    merged.firstSeenAt = Math.min(
      existing.firstSeenAt,
      incoming.firstSeenAt
    );

    merged.lastSeenAt = Math.max(
      existing.lastSeenAt,
      incoming.lastSeenAt
    );

    merged.observedAt = Math.max(
      existing.observedAt || 0,
      incoming.observedAt || 0
    ) || null;

    if (existing.expiresAt && incoming.expiresAt) {
      merged.expiresAt = Math.min(
        existing.expiresAt,
        incoming.expiresAt
      );
    } else {
      merged.expiresAt =
        existing.expiresAt || incoming.expiresAt;
    }

    merged.context = existing.context;
    merged.ambiguous = existing.ambiguous || incoming.ambiguous;

    return merged;
  }

  function cloneForPublic(record) {
    if (!record) return null;

    const {
      urlIdentity,
      ...publicRecord
    } = record;

    return {
      ...publicRecord,
      sources: record.sources.slice(),
      externalIds: record.externalIds.slice(),

      metadataConflicts: record.metadataConflicts.map(
        conflict => ({ ...conflict })
      ),

      fieldSources: {
        ...record.fieldSources
      },

      context: {
        ...record.context
      }
    };
  }

  class MediaDeduplicator {
    constructor(options) {
      const supplied = isObject(options) ? options : {};

      this.options = {
        ...DEFAULTS,
        ...supplied,

        maxRecords: Math.max(
          1,
          Math.min(
            10000,
            Number(supplied.maxRecords) || DEFAULTS.maxRecords
          )
        ),

        maxCandidatesPerIdentity: Math.max(
          1,
          Math.min(
            64,
            Number(supplied.maxCandidatesPerIdentity) ||
            DEFAULTS.maxCandidatesPerIdentity
          )
        ),

        maxBatchSize: Math.max(
          1,
          Math.min(
            10000,
            Number(supplied.maxBatchSize) ||
            DEFAULTS.maxBatchSize
          )
        ),

        ttlMs: Math.max(
          1000,
          Math.min(
            24 * 60 * 60 * 1000,
            Number(supplied.ttlMs) || DEFAULTS.ttlMs
          )
        ),

        pruneIntervalMs: Math.max(
          250,
          Math.min(
            5 * 60 * 1000,
            Number(supplied.pruneIntervalMs) ||
            DEFAULTS.pruneIntervalMs
          )
        ),

        maxUrlLength: Math.max(
          512,
          Math.min(
            64 * 1024,
            Number(supplied.maxUrlLength) ||
            DEFAULTS.maxUrlLength
          )
        ),

        maxTextLength: Math.max(
          64,
          Math.min(
            4096,
            Number(supplied.maxTextLength) ||
            DEFAULTS.maxTextLength
          )
        ),

        conflictHistoryLimit: Math.max(
          1,
          Math.min(
            50,
            Number(supplied.conflictHistoryLimit) ||
            DEFAULTS.conflictHistoryLimit
          )
        ),

        sourceHistoryLimit: Math.max(
          1,
          Math.min(
            50,
            Number(supplied.sourceHistoryLimit) ||
            DEFAULTS.sourceHistoryLimit
          )
        )
      };

      this.records = new Map();
      this.identityIndex = new Map();
      this.listeners = new Set();

      this.sequence = 0;
      this.lastPruneAt = 0;
      this.destroyed = false;
    }

    _now() {
      const clock = this.options.now;

      const value = typeof clock === "function"
        ? Number(clock())
        : Date.now();

      return Number.isFinite(value) && value > 0
        ? value
        : Date.now();
    }

    _reportError(error, context) {
      if (typeof this.options.onError === "function") {
        try {
          this.options.onError(error, context);
        } catch (_) {}
      }
    }

    _assertActive() {
      if (this.destroyed) {
        throw new Error(
          "MediaDeduplicator has been destroyed."
        );
      }
    }

    _indexKey(record) {
      return `${record.context.scope}\u001f${record.urlIdentity}`;
    }

    _newId(record) {
      const seed =
        `${this._indexKey(record)}\u001f${this.sequence++}`;

      const base = `espium_media_${stableHash(seed)}`;

      let id = base;
      let suffix = 1;

      while (this.records.has(id)) {
        id = `${base}_${suffix++}`;
      }

      return id;
    }

    _indexRecord(id, record) {
      const key = this._indexKey(record);

      let bucket = this.identityIndex.get(key);

      if (!bucket) {
        bucket = new Set();
        this.identityIndex.set(key, bucket);
      }

      bucket.add(id);
    }

    _unindexRecord(id, record) {
      const key = this._indexKey(record);
      const bucket = this.identityIndex.get(key);

      if (!bucket) return;

      bucket.delete(id);

      if (bucket.size === 0) {
        this.identityIndex.delete(key);
      }
    }

    _emit(type, record, details) {
      const event = Object.freeze({
        type,
        record: cloneForPublic(record),
        details: details ? { ...details } : null,
        version: VERSION
      });

      for (const listener of Array.from(this.listeners)) {
        try {
          listener(event);
        } catch (error) {
          this._reportError(error, {
            operation: "listener",
            eventType: type
          });
        }
      }
    }

    _removeInternal(id, reason) {
      const record = this.records.get(id);

      if (!record) return false;

      this._unindexRecord(id, record);
      this.records.delete(id);

      this._emit("remove", record, {
        reason: reason || "removed"
      });

      return true;
    }

    _enforceCapacity() {
      while (this.records.size > this.options.maxRecords) {
        let oldestId = null;
        let oldestAt = Infinity;

        for (const [id, record] of this.records) {
          if (record.lastSeenAt < oldestAt) {
            oldestAt = record.lastSeenAt;
            oldestId = id;
          }
        }

        if (!oldestId) break;

        this._removeInternal(oldestId, "capacity");
      }
    }

    add(input, context) {
      this._assertActive();

      const now = this._now();

      if (
        now - this.lastPruneAt >=
        this.options.pruneIntervalMs
      ) {
        this.prune(now);
      }

      let incoming;

      try {
        incoming = normalizeRecord(
          input,
          context,
          this.options,
          now
        );
      } catch (error) {
        this._reportError(error, {
          operation: "add",
          inputType: typeof input
        });

        return {
          accepted: false,
          added: false,
          updated: false,
          duplicate: false,
          ambiguous: false,
          record: null,
          error
        };
      }

      const key = this._indexKey(incoming);
      const bucket = this.identityIndex.get(key);
      const candidates = [];

      if (bucket) {
        for (const id of bucket) {
          const record = this.records.get(id);

          if (record) {
            candidates.push({ id, record });
          }
        }
      }

      // If a URL has too many different observed representations,
      // do not guess which record should absorb the new observation.
      const match =
        candidates.length > this.options.maxCandidatesPerIdentity
          ? {
              candidate: null,
              ambiguous: true
            }
          : chooseCompatibleCandidate(
              candidates,
              incoming
            );

      if (match.candidate) {
        const existing = match.candidate.record;

        const merged = mergeMetadata(
          existing,
          incoming,
          this.options
        );

        this.records.set(
          match.candidate.id,
          merged
        );

        this._emit("update", merged, {
          duplicate: true,
          source: incoming.source
        });

        return {
          accepted: true,
          added: false,
          updated: true,
          duplicate: true,
          ambiguous: false,
          id: match.candidate.id,
          record: cloneForPublic(merged)
        };
      }

      incoming.ambiguous = match.ambiguous;

      const id = this._newId(incoming);
      incoming.id = id;

      this.records.set(id, incoming);
      this._indexRecord(id, incoming);

      this._emit("add", incoming, {
        duplicate: false,
        ambiguous: match.ambiguous,
        source: incoming.source
      });

      this._enforceCapacity();

      return {
        accepted: true,
        added: true,
        updated: false,
        duplicate: false,
        ambiguous: match.ambiguous,
        id,
        record: cloneForPublic(incoming)
      };
    }

    addMany(items, context) {
      this._assertActive();

      if (!Array.isArray(items)) {
        return {
          accepted: false,
          results: [],
          added: 0,
          updated: 0,
          rejected: 1
        };
      }

      const boundedItems = items.slice(
        0,
        this.options.maxBatchSize
      );

      const results = [];

      let added = 0;
      let updated = 0;
      let rejected = 0;

      for (const item of boundedItems) {
        const result = this.add(item, context);

        results.push(result);

        if (!result.accepted) {
          rejected += 1;
        } else if (result.added) {
          added += 1;
        } else if (result.updated) {
          updated += 1;
        }
      }

      const omitted = items.length - boundedItems.length;

      return {
        accepted: rejected === 0 && omitted === 0,
        results,
        added,
        updated,
        rejected: rejected + omitted,
        omitted
      };
    }

    get(id) {
      this._assertActive();

      return cloneForPublic(
        this.records.get(String(id)) || null
      );
    }

    getByUrl(url, context) {
      this._assertActive();

      let parsed;

      try {
        const safe = parseSafeUrl(
          url,
          this.options.maxUrlLength
        );

        parsed = safe.parsed;
      } catch (_) {
        return [];
      }

      const scope = normalizeContext({}, context).scope;

      const key =
        `${scope}\u001f${urlIdentity(String(url), parsed)}`;

      const bucket = this.identityIndex.get(key);

      if (!bucket) return [];

      return Array.from(bucket)
        .map(id => this.records.get(id))
        .filter(Boolean)
        .map(cloneForPublic);
    }

    getAll(options) {
      this._assertActive();

      const supplied = isObject(options)
        ? options
        : {};

      const limit = Math.max(
        1,
        Math.min(
          this.options.maxRecords,
          Number(supplied.limit) || this.options.maxRecords
        )
      );

      const sort =
        supplied.sort === "firstSeenAt"
          ? "firstSeenAt"
          : "lastSeenAt";

      const order = supplied.order === "asc" ? 1 : -1;

      return Array.from(this.records.values())
        .sort((a, b) => {
          return order * (
            (a[sort] || 0) - (b[sort] || 0)
          );
        })
        .slice(0, limit)
        .map(cloneForPublic);
    }

    remove(id) {
      this._assertActive();

      return this._removeInternal(
        String(id),
        "explicit"
      );
    }

    removeByUrl(url, context) {
      this._assertActive();

      const records = this.getByUrl(url, context);
      let removed = 0;

      for (const record of records) {
        if (this._removeInternal(record.id, "url")) {
          removed += 1;
        }
      }

      return removed;
    }

    clear(context) {
      this._assertActive();

      if (!context) {
        const count = this.records.size;

        for (const id of Array.from(this.records.keys())) {
          this._removeInternal(id, "clear");
        }

        return count;
      }

      const scope = normalizeContext({}, context).scope;
      const ids = [];

      for (const [id, record] of this.records) {
        if (record.context.scope === scope) {
          ids.push(id);
        }
      }

      for (const id of ids) {
        this._removeInternal(id, "scope-clear");
      }

      return ids.length;
    }

    prune(nowOverride) {
      this._assertActive();

      const now = finiteTimestamp(nowOverride) || this._now();
      this.lastPruneAt = now;

      const expired = [];

      for (const [id, record] of this.records) {
        const ttlExpired =
          now - record.lastSeenAt > this.options.ttlMs;

        const sourceExpired =
          record.expiresAt !== null &&
          record.expiresAt <= now;

        if (ttlExpired || sourceExpired) {
          expired.push({
            id,
            reason: sourceExpired
              ? "source-expired"
              : "ttl"
          });
        }
      }

      for (const entry of expired) {
        this._removeInternal(entry.id, entry.reason);
      }

      return expired.length;
    }

    clearTab(tabId) {
      this._assertActive();

      if (!Number.isInteger(tabId)) return 0;

      const ids = [];

      for (const [id, record] of this.records) {
        if (record.tabId === tabId) {
          ids.push(id);
        }
      }

      for (const id of ids) {
        this._removeInternal(id, "tab-clear");
      }

      return ids.length;
    }

    clearFrame(tabId, frameId) {
      this._assertActive();

      if (
        !Number.isInteger(tabId) ||
        !Number.isInteger(frameId)
      ) {
        return 0;
      }

      const ids = [];

      for (const [id, record] of this.records) {
        if (
          record.tabId === tabId &&
          record.frameId === frameId
        ) {
          ids.push(id);
        }
      }

      for (const id of ids) {
        this._removeInternal(id, "frame-clear");
      }

      return ids.length;
    }

    subscribe(listener) {
      this._assertActive();

      if (typeof listener !== "function") {
        throw new TypeError(
          "subscribe(listener) requires a function."
        );
      }

      this.listeners.add(listener);

      return () => this.listeners.delete(listener);
    }

    snapshot() {
      this._assertActive();

      return Object.freeze({
        version: VERSION,
        size: this.records.size,
        records: this.getAll()
      });
    }

    get size() {
      return this.records.size;
    }

    destroy() {
      if (this.destroyed) return;

      this.records.clear();
      this.identityIndex.clear();
      this.listeners.clear();

      this.destroyed = true;
    }
  }

  function createMediaDeduplicator(options) {
    return new MediaDeduplicator(options);
  }

  return Object.freeze({
    VERSION,
    MediaDeduplicator,
    createMediaDeduplicator
  });
});
