@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.kite.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.*
import app.kite.core.*
import kotlinx.coroutines.delay
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/** A tap target with no ripple flash, for rows that change color themselves. */
fun Modifier.tap(onClick: () -> Unit): Modifier = this.clickable(onClick = onClick)

/**
 * The one sheet grabber, in the same pill and place on every dismissible sheet:
 * centred at the top edge, exactly as [BottomSheet] draws it. Modal sheets use it as
 * their `dragHandle` so a swipeable sheet never hides the affordance it depends on.
 */
@Composable
fun AuroraSheetGrabber() {
    Box(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 8.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(40.dp, 4.dp).clip(CircleShape).background(secondaryText.copy(alpha = 0.48f)))
    }
}

/**
 * Kite's draggable bottom sheet: minimum, peek, half and full heights. The handle tracks the
 * finger from the height actually on screen; the body is revealed and clipped from that live
 * height. A list scrolls first, and only at its top does a downward pull bring the panel down.
 */
@Composable
fun BottomSheet(
    detent: SheetDetent,
    onDetent: (SheetDetent) -> Unit,
    containerHeight: Dp,
    /** Stable panel-context key ("directions:…", "results", "place:<id>"). Switching keys resets
     *  drag/scroll/reveal state only; AppModel owns the detent. The same key keeps intentional
     *  restoration (e.g. Results list scroll). Empty = unkeyed (no reset policy). */
    panelKey: String = "",
    peekHeight: Dp = 230.dp,
    /** Handle plus the one key action; always above the safe area. */
    minimumHeight: Dp = 96.dp,
    /** Room kept clear above the sheet at full height (the directions from/to card). */
    topClearance: Dp = 0.dp,
    minimumAction: (@Composable () -> Unit)? = null,
    fixedAction: (@Composable () -> Unit)? = null,
    onPeekMeasured: ((Dp) -> Unit)? = null,
    /** B1: live sheet height as a fraction of FULL (0..1), for chrome-overlap policies. */
    onLiveFraction: ((Float) -> Unit)? = null,
    header: @Composable ColumnScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val dark = LocalDark.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val navInset = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
    // Layout inputs are frozen for one finger gesture: a card measured or a payload that arrives
    // mid-drag must not change the detent or the panel height under the finger.
    var layoutMinimum by remember { mutableStateOf(minimumHeight) }
    var layoutPeek by remember { mutableStateOf(peekHeight) }
    var layoutTopClearance by remember { mutableStateOf(topClearance) }
    var drag by remember(panelKey) { mutableFloatStateOf(0f) }
    var dragging by remember(panelKey) { mutableStateOf(false) }
    var dragEffective by remember(panelKey) { mutableStateOf<SheetDetent?>(null) }
    LaunchedEffect(containerHeight, detent, peekHeight, topClearance, minimumHeight, dragging) {
        if (!dragging) {
            layoutMinimum = minimumHeight
            layoutPeek = peekHeight
            layoutTopClearance = topClearance
        }
    }
    // Panel-context switch: keyed drag/scroll/reveal state (here and below) resets with the
    // key, but the DETENT is deliberately NOT reset here: AppModel owns the intentional
    // starting detent on every transition (openDirections PEEK, showTransit HALF, select HALF,
    // stale FULL/MINIMUM reset on destination/origin/mode changes). Blindly forcing PEEK here
    // would fight those choices. The same key keeps intentional restoration (e.g. Results
    // list scroll position).
    // Natural (UNCLAMPED) measured heights: grabber + header content, and the fixed action.
    // The header is measured inside its scroll viewport (or through an unclamped layout pass
    // when there is no scroll viewport) and the fixed action through an unclamped layout
    // pass below. Measuring a height AFTER the panel clamped it — the old behaviour — hands
    // back a thin clipped strip and locks in a too-short PEEK on first open.
    var contentHeight by remember(panelKey) { mutableIntStateOf(0) }
    var actionHeight by remember(panelKey) { mutableIntStateOf(0) }
    // Frozen for one finger gesture: an async payload arriving mid-drag updates the live
    // measurements but must not move detent heights under the finger. Recomputed as soon as
    // the finger lifts, and on every async content change while not dragging.
    var frozenContentHeight by remember(panelKey) { mutableIntStateOf(0) }
    var frozenActionHeight by remember(panelKey) { mutableIntStateOf(0) }
    LaunchedEffect(contentHeight, actionHeight, dragging) {
        if (!dragging) {
            frozenContentHeight = contentHeight
            frozenActionHeight = actionHeight
        }
    }
    val floatingMargin = 8.dp
    // One pure calculation (FirstOpenLayout, unit-tested in :core) drives every detent height:
    // PEEK >= natural header + fixed action, HALF never below PEEK (with or without a fixed
    // action), and safe-area/floating-margin accounting that cannot overflow the container.
    val detentsDp = FirstOpenLayout.detents(
        containerDp = containerHeight.value,
        navInsetDp = navInset.value,
        floatingMarginDp = floatingMargin.value,
        topClearanceDp = layoutTopClearance.value,
        minimumDp = layoutMinimum.value,
        layoutPeekDp = layoutPeek.value,
        headerNaturalDp = with(density) { frozenContentHeight.toDp().value },
        actionNaturalDp = with(density) { frozenActionHeight.toDp().value },
        hasFixedAction = fixedAction != null,
    )
    val fullHeight = detentsDp.full.dp
    SideEffect { onPeekMeasured?.invoke((detentsDp.peek + navInset.value + floatingMargin.value).dp) }
    fun rawHeight(d: SheetDetent): Float = with(density) {
        when (d) {
            SheetDetent.MINIMUM -> detentsDp.minimum
            SheetDetent.PEEK -> detentsDp.peek
            SheetDetent.HALF -> detentsDp.half
            SheetDetent.FULL -> detentsDp.full
        }.dp.toPx()
    }
    val gapPx = with(density) { 24.dp.toPx() }
    val allDetents = SheetDetent.entries.sortedBy { rawHeight(it) }
    val rawHeights = allDetents.map { rawHeight(it) }
    val usable = remember(allDetents, rawHeights, gapPx) {
        PanelDetents.distinctIndices(rawHeights, gapPx).map { allDetents[it] }
    }
    val effective = if (detent in usable) detent else {
        val target = rawHeight(detent)
        usable[PanelDetents.nearestIndex(usable.map { rawHeight(it) }, target)]
    }
    // A target change from outside (an async result) waits until the finger is up; the gesture
    // owns the height it started with.
    val activeDetent = if (dragging) dragEffective ?: effective else effective
    val target = rawHeight(activeDetent) - drag
    // Reduce Motion: detent changes land without spring travel (drag itself stays direct).
    val reduceMotion = reduceMotionEnabled()
    val animated by animateFloatAsState(target, if (dragging) spring(stiffness = Spring.StiffnessHigh * 4) else
        if (reduceMotion) snap() else spring(dampingRatio = 0.85f, stiffness = 380f), label = "sheet")
    val animatedNow by rememberUpdatedState(animated)
    val top = with(density) { fullHeight.toPx() }
    val current = (if (dragging) target else animated)
        .coerceIn(rawHeight(usable.firstOrNull() ?: SheetDetent.MINIMUM) * 0.8f, top)
    SideEffect { onLiveFraction?.invoke(if (top > 0f) (current / top).coerceIn(0f, 1f) else 0f) }

    /** Start a drag from the frame on screen, even when it interrupted a spring animation. */
    fun beginDrag() {
        if (!dragging) {
            dragEffective = effective
            drag = rawHeight(effective) - animatedNow
            dragging = true
        }
    }

    fun settle(velocity: Float) {
        val active = dragEffective ?: effective
        val end = rawHeight(active) - drag - velocity * 0.18f
        val heights = usable.map { rawHeight(it) }
        val best = usable[PanelDetents.nearestIndex(heights, end)]
        if (best != detent) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        dragging = false
        drag = 0f
        dragEffective = null
        onDetent(best)
    }

    val connection = remember(effective, usable, rawHeights) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                // The list owns the first drag in every band. The sheet only takes a downward drag
                // after the list is already at its top, via onPostScroll below.
                return Offset.Zero
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                // A downward pull the list did not use means it is at its top: bring the panel
                // down. An upward pull it did not use means the list is already at its end: let
                // the panel grow. Anything the list used stays in the list.
                if (available.y != 0f && source == NestedScrollSource.UserInput) {
                    beginDrag()
                    drag += available.y
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }
            override suspend fun onPreFling(available: Velocity): Velocity {
                if (dragging) { settle(available.y); return available }
                return Velocity.Zero
            }
            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (dragging) settle(available.y)
                return Velocity.Zero
            }
        }
    }

    val floating = activeDetent != SheetDetent.FULL
    val shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp, bottomStart = if (floating) 28.dp else 0.dp, bottomEnd = if (floating) 28.dp else 0.dp)
    // Detent heights are CONTENT heights. The rendered panel adds the bottom safe area inside
    // itself, and the floating bottom margin is rendered OUTSIDE the panel height — the pure
    // panelHeightDp accounts for both so panel + margin never exceed the container (the old
    // minOf(current + navInset, container) let the margin push the panel past the bottom edge
    // and squeezed the content on short/landscape screens).
    val floatingMarginNow = if (floating) floatingMargin else 0.dp
    val panelHeight = FirstOpenLayout.panelHeightDp(
        contentDp = with(density) { current.toDp() }.value,
        navInsetDp = navInset.value,
        floatingMarginDp = floatingMarginNow.value,
        containerDp = containerHeight.value,
    ).dp
    val liveDp = with(density) { current.toDp() }
    val fullDp = with(density) { rawHeight(SheetDetent.FULL).toDp() }
    val reveal = SheetReveal.phase(
        liveHeightDp = liveDp.value,
        minimumDp = layoutMinimum.value,
        peekDp = detentsDp.peek,
        fullDp = fullDp.value,
    )
    val headerDp = with(density) {
        (frozenContentHeight + if (fixedAction == null) 0 else frozenActionHeight).toDp().value
    }
    val bodyAllowed = SheetReveal.showsBody(liveDp.value, layoutMinimum.value)
    // Photo 7 root cause: on a panelKey switch while already above MINIMUM, bodyAllowed
    // stays true so a bodyAllowed-only effect never re-fires and the body stayed hidden
    // forever (empty navy void). Seed from the CURRENT allowance and key the effect by panel.
    var bodyEverShown by remember(panelKey) { mutableStateOf(bodyAllowed) }
    LaunchedEffect(panelKey, bodyAllowed) { if (bodyAllowed) bodyEverShown = true }
    val bodyVisible = bodyEverShown && bodyAllowed
    val bodyViewport = SheetReveal.bodyViewportDp(liveDp.value, headerDp)
    val minimum = SheetReveal.showsMinimumAction(reveal) && minimumAction != null
    // Measure the natural height inside the scroll viewport. The action stays
    // outside it, even in landscape or when the text size grows.
    val headerScroll = remember(panelKey) { ScrollState(0) }
    val scrollHeader = if (fixedAction != null && !minimum) {
        val reserved = with(density) { if (frozenActionHeight > 0) frozenActionHeight.toDp() else 66.dp }
        val details = if (activeDetent == SheetDetent.FULL) minOf(120.dp, liveDp * 0.32f) else 0.dp
        Modifier.heightIn(max = (liveDp - reserved - details).coerceAtLeast(0.dp)).verticalScroll(headerScroll)
    } else Modifier
    Column(
        Modifier
            .padding(horizontal = if (floating) 8.dp else 0.dp)
            .padding(bottom = floatingMarginNow)
            .fillMaxWidth()
            .height(panelHeight)
            .shadow(if (dark) 18.dp else 14.dp, shape)
            .auroraPanel(shape)
            .navigationBarsPadding()
            .nestedScroll(connection)
    ) {
        Column(
            Modifier.fillMaxWidth()
                .draggable(rememberDraggableState { delta -> beginDrag(); drag += delta }, Orientation.Vertical,
                    onDragStarted = { beginDrag() }, onDragStopped = { v -> settle(v) })
                .then(scrollHeader)
                .clipToBounds()
                .then(
                    // With a scroll viewport the header is measured on the inner column below
                    // (measured unbounded inside the scroll area). Without one, measure THIS
                    // header with an unbounded height so contentHeight is its natural height,
                    // then place it clamped to the space the panel has. Writing snapshot state
                    // in the layout phase is safe: equal values do not invalidate.
                    if (fixedAction != null && !minimum) Modifier
                    else Modifier.layout { measurable, constraints ->
                        val placed = measurable.measure(constraints.copy(maxHeight = Constraints.Infinity))
                        if (!minimum && contentHeight != placed.height) contentHeight = placed.height
                        val h = minOf(placed.height, constraints.maxHeight)
                        layout(placed.width, h) { placed.placeRelative(0, 0) }
                    }
                )
                .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) {
                    val i = usable.indexOf(effective)
                    usable.getOrNull(i + 1)?.let { if (it != effective) onDetent(it) }
                }
                .semantics {
                    contentDescription = "Sheet handle"
                    customActions = buildList {
                        val i = usable.indexOf(effective)
                        if (i >= 0 && i < usable.lastIndex) add(CustomAccessibilityAction("Expand") {
                            onDetent(usable[i + 1]); true
                        })
                        if (i > 0) add(CustomAccessibilityAction("Collapse") {
                            onDetent(usable[i - 1]); true
                        })
                    }
                },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                Modifier.fillMaxWidth().then(
                    // Inside the scroll viewport this inner column is measured with unbounded
                    // height, so onSizeChanged reports the header's NATURAL height. (Measuring
                    // the clamped viewport itself was the first-open clipping bug.)
                    if (fixedAction != null && !minimum) Modifier.onSizeChanged { contentHeight = it.height }
                    else Modifier
                )
            ) {
                AuroraSheetGrabber()
                if (SheetReveal.showsMinimumAction(reveal)) {
                    if (minimumAction != null) {
                        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) { minimumAction() }
                    } else {
                        Column(Modifier.fillMaxWidth()) { header() }
                    }
                } else {
                    Column(Modifier.fillMaxWidth()) { header() }
                }
            }
        }
        if (fixedAction != null && !minimum) {
            // Unclamped measurement OUTSIDE the padding: actionHeight must be the action's full
            // footprint (button + 10dp bottom padding), or peek/reserved come up 10dp short and
            // clip the button's bottom edge. Places clamped to the panel's remaining space.
            Box(
                Modifier.fillMaxWidth().layout { measurable, constraints ->
                    val placed = measurable.measure(constraints.copy(maxHeight = Constraints.Infinity))
                    if (actionHeight != placed.height) actionHeight = placed.height
                    val h = minOf(placed.height, constraints.maxHeight)
                    layout(placed.width, h) { placed.placeRelative(0, 0) }
                }.padding(horizontal = 16.dp).padding(bottom = 10.dp)
            ) {
                Box(Modifier.fillMaxWidth()) { fixedAction() }
            }
        }
        // Once the body has been revealed it stays composed at zero height, so collapsing the
        // panel cannot restart a route/photo load. Visibility comes from the live height only.
        if (bodyEverShown) {
            Box(
                Modifier.fillMaxWidth()
                    .then(if (bodyVisible) Modifier.weight(1f) else Modifier.height(0.dp))
                    .clipToBounds()
                    .then(if (!bodyVisible || (bodyViewport < 1f && fixedAction == null)) Modifier.clearAndSetSemantics {} else Modifier)
            ) {
                Column(Modifier.fillMaxSize()) { content() }
            }
        }
    }
}

