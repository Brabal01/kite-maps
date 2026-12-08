@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.kite.ui

import kotlinx.coroutines.IO

import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.*
import app.kite.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun hex(v: Long) = Color(0xFF000000 or v)

/** The Saved page of the dock: Home and Work as big tiles, then every saved place with its own Go. */
@Composable
fun SavedPage(model: AppModel) {
    val dark = LocalDark.current
    val s = AppSettings
    var renaming by remember { mutableStateOf<Place?>(null) }
    // The cursor starts at the end of the name, ready to type (Android put it at the start).
    var newName by remember { mutableStateOf(TextFieldValue("")) }
    // Just removed: "Removed · Undo" for a few seconds, then it's gone for good.
    var undo by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    LaunchedEffect(undo) { if (undo != null) { delay(5_000); undo = null } }
    fun go(p: Place) { model.tab = AppTab.MAP; model.openDirections(p) }
    fun show(p: Place) { model.tab = AppTab.MAP; model.openSaved(p) }
    fun distance(p: Place) = model.userLatLng?.let { Fmt.distance(it.distanceTo(p.location)) }

    Box(Modifier.fillMaxSize().background(Aurora.canvas(dark))) {
        AuroraTopVeil(height = 156.dp)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 140.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            NovaBrandHeader(compact = true)
            Text("Saved places", fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, color = primaryText, modifier = Modifier.padding(horizontal = 2.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MineTile(model, Icons.Filled.Home, Vela.routeBlue, "Home", s.home, PickKind.HOME, ::go, ::distance) {
                    val was = s.home ?: return@MineTile
                    model.setHome(null); undo = "Home removed" to { model.setHome(was); model.notice = null }
                }
                MineTile(model, Icons.Filled.Work, hex(0x8B5CF6), "Work", s.work, PickKind.WORK, ::go, ::distance) {
                    val was = s.work ?: return@MineTile
                    model.setWork(null); undo = "Work removed" to { model.setWork(was); model.notice = null }
                }
            }
            s.parking?.let { car ->
                Box(Modifier.clip(RoundedCornerShape(24.dp)).background(Vela.surface(dark))) {
                    SavedRow(car, Icons.Filled.LocalParking, Vela.routeBlue, distance(car), null, ::show, ::go)
                }
            }
            if (s.saved.isEmpty()) {
                Column(Modifier.fillMaxWidth().padding(vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Outlined.BookmarkBorder, null, tint = Vela.muted(dark), modifier = Modifier.size(44.dp))
                    Text("No saved places yet", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = primaryText)
                    Text("Open any place and tap Save to keep it here.", fontSize = KType.body, color = Vela.muted(dark), textAlign = TextAlign.Center)
                }
            } else {
                Column(Modifier.clip(RoundedCornerShape(24.dp)).background(Vela.surface(dark))) {
                    s.saved.forEachIndexed { i, p ->
                        if (i > 0) HorizontalDivider(Modifier.padding(start = 78.dp))
                        SavedRow(p, Icons.Filled.Bookmark, hex(0xF59E0B), distance(p), { action ->
                            if (action == 0) { newName = TextFieldValue(p.name, TextRange(p.name.length)); renaming = p } else {
                                s.saved = s.saved.filter { it.id != p.id }
                                // Back where it was in the list.
                                undo = "Removed" to { if (s.saved.none { it.id == p.id }) s.saved = s.saved.toMutableList().apply { add(minOf(i, size), p) } }
                            }
                        }, ::show, ::go)
                    }
                }
                Text("Hold a place to rename or remove it.", fontSize = KType.subheadline, color = Vela.muted(dark), modifier = Modifier.padding(horizontal = 4.dp))
            }
            if (s.recentPlaces.isNotEmpty()) {
                Text("Recent places", fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = primaryText,
                    modifier = Modifier.padding(horizontal = 2.dp))
                Column(Modifier.clip(RoundedCornerShape(24.dp)).background(Vela.surface(dark))) {
                    s.recentPlaces.take(8).forEachIndexed { i, p ->
                        if (i > 0) HorizontalDivider(Modifier.padding(start = 78.dp))
                        SavedRow(p, Icons.Filled.Schedule, hex(0x64748B), distance(p), null, { recent ->
                            model.tab = AppTab.MAP
                            model.openSuggestion(recent)
                        }) { recent ->
                            model.tab = AppTab.MAP
                            model.openDirections(recent)
                        }
                    }
                }
            }
        }
        undo?.let { (text, restore) ->
            Row(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 92.dp).padding(horizontal = 16.dp)
                .clip(CircleShape).background(if (dark) Color(0xFFE2E8F0) else Color(0xFF1E293B)).padding(start = 20.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = if (dark) Color(0xFF0F172A) else Color.White)
                TextButton({ restore(); undo = null }) {
                    Text("Undo", fontSize = 17.sp, fontWeight = FontWeight.ExtraBold, color = if (dark) Vela.teal else Vela.tealLight)
                }
            }
        }
        KiteDock(model, Modifier.align(Alignment.BottomCenter))
    }
    renaming?.let { p ->
        AlertDialog(onDismissRequest = { renaming = null }, title = { Text("Rename") },
            text = { OutlinedTextField(newName, { newName = it }, singleLine = true, label = { Text("Name") }) },
            confirmButton = { TextButton({ s.renameSaved(p.id, newName.text); renaming = null }) { Text("Save") } },
            dismissButton = { TextButton({ renaming = null }) { Text("Cancel") } })
    }
    BackHandler { model.tab = AppTab.MAP }
}

@Composable
private fun RowScope.MineTile(model: AppModel, icon: ImageVector, color: Color, title: String, place: Place?, kind: PickKind,
                              go: (Place) -> Unit, distance: (Place) -> String?, remove: () -> Unit) {
    val dark = LocalDark.current
    var menu by remember { mutableStateOf(false) }
    Box(Modifier.weight(1f)) {
        Column(Modifier.fillMaxWidth().heightIn(min = 118.dp).clip(RoundedCornerShape(24.dp)).background(Vela.surface(dark))
            .combinedClickable(onClick = { if (place != null) go(place) else model.picking = kind }, onLongClick = { if (place != null) menu = true })
            .padding(16.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Box(Modifier.size(48.dp).clip(CircleShape).background(if (place == null) Color.Gray else color), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = Color.White, modifier = Modifier.size(24.dp))
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(title, fontSize = 21.sp, fontWeight = FontWeight.Bold, color = primaryText, modifier = Modifier.weight(1f))
                Text(place?.let(distance) ?: (if (place == null) "Set" else ""), fontSize = 16.sp, fontWeight = FontWeight.Medium, color = Vela.muted(dark))
            }
        }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem(text = { Text("Change ${title.lowercase()}") }, leadingIcon = { Icon(Icons.Filled.Edit, null) },
                onClick = { menu = false; model.picking = kind })
            // Remove straight from the hold menu, like a saved place.
            DropdownMenuItem(text = { Text("Remove ${title.lowercase()}") }, leadingIcon = { Icon(Icons.Filled.Delete, null) },
                onClick = { menu = false; remove() })
        }
    }
}

