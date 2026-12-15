@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.kite.ui

import androidx.compose.animation.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DirectionsBike
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.*
import app.kite.core.*

/**
 * Aurora Home & Browse screen (References R01, R05, R10):
 * - Top Aurora atmospheric veil + Kite Maps brand header + Search capsule
 * - Right-edge floating map controls (layers, parking, 3D/2D/north-up, my location)
 * - Mode pills (Drive / Transit / Cycle / Walk) + map bottom dock; saved places and history live in Saved
 * - Results / Place Detail sheets over live map
 */
@Composable
fun BrowseOverlay(model: AppModel) {
    val dark = LocalDark.current
    val s = AppSettings
    val focused = model.searchFocused
    val focus = LocalFocusManager.current
    val hasSheet = model.selected != null || model.results.isNotEmpty()
    val idle = !hasSheet && !focused
    // Turning a transit layer back on is an explicit request for the filter strip.
    // Turning one off (including the strip's own X on Live vehicles) must not reopen
    // a strip the user just closed, so only off->on transitions open it.
    var filterWasLines by remember { mutableStateOf(false) }
    var filterWasVehicles by remember { mutableStateOf(false) }
    LaunchedEffect(s.transitLines, s.transitVehicles) {
        if (transitFilterShouldOpen(filterWasLines, filterWasVehicles, s.transitLines, s.transitVehicles)) {
            model.transitFilterOpen = true
        }
        // F3: turning the Vehicles layer off clears the inspected/followed vehicle.
        if (!s.transitVehicles) model.clearSelectedVehicle()
        filterWasLines = s.transitLines
        filterWasVehicles = s.transitVehicles
    }
    // B4: panning the exploration map hides secondary chrome (brand/category/transit strip);
    // SearchBar, attribution and the restore pill stay. Sheets/search always bring it back.
    var chromeHidden by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(model.browsePanTick) {
        if (model.browsePanTick > 0 && ChromePolicy.shouldAutoHide(hasSheet, focused, model.nav != null)) chromeHidden = true
    }
    LaunchedEffect(hasSheet, focused) { if (hasSheet || focused) chromeHidden = false }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val full = maxHeight
        val density = LocalDensity.current
        val statusTop = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
        LaunchedEffect(statusTop) { model.setStatusTopInset(statusTop.value) }
        val navBottom = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
        val wide = maxWidth > maxHeight && maxHeight < 560.dp
        val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)

        // Actual measured rectangles, not a detent guess: the sheet, the home stack (mode row +
        // favourites + tab bar) and the top chrome all report their real heights here. The rail is
        // then lifted above whichever obstruction actually intersects it.
        var sheetMeasuredDp by remember { mutableStateOf(0.dp) }
        var homeStackDp by remember { mutableStateOf(0.dp) }
        var topChromeDp by remember { mutableStateOf(0.dp) }
        val showBrand = !focused && !chromeHidden && full >= 680.dp && !wide && !hasSheet && density.fontScale <= 1.35f
        val tallSheet = hasSheet && sheetMeasuredDp >= full * 0.65f
        val bottomObstruction = when {
            hasSheet -> sheetMeasuredDp + 14.dp
            idle -> homeStackDp + 14.dp
            else -> navBottom + 84.dp
        }
        // The rail may not hide behind the top chrome or the bottom stack. When the real free
        // height cannot hold the full column, the extras move into one accessible menu.
        val freeRailDp = (full - statusTop - topChromeDp - bottomObstruction).coerceAtLeast(0.dp)
        val compactRail = freeRailDp < 252.dp

        // Static Aurora atmospheric glow across top ~20% (never intercepts map gestures).
        AuroraTopVeil(height = statusTop + 118.dp)

        // Right-edge map controls: layers, parking, 3D/2D/north-up, and my location.
        if (!tallSheet && !focused) {
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .windowInsetsPadding(sides)
                    .padding(horizontal = 14.dp)
            ) {
                Spacer(Modifier.weight(1f))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = bottomObstruction),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    if (idle) WazeMapChips(model)
                    Spacer(Modifier.weight(1f))
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (compactRail) {
                            if (!showBrand && freeRailDp >= 118.dp) MoreMapControls(model)
                        } else {
                            MapFab(Icons.Outlined.Layers) { model.showLayers = true }
                            if (s.parkingButton || s.parking != null) {
                                MapFab(Icons.Filled.LocalParking, tint = if (s.parking != null) Aurora.accent(dark) else null) {
                                    val p = s.parking
                                    if (p != null) model.select(p) else model.saveParking()
                                }
                            }
                            MapLookButton(model.browseLook, model.mapHeading, 48.dp) { model.cycleBrowseLook() }
                        }
                        // Highest priority: direct centring stays a 48 dp target in every layout.
                        LocateButton(model)
                    }
                }
            }
        } else if (tallSheet && !focused) {
            // A tall place/results sheet: keep the two essential map actions reachable above it
            // instead of hiding the whole rail. Secondary actions are already inside the sheet.
            Column(
                Modifier.fillMaxSize().statusBarsPadding().windowInsetsPadding(sides)
                    .padding(end = 14.dp).padding(top = topChromeDp + 12.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MoreMapControls(model)
                LocateButton(model)
            }
        } else if (focused) {
            // Search keeps its suggestions, but the one primary map action stays reachable.
            Column(
                Modifier.fillMaxSize().statusBarsPadding().windowInsetsPadding(sides)
                    .padding(end = 14.dp).padding(top = topChromeDp + 12.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (freeRailDp >= 118.dp) MoreMapControls(model)
                LocateButton(model)
            }
        }

        // Idle Aurora map controls: transport mode pills + bottom bar. The old Favorites/recents
        // home sheet is intentionally gone; saved places and history live in the Saved tab.
        AnimatedVisibility(
            visible = idle,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
        ) {
            Column(
                Modifier.fillMaxWidth().onSizeChanged { homeStackDp = (it.height / density.density).dp },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                model.selectedVehicle?.let { SelectedVehicleCard(model, it) }
                FavoriteStopsHomeCard(model, homeVisible = idle && model.appVisible)
                HomeTransportModeRow(
                    selectedMode = s.defaultMode,
                    onSelectMode = { s.defaultMode = it },
                    onTransitHint = {
                        model.searchFocused = true
                    },
                    modifier = Modifier.windowInsetsPadding(sides).widthIn(max = 540.dp).padding(horizontal = 12.dp).padding(bottom = 4.dp),
                )
                KiteDock(model)
            }
        }

        // Results or Place Detail sheet (R05/R06/R10).
        AnimatedVisibility(
            visible = hasSheet && !focused,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically { it },
            exit = slideOutVertically { it },
        ) {
            Box(Modifier.fillMaxWidth().onSizeChanged { sheetMeasuredDp = (it.height / density.density).dp }) {
                val place = model.selected
                if (place != null) {
                    key(place.id) {
                        BottomSheet(model.detent, { model.detent = it }, full, panelKey = "place:${place.id}", peekHeight = 240.dp,
                            minimumHeight = 112.dp,
                            minimumAction = {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(place.name, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = primaryText,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    if (place.isTransitStopSheet) {
                                        CircleIconButton(
                                            Icons.Filled.Close,
                                            Modifier.semantics { contentDescription = SettingsText.pick("Zavřít", "Close", SettingsText.language) },
                                        ) { model.closePlace() }
                                    } else {
                                        PillButton("Directions", Icons.Filled.Navigation, filled = true) { model.openDirections(place) }
                                    }
                                }
                            },
                            header = { PlaceHeader(model, place) }, content = { PlaceBody(model, place) })
                    }
                } else {
                    BottomSheet(model.detent, { model.detent = it }, full, panelKey = "results", peekHeight = 230.dp,
                        minimumHeight = 96.dp,
                        minimumAction = {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("${model.visibleResults.size} results", fontSize = 16.sp, fontWeight = FontWeight.Bold,
                                    color = primaryText, modifier = Modifier.weight(1f))
                                PillButton("Show", Icons.Filled.UnfoldMore) { model.detent = SheetDetent.HALF }
                            }
                        },
                        header = { ResultsHeader(model) }, content = { ResultsList(model) })
                }
            }
        }

        // Top chrome: Nova brand header + Search capsule + category chips / suggestions.
        Column(
            (if (wide) Modifier.width(minOf(460.dp, maxWidth * 0.6f)) else Modifier.fillMaxWidth())
                .statusBarsPadding()
                .windowInsetsPadding(sides)
                .onSizeChanged { topChromeDp = (it.height / density.density).dp }
                .padding(top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (showBrand) {
                KiteBrandHeader(Modifier.padding(horizontal = KSpace.md), trailing = { MoreMapControls(model) })
            }
            SearchBar(
                model = model,
                focused = focused,
                onFocus = { model.searchFocused = it },
                unfocus = { focus.clearFocus(); model.searchFocused = false },
            )
            // C1: voice search denied/restricted/unavailable says why and offers Settings,
            // while the field below stays ready for typing.
            if (!focused) model.voiceIssue?.let { issue -> VoiceIssueNotice(issue) { model.voiceIssue = null } }
            // V2 A2: editable natural-language proposal (and honest degradation notices).
            if (!focused) KiteAiProposalCard(model)
            // B4 restore BELOW the SearchBar (never overlapping it): one tap, 44dp target.
            if (chromeHidden && idle && !focused) {
                Row(Modifier.fillMaxWidth().padding(end = KSpace.sm), horizontalArrangement = Arrangement.End) {
                    Box(
                        Modifier.size(44.dp).glass(CircleShape).tap { chromeHidden = false }
                            .semantics { contentDescription = "Show map controls" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Filled.Visibility, "Show map controls", tint = primaryText, modifier = Modifier.size(22.dp))
                    }
                }
            }
            if ((s.transitLines || s.transitVehicles || s.transitStops) && model.transitFilterOpen && !focused && !chromeHidden) {
                TransitModeFilterBar(model)
            }
            if (hasSheet && !focused && !chromeHidden) {
                QuickCategoryChipRow(model)
            }
            if (focused) {
                SuggestionsPanel(model) { focus.clearFocus(); model.searchFocused = false }
            }
            val n = model.notice
            if (!focused && model.searchHere) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    PillButton("Search here", Icons.Filled.Search, filled = true) { model.searchHereNow() }
                }
            }
            if (n != null && !focused) NoticeBanner(n) { model.notice = null }
            if (n != null) LaunchedEffect(n, Connectivity.online) {
                if (n.startsWith("No internet") && Connectivity.online) { model.notice = null; return@LaunchedEffect }
                kotlinx.coroutines.delay(if (n.startsWith("Saved") || n.startsWith("Parking spot saved") ||
                        n.startsWith("Uloženo") || n.startsWith("Parkování")
                    ) 5_000 else 10_000)
                if (model.notice == n && !n.startsWith("No internet")) model.notice = null
            }
            if (!focused) StatusCards(model, offlineShown = n != null && n.startsWith("No internet")) { model.centerOnUser() }
            if (!focused) TransitCorridorChooser(model)
            if (!focused) FocusedLinePill(model)
            if (!focused) GpxPreviewBanner(model)
            val trip = model.resumeOffer
            if (idle && trip != null) ResumeCard(trip, onGo = { model.resumeTrip() }, onClose = { model.dismissResume() })
        }

    }

    if (DemoScript.step == "searchfocus") LaunchedEffect(Unit) { kotlinx.coroutines.delay(8000); model.searchFocused = true }
    androidx.compose.ui.backhandler.BackHandler(enabled = focused || hasSheet) {
        if (focused) {
            focus.clearFocus()
            model.searchFocused = false
            if (model.results.isEmpty() && model.selected == null && !model.searching) model.query = ""
        } else if (model.selected != null) {
            model.closePlace()
        } else {
            model.clearSearch()
        }
    }
}

