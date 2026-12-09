# Aurora Kite iOS — navigation and transit report

Branch: `feature/aurora-ios`
Current code HEAD: **`76fe95b`** (`Checkpoint H.2 visible maneuver lane strip and compact 56dp NextLimitTile`)
Remote baseline: **`997ab7c`**; **12 commits ahead**, un-pushed. Stage I updates these status documents and runs final local checks; it does not commit or push.

This report separates **implemented**, **verified locally or against recorded provider evidence**, **Xcode CI (pending push)**, and **pending physical iPhone 14**. It does not claim a device result that was not run.

## Current follow-up cycle

| Stage | Commit | Navigation / transit outcome |
|---|---|---|
| **A** | `7bb8683` | Auto departure dedupe, regional bus-terminal hubs and coach map discovery. |
| **J1** | `e202f67` | Stable stopped follow, live panel anchor and MapKit projection calibration. |
| **J2+F** | `bdc1b7f` | Atomic traveled-overlay swap, progress hold, 6.7 pt navigation core, Hodolanská/17. listopadu audit. |
| **J3+E** | `79ea97a` | Active-guidance-only signals/STOP/crossings, same-direction 17. listopadu light, evidence-based “Use lane”. |
| **B** | `edfe010` | Tram rendering, off-main 9 m simplification (−88.1% bus points), background transit without casing; Apple fast path untouched. |
| **C** | `2d3e0bb` | Cached live-vehicle/stop SF Symbols, native `.publicTransport` POI filter, dotted planned walks. |
| **B.3** | `13b9907` | Olomouc → Brno → Vienna → Olomouc cross-city line loading, LRU window cache, per-window backoff. |
| **D** | `a417e2d` | One-tap collapsed driving alternatives and full bottom-cover measurement. |
| **G** | `3e96342` | Photo 4 collapsed trip-panel alignment and semantic category POI markers. |
| **H** | `866b384` | Oběhy 15 s tick / 25 s revalidation / 45 s provider freshness; Waze polling blocked with a tested scheduler policy. |
| **H.1** | `d1feabe` | Full-width route-traffic intervals, directed-flow matcher (Czech + cross-border), native Apple traffic fallback. |
| **H.2** | `76fe95b` | Valhalla lane strip (omitted `valid`, decoupled from advice) and compact 56 dp upcoming speed tile. |

## Navigation behaviour

### Route and camera

- One shared route geometry pipeline for Apple Maps and MapLibre; Apple `MKDirections`, Valhalla and OSRM remain explicit providers and are never mixed silently.
- `RouteLineScale` keeps one core width curve; preview and guidance now share the 6.7 pt core instead of a preview width step.
- Whole-route fitting includes waypoints and MHD legs, measured insets and generation-keyed cancellation.
- J1 keeps the stopped puck stable, the camera anchored to the live panel edge, and MapKit pitch projection calibrated without moving the accepted route.
- J2 keeps the traveled gray slice and untraveled blue ahead atomic: one progress anchor feeds both slices, with a stable hold against GPS jitter and route-revision rebasing.

### Traffic colours

- `RouteTraffic` in core is the single deterministic slicer: overlap resolves by highest severity, adjacent equal severities merge, and traffic is clipped to the untraveled part.
- Confirmed measured spans replace the full active core in both renderers; the existing wide casing remains coherent underneath. Blue remains where no measured span applies; gray remains for the traveled part.
- Traffic OFF clears route spans and Apple basemap traffic in both preview and guidance.
- Severity-only/freshness-only refreshes change the MapLibre rebuild key and Apple interval revision even when span count and bounds stay the same.
- Valhalla/Apple Directions have no measured per-segment route data. During guidance with Traffic ON, public Apple MapKit surrounding-road traffic is the fallback; MapLibre stays blue. Ordinary blue is explicitly not presented as proof of free flow (Layers scope note).
- Directed-flow matching is pure and test-covered: source geometry, endpoint coverage, median offset, heading, confidence and observation age. Opposite carriageways, frontage roads, off-route ramps, stale and low-confidence data are rejected. No production flow adapter is active because no authorized feed/credential is configured.

