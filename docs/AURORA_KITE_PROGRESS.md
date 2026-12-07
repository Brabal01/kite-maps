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
| pending | final Fast IPA for the second batch | new Fast run | collect artifact link + SHA-256 |
| pending | physical iPhone checks | manual checklist | run checklist |
