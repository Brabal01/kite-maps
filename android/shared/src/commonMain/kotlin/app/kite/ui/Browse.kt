@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.kite.ui

import androidx.compose.animation.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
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
 * - Top Aurora atmospheric veil + Nova Maps brand header + Search capsule
 * - Right-edge floating map controls (layers, parking, 3D/2D/north-up, my location)
 * - Mode pills (Drive / Transit / Cycle / Walk) + draggable Home sheet (favorites & recents)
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
    var homeStage by remember { mutableIntStateOf(0) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val full = maxHeight
        val density = LocalDensity.current
        val statusTop = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
        val navBottom = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
        val wide = maxWidth > maxHeight && maxHeight < 560.dp
        val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)

        // Actual measured rectangles, not a detent guess: the sheet, the home stack (mode row +
        // favourites + tab bar) and the top chrome all report their real heights here. The rail is
        // then lifted above whichever obstruction actually intersects it.
        var sheetMeasuredDp by remember { mutableStateOf(0.dp) }
        var homeStackDp by remember { mutableStateOf(0.dp) }
        var topChromeDp by remember { mutableStateOf(statusTop) }
        val homeSheetMin = if (wide) 104.dp else 96.dp
        val capHeight = (full - 16.dp).coerceAtLeast(homeSheetMin)
        val homeSheetCompact = (homeSheetMin + 64.dp).coerceAtMost(capHeight)
        val homeSheetMedium = minOf(full * 0.40f, 320.dp, capHeight).coerceAtLeast(homeSheetCompact)
        val homeSheetMax = minOf(full * 0.56f, 430.dp, capHeight).coerceAtLeast(homeSheetMedium)
        val homeHeights = remember(full, wide) {
            listOf(homeSheetMin, homeSheetCompact, homeSheetMedium, homeSheetMax)
        }
        val homeUsable = remember(homeHeights) {
            PanelDetents.distinctIndices(homeHeights.map { it.value }, 24f).map { homeHeights[it] }
        }
        var homeHeightDp by remember(homeUsable) { mutableStateOf(homeUsable.first()) }
        LaunchedEffect(homeUsable, homeStage) {
            homeStage = homeStage.coerceIn(0, homeUsable.lastIndex)
            homeHeightDp = homeUsable[homeStage]
        }

        // Static Aurora atmospheric glow across top ~20% (never intercepts map gestures).
        AuroraTopVeil(height = statusTop + 118.dp)

        val tallSheet = hasSheet && sheetMeasuredDp >= full * 0.65f
        val bottomObstruction = when {
            hasSheet -> sheetMeasuredDp + 14.dp
            idle -> homeStackDp + 14.dp
            else -> navBottom + 84.dp
        }
        // The rail may not hide behind the top chrome or the bottom stack. When the real free
        // height cannot hold the full column, the extras move into one accessible menu.
        val freeRailDp = (full - topChromeDp - bottomObstruction).coerceAtLeast(0.dp)
        val compactRail = freeRailDp < 252.dp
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
                            if (freeRailDp >= 118.dp) MoreMapControls(model)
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

        // Idle Aurora Home panel (R01): transport mode pills + draggable favorites/recents sheet + bottom bar.
        AnimatedVisibility(
            visible = idle,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
        ) {
            Column(
                Modifier.fillMaxWidth().onSizeChanged { homeStackDp = (it.height / density.density).dp },
            ) {
                HomeTransportModeRow(
                    selectedMode = s.defaultMode,
                    onSelectMode = { s.defaultMode = it },
                    onTransitHint = {
                        model.searchFocused = true
                    },
                    modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 10.dp),
                )
                AuroraHomeSheet(
                    model = model,
                    height = homeHeightDp,
                    minHeight = homeSheetMin,
                    maxHeight = homeSheetMax,
                    expanded = homeStage > 0,
                    onHeightDelta = { deltaPx ->
                        val deltaDp = with(density) { deltaPx.toDp() }
                        homeHeightDp = (homeHeightDp - deltaDp).coerceIn(homeUsable.first(), homeUsable.last())
                    },
                    onSettle = { velocity ->
                        val nearest = PanelDetents.nearestIndex(homeUsable.map { it.value }, homeHeightDp.value)
                        homeStage = when {
                            velocity < -450f -> (homeStage + 1).coerceAtMost(homeUsable.lastIndex)
                            velocity > 450f -> (homeStage - 1).coerceAtLeast(0)
                            else -> nearest
                        }
                        homeHeightDp = homeUsable[homeStage]
                    },
                    onToggleExpand = { expand ->
                        homeStage = if (expand) (homeStage + 1).coerceAtMost(homeUsable.lastIndex)
                            else (homeStage - 1).coerceAtLeast(0)
                        homeHeightDp = homeUsable[homeStage]
                    },
                    onSearchArea = {
                        model.searchCurrentArea()
                    },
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
                        BottomSheet(model.detent, { model.detent = it }, full, 240.dp,
                            minimumHeight = 112.dp,
                            minimumAction = {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(place.name, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = primaryText,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    PillButton("Directions", Icons.Filled.Navigation, filled = true) { model.openDirections(place) }
                                }
                            },
                            header = { PlaceHeader(model, place) }, content = { PlaceBody(model, place) })
                    }
                } else {
                    BottomSheet(model.detent, { model.detent = it }, full, 230.dp,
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
                .padding(top = 8.dp)
                .onSizeChanged { topChromeDp = (it.height / density.density).dp },
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SearchBar(
                model = model,
                focused = focused,
                onFocus = { model.searchFocused = it },
                unfocus = { focus.clearFocus(); model.searchFocused = false },
            )
            if (hasSheet && !focused) {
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
                kotlinx.coroutines.delay(if (n.startsWith("Saved") || n.startsWith("Parking spot saved")) 5_000 else 10_000)
                if (model.notice == n && !n.startsWith("No internet")) model.notice = null
            }
            if (!focused) StatusCards(model, offlineShown = n != null && n.startsWith("No internet")) { model.centerOnUser() }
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

/** R01 floating transport mode pills above the Home sheet. */
@Composable
private fun HomeTransportModeRow(
    selectedMode: TravelMode,
    onSelectMode: (TravelMode) -> Unit,
    onTransitHint: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dark = LocalDark.current
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        @Composable
        fun RowScope.pill(active: Boolean, icon: ImageVector, label: String, onClick: () -> Unit) {
            val fg = if (active) Color.White else Aurora.textPrimary(dark)
            Row(
                Modifier
                    .weight(1f)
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
        pill(selectedMode == TravelMode.DRIVE, Icons.Filled.DirectionsCar, "Drive") { onSelectMode(TravelMode.DRIVE) }
        pill(false, Icons.Filled.Tram, "Transit") { onTransitHint() }
        pill(selectedMode == TravelMode.BIKE, Icons.AutoMirrored.Filled.DirectionsBike, "Cycle") { onSelectMode(TravelMode.BIKE) }
        pill(selectedMode == TravelMode.WALK, Icons.AutoMirrored.Filled.DirectionsWalk, "Walk") { onSelectMode(TravelMode.WALK) }
    }
}

/** R01 Home bottom sheet with Favorites horizontal cards, Recent places, and "Search this area". */
@Composable
private fun AuroraHomeSheet(
    model: AppModel,
    height: Dp,
    minHeight: Dp,
    maxHeight: Dp,
    expanded: Boolean,
    onHeightDelta: (Float) -> Unit,
    onSettle: (Float) -> Unit,
    onToggleExpand: (Boolean) -> Unit,
    onSearchArea: () -> Unit,
) {
    val dark = LocalDark.current
    val s = AppSettings
    val shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val favorites = remember(s.home, s.work, s.saved) {
        buildList {
            s.home?.let { add(Triple(it, Icons.Filled.Home, listOf(Color(0xFF2470F0), Color(0xFF573DD9)))) }
            s.work?.let { add(Triple(it, Icons.Filled.Work, listOf(Color(0xFF148FB8), Color(0xFF0D57A3)))) }
            s.saved.take(8).forEachIndexed { i, p ->
                if (none { it.first.id == p.id }) {
                    val palette = when (i % 3) {
                        0 -> listOf(Color(0xFF3373E0), Color(0xFF1F428A))
                        1 -> listOf(Color(0xFF7A42D6), Color(0xFF3D247A))
                        else -> listOf(Color(0xFF1C9466), Color(0xFF125C40))
                    }
                    add(Triple(p, Icons.Filled.Bookmark, palette))
                }
            }
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .height(height)
            .shadow(if (dark) 16.dp else 12.dp, shape)
            .auroraPanel(shape)
    ) {
        // Dedicated drag handle area so sheet drag never collides with horizontal carousels or map.
        Box(
            Modifier
                .fillMaxWidth()
                .height(28.dp)
                .draggable(
                    state = rememberDraggableState { onHeightDelta(it) },
                    orientation = Orientation.Vertical,
                    onDragStopped = { onSettle(it) },
                )
                .clickable { onToggleExpand(!expanded) }
                .semantics {
                    contentDescription = if (expanded) "Collapse home panel" else "Expand home panel"
                    customActions = listOf(
                        CustomAccessibilityAction("Expand") { onToggleExpand(true); true },
                        CustomAccessibilityAction("Collapse") { onToggleExpand(false); true },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(40.dp, 4.dp).clip(CircleShape).background(secondaryText.copy(alpha = 0.45f)))
        }

        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (!expanded) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .clickable { onToggleExpand(true) }
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Icons.Filled.Star, null, tint = Aurora.favoritePink(dark), modifier = Modifier.size(19.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Favorites and recents", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1)
                        Text("Open saved places, or search this area", fontSize = 12.sp, color = secondaryText, maxLines = 1)
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = secondaryText, modifier = Modifier.size(18.dp))
                }
            } else {
            // Favorite places header + carousel
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.FavoriteBorder, null, tint = Aurora.favoritePink(dark), modifier = Modifier.size(20.dp))
                    Text("Favorite places", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = primaryText, modifier = Modifier.weight(1f))
                    Row(
                        Modifier
                            .heightIn(min = 36.dp)
                            .clip(CircleShape)
                            .clickable { model.tab = AppTab.SAVED }
                            .padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text("See all", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Aurora.accent(dark))
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Aurora.accent(dark), modifier = Modifier.size(18.dp))
                    }
                }
                if (favorites.isEmpty()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .auroraCard(RoundedCornerShape(16.dp))
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(Modifier.size(38.dp).clip(CircleShape).background(Aurora.favoritePink(dark).copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Star, null, tint = Aurora.favoritePink(dark), modifier = Modifier.size(20.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text("No saved places yet", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = primaryText)
                            Text("Set Home, Work or save favorites for one-tap routes.", fontSize = 13.sp, color = secondaryText, maxLines = 2)
                        }
                        Text(
                            "Set",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = Aurora.accent(dark),
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Vela.tonal(dark))
                                .clickable { model.picking = PickKind.HOME }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        )
                    }
                } else {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        favorites.forEach { (place, icon, colors) ->
                            val dist = model.userLatLng?.let { Fmt.distance(it.distanceTo(place.location)) }
                            Box(
                                Modifier
                                    .size(width = 118.dp, height = 96.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Brush.linearGradient(colors))
                                    .border(0.75.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(16.dp))
                                    .clickable { model.openSaved(place) }
                            ) {
                                Icon(icon, null, tint = Color.White.copy(alpha = 0.26f), modifier = Modifier.padding(10.dp).size(30.dp))
                                Box(
                                    Modifier
                                        .fillMaxSize()
                                        .background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.65f)))
                                )
                                Box(
                                    Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(7.dp)
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(Aurora.pinPink),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Filled.Star, null, tint = Color.White, modifier = Modifier.size(12.dp))
                                }
                                Column(
                                    Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                ) {
                                    Text(place.name, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 15.sp)
                                    if (dist != null) Text(dist, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color.White.copy(alpha = 0.86f), maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }

            // Recent places section
            if (s.recentPlaces.isNotEmpty() || s.recents.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.Schedule, null, tint = secondaryText, modifier = Modifier.size(18.dp))
                        Text("Recent places", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = primaryText, modifier = Modifier.weight(1f))
                    }
                    s.recentPlaces.take(3).forEach { p ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .auroraCard(RoundedCornerShape(16.dp))
                                .clickable { model.openSuggestion(p) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(Modifier.size(34.dp).clip(CircleShape).background(Vela.tonal(dark)), contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.Place, null, tint = Aurora.accent(dark), modifier = Modifier.size(18.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(p.name, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                (p.address ?: p.category)?.let {
                                    Text(it, fontSize = 13.sp, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = secondaryText, modifier = Modifier.size(18.dp))
                        }
                    }
                    if (s.recentPlaces.isEmpty()) {
                        s.recents.take(2).forEach { q ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .auroraCard(RoundedCornerShape(16.dp))
                                    .clickable { model.search(q) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(Icons.Filled.Search, null, tint = secondaryText, modifier = Modifier.size(18.dp))
                                Text(q, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = secondaryText, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }

            // "Search this area" Aurora pill footer (R01)
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.horizontalGradient(
                            if (dark) listOf(Color(0xFF1C355C), Color(0xFF263064))
                            else listOf(Color(0xFFE8F0FF), Color(0xFFEDE6FD))
                        )
                    )
                    .border(1.dp, Aurora.border(dark), CircleShape)
                    .clickable(onClick = onSearchArea)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Icons.Filled.Search, null, tint = Aurora.accent(dark), modifier = Modifier.size(20.dp))
                Text("Search this area", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Aurora.accent(dark), modifier = Modifier.weight(1f))
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = secondaryText, modifier = Modifier.size(18.dp))
            }
        }
        }
    }
}

/** Category filter pill row below search bar when viewing results or place detail (R05/R06). */
@Composable
private fun QuickCategoryChipRow(model: AppModel) {
    val dark = LocalDark.current
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Category.all.take(6).forEach { cat ->
            val active = model.resultsTitle.equals(cat.label, ignoreCase = true) || model.query.equals(cat.query, ignoreCase = true)
            Row(
                Modifier
                    .heightIn(min = 40.dp)
                    .clip(CircleShape)
                    .then(
                        if (active) Modifier.background(Aurora.ctaGradient)
                        else Modifier.glass(CircleShape)
                    )
                    .clickable { model.search(cat.query, title = cat.label) }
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
        MapFab(Icons.Filled.MoreHoriz) { menu = true }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem(
                text = { Text("Layers") },
                leadingIcon = { Icon(Icons.Outlined.Layers, null) },
                onClick = { menu = false; model.showLayers = true },
            )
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
 * Aurora Search Capsule (R01 light white capsule, R05/R06/R10 dark & active Aurora blue gradient capsule).
 */
@Composable
fun SearchBar(model: AppModel, focused: Boolean, onFocus: (Boolean) -> Unit, unfocus: () -> Unit) {
    val dark = LocalDark.current
    val requester = remember { FocusRequester() }
    LaunchedEffect(focused) { if (focused) runCatching { requester.requestFocus() } }
    var listening by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { Dictation.stop() } }

    val gradientLook = dark || focused || model.results.isNotEmpty() || model.selected != null
    val fg = if (gradientLook) Color.White else Aurora.textPrimary(false)
    val hint = if (gradientLook) Color.White.copy(alpha = 0.80f) else Aurora.textSecondary(false)

    Row(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .shadow(if (gradientLook) 10.dp else 6.dp, CircleShape, ambientColor = Aurora.ctaMid.copy(alpha = 0.28f))
            .clip(CircleShape)
            .then(
                if (gradientLook) Modifier
                    .background(Aurora.searchDarkGradient)
                    .border(1.dp, Color.White.copy(alpha = if (dark) 0.30f else 0.22f), CircleShape)
                else Modifier
                    .background(Color.White.copy(alpha = 0.96f))
                    .border(1.dp, Aurora.border(false), CircleShape)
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
                Text(if (listening) "Listening\u2026" else "Search places, addresses…", fontSize = 17.sp, fontWeight = FontWeight.Medium, color = hint, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            else -> Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .tap {
                        unfocus()
                        if (listening) { Dictation.stop(); listening = false }
                        else if (!Dictation.available()) {
                            model.notice = if (isIos) "Voice search isn't available right now. Type where you're going instead."
                            else "Voice search needs a speech app on this phone. Type where you're going instead."
                        } else {
                            listening = true
                            Dictation.listen { text ->
                                listening = false
                                if (!text.isNullOrBlank()) { model.query = text; model.search(text) }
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
            .heightIn(max = 520.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Colorful horizontal category tile strip matching Reference R10/R05.
        if (model.query.isEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Category.all.take(6).forEachIndexed { idx, cat ->
                    val tint = categoryTint(idx)
                    Column(
                        Modifier
                            .width(78.dp)
                            .heightIn(min = 84.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (dark) Aurora.darkPanel.copy(alpha = 0.94f) else Color.White.copy(alpha = 0.96f))
                            .border(1.dp, Aurora.border(dark), RoundedCornerShape(18.dp))
                            .clickable { done(); model.search(cat.query, title = cat.label) }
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
                .auroraPanel(RoundedCornerShape(22.dp))
                .padding(vertical = 8.dp)
        ) {
            val sug = model.suggestions
            if (model.query.isNotEmpty() && !(sug.places.isEmpty() && sug.queries.isEmpty())) {
                sug.places.take(6).forEach { p ->
                    IconRow(Icons.Filled.Place, p.name, p.address, p.distanceMeters?.let { Fmt.distance(it) }, height = 54.dp) { done(); model.openSuggestion(p) }
                }
                sug.queries.take(5).forEach { q -> IconRow(Icons.Filled.Search, q) { done(); model.search(q) } }
            } else {
                if (copiedLink) {
                    Row(
                        Modifier.fillMaxWidth().height(50.dp).padding(horizontal = 16.dp),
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
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 10.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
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
                Text("Explore nearby", fontSize = KType.subheadline, fontWeight = FontWeight.Bold, color = secondaryText,
                    modifier = Modifier.padding(horizontal = 16.dp).padding(top = 12.dp, bottom = 4.dp))
                Category.all.forEach { c -> IconRow(c.icon, c.label) { done(); model.search(c.query, title = c.label) } }
            }
        }
    }
}

/**
 * The two-finger distance result: A, B, air distance. It owns its overlay and never changes a
 * route, an alert, a saved place or the GPS. Kept after the fingers lift, until closed.
 */
@Composable
fun MapMeasurePanel(model: AppModel, m: MapMeasure) {    val dark = LocalDark.current
    Box(Modifier.fillMaxSize().padding(bottom = 92.dp), contentAlignment = Alignment.BottomCenter) {
        Row(Modifier.padding(horizontal = 12.dp).fillMaxWidth().glass(RoundedCornerShape(22.dp)).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Air distance", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = secondaryText)
                Text(Fmt.distance(m.meters), fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, color = primaryText, maxLines = 1)
                Text("A → B · straight line, no routing", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = secondaryText, maxLines = 1)
            }
            Text("Change B", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Vela.accentText(dark),
                modifier = Modifier.tap { model.changeMeasureB() }.padding(6.dp))
            Box(Modifier.size(44.dp).clip(CircleShape).background(Vela.chip(dark)).tap { Phone.copy(Fmt.distance(m.meters)) }, contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.ContentCopy, "Copy distance", tint = primaryText, modifier = Modifier.size(20.dp))
            }
            Box(Modifier.size(44.dp).clip(CircleShape).background(Vela.chip(dark)).tap { model.measure = null }, contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Close, "End measurement", tint = primaryText, modifier = Modifier.size(22.dp))
            }
        }
    }
}

/** Sequential measurement: A came from a place, now tap B on the map. */
@Composable
fun MapMeasureHint(model: AppModel) {
    val dark = LocalDark.current
    Box(Modifier.fillMaxSize().statusBarsPadding(), contentAlignment = Alignment.TopCenter) {
        Row(Modifier.padding(top = 74.dp, start = 12.dp, end = 12.dp).glass(RoundedCornerShape(20.dp)).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Filled.Straighten, null, tint = Aurora.accent(dark), modifier = Modifier.size(22.dp))
            Text("Tap the second point to measure", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = primaryText, modifier = Modifier.weight(1f))
            Text("Cancel", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Vela.accentText(dark), modifier = Modifier.tap { model.cancelMeasure() }.padding(6.dp))
        }
    }
}
