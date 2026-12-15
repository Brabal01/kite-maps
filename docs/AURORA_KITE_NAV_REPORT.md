# Aurora Kite iOS - navigation, transit and verification report

Branch: `feature/aurora-ios`. Baseline for this Carbon/Muse cycle: **`0f707cb`**.
Last approved code HEAD before Stage J: **`7cd3a5e`**. Stage J is the local commit on top
of `7cd3a5e` (this commit: `AuroraStageJIntegratedVerificationTests.kt` + updated tracked
progress/report docs). Nothing in this cycle is pushed; no CI run, IPA or device result is
claimed.

This report separates four buckets throughout: **verified locally** (Windows host: JVM core
tests, Kotlin iOS-arm64 compile, Swift syntax parse, YAML/bash/project metadata and git
diff checks), **external gaps** (missing Apple entitlement/account/service/authorization),
**CI pending** (Stage K push triggers `.github/workflows/fast-ipa.yml`), and **physical
iPhone 14 pending** (rendered frames, gestures, sensors, audio, notifications, widgets,
Siri, Live Activities, MapKit runtime and real provider behavior). Source/core tests prove
state machines and layout contracts, never rendered frames or hardware behavior.

## Stage map (baseline `0f707cb` -> Stage J)

| Slice | Commits | Main outcome |
|---|---|---|
| Stage 0 | baseline `0f707cb` | Inventory + preservation/regression contract; pre-Stage-J checkpoint 102 suites / 1,108 tests, 0 failures. |
| Check 1 (A2/A7/A8) | `a36ffb1`, `514e4de` | First-open measured sheet detents/peek/fixed CTA bounds, transit collapse, panel-key ownership. |
| Check 2 (D2) | `2d5e1e2`, `14a8c73` | Nearer-split lane instruction, shared strip header, EN/CZ copy/voice, split retirement. |
| A | `30a0f3e`, `68b8ccb`, `5502b83` | Tokens/contrast/appearance, shortcuts, transit control states, chrome hide, layer reset, annotation priority, pressed-point menu, measure path, visible-rect fit. |
| B | `68b8ccb`, `5502b83` | Home/map refinement, B2-B9 policies and UI wiring. |
| C | `3039425`, `a5b2e78`, `37c77f5`, `d51d784`, `f1bb14e`, `071d3a3`, `5e777b4`, `e83bd2e` | Search/planner, route style/compare, route options/stops/dwell, schedules, route overview/preview restore. |
| D | `cfb64f9`, `4d421fc`, `e246002`, `ffbd70c`, `a6e4042`, `e42918e`, `d05679c` | HUD, camera, route revision seam, trip grid, alternatives, detours, arrival, voice, speed limits, walking compass. |
| E | `cb1f8a0`, `990e83b`, `0800e8a`, `3d45126` | Live traffic palette/repaint, faster offers, delay summaries, prefetch/backoff, incidents, data-status control. |
| F | `09fab46`, `2a53d9b`, `b45f581`, `1061e90`, `d638815`, `5ca222b` | Transit core F1-F7, exact departure trip framing, Lines network readability/focus/suppression. |
| G | `9025c92`, `4e2c2c4`, `5ca7bf4`, `8be5098`, `db73ee8`, `4215004`, `248fa59`, `e6d564e`, `45a0566`, `a8ccc7c`, `9b55066`, `bb5a6eb` | Live Activities/Island, companions, offline/reconnect/regions, sharing/history/parking/timer, weather/EV/widgets/Siri, GPX/export/collections/travel mode/simulation. |
| H | `57feb8e`, `8f291fc` | Searchable settings, optional metrics, marker choices, shortcut editing, privacy controls, onboarding, review fixes. |
| I | `30b248d`, `7cd3a5e` | Performance counters/work budgets/cache caps/cold start/GPS stress/trip recovery/redaction. |
| J | this commit (on `7cd3a5e`) | Screens x states matrix, four owner priorities re-verified, five synthetic end-to-end replays, full local/metadata/Swift checks, docs. |

## Navigation behaviour

### Routing, providers and map engines

- Shared route geometry pipeline for Apple Maps and MapLibre; Apple `MKDirections`, Valhalla
  and OSRM remain explicit providers and are never silently mixed. Explicit-Apple Valhalla
  guidance keeps the earlier whole-corridor verification/fail-closed/Eta/progress behavior:
  adopted Valhalla instructions/lanes on Apple geometry only after ordered corridor,
  waypoint, bearing/branch, roundabout and turn-coverage checks; mismatch falls back
  visibly to a complete labelled bundle ("Valhalla on Apple Maps" or complete Apple steps).
- One shared route palette/casing/label/hit policy: cyan selected, violet/contrasting blue
  alternatives, basemap-aware casing, distinct non-overlapping time labels, shared-corridor
  hit rules, overlay roles normalized by `MapOverlayPlanner` (one active route, stable
  draw order, incremental diff so GPS ticks do not rebuild unchanged overlays).
- Route options (avoid highways/tolls/ferries/unpaved/stairs, shortest/fastest) are passed
  only where the provider supports them; `RouteOptionSupport` reports unsupported options
  honestly (for example OSRM cannot enforce avoid options). Route comparison uses signed
  time/distance deltas relative to selection, toll evidence/names, benefits, arrival and
  never infers "no toll" from missing data.
- Stop editor supports reorder, optimize preview with fixed endpoints, per-stop arrival/dwell
  timing, insertion during guidance, and preserves the accepted route/voice state on cancel
  or failed recalculation. Schedules support Leave now / Depart at / Arrive by with
  provider-aware availability, time zones, overnight and DST handling. Route overview gives
  maneuver/restriction rows, complex junction previews, elevation where available, and
  restores original selection/camera exactly once on dismiss.

### Active guidance, lanes and HUD

