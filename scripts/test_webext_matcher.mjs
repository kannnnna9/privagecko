import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs/promises";
import path from "node:path";
import { fileURLToPath } from "node:url";

import {
  normalizeHost,
  isHostBlocked,
  SyncTransaction,
} from "../app/src/main/assets/adblock_ext/matcher.js";
import { startExtension } from "../app/src/main/assets/adblock_ext/background.js";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const EXT_DIR = path.resolve(__dirname, "../app/src/main/assets/adblock_ext");

test("normalizes uppercase, trailing dot, port, and respects allowlist", () => {
  const blocked = new Set(["doubleclick.net", "ads.example"]);
  const allowed = new Set(["ok.ads.example"]);

  assert.equal(
    isHostBlocked("https://ADS.DOUBLECLICK.NET.:443/x.js", blocked, allowed),
    true
  );
  assert.equal(
    isHostBlocked("https://cdn.ok.ads.example/a.js", blocked, allowed),
    false
  );
  assert.equal(
    isHostBlocked("https://sub.ads.example/banner.js", blocked, allowed),
    true
  );
  assert.equal(
    isHostBlocked("https://notdoubleclick.net/app.js", blocked, allowed),
    false
  );

  const allowParentBlocked = new Set(["sub.ads.example"]);
  const allowParent = new Set(["ads.example"]);
  assert.equal(
    isHostBlocked("https://sub.ads.example/banner.js", allowParentBlocked, allowParent),
    false
  );
});

test("normalizeHost matches Kotlin DomainMatcher and FilterListParser rules", () => {
  assert.equal(
    normalizeHost("https://user:pass@ADS.Example.COM.:8443/path?q=hello#frag"),
    "ads.example.com"
  );
  assert.equal(
    normalizeHost("sub.ads.example.com:8080/track?a=1"),
    "sub.ads.example.com"
  );
  assert.equal(
    normalizeHost("//sub.ads.example.com/pixel.gif"),
    "sub.ads.example.com"
  );
  assert.equal(
    normalizeHost("wss://WS.Tracker.Example.:443/socket"),
    "ws.tracker.example"
  );
  assert.equal(
    normalizeHost("ads.example.com?next=https://safe.example.com"),
    "ads.example.com"
  );
  assert.equal(
    normalizeHost("https://evil.com#@tracker.example/"),
    "evil.com"
  );
  assert.equal(normalizeHost("ftp://ads.example.com/file.zip"), null);
  assert.equal(normalizeHost("123.example.com"), "123.example.com");

  const maxLabel = "a".repeat(63);
  assert.equal(normalizeHost(`${maxLabel}.com`), `${maxLabel}.com`);
  const maxTotal = `${"a".repeat(63)}.${"b".repeat(63)}.${"c".repeat(63)}.${"d".repeat(57)}.com`;
  assert.equal(maxTotal.length, 253);
  assert.equal(normalizeHost(maxTotal), maxTotal);

  const rejected = [
    "",
    "   ",
    null,
    undefined,
    "localhost",
    "bad host.com",
    "*.wildcard.com",
    "-leading.example.com",
    "trailing-.example.com",
    "double..dot.com",
    "trailing.double.dot.com..",
    ".leading.dot.com",
    "under_score.example.com",
    "example.com:",
    "example.com:abc",
    "example.com:80:443",
    "192.168.1.1",
    "http://192.168.1.1:8080/login",
    "103.179.189.35:443",
    `${"a".repeat(64)}.com`,
    `${"a".repeat(63)}.${"b".repeat(63)}.${"c".repeat(63)}.${"d".repeat(58)}.com`,
    "https://",
    "https:///path",
    "https://user:pass@/path",
    "javascript:alert(1)",
    "about:blank",
    "data:text/html,hi",
    "blob:https://example.com/123",
    "mailto:user@ads.example.com",
    "file:///etc/passwd",
  ];

  for (const input of rejected) {
    assert.equal(normalizeHost(input), null, `Expected null for ${String(input)}`);
  }
});