/** F3 selected-vehicle detail: line, direction, delay and an honest live/stale age. */
@Composable
private fun SelectedVehicleCard(model: AppModel, vehicle: TransitVehicle) {
    val dark = LocalDark.current
    val observedAt = vehicle.positionAt ?: vehicle.lastSeen
    val ageSeconds = observedAt?.let { ((nowMillis() - it) / 1000L).coerceAtLeast(0L) }
    val delay = vehicle.delayMinutes?.takeIf { it != 0 }
    Column(
        Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .glass(RoundedCornerShape(16.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LineChip(TransitLeg(false, vehicle.mode, routeType = vehicle.routeType, line = vehicle.line,
                color = vehicle.color, textColor = vehicle.textColor))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    listOfNotNull(vehicle.headsign?.let { "→ $it" }, vehicle.provider.label).joinToString(" · "),
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = primaryText,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOfNotNull(
                        if (vehicle.isLive) NavText.vehicleLive else NavText.vehicleStale,
                        ageSeconds?.let { NavText.vehicleAge(it) },
                        delay?.let { NavText.vehicleDelay(it) },
                    ).joinToString(" · "),
                    fontSize = 12.sp, color = if (vehicle.isLive) Aurora.mint(dark) else secondaryText,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = { model.clearSelectedVehicle() }, modifier = Modifier.size(44.dp)) {
                Icon(Icons.Filled.Close, NavText.pick("Zavřít vozidlo", "Close vehicle"), tint = secondaryText)
            }
        }
        PillButton(
            if (model.followingVehicle) NavText.stopFollowingVehicle else NavText.followVehicle,
            Icons.Filled.NearMe,
            filled = model.followingVehicle,
        ) { model.toggleFollowVehicle() }
    }
}

/**
 * F6 optional Home board for saved transit stops: at most 3 stops × 3 departures, refreshed
 * no more often than every 45 s and only while Home is actually on screen in the foreground.
 */