/** [edit]: 0 rename, 1 remove; null when the row can't be changed. */
@Composable
private fun SavedRow(p: Place, icon: ImageVector, color: Color, distance: String?, edit: ((Int) -> Unit)?, show: (Place) -> Unit, go: (Place) -> Unit) {
    val dark = LocalDark.current
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.fillMaxWidth().heightIn(min = 88.dp).padding(start = 14.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.weight(1f).combinedClickable(onClick = { show(p) }, onLongClick = { if (edit != null) menu = true }),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(48.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
                    Icon(icon, null, tint = Color.White, modifier = Modifier.size(24.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(p.name, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    (distance ?: p.address ?: p.category)?.let { Text(it, fontSize = 16.sp, color = Vela.muted(dark), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
            Box(Modifier.size(60.dp).clip(CircleShape).background(Vela.accent(dark)).tap { go(p) }, contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Navigation, "Go to ${p.name}", tint = Vela.onAccent(dark), modifier = Modifier.size(28.dp))
            }
        }
        if (edit != null) DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Filled.Edit, null) }, onClick = { menu = false; edit(0) })
            DropdownMenuItem(text = { Text("Remove") }, leadingIcon = { Icon(Icons.Filled.Delete, null) }, onClick = { menu = false; edit(1) })
        }
    }
}

// Settings

private enum class SettingsScreen(val title: String) {
    MENU("Settings"), DRIVING("Driving"), TRANSIT("Public transport"), CAMERAS("Cameras"), WAZE("Road alerts"),
    LIVECAMS("Live cameras"), MAP("Map"), PLACES("Home and work"), PRIVACY("Privacy"), ABOUT("About"),
    DIAGNOSTICS("Diagnostics"), CREDITS("Credits and licences");

    /** Where the back button goes. */
    val parent: SettingsScreen get() = if (this == DIAGNOSTICS || this == CREDITS) ABOUT else MENU
}

/** The Settings page of the dock: a short menu like Waze's, each row opening a page with its switches. */
@Composable
fun SettingsPage(model: AppModel) {
    val dark = LocalDark.current
    var screen by rememberSaveable { mutableStateOf(when (DemoScript.step) {
        "wazesettings" -> SettingsScreen.WAZE
        "diagnostics" -> SettingsScreen.DIAGNOSTICS
        "mapsettings" -> SettingsScreen.MAP
        else -> SettingsScreen.MENU
    }) }
    var homeSeen by remember { mutableStateOf(model.settingsHome) }
    if (model.settingsHome != homeSeen) { homeSeen = model.settingsHome; screen = SettingsScreen.MENU }
    Box(Modifier.fillMaxSize().background(Aurora.canvas(dark))) {
        AuroraTopVeil(height = 156.dp)
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            NovaBrandHeader(compact = true, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            if (screen == SettingsScreen.MENU) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 2.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircleIconButton(Icons.AutoMirrored.Filled.ArrowBack) { model.reloadRoutes(); model.tab = AppTab.MAP }
                    Text("Settings", fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, color = primaryText)
                }
            } else {
                Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 12.dp)) {
                    Row(Modifier.align(Alignment.CenterStart).clip(CircleShape).tap { screen = screen.parent }
                        .padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Aurora.accent(dark))
                        Text(screen.parent.title, fontSize = KType.body, color = Aurora.accent(dark), modifier = Modifier.padding(start = 4.dp))
                    }
                    Text(screen.title, fontSize = KType.headline, fontWeight = FontWeight.Bold, color = primaryText, modifier = Modifier.align(Alignment.Center))
                }
            }
            AnimatedContent(screen, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "settings") { sc ->
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 120.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (sc) {
                        SettingsScreen.MENU -> SettingsMenu { screen = it }
                        SettingsScreen.DRIVING -> DrivingSettings()
                        SettingsScreen.TRANSIT -> PublicTransportSettings()
                        SettingsScreen.CAMERAS -> CameraSettings()
                        SettingsScreen.WAZE -> WazeSettings()
                        SettingsScreen.LIVECAMS -> LiveCamSettings()
                        SettingsScreen.MAP -> MapSettings()
                        SettingsScreen.PLACES -> PlacesSettings(model)
                        SettingsScreen.PRIVACY -> PrivacySettings()
                        SettingsScreen.ABOUT -> AboutSettings({ screen = SettingsScreen.DIAGNOSTICS }, { screen = SettingsScreen.CREDITS })
                        SettingsScreen.CREDITS -> CreditsSettings()
                        SettingsScreen.DIAGNOSTICS -> DiagnosticsSettings(model)
                    }
                }
            }
        }
        KiteDock(model, Modifier.align(Alignment.BottomCenter))
    }
    BackHandler { if (screen != SettingsScreen.MENU) screen = screen.parent else { model.reloadRoutes(); model.tab = AppTab.MAP } }
}

/** Aurora translucent grouped settings card matching Reference R07. */
@Composable
fun SettingsGroup(header: String? = null, footer: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val dark = LocalDark.current
    Column(Modifier.padding(top = 10.dp)) {
        if (header != null) Text(
            header.uppercase(),
            fontSize = KType.caption,
            fontWeight = FontWeight.Bold,
            color = if (dark) Aurora.mintDark else Aurora.lightAccent,
            modifier = Modifier.padding(start = 14.dp, bottom = 6.dp),
        )
        Column(Modifier.fillMaxWidth().auroraCard(RoundedCornerShape(20.dp))) { content() }
        if (footer != null) Text(footer, fontSize = KType.caption, color = secondaryText, modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 6.dp))
    }
}

/** A settings row's name with a small coloured icon in front. */
@Composable
fun SettingLabel(title: String, icon: ImageVector?, color: Long, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (icon != null) Box(Modifier.size(29.dp).clip(RoundedCornerShape(7.dp)).background(hex(color)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(18.dp))
        }
        Text(title, fontSize = KType.body, color = primaryText)
    }
}

@Composable
fun ToggleRow(title: String, icon: ImageVector?, color: Long, on: Boolean, enabled: Boolean = true, leading: (@Composable () -> Unit)? = null, set: (Boolean) -> Unit) {
    val dark = LocalDark.current
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).tap { if (enabled) set(!on) }.padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (leading != null) { leading(); Spacer(Modifier.width(10.dp)); Text(title, fontSize = KType.body, color = primaryText, modifier = Modifier.weight(1f)) }
        else SettingLabel(title, icon, color, Modifier.weight(1f))
        Switch(
            checked = on,
            onCheckedChange = { if (enabled) set(it) },
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedTrackColor = if (dark) Aurora.mintBright else Aurora.lightAccent,
                checkedThumbColor = Color.White,
                uncheckedTrackColor = if (dark) Color(0xFF283E61) else Color(0xFFD9DFF0),
                uncheckedThumbColor = Color.White,
                uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

@Composable
fun <T> PickRow(title: String, icon: ImageVector?, color: Long, value: T, options: List<T>, label: (T) -> String, set: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).tap { open = true }.padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        SettingLabel(title, icon, color, Modifier.weight(1f))
        // The menu hangs off the value on the right, where the finger is, not the far left.
        Box {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label(value), fontSize = KType.body, color = secondaryText)
                Icon(Icons.Filled.UnfoldMore, null, tint = secondaryText, modifier = Modifier.size(18.dp))
            }
            DropdownMenu(open, { open = false }) {
                options.forEach { o ->
                    DropdownMenuItem(text = { Text(label(o)) }, trailingIcon = { if (o == value) Icon(Icons.Filled.Check, null) }, onClick = { set(o); open = false })
                }
            }
        }
    }
}

