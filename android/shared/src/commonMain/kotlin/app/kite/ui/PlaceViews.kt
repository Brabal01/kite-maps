@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.kite.ui

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.automirrored.filled.DirectionsBike
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.kite.*
import app.kite.core.*
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

@Composable
fun PlaceHeader(model: AppModel, place: Place) {
    if (place.isTransitStopSheet) {
        Row(Modifier.fillMaxWidth().padding(horizontal = KSpace.md).padding(bottom = KSpace.sm),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val saved = AppSettings.isSaved(place)
            Box(Modifier.width(80.dp), contentAlignment = Alignment.CenterStart) {
                Box(Modifier.size(44.dp).clip(CircleShape).tap { AppSettings.toggleSaved(place) }, contentAlignment = Alignment.Center) {
                    Icon(if (saved) Icons.Filled.Star else Icons.Outlined.StarBorder,
                        if (saved) NavText.pick("Odebrat oblíbenou zastávku", "Remove saved stop")
                        else NavText.pick("Uložit zastávku", "Save stop"), tint = if (saved) Vela.star else secondaryText)
                }
            }
            Text(place.name, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = primaryText,
                maxLines = 3, overflow = TextOverflow.Ellipsis, lineHeight = 22.sp,
                textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
            Box(Modifier.width(80.dp), contentAlignment = Alignment.CenterEnd) {
                SheetDoneButton(NavText.done) { model.closePlace() }
            }
        }
        return
    }
    val dark = LocalDark.current
    val ctx = Phone
    val saved = AppSettings.isSaved(place)
    val distanceText = remember(place.location, place.distanceMeters, model.userLatLng) {
        (model.userLatLng?.distanceTo(place.location) ?: place.distanceMeters)?.let { Fmt.distance(it) }
    }
    Column(Modifier.padding(horizontal = KSpace.md).padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) {
                Copyable(place.name) {
                    Text(
                        place.name,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = primaryText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 28.sp,
                    )
                }
            }
            val lang = SettingsText.language
            CircleIconButton(
                Icons.Filled.Share,
                Modifier.semantics {
                    contentDescription = SettingsText.pick("Sdílet ${place.name}", "Share ${place.name}", lang)
                },
            ) { ctx.share(place.shareUrl) }
            CircleIconButton(
                Icons.Filled.Close,
                Modifier.semantics { contentDescription = SettingsText.pick("Zavřít detail místa", "Close place details", lang) },
            ) { model.closePlace() }
        }
        // Tapping the stars opens the reviews (GitHub #70).
        Box(Modifier.clickable(enabled = place.rating != null) { model.showReviews = place.id; model.detent = SheetDetent.FULL }) {
            PlaceMetaLine(place, here = model.userLatLng)
        }
        StatusText(place)
        Row(Modifier.padding(top = 8.dp).height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (dark) {
                AuroraMintButton(
                    title = "Directions",
                    icon = Icons.Filled.NearMe,
                    subtitle = distanceText,
                    modifier = Modifier.weight(1.35f).fillMaxHeight(),
                    height = 54.dp,
                    onClick = { model.openDirections(place) },
                )
            } else {
                AuroraPrimaryButton(
                    title = "Directions",
                    icon = Icons.Filled.NearMe,
                    subtitle = distanceText,
                    modifier = Modifier.weight(1.35f).fillMaxHeight(),
                    height = 54.dp,
                    onClick = { model.openDirections(place) },
                )
            }
            Row(
                Modifier
                    .weight(0.95f).fillMaxHeight()
                    .heightIn(min = 54.dp)
                    .auroraCard(CircleShape, selected = saved)
                    .clickable { AppSettings.toggleSaved(place) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    if (saved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                    null,
                    tint = if (saved) Aurora.favoritePink(dark) else primaryText,
                    modifier = Modifier.size(20.dp),
                )
                Text(if (saved) "Saved" else "Save", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
fun PlaceBody(model: AppModel, place: Place) {
    if (place.isTransitStopSheet) {
        // F2 review: scroll lives in AppModel (survives this branch leaving composition
        // during exact-trip inspection) and is saved back on dispose while still selected.
        val scrollState = remember(place.id) { ScrollState(model.stopBoardState(place.id).scrollPx) }
        DisposableEffect(place.id, scrollState) {
            onDispose {
                if (model.selected?.id == place.id) {
                    model.saveStopBoardState(
                        place.id,
                        model.stopBoardState(place.id).copy(scrollPx = scrollState.value),
                    )
                }
            }
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(scrollState)
                .padding(horizontal = KSpace.md).padding(bottom = 48.dp),
        ) {
            DepartureBoard(model, place)
        }
        return
    }
    val ctx = Phone
    var tab by remember(place.id) { mutableIntStateOf(0) }
    // The time on the card is for the way you last travelled (drive, bike or walk), not always driving.
    val mode = model.lastMode ?: model.settings.defaultMode
    var driveSeconds by remember(place.id, mode) { mutableStateOf<Double?>(null) }
    LaunchedEffect(place.id, mode) {
        val from = model.userLatLng ?: return@LaunchedEffect
        val d = from.distanceTo(place.location)
        val far = when (mode) { TravelMode.DRIVE -> 300_000.0; TravelMode.BIKE -> 80_000.0; TravelMode.WALK -> 25_000.0 }
        if (d <= 300 || d >= far) return@LaunchedEffect
        val s = model.settings
        var r: List<Route>? = null
        if (!s.noGoogle) r = runCatching {
            GoogleClient.shared.directions(
                from, place.location, mode, s.avoidHighways, s.avoidTolls,
                avoidFerries = s.avoidFerries,
            )
        }.getOrNull()
        if (r.isNullOrEmpty()) r = runCatching { OSRM.route(from, place.location, mode) }.getOrNull()
        driveSeconds = r?.minOfOrNull { it.durationSeconds }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = KSpace.md).padding(bottom = 80.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        PlaceActions(model, place, driveSeconds, mode)
        // Stage I CP2: verified fuel prices for gas stations (targeted fetch on sheet open).
        if (FuelStationClassifier.isFuelStation(place, model.resultsCategoryKey)) {
            val grade = AppSettings.fuelGrade
            LaunchedEffect(place.id, grade) { model.ensureFuelForPlace(place) }
            FuelPricesCard(model, place)
        }
        PhotoStrip(place.photoUrls, 140.dp, opensViewer = true, streetView = place, model = model)
        // Google's places have reviews to read; open map data has none.
        val hasReviews = place.source == "google" && place.rating != null && !AppSettings.noGoogle
        LaunchedEffect(model.showReviews) {
            if (model.showReviews == place.id && hasReviews) { tab = 2; model.showReviews = null }
        }
        val tabs = listOfNotNull(0 to "Overview", if (hasReviews) 2 to "Reviews" else null, if (place.about.isNotEmpty()) 1 to "About" else null)
        if (tabs.size > 1) {
            val dark = LocalDark.current
            Row(
                Modifier
                    .fillMaxWidth()
                    .auroraCard(CircleShape)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                tabs.forEach { (id, label) ->
                    val on = tab == id
                    Box(
                        Modifier
                            .weight(1f)
                            .heightIn(min = 44.dp)
                            .clip(CircleShape)
                            .then(if (on) Modifier.background(Aurora.ctaGradient) else Modifier)
                            .clickable { tab = id },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, fontSize = 14.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, color = if (on) Color.White else secondaryText, maxLines = 1)
                    }
                }
            }
        }
        when (tab) {
            1 -> PlaceAbout(place)
            2 -> ReviewsList(place)
            else -> PlaceOverview(model, place)
        }
        val attribution = when {
            place.source == "apple" -> "Place details from Apple Maps · Map: ${AppSettings.mapEngine.label}"
            place.source == "google" -> "Place details from Google · Map: ${AppSettings.mapEngine.label}"
            else -> "Place data © OpenStreetMap contributors · Map: ${AppSettings.mapEngine.label}"
        }
        Text(
            attribution, fontSize = KType.caption, color = secondaryText,
            modifier = Modifier.padding(bottom = 24.dp),
        )
    }
}

/** Stage I CP2: all verified grades of one station, with truth states and verbatim attribution. */
@Composable
private fun FuelPricesCard(model: AppModel, place: Place) {
    val dark = LocalDark.current
    val czech = SettingsText.language == AppLanguage.CS
    val quote = model.fuelQuoteFor(place)
    val now = nowMillis()
    Column(
        Modifier.fillMaxWidth().auroraCard(RoundedCornerShape(18.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Filled.LocalGasStation, null, tint = Aurora.accent(dark), modifier = Modifier.size(20.dp))
            Text(
                SettingsText.pick("Ceny paliv", "Fuel prices", SettingsText.language),
                fontSize = 16.sp, fontWeight = FontWeight.Bold, color = primaryText,
            )
        }
        if (quote == null || quote.prices.isEmpty()) {
            Text(FuelText.unavailable(czech), fontSize = 14.sp, color = secondaryText)
        } else {
            val ttl = model.fuelTtl(quote.providerId)
            quote.prices.distinctBy { it.grade to it.rawGradeLabel }.forEach { price ->
                val display = FuelTruthRules.display(quote, price.grade, now, ttl)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            price.rawGradeLabel?.let { "$it · ${price.grade.label}" } ?: price.grade.label,
                            fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = primaryText, maxLines = 1,
                        )
                        val at = quote.observedAt(price.grade)
                        if (display is FuelPriceDisplay.LastReported && at != null) {
                            Text(
                                (if (czech) "Poslední cena" else "Last reported") + " · " + Fmt.time(at),
                                fontSize = 12.sp, color = secondaryText, maxLines = 1,
                            )
                        }
                    }
                    Text(
                        FuelText.displayText(quote, price.grade, now, ttl, czech),
                        fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                        color = if (display is FuelPriceDisplay.Current) Color(0xFF16A34A) else secondaryText,
                    )
                }
            }
            if (quote.attribution.isNotBlank()) {
                Text(quote.attribution, fontSize = KType.caption, color = secondaryText, maxLines = 2)
            }
        }
    }
}

@Composable
private fun PlaceActions(model: AppModel, place: Place, driveSeconds: Double?, mode: TravelMode) {
    val ctx = Phone
    val dark = LocalDark.current
    var more by remember { mutableStateOf(false) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        PillButton("Start", Icons.Filled.Navigation) { model.openDirections(place); model.autoStart = true }
        driveSeconds?.let {
            Row(Modifier.heightIn(min = 46.dp).auroraCard(CircleShape).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(when (mode) { TravelMode.DRIVE -> Icons.Filled.DirectionsCar; TravelMode.BIKE -> Icons.AutoMirrored.Filled.DirectionsBike
                    TravelMode.WALK -> Icons.AutoMirrored.Filled.DirectionsWalk }, null, tint = Aurora.accent(dark), modifier = Modifier.size(19.dp))
                Text("${Fmt.duration(it)} " + when (mode) { TravelMode.DRIVE -> "drive"; TravelMode.BIKE -> "cycle"; TravelMode.WALK -> "walk" },
                    fontWeight = FontWeight.Bold, fontSize = KType.subheadline, color = primaryText)
            }
        }
        telUrl(place.phone)?.let { PillButton("Call", Icons.Filled.Phone) { ctx.open(it) } }
        webUrl(place.website)?.let { PillButton("Website", Icons.Filled.Language) { ctx.open(it) } }
        if (place.id == model.settings.parking?.id) PillButton("Clear spot", Icons.Outlined.Cancel) { model.clearParking() }
        Box {
            Row(Modifier.heightIn(min = 44.dp).clip(CircleShape).background(Vela.tonal(dark)).clickable { more = true }.padding(horizontal = KSpace.md),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Filled.MoreHoriz, null, tint = Vela.onTonal(dark), modifier = Modifier.size(18.dp))
                Text("More", fontSize = KType.subheadline, fontWeight = FontWeight.SemiBold, color = Vela.onTonal(dark))
            }
            DropdownMenu(more, { more = false }) {
                fun item(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, f: () -> Unit) = @Composable {
                    DropdownMenuItem(text = { Text(label) }, leadingIcon = { Icon(icon, null) }, onClick = { more = false; f() })
                }
                if (model.settings.home?.id == place.id) item("Remove home", Icons.Filled.Home) { model.setHome(null) }()
                else item("Set as home", Icons.Outlined.Home) { model.setHome(place) }()
                if (model.settings.work?.id == place.id) item("Remove work", Icons.Filled.Work) { model.setWork(null) }()
                else item("Set as work", Icons.Outlined.WorkOutline) { model.setWork(place) }()
                item("Measure distance", Icons.Filled.Straighten) {
                    model.beginMeasureFrom(place.location)
                    model.closePlace()
                }()
                item("Copy coordinates", Icons.Filled.ContentCopy) {
                    ctx.copy(fmt("%.6f, %.6f", place.location.lat, place.location.lng))
                }()
                place.address?.let { a -> item("Copy address", Icons.Filled.ContentPaste) { ctx.copy("${place.name}, $a") }() }
                HorizontalDivider()
                Text("Open in", fontSize = KType.caption, color = secondaryText, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                for (app in OtherApp.entries.filter { isIos || it != OtherApp.APPLE }) item(app.label, Icons.Filled.Map) { ctx.open(app.url(place)) }()
            }
        }
    }
}

/** A bus stop or a station, which gets a live departure board. */
private fun isStop(p: Place): Boolean {
    val text = ((p.category ?: "") + " " + p.name).lowercase()
    return listOf("station", "bus stop", "stop ", "transit", "subway", "metro", "tram", "light rail", "terminal", "depot").any { text.contains(it) }
}

/** G10/G11 parked-car card: note, parking timer with honest notification fallback, directions back. */
@Composable
private fun ParkingControls(model: AppModel) {
    val dark = LocalDark.current
    val timer = AppSettings.parkingTimer
    var note by remember(AppSettings.parking?.id, AppSettings.parkingNote) {
        mutableStateOf(AppSettings.parkingNote)
    }
    var customMinutes by remember { mutableStateOf("") }
    var nowMs by remember { mutableLongStateOf(nowMillis()) }
    LaunchedEffect(timer?.expiresAtMillis) {
        while (timer != null) {
            nowMs = nowMillis()
            delay(1_000)
        }
    }
    Column(
        Modifier.fillMaxWidth().auroraCard(KRadius.card).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(Aurora.accent(dark)), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.LocalParking, null, tint = Color.White, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(NavText.pick("Zaparkované auto", "Parked car"), fontSize = 16.sp, fontWeight = FontWeight.Bold, color = primaryText)
                Text(
                    AppSettings.parking?.address ?: NavText.pick("Uložené místo parkování", "Saved parking spot"),
                    fontSize = 13.sp, color = secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text(NavText.pick("Podlaží / zóna / místo", "Level / zone / bay")) },
            )
            PillButton(NavText.pick("Uložit", "Save"), Icons.Filled.Check) { model.updateParkingNote(note) }
        }
        // Row 1: presets (scrollable, only the matching duration reads as selected).
        val selectedMinutes = timer?.let { ((it.expiresAtMillis - it.createdAtMillis) / 60_000L).toInt() }
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf(NavText.pick("30 min", "30m") to 30, NavText.pick("1 hod", "1h") to 60, NavText.pick("2 hod", "2h") to 120)
                .forEach { (label, minutes) ->
                    val active = selectedMinutes == minutes
                    Text(
                        label, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                        color = if (active) Color.White else primaryText,
                        modifier = Modifier.heightIn(min = 44.dp).clip(CircleShape)
                            .background(if (active) Aurora.accent(dark) else Vela.chip(dark))
                            .tap { model.setParkingTimer(minutes) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    )
                }
        }
        // Row 2: custom minutes + Set, full width on compact phones.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = customMinutes,
                onValueChange = { customMinutes = it.filter { ch -> ch.isDigit() }.take(4) },
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text(NavText.pick("Vlastní (min)", "Custom (min)")) },
            )
            PillButton(NavText.pick("Nastavit", "Set"), Icons.Filled.Timer) {
                customMinutes.toIntOrNull()?.takeIf { it > 0 }?.let { model.setParkingTimer(it) }
            }
        }
        if (timer != null) {
            val remaining = timer.remainingSeconds(nowMs)
            val remainingText = when {
                timer.isExpired(nowMs) -> NavText.pick("Čas vypršel", "Time expired")
                remaining >= 3600 -> "${remaining / 3600}h ${(remaining % 3600) / 60}m"
                else -> "${remaining / 60}m ${remaining % 60}s"
            }
            Text(
                "${NavText.pick("Zbývá", "Remaining")}: $remainingText",
                fontSize = 15.sp, fontWeight = FontWeight.Bold, color = primaryText,
            )
            if (timer.inAppFallbackActive(nowMs)) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                        .background(Color(0x26F59E0B))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Filled.NotificationsOff, null, tint = Color(0xFFB45309), modifier = Modifier.size(18.dp))
                    Text(
                        NavText.pick(
                            "Oznámení jsou vypnutá — časovač běží jen v Kite.",
                            "Notifications are denied — the timer counts down in Kite only.",
                        ),
                        fontSize = 13.sp, color = primaryText, modifier = Modifier.weight(1f),
                    )
                }
            }
            TextButton(onClick = { model.cancelParkingTimer() }, modifier = Modifier.heightIn(min = 44.dp)) {
                Text(NavText.pick("Zrušit časovač", "Cancel timer"))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(
                NavText.pick("Jít k autu", "Walk to car"), Icons.AutoMirrored.Filled.DirectionsWalk, filled = true,
            ) { model.directionsToParkedCar() }
            PillButton(NavText.pick("Smazat místo", "Clear spot"), Icons.Outlined.Cancel) { model.clearParking() }
        }
    }
}

