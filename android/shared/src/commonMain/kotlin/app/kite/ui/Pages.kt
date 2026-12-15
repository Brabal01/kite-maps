@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.kite.ui

import kotlinx.coroutines.IO
import kotlinx.datetime.offsetAt

import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DirectionsBike
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.PasswordVisualTransformation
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
    var filterSaved by rememberSaveable { mutableStateOf("") }
    val needle = foldAccents(filterSaved.trim().lowercase())
    val savedPlaces = remember(s.saved, needle) {
        s.saved.filter { p -> needle.isEmpty() || foldAccents(listOfNotNull(p.name, p.address, p.category).joinToString(" ").lowercase()).contains(needle) }
    }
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
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().padding(horizontal = KSpace.md).padding(top = 8.dp, bottom = 140.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Saved places", fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, color = primaryText, modifier = Modifier.padding(horizontal = 2.dp))
            Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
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
                Box(Modifier.clip(KRadius.panel).background(Vela.surface(dark))) {
                    SavedRow(car, Icons.Filled.LocalParking, Vela.routeBlue, distance(car), null, ::show, ::go)
                }
            }
            if (s.saved.isNotEmpty() || filterSaved.isNotEmpty()) {
                OutlinedTextField(filterSaved, { filterSaved = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
                    placeholder = { Text("Search saved places") }, leadingIcon = { Icon(Icons.Filled.Search, null) },
                    trailingIcon = { if (filterSaved.isNotEmpty()) IconButton(onClick = { filterSaved = "" }) {
                        Icon(Icons.Filled.Close, "Clear search")
                    } })
            }
            if (needle.isNotEmpty() && savedPlaces.isEmpty()) {
                Text("No matching places", color = secondaryText)
            } else if (s.saved.isEmpty()) {
                Column(Modifier.fillMaxWidth().padding(vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Outlined.BookmarkBorder, null, tint = Vela.muted(dark), modifier = Modifier.size(44.dp))
                    Text("No saved places yet", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = primaryText)
                    Text("Open any place and tap Save to keep it here.", fontSize = KType.body, color = Vela.muted(dark), textAlign = TextAlign.Center)
                }
            } else {
                Column(Modifier.clip(KRadius.panel).background(Vela.surface(dark))) {
                    savedPlaces.forEachIndexed { i, p ->
                        if (i > 0) HorizontalDivider(Modifier.padding(start = 78.dp))
                        SavedRow(p, if (p.isTransitStopSheet) Icons.Filled.Tram else Icons.Filled.Bookmark, if (p.isTransitStopSheet) Aurora.accent(dark) else hex(0xF59E0B), distance(p), { action ->
                            if (action == 0) { newName = TextFieldValue(p.name, TextRange(p.name.length)); renaming = p } else {
                                val originalIndex = s.saved.indexOfFirst { it.id == p.id }.coerceAtLeast(0)
                                s.saved = s.saved.filter { it.id != p.id }
                                // Back where it was in the list.
                                undo = "Removed" to { if (s.saved.none { it.id == p.id }) s.saved = s.saved.toMutableList().apply { add(minOf(originalIndex, size), p) } }
                            }
                        }, ::show, ::go)
                    }
                }
                Text("Hold a place to rename or remove it.", fontSize = KType.subheadline, color = Vela.muted(dark), modifier = Modifier.padding(horizontal = 4.dp))
            }
            // G18 collections + G16 GPX import (Tools area of Saved).
            var newCollectionName by remember { mutableStateOf("") }
            var renamingCollection by remember { mutableStateOf<PlaceCollection?>(null) }
            var collectionNameDraft by remember { mutableStateOf("") }
            var confirmDeleteCollection by remember { mutableStateOf<PlaceCollection?>(null) }
            var deletePlacesToo by remember { mutableStateOf(false) }
            var gpxText by remember { mutableStateOf("") }
            val lang = SettingsText.language
            Text(
                SettingsText.pick("Sbírky", "Collections", lang),
                fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = primaryText,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = newCollectionName, onValueChange = { newCollectionName = it },
                    modifier = Modifier.weight(1f), singleLine = true,
                    placeholder = { Text(SettingsText.pick("Nová sbírka", "New collection", lang)) },
                )
                PillButton(SettingsText.pick("Vytvořit", "Create"), Icons.Filled.Add) {
                    model.createPlaceCollection(newCollectionName)
                    newCollectionName = ""
                }
            }
            val collections = PlaceCollectionStore.sorted(s.placeCollections)
            if (collections.isEmpty()) {
                Text(
                    SettingsText.pick("Zatím žádné sbírky.", "No collections yet.", lang),
                    fontSize = KType.subheadline, color = secondaryText, modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            collections.forEach { collection ->
                Column(
                    Modifier.fillMaxWidth().clip(KRadius.panel).background(Vela.surface(dark)).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(collection.name, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                SettingsText.pick("${collection.placeIds.size} míst", "${collection.placeIds.size} places", lang),
                                fontSize = 12.sp, color = secondaryText,
                            )
                        }
                        IconButton(onClick = { model.movePlaceCollection(collection.id, up = true) }, modifier = Modifier.size(44.dp)) {
                            Icon(Icons.Filled.KeyboardArrowUp, SettingsText.pick("Posunout nahoru", "Move up", lang), tint = secondaryText)
                        }
                        IconButton(onClick = { model.movePlaceCollection(collection.id, up = false) }, modifier = Modifier.size(44.dp)) {
                            Icon(Icons.Filled.KeyboardArrowDown, SettingsText.pick("Posunout dolů", "Move down", lang), tint = secondaryText)
                        }
                        IconButton(onClick = {
                            collectionNameDraft = collection.name
                            renamingCollection = collection
                        }, modifier = Modifier.size(44.dp)) {
                            Icon(Icons.Filled.Edit, SettingsText.pick("Přejmenovat", "Rename", lang), tint = secondaryText)
                        }
                        IconButton(onClick = {
                            deletePlacesToo = false
                            confirmDeleteCollection = collection
                        }, modifier = Modifier.size(44.dp)) {
                            Icon(Icons.Filled.Delete, SettingsText.pick("Smazat sbírku", "Delete collection", lang), tint = secondaryText)
                        }
                    }
                    collection.placeIds.mapNotNull { pid -> s.saved.firstOrNull { it.id == pid } }.forEach { place ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 44.dp).tap { show(place) }
                                .padding(horizontal = 4.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Filled.Bookmark, null, tint = secondaryText, modifier = Modifier.size(16.dp))
                            Text(place.name, fontSize = 14.sp, color = primaryText, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            IconButton(onClick = { model.assignPlaceToCollection(place.id, null) }, modifier = Modifier.size(44.dp)) {
                                Icon(Icons.Filled.Close, SettingsText.pick("Odebrat ze sbírky", "Remove from collection", lang), tint = secondaryText, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                    val unassigned = s.saved.filter { it.id !in collection.placeIds }
                    if (unassigned.isNotEmpty()) {
                        Text(
                            SettingsText.pick("Přidat místo:", "Add a place:", lang),
                            fontSize = 12.sp, color = secondaryText,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            unassigned.take(8).forEach { place ->
                                Text(
                                    place.name, fontSize = 12.sp, color = primaryText, maxLines = 1,
                                    modifier = Modifier.heightIn(min = 44.dp).clip(CircleShape)
                                        .background(Vela.chip(dark))
                                        .tap { model.assignPlaceToCollection(place.id, collection.id) }
                                        .padding(horizontal = 12.dp, vertical = 12.dp),
                                )
                            }
                        }
                    }
                }
            }
            renamingCollection?.let { collection ->
                AlertDialog(
                    onDismissRequest = { renamingCollection = null },
                    title = { Text(SettingsText.pick("Přejmenovat sbírku", "Rename collection", lang)) },
                    text = {
                        OutlinedTextField(collectionNameDraft, { collectionNameDraft = it }, singleLine = true,
                            label = { Text(SettingsText.pick("Název", "Name", lang)) })
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            model.renamePlaceCollection(collection.id, collectionNameDraft)
                            renamingCollection = null
                        }) { Text(SettingsText.pick("Uložit", "Save", lang)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { renamingCollection = null }) { Text(SettingsText.pick("Zrušit", "Cancel", lang)) }
                    },
                )
            }
            confirmDeleteCollection?.let { collection ->
                AlertDialog(
                    onDismissRequest = { confirmDeleteCollection = null },
                    title = { Text(SettingsText.pick("Smazat sbírku?", "Delete collection?", lang)) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(SettingsText.pick(
                                "Uložená místa zůstanou zachována, pokud je výslovně nesmažete také.",
                                "Saved places are preserved unless you explicitly delete them too.",
                                lang,
                            ))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = deletePlacesToo, onCheckedChange = { deletePlacesToo = it })
                                Text(SettingsText.pick("Smazat i místa ve sbírce", "Also delete the places in it", lang))
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            model.deletePlaceCollection(collection.id, deletePlacesToo)
                            confirmDeleteCollection = null
                        }) { Text(SettingsText.pick("Smazat", "Delete", lang)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmDeleteCollection = null }) {
                            Text(SettingsText.pick("Zrušit", "Cancel", lang))
                        }
                    },
                )
            }
            Text(
                SettingsText.pick("Import GPX", "Import GPX", lang),
                fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = primaryText,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
            Column(
                Modifier.fillMaxWidth().clip(KRadius.panel).background(Vela.surface(dark)).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    SettingsText.pick(
                        "Vložte obsah GPX souboru. Zobrazí se jako náhled stopy — sledování stopy, ne vypočítané odbočky.",
                        "Paste GPX file contents. It shows as a track preview — track following, not calculated turns.",
                        lang,
                    ),
                    fontSize = 13.sp, color = secondaryText,
                )
                OutlinedTextField(
                    value = gpxText, onValueChange = { gpxText = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3, maxLines = 6,
                    placeholder = { Text("<gpx …>") },
                )
                PillButton(SettingsText.pick("Importovat GPX", "Import GPX"), Icons.Filled.FileUpload) {
                    model.importGpx(gpxText)
                    if (model.gpxPreview != null) {
                        model.tab = AppTab.MAP
                        gpxText = ""
                    }
                }
            }
            if (needle.isEmpty() && s.recentPlaces.isNotEmpty()) {
                Text("Recent places", fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = primaryText,
                    modifier = Modifier.padding(horizontal = 2.dp))
                Column(Modifier.clip(KRadius.panel).background(Vela.surface(dark))) {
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
            Row(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 92.dp).padding(horizontal = KSpace.md)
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
        Column(Modifier.fillMaxWidth().fillMaxHeight().heightIn(min = 118.dp).auroraCard(KRadius.card)
            .combinedClickable(onClick = { if (place != null) go(place) else model.picking = kind }, onLongClick = { if (place != null) menu = true })
            .padding(16.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Box(Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)).background(color.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center) {
                    Icon(icon, null, tint = if (dark) androidx.compose.ui.graphics.lerp(color, Color.White, 0.40f) else color,
                        modifier = Modifier.size(21.dp))
                }
                Icon(if (place == null) Icons.Filled.Add else Icons.Filled.NearMe,
                    if (place == null) "Set $title" else "Directions to $title",
                    tint = Aurora.accent(dark), modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.height(9.dp))
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = primaryText)
            Text(place?.let(distance) ?: place?.name ?: "Set address", fontSize = 14.sp,
                color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
    var menu by remember(p.id) { mutableStateOf(false) }
    Box {
        Row(Modifier.fillMaxWidth().heightIn(min = 76.dp).padding(start = 14.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically,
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
            Box(Modifier.size(46.dp).clip(CircleShape).background(Vela.tonal(dark)).tap { go(p) }, contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.NearMe, "Directions to ${p.name}", tint = Aurora.accent(dark), modifier = Modifier.size(23.dp))
            }
        }
        if (edit != null) DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Filled.Edit, null) }, onClick = { menu = false; edit(0) })
            DropdownMenuItem(text = { Text("Remove") }, leadingIcon = { Icon(Icons.Filled.Delete, null) }, onClick = { menu = false; edit(1) })
        }
    }
}

// Settings

/** The Settings page of the dock: a short menu like Waze's, each row opening a page with its switches. */
@Composable
fun SettingsPage(model: AppModel) {
    val dark = LocalDark.current
    val lang = SettingsText.language
    var screen by rememberSaveable { mutableStateOf(when (DemoScript.step) {
        "wazesettings" -> SettingsSection.WAZE
        "diagnostics" -> SettingsSection.DIAGNOSTICS
        "mapsettings" -> SettingsSection.MAP
        else -> SettingsSection.MENU
    }) }
    var homeSeen by remember { mutableStateOf(model.settingsHome) }
    if (model.settingsHome != homeSeen) { homeSeen = model.settingsHome; screen = SettingsSection.MENU }
    val summary = settingsSummaryInput(lang)
    val scroll = rememberScrollState()
    LaunchedEffect(screen) { scroll.scrollTo(0) }
    Box(Modifier.fillMaxSize().background(Aurora.canvas(dark))) {
        AuroraTopVeil(height = 156.dp)
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            if (screen == SettingsSection.MENU) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = KSpace.md).padding(top = 2.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircleIconButton(Icons.AutoMirrored.Filled.ArrowBack,
                        Modifier.semantics { contentDescription = SettingsText.pick("Zpět na mapu", "Back to map", lang) }) {
                        // D6: opened over live guidance this closes back to navigation —
                        // the planner reload/tab switch must never run mid-drive.
                        if (model.showNavSettings) model.showNavSettings = false
                        else { model.reloadRoutes(); model.tab = AppTab.MAP }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(SettingsCopy.title.text(lang), fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, color = primaryText)
                        Text(SettingsCopy.subtitle.text(lang), fontSize = KType.caption, color = secondaryText,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = KSpace.md).padding(top = 2.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircleIconButton(Icons.AutoMirrored.Filled.ArrowBack,
                        Modifier.semantics {
                            contentDescription = SettingsText.pick(
                                "Zpět na ${screen.parent.title.cs}", "Back to ${screen.parent.title.en}", lang,
                            )
                        }) { screen = screen.parent }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(screen.title.text(lang), fontSize = KType.title2, fontWeight = FontWeight.ExtraBold, color = primaryText)
                        Text(screen.parent.title.text(lang), fontSize = KType.caption, color = secondaryText)
                    }
                }
            }
            Column(
                Modifier.fillMaxSize().verticalScroll(scroll)
                    .padding(horizontal = KSpace.md).padding(bottom = 120.dp),
                verticalArrangement = Arrangement.spacedBy(AuroraSettings.groupGap),
            ) {
                when (screen) {
                    SettingsSection.MENU -> SettingsMenu(summary) { screen = it }
                    SettingsSection.APPEARANCE -> AppearanceSettings()
                    SettingsSection.DRIVING -> DrivingSettings()
                    SettingsSection.VOICE_SOUND -> VoiceSoundSettings(model)
                    SettingsSection.TRANSIT -> PublicTransportSettings()
                    SettingsSection.CAMERAS -> CameraSettings()
                    SettingsSection.WAZE -> WazeSettings()
                    SettingsSection.LIVECAMS -> LiveCamSettings()
                    SettingsSection.MAP -> MapSettings(model)
                    SettingsSection.PLACES -> PlacesSettings(model)
                    SettingsSection.PRIVACY -> PrivacySettings(model)
                    SettingsSection.KITE_AI -> KiteAiSettings(model)
                    SettingsSection.FUEL_PRICES -> FuelPricesSettings(model)
                    SettingsSection.TRIP_HISTORY -> TripHistorySettings(model)
                    SettingsSection.OFFLINE_STORAGE -> OfflineStorageSettings(model)
                    SettingsSection.ABOUT -> AboutSettings(
                        summary,
                        { screen = SettingsSection.DIAGNOSTICS },
                        { screen = SettingsSection.CREDITS },
                    )
                    SettingsSection.CREDITS -> CreditsSettings()
                    SettingsSection.DIAGNOSTICS -> DiagnosticsSettings(model)
                }
            }
        }
        KiteDock(model, Modifier.align(Alignment.BottomCenter))
    }
    BackHandler {
        if (screen != SettingsSection.MENU) screen = screen.parent
        else { model.reloadRoutes(); model.tab = AppTab.MAP }
    }
}

/**
 * Stage I CP2: fuel prices settings — preferred grade, optional user keys (Keychain-backed,
 * never in URLs/logs), MapaPump quota verification, and the keyless-country overview read
 * straight from the registry (no network on entry).
 */
