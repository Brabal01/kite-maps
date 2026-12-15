@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.kite.ui

import kotlinx.coroutines.IO
import kotlinx.datetime.toLocalDateTime

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.DirectionsBike
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.kite.*
import app.kite.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max

/** Route preview: Aurora top veil + brand + from/to card on top, routes on map, Aurora trip sheet below (R02/R04). */
@Composable
fun DirectionsOverlay(model: AppModel) {
    val density = LocalDensity.current
    var cardHeight by remember { mutableStateOf(160.dp) }
    // D1: ONE stable body scroll state shared with the header. A new plan (destination,
    // origin, or mode change) mints a fresh ScrollState at 0 — full cards on first open.
    val planScrollKey = PlannerHeaderCollapsePolicy.planKey(
        model.directions?.destination?.id,
        model.directions?.origin?.id,
        model.directions?.mode?.name,
    )
    val bodyScroll = remember(planScrollKey) { androidx.compose.foundation.ScrollState(0) }
    val statusTop = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val d = model.directions
        val full = maxHeight
        val safeSides = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
        val maxHeader = ((full - statusTop) * 0.36f).coerceIn(102.dp, 280.dp)
        AuroraTopVeil(height = statusTop + 128.dp)
        Box(Modifier.align(Alignment.BottomCenter).windowInsetsPadding(safeSides).onSizeChanged {
            model.directionsBottomInsetDp = with(density) { it.height.toDp().value }
        }) {
            BottomSheet(model.detent, { model.detent = it }, full, panelKey = "directions:${d?.destination?.id ?: ""}:${if (d?.transit == true) "transit" else d?.mode}", peekHeight = tripPeek(d),
                minimumHeight = 112.dp,
                onPeekMeasured = { model.measurePlanPeek(it.value) },
                fixedAction = when {
                    d?.transit == true && d.pickedTrip != null -> {
                        {
                            val trip = d?.pickedTrip
                            val state = d
                            if (trip != null && state != null) {
                                when {
                                    // H-review: a cancelled service never starts navigation.
                                    trip.cancelled -> AuroraPrimaryButton(
                                        title = NavText.pick("Zrušeno · vyberte jiný", "Cancelled · choose another"),
                                        icon = Icons.Filled.Close,
                                        modifier = Modifier.fillMaxWidth(),
                                        height = 56.dp,
                                        onClick = {
                                            model.notice = NavText.pick(
                                                "Tento spoj je zrušený. Vyberte jiný z nabídky.",
                                                "This service is cancelled. Choose another from the list.",
                                            )
                                        },
                                    )
                                    // H-review: preview trips (fixed origin / reversed) show
                                    // the preview line instead of a Start that cannot run.
                                    state.previewOnly -> PreviewLine(model, state)
                                    else -> AuroraPrimaryButton(
                                        title = NavText.pick("Spustit navigaci", "Start"),
                                        icon = Icons.Filled.NearMe,
                                        modifier = Modifier.fillMaxWidth(),
                                        height = 56.dp,
                                        onClick = { model.startTransitNavigation(trip) },
                                    )
                                }
                            }
                        }
                    }
                    d != null && !d.transit && d.route != null -> {
                        { if (d.previewOnly) PreviewLine(model, d) else GoButton(model) }
                    }
                    else -> null
                },
                topClearance = statusTop + 8.dp + cardHeight + 16.dp,
                minimumAction = {
                    val dir = model.directions
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (dir?.transit == true) "Transit" else "Route", fontSize = 16.sp,
                            fontWeight = FontWeight.Bold, color = primaryText, modifier = Modifier.weight(1f))
                        if (dir?.transit != true && dir?.previewOnly != true) {
                            PillButton("Start", Icons.Filled.Navigation, filled = true) {
                                val trip = dir?.pickedTrip
                                if (dir?.transit == true && trip != null) model.startTransitNavigation(trip)
                                else model.startNavigation()
                            }
                        }
                    }
                },
                header = { TripHeader(model, bodyScroll) }, content = { TripBody(model, bodyScroll) })
        }
        if (d != null) {
            Column(
                Modifier
                    .statusBarsPadding().windowInsetsPadding(safeSides)
                    .padding(top = 8.dp)
                    .heightIn(max = maxHeader)
                    .onSizeChanged {
                        val measured = with(density) { it.height.toDp() }
                        cardHeight = measured
                        model.directionsTopInsetDp = statusTop.value + 8f + measured.value + 16f
                    }.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // H2: no pre-trip Board banner / duplicate Start — the endpoints card stays
                // clean on top and the single Start lives in the sheet's fixed action.
                EndpointsCard(model, d)
            }
            Box(Modifier.statusBarsPadding().windowInsetsPadding(safeSides).padding(top = 8.dp + cardHeight + 12.dp).padding(horizontal = 16.dp).fillMaxWidth(),
                contentAlignment = Alignment.TopCenter) {
                AvoidRoadCard(model, d)
            }
            // The avoid card owns this corner while it is up: no Locate button on top of it.
            val free = full - statusTop - cardHeight - model.directionsBottomInsetDp.dp
            if (free >= 76.dp && model.avoidAsk == null && !model.avoidBusy && (d.avoidNames.isEmpty() || d.mode != TravelMode.DRIVE || d.transit)) {
                Box(Modifier.statusBarsPadding().windowInsetsPadding(safeSides).padding(top = 8.dp + cardHeight + 12.dp).padding(end = 16.dp)
                    .align(Alignment.TopEnd)) {
                    LocateButton(model)
                }
            }
            // C8 junction preview card floats above the (peeked) planner sheet on the map.
            if (model.plannerPreviewIndex != null) {
                Box(
                    Modifier.align(Alignment.BottomCenter).windowInsetsPadding(safeSides)
                        .padding(horizontal = 16.dp)
                        .padding(bottom = model.directionsBottomInsetDp.dp + 12.dp)
                        .fillMaxWidth(),
                ) {
                    PlannerJunctionPreviewCard(model, d)
                }
            }
        }
    }
    // C8: Back first closes a junction preview (restoring detent/camera/selection);
    // only a second Back leaves the planner.
    androidx.compose.ui.backhandler.BackHandler {
        if (model.plannerPreviewIndex != null) model.closePlannerJunctionPreview() else model.closeDirections()
    }
}

@Composable
fun EndpointsCard(model: AppModel, state: DirectionsState) {
    val dark = LocalDark.current
    if (state.stops.isEmpty() && state.origin == null) { SlimEndpoints(model, state); return }
    val keyboard = LocalSoftwareKeyboardController.current
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // C2: at 320–430pt a long place name gets a second line instead of an unreadable ellipsis.
        val nameLines = PlannerLayout.endpointNameLines((maxWidth - KSpace.md * 2).value, fontScale)
        Row(Modifier.padding(horizontal = KSpace.md).fillMaxWidth().glass(KRadius.panel).padding(start = 6.dp, end = 10.dp, top = KSpace.xs, bottom = KSpace.xs),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(48.dp).clip(CircleShape).tap { model.closeDirections() }, contentAlignment = Alignment.Center) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = primaryText, modifier = Modifier.size(26.dp))
            }
            Column(Modifier.weight(1f)) {
                if (state.reversed) DestinationRow(model, state, "From ${state.destination.name}", nameLines) else OriginRow(model, state, nameLines)
                state.stops.forEachIndexed { i, stop ->
                    HorizontalDivider(Modifier.padding(start = 30.dp))
                    Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.size(21.dp).clip(CircleShape).background(Aurora.ctaMid), contentAlignment = Alignment.Center) {
                            Text("${i + 1}", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        }
                        Text(stop.name, fontSize = KType.body, fontWeight = FontWeight.Medium, color = primaryText, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Box(Modifier.size(44.dp).clip(CircleShape).tap { model.removeStop(i) },
                            contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Close, NavText.removeStop, tint = secondaryText, modifier = Modifier.size(20.dp))
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(start = 30.dp))
                if (state.reversed) DestinationRow(model, state, "Your location", nameLines)
                else DestinationRow(model, state, state.destination.name, nameLines)
                if (!state.transit && state.stops.size < 8) {
                    HorizontalDivider(Modifier.padding(start = 30.dp))
                    Row(Modifier.fillMaxWidth().height(44.dp).tap { keyboard?.hide(); model.addingStop = true }, verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Filled.Add, null, tint = Vela.accentText(dark), modifier = Modifier.size(18.dp))
                        Text("Add stop", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Vela.accentText(dark))
                    }
                }
            }
            Box(Modifier.size(48.dp).clip(CircleShape).background(Vela.chip(dark)).tap { keyboard?.hide(); model.reverseDirections() }, contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.SwapVert, "Swap start and end", tint = primaryText, modifier = Modifier.size(24.dp))
            }
        }
    }
}

/**
 * The plain trip (from where you are, no stops) in one slim row, so most of the screen is map
 * (route screen "A · Map first", Matteo 2026-11-22). Tap the names to start from somewhere else;
 * with a stop or another start, the full box comes back so each can be changed or removed.
 */
@Composable
private fun SlimEndpoints(model: AppModel, state: DirectionsState) {
    val dark = LocalDark.current
    val keyboard = LocalSoftwareKeyboardController.current
    val fontScale = LocalDensity.current.fontScale
    val fromValue = when {
        state.reversed -> state.destination.name
        state.origin != null -> state.origin.name
        else -> NavText.pick("Moje poloha", "Your location")
    }
    val toValue = if (state.reversed) NavText.pick("Moje poloha", "Your location") else state.destination.name
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val nameLines = PlannerLayout.endpointNameLines((maxWidth - KSpace.sm * 2).value, fontScale)
        Row(Modifier.padding(horizontal = KSpace.sm).fillMaxWidth().heightIn(min = 72.dp)
            .auroraPanel(KRadius.sheet).padding(start = KSpace.xxs, end = KSpace.xs, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(48.dp).clip(CircleShape).tap { model.closeDirections() }, contentAlignment = Alignment.Center) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = primaryText, modifier = Modifier.size(26.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Column(Modifier.fillMaxWidth().heightIn(min = 44.dp).tap {
                    keyboard?.hide()
                    if (state.reversed) model.pickingDestination = true else model.pickingOrigin = true
                }, verticalArrangement = Arrangement.Center) {
                    Text(NavText.pick("Odkud", "From"), fontSize = 12.sp, lineHeight = KType.caption2Line,
                        fontWeight = FontWeight.SemiBold, color = Aurora.accent(dark))
                    Text(fromValue, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = primaryText,
                        maxLines = nameLines, lineHeight = 20.sp, overflow = TextOverflow.Ellipsis)
                }
                Column(Modifier.fillMaxWidth().heightIn(min = 44.dp).tap {
                    keyboard?.hide()
                    model.pickingDestination = true
                }, verticalArrangement = Arrangement.Center) {
                    Text(NavText.pick("Kam", "To"), fontSize = 12.sp, lineHeight = KType.caption2Line,
                        fontWeight = FontWeight.SemiBold, color = Aurora.mint(dark))
                    Text(toValue, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = primaryText,
                        maxLines = nameLines, lineHeight = 20.sp, overflow = TextOverflow.Ellipsis)
                }
            }
            if (!state.transit) {
                Box(Modifier.size(44.dp).clip(CircleShape).tap { keyboard?.hide(); model.addingStop = true }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Add, "Add stop", tint = Vela.accentText(dark), modifier = Modifier.size(24.dp))
                }
            }
            Box(Modifier.size(44.dp).clip(CircleShape).background(Vela.chip(dark)).tap { keyboard?.hide(); model.reverseDirections() }, contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.SwapVert, "Swap start and end", tint = primaryText, modifier = Modifier.size(24.dp))
            }
        }
    }
}

/**
 * "Your location", or the place picked to start from instead: tap to pick one (GitHub #55),
 * ✕ to go back to where you are.
 */
@Composable
private fun OriginRow(model: AppModel, state: DirectionsState, nameLines: Int = 1) {
    val keyboard = LocalSoftwareKeyboardController.current
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(if (state.origin == null) Icons.Filled.MyLocation else Icons.Outlined.Circle, null,
            tint = if (state.reversed) Vela.closed else Vela.tealLight, modifier = Modifier.size(18.dp))
        Text(state.origin?.name ?: "Your location", fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = primaryText,
            maxLines = nameLines, lineHeight = 22.sp, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).tap { keyboard?.hide(); model.pickingOrigin = true })
        if (state.origin != null) {
            Box(Modifier.size(44.dp).clip(CircleShape).tap { model.setOrigin(null) },
                contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Close, "Start from your location", tint = secondaryText, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun DestinationRow(model: AppModel, state: DirectionsState, label: String, nameLines: Int = 1) {
    val keyboard = LocalSoftwareKeyboardController.current
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Filled.Place, null, tint = Aurora.pinPink, modifier = Modifier.size(18.dp))
        Text(label, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = primaryText,
            maxLines = nameLines, lineHeight = 22.sp, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).tap { keyboard?.hide(); model.pickingDestination = true })
    }
}

/**
 * Tap the route to avoid a road (GitHub idea, 0.7.17): "Avoid Bassett Avenue?", then while it looks
 * for a way round, then "Avoiding Bassett Avenue" with Undo. Small, under the from/to box.
 */
@Composable
fun AvoidRoadCard(model: AppModel, state: DirectionsState) {
    val dark = LocalDark.current
    val ask = model.avoidAsk
    when {
        ask != null -> Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).glass(RoundedCornerShape(27.dp)).padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Filled.Block, null, tint = Vela.closed, modifier = Modifier.size(22.dp))
            // Two lines rather than a cut-off name ("Avoid Russell Boule…").
            Text("Avoid ${ask.road ?: "this road"}?", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 2, lineHeight = 20.sp,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Box(Modifier.heightIn(min = 44.dp).tap { model.avoidAsk = null }.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text("Cancel", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = secondaryText)
            }
            Box(Modifier.heightIn(min = 44.dp).clip(CircleShape).background(Vela.accent(dark)).tap { model.avoidRoad() }.padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center) {
                Text("Avoid", fontSize = 17.sp, fontWeight = FontWeight.ExtraBold, color = Vela.onAccent(dark))
            }
        }
        model.avoidBusy -> Row(Modifier.height(46.dp).glass(CircleShape).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Text("Finding a way round…", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = primaryText)
        }
        state.avoidNames.isNotEmpty() && state.mode == TravelMode.DRIVE && !state.transit -> Row(Modifier.height(44.dp).glass(CircleShape).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Filled.Block, null, tint = Vela.closed, modifier = Modifier.size(18.dp))
            Text("Avoiding ${avoidNames(state.avoidNames)}", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = primaryText,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Box(Modifier.heightIn(min = 44.dp).tap { model.undoAvoid() }.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text("Undo", fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, color = Vela.accentText(dark))
            }
        }
    }
}

fun avoidNames(list: List<String>): String {
    val seen = list.distinct()
    return if (seen.size <= 2) seen.joinToString(" and ") else "${seen[0]} and ${seen.size - 1} more"
}

fun delayColor(r: Route, dark: Boolean): Color = when (r.delayLevel) {
    2 -> if (dark) Vela.closedDark else Vela.closed
    1 -> Color(0xFFE37400)
    else -> Vela.accentText(dark)
}

/** The route's actual provider, so a fallback is visible instead of silently changing data. */
fun routeSourceLabel(r: Route): String = when (r.source) {
    // Stage B: the drawn shape is Apple's; the words may be verified Valhalla guidance,
    // or complete Apple steps when verification failed closed. Either way it is shown.
    "apple" -> when {
        r.guidanceSource == "valhalla" -> "Apple Maps · Valhalla guidance"
        r.guidanceFallbackReason != null -> "Apple Maps · Apple guidance"
        else -> "Apple Maps"
    }
    // Stage B bundle: the whole route is Valhalla's, drawn on the Apple basemap.
    "valhalla" -> if (r.guidanceBundle) "Valhalla · on Apple Maps" else "Valhalla"
    "google" -> "Google"
    "osm" -> "OSRM"
    else -> r.source
}


/** The place shuts before, or just as, this trip gets there. */
fun closingWarning(d: DirectionsState): ClosingCheck.Warning? {
    val r = d.route ?: return null
    if (d.transit || d.previewOnly) return null
    // C7: a scheduled trip is judged at its scheduled arrival (duration + dwell included),
    // not at "leave now + duration". Leave-now keeps the original now-based check exactly.
    if (!d.schedule.isLeaveNow) {
        val arrival = ScheduleSupport.arrivalMillis(d.schedule, nowMillis(), r.durationSeconds, d.totalDwellSeconds)
        val at = ScheduleSupport.local(arrival, d.schedule.timeZoneId)
        return ClosingCheck.warning(d.destination.statusText, at.hour * 60 + at.minute, 0.0)
    }
    val now = kotlin.time.Clock.System.now().toLocalDateTime(kotlinx.datetime.TimeZone.currentSystemDefault())
    return ClosingCheck.warning(d.destination.statusText, now.hour * 60 + now.minute, r.durationSeconds)
}

