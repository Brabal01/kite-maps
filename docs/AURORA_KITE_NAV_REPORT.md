# Aurora Kite iOS — navigation work report

Branch: `feature/aurora-ios` · Baseline `61e0817e1befc0526e5bfa39094752345fd29873` · Work commits: `5b2c11b`, `09ef6c2`, `09fbe96` (final SHA is the head that produced the Fast artifact).

This report separates **implemented**, **verified automatically**, **verified against a live source**, and **still unverified on a physical iPhone**. Nothing below claims a device test that was not run.

## 1. Route line from preview to navigation (P0)

**Root cause found in the source.** `AppleMapHost.updatePolylines` compared `id + pointCount + color + width + dashed`. A re-route or the active-route slice can keep all of those while the road changes. The same function removed *every* overlay on any change, so a MapKit configuration change or a single GPS tick could wipe the line wholesale.

**Fix.**
- `MapPolylineItem` now carries a real `revision`. It is a FNV-1a hash of the coordinates (cached per route revision) and is mixed with the driven offset for slices. Same id + same point count + different geometry can no longer compare equal.
- The Apple renderer reconciles overlays by stable id: only changed revisions are replaced, unchanged overlays stay, and an overlay missing after a MapKit configuration reset is re-added without touching the rest.
- The active route keeps a 7.5–8.5 pt core with a dark casing, round caps/joins, above alternatives and the driven part. Near the destination a short final geometry is kept instead of dropping the line when a slice collapses.
- Snapshot collection also watches `nav.route.id`, `nav.progress.alongMeters` and arrival, so a reroute is accepted without waiting for the next GPS tick.

**Evidence.** `MapRevisionTests` proves the exact same-ID, same-count, different-road case fails the old signature and passes the new one. The Kotlin changes compile for common metadata and for `iosSimulatorArm64` (Gradle, Windows host). MapKit rendering itself is compiled by CI but not rendered on this machine.

## 2. Camera, follow and free look (P0)

**Root cause found.** The old `isUserGestureActive()` walked only direct `MKMapView` subviews. MapKit keeps pan/pinch/rotate recognizers deeper in its internal hierarchy, so a drag during `NavGlide` follow was not reliably seen: the next follow tick pulled the camera back. Programmatic animations were also tracked with one boolean, which a pan started mid-animation could outlive.

**Fix.**
- Gesture ownership now scans the whole view tree and `isTracking`; an explicit touch always wins over a follow tick.
- Programmatic moves use a short time window instead of a boolean; follow ticks are ignored, user gestures are not.
- Region-idle callbacks are debounced 300 ms, so 60 Hz follow movement no longer triggers `onCameraIdle`, Waze/Overpass checks and Compose state writes on every frame.
- `NavGlide` can restart on the new renderer after a MapLibre ↔ Apple switch, and the camera keeps the accepted route, preview and autozoom.
- The London camera is only the initial *camera*, never a route origin. The first usable fix centres once when the user has not opened a result, saved view or plan.
- `frameRoute` only fits for a deliberate planning action. A late mode answer, GPS tick or panel resize no longer pulls the map away from a manual view; camera fit padding covers the header and settled panel.

**Unverified on device:** exact visual car position and padding on an iPhone 14 (needs the manual checklist).

## 3. GPS planning and manual start (P0)

- The waiting-plan loop is now one job with an explicit intent key (destination, mode, reversed, origin, stops, transit). A newer intent cancels the old wait. A fix resumes the plan exactly once, and only if the intent is still the same.
- A route origin must be finite, non-zero, not older than 120 s and accurate to 200 m. The fallback London view can never become an origin.
- Denied, restricted, system Location off, reduced accuracy and a hardware failure are distinguished. `Location.ios.kt` now reports `didFailWithError` through `LocationService.hardwareError` instead of dropping it.
- Waiting shows a concrete next action: **Open Settings**, **Set start manually** or **Try again**. A manual start remains a complete plan even with GPS off.

## 4. Radars, Waze and incidents (P0)

- The Apple snapshot was missing ordinary OSM/Waze radars. It now reads the **same** `KiteMap` camera store MapLibre uses (`cameraItems()`), with the same layer switches, zoom threshold and Waze merge. There is no second Overpass request.
- Camera pins have their own kind, stable id, symbol, limit/source subtitle and a shorter detail card.
- Viewport Waze alerts are shared with the Apple snapshot (`browseAlerts()` + `wazeVersion`), so browse/preview/active navigation all receive pins. Opening a Waze detail during navigation no longer returns early; the card is shown above the trip bar and does not change route, progress or voice.
- `Settings.wazeOn` no longer depends on `noGoogle`; the Waze layer and the open-data switch are independent. The Waze consent screen is still asked once.
- The Layers sheet no longer hides Waze from “open data only” users and explains when the camera/report zoom threshold is not reached.
- A late Waze viewport answer for a different viewport is rejected instead of overwriting the current one. Camera retries stop when the renderer is gone.

**Live source state.** The public Overpass mirror `https://overpass.osm.ch/api/interpreter` answered HTTP 200 with 3 `highway=speed_camera` nodes for a Swiss bbox during this work; the main `overpass-api.de` returned 502 at that moment. The app’s allow-list is unchanged and no new query was added. No Waze for Cities partner feed or public authorized Waze read feed is configured in this fork, so live Waze availability is **not claimed**; deterministic display/filter/detail paths are fixed and the existing opt-in source behavior is untouched.

