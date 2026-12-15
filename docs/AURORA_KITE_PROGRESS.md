# Aurora Kite iOS - progress and local verification (Carbon/Muse cycle, Stages 0-J)

Branch: `feature/aurora-ios`. Baseline for this cycle: **`0f707cb`**. Last approved local
code HEAD before Stage J: **`7cd3a5e`**. Stage J is the local commit on top of `7cd3a5e`
(this commit: `AuroraStageJIntegratedVerificationTests.kt` + these two tracked status docs).
Nothing in this cycle is pushed and no CI run has been dispatched.

**Status key used in the ledger below**

- **VERIFIED LOCALLY** - exercised by pure-core JVM tests and/or Kotlin iOS-arm64 compile,
  Swift syntax parse, YAML/bash/project checks on this Windows host. This never proves a
  rendered frame, a linked Xcode Release build or device runtime behavior.
- **IMPLEMENTED, DEVICE PENDING** - production shared Compose/core and/or Swift code exists
  and compiles/parses, with local tests where possible; visual/layout-on-hardware, gestures,
  sensors, notifications, widgets, Siri, Live Activities, MapKit and real network behavior
  still require the physical iPhone 14 run.
- **EXTERNAL GAP** - an Apple entitlement/account/service is genuinely absent; only honest
  independent portions and user-facing gap explanations are delivered.
- **CI PENDING (Stage K push)** - only Carbon performs the final push in Stage K, which
  triggers `.github/workflows/fast-ipa.yml`; no artifact/run result is claimed here.

## Stage and checkpoint map

| Stage / checkpoint | Commits | Outcome |
|---|---|---|
| Stage 0 baseline | baseline `0f707cb` | Inventory and preservation/regression contract recorded against `feature/aurora-ios`; pre-Stage-J checkpoint was **102 suites / 1,108 tests, 0 failures**. Local prompts/`.agents` excluded from commits. |
| Checkpoint 1 (A2/A7/A8 pre-rollout) | `a36ffb1`, `514e4de` | Measured first-open sheet layout: peek from content, ordered detents, complete fixed action bounds, measured transit collapse, panel-key detent ownership, no stale drag offset. |
| Checkpoint 2 (D2 pre-rollout) | `2d5e1e2`, `14a8c73` | Lane-split instruction at the nearer split: movement-preserving resolver, stable tracker, integrated lane-strip header, localized EN/CZ copy + one-shot CZ voice, split retirement on GPS loss/adopt/stop. |
| A | `30a0f3e`, `68b8ccb`, `5502b83` | Shared visual tokens/contrast/solar appearance; shortcut ordering, transit controls, chrome hide, layer reset, annotation priority, long-press menu, measure path, visible-rect fit. |
| B | `68b8ccb`, `5502b83` | Home/map chrome refinement, reorderable shortcuts, adaptive transit control states, layer previews/reset, collision priority, pressed-point menu, measurement, visible-bounds fit. |
| C | `3039425`, `a5b2e78`, `37c77f5`, `d51d784`, `f1bb14e`, `071d3a3`, `5e777b4`, `e83bd2e` | Search/planner, route palette/casing/labels/hit testing/comparison, honest route options, stop reorder/optimize/dwell, schedules with DST/overnight, route overview/junction previews/restore. |
| D | `cfb64f9`, `4d421fc`, `e246002`, `ffbd70c`, `a6e4042`, `e42918e`, `d05679c` | HUD priority/width-capped banner, chase camera ownership/zoom, atomic route revision seam, pause/resume + trip grid, cycling alternatives, routed detour preview, confirmed arrival offers, voice/speed tracker/walking compass. |
| E | `cb1f8a0`, `990e83b`, `0800e8a`, `3d45126` | Live traffic 4-tier palette/casing/in-place repaint, faster offers, delay summaries, viewport-first prefetch/backoff, filtered incidents, honest data-status control. |
| F | `09fab46`, `2a53d9b`, `b45f581`, `1061e90`, `d638815`, `5ca222b` | F1-F7 transit core, exact departure trip framing on both engines, Lines network palette/corridors/focus/legend/suppression/cache keys. |
| G | `9025c92`, `4e2c2c4`, `5ca7bf4`, `8be5098`, `db73ee8`, `4215004`, `248fa59`, `e6d564e`, `45a0566`, `a8ccc7c`, `9b55066`, `bb5a6eb` | Live Activities/Island, companion contracts/phone relay, offline continuation/regions, sharing/history/statistics/parking/timer, weather/EV/widgets/Siri, GPX/export/collections/travel mode/simulation. |
| H | `57feb8e`, `8f291fc` | Searchable 9-group settings, optional nav metrics, marker choices, shortcuts drag/reset, granular privacy controls, skippable onboarding, review fixes. |
| I | `30b248d`, `7cd3a5e` | Performance counters/work budgets, hard cache caps, deferred cold start, GPS stress replay, atomic trip recovery, default-deny diagnostics redaction. |
| J | this commit (on `7cd3a5e`) | Integrated pure-core screens x states matrix, four owner field priorities re-verified, five synthetic end-to-end replays, local metadata/Swift checks, docs. Stage K push/CI/device run remain pending. |

## Full requirement ledger

### Stage 0 and owner field checks

| ID | Status | Implementation and local evidence | Remaining / gap |
|---|---|---|---|
| Stage 0 | VERIFIED LOCALLY | Baseline `0f707cb` recorded; existing screens, providers, settings, extensions and release workflow inventoried; preservation/regression contract kept all later slices small and local; pre-Stage-J checkpoint 102 suites / 1,108 tests, 0 failures. | Real device QA and Xcode CI remain pending; no push/rebuild of baseline. |
| Check 1 - A2/A7/A8 first open | VERIFIED LOCALLY (core) / DEVICE PENDING | `a36ffb1` + `514e4de`: `FirstOpenLayout` measured peek, ordered detents, fixed-action CTA bounds, transit collapse, panel-key ownership; Stage J re-checks CTA fully visible and >=44pt at 320/375/390/393/430pt x 1.0/1.6/2.0 text and detent order. | Untouched first-frame screenshots on iPhone 14 for every listed surface remain pending. |
| Check 2 - D2 lane split | VERIFIED LOCALLY (core) / DEVICE PENDING | `2d5e1e2` + `14a8c73`: nearer-split resolver, integrated localised header, combined same-junction instruction, direction-only fork fallback, one-shot voice, retirement on GPS loss/pass/reroute/stop; Stage J checks lane split copy EN/CZ, active-lane advice, no walking/cycling lanes. | Visual lane glyphs at all widths/large text and real GPS timing remain device-pending. |

### A - Whole-app visual system and layout

