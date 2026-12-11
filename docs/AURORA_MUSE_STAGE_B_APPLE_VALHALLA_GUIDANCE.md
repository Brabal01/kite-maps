# Muse Stage B — Valhalla instructions on a proven common Apple path

Checkpoint on `feature/aurora-ios`, parent Stage A `ac6581d`. Stage B only:
no push, no IPA. The local commit SHA is in the handoff message for this checkpoint.

## Mode and ownership (unchanged rules, made explicit)

- Fires **only** when the Route Provider is explicitly **Apple Maps**
  (`RouterChoice.APPLE`) and the mode is **Drive**. The Automatic/Apple-basemap
  preference never enters this mode; bike/walk Apple routes keep Apple steps.
- Apple remains the source for the drawn MKDirections shape, route identity,
  progress geometry, ETA/duration, distance and waypoint legs. The merged route
  keeps `source = "apple"`, so `RouteOwnership` still bars it from MapLibre.
- The Valhalla candidate is requested independently with the same user-supplied
  origin, destination and via ordering, and only constraints Apple itself applied
  (no avoid-highways/tolls — Apple rejects those explicitly; no heading — Apple
  ignores it). **No Apple geometry, maneuver or MapKit response is sent to
  Valhalla** (the request carries only lat/lon breaks, costing and options).
  Apple Map Data stays on-device and is displayed only on the Apple basemap.
- Explicit **Valhalla** provider routes never pass through the verifier and keep
  their unmodified same-provider geometry and steps (source check in tests).

## Verification (`AppleValhallaGuide.verify`, pure core)

A complete Valhalla instruction set is installed atomically — before the route is
returned by `Directions.routes`, hence before preview acceptance, Start, or any
Navigator reroute adoption — only when **all** hold; otherwise fail closed:

1. Preconditions: Apple DRIVE route with complete steps, Valhalla DRIVE candidate
   with DEPART…ARRIVE, sane lengths within 8%.
2. Whole corridor, both directions: 50 m samples (100 m ends aside) — median
   offset ≤12 m, ≥99% within 30 m, nothing beyond 60 m; endpoints ≤150 m.
   A near-parallel carriageway (+35 m in tests) fails here.
3. Waypoint order: every user via projects onto both lines in strictly increasing
   order at the same trip fraction (±8%); reordered vias fail.
4. Every candidate maneuver: projection offset ≤25 m, monotonic along-route order,
   approach **and** departure bearings (50 m windows) within 30° of Apple's
   geometry at the matched point (45° at roundabouts), turn-side agreement
   (left instruction on right-bending geometry, straight-through-a-≥45°-bend, and
   turn-on-straight all fail), U-turn needs a ≥120° Apple bend. Intermediate leg
   seams (Valhalla DEPART at a via) are checked as evidence, then dropped.
5. Roundabouts: a candidate roundabout needs an Apple roundabout nearby, and exit
   counts must agree whenever either side knows one (unproven exit fails).
6. Mirror coverage: every Apple turn (turn/slight/sharp/ramp/U-turn/roundabout)
   needs a candidate maneuver within 150 m — a candidate driving straight through
   Apple's junction fails even if its own maneuvers all match.
7. Staleness: mismatched expected Apple route id → `STALE`; in the real flow the
   existing planning/reroute request generations fence late answers before publish
   or adoption, and because adoption is synchronous there is no mid-maneuver swap:
   step identity, arrival and passed-voice state are the merged set from meter zero.

On success the merged route is `apple.copy(maneuvers = …)`: Apple polyline, id,
distance, duration and summary untouched; maneuver words/road/lanes/exits from
Valhalla, locations snapped to the Apple line, distances recalculated from Apple
geometry and monotonic, `lanesAt` re-anchored. On any failure the complete Apple
route is returned with `guidanceFallbackReason` set (visible on the route card as
“Apple Maps · Apple guidance”; success reads “Apple Maps · Valhalla guidance” via
`routeSourceLabel`). Candidate fetch is parallel to the Apple request, bounded by
an 8 s timeout; timeout/no/network → `NO_CANDIDATE` → Apple steps, never a hang
beyond the bound and never a mixed overlay.

## Verification actually run on this Windows host

- `:core:jvmTest --tests AuroraStageBAppleGuideTests`: **BUILD SUCCESSFUL** (8 tests:
  same-road atomic install incl. Apple geometry/id/ETA preserved and original Apple
  route unmutated; parallel carriageway → CORRIDOR_OFFSET; wrong-turn branch and
  straight-through-bend → MANEUVER_BRANCH; roundabout exit mismatch → ROUNDABOUT_EXIT
  and matching exit accepted; off-line maneuver → MANEUVER_UNMATCHED; stale/missing/
  walk/explicit-Valhalla/length; multi-leg via seam checked-then-dropped and
  reordered via → WAYPOINT_ORDER; fallback keeps complete Apple steps + reason).
- Full `:core:jvmTest`: **61 suites, 655 tests, 0 failures** (647 after Stage A + 8).
- `:shared:compileKotlinIosSimulatorArm64 :shared:compileKotlinIosArm64`:
  **BUILD SUCCESSFUL**. No Swift file changed this stage (no `swiftc` run needed;
  Stage A Swift parse result stands for the unchanged host).
- `git diff --check`: clean (LF/CRLF notices only).

## Pending physical iPhone 14 (no device result claimed)

1. Provider = Apple Maps, Drive: route whose shape Apple draws well but whose Apple
   steps are wrong — confirm the card reads “Apple Maps · Valhalla guidance”, the
   blue line/ETA/progress are Apple's, and spoken/displayed turns are Valhalla's.
