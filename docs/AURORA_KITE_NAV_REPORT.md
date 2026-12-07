# Aurora Kite iOS — navigation work report

Branch: `feature/aurora-ios` · Baseline `61e0817e1befc0526e5bfa39094752345fd29873` · Work commits: `5b2c11b`, `09ef6c2`, `09fbe96` (final SHA is the head that produced the Fast artifact).

This report separates **implemented**, **verified automatically**, **verified against a live source**, and **still unverified on a physical iPhone**. Nothing below claims a device test that was not run.

## Current batch — stages A–F (2026-12-08)

Baseline `2b2202cb64a7cc57b080985926332c69be9d6555`. Stage commits: `712c6aa` (A), `1651c63` (B), `ea17383` (C), `e4429bd` (D), `ee64dfc` (E), `04eec03` (D boarding-wait fix). The F/report commit is the head pushed with this batch.

| Stage | Verified code | Automated evidence | Live data / native runtime |
|---|---|---|---|
| A — signals and crossings | shared typed set, stable OSM ids, one viewport request, differential Apple annotations, four symbols | `SignalTests` 15/15; real Bern/Holligen sample: 5 provider objects → 5 parsed → 5 in view → 5 Apple snapshot items | Overpass sample used during development; MapKit annotation pixels and tap still need iPhone |
| B — heading preview | `PreviewCamera`, provider `bearing_before`, local tangent, roundabout entry, shortest 359↔1 rotation, single camera+padding command | `PreviewGeometryTests` 11/11 | MapKit rotation/animation on device pending |
| C — transit paint/geometry | real `routeColor`/`routeTextColor` + contrast, `routeType`/trolleybus, separate legs, straight fallback omitted, 4.2/2.8 pt Apple widths | `TransitDetailTests` 12/12 | Provider fixtures; live Olomouc line and three zoom/theme samples pending |
| D — specific trip navigation | `TransitJourneyState`, `tripId`/direction/boarding preserved, walk router fallback, wait/ride/alight phases, manual boarding/alighting, tunnel estimate, Aurora active UI | phase/identity tests in `TransitDetailTests` and `PreviewGeometryTests`; `:core:jvmTest` | Real GPS walk/ride, background return and iPhone UI pending |
| E — draggable detail/rail | non-modal collapsed/mid/expanded sheet, nested-scroll hand-off, measured bottom stack/top chrome, 48 pt My location, extras menu | compile + code inspection; no UI instrumentation on Windows | iPhone 14 photo-2 overlap and panel gestures pending |
| F — Apple Places | `selectableMapFeatures = [.pointsOfInterest]`, `MKMapItemRequest`, stale request token/cancel, Apple detail through the existing Aurora sheet, Apple share link, custom annotations preserved | `ApplePlaceTests` 2/2; Kotlin/iOS compile | MapKit `MKMapItemRequest` runtime and native POI tap pending; see Google status below |

**Code verified:** Kotlin core, common shared code and iOS Kotlin compilation. **Live data:** one real Overpass signal/crossing sample; transit provider fixtures. **Native runtime:** not executed on this Windows host. **Waiting on iPhone 14:** native POI selection/detail, panel/rail geometry, real GPS phase flow, MapKit pixels.

## 0. Second field-test batch (after `c4a98cd`)

Work commits: `f66e928` (Apple line, native puck, viewport feeds, places preference), `f8f192d` (alternative-route decision, GPS filter), `d232b42` (trip sheet, preview fit, slow-mode zoom), `23f2362` (settled follow anchor and report), `0ddc8f4` (optional geometry refresh and Waze/toast collision), `ac5892a` (projected preview highlight and current alternative corridor). The final docs commit is the one that contains this report. Fast runs are listed in §11.

### 0.1 Line roles measured from the source

Apple widths are MapKit points; MapLibre widths are style pixels. They are deliberately not copied 1:1.