@Composable
private fun FuelPricesSettings(model: AppModel) {
    val lang = SettingsText.language
    val scope = rememberCoroutineScope()
    var keyTick by remember { mutableIntStateOf(0) }
    var mapapumpKey by remember { mutableStateOf("") }
    var hereKey by remember { mutableStateOf("") }
    var tomTomKey by remember { mutableStateOf("") }
    var usageText by remember { mutableStateOf<String?>(null) }
    var verifying by remember { mutableStateOf(false) }
    val grades = listOf(
        FuelGrade.UNLEADED_95_E10, FuelGrade.UNLEADED_95_E5, FuelGrade.UNLEADED_98, FuelGrade.UNLEADED_100,
        FuelGrade.DIESEL_B7, FuelGrade.DIESEL_PREMIUM, FuelGrade.LPG, FuelGrade.CNG,
        FuelGrade.US_REGULAR_87, FuelGrade.US_MIDGRADE_89, FuelGrade.US_PREMIUM_91_93,
    )
    SettingsGroup(
        header = SettingsText.pick("Druh paliva", "Fuel grade", lang),
        footer = SettingsText.pick(
            "Ceny se porovnávají jen u stejného druhu paliva (americké AKI se nikdy nemíchá s evropským RON).",
            "Prices compare only within the same grade (US AKI is never mixed with European RON).",
            lang,
        ),
    ) {
        PickRow(
            SettingsText.pick("Preferovaný druh paliva", "Preferred fuel grade", lang),
            FeatureRole.FUEL_PRICES,
            AppSettings.fuelGrade, grades,
            { it.label },
        ) { model.setFuelGrade(it) }
    }
    SettingsGroup(
        header = SettingsText.pick("MapaPump.cz (ČR, volitelný klíč)", "MapaPump.cz (CZ, optional key)", lang),
        footer = SettingsText.pick(
            "Osobní klíč z mapapump.cz. Zdarma 100 volání měsíčně; jedno volání pokryje až 20 stanic. Klíč se ukládá jen do iOS Keychain a posílá výhradně v hlavičce Authorization.",
            "Personal key from mapapump.cz. Free tier: 100 calls/month; one call covers up to 20 stations. The key is stored only in the iOS Keychain and sent only in the Authorization header.",
            lang,
        ),
    ) {
        val keyRef = keyTick // recompose read after save/delete
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = mapapumpKey,
                onValueChange = { mapapumpKey = it },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                label = { Text(SettingsText.pick("API klíč (mp_…)", "API key (mp_…)", lang)) },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                if (fuelCredentialBridge.getCredential("cz-mapapump") != null)
                    SettingsText.pick("Klíč je uložen v Keychain.", "Key stored in Keychain.")
                else SettingsText.pick("Bez klíče uvidíte české stanice s cenou Cena nedostupná.", "Without a key, Czech stations show Price unavailable."),
                fontSize = 13.sp, color = secondaryText,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton(SettingsText.pick("Uložit", "Save", lang), Icons.Filled.Check, filled = true) {
                    if (mapapumpKey.isNotBlank()) {
                        fuelCredentialBridge.setCredential("cz-mapapump", mapapumpKey.trim())
                        mapapumpKey = ""
                        keyTick++
                    }
                }
                PillButton(SettingsText.pick("Odstranit", "Remove", lang), Icons.Filled.Delete) {
                    fuelCredentialBridge.deleteCredential("cz-mapapump")
                    keyTick++
                }
            }
            PillButton(
                if (verifying) SettingsText.pick("Ověřuji…", "Verifying…", lang)
                else SettingsText.pick("Ověřit klíč a kvótu", "Verify key and quota", lang),
                Icons.Filled.Verified,
            ) {
                if (!verifying) {
                    verifying = true
                    scope.launch {
                        usageText = when (val r = model.verifyMapaPumpUsage()) {
                            is MapaPumpUsageResult.Success -> {
                                val u = r.usage
                                SettingsText.pick(
                                    "Plán ${u.plan ?: "—"} · zbývá ${u.remaining ?: "—"} z ${u.limit ?: "—"} volání (${u.percent?.toInt() ?: "—"} % využito)" +
                                        (u.notice?.let { " · $it" } ?: ""),
                                    "Plan ${u.plan ?: "—"} · ${u.remaining ?: "—"} of ${u.limit ?: "—"} calls left (${u.percent?.toInt() ?: "—"}% used)" +
                                        (u.notice?.let { " · $it" } ?: ""),
                                    lang,
                                )
                            }
                            MapaPumpUsageResult.RequiresCredentials -> SettingsText.pick(
                                "Nejprve uložte klíč.", "Save a key first.", lang,
                            )
                            is MapaPumpUsageResult.Failed -> SettingsText.pick(
                                "Ověření selhalo (${r.message ?: "síť"}).", "Verification failed (${r.message ?: "network"}).", lang,
                            )
                        }
                        verifying = false
                    }
                }
            }
            usageText?.let { Text(it, fontSize = 13.sp, color = primaryText) }
            @Suppress("UNUSED_EXPRESSION") keyRef
        }
    }
    SettingsGroup(
        header = SettingsText.pick("Licencované klíče (volitelné)", "Licensed keys (optional)", lang),
        footer = SettingsText.pick(
            "Vlastní klíče HERE/TomTom odemknou ceny i tam, kde není národní otevřený feed. Žádné sdílené ani vložené klíče.",
            "Your own HERE/TomTom keys unlock prices where no national open feed exists. No shared or embedded keys.",
            lang,
        ),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf(
                Triple("here-fuel", "HERE", hereKey),
                Triple("tomtom-fuel", "TomTom", tomTomKey),
            ).forEach { (providerId, label, value) ->
                OutlinedTextField(
                    value = value,
                    onValueChange = { if (providerId == "here-fuel") hereKey = it else tomTomKey = it },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    label = { Text("$label API key") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PillButton(SettingsText.pick("Uložit", "Save", lang), Icons.Filled.Check, filled = true) {
                        val secret = if (providerId == "here-fuel") hereKey else tomTomKey
                        if (secret.isNotBlank()) {
                            fuelCredentialBridge.setCredential(providerId, secret.trim())
                            if (providerId == "here-fuel") hereKey = "" else tomTomKey = ""
                            keyTick++
                        }
                    }
                    PillButton(SettingsText.pick("Odstranit", "Remove", lang), Icons.Filled.Delete) {
                        fuelCredentialBridge.deleteCredential(providerId)
                        keyTick++
                    }
                }
            }
        }
    }
    SettingsGroup(
        header = SettingsText.pick("Bezklíčové země", "Keyless countries", lang),
        footer = SettingsText.pick(
            "Ceny bez klíče přímo z registrů. Jinde stanice dál najdete ve vyhledávání — s Cenou nedostupná.",
            "Keyless prices straight from the registries. Elsewhere stations stay discoverable with Price unavailable.",
            lang,
        ),
    ) {
        val keyless = FuelProviderRegistry.default.descriptors.filter { !it.requiresKey }
        keyless.forEachIndexed { index, descriptor ->
            SettingsValueRow(
                title = descriptor.regions.joinToString(" · ") { it.label } +
                    " (${descriptor.regions.joinToString(", ") { it.countryIso }})",
                role = FeatureRole.FUEL_PRICES,
                value = "${descriptor.currencies.joinToString(", ")}/${descriptor.units.joinToString(", ") { FuelText.unitLabel(it) }}",
                detail = descriptor.attribution,
            )
            if (index != keyless.lastIndex) RowDivider()
        }
    }
}

private fun settingsSummaryInput(lang: AppLanguage): SettingsSummaryInput {
    val s = AppSettings
    return SettingsSummaryInput(
        defaultModeLabel = SettingsText.travelMode(s.defaultMode, lang),
        themeLabel = SettingsText.theme(s.theme, lang),
        mapEngineLabel = SettingsText.mapEngine(s.mapEngine, lang),
        unitsLabel = SettingsText.units(s.units, lang),
        transitProviderLabel = SettingsText.transitProvider(s.transitSource, lang),
        version = Phone.appVersion.substringBefore(" ("),
        homeSet = s.home != null,
        workSet = s.work != null,
        transitLines = s.transitLines,
        transitStops = s.transitStops,
        transitVehicles = s.transitVehicles,
        speedCameras = s.speedCameras,
        plateCameras = s.plateCameras,
        surveillanceCameras = s.surveillanceCameras,
        wazeOn = s.wazeOn,
        liveCams = s.liveCams,
        noGoogle = s.noGoogle,
        offlineRegionCount = s.offlineRegions.size,
        offlineBytesLabel = offlineBytesText(OfflineRegionStore.totalActualBytes(s.offlineRegions)),
        tripHistoryLabel = if (s.tripHistory.isEmpty()) "" else
            SettingsText.pick("${s.tripHistory.size} cest", "${s.tripHistory.size} trips", lang),
        voiceLabel = if (s.voice) SettingsText.pick("Zapnuto", "On", lang) else SettingsText.pick("Vypnuto", "Off", lang),
        aiLabel = if (s.aiEnabled) SettingsText.pick("Zapnuto", "On", lang) else SettingsText.pick("Vypnuto", "Off", lang),
        fuelLabel = s.fuelGrade.label,
    )
}

/** Aurora grouped settings card with a compact header and readable footer. */
@Composable
fun SettingsGroup(header: String? = null, footer: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.padding(top = AuroraSettings.groupGap)) {
        if (header != null) Text(
            header,
            fontSize = KType.headline,
            fontWeight = FontWeight.Bold,
            color = secondaryText,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
        )
        Column(Modifier.fillMaxWidth().auroraCard(AuroraSettings.groupShape)) { content() }
        if (footer != null) Text(
            footer, fontSize = KType.caption, color = secondaryText,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 7.dp),
        )
    }
}

/** A settings row's title with the shared feature icon in its unified Aurora container. */
@Composable
fun SettingLabel(title: String, role: FeatureRole?, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (role != null) FeatureIconBox(role)
        Text(title, fontSize = KType.body, fontWeight = FontWeight.Medium, color = primaryText)
    }
}

@Composable
fun ToggleRow(
    title: String,
    role: FeatureRole? = null,
    on: Boolean,
    enabled: Boolean = true,
    detail: String? = null,
    set: (Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
        .toggleable(value = on, enabled = enabled, role = Role.Switch, onValueChange = set)
        .padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (role != null) FeatureIconBox(role)
        RowTitle(title, detail, Modifier.weight(1f))
        KiteSwitch(on, enabled)
    }
}

@Composable
private fun RowTitle(title: String, detail: String?, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, fontSize = KType.body, fontWeight = FontWeight.Medium, color = primaryText)
        if (detail != null) Text(
            detail, fontSize = KType.caption, color = secondaryText,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun <T> PickRow(
    title: String,
    role: FeatureRole? = null,
    value: T,
    options: List<T>,
    label: (T) -> String,
    detail: String? = null,
    set: (T) -> Unit,
) {
    val lang = SettingsText.language
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = SettingsLayout.MIN_TOUCH_TARGET_DP.dp)
            .tap { open = true }
            .semantics { contentDescription = SettingsLayout.accessibilityLabel(title, label(value), lang) }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (role != null) { FeatureIconBox(role); Spacer(Modifier.width(12.dp)) }
        RowTitle(title, detail, Modifier.weight(1f))
        Box {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    label(value), fontSize = KType.subheadline, color = secondaryText,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp),
                )
                Icon(Icons.Filled.UnfoldMore, null, tint = secondaryText, modifier = Modifier.size(18.dp))
            }
            DropdownMenu(open, { open = false }) {
                options.forEach { o ->
                    DropdownMenuItem(
                        text = { Text(label(o)) },
                        trailingIcon = { if (o == value) Icon(Icons.Filled.Check, null) },
                        onClick = { set(o); open = false },
                    )
                }
            }
        }
    }
}

/** Full-width navigation/action row: icon, title, optional detail, live value and chevron. */
@Composable
fun SettingsActionRow(
    title: String,
    role: FeatureRole?,
    detail: String? = null,
    value: String? = null,
    showChevron: Boolean = true,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val lang = SettingsText.language
    Row(
        Modifier.fillMaxWidth().heightIn(min = SettingsLayout.MIN_TOUCH_TARGET_DP.dp)
            .tap { if (enabled) onClick() }
            .semantics {
                contentDescription = SettingsLayout.accessibilityLabel(
                    title, listOfNotNull(value, detail).joinToString(", ").takeIf { it.isNotBlank() }, lang,
                )
            }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (role != null) FeatureIconBox(role)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            RowTitle(title, detail)
            if (!value.isNullOrBlank()) Text(value, fontSize = KType.caption, color = Aurora.accent(LocalDark.current),
                fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (showChevron) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = secondaryText)
    }
}

/** Read-only value row for About/Privacy status without a misleading tap target. */
@Composable
fun SettingsValueRow(title: String, role: FeatureRole?, value: String, detail: String? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = SettingsLayout.MIN_TOUCH_TARGET_DP.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (role != null) FeatureIconBox(role)
        RowTitle(title, detail, Modifier.weight(1f))
        Text(
            value, fontSize = KType.subheadline, color = secondaryText,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 130.dp),
        )
    }
}

@Composable
private fun RowDivider() = HorizontalDivider(Modifier.padding(start = 62.dp))

@Composable
private fun SettingsMenu(summary: SettingsSummaryInput, open: (SettingsSection) -> Unit) {
    val lang = SettingsText.language
    var query by rememberSaveable { mutableStateOf("") }
    OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
        shape = RoundedCornerShape(20.dp), leadingIcon = { Icon(Icons.Filled.Search, null) },
        placeholder = { Text(SettingsText.pick("Hledat v nastavení", "Search settings", lang)) },
        trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) {
            Icon(Icons.Filled.Close, "Clear search")
        } })
    val needle = foldAccents(query.trim().lowercase())
    if (needle.isBlank()) {
        SettingsMenuModel.groups.forEach { group ->
            SettingsGroup(group.title.text(lang)) {
                group.items.forEachIndexed { index, section ->
                    SettingsActionRow(
                        title = section.title.text(lang),
                        role = section.role,
                        detail = SettingsCopy.detail(section, lang),
                        value = SettingsSummaries.menuValue(section, summary, lang),
                        onClick = { open(section) },
                    )
                    if (index != group.items.lastIndex) RowDivider()
                }
            }
        }
        return
    }
    val allSections = SettingsMenuModel.menuSections + SettingsMenuModel.aboutChildren
    val summaries = allSections.associateWith { SettingsSummaries.menuValue(it, summary, lang) }
    val matches = SettingsSearchIndex.search(query, lang, summaries)
    if (matches.isEmpty()) {
        Text(SettingsText.pick("Žádné odpovídající nastavení", "No matching settings", lang),
            modifier = Modifier.padding(12.dp), color = secondaryText)
        return
    }
    SettingsMenuModel.groups.forEach { group ->
        val sections = matches.filter { it.groupTitle == group.title }
        if (sections.isEmpty()) return@forEach
        SettingsGroup(group.title.text(lang)) {
            sections.forEachIndexed { index, match ->
                val hints = match.matchedItems.take(2).joinToString(" · ") { it.text(lang) }
                SettingsActionRow(
                    title = match.section.title.text(lang),
                    role = match.section.role,
                    detail = hints.ifBlank { match.detail },
                    value = summaries[match.section],
                    onClick = { open(match.section) },
                )
                if (index != sections.lastIndex) RowDivider()
            }
        }
    }
}

