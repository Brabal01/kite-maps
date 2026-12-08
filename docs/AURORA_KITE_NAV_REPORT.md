# Aurora Kite iOS — final navigation and transit report

Branch: `feature/aurora-ios`

Stage commits: `eef3e1e` (A), `853d775` (B), `6f29341` (C), `a02e95d` (D), `e12e197` (E). The Stage F workflow/docs commit is the branch tip after this report was written.

This report separates **implemented**, **verified on this Windows host**, **verified against a live source**, and **still pending on a physical iPhone 14 / Swift-Xcode**. Nothing below claims a device result that was not run.

## Final local verification

| Check | Result |
|---|---|
| `:core:jvmTest -PcoreOnly --rerun-tasks` | **316 tests, 0 failures, 0 errors** |
| `:shared:compileKotlinIosSimulatorArm64 -PnoAndroid` | **BUILD SUCCESSFUL** |
| `git diff --check` | clean (only Git LF/CRLF notices) |
| Swift compiler / Xcode / MapKit runtime | not available on Windows |
| Android SDK build | not available on this host; iOS work is the target |
| Fast IPA | not yet built locally; CI runs after push for the exact final SHA |

The Kotlin suite includes the stage-specific suites `AuroraStageACameraSignalTests` 18, `AuroraStageBTransitTests` 14, `AuroraStageCTransitNavigationTests` 12, `AuroraStageDLocationAndFramingTests` 8 and `AuroraStageELayoutAndSearchTests` 10, plus the existing camera, routing, preview, GPS and transit tests.

## Requirement matrix #1–#14

### #1 — False cameras and camera classification

- Implemented positive camera classification, separate ALPR/section handling, cache invalidation for the old classification, and no camera from a railway signal, crossing, traffic light or an ordinary `maxspeed` way.
- Automated: `CameraTests` 24, `WazeCameraTests` 8, `SurveillanceCameraTests` 2, `AuroraStageACameraSignalTests` 18.
- Apple: the same `KiteMap.cameraItems()` store is projected into `AppleMapContract`/`AppleMapHost` with stable ids. Compile passed; MapKit pixels and tap pending.
- MapLibre: existing camera source/layer/filter path remains the regression renderer.
- iPhone 14: recheck the dense Hodolany/Holičky photo and one previously good area; no false speed warning, real cameras retained, inactive distinction.

### #2 — Traffic-signal count, zoom and viewport

- Implemented one zoom/viewport-driven selection with stable ids, a viewport filter before the cap, cache/window/backoff behavior and differential Apple annotation updates.
- Automated: `SignalTests` 15 and `AuroraStageACameraSignalTests` 18.
- Apple: typed signal snapshot, route plus viewport source, stable annotation ids/revision. Compile passed.
- MapLibre: same global signal set and viewport source in the style layers.
- iPhone 14: five viewports with and without a route; counts must change only with data or zoom; tap must show the real type/source.

### #2.1 — Signals relevant to the active route

- Implemented route-local filtering: travelled, opposite-direction and adjacent-road signals are excluded; ambiguous junctions are omitted rather than guessed.
- Automated: `SignalTests` and `AuroraStageACameraSignalTests`.
- Apple: route signals come from the same `Navigator`/`Signals` state; compile passed.
- MapLibre: same selection; regression layer compile passed.
- iPhone 14: parallel road, overpass, self-crossing and a covered junction.

### #2.2 — Signal association with the actual maneuver

- Implemented association only when the maneuver and road branch agree with the signal; no signal-to-lane association from distance alone.
- Automated: `ValhallaRoutingTests` 7, `StepFillTests` 20 and related signal tests.
- Apple/MapLibre: both read the same maneuver and signal state.
- iPhone 14: two close maneuvers, a split road and a roundabout; no guidance without provider data.

### #3 — Three transit layers

- Implemented independent **Lines**, **Stops** and **Live vehicles** switches, shared provider geometry, real line colours/text contrast and `routeType`/trolleybus distinctions.
- Automated: `AuroraStageBTransitTests` 14, `TransitTests` 3, `TransitDetailTests` 12.
- Apple: transit geometry/labels render through the shared MapRenderSnapshot; compile passed.
- MapLibre: existing transit lines/stops/vehicles remain the regression path.
- iPhone 14: real Olomouc/Prague line, three zooms, light/dark and theme switch; no long straight branch connector.

### #4 — Transit stops, departure board and the whole service

