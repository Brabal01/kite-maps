# Alignment cycle — Stage C: app-wide UI/UX alignment

Scope: Stage C only (UI/UX), on top of Stage B (`4027202`). No push, no IPA.
No new function: diagnostics (Stage B) already covers the copyable-report gap,
so no new action was added. State, accessibility semantics and localization
strings are preserved (no copy changes except none); map/camera ownership is
untouched (anchor changes only reserve measured space that already exists).

Measured-layout assertions live in core (`AuroraStageCLayoutTests`) at the
same seams the UI consumes: `NavHudLayout.anchor` header reserve,
`TripPanelLayout.arrivalMaxWidthDp`, `NavHudLayout.controlsLiftDp`,
`LaneHudLayout.laneWidthDp/stripWidthDp`.

## Changed

**Lower navigation card (priority)**
- Trip card: arrival column capped by `arrivalMaxWidthDp(container)` (42% of
  the measured text width, ≥56dp floor) so it can no longer squeeze the
  duration column out at 320dp; arrival texts ellipsize instead of clipping.
- `controlsLift` now uses the Waze-info card's **measured** height
  (`model.wazeInfoCardHeightDp`, written by its `onSizeChanged`) instead of a
  fixed +92dp that left controls covered at larger text scales.
- Puck anchor: `NavHudLayout.anchor` takes the measured header height
  (`model.navHeaderHeightDp`, written same-frame as the panel inset); the
  puck's whole box stays clear of the instruction/alert stack when it fits,
  panel-safe fallback when physically impossible. Compose puck (`carY`) and
  `NavGlide` camera pass the same header value.
- Transit journey overlay now writes `glide.bottomInsetDp` from its own
  measured bar (same writer discipline as `NavigationOverlay`) instead of
  leaving the stale drive-sheet inset on walk legs.
- Instruction banner: action line wraps to 2 lines; distance glyphs use
  `SpeedHudLayout.textScale` (the `NextLimitTile` pattern) so they cannot
  squeeze the instruction out at large type; compact highway pill grows
  (`heightIn(min=50)`, 2-line headline).
- Lane strip: per-lane width derived from the available budget
  (`LaneHudLayout`, 72% reserved when advice text shares the bar) — the tier
  width is now a maximum, so 6–8 lane strips fit 320dp with advice intact.
- Speed/camera tiles: `SpeedHudLayout.textScale` applied to the current
  limit sign, camera-card sign, average-check sign and the speed readout —
  three-digit limits no longer clip inside fixed containers; camera card
  grows (`heightIn(min=62)`).
- 44dp targets: status pills grow with text (`heightIn(min=38)`), traffic
  line / also-ahead / Waze kind chips to 44dp minima, NavPlaceCard add-stop
  and close, itinerary move/remove trio (34→44dp), transit re-centre,
  trip-sheet Faster/End-trip buttons grow with 2-line labels, `TripAction`
  labels wrap/ellipsize instead of clipping mid-word.

**Centering mode/filter controls**
- `ModeTile`s share the tallest height (`IntrinsicSize.Max` row +
  `fillMaxHeight` tiles) — loading vs loaded tiles no longer misalign.
- Home transport pills scroll at <360dp (pattern of `TransitModeChipRow`)
  instead of truncating "Drive/Cycle/Transit" at 320dp.
- `Segmented`: segments are a full 48dp tall inside the container padding
  (was 42dp); >3 options scroll at 88dp minimum instead of truncating labels
  (full labels remain in semantics).
- Layers transit toggle cards stack icon/switch at <104dp card width instead
  of overlapping (SpaceBetween going negative); place-detail tabs 44dp;
  transit line-detail chips and the depart-time chip get 44dp-class padding.

**Safe-area / puck / alert collisions**
- Status/GPS/rerouting pills grow with text instead of fixed 38dp clipping.
- Avoid-road card now owns its corner: the Locate button stands down while
  the avoid prompt/busy state is up (was drawn over the Avoid button).

**Shared modal/header behavior**
- All three custom sheets now draw the one `AuroraSheetGrabber()` component
  (identical pill, single source) instead of three inline copies.
- `BottomSheet` PEEK detent clamps to the measured header height, so large
  Dynamic Type can no longer clip the header's last row (Go button) at peek
  on directions/place sheets.
- `TripSheet`/`PickerPage` headers grow (`heightIn(min=56)`) with the title
  reserved clear of the side button and ellipsized. Dismiss sides stay
  iOS-conventional (Cancel left in pickers, Done right in TripSheet) —
  heights and title behavior are now consistent; positions deliberately not
  mirrored.
- Transit line-detail header title ellipsizes instead of squeezing/wrapping
  against its three 44dp actions.

**Truncation at compact/large type**
- Endpoint rows grow (`heightIn(min=52)`, matching the slim card).
- Transit journey title wraps to 3 lines with the line chip; metric label
  capped at 110dp with ellipsis.
- Transit step stop names and `IconRow` name/address wrap to 2 lines
  (scrollable bodies; `PlacePicker` pattern).
- `LineChip` grows (`heightIn(min=22)` + vertical padding) with ellipsis.
- Place header Save pill matches Navigate's vertical padding (equal heights)
  with ellipsized label. Street View bottom CTA 42→44dp.

## Checked, already correct (unchanged)

Collapsed trip-card heights/optical centres (measured `TripPanelLayout`
already wired); single-writer `bottomInsetDp` discipline in
`NavigationOverlay`; alert-stack yielding on short screens; upcoming-steps
panel caps; `TransitModeChipRow`/`QuickCategoryChipRow`/`FilterChipLabel`
scrolling 44dp chips; `CircleIconButton` 44dp everywhere it's used;
`MapFab` 48dp; Settings rows at the 48dp contract; Layers tiles; Welcome
(scroll + pinned CTA); PlacePicker 2-line rows; `NextLimitTile` compaction
pattern (now reused); Place sheet grabber+close; Results sheet; endpoint
picker card; settings back buttons; `Segmented` semantics (full labels);
dead code `TripBar`/`PickedRoute`/`ModeButton`/`AircraftChip` (no callers —
left alone per audit).

Known remaining edge (accepted, documented): trip-card geometry caps its
scale factor at 3.2 while system text can exceed it on extreme accessibility
settings; the Swift `.defaultHigh` signal-annotation collision question from
Stage B is device-only. Neither is reachable at stock Dynamic Type ranges.

## Evidence

- `.\gradlew.bat --no-daemon -PcoreOnly :core:jvmTest` — **732 tests, 0 failures**
  (728 + 4 new `AuroraStageCLayoutTests`).
- `.\gradlew.bat --no-daemon -PnoAndroid :shared:compileKotlinIosSimulatorArm64`
  — **BUILD SUCCESSFUL**.

## Still to verify on iPhone (not claimed)

- Visual pass at iPhone 14 width and max Dynamic Type: collapsed card
  (icon/time/ETA optical centres), banner (action vs distance), lane strip
  at 6–8 lanes with advice, Waze-info toast over controls, puck vs header
  stack with the sheet expanded, mode tiles while loading, compact 320dp
  or rotated widths for pills/segmented/toggle cards, peek clipping on
  directions/place sheets at large type, VoiceOver order on the trip card.
- Screenshots per surface (onboarding, browse/search, place/departures,
  Layers, Settings, Saved, directions, filters, HUD, alternatives,
  itinerary, transit guidance, Cruise, modals, Street View) — layout math
  is asserted here; rendered pixels are not.