@Composable
private fun PlaceOverview(model: AppModel, place: Place) {
    val ctx = Phone
    var hoursOpen by remember(place.id) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (place.id == AppSettings.parking?.id) ParkingControls(model)
        place.editorialSummary?.let { s -> Copyable(s) { Text(s, color = primaryText) } }
        place.address?.let { a -> Copyable(a) { InfoRow(Icons.Outlined.Place, a) } }
        if (isStop(place)) DepartureBoard(model, place)
        if (place.hours.isNotEmpty()) Copyable(place.hours.joinToString("\n"), onClick = { hoursOpen = !hoursOpen }) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
                    Icon(Icons.Outlined.Schedule, null, tint = secondaryText, modifier = Modifier.size(22.dp))
                    Column(Modifier.weight(1f)) {
                        StatusText(place)
                        if (!hoursOpen) place.hours.firstOrNull()?.let { Text(Fmt.clock(it), fontSize = KType.subheadline, color = secondaryText) }
                    }
                    Icon(if (hoursOpen) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null, tint = secondaryText)
                }
                if (hoursOpen) for (h in place.hours) {
                    val parts = h.split(":", limit = 2)
                    Row(Modifier.padding(start = 36.dp)) {
                        Text(parts.first(), fontSize = KType.subheadline, color = primaryText, modifier = Modifier.width(110.dp))
                        // In the phone's own clock style, the same as "Closes 23:00" above.
                        Text(if (parts.size > 1) Fmt.clock(parts[1].trim()) else "", fontSize = KType.subheadline, color = primaryText)
                    }
                }
            }
        }
        place.phone?.let { phone -> Copyable(phone, onClick = { telUrl(phone)?.let { ctx.open(it) } }) { InfoRow(Icons.Outlined.Phone, phone) } }
        place.website?.let { site ->
            Copyable(site, onClick = { webUrl(site)?.let { ctx.open(it) } }) {
                InfoRow(Icons.Filled.Language, siteName(site))
            }
        }
        val coords = fmt("%.6f, %.6f", place.location.lat, place.location.lng)
        Copyable(coords) { InfoRow(Icons.Filled.GpsFixed, coords) }
        place.featuredReview?.let { r ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Review", fontSize = KType.headline, fontWeight = FontWeight.SemiBold, color = primaryText)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Filled.AccountCircle, null, tint = secondaryText, modifier = Modifier.size(28.dp))
                    Text("“$r”", fontSize = KType.subheadline, color = primaryText)
                }
            }
        }
    }
}

