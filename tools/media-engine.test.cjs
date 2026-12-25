"use strict";

const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const { test } = require("node:test");

const assets = path.resolve(__dirname, "../app/src/main/assets/espium_media_detector");
const project = path.resolve(__dirname, "..");
const loadAsset = (relativePath) => require(path.join(assets, relativePath));

test("HLS and DASH manifests are classified for Kotlin without a JS parser", () => {
    const detector = loadAsset("core/manifest_detector.js").createManifestDetector({ autoDispatch: false });
    const hls = detector.inspect({
        url: "https://cdn.example.test/path/master.m3u8",
        mime: "application/vnd.apple.mpegurl",
        tabId: 7,
        frameId: 0
    });
    const dash = detector.inspect({
        url: "https://cdn.example.test/path/movie.mpd",
        mime: "application/dash+xml",
        tabId: 7,
        frameId: 0
    });

    assert.equal(hls.type, "hls");
    assert.equal(hls.kind, "manifest");
    assert.equal(hls.variantCount, null);
    assert.equal(dash.type, "dash");
    assert.equal(dash.variantCount, null);
    assert.equal(typeof detector.inspectContent, "undefined");
    assert.equal(typeof detector.attachParsers, "undefined");
    detector.destroy();

    const bootstrap = fs.readFileSync(path.join(assets, "core/bootstrap.js"), "utf8");
    const background = fs.readFileSync(path.join(assets, "background.js"), "utf8");
    assert.ok(!bootstrap.includes("espium-manifest-fetch-request"));
    assert.ok(!background.includes("fetchManifestBody"));
});

test("YouTube stream types come from supplied codecs instead of itag guesses", () => {
    const adapter = loadAsset("platforms/youtube_adapter.js").createYouTubeAdapter();
    const pageUrl = "https://www.youtube.com/watch?v=fixture";
    const result = adapter.detect({
        pageUrl,
        playerResponse: {
            videoDetails: { videoId: "fixture", title: "Fixture", lengthSeconds: "120" },
            playabilityStatus: { status: "OK" },
            streamingData: {
                formats: [
                    {
                        itag: 18,
                        url: "https://cdn.example.test/combined.mp4",
                        mimeType: 'video/mp4; codecs="avc1.42001E, mp4a.40.2"',
                        height: 360,
                        width: 640
                    },
                    {
                        itag: 99999,
                        url: "https://cdn.example.test/video.mp4",
                        mimeType: 'video/mp4; codecs="avc1.640028"',
                        height: 1080,
                        width: 1920
                    },
                    {
                        itag: 140,
                        url: "https://cdn.example.test/audio.m4a",
                        mimeType: 'audio/mp4; codecs="mp4a.40.2"'
                    },
                    {
                        itag: 99998,
                        signatureCipher: "s=not-deciphered",
                        mimeType: 'video/mp4; codecs="avc1.640028"'
                    }
                ]
            }
        }
    }, { pageUrl });

    const byItag = new Map(result.formats.map((format) => [format.itag, format]));
    assert.equal(byItag.get(18).kind, "combined");
    assert.equal(byItag.get(18).hasAudio, true);
    assert.equal(byItag.get(18).hasVideo, true);
    assert.equal(byItag.get(99999).kind, "video");
    assert.equal(byItag.get(99999).hasAudio, false);
    assert.equal(byItag.get(140).kind, "audio");
    assert.equal(byItag.has(99998), false);
    assert.equal(byItag.get(99999).bitrate, null);
});

test("Facebook does not treat a URL query parameter as source resolution", () => {
    const adapter = loadAsset("platforms/facebook_adapter.js").createFacebookAdapter();
    const pageUrl = "https://www.facebook.com/watch/?v=fixture";
    const result = adapter.detect({
        pageUrl,
        networkCandidates: [{
            url: "https://cdn.example.test/video.mp4?height=1080",
            mime: "video/mp4"
        }]
    }, { pageUrl });

    assert.equal(result.formats.length, 1);
    assert.equal(result.formats[0].height, null);
    assert.equal(result.formats[0].quality, null);
    assert.equal(result.formats[0].hasAudio, null);
});