- Maneuver HUD carries gradient hierarchy, dominant glyph, road shield/instruction, stable
  distance column and separate Then row where needed; urgent alerts outrank secondaries;
  compact/collapsed/stacked trip panel geometry keeps the puck above the live panel at all
  widths, insets and text scales. The 44pt minimum tap target and H2 optional-metric caps
  keep <=1 ETA slot and <=2 primary lines; collapsed strip is width-capped.
- Single-owner adaptive chase camera (`NavZoom`, `AdaptiveCameraBand`) widens while the next
  actionable maneuver is far, settles smoothly on approach with hysteresis, never moves
  during manual pan/overview/alternatives/itinerary/preview, and Reduce Motion returns
  speed-only framing with no distance-driven zoom travel.
- Traveled/upcoming route seam keeps stable overlay identity and shared route distance with
  a quantized progress hold; route revisions swap atomically, avoiding full-route rebuilds
  on every GPS tick (I1 fixture: 120 render passes -> 4 overlay updates, 119 skipped).
- **D2 / Check 2 lane guidance:** `LaneGuidance.resolve` finds the nearer split even when the
  next spoken turn is later, preserves physical left-to-right lane order, provider/mapped
  evidence, active/valid masks and movement; advisory copy is emitted only from reliable
  lane evidence, accepts direction-only fork guidance without inventing an all-lanes
  recommendation, combines same-junction text, and integrates into the lane strip header
  instead of stacking a new panel. Localized EN/CZ copy exists for "use lane(s)" and split
  instructions; one timely voice cue is allowed when voice is enabled (preview silent), and
  the cue retires on passage, route replacement, GPS loss or stop. Synthetic driving lanes
  are never shown for walking/cycling or unsupported Apple steps.
- **Speed HUD/NextLimitTile:** current sign remains 66pt; upcoming tile is 56pt wide with a
  36pt sign base, tight padding/spacing and compact distance text so it stays clearly
  smaller in round metric and rectangular US mph layouts. D11 keeps GPS speed, reliable
  posted limit, unit-aware optional alerts and unknown/stale clearing on road/direction
  change.
- **D12 walking:** walking compass policy trusts the device compass only inside its stated
  accuracy window; otherwise it falls back to movement bearing, route bearing or last known
  heading with an explicit low-confidence flag. Stationary walkers keep orientation and
  guidance; mapped pedestrian cues/crossings and walking turn haptics are evidence-based.
  Per-frame heading refresh and heading-stream lifecycle were review-fixed (`d05679c`).

### Voice, GPS trust, reroute and arrival

- Voice frequency/alerts-only/volume controls, localized road pronunciation (including
  Czech prompt fixes) and enum prompt deduplication prevent repeated/stale prompts after
  preview, interruption, reroute or resume.
- GPS acceptance keeps weak/stale/noisy/tunnel protection: age is checked against the live
  clock (not only the fix timestamp), stale/older-than-accepted fixes rejected, weak
  implausible bursts and single teleport spikes rejected before touching the tracker, brief
  wrong-direction glitches ignored while sustained reversal/deviation still triggers a real
  off-route decision. Valid fixes after gaps recover immediately with no permanent
  suppression.
- `ReroutePolicy` coalesces/cools down in-flight reroutes; newer route revisions cancel
  obsolete work; arrival confirmation guards against premature "arrived" from jitter,
  offers parking/final walk with confirmation and does not overwrite a saved car on a brief
  stop. Destination arrival/walk and history/statistics flow stays coherent.

### Live traffic, signals, road features, weather and offline

- `RouteTraffic` is the single deterministic slicer: overlap resolves by highest severity,
  adjacent equal severities merge, traffic clips to the untraveled route; cyan base, yellow
  slowdown, orange heavy traffic, red queue and deep-red near-standstill with basemap-matched
  contrast casing. Traffic OFF clears route spans (and Apple native basemap traffic), and
  severity/freshness-only refresh repaints in place without GPS movement. Unknown/disabled/
  stale statuses are explicit and never converted into invented localized congestion.
- Measured route flow is limited to the Brno coverage box (municipal Waze-for-Cities feed,
  CC BY). Outside Brno the Apple renderer falls back to native basemap traffic (honest
  surrounding-road behavior), MapLibre stays blue, and no span colour is invented; ordinary
  blue is not presented as proof of free flow. There is no Google/Apple traffic selector
  because no verified entitlement exists for one.
- Credible faster-route offers are rate-limited and carry savings/extra distance with
  Switch/Keep, preserving waypoints/avoidances/reroute settings. Delay summaries are
  deduplicated with affected distance, event location and freshness; tapping inspects the
  affected section. Filtered incidents/closures/roadworks/obstacles carry source/freshness/
  direction/expiry and avoid duplicates/unsupported predictions.
- Route signal/camera/restriction prefetch covers bounded prioritized route segments from
  planning through Start, wakes on pan, deduplicates in-flight requests, caches with hard
  caps and bounded LRU, retries transient failures with backoff, cancels obsolete work on
  reroute, and distinguishes empty from incomplete responses without city whitelists.
  Signals are navigation-relevant in guidance only, with STOP/crossings/rail kept distinct
  and proven-approach acceptance (route bearing/side evidence) instead of generic viewport
  symbols.
- Route weather uses open forecast checkpoints at estimated arrival times with freshness/gaps
  and explicit unavailable status; EV charging search/filter/charge-stop planning uses
  supported vehicle/connector inputs and never guarantees range/availability/working
  chargers.
- **G5 offline:** an active downloaded route continues with instructions/progress; offline
  guidance state lists unavailable traffic/map tiles/rerouting, suppresses reroute HTTP
  loops, speaks one offline notice, emits one safe reconnect action (reroute when waiting
  off-route, refresh live data when on route) and never resets progress/voice on reconnect.
  Licensed offline regions use OSM-only provider policy, size cap estimator, bounded
  download lifecycle, persisted regions and storage management. Diagnostic/crash-orphan and
  offline pre-checks were review-fixed.

