# Stage D — transit hierarchy + app-wide sheets/panels audit (field QA pass)

Baseline `c6a9f95` (Stage C correction) on `feature/aurora-ios`. Stage D only
from `docs/AURORA_MUSE_MCP_FIELD_QA_AND_UI.md`. No push. Screenshots pending —
no device observation claimed anywhere below.

## Reviewed inventory (entry path → surface → verdict)

| Surface | Entry | Drag / resize | Close / Back | Verdict |
|---|---|---|---|---|
| `BottomSheet` (Browse results/home, Directions planning) | search focus, place tap, route plan | Real: header drag + nested-scroll handoff (list scrolls first, panel follows at its top), tap cycles detents up, VoiceOver Expand/Collapse actions | Place sheet has X (`closePlace`); planning opens via Back arrow → `closeDirections` | Sound. Grabber pill centred consistently. **Fixed:** detent animation now snaps under Reduce Motion (`reduceMotionEnabled()`) |
| Guidance trip panel (`Navigation.kt`) | Start / preview | Real: grabber strip + content row drag, tap toggles, a11y Expand/Collapse | Back press: expanded→collapse, then confirm-end sheet (never silently ends nav); `End trip` is explicit two-step | Sound, unchanged |
| Transit line detail panel (`Directions.kt` line sheet) | line tap | Real: 30dp grabber Box draggable + tap collapse/expand, a11y actions | Back → `closeTransitLine` | Sound, unchanged |
| Layers (`Pages.kt` ModalBottomSheet) | Layers FAB / menu | Swipe-dismissable, **no visible grabber** (`dragHandle=null`) | X (`CircleIconButton(Close)`, 44dp) → `showLayers=false`; settings apply immediately, nothing discarded | **Fixed:** shared `AuroraSheetGrabber` drag handle |
| Waze kind list sheet (`Navigation.kt` ModalBottomSheet) | guidance alerts list | Same hidden-grabber defect | X → `picked=null` (guidance keeps running — verified: only local state) | **Fixed:** shared grabber |
| Parking list sheet (`Directions.kt` ModalBottomSheet) | arrival rows | Same hidden-grabber defect | X → `showParks=false` (draft/route untouched) | **Fixed:** shared grabber |
| `TripSheet` (Steps, Along-route search) | guidance expanded panel | Full-screen dialog (not a sheet — no drag implied) | “Done”/“Close” text button top-right | **Fixed:** button was ~36dp tall → now 44dp min tap target, centred |
| `PickerPage` (endpoint/stop pickers) | route editor | Full-screen dialog | “Cancel” top-start, 44dp after fix (was ~36dp) | **Fixed:** 44dp target; cancel discards only picker-local query, draft origin/destination/stops preserved (verified in handlers) |
| `PhotoViewer`, `LiveCamFullScreen` | place photos, live cam | Pager / pinch (no sheet affordance) | X close; was 40dp on LiveCam → **fixed to 44dp**; PhotoViewer already 44dp | Fixed (LiveCam) |
| Settings (`Pages.kt`) | dock Settings tab | Scroll page (tab root — no sheet semantics) | Section Back → parent; root Back → Map; dock stays normal | Sound, unchanged |
| Saved tab / Search tab roots | dock | Normal tab content | Back in search → clear focus/sheet, not nav end | Sound, unchanged |
| Place detail, departure boards | pin tap | Inside `BottomSheet` detents | X → `closePlace` (selection only) | Sound, unchanged |
| Route editor & results, itinerary, alternatives | Directions sheet | Inside `BottomSheet`; itinerary/alternatives cards only **replace** trip-panel content, with own Back/Cancel (`dismissAlternativeRoutes`, `cancelItinerary` keep draft + active route) | Back → `closeDirections` leaves any active Navigator untouched | Sound, unchanged (verified in `AppModel` handlers) |
| Maneuver preview | guidance tap/swipe | Preview arrows + gesture on map; panel preview is not a sheet | “Follow” restores guidance; never ends trip | Sound, unchanged |
| Cruise (`CruiseView`) | cruise mode | Fixed HUD card (no grabber implied) | Back → `endCruise(closed=true)` explicit | Sound, unchanged |
| Alerts/dialogs (rename, date/time) | settings, transit time | Platform dialogs | Cancel/Done standard | Sound, unchanged |

State-safety rule verified throughout: closing a temporary surface never calls
`endNavigation()` (only ArrivedCard’s explicit end and the two-step
confirm-end do), never clears route-editor drafts, and never discards
itinerary edits (Apply/Cancel are explicit).

## Transit hierarchy (dense corridors)

`lineLabelPlan` already tiers trunks (city zoom) vs subordinate modes (street
zoom, calmer widths/alpha). Remaining defect: ten lines on one corridor each
anchored at the same arc-length fraction, stacking labelled badges on one
spot. Labels of **different** lines now keep ≥48px screen separation
(`labelSeparationMeters`, ~600m at z13 / ~75m at z16): importance order places
trunks first; later lines stagger along their own part to the first clear
fraction and stay unlabelled if none clears. Same-line multi-name spreads are
unchanged. Benchmarks in `AuroraStageDTransitHierarchyTests`: 10 parallel
tram lines 15m apart go from 10 stacked labels to a small separated set;
300m-separated lines keep all labels; width hierarchy metro > tram > bus >
coach holds at every zoom. Both engines consume the same plan (Apple contract
+ MapLibre), so counts match by construction; visual legibility itself is
device-pending.

## Verification

- `:core:jvmTest`: **717 tests, 0 failures** (4 new hierarchy tests; cap-test
  fixture spaced so it still exercises the caps).
- `:shared` + `:core` iOS arm64 Kotlin compile: successful. No Swift change.
- Physical screenshots/VoiceOver/Dynamic Type passes: **pending** (no device
  on this host); grabber positions, 44dp targets and Reduce Motion wiring are
  code-verified only.
