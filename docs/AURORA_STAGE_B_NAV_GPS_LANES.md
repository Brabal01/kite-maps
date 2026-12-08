# Stage B — navigation POI stops, one GPS state, straight-ahead lanes

Branch: `feature/aurora-ios` · Stage A approved at `fdc7bc1` + `e5ed2b3`.

## 1. Apple POI / first long-press during navigation

### Baseline cause

`AppleMapView.ios.kt` returned before the model saw either gesture:

```kotlin
override fun onMapLongPressed(...) {
    if (model.nav != null || model.directions != null) return
    ...
}
override fun onApplePlaceSelected(...) {
    if (model.nav != null || model.directions != null) return
    ...
}
```

`Navigator.addStop(p)` also mutated `stops` first and only then started a quiet reroute:

```kotlin
stops = listOf(p) + stops
speak("Adding a stop at ${p.name}.")
lastFix?.let { reroute(it, quiet = true, adding = p) }
```

If routing failed, the stop was removed in a caught callback. There was no explicit stop context, no loading/error state, and no request token, so a late answer could act on a newer selection.

### Fix

- During an active navigator (`nav != null`), a real Apple POI tap and the first valid long press open
  `AppModel.navPlace` instead of returning early or dropping a planning pin. Planning previews keep
  the old guard.
- `ui/Navigation.kt` renders a compact `NavPlaceCard`: place name/address, explicit
  **Přidat zastávku / Add stop**, close, loading spinner and a localized error. Opening or closing it
  only changes the context state; navigation, the destination and the route stay untouched.
- `Navigator.addStop` is transactional: it computes the proposed `[new stop] + existing stops`
  route first, and only on success assigns `stops` and adopts the route. Existing waypoint order is
  preserved. On failure the active route, progress and voice state are unchanged.
- A request counter plus `routeGeneration` invalidate stale answers. A new POI/long-press selection
  or dismissal invalidates an in-flight add. A reroute/faster-route adoption while the add is in
  flight cannot be overwritten by the older answer.
- The route is computed from a fix at most 15 s old, otherwise from the snapped route position; it
  never silently routes from a two-minute-old cache.

## 2. Photo 7: two GPS banners at once

### Baseline cause

Two independent UI paths described the same GPS state:

1. `AppModel.centerOnUser()` set `notice = LAST_KNOWN_LOCATION_TEXT` (or `WAITING_LOCATION_TEXT`)
   and a 20 s timeout could replace it. `Browse.kt` rendered any `notice` in `NoticeBanner`.
2. `StatusCards` independently inspected `LocationService.last` and could render
   "Location is uncertain · GPS accuracy is about 1414 m" in the same frame.

`locationChanged()` cleared only `WAITING_LOCATION_TEXT`, not `LAST_KNOWN_LOCATION_TEXT`, and a
coarse fix (>200 m) did not satisfy the recenter intent unless approximate permission was allowed.
The map stayed at the neutral London camera because the first-fix centring requires a precise/usable
fix, while two banners talked about a location the camera had not adopted. That is also why the
default camera could look like a user position: the UI text, not the camera, made the claim.

### Fix

- Added `GpsStatusRules.resolve` / `GpsStatus` in core: exactly one kind —
  OFF → SYSTEM_OFF → PRECISE_OFF → LAST_KNOWN → UNCERTAIN → WAITING → OK. A stale coarse fix is
  LAST_KNOWN, never LAST_KNOWN + UNCERTAIN. A fresh precise fix is OK immediately, which ends all
  waiting text even before the camera intent is consumed.
- `StatusCards` in browse uses that one resolver. The GPS `notice`/timeout path is removed, so
  `NoticeBanner` cannot add a second GPS line. The last-known card says it is using the last known
  fix, not a live position; the uncertain card says the map stays at its current view until a
  reliable fix arrives. With no fix and no explicit request there is no "you are here" claim.
- Navigation uses the same resolver for one GPS pill. `estimating`/`gpsLost` keep precedence, then
  LAST_KNOWN / UNCERTAIN / WAITING; only one is rendered.
