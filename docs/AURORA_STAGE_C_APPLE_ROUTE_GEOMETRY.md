# Stage C — Apple Maps blue route, geometry, native provider and editable endpoints

Branch: `feature/aurora-ios`, built directly on Stage A overlay management (`e5ed2b3`).

## 1. Renderer / width / geometry audit

### Color

- One token: `MapLineStyle.ACTIVE_COLOR_LIGHT = #007AFF` and
  `ACTIVE_COLOR_DARK = #0A84FF`, i.e. the public light/dark appearances of `UIColor.systemBlue`.
  The contract selects the theme value; MapLibre's style uses the same token. No claim is made that
  either value is an internal Apple hex.
- The main route is one solid stroke. There is no purple/teal gradient. The cyan `#009FF5` token is
  reserved for the maneuver preview. Driven gray, alternative gray, traffic colors and the preview
  highlight remain distinct; transit rides keep `colorHex` from the operator.
- The casing is a thin dark contrast edge, not another colored route stroke.

### Width

- Added core `RouteLineScale`: one continuous curve from zoom 10 (0.80×) through 14 (≈0.99×) to 18
  (1.18×), clamped outside that range. Core and casing use the identical scale
  (`casing = (base + casingExtra) * scale`).
- Apple: every owned polyline stores its base width and current core/casing widths. The renderer uses
  the current core width and the casing draw uses the matching casing width. Zoom changes recompute
  widths only after a meaningful 0.08 zoom step; geometry and overlay identity are never rebuilt for
  a width change. The old `exchangeOverlay(at:withOverlayAt:)` path stays removed.
- MapLibre: the same curve is emitted as a `line-width` zoom expression for route, casing, driven,
  alternative and traffic layers. No per-frame style update and no geometry regeneration is needed.
- Cap/join are `.round` in both. Apple draws the casing and lets `super.draw` paint the core exactly
  once. No index-based swapping was reintroduced.

### Geometry

- Added `RouteGeometry.clean` (consecutive invalid/duplicate point removal only) and
  `RouteGeometry.joinLegs` (duplicate boundary removal; a real gap >2 m is rejected instead of
  drawing a fake connector). No simplification, smoothing, reordering or artificial intersection
  handling is applied; real road detail is preserved.
- Apple native route conversion keeps `MKRoute.polyline` order/detail, cleans only exact duplicates,
  and derives maneuver locations from the same `MKRoute.steps` distances. A waypoint trip chains
  Apple legs and rejects disconnected joins. No geometry is borrowed from another provider.

## 2. Explicit Apple Maps route provider

- `RouterChoice.APPLE` (label **Apple Maps**) is an explicit Settings choice. `Automatic` keeps the
  existing Valhalla-first/OSRM/Google path so existing lane guidance and user settings are unchanged;
  Apple is never silently mixed into Automatic or into another provider's result.
- iOS bridge: `App/Sources/AppleDirectionsHost.swift` implements public `MKDirections`:
  - `MKRoute.polyline` gives the geometry;
  - `MKRoute.steps` give the instructions/distances from the same route;
  - `MKRoute.distance` and `expectedTravelTime` give distance/duration;
  - alternative routes use `requestsAlternateRoutes`.
- Profiles: automobile and walking are native; cycling uses `MKDirectionsTransportType.cycling` on
  iOS 26+ and returns a clear unsupported error on older systems; transit planning stays Transitous
  and is not faked as an Apple route. Avoid-highways/tolls are refused by the Apple provider with a
  visible explanation because `MKDirections` cannot honour them here. A failed Apple request returns
  an error; it never silently borrows Valhalla/OSRM/Google geometry or steps.
- `routeSourceLabel` shows **Apple Maps** on the route card. Apple geometry is independent of the
  Apple basemap: switching basemap never changes the provider's shape or steps.
- A request token (`LatestRequest`) invalidates older route answers after origin/destination/mode/
  swap changes; Apple and existing providers share the same stale-answer guard.
- XcodeGen: `App/Sources/AppleDirectionsHost.swift` is included automatically because `project.yml`
  sources `App/Sources` as a directory; no project.yml change is needed.

## 3. Editable endpoints and map picker

- `DirectionsState` remains the single model. Added `setDestination` (preserves origin, stops, mode
  and options), `navigateFromCurrentLocation` (explicit A→B preview choice), symmetric
  `EndpointPickTarget`, and a destination picker.
- `StopPicker` now serves **From**, **To** and **Add stop**: search, Home/Work/Saved places, and
  **Choose on map**. `My location` remains the default/resettable origin even with GPS off.
- **Choose on map** closes the picker and shows a fixed centre pin plus explicit localized
  **Použít jako start / Use as start** or **Použít jako cíl / Use as destination**, with
  **Zrušit / Cancel**. A tap moves the map under the pin; panning works naturally. Confirm takes the
  camera centre as authoritative coordinates and reverse geocoding only supplies a label. Cancel
  leaves the existing selection, waypoints and route untouched.
- Both slim and full endpoint cards are tappable. Swap is a real endpoint swap for a manual A→B plan
  (B→A, waypoints reversed to keep the corridor) and the existing "destination → my location"
  reverse when no manual origin exists. Every edit goes through `loadAllModes`, whose
  `LatestRequest` token rejects stale answers.
- A plan with a manual origin is still a full preview. The panel offers **Navigate from here** which
  explicitly clears the manual origin and reloads from the current position; keeping the preview is
  the no-op path. A manual origin is never silently overwritten.
- Core `RoutePlanning` centralizes manual-origin/current-location/reversed/waypoint endpoint rules
  for tests and AppModel.

## 4. Core tests

`android/core/src/commonTest/kotlin/app/kite/core/AuroraStageCRouteTests.kt` covers:

- one continuous width curve at zooms 10/14/18, casing/core consistency, same scale for every role,
  clamping;
- geometry cleanup preserves loops/order and removes only consecutive duplicates; leg joins drop the
  shared boundary and reject disconnected legs;
- manual origin with no GPS, my-location default, reversed waypoint order, true manual swap,
  destination edit preserving origin/waypoints;
- explicit Apple provider uses only the native result, missing bridge errors without fallback,
  stale-request rejection via `LatestRequest`, and mode availability (transit remains separate).

Commands: `.\gradlew.bat --no-daemon -PcoreOnly :core:jvmTest --rerun-tasks` and
`.\gradlew.bat --no-daemon -PnoAndroid :shared:compileKotlinIosSimulatorArm64` from `android/`.

## Still required on Apple hardware

- Xcode/Swift typecheck and build (`AppleDirectionsHost.swift` uses MKDirections; the local Windows
  toolchain can only parse Swift syntax).
- Real width measurement at three zooms in 2D and tilted 3D, light/dark, against the Apple Maps
  visual reference; the core test proves the curve, not screen pixels.
- Physical iPhone 14: explicit Apple provider drive/walk (and cycling only on supported iOS), route
  quality through junctions/roundabouts/bridges, endpoint search/Saved/map picker for both ends,
  cancel/swap/waypoint preservation, missing-GPS manual origin, and the "navigate from here" preview
  choice.