## Transit behaviour

### Sources and honesty

- Oběhy remains the primary live vehicle/stop source inside Czechia; Transitous remains the
  A->B planner and source for absent services/outside coverage; manual mode/source choices
  stay manual. Distinct states remain: off, no feed, outside coverage, loading, zoom-in,
  empty, stale-only, failure/422/429 error. Failed cells do not discard working cells; 429
  pauses; late answers cannot repopulate after layer-off/route change.
- Oběhy stationary refresh keeps the two-clock freshness contract: live requires a
  successful fetch containing the vehicle within the fetch window AND a trustworthy fix
  age; `position_at` controls coordinate freshness when present, `last_seen` is fallback
  only, missing observations or far-future fixes are never live. Failed refreshes preserve
  still-fresh rows until genuine expiry; revalidation never promotes an old fix. Scheduled
  services (including FlixBus) never become live markers. Bounded vehicle interpolation
  stops extrapolating stale positions.
- Recorded earlier provider probes (not re-run in Stage J; no new network probe claimed):
  Oběhy aligned Brno cell returned HTTP 200 `/api/v1/vehicles` with `cache-control: no-cache`,
  `cdn-cache-control: max-age=5`, no documented Retry-After/rate contract; Valhalla with
  `turn_lanes: true` returned real lane arrays in Prague/Munich/Vienna with integer direction
  masks and optional active/valid; Waze's documented Partner Hub feed is 2-minute cadence
  per partner polygon and requires credentials/polygon not configured here.
- Waze requests stay on existing safe guided/browse windows and failure floors; the
  documented 2-minute partner feed requires partner credentials/polygon, so faster polling
  is blocked by policy rather than silently enabled. Brno municipal measured flow was
  recorded earlier as fresh inside the 5-minute window; coverage remains Brno-only.

### Stop board, exact departure trip and journeys

- Stop board rows classify scheduled/live/delayed/early/arriving/cancelled/stale/no-service,
  show line, destination, clock time, countdown, scheduled/live status, delay and age;
  midnight rollover uses epoch differences (not negative wall-clock subtraction) and agency
  clock offset is arithmetic/formatted when available. Stop filters survive refresh.
- **F2/F4/B9 exact departure checkpoint:** tapping any part of an actionable departure row
  opens a compact trip sheet over the map immediately (no Show lines/planner detour, works
  with global Lines off). The exact provider/service date/trip id/selected stop occurrence
  are kept together; direction, platform, departure time and stop sequence are validated;
  monotonic request guards reject late replies after another selection/dismissal including
  reused trip ids; opposite directions/short workings/branches/express patterns/loops/double
  stops/after-midnight runs are distinguished. The sheet shows the full run from actual
  origin to terminus, emphasizes boarding->onward via split geometry (earlier section
  thinner/quieter), boarding ring, destination label, direction chevrons, ordered timetable,
  Full trip / From this stop, and fit button. Camera fitting uses measured unobscured map
  rectangle excluding GPS/other vehicles/unrelated stops/network, antimeridian-safe bounds,
  keep-if-already-close else one tight transition; manual pan/pinch locks out refresh pull;
  Back restores board scroll/filters/layer state/camera; missing geometry shows verified
  ordered stops with explicit limited-data message, never invented segments or city snap.
- **B3/F4/F7 Lines network checkpoint:** overview-only by-transport/operator palette with
  exact mode colors, dark/light/satellite starting colors and non-color distinction (icons,
  stroke weight/treatment: bus slim, tram medium, metro bold cased, trolleybus glyph/treatment,
  train paired edge, ferry water treatment); operator colors preserved in data/badges/detail
  and legible on basemap; contrast checked on light/dark/satellite and color-vision
  deficiency separability; never reuses walk/approximate/traffic paint. Shared-corridor
  grouping uses true shared geometry with per-mode parallel bands/offsets and stable order;
  no geometry alteration or parallel-street displacement; tap chooser lists modes/lines/
  destinations. Legend chips double as filters with isolate/restore; manual edits clear
  isolation; focus dims unrelated context; exact-departure suppression hides unrelated
  lines and Back restores; cache keys invalidate on palette/theme/satellite/zoom-band/focus/
  suppression but not GPS ticks/same-band pans. Line identity is provider+route/line+
  direction/headsign, never bare line number.
- F5 live journey shows steps/remaining stops, platform, alighting reminder (shown only from
  live/GPS source, never auto-alights), transfer margins including live-delay-shifted
  arrival; at-risk/missed connections offer localized replacement, walking legs/missing
  real-time handled honestly. F6 optional Home favorite departures are bounded to 3 stops/
  3 departures/45s minimum refresh and pause offscreen/hidden/backgrounded.

## Features and personalization summary

- **G1/G2 Live Activities & Island:** core push policy/lifecycle/localized payloads; Swift
  LiveTurn serialized generation guard, stale dates, clear stale guidance while rerouting,
  arrival destination in bottom, stale dimming, compact/minimal/expanded Island hierarchy,
  cleanup on reroute/cancel/complete/restart. Runtime pending on device.
- **G3/G4 companions:** pure-core Watch contracts/haptic dedup and real `WCSession` phone
  relay with queue/reconnect; CarPlay template/route/guidance/disconnect contracts and
  honest `MISSING_ENTITLEMENT` Diagnostics. **External gaps:** no watchOS app target and no
  Apple CarPlay entitlement in this repo/build.
- **G7-G11:** one-time ETA share snapshot + honest local-only live contract; hosted secure
  live relay is an **external gap**. Local trip history/details/deletion/private mode,
  Day/Week/Month stats reconciled with units/time zones/exclusions, saved parking note/edit/
  clear/directions/FindMyCar audit, parking timer with real local notification + denied
  fallback and localized copy.
