# Alignment cycle — Stage A: blue route line / arrow seam audit

Baseline: `1a3de7f` on `feature/aurora-ios`. Scope: Stage A only (blue-line
alignment). No push, no IPA. Signals (Stage B) and UX (Stage C) untouched.

## Seams separated

| Seam | Verdict |
|---|---|
| Provider geometry (OSRM polyline6, Google E7, Valhalla polyline6, Apple MKRoute) | Faithful decode in all four; no lat/lng swap, no precision truncation (`Json.write` is full-precision). |
| Transformed geometry (`RouteGeometry.clean/joinLegs`, `Geo.slice`) | Clean: duplicates-only removal, slices keep every vertex and share the exact cut point. **Exception: Valhalla leg stitch, below.** |
| Draw transform (Swift `MKPolyline`, MapLibre GeoJSON `[lng,lat]`, casing/core/done/traffic slices, revision-gated reuse) | Faithful: painters consume the snapshot coordinates unchanged; revision changes iff coordinates change. |
| Arrow/camera (`RouteTracker` → `PuckMotion` → native/Compose puck) | **Defect found in the tracker search window, below.** On-route puck easing is along-line; off-route easing between honest fixes is unchanged by design. |

## Root cause 1 — tracker snapped to the wrong leg (arrow/progress seam)

`RouteTracker.update` searched segments `[segment-3, segment+40]` — a **vertex
count**, whose metre span depends on provider density (sparse Apple points vs
dense Valhalla shapes). On sparse geometry the window can reach hundreds of
metres ahead in kilometrage, so on a hairpin / out-and-back / dual-carriageway
return leg a GPS fix biased toward the parallel leg snapped progress to that
leg (second consecutive biased fix passed the jump guard). The blue line was
correct; the arrow, slice seam and next-instruction jumped legs.

Fix (`Misc.kt`): with a previous accepted fix, search by **metres along the
route** — reach = `NavMotion.routeJumpAllowance` (the allowance the outlier
guard already trusts), extended by reported `speed × dt + accuracy` so fast
walkers/cyclists and long-gap re-acquisition are not window-clamped. Global
re-acquisition now compares at dist > 15 m (was 60 m) with the same 15 m
margin, so a parallel leg a few metres closer still cannot steal continuity.
No-previous-fix behaviour is unchanged.

## Root cause 2 — Valhalla via-leg stitch dropped a provider vertex

`ValhallaRouting.parseTrip` unconditionally dropped each later leg's first
shape point and computed maneuver kilometrage from per-leg cumulatives.
When adjacent legs' seam points differ (via snapped onto each leg's own edge),
the drawn line lost that vertex (a chord across the corner) and maneuver
`alongMeters`/`lanesAt` disagreed with the drawn line's own cumulative at
their location vertex.

Fix (`ValhallaRouting.kt`), as corrected after review: drop the seam point
only when it is the shared duplicate (≤ `RouteGeometry.DUPLICATE_METERS`);
keep both genuine seam points when they differ by at most
`RouteGeometry.LEG_JOIN_TOLERANCE_METERS` (2 m, the same rule `joinLegs`
applies to Apple legs); **reject the route cleanly (null → callers keep the
prior active route / Apple steps / next provider) when the seam gap exceeds
tolerance** — never draw an invented straight connector between independently
snapped points. Maneuver kilometrage and `lanesAt` are assigned from the
**joined** line's cumulative at the maneuver's vertex, and a missing or
out-of-range `begin_shape_index` rejects the route instead of being coerced
onto a nearby vertex.

## Settings copy

`ui/Pages.kt` route-provider footer claimed an explicit Apple choice "never
mixes another provider's data" — stale since the verified-Valhalla-guidance /
bundle fallback shipped. Rewritten (EN/CZ) to state the shipped behaviour:
Apple shape kept; Valhalla guidance only where verified, else a complete
Valhalla route; never an unverified mix; the card names the source.

## Evidence (red → green)

New `AuroraStageAAlignmentTests` (production seams, not re-implementations):

- `valhallaLegStitchKeepsNearSeamVerticesWithinToleranceAndKilometrageAgreesWithDrawnLine`
  — baseline: FAIL (leg-2 seam vertex dropped). After fix: PASS (1.2 m seam:
  both vertices kept, kilometrage agrees with the drawn line).
- `valhallaDisconnectedLegSeamIsRejectedInsteadOfDrawingAChord` and
  `valhallaInvalidShapeIndicesAreRejectedNotCoerced` (review correction) —
  previous parser: FAIL both (30 m seam kept as a chord; indices coerced).
  After correction: PASS (null → existing fallback; no chord painted).
- `trackerStaysOnOutgoingLegWhenParallelReturnLegIsCloserToBiasedFix`
  — baseline: FAIL (`along=409.7` on the return leg; puck frame on the wrong
  leg). After fix: PASS (tracker and `PuckMotion` frame stay on the outgoing
  leg, ~210 m).

Commands (from `android/`):

- `.\gradlew.bat --no-daemon -PcoreOnly :core:jvmTest` — **719 tests, 0 failures**
  (717 baseline + 2 new; two walk-arrival regressions found during development
  were fixed by the speed-reach/global-margin terms above and are covered by
  the existing `AuroraB2GpsRerouteTests`).
- `.\gradlew.bat --no-daemon -PnoAndroid :shared:compileKotlinIosSimulatorArm64`
  — **BUILD SUCCESSFUL**.

## Checked and left unchanged (deliberately)

- Google `DirectionsParser.place()` backward step placement with incomplete
  steps: conditional (Valhalla failure + incomplete Google steps + no OSRM
  spare); it cannot move the blue line or puck. Not changed in this stage.
- `PuckMotion` off-route lat/lng easing between honest fixes: endpoints are
  the real GPS positions; only the interpolated path can cut a bend corner
  for a few frames. Snapping it to the route would be dishonest off-route.
  Not changed.
- Apple via-leg along offset (≤2 m per seam, location recomputed on-line):
  below visible threshold; not changed.
- OSRM provider-distance vs geometry cumulative drift: no evidence of a
  material Δ with `overview=full`; not changed.

## Still to verify on iPhone (not claimed)

- Hairpin/roundabout/dual-carriageway drives in 2D and tilted 3D on both
  Apple and MapLibre: arrow stays on the outgoing leg under biased urban GPS;
  no progress-seam jump; preview → Start unchanged (same route object).
- Valhalla via trip whose legs snap the via point differently: blue line
  follows both provider seam points; turn banner distance matches the line.
- Long tunnel/gap re-acquisition still lands on the correct leg (walk +
  drive), and manual pan/camera ownership is unaffected.
- Settings → Routes footer renders the new EN/CZ text without truncation.
