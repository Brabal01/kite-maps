# Stage C — Oběhy vehicles disappearing + main filter X (field QA pass)

Baseline `0f7a7ec` on `feature/aurora-ios`. Stage C only from
`docs/AURORA_MUSE_MCP_FIELD_QA_AND_UI.md`. No push. Host-verified seams only;
no handset observation claimed.

## First failing seam (captured real data)

Live capture, cell `17.25,49.5,17.5,49.75` (Olomouc), two fetches 35 s apart:
90 → 87 vehicles, HTTP 200 both times. Moving vehicles' `position_at` advanced
only 14–22 s in that window (60 s-class cadences exist); several listed
vehicles had timestamps frozen across both fetches (e.g. a layover tram at
14:12:55 while fetched at ~14:16, another with `last_seen` 63 s behind fetch
time and unchanged). The store aged pins by the upstream fix timestamp alone
with a 45 s live band, so on a stationary viewport a vehicle whose feed
reports less often than every 45 s crossed into “stale” between the ~30 s
revalidations and its pin vanished — then reappeared at the next fix. That is
the owner’s disappearance, reproduced from the actual store semantics against
captured timestamps.

## Freshness fix — two clocks (`ObehyVehicleStore.snapshot`)

Live now requires **both**: presence (a successful fetch of a cell containing
the vehicle within `presenceMs` = 90 s) and fix age (`position_at`/`last_seen`
≤ `freshMs`, widened 45 s → 90 s). Consequences, each regression-tested:

- Slow-cadence feeds keep live pins across stationary 30 s cycles.
- Transient failures never touch the cache, so still-fresh observations
  survive until genuine expiry (presence/fix bands), then go stale (status
  only, never pins — `freshOnly` selection unchanged), then expire at 5 min.
- A just-fetched vehicle with an ancient fix is stale/expired, never
  relabelled live; a valid empty answer is confirmed removal (cell replaced);
  unreadable 200s were already `valid=false` and remain non-publishing.
- Overlap dedupe keeps the newest fix per provider id with the latest
  presence across cells; stable pin ids unchanged.

Audited and left as-is (evidence in tests): 15 s tick + 25 s revalidation ≈
30 s real fetches on a stationary cell (pre-existing test), per-cell backoff
(422/429/transient), in-flight gate coalescing, late-answer rejection,
cell-boundary pan (new cell due, old rows bounds-filtered but cached),
stop/resume via tick + renderer load paths.

## Main filter X (`TransitModeFilterBar`)

X previously only closed the strip; polling and pins continued. Now, when the
live-vehicle filter is the active target, X:

1. switches the actual **Live vehicles** layer setting off (`transitVehicles`,
   the same persisted switch Layers shows),
2. calls `loadTransitVehicles` synchronously — gate invalidated, tick/fetch
   cancelled, pins cleared (MapLibre `render()` clearing and Apple snapshot
   via `transitVehicleItems` both consume the emptied list),
3. closes the strip — and the auto-open effect now only fires on off→on
   transitions, so the switch-off cannot reopen it.

Saved vehicle modes (`transitVehicleModes`), Lines and Stops are untouched:
Layers → Live vehicles ON restores the prior modes and reopens the strip.
X on the lines target keeps the old close-only behaviour. Decisions are pure
helpers (`transitFilterCloseTurnsVehiclesOff`, `transitFilterShouldOpen`) with
unit tests covering both targets and the on/off transitions.

## Verification

- `:core:jvmTest` full suite: **711 tests, 0 failures** (8 new Stage C tests;
  one pre-existing freshness test updated to the two-clock bands).
- `:shared` + `:core` iOS arm64 Kotlin compile: successful. No Swift change
  (Apple consumes the same `KiteMap` vehicle items/snapshot; both renderer
  entry points route through `loadTransitVehicles`).

## Correction (review of 05ec0de): trustworthy observations only

The first snapshot implementation clamped future timestamps to age zero and
treated a missing fix as live on presence alone, and let
`max(position_at, last_seen)` promote old coordinates. Corrected: coordinate
freshness is controlled by `position_at` whenever present — `last_seen` is a
fallback only for rows with no position time, since nothing in the documented
payload proves a newer last-seen re-confirms the same coordinates (captured
rows show last-seen trailing the fix by up to a minute). Missing observations
and observations more than `maxFutureSkewMs` (120 s) in the future are
untrustworthy: stale at best while presence lasts, never live; beyond-skew
within tolerance clamps to zero. Regressions: missing-timestamp rows,
within-skew vs far-future fixes, stale position with fresh last-seen +
presence, lastSeen-only fallback. The 90 s live-fix cadence behaviour for
normal rows (position_at == last_seen in captured payloads) is unchanged;
full suite 713 green.

## Device checklist (pending, not claimed)

1. Olomouc stationary viewport, Live vehicles on: pins persist across ≥3
   refresh cycles (~90 s), including slow-reporting vehicles; note cycles
   between “fresh” and status text.
2. Kill connectivity mid-view: pins stay briefly, then honestly go stale/gone
   by expiry; restore: fresh pins return without duplicates.
3. Pan across a cell boundary and back: no vanishing/duplicated vehicles.
4. Filter strip on Live vehicles → X: Layers shows Live vehicles OFF
   immediately, pins gone, polling stopped (no requests), Lines/Stops still
   on; Layers → Live vehicles ON: prior vehicle modes restored.
5. X on Lines target: strip closes, layers and polling unchanged.
6. Both renderers (Apple + MapLibre) for 1–5.