- Implemented provider stop pins, compact board, exact `tripId` + direction + service day, whole-service detail with ordered stops, platform and realtime/scheduled split. A “whole service” label is used only when the provider really returned it.
- Automated: `AuroraStageBTransitTests` 14 and `TransitDetailTests` 12.
- Live source: Oběhy stop/vehicle endpoints returned real Prague and Olomouc records (see the Live Transit section).
- Apple: the same snapshot and selected service drive Apple pins/detail; compile passed.
- MapLibre: same provider store and line-detail path.
- iPhone 14: tap stop → board → whole trip, two variants/directions, return to the same stop; start from detail.

### #5 — Active public-transport navigation

- Implemented the full phase machine: WALK → WAIT → board → RIDE → alight → WALK/transfer. Manual “I’m on board” is available at WAIT and from the legitimate boarding-walk skip. “I got off” is available during RIDE and ALIGHT without expanding the timeline. An early exit confirms, uses the current fix and builds a new pedestrian route to the transfer/original destination. Double taps and late callbacks cannot advance twice.
- Live position: only a fresh Oběhy vehicle with the same `tripId` and `serviceDate` is LIVE. Otherwise the user’s GPS is a distinct state, and the timetable fallback is explicitly an estimate. Delay, metro, lost signal and stale feed are shown; an estimate never auto-alights.
- Automated: `AuroraStageCTransitNavigationTests` 12, `TransitDetailTests` 12.
- Apple: selected service route, current/next stop pins and matching vehicle; compile passed.
- MapLibre: same state, route, stop pins and live/scheduled rendering; compile passed.
- iPhone 14: real walk/ride/alight, background, mid-journey Apple ↔ MapLibre switch, early exit, no location permission.

### #6 — Lanes and Valhalla guidance

- Implemented the documented Valhalla route provider, lane data and roundabout exit-count handling; no lane hint when the provider has no data.
- Automated: `ValhallaRoutingTests` 7, `StepFillTests` 20, `RoundaboutTests` 10.
- Apple: lane strip/roundabout state uses the same manoeuvre model; compile passed.
- MapLibre: same nav panel/model; regression compile passed.
- iPhone 14: two close maneuvers, a divided road, a roundabout, unknown direction and map layer switch.

### #7 — Aurora transit alternatives

- Implemented start → destination header, separate **Now / Depart at / Arrive by**, total duration and departure/arrival times, real transfer count, small line pictograms, a walk → wait → ride → transfer/walk row with live/planned state, Aurora selected outline and “Start navigation”.
- Switching cards changes the map while preserving the selected service identity. The whole-route fit uses only the selected route. The compact panel keeps a summary without repeated numbers.
- Automated: `FasterRoutesTests` 10, `AuroraStageCTransitNavigationTests` 12 and `AuroraStageELayoutAndSearchTests` 10 for panel/search behavior.
- Apple/MapLibre: same Compose card and the same shared map route; compile passed.
- iPhone 14: two lines in one journey, card switch, light/dark, large text, compact panel.

### #7.1 — Oběhy / Transitous source

- Implemented a persistent source choice, exact provider trip identity, no reconstruction by line name and explicit source labels. Oběhy supplies Czech stops/boards/whole trips/enrichment/live vehicles; Transitous remains the A→B planner and the source outside Czechia.
- Automated: `AuroraStageBTransitTests` 14, `AuroraStageCTransitNavigationTests` 12.
- Live source: Oběhy was healthy for Prague and Olomouc; Transitous has no public live-vehicle endpoint (404).
- iPhone 14: switch source, old in-flight answer must not replace the chosen trip, labels must name the real provider.

### #8 — My location

- Implemented fresh-fix recenter, last-known-labeled fallback, background/approximate-permission handling, map-readiness deferral and pan invalidation. A last-known position is never used as a route origin. The first genuinely fresh fix centers precisely unless the user has panned.
- Automated: `AuroraStageDLocationAndFramingTests` 8, `AuroraGpsStageATests` 11, `GpsFilterTests` 8.
- Apple: `MKMapView` readiness, native last-known dot, camera intent and no stale native first-fix command; compile passed.
- MapLibre: user dot / camera path; regression compile passed.
- iPhone 14: long manual pan → one tap; last-known → fresh; background, reduced accuracy, map switch.

### #9 — First long press

- Implemented first-valid-gesture pin drop, one-touch `.began`, window/bounds/coordinate checks, duplicate callback suppression, release-tap blocking, and POI/pinch/pan/two-finger measurement preservation.
- Automated: `MapPressGate` and `AuroraStageDLocationAndFramingTests` 8.
- Apple: `UILongPressGestureRecognizer`, `tap.require(toFail:)`, time/distance dedup; source reviewed and iOS Kotlin compile passed.
- MapLibre: `MapPressGate` in click/long-click path.
- iPhone 14: empty map, after search, expanded panel, annotation tap; first gesture must not be a no-op and the pin must not be dismissed by the release.