- **G14/G15:** Home Screen widgets for destinations/favorites/departures use quick-launch
  `kite://widget/...` deep links, privacy redaction and 15-minute refresh floor, coexisting
  with navigation Live Activity widget; **external gap:** no App Group entitlement/shared
  container, so no live widget data sync. Siri Home/Work/Find My Car/Favorites/Departures
  intents with percent-decoded deep-link ids, cold-start queue and missing-address handling.
- **G16-G20:** GPX import/export (segment preservation, metadata/name handling, sensitive
  metadata stripping, dual-engine preview, track-following vs calculated guidance), user
  collections preserving saved places on delete, travel mode units/formats/manual overrides
  with right/left-driving regions and border hysteresis, planned-route simulation with
  pause/speed/exit/banner and strict isolation from real GPS/history/sharing/parking/
  reporting/live probes, restoring prior state on End.
- **H1-H6:** searchable 9-group settings with deep EN/CZ index, optional navigation metrics
  with width caps/exclusive ETA slot, four location marker choices with contrast/anchor
  requirements, pin/reorder/reset shortcuts, granular privacy controls with explained
  destructive consequences/private mode stopping recording/sharing, skippable localized
  two-step onboarding guarded for returning users.
- **I1-I7:** performance counters/frame ring/overlay benchmark, work budgets + in-flight
  dedupe, hard RoadCache caps + bounded route LRU, deferred cold-start scheduler with first
  frame timings, deterministic GPS stress replay, validated atomic trip recovery + simulated
  save guard, default-deny diagnostics redactor with in-app preview. Exact deterministic
  fixture numbers are below.

## Full requirement ledger (all IDs, baseline `0f707cb`)

Status: **VL** = verified locally by core tests/compiles/syntax/config checks on Windows;
**IP** = implemented with production code/iOS compile parse, device runtime pending;
**EG** = external gap (partial independent parts recorded); **CP** = CI pending Stage K
push; **DP** = physical iPhone 14 pending. No item is claimed device-verified.

