# Muse Stage A — readable transit map at city and street zoom

Checkpoint on `feature/aurora-ios`, baseline `ce311c4` (Stage F docs). Stage A only:
no Stage B/C/D/E work, no push, no IPA. Local commit is recorded in the handoff
message for this checkpoint; this file is committed with the code.

## What was wrong (traced before changing anything)

`Transit.kt`, `TransitLayers.kt`, `KiteMap.kt`, `AppleMapContract.kt` and
`AppleMapHost.swift` each carried their own transit styling:

- Apple background lines: fixed base width 2.2, alpha 0.86, no casing; MapLibre:
  constant 3.2 core **plus** a 5.5 casing. Same network, two different weights.
- Line names: Apple from zoom 13 (cap 40, first-part vertex midpoint, one name per
  line, duplicate names suppressed); MapLibre from zoom 13 (cap 80, first part only).
  At city overview both showed an unlabelled network.
- No stations at all below zoom 12.5, and no small-dot stage: glyphs appeared
  abruptly at neighbourhood zoom.
- Stop labels went to the first N stops in provider/nearest order; interchange and
  endpoint stops had no priority when dense.
- A shared corridor (one provider polyline, several routes) kept only the primary
  route id in its overlay key and only the first name as a label; other real
  services on that stroke were invisible.
- Missing provider colours fell back per vehicle kind (coach = city bus blue), and
  dark provider paint (e.g. a dark-red tram colour) was used verbatim on a dark
  basemap where it can vanish. MapLibre's casing masked this; Apple had none.

## The one policy (`TransitLayers` + `TransitStyle`, both engines consume it)

- **Widths:** per-mode thin reference bases (metro 2.6 → coach/ferry 1.8) scaled by
  the shared `RouteLineScale` curve in both engines — MapLibre via a zoom expression
  (`wb` feature property), MapKit via its existing renderer-width update. Zoom never
  rebuilds geometry or overlays; prominence still grows street-ward (0.55×→1.18×).
- **Labels:** `lineLabelPlan` — trunk (metro/tram/train) labels from zoom 11 capped
  at 24, all lines from zoom 13 capped at 48 total; trunks past the city cap label
  at street zoom as tier 2. Anchors are by arc length on the longest part. A shared
  corridor labels each real name (max 3, spread along the part) and its overlay key
  carries every route id (`T1+B1`, …); single-service keys are unchanged.
- **City station dots:** from zoom 11 to 12.5, interchange/endpoint stops that truly
  sit on a drawn line appear as small dots in their line's colour (cap 24). Evidence
  is route-details ownership first (pinId → line keys recorded at fetch), then shape
  proximity ≤60 m; endpoints measure to a line's overall first/last drawn points
  only. Dots are built only from held provider stops — nothing invented, gaps never
  joined (existing part splitting untouched). Tapping a dot opens the same stop
  board as a glyph (MapLibre query + Apple pin tap).
- **Street zoom:** existing type glyphs; labels now follow `rankStops`
  (interchange → endpoint → on-line → modes → nearest → pinId) in both stop
  selectors, so dense views keep the important stations labelled.
- **Colour:** real provider colour kept exactly when legible; otherwise lifted/
  darkened toward the theme ground only until contrast ≥2.2 (hue preserved).
  Missing colour → deterministic per-mode fallback (coach ≠ bus), re-picked per
  theme via a new `colorIsFallback` flag set by the parser.
- **Parity:** background network is one stroke, no casing, in both engines (casing
  remains reserved for accepted rides/routes). Line tap: MapLibre reports the tapped
  stroke's real names + modes; Apple line labels keep a callout with the same.
- **Selections preserved:** Lines opt-in/mode chips, independent Stops and Live
  switches, coach coverage, and native Apple transit POIs (`hideAppleTransitPoi`
  stays false) are untouched. Owned-stop *display* gates (13.0) are unchanged;
  only the identity *fetch* now also runs in the city-dot band (and only there
  when standalone Stops is on), reusing the existing bounded route cache/backoff.

## Verification actually run on this Windows host

- `.\gradlew.bat --no-daemon -PcoreOnly :core:jvmTest --tests "app.kite.core.AuroraStageATransitMapTests"`
  (from `android/`): **BUILD SUCCESSFUL**, 8 new tests pass.
- `.\gradlew.bat --no-daemon -PcoreOnly :core:jvmTest` (full suite):
  **60 suites, 647 tests, 0 failures, 0 errors, 0 skipped** (baseline 639/59).
- `.\gradlew.bat --no-daemon -PnoAndroid :shared:compileKotlinIosSimulatorArm64 :shared:compileKotlinIosArm64`:
  **BUILD SUCCESSFUL** (both Kotlin iOS targets compile; warnings pre-existing).
- `swiftc -parse App/Sources/AppleMapHost.swift`: **exit 0** (syntax only; no
  MapKit type-check/runtime on this host).
- `git diff --check`: clean (LF/CRLF notices only).
- Live provider counts (2026-12-10, Transitous experimental routes, city boxes):
  Olomouc z11: 1,014 polylines (TRAM 69, BUS 968, COACH 404 route rows);
  Vienna z11: 5,136 polylines (TRAM 1,238, SUBWAY 141, BUS 2,675 rows). One
  Olomouc tram `route-details` returned 11 stops — the owned-stop source the dots
  rank from. Counts only; no personal routing data involved.
- Captured-payload evidence in tests: Olomouc tram 6 + bus 364 — at z11 exactly
  one label (`6`, tier 1), at z14.5 two (`6`, `364`); bus alone labels only from
  z13; Vienna S7 labels at z11. Width evidence: `lineWidthAt` equals
  `RouteLineScale.width(base, zoom)` for both engines (z11 < z16).

## Pending physical iPhone 14 (no device result claimed)

1. Install a build of this exact commit; check Olomouc and Vienna (or another
   foreign city) at city (z10–12) and street (z15+) zoom, tram+bus together and
   separately, Apple Maps **and** MapLibre, light and dark: thin network, trunk
   numbers at city zoom, dots on interchange/termini, glyphs + labels at street.
2. Pan/rapid pinch across band boundaries (11 / 12.5 / 13 / 14.5): no flicker,
   no stale city, no overlay rebuild churn; watch `KiteApple transitLines=…`
   debug counts (new) and MapLibre render passes.
3. Tap a shared-corridor line/label and a city dot; confirm names/modes and the
   stop board. Confirm coach-only and Stops-only selections behave as before.
4. Frame time with dense Vienna transit at z11–13 in both renderers.

## Source limits

Design principles only from the referenced Publit/Apple pages (AGPL-3.0 upstream):
no Publit source or assets were copied; all code here is Aurora's own. No new
network endpoints: dots use the existing experimental routes + route-details
identity already in the app. Xcode Release/MapKit runtime rendering, CI and the
IPA remain for the final stage; nothing here is device-verified yet.