### #10 — Whole selected route

- Implemented explicit whole-route framing of the selected driving route or transit trip, including start, destination, waypoints and all real legs; measured top/bottom insets, PEEK collapse, current layout and cancellation of old fits by route key/generation. Switching alternatives does not switch the selection.
- Automated: `AuroraStageDLocationAndFramingTests` 8.
- Apple: native `setVisibleMapRect` with edge padding; compile passed.
- MapLibre: `MapCam.fit` with the same measured insets; compile passed.
- iPhone 14: photo-4 SKIMAX STORE, waypoint, transit two-leg route, pan/rotation/variant change.

### #11 — Unified bottom panel

- Implemented four detents (MINIMUM / compact / medium / expanded), distinct-height filtering on small screens, direct drag height, nested scroll at the top edge, minimum key action, safe-area/tab-bar placement, Start/Locate/right-rail availability and measured insets.
- Automated: `AuroraStageELayoutAndSearchTests` 10.
- Apple/MapLibre: same Compose sheet and measurements over both renderers.
- iPhone 14: Favorites/recents, plan, results, place, line, waypoints; safe area, rotation, keyboard.

### #12 — Compass cone

- Implemented `CLHeading` true/magnetic heading, 359°→1° short-arc smoothing, accuracy/opacity thresholds, map-bearing transform and a soft Aurora cone. During navigation the existing arrow/course mode is unchanged; GPS accuracy remains separate.
- Automated: `AuroraStageELayoutAndSearchTests` 10.
- Apple: `CLHeading` delegate, 120 pt cone image, map-heading rotation; iOS Kotlin compile passed.
- MapLibre: `me-cone` symbol with map-aligned rotation; compile passed.
- iPhone 14: standing still, rotated map, poor compass, 3D browse, navigation arrow unchanged.

### #13 — Saved pins at a wide extent

- Implemented priority Home → Work → Parking → Saved, dedup of the same POI, viewport filtering before the cap, small colored dots at far zoom and normal pins/names when closer. Settings are local and survive map switching.
- Automated: `AuroraStageELayoutAndSearchTests` 10.
- Apple: `saved-dot` annotation at far zoom, native markers near; compile passed.
- MapLibre: `vela-mine` far/near styling; compile passed.
- iPhone 14: three zooms, both themes, tap, Apple ↔ MapLibre.

### #14 — Search here and distraction layers

- Implemented confirmed-query viewport anchor, “Search here” after a meaningful pan/zoom, current-viewport query, no request on every pan, separation of autocomplete and confirmed search, request cancellation and Google search preservation. Cameras, signals, crossings and Waze incidents are hidden only while searching outside navigation; saved settings are untouched and layers restore immediately on close.
- Automated: `AuroraStageELayoutAndSearchTests` 10, `SearchTests` 2, `SearchParserTests` 5.
- Apple: snapshot omits distraction pins while searching; compile passed.
- MapLibre: camera/signal/Waze layers clear while searching and rebuild on close; compile passed.
- iPhone 14: pan after a confirmed query, one tap, no auto requests, layer restore, search during active guidance.

## Live Transit evidence

Observed on **2026-12-08 at 07:12 Europe/Prague (CET, UTC+1)**, a working morning peak. These are provider responses, not a claim that the iPhone rendered them.

| Call | Observed response | Meaning |
|---|---|---|
| Oběhy `GET /api/v1/status` | HTTP 200; release `20261207T042434Z-b7db6e23559c`; generated `2026-12-08T07:12:29.011741+01:00`; activated `2026-12-07T06:51:39+01:00`; `realtime_at 07:12:43+01:00`; 9 realtime sources (Arriva, DPMD, DÚK, IDS JMK, IDSOK, IREDO, MPVnet, PID, Správa železnic) | Oběhy feed was healthy |
| Oběhy `GET /vehicles?bbox=14.25,50,14.5,50.25` (Prague quarter-degree cell) | HTTP 200; 1350 vehicles; tram 361, bus 813, trolleybus 45, metro 90, rail 37, water 2; running 1034, positioning 306, layover 8; generated `07:12:11.607485+01:00`. Sample `pid:0:8486`, line 1 tram, trip `jdf:trip:199001:261128:1036:overlay:7c5652fe99e0`, service date 2026-12-08, position 07:07:24+01:00, last seen 07:11:39+01:00, state `positioning`, delay unknown, DPP Tatra T3R.P | Real Prague morning operation |
| Oběhy `GET /vehicles?bbox=17.25,49.5,17.5,49.75` (Olomouc quarter-degree cell) | HTTP 200; 98 vehicles; tram 15, bus 77, rail 9; running 86, positioning 10, layover 5; generated `07:12:12.332806+01:00`. Sample `idsok:trip:S-895001-25`, line 1 tram, trip `jdf:trip:895001:261019:25`, service date 2026-12-08, position/last seen 07:11:35+01:00, state `running`, delay 0 min, `on_time`, headsign `Olomouc,Fibichova` | Real Olomouc morning operation |
| Oběhy arbitrary bbox `14.0,50.0,15.0,51.0` | HTTP 422 `Invalid parameter`; requires a 1°, ½° or ¼° aligned cell inside Czechia | Confirms aligned-cell client design |
| Transitous `GET /api/v1/vehicles?bbox=14.25,50,14.5,50.25` | HTTP 404, empty body | Public Transitous has no live vehicle feed; timetable is never relabelled live |