/**
 * Aurora bottom navigation bar matching Reference R07: Map, Search, Saved places, Settings.
 * Keeps every tab >= 50 dp tall with clear active highlight.
 */
@Composable
fun KiteDock(model: AppModel, modifier: Modifier = Modifier) {
    val dark = LocalDark.current
    val lang = SettingsText.language
    val activeTint = if (dark) Aurora.mintDark else Aurora.lightAccent
    val dockShape = RoundedCornerShape(28.dp)
    Box(
        modifier.navigationBarsPadding().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = 12.dp, vertical = 5.dp).widthIn(max = 540.dp).fillMaxWidth()
            .shadow(if (dark) 14.dp else 9.dp, dockShape)
            .auroraPanel(dockShape)
            .padding(horizontal = 6.dp, vertical = 6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            @Composable
            fun RowScope.item(active: Boolean, icon: ImageVector, title: String, onClick: () -> Unit) {
                val fg = if (active) activeTint else Aurora.textSecondary(dark)
                val pillShape = RoundedCornerShape(22.dp)
                Column(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp)
                        .clip(pillShape)
                        .then(
                            if (active) Modifier
                                .background(activeTint.copy(alpha = if (dark) 0.16f else 0.12f))
                                .border(1.dp, activeTint.copy(alpha = 0.38f), pillShape)
                            else Modifier
                        )
                        .selectable(selected = active, role = Role.Tab, onClick = onClick)
                        .padding(vertical = 5.dp, horizontal = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
                ) {
                    Icon(icon, null, tint = fg, modifier = Modifier.size(22.dp))
                    Text(
                        title,
                        fontSize = 12.sp,
                        lineHeight = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = fg,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    )
                }
            }
            item(model.tab == AppTab.MAP && !model.searchFocused, Icons.Filled.Map, SettingsText.pick("Mapa", "Map", lang)) {
                if (model.tab == AppTab.SETTINGS) model.reloadRoutes()
                model.searchFocused = false
                model.tab = AppTab.MAP
            }
            item(model.tab == AppTab.MAP && model.searchFocused, Icons.Filled.Search, SettingsText.pick("Hledat", "Search", lang)) {
                if (model.tab == AppTab.SETTINGS) model.reloadRoutes()
                model.tab = AppTab.MAP
                model.searchFocused = true
            }
            item(model.tab == AppTab.SAVED, Icons.Filled.Bookmark, SettingsText.pick("Uložené", "Saved", lang)) {
                if (model.tab == AppTab.SETTINGS) model.reloadRoutes()
                model.searchFocused = false
                model.tab = AppTab.SAVED
            }
            item(model.tab == AppTab.SETTINGS, Icons.Filled.Settings, SettingsText.pick("Nastavení", "Settings", lang)) {
                if (model.tab == AppTab.SETTINGS) model.settingsHome++
                model.searchFocused = false
                model.tab = AppTab.SETTINGS
            }
        }
    }
}