| ID | Status | Outcome / local evidence | Pending / gap |
|---|---|---|---|
| Stage 0 | VL | Baseline `0f707cb`; inventory/preservation/regression contract; pre-Stage-J 102 suites / 1,108 tests, 0 failures. | Device QA/CI pending; no intermediate push. |
| Check 1 (A2/A7/A8) | VL + DP | `a36ffb1`, `514e4de`: measured peek/detents/first-open CTA bounds/transit collapse/state ownership; Stage J re-verifies CTA visibility and detent order at all widths/scales. | Untouched first-frame device screenshots for all surfaces. |
| Check 2 (D2) | VL + DP | `2d5e1e2`, `14a8c73`: nearer-split resolver, integrated localized header, one-shot voice, retirement; Stage J EN/CZ/split/lane/strip sizing checks. | Real junction timing/lane visuals on device. |
| A1 | VL (tokens) + DP | Core type/spacing/radii/surface/action tokens, Theme rollout, contrast tests (`30a0f3e`). | Pixel visual QA over maps. |
| A2 | VL (core) + DP | Measured safe areas/header/footer, scrollable body, 44pt targets, wrapping; first-open bounds + Stage J matrix. | Clipped-control/VoiceOver device QA. |
| A3 | VL (core) | Dark palette starting values and measured contrast/AA helpers. | Rendered palette QA. |
| A4 | IP + DP | Icons/SF Symbols, selection states via shape/checkmark, marker image cache/contrast fixes (`8f291fc`). | Optical alignment/contrast on device. |
| A5 | IP + DP | Press feedback, restrained haptics, Reduce Motion/Transparency/VoiceOver policies + sheet snapping. | Animation interruption/runtime QA. |
| A6 | VL (core) + DP | `AppearancePolicy`/`SolarTimes`: system/light/dark/sunrise-sunset, high-contrast day nav, safe unavailable fallback; Stage J palette checks. | Real appearance transitions on device. |
| A7 | VL (core) + DP | Content-aware detents, single handle, Back/Close/Done semantics, drag/scroll/keyboard/rotation state preserve. | Gesture sequence device QA (cold/reopen/nested/keyboard/rotate). |
| A8 | VL (state contracts) + DP | Loading/empty/offline/error/disabled/permission-denied/retry + settings/privacy/onboarding/transit contracts in tests; Stage J state coverage. | Visual screen-by-screen audit on iPhone 14. |
| B1 | IP + DP | Header/search/map controls refined; map dominant, status consolidated. | Device visual check. |
| B2 | VL (core) + DP | Reorderable shorts Home/Work/Parking/Fuel/Food/More preserving addresses/edit path; serialization/default/reset tests. | Drag/persistence runtime. |
| B3 | VL (core) + DP | Adaptive Lines/Live/Stops/Departures control; `TransitControlStatus` OFF/LOADING/LIVE/STALE/EMPTY/UNAVAILABLE/NO_FEED/ZOOM_IN; Stage J asserts states. | Live count/freshness rendering on device. |
| B4 | VL (core) + DP | `ChromePolicy` auto-hide only on plain exploration; urgent guidance/attribution/controls/manual pan kept; one tap restores. | Touch/visual QA. |
| B5 | VL (policies) + DP | Layer previews/grouped switches/renderer capability/status/reset (`LayerReset`), provider switch during guidance. | MapKit/MapLibre runtime switch. |
| B6 | VL (core) + DP | `AnnotationPriority` rank/stable order, marker clustering/contrast/native cache fixes. | Dense-city overlap QA. |
| B7 | VL (core) + DP | Long-press actions including Navigate/Add stop/Save/Share/Copy/Nearby/Measure, pressed coordinate validated across camera changes. | Gesture/menu runtime. |
| B8 | VL (core) + DP | `MeasurePath` multi-point unit-aware totals/undo/clear/exit, jitter rejection. | Touch/UX runtime. |
| B9 | VL (core) + DP | Visible-rect fitting after panel/rail/keyboard while respecting manual camera; exact-departure measured fit/keep-close (see F2/F4/B9). | Camera runtime on device. |
| C1 | VL (core/Swift parse) + DP | Suggestions cancel/stale guard, history/favorites/category/distance, accent folding, voice denied fallback/iOS auth order. | Mic/Siri dictation runtime. |
| C2 | VL (layout core) + DP | Planner endpoints/swap/modes/cards/preferences/overview/save/long names/loading/error/retry; Stage J wrapping matrix. | Device cards/keyboard QA. |
| C3 | VL (core) + DP | Cyan selected, violet/blue alternatives, basemap casing, divergence/time labels, unified hit testing; Stage J parity/palette. | Rendered colors/hit testing on both engines. |
| C4 | VL (core) | `RouteComparison` signed deltas/arrival/tolls/benefits, honest missing toll data. | Screen typography QA. |
| C5 | VL (core) | Avoid options + shortest/fastest, provider support/fallback report; Stage J request-body + OSRM fallback checks. | Provider/UI device QA. |
| C6 | VL (core) + DP | Stop reorder/optimize/pinned endpoints/per-stop times/guidance insertion/cancel safety; Stage J move/dwell timeline. | Moving-map insert runtime. |
| C7 | VL (core) | Leave now/Depart at/Arrive by provider-aware, local timezone, overnight, DST tests. | Device clock/timezone UI. |
| C8 | VL (core) + DP | Maneuver/restriction overview, complex junction preview, elevation where available, selection/camera restore. | Preview rendering on device. |
| D1 | VL (core) + DP | Compact gradient maneuver card/hierarchy/distance column/urgent alerts; lane/speed HUD geometry. | Visual/tilt rendering. |
| D2 | VL (core) + DP | Lane path + Check 2: evidence order/masks/combined junctions/direction-only fallback/header copy/voice/retirement/sides/preview vs live; Stage J checks. | Real junction/glyph/timing QA on device. |
| D3 | VL (core) + DP | Adaptive follow camera bands/hysteresis/single owner/look-ahead/bearing/pitch; Reduce Motion; Stage J mode profiles. | MapKit pitch/zoom smoothness. |
| D4 | IP + DP | Smooth preview/location/return transitions, interruption safe, no second snap. | Runtime interruption QA. |
| D5 | VL (core) + DP | Stable overlay identity/shared distance/quantized hold/incremental overlay plan; I1 churn counters + replays. | No grey flash/chord/z-order frame proof. |
| D6 | VL (layout core) + DP | Collapsed trip panel, expanded adaptive action grid, pause/resume, Close != End, H2 metrics; Stage J geometry. | Device grid/actions/hit areas. |
| D7 | VL (core) + DP | Driving/walking/cycling alternatives with true deltas, preserve current trip on cancel/fail/no result. | Moving-car alternative flow. |
| D8 | VL (core) + DP | Search along route categories, routed extra-time detour preview before insert. | Live map/card UI. |
| D9 | VL (core) + DP | Destination entrances/parking/final walk confirmation, access honesty, saved-car guard. | Real destination geometry. |
| D10 | VL (core) + DP | Voice frequency/alerts-only/volume, localized pronunciation, prompt dedup, CZ fixes. | Audio route runtime. |
| D11 | VL (core) + DP | GPS speed/reliable posted limit/unit-aware alerts/unknown/stale clear on road change; review-restored canonical alert. | Real GPS/sign QA. |
| D12 | VL (core) + DP | Walking compass confidence/fallbacks/stationary preservation/turn haptics/cues/per-frame heading; Stage J source check. | Magnetometer/sensor runtime. |
| E1 | VL (core) + DP | 4-tier traffic palette/casing/in-place repaint/out-of-order/expiry/coverage, no invented congestion; Brno-only measured flow, Apple native fallback/MapLibre blue elsewhere; Stage J disabled state. | Frame/real-provider QA. |
| E2 | VL (core) + DP | Credible rate-limited faster offers with savings/distance/Switch/Keep preserving waypoints/avoidances/settings. | Live UI/voice QA. |
| E3 | VL (core) + DP | Deduplicated delay summary with affected distance/location/freshness + tap inspection. | Map tap/card QA. |
| E4 | VL (core) + DP | Bounded prioritized signal/camera prefetch planning->Start, pan wake, dedupe/cache/backoff/cancel, empty vs incomplete, no whitelist. | Real network/long-trip QA. |
| E5 | VL (core) + DP | Filtered incidents/closures/roadworks/obstacles/slowdowns with source/freshness/direction/expiry, dedupe/no prediction. | Live incident rendering. |
| E6 | VL (core) + DP | Compact data-status control source/last update/unavailable/attribution, no false live. | Device visual/accessibility QA. |
| F1 | VL (core) + DP | Stop sheet mode tile/name/favorite/Show lines/platform/departures/Done, filters survive refresh. | First-open/scroll restore on device. |
| F2 | VL (core) + DP | Board departure line/dest/clock/countdown/live/scheduled/delayed/cancelled/arriving/stale/no service, midnight/agency offset; exact-departure trip (F2/F4/B9). | Device board/clock/live provider QA. |
| F4 | VL (core) + DP | Directional line detail ordered stops/vehicles/transfers/favorites, provider+route+direction identity; exact trip + Lines checkpoint below. | Device detail rendering. |
| B9 (in F2/F4/B9) | VL (core) + DP | Exact-departure measured fit/keep-close/antimeridian-safe, manual camera respected; re-checked Stage J. | Camera animation on device. |
| F2/F4/B9 exact departure checkpoint | VL (core) + DP | `b45f581`, `1061e90`: one-tap exact run sheet, request guards, occurrence split, split-path boarding ring/chevrons, ordered timetable Full/From-stop, fit + Back restore, limited-data fallback; Stage J priority checks. | Swift rendering, same-line different termini, rapid taps/loops/partial geometry on device. |
| F3 | VL (core) + DP | Departure states/midnight clock/two-clock Oběhy freshness/bounded vehicle interpolation/follow/manual exit/stale stop. | Live motion/pins/follow on device. |
| F5 | VL (core) + DP | Live journey steps/remaining stops/alighting reminder/platform/transfer margin + live delay replacement/localized text; Stage J margins. | Real transfer/live UI QA. |
| F6 | VL (core) + DP | Favorite Home departures capped 3 stops/3 rows/45s refresh, paused hidden/offscreen/background; Stage J checks. | Device Home board QA. |
| F7 | VL (core) + DP | Geographic source discovery (Oběhy Czechia, Transitous planner/outside, manual preserved), cross-city cache/backoff, overlap/unavailable/outage, scheduled never live. | Multi-city live network/device QA. |
| B3/F4/F7 Lines network checkpoint | VL (core) + DP | `d638815`, `5ca222b`: overview by-mode/operator palette/contrast/CVD/non-color, corridor grouping/bands/offsets/treatments/chooser, legend isolate/restore, focus dimming, exact suppression/restore, cache keys, directional identity; Stage J priority checks. | Dense-city visual/tap parity both engines on device. |
| G1 | VL (core/Swift parse) + DP | Live Activities/Island push/lifecycle/payloads, serialized generation-guarded LiveTurn, stale dates, cleanup on reroute/cancel/complete/restart. | Lock screen/Island runtime. |
| G2 | IP + DP | Compact/minimal/expanded Island hierarchy, arrival bottom, stale dimming, NSLock generation/pendingTask. | No truncation/duplicate activity visual QA on device. |
| G3 | EG (partial local) | Watch contracts/haptic dedup/phone WCSession relay/queue/reconnect/Diagnostics; no watchOS target in build. | **EG:** no watchOS app target/entitlement; only already-installed paired watch app can receive. |
| G4 | EG (partial local) | CarPlay template/route/guidance/disconnect contracts + honest `MISSING_ENTITLEMENT` Diagnostics. | **EG:** Apple `com.apple.developer.carplay-navigation` entitlement/provisioning absent. |
| G5 | VL (core) + DP | Offline continuation/banner/one-shot voice/reroute suppression/single safe reconnect/pre-check/crash-orphan recovery/IO cache/Offline UI; Stage J replay. | Real tunnel/airplane offline continuation/rendering. |
| G6 | VL (core/Swift parse) + DP | OSM-only licensed offline regions, size cap estimator, bounded download/cancel/persist/delete/refresh/storage management. | Real region download/storage runtime. |
| G7 | EG (partial local) | One-time ETA snapshot share + recipient/expiry/revocation/stop, private sharing revoke, honest local-only live contract. | **EG:** no secure hosted live-share relay server; no continuous tracking. |
| G8 | VL (core) + DP | Local trip history details/deletion/private mode/simulated exclusion. | Device persistence/relaunch. |
| G9 | VL (core) + DP | Day/week/month statistics reconciled with history/units/time zones/exclusions/deletion; Stage J summary. | Device visual/timezone QA. |
| G10 | VL (core) + DP | Saved parking/edit/clear/directions/FindMyCar audit/no car overwrite on brief stop. | Parking sheet/intent runtime. |
| G11 | VL (core/Swift parse) + DP | Parking timer create/edit/cancel, localized notification copy, real local notification + denied fallback, preset UI. | Permission allow/deny notification runtime. |
| G12 | VL (core) + DP | Route weather checkpoints/Open-Meteo/parser/hazards/freshness/gaps/5-min cache/unavailable. | Live forecast UI on device. |
| G13 | VL (core) + DP | EV profile/connectors/OSM chargers/Overpass charge-stop planning/reserve spacing/no-guarantee disclaimer. | Live charger UI/planning. |
| G14 | EG (partial local) | Quick-launch Home widgets/deep links/privacy/15-min floor/geometry/coexist with nav widget. | **EG:** no App Group entitlement/shared container (no live widget sync); device widget/deep-link runtime pending. |
| G15 | VL (core/Swift parse) + DP | Siri Home/Work/Find My Car/Favorites/Departures/deep-link cold-start queue/missing address. | Siri runtime on device. |
| G16 | VL (core) + DP | GPX import validation/size/segment-preserving parser/metadata/name/no Null Island/dual-engine preview/track vs guidance distinction. | File picker/preview runtime. |
| G17 | VL (core/Swift parse) + DP | GPX/pro-trip export sensitive-metadata stripping/round-trip/cancel. | Share sheet runtime. |
| G18 | VL (core) + DP | Collections create/rename/reorder/move/delete, saved places preserved, route-only GPX fix. | Device gestures/persistence. |
| G19 | VL (core) | Travel mode units/12-24h/manual overrides/right-left regions/border hysteresis; Stage J global/border matrix. | Real cross-border GPS QA. |
| G20 | VL (core) + DP | Simulation start/pause/speed/exit/banner/strict isolation/End restore compact UI; Stage J replay + I6 save guard. | Runtime simulation UI/restore. |
| H1 | VL (core) + DP | Searchable 9 settings groups, deep EN/CZ index, Czech accent search, preserved controls/back paths; Stage J checks. | Long Czech/VoiceOver settings QA. |
| H2 | VL (core) + DP | Optional nav metrics/width caps/exclusive ETA/<=2 primary lines/collapsed strip; Stage J width/scale checks. | Device metric strip persistence/appearance. |
| H3 | VL (core) + DP | Four marker choices/contrast specs/anchor parity. | Marker render/anchor on device. |
| H4 | VL (core) + DP | Shortcut pin/reorder/reset persistence/default; Stage J round-trip. | Drag/persistence runtime. |
| H5 | VL (core) + DP | Granular privacy controls, destructive consequences EN/CZ, private mode stops recording/sharing/revoke. | Dialog/private-mode live QA. |
| H6 | VL (core) + DP | Skippable localized two-step onboarding, returning-user guard, contextual permission fallback. | First-install/returning-user runtime. |
| I1 | VL (deterministic counters) + DP | Real perf counters/frame ring/guarded overlay benchmark; measured 120/4/119 + 1/10 below; no Instruments claim. | Real device frame-time/memory/request/battery profiling. |
| I2 | VL (core/counter) + DP | Work budgets (active guidance unthrottled, offscreen non-essential polls paused) + in-flight dedupe; measured 3 issued/1 deduped. | Real network/battery observation. |
| I3 | VL (core stress) | Hard RoadCache caps 4,000 ways/2,000 cameras/4,000 signals after 10k/5k/5k inserts; LRU 12 after 50+1 routes; A->B->A cache hit 2 fetches. | Long real trip memory/observer QA. |
| I4 | VL (synthetic scheduler) + DP | Deferred cold-start scheduler/first-frame timings; measured 250ms, 2/2 executed, 0 pending. | Actual iPhone 14 cold start/first usable map/search. |
| I5 | VL (core replay) | Weak/aged/stale/noisy/spike/tunnel/wrong-direction deviation stress: zero false reroutes on bad data, no permanent suppression. | Outdoor GPS/tunnel real drive QA. |
| I6 | VL (core) | Atomic validated trip recovery decisions/expiry/invalid/ended/simulated guards + simulated save guard; Stage J replay. | Kill/relaunch recovery offer runtime. |
| I7 | VL (core) | Default-deny diagnostics redactor (coords/places/ids/phones/emails/URLs/tokens/keys/device IDs/history), Unicode/date-safe review fix, in-app preview. | Exported file/share sheet runtime. |
| J1 | VL (pure core) + DP | 22 viewport shapes x 4 insets x 3 text scales x 2 languages x 5 appearance/motion = 2,640 matrix combinations; state contracts; re-verified owner priorities A2/A7/A8, D2, F2/F4/B9, B3/F4/F7. | Rendered screenshots/VoiceOver/gestures on device. |
| J2 | VL (synthetic replays) | Five end-to-end replays: driving lifecycle; walking/cycling alternatives; MHD exact departure/transfer/replacement; interrupted recovery/offline/simulation isolation; global/border/dual-engine/cache caps/missing coverage. | Real MapKit/MapLibre frames, providers, dense/rural/cross-border device matrix. |
| J3 | VL | Required Windows checks: core JVM, iOS arm64 compile, Swift parse, YAML/bash/project validation, `git diff --check 0f707cb..HEAD`; results below. | Xcode Release/MapKit runtime unavailable on Windows. |
| J4 | VL (config/syntax) + DP | Focused Stage J 9/9, full 103 suites/1,117 tests, Swift parse exit 0, changed files reviewed, explicit iPhone 14 checklist. | Linked iOS build/signed IPA/CI/device checks pending Stage K. |
| J5 | VL (git) | Only Stage J test + tracked docs committed; untracked prompts/`.agents`/output excluded; no push/PR/merge. | Carbon Stage K review/push. |