@Composable
private fun RowDivider() = HorizontalDivider(Modifier.padding(start = 55.dp))

@Composable
private fun SettingsMenu(open: (SettingsScreen) -> Unit) {
    val s = AppSettings
    @Composable
    fun item(sc: SettingsScreen, detail: String?, value: String?, icon: ImageVector, color: Long, last: Boolean = false) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).tap { open(sc) }.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(36.dp).clip(RoundedCornerShape(9.dp)).background(hex(color)), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = Color.White, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(sc.title, fontSize = KType.body, fontWeight = FontWeight.Bold, color = primaryText)
                if (detail != null) Text(detail, fontSize = KType.subheadline, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (value != null) Text(value, fontSize = KType.subheadline, color = secondaryText)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = secondaryText)
        }
        if (!last) HorizontalDivider(Modifier.padding(start = 64.dp))
    }
    // Things for the drive first, the app's own bits after.
    SettingsGroup("While driving") {
        item(SettingsScreen.DRIVING, "Routes, tolls, clean air", null, Icons.Filled.DirectionsCar, 0x0F766E)
        item(SettingsScreen.TRANSIT, "Czech source, live vehicles", s.transitSource.label, Icons.Filled.Tram, 0x12B5A5)
        item(SettingsScreen.CAMERAS, "Warnings and map", null, Icons.Filled.PhotoCamera, 0xDC2626)
        item(SettingsScreen.WAZE, if (WazeAlert.Kind.POLICE in Waze.shares) "Police, crashes" else "Closures, aircraft",
            if (s.wazeOn) "On" else "Off", Icons.Filled.Warning, 0x7C3AED)
        item(SettingsScreen.LIVECAMS, "Road photos", if (s.liveCams) "On" else "Off", Icons.Filled.Videocam, 0x0284C7, last = true)
    }
    SettingsGroup("The app") {
        item(SettingsScreen.MAP, "Theme, units, zoom", null, Icons.Filled.Map, 0x334155)
        item(SettingsScreen.PLACES, null, null, Icons.Filled.Home, 0x16A34A)
        item(SettingsScreen.PRIVACY, null, if (s.noGoogle) "No Google" else null, Icons.Filled.Lock, 0x475569)
        item(SettingsScreen.ABOUT, Phone.appVersion.substringBefore(" ("), null, Icons.Filled.Info, 0x64748B, last = true)
    }
}

@Composable
private fun DrivingSettings() {
    val s = AppSettings
    SettingsGroup {
        PickRow("Default travel mode", Icons.Filled.DirectionsCar, 0x2563EB, s.defaultMode, TravelMode.entries.toList(), { it.label }) { s.defaultMode = it }
    }
    SettingsGroup("Routes") {
        ToggleRow("Avoid tolls", Icons.Filled.Toll, 0xF59E0B, s.avoidTolls) { s.avoidTolls = it }
        RowDivider()
        ToggleRow("Avoid ${Fmt.motorways}", Icons.Filled.AddRoad, 0x1D4ED8, s.avoidHighways) { s.avoidHighways = it }
        RowDivider()
        ToggleRow("My car meets clean air zone rules", Icons.Filled.Eco, 0x16A34A, s.cleanCar) { s.cleanCar = it }
    }
    SettingsGroup(
        header = "Route provider",
        footer = "Automatic keeps the existing Valhalla-first path, then Kite's OSRM/Google route. Apple Maps is an explicit " +
            "choice: its geometry, steps, distance and duration all come from the same MKDirections result. Unsupported " +
            "profiles or avoid options show a clear error instead of mixing another provider's data. The route card names the source.",
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingLabel("Plan routes with", Icons.Filled.AltRoute, 0x007AFF)
            val choices = RouterChoice.entries.filter {
                it != RouterChoice.APPLE || NativeRouteProviders.appleAvailable(TravelMode.DRIVE)
            }
            Segmented(choices, s.routeProvider, { it.label }) { s.routeProvider = it }
        }
    }
    SettingsGroup(footer = "With Kite open and no route, the driving view comes up by itself once you're going faster than about 15 mph, " +
        "with cameras, the speed limit and the road's name. It goes back to the map after a couple of minutes parked. " +
        "Turn this off if you're often a passenger.") {
        ToggleRow("Driving view when I set off", Icons.Filled.DirectionsCar, 0x0F766E, s.autoDrive) { s.autoDrive = it }
    }
    SettingsGroup("Voice") {
        ToggleRow("Voice guidance", Icons.AutoMirrored.Filled.VolumeUp, 0x0F766E, s.voice) {
            // Switched here it means everything or nothing: "Alerts only" is the drive screen's button.
            s.voice = it; s.voiceAlertsOnly = false
        }
    }
}

@Composable
private fun PublicTransportSettings() {
    val s = AppSettings
    SettingsGroup(
        header = "Source in Czechia",
        footer = "A to B planning stays with Transitous in both choices; Oběhy has no public A→B planner. " +
            "In Czechia, Oběhy supplies stop boards, whole service detail, exact trip enrichment and live vehicle positions. " +
            "Outside Czechia Transitous remains the source. Every board and trip says which source answered.",
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingLabel("Czech public transport", Icons.Filled.Tram, 0x12B5A5)
            Segmented(TransitProvider.entries.toList(), s.transitSource, { it.label }) { s.transitSource = it }
            Text(
                if (s.transitSource == TransitProvider.OBEHY)
                    "Oběhy: Czech stops, departure boards, whole trips and live vehicles. Planner: Transitous."
                else
                    "Transitous: Europe-wide planning and boards where its feed has them. No live vehicle positions are published there.",
                fontSize = KType.caption, color = secondaryText,
            )
        }
    }
    SettingsGroup(
        header = "Map layers",
        footer = "The three switches are independent in Layers: lines, stops and live vehicles. " +
            "Stops ask only at a city zoom and live vehicles only at a usable map cell; a valid empty cell says so instead of pretending the feed failed.",
    ) {
        ToggleRow("Transit lines", Icons.Filled.Tram, 0x12B5A5, s.transitLines) { s.transitLines = it }
        RowDivider()
        ToggleRow("Transit stops", Icons.Filled.Place, 0x0F766E, s.transitStops) { s.transitStops = it }
        RowDivider()
        ToggleRow("Live transit vehicles", Icons.Filled.DirectionsBus, 0x0284C7, s.transitVehicles) { s.transitVehicles = it }
    }
}

