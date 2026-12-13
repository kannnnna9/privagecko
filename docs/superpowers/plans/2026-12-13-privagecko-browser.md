# PrivaGecko Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build and release **PrivaGecko** (`id.privagecko.browser`), a launcher-only single-tab ephemeral privacy Android browser powered by Mozilla GeckoView (`arm64-v8a`) with Hybrid AdBlock (~203K bundled AdGuard DNS Filter + ABPindo domains + online filter updater), external downloader handoff (e.g. 1DM+), and a verified signed release APK published to a public GitHub Release.

**Architecture:** Clean Kotlin Android app (`View XML + Material 3`, no Compose overhead) hosted at `/home/antigravity/privagecko`. Privacy engine runs on Mozilla GeckoView `153.0.20260810162159` (`arm64-v8a`) with mandatory `usePrivateMode(true)`, `AntiTracking.STRICT`, Total Cookie Protection (`ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS`), `SafeBrowsing.DEFAULT`, and `FLAG_SECURE`. Custom ~203K-domain AdBlock runs inside a bundled Manifest V2 built-in GeckoView WebExtension (`assets/adblock_ext/`) via `webRequest.onBeforeRequest` (`blocking`), loading bundled gzipped filters at startup via `DecompressionStream('gzip')` and accepting online-updated filter replacements from Kotlin over chunked Native Messaging (`<= 200_000` UTF-8 bytes per message to stay safely below Android Binder's ~1 MB IPC limit).

**Tech Stack:** Gradle Wrapper `8.14.9`, AGP `8.13.2`, Kotlin `2.3.21`, OpenJDK 21, `compileSdk = 36`, `targetSdk = 35`, `minSdk = 26`, `org.mozilla.geckoview:geckoview-arm64-v8a:153.0.20260810162159`, `androidx.core:core-ktx:1.18.0`, `androidx.appcompat:appcompat:1.7.1`, `com.google.android.material:material:1.13.0`, `androidx.activity:activity-ktx:1.12.4`, `androidx.constraintlayout:constraintlayout:2.2.2`, `androidx.lifecycle:lifecycle-runtime-ktx:2.10.0`, `org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2`, `junit:junit:4.13.2`, `org.json:json:20251224` (`testImplementation`), Python 3.12 (build-time filter compiler), Node.js 22 (`node --test` for WebExtension JS unit tests), `gh` CLI + `create_github_repository`.

**Spec:** `/home/antigravity/docs/superpowers/specs/2026-12-13-privagecko-browser-design.md`

---

## Global Constraints

- Project git repository root is `/home/antigravity/privagecko` (never run `git init` in `/home/antigravity`).
- Target ABI is strictly `arm64-v8a` (verified against the user's Snapdragon 8s Gen 3 device screenshot showing `Supported ABIs: arm64-v8a`).
- Package & app identity: app name `PrivaGecko`, `applicationId = "id.privagecko.browser"`, `minSdk = 26`, `targetSdk = 35`, `compileSdk = 36`.
- Gradle repositories MUST prioritize `google()`, Google Maven Central mirror `https://maven-central.storage-download.googleapis.com/maven2/`, `https://plugins.gradle.org/m2/`, and `https://maven.mozilla.org/maven2/` (never rely on `repo1.maven.org`, which returns HTTP 429 in this VM).
- `AndroidManifest.xml` declares ONLY `INTERNET` and `ACCESS_NETWORK_STATE`; zero sensitive permissions (`CAMERA`, `RECORD_AUDIO`, `ACCESS_FINE_LOCATION`, `POST_NOTIFICATIONS`); launcher-only (`ACTION_MAIN` + `CATEGORY_LAUNCHER`, NO `ACTION_VIEW` for `http`/`https`).
- Every `GeckoSession` uses `usePrivateMode(true)` and `useTrackingProtection(true)`. `MainActivity` sets `WindowManager.LayoutParams.FLAG_SECURE`.
- Built-in WebExtension MUST declare `"incognito": "spanning"` in `manifest.json` and ensure `setAllowedInPrivateBrowsing(ext, true)` is active so `webRequest` intercepts private-mode sessions.
- AdBlock toggle (`🛡️ On/Off`) toggles ONLY the custom WebExtension domain filter (AdGuard + ABPindo) and reloads the active page if one is loaded; GeckoView ETP (`AntiTracking.STRICT`, `ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS`, `SafeBrowsing.DEFAULT`) stays always enabled.
- `onBeforeRequest` intercepts sub-resources only (`script`, `image`, `sub_frame`, `xmlhttprequest`, `beacon`, `ping`, `media`, `object`, `stylesheet`, `font`, `other`) — never silently blocking `main_frame`.
- Zero persistence of visited URLs, search queries, or blocked-domain logs; `filesDir/adblock/` stores ONLY the online-updated filter archive + metadata (`updatedAtIso`, `domainCount`, `allowCount`, `sourceLabel`) and is NEVER cleared by Reset or `ClearFlags.ALL`.
- Native Messaging payloads between Kotlin and WebExtension MUST be chunked to `<= 200_000` UTF-8 bytes per `JSONObject` message (Android Binder IPC ~1 MB ceiling).
- `ContentDelegate.onExternalResponse` MUST always close `response.body` (`response.body?.close()`), never save downloaded files locally, and show a confirmation dialog -> `Intent.createChooser` (`ACTION_VIEW`) for external downloaders like 1DM+.
- `PermissionDelegate` auto-denies all hardware/tracking site permissions (camera, microphone, geolocation, notifications, persistent storage).
- No `VpnService`, no anti-detect / device-ID / fingerprint spoofing, no telemetry.
- All user-visible copy is in natural Indonesian matching the design (`"Sesi Privat Aktif"`, `"1 tab • Tidak menyimpan riwayat"`, `"Cari via DuckDuckGo / URL..."`, `"Sesi, cookie & histori terhapus"`, `"Perbarui Filter"`, `"Buka di Pengunduh Eksternal"`).
- Release signing keystore MUST live outside the repository (`/home/antigravity/.android/privagecko-release.jks`), with `*.jks`, `*.keystore`, `keystore.properties`, and `*.apk` excluded in `.gitignore` so secrets and build artifacts are never pushed to the public GitHub repo.

---

## Review Focus

1. **Hostname normalization & allowlist precedence** — URLs with uppercase, explicit ports, trailing dots, or subdomains under a blocked parent where an exception rule (`@@||...^`) matches (`ADS.DOUBLECLICK.NET.:443` blocked; `ok.ads.example` allowed when `ads.example` is blocked and `@@||ok.ads.example^` exists) -> pinned in Task 2 (`DomainMatcherTest`) and Task 4 (`scripts/test_webext_matcher.mjs`).
2. **Corrupted, HTML, or empty online filter update** — a captive portal or HTTP 503 returning HTML or fewer than 1,000 valid domains during `Perbarui Filter` must fail gracefully without overwriting or deleting existing stored filters -> pinned in Task 3 (`FilterUpdaterTest`).
3. **Unsafe `intent://` fallback & missing external downloader app** — `intent://` carrying `browser_fallback_url=javascript:alert(1)` or `file:///...` must be blocked (only `http`/`https` fallbacks allowed), and `onExternalResponse` when no downloader app exists must still close `response.body` and recover gracefully -> pinned in Task 5 (`NavigationPolicyTest`, `DownloadHandoffTest`).
4. **Large ~203K-domain sync chunking & mid-sync disconnect** — chunking ~203K domains must keep every JSON message `<= 200_000` UTF-8 bytes and reassemble identically; an incomplete sync missing `filter_sync_commit` must NOT replace or empty the active filter set -> pinned in Task 4 (`AdBlockProtocolTest`, `scripts/test_webext_matcher.mjs`).
5. **Address-bar dangerous schemes & IP/Unicode queries** — entering `javascript:alert(1)`, `file:///etc/passwd`, or `data:text/html,...` in the address bar must route as a safe DuckDuckGo search rather than executing/loading the scheme, while `192.168.1.1:8080` and `contoh.id/a?b=1` resolve directly -> pinned in Task 5 (`UrlResolverTest`).

---

## File Structure

- `/home/antigravity/privagecko/.gitignore`: Excludes Gradle build outputs, `.gradle`, local keystores (`*.jks`, `*.keystore`, `keystore.properties`), IDE files, and `*.apk`.
- `/home/antigravity/privagecko/settings.gradle.kts`: Configures plugin/dependency repositories (`google()`, Google Maven Central mirror, Gradle Plugin Portal, Mozilla Maven) and includes `:app`.
- `/home/antigravity/privagecko/build.gradle.kts`: Root Gradle plugin declarations (`com.android.application`, `org.jetbrains.kotlin.android`).
- `/home/antigravity/privagecko/gradle.properties`: JVM heap, AndroidX, non-transitive R classes, Kotlin style flags.
- `/home/antigravity/privagecko/gradlew`, `gradle/wrapper/*`: Gradle `8.14.9` wrapper scripts & properties.
- `/home/antigravity/privagecko/README.md`, `THIRD_PARTY_LICENSES.md`: Indonesian usage/build notes and AdGuard DNS Filter + ABPindo license attribution.
- `/home/antigravity/privagecko/docs/superpowers/specs/2026-12-13-privagecko-browser-design.md`, `docs/superpowers/plans/2026-12-13-privagecko-browser.md`: Committed design spec & implementation plan inside repo.
- `/home/antigravity/privagecko/scripts/__init__.py`, `scripts/build_filters.py`, `scripts/test_build_filters.py`: Downloads, parses, deduplicates, and compresses AdGuard DNS Filter + ABPindo into bundled WebExtension assets.
- `/home/antigravity/privagecko/scripts/test_webext_matcher.mjs`: Node.js unit test suite for WebExtension domain matching and chunked sync reassembly.
- `/home/antigravity/privagecko/app/build.gradle.kts`: Android `:app` module config (`id.privagecko.browser`, `arm64-v8a` ABI filter, GeckoView 153, Material 3, release signing).
- `/home/antigravity/privagecko/app/src/main/AndroidManifest.xml`: Minimal permissions (`INTERNET`, `ACCESS_NETWORK_STATE`), launcher-only `MainActivity`, `SessionCleanupService`.
- `/home/antigravity/privagecko/app/src/main/assets/adblock_ext/*`: MV2 built-in WebExtension (`manifest.json`, `background.html`, `matcher.js`, `background.js`, `filters.txt.gz`, `allowlist.txt`, `filter_meta.json`).
- `app/src/main/java/id/privagecko/browser/adblock/`:
  - `FilterListParser.kt`: Parses `||domain^` and `@@||domain^` rules and normalizes hostnames.
  - `DomainMatcher.kt`: Matches exact hostnames and parent domains against block/allow sets.
  - `FilterMetadata.kt`: Serializable metadata for active filter source, counts, and update timestamp.
  - `FilterStore.kt`: Atomic read/write of `domains.txt.gz`, `allowlist.txt`, and `metadata.json` under `filesDir/adblock/`.
  - `FilterUpdater.kt`: Online downloader + parser + validator (`minValidDomains >= 1000`) for AdGuard DNS Filter & ABPindo.
  - `AdBlockProtocol.kt`: Builds toggle/chunked filter sync JSON messages (`<= 200_000` UTF-8 bytes) and parses stats JSON.
  - `AdBlockStatsTracker.kt`: In-memory-only blocked request counter & top blocked domains snapshot.
  - `AdBlockExtensionBridge.kt`: Installs built-in GeckoView WebExtension, enables private browsing, streams chunks via `WebExtension.Port`.
- `app/src/main/java/id/privagecko/browser/navigation/`:
  - `UrlResolver.kt`: Converts user input into safe `http(s)` URLs or DuckDuckGo queries and extracts display hosts.
  - `NavigationPolicy.kt`: Evaluates URIs in `onLoadRequest` (blocks `intent://` auto-launch, validates `http`/`https` fallbacks, flags `tel:`/`mailto:` for confirmation).
  - `DownloadHandoff.kt`: Extracts filename/MIME metadata from `WebResponse` for external downloader chooser handoff.
- `app/src/main/java/id/privagecko/browser/session/`:
  - `BrowserUiState.kt`: Immutable UI state, `ScreenMode` (`HOME`, `BROWSING`), and `BackOutcome`.
  - `BrowserController.kt`: Pure Kotlin state machine for navigation, AdBlock toggles, panel visibility, and session resets.
  - `GeckoRuntimeProvider.kt`: Process-wide `GeckoRuntime` singleton (`AntiTracking.STRICT`, Total Cookie Protection, `SafeBrowsing.DEFAULT`) and `clearData(ClearFlags.ALL)` helper.
  - `SessionCleanupService.kt`: Lightweight service whose `onTaskRemoved` wipes `ClearFlags.ALL` when swiped from Recent Apps.
- `app/src/main/java/id/privagecko/browser/ui/`:
  - `PrivaGeckoApp.kt`: Cold-start `ClearFlags.ALL` wipe on process boot.
  - `BlockedDomainsAdapter.kt`: RecyclerView adapter for in-memory top blocked domains in Panel AdBlock.
  - `MainActivity.kt`: Wires `FLAG_SECURE`, `GeckoView`, single-tab `GeckoSession` (`usePrivateMode(true)`), delegates, external downloader dialog, and Material 3 views.
- `app/src/main/res/`: XML layouts (`activity_main.xml`, `view_home.xml`, `view_adblock_panel.xml`, `item_blocked_domain.xml`), light/night colors & Material 3 themes, Indonesian `strings.xml`, vector icons & adaptive launcher icon.
- `app/src/test/java/id/privagecko/browser/`: JVM unit tests (`FilterListParserTest`, `DomainMatcherTest`, `FilterStoreTest`, `FilterUpdaterTest`, `AdBlockProtocolTest`, `UrlResolverTest`, `NavigationPolicyTest`, `DownloadHandoffTest`, `BrowserControllerTest`).

---

### Task 1: Project Scaffold, Gradle Toolchain & Built-In Filter Compiler

**Files:**
- Create: `/home/antigravity/privagecko/.gitignore`
- Create: `/home/antigravity/privagecko/settings.gradle.kts`
- Create: `/home/antigravity/privagecko/build.gradle.kts`
- Create: `/home/antigravity/privagecko/gradle.properties`
- Create: `/home/antigravity/privagecko/gradlew` & `gradle/wrapper/*`
- Create: `/home/antigravity/privagecko/app/build.gradle.kts`
- Create: `/home/antigravity/privagecko/app/src/main/AndroidManifest.xml` (placeholder launcher shell; refined in Task 6)
- Create: `/home/antigravity/privagecko/scripts/__init__.py`
- Create: `/home/antigravity/privagecko/scripts/build_filters.py`
- Create: `/home/antigravity/privagecko/scripts/test_build_filters.py`
- Create: `/home/antigravity/privagecko/app/src/main/assets/adblock_ext/filters.txt.gz`
- Create: `/home/antigravity/privagecko/app/src/main/assets/adblock_ext/allowlist.txt`
- Create: `/home/antigravity/privagecko/app/src/main/assets/adblock_ext/filter_meta.json`
- Create: `/home/antigravity/privagecko/THIRD_PARTY_LICENSES.md`
- Create: `/home/antigravity/privagecko/README.md`
- Copy: `docs/superpowers/specs/2026-12-13-privagecko-browser-design.md` and `docs/superpowers/plans/2026-12-13-privagecko-browser.md` into `/home/antigravity/privagecko/docs/...`

**Interfaces:**
- Produces:
  - Buildable Gradle module `:app` with `applicationId = "id.privagecko.browser"`, `minSdk = 26`, `targetSdk = 35`, `compileSdk = 36`, `abiFilters += "arm64-v8a"`, `geckoview-arm64-v8a:153.0.20260810162159`, `org.json:json:20251224` (`testImplementation`), and Google Maven Central mirror repositories.
  - `scripts/build_filters.py` functions: `parse_filter_lines(lines: Iterable[str]) -> tuple[set[str], set[str]]`, `compile_filters(sources: list[tuple[str, str]], output_dir: Path, updated_at_iso: str | None = None) -> dict`.
  - Bundled filter assets: `filters.txt.gz`, `allowlist.txt`, `filter_meta.json`.

- [ ] **Step 1: Initialize repository, `.gitignore`, docs, and Gradle configuration**

Initialize `/home/antigravity/privagecko` (`git init -b main`), create `.gitignore` (including `.gradle/`, `build/`, `app/build/`, `local.properties`, `*.jks`, `*.keystore`, `keystore.properties`, `*.apk`, `__pycache__/`, `.idea/`), copy the spec and plan into `docs/superpowers/`, and write:
- `settings.gradle.kts` with `pluginManagement` (`google()`, `maven("https://plugins.gradle.org/m2/")`, `maven("https://maven-central.storage-download.googleapis.com/maven2/")`) and `dependencyResolutionManagement` (`RepositoriesMode.FAIL_ON_PROJECT_REPOS`, `google()`, `maven("https://maven-central.storage-download.googleapis.com/maven2/")`, `maven("https://maven.mozilla.org/maven2/")`).
- `build.gradle.kts` declaring `com.android.application` `8.13.2` and `org.jetbrains.kotlin.android` `2.3.21` (`apply false`).
- `gradle.properties` setting `org.gradle.jvmargs=-Xmx3072m -Dfile.encoding=UTF-8`, `android.useAndroidX=true`, `android.nonTransitiveRClass=true`.
- `app/build.gradle.kts` with `namespace = "id.privagecko.browser"`, `compileSdk = 36`, `minSdk = 26`, `targetSdk = 35`, `ndk { abiFilters += "arm64-v8a" }`, `compileOptions` / `kotlinOptions` targeting JVM `17`, `viewBinding = true`, and dependencies (`geckoview-arm64-v8a:153.0.20260810162159`, `core-ktx:1.18.0`, `appcompat:1.7.1`, `material:1.13.0`, `activity-ktx:1.12.4`, `constraintlayout:2.2.2`, `lifecycle-runtime-ktx:2.10.0`, `kotlinx-coroutines-android:1.10.2`, `testImplementation("junit:junit:4.13.2")`, `testImplementation("org.json:json:20251224")`, `testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")`).
- Minimal `app/src/main/AndroidManifest.xml` (`INTERNET`, `ACCESS_NETWORK_STATE`, `<application android:label="PrivaGecko" />`) and run `gradle wrapper --gradle-version 8.14.9` in `/home/antigravity/privagecko`.

- [ ] **Step 2: Verify Gradle resolves repositories and GeckoView cleanly**

Run: `cd /home/antigravity/privagecko && ./gradlew :app:help`
Expected: `BUILD SUCCESSFUL` with zero resolution attempts against `repo1.maven.org`.

- [ ] **Step 3: Write failing unit tests for `scripts/build_filters.py` in `scripts/test_build_filters.py`**

```python
import gzip, json, tempfile, unittest
from pathlib import Path
from scripts.build_filters import parse_filter_lines, compile_filters

class BuildFiltersTest(unittest.TestCase):
    def test_parses_block_allow_and_strips_modifiers_comments(self):
        lines = [
            "! Title: Sample",
            "||ADS.Example.COM^$third-party",
            "@@||Ok.Example.com^$important",
            "||bad/path/only^",
            "||duplicate.net^",
            "||duplicate.net^",
            "##.ad-banner",
        ]
        blocked, allowed = parse_filter_lines(lines)
        self.assertEqual(blocked, {"ads.example.com", "duplicate.net"})
        self.assertEqual(allowed, {"ok.example.com"})

    def test_compile_filters_merges_dedups_and_writes_gzip_and_meta(self):
        sources = [
            ("AdGuard", "||a.com^\n||b.com^\n@@||good.com^\n"),
            ("ABPindo", "||b.com^\n||c.id^\n||good.com^\n"),
        ]
        with tempfile.TemporaryDirectory() as tmp:
            meta = compile_filters(sources, Path(tmp), updated_at_iso="2026-12-13T00:00:00Z")
            self.assertEqual(meta["domainCount"], 3)
            self.assertEqual(meta["allowCount"], 1)
            domains = gzip.decompress((Path(tmp) / "filters.txt.gz").read_bytes()).decode().splitlines()
            self.assertEqual(domains, ["a.com", "b.com", "c.id"])
            allow = (Path(tmp) / "allowlist.txt").read_text().splitlines()
            self.assertEqual(allow, ["good.com"])
            saved_meta = json.loads((Path(tmp) / "filter_meta.json").read_text())
            self.assertEqual(saved_meta["updatedAtIso"], "2026-12-13T00:00:00Z")
```

- [ ] **Step 4: Run Python unit test to verify it fails**

Run: `cd /home/antigravity/privagecko && python3 -m unittest scripts/test_build_filters.py -v`
Expected: FAIL (`ModuleNotFoundError: No module named 'scripts.build_filters'`).

- [ ] **Step 5: Implement `scripts/__init__.py` + `scripts/build_filters.py` and generate bundled filter assets**

Create empty `scripts/__init__.py` and implement `parse_filter_lines`, `compile_filters`, and CLI entry point downloading from:
- `https://adguardteam.github.io/AdGuardSDNSFilter/Filters/filter.txt`
- `https://raw.githubusercontent.com/ABPindo/indonesianadblockrules/master/subscriptions/abpindo.txt`
Run `python3 -m scripts.build_filters --output app/src/main/assets/adblock_ext` to produce `filters.txt.gz` (~203K unique domains), `allowlist.txt`, and `filter_meta.json` (`sourceLabel = "Bawaan (AdGuard DNS + ABPindo)"`). Also write `THIRD_PARTY_LICENSES.md` (crediting AdGuard DNS Filter, ABPindo, and Mozilla GeckoView MPL-2.0) and a starter `README.md`.

- [ ] **Step 6: Run Python unit tests and verify generated assets**

Run: `cd /home/antigravity/privagecko && python3 -m unittest scripts/test_build_filters.py -v && cat app/src/main/assets/adblock_ext/filter_meta.json`
Expected: PASS (`2 tests OK`) and `domainCount > 200000`.

- [ ] **Step 7: Commit**

```bash
cd /home/antigravity/privagecko
git add .gitignore settings.gradle.kts build.gradle.kts gradle.properties gradlew gradle/ app/build.gradle.kts app/src/main/AndroidManifest.xml app/src/main/assets/adblock_ext/ scripts/__init__.py scripts/build_filters.py scripts/test_build_filters.py THIRD_PARTY_LICENSES.md README.md docs/
git commit -m "chore: scaffold PrivaGecko Android project and compile bundled AdGuard+ABPindo filters"
```

---

### Task 2: Filter List Parser & Domain Matcher (Kotlin Core)

**Files:**
- Create: `/home/antigravity/privagecko/app/src/main/java/id/privagecko/browser/adblock/FilterListParser.kt`
- Create: `/home/antigravity/privagecko/app/src/main/java/id/privagecko/browser/adblock/DomainMatcher.kt`
- Test: `/home/antigravity/privagecko/app/src/test/java/id/privagecko/browser/adblock/FilterListParserTest.kt`
- Test: `/home/antigravity/privagecko/app/src/test/java/id/privagecko/browser/adblock/DomainMatcherTest.kt`

**Interfaces:**
- Consumes: Gradle `:app` test setup (Task 1).
- Produces:
  - `data class ParsedFilterRules(val blockedDomains: Set<String>, val allowedDomains: Set<String>)`
  - `object FilterListParser`:
    - `fun normalizeHost(rawHost: String): String?`
    - `fun parse(lines: Sequence<String>): ParsedFilterRules`
    - `fun parseText(text: String): ParsedFilterRules`
  - `class DomainMatcher(private val blockedDomains: Set<String>, private val allowedDomains: Set<String>)`:
    - `fun extractHost(hostOrUrl: String): String?`
    - `fun isBlocked(hostOrUrl: String): Boolean`

- [ ] **Step 1: Write failing tests in `FilterListParserTest.kt` and `DomainMatcherTest.kt`**

Include these exact assertions (covering Review Focus #1):
- `FilterListParserTest`:
  - `parsesBlockAndAllowRulesIgnoringCommentsCosmeticAndPathRules`: `parseText("! header\n||ADS.Example.com^\n||trk.net^$third-party\n@@||safe.ads.example^\n##.ad\n||example.org/ads.js^\n")` returns `blockedDomains = setOf("ads.example.com", "trk.net")` and `allowedDomains = setOf("safe.ads.example")`.
  - `rejectsInvalidHostnamesAndEmptyLines`: rejects empty strings, spaces, wildcards, and single-label tokens without a dot (`"localhost"` -> `normalizeHost` returns `null` or parser skips non-domain tokens).
- `DomainMatcherTest`:
  - `matchesExactAndSubdomains`: `DomainMatcher(setOf("doubleclick.net"), emptySet())` returns `true` for `"https://ad.doubleclick.net/pixel.js"` and `"doubleclick.net"`, `false` for `"notdoubleclick.net"`.
  - `shouldNormalizeUppercasePortAndTrailingDot` *(Review Focus #1)*: `isBlocked("https://ADS.DOUBLECLICK.NET.:443/ad")` returns `true`.
  - `shouldRespectAllowlistOverBlockedParentDomain` *(Review Focus #1)*: with `blocked = setOf("ads.example")` and `allowed = setOf("ok.ads.example")`, `isBlocked("sub.ads.example")` is `true`, while `isBlocked("https://cdn.ok.ads.example/app.js")` and `isBlocked("ok.ads.example")` return `false`.

- [ ] **Step 2: Run tests to verify failure**

Run: `cd /home/antigravity/privagecko && ./gradlew :app:testDebugUnitTest`
Expected: FAIL (`Unresolved reference: FilterListParser` / `DomainMatcher`).

- [ ] **Step 3: Implement `FilterListParser.kt` and `DomainMatcher.kt`**

- `FilterListParser`: Regex-match `^@@\|\|([a-zA-Z0-9.-]+)\^(\$[^/]+)?$` for allow rules and `^\|\|([a-zA-Z0-9.-]+)\^(\$[^/]+)?$` for block rules; lowercase, trim trailing dot, strip `:port`, require at least one `.` and valid hostname labels (`[a-z0-9-]`).
- `DomainMatcher`: Walk host and parent domain suffixes (`a.b.c` -> `b.c` -> `c`); return `false` immediately if any matching suffix is in `allowedDomains`, otherwise `true` if any matching suffix is in `blockedDomains`.

- [ ] **Step 4: Run tests to verify pass**

Run: `cd /home/antigravity/privagecko && ./gradlew :app:testDebugUnitTest --tests "id.privagecko.browser.adblock.FilterListParserTest" --tests "id.privagecko.browser.adblock.DomainMatcherTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
cd /home/antigravity/privagecko
git add app/src/main/java/id/privagecko/browser/adblock/FilterListParser.kt app/src/main/java/id/privagecko/browser/adblock/DomainMatcher.kt app/src/test/java/id/privagecko/browser/adblock/FilterListParserTest.kt app/src/test/java/id/privagecko/browser/adblock/DomainMatcherTest.kt
git commit -m "feat(adblock): implement Kotlin filter list parser and domain matcher"
```

---

### Task 3: Hybrid Filter Storage & Online Updater

**Files:**
- Create: `/home/antigravity/privagecko/app/src/main/java/id/privagecko/browser/adblock/FilterMetadata.kt`
- Create: `/home/antigravity/privagecko/app/src/main/java/id/privagecko/browser/adblock/FilterStore.kt`
- Create: `/home/antigravity/privagecko/app/src/main/java/id/privagecko/browser/adblock/FilterUpdater.kt`
- Test: `/home/antigravity/privagecko/app/src/test/java/id/privagecko/browser/adblock/FilterStoreTest.kt`
- Test: `/home/antigravity/privagecko/app/src/test/java/id/privagecko/browser/adblock/FilterUpdaterTest.kt`

**Interfaces:**
- Consumes: `FilterListParser`, `ParsedFilterRules` (Task 2).
- Produces:
  - `data class FilterMetadata(val domainCount: Int, val allowCount: Int, val updatedAtIso: String, val sourceLabel: String)`
  - `data class StoredFilters(val blockedDomains: List<String>, val allowedDomains: List<String>, val metadata: FilterMetadata)`
  - `class FilterStore(private val baseDir: File)`:
    - `fun saveAtomically(rules: ParsedFilterRules, metadata: FilterMetadata)`
    - `fun loadOverride(): StoredFilters?`
    - `fun readMetadata(fallback: FilterMetadata): FilterMetadata`
  - `fun interface FilterHttpClient { suspend fun fetchText(url: String): String }`
  - `class UrlConnectionFilterHttpClient : FilterHttpClient`
  - `sealed class UpdateResult`:
    - `data class Success(val metadata: FilterMetadata) : UpdateResult()`
    - `data class Failure(val userMessage: String) : UpdateResult()`
  - `class FilterUpdater(private val store: FilterStore, private val httpClient: FilterHttpClient, private val minValidDomains: Int = 1000, private val clockIso: () -> String = { ... })`:
    - `companion object { const val ADGUARD_DNS_URL = "https://adguardteam.github.io/AdGuardSDNSFilter/Filters/filter.txt"; const val ABPINDO_URL = "https://raw.githubusercontent.com/ABPindo/indonesianadblockrules/master/subscriptions/abpindo.txt" }`
    - `suspend fun updateFromOfficialSources(): UpdateResult`

- [ ] **Step 1: Write failing tests in `FilterStoreTest.kt` and `FilterUpdaterTest.kt`**

Include these exact assertions (covering Review Focus #2):
- `FilterStoreTest`:
  - `savesAndLoadsCompressedFiltersAndMetadataAtomically`: saving `ParsedFilterRules(setOf("a.com", "b.id"), setOf("ok.com"))` + `FilterMetadata(2, 1, "2026-12-13T02:00:00Z", "Online (AdGuard + ABPindo)")` persists `domains.txt.gz`, `allowlist.txt`, and `metadata.json` in `baseDir` (leaving zero `.tmp` leftovers), and `loadOverride()` reads back exact sorted domains and metadata.
  - `returnsNullWhenNoOverrideExists`: returns `null` and `readMetadata(fallback)` returns `fallback` on empty directory.
- `FilterUpdaterTest`:
  - `mergesOfficialSourcesAndSavesMetadata`: mock `FilterHttpClient` returns valid AdGuard + ABPindo rules (`>= minValidDomains` when `minValidDomains = 3` in success test) -> returns `UpdateResult.Success` with merged deduplicated count and `"Online (AdGuard + ABPindo)"`, and `store.loadOverride()` reflects the new domains.
  - `shouldKeepExistingFiltersWhenResponseIsHtmlOrTooSmall` *(Review Focus #2)*: seed `store` with existing 500-domain override; mock `FilterHttpClient` returns `"<html><body>503 Service Unavailable</body></html>"` -> `updateFromOfficialSources()` returns `UpdateResult.Failure`, and `store.loadOverride()` still contains the original 500 domains intact.
  - `shouldPreserveExistingFiltersWhenNetworkFails` *(Review Focus #2)*: seed `store`; mock `FilterHttpClient` throws `IOException("timeout")` -> returns `UpdateResult.Failure` with non-empty Indonesian message, and `store.loadOverride()` stays intact.

- [ ] **Step 2: Run tests to verify failure**

Run: `cd /home/antigravity/privagecko && ./gradlew :app:testDebugUnitTest`
Expected: FAIL (`Unresolved reference: FilterStore` / `FilterUpdater`).

- [ ] **Step 3: Implement `FilterMetadata.kt`, `FilterStore.kt`, and `FilterUpdater.kt`**

- `FilterStore`: Write temp files (`*.tmp`), `GZIPOutputStream` for `domains.txt.gz`, plain sorted UTF-8 lines for `allowlist.txt`, JSON for `metadata.json`, then rename/move atomically into place. Also provide a `UrlConnectionFilterHttpClient` using `HttpURLConnection` (connect/read timeout 15s/30s, `User-Agent: PrivaGecko/1.0`, explicit UTF-8 stream reading).
- `FilterUpdater`: Fetch both `ADGUARD_DNS_URL` and `ABPINDO_URL`, parse via `FilterListParser.parseText`, reject if `mergedBlocked.size < minValidDomains`, otherwise `store.saveAtomically` and return `UpdateResult.Success`. Never delete existing files on failure.

- [ ] **Step 4: Run tests to verify pass**

Run: `cd /home/antigravity/privagecko && ./gradlew :app:testDebugUnitTest --tests "id.privagecko.browser.adblock.FilterStoreTest" --tests "id.privagecko.browser.adblock.FilterUpdaterTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
cd /home/antigravity/privagecko
git add app/src/main/java/id/privagecko/browser/adblock/FilterMetadata.kt app/src/main/java/id/privagecko/browser/adblock/FilterStore.kt app/src/main/java/id/privagecko/browser/adblock/FilterUpdater.kt app/src/test/java/id/privagecko/browser/adblock/FilterStoreTest.kt app/src/test/java/id/privagecko/browser/adblock/FilterUpdaterTest.kt
git commit -m "feat(adblock): add atomic FilterStore and online FilterUpdater with validation"
```

---

### Task 4: Bundled GeckoView WebExtension & Chunked Native Messaging Protocol

**Files:**
- Create: `/home/antigravity/privagecko/app/src/main/java/id/privagecko/browser/adblock/AdBlockProtocol.kt`
- Create: `/home/antigravity/privagecko/app/src/main/java/id/privagecko/browser/adblock/AdBlockStatsTracker.kt`
- Create: `/home/antigravity/privagecko/app/src/main/assets/adblock_ext/manifest.json`
- Create: `/home/antigravity/privagecko/app/src/main/assets/adblock_ext/background.html`
- Create: `/home/antigravity/privagecko/app/src/main/assets/adblock_ext/matcher.js`
- Create: `/home/antigravity/privagecko/app/src/main/assets/adblock_ext/background.js`
- Test: `/home/antigravity/privagecko/app/src/test/java/id/privagecko/browser/adblock/AdBlockProtocolTest.kt`
- Test: `/home/antigravity/privagecko/scripts/test_webext_matcher.mjs`

**Interfaces:**
- Consumes: `StoredFilters` (Task 3), bundled `filters.txt.gz` & `allowlist.txt` (Task 1).
- Produces:
  - `data class DomainCount(val domain: String, val count: Int)`
  - `data class StatsUpdate(val blockedCount: Int, val topDomains: List<DomainCount>)`
  - `object AdBlockProtocol`:
    - `const val MAX_CHUNK_BYTES = 200_000`
    - `const val NATIVE_APP_ID = "privagecko_adblock"`
    - `fun buildToggleMessage(enabled: Boolean): JSONObject`
    - `fun buildResetStatsMessage(): JSONObject`
    - `fun buildFilterSyncMessages(blockedDomains: List<String>, allowedDomains: List<String>, maxChunkBytes: Int = MAX_CHUNK_BYTES): List<JSONObject>`
    - `fun parseStatsMessage(json: JSONObject): StatsUpdate?`
  - `class AdBlockStatsTracker`:
    - `fun reset()`
    - `fun applyFromExtension(update: StatsUpdate)`
    - `fun snapshot(): StatsUpdate`
  - WebExtension ES module `app/src/main/assets/adblock_ext/matcher.js`:
    - `export function normalizeHost(rawHostOrUrl)`
    - `export function isHostBlocked(hostOrUrl, blockedSet, allowedSet)`
    - `export class SyncTransaction { begin(totalChunks); addChunk(index, blockedLines, allowedLines); commit(); }`

- [ ] **Step 1: Write failing tests in `AdBlockProtocolTest.kt` and `scripts/test_webext_matcher.mjs`**

Include these exact assertions (covering Review Focus #1 & #4):
- `AdBlockProtocolTest.kt`:
  - `chunks205kDomainsStayingStrictlyUnderMaxChunkBytes` *(Review Focus #4)*: generate 205,000 synthetic domains (`"ad-$i.tracker.example"`) + 50 allow domains -> `buildFilterSyncMessages(...)` produces `[start, chunk_0..chunk_N, commit]`, EVERY message's `toString().toByteArray(Charsets.UTF_8).size <= 200_000`, and concatenating chunk payloads reproduces all 205,000 blocked and 50 allow domains.
  - `buildsToggleResetAndParsesStatsMessages`: verifies `{"type":"set_enabled","enabled":false}`, `{"type":"reset_stats"}`, and parsing `{"type":"stats","blockedCount":12,"topDomains":[{"domain":"doubleclick.net","count":5}]}`.
  - `adBlockStatsTrackerClearsInMemoryOnReset`: verifies `reset()` zeros count and clears domain list.
- `scripts/test_webext_matcher.mjs` (using Node 22 built-in `node:test` + `node:assert`):
  - `test("normalizes uppercase, trailing dot, port, and respects allowlist")` *(Review Focus #1)*: checks `isHostBlocked("https://ADS.DOUBLECLICK.NET.:443/x.js", blocked, allowed) === true` and `isHostBlocked("https://cdn.ok.ads.example/a.js", blocked, allowed) === false`.
  - `test("SyncTransaction commits atomically only when all chunks arrive")` *(Review Focus #4)*: checks that partial chunks without `commit()` (or `commit()` when a chunk is missing) return `null` so the existing active `Set` is NEVER emptied or corrupted, and once all chunks arrive `commit()` returns the complete `{ blockedSet, allowedSet }`.

- [ ] **Step 2: Run JVM and Node tests to verify failure**

Run: `cd /home/antigravity/privagecko && ./gradlew :app:testDebugUnitTest && node --test scripts/test_webext_matcher.mjs`
Expected: FAIL (`Unresolved reference: AdBlockProtocol` and missing `matcher.js`).

- [ ] **Step 3: Implement `AdBlockProtocol.kt`, `AdBlockStatsTracker.kt`, `manifest.json`, `background.html`, `matcher.js`, and `background.js`**

- `AdBlockProtocol`: Message types `"filter_sync_start"`, `"filter_sync_chunk"`, `"filter_sync_commit"`, `"set_enabled"`, `"reset_stats"`, `"stats"`. Measure UTF-8 serialized JSON byte size while accumulating domain lines into chunks so every `JSONObject` stays strictly `<= maxChunkBytes`.
- `manifest.json` + `background.html`: `"manifest_version": 2`, `"name": "PrivaGecko AdBlock"`, `"version": "1.0"`, `"incognito": "spanning"`, `"browser_specific_settings": { "gecko": { "id": "adblock@privagecko.browser" } }`, `"permissions": ["webRequest", "webRequestBlocking", "<all_urls>", "geckoViewAddons", "nativeMessaging"]`, `"background": { "page": "background.html" }`. `background.html` loads `<script type="module" src="background.js"></script>` so `matcher.js` works cleanly via ES module imports in both GeckoView MV2 and `node --test`.
- `background.js`:
  - Loads bundled `filters.txt.gz` via `fetch(browser.runtime.getURL("filters.txt.gz"))` -> `DecompressionStream("gzip")` -> `Response(stream).text()` and `allowlist.txt` into active `blockedSet` & `allowedSet`.
  - Connects `browser.runtime.connectNative("privagecko_adblock")`; handles `set_enabled`, `reset_stats`, and `filter_sync_*` via `SyncTransaction`.
  - Registers `browser.webRequest.onBeforeRequest.addListener(..., { urls: ["<all_urls>"], types: ["script", "image", "sub_frame", "xmlhttprequest", "beacon", "ping", "media", "object", "stylesheet", "font", "other"] }, ["blocking"])`. Notice `main_frame` is intentionally excluded.
  - Tracks per-page blocked count + host map in RAM and posts throttled `"stats"` updates (~250ms debounce) over the native port.

- [ ] **Step 4: Run JVM and Node tests to verify pass**

Run: `cd /home/antigravity/privagecko && ./gradlew :app:testDebugUnitTest --tests "id.privagecko.browser.adblock.*" && node --test scripts/test_webext_matcher.mjs`
Expected: PASS (both Gradle and Node tests pass).

- [ ] **Step 5: Commit**

```bash
cd /home/antigravity/privagecko
git add app/src/main/java/id/privagecko/browser/adblock/ app/src/main/assets/adblock_ext/ app/src/test/java/id/privagecko/browser/adblock/AdBlockProtocolTest.kt scripts/test_webext_matcher.mjs
git commit -m "feat(adblock): implement bundled MV2 WebExtension and chunked native messaging protocol"
```

---

### Task 5: URL Resolver, Navigation Safety, Download Handoff & Browser State Controller

**Files:**
- Create: `/home/antigravity/privagecko/app/src/main/java/id/privagecko/browser/navigation/UrlResolver.kt`
- Create: `/home/antigravity/privagecko/app/src/main/java/id/privagecko/browser/navigation/NavigationPolicy.kt`
- Create: `/home/antigravity/privagecko/app/src/main/java/id/privagecko/browser/navigation/DownloadHandoff.kt`
- Create: `/home/antigravity/privagecko/app/src/main/java/id/privagecko/browser/session/BrowserUiState.kt`
- Create: `/home/antigravity/privagecko/app/src/main/java/id/privagecko/browser/session/BrowserController.kt`
- Test: `/home/antigravity/privagecko/app/src/test/java/id/privagecko/browser/navigation/UrlResolverTest.kt`
- Test: `/home/antigravity/privagecko/app/src/test/java/id/privagecko/browser/navigation/NavigationPolicyTest.kt`
- Test: `/home/antigravity/privagecko/app/src/test/java/id/privagecko/browser/navigation/DownloadHandoffTest.kt`
- Test: `/home/antigravity/privagecko/app/src/test/java/id/privagecko/browser/session/BrowserControllerTest.kt`

**Interfaces:**
- Consumes: `FilterMetadata`, `UpdateResult` (Task 3), `DomainCount`, `StatsUpdate` (Task 4).
- Produces:
  - `object UrlResolver`:
    - `fun resolveInput(rawInput: String): String`
    - `fun displayHost(url: String): String`
  - `sealed class LoadAction`: `AllowInSession`, `LoadFallbackInSession(val url: String)`, `ConfirmExternalApp(val uri: String)`, `Block`
  - `object NavigationPolicy`:
    - `fun evaluate(uri: String): LoadAction`
    - `fun extractSafeIntentFallback(intentUri: String): String?`
  - `data class DownloadRequest(val url: String, val filename: String, val mimeType: String?)`
  - `object DownloadHandoff`:
    - `fun fromResponse(uri: String, contentDisposition: String?, contentType: String?): DownloadRequest`
  - `enum class ScreenMode { HOME, BROWSING }`
  - `enum class BackOutcome { CLOSE_PANEL, WEB_GO_BACK, RETURN_HOME, EXIT_APP }`
  - `data class BrowserUiState(...)`
  - `class BrowserController(initialFilterMetadata: FilterMetadata)`:
    - `val state: StateFlow<BrowserUiState>` (or callback/observable wrapper)
    - Methods: `onSubmitInput(raw: String): String?`, `onPageStart(url: String)`, `onProgress(progress: Int)`, `onPageStop(success: Boolean)`, `onLocationChange(url: String)`, `onSecurityChange(isSecure: Boolean)`, `onHistoryChange(canGoBack: Boolean, canGoForward: Boolean)`, `onStatsUpdate(stats: StatsUpdate)`, `toggleAdBlock(): Boolean`, `toggleAdBlockPanel()`, `closeAdBlockPanelIfOpen(): Boolean`, `onStartFilterUpdate()`, `onFinishFilterUpdate(result: UpdateResult)`, `onBackPressedOnWeb(canWebGoBack: Boolean): BackOutcome`, `onResetSession()`

- [ ] **Step 1: Write failing tests in `UrlResolverTest.kt`, `NavigationPolicyTest.kt`, `DownloadHandoffTest.kt`, `BrowserControllerTest.kt`**

Include these exact assertions (covering Review Focus #3 & #5):
- `UrlResolverTest`:
  - `resolvesDomainsAndHttpUrlsDirectly`: `"contoh.id/a?b=1"` -> `"https://contoh.id/a?b=1"`; `"http://192.168.1.1:8080/login"` -> `"http://192.168.1.1:8080/login"`.
  - `routesSearchQueriesAndDangerousSchemesToDuckDuckGo` *(Review Focus #5)*: `"berita privasi"` -> `"https://duckduckgo.com/?q=berita+privasi"`; `"javascript:alert(1)"`, `"file:///etc/passwd"`, `"data:text/html,hi"` ALL resolve to `"https://duckduckgo.com/?q=..."` (never executed directly).
- `NavigationPolicyTest`:
  - `allowsHttpHttpsAndAboutBlankInSession`: `"https://duckduckgo.com/"` -> `LoadAction.AllowInSession`; `"about:blank"` -> `LoadAction.AllowInSession`.
  - `rejectsUnsafeIntentFallbackAndAllowsHttpFallback` *(Review Focus #3)*: `"intent://open#Intent;S.browser_fallback_url=https%3A%2F%2Fexample.com%2Fpage;end"` -> `LoadAction.LoadFallbackInSession("https://example.com/page")`; `"intent://open#Intent;S.browser_fallback_url=javascript%3Aalert(1);end"` -> `LoadAction.Block`; `"intent://open#Intent;scheme=app;end"` -> `LoadAction.Block`.
  - `requiresConfirmationForTelAndMailto`: `"mailto:user@example.com"` and `"tel:+628123"` -> `LoadAction.ConfirmExternalApp`.
- `DownloadHandoffTest`:
  - `extractsFilenameFromContentDispositionOrUrlPath` *(Review Focus #3)*: parses `attachment; filename="dokumen rahasia.pdf"` -> `filename = "dokumen rahasia.pdf"`, `mimeType = "application/pdf"`, falling back safely to URL last path segment or `"unduhan"` for extensionless URLs, and stripping path traversal characters (`../`).
- `BrowserControllerTest`:
  - `resetSessionClearsUrlStatsAndReturnsHomeLeavingFilterMetadataIntact`: after browsing + blocking 12 trackers + updating filter metadata to `"Online (AdGuard + ABPindo)"`, calling `onResetSession()` sets `screenMode = ScreenMode.HOME`, `blockedCount = 0`, `topBlockedDomains = emptyList()`, `toastMessage = "Sesi, cookie & histori terhapus"`, while preserving `filterMetadata.sourceLabel == "Online (AdGuard + ABPindo)"`.

- [ ] **Step 2: Run tests to verify failure**

Run: `cd /home/antigravity/privagecko && ./gradlew :app:testDebugUnitTest`
Expected: FAIL (`Unresolved reference` for new navigation/session classes).

- [ ] **Step 3: Implement `UrlResolver.kt`, `NavigationPolicy.kt`, `DownloadHandoff.kt`, `BrowserUiState.kt`, and `BrowserController.kt`**

Ensure zero Android framework dependencies (`Intent`, `Uri`, `Bundle`) inside these pure Kotlin classes so all logic runs instantaneously on JVM without Robolectric (`java.net.URI` / `URLEncoder` only).

- [ ] **Step 4: Run tests to verify pass**

Run: `cd /home/antigravity/privagecko && ./gradlew :app:testDebugUnitTest --tests "id.privagecko.browser.navigation.*" --tests "id.privagecko.browser.session.*"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
cd /home/antigravity/privagecko
git add app/src/main/java/id/privagecko/browser/navigation/ app/src/main/java/id/privagecko/browser/session/BrowserUiState.kt app/src/main/java/id/privagecko/browser/session/BrowserController.kt app/src/test/java/id/privagecko/browser/navigation/ app/src/test/java/id/privagecko/browser/session/
git commit -m "feat(core): add URL resolver, navigation policy, download handoff, and browser state controller"
```

---

### Task 6: GeckoView Runtime, WebExtension Bridge & Ephemeral Cleanup Service

**Files:**
- Create: `/home/antigravity/privagecko/app/src/main/java/id/privagecko/browser/session/GeckoRuntimeProvider.kt`
- Create: `/home/antigravity/privagecko/app/src/main/java/id/privagecko/browser/adblock/AdBlockExtensionBridge.kt`
- Create: `/home/antigravity/privagecko/app/src/main/java/id/privagecko/browser/session/SessionCleanupService.kt`
- Create: `/home/antigravity/privagecko/app/src/main/java/id/privagecko/browser/ui/PrivaGeckoApp.kt`
- Modify: `/home/antigravity/privagecko/app/src/main/AndroidManifest.xml`

**Interfaces:**
- Consumes: `FilterStore`, `StoredFilters` (Task 3), `AdBlockProtocol`, `StatsUpdate` (Task 4).
- Produces:
  - `object GeckoRuntimeProvider`:
    - `fun getOrCreate(context: Context): GeckoRuntime`
    - `fun clearAllEphemeralData(context: Context, onComplete: (() -> Unit)? = null)`
  - `class AdBlockExtensionBridge(private val runtime: GeckoRuntime, private val filterStore: FilterStore, private val onStats: (StatsUpdate) -> Unit)`:
    - `fun installAndConnect(initialEnabled: Boolean)`
    - `fun setEnabled(enabled: Boolean)`
    - `fun resetStats()`
    - `fun syncStoredFilters()`
  - `class SessionCleanupService : Service()` (clears `StorageController.ClearFlags.ALL` in `onTaskRemoved`)
  - `class PrivaGeckoApp : Application()` (performs cold-start `clearAllEphemeralData` before any page loads)

- [ ] **Step 1: Implement `GeckoRuntimeProvider.kt`**

Build `GeckoRuntimeSettings` with `ContentBlocking.Settings.Builder()`:
- `.antiTracking(ContentBlocking.AntiTracking.STRICT)`
- `.safeBrowsing(ContentBlocking.SafeBrowsing.DEFAULT)`
- `.cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)`
- `.enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.STRICT)`
Configure `.contentBlocking(...)` and `.consoleOutput(false)` / `.javaScriptEnabled(true)` on `GeckoRuntimeSettings`. Implement `clearAllEphemeralData` invoking `runtime.storageController.clearData(StorageController.ClearFlags.ALL)`.

- [ ] **Step 2: Implement `AdBlockExtensionBridge.kt`**

- Call `runtime.webExtensionController.ensureBuiltIn("resource://android/assets/adblock_ext/", "adblock@privagecko.browser")`.
- On result, check `!ext.metaData.allowedInPrivateBrowsing`; if false, chain `runtime.webExtensionController.setAllowedInPrivateBrowsing(ext, true)` BEFORE registering `setMessageDelegate(..., AdBlockProtocol.NATIVE_APP_ID)`.
- In `MessageDelegate.onConnect(port)`: retain active `WebExtension.Port`, register `PortDelegate` parsing `onPortMessage` via `AdBlockProtocol.parseStatsMessage`, push `buildToggleMessage(currentEnabled)`, and if `filterStore.loadOverride() != null`, stream all messages from `AdBlockProtocol.buildFilterSyncMessages(...)` onto `port.postMessage(msg)`.
- Implement `setEnabled`, `resetStats`, and `syncStoredFilters()` using the active port (queuing pending state cleanly if port connects asynchronously a moment later).

- [ ] **Step 3: Implement `SessionCleanupService.kt`, `PrivaGeckoApp.kt`, and update `AndroidManifest.xml`**

- `AndroidManifest.xml`:
  - ONLY `<uses-permission android:name="android.permission.INTERNET" />` and `<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />`.
  - `<application android:name=".ui.PrivaGeckoApp" android:allowBackup="false" android:supportsRtl="true" ...>`
  - `<activity android:name=".ui.MainActivity" android:exported="true" android:launchMode="singleTask" android:windowSoftInputMode="adjustResize">` with ONLY `<action android:name="android.intent.action.MAIN" />` + `<category android:name="android.intent.category.LAUNCHER" />`.
  - `<service android:name=".session.SessionCleanupService" android:exported="false" android:stopWithTask="false" />`.

- [ ] **Step 4: Verify compilation**

Run: `cd /home/antigravity/privagecko && ./gradlew :app:compileDebugKotlin`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 5: Commit**

```bash
cd /home/antigravity/privagecko
git add app/src/main/java/id/privagecko/browser/session/GeckoRuntimeProvider.kt app/src/main/java/id/privagecko/browser/adblock/AdBlockExtensionBridge.kt app/src/main/java/id/privagecko/browser/session/SessionCleanupService.kt app/src/main/java/id/privagecko/browser/ui/PrivaGeckoApp.kt app/src/main/AndroidManifest.xml
git commit -m "feat(gecko): integrate GeckoRuntime, private-mode WebExtension bridge, and ephemeral cleanup service"
```

---

### Task 7: Minimalist Material 3 UI & `MainActivity` Integration

**Files:**
- Create: `/home/antigravity/privagecko/app/src/main/res/layout/activity_main.xml`
- Create: `/home/antigravity/privagecko/app/src/main/res/layout/view_home.xml`
- Create: `/home/antigravity/privagecko/app/src/main/res/layout/view_adblock_panel.xml`
- Create: `/home/antigravity/privagecko/app/src/main/res/layout/item_blocked_domain.xml`
- Create: `/home/antigravity/privagecko/app/src/main/res/values/strings.xml`
- Create: `/home/antigravity/privagecko/app/src/main/res/values/colors.xml`
- Create: `/home/antigravity/privagecko/app/src/main/res/values/themes.xml`
- Create: `/home/antigravity/privagecko/app/src/main/res/values-night/colors.xml`
- Create: `/home/antigravity/privagecko/app/src/main/res/values-night/themes.xml`
- Create: vector drawables (`ic_shield.xml`, `ic_lock.xml`, `ic_refresh.xml`, `ic_close.xml`, `ic_arrow_back.xml`, `ic_arrow_forward.xml`, `ic_delete.xml`, `ic_launcher_foreground.xml`, `ic_launcher_background.xml`) & `mipmap-anydpi-v26/ic_launcher.xml`, `ic_launcher_round.xml`
- Create: `/home/antigravity/privagecko/app/src/main/java/id/privagecko/browser/ui/BlockedDomainsAdapter.kt`
- Create: `/home/antigravity/privagecko/app/src/main/java/id/privagecko/browser/ui/MainActivity.kt`

**Interfaces:**
- Consumes: `BrowserController`, `BrowserUiState`, `ScreenMode`, `UrlResolver`, `NavigationPolicy`, `LoadAction`, `DownloadHandoff`, `FilterUpdater`, `FilterStore` (Tasks 3, 5), `GeckoRuntimeProvider`, `AdBlockExtensionBridge`, `SessionCleanupService` (Task 6).
- Produces: Complete debuggable Android APK (`app/build/outputs/apk/debug/app-debug.apk`) matching all Indonesian UI copy, Light/Dark themes, and single-tab ephemeral GeckoView behavior.

- [ ] **Step 1: Create adaptive Material 3 colors, themes, Indonesian strings, and vector/launcher icons**

Ensure `Theme.PrivaGecko` inherits `Theme.Material3.DayNight.NoActionBar` with crisp light and dark palettes (`values/` and `values-night/`), adaptive launcher icon (`mipmap-anydpi-v26`), and every user-facing label in `strings.xml` (`PrivaGecko`, `"Sesi Privat Aktif"`, `"1 tab • Tidak menyimpan riwayat"`, `"Cari via DuckDuckGo / URL..."`, `"Histori hilang saat keluar"`, `"AdBlock aktif"`, `"AdBlock nonaktif"`, `"Gecko ETP Aktif"`, `"Perbarui Filter"`, `"Sesi, cookie & histori terhapus"`, `"Buka di Pengunduh Eksternal"`, etc.).

- [ ] **Step 2: Create minimalist layouts (`activity_main.xml`, `view_home.xml`, `view_adblock_panel.xml`, `item_blocked_domain.xml`) and `BlockedDomainsAdapter.kt`**

Layout hierarchy inside `activity_main.xml` matching the approved UI design:
- **Top Bar** (always visible): clickable Shield pill (`🛡️ <angka>` / `🛡️ Off`), tappable Address/Search pill (switches cleanly with inline `EditText` + IME `ACTION_GO` when editing), Reload/Stop button (`↻` / `✕`).
- **Thin Progress Bar** directly below Top Bar.
- **Center Content Container** holding:
  - `org.mozilla.geckoview.GeckoView` (visible when `BROWSING` and panel closed),
  - `<include layout="@layout/view_home" />` (visible when `HOME` and panel closed),
  - `<include layout="@layout/view_adblock_panel" />` (visible as non-destructive overlay when `isAdBlockPanelOpen == true`, showing: switch `AdBlock Offline + Online`, live counter, RecyclerView top blocked domains from RAM, filter status `"<count> domain • Sumber: <sourceLabel>"` + update date, `Perbarui Filter` button with progress indicator + status message, and privacy badges `Recent Apps: Tersembunyi` & `Mode: Private Gecko`).
- **Bottom Bar** (always visible, 4 buttons): `←` | `→` | `🛡️ On/Off` | `🗑️ Reset`.

- [ ] **Step 3: Implement `MainActivity.kt` wiring GeckoView, delegates, downloader chooser, and cleanup**

Wire:
- `window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)` before `setContentView`.
- Start `SessionCleanupService` (`startService`) so swipe-away from Recent Apps triggers `onTaskRemoved`.
- Read initial bundled `filter_meta.json` from `assets/adblock_ext/filter_meta.json` combined with `FilterStore.readMetadata(...)` to initialize `BrowserController`.
- Create single private `GeckoSession` (`usePrivateMode(true).useTrackingProtection(true)`), attach `ProgressDelegate`, `NavigationDelegate` (`onLoadRequest` -> `NavigationPolicy.evaluate`: `AllowInSession` allows, `LoadFallbackInSession` loads fallback URL in same session & denies original, `ConfirmExternalApp` shows confirmation dialog `"Buka tautan di aplikasi lain?"` before `ACTION_VIEW`, `Block` denies silently; `onNewSession` -> load URI in same session and return `GeckoResult.fromValue(null)`), `PermissionDelegate` (auto-deny `onAndroidPermissionsRequest` via `callback.reject()` and `onContentPermissionRequest` returning `VALUE_DENY`), and `ContentDelegate` (`onExternalResponse`: ALWAYS `response.body?.close()`, parse via `DownloadHandoff.fromResponse`, show Material confirmation dialog with **Buka di Pengunduh Eksternal** -> `Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(req.url), req.mimeType ?: "*/*"), ...)` catching `ActivityNotFoundException` to show a friendly toast).
- Wire Back button (`OnBackPressedDispatcher`) using `controller.onBackPressedOnWeb(...)` -> `BackOutcome`: `CLOSE_PANEL` closes panel, `WEB_GO_BACK` calls `session.goBack()`, `RETURN_HOME` clears active page back to `HOME`, `EXIT_APP` calls `GeckoRuntimeProvider.clearAllEphemeralData` and finishes (`onDestroy` when `isFinishing` also invokes `clearAllEphemeralData` and stops `SessionCleanupService`).
- Wire `🗑️ Reset`: close current `GeckoSession`, call `GeckoRuntimeProvider.clearAllEphemeralData`, clear `AdBlockExtensionBridge.resetStats()`, open a fresh private `GeckoSession`, call `controller.onResetSession()`, and show toast `"Sesi, cookie & histori terhapus"`.
- Wire `🛡️ On/Off`: toggle `controller.toggleAdBlock()`, push `bridge.setEnabled(enabled)`, and if `BROWSING`, `session.reload()`.
- Wire `Perbarui Filter`: run `FilterUpdater.updateFromOfficialSources()` on `lifecycleScope` (`Dispatchers.IO`), on `Success` call `bridge.syncStoredFilters()` and reload if `BROWSING`.

- [ ] **Step 4: Build debug APK and verify tests + manifest/APK metadata**

Run:
```bash
cd /home/antigravity/privagecko
./gradlew :app:testDebugUnitTest :app:assembleDebug
/opt/android-sdk/build-tools/35.0.0/aapt2 dump badging app/build/outputs/apk/debug/app-debug.apk | grep -E "package:|native-code:|uses-permission:|launchable-activity:"
```
Expected: `BUILD SUCCESSFUL`, all unit tests pass, `native-code: 'arm64-v8a'`, ONLY `INTERNET` and `ACCESS_NETWORK_STATE` permissions, launchable activity `id.privagecko.browser.ui.MainActivity`.

- [ ] **Step 5: Commit**

```bash
cd /home/antigravity/privagecko
git add app/src/main/
git commit -m "feat(ui): build Material 3 minimalist UI and MainActivity GeckoView integration"
```

---

### Task 8: Release Signing, Full Verification & Public GitHub Release Publication

**Files:**
- Modify: `/home/antigravity/privagecko/app/build.gradle.kts` (configure `signingConfigs.create("release")` reading `PRIVAGECKO_KEYSTORE_PATH` / `STORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD` env vars or gitignored `keystore.properties`, `isDebuggable = false`, `isMinifyEnabled = false`)
- Modify: `/home/antigravity/privagecko/README.md` (add Indonesian feature overview, install notes, build steps, and credits)
- Local secret outside repo: `/home/antigravity/.android/privagecko-release.jks`

**Interfaces:**
- Consumes: Complete PrivaGecko codebase (Tasks 1–7).
- Produces:
  - Verified signed release APK (`app/build/outputs/apk/release/app-release.apk`) validated via `apksigner verify` and `aapt2`.
  - Public GitHub repo `https://github.com/<owner>/privagecko` + GitHub Release `v0.1.0` attaching `PrivaGecko-v0.1.0-arm64-v8a.apk`.
  - User-facing `.url.json` bookmark pointing to the GitHub Release URL.

- [ ] **Step 1: Generate external release signing keystore and wire `signingConfigs` in `app/build.gradle.kts`**

Generate an RSA 2048-bit PKCS12 keystore at `/home/antigravity/.android/privagecko-release.jks` using `keytool` (random password stored in gitignored `keystore.properties` or passed via env vars during build — NEVER committed). Configure `buildTypes.release` in `app/build.gradle.kts` (`isDebuggable = false`, `isMinifyEnabled = false`, `signingConfig = signingConfigs.getByName("release")` when keystore properties/env are present).

- [ ] **Step 2: Run full verification suite & release build**

Run:
```bash
cd /home/antigravity/privagecko
python3 -m unittest scripts/test_build_filters.py -v
node --test scripts/test_webext_matcher.mjs
./gradlew :app:testReleaseUnitTest :app:assembleRelease
/opt/android-sdk/build-tools/35.0.0/apksigner verify --verbose --print-certs app/build/outputs/apk/release/app-release.apk
/opt/android-sdk/build-tools/35.0.0/aapt2 dump badging app/build/outputs/apk/release/app-release.apk | grep -E "package:|native-code:|uses-permission:|launchable-activity:|application-debuggable"
unzip -l app/build/outputs/apk/release/app-release.apk | grep "assets/adblock_ext/"
```
Expected:
- All Python, Node.js, and Gradle release unit tests PASS.
- `apksigner verify` outputs `Verifies` (v2/v3 signatures OK).
- `aapt2 dump badging` confirms `id.privagecko.browser`, `native-code: 'arm64-v8a'`, NO `application-debuggable`, ONLY `INTERNET` + `ACCESS_NETWORK_STATE`.
- `assets/adblock_ext/filters.txt.gz`, `allowlist.txt`, `background.html`, `background.js`, `matcher.js`, and `manifest.json` are present inside the release APK.

- [ ] **Step 3: Audit git hygiene before creating public repo**

Run:
```bash
cd /home/antigravity/privagecko
git status --ignored
git log --stat -n 10
```
Confirm zero `.jks`, `.keystore`, `keystore.properties`, or `.apk` files are tracked or staged in git. Commit final `app/build.gradle.kts` and `README.md` changes cleanly.

- [ ] **Step 4: Create public GitHub repository, push `main`, and publish GitHub Release `v0.1.0`**

1. Use `create_github_repository` (`name = "privagecko"`, `private = false`, `description = "Browser Android privasi ringan berbasis Mozilla GeckoView dengan sesi sementara dan AdBlock Hybrid (AdGuard + ABPindo)"`).
2. Add remote `origin`, push `main` (`git push -u origin main`).
3. Copy `app/build/outputs/apk/release/app-release.apk` to `/tmp/PrivaGecko-v0.1.0-arm64-v8a.apk` and publish release:
   `gh release create v0.1.0 /tmp/PrivaGecko-v0.1.0-arm64-v8a.apk --title "PrivaGecko v0.1.0 (arm64-v8a)" --notes "..."`
4. Verify asset appears via `gh release view v0.1.0` and create a `UserFacing: true` `.url.json` bookmark artifact for the release URL so the user can open and download the APK directly on their phone.
