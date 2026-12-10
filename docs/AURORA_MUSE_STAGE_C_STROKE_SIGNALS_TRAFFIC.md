# Muse Stage C — traveled stroke, route signals, route congestion

Checkpoint on `feature/aurora-ios`, parent Stage B correction `0052e1b`. Stage C only:
no push, no IPA. Local SHA is in the handoff message.

## 1. Gray traveled-stroke flicker (cause at the transaction level)

Traced: Navigator progress → `RouteProgressHold` → contract slice revisions →
`MapOverlayPlanner` → Swift `updatePolylines`/`enforceOverlayOrder`; and the MapLibre
mirror in `KiteMap.renderRoutes`. Two concrete defects:

- **MapLibre used raw GPS progress** (`from = progress.alongMeters`) with only a 5 m
  rebuild bucket: the gray/blue boundary jittered with GPS noise and lagged the puck
  by up to a bucket, so the seam under the arrow visibly stepped/flickered. Apple used
  the hold, so the engines also disagreed.
- **Every held step changed both slice revisions**, so each progress tick replaced
  done+main (+casings) and marked overlay order dirty, running Swift's
  detach/reinsert `enforceOverlayOrder` pass even when the id order was unchanged —
  the one path that can present a missing stroke between remove and insert.

Fixes: `RouteProgressHold` gains an opt-in quantum (default off, existing exact-hold
tests unchanged); **both** engines now use `quantumMeters = 5.0` with the same
route-id + geometry-revision key, so the boundary, revisions and MapLibre rebuild
bucket change only at 5 m crossings and always agree. Swift now skips the
detach/reinsert pass when the desired id order equals the last verified order
(replacements insert above their desired predecessor by construction; additions/
removals/config rebuilds change the order key and still reconcile). Deterministic
planner-transaction tests prove: sub-quantum ticks (incl. jitter and stop/start
creep) produce **zero** overlay mutations; a crossing replaces exactly
casing+done+casing+main+the moved traffic span with `orderChanged=false`; a
severity-only traffic refresh changes only `traffic-0`. Physical frame replay on
the iPhone remains pending (below) — no frame claim is made from host tests.

## 2. Traffic lights / STOP / crossings

Upstream verification was already strong (`Overpass.signalsOnRoute`: directional
tags/facing vs local approach heading, parent-way topology `roadAlongRoute`,
branch-ambiguity rejection, one light per junction; `Signals.selection` drops passed
and >2.5 km-ahead objects in guidance). Gaps closed:

- **Planning now shows verified route-attached traffic lights.** New shared
  `Signals.planningLights` (traffic-lights only, no viewport objects, same bounds/
  zoom/cap selection) wired into both `AppleMapContract` and `KiteMap.renderSignals`
  for the planning surface (no Navigator). STOP signs and crossings stay
  guidance-only; a route editor over a live drive still suppresses overlays.
- **Immediate request + repaint:** selection already warms `RouteSignalPrefetch`;
  it now takes an `onReady` callback (all AppModel warm sites pass `mapTick++`), so
  lights land in planning without waiting for the next pan. The same
  generation/route-id-scoped evidence is shared into Start (`take`/`await` in
  Navigator) — no double fetch on the common path.
- **Reroute near-first:** adoption already launches the bounded first-6 km signals
  query independently of the Valhalla limit matcher and the far full-route answer
  (merge by stable id cannot erase early near-term signals), and clears the previous
  route's objects at `loadCameras`. Alternatives/other-route loads in planning do
  not touch the Navigator's signal set. No browse-wide signals were added; radar
  preferences/consent untouched.

## 3. Route congestion (real directed sources only)

Existing architecture verified and kept: Brno/Waze municipal jam layer (CC BY,
directed geometries, documented levels) is the only independently measured
per-segment source; `TrafficFlowMatcher` applies freshness (≤5 min per-observation
expiry), coverage, median-offset and heading gates (opposite carriageway and frontage
road rejected in existing tests); `TrafficFlowRoute.apply` keeps still-fresh spans on
FAILED, clears only the regional layer on EMPTY/NOT_COVERED, never touches provider
spans, geometry or steps. Lifecycle verified in code: attach at planning publish →
60 s preview refresh loop → carried over Start (init refresh only when empty) →
guidance refresh on fix ticks (≥60 s spacing, generation-guarded) and forced on
adopt/reroute → Traffic OFF clears both engines. Full-width traffic paint replaces
the active core over the **upcoming** part only, including severity-only updates
(revisions include span levels; done/blue seam untouched — planner test above).
Out-of-area honesty: no measured spans → Apple renderer falls back to public MapKit
basemap traffic (`useNativeAppleTraffic`: on in preview, on in guidance only when no
measured intervals, always off with Traffic off); MapLibre stays blue and does not
invent colour. **No Google/paid traffic selector was added**: there is no verified
entitlement for painting the existing keyless feed as a named Google/Apple traffic
choice, and no scraping or billing was introduced. World gap remains exactly the
Brno coverage box (D35/Vienna/world: NOT_COVERED → native Apple fallback or blue).

**Live probe (2026-12-10, this host):** the production Brno query returned
**2 features** inside the 5-minute freshness window (both provider level 3 → app
severity 2), newest observation **2.7 min** old, no transfer-limit truncation —
real observation → eligible segment evidence, counts/ages only.

## Verification actually run

- `AuroraStageCTrafficSignalsStrokeTests`: **BUILD SUCCESSFUL** (7 tests: quantum
  hold stability/rebases; planner transactions for sub-quantum ticks, crossing, and
  severity-only refresh; planning-lights selection incl. zoom gate and passed-drop;
  exact paint tiling; severity-only paint identity; FAILED-keeps / NOT_COVERED-clears
  regional-only with per-observation expiry and geometry untouched).
- Full `:core:jvmTest`: **62 suites, 667 tests, 0 failures** (660 after B + 7).
- `:shared:compileKotlinIosSimulatorArm64 :shared:compileKotlinIosArm64`:
  **BUILD SUCCESSFUL**; `swiftc -parse App/Sources/AppleMapHost.swift` exit 0.

## Pending physical iPhone 14 (explicit)

1. Frame replay of the gray seam under the puck: stopped/creeping/jitter, traffic
   refresh in preview and guidance, reroute and renderer switch — watch for any
   remaining blink at several zooms in both engines.
2. Planning: select a route in Brno and elsewhere — verified lights appear in
   planning at street zoom (both engines), STOP/crossings only after Start; passed
   lights drop in guidance; reroute shows near lights promptly.
3. Brno drive with live jams: colour before and after Start, severity-only repaint,
   Traffic off clears all; outside Brno/D35: Apple native traffic on Apple basemap,
   blue on MapLibre, no invented spans.
