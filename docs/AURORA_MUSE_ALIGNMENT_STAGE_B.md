# Alignment cycle — Stage B: real signal delivery to the renderers

Scope: Stage B only (mapped road signals reaching a visible icon), on top of
Stage A (`7eaf49c` + correction `9ac0447`). No push, no IPA.

Boundaries distinguished throughout: **queried** (Overpass window answered) →
**parsed** (`parseSignalNodes`) → **accepted** (`signalsOnRoute` topology/
direction) → **held** (`Navigator.routeSignals` / prefetch `ready`) →
**selected** (`Signals.guidance`/`planningLights` at the live zoom/bounds) →
**visible input** (snapshot `signals` / MapLibre `vela-signals` shapes).
Historic fixtures passed at parsed/accepted; the failures below were at
selected/visible-input, which is why the device showed nothing.

## Root cause 1 — guidance gate permanently false on a real drive (both renderers)

Both renderers computed `Signals.guidanceActive(nav.signalsActive, directions != null)`.
`AppModel.directions` is deliberately retained for the whole drive —
`startNavigation()` never clears it (only `endNavigation()` does) — so the
planned-state boolean was permanently true, `guidance()` returned an empty
selection, and the planning branch was unreachable while `nav != null`.
Deterministic on every drive, any fetch speed/zoom: `routeSignals` could be
full (`prefetch=ready(N)`) while the renderer input stayed empty.

Fix: the gate's second input is now the editor actually open over the drive —
`nav.itinerary != null` — in both renderers and in the diagnostics recompute
(`AppleMapContract`, `KiteMap`, `Diagnostics`). The retained plan is not
cleared; planned paint (`planningLights` from the same evidence) and guidance
now agree on one evidence set across Start. An open itinerary editor still
wins (no overlay over the editor), as before.

## Root cause 2 — planning lights absent at whole-route fit zoom

`PLANNING_MIN_ZOOM` was 11; a ≳9 km route fits below that in portrait with
panel insets, so planning showed nothing until a manual pinch-in. Floor is
now 10 (the route-line scale minimum) with a tighter 16-marker cap at
10–11; existing planning assertions moved 10.9 → 9.9 accordingly. The
MapLibre road-signal layer already keyed off the same constant.

## Root cause 3 — guidance signals vanish in wide follow framing

`MIN_ZOOM = 14` gated all guidance selection, but the FAR follow band
(1750–1800 m across; ×1.4 with Wider ≈ 2520 m) reads zoom ≈13.4/12.9 at
Czech latitudes — despite a camera comment claiming signals stay in range.
Guidance now has its own floor `GUIDANCE_MIN_ZOOM = 12.5` with density bands
(30 < 13.5 ≤ 60 < 14.5 ≤ 90 < 15.5 ≤ 120) in `Signals.selection` when
`traveledMeters` is set; the legacy viewport path keeps `MIN_ZOOM`.
MapLibre's rail-signal layer floor follows the guidance floor.

## Root cause 4 — delayed reply while standing at Start (callback slot)

`RouteSignalPrefetch` has one `readyCallback` slot. A default-callback
`warm()` (Navigator's retry shape) overwrote a registered merge/repaint
callback with a no-op while a job ran, so per-window publishes updated
`peek` silently and guidance only merged at whole-batch end; a loaded
`warm()` and a covered `extend()` dropped new consumers entirely until
progress moved. Fixes: `onReady` is nullable and a callback-less warm never
clobbers; loaded `warm()` and satisfied `extend()` invoke the new consumer
once with current evidence; both Navigator retry sites pass the explicit
merge callback. Slow-mirror latency itself (8 s stagger × sequential
windows) is unchanged — near windows now publish to guidance as they land.

## Diagnostics (copyable, reachable during guidance)

Settings › Diagnostics gains **Map diagnostics → Copy map summary**, and the
same action is added at the foot of the **Layers sheet**, which is reachable
over live guidance (NavigationOverlay suppresses the Settings tabs while
navigating). No new map clutter. The report is built by
`buildMapDiagnosticsReport` and recomputes the selection with the identical
gate/selection calls both renderers use at the current camera, so
`shown=` is the actual gated renderer input — during the old failure it
would read `held>0, prefetch=ready(N), shown=0`. Contents: build, renderer/
look, navigating/following/routeGeneration, route source + guidance/bundle/
fallback + vertex count, arrow gap (`gapAtAlong`, `projectOffset` metres),
camera zoom, prefetch status/coverage, held signal counts by kind, and
selection total/inViewport/shown/dropped. No coordinates, street/place
names, destinations or credentials; nothing is sent anywhere (clipboard
only, on tap).

## Evidence

New `AuroraStageBSignalDeliveryTests` (production seams):
gate contract with retained plan + open-editor case; planned→guidance
continuity on the same evidence; reroute replaces the shown set; guidance
floor at 13.4/12.9 vs viewport strictness; planning at fit zoom 10.5;
gated delayed reply with callback-clobber attempt; loaded-warm and
covered-extend hand-over. The two prefetch tests are red on the previous
`RouteSignalPrefetch` (callback count 0) and green after; zoom/planning
cases fail under the old 14/11 floors by construction (existing suites
asserted emptiness there).

- `.\gradlew.bat --no-daemon -PcoreOnly :core:jvmTest` — **728 tests, 0 failures**.
- `.\gradlew.bat --no-daemon -PnoAndroid :shared:compileKotlinIosSimulatorArm64`
  — **BUILD SUCCESSFUL**.

Left unchanged, deliberately: Swift `.defaultHigh` annotation priority
(device-only collision question; MapLibre allows overlap), the dead
never-bumped `signalVersion` and empty viewport store (harmless; guidance
is route-only by design), and acceptance topology strictness (fixtures
incl. real Olomouc captures pass; opposite/side-road objects stay out).

## Still to verify on iPhone (not claimed)

- Live drive: lights/STOP/level crossing appear in planning at fit zoom,
  at Start while standing (slow first window), in FAR/WIDER framing, and
  after reroute; explicit itinerary editor hides them, closing restores.
- One real forward/reverse signal pair, STOP and level crossing captured
  on device (Olomouc + one international case) with the copied diagnostics
  attached; annotation collision verdict at `.defaultHigh` in dense areas.
- Layers-sheet copy action reachable over guidance in EN/CZ, 44 dp target.