test("SyncTransaction commits atomically only when all chunks arrive", () => {
  let activeBlocked = new Set(["existing.ad.example"]);
  let activeAllowed = new Set(["existing.allow.example"]);

  const tx = new SyncTransaction();

  // Commit without begin returns null
  assert.equal(tx.commit(), null);

  // Incomplete sync missing chunk 1 returns null and does not touch active sets
  tx.begin(3);
  tx.addChunk(0, ["chunk0.example"], ["allow0.example"]);
  tx.addChunk(2, ["chunk2.example"], []);
  assert.equal(tx.commit(), null);
  assert.deepEqual([...activeBlocked], ["existing.ad.example"]);
  assert.deepEqual([...activeAllowed], ["existing.allow.example"]);

  // Duplicate chunk index cannot satisfy totalChunks
  tx.begin(2);
  tx.addChunk(0, ["a.example"], []);
  tx.addChunk(0, ["b.example"], []);
  assert.equal(tx.commit(), null);

  // Out-of-range chunk index invalidates transaction
  tx.begin(2);
  tx.addChunk(0, ["a.example"], []);
  tx.addChunk(2, ["out-of-range.example"], []);
  assert.equal(tx.commit(), null);

  // Mismatched expectedTotalChunks on commit returns null
  tx.begin(1);
  tx.addChunk(0, ["a.example"], []);
  assert.equal(tx.commit(2), null);

  // Complete sync commits atomically even if chunks arrive out of index order
  tx.begin(2);
  tx.addChunk(1, ["two.example", "three.example"], ["allow2.example"]);
  tx.addChunk(0, "one.example\n", "allow1.example");
  const committed = tx.commit(2);
  assert.ok(committed !== null);
  activeBlocked = committed.blockedSet;
  activeAllowed = committed.allowedSet;

  assert.deepEqual([...activeBlocked], ["two.example", "three.example", "one.example"]);
  assert.deepEqual([...activeAllowed], ["allow2.example", "allow1.example"]);

  // Second commit without begin returns null
  assert.equal(tx.commit(), null);

  // Zero-chunk sync succeeds cleanly when explicitly begun with 0
  tx.begin(0);
  const emptyCommit = tx.commit();
  assert.ok(emptyCommit !== null);
  assert.equal(emptyCommit.blockedSet.size, 0);
  assert.equal(emptyCommit.allowedSet.size, 0);
});