| ID | Status | Implementation and local evidence | Remaining / gap |
|---|---|---|---|
| A1 | VERIFIED LOCALLY (tokens) / DEVICE PENDING | `30a0f3e` + review: core typography/spacing/radii/surface/action tokens, Theme rollout, contrast checks. | Pixel-level visual comparison over live maps not run on device. |
| A2 | VERIFIED LOCALLY (core) / DEVICE PENDING | Measured safe areas/footers, fixed primary actions, scrollable body, 44pt targets, wrapping: `FirstOpenLayout`, `PlannerLayout`, `NavHudLayout`, `SettingsLayout`, Stage J matrix + first-open bounds. | Actual clipped-control screenshots/VoiceOver on iPhone 14 pending. |
| A3 | VERIFIED LOCALLY (core) | Dark palette values and measured AA/contrast helpers in `ThemeTokens`; gradient/contrast tests. | Rendered dark/light appearance pending. |
| A4 | VERIFIED LOCALLY (core/Swift parse) / DEVICE PENDING | Shared vectors + SF Symbols, selected/warning shape or checkmark states, cached Apple marker images and glyph contrast fixes (`8f291fc`). | Icon optical alignment and contrast on hardware pending. |
| A5 | VERIFIED LOCALLY (policies) / DEVICE PENDING | Press feedback, restrained haptics, Reduce Motion snapping, VoiceOver labels/actions, Reduce Transparency handling in shared UI + policies. | Animation interruption/reduced-motion runtime pending. |
| A6 | VERIFIED LOCALLY (core) | `AppearancePolicy`/`SolarTimes`: system/light/dark/sunrise-sunset, high-contrast day nav (`navUsesDarkPalette`), fallback when solar data unavailable; Stage J matrix verifies palette decisions. | Actual system/sunrise transitions on device pending. |
| A7 | VERIFIED LOCALLY (core) / DEVICE PENDING | Content-aware detents, single handle, expand/collapse/Back/Close semantics, drag/scroll/keyboard/rotation state preservation (`FirstOpenLayout`, `PlannerPreviewSession`, sheet fixes). | Gesture sequences (open settled, nested, keyboard, rotate, stale offset) pending on device. |
| A8 | VERIFIED LOCALLY (state contracts) / DEVICE PENDING | All state contracts covered where pure core exists: loading/empty/offline/error/disabled/permission-denied/retry, settings/privacy/onboarding/transit states, Stage J matrix; earlier stage tests cover surfaces. | Screen-by-screen visual audit of every root/sheet/dialog on iPhone 14 remains pending. |

### B - Home and map

| ID | Status | Implementation and local evidence | Remaining / gap |
|---|---|---|---|
| B1 | IMPLEMENTED, DEVICE PENDING | Header/search/map-control refinement and consolidated status in shared UI (`68b8ccb`, `5502b83`); search/header state tests. | Final visual balance on device pending. |
| B2 | VERIFIED LOCALLY (core) / DEVICE PENDING | Reorderable/pinnable Home, Work, Parking, Fuel, Food, More shortcuts with address preservation and edit path; QuickShortcuts serialization/default/reset tests (also H4). | Drag gesture/persistence runtime pending. |
| B3 | VERIFIED LOCALLY (core) / DEVICE PENDING | Adaptive Lines/Live vehicles/Stops/Departures control with distinct icons/text/selected state and `TransitControlStatus` OFF/LOADING/LIVE/STALE/EMPTY/UNAVAILABLE/NO_FEED/ZOOM_IN; Stage J asserts all key states. | Live count/freshness rendering on device pending. |
| B4 | VERIFIED LOCALLY (core) / DEVICE PENDING | `ChromePolicy` auto-hides secondary chrome only on plain exploration map, never with sheet/focus/navigation; one-tap restore. | Touch target/runtime visual check pending. |
| B5 | VERIFIED LOCALLY (policies) / DEVICE PENDING | Layer previews/grouped switches, honest renderer capability status, `LayerReset` defaults, provider switching during guidance and post-review terrain/accessibility polish. | Actual MapKit/MapLibre switch behavior on device pending. |
| B6 | VERIFIED LOCALLY (core) / DEVICE PENDING | `AnnotationPriority` collision/rank order and native marker caching/contrast; selected/route markers outrank passive clutter. | Dense-city visual overlap check pending. |
| B7 | VERIFIED LOCALLY (core) / DEVICE PENDING | Long-press menu actions with `MapPressGate`/pressed-coordinate validation across camera changes. | Gesture/menu on device pending. |
| B8 | VERIFIED LOCALLY (core) / DEVICE PENDING | `MeasurePath` multi-point measurement, >=1m jitter rejection, undo/clear/exit, unit-aware totals. | Touch/UX on device pending. |
| B9 | VERIFIED LOCALLY (core) / DEVICE PENDING | Visible-rect fitting after panel/rail/keyboard changes; manual camera ownership respected; exact-departure `ExactTripFramePolicy` measured-inset fit/keep-when-close (F2/F4/B9). | Camera animation in MapKit on device pending. |

### C - Search and planning

| ID | Status | Implementation and local evidence | Remaining / gap |
|---|---|---|---|
| C1 | VERIFIED LOCALLY (core/Swift parse) / DEVICE PENDING | Ranked suggestions, cancellation/stale guards, history/favorites/category/distance, accent folding, voice permission-denied fallback and iOS auth ordering (`3039425`, `a5b2e78`). | Microphone permission flow/Siri dictation on device pending. |
| C2 | VERIFIED LOCALLY (layout core) / DEVICE PENDING | Planner surface refinement, endpoint swap, mode times, waypoints, preferences, overview/save, long-name wrapping, loading/error/retry states (`3039425`, `a5b2e78`, `FirstOpenLayout`); Stage J width/text matrix. | One/two/many route cards and changed selection visual QA pending. |
| C3 | VERIFIED LOCALLY (core) / DEVICE PENDING | Cyan selected, violet/blue alternatives, casing per basemap, divergence/time-label collision and unified hit testing; Stage J checks palette/casing/overlay roles. | Rendered distinction on satellite/dark/light in both engines pending. |
| C4 | VERIFIED LOCALLY (core) | `RouteComparison` signed deltas, arrival/tolls/benefits, never infers free toll from missing data; Stage J driving lifecycle comparison. | Live screen typography pending. |
| C5 | VERIFIED LOCALLY (core) | Avoid highways/tolls/ferries/unpaved/stairs + shortest/fastest, provider-support reporting with honest OSRM fallback; Stage J walking/cycling request bodies and unsupported report. | Provider network/UI check on device pending. |
| C6 | VERIFIED LOCALLY (core) / DEVICE PENDING | Stop reorder, optimal preview, fixed endpoints, per-stop arrival/dwell times, guidance insertion, cancel/failure keeps accepted route/voice; Stage J move/dwell timing. | Moving-map insertion during guidance on device pending. |
| C7 | VERIFIED LOCALLY (core) | Leave now / Depart at / Arrive by, provider-aware availability, local time zones, overnight and DST tests (`5e777b4`, `e83bd2e`). | Real timezone/device clock UI check pending. |
| C8 | VERIFIED LOCALLY (core) / DEVICE PENDING | Scrollable maneuver/restriction overview, complex junction previews, elevation where available, exact selection/camera restore; Stage J `PlannerPreviewSession` restore. | Live preview rendering on device pending. |

### D - Active navigation

