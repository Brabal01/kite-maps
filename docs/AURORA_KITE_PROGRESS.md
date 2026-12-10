# Aurora Kite iOS — final working state (Stages A–E)

Branch: `feature/aurora-ios`
Current code HEAD: **`7ef210c`** (`Stage E final correction: neutral unknown roundabouts and localized upcoming steps`)
Remote baseline: **`8141dfe`**; this branch is **10 commits ahead** and un-pushed.
Stage F verifies this local tree only; it does **not** push, dispatch CI or claim a physical-device result.

This file separates **implemented**, **verified locally or against a recorded provider probe**, **verified by Xcode CI (pending push)**, and **pending on a physical iPhone 14**. No device result is claimed without a device run.

## Current follow-up cycle

| Stage | Commit | Verified outcome |
|---|---|---|
| **A** | `0ba8cd7` | Transit lines on Apple, independent vehicle modes and stop coverage. |
| **B** | `fad1630`, `d16e041` | Apple automatic driving routes, measured Brno flow and per-observation expiry. |
| **C** | `292fa0c` | Mapped Apple lane enrichment and signal fast path. |
| **C.1** | `959de7a`, `e5536fd` | Ordered Apple steps, localized guidance and redacted diagnostics. |
| **D** | `a0f7c8e`, `3ce3cf4` | Alternatives preview/confirm, editable itinerary and current-fix adoption guards. |
| **E** | `30c756b`, `7ef210c` | Expandable upcoming steps, Reduce Motion, localized strings and collapsed-card alignment. |

All ten code commits are local on `feature/aurora-ios`. A separate Stage F metadata commit records the truthful workflow labels and this status document.

## Verified locally on this Windows host

| Check | Result |
|---|---|
| `.\gradlew.bat --no-daemon -PcoreOnly :core:jvmTest --rerun-tasks` | **59 suites, 639 tests, 0 failures, 0 errors, 0 skipped** |
| `.\gradlew.bat --no-daemon -PnoAndroid :shared:compileKotlinIosSimulatorArm64 :shared:compileKotlinIosArm64` | **BUILD SUCCESSFUL** |
| `swiftc -parse` on all five `App/Sources/*.swift` files | **exit 0** (syntax only) |
| `bash -n .github/ios/shared-app.sh` | **OK** |
| `.github/workflows/fast-ipa.yml` YAML parse | **OK** |
| `git diff --check` | **clean** (only Git LF/CRLF notices) |
| Xcode Release / MapKit runtime | not available on this Windows host |
| Android SDK build | not run; this branch targets iOS |

### Recorded provider probes

- **Oběhy:** one aligned Brno cell (`16.5,49,16.75,49.25`) returned HTTP 200 from `/api/v1/vehicles`; headers were `cache-control: no-cache`, `cdn-cache-control: max-age=5`, with no `Retry-After`. The public OpenAPI documents only a 200 response for `/vehicles`; no rate-limit or cache contract is documented. The app’s stationary-cell path is 15 s check / 25 s revalidation, producing about 30 s between real refreshes.
- **Valhalla:** public FOSSGIS `/route` with top-level `turn_lanes: true` returned real lane arrays for Prague (7 maneuvers, 4 with lanes), Munich (11/4) and Vienna (15/10). Fields were integer `directions` masks, optional `active`/`valid`; most unranked lanes omitted `valid`. This evidence is recorded, not a device render.
- **Waze:** the official Waze Data Feed is a Partner Hub polygon feed updated every 2 minutes. Kite has no partner credentials/feed URL, so the current live-map/WazeLive endpoints remain on their existing 90 s guided / 120 s same-area windows. Polling speed-up is **blocked**; the scheduler/coalescing/Retry-After/foreground/setting contract is covered by fixtures.
- Historical Oběhy Prague/Olomouc probe from the previous cycle remains in the earlier evidence below; it is not re-labelled as a current device result.

## Verified by Xcode CI — PENDING PUSH

No CI run has happened for `7ef210c` or the Stage F metadata commit. The one expected workflow is `.github/workflows/fast-ipa.yml`:

- runner **`macos-26-intel`**, **`timeout-minutes: 360`**;
- `.github/ios/shared-app.sh device` links only `:shared:linkReleaseFrameworkIosArm64` into a single-slice **`ios-arm64`** Release `KiteShared.xcframework`;
- core JVM tests, unsigned generic iOS arm64 Release, widget `.appex` embedding, ad-hoc deep strict signing, IPA integrity checks and upload of **`Aurora-Kite-iOS-Fast`**;
- no Android workflow, simulator build, Full Verification or merge.

The generated `DEVICE-TEST-BUILD.txt` no longer hardcodes an old test count or stage label. It records the run's actual SHA, branch, Xcode version, version/build number, checks and the physical-device PENDING state. The authoritative local suite for this checkpoint is 639 tests.

## Pending physical iPhone 14 checklist

1. Install the final `Aurora-Kite-iOS-Fast.ipa`; compare `DEVICE-TEST-BUILD.txt` SHA with the pushed commit and run ID.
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