@Composable
private fun CameraSettings() {
    val s = AppSettings
    SettingsGroup("Warnings") {
        ToggleRow("Say when a speed camera is ahead", Icons.Filled.RecordVoiceOver, 0xDC2626, s.cameraWarnings) { s.cameraWarnings = it }
        RowDivider()
        ToggleRow("Say when I'm over the speed limit", Icons.Filled.Speed, 0xEA580C, s.speedingAlert) { s.speedingAlert = it }
    }
    SettingsGroup("Show on the map and route", "Camera locations come from OpenStreetMap, and speed cameras from Waze's map too while Road alerts are on. General surveillance cameras are not necessarily plate readers and are shown only on the map. Some countries, like France and Germany, don't allow warnings of speed cameras, so check before you turn the voice on there.") {
        ToggleRow("Speed cameras", Icons.Filled.PhotoCamera, 0xDC2626, s.speedCameras) { s.speedCameras = it }
        RowDivider()
        ToggleRow("Surveillance cameras", Icons.Filled.Videocam, 0x16A34A, s.surveillanceCameras) { s.surveillanceCameras = it }
        RowDivider()
        ToggleRow(if (Fmt.yards) "Number plate cameras" else "License plate cameras", Icons.Filled.Pin, 0x6B7280, s.plateCameras) { s.plateCameras = it }
    }
}

/** Settings › Live cameras: the camera dots on the map, which kinds, and the row on a route. */
@Composable
private fun LiveCamSettings() {
    val s = AppSettings
    SettingsGroup(footer = "See the latest photo from traffic cameras and webcams: tap a camera on the map, or look at the ones on your route before you go. Never shown while you're driving.") {
        ToggleRow("Live cameras", Icons.Filled.Videocam, 0x0284C7, s.liveCams) { s.liveCams = it }
    }
    if (s.liveCams) {
        SettingsGroup("Show", if (WindyKey.present)
            "Road cameras: National Highways, Transport for London, Traffic Scotland, Traffic Wales and TrafficWatch NI, listed by OpenHighways. Webcams: Windy.com, worldwide."
        else "Road cameras: National Highways, Transport for London, Traffic Scotland, Traffic Wales and TrafficWatch NI, listed by OpenHighways. Scenic webcams aren't set up in this version of Kite yet.") {
            ToggleRow("Road cameras (UK)", Icons.Filled.DirectionsCar, 0x0284C7, s.liveRoadCams) { s.liveRoadCams = it }
            RowDivider()
            ToggleRow("Scenic webcams", Icons.Filled.Landscape, 0x7C3AED, s.liveWebcams && WindyKey.present, enabled = WindyKey.present) { s.liveWebcams = it }
            RowDivider()
            ToggleRow("Cameras on your route", Icons.Filled.Directions, 0x0F766E, s.liveCamsOnRoute) { s.liveCamsOnRoute = it }
        }
        LiveCamStore.status?.let { st ->
            SettingsGroup {
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Camera list", fontSize = KType.body, color = primaryText, modifier = Modifier.weight(1f))
                    Text(st, fontSize = KType.body, color = secondaryText)
                }
            }
        }
    }
}

@Composable
private fun MapSettings() {
    val s = AppSettings
    if (appleMapsAvailable) {
        SettingsGroup(
            header = "Map renderer",
            footer = "Apple Maps renders the native iOS MKMapView basemap, satellite/hybrid imagery and attribution. Switch to MapLibre at any time without losing your active selection, route or navigation.",
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingLabel("Map engine", Icons.Filled.Layers, 0x0055FF)
                Segmented(MapEngineKind.entries.toList(), s.mapEngine, { it.label }) { s.mapEngine = it }
            }
        }
    }
    val googleReady = googlePlacesMapLayerAvailable
    SettingsGroup(
        header = "Places on the map",
        footer = when {
            s.mapEngine == MapEngineKind.MAPLIBRE ->
                "MapLibre draws its own OpenStreetMap places. Apple Places applies to the Apple Map renderer; your choice is kept when you switch back. Search, saved places, cameras and alerts keep their own source."
            s.mapPlaces == MapPlaces.GOOGLE && !googleReady ->
                "Google search keeps working with its configured key, but this build does not link an authorised Places UI Kit marker layer. The official GMSMarker UI is not an MKMapView marker source, and no Google Cloud map-layer authorization is configured here. Google therefore remains only a saved preference; Apple's real places stay visible and clickable. Search, saved places, cameras, alerts, transit and routes are unchanged."
            s.mapPlaces == MapPlaces.GOOGLE ->
                "Authorised Google Places are shown on the Apple map with Google attribution. Apple's own passive POIs are hidden; search, saved places, cameras and alerts keep their own source."
            else ->
                "Apple's own points of interest are shown on the Apple map and can be tapped for their real Apple Maps detail. Google Places search is unaffected. On MapLibre, places come from OpenStreetMap."
        },
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingLabel("Places on the map", Icons.Filled.Place, 0x16A34A)
            Segmented(MapPlaces.entries.toList(), s.mapPlaces, { it.label }) { s.mapPlaces = it }
            if (s.mapPlaces == MapPlaces.GOOGLE && !googleReady) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                    Icon(Icons.Filled.Info, null, tint = secondaryText, modifier = Modifier.size(18.dp))
                    Text(
                        "Google Places map layer unavailable in this build" +
                            if (googlePlacesApiKey != null) " (a search key is configured, but a key alone does not authorise or implement a map layer)." else " (no Places API key is configured).",
                        fontSize = KType.subheadline, color = secondaryText,
                    )
                }
            }
        }
    }
    SettingsGroup("Appearance & units") {
        PickRow("Theme", Icons.Filled.Contrast, 0x4438FF, s.theme, ThemeMode.entries.toList(), { it.label }) { s.theme = it }
        RowDivider()
        ToggleRow("Satellite / Hybrid map", Icons.Filled.Public, 0x0284C7, s.satellite) { s.satellite = it }
        RowDivider()
        PickRow("Distance units", Icons.Filled.Straighten, 0x0891B2, s.units, UnitsMode.entries.toList(), { it.label }) { s.units = it }
        RowDivider()
        ToggleRow("Parking button on the map", Icons.Filled.LocalParking, 0x2563EB, s.parkingButton) { s.parkingButton = it }
    }
    SettingsGroup(header = "While driving",
        footer = "Kite still zooms in for turns and out on long roads. Closer shows the streets bigger; Wider shows more road ahead. Normal is how Kite has always been.") {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingLabel("Map zoom while driving", Icons.Filled.ZoomIn, 0x0F766E)
            Segmented(MapZoom.entries.toList(), s.mapZoom, { it.title }) { s.mapZoom = it }
        }
    }
}

/** A row of choices like the iPhone's segmented control: the picked one lifted on a white tile. */
@Composable
fun <T> Segmented(options: List<T>, value: T, label: (T) -> String, set: (T) -> Unit) {
    val dark = LocalDark.current
    Row(Modifier.fillMaxWidth().height(36.dp).clip(RoundedCornerShape(10.dp)).background(Vela.chip(dark)).padding(2.dp)) {
        options.forEach { o ->
            val on = o == value
            Box(Modifier.weight(1f).fillMaxHeight().then(if (on) Modifier.shadow(1.dp, RoundedCornerShape(8.dp)) else Modifier)
                .clip(RoundedCornerShape(8.dp)).background(if (on) Vela.surface(dark) else Color.Transparent).tap { set(o) }
                .semantics { selected = on; contentDescription = label(o) },
                contentAlignment = Alignment.Center) {
                Text(label(o), fontSize = 15.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, color = primaryText)
            }
        }
    }
}