@Composable
fun HeatLegend() {
    Row(Modifier.height(28.dp).glass(CircleShape).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(Icons.Filled.LocalFireDepartment, null, tint = Color(0xFF8B5CF6), modifier = Modifier.size(13.dp))
        Text("Police", fontSize = KType.caption2, fontWeight = FontWeight.SemiBold, color = primaryText)
        Box(Modifier.size(54.dp, 6.dp).clip(CircleShape).background(Brush.horizontalGradient(listOf(Color(0xFF3B82F6), Color(0xFF8B5CF6), Color(0xFFE879F9)))))
        Text("often", fontSize = KType.caption2, color = secondaryText)
    }
}

object PoliceRiskColors {
    fun color(l: PoliceRisk.Level) = when (l) {
        PoliceRisk.Level.HIGH -> Color(0xFFDC2626)
        PoliceRisk.Level.MEDIUM -> Color(0xFFF59E0B)
        PoliceRisk.Level.LOW -> Color(0xFF16A34A)
    }
}

fun PoliceRisk.Level.word() = name.lowercase().replaceFirstChar { it.uppercase() }

@Composable
fun PoliceRiskChip(score: Int, label: String = "Police risk") {
    val level = PoliceRisk.level(score)
    val fg = if (level == PoliceRisk.Level.MEDIUM) Color(0xFF1F1300) else Color.White
    Row(Modifier.height(36.dp).clip(CircleShape).background(PoliceRiskColors.color(level)).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Filled.Shield, null, tint = fg, modifier = Modifier.size(17.dp))
        Text("$label: ${level.word()}", color = fg, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

/**
 * Bottom left of the map, with Waze on. One label at most, so the map stays clear: the police risk
 * here, and only when it isn't low. The heat map's key shows for a few seconds after the heat map
 * is switched on, then goes; the count of live reports is on the Layers screen.
 */
@Composable
fun WazeMapChips(model: AppModel) {
    val s = AppSettings
    // Both Waze layers off in Layers: nothing from Waze on the plain map, the risk pill included (Matteo, 2026-11-23).
    if (!s.wazeOn || !(s.wazeOnMap || s.wazeHeatmap)) return
    // The heat map was just switched on: its key is showing.
    var legend by remember { mutableStateOf(false) }
    var heatWas by remember { mutableStateOf(s.wazeHeatmap) }
    if (heatWas != s.wazeHeatmap) { heatWas = s.wazeHeatmap; legend = s.wazeHeatmap }
    // Six seconds once the Layers screen is out of the way, so the key is actually seen.
    LaunchedEffect(legend, model.showLayers) {
        if (legend && !model.showLayers) { kotlinx.coroutines.delay(6000); legend = false }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (legend && s.wazeHeatmap && s.wazePolice) HeatLegend()
        val risk = model.areaRisk
        if (s.policeRisk && risk != null && PoliceRisk.level(risk) != PoliceRisk.Level.LOW) PoliceRiskChip(risk)
    }
}

/** "Carry on to Tesco Portswood?": the trip that was going when Kite closed, back in one tap. */
@Composable
fun ResumeCard(trip: SavedTrip, onGo: () -> Unit, onClose: () -> Unit) {
    val dark = LocalDark.current
    val lang = SettingsText.language
    Column(Modifier.padding(horizontal = 12.dp).fillMaxWidth().glass(RoundedCornerShape(22.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(SettingsText.pick("Pokračovat do", "Carry on to", lang), fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold, color = Vela.muted(dark))
            Text(trip.destination.name, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = primaryText,
                maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 26.sp)
            if (trip.stops.isNotEmpty()) Text(
                SettingsText.pick("přes ", "via ", lang) + trip.stops.joinToString(", ") { it.name },
                fontSize = 15.sp, color = Vela.muted(dark), maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AuroraPrimaryButton(
                SettingsText.pick("Pokračovat", "Resume", lang),
                Icons.Filled.Navigation,
                modifier = Modifier.weight(1f),
                height = 48.dp,
                onClick = onGo,
            )
            PillButton(
                SettingsText.pick("Zahodit", "Dismiss", lang),
                Icons.Filled.Close,
                modifier = Modifier.heightIn(min = 48.dp),
                onClick = onClose,
            )
        }
    }
}

@Composable
fun NoticeBanner(
    text: String,
    /** Optional single action (e.g. "Open Settings") rendered on its own 44dp row below. */
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    dismiss: () -> Unit,
) {
    Column(Modifier.padding(horizontal = 12.dp).fillMaxWidth().glass(RoundedCornerShape(14.dp)).padding(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Outlined.Info, null, tint = secondaryText, modifier = Modifier.size(18.dp))
            Text(text, fontSize = KType.footnote, color = primaryText, modifier = Modifier.weight(1f))
            Box(Modifier.size(44.dp).clickable(onClick = dismiss)
                .semantics { contentDescription = "Dismiss" }, contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Close, null, tint = primaryText, modifier = Modifier.size(18.dp))
            }
        }
        if (actionLabel != null && onAction != null) {
            Box(
                Modifier.align(Alignment.End).heightIn(min = 44.dp).clip(CircleShape).tap(onAction)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(actionLabel, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    color = Aurora.accent(LocalDark.current), maxLines = 1)
            }
        }
    }
}

/** Why the map can't do its job right now: location turned off, or no internet. */
@Composable
fun StatusCards(model: AppModel, offlineShown: Boolean = false, onLocate: () -> Unit = {}) {
    val loc = LocationService
    val fix = loc.last
    // A stable age pulse, independent of fix arrivals. Keying this effect on the fix timestamp
    // restarted the five-second delay on every fix, so the clock never advanced and a fresh fix
    // computed a negative age (which the old resolver treated as stale while the live dot stayed
    // blue). Read the pulse, but always compute from the current monotonic clock.
    var agePulse by remember { mutableLongStateOf(elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(5_000)
            agePulse = elapsedRealtime()
        }
    }
    val age = fix?.let {
        GpsStatusRules.displayAgeMs(maxOf(agePulse, elapsedRealtime()), it.elapsedMs)
    }
    // One decisive state: permission/precision first, then cached/stale, then coarse, then an
    // armed wait. A live browsing fix is not last-known just because a stationary phone is quiet.
    val gps = GpsStatusRules.resolve(
        authorized = loc.authorized,
        denied = loc.denied || DemoScript.step == "locationoff",
        systemOff = loc.systemOff,
        reducedAccuracy = loc.reducedAccuracy,
        hasFix = fix != null,
        ageMs = age,
        accuracyMeters = fix?.accuracy,
        waitingForFreshFix = model.recenterPending,
        liveFix = fix?.fromGps ?: true,
        browsing = true,
    )
    when {
        gps.kind == GpsStatusKind.OFF -> StatusCard(Icons.Filled.LocationOff, Vela.closed, NavText.offTitle,
            NavText.offDetail, NavText.turnOn) { LocationService.openSettings() }
        gps.kind == GpsStatusKind.SYSTEM_OFF -> StatusCard(Icons.Filled.LocationOff, Vela.closed,
            NavText.pick("Poloha je vypnutá", "Location is off"),
            NavText.pick("Zapněte polohu v telefonu, abyste viděli, kde jste, a mohli plánovat.",
                "Turn on Location on this phone to see where you are and get directions."), NavText.turnOn) {
            Phone.openLocationSettings()
        }
        gps.kind == GpsStatusKind.PRECISE_OFF -> StatusCard(Icons.Filled.MyLocation, Color(0xFFF59E0B),
            NavText.preciseOffTitle, NavText.preciseOffDetail, NavText.settings) { LocationService.openSettings() }
        gps.kind == GpsStatusKind.LAST_KNOWN -> StatusCard(Icons.Filled.History, Color(0xFFF59E0B),
            NavText.lastKnownTitle, NavText.lastKnownDetail(gps.waitingForFreshFix), NavText.locate) { onLocate() }
        gps.kind == GpsStatusKind.UNCERTAIN -> StatusCard(Icons.Filled.MyLocation, Color(0xFFF59E0B),
            NavText.uncertainTitle, NavText.uncertainDetail(gps.accuracyMeters?.toInt() ?: 0, gps.waitingForFreshFix),
            NavText.locate) { onLocate() }
        gps.kind == GpsStatusKind.WAITING -> StatusCard(Icons.Filled.MyLocation, Aurora.accent(LocalDark.current),
            NavText.waitingTitle, NavText.waitingDetail, null) {}
        !Connectivity.online && !offlineShown -> StatusCard(Icons.Filled.WifiOff, Color(0xFFF59E0B), "No internet connection",
            "Search, routes and live traffic need one. The map you've already seen still works.", null) {}
    }
}

@Composable
private fun StatusCard(icon: ImageVector, color: Color, title: String, detail: String, button: String?, action: () -> Unit) {
    val dark = LocalDark.current
    Row(Modifier.padding(horizontal = 16.dp).fillMaxWidth().glass(RoundedCornerShape(22.dp)).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = primaryText)
            Text(detail, fontSize = 15.sp, color = Vela.muted(dark))
        }
        if (button != null) {
            Box(Modifier.height(44.dp).clip(CircleShape).background(Vela.accent(dark)).clickable(onClick = action).padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center) {
                Text(button, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Vela.onAccent(dark))
            }
        }
    }
}

