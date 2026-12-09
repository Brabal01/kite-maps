# Aurora Kite iOS — final working state (Stages A–H)

Branch: `feature/aurora-ios`
Final code tree before the Stage H docs commit: **`aad6e91`** (`Stage G: Photo 6 clearances, coalesced map renders and English default`)
Stage H updates this document, runs the final local suite and prepares the single **Fast IPA** workflow for the exact final SHA.

Post-Stage-H MHD follow-up: **`b771e10`**, **`6fb9643`**.
Device-only Fast IPA prep: **`6d053ea`** plus the local Stage B commit (pre-push).

This file separates **implemented**, **verified locally/live**, and **pending on Xcode / physical iPhone 14**. No device result is claimed without a device run.

## Current field-QA cycle (Stages A–G)

Origin baseline: **`f0097098811ce59637732ca927681db08c9128a4`**. All commits below are on `feature/aurora-ios` and are un-pushed at Checkpoint H.

| Stage | Commit | Verified outcome |
|---|---|---|
| **A** | `9326f97` | Live vehicle bbox/422 isolation; one rejected cell cannot discard working cells. |
| **B** | `57a7057` | GPS freshness/provenance/status kept honest; stale cache never presented as live. |
| **C** | `c7bdc5f` | Explicit transit lines, earlier stops, clean trip details, provider colours and Auto board merge. |
| **D** | `76504a0` | Native route casings, walking geometry, timing and route-fidelity audit. |
| **E** | `fe4de00` | Directional STOP signs, pedestrian/level crossings, bidirectional limit previews. |
| **F** | `b74a85b` | Explicit in-navigation alternatives with snapshotted origin, all pending stops, stale-request gating and atomic `Navigator.adopt`. |
| **G** | `aad6e91` | Photo 6 label suppression/wrapping/bottom-cluster clearance; coalesced MapLibre/Apple render inputs; English default on a Czech phone with explicit Czech choice; 509 JVM tests. |
| **H** | this docs/CI commit | Final documentation, local verification and pre-push audit; no push yet. |

Pre-stage device work in the same range: `b771e10`, `6fb9643` (MHD polling/Czech pairing), `6d053ea` (device-only shared framework), `d319ac2` (Fast IPA verification).

### Field-QA verification evidence

- Core JVM suite: **50 suites, 509 tests, 0 failures, 0 errors, 0 skipped**.
- iOS simulator Kotlin compile: **BUILD SUCCESSFUL**.
- Swift syntax: **`swiftc -parse` OK** (syntax only; Xcode not available on this Windows host).
- Dense MapLibre/Apple overlay proof: **2,000 owned lines × 200 unchanged frames → 0 overlay mutations**, 566 ms total (~2.8 ms per unchanged diff pass) in the local core benchmark.
- Workflow still uses `macos-26-intel`, `timeout-minutes: 360`, `.github/ios/shared-app.sh device`, a single-slice `ios-arm64` Release XCFramework, XcodeGen + Release arm64 build, ad-hoc deep strict signing, IPA integrity checks and `Aurora-Kite-iOS-Fast` upload.
- Last recorded live Oběhy probe: **2026-12-08 22:49:22 Europe/Prague (21:49:22 UTC)**, Prague cell `14.25,50,14.5,50.25` = **473 raw / 283 fresh** and Olomouc cell `17.25,49.5,17.5,49.75` = **29 raw / 26 fresh**. This is provider evidence, not an iPhone rendering claim; the Stage H run did not repeat the live probe.

**Verified locally/live vs pending:** the JVM counts, Kotlin compile, Swift syntax, Bash syntax, YAML parse, `git diff --check`, dense-overlay benchmark and recorded provider responses are verified. Xcode Release/MapKit runtime, physical iPhone 14 frame times, install/SideStore run, screenshots and live-device Layer/alternative/STOP/crossing/speed-preview interactions remain pending.

## Earlier stage ledger (pre-field-QA)