@Composable
private fun PlacesSettings(model: AppModel) {
    val s = AppSettings
    SettingsGroup {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).tap { model.picking = PickKind.HOME }.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            SettingLabel("Home", Icons.Filled.Home, 0x16A34A, Modifier.weight(1f))
            Text(s.home?.name ?: "Set", color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp))
        }
        RowDivider()
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).tap { model.picking = PickKind.WORK }.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            SettingLabel("Work", Icons.Filled.Work, 0x9333EA, Modifier.weight(1f))
            Text(s.work?.name ?: "Set", color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp))
        }
    }
}

@Composable
private fun PrivacySettings() {
    val s = AppSettings
    val hasPlacesKey = googlePlacesApiKey != null
    val mapLayerReady = googlePlacesMapLayerAvailable
    SettingsGroup(
        header = "Search & Places source",
        footer = if (hasPlacesKey)
            "Google Places API key detected in app configuration. Open-data fallback (OpenStreetMap/Photon) remains available whenever needed."
        else
            "Off (default): uses Kite's built-in Google search, photos and ratings with automatic OpenStreetMap/Photon fallback. On: strictly OpenStreetMap open data only. Official iOS Places UI Kit requires a Google Cloud project + GOOGLE_PLACES_API_KEY and a linked, authorised marker layer; a key alone is not enough.",
    ) {
        ToggleRow("Use open data only (without Google)", Icons.Filled.Lock, 0x475569, s.noGoogle) { s.noGoogle = it }
        RowDivider()
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            SettingLabel("Official Places UI Kit", Icons.Filled.Place, 0x0055FF, Modifier.weight(1f))
            Text(
                when {
                    mapLayerReady -> "Layer ready"
                    hasPlacesKey -> "Key only · layer unavailable"
                    else -> "Not configured"
                },
                fontSize = KType.subheadline,
                fontWeight = FontWeight.SemiBold,
                color = if (mapLayerReady) Aurora.mint(LocalDark.current) else secondaryText,
            )
        }
    }
}

@Composable
private fun AboutSettings(openDiagnostics: () -> Unit, openCredits: () -> Unit) {
    val dark = LocalDark.current
    @Composable
    fun next(title: String, icon: ImageVector, color: Long, go: () -> Unit) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).tap(go).padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            SettingLabel(title, icon, color, Modifier.weight(1f))
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = secondaryText)
        }
    }
    SettingsGroup {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp)) {
            Text("Version", fontSize = KType.body, color = primaryText, modifier = Modifier.weight(1f))
            Text(Phone.appVersion.substringBefore(" ("), color = secondaryText)
        }
        HorizontalDivider()
        Text("Kite Maps on GitHub", fontSize = KType.body, color = Vela.accentText(dark),
            modifier = Modifier.fillMaxWidth().tap { Phone.open("https://github.com/matteofx1/kite-maps") }.padding(horizontal = 14.dp, vertical = 14.dp))
    }
    SettingsGroup(footer = "Diagnostics makes a small file to send with a bug report.") {
        next("Share diagnostics", Icons.Filled.BugReport, 0x64748B, openDiagnostics)
        RowDivider()
        next("Credits and licences", Icons.Filled.Info, 0x475569, openCredits)
    }
}

/** Settings › About › Credits and licences: who Kite's maps, data and code come from. */
@Composable
private fun CreditsSettings() {
    val dark = LocalDark.current
    @Composable
    fun link(text: String, url: String) {
        Text(text, fontSize = KType.body, color = Vela.accentText(dark), modifier = Modifier.fillMaxWidth().tap { Phone.open(url) }.padding(horizontal = 14.dp, vertical = 14.dp))
    }
    SettingsGroup("Maps and data") {
        Text("Native iOS basemap © Apple MapKit. Open map © OpenFreeMap, OpenMapTiles, OpenStreetMap contributors. Routing © FOSSGIS OSRM. Transit planning © Transitous; Czech stops, boards, trips and live vehicles © Oběhy. Imagery © Esri.",
            fontSize = KType.subheadline, color = primaryText, modifier = Modifier.padding(14.dp))
        HorizontalDivider()
        link("UK road camera list from OpenHighways (MIT)", "https://github.com/JamesDillonDev/openhighways")
        HorizontalDivider()
        link("Webcams provided by Windy.com", "https://www.windy.com/webcams")
    }
    SettingsGroup("Code", footer = "Kite is free software under the GPL-3.0.") {
        link("Live Waze reports the way SABRE Plus gets them (MIT)", "https://github.com/nicglazkov/highway-radar-sabre-plus")
        HorizontalDivider()
        link("Ideas from Ausbloke's Kite fork", "https://github.com/NotDiscordOfficial/kite-maps")
        HorizontalDivider()
        link("Google search and route reading built on Vela Maps (GPL-3.0)", "https://github.com/PimpinPumpkin/Vela")
    }
}

/** Is Waze answering? Two coloured lines, shown on Settings › About › Diagnostics. */
@Composable
fun WazeConnectionGroup() {
    fun whenText(at: Long): String { val m = ((nowMillis() - at) / 60_000).toInt(); return if (m < 1) "just now" else "$m min ago" }
    val connection: Pair<String, Color> = Waze.lastStatus?.let { st ->
        val w = whenText(st.atMillis)
        when (st.code) {
            200 -> "Closures working: ${st.count} reports, $w" to hex(0x188038)
            0 -> "Closures: no connection ($w)" to hex(0xF59E0B)
            401, 403 -> "Closures: Waze turned Kite away ($w). It may work again later." to Color.Red
            -1 -> "Closures: Waze sent something Kite can't read ($w)" to Color.Red
            else -> "Closures: Waze error ${st.code} ($w)" to hex(0xF59E0B)
        }
    } ?: ("Closures: checked once you open the map at city zoom" to Color.Gray)
    val live: Pair<String, Color> = WazeLive.lastStatus?.let { st ->
        val w = whenText(st.atMillis)
        when (st.code) {
            200 -> "Driver reports working: ${st.summary}, $w" to hex(0x188038)
            0 -> "Driver reports: no connection ($w)" to hex(0xF59E0B)
            401 -> "Driver reports: Waze turned Kite away ($w). It may work again later." to Color.Red
            440 -> "Driver reports: reconnecting to Waze ($w)" to hex(0xF59E0B)
            -1 -> "Driver reports: Waze sent something Kite can't read ($w)" to Color.Red
            else -> "Driver reports: Waze error ${st.code} ($w)" to hex(0xF59E0B)
        }
    } ?: ("Driver reports: checked once you open the map at city zoom" to Color.Gray)
    // What the hidden live map page saw, to send to whoever looks into it.
    SettingsGroup("Waze connection", footer = Waze.lastStatus?.takeIf { it.code != 200 }?.let { "Details: " + WazeWeb.note }) {
        for ((text, color) in listOf(connection, live)) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(color))
                Text(text, fontSize = KType.subheadline, color = primaryText)
            }
        }
        Waze.lastStatus?.takeIf { it.code == 200 }?.let { st ->
            // What Waze actually sent, so it's easy to see if a kind has gone missing.
            Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                Text("Closures, last answer", fontSize = KType.subheadline, color = primaryText, modifier = Modifier.weight(1f))
                Text(st.summary, fontSize = KType.subheadline, color = secondaryText)
            }
        }
    }
}

