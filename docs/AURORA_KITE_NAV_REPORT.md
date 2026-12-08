# Aurora Kite iOS — navigation and transit report

Branch: `feature/aurora-ios`
Final code tree before the Stage H docs commit: **`df2376e`**
Stage H: final local verification, documentation and push to trigger the single Fast IPA workflow for the exact final SHA.

Post-Stage-H MHD follow-up: **`b771e10`**, **`6fb9643`**. Device-only Fast IPA prep: **`6d053ea`** plus the local Stage B commit (pre-push).

This report separates **implemented**, **verified locally or against a live source**, and **pending on Swift/Xcode / physical iPhone 14**. It does not claim a device result that was not run.

## Stage ledger

| Stage | Commit(s) | Navigation / transit outcome |
|---|---|---|
| **A** | `fdc7bc1`, `e5ed2b3` | Removed the MapKit swipe crash path; per-level `.aboveLabels` membership checks, detach-before-insert and `MapOverlayPlanner`. |
| **B** | `cb448c2` | Navigation POI tap and long-press **Add stop**; unified `GpsStatusRules` removes Photo 7 dual banners; `LaneGuidance` keeps straight-ahead lanes. |
| **C** | `f7aa28e` | Apple `systemBlue` light/dark token; shared `RouteLineScale` curve and zoom coalescing; `MKDirections` provider with `RouteGeometry`; symmetric From/To, map picker and swap revisions. |
| **B.1** | `d6c6875`, `bbb125e` | `CameraIntentGate`; `RouteTracker` outlier guard; `PuckMotion` braking damping and late off-route stop; `RouteEstimation` turn-boundary cap; `DrivingLayout` HUD priority. |
| **D** | `d23c0a9`, `a8722e9` | Route-bound railway crossings only during active navigation; saltire parity removes the Photo 1 walking figure; startup Favorites sheet removed; live-height progressive sheets. |
| **B.1.6 (+ B.1.2)** | `0e2dfdf` | WALK/MHD pedestrian thresholds in `NavMotion`; unresolved-deviation `ReroutePolicy`; separate DRIVE and WALK replay tests. |
| **E** | `d65f138`, `ecfa5ee` | Aurora Layers sheet, expandable MHD Lines/Live/Stops cards, all-off default mode filter. Photo 2 `TIMETABLE`/`NONE` chords are rejected, urban shapes split at 500 m and per-part overlay keys are stable. |
| **F** | `7e90d6f` | Aurora Settings across all subpages; shared `FeatureRole`/`FeatureIcons` parity with Layers; 50-key preference contract. |
| **B.2** | `b96c65a` | B.2.1 outlier cannot arrive/move watchdog/speed; B.2.2 `RerouteToken` protects `addStop`/`stops`; B.2.3 `ReturnToRoutePolicy` ends WALK 20–39 m cooldown spam. JVM timing: 0 ms dispatch and 1 ms handoff around a 140 ms fake provider. Apple step polylines and Czech maneuvers; `enforceOverlayOrder` fast path. |
| **G** | `df2376e` | Oběhy live vehicle pipeline audit and live Prague/Olomouc probe; Automatic Oběhy/Transitous capability split; exact pairing; scheduled FlixBus can never become a live marker. |
| **H** | this docs commit | Final docs, local suite and push for the one Fast IPA build. Workflow unchanged: `macos-26-intel`, `timeout-minutes: 360`. |
| **MHD follow-up** | `b771e10`, `6fb9643` | Stationary live-vehicle polling now fetches expired aligned cells; layer-off and slow responses cannot repopulate or overlap. Oběhy↔Transitous map-stop boards pair by exact identity or tight Czech-normalized name/distance/mode matching, and `/journeys/enrich` resolves MOTIS trips to exact `jdf:trip` ids before merge. **50 suites / 448 JVM tests.** |
| **Device-only Fast IPA** | `6d053ea`, this Stage B commit | `shared-app.sh device` links only `:shared:linkReleaseFrameworkIosArm64` into a single-slice `KiteShared.xcframework`; Fast IPA verifies the `ios-arm64` slice and widget `.appex` before packaging. |

## Final local verification

