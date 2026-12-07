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
| done | Apple Places / Google Places preference | compile; Google map layer correctly unavailable | restart + renderer switch |
| blocked | final Fast IPA for this batch | runs 47849669647 and 47853728014 queued 15 min, no runner assigned | retry Fast when `xcode-27` capacity returns |
| pending | physical iPhone checks | manual checklist in `AURORA_KITE_NAV_REPORT.md` | run checklist |