@Composable
private fun PlaceAbout(place: Place) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        for (section in place.about) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(section.title, fontSize = KType.headline, fontWeight = FontWeight.SemiBold, color = primaryText)
                for (item in section.items) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Check, null, tint = secondaryText, modifier = Modifier.size(14.dp))
                    Text(item, fontSize = KType.subheadline, color = primaryText)
                }
            }
        }
    }
}

@Composable
fun InfoRow(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, null, tint = secondaryText, modifier = Modifier.size(22.dp))
        Text(text, fontSize = KType.subheadline, color = primaryText, modifier = Modifier.weight(1f))
    }
}

/** Next departures at a stop from Transitous, refreshed every 30 seconds while it's open. */
@Composable
fun DepartureBoard(model: AppModel, place: Place) {
    val setting = AppSettings.transitSource
    val dark = LocalDark.current
    val primary = TransitSourcePolicy.boardPrimary(setting, place.location, place.source)
    val fallback = TransitSourcePolicy.boardFallback(setting, place.location, place.source, primary)
    // A map stop pin keeps its provider identity. A stop opened from a full line keeps its
    // provider-prefixed id even when the transit layer is no longer cached.
    val tappedStop = model.kiteMap?.transitStopForPlace(place)
    val pinnedStop = TransitBoardLookup.sourceStop(place, tappedStop)
    var board by remember(place.id, setting, primary, fallback, tappedStop?.pinId) { mutableStateOf<Transitous.Board?>(null) }
    var loaded by remember(place.id, setting, primary, fallback, tappedStop?.pinId) { mutableStateOf(false) }
    var error by remember(place.id, setting, primary, fallback, tappedStop?.pinId) { mutableStateOf<String?>(null) }
    var nearbyHubs by remember(place.id, setting, primary, fallback, tappedStop?.pinId) { mutableStateOf(emptyList<TransitStopPlace>()) }
    var retry by remember(place.id, setting, primary, fallback, tappedStop?.pinId) { mutableIntStateOf(0) }
    var updated by remember(place.id, setting) { mutableStateOf<Long?>(null) }
    // F2 review: board UI state is owned by AppModel (keyed by place) so Back from an exact
    // trip restores scroll/filter exactly; it is cleared only by closePlace().
    val savedBoard = model.stopBoardState(place.id)
    var linesOpen by remember(place.id, setting) { mutableStateOf(savedBoard.linesOpen) }
    var filter by remember(place.id, setting) { mutableStateOf<DepartureLine?>(savedBoard.filter) }
    var showMore by remember(place.id, setting) { mutableStateOf(savedBoard.showMore) }
    LaunchedEffect(place.id, linesOpen, filter, showMore) {
        model.saveStopBoardState(
            place.id,
            model.stopBoardState(place.id).copy(linesOpen = linesOpen, filter = filter, showMore = showMore),
        )
    }
    LaunchedEffect(place.id, setting, primary, fallback, tappedStop?.pinId, retry) {
        fun boardStopId(stop: TransitStopPlace): String =
            if (stop.provider == TransitProvider.TRANSITOUS) stop.parentId.ifBlank { stop.id } else stop.id

        /** The exact provider stop when its identity is known; a radius query only as a last resort. */
        suspend fun fetch(provider: TransitProvider): Transitous.Board? = runCatching {
            val exact = pinnedStop?.takeIf { it.provider == provider }?.let(::boardStopId)
                ?: TransitBoardLookup.stopIdFor(place.id, provider)
            if (provider == TransitProvider.OBEHY) {
                if (exact != null) Obehy.departuresForStop(exact) else Obehy.departures(place.location)
            } else {
                if (exact != null) Transitous.departuresForStop(exact, place.name)
                else Transitous.departures(place.location)
            }
        }.getOrNull()

        /**
         * In Automatic both providers contribute when the tapped stop is verified. The strict
         * pair covers the same stop under another provider id; distinct coach/rail companion
         * hubs inside the same station also contribute their own board, capped and never a
         * radius board from an unrelated place.
         */
        suspend fun supplementBoards(
            sourceStop: TransitStopPlace,
            provider: TransitProvider,
        ): Pair<Transitous.Board?, List<TransitStopPlace>> {
            val center = sourceStop.location
            val dLat = 60.0 / 111_320.0
            val dLng = 60.0 / (111_320.0 * cos(center.lat * PI / 180.0))
            val candidates = runCatching {
                if (provider == TransitProvider.TRANSITOUS) {
                    Transitous.stops(
                        center.lat - dLat, center.lng - dLng,
                        center.lat + dLat, center.lng + dLng, limit = 20,
                    )
                } else {
                    Obehy.stops(
                        center.lat - dLat, center.lng - dLng,
                        center.lat + dLat, center.lng + dLng, limit = 20,
                    )
                }
            }.getOrNull().orEmpty()
            val paired = TransitStopPairing.pair(sourceStop, candidates)
            // A large terminal can expose several commercial coach feeds under different names.
            // Four distinct companion names plus the strict pair stay bounded per 30 s cycle.
            val companions = TransitStopPairing.companionHubs(sourceStop, candidates)
                .filter { it.pinId != paired?.pinId }
                .take(4)
            val stops = (listOfNotNull(paired) + companions).distinctBy { it.pinId }
            if (stops.isEmpty()) return null to emptyList()
            val rows = stops.flatMap { stop ->
                runCatching {
                    // Use the exact resolved stop id, never another radius search around its point.
                    if (provider == TransitProvider.OBEHY) Obehy.departuresForStop(boardStopId(stop), limit = 20)
                    else Transitous.departuresForStop(boardStopId(stop), stop.name, limit = 20)
                }.getOrNull()?.departures.orEmpty()
            }
            if (rows.isEmpty()) return null to companions
            return Transitous.Board(
                sourceStop.name, rows, sourceStop.id, provider,
            ) to companions
        }

        // Resolve MOTIS trip ids to exact Oběhy `(jdf:trip:..., serviceDate)` identities before
        // merging. Unresolved rows (for example FlixBus) keep their original Transitous identity.
        suspend fun enrichForMerge(board: Transitous.Board?, provider: TransitProvider?): Transitous.Board? {
            if (board == null || provider != TransitProvider.TRANSITOUS) return board
            val rows = try {
                Obehy.enrichDepartures(board.departures)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return board
            }
            return board.copy(departures = rows)
        }

        while (true) {
            val firstRaw = fetch(primary)
            // The board's own stop id is an exact provider identity even for a generic search
            // place that had to use the nearest-stop query.
            val verifiedSource = pinnedStop ?: TransitBoardLookup.sourceStop(place, primary, firstRaw)
            val supplementNow = when {
                setting != TransitProvider.AUTO -> null
                verifiedSource != null -> if (verifiedSource.provider == TransitProvider.OBEHY) {
                    TransitProvider.TRANSITOUS
                } else {
                    TransitProvider.OBEHY
                }
                firstRaw == null -> fallback
                else -> null
            }
            val first = enrichForMerge(firstRaw, primary)
            var hubs = emptyList<TransitStopPlace>()
            val second = when {
                supplementNow == null -> null
                verifiedSource != null -> {
                    val (supplement, companions) = supplementBoards(verifiedSource, supplementNow)
                    hubs = companions
                    enrichForMerge(supplement, supplementNow)
                }
                else -> enrichForMerge(fallback?.let { fetch(it) }, fallback)
            }
            // A verified tapped stop may use the conservative unmatched-id comparison. A plain
            // manual fallback keeps unrelated provider rows separate.
            val chosen = if (second != null) {
                TransitSourcePolicy.mergeBoards(
                    first, second, verifiedStop = verifiedSource != null,
                )
            } else {
                first
            }
            if (hubs != nearbyHubs) nearbyHubs = hubs
            // A transient failure keeps the last valid board; a successful empty answer is shown.
            if (chosen != null) {
                board = chosen
                updated = nowMillis()
                error = null
            } else {
                error = if (board == null) Connectivity.explain("Couldn't load departures.") else "Refresh failed. Showing previous departures."
            }
            loaded = true
            delay(30_000)
        }
    }
    val b = board
    val departures = remember(b, filter) { StopDepartures(b?.departures.orEmpty(), filter) }
    val services = departures.lines
    // F1: a refresh with no rows for the chosen line keeps that filter selected (honest
    // empty-filtered state below); it is cleared only by the user's own taps.
    val activeFilter = filter
    val visible = if (departures.filteredEmpty) emptyList() else departures.rows
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (place.isTransitStopSheet && (services.isNotEmpty() || activeFilter != null)) {
            Column(Modifier.fillMaxWidth().auroraCard(KRadius.card)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).tap { linesOpen = !linesOpen }
                    .padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(KSpace.sm)) {
                    Box(Modifier.size(40.dp).clip(KRadius.tile).background(Aurora.ctaGradient),
                        contentAlignment = Alignment.Center) {
                        (activeFilter?.vehicle ?: services.firstOrNull()?.vehicle)?.let { vehicle ->
                            Icon(vehicleIcon(vehicle), null, tint = Color.White)
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(if (linesOpen) NavText.hideLines else NavText.showLines, color = primaryText,
                            fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Text(activeFilter?.let { it.vehicle.label + " " + it.line }
                            ?: services.map { it.vehicle.label }.distinct().joinToString(" · "),
                            color = secondaryText, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Text(services.size.toString(), color = Aurora.accent(dark), fontWeight = FontWeight.Bold)
                    Icon(if (linesOpen) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                        null, tint = secondaryText)
                }
                if (linesOpen) {
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(bottom = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChipLabel(NavText.pick("Vše", "All"), activeFilter == null, false) { filter = null; showMore = false }
                        for (d in services) {
                            val key = d
                            FilterChipLabel(listOf(d.vehicle.label, d.line).distinct().joinToString(" "), activeFilter == key, false) {
                                filter = if (activeFilter == key) null else key
                                showMore = false
                            }
                        }
                        activeFilter?.takeIf { it !in services }?.let { preserved ->
                            FilterChipLabel(listOf(preserved.vehicle.label, preserved.line).distinct().joinToString(" "), true, false) {
                                filter = null; showMore = false
                            }
                        }
                    }
                }
            }
        }
        // C4: from this stop's selected line straight to that line's live vehicles.
        // The departure-row tap above still opens the exact run; this scopes the layer instead.
        activeFilter?.let { line ->
            val dep = visible.firstOrNull { it.line == line.line }
            if (dep != null) {
                PillButton(
                    NavText.pick("Zobrazit vozidla na této lince", "Show vehicles on this line"),
                    Icons.Filled.DirectionsBus,
                ) {
                    model.showVehiclesOnLine(
                        VehicleLineFilter(
                            provider = dep.provider,
                            routeId = dep.routeId,
                            line = dep.line,
                            directionId = dep.directionId,
                            headsign = dep.headsign,
                        ),
                    )
                    model.closePlace()
                }
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(NavText.departures, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = primaryText, modifier = Modifier.weight(1f))
            updated?.let { Text(Fmt.time(it), fontSize = 13.sp, color = secondaryText) }
            if (loaded) IconButton(onClick = { loaded = false; retry++ }) {
                Icon(Icons.Filled.Refresh, NavText.refreshDepartures, tint = Aurora.accent(dark))
            }
        }
        when {
            b != null -> {
                if (b.departures.isEmpty()) {
                    Text(NavText.noDepartures(b.provider.label), fontSize = KType.subheadline, color = secondaryText)
                }
                if (departures.filteredEmpty) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            NavText.noFilteredDepartures(activeFilter?.line.orEmpty()),
                            fontSize = KType.subheadline, color = secondaryText, modifier = Modifier.weight(1f),
                        )
                        PillButton(NavText.showAll, Icons.Filled.DoneAll) { filter = null; showMore = false }
                    }
                }
                error?.let { Text(it, color = Vela.warnText(dark), fontSize = 13.sp) }
                if (visible.isNotEmpty()) Column(Modifier.fillMaxWidth().auroraCard(KRadius.card)) {
                    val shown = if (showMore) visible else visible.take(8)
                    shown.forEachIndexed { index, d ->
                        if (index > 0) HorizontalDivider(Modifier.padding(horizontal = KSpace.md), color = Aurora.border(dark))
                        DepartureRow(d, stale = error != null, asOf = updated ?: nowMillis()) {
                            val tripId = d.tripId
                            if (tripId.isNullOrBlank()) {
                                model.notice = NavText.exactTripUnavailable
                            } else {
                                model.openTransitLine(tripId, boarding = TransitBoarding(
                                    tripId = tripId, line = d.line, directionId = d.directionId,
                                    headsign = d.headsign, routeId = d.routeId, stopId = d.stopId, stopName = place.name,
                                    depart = d.time, serviceAt = d.time, provider = d.provider, serviceDate = d.serviceDate,
                                    platform = d.platform, stopSequence = d.stopSequence,
                                    mode = d.mode, routeType = d.routeType, color = d.color, textColor = d.textColor,
                                ))
                            }
                        }
                    }
                    if (visible.size > 8) TextButton(onClick = { showMore = !showMore }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (showMore) NavText.showFewerDepartures() else NavText.showAllDepartures(visible.size))
                    }
                }
                if (nearbyHubs.isNotEmpty()) {
                    Text(NavText.pick("Blízké uzly", "Nearby hubs"), fontSize = KType.caption, color = secondaryText)
                    for (hub in nearbyHubs) {
                        TextButton(
                            onClick = { model.openTransitStopPlace(hub) },
                            contentPadding = PaddingValues(0.dp),
                        ) {
                            Text(
                                listOfNotNull(hub.name, hub.code).joinToString(" · "),
                                fontSize = KType.subheadline, color = Vela.accentText(dark),
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                val sources = b.departures.map { it.provider }.distinct()
                Text(
                    (if (error != null) NavText.lastKnownTimes else if (b.departures.any { it.realtime }) NavText.liveTimes else NavText.timetable) +
                        NavText.pick(" · ze zdroje ", " · from ") + (
                            if (sources.size <= 1) b.provider.label
                            else NavText.pick("Automaticky (", "Automatic (") + sources.joinToString(" + ") { it.label } + ")"
                        ),
                    fontSize = KType.caption, color = secondaryText,
                )
            }
            error != null -> Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(error!!, fontSize = KType.subheadline, color = secondaryText, modifier = Modifier.weight(1f))
                PillButton(NavText.retry, Icons.Filled.Refresh) {
                    error = null
                    loaded = false
                    retry++
                }
            }
            loaded -> Text(NavText.noDepartures(primary.label), fontSize = KType.subheadline, color = secondaryText)
            else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(NavText.loadingDepartures, color = secondaryText)
            }
        }
    }
}