| Check | Result |
|---|---|
| `.\gradlew.bat --no-daemon -PcoreOnly :core:jvmTest --rerun-tasks` | **50 suites, 448 tests, 0 failures, 0 errors, 0 skipped** |
| `.\gradlew.bat --no-daemon -PnoAndroid :shared:compileKotlinIosSimulatorArm64` | **BUILD SUCCESSFUL** |
| `swiftc -parse App/Sources/AppleMapHost.swift App/Sources/AppleDirectionsHost.swift App/Sources/KiteApp.swift` | **swift parse OK** (syntax only) |
| `bash -n .github/ios/shared-app.sh` | **OK** (Git Bash 5.3.15) |
| `.github/workflows/fast-ipa.yml` YAML parse | **OK** |
| `git diff --check` | **clean** (only Git LF/CRLF notices) |
| Xcode Release / MapKit runtime / iPhone 14 | pending |
| Android build | not run; iOS target |
| Fast IPA | triggered by the final push; no duplicate manual dispatch |

## Navigation behaviour

### Route and camera

- One shared route geometry pipeline for Apple Maps and MapLibre; Apple `MKDirections` remains an explicit provider, never silently mixed with Valhalla/OSRM steps.
- `RouteLineScale` keeps the same blue curve across zoom levels; the Apple light/dark token is `systemBlue`-based.
- From/To editing is symmetric, supports map picking, and uses a swap revision so a late answer cannot overwrite a newer swap.
- Whole-route fitting includes waypoints and all MHD legs, measured insets and generation-keyed cancellation.

### GPS and movement

- `GpsStatusRules` is the single source for status banners; Photo 7's duplicate banners cannot recur.
- `RouteTracker` rejects a single implausible route jump; B.2.1 now stops that outlier before it can move the watchdog, speed/braking state, stopped timer, arrival or reroute state.
- Estimated positions while GPS is lost may move/speak the arrow but cannot confirm arrival or a route deviation.
- `PuckMotion` braking damping and late off-route stop preserve the B.1 braking-stop behaviour; `RouteEstimation` clamps at a turn boundary.
- `CameraIntentGate` preserves the user's last manual camera intent across late fits and route changes.

### Rerouting

- `ReroutePolicy` throttles only the same unresolved deviation; a confirmed return or adopted route resolves it.
- B.2.2 captures request number, route generation and stops snapshot. A late response cannot overwrite a newer `addStop`, faster route or ended navigation, and cannot clear a newer in-flight request.
- B.2.3 `ReturnToRoutePolicy` never uses the car's 40 m join threshold for walking; WALK 20–39 m off-route samples after a failed provider keep the cooldown, while a confirmed return permits a new departure immediately.
- The JVM callback seam measured: off-route confirmation from three 1 Hz samples, **0 ms confirmation→dispatch**, **140 ms fake-provider latency**, **1 ms response→handoff**.

### Railway crossings and sheets

- Railway crossings are route-bound and shown only during active navigation; they disappear after passing or rerouting.
- The crossing saltire is shared between renderers and does not reuse the Photo 1 walking figure.
- Startup Favorites/recents sheet is removed; saved places remain in the Saved tab.
- Progressive sheets follow live height, reveal content during drags, clip correctly and preserve safe-area/tab-bar layout.

## Transit behaviour

- Three independent active layers: **Lines**, **Stops**, **Live vehicles**; Layers has one expandable MHD row with independent cards.
- Mode filter defaults all-off; Tram/Bus/Trolleybus/Metro/Train/Coach/Ferry chips are additive and reversible. Empty filter means no restriction.
- Lines and stops follow the filter. When Lines is on with a filter and Stops is off, city zoom shows stops belonging to the selected lines without flipping the Stops switch.
- Photo 2: `TIMETABLE`/`NONE` shapes are never drawn as straight stop chords; `ROUTED` urban geometry splits at 500 m, long-distance at 1.5 km, and Apple/MapLibre use stable per-part keys.
- Automatic source: inside Czechia Oběhy supplies stops, boards, exact-trip enrichment and live positions; Transitous remains the A→B planner and the source for services absent from Oběhy. Outside Czechia Transitous is used. Manual choices remain manual.
- Exact itinerary enrichment matches only `trip_id`; line names are never an identity. Boards merge exact provider/service/trip rows, retain unpaired FlixBus rows, and sort parallel/midnight departures.
- A stationary map still refetches live positions after the 45 s cell TTL. Turning the layer off cancels the timer and in-flight request; late or slow answers cannot repopulate the layer or overlap a newer cycle.
- Map-tapped stops in Automatic mode supplement the board only after reliable provider pairing: exact stop/parent/code first, otherwise a unique normalized name at ≤35 m with compatible modes. Czech municipality prefixes/abbreviations are normalized, and ambiguous candidates never merge.
- Transitous supplement trips are resolved through `/journeys/enrich` to exact `(jdf:trip, serviceDate)` identities before merge; unresolved rows such as FlixBus stay separate.
- A live marker requires a verified fresh position. Scheduled/timetable services, including FlixBus, never produce a marker. Vehicle detail exposes line, headsign, source and position age.
- Distinct states: off, no Transitous live feed, outside Oběhy coverage, empty viewport, stale-only, HTTP 422/429/error. Cached valid rows survive one source/request failure.

