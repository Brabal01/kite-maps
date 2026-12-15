@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.kite.ui

import kotlinx.coroutines.IO

import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight

import kotlinx.coroutines.async

import androidx.compose.animation.*
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.ui.text.drawText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsBike
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.kite.*
import app.kite.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.*

private fun hex(v: Long) = Color(0xFF000000 or v)

/** Turn-by-turn: the see-through turn strip, map buttons, and the slim trip bar. */
@Composable
fun NavigationOverlay(model: AppModel, nav: Navigator) {
    // High-contrast daytime navigation (A6 opt-in): in light appearance the whole navigation
    // stack renders with the dark palette for maximum sunlight readability. Default off.
    // The dark Material scheme + text style come along so AlertDialog/TextButton/Divider
    // never leak light-theme dark ink onto the dark surfaces.
    if (AppSettings.highContrastDayNav && !LocalDark.current) {
        CompositionLocalProvider(LocalDark provides true) {
            MaterialTheme(colorScheme = auroraDarkColorScheme()) {
                CompositionLocalProvider(
                    LocalTextStyle provides androidx.compose.ui.text.TextStyle(
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Default,
                        fontSize = KType.body, color = Aurora.darkTextPrimary,
                    )
                ) { NavigationOverlayContent(model, nav) }
            }
        }
    } else {
        NavigationOverlayContent(model, nav)
    }
}