| Stage | Commit(s) | Completed work |
|---|---|---|
| **A** | `fdc7bc1`, `e5ed2b3` | Removed the MapKit swipe crash path: per-level `.aboveLabels` checks, detach-before-insert ordering, and `MapOverlayPlanner` as the single overlay plan. |
| **B** | `cb448c2` | Navigation POI tap and long-press **Add stop**; unified `GpsStatusRules` removes Photo 7 dual banners; `LaneGuidance` keeps straight-ahead lanes. |
| **C** | `f7aa28e` | Apple `systemBlue` light/dark route token; shared `RouteLineScale` width curve and zoom coalescing; explicit `MKDirections` provider with `RouteGeometry`; symmetric From/To, map picker and swap revisions. |
| **B.1** | `d6c6875`, `bbb125e` | `CameraIntentGate`, `RouteTracker` outlier guard, `PuckMotion` braking damping and late off-route stop, `RouteEstimation` turn-boundary cap, `DrivingLayout` HUD priority. |
| **D** | `d23c0a9`, `a8722e9` | Navigation-only route-bound railway crossings; saltire icon parity removed the Photo 1 walking figure; startup Favorites sheet removed; live-height progressive sheets. |
| **B.1.6 (+ B.1.2)** | `0e2dfdf` | WALK/MHD pedestrian thresholds in `NavMotion`; unresolved-deviation `ReroutePolicy`; separate DRIVE and WALK replay tests. |
| **E** | `d65f138`, `ecfa5ee` | Aurora Layers sheet with expandable MHD three-card strip; all-off default transit mode filter bar; Photo 2 `TIMETABLE`/`NONE` spiderweb chord rejection, 500 m urban split and stable per-part overlay keys. |
| **F** | `7e90d6f` | Modern Aurora Settings across all subpages; shared `FeatureRole`/`FeatureIcons` parity with Layers; 50-key preference contract and CZ/EN hierarchy. |
| **B.2** | `b96c65a` | B.2.1 outlier rejection before arrival/watchdog/speed state; B.2.2 `RerouteToken` protects `addStop`/`stops`; B.2.3 `ReturnToRoutePolicy` stops WALK 20–39 m cooldown spam. Measured JVM callback timing: 0 ms confirmation→dispatch, 1 ms response→handoff. Apple `MKDirections` step polylines + Czech maneuvers; `enforceOverlayOrder` fast path. |
| **G** | `df2376e` | Oběhy live vehicle pipeline audit and live Prague/Olomouc probe with Europe/Prague timestamps and counts; Automatic Oběhy/Transitous capability combination; exact pairing; zero fake live markers for scheduled FlixBus. |
| **H** | this docs commit | Final documentation, local suite, branch push and single Fast IPA trigger. Workflow left untouched: `timeout-minutes: 360`, runner `macos-26-intel`. |
| **MHD follow-up** | `b771e10`, `6fb9643` | Stationary-map live-vehicle TTL refresh (the 30 s tick runs the real load path) with layer-off/in-flight stale-answer protection; reliably paired Oběhy↔Transitous map-stop boards using exact identity or tight Czech-normalized name/distance/mode matching plus `/journeys/enrich` MOTIS→`jdf:trip` dedupe. **Historical checkpoint: 50 suites / 448 JVM tests; final Stage G/H count: 509.** |
| **Device-only Fast IPA** | `6d053ea`, this Stage B commit | `.github/ios/shared-app.sh device` links only `:shared:linkReleaseFrameworkIosArm64` into a single-slice `KiteShared.xcframework`; Fast IPA verifies the `ios-arm64` slice, checks the widget `.appex`, and records the device-only build in `DEVICE-TEST-BUILD.txt`. |

## Final local verification

| Check | Result |
|---|---|
| `.\gradlew.bat --no-daemon -PcoreOnly :core:jvmTest --rerun-tasks` | **50 suites, 509 tests, 0 failures, 0 errors, 0 skipped** |
| Dense unchanged-overlay proof (core JVM) | **2,000 lines × 200 frames → 0 mutations, 566 ms** |
| `.\gradlew.bat --no-daemon -PnoAndroid :shared:compileKotlinIosSimulatorArm64` | **BUILD SUCCESSFUL** |
| `swiftc -parse App/Sources/AppleMapHost.swift App/Sources/AppleDirectionsHost.swift App/Sources/KiteApp.swift` | **swift parse OK** (syntax only) |
| `bash -n .github/ios/shared-app.sh` | **OK** (Git Bash 5.3.15) |
| `.github/workflows/fast-ipa.yml` YAML parse | **OK** |
| `git diff --check` | **clean** (only Git LF/CRLF notices) |
| Swift/Xcode/MapKit runtime | not available on this Windows host |
| Android SDK build | not run; this branch targets iOS |
| Fast IPA | starts from the final push for the exact SHA; no manual duplicate dispatch |

## Requirement matrix #1–#14