- `locationChanged` now consumes an explicit recenter before the route-fix gate, so a fresh
  approximate fix can satisfy a user who allowed approximate location. A fresh precise fix resumes
  follow in the same callback. A manual pan still clears the request and is not overridden.
- GPS layers are explicit:
  - `LocationService.coreLocationLast` — newest raw Core Location/platform fix (diagnostic, not used
    by the map);
  - `LocationService.last` — the accepted session fix (single `CLLocationManager`, no second owner);
  - `Navigator.lastFix` + `progress` — route-accepted fix and its snapped route state;
  - `NavGlide.displayedCoord` / `PuckMotion` — the projected puck the camera and renderer share.
- `GpsFilter.rejection` and `LocationIntake.lastRejection` now record reasons (`NON_FINITE`,
  `OLDER_THAN_ACCEPTED`, `WORSE_CACHED`, `IMPLAUSIBLE_JUMP`, `TOO_OLD`). Debug/diagnostics print
  reason, age and accuracy only, never coordinates.

## 3. Straight-ahead lanes at the nearer intersection

### Baseline cause

The banner took `nav.nextManeuver` from `RouteTracker.progress.nextIndex`, which deliberately skips
silent maneuvers. A provider straight-through step with its own `lanes`/`lanesAt` could sit before
that next spoken turn and be skipped entirely, so the banner showed a later turn and its lanes (or
no lanes). `thenManeuver` also hid the following turn beyond 300 m, which removed the "Then" context
for a straight lane approach.

### Fix

- Added `LaneGuidance.resolve` in core. In DRIVE mode it scans **all** maneuvers, including silent
  ones, for a `STRAIGHT` step with `Maneuver.usableLanes` (`lanes` kept only when `lanesAt` belongs
  to that approach). It picks the nearest lane point ahead within 1500 m and strictly before the
  next spoken maneuver. The lane point comes from `lanesAt` (or the maneuver's `alongMeters` when
  the provider omitted it).
- `Navigator.laneAhead` exposes that state. The banner then renders explicit
  **Pokračujte rovně / Continue straight**, the exact provider lane list in provider order and the
  distance to the lane point; the next real directional turn sits in a localized **Poté / Then** row.
  This also applies when the straight lane approach is itself the current spoken instruction. After
  the lane point is passed the state disappears and the ordinary turn banner returns.
- Missing/mismatched lanes, walking/bike mode, a genuine roundabout, a turn before the lane point
  and a lane point beyond the heads-up window all return null. No lane count or recommendation is
  invented.
- When a straight maneuver with provider lanes is itself the current instruction, `thenManeuver`
  keeps a real following turn visible up to 1.5 km instead of hiding it at 300 m.

## Tests

`android/core/src/commonTest/kotlin/app/kite/core/AuroraStageBGpsAndLaneTests.kt` covers:

- photo 7: recent coarse → UNCERTAIN only; stale coarse → LAST_KNOWN only; no fix → no claim unless
  a request is armed; fresh precise → OK/waiting ended; permission and precise-location priority;
- approximate permission satisfying an explicit recenter without pretending it is precise;
- concrete rejection reasons and the intake's last rejection;
- straight lanes before the next turn, exact provider order, a current straight lane approach,
  missing/mismatched lanes, passing the lane point, self-crossing route order, walking/bike and
  roundabout rejection, heads-up window and a turn before the lane point.

Commands: `.\gradlew.bat --no-daemon -PcoreOnly :core:jvmTest` and
`.\gradlew.bat --no-daemon -PnoAndroid :shared:compileKotlinIosSimulatorArm64` from `android/`.

## Still required on Apple hardware

Xcode/Swift typecheck, simulator and physical iPhone 14 LiveContainer tests remain: first POI tap
and long press in nav, Add stop loading/error/rollback, pan/search/return to follow, photo-7-style
cold start with approximate/coarse GPS, and a real multi-lane straight-through intersection.