## Measured deterministic counters (synthetic fixtures; not device metrics)

No device frame times, memory trend, network/battery observations, startup timings or
screenshots were measured on hardware. These exact values are asserted by
`AuroraStageIPerformanceReliabilityTests` (and re-used by Stage J):

| Item | Measured value | Conditions |
|---|---|---|
| I1 overlay churn | **120 render passes / 4 overlay updates / 119 skipped** vs **120 naive** | 120 steady same route+camera ticks (1 initial paint) + 3 route changes with `OverlayKeyGuard`; redundant rebuilds skipped. |
| I1 snapshot churn | **1 snapshot built / 10 skipped unchanged** | One build + ten unchanged skips; frame samples 12.0/20.0 ms -> max 20.0 ms, P50/P95 present, summary says "no Instruments". |
| I1/I2 request dedupe | **3 network issued / 1 deduplicated** | Duplicate blocked while in-flight, retry allowed after finish; active-guidance GPS min interval 0, offscreen/background non-essential polling disabled. |
| I3 road cache | **4,000 ways / 2,000 cameras / 4,000 signals** | 10,000 ways / 5,000 cameras / 5,000 signals inserted in two batches; record count <= 10,000; clear -> 0. |
| I3 route evidence LRU | **12 cached routes** after **50 + 1** warm routes; **A->B->A = 2 fetches** | `MAX_CACHED_ROUTES = 12`; oldest evicted/newest kept; third warm READY_FROM_CACHE using LRU. |
| I4 cold start | **250 ms** launch->first usable; **2/2 deferred executed**, **0 pending** | Synthetic clock 1,000 -> 1,250 ms; duplicate defer rejected, `runDeferred` idempotent, first usable recorded once. |