@Composable
private fun NavigationOverlayContent(model: AppModel, nav: Navigator) {
    val dark = LocalDark.current
    val ctx = Phone
    var showSteps by remember { mutableStateOf(false) }
    var showAlong by remember { mutableStateOf(false) }
    var showLiveShare by remember { mutableStateOf(false) }
    var liveRecipient by remember { mutableStateOf("") }
    var liveMinutes by remember { mutableStateOf<Int?>(30) }
    var liveUntilArrival by remember { mutableStateOf(false) }
    var confirmEnd by remember { mutableStateOf(false) }
    // D2: alternatives start as the compact strip — never expanded, never inheriting a
    // previous sheet's height. Expansion is only by handle/tap during this panel opening.
    var alternativesStripExpanded by remember { mutableStateOf(false) }
    var showMoreActions by remember { mutableStateOf(false) }
    // E2: the ONE overlay owner — exactly one kind wins; Back closes only that level.
    val overlayKind = NavOverlayPresentation.resolve(
        itineraryOpen = nav.itinerary != null && !nav.arrived,
        alternativesOpen = nav.alternativesOpen && !nav.arrived,
        confirmEnd = confirmEnd,
        showSteps = showSteps,
        showAlong = showAlong,
        addingStop = model.addingNavStop,
        placePreview = model.navPlace != null,
        showLayers = model.showLayers,
        showSettings = model.showNavSettings,
        showShare = showLiveShare,
    )
    // Screenshot run: the end trip question.
    if (DemoScript.step == "endtrip") LaunchedEffect(Unit) { kotlinx.coroutines.delay(4000); confirmEnd = true }

    // Every warning that's up, most important first. Only the first gets the big card, like Waze;
    // the rest wait in one small pill. Whatever you'll reach first along the route wins, except a
    // camera while you're over its limit, which always wins (that's the one that costs a fine).
    // An average check and a police aircraft aren't a spot on the road ahead, so they only get the
    // big card when nothing else is up.
    // Traffic jams don't get a big card: they show as a small line under the turn banner instead.
    val alertsUp = buildList {
        if (nav.arrived) return@buildList
        val incidentReportingBlocked = SimulationIsolationPolicy.blocksIncidentReporting(model.simulation.active)
        val ahead = listOfNotNull(
            nav.cameraAhead?.let { NavAlert.CAMERA to it.meters },
            nav.wazeAhead?.takeIf { !incidentReportingBlocked && it.alert.kind != WazeAlert.Kind.JAM }
                ?.let { NavAlert.WAZE to it.meters },
        )
        addAll(ahead.sortedBy { it.second }.map { it.first })
        val cam = nav.cameraAhead
        val limit = cam?.limitKmh ?: nav.speedLimitKmh
        if (cam != null && limit != null && nav.speedMps * 3.6 > limit + 3 && indexOf(NavAlert.CAMERA) > 0) {
            remove(NavAlert.CAMERA); add(0, NavAlert.CAMERA)
        }
        if (nav.averageCheck != null) add(NavAlert.AVERAGE)
        if (nav.aircraftNear != null) add(NavAlert.AIRCRAFT)
    }
    // The warning shown for a few seconds after tapping the "also ahead" pill.
    var peek by remember { mutableStateOf<NavAlert?>(null) }
    LaunchedEffect(peek) { if (peek != null) { delay(4000); peek = null } }
    val mainAlert = peek?.takeIf { it in alertsUp } ?: alertsUp.firstOrNull()
    val others = alertsUp.filter { it != mainAlert }
    // The voice or map view just picked, shown by its button for a moment.
    var buttonNote by remember { mutableStateOf<Pair<String, String>?>(null) }
    LaunchedEffect(buttonNote) { if (buttonNote != null) { delay(2500); buttonNote = null } }
    val north = AppSettings.driveLook == MapLook.NORTH
    val incidentsBlocked = SimulationIsolationPolicy.blocksIncidentReporting(model.simulation.active)
    val risk = nav.policeRisk
    val showRiskChip = !incidentsBlocked && risk != null && !nav.arrived && PoliceRisk.level(risk) != PoliceRisk.Level.LOW
    val previewing = model.previewIndex != null && model.previewRouteId == nav.route.id &&
        model.previewRouteGeneration == nav.routeGeneration
    // One derived GPS state for the whole screen. Navigation's no-fix estimate/lost states take
    // precedence; otherwise the same resolver as the browse card decides the single message.
    val gpsStatus = GpsStatusRules.resolve(
        authorized = LocationService.authorized,
        denied = LocationService.denied,
        systemOff = LocationService.systemOff,
        reducedAccuracy = LocationService.reducedAccuracy,
        hasFix = LocationService.last != null,
        ageMs = LocationService.last?.ageMs,
        accuracyMeters = LocationService.last?.accuracy,
        waitingForFreshFix = model.recenterPending,
        coarseMeters = if (nav.route.mode == TravelMode.WALK) NavMotion.WALK_COARSE_METERS else GpsStatusRules.COARSE_METERS,
        liveFix = LocationService.last?.fromGps ?: true,
    )

    fun etaText(): String {
        // G7: one-time ETA snapshot via the shared localized formatter (explicit tap only).
        val left = nav.progress?.remainingSeconds ?: nav.route.durationSeconds
        val remaining = nav.progress?.remainingMeters
        val snapshot = OneTimeEtaShare.format(
            destination = nav.destination.name,
            remainingDistance = remaining?.let { Fmt.distance(it) } ?: "",
            etaClock = Fmt.arrival(left),
            czech = AppSettings.appLanguage == AppLanguage.CS,
        )
        return "$snapshot\n${nav.destination.shareUrl}"
    }

    // E1: the visible End control — always present in the compact bar (metrics shed first).
    // It only opens the existing confirmation; swiping the bar can never trigger it.
    @Composable
    fun EndPill() {
        if (nav.arrived) return
        Box(
            Modifier.heightIn(min = 44.dp).clip(CircleShape)
                .background(Vela.closed.copy(alpha = if (dark) 0.22f else 0.12f))
                .tap { confirmEnd = true }
                .semantics { contentDescription = NavText.endNavigation }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                NavText.pick("Konec", "End"), fontSize = 14.sp, fontWeight = FontWeight.Bold,
                color = if (dark) hex(0xFCA5A5) else Vela.closed, maxLines = 1,
            )
        }
    }

    fun shareEtaSnapshot() {
        if (!PrivateModePolicy.allowsOneTimeShare(AppSettings.privateMode)) {
            val blocked = OneTimeEtaShare.blockedInPrivateMode(AppSettings.appLanguage == AppLanguage.CS)
            model.notice = blocked
            buttonNote = NavText.shareEta to blocked
            return
        }
        ctx.share(etaText())
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val h = maxHeight
        val w = maxWidth
        val density = LocalDensity.current
        val hud = DrivingLayout.visible(
            heightDp = h.value,
            fontScale = density.fontScale,
            hasLanes = nav.nextManeuver?.usableLanes?.isNotEmpty() == true,
            hasWarning = mainAlert != null,
            hasGps = gpsStatus.visible,
            dark = dark,
        )
        // D1: one pure-core priority for every notice row in the top stack. Maneuver, lanes,
        // the urgent alert and the GPS notice always survive; secondary notices (Then, risk,
        // jam, also-ahead, rerouting, voice-missing) shed together on a tight view so the
        // measured header stays short enough for the puck anchor to clear it.
        val hudNotices = NavHudPriority.notices(
            heightDp = h.value,
            fontScale = density.fontScale,
            hasLanes = DrivingHudItem.LANES in hud,
            hasUrgentAlert = mainAlert != null,
            hasGpsNotice = nav.estimating || nav.gpsLost || gpsStatus.visible,
            hasRisk = showRiskChip,
            hasJam = !incidentsBlocked && nav.wazeAhead?.alert?.kind == WazeAlert.Kind.JAM && !nav.arrived && !confirmEnd,
            hasAlsoAhead = others.isNotEmpty(),
            hasRerouting = nav.rerouting,
            hasVoiceMissing = Voice.missing && nav.voiceMode != VoiceMode.OFF && !nav.arrived,
            hasOffline = nav.offlineGuidance.isOffline && !nav.arrived,
        )
        val navInset = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
        val statusInset = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
        val fontScale = density.fontScale
        val tripStacked = NavHudLayout.TripPanelLayout.stacked(fontScale)
        val tripRowHeight = NavHudLayout.TripPanelLayout.rowDp(fontScale).dp
        val tripArrivalHeight = NavHudLayout.TripPanelLayout.arrivalRowDp(fontScale).dp
        val sideInsets = WindowInsets.safeDrawing.asPaddingValues()
        val sheetWidth = w - 12.dp - sideInsets.calculateStartPadding(androidx.compose.ui.unit.LayoutDirection.Ltr) -
            sideInsets.calculateEndPadding(androidx.compose.ui.unit.LayoutDirection.Ltr)
        val primaryLayout = NavMetricsPolicy.primaryLayout(AppSettings.navMetrics, tripStacked)
        val barLayout = NavCompactBarPolicy.layout(sheetWidth.value, fontScale, nav.arrived)
        val metricBadgeValues = if (nav.arrived) emptyList() else navMetricBadgeValues(nav, model, sheetWidth.value)
        val metricsStripDp = if (metricBadgeValues.isNotEmpty()) 36.dp else 0.dp
        val collapsed = NavHudLayout.TripPanelLayout.collapsedSheetDp(
            fontScale, arrivalRow = !nav.arrived && primaryLayout.showEtaStacked,
        ).dp + metricsStripDp
        val quickControls = NavHudLayout.TripPanelLayout.quickControls(sheetWidth.value, fontScale)
        val expandedBase = minOf(h * 0.56f, 460.dp)
        val offer = nav.fasterOffer?.takeIf { !nav.arrived }
        val alternativesOpen = nav.alternativesOpen && !nav.arrived
        val itineraryOpen = nav.itinerary != null && !nav.arrived
        val expandedTarget = when {
            confirmEnd -> minOf(h * 0.50f, 310.dp)
            alternativesOpen -> if (alternativesStripExpanded) minOf(h * 0.72f, 560.dp) else collapsed + 96.dp
            itineraryOpen -> minOf(h * 0.70f, 540.dp)
            offer != null -> minOf(h * 0.64f, 480.dp)
            nav.arrived -> minOf(h * 0.62f, 380.dp)
            else -> expandedBase
        }
        // With very large Dynamic Type the collapsed row can exceed a short screen's normal
        // expanded target; the sheet must still have a positive, non-inverted range.
        val expandedMax = maxOf(collapsed + 16.dp, minOf(h * 0.92f, expandedTarget))
        var expanded by rememberSaveable(nav.route.id) { mutableStateOf(false) }
        var dragging by remember { mutableStateOf(false) }
        var dragPx by remember { mutableFloatStateOf(0f) }
        var measuredBottomCoverDp by remember { mutableFloatStateOf(0f) }
        // A faster offer or a confirmation card can arrive during a drag. Freeze the expanded
        // height for that gesture and let the settled layout adopt it afterwards.
        var layoutExpandedMax by remember { mutableStateOf(expandedMax) }
        LaunchedEffect(expandedMax, dragging) { if (!dragging) layoutExpandedMax = expandedMax }
        val collapsedPx = with(density) { collapsed.toPx() }
        val expandedPx = with(density) { layoutExpandedMax.toPx() }
        val settledPx = if (expanded) expandedPx else collapsedPx
        val livePx = (settledPx - dragPx).coerceIn(collapsedPx, expandedPx)
        val animatedPx by animateFloatAsState(
            if (dragging) livePx else settledPx,
            if (dragging) spring(stiffness = Spring.StiffnessHigh * 4)
            else spring(dampingRatio = 0.88f, stiffness = 420f),
            label = "navsheet",
        )
        // While a finger is down the panel is exactly under it; the spring is only for settling.
        val shownPx = if (dragging) livePx else animatedPx
        val sheet = with(density) { shownPx.toDp() }
        val panelLift = sheet + navInset + 10.dp
        // A tapped Waze report sits between the sheet and these controls: move them above
        // its MEASURED height (a fixed lift left them covered at larger text scales).
        val controlsLift = NavHudLayout.controlsLiftDp(
            panelLift.value,
            if (model.wazeInfo != null) model.wazeInfoCardHeightDp else 0f,
        ).dp
        // On a short/partly open screen or with large Dynamic Type the panel owns the room: the
        // rail keeps the alternatives and layers entries, while the secondary map/voice choices
        // move into the sheet's action grid. The speed badge keeps its place either way.
        val tight = sheet > h * 0.40f
        val spaceAboveControls = h - controlsLift - model.navHeaderHeightDp.dp
        val compactRail = tight || fontScale > 1.3f || spaceAboveControls < 232.dp
        // Live panel height, not the target: rows appear as the finger lifts the sheet and stay
        // visible through the closing animation instead of vanishing on a detent flip.
        val showExpanded = SheetReveal.showsBody(sheet.value, collapsed.value)
        val livePanelInset = max(
            NavHudLayout.bottomInsetDp(sheet.value, navInset.value),
            measuredBottomCoverDp,
        )
        SideEffect {
            // The camera fit and the Waze card above the bar read the real panel edge, not a guess.
            model.navPanelHeightDp = max((sheet + navInset + 8.dp).value, measuredBottomCoverDp)
            // The follow anchor is written in the same composition as the visible panel height, so
            // a drag/detent frame cannot leave the puck or camera on the previous panel edge.
            if (model.glide.bottomInsetDp != livePanelInset) {
                model.glide.bottomInsetDp = livePanelInset
            }
            // Same-frame header height: the anchor keeps the puck clear of the alert stack.
            if (model.glide.headerHeightDp != model.navHeaderHeightDp) {
                model.glide.headerHeightDp = model.navHeaderHeightDp
            }
        }
        LaunchedEffect(confirmEnd, offer?.untilMillis, dragging) {
            // Content may load mid-gesture; the panel adopts its new target only after the finger
            // is up, so an arriving faster offer cannot move the sheet under the hand.
            if (!dragging && (confirmEnd || offer != null)) expanded = true
        }
        LaunchedEffect(alternativesOpen, itineraryOpen) {
            if (alternativesOpen) alternativesStripExpanded = false
            if (alternativesOpen || itineraryOpen) {
                expanded = true
                // The tap's first fit used the collapsed panel. Once the expanded sheet has a
                // measured height, refit the free map area; a manual pan makes the model skip this.
                delay(500)
                model.refitPlanningOverviewAfterLayout()
            }
        }
        LaunchedEffect(nav.route.id) {
            // A reroute or an accepted alternative ends the old end-trip question.
            confirmEnd = false
        }
        // After the sheet settles, keep the previewed junction inside the remaining map. A manual
        // preview pan is the user's intent and is never pulled back.
        LaunchedEffect(sheet, expanded, model.navHeaderHeightDp) {
            if (!previewing || model.previewManual) return@LaunchedEffect
            delay(FollowReturn.DURATION_MS.toLong())
            if (!dragging && !model.previewManual && model.previewIndex != null) model.recenterPreview()
        }
        val animatedNow by rememberUpdatedState(shownPx)
        fun beginDrag() {
            if (!dragging) {
                // Anchor on the frame currently drawn: grabbing a sheet mid-spring must not snap
                // it to the old detent's height.
                dragPx = settledPx - animatedNow
                dragging = true
            }
        }
        fun dragBy(delta: Float) {
            beginDrag()
            // Signed finger travel: negative = up (taller), positive = down (shorter). The bounds
            // are relative to the current settled height, so both directions move immediately.
            dragPx = (dragPx + delta).coerceIn(settledPx - expandedPx, settledPx - collapsedPx)
        }
        fun settleSheet(velocity: Float) {
            val end = livePx - velocity * 0.18f
            expanded = end > (collapsedPx + expandedPx) / 2f
            dragging = false
            dragPx = 0f
        }
        AuroraTopVeil(height = 132.dp)
        // Standard Aurora navigation arrow while camera follows (used for driving & walking per spec).
        if (model.glide.carOnScreen) {
            val backdrop = MapIcons.markerBackdrop(dark, AppSettings.satellite)
            val puck = remember(dark, AppSettings.locationMarkerStyle, AppSettings.satellite) {
                MapIcons.puck(dark, AppSettings.locationMarkerStyle, backdrop)
            }
            val density = LocalDensity.current
            Box(Modifier.fillMaxWidth().offset {
                IntOffset(0, with(density) {
                    (NavGlide.carY(h.value, model.glide.carNorth, model.glide.bottomInsetDp, model.navHeaderHeightDp).dp -
                        NavHudLayout.PUCK_HALF_DP.dp).roundToPx()
                })
            }, contentAlignment = Alignment.TopCenter) {
                Image(puck, null, Modifier.size(76.dp).graphicsLayer {
                    scaleY = model.glide.carSquash
                    rotationZ = model.glide.carTurn
                })
            }
        }
        // One column, so however many warnings are up, they push the map buttons down rather than cover them.
        Column(Modifier.fillMaxSize().statusBarsPadding().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.padding(horizontal = 12.dp).animateContentSize()
                .onSizeChanged { model.navHeaderHeightDp = it.height / density.density + statusInset.value }
                .padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (nav.arrived) {
                    ArrivedCard(nav.destination.name, if (nav.route.mode == TravelMode.DRIVE) ({ model.saveParking(ParkingSaveContext.FINAL_ARRIVAL) }) else null,
                        note = if (nav.wazeWarned > 0) "Waze drivers warned you about ${nav.wazeWarned} report${if (nav.wazeWarned == 1) "" else "s"} on the way" else null) {
                        model.endNavigation()
                    }
                } else InstructionBanner(model, nav, showThen = HudNotice.THEN in hudNotices,
                    maxStepsHeight = minOf(h * 0.24f, 210.dp))
                // D9: entrance/parking/final-walk offers near the destination (drive only);
                // every one needs explicit confirmation before anything reroutes. The row
                // yields to an urgent alert or a tight view (mid-confirmation routing is
                // the exception, so its spinner/cancel stays reachable).
                if (!nav.arrived && nav.route.mode == TravelMode.DRIVE &&
                    (nav.destChanging || (mainAlert == null && !DrivingLayout.isTight(h.value, density.fontScale)))
                ) ArrivalOfferRow(model, nav)
                // D12 cue row yields to urgent alerts, GPS notices and tight views —
                // the mandatory stack (banner + alert + GPS) always dominates cleanly.
                if (!nav.arrived && nav.route.mode == TravelMode.WALK && mainAlert == null &&
                    !gpsStatus.visible && !DrivingLayout.isTight(h.value, density.fontScale)
                ) WalkingCueRow(nav)
                if (!nav.arrived && model.navPlace != null) NavPlaceCard(model, nav)
                // A traffic jam ahead: a small calm line just under the turn, where the eyes already are.
                val jam = nav.wazeAhead?.takeIf {
                    !incidentsBlocked && it.alert.kind == WazeAlert.Kind.JAM && !nav.arrived && !confirmEnd
                }
                // On a short phone with a warning card up, the standstill line gives way like the other notes.
                if (jam != null && HudNotice.JAM in hudNotices) TrafficLine(jam, Modifier.align(Alignment.CenterHorizontally).tap { nav.dismissWaze() })
                // One warning at a time; the others wait in the pill under it.
                when (mainAlert) {
                    NavAlert.CAMERA -> nav.cameraAhead?.let { CameraCard(it, nav.speedMps * 3.6, nav.speedLimitKmh) }
                    NavAlert.WAZE -> nav.wazeAhead?.let { w -> Box(Modifier.tap { nav.dismissWaze() }) { WazeCard(w) } }
                    NavAlert.AVERAGE -> nav.averageCheck?.let { AverageCheckCard(it) }
                    NavAlert.AIRCRAFT -> nav.aircraftNear?.let { AircraftCard(it.aircraft, it.meters) }
                    null -> {}
                }
                if (others.isNotEmpty() && HudNotice.ALSO_AHEAD in hudNotices) AlsoAheadPill(nav, others) { peek = others.first() }
                // The police risk sits up here with the other warnings, so it never covers the car, the next
                // turn or the road's name on the map. On a short phone with a warning card or the next limit
                // up there's no room: it gives way, and comes back once they've gone.
                if (showRiskChip && risk != null && HudNotice.RISK in hudNotices) PoliceRiskChip(risk)
                // On a short phone with a warning card and lane arrows up there's no room for a third
                // row: the card matters more, and the GPS and rerouting notes come back once it's gone.
                if (HudNotice.VOICE_MISSING in hudNotices) {
                    // No voice on this phone (GrapheneOS can come without one): say so, with the way to fix it.
                    Row(Modifier.fillMaxWidth().glass(RoundedCornerShape(24.dp)).tap { Speech.openSettings() }.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.AutoMirrored.Filled.VolumeOff, null, tint = Vela.closed, modifier = Modifier.size(30.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("No voice on this phone", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = primaryText)
                            Text("Kite can't speak until a text-to-speech app is installed (RHVoice from F-Droid is a free one). Tap to open the phone's voice settings.",
                                fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Vela.muted(dark), lineHeight = 19.sp)
                        }
                    }
                }
                // D1: the GPS notice is urgent trust state — it renders alongside (never
                // instead of) an urgent alert, at any height. Rerouting is secondary and
                // only shows when the priority set kept it (roomy view).
                if (!nav.arrived && HudNotice.GPS_NOTICE in hudNotices) {
                    when {
                        nav.estimating -> {
                            // In a tunnel Kite carries on along the route at the speed you went in: say it's a best guess.
                            Row(Modifier.align(Alignment.CenterHorizontally).heightIn(min = 38.dp).glass(CircleShape).padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Filled.LocationOff, null, tint = primaryText)
                                Text(NavText.noGpsEstimated, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = primaryText)
                            }
                        }
                        nav.gpsLost -> {
                            // In a tunnel the speed and the next turn stop moving: say why, so it doesn't look live.
                            Row(Modifier.align(Alignment.CenterHorizontally).heightIn(min = 38.dp).glass(CircleShape).padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Filled.LocationOff, null, tint = primaryText)
                                Text(NavText.gpsSignalLost, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = primaryText)
                            }
                        }
                        gpsStatus.kind == GpsStatusKind.OFF || gpsStatus.kind == GpsStatusKind.SYSTEM_OFF ->
                            GpsNavPill(Icons.Filled.LocationOff, NavText.offTitle)
                        gpsStatus.kind == GpsStatusKind.PRECISE_OFF ->
                            GpsNavPill(Icons.Filled.MyLocation, NavText.preciseOffTitle)
                        gpsStatus.kind == GpsStatusKind.LAST_KNOWN ->
                            GpsNavPill(Icons.Filled.History, NavText.lastKnownNav(gpsStatus.waitingForFreshFix))
                        gpsStatus.kind == GpsStatusKind.UNCERTAIN ->
                            GpsNavPill(Icons.Filled.MyLocation,
                                NavText.uncertainNav(gpsStatus.accuracyMeters?.toInt() ?: 0, gpsStatus.waitingForFreshFix))
                        gpsStatus.kind == GpsStatusKind.WAITING ->
                            GpsNavPill(Icons.Filled.MyLocation, NavText.navWaiting)
                        else -> Unit
                    }
                } else if (!nav.arrived && HudNotice.REROUTING in hudNotices) {
                    Row(Modifier.align(Alignment.CenterHorizontally).heightIn(min = 38.dp).glass(CircleShape).padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.Sync, null, tint = primaryText)
                        Text(
                            LiveActivityPolicy.reroutingLabel(AppSettings.appLanguage == AppLanguage.CS),
                            fontSize = 16.sp, fontWeight = FontWeight.Bold, color = primaryText,
                        )
                    }
                }
                // G5: compact offline guidance notice — secondary priority, below the
                // maneuver stack, so it can never clip or cover the primary card.
                if (!nav.arrived && HudNotice.OFFLINE in hudNotices) {
                    val offlineText = OfflineNavigationPolicy.bannerText(
                        nav.offlineGuidance, AppSettings.appLanguage == AppLanguage.CS,
                    )
                    if (offlineText != null) {
                        Row(Modifier.align(Alignment.CenterHorizontally).heightIn(min = 38.dp).glass(CircleShape).padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Filled.WifiOff, null, tint = primaryText, modifier = Modifier.size(17.dp))
                            Text(offlineText, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = primaryText,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                // G20: persistent simulation banner — unmistakable, always on top of the stack.
                // Two rows so the badge and every control fit 320–390 pt phones without clipping.
                if (model.simulation.active) {
                    Column(
                        Modifier.align(Alignment.CenterHorizontally).fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFFB45309))
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(18.dp))
                            Text(
                                SimulationIsolationPolicy.bannerLabel(
                                    model.simulation, AppSettings.appLanguage == AppLanguage.CS,
                                ),
                                fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, color = Color.White,
                                modifier = Modifier.weight(1f), maxLines = 1,
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            TextButton(
                                onClick = { model.toggleSimulationPause() },
                                modifier = Modifier.heightIn(min = 44.dp),
                            ) {
                                Text(
                                    if (model.simulation.paused) NavText.pick("Pokračovat", "Resume")
                                    else NavText.pick("Pozastavit", "Pause"),
                                    color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1,
                                )
                            }
                            TextButton(
                                onClick = { model.cycleSimulationSpeed() },
                                modifier = Modifier.heightIn(min = 44.dp),
                            ) {
                                Text(model.simulation.speedLabel, color = Color.White,
                                    fontWeight = FontWeight.Bold, maxLines = 1)
                            }
                            Spacer(Modifier.weight(1f))
                            TextButton(
                                onClick = { model.stopRouteSimulation() },
                                modifier = Modifier.heightIn(min = 44.dp),
                            ) {
                                Text(NavText.pick("Ukončit", "Exit"), color = Color.White,
                                    fontWeight = FontWeight.Bold, maxLines = 1)
                            }
                        }
                    }
                }
            }
            // The top column ends here. The rail, CTA and sheet are siblings so the panel's real
            // animated top edge moves them in the same frame, without recreating the map.
        }

        val sheetDrag = Modifier.draggable(
            state = rememberDraggableState { dragBy(it) },
            orientation = androidx.compose.foundation.gestures.Orientation.Vertical,
            onDragStarted = { beginDrag() },
            onDragStopped = { v -> settleSheet(v) },
        )

        // Right rail: layers, 3D/2D/north, voice. It rides on the actual sheet edge plus ~10 pt.
        // While reviewing the route it stands down, so the back-to-guidance pill and the sheet own
        // the bottom cluster without overlapping any speed or map control.
        if (PreviewLayout.sideRailVisible(nav.following)) Column(
            Modifier.align(Alignment.BottomEnd).padding(end = 16.dp).padding(bottom = controlsLift),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            buttonNote?.let { (title, detail) ->
                Column(Modifier.shadow(6.dp, RoundedCornerShape(18.dp)).clip(RoundedCornerShape(18.dp)).background(hex(0x0F172A).copy(alpha = 0.95f))
                    .padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Aurora.darkAccent)
                    Text(detail, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Color.White)
                }
            }
            if (PreviewLayout.alternativeRoutesActionVisible(
                    nav.route.mode, nav.arrived, nav.following, model.transitJourney != null,
                )
            ) {
                MapFab(
                    Icons.Filled.AltRoute,
                    tint = if (nav.alternativesOpen) Aurora.accent(dark) else null,
                    size = 48.dp,
                    modifier = Modifier.semantics {
                        contentDescription = NavText.pick("Porovnat alternativní trasy", "Alternative routes. Compare ETAs without leaving guidance")
                    },
                ) {
                    // One entry in both collapsed and expanded states; an already-open comparison
                    // just ensures its sheet is visible instead of firing a duplicate request.
                    expanded = true
                    if (!nav.alternativesOpen) model.requestAlternativeRoutes()
                }
            }
            if (spaceAboveControls >= 110.dp) MapFab(Icons.Outlined.Layers, size = 48.dp) { model.showLayers = true }
            if (!compactRail) {
                // 3D, 2D or north up: one tap each, and the drive carries on.
                MapLookButton(AppSettings.driveLook, size = 48.dp) {
                    model.cycleDriveLook()
                    val look = AppSettings.driveLook
                    buttonNote = look.title to look.detail
                }
                if (!quickControls) {
                    MapFab(voiceIcon(nav.voiceMode), tint = if (nav.voiceMode == VoiceMode.ALERTS) Aurora.accent(dark) else null,
                        size = 48.dp, modifier = Modifier.semantics { contentDescription = nav.voiceMode.title }) {
                        nav.voiceMode = nav.voiceMode.next
                        buttonNote = nav.voiceMode.title to nav.voiceMode.detail
                    }
                }
            }
        }
        // Speed is the one left-hand number, kept clear of the panel and the arrow. During a
        // preview/recentre state it yields the bottom cluster to the back-to-guidance pill.
        if (nav.route.mode == TravelMode.DRIVE && !nav.arrived && !tight && spaceAboveControls >= 100.dp &&
            PreviewLayout.speedBadgeVisible(nav.following)
        ) {
            Box(Modifier.align(Alignment.BottomStart).padding(start = 16.dp).padding(bottom = controlsLift)) {
                SpeedBadge(nav.speedMps, nav.speedLimitKmh, nav.limitChangeAhead, speedKnown = nav.speedKnownNow)
            }
        }
        // D6: paused guidance gets its own prominent Resume control above the sheet;
        // otherwise the existing Back-to-navigation / Re-centre affordance is unchanged.
        if (nav.guidancePaused && !nav.arrived) {
            AuroraPrimaryButton(
                title = NavText.resumeGuidance,
                icon = Icons.Filled.PlayArrow,
                modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp).padding(bottom = controlsLift),
                height = 48.dp,
                onClick = { nav.setGuidancePaused(false) },
            )
        } else if (!nav.following && (!previewing || nav.arrived)) {
            AuroraPrimaryButton(
                title = if (previewing) NavText.pick("Zpět k navigaci", "Back to navigation") else NavText.pick("Moje poloha", "Re-centre"),
                icon = Icons.Filled.NearMe,
                modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp).padding(bottom = controlsLift),
                height = 48.dp,
                onClick = { if (previewing) model.endManeuverPreview(true) else model.recenterNav() },
            )
        }

        // One bottom sheet for all states. Fully collapsed keeps only a handle and the next action;
        // ending the trip is inside the expanded sheet, never the result of a downward swipe.
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .onGloballyPositioned { coords ->
                    // The observer is outside navigationBarsPadding()/6 dp, so its height is the
                    // full rendered cover. Large Dynamic Type may make the row taller, but it can
                    // only raise the follow anchor, never lower it.
                    val measured = NavHudLayout.fullBottomCoverDp(
                        h.value,
                        h.value - coords.size.height / density.density,
                    )
                    if (abs(measured - measuredBottomCoverDp) > 0.5f) measuredBottomCoverDp = measured
                }
                .navigationBarsPadding()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(horizontal = 6.dp).padding(bottom = 6.dp),
        ) {
            val shape = RoundedCornerShape(28.dp)
            Column(
                Modifier.fillMaxWidth().height(sheet)
                    .shadow(if (dark) 12.dp else 8.dp, shape)
                    .auroraPanel(shape)
                    .clip(shape),
            ) {
                Box(
                    Modifier.fillMaxWidth().height(26.dp).then(sheetDrag)
                        .tap { expanded = !expanded }
                        .semantics {
                            contentDescription = if (expanded) "Collapse trip panel" else "Expand trip panel"
                            customActions = listOf(
                                CustomAccessibilityAction("Expand") { expanded = true; true },
                                CustomAccessibilityAction("Collapse") { expanded = false; true },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    AuroraSheetGrabber()
                }
                // Handle and content rows are one drag/tap target. Every group fills the same
                // content height and centres inside it, so the car icon, time/distance, arrival
                // and chevron share one vertical axis at normal and large Dynamic Type.
                Column(
                    Modifier.fillMaxWidth().then(sheetDrag).tap { expanded = !expanded }
                        .semantics { contentDescription = if (nav.arrived) "Arrived. Trip details" else "Trip: ${Fmt.duration(nav.progress?.remainingSeconds ?: nav.route.durationSeconds)} remaining" },
                ) {
                    Row(
                        Modifier.fillMaxWidth().height(tripRowHeight)
                            .padding(horizontal = NavHudLayout.TripPanelLayout.ROW_HORIZONTAL_PADDING_DP.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(NavHudLayout.TripPanelLayout.ROW_ITEM_GAP_DP.dp),
                    ) {
                        val modeIc = when (nav.route.mode) {
                            TravelMode.WALK -> Icons.AutoMirrored.Filled.DirectionsWalk
                            TravelMode.BIKE -> Icons.AutoMirrored.Filled.DirectionsBike
                            TravelMode.DRIVE -> Icons.Filled.DirectionsCar
                        }
                        // The measured row itself is the alignment container. The icon's optical
                        // centre is therefore the time/distance and ETA centre at every text scale.
                        Box(
                            Modifier.fillMaxHeight().width(NavHudLayout.TripPanelLayout.ICON_BOX_DP.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(Modifier.size(NavHudLayout.TripPanelLayout.ICON_BOX_DP.dp).clip(RoundedCornerShape(12.dp))
                                .background(if (dark) Color(0xFF1A3A63) else Color(0xFFE7F0FF)), contentAlignment = Alignment.Center) {
                                Icon(modeIc, null, tint = Aurora.accent(dark),
                                    modifier = Modifier.size(NavHudLayout.TripPanelLayout.ICON_GLYPH_DP.dp))
                            }
                        }
                        if (nav.guidancePaused && !nav.arrived) {
                            Row(
                                Modifier.clip(CircleShape).background(Vela.chip(dark)).padding(horizontal = 8.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(Icons.Filled.Pause, null, tint = primaryText, modifier = Modifier.size(13.dp))
                                Text(NavText.guidancePaused, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                                    color = primaryText, maxLines = 1)
                            }
                        }
                        if (nav.arrived) {
                            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterStart) {
                                Text("Arrived", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = Aurora.mint(dark),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        } else {
                            val left = nav.progress?.remainingSeconds ?: nav.route.durationSeconds
                            val arrival = arrivalParts(left)
                            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.Center) {
                                when {
                                    primaryLayout.showTime -> Text(if (quickControls) Fmt.shortDuration(left) else Fmt.duration(left),
                                        style = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.ExtraBold, color = delayColor(nav.route, dark), fontFeatureSettings = "tnum"),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    primaryLayout.showEtaInLeft -> {
                                        Text("ETA", fontSize = 11.sp, fontWeight = FontWeight.Bold,
                                            color = Aurora.mint(dark), lineHeight = 14.sp)
                                        Text(arrival.first + arrival.second,
                                            style = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.ExtraBold, color = primaryText, fontFeatureSettings = "tnum"),
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                if (primaryLayout.showDistance) Text(
                                    Fmt.distance(nav.progress?.remainingMeters ?: nav.route.distanceMeters),
                                    fontSize = if (primaryLayout.showTime) 13.sp else 21.sp,
                                    fontWeight = if (primaryLayout.showTime) FontWeight.Medium else FontWeight.ExtraBold,
                                    color = if (primaryLayout.showTime) secondaryText else primaryText,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (primaryLayout.showEtaRight && barLayout.showOptionalMetrics) {
                                // Width-budgeted from the measured text width: the arrival column
                                // must never squeeze the duration column out at compact widths.
                                if (quickControls) Box(Modifier.width(1.dp).height(34.dp).background(Aurora.border(dark)))
                                Column(Modifier.fillMaxHeight()
                                    .widthIn(max = NavHudLayout.TripPanelLayout.arrivalMaxWidthDp(sheetWidth.value).dp),
                                    horizontalAlignment = Alignment.Start,
                                    verticalArrangement = Arrangement.Center) {
                                    Text("ETA", fontSize = 11.sp, fontWeight = FontWeight.Bold,
                                        color = Aurora.mint(dark), lineHeight = 14.sp)
                                    Text(arrival.first + arrival.second,
                                        style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, color = primaryText, fontFeatureSettings = "tnum"), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        if (quickControls && !nav.arrived) {
                            NavigationCircle(voiceIcon(nav.voiceMode), nav.voiceMode.title) {
                                nav.voiceMode = nav.voiceMode.next
                            }
                            NavigationCircle(Icons.Filled.MyLocation, "Back to my location") {
                                expanded = false
                                model.recenterNav()
                            }
                            EndPill()
                        } else {
                            EndPill()
                            Box(Modifier.fillMaxHeight().width(NavHudLayout.TripPanelLayout.CHEVRON_BOX_DP.dp),
                                contentAlignment = Alignment.Center) {
                                Icon(if (expanded) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowUp, null,
                                    tint = primaryText, modifier = Modifier.size(26.dp))
                            }
                        }
                    }
                    if (!nav.arrived && tripStacked && primaryLayout.showEtaStacked) {
                        Row(
                            Modifier.fillMaxWidth().height(tripArrivalHeight)
                                .padding(horizontal = NavHudLayout.TripPanelLayout.ROW_HORIZONTAL_PADDING_DP.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.End,
                        ) {
                            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.Center) {
                                Text("Arrive", fontSize = 11.sp, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(arrivalParts(nav.progress?.remainingSeconds ?: nav.route.durationSeconds).first +
                                    arrivalParts(nav.progress?.remainingSeconds ?: nav.route.durationSeconds).second,
                                    fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, color = primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    if (metricBadgeValues.isNotEmpty()) {
                        NavMetricBadges(metricBadgeValues)
                    }
                }
                // E1: the pinned summary ends at a hard divider; below it ONLY the clipped
                // scroll viewport — no scrolled fragment can peek under the header, and no
                // hidden tap target lives behind it.
                if (showExpanded) {
                    HorizontalDivider(color = Aurora.border(dark))
                }
                if (showExpanded) {
                    Column(
                        Modifier.fillMaxWidth().weight(1f).clipToBounds()
                            // The itinerary card owns its own bounded middle scroll so its header and
                            // Cancel/Apply footer stay visible on compact phones. Other panels keep
                            // the sheet's usual whole-body scroll.
                            .then(if (itineraryOpen && !confirmEnd) Modifier else Modifier.verticalScroll(rememberScrollState()))
                            .padding(horizontal = 14.dp).padding(top = 2.dp, bottom = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        when {
                            confirmEnd && !nav.arrived -> EndTripCard(nav.destination.name,
                                onKeep = { confirmEnd = false; expanded = false },
                                onEnd = { model.endNavigation() })
                            itineraryOpen -> ItineraryCard(nav,
                                modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                                onLocate = { index -> model.focusItineraryStop(index) },
                                onMove = { from, to -> model.moveItineraryStop(from, to) },
                                onRemove = { index -> model.removeItineraryStop(index) },
                                onDwell = { index, minutes -> model.setItineraryDwell(index, minutes) },
                                onOptimize = { model.previewItineraryOptimization() },
                                onApplyOrder = { model.applyItineraryOptimization() },
                                onCancelOrder = { model.cancelItineraryOptimization() },
                                onApply = { model.applyItinerary() },
                                onCancel = { model.cancelItinerary(); expanded = false },
                                onReplaceDestination = { model.startItineraryDestinationPick() },
                                onRemoveDestination = { model.removeItineraryDestination() },
                                onPromoteDestination = { index -> model.promoteItineraryStopToDestination(index) },
                                onLockFinal = { lock -> model.setItineraryLockFinal(lock) },
                                onAddStop = { model.startItineraryStopPick() },
                                onRebase = { model.rebaseItinerary() })
                            alternativesOpen -> if (!alternativesStripExpanded) {
                                AlternativeStripCard(
                                    nav = nav,
                                    onRetry = { model.requestAlternativeRoutes() },
                                    onAdopt = { candidateId ->
                                        model.resolveAlternativeTap(listOf(candidateId))
                                    },
                                    onExpand = { alternativesStripExpanded = true },
                                    onClose = { model.dismissAlternativeRoutes(); expanded = false },
                                )
                            } else AlternativeRoutesCard(nav,
                                onRetry = { model.requestAlternativeRoutes() },
                                onPreview = { index -> model.adoptAlternativeRouteAt(index) },
                                onConfirm = { model.confirmAlternativeRoute() },
                                onClose = { model.dismissAlternativeRoutes(); expanded = false },
                                explanation = model.kiteAi.explanation?.takeIf {
                                    it.revision == model.alternativesRevision(nav)
                                },
                                onExplain = { model.explainCurrentAlternatives() })
                            offer != null -> FasterRouteCard(offer,
                                onKeep = { nav.keepRoute(); expanded = false },
                                onTake = { nav.takeFaster(); expanded = false })
                            nav.arrived -> ArrivedCard(nav.destination.name,
                                if (nav.route.mode == TravelMode.DRIVE) ({ model.saveParking(ParkingSaveContext.FINAL_ARRIVAL) }) else null,
                                note = if (nav.wazeWarned > 0) "Waze drivers warned you about ${nav.wazeWarned} report${if (nav.wazeWarned == 1) "" else "s"} on the way" else null) {
                                model.endNavigation()
                            }
                            else -> {
                                HorizontalDivider(color = Aurora.border(dark))
                                // D6: the complete adaptive grid, driven by the pure-core
                                // NavTripActions list (completeness is unit-tested there);
                                // End navigation stays separated below with confirmation.
                                val actions = remember(nav, nav.route.mode, nav.voiceMode, previewing, quickControls,
                                    AppSettings.driveLook, nav.route.id, nav.guidancePaused) {
                                    NavTripActions.actions(nav.route.mode, quickControls).map { id ->
                                        id to when (id) {
                                            NavTripActionId.STOPS_ITINERARY -> TripShortcut(NavText.tripStopsItinerary, Icons.AutoMirrored.Filled.List, Color(0xFF037DAE)) { model.openItinerary() }
                                            NavTripActionId.ADD_STOP -> TripShortcut(NavText.addStopAction, Icons.Filled.AddLocationAlt, Color(0xFF0E7C66)) {
                                                expanded = false; model.addingNavStop = true
                                            }
                                            NavTripActionId.REPEAT_INSTRUCTION -> TripShortcut(NavText.repeatInstructionAction, Icons.Filled.Replay, Color(0xFF6254CD)) {
                                                expanded = false
                                                nav.repeatInstruction()
                                            }
                                            NavTripActionId.OTHER_ROUTES -> TripShortcut(NavText.otherRoutes, Icons.Filled.AltRoute, Color(0xFF007D79)) {
                                                model.requestAlternativeRoutes()
                                            }
                                            NavTripActionId.PAUSE_RESUME -> TripShortcut(
                                                if (nav.guidancePaused) NavText.resumeGuidance else NavText.pauseGuidance,
                                                if (nav.guidancePaused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                                                Color(0xFF7C4DBE),
                                            ) { nav.toggleGuidancePaused() }
                                            NavTripActionId.MAP_LAYERS -> TripShortcut(NavText.mapLayersAction, Icons.Filled.Layers, Color(0xFF0866C7)) { model.showLayers = true }
                                            NavTripActionId.ROUTE_OVERVIEW -> TripShortcut(NavText.routeOverviewAction, Icons.Filled.ZoomOutMap, Color(0xFF375AD2)) {
                                                expanded = false; model.overviewNav()
                                            }
                                            NavTripActionId.SEARCH_ALONG -> TripShortcut(NavText.searchAlongRoute, Icons.Filled.Search, Color(0xFF007D79)) { showAlong = true }
                                            NavTripActionId.ALL_STEPS -> TripShortcut(NavText.allSteps, Icons.Filled.FormatListNumbered, Color(0xFF4566C3)) {
                                                expanded = false; showSteps = true
                                            }
                                            NavTripActionId.SHARE_ETA -> TripShortcut(NavText.shareEta, Icons.Filled.Share, Color(0xFF8A41BB)) { shareEtaSnapshot() }
                                            NavTripActionId.PREVIEW_TURN -> TripShortcut(
                                                if (previewing) NavText.followRoute else NavText.previewTurn,
                                                Icons.Filled.Visibility, Color(0xFF116C9E),
                                            ) {
                                                expanded = false
                                                if (previewing) model.endManeuverPreview(true) else model.previewManeuver(1)
                                            }
                                            NavTripActionId.MAP_ANGLE -> TripShortcut(
                                                if (AppSettings.driveLook == MapLook.TILTED)
                                                    NavText.pick("Přepnout na 2D", "Switch to 2D")
                                                else NavText.pick("Úhel mapy", "Map angle"),
                                                Icons.Filled.ViewInAr, Color(0xFF017986),
                                            ) { model.cycleDriveLook() }
                                            NavTripActionId.NAV_SETTINGS -> TripShortcut(NavText.navigationSettings, Icons.Filled.Settings, Color(0xFF5B6B82)) {
                                                expanded = false; model.showNavSettings = true
                                            }
                                            NavTripActionId.VOICE -> TripShortcut(nav.voiceMode.title, voiceIcon(nav.voiceMode), Color(0xFFAC560F)) {
                                                nav.voiceMode = nav.voiceMode.next
                                            }
                                            NavTripActionId.MY_LOCATION -> TripShortcut(NavText.pick("Moje poloha", "My location"), Icons.Filled.MyLocation, Color(0xFF315EDB)) {
                                                expanded = false; model.recenterNav()
                                            }
                                        }
                                    }
                                }
                                // E1: four primary actions first (Other routes, Add stop,
                                // Itinerary, All steps — as available); the rest live in More,
                                // grouped Route/Guidance/Sharing/Map with zero loss or duplicates.
                                val primaryPairs = NavTripActionGroups.primary(actions.map { it.first })
                                    .mapNotNull { pid -> actions.firstOrNull { it.first == pid } }
                                TripShortcutGrid(primaryPairs.map { it.second })
                                val moreCount = actions.size - primaryPairs.size
                                if (moreCount > 0) {
                                    PillButton(
                                        if (showMoreActions) NavText.pick("Méně", "Less")
                                        else NavText.pick("Více", "More") + " ($moreCount)",
                                        Icons.Filled.KeyboardArrowDown,
                                    ) { showMoreActions = !showMoreActions }
                                }
                                if (showMoreActions) {
                                    for ((section, ids) in NavTripActionGroups.moreBySection(actions.map { it.first })) {
                                        SectionTitle(
                                            when (section) {
                                                NavTripActionGroups.Section.ROUTE -> NavText.pick("Trasa", "Route")
                                                NavTripActionGroups.Section.GUIDANCE -> NavText.pick("Navigace", "Guidance")
                                                NavTripActionGroups.Section.SHARING -> NavText.pick("Sdílení", "Sharing")
                                                NavTripActionGroups.Section.MAP -> NavText.pick("Mapa", "Map")
                                            },
                                        )
                                        TripShortcutGrid(
                                            ids.mapNotNull { mid -> actions.firstOrNull { it.first == mid }?.second },
                                        )
                                    }
                                }
                                if (nav.stops.isNotEmpty()) TripItinerarySummary(nav) { model.openItinerary() }
                                if (AppSettings.traffic && nav.route.mode == TravelMode.DRIVE) {
                                    val intervals = remember(nav.route) { RouteTraffic.intervals(nav.route) }
                                    val progress = nav.progress?.alongMeters ?: 0.0
                                    intervals.firstOrNull { it.endMeters > progress }?.let { jam ->
                                        val label = when (jam.level) {
                                            1 -> NavText.pick("Zpomalení", "Slow traffic")
                                            2 -> NavText.pick("Hustý provoz", "Heavy traffic")
                                            else -> NavText.pick("Kolona", "Standstill")
                                        }
                                        val distance = if (progress < jam.startMeters)
                                            NavText.pick("za ", "in ") + Fmt.distance(jam.startMeters - progress)
                                        else NavText.pick("ještě ", "for ") + Fmt.distance(jam.endMeters - progress)
                                        Row(verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Box(Modifier.size(12.dp).clip(CircleShape).background(hex(RouteTraffic.colorHex(jam.level))))
                                            Text("$label · $distance", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = primaryText)
                                        }
                                    }
                                }
                                if (nav.route.mode == TravelMode.DRIVE) {
                                    DataStatusControl(nav.dataStatus)
                                    TrafficDelayCard(nav.trafficDelaySummary) {
                                        // E3: collapse the sheet first so the framed section is actually visible.
                                        expanded = false
                                        nav.trafficDelaySummary.primary?.let { section ->
                                            val cum = Geo.cumulative(nav.route.polyline)
                                            model.inspectTrafficSection(
                                                listOf(
                                                    Geo.point(nav.route.polyline, section.startMeters, cum),
                                                    section.coord,
                                                    Geo.point(nav.route.polyline, section.endMeters, cum),
                                                )
                                            )
                                        }
                                    }
                                }
                                // Stage B: the actual route/guidance provider stays visible in guidance,
                                // including a Valhalla bundle standing in for an Apple plan.
                                Text(listOfNotNull(routeSourceLabel(nav.route), nav.route.trafficAttribution).joinToString(" · "),
                                    fontSize = 12.sp, color = secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(CircleShape)
                                        .background(Vela.closed.copy(alpha = if (dark) 0.22f else 0.12f))
                                        .tap { confirmEnd = true }.padding(horizontal = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(Icons.Filled.Close, null, tint = if (dark) hex(0xFCA5A5) else Vela.closed, modifier = Modifier.size(20.dp))
                                    Text(NavText.endNavigation, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                                        color = if (dark) hex(0xFCA5A5) else Vela.closed)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    androidx.compose.ui.backhandler.BackHandler {
        // E2: Back closes ONLY the current overlay level — it never ends guidance directly.
        when (overlayKind) {
            NavOverlayKind.ITINERARY -> model.cancelItinerary()
            NavOverlayKind.ALTERNATIVES -> model.dismissAlternativeRoutes()
            NavOverlayKind.CONFIRM_END -> confirmEnd = false
            NavOverlayKind.ALL_STEPS -> showSteps = false
            NavOverlayKind.ALONG_ROUTE -> showAlong = false
            NavOverlayKind.ADD_STOP -> model.addingNavStop = false
            NavOverlayKind.PLACE_PREVIEW -> model.closeNavPlace()
            NavOverlayKind.LAYERS -> model.showLayers = false
            NavOverlayKind.SETTINGS -> model.showNavSettings = false
            NavOverlayKind.SHARE -> showLiveShare = false
            NavOverlayKind.NONE -> if (nav.arrived) model.endNavigation() else confirmEnd = true
        }
    }

    if (showLiveShare) {
        AlertDialog(
            onDismissRequest = { showLiveShare = false },
            title = { Text(NavText.pick("Živé sdílení cesty", "Live trip sharing")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(LiveTripShareCoordinator.backendExplanation(AppSettings.appLanguage == AppLanguage.CS),
                        fontSize = 13.sp, color = secondaryText)
                    OutlinedTextField(
                        value = liveRecipient,
                        onValueChange = { liveRecipient = it },
                        singleLine = true,
                        label = { Text(NavText.pick("Příjemce", "Recipient")) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(15, 30, 60).forEach { minutes ->
                            val active = !liveUntilArrival && liveMinutes == minutes
                            Text(
                                "$minutes min", fontSize = 13.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = if (active) Color.White else primaryText,
                                modifier = Modifier.heightIn(min = 44.dp).clip(CircleShape)
                                    .background(if (active) Aurora.accent(LocalDark.current) else Vela.chip(LocalDark.current))
                                    .tap { liveMinutes = minutes; liveUntilArrival = false }
                                    .padding(horizontal = 12.dp, vertical = 12.dp),
                            )
                        }
                        Text(
                            NavText.pick("Do příjezdu", "Until arrival"), fontSize = 13.sp,
                            fontWeight = if (liveUntilArrival) FontWeight.Bold else FontWeight.Medium,
                            color = if (liveUntilArrival) Color.White else primaryText,
                            modifier = Modifier.heightIn(min = 44.dp).clip(CircleShape)
                                .background(if (liveUntilArrival) Aurora.accent(LocalDark.current) else Vela.chip(LocalDark.current))
                                .tap { liveUntilArrival = true }
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    model.startLiveTripShare(liveRecipient, liveMinutes, liveUntilArrival)
                    showLiveShare = false
                }) { Text(NavText.pick("Zahájit sdílení", "Start sharing")) }
            },
            dismissButton = {
                TextButton(onClick = { showLiveShare = false }) { Text(NavText.cancel) }
            },
        )
    }
    // E2 single-owner: lower-priority sheets render only when they own the overlay.
    if (showAlong && overlayKind == NavOverlayKind.ALONG_ROUTE) AlongRouteSheet(model, nav) { showAlong = false }
    if (showSteps && overlayKind == NavOverlayKind.ALL_STEPS) {
        TripSheet("Your trip", "Done", { showSteps = false }) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                // The things that used to be buttons on the map, out of the way until wanted.
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TripAction(Icons.Filled.Search, "Find on route") { showSteps = false; showAlong = true }
                    TripAction(Icons.Filled.Share, NavText.shareEta) { shareEtaSnapshot() }
                    TripAction(Icons.Filled.ZoomOutMap, NavText.routeOverviewAction) { showSteps = false; model.overviewNav() }
                }
                // G7: live trip sharing is opt-in and local-only in this build — the one-time
                // ETA snapshot above works immediately; continuous tracking needs a relay.
                val liveSession = model.liveTripShare
                Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(16.dp)).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        NavText.pick("Živé sdílení cesty", "Live trip sharing"),
                        fontSize = 15.sp, fontWeight = FontWeight.Bold, color = primaryText,
                    )
                    Text(
                        LiveTripShareCoordinator.backendExplanation(AppSettings.appLanguage == AppLanguage.CS),
                        fontSize = 13.sp, color = secondaryText,
                    )
                    if (liveSession != null &&
                        LiveTripShareCoordinator.isEffectivelyActive(
                            liveSession, nowMillis(), AppSettings.privateMode,
                        )
                    ) {
                        Text(
                            "${NavText.pick("Sdíleno s", "Sharing with")} ${liveSession.recipient} · " +
                                if (liveSession.untilArrival) NavText.pick("do příjezdu", "until arrival")
                                else NavText.pick("dočasně", "temporarily"),
                            fontSize = 13.sp, color = primaryText,
                        )
                        PillButton(NavText.pick("Zastavit sdílení", "Stop sharing"), Icons.Filled.Close) {
                            model.revokeLiveTripShare()
                        }
                    } else {
                        PillButton(NavText.pick("Sdílet živě", "Share live trip"), Icons.Filled.Share) {
                            showLiveShare = true
                        }
                    }
                }
                // E3: tapping a step previews that exact maneuver (original index, generation-guarded).
                val stepsGeneration = nav.routeGeneration
                StepsList(nav.route, nav.progress?.nextIndex ?: 0) { tappedIndex ->
                    val valid = UpcomingSteps.validTapIndex(
                        nav.route, tappedIndex, stepsGeneration, nav.routeGeneration,
                    )
                    if (valid != null) {
                        model.previewManeuverAt(valid, stepsGeneration)
                        showSteps = false
                    }
                }
            }
        }
    }
}

/**
 * Active transit itinerary: one instruction, the exact line colours and a bottom bar that keeps the
 * leg time and the whole-trip time visibly separate. Boarding and alighting stay explicit actions.
 */
@Composable
fun TransitJourneyOverlay(model: AppModel, journey: TransitJourneyState) {
    val dark = LocalDark.current
    val phase = journey.phase ?: return
    var expanded by remember { mutableStateOf(false) }
    var confirmEarlyAlight by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(nowMillis()) }
    LaunchedEffect(journey.phaseIndex) {
        while (true) {
            now = nowMillis()
            delay(1_000)
        }
    }
    androidx.compose.ui.backhandler.BackHandler { model.endTransitJourney() }

    val nav = model.nav
    val density = LocalDensity.current
    val statusInset = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
    val depart = phase.depart
    val missed = phase.kind == TransitPhaseKind.WAIT && depart != null && depart + 120_000 < now
    val waitMinutes = depart?.let { max(0, ((it - now) / 60_000L).toInt()) }
    val lineChip = if (phase.kind == TransitPhaseKind.RIDE || phase.kind == TransitPhaseKind.WAIT || phase.kind == TransitPhaseKind.ALIGHT) {
        TransitLeg(false, phase.mode, routeType = phase.routeType, line = phase.line, color = phase.color, textColor = phase.textColor)
    } else null
    val progress = nav?.progress
    val walkGps = if (phase.kind == TransitPhaseKind.WALK) GpsStatusRules.resolve(
        authorized = LocationService.authorized,
        denied = LocationService.denied,
        systemOff = LocationService.systemOff,
        reducedAccuracy = LocationService.reducedAccuracy,
        hasFix = LocationService.last != null,
        ageMs = LocationService.last?.ageMs,
        accuracyMeters = LocationService.last?.accuracy,
        waitingForFreshFix = model.recenterPending,
        coarseMeters = NavMotion.WALK_COARSE_METERS,
        liveFix = LocationService.last?.fromGps ?: true,
    ) else null
    val nextPhase = journey.plan.phases.getOrNull(journey.phaseIndex + 1)
    val canBoardFromWalk = phase.kind == TransitPhaseKind.WALK && nextPhase?.kind == TransitPhaseKind.WAIT
    val rideStatus = if (phase.kind == TransitPhaseKind.RIDE) model.transitRideStatus else null
    val rideStopsLeft = rideStatus?.stopsRemaining ?: rideStatus?.let { status ->
        val stops = phase.stopTimes
        val index = when {
            status.nextStopId != null -> stops.indexOfFirst { it.id == status.nextStopId }
            else -> stops.indexOfFirst { it.name == status.nextStopName }
        }
        if (index >= 0) {
            val left = (stops.size - index).coerceAtLeast(1)
            if (phase.stops > 0) left.coerceAtMost(phase.stops) else left
        } else null
    }
    val earlyTarget = journey.plan.phases.drop(journey.phaseIndex + 1)
        .firstOrNull { it.kind == TransitPhaseKind.WAIT }?.fromName
        ?: journey.plan.destination?.name ?: phase.toName
    val title = when (phase.kind) {
        TransitPhaseKind.WALK -> if (phase.toName.isBlank()) "Walk" else "Walk to ${phase.toName}"
        TransitPhaseKind.WAIT -> "Wait for ${phase.line.ifBlank { phase.vehicle.label }}"
        TransitPhaseKind.RIDE -> "Ride ${phase.line.ifBlank { phase.vehicle.label }}"
        TransitPhaseKind.ALIGHT -> "Get off at ${phase.toName}"
    }
    val subtitle = when (phase.kind) {
        TransitPhaseKind.WALK -> listOfNotNull(
            phase.toName.takeIf { it.isNotBlank() }?.let { "to $it" },
            Fmt.duration(phase.durationSeconds).takeIf { phase.durationSeconds > 0 },
        ).joinToString(" · ")
        TransitPhaseKind.WAIT -> listOfNotNull(
            phase.fromName.takeIf { it.isNotBlank() },
            phase.fromPlatform?.let { "Platform $it" },
            phase.headsign?.let { "→ $it" },
            phase.delayMinutes?.takeIf { it != 0 }?.let { if (it > 0) "+$it min late" else "${-it} min early" },
        ).joinToString(" · ")
        TransitPhaseKind.RIDE -> listOfNotNull(
            phase.headsign?.let { "→ $it" },
            rideStopsLeft?.let { NavText.stopsRemaining(it) } ?: "${phase.stops} stop${if (phase.stops == 1) "" else "s"}",
            phase.toPlatform?.let { NavText.platform(it) },
            phase.delayMinutes?.takeIf { it != 0 }?.let { if (it > 0) "+$it min late" else "${-it} min early" },
        ).joinToString(" · ")
        TransitPhaseKind.ALIGHT -> listOfNotNull(
            phase.fromPlatform?.let { "Platform $it" },
            phase.arrive?.let { "Scheduled ${Fmt.time(it)}" },
        ).joinToString(" · ")
    }
    val metric = when (phase.kind) {
        TransitPhaseKind.WAIT -> when {
            missed -> "Left"
            waitMinutes == null -> "Wait"
            waitMinutes <= 0 -> "Now"
            else -> "$waitMinutes min"
        }
        TransitPhaseKind.WALK -> progress?.remainingMeters?.let { Fmt.distance(it) } ?: "Walk"
        TransitPhaseKind.RIDE -> rideStopsLeft?.let { "$it stop${if (it == 1) "" else "s"}" }
            ?: progress?.remainingSeconds?.let { Fmt.duration(it) } ?: Fmt.duration(phase.durationSeconds)
        TransitPhaseKind.ALIGHT -> phase.arrive?.let { Fmt.time(it) } ?: "Now"
    }
    val metricLabel = when (phase.kind) {
        TransitPhaseKind.WAIT -> depart?.let { "departs ${Fmt.time(it)}" } ?: "boarding"
        TransitPhaseKind.WALK -> progress?.remainingSeconds?.let { Fmt.duration(it) } ?: "this leg"
        TransitPhaseKind.RIDE -> "to ${phase.toName}"
        TransitPhaseKind.ALIGHT -> "alight"
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(Aurora.ctaGradient)
                .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(24.dp))
                .padding(14.dp)
                .onSizeChanged { model.navHeaderHeightDp = it.height / density.density + statusInset.value },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.size(46.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.17f)), contentAlignment = Alignment.Center) {
                Icon(transitPhaseIcon(phase), null, tint = Color.White, modifier = Modifier.size(25.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(title, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = Color.White,
                        maxLines = PreviewLayout.INSTRUCTION_MAX_LINES, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f))
                    if (lineChip != null && phase.kind != TransitPhaseKind.RIDE) LineChip(lineChip)
                }
                Text(subtitle, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Color.White.copy(alpha = 0.9f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (rideStatus != null) {
                    val stops = listOfNotNull(
                        rideStatus.currentStopName?.let { "now $it" },
                        rideStatus.nextStopName?.let { "next $it" },
                        rideStatus.nextStopAt?.let { Fmt.time(it) },
                    ).joinToString(" · ")
                    val statusColor = when (rideStatus.source) {
                        TransitPositionSource.LIVE -> Color(0xFFB9F6CA)
                        TransitPositionSource.GPS -> Color(0xFFB3E5FC)
                        TransitPositionSource.SCHEDULE -> Color(0xFFFFE0A3)
                        TransitPositionSource.LOST -> Color(0xFFFFCDD2)
                    }
                    Text(
                        listOfNotNull(rideStatus.label, stops.takeIf { it.isNotEmpty() }).joinToString(" · "),
                        fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = statusColor,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (phase.kind == TransitPhaseKind.RIDE && model.transitRideAtStop) {
                    Text("At ${phase.toName} · confirm when you get off", fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFD1FAE5), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                model.transitAlightingReminder?.let { reminder ->
                    Text(
                        NavText.alightingSoon(reminder.stopName, reminder.stopsRemaining),
                        fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFFE0A3),
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (phase.kind == TransitPhaseKind.RIDE && model.transitTransferMargin != TransferMargin.UNKNOWN) {
                    Text(
                        NavText.transferMargin(model.transitTransferMargin),
                        fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        color = if (TransferMarginPolicy.needsReplacement(model.transitTransferMargin)) Color(0xFFFFCDD2) else Color(0xFFD1FAE5),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                val warning = model.transitStartError
                    ?: if (phase.cancelled) "Cancelled by the provider" else if (missed) "This departure has left" else null
                // H2: tight-transfer guidance while walking to the connection (once per state).
                val transferAdvice = remember(journey.phaseIndex, now) {
                    TransitGuidanceAdvice.transferWarning(journey, now)
                }
                if (transferAdvice == TransitTransferMargin.TIGHT && !missed) {
                    Text(
                        NavText.pick("Těsný přestup — pospěšte si", "Tight connection — hurry"),
                        fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFFFE0A3),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (warning != null) Text(warning, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFFFD1D1))
                else if (model.transitPhaseLoading) Text("Planning the walk…", fontSize = 12.sp, color = Color.White.copy(alpha = 0.82f))
                else if (walkGps?.kind == GpsStatusKind.UNCERTAIN) {
                    Text("GPS uncertain ±${walkGps.accuracyMeters?.toInt() ?: 0} m · following the route",
                        fontSize = 12.sp, color = Color.White.copy(alpha = 0.82f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else if (nav?.gpsLost == true && rideStatus?.source != TransitPositionSource.LOST) {
                    Text("GPS lost · continuing on the route", fontSize = 12.sp, color = Color.White.copy(alpha = 0.82f))
                }
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(metric, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(metricLabel, fontSize = 11.sp, color = Color.White.copy(alpha = 0.82f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 110.dp))
            }
            if (phase.kind == TransitPhaseKind.WALK && nav?.following == false) {
                Box(
                    Modifier.size(44.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.16f))
                        .tap { model.recenterNav() }
                        .semantics { contentDescription = "Re-centre on the walk" },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.NearMe, null, tint = Color.White, modifier = Modifier.size(22.dp))
                }
            }
        }

        if (phase.kind == TransitPhaseKind.WAIT || canBoardFromWalk || phase.kind == TransitPhaseKind.RIDE ||
            phase.kind == TransitPhaseKind.ALIGHT) {
            val boardNow = phase.kind == TransitPhaseKind.WAIT || canBoardFromWalk
            val action = when {
                phase.cancelled || missed -> "Choose another trip" to { model.endTransitJourney() }
                boardNow -> "I'm on board" to { model.boardTransit() }
                phase.kind == TransitPhaseKind.RIDE && model.transitRideAtStop -> "I got off" to { model.alightTransit() }
                phase.kind == TransitPhaseKind.RIDE -> "I got off" to { confirmEarlyAlight = true }
                else -> "I got off" to { model.alightTransit() }
            }
            AuroraPrimaryButton(
                title = action.first,
                icon = if (boardNow) Icons.Filled.DirectionsBus else Icons.Filled.Logout,
                subtitle = when {
                    phase.cancelled || missed -> "This service is cancelled or has left"
                    canBoardFromWalk -> "Skip the walk to ${phase.toName}"
                    phase.kind == TransitPhaseKind.WAIT -> "${phase.fromName} · ${phase.line}"
                    phase.kind == TransitPhaseKind.RIDE ->
                        if (model.transitRideAtStop) "At ${phase.toName}" else "Early exit · walk to $earlyTarget"
                    else -> "Continue to the next step"
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                height = 48.dp,
                onClick = action.second,
            )
            if (TransitGuidanceAdvice.offerReplacement(journey, now) && phase.kind != TransitPhaseKind.RIDE) {
                PillButton(NavText.findReplacement, Icons.Filled.Refresh, filled = true,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    model.offerReplacementTransitJourneys()
                }
            }
            if (phase.kind == TransitPhaseKind.RIDE && TransferMarginPolicy.needsReplacement(model.transitTransferMargin)) {
                if (model.transitFindingReplacement) {
                    Text(
                        NavText.findingReplacement,
                        fontSize = 13.sp, color = secondaryText,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                } else {
                    PillButton(NavText.findReplacement, Icons.Filled.Refresh, filled = true,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        model.findTransitReplacement()
                    }
                }
            }
            if (confirmEarlyAlight) {
                AlertDialog(
                    onDismissRequest = { confirmEarlyAlight = false },
                    title = { Text("Leave the ride early?") },
                    text = {
                        Text("Kite will use your current location and walk you to $earlyTarget. The rest of the service is skipped.")
                    },
                    confirmButton = {
                        TextButton({
                            confirmEarlyAlight = false
                            model.alightTransit(early = true)
                        }) { Text("I got off here") }
                    },
                    dismissButton = {
                        TextButton({ confirmEarlyAlight = false }) { Text("Stay on") }
                    },
                )
            }
        }

        if (expanded) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
                    .glass(RoundedCornerShape(20.dp))
                    .padding(12.dp)
                    .heightIn(max = 280.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                journey.plan.phases.forEachIndexed { index, p ->
                    val current = index == journey.phaseIndex
                    val done = index < journey.phaseIndex
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .background(if (current) Aurora.accent(dark).copy(alpha = 0.14f) else Color.Transparent)
                            .padding(horizontal = 8.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(
                            when {
                                current -> Aurora.accent(dark)
                                done -> secondaryText.copy(alpha = 0.45f)
                                else -> secondaryText.copy(alpha = 0.7f)
                            }))
                        Text(transitPhaseTime(p), fontSize = KType.caption, fontWeight = FontWeight.SemiBold,
                            color = if (current) primaryText else secondaryText, modifier = Modifier.width(42.dp))
                        Icon(transitPhaseIcon(p), null, tint = if (current) Aurora.accent(dark) else secondaryText, modifier = Modifier.size(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(transitPhaseName(p), fontSize = KType.caption, fontWeight = if (current) FontWeight.Bold else FontWeight.Medium,
                                color = primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (p.kind == TransitPhaseKind.RIDE) {
                                Text("${p.stops} stop${if (p.stops == 1) "" else "s"} · ${Fmt.duration(p.durationSeconds)}",
                                    fontSize = KType.caption2, color = secondaryText, maxLines = 1)
                            }
                        }
                        if (p.kind == TransitPhaseKind.RIDE || p.kind == TransitPhaseKind.WAIT) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(Color(0xFF000000 or TransitStyle.baseColor(p.color, p.vehicle))))
                        }
                    }
                }
            }
        }

        Spacer(Modifier.weight(1f))

        val transitNavInsetDp = with(density) { WindowInsets.navigationBars.getBottom(this).toDp().value }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
                .onSizeChanged {
                    val measuredDp = it.height / density.density
                    model.navPanelHeightDp = measuredDp
                    // Same anchor writer discipline as NavigationOverlay: the walk-leg
                    // camera/puck must follow THIS bar, not the stale drive-sheet inset.
                    model.glide.bottomInsetDp = NavHudLayout.bottomInsetDp(measuredDp, transitNavInsetDp)
                }
                .navigationBarsPadding()
                .glass(RoundedCornerShape(22.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val legSeconds = when {
                    phase.kind == TransitPhaseKind.WAIT && depart != null -> max(0.0, (depart - now) / 1000.0)
                    phase.durationSeconds > 0 -> phase.durationSeconds
                    else -> null
                }
                Text("This leg ${legSeconds?.let { Fmt.duration(it) } ?: "—"}", fontSize = KType.caption, color = secondaryText)
                Text(
                    "Arrive ${journey.plan.trip.arrive?.let { Fmt.time(it) } ?: phase.arrive?.let { Fmt.time(it) } ?: "—"}" +
                        " · whole trip ${Fmt.duration(journey.plan.totalSeconds)}",
                    fontSize = KType.subheadline, fontWeight = FontWeight.SemiBold, color = primaryText,
                )
            }
            Box(Modifier.size(44.dp).clip(CircleShape).tap { expanded = !expanded }.semantics { contentDescription = if (expanded) "Collapse timeline" else "Show timeline" },
                contentAlignment = Alignment.Center) {
                Icon(if (expanded) Icons.AutoMirrored.Filled.List else Icons.Filled.List, null, tint = primaryText, modifier = Modifier.size(22.dp))
            }
            Box(Modifier.size(44.dp).clip(CircleShape).tap { model.endTransitJourney() }.semantics { contentDescription = "End transit navigation" },
                contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Close, null, tint = primaryText, modifier = Modifier.size(22.dp))
            }
        }
    }
}

private fun transitPhaseIcon(phase: TransitPhase): ImageVector = when (phase.kind) {
    TransitPhaseKind.WALK -> Icons.AutoMirrored.Filled.DirectionsWalk
    TransitPhaseKind.WAIT -> Icons.Filled.Schedule
    TransitPhaseKind.RIDE -> vehicleIcon(phase.vehicle)
    TransitPhaseKind.ALIGHT -> Icons.Filled.Flag
}

private fun transitPhaseName(phase: TransitPhase): String = when (phase.kind) {
    TransitPhaseKind.WALK -> "Walk to ${phase.toName.ifBlank { "destination" }}"
    TransitPhaseKind.WAIT -> "Wait for ${phase.line.ifBlank { phase.vehicle.label }} at ${phase.fromName}"
    TransitPhaseKind.RIDE -> "Ride ${phase.line.ifBlank { phase.vehicle.label }} to ${phase.toName}"
    TransitPhaseKind.ALIGHT -> "Get off at ${phase.toName}"
}

private fun transitPhaseTime(phase: TransitPhase): String =
    (phase.depart ?: phase.arrive)?.let { Fmt.time(it) } ?: "—"

/**
 * E2: a compact draggable bottom sheet (never a full-screen modal over guidance): it starts
 * partially expanded with the live map corridor visible above, expands by drag/handle, and
 * Back/dismiss closes only this sheet — guidance keeps running underneath throughout.
 */
@Composable
fun TripSheet(title: String, button: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val dark = LocalDark.current
    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false),
        scrimColor = Color.Transparent,
        containerColor = Vela.ground(dark),
        dragHandle = { AuroraSheetGrabber() },
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.88f).padding(bottom = 8.dp).navigationBarsPadding()) {
            Box(Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                Text(title, fontSize = KType.headline, fontWeight = FontWeight.SemiBold, color = primaryText, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 104.dp))
                Box(Modifier.align(Alignment.CenterEnd).padding(end = 8.dp).heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(8.dp)).tap(close).padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center) {
                    Text(button, fontSize = KType.body, fontWeight = FontWeight.SemiBold, color = Vela.accentText(dark), maxLines = 1)
                }
            }
            content()
        }
    }
}

private fun voiceIcon(mode: VoiceMode) = when (mode) {
    VoiceMode.ALL -> Icons.AutoMirrored.Filled.VolumeUp
    VoiceMode.ALERTS -> Icons.Filled.Notifications
    VoiceMode.OFF -> Icons.AutoMirrored.Filled.VolumeOff
}

@Composable
private fun NavigationCircle(icon: ImageVector, label: String, onTap: () -> Unit) {
    Box(Modifier.size(44.dp).clip(CircleShape).background(Aurora.cardElevated(LocalDark.current))
        .border(1.dp, Aurora.border(LocalDark.current), CircleShape).tap(onTap),
        contentAlignment = Alignment.Center) {
        Icon(icon, label, tint = primaryText, modifier = Modifier.size(21.dp))
    }
}

private data class TripShortcut(val label: String, val icon: ImageVector, val color: Color, val action: () -> Unit)

@Composable
private fun TripShortcutGrid(items: List<TripShortcut>) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = NavHudLayout.TripPanelLayout.actionColumns(maxWidth.value, LocalDensity.current.fontScale)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (pair in items.chunked(columns)) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    for (item in pair) {
                        Row(Modifier.weight(1f).fillMaxHeight().heightIn(min = 56.dp)
                            .auroraCard(RoundedCornerShape(16.dp)).tap(item.action)
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                            horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(32.dp).clip(RoundedCornerShape(10.dp))
                                .background(Brush.verticalGradient(listOf(lerp(item.color, Color.White, 0.18f), item.color))),
                                contentAlignment = Alignment.Center) {
                                Icon(item.icon, null, tint = Color.White, modifier = Modifier.size(20.dp))
                            }
                            Text(item.label, fontSize = 14.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold,
                                color = primaryText, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.TripAction(icon: ImageVector, title: String, onClick: () -> Unit) {
    val dark = LocalDark.current
    Column(Modifier.weight(1f).heightIn(min = 78.dp).clip(RoundedCornerShape(18.dp)).background(Vela.chip(dark)).tap(onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
        Icon(icon, null, tint = primaryText, modifier = Modifier.size(26.dp))
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = primaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * E6 compact data-status control: one honest row (driven by the traffic entry) that
 * expands in place to every source's state, last update and required attribution.
 * Shown in the planner driving summary and the expanded trip sheet — never collapsed HUD.
 */
@Composable
fun DataStatusControl(snapshot: DataStatusSnapshot) {
    var expanded by remember { mutableStateOf(false) }
    val traffic = snapshot.entry(DataStatusSnapshot.TRAFFIC)
    // E6 honesty: the green/live presentation only when the snapshot actually carries a
    // fresh real-time source; a stale-timestamped CLEAR reads neutral, never "live".
    val (icon, tint) = when {
        !snapshot.hasLiveIndicator -> Icons.Filled.Info to secondaryText
        traffic?.state == DataSourceState.LIVE -> Icons.Filled.Warning to hex(0xE37400)
        traffic?.state == DataSourceState.CLEAR -> Icons.Filled.CheckCircle to Vela.open
        traffic?.state == DataSourceState.STALE -> Icons.Filled.History to secondaryText
        traffic?.state == DataSourceState.OFF -> Icons.Filled.Block to secondaryText
        else -> Icons.Filled.Info to secondaryText
    }
    val header = when (traffic?.state) {
        DataSourceState.LIVE -> NavText.trafficCoverage(TrafficCoverageStatus.LIVE_CONGESTED)
        DataSourceState.CLEAR -> NavText.trafficCoverage(TrafficCoverageStatus.LIVE_CLEAR)
        DataSourceState.PARTIAL -> NavText.trafficCoverage(TrafficCoverageStatus.PARTIAL)
        DataSourceState.STALE -> NavText.trafficCoverage(TrafficCoverageStatus.STALE)
        DataSourceState.OFF -> NavText.trafficCoverage(TrafficCoverageStatus.DISABLED)
        else -> NavText.trafficCoverage(TrafficCoverageStatus.UNAVAILABLE)
    }
    Column(
        Modifier.fillMaxWidth().glass(RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp)
                .semantics {
                    contentDescription = header
                    stateDescription = if (expanded) NavText.upcomingStepsExpanded else NavText.upcomingStepsCollapsed
                }
                .tap { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(17.dp))
            Text(
                header,
                fontSize = 13.sp, fontWeight = FontWeight.Medium, color = secondaryText,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            Icon(
                if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                null, tint = secondaryText, modifier = Modifier.size(18.dp),
            )
        }
        if (expanded) {
            snapshot.entries.forEach { entry ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 44.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            NavText.dataSourceLabel(entry.id),
                            fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = primaryText, maxLines = 1,
                        )
                        val reasonText = entry.reason?.let { NavText.dataSourceReason(it) }
                        val stateText = NavText.dataSourceState(entry.state)
                        val detail = listOfNotNull(
                            entry.lastUpdateMillis?.let { "${NavText.lastUpdate} ${Fmt.time(it)}" },
                            // Omit reasons that merely restate the state label beside them.
                            reasonText?.takeIf { it != stateText },
                            entry.attribution,
                        ).joinToString(" · ")
                        if (detail.isNotBlank()) {
                            Text(detail, fontSize = 11.sp, color = secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Text(
                        NavText.dataSourceState(entry.state),
                        fontSize = 12.sp, fontWeight = FontWeight.Bold, color = secondaryText, maxLines = 1,
                    )
                }
            }
        }
    }
}

/** E3 tappable delay summary: credible delay + affected distance; tap frames the section. */
@Composable
fun TrafficDelayCard(summary: TrafficDelaySummary, onInspect: () -> Unit) {
    val primary = summary.primary ?: return
    val delayText = summary.totalDelaySeconds?.let { Fmt.shortDuration(it) }
    // Point-alert-only summaries have no affected distance: never print "0 m affected".
    val mainText = when {
        delayText != null && summary.affectedMeters > 0.0 ->
            NavText.trafficDelay(delayText, Fmt.distance(summary.affectedMeters))
        delayText != null ->
            NavText.pick("Zpoždění $delayText", "Delay $delayText")
        summary.affectedMeters > 0.0 ->
            NavText.trafficDelay(null, Fmt.distance(summary.affectedMeters))
        else -> NavText.trafficEventAhead
    }
    val subText = listOfNotNull(
        primary.label,
        summary.newestObservedAtMs?.let {
            RoadIncidentFilter.freshnessPhrase(it, nowMillis(), AppLanguageChoice.language == AppLanguage.CS)
        },
    ).joinToString(" · ")
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).glass(RoundedCornerShape(14.dp))
            .semantics { contentDescription = mainText }
            .tap(onInspect)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.Filled.Warning, null, tint = hex(0xE37400), modifier = Modifier.size(17.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                mainText,
                fontSize = 13.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 2,
            )
            if (subText.isNotBlank()) {
                Text(subText, fontSize = 11.sp, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = secondaryText, modifier = Modifier.size(18.dp))
    }
}

/**
 * D12 walking cue row: the next mapped crossing / footway / steps / path ahead (from real
 * maneuver and signal evidence), plus an honest low-confidence compass note while the
 * walker is stationary. Guidance itself (banner, remaining distance) is untouched.
 */
@Composable
private fun ColumnScope.WalkingCueRow(nav: Navigator) {
    val cue = nav.nextPedestrianCue
    val heading = nav.walkingHeading
    val stationary = WalkingCompassPolicy.isStationary(if (nav.speedKnownNow) nav.speedMps else null)
    val showCompassWeak = heading.lowConfidence && stationary
    if (cue == null && !showCompassWeak) return
    Row(
        Modifier.align(Alignment.CenterHorizontally).heightIn(min = 38.dp).glass(CircleShape)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (cue != null) {
            val icon = when (cue.kind) {
                PedestrianCueKind.STEPS -> Icons.Filled.Stairs
                PedestrianCueKind.FOOTWAY, PedestrianCueKind.PATH,
                PedestrianCueKind.CROSSING -> Icons.AutoMirrored.Filled.DirectionsWalk
            }
            Icon(icon, null, tint = primaryText, modifier = Modifier.size(19.dp))
            Text(
                NavText.walkCue(cue.kind, Fmt.distance(cue.distanceMeters)),
                fontSize = 15.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            Icon(Icons.Filled.Explore, null, tint = primaryText, modifier = Modifier.size(19.dp))
            Text(NavText.compassWeak, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ColumnScope.GpsNavPill(icon: ImageVector, text: String) {
    Row(Modifier.align(Alignment.CenterHorizontally).glass(CircleShape).padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, tint = primaryText, modifier = Modifier.size(19.dp))
        Text(text, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Compact explicit stop context: opening it never changes the route; only Add stop may. */
@Composable
private fun NavPlaceCard(model: AppModel, nav: Navigator) {
    val selection = model.navPlace ?: return
    val dark = LocalDark.current
    val place = selection.place
    val title = if (selection.droppedPin) NavText.droppedPin else place.name
    val subtitle = listOfNotNull(place.address, place.category).firstOrNull { it.isNotBlank() }
    Row(
        Modifier.fillMaxWidth().glass(RoundedCornerShape(20.dp)).padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(38.dp).clip(CircleShape).background(Aurora.accent(dark).copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.AddLocationAlt, null, tint = Aurora.accent(dark), modifier = Modifier.size(21.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle ?: NavText.stopQuestion, fontSize = 13.sp, color = Vela.muted(dark), maxLines = 1, overflow = TextOverflow.Ellipsis)
            when (nav.stopError) {
                StopAddError.ROUTE_CHANGED -> Text(NavText.routeChanged, fontSize = 12.sp, color = Color(0xFFB45309), maxLines = 2)
                StopAddError.ROUTING_FAILED -> Text(NavText.couldNotAddStop, fontSize = 12.sp, color = Color(0xFFB45309), maxLines = 2)
                StopAddError.POSITION_CHANGED -> Text(NavText.positionChanged, fontSize = 12.sp, color = Color(0xFFB45309), maxLines = 2)
                StopAddError.LAST_TARGET_BLOCKED -> Text(
                    NavText.pick(
                        "Žádný cíl nezbývá — vyberte náhradu, nebo cestu zrušte.",
                        "No target would remain — choose a replacement, or cancel the trip.",
                    ),
                    fontSize = 12.sp, color = Color(0xFFB45309), maxLines = 2,
                )
                null -> {}
            }
        }
        if (nav.stopAdding) {
            Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                CircularProgressIndicator(Modifier.size(17.dp), strokeWidth = 2.dp, color = Aurora.accent(dark))
                Text(NavText.addingStop, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = primaryText)
            }
        } else {
            Box(
                Modifier.heightIn(min = 44.dp).clip(CircleShape).background(Aurora.ctaGradient)
                    .tap { model.addNavStop() }.padding(horizontal = 15.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(NavText.addStop, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
            }
        }
        Box(Modifier.size(44.dp).clip(CircleShape).tap { model.closeNavPlace() }, contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Close, NavText.close, tint = Vela.muted(dark), modifier = Modifier.size(20.dp))
        }
    }
}

object Banner {
    /** "At the end of the road, turn left onto Burgess Road" is "At the end of the road, turn left" and "Burgess Road". */
    fun split(text: String): Pair<String, String>? {
        if (text.length <= 26) return null
        for (word in listOf(" onto ", " towards ", " toward ")) {
            val i = text.lastIndexOf(word)
            if (i < 0) continue
            val place = text.substring(i + word.length).trim()
            // "Take the exit toward" keeps its last word, so it still reads as a sentence.
            val action = if (word == " onto ") text.substring(0, i) else text.substring(0, i + word.length).trim()
            if (place.isEmpty() || action.length < 4) continue
            return action to place
        }
        return null
    }

    /** "6th exit" for a roundabout (the picture says the rest), else the instruction. */
    fun headline(m: Maneuver?): String {
        m ?: return "Follow the route"
        val n = m.exit
        if (m.type == ManeuverType.ROUNDABOUT && n != null) return NavText.pick("$n. výjezd", "${ordinal(n)} exit")
        val text = SpokenText.forScreen(m.instruction)
        // A bare "Turn right" when the street is known: name it, like driving does.
        val road = m.road
        // Only for a plain turn: an exit or a slip road's "road" is still the one being left
        // ("Take exit 42 onto M4" was shown where you leave the M4).
        val turns = setOf(ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT,
            ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT)
        if (road != null && m.type in turns && !text.contains("exit", ignoreCase = true) &&
            listOf(" onto ", " on ", " toward", " towards ", " at ", road).none { text.contains(it) }) return NavText.pick("$text · $road", "$text onto $road")
        return text
    }

    fun ordinal(n: Int): String {
        if (n % 100 in 11..13) return "${n}th"
        return when (n % 10) { 1 -> "${n}st"; 2 -> "${n}nd"; 3 -> "${n}rd"; else -> "${n}th" }
    }
}

/**
 * The banner's horizontal gesture: left = next instruction, right = previous. A vertical drag,
 * a tap, a list scroll or a side gesture never moves the instruction. One step per gesture.
 */
private fun Modifier.maneuverSwipe(model: AppModel, nav: Navigator, previewIndex: Int?, threshold: Float): Modifier =
    pointerInput(nav.route.id, previewIndex) {
        var x = 0f
        var y = 0f
        detectDragGestures(
            onDragStart = { x = 0f; y = 0f },
            onDrag = { change, dragAmount ->
                x += dragAmount.x
                y += dragAmount.y
                change.consume()
            },
            onDragEnd = {
                // Clearly horizontal (about 1.2× the vertical travel) and far enough.
                if (abs(x) >= threshold && abs(x) > abs(y) * 1.2f) {
                    if (x < 0) model.previewManeuver(1) else model.previewManeuver(-1)
                }
                x = 0f; y = 0f
            },
            onDragCancel = { x = 0f; y = 0f },
        )
    }

@Composable
private fun PreviewAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(Modifier.size(44.dp).clip(CircleShape).tap(onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size(22.dp))
    }
}

/**
 * Aurora blue gradient instruction banner (R03, R08, R09):
 * bold white maneuver arrow, instruction/street, distance on right, optional driving-only lane bar, and frosted "Then" bar.
 */
@Composable
fun InstructionBanner(model: AppModel, nav: Navigator, showThen: Boolean = true, maxStepsHeight: Dp = 210.dp) {
    val dark = LocalDark.current
    val previewIndex = model.previewIndex?.takeIf {
        model.previewRouteId == nav.route.id && model.previewRouteGeneration == nav.routeGeneration
    }
    val preview = previewIndex != null
    LaunchedEffect(nav, nav.routeGeneration, previewIndex) {
        if (previewIndex != null) nav.loadPreviewLanes(previewIndex)
    }
    val m = previewIndex?.let { nav.route.maneuvers.getOrNull(it) } ?: nav.nextManeuver
    val leftTraffic = Geo.drivesOnLeft(m?.location ?: LatLng(0.0, 0.0))
    val refs = remember(m?.instruction) { RoadRefs.find(m?.instruction ?: "") }
    val p = nav.progress
    val isDriving = nav.route.mode == TravelMode.DRIVE
    val distance = if (preview && m != null && p != null) max(0.0, m.alongMeters - p.alongMeters) else p?.distanceToNext
    val density = LocalDensity.current
    val swipeThreshold = with(density) { 32.dp.toPx() }
    var stepsExpanded by rememberSaveable(nav.route.id, previewIndex) { mutableStateOf(false) }
    val reduceMotion = reduceMotionEnabled()
    val primaryIndex = previewIndex ?: p?.nextIndex
    val steps = remember(nav.route.maneuvers, primaryIndex, if (stepsExpanded) p?.alongMeters else null) {
        UpcomingSteps.after(nav.route, primaryIndex, p?.alongMeters ?: 0.0)
    }
    val canExpand = steps.isNotEmpty()
    fun toggleSteps() { if (canExpand) stepsExpanded = !stepsExpanded }

    // Keep the actual next turn in view. An earlier junction only adds a lane strip.
    // Defense in depth: even if a stale stored split survived a retirement transition, the
    // banner never shows it without reliable lane evidence right now.
    val laneAhead = if (!preview && isDriving && nav.reliableForLanes) nav.laneAhead else null

    // Compact pill on very long highway stretches (> 3.2 km).
    if (laneAhead == null && !preview && isDriving && distance != null && distance > 3200 && m?.type != ManeuverType.ARRIVE) {
        val head = Banner.headline(m)
        Column(
            Modifier.fillMaxWidth().maneuverSwipe(model, nav, previewIndex, swipeThreshold),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier
                    .heightIn(min = 50.dp)
                    .shadow(8.dp, CircleShape)
                    .clip(CircleShape)
                    .background(Aurora.ctaGradient)
                    .border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape)
                    .padding(horizontal = 16.dp)
                    .tap { toggleSteps() }
                    .semantics {
                        contentDescription = "In ${Fmt.distance(distance)}, $head"
                        stateDescription = if (stepsExpanded) NavText.upcomingStepsExpanded else NavText.upcomingStepsCollapsed
                        customActions = listOf(
                            CustomAccessibilityAction(if (stepsExpanded) NavText.hideUpcomingSteps else NavText.showUpcomingSteps) {
                                toggleSteps(); true
                            },
                        )
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (m?.type == ManeuverType.ROUNDABOUT) RoundaboutDiagram(m.roundabout, m.exit ?: 1, leftTraffic, Modifier.size(32.dp), number = false)
                else Icon(maneuverIcon(m?.type ?: ManeuverType.STRAIGHT), null, tint = Color.White, modifier = Modifier.size(28.dp))
                // Fixed-width tabular distance: the pill never resizes as digits change.
                Box(Modifier.widthIn(min = (88f * SpeedHudLayout.textScale(density.fontScale)).dp), contentAlignment = Alignment.CenterStart) {
                    Text(Fmt.distance(distance), fontSize = (22f * SpeedHudLayout.textScale(density.fontScale)).sp, fontWeight = FontWeight.ExtraBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, softWrap = false, style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"))
                }
                if (refs.isNotEmpty()) refs.take(2).forEach { RoadShield(it) }
                else Text(
                    Banner.split(head)?.second ?: head,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (canExpand) Icon(
                    if (stepsExpanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    null, tint = Color.White.copy(alpha = 0.82f), modifier = Modifier.size(19.dp),
                )
            }
            AnimatedVisibility(
                visible = stepsExpanded && canExpand,
                enter = if (reduceMotion) EnterTransition.None else expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                exit = if (reduceMotion) ExitTransition.None else shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
            ) {
                UpcomingStepsPanel(model, steps, maxStepsHeight)
            }
        }
        return
    }

    // Driving lane guidance only — never shown in walking mode (R09 / spec 3.4). Valid ordered
    // provider arrows render even when the provider does not name a preferred lane; only the
    // "Use … lane(s)" copy is omitted in that case.
    val lanes = laneAhead?.lanes ?: if (preview || nav.reliableForLanes)
        LaneGuidance.display(m, distance, nav.route.mode, preview) else null

    Column(
        Modifier
            .fillMaxWidth()
            .maneuverSwipe(model, nav, previewIndex, swipeThreshold)
            .semantics {
                stateDescription = if (stepsExpanded) NavText.upcomingStepsExpanded else NavText.upcomingStepsCollapsed
                customActions = listOf(
                    CustomAccessibilityAction(if (stepsExpanded) NavText.hideUpcomingSteps else NavText.showUpcomingSteps) {
                        toggleSteps(); true
                    },
                    CustomAccessibilityAction("Next instruction") { model.previewManeuver(1); true },
                    CustomAccessibilityAction("Previous instruction") { model.previewManeuver(-1); true },
                    CustomAccessibilityAction("Back to navigation") { model.endManeuverPreview(recenter = true); true },
                )
            },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val cardShape = RoundedCornerShape(24.dp)
        Column(Modifier.fillMaxWidth().shadow(10.dp, cardShape).clip(cardShape)
            .background(Aurora.guidanceGradient)
            .border(if (dark) 2.dp else 1.dp, if (dark) Aurora.cyanEdge else Color.White.copy(alpha = 0.55f), cardShape)) {
            if (previewIndex != null && m != null) {
                val (position, total) = remember(nav.route.maneuvers, previewIndex) {
                    model.previewPosition(nav, previewIndex)
                }
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Filled.Visibility, null, tint = Color(0xFF80EDFF), modifier = Modifier.size(17.dp))
                    Text(NavText.pick("Náhled manévru", "Maneuver preview"), fontSize = 13.sp,
                        fontWeight = FontWeight.Bold, color = Color(0xFFB4F5FF), maxLines = 2,
                        overflow = TextOverflow.Ellipsis, lineHeight = 16.sp, modifier = Modifier.weight(1f))
                    Text("$position / $total", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    PreviewAction(Icons.Filled.KeyboardArrowLeft, NavText.pick("Předchozí pokyn", "Previous instruction")) { model.previewManeuver(-1) }
                    if (position < total) PreviewAction(Icons.Filled.KeyboardArrowRight, NavText.pick("Další pokyn", "Next instruction")) { model.previewManeuver(1) }
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val stackDistance = maxWidth < (if (preview) 338.dp else 360.dp) || density.fontScale > 1.15f
                Row(
                    Modifier.fillMaxWidth().tap { toggleSteps() }
                        .padding(start = 12.dp, end = 14.dp, top = if (preview) 2.dp else 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (m?.type == ManeuverType.ROUNDABOUT) {
                        Box(Modifier.size(62.dp).clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                            RoundaboutDiagram(m.roundabout, m.exit ?: 1, leftTraffic, Modifier.size(54.dp))
                        }
                    } else {
                        Box(Modifier.size(46.dp), contentAlignment = Alignment.Center) {
                            Icon(maneuverIcon(m?.type ?: ManeuverType.STRAIGHT), null, tint = Color.White, modifier = Modifier.size(39.dp))
                        }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (stackDistance && distance != null) {
                            Text(Fmt.distance(distance), fontSize = 21.sp, fontWeight = FontWeight.ExtraBold,
                                lineHeight = 24.sp, color = Color.White)
                        }
                        if (refs.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            refs.take(2).forEach { RoadShield(it) }
                        }
                        val head = Banner.headline(m)
                        val parts = Banner.split(head)
                        if (parts != null) {
                            Text(parts.first, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Color.White.copy(alpha = 0.86f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(parts.second, fontSize = 21.sp, fontWeight = FontWeight.ExtraBold, color = Color.White,
                                maxLines = PreviewLayout.INSTRUCTION_MAX_LINES, overflow = TextOverflow.Ellipsis, lineHeight = 24.sp)
                        } else {
                            Text(head, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = Color.White,
                                maxLines = PreviewLayout.INSTRUCTION_MAX_LINES, overflow = TextOverflow.Ellipsis, lineHeight = 24.sp)
                        }
                        if (refs.isEmpty() && m?.type == ManeuverType.ROUNDABOUT) m.road?.takeUnless { it.contains("roundabout", ignoreCase = true) }?.let {
                            Text(NavText.pick("na $it", "onto $it"), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Color.White.copy(alpha = 0.85f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (!stackDistance && distance != null) {
                        Box(Modifier.width(1.dp).height(42.dp).background(Color.White.copy(alpha = 0.28f)))
                        // Stable fixed-width tabular column (Nova monospaced digits): the
                        // instruction column never shifts as the distance counts down.
                        Box(Modifier.widthIn(min = (96f * SpeedHudLayout.textScale(density.fontScale)).dp), contentAlignment = Alignment.CenterEnd) {
                            Text(
                                Fmt.distance(distance),
                                fontSize = (24f * SpeedHudLayout.textScale(density.fontScale)).sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                softWrap = false,
                                style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
                                textAlign = androidx.compose.ui.text.style.TextAlign.End,
                            )
                        }
                        if (!preview && canExpand) Icon(
                            if (stepsExpanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                            null, tint = Color.White.copy(alpha = 0.82f), modifier = Modifier.size(19.dp),
                        )
                    } else if (!preview && canExpand) {
                        Icon(if (stepsExpanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                            null, tint = Color.White, modifier = Modifier.size(19.dp))
                    }
                }
            }
        }

        // Driving-only lane bar matching R03/R08. A hint without actual lane data leaves the
        // ordinary instruction and traffic-light row; no empty lane strip is drawn.
        if (lanes != null) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                // Nearer-split cue: the instruction lives INSIDE the lane panel (no stacked
                // pill), with the route's real movement there — never a hardcoded STRAIGHT.
                // Same junction as the primary maneuver: one combined text, no second distance
                // (the card already shows that junction's distance). No reliable advice:
                // neutral arrows only, no header.
                val split = laneAhead
                val splitCue = split?.let { LaneGuidance.splitCue(it.lanes, it.movement) }
                val splitDistance = if (split != null && p != null) split.meters - p.alongMeters else null
                val splitHeader = if (split != null && splitCue != null) {
                    val cueText = splitCue.advice?.let { NavText.splitAdvice(it, split.movement) }
                        ?: splitCue.directionOnlyMovement?.let { NavText.directionOnlySplit(it) }
                    cueText?.let { text ->
                        // Passing the split point (within its tolerance, or stopped jitter)
                        // must never render a negative distance: clamp, and omit under 10m.
                        if (split.sameJunctionAsNext || splitDistance == null || splitDistance < 10.0) text
                        else text + " · " + Fmt.distance(maxOf(0.0, splitDistance))
                    }
                } else null
                LaneStrip(
                    lanes,
                    split?.movement ?: m?.type,
                    highlightIndices = if (split != null) splitCue?.advice?.let { (it.first..it.last).toSet() } ?: emptySet() else null,
                    headerText = splitHeader,
                    summaryText = splitHeader,
                )
            }
        }

        if (preview) {
            Row(Modifier.heightIn(min = 44.dp).clip(CircleShape).background(Color(0xFF0753C9))
                .tap { model.endManeuverPreview(true) }.padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Navigation, null, tint = Color.White, modifier = Modifier.size(20.dp))
                Text(NavText.pick("Zpět k navigaci", "Back to navigation"), fontSize = 16.sp,
                    fontWeight = FontWeight.Bold, color = Color.White)
            }
        }

        AnimatedVisibility(
            visible = stepsExpanded && canExpand,
            enter = if (reduceMotion) EnterTransition.None else expandVertically(expandFrom = Alignment.Top) + fadeIn(),
            exit = if (reduceMotion) ExitTransition.None else shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
        ) {
            UpcomingStepsPanel(model, steps, maxStepsHeight)
        }

        // Secondary "Then" frosted pill (R03/R08/R09). Hidden while previewing another junction:
        // that is a separate look at the route, not the live next instruction. The expanded list
        // already carries the same subsequent instruction, so it is not duplicated.
        if (!preview && showThen && nav.thenManeuver != null && !(stepsExpanded && canExpand)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .glass(KRadius.chip)
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThenView(nav)
            }
        }
    }
}

/**
 * Animated, scrollable subsequent instructions immediately under the primary maneuver.
 * Stage D: each row is directly tappable — it focuses that exact maneuver (its real
 * route index) with the existing direction-aware preview; guidance itself never moves.
 */
@Composable
private fun UpcomingStepsPanel(model: AppModel, steps: List<UpcomingStep>, maxHeight: Dp) {
    val dark = LocalDark.current
    Column(
        Modifier.fillMaxWidth()
            .heightIn(max = maxHeight)
            .clip(RoundedCornerShape(18.dp))
            .background(if (dark) Color(0xF21C2B54) else Color(0xF2F6F9FF))
            .border(1.dp, if (dark) Aurora.cyanEdge.copy(alpha = 0.28f) else Color(0x220F172A),
                RoundedCornerShape(18.dp))
            .verticalScroll(rememberScrollState())
            .padding(vertical = 6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(NavText.upcomingSteps, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold,
                color = primaryText)
        }
        steps.forEach { step ->
            val headline = Banner.headline(step.maneuver)
            val distance = Fmt.distance(step.distanceMeters)
            Row(
                Modifier.fillMaxWidth()
                    .tap { model.previewManeuverAt(step.index) }
                    .padding(horizontal = 14.dp, vertical = 8.dp)
                    .semantics { contentDescription = NavText.upcomingStep(distance, headline) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val shape = step.maneuver.roundabout
                val exit = step.maneuver.exit
                if (shape != null && exit != null && UpcomingSteps.verifiedRoundabout(step.maneuver)) {
                    RoundaboutDiagram(
                        shape, exit, Geo.drivesOnLeft(step.maneuver.location),
                        Modifier.size(30.dp), number = false,
                    )
                } else {
                    // Unknown exit or unverified layout: a neutral roundabout glyph, never a guessed
                    // first-exit diagram.
                    Icon(maneuverIcon(step.maneuver.type), null, tint = primaryText,
                        modifier = Modifier.size(28.dp))
                }
                Text(headline, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = primaryText,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(distance, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold,
                    color = primaryText, maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun ThenView(nav: Navigator) {
    val then = nav.thenManeuver ?: return
    val dark = LocalDark.current
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        // Big and bold, in the banner's main colour (white at night), so it reads at a glance.
        Text(NavText.then, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = primaryText)
        // A roundabout drawn the way you'll really go round (clockwise in the UK, out at your exit),
        // not one fixed "loop left" picture.
        if (then.type == ManeuverType.ROUNDABOUT) RoundaboutDiagram(then.roundabout, then.exit ?: 1, Geo.drivesOnLeft(then.location), Modifier.size(34.dp), number = false)
        else Icon(maneuverIcon(then.type), null, tint = primaryText, modifier = Modifier.size(32.dp))
        val n = then.exit
        if (then.type == ManeuverType.ROUNDABOUT && n != null) {
            // Which exit, so the next roundabout is known before the banner changes.
            Box(Modifier.defaultMinSize(24.dp, 24.dp).clip(CircleShape).background(hex(0x0F766E)), contentAlignment = Alignment.Center) {
                Text("$n", fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
            }
        }
        // How soon after this turn it comes, so there's time to pick the lane for it.
        nav.thenGap?.let { Text(NavText.after(Fmt.distance(it)), fontSize = 17.sp, fontWeight = FontWeight.ExtraBold, color = primaryText, maxLines = 1, softWrap = false) }
    }
}

/**
 * The limit as its road sign with your speed in a small see-through tile under it. The tile turns red
 * when you're over, so that's the only loud thing about it.
 */
@Composable
fun SpeedBadge(mps: Double, limitKmh: Double?, coming: LimitDrop? = null, speedKnown: Boolean = true) {
    val dark = LocalDark.current
    val metric = Fmt.metric
    // Fixed-size tile/sign: glyphs compact under Dynamic Type like NextLimitTile,
    // so three-digit limits never clip inside the fixed containers.
    val compact = SpeedHudLayout.textScale(LocalDensity.current.fontScale)
    val v = (mps * (if (metric) 3.6 else 2.23694)).roundToInt()
    // Red once more than a little over the (unit-aware) limit; unknown speed never red.
    val over = SpeedLimitTracker.overLimit(if (speedKnown) mps * 3.6 else null, limitKmh, imperial = !metric)
    val tile = RoundedCornerShape(20.dp)
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // The next limit sits in the same column as the signs, never out toward the arrow.
        AnimatedVisibility(limitKmh != null && coming != null, enter = slideInVertically { it / 2 } + fadeIn(), exit = fadeOut()) {
            var last by remember { mutableStateOf(coming) }
            if (coming != null) last = coming
            last?.let { NextLimitTile(it) }
        }
        if (limitKmh != null) SpeedLimitSign(limitKmh, 66.dp, textScale = compact)
        Column(Modifier.size(68.dp, 62.dp).glass(tile).background(if (over) Vela.closed else Color.Transparent),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            // Unknown GPS speed reads as an em dash — never a stale 0, never red.
            Text(if (speedKnown) "$v" else "—", fontSize = (30f * compact).sp, fontWeight = FontWeight.ExtraBold, color = if (over) Color.White else primaryText, lineHeight = (32f * compact).sp)
            Text(if (metric) "km/h" else "mph", fontSize = (13f * compact).sp, fontWeight = FontWeight.SemiBold,
                color = if (over) Color.White.copy(alpha = 0.85f) else Vela.muted(dark), lineHeight = (13f * compact).sp)
        }
    }
}

/**
 * The next confirmed limit change (an increase or a decrease), a little sign with how far to go
 * under it, in a small tile the width of the speed tile below. It counts down and goes once the
 * new limit starts and the big sign has taken the new value.
 */
@Composable
fun NextLimitTile(drop: LimitDrop) {
    val fontScale = LocalDensity.current.fontScale
    val compact = SpeedHudLayout.textScale(fontScale)
    Column(
        Modifier.width(SpeedHudLayout.NEXT_TILE_WIDTH_DP.dp).glass(RoundedCornerShape(16.dp))
            .padding(
                top = SpeedHudLayout.NEXT_TILE_TOP_PADDING_DP.dp,
                bottom = SpeedHudLayout.NEXT_TILE_BOTTOM_PADDING_DP.dp,
            )
            .semantics { contentDescription = "Limit changes to ${if (Fmt.metric) drop.kmh.roundToInt() else Fmt.postedMph(drop.kmh)} in ${Fmt.distance(drop.meters)}" },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(SpeedHudLayout.NEXT_TILE_SPACING_DP.dp),
    ) {
        SpeedLimitSign(drop.kmh, SpeedHudLayout.NEXT_SIGN_DP.dp, textScale = compact)
        Text(
            Fmt.distance(drop.meters),
            fontSize = (SpeedHudLayout.NEXT_DISTANCE_FONT_SP * compact).sp,
            fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1,
            textAlign = TextAlign.Center,
        )
    }
}

/** The posted limit: a US-style white sign in miles, a round red-ringed one in kilometers or in Britain. */
@Composable
fun SpeedLimitSign(kmh: Double, size: Dp = 56.dp, textScale: Float = 1f) {
    if (Fmt.metric || Fmt.yards) {
        val n = if (Fmt.metric) kmh.roundToInt() else Fmt.postedMph(kmh)
        Box(Modifier.size(size).shadow(2.dp, CircleShape).clip(CircleShape).background(Color.White)
            .border(size * 0.11f, hex(0xD93025), CircleShape), contentAlignment = Alignment.Center) {
            Text("$n", fontSize = (size.value * 0.4f * textScale).sp, fontWeight = FontWeight.ExtraBold, color = Color.Black)
        }
    } else {
        // OSM limits in the US are mapped in mph; round back to the posted number.
        val mph = Fmt.postedMph(kmh)
        Column(
            Modifier.size(
                SpeedHudLayout.signWidthDp(size.value, rectangularMph = true).dp,
                SpeedHudLayout.signHeightDp(size.value, rectangularMph = true).dp,
            ).shadow(5.dp, RoundedCornerShape(6.dp)).clip(RoundedCornerShape(6.dp))
                .background(Color.White).padding(2.dp).border(2.dp, Color.Black, RoundedCornerShape(5.dp)),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            Text("SPEED\nLIMIT", fontSize = (size.value * 0.14f * textScale).sp, fontWeight = FontWeight.Bold, color = Color.Black, textAlign = TextAlign.Center,
                lineHeight = (size.value * 0.15f * textScale).sp)
            Text("$mph", fontSize = (size.value * 0.4f * textScale).sp, fontWeight = FontWeight.ExtraBold, color = Color.Black,
                lineHeight = (size.value * 0.42f * textScale).sp)
        }
    }
}

/** The chips under the faster route's title: further or shorter, and any charge it adds (text, and whether it's amber). */
fun fasterFacts(o: FasterOffer): List<Pair<String, Boolean>> {
    val out = mutableListOf<Pair<String, Boolean>>()
    // Under a quarter of a mile either way isn't worth a word.
    if (abs(o.extraMeters) >= 400) {
        val d = Fmt.distance(abs(o.extraMeters))
        out += if (o.extraMeters > 0) NavText.pick("$d delší", "$d longer") to true
        else NavText.pick("$d kratší", "$d shorter") to false
    }
    o.newCharges.forEach { out += it to true }
    return out
}

/** A faster route found on the way, in place of the trip bar: keep yours or take it. Left alone, it expires untouched. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FasterRouteCard(offer: FasterOffer, onKeep: () -> Unit, onTake: () -> Unit) {
    val dark = LocalDark.current
    // How much of the wait is left, as the bar under the words.
    val left = remember(offer) { androidx.compose.animation.core.Animatable(1f) }
    LaunchedEffect(offer) {
        left.animateTo(0f, tween(max(100L, offer.untilMillis - nowMillis()).toInt().coerceAtMost(60_000),
            easing = androidx.compose.animation.core.LinearEasing))
    }
    Column(Modifier.padding(horizontal = 12.dp).padding(bottom = 4.dp).fillMaxWidth().glass(RoundedCornerShape(28.dp)).padding(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val title = when (offer.kind) {
                FasterKind.SAME -> NavText.pick("Jiná trasa · stejně rychle", "Another route · same speed")
                FasterKind.APPROX -> NavText.pick("Jiná trasa · přibližně stejně rychle", "Another route · about the same speed")
                FasterKind.FASTER -> NavText.pick("Jiná trasa · ušetří ${offer.minutes} min", "Different route · saves ${offer.minutes} min")
            }
            Text(title, fontSize = 23.sp, fontWeight = FontWeight.ExtraBold, color = primaryText, maxLines = 2,
                softWrap = true, overflow = TextOverflow.Ellipsis)
            // A countdown, so it's clear how long there is to decide. Expiry never takes it.
            var secs by remember(offer) { mutableStateOf(max(0L, (offer.untilMillis - nowMillis() + 999) / 1000)) }
            LaunchedEffect(offer) { while (secs > 0) { delay(1000); secs = max(0L, (offer.untilMillis - nowMillis() + 999) / 1000) } }
            Text(
                (offer.via?.let { "${NavText.pick("přes", "via")} $it · " } ?: "") +
                    (if (secs > 0) NavText.pick("nabídka vyprší za $secs s", "offer expires in $secs s")
                    else NavText.pick("nabídka vypršela", "offer expired")),
                fontSize = 16.sp, fontWeight = FontWeight.Bold,
                color = Vela.accentText(dark), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        // What else changes: only shown when something does, so a plain faster way looks as before.
        val facts = fasterFacts(offer)
        if (facts.isNotEmpty()) {
            // Wraps to a second line rather than cutting a price off on a narrow phone.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                facts.forEach { (text, warn) ->
                    Row(Modifier.height(32.dp).clip(CircleShape).background(if (warn) Vela.warnFill(dark) else Vela.chip(dark)).padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        val c = if (warn) Vela.warnText(dark) else primaryText
                        Icon(if (text.endsWith("longer") || text.endsWith("shorter") || text.endsWith("delší") || text.endsWith("kratší")) Icons.Filled.SwapHoriz else if (text in offer.newZones) Icons.Filled.Eco else Icons.Filled.CurrencyPound, null,
                            tint = c, modifier = Modifier.size(17.dp))
                        Text(text, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = c, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(4.dp)) {
            Box(Modifier.fillMaxWidth(left.value).fillMaxHeight().clip(CircleShape).background(Vela.accent(dark)))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.weight(1f).heightIn(min = 60.dp).clip(CircleShape).background(Vela.chip(dark)).tap(onKeep).padding(horizontal = 12.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
                Text(NavText.pick("Ponechat aktuální", "Keep current"), fontSize = 19.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Box(Modifier.weight(1f).heightIn(min = 60.dp).clip(CircleShape).background(Vela.accent(dark)).tap(onTake).padding(horizontal = 12.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
                Text(NavText.pick("Přepnout trasu", "Switch route"), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Vela.onAccent(dark), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * Stage F's comparison sheet inside the driving panel. The accepted route keeps running behind
 * it; only tapping a candidate adopts that route, and closing leaves everything unchanged.
 */
@Composable
fun AlternativeRoutesCard(
    nav: Navigator,
    onRetry: () -> Unit,
    onPreview: (Int) -> Unit,
    onConfirm: () -> Unit,
    onClose: () -> Unit,
    explanation: RouteExplanationSnapshot? = null,
    onExplain: () -> Unit = {},
) {
    val dark = LocalDark.current
    val currentSeconds = nav.alternativeReferenceSeconds ?: nav.progress?.remainingSeconds ?: nav.route.durationSeconds
    val currentMeters = nav.alternativeReferenceMeters ?: nav.progress?.remainingMeters ?: nav.route.distanceMeters
    val satellite = AppSettings.satellite
    // C4: the same comparison model as planning. The accepted route's remaining ETA and distance
    // are the reference; the full route duration would make every live alternative look slower.
    val comparisons = RouteComparison.rows(
        candidates = buildList {
            add(RouteComparison.Candidate(nav.route, index = -1, durationSeconds = currentSeconds, distanceMeters = currentMeters))
            nav.alternativeCandidates.forEachIndexed { i, alt -> add(RouteComparison.Candidate(alt.route, i)) }
        },
        selectedId = nav.route.id,
        nowMillis = nowMillis(),
    ).associateBy { it.routeId }
    Column(
        Modifier.padding(horizontal = 12.dp).padding(bottom = 4.dp).fillMaxWidth()
            .glass(RoundedCornerShape(28.dp)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Vela.tonal(dark)),
                contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.AltRoute, null, tint = Aurora.accent(dark), modifier = Modifier.size(22.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text("Alternative routes", fontSize = 21.sp, fontWeight = FontWeight.ExtraBold,
                    color = primaryText, maxLines = 1)
                Text(
                    if (nav.stops.isEmpty()) "to ${nav.destination.name}"
                    else "to ${nav.destination.name} · ${nav.stops.size} stop${if (nav.stops.size == 1) "" else "s"}",
                    fontSize = 13.sp, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Your accepted route is always the reference, never a tappable candidate.
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Vela.chip(dark))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(hex(MapLineStyle.activeColor(dark, satellite))))
            Column(Modifier.weight(1f)) {
                Text("Your route", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = primaryText)
                Text("Keeps running while alternatives load", fontSize = 12.sp, color = secondaryText,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(Fmt.duration(currentSeconds), fontSize = 17.sp, fontWeight = FontWeight.Bold, color = primaryText)
                Text(Fmt.distance(currentMeters), fontSize = 12.sp, color = secondaryText)
            }
        }

        // V2 A2: deterministic explanation from these very comparison rows (always available;
        // the on-device model may only validate the intent against the same facts).
        PillButton(
            NavText.pick("Proč jet tudy?", "Why this route?"),
            Icons.Filled.AutoAwesome,
        ) { onExplain() }
        if (explanation != null) {
            Text(explanation.text, fontSize = 14.sp, color = primaryText, maxLines = 6)
            Text(
                explanation.provenance, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }

        when {
            nav.alternativeLoading -> Row(
                Modifier.fillMaxWidth().padding(vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp, color = Aurora.accent(dark))
                Column {
                    Text("Finding other routes…", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = primaryText)
                    Text("Guidance, ETA and recovery continue.", fontSize = 13.sp, color = secondaryText)
                }
            }
            nav.alternativeError != null -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(nav.alternativeError!!, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = primaryText)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PillButton("Try again", Icons.Filled.Refresh, filled = true, onClick = onRetry)
                    PillButton("Back to guidance", Icons.Filled.Close, onClick = onClose)
                }
            }
            nav.alternativeCandidates.isEmpty() -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("No other route is different enough to offer right now.", fontSize = 15.sp,
                    fontWeight = FontWeight.Medium, color = primaryText)
                Text("Your current route is unchanged.", fontSize = 13.sp, color = secondaryText)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PillButton("Try again", Icons.Filled.Refresh, filled = true, onClick = onRetry)
                    PillButton("Back to guidance", Icons.Filled.Close, onClick = onClose)
                }
            }
            else -> {
                Text("Tap a route to use it. Guidance continues until you tap.",
                    fontSize = 12.sp, color = secondaryText)
                nav.alternativeCandidates.forEachIndexed { index, alt ->
                    val selected = nav.alternativePreviewIndex == index
                    val row = comparisons[alt.route.id]
                    val deltaLabel = row?.let { NavText.comparisonDeltaMinutes(it.displayDeltaMinutes) } ?: alt.deltaLabel
                    val distanceDelta = row?.let { NavText.comparisonDistanceDelta(it.deltaMeters) }
                    val facts = row?.benefits
                        ?.let { NavText.displayBenefits(it) }
                        ?.take(2)
                        ?.joinToString(" · ") { NavText.benefit(it) }
                        ?.takeIf { it.isNotBlank() }
                    val detail = alt.route.summary?.let { "via $it" } ?: "Alternative ${index + 1}"
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(16.dp))
                            .background(if (selected) Vela.tonal(dark) else Color.Transparent)
                            .tap { onPreview(index) }
                            .semantics {
                                contentDescription = "Use alternative ${index + 1}, " +
                                    "${Fmt.duration(alt.route.durationSeconds)}, $deltaLabel, $detail" +
                                    (distanceDelta?.let { ", $it" } ?: "") +
                                    (facts?.let { ", $it" } ?: "")
                            }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(Modifier.size(10.dp).clip(CircleShape)
                            .background(hex(if (selected) MapLineStyle.alternativePreviewColor(index, dark, satellite)
                                else MapLineStyle.alternativeColor(index, dark, satellite))))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(Fmt.duration(alt.route.durationSeconds), fontSize = 18.sp,
                                fontWeight = FontWeight.ExtraBold, color = primaryText)
                            Text(
                                listOfNotNull(detail, Fmt.distance(alt.route.distanceMeters), distanceDelta, facts)
                                    .joinToString(" · "),
                                fontSize = 12.sp, color = secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(deltaLabel, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                                color = if (row?.faster == true || alt.faster) Aurora.mint(dark) else primaryText, maxLines = 1)
                            Text(
                                row?.let { "${NavText.pick("Příjezd", "Arrive")} ${Fmt.time(it.arrivalMillis)}" }
                                    ?: "arrive ${Fmt.arrivalTime(alt.route.durationSeconds)}",
                                fontSize = 12.sp, color = secondaryText, maxLines = 1,
                            )
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PillButton("Back to guidance", Icons.Filled.Close, onClick = onClose)
                    if (nav.alternativePreviewIndex != null) {
                        PillButton("Use this route", Icons.Filled.Check, filled = true, onClick = onConfirm)
                    }
                }
            }
        }
    }
}

/**
 * D2 compact alternatives strip: the panel's resting state. One tap on a candidate adopts it
 * immediately (atomic, by candidate identity); expansion happens only via the handle button
 * here (the sheet's own drag still works above this). Loading/error/empty share the strip.
 */
@Composable
private fun AlternativeStripCard(
    nav: Navigator,
    onRetry: () -> Unit,
    onAdopt: (String) -> Unit,
    onExpand: () -> Unit,
    onClose: () -> Unit,
) {
    val dark = LocalDark.current
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            .glass(RoundedCornerShape(24.dp)).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                Text(
                    NavText.pick("Další trasy", "Other routes"),
                    fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, color = primaryText,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                Modifier.size(44.dp).clip(CircleShape).tap(onExpand)
                    .semantics { contentDescription = NavText.pick("Rozbalit alternativy", "Expand alternatives") },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.KeyboardArrowUp, null, tint = secondaryText, modifier = Modifier.size(22.dp))
            }
            Box(
                Modifier.size(44.dp).clip(CircleShape).tap(onClose)
                    .semantics { contentDescription = NavText.pick("Zavřít alternativy", "Close alternatives") },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Close, null, tint = secondaryText, modifier = Modifier.size(20.dp))
            }
        }
        when {
            nav.alternativeLoading -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.5.dp, color = Aurora.accent(dark))
                Text(
                    NavText.pick("Hledám jiné trasy…", "Finding other routes…"),
                    fontSize = 14.sp, color = primaryText, maxLines = 1,
                )
            }
            nav.alternativeError != null -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    nav.alternativeError!!, fontSize = 13.sp, color = primaryText,
                    maxLines = 2, modifier = Modifier.weight(1f),
                )
                PillButton(NavText.pick("Zkusit znovu", "Retry"), Icons.Filled.Refresh, filled = true, onClick = onRetry)
            }
            nav.alternativeCandidates.isEmpty() -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    NavText.pick(
                        "Teď není jiná dost odlišná trasa.",
                        "No sufficiently different route right now.",
                    ),
                    fontSize = 13.sp, color = secondaryText, maxLines = 2, modifier = Modifier.weight(1f),
                )
                PillButton(NavText.pick("Zkusit znovu", "Retry"), Icons.Filled.Refresh, filled = true, onClick = onRetry)
            }
            else -> {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    nav.alternativeCandidates.forEach { alt ->
                        Box(
                            Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(16.dp))
                                .background(Vela.chip(dark))
                                .tap { onAdopt(alt.candidateId) }
                                .semantics {
                                    contentDescription = NavText.pick("Použít trasu", "Use route") + ", " +
                                        "${Fmt.duration(alt.route.durationSeconds)}, ${alt.deltaLabel}, " +
                                        "${Fmt.distance(alt.route.distanceMeters)}"
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    Fmt.shortDuration(alt.route.durationSeconds),
                                    fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, color = primaryText,
                                    maxLines = 1,
                                )
                                Text(
                                    alt.deltaLabel, fontSize = 11.sp,
                                    color = if (alt.faster) Aurora.mint(dark) else secondaryText,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
                if (nav.alternativeChoices.isNotEmpty()) {
                    Text(
                        NavText.pick("Kterou trasu použít?", "Which route?"),
                        fontSize = 13.sp, fontWeight = FontWeight.Bold, color = primaryText,
                    )
                    nav.alternativeChoices.forEach { choice ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp))
                                .background(Vela.tonal(dark))
                                .tap { onAdopt(choice.candidateId) }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                "${Fmt.duration(choice.route.durationSeconds)} · ${choice.deltaLabel} · ${Fmt.distance(choice.route.distanceMeters)}",
                                fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = primaryText,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Stage D: the lower guidance card keeps the retained final destination and every remaining stop
 * in order. Tapping it opens the same ordered list in an editable itinerary.
 */
@Composable
private fun TripItinerarySummary(nav: Navigator, onOpen: () -> Unit) {
    val dark = LocalDark.current
    val entries = buildList {
        nav.stops.forEachIndexed { i, place -> add(ItineraryEntry(place, i + 1, next = i == 0)) }
        add(ItineraryEntry(nav.destination, stopNumber = null, next = nav.stops.isEmpty()))
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Vela.chip(dark))
            .tap(onOpen).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Filled.AltRoute, null, tint = Aurora.accent(dark), modifier = Modifier.size(19.dp))
            Text("Trip itinerary", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = primaryText,
                modifier = Modifier.weight(1f))
            Text(
                if (nav.stops.isEmpty()) "Destination" else "${nav.stops.size} stop${if (nav.stops.size == 1) "" else "s"}",
                fontSize = 12.sp, color = secondaryText,
            )
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = secondaryText, modifier = Modifier.size(18.dp))
        }
        entries.forEach { entry ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (entry.stopNumber != null) {
                    Box(Modifier.size(20.dp).clip(CircleShape).background(Aurora.accent(dark)),
                        contentAlignment = Alignment.Center) {
                        Text("${entry.stopNumber}", fontSize = 11.sp, fontWeight = FontWeight.ExtraBold,
                            color = Vela.onAccent(dark))
                    }
                } else {
                    Icon(Icons.Filled.Flag, null, tint = Aurora.accent(dark), modifier = Modifier.size(18.dp))
                }
                Text(entry.place.name, fontSize = 13.sp, fontWeight = if (entry.next) FontWeight.Bold else FontWeight.Medium,
                    color = primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(
                    when {
                        entry.next && !entry.isDestination -> "Next"
                        entry.isDestination -> "Destination"
                        else -> "Stop ${entry.stopNumber}"
                    },
                    fontSize = 11.sp, color = secondaryText, maxLines = 1,
                )
            }
        }
    }
}

/**
 * H2 supplementary metrics inside the bottom panel. Width-budgeted and single-line; unavailable
 * values are dropped instead of showing fake zeros. Critical guidance lives above and is never
 * touched by this row.
 */
@Composable
private fun navMetricBadgeValues(nav: Navigator, model: AppModel, widthDp: Float): List<String> {
    val metrics = NavMetricsPolicy.compactMetrics(AppSettings.navMetrics, widthDp)
    if (metrics.isEmpty()) return emptyList()
    val elevation = model.routeElevation?.takeIf { model.elevationRouteId == nav.route.id }
    return metrics.mapNotNull { metric ->
        when (metric) {
            NavMetric.CURRENT_SPEED ->
                if (nav.speedKnownNow) "${Fmt.speed(nav.speedMps)} ${Fmt.speedUnit}" else null
            NavMetric.NEXT_SPEED_LIMIT -> nav.speedLimitKmh?.let {
                "${NavText.pick("limit", "limit")} ${Fmt.speed(it)}"
            }
            NavMetric.ELEVATION_GAIN -> elevation?.ascentMeters?.takeIf { it > 0.5 }?.let {
                "+${Fmt.distance(it)}"
            }
            else -> null
        }
    }
}

@Composable
private fun NavMetricBadges(values: List<String>) {
    val dark = LocalDark.current
    Row(
        Modifier.fillMaxWidth().height(36.dp)
            .padding(horizontal = NavHudLayout.TripPanelLayout.ROW_HORIZONTAL_PADDING_DP.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        values.forEach { value ->
            Row(
                Modifier.weight(1f).heightIn(min = 28.dp).clip(CircleShape)
                    .background(Vela.chip(dark)).padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Text(value, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = primaryText,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * Stage D's editable itinerary. Reorder/remove only the draft; the accepted route, voice and
 * destination stay live until Apply succeeds. Cancel discards every draft change.
 */
@Composable
private fun ItineraryCard(
    nav: Navigator,
    modifier: Modifier = Modifier,
    onLocate: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onRemove: (Int) -> Unit,
    onDwell: (Int, Int) -> Unit,
    onOptimize: () -> Unit,
    onApplyOrder: () -> Unit,
    onCancelOrder: () -> Unit,
    onApply: () -> Unit,
    onCancel: () -> Unit,
    onReplaceDestination: () -> Unit = {},
    onRemoveDestination: () -> Unit = {},
    onPromoteDestination: (Int) -> Unit = {},
    onLockFinal: (Boolean) -> Unit = {},
    onAddStop: () -> Unit = {},
    onRebase: () -> Unit = {},
) {
    val dark = LocalDark.current
    val draft = nav.itinerary ?: return
    val rows = draft.rows
    val timing = draft.timing(
        from = nav.progress?.snapped ?: nav.lastFix?.coord,
        nowMillis = nowMillis(),
        totalSeconds = nav.progress?.remainingSeconds ?: nav.route.durationSeconds,
    )
    val dwellTotal = timing.stops.sumOf { it.dwellMinutes }
    Column(
        modifier.padding(horizontal = 12.dp).padding(bottom = 4.dp).fillMaxWidth()
            .glass(RoundedCornerShape(28.dp)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Vela.tonal(dark)),
                contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.AltRoute, null, tint = Aurora.accent(dark), modifier = Modifier.size(22.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text("Trip itinerary", fontSize = 21.sp, fontWeight = FontWeight.ExtraBold,
                    color = primaryText, maxLines = 1)
                Text("Next stops and the final destination. Tap a row to locate it.",
                    fontSize = 12.sp, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        // Only the middle scrolls: with 4–8 stops plus dwell controls the header and the
        // Cancel / Apply changes row must stay on screen on compact phones.
        Column(
            Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            rows.forEachIndexed { index, entry ->
                val stopIndex = entry.stopNumber?.minus(1)
                val stopTiming = stopIndex?.let { timing.stops.getOrNull(it) }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                            .background(if (entry.next) Vela.tonal(dark) else Color.Transparent)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (entry.stopNumber != null) {
                            Box(Modifier.size(26.dp).clip(CircleShape).background(Aurora.accent(dark)),
                                contentAlignment = Alignment.Center) {
                                Text("${entry.stopNumber}", fontSize = 13.sp, fontWeight = FontWeight.ExtraBold,
                                    color = Vela.onAccent(dark))
                            }
                        } else {
                            Box(Modifier.size(26.dp).clip(CircleShape).background(Vela.tonal(dark)),
                                contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.Flag, null, tint = Aurora.accent(dark), modifier = Modifier.size(15.dp))
                            }
                        }
                        Column(Modifier.weight(1f).tap { onLocate(index) }, verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(entry.place.name, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                                color = primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                when {
                                    entry.next && !entry.isDestination -> "Next stop"
                                    entry.isDestination -> "Final destination · retained"
                                    else -> "Stop ${entry.stopNumber}"
                                },
                                fontSize = 11.sp, color = secondaryText, maxLines = 1,
                            )
                            if (stopTiming != null) {
                                Text(
                                    "${NavText.arrivalTime(Fmt.time(stopTiming.arrivalAtMillis))} · " +
                                        "${NavText.minutes(stopTiming.dwellMinutes)} · " +
                                        NavText.departureTime(Fmt.time(stopTiming.departureAtMillis)),
                                    fontSize = 10.sp, color = secondaryText, maxLines = 2,
                                )
                            }
                        }
                        if (entry.isDestination && !nav.itineraryApplying) {
                            Box(Modifier.size(44.dp).clip(CircleShape).tap(onReplaceDestination)
                                .semantics { contentDescription = NavText.pick("Nahradit cíl", "Replace destination") },
                                contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.Search, null, tint = primaryText, modifier = Modifier.size(20.dp))
                            }
                            Box(Modifier.size(44.dp).clip(CircleShape).tap(onRemoveDestination)
                                .semantics { contentDescription = NavText.pick("Odebrat cíl", "Remove destination") },
                                contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.Close, null, tint = Vela.muted(dark), modifier = Modifier.size(18.dp))
                            }
                        }
                        if (stopIndex != null && !nav.itineraryApplying) {
                            Box(Modifier.size(44.dp).clip(CircleShape).tap { onPromoteDestination(stopIndex) }
                                .semantics { contentDescription = NavText.pick("Nastavit jako cíl", "Make final destination") },
                                contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.Flag, null, tint = Aurora.accent(dark), modifier = Modifier.size(18.dp))
                            }
                            Box(Modifier.size(44.dp).clip(CircleShape).tap {
                                if (stopIndex > 0) onMove(stopIndex, stopIndex - 1)
                            }, contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.KeyboardArrowUp, NavText.moveStopUp,
                                    tint = if (stopIndex > 0) primaryText else secondaryText.copy(alpha = 0.75f),
                                    modifier = Modifier.size(20.dp))
                            }
                            Box(Modifier.size(44.dp).clip(CircleShape).tap {
                                if (stopIndex < draft.stops.lastIndex) onMove(stopIndex, stopIndex + 1)
                            }, contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.KeyboardArrowDown, NavText.moveStopDown,
                                    tint = if (stopIndex < draft.stops.lastIndex) primaryText else secondaryText.copy(alpha = 0.75f),
                                    modifier = Modifier.size(20.dp))
                            }
                            Box(Modifier.size(44.dp).clip(CircleShape).tap { onRemove(stopIndex) },
                                contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.Close, NavText.removeStop, tint = Vela.muted(dark), modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                    if (stopIndex != null && !nav.itineraryApplying) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 34.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            DwellButton(draft.dwell(stopIndex)) { onDwell(stopIndex, it) }
                        }
                    }
                }
            }
        }
        if (!nav.itineraryApplying) {
            PillButton(NavText.addStopAction, Icons.Filled.AddLocationAlt, onClick = onAddStop)
        }
        if (timing.stops.isNotEmpty()) {
            Text(
                NavText.estimatedArrival(Fmt.time(timing.destinationArrivalAtMillis)) +
                    if (dwellTotal > 0) " · ${NavText.dwell} ${NavText.minutes(dwellTotal)}" else "",
                fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = secondaryText, maxLines = 2,
            )
        }
        // Stage F: the final destination is either locked or part of the optimization.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(
                NavText.pick("Uzamknout cíl", "Lock final destination"),
                Icons.Filled.Lock, filled = draft.lockFinalDestination,
            ) { onLockFinal(true) }
            PillButton(
                NavText.pick("Zahrnout cíl do optimalizace", "Include final destination"),
                Icons.Filled.LockOpen, filled = !draft.lockFinalDestination,
            ) { onLockFinal(false) }
        }
        val optimization = draft.optimization
        if (optimization != null) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Vela.tonal(dark))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(NavText.currentOrder, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = primaryText)
                Text(
                    draft.stops.joinToString(" → ") { it.name },
                    fontSize = 12.sp, color = secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Text(NavText.suggestedOrder, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = primaryText)
                Text(
                    optimization.proposed.joinToString(" → ") { it.name },
                    fontSize = 12.sp, color = secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (optimization.missingCostData) {
                    Text(
                        NavText.pick(
                            "Chybí údaje o jízdních časech — pořadí se nezměnilo. Ruční úpravy zůstávají.",
                            "Travel-time data is unavailable — order unchanged. Manual editing still works.",
                        ),
                        fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Vela.warnText(dark), maxLines = 3,
                    )
                } else {
                    Text(
                        if (optimization.travelTimeBased) {
                            if (optimization.exact) NavText.pick("Přesně optimální", "Exact optimal")
                            else NavText.pick("Časová heuristika", "Time-based heuristic")
                        } else {
                            NavText.alreadyOptimal
                        },
                        fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Aurora.accent(dark), maxLines = 1,
                    )
                    if (optimization.destinationChanged) {
                        Text(
                            NavText.pick("Nový cíl: ", "New final destination: ") +
                                (optimization.proposedDestination?.name.orEmpty()),
                            fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = primaryText,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        if (optimization.improved) {
                            optimization.savedSeconds?.let { secs ->
                                NavText.pick("Úspora asi ", "Saves about ") + Fmt.shortDuration(secs)
                            } ?: NavText.savingsMeters(optimization.savedMeters, Fmt.distance(optimization.savedMeters))
                        } else {
                            NavText.alreadyOptimal
                        },
                        fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = primaryText, maxLines = 2,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PillButton(NavText.cancel, Icons.Filled.Close, onClick = onCancelOrder)
                    if (optimization.improved) {
                        PillButton(NavText.applyOrder, Icons.Filled.Check, filled = true, onClick = onApplyOrder)
                    }
                }
            }
        } else if (draft.stops.size > 1 && !nav.itineraryApplying) {
            PillButton(NavText.optimizeOrder, Icons.Filled.SwapVert, onClick = onOptimize)
        }
        if (nav.itineraryApplying) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                CircularProgressIndicator(Modifier.size(17.dp), strokeWidth = 2.dp, color = Aurora.accent(dark))
                Text("Updating the route. Guidance stays live until it succeeds.",
                    fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = secondaryText)
            }
        }
        when (nav.itineraryError) {
            StopAddError.ROUTE_CHANGED -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(NavText.routeChanged, fontSize = 12.sp, color = Color(0xFFB45309), maxLines = 2, modifier = Modifier.weight(1f))
                    PillButton(NavText.pick("Přizpůsobit aktuální cestě", "Rebase"), Icons.Filled.Refresh, onClick = onRebase)
                }
            }
            StopAddError.LAST_TARGET_BLOCKED -> Text(
                NavText.pick(
                    "Žádný cíl nezbývá — vyberte náhradu, nebo cestu zrušte.",
                    "No target would remain — choose a replacement, or cancel the trip.",
                ),
                fontSize = 12.sp, color = Color(0xFFB45309), maxLines = 2,
            )
            StopAddError.ROUTING_FAILED -> Text(NavText.couldNotAddStop, fontSize = 12.sp, color = Color(0xFFB45309), maxLines = 2)
            StopAddError.POSITION_CHANGED -> Text(NavText.positionChanged, fontSize = 12.sp, color = Color(0xFFB45309), maxLines = 2)
            null -> {}
        }
        if (!nav.itineraryApplying && optimization == null) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton(NavText.cancel, Icons.Filled.Close, onClick = onCancel)
                if (draft.changed) {
                    PillButton("Apply changes", Icons.Filled.Check, filled = true, onClick = onApply)
                } else {
                    PillButton("Done", Icons.Filled.Check, filled = true, onClick = onCancel)
                }
            }
        }
    }
}

/** A 44dp dwell control; the actual choice sheet stays inside the itinerary card. */
@Composable
private fun DwellButton(minutes: Int, onPick: (Int) -> Unit) {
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

/** Asks before ending a trip, in place of the trip bar: two big buttons, easy to hit in a phone holder. */
@Composable
fun EndTripCard(destination: String, onKeep: () -> Unit, onEnd: () -> Unit) {
    val dark = LocalDark.current
    Column(Modifier.padding(horizontal = 12.dp).padding(bottom = 4.dp).fillMaxWidth().glass(RoundedCornerShape(28.dp)).padding(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(NavText.pick("Ukončit tento výlet?", "End this trip?"), fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = primaryText)
            Text("to $destination", fontSize = 16.sp, fontWeight = FontWeight.Medium, color = Vela.muted(dark), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.weight(1f).heightIn(min = 60.dp).clip(CircleShape).background(Vela.accent(dark)).tap(onKeep).padding(horizontal = 12.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
                Text(NavText.pick("Pokračovat", "Keep going"), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Vela.onAccent(dark), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Box(Modifier.weight(1f).heightIn(min = 60.dp).clip(CircleShape).background(Vela.closed).tap(onEnd).padding(horizontal = 12.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
                Text(NavText.endNavigation, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Aurora bottom ETA card while navigating (R03, R08, R09). */
@Composable
fun TripBar(nav: Navigator, onEnd: () -> Unit, onSteps: () -> Unit) {
    val dark = LocalDark.current
    val remaining = nav.progress?.remainingSeconds ?: nav.route.durationSeconds
    val meters = nav.progress?.remainingMeters ?: nav.route.distanceMeters
    val badgeLabel = when (nav.route.mode) {
        TravelMode.WALK -> "Walk"
        TravelMode.BIKE -> "Cycle"
        TravelMode.DRIVE -> "ETA"
    }
    val modeIc = when (nav.route.mode) {
        TravelMode.WALK -> Icons.AutoMirrored.Filled.DirectionsWalk
        TravelMode.BIKE -> Icons.AutoMirrored.Filled.DirectionsBike
        TravelMode.DRIVE -> Icons.Filled.DirectionsCar
    }
    val shape = RoundedCornerShape(26.dp)
    Row(
        Modifier
            .padding(horizontal = 12.dp)
            .padding(bottom = 4.dp)
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .shadow(if (dark) 12.dp else 8.dp, shape)
            .auroraPanel(shape)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(if (dark) Color(0xFF1A3A63) else Color(0xFFE7F0FF))
                .tap(onEnd),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Close, "End trip", tint = if (dark) hex(0xFCA5A5) else Vela.closed, modifier = Modifier.size(22.dp))
        }
        val arrive = arrivalParts(remaining)
        val spoken = "Arrive at ${Fmt.arrival(remaining)}, ${Fmt.duration(remaining)}, ${Fmt.distance(meters)} to go"
        if (nav.arrived) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Text("Arrived", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = Aurora.mint(dark))
            }
        } else {
            Row(
                Modifier.weight(1f).clearAndSetSemantics { contentDescription = spoken },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(Fmt.duration(remaining), fontSize = 21.sp, fontWeight = FontWeight.ExtraBold, color = delayColor(nav.route, dark), maxLines = 1)
                        Row(
                            Modifier
                                .clip(CircleShape)
                                .background(Aurora.mint(dark).copy(alpha = if (dark) 0.22f else 0.14f))
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(modeIc, null, tint = Aurora.mint(dark), modifier = Modifier.size(12.dp))
                            Text(badgeLabel, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Aurora.mint(dark), maxLines = 1)
                        }
                    }
                    Text(Fmt.distance(meters), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = secondaryText, maxLines = 1)
                }
                Box(Modifier.width(1.dp).height(34.dp).background(Aurora.border(dark)))
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Arrive", fontSize = 12.sp, color = secondaryText, maxLines = 1)
                    Text(arrive.first + arrive.second, fontSize = 19.sp, fontWeight = FontWeight.ExtraBold, color = primaryText, maxLines = 1)
                }
            }
        }
        Box(
            Modifier
                .size(46.dp)
                .clip(CircleShape)
                .background(Aurora.card(dark))
                .border(1.dp, Aurora.border(dark), CircleShape)
                .tap(onSteps),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.AutoMirrored.Filled.List, "Trip and steps", tint = primaryText, modifier = Modifier.size(22.dp))
        }
    }
}

/** "9:18" and " pm" (nothing on a 24 hour clock), so the time stays big and the pm small. */
internal fun arrivalParts(s: Double): Pair<String, String> {
    val full = Fmt.arrival(s)
    val syms = LocalFormat.amPm
    for (sym in syms) if (sym.isNotEmpty() && full.contains(sym)) {
        return full.replace(sym, "").trim { it.isWhitespace() || it == '\u202F' || it == '\u00A0' } to " " + sym.lowercase()
    }
    return full to ""
}

/** "8" min, or "1:20" hr once it's an hour or more. */
internal fun timeParts(s: Double): Pair<String, String> {
    val mins = maxOf(1, kotlin.math.round(s / 60).toLong().toInt())
    return if (mins < 60) "$mins" to "min" else fmt("%d:%02d", mins / 60, mins % 60) to "hr"
}

/** "2.1" and "mi" from "2.1 mi". */
internal fun distanceParts(m: Double): Pair<String, String> {
    val s = Fmt.distance(m)
    val i = s.lastIndexOf(' ')
    return if (i < 0) s to "" else s.substring(0, i) to s.substring(i + 1)
}

/**
 * D9 near-arrival offers (drive mode, remaining < 1.5 km): the mapped main entrance for a
 * big place, the nearest usable car park, and the final-walk transition. Listing an offer
 * changes nothing; the confirmed choice reroutes transactionally in the navigator and
 * any failure keeps the accepted route and destination untouched.
 */
@Composable
private fun ArrivalOfferRow(model: AppModel, nav: Navigator) {
    val dark = LocalDark.current
    val destination = nav.destination
    if (!ArrivalOffers.nearArrival(nav.progress?.remainingMeters, arrived = false)) return
    var offers by remember(destination.id) { mutableStateOf(emptyList<ArrivalOffer>()) }
    var fetched by remember(destination.id) { mutableStateOf(false) }
    var pending by remember(destination.id) { mutableStateOf<ArrivalOffer?>(null) }
    var confirmed by remember(destination.id) { mutableStateOf(false) }
    // Keep the pending confirmation visible while routing runs (spinner + Cancel below);
    // clear it only when the change settles true -> false (destination.id changes also
    // reset everything via the remember keys above).
    LaunchedEffect(nav.destChanging) {
        if (!nav.destChanging && confirmed) {
            confirmed = false
            pending = null
        }
    }
    LaunchedEffect(destination.id) {
        val parks = withContext(Dispatchers.IO) { ArrivalHelp.parking(destination.location) }.orEmpty()
        val door = if (ArrivalHelp.isBigPlace(destination.category)) {
            withContext(Dispatchers.IO) { ArrivalHelp.mainEntrance(destination.location) }
        } else null
        offers = ArrivalOffers.offers(
            entrance = door,
            parking = parks,
            destination = destination.location,
            walkMeters = nav.progress?.remainingMeters,
            includeFinalWalk = true,
        )
        fetched = true
    }
    if (!fetched) return
    val pendingOffer = pending
    Column(
        Modifier.fillMaxWidth().glass(RoundedCornerShape(20.dp)).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (pendingOffer == null) {
            if (offers.isEmpty()) return@Column
            offers.forEach { offer ->
                val (icon, label) = when (offer.kind) {
                    ArrivalOfferKind.ENTRANCE -> Icons.Filled.DoorFront to NavText.arrivalEntrance
                    ArrivalOfferKind.PARKING -> Icons.Filled.LocalParking to
                        (offer.label ?: NavText.arrivalParking)
                    ArrivalOfferKind.FINAL_WALK -> Icons.AutoMirrored.Filled.DirectionsWalk to
                        (NavText.finalWalk + (offer.walkMeters?.let { " · ${Fmt.distance(it)}" } ?: ""))
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 44.dp)
                        .semantics { contentDescription = label }
                        .tap { pending = offer },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(icon, null, tint = Vela.routeBlue, modifier = Modifier.size(20.dp))
                    Text(label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = primaryText,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = secondaryText, modifier = Modifier.size(18.dp))
                }
            }
        } else {
            val label = when (pendingOffer.kind) {
                ArrivalOfferKind.ENTRANCE -> NavText.arrivalEntrance
                ArrivalOfferKind.PARKING -> pendingOffer.label ?: NavText.arrivalParking
                ArrivalOfferKind.FINAL_WALK -> NavText.finalWalk
            }
            Text(
                NavText.arrivalConfirm(pendingOffer.kind, label),
                fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = primaryText, maxLines = 2,
            )
            if (nav.destChanging) {
                Row(
                    Modifier.heightIn(min = 44.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(NavText.pick("Hledám trasu…", "Finding the route…"), fontSize = 14.sp, color = secondaryText, modifier = Modifier.weight(1f))
                    Box(
                        Modifier.heightIn(min = 44.dp).clip(CircleShape).background(Vela.chip(dark))
                            .tap { confirmed = false; pending = null; nav.cancelDestinationChange() }
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(NavText.cancel, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1)
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        Modifier.heightIn(min = 44.dp).clip(CircleShape).background(Vela.accent(dark))
                            // Keep `pending` set while routing runs: the spinner branch
                            // above stays visible (no double-tap, no dead code) until the
                            // destChanging true->false effect clears it.
                            .tap { confirmed = true; model.confirmArrivalOffer(pendingOffer) }
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(NavText.confirmAction, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                            color = Vela.onAccent(dark), maxLines = 1)
                    }
                    Box(
                        Modifier.heightIn(min = 44.dp).clip(CircleShape).background(Vela.chip(dark))
                            .tap { pending = null; nav.cancelDestinationChange() }
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(NavText.cancel, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1)
                    }
                }
            }
        }
        nav.destinationError?.let { error ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 44.dp)
                    .tap { nav.clearDestinationError() },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Filled.Warning, null, tint = Color(0xFFB45309), modifier = Modifier.size(18.dp))
                Text(error, fontSize = 13.sp, color = primaryText, maxLines = 2, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
fun ArrivedCard(name: String, onPark: (() -> Unit)?, note: String?, done: () -> Unit) {
    var parked by remember { mutableStateOf(false) }
    val dark = LocalDark.current
    Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(28.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(Icons.Filled.SportsScore, null, tint = Vela.accentText(dark), modifier = Modifier.size(38.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("You've arrived", fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, color = primaryText, maxLines = 1)
                Text(name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = primaryText, maxLines = 3)
                if (note != null) Text(note, fontSize = KType.subheadline, color = Vela.muted(dark), maxLines = 2)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.End)) {
            if (onPark != null && !parked) {
                Box(Modifier.size(56.dp).clip(CircleShape).background(Vela.chip(dark)).tap { onPark(); parked = true }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.LocalParking, "Save parking", tint = primaryText, modifier = Modifier.size(26.dp))
                }
            }
            Box(Modifier.height(56.dp).clip(CircleShape).background(Vela.accent(dark)).tap(done).padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
                Text("Done", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Vela.onAccent(dark))
            }
        }
    }
}

/**
 * The camera warning, the one loud thing on the driving screen: a bright orange pill with the
 * camera, the distance and the limit it checks. It pulses as it appears, and turns red while you're over.
 */
@Composable
fun CameraCard(alert: CameraAlert, speedKmh: Double, roadLimitKmh: Double? = null) {
    val over = alert.limitKmh?.let { speedKmh > it + 3 } ?: false
    val fill = if (over) Vela.closed else if (alert.kind == RoadCamera.Kind.SPEED) Vela.camera else hex(0x8E44AD)
    // Dark words on the orange, the way a road sign does it; white on the red and the purple.
    val ink = if (!over && alert.kind == RoadCamera.Kind.SPEED) hex(0x1F1300) else Color.White
    // The limit by the speed badge already says it: only shown here when the camera checks a different one.
    val sign = alert.limitKmh?.takeIf { l -> roadLimitKmh?.let { abs(it - l) > 1 } ?: true }
    var pulse by remember { mutableStateOf(false) }
    LaunchedEffect(alert.startMeters) {
        // Two quick pulses when it first shows, so it catches the eye.
        repeat(2) { pulse = true; delay(300); pulse = false; delay(300) }
    }
    val scale by animateFloatAsState(if (pulse) 1.04f else 1f, tween(250), label = "pulse")
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
        Row(Modifier.scale(scale).heightIn(min = 62.dp).clip(CircleShape).background(fill)
            .border(3.dp, Color.White.copy(alpha = if (pulse) 0.9f else 0f), CircleShape).padding(start = 10.dp, end = if (sign == null) 18.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CameraBadge(alert.kind, 40.dp)
            Column {
                Text(Fmt.distance(alert.meters), fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, color = ink, maxLines = 1, lineHeight = 30.sp)
                Text(if (over) "Slow down" else if (alert.kind == RoadCamera.Kind.SPEED) "Speed camera" else "Plate camera",
                    fontSize = 14.sp, fontWeight = FontWeight.Bold, color = ink, maxLines = 1, lineHeight = 16.sp)
            }
            if (sign != null) SpeedLimitSign(sign, 46.dp, textScale = SpeedHudLayout.textScale(LocalDensity.current.fontScale))
        }
    }
}

@Composable
private fun ProgressStrip(left: Float, height: Dp) {
    Box(Modifier.fillMaxWidth().height(height).clip(CircleShape).background(Color.White.copy(alpha = 0.3f))) {
        Box(Modifier.fillMaxWidth(left).fillMaxHeight().clip(CircleShape).background(Color.White))
    }
}

/** Localized freshness phrase only ("3 min ago" / "před 3 min"); callers prefix the source. */
val WazeAlert.reportedText: String
    get() = RoadIncidentFilter.freshnessPhrase(
        reportedAtMillis, nowMillis(), AppLanguageChoice.language == AppLanguage.CS,
    )

/** A traffic jam ahead, kept small and calm just under the turn banner: "Standstill traffic in 140 yd". */
@Composable
fun TrafficLine(ahead: WazeAhead, modifier: Modifier = Modifier) {
    val dark = LocalDark.current
    val ink = if (dark) hex(0xFF8A80) else Vela.closed
    Row(modifier.heightIn(min = 44.dp).glass(CircleShape).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        WazeBadge(ahead.alert.kind, 20.dp)
        Text("${ahead.alert.title} in ${Fmt.distance(ahead.meters)}", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = ink,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A Waze report on the road ahead, as loud as the camera card, in the report's own color. */
@Composable
fun WazeCard(ahead: WazeAhead) {
    val a = ahead.alert
    // A report first seen right on top of you has no distance to count down from: show the bar empty.
    val left = if (ahead.startMeters > 0) (ahead.meters / ahead.startMeters).coerceIn(0.0, 1.0).toFloat() else 0f
    val detail = listOfNotNull("Waze", a.reportedText, if (a.thumbsUp > 0) "${a.thumbsUp} 👍" else null, a.street).joinToString(" · ")
    val fill = hex(MapIcons.wazeColor(a.kind))
    val shape = RoundedCornerShape(26.dp)
    Column(Modifier.fillMaxWidth().shadow(3.dp, shape).clip(shape).background(fill).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            WazeBadge(a.kind, 58.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(Fmt.distance(ahead.meters), fontSize = 38.sp, fontWeight = FontWeight.ExtraBold, color = Color.White, maxLines = 1, lineHeight = 40.sp)
                Text(a.title, fontSize = 21.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(detail, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Color.White.copy(alpha = 0.9f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text("Waze", fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, color = Color.White.copy(alpha = 0.8f))
        }
        ProgressStrip(left, 8.dp)
    }
}

/** A Waze report tapped on the map: what, where, how fresh, how many drivers agree. Goes by itself after a while. */
@Composable
fun WazeInfoToast(model: AppModel, info: WazeAlert, aboveTripBar: Boolean = false) {
    LaunchedEffect(info.id) {
        if (DemoScript.active) return@LaunchedEffect
        delay(9_000)
        if (model.wazeInfo?.id == info.id) model.wazeInfo = null
    }
    if (aboveTripBar) {
        // During guidance: low on the screen, above the real animated trip sheet, so the next
        // instruction stays visible and a panel drag never covers the alert.
        val density = LocalDensity.current
        DisposableEffect(Unit) { onDispose { model.wazeInfoCardHeightDp = 0f } }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Box(
                Modifier
                    .padding(bottom = (model.navPanelHeightDp + 12f).dp)
                    .onSizeChanged { model.wazeInfoCardHeightDp = with(density) { it.height.toDp().value } },
            ) { WazeInfoCard(info) { model.wazeInfo = null } }
        }
    } else {
        Box(Modifier.fillMaxWidth().statusBarsPadding().padding(top = 64.dp)) { WazeInfoCard(info) { model.wazeInfo = null } }
    }
}

@Composable
fun WazeInfoCard(alert: WazeAlert, close: () -> Unit) {
    Row(Modifier.padding(horizontal = 12.dp).fillMaxWidth().glass(RoundedCornerShape(18.dp)).padding(14.dp), verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        WazeBadge(alert.kind, 40.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(alert.title, fontSize = KType.headline, fontWeight = FontWeight.SemiBold, color = primaryText)
            Text(listOfNotNull("Waze", alert.street, alert.reportedText).joinToString(" · "), fontSize = KType.subheadline, color = secondaryText)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (alert.thumbsUp > 0) Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.ThumbUp, null, tint = secondaryText, modifier = Modifier.size(12.dp))
                    Text("${alert.thumbsUp} confirmed", fontSize = KType.caption, color = secondaryText)
                }
                // Waze's 0-10 trust in the report, as five dots.
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    repeat(5) { i ->
                        Box(Modifier.size(6.dp).clip(CircleShape).background(if (i < (alert.reliability + 1) / 2) hex(MapIcons.wazeColor(alert.kind)) else secondaryText.copy(alpha = 0.25f)))
                    }
                }
                Text("via Waze", fontSize = KType.caption, color = secondaryText)
            }
        }
        Box(Modifier.size(44.dp).clip(CircleShape).tap(close)
            .semantics { contentDescription = "Close" }, contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Close, null, tint = secondaryText, modifier = Modifier.size(18.dp))
        }
    }
}

/**
 * Before starting a drive: what Waze drivers have reported along this route right now, like
 * "2 police · 1 crash". Quiet when Waze is off or didn't answer.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RouteWazeSummary(route: Route, onShow: ((WazeAlert) -> Unit)? = null, onFound: ((List<WazeAlert>) -> Unit)? = null) {
    val s = AppSettings
    val dark = LocalDark.current
    var found by remember(route.id) { mutableStateOf<List<Pair<WazeAlert, Double>>?>(null) }
    var demo by remember(route.id) { mutableStateOf<List<Pair<WazeAlert.Kind, Int>>?>(null) }
    var picked by remember(route.id) { mutableStateOf<WazeAlert.Kind?>(null) }
    LaunchedEffect(route.id) {
        // For the build's screenshots, since Waze turns away the build's computers.
        if (DemoScript.step == "wazeroute") { demo = listOf(WazeAlert.Kind.POLICE to 2, WazeAlert.Kind.ACCIDENT to 1, WazeAlert.Kind.HAZARD to 3); return@LaunchedEffect }
        found = null
        onFound?.invoke(emptyList())
        if (!s.wazeOn || route.mode != TravelMode.DRIVE) return@LaunchedEffect
        // Closures from the live map, and drivers' reports (crashes, police, hazards) from Waze's
        // app servers for the first 40 km, the same as once you're driving.
        val line = route.polyline
        val (fromMap, live) = withContext(Dispatchers.IO) {
            val closures = async { runCatching { Waze.alongRoute(line) }.getOrNull() }
            val l = runCatching { WazeLive.shared.alongRoute(line, line.first()) }.getOrNull()
            closures.await() to l
        }
        if (fromMap == null && live == null) return@LaunchedEffect
        val merged = LinkedHashMap<String, WazeAlert>()
        for (a in (fromMap ?: emptyList()) + (live ?: emptyList())) merged[a.id] = a
        val on = Waze.project(merged.values.toList(), line).filter { s.shows(it.alert) && it.alert.kind != WazeAlert.Kind.JAM }
        found = on.map { it.alert to it.along }
        onFound?.invoke(on.map { it.alert })
    }
    val c = demo ?: found?.let { list ->
        val grouped = list.groupBy { it.first.kind }
        WazeAlert.Kind.entries.mapNotNull { k -> grouped[k]?.let { k to it.size } }
    } ?: return
    if (c.isEmpty()) {
        // D1 review: Vela.open on dark navy failed contrast; brighten the same green family
        // on dark sheets to comfortably exceed 4.5:1 while keeping the hue.
        val clearGreen = if (dark) Color(0xFF4ADE80) else Vela.open
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.VerifiedUser, null, tint = clearGreen, modifier = Modifier.size(18.dp))
            Text("No crashes, roadworks or closures reported on this route", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = clearGreen)
        }
    } else {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            c.forEach { (k, n) ->
                Row(Modifier.heightIn(min = 44.dp).clip(CircleShape).background(hex(MapIcons.wazeColor(k)).copy(alpha = 0.18f)).tap { picked = k }
                    .padding(start = 6.dp, end = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    WazeBadge(k, 24.dp)
                    Text("$n ${wazeLabel(k, n)}", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = primaryText)
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = secondaryText, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
    val kind = picked ?: return
    // Where each one is along the way; tap one to see it on the map.
    ModalBottomSheet(onDismissRequest = { picked = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Vela.sheet(dark), dragHandle = { AuroraSheetGrabber() }) {
        Column(Modifier.padding(20.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(wazeLabel(kind, 2).replaceFirstChar { it.uppercase() } + " on this route", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold,
                    color = primaryText, modifier = Modifier.weight(1f))
                CircleIconButton(
                    Icons.Filled.Close,
                    Modifier.semantics { contentDescription = NavText.close },
                ) { picked = null }
            }
            LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items((found ?: emptyList()).filter { it.first.kind == kind }, key = { it.first.id }) { (a, along) ->
                    Row(Modifier.fillMaxWidth().tap { picked = null; onShow?.invoke(a) }, verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        WazeBadge(a.kind, 34.dp)
                        Column(Modifier.weight(1f)) {
                            Text("${Fmt.distance(along)} along the way", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = primaryText)
                            Text(listOfNotNull("Waze", a.street, a.reportedText).joinToString(" · "), fontSize = 15.sp, color = secondaryText)
                        }
                        Icon(Icons.Filled.Map, null, tint = secondaryText, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

fun wazeLabel(k: WazeAlert.Kind, n: Int) = when (k) {
    WazeAlert.Kind.POLICE -> "police"
    WazeAlert.Kind.ACCIDENT -> if (n == 1) "crash" else "crashes"
    WazeAlert.Kind.HAZARD -> if (n == 1) "hazard" else "hazards"
    WazeAlert.Kind.WEATHER -> "weather"
    WazeAlert.Kind.ROADWORKS -> "roadworks"
    WazeAlert.Kind.CLOSURE -> if (n == 1) "closure" else "closures"
    WazeAlert.Kind.JAM -> if (n == 1) "jam" else "jams"
}

private val aircraftBlue = hex(0x1E88E5)

/** The warnings that can take the big card while driving. */
enum class NavAlert { CAMERA, WAZE, AVERAGE, AIRCRAFT }

/** "Also ahead": the warnings waiting their turn, small, in one pill. Tap to peek at the next one. */
@Composable
fun AlsoAheadPill(nav: Navigator, alerts: List<NavAlert>, onTap: () -> Unit) {
    Row(Modifier.heightIn(min = 44.dp).glass(CircleShape).tap(onTap).padding(horizontal = 14.dp)
        .semantics { contentDescription = "Also ahead. Tap to show the next warning" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        // Two at most, with "+1 more" for any more. On a small phone the words "Also ahead" go first,
        // then the second warning, so the pill never runs off the screen.
        val width = with(androidx.compose.ui.platform.LocalDensity.current) { androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width.toDp().value.toInt() }
        // With more waiting than fit, one warning plus "+N more", so the words never get clipped.
        val shown = if (width < 360 || (alerts.size > 2 && width < 440) || (alerts.size == 2 && width < 400)) 1 else 2
        if (width >= 400) Text("Also ahead", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = secondaryText)
        for (a in alerts.take(shown)) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val label = when (a) {
                NavAlert.CAMERA -> nav.cameraAhead?.let { CameraBadge(it.kind, 24.dp); Fmt.distance(it.meters) }
                NavAlert.WAZE -> nav.wazeAhead?.let { WazeBadge(it.alert.kind, 24.dp); Fmt.distance(it.meters) }
                NavAlert.AVERAGE -> nav.averageCheck?.let {
                    Icon(Icons.Filled.Speed, null, tint = primaryText, modifier = Modifier.size(20.dp)); "Avg ${Fmt.speed(it.averageKmh)} ${Fmt.speedUnit}"
                }
                NavAlert.AIRCRAFT -> nav.aircraftNear?.let {
                    Icon(if (it.aircraft.helicopter) Icons.Filled.Toys else Icons.Filled.Flight, null, tint = primaryText, modifier = Modifier.size(20.dp))
                    Fmt.distance(it.meters)
                }
            }
            if (label != null) Text(label, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1)
        }
        if (alerts.size > shown) Text("+${alerts.size - shown}" + (if (width >= 360) " more" else ""), fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, color = primaryText, maxLines = 1)
    }
}

/** The aircraft card made small, for when the screen is already full of warnings. */
@Composable
fun AircraftChip(aircraft: PoliceAircraft, meters: Double) {
    Row(Modifier.height(40.dp).shadow(3.dp, CircleShape).clip(CircleShape).background(aircraftBlue).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(if (aircraft.helicopter) Icons.Filled.Toys else Icons.Filled.Flight, null, tint = Color.White, modifier = Modifier.size(20.dp))
        Text("${aircraft.title} · ${Fmt.distance(meters)}", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
    }
}

/** A police plane or helicopter nearby: what, how far, how high. */
@Composable
fun AircraftCard(aircraft: PoliceAircraft, meters: Double) {
    val dark = LocalDark.current
    val detail = listOfNotNull(aircraft.altitudeFeet?.let { if (!Fmt.metric) "${it.toInt()} ft up" else "${(it * 0.3048).toInt()} m up" },
        aircraft.callsign ?: aircraft.registration).joinToString(" · ")
    Row(Modifier.fillMaxWidth().shadow(4.dp, RoundedCornerShape(18.dp)).clip(RoundedCornerShape(18.dp)).background(Vela.sheet(dark)).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(aircraftBlue), contentAlignment = Alignment.Center) {
            Icon(if (aircraft.helicopter) Icons.Filled.Toys else Icons.Filled.Flight, null, tint = Color.White, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(Fmt.distance(meters), fontSize = 22.sp, fontWeight = FontWeight.Bold, color = primaryText)
                Text(aircraft.title, fontSize = KType.headline, fontWeight = FontWeight.SemiBold, color = primaryText)
            }
            if (detail.isNotEmpty()) Text(detail, fontSize = KType.subheadline, color = secondaryText, maxLines = 1)
        }
    }
}

@Composable
fun WazeBadge(kind: WazeAlert.Kind, size: Dp = 28.dp) {
    val bmp = remember(kind) { MapIcons.waze(kind) }
    Image(bmp, null, Modifier.size(size))
}

@Composable
fun CameraBadge(kind: RoadCamera.Kind, size: Dp = 28.dp) {
    val bmp = remember(kind) { (if (kind == RoadCamera.Kind.SPEED) MapIcons.speedCamera() else MapIcons.plateCamera()) }
    Image(bmp, null, Modifier.size(size))
}

/** Inside an average speed check: your average so far against the limit, and how much is left. */
@Composable
fun AverageCheckCard(check: AverageCheck) {
    val dark = LocalDark.current
    val over = check.limitKmh?.let { check.averageKmh > it + 2 } ?: false
    val fg = if (over) Color.White else primaryText
    val sub = if (over) Color.White.copy(alpha = 0.9f) else secondaryText
    Row(Modifier.fillMaxWidth().shadow(4.dp, RoundedCornerShape(18.dp)).clip(RoundedCornerShape(18.dp)).background(if (over) Vela.closed else Vela.sheet(dark)).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Filled.Speed, null, tint = if (over) Color.White else hex(0xF9AB00), modifier = Modifier.size(30.dp))
        Column(Modifier.weight(1f)) {
            Text("Average speed check", fontSize = KType.subheadline, fontWeight = FontWeight.SemiBold, color = fg)
            Text("${Fmt.distance(max(check.metersLeft, 0.0))} left", fontSize = KType.caption, color = sub)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("${Fmt.speed(check.averageKmh)}", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = fg, lineHeight = 26.sp)
            Text("avg ${Fmt.speedUnit}", fontSize = 10.sp, fontWeight = FontWeight.Medium, color = sub, lineHeight = 11.sp)
        }
        check.limitKmh?.let { SpeedLimitSign(it, textScale = SpeedHudLayout.textScale(LocalDensity.current.fontScale)) }
    }
}

/** Find a stop ahead without leaving navigation: fuel, food, coffee… near the road still to drive. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AlongRouteSheet(model: AppModel, nav: Navigator, close: () -> Unit) {
    val s = AppSettings
    val scope = rememberCoroutineScope()
    var found by remember { mutableStateOf<List<Pair<Place, Double>>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<String?>(null) }
    /** D8: per-place detour estimates — routed seconds, or an honest straight-line hint. */
    var detour by remember { mutableStateOf<Map<String, DetourEstimate>>(emptyMap()) }
    // Stage I CP2: fuel mode shares AppModel fuel state/prices with search, detail and AI.
    var fuelMode by remember { mutableStateOf(false) }
    var fuelRows by remember { mutableStateOf<List<FuelPresentationRow>>(emptyList()) }
    val preview = remember { AlongRoutePreview() }
    var previewTick by remember { mutableIntStateOf(0) }
    var aiText by remember { mutableStateOf("") }
    var aiLimit by remember { mutableStateOf<Int?>(null) }
    // V2 A2: routed-within-limit first, unknown kept labeled, routed over-limit dropped.
    val displayedFound = remember(found, detour, aiLimit) {
        TripAssistantAlongRoute.withinLimit(
            TripAssistantAlongRoute.prepare(found, detour), aiLimit,
        )
    }
    // Stage I CP2: fuel rows follow the shared fuel sort (grade/mode from AppModel state).
    val fuelSortedIds = remember(fuelRows, model.fuelSortMode, AppSettings.fuelGrade) {
        if (fuelRows.isEmpty()) emptyList() else FuelPresentation.sortRows(
            fuelRows, model.fuelSortMode, AppSettings.fuelGrade,
            fuelRows.firstOrNull { it.quote != null }?.quote?.prices?.firstOrNull()?.currencyCode ?: "EUR",
            emptyList(), nowMillis(), model::fuelTtl,
        ).map { it.place.id }
    }
    val shownFound = if (fuelSortedIds.isEmpty()) displayedFound else displayedFound.sortedBy { view ->
        fuelSortedIds.indexOf(view.place.id).let { if (it < 0) Int.MAX_VALUE else it }
    }

    /** True once a candidate tap framed the map on the previewed place. */
    var framedCandidate by remember { mutableStateOf(false) }
    fun restoreFollowIfFramed() {
        if (framedCandidate) {
            framedCandidate = false
            model.recenterNav()
        }
    }
    // CP2 review: a map-bubble tap during navigation previews exactly that candidate here
    // (never the browse place sheet), framed on the route like a row tap.
    LaunchedEffect(model.selectedFuelLabelId) {
        val id = model.selectedFuelLabelId ?: return@LaunchedEffect
        if (!fuelMode || preview.place?.id == id) return@LaunchedEffect
        val view = shownFound.firstOrNull { it.place.id == id } ?: return@LaunchedEffect
        val p = view.place
        val routeLine = nav.route.polyline
        val routeCum = Geo.cumulative(routeLine)
        val hereNow = nav.progress?.alongMeters ?: 0.0
        val est = detour[p.id] ?: AlongRouteDetour.straightLineHint(
            Geo.project(p.location, routeLine, routeCum).offset,
        )
        if (preview.select(p, est, view.aheadMeters)) {
            previewTick++
            framedCandidate = true
            model.publishFuelRows(fuelRows, p.id)
            model.frame(listOf(p.location, Geo.point(routeLine, min(hereNow + view.aheadMeters, routeCum.last()), routeCum)))
        }
    }
    fun closeSheet() {
        // Closing without adding must not leave the map panned onto the old candidate.
        restoreFollowIfFramed()
        if (fuelMode) model.publishFuelRows(emptyList(), null)
        close()
    }

    // CP2 review: fuel bubbles belong to this sheet's lifetime — leaving by any path
    // (close, Back, add-stop) clears them instead of stranding white bubbles on the map.
    DisposableEffect(Unit) {
        onDispose { model.clearFuelLabels() }
    }
    val y = Fmt.yards
    val kinds = AlongRouteCategory.entries.map { category ->
        val icon = when (category) {
            AlongRouteCategory.FUEL -> Icons.Filled.LocalGasStation
            AlongRouteCategory.CHARGING -> Icons.Filled.EvStation
            AlongRouteCategory.FOOD -> Icons.Filled.Restaurant
            AlongRouteCategory.COFFEE -> Icons.Filled.LocalCafe
            AlongRouteCategory.GROCERIES -> Icons.Filled.ShoppingCart
            AlongRouteCategory.PARKING -> Icons.Filled.LocalParking
            AlongRouteCategory.TOILETS -> Icons.Filled.Wc
            AlongRouteCategory.REST_STOP -> Icons.Filled.Hotel
            AlongRouteCategory.PHARMACY -> Icons.Filled.LocalPharmacy
        }
        val query = when (category) {
            AlongRouteCategory.FUEL -> if (y) "petrol station" else "gas station"
            AlongRouteCategory.GROCERIES -> if (y) "supermarket" else "grocery store"
            AlongRouteCategory.TOILETS -> if (y) "public toilets" else "public restroom"
            else -> category.query
        }
        Triple(NavText.alongCategory(category), icon, query)
    }
    fun isFuelQuery(query: String): Boolean {
        val q = query.lowercase()
        return q.contains("gas station") || q.contains("petrol station") || q.contains("fuel station") ||
            q == AlongRouteCategory.FUEL.query
    }

    /** Stage I CP2: fetch verified fuel quotes along the remaining route and publish map labels. */
    suspend fun refreshFuelQuotes(list: List<Pair<Place, Double>>, detours: Map<String, DetourEstimate>) {
        val line = nav.route.polyline
        val cumAll = Geo.cumulative(line)
        val hereMeters = nav.progress?.alongMeters ?: 0.0
        val remaining = Geo.slice(line, hereMeters, cumAll.lastOrNull() ?: 0.0, cumAll)
        val res = model.fuelAlongRoute(remaining, list.map { it.first }, nav.routeGeneration)
        if (res.staleGeneration) return
        val rows = list.map { (p, ahead) ->
            FuelPresentationRow(
                place = p,
                quote = FuelStationMatcher.match(p, res.quotes)?.quote,
                aheadMeters = ahead,
                detour = detours[p.id],
            )
        }
        fuelRows = rows
        model.publishFuelRows(rows, preview.place?.id)
    }

    fun run(query: String, label: String) {
        picked = label
        fuelMode = isFuelQuery(query)
        if (!fuelMode) {
            fuelRows = emptyList()
            model.publishFuelRows(emptyList(), null)
        }
        searching = true
        found = emptyList()
        preview.cancel()
        previewTick++
        val line = nav.route.polyline
        val cum = Geo.cumulative(line)
        val here = nav.progress?.alongMeters ?: 0.0
        val total = cum.lastOrNull() ?: 0.0
        // The next stretch of road, up to 40 km: search around its middle, wide enough to cover it.
        val end = min(total, here + 40_000)
        val mid = Geo.point(line, (here + end) / 2, cum)
        val span = max(end - here, 3_000.0)
        scope.launch {
            val r = withContext(Dispatchers.IO) { PlaceSearch.search(query, mid, span, !s.noGoogle) }
            found = r.places.mapNotNull { p ->
                val at = Geo.project(p.location, line, cum)
                // Close to the road (a short detour) and still ahead of you.
                if (at.offset < 800 && at.along > here + 100) p to (at.along - here) else null
            }.sortedBy { it.second }.take(20)
            searching = false
            // "+3 min": to the place and back to the route a little further on, against staying on it.
            detour = emptyMap()
            val list = found
            if (list.isEmpty()) return@launch
            val me = Geo.point(line, here, cum)
            val offsets = list.associate { (p, _) -> p.id to Geo.project(p.location, line, cum).offset }
            // Routed detour time, mode-correct: the OSRM duration table is a car profile,
            // so driving uses it directly while walk/bike route their top candidates for
            // real. Anything routing cannot answer stays an honest straight-line hint.
            val routedEstimates: Map<String, DetourEstimate> = when (nav.route.mode) {
                TravelMode.DRIVE -> {
                    val rejoin = list.map { Geo.point(line, min(here + it.second + 1_500, total), cum) }
                    val extra = withContext(Dispatchers.IO) {
                        OSRM.detours(me, list.map { it.first.location }, rejoin)
                    }
                    if (extra == null) emptyMap() else list.zip(extra).mapNotNull { (f, e) ->
                        val secs = e ?: return@mapNotNull null
                        AlongRouteDetour.routed(secs, 2.0 * (offsets[f.first.id] ?: 0.0))?.let { f.first.id to it }
                    }.toMap()
                }
                else -> {
                    val mode = nav.route.mode
                    list.take(3).map { (p, ahead) ->
                        val rejoin = Geo.point(line, min(here + ahead + 1_500, total), cum)
                        // Same privacy/engine/options surface as every planning request —
                        // detour routing must never silently use another provider.
                        val direct = withContext(Dispatchers.IO) {
                            Directions.routes(
                                me, rejoin, mode, via = emptyList(),
                                useGoogle = !s.noGoogle,
                                router = s.routeProvider,
                                allowApple = appleMapsAvailable && s.mapEngine == MapEngineKind.APPLE,
                                options = model.routeOptions,
                            ).routes.firstOrNull()
                        }
                        val via = withContext(Dispatchers.IO) {
                            Directions.routes(
                                me, rejoin, mode, via = listOf(p.location),
                                useGoogle = !s.noGoogle,
                                router = s.routeProvider,
                                allowApple = appleMapsAvailable && s.mapEngine == MapEngineKind.APPLE,
                                options = model.routeOptions,
                            ).routes.firstOrNull()
                        }
                        p.id to AlongRouteDetour.fromDurations(
                            directSeconds = direct?.durationSeconds,
                            viaSeconds = via?.durationSeconds,
                            viaMeters = via?.let { v -> direct?.let { d -> v.distanceMeters - d.distanceMeters } },
                            straightOffsetMeters = offsets[p.id] ?: 0.0,
                        )
                    }.toMap()
                }
            }
            if (picked == label) {
                val estimates = list.associate { (p, _) ->
                    p.id to AlongRouteDetour.estimate(routedEstimates[p.id], offsets[p.id] ?: 0.0)
                }
                detour = estimates
                if (fuelMode) refreshFuelQuotes(list, estimates)
            }
        }
    }
    TripSheet(NavText.searchAlongRoute, NavText.close, ::closeSheet) {
        Column(Modifier.fillMaxSize()) {
            // V2 A2: natural-language along-route ask (category + routed detour limit).
            // Results still go through the existing search + preview-before-insert below.
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
                    .glass(RoundedCornerShape(20.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Filled.AutoAwesome, null, tint = primaryText, modifier = Modifier.size(20.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (aiText.isEmpty()) {
                        Text(
                            NavText.pick(
                                "Např. Káva po cestě do 5 minut zajížďky",
                                "e.g. Coffee on my route, under 5 extra minutes",
                            ),
                            fontSize = 14.sp, color = secondaryText, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = aiText,
                        onValueChange = { aiText = it },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 15.sp, color = primaryText),
                        cursorBrush = SolidColor(Vela.routeBlue),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                PillButton(NavText.pick("Hledat", "Search"), Icons.Filled.AutoAwesome, filled = true) {
                    val q = aiText.trim()
                    if (q.isNotEmpty()) {
                        model.askKiteAiAlongRoute(q) { category, limit ->
                            if (category != null) {
                                aiLimit = limit
                                val kindIndex = AlongRouteCategory.entries.indexOf(category)
                                val kind = kinds.getOrNull(kindIndex)
                                if (kind != null) run(kind.third, kind.first)
                            }
                        }
                    }
                }
            }
            model.kiteAi.notice?.let { note ->
                Text(
                    note, fontSize = 13.sp, color = secondaryText,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp), maxLines = 3,
                )
            }
            // D8 preview-before-insert pinned above the scrolling results: tapping a
            // candidate frames it on the map, and this card (with Add stop / Back) is
            // immediately visible without scrolling back up.
            if (previewTick >= 0 && preview.previewing) {
                val p = preview.place!!
                val est = preview.detour!!
                val dark = LocalDark.current
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
                        .glass(RoundedCornerShape(20.dp)).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(NavText.detourPreviewTitle, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                        color = Vela.accentText(dark))
                    Text(p.name, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 2)
                    val sub = listOfNotNull(
                        p.address, p.category,
                        p.rating?.let { fmt("%.1f ★", it) },
                        p.statusText?.let { Fmt.clock(it) },
                    ).joinToString(" · ")
                    if (sub.isNotBlank()) {
                        Text(sub, fontSize = 13.sp, color = secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    val estSecs = est.extraSeconds
                    Text(
                        if (est.routed && estSecs != null) {
                            NavText.detourRouted(detourShort(estSecs)) +
                                " · +${Fmt.distance(est.extraMeters)}"
                        } else {
                            NavText.detourHint(Fmt.distance(est.extraMeters))
                        } + " · " + NavText.after(Fmt.distance(preview.aheadMeters)),
                        fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = primaryText, maxLines = 2,
                    )
                    if (fuelMode) {
                        val quote = fuelRows.firstOrNull { it.place.id == p.id }?.quote ?: model.fuelQuoteFor(p)
                        val czech = AppLanguageChoice.language == AppLanguage.CS
                        Text(
                            FuelText.displayText(quote, AppSettings.fuelGrade, nowMillis(), quote?.let { model.fuelTtl(it.providerId) } ?: 86_400_000L, czech) +
                                quote?.attribution?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(),
                            fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = secondaryText, maxLines = 2,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            Modifier.heightIn(min = 44.dp).clip(CircleShape).background(Aurora.ctaGradient)
                                .tap {
                                    val confirmed = preview.confirm()
                                    previewTick++
                                    if (confirmed != null) {
                                        framedCandidate = false
                                        nav.addStop(confirmed)
                                        close()
                                    }
                                }
                                .padding(horizontal = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(NavText.addStopAction, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
                        }
                        Box(
                            Modifier.heightIn(min = 44.dp).clip(CircleShape).background(Vela.chip(dark))
                                .tap { preview.cancel(); previewTick++; restoreFollowIfFramed() }
                                .padding(horizontal = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(NavText.backToResults, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1)
                        }
                    }
                }
            }
            LazyColumn(Modifier.weight(1f)) {
            item {
                FlowRow(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = 2) {
                    kinds.forEach { (label, icon, q) ->
                        Row(Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(10.dp))
                            .background(if (picked == label) Vela.routeBlue.copy(alpha = 0.22f) else secondaryText.copy(alpha = 0.12f))
                            .tap { aiLimit = null; run(q, label) }.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(icon, null, tint = primaryText, modifier = Modifier.size(20.dp))
                            Text(label, fontSize = KType.subheadline, fontWeight = FontWeight.SemiBold, color = primaryText, maxLines = 1)
                        }
                    }
                }
            }
            if (searching) item {
                Row(Modifier.padding(18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(NavText.pick("Hledám podél trasy…", "Looking along your route…"), color = secondaryText)
                }
            } else if (picked != null && found.isEmpty()) item {
                Text(NavText.pick("Nic blízko silnice před vámi.", "Nothing found close to the road ahead."), color = secondaryText, modifier = Modifier.padding(18.dp))
            }
            if (aiLimit != null && found.isNotEmpty() && displayedFound.isEmpty()) item {
                Text(
                    NavText.pick(
                        "Žádná zastávka v požadovaném limitu zajížďky.",
                        "Nothing within that detour limit.",
                    ),
                    color = secondaryText, modifier = Modifier.padding(18.dp),
                )
            }
            if (fuelMode && found.isNotEmpty()) {
                item {
                    Column(Modifier.padding(horizontal = 18.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            NavText.pick("Benzinky na trase", "Fuel along route") +
                                " · ${found.size} · ${AppSettings.fuelGrade.label}",
                            fontSize = KType.subheadline, fontWeight = FontWeight.Bold, color = primaryText,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val grades = listOf(
                                FuelGrade.UNLEADED_95_E10, FuelGrade.DIESEL_B7, FuelGrade.UNLEADED_98,
                                FuelGrade.UNLEADED_100, FuelGrade.LPG, FuelGrade.DIESEL_PREMIUM,
                            )
                            PillButton(
                                "${NavText.pick("Palivo", "Fuel")}: ${AppSettings.fuelGrade.label}",
                                Icons.Filled.LocalGasStation, filled = true,
                            ) {
                                val next = grades[(grades.indexOf(AppSettings.fuelGrade) + 1).coerceAtMost(grades.lastIndex)]
                                model.setFuelGrade(if (next == AppSettings.fuelGrade) grades.first() else next)
                                scope.launch { refreshFuelQuotes(found, detour) }
                            }
                            PillButton(
                                model.fuelSortMode.let { if (AppLanguageChoice.language == AppLanguage.CS) it.csLabel else it.enLabel },
                                Icons.Filled.SwapVert,
                            ) {
                                val next = FuelSortMode.entries[(model.fuelSortMode.ordinal + 1) % FuelSortMode.entries.size]
                                model.setFuelSortMode(next)
                            }
                        }
                    }
                }
            }
            if (displayedFound.isNotEmpty()) {
                item { SectionTitle(NavText.pick("Před námi na trase", "Ahead on your route")) }
                items(shownFound, key = { it.place.id }) { view ->
                    val p = view.place
                    val ahead = view.aheadMeters
                    Row(Modifier.fillMaxWidth().tap {
                        // Preview first (with map focus); insertion happens only via the
                        // preview's own Add stop button above.
                        val routeLine = nav.route.polyline
                        val routeCum = Geo.cumulative(routeLine)
                        val hereNow = nav.progress?.alongMeters ?: 0.0
                        val est = detour[p.id] ?: AlongRouteDetour.straightLineHint(
                            Geo.project(p.location, routeLine, routeCum).offset
                        )
                        if (preview.select(p, est, ahead)) {
                            previewTick++
                            framedCandidate = true
                            if (fuelMode) model.publishFuelRows(fuelRows, p.id)
                            model.frame(listOf(p.location, Geo.point(routeLine, min(hereNow + ahead, routeCum.last()), routeCum)))
                        }
                    }.padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name, color = primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOfNotNull(p.rating?.let { fmt("%.1f ★", it) }, p.statusText?.let { Fmt.clock(it) }).joinToString("  "), fontSize = KType.caption,
                                color = secondaryText, maxLines = 1)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            detour[p.id]?.let { est ->
                                val estSecs = est.extraSeconds
                                if (est.routed && estSecs != null) {
                                    Text(NavText.detourRouted(detourShort(estSecs)), fontSize = KType.subheadline, fontWeight = FontWeight.Bold, color = detourColor(estSecs))
                                } else {
                                    Text(NavText.detourHint(Fmt.distance(est.extraMeters)), fontSize = KType.caption, fontWeight = FontWeight.SemiBold, color = secondaryText, maxLines = 1)
                                    if (aiLimit != null) {
                                        Text(
                                            NavText.pick("Neznámá zajížďka", "Detour unknown"),
                                            fontSize = KType.caption, fontWeight = FontWeight.Medium,
                                            color = secondaryText, maxLines = 1,
                                        )
                                    }
                                }
                            }
                            Text(NavText.after(Fmt.distance(ahead)), fontSize = KType.caption, fontWeight = FontWeight.Medium, color = secondaryText)
                            if (fuelMode) {
                                val quote = fuelRows.firstOrNull { it.place.id == p.id }?.quote ?: model.fuelQuoteFor(p)
                                val czech = AppLanguageChoice.language == AppLanguage.CS
                                val current = quote?.let {
                                    FuelTruthRules.currentPrice(it, AppSettings.fuelGrade, nowMillis(), model.fuelTtl(it.providerId)) != null
                                } == true
                                Box(
                                    Modifier.clip(CircleShape)
                                        .background(if (current) Color(0xFF16A34A) else secondaryText.copy(alpha = 0.18f))
                                        .padding(horizontal = 9.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        FuelText.displayText(quote, AppSettings.fuelGrade, nowMillis(), quote?.let { model.fuelTtl(it.providerId) } ?: 86_400_000L, czech),
                                        fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                                        color = if (current) Color.White else primaryText,
                                    )
                                }
                            }
                            Text(NavText.addStopAction, fontSize = KType.caption, fontWeight = FontWeight.SemiBold, color = Vela.routeBlue)
                        }
                    }
                }
            }
            }
        }
    }
}

/** Road numbers in an instruction ("I-80", "US 50", "A9", "M4"), for shields in the banner. */
object RoadRefs {
    private val re = Regex("""\b(I|US|CA|SR|State Route|Route|Hwy|Highway|A|B|M|E|N|D|SS)[- ]?(\d{1,4}[A-Z]?)(\(M\)|\b)""")
    fun find(text: String): List<String> {
        val out = mutableListOf<String>()
        for (m in re.findAll(text)) {
            val net = m.groupValues[1]; val num = m.groupValues[2]
            val ref = when (net) {
                "I" -> "I-$num"
                "US" -> "US $num"
                "CA", "SR", "State Route", "Route", "Hwy", "Highway" -> "SR $num"
                // British motorway-standard A roads keep their "(M)": A3(M) gets the blue plate.
                "A" -> net + num + m.groupValues[3]
                else -> net + num
            }
            if (ref !in out) out += ref
        }
        return out.take(3)
    }
}

/** A road number drawn like its sign: British blue or green plates, Interstate blue-and-red, US white, others plain. */
@Composable
fun RoadShield(ref: String) {
    val british = if (!Fmt.yards) null else when {
        Regex("^(M\\d+|A\\d+\\(M\\))$").matches(ref) -> true
        Regex("^A\\d+$").matches(ref) -> false
        else -> null
    }
    when {
        ref.startsWith("I-") -> {
            val n = ref.drop(2)
            Box(Modifier.size(if (n.length > 2) 40.dp else 32.dp, 32.dp).clip(ShieldShape).background(hex(0x003F87)).border(1.5.dp, Color.White, ShieldShape)) {
                Box(Modifier.fillMaxWidth().height(9.dp).background(hex(0xC8102E)))
                Text(n, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold, color = Color.White, modifier = Modifier.align(Alignment.TopCenter).padding(top = 9.dp))
            }
        }
        ref.startsWith("US ") -> Box(Modifier.defaultMinSize(minWidth = 30.dp).height(30.dp).clip(ShieldShape).background(Color.White)
            .border(1.5.dp, Color.Black, ShieldShape).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
            Text(ref.drop(3), fontSize = 14.sp, fontWeight = FontWeight.ExtraBold, color = Color.Black)
        }
        british != null -> Box(Modifier.height(26.dp).clip(RoundedCornerShape(4.dp)).background(if (british) hex(0x0079C1) else hex(0x00703C))
            .padding(1.5.dp).border(1.dp, Color.White, RoundedCornerShape(3.dp)).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
            // British plates: blue for motorways, green with yellow numbers for primary A roads.
            Text(ref, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold, color = if (british) Color.White else hex(0xFFD200))
        }
        else -> Box(Modifier.height(26.dp).clip(RoundedCornerShape(5.dp)).background(Color.White).padding(1.5.dp)
            .border(1.5.dp, Color.Black, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
            Text(if (ref.startsWith("SR ")) ref.drop(3) else ref, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold, color = Color.Black)
        }
    }
}

/** A shield outline: flat top with dips, sides curving into a point. */
private val ShieldShape = GenericShape { size, _ ->
    val w = size.width; val h = size.height
    moveTo(0f, h * 0.08f)
    quadraticTo(w * 0.25f, -h * 0.04f, w / 2, h * 0.06f)
    quadraticTo(w * 0.75f, -h * 0.04f, w, h * 0.08f)
    cubicTo(w * 1.05f, h * 0.6f, w * 0.8f, h * 0.95f, w / 2, h)
    cubicTo(w * 0.2f, h * 0.95f, -w * 0.05f, h * 0.6f, 0f, h * 0.08f)
    close()
}

/**
 * The roundabout as it really is: the way in at the bottom, every road around the circle, and
 * only your way round and out lit up. Without the real layout, the exits are spread evenly.
 */
@Composable
fun RoundaboutDiagram(shape: RoundaboutShape?, exit: Int, clockwise: Boolean, modifier: Modifier = Modifier, number: Boolean = true) {
    val l = remember(shape, exit, clockwise) {
        if (shape != null && shape.taken in shape.exits.indices) shape else {
            // Evenly spread up to yours, a little short of the full circle.
            val n = max(exit, 1)
            val step = min(90.0, 300.0 / (n + 1))
            val sign = if (clockwise) 1 else -1
            RoundaboutShape(exits = (1..n).map { k -> ((180 + sign * k * step) + 360) % 360 }, taken = n - 1, clockwise = clockwise, complete = false)
        }
    }
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val font = Rounded
    // Your way round in teal, every other road dim, on the see-through strip (dark or light).
    val dark = LocalDark.current
    val lit = Vela.accentText(dark)
    val ink = Vela.primary(dark)
    Canvas(modifier) {
        val w = size.width
        val c = Offset(w / 2, size.height / 2)
        val ring = w * 0.2f
        val edge = w * 0.47f
        fun pt(deg: Double, r: Float): Offset {
            val a = toRadians(deg)
            return Offset(c.x + (sin(a) * r).toFloat(), c.y - (cos(a) * r).toFloat())
        }
        val faint = ink.copy(alpha = 0.26f)
        val roadW = w * 0.075f
        // Every road and the circle, dim.
        for (a in l.exits + l.entriesOnly + listOf(180.0)) {
            drawLine(faint, pt(a, ring), pt(a, if (a in l.entriesOnly) edge * 0.85f else edge), roadW, StrokeCap.Round)
        }
        drawCircle(faint, ring, c, style = Stroke(roadW))
        // Yours: in from the bottom, round the way traffic goes, and out.
        val out = l.exits[l.taken]
        val sweep = l.turn(l.taken)
        val path = Path().apply {
            val s0 = pt(180.0, edge); moveTo(s0.x, s0.y)
            val s1 = pt(180.0, ring); lineTo(s1.x, s1.y)
            val steps = max((sweep / 6).toInt(), 2)
            val sign = if (l.clockwise) 1 else -1
            for (i in 1..steps) { val p = pt(180 + sign * sweep * i / steps, ring); lineTo(p.x, p.y) }
            val tip = pt(out, edge - w * 0.07f); lineTo(tip.x, tip.y)
        }
        drawPath(path, lit, style = Stroke(w * 0.1f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        // The arrowhead on the way out.
        val tip = pt(out, edge - w * 0.07f)
        val a = toRadians(out)
        val dir = Offset(sin(a).toFloat(), -cos(a).toFloat())
        val side = Offset(-dir.y, dir.x)
        val hw = w * 0.12f; val len = w * 0.14f
        val base = tip - dir * 2f
        val head = Path().apply {
            val nose = base + dir * len; moveTo(nose.x, nose.y)
            val left = base + side * hw; lineTo(left.x, left.y)
            val right = base - side * hw; lineTo(right.x, right.y)
            close()
        }
        drawPath(head, lit)
        // The exit number in the middle, as well as "6th exit" beside the picture (not on the small one).
        if (!number) return@Canvas
        val t = measurer.measure("$exit", androidx.compose.ui.text.TextStyle(color = ink, fontWeight = FontWeight.ExtraBold, fontFamily = font,
            fontSize = (w * (if (exit >= 10) 0.17f else 0.22f) / density).sp))
        drawText(t, topLeft = Offset(c.x - t.size.width / 2, c.y - t.size.height / 2))
    }
}

/** "+3 min" for a stop's detour; "On the way" when it costs next to nothing. */
fun detourShort(s: Double): String = if (s < 60) "On the way" else "+${kotlin.math.round(s / 60).toLong()} min"

fun detourColor(s: Double): Color = when {
    s < 180 -> Vela.open
    s < 600 -> hex(0xE37400)
    else -> Vela.closed
}
