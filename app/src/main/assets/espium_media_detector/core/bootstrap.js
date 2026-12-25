
/*
 * Espium Media Engine
 * Bootstrap for the existing GeckoView content-script modules.
 *
 * This file initializes the detection pipeline.
 */
(function (root) {
  "use strict";

  const Espium = root.Espium = root.Espium || {};

  if (Espium.MediaEngine && Espium.MediaEngine.started) {
    return;
  }

  let engine = null;

  function getRequired(name, value) {
    if (!value) {
      throw new Error(
        "[Espium] Required module missing: " + name
      );
    }
    return value;
  }

  function safeDestroy(instance) {
    if (instance && typeof instance.destroy === "function") {
      try {
        instance.destroy();
      } catch (error) {
        console.warn("[Espium] Module cleanup failed:", error);
      }
    }
  }

  function createAdapter(factory, name) {
    if (typeof factory !== "function") {
      console.warn("[Espium] Adapter unavailable:", name);
      return null;
    }

    try {
      return factory();
    } catch (error) {
      console.warn(
        "[Espium] Adapter initialization failed:",
        name,
        error
      );
      return null;
    }
  }

  try {
    // -----------------------------------------------
    // VERIFY REQUIRED MODULES
    // -----------------------------------------------

    const MediaModel = getRequired(
      "MediaModel",
      Espium.MediaModel
    );

    const createDeduplicator = getRequired(
      "createMediaDeduplicator",
      Espium.createMediaDeduplicator
    );

    const createRegistry = getRequired(
      "createMediaRegistry",
      Espium.createMediaRegistry
    );

    const MediaNormalizer = getRequired(
      "MediaNormalizer",
      Espium.MediaNormalizer
    );

    const MediaValidation = getRequired(
      "MediaValidation",
      Espium.MediaValidation
    );

    const CoordinatorAPI = getRequired(
      "DetectionCoordinator",
      Espium.DetectionCoordinator
    );

    const NetworkAPI = getRequired(
      "NetworkCapture",
      Espium.NetworkCapture
    );

    const DomAPI = getRequired(
      "DomMediaDetector",
      Espium.DomMediaDetector
    );

    const ManifestAPI = getRequired(
      "ManifestDetector",
      Espium.ManifestDetector
    );

    const PlatformAPI = getRequired(
      "PlatformDetector",
      Espium.PlatformDetector
    );

    // -----------------------------------------------
    // DEDUPLICATION
    // -----------------------------------------------

    const deduplicator = createDeduplicator({
      maxRecords: 1500,
      ttlMs: 15 * 60 * 1000
    });

    // -----------------------------------------------
    // REGISTRY
    // -----------------------------------------------

    const registry = createRegistry({
      model: MediaModel,
      deduplicator: deduplicator,
      maxRecords: 1500,
      ttlMs: 15 * 60 * 1000
    });

    // -----------------------------------------------
    // NORMALIZER
    // -----------------------------------------------

    const normalizer = {
      normalize: function (candidate, context) {
        return MediaNormalizer.normalize(
          candidate,
          context || {},
          {
            model: MediaModel
          }
        );
      }
    };

    // -----------------------------------------------
    // VALIDATOR
    // -----------------------------------------------

    const validator = MediaValidation.createValidator({
      model: MediaModel,
      normalizer: normalizer
    });

    // -----------------------------------------------
    // -----------------------------------------------
    // MANIFEST DETECTOR
    // -----------------------------------------------

    const manifestDetector =
      ManifestAPI.createManifestDetector({
        // Kotlin owns manifest parsing, representation selection, and transfer.
        // This JS module only classifies observed manifest URLs for Android.
      });

    // -----------------------------------------------
    // DOM DETECTOR
    // -----------------------------------------------

    const domDetector = DomAPI.createDomMediaDetector({
      document:
        typeof document !== "undefined"
          ? document
          : null,

      window:
        typeof window !== "undefined"
          ? window
          : null
    });

    // -----------------------------------------------
    // NETWORK CAPTURE
    // -----------------------------------------------

    const networkCapture =
      NetworkAPI.createNetworkCapture({
        registry: registry,

        normalize: function (candidate, context) {
          return normalizer.normalize(
            candidate,
            context || {}
          );
        }
      });

    // -----------------------------------------------
    // PLATFORM DETECTOR
    // -----------------------------------------------

    const platformDetector =
      PlatformAPI.createPlatformDetector({
        enableGenericFallback: true,
        enableAdapterRouting: true
      });

    const adapters = {
      facebook: createAdapter(
        Espium.FacebookAdapter && Espium.FacebookAdapter.createFacebookAdapter,
        "Facebook"
      ),

      instagram: createAdapter(
        Espium.InstagramAdapter &&
          Espium.InstagramAdapter.createInstagramAdapter,
        "Instagram"
      ),

      tiktok: createAdapter(
        Espium.TikTokAdapter &&
          Espium.TikTokAdapter.createTikTokAdapter,
        "TikTok"
      ),

      vimeo: createAdapter(
        Espium.VimeoAdapter &&
          Espium.VimeoAdapter.createVimeoAdapter,
        "Vimeo"
      ),

      x: createAdapter(
        Espium.XAdapter &&
          Espium.XAdapter.createXAdapter,
        "X"
      ),

      reddit: createAdapter(
        Espium.RedditAdapter &&
          Espium.RedditAdapter.createRedditAdapter,
        "Reddit"
      ),

      generic: createAdapter(
        Espium.GenericAdapter &&
          Espium.GenericAdapter.createGenericAdapter,
        "Generic"
      )
    };

    Object.keys(adapters).forEach(function (platform) {
      const adapter = adapters[platform];
      if (!adapter) return;

      const supportsDetect = typeof adapter.detect === "function";
      const supportsAdapt = typeof adapter.adapt === "function";
      if (!supportsDetect && !supportsAdapt) {
        console.warn("[Espium] Adapter has no supported interface:", platform);
        return;
      }

      platformDetector.registerAdapter(platform, {
        detectMedia: function (input, context) {
          const adapterContext = context || {};
          if (supportsDetect) return adapter.detect(input, adapterContext);
          return adapter.adapt(input, adapterContext);
        }
      });
    });

    // -----------------------------------------------
    // COORDINATOR
    // -----------------------------------------------

    const coordinator =
      CoordinatorAPI.createDetectionCoordinator({
        Espium: Espium,

        autoCreateModules: false,
        autoStartDomDetector: true,

        enableManifestDetection: true,
        enablePlatformRouting: true,

        onEvent: function (eventName, payload) {
          if (eventName !== "media-detected") {
            return;
          }

          const record = payload && payload.record;
          if (!record || typeof record !== "object") return;

          if (typeof Espium.onMediaDetected === "function") {
            try {
              Espium.onMediaDetected(
                record,
                payload.context || {}
              );
            } catch (error) {
              console.error(
                "[Espium] Media callback failed:",
                error
              );
            }
          }

          try {
            const bridge = typeof browser !== "undefined" && browser.runtime;
            if (!bridge || typeof bridge.sendMessage !== "function") return;

            const item = {
              url: record.url,
              kind: record.kind || record.streamType || "unknown",
              mime: record.mimeType || record.mime || null,
              format: record.format || null,
              width: record.width || null,
              height: record.height || null,
              videoId: record.videoId || null,
              sizeBytes: Number.isSafeInteger(record.sizeBytes) && record.sizeBytes > 0
                ? record.sizeBytes
                : null,
              durationSeconds: Number.isFinite(record.durationSeconds) && record.durationSeconds > 0
                ? record.durationSeconds
                : null,
              thumbnailUrl: record.thumbnailUrl || null,
              formatId: record.formatId || null,
              representationId: record.representationId || null,
              itag: record.itag || null,
              streamType: record.streamType || null,
              bitrate: record.bitrate || null,
              fps: record.fps || record.frameRate || null,
              videoCodec: record.videoCodec || null,
              audioCodec: record.audioCodec || null,
              codecString: record.codecString || record.codecs || null,
              hasAudio: typeof record.hasAudio === "boolean" ? record.hasAudio : null,
              hasVideo: typeof record.hasVideo === "boolean" ? record.hasVideo : null,
              audioGroupId: record.audioGroupId || null,
              videoGroupId: record.videoGroupId || null,
              pairingGroupId: record.pairingGroupId || null,
              audioQuality: record.audioQuality || null,
              language: record.language || null,
              audioTrackId: record.audioTrack && typeof record.audioTrack.id === "string" ? record.audioTrack.id : null,
              isAdaptive: typeof record.isAdaptive === "boolean" ? record.isAdaptive : null,
              isLive: typeof record.isLive === "boolean" ? record.isLive : null,
              requestReferer: record.requestReferer || record.documentUrl || record.pageUrl ||
                payload.context && (payload.context.documentUrl || payload.context.pageUrl) || null,
              title: record.title || null,
              author: record.author || null
            };

            const pageUrl = record.pageUrl ||
              payload.context && (payload.context.pageUrl || payload.context.documentUrl) ||
              (typeof location !== "undefined" ? location.href : null);
            const pending = bridge.sendMessage({
              type: "espium-media-engine-record",
              pageUrl: pageUrl,
              item: item
            });
            if (pending && typeof pending.catch === "function") {
              pending.catch(function () {
                console.warn("[Espium] Native media bridge unavailable (engine record).");
              });
            }
          } catch (_) {
            console.warn("[Espium] Native media bridge unavailable (engine record).");
          }
        }
      });

    // -----------------------------------------------
    // CONNECT MODULES
    // -----------------------------------------------

    coordinator.setModules({
      registry: registry,
      normalizer: normalizer,
      validator: validator,
      platformDetector: platformDetector,

      networkCapture: networkCapture,
      domDetector: domDetector,
      manifestDetector: manifestDetector
    });

    // -----------------------------------------------
    // BACKGROUND MESSAGE BRIDGE
    // -----------------------------------------------

    const runtime =
      typeof browser !== "undefined" &&
      browser.runtime
        ? browser.runtime
        : null;
    const NATIVE_APP = "espium.media";

    function handleNetworkMessage(message, sender) {
      if (!message || typeof message !== "object") return;

      if (message.type === "espium-native-media-forward") {
        const payload = message.payload;
        if (!payload || typeof payload !== "object" ||
            !["espium-media", "espium-media-open"].includes(payload.type) ||
            !Array.isArray(payload.items) || !runtime ||
            typeof runtime.sendNativeMessage !== "function") {
          return Promise.resolve(null);
        }
        return runtime.sendNativeMessage(NATIVE_APP, payload).catch(function () {
          console.warn("[Espium] Native media bridge unavailable (" + payload.type + ").");
          return null;
        });
      }

      if (message.type === "espium-platform-data") {
        const tabId = Number.isInteger(message.tabId) ? message.tabId :
          (Number.isInteger(sender && sender.tab && sender.tab.id) ? sender.tab.id : null);
        const frameId = Number.isInteger(message.frameId) ? message.frameId :
          (Number.isInteger(sender && sender.frameId) ? sender.frameId : 0);
        const pageUrl = typeof message.pageUrl === "string" ? message.pageUrl : null;
        coordinator.ingestPlatformData(message.data, {
          source: "platform-page-data",
          tabId: tabId,
          frameId: frameId,
          pageUrl: pageUrl,
          documentUrl: pageUrl
        });
        return;
      }

      if (message.type !== "espium-network-media") return;

      const tabId =
        sender &&
        sender.tab &&
        Number.isInteger(sender.tab.id)
          ? sender.tab.id
          : null;

      const frameId =
        sender &&
        Number.isInteger(sender.frameId)
          ? sender.frameId
          : null;

      const pageUrl = typeof message.documentUrl === "string"
        ? message.documentUrl
        : typeof message.pageUrl === "string"
          ? message.pageUrl
          : sender && typeof sender.url === "string" && /^https?:\/\//i.test(sender.url)
            ? sender.url
            : null;

      const candidate = {
        url: message.url,
        rawUrl: message.rawUrl || message.url,

        mime: message.mime || null,
        kind: message.kind || "file",

        sizeBytes:
          Number.isSafeInteger(message.sizeBytes) &&
          message.sizeBytes > 0
            ? message.sizeBytes
            : null,

        source: "network",
        pageUrl: pageUrl,
        documentUrl: pageUrl,

        availability: "unknown",
        capturedAt: Date.now()
      };

      if (!candidate.url) {
        return;
      }

      coordinator.ingestMedia(candidate, {
        source: "network",
        tabId: tabId,
        frameId: frameId,
        pageUrl: pageUrl,
        documentUrl: pageUrl
      });

    }

    if (runtime && runtime.onMessage) {
      runtime.onMessage.addListener(handleNetworkMessage);
    }

    // -----------------------------------------------
    // START ENGINE
    // -----------------------------------------------

    coordinator.start();

    // -----------------------------------------------
    // PUBLIC API
    // -----------------------------------------------

    engine = {
      version: "1.1.0",
      started: true,

      coordinator: coordinator,
      registry: registry,

      normalizer: normalizer,
      validator: validator,

      manifestDetector: manifestDetector,
      platformDetector: platformDetector,

      adapters: adapters,

      getMedia: function (filters) {
        return coordinator.getMedia(filters || {});
      },

      ingestPlatformData: function (input, context) {
        return coordinator.ingestPlatformData(input, context || {});
      },

      getStats: function () {
        return {
          coordinator: coordinator.getStats(),

          registry:
            typeof registry.getStats === "function"
              ? registry.getStats()
              : null,

          platform:
            platformDetector.getStats(),

          dom:
            domDetector.getStats(),

          network:
            networkCapture.snapshot(),

          manifests:
            manifestDetector.getStats()
        };
      },

      destroy: function () {
        if (!this.started) return;

        this.started = false;

        if (
          runtime &&
          runtime.onMessage &&
          typeof runtime.onMessage.removeListener === "function"
        ) {
          runtime.onMessage.removeListener(
            handleNetworkMessage
          );
        }

        coordinator.destroy();
        safeDestroy(platformDetector);
        safeDestroy(networkCapture);
        safeDestroy(domDetector);
        safeDestroy(manifestDetector);
        safeDestroy(registry);
        safeDestroy(deduplicator);

        if (Espium.MediaEngine === this) {
          Espium.MediaEngine = null;
        }
      }
    };

    Espium.MediaEngine = engine;

    console.info(
      "[Espium] Media engine initialized.",
      engine.getStats()
    );

  } catch (error) {
    console.error(
      "[Espium] Media engine initialization failed:",
      error
    );

    if (engine && typeof engine.destroy === "function") {
      engine.destroy();
    }
  }

})(typeof globalThis !== "undefined" ? globalThis : this);
