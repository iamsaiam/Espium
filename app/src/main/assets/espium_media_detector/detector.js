(() => {
  const host = String(location.hostname || "").toLowerCase();
  if ((host === "youtu.be" || host.endsWith(".youtu.be")) || host === "googlevideo.com" || host.endsWith(".googlevideo.com") ||
      host === "youtube.com" || host.endsWith(".youtube.com") ||
      host === "youtube-nocookie.com" || host.endsWith(".youtube-nocookie.com") ||
      host === "youtube.googleapis.com" || host.endsWith(".youtube.googleapis.com")) return;

  // DOM Script Injection for Fetch / XHR / Blob Hooking, JS Unpacker, and Player Auto-Triggering
  (function injectDomHooks() {
    try {
      const code = "(" + function() {
        if (window.__EspiumDomHooksInjected) return;
        window.__EspiumDomHooksInjected = true;

        function isMediaUrl(url) {
          if (typeof url !== 'string' || !url) return false;
          return /\.(?:m3u8|mpd|mp4|webm|m4s|m4a|mp3|aac|flac|wav|mkv|mov|avi|3gp|flv|wmv)(?:[?#]|$)/i.test(url) ||
                 /(?:mime=(?:video|audio|application%2F(?:x-mpegurl|vnd\.apple\.mpegurl|dash%2Bxml)))/i.test(url);
        }

        function isSegmentUrl(url) {
          if (typeof url !== 'string' || !url) return false;
          return /\.(?:m4s|cmfv|cmfa|fmp4|ts|m2ts)$/i.test(url) ||
                 /(?:^|[\/_-])(?:seg(?:ment)?|chunk|fragment|init)(?:[-_.]|\d)[^/]*\.(?:mp4|m4v|m4a)$/i.test(url);
        }

        function notifyMedia(url, mime, headersObj) {
          if (!url || isSegmentUrl(url)) return;
          try {
            const fullUrl = new URL(url, document.baseURI).href;
            window.dispatchEvent(new CustomEvent('EspiumMediaDetectedEvent', {
              detail: {
                url: fullUrl,
                mime: mime || '',
                headersJson: headersObj ? JSON.stringify(headersObj) : '',
                referer: document.location.href
              }
            }));
          } catch (_) {}
        }

        // 1. Packed JS Unpacker (Dean Edwards Unpacker for Doodstream, Streamwish, Filemoon, etc.)
        function unpackDeanEdwards(codeStr) {
          if (typeof codeStr !== 'string' || !codeStr.includes('eval(function(p,a,c,k,e,')) return null;
          try {
            const match = /eval\(function\(p,a,c,k,e,[r|d]\)\{.*\}\s*\('(.*)',\s*(\d+),\s*(\d+),\s*'(.*)'\.split\('\|'\)/s.exec(codeStr);
            if (!match) return null;
            let [_, p, aStr, cStr, kStr] = match;
            let a = parseInt(aStr, 10);
            let c = parseInt(cStr, 10);
            const k = kStr.split('|');
            function e(cVal) {
              return (cVal < a ? '' : e(Math.floor(cVal / a))) + (cVal % a > 35 ? String.fromCharCode(cVal % a + 29) : (cVal % a).toString(36));
            }
            while (c--) {
              if (k[c]) {
                p = p.replace(new RegExp('\\b' + e(c) + '\\b', 'g'), k[c]);
              }
            }
            return p;
          } catch (_) {
            return null;
          }
        }

        function scanAndUnpackScripts() {
          try {
            const scripts = document.querySelectorAll('script');
            const mediaUrlRegex = /(https?:\/\/[^\s"'<>]+\.(?:m3u8|mpd|mp4|webm|m4s)[^\s"'<>]*)/gi;
            for (let i = 0; i < Math.min(scripts.length, 128); i++) {
              const text = scripts[i].textContent || '';
              if (!text || text.length > 500000) continue;
              let unpacked = text;
              if (text.includes('eval(function(p,a,c,k,e,')) {
                unpacked = unpackDeanEdwards(text) || text;
              }
              let m;
              while ((m = mediaUrlRegex.exec(unpacked)) !== null) {
                const foundUrl = m[1];
                if (foundUrl && !isSegmentUrl(foundUrl)) {
                  notifyMedia(foundUrl, '', null);
                }
              }
            }
          } catch (_) {}
        }

        function isMediaMime(mime) {
          if (typeof mime !== 'string' || !mime) return false;
          const lower = mime.toLowerCase();
          return lower.includes('mpegurl') || lower.includes('dash+xml') || lower.startsWith('video/') || lower.startsWith('audio/') || lower.includes('mp2t');
        }

        // 2. Hook window.fetch
        const origFetch = window.fetch;
        if (typeof origFetch === 'function') {
          window.fetch = function(input, init) {
            const url = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
            let headersObj = {};
            if (init && init.headers) {
              try {
                if (init.headers instanceof Headers) {
                  init.headers.forEach((v, k) => { headersObj[k] = v; });
                } else if (typeof init.headers === 'object') {
                  headersObj = Object.assign({}, init.headers);
                }
              } catch (_) {}
            }
            if (url && isMediaUrl(url)) {
              notifyMedia(url, '', headersObj);
            }
            const fetchPromise = origFetch.apply(this, arguments);
            if (url && typeof fetchPromise.then === 'function') {
              fetchPromise.then(function(res) {
                if (!res || !res.headers) return;
                const ct = res.headers.get('content-type') || '';
                if (isMediaMime(ct)) {
                  notifyMedia(url, ct, headersObj);
                } else if (res.clone && typeof res.clone === 'function') {
                  try {
                    res.clone().text().then(function(txt) {
                      if (txt && (txt.startsWith('#EXTM3U') || txt.includes('#EXT-X-STREAM-INF') || txt.includes('<MPD'))) {
                        notifyMedia(url, 'application/vnd.apple.mpegurl', headersObj);
                      }
                    }).catch(function() {});
                  } catch (_) {}
                }
              }).catch(function() {});
            }
            return fetchPromise;
          };
        }

        // 3. Hook XMLHttpRequest
        const origOpen = XMLHttpRequest.prototype.open;
        const origSetHeader = XMLHttpRequest.prototype.setRequestHeader;
        const origSend = XMLHttpRequest.prototype.send;

        XMLHttpRequest.prototype.open = function(method, url) {
          this._espiumUrl = url;
          this._espiumHeaders = {};
          try {
            this.addEventListener('load', function() {
              if (!this._espiumUrl) return;
              try {
                const ct = this.getResponseHeader('content-type') || '';
                if (isMediaMime(ct)) {
                  notifyMedia(this._espiumUrl, ct, this._espiumHeaders);
                } else if (typeof this.responseText === 'string' && (this.responseText.startsWith('#EXTM3U') || this.responseText.includes('#EXT-X-STREAM-INF') || this.responseText.includes('<MPD'))) {
                  notifyMedia(this._espiumUrl, 'application/vnd.apple.mpegurl', this._espiumHeaders);
                }
              } catch (_) {}
            });
          } catch (_) {}
          return origOpen.apply(this, arguments);
        };

        XMLHttpRequest.prototype.setRequestHeader = function(header, value) {
          if (this._espiumHeaders && header && value) {
            this._espiumHeaders[header] = value;
          }
          return origSetHeader.apply(this, arguments);
        };

        XMLHttpRequest.prototype.send = function() {
          if (this._espiumUrl && isMediaUrl(this._espiumUrl)) {
            notifyMedia(this._espiumUrl, '', this._espiumHeaders);
          }
          return origSend.apply(this, arguments);
        };

        // 4. Hook URL.createObjectURL
        const origCreateObjectURL = URL.createObjectURL;
        if (typeof origCreateObjectURL === 'function') {
          URL.createObjectURL = function(obj) {
            const url = origCreateObjectURL.apply(this, arguments);
            if (obj instanceof Blob && obj.type && (obj.type.startsWith('video/') || obj.type.startsWith('audio/') || obj.type.includes('mpegurl') || obj.type.includes('dash+xml'))) {
              notifyMedia(url, obj.type, null);
            }
            return url;
          };
        }

        // 5. Player Auto-Trigger Sniffer & Pop-under Suppressor
        window.EspiumSniffMedia = function() {
          try {
            scanAndUnpackScripts();
            const mediaNodes = document.querySelectorAll('video, audio');
            for (let i = 0; i < Math.min(mediaNodes.length, 32); i++) {
              const el = mediaNodes[i];
              if (el.paused && el.readyState < 3) {
                el.muted = true;
                const p = el.play();
                if (p && typeof p.catch === 'function') p.catch(function() {});
              }
            }
          } catch (_) {}
        };

        if (document.readyState === 'loading') {
          document.addEventListener('DOMContentLoaded', scanAndUnpackScripts);
        } else {
          setTimeout(scanAndUnpackScripts, 100);
        }
      }.toString() + ")();";

      const script = document.createElement('script');
      script.textContent = code;
      (document.head || document.documentElement).appendChild(script);
      script.remove();
    } catch (_) {}
  })();

  const hasAuthoritativeEngine = () => false;
  const sent = new Set();
  const videoIds = new WeakMap();
  const videoMediaItems = new WeakMap();
  const videoListeners = new WeakSet();
  const observedVideos = new WeakSet();
  const shadowObservers = new WeakMap();
  const controls = new Map();
  const controlButtons = new WeakMap();
  const protectedVideos = new WeakSet();
  const sourceCache = new WeakMap();
  const sourceIdentities = new WeakMap();
  const networkResources = new Map();
  const staleResourceUrls = new Set();
  let cachedVideos = [];
  let videosDirty = true;
  let lastVideoScanAt = 0;
  let lastReplayAt = 0;
  let mediaAssociation = null;
  let lastPlatformSnapshotAt = 0;
  const frameId = Math.random().toString(36).slice(2, 8);
  let nextVideoId = 0;
  let scheduled = false;
  let positionScheduled = false;

  window.addEventListener('EspiumMediaDetectedEvent', function(e) {
    if (!e || !e.detail || !e.detail.url) return;
    const detail = e.detail;
    const format = formatFor(detail.url, detail.mime);
    if (!format) return;
    const item = {
      url: detail.url,
      format: format,
      mime: detail.mime || null,
      title: document.title || "Detected Stream",
      requestReferer: detail.referer || document.location.href,
      requestHeadersJson: detail.headersJson || '',
      width: 0,
      height: 0,
      protection: ""
    };
    rememberNetworkResource({
      url: detail.url,
      mime: detail.mime,
      format: format,
      documentUrl: detail.referer || document.location.href,
      requestReferer: detail.referer || document.location.href,
      requestHeadersJson: detail.headersJson || ''
    });
    const videos = allVideoElements();
    for (const video of videos) {
      ensureControl(video, [item]);
      const host = controls.get(video);
      if (host) positionControl(video, host);
    }
    publish([item]);
    schedule();
  });

  const videoVisibilityObserver = typeof IntersectionObserver === "undefined" ? null : new IntersectionObserver(entries => {
    for (const entry of entries) {
      const video = entry.target;
      if (entry.isIntersecting) ensureControl(video, hasAuthoritativeEngine() ? [] : collectVideoItems(video));
      const host = controls.get(video);
      if (host) positionControl(video, host);
    }
  }, { threshold: 0.01 });

  function videoIdFor(video) {
    let id = videoIds.get(video);
    if (!id) {
      id = `${frameId}-${++nextVideoId}`;
      videoIds.set(video, id);
    }
    return id;
  }

  function cleanMediaUrl(raw) {
    // Media URLs can contain signed tokens, range parameters and expiring
    // authorization data. Never rewrite them: the exact observed URL is needed.
    return typeof raw === "string" ? raw : "";
  }

  function isSegmentUrl(raw) {
    try {
      const path = new URL(raw, document.baseURI).pathname.toLowerCase();
      return /\.(?:m4s|cmfv|cmfa|fmp4|ts|m2ts)$/.test(path)
        || /(?:^|[\/_-])(?:seg(?:ment)?|chunk|fragment|init)(?:[-_.]|\d)[^/]*\.(?:mp4|m4v)$/.test(path);
    } catch (_) { return true; }
  }

  function hasByteRangeQuery(raw) {
    try {
      const u = new URL(raw, document.baseURI);
      return [...u.searchParams.keys()].some(key => /^(?:range|byterange|byte_range|byte_start|byte_end|bytestart|byteend|startbyte|endbyte)$/i.test(key));
    } catch (_) { return false; }
  }

  function isProtected(video) {
    return false;
  }

  function sendRuntimeMessage(message) {
    try {
      if (typeof browser === "undefined" || !browser.runtime?.sendMessage) return Promise.resolve();
      return browser.runtime.sendMessage(message).catch(() => undefined);
    } catch (_) { return Promise.resolve(); }
  }

  function sendNativeMessage(message) {
    try {
      const payload = {
        ...message,
        pageUrl: document.location && document.location.href || ""
      };
      if (typeof browser !== "undefined" && browser.runtime && typeof browser.runtime.sendNativeMessage === "function") {
        return browser.runtime.sendNativeMessage("espium.media", payload).catch(() => undefined);
      }
      return sendRuntimeMessage(payload);
    } catch (_) { return Promise.resolve(); }
  }

  function publish(items) {
    if (hasAuthoritativeEngine()) return;
    const fresh = [];
    for (const item of items) {
      if (!item.url || !item.format || isSegmentUrl(item.url)) continue;
      const manifest = item.format === "HLS" || item.format === "DASH";
      const normalized = manifest ? { ...item, width: 0, height: 0, sizeBytes: undefined, kind: "manifest" } : { ...item, kind: "file" };
      const signature = [normalized.url, normalized.videoId || "", normalized.format || "", normalized.mime || "", normalized.width || 0, normalized.height || 0, normalized.durationSeconds || 0, normalized.protection || "", normalized.sizeBytes || 0].join("|");
      if (sent.has(signature)) continue;
      sent.add(signature);
      while (sent.size > 4096) sent.delete(sent.values().next().value);
      fresh.push(normalized);
    }
    if (fresh.length) {
      sendNativeMessage({ type: "espium-media", items: fresh });
    }
  }

  function requestNetworkReplay() {
    if (hasAuthoritativeEngine()) return;
    const now = Date.now();
    if (now - lastReplayAt < 300) return;
    lastReplayAt = now;
    sendRuntimeMessage({ type: "espium-media-rescan" });
  }

  function absoluteUrl(value) {
    if (!value) return "";
    try {
      const url = new URL(value, document.baseURI);
      return url.protocol === "http:" || url.protocol === "https:" ? url.href : "";
    } catch (_) {
      return "";
    }
  }

  function mimeFromUrl(url) {
    try {
      const parsed = new URL(url, document.baseURI);
      const raw = parsed.searchParams.get("mime") || parsed.searchParams.get("type") || "";
      return raw ? decodeURIComponent(raw.replace(/\+/g, "%20")).toLowerCase() : "";
    } catch (_) {
      return "";
    }
  }

  function effectiveMime(url, mime) {
    const supplied = (mime || "").split(";")[0].trim().toLowerCase();
    const fromUrl = mimeFromUrl(url);
    if (fromUrl && !supplied) return fromUrl;
    if (supplied.startsWith("audio/") || supplied.startsWith("video/") || /mpegurl|dash\+xml/.test(supplied)) return supplied;
    if (fromUrl) return fromUrl;
    return supplied;
  }

  function hasActualMediaMime(mime) {
    const value = (mime || "").split(";")[0].trim().toLowerCase();
    return value.startsWith("audio/") || value.startsWith("video/") ||
      /^(?:application\/(?:vnd\.apple\.mpegurl|x-mpegurl|dash\+xml|x-subrip)|text\/vtt)$/.test(value);
  }

  function formatFor(url, mime) {
    if (isSegmentUrl(url)) return "";
    const normalizedMime = effectiveMime(url, mime);
    if (normalizedMime.includes("text/vtt") || /\.vtt(?:$|[?#])/i.test(url)) return "VTT";
    if (normalizedMime.includes("x-subrip") || /\.srt(?:$|[?#])/i.test(url)) return "SRT";
    if (normalizedMime.includes("mpegurl") || /\.m3u8(?:$|[?#])/i.test(url)) return "HLS";
    if (normalizedMime.includes("dash+xml") || /\.mpd(?:$|[?#])/i.test(url)) return "DASH";
    // Check audio MIME before generic MP4/WebM MIME to keep audio streams distinct.
    if (normalizedMime.includes("audio/mpeg") || /\.mp3(?:$|[?#])/i.test(url)) return "MP3";
    if (normalizedMime.includes("audio/mp4") || /\.m4a(?:$|[?#])/i.test(url)) return "M4A";
    if (normalizedMime.includes("audio/aac") || /\.aac(?:$|[?#])/i.test(url)) return "AAC";
    if (normalizedMime.includes("audio/ogg") || /\.ogg(?:$|[?#])/i.test(url)) return "OGG";
    if (normalizedMime.includes("audio/flac") || /\.flac(?:$|[?#])/i.test(url)) return "FLAC";
    if (normalizedMime.includes("audio/wav") || /\.wav(?:$|[?#])/i.test(url)) return "WAV";
    if (normalizedMime.includes("audio/webm")) return "WebM Audio";
    if (normalizedMime.includes("video/webm") || (normalizedMime.includes("webm") && !normalizedMime.startsWith("audio/")) || /\.webm(?:$|[?#])/i.test(url)) return "WebM";
    if (normalizedMime.includes("video/mp4") || (normalizedMime.includes("mp4") && !normalizedMime.startsWith("audio/")) || /\.(?:mp4|m4v)(?:$|[?#])/i.test(url)) return "MP4";
    if (normalizedMime.includes("matroska") || /\.mkv(?:$|[?#])/i.test(url)) return "MKV";
    if (normalizedMime.includes("quicktime") || /\.mov(?:$|[?#])/i.test(url)) return "MOV";
    if (normalizedMime.includes("msvideo") || normalizedMime === "video/avi" || /\.avi(?:$|[?#])/i.test(url)) return "AVI";
    if (normalizedMime.includes("3gpp") || /\.(?:3gp|3g2)(?:$|[?#])/i.test(url)) return "3GP";
    if (normalizedMime === "video/mpeg" || /\.(?:mpg|mpeg|mpe|mpv)(?:$|[?#])/i.test(url)) return "MPEG";
    if (normalizedMime === "video/ogg" || /\.ogv(?:$|[?#])/i.test(url)) return "OGV";
    if (normalizedMime.includes("x-flv") || /\.flv(?:$|[?#])/i.test(url)) return "FLV";
    if (normalizedMime.includes("x-ms-wmv") || /\.wmv(?:$|[?#])/i.test(url)) return "WMV";
    return "";
  }

  function isLoadedMediaUrl(url) {
    for (const element of Array.from(document.querySelectorAll("video,audio")).slice(0, 64)) {
      if (absoluteUrl(element.currentSrc) === url && element.readyState >= HTMLMediaElement.HAVE_METADATA) return true;
    }
    return false;
  }

  function declaredMimeForVideo(video, url) {
    for (const source of Array.from(video.querySelectorAll("source")).slice(0, 16)) {
      if (absoluteUrl(source.src || source.getAttribute("src")) === url) {
        return source.type || source.getAttribute("type") || "";
      }
    }
    return "";
  }

  function sourceHeight(url, fallbackHeight) {
    return Number.isFinite(fallbackHeight) && fallbackHeight > 0
      ? Math.floor(fallbackHeight)
      : 0;
  }

  function sourceCandidates(video) {
    const cached = sourceCache.get(video);
    if (cached && Date.now() - cached.at < 250) return cached.sources;
    const candidates = [
      video.currentSrc, video.src, video.getAttribute("data-src"), video.getAttribute("data-video-src"),
      ...Array.from(video.querySelectorAll("source"), node => node.src || node.getAttribute("data-src")),
    ];
    const card = video.closest("article,[data-video-id],[data-testid*='video' i],[class*='video-card' i],[class*='video-item' i],[class*='player' i]");
    if (card) {
      // Never take another preview's sources from a shared player/card wrapper.
      const singleVideo = card.querySelectorAll("video").length === 1;
      const nodes = singleVideo ? card.querySelectorAll("[data-video-url],[data-file],[data-hls],[data-mp4],a[href]") : [];
      for (const node of Array.from(nodes).slice(0, 32)) {
        candidates.push(node.getAttribute("data-video-url"), node.getAttribute("data-file"), node.getAttribute("data-hls"), node.getAttribute("data-mp4"), node.getAttribute("href"));
      }
      if (singleVideo) for (const key of ["data-video-src", "data-video-url", "data-file", "data-hls", "data-mp4"]) candidates.push(card.getAttribute(key));
    }
    const sources = [...new Set(candidates.map(absoluteUrl).filter(url => url && !isSegmentUrl(url)))];
    sourceCache.set(video, { at: Date.now(), sources });
    return sources;
  }

  function sourceDimensions(video, url, format) {
    if (format === "HLS" || format === "DASH") {
      return { width: video?.videoWidth || 0, height: video?.videoHeight || 0 };
    }
    const isCurrent = video && absoluteUrl(video.currentSrc) === url;
    const intrinsicHeight = isCurrent ? video.videoHeight || 0 : 0;
    const height = sourceHeight(url, intrinsicHeight);
    return { width: isCurrent && height === intrinsicHeight ? video.videoWidth || 0 : 0, height };
  }

  function hasVideoPreview(video) {
    return Boolean(video.poster || video.currentSrc || video.src || video.getAttribute("data-src") || video.getAttribute("data-video-src")
      || video.readyState >= HTMLMediaElement.HAVE_METADATA || (!video.paused && !video.ended));
  }

  function collectVideoItems(video, id = videoIdFor(video)) {
    const title = video.getAttribute("title") || video.getAttribute("aria-label") || document.title || "Video";
    const poster = absoluteUrl(video.poster || video.getAttribute("poster") || video.getAttribute("data-poster") || "");
    const duration = video && video.duration && isFinite(video.duration) && video.duration > 0 ? Math.round(video.duration) : 0;

    const candidates = sourceCandidates(video);
    for (const [resUrl] of networkResources) {
      candidates.push(resUrl);
    }
    const existingForVideo = videoMediaItems.get(video) || [];
    for (const existingItem of existingForVideo) {
      candidates.push(existingItem.url);
    }

    const sources = [...new Set(candidates.map(absoluteUrl).filter(url => url && !isSegmentUrl(url)))];
    const items = new Map();
    for (const raw of sources) {
      const url = absoluteUrl(raw);
      if (!url) continue;
      const networkMime = networkResources.get(url)?.mime || "";
      const declaredMime = declaredMimeForVideo(video, url);
      const currentAndLoaded = absoluteUrl(video.currentSrc) === url && video.readyState >= HTMLMediaElement.HAVE_METADATA;
      const existingMatch = existingForVideo.find(x => x.url === url);
      if (!hasActualMediaMime(networkMime) && !hasActualMediaMime(declaredMime) && !currentAndLoaded && !existingMatch) continue;
      const mime = effectiveMime(url, networkMime || declaredMime || existingMatch?.mime || "");
      const format = formatFor(url, mime) || existingMatch?.format;
      if (!format || items.has(url)) continue;
      items.set(url, {
        url,
        format,
        mime: mime || null,
        title: existingMatch?.title || title,
        thumbnailUrl: poster,
        durationSeconds: duration || existingMatch?.durationSeconds || 0,
        ...sourceDimensions(video, url, format),
        videoId: id,
        protection: isProtected(video) ? "protected" : ""
      });
    }
    return [...items.values()];
  }

  function isVisibleVideo(video) {
    const rect = video.getBoundingClientRect();
    const style = getComputedStyle(video);
    return rect.width > 90 && rect.height > 70 && rect.bottom > 0 && rect.top < innerHeight && rect.right > 0 && rect.left < innerWidth
      && style.display !== "none" && style.visibility !== "hidden";
  }

  function allMediaElements(selector) {
    const found = [];
    const visit = root => {
      try { found.push(...root.querySelectorAll(selector)); } catch (_) {}
      let elements = [];
      try { elements = root.querySelectorAll("*"); } catch (_) {}
      for (const element of elements) {
        if (element.shadowRoot) visit(element.shadowRoot);
      }
    };
    visit(document);
    return [...new Set(found)];
  }

  function allVideoElements() {
    if (!videosDirty) return cachedVideos.filter(video => video.isConnected);
    if (cachedVideos.length && Date.now() - lastVideoScanAt < 250) return cachedVideos.filter(video => video.isConnected);
    const videos = [];
    const visit = root => {
      const walker = document.createTreeWalker(root, NodeFilter.SHOW_ELEMENT);
      let node = walker.nextNode();
      while (node) {
        if (node.localName === "video") videos.push(node);
        if (node.shadowRoot) { observeRoot(node.shadowRoot); visit(node.shadowRoot); }
        node = walker.nextNode();
      }
    };
    visit(document);
    cachedVideos = videos;
    videosDirty = false;
    lastVideoScanAt = Date.now();
    return videos;
  }

  function findVideoForMediaUrl(url, format) {
    const videos = allVideoElements();
    if (!videos.length) return null;
    if (videos.length === 1) return videos[0];
    if (!mediaAssociation) {
      const exact = new Map();
      for (const video of videos) {
        for (const source of sourceCandidates(video)) {
          if (!exact.has(source)) exact.set(source, video);
          else if (exact.get(source) !== video) exact.set(source, null);
        }
      }
      const streaming = videos.filter(video => /^blob:/i.test(video.currentSrc || video.src || ""));
      const ranked = videos.filter(isVisibleVideo).map(video => {
        const rect = video.getBoundingClientRect();
        return { video, area: Math.max(0, Math.min(innerWidth, rect.right) - Math.max(0, rect.left)) * Math.max(0, Math.min(innerHeight, rect.bottom) - Math.max(0, rect.top)) };
      }).sort((a, b) => b.area - a.area);
      let preferred = ranked.length >= 1 ? ranked[0].video : videos[0];
      mediaAssociation = { exact, streaming: streaming.length >= 1 ? streaming[0] : videos[0], preferred };
    }
    if (mediaAssociation.exact.get(url)) return mediaAssociation.exact.get(url);
    if ((format === "HLS" || format === "DASH") && mediaAssociation.streaming) return mediaAssociation.streaming;
    return mediaAssociation.preferred || videos[0];
  }

  function rememberNetworkResource(message) {
    const url = absoluteUrl(message.url);
    const previous = networkResources.get(url);
    const detectedMime = effectiveMime(url, message.mime || previous?.mime || "");
    if (!hasActualMediaMime(detectedMime) && !isLoadedMediaUrl(url)) return;
    const format = formatFor(url, detectedMime);
    if (!format) return;
    if (message.replayed && staleResourceUrls.has(url)) return;
    if (!message.replayed) staleResourceUrls.delete(url);
    networkResources.delete(url);
    networkResources.set(url, { ...previous, ...message, url, format, at: Date.now() });
    while (networkResources.size > 128) networkResources.delete(networkResources.keys().next().value);
  }

  function isSearchEnginePage() {
    try {
      const host = location.hostname.toLowerCase();
      const path = location.pathname.toLowerCase();
      return (host.includes("google.") && path.includes("/search")) ||
             (host.includes("bing.") && path.includes("/search")) ||
             (host.includes("duckduckgo.")) ||
             (host.includes("search.brave.com"));
    } catch (_) {
      return false;
    }
  }

  function isYouTubeMediaUrl(urlStr) {
    if (isSearchEnginePage()) return true;
    if (!urlStr || typeof urlStr !== "string") return false;
    try {
      const u = new URL(urlStr, location.href);
      const h = u.hostname.toLowerCase();
      return h === "youtube.com" || h.endsWith(".youtube.com") ||
             h === "youtu.be" || h.endsWith(".youtu.be") ||
             h === "googlevideo.com" || h.endsWith(".googlevideo.com") ||
             h === "youtube-nocookie.com" || h.endsWith(".youtube-nocookie.com") ||
             h === "youtube.googleapis.com" || h.endsWith(".youtube.googleapis.com");
    } catch (_) {
      const l = urlStr.toLowerCase();
      return l.includes("youtube.com") || l.includes("youtu.be") || l.includes("googlevideo.com") || l.includes("youtube-nocookie.com");
    }
  }

  function isYouTubeVideoOrSource(video, sources) {
    if (!video) return true;
    if (isSearchEnginePage()) return true;
    const currentSrc = String(video.currentSrc || video.src || "").toLowerCase();
    if (isYouTubeMediaUrl(currentSrc)) return true;
    const poster = String(video.poster || "").toLowerCase();
    if (isYouTubeMediaUrl(poster)) return true;
    const parentAnchor = video.closest("a[href]");
    if (parentAnchor && isYouTubeMediaUrl(parentAnchor.href)) return true;
    const iframe = video.closest("iframe");
    if (iframe && isYouTubeMediaUrl(iframe.src || "")) return true;
    const titleAttr = String(video.getAttribute("title") || video.getAttribute("aria-label") || "").toLowerCase();
    if (titleAttr.includes("youtube")) return true;
    const container = video.closest("div, article, section");
    if (container && container.textContent && container.textContent.toLowerCase().includes("youtube")) return true;
    if (Array.isArray(sources)) {
      for (const item of sources) {
        if (item && (item.url && isYouTubeMediaUrl(item.url) || String(item.title || "").toLowerCase().includes("youtube"))) return true;
      }
    }
    try {
      const videoCandidates = sourceCandidates(video);
      for (const candidate of videoCandidates) {
        if (isYouTubeMediaUrl(candidate)) return true;
      }
    } catch (_) {}
    return false;
  }

  function networkMediaItem(resource) {
    const url = cleanMediaUrl(resource.url);
    if (isYouTubeMediaUrl(url)) return null;
    const video = findVideoForMediaUrl(url, resource.format);
    if (video && isYouTubeVideoOrSource(video, [])) return null;
    const exactSource = video && sourceCandidates(video).includes(url);
    if ((resource.rangedQuery || hasByteRangeQuery(url)) && !exactSource) return null;
    const manifest = resource.format === "HLS" || resource.format === "DASH";
    const duration = video && video.duration && isFinite(video.duration) && video.duration > 0 ? Math.round(video.duration) : 0;
    const item = {
      url: url, format: resource.format,
      mime: effectiveMime(url, resource.mime) || null,
      requestReferer: resource.documentUrl || "",
      title: (video && (video.getAttribute("title") || video.getAttribute("aria-label"))) || document.title || "Video",
      durationSeconds: duration,
      ...sourceDimensions(video, url, resource.format),
      videoId: video ? videoIdFor(video) : "",
      sizeBytes: !manifest && Number(resource.sizeBytes) > 0 ? Number(resource.sizeBytes) : undefined,
      protection: isProtected(video) ? "protected" : "",
    };
    if (video) ensureControl(video, (videoMediaItems.get(video) || []).concat(item));
    return item;
  }

  function positionControl(video, host) {
    if (!video || !video.isConnected || !isVisibleVideo(video) || isYouTubeVideoOrSource(video, videoMediaItems.get(video))) {
      if (host) host.style.setProperty("display", "none", "important");
      return;
    }
    const fullscreenRoot = document.fullscreenElement;
    if (fullscreenRoot && (fullscreenRoot === video || !fullscreenRoot.contains(video))) {
      host.style.setProperty("display", "none", "important");
      return;
    }
    const controlParent = fullscreenRoot || document.documentElement || document.body;
    if (host.parentElement !== controlParent) {
      try { controlParent.appendChild(host); } catch (_) {}
    }
    const playerWrapper = video.closest(".jwplayer, .video-js, .plyr, .clappr") || video;
    const rect = playerWrapper.getBoundingClientRect();
    const buttonSize = 34;
    const edgeInset = 8;
    const maxLeft = Math.max(4, (innerWidth || 360) - buttonSize - 4);
    const maxTop = Math.max(4, (innerHeight || 640) - buttonSize - 4);
    const leftPos = Math.max(4, Math.min(maxLeft, rect.left + edgeInset));
    const topPos = Math.max(4, Math.min(maxTop, rect.top + (fullscreenRoot ? 52 : edgeInset)));
    host.style.setProperty("display", "block", "important");
    host.style.setProperty("left", `${leftPos}px`, "important");
    host.style.setProperty("top", `${topPos}px`, "important");
  }

  function positionAllControlsOnNextFrame() {
    if (positionScheduled) return;
    positionScheduled = true;
    requestAnimationFrame(() => {
      positionScheduled = false;
      for (const [video, host] of controls) positionControl(video, host);
    });
  }

  function showControlForPlayback(video) {
    if (!video || video.localName !== "video" || !isVisibleVideo(video)) return;
    const id = videoIdFor(video);
    const items = collectVideoItems(video, id);
    if (isYouTubeVideoOrSource(video, items)) return;
    ensureControl(video, items);
    const host = controls.get(video);
    if (host) requestAnimationFrame(() => positionControl(video, host));
    const allowedItems = items.filter(item => !isYouTubeMediaUrl(item.url));
    if (allowedItems.length) publish(allowedItems);
    schedule();
  }

  function ensureControl(video, sources) {
    if (!video || !video.isConnected || !isVisibleVideo(video) || isYouTubeVideoOrSource(video, sources)) {
      const existing = controls.get(video);
      if (existing) existing.style.setProperty("display", "none", "important");
      return;
    }
    const mergedSources = new Map([...(videoMediaItems.get(video) || []), ...sources].map(item => [item.url, item]));
    videoMediaItems.set(video, [...mergedSources.values()]);
    let host = controls.get(video);
    const maxH = Math.max(video.videoHeight || 0, ...([...mergedSources.values()].map(item => item.height || 0)));
    const badgeText = maxH >= 2160 ? "4K" : maxH >= 1440 ? "2K" : maxH >= 720 ? "HD" : "HD";
    const badgeHtml = `<span style="position:absolute;top:-4px;right:-4px;background:#e53935;color:#fff;font-size:8px;font-weight:bold;padding:1px 4px;border-radius:5px;line-height:1;box-shadow:0 1px 3px rgba(0,0,0,0.4);pointer-events:none;">${badgeText}</span>`;
    const iconSvg = '<svg viewBox="0 0 24 24" width="19" height="19" aria-hidden="true"><path d="M12 3v11m0 0 4-4m-4 4-4-4M5 16v3a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1v-3" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/></svg>';

    if (!host) {
      host = document.createElement("div");
      host.setAttribute("data-espium-media-control", "true");
      host.style.cssText = "position:fixed!important;z-index:2147483647!important;width:34px!important;height:34px!important;pointer-events:none!important;box-sizing:border-box!important;margin:0!important;padding:0!important;background:transparent!important;";
      const shadow = host.attachShadow({ mode: "closed" });
      const button = document.createElement("button");
      button.type = "button";
      button.setAttribute("aria-label", "Download video");
      button.title = "Download video";
      button.innerHTML = iconSvg + badgeHtml;
      button.style.cssText = "all:initial;position:relative;box-sizing:border-box;width:34px;height:34px;border:0;border-radius:6px;background:rgba(0,0,0,0.55);backdrop-filter:blur(12px);-webkit-backdrop-filter:blur(12px);color:#fff;display:flex;align-items:center;justify-content:center;box-shadow:0 2px 8px rgba(0,0,0,0.4);cursor:pointer;pointer-events:auto;";
      const triggerDownload = event => {
        if (event) {
          event.preventDefault();
          event.stopPropagation();
          event.stopImmediatePropagation();
        }
        requestNetworkReplay();
        discover();
        const videoId = videoIdFor(video);
        const items = new Map([
          ...(videoMediaItems.get(video) || []),
          ...collectVideoItems(video, videoId)
        ].map(item => [item.url, item]));
        const payload = {
          type: "espium-media-open",
          videoId,
          items: [...items.values()].filter(item => !isSegmentUrl(item.url)).map(item => item.format === "HLS" || item.format === "DASH" ? { ...item, sizeBytes: undefined } : item)
        };
        sendNativeMessage(payload).then(() => {});
      };

      let handled = false;
      const onTouchOrClick = event => {
        if (event) {
          event.preventDefault();
          event.stopPropagation();
          event.stopImmediatePropagation();
        }
        if (handled) return;
        handled = true;
        setTimeout(() => { handled = false; }, 400);
        triggerDownload(event);
      };

      button.addEventListener("pointerdown", onTouchOrClick, true);
      button.addEventListener("touchstart", onTouchOrClick, true);
      button.addEventListener("touchend", event => {
        if (event) {
          event.preventDefault();
          event.stopPropagation();
          event.stopImmediatePropagation();
        }
      }, true);
      button.addEventListener("click", onTouchOrClick, true);
      shadow.appendChild(button);
      controlButtons.set(host, button);
      (document.documentElement || document.body).appendChild(host);
      controls.set(video, host);
    } else {
      const button = controlButtons.get(host);
      if (button) button.innerHTML = iconSvg + badgeHtml;
    }
    positionControl(video, host);
  }

  function extractPageBatchLinks() {
    const links = new Map();
    const downloadableExt = /\.(?:mp4|mkv|webm|mov|avi|3gp|flv|wmv|mp3|m4a|aac|flac|wav|pdf|zip|rar|7z|apk|exe|dmg|iso|jpg|png|gif|webp|vtt|srt|m3u8|mpd)(?:[?#]|$)/i;
    for (const a of document.querySelectorAll('a[href]')) {
      const url = absoluteUrl(a.href);
      if (url && downloadableExt.test(url) && !links.has(url)) {
        links.set(url, {
          url: url,
          title: (a.textContent || a.getAttribute('download') || document.title || 'Link').trim().slice(0, 100),
          requestReferer: document.location.href
        });
      }
    }
    return [...links.values()].slice(0, 256);
  }

  function discover() {
    scheduled = false;
    mediaAssociation = null;
    const found = new Map();
    const engineOwnsDetection = hasAuthoritativeEngine();
    for (const video of allVideoElements()) {
      const identity = video.currentSrc || video.src || video.getAttribute("data-src") || "";
      const oldIdentity = sourceIdentities.get(video);
      if (oldIdentity && identity && oldIdentity !== identity) {
        for (const item of videoMediaItems.get(video) || []) {
          networkResources.delete(item.url);
          staleResourceUrls.add(item.url);
        }
        while (staleResourceUrls.size > 512) staleResourceUrls.delete(staleResourceUrls.values().next().value);
        videoMediaItems.delete(video);
        videoIds.delete(video);
        sourceCache.delete(video);
        protectedVideos.delete(video);
      }
      if (identity) sourceIdentities.set(video, identity);
      const id = videoIdFor(video);
      if (videoVisibilityObserver && !observedVideos.has(video)) {
        observedVideos.add(video);
        videoVisibilityObserver.observe(video);
      }
      if (!videoListeners.has(video)) {
        videoListeners.add(video);
        const refreshVideoControl = () => {
          sourceCache.delete(video);
          requestNetworkReplay();
          const items = collectVideoItems(video, videoIdFor(video));
          ensureControl(video, items);
          const host = controls.get(video);
          if (host) requestAnimationFrame(() => positionControl(video, host));
          if (items.length) publish(items);
          schedule();
        };
        for (const eventName of ["play", "playing", "loadedmetadata", "loadeddata", "canplay", "timeupdate", "resize"]) {
          video.addEventListener(eventName, refreshVideoControl, { passive: true });
        }
      }
      ensureControl(video, collectVideoItems(video, id));
      const dimensions = { width: video.videoWidth || 0, height: video.videoHeight || 0 };
      const title = video.getAttribute("title") || video.getAttribute("aria-label") || document.title || "Video";
      if (!video.__espiumProtectionListener) {
        video.__espiumProtectionListener = true;
      }
      const mediaItems = collectVideoItems(video, id);
      ensureControl(video, mediaItems);
      for (const item of mediaItems) found.set(item.url, item);
    }

    // The detection engine owns media discovery in the top frame. detector.js
    // keeps only the floating player control there; iframe detection remains
    // as the compatibility path for embedded players.
    if (engineOwnsDetection) {
      sendPlatformSnapshot();
      for (const [video, host] of controls) positionControl(video, host);
      return;
    }

    for (const audio of allMediaElements("audio")) {
      const sources = [
        audio.currentSrc, audio.src, audio.getAttribute("data-src"),
        ...Array.from(audio.querySelectorAll("source"), node => node.src || node.getAttribute("data-src"))
      ];
      for (const raw of sources) {
        const url = absoluteUrl(raw);
      const resourceMime = networkResources.get(url)?.mime || "";
      if (!hasActualMediaMime(resourceMime) && !isLoadedMediaUrl(url)) continue;
      const mime = effectiveMime(url, resourceMime);
      const format = formatFor(url, mime);
        if (url && format && !found.has(url)) {
          found.set(url, {
            url,
            format,
          mime: mime || null,
            title: audio.getAttribute("title") || document.title || "Audio Track",
            width: 0,
            height: 0,
            protection: "",
          });
        }
      }
    }

    let metaDuration = 0;
    const durMeta = document.querySelector("meta[property*='duration' i],meta[name*='duration' i]");
    if (durMeta) {
      const val = durMeta.getAttribute("content") || "";
      const parsed = parseFloat(val);
      if (parsed > 0) metaDuration = Math.round(parsed);
    }

    for (const metaNode of document.querySelectorAll(
      "meta[property*='video' i],meta[property*='audio' i],meta[name*='video' i],meta[name*='audio' i],meta[name='twitter:player:stream'],link[rel='preload'][as='video'],link[rel='preload'][as='audio']"
    )) {
      const raw = metaNode.getAttribute("content") || metaNode.getAttribute("href");
      const url = absoluteUrl(raw);
      const resourceMime = networkResources.get(url)?.mime || "";
      if (!hasActualMediaMime(resourceMime) && !isLoadedMediaUrl(url)) continue;
      const mime = effectiveMime(url, resourceMime);
      const format = formatFor(url, mime);
      if (url && format && !found.has(url)) {
        found.set(url, {
          url,
          format,
          mime: mime || null,
          title: document.title || "Shared Media",
          durationSeconds: metaDuration,
          width: 0,
          height: sourceHeight(url, 0),
          protection: "",
        });
      }
    }

    for (const jsonLd of document.querySelectorAll("script[type='application/ld+json']")) {
      try {
        const data = JSON.parse(jsonLd.textContent || "");
        const durationSecs = Math.round(parseFloat(data.duration || data.video?.duration || 0)) || metaDuration;
        const candidates = [data.contentUrl, data.embedUrl, data.video?.contentUrl, data.audio?.contentUrl];
        for (const raw of candidates) {
          const url = absoluteUrl(raw);
          const resourceMime = networkResources.get(url)?.mime || "";
          if (!hasActualMediaMime(resourceMime) && !isLoadedMediaUrl(url)) continue;
          const mime = effectiveMime(url, resourceMime);
          const format = formatFor(url, mime);
          if (url && format && !found.has(url)) {
            found.set(url, {
              url,
              format,
              mime: mime || null,
              title: data.name || document.title || "Shared Media",
              durationSeconds: durationSecs,
              width: 0,
              height: sourceHeight(url, 0),
              protection: "",
            });
          }
        }
      } catch (_) {}
    }

    for (const [url, resource] of networkResources) {
      if (Date.now() - resource.at > 5 * 60 * 1000) { networkResources.delete(url); continue; }
      const item = networkMediaItem(resource);
      if (item) found.set(url, item);
    }

    publish([...found.values()]);
    sendPlatformSnapshot();
    for (const [video, host] of controls) positionControl(video, host);
  }

  function sendPlatformSnapshot() {
    if (window.top !== window) return;
    const now = Date.now();
    if (now - lastPlatformSnapshotAt < 5000) return;
    lastPlatformSnapshotAt = now;

    const roots = [];
    const jsonLd = [];

    for (const script of Array.from(document.scripts || []).slice(0, 100)) {
      const text = script.textContent || "";
      if (!text || text.length > 1024 * 1024) continue;
      if (script.type === "application/ld+json") {
        try {
          const parsed = JSON.parse(text);
          jsonLd.push(parsed);
          roots.push(parsed);
        } catch (_) {}
        continue;
      }
      if (script.type === "application/json" || /(?:video_info|videoInfo|playAddr|play_addr|aweme_detail|playerConfig|videoData|contentUrl)/i.test(text)) {
        try {
          const parsed = JSON.parse(text);
          if (parsed && typeof parsed === "object") roots.push(parsed);
        } catch (_) {}
      }
    }

    const domCandidates = [];
    for (const video of allVideoElements().slice(0, 32)) {
      for (const node of [video, ...Array.from(video.querySelectorAll("source")).slice(0, 16)]) {
        const url = absoluteUrl(node.currentSrc || node.src || node.getAttribute("src") || node.getAttribute("data-src"));
        if (!url || isSegmentUrl(url)) continue;
        const current = absoluteUrl(video.currentSrc) === url;
        const declaredMime = node.type || node.getAttribute("type") || "";
        const networkMime = networkResources.get(url)?.mime || "";
        if (!hasActualMediaMime(declaredMime) && !hasActualMediaMime(networkMime) &&
            !(current && video.readyState >= HTMLMediaElement.HAVE_METADATA)) continue;
        const mime = effectiveMime(url, networkMime || declaredMime);
        domCandidates.push({
          url: url,
          mime: mime || null,
          width: current ? video.videoWidth || 0 : 0,
          height: current ? video.videoHeight || 0 : 0,
          durationSeconds: video.duration && isFinite(video.duration) && video.duration > 0 ? Math.round(video.duration) : null,
          title: video.getAttribute("title") || video.getAttribute("aria-label") || document.title || null
        });
      }
    }

    const openGraph = {};
    for (const node of Array.from(document.querySelectorAll("meta[property],meta[name]")).slice(0, 128)) {
      const key = (node.getAttribute("property") || node.getAttribute("name") || "").trim().toLowerCase();
      const value = (node.getAttribute("content") || "").trim();
      if (!value || value.length > 8192) continue;
      if (/^(?:og:video(?::(?:url|secure_url|type|width|height|duration))?|og:image(?::secure_url)?|twitter:player:stream|twitter:player:stream:content_type|twitter:image|twitter:player:width|twitter:player:height)$/.test(key)) {
        openGraph[key] = value;
      }
    }
    const metaMediaUrl = absoluteUrl(openGraph["og:video:secure_url"] || openGraph["og:video:url"] || openGraph["og:video"] || openGraph["twitter:player:stream"]);
    const metaMime = openGraph["og:video:type"] || openGraph["twitter:player:stream:content_type"] || "";
    const metaCandidate = metaMediaUrl ? [{
      url: metaMediaUrl,
      mime: hasActualMediaMime(metaMime) ? metaMime : null,
      width: 0,
      height: 0,
      durationSeconds: Number(openGraph["og:video:duration"]) || null,
      thumbnailUrl: absoluteUrl(openGraph["og:image:secure_url"] || openGraph["og:image"] || openGraph["twitter:image"]) || null,
      title: document.title || null
    }] : [];

    const networkCandidates = [];
    for (const resource of networkResources.values()) {
      if (!resource || Date.now() - resource.at > 5 * 60 * 1000) continue;
      networkCandidates.push({
        url: resource.url,
        mime: resource.mime || null,
        kind: resource.kind || "file",
        sizeBytes: Number(resource.sizeBytes) > 0 ? Number(resource.sizeBytes) : null
      });
      if (networkCandidates.length >= 128) break;
    }

    const snapshot = {
      pageUrl: document.location && document.location.href || "",
      networkCandidates: networkCandidates,
      domCandidates: domCandidates,
      mediaCandidates: domCandidates.concat(metaCandidate),
      jsonLd: jsonLd,
      openGraph: openGraph,
      meta: openGraph,
      embeddedData: roots.slice(0, 12)
    };
    const selectedKeys = [
      "playerData", "player_data", "itemInfo", "item_info", "awemeDetail", "aweme_detail",
      "videoData", "video_data", "videoInfo", "video_info", "playerConfig", "player_config",
      "config", "data", "mediaData", "postData", "media", "files", "request", "video"
    ];
    for (const root of roots) {
      if (!root || typeof root !== "object") continue;
      for (const key of selectedKeys) {
        if (root[key] !== undefined && snapshot[key] === undefined) snapshot[key] = root[key];
      }
    }

    sendRuntimeMessage({ type: "espium-platform-snapshot", pageUrl: snapshot.pageUrl, data: snapshot });
  }

  function schedule() {
    if (scheduled) return;
    scheduled = true;
    setTimeout(discover, 120);
  }

  function observeRoot(root) {
    if (shadowObservers.has(root)) return;
    const observer = new MutationObserver(records => {
      if (records.some(record => record.type === "childList")) videosDirty = true;
      if (records.some(record => {
        const target = record.target;
        return !(target.nodeType === Node.ELEMENT_NODE && (
          target.matches("[data-espium-media-control]") || target.closest("[data-espium-media-control]")
        ));
      })) schedule();
    });
    observer.observe(root, {
      childList: true,
      subtree: true,
      attributes: true,
      attributeFilter: ["src", "type", "poster", "data-src", "data-video-src", "class", "style", "hidden"]
    });
    shadowObservers.set(root, observer);
  }

  if (document.documentElement) observeRoot(document.documentElement);
  else document.addEventListener("DOMContentLoaded", () => {
    if (document.documentElement) observeRoot(document.documentElement);
    schedule();
  }, { once: true });
  document.addEventListener("loadedmetadata", schedule, true);
  document.addEventListener("loadeddata", schedule, true);
  document.addEventListener("canplay", schedule, true);
  document.addEventListener("play", event => {
    showControlForPlayback(event.target);
  }, true);
  document.addEventListener("playing", event => {
    showControlForPlayback(event.target);
  }, true);
  document.addEventListener("scroll", positionAllControlsOnNextFrame, { capture: true, passive: true });
  window.addEventListener("resize", positionAllControlsOnNextFrame, { passive: true });
  document.addEventListener("fullscreenchange", positionAllControlsOnNextFrame);
  if (typeof browser !== "undefined" && browser.runtime?.onMessage) {
    browser.runtime.onMessage.addListener(message => {
      if (hasAuthoritativeEngine() || !message || message.type !== "espium-network-media") return;
      rememberNetworkResource(message);
      schedule();
    });
  }

  try {
    if (!hasAuthoritativeEngine()) {
      for (const entry of performance.getEntriesByType("resource")) rememberNetworkResource({ url: entry.name });
    }
  } catch (_) {}
  if (!hasAuthoritativeEngine() && typeof PerformanceObserver !== "undefined") {
    try {
      new PerformanceObserver(list => {
        for (const entry of list.getEntries()) rememberNetworkResource({ url: entry.name });
        schedule();
      }).observe({ entryTypes: ["resource"] });
    } catch (_) {}
  }
  requestNetworkReplay();
  discover();
  // Keep SPA/player source changes discoverable without a tight polling loop.
  setInterval(() => {
    if (document.visibilityState !== "hidden") discover();
  }, 3000);
})();
