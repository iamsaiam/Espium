/**
 * ESPium Media Detector - URL Utils
 */

(function (root, factory) {
  "use strict";

  const api = factory();

  if (typeof module === "object" && module.exports) {
    module.exports = api;
  }

  root.Espium = root.Espium || {};
  root.Espium.UrlUtils = api;
})(typeof globalThis !== "undefined" ? globalThis : this, function () {
  "use strict";

  const DEFAULTS = Object.freeze({
    maxUrlLength: 16384,
    allowedProtocols: ["http:", "https:"]
  });

  const PLATFORM_HOSTS = Object.freeze({
    facebook: [
      "facebook.com",
      "fb.watch",
      "fb.com"
    ],
    instagram: [
      "instagram.com"
    ],
    tiktok: [
      "tiktok.com"
    ],
    vimeo: [
      "vimeo.com"
    ],
    x: [
      "x.com",
      "twitter.com"
    ],
    reddit: [
      "reddit.com",
      "redd.it"
    ]
  });

  const MANIFEST_EXTENSIONS = Object.freeze({
    hls: [".m3u8"],
    dash: [".mpd"]
  });

  const MEDIA_EXTENSIONS = new Set([
    ".mp4",
    ".m4v",
    ".webm",
    ".mkv",
    ".mov",
    ".avi",
    ".3gp",
    ".ts",
    ".m2ts",
    ".mts",
    ".mpg",
    ".mpeg",
    ".ogv",
    ".wmv",
    ".flv",
    ".f4v",
    ".mp3",
    ".m4a",
    ".aac",
    ".ogg",
    ".oga",
    ".opus",
    ".wav",
    ".flac",
    ".weba",
    ".wma"
  ]);

  const TRACKING_PARAMETERS = new Set([
    "utm_source",
    "utm_medium",
    "utm_campaign",
    "utm_term",
    "utm_content",
    "utm_id",
    "gclid",
    "dclid",
    "fbclid",
    "msclkid",
    "mc_cid",
    "mc_eid"
  ]);

  function safeString(value, maxLength) {
    if (value === null || value === undefined) {
      return "";
    }

    return String(value)
      .trim()
      .slice(0, maxLength || DEFAULTS.maxUrlLength);
  }

  function isValidUrlInput(value) {
    if (typeof value !== "string") {
      return false;
    }

    const input = value.trim();

    if (!input || input.length > DEFAULTS.maxUrlLength) {
      return false;
    }

    if (/[\u0000-\u0020\u007f]/.test(input)) {
      return false;
    }

    return true;
  }

  function parseUrl(value, options) {
    const config = Object.assign({}, DEFAULTS, options || {});
    const input = safeString(value, config.maxUrlLength);

    if (!isValidUrlInput(input)) {
      return null;
    }

    try {
      const parsed = new URL(input);

      const allowed = Array.isArray(config.allowedProtocols)
        ? config.allowedProtocols
        : DEFAULTS.allowedProtocols;

      if (!allowed.includes(parsed.protocol.toLowerCase())) {
        return null;
      }

      if (!parsed.hostname) {
        return null;
      }

      return parsed;
    } catch (_) {
      return null;
    }
  }

  function normalizeUrl(value, options) {
    const parsed = parseUrl(value, options);

    if (!parsed) {
      return "";
    }

    parsed.hash = "";

    return parsed.href;
  }

  function isHttpUrl(value) {
    return !!parseUrl(value, {
      allowedProtocols: ["http:", "https:"]
    });
  }

  function isHttpsUrl(value) {
    const parsed = parseUrl(value);

    return !!parsed && parsed.protocol === "https:";
  }

  function getHostname(value) {
    const parsed = parseUrl(value);

    return parsed ? parsed.hostname.toLowerCase() : "";
  }

  function getOrigin(value) {
    const parsed = parseUrl(value);

    return parsed ? parsed.origin : "";
  }

  function getPathname(value) {
    const parsed = parseUrl(value);

    return parsed ? parsed.pathname : "";
  }

  function getExtension(value) {
    const parsed = parseUrl(value);

    if (!parsed) {
      return "";
    }

    const pathname = parsed.pathname;
    const lastSlash = pathname.lastIndexOf("/");
    const filename = pathname.slice(lastSlash + 1);
    const dotIndex = filename.lastIndexOf(".");

    if (dotIndex <= 0 || dotIndex === filename.length - 1) {
      return "";
    }

    return filename.slice(dotIndex).toLowerCase();
  }

  function getFilename(value) {
    const parsed = parseUrl(value);

    if (!parsed) {
      return "";
    }

    const pathname = parsed.pathname;
    const lastSlash = pathname.lastIndexOf("/");

    try {
      return decodeURIComponent(pathname.slice(lastSlash + 1));
    } catch (_) {
      return pathname.slice(lastSlash + 1);
    }
  }

  function isManifestUrl(value) {
    const extension = getExtension(value);

    return (
      MANIFEST_EXTENSIONS.hls.includes(extension) ||
      MANIFEST_EXTENSIONS.dash.includes(extension)
    );
  }

  function getManifestType(value) {
    const extension = getExtension(value);

    if (MANIFEST_EXTENSIONS.hls.includes(extension)) {
      return "hls";
    }

    if (MANIFEST_EXTENSIONS.dash.includes(extension)) {
      return "dash";
    }

    return null;
  }

  function isMediaFileUrl(value) {
    return MEDIA_EXTENSIONS.has(getExtension(value));
  }

  function getMediaExtension(value) {
    const extension = getExtension(value);

    return MEDIA_EXTENSIONS.has(extension) ? extension : "";
  }

  function hostnameMatches(hostname, domain) {
    const host = safeString(hostname, 512).toLowerCase();
    const target = safeString(domain, 256).toLowerCase();

    if (!host || !target) {
      return false;
    }

    return host === target || host.endsWith("." + target);
  }

  function getPlatform(value) {
    const hostname = getHostname(value);

    if (!hostname) {
      return "unknown";
    }

    for (const [platform, domains] of Object.entries(PLATFORM_HOSTS)) {
      if (domains.some(domain => hostnameMatches(hostname, domain))) {
        return platform;
      }
    }

    return "generic";
  }

  function isPlatformUrl(value, platform) {
    const normalized = safeString(platform, 64).toLowerCase();

    if (normalized === "twitter") {
      return getPlatform(value) === "x";
    }

    return getPlatform(value) === normalized;
  }

  function getQueryParameter(value, name) {
    const parsed = parseUrl(value);

    if (!parsed || !name) {
      return null;
    }

    return parsed.searchParams.get(String(name));
  }

  function getAllQueryParameters(value, name) {
    const parsed = parseUrl(value);

    if (!parsed || !name) {
      return [];
    }

    return parsed.searchParams.getAll(String(name));
  }

  function setQueryParameter(value, name, parameterValue) {
    const parsed = parseUrl(value);

    if (!parsed || !name) {
      return "";
    }

    parsed.searchParams.set(
      String(name),
      String(parameterValue)
    );

    return parsed.href;
  }

  function removeQueryParameter(value, name) {
    const parsed = parseUrl(value);

    if (!parsed || !name) {
      return "";
    }

    parsed.searchParams.delete(String(name));

    return parsed.href;
  }

  function removeTrackingParameters(value) {
    const parsed = parseUrl(value);

    if (!parsed) {
      return "";
    }

    for (const key of Array.from(parsed.searchParams.keys())) {
      if (TRACKING_PARAMETERS.has(key.toLowerCase())) {
        parsed.searchParams.delete(key);
      }
    }

    return parsed.href;
  }

  function resolveUrl(relativeUrl, baseUrl) {
    const relative = safeString(relativeUrl);
    const base = parseUrl(baseUrl);

    if (!relative || !base) {
      return "";
    }

    try {
      const resolved = new URL(relative, base);

      if (!["http:", "https:"].includes(resolved.protocol)) {
        return "";
      }

      return resolved.href;
    } catch (_) {
      return "";
    }
  }

  function isSameOrigin(firstUrl, secondUrl) {
    const first = parseUrl(firstUrl);
    const second = parseUrl(secondUrl);

    if (!first || !second) {
      return false;
    }

    return first.origin === second.origin;
  }

  function isSameDomain(firstUrl, secondUrl) {
    const first = getHostname(firstUrl);
    const second = getHostname(secondUrl);

    if (!first || !second) {
      return false;
    }

    return first === second;
  }

  function isThirdPartyResource(resourceUrl, pageUrl) {
    const resource = parseUrl(resourceUrl);
    const page = parseUrl(pageUrl);

    if (!resource || !page) {
      return false;
    }

    return resource.origin !== page.origin;
  }

  function isBlobUrl(value) {
    return typeof value === "string" &&
      value.trim().toLowerCase().startsWith("blob:");
  }

  function isDataUrl(value) {
    return typeof value === "string" &&
      value.trim().toLowerCase().startsWith("data:");
  }

  function isPotentialMediaUrl(value) {
    if (isBlobUrl(value) || isDataUrl(value)) {
      return true;
    }

    return isMediaFileUrl(value) || isManifestUrl(value);
  }

  function getSafeDisplayUrl(value) {
    const parsed = parseUrl(value);

    if (!parsed) {
      return "";
    }

    parsed.username = "";
    parsed.password = "";

    for (const key of Array.from(parsed.searchParams.keys())) {
      if (
        /token|auth|signature|sig|key|session|credential|password|secret/i.test(key)
      ) {
        parsed.searchParams.set(key, "[REDACTED]");
      }
    }

    return parsed.href;
  }

  function getDomainWithoutSubdomain(value) {
    const hostname = getHostname(value);

    if (!hostname) {
      return "";
    }

    const parts = hostname.split(".");

    if (parts.length <= 2) {
      return hostname;
    }

    const commonSecondLevel = new Set([
      "co.uk",
      "org.uk",
      "ac.uk",
      "com.au",
      "net.au",
      "org.au",
      "co.nz",
      "com.br",
      "com.bd",
      "co.in",
      "co.jp"
    ]);

    const lastTwo = parts.slice(-2).join(".");

    if (commonSecondLevel.has(lastTwo) && parts.length >= 3) {
      return parts.slice(-3).join(".");
    }

    return lastTwo;
  }

  function extractVideoId(value, platform) {
    const parsed = parseUrl(value);

    if (!parsed) {
      return null;
    }

    const detectedPlatform = platform || getPlatform(value);

    if (detectedPlatform === "vimeo") {
      const match = parsed.pathname.match(/\/(?:video\/)?(\d+)/);
      return match ? match[1] : null;
    }

    if (detectedPlatform === "tiktok") {
      const match = parsed.pathname.match(/\/video\/(\d+)/);
      return match ? match[1] : null;
    }

    if (detectedPlatform === "instagram") {
      const match = parsed.pathname.match(/\/(?:p|reel|reels|tv)\/([^/]+)/);
      return match ? match[1] : null;
    }

    if (detectedPlatform === "x") {
      const match = parsed.pathname.match(/\/status\/(\d+)/);
      return match ? match[1] : null;
    }

    if (detectedPlatform === "reddit") {
      const match = parsed.pathname.match(/\/comments\/([^/]+)/);
      return match ? match[1] : null;
    }

    return null;
  }

  return Object.freeze({
    parseUrl,
    normalizeUrl,
    isValidUrlInput,
    isHttpUrl,
    isHttpsUrl,
    getHostname,
    getOrigin,
    getPathname,
    getExtension,
    getFilename,
    isManifestUrl,
    getManifestType,
    isMediaFileUrl,
    getMediaExtension,
    getPlatform,
    isPlatformUrl,
    getQueryParameter,
    getAllQueryParameters,
    setQueryParameter,
    removeQueryParameter,
    removeTrackingParameters,
    resolveUrl,
    isSameOrigin,
    isSameDomain,
    isThirdPartyResource,
    isBlobUrl,
    isDataUrl,
    isPotentialMediaUrl,
    getSafeDisplayUrl,
    getDomainWithoutSubdomain,
    extractVideoId,
    hostnameMatches
  });
});