test("platform adapters receive the originating page URL", () => {
    const detector = loadAsset("core/platform_detector.js").createPlatformDetector();
    let receivedContext;
    detector.registerAdapter("facebook", {
        detect(_record, context) {
            receivedContext = context;
            return [];
        }
    });

    const pageUrl = "https://www.facebook.com/watch/?v=fixture";
    detector.detect(
        { url: "https://cdn.example.test/video.mp4", pageUrl, documentUrl: pageUrl },
        { pageUrl, documentUrl: pageUrl },
    );
    assert.equal(receivedContext.pageUrl, pageUrl);
    assert.equal(receivedContext.documentUrl, pageUrl);
});

test("identical media candidates are emitted once while changed metadata refreshes", () => {
    const coordinator = loadAsset("core/detection_coordinator.js").createDetectionCoordinator({
        autoCreateModules: false,
        enableManifestDetection: false,
        enablePlatformRouting: false
    });
    let events = 0;
    coordinator.subscribe((name) => {
        if (name === "media-detected") events++;
    });
    const candidate = {
        url: "https://cdn.example.test/video.mp4",
        tabId: 3,
        frameId: 0,
        pageUrl: "https://example.test/watch",
        mimeType: "video/mp4",
        height: 720
    };

    coordinator.ingestMedia(candidate, { source: "test" });
    coordinator.ingestMedia({ ...candidate }, { source: "test" });
    coordinator.ingestMedia({ ...candidate, height: 1080 }, { source: "test" });

    assert.equal(events, 2);
    assert.equal(coordinator.getStats().counters.duplicates, 1);
    coordinator.destroy();
});

test("the extension manifest loads detection adapters and leaves downloads to Android", () => {
    const manifest = JSON.parse(fs.readFileSync(path.join(assets, "manifest.json"), "utf8"));
    const contentScripts = manifest.content_scripts.flatMap((script) => script.js);
    const expectedRuntimeFiles = [
        "core/bootstrap.js",
        "core/platform_detector.js",
        "core/detection_coordinator.js",
        "core/manifest_detector.js",
        "detector.js",
        "platforms/youtube_adapter.js",
        "platforms/facebook_adapter.js",
        "platforms/instagram_adapter.js",
        "platforms/tiktok_adapter.js",
        "platforms/vimeo_adapter.js",
        "platforms/x_adapter.js",
        "platforms/reddit_adapter.js",
        "platforms/generic_adapter.js"
    ];
    for (const relativePath of expectedRuntimeFiles) {
        assert.ok(contentScripts.includes(relativePath), `${relativePath} must be loaded`);
    }
    assert.ok(manifest.background.scripts.includes("background.js"));
    assert.ok(manifest.permissions.includes("nativeMessaging"));

    const androidOwnedDownloaders = [
        "core/download_planner.js",
        "core/direct_downloader.js",
        "core/hls_downloader.js",
        "core/dash_downloader.js",
        "core/media_merger.js",
        "core/audio_extractor.js",
        "core/download_manager.js"
    ];
    for (const relativePath of androidOwnedDownloaders) {
        assert.ok(!contentScripts.includes(relativePath), `${relativePath} must not be injected`);
    }

    const bootstrap = fs.readFileSync(path.join(assets, "core/bootstrap.js"), "utf8");
    for (const platform of ["youtube", "facebook", "instagram", "tiktok", "vimeo", "x", "reddit", "generic"]) {
        assert.match(bootstrap, new RegExp(`${platform}: createAdapter`));
    }
});