## 5. Instruction preview by swipe (6A)

- Horizontal swipes on the active banner: left = next instruction, right = previous. Only clearly horizontal drags over ~32 pt count; one step per gesture; fixed boundaries; returning to the live index ends the preview.
- The preview is a separate value keyed by route revision + maneuver identity. It never writes `Navigator.nextManeuver`, progress, TTS, reroute or the accepted route. The banner says **Instruction preview** and shows distance along the route.
- The map highlights the junction, the camera fits entry/exit geometry without taking over the next GPS tick, manual pan/zoom survives, later swipes keep the user’s scale, and **Back to navigation** is a separate action. Automatic return happens when the previewed step is passed, the route changes, or arrival occurs.
- VoiceOver custom actions expose Next / Previous / Back to navigation.

## 6. Two-point distance (6B)

- Apple: a real two-finger `UILongPressGestureRecognizer` (2 touches, 0.42 s, tiny movement allowance) projects both touches through the live `MKMapView`; a pinch/rotate/pan cancels it. Three fingers do not start it.
- MapLibre: a non-consuming pointer observer on the map detects two stationary fingers for ~430 ms; it never consumes the touch stream, so pinch/rotate/pan remain the map’s gestures.
- A/B and the dashed line have their own overlay ids and are independent of routes, alerts, GPS and saved places. The panel shows geodetic air distance in the user’s units and keeps the value after the fingers lift. **Change B**, **End measurement**, copy and the accessible sequential path from a place’s More menu are present.
- Navigating or opening directions hides/clears the measurement; it never changes the route.

## 7. Valhalla, lanes and roundabouts (6C)

- New `ValhallaRouting` uses the documented `/route` endpoint (`https://valhalla1.openstreetmap.de/route` by default, overridable for a fork’s own allowed server). `turn_lanes: true` is at the top level. One request per planned mode; no retries, no mass probing.
- `Settings → Driving → Route provider` offers **Automatic / Valhalla / OSRM**. Automatic tries Valhalla first and falls back to the existing Google/OSRM path; the route card shows `Valhalla`, `OSRM` or `Google`, so a fallback is visible. Explicit Valhalla never mixes its shape with another provider’s steps and reports an explicit error.
- Decodes shape precision 6, legs and offsets, `begin_shape_index`, type, instruction, time, distance, street names, `bearing_before/after`, `roundabout_exit_count` and `lanes`. Roundabout enter/exit is one step; the exit count is shown in the existing icon.
- Lanes keep physical left→right order. `valid` and `active` are separate (`Lane.active`), with `LaneStrip` drawing active strongest, valid usable, the rest muted. Combined arrows keep all directions.
- Tests: lane order/active separation, roundabout merge and count, shape precision, explicit-provider failure. Live smoke: endpoint status 3.9.3; a real `/route` response returned `lanes` with numeric direction masks (2/16/64) and no `valid` field, which the decoder handles without inventing directions.

**Not claimed:** a real motorway test with every lane shape on a physical iPhone; live traffic/faster-route parity while Valhalla is provider (Valhalla response has no Google traffic spans; Kite keeps its existing faster-route logic but uses the route duration when traffic is absent).

## 8. Automated checks actually run

| Check | Where | Result |
|---|---|---|
| `:core:jvmTest` (incl. new revision/Valhalla tests) | local Windows, JDK 17 | PASSED |
| `:shared:compileCommonMainKotlinMetadata` | local Windows | PASSED |
| `:shared:compileKotlinIosSimulatorArm64` | local Windows | PASSED (compile only) |
| Apple Xcode Release arm64 build, codesign, IPA package | GitHub Actions Fast | see final run |
| Android APK build | GitHub Actions | correctly **skipped** for this branch |
| Physical iPhone test | device | NOT RUN by the agent |

## 9. Still manual / blocked

- Physical iPhone: free-look feel, exact camera padding, MapKit overlay visuals, two-finger Apple gesture, swipe preview camera, real radar sample and real Valhalla lanes on a known drive.
- Waze live data: no authorized partner feed in this fork; do not treat the Waze opt-in as a guaranteed live feed.
- CarPlay and new widgets: not added (entitlement / scope).
- Google Places UI Kit: only configured when `GOOGLE_PLACES_API_KEY` exists; the build stamp reports whether it was present.

## 10. Five-minute iPhone checklist

1. Fresh install, deny location, plan A→B: **Set start manually** plans without GPS; open Settings from the card and grant precise location; the plan completes from the real GPS, never from the London camera.
2. Preview a route: blue line and both ends; tap **Start**; pan up/down, pinch, rotate. The map must stay under your finger; **Re-centre** brings the arrow back once; the line and TTS continue.
3. While driving, swipe the top banner left twice and right once. Each swipe changes the shown instruction and junction; the live arrow and voice continue; **Back to navigation** returns to the live view.
4. In browse, hold two fingers still on two places. A/B and the air distance appear and stay after lifting; pinch still zooms; **Change B** arms a second tap; **End measurement** clears it.
5. Layers: zoom to a city, enable speed cameras, confirm symbols and OpenStreetMap source; mute audio and confirm the layer stays. Open a Waze pin during navigation and close the card without losing guidance.
6. Settings → Driving → Route provider = Valhalla; plan a route with a known motorway junction. Check the route card says Valhalla, lanes keep left-to-right order, the active lane is strongest, and a roundabout shows the exit number in its icon. Switch to Automatic and confirm the source label if it falls back.