| Role | Apple colour / alpha | Apple width | Casing | MapLibre reference |
|---|---|---|---|---|
| Active route (walk, bike, drive) | `#0055FF` / 1.0, day and night | 6.2 pt navigating, 5.8 pt preview | 1 pt each side, round joins/caps | `#0055FF`, 12 px navigating / 10 px preview |
| Driven part | `#64748B` / 0.45 | 4.6 pt | none | `#64748B`, 10 px, 0.5 opacity |
| Route alternative | `#8B97AD` light, `#64748B` dark / 0.72 | 4.8 pt | none | `#8391A5` fill, 6 px |
| Traffic span | amber / red by level / 0.95 | 5.2 pt | none | 10 px by level |
| Previewed maneuver | `#009FF5` / 0.95 | 8.6 pt | 1 pt each side | turn arrow + selected junction pin |
| Optional faster geometry | `#64748B` / 0.55, dashed | 4.8 pt | none | grey alternative layer |
| Transit walk leg | `#64748B` / 0.85, dashed | 4.5 pt | none | dashed walk leg |
| Transit ride leg | provider colour / 1.0 | 6.5 pt | none | provider colour |

The Apple renderer draws the casing once before `super.draw`, divides the casing width by `zoomScale` (map points), and draws the core once. A style-only change now rebuilds the overlay because the comparison includes colour, alpha, width, dash, alternative, casing and route index, not only the geometry revision. `170 m` (field photo) looked wide because the old core was 8.5 pt with a 3 pt casing; the new target is 6.2 pt with 1 pt per side. The cyan look came from `#00A8FF` in dark mode and the MapLibre `#009FF5 → #0055FF` gradient; both are now solid `#0055FF`.

### 0.2 Puck, map matching and prediction

Four values are now separable in the source:

1. **Last accepted GPS fix** — `LocationService.last`, after `GpsFilter` (teleports and one-off degraded drifts rejected; an opposite pavement is not rejected).
2. **Map-matched progress** — `RouteTracker.Progress.snapped/alongMeters` from the current route geometry only.
3. **Displayed puck coordinate** — `NavGlide.shownCoord`, or `shownAlong` when the fix is within 40 m of the route.
4. **Screen projection** — Apple now draws its **native annotation at that coordinate** and Compose no longer draws a second fixed-anchor arrow on the Apple renderer. MapLibre keeps the Compose arrow at the padded anchor.

Source-derived cause of the reported “~100 m ahead” symptom: at the field walking zoom, the Apple follow camera shift `(topPad - bottomPad) / 2 = 195 pt` is roughly 100 m at that scale. The old build also drew a Compose arrow at a theoretical 70% anchor while the camera target had its own offset, so the arrow and the mapped road could represent different points. The old `NavGlide` also kept its cumulative table when a reroute had the same endpoints and point count. Fixes:

- One native Apple puck at the real projected coordinate; one MapLibre arrow, never both.
- `NavGlide` keys its line by `Geo.revision`, not only endpoints/count.
- Prediction is capped at 1.2 s, is zero at a standstill, with a stale fix (>1.5 s) or accuracy >35 m, and a walker only predicts with a known course.
- The follow-camera anchor uses the pitch-projected offset (`/ cos(pitch)`), not a flat guess; MapKit pitch is measured from straight down, so 0° is 1:1 and 60° is 0.5.
- The Apple renderer applies the actual `poly.lineAlpha` in `rendererFor` (driven 0.45, optional faster geometry 0.55, walking transit 0.85), instead of a hardcoded 0.72/0.98.
- `cameraForBounds` now uses the public `mapView.mapRectThatFits(_:edgePadding:)` for ordinary bounds and derives the centre from the fitted rect; the short-arc fallback remains for the antimeridian and an unlaid-out view.
- The bottom sheet drag accumulates signed finger travel relative to the settled height, so it moves both up from collapsed and down from expanded.
- `panPreview` passes the real top/bottom padding into `MapCam.animate`, so a later preview swipe does not snap back to zero padding.
- A route identity change (`onRouteChanged`) drops an in-flight fit and clears a stale preview when `previewRouteId` no longer matches the new route.
- `FasterRoutes` chooses the shortest comparable duration, so an exact `SAME` candidate beats a 10 s slower `APPROX` inside the 15 s band.
- Fit is voided on a user gesture, viewport change, preview end or a newer fit (`fitGeneration`); a switched renderer stores the real fix as `lastCamera`, not the padded camera target.

This is a **source-level cause and deterministic regression**, not a MapKit measurement: no macOS/Xcode or MapKit runtime exists on this Windows host. Device confirmation of the exact screen point is pending.