/** Red-and-gray needle pointing north. */
@Composable
fun CompassNeedle(heading: Double, onClick: () -> Unit) {
    val gray = secondaryText
    Box(Modifier.size(48.dp).glass(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(9.dp, 25.dp).rotate(-heading.toFloat())) {
            val w = size.width; val h = size.height
            drawPath(Path().apply { moveTo(w / 2, 0f); lineTo(w, h / 2); lineTo(0f, h / 2); close() }, Color(0xFFEA4335))
            drawPath(Path().apply { moveTo(0f, h / 2); lineTo(w, h / 2); lineTo(w / 2, h); close() }, gray)
        }
    }
}

/**
 * The map's view button: "3D", "2D", or a compass needle for north up. It shows the view the map is in
 * now, and a tap goes on to the next one. The needle turns with the map, so it always points north.
 */
@Composable
fun MapLookButton(look: MapLook, heading: Double = 0.0, size: Dp = 52.dp, onClick: () -> Unit) {
    val gray = secondaryText
    Box(Modifier.size(size).glass(CircleShape).clickable(onClick = onClick)
        .semantics { contentDescription = "Map view: ${look.title}" }, contentAlignment = Alignment.Center) {
        when (look) {
            MapLook.TILTED, MapLook.FLAT -> Text(if (look == MapLook.TILTED) "3D" else "2D", fontSize = (size.value * 0.34f).sp,
                fontWeight = FontWeight.Black, color = primaryText)
            MapLook.NORTH -> Box(Modifier.size(size).rotate(-heading.toFloat()), contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(9.dp, 25.dp)) {
                    val w = this.size.width; val h = this.size.height
                    drawPath(Path().apply { moveTo(w / 2, 0f); lineTo(w, h / 2); lineTo(0f, h / 2); close() }, Color(0xFFEA4335))
                    drawPath(Path().apply { moveTo(0f, h / 2); lineTo(w, h / 2); lineTo(w / 2, h); close() }, gray)
                }
                Text("N", fontSize = (size.value * 0.2f).sp, fontWeight = FontWeight.Black, color = Color(0xFFEA4335),
                    modifier = Modifier.offset(y = -size * 0.33f))
            }
        }
    }
}

