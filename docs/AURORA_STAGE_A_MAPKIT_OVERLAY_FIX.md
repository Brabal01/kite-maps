# Stage A — LiveContainer swipe crash and safe MapKit overlays

Branch: `feature/aurora-ios` · baseline `5ec87ef3a832d93e780e31c7e3ae0aacc02d1ba6`

## Observed failure

`NSRangeException: _oset_objectAtIndex: index 0 beyond bounds for empty ordered set`

Stack:

```
MapKit → AppleMapHostController.reorderOverlays
       → updatePolylines
       → applySnapshotOnMain
       → render
       → snapshotFlow
```

Field reproduction: swiping the navigation instruction banner in the LiveContainer build while
active route layers were on the map.

## Exact source path (baseline)

`android/shared/src/iosMain/kotlin/app/kite/AppleMapView.ios.kt` (`snapshotFlow.collect` calls
`controller.render`) → `App/Sources/AppleMapHost.swift`:

1. `render(snapshot:)` — line 245
2. → `applySnapshotOnMain(_:)` — line 251
3. → `updatePolylines(_:)` — line 396 (call at line 261)
4. → `reorderOverlays(_:)` — line 450 (call at line 446)
5. → `mapView.exchangeOverlay(at: current, withOverlayAt: target)` — line 456

The moving parts:

- `mapView.overlays` is the **flattened public array of overlays from every overlay level**.
- Each `MKOverlayLevel` has its own internal ordered set (the `_oset` in the exception).
- Every owned line is added with `addOverlay(_:level: .aboveLabels)`, so the objects live in the
  above-labels level's ordered set, not in a single array that matches `mapView.overlays` indexes.
- `exchangeOverlay(at:withOverlayAt:)` is **index based**. It resolves the supplied numbers inside
  MapKit's internal per-level store, not in the public flattened array.
- The guard `target < mapView.overlays.count` only proves that a number exists in the public array.
  It proves nothing about the level's internal ordered set, and `firstIndex(where:)` on the public
  array only proves that the object is listed somewhere in that flattened array.
- During a rapid swipe the same flow also removes and re-adds overlays and calls
  `preferredConfiguration`-driven reasserts. MapKit can rebuild/empty the per-level ordered set
  while the public array still reports the objects. Passing `0` into that empty internal set is the
  observed `_oset_objectAtIndex: index 0 beyond bounds` crash.

`reorderOverlays` also computed `target` from snapshot order, not from the objects actually
attached, and each successful exchange shifted the next public index. The guard therefore checked a
different collection than the API actually indexed. A size check cannot make this path safe.

## Fix

### Native host (`App/Sources/AppleMapHost.swift`)

- Removed `reorderOverlays` and every `exchangeOverlay(at:withOverlayAt:)` call.
- Overlay updates are differential: stable id + revision/paint signature decide whether an object is
  untouched, recreated, added or removed. A GPS tick never removes/re-adds the whole set.
- Only a real theme/basemap/navigation `preferredConfiguration` change sets `needsOverlayRebuild`;
  that one pass removes only overlays this host owns and re-adds them in the invariant order.
- Owned overlays live in `.aboveLabels`, so membership and relative order are inspected with
  `mapView.overlays(in: .aboveLabels)`, never the flattened `mapView.overlays` array. A new/replaced
  object is inserted directly above its already-attached desired predecessor, otherwise appended
  with `addOverlay(_:level:)`.
- Reordering uses the public object-based `insertOverlay(_:above:)` API. It is an insertion API, not
  a move: the owned object being moved is detached first, the anchor is re-verified in
  `.aboveLabels`, and only then is the object inserted (or appended if the anchor vanished). Foreign
  overlays are never passed, removed or moved.
- All map mutations run on the main queue. `destroy()` is queued there too and sets a destroyed
  guard before clearing the delegate and owned objects.
- Every render carries a monotonic snapshot ticket; a late/out-of-order snapshot is rejected.
- The native host mirrors the shared planner: blank/whitespace ids, duplicate ids and dead geometry
  collapse deterministically, at most one active route survives, and roles sort base → alternative
  → driven → active route → traffic → maneuver highlight → measurement.

### Shared/core planner (`android/core/.../MapOverlayPlanner.kt`)

- `MapOverlayPlanner.normalize` applies the identity/geometry/one-active-route rules.
- `MapOverlayPlanner.plan` reports only `added`, `changed`, `removed`, `orderChanged`.
- `android/shared/.../AppleMapContract.kt` applies the same normalization to the snapshot before
  the native host sees it.
- `AppleMapView.ios.kt` adds a monotonic snapshot generation, `distinctUntilChanged`, a destroyed
  guard, and reads `previewRouteId` / `routeGeneration` so a reroute or preview change rebuilds
  the snapshot.
- `AppModel`/`Navigator` key a maneuver preview to the adopted route generation; a reroute with the
  same public route id still voids the old step preview. `preview-highlight`, `preview-turn`, the
  MapLibre preview pin and the instruction banner require both the route id and route generation to
  match, so an old step can never leak into a new route.

## Tests

`android/core/src/commonTest/kotlin/app/kite/core/AuroraStageAOverlayPlanTests.kt` covers:

- 0 overlays, 1 overlay, unchanged reassert;
- rapid A → B → empty → A;
- duplicate/blank ids and dead/removed geometry;
- theme/basemap-style reassert and a full owned rebuild;
- reroute while keeping alternatives below the route and highlight above it;
- 36 rapid maneuver swipes with active route/traffic/highlight layers, asserting one active route,
  unique ids, the draw-order invariant and bounded mutations.

Command: `.\gradlew.bat --no-daemon -PcoreOnly :core:jvmTest` (from `android/`).

## Still required on Apple hardware

A Swift parse/compile is not available on this Windows host. The Xcode build, simulator swipe test
and the physical iPhone 14 LiveContainer runtime test remain required before this crash can be
called closed.