### 0.3 Bottom sheet

- The navigation sheet has a real collapsed height of 84 pt plus the bottom safe area: handle + time/distance/arrival row. The former ✕/End action is no longer in the collapsed row.
- Dragging updates height continuously from the signed finger delta relative to the settled height, with a velocity settle. **End trip** exists only inside the expanded sheet (and the system Back handler). A downward swipe only collapses; it can never end guidance.
- The right rail and the Re-centre/Back CTA are siblings of the sheet in one `BoxWithConstraints`, lifted by the animated sheet height (`sheet + navigation bar + 10 pt`). When the sheet occupies more than 40% of the screen, the rail keeps Layers and the secondary 2D/3D and voice actions move into the sheet's action grid; the speed badge hides to protect the next instruction. A tapped Waze card adds 92 pt to the lift, so the rail and CTA never sit on top of it.
- After the sheet settles, the follow camera receives one bottom inset update (never one per drag frame), so the padded anchor and the Compose arrow stay above the panel. In preview, a settle triggers one refit unless the user moved the map by hand.
- Bottom insets are applied once (panel `navigationBarsPadding`; the outer navigation column uses `statusBarsPadding`). The Waze card reads the measured panel height and no longer adds a second bottom inset.
- The browse/planning sheet also owns its bottom safe area now; the right rail is positioned from the full sheet height instead of subtracting the navigation bar a second time.

### 0.4 Preview

- The preview fit takes the provider’s `alongMeters`, but if the maneuver’s `location` projects more than 35 m away from that point on the current geometry, it uses the geometric projection. A roundabout includes the entry, circulating part and the matching exit.
- Padding comes from the measured top banner height and the live animated sheet height plus the CTA, not fixed `210`/`0.5`.
- Async fits carry a generation and route/follow ownership; a stale animation is dropped after a quick swipe, route change, rotation or manual gesture.
- The preview bar uses 44 pt icon actions (Previous, Next, Recentre) instead of squeezed text; the single clear return is the CTA **Back to navigation**. This removes the broken “Ba ck” and the two competing return paths from photo 3.
- Manual pan/zoom survives later swipes; returning to follow restores the live camera. A reroute or accepted alternative invalidates the old preview when its route identity changes. The accepted route, progress, ETA and voice are untouched.

### 0.5 Adaptive zoom

`NavZoom` now has mode-aware profiles:

- Walking: continuous context 230–250 m, detail 34 m; blends from 150 m to 25 m. At 230/150/70/25 m the target is context → ~235 → ~93 → 34 m across.
- Cycling: context ~420–580 m, detail 70 m, blend from 230 m to 30 m.
- Driving: existing adaptive logic, with the roundabout cap blended over 500→340 m so the 340 m boundary no longer snaps the camera.

`NavGlide` limits zoom speed (90/180/450 m/s by mode) and `MapCam.zoomFor` uses the real map width. Manual pinch, preview, overview and two-finger measurement remain outside follow automation. Tests cover progression, continuity, cycling context, short successive turns, an oscillating fix and a driving roundabout.

### 0.6 Radars and Waze

- Apple and MapLibre read the same `KiteMap.cameraItems()` / `browseAlerts()` store; no second Overpass request.
- Viewport filtering happens **before** the 400/40 caps, with an 8% edge margin, then nearest-to-camera ordering. A relevant in-view object cannot be pushed out by unrelated older objects.
- The viewport feed is refreshed on meaningful camera movement (450 m / 3 s) as well as debounced idle, so continuous `NavGlide` follow no longer starves it. Debug builds log only counts and stable ids (`KiteFeed`).
- Apple annotations are reconciled by stable id and a per-pin style signature; changing one pin no longer removes and re-adds every annotation, so a tap and its detail survive a config/data refresh.
- Waze live availability is unchanged: this fork has no Waze for Cities read feed or public authorized Waze feed. The deterministic display/filter/detail paths are fixed; no live Waze data is claimed. In browse with a planned route open, viewport alerts are now included (previously they were dropped).

### 0.7 Alternatives

The comparable decision lives in `FasterRoutes` (core, tested):

