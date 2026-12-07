# Aurora Kite — working state

| State | File / change | Evidence | Next |
|---|---|---|---|
| done | `Geo.revision` / `MapPolylineItem.revision` / `AppleMapHost.updatePolylines` | `MapRevisionTests`, iOS compile | device visual |
| done | Apple gesture ownership + idle debounce | Kotlin iOS compile; source review | pan/pinch on iPhone |
| done | GPS pending plan identity + manual start + hardware error | common/iOS compile | cold start on iPhone |
| done | Apple radars and viewport Waze from shared stores | compile; Overpass live sample outside app | city radar on iPhone |
| done | swipe instruction preview + junction highlight | common/iOS compile | ten swipes on iPhone |
| done | two-finger measurement (Apple native, MapLibre observer) + sequential menu | compile | both renderers on iPhone |
| done | Valhalla provider, lanes, roundabout count, source label | core tests; live `/route` smoke 3.9.3 | real junction on iPhone |
| done | Android APK trigger filtered for iOS branches | Actions run 47782523226 skipped | keep |
| done | solid Apple route, style signature, native puck, viewport feeds | `d232b42`, common/iOS compile | device visual |
| done | fully collapsed navigation sheet + measured header/panel camera padding | common/iOS compile | drag/video on iPhone |
| done | preview anchor geometry and stale-fit generation | common/iOS compile | swipes on iPhone |
| done | walking/cycling NavZoom profile | `NavZoomTests` | 230/150/70/25 m on iPhone |
| done | explicit alternatives with 15 s band, shortest-duration ordering and no auto-take | `FasterRoutesTests` (10) | drive + walk card |
| done | audit fixes: `lineAlpha`, cos pitch, public `mapRectThatFits`, signed sheet drag, `panPreview` padding, stale preview clear | 200 core tests, 0 failures; common/iOS compile | device visual |
| done | GPS outlier filter | `GpsFilterTests` | stop/go and parallel street |
| done | Apple Places / Google Places preference and native POI detail | `ApplePlaceTests`; iOS Kotlin compile; Google map layer correctly unavailable | tap native POI + restart on iPhone |
| done | GPS staged regression suite (cold start, stale fix, recenter intent, MapKit follow math) | `AuroraGpsStageATests` (11), 220 core tests, 0 failures | physical iPhone |
| done | Apple camera distance uses the 30° vertical aperture + aspect; pitch-exact padded target | deterministic camera tests; common/iOS compile | 3D follow on iPhone |
| done | cold-start cached fix published once; out-of-order cache guard | `LocationIntake` tests; `GpsFilterTests` | cold start on iPhone |
| done | explicit recenter intent; real map + Compose layout readiness; manual gesture cancels | `RecenterIntent` tests; iOS compile | pan → one tap |
| done | native Apple `setVisibleMapRect` preview/route fit, padding once, flat preview | common/iOS compile; Swift parse | swipe/fit on iPhone |
| done | local maneuver projection in self-crossing/parallel geometry | `PreviewGeometryTests` | echo/parallel junction |
| done | Apple route traffic lights from `routeSignals`, stable ids/revision, three-light icon | `SignalTests`; iOS compile | covered city junction |
| done | minimal home sheet, brand header removed from map/plan/nav, sheet safe-area content height | common/iOS compile | iPhone 14 layout |
| done | full transit line via provider `tripId` + ordered stops + realtime/scheduled split | `TransitDetailTests`; common/iOS compile | live Olomouc line |
| pending | final Fast IPA for this batch | workflow dispatched on docs commit | verify artifact on final SHA |
| pending | physical iPhone checks | manual checklist in `AURORA_KITE_NAV_REPORT.md` | run checklist |

## Current batch A–F (2026-12-08)

Baseline `2b2202cb64a7cc57b080985926332c69be9d6555`. Commits: `712c6aa` (A), `1651c63` (B), `ea17383` (C), `e4429bd` (D), `ee64dfc` (E), `04eec03` (D boarding-wait fix), plus the F/report commit in this push.

| Stage | State | Code / tests | Live data or native runtime |
|---|---|---|---|
| A — signals and crossings | done | `SignalTests` 15/15; stable IDs, viewport-before-limit, differential Swift annotations | real Bern Overpass sample: 5 provider objects → 5 parsed → 5 viewport → 5 Apple snapshot items; MapKit pixels pending |
| B — preview heading | done | `PreviewGeometryTests` 11/11; provider/tangent bearing, roundabout entry, shortest rotation | MapKit animation pending on iPhone |
| C — transit colours/geometry | done | `TransitDetailTests` 12/12; real GTFS colours, contrast, `routeType`/trolleybus, straight fallback omitted, 4.2/2.8 pt | provider fixtures; live Olomouc line/zoom/theme pending |
| D — specific transit trip | done | phase identity/transitions in core tests; walk router, wait/ride/alight, manual boarding/alighting | real GPS flow, background and iPhone UI pending |
| E — draggable detail/rail | done | iOS Kotlin compile; nested scroll and measured rectangles | iPhone 14 panel/rail overlap and gestures pending |
| F — Apple Places | done in code | `ApplePlaceTests` 2/2; `selectableMapFeatures`, `MKMapItemRequest`, stale-token cancellation, Apple share link | native POI tap/detail pending on iPhone; Google map layer unavailable in this build |

**Verified locally:** 252 core tests, 0 failures; `:shared:compileKotlinIosSimulatorArm64` passed; `git diff --check` clean. **Not verified:** Swift/MapKit runtime, Xcode build and physical iPhone; **Google Places on Apple** remains a saved preference only, because no authorised marker layer/SDK or Cloud map-layer authorization is linked. The official GMSMarker UI is not an MKMapView marker source and EEA conditions cannot be claimed without the account/SDK.

### iPhone 14 checklist (A–F)

1. **A** — in a covered city junction, confirm a traffic light and a level crossing at the same viewport, with and without a route; tap each for its type/source. Switch renderers.
2. **B** — start navigation, swipe the banner through south/west approaches and a roundabout, then back to navigation; the arrival direction is up, entry/exit stay above the panel, no double inset.
3. **C** — open a real transit line with operator colours; check line/route chips and thin Apple ride/walk lines; no long straight connector; switch theme and zoom.
4. **D** — start a specific trip from the itinerary and from a departure board; walk → wait → ride → alight → walk; verify trip identity, manual boarding/alighting, background return, change of route.
5. **E** — open line detail: drag collapsed/mid/expanded, scroll at top, close/collapse/start separately; on the home map check Favorites/modes/tab bar do not overlap My location.
6. **F** — Apple Places default: tap native POIs, rapid retap, detail fields, Navigate/Save/Share, custom signals/pins intact. Google Places must show the unavailable-layer explanation, keep Apple POIs visible and Google search unchanged.