| ID | Status | Implementation and local evidence | Remaining / gap |
|---|---|---|---|
| D1 | VERIFIED LOCALLY (core) / DEVICE PENDING | Compact gradient maneuver card with priority ordering, fixed/growable distance column, urgent-alert shedding, lane/speed HUD geometry (`cfb64f9`/`4d421fc`, `SpeedHudLayout`, `NavHudLayout`). | Final visual/tilt rendering pending. |
| D2 | VERIFIED LOCALLY (core) / DEVICE PENDING | Full lane path covered by Check 2 + `LaneGuidance`/`LaneHudLayout`: provider/mapped evidence, active/valid masks, no invented lane counts, split header copy EN/CZ, both driving sides, preview vs live; Stage J checks split text/advice/strip width at 320-430pt. | Lane glyph fidelity at 2/3/5/6/9+ lanes and real junction timing pending. |
| D3 | VERIFIED LOCALLY (core) / DEVICE PENDING | `NavZoom` + adaptive camera band with hysteresis, single camera owner, speed/turn look-ahead/bearing/pitch; Stage J walking/cycling/driving profiles. | Real MapKit pitch/zoom smoothness pending. |
| D4 | VERIFIED LOCALLY (policies) / DEVICE PENDING | Smooth preview/return/location camera transitions honoring Reduce Motion and interruption (`cfb64f9`, `4d421fc`). | Runtime interruption cases pending. |
| D5 | VERIFIED LOCALLY (core) / DEVICE PENDING | Stable overlay identity, shared route distance/quantized progress hold, overlay planner incremental churn; Stage J replays + I1 overlay counters; review fixes. | No-grey-flash/chord/z-order runtime frame proof pending. |
| D6 | VERIFIED LOCALLY (layout core) / DEVICE PENDING | Collapsed trip panel, expanded adaptive trip grid/actions, Close != End, pause/resume; Stage J HUD geometry across viewports/scales; H2 optional metrics width-cap. | Expanded grid all actions/hit areas on device pending. |
| D7 | VERIFIED LOCALLY (core) / DEVICE PENDING | Driving/walking/cycling alternatives with true differences and preserve-trip on cancel/failure/no result (`e246002`, `ffbd70c`); Stage J cycling/walking option parity. | Moving-car alternative open/confirm/Back pending on device. |
| D8 | VERIFIED LOCALLY (core) / DEVICE PENDING | Search along route categories with routed detour preview before insertion (`e246002`, `ffbd70c`). | Live map/card behavior pending. |
| D9 | VERIFIED LOCALLY (core) / DEVICE PENDING | Destination entrance/parking/final-walk confirmation with saved-car guard and access data (`e246002`, `ffbd70c`). | Real destination/entrance geometry pending. |
| D10 | VERIFIED LOCALLY (core) / DEVICE PENDING | Voice frequency/alerts-only/volume, localized road pronunciation, prompt dedup and CZ voice fixes (`a6e4042`, `e42918e`). | Actual audio route/voice runtime pending. |
| D11 | VERIFIED LOCALLY (core) / DEVICE PENDING | Reliable posted-limit tracker, GPS speed/unit-aware alerts, unknown/stale clearing on road change; review restored canonical alert/enum dedup (`a6e4042`, `e42918e`). | Real GPS + sign rendering pending. |
| D12 | VERIFIED LOCALLY (core) / DEVICE PENDING | Walking compass policy with confidence window/fallbacks, stationary preservation, turn haptics, mapped pedestrian cues, per-frame heading refresh (`a6e4042`, `e42918e`, `d05679c`); Stage J asserts device vs low-confidence source. | Magnetometer/sensor behavior on device pending. |

### E - Live traffic and road features

| ID | Status | Implementation and local evidence | Remaining / gap |
|---|---|---|---|
| E1 | VERIFIED LOCALLY (core) / DEVICE PENDING | 4-tier traffic palette + contrast casing, in-place repaint, out-of-order/expiry/coverage status, no invented congestion; Brno measured flow coverage only, outside Brno Apple native fallback / MapLibre blue (no Google/Apple switch, no verified entitlement); Stage J checks DISABLED coverage. | Frame-level repaint/no-flicker and real provider flow on device pending. |
| E2 | VERIFIED LOCALLY (core) / DEVICE PENDING | Credible, rate-limited faster offers with savings/extra distance/Switch/Keep, waypoint/avoidance/reroute-setting preservation (`0800e8a`, `3d45126`). | Live offer UI/voice on device pending. |
| E3 | VERIFIED LOCALLY (core) / DEVICE PENDING | Deduplicated delay summary with affected distance, event location/freshness and tap inspection (`0800e8a`, `3d45126`). | Map tap/card rendering pending. |
| E4 | VERIFIED LOCALLY (core) / DEVICE PENDING | Route-signal prefetch planning->Start, bounded prioritized windows, viewport wake-up, dedupe/cache/retry backoff, cancel obsolete work, empty-vs-incomplete states; I3 LRU/caps verified, Stage J RoadCache caps. | Real Overpass/network end-of-long-trip behavior pending. |
| E5 | VERIFIED LOCALLY (core) / DEVICE PENDING | Filtered incidents/closures/roadworks/obstacles/slowdowns with source/freshness/direction/expiry and duplicate suppression (`0800e8a`, `3d45126`). | Live provider incident rendering pending. |
| E6 | VERIFIED LOCALLY (core) / DEVICE PENDING | Compact data-status control with typed localized reasons, expandable source/last-update/unavailable states, attribution, no false live badge (`0800e8a`, `3d45126`). | Device visual/accessibility check pending. |

### F - Public transport (including both field checkpoints)

| ID | Status | Implementation and local evidence | Remaining / gap |
|---|---|---|---|
| F1 | VERIFIED LOCALLY (core) / DEVICE PENDING | Stop sheet with mode tile/name/favorite/Show lines/platform/departures/Done and filter preservation across refresh (`09fab46`, `2a53d9b`); Stage J stop board states. | Sheet visual/first-open/scroll restore pending on device. |
| F2, F4, B9 exact departure checkpoint | VERIFIED LOCALLY (core) / DEVICE PENDING | `b45f581` + `1061e90`: one-tap exact departure trip sheet, monotonic selection/request guard, occurrence-accurate service split (provider/date/trip/stop/platform/time), measured-inset closest fit (keep-if-close, antimeridian-safe), split path with boarding ring/chevrons, ordered timetable Full trip/From this stop, manual camera lockout + Back restore, limited-data fallback; Stage J prioritised checks (split roles, bounds/fit truth, snapshot restore, departure classification, clock rollover, filter isolation). | Actual Swift/CoreGraphics split rendering, two same-line departures, rapid taps/stale replies, loop/partial geometry and compact phone views pending on device. |
| F3 | VERIFIED LOCALLY (core) / DEVICE PENDING | Departure states (scheduled/live/delayed/cancelled/arriving/stale/no service), midnight clock, two-clock Oběhy freshness, bounded vehicle interpolation/follow/manual exit/stale stop (`09fab46`, `2a53d9b`); Stage J departure states/midnight. | Live vehicle motion/pins/follow on device pending. |
| F4 | VERIFIED LOCALLY (core) / DEVICE PENDING | Directional line identity provider+route+direction/headsign (never bare line number), directional ordered stops/vehicles/transfers/favorites and obstacle-honest detail (`09fab46`, `2a53d9b`; see F2/F4/B9 row for exact trip; see B3/F4/F7 row for Lines network). | Line/vehicle detail rendering on device pending. |
| F5 | VERIFIED LOCALLY (core) / DEVICE PENDING | Live journey phase/steps, remaining stops, alighting reminder, platform, transfer margin with live delay -> at-risk/missed replacement and localized rich text; Stage J transfer evaluation AT_RISK/TIGHT/MISSED. | Real transfer journey/live update UI pending. |
| F6 | VERIFIED LOCALLY (core) / DEVICE PENDING | Optional Home favorite departures board bounded to 3 stops/3 rows/45s minimum refresh, paused when Home hidden/offscreen/app backgrounded; Stage J policy assertions. | Widget/Home board rendering/refresh on device pending. |
| F7 | VERIFIED LOCALLY (core) / DEVICE PENDING | Geographic source discovery/audit (Oběhy inside Czechia, Transitous planner/outside coverage, manual override preserved), cross-city cache/backoff, agency overlap, unavailable/outage states, scheduled never shown as live (`09fab46`, `2a53d9b`, `5ca222b`). | Multi-city provider behavior on device/live network pending. |
| B3, F4, F7 Lines network checkpoint | VERIFIED LOCALLY (core) / DEVICE PENDING | `d638815` + `5ca222b`: overview-only by-transport/operator palette (exact mode colors/contrast incl. satellite and CVD separability), line identity/directional match, true shared-stretch corridor grouping/per-mode bands/offsets/treatments, tap chooser with destinations, legend chips isolate/restore, mode isolation cleared by manual edit, focus dimming, exact-departure suppression + restore, cache-key invalidation on palette/theme/satellite/zoom/focus/suppression; Stage J prioritised checks palette/corridors/tap/cache keys/identity. | Dense-city visual parity on both engines and actual tap targets pending on device. |