@Composable
private fun DrivingSettings() {
    val s = AppSettings
    val lang = SettingsText.language
    SettingsGroup {
        PickRow(
            SettingsText.pick("Výchozí způsob dopravy", "Default travel mode", lang),
            SettingsFeatureRoles.driving,
            s.defaultMode, TravelMode.entries.toList(),
            { SettingsText.travelMode(it, lang) },
        ) { s.defaultMode = it }
    }
    SettingsGroup(
        header = SettingsText.pick("Trasy", "Routes", lang),
        footer = SettingsText.pick(
            "Někteří poskytovatelé trasy neumějí všechny volby použít. Plánovač vždy řekne, kterou volbu daný poskytovatel nerespektoval.",
            "Some route providers can't enforce every option. The planner always says which choice the provider could not apply.",
            lang,
        ),
    ) {
        ToggleRow(SettingsText.pick("Vyhnout se mýtnému", "Avoid tolls", lang), FeatureRole.TOLLS, s.avoidTolls) { s.avoidTolls = it }
        RowDivider()
        ToggleRow(
            SettingsText.pick("Vyhnout se dálnicím", "Avoid ${Fmt.motorways}", lang),
            FeatureRole.MOTORWAY, s.avoidHighways,
        ) { s.avoidHighways = it }
        RowDivider()
        ToggleRow(
            SettingsText.pick("Vyhnout se trajektům", "Avoid ferries", lang),
            FeatureRole.FERRY, s.avoidFerries,
        ) { s.avoidFerries = it }
        RowDivider()
        ToggleRow(
            SettingsText.pick("Vyhnout se nezpevněným cestám", "Avoid unpaved roads", lang),
            FeatureRole.UNPAVED, s.avoidUnpaved,
        ) { s.avoidUnpaved = it }
        RowDivider()
        ToggleRow(
            SettingsText.pick("Vyhnout se schodům", "Avoid stairs", lang),
            FeatureRole.STAIRS, s.avoidStairs,
        ) { s.avoidStairs = it }
        RowDivider()
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingLabel(SettingsText.pick("Preference trasy", "Route preference", lang), FeatureRole.PREFERENCE)
            Segmented(
                RoutePreference.entries,
                s.routePreference,
                {
                    SettingsText.pick(
                        if (it == RoutePreference.FASTEST) "Nejrychlejší" else "Nejkratší",
                        if (it == RoutePreference.FASTEST) "Fastest" else "Shortest",
                        lang,
                    )
                },
            ) { s.routePreference = it }
        }
        RowDivider()
        ToggleRow(
            SettingsText.pick("Mé auto splňuje pravidla nízkoemisních zón", "My car meets clean air zone rules", lang),
            FeatureRole.CLEAN_AIR, s.cleanCar,
        ) { s.cleanCar = it }
    }
    SettingsGroup(
        header = SettingsText.pick("Poskytovatel tras", "Route provider", lang),
        footer = SettingsText.pick(
            "Automaticky použije na mapě Apple pro jízdu skutečný MKDirections (geometrie, kroky, vzdálenost i čas z jednoho výsledku); na MapLibre a pro nepodporované profily či omezení zůstává Valhalla/OSRM/Google. U explicitní volby Apple drží tvar trasy Apple; u jízdy může nést pokyny Valhally jen tam, kde shoda projde ověřením, jinak celou trasu Valhally — nikdy neověřenou směs. Karta trasy uvádí použitý zdroj.",
            "On the Apple basemap Automatic uses the real MKDirections driving route: geometry, steps, distance and duration " +
                "all come from one native result. MapLibre, unsupported profiles and avoid options keep the independent " +
                "Valhalla/OSRM/Google defaults. An explicit Apple choice keeps Apple's route shape; for driving it may carry " +
                "Valhalla guidance only where the match is verified, or a complete Valhalla route where it is not — never an " +
                "unverified mix. The route card names the source used.",
            lang,
        ),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingLabel(SettingsText.pick("Plánovat trasy pomocí", "Plan routes with", lang), SettingsFeatureRoles.map)
            val choices = RouterChoice.entries.filter {
                it != RouterChoice.APPLE || NativeRouteProviders.appleAvailable(TravelMode.DRIVE)
            }
            Segmented(choices, s.routeProvider, { SettingsText.router(it, lang) }) { s.routeProvider = it }
        }
    }
    SettingsGroup(footer = SettingsText.pick(
        "Když je Kite otevřený bez trasy a jedete rychleji než přibližně 15 mph, jízdní režim se spustí sám s radary, limitem a názvem silnice. Po několika minutách stání se vrátí na mapu. Vypněte, pokud jste často spolujezdec.",
        "With Kite open and no route, the driving view comes up by itself once you're going faster than about 15 mph, " +
            "with cameras, the speed limit and the road's name. It goes back to the map after a couple of minutes parked. " +
            "Turn this off if you're often a passenger.",
        lang,
    )) {
        ToggleRow(
            SettingsText.pick("Jízdní režim při rozjezdu", "Driving view when I set off", lang),
            FeatureRole.AUTO_DRIVE, s.autoDrive,
        ) { s.autoDrive = it }
    }
    SettingsGroup(SettingsText.pick("Elektromobil", "Electric vehicle", lang)) {
        val profile = s.evProfile
        if (profile == null) {
            SettingsActionRow(
                SettingsText.pick("Přidat profil elektromobilu", "Add EV profile", lang),
                FeatureRole.PREFERENCE,
                detail = SettingsText.pick(
                    "Uloží dojezd, stav baterie a konektory; nabíjecí karta na trase pak nabídne vhodné zastávky.",
                    "Saves range, state of charge and connectors; the route EV card then suggests compatible stops.",
                    lang,
                ),
                showChevron = false,
                onClick = {
                    s.evProfile = EvVehicleProfile(
                        batteryKwh = 58.0, usableRangeKm = 250.0, currentSocPercent = 80,
                        connectors = EvConnectorType.entries.toSet(), minPowerKw = 50,
                    )
                },
            )
        } else {
            SettingsValueRow(
                SettingsText.pick("Profil vozidla", "Vehicle profile", lang),
                FeatureRole.PREFERENCE,
                "${profile.usableRangeKm.toInt()} km · ${profile.currentSocPercent} %",
                detail = SettingsText.pick(
                    "${profile.connectors.size} konektorů · min. ${profile.minPowerKw} kW",
                    "${profile.connectors.size} connectors · min ${profile.minPowerKw} kW",
                    lang,
                ),
            )
            RowDivider()
            SettingsActionRow(
                SettingsText.pick("Odebrat profil elektromobilu", "Remove EV profile", lang),
                FeatureRole.PRIVACY, showChevron = false,
            ) { s.evProfile = null }
        }
    }
    SettingsGroup(SettingsText.pick("Zobrazení v panelu jízdy", "Trip panel metrics", lang)) {
        SettingsValueRow(
            SettingsText.pick("Hlavní souhrn", "Primary summary", lang),
            FeatureRole.NAVIGATION,
            NavMetricsPolicy.primaryMetrics(s.navMetrics)
                .joinToString(" · ") { it.label(lang == AppLanguage.CS) },
            detail = SettingsText.pick(
                "Když vypnete čas, vzdálenost i ETA, zůstane vždy viditelný zbývající čas.",
                "If time, distance and ETA are all off, remaining time stays visible so the row is never blank.",
                lang,
            ),
        )
        RowDivider()
        NavMetric.entries.forEachIndexed { index, metric ->
            ToggleRow(
                metric.label(lang == AppLanguage.CS),
                if (metric in NavMetricsConfig.PRIMARY) FeatureRole.NAVIGATION else FeatureRole.PREFERENCE,
                metric in s.navMetrics,
            ) { on ->
                s.navMetrics = if (on) s.navMetrics + metric else s.navMetrics - metric
            }
            if (index != NavMetric.entries.lastIndex) RowDivider()
        }
    }
}

/** H1/H4: theme, language, units/travel mode and the full pinned-shortcut customization. */
@Composable
private fun AppearanceSettings() {
    val s = AppSettings
    val lang = SettingsText.language
    SettingsGroup(SettingsText.pick("Vzhled", "Appearance", lang)) {
        PickRow(SettingsText.pick("Motiv", "Theme", lang), FeatureRole.THEME,
            s.theme, ThemeMode.entries.toList(), { SettingsText.theme(it, lang) }) { s.theme = it }
        RowDivider()
        ToggleRow(SettingsText.pick("Kontrastní navigace ve dne", "High-contrast navigation in daytime", lang),
            FeatureRole.THEME, s.highContrastDayNav) { s.highContrastDayNav = it }
    }
    SettingsGroup(SettingsText.pick("Jazyk a jednotky", "Language & units", lang)) {
        PickRow(SettingsText.pick("Jazyk", "Language", lang), FeatureRole.LANGUAGE,
            s.appLanguage, AppLanguage.entries.toList(), { SettingsText.languageName(it) }) { s.appLanguage = it }
        RowDivider()
        PickRow(SettingsText.pick("Jednotky vzdálenosti", "Distance units", lang), FeatureRole.UNITS,
            s.units, UnitsMode.entries.toList(), { SettingsText.units(it, lang) }) { s.units = it }
        RowDivider()
        PickRow(SettingsText.pick("Cestovní režim", "Travel mode", lang), FeatureRole.UNITS,
            s.travelMode, TravelModeSetting.entries.toList(), { mode ->
                when (mode) {
                    TravelModeSetting.OFF -> SettingsText.pick("Vypnuto", "Off", lang)
                    TravelModeSetting.AUTO -> SettingsText.pick("Automaticky podle země", "Auto by country", lang)
                    TravelModeSetting.MANUAL_METRIC -> SettingsText.pick("Metrické", "Metric", lang)
                    TravelModeSetting.MANUAL_IMPERIAL -> SettingsText.pick("Imperiální", "Imperial", lang)
                }
            }) { s.travelMode = it }
    }
    QuickShortcutSettings()
}

/** H4: pin/unpin, reorder and reset the Home shortcut strip with 44dp controls. */
@Composable
private fun QuickShortcutSettings() {
    val s = AppSettings
    val lang = SettingsText.language
    val config = s.quickShortcutOrder
    fun label(id: QuickShortcutId): String = when (id) {
        QuickShortcutId.HOME -> SettingsText.pick("Domov", "Home", lang)
        QuickShortcutId.WORK -> SettingsText.pick("Práce", "Work", lang)
        QuickShortcutId.PARKING -> SettingsText.pick("Parkování", "Parking", lang)
        QuickShortcutId.FUEL -> SettingsText.pick("Palivo", "Fuel", lang)
        QuickShortcutId.FOOD -> SettingsText.pick("Jídlo", "Food", lang)
        QuickShortcutId.MORE -> SettingsText.pick("Další", "More", lang)
    }
    SettingsGroup(
        header = SettingsText.pick("Rychlé zkratky", "Quick shortcuts", lang),
        footer = SettingsText.pick(
            "Připněte nebo skryjte jednotlivé zkratky a změňte jejich pořadí. Zkratka Další zůstává vždy dostupná a změny se hned projeví na mapě.",
            "Pin or hide individual shortcuts and change their order. More always stays available and changes appear on the map immediately.",
            lang,
        ),
    ) {
        val visible = config.order.filter { it !in config.hidden }
        visible.forEachIndexed { index, id ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(label(id), fontSize = KType.body, fontWeight = FontWeight.Medium,
                    color = primaryText, modifier = Modifier.weight(1f), maxLines = 1)
                if (id != QuickShortcutId.MORE) {
                    Box(Modifier.size(44.dp).clip(CircleShape).tap {
                        s.quickShortcutOrder = QuickShortcuts.move(config, id, -1)
                    }.semantics {
                        contentDescription = SettingsText.pick("Posunout ${label(id)} výš", "Move ${label(id)} up", lang)
                    }, contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.KeyboardArrowUp, null, tint = if (index > 0) primaryText else secondaryText.copy(alpha = 0.75f),
                            modifier = Modifier.size(20.dp))
                    }
                    Box(Modifier.size(44.dp).clip(CircleShape).tap {
                        s.quickShortcutOrder = QuickShortcuts.move(config, id, 1)
                    }.semantics {
                        contentDescription = SettingsText.pick("Posunout ${label(id)} níž", "Move ${label(id)} down", lang)
                    }, contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.KeyboardArrowDown, null,
                            tint = if (index < visible.lastIndex) primaryText else secondaryText.copy(alpha = 0.75f),
                            modifier = Modifier.size(20.dp))
                    }
                    Box(Modifier.size(44.dp).clip(CircleShape).tap {
                        s.quickShortcutOrder = QuickShortcuts.hide(config, id)
                    }.semantics {
                        contentDescription = SettingsText.pick("Skrýt ${label(id)}", "Hide ${label(id)}", lang)
                    }, contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.VisibilityOff, null, tint = secondaryText, modifier = Modifier.size(20.dp))
                    }
                } else {
                    Text(SettingsText.pick("Vždy", "Always", lang), fontSize = 12.sp, color = secondaryText)
                }
            }
            if (index != visible.lastIndex) RowDivider()
        }
        if (config.hidden.isNotEmpty()) {
            RowDivider()
            Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(SettingsText.pick("Skryté zkratky", "Hidden shortcuts", lang),
                    fontSize = KType.caption, fontWeight = FontWeight.SemiBold, color = secondaryText)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    config.hidden.sortedBy { it.ordinal }.forEach { id ->
                        Row(
                            Modifier.heightIn(min = 44.dp).clip(CircleShape).background(Vela.chip(LocalDark.current))
                                .tap { s.quickShortcutOrder = QuickShortcuts.show(config, id) }
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(Icons.Filled.Visibility, null, tint = secondaryText, modifier = Modifier.size(16.dp))
                            Text(label(id), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = primaryText)
                        }
                    }
                }
            }
        }
        RowDivider()
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).tap {
                s.quickShortcutOrder = QuickShortcuts.resetConfig()
            }.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Filled.Refresh, null, tint = Aurora.accent(LocalDark.current), modifier = Modifier.size(20.dp))
            Text(SettingsText.pick("Obnovit výchozí zkratky", "Reset shortcuts to default", lang),
                fontSize = KType.body, fontWeight = FontWeight.SemiBold, color = primaryText)
        }
    }
}

/** H1: Voice & Sound owns every speech control, including the Waze voice toggle. */
@Composable
private fun VoiceSoundSettings(model: AppModel) {
    val s = AppSettings
    val lang = SettingsText.language
    SettingsGroup(
        header = SettingsText.pick("Hlas", "Voice", lang),
        footer = SettingsText.pick(
            "Vypnutím hlasu se zruší i režim pouze upozornění. Hlasitost a četnost platí pro navigaci i výstrahy.",
            "Turning voice off also clears alerts-only mode. Volume and frequency apply to guidance and alerts.",
            lang,
        ),
    ) {
        ToggleRow(
            SettingsText.pick("Hlasová navigace", "Voice guidance", lang),
            FeatureRole.VOICE, s.voice,
        ) { on ->
            s.voice = on
            if (!on) s.voiceAlertsOnly = false
            model.nav?.syncVoiceFromSettings()
        }
        RowDivider()
        ToggleRow(
            SettingsText.pick("Režim pouze upozornění", "Alerts-only mode", lang),
            FeatureRole.VOICE, s.voiceAlertsOnly,
            enabled = s.voice,
            detail = if (s.voice) SettingsText.pick(
                "Mluví jen výstrahy, ne odbočky.",
                "Only warnings speak, not turn instructions.",
                lang,
            ) else SettingsText.pick("Zapněte hlasovou navigaci.", "Turn voice guidance on first.", lang),
        ) {
            if (s.voice) {
                s.voiceAlertsOnly = it
                model.nav?.syncVoiceFromSettings()
            }
        }
        RowDivider()
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingLabel(SettingsText.pick("Četnost hlasu", "Voice frequency", lang), FeatureRole.VOICE)
            Segmented(
                VoiceFrequency.entries,
                s.voiceFrequency,
                {
                    when (it) {
                        VoiceFrequency.BRIEF -> SettingsText.pick("Stručné", "Brief", lang)
                        VoiceFrequency.NORMAL -> SettingsText.pick("Normální", "Normal", lang)
                        VoiceFrequency.DETAILED -> SettingsText.pick("Podrobné", "Detailed", lang)
                    }
                },
            ) { s.voiceFrequency = it }
        }
        RowDivider()
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingLabel(SettingsText.pick("Hlasitost", "Volume", lang), FeatureRole.VOICE)
            Segmented(
                VoiceVolume.entries,
                s.voiceVolume,
                {
                    when (it) {
                        VoiceVolume.QUIET -> SettingsText.pick("Tichá", "Quiet", lang)
                        VoiceVolume.NORMAL -> SettingsText.pick("Normální", "Normal", lang)
                        VoiceVolume.LOUD -> SettingsText.pick("Hlasitá", "Loud", lang)
                    }
                },
            ) { s.voiceVolume = it }
        }
    }
    SettingsGroup(SettingsText.pick("Waze", "Waze", lang)) {
        ToggleRow(
            SettingsText.pick("Hlasová upozornění Waze", "Waze voice alerts", lang),
            FeatureRole.VOICE, s.wazeVoice,
            detail = SettingsText.pick(
                "Policie a nehody mohou být ohlášeny i hlasem, pokud jsou hlášení Waze zapnutá.",
                "Police and crashes may also be spoken when Waze road alerts are on.",
                lang,
            ),
        ) { s.wazeVoice = it }
    }
}

@Composable
private fun PublicTransportSettings() {
    val s = AppSettings
    val lang = SettingsText.language
    SettingsGroup(
        header = SettingsText.pick("Zdroj v Česku", "Source in Czechia", lang),
        footer = SettingsText.pick(
            "Automaticky kombinuje zdroje podle možností: v Česku Oběhy pro zastávky, odjezdy, obohacení spojů a živé polohy, zatímco plánování A→B zůstává na Transitous. Spoje, které Oběhy nemají (například FlixBus), zůstávají z Transitous. Mimo Česko se používá Transitous. Ruční volby se nemění.",
            "Automatic combines by capability: inside Czechia Oběhy supplies stops, boards, exact-trip enrichment and live positions, while A→B planning stays with Transitous. Services absent from Oběhy (for example FlixBus) remain from Transitous. Outside Czechia Transitous is used. Manual choices are never migrated.",
            lang,
        ),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingLabel(SettingsText.pick("Česká veřejná doprava", "Czech public transport", lang), SettingsFeatureRoles.transitProvider)
            Segmented(TransitProvider.entries.toList(), s.transitSource, { SettingsText.transitProvider(it, lang) }) { s.transitSource = it }
            Text(
                when (s.transitSource) {
                    TransitProvider.AUTO -> SettingsText.pick(
                        "Automaticky: v Česku Oběhy pro zastávky, tabule, obohacení a živá vozidla; plánování a služby mimo Oběhy zůstávají na Transitous. Mimo Česko Transitous.",
                        "Automatic: inside Czechia Oběhy supplies stops, boards, enrichment and live vehicles; planning and services absent from Oběhy stay with Transitous. Outside Czechia, Transitous.",
                        lang,
                    )
                    TransitProvider.OBEHY -> SettingsText.pick(
                        "Oběhy: české zastávky, odjezdy, celé spoje a živá vozidla. Plánovač: Transitous.",
                        "Oběhy: Czech stops, departure boards, whole trips and live vehicles. Planner: Transitous.", lang,
                    )
                    TransitProvider.TRANSITOUS -> SettingsText.pick(
                        "Transitous: plánování po Evropě a tabule tam, kde je jeho feed má. Živé polohy vozidel nezveřejňuje.",
                        "Transitous: Europe-wide planning and boards where its feed has them. No live vehicle positions are published there.", lang,
                    )
                },
                fontSize = KType.caption, color = secondaryText,
            )
        }
    }
    SettingsGroup(
        header = SettingsText.pick("Vrstvy mapy", "Map layers", lang),
        footer = SettingsText.pick(
            "Tři přepínače jsou ve Vrstvách nezávislé: linky, zastávky a živá vozidla. Zastávky se ptají až při zoomu města a živá vozidla jen v použitelné mapové buňce; prázdná buňka to řekne místo předstírání chyby feedu.",
            "The three switches are independent in Layers: lines, stops and live vehicles. " +
                "Stops ask only at a city zoom and live vehicles only at a usable map cell; a valid empty cell says so instead of pretending the feed failed.",
            lang,
        ),
    ) {
        ToggleRow(SettingsText.pick("Linky MHD", "Transit lines", lang), SettingsFeatureRoles.transitLines, s.transitLines) { s.transitLines = it }
        RowDivider()
        ToggleRow(SettingsText.pick("Zastávky MHD", "Transit stops", lang), SettingsFeatureRoles.transitStops, s.transitStops) { s.transitStops = it }
        RowDivider()
        ToggleRow(
            SettingsText.pick("Živá vozidla MHD", "Live transit vehicles", lang),
            SettingsFeatureRoles.transitVehicles, s.transitVehicles,
            detail = when (s.transitSource) {
                TransitProvider.TRANSITOUS -> SettingsText.pick(
                    "Transitous živé polohy nezveřejňuje.", "Transitous publishes no live positions.", lang,
                )
                TransitProvider.OBEHY -> SettingsText.pick(
                    "Živé polohy jsou dostupné v Česku.", "Live positions are available in Czechia.", lang,
                )
                TransitProvider.AUTO -> SettingsText.pick(
                    "Automaticky použije Oběhy v Česku.", "Automatic uses Oběhy inside Czechia.", lang,
                )
            },
        ) { s.transitVehicles = it }
    }
}