- Reference = **remaining** active-route ETA in the same traffic model; never the original total.
- Candidate = fresh fix, remaining stops in order, same destination/mode, avoid flags and heading where supported, provider already allowed for that mode/area.
- `BAND = 15 s`: exact equality → “Another route · same speed”; within ±15 s → “about the same speed”; slower than −15 s → hidden; faster than +15 s → saving shown.
- Candidates are ordered by shortest remaining duration, so an exact `SAME` beats a slightly slower `APPROX`; equal durations keep provider order. Regression: `exactSameBeatsASlowerApproxCandidate`.
- Divergence must be at least 12% of sampled candidate points and reach 55 m from the current corridor; a snap shift or identical geometry is rejected.
- The card expires after 20 s and only dismisses; **Use it** is the only adoption path. There is no automatic takeover and no 5 km minimum.
- Cooldowns: drive 240 s, bike 360 s, walk 600 s. A rejected signature is not offered again immediately. A reroute/timeout/network/stale id leaves the active route running.
- Optional geometry is drawn dashed and muted in both renderers, distinct from the cyan preview. The alternative is observed by both snapshot flows, so the line appears and disappears with the card.

### 0.8 Places on the map

- New persistent `Settings → Map → Places on the map`: **Apple Places / Google Places**, default Apple Places.
- Apple standard and hybrid configurations receive `pointOfInterestFilter` from the snapshot; the selection does not touch search, saved places, route pins, radars or Waze.
- This target does **not** link the official Google Places UI Kit map layer. `googlePlacesMapLayerAvailable` returns false even when a search key is present: the SDK's GMSMarker UI is not an MKMapView marker source, and no authorised Google marker layer is configured. Selecting Google therefore keeps Apple’s real places, saves the preference for later, and shows the exact missing capability. No original markers are relabelled and no empty map is shown.
- MapLibre always shows its own OpenStreetMap places; the Settings footer says so. Google search is unchanged.

### 0.9 Measured per-renderer matrix (source and automated)

| Test | Apple | MapLibre | Method / blocker |
|---|---|---|---|
| #1 colour/thickness | `#0055FF`, 6.2 pt + 1 pt casing; overlay style signature; compile | `#0055FF` solid 10/12 px; compile | source table above; MapKit pixels need iPhone |
| #2 preview | measured header/panel fit, roundabout entry–exit, generation | same AppModel fit with real viewport | compile; swipe animation needs iPhone |
| #3 bottom sheet | continuous drag, safe area, rail lift, no end on swipe | same Compose sheet | compile; ten-drag video needs iPhone |
| #4 puck/GPS | native annotation at real coordinate, pitch-corrected camera, GpsFilter | Compose arrow at padded anchor, same fix | tests `GpsFilterTests`; screen comparison needs iPhone |
| #5 feeds | shared store, viewport filter, stable-id annotation | existing store/renderer | compile; live city sample needs iPhone/public feed |
| #7 autozoom | mode profile + glide caps | same profile, real width | `NavZoomTests`; 230/150/70/25 m needs iPhone |
| #8 alternatives | same `FasterRoutes` state; dashed optional geometry | same state and layer | `FasterRoutesTests`; card needs iPhone |
| #9 Places | persistent preference; Apple POI filter; Google layer unavailable | OSM places unaffected | compile + platform capability check; Google map layer blocked |

## 0.10 Third field batch — A (GPS/recenter) through E (transit line)

Baseline for this batch: `32cfc639f132fdffb00afd58b22e4a403191d7bb`. Work commits: `cdb381a` (GPS, stale fix, recenter, Apple camera) and `fb9e80f` (preview fit, signals, minimal panels, transit line details). A final docs commit follows.

### A. GPS, stale fixes and Apple follow camera