/** Home, Work or Parking: one tap for directions, or to set it. */
@Composable
fun PlaceTile(model: AppModel, icon: ImageVector, color: Color, title: String, place: Place?, modifier: Modifier = Modifier,
              unset: () -> Unit, go: () -> Unit = {}, pick: PickKind? = null) {
    val dark = LocalDark.current
    var menu by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 74.dp).glass(RoundedCornerShape(22.dp))
                .combinedClickable(onClick = { if (place != null) { go(); model.openDirections(place) } else unset() },
                    onLongClick = { if (place != null) menu = true })
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.size(46.dp).clip(CircleShape).background(if (place == null) Color.Gray else color), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = Color.White, modifier = Modifier.size(22.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 19.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1)
                val d = place?.let { p -> model.userLatLng?.distanceTo(p.location) }
                Text(d?.let { Fmt.distance(it) } ?: if (place == null) "Tap to set" else "Tap to go",
                    fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Vela.muted(dark), maxLines = 1)
            }
        }
        DropdownMenu(menu, { menu = false }) {
            if (title == "Parking") {
                DropdownMenuItem(text = { Text("Clear parking") }, leadingIcon = { Icon(Icons.Filled.Clear, null) },
                    onClick = { menu = false; model.clearParking() })
            } else {
                DropdownMenuItem(text = { Text("Change ${title.lowercase()}") }, leadingIcon = { Icon(Icons.Filled.Edit, null) },
                    onClick = {
                        menu = false
                        model.picking = pick ?: if (title == "Home") PickKind.HOME else PickKind.WORK
                    })
            }
        }
    }
}