### G - Additional features

| ID | Status | Implementation and local evidence | Remaining / gap |
|---|---|---|---|
| G1 | VERIFIED LOCALLY (core/Swift parse) / DEVICE PENDING | Live Activities/Dynamic Island core push policy/lifecycle/localized payloads; serialized generation-guarded Swift LiveTurn with stale dates, reroute/stop/completion/restart cleanup (`9025c92`, `4e2c2c4`). | Lock-screen/Dynamic Island runtime after reroute/cancel/complete/restart pending on device. |
| G2 | IMPLEMENTED, DEVICE PENDING | Compact/minimal/expanded Island hierarchy refinement, stale guidance clearing, arrival destination in bottom, stale dimming and NSLock-guarded generation/pendingTask (`9025c92`, `4e2c2c4`). | No truncated values/duplicate activity visual check on device pending. |
| G3 | PARTIAL / EXTERNAL GAP | Pure-core Watch contracts, haptic dedup planner, WatchConnectivity phone relay over real paired/reachable session, background queue/reconnect flush and Diagnostics honesty (`5ca7bf4`, `8be5098`). | **External gap:** this build has no watchOS app target; only an already-installed Kite watch app could receive phone-relayed guidance. No watch pairing/haptic device run. |
| G4 | PARTIAL / EXTERNAL GAP | CarPlay template/routes/guidance/disconnect-to-handset contracts and honest `MISSING_ENTITLEMENT` Diagnostics state (`5ca7bf4`). | **External gap:** no Apple `com.apple.developer.carplay-navigation` entitlement or approved provisioning in this repo; no CarPlay template runtime/build. |
| G5 | VERIFIED LOCALLY (core) / DEVICE PENDING | Offline active-route continuation tracker, unavailable traffic/map-tiles/rerouting banner, one-shot offline voice notice, reroute suppression, single safe reconnect action, offline pre-check/crash-orphan recovery, IO RoadCache bounds, localized pill and Offline settings section (`db73ee8`, `4215004`); Stage J offline/reconnect replay. | Real tunnel/airplane offline continuation/map rendering on device pending. |
| G6 | VERIFIED LOCALLY (core/Swift parse) / DEVICE PENDING | Licensed offline regions: OSM-only provider policy, 2,500 km^2 cap estimator, bounded Overpass download lifecycle, persisted regions + Offline & Storage UI, delete/refresh/storage management (`db73ee8`, `4215004`). | Real region download/cancel/delete/offline storage on device pending. |
| G7 | PARTIAL / EXTERNAL GAP | Opt-in trip sharing: localized one-time ETA snapshot, recipient/expiry/revocation/stop on trip end, private-mode sharing revoke, effectively-active gate, honest local-only live contract (`248fa59`, `e6d564e`). | **External gap:** continuous live tracking needs a secure hosted relay server Kite does not run yet; no live remote tracking claim. |
| G8 | VERIFIED LOCALLY (core) / DEVICE PENDING | Optional local trip history with distance/duration/route details, deletion, private-mode stop recording, simulated-trip exclusion (`248fa59`, `e6d564e`). | Local persistence/relaunch on device pending. |
| G9 | VERIFIED LOCALLY (core) / DEVICE PENDING | Day/week/month statistics reconciled with history, units, time zones, exclusions and deletion (`248fa59`, `e6d564e`); Stage J trip statistics summary. | Device visual/time-zone QA pending. |
| G10 | VERIFIED LOCALLY (core) / DEVICE PENDING | Saved parking location/note/edit/clear, directions back, FindMyCarIntent audit, don't overwrite car on brief stop (`248fa59`, `e6d564e`). | Intent/parking sheet runtime on device pending. |
| G11 | VERIFIED LOCALLY (core/Swift parse) / DEVICE PENDING | Parking timer create/edit/cancel, localized notification copy through bridge, real iOS local notification + denied-permission fallback, two-row preset UI (`248fa59`, `e6d564e`); Stage J timer copy/capabilities. | Notification permission/allow/deny runtime on device pending. |
| G12 | VERIFIED LOCALLY (core) / DEVICE PENDING | Route weather at estimated arrival checkpoints, Open-Meteo parser/hazards, freshness/gaps, 5-minute cache bucket, unavailable status (`45a0566`, `a8ccc7c`). | Live forecast UI on device pending. |
| G13 | VERIFIED LOCALLY (core) / DEVICE PENDING | EV profile/connector filters, OSM charger parsing/Overpass charge-stop planning, reserve-aware leg spacing, explicit no-range/availability/charger guarantee disclaimer (`45a0566`, `a8ccc7c`). | Live charger UI/planning on device pending. |
| G14 | PARTIAL / EXTERNAL GAP | Home Screen quick-launch widgets (destinations/favorites/departures), `kite://widget/...` deep links, privacy redaction, 15-minute refresh floor, small/medium geometry, coexist with navigation Live Activity widget (`45a0566`, `a8ccc7c`). | **External gap:** no App Group entitlement/shared container in this device-only IPA, so widgets are quick-launch links without live data sync; widget runtime/gallery/deep-link cold start pending on device. |
| G15 | VERIFIED LOCALLY (core/Swift parse) / DEVICE PENDING | Siri Home/Work/Find My Car plus Favorites/Departures intents, percent-decoded deep-link ids through cold-start queue, missing-address fallback (`45a0566`, `a8ccc7c`). | Siri/system intent runtime on device pending. |
| G16 | VERIFIED LOCALLY (core) / DEVICE PENDING | GPX track/route import validation, size bounds, segment-preserving linear parser, metadata/name preservation, no fabricated Null Island, dual-engine preview, track-following vs calculated guidance distinction (`9b55066`, `bb5a6eb`). | File-picker import/preview runtime on device pending. |
| G17 | VERIFIED LOCALLY (core/Swift parse) / DEVICE PENDING | User-initiated GPX/pro-trip export with sensitive metadata stripped, round-trip parser tests, cancel behavior (`9b55066`, `bb5a6eb`). | Share-sheet runtime on device pending. |
| G18 | VERIFIED LOCALLY (core) / DEVICE PENDING | User collections create/rename/reorder/move/delete while preserving saved places by default, route-only GPX rendering fix (`9b55066`, `bb5a6eb`). | Collection UI gestures/persistence on device pending. |
| G19 | VERIFIED LOCALLY (core) | Travel mode units/formats (metric/imperial, 12/24h), manual overrides, right/left-driving regional resolution and border hysteresis; Stage J regional/border matrix. | Cross-border real GPS behavior on device pending. |
| G20 | VERIFIED LOCALLY (core) / DEVICE PENDING | Planned-route simulation with start/pause/speed/exit, banner, isolation from real GPS/history/sharing/parking/reporting/live probes, End restores prior state + compact UI; Stage J replay and I6 save guard. | Runtime simulation UI/restoration on device pending. |