test("native media detection reaches the existing Android download task pipeline", () => {
    const viewModel = fs.readFileSync(
        path.join(project, "app/src/main/java/com/aroet/espium/browser/BrowserViewModel.kt"),
        "utf8",
    );
    const browserScreen = fs.readFileSync(path.join(project, "app/src/main/java/com/aroet/espium/ui/BrowserScreen.kt"), "utf8");

    assert.match(viewModel, /messageType != "espium-media" && messageType != "espium-media-open"/);
    assert.match(viewModel, /fun downloadDetectedMedia\(/);
    assert.match(viewModel, /GeckoWebExecutor\(runtime\)\.fetch\(request, flags\)/);
    assert.match(viewModel, /receiveDownload\(session, response, media\.format\)/);
    assert.match(viewModel, /fun savePendingDownload\(/);
    assert.match(viewModel, /repository\.upsertDownloadTask\(entry\)/);
    assert.match(viewModel, /transferDownload\(entry, body, isPendingMediaStore\)/);
    assert.match(viewModel, /repository\.recordDownload\(completed\)/);
    assert.match(viewModel, /repository\.removeDownloadTask\(task\.id\)/);
    assert.match(browserScreen, /model\.downloadSocialMediaFormat\(prompt, format\)/);
    assert.ok(!viewModel.includes("enqueueDirectMediaDownload"));
});

test("native messages are sent from the top-frame content script with a GeckoSession", () => {
    const background = fs.readFileSync(path.join(assets, "background.js"), "utf8");
    const bootstrap = fs.readFileSync(path.join(assets, "core/bootstrap.js"), "utf8");
    const viewModel = fs.readFileSync(
        path.join(project, "app/src/main/java/com/aroet/espium/browser/BrowserViewModel.kt"),
        "utf8",
    );

    assert.match(background, /type: "espium-native-media-forward"/);
    assert.match(background, /sendToFrame\(tabId, 0/);
    assert.ok(!background.includes('browser.runtime.sendNativeMessage("espium.media"'));
    assert.match(bootstrap, /message\.type === "espium-native-media-forward"/);
    assert.match(bootstrap, /runtime\.sendNativeMessage\(NATIVE_APP, payload\)/);
    assert.match(viewModel, /sender\.session \?: return null/);
});

test("engine records are forwarded to the top-frame content script with quality IDs intact", async () => {
    const listeners = () => {
        const values = [];
        return { values, addListener(listener) { values.push(listener); } };
    };
    const onBeforeRequest = listeners();
    const onHeadersReceived = listeners();
    const onMessage = listeners();
    const onRemoved = listeners();
    const forwarded = [];
    const browser = {
        webRequest: { onBeforeRequest, onHeadersReceived },
        runtime: { onMessage },
        tabs: {
            onRemoved,
            sendMessage(tabId, message, options) {
                forwarded.push({ tabId, message, options });
                return Promise.resolve(null);
            }
        }
    };
    vm.runInNewContext(fs.readFileSync(path.join(assets, "background.js"), "utf8"), {
        browser,
        console: { info() {}, warn() {}, error() {} },
        URL,
        setTimeout,
        clearTimeout,
        setInterval: () => 0,
        clearInterval,
        Date,
        Map,
        Set,
        Promise,
        Number,
        String,
        Array,
        Object,
        RegExp,
        JSON,
        Math
    });

    const pageUrl = "https://example.test/watch";
    const message = {
        type: "espium-media-engine-record",
        pageUrl,
        item: {
            url: "https://cdn.example.test/video-1080.mp4",
            format: "MP4",
            mime: "video/mp4",
            kind: "file",
            width: 1920,
            height: 1080,
            formatId: "1080p-avc1",
            representationId: "video-1080",
            videoId: "fixture"
        }
    };
    const sender = { tab: { id: 4, url: pageUrl }, url: pageUrl, frameId: 0 };
    await onMessage.values[0](message, sender);
    await onMessage.values[0]({
        ...message,
        item: { ...message.item, formatId: "720p-avc1", representationId: "video-720", height: 720 }
    }, sender);

    assert.equal(forwarded.length, 2);
    assert.equal(forwarded[0].tabId, 4);
    assert.equal(forwarded[0].options.frameId, 0);
    assert.equal(forwarded[0].message.type, "espium-native-media-forward");
    assert.equal(forwarded[0].message.payload.items[0].representationId, "video-1080");
    assert.equal(forwarded[0].message.payload.items[0].formatId, "1080p-avc1");
    assert.equal(forwarded[1].message.payload.items[0].representationId, "video-720");
});

test("top-frame detector keeps platform snapshots and player controls with engine detection", () => {
    const detector = fs.readFileSync(path.join(assets, "detector.js"), "utf8");
    assert.match(detector, /const hasAuthoritativeEngine = \(\) =>/);
    assert.match(detector, /if \(engineOwnsDetection\) \{\s*sendPlatformSnapshot\(\);/);
    assert.match(detector, /ensureControl\(video, \[\]\)/);
    assert.match(detector, /if \(hasAuthoritativeEngine\(\) \|\| !message/);
});