@Composable
private fun DepartureRow(d: Transitous.Departure, stale: Boolean, asOf: Long, onClick: () -> Unit) {
    val dark = LocalDark.current
    // F2: one pure-core classification drives icon + localized label + countdown.
    val assessment = DepartureClassifier.classify(d, asOf, boardStale = stale)
    val live = assessment.isLive
    val status = NavText.departureStatus(assessment.status, assessment.delayMinutes)
    Row(Modifier.fillMaxWidth().heightIn(min = 76.dp).tap(onClick).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                LineChip(TransitLeg(false, d.mode, routeType = d.routeType, line = d.line, color = d.color, textColor = d.textColor))
                Text(d.vehicle.label, fontSize = 13.sp, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(d.headsign.ifBlank { d.line }, fontSize = 16.sp, lineHeight = 20.sp,
                fontWeight = FontWeight.SemiBold, color = primaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
            d.platform?.let { Text(NavText.platform(it), fontSize = 13.sp, color = secondaryText) }
        }
        Column(horizontalAlignment = Alignment.End, modifier = Modifier.widthIn(max = 112.dp)) {
            Text(assessment.agencyClock ?: Fmt.time(d.time), fontSize = 18.sp, fontWeight = FontWeight.Bold,
                color = if (live) Aurora.mint(dark) else primaryText)
            assessment.agencyOffsetText?.let { offset ->
                Text(offset, fontSize = 11.sp, color = secondaryText, maxLines = 1)
            }
            // Status is never color alone (A4): icon shape + text label together.
            // A scheduled-only ARRIVING row must never be tinted live-green.
            val statusColor = when (assessment.status) {
                DepartureStatus.CANCELLED, DepartureStatus.DELAYED -> Aurora.danger(dark)
                DepartureStatus.LIVE -> Aurora.mint(dark)
                DepartureStatus.ARRIVING -> if (live) Aurora.mint(dark) else primaryText
                else -> secondaryText
            }
            val statusIcon = when (assessment.status) {
                DepartureStatus.CANCELLED -> Icons.Filled.Cancel
                DepartureStatus.STALE -> Icons.Filled.History
                DepartureStatus.ARRIVING -> Icons.Filled.Timer
                DepartureStatus.DELAYED, DepartureStatus.EARLY -> Icons.Filled.Schedule
                DepartureStatus.LIVE -> Icons.Filled.FiberManualRecord
                DepartureStatus.NO_SERVICE -> Icons.Filled.Block
                DepartureStatus.SCHEDULED -> Icons.Filled.Schedule
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Icon(statusIcon, null, tint = statusColor, modifier = Modifier.size(12.dp))
                Text(status, fontSize = 13.sp, textAlign = TextAlign.End, color = statusColor)
            }
            if (!stale && !d.cancelled && assessment.minutesUntil in 0L..60L)
                Text(NavText.countdownMinutes(assessment.minutesUntil), fontSize = 12.sp, color = secondaryText)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = secondaryText, modifier = Modifier.size(18.dp))
    }
}

private fun countdown(t: Long, asOf: Long): String {
    val mins = ((t - asOf) / 60_000.0).roundToInt()
    if (mins <= 0) return "Now"
    if (mins < 60) return "$mins min"
    return Fmt.time(t)
}

@Composable
fun PhotoStrip(all: List<String>, height: Dp = 130.dp, opensViewer: Boolean = false, streetView: Place? = null, model: AppModel? = null) {
    // "Use Kite without Google": a place saved earlier still has Google's photo links; don't load them.
    val urls = if (AppSettings.noGoogle) all.filterNot(::isGooglePhoto) else all
    var viewing by remember { mutableStateOf<Int?>(null) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (streetView != null && model != null) StreetViewTile(model, streetView, height)
        urls.forEachIndexed { i, u ->
            AsyncImage(u, null, contentScale = ContentScale.Crop,
                modifier = Modifier.size(height * 1.4f, height).clip(RoundedCornerShape(10.dp)).background(secondaryText.copy(alpha = 0.15f))
                    .then(if (opensViewer) Modifier.clickable { viewing = i } else Modifier))
        }
    }
    viewing?.let { start -> PhotoViewer(urls, start) { viewing = null } }
}

fun isGooglePhoto(u: String): Boolean {
    val host = u.substringAfter("://", "").substringBefore("/").substringBefore("?").substringAfter("@").substringBefore(":").lowercase().ifEmpty { return false }
    return "google" in host || "gstatic" in host || "ggpht" in host
}

/** Google photo links carry their size ("=w408-h306-k-no"): ask for a bigger one. */
fun largePhoto(u: String): String = u.replace(Regex("=w\\d+-h\\d+"), "=w1600-h1200")

/** Photos full screen, swiped through. */
@Composable
fun PhotoViewer(urls: List<String>, start: Int, close: () -> Unit) {
    FullScreenDialog(close) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            val pager = rememberPagerState(start) { urls.size }
            HorizontalPager(pager, Modifier.fillMaxSize()) { i ->
                AsyncImage(largePhoto(urls[i]), null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            }
            Box(Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(16.dp).size(44.dp).clip(CircleShape)
                .background(Color.White.copy(alpha = 0.2f)).clickable(onClick = close), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Close, "Close", tint = Color.White)
            }
        }
    }
}

