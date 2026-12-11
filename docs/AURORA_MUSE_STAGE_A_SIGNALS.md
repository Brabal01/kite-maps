# Stage A — road controls: real route signal pipeline (field QA pass)

Baseline `b4ed20025570d78e1f190da17a8a2414f1e05430` on `feature/aurora-ios`.
Scope: Stage A only from `docs/AURORA_MUSE_MCP_FIELD_QA_AND_UI.md`. No push, no IPA.
Host verification only — nothing below is claimed as handset-verified.

## First red seams (established with real online data, then traced in sources)

Probe route: OSRM centreline Hodolanská → třída Kosmonautů → Masarykova třída →
17. listopadu/Husova, Olomouc (72 pts, 1193 m), plus the spec's OSM bbox
`17.2650,49.5910,17.2740,49.5980` (14300 nodes, 155 signal/crossing nodes).

1. **Acceptance dropped every real traffic light.** Replaying `signalsOnRoute`
   faithfully in Python over a live Overpass corridor answer accepted **0 traffic
   lights, 0 STOPs, 0 level crossings** (only pedestrian crossings, which planning
   hides and driving filters out). The three true same-approach lights
   (OSM 2934502635, 13547439417, 13056857470; each offset 0.0 m, forward-tagged, on
   their own way) were rejected by the branch-ambiguity guard: at a junction corner
   the departing arm is a second branch within 24 m (offset differs > 5 m), and on a
   dual carriageway the parallel pass is a second branch far along — even though the
   direction tag and the signal's own parent way already proved the approach.
   Opposite-direction lights were correctly rejected by the same code, so the guard
   was the defect, not the data.
2. **The exact-route fetch was one route-wide question.** `alongQuery` asks
   `around:50` at up to 400 thinned route points × 6 signal kinds in a single query
   (`[timeout:40]`). Live today: `overpass-api.de` is at capacity (502) and bans some
   IPs, `overpass.kumi.systems` / `overpass.private.coffee` answer HTTP 200 with an
   HTML db-error body (correctly rejected by `timedOut`/parse checks), and
   `maps.mail.ru` answers but rate-limits instantly (504) under concurrent slots.
   A single 1-centre device-shaped query took 12.0 s on mail.ru; the 72-centre
   route-wide shape could not complete. On failure `alongRoute` returns null, the
   planning prefetch never loads, never repaints, and never retries — and planning
   never consults `RoadCache`, so even previously fetched evidence stayed invisible.
3. **MapLibre planning layer floor.** `vela-signals` (road group) had
   `minZoom = Signals.MIN_ZOOM` (14) while planning selection
   (`Signals.planningLights`) intentionally starts at 11, so MapLibre hid planning
   lights at overview zoom even when Kotlin had selected them.

Swift was inspected end-to-end (stable-id diff in `updateSignals`, per-kind images
in `makeSignalImage`, `.defaultHigh` display priority, snapshot generation guard)
and the Kotlin snapshot triggers (`mapTick++` on prefetch ready, `routeSignals` in
the snapshot flow) — no seam found there; every missing control upstream explained
the device symptom before rendering was reached.

## Fixes

- **`Overpass.signalsOnRoute`**: the branch-ambiguity guard now yields when the
  approach is proven — a resolved forward/backward/both tag, a matching compass
  facing, an explicit all-way STOP (`directionProof`), or the signal's own parent
  way running along the route at the nearest branch (`roadAlongRoute`, already
  required when parent ways exist). Unproven objects between branches are still
  dropped; opposite approaches, side streets and parallel carriageways behave as
  before (existing tests unchanged and green).
- **`Overpass.signalsAlongRoute`** (new): bounded near-first window fetch. Windows
  are contiguous 2 km slices (5 km past 20 km total), each asked as one bbox query
  (corridor box + ~150 m pad) returning signal nodes plus every highway way through
  them (`way(bn.kiteSignals)`), validated per slice, offset back to whole-route
  kilometrage, merged by stable OSM node id, written to `RoadCache` with topology,
  and published window-by-window. Returns null only when no window answered;
  `RouteSignalsResult.complete` separates partial from answered-empty.
- **`RouteSignalPrefetch`**: production path uses the window fetch and publishes
  each window (`peek`/`take` see near evidence immediately; `onReady` fires per
  window). On source failure or partial-empty it falls back to cached usable
  evidence for the exact route (`RoadCache.along`, same topology checks) labelled
  `cache(n)`. `status`/`diagnostics()` distinguish `ready(n)`, `cache(n)`,
  `no-evidence`, `failed`, `loading` — no coordinates — and both renderer
  `KiteSignal` logs now carry it. Legacy test seam (`fetcher`) preserved verbatim;
  `peek` remains read-only.
- **`Navigator`**: Start/reroute (drive and walking) and the >8 km near-first slice
  fall back to the bounded window fetch instead of a second route-wide question.
  Reroute still replaces by route id, merges by stable id, drops passed controls
  via `Signals.selection(traveledMeters)`, and clears the prefetch on id mismatch.
- **MapLibre**: road-signal layer `minZoom` lowered to `PLANNING_MIN_ZOOM` (11);
  guidance selection still gates at 14 in Kotlin, rail layer unchanged.