## Local verification results and separation

**Verified locally on Windows host (this Stage J tree):** core `:core:jvmTest` **103
suites / 1,117 tests / 0 failures / 0 errors / 0 skipped** (pre-Stage-J 102/1,108; Stage J
focused 9/9); `:shared:compileKotlinIosArm64` **BUILD SUCCESSFUL** (metadata compile, not
linked Xcode build); `swiftc -parse` exit 0 on all `App/Sources/*.swift`,
`Shared/NavActivity.swift`, `Widget/NavWidget.swift`; `project.yml` and
`.github/workflows/fast-ipa.yml` YAML parse OK (one job, `macos-26-intel`, timeout 360 min);
`bash -n .github/ios/shared-app.sh` exit 0; `git diff --check 0f707cb..HEAD` clean; only
Stage J test + tracked docs committed, untracked prompts/`.agents`/outputs excluded. Not
run: Xcode/MapKit runtime, Instruments, iOS simulator tests, Android app build, CI.

**External gaps (not fakeable locally, honest user-facing explanations/diagnostics only):**
G3 Apple Watch (no watchOS app target; phone relay/contracts only), G4 CarPlay (missing
`com.apple.developer.carplay-navigation` entitlement), G7 live trip sharing (no hosted
secure relay server; one-time ETA snapshot/local-only session contract), G14 widgets (no
App Group entitlement/shared container; quick-launch deep links only), Google Places UI Kit
authorized marker layer (no authorization/linked UI kit; Apple places remain visible),
Waze Partner Hub feed/credentials/polygon (existing safe windows; Brno municipal flow
Brno-only), and no verified Google/Apple traffic switch entitlement.

