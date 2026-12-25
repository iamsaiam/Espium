/**
 * ESPium Media Detector - Error Handler
 */

(function (root, factory) {
    "use strict";

    const api = factory();

    if (typeof module === "object" && module.exports) {
        module.exports = api;
    }

    root.Espium = root.Espium || {};
    root.Espium.ErrorHandler = api;

})(typeof globalThis !== "undefined" ? globalThis : this, function () {
    "use strict";

    const LEVELS = Object.freeze({
        DEBUG: "debug",
        INFO: "info",
        WARN: "warn",
        ERROR: "error",
        FATAL: "fatal"
    });

    const CATEGORIES = Object.freeze({
        NETWORK: "network",
        DETECTION: "detection",
        MANIFEST: "manifest",
        PARSING: "parsing",
        DOWNLOAD: "download",
        PLATFORM: "platform",
        VALIDATION: "validation",
        SECURITY: "security",
        STORAGE: "storage",
        INTERNAL: "internal",
        UNKNOWN: "unknown"
    });

    const DEFAULT_CONFIG = Object.freeze({
        enabled: true,
        minLevel: "debug",
        maxHistory: 200,
        includeStack: true,
        includeTimestamp: true,
        logToConsole: true,
        sensitiveKeys: [
            "authorization",
            "cookie",
            "set-cookie",
            "password",
            "token",
            "access_token",
            "refresh_token",
            "api_key",
            "apikey",
            "secret",
            "signature",
            "sig",
            "key"
        ]
    });

    const LEVEL_PRIORITY = Object.freeze({
        debug: 10,
        info: 20,
        warn: 30,
        error: 40,
        fatal: 50
    });

    function createErrorHandler(options) {
        const config = Object.assign(
            {},
            DEFAULT_CONFIG,
            options || {}
        );

        const history = [];
        const listeners = new Set();

        let enabled = config.enabled !== false;

        function subscribe(callback) {
            if (typeof callback !== "function") {
                throw new TypeError(
                    "Error listener must be a function"
                );
            }

            listeners.add(callback);

            return function unsubscribe() {
                listeners.delete(callback);
            };
        }

        function sanitize(value, depth) {
            const level = depth || 0;

            if (level > 6) {
                return "[Max depth]";
            }

            if (
                value === null ||
                value === undefined ||
                typeof value === "boolean" ||
                typeof value === "number"
            ) {
                return value;
            }

            if (typeof value === "string") {
                return value.length > 2000
                    ? value.slice(0, 2000) + "..."
                    : value;
            }

            if (value instanceof Error) {
                return {
                    name: value.name,
                    message: value.message,
                    stack: config.includeStack
                        ? value.stack || null
                        : undefined
                };
            }

            if (Array.isArray(value)) {
                return value.slice(0, 100).map(
                    function (item) {
                        return sanitize(item, level + 1);
                    }
                );
            }

            if (typeof value === "object") {
                const output = {};

                Object.keys(value).slice(0, 100).forEach(
                    function (key) {
                        const lower = key.toLowerCase();

                        const sensitive =
                            config.sensitiveKeys.some(
                                function (item) {
                                    return lower === item ||
                                        lower.includes(item);
                                }
                            );

                        output[key] = sensitive
                            ? "[REDACTED]"
                            : sanitize(
                                value[key],
                                level + 1
                            );
                    }
                );

                return output;
            }

            return String(value);
        }

        function normalizeError(error, context) {
            const source = error instanceof Error
                ? error
                : new Error(
                    typeof error === "string"
                        ? error
                        : "Unknown error"
                );

            const details = context || {};

            return {
                name: source.name || "Error",
                message: source.message || "Unknown error",
                code: details.code || source.code || null,
                category: normalizeCategory(
                    details.category
                ),
                retryable: determineRetryability(
                    source,
                    details
                ),
                statusCode: normalizeStatusCode(
                    details.statusCode ||
                    source.statusCode
                ),
                context: sanitize(details.context || {}),
                stack: config.includeStack
                    ? source.stack || null
                    : null
            };
        }

        function normalizeCategory(category) {
            const value = String(
                category || CATEGORIES.UNKNOWN
            ).toLowerCase();

            return Object.values(CATEGORIES).includes(value)
                ? value
                : CATEGORIES.UNKNOWN;
        }

        function normalizeLevel(level) {
            const value = String(
                level || LEVELS.ERROR
            ).toLowerCase();

            return Object.values(LEVELS).includes(value)
                ? value
                : LEVELS.ERROR;
        }

        function normalizeStatusCode(value) {
            if (value === null || value === undefined) {
                return null;
            }

            const number = Number(value);

            return Number.isInteger(number) &&
                number >= 100 &&
                number <= 599
                ? number
                : null;
        }

        function determineRetryability(error, context) {
            const details = context || {};

            if (typeof details.retryable === "boolean") {
                return details.retryable;
            }

            if (error && error.name === "AbortError") {
                return false;
            }

            const status = normalizeStatusCode(
                details.statusCode ||
                (error && error.statusCode)
            );

            if (status !== null) {
                return [
                    408,
                    425,
                    429,
                    500,
                    502,
                    503,
                    504
                ].includes(status);
            }

            const code = String(
                error && error.code || ""
            ).toUpperCase();

            return [
                "ETIMEDOUT",
                "ECONNRESET",
                "ECONNREFUSED",
                "ENETUNREACH",
                "EAI_AGAIN",
                "NETWORK_ERROR"
            ].includes(code);
        }

        function shouldLog(level) {
            const minimum = LEVEL_PRIORITY[
                normalizeLevel(config.minLevel)
            ];

            const current = LEVEL_PRIORITY[
                normalizeLevel(level)
            ];

            return current >= minimum;
        }

        function report(error, options) {
            if (!enabled) {
                return null;
            }

            const settings = options || {};
            const level = normalizeLevel(settings.level);

            if (!shouldLog(level)) {
                return null;
            }

            const normalized = normalizeError(
                error,
                settings
            );

            const entry = {
                id: createId(),
                level: level,
                timestamp: config.includeTimestamp
                    ? Date.now()
                    : null,
                category: normalized.category,
                error: normalized,
                source: sanitize(
                    settings.source || null
                ),
                operation: sanitize(
                    settings.operation || null
                ),
                tabId: settings.tabId ?? null
            };

            history.push(entry);

            while (history.length > config.maxHistory) {
                history.shift();
            }

            if (config.logToConsole) {
                writeConsole(entry);
            }

            notify(entry);

            return entry;
        }

        function notify(entry) {
            listeners.forEach(function (listener) {
                try {
                    listener(entry);
                } catch (listenerError) {
                    // Avoid recursive error reporting.
                }
            });
        }

        function writeConsole(entry) {
            if (typeof console === "undefined") {
                return;
            }

            const method = entry.level === LEVELS.DEBUG
                ? "debug"
                : entry.level === LEVELS.INFO
                    ? "info"
                    : entry.level === LEVELS.WARN
                        ? "warn"
                        : "error";

            const logger = console[method] ||
                console.log;

            if (typeof logger !== "function") {
                return;
            }

            try {
                logger.call(
                    console,
                    "[Espium][" +
                        entry.level.toUpperCase() +
                        "][" +
                        entry.category +
                        "]",
                    entry.error.message,
                    {
                        source: entry.source,
                        operation: entry.operation,
                        tabId: entry.tabId,
                        code: entry.error.code,
                        statusCode: entry.error.statusCode
                    }
                );
            } catch (_) {
                // Console logging must never break application logic.
            }
        }

        function debug(message, options) {
            return report(message, Object.assign(
                {},
                options || {},
                { level: LEVELS.DEBUG }
            ));
        }

        function info(message, options) {
            return report(message, Object.assign(
                {},
                options || {},
                { level: LEVELS.INFO }
            ));
        }

        function warn(message, options) {
            return report(message, Object.assign(
                {},
                options || {},
                { level: LEVELS.WARN }
            ));
        }

        function error(message, options) {
            return report(message, Object.assign(
                {},
                options || {},
                { level: LEVELS.ERROR }
            ));
        }

        function fatal(message, options) {
            return report(message, Object.assign(
                {},
                options || {},
                { level: LEVELS.FATAL }
            ));
        }

        function getHistory(filters) {
            const settings = filters || {};

            let result = history.slice();

            if (settings.level) {
                const level = normalizeLevel(
                    settings.level
                );

                result = result.filter(
                    function (entry) {
                        return entry.level === level;
                    }
                );
            }

            if (settings.category) {
                const category = normalizeCategory(
                    settings.category
                );

                result = result.filter(
                    function (entry) {
                        return entry.category === category;
                    }
                );
            }

            if (settings.since) {
                const since = Number(settings.since);

                result = result.filter(
                    function (entry) {
                        return entry.timestamp !== null &&
                            entry.timestamp >= since;
                    }
                );
            }

            const limit = Number(settings.limit);

            if (Number.isInteger(limit) && limit > 0) {
                result = result.slice(-limit);
            }

            return result.map(function (entry) {
                return sanitize(entry);
            });
        }

        function getLatest() {
            if (history.length === 0) {
                return null;
            }

            return sanitize(
                history[history.length - 1]
            );
        }

        function clearHistory() {
            const count = history.length;
            history.length = 0;

            return count;
        }

        function setEnabled(value) {
            enabled = Boolean(value);
            return enabled;
        }

        function isEnabled() {
            return enabled;
        }

        function createId() {
            return "espium-error-" +
                Date.now().toString(36) +
                "-" +
                Math.random().toString(36).slice(2, 9);
        }

        return {
            report: report,
            debug: debug,
            info: info,
            warn: warn,
            error: error,
            fatal: fatal,
            normalizeError: normalizeError,
            subscribe: subscribe,
            getHistory: getHistory,
            getLatest: getLatest,
            clearHistory: clearHistory,
            setEnabled: setEnabled,
            isEnabled: isEnabled,
            LEVELS: LEVELS,
            CATEGORIES: CATEGORIES
        };
    }

    return {
        createErrorHandler: createErrorHandler,
        LEVELS: LEVELS,
        CATEGORIES: CATEGORIES
    };
});