@Composable
private fun CameraSettings() {
    val s = AppSettings
    val lang = SettingsText.language
    SettingsGroup(SettingsText.pick("Upozornění", "Warnings", lang)) {
        ToggleRow(
            SettingsText.pick("Říct, že je vpředu radar", "Say when a speed camera is ahead", lang),
            FeatureRole.CAMERA_WARNING, s.cameraWarnings,
            detail = if (AppSettings.camerasRestricted)
                SettingsText.pick("V této zemi může být upozornění na radary omezeno.", "Speed-camera warnings may be restricted in this country.", lang)
            else null,
        ) { s.cameraWarnings = it }
        RowDivider()
        ToggleRow(
            SettingsText.pick("Říct, když překročím rychlost", "Say when I'm over the speed limit", lang),
            FeatureRole.SPEED_LIMIT, s.speedingAlert,
        ) { s.speedingAlert = it }
    }
    SettingsGroup(
        SettingsText.pick("Zobrazit na mapě a trase", "Show on the map and route", lang),
        SettingsText.pick(
            "Polohy radarů pocházejí z OpenStreetMap, rychlostní radary také z mapy Waze, pokud jsou zapnutá Dopravní hlášení. Dohledové kamery nemusí číst značky a zobrazují se jen na mapě. Některé země, například Francie a Německo, upozornění na radary nepovolují.",
            "Camera locations come from OpenStreetMap, and speed cameras from Waze's map too while Road alerts are on. General surveillance cameras are not necessarily plate readers and are shown only on the map. Some countries, like France and Germany, don't allow warnings of speed cameras, so check before you turn the voice on there.",
            lang,
        ),
    ) {
        ToggleRow(SettingsText.pick("Rychlostní radary", "Speed cameras", lang), SettingsFeatureRoles.speedCameras, s.speedCameras) { s.speedCameras = it }
        RowDivider()
        ToggleRow(
            SettingsText.pick("Dohledové kamery", "Surveillance cameras", lang),
            SettingsFeatureRoles.surveillance, s.surveillanceCameras,
        ) { s.surveillanceCameras = it }
        RowDivider()
        ToggleRow(
            SettingsText.pick("Kamery na registrační značky", "License plate cameras", lang),
            SettingsFeatureRoles.plateCameras, s.plateCameras,
        ) { s.plateCameras = it }
    }
}

/** Settings › Live cameras: the camera dots on the map, which kinds, and the row on a route. */
@Composable
private fun LiveCamSettings() {
    val s = AppSettings
    val lang = SettingsText.language
    SettingsGroup(footer = SettingsText.pick(
        "Prohlédněte si nejnovější snímek z dopravních kamer a webkamer: klepněte na kameru na mapě nebo se podívejte na kamery na trase před cestou. Během jízdy se nezobrazují.",
        "See the latest photo from traffic cameras and webcams: tap a camera on the map, or look at the ones on your route before you go. Never shown while you're driving.",
        lang,
    )) {
        ToggleRow(SettingsText.pick("Živé kamery", "Live cameras", lang), SettingsFeatureRoles.liveCameras, s.liveCams) { s.liveCams = it }
    }
    if (s.liveCams) {
        SettingsGroup(
            SettingsText.pick("Zobrazit", "Show", lang),
            if (WindyKey.present)
                SettingsText.pick(
                    "Silniční kamery: National Highways, Transport for London, Traffic Scotland, Traffic Wales a TrafficWatch NI, podle OpenHighways. Webkamery: Windy.com, celosvětově.",
                    "Road cameras: National Highways, Transport for London, Traffic Scotland, Traffic Wales and TrafficWatch NI, listed by OpenHighways. Webcams: Windy.com, worldwide.",
                    lang,
                )
            else SettingsText.pick(
                "Silniční kamery: National Highways, Transport for London, Traffic Scotland, Traffic Wales a TrafficWatch NI, podle OpenHighways. Scénické webkamery v této verzi Kite nejsou nastavené.",
                "Road cameras: National Highways, Transport for London, Traffic Scotland, Traffic Wales and TrafficWatch NI, listed by OpenHighways. Scenic webcams aren't set up in this version of Kite yet.",
                lang,
            ),
        ) {
            ToggleRow(SettingsText.pick("Silniční kamery (UK)", "Road cameras (UK)", lang), FeatureRole.LIVE_ROAD_CAMERAS, s.liveRoadCams) { s.liveRoadCams = it }
            RowDivider()
            ToggleRow(
                SettingsText.pick("Scénické webkamery", "Scenic webcams", lang),
                FeatureRole.WEBCAMS, s.liveWebcams && WindyKey.present,
                enabled = WindyKey.present,
                detail = if (!WindyKey.present)
                    SettingsText.pick("V této verzi chybí klíč Windy.com.", "This build has no Windy.com key.", lang)
                else null,
            ) { s.liveWebcams = it }
            RowDivider()
            ToggleRow(
                SettingsText.pick("Kamery na trase", "Cameras on your route", lang),
                FeatureRole.ROUTE_CAMERAS, s.liveCamsOnRoute,
            ) { s.liveCamsOnRoute = it }
        }
        LiveCamStore.status?.let { st ->
            SettingsGroup {
                SettingsValueRow(SettingsText.pick("Seznam kamer", "Camera list", lang), FeatureRole.CONNECTION, st)
            }
        }
    }
}

@Composable
private fun MapSettings(model: AppModel) {
    val s = AppSettings
    val lang = SettingsText.language
    if (appleMapsAvailable) {
        SettingsGroup(
            header = SettingsText.pick("Vykreslování mapy", "Map renderer", lang),
            footer = SettingsText.pick(
                "Apple Maps vykresluje nativní iOS MKMapView, satelitní/hybridní snímky a atribuce. Na MapLibre lze kdykoli přepnout bez ztráty výběru, trasy nebo navigace.",
                "Apple Maps renders the native iOS MKMapView basemap, satellite/hybrid imagery and attribution. Switch to MapLibre at any time without losing your active selection, route or navigation.",
                lang,
            ),
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingLabel(SettingsText.pick("Vykreslování mapy", "Map engine", lang), SettingsFeatureRoles.map)
                Segmented(MapEngineKind.entries.toList(), s.mapEngine, { SettingsText.mapEngine(it, lang) }) { model.selectMapEngine(it) }
            }
        }
    }
    val googleReady = googlePlacesMapLayerAvailable
    SettingsGroup(
        header = SettingsText.pick("Místa na mapě", "Places on the map", lang),
        footer = when {
            s.mapEngine == MapEngineKind.MAPLIBRE ->
                SettingsText.pick(
                    "MapLibre kreslí vlastní místa z OpenStreetMap. Apple Places platí pro vykreslování Apple Maps; volba zůstane při přepnutí zpět. Hledání, uložená místa, kamery a hlášení mají vlastní zdroj.",
                    "MapLibre draws its own OpenStreetMap places. Apple Places applies to the Apple Map renderer; your choice is kept when you switch back. Search, saved places, cameras and alerts keep their own source.",
                    lang,
                )
            s.mapPlaces == MapPlaces.GOOGLE && !googleReady ->
                SettingsText.pick(
                    "Hledání Google funguje s nastaveným klíčem, ale tato verze neobsahuje autorizovanou vrstvu Places UI Kit. Google tak zůstává jen uloženou volbou; skutečná místa Apple zůstávají viditelná a klikatelná. Hledání, uložená místa, kamery, hlášení, MHD a trasy se nemění.",
                    "Google search keeps working with its configured key, but this build does not link an authorised Places UI Kit marker layer. The official GMSMarker UI is not an MKMapView marker source, and no Google Cloud map-layer authorization is configured here. Google therefore remains only a saved preference; Apple's real places stay visible and clickable. Search, saved places, cameras, alerts, transit and routes are unchanged.",
                    lang,
                )
            s.mapPlaces == MapPlaces.GOOGLE ->
                SettingsText.pick(
                    "Autorizovaná místa Google se zobrazují na mapě Apple s atribucí Google. Vlastní pasivní body zájmu Apple jsou skryté; hledání, uložená místa, kamery a hlášení mají vlastní zdroj.",
                    "Authorised Google Places are shown on the Apple map with Google attribution. Apple's own passive POIs are hidden; search, saved places, cameras and alerts keep their own source.",
                    lang,
                )
            else ->
                SettingsText.pick(
                    "Vlastní body zájmu Apple se zobrazují na mapě Apple a lze je otevřít v detailu Apple Maps. Hledání Google Places to neovlivní. Na MapLibre pocházejí místa z OpenStreetMap.",
                    "Apple's own points of interest are shown on the Apple map and can be tapped for their real Apple Maps detail. Google Places search is unaffected. On MapLibre, places come from OpenStreetMap.",
                    lang,
                )
        },
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingLabel(SettingsText.pick("Místa na mapě", "Places on the map", lang), FeatureRole.PLACES)
            Segmented(MapPlaces.entries.toList(), s.mapPlaces, { SettingsText.mapPlaces(it, lang) }) { s.mapPlaces = it }
            if (s.mapPlaces == MapPlaces.GOOGLE && !googleReady) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                    FeatureIconBox(FeatureRole.PLACES, size = 28)
                    Text(
                        SettingsText.pick(
                            "Vrstva míst Google není v této verzi dostupná",
                            "Google Places map layer unavailable in this build",
                            lang,
                        ) + if (googlePlacesApiKey != null)
                            SettingsText.pick(
                                " (vyhledávací klíč je nastaven, ale samotný klíč vrstvu nezprovozní).",
                                " (a search key is configured, but a key alone does not authorise or implement a map layer).",
                                lang,
                            )
                        else SettingsText.pick(
                            " (není nastaven žádný klíč Places API).",
                            " (no Places API key is configured).",
                            lang,
                        ),
                        fontSize = KType.subheadline, color = secondaryText,
                    )
                }
            }
        }
    }
    val apple = appleMapsAvailable && s.mapEngine == MapEngineKind.APPLE
    SettingsGroup(
        header = SettingsText.pick("Vrstvy a značky", "Layers & markers", lang),
        footer = SettingsText.pick(
            "Satelit a terén se týkají podkladu mapy. Značka polohy se mění okamžitě na obou vykreslovačích a zachovává přesný střed souřadnice.",
            "Satellite and terrain control the basemap. The location marker changes immediately on both renderers and keeps its exact geographic centre.",
            lang,
        ),
    ) {
        ToggleRow(SettingsText.pick("Satelitní / hybridní mapa", "Satellite / Hybrid map", lang),
            FeatureRole.SATELLITE, s.satellite) { s.satellite = it }
        RowDivider()
        ToggleRow(SettingsText.pick("Terén", "Terrain", lang), FeatureRole.TERRAIN,
            if (apple) s.appleTerrain else s.terrain) {
            if (apple) s.appleTerrain = it else s.terrain = it
        }
        RowDivider()
        PickRow(SettingsText.pick("3D a 2D mapa", "3D and 2D map", lang), FeatureRole.THREE_D,
            s.driveLook, MapLook.entries.toList(), { look ->
                when (look) {
                    MapLook.TILTED -> SettingsText.pick("3D pohled", "3D view", lang)
                    MapLook.FLAT -> SettingsText.pick("2D pohled", "2D view", lang)
                    MapLook.NORTH -> SettingsText.pick("Sever nahoře", "North up", lang)
                }
            }) { s.driveLook = it }
        RowDivider()
        ToggleRow(SettingsText.pick("Tlačítko parkování na mapě", "Parking button on the map", lang),
            FeatureRole.PARKING, s.parkingButton) { s.parkingButton = it }
        RowDivider()
        LocationMarkerPicker { model.mapTick++ }
    }
    SettingsGroup(
        header = SettingsText.pick("Při jízdě", "While driving", lang),
        footer = SettingsText.pick(
            "Kite se stále přibližuje v zatáčkách a oddaluje na dlouhých silnicích. Bližší ukazuje ulice větší; Širší ukazuje více silnice vpřed. Normální je původní chování Kite.",
            "Kite still zooms in for turns and out on long roads. Closer shows the streets bigger; Wider shows more road ahead. Normal is how Kite has always been.",
            lang,
        ),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingLabel(SettingsText.pick("Přiblížení mapy při jízdě", "Map zoom while driving", lang), FeatureRole.ZOOM)
            Segmented(MapZoom.entries.toList(), s.mapZoom, { SettingsText.mapZoom(it, lang) }) { s.mapZoom = it }
        }
    }
}