- **Root cause of the missing Apple route/puck in photos 2–3:** `AppleMapHost.distanceForZoom` converted MapLibre's "metres across the width" zoom with a flat `1.45` factor. MKMapCamera has a 30° vertical aperture and the view aspect ratio, so the applied camera was about **2.8× too close** (107 m requested at zoom 17.5 produced 38 m). A 5 km route fit was therefore drawn far outside the viewport and the follow target went below the sheet. The fix is in core `AppleCameraMath`, used directly by Swift: `distance = metresAcross * height / (width * 2·tan(15°))`, inverse zoom from the real `centerCoordinateDistance`.
- The padded follow target is now solved through the real perspective projection, not `net / cos(pitch) × flat metres`. At `zoom=17.5`, `pitch=50°`, `top=480`, `bottom=100` the puck projects to `(844 + 480 − 100)/2 = 612 pt` (test tolerance 3 pt); route ahead remains above it.
- `getCameraPosition` now derives zoom from MapKit's distance, not `mapView.region` (pitch-dependent).
- `LocationService.start` publishes the cached `lastKnown` fix through the same intake/callback path; `LocationIntake` also rejects stale and out-of-order cached samples. Cold start no longer stores a fix nobody is told about.
- `PuckMotion` is the single deterministic fix → snap → displayed point chain. Late/stale samples (>1.5 s) are ignored for motion; at a standstill the puck holds within GPS noise; prediction stops at a standstill, stale or poor fix. Both renderers consume the same `PuckFrame.coord`.
- `RecenterIntent` waits for a <=30 s, <=100 m fix and a real map (Compose `onSizeChanged` **and** native `MKMapView.window/bounds`). A manual gesture cancels it; the 20 s message does not. Navigation recenter shows "Waiting for a fresh GPS fix…" and clears it on the next fix or a manual pan.
- Apple overlays are added at `.aboveLabels`; navigation uses flat elevation, configuration changes re-assert overlays/pins/puck. `AuroraPolylineRenderer` calls `createPath()` before drawing the casing.
- The Apple `onDispose` camera store uses the real fix during follow, not the padded camera target, so a renderer switch does not open ~100 m ahead.
- Evidence: red-first `AuroraGpsStageATests` (9/11 failed on the extracted baseline), then green. Full core suite **220 tests, 0 failures**; common metadata and `iosSimulatorArm64` compile; Swift syntax parse passes. Device camera pixels remain manual.

### B. Preview instructions

- `Geo.projectNear` limits maneuver projection to a 90 m window around the provider's `alongMeters`; self-crossing, bridge and parallel carriageway branches can no longer steal the preview. `framePreview` and `panPreview` use the same local anchor, and the Apple preview highlight uses it too.
- Apple fit now applies the computed `MKMapRect` natively with `setVisibleMapRect(_:edgePadding:animated:)`: padding is counted once. Very short/vertical previews expand to at least 120×180 m before fitting; the camera is flattened for the preview. The old `cameraForBounds → zoom → new MKMapCamera` path remains only as a fallback when the native view is not ready.
- MapLibre pan/pinch during preview now sets `previewManual` as well, so a later swipe keeps the user's scale.
- `PreviewGeometryTests` (2) covers a parallel pair and a self-crossing loop.

### C. Traffic lights on Apple Maps

- The Apple snapshot reads the same `Navigator.routeSignals` source as MapLibre; no second Overpass request. Pins use stable location-derived ids and a `signalsRevision`; a changed second light with the same count and first point changes the identity.
- Apple draws a readable three-lamp symbol (not a live signal state), min zoom 14, filtered against the puck (16 m), next turn (20 m), radar/Waze pins (16 m). MapLibre `renderSignals` now keys on `RouteSignals.revision`, not size + first latitude.
- `SignalTests` covers same-count/second-point changes. Live city coverage remains a device/data check.

### D. Minimal panel and top chrome

