# Aurora Kite iOS — working state (Muse cycle Stages A–E, local verification)

Branch: `feature/aurora-ios`
Current code HEAD: **`d5fdbc9`** (Stage D), plus this Stage E verification/docs commit on top.
Baseline for this cycle: **`ce311c4`** (previous cycle's Stage F docs). Nothing in this cycle is pushed.
Stage E verifies this local tree only; it does **not** push, dispatch CI or claim a physical-device result.

**New cycle (alignment/signals/UX, baseline `1a3de7f`):** Stages A–D are committed
(`7eaf49c`, `9ac0447`, `4027202`, `4de92c7`, verification `f47aeb4`) — blue-line
seams, signal delivery to both renderers, UI alignment, and local release
verification (732 JVM tests, iosArm64 compiles) in `docs/AURORA_MUSE_ALIGNMENT_STAGE_D.md`
(per-stage: `…_STAGE_A.md` … `…_STAGE_C.md`). Physical iPhone test remains pending;
the Fast IPA run for this exact SHA is monitored separately.

This file separates **implemented**, **verified locally or against a recorded provider probe**, **verified by Xcode CI (pending push)**, and **pending on a physical iPhone 14**. No device result is claimed without a device run. Source-level tests prove state machines and seams, never rendered frames.

## Current follow-up cycle (Muse, one session, stages A–E)

| Stage | Commit(s) | Outcome |
|---|---|---|
| **A** | `ac6581d` | One zoom-aware transit-map policy for both engines: thin per-mode lines, trunk labels from z11, city station dots from route-owned identity, priority-ranked stop labels, shared-corridor ids/names retained, legible provider/fallback colours. |
| **B** | `c38799d`, `0052e1b` | Explicit Apple driving only: independent Valhalla instructions installed atomically on Apple's own geometry/identity/ETA only after bidirectional ordered-corridor, waypoint-order, per-maneuver bearing/branch, roundabout-exit and turn-coverage verification (no short-route exemption); any doubt fails closed to complete Apple steps with a visible card label. Field-QA follow-up: on mismatch with a valid candidate, the primary route now falls back to the Valhalla route as a complete labelled bundle on the Apple basemap instead of Apple words. |
| **C** | `0bfa967`, `0864831` | Stable traveled stroke (shared 5 m quantized hold in both engines; no Swift order-enforcement churn on progress ticks); verified traffic lights shown in planning and shared into Start/reroute (read-only renderer peek, owner invalidation kept; periodic 60 s foreground flow refresh through the shared gate); Brno directed measured flow with per-observation expiry and honest Apple-native fallback outside coverage. No Google/Apple traffic switch is offered — no verified entitlement exists for one. Field-QA follow-up: Oběhy vehicle freshness is now two-clock (fetch presence + fix age) so slow-reporting vehicles keep live pins across stationary 30 s cycles, and the filter X on Live vehicles switches the actual layer off (polling stopped, pins cleared, modes/Lines/Stops preserved) — see `docs/AURORA_MUSE_STAGE_C_OBEHY_REFRESH.md`. |
| **D** | `d5fdbc9` | Hysteresis-banded adaptive follow camera (only while follow owns the camera; Reduce Motion respected) and directly tappable upcoming-step rows by exact route index with generation guards. Field-QA follow-up: shared sheet grabber on all modal sheets, 44dp header targets, Reduce-Motion sheet snapping, and separated transit label anchors on dense corridors — see `docs/AURORA_MUSE_STAGE_D_UX_SHEETS_TRANSIT.md` (device screenshots pending). |
| **E** | this commit | Local verification only: full checks below + integrated-transition test; status docs updated. No push/CI/IPA yet. Field-QA cycle Stage E: 717-test clean rerun, iOS arm64+simulator compiles, Swift parse (0 Swift files changed), docs updated with exact provider behaviour + native-iPhone pending items. Still no push/CI/IPA. |

Per-stage evidence: `docs/AURORA_MUSE_STAGE_A_TRANSIT_MAP.md`, `…_STAGE_B_APPLE_VALHALLA_GUIDANCE.md` (incl. B-correction), `…_STAGE_C_STROKE_SIGNALS_TRAFFIC.md`, `…_STAGE_D_CAMERA_UPCOMING.md`.

## Verified locally on this Windows host

| Check | Result |
|---|---|
| `.\gradlew.bat --no-daemon -PcoreOnly :core:jvmTest --rerun-tasks` (from `android/`) | **65 suites, 678 tests, 0 failures, 0 errors, 0 skipped** (previous cycle; field-QA Stage E clean rerun: **69 suites, 717 tests, 0 failures**) |
| `.\gradlew.bat --no-daemon -PnoAndroid :shared:compileKotlinIosSimulatorArm64 :shared:compileKotlinIosArm64` | **BUILD SUCCESSFUL** |
| `swiftc -parse` on all five `App/Sources/*.swift` files | **exit 0 each** (syntax only) |
| `bash -n .github/ios/shared-app.sh` (Git Bash) | **exit 0** |
| `.github/workflows/fast-ipa.yml` YAML parse (PyYAML) | **OK** — one job, `macos-26-intel`, 360 min |
| `git diff --check` | **clean** (only Git LF/CRLF notices) |
| Xcode Release / MapKit runtime | not available on this Windows host |
| Android SDK build | not run; this branch targets iOS; no CI dispatched |

### Recorded provider probes

- **Oběhy:** one aligned Brno cell (`16.5,49,16.75,49.25`) returned HTTP 200 from `/api/v1/vehicles`; headers were `cache-control: no-cache`, `cdn-cache-control: max-age=5`, with no `Retry-After`. The public OpenAPI documents only a 200 response for `/vehicles`; no rate-limit or cache contract is documented. The app’s stationary-cell path is 15 s check / 25 s revalidation, producing about 30 s between real refreshes.
- **Valhalla:** public FOSSGIS `/route` with top-level `turn_lanes: true` returned real lane arrays for Prague (7 maneuvers, 4 with lanes), Munich (11/4) and Vienna (15/10). Fields were integer `directions` masks, optional `active`/`valid`; most unranked lanes omitted `valid`. This evidence is recorded, not a device render.
- **Waze:** the official Waze Data Feed is a Partner Hub polygon feed updated every 2 minutes. Kite has no partner credentials/feed URL, so the current live-map/WazeLive endpoints remain on their existing 90 s guided / 120 s same-area windows. Polling speed-up is **blocked**; the scheduler/coalescing/Retry-After/foreground/setting contract is covered by fixtures.
- **Brno/Waze route flow (Stage C, 2026-12-10):** the production municipal query returned **2 features** inside the 5-minute freshness window (both provider level 3 → app severity 2), newest observation **2.7 min** old, no transfer-limit truncation. Coverage is Brno only (lat 49.10–49.32, lng 16.35–16.75); D35, Vienna and the rest of the world are `NOT_COVERED` by design (Apple-native basemap traffic on the Apple renderer, plain blue on MapLibre — never invented spans).
- **Transitous routes (Stage A, 2026-12-10):** Olomouc z11 box returned 1,014 polylines, Vienna z11 5,136 — the density the Stage A caps/label tiers exist for; one Olomouc tram route-details returned 11 stops (the owned-stop source for city dots).
- Historical Oběhy Prague/Olomouc probe from the previous cycle remains in the earlier evidence below; it is not re-labelled as a current device result.

## Verified by Xcode CI — PENDING PUSH

No CI run has happened for this cycle (Stage E dispatches nothing). The one expected workflow is `.github/workflows/fast-ipa.yml` (re-inspected in Stage E: YAML parses, single job):

- runner **`macos-26-intel`**, **`timeout-minutes: 360`**;
- `.github/ios/shared-app.sh device` links only `:shared:linkReleaseFrameworkIosArm64` into a single-slice **`ios-arm64`** Release `KiteShared.xcframework`;
- core JVM tests, unsigned generic iOS arm64 Release, widget `.appex` embedding, ad-hoc deep strict signing, IPA integrity checks and upload of **`Aurora-Kite-iOS-Fast`**;
- no Android workflow, simulator build, Full Verification or merge.

The generated `DEVICE-TEST-BUILD.txt` records the run's actual SHA, branch, Xcode version, version/build number, checks and the physical-device PENDING state (no hardcoded counts). The authoritative local suite for this checkpoint is **678 tests / 65 suites**.

## Pending physical iPhone 14 checklist (consolidated A–E)

Host tests prove state machines and seams, never rendered frames; everything below is unverified on device until run.

**New this cycle — check first:**
- **Transit map (A):** Olomouc and Vienna, tram+bus together/separately, Apple + MapLibre, light/dark: thin network, numbered trunks at city zoom, dots on interchange/termini, glyphs+labels at street zoom; pan/rapid pinch across z11/12.5/13/14.5; tap shared-corridor line/label and a city dot.
- **Apple+Valhalla guidance (B):** explicit Apple provider where Apple steps are wrong but shape is right — card reads “Apple Maps · Valhalla guidance” with Apple line/ETA/progress; parallel/different-branch drives fall back visibly to complete Apple steps (“Apple Maps · Apple guidance”), never mixed; multi-stop order, late reroute, alternatives, renderer switch.
- **Traveled stroke (C1):** frame replay under the puck — stopped/creeping/jitter, traffic refresh, reroute, renderer switch, several zooms, both engines.
- **Signals (C2):** planning shows verified traffic lights at overview/street zoom in both engines; STOP/crossings only after Start; passed lights drop; reroute near lights prompt; opposite/side/overpass objects never appear. **Stage A field pass:** bounded near-first window fetch with cached-evidence fallback and expiry, proven-approach acceptance at corners/dual carriageways, MapLibre planning floor — see `docs/AURORA_MUSE_STAGE_A_SIGNALS.md`; device verification still pending.
- **Congestion (C3):** Brno live jams before/after Start, severity-only repaint, Traffic OFF clears, 60 s refresh at rest and moving. Outside Brno incl. D35: Apple-native basemap traffic on Apple Maps only, plain blue on MapLibre, no invented spans. There is **no Google/Apple traffic switch** — none offered, no verified entitlement.
- **Adaptive camera (D1):** km-ahead widening then smooth settle; jitter/stale/stop/pass/reroute/panel drags must not pump; manual/overview/alternatives/itinerary/preview ownership respected; Reduce Motion = no zoom travel; arrow stays clear of the panel.
- **Upcoming rows (D2):** tap rows in standard/compact/straight-lane banners (scrolled, large text, VoiceOver, EN/CZ): exact junction preview, guidance uninterrupted, single clean return after passing.
- **Field-QA bundle (B):** explicit Apple + genuine divergence reads “Valhalla · on Apple Maps” (complete bundle, coherent progress) in preview **and** active guidance; same-corridor reads “Apple Maps · Valhalla guidance”; curves/parallel roads 2D+3D.
- **Field-QA live vehicles (C):** stationary Olomouc ≥3 refreshes incl. slow fixes; outage → stale → expiry timing; filter X → Layers Live OFF instantly, re-enable restores modes; missing/future-timestamp rows never live. Both renderers.
- **Field-QA sheets (D):** grabbers visible+draggable on Layers/Waze/Parking sheets; 44dp closes (incl. Waze info card); VoiceOver detent actions; Reduce Motion snap; Dynamic Type/light-dark screenshots.

**Carried over:**
1. Install the eventual `Aurora-Kite-iOS-Fast.ipa` built from the exact pushed SHA; compare `DEVICE-TEST-BUILD.txt` SHA/run ID.
2. Olomouc field walk: **Pavlovická** and **Autobusové nádraží** stops, live vehicles, boards, source/age detail and stale/empty/error/outside-coverage states.
3. Reproduce **Fotka 1/2/3/4** at the same locations/zoom: route line, transit overlays, preview/guidance HUD and collapsed trip panel.
4. Record video of the stopped vehicle/puck and check for jitter, camera wobble, progress-step smoothness and atomic gray/blue seam.
5. **Hodolanská / 17. listopadu:** same-direction traffic light, STOP/crossing layers and evidence-based lane cards in real guidance.
6. **Olomouc → Brno → Vienna → Olomouc** transit-line sequence: cross-city line loading, cache/backoff, no stale or duplicated lines, both renderers.
7. **Branka u Opavy** preview → Start with Valhalla and Traffic ON: native Apple traffic in preview; native surrounding-road fallback in guidance because Valhalla has no measured route spans; no invented route colours; Traffic OFF clears both.
8. A Google route with measured spans: full-width yellow/red/dark-red intervals, continuous blue/traffic/gray joins, severity-only refresh repaint, reroute clears old intervals, alternatives remain distinguishable.
9. **Valhalla lane arrows:** Czech multi-lane approach and dedicated left/right turn; straight-through past turn-only lanes; unranked arrows show without fake “Use … lane(s)”; active recommendation shows localized EN/CZ copy; passed/reroute clears the strip; Apple `MKRoute.Step` shows no lane strip. Repeat outside Czechia and in reverse.
10. **NextLimitTile:** compare the compact **56 dp** upcoming tile / **36 dp** sign against the unchanged **66 dp** current sign at the same scale for `50→90 in 500 m`, `90→50`, `130`, and US rectangular mph; check large text, light/dark, VoiceOver and no clipping/overlap with puck or trip panel.
11. **Oběhy ~30 s refresh:** observe three or more real request timestamps on a stationary visible cell; confirm positions do not turn stale merely because the cell was revalidated; movement, graceful failure and stale rows never shown as live.
12. **Waze blocked status:** confirm no partner feed is configured and no polling interval was shortened; map/cruise/guidance report contexts remain on their existing safe windows.
13. Apple Maps **and** MapLibre, light/dark, standard/satellite where supported, large Dynamic Type, safe areas, VoiceOver and iPad/landscape if supported.
14. Capture actual render-frame/dropped-frame and request counts for the dense transit, Search/Browse, route and guidance surfaces.
15. **D alternatives:** open from a moving car, verify the remaining blue line plus gray alternatives and signed minutes; preview then confirm; move onto another branch before confirming and confirm the stale answer is rejected; check Back, failure and no-candidate states.
16. **D itinerary:** add two intermediate stops, verify named numbered pins and fit; move/remove in the draft, apply and cancel; simulate a slow answer after movement; verify the accepted route, voice and final destination are unchanged until success.
17. **E upcoming steps:** tap the primary banner to expand/collapse, scroll the list, pass a maneuver and reroute; check lanes/alerts stay legible, EN/CZ strings, VoiceOver and Reduce Motion; verify an unknown roundabout exit shows a neutral icon. Check the collapsed trip card icon optical centre against time/distance and ETA at iPhone 14 width, safe areas, light/dark and large Dynamic Type.

## Historical context

The previous field-QA cycle ended at `997ab7c`; its detailed Stage A–H ledger and recorded provider evidence were superseded by this follow-up cycle but are retained in Git history. The earlier cycle established the HUD priority, route geometry, GPS honesty, MHD source policy, alternatives, Photo 6 clearances and the device-only Fast IPA workflow. The current cycle above is the only one that should be used for the final SHA.

## No-claim boundary

Locally verified means the Gradle JVM suite, Kotlin iOS simulator compile, Swift syntax, Bash/YAML/diff checks and recorded HTTP/OpenAPI/route probes listed here. Xcode Release/MapKit runtime, CI artifact contents, install/SideStore, physical frame timing, screenshots and every manual iPhone scenario remain unverified until the push and device run.