### H - Personalization

| ID | Status | Implementation and local evidence | Remaining / gap |
|---|---|---|---|
| H1 | VERIFIED LOCALLY (core) / DEVICE PENDING | Searchable 9-group settings (Appearance, Map & Layers, Navigation, Voice & Sound, Traffic & Alerts, Public Transport, Offline & Storage, Privacy, About) with deep EN/CZ index, accent-folded Czech search, preserved controls/back paths (`57feb8e`, `8f291fc`); Stage J menu completeness/search checks. | Long Czech strings/accessibility settings rendering on device pending. |
| H2 | VERIFIED LOCALLY (core) / DEVICE PENDING | Optional navigation metrics with width caps, exclusive ETA slot, <=2 primary lines, collapsed width-capped strip, large type stability (`57feb8e`, `8f291fc`); Stage J matrix checks at all widths/scales. | Visual choice persistence/metric strip on device pending. |
| H3 | VERIFIED LOCALLY (core) / DEVICE PENDING | Four map-engine location marker choices with accessible contrast specs and accurate anchor, Shared/Apple/Compose parity fixes (`57feb8e`, `8f291fc`). | Marker rendering/anchor on device pending. |
| H4 | VERIFIED LOCALLY (core) / DEVICE PENDING | Shortcut pin/reorder/reset with persistence/default config; QuickShortcuts tests + Stage J default/reset round-trip (`57feb8e`, `8f291fc`). | Drag gesture/persistence runtime pending. |
| H5 | VERIFIED LOCALLY (core) / DEVICE PENDING | Granular privacy controls (`PrivacyControlPolicy`), destructive-action consequences/titles in EN/CZ, private mode stops recording/sharing, clear-by-category behavior, privacy revoke (`57feb8e`, `8f291fc`); Stage J consequence/title checks. | Confirmation dialogs/private mode live behavior on device pending. |
| H6 | VERIFIED LOCALLY (core) / DEVICE PENDING | Brief skippable localized two-step onboarding, guarded so returning users are not reset, contextual permission fallback (`57feb8e`, `8f291fc`); Stage J returning-user guard. | First-install/returning-user runtime on device pending. |

### I - Performance and reliability

| ID | Status | Implementation and local evidence | Remaining / gap |
|---|---|---|---|
| I1 | VERIFIED LOCALLY (deterministic counters) / DEVICE PENDING | Real `PerformanceProfiler` counters/ring frame samples + guarded overlay benchmark; measured fixture numbers below; Diagnostics summary states "no Instruments". | Real frame-time distribution, memory trend, request counts and battery measurements with Instruments on device pending - none fabricated. |
| I2 | VERIFIED LOCALLY (core/dedupe counter) | `WorkBudgetPolicy` bounded non-essential polling without throttling active guidance; `InFlightDeduplicator` in-flight request dedupe counted; measured fixture below. | Real network/battery observation pending. |
| I3 | VERIFIED LOCALLY (core stress) | Hard `RoadCache` caps + bounded `RouteSignalPrefetch` LRU route-evidence cache + off-thread cache clear/O(1) size fix (`30b248d`, `7cd3a5e`); measured caps/LRU below. | Long real trip memory growth/retained observers on device pending. |
| I4 | VERIFIED LOCALLY (synthetic scheduler) / DEVICE PENDING | `ColdStartScheduler` defers nonessential work until first usable frame, records first-frame timings, duplicate/idempotent guard; measured synthetic numbers below. | Actual cold-start/first usable map/search timing on iPhone 14 pending. |
| I5 | VERIFIED LOCALLY (core replay) | Deterministic GPS stress replay: weak burst, aged/stale fix (live clock), noisy zigzag/single teleport spike, tunnel dropout, brief wrong direction vs sustained reversal, real off-route + recovery; zero false reroutes on bad data, no permanent suppression (`30b248d`, `7cd3a5e`). | Real outdoor GPS/tunnel/drive test pending. |
| I6 | VERIFIED LOCALLY (core) | Validated atomic trip recovery (name/coords/stops/mode/time/ended/simulated checks), offer/expiry/discard decisions, single accepted resume precondition, no duplicate voice/Live Activity, simulated save guard (`30b248d`, `7cd3a5e`); Stage J recovery replay. | Kill/relaunch recovery offer on device pending. |
| I7 | VERIFIED LOCALLY (core) | Default-deny diagnostics redactor scrubs coordinates, named places, identifiers, phones/emails, URLs, tokens/keys/device IDs, history strings; Unicode-map/date-safe regex review fix; in-app preview (`30b248d`, `7cd3a5e`). | Real exported file/share sheet on device pending. |

### J - Integrated verification

| ID | Status | Implementation and local evidence | Remaining / gap |
|---|---|---|---|
| J1 | VERIFIED LOCALLY (pure core) / DEVICE PENDING | `AuroraStageJIntegratedVerificationTests.j1*` covers 22 viewport shapes (320/375/390/393/430pt; 568/667/844/932pt + landscape 844x390, 667x375) x 4 insets (0/34/47/59) x 3 text scales (1.0/1.6/2.0) x EN/CS x 5 appearance/motion conditions = **2,640 matrix combinations**, plus loading/empty/offline/error/disabled/permission-denied/retry/keyboard/detents states. Re-verifies owner priorities: A2/A7/A8 first-open CTA/detents, D2 lane split/banner sizing, F2/F4/B9 exact-departure framing/Back restore, B3/F4/F7 Lines network readability/suppression. | Core layout/contract proof only; no rendered screenshots/VoiceOver/actual gestures. Physical iPhone 14 checklist below. |
| J2 | VERIFIED LOCALLY (synthetic replays) | `j2*` end-to-end synthetic replays: driving lifecycle planning -> alternative -> Start -> preview/return -> traffic -> missed turn/reroute -> stop reorder/dwell -> arrival -> history/statistics -> parking/walk -> Live Activity/watch teardown; walking/cycling alternatives + provider fallback + mode camera/lanes; stop board -> exact departure -> transfer margin/replacement -> filter/cache restore; interrupted trip recovery + offline continuation/reconnect + simulation isolation; global/left-right driving/border hysteresis + road-cache caps + both-engine overlay/route/transit parity + OSRM missing-coverage honesty. | Synthetic fixtures only; real MapKit/MapLibre frames, dense city/rural areas, real providers/network and moving-driver safety remain device QA. |
| J3 | VERIFIED LOCALLY | Required Windows checks run on this commit: core JVM suite, iOS arm64 Kotlin compile, Swift parse of all app/shared/widget Swift files, `project.yml` + workflow YAML parse, `shared-app.sh` bash syntax, `git diff --check 0f707cb..HEAD`; counts/results below. | Xcode Release/MapKit runtime unavailable on Windows. |
| J4 | VERIFIED LOCALLY (config/syntax) / DEVICE PENDING | Focused Stage J regressions (9/9), full suite 103/1117, Swift syntax exit 0, release config/workflow parse, full changed-file list reviewed; explicit iPhone 14 checklist below. | Linked iOS build, signed IPA, CI artifact and all physical-device checks remain pending Stage K push. |
| J5 | VERIFIED LOCALLY (git) | Only Stage J test + tracked progress/report docs staged; `.agents/`, untracked prompt docs/build outputs excluded; one local commit; no push/force/PR. | Stage K final review and single normal push by Carbon only. |

## Measured deterministic counters (synthetic fixtures, not device metrics)