/** How tall the sheet sits at rest, so route preview cards, modes and Start CTA are immediately reachable (R02/R04). */
fun tripPeek(d: DirectionsState?): androidx.compose.ui.unit.Dp {
    val r = d?.route
    return PlannerLayout.tripPeekDp(
        transit = d?.transit == true,
        hasRoute = r != null,
        routeCount = d?.current?.size ?: 0,
        slow = r != null && slowNow(r),
        closesBeforeArrival = d != null && closingWarning(d) != null,
    ).dp
}

@Composable
private fun RouteOptionsButton(model: AppModel) {
    val dark = LocalDark.current
    val s = AppSettings
    var menu by remember { mutableStateOf(false) }
    val d = model.directions
    val mode = d?.mode ?: TravelMode.DRIVE
    val appleAvoid = NativeRouteProviders.apple?.supportsAvoidOptions() == true
    val options = model.routeOptions
    val report = d?.route?.let { RouteOptionSupport.report(options, it.source, it.mode, appleAvoid) }
    val unsupported = (report?.unsupported ?: RouteOptionSupport.unsupported(options, s.routeProvider, mode, appleAvoid))
        .sortedBy { it.ordinal }
    val noticeEngine = report?.engine ?: RouteOptionSupport.engineFor(s.routeProvider)
    Box {
        Box(Modifier.size(48.dp).clip(CircleShape).background(Vela.chip(dark)).tap { menu = true }, contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Tune, "Route options", tint = primaryText, modifier = Modifier.size(22.dp))
        }
        DropdownMenu(menu, { menu = false }) {
            @Composable
            fun toggle(label: String, on: Boolean, set: (Boolean) -> Unit) {
                DropdownMenuItem(
                    text = { Text(label, maxLines = 2) },
                    trailingIcon = { Checkbox(on, null) },
                    onClick = { set(!on); model.reloadRoutes() },
                )
            }
            when (mode) {
                TravelMode.DRIVE -> {
                    toggle(NavText.avoidTolls, s.avoidTolls) { s.avoidTolls = it }
                    toggle(NavText.avoidHighways, s.avoidHighways) { s.avoidHighways = it }
                    toggle(NavText.avoidFerries, s.avoidFerries) { s.avoidFerries = it }
                    toggle(NavText.avoidUnpaved, s.avoidUnpaved) { s.avoidUnpaved = it }
                }
                TravelMode.BIKE -> {
                    toggle(NavText.avoidFerries, s.avoidFerries) { s.avoidFerries = it }
                    toggle(NavText.avoidUnpaved, s.avoidUnpaved) { s.avoidUnpaved = it }
                }
                TravelMode.WALK -> {
                    toggle(NavText.avoidFerries, s.avoidFerries) { s.avoidFerries = it }
                    toggle(NavText.avoidStairs, s.avoidStairs) { s.avoidStairs = it }
                }
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(NavText.fastest) },
                trailingIcon = { if (s.routePreference == RoutePreference.FASTEST) Icon(Icons.Filled.Check, null) },
                onClick = {
                    if (s.routePreference != RoutePreference.FASTEST) {
                        s.routePreference = RoutePreference.FASTEST
                        model.reloadRoutes()
                    }
                    menu = false
                },
            )
            DropdownMenuItem(
                text = { Text(NavText.shortest) },
                trailingIcon = { if (s.routePreference == RoutePreference.SHORTEST) Icon(Icons.Filled.Check, null) },
                onClick = {
                    if (s.routePreference != RoutePreference.SHORTEST) {
                        s.routePreference = RoutePreference.SHORTEST
                        model.reloadRoutes()
                    }
                    menu = false
                },
            )
            if (unsupported.isNotEmpty()) {
                Text(
                    NavText.routeOptionsNotApplied(noticeEngine, unsupported).orEmpty(),
                    fontSize = 12.sp, color = secondaryText, maxLines = 3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** A compact, localized warning when the actual provider could not enforce an active option. */
@Composable
private fun RouteOptionsNotice(model: AppModel, route: Route) {
    val actual = RouteOptionSupport.report(
        options = model.routeOptions,
        source = route.source,
        mode = route.mode,
        appleAvoidOptions = NativeRouteProviders.apple?.supportsAvoidOptions() == true,
    ) ?: return
    if (actual.clean) return
    val text = NavText.routeOptionsNotApplied(
        actual.engine,
        actual.unsupported.sortedBy { it.ordinal },
    ) ?: return
    Row(
        Modifier.fillMaxWidth().glass(RoundedCornerShape(14.dp)).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(Icons.Filled.Warning, null, tint = Color(0xFFB45309), modifier = Modifier.size(18.dp))
        Text(text, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = primaryText, maxLines = 3)
    }
}

@Composable
private fun GoButton(model: AppModel) {
    AuroraPrimaryButton(
        title = NavText.pick("Spustit navigaci", "Start"),
        icon = Icons.Filled.NearMe,
        modifier = Modifier.fillMaxWidth(),
        height = 56.dp,
        onClick = { model.startNavigation() },
    )
}

@Composable
private fun ClosingLine(d: DirectionsState) {
    val w = closingWarning(d) ?: return
    val dark = LocalDark.current
    val red = if (dark) Vela.closedDark else Vela.closed
    Row(Modifier.height(22.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Filled.Schedule, null, tint = red, modifier = Modifier.size(20.dp))
        Text(if (w.before) "Closes at ${w.closes}, before you arrive" else "Closes at ${w.closes}, just after you arrive",
            fontSize = 17.sp, fontWeight = FontWeight.Bold, color = red, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Traffic is worth a mention only when it's slowing this route down. */
fun slowNow(r: Route): Boolean = r.mode == TravelMode.DRIVE && r.trafficSeconds != null && r.delayLevel > 0

/** The picked route, small: its time big, the road it takes, when you'd arrive and how far. */
@Composable
private fun PickedRoute(r: Route) {
    val dark = LocalDark.current
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(Fmt.duration(r.durationSeconds), fontSize = 40.sp, fontWeight = FontWeight.ExtraBold, color = delayColor(r, dark),
                maxLines = 1, lineHeight = 44.sp)
            Text(r.summary?.let { "via $it" } ?: Fmt.distance(r.distanceMeters), fontSize = 17.sp, fontWeight = FontWeight.Medium,
                color = Vela.muted(dark), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (slowNow(r)) Text("+${Fmt.duration(r.durationSeconds - r.typicalSeconds)} traffic", fontSize = 16.sp,
                fontWeight = FontWeight.Bold, color = delayColor(r, dark), maxLines = 1)
        }
        Column(horizontalAlignment = Alignment.End) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(Fmt.arrivalTime(r.durationSeconds), fontSize = 19.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1)
                // "arrive tomorrow" on a trip that runs past midnight.
                Text(Fmt.arrivalDay(r.durationSeconds).let { if (it.isEmpty()) "arrive" else "arrive $it" }, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Vela.muted(dark), maxLines = 1)
            }
            if (r.summary != null) Text(Fmt.distance(r.distanceMeters), fontSize = 15.sp, fontWeight = FontWeight.Medium,
                color = Vela.muted(dark), maxLines = 1)
        }
    }
}

/** How you travel, behind one button next to Go: drive, cycle, walk or public transport, plus the route options. */
@Composable
private fun ModeButton(model: AppModel, d: DirectionsState) {
    val dark = LocalDark.current
    val s = AppSettings
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.heightIn(min = 68.dp).clip(CircleShape).background(Vela.chip(dark)).tap { menu = true }.padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Icon(if (d.transit) Icons.Filled.Tram else modeIcon(d.mode), "How you travel", tint = primaryText, modifier = Modifier.size(28.dp))
            Icon(Icons.Filled.ExpandMore, null, tint = secondaryText, modifier = Modifier.size(22.dp))
        }
        DropdownMenu(menu, { menu = false }) {
            fun time(m: TravelMode) = if (m in d.loading) "…" else d.routes[m]?.firstOrNull()?.let { Fmt.shortDuration(it.durationSeconds) } ?: "–"
            TravelMode.entries.forEach { m ->
                DropdownMenuItem(text = { Text("${modeName(m)} · ${time(m)}") }, leadingIcon = { Icon(modeIcon(m), null) },
                    trailingIcon = { if (!d.transit && m == d.mode) Icon(Icons.Filled.Check, null) },
                    onClick = { menu = false; model.setMode(m) })
            }
            DropdownMenuItem(text = { Text("Public transport" + ((d.pickedTrip ?: d.trips?.firstOrNull())?.let { " · ${Fmt.shortDuration(it.durationSeconds)}" } ?: "")) },
                leadingIcon = { Icon(Icons.Filled.Tram, null) }, trailingIcon = { if (d.transit) Icon(Icons.Filled.Check, null) },
                onClick = { menu = false; model.showTransit() })
            if (!d.transit) {
                HorizontalDivider()
                DropdownMenuItem(text = { Text("Avoid tolls") }, trailingIcon = { Checkbox(s.avoidTolls, null) },
                    onClick = { s.avoidTolls = !s.avoidTolls; model.reloadRoutes() })
                DropdownMenuItem(text = { Text("Avoid ${Fmt.motorways}") }, trailingIcon = { Checkbox(s.avoidHighways, null) },
                    onClick = { s.avoidHighways = !s.avoidHighways; model.reloadRoutes() })
            }
        }
    }
}

fun modeName(m: TravelMode): String = when (m) {
    TravelMode.DRIVE -> NavText.pick("Autem", "Drive")
    TravelMode.BIKE -> NavText.pick("Na kole", "Cycle")
    TravelMode.WALK -> NavText.pick("Pěšky", "Walk")
}

/** Aurora TripHeader matching Reference R02 (mode pills, route variant cards, and Start CTA). */
@Composable
fun TripHeader(model: AppModel, bodyScroll: androidx.compose.foundation.ScrollState) {
    val d = model.directions ?: return
    val dark = LocalDark.current
    val picked = d.route
    if (!d.transit && picked != null) {
        var showAiAsk by remember { mutableStateOf(false) }
        // D1: collapse decision bound directly to the body's real scroll offset (dp).
        val headerDensity = LocalDensity.current
        var headerCollapsed by remember { mutableStateOf(false) }
        SideEffect {
            val offsetDp = with(headerDensity) { bodyScroll.value.toDp().value }
            headerCollapsed = PlannerHeaderCollapsePolicy.isCollapsed(
                offsetDp, headerCollapsed, reduceMotionEnabled(),
            )
        }
        val bestSec = d.current.minOfOrNull { it.durationSeconds } ?: picked.durationSeconds
        val saved = AppSettings.isSaved(d.destination)
        // C4: one comparison model for planning cards and live alternatives. Deltas are always
        // relative to the route picked now; toll evidence is copied, never inferred.
        val comparisons = remember(d.current, d.selected, model.tollInfoById, d.schedule, d.dwells) {
            RouteComparison.planningRows(
                d.current, d.selected, nowMillis(), model.tollInfoById,
                schedule = d.schedule, dwellSeconds = d.totalDwellSeconds,
            ).associateBy { it.routeId }
        }
        // C4: when avoiding tolls, ask the map matcher once per drive route so the comparison has
        // real evidence. A null/unknown answer is never turned into "no tolls".
        val avoidTolls = AppSettings.avoidTolls
        LaunchedEffect(avoidTolls, d.current.map { it.id }) {
            if (!avoidTolls) return@LaunchedEffect
            d.current
                .filter { it.mode == TravelMode.DRIVE && model.tollInfoFor(it.id).evidence == TollEvidence.UNKNOWN }
                .take(3)
                .forEach { route ->
                    val names = withContext(Dispatchers.IO) { Valhalla.tolls(route.polyline) }
                    model.setTollInfo(route.id, TollEvidencePolicy.fromMapMatch(names))
                }
        }
        Column(Modifier.padding(horizontal = KSpace.md).padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ModeTabs(model, d)
            // A2 polish: first-open peek stays clean — the NL ask row is tucked behind the
            // toolbar sparkle action and only expands on explicit tap.
            if (showAiAsk) {
                KiteAiAskRow(model, SettingsText.pick("Např. Domů přes lékárnu, bez mýtného", "e.g. Home via a pharmacy, avoid tolls")) {
                    model.askKiteAiPlan(it)
                }
                KiteAiProposalCard(model)
            }
            if (!headerCollapsed) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Filled.AltRoute, null, tint = Aurora.accent(dark), modifier = Modifier.size(20.dp))
                Column(Modifier.weight(1f)) {
                    Text(NavText.pick("Cíl trasy", "Route to"), fontSize = 17.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1)
                    Text(d.destination.name, fontSize = 13.sp, color = secondaryText, maxLines = 2, lineHeight = 17.sp, overflow = TextOverflow.Ellipsis)
                }
                CircleIconButton(
                    Icons.Filled.AutoAwesome,
                    Modifier.semantics {
                        contentDescription = SettingsText.pick(
                            "Zeptejte se Kite AI v přirozeném jazyce",
                            "Ask Kite AI in natural language",
                        )
                    },
                ) { showAiAsk = !showAiAsk }
                RouteOptionsButton(model)
                CircleIconButton(Icons.Filled.ZoomOutMap,
                    Modifier.semantics { contentDescription = NavText.pick("Zobrazit celou trasu", "Show the whole route") }) { model.fitPlannedRoute() }
                CircleIconButton(
                    if (saved) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                    Modifier.semantics {
                        contentDescription = if (saved)
                            NavText.pick("Odebrat ${d.destination.name} z uložených", "Remove ${d.destination.name} from Saved")
                        else NavText.pick("Uložit ${d.destination.name}", "Save ${d.destination.name}")
                    },
                ) { AppSettings.toggleSaved(d.destination) }
            }
            // Selectable Aurora route variant cards (up to 2 visible in header, full list in TripBody).
            val shown = PlannerLayout.headerRouteIndices(d.current.size, d.selected)
            shown.forEach { i ->
                val route = d.current[i]
                val isSelected = route.id == picked.id
                val row = comparisons[route.id]
                val isFastest = row?.benefits?.contains(RouteBenefit.FASTEST) == true
                val satellite = AppSettings.satellite
                // The violet/blue cycle follows the alternative order, not the slot in the full
                // route list: selecting the first route must not turn the first alternative blue.
                val altOrder = d.current.filter { it.id != picked.id }.indexOfFirst { it.id == route.id }
                val routeTint = Color(0xFF000000 or
                    (if (isSelected) MapLineStyle.activeColor(dark, satellite)
                    else MapLineStyle.alternativeColor(altOrder.coerceAtLeast(0), dark, satellite)))
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val compactRoute = maxWidth < 328.dp || LocalDensity.current.fontScale > 1.15f
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .auroraCard(KRadius.chip, selected = isSelected)
                            .semantics { selected = isSelected; role = Role.Button }
                            .clickable { model.selectRoute(i) }
                            .padding(horizontal = KSpace.sm, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (compactRoute) {
                            Box(Modifier.size(5.dp, 38.dp).clip(CircleShape).background(routeTint))
                        } else Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(Vela.tonal(dark)), contentAlignment = Alignment.Center) {
                            Icon(modeIcon(route.mode), null, tint = routeTint, modifier = Modifier.size(20.dp))
                        }
                        Column(Modifier.widthIn(min = 64.dp, max = 112.dp)) {
                            Text(if (compactRoute) Fmt.shortDuration(route.durationSeconds) else Fmt.duration(route.durationSeconds), fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, color = if (isSelected) Aurora.accent(dark) else primaryText, maxLines = 1)
                            Text(
                                listOfNotNull(
                                    Fmt.distance(route.distanceMeters),
                                    row?.let { NavText.comparisonDistanceDelta(it.deltaMeters) },
                                ).joinToString(" · "),
                                fontSize = 13.sp, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Icon(
                                    if (isFastest) Icons.Filled.Bolt else Icons.AutoMirrored.Filled.CallSplit,
                                    null,
                                    tint = routeTint,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    when {
                                        isSelected -> NavText.pick("Vybraná trasa", "Current route")
                                        row != null -> NavText.comparisonDeltaMinutes(row.displayDeltaMinutes)
                                        route.durationSeconds - bestSec < 60 -> NavText.pick("Do minuty", "Under 1 min")
                                        else -> "+${Fmt.shortDuration(route.durationSeconds - bestSec)}"
                                    },
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = primaryText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            val arrival = NavText.pick("Příjezd", "Arrive") + " " +
                                (row?.let { Fmt.time(it.arrivalMillis) } ?: Fmt.arrivalTime(route.durationSeconds))
                            // Benefits are factual: fastest/shortest are computed across this list,
                            // toll-free appears only with confirmed provider evidence.
                            val facts = row?.benefits
                                ?.let { NavText.displayBenefits(it) }
                                ?.take(2)
                                ?.joinToString(" · ") { NavText.benefit(it) }
                                ?.takeIf { it.isNotBlank() }
                            val sub = listOfNotNull(facts, arrival, when {
                                slowNow(route) -> "+" + Fmt.shortDuration(route.durationSeconds - route.typicalSeconds) +
                                    NavText.pick(" v provozu", " traffic")
                                else -> route.summary?.takeIf { it.isNotBlank() }
                            }, routeSourceLabel(route)).joinToString(" · ")
                            Text(sub, fontSize = 12.sp, color = if (slowNow(route)) delayColor(route, dark) else secondaryText,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            route.trafficAttribution?.let {
                                Text(it, fontSize = 11.sp, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Icon(
                            if (isSelected) Icons.Filled.CheckCircle else Icons.Outlined.Circle,
                            null,
                            tint = if (isSelected) Aurora.accent(dark) else secondaryText.copy(alpha = 0.75f),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
            // 3+ routes: the header keeps the fastest and the selected card. The rest are one tap
            // away in the body's "Other routes" list; this row is the affordance, not dead text.
            val hiddenRoutes = PlannerLayout.hiddenRouteCount(d.current.size, shown.size)
            if (hiddenRoutes > 0) {
                val accent = Aurora.accent(dark)
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(CircleShape)
                        .tap { model.detent = SheetDetent.HALF }
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        NavText.pick("$hiddenRoutes další v seznamu níže", "$hiddenRoutes more in the list below"),
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = accent,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    Icon(Icons.Filled.KeyboardArrowDown, null, tint = accent, modifier = Modifier.size(20.dp))
                }
            }
            } else {
                // D1 compact selectable time strip: ALL proposals (incl. 3rd+), selection
                // preserved, delta from the same rounded minutes the durations display.
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    d.current.forEachIndexed { i, route ->
                        val isSelected = route.id == picked.id
                        val row = comparisons[route.id]
                        val delta = row?.let { NavText.comparisonDeltaMinutes(it.displayDeltaMinutes) }
                        Box(
                            Modifier.heightIn(min = 44.dp).clip(CircleShape)
                                .background(if (isSelected) Aurora.accent(dark) else Vela.chip(dark))
                                .tap { model.selectRoute(i) }
                                .semantics {
                                    selected = isSelected
                                    contentDescription = (if (isSelected) "Current route, " else "Route, ") +
                                        Fmt.duration(route.durationSeconds) +
                                        (delta?.let { ", $it" } ?: "") +
                                        ", ${Fmt.distance(route.distanceMeters)}"
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                listOf(Fmt.shortDuration(route.durationSeconds), if (isSelected) null else delta)
                                    .filterNotNull().joinToString(" · "),
                                fontSize = 14.sp, fontWeight = FontWeight.Bold,
                                color = if (isSelected) Color.White else primaryText,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            ClosingLine(d)
        }
        return
    }
    Column(Modifier.padding(horizontal = KSpace.md).padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(KSpace.sm)) {
        ModeTabs(model, d)
        Row(verticalAlignment = Alignment.Top) {
            Box(Modifier.weight(1f)) {
                val r = d.route
                when {
                    d.transit -> Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        val pickedTrip = d.pickedTrip
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("Public transport", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold,
                                    color = Aurora.mint(dark))
                                Text(
                                    pickedTrip?.let { t ->
                                        listOfNotNull(
                                            listOfNotNull(t.depart?.let { clock(it) }, t.arrive?.let { clock(it) })
                                                .takeIf { it.size == 2 }?.joinToString(" – "),
                                            "${t.transfers} transfer${if (t.transfers == 1) "" else "s"}",
                                            if (t.realtime) "Live" else "Timetable",
                                            d.trips?.size?.let { NavText.pick("$it spojení", "$it connections") },
                                        ).joinToString(" · ")
                                    } ?: "Finding departures…",
                                    fontSize = 13.sp, fontWeight = FontWeight.Medium, color = secondaryText,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            CircleIconButton(Icons.Filled.ZoomOutMap,
                                Modifier.semantics { contentDescription = NavText.pick("Zobrazit celou trasu", "Show the whole route") }) { model.fitPlannedRoute() }
                        }
                        if (pickedTrip != null && pickedTrip.rides.isNotEmpty()) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                pickedTrip.rides.forEachIndexed { i, leg ->
                                    if (i > 0) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = secondaryText,
                                        modifier = Modifier.size(12.dp))
                                    LineChip(leg)
                                }
                            }
                        }
                    }
                    r != null -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(Fmt.duration(r.durationSeconds), fontSize = 36.sp, fontWeight = FontWeight.ExtraBold, color = delayColor(r, dark),
                            maxLines = 1)
                        Text("${Fmt.distance(r.distanceMeters)} · arrive ${Fmt.arrival(r.durationSeconds)}", fontSize = 15.sp,
                            fontWeight = FontWeight.Medium, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    d.mode in d.loading -> Row(Modifier.height(48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.5.dp, color = Aurora.accent(dark))
                        Text(
                            NavText.pick("Hledám trasy…", "Finding routes…"),
                            fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = primaryText,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    else -> {
                        val action = PlannerLayout.statusAction(
                            loading = d.mode in d.loading,
                            hasRoute = d.route != null,
                            locationDenied = model.location.denied,
                            locationSystemOff = model.location.systemOff,
                            needsManualStart = d.origin == null &&
                                (model.userLatLng == null || model.location.last?.freshForRoute != true),
                        )
                        Column(Modifier.heightIn(min = 48.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                d.errors[d.mode] ?: NavText.pick("Trasa nenalezena.", "No route found."),
                                fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = secondaryText,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                            when (action) {
                                PlannerLayout.StatusAction.OPEN_SETTINGS ->
                                    PillButton(NavText.openSettings, Icons.Filled.MyLocation, filled = true) { LocationService.openSettings() }
                                PlannerLayout.StatusAction.SET_START ->
                                    PillButton(NavText.pick("Nastavit start ručně", "Set start manually"), Icons.Filled.Place) { model.pickingOrigin = true }
                                PlannerLayout.StatusAction.TRY_AGAIN ->
                                    PillButton(NavText.pick("Zkusit znovu", "Try again"), Icons.Filled.Refresh) { model.reloadRoutes() }
                                PlannerLayout.StatusAction.NONE -> Unit
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            if (!d.transit) RouteOptionsButton(model)
        }
        ClosingLine(d)
        if (!d.transit && !d.previewOnly && d.route != null) GoButton(model) else if (d.route != null) PreviewLine(model, d)
    }
}

/** Instead of Go when the trip doesn't start where you are. */
@Composable
private fun PreviewLine(model: AppModel, d: DirectionsState) {
    // Also used by the transit fixed action in previewOnly state (H-review): the
    // "Navigate from here" choice re-plans from the current location for every mode.
    if (d.origin == null) return
    val dark = LocalDark.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Filled.Visibility, null, tint = secondaryText, modifier = Modifier.size(18.dp))
        Text(NavText.pick("Náhled", "Preview"), fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
            color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Box(
            Modifier.heightIn(min = 44.dp).clip(CircleShape).background(Vela.chip(dark)).tap { model.navigateFromCurrentLocation() }
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text("Navigate from here", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1)
        }
    }
}

fun modeIcon(m: TravelMode): ImageVector = when (m) {
    TravelMode.DRIVE -> Icons.Filled.DirectionsCar
    TravelMode.BIKE -> Icons.AutoMirrored.Filled.DirectionsBike
    TravelMode.WALK -> Icons.AutoMirrored.Filled.DirectionsWalk
}

/** Map-first endpoint picker: a fixed centre pin, explicit use, or cancel with no change. */
@Composable
fun EndpointMapPickerOverlay(model: AppModel) {
    val target = model.endpointPick ?: return
    val dark = LocalDark.current
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.align(Alignment.Center).offset(y = (-28).dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Filled.Place, null, tint = Aurora.pinPink, modifier = Modifier.size(48.dp))
            Box(Modifier.width(2.dp).height(12.dp).background(Aurora.pinPink.copy(alpha = 0.7f)))
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(16.dp)
                .glass(RoundedCornerShape(24.dp)).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                if (target == EndpointPickTarget.ORIGIN) NavText.pick("Vyberte start", "Choose the start")
                else NavText.pick("Vyberte cíl", "Choose the destination"),
                fontSize = 19.sp, fontWeight = FontWeight.ExtraBold, color = primaryText,
            )
            Text(NavText.pickOnMapHint, fontSize = 14.sp, color = Vela.muted(dark))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.height(48.dp).clip(CircleShape).background(Vela.chip(dark)).tap { model.cancelEndpointPick() }
                        .padding(horizontal = 18.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(NavText.cancel, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = primaryText) }
                Box(
                    Modifier.weight(1f).height(48.dp).clip(CircleShape).background(Aurora.ctaGradient)
                        .tap { model.confirmEndpointPick() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (target == EndpointPickTarget.ORIGIN) NavText.useAsStart else NavText.useAsDestination,
                        fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
fun ModeTabs(model: AppModel, state: DirectionsState) {
    // Four equal tiles, always all in view, so the right one is easy to hit. The row
    // takes the tallest tile's height so loading and loaded tiles share one baseline.
    Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TravelMode.entries.forEach { m ->
            ModeTile(
                icon = modeIcon(m),
                label = modeName(m),
                on = !state.transit && m == state.mode,
                loading = m in state.loading,
                time = state.routes[m]?.firstOrNull()?.let { Fmt.shortDuration(it.durationSeconds) },
            ) { model.setMode(m) }
        }
        ModeTile(
            icon = Icons.Filled.Tram,
            label = NavText.pick("MHD", "Transit"),
            on = state.transit,
            loading = state.trips == null,
            // The same trip the header shows (the picked one, else the first), so the two never disagree.
            time = (state.pickedTrip ?: state.trips?.firstOrNull())?.let { Fmt.shortDuration(it.durationSeconds) },
        ) { model.showTransit() }
    }
}

@Composable
private fun RowScope.ModeTile(
    icon: ImageVector,
    label: String,
    on: Boolean,
    loading: Boolean,
    time: String?,
    onClick: () -> Unit,
) {
    val dark = LocalDark.current
    val fg = if (on) Color.White else primaryText
    val spokenTime = when {
        loading -> NavText.pick("hledám", "finding route")
        time != null -> time
        else -> NavText.pick("nedostupné", "unavailable")
    }
    Column(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .heightIn(min = 54.dp)
            .clip(RoundedCornerShape(18.dp))
            .then(
                if (on) Modifier.background(Aurora.ctaGradient)
                else Modifier.auroraCard(RoundedCornerShape(18.dp))
            )
            .tap(onClick)
            // The tile shows only an icon and a time: announce the mode and selection together.
            .semantics {
                selected = on
                role = Role.Tab
                contentDescription = "$label, $spokenTime"
            }
            .padding(vertical = 6.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, null, tint = fg, modifier = Modifier.size(21.dp))
        if (loading) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = fg)
        else Text(time ?: "–", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = fg, maxLines = 2,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, lineHeight = 16.sp, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun TripBody(model: AppModel, bodyScroll: androidx.compose.foundation.ScrollState) {
    val d = model.directions ?: return
    val dark = LocalDark.current
    val ctx = Phone
    Column(Modifier.fillMaxSize().verticalScroll(bodyScroll).padding(horizontal = 16.dp).padding(bottom = 80.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // C6 planning lives here, not in the compact endpoints card: the first-open sheet keeps its
        // checkpoint-1 bounds, while reorder/dwell/optimize get the room they need.
        if (!d.transit && d.stops.isNotEmpty()) PlannerStops(model, d)
        val r = d.route
        when {
            d.transit -> TransitBody(model, d)
            r != null -> {
                val comparisons = remember(d.current, d.selected, model.tollInfoById, d.schedule, d.dwells) {
                    RouteComparison.planningRows(
                        d.current, d.selected, nowMillis(), model.tollInfoById,
                        schedule = d.schedule, dwellSeconds = d.totalDwellSeconds,
                    ).associateBy { it.routeId }
                }
                // V2 A2 polish: why-this-route lives in the body, not the first-open header.
                // Text is always computed in code from these comparison rows.
                val explainRevision = (d.destination.id + "|" + d.selected + "|" +
                    d.current.joinToString(",") { it.id }).hashCode().toLong()
                PillButton(
                    SettingsText.pick("Proč jet tudy?", "Why this route?"),
                    Icons.Filled.AutoAwesome,
                ) { model.explainAlternatives(comparisons.values.toList(), r.id, explainRevision) }
                KiteAiExplainCard(model.kiteAi.explanation, explainRevision)
                // C7 lives in the scrollable body (like C6 stops), so the first-open peek —
                // route cards + Start — keeps its checkpoint-1 bounds untouched.
                TripScheduleControl(model, d)
                ScheduleNotice(model, d, r)
                RouteOptionsNotice(model, r)
                if (r.mode == TravelMode.DRIVE) {
                    DataStatusControl(model.planningDataStatus())
                    val delaySummary = remember(r.id, r.measuredTrafficSpans, r.trafficSpans, r.trafficSeconds, model.routeReports) {
                        // E3: same direction/freshness/dedup filter as live guidance —
                        // expired or opposite-direction reports never enter the card.
                        val filtered = RoadIncidentFilter.filter(
                            Waze.project(model.routeReports, r.polyline), r.polyline, nowMillis(),
                        ).map { PlacedAlert(it.alert, it.alongMeters) }
                        TrafficDelayPlanner.summarize(r, RouteTraffic.intervals(r), filtered, nowMillis())
                    }
                    TrafficDelayCard(delaySummary) {
                        delaySummary.primary?.let { section ->
                            val cum = Geo.cumulative(r.polyline)
                            model.inspectTrafficSection(
                                listOf(
                                    Geo.point(r.polyline, section.startMeters, cum),
                                    section.coord,
                                    Geo.point(r.polyline, section.endMeters, cum),
                                )
                            )
                        }
                    }
                }
                if (r.mode == TravelMode.DRIVE) RouteCharges(r)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val best = d.current.minOfOrNull { it.durationSeconds } ?: r.durationSeconds
                    val lead = if (r.durationSeconds <= best + 30) (if (r.trafficSeconds != null) "Fastest route now" else "Best route") else "Slower route"
                    // The road and any traffic hold-up are on the card above; this just says how it compares.
                    Text(lead, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = primaryText)
                    if (r.mode == TravelMode.DRIVE) Box(Modifier.padding(top = 2.dp)) {
                        RouteTolls(model.tollInfoFor(r.id))
                    }
                    if (r.mode == TravelMode.DRIVE) Box(Modifier.padding(top = 2.dp)) { ArrivalRows(model, d) }
                    if (r.mode == TravelMode.DRIVE && d.avoidNames.isEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Filled.TouchApp, null, tint = secondaryText, modifier = Modifier.size(16.dp))
                            Text("Tap a road on the route to avoid it", fontSize = 15.sp, color = secondaryText)
                        }
                    }
                    if (r.mode == TravelMode.DRIVE) Box(Modifier.padding(top = 4.dp)) {
                        RouteWazeSummary(r, onShow = { model.showSpot(it.location) }, onFound = { model.routeReports = it })
                    }
                    if (r.mode == TravelMode.DRIVE) Box(Modifier.padding(top = 6.dp)) { RouteLiveCams(model, r) }
                }
                // The other routes as a list too, for anyone who'd rather not tap the map.
                if (d.current.size > 1) {
                    Column {
                        Text("Other routes", fontSize = KType.headline, fontWeight = FontWeight.SemiBold, color = primaryText)
                        d.current.forEachIndexed { i, alt ->
                            if (alt.id != r.id) {
                                val row = comparisons[alt.id]
                                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).tap { model.selectRoute(i) }, verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.AutoMirrored.Filled.CallSplit, null, tint = secondaryText, modifier = Modifier.width(22.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            listOfNotNull(
                                                Fmt.duration(alt.durationSeconds),
                                                Fmt.distance(alt.distanceMeters),
                                                row?.let { NavText.comparisonDistanceDelta(it.deltaMeters) },
                                            ).joinToString(" · "),
                                            fontSize = KType.subheadline, fontWeight = FontWeight.Medium, color = primaryText,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        )
                                        val facts = row?.benefits
                                            ?.let { NavText.displayBenefits(it) }
                                            ?.take(2)
                                            ?.joinToString(" · ") { NavText.benefit(it) }
                                            ?.takeIf { it.isNotBlank() }
                                        Text(
                                            listOfNotNull(facts, alt.summary?.let { "via $it" }).joinToString(" · ")
                                                .ifBlank { NavText.pick("Alternativa", "Alternative") },
                                            fontSize = KType.caption, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                        Text(
                                            row?.let { NavText.comparisonDelta(it.deltaSeconds) } ?: run {
                                                val diff = alt.durationSeconds - r.durationSeconds
                                                if (abs(diff) < 30) "Same time" else if (diff > 0) "+${Fmt.duration(diff)}" else "−${Fmt.duration(-diff)}"
                                            },
                                            fontSize = KType.caption, color = secondaryText, maxLines = 1,
                                        )
                                        row?.let {
                                            Text(Fmt.time(it.arrivalMillis), fontSize = KType.caption, color = secondaryText, maxLines = 1)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                HorizontalDivider()
                RouteOverviewSection(model, d, r)
                Row(Modifier.height(52.dp).clip(CircleShape).background(Vela.tonal(dark)).tap { ctx.share(d.destination.shareUrl) }.padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.Share, null, tint = Vela.onTonal(dark), modifier = Modifier.size(20.dp))
                    Text("Share place", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Vela.onTonal(dark))
                }
            }
            d.mode in d.loading -> Row(Modifier.padding(vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Text("Finding routes…", color = secondaryText)
            }
            // No route: the card at the top already says so (with Try again), so nothing is repeated here.
            else -> {}
        }
    }
}

/**
 * C6 in the planner. Reorder and dwell the intermediate stops without touching the fixed origin
 * and destination, preview the exact optimal order, and keep the final ETA honest about dwell.
 */
@Composable
private fun PlannerStops(model: AppModel, d: DirectionsState) {
    val dark = LocalDark.current
    val plan = model.plannedEndpoints()
    val travelStops = if (d.reversed) d.stops.reversed() else d.stops
    val timing = if (plan != null) {
        d.route?.let { route ->
            StopItineraryPlanner.timing(
                stops = travelStops,
                destination = Place("planner-destination", "", plan.to, "internal"),
                dwells = d.dwells,
                from = plan.from,
                // C7: stop times start at the scheduled departure (arrive-by backs dwell out).
                nowMillis = ScheduleSupport.departureMillis(
                    d.schedule, nowMillis(), route.durationSeconds, d.totalDwellSeconds,
                ),
                totalSeconds = route.durationSeconds,
            )
        }
    } else null
    val stopTimes = timing?.stops?.associateBy { it.place.id }.orEmpty()
    val dwellTotal = timing?.stops?.sumOf { it.dwellMinutes } ?: 0
    Column(
        Modifier.fillMaxWidth().glass(RoundedCornerShape(20.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(Vela.tonal(dark)),
                contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.AltRoute, null, tint = Aurora.accent(dark), modifier = Modifier.size(18.dp))
            }
            Text(NavText.stops, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = primaryText,
                modifier = Modifier.weight(1f))
            Text("${d.stops.size}/8", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = secondaryText)
        }
        d.stops.forEachIndexed { i, stop ->
            val t = stopTimes[stop.id]
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(Modifier.size(24.dp).clip(CircleShape).background(Aurora.ctaMid), contentAlignment = Alignment.Center) {
                        Text("${i + 1}", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(stop.name, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = primaryText,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (t != null) {
                            Text(
                                "${NavText.arrivalTime(Fmt.time(t.arrivalAtMillis))} · " +
                                    "${NavText.minutes(t.dwellMinutes)} · " +
                                    NavText.departureTime(Fmt.time(t.departureAtMillis)),
                                fontSize = 11.sp, color = secondaryText, maxLines = 2,
                            )
                        }
                    }
                    Box(Modifier.size(44.dp).clip(CircleShape).tap {
                        if (i > 0) model.moveStop(i, i - 1)
                    }, contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.KeyboardArrowUp, NavText.moveStopUp,
                            tint = if (i > 0) primaryText else secondaryText.copy(alpha = 0.75f),
                            modifier = Modifier.size(20.dp))
                    }
                    Box(Modifier.size(44.dp).clip(CircleShape).tap {
                        if (i < d.stops.lastIndex) model.moveStop(i, i + 1)
                    }, contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.KeyboardArrowDown, NavText.moveStopDown,
                            tint = if (i < d.stops.lastIndex) primaryText else secondaryText.copy(alpha = 0.75f),
                            modifier = Modifier.size(20.dp))
                    }
                }
                Row(Modifier.padding(start = 30.dp)) {
                    PlannerDwellButton(d.dwells[stop.id] ?: 0) { model.setStopDwell(i, it) }
                }
            }
        }
        if (timing != null) {
            Text(
                NavText.estimatedArrival(Fmt.time(timing.destinationArrivalAtMillis)) +
                    if (dwellTotal > 0) " · ${NavText.dwell} ${NavText.minutes(dwellTotal)}" else "",
                fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = secondaryText, maxLines = 2,
            )
        }
        val preview = d.optimization
        if (preview != null) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Vela.tonal(dark))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(NavText.currentOrder, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = primaryText)
                Text(
                    preview.current.joinToString(" → ") { it.name },
                    fontSize = 12.sp, color = secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Text(NavText.suggestedOrder, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = primaryText)
                Text(
                    preview.proposed.joinToString(" → ") { it.name },
                    fontSize = 12.sp, color = secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (preview.improved) {
                        NavText.savingsMeters(preview.savedMeters, Fmt.distance(preview.savedMeters))
                    } else {
                        NavText.alreadyOptimal
                    },
                    fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = primaryText, maxLines = 2,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PillButton(NavText.cancel, Icons.Filled.Close) { model.cancelStopOptimization() }
                    if (preview.improved) {
                        PillButton(NavText.applyOrder, Icons.Filled.Check, filled = true) {
                            model.applyStopOptimization()
                        }
                    }
                }
            }
        } else if (d.stops.size > 1) {
            PillButton(NavText.optimizeOrder, Icons.Filled.SwapVert) { model.previewStopOptimization() }
        }
    }
}

/** A 44dp dwell control for one planned stop; the choice sheet stays inside the planner card. */
@Composable
private fun PlannerDwellButton(minutes: Int, onPick: (Int) -> Unit) {
    val dark = LocalDark.current
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.heightIn(min = 44.dp).clip(CircleShape).background(Vela.chip(dark))
                .tap { open = true }.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(Icons.Filled.Schedule, null, tint = secondaryText, modifier = Modifier.size(16.dp))
            Text(
                "${NavText.dwell} ${NavText.minutes(minutes)}",
                fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = primaryText, maxLines = 1,
            )
            Icon(Icons.Filled.ArrowDropDown, null, tint = secondaryText, modifier = Modifier.size(16.dp))
        }
        DropdownMenu(open, { open = false }) {
            StopItineraryPlanner.DWELL_CHOICES.forEach { choice ->
                DropdownMenuItem(
                    text = { Text(NavText.minutes(choice)) },
                    trailingIcon = { if (choice == minutes) Icon(Icons.Filled.Check, null) },
                    onClick = { open = false; onPick(choice) },
                )
            }
        }
    }
}

/** Pay-later charges on this route (Dartford, the Mersey bridges, London's zone): there's no barrier to remind you. */
@Composable
fun RouteCharges(route: Route) {
    val dark = LocalDark.current
    val clean = AppSettings.cleanCar
    var charges by remember(route.id, clean) { mutableStateOf(RouteChargesDemo.charges) }
    LaunchedEffect(route.id, clean) {
        val found = withContext(Dispatchers.Default) { RoadCharges.on(route.polyline) + CleanAirZones.on(route.polyline, clean) }
        if (found.isNotEmpty() || RouteChargesDemo.charges.isEmpty()) charges = found
    }
    charges.forEach { c ->
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Vela.chip(dark)).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(if (c.zone) Icons.Filled.Eco else Icons.Filled.CurrencyPound, null,
                tint = if (c.zone) Color(0xFF15803D) else Color(0xFFE37400), modifier = Modifier.size(28.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                // The price in heavier type, so "£3.50 a car" stands out on the line.
                Text(buildAnnotatedString {
                    append(if (c.zone) "Clean air zone on this route: ${c.name}" else "Charge on this route: ${c.name}")
                    if (!c.zone) c.price?.let { append("\u00A0· "); withStyle(SpanStyle(fontWeight = FontWeight.Black)) { append("$it a car") } }
                }, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = primaryText)
                Text(Fmt.clock(c.note), fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Vela.muted(dark), lineHeight = 19.sp)
            }
        }
    }
}

/**
 * With "Avoid tolls" on: a quiet "No tolls" when the route is clear, or a plain warning naming the toll
 * road when there was no way round it. The evidence is fetched once by the route-card effect; an
 * UNKNOWN answer shows nothing rather than claiming a toll-free route.
 */
@Composable
fun RouteTolls(info: RouteTollInfo) {
    if (!AppSettings.avoidTolls) return
    val t = RouteTollsDemo.tolls ?: when (info.evidence) {
        TollEvidence.HAS_TOLLS -> info.names
        TollEvidence.TOLL_FREE_CONFIRMED -> emptyList()
        TollEvidence.UNKNOWN -> return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Top) {
        if (t.isEmpty()) {
            Icon(Icons.Filled.CheckCircle, null, tint = Vela.open, modifier = Modifier.size(18.dp))
            Text("No tolls on this route", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Vela.open)
        } else {
            Icon(Icons.Filled.Warning, null, tint = Color(0xFFE37400), modifier = Modifier.size(18.dp))
            Text("No toll-free way found. This route uses ${tollList(t)}.", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFE37400))
        }
    }
}

/** "the M6 Toll", "the M6 Toll and the Dartford Crossing". */
fun tollList(names: List<String>): String {
    val n = names.take(3).map { if (it == "A toll road") "a toll road" else "the $it" }
    return if (n.size <= 1) n.firstOrNull() ?: "a toll road" else n.dropLast(1).joinToString(", ") + " and " + n.last()
}

object RouteTollsDemo { var tolls: List<String>? = null }

/** Made-up charges for the build's screenshots. */
object RouteChargesDemo { var charges: List<RoadCharge> = emptyList() }

/**
 * C7 Leave now / Depart at / Arrive by, shared by road modes and transit. Every target is
 * at least 44dp. Switching kind keeps the previously picked instant; a first pick defaults
 * to the next whole hour (tomorrow, if that hour has passed today). The date/time picker
 * hands back an absolute instant; [AppModel.setTripSchedule] rolls a past pick forward by
 * local days, which is the overnight rule.
 */
@Composable
private fun TripScheduleControl(model: AppModel, d: DirectionsState) {
    val dark = LocalDark.current
    val schedule = d.schedule
    var picking by remember { mutableStateOf(false) }
    if (picking) {
        DateTimePicker(schedule.atMillis ?: nowMillis(), { picking = false }) { picked ->
            picking = false
            val zone = schedule.timeZoneId
            val next = when (schedule.kind) {
                TripScheduleKind.ARRIVE_BY -> TripSchedule.arriveBy(picked, zone)
                else -> TripSchedule.departAt(picked, zone)
            }
            model.setTripSchedule(next)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
            val labels = listOf(NavText.leaveNow, NavText.departAt, NavText.arriveBy)
            labels.forEachIndexed { i, label ->
                SegmentedButton(
                    selected = schedule.kind.transitKindInt == i,
                    onClick = {
                        val zone = schedule.timeZoneId
                        val now = nowMillis()
                        val fallback = ScheduleSupport.resolveClockTime(
                            now, (ScheduleSupport.local(now, zone).hour + 1) % 24,
                            ScheduleSupport.local(now, zone).minute, zone,
                        )
                        val at = schedule.atMillis ?: fallback
                        model.setTripSchedule(
                            when (i) {
                                1 -> TripSchedule.departAt(at, zone)
                                2 -> TripSchedule.arriveBy(at, zone)
                                else -> TripSchedule.leaveNow(zone)
                            }
                        )
                    },
                    shape = SegmentedButtonDefaults.itemShape(i, 3),
                    modifier = Modifier.heightIn(min = 44.dp),
                ) { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
        if (!schedule.isLeaveNow) {
            val at = schedule.atMillis ?: nowMillis()
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(NavText.scheduleTime, fontSize = KType.subheadline, color = primaryText, modifier = Modifier.weight(1f))
                Box(
                    Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(8.dp)).background(Vela.chip(dark))
                        .tap { picking = true }.padding(horizontal = 10.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "${ScheduleSupport.formatDate(at, schedule.timeZoneId)} ${ScheduleSupport.formatClock(at, schedule.timeZoneId)}",
                        fontSize = KType.subheadline, fontWeight = FontWeight.SemiBold, color = primaryText, maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * C7 honest schedule reporting for the road actually on screen: when the provider that
 * answered cannot take a schedule, say so in place (never pretend it was honoured); when
 * it did, show the scheduled departure/arrival with dwell already included.
 */
@Composable
private fun ScheduleNotice(model: AppModel, d: DirectionsState, route: Route) {
    val schedule = d.schedule
    if (schedule.isLeaveNow) return
    val report = ScheduleSupport.reportForSource(route.source, schedule)
    Row(
        Modifier.fillMaxWidth().glass(RoundedCornerShape(14.dp)).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(Icons.Filled.Schedule, null, tint = secondaryText, modifier = Modifier.size(18.dp))
        Text(
            when {
                report != null && !report.supported -> NavText.scheduleNotApplied(report.provider)
                else -> {
                    val t = ScheduleSupport.times(schedule, nowMillis(), route.durationSeconds, d.totalDwellSeconds)
                    NavText.scheduleTimes(
                        ScheduleSupport.formatClock(t.departureMillis, schedule.timeZoneId),
                        ScheduleSupport.formatClock(t.arrivalMillis, schedule.timeZoneId),
                        t.crossesMidnight,
                    )
                }
            },
            fontSize = 13.sp, fontWeight = FontWeight.Medium, color = primaryText, maxLines = 3,
        )
    }
}

/**
 * C8 scrollable maneuver overview with the evidenced restriction summary and honest
 * walking/cycling elevation. Every step row (44dp+) opens its junction preview on the
 * map; complex junctions are labelled from their own provider type/lanes only.
 * Clean-air/charge names render as one line each here; [RouteCharges] above carries the
 * longer notes/prices for the same zones.
 */
/** G20 planned-route simulation entry: lives with the route actions, never in the narrow header. */
@Composable
private fun SimulateRouteRow(model: AppModel, d: DirectionsState) {
    if (d.previewOnly || d.transit || model.nav != null || model.simulation.active) return
    Row(
        Modifier.fillMaxWidth().glass(RoundedCornerShape(18.dp)).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                NavText.pick("Simulovat trasu", "Simulate route"),
                fontSize = 13.sp, fontWeight = FontWeight.Bold, color = primaryText,
            )
            Text(
                NavText.pick(
                    "Syntetická poloha podél plánu. Živé GPS, historie, sdílení, parkování a hlášení zůstanou nedotčené.",
                    "A synthetic position along this plan. Live GPS, history, sharing, parking and reporting stay untouched.",
                ),
                fontSize = 12.sp, color = secondaryText, maxLines = 2,
            )
        }
        PillButton(NavText.pick("Simulovat", "Simulate"), Icons.Filled.PlayArrow, modifier = Modifier.heightIn(min = 44.dp)) {
            model.startRouteSimulation()
        }
    }
}

/** G17 export row: sensitive metadata (names/times) stripped unless explicitly opted in. */
@Composable
private fun GpxExportRow(model: AppModel, r: Route) {
    var includeSensitive by remember(r.id) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().glass(RoundedCornerShape(18.dp)).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                NavText.pick("Exportovat GPX", "Export GPX"),
                fontSize = 13.sp, fontWeight = FontWeight.Bold, color = primaryText,
            )
            Text(
                if (includeSensitive) {
                    NavText.pick("Včetně jmen a časů", "Including names and times")
                } else {
                    NavText.pick("Bez osobních jmen a časů", "Place names and times stripped")
                },
                fontSize = 12.sp, color = secondaryText,
            )
        }
        Switch(checked = includeSensitive, onCheckedChange = { includeSensitive = it })
        PillButton(NavText.pick("Sdílet", "Share"), Icons.Filled.Share) {
            model.exportRouteGpx(r, stripSensitiveMetadata = !includeSensitive)
        }
    }
}

/** G12 compact route-weather card: ETA checkpoints, freshness, honest gaps. */
@Composable
private fun RouteWeatherCard(model: AppModel, r: Route) {
    val weather = model.routeWeather?.takeIf { it.routeId == r.id } ?: return
    val czech = AppSettings.appLanguage == AppLanguage.CS
    Column(
        Modifier.fillMaxWidth().glass(RoundedCornerShape(18.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Filled.WbSunny, null, tint = secondaryText, modifier = Modifier.size(18.dp))
            Text(
                RouteWeatherPolicy.statusText(weather.status, czech),
                fontSize = 13.sp, fontWeight = FontWeight.Bold, color = primaryText,
                modifier = Modifier.weight(1f),
            )
            Text(
                NavText.pick("před ${weather.ageMinutes(nowMillis())} min", "${weather.ageMinutes(nowMillis())} min ago"),
                fontSize = 11.sp, color = secondaryText,
            )
        }
        weather.checkpoints.forEach { checkpoint ->
            val hazards = checkpoint.hazards.sortedBy { it.ordinal }
                .joinToString(" · ") { RouteWeatherPolicy.hazardLabel(it, czech) }
            val details = listOfNotNull(
                checkpoint.temperatureC?.let { RouteWeatherPolicy.formatTemperature(it, Fmt.metric) },
                checkpoint.label.takeIf { it.isNotBlank() },
                checkpoint.precipitationProbability?.let { "$it %" },
                hazards.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            Text(
                "${Fmt.time(checkpoint.etaMillis)} · $details",
                fontSize = 13.sp, color = primaryText, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        when (weather.status) {
            RouteWeatherStatus.UNAVAILABLE -> Text(
                if (!Connectivity.online) {
                    NavText.pick("Bez připojení — počasí se teď nenačte.", "Offline — weather can't load right now.")
                } else {
                    NavText.pick("Předpověď teď není dostupná.", "Forecast unavailable right now.")
                },
                fontSize = 12.sp, color = secondaryText,
            )
            RouteWeatherStatus.OUT_OF_HORIZON -> Text(
                NavText.pick(
                    "Předpověď je dostupná nejvýše 7 dní dopředu.",
                    "Forecasts reach at most 7 days ahead.",
                ),
                fontSize = 12.sp, color = secondaryText,
            )
            RouteWeatherStatus.PARTIAL -> Text(
                NavText.pick("Některé body trasy se nepodařilo načíst.", "Some route points couldn't be loaded."),
                fontSize = 12.sp, color = secondaryText,
            )
            RouteWeatherStatus.COMPLETE -> Unit
        }
        Text(RouteWeatherPolicy.ATTRIBUTION, fontSize = 11.sp, color = secondaryText)
    }
}

/** G13 EV profile, compatible chargers and honest charge-stop plan. */
@Composable
private fun EvChargingCard(model: AppModel, r: Route) {
    val czech = AppSettings.appLanguage == AppLanguage.CS
    val profile = AppSettings.evProfile
    var rangeText by remember(profile) { mutableStateOf(profile?.usableRangeKm?.toInt()?.toString() ?: "") }
    var socText by remember(profile) { mutableStateOf(profile?.currentSocPercent?.toString() ?: "") }
    var powerText by remember(profile) { mutableStateOf(profile?.minPowerKw?.toString() ?: "") }
    var connectors by remember(profile) { mutableStateOf(profile?.connectors ?: EvConnectorType.entries.toSet()) }
    LaunchedEffect(r.id, profile) { if (profile != null) model.refreshEvChargers(r) }
    Column(
        Modifier.fillMaxWidth().glass(RoundedCornerShape(18.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Filled.EvStation, null, tint = secondaryText, modifier = Modifier.size(18.dp))
            Text(
                NavText.pick("Nabíjení elektromobilu", "EV charging"),
                fontSize = 13.sp, fontWeight = FontWeight.Bold, color = primaryText, modifier = Modifier.weight(1f),
            )
        }
        if (profile == null) {
            Text(
                NavText.pick(
                    "Nastavte profil vozidla a Kite doporučí nabíjecí zastávky na trase.",
                    "Set your vehicle profile and Kite will suggest charge stops along the route.",
                ),
                fontSize = 13.sp, color = secondaryText,
            )
            PillButton(NavText.pick("Přidat profil vozidla", "Add vehicle profile"), Icons.Filled.Add) {
                model.setEvProfile(
                    EvVehicleProfile(
                        batteryKwh = 58.0, usableRangeKm = 250.0, currentSocPercent = 80,
                        connectors = EvConnectorType.entries.toSet(), minPowerKw = 50,
                    ),
                )
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = rangeText, onValueChange = { rangeText = it.filter { ch -> ch.isDigit() }.take(4) },
                    modifier = Modifier.weight(1f), singleLine = true,
                    label = { Text(NavText.pick("Dosah (km)", "Range (km)")) },
                )
                OutlinedTextField(
                    value = socText, onValueChange = { socText = it.filter { ch -> ch.isDigit() }.take(3) },
                    modifier = Modifier.weight(1f), singleLine = true,
                    label = { Text(NavText.pick("Nabití %", "Charge %")) },
                )
                OutlinedTextField(
                    value = powerText, onValueChange = { powerText = it.filter { ch -> ch.isDigit() }.take(4) },
                    modifier = Modifier.weight(1f), singleLine = true,
                    label = { Text(NavText.pick("Min. kW", "Min kW")) },
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                EvConnectorType.entries.forEach { connector ->
                    val active = connector in connectors
                    Text(
                        connector.label(czech), fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = if (active) Color.White else primaryText,
                        modifier = Modifier.heightIn(min = 44.dp).clip(CircleShape)
                            .background(if (active) Aurora.accent(LocalDark.current) else Vela.chip(LocalDark.current))
                            .tap { connectors = if (active) connectors - connector else connectors + connector }
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                    )
                }
            }
            PillButton(NavText.pick("Uložit profil", "Save profile"), Icons.Filled.Check) {
                model.setEvProfile(
                    profile.copy(
                        usableRangeKm = rangeText.toDoubleOrNull() ?: profile.usableRangeKm,
                        currentSocPercent = socText.toIntOrNull() ?: profile.currentSocPercent,
                        minPowerKw = powerText.toIntOrNull() ?: profile.minPowerKw,
                        connectors = connectors,
                    ),
                )
            }
            val plan = remember(r.id, profile, model.evChargers) {
                EvChargeStopPlanner.plan(r.polyline, r.distanceMeters / 1000.0, profile, model.evChargers)
            }
            if (!plan.needsCharging) {
                Text(
                    NavText.pick(
                        "Dosah až ${TripStatisticsCalculator.formatDistance(plan.reachableKm * 1000.0, Fmt.metric)} bez nabíjení.",
                        "Reachable for about ${TripStatisticsCalculator.formatDistance(plan.reachableKm * 1000.0, Fmt.metric)} without charging.",
                    ),
                    fontSize = 13.sp, color = primaryText,
                )
            }
            plan.stops.forEach { stop ->
                Text(
                    NavText.pick(
                        "Nabíjecí zastávka asi po ${TripStatisticsCalculator.formatDistance(stop.atKm * 1000.0, Fmt.metric)}:",
                        "Charge stop after about ${TripStatisticsCalculator.formatDistance(stop.atKm * 1000.0, Fmt.metric)}:",
                    ),
                    fontSize = 13.sp, fontWeight = FontWeight.Bold, color = primaryText,
                )
                if (stop.candidates.isEmpty()) {
                    Text(
                        NavText.pick(
                            "Na trase jsme nenašli kompatibilní nabíječku.",
                            "No compatible charger found along the route.",
                        ),
                        fontSize = 12.sp, color = secondaryText,
                    )
                }
                stop.candidates.forEach { charger ->
                    Text(
                        listOfNotNull(
                            charger.name,
                            charger.maxPowerKw?.let { "$it kW" },
                            charger.operatorName,
                        ).joinToString(" · "),
                        fontSize = 12.sp, color = secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Text(EvChargingPolicy.disclaimer(czech), fontSize = 11.sp, color = secondaryText)
    }
}

@Composable
private fun RouteOverviewSection(model: AppModel, d: DirectionsState, r: Route) {
    val dark = LocalDark.current
    val restrictions = remember(r.id, model.tollInfoById[r.id], d.avoidNames, model.routeOptions, AppSettings.cleanCar) {
        RouteOverview.restrictions(
            r,
            tollInfo = model.tollInfoFor(r.id),
            cleanCar = AppSettings.cleanCar,
            avoidNames = d.avoidNames,
            options = model.routeOptions,
        )
    }
    if (r.mode == TravelMode.WALK || r.mode == TravelMode.BIKE) {
        LaunchedEffect(r.id, r.mode) { model.loadRouteElevation(r) }
    }
    val steps = remember(r.id) { RouteOverview.steps(r) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(NavText.routeOverview, fontSize = KType.headline, fontWeight = FontWeight.SemiBold, color = primaryText)
        // The card exists only when at least one row below actually renders — toll evidence,
        // clean-air/charge names, avoided/requested avoidances, or evidenced surface flags.
        val showRestrictions = restrictions.tollEvidence != TollEvidence.UNKNOWN ||
            restrictions.cleanAirZoneNames.isNotEmpty() || restrictions.chargeNames.isNotEmpty() ||
            restrictions.avoidedRoadNames.isNotEmpty() || restrictions.requestedAvoidOptions.isNotEmpty() ||
            restrictions.ferryEvidence || restrictions.stairsEvidence || restrictions.unpavedEvidence
        if (showRestrictions) {
            Column(
                Modifier.fillMaxWidth().glass(RoundedCornerShape(18.dp)).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(NavText.restrictions, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = primaryText)
                when (restrictions.tollEvidence) {
                    TollEvidence.HAS_TOLLS -> Text(
                        NavText.tollsOnRoute(restrictions.tollNames.joinToString(", ")),
                        fontSize = 13.sp, color = primaryText,
                    )
                    TollEvidence.TOLL_FREE_CONFIRMED -> Text(
                        NavText.tollsConfirmedNone, fontSize = 13.sp, color = primaryText,
                    )
                    TollEvidence.UNKNOWN -> Unit
                }
                restrictions.cleanAirZoneNames.forEach { name ->
                    Text(NavText.cleanAirZoneOnRoute(name), fontSize = 13.sp, color = primaryText)
                }
                restrictions.chargeNames.forEach { name ->
                    Text(NavText.chargeOnRoute(name), fontSize = 13.sp, color = primaryText)
                }
                if (restrictions.avoidedRoadNames.isNotEmpty()) {
                    Text(NavText.avoidedRoads(restrictions.avoidedRoadNames.joinToString(", ")),
                        fontSize = 13.sp, color = secondaryText)
                }
                if (restrictions.requestedAvoidOptions.isNotEmpty()) {
                    Text(
                        NavText.requestedAvoidances(
                            restrictions.requestedAvoidOptions.sortedBy { it.ordinal }.joinToString(", ") { NavText.routeOption(it) }
                        ),
                        fontSize = 13.sp, color = secondaryText,
                    )
                }
                if (restrictions.ferryEvidence) Text(NavText.ferryOnRoute, fontSize = 13.sp, color = primaryText)
                if (restrictions.stairsEvidence) Text(NavText.stairsOnRoute, fontSize = 13.sp, color = primaryText)
                if (restrictions.unpavedEvidence) Text(NavText.unpavedOnRoute, fontSize = 13.sp, color = primaryText)
            }
        }
        RouteWeatherCard(model, r)
        if (r.mode == TravelMode.DRIVE) EvChargingCard(model, r)
        SimulateRouteRow(model, d)
        GpxExportRow(model, r)
        if (r.mode == TravelMode.WALK || r.mode == TravelMode.BIKE) {
            val elevation = model.routeElevation.takeIf { model.elevationRouteId == r.id }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 44.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Filled.Terrain, null, tint = secondaryText, modifier = Modifier.size(18.dp))
                when {
                    elevation != null -> Text(
                        NavText.elevationSummary(
                            Fmt.distance(elevation.ascentMeters),
                            Fmt.distance(elevation.descentMeters),
                            "${Fmt.distance(elevation.minMeters)}–${Fmt.distance(elevation.maxMeters)}",
                        ),
                        fontSize = 13.sp, color = primaryText, maxLines = 2,
                    )
                    model.routeElevationLoading || model.elevationRouteId != r.id -> {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text(NavText.elevationLoading, fontSize = 13.sp, color = secondaryText)
                    }
                    else -> Text(NavText.elevationUnavailable, fontSize = 13.sp, color = secondaryText)
                }
            }
        }
        steps.forEach { step ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 44.dp)
                    .semantics {
                        role = Role.Button
                        contentDescription = SpokenText.forScreen(step.instruction)
                    }
                    .tap { model.openPlannerJunctionPreview(step.originalIndex) }
                    .padding(vertical = 9.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Icon(maneuverIcon(step.type), null, tint = primaryText, modifier = Modifier.size(30.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        SpokenText.forScreen(step.instruction), fontSize = 18.sp,
                        fontWeight = FontWeight.Medium, color = primaryText,
                    )
                    step.road?.let { Text(it, fontSize = KType.subheadline, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    if (step.distanceMeters > 0) {
                        Text(Fmt.distance(step.distanceMeters), fontSize = KType.subheadline, color = secondaryText)
                    }
                }
                val complexKind = step.complexKind
                if (complexKind != null) {
                    Box(
                        Modifier.clip(CircleShape).background(Vela.tonal(dark)).padding(horizontal = 8.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            NavText.junctionKind(complexKind),
                            fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = primaryText, maxLines = 1,
                        )
                    }
                }
            }
            HorizontalDivider(Modifier.padding(start = 44.dp))
        }
        if (steps.isEmpty()) {
            Text(NavText.pick("Žádné kroky.", "No steps."), fontSize = 15.sp, color = secondaryText)
        }
    }
}

/**
 * C8 inline junction preview card: the maneuver, its verified lane strip when it has one,
 * prev/next through the overview rows and Close. Closing restores the exact pre-preview
 * selection, detent and camera (see [AppModel.closePlannerJunctionPreview]).
 */
@Composable
private fun PlannerJunctionPreviewCard(model: AppModel, d: DirectionsState) {
    val dark = LocalDark.current
    val density = LocalDensity.current
    val index = model.plannerPreviewIndex ?: return
    val r = d.route ?: return
    val maneuver = r.maneuvers.getOrNull(index) ?: return
    val position = model.plannerPreviewPosition(r)
    val lanes = LaneGuide.strip(maneuver)
    Column(
        // Compact cap (<=200dp, scrollable beyond): AppModel framing reserves sheet + this
        // cap + gap, measured back via onSizeChanged, so the framed junction always sits
        // in the unobscured strip above this card.
        Modifier.fillMaxWidth().heightIn(max = 200.dp)
            .onSizeChanged { model.measurePlannerPreviewCard(with(density) { it.height.toDp().value }) }
            .verticalScroll(rememberScrollState())
            .glass(RoundedCornerShape(24.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(maneuverIcon(maneuver.type), null, tint = primaryText, modifier = Modifier.size(28.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    SpokenText.forScreen(maneuver.instruction), fontSize = 17.sp,
                    fontWeight = FontWeight.Bold, color = primaryText, maxLines = 2,
                )
                val sub = listOfNotNull(
                    maneuver.road,
                    if (maneuver.distanceMeters > 0) Fmt.distance(maneuver.distanceMeters) else null,
                    RouteOverview.complexKind(maneuver)?.let { NavText.junctionKind(it) },
                ).joinToString(" · ")
                if (sub.isNotBlank()) {
                    Text(sub, fontSize = 13.sp, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Box(
                Modifier.size(44.dp).clip(CircleShape).background(Vela.chip(dark))
                    .semantics { contentDescription = NavText.close }
                    .tap { model.closePlannerJunctionPreview() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Close, NavText.close, tint = primaryText, modifier = Modifier.size(20.dp))
            }
        }
        if (lanes != null) {
            LaneStrip(lanes, maneuver.type)
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (position != null) {
                Text(
                    "${position.first} / ${position.second}",
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = secondaryText,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            val atStart = position != null && position.first <= 1
            val atEnd = position != null && position.second > 0 && position.first >= position.second
            Box(
                Modifier.size(44.dp).clip(CircleShape).background(Vela.chip(dark))
                    .semantics { contentDescription = NavText.previousStep }
                    .tap { if (!atStart) model.plannerPreviewStep(-1) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.KeyboardArrowLeft, NavText.previousStep,
                    tint = if (atStart) secondaryText.copy(alpha = 0.75f) else primaryText,
                    modifier = Modifier.size(22.dp),
                )
            }
            Box(
                Modifier.size(44.dp).clip(CircleShape).background(Vela.chip(dark))
                    .semantics { contentDescription = NavText.nextStep }
                    .tap { if (!atEnd) model.plannerPreviewStep(1) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight, NavText.nextStep,
                    tint = if (atEnd) secondaryText.copy(alpha = 0.75f) else primaryText,
                    modifier = Modifier.size(22.dp),
                )
            }
            Box(
                Modifier.heightIn(min = 44.dp).clip(CircleShape).background(Vela.chip(dark))
                    .tap { model.closePlannerJunctionPreview() }.padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(NavText.close, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1)
            }
        }
    }
}

/** The steps worth saying, each with the length of the quiet name changes after it added on. */
@Composable
fun StepsList(route: Route, from: Int = 0, onStepTap: ((Int) -> Unit)? = null) {
    // E3: rows keep ORIGINAL maneuver indices (silent merges fold distance into the previous
    // row without renumbering), so a navigation tap previews the exact maneuver tapped.
    val shown = remember(route.id, from) { UpcomingSteps.displayRows(route, from) }
    Column {
        shown.forEach { row ->
            val m = row.maneuver
            Row(
                Modifier.fillMaxWidth()
                    .then(if (onStepTap != null) Modifier.tap { onStepTap(row.originalIndex) } else Modifier)
                    .padding(vertical = 9.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Icon(maneuverIcon(m.type), null, tint = primaryText, modifier = Modifier.size(30.dp))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(SpokenText.forScreen(m.instruction), fontSize = 18.sp, fontWeight = FontWeight.Medium, color = primaryText)
                    m.laneHint?.let { Text(it, fontSize = KType.subheadline, color = secondaryText) }
                    if (row.distanceMeters > 0) Text(Fmt.distance(row.distanceMeters), fontSize = KType.subheadline, color = secondaryText)
                }
            }
            HorizontalDivider(Modifier.padding(start = 44.dp))
        }
    }
}

private fun clock(t: Long) = Fmt.time(t)

/** The Transit tab: each trip as a row of line chips with its times, the picked one's legs below. */
@Composable
fun TransitBody(model: AppModel, state: DirectionsState) {
    val trips = state.trips
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TripScheduleControl(model, state)
        when {
            trips == null -> Row(Modifier.padding(vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(state.tripsError ?: "Finding departures…", color = secondaryText, maxLines = 2)
            }
            trips.isEmpty() -> Text(
                state.tripsError ?: NavText.pick("Zde nebyly nalezeny žádné spoje MHD.", "No transit trips found here."),
                fontSize = KType.subheadline, color = secondaryText, modifier = Modifier.padding(vertical = 16.dp),
            )
            else -> {
                val rows = remember(trips, state.arriveBy, state.transitTime) {
                    TransitComparison.rows(trips, state.arriveBy, state.transitTime ?: nowMillis())
                }
                val axisMax = remember(rows) { TransitTimeline.axisMaxSeconds(rows.map { it.trip }) }
                Text(
                    NavText.pick("${rows.size} spojení", "${rows.size} connections") +
                        if (state.transitPageStatus == TransitPlanPageStatus.ONE_ITINERARY)
                            " · " + NavText.pick("jediné dostupné", "only available")
                        else "",
                    fontSize = KType.subheadline, fontWeight = FontWeight.Bold, color = primaryText,
                )
                if (state.transitPageStatus == TransitPlanPageStatus.OFFLINE_CACHE ||
                    state.transitFetchedAtMillis != null && state.transitPageStatus == TransitPlanPageStatus.PARTIAL
                ) {
                    Text(
                        NavText.pick("Spojení z mezipaměti (offline).", "Connections from offline cache."),
                        fontSize = KType.caption, color = secondaryText, maxLines = 2,
                    )
                }
                rows.forEach { row ->
                    val tripIndex = trips.indexOfFirst { it.id == row.trip.id }
                    TripRow(
                        model = model,
                        row = row,
                        picked = row.trip.id == state.pickedTrip?.id,
                        axisMaxSeconds = axisMax,
                    ) {
                        if (tripIndex >= 0) model.selectTrip(tripIndex)
                    }
                }
                // Earlier/Later paging retains list position and the picked trip (AppModel).
                // H-review: a button is shown only while its cursor exists, never as a
                // dead tap when the provider has no further page in that direction.
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    state.transitPrevCursor?.let { cursor ->
                        PillButton(
                            NavText.pick("Dříve", "Earlier"), Icons.Filled.ArrowBack,
                        ) {
                            model.loadTransitPage(cursor, later = false)
                        }
                    }
                    state.transitNextCursor?.let { cursor ->
                        PillButton(
                            NavText.pick("Později", "Later"), Icons.Filled.ArrowForward,
                            filled = true,
                        ) {
                            model.loadTransitPage(cursor, later = true)
                        }
                    }
                }
                state.pickedTrip?.let { t ->
                    Text("Steps", fontSize = KType.headline, fontWeight = FontWeight.SemiBold, color = primaryText, modifier = Modifier.padding(top = 6.dp))
                    TransitSteps(model, t)
                }
                val sources = trips.map { it.provider.label }.distinct()
                Text(
                    (if (trips.any { it.realtime }) NavText.liveTimes else NavText.timetable) +
                        NavText.pick(" · ze zdroje ", " · from ") + (
                        if (sources.size <= 1) trips.firstOrNull()?.provider?.label.orEmpty()
                        else NavText.pick("Automaticky (", "Automatic (") + sources.joinToString(" + ") + ")"
                        ),
                    fontSize = KType.caption, color = secondaryText,
                )
                state.transitFetchedAtMillis?.let { fetched ->
                    Text(
                        NavText.pick("Aktualizováno ", "Updated ") + Fmt.time(fetched),
                        fontSize = KType.caption, color = secondaryText, maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * H2 shared-axis timeline: walk / wait / ride segments on one common time axis.
 * H-review: segment weights are true fractions of [axisMaxSeconds] and a trailing
 * spacer keeps shorter trips proportionally shorter (the bar is not stretched to
 * full width per card). Walks draw as dots, waits as a transparent gap with an
 * outline, rides solid in the line colour.
 */
@Composable
private fun TransitTimelineBar(trip: TransitTrip, axisMaxSeconds: Double) {
    val dark = LocalDark.current
    val segments = remember(trip.id) { TransitTimeline.segments(trip) }
    if (segments.isEmpty()) return
    val totalSeconds = segments.maxOfOrNull { it.endOffsetSeconds } ?: 0.0
    val remaining = if (axisMaxSeconds > totalSeconds) axisMaxSeconds - totalSeconds else 0.0
    Row(
        Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp))
            .background(Vela.chip(dark)),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        segments.forEach { segment ->
            val leg = trip.legs.getOrNull(segment.legIndex)
            val weight = segment.fractionOf(axisMaxSeconds).toFloat()
            when (segment.kind) {
                TransitTimelineKind.WALK -> {
                    val dotColor = Color(0xFF94A3B8).copy(alpha = 0.9f)
                    Canvas(Modifier.weight(weight).fillMaxHeight()) {
                        val radius = size.height * 0.30f
                        val step = radius * 2.8f
                        var x = radius
                        while (x <= size.width - radius + 0.5f) {
                            drawCircle(dotColor, radius = radius, center = Offset(x, size.height / 2f))
                            x += step
                        }
                    }
                }
                TransitTimelineKind.WAIT -> Box(
                    Modifier.weight(weight).fillMaxHeight()
                        .border(1.dp, Color(0xFF64748B).copy(alpha = 0.55f), RoundedCornerShape(3.dp)),
                )
                TransitTimelineKind.RIDE -> {
                    val color = leg?.let {
                        Color(0xFF000000 or TransitStyle.mapColor(it, dark))
                    } ?: Color(0xFF64748B)
                    Box(
                        Modifier.weight(weight).fillMaxHeight()
                            .clip(RoundedCornerShape(3.dp)).background(color),
                    )
                }
            }
        }
        if (remaining > 0.0 && axisMaxSeconds > 0.0) {
            Spacer(Modifier.weight((remaining / axisMaxSeconds).toFloat()).fillMaxHeight())
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TransitLineSheet(model: AppModel, state: TransitLineState) {
    val dark = LocalDark.current
    val trip = state.shownTrip
    // Board-opened detail uses the verified exact ride only; planner trip opens keep the
    // ordinary first ride. No blind firstOrNull fallback can show the opposite direction.
    val ride = if (state.boarding != null) state.exactRide else trip?.rides?.firstOrNull()
    val boardingRide = if (state.boarding != null) state.exactRide
        else trip?.rides?.firstOrNull { it.tripId == state.boarding?.tripId } ?: ride
    // F2: the verified boarding occurrence (sequence/time/platform aware) - a loop's
    // second visit to the same stop resolves to the exact call the rider tapped.
    val exactSplit = state.exactSplit
    val allStops = exactSplit?.orderedStops?.takeIf { it.isNotEmpty() }
        ?: trip?.rides?.flatMap { it.stopTimes }.orEmpty()
    val allVisits = TransitLayers.stopVisits(allStops)
    val boardIndex = exactSplit?.boardIndex ?: if (state.boarding == null) -1
        else TransitExactTripPolicy.resolveBoardIndex(allStops, state.boarding) ?: -1
    // A full service is shown from its first to its last call, even when opened from a board.
    // Only a provider that really returned the selected section is trimmed to that section;
    // "From this stop" (F2) trims at (and includes) the boarding occurrence instead.
    val visits = when {
        state.boarding != null && state.mine == null && state.fromThisStop && boardIndex >= 0 ->
            allVisits.drop(boardIndex)
        state.boarding != null && state.mine == null && !state.fullService && boardIndex >= 0 ->
            allVisits.drop(boardIndex + 1)
        else -> allVisits
    }
    fun isSelectedVisit(visit: TransitLayers.TransitStopVisit): Boolean =
        visit.stop.id != null && visit.stop.id == state.selectedStopId &&
            (state.selectedStopOccurrence == null || visit.occurrenceIndex == state.selectedStopOccurrence)
    val lineExact = state.boarding != null && state.mine == null
    val lineMineRide = state.mine?.rides?.firstOrNull { it.tripId == state.boarding?.tripId }
        ?: state.mine?.rides?.firstOrNull()
    val selectedVisit = visits.firstOrNull { isSelectedVisit(it) }
    val lineChosen = selectedVisit?.stop?.id ?: state.selectedStopId ?: lineMineRide?.toStopId ?: boardingRide?.toStopId
    val lineChosenOccurrence = if (selectedVisit != null) selectedVisit.occurrenceIndex else state.selectedStopOccurrence
    val lineCanStart = trip != null && !state.loading && (!lineExact || state.selectedStopId != null)
    val lineIdentity = ride?.let { TransitLineIdentity.of(it) }
    val lineFavorite = lineIdentity != null && lineIdentity.key in AppSettings.favoriteTransitLines
    BoxWithConstraints(Modifier.fillMaxSize()) {
        androidx.compose.ui.backhandler.BackHandler { model.closeTransitLine() }
        val density = LocalDensity.current
        val statusTop = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
        val navBottom = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
        val minimumH = 74.dp + navBottom
        // Measured compact content (grabber + header row + hint/Start row), measured UNCLAMPED
        // below: the old fixed 112dp collapsed height was smaller than its own content, so the
        // Start/hint row clipped on first open. Fallbacks are the typical natural heights; the
        // measured values replace them as soon as the rows lay out (and at large Dynamic Type).
        val tripKey = state.tripId + ":" + (state.boarding?.tripId ?: "")
        var measuredHeaderPx by remember(tripKey) { mutableIntStateOf(0) }
        var measuredCompactRowPx by remember(tripKey) { mutableIntStateOf(0) }
        val collapsedContentDp = FirstOpenLayout.compactHeaderHeightDp(
            grabberDp = 30f,
            headerNaturalDp = if (measuredHeaderPx > 0) with(density) { measuredHeaderPx.toDp().value } else 44f,
            compactRowDp = if (measuredCompactRowPx > 0) with(density) { measuredCompactRowPx.toDp().value } else 40f,
            spacingDp = 8f,
            bottomPaddingDp = 12f,
        ).dp
        val collapsedH = maxOf(112.dp, collapsedContentDp) + navBottom
        val midH = maxOf(collapsedH + 42.dp, maxHeight * 0.44f)
        // 10dp is the sheet's outer bottom padding below, 12dp the breathing room at the top:
        // expanded must fit INSIDE both or the panel top overshoots the status area.
        val expandedH = (maxHeight - statusTop - 10.dp - 12.dp).coerceAtLeast(midH)
        val usableHeights = listOf(minimumH, collapsedH, midH, expandedH)
        val usable = PanelDetents.distinctIndices(usableHeights.map { it.value }, 24f).map { usableHeights[it] }
        var panelHeight by remember(tripKey, maxHeight) {
            mutableStateOf(usable.getOrElse(1) { usable.first() })
        }
        // If the measured collapse height grows (async trip load, larger type) while the panel
        // still sits at the previous collapsed height, follow it — never fight a user drag.
        var sheetDragging by remember(tripKey) { mutableStateOf(false) }
        var previousCollapsedH by remember(tripKey) { mutableStateOf(collapsedH) }
        LaunchedEffect(collapsedH, sheetDragging) {
            if (!sheetDragging) {
                if (panelHeight == previousCollapsedH) panelHeight = collapsedH
                previousCollapsedH = collapsedH
            }
        }
        val compact = panelHeight <= collapsedH + 18.dp
        // A different trip (or boarding run) starts its stop list at the top; the same trip
        // keeps its scroll position across refreshes.
        val listState = remember(tripKey) { LazyListState() }
        fun settle(velocity: Float) {
            val target = when {
                velocity < -450f -> expandedH
                velocity > 450f -> usable.first()
                else -> usable[PanelDetents.nearestIndex(usable.map { it.value }, panelHeight.value)]
            }
            panelHeight = target
        }
        // At the very top of the stop list a downward drag moves the whole panel; inside the list
        // the normal scroll wins. This is the one nested-scroll hand-off, not a second drag layer.
        val nested = remember(listState, minimumH, expandedH) {
            object : NestedScrollConnection {
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    if (available.y < 0f && !listState.canScrollBackward) {
                        panelHeight = (panelHeight + with(density) { available.y.toDp() }).coerceIn(minimumH, expandedH)
                        return available
                    }
                    return Offset.Zero
                }
            }
        }
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 10.dp)
                .padding(bottom = 10.dp)
                .height(panelHeight)
                .navigationBarsPadding()
                .onSizeChanged { model.setTransitLineSheetHeight(with(density) { it.height.toDp().value }) }
                .shadow(if (dark) 16.dp else 12.dp, RoundedCornerShape(28.dp))
                .auroraPanel(RoundedCornerShape(28.dp)),
        ) {
            Box(
                Modifier.fillMaxWidth().height(30.dp)
                    .draggable(
                        state = rememberDraggableState { deltaPx ->
                            panelHeight = (panelHeight - with(density) { deltaPx.toDp() }).coerceIn(minimumH, expandedH)
                        },
                        orientation = Orientation.Vertical,
                        onDragStarted = { sheetDragging = true },
                        onDragStopped = { sheetDragging = false; settle(it) },
                    )
                    .clickable { panelHeight = if (compact) midH else collapsedH }
                    .semantics {
                        contentDescription = if (compact) "Expand line detail" else "Collapse line detail"
                        customActions = listOf(
                            CustomAccessibilityAction("Collapse") { panelHeight = collapsedH; true },
                            CustomAccessibilityAction("Expand") { panelHeight = expandedH; true },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                AuroraSheetGrabber()
            }
            Column(
                Modifier.fillMaxWidth().weight(1f).padding(horizontal = 18.dp).padding(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(Modifier.fillMaxWidth().onSizeChanged { measuredHeaderPx = it.height }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    // F2 review: while the exact service loads, the tapped departure's own
                    // mode/line chip shows immediately — never a blank header or a raw trip id.
                    val boardingLeg = ride ?: state.boarding?.let { b ->
                        TransitLeg(false, b.mode, routeType = b.routeType, line = b.line,
                            color = b.color, textColor = b.textColor)
                    }
                    if (boardingLeg != null) LineChip(boardingLeg)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(if (state.loading && trip == null && ride == null) NavText.loadingLine else NavText.lineDetail,
                            fontSize = KType.headline, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            ride?.let { listOfNotNull(it.headsign?.let { h -> "→ $h" }, it.agencyName).joinToString(" · ") }
                                ?: state.boarding?.let { b ->
                                    listOfNotNull(
                                        b.headsign?.let { h -> "→ $h" },
                                        b.depart?.let { Fmt.time(it) },
                                        b.stopName.takeIf { it.isNotBlank() },
                                    ).joinToString(" · ")
                                }
                                ?: "",
                            fontSize = KType.caption, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        if (state.loading && state.boarding != null) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                Text(NavText.loadingLine, fontSize = 11.sp, color = secondaryText, maxLines = 1)
                            }
                        }
                    }
                    if (model.transitLineManualCamera) {
                        Box(Modifier.size(44.dp).clip(CircleShape).tap { model.fitTransitLineTrip(force = true) }
                            .semantics { contentDescription = NavText.fitTrip },
                            contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.ZoomIn, NavText.fitTrip, tint = Aurora.accent(dark), modifier = Modifier.size(22.dp))
                        }
                    }
                    if (lineIdentity != null) {
                        Box(Modifier.size(44.dp).clip(CircleShape).tap { model.toggleFavoriteLine(lineIdentity) }
                            .semantics { contentDescription = if (lineFavorite) NavText.unfavoriteLine else NavText.favoriteLine },
                            contentAlignment = Alignment.Center) {
                            Icon(if (lineFavorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                                if (lineFavorite) NavText.unfavoriteLine else NavText.favoriteLine,
                                tint = if (lineFavorite) Vela.star else secondaryText, modifier = Modifier.size(22.dp))
                        }
                    }
                    if (lineCanStart) {
                        Box(Modifier.size(44.dp).clip(CircleShape).tap {
                            if (boardingRide?.cancelled == true) model.notice = "Choose another service from the trip list."
                            else model.startTransitNavigation(trip, state.boarding, lineChosen, lineChosenOccurrence)
                        }.semantics { contentDescription = "Start navigation" }, contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Navigation, null, tint = Aurora.accent(dark), modifier = Modifier.size(22.dp))
                        }
                    }
                    Box(Modifier.size(44.dp).clip(CircleShape).tap { panelHeight = collapsedH }.semantics { contentDescription = "Collapse line detail" },
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.KeyboardArrowDown, null, tint = primaryText, modifier = Modifier.size(22.dp))
                    }
                    Box(Modifier.size(44.dp).clip(CircleShape).tap { model.closeTransitLine() }.semantics { contentDescription = "Close line detail" },
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Close, null, tint = primaryText, modifier = Modifier.size(22.dp))
                    }
                }
                // C1: opened from a live vehicle — show its feed truth, never a guess.
                state.vehicleRun?.let { ctx ->
                    val liveVehicle = remember(ctx.vehicleId, model.mapTick) {
                        model.kiteMap?.transitVehicles?.firstOrNull { it.id == ctx.vehicleId }
                    }
                    val progress = remember(liveVehicle, ride) {
                        val path = ride?.let { TransitGeometry.mapPath(it) ?: it.path }.orEmpty()
                        liveVehicle?.let { VehicleRunProgressPolicy.progress(path, it, nowMillis()) }
                    }
                    val observedAt = liveVehicle?.positionAt ?: ctx.observedAt
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            listOfNotNull(
                                ctx.provider.label,
                                ctx.upstreamSource,
                                observedAt?.let { Fmt.time(it) },
                                ctx.delayMinutes?.takeIf { it != 0 }?.let { d ->
                                    if (d > 0) "$d min" else "${-d} min"
                                },
                            ).joinToString(" · "),
                            fontSize = 12.sp, color = secondaryText, maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            when {
                                state.vehicleRunResolution == "line_variant" -> NavText.pick(
                                    "Ověřená varianta linky — přesný spoj není k dispozici.",
                                    "Verified line variant — the exact run is unavailable.",
                                )
                                trip == null && !state.loading -> state.error ?: NavText.pick(
                                    "Přesná trasa tohoto vozidla není k dispozici.",
                                    "Exact route geometry is unavailable for this vehicle.",
                                )
                                progress?.trustworthy == true -> NavText.pick(
                                    "Průběh podle živé polohy vozidla.",
                                    "Progress from the vehicle's live position.",
                                )
                                liveVehicle != null -> NavText.pick(
                                    "Živý průběh nelze spolehlivě určit (stará nebo vzdálená poloha).",
                                    "Live progress cannot be trusted (stale or off-route position).",
                                )
                                else -> NavText.pick(
                                    "Vozidlo teď není v živém zdroji.",
                                    "This vehicle is not in the live feed right now.",
                                )
                            },
                            fontSize = 12.sp, color = secondaryText, maxLines = 3,
                        )
                    }
                }
                if (compact) {
                    val exactDeparture = state.boarding != null && state.mine == null
                    val mineRide = state.mine?.rides?.firstOrNull { it.tripId == state.boarding?.tripId }
                        ?: state.mine?.rides?.firstOrNull()
                    val chosenVisit = visits.firstOrNull { isSelectedVisit(it) }
                    val chosenStop = chosenVisit?.stop?.id ?: state.selectedStopId ?: mineRide?.toStopId ?: boardingRide?.toStopId
                    val chosenOccurrence = if (chosenVisit != null) chosenVisit.occurrenceIndex else state.selectedStopOccurrence
                    val canStart = trip != null && !state.loading && (!exactDeparture || state.selectedStopId != null)
                    Row(Modifier.fillMaxWidth().layout { measurable, constraints ->
                        // Second row in the column: panel remaining-height would clamp it, so
                        // measure unclamped and place clamped (same seam as BottomSheet).
                        val placed = measurable.measure(constraints.copy(maxHeight = Constraints.Infinity))
                        if (measuredCompactRowPx != placed.height) measuredCompactRowPx = placed.height
                        val h = minOf(placed.height, constraints.maxHeight)
                        layout(placed.width, h) { placed.placeRelative(0, 0) }
                    }, verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Tap or drag up for stops and start", fontSize = KType.caption, color = secondaryText,
                            maxLines = 2, modifier = Modifier.weight(1f))
                        if (canStart) {
                            PillButton("Start", Icons.Filled.Navigation, filled = true) {
                                if (boardingRide?.cancelled == true) model.notice = "Choose another service from the trip list."
                                else model.startTransitNavigation(trip, state.boarding, chosenStop, chosenOccurrence)
                            }
                        }
                    }
                } else {
                    if (state.loading) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("Loading the whole service…", fontSize = KType.caption, color = secondaryText)
                    }
                    val exactDeparture = state.boarding != null && state.mine == null
                    val mineRide = state.mine?.rides?.firstOrNull { it.tripId == state.boarding?.tripId }
                        ?: state.mine?.rides?.firstOrNull()
                    val chosenVisit = visits.firstOrNull { isSelectedVisit(it) }
                    val chosenStop = chosenVisit?.stop?.id ?: state.selectedStopId ?: mineRide?.toStopId ?: boardingRide?.toStopId
                    val chosenOccurrence = if (chosenVisit != null) chosenVisit.occurrenceIndex else state.selectedStopOccurrence
                    if (trip != null && !state.loading) {
                        if (exactDeparture && state.selectedStopId == null) {
                            Text("Choose where you get off in the list below, then start.", fontSize = KType.caption, color = secondaryText)
                        } else {
                            AuroraPrimaryButton(
                                title = if (boardingRide?.cancelled == true) "Cancelled · choose another" else "Start navigation",
                                icon = Icons.Filled.Navigation,
                                subtitle = boardingRide?.let { "${it.line.ifEmpty { it.mode }} · ${it.fromName} → ${it.toName}" },
                                modifier = Modifier.fillMaxWidth(),
                                height = 48.dp,
                            ) {
                                if (boardingRide?.cancelled == true) model.notice = "Choose another service from the trip list."
                                else model.startTransitNavigation(trip, state.boarding, chosenStop, chosenOccurrence)
                            }
                        }
                    }
                    model.transitStartError?.let { Text(it, fontSize = KType.caption, color = Vela.closed) }
                    state.error?.let { Text(it, fontSize = KType.caption, color = secondaryText) }
                    trip?.note?.let { Text(it, fontSize = KType.caption, color = if (trip.cancelled) Vela.closed else secondaryText) }
                    if (!state.loading && state.trip != null && !state.fullService) {
                        Text("The provider returned only the selected section; Kite does not label it as the whole service.",
                            fontSize = KType.caption2, color = secondaryText)
                    }
                    if (state.mine != null && state.trip != null && state.mine?.serviceKey != state.trip?.serviceKey && state.fullService) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(true to "Whole service", false to "My section").forEach { (full, label) ->
                                val active = state.showFull == full
                                Text(label, fontSize = KType.caption, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    color = if (active) Color.White else primaryText,
                                    modifier = Modifier.clip(CircleShape)
                                        .background(if (active) Aurora.accent(dark) else Vela.chip(dark))
                                        .tap { model.setTransitLineFull(full) }
                                        .padding(horizontal = 12.dp, vertical = 13.dp))
                            }
                        }
                    }
                    if (exactDeparture && boardIndex > 0 && !state.loading) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(false to NavText.fullTrip, true to NavText.fromThisStop).forEach { (fromOnly, label) ->
                                val active = state.fromThisStop == fromOnly
                                Text(label, fontSize = KType.caption, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    color = if (active) Color.White else primaryText,
                                    modifier = Modifier.heightIn(min = 44.dp).clip(CircleShape)
                                        .background(if (active) Aurora.accent(dark) else Vela.chip(dark))
                                        .tap { model.setTransitLineFromThisStop(fromOnly) }
                                        .padding(horizontal = 12.dp, vertical = 13.dp))
                            }
                        }
                    }
                    if (state.limitedGeometry) {
                        Text(NavText.limitedGeometry, fontSize = KType.caption, color = secondaryText)
                    }
                    ride?.delayMinutes?.takeIf { it != 0 }?.let { late ->
                        Text(
                            if (late > 0) "$late min late · live" else "${-late} min early · live",
                            fontSize = KType.caption, fontWeight = FontWeight.SemiBold,
                            color = if (late > 0) Vela.closed else Vela.open,
                        )
                    }
                    lineIdentity?.let { identity ->
                        val geometry = when (ride?.shapeKind) {
                            "provider" -> NavText.pick("geometrie dopravce", "provider geometry")
                            "stops", "routing" -> NavText.pick("přibližná geometrie zastávek", "approximate stop geometry")
                            else -> NavText.pick("bez geometrie trasy", "no route geometry")
                        }
                        Text(
                            listOfNotNull(
                                ride?.headsign?.let { "→ $it" },
                                identity.provider.label,
                                geometry,
                            ).joinToString(" · "),
                            fontSize = KType.caption2, color = secondaryText, maxLines = 2,
                        )
                        val liveVehicles = TransitLinePolicy.vehiclesOnLine(
                            model.kiteMap?.transitVehicles.orEmpty(), identity,
                        )
                        if (liveVehicles.isNotEmpty()) {
                            Text(
                                "${NavText.liveVehiclesOnLine}: " + liveVehicles.take(3).joinToString(" · ") { v ->
                                    listOf(v.line, v.headsign).filter { !it.isNullOrBlank() }.joinToString(" → ")
                                },
                                fontSize = KType.caption2, color = Aurora.mint(dark), maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    when (ride?.shapeKind) {
                        "stops" -> Text("Approximate stop-to-stop geometry · the provider has no shape for this trip.", fontSize = KType.caption2, color = secondaryText)
                        "straight", "none" -> Text("No map connector · the provider sent no usable shape, so no line is invented.", fontSize = KType.caption2, color = secondaryText)
                    }
                    if (visits.isNotEmpty()) {
                        val transferCandidates = (model.kiteMap?.transitStops.orEmpty() +
                            model.kiteMap?.transitLineStops.orEmpty()).distinctBy { it.pinId }
                        val transferTags = TransitLinePolicy.transferTags(allStops, transferCandidates)
                        LazyColumn(
                            Modifier.fillMaxWidth().weight(1f).nestedScroll(nested),
                            state = listState,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            items(visits, key = { it.key }) { visit ->
                                val stop = visit.stop
                                val selected = isSelectedVisit(visit)
                                val stopIndex = allVisits.indexOfFirst { it.key == visit.key }
                                val beforeBoard = state.boarding != null && state.mine == null && boardIndex >= 0 && stopIndex < boardIndex
                                val boardHere = state.boarding != null && state.mine == null && stopIndex == boardIndex
                                Row(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                        .background(if (selected) Aurora.accent(dark).copy(alpha = 0.13f) else Color.Transparent)
                                        .tap { if (!beforeBoard) model.selectTransitStop(stop, visit.occurrenceIndex) }
                                        .padding(horizontal = 10.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Box(Modifier.size(10.dp).clip(CircleShape).background(if (selected) Aurora.accent(dark) else if (beforeBoard) secondaryText.copy(alpha = 0.75f) else Aurora.mint(dark)))
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                        Text(stop.name, fontSize = KType.subheadline, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (beforeBoard) secondaryText else primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        val sub = listOfNotNull(
                                            if (boardHere) NavText.pick("Nastupte zde", "Board here") else null,
                                            if (transferTags[stopIndex] != null) NavText.transferPoint else null,
                                            stop.platform?.let { NavText.platform(it) },
                                            stop.scheduled?.let { "Scheduled ${Fmt.time(it)}" },
                                        ).joinToString(" · ")
                                        if (sub.isNotEmpty()) Text(sub, fontSize = KType.caption2, color = secondaryText, maxLines = 1)
                                    }
                                    stop.at?.let { at ->
                                        Column(horizontalAlignment = Alignment.End) {
                                            Text(Fmt.time(at), fontSize = KType.subheadline, fontWeight = FontWeight.SemiBold, color = primaryText)
                                            stop.delayMinutes?.takeIf { it != 0 }?.let { late ->
                                                Text(if (late > 0) "+$late" else "$late", fontSize = KType.caption2,
                                                    color = if (late > 0) Vela.closed else Vela.open)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else if (!state.loading) {
                        Text("No ordered stop list is available from the provider.", fontSize = KType.caption, color = secondaryText)
                    }
                    visits.firstOrNull { isSelectedVisit(it) }?.stop?.let { stop ->
                        val providerId = stop.id?.takeUnless { it.startsWith("fallback:") }
                        if (providerId != null) {
                            TextButton(onClick = { model.openStopDepartures(stop) }, modifier = Modifier.align(Alignment.Start)) {
                                Icon(Icons.Filled.Schedule, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Departures at ${stop.name}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    val footer = when {
                        !state.showFull && state.mine != null -> "Your trip section · ${state.provider.label}"
                        state.trip != null && state.error == null && state.fullService ->
                            "${state.provider.label} · whole service from the provider"
                        state.trip != null && state.error == null -> "${state.provider.label} · selected section only"
                        state.mine != null -> "Your trip section · full service unavailable (${state.provider.label})"
                        else -> "Provider detail unavailable · only your section is shown"
                    }
                    Text(footer, fontSize = KType.caption2, color = secondaryText)
                }
            }
        }
    }
}

@Composable
fun TripRow(
    model: AppModel,
    row: TransitComparisonRow,
    picked: Boolean,
    axisMaxSeconds: Double,
    onSelect: () -> Unit,
) {
    val trip = row.trip
    val dark = LocalDark.current
    val firstRide = trip.rides.firstOrNull()
    val leaveIn = row.leaveInMinutes(nowMillis())
    val summary = listOfNotNull(
        listOfNotNull(row.departMillis?.let { clock(it) }, row.arriveMillis?.let { clock(it) })
            .takeIf { it.size == 2 }?.joinToString(" → "),
        Fmt.duration(row.totalSeconds),
        leaveIn?.let {
            when {
                it < 0L -> NavText.pick("Odjel", "Departed")
                it == 0L -> NavText.pick("Odjezd teď", "Leave now")
                else -> NavText.pick("Odjezd za $it min", "Leave in $it min")
            }
        },
        "${trip.transfers} ${NavText.pick("přestupů", "transfers")}",
        firstRide?.fromName,
        firstRide?.headsign?.let { "→ $it" },
    ).joinToString(" · ")
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(if (picked && dark) Aurora.accent(dark).copy(alpha = 0.12f) else Color.Transparent)
            .border(1.5.dp, if (picked) Aurora.accent(dark) else Aurora.border(dark), RoundedCornerShape(18.dp))
            .tap(onSelect)
            .semantics {
                selected = picked
                contentDescription = (if (picked) "Selected, " else "") + summary
            }
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    listOfNotNull(row.departMillis?.let { clock(it) }, row.arriveMillis?.let { clock(it) })
                        .takeIf { it.size == 2 }?.joinToString(" → ") ?: Fmt.duration(row.totalSeconds),
                    fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = primaryText, maxLines = 1,
                )
                Text(
                    listOfNotNull(
                        Fmt.duration(row.totalSeconds),
                        "${trip.transfers} ${NavText.pick("přestupů", "transfers")}",
                        if (row.walkSeconds > 0) NavText.pick(
                            "pěšky ${Fmt.shortDuration(row.walkSeconds)}",
                            "${Fmt.shortDuration(row.walkSeconds)} walk",
                        ) else null,
                    ).joinToString(" · "),
                    fontSize = 13.sp, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (leaveIn != null) {
                Text(
                    when {
                        leaveIn < 0L -> NavText.pick("Odjel", "Departed")
                        leaveIn == 0L -> NavText.pick("Odjezd teď", "Leave now")
                        else -> NavText.pick("Za $leaveIn min", "In $leaveIn min")
                    },
                    fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    color = if (leaveIn < 0L) (if (dark) Vela.closedDark else Vela.closed) else Aurora.accent(dark),
                    maxLines = 1,
                )
            }
        }
        TransitTimelineBar(trip, axisMaxSeconds)
        // H-review: per-leg mode icons and line badges under the timeline. A ride
        // chip opens that exact service's detail (verified trip id, never the line
        // number); between legs the transfer arrow carries the true wait gap.
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            trip.legs.forEachIndexed { idx, leg ->
                if (idx > 0) {
                    val gapSeconds = ((leg.depart ?: 0L) - (trip.legs[idx - 1].arrive ?: 0L)) / 1000.0
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Icon(Icons.Filled.ArrowForward, null, tint = secondaryText, modifier = Modifier.size(13.dp))
                        if (gapSeconds > 0.0) {
                            Text(
                                Fmt.shortDuration(gapSeconds),
                                fontSize = KType.caption, color = secondaryText, maxLines = 1,
                            )
                        }
                    }
                }
                if (leg.isWalk) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Icon(vehicleIcon(leg.vehicle), null, tint = secondaryText, modifier = Modifier.size(14.dp))
                        Text(
                            Fmt.shortDuration(leg.durationSeconds),
                            fontSize = KType.caption, color = secondaryText, maxLines = 1,
                        )
                    }
                } else {
                    Row(
                        Modifier
                            .tap { model.openTransitLine(leg.tripId, trip) }
                            .semantics {
                                contentDescription = listOfNotNull(
                                    leg.line.ifEmpty { leg.vehicle.label },
                                    leg.headsign,
                                ).joinToString(", ")
                            },
                    ) {
                        LineChip(leg)
                    }
                }
            }
        }
        Text(
            listOfNotNull(
                firstRide?.fromName,
                firstRide?.headsign?.let { "→ $it" },
                firstRide?.fromPlatform?.let { NavText.pick("nástupiště", "platform") + " $it" },
                if (trip.realtime) NavText.liveTimes else NavText.timetable,
                firstRide?.delayMinutes?.let { late ->
                    if (late > 0) "+$late min" else if (late < 0) "${late} min" else NavText.pick("na čas", "on time")
                },
            ).joinToString(" · "),
            fontSize = 12.sp, color = secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        if (row.badges.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                row.badges.forEach { badge ->
                    Text(
                        when (badge) {
                            TransitBadge.FASTEST -> NavText.pick("Nejrychlejší", "Fastest")
                            TransitBadge.FEWEST_CHANGES -> NavText.pick("Nejméně přestupů", "Fewest changes")
                            TransitBadge.LEAST_WALKING -> NavText.pick("Nejméně chůze", "Least walking")
                        },
                        fontSize = KType.caption2, fontWeight = FontWeight.Bold, color = Color.White,
                        modifier = Modifier.clip(CircleShape).background(Aurora.accent(dark)).padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun TransitSteps(model: AppModel, trip: TransitTrip) {
    val dark = LocalDark.current
    val timing = TransitTimingRules.of(trip)
    var expandedStops by remember(trip.id) { mutableStateOf<Set<Int>>(emptySet()) }
    fun times(t: Long?, text: String) = t?.let { "${clock(it)}  $text" } ?: text
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        trip.legs.forEachIndexed { idx, leg ->
            timing.waits.firstOrNull { it.legIndex == idx }?.let { wait ->
                Row(
                    Modifier.fillMaxWidth().padding(start = 36.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(Icons.Filled.Schedule, null, tint = Aurora.violet(dark), modifier = Modifier.size(15.dp))
                    Text(
                        times(wait.from, "Wait ${Fmt.duration(wait.seconds)}") + " at ${wait.atName}",
                        fontSize = KType.caption, color = Aurora.violet(dark),
                    )
                    // H2: usable transfer margin from actual walk + departure constraints.
                    val prevWalk = trip.legs.getOrNull(idx - 1)?.takeIf { it.isWalk }
                    val prevArrive = (if (prevWalk != null) trip.legs.getOrNull(idx - 2) else trip.legs.getOrNull(idx - 1))?.arrive
                    when (TransitTransferPolicy.margin(prevArrive, leg.depart, prevWalk?.durationSeconds ?: 0.0)) {
                        TransitTransferMargin.TIGHT -> Text(
                            NavText.pick("Těsný přestup", "Tight transfer"),
                            fontSize = KType.caption, fontWeight = FontWeight.Bold,
                            // H-review/Stage G: the light-mode amber fails on dark sheets.
                            color = if (dark) Color(0xFFFBBF24) else Color(0xFFB45309),
                        )
                        TransitTransferMargin.MISSED -> Text(
                            NavText.pick("Přestup nestihnete", "Connection missed"),
                            fontSize = KType.caption, fontWeight = FontWeight.Bold, color = Vela.closed,
                        )
                        TransitTransferMargin.COMFORTABLE -> Unit
                    }
                }
            }
            val legColor = if (leg.isWalk) secondaryText else Color(0xFF000000 or TransitStyle.baseColor(leg))
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(24.dp)) {
                    Box(Modifier.size(14.dp).clip(CircleShape).background(legColor).border(2.dp, Color.White.copy(alpha = 0.85f), CircleShape))
                    if (idx < trip.legs.lastIndex) {
                        Box(Modifier.padding(top = 4.dp).width(3.dp).height(46.dp).clip(CircleShape).background(legColor.copy(alpha = 0.65f)))
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    if (leg.isWalk) {
                        Text(if (leg.toName.isEmpty() || leg.toName == "END") "Walk to destination" else "Walk to ${leg.toName}", fontSize = KType.subheadline, fontWeight = FontWeight.SemiBold, color = primaryText)
                        Text("${Fmt.duration(leg.durationSeconds)} · ${Fmt.distance(leg.distanceMeters)}", fontSize = KType.caption, color = secondaryText)
                        if (TransitGeometry.mapPath(leg) == null) {
                            Text("Walking route unavailable · follow the stop-to-stop direction.",
                                fontSize = KType.caption2, color = Vela.closed)
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.tap { model.openTransitLine(leg.tripId, trip) }) { LineChip(leg) }
                            leg.headsign?.let { Text("→ $it", fontSize = KType.subheadline, fontWeight = FontWeight.SemiBold, color = primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(leg.fromName, fontSize = KType.subheadline, fontWeight = FontWeight.Bold, color = primaryText, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            leg.depart?.let { Text(clock(it), fontSize = KType.subheadline, fontWeight = FontWeight.Bold, color = primaryText) }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            leg.fromPlatform?.let { platform ->
                                Text(
                                    NavText.pick("nástupiště", "platform") + " $platform",
                                    fontSize = KType.caption, fontWeight = FontWeight.SemiBold, color = primaryText,
                                )
                            }
                            if (leg.cancelled) {
                                Text(
                                    NavText.pick("Zrušeno", "Cancelled"),
                                    fontSize = KType.caption, fontWeight = FontWeight.Bold, color = Vela.closed,
                                )
                            }
                            leg.scheduledDepart?.let { scheduled ->
                                if (leg.depart != null && scheduled != leg.depart) {
                                    Text(
                                        NavText.pick("plán ", "scheduled ") + clock(scheduled),
                                        fontSize = KType.caption, color = secondaryText,
                                    )
                                }
                            }
                            Text(
                                "${leg.stops} stop${if (leg.stops == 1) "" else "s"} · ${Fmt.duration(leg.durationSeconds)}",
                                fontSize = KType.caption, color = secondaryText,
                                modifier = Modifier.tap {
                                    expandedStops = if (idx in expandedStops) expandedStops - idx else expandedStops + idx
                                },
                            )
                            leg.delayMinutes?.let { late ->
                                Text(
                                    if (late > 0) "+$late min late" else if (late < 0) "${-late} min early" else "On time",
                                    fontSize = KType.caption,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (late > 1) Vela.closed else Aurora.mint(dark),
                                )
                            }
                        }
                        if (idx in expandedStops && leg.stopTimes.size > 2) {
                            Column(Modifier.padding(start = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                leg.stopTimes.drop(1).dropLast(1).forEach { stop ->
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(stop.name, fontSize = KType.caption, color = secondaryText, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        (stop.realtime ?: stop.scheduled)?.let {
                                            Text(clock(it), fontSize = KType.caption, color = secondaryText)
                                        }
                                    }
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(leg.toName, fontSize = KType.caption, color = secondaryText, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            leg.arrive?.let { Text(clock(it), fontSize = KType.caption, fontWeight = FontWeight.SemiBold, color = secondaryText) }
                        }
                    }
                }
            }
            HorizontalDivider(Modifier.padding(start = 36.dp), color = Aurora.border(dark))
        }
    }
}

/** A full-screen page with a title bar and Cancel, used for the pickers. */
@Composable
fun PickerPage(title: String, close: () -> Unit, topPanel: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    if (!topPanel) {
        FullScreenDialog(close) {
            val dark = LocalDark.current
            Column(Modifier.fillMaxSize().background(Vela.ground(dark)).systemBarsPadding().imePadding()) {
                PickerHeader(title, close)
                content()
            }
        }
    } else {
        // E2 map-first variant (nav stop search): a compact top panel over the live map —
        // search field + a short bounded results list; the corridor stays visible below and
        // the keyboard-docked list never covers the whole screen.
        val dark = LocalDark.current
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.fillMaxWidth().fillMaxHeight(0.55f)
                    .padding(horizontal = 12.dp).padding(top = 8.dp)
                    .glass(RoundedCornerShape(24.dp))
                    .systemBarsPadding().imePadding().padding(8.dp),
            ) {
                PickerHeader(title, close)
                content()
            }
        }
        androidx.compose.ui.backhandler.BackHandler { close() }
    }
}

@Composable
private fun PickerHeader(title: String, close: () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
        Box(Modifier.align(Alignment.CenterStart).padding(start = 8.dp).heightIn(min = 44.dp)
            .clip(RoundedCornerShape(8.dp)).tap(close).padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center) {
            Text("Cancel", fontSize = KType.body, color = Vela.accentText(LocalDark.current), maxLines = 1)
        }
        // Title reserved clear of the Cancel slot (iOS: Cancel left, actions right),
        // ellipsized instead of running under the button at large type.
        Text(title, fontSize = KType.headline, fontWeight = FontWeight.SemiBold, color = primaryText, maxLines = 2, overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 96.dp))
    }
}

/** The search box at the top of a picker. */
@Composable
fun PickerSearchField(query: String, onQuery: (String) -> Unit, prompt: String, onSearch: () -> Unit) {
    val dark = LocalDark.current
    val requester = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
    Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().height(48.dp).clip(RoundedCornerShape(14.dp))
        .background(Vela.chip(dark)).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Filled.Search, null, tint = secondaryText, modifier = Modifier.size(22.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) Text(prompt, fontSize = KType.body, color = secondaryText)
            BasicTextField(query, onQuery, Modifier.fillMaxWidth().focusRequester(requester), singleLine = true,
                textStyle = TextStyle(fontSize = KType.body, color = primaryText, fontFamily = Rounded), cursorBrush = SolidColor(Vela.accent(dark)),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { onSearch() }))
        }
        if (query.isNotEmpty()) {
            Box(Modifier.size(44.dp).tap { onQuery("") }.semantics { contentDescription = "Clear" }, contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Cancel, null, tint = secondaryText, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/** A section title in a picker list. */
@Composable
fun SectionTitle(text: String) {
    Text(text, fontSize = KType.subheadline, fontWeight = FontWeight.SemiBold, color = secondaryText,
        modifier = Modifier.padding(horizontal = 18.dp).padding(top = 16.dp, bottom = 4.dp))
}

/**
 * At the other end (GitHub #63): a big place's main entrance, to drive to the door instead of the
 * middle of the building, and the car parks near it. Two slim rows, only when there's something to say.
 */
@Composable
fun ArrivalRows(model: AppModel, state: DirectionsState) {
    val dark = LocalDark.current
    val place = state.original ?: state.destination
    var door by remember(place.id) { mutableStateOf<LatLng?>(null) }
    var parks by remember(place.id) { mutableStateOf<List<CarPark>>(emptyList()) }
    var showParks by remember { mutableStateOf(false) }
    LaunchedEffect(place.id) {
        val found = async(Dispatchers.IO) { ArrivalHelp.parking(place.location) }
        if (ArrivalHelp.isBigPlace(place.category)) door = withContext(Dispatchers.IO) { ArrivalHelp.mainEntrance(place.location) }
        // In the order ArrivalHelp ranks them: nearest first, but a tiny unnamed lot doesn't beat a real car park.
        parks = found.await() ?: emptyList()
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val note = state.endNote
        if (note != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(if (note == "Main entrance") Icons.Filled.DoorFront else Icons.Filled.LocalParking, null, tint = Vela.routeBlue, modifier = Modifier.size(20.dp))
                Text(if (note == "Main entrance") "Going to the main entrance" else "Parking at $note", fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    color = primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Text("Undo", fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, color = Vela.accentText(dark), modifier = Modifier.tap { model.endAt(null, null) })
            }
        } else {
            door?.let { dr ->
                Row(Modifier.fillMaxWidth().tap { model.endAt(dr, "Main entrance") }, verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Filled.DoorFront, null, tint = Vela.routeBlue, modifier = Modifier.size(20.dp))
                    Text("Drive to the main entrance", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = primaryText)
                    Text("${Fmt.distance(dr.distanceTo(place.location))} from the pin", fontSize = 14.sp, color = secondaryText)
                }
            }
            if (parks.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().tap { showParks = true }, verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    // The nearest one straight away ("Car park · 3 min walk · Free"); the whole list is a tap away.
                    val near = parks.first()
                    Icon(Icons.Filled.LocalParking, null, tint = Vela.routeBlue, modifier = Modifier.size(20.dp))
                    Column(Modifier.weight(1f, fill = false)) {
                        Text(listOfNotNull(near.name ?: "Car park", "${Fmt.walkMinutes(near.meters)} walk", near.fee?.let { if (it) "Paid" else "Free" })
                            .joinToString(" · "), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (parks.size > 1) Text("Nearest of ${parks.size} near there", fontSize = 14.sp, color = secondaryText, maxLines = 1)
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = secondaryText, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
    if (showParks) {
        ModalBottomSheet(onDismissRequest = { showParks = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Vela.sheet(dark), dragHandle = { AuroraSheetGrabber() }) {
            Column(Modifier.padding(20.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Parking near ${place.name}", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = primaryText,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    CircleIconButton(
                        Icons.Filled.Close,
                        Modifier.semantics { contentDescription = NavText.close },
                    ) { showParks = false }
                }
                LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(parks, key = { it.id }) { c ->
                        Row(Modifier.fillMaxWidth().tap { showParks = false; model.endAt(c.location, c.name ?: "a car park") },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(Icons.Filled.LocalParking, null, tint = Vela.routeBlue, modifier = Modifier.size(28.dp))
                            Column(Modifier.weight(1f)) {
                                Text(c.name ?: "Car park", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(listOfNotNull(c.kind, c.spaces?.let { "$it spaces" }, c.fee?.let { if (it) "Paid" else "Free" }).joinToString(" · "),
                                    fontSize = KType.caption, color = secondaryText)
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text("${Fmt.walkMinutes(c.meters)} walk", fontSize = KType.subheadline, fontWeight = FontWeight.Medium, color = primaryText)
                                Text("Park here", fontSize = KType.caption, fontWeight = FontWeight.SemiBold, color = Vela.routeBlue)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Search for a place to stop at on the way, or choose either trip endpoint. */
@Composable
fun StopPicker(model: AppModel, target: EndpointPickTarget? = null, forNavStop: Boolean = false) {
    val s = AppSettings
    var query by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Place>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    fun close() {
        when (target) {
            EndpointPickTarget.ORIGIN -> model.pickingOrigin = false
            EndpointPickTarget.DESTINATION -> model.pickingDestination = false
            // D6: the navigation variant closes only itself; picking opens the nav-place
            // card, whose own Add stop is the commit (never a silent route change).
            null -> {
                model.itineraryPickingStop = false
                model.itineraryPickingDestination = false
                if (forNavStop) model.addingNavStop = false else model.addingStop = false
            }
        }
    }
    fun run() {
        val q = query.trim()
        if (q.isEmpty()) return
        searching = true
        found = emptyList()
        // Look between you and where you're going, so stops fall along the way.
        val a = model.userLatLng ?: model.viewport.first
        val b = model.directions?.destination?.location ?: model.nav?.destination?.location ?: a
        val mid = LatLng((a.lat + b.lat) / 2, (a.lng + b.lng) / 2)
        val span = max(a.distanceTo(b) * 1.2, 5_000.0)
        job?.cancel()
        job = scope.launch {
            val r = withContext(Dispatchers.IO) { PlaceSearch.search(q, mid, span, !s.noGoogle) }
            if (query.trim() != q) return@launch
            found = r.places.take(30)
            searching = false
        }
    }
    // Results come while typing, like the main search box (a short pause first, so not every letter searches).
    LaunchedEffect(query) {
        if (query.trim().length < 3) { job?.cancel(); found = emptyList(); searching = false; return@LaunchedEffect }
        kotlinx.coroutines.delay(450)
        run()
    }
    val title = when (target) {
        EndpointPickTarget.ORIGIN -> "Start from"
        EndpointPickTarget.DESTINATION -> "Destination"
        null -> "Add stop"
    }
    PickerPage(
        title, ::close,
        topPanel = target == null && (forNavStop || model.itineraryPickingStop || model.itineraryPickingDestination),
    ) {
        PickerSearchField(
            query, { query = it },
            when (target) {
                EndpointPickTarget.ORIGIN -> "Search for a place to start from"
                EndpointPickTarget.DESTINATION -> "Search for a destination"
                null -> "Search for a stop"
            },
            ::run,
        )
        LazyColumn(Modifier.fillMaxSize()) {
            fun pick(p: Place) {
                when (target) {
                    EndpointPickTarget.ORIGIN -> model.setOrigin(p)
                    EndpointPickTarget.DESTINATION -> model.setDestination(p)
                    null -> when {
                        model.itineraryPickingDestination -> model.replaceItineraryDestination(p)
                        model.itineraryPickingStop -> model.addItineraryVisit(p)
                        forNavStop -> model.openNavPlace(p)
                        else -> model.addStop(p)
                    }
                }
                close()
            }
            if (target != null) {
                item {
                    IconRow(Icons.Filled.MyLocation, "Choose on map",
                        if (target == EndpointPickTarget.ORIGIN) "Tap or pan, then use as start" else "Tap or pan, then use as destination") {
                        model.startEndpointPick(target)
                        close()
                    }
                }
                if (target == EndpointPickTarget.ORIGIN) {
                    item {
                        IconRow(Icons.Filled.MyLocation, "My location", "Use the current GPS position when it is ready") {
                            model.setOrigin(null)
                            close()
                        }
                    }
                }
            }
            if (found.isNotEmpty()) {
                item { SectionTitle("Results") }
                items(found, key = { it.id }) { p ->
                    IconRow(Icons.Filled.Place, p.name, p.address, model.userLatLng?.let { Fmt.distance(it.distanceTo(p.location)) }) { pick(p) }
                }
            } else if (searching) {
                item {
                    Row(Modifier.padding(18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Text("Searching…", color = secondaryText)
                    }
                }
            }
            val mine = listOfNotNull(s.home?.let { it to Icons.Filled.Home }, s.work?.let { it to Icons.Filled.Work }) +
                s.saved.take(12).map { it to Icons.Filled.Bookmark }
            if (mine.isNotEmpty() && found.isEmpty()) {
                item { SectionTitle("Your places") }
                items(mine, key = { "mine-" + it.first.id }) { (p, icon) ->
                    IconRow(icon, p.name, p.address, model.userLatLng?.let { Fmt.distance(it.distanceTo(p.location)) }) { pick(p) }
                }
            }
            if (found.isEmpty() && !searching && target == null) {
                item { SectionTitle("Along the way") }
                items(listOf(if (Fmt.yards) "Petrol stations" else "Gas stations", "Coffee", "Restaurants", "EV charging")) { c ->
                    IconRow(Icons.Filled.Search, c) { query = c; run() }
                }
            }
        }
    }
}