| # | Status | Code / automated evidence | Apple Maps | MHD / transit | Physical iPhone 14 |
|---|---|---|---|---|---|
| **1** | done | Positive camera classification, ALPR/section handling, cache invalidation; `CameraTests`, `AuroraStageACameraSignalTests` | Shared camera store → stable annotations; compile passed | — | Recheck Hodolany/Holičky and one good area; no false speed warning |
| **2** | done | Viewport-before-cap signals, stable ids, zoom density; `SignalTests`, `AuroraStageACameraSignalTests` | Differential native annotations; compile passed | — | Five viewports with/without route; count changes only with data/zoom |
| **2.1** | done | Route-relevant signals; opposite/side branches excluded; `SignalTests`, `AuroraStageACameraSignalTests` | Same shared selection; compile passed | — | Junction, parallel road, overpass, self-crossing |
| **2.2** | done | Signal/maneuver/lane association only with provider data; `ValhallaRoutingTests`, `StepFillTests` | Shared model; compile passed | — | Two close maneuvers, split road, roundabout |
| **3** | done | Independent Lines/Stops/Live vehicles; shared geometry and colours; `AuroraStageBTransitTests`, `TransitDetailTests` | Shared snapshot overlays; compile passed | MapLibre regression path; compile passed | Live line/zoom/theme; no long straight branch connector |
| **4** | done; live HTTP checked | Exact provider stop/board/trip + ordered stops + service day; `AuroraStageBTransitTests`, `TransitDetailTests` | Shared stop/service snapshot; compile passed | Oběhy live stops/vehicles observed | Board → whole trip → back; two directions |
| **5** | done | WALK → WAIT → RIDE → ALIGHT → WALK/transfer; early exit; no timetable as live; `AuroraStageCTransitNavigationTests` | Active route/current-next stops/matching fresh vehicle; compile passed | Oběhy trip identity | Real walk/ride/alight, background, map switch |
| **6** | done | Valhalla lanes, roundabout exits, no invented lane data; `ValhallaRoutingTests`, `RoundaboutTests` | Shared maneuver state; compile passed | — | Split road, roundabout, unknown direction |
| **7** | done | Aurora transit alternatives, totals, transfers, line chips, Start; `FasterRoutesTests`, `AuroraStageCTransitNavigationTests` | Shared Compose card; compile passed | Same shared route | Two-line journey, switch identity, light/dark |
| **7.1** | done; live HTTP checked | Automatic/Oběhy/Transitous source identity; exact trip id, no line-name pairing; Stage G tests | Shared source labels | Oběhy + Transitous capability split | Switch source; old in-flight answer cannot replace chosen trip |
| **8** | done | Fresh recenter, last-known labels, pan cancellation, background/approximate permission; `AuroraStageDLocationAndFramingTests`, `AuroraGpsStageATests` | Native last-known dot/camera intent; compile passed | — | Long pan → one tap; last-known then fresh |
| **9** | done | First-valid long press, one pin, duplicate suppression, POI/pinch/pan preserved; `MapPressGate`, Stage D tests | Swift recognizer source reviewed; compile passed | — | First gesture from empty map; release tap must not close pin |
| **10** | done | Whole route/waypoints/all MHD legs, measured insets, generation-keyed fit; Stage D tests | Native `setVisibleMapRect`; compile passed | Two-line journey fit | Photo-4 route, waypoint, pan/rotation/variant |
| **11** | done | Four detents, live-height reveal, nested scroll, key action; `AuroraStageELayoutAndSearchTests` | Shared Compose sheet; compile passed | — | Five drags, safe area, rotation/keyboard |
| **12** | done | `CLHeading` short-arc smoothing, quality opacity, map transform; `AuroraStageELayoutAndSearchTests` | Native heading/cone; compile passed | — | Standing compass, poor accuracy, 3D browse |
| **13** | done | Saved pins Home/Work/Parking/Saved, dedup, viewport before cap; `AuroraStageELayoutAndSearchTests` | Far dots/near native pins; compile passed | — | Three zooms, tap, both themes |
| **14** | done | Search-here threshold, viewport query, cancellation, layer dim/restore; `AuroraStageELayoutAndSearchTests`, `SearchTests` | Snapshot hides distractions; compile passed | — | Pan after query, one tap, no request per pan |

## Live transit evidence

**Recorded 2026-12-08 22:49:22 Europe/Prague (21:49:22 UTC), services running.** These are provider responses, not proof of iPhone rendering.

| Pipeline / cell | Prague `14.25,50,14.5,50.25` | Olomouc `17.25,49.5,17.5,49.75` |
|---|---:|---:|
| HTTP / raw API | 200 / 473 | 200 / 29 |
| Valid id + coords + timestamp | 473 | 29 |
| Unique cache rows | 473 | 29 |
| Viewport + transit type | 473 | 29 |
| Fresh ≤45 s | 283 | 26 |
| Stale 45 s–5 min | 159 | 3 |
| Expired >5 min, dropped | 31 | 0 |
| Fresh annotation pins | 283 | 26 |

Prague modes included tram, bus, trolleybus, metro and rail; Olomouc bus, tram and rail. `running`, `positioning` and `layover` states were present. Counts move with live service; the 22:35 probe had 501/29 rows. Empty late-night answers are not treated as missing coverage.

