import { isHostBlocked, normalizeHost, SyncTransaction } from "./matcher.js";

const NATIVE_APP_ID = "privagecko_adblock";
const DEFAULT_STATS_THROTTLE_MS = 250;
const MAX_TOP_DOMAINS = 15;
const MAX_RECONNECT_ATTEMPTS = 5;
const BASE_RECONNECT_DELAY_MS = 150;

const SUBRESOURCE_TYPES = [
  "script",
  "image",
  "sub_frame",
  "xmlhttprequest",
  "beacon",
  "ping",
  "media",
  "object",
  "stylesheet",
  "font",
  "other",
];

function parseLinesIntoSet(text) {
  const result = new Set();
  if (typeof text !== "string" || !text) {
    return result;
  }
  for (const raw of text.split(/\r?\n/)) {
    const domain = raw.trim().toLowerCase();
    if (domain) {
      result.add(domain);
    }
  }
  return result;
}

async function loadGzipText(url, fetchImpl) {
  const response = await fetchImpl(url);
  if (!response || !response.ok || !response.body) {
    throw new Error(`Failed to fetch ${url}: ${response?.status}`);
  }
  const decompressed = response.body.pipeThrough(new DecompressionStream("gzip"));
  return await new Response(decompressed).text();
}

async function loadPlainText(url, fetchImpl) {
  const response = await fetchImpl(url);
  if (!response || !response.ok) {
    throw new Error(`Failed to fetch ${url}: ${response?.status}`);
  }
  return await response.text();
}

export function startExtension(browserApi, options = {}) {
  const fetchImpl = options.fetchImpl || globalThis.fetch.bind(globalThis);
  const statsThrottleMs =
    typeof options.statsThrottleMs === "number"
      ? options.statsThrottleMs
      : DEFAULT_STATS_THROTTLE_MS;

  let enabled = true;
  let blockedSet = new Set();
  let allowedSet = new Set();
  let filtersReady = false;
  let hasSyncedOverride = false;

  let blockedCount = 0;
  const domainCounts = new Map();
  let statsTimer = null;

  let nativePort = null;
  let reconnectTimer = null;
  let reconnectAttempts = 0;
  let disposed = false;

  const syncTx = new SyncTransaction();

  function postToNative(payload) {
    if (!nativePort || disposed) {
      return;
    }
    try {
      nativePort.postMessage(payload);
    } catch (_err) {
      // Ignore transient native messaging send failure; port disconnect handles cleanup.
    }
  }

  function buildTopDomains() {
    return [...domainCounts.entries()]
      .sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]))
      .slice(0, MAX_TOP_DOMAINS)
      .map(([domain, count]) => ({ domain, count }));
  }

  function publishStats() {
    postToNative({
      type: "stats",
      blockedCount,
      topDomains: buildTopDomains(),
    });
  }

  function clearStatsTimer() {
    if (statsTimer !== null) {
      clearTimeout(statsTimer);
      statsTimer = null;
    }
  }

  function scheduleStatsPublish() {
    if (statsTimer !== null || disposed) {
      return;
    }
    statsTimer = setTimeout(() => {
      statsTimer = null;
      publishStats();
    }, statsThrottleMs);
  }

  function resetStats() {
    clearStatsTimer();
    blockedCount = 0;
    domainCounts.clear();
    publishStats();
  }

  function handleNativeMessage(message) {
    if (!message || typeof message !== "object") {
      return;
    }
    reconnectAttempts = 0;

    switch (message.type) {
      case "set_enabled":
        enabled = Boolean(message.enabled);
        break;
      case "reset_stats":
        resetStats();
        break;
      case "filter_sync_start":
        syncTx.begin(message.totalChunks);
        break;
      case "filter_sync_chunk":
        syncTx.addChunk(message.index, message.blocked, message.allowed);
        break;
      case "filter_sync_commit": {
        const committed = syncTx.commit(message.totalChunks);
        if (committed) {
          blockedSet = committed.blockedSet;
          allowedSet = committed.allowedSet;
          hasSyncedOverride = true;
        }
        break;
      }
      default:
        break;
    }
  }

  function scheduleReconnect() {
    if (disposed || reconnectTimer !== null || reconnectAttempts >= MAX_RECONNECT_ATTEMPTS) {
      return;
    }
    const delay = BASE_RECONNECT_DELAY_MS * Math.pow(2, reconnectAttempts);
    reconnectAttempts += 1;
    reconnectTimer = setTimeout(() => {
      reconnectTimer = null;
      connectNativePort();
    }, delay);
  }

  function connectNativePort() {
    if (disposed || !browserApi?.runtime?.connectNative) {
      return;
    }
    try {
      const port = browserApi.runtime.connectNative(NATIVE_APP_ID);
      nativePort = port;
      port.onMessage.addListener(handleNativeMessage);
      port.onDisconnect.addListener(() => {
        if (nativePort === port) {
          nativePort = null;
        }
        // Abort any incomplete sync so partial chunks cannot leak into next connection.
        syncTx.begin(-1);
        scheduleReconnect();
      });
    } catch (_err) {
      nativePort = null;
      scheduleReconnect();
    }
  }

  function evaluateRequest(details) {
    if (!enabled || !details || typeof details.url !== "string") {
      return {};
    }
    if (details.type === "main_frame") {
      return {};
    }
    if (!isHostBlocked(details.url, blockedSet, allowedSet)) {
      return {};
    }
    const host = normalizeHost(details.url);
    blockedCount += 1;
    if (host) {
      domainCounts.set(host, (domainCounts.get(host) || 0) + 1);
    }
    scheduleStatsPublish();
    return { cancel: true };
  }

  async function loadBundledFilterListText() {
    const filtersGzipUrl = browserApi.runtime.getURL("filters.txt.gz");
    try {
      return await loadGzipText(filtersGzipUrl, fetchImpl);
    } catch (_err) {
      // AGP MergedAssetWriter strips the .gz suffix inside packaged APKs, emitting plain-text filters.txt.
      const filtersPlainUrl = browserApi.runtime.getURL("filters.txt");
      return await loadPlainText(filtersPlainUrl, fetchImpl);
    }
  }

  async function loadBundledFilters() {
    try {
      const allowlistUrl = browserApi.runtime.getURL("allowlist.txt");
      const [filtersText, allowlistText] = await Promise.all([
        loadBundledFilterListText(),
        loadPlainText(allowlistUrl, fetchImpl),
      ]);
      if (!hasSyncedOverride) {
        blockedSet = parseLinesIntoSet(filtersText);
        allowedSet = parseLinesIntoSet(allowlistText);
      }
    } catch (_err) {
      // Fail gracefully without crashing background script; online sync can still populate filters.
    } finally {
      filtersReady = true;
    }
  }

  connectNativePort();

  const readyPromise = loadBundledFilters();

  browserApi.webRequest.onBeforeRequest.addListener(
    (details) => {
      if (!filtersReady && !hasSyncedOverride) {
        return readyPromise.then(() => evaluateRequest(details));
      }
      return evaluateRequest(details);
    },
    {
      urls: ["<all_urls>"],
      types: SUBRESOURCE_TYPES,
    },
    ["blocking"]
  );

  return {
    readyPromise,
    dispose() {
      disposed = true;
      clearStatsTimer();
      if (reconnectTimer !== null) {
        clearTimeout(reconnectTimer);
        reconnectTimer = null;
      }
      nativePort = null;
    },
  };
}

if (typeof globalThis.browser !== "undefined") {
  startExtension(globalThis.browser);
}
