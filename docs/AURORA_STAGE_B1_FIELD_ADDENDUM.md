# Stage B.1 — field addendum: camera ownership, reroute and braking before a turn

Branch: `feature/aurora-ios`, on top of Stage C (`f7aa28e`). No history rewrite was used.

## 1. Braking-to-stop overshoot — exact cause and fix

The field reproduction is a valid approach, a left turn ahead, the driver braking to zero, and a
short delay before the stop sample arrives. The screen arrow kept moving through the junction.

Root cause in `core/PuckMotion.kt` + `NavGlide.kt`:

1. After a moving fix, `advance()` computed
   `ahead = fixSpeed * min(1.2, now - fixAt)` and moved the displayed along-route point toward
   `fixAlong + ahead`. That is a forward coast based on the **last moving sample**, not on the
   confirmed route progress.
2. `push()` returned early for every sample older than 1.5 s **before** looking at its zero speed.
   A delayed but credible stop therefore did not cancel the coast; the next frames kept easing
   toward the old extrapolated target.
3. `push()` also only returned the current shown coordinate for a normal stop sample. The first
   frame after the stop then eased back from the overshot point, producing the brief
   “through the junction then snap back” effect.
4. No maneuver boundary was passed into `PuckMotion`, so nothing prevented extrapolation across the
   next turn while waiting for the next fix.

Fix:

- `PuckFix` now carries `maneuverAlongMeters` (only real turn/roundabout boundaries, not straight
  instructions). `NavGlide` passes the next turn boundary on every fix.
- A credible stop is `speed in 0..0.5 m/s`, good enough accuracy, and an along-route position
  even when the raw fix is slightly off-route (wide turn pocket, offset <80 m). On the **first**
  credible stop, `push()` snaps/freezes the displayed point on the confirmed stop length,
  immediately discarding any previous coast, even when the sample is older than 1.5 s. A late stop
  is marked stale after this clamp, so following frames stay put.
- The previous accepted sample's speed/time is tracked. A drop of at least 2 m/s at >= 1 m/s²
  (for example 12 → 5 m/s) zeroes forward coasting immediately, so the arrow eases only onto the
  confirmed point, not past it.
- While waiting between samples, `advance()` caps forward extrapolation at
  `nextTurn - fixAlong - 1 m` when a confirmed fix is before the boundary, and clamps the displayed
  along-distance to that boundary. The cap is released only by a new accepted fix that reaches or
  passes the turn. This protects against a delayed sample and against an inaccurate one.
- `RouteEstimation` in core bounds tunnel/dead-reckoning progress independently: it refuses to
  extrapolate at a sharply braking vehicle and rejects any proposed estimate at/after the next real
  non-straight maneuver boundary (`-1 m`). `Navigator.estimate` finds that boundary and stops
  estimating there; no estimated fix can advance past the left turn or drop its instruction/lanes.
- The arrow, progress and voice all use the same `Navigator` progress; no premature step completion
  is created. Once a moving fix reaches the turn branch, the boundary changes and the arrow resumes
  smoothly.
- `RouteTracker` now receives the monotonic measurement timestamp and keeps the last confirmed
  progress when one sample projects far ahead. A second consecutive sample is required before a
  large route-position jump is accepted, preventing one outlier from snapping to a parallel branch.
  Genuine repeated off-route evidence still produces `offRoute` for the reroute path.

Deterministic tests (`AuroraStageB1FieldTests`):

- `brakingToStopNeverAnimatesTheArrowThroughTheNextTurn` checks **every** 0.1 s frame before the
  stop and 20 frames after it, asserting the displayed along-distance never crosses the turn/stop.
- `aLateButCredibleStopStillCancelsCoastingImmediately` covers a 2 s-delayed zero-speed sample.
- `aCrediblePullAwayResumesWithoutStickingAtTheBoundary` verifies the cap releases for a genuine
  moving fix.
- `deceleratingApproachTwelveToFiveToZeroNeverOvershootsTheTurn` checks every frame of a 12 → 5 → 0
  braking approach.
- `aLateStopSlightlyOffRouteFreezesTheRemainingCoast` covers a wide turn pocket.
- `routeEstimationStopsBeforeTheNextTurn` and `RouteEstimation.nextTurn` verify that dead reckoning
  stops at a left turn and that a straight step is not treated as a tunnel boundary.
- `oneOutlierPastTheJunctionDoesNotMoveConfirmedProgress` covers one outlier, and
  `genuineConsecutiveDepartureStillBecomesOffRoute` verifies true departure still becomes off-route.

## 2. Camera ownership

Added `CameraIntentGate` in core and wired it into `AppModel`:

- `FOLLOW` — live nav follow and explicit “My location”.
- `MANUAL` — pan/pinch/rotate (preview or planning).
- `OVERVIEW` — whole-route fit.
- `PREVIEW` — banner swipe maneuver preview.

Each request gets a monotonic ticket; a newer request invalidates older tickets, and
`MapHandle`/renderer replacement calls `invalidate()`. `frame()` keeps the existing map-instance,
route-key, route-id and preview checks and now also requires the current camera ticket. A manual
gesture therefore cannot be pulled back by an older whole-route fit or a late camera completion.
The existing `fitGeneration`, route token and `previewManual` behavior are preserved.

Deterministic tests cover rapid `PREVIEW → MANUAL → OVERVIEW → FOLLOW`, a deferred intent, and
renderer invalidation.

## 3. Reroute / outlier behavior

- `RouteTracker.update` has a timestamp-aware continuity guard: a single large projection jump
  returns the last confirmed `Progress` (and restores the previous segment) instead of snapping to a
  far branch. Two consecutive samples are required before accepting the large jump.
- Repeated genuine off-route fixes still increment the existing off-route counter and trigger
  `Navigator` reroute. The existing request/session/route-generation tokens and last accepted route
  are unchanged; the current route/waypoints/camera stay in place while recalculating.
- One outlier does not alter `lastFix`, route progress or reroute state.

## 4. Driving HUD priority

Added `DrivingLayout.visible()` in core and used it in `NavigationOverlay` to shed only the
secondary “Then” row on a short viewport or large text. The arrow, active route, immediate banner,
lanes, speed limit, warning, GPS status and recenter remain in the policy. The layout is
theme-independent.

Deterministic tests cover iPhone 14 (844 dp), reduced height (600 dp), large text (1.5×), missing
lanes, light/dark, and simultaneous warning/GPS/lane content.

## Local verification

- `:core:jvmTest -PcoreOnly --rerun-tasks`
- `:shared:compileKotlinIosSimulatorArm64 -PnoAndroid`
- `swiftc -parse` on touched Swift files
- `git diff --check`

## Remaining iPhone runtime verification

- Real left-turn approach with braking and delayed GPS; confirm no visual overshoot at 60 Hz and
  that the left instruction/lanes remain until the confirmed turn.
- Rapid swipe → pan → whole route → recenter, deferred-layout intent, basemap switch and a failed or
  late route response.
- One real outlier/parallel branch and a genuine off-route departure.
- HUD at iPhone 14 size, reduced height, large text, light/dark, both renderers, with warning and
  GPS status simultaneously.