- **`RoadCache` signal expiry**: records now carry `fetchedAt`; undated or
  >90-day-old evidence is dropped on load and never served (viewport-merge keeps
  the proving answer's age). Topology/direction fields unchanged (schema 2).

## Evidence

- Live Overpass (mail.ru, the only mirror answering at probe time): final window
  query string — HTTP 200 in 10.5 s, 483 elements, no remark. Bounded 12-centre
  variant: 200 in 14.7 s. Bbox corridor: 200 in 8.4 s. Route-wide 72-centre device
  query: instant 504 / no completion. HTTP-200 `remark` timeouts are classified by
  `Overpass.timedOut` and never served as data (unit-tested).
- Offline replay of the new acceptance logic over the captured corridor answer:
  forward route accepts 3 traffic lights (the corner/dual-carriageway positives
  above) and rejects same-junction opposite/side/parallel lights; reverse route
  accepts a *different* set of 2 lights and rejects the forward ones — direction
  symmetry on real data, not fixtures.
- Tests: `:core:jvmTest` full suite **691 tests, 0 failures** — including new
  `AuroraStageASignalPipelineTests` (12: corner, dual carriageway, reverse, STOP
  direction, level crossing own-road vs parallel rail, grade-separated bridge,
  windows, query shape, remark classification, prefetch progressive/cache/status)
  and a cache-expiry test in `AuroraStageACacheTests`.
  `:shared:compileKotlinIosArm64` succeeds (pre-existing warnings only).
  Swift sources unchanged and not compilable on this Windows host.

## Limitations / not verified

- No physical iPhone observation yet; every claim above is host-proven seams only.
- A signal mapped on a road stacked parallel above the route (same 2D direction)
  is indistinguishable without route layer data and remains a known gap.
- Undirected, topology-less objects between two route branches remain dropped by
  design (no invented direction); where OSM has no proof, the app shows nothing.
- Offline: only unexpired cached evidence can appear, and only for routes already
  fetched on this device; a cold offline route honestly shows no controls.
- Mirror availability is external (one was at capacity, two error-served during
  probing); the window fetch races the same mirrors one window at a time.

## Follow-up (review at 9344ef9): generation budget, rolling coverage, antimeridian, remarks

- **Window budget per generation.** `signalsAlongRoute` now takes `fromMeters`/`maxWindows`
  (default batch = 4 windows); a 1000 km route has ~200 windows in total but one batch asks
  at most 4 (~8–20 km). `signalBatchWindows` is the pure planner behind it.
- **Rolling, coalesced coverage.** `RouteSignalPrefetch.extend(scope, route, nearMeters)`
  rolls the same generation forward as guidance progress advances (horizon =
  progress + 8 km); calls while batches run only raise the pending horizon, calls when
  covered/exhausted/in failure-backoff ask nothing. `Navigator.rollSignalCoverage` is the
  single per-progress hook; per-window publishes merge into guidance by stable id.
  Navigator Start/walking fallbacks now coalesce through the prefetch generation
  (`warm` once + `await`) instead of asking behind its back; the old >8 km slice launch
  was removed (initial batch covers ≥8 km; short routes ≤20 km fetch whole at planning).
- **Antimeridian.** `signalWindows` splits vertex runs at |Δlng| > 180° (haversine cumulative
  stays correct across the jump) and `signalWindowBoxes` emits per-run edge boxes with
  twin boxes when the ~150 m pad crosses ±180° — never a near-worldwide min/max box.
- **Remarks are not completeness.** `windowAnswered` requires parseable data **and**
  `!timedOut` **and** no `remark` at all; partially-answered windows contribute usable
  evidence but never advance `coveredUntilMeters` past the first partial window, and
  `RouteSignalsResult.complete` is batch-scoped (`exhausted` tracked separately).
- **Real positives captured live:** STOP node 13464169761 (Sokolovská, `direction=backward`)
  accepted only travelling reversed along its own way; level crossings 12471834144/45
  accepted on the driveway they traverse, rejected from a parallel road. Both distilled
  into `AuroraStageAFollowUpTests` with captured coordinates; deterministic regressions
  also cover the 1000 km batch bound, rolling/coalesced/backoff behaviour, wrapped
  bounds, and remark classification. Full suite: 698 tests green; iOS arm64 compiles.

## Physical iPhone checklist (Stage A)

1. Olomouc: plan Hodolanská → Husova drive; planning (Apple + MapLibre) shows
   traffic lights at whole-route fit without panning/zooming; log shows
   `prefetch=ready(n)`, n ≥ 1.
2. Start: near light ahead at follow zoom; pass it — it drops; STOP/crossing
   appear only in guidance; opposite carriageway lights never appear.
3. Reverse the same route: a different, correct set of lights appears.
4. Reroute mid-drive near a junction: new corridor's near lights appear promptly;
   old route's controls are gone; passed controls do not return.
5. Kill connectivity after one successful plan, re-plan the same route: cached
   lights remain (`prefetch=cache(n)`); cold offline route shows none.
6. Watch `KiteSignal` logs: distinguish `failed` (mirrors down) from `no-evidence`
   (corridor answered empty) from ready counts; confirm no coordinates in logs.