/** The first tile of a place's photos: Google Street View looking at the place. */
@Composable
fun StreetViewTile(model: AppModel, place: Place, height: Dp) {
    var pano by remember(place.id) { mutableStateOf<StreetView.Panorama?>(null) }
    var loaded by remember(place.id) { mutableStateOf(false) }
    LaunchedEffect(place.id) {
        if (!AppSettings.noGoogle) pano = runCatching { StreetView.find(place.location) }.getOrNull()
        loaded = true
        // Screenshot run only: open the viewer straight away.
        val p = pano
        if (p != null && DemoScript.step == "streetview") model.streetView = StreetViewRequest(place.name, p, Geo.bearing(p.location, place.location))
    }
    val p = pano
    if (p != null) {
        val heading = Geo.bearing(p.location, place.location)
        Box(Modifier.size(height * 1.4f, height).clip(RoundedCornerShape(10.dp))
            .clickable { model.streetView = StreetViewRequest(place.name, p, heading) }) {
            AsyncImage(StreetView.thumbnailUrl(p, heading), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().background(secondaryText.copy(alpha = 0.15f)))
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.55f))))
            Row(Modifier.align(Alignment.BottomStart).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Streetview, null, tint = Color.White, modifier = Modifier.size(16.dp))
                Text("Street View", fontSize = KType.caption, fontWeight = FontWeight.SemiBold, color = Color.White)
            }
        }
    } else if (!loaded) {
        Box(Modifier.size(height * 1.4f, height).clip(RoundedCornerShape(10.dp)).background(secondaryText.copy(alpha = 0.15f)))
    }
}