## Live source evidence

**Recorded 2026-12-08 22:49:22 Europe/Prague (21:49:22 UTC), services running.** Provider data only; not proof of iPhone rendering.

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

Modes seen: Prague tram, bus, trolleybus, metro, rail; Olomouc bus, tram, rail. States included `running`, `positioning` and `layover`. The earlier 22:35 probe had 501/29 rows; live counts naturally move. An empty late-night answer is a valid empty state, not evidence of missing coverage. Transitous has no public live-vehicle feed (404), so no timetable is relabelled live.

## Apple Maps / MapLibre parity

| Area | Apple Maps | MapLibre |
|---|---|---|
| Overlay order | `MapOverlayPlanner` + per-level `.aboveLabels` checks + detach-before-insert; fast path skips unchanged dense MHD order | Existing style source/layer order |
| Route line | `systemBlue` light/dark, shared `RouteLineScale` | Same width curve and colour tokens |
| Transit | Shared snapshot overlays/annotations, stable ids | Existing transit layers |
| Live vehicles | Shared fresh-only `transitVehicleItems`, annotation hit test, source/age detail | Same store/filter/pins |
| Panels/search | Shared Compose UI and measured map | Same Compose UI and MapLibre viewport |

## Verified locally vs. pending

**Verified locally:** all Kotlin core tests (50 suites / 448 tests), shared iOS Kotlin compile, Swift syntax parse, `bash -n .github/ios/shared-app.sh`, workflow YAML parse, `git diff --check`, device-only Gradle dry-runs, live Oběhy HTTP responses, workflow timeout/runner inspection, B.2 JVM timing seam.

**Pending Xcode / physical iPhone 14:**

- LiveContainer swipe crash test.
- Three-zoom Apple blue route width/reference.
- 60 Hz braking-stop and DRIVE/WALK + MHD pedestrian leg on device.
- Photo 1/2/7 visual checks.
- Progressive sheet drags, large text, rotation, VoiceOver.
- Light/dark Settings screenshots for main, Map and Public transport.
- Live Oběhy vehicle pins, stale/empty/error/out-of-coverage states, tap detail.
- Apple step geometry/Czech maneuvers and dense-MHD `enforceOverlayOrder` performance.
- Final Fast IPA artifact SHA and installation.

## Fast IPA workflow

`.github/workflows/fast-ipa.yml` now builds the shared framework device-only:

- runner **`macos-26-intel`** and **`timeout-minutes: 360`** unchanged;
- shared step `.github/ios/shared-app.sh device` links only `:shared:linkReleaseFrameworkIosArm64` and creates a single-slice `KiteShared.xcframework`;
- a `plistlib` check asserts one `ios-arm64` device slice (no simulator variant) and an existing framework before XcodeGen;
- core tests, unsigned iOS arm64 Release, widget `.appex` embedding check, ad-hoc signing, IPA integrity and `Aurora-Kite-iOS-Fast` upload remain.

Pushing `feature/aurora-ios` starts the single `Aurora Kite iOS Fast IPA` run for the final SHA. No Android workflow, Full Verification or merge is requested.

## iPhone 14 manual checklist

1. Install the final Fast IPA; verify `DEVICE-TEST-BUILD.txt` against the pushed SHA.
2. A: LiveContainer swipe, configuration switch and dense transit overlays.
3. C: three route zooms, light/dark blue route, From/To picker and swap.
4. B.1/B.1.6/B.2: DRIVE braking stop, WALK/MHD walk leg, outlier then genuine arrival, add-stop reroute race, WALK cooldown.
5. Photos 1/2/7: saltire, no spiderweb, one GPS banner.
6. D/F: progressive sheets and all Settings subpages in light/dark, large text and VoiceOver.
7. G: Prague/Olomouc live pins, source/age detail, stale/empty/error/outside-coverage states.