### Lanes and speed-limit HUD

- A compact ordered `LaneStrip` appears below the active maneuver whenever ≥2 reliable provider arrows exist; advice is optional.
- Valhalla `lanes` are parsed in physical left-to-right order. The old parser treated an omitted `valid` flag as false, dropping most real unranked lanes; it now treats direction-bearing lanes as usable and preserves explicit `valid`/`active` masks.
- Only provider-active lanes (or an explicit valid/invalid split when no active lane exists) are highlighted. All-valid unranked lanes show honest arrows with no “Use … lane(s)” claim.
- Synthetic merge geometry, textual lane hints and Apple `MKRoute.Step` provide no lane strip.
- `NextLimitTile` above the current 66 dp sign is now 56 dp wide with a 36 dp sign base, 4/3 dp padding, tighter spacing and compact secondary text. The current `SpeedLimitSign(limitKmh, 66.dp)` and speed readout are unchanged. Metric/US rectangular signs, increase/decrease boundary updates, animation and VoiceOver remain.

### Signals and crossings

- Signals are navigation-relevant only during active guidance; ordinary browsing keeps the broader viewport set.
- STOP signs, pedestrian crossings, level crossings and railway signals keep distinct provider-backed symbols.
- The 17. listopadu same-direction light uses route bearing/side evidence and never becomes a generic viewport signal.
- “Use lane” copy is emitted only from a real maneuver lane recommendation.

## Transit behaviour

- Oběhy remains the primary live vehicle/stop source inside Czechia; Transitous stays the A→B planner and the source for absent services. Outside Czechia, Transitous is used. Manual choices remain manual.
- B.3 loads cross-city lines across successive viewports (Olomouc → Brno → Vienna → Olomouc) with an LRU window cache and per-window backoff; panning back reuses valid windows.
- C caches native SF Symbols for transit vehicles/stops/icons, uses `.publicTransport` filtering on Apple POIs and keeps planned walk legs dotted.
- Live vehicle snapshots require a verified fresh position; stale rows remain status-only; scheduled services including FlixBus never become live markers.
- Distinct states remain: off, no Transitous live feed, outside Oběhy coverage, empty viewport, stale-only, 422/429/error. A failed cell does not discard working cells; 429 pauses the layer; late answers cannot repopulate after layer-off or route change.
- Oběhy stationary refresh is now 15 s check / 25 s cell revalidation / 45 s provider freshness, producing roughly one real refresh per 30 s. Revalidating a cell never refreshes an old provider position; `positionAt`/`lastSeen` observation age remains authoritative.
- Waze reports keep their existing 90 s guided / 120 s same-area / 5 s different-area / 60 s failure windows. The documented Partner Hub GeoRSS feed is 2-minute cadence and requires partner polygon access; with no such access, faster polling is blocked by policy, not silently enabled.

## Recorded provider evidence

- **Oběhy:** an aligned Brno cell (`16.5,49,16.75,49.25`) returned HTTP 200 from `/api/v1/vehicles`. Headers: `cache-control: no-cache`, `cdn-cache-control: max-age=5`; no `Retry-After`. The public OpenAPI documents only 200 for `/vehicles` and no rate-limit/cache contract.
- **Valhalla:** public FOSSGIS `/route` with `turn_lanes: true` returned lane arrays in Prague (7 maneuvers, 4 with lanes), Munich (11/4) and Vienna (15/10). Typical fields: `"directions": 2/64/66`, optional `"active": 64`, rare `"valid": 64`; unranked lanes normally omit `valid`.
- **Waze:** official partner data feed is documented as updated every 2 minutes and is issued per partner polygon through the Partner Hub. No Kite partner feed/key is configured.
- These are provider/API probes, not iPhone rendering evidence.

## Apple Maps / MapLibre parity

