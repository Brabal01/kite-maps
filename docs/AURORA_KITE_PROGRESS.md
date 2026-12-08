# Aurora Kite — final working state (stages A–F)

Branch: `feature/aurora-ios`. Stage commits: `eef3e1e` (A), `853d775` (B), `6f29341` (C), `a02e95d` (D), `e12e197` (E). The Stage F docs/workflow commit is the branch tip after this file was written.

**Local verification (2026-12-08, Windows host):**

- `:core:jvmTest -PcoreOnly --rerun-tasks` — **316 tests, 0 failures, 0 errors**.
- `:shared:compileKotlinIosSimulatorArm64 -PnoAndroid` — **BUILD SUCCESSFUL**.
- `git diff --check` — clean (only Git LF/CRLF notices).
- Not available locally: Swift compiler/Xcode, Apple MapKit runtime, Android SDK. Swift source was reviewed for types/API/brackets; the real Xcode build is the Fast IPA CI job on macOS.

## Status by requirement #1–#14

| # | Status | Code / automated test | Apple Maps evidence | MapLibre regression evidence | Physical iPhone 14 |
|---|---|---|---|---|---|
| **1** | code done | Positive camera classification, ALPR/section handling, cache invalidation: `CameraTests` 24, `WazeCameraTests` 8, `SurveillanceCameraTests` 2, `AuroraStageACameraSignalTests` 18 | Same `cameraItems()` store feeds `AppleMapContract`; stable-id Apple annotations; compile passed | Layer/filter/cache path in `KiteMap`; compile passed | Recheck Hodolany/Holičky and one previously good region; no false SPEED from crossings/signals; camera tap/voice |
| **2** | code done | Signal viewport-before-cap, stable ids, zoom density, differential Apple annotations: `SignalTests` 15, `AuroraStageACameraSignalTests` 18 | Apple signal snapshot and annotation lifecycle; compile passed | MapLibre signal layer, viewport/cache behavior; compile passed | Five viewports with/without route; count changes only with data/zoom; tap type/source |
| **2.1** | code done | Route-relevant signal filtering and ahead/behind/protected branches: `SignalTests`, `AuroraStageACameraSignalTests` | Apple route signal set in snapshot; compile passed | Same selection in MapLibre route layers; compile passed | Junction, parallel road, overpass and self-crossing; no opposite-direction signal |
| **2.2** | code done | Signal-to-maneuver/lane association only when provider data matches: `ValhallaRoutingTests` 7, `StepFillTests` 20 | Snapshot supplies the same route/maneuver state; compile passed | Same AppModel/state; compile passed | Two close maneuvers, split road, roundabout; no lane hint without data |
| **3** | code done | Independent Lines / Stops / Live vehicles switches; shared transit geometry, colours, `routeType`/trolleybus: `AuroraStageBTransitTests` 14, `TransitTests` 3, `TransitDetailTests` 12 | Apple transit overlays and colour labels; compile passed | Existing MapLibre lines/labels; regression compile passed | Live line/zoom/theme on device; no long straight branch connector |
| **4** | code done; live HTTP checked | Provider stop, board, whole service by exact `tripId` + ordered stops + service day: `AuroraStageBTransitTests` 14, `TransitDetailTests` 12 | Apple stop pins and whole-service data from same snapshot; compile passed | MapLibre stop/line detail from same provider store; compile passed | Tap stop → board → whole trip; two variants/directions; return to same stop |
| **5** | code done | Active MHD phases, manual board/alight, early exit, live/GPS/timetable: `AuroraStageCTransitNavigationTests` 12, `TransitDetailTests` 12 | Active route, current/next stop pins, matching vehicle marker; compile passed | Same AppModel/route, MapLibre layers; compile passed | Real walk→wait→ride→alight→walk; background, map switch, early exit |
| **6** | code done | Valhalla lanes, roundabout exit count, multi-leg: `ValhallaRoutingTests` 7, `StepFillTests` 20, `RoundaboutTests` 10 | Apple lane strip uses the same manoeuvre state; compile passed | MapLibre lane strip/nav panel; compile passed | Split road, roundabout, unknown direction; lanes never from opposite traffic |
| **7** | code done | Aurora alternatives card, total duration/times, real transfers, line pictograms, sequence, Start: Stage C tests + `FasterRoutesTests` 10, `AuroraStageCTransitNavigationTests` 12 | Swift/Compose card uses shared `DirectionsState`; compile passed | Same Compose card and map route; compile passed | Two-line journey, card switch preserves identity, light/dark, large text |
| **7.1** | code done; live HTTP checked | Oběhy/Transitous source setting, exact provider trip identity, no merging by line name: `AuroraStageBTransitTests` 14, `AuroraStageCTransitNavigationTests` 12 | Apple snapshot labels/real source; compile passed | MapLibre source labels and data path; compile passed | Switch provider; old in-flight answer must not replace the chosen trip |
| **8** | code done | Fresh recenter, last-known labels, pan cancellation, background/approx permission, no stale routing origin: `AuroraStageDLocationAndFramingTests` 8, `AuroraGpsStageATests` 11, `GpsFilterTests` 8 | Apple `MKMapView` readiness, last-known dot, camera intent; compile passed | MapLibre user dot/camera path; compile passed | Long pan → one tap; last-known then fresh; background, limited GPS, map switch |
| **9** | code done | First valid long press, one pin, duplicate callback and release-tap suppression, POI/pan/pinch/measure preserved: `AuroraStageDLocationAndFramingTests` 8; `MapPressGate` | Swift recognizer: `.began`, one touch, bounds/window, dedup, tap block; source reviewed | `MapPressGate` on MapLibre click/long-click; compile passed | First gesture from empty map, after search and with panel; tap does not close pin; native POI still selectable |
| **10** | code done | Whole selected route incl. waypoints and all MHD legs, measured insets, generation/key cancellation: `AuroraStageDLocationAndFramingTests` 8 | Apple native `setVisibleMapRect` fit with edge insets; compile passed | MapLibre `MapCam.fit` with same measured insets; compile passed | Photo-4 SKIMAX STORE, route/waypoint, transit two lines, pan/rotation/variant switch |
| **11** | code done | Four panel detents (minimum/compact/medium/expanded), distinct-height filtering, direct drag, Start/Locate/rail availability: `AuroraStageELayoutAndSearchTests` 10 | Swift/Compose panel at final route preview; compile passed | Same Compose panel and measured MapLibre viewport; compile passed | Favorites/recents, plan, results, place, line and waypoints; safe area/tab bar, rotation/keyboard |
| **12** | code done | `CLHeading`, 359°→1° short-arc smoothing, quality opacity, map-rotation transform, nav arrow unchanged: `AuroraStageELayoutAndSearchTests` 10 | `CLHeading` delegate, Apple user cone and camera-heading transform; iOS Kotlin compile passed | MapLibre `me-cone` layer with map-rotation alignment; compile passed | Standing compass, poor accuracy, rotated map, 3D browse, navigation arrow |
| **13** | code done | Saved pins priority, dedup, viewport-before-cap, far dots/near pins: `AuroraStageELayoutAndSearchTests` 10 | Apple `saved-dot` at far zoom and native markers near; compile passed | MapLibre `vela-mine` far/near styling from the same local settings; compile passed | Three zooms, light/dark, tap, Home/Work/Saved, Apple ↔ MapLibre switch |
| **14** | code done | Search-here threshold, current-viewport query, request cancellation, layer dim/restore, nav exception: `AuroraStageELayoutAndSearchTests` 10, `SearchTests` 2, `SearchParserTests` 5 | Apple snapshot omits distraction pins while searching; compile passed | MapLibre hides camera/signal/Waze layers while searching; compile passed | Pan after confirmed query, one tap; no request per pan; layer restore; search during guidance stays nav-safe |