/** Settings › Road alerts: which live Waze reports to show and warn about, the police heat map and police aircraft. */
@Composable
private fun WazeSettings() {
    val s = AppSettings
    var remembered by remember { mutableIntStateOf(WazeHistory.all.size) }
    var confirmClear by remember { mutableStateOf(false) }
    val kinds = listOf(
        WazeAlert.Kind.POLICE to "Police and mobile speed traps", WazeAlert.Kind.ACCIDENT to "Crashes",
        WazeAlert.Kind.HAZARD to "Hazards (stopped cars, objects, potholes)", WazeAlert.Kind.WEATHER to "Weather (fog, ice, flooding)",
        WazeAlert.Kind.ROADWORKS to "Roadworks", WazeAlert.Kind.CLOSURE to "Road closures", WazeAlert.Kind.JAM to "Traffic jams reported by drivers",
    )
    val ages = listOf(30 to "30 minutes", 60 to "1 hour", 120 to "2 hours", 240 to "4 hours", 0 to "Keep them all")
    SettingsGroup(footer = if (s.noGoogle) "Off while \"Use Kite without Google\" is on, since Waze belongs to Google."
        else "Kite asks Waze for drivers' reports the way the Waze app does, for the map on screen and along your route, with an anonymous account Waze makes for it (no name, email or phone). Closures also come from the Waze live map. Waze sees roughly where you are, anonymously. It doesn't allow other apps to do this, so it may stop working one day.") {
        ToggleRow("Use Waze reports", null, 0, s.waze, enabled = !s.noGoogle) { s.waze = it }
    }
    if (s.wazeOn) {
        SettingsGroup("Show and warn about") {
            // Only what Waze still shares: no switches that can't do anything.
            kinds.filter { it.first in Waze.shares }.forEachIndexed { i, (k, label) ->
                if (i > 0) HorizontalDivider(Modifier.padding(start = 50.dp))
                ToggleRow(label, null, 0, k in s.wazeKinds, leading = { WazeBadge(k, 26.dp) }) { on ->
                    s.wazeKinds = if (on) s.wazeKinds + k else s.wazeKinds - k
                }
            }
        }
        SettingsGroup("Alerts", "While navigating, a card pops up for reports on your route, only ones made by drivers going your way.") {
            ToggleRow("Show reports on the map", null, 0, s.wazeOnMap) { s.wazeOnMap = it }
            HorizontalDivider()
            ToggleRow("Chime and say them while navigating", null, 0, s.wazeVoice) { s.wazeVoice = it }
            HorizontalDivider()
            PickRow("Ignore reports older than", null, 0, s.wazeMaxAge, ages.map { it.first }, { v -> ages.first { it.first == v }.second }) { s.wazeMaxAge = it }
        }
        if (WazeAlert.Kind.POLICE in Waze.shares) {
            SettingsGroup(footer = "Heat map: where police get reported most, across the whole UK, from Highway Radar's own map (built from its drivers' reports; it may stop working one day). Risk score: low, medium or high for the road ahead (counting reports made at this time of day most), from the Waze reports Kite remembers on this phone, for 90 days and never anywhere else.") {
                ToggleRow("Police heat map", null, 0, s.wazeHeatmap) { s.wazeHeatmap = it }
                HorizontalDivider()
                ToggleRow("Police risk score while driving", null, 0, s.policeRisk) { s.policeRisk = it }
                HorizontalDivider()
                Row(Modifier.padding(horizontal = 14.dp, vertical = 14.dp)) {
                    Text("Police reports remembered", fontSize = KType.body, color = primaryText, modifier = Modifier.weight(1f))
                    Text("$remembered", color = secondaryText)
                }
                if (remembered > 0) {
                    HorizontalDivider()
                    Text("Forget them all", fontSize = KType.body, color = Vela.closed, modifier = Modifier.fillMaxWidth().tap { confirmClear = true }.padding(14.dp))
                }
            }
        }
    }
    SettingsGroup("Aircraft", "While navigating, warns when a police aircraft is within about 10 km, from open flight tracking (adsb.lol), not Waze. It spots them by their police callsign (like NPAS in the UK), and some don't broadcast at all, so no warning doesn't mean the sky is clear.") {
        ToggleRow("Police planes and helicopters", null, 0, s.policeAircraft) { s.policeAircraft = it }
    }
    if (confirmClear) {
        AlertDialog(onDismissRequest = { confirmClear = false },
            text = { Text("Forget the $remembered police reports Kite remembered? The risk score starts again from nothing.") },
            confirmButton = { TextButton({ WazeHistory.clear(); remembered = 0; confirmClear = false }) { Text("Forget them", color = Vela.closed) } },
            dismissButton = { TextButton({ confirmClear = false }) { Text("Cancel") } })
    }
}

// Layers