/**
 * B2 pinned shortcuts at the top of the search panel: Home, Work, Parking, Fuel, Food, More.
 * Order persists in `quickShortcutOrder`; Edit reveals move controls + Reset. Collapsed shows
 * the first three plus More; expanded shows all in the saved order. Addresses are untouched.
 */
@Composable
fun Shortcuts(model: AppModel, done: () -> Unit) {
    val s = AppSettings
    val lang = SettingsText.language
    var expanded by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val config = s.quickShortcutOrder
    val order = config.order
    fun label(id: QuickShortcutId): String = when (id) {
        QuickShortcutId.HOME -> SettingsText.pick("Domov", "Home", lang)
        QuickShortcutId.WORK -> SettingsText.pick("Práce", "Work", lang)
        QuickShortcutId.PARKING -> SettingsText.pick("Parkování", "Parking", lang)
        QuickShortcutId.FUEL -> SettingsText.pick("Palivo", "Fuel", lang)
        QuickShortcutId.FOOD -> SettingsText.pick("Jídlo", "Food", lang)
        QuickShortcutId.MORE -> SettingsText.pick("Další", "More", lang)
    }
    @Composable
    fun SimpleTile(id: QuickShortcutId, modifier: Modifier = Modifier) {
        val (icon, color, sub) = when (id) {
            QuickShortcutId.FUEL -> Triple(Icons.Filled.LocalGasStation, Color(0xFFB45309),
                SettingsText.pick("Palivo v okolí", "Fuel nearby", lang))
            QuickShortcutId.FOOD -> Triple(Icons.Filled.Restaurant, Color(0xFFBE185D),
                SettingsText.pick("Jídlo v okolí", "Food nearby", lang))
            QuickShortcutId.MORE -> Triple(
                if (expanded) Icons.Filled.UnfoldLess else Icons.Filled.MoreHoriz,
                Color(0xFF475569),
                if (expanded) SettingsText.pick("Zobrazit méně", "Show fewer", lang)
                else SettingsText.pick("Všechny zkratky", "All shortcuts", lang),
            )
            else -> Triple(Icons.Filled.Home, Color.Gray, "")
        }
        Row(
            modifier.heightIn(min = 74.dp).glass(KRadius.card)
                .tap {
                    when (id) {
                        QuickShortcutId.FUEL -> { done(); model.search("fuel") }
                        QuickShortcutId.FOOD -> { done(); model.search("restaurants") }
                        QuickShortcutId.MORE -> expanded = !expanded
                        else -> Unit
                    }
                }
                .padding(horizontal = KSpace.sm),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(KSpace.sm),
        ) {
            Box(Modifier.size(46.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = Color.White, modifier = Modifier.size(22.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(label(id), fontSize = 19.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1)
                Text(sub, fontSize = 15.sp, color = secondaryText, maxLines = 1)
            }
        }
    }
    @Composable
    fun Tile(id: QuickShortcutId, modifier: Modifier = Modifier) {
        when (id) {
            QuickShortcutId.HOME -> PlaceTile(model, Icons.Filled.Home, Vela.routeBlue, label(id), s.home, modifier,
                unset = { done(); model.picking = PickKind.HOME }, go = done, pick = PickKind.HOME)
            QuickShortcutId.WORK -> PlaceTile(model, Icons.Filled.Work, Color(0xFF8B5CF6), label(id), s.work, modifier,
                unset = { done(); model.picking = PickKind.WORK }, go = done, pick = PickKind.WORK)
            QuickShortcutId.PARKING -> PlaceTile(model, Icons.Filled.LocalParking, Color(0xFF0F766E), label(id), s.parking, modifier,
                unset = { done(); model.saveParking() }, go = done)
            else -> SimpleTile(id, modifier)
        }
    }
    val shown = if (expanded) order else {
        val first = order.take(3)
        if (QuickShortcutId.MORE in first) first else first + QuickShortcutId.MORE
    }
    Column(Modifier.padding(horizontal = 14.dp, vertical = KSpace.xs), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        shown.chunked(2).forEach { rowIds ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                rowIds.forEach { id -> Tile(id, Modifier.weight(1f)) }
                if (rowIds.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(KSpace.sm)) {
            Box(
                Modifier.heightIn(min = 44.dp).clip(CircleShape).tap { editing = !editing }.padding(horizontal = KSpace.sm),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (editing) SettingsText.pick("Hotovo", "Done", lang)
                    else SettingsText.pick("Upravit zkratky", "Edit shortcuts", lang),
                    fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Aurora.accent(LocalDark.current),
                )
            }
            if (editing) {
                Box(
                    Modifier.heightIn(min = 44.dp).clip(CircleShape).tap { s.quickShortcutOrder = QuickShortcuts.resetConfig() }.padding(horizontal = KSpace.sm),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        SettingsText.pick("Obnovit", "Reset", lang),
                        fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Aurora.accent(LocalDark.current),
                    )
                }
            }
        }
        if (editing) {
            order.forEach { id ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(label(id), color = primaryText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Box(Modifier.size(44.dp).clip(CircleShape).tap {
                        s.quickShortcutOrder = QuickShortcuts.move(config, id, -1)
                    }.semantics {
                        contentDescription = SettingsText.pick("Posunout ${label(id)} dřív", "Move ${label(id)} earlier", lang)
                    }, contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.KeyboardArrowUp, null, tint = primaryText, modifier = Modifier.size(22.dp))
                    }
                    Box(Modifier.size(44.dp).clip(CircleShape).tap {
                        s.quickShortcutOrder = QuickShortcuts.move(config, id, 1)
                    }.semantics {
                        contentDescription = SettingsText.pick("Posunout ${label(id)} později", "Move ${label(id)} later", lang)
                    }, contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.KeyboardArrowDown, null, tint = primaryText, modifier = Modifier.size(22.dp))
                    }
                    Box(Modifier.size(44.dp).clip(CircleShape).tap {
                        s.quickShortcutOrder = QuickShortcuts.hide(config, id)
                    }.semantics {
                        contentDescription = SettingsText.pick("Skrýt ${label(id)}", "Hide ${label(id)}", lang)
                    }, contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.VisibilityOff, null, tint = secondaryText, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

/** A simple row with an icon and text, for lists in panels. */
@Composable
fun IconRow(icon: ImageVector, text: String, sub: String? = null, trailing: String? = null, height: Dp = 52.dp,
            onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = height).combinedClickable(onClick = onClick, onLongClick = onLongClick)
        .padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(icon, null, tint = secondaryText, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text(text, color = primaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (sub != null) Text(sub, fontSize = KType.caption, color = secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (trailing != null) Text(trailing, fontSize = KType.caption, color = secondaryText)
    }
}

/**
 * A Dialog that really covers the whole screen. Without this, on phones with a camera hole (Pixel),
 * Android starts the dialog's window below the hole, so its bottom (and any button there) ends up
 * off the screen.
 */
@Composable
expect fun FullScreenDialog(onDismiss: () -> Unit, dismissOnBack: Boolean = true, content: @Composable () -> Unit)

/** Pick a day, then a time, in the phone's own style (12 or 24 hour clock). Gives back the moment picked. */
@Composable
fun DateTimePicker(initial: Long, dismiss: () -> Unit, picked: (Long) -> Unit) {
    val zone = kotlinx.datetime.TimeZone.currentSystemDefault()
    val start = kotlin.time.Instant.fromEpochMilliseconds(initial).toLocalDateTime(zone)
    // The date picker works in UTC days: hand it the local day as a UTC midnight.
    val dayState = rememberDatePickerState(initialSelectedDateMillis = start.date.atStartOfDayIn(kotlinx.datetime.TimeZone.UTC).toEpochMilliseconds())
    val timeState = rememberTimePickerState(start.hour, start.minute, LocalFormat.is24Hour)
    var step by remember { mutableIntStateOf(0) }
    if (step == 0) {
        DatePickerDialog(dismiss, confirmButton = { TextButton({ step = 1 }) { Text("Next") } },
            dismissButton = { TextButton(dismiss) { Text("Cancel") } }) { DatePicker(dayState) }
    } else {
        AlertDialog(dismiss,
            confirmButton = {
                TextButton({
                    val day = dayState.selectedDateMillis?.let { kotlin.time.Instant.fromEpochMilliseconds(it).toLocalDateTime(kotlinx.datetime.TimeZone.UTC).date } ?: start.date
                    picked(kotlinx.datetime.LocalDateTime(day, kotlinx.datetime.LocalTime(timeState.hour, timeState.minute)).toInstant(zone).toEpochMilliseconds())
                }) { Text("Done") }
            },
            dismissButton = { TextButton(dismiss) { Text("Cancel") } },
            text = { TimePicker(timeState) })
    }
}