- Removed `NovaBrandHeader` from browse, planning and navigation; the search capsule/context card now starts 8 dp below the top safe area.
- Browse home sheet collapses to a 96 dp grabber + "Favorites and recents" row; favorites/recents appear only when expanded. Place/results sheets no longer steal the bottom safe area from content: `peekHeight` is content height, the system inset is added outside it, so the planning Start CTA remains visible (photo 2's gradient strip).
- Navigation keeps its 84 pt + safe-area collapsed row (handle, ETA, arrival) and only the expanded sheet can end the trip. Tall place sheets keep Layers and My location reachable in a compact top-right rail.
- Large-text/rotation/touch acceptance remains an iPhone check.

### E. Transit: one verified service and ordered stops

- The existing v1 plan remains authoritative. New fields preserve `tripId`, `routeId`, `directionId`, agency, line/service names, colours, headsign, from/to stop ids/platforms, scheduled vs actual times, realtime/cancelled flags and every `intermediateStops` entry.
- `Transitous.trip(tripId)` uses the verified `/api/v1/trip?tripId=…&detailedLegs=true` path (also compatible with v6) and `parseTripDetail` accepts the root-legs shape. Results are cached by provider trip id: 30 s for live, 300 s for timetable. No bulk background fetching.
- Missing `legGeometry` is labelled: "stops" when real intermediate stop positions exist, "straight" for the honest two-point fallback. Provider shape is never claimed when absent.
- `TransitLineSheet` is a non-modal bottom panel (no scrim), so map taps still reach stops. Apple and MapLibre `transit-stop` taps both call the same `selectTransitStop`; the selected row and pin update together, fallback ids (`fallback:name:sequence`) are used only when the provider has no id. Closing restores the previous camera and the plan's original route; a "Whole service / My section" toggle is present when both are available.
- Evidence: `TransitDetailTests` (4) parses live-shaped plan, stop-times, full-trip and missing-shape fixtures. The verified live sample (Olomouc hl. n., one leg, 12 intermediate stops, `legGeometry.points`, realtime) is documented in the task note; no coordinates from a private user trip are committed.

### Measured verification in this batch

| Command | Result |
|---|---|
| `:core:jvmTest` (all suites) | PASSED, **220 tests, 0 failures** |
| `:shared:compileCommonMainKotlinMetadata` | PASSED |
| `:shared:compileKotlinIosSimulatorArm64` | PASSED |
| `swiftc -parse App/Sources/AppleMapHost.swift` (Swift 6.4.3, Windows) | PASSED (syntax only) |
| `git diff --check` | clean |
| Xcode arm64 Release / Fast IPA | run after final push; see §11 |
| Physical iPhone | NOT RUN by the agent |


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
| `:core:jvmTest` (200 tests incl. revision, Valhalla, GPS filter, faster-route, NavZoom) | local Windows, Temurin JDK 17 | PASSED, 0 failures |
| `:shared:compileCommonMainKotlinMetadata` | local Windows | PASSED |
| `:shared:compileKotlinIosSimulatorArm64` | local Windows | PASSED (compile only) |
| `swiftc -parse App/Sources/AppleMapHost.swift` (Swift 6.4.3, Windows) | local Windows | PASSED (syntax only; no MapKit SDK) |
| Apple Xcode Release arm64 build, codesign, IPA package | GitHub Actions Fast | **BLOCKED** — see §11 |
| Android APK build | GitHub Actions | correctly **skipped** for this branch |
| Physical iPhone test | device | NOT RUN by the agent |

## 9. Still manual / blocked

- Physical iPhone: exact MapKit pixels, line width at walking zoom, native puck on screen, sheet velocity, preview junction in the free viewport, adaptive zoom series and the alternative card. The local host is Windows and has no MapKit/Xcode runtime.
- Waze live data: this fork has no Waze for Cities read feed or public authorized Waze feed. The deterministic display/filter/detail paths are fixed; no live Waze data is claimed.
- Google Places map layer: Google search works with an optionally configured web key, but a persistent map layer needs an authorised source that can render on Apple MapKit. This target links no such layer; the official Places UI Kit marker component is described in terms of `GMSMarker`/Google map UI, not `MKMapView` markers, and no Google Cloud map-layer authorization is configured. `googlePlacesMapLayerAvailable` is false even with a search key. The preference is saved, Apple's real places stay visible and clickable, and Settings states the exact missing capability. No fake Google layer is shown.
- CarPlay and new widgets: not added (entitlement / scope).

## 10. iPhone 14 test sequence (the eight acceptance rows)

1. **Walk, Apple** — install the Fast IPA, open the Olomouc walking route from photos 1–2, start guidance, walk 100 m, stop for 10 s, then walk on. The line is saturated blue, about 6 pt core with a hairline edge; the arrow sits on the mapped path, not a parallel street, and does not keep advancing while standing. Pan/rotate, then recentre once.
2. **Walk, MapLibre** — switch engine mid-route. The same fixed sequence shows the same geographical puck point and a solid blue line; no duplicate arrow, no line flicker. Repeat the 2D/3D button.
3. **Trip sheet** — pull fully down ten times, slowly up, interrupt with a second gesture, scroll the expanded actions, rotate, use large text. The panel reaches the bottom safe area, the right rail and CTA follow its top edge, and only the expanded sheet can end the trip.
4. **Preview** — swipe the banner left/right several times quickly, pan and pinch during a preview, press Recentre preview, then Back to navigation. The shown text and highlighted junction stay in sync; the junction remains inside the free map under the banners and above the sheet; old animations never win.
5. **Auto zoom** — on the same walk observe roughly 230, 150, 70 and 25 m to the turn; the view narrows continuously and the turn stays readable. Pinch manually; the scale survives until follow/recentre. Repeat by bike and on a roundabout drive.
6. **Radars / Waze** — zoom to the city, toggle layers, switch Apple ↔ MapLibre ↔ Apple, then follow and preview. Radar/Waze pins match the same viewport; tap a radar and a Waze pin; a valid detail survives a style refresh. Live Waze may be absent because no authorized feed is configured.
7. **Alternative** — drive or walk a route where the provider returns a real branch. The card offers same/about-same/faster with a real saving, hides a slower or duplicate candidate, never takes it automatically, and the active route continues after Stay on route, expiry or network error. Both maps show the optional geometry muted and dashed.
8. **Places** — Settings → Map → Places on the map: Apple → Google → Apple; restart; switch renderer during navigation. Apple POIs follow the Apple selection, MapLibre keeps OSM places, and Google search still returns its original results. Google map layer must show the explicit unavailable explanation, never Apple markers under a Google label.

Regression: plan “My location → place” after a clean start, walk, look around, return; keep two-finger measurement active without cancelling the pinch; check Valhalla provider geometry, native lanes with active lane, roundabout exit number, voice and no car lanes in walking guidance.

### 10.1 Stage F iPhone 14 checklist

1. **Apple Places default** — Settings → Map → Places on the map is Apple Places after a clean install. On Apple Maps tap a named café/museum/station in a city: the native POI resolves through `MKMapItemRequest` and opens the compact Aurora detail with its real name, address, optional phone/website, coordinates, Navigate, Save and Share. Tap Navigate, go back, tap Save twice, share and close.
2. **Fast taps and dismiss** — tap two different native POIs quickly; only the second detail appears. Tap empty map, pan, pinch and rotate while a lookup is in flight; no stale detail replaces the newer selection. Tap a custom signal/crossing/selected/result pin: its existing hit target still wins.
3. **Custom annotations stay** — with Apple POIs visible, confirm the traffic-light and level-crossing symbols from stage A, selected/result pins and the navigation puck are unchanged. Switch Apple ↔ MapLibre ↔ Apple; custom pins, signals, Waze and cameras are still present.
4. **Google preference** — choose Google Places. Settings must state that the map layer is unavailable in this build (search key alone is not a layer); Apple’s real POIs remain visible and clickable, Google search still returns its existing results, and the choice survives restart. Never accept Apple markers relabelled as Google or an empty map under a Google label.
5. **Regression** — Apple/MapLibre route and walking follow, camera/Waze alerts, signals/crossings, transit detail and the measured right rail remain unchanged.
6. **Google/EEA note** — this build has no Google map-layer SDK or Cloud authorization to inspect. No live Google account, key type or EEA eligibility is claimed; Google search remains the existing independent path.


## 11. Fast artifact status

- Current batch: `712c6aa` (A), `1651c63` (B), `ea17383` (C), `e4429bd` (D), `ee64dfc` (E), `04eec03` (D boarding-wait fix), plus the F/report commit in this push. The workflow file was not changed.
- Local evidence: **252 core tests, 0 failures**, `:shared:compileKotlinIosSimulatorArm64` passed, `git diff --check` clean. The Xcode/MapKit type check, Swift runtime and IPA packaging must come from GitHub Actions; this Windows host has no Swift/MapKit SDK.
- Fast workflow: <https://github.com/Brabal01/kite-maps/actions/workflows/fast-ipa.yml>. The final push triggers `:core:jvmTest`, the Release XCFramework, `xcodegen`, a generic iOS arm64 build and upload of `Aurora-Kite-iOS-Fast`. The run result is not claimed before it finishes.
- **No physical iPhone test was run by the agent.** The manual checklist remains §10, including the new stage F checks.