Stage G live pipeline fixes:

- Automatic and manual Oběhy both activate live vehicles inside Czechia.
- Coordinates and position timestamps are validated before caching.
- Aligned 1°/½°/¼° cells, `west,south,east,north` bbox order, 45 s fresh / 5 min stale TTL.
- Snapshot is filtered by viewport and mode; only verified fresh positions become pins.
- Active ride keeps polling; stale rows remain status-only; off/out-of-coverage/empty/error are distinct.
- Apple annotation lifecycle, `transitVehicleVersion` and hit testing were audited; the shared fresh snapshot is rendered.

## What is verified locally vs. pending

**Verified locally on this Windows host:**

- 50 suites / 509 core tests, zero failures.
- Dense unchanged-overlay proof: 2,000 lines × 200 frames → 0 mutations, 566 ms.
- Shared Kotlin iOS simulator compilation.
- Swift syntax parse.
- `bash -n .github/ios/shared-app.sh`, YAML parse of `.github/workflows/fast-ipa.yml`, and `git diff --check`.
- `device` mode dry-run: `:shared:linkReleaseFrameworkIosArm64` only; no simulator Release link.
- Live HTTP probes of Oběhy Prague and Olomouc, including positive vehicle counts, aligned cells and provider health.
- B.2 JVM callback seam: 0 ms confirmation→dispatch, 140 ms simulated provider, 1 ms response→handoff.
- Fast workflow inspection: `macos-26-intel`, `timeout-minutes: 360`; device-only framework step added.

**Pending Xcode / physical iPhone 14:**

- LiveContainer swipe crash test (Stage A).
- Three-zoom Apple blue route width and reference check (Stage C).
- 60 Hz braking-stop check and DRIVE/WALK + MHD pedestrian leg on device (B.1/B.1.6/B.2).
- Photo 1/2/7 visual checks (rail saltire, transit spiderweb, dual GPS banners).
- Progressive sheet drags (Stage D), large text, rotation, safe areas.
- Light/dark Settings screenshots for main, Map and Public transport subpages (Stage F).
- Live Oběhy vehicle pins, stale/empty/error states and tap detail on Apple MapKit (Stage G historical fix).
- Apple `MKDirections` step geometry, Czech left/roundabout instructions and dense-MHD `enforceOverlayOrder` performance.
- Directional STOP signs, pedestrian/level crossings and bidirectional speed-limit previews on both renderers (Stage E).
- Manual alternative-routes panel, overlays, stale-answer gating and atomic adoption (Stage F).
- Photo 6 preview/arrival wrapping, bottom-cluster clearances, English-on-Czech-system and explicit Czech choice (Stage G).
- Physical iPhone 14 render-frame/dropped-frame capture and live request counts for Layers, mode taps and dense viewports.
- Final Fast IPA install and `DEVICE-TEST-BUILD.txt` SHA check.

## Fast IPA workflow

`.github/workflows/fast-ipa.yml` now builds the shared framework device-only:

- job `fast-ipa` still runs on **`macos-26-intel`** with **`timeout-minutes: 360`**;
- the shared step is `.github/ios/shared-app.sh device` (`:shared:linkReleaseFrameworkIosArm64`, single-slice `KiteShared.xcframework`);
- a `plistlib` check asserts one `ios-arm64` slice, `SupportedPlatform=ios`, `SupportedArchitectures=["arm64"]`, no `SupportedPlatformVariant`, and an existing framework/binary before XcodeGen;
- core JVM tests, unsigned iOS arm64 Release, widget embedding, ad-hoc signing, IPA integrity, and `Aurora-Kite-iOS-Fast` upload remain.

Pushing `feature/aurora-ios` triggers the one Fast IPA run automatically for the final SHA. No Android workflow, Full Verification or merge is triggered or requested.

## iPhone 14 checklist

1. Install the final `Aurora-Kite-iOS-Fast.ipa`; compare `DEVICE-TEST-BUILD.txt` SHA with the pushed commit.
2. Stage A: live-container swipe, map configuration switch, dense overlays.
3. Stage C: three route zooms, light/dark `systemBlue`, From/To swap and map picker.
4. B.1/B.1.6/B.2: DRIVE braking stop, WALK and MHD pedestrian leg, genuine arrival after an outlier, reroute/add-stop race, WALK 20–39 m cooldown.
5. Photos 1/2/7: rail saltire, no transit spiderweb, single GPS banner.
6. D/F: progressive sheets, all Settings subpages in light/dark, large text and VoiceOver.
7. G: live Prague/Olomouc pins, source/age detail, stale/empty/error/out-of-coverage states.