These are exact values asserted by `AuroraStageIPerformanceReliabilityTests` and re-used in
Stage J tests. They are deterministic counter/fixture results on JVM; **no iPhone frame
times, memory trend, request counts, cold-start timing or battery observations were measured
on hardware in this run**.

| Item | Measured value | Fixture / conditions |
|---|---|---|
| I1 overlay churn | **120 render passes / 4 overlay updates / 119 skipped** vs **120 naive** rebuilds | 120 steady GPS ticks with same route+camera key (1 initial paint) + 3 route-id changes; `OverlayKeyGuard` skips every redundant rebuild. |
| I1 snapshot churn | **1 snapshot built / 10 skipped unchanged** | One snapshot build + ten unchanged-tick skip recordings; frame samples 12.0 ms and 20.0 ms -> max 20.0 ms, P50/P95 present; summary contains "no Instruments". |
| I1/I2 request dedupe | **3 network requests issued / 1 deduplicated** | In-flight deduplicator blocks duplicate while first is active, allows retry after finish; work budgets keep active-guidance GPS min interval 0 and disable non-essential polling offscreen/background. |
| I3 road cache caps | **4,000 ways / 2,000 cameras / 4,000 signals** | `RoadCache.add` receives 10,000 ways / 5,000 cameras / 5,000 signals in two batches; record count stays <= 10,000; clear -> 0. |
| I3 route evidence LRU | **12 cached routes** after **50 + 1** distinct warm routes; **A -> B -> A = 2 total fetches** (3rd warm READY_FROM_CACHE) | `RouteSignalPrefetch` bounded `MAX_CACHED_ROUTES = 12`; oldest `stress-route-0` evicted, newest kept; LRU hit restores A without Overpass. |
| I4 cold start | **250 ms launch -> first usable**; **2/2 deferred tasks executed**, **0 pending** | Synthetic clock 1,000 ms -> 1,250 ms; 2 unique tasks deferred, duplicate defer rejected, `runDeferred` idempotent (second call 0), first usable recorded once. |

## Local verification results (Windows host, final Stage J tree)

| Check | Result |
|---|---|
| `.\gradlew.bat --no-daemon -PcoreOnly :core:jvmTest` (from `android/`) | **BUILD SUCCESSFUL - 103 suites / 1,117 tests / 0 failures / 0 errors / 0 skipped** (pre-Stage-J: 102 suites / 1,108 tests; new Stage J class: 9 tests, all passing). |
| `.\gradlew.bat --no-daemon -PnoAndroid :shared:compileKotlinIosArm64` (from `android/`) | **BUILD SUCCESSFUL** (metadata/klib compilation only on Windows; not a linked Xcode build). |
| `swiftc -parse` on all `App/Sources/*.swift`, `Shared/NavActivity.swift`, `Widget/NavWidget.swift` | **exit 0 each** (syntax only). |
| YAML parse `project.yml` and `.github/workflows/fast-ipa.yml` | **OK** (PyYAML; one workflow job, `macos-26-intel`, timeout 360 min; project spec valid). |
| `bash -n .github/ios/shared-app.sh` | **exit 0**. |
| `git diff --check 0f707cb..HEAD` | **clean** (no whitespace errors). |
| `git status --short --branch` / changed-file list | Only the Stage J test file and the two tracked docs are in this commit; branch ahead of origin; nothing pushed. `.agents/` and untracked prompt docs remain untracked/excluded. |
| Focused Stage J tests | `AuroraStageJIntegratedVerificationTests`: **9/9 passed**. |

Unsupported on this Windows host and therefore **not run**: XcodeGen/Xcode Release
build, MapKit/MapLibre runtime, Instruments, iOS simulator tests, Android app build
(this branch targets iOS), CI dispatch. A Swift `-parse` and a Kotlin iOS compile do not
prove a linked iOS build.

## External gaps and blocked capabilities (explicit)

| Area | What works locally | Exact missing external prerequisite |
|---|---|---|
| G3 Apple Watch | Pure-core watch session/haptic contracts + real phone-side `WCSession` relay with queue/reconnect, honest Diagnostics row | No watchOS app target/entitlement in this project; watch app must already be installed and paired, otherwise none delivered. |
| G4 CarPlay | CarPlay template/route/maneuver/disconnect contracts + honest `MISSING_ENTITLEMENT` Diagnostics state | Apple `com.apple.developer.carplay-navigation` entitlement / approved provisioning not present in repo. |
| G7 live trip sharing | One-time ETA snapshot share + opt-in live-session contract/gates + local-only honest explanation | Secure hosted live-share relay server does not exist; continuous remote tracking unavailable. |
| G14 widgets | Quick-launch Home Screen widgets + `kite://widget/...` deep links, privacy redaction, 15-minute refresh floor, coexist with nav widget | No App Group entitlement/shared container in this device-only IPA; no live widget data sync. |
| Google Places layer | Google search remains a saved provider preference with configured key; Apple places remain visible | Authorized Google Places UI Kit marker layer / Google Cloud map-layer authorization is not linked/configured; no fake layer added. |
| Waze live detail | Existing guided/browse refresh windows, Brno municipal measured flow inside Brno coverage (CC BY), safe pull/retry/backoff policy | No Waze for Cities Partner Hub credentials/polygon feed; faster partner-cadence polling is blocked, not silently enabled. |
| Traffic switch | No Google/Apple traffic selector; honest Apple-native fallback outside measured coverage | No verified external traffic entitlement/data source for a switch. |

## CI status - PENDING STAGE K PUSH

No push or CI dispatch has occurred in Stages 0-J. After Carbon review, Stage K pushes the
reviewed local commits once to `origin feature/aurora-ios`, triggering
`.github/workflows/fast-ipa.yml` (verified locally only by YAML parse):

- runner `macos-26-intel`, `timeout-minutes: 360`;
- core JVM tests, XcodeGen from `project.yml`, `shared-app.sh device` building single-slice
  arm64 Release `KiteShared.xcframework`, unsigned generic iOS arm64 Release, widget
  `.appex` embedding, ad-hoc deep strict signing, IPA integrity checks and upload of
  `Aurora-Kite-iOS-Fast`;
- `DEVICE-TEST-BUILD.txt` records the run's actual SHA/branch/Xcode/version/checks and the
  physical-device pending state (no hardcoded test counts);
- no Android workflow, simulator build, Full Verification, merge or PR.

No CI run URL, build number, IPA checksum or artifact link exists yet and none is claimed
for this SHA.

## Pending physical iPhone 14 checklist (A-J consolidated)

Host tests prove pure state machines/layout policies, never rendered frames. Install the
`Aurora-Kite-iOS-Fast.ipa` built by the future Stage K run for the exact pushed SHA and
compare `DEVICE-TEST-BUILD.txt` SHA/run ID/version first. Steps and expected results:

1. **First-open surfaces (A2/A7/A8/J1):** cold-open and reopen after scroll every entry
   surface (home dock, search/results, place detail, planner with 4 modes + 2 routes, route
   options, stops editor, driving/walking alternatives, expanded navigation grid, transit
   controls, stop departures, line/vehicle details, layers, settings, saved places,
   contextual menus/dialogs). Before any swipe or scroll, and after delayed content loads,
   the primary action/label/icon/hit area must be fully visible and >=44pt; no half-button
   or clipped footer. Repeat nested sheet/Back/keyboard dismiss/rotate/large text; a
   different panel must not inherit stale drag/scroll offsets.