@Composable
fun LayersSheet(
    model: AppModel,
    liveCount: Int? = null,
    zoom: Double? = null,
    transitNote: String? = null,
    close: () -> Unit,
) {
    val s = AppSettings
    val dark = LocalDark.current
    var transitExpanded by rememberSaveable { mutableStateOf(s.transitLines) }
    val selectedModes = s.transitFilterModes
    val liveStatus = when {
        !s.transitVehicles -> "Off"
        s.transitSource != TransitProvider.OBEHY -> "Needs Oběhy"
        zoom != null && zoom < 10 -> "Zoom in"
        transitNote != null -> transitNote
        else -> "On"
    }
    val lineStatus = when {
        !s.transitLines -> "Off"
        zoom != null && zoom < 10 -> "Zoom in"
        selectedModes.isEmpty() -> "All modes"
        else -> selectedModes.size.toString() + " modes"
    }
    ModalBottomSheet(onDismissRequest = close, containerColor = Vela.sheet(dark), dragHandle = null) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Map layers", fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, color = primaryText)
                    Text("Basemap, map display and live data", fontSize = KType.caption, color = secondaryText)
                }
                CircleIconButton(Icons.Filled.Close, onClick = close)
            }
            if (appleMapsAvailable) {
                Text("Map renderer", fontSize = KType.subheadline, fontWeight = FontWeight.SemiBold, color = secondaryText)
                Segmented(MapEngineKind.entries.toList(), s.mapEngine, { it.label }) { s.mapEngine = it }
            }
            Text("Basemap", fontSize = KType.subheadline, fontWeight = FontWeight.SemiBold, color = secondaryText)
            val base = BasemapChoice.of(s.satellite)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(1f)) {
                    LayerTile(BasemapChoice.DEFAULT.label, base == BasemapChoice.DEFAULT,
                        { Icon(Icons.Outlined.Map, null, tint = primaryText, modifier = Modifier.size(28.dp)) }) {
                        s.satellite = BasemapChoice.DEFAULT.satellite
                    }
                }
                Box(Modifier.weight(1f)) {
                    LayerTile(BasemapChoice.SATELLITE.label, base == BasemapChoice.SATELLITE,
                        { Icon(Icons.Filled.Public, null, tint = primaryText, modifier = Modifier.size(28.dp)) }) {
                        s.satellite = BasemapChoice.SATELLITE.satellite
                    }
                }
            }
            Text("Display", fontSize = KType.subheadline, fontWeight = FontWeight.SemiBold, color = secondaryText)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(1f)) {
                    LayerTile("3D view", model.browseLook == MapLook.TILTED,
                        { Icon(Icons.Filled.Layers, null, tint = primaryText, modifier = Modifier.size(28.dp)) }) {
                        model.setBrowseLook(if (model.browseLook == MapLook.TILTED) MapLook.FLAT else MapLook.TILTED)
                    }
                }
                Box(Modifier.weight(1f)) {
                    LayerTile("Terrain", s.terrain, { Icon(Icons.Filled.Terrain, null, tint = primaryText, modifier = Modifier.size(28.dp)) }) {
                        s.terrain = !s.terrain
                    }
                }
            }
            Text("Data layers", fontSize = KType.subheadline, fontWeight = FontWeight.SemiBold, color = secondaryText)
            DataLayerRow("Traffic", when {
                !s.traffic -> "Off"
                s.noGoogle -> "Open data only"
                else -> "On"
            }, Icons.Filled.Traffic, 0xF59E0B, s.traffic) { s.traffic = it }
            DataLayerRow("Speed cameras", when {
                !s.speedCameras -> "Off"
                zoom != null && zoom < 12 -> "Zoom in"
                else -> "On"
            }, Icons.Filled.PhotoCamera, 0xDC2626, s.speedCameras) { s.speedCameras = it }
            DataLayerRow("Plate cameras", when {
                !s.plateCameras -> "Off"
                zoom != null && zoom < 12 -> "Zoom in"
                else -> "On"
            }, Icons.Filled.PhotoCamera, 0x7B1FA2, s.plateCameras) { s.plateCameras = it }
            DataLayerRow("Surveillance", when {
                !s.surveillanceCameras -> "Off"
                zoom != null && zoom < 12 -> "Zoom in"
                else -> "On"
            }, Icons.Filled.Videocam, 0x0284C7, s.surveillanceCameras) { s.surveillanceCameras = it }
            DataLayerRow("Live cameras", when {
                !s.liveCams -> "Off"
                zoom != null && zoom < 13 -> "Zoom in"
                else -> "On"
            }, Icons.Filled.Videocam, 0x0369A1, s.liveCams && (s.liveRoadCams || s.showsWebcams)) {
                if (it) { s.liveCams = true; s.liveRoadCams = true; s.liveWebcams = true }
                else s.liveCams = false
            }
            DataLayerRow("Road alerts", if (s.wazeOn && s.wazeOnMap) "On" else "Off",
                Icons.Filled.Warning, 0x7C3AED, s.wazeOn && s.wazeOnMap) {
                if (it) { s.waze = true; s.wazeOnMap = true } else s.wazeOnMap = false
            }
            if (WazeAlert.Kind.POLICE in Waze.shares) {
                DataLayerRow("Police heat map", if (s.wazeOn && s.wazeHeatmap) "On" else "Off",
                    Icons.Filled.LocalFireDepartment, 0xEA580C, s.wazeOn && s.wazeHeatmap) {
                    if (it) { s.waze = true; s.wazeHeatmap = true } else s.wazeHeatmap = false
                }
            }

            // One MHD row, expandable to the three independent provider layers.
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Vela.chip(dark))
                    .tap {
                        transitExpanded = !transitExpanded
                        if (transitExpanded && s.transitLines) model.transitFilterOpen = true
                    }
                    .semantics {
                        contentDescription = if (transitExpanded) "Collapse MHD / Transit layers" else "Expand MHD / Transit layers"
                    }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                LayerIcon(Icons.Filled.Tram, 0x12B5A5)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("MHD / Transit", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = primaryText)
                    Text(
                        listOf("Lines " + if (s.transitLines) "on" else "off",
                            "Live " + if (s.transitVehicles) "on" else "off",
                            "Stops " + if (s.transitStops) "on" else "off").joinToString(" · "),
                        fontSize = KType.caption, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    if (transitExpanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    if (transitExpanded) "Collapse transit layers" else "Expand transit layers",
                    tint = secondaryText, modifier = Modifier.size(24.dp),
                )
            }
            if (transitExpanded) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TransitToggleCard("Lines", lineStatus, Icons.Filled.Tram, 0x12B5A5, s.transitLines, Modifier.weight(1f)) {
                        s.transitLines = it
                        if (it) model.transitFilterOpen = true
                    }
                    TransitToggleCard("Live positions", liveStatus, Icons.Filled.DirectionsBus, 0x0284C7, s.transitVehicles, Modifier.weight(1f)) {
                        s.transitVehicles = it
                    }
                    TransitToggleCard("Stops", when {
                        !s.transitStops && s.transitLines && selectedModes.isNotEmpty() && zoom != null && zoom < 14 ->
                            "Lines need zoom 14"
                        !s.transitStops -> "Off"
                        zoom != null && zoom < 14 -> "Zoom in"
                        else -> "On"
                    }, Icons.Filled.Place, 0x0F766E, s.transitStops, Modifier.weight(1f)) {
                        s.transitStops = it
                    }
                }
                if (s.transitVehicles && s.transitSource != TransitProvider.OBEHY) {
                    Text("Live vehicles need Oběhy in Settings → Public transport; Transitous publishes no live positions.",
                        fontSize = KType.caption, fontWeight = FontWeight.Medium, color = secondaryText)
                }
                if (s.transitLines && selectedModes.isNotEmpty()) {
                    Text("Mode filter: ${selectedModes.sortedBy { it.ordinal }.joinToString(" + ") { it.label }}. Stops for these lines appear from city zoom even when Stops is off.",
                        fontSize = KType.caption2, color = secondaryText)
                }
                if (s.transitLines && !s.transitStops && selectedModes.isNotEmpty() && zoom != null && zoom < 14) {
                    Text("Zoom to 14 for stops belonging to the selected lines.",
                        fontSize = KType.caption2, color = secondaryText)
                }
            }

            if (zoom != null && zoom < 10 && (s.transitLines || s.transitVehicles)) {
                Text("Zoom in to see transit lines and live vehicles", fontSize = KType.caption, fontWeight = FontWeight.Medium, color = secondaryText)
            } else if (zoom != null && zoom < 14 && s.transitStops) {
                Text("Zoom in to see transit stops", fontSize = KType.caption, fontWeight = FontWeight.Medium, color = secondaryText)
            }
            if (liveCount != null && s.wazeOn && (s.wazeOnMap || s.wazeHeatmap)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(Color(0xFF22C55E)))
                    Text("Live from Waze · $liveCount report${if (liveCount == 1) "" else "s"} on the map",
                        fontSize = KType.subheadline, fontWeight = FontWeight.SemiBold, color = secondaryText)
                }
            }
            Text("Map data © OpenStreetMap contributors · Transit data © Transitous / Oběhy",
                fontSize = KType.caption2, color = secondaryText)
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun LayerIcon(icon: ImageVector, color: Long, size: Int = 38) {
    val tint = Color(0xFF000000 or color)
    Box(
        Modifier.size(size.dp).clip(RoundedCornerShape(12.dp)).background(tint.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size((size * 0.55f).dp))
    }
}