@Composable
private fun FavoriteStopsHomeCard(model: AppModel, homeVisible: Boolean) {
    val s = AppSettings
    val stops = remember(s.saved) {
        FavoriteDepartureBoardPolicy.cappedStops(s.saved.filter { it.isTransitStopSheet })
    }
    if (stops.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    var boards by remember(stops.map { it.id }) { mutableStateOf<Map<String, List<Transitous.Departure>>>(emptyMap()) }
    var lastFetchAt by remember(stops.map { it.id }) { mutableStateOf<Long?>(null) }
    LaunchedEffect(stops.map { it.id }, homeVisible, model.appVisible) {
        while (true) {
            if (FavoriteDepartureBoardPolicy.shouldRefresh(lastFetchAt, nowMillis(), homeVisible, model.appVisible)) {
                val now = nowMillis()
                val fetched = stops.associate { place ->
                    place.id to runCatching {
                        val primary = TransitSourcePolicy.boardPrimary(s.transitSource, place.location, place.source)
                        val exact = TransitBoardLookup.stopIdFor(place.id, primary)
                        val board = if (primary == TransitProvider.OBEHY) {
                            if (exact != null) Obehy.departuresForStop(exact) else Obehy.departures(place.location)
                        } else {
                            if (exact != null) Transitous.departuresForStop(exact, place.name)
                            else Transitous.departures(place.location)
                        }
                        FavoriteDepartureBoardPolicy.cappedDepartures(
                            board?.departures.orEmpty().filter { it.time >= now - 60_000L && !it.cancelled },
                        )
                    }.getOrDefault(emptyList())
                }
                boards = fetched
                lastFetchAt = nowMillis()
            }
            if (!homeVisible || !model.appVisible) break
            kotlinx.coroutines.delay(FavoriteDepartureBoardPolicy.MIN_REFRESH_MS)
        }
    }
    Column(
        Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .glass(RoundedCornerShape(16.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).tap { expanded = !expanded }
                .semantics { contentDescription = NavText.favoriteStops },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Filled.Star, null, tint = Aurora.accent(LocalDark.current), modifier = Modifier.size(18.dp))
            Text(NavText.favoriteStops, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = primaryText,
                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null, tint = secondaryText)
        }
        if (expanded) {
            stops.forEach { place ->
                val rows = boards[place.id].orEmpty()
                Column(Modifier.fillMaxWidth().tap { model.select(place) }.heightIn(min = 44.dp).padding(vertical = 4.dp)) {
                    Text(place.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = primaryText,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (rows.isEmpty()) {
                        Text(NavText.noUpcomingDepartures, fontSize = 12.sp, color = secondaryText)
                    } else {
                        rows.forEach { d ->
                            val assessment = DepartureClassifier.classify(d, nowMillis())
                            Text(
                                "${d.line} → ${d.headsign.ifBlank { d.line }} · ${assessment.agencyTime ?: Fmt.time(d.time)} · " +
                                    NavText.departureStatus(assessment.status, assessment.delayMinutes),
                                fontSize = 12.sp, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** G16 GPX preview banner: track following is visual only — never turn-by-turn guidance. */
@Composable
private fun GpxPreviewBanner(model: AppModel) {
    val doc = model.gpxPreview ?: return
    val czech = AppSettings.appLanguage == AppLanguage.CS
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
            .glass(RoundedCornerShape(16.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            if (czech) {
                "Náhled GPX stopy — sledování stopy, nikoli vypočítané odbočky"
            } else {
                "GPX track preview — track following, not calculated turn-by-turn guidance"
            },
            fontSize = 13.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 2,
        )
        Text(
            listOfNotNull(
                doc.name,
                Fmt.distance(doc.totalDistanceMeters),
                if (czech) "${doc.drawableSegments.size} úseků" else "${doc.drawableSegments.size} segments",
            ).joinToString(" · "),
            fontSize = 12.sp, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(NavText.pick("Trasa na start", "Route to start"), Icons.Filled.Navigation) {
                model.routeToGpxStart()
            }
            PillButton(NavText.pick("Zavřít", "Close"), Icons.Filled.Close) {
                model.clearGpxPreview()
            }
        }
    }
}

/** R01 floating transport mode pills above the Home sheet. */
@Composable
private fun HomeTransportModeRow(
    selectedMode: TravelMode,
    onSelectMode: (TravelMode) -> Unit,
    onTransitHint: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dark = LocalDark.current
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // Below ~360dp the four weighted pills truncate their labels ("Transit" needs
        // ~51dp but gets ~30dp): scroll intrinsic-width pills instead, like the
        // transit filter chips. Wider screens keep the equal-weight row.
        val compact = maxWidth < 360.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
    Row(
        Modifier.then(if (compact) Modifier.horizontalScroll(rememberScrollState()) else Modifier.fillMaxWidth()),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        @Composable
        fun RowScope.pill(active: Boolean, icon: ImageVector, label: String, chipModifier: Modifier, onClick: () -> Unit) {
            val fg = if (active) Color.White else Aurora.textPrimary(dark)
            Row(
                chipModifier
                    .heightIn(min = 44.dp)
                    .shadow(if (dark) 6.dp else 4.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.18f))
                    .clip(CircleShape)
                    .then(
                        if (active) Modifier.background(Aurora.ctaGradient)
                        else Modifier.background(if (dark) Aurora.darkPanel.copy(alpha = 0.94f) else Color.White.copy(alpha = 0.96f))
                    )
                    .border(
                        1.dp,
                        if (active && dark) Aurora.cyanEdge.copy(alpha = 0.55f) else if (!active) Aurora.border(dark) else Color.Transparent,
                        CircleShape,
                    )
                    .clickable(onClick = onClick)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
            ) {
                Icon(icon, null, tint = fg, modifier = Modifier.size(18.dp))
                Text(label, color = fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        val chipMod = if (compact) Modifier.widthIn(min = 92.dp) else Modifier.weight(1f)
        pill(selectedMode == TravelMode.DRIVE, Icons.Filled.DirectionsCar, "Drive", chipMod) { onSelectMode(TravelMode.DRIVE) }
        pill(false, Icons.Filled.Tram, "Transit", chipMod) { onTransitHint() }
        pill(selectedMode == TravelMode.BIKE, Icons.AutoMirrored.Filled.DirectionsBike, "Cycle", chipMod) { onSelectMode(TravelMode.BIKE) }
        pill(selectedMode == TravelMode.WALK, Icons.AutoMirrored.Filled.DirectionsWalk, "Walk", chipMod) { onSelectMode(TravelMode.WALK) }
    }
    }
}

private enum class TransitFilterTarget { LINES, VEHICLES }

private fun TransitFilterTarget.label(lang: AppLanguage): String = when (this) {
    TransitFilterTarget.LINES -> SettingsText.pick("Linky", "Lines", lang)
    TransitFilterTarget.VEHICLES -> SettingsText.pick("Vozidla živě", "Live vehicles", lang)
}

private fun TransitFilterMode.localizedLabel() = SettingsText.pick(when (this) {
    TransitFilterMode.TRAM -> "Tramvaj"
    TransitFilterMode.BUS -> "Autobus"
    TransitFilterMode.TROLLEYBUS -> "Trolejbus"
    TransitFilterMode.METRO -> "Metro"
    TransitFilterMode.TRAIN -> "Vlak"
    TransitFilterMode.COACH -> "Dálkový autobus"
    TransitFilterMode.FERRY -> "Přívoz"
}, label)

/** F3 compact palette switch for the Lines overview (local repaint, no network reload). */
@Composable
fun TransitLineColorModeSwitch(model: AppModel?, modifier: Modifier = Modifier) {
    val s = AppSettings
    val dark = LocalDark.current
    val lang = SettingsText.language
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        TransitLineColorMode.entries.forEach { mode ->
            val active = s.transitLineColorMode == mode
            val label = when (mode) {
                TransitLineColorMode.BY_TRANSPORT_TYPE -> SettingsText.pick("Podle typu dopravy", "By transport type", lang)
                TransitLineColorMode.OPERATOR_COLORS -> SettingsText.pick("Barvy dopravce", "Operator colors", lang)
            }
            Row(
                Modifier.heightIn(min = 44.dp).clip(CircleShape)
                    .background(if (active) Aurora.accent(dark) else Vela.chip(dark))
                    .border(1.dp, if (active) Aurora.accent(dark) else Aurora.border(dark), CircleShape)
                    .tap { if (model != null) model.setTransitLineColorMode(mode) else s.transitLineColorMode = mode }
                    .semantics { this.selected = active }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (active) Icon(Icons.Filled.Check, null, tint = Color.White, modifier = Modifier.size(14.dp))
                Text(label, fontSize = 13.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    color = if (active) Color.White else primaryText, maxLines = 1)
            }
        }
    }
}

/** F3 compact corridor tap chooser: pick which distinct service on the stroke to focus. */
@Composable
private fun TransitCorridorChooser(model: AppModel) {
    val choices = model.transitCorridorChoices
    if (choices.isEmpty()) return
    val dark = LocalDark.current
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
            .glass(RoundedCornerShape(16.dp)).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                SettingsText.pick("Vyberte linku", "Choose a line"),
                fontSize = 13.sp, fontWeight = FontWeight.Bold, color = primaryText,
                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            IconButton(onClick = { model.dismissCorridorChoices() }, modifier = Modifier.size(44.dp)) {
                Icon(Icons.Filled.Close, SettingsText.pick("Zavřít", "Close"), tint = secondaryText)
            }
        }
        // One row per active mode: a merged multi-mode stroke surfaces every mode it carries.
        val rows = choices.take(4).flatMap { line ->
            val modes = TransitCorridorPlanner.activeModes(line, AppSettings.transitFilterModes)
            if (modes.isEmpty()) listOf(line to null) else modes.map { mode -> line to mode }
        }
        rows.take(8).forEach { (line, mode) ->
            val operatorColor = Color(0xFF000000L or TransitStyle.mapLineColor(line, dark))
            val destinationText = remember(line) {
                val real = line.destinations.joinToString(" · ")
                if (real.isNotEmpty()) {
                    "→ $real"
                } else {
                    val owned = model.kiteMap?.lineOwnedStopItems().orEmpty()
                    val first = line.points.firstOrNull()
                    val last = line.points.lastOrNull()
                    val startStop = first?.let { f -> owned.minByOrNull { it.location.distanceTo(f) } }
                        ?.takeIf { first.distanceTo(it.location) <= 150.0 }
                    val endStop = last?.let { l -> owned.minByOrNull { it.location.distanceTo(l) } }
                        ?.takeIf { last.distanceTo(it.location) <= 150.0 }
                    if (startStop != null && endStop != null && startStop.name != endStop.name) {
                        "${startStop.name} → ${endStop.name}"
                    } else {
                        TransitLayers.lineModesLabel(line)
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 44.dp).tap { model.focusTransitLine(line) }
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.size(width = 14.dp, height = 6.dp).clip(RoundedCornerShape(3.dp)).background(operatorColor))
                Icon(
                    mode?.let { transitFilterIcon(it) } ?: Icons.Filled.DirectionsTransit,
                    null, tint = secondaryText, modifier = Modifier.size(18.dp),
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        line.names.joinToString(" · ").ifBlank { TransitLayers.lineModesLabel(line) },
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = primaryText,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        destinationText,
                        fontSize = 11.sp, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * F3 review: floating focused-line pill, always reachable while a network line is focused
 * (the filter bar may be closed), with one-tap mode isolation and focus clearing.
 */
@Composable
private fun FocusedLinePill(model: AppModel) {
    val focusedKey = model.transitFocusedLineKey ?: return
    val dark = LocalDark.current
    val line = model.kiteMap?.transitLineItems().orEmpty()
        .firstOrNull { TransitLayers.lineKey(it) == focusedKey }
    val mode = line?.let { TransitCorridorPlanner.primaryMode(it) }
    val canIsolate = mode != null && AppSettings.transitFilterModes.size > 1
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
            .glass(RoundedCornerShape(18.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            mode?.let { transitFilterIcon(it) } ?: Icons.Filled.DirectionsTransit,
            null, tint = Aurora.accent(dark), modifier = Modifier.size(18.dp),
        )
        Text(
            listOfNotNull(
                line?.names?.joinToString(" · ")?.takeIf { it.isNotBlank() },
                line?.destinations?.firstOrNull()?.let { "→ $it" },
                line?.let { TransitLayers.lineModesLabel(it) },
            ).joinToString(" · ").ifBlank { SettingsText.pick("Zaměřená linka", "Focused line") },
            fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = primaryText,
            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (canIsolate && mode != null) {
            PillButton(SettingsText.pick("Izolovat", "Isolate"), Icons.Filled.FilterAlt) {
                model.isolateTransitMode(mode)
            }
        }
        PillButton(SettingsText.pick("Zrušit", "Clear focus"), Icons.Filled.Clear) {
            model.clearTransitLineFocus()
        }
    }
}

/**
 * One chip row shared by Lines and Live vehicles. The two layers keep separate saved sets, so a
 * vehicle filter is usable with Lines off and clearing every vehicle chip really means none.
 */
@Composable
fun TransitModeChipRow(
    selected: Set<TransitFilterMode>,
    modifier: Modifier = Modifier,
    onIsolate: ((TransitFilterMode) -> Unit)? = null,
    isolatedMode: TransitFilterMode? = null,
    onRestoreSelection: (() -> Unit)? = null,
    colorMode: TransitLineColorMode = TransitLineColorMode.BY_TRANSPORT_TYPE,
    onChange: (Set<TransitFilterMode>) -> Unit,
) {
    val dark = LocalDark.current
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        if (isolatedMode != null && onRestoreSelection != null) {
            Row(Modifier.heightIn(min = 44.dp).clip(CircleShape).background(Aurora.accent(dark))
                .tap(onRestoreSelection)
                .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(Icons.Filled.Refresh, SettingsText.pick("Obnovit výběr", "Restore selection"), tint = Color.White, modifier = Modifier.size(18.dp))
                Text(SettingsText.pick("Obnovit výběr", "Restore selection"), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
            }
        }
        val all = selected.size == TransitFilterMode.entries.size
        val bulkLabel = if (all) SettingsText.pick("Zrušit vše", "Clear all") else SettingsText.pick("Vše", "All")
        Row(Modifier.heightIn(min = 44.dp).clip(CircleShape).background(Vela.chip(dark))
            .tap { onChange(if (all) emptySet() else TransitFilterMode.entries.toSet()) }
            .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(if (all) Icons.Filled.Clear else Icons.Filled.DoneAll, null, tint = Aurora.accent(dark), modifier = Modifier.size(18.dp))
            Text(bulkLabel, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = primaryText)
        }
        if (!all && selected.isNotEmpty()) {
            Box(Modifier.size(44.dp).clip(CircleShape).background(Vela.chip(dark)).tap { onChange(emptySet()) },
                contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Clear, SettingsText.pick("Vymazat filtry", "Clear filters"),
                    tint = primaryText, modifier = Modifier.size(18.dp))
            }
        }
        val byModePalette = colorMode == TransitLineColorMode.BY_TRANSPORT_TYPE
        TransitFilterMode.entries.forEach { mode ->
            val active = mode in selected
            val label = mode.localizedLabel()
            // F3 legend swatch: the exact overview palette colour for this mode/theme in
            // By-transport mode; Operator-colors mode uses a neutral selection surface and a
            // palette glyph so the legend never claims lines are coloured by transport type.
            val modeTintHex = TransitStyle.overviewPaletteColor(mode, dark)
            val modeTint = Color(0xFF000000L or modeTintHex)
            val activeBgHex = if (byModePalette) modeTintHex
                else (if (dark) ThemeTokens.DARK_ACCENT else ThemeTokens.LIGHT_ACCENT) and 0xFFFFFFL
            val activeBg = Color(0xFF000000L or activeBgHex)
            val activeFg = Color(0xFF000000L or TransitStyle.legendChipForeground(activeBgHex))
            val toggle: () -> Unit = { onChange(if (active) selected - mode else selected + mode) }
            Row(
                Modifier.heightIn(min = 44.dp).clip(CircleShape)
                    .background(if (active) activeBg else Vela.chip(dark))
                    .border(if (active) 2.dp else 1.dp, if (active) activeBg else Aurora.border(dark), CircleShape)
                    .then(
                        if (onIsolate != null) {
                            Modifier.combinedClickable(onClick = toggle, onLongClick = { onIsolate(mode) })
                        } else {
                            Modifier.tap(toggle)
                        },
                    )
                    .semantics { this.selected = active }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (byModePalette) {
                    Box(
                        Modifier.width(14.dp).height(5.dp).clip(RoundedCornerShape(3.dp))
                            .background(if (active) activeFg else modeTint),
                    )
                } else {
                    Icon(Icons.Filled.Palette, null, tint = if (active) activeFg else secondaryText, modifier = Modifier.size(16.dp))
                }
                Icon(transitFilterIcon(mode), null, tint = if (active) activeFg else secondaryText, modifier = Modifier.size(18.dp))
                if (active) Icon(Icons.Filled.Check, null, tint = activeFg, modifier = Modifier.size(14.dp))
                Text(label, fontSize = 13.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    color = if (active) activeFg else primaryText, maxLines = 1)
            }
        }
    }
}

/**
 * The top transit-mode filter strip. Lines default to explicit opt-in; Live vehicles have their
 * own independent set. Tapping a chip adds its mode, tapping it again removes it. Closing the
 * strip keeps the choice.
 */
@Composable
private fun TransitModeFilterBar(model: AppModel) {
    val s = AppSettings
    val dark = LocalDark.current
    val lang = SettingsText.language
    val both = s.transitLines && s.transitVehicles
    // Boolean state is saveable on both Compose targets; the enum is derived below.
    var vehicleTarget by rememberSaveable { mutableStateOf(!s.transitLines) }
    LaunchedEffect(s.transitLines, s.transitVehicles) {
        if (!s.transitLines && s.transitVehicles) vehicleTarget = true
        else if (!s.transitVehicles && s.transitLines) vehicleTarget = false
    }
    val target = if ((vehicleTarget || !s.transitLines) && s.transitVehicles) TransitFilterTarget.VEHICLES else TransitFilterTarget.LINES
    val selected = if (target == TransitFilterTarget.LINES) s.transitFilterModes else s.transitVehicleModes
    val vehicles = target == TransitFilterTarget.VEHICLES
    val options = if (both) TransitFilterTarget.entries else listOf(target)
    val closeLabel = if (vehicles) SettingsText.pick("Vypnout živá vozidla", "Turn off live vehicles", lang)
        else SettingsText.pick("Zavřít filtr", "Close filter", lang)
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)
        .glass(KRadius.panel).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            for (option in options) {
                val active = target == option
                val isLive = option == TransitFilterTarget.VEHICLES
                val selectedColor = if (isLive) Color(0xFF007369) else Color(0xFF2456CE)
                val label = option.label(lang)
                val ink = if (active) Color.White else primaryText
                Row(Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(16.dp))
                    .background(if (active) selectedColor else Vela.chip(dark))
                    .then(if (both) Modifier.selectable(active) { vehicleTarget = isLive } else Modifier)
                    .padding(horizontal = 4.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)) {
                    Icon(if (isLive) Icons.Filled.DirectionsBus else Icons.Filled.AltRoute,
                        null, tint = ink, modifier = Modifier.size(18.dp))
                    Text(label, color = ink, fontWeight = FontWeight.Bold, fontSize = 14.sp,
                        lineHeight = 17.sp, textAlign = TextAlign.Center, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                }
            }
            Box(Modifier.size(44.dp).clip(CircleShape).background(Vela.chip(dark)).tap {
                if (transitFilterCloseTurnsVehiclesOff(vehicles)) {
                    s.transitVehicles = false
                    model.map?.let { model.kiteMap?.loadTransitVehicles(it) }
                }
                model.transitFilterOpen = false
            }, contentAlignment = Alignment.Center) {
                Icon(if (vehicles) Icons.Filled.PowerSettingsNew else Icons.Filled.Close,
                    closeLabel, tint = primaryText, modifier = Modifier.size(20.dp))
            }
        }
        // B3: Stops and Departures join Lines/Live vehicles in one legible transit control.
        // Stops is its own layer switch; Departures arms the stop layer and points at a stop
        // (boards still open from the stop itself — no fake data, filters preserved).
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(16.dp))
                .background(if (s.transitStops) Color(0xFF2456CE) else Vela.chip(dark))
                .tap { s.transitStops = !s.transitStops }
                .semantics { this.selected = s.transitStops }
                .padding(horizontal = 4.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)) {
                Icon(Icons.Filled.Place, null, tint = if (s.transitStops) Color.White else primaryText, modifier = Modifier.size(18.dp))
                Text(SettingsText.pick("Zastávky", "Stops", lang), color = if (s.transitStops) Color.White else primaryText,
                    fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1)
                if (s.transitStops) Icon(Icons.Filled.Check, null, tint = Color.White, modifier = Modifier.size(14.dp))
            }
            Row(Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(16.dp))
                .background(Vela.chip(dark))
                .tap {
                    s.transitStops = true
                    model.notice = SettingsText.pick("Klepněte na zastávku pro odjezdy", "Tap a stop to see departures", lang)
                }
                .padding(horizontal = 4.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)) {
                Icon(Icons.Filled.Schedule, null, tint = primaryText, modifier = Modifier.size(18.dp))
                Text(SettingsText.pick("Odjezdy", "Departures", lang), color = primaryText,
                    fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1)
            }
        }
        // Genuine live state (B3): every input comes from the real vehicle store/feed state —
        // fetch jobs, fresh/stale counts, provider coverage and the zoom floor — classified by
        // the pure core resolver so loading/stale/empty/zoom/no-feed/unavailable stay distinct.
        if (vehicles) {
            val kiteMap = model.kiteMap
            val liveCount = kiteMap?.transitVehicleLiveCount ?: 0
            val staleCount = kiteMap?.transitVehicleStaleCount ?: 0
            val note = kiteMap?.transitVehicleNote
            val ageSec = kiteMap?.transitVehicleFreshestAgeMs?.let { it / 1000 }
            val zoomTooLow = (model.map?.cameraPosition?.zoom?.let { it < 10 } == true) ||
                note?.startsWith("Zoom in") == true
            val status = TransitControl.resolve(
                enabled = s.transitVehicles,
                loading = kiteMap?.transitVehicleLoading == true,
                liveCount = liveCount,
                staleOnly = liveCount == 0 && staleCount > 0,
                hasUsableSource = s.transitSource != TransitProvider.TRANSITOUS &&
                    note?.contains("Outside Oběhy") != true,
                failed = note?.contains("unavailable") == true || note?.contains("rate limited") == true,
                zoomTooLow = zoomTooLow,
            )
            val freshSuffix = if (ageSec != null && ageSec < 120) " · ${ageSec}s" else ""
            val statusText = when (status) {
                TransitControlStatus.OFF -> SettingsText.pick("Živá vozidla vypnuta", "Live vehicles off", lang)
                TransitControlStatus.LOADING -> SettingsText.pick("Načítám živá vozidla…", "Loading live vehicles…", lang)
                TransitControlStatus.LIVE -> SettingsText.pick("Živě: $liveCount vozidel$freshSuffix", "$liveCount live vehicles$freshSuffix", lang)
                TransitControlStatus.STALE -> SettingsText.pick("Jen zastaralá vozidla ($staleCount)", "Stale vehicles only ($staleCount)", lang)
                TransitControlStatus.ZOOM_IN -> note ?: SettingsText.pick("Přibližte pro živá vozidla", "Zoom in for live vehicles", lang)
                TransitControlStatus.EMPTY -> note ?: SettingsText.pick("V tomto pohledu žádná živá vozidla", "No live vehicles in this view", lang)
                TransitControlStatus.UNAVAILABLE -> note ?: SettingsText.pick("Živá vozidla nejsou dostupná", "Live vehicles unavailable", lang)
                TransitControlStatus.NO_FEED -> note ?: SettingsText.pick("Živý zdroj není k dispozici", "No live vehicle feed", lang)
            }
            Text(statusText, fontSize = KType.caption, color = secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        key(target) {
            TransitModeChipRow(
                selected,
                colorMode = if (vehicles) TransitLineColorMode.BY_TRANSPORT_TYPE else s.transitLineColorMode,
                onChange = {
                    if (vehicles) s.transitVehicleModes = it else model.setTransitFilterModes(it)
                },
                onIsolate = if (vehicles) null else { mode -> model.isolateTransitMode(mode) },
                isolatedMode = if (vehicles) null else model.transitIsolatedMode,
                onRestoreSelection = if (vehicles) null else ({ model.restoreTransitModes() }),
            )
            if (!vehicles) {
                TransitLineColorModeSwitch(model)
                if (model.transitFocusedLineKey != null) {
                    Row(
                        Modifier.heightIn(min = 44.dp).clip(CircleShape).background(Vela.chip(dark))
                            .tap { model.clearTransitLineFocus() }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(Icons.Filled.Clear, null, tint = secondaryText, modifier = Modifier.size(16.dp))
                        Text(
                            SettingsText.pick("Zrušit zaměření linky", "Clear line focus"),
                            fontSize = 13.sp, fontWeight = FontWeight.Medium, color = primaryText, maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

internal fun transitFilterIcon(mode: TransitFilterMode): ImageVector = when (mode) {
    TransitFilterMode.TRAM -> Icons.Filled.Tram
    TransitFilterMode.BUS -> Icons.Filled.DirectionsBus
    TransitFilterMode.TROLLEYBUS -> Icons.Filled.Bolt
    TransitFilterMode.METRO -> Icons.Filled.Subway
    TransitFilterMode.TRAIN -> Icons.Filled.Train
    TransitFilterMode.COACH -> Icons.Filled.Luggage
    TransitFilterMode.FERRY -> Icons.Filled.DirectionsBoat
}

/** Category filter pill row below search bar when viewing results or place detail (R05/R06). */
@Composable
private fun QuickCategoryChipRow(model: AppModel) {
    val dark = LocalDark.current
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = KSpace.md),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Category.all.take(6).forEach { cat ->
            val active = model.resultsTitle.equals(cat.label, ignoreCase = true) || model.query.equals(cat.query, ignoreCase = true)
            Row(
                Modifier
                    .heightIn(min = 44.dp)
                    .clip(CircleShape)
                    .then(
                        if (active) Modifier.background(Aurora.ctaGradient)
                        else Modifier.glass(CircleShape)
                    )
                    .clickable {
                        model.search(
                            cat.query, title = cat.label,
                            categoryKey = PoiCategory.committedKey(cat.query, cat.label),
                        )
                    }
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(cat.icon, null, tint = if (active) Color.White else Aurora.accent(dark), modifier = Modifier.size(17.dp))
                Text(cat.label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = if (active) Color.White else primaryText, maxLines = 1)
            }
        }
    }
}

/** The extras that must move out of the direct rail when the measured free height is too small. */
@Composable
private fun MoreMapControls(model: AppModel) {
    val s = AppSettings
    val dark = LocalDark.current
    var menu by remember { mutableStateOf(false) }
    Box {
        MapFab(Icons.Filled.MoreHoriz, size = 44.dp,
            modifier = Modifier.semantics { contentDescription = "Map controls" }) { menu = true }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem(
                text = { Text("Layers") },
                leadingIcon = { Icon(Icons.Outlined.Layers, null) },
                onClick = { menu = false; model.showLayers = true },
            )
            if (s.transitLines || s.transitVehicles) {
                DropdownMenuItem(text = { Text(if (model.transitFilterOpen) "Hide transit filters" else "Show transit filters") },
                    leadingIcon = { Icon(Icons.Filled.Tram, null) },
                    onClick = { menu = false; model.transitFilterOpen = !model.transitFilterOpen })
            }
            if (s.parkingButton || s.parking != null) {
                DropdownMenuItem(
                    text = { Text(if (s.parking != null) "Show parked car" else "Save parking") },
                    leadingIcon = { Icon(Icons.Filled.LocalParking, null) },
                    onClick = {
                        menu = false
                        val p = s.parking
                        if (p != null) model.select(p) else model.saveParking()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(if (model.browseLook == MapLook.NORTH) "North up" else "Change map angle") },
                leadingIcon = { Icon(if (model.browseLook == MapLook.NORTH) Icons.Filled.Navigation else Icons.Filled.Explore, null) },
                onClick = { menu = false; model.cycleBrowseLook() },
            )
        }
    }
}

/** "Centre on me", with sharing and parking on a long press. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LocateButton(model: AppModel) {
    val dark = LocalDark.current
    val ctx = Phone
    var menu by remember { mutableStateOf(false) }
    Box {
        Box(
            Modifier
                .size(48.dp)
                .shadow(if (dark) 8.dp else 6.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.25f))
                .glass(CircleShape)
                .combinedClickable(onClick = { model.centerOnUser() }, onLongClick = { menu = true }),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.NearMe, "Centre on me", tint = Aurora.accent(dark), modifier = Modifier.size(22.dp))
        }
        DropdownMenu(menu, { menu = false }) {
            model.userLatLng?.let { u ->
                DropdownMenuItem(text = { Text("Share my location") }, leadingIcon = { Icon(Icons.Filled.Share, null) },
                    onClick = { menu = false; ctx.share("https://maps.google.com/?q=${u.lat.plain()},${u.lng.plain()}") })
                DropdownMenuItem(text = { Text("Copy my coordinates") }, leadingIcon = { Icon(Icons.Filled.ContentCopy, null) },
                    onClick = { menu = false; ctx.copy(fmt("%.6f, %.6f", u.lat, u.lng)) })
            }
            DropdownMenuItem(text = { Text("I parked here") }, leadingIcon = { Icon(Icons.Filled.LocalParking, null) },
                onClick = { menu = false; model.saveParking() })
        }
    }
}

/**
 * C1 voice-search feedback: a localized explanation plus an actionable Settings button when
 * the phone denied or restricted the permission. Typed search stays available underneath.
 */
@Composable
private fun VoiceIssueNotice(issue: VoiceIssue, dismiss: () -> Unit) {
    // Only a denial can be undone in Settings; a managed restriction cannot.
    val denied = issue == VoiceIssue.DENIED
    val text = when (issue) {
        VoiceIssue.DENIED -> NavText.voiceDenied
        VoiceIssue.RESTRICTED -> NavText.voiceRestricted
        VoiceIssue.UNAVAILABLE -> NavText.voiceUnavailable
        VoiceIssue.FAILED -> NavText.voiceFailed
    }
    NoticeBanner(
        text = text,
        dismiss = dismiss,
        actionLabel = if (denied) NavText.openSettings else null,
        onAction = if (denied) ({ LocationService.openSettings() }) else null,
    )
}

/**
 * Aurora Search Capsule (R01 light white capsule, R05/R06/R10 dark & active Aurora blue gradient capsule).
 */
@Composable
fun SearchBar(model: AppModel, focused: Boolean, onFocus: (Boolean) -> Unit, unfocus: () -> Unit) {
    val dark = LocalDark.current
    val requester = remember { FocusRequester() }
    LaunchedEffect(focused) { if (focused) runCatching { requester.requestFocus() } }
    var listening by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { Dictation.stop() } }

    val gradientLook = dark
    val fg = if (gradientLook) Color.White else Aurora.textPrimary(false)
    val hint = if (gradientLook) Color.White.copy(alpha = 0.80f) else Aurora.textSecondary(false)

    Row(
        Modifier
            .padding(horizontal = KSpace.md)
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .shadow(if (gradientLook) 10.dp else 6.dp, CircleShape, ambientColor = Aurora.ctaMid.copy(alpha = 0.28f))
            .clip(CircleShape)
            .then(
                if (gradientLook) Modifier
                    .background(Aurora.searchDarkGradient)
                    .border(if (focused) 2.dp else 1.dp, if (focused) Aurora.cyanEdge else Aurora.border(dark), CircleShape)
                else Modifier
                    .background(Color.White.copy(alpha = 0.96f))
                    .border(if (focused) 2.dp else 1.dp, if (focused) Aurora.lightAccent else Aurora.border(false), CircleShape)
            )
            .padding(start = 10.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (focused || model.results.isNotEmpty() || model.selected != null) {
            Box(Modifier.size(44.dp).clip(CircleShape).tap { if (focused) unfocus() else model.clearSearch() }, contentAlignment = Alignment.Center) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = fg, modifier = Modifier.size(24.dp))
            }
        } else {
            Icon(Icons.Filled.Search, null, tint = if (gradientLook) Color.White else Aurora.textSecondary(false), modifier = Modifier.padding(start = 8.dp).size(23.dp))
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (model.query.isEmpty()) {
                Text(if (listening) "Listening\u2026" else "Search places or addresses", fontSize = 17.sp, fontWeight = FontWeight.Medium, color = hint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BasicTextField(
                value = model.query,
                onValueChange = { q -> model.query = q; if (focused) model.typed(q) },
                modifier = Modifier.fillMaxWidth().focusRequester(requester).onFocusChanged { if (it.isFocused != focused) onFocus(it.isFocused) },
                singleLine = true,
                textStyle = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = fg),
                cursorBrush = SolidColor(if (gradientLook) Color.White else Aurora.lightAccent),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { unfocus(); model.search() }),
            )
        }
        when {
            model.searching -> CircularProgressIndicator(Modifier.padding(12.dp).size(22.dp), strokeWidth = 2.5.dp, color = fg)
            model.query.isNotEmpty() || model.results.isNotEmpty() || model.selected != null ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // V2 A2: compact natural-language entry — same query, no chat screen.
                    // The proposal applies only after explicit confirmation in the chips card.
                    if (model.query.isNotBlank()) {
                        Box(
                            Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .tap { model.askKiteAiPlan(model.query); unfocus() }
                                .semantics { contentDescription = SettingsText.pick("Zeptat se Kite AI", "Ask Kite AI") },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Filled.AutoAwesome, "Ask Kite AI", tint = if (gradientLook) Color.White else Aurora.accent(false), modifier = Modifier.size(22.dp))
                        }
                    }
                    Box(
                        Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .tap { model.clearSearch(); unfocus() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.size(28.dp).clip(CircleShape).background(Color.White.copy(alpha = if (gradientLook) 0.22f else 0.10f)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Close, "Clear search", tint = fg, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            else -> Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .tap {
                        unfocus()
                        if (listening) { Dictation.stop(); listening = false }
                        else {
                            // Ask the phone first: Dictation checks permission before
                            // availability, so a denied microphone still becomes DENIED +
                            // the actionable Settings notice (never a dead "unavailable").
                            listening = true
                            Dictation.listen { result ->
                                listening = false
                                val text = result.text
                                if (!text.isNullOrBlank()) {
                                    model.query = text
                                    model.search(text)
                                } else if (result.issue != null) {
                                    model.voiceIssue = result.issue
                                }
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (listening) Icons.Filled.Stop else Icons.Filled.Mic,
                    if (listening) "Stop listening" else "Search by voice",
                    tint = if (listening) Aurora.mintBright else fg,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

/** Category palette for R10/R05 colorful search tiles. */
private fun categoryTint(index: Int): Color = when (index % 6) {
    0 -> Color(0xFFEA7B12)
    1 -> Color(0xFF0066FF)
    2 -> Color(0xFF0087D1)
    3 -> Color(0xFF7B2FF7)
    4 -> Color(0xFFE81680)
    else -> Color(0xFF009B72)
}

@Composable
fun SuggestionsPanel(model: AppModel, done: () -> Unit) {
    val s = AppSettings
    val dark = LocalDark.current
    val copiedLink = remember { Phone.hasCopiedText() }

    Column(
        Modifier
            .padding(horizontal = 14.dp)
            .imePadding()
            .heightIn(max = 520.dp)
            .auroraPanel(KRadius.panel).verticalScroll(rememberScrollState())
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (model.query.isEmpty()) {
            Text("Explore nearby", fontSize = 17.sp, fontWeight = FontWeight.Bold,
                color = primaryText, modifier = Modifier.padding(start = 4.dp, top = 2.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Category.all.forEachIndexed { idx, cat ->
                    val tint = categoryTint(idx)
                    Column(
                        Modifier
                            .width(78.dp)
                            .heightIn(min = 84.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (dark) Aurora.darkPanel.copy(alpha = 0.94f) else Color.White.copy(alpha = 0.96f))
                            .border(1.dp, Aurora.border(dark), RoundedCornerShape(18.dp))
                            .clickable {
                                done()
                                model.search(
                                    cat.query, title = cat.label,
                                    categoryKey = PoiCategory.committedKey(cat.query, cat.label),
                                )
                            }
                            .padding(horizontal = 6.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
                    ) {
                        Box(
                            Modifier.size(34.dp).clip(CircleShape).background(tint.copy(alpha = if (dark) 0.22f else 0.14f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(cat.icon, null, tint = tint, modifier = Modifier.size(20.dp))
                        }
                        Text(cat.label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = primaryText, maxLines = 2, textAlign = TextAlign.Center, lineHeight = 14.sp, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        Column(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
        ) {
            if (model.query.isNotEmpty()) {
                TypedSuggestions(model, done)
            } else {
                if (copiedLink) {
                    Row(
                        Modifier.fillMaxWidth().height(50.dp).padding(horizontal = KSpace.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Icon(Icons.Filled.Link, null, tint = Aurora.accent(dark), modifier = Modifier.size(22.dp))
                        Text("Open copied map link", color = primaryText, modifier = Modifier.weight(1f))
                        Text(
                            "Paste",
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Aurora.ctaGradient)
                                .tap {
                                    val text = Phone.paste()
                                    if (!text.isNullOrBlank()) { done(); model.openLink(text) }
                                }
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                    }
                }
                Shortcuts(model, done)
                if (s.recentPlaces.isNotEmpty() || s.recents.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = KSpace.md).padding(top = 10.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Schedule, null, tint = Aurora.accent(dark), modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Recent searches", fontSize = KType.subheadline, fontWeight = FontWeight.Bold, color = primaryText, modifier = Modifier.weight(1f))
                        Text("Clear", fontSize = KType.subheadline, fontWeight = FontWeight.SemiBold, color = Aurora.accent(dark), modifier = Modifier.tap { s.recents = emptyList(); s.recentPlaces = emptyList() })
                    }
                    val shown = s.recentPlaces.take(5)
                    shown.forEach { p ->
                        var menu by remember(p.id) { mutableStateOf(false) }
                        Box {
                            IconRow(Icons.Filled.Schedule, p.name, p.address ?: p.category,
                                model.userLatLng?.let { Fmt.distance(it.distanceTo(p.location)) },
                                onLongClick = { menu = true }) { done(); model.openSuggestion(p) }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem(text = { Text("Remove from recents") }, leadingIcon = { Icon(Icons.Filled.Delete, null) },
                                    onClick = { menu = false; s.recentPlaces = s.recentPlaces.filter { it.id != p.id } })
                            }
                        }
                    }
                    s.recents.filter { q -> shown.none { it.name == q } }.take(6).forEach { q ->
                        var menu by remember(q) { mutableStateOf(false) }
                        Box {
                            IconRow(Icons.Filled.Search, q, onLongClick = { menu = true }) { done(); model.search(q) }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem(text = { Text("Remove from recents") }, leadingIcon = { Icon(Icons.Filled.Delete, null) },
                                    onClick = { menu = false; s.recents = s.recents.filter { it != q } })
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * C1 typed suggestions: one ranked list over saved, recent, POI categories and provider rows,
 * always ending with the literal query so a slow or empty provider never blocks a search.
 */
@Composable
private fun TypedSuggestions(model: AppModel, done: () -> Unit) {
    val rows = model.shownMergedSuggestions
    rows.take(8).forEach { s ->
        when (s.kind) {
            SearchSuggestionKind.FAVORITE -> IconRow(
                Icons.Filled.Bookmark, s.title,
                listOfNotNull(NavText.pick("Uložené", "Saved"), s.subtitle).joinToString(" · "),
                s.distanceMeters?.let { Fmt.distance(it) }, height = 54.dp,
            ) { done(); s.place?.let { model.openSuggestion(it) } }

            SearchSuggestionKind.HISTORY -> IconRow(
                Icons.Filled.Schedule, s.title,
                listOfNotNull(NavText.pick("Nedávné", "Recent"), s.subtitle).joinToString(" · "),
                s.distanceMeters?.let { Fmt.distance(it) }, height = 54.dp,
            ) { done(); s.place?.let { model.openSuggestion(it) } }

            SearchSuggestionKind.CATEGORY -> IconRow(
                suggestionCategoryIcon(s.categoryKey, s.query), s.title,
                NavText.pick("Kategorie", "Category"), height = 54.dp,
            ) {
                done()
                model.search(
                    s.query ?: s.title, title = s.title,
                    categoryKey = s.categoryKey ?: PoiCategory.committedKey(s.query, s.title),
                )
            }

            SearchSuggestionKind.PLACE -> IconRow(
                Icons.Filled.Place, s.title, s.subtitle,
                s.distanceMeters?.let { Fmt.distance(it) }, height = 54.dp,
            ) { done(); s.place?.let { model.openSuggestion(it) } }

            SearchSuggestionKind.QUERY -> IconRow(
                Icons.Filled.Search, s.title,
                NavText.pick("Hledat", "Search"), height = 54.dp,
            ) { done(); model.search(s.query ?: s.title) }
        }
    }
    // The literal query is always searchable, even while the provider is still answering.
    if (rows.none { it.kind == SearchSuggestionKind.QUERY && SearchText.same(it.title, model.query) }) {
        IconRow(
            Icons.Filled.Search, model.query,
            NavText.pick("Hledat tento výraz", "Search for this"), height = 54.dp,
        ) { done(); model.search() }
    }
}

private fun suggestionCategoryIcon(key: String?, query: String?): ImageVector =
    Category.all.firstOrNull {
        (key != null && PoiCategory.committedKey(it.query, it.label) == key) ||
            (query != null && SearchText.same(it.query, query))
    }?.icon ?: Icons.Filled.Category

/**
 * The multi-point measurement result (B8): tap adds points, the total is their cumulative
 * air distance. It owns its overlay and never changes a route, an alert, a saved place or GPS.
 */
@Composable
fun MapMeasurePanel(model: AppModel, m: MapMeasure) {    val dark = LocalDark.current
    Box(Modifier.fillMaxSize().padding(bottom = 92.dp), contentAlignment = Alignment.BottomCenter) {
        // Two-row card (B8/320pt): the total and its actions never compete for one row's width.
        Column(
            Modifier.padding(horizontal = KSpace.sm).fillMaxWidth().glass(KRadius.card)
                .padding(horizontal = 14.dp, vertical = KSpace.sm),
            verticalArrangement = Arrangement.spacedBy(KSpace.xs),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(KSpace.sm)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Air distance · ${m.points.size} points", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = secondaryText)
                    Text(Fmt.distance(m.meters), fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, color = primaryText, maxLines = 1)
                    Text("Tap map to add a point · no routing", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = secondaryText, maxLines = 1)
                }
                Box(Modifier.size(44.dp).clip(CircleShape).background(Vela.chip(dark)).tap { Phone.copy(Fmt.distance(m.meters)) }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.ContentCopy, "Copy distance", tint = primaryText, modifier = Modifier.size(20.dp))
                }
                Box(Modifier.size(44.dp).clip(CircleShape).background(Vela.chip(dark)).tap { model.cancelMeasure() }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Close, "End measurement", tint = primaryText, modifier = Modifier.size(22.dp))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(KSpace.sm)) {
                Box(
                    Modifier.weight(1f).heightIn(min = 44.dp).clip(KRadius.chip).background(Vela.chip(dark))
                        .tap { model.undoMeasure() }.padding(horizontal = KSpace.sm),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("Undo", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Vela.accentText(dark))
                }
                Box(
                    Modifier.weight(1f).heightIn(min = 44.dp).clip(KRadius.chip).background(Vela.chip(dark))
                        .tap { model.clearMeasure() }.padding(horizontal = KSpace.sm),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("Clear", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Vela.accentText(dark))
                }
            }
        }
    }
}

/** Sequential measurement hint: A came from a place (or the pressed point); each tap adds a point. */
@Composable
fun MapMeasureHint(model: AppModel) {
    val dark = LocalDark.current
    Box(Modifier.fillMaxSize().statusBarsPadding(), contentAlignment = Alignment.TopCenter) {
        Row(Modifier.padding(top = 74.dp, start = KSpace.sm, end = KSpace.sm).glass(RoundedCornerShape(20.dp)).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Filled.Straighten, null, tint = Aurora.accent(dark), modifier = Modifier.size(22.dp))
            Text(
                if (model.measure != null) "Tap the map to add a point" else "Tap the second point to measure",
                fontSize = 16.sp, fontWeight = FontWeight.Bold, color = primaryText, modifier = Modifier.weight(1f),
            )
            Text("Cancel", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Vela.accentText(dark), modifier = Modifier.tap { model.cancelMeasure() }.padding(6.dp))
        }
    }
}
