/**
 * ESPium Media Detector - Media Registry
 */

/*
 * Espium Universal Media Engine
 * Core Module: Media Registry
 * Version: 1.0.0
 *
 * Responsibilities:
 * - Coordinate MediaModel validation and MediaDeduplicator identity handling.
 * - Maintain the canonical in-memory media catalog for the current browser session.
 * - Keep tab/frame/document context isolated.
 * - Merge complementary metadata without inventing missing values.
 * - Track source provenance, metadata conflicts and lifecycle events.
 * - Expose query, status, cleanup and subscription APIs to downstream modules.
 *
 * Dependencies:
 *   core/media_model.js
 *   core/media_deduplicator.js
 *
 * Browser globals:
 *   Espium.MediaModel
 *   Espium.MediaDeduplicator (class)
 *
 * CommonJS tooling:
 *   require("./media_model.js")
 *   require("./media_deduplicator.js")
 *
 * No DOM, network, browser, timer or storage dependency.
 * The owner (background script / Android bridge) controls lifecycle and pruning.
 */
(function universalMediaRegistry(root, factory) {
  "use strict";

  const api = factory(root);

  if (typeof module === "object" && module && module.exports) {
    module.exports = api;
  }

  if (root) {
    root.EspiumMediaRegistry = api;
    root.Espium = root.Espium || {};
    root.Espium.MediaRegistry = api.MediaRegistry;
    root.Espium.createMediaRegistry = api.createMediaRegistry;
  }
})(typeof globalThis !== "undefined" ? globalThis : this, function createMediaRegistryModule(root) {
  "use strict";

  const VERSION = "1.0.0";

  const DEFAULTS = Object.freeze({
    maxRecords: 500,
    maxBatchSize: 1000,
    ttlMs: 15 * 60 * 1000,
    maxConflictsPerRecord: 16,
    maxSourcesPerRecord: 16,
    onError: null,
    model: null,
    deduplicator: null,
    modelOptions: null,
    deduplicatorOptions: null
  });

  const PRIORITY = Object.freeze({
    unknown: 10,
    dom: 35,
    jsonld: 40,
    network: 65,
    manual: 70,
    manifest: 90,
    player: 95,
    platform: 100
  });

  const NON_MERGEABLE_FIELDS = new Set([
    "id",
    "url",
    "tabId",
    "frameId",
    "documentId",
    "pageUrl",
    "firstSeenAt",
    "lastSeenAt",
    "context"
  ]);

  const ARRAY_FIELDS = new Set([
    "sources",
    "externalIds",
    "warnings"
  ]);

  const TRUSTED_STATUS_FIELDS = new Set([
    "protection",
    "downloadable",
    "availability"
  ]);

  function isObject(value) {
    return value !== null &&
      typeof value === "object" &&
      !Array.isArray(value);
  }

  function safeText(value, maxLength = 512) {
    if (value === null || value === undefined || value === "") {
      return null;
    }

    const text = String(value)
      .replace(/[\u0000-\u001F\u007F]/g, " ")
      .trim();

    if (!text) return null;
    return text.length > maxLength ? text.slice(0, maxLength) : text;
  }

  function validPositiveTime(value) {
    const number = Number(value);
    return Number.isFinite(number) && number > 0 ? number : null;
  }

  function normalizeSource(value) {
    const source = safeText(value || "unknown", 64).toLowerCase();

    const aliases = {
      "network-response": "network",
      webrequest: "network",
      "web-request": "network",
      html5: "dom",
      video: "dom",
      "video-element": "dom",
      "player-config": "player",
      "player-metadata": "player",
      "hls-manifest": "manifest",
      "dash-manifest": "manifest"
    };

    return aliases[source] || source || "unknown";
  }

  function sourcePriority(source) {
    return PRIORITY[normalizeSource(source)] ?? 45;
  }

  function cloneRecord(record) {
    if (!record) return null;

    return {
      ...record,
      sources: Array.isArray(record.sources) ? record.sources.slice() : [],
      externalIds: Array.isArray(record.externalIds) ? record.externalIds.slice() : [],
      warnings: Array.isArray(record.warnings) ? record.warnings.slice() : [],
      fieldSources: isObject(record.fieldSources) ? { ...record.fieldSources } : {},

      metadataConflicts: Array.isArray(record.metadataConflicts)
        ? record.metadataConflicts.map(item => ({ ...item }))
        : [],

      context: isObject(record.context) ? { ...record.context } : undefined
    };
  }

  // --------------------------------------------------
  // DEPENDENCY RESOLUTION
  // --------------------------------------------------

  function resolveModel(explicit) {
    if (explicit && typeof explicit.normalize === "function") {
      return explicit;
    }

    const globalModel =
      root?.Espium?.MediaModel ||
      root?.EspiumMediaModel;

    if (globalModel && typeof globalModel.normalize === "function") {
      return globalModel;
    }

    if (typeof require === "function") {
      try {
        const required = require("./media_model.js");

        if (required && typeof required.normalize === "function") {
          return required;
        }
      } catch (_) {
        // Browser environments do not necessarily provide CommonJS require.
      }
    }

    throw new Error(
      "MediaRegistry requires core/media_model.js. Load it first or pass options.model."
    );
  }

  function createDeduplicatorFromClass(DeduplicatorClass, options) {
    if (typeof DeduplicatorClass !== "function") return null;

    try {
      return new DeduplicatorClass(options);
    } catch (_) {
      return null;
    }
  }

  function resolveDeduplicator(explicit, options) {
    if (
      explicit &&
      typeof explicit.add === "function" &&
      typeof explicit.getAll === "function" &&
      typeof explicit.subscribe === "function"
    ) {
      return {
        instance: explicit,
        owned: false
      };
    }

    const globalApi = root?.EspiumMediaDeduplicator;

    const globalClass =
      root?.Espium?.MediaDeduplicator ||
      globalApi?.MediaDeduplicator;

    const globalFactory =
      root?.Espium?.createMediaDeduplicator ||
      globalApi?.createMediaDeduplicator;

    let instance = createDeduplicatorFromClass(
      globalClass,
      options
    );

    if (!instance && typeof globalFactory === "function") {
      try {
        instance = globalFactory(options);
      } catch (_) {
        instance = null;
      }
    }

    if (!instance && typeof require === "function") {
      try {
        const required = require("./media_deduplicator.js");

        if (typeof required?.MediaDeduplicator === "function") {
          instance = new required.MediaDeduplicator(options);
        } else if (typeof required?.createMediaDeduplicator === "function") {
          instance = required.createMediaDeduplicator(options);
        }
      } catch (_) {
        // Continue to the descriptive error below.
      }
    }

    if (
      !instance ||
      typeof instance.add !== "function" ||
      typeof instance.getAll !== "function" ||
      typeof instance.subscribe !== "function"
    ) {
      throw new Error(
        "MediaRegistry requires core/media_deduplicator.js. Load it first or pass options.deduplicator."
      );
    }

    return {
      instance,
      owned: true
    };
  }

  // --------------------------------------------------
  // CONTEXT NORMALIZATION
  // --------------------------------------------------

  function normalizeContext(record, supplied) {
    const context = isObject(supplied) ? supplied : {};
    const input = isObject(record) ? record : {};

    return {
      tabId: Number.isInteger(context.tabId)
        ? context.tabId
        : (Number.isInteger(input.tabId) ? input.tabId : null),

      frameId: Number.isInteger(context.frameId)
        ? context.frameId
        : (Number.isInteger(input.frameId) ? input.frameId : null),

      documentId: safeText(
        context.documentId || input.documentId,
        256
      ),

      pageUrl: safeText(
        context.pageUrl || input.pageUrl || input.documentUrl,
        2048
      )
    };
  }

  function getRecordScope(record) {
    const tab = Number.isInteger(record.tabId)
      ? record.tabId
      : "?";

    const frame = Number.isInteger(record.frameId)
      ? record.frameId
      : "?";

    const document = record.documentId ||
      record.pageUrl ||
      "?";

    return `${tab}|${frame}|${document}`;
  }

  // --------------------------------------------------
  // SAFE COLLECTION HELPERS
  // --------------------------------------------------

  function addUniqueBounded(list, value, limit) {
    if (value === null || value === undefined || value === "") {
      return;
    }

    if (!list.includes(value)) {
      list.push(value);
    }

    while (list.length > limit) {
      list.shift();
    }
  }

  function valuesEqual(a, b) {
    if (a === b) return true;

    if (typeof a === "string" && typeof b === "string") {
      return a.toLowerCase() === b.toLowerCase();
    }

    return false;
  }

  // --------------------------------------------------
  // METADATA MERGING
  // --------------------------------------------------

  function mergeCanonicalRecords(existing, incoming, options, now) {
    const merged = cloneRecord(existing);
    const conflicts = merged.metadataConflicts || [];

    // Merge source and provenance collections.
    for (const field of ARRAY_FIELDS) {
      const target = Array.isArray(merged[field])
        ? merged[field]
        : [];

      const sourceValues = Array.isArray(incoming[field])
        ? incoming[field]
        : [];

      for (const value of sourceValues) {
        addUniqueBounded(
          target,
          value,
          options.maxSourcesPerRecord
        );
      }

      merged[field] = target;
    }

    const existingFieldSources = {
      ...(merged.fieldSources || {})
    };

    const incomingFieldSources = {
      ...(incoming.fieldSources || {})
    };

    merged.fieldSources = {
      ...existingFieldSources
    };

    for (const [field, incomingValue] of Object.entries(incoming)) {
      if (
        NON_MERGEABLE_FIELDS.has(field) ||
        ARRAY_FIELDS.has(field) ||
        field === "fieldSources" ||
        field === "metadataConflicts"
      ) {
        continue;
      }

      if (
        incomingValue === null ||
        incomingValue === undefined ||
        incomingValue === ""
      ) {
        continue;
      }

      const currentValue = merged[field];

      const incomingSource =
        incomingFieldSources[field] ||
        incoming.source ||
        "unknown";

      const currentSource =
        existingFieldSources[field] ||
        existing.source ||
        "unknown";

      // Fill previously unknown metadata.
      if (
        currentValue === null ||
        currentValue === undefined ||
        currentValue === ""
      ) {
        merged[field] = incomingValue;
        merged.fieldSources[field] = incomingSource;
        continue;
      }

      // Identical values can improve provenance without creating a conflict.
      if (valuesEqual(currentValue, incomingValue)) {
        if (
          sourcePriority(incomingSource) >
          sourcePriority(currentSource)
        ) {
          merged.fieldSources[field] = incomingSource;
        }

        continue;
      }

      if (field === "observedAt" || field === "lastSeenAt") {
        merged[field] = Math.max(
          Number(currentValue) || 0,
          Number(incomingValue) || 0
        );

        continue;
      }

      if (field === "firstSeenAt") {
        merged[field] = Math.min(
          Number(currentValue) || now,
          Number(incomingValue) || now
        );

        continue;
      }

      if (field === "expiresAt") {
        merged[field] = Math.min(
          Number(currentValue),
          Number(incomingValue)
        );

        continue;
      }

      // Protection is conservative. A confirmed protected state is sticky.
      if (field === "protection") {
        const protectionRank = {
          unknown: 0,
          checking: 1,
          clear: 2,
          protected: 3
        };

        const currentRank =
          protectionRank[currentValue] ?? 0;

        const incomingRank =
          protectionRank[incomingValue] ?? 0;

        if (incomingRank > currentRank) {
          merged.protection = incomingValue;
          merged.fieldSources[field] = incomingSource;
        }

        continue;
      }

      if (field === "downloadable") {
        if (merged.protection === "protected") {
          merged.downloadable = false;
        } else if (incomingValue === false) {
          merged.downloadable = false;
        } else if (
          currentValue === null &&
          typeof incomingValue === "boolean"
        ) {
          merged.downloadable = incomingValue;
        }

        continue;
      }

      if (field === "availability") {
        if (merged.protection === "protected") {
          merged.availability = "protected";
        } else if (
          incomingValue === "ready" &&
          merged.downloadable === true
        ) {
          merged.availability = "ready";
        } else if (
          currentValue === "unknown" ||
          currentValue === "discovered" ||
          currentValue === "unavailable"
        ) {
          merged.availability = incomingValue;
        }

        continue;
      }

      const currentPriority = sourcePriority(currentSource);
      const incomingPriority = sourcePriority(incomingSource);

      const conflict = {
        field,

        keptValue: incomingPriority > currentPriority
          ? incomingValue
          : currentValue,

        alternateValue: incomingPriority > currentPriority
          ? currentValue
          : incomingValue,

        keptSource: incomingPriority > currentPriority
          ? incomingSource
          : currentSource,

        alternateSource: incomingPriority > currentPriority
          ? currentSource
          : incomingSource,

        at: now
      };

      addUniqueBounded(
        conflicts,
        conflict,
        options.maxConflictsPerRecord
      );

      if (incomingPriority > currentPriority) {
        merged[field] = incomingValue;
        merged.fieldSources[field] = incomingSource;
      } else if (!merged.fieldSources[field]) {
        merged.fieldSources[field] = currentSource;
      }
    }

    // Never downgrade a confirmed protected state.
    if (
      existing.protection === "protected" ||
      incoming.protection === "protected"
    ) {
      merged.protection = "protected";
      merged.downloadable = false;
      merged.availability = "protected";
    }

    if (merged.protection === "protected") {
      merged.downloadable = false;
      merged.availability = "protected";
    }

    merged.firstSeenAt = Math.min(
      Number(existing.firstSeenAt) || now,
      Number(incoming.firstSeenAt) || now
    );

    merged.lastSeenAt = Math.max(
      Number(existing.lastSeenAt) || now,
      Number(incoming.lastSeenAt) || now
    );

    merged.metadataConflicts = conflicts;
    merged.context = existing.context;
    merged.id = existing.id;
    merged.url = existing.url;

    merged.source =
      incoming.source &&
      sourcePriority(incoming.source) >
      sourcePriority(existing.source)
        ? incoming.source
        : existing.source;

    return merged;
  }

  // --------------------------------------------------
  // MEDIA REGISTRY
  // --------------------------------------------------

  class MediaRegistry {
    constructor(options) {
      const supplied = isObject(options)
        ? options
        : {};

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

        maxBatchSize: Math.max(
          1,
          Math.min(
            10000,
            Number(supplied.maxBatchSize) || DEFAULTS.maxBatchSize
          )
        ),

        ttlMs: Math.max(
          1000,
          Math.min(
            24 * 60 * 60 * 1000,
            Number(supplied.ttlMs) || DEFAULTS.ttlMs
          )
        ),

        maxConflictsPerRecord: Math.max(
          1,
          Math.min(
            100,
            Number(supplied.maxConflictsPerRecord) ||
              DEFAULTS.maxConflictsPerRecord
          )
        ),

        maxSourcesPerRecord: Math.max(
          1,
          Math.min(
            100,
            Number(supplied.maxSourcesPerRecord) ||
              DEFAULTS.maxSourcesPerRecord
          )
        )
      };

      this.model = resolveModel(supplied.model);

      const resolved = resolveDeduplicator(
        supplied.deduplicator,
        supplied.deduplicatorOptions || {
          maxRecords: this.options.maxRecords
        }
      );

      this.deduplicator = resolved.instance;
      this.ownsDeduplicator = resolved.owned;

      this.records = new Map();
      this.listeners = new Set();

      this.destroyed = false;
      this.lastPruneAt = 0;

      this.metrics = {
        accepted: 0,
        added: 0,
        updated: 0,
        rejected: 0,
        duplicates: 0,
        removed: 0
      };

      this.detachDeduplicatorListener =
        this.deduplicator.subscribe(event => {
          if (
            event?.type === "remove" &&
            event.record?.id
          ) {
            this._handleDeduplicatorRemoval(
              event.record.id,
              event.details?.reason || "deduplicator"
            );
          }
        });
    }

    // ------------------------------------------------
    // INTERNAL LIFECYCLE
    // ------------------------------------------------

    _assertActive() {
      if (this.destroyed) {
        throw new Error(
          "MediaRegistry has been destroyed."
        );
      }
    }

    _reportError(error, context) {
      if (typeof this.options.onError !== "function") {
        return;
      }

      try {
        this.options.onError(error, context || null);
      } catch (_) {
        // Error reporting must not break the media pipeline.
      }
    }

    _emit(type, record, details) {
      const event = Object.freeze({
        type,
        record: cloneRecord(record),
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

    _handleDeduplicatorRemoval(id, reason) {
      const record = this.records.get(id);

      if (!record) return false;

      this.records.delete(id);
      this.metrics.removed += 1;

      this._emit("remove", record, { reason });

      return true;
    }

    _makeCanonicalRecord(normalized, id, now) {
      const record = cloneRecord(normalized);

      record.id = id;
      record.firstSeenAt = now;
      record.lastSeenAt = now;

      record.metadataConflicts = [];
      record.context = normalizeContext(record, record);
      record.scope = getRecordScope(record);

      if (record.protection === "protected") {
        record.downloadable = false;
        record.availability = "protected";
      }

      return record;
    }

    _enforceCapacity() {
      while (this.records.size > this.options.maxRecords) {
        let oldestId = null;
        let oldestAt = Infinity;

        for (const [id, record] of this.records) {
          const timestamp =
            Number(record.lastSeenAt) || 0;

          if (timestamp < oldestAt) {
            oldestAt = timestamp;
            oldestId = id;
          }
        }

        if (!oldestId) break;

        this.remove(oldestId, "capacity");
      }
    }

    // ------------------------------------------------
    // REGISTER / INGEST
    // ------------------------------------------------

    register(input, context) {
      this._assertActive();

      const now = Date.now();

      if (now - this.lastPruneAt > 10000) {
        this.prune(now);
      }

      let normalized;
      let effectiveContext;

      try {
        effectiveContext = normalizeContext(input, context);

        normalized = this.model.normalize(input, {
          context: effectiveContext,
          ...(this.options.modelOptions || {})
        });
      } catch (error) {
        this.metrics.rejected += 1;

        this._reportError(error, {
          operation: "register"
        });

        return {
          accepted: false,
          added: false,
          updated: false,
          duplicate: false,
          id: null,
          record: null,
          error: error.message || "media_validation_failed"
        };
      }

      const result = this.deduplicator.add(
        normalized,
        effectiveContext
      );

      if (!result?.accepted || !result.id) {
        this.metrics.rejected += 1;

        return {
          accepted: false,
          added: false,
          updated: false,
          duplicate: false,
          id: null,
          record: null,
          error: result?.error?.message ||
            "deduplication_rejected"
        };
      }

      const id = result.id;
      const existing = this.records.get(id);

      let canonical;

      if (existing) {
        canonical = mergeCanonicalRecords(
          existing,
          normalized,
          this.options,
          now
        );

        canonical.lastSeenAt = now;

        this.metrics.updated += 1;
        this.metrics.duplicates += 1;
      } else {
        canonical = this._makeCanonicalRecord(
          normalized,
          id,
          now
        );

        this.metrics.added += 1;
      }

      this.metrics.accepted += 1;

      this.records.set(id, canonical);

      this._enforceCapacity();

      this._emit(
        existing ? "update" : "add",
        canonical,
        {
          duplicate: Boolean(existing),
          ambiguous: Boolean(result.ambiguous),
          source: normalized.source
        }
      );

      return {
        accepted: true,
        added: !existing,
        updated: Boolean(existing),
        duplicate: Boolean(existing),
        ambiguous: Boolean(result.ambiguous),
        id,
        record: cloneRecord(canonical)
      };
    }

    add(input, context) {
      return this.register(input, context);
    }

    registerMany(items, context) {
      this._assertActive();

      if (!Array.isArray(items)) {
        return {
          accepted: false,
          results: [],
          added: 0,
          updated: 0,
          rejected: 1,
          omitted: 0
        };
      }

      const bounded = items.slice(
        0,
        this.options.maxBatchSize
      );

      const results = [];

      let added = 0;
      let updated = 0;
      let rejected = 0;

      for (const item of bounded) {
        const result = this.register(item, context);

        results.push(result);

        if (!result.accepted) {
          rejected += 1;
        } else if (result.added) {
          added += 1;
        } else if (result.updated) {
          updated += 1;
        }
      }

      const omitted = items.length - bounded.length;

      return {
        accepted: rejected === 0 && omitted === 0,
        results,
        added,
        updated,
        rejected: rejected + omitted,
        omitted
      };
    }

    // ------------------------------------------------
    // QUERY API
    // ------------------------------------------------

    get(id) {
      this._assertActive();

      return cloneRecord(
        this.records.get(String(id)) || null
      );
    }

    getAll(filters) {
      this._assertActive();

      const query = isObject(filters)
        ? filters
        : {};

      const limit = Math.max(
        1,
        Math.min(
          this.options.maxRecords,
          Number(query.limit) || this.options.maxRecords
        )
      );

      const sortField = [
        "firstSeenAt",
        "lastSeenAt",
        "observedAt",
        "height",
        "width",
        "bitrate",
        "sizeBytes"
      ].includes(query.sort)
        ? query.sort
        : "lastSeenAt";

      const direction = query.order === "asc"
        ? 1
        : -1;

      let values = Array.from(this.records.values());

      if (Number.isInteger(query.tabId)) {
        values = values.filter(
          item => item.tabId === query.tabId
        );
      }

      if (Number.isInteger(query.frameId)) {
        values = values.filter(
          item => item.frameId === query.frameId
        );
      }

      if (query.documentId) {
        values = values.filter(
          item => item.documentId === query.documentId
        );
      }

      if (query.platform) {
        const platform = String(query.platform).toLowerCase();

        values = values.filter(
          item => item.platform === platform
        );
      }

      if (query.format) {
        const format = String(query.format).toUpperCase();

        values = values.filter(
          item => item.format === format
        );
      }

      if (query.kind) {
        values = values.filter(
          item => item.kind === String(query.kind).toLowerCase()
        );
      }

      if (query.streamType) {
        values = values.filter(
          item => item.streamType === String(query.streamType).toLowerCase()
        );
      }

      if (query.source) {
        const source = normalizeSource(query.source);

        values = values.filter(
          item => item.sources?.includes(source) ||
            item.source === source
        );
      }

      if (typeof query.downloadable === "boolean") {
        values = values.filter(
          item => item.downloadable === query.downloadable
        );
      }

      if (query.protection) {
        values = values.filter(
          item => item.protection === String(query.protection).toLowerCase()
        );
      }

      if (typeof query.hasVideo === "boolean") {
        values = values.filter(
          item => item.hasVideo === query.hasVideo
        );
      }

      if (typeof query.hasAudio === "boolean") {
        values = values.filter(
          item => item.hasAudio === query.hasAudio
        );
      }

      if (query.videoId) {
        values = values.filter(
          item => item.videoId === query.videoId
        );
      }

      values.sort((a, b) => {
        const av = Number(a[sortField]) || 0;
        const bv = Number(b[sortField]) || 0;

        return direction * (av - bv);
      });

      return values
        .slice(0, limit)
        .map(cloneRecord);
    }

    getByUrl(url, context) {
      this._assertActive();

      const exactUrl = String(url || "");
      const query = isObject(context) ? context : {};

      return Array.from(this.records.values())
        .filter(record => {
          if (record.url !== exactUrl) return false;

          if (
            Number.isInteger(query.tabId) &&
            record.tabId !== query.tabId
          ) {
            return false;
          }

          if (
            Number.isInteger(query.frameId) &&
            record.frameId !== query.frameId
          ) {
            return false;
          }

          if (
            query.documentId &&
            record.documentId !== query.documentId
          ) {
            return false;
          }

          return true;
        })
        .map(cloneRecord);
    }

    getByTab(tabId, filters) {
      if (!Number.isInteger(tabId)) return [];

      return this.getAll({
        ...(filters || {}),
        tabId
      });
    }

    getByFrame(tabId, frameId, filters) {
      if (
        !Number.isInteger(tabId) ||
        !Number.isInteger(frameId)
      ) {
        return [];
      }

      return this.getAll({
        ...(filters || {}),
        tabId,
        frameId
      });
    }

    getByPlatform(platform, filters) {
      if (!platform) return [];

      return this.getAll({
        ...(filters || {}),
        platform
      });
    }

    // ------------------------------------------------
    // CONTROLLED STATUS UPDATES
    // ------------------------------------------------

    updateStatus(id, patch) {
      this._assertActive();

      const key = String(id);
      const current = this.records.get(key);

      if (!current || !isObject(patch)) return null;

      const next = cloneRecord(current);

      for (const field of TRUSTED_STATUS_FIELDS) {
        if (patch[field] === undefined) continue;

        if (field === "protection") {
          const value = String(patch.protection).toLowerCase();

          if (
            !["unknown", "checking", "clear", "protected"].includes(value)
          ) {
            continue;
          }

          if (
            current.protection === "protected" &&
            value !== "protected"
          ) {
            continue;
          }

          next.protection = value;
        }

        if (field === "downloadable") {
          if (typeof patch.downloadable !== "boolean") {
            continue;
          }

          if (
            next.protection === "protected" &&
            patch.downloadable
          ) {
            continue;
          }

          next.downloadable = patch.downloadable;
        }

        if (field === "availability") {
          const value = String(patch.availability).toLowerCase();

          if (
            ![
              "unknown",
              "discovered",
              "resolving",
              "ready",
              "unavailable",
              "protected"
            ].includes(value)
          ) {
            continue;
          }

          if (
            next.protection === "protected" &&
            value !== "protected"
          ) {
            continue;
          }

          next.availability = value;
        }
      }

      if (next.protection === "protected") {
        next.downloadable = false;
        next.availability = "protected";
      }

      next.lastSeenAt = Date.now();

      this.records.set(key, next);

      this._emit("update", next, {
        statusOnly: true
      });

      return cloneRecord(next);
    }

    // ------------------------------------------------
    // REMOVE / CLEANUP
    // ------------------------------------------------

    remove(id, reason) {
      this._assertActive();

      const key = String(id);
      const existed = this.records.has(key);

      if (typeof this.deduplicator.remove === "function") {
        const removed = this.deduplicator.remove(key);

        if (removed) return true;
      }

      if (existed) {
        const record = this.records.get(key);

        this.records.delete(key);
        this.metrics.removed += 1;

        this._emit("remove", record, {
          reason: reason || "registry"
        });

        return true;
      }

      return false;
    }

    clear(context) {
      this._assertActive();

      if (!context) {
        const ids = Array.from(this.records.keys());

        for (const id of ids) {
          this.remove(id, "clear");
        }

        return ids.length;
      }

      // Partial contexts are supported. Deduplicator's clear(context)
      // uses exact scope matching, so this registry filters first.
      const query = isObject(context) ? context : {};

      const records = this.getAll().filter(record => {
        if (
          Number.isInteger(query.tabId) &&
          record.tabId !== query.tabId
        ) {
          return false;
        }

        if (
          Number.isInteger(query.frameId) &&
          record.frameId !== query.frameId
        ) {
          return false;
        }

        if (
          query.documentId &&
          record.documentId !== query.documentId
        ) {
          return false;
        }

        if (
          query.pageUrl &&
          record.pageUrl !== query.pageUrl
        ) {
          return false;
        }

        return true;
      });

      for (const record of records) {
        this.remove(record.id, "scope-clear");
      }

      return records.length;
    }

    clearTab(tabId) {
      this._assertActive();

      if (!Number.isInteger(tabId)) return 0;

      if (typeof this.deduplicator.clearTab === "function") {
        return Number(
          this.deduplicator.clearTab(tabId)
        ) || 0;
      }

      const records = this.getByTab(tabId);

      for (const record of records) {
        this.remove(record.id, "tab-clear");
      }

      return records.length;
    }

    clearFrame(tabId, frameId) {
      this._assertActive();

      if (
        !Number.isInteger(tabId) ||
        !Number.isInteger(frameId)
      ) {
        return 0;
      }

      if (typeof this.deduplicator.clearFrame === "function") {
        return Number(
          this.deduplicator.clearFrame(tabId, frameId)
        ) || 0;
      }

      const records = this.getByFrame(tabId, frameId);

      for (const record of records) {
        this.remove(record.id, "frame-clear");
      }

      return records.length;
    }

    prune(nowOverride) {
      this._assertActive();

      const now = validPositiveTime(nowOverride) || Date.now();

      this.lastPruneAt = now;

      if (typeof this.deduplicator.prune === "function") {
        this.deduplicator.prune(now);
      }

      const expired = [];

      for (const [id, record] of this.records) {
        const ttlExpired =
          now - (Number(record.lastSeenAt) || now) > this.options.ttlMs;

        // expiresAt is interpreted as a Unix timestamp in milliseconds.
        const sourceExpired =
          Number.isFinite(record.expiresAt) &&
          record.expiresAt <= now;

        if (ttlExpired || sourceExpired) {
          expired.push(id);
        }
      }

      for (const id of expired) {
        this.remove(id, "registry-expired");
      }

      return expired.length;
    }

    // ------------------------------------------------
    // EVENTS
    // ------------------------------------------------

    subscribe(listener) {
      this._assertActive();

      if (typeof listener !== "function") {
        throw new TypeError(
          "MediaRegistry.subscribe requires a function."
        );
      }

      this.listeners.add(listener);

      return () => this.listeners.delete(listener);
    }

    // ------------------------------------------------
    // STATISTICS / SNAPSHOT
    // ------------------------------------------------

    getStats() {
      this._assertActive();

      const records = Array.from(this.records.values());

      const byPlatform = Object.create(null);
      const byFormat = Object.create(null);
      const bySource = Object.create(null);
      const byStreamType = Object.create(null);

      let protectedCount = 0;
      let downloadableCount = 0;
      let manifestCount = 0;
      let unknownSizeCount = 0;

      for (const record of records) {
        const platform = record.platform || "generic";
        const format = record.format || "UNKNOWN";
        const streamType = record.streamType || "unknown";

        byPlatform[platform] =
          (byPlatform[platform] || 0) + 1;

        byFormat[format] =
          (byFormat[format] || 0) + 1;

        byStreamType[streamType] =
          (byStreamType[streamType] || 0) + 1;

        for (
          const source of
          (record.sources || [record.source || "unknown"])
        ) {
          bySource[source] =
            (bySource[source] || 0) + 1;
        }

        if (record.protection === "protected") {
          protectedCount += 1;
        }

        if (
          record.downloadable === true &&
          record.protection !== "protected"
        ) {
          downloadableCount += 1;
        }

        if (record.kind === "manifest") {
          manifestCount += 1;
        }

        if (
          record.sizeBytes === null ||
          record.sizeBytes === undefined
        ) {
          unknownSizeCount += 1;
        }
      }

      return {
        version: VERSION,
        total: records.length,

        byPlatform,
        byFormat,
        bySource,
        byStreamType,

        protectedCount,
        downloadableCount,
        manifestCount,
        unknownSizeCount,

        metrics: { ...this.metrics }
      };
    }

    snapshot() {
      this._assertActive();

      return {
        version: VERSION,
        createdAt: Date.now(),
        stats: this.getStats(),
        records: this.getAll()
      };
    }

    // ------------------------------------------------
    // DESTROY
    // ------------------------------------------------

    destroy(options) {
      if (this.destroyed) return;

      const supplied = isObject(options)
        ? options
        : {};

      if (typeof this.detachDeduplicatorListener === "function") {
        this.detachDeduplicatorListener();
      }

      if (supplied.clear === true) {
        this.records.clear();
      }

      this.listeners.clear();

      // Do not destroy an injected deduplicator owned by another component.
      if (
        this.ownsDeduplicator &&
        supplied.destroyDeduplicator !== false
      ) {
        if (typeof this.deduplicator.destroy === "function") {
          this.deduplicator.destroy();
        }
      }

      this.destroyed = true;
    }

    get size() {
      return this.records.size;
    }
  }

  // --------------------------------------------------
  // FACTORY / EXPORTS
  // --------------------------------------------------

  function createMediaRegistry(options) {
    return new MediaRegistry(options);
  }

  return Object.freeze({
    VERSION,
    MediaRegistry,
    createMediaRegistry
  });
});