@Composable
private fun DataLayerRow(
    title: String,
    status: String,
    icon: ImageVector,
    color: Long,
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val dark = LocalDark.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Vela.chip(dark))
            .tap { onToggle(!checked) }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LayerIcon(icon, color)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = primaryText)
            Text(status, fontSize = KType.caption, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Switch(checked = checked, onCheckedChange = onToggle, modifier = Modifier.semantics { contentDescription = title })
    }
}

@Composable
private fun TransitToggleCard(
    title: String,
    status: String,
    icon: ImageVector,
    color: Long,
    checked: Boolean,
    modifier: Modifier = Modifier,
    onToggle: (Boolean) -> Unit,
) {
    val dark = LocalDark.current
    val tint = Color(0xFF000000 or color)
    Column(
        modifier.heightIn(min = 108.dp).clip(RoundedCornerShape(16.dp)).background(Vela.chip(dark))
            .border(if (checked) 2.dp else 1.dp, if (checked) tint else Aurora.border(dark), RoundedCornerShape(16.dp))
            .tap { onToggle(!checked) }
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            LayerIcon(icon, color, 32)
            Switch(checked = checked, onCheckedChange = onToggle, modifier = Modifier.semantics { contentDescription = title })
        }
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(status, fontSize = KType.caption2, color = secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun LayerTile(title: String, on: Boolean, icon: @Composable () -> Unit, onClick: () -> Unit) {
    val dark = LocalDark.current
    // The whole cell wide, so a two-word name has room and every tile lines up with the ones above.
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).tap(onClick), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(74.dp, 64.dp).clip(RoundedCornerShape(14.dp)).background(Vela.chip(dark))
            .border(3.dp, if (on) Vela.accent(dark) else Color.Transparent, RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) { icon() }
        Text(title, fontSize = KType.caption, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, color = if (on) Vela.accent(dark) else primaryText,
            textAlign = TextAlign.Center, maxLines = 2)
    }
}

// Choosing home or work

/** Choosing home or work: type an address or postcode, or use where you are now. */
@Composable
fun PlacePicker(model: AppModel, kind: PickKind) {
    val s = AppSettings
    val title = if (kind == PickKind.HOME) "Home" else "Work"
    val current = if (kind == PickKind.HOME) s.home else s.work
    var query by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Place>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var locating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var task by remember { mutableStateOf<Job?>(null) }
    fun close() { model.picking = null }
    fun pick(p: Place) { if (kind == PickKind.HOME) model.setHome(p) else model.setWork(p); close() }

    /** As you type: quick suggestions. On Search: a full search, postcodes included. */
    fun lookUp(text: String, full: Boolean) {
        task?.cancel()
        val q = text.trim()
        if (q.length < 2) { found = emptyList(); searching = false; return }
        searching = true
        val center = model.userLatLng ?: model.viewport.first
        val useGoogle = !s.noGoogle
        task = scope.launch {
            if (!full) delay(300)
            val places = withContext(Dispatchers.IO) {
                if (full) PlaceSearch.search(q, center, 50_000.0, useGoogle).places
                else {
                    var out = listOfNotNull(runCatching { Postcodes.lookup(q) }.getOrNull())
                    if (out.isEmpty() && useGoogle) out = runCatching { GoogleClient.shared.suggest(q, center, 50_000.0).places }.getOrDefault(emptyList())
                    if (out.isEmpty()) out = runCatching { Photon.search(q, center, 10) }.getOrDefault(emptyList())
                    out
                }
            }
            found = places.take(20)
            searching = false
        }
    }

    @Composable
    fun row(p: Place) {
        Row(Modifier.fillMaxWidth().tap { pick(p) }.padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(Icons.Filled.Place, null, tint = Vela.closed, modifier = Modifier.size(28.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(p.name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = primaryText, maxLines = 2)
                p.address?.takeIf { it != p.name }?.let { Text(it, fontSize = 15.sp, color = secondaryText, maxLines = 2) }
            }
            model.userLatLng?.let { Text(Fmt.distance(it.distanceTo(p.location)), fontSize = 15.sp, color = secondaryText) }
        }
    }

    PickerPage("Set ${title.lowercase()}", ::close) {
        PickerSearchField(query, { query = it; lookUp(it, false) }, "Address or postcode") { lookUp(query, true) }
        LazyColumn(Modifier.fillMaxSize()) {
            if (query.isBlank()) {
                item {
                    val can = model.userLatLng != null && !locating
                    Row(Modifier.fillMaxWidth().tap {
                        val me = model.userLatLng ?: return@tap
                        if (locating) return@tap
                        locating = true
                        scope.launch {
                            val near = withContext(Dispatchers.IO) { runCatching { Photon.reverse(me) }.getOrNull() }
                            val p = Place(id = "${kind.name.lowercase()}:${me.lat},${me.lng}", name = near?.name ?: title, location = me, source = "osm", address = near?.address)
                            locating = false
                            pick(p)
                        }
                    }.padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Box(Modifier.size(40.dp).clip(CircleShape).background(Vela.routeBlue.copy(alpha = if (can) 1f else 0.4f)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.MyLocation, null, tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                        Text("Use where I am now", fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = primaryText.copy(alpha = if (can) 1f else 0.4f), modifier = Modifier.weight(1f))
                        if (locating) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                    Text(if (model.location.denied) "Location is off for Kite, so type the address instead." else "Or type the address or postcode above.",
                        fontSize = KType.caption, color = secondaryText, modifier = Modifier.padding(horizontal = 18.dp))
                }
                if (current != null) {
                    item { SectionTitle("Now set to") }
                    item { row(current) }
                    item {
                        Row(Modifier.fillMaxWidth().tap { if (kind == PickKind.HOME) model.setHome(null) else model.setWork(null); close() }
                            .padding(horizontal = 18.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(Icons.Filled.Delete, null, tint = Vela.closed)
                            Text("Remove ${title.lowercase()}", color = Vela.closed)
                        }
                    }
                }
            } else if (found.isNotEmpty()) {
                items(found, key = { it.id }) { row(it) }
            } else if (searching) {
                item {
                    Row(Modifier.padding(18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Text("Searching…", color = secondaryText)
                    }
                }
            } else item {
                Text(Connectivity.explain("Nothing found yet. Keep typing, or try the postcode."), color = secondaryText, modifier = Modifier.padding(18.dp))
            }
        }
    }
}