/** H3 picker with a live visual preview of all four marker styles. */
@Composable
private fun LocationMarkerPicker(onChanged: () -> Unit) {
    val s = AppSettings
    val lang = SettingsText.language
    val dark = LocalDark.current
    val backdrop = if (s.satellite) MarkerBackdrop.SATELLITE else if (dark) MarkerBackdrop.DARK else MarkerBackdrop.LIGHT
    Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SettingLabel(SettingsText.pick("Styl značky polohy", "Location marker style", lang), FeatureRole.PLACES)
        LocationMarkerStyle.entries.toList().chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { style ->
                    val spec = LocationMarkerStyles.spec(style, backdrop)
                    val on = s.locationMarkerStyle == style
                    Row(
                        Modifier.weight(1f).heightIn(min = 56.dp).clip(RoundedCornerShape(14.dp))
                            .background(if (on) Aurora.accent(dark).copy(alpha = 0.16f) else Vela.chip(dark))
                            .border(1.5.dp, if (on) Aurora.accent(dark) else Color.Transparent, RoundedCornerShape(14.dp))
                            .tap { s.locationMarkerStyle = style; onChanged() }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(Modifier.size(30.dp).clip(CircleShape).background(hex(spec.fill)),
                            contentAlignment = Alignment.Center) {
                            Icon(
                                when (style) {
                                    LocationMarkerStyle.CLASSIC -> Icons.Filled.Navigation
                                    LocationMarkerStyle.ARROW_3D -> Icons.Filled.ViewInAr
                                    LocationMarkerStyle.CAR -> Icons.Filled.DirectionsCar
                                    LocationMarkerStyle.WALKING_COMPASS -> Icons.Filled.Explore
                                },
                                null, tint = hex(spec.glyph), modifier = Modifier.size(17.dp),
                            )
                        }
                        Text(style.label(lang == AppLanguage.CS), fontSize = 13.sp,
                            fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                            color = primaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** A row of choices like the iPhone's segmented control: clear selected state, no heavy shadow. */
@Composable
fun <T> Segmented(options: List<T>, value: T, label: (T) -> String, set: (T) -> Unit) {
    val dark = LocalDark.current
    // Segments keep the full 48dp contract height INSIDE the container padding, and
    // more than three options scroll instead of truncating their labels at 320dp.
    val scrollable = options.size > 3
    Row(
        Modifier.fillMaxWidth().heightIn(min = (SettingsLayout.MIN_TOUCH_TARGET_DP + 6).dp)
            .clip(RoundedCornerShape(12.dp)).background(Vela.chip(dark)).padding(3.dp)
            .then(if (scrollable) Modifier.horizontalScroll(rememberScrollState()) else Modifier),
    ) {
        options.forEach { o ->
            val on = o == value
            Box(
                Modifier
                    .then(if (scrollable) Modifier.widthIn(min = 88.dp) else Modifier.weight(1f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (on) Vela.surface(dark) else Color.Transparent)
                    .border(1.dp, if (on) Aurora.activeBorder(dark) else Color.Transparent, RoundedCornerShape(9.dp))
                    .tap { set(o) }
                    .semantics { selected = on; contentDescription = label(o) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label(o), fontSize = 14.sp,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (on) primaryText else secondaryText,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun PlacesSettings(model: AppModel) {
    val s = AppSettings
    val lang = SettingsText.language
    SettingsGroup(footer = SettingsText.pick(
        "Domov a práce se používají pro jednoklepnuté trasy.",
        "Home and work are used for one-tap routes.",
        lang,
    )) {
        SettingsActionRow(
            SettingsText.pick("Domov", "Home", lang), FeatureRole.HOME,
            value = s.home?.name ?: SettingsText.pick("Nastavit", "Set", lang),
            onClick = { model.picking = PickKind.HOME },
        )
        RowDivider()
        SettingsActionRow(
            SettingsText.pick("Práce", "Work", lang), FeatureRole.WORK,
            value = s.work?.name ?: SettingsText.pick("Nastavit", "Set", lang),
            onClick = { model.picking = PickKind.WORK },
        )
    }
}

/**
 * V2 A2: Settings → Kite AI. Off by default; the downloaded model and Apple on-device model
 * are the only engines (never cloud). Ordinary search stays available in every state.
 */
@Composable
private fun KiteAiSettings(model: AppModel) {
    val s = AppSettings
    val lang = SettingsText.language
    val coordinator = model.kiteAiCoordinator
    val languageCode = if (lang == AppLanguage.CS) "cs" else "en"
    val manifest = KiteAiModelManifest.TRUSTED
    val requiredMb = (manifest.requiredFreeSpaceBytes(0) + 1024 * 1024 - 1) / (1024 * 1024)
    var tick by remember { mutableIntStateOf(0) }
    var confirmCellular by remember { mutableStateOf(false) }
    val snapshot = remember(tick) { coordinator.downloadState() }
    val caps = remember(tick) { coordinator.capabilities(languageCode) }

    LaunchedEffect(snapshot?.state) {
        if (snapshot?.state == KiteAiLifecycleState.DOWNLOADING ||
            snapshot?.state == KiteAiLifecycleState.VERIFYING
        ) {
            while (true) {
                delay(600)
                tick++
            }
        }
    }

    fun attemptStart(cellularConfirmed: Boolean) {
        val result = coordinator.startDownload(cellularConfirmed)
        if (result == KiteAiStartResult.CELLULAR_CONFIRMATION_REQUIRED) confirmCellular = true
        tick++
    }

    val appleNote = when {
        caps.appleFoundationAvailable && caps.appleFoundationLanguageSupported ->
            SettingsText.pick(
                "Apple model na zařízení je pro tento jazyk dostupný.",
                "Apple on-device model is available for this language.",
                lang,
            )
        caps.appleFoundationAvailable ->
            SettingsText.pick(
                "Apple model není pro tento jazyk dostupný — použije se stažený model nebo běžné zkratky.",
                "Apple model is not available for this language — the downloaded model or standard shortcuts will be used.",
                lang,
            )
        else -> SettingsText.pick(
            "Apple model na tomto zařízení není dostupný (např. iPhone 14 bez Apple Intelligence). Volba na zařízení je stažený model.",
            "Apple on-device model is unavailable on this device (e.g. iPhone 14 without Apple Intelligence). The on-device option here is the downloaded model.",
            lang,
        )
    }

    if (confirmCellular) {
        AlertDialog(
            onDismissRequest = { confirmCellular = false },
            title = { Text(SettingsText.pick("Stáhnout přes mobilní data?", "Download over mobile data?", lang)) },
            text = {
                Text(
                    SettingsText.pick(
                        "Model má asi 639 MB. Stáhnout přes mobilní síť?",
                        "The model is about 639 MB. Download it over your mobile network?",
                        lang,
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmCellular = false
                    attemptStart(cellularConfirmed = true)
                }) { Text(SettingsText.pick("Stáhnout", "Download", lang)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmCellular = false }) {
                    Text(SettingsText.pick("Zrušit", "Cancel", lang))
                }
            },
        )
    }

    SettingsGroup(
        header = SettingsText.pick("Kite AI na zařízení", "Kite AI on this device", lang),
        footer = SettingsText.pick(
            "Zůstává přesně ve vašem telefonu: vaše dotazy, zpracování Domova/Práce (řeší se lokálně, adresy se nikam neposílají), váhy modelu ani historie promptů. Žádná cloudová AI, žádné logování promptů. Běžné požadavky na mapy, místa a trasy dál používají síť jako dosud — to je oddělené a viditelné v nastavení soukromí.",
            "Stays strictly on your phone: your prompts, Home/Work resolution (solved locally; addresses are never sent anywhere), model weights, and prompt history (none is kept). Zero cloud AI, zero prompt logging. Ordinary map, place and routing requests still use the network as before — that is separate and visible in Privacy settings.",
            lang,
        ),
    ) {
        ToggleRow(
            SettingsText.pick("Zapnout Kite AI", "Enable Kite AI", lang),
            FeatureRole.KITE_AI, s.aiEnabled,
            detail = SettingsText.pick(
                "Vypnuto ve výchozím stavu. Vypnutí zruší stahování a uvolní model z paměti.",
                "Off by default. Turning it off cancels any download and unloads the model.",
                lang,
            ),
        ) { coordinator.setEnabled(it); tick++ }
        RowDivider()
        SettingsValueRow(
            SettingsText.pick("Model", "Model"),
            FeatureRole.KITE_AI,
            manifest.displayName,
            detail = "Qwen3-0.6B-Q8_0.gguf · ~639 MB",
        )
        RowDivider()
        SettingsValueRow(
            SettingsText.pick("Volné místo potřeba", "Free space required"),
            FeatureRole.KITE_AI,
            "~$requiredMb MB",
        )
        RowDivider()
        SettingsValueRow(
            SettingsText.pick("Licence", "License"),
            FeatureRole.KITE_AI,
            "Apache-2.0",
            detail = SettingsText.pick("Qwen Team", "Qwen Team", lang),
        )
    }

    SettingsGroup(
        header = SettingsText.pick("Poskytovatel a stahování", "Engine & download"),
        footer = appleNote,
    ) {
        PickRow(
            title = SettingsText.pick("Poskytovatel AI", "AI engine", lang),
            role = FeatureRole.KITE_AI,
            value = s.aiEngine,
            options = listOf(
                KiteAiEngine.AUTO_LOCAL,
                KiteAiEngine.DOWNLOADED_LLAMA,
                KiteAiEngine.APPLE_FOUNDATION,
            ),
            label = { SettingsText.kiteAiEngine(it, lang) },
        ) { s.aiEngine = it }
        RowDivider()
        ToggleRow(
            SettingsText.pick("Pouze Wi-Fi", "Wi-Fi only", lang),
            FeatureRole.KITE_AI, s.aiWifiOnly,
            detail = SettingsText.pick(
                "Stahování přes mobilní data vyžaduje vaše potvrzení.",
                "Mobile-data downloads ask for your explicit confirmation first.",
                lang,
            ),
        ) { s.aiWifiOnly = it }
    }

    SettingsGroup(
        header = SettingsText.pick("Stažený model", "Downloaded model"),
        footer = SettingsText.pick(
            "Běžné vyhledávání zůstává dostupné vždy — i během stahování, ověřování i při vypnuté AI.",
            "Normal search remains available at all times — during download, verification, and with AI off.",
            lang,
        ),
    ) {
        val state = snapshot?.state
        val progressMb = ((snapshot?.downloadedBytes ?: 0L) + 1024 * 1024 - 1) / (1024 * 1024)
        val totalMb = (manifest.byteCount + 1024 * 1024 - 1) / (1024 * 1024)
        if (state == KiteAiLifecycleState.DOWNLOADING || state == KiteAiLifecycleState.VERIFYING) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                LinearProgressIndicator(
                    progress = { (snapshot?.progressFraction ?: 0.0).toFloat() },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    if (state == KiteAiLifecycleState.VERIFYING)
                        SettingsText.pick("Ověřování staženého souboru…", "Verifying the download…", lang)
                    else "$progressMb / $totalMb MB",
                    fontSize = KType.caption, color = secondaryText,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            RowDivider()
        }
        SettingsValueRow(
            SettingsText.pick("Stav", "Status"),
            FeatureRole.KITE_AI,
            when (state) {
                KiteAiLifecycleState.INSTALLED -> SettingsText.pick("Nainstalován", "Installed", lang)
                KiteAiLifecycleState.DOWNLOADING -> SettingsText.pick("Stahuje se", "Downloading", lang)
                KiteAiLifecycleState.PAUSED -> SettingsText.pick("Pozastaveno", "Paused", lang)
                KiteAiLifecycleState.VERIFYING -> SettingsText.pick("Ověřování", "Verifying", lang)
                KiteAiLifecycleState.FAILED -> SettingsText.pick(
                    "Selhalo (${snapshot?.failure?.name ?: "?"})", "Failed (${snapshot?.failure?.name ?: "?"})", lang,
                )
                else -> SettingsText.pick("Nestáhnut", "Not downloaded", lang)
            },
        )
        if (state != KiteAiLifecycleState.INSTALLED && state != KiteAiLifecycleState.DOWNLOADING &&
            state != KiteAiLifecycleState.VERIFYING
        ) {
            RowDivider()
            SettingsActionRow(
                if (state == KiteAiLifecycleState.PAUSED || state == KiteAiLifecycleState.FAILED)
                    SettingsText.pick("Pokračovat / Opakovat stahování", "Resume / Retry download", lang)
                else SettingsText.pick("Stáhnout model", "Download model", lang),
                FeatureRole.KITE_AI,
                detail = if (s.aiEnabled) null else SettingsText.pick(
                    "Nejdřív zapněte Kite AI výše.",
                    "Turn on Kite AI above first.",
                    lang,
                ),
                showChevron = false,
                enabled = s.aiEnabled,
            ) { attemptStart(cellularConfirmed = false) }
        }
        if (state == KiteAiLifecycleState.DOWNLOADING) {
            RowDivider()
            SettingsActionRow(
                SettingsText.pick("Pozastavit stahování", "Pause download", lang),
                FeatureRole.KITE_AI, showChevron = false,
            ) { coordinator.pauseDownload(); tick++ }
            RowDivider()
            SettingsActionRow(
                SettingsText.pick("Zrušit stahování", "Cancel download", lang),
                FeatureRole.KITE_AI, showChevron = false,
            ) { coordinator.cancelDownload(); tick++ }
        }
        if (state == KiteAiLifecycleState.INSTALLED ||
            state == KiteAiLifecycleState.PAUSED || state == KiteAiLifecycleState.FAILED
        ) {
            RowDivider()
            SettingsActionRow(
                SettingsText.pick("Odstranit model", "Remove model", lang),
                FeatureRole.KITE_AI,
                detail = SettingsText.pick(
                    "Smaže stažené váhy i částečné soubory. Bez vašeho zásahu se nic znovu nestáhne.",
                    "Deletes the downloaded weights and partial files. Nothing re-downloads without your action.",
                    lang,
                ),
                showChevron = false,
            ) { coordinator.removeModel(); tick++ }
        }
    }
}

@Composable
private fun PrivacySettings(model: AppModel) {
    val s = AppSettings
    val lang = SettingsText.language
    val czech = lang == AppLanguage.CS
    val hasPlacesKey = googlePlacesApiKey != null
    val mapLayerReady = googlePlacesMapLayerAvailable
    var pending by remember { mutableStateOf<PrivacyClearAction?>(null) }
    var clearHomeWork by remember { mutableStateOf(false) }
    val state = model.privacyDataState()
    SettingsGroup(
        header = SettingsText.pick("Hledání a zdroj míst", "Search & Places source", lang),
        footer = if (hasPlacesKey)
            SettingsText.pick(
                "V konfiguraci aplikace byl nalezen klíč Google Places API. Otevřený záložní zdroj (OpenStreetMap/Photon) zůstává dostupný.",
                "Google Places API key detected in app configuration. Open-data fallback (OpenStreetMap/Photon) remains available whenever needed.",
                lang,
            )
        else SettingsText.pick(
            "Vypnuto (výchozí): používá vestavěné hledání Google, fotografie a hodnocení s automatickým záložním zdrojem OpenStreetMap/Photon. Zapnuto: pouze otevřená data OpenStreetMap.",
            "Off (default): uses Kite's built-in Google search, photos and ratings with automatic OpenStreetMap/Photon fallback. On: strictly OpenStreetMap open data only.",
            lang,
        ),
    ) {
        ToggleRow(
            SettingsText.pick("Používat pouze otevřená data (bez Google)", "Use open data only (without Google)", lang),
            FeatureRole.PRIVACY, s.noGoogle,
            detail = if (s.noGoogle)
                SettingsText.pick("Hledání a trasy používají otevřená data.", "Search and routes use open data only.", lang)
            else null,
        ) { s.noGoogle = it }
        RowDivider()
        ToggleRow(
            SettingsText.pick("Soukromý režim", "Private mode", lang),
            FeatureRole.PRIVACY, s.privateMode,
            detail = SettingsText.pick(
                "Zastaví ukládání historie cest a okamžitě zruší sdílení cesty. Nová sdílení jsou zablokovaná.",
                "Stops trip-history recording and revokes live trip sharing immediately. New shares are blocked.",
                lang,
            ),
        ) { model.setPrivateMode(it) }
        RowDivider()
        SettingsValueRow(
            SettingsText.pick("Oficiální Places UI Kit", "Official Places UI Kit", lang),
            FeatureRole.PLACES,
            when {
                mapLayerReady -> SettingsText.pick("Vrstva připravena", "Layer ready", lang)
                hasPlacesKey -> SettingsText.pick("Jen klíč · vrstva nedostupná", "Key only · layer unavailable", lang)
                else -> SettingsText.pick("Nenastaveno", "Not configured", lang)
            },
        )
    }
    SettingsGroup(
        header = SettingsText.pick("Využití polohy", "Location usage", lang),
        footer = SettingsText.pick(
            "Poloha se zpracovává jen na tomto zařízení pro zobrazení vaší pozice, střed mapy a navigaci. Kite ji neposílá na vlastní servery. Oprávnění můžete kdykoli změnit v systémovém nastavení.",
            "Location is processed only on this device to show your position, centre the map and guide you. Kite does not send it to our own servers. You can change the permission at any time in system settings.",
            lang,
        ),
    ) {
        SettingsValueRow(
            SettingsText.pick("Stav oprávnění", "Permission state", lang),
            FeatureRole.PRIVACY,
            when {
                LocationService.authorized && LocationService.reducedAccuracy ->
                    SettingsText.pick("Povoleno · přibližná poloha", "Allowed · approximate", lang)
                LocationService.authorized -> SettingsText.pick("Povoleno", "Allowed", lang)
                LocationService.systemOff -> SettingsText.pick("Vypnuto v systému", "Off in system settings", lang)
                LocationService.denied -> SettingsText.pick("Zamítnuto", "Denied", lang)
                else -> SettingsText.pick("Zatím nevybráno", "Not chosen yet", lang)
            },
        )
        RowDivider()
        SettingsActionRow(
            SettingsText.pick("Otevřít systémové nastavení", "Open system settings", lang),
            FeatureRole.PRIVACY,
            detail = SettingsText.pick(
                "Otevře oprávnění aplikace nebo systémový přepínač polohy.",
                "Opens the app permission page or the phone's location switch.",
                lang,
            ),
            onClick = {
                if (LocationService.systemOff) Phone.openLocationSettings()
                else LocationService.openSettings()
            },
        )
    }
    SettingsGroup(
        header = SettingsText.pick("Vymazat data", "Clear data", lang),
        footer = SettingsText.pick(
            "Každá akce nejprve ukáže přesný počet nebo velikost a vysvětlí, co se odstraní a co zůstane. Mazání je nevratné.",
            "Every action first shows the exact count or size and explains what is removed and what stays. Deletion cannot be undone.",
            lang,
        ),
    ) {
        PrivacyClearAction.entries.forEachIndexed { index, action ->
            SettingsActionRow(
                PrivacyControlPolicy.title(action, czech),
                FeatureRole.PRIVACY,
                detail = PrivacyControlPolicy.summary(action, state, czech),
                onClick = {
                    clearHomeWork = false
                    pending = action
                },
            )
            if (index != PrivacyClearAction.entries.lastIndex) RowDivider()
        }
    }
    pending?.let { action ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(PrivacyControlPolicy.title(action, czech)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(PrivacyControlPolicy.summary(action, state, czech),
                        fontWeight = FontWeight.Bold, color = primaryText)
                    Text(PrivacyControlPolicy.consequence(action, czech), color = secondaryText)
                    if (action == PrivacyClearAction.SAVED_PLACES_AND_COLLECTIONS) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = clearHomeWork, onCheckedChange = { clearHomeWork = it })
                            Text(SettingsText.pick("Smazat také Domov a Práci", "Also clear Home and Work", lang))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    when (action) {
                        PrivacyClearAction.TRIP_HISTORY -> model.clearTripHistory()
                        PrivacyClearAction.RECENTS -> model.clearRecents()
                        PrivacyClearAction.SAVED_PLACES_AND_COLLECTIONS ->
                            model.clearSavedPlacesAndCollections(clearHomeWork)
                        PrivacyClearAction.MAP_AND_OFFLINE_CACHE -> model.clearMapAndOfflineCache()
                    }
                    pending = null
                }) {
                    Text(SettingsText.pick("Smazat", "Clear", lang), color = Color(0xFFB91C1C))
                }
            },
            dismissButton = {
                TextButton(onClick = { pending = null }) {
                    Text(SettingsText.pick("Zrušit", "Cancel", lang))
                }
            },
        )
    }
}

private fun tripModeLabel(mode: String, lang: AppLanguage): String = when (mode) {
    "DRIVE" -> SettingsText.pick("Jízda", "Driving", lang)
    "WALK" -> SettingsText.pick("Pěšky", "Walking", lang)
    "BIKE" -> SettingsText.pick("Kolo", "Cycling", lang)
    "TRANSIT" -> SettingsText.pick("MHD", "Public transport", lang)
    else -> mode
}

/** G8/G9 local trip history + reconciled statistics (never recorded in private mode). */
@Composable
private fun TripHistorySettings(model: AppModel) {
    val lang = SettingsText.language
    val s = AppSettings
    var period by remember { mutableStateOf(TripStatsPeriod.WEEK) }
    var confirmClear by remember { mutableStateOf(false) }
    val now = nowMillis()
    val tzOffsetMinutes = kotlinx.datetime.TimeZone.currentSystemDefault()
        .offsetAt(kotlin.time.Instant.fromEpochMilliseconds(now)).totalSeconds / 60
    val stats = TripStatisticsCalculator.summarize(s.tripHistory, period, now, tzOffsetMinutes)
    SettingsGroup(
        header = SettingsText.pick("Historie cest a statistiky", "Trip history & statistics", lang),
        footer = if (s.privateMode) {
            SettingsText.pick(
                "Soukromý režim je zapnutý — nové cesty se neukládají.",
                "Private mode is on — new trips aren't recorded.",
                lang,
            )
        } else {
            SettingsText.pick(
                "Cesty zůstávají jen v tomto telefonu. Vyloučené cesty se do statistik nepočítají.",
                "Trips stay only on this phone. Excluded trips never count toward statistics.",
                lang,
            )
        },
    ) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TripStatsPeriod.entries.forEach { option ->
                val active = period == option
                val label = when (option) {
                    TripStatsPeriod.DAY -> SettingsText.pick("Den", "Day", lang)
                    TripStatsPeriod.WEEK -> SettingsText.pick("Týden", "Week", lang)
                    TripStatsPeriod.MONTH -> SettingsText.pick("Měsíc", "Month", lang)
                }
                Row(
                    Modifier.heightIn(min = 44.dp).clip(CircleShape)
                        .background(if (active) Aurora.accent(LocalDark.current) else Vela.chip(LocalDark.current))
                        .tap { period = option }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        label, fontSize = 13.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = if (active) Color.White else primaryText, maxLines = 1,
                    )
                }
            }
        }
        SettingsValueRow(
            SettingsText.pick("Celkem", "Total", lang),
            FeatureRole.NAVIGATION,
            "${TripStatisticsCalculator.formatDistance(stats.totalDistanceMeters, Fmt.metric)} · ${Fmt.duration(stats.totalDurationSeconds)} · ${stats.tripCount}",
        )
        stats.perMode.entries.sortedBy { it.key }.forEach { (mode, modeStats) ->
            RowDivider()
            SettingsValueRow(
                tripModeLabel(mode, lang),
                FeatureRole.NAVIGATION,
                "${TripStatisticsCalculator.formatDistance(modeStats.distanceMeters, Fmt.metric)} · ${modeStats.tripCount}",
            )
        }
        if (s.tripHistory.isEmpty()) {
            HorizontalDivider()
            Text(
                SettingsText.pick("Zatím žádné zaznamenané cesty.", "No recorded trips yet.", lang),
                fontSize = KType.footnote, color = secondaryText,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
        var expandedTripId by remember { mutableStateOf<String?>(null) }
        s.tripHistory.forEach { entry ->
            HorizontalDivider()
            Column(
                Modifier.fillMaxWidth()
                    .tap { expandedTripId = if (expandedTripId == entry.id) null else entry.id }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val modeIcon = when (entry.mode) {
                    "WALK" -> Icons.AutoMirrored.Filled.DirectionsWalk
                    "BIKE" -> Icons.AutoMirrored.Filled.DirectionsBike
                    "TRANSIT" -> Icons.Filled.Tram
                    else -> Icons.Filled.DirectionsCar
                }
                Icon(modeIcon, null, tint = secondaryText, modifier = Modifier.size(20.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        listOfNotNull(
                            entry.destinationName.takeIf { it.isNotBlank() },
                            entry.routeSummary.takeIf { it.isNotBlank() },
                        ).joinToString(" · ").ifBlank { tripModeLabel(entry.mode, lang) },
                        fontSize = KType.subheadline, fontWeight = FontWeight.SemiBold, color = primaryText,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${Fmt.time(entry.startedAtMillis)} · ${TripStatisticsCalculator.formatDistance(entry.distanceMeters, Fmt.metric)} · ${Fmt.duration(entry.durationSeconds)}",
                        fontSize = KType.caption2, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Switch(
                    checked = !entry.excludedFromStats,
                    onCheckedChange = {
                        s.tripHistory = TripHistoryStore.toggleExcluded(s.tripHistory, entry.id)
                    },
                    modifier = Modifier.semantics {
                        contentDescription = SettingsText.pick(
                            "Počítat do statistik", "Count in statistics", lang,
                        )
                    },
                )
                IconButton(onClick = { model.exportTripGpx(entry) }, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Filled.Share, SettingsText.pick("Exportovat GPX", "Export GPX", lang),
                        tint = secondaryText, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { s.tripHistory = TripHistoryStore.delete(s.tripHistory, entry.id) },
                    modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Filled.Delete, SettingsText.pick("Smazat cestu", "Delete trip", lang),
                        tint = secondaryText, modifier = Modifier.size(18.dp))
                }
            }
            if (expandedTripId == entry.id) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        "${tripModeLabel(entry.mode, lang)} · ${entry.originName} → ${entry.destinationName}",
                        fontSize = KType.caption, color = secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${Fmt.time(entry.startedAtMillis)} → ${Fmt.time(entry.endedAtMillis)} · " +
                            "${TripStatisticsCalculator.formatDistance(entry.distanceMeters, Fmt.metric)} · " +
                            Fmt.duration(entry.durationSeconds),
                        fontSize = KType.caption2, color = secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    if (entry.routeSummary.isNotBlank()) {
                        Text(entry.routeSummary, fontSize = KType.caption2, color = secondaryText, maxLines = 2)
                    }
                    Text(
                        if (entry.excludedFromStats) {
                            SettingsText.pick("Vyloučeno ze statistik", "Excluded from statistics", lang)
                        } else {
                            SettingsText.pick("Počítáno do statistik", "Counted in statistics", lang)
                        },
                        fontSize = KType.caption2, color = secondaryText,
                    )
                }
            }
            }
        }
        if (s.tripHistory.isNotEmpty()) {
            HorizontalDivider()
            SettingsActionRow(
                SettingsText.pick("Smazat celou historii", "Clear all history", lang),
                FeatureRole.PRIVACY,
                showChevron = false,
            ) { confirmClear = true }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(SettingsText.pick("Smazat celou historii cest?", "Clear all trip history?", lang)) },
            text = {
                val czech = lang == AppLanguage.CS
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(PrivacyControlPolicy.summary(PrivacyClearAction.TRIP_HISTORY, model.privacyDataState(), czech),
                        fontWeight = FontWeight.Bold, color = primaryText)
                    Text(PrivacyControlPolicy.consequence(PrivacyClearAction.TRIP_HISTORY, czech), color = secondaryText)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    model.clearTripHistory()
                    confirmClear = false
                }) { Text(SettingsText.pick("Smazat vše", "Clear all", lang)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text(SettingsText.pick("Zrušit", "Cancel", lang))
                }
            },
        )
    }
}

private fun offlineBytesText(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
    else -> fmt("%.1f MB", bytes / (1024.0 * 1024.0))
}

/**
 * G6 Offline & storage (groundwork for the Stage H1 section): licensed OSM road
 * context only — Apple/Google/Esri/Waze bulk downloads are blocked by provider terms.
 */
@Composable
fun OfflineStorageSettings(model: AppModel) {
    val lang = SettingsText.language
    val czech = lang == AppLanguage.CS
    val s = AppSettings
    val regions = s.offlineRegions
    val totalBytes = OfflineRegionStore.totalActualBytes(regions)
    val estimate = model.offlineViewportBounds()?.let { OfflineRegionEstimator.estimate(it) }
    var confirmDelete by remember { mutableStateOf<OfflineRegion?>(null) }
    var confirmClearAll by remember { mutableStateOf(false) }
    SettingsGroup(
        header = SettingsText.pick("Offline a úložiště", "Offline & storage", lang),
        footer = SettingsText.pick(
            "Offline funguje jen silniční kontext OpenStreetMap (licence ODbL, © přispěvatelé OpenStreetMap) a vaše uložené trasy. Mapy Apple, satelitní snímky Esri a data Waze vyžadují online přístup podle podmínek poskytovatelů — nestahují se offline.",
            "Offline covers only OpenStreetMap road context (ODbL, © OpenStreetMap contributors) and your saved routes. Apple Maps, Esri satellite imagery and Waze feeds require online access under their providers' terms — they are never downloaded for offline use.",
            lang,
        ),
    ) {
        SettingsValueRow(
            SettingsText.pick("Využité úložiště", "Storage used", lang),
            FeatureRole.DIAGNOSTICS,
            "${offlineBytesText(totalBytes)} · ${regions.size}",
        )
        HorizontalDivider()
        if (estimate != null) {
            Text(
                SettingsText.pick(
                    "Aktuální pohled: ${estimate.areaKm2.toLong()} km² · přibližně ${offlineBytesText(estimate.estimatedBytes)}",
                    "Current view: ${estimate.areaKm2.toLong()} km² · about ${offlineBytesText(estimate.estimatedBytes)}",
                    lang,
                ),
                fontSize = KType.footnote, color = secondaryText,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
            if (!estimate.withinCap) {
                Text(
                    OfflineProviderPolicy.rejectionReason(
                        OfflineProvider.OPENSTREETMAP,
                        model.offlineViewportBounds() ?: SignalBounds(0.0, 0.0, 0.0, 0.0), czech,
                    ) ?: "",
                    fontSize = KType.footnote, color = Vela.closed,
                    modifier = Modifier.padding(horizontal = 14.dp),
                )
            }
        }
        SettingsActionRow(
            SettingsText.pick("Uložit aktuální oblast mapy", "Save current map area", lang),
            FeatureRole.DIAGNOSTICS,
            detail = estimate?.let {
                if (it.withinCap) offlineBytesText(it.estimatedBytes)
                else SettingsText.pick("Nad limitem ${OfflineProviderPolicy.MAX_AREA_KM2.toLong()} km²", "Over the ${OfflineProviderPolicy.MAX_AREA_KM2.toLong()} km² cap", lang)
            },
            showChevron = false,
            enabled = estimate?.withinCap == true,
        ) { model.saveCurrentMapAreaOffline() }
        if (regions.isEmpty()) {
            HorizontalDivider()
            Text(
                SettingsText.pick("Žádné offline oblasti.", "No offline regions yet.", lang),
                fontSize = KType.footnote, color = secondaryText,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
        regions.forEach { region ->
            HorizontalDivider()
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            region.name.ifBlank { SettingsText.pick("Offline oblast", "Offline region", lang) },
                            fontSize = KType.subheadline, fontWeight = FontWeight.SemiBold, color = primaryText,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        val ageText = region.downloadedAtMillis?.let { at ->
                            val days = ((nowMillis() - at) / 86_400_000L).coerceAtLeast(0L)
                            if (czech) "před $days dny" else "$days days old"
                        }
                        Text(
                            listOfNotNull(
                                when (region.status) {
                                    OfflineRegionStatus.ESTIMATED -> SettingsText.pick("Odhadnuto", "Estimated", lang)
                                    OfflineRegionStatus.DOWNLOADING -> SettingsText.pick("Stahuji…", "Downloading…", lang)
                                    OfflineRegionStatus.READY -> SettingsText.pick("Připraveno", "Ready", lang)
                                    OfflineRegionStatus.FAILED -> SettingsText.pick("Selhalo", "Failed", lang)
                                    OfflineRegionStatus.CANCELLED -> SettingsText.pick("Zrušeno", "Cancelled", lang)
                                },
                                offlineBytesText(if (region.actualBytes > 0) region.actualBytes else region.estimatedBytes),
                                ageText,
                                region.licenseAttribution.takeIf { it.isNotBlank() },
                                if (region.isStale(nowMillis())) SettingsText.pick("Zastaralé", "Stale") else null,
                            ).joinToString(" · "),
                            fontSize = KType.caption2,
                            color = if (region.isStale(nowMillis())) Vela.closed else secondaryText,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                region.errorMessage?.let { message ->
                    Text(message, fontSize = KType.caption2, color = Vela.closed, maxLines = 2)
                }
                if (region.status == OfflineRegionStatus.DOWNLOADING) {
                    LinearProgressIndicator(
                        progress = { region.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 6.dp),
                    )
                    TextButton(
                        onClick = { model.cancelOfflineDownload(region.id) },
                        modifier = Modifier.heightIn(min = 44.dp),
                    ) {
                        Icon(Icons.Filled.Close, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(SettingsText.pick("Zrušit stahování", "Cancel download", lang))
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(
                            onClick = { model.refreshOfflineRegion(region.id) },
                            modifier = Modifier.heightIn(min = 44.dp),
                        ) {
                            Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(SettingsText.pick("Obnovit", "Refresh", lang))
                        }
                        TextButton(
                            onClick = { confirmDelete = region },
                            modifier = Modifier.heightIn(min = 44.dp),
                        ) {
                            Icon(Icons.Filled.Delete, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(SettingsText.pick("Smazat", "Delete", lang))
                        }
                    }
                }
            }
        }
        if (regions.isNotEmpty()) {
            HorizontalDivider()
            SettingsActionRow(
                SettingsText.pick("Smazat všechny offline oblasti", "Clear all offline regions", lang),
                FeatureRole.DIAGNOSTICS,
                showChevron = false,
            ) { confirmClearAll = true }
        }
    }
    if (confirmClearAll) {
        AlertDialog(
            onDismissRequest = { confirmClearAll = false },
            title = { Text(SettingsText.pick("Smazat všechny offline oblasti?", "Clear all offline regions?", lang)) },
            text = {
                Text(
                    SettingsText.pick(
                        "Všechny offline oblasti a jejich uložená data (${offlineBytesText(totalBytes)}) budou odstraněny.",
                        "All offline regions and their stored data (${offlineBytesText(totalBytes)}) will be removed.",
                        lang,
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    model.clearAllOfflineRegions()
                    confirmClearAll = false
                }) { Text(SettingsText.pick("Smazat vše", "Clear all", lang)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearAll = false }) {
                    Text(SettingsText.pick("Zrušit", "Cancel", lang))
                }
            },
        )
    }
    confirmDelete?.let { region ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(SettingsText.pick("Smazat offline oblast?", "Delete offline region?", lang)) },
            text = {
                Text(
                    SettingsText.pick(
                        "Oblast ${region.name} a její uložená data (${offlineBytesText(region.actualBytes)}) budou odstraněny.",
                        "Region ${region.name} and its stored data (${offlineBytesText(region.actualBytes)}) will be removed.",
                        lang,
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    model.deleteOfflineRegion(region.id)
                    confirmDelete = null
                }) { Text(SettingsText.pick("Smazat", "Delete", lang)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = null }) {
                    Text(SettingsText.pick("Zrušit", "Cancel", lang))
                }
            },
        )
    }
}

@Composable
private fun AboutSettings(summary: SettingsSummaryInput, openDiagnostics: () -> Unit, openCredits: () -> Unit) {
    val lang = SettingsText.language
    SettingsGroup {
        SettingsValueRow(
            SettingsText.pick("Verze", "Version", lang),
            FeatureRole.ABOUT, Phone.appVersion.substringBefore(" ("),
        )
        RowDivider()
        SettingsActionRow(
            "Kite Maps on GitHub", FeatureRole.CREDITS, value = "GitHub",
            onClick = { Phone.open("https://github.com/matteofx1/kite-maps") },
        )
    }
    SettingsGroup(footer = SettingsText.pick(
        "Diagnostika vytvoří malý soubor pro hlášení chyby.",
        "Diagnostics makes a small file to send with a bug report.",
        lang,
    )) {
        SettingsActionRow(
            SettingsText.pick("Sdílet diagnostiku", "Share diagnostics", lang),
            FeatureRole.DIAGNOSTICS,
            value = SettingsSummaries.menuValue(SettingsSection.DIAGNOSTICS, summary, lang),
            onClick = openDiagnostics,
        )
        RowDivider()
        SettingsActionRow(
            SettingsText.pick("Zdroje a licence", "Credits and licences", lang),
            FeatureRole.CREDITS,
            value = SettingsSummaries.menuValue(SettingsSection.CREDITS, summary, lang),
            onClick = openCredits,
        )
    }
}

/** Settings › About › Credits and licences: who Kite's maps, data and code come from. */
@Composable
private fun CreditsSettings() {
    val lang = SettingsText.language
    SettingsGroup(SettingsText.pick("Mapy a data", "Maps and data", lang)) {
        Text(
            SettingsText.pick(
                "Nativní podklad iOS © Apple MapKit. Otevřená mapa © OpenFreeMap, OpenMapTiles, přispěvatelé OpenStreetMap. Trasy © FOSSGIS OSRM. Plánování MHD © Transitous; české zastávky, tabule, spoje a živá vozidla © Oběhy. Snímky © Esri.",
                "Native iOS basemap © Apple MapKit. Open map © OpenFreeMap, OpenMapTiles, OpenStreetMap contributors. Routing © FOSSGIS OSRM. Transit planning © Transitous; Czech stops, boards, trips and live vehicles © Oběhy. Imagery © Esri.",
                lang,
            ),
            fontSize = KType.subheadline, color = primaryText, modifier = Modifier.padding(14.dp),
        )
        HorizontalDivider()
        SettingsActionRow(
            SettingsText.pick("Seznam britských silničních kamer z OpenHighways (MIT)", "UK road camera list from OpenHighways (MIT)", lang),
            FeatureRole.LIVE_ROAD_CAMERAS,
            onClick = { Phone.open("https://github.com/JamesDillonDev/openhighways") },
        )
        RowDivider()
        SettingsActionRow(
            SettingsText.pick("Webkamery poskytuje Windy.com", "Webcams provided by Windy.com", lang),
            FeatureRole.WEBCAMS,
            onClick = { Phone.open("https://www.windy.com/webcams") },
        )
    }
    SettingsGroup(
        SettingsText.pick("Kód", "Code", lang),
        footer = SettingsText.pick("Kite je svobodný software pod GPL-3.0.", "Kite is free software under the GPL-3.0.", lang),
    ) {
        SettingsActionRow(
            SettingsText.pick("Živá hlášení Waze stejně jako SABRE Plus (MIT)", "Live Waze reports the way SABRE Plus gets them (MIT)", lang),
            FeatureRole.ROAD_ALERTS,
            onClick = { Phone.open("https://github.com/nicglazkov/highway-radar-sabre-plus") },
        )
        RowDivider()
        SettingsActionRow(
            SettingsText.pick("Nápady z forku Kite od Ausbloka", "Ideas from Ausbloke's Kite fork", lang),
            FeatureRole.CREDITS,
            onClick = { Phone.open("https://github.com/NotDiscordOfficial/kite-maps") },
        )
        RowDivider()
        SettingsActionRow(
            SettingsText.pick("Hledání Google a čtení tras postavené na Vela Maps (GPL-3.0)", "Google search and route reading built on Vela Maps (GPL-3.0)", lang),
            FeatureRole.OPEN_DATA,
            onClick = { Phone.open("https://github.com/PimpinPumpkin/Vela") },
        )
    }
}

/** Is Waze answering? Two coloured lines, shown on Settings › About › Diagnostics. */
@Composable
fun WazeConnectionGroup() {
    val lang = SettingsText.language
    fun whenText(at: Long): String {
        val m = ((nowMillis() - at) / 60_000).toInt()
        return if (m < 1) SettingsText.pick("právě teď", "just now", lang)
        else SettingsText.pick("před $m min", "$m min ago", lang)
    }
    fun off(label: String, w: String) = "$label: ${SettingsText.pick("bez spojení", "no connection", lang)} ($w)"
    val connection: Pair<String, Color> = Waze.lastStatus?.let { st ->
        val w = whenText(st.atMillis)
        when (st.code) {
            200 -> SettingsText.pick(
                "Uzávěrky fungují: ${st.count} hlášení, $w",
                "Closures working: ${st.count} reports, $w", lang,
            ) to hex(0x188038)
            0 -> off(SettingsText.pick("Uzávěrky", "Closures", lang), w) to hex(0xF59E0B)
            401, 403 -> SettingsText.pick(
                "Uzávěrky: Waze Kite odmítl ($w). Může to později fungovat.",
                "Closures: Waze turned Kite away ($w). It may work again later.", lang,
            ) to Color.Red
            -1 -> SettingsText.pick(
                "Uzávěrky: Waze poslal data, která Kite neumí přečíst ($w)",
                "Closures: Waze sent something Kite can't read ($w)", lang,
            ) to Color.Red
            else -> SettingsText.pick(
                "Uzávěrky: chyba Waze ${st.code} ($w)",
                "Closures: Waze error ${st.code} ($w)", lang,
            ) to hex(0xF59E0B)
        }
    } ?: (SettingsText.pick(
        "Uzávěrky: ověří se po otevření mapy ve zoomu města",
        "Closures: checked once you open the map at city zoom", lang,
    ) to Color.Gray)
    val live: Pair<String, Color> = WazeLive.lastStatus?.let { st ->
        val w = whenText(st.atMillis)
        when (st.code) {
            200 -> SettingsText.pick(
                "Hlášení řidičů fungují: ${st.summary}, $w",
                "Driver reports working: ${st.summary}, $w", lang,
            ) to hex(0x188038)
            0 -> off(SettingsText.pick("Hlášení řidičů", "Driver reports", lang), w) to hex(0xF59E0B)
            401 -> SettingsText.pick(
                "Hlášení řidičů: Waze Kite odmítl ($w). Může to později fungovat.",
                "Driver reports: Waze turned Kite away ($w). It may work again later.", lang,
            ) to Color.Red
            440 -> SettingsText.pick(
                "Hlášení řidičů: připojuji se znovu k Waze ($w)",
                "Driver reports: reconnecting to Waze ($w)", lang,
            ) to hex(0xF59E0B)
            -1 -> SettingsText.pick(
                "Hlášení řidičů: Waze poslal data, která Kite neumí přečíst ($w)",
                "Driver reports: Waze sent something Kite can't read ($w)", lang,
            ) to Color.Red
            else -> SettingsText.pick(
                "Hlášení řidičů: chyba Waze ${st.code} ($w)",
                "Driver reports: Waze error ${st.code} ($w)", lang,
            ) to hex(0xF59E0B)
        }
    } ?: (SettingsText.pick(
        "Hlášení řidičů: ověří se po otevření mapy ve zoomu města",
        "Driver reports: checked once you open the map at city zoom", lang,
    ) to Color.Gray)
    // What the hidden live map page saw, to send to whoever looks into it.
    SettingsGroup(
        SettingsText.pick("Připojení Waze", "Waze connection", lang),
        footer = Waze.lastStatus?.takeIf { it.code != 200 }?.let {
            SettingsText.pick("Podrobnosti: ${WazeWeb.note}", "Details: ${WazeWeb.note}", lang)
        },
    ) {
        for ((text, color) in listOf(connection, live)) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(color))
                Text(text, fontSize = KType.subheadline, color = primaryText)
            }
        }
        Waze.lastStatus?.takeIf { it.code == 200 }?.let { st ->
            // What Waze actually sent, so it's easy to see if a kind has gone missing.
            Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                Text(
                    SettingsText.pick("Uzávěrky, poslední odpověď", "Closures, last answer", lang),
                    fontSize = KType.subheadline, color = primaryText, modifier = Modifier.weight(1f),
                )
                Text(st.summary, fontSize = KType.subheadline, color = secondaryText)
            }
        }
    }
}