2. Same-road vs parallel-carriageway and different-branch drives: guidance must fall
   back to complete Apple steps with “Apple Maps · Apple guidance”, never mix.
3. Multi-stop Apple drive (via order preserved), a late/cancelled reroute, an
   alternatives preview + confirm, and a renderer switch mid-preview: no instruction
   swap mid-maneuver, no stale Valhalla set after edits.
4. Native MKDirections validation on device (step polylines/anchors this verifier
   consumes) and real Valhalla candidate latency/timeout behaviour on cellular.

## B-correction (Codex review of `c38799d`)

The first corridor check exempted routes <200 m, skipped the first/last 100 m, and
tested only unsigned distance — a short different branch, a reversed traversal, a
nearby parallel carriageway, or an off-route departure with only DEPART/ARRIVE could
pass. It is replaced by bounded **bidirectional ordered sampling**: uniform stride
(≤25 m, ≥~10 samples even on short routes) from just after the endpoint snap zone
through just before the destination, plus sampled vertices (bounded stride) and
maneuver branch points. Every sample must satisfy proximity (same median/max/fraction
stats), **ordered progress** (projected along-route position never runs backwards
beyond jitter tolerance), and **tangent agreement** (≤50° where both lines are locally
straight; near bends tangent stands down and progress/proximity carry). Actionable
maneuvers now also require non-null approach **and** departure bearings on both
routes — unavailable/degenerate local evidence fails closed as
`MANEUVER_UNMATCHED`. Regressions added: shared-endpoint <200 m opposite paths
rejected, smooth aligned <200 m control accepted, divergent first 80 m on a >200 m
route rejected, reversed-loop ordered-progress rejection, weak-bearing turn
rejected; the visible fallback marker is asserted to be a bare reason token with no
raw locations. Full core suite after correction: **61 suites, 660 tests, 0 failures**;
iOS Kotlin simulator+arm64 compile **BUILD SUCCESSFUL**. Still no push/IPA; physical
device validation remains pending as above.

## Field-QA follow-up (build 27 owner report, checkpoint 9344ef9+0811115)

The owner chose explicit Apple in build 27 and did not get Valhalla instructions:
the tightly-verified mode above fails closed to complete Apple steps, so any
corridor/maneuver/bearing doubt (ordinary curves where Apple's simplified
polyline cuts corners, dense parallel roads/ramps, a candidate arriving after
the 8 s bound) silently-by-label kept Apple's words. That is exactly the
outcome the owner rejects.

**Bundle fallback (this follow-up).** When verification cannot prove the common
path but a valid independent Valhalla candidate exists, the primary route is now
that candidate **as a complete atomic bundle** — its own geometry (full
provider shape), maneuver list including leg seams and lanes, distances and
ETA — drawn on the Apple basemap and labelled `guidanceBundle`
(“Valhalla · on Apple Maps” in preview via `routeSourceLabel`, and in the
expanded active-guidance trip panel). No mixed sets: verified mode keeps Apple
shape/identity/ETA with Valhalla words; alternatives keep complete Apple steps
with `guidanceFallbackReason`; no candidate keeps the accepted Apple route with
the visible reason, and a total Apple failure with a valid candidate returns
the bundle instead of an error. `AppleValhallaGuide.guidedRoutes`/`bundle` is
the pure decision seam; `Directions.routes` is its only caller — preview, Start,
reroute, alternatives and edited-stop paths all inherit the same atomic choice,
and Navigator progress/voice/lanes consume the adopted route's own
geometry/maneuvers from meter zero (no mid-maneuver swaps). The candidate is
still fetched independently (same user origin/destination/vias, no heading, no
Apple content sent anywhere); auditor note: bundle adoption uses the
candidate's own `bearing_before/after` and lanes only.

**Line-accuracy audit (host).** Valhalla shape is decoded at 1e6 and used in
full (`ValhallaRouting.parseTrip`, leg stitching drops only the shared joint
vertex); the Apple snapshot path keeps every vertex (`Geo.slice` only adds
cut points); Swift builds `MKPolyline` from all snapshot coordinates; MapLibre
applies no thinning to route lines. No vertex-loss/offset seam was found on
this host; remaining 2D/3D visual checks need the device (below). Provider
maps can genuinely disagree on some roads (different carriageway/centreline);
the bundle follows the Valhalla road faithfully rather than snapping to Apple
tiles, and the verified mode still prefers Apple's shape when sameness is
proven.

**Tests.** New `AuroraStageBAppleGuideTests` bundle cases: genuine divergence
(parallel carriageway) → coherent bundle with candidate geometry/words/lanes/
id untouched; wrong-branch candidate → bundle speaks its own turns; verified
primary unchanged + alternative keeps Apple steps with reason; null/invalid/
non-monotone candidates → disclosed Apple steps; empty Apple list → bundle or
nothing. One pre-existing Stage C expectation updated to the new contract.
Full `:core:jvmTest`: **703 tests, 0 failures**; `:shared`+`:core` iOS arm64
compile successful. Still host-only: no iPhone observation claimed (parallel
vs same-road drives, curves in 2D/3D, reroute/alternatives/stop edits and
renderer switch remain on the checklist below).

## Source limits

No private MapKit APIs, no simulated production routing data, no trace uploads.
Thresholds are deterministic constants in `AppleValhallaGuide` (Codex-reviewable);
they trade recall for safety: borderline candidates fail closed to visible Apple
guidance rather than risking a mismatched instruction.