test("background engine loads bundled filters, excludes main_frame, and handles native messages", async () => {
  const portListeners = [];
  const disconnectListeners = [];
  const postedMessages = [];
  let requestListener = null;
  let requestFilter = null;
  let requestExtra = null;

  const mockBrowser = {
    runtime: {
      getURL: (relPath) => `mock://${relPath}`,
      connectNative: (appId) => {
        assert.equal(appId, "privagecko_adblock");
        return {
          onMessage: { addListener: (fn) => portListeners.push(fn) },
          onDisconnect: { addListener: (fn) => disconnectListeners.push(fn) },
          postMessage: (msg) => postedMessages.push(msg),
        };
      },
    },
    webRequest: {
      onBeforeRequest: {
        addListener: (fn, filter, extra) => {
          requestListener = fn;
          requestFilter = filter;
          requestExtra = extra;
        },
      },
    },
  };

  const mockFetch = async (url) => {
    const fileName = url.replace("mock://", "");
    const data = await fs.readFile(path.join(EXT_DIR, fileName));
    return new Response(data, { status: 200 });
  };

  const engine = startExtension(mockBrowser, { fetchImpl: mockFetch, statsThrottleMs: 15 });
  await engine.readyPromise;

  assert.ok(requestListener !== null);
  assert.deepEqual(requestExtra, ["blocking"]);
  assert.equal(requestFilter.types.includes("main_frame"), false);
  assert.deepEqual(requestFilter.types, [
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
  ]);

  // Verify main_frame is never blocked even if passed directly
  assert.deepEqual(
    requestListener({ url: "https://0.avmarket.rs/", type: "main_frame" }),
    {}
  );

  // Verify bundled filters loaded (known allowlist entry & known tracker)
  assert.deepEqual(
    requestListener({ url: "https://ad.10010.com/ok.js", type: "script" }),
    {}
  );
  assert.deepEqual(
    requestListener({ url: "https://0.avmarket.rs/ad.js", type: "script" }),
    { cancel: true }
  );

  // Wait for throttled stats message
  await new Promise((r) => setTimeout(r, 35));
  assert.equal(postedMessages.length, 1);
  assert.equal(postedMessages[0].type, "stats");
  assert.equal(postedMessages[0].blockedCount, 1);
  assert.deepEqual(postedMessages[0].topDomains, [
    { domain: "0.avmarket.rs", count: 1 },
  ]);

  // Toggle disabled
  portListeners[0]({ type: "set_enabled", enabled: false });
  assert.deepEqual(
    requestListener({ url: "https://0.avmarket.rs/ad.js", type: "script" }),
    {}
  );

  // Reset stats
  portListeners[0]({ type: "reset_stats" });
  const lastAfterReset = postedMessages[postedMessages.length - 1];
  assert.equal(lastAfterReset.blockedCount, 0);
  assert.deepEqual(lastAfterReset.topDomains, []);

  // Re-enable and send incomplete sync -> active filters preserved
  portListeners[0]({ type: "set_enabled", enabled: true });
  portListeners[0]({ type: "filter_sync_start", totalChunks: 2 });
  portListeners[0]({
    type: "filter_sync_chunk",
    index: 0,
    blocked: ["newonly.example"],
    allowed: [],
  });
  portListeners[0]({ type: "filter_sync_commit", totalChunks: 2 });
  assert.deepEqual(
    requestListener({ url: "https://0.avmarket.rs/ad.js", type: "script" }),
    { cancel: true }
  );
  assert.deepEqual(
    requestListener({ url: "https://newonly.example/ad.js", type: "script" }),
    {}
  );

  // Complete sync with 20 domains verifies top-15 desc sort & throttle batching
  const twentyDomains = Array.from({ length: 20 }, (_, i) => `top-${i}.ads.example`);
  portListeners[0]({ type: "filter_sync_start", totalChunks: 1 });
  portListeners[0]({
    type: "filter_sync_chunk",
    index: 0,
    blocked: twentyDomains,
    allowed: [],
  });
  portListeners[0]({ type: "filter_sync_commit", totalChunks: 1 });
  assert.deepEqual(
    requestListener({ url: "https://0.avmarket.rs/ad.js", type: "script" }),
    {}
  );

  portListeners[0]({ type: "reset_stats" });
  const beforeBurstCount = postedMessages.length;
  for (let i = 0; i < 20; i += 1) {
    const hits = i + 1;
    for (let h = 0; h < hits; h += 1) {
      assert.deepEqual(
        requestListener({ url: `https://${twentyDomains[i]}/ad.js`, type: "script" }),
        { cancel: true }
      );
    }
  }
  await new Promise((r) => setTimeout(r, 35));
  assert.equal(postedMessages.length - beforeBurstCount, 1);
  const burstStats = postedMessages[postedMessages.length - 1];
  assert.equal(burstStats.blockedCount, 210);
  assert.equal(burstStats.topDomains.length, 15);
  assert.deepEqual(burstStats.topDomains[0], { domain: "top-19.ads.example", count: 20 });
  assert.deepEqual(burstStats.topDomains[14], { domain: "top-5.ads.example", count: 6 });

  // Mid-sync disconnect discards partial chunks and preserves active filters
  portListeners[0]({ type: "filter_sync_start", totalChunks: 1 });
  portListeners[0]({
    type: "filter_sync_chunk",
    index: 0,
    blocked: ["partial-only.example"],
    allowed: [],
  });
  disconnectListeners[0]();
  // Even a stray commit after disconnect cannot apply the aborted transaction
  portListeners[0]({ type: "filter_sync_commit", totalChunks: 1 });
  assert.deepEqual(
    requestListener({ url: "https://top-19.ads.example/ad.js", type: "script" }),
    { cancel: true }
  );
  assert.deepEqual(
    requestListener({ url: "https://partial-only.example/ad.js", type: "script" }),
    {}
  );

  engine.dispose();
});

function createMockBrowserHarness() {
  const portListeners = [];
  const disconnectListeners = [];
  const postedMessages = [];
  let requestListener = null;

  const browser = {
    runtime: {
      getURL: (relPath) => `mock://${relPath}`,
      connectNative: (appId) => {
        assert.equal(appId, "privagecko_adblock");
        return {
          onMessage: { addListener: (fn) => portListeners.push(fn) },
          onDisconnect: { addListener: (fn) => disconnectListeners.push(fn) },
          postMessage: (msg) => postedMessages.push(msg),
        };
      },
    },
    webRequest: {
      onBeforeRequest: {
        addListener: (fn) => {
          requestListener = fn;
        },
      },
    },
  };

  return {
    browser,
    portListeners,
    disconnectListeners,
    postedMessages,
    getRequestListener: () => requestListener,
  };
}

