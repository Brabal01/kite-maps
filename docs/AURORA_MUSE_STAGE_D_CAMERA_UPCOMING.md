# Muse Stage D — adaptive follow camera and tappable upcoming steps

Checkpoint on `feature/aurora-ios`, parent C follow-up `0864831`. Separate local
commit; no push, no IPA. SHA is in the handoff message.

## Adaptive follow camera (driving)

New pure-core `DriveCameraPolicy` (in `NavZoom.kt`), wired in
`AppModel.followCamera` **only while follow owns the camera**
(`following && owner == FOLLOW && no maneuver preview`). Manual pan, overview,
alternatives/itinerary overviews and step preview hold other owners and never
advance the policy — they keep the previous plain `NavZoom.view` behaviour, so the
driver's hand is never overridden. Walking/cycling keep their continuous profiles.

- Bands by distance to the next **actionable** maneuver (turn/ramp/roundabout/
  U-turn; straight/depart/arrive/unknown/silent steps skipped via the new
  `nextActionable` scan from the tracker's next index): FAR enter >1400 m / exit
  <1100 m, CLOSE enter <320 m / exit >430 m, APPROACH between — real hysteresis, so
  GPS jitter around a boundary (315↔335 m, 1200↔1400 m) cannot flap the zoom.
- Identity key = route id + generation + next-action index/along: a passed step,
  reroute or new drive reclassifies cleanly instead of inheriting a stale band;
  within a key the CLOSE target blends continuously (60→430 m), FAR is the existing
  widened far view capped at 1800 m across, APPROACH is the existing curve.
  `NavGlide`'s established easing/rate-limit turns targets into motion; panel/
  safe-area anchor math is unchanged, so the arrow stays in the usable space.
- Reduce Motion: the policy returns the speed-only view and never touches band
  state — no distance-driven zoom travel at all. Stale fixes do not move the band
  (the tracker freezes progress; target changes only on fresh fixes).
- Bounds: across clamped 300–1800 m, pitch 35–55° in CLOSE/FAR adjustments; the
  FAR cap is the pre-existing wide zoom, keeping guidance signals inside their
  supported zoom range (z14 gate) at every follow setting.

Deterministic tests drive 4000→0 m: monotonic non-widening approach, bounded
single-step target changes (<25% before glide easing), junction framing preserved
(330 m / 35° at 50 m, roundabout ≤380 m), band stickiness under jitter sequences,
Reduce-Motion invariance, and key-change reclassification.

## Tappable upcoming steps (exact index)

`AppModel.previewManeuverAt(index)` focuses a tapped row by its **real route
index** — never by relative row advancement (`previewTarget` in core decides:
shown-set membership + strictly ahead of the live step, else dropped). It stamps
route id + generation, requests `CameraOwner.PREVIEW`, clears follow, and reuses
the existing direction-aware `framePreview` (arrival bearing up, junction centred
in the free viewport; instant instead of 600 ms under Reduce Motion). All existing
returns apply unchanged: passed preview auto-ends on the next fix, reroute clears
by generation mismatch, recenter/back-swipe/gesture return to live guidance.
Tapping never advances guidance or touches Navigator progress/voice/alerts.
`UpcomingStepsPanel` rows in all three banner flavors (standard, compact highway
pill, straight-lane) are now clickable with the row's own accessibility
description; live navigation, alerts and voice continue underneath.

## Verification actually run

- `AuroraStageDAdaptiveCameraTests` + `NavZoomTests`: **pass** (hysteresis bands,
  monotonic far→pass with bounds, far/close framing values, Reduce Motion,
  exact-index targeting incl. stale/live/passed rejection, real route indices from
  `UpcomingSteps.after`).
- Full `:core:jvmTest`: **64 suites, 676 tests, 0 failures** (670 after C follow-up
  + 6 new).
- `:shared:compileKotlinIosSimulatorArm64 :shared:compileKotlinIosArm64`:
  **BUILD SUCCESSFUL**. No Swift changed in Stage D.

## Pending physical iPhone 14 (explicit)

1. Drive with a maneuver kilometers ahead: view widens a little, then settles in
   smoothly; jitter, stops, stale fixes and panel drags must not pump or jump;
   arrow stays clear of the panel at every band and look (3D/2D/north).
2. Manual pan / overview / alternatives / itinerary / preview at any band: camera
   ownership respected, follow resumes only on explicit recenter.
3. Reduce Motion on: no zoom travel in follow or preview framing.
4. Tap rows 1–8 in each banner flavor (incl. scrolled rows, large text, VoiceOver):
   exact junction preview, back-to-guidance works, guidance/voice uninterrupted;
   tap a row, drive past its junction, confirm single return to live guidance.