/** Settings › Road alerts: which live Waze reports to show and warn about, the police heat map and police aircraft. */
@Composable
private fun WazeSettings() {
    val s = AppSettings
    val lang = SettingsText.language
    var remembered by remember { mutableIntStateOf(WazeHistory.all.size) }
    var confirmClear by remember { mutableStateOf(false) }
    val ages = listOf(30, 60, 120, 240, 0)
    SettingsGroup(footer = if (s.noGoogle)
        SettingsText.pick(
            "Vypnuto, dokud je zapnuté „Používat Kite bez Google“, protože Waze patří Googlu.",
            "Off while \"Use Kite without Google\" is on, since Waze belongs to Google.",
            lang,
        )
    else SettingsText.pick(
        "Kite žádá Waze o hlášení řidičů stejně jako aplikace Waze, pro mapu na obrazovce a podél trasy, s anonymním účtem, který Waze vytvoří (bez jména, e-mailu a telefonu). Uzávěrky pocházejí také z živé mapy Waze. Waze přibližně vidí, kde jste, anonymně. Jiným aplikacím to neumožňuje, takže to může jednou přestat fungovat.",
        "Kite asks Waze for drivers' reports the way the Waze app does, for the map on screen and along your route, with an anonymous account Waze makes for it (no name, email or phone). Closures also come from the Waze live map. Waze sees roughly where you are, anonymously. It doesn't allow other apps to do this, so it may stop working one day.",
        lang,
    )) {
        ToggleRow(
            SettingsText.pick("Používat hlášení Waze", "Use Waze reports", lang),
            FeatureRole.ROAD_ALERTS, s.waze, enabled = !s.noGoogle,
            detail = if (s.noGoogle)
                SettingsText.pick("Vypnuto volbou „Používat Kite bez Google“.", "Disabled by \"Use Kite without Google\".", lang)
            else null,
        ) { s.waze = it }
    }
    if (s.wazeOn) {
        SettingsGroup(SettingsText.pick("Zobrazovat a varovat před", "Show and warn about", lang)) {
            // Only what Waze still shares: no switches that can't do anything.
            val kinds = WazeAlert.Kind.entries.filter { it in Waze.shares }
            kinds.forEachIndexed { i, k ->
                if (i > 0) HorizontalDivider(Modifier.padding(start = 50.dp))
                ToggleRow(
                    SettingsText.wazeKind(k, lang),
                    role = SettingsFeatureRoles.wazeKind(k),
                    on = k in s.wazeKinds,
                ) { on -> s.wazeKinds = if (on) s.wazeKinds + k else s.wazeKinds - k }
            }
        }
        SettingsGroup(
            SettingsText.pick("Upozornění", "Alerts", lang),
            SettingsText.pick(
                "Během navigace se u hlášení na trase zobrazí karta, jen u hlášení od řidičů jedoucích stejným směrem.",
                "While navigating, a card pops up for reports on your route, only ones made by drivers going your way.",
                lang,
            ),
        ) {
            ToggleRow(SettingsText.pick("Zobrazovat hlášení na mapě", "Show reports on the map", lang), FeatureRole.ROAD_ALERTS, s.wazeOnMap) { s.wazeOnMap = it }
            RowDivider()
            PickRow(
                SettingsText.pick("Ignorovat hlášení starší než", "Ignore reports older than", lang),
                FeatureRole.CONNECTION, s.wazeMaxAge, ages,
                { SettingsText.wazeAge(it, lang) },
            ) { s.wazeMaxAge = it }
        }
        if (WazeAlert.Kind.POLICE in Waze.shares) {
            SettingsGroup(footer = SettingsText.pick(
                "Heat mapa: kde se policie hlásí nejčastěji, v celém UK, z vlastní mapy Highway Radar (postavené z hlášení jejích řidičů; může jednou přestat fungovat). Rizikové skóre: nízké, střední nebo vysoké pro silnici vpřed (nejvíce počítá hlášení v této denní době) z hlášení Waze, která si Kite pamatuje v tomto telefonu, po dobu 90 dnů a nikde jinde.",
                "Heat map: where police get reported most, across the whole UK, from Highway Radar's own map (built from its drivers' reports; it may stop working one day). Risk score: low, medium or high for the road ahead (counting reports made at this time of day most), from the Waze reports Kite remembers on this phone, for 90 days and never anywhere else.",
                lang,
            )) {
                ToggleRow(SettingsText.pick("Heat mapa policie", "Police heat map", lang), FeatureRole.POLICE_HEATMAP, s.wazeHeatmap) { s.wazeHeatmap = it }
                RowDivider()
                ToggleRow(
                    SettingsText.pick("Rizikové skóre policie při jízdě", "Police risk score while driving", lang),
                    FeatureRole.POLICE_RISK, s.policeRisk,
                ) { s.policeRisk = it }
                RowDivider()
                SettingsValueRow(
                    SettingsText.pick("Zapamatovaná policejní hlášení", "Police reports remembered", lang),
                    FeatureRole.CONNECTION, "$remembered",
                )
                if (remembered > 0) {
                    RowDivider()
                    SettingsActionRow(
                        SettingsText.pick("Zapomenout všechna", "Forget them all", lang),
                        FeatureRole.PRIVACY, showChevron = false,
                        onClick = { confirmClear = true },
                    )
                }
            }
        }
    }
    SettingsGroup(
        SettingsText.pick("Letadla", "Aircraft", lang),
        SettingsText.pick(
            "Během navigace varuje, když je policejní letadlo do přibližně 10 km, z otevřeného sledování letů (adsb.lol), ne z Waze. Rozpoznává je podle policejního volacího znaku (například NPAS v UK), některá vůbec nevysílají, takže žádné varování neznamená čisté nebe.",
            "While navigating, warns when a police aircraft is within about 10 km, from open flight tracking (adsb.lol), not Waze. It spots them by their police callsign (like NPAS in the UK), and some don't broadcast at all, so no warning doesn't mean the sky is clear.",
            lang,
        ),
    ) {
        ToggleRow(
            SettingsText.pick("Policejní letadla a vrtulníky", "Police planes and helicopters", lang),
            FeatureRole.POLICE_AIRCRAFT, s.policeAircraft,
        ) { s.policeAircraft = it }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            text = {
                Text(SettingsText.pick(
                    "Zapomenout $remembered policejních hlášení, která si Kite pamatuje? Rizikové skóre začne znovu od nuly.",
                    "Forget the $remembered police reports Kite remembered? The risk score starts again from nothing.",
                    lang,
                ))
            },
            confirmButton = {
                TextButton({ WazeHistory.clear(); remembered = 0; confirmClear = false }) {
                    Text(SettingsText.pick("Zapomenout", "Forget them", lang), color = Vela.closed)
                }
            },
            dismissButton = {
                TextButton({ confirmClear = false }) { Text(SettingsText.pick("Zrušit", "Cancel", lang)) }
            },
        )
    }
}