test("background engine falls back to plain-text filters.txt when filters.txt.gz returns 404", async () => {
  const harness = createMockBrowserHarness();
  const requestedUrls = [];

  const mockFetch = async (url) => {
    requestedUrls.push(url);
    if (url === "mock://filters.txt.gz") {
      return new Response("Not Found", { status: 404 });
    }
    if (url === "mock://filters.txt") {
      return new Response("ads.tracker.example\ntracker.bad.id\n\n", { status: 200 });
    }
    if (url === "mock://allowlist.txt") {
      return new Response("safe.ads.tracker.example\n", { status: 200 });
    }
    return new Response("Not Found", { status: 404 });
  };

  const engine = startExtension(harness.browser, { fetchImpl: mockFetch, statsThrottleMs: 15 });
  await engine.readyPromise;

  const requestListener = harness.getRequestListener();
  assert.ok(requestListener !== null);
  assert.deepEqual(requestedUrls.slice(0, 2), ["mock://filters.txt.gz", "mock://allowlist.txt"]);
  assert.equal(requestedUrls.includes("mock://filters.txt"), true);

  assert.deepEqual(
    requestListener({ url: "https://ads.tracker.example/pixel.js", type: "script" }),
    { cancel: true }
  );
  assert.deepEqual(
    requestListener({ url: "https://sub.tracker.bad.id/banner.png", type: "image" }),
    { cancel: true }
  );
  assert.deepEqual(
    requestListener({ url: "https://safe.ads.tracker.example/ok.js", type: "script" }),
    {}
  );
  assert.deepEqual(
    requestListener({ url: "https://ads.tracker.example/", type: "main_frame" }),
    {}
  );
  assert.deepEqual(
    requestListener({ url: "https://clean.example/app.js", type: "script" }),
    {}
  );

  engine.dispose();
});

test("background engine falls back to plain-text filters.txt when filters.txt.gz fetch throws", async () => {
  const harness = createMockBrowserHarness();

  const mockFetch = async (url) => {
    if (url === "mock://filters.txt.gz") {
      throw new TypeError("NetworkError when attempting to fetch resource.");
    }
    if (url === "mock://filters.txt") {
      return new Response("telemetry.bad.example\n", { status: 200 });
    }
    if (url === "mock://allowlist.txt") {
      return new Response("", { status: 200 });
    }
    return new Response("Not Found", { status: 404 });
  };

  const engine = startExtension(harness.browser, { fetchImpl: mockFetch, statsThrottleMs: 15 });
  await engine.readyPromise;

  const requestListener = harness.getRequestListener();
  assert.deepEqual(
    requestListener({ url: "https://telemetry.bad.example/ping", type: "beacon" }),
    { cancel: true }
  );

  engine.dispose();
});

test("plain-text filters.txt fallback does not overwrite already-committed native sync override", async () => {
  const harness = createMockBrowserHarness();
  let markPlainFiltersRequested;
  const plainFiltersRequestedPromise = new Promise((resolve) => {
    markPlainFiltersRequested = resolve;
  });
  let resolvePlainFilters;
  const plainFiltersPromise = new Promise((resolve) => {
    resolvePlainFilters = resolve;
  });

  const mockFetch = async (url) => {
    if (url === "mock://filters.txt.gz") {
      return new Response("Not Found", { status: 404 });
    }
    if (url === "mock://filters.txt") {
      markPlainFiltersRequested();
      return plainFiltersPromise;
    }
    if (url === "mock://allowlist.txt") {
      return new Response("synced-override.example\n", { status: 200 });
    }
    return new Response("Not Found", { status: 404 });
  };

  const engine = startExtension(harness.browser, { fetchImpl: mockFetch, statsThrottleMs: 15 });

  harness.portListeners[0]({ type: "filter_sync_start", totalChunks: 1 });
  harness.portListeners[0]({
    type: "filter_sync_chunk",
    index: 0,
    blocked: ["synced-override.example"],
    allowed: [],
  });
  harness.portListeners[0]({ type: "filter_sync_commit", totalChunks: 1 });

  await plainFiltersRequestedPromise;
  resolvePlainFilters(new Response("stale-bundled.example\n", { status: 200 }));
  await engine.readyPromise;

  const requestListener = harness.getRequestListener();
  assert.deepEqual(
    requestListener({ url: "https://synced-override.example/ad.js", type: "script" }),
    { cancel: true }
  );
  assert.deepEqual(
    requestListener({ url: "https://stale-bundled.example/ad.js", type: "script" }),
    {}
  );

  engine.dispose();
});