Earlier daily checks at 04:05/04:30 also returned Prague 110 and Olomouc 22 vehicles in the same cells; the current morning check is the stronger evidence. A valid empty cell remains a valid empty answer, not a provider failure.

## Apple Maps vs. regression MapLibre

| Area | Apple Maps | MapLibre |
|---|---|---|
| Cameras/signals | Shared stores → typed snapshot → native annotations; stable ids and differential updates. Runtime/pixels pending. | Existing native style layers; same store/filters/caps. |
| Transit | Shared provider geometry → Apple overlays and annotations; colours/text/`routeType`; compile passed. | Existing Compose/MapLibre transit layers; compile passed. |
| Active ride | Route, current/next stop pins, matching live vehicle, local GPS/estimate states; compile passed. | Same AppModel, MapLibre route/layers; compile passed. |
| Recenter/long press/fit | Native map-ready, long-press recognizer, native `setVisibleMapRect`; source reviewed. | User dot/fit and `MapPressGate`; compile passed. |
| Panel/cone/saved/search | Same Compose UI; `CLHeading` cone and `saved-dot`; compile passed. | Same Compose UI; cone symbol and `vela-mine` far/near; compile passed. |

## What is verified vs. pending

**Verified locally:** all 316 core tests, iOS Kotlin compilation, shared API consistency, workflow timeout and build-script review.

**Live-verified:** Oběhy status/Prague/Olomouc vehicles, aligned-cell 422 and Transitous 404 at the stated Europe/Prague time. This proves source behavior, not the iPhone rendering.

**Still pending on physical iPhone 14 / Swift-Xcode:** Xcode Release build, Swift runtime, native MapKit annotations/pixels, compass cone, camera animation, safe-area/panel gestures, real GPS phase flow, live vehicle display and the photo-4 route. CI will verify the Swift/Xcode build for the exact final SHA; the device checklist remains manual.

## Fast IPA workflow

- `.github/workflows/fast-ipa.yml` job `fast-ipa`: `timeout-minutes: 360` (was 60).
- The job still uses `macos-26-intel`, the same `:core:jvmTest`, `.github/ios/shared-app.sh release`, XcodeGen, unsigned Release build, ad-hoc signing, IPA packaging and artifact upload.
- `.github/ios/shared-app.sh` has no separate `timeout`, `gtimeout` or custom deadline. The Gradle/Xcode steps are limited only by the 360-minute job timeout.
- No duplicate `workflow_dispatch` should be needed: pushing `feature/aurora-ios` automatically starts `Aurora Kite iOS Fast IPA` for the final SHA.

## iPhone 14 manual checklist

1. **#1–#2.2:** photo camera density, four signal viewports, route-relevant signal, parallel/overpass junction, lane/roundabout guidance; compare Apple and MapLibre.
2. **#3–#4:** live Olomouc line/stop/board/whole service, two variants and directions, operator colours and scale.
3. **#5:** real walk → wait → ride → alight → walk/transfer; early exit, background return, map switch, no false live/estimate.
4. **#7/#7.1:** two-line alternatives, card switch/identity, provider labels and source switch.
5. **#8–#10:** long pan → recenter, last-known/background/limited GPS, first long press, whole route from photo 4 and variant change.
6. **#11–#14:** four panel heights and Start/Locate/rail, compass cone, saved points at three zooms, Search here and layer restore, during browse and active guidance.
7. Install the final Fast IPA artifact, check its `DEVICE-TEST-BUILD.txt` SHA against the final commit, then run the above.