2. **Lane split guidance at the split (D2/Check 2):** approach a multi-lane intersection
   where a turn-only lane leaves through lanes while the route continues straight (EN + CZ,
   right- and left-hand traffic, center-only through lane, two close splits, nearby exit).
   Expected: integrated lane header says use the correct lane(s) with distance to the
   nearer split, correct arrows/highlight, later turn remains separate, at most one timely
   voice cue, preview silent, cue retires on pass/reroute/GPS loss without flashing.
3. **Speed/lane HUD geometry (D2/H2):** fixtures/real approaches with 2/3/5/6/9+ lanes,
   `50->90`, `90->50`, `130`, US rectangular mph. Upcoming tile is clearly smaller than
   66pt current sign, strip fits 320-430pt and large text without overlapping advice, puck,
   trip panel or Back control; VoiceOver summary passes.
4. **Exact departure trip (F2/F4/B9):** on a real board tap two departures of the same line
   with different termini (any part of row, no Show lines). Expected: compact sheet opens
   immediately with mode/line/destination/time/loading and all controls visible; resolves
   to that exact scheduled run from origin to terminus, boarding ring + direction chevrons,
   quieter pre-boarding section, tight single fit inside unobscured map rectangle (or keep
   when already close); Full trip/From this stop and ordered timetable work; manual pan/pinch
   is not pulled back; rapid taps/stale replies rejected; Back restores board scroll, filters,
   layers and camera; loop/short/partial geometry shows honest limited-data message.
5. **Lines network and transit controls (B3/F4/F7):** Olomouc/Vienna mixed bus/tram/metro
   with shared streets/interchanges; switch By transport type <-> Operator colors without
   network reload, verify contrast on light/dark/satellite and non-color glyphs; tap shared
   corridor opens chooser with destinations; legend isolation/restore and manual edit clears
   isolation; focus dims context; exact-departure suppresses unrelated lines and Back
   restores; loading/unavailable/stale/empty/live counts are distinct; live vehicle pins
   refresh/stale/expire and filter X restores modes/Lines/Stops; midnight/agency clock states.
6. **Driving lifecycle (J2):** passenger-operated synthetic/real route: plan 2+ alternatives
   with signed deltas/tolls, select, Start, open step preview and return, traffic refresh,
   miss a turn -> genuine off-route -> single reroute -> resume, insert/reorder stop with
   dwell preview, arrive -> parking timer -> walk/compass; expected coherent ETA/voice/HUD/
   overlays, no stale Live Activity/overlay, no false reroute on GPS noise.
7. **Walking/cycling (D7/D12/C5):** walking and cycling alternatives with route options and
   provider fallback; expected no car lane strip, mode camera profile, walking compass
   low-confidence fallback, turn haptics, pedestrian cues, stationary guidance preserved.
8. **Offline, recovery, simulation (G5/G20/I6):** enter tunnel/airplane mode mid-route and
   go off-route; expected downloaded route continues, banner names traffic/map tiles/
   rerouting unavailable, one offline voice notice, reroute HTTP suppressed, reconnect emits
   one action (reroute if waiting, refresh live data if on route). Kill/relaunch an active
   trip -> valid recovery offered once; expired/ended/simulated discarded; no duplicate voice
   or Live Activity. Start simulated route -> prominent label, pause/speed/exit; expected GPS,
   history, sharing, parking, reporting and live probes blocked, End restores prior state.
9. **Traffic/road intelligence (E1-E6):** inspect Brno measured flow vs outside coverage
   (D35/Vienna): 4-tier palette/casing, severity-only refresh, Traffic OFF clears; expected
   no invented spans/blue-as-free-flow claim; faster offer rate-limited Switch/Keep preserves
   waypoints; delay card location/distance/freshness tap; signals only where approach is
   proven, cameras/crossings/rail visible; data-status source/last update/unavailable and
   attribution visible.
10. **Search/planning/settings/personalization (C1-C8/H1-H6):** suggest/search EN+CZ accents,
    cancel/stale reply, voice permission deny fallback; long names/large text/1-card/2-card/
    many routes/keyboard/errors/retry; schedules DST/overnight; route overview/preview
    restore; 9 settings groups searchable CZ/EN, optional metrics, marker choices, shortcut
    pin/reorder/reset; destructive privacy confirmations/consequences, private mode stops
    recording/sharing; skippable 2-step onboarding, returning users not reset.
11. **Extensions/companions (G1-G4/G10-G15):** Live Activity/Dynamic Island compact/minimal/
    expanded next turn/distance/arrival after reroute/cancel/complete/restart (no stale value
    or duplicate activity); Siri Home/Work/Find My Car/Favorites/Departures incl. cold start/
    missing address; parking timer notification allow and denied fallback; widgets Home/
    Work/Find my car/Favorites/Departures deep link cold start, privacy, 15-min floor and
    coexist with nav widget (no App Group sync); Diagnostics honestly says no watchOS target
    and missing CarPlay entitlement; with a separately installed paired Kite watch app (if
    available) guidance/queue/disconnect/end; CarPlay remains honestly unavailable.
12. **Device performance/accessibility (I1-I4/A5/A6):** on the same route/camera/inputs record
    real Instruments/frame-time distribution, overlay update/skip counters, network request
    counts, memory trend and battery; expected no runaway churn or cache growth. Check
    VoiceOver reading order/actions, Reduce Motion (no camera travel/snap), Reduce
    Transparency, light/dark/satellite/high-contrast day, landscape/notch/Dynamic Island
    insets, keyboard focus, map attribution and no hidden overlay intercepting touches.
13. **Cross-engine/global matrix (J2/E1):** Apple Maps and MapLibre, right- and left-driving
    regions, dense city, rural area, long cross-border trip and missing-coverage fallback;
    compare rendered route/transit/traffic/markers and provider error states. Never operate
    the UI while driving; use passenger or stationary fixtures only.

## No-claim boundary

"Verified locally" in this file means only the JVM core suite, Kotlin iOS-arm64 compile,
Swift syntax parse, YAML/bash/project metadata checks and `git diff --check` listed above.
It does not include Xcode Release/MapKit runtime, Xcode CI result, signed IPA contents,
SideStore install, physical iPhone 14 frame timing, screenshots/recordings, Live
Activity/Watch/CarPlay/widget/Siri runtime, voice audio or real provider behavior on
hardware. Those remain pending Stage K push and the checklist above.

## V2 Delivery Ledger (e83b6c9b..665dce1) — 2026-12-15

Baseline `e83b6c9b` (Stage 0). Implementation range `e83b6c9b..665dce1` = 18 local
commits on `feature/aurora-ios`, **not pushed**. Stage K itself (this ledger +
`StageKIntegrationTests`) is the final local commit on top; push and CI monitoring are
Neon's step (spec §K.4). Final local verification on 2026-12-15: `:core:jvmTest`
**153 suites / 1372 tests / 0 failures / 0 skipped** (includes 1 new integration suite
with 6 tests), `:shared:compileKotlinIosArm64` BUILD SUCCESSFUL, `swiftc -parse` over
all 14 Swift files (App/Sources + Shared + Widget) exit 0, `git diff --check
e83b6c9b..HEAD` exit 0.