| Area | Apple Maps | MapLibre |
|---|---|---|
| Overlay order | `MapOverlayPlanner` + `.aboveLabels` membership + detach-before-insert; unchanged dense fast path | Existing style source/layer order |
| Route/traffic | Shared `RouteLineScale`, full-width `traffic-*` overlays above active core; native fallback only when no measured spans | Same width curve and slicer; traffic layers above route, wide edge casing |
| Transit | Shared snapshot overlays/annotations, stable ids | Existing transit layers |
| Live vehicles | Shared fresh-only items, annotation hit test, source/age detail | Same store/filter/pins |
| Panels/search | Shared Compose UI and measured map | Same Compose UI and MapLibre viewport |

## Verified locally vs pending

**Verified locally (Windows host):**

- 54 suites / 599 core JVM tests, 0 failures.
- `:shared:compileKotlinIosSimulatorArm64` BUILD SUCCESSFUL.
- `swiftc -parse` exit 0 (syntax only).
- `bash -n .github/ios/shared-app.sh`, YAML parse of `fast-ipa.yml`, `git diff --check` clean (LF/CRLF notices only).
- Device-only Gradle/framework command inspection: single `ios-arm64` Release slice.
- Recorded Oběhy/Valhalla/Waze provider probes above.

**Verified by Xcode CI:** pending the single final push. No CI artifact or Xcode Release run exists yet for `76fe95b`.

**Pending physical iPhone 14:**

- Install final `Aurora-Kite-iOS-Fast.ipa`; match `DEVICE-TEST-BUILD.txt` SHA to the pushed commit/run.
- Olomouc **Pavlovická** and **Autobusové nádraží**: stops, boards, live vehicles, source/age, stale/empty/error/outside-coverage.
- Reproduce **Fotka 1/2/3/4** at the same locations/zoom and inspect route/transit/HUD/panel alignment.
- Video the stopped vehicle/puck for jitter, camera wobble, progress hold and atomic gray/blue seam.
- **Hodolanská / 17. listopadu**: same-direction light, STOP/crossing layers and lane cards in real guidance.
- **Olomouc → Brno → Vienna → Olomouc** cross-city transit lines: cache/backoff, no stale/duplicate lines, both renderers.
- **Branka u Opavy** Valhalla preview → Start with Traffic ON: native Apple preview traffic, native guidance fallback, no fabricated route spans, Traffic OFF clears all.
- A measured Google route: full-width intervals, exact seams, severity refresh, reroute clearing, alternatives distinguishable.
- Valhalla lane arrows in Czechia and abroad: straight-through past turn-only lanes, dedicated turns, unranked arrows, active recommendation, EN/CZ copy, passed/reroute clearing, Apple step with no strip; reverse direction and both left-/right-hand traffic.
- Compact **56 dp** `NextLimitTile` vs **66 dp** current sign for `50→90 in 500 m`, `90→50`, `130` and US rectangular mph; large text, light/dark, VoiceOver, no clipping/overlap.
- Oběhy ~30 s real refresh over three or more timestamps; stale positions never live.
- Waze blocked status: no partner feed configured, no shortened polling.
- Apple/MapLibre, standard/satellite, dark/light, Dynamic Type, safe areas, VoiceOver, iPad/landscape where supported.
- Physical frame-time/dropped-frame and request-count capture.

## Fast IPA workflow

`.github/workflows/fast-ipa.yml` is intact:

- runner **`macos-26-intel`**, **`timeout-minutes: 360`**;
- `.github/ios/shared-app.sh device` links only `:shared:linkReleaseFrameworkIosArm64` and creates the single-slice `KiteShared.xcframework`;
- a `plistlib` check asserts one `ios-arm64` device slice, no simulator variant, and the framework binary;
- core JVM tests, XcodeGen, unsigned iOS arm64 Release, widget `.appex` check, ad-hoc deep strict signing, IPA integrity, `DEVICE-TEST-BUILD.txt` and `Aurora-Kite-iOS-Fast` upload remain.

The generated `DEVICE-TEST-BUILD.txt` still says “509 incl. Stages A–G” from the previous cycle. The workflow was not modified in Stage I; the authoritative local suite is 599 tests.

Push `feature/aurora-ios` once for the exact final SHA. No Android workflow, Full Verification or merge is requested.