**CI pending (Stage K push only):** no push or run yet. `.github/workflows/fast-ipa.yml`
must run core tests, XcodeGen, release arm64 framework via `.github/ios/shared-app.sh
device`, unsigned generic iOS arm64 Release build, widget `.appex` embed, ad-hoc signing,
IPA integrity checks, upload `Aurora-Kite-iOS-Fast` and record the actual SHA/Xcode/checks
in `DEVICE-TEST-BUILD.txt`. No run URL/build number/checksum/artifact link is claimed.

**Pending physical iPhone 14 checklist (navigation/transit focus; full consolidated A-J
steps are in `docs/AURORA_KITE_PROGRESS.md`):**

1. Install the future `Aurora-Kite-iOS-Fast.ipa` from the exact pushed SHA; verify
   `DEVICE-TEST-BUILD.txt` SHA/run ID/version; launch cold.
2. **First open every surface without swiping** (planner 4 modes + 2 routes, sheets,
   dialogs, stop board, exact trip, layers/settings): expected complete visible primary
   action/label/icon/hit area >=44pt and no clipped footer; repeat after delayed load,
   nested sheet, keyboard, rotate, large text; no stale scroll/drag inheritance.
3. **D2 split:** drive/stand through mapped split fixtures (straight-through with turn-only
   lane, right turn-only with two through lanes, center-only lane, left-hand country, two
   consecutive splits, nearby exit): expected integrated localized header with nearer-split
   distance, correct arrows/active lanes, later turn separate, at most one voice cue, no
   flashing, preview silent, retirement on pass/reroute/GPS loss.
4. **HUD/lanes/speed:** compare 56pt upcoming tile/36pt sign vs 66pt current at 50->90,
   90->50, 130 and US mph; 2/3/5/6/9+ lanes at 320-430pt/large text/EN-CZ/VoiceOver; expected
   no overlap with puck/trip panel/Back and accessible summary.
5. **Transit boards/exact departure:** Olomouc/Vienna stop boards, midnight/agency states,
   stale/cancelled/arriving/live; tap two same-line different-terminus departures (no Show
   lines): expected immediate compact sheet, exact origin->terminus shape, boarding ring,
   chevrons, quieter pre-boarding, tight fit in unobscured rect or keep-if-close, ordered
   timetable Full/From-stop, pan/pinch lockout + fit button, rapid taps/stale replies
   rejected, Back restores scroll/filters/layers/camera, loop/partial geometry limited-data
   message.
6. **Lines network:** mixed modes/shared corridors/transfers; switch by-mode/operator palette
   without reload, check contrast light/dark/satellite plus glyph distinction; tap corridor
   chooser; legend isolate/restore and manual edit clearing; focus dim; exact-departure
   suppression/Back restore; live pins freshness/stale/outage/filter X; cross-city
   Olomouc->Brno->Vienna->Olomouc cache/backoff, no stale/duplicates, both engines.
7. **Driving lifecycle (passenger/stationary fixture):** planning alternatives -> Start ->
   step preview/return -> traffic refresh -> missed turn/reroute -> stop insert/dwell ->
   arrival/parking/walk; expected coherent route/ETA/voice/HUD/overlays and no stale
   Live Activity/overlay or false reroute on GPS noise.
8. **Walking/cycling:** alternatives/options/fallback, no car lanes, mode camera profile,
   walking compass confidence/fallback/stationary/haptics/cues.
9. **Offline/recovery/simulation:** mid-route tunnel/airplane -> downloaded route continues,
   banner names unavailable traffic/map tiles/rerouting, one voice notice, reconnect one
   action; kill/relaunch active trip -> valid recovery offered once, expired/ended/simulated
   discarded; simulation banner/isolation/pause/speed/exit/restore.
10. **Traffic/road features:** Brno 4-tier traffic vs outside coverage (D35/Vienna Apple
    native fallback/MapLibre blue, no invented spans), severity refresh, Traffic OFF clear,
    faster offer Switch/Keep + rate limit, delay summary source/freshness/tap, proven-approach
    signals/cameras/crossings/rail, data-status source/last update/attribution.
11. **Extensions/companions:** Live Activity/Island next turn/distance/arrival across
    reroute/cancel/complete/restart (no stale/duplicate); Siri Home/Work/Find My Car/
    Favorites/Departures cold start/missing address; parking notification allow/deny;
    widgets quick-launch/privacy/15-min floor/coexist (no live App Group sync); Diagnostics
    honest watchOS/CarPlay gaps; separately installed paired Kite watch app relay if
    available.
12. **Device performance/accessibility:** same route/camera/inputs with Instruments/frame
    distribution, overlay counters, request counts, memory/battery; VoiceOver/Reduce Motion/
    Reduce Transparency; landscape/notch/Dynamic Island; light/dark/satellite/HC; map
    attribution visible and no hidden overlay intercepts touches; Apple Maps + MapLibre,
    right/left driving, dense city/rural/cross-border/missing coverage.

Never use a moving driver to operate test UI. No motion/screenshot/audio/provider claim is
made until these checks are actually run.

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