### Live transit evidence actually observed

Observed from this Windows host on **2026-12-08 at 07:12 Europe/Prague (CET, UTC+1)**, morning peak, services operating:

| Source / cell | Response | Context / sample |
|---|---|---|
| Oběhy `/status` | HTTP 200; release `20261207T042434Z-b7db6e23559c`, generated `2026-12-08T07:12:29.011741+01:00`, activated `2026-12-07T06:51:39+01:00`, realtime sources 9 (Arriva, DPMD, DÚK, IDS JMK, IDSOK, IREDO, MPVnet, PID, Správa železnic), `realtime_at 07:12:43+01:00` | Source healthy during morning peak |
| Oběhy Prague `14.25,50,14.5,50.25` | HTTP 200; **1350 vehicles**; tram 361, bus 813, trolleybus 45, metro 90, rail 37, water 2; running 1034, positioning 306, layover 8; generated `07:12:11.607485+01:00` | Sample `pid:0:8486`, line **1** tram, trip `jdf:trip:199001:261128:1036:overlay:7c5652fe99e0`, `service_date 2026-12-08`, `position_at 07:07:24+01:00`, `last_seen 07:11:39+01:00`, state `positioning`, delay unknown, DPP Tatra T3R.P |
| Oběhy Olomouc `17.25,49.5,17.5,49.75` | HTTP 200; **98 vehicles**; tram 15, bus 77, rail 9; running 86, positioning 10, layover 5; generated `07:12:12.332806+01:00` | Sample `idsok:trip:S-895001-25`, line **1** tram, trip `jdf:trip:895001:261019:25`, `service_date 2026-12-08`, `position_at`/`last_seen 07:11:35+01:00`, state `running`, delay **0 min**, punctuality `on_time`, headsign `Olomouc,Fibichova` |
| Oběhy invalid viewport `14.0,50.0,15.0,51.0` | HTTP **422** `Invalid parameter`; detail: bbox must be a 1°, ½° or ¼° aligned square inside Czechia | Confirms why the client uses aligned cells, not arbitrary viewports |
| Transitous `/api/v1/vehicles?bbox=14.25,50,14.5,50.25` | HTTP **404**, empty body | Public Transitous API does not publish a live vehicle feed; no delay/timetable is presented as live vehicle |