// Layers

@Composable
fun LayersSheet(
    model: AppModel,
    liveCount: Int? = null,
    zoom: Double? = null,
    transitNote: String? = null,
    transitLineStatus: TransitLineFeedStatus = TransitLineFeedStatus(),
    close: () -> Unit,
) {
    val s = AppSettings
    val dark = LocalDark.current
    val lang = SettingsText.language
    var transitExpanded by rememberSaveable { mutableStateOf(s.transitLines || s.transitVehicles || s.transitStops) }
    var diagCopied by remember { mutableStateOf(false) }
    val selectedModes = s.transitFilterModes
    val vehicleModes = s.transitVehicleModes
    val liveStatus = when {
        !s.transitVehicles -> SettingsText.pick("Vypnuto", "Off", lang)
        s.transitSource == TransitProvider.TRANSITOUS ->
            SettingsText.pick("Živý feed není", "No live feed", lang)
        zoom != null && zoom < 10 -> SettingsText.pick("Přibližte", "Zoom in", lang)
        vehicleModes.isEmpty() -> SettingsText.pick("Bez vybraných druhů", "No modes selected", lang)
        transitNote != null -> transitNote
        else -> SettingsText.pick(
            "Vybráno ${vehicleModes.size} ze ${TransitFilterMode.entries.size}", "${vehicleModes.size} of ${TransitFilterMode.entries.size} selected", lang,
        )
    }
    val lineStatus = when {
        !s.transitLines -> SettingsText.pick("Vypnuto", "Off", lang)
        zoom != null && zoom < 10 -> SettingsText.pick("Přibližte", "Zoom in", lang)
        selectedModes.isEmpty() -> SettingsText.pick("Vyberte druh", "Choose a mode", lang)
        else -> SettingsText.pick(
            "Vybráno ${selectedModes.size} ze ${TransitFilterMode.entries.size}", "${selectedModes.size} of ${TransitFilterMode.entries.size} selected", lang,
        )
    }
    val lineNote = when (transitLineStatus.state) {
        TransitLineFeedState.IDLE -> null
        TransitLineFeedState.CHOOSE_MODE ->
            SettingsText.pick("Vyberte druh pro zobrazení linek.", "Choose a mode to show transit lines.", lang)
        TransitLineFeedState.ZOOM_IN ->
            SettingsText.pick("Přibližte pro zobrazení linek MHD.", "Zoom in to see transit lines.", lang)
        TransitLineFeedState.LOADING ->
            SettingsText.pick("Načítání linek MHD…", "Loading transit lines…", lang)
        TransitLineFeedState.READY -> SettingsText.pick(
            "Linky MHD načteny (${transitLineStatus.lines}).",
            "Transit lines loaded (${transitLineStatus.lines}).", lang,
        )
        TransitLineFeedState.EMPTY ->
            SettingsText.pick("V tomto pohledu nejsou linky pro vybrané druhy.", "No transit lines in this view for the selected modes.", lang)
        TransitLineFeedState.UNAVAILABLE -> SettingsText.pick(
            "Linky MHD nejsou dostupné (offline nebo chyba zdroje); poslední načtené linky zůstávají.",
            "Transit lines are unavailable (offline or provider error); the last loaded lines stay on screen.", lang,
        )
    }
    val apple = appleMapsAvailable && s.mapEngine == MapEngineKind.APPLE
    val pureImagery = apple && s.satellite && !s.satelliteLabels
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Vela.sheet(dark),
        shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
        dragHandle = { Box(Modifier.padding(vertical = 10.dp)) { AuroraSheetGrabber() } }) {
        Row(Modifier.fillMaxWidth().padding(horizontal = KSpace.md).padding(bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(SettingsText.pick("Vrstvy mapy", "Map layers", lang), fontSize = 23.sp, fontWeight = FontWeight.Bold,
                color = primaryText, modifier = Modifier.weight(1f))
            SheetDoneButton(SettingsText.pick("Zavřít", "Close", lang), close)
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = KSpace.md)
            .navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            if (appleMapsAvailable) {
                Segmented(MapEngineKind.entries.toList(), s.mapEngine, { it.label }) { model.selectMapEngine(it) }
            }
            // B5 capability/status summary: what THIS renderer can actually show right now.
            val off = SettingsText.onOff(false, lang)
            val on = SettingsText.onOff(true, lang)
            val zoomIn = SettingsText.pick("Přibližte", "Zoom in", lang)
            fun layerText(cs: String, en: String): String = SettingsText.pick(cs, en, lang)
            val appleStandard = layerText("Apple Maps · Standardní", "Apple Maps · Standard")
            val appleSatellite = layerText("Apple Maps · Satelit", "Apple Maps · Satellite")
            val mapLibreStandard = layerText("MapLibre · Standardní", "MapLibre · Standard")
            val mapLibreSatellite = layerText("MapLibre · Satelitní dlaždice", "MapLibre · Satellite tiles")
            val terrainOn = layerText("terén zapnut", "Terrain on")
            val terrainAvailable = layerText("terén dostupný", "Terrain available")
            val labelsOn = layerText("+ popisky", "+ labels")
            val zoomLabel = layerText("Přiblížení", "Zoom")
            Text(
                when {
                    apple && s.satellite -> appleSatellite + if (s.satelliteLabels) " $labelsOn" else "" +
                        (if (s.appleTerrain) " · $terrainOn" else " · $terrainAvailable")
                    apple -> appleStandard + if (s.appleTerrain) " · $terrainAvailable" else ""
                    s.satellite -> mapLibreSatellite + if (s.terrain) " · $terrainOn" else ""
                    else -> mapLibreStandard + if (s.terrain) " · $terrainOn" else ""
                } + " · $zoomLabel ${zoom?.let { fmt("%.0f", it) } ?: "—"}",
                fontSize = KType.caption2, color = secondaryText,
            )
            LayerHeading(layerText("Styl mapy", "Map style"))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LayerPreview(layerText("Standardní", "Standard"), !s.satellite, imagery = false, roads = true) { s.satellite = false }
                LayerPreview(layerText("Satelit", "Satellite"), s.satellite && (!apple || !s.satelliteLabels), imagery = true, roads = false) {
                    if (apple) s.satelliteLabels = false
                    s.satellite = true
                }
                if (apple) LayerPreview(layerText("Hybridní", "Hybrid"), s.satellite && s.satelliteLabels, imagery = true, roads = true) {
                    s.satelliteLabels = true
                    s.satellite = true
                }
            }
            LayerHeading(layerText("Zobrazení", "Display"))
            val driving = model.nav != null
            val tilted = (if (driving) s.driveLook else model.browseLook) == MapLook.TILTED
            DataLayerRow(layerText("3D zobrazení", "3D view"), "", LayerFeatureRoles.threeD, tilted) {
                val look = if (it) MapLook.TILTED else MapLook.FLAT
                if (driving) { s.driveLook = look; model.glide.look = look } else model.setBrowseLook(look)
            }
            if (apple || !s.satellite) DataLayerRow(
                layerText("Terén", "Terrain"),
                if (apple && driving) layerText("Během navigace ploché", "Flat during navigation") else "",
                LayerFeatureRoles.terrain, if (apple) s.appleTerrain else s.terrain) {
                if (apple) s.appleTerrain = it else s.terrain = it
            }
            if (apple && !pureImagery && !(s.mapPlaces == MapPlaces.GOOGLE && googlePlacesMapLayerAvailable)) {
                DataLayerRow(layerText("Zajímavá místa", "Points of interest"), "", FeatureRole.TRANSIT_STOPS, s.applePointsOfInterest) { s.applePointsOfInterest = it }
            }
            if (apple && !s.satellite) {
                DataLayerRow(layerText("Tlumená mapa", "Muted map"), "", FeatureRole.THEME, s.mutedBasemap) { s.mutedBasemap = it }
            }
            LayerHeading(layerText("Živá data", "Live data"))
            DataLayerRow(layerText("Provoz", "Traffic"), when {
                !s.traffic -> off
                pureImagery -> layerText("Jen provoz na trase", "Route traffic only")
                s.noGoogle -> layerText("Jen otevřená data", "Open data only")
                else -> on
            }, LayerFeatureRoles.traffic, s.traffic) { s.traffic = it }
            if (s.traffic) {
                Text(
                    layerText(
                        "Jantarová znamená zpomalený provoz, červená hustý a tmavě červená kolonu. ",
                        "Amber means slow traffic, red means heavy traffic and dark red means a standstill. ",
                    ) + if (apple && !pureImagery) {
                        layerText("Apple Maps také ukazuje provoz na okolních silnicích. ", "Apple Maps also shows traffic on surrounding roads. ")
                    } else "",
                    fontSize = KType.caption2, color = secondaryText,
                )
                Text(
                    layerText(
                        "Modrá trasa bez barev znamená, že nejsou měřená data o provozu – ne potvrzený volný průjezd.",
                        "A plain blue route means no measured traffic data, not confirmed free flow.",
                    ),
                    fontSize = KType.caption2, color = secondaryText,
                )
                Text(
                    (if (s.noGoogle) "" else layerText("Provoz na trase podle Google Maps. ", "Traffic along your route – Google Maps. ")) +
                        layerText("Brno – Waze + město Brno – CC BY.", "Brno – Waze + City of Brno – CC BY."),
                    fontSize = KType.caption2, color = secondaryText,
                )
            }
            DataLayerRow(layerText("Rychlostní radary", "Speed cameras"), when {
                !s.speedCameras -> off
                zoom != null && zoom < 12 -> zoomIn
                else -> on
            }, LayerFeatureRoles.speedCameras, s.speedCameras) { s.speedCameras = it }
            DataLayerRow(layerText("Kamery na značky", "Plate cameras"), when {
                !s.plateCameras -> off
                zoom != null && zoom < 12 -> zoomIn
                else -> on
            }, LayerFeatureRoles.plateCameras, s.plateCameras) { s.plateCameras = it }
            DataLayerRow(layerText("Kamerový dohled", "Surveillance"), when {
                !s.surveillanceCameras -> off
                zoom != null && zoom < 12 -> zoomIn
                else -> on
            }, LayerFeatureRoles.surveillance, s.surveillanceCameras) { s.surveillanceCameras = it }
            DataLayerRow(layerText("Živé kamery", "Live cameras"), when {
                !s.liveCams -> off
                zoom != null && zoom < 13 -> zoomIn
                else -> on
            }, LayerFeatureRoles.liveCameras, s.liveCams && (s.liveRoadCams || s.showsWebcams)) {
                if (it) { s.liveCams = true; s.liveRoadCams = true; s.liveWebcams = true }
                else s.liveCams = false
            }
            DataLayerRow(layerText("Silniční hlášení", "Road alerts"), if (s.wazeOn && s.wazeOnMap) on else off,
                LayerFeatureRoles.roadAlerts, s.wazeOn && s.wazeOnMap) {
                if (it) { s.waze = true; s.wazeOnMap = true } else s.wazeOnMap = false
            }
            if (WazeAlert.Kind.POLICE in Waze.shares) {
                DataLayerRow(layerText("Mapa rizika policie", "Police heat map"), if (s.wazeOn && s.wazeHeatmap) on else off,
                    LayerFeatureRoles.policeHeatmap, s.wazeOn && s.wazeHeatmap) {
                    if (it) { s.waze = true; s.wazeHeatmap = true } else s.wazeHeatmap = false
                }
            }

            LayerHeading(layerText("Veřejná doprava", "Transit"))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Vela.chip(dark))
                    .tap {
                        transitExpanded = !transitExpanded
                        if (transitExpanded && model.transitPanel.enabledLayers.isNotEmpty()) model.openTransitPanel()
                    }
                    .semantics {
                        contentDescription = if (transitExpanded) {
                            SettingsText.pick("Sbalit vrstvy MHD", "Collapse MHD / Transit layers", lang)
                        } else {
                            SettingsText.pick("Rozbalit vrstvy MHD", "Expand MHD / Transit layers", lang)
                        }
                    }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                FeatureIconBox(LayerFeatureRoles.transit)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(SettingsText.pick("Veřejná doprava", "Public transport", lang), fontSize = 17.sp, fontWeight = FontWeight.Bold, color = primaryText)
                    Text(
                        listOfNotNull(
                            SettingsText.pick("Linky", "Lines", lang).takeIf { s.transitLines },
                            SettingsText.pick("Vozidla živě", "Live vehicles", lang).takeIf { s.transitVehicles },
                            SettingsText.pick("Zastávky", "Stops", lang).takeIf { s.transitStops },
                        ).joinToString(" · ").ifEmpty { SettingsText.pick("Vyberte vrstvy", "Choose layers", lang) },
                        fontSize = KType.caption, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    if (transitExpanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    if (transitExpanded) SettingsText.pick("Sbalit vrstvy MHD", "Collapse transit layers", lang)
                    else SettingsText.pick("Rozbalit vrstvy MHD", "Expand transit layers", lang),
                    tint = secondaryText, modifier = Modifier.size(24.dp),
                )
            }
            if (transitExpanded) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DataLayerRow(SettingsText.pick("Linky", "Lines", lang), lineStatus,
                        LayerFeatureRoles.lines, s.transitLines) {
                        model.setTransitLayerEnabled(TransitMapLayer.LINES, it)
                    }
                    if (s.transitLines) {
                        TransitModeChipRow(
                            selectedModes,
                            onChange = { model.setTransitFilterModes(it) },
                            onIsolate = { mode -> model.isolateTransitMode(mode) },
                            isolatedMode = model.transitIsolatedMode,
                            onRestoreSelection = { model.restoreTransitModes() },
                            colorMode = s.transitLineColorMode,
                        )
                        TransitLineColorModeSwitch(model)
                    }
                    DataLayerRow(SettingsText.pick("Vozidla živě", "Live vehicles", lang), liveStatus,
                        LayerFeatureRoles.liveVehicles, s.transitVehicles) {
                        model.setTransitLayerEnabled(TransitMapLayer.LIVE_VEHICLES, it)
                    }
                    if (s.transitVehicles) {
                        if (s.transitSource == TransitProvider.TRANSITOUS) {
                            Text(SettingsText.pick(
                                "Pro živé polohy v Česku zvolte zdroj Automaticky nebo Oběhy.",
                                "For live vehicles in Czechia choose Automatic or Oběhy.", lang),
                                fontSize = KType.caption, color = secondaryText)
                        }
                        TransitModeChipRow(vehicleModes) { s.transitVehicleModes = it }
                    }
                    DataLayerRow(SettingsText.pick("Zastávky", "Stops", lang), when {
                        !s.transitStops && s.transitLines && selectedModes.isNotEmpty() ->
                            SettingsText.pick("Jen na vybraných linkách", "Selected lines only", lang)
                        !s.transitStops -> SettingsText.pick("Vypnuto", "Off", lang)
                        zoom != null && zoom < TransitLayers.STOP_MIN_ZOOM -> SettingsText.pick("Přibližte", "Zoom in", lang)
                        else -> SettingsText.pick("Zapnuto", "On", lang)
                    }, LayerFeatureRoles.stops, s.transitStops) {
                        model.setTransitLayerEnabled(TransitMapLayer.STOPS, it)
                    }
                    if (s.transitStops) {
                        TransitModeChipRow(s.transitStopModes) { s.transitStopModes = it }
                    }
                }
                if (s.transitLines && lineNote != null) {
                    Text(lineNote, fontSize = KType.caption2, color = secondaryText)
                }
                if (s.transitLines && !s.transitStops && selectedModes.isNotEmpty() && zoom != null &&
                    zoom < TransitLayers.LINE_OWNED_STOP_MIN_ZOOM
                ) {
                    Text(layerText(
                        "Přibližte na ${TransitLayers.LINE_OWNED_STOP_MIN_ZOOM.toInt()} pro zastávky vybraných linek.",
                        "Zoom to ${TransitLayers.LINE_OWNED_STOP_MIN_ZOOM.toInt()} for stops belonging to the selected lines.",
                    ), fontSize = KType.caption2, color = secondaryText)
                }
                if (appleMapsAvailable && s.transitStops) {
                    Text(
                        SettingsText.pick(
                            "Apple může kreslit i vlastní zastávky; stejná zastávka se proto může zobrazit dvakrát.",
                            "Apple may also draw its own stops, so one stop can appear twice.", lang,
                        ),
                        fontSize = KType.caption2, color = secondaryText,
                    )
                }
            }

            if (zoom != null && zoom < 10 && (s.transitLines || s.transitVehicles)) {
                Text(layerText("Přibližte pro zobrazení linek MHD a živých vozidel", "Zoom in to see transit lines and live vehicles"), fontSize = KType.caption, fontWeight = FontWeight.Medium, color = secondaryText)
            } else if (zoom != null && zoom < TransitLayers.STOP_MIN_ZOOM && s.transitStops) {
                Text(layerText("Přibližte pro zobrazení zastávek MHD", "Zoom in to see transit stops"), fontSize = KType.caption, fontWeight = FontWeight.Medium, color = secondaryText)
            }
            // B5 Reset: restore the default layer switches (engine/theme/places untouched).
            PillButton(layerText("Obnovit vrstvy", "Reset layers"), Icons.Filled.Refresh) {
                LayerReset.defaults.forEach { (key, value) ->
                    when (key) {
                        "satellite" -> s.satellite = value
                        "satelliteLabels" -> s.satelliteLabels = value
                        "terrain" -> s.terrain = value
                        "appleTerrain" -> s.appleTerrain = value
                        "applePointsOfInterest" -> s.applePointsOfInterest = value
                        "mutedBasemap" -> s.mutedBasemap = value
                        "traffic" -> s.traffic = value
                        "speedCameras" -> s.speedCameras = value
                        "plateCameras" -> s.plateCameras = value
                        "surveillanceCameras" -> s.surveillanceCameras = value
                        "liveCams" -> s.liveCams = value
                        "liveRoadCams" -> s.liveRoadCams = value
                        "liveWebcams" -> s.liveWebcams = value
                        "transitLines" -> s.transitLines = value
                        "transitStops" -> s.transitStops = value
                        "transitVehicles" -> s.transitVehicles = value
                    }
                    model.syncTransitPanelFromSettings()
                }
                model.mapTick++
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
            // Stage B: the same redacted copy as Settings › Diagnostics, reachable over
            // live guidance (the Settings tabs are suppressed while navigating). It
            // recomputes the renderers' actual gated selection for the current camera.
            Text(SettingsText.pick("Diagnostika mapy", "Map diagnostics", lang),
                fontSize = KType.subheadline, fontWeight = FontWeight.SemiBold, color = secondaryText)
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Vela.chip(dark))
                    .tap {
                        Phone.copy(buildMapDiagnosticsReport(model))
                        diagCopied = true
                    }
                    .semantics { contentDescription = SettingsText.pick("Kopírovat souhrn mapy", "Copy map summary", lang) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                FeatureIconBox(FeatureRole.DIAGNOSTICS)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(SettingsText.pick("Kopírovat souhrn mapy", "Copy map summary", lang),
                        fontSize = 17.sp, fontWeight = FontWeight.Bold, color = primaryText)
                    Text(
                        if (diagCopied) SettingsText.pick("Zkopírováno — jen počty a stavy, bez souřadnic.", "Copied — counts and states only, no coordinates.")
                        else SettingsText.pick("Pro hlášení chyby: trasa, šipka a signály bez souřadnic.", "For a bug report: route, arrow and signals, no coordinates."),
                        fontSize = KType.caption, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun DataLayerRow(
    title: String,
    status: String,
    role: FeatureRole,
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val dark = LocalDark.current
    val mint = Aurora.mint(dark)
    val shape = RoundedCornerShape(16.dp)
    val tint = if (checked) mint else if (dark) Aurora.cyanEdge else Aurora.lightAccent
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(shape).background(Aurora.card(dark))
        .border(1.dp, if (checked) mint.copy(alpha = 0.62f) else Aurora.border(dark), shape)
        .toggleable(value = checked, role = Role.Switch, onValueChange = onToggle)
        .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp))
            .background(if (checked) tint else tint.copy(alpha = 0.13f)), contentAlignment = Alignment.Center) {
            Icon(featureIconVector(role), null, modifier = Modifier.size(21.dp),
                tint = if (!checked) tint else if (dark) Aurora.mintOnFill else Color.White)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = primaryText)
            val lang = SettingsText.language
            if (status.isNotBlank() && status != SettingsText.onOff(true, lang) && status != SettingsText.onOff(false, lang)) {
                Text(status, fontSize = 13.sp, color = secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        KiteSwitch(checked)
    }
}