/** A transit line's badge in its own colors. A missing operator colour uses a type palette, not a guessed one. */
@Composable
fun LineChip(leg: TransitLeg) {
    val dark = LocalDark.current
    val bgHex = TransitStyle.mapColor(leg.color, leg.vehicle, dark)
    val bg = Color(0xFF000000 or bgHex)
    val fg = Color(0xFF000000 or TransitStyle.readableText(leg.textColor, bgHex))
    val edge = if (dark) Color.White.copy(alpha = 0.28f) else Color.Black.copy(alpha = 0.12f)
    Row(Modifier.heightIn(min = 22.dp).clip(RoundedCornerShape(5.dp)).background(bg)
        .border(1.dp, edge, RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Box(Modifier.size(14.dp), contentAlignment = Alignment.Center) {
            Icon(vehicleIcon(leg.vehicle), null, tint = fg, modifier = Modifier.size(12.dp))
            // A trolleybus is an electric bus: the bolt makes the type distinct without a new dependency.
            if (leg.vehicle == TransitLeg.Vehicle.TROLLEYBUS) {
                Icon(Icons.Filled.FlashOn, null, tint = fg, modifier = Modifier.size(7.dp).align(Alignment.TopEnd))
            }
        }
        Text(leg.line.ifEmpty { leg.vehicle.label }, fontSize = KType.caption, fontWeight = FontWeight.Bold, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

fun vehicleIcon(v: TransitLeg.Vehicle) = when (v) {
    TransitLeg.Vehicle.WALK -> Icons.AutoMirrored.Filled.DirectionsWalk
    TransitLeg.Vehicle.BUS -> Icons.Filled.DirectionsBus
    TransitLeg.Vehicle.TROLLEYBUS -> Icons.Filled.DirectionsBus
    TransitLeg.Vehicle.METRO -> Icons.Filled.Subway
    TransitLeg.Vehicle.TRAM -> Icons.Filled.Tram
    TransitLeg.Vehicle.TRAIN -> Icons.Filled.Train
    TransitLeg.Vehicle.FERRY -> Icons.Filled.DirectionsBoat
    TransitLeg.Vehicle.OTHER -> Icons.Filled.DirectionsTransit
}

/**
 * A place's Google reviews inside Kite (GitHub #70): stars, who, when and what they said, the ones
 * Google Maps shows first. When Google won't list them, a button opens them on Google.
 */
@Composable
fun ReviewsList(place: Place) {
    val ctx = Phone
    val dark = LocalDark.current
    // Google's list of reviews stopped answering apps (checked 2026-11-21): the one review Google
    // sends with the place, and the full list on Google's own page.
    val reviews: List<GoogleReview>? = null
    val failed = true
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        place.rating?.let { rating ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(fmt("%.1f", rating), fontSize = 40.sp, fontWeight = FontWeight.ExtraBold, color = primaryText)
                Column {
                    // The same stars as the top of the card, halves and all, so 3.4 looks the same in both places.
                    Stars(rating, 20.dp)
                    place.reviewCount?.let { Text("${LocalFormat.count(it)} reviews on Google", fontSize = KType.subheadline, color = secondaryText) }
                }
            }
        }
        val list = reviews
        if (list != null) {
            list.forEach { r ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.AccountCircle, null, tint = secondaryText, modifier = Modifier.size(30.dp))
                        Column {
                            Text(r.author, fontSize = KType.subheadline, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOfNotNull(r.rating?.let { starsText(it.toDouble()) }, r.whenText).joinToString("  "), fontSize = KType.caption, color = secondaryText)
                        }
                    }
                    Text(r.text, fontSize = KType.subheadline, color = primaryText)
                }
                HorizontalDivider()
            }
        } else if (!failed) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text("Loading reviews…", color = secondaryText)
            }
        }
        if ((failed || list?.isEmpty() == true) && place.featuredReview != null) {
            // Google only hands apps its top review now, so show that one as a proper review.
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                Icon(Icons.Filled.AccountCircle, null, tint = secondaryText, modifier = Modifier.size(30.dp))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Top review on Google", fontSize = KType.caption, fontWeight = FontWeight.SemiBold, color = secondaryText)
                    Text("“${place.featuredReview}”", fontSize = KType.subheadline, color = primaryText)
                }
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(CircleShape).background(Vela.tonal(dark))
            .clickable { ctx.open(GoogleReviews.webUrl(place)) }, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.RateReview, null, tint = Vela.onTonal(dark), modifier = Modifier.size(20.dp))
            Text(if (list?.isNotEmpty() == true) "More reviews on Google" else "Read the reviews on Google", fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold, color = Vela.onTonal(dark))
        }
    }
}

private fun starsText(rating: Double): String = (0 until 5).joinToString("") { if (rating - it >= 0.5) "★" else "☆" }

/** "tesco.com" from "https://www.tesco.com/store-locator/...?utm_source=google": the site's name, no tracking. */
fun siteName(url: String): String {
    val host = url.trim().substringAfter("://").substringBefore("/").substringBefore("?").substringBefore("#").substringAfter("@").substringBefore(":")
    return host.lowercase().removePrefix("www.").ifEmpty { url }
}