The weather/HTTP state above is a source observation, not a claim that the iPhone app displayed it. The app-side live marker/realtime split is covered by tests and compile; the physical iPhone feed remains part of the manual checklist.

### What is verified locally vs. still pending

**Verified locally:** all Kotlin core tests (316/316), iOS Kotlin simulator compilation, shared source/API consistency, current workflow timeout and build-script inspection.

**Pending Apple/Xcode:** Xcode Release build, Swift/MapKit runtime, native annotation/tap, MapKit camera pixels, compass cone, panel animation and actual device location. The Fast IPA workflow will run for the final pushed SHA; no duplicate workflow dispatch was made.

### Fast IPA workflow

`.github/workflows/fast-ipa.yml` job `fast-ipa` now has `timeout-minutes: 360` (was 60). Runner, test command, XCFramework build, unsigned Release build, ad-hoc signing, IPA packaging and artifact upload are unchanged. `.github/ios/shared-app.sh` contains no separate timeout; all build steps use the job timeout.

| File | Check |
|---|---|
| `.github/workflows/fast-ipa.yml` | `timeout-minutes: 360`; no other `timeout-minutes` in the workflow |
| `.github/ios/shared-app.sh` | no `timeout`, `gtimeout` or custom deadline; XCFramework and Compose-resource Gradle steps are bounded only by the job timeout |

### iPhone 14 checklist (still physical)

1. **#1–#2.2** — camera/signal/crossing pass and lane hints in the four field photos; both renderers.
2. **#3–#4** — real Olomouc line, stop board, whole service, two variants/directions, operator colours, theme/zoom.
3. **#5** — active MHD from walk through ride to final walk or transfer; early exit, background, map switch.
4. **#7/#7.1** — two-line alternatives, provider switch, live vs timetable labels.
5. **#8–#10** — long pan → recenter, last-known/background/limited GPS, first long press, photo-4 whole route and variant change.
6. **#11–#14** — four panel heights, Start/Locate/rail, compass cone, saved dots/pins, Search here and layer restore, while parked and while navigating.
7. Install the final `Aurora-Kite-iOS-Fast.ipa` from the CI artifact for the final SHA and verify its `DEVICE-TEST-BUILD.txt` SHA before testing.