@Composable
private fun LayerHeading(title: String) {
    Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = secondaryText,
        modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun RowScope.LayerPreview(title: String, on: Boolean, imagery: Boolean, roads: Boolean, select: () -> Unit) {
    val dark = LocalDark.current
    val mint = Aurora.mint(dark)
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.weight(1f).clip(shape).tap(select).semantics { selected = on },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.fillMaxWidth().height(70.dp).clip(shape).border(if (on) 3.dp else 1.dp,
            if (on) mint else Aurora.border(dark), shape)) {
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                fun p(x: Float, y: Float) = Offset(w * x, h * y)
                drawRect(if (imagery) Color(0xFF264D46) else Color(0xFFD8E4E6))
                drawCircle(if (imagery) Color(0xFF36734F) else Color(0xFF99D6A9), h * 0.6f, p(0.20f, 0.88f))
                drawCircle(if (imagery) Color(0xFF183D3A) else Color(0xFFAFDCAF), h * 0.55f, p(0.82f, 0.08f))
                val water = Path().apply {
                    moveTo(0f, h * 0.18f)
                    cubicTo(w * 0.42f, h * 0.08f, w * 0.53f, h * 1.10f, w, h * 0.77f)
                }
                drawPath(water, if (imagery) Color(0xFF1E3856) else Color(0xFF64BDE5),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(10.dp.toPx()))
                if (roads) {
                    drawLine(Color.White, p(-0.02f, 0.77f), p(1.02f, 0.28f), 5.dp.toPx())
                    drawLine(Color.White, p(0.27f, -0.02f), p(0.60f, 1.02f), 7.dp.toPx())
                    drawLine(Color(0xFFFFBD46), p(0.27f, -0.02f), p(0.60f, 1.02f), 4.dp.toPx())
                }
            }
            if (on) Icon(Icons.Filled.CheckCircle, null, tint = mint,
                modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp).size(20.dp).background(Color.White, CircleShape))
        }
        Text(title, fontSize = 13.sp, color = if (on) mint else primaryText, fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center)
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
