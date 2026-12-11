# Alignment cycle — Stage D: local release verification (no push)

Headline: `4de92c7` (Stage C) verified locally; this doc is the only change.
Nothing pushed, no CI dispatched, no IPA built in this checkpoint.

## Checks run on this Windows host (exact results)

| Check | Command (from `android/` unless noted) | Result |
|---|---|---|
| Full core JVM (clean rerun) | `.\gradlew.bat --no-daemon -PcoreOnly :core:jvmTest --rerun-tasks` | **BUILD SUCCESSFUL — 732 tests, 0 failures, 0 errors, 0 skipped** (XML totals counted) |
| iOS device Kotlin compile | `.\gradlew.bat --no-daemon -PnoAndroid :shared:compileKotlinIosArm64 :core:compileKotlinIosArm64 :shared:compileKotlinIosSimulatorArm64` | **BUILD SUCCESSFUL** (iosArm64 device + simulator) |
| Swift syntax (5 files, unchanged this cycle) | `swiftc -parse App/Sources/*.swift` | **exit 0 ×5** (syntax only) |
| Workflow YAML | PyYAML parse of `.github/workflows/fast-ipa.yml` | OK — job `fast-ipa`, timeout 360 min |
| Workflow shell | Git Bash `bash -n .github/ios/shared-app.sh` | exit 0 |
| Diff hygiene | `git diff --check` | clean |

Cycle diff vs baseline `1a3de7f`: no Swift or `.github` changes; 4 code commits
(`7eaf49c`, `9ac0447`, `4027202`, `4de92c7`) + stage docs.

## Integrated seam review (code-level, this checkpoint)

- **Retained-plan Start:** `startNavigation()` still never clears
  `directions` (only `endNavigation()` does); `KiteScreen` gives `nav`
  priority over the retained plan; both renderers gate guidance on
  `nav.itinerary != null` (Stage B), never on the retained plan. Planned
  paint and guidance consume the same prefetch evidence across Start.
- **Valhalla continuity/waypoint:** `parseTrip` seam rule is the 2 m
  tolerance (Stage A correction) with kilometrage from the joined line;
  a disconnected seam or invalid `begin_shape_index` rejects to the
  existing fallbacks (prior route retained by Navigator, Apple steps with
  visible reason, or next provider in `Directions.routes`). Waypoint
  order/franchise checks in `AppleValhallaGuide` unchanged and covered by
  the 732 green tests.
- **Panorama/follow:** `StreetViewScreen` writes no camera/follow state
  (grep: no `following`/`moveCamera` references); it is a self-contained
  overlay — opening/closing it cannot move the map camera or follow
  ownership, and guidance continues underneath. Back button 44dp, bottom
  CTA now 44dp (Stage C).
- **Active Layers copy:** Layers FAB sits in the following-only right rail;
  `LayersSheet` itself renders over live guidance when opened
  (`KiteScreen`), and its Map Diagnostics copy recomputes the renderers'
  actual gated selection at the current camera. Caveat: while manually
  panned (`following=false`) the rail stands down by design — re-centre
  restores it (and with it Layers).

## Exact device checklist (iPhone, Fast build from the pushed SHA)

1. Install the Fast IPA built from the final pushed SHA; confirm build
   number shown in Diagnostics matches.
2. **Stage A:** hairpin, roundabout and dual-carriageway drives in 2D and
   tilted 3D on Apple + MapLibre; biased urban GPS — arrow stays on the
   outgoing leg, no progress-seam jump; preview → Start line unchanged.
   Valhalla via trip: line follows the joins, banner distances match the
   line. Tunnel/long-gap exit: re-acquisition lands on the correct leg.
3. **Stage B:** plan a ≥9 km route — traffic lights visible at fit zoom.
   Start while standing on a slow network — near-window lights appear
   without moving. Highway FAR/WIDER framing — signals stay visible.
   Reroute — shown set swaps to the new route only. Open the itinerary
   editor — signals hide; close it — they return.
4. **Captures:** one forward and one reverse traffic-light approach, one
   STOP, one level crossing (Olomouc + one international case), each with
   the copied Map Diagnostics attached (Layers sheet during guidance;
   Settings when idle). Confirm `shown=` > 0 matches what is on screen
   and no opposite/side-road icons appear.
5. **Stage C:** screenshots at iPhone 14 width and maximum Dynamic Type —
   collapsed trip card centres, banner action vs distance, lane strip at
   6–8 lanes with advice, Waze toast vs controls, puck vs header stack
   with the sheet expanded, mode tiles while loading, sheet peek at large
   type (Go button fully visible), VoiceOver order through the trip card.
6. **Panorama:** open Street View from a place (browse and, if offered,
   during guidance); close with Back — camera/follow unchanged, no jump.
7. **Retained plan:** Start a drive, end it — planning state clears
   cleanly and a fresh plan works; resume-trip flow still restores.

## Still unverified (native gaps, unchanged by this checkpoint)

- Xcode Release build and MapKit runtime rendering (MKPolylineRenderer
  pixels, Swift signal-annotation collision at `.defaultHigh`, 2D/3D
  visual width) — host has no Xcode; Swift was parse-checked only.
- Live Overpass capture on device (this host ran fixtures/fakes only).
- Fast IPA artifact itself (built only by CI after an approved push).
- Android build (branch targets iOS; not run).
- Any rendered-frame claim: all layout evidence here is measured math in
  core + compile checks, exactly as the stage docs state.