| Owner ID | Stage | Commits | Evidence |
|---|---|---|---|
| AI | A1/A2 local trip assistant | `9993542`, `a84fef2`, `43d8c3e`, `3c2bd02` | Pure-core manifest/lifecycle/schema/validator/rules suites (62-query EN/CZ benchmark, unsafe 0); Swift store/runtime/FoundationModels host bridge; engine matrix in code: iOS 16.0-16.3 llama weak-link unavailable -> deterministic fallback, iOS 16.4+ iPhone 14 w/o Apple Intelligence -> opt-in downloadable Qwen3-0.6B Q8_0, iOS 26+ Foundation Models optional. `StageKIntegrationTests.aiMatrix*` pins all three paths. |
| 2, 3, 4, 5, 11 (photos 1, 5) | B map space & transit panel | `c79dead`, `a4ee23f` | `TransitLayerPanelPolicy`, measured-bounds `PlaceSheetChromePolicy`, brand header removed; bare-map tap restores chrome. |
| 1, 6, 7, 7.1 | C live vehicles | `bc5caf4` (+polish in `227cfb2`) | Vehicle-run resolution/progress, `transitVehicleSource`, faster cadence, Oběhy observed-GPS vs Transitous honest absence. |
| 8, 9 (photo 5) | D planner & alternatives | `227cfb2` | Header collapse hysteresis, `RouteComparison.displayDeltaMinutes`, compact strip + atomic `candidateId` adoption. |
| 10, 10.1, 10.2, 10.4 (photos 2, 3, 4) | E navigation visibility | `38d442b` | Compact bar always shows End, grouped expanded actions, single-owner overlays, step preview. |
| 10.3 | F editable itinerary | `02c2416` (+dwell retention in `bb53966`) | Per-visit identity, travel-time optimisation (labelled heuristic), atomic apply/rebase. |
| 12 | G contrast & shapes | `bb53966` | `StageGContrastTests` measured composite ratios (graphics >= 3.0, text >= 4.5). |
| 13 (photo 7) | H transit v6 + comparison + guidance | `7651608`, `5680550` | Photo-7 `panelKey` latch root-cause fix + regression; Transitous v6 paging/dedupe; door-to-door ranking; transfer margins; guidance advice. |
| 14 (photo 6) | I worldwide fuel | `c286cd1`, `fa65158`, `a4e5fd3` | Registry + 9 adapters (7 keyless live-probed 2026-12-15), truth rules, photo-6 bubbles both engines, Keychain keys, MapaPump `/me/usage`; see `docs/FUEL_COVERAGE_MATRIX.md`. |
| 15 | J traffic repaint | `8c4d9dd`, `665dce1` | Matcher rescue + rejection diagnostics, stationary-GPS origin fallback, `trafficPaintVersion`, Apple atomic overlay exchange, shared snapshot reads. |
| Bus-lines jank (owner report) | J Block C | `8c4d9dd`, `665dce1` | O(N) overlay membership/index maps, split zoom thresholds, cached label plan, 220-part Apple budget with dense-BUS casing skip. |

Owner follow-up before push (Partyzánská screenshot): Valhalla routes now align to the smooth Apple basemap geometry via AppleValhallaGuide.alignValhallaToApple (DRIVE + WALK, fail-closed) with 100% Valhalla instructions/lanes/roundabout exits kept; multi-candidate guidedRoutes pairing added; OSRM passes real avoid options/alternatives to the candidate and runs an independent bounded (4 s) Apple alignment query in parallel on the VALHALLA/AUTO path (never on MapLibre). Evidence: StageKValhallaAppleAlignmentTests (7 tests).

### Verification state — three honest groups

1. **Verified locally (Windows, 2026-12-15):** core JVM suite (153/1372/0/0 above);
   `:shared:compileKotlinIosArm64`; `swiftc -parse` syntax on all 14 Swift files;
   `git diff --check e83b6c9b..HEAD` clean; history scan (no `.agents/`, `.gguf`,
   `Frameworks/`, screenshots or prompt files in `e83b6c9b..HEAD`; the only key-shaped
   strings in tree are fake test fixtures `mp_test`/`mp_secretvalue`); workflow checks
   (`.github/workflows/fast-ipa.yml` device-only arm64, `.gguf` absence assert, llama
   absent from widget assert; `.github/ios/llama-runtime.sh` pinned b13331 SHA-256 +
   size; `project.yml` app `iOS: "16.0"`). Live read-only probes 2026-12-15: HuggingFace
   pinned Qwen revision, llama.cpp b13331 XCFramework, Transitous v1+v6 (5 Olomouc
   itineraries + cursors), FR ODS (37 in 5 km Paris sample), AT E-Control (Vienna),
   SI Goriva (186 in 50 km Ljubljana), IT FuelWide/MIMIT (21132 total, Rome sample),
   AU-WA FuelWide/FuelWatch (1003 total, Perth sample), GB CMA/Asda JSON, MapaPump
   REST v1 documentation/OpenAPI (Bearer-header auth; no key exercised).
2. **Pending macOS CI (Fast IPA workflow after Neon's push):** full Xcode Swift
   typecheck/link of the weak-linked `llama.xcframework`, device arm64 IPA build,
   and the workflow's own assertions (single-slice XCFramework, no `.gguf` in IPA,
   no `llama` in widget). Windows `swiftc -parse` does not typecheck.
3. **Pending physical iPhone 14 (not measured on hardware):** Qwen3-0.6B Q8_0 speed,
   memory and answer quality; Apple Maps dark-mode rendering; photos 1-7 sequences on
   the real display; live 60 fps pinch zoom with Bus lines on; MapaPump key saved in
   Keychain and verified live; live traffic repaint while driving (passenger fixture).

### External dependencies

Pinned Qwen3-0.6B-Q8_0 GGUF (rev `23749fef…`, SHA-256 in `KiteAiModel.kt`, Apache-2.0,
downloaded on device only) and llama.cpp b13331 XCFramework (SHA-256 program pinned in
`.github/ios/llama-runtime.sh`); Transitous MOTIS v6 + v1 trip endpoints; Oběhy (CZ
observed GPS only); fuel: FR data.economie.gouv.fr (Etalab), AT E-Control, SI Goriva.si,
IT FuelWide/MIMIT (CC BY 4.0), AU-WA FuelWide/FuelWatch (CC BY 4.0), GB CMA/Asda,
MapaPump (user key, personal/non-commercial), HERE/TomTom (user keys); existing
routing (Valhalla/OSRM/Apple/Google optional). No cloud AI, no hardcoded secrets,
no downloaded executable code. Full per-market evidence:
[`docs/FUEL_COVERAGE_MATRIX.md`](FUEL_COVERAGE_MATRIX.md).

### Physical iPhone 14 checklist (short)

1. Cold install: no model download, no fuel fetch, no network surprise at launch;
   Settings -> Fuel prices shows keyless countries without network.
2. Kite AI: enable, download Qwen (Wi-Fi), ask EN/CZ trip questions; airplane mode
   still answers; delete model frees space. iOS 16.0–16.3 device: deterministic
   fallback labelled, no crash.
3. Photos 1–5: place sheet ownership, compact bar End always visible, expanded
   scroll without peeking rows, planner collapse + compact alternatives strip.
4. Photo 7 transit: Drive -> Transit shows the comparison immediately (no empty
   sheet), Earlier/Later keeps selection, live guidance phases without clock-only
   boarding.
5. Photo 6 fuel: search "gas station" and along-route fuel show real prices/badges;
   station detail lists grades + attribution; Roma/Perth/Sydney/CZ-without-key behave
   per matrix; save a MapaPump key and verify remaining quota.
6. Traffic: same-geometry severity changes repaint on stationary car (passenger
   fixture), partial/all clear restores blue; Bus lines pinch zoom stays smooth.
7. Both engines: repeat 3–6 on Apple Maps (dark/light/satellite) and MapLibre.
