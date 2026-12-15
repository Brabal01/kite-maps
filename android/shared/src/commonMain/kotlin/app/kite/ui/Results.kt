@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.kite.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.*
import app.kite.core.*
import coil3.compose.AsyncImage

/** Aurora Search Results header matching References R05 (dark) and R10 (light). */
@Composable
fun ResultsHeader(model: AppModel) {
    val dark = LocalDark.current
    Column(Modifier.padding(horizontal = KSpace.md).padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Filled.Place, null, tint = Aurora.accent(dark), modifier = Modifier.size(22.dp))
            Row(Modifier.weight(1f), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    model.resultsTitle.ifBlank { "Results" }.replaceFirstChar { it.uppercase() },
                    fontSize = 22.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(model.visibleResults.size.toString(), fontSize = 14.sp,
                    fontWeight = FontWeight.Bold, color = Aurora.accent(dark),
                    modifier = Modifier.clip(CircleShape).background(Vela.tonal(dark)).padding(horizontal = 10.dp, vertical = 4.dp))
            }
            val lang = SettingsText.language
            CircleIconButton(
                if (model.detent == SheetDetent.FULL) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowUp,
                Modifier.semantics {
                    contentDescription = if (model.detent == SheetDetent.FULL) {
                        SettingsText.pick("Sbalit panel výsledků", "Collapse results panel", lang)
                    } else {
                        SettingsText.pick("Rozbalit panel výsledků", "Expand results panel", lang)
                    }
                },
            ) {
                model.detent = if (model.detent == SheetDetent.FULL) SheetDetent.HALF else SheetDetent.FULL
            }
            CircleIconButton(
                Icons.Filled.Close,
                Modifier.semantics { contentDescription = SettingsText.pick("Zavřít hledání", "Close search", lang) },
            ) { model.clearSearch() }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (model.openNowOnly || model.rating4Only || model.sort != SortMode.RELEVANCE) {
                Box(Modifier.size(44.dp).clip(CircleShape).background(Aurora.card(dark)).tap {
                    model.openNowOnly = false
                    model.rating4Only = false
                    model.sort = SortMode.RELEVANCE
                    model.mapTick++
                }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.FilterAltOff, "Reset filters", tint = Aurora.accent(dark), modifier = Modifier.size(20.dp))
                }
            }
            FilterChipLabel("Open now", model.openNowOnly, menu = false) { model.openNowOnly = !model.openNowOnly; model.mapTick++ }
            var open by remember { mutableStateOf(false) }
            Box {
                FilterChipLabel(if (model.sort == SortMode.RELEVANCE) "Sort" else model.sort.label, model.sort != SortMode.RELEVANCE, menu = true) { open = true }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    SortMode.entries.forEach { m ->
                        DropdownMenuItem(text = { Text(m.label) }, onClick = { model.sort = m; model.mapTick++; open = false },
                            trailingIcon = { if (model.sort == m) Icon(Icons.Filled.Check, null) })
                    }
                }
            }
            FilterChipLabel("Rating 4.0+", model.rating4Only, menu = false) { model.rating4Only = !model.rating4Only; model.mapTick++ }
        }
        // Stage I CP2: fuel results get a grade selector + fuel sort (shared AppModel state).
        if (model.resultsContainFuel()) {
            val grades = listOf(
                FuelGrade.UNLEADED_95_E10, FuelGrade.UNLEADED_95_E5, FuelGrade.UNLEADED_98,
                FuelGrade.UNLEADED_100, FuelGrade.DIESEL_B7, FuelGrade.DIESEL_PREMIUM, FuelGrade.LPG, FuelGrade.CNG,
            )
            var gradeOpen by remember { mutableStateOf(false) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box {
                    FilterChipLabel(
                        "${SettingsText.pick("Palivo", "Fuel", SettingsText.language)}: ${AppSettings.fuelGrade.label}",
                        on = true, menu = true,
                    ) { gradeOpen = true }
                    DropdownMenu(expanded = gradeOpen, onDismissRequest = { gradeOpen = false }) {
                        grades.forEach { g ->
                            DropdownMenuItem(
                                text = { Text(g.label) },
                                onClick = { model.setFuelGrade(g); gradeOpen = false },
                                trailingIcon = { if (AppSettings.fuelGrade == g) Icon(Icons.Filled.Check, null) },
                            )
                        }
                    }
                }
                // CP2 review: off-route there is no detour to sort by — cycle only
                // Nearest <-> Lowest price here (SMALLEST_DETOUR belongs to the route sheet).
                FilterChipLabel(
                    when (model.fuelSortMode) {
                        FuelSortMode.LOWEST_PRICE ->
                            if (SettingsText.language == AppLanguage.CS) FuelSortMode.LOWEST_PRICE.csLabel else FuelSortMode.LOWEST_PRICE.enLabel
                        else -> SettingsText.pick("Nejbližší", "Nearest", SettingsText.language)
                    },
                    on = false, menu = true,
                ) {
                    model.setFuelSortMode(
                        if (model.fuelSortMode == FuelSortMode.LOWEST_PRICE) FuelSortMode.NEAREST_AHEAD
                        else FuelSortMode.LOWEST_PRICE,
                    )
                }
            }
        }
    }
}

@Composable
fun FilterChipLabel(title: String, on: Boolean, menu: Boolean, onClick: () -> Unit) {
    val dark = LocalDark.current
    Row(
        Modifier
            .heightIn(min = 44.dp)
            .clip(CircleShape)
            .then(
                if (on) Modifier.background(Aurora.ctaGradient)
                else Modifier
                    .background(Aurora.card(dark))
                    .border(BorderStroke(1.dp, Aurora.border(dark)), CircleShape)
            )
            .tap(onClick).semantics { selected = on }
            .padding(horizontal = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        val fg = if (on) Color.White else primaryText
        if (on && !menu) Icon(Icons.Filled.Check, null, Modifier.size(15.dp), tint = fg)
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = fg)
        if (menu) Icon(Icons.Filled.KeyboardArrowDown, null, Modifier.size(16.dp), tint = fg)
    }
}

@Composable
fun ResultsList(model: AppModel, modifier: Modifier = Modifier) {
    val list = rememberLazyListState(
        initialFirstVisibleItemIndex = model.resultsScrollIndex,
        initialFirstVisibleItemScrollOffset = model.resultsScrollOffset,
    )
    // Persist scroll position so returning from Place Detail restores exact query & scroll.
    LaunchedEffect(list) {
        snapshotFlow { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }
            .collect { (idx, off) ->
                model.resultsScrollIndex = idx
                model.resultsScrollOffset = off
            }
    }
    Box(modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = list,
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 68.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (model.visibleResults.isEmpty() && model.results.isNotEmpty()) {
                item {
                    Text(
                        "Nothing here matches these filters. Turn one off to see more.",
                        fontSize = KType.body,
                        color = secondaryText,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp, horizontal = 20.dp),
                    )
                }
            }
            items(model.visibleResults, key = { it.id }) { p ->
                ResultRow(model, p)
            }
            if (model.visibleResults.isNotEmpty()) {
                item {
                    val hasGoogle = model.visibleResults.any { it.source == "google" }
                    val sourceLabel = if (hasGoogle) "Results from Google · Open-data fallback active" else "Results from OpenStreetMap (open data)"
                    Text(
                        sourceLabel,
                        fontSize = KType.caption,
                        color = secondaryText,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 8.dp),
                    )
                }
            }
        }
        if (DemoScript.step == "listscroll") {
            LaunchedEffect(Unit) { kotlinx.coroutines.delay(6000); list.scrollToItem(4) }
            val atTop = list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0
            Text(
                if (atTop) "list at top" else "list scrolled",
                fontSize = KType.caption,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 80.dp).clip(CircleShape).background(Color.Red).padding(6.dp),
            )
        }
    }
}

/** Aurora Result Row card matching R05 (dark) & R10 (light) — real photo shown only when present. */
@Composable
fun ResultRow(model: AppModel, place: Place) {
    val dark = LocalDark.current
    val saved = AppSettings.isSaved(place)
    val photoUrl = remember(place.id, place.photoUrls, AppSettings.noGoogle) {
        val allowed = if (AppSettings.noGoogle) place.photoUrls.filterNot(::isGooglePhoto) else place.photoUrls
        allowed.firstOrNull()
    }
    val distanceText = remember(place.location, place.distanceMeters, model.userLatLng) {
        val meters = model.userLatLng?.distanceTo(place.location) ?: place.distanceMeters
        meters?.let { Fmt.distance(it) }
    }

    Row(
        Modifier
            .fillMaxWidth()
            .auroraCard(RoundedCornerShape(18.dp))
            .clickable { model.select(place) }
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(if (photoUrl != null) 66.dp else 44.dp)
            .clip(RoundedCornerShape(15.dp)).background(Vela.tonal(dark)), contentAlignment = Alignment.Center) {
            if (photoUrl != null) AsyncImage(
                model = photoUrl,
                contentDescription = place.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .background(secondaryText.copy(alpha = 0.16f)),
            )
            Box(Modifier.align(if (photoUrl == null) Alignment.Center else Alignment.BottomEnd)
                .size(44.dp).clip(CircleShape).tap { AppSettings.toggleSaved(place) },
                contentAlignment = Alignment.Center) {
                Icon(if (saved) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                    if (saved) "Remove ${place.name} from Saved" else "Save ${place.name}",
                    tint = if (saved) Aurora.favoritePink(dark) else primaryText,
                    modifier = if (photoUrl == null) Modifier.size(23.dp)
                        else Modifier.size(30.dp).clip(CircleShape).background(Aurora.panel(dark)).padding(5.dp))
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                place.name,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = primaryText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 20.sp,
            )
            if (place.rating != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Filled.Star, null, tint = Vela.star, modifier = Modifier.size(14.dp))
                    Text(fmt("%.1f", place.rating!!), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = primaryText)
                    place.reviewCount?.let { Text("(${Fmt.count(it)})", fontSize = 13.sp, color = secondaryText) }
                    place.category?.let {
                        Text("· $it", fontSize = 13.sp, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            } else {
                val sub = listOfNotNull(place.category, place.address).joinToString(" · ")
                if (sub.isNotEmpty()) {
                    Text(sub, fontSize = 13.sp, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (place.permanentlyClosed || place.statusText != null) {
                StatusText(place, fontSize = 13.sp)
            } else if (place.rating != null) {
                place.address?.let {
                    Text(it, fontSize = 13.sp, color = secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (distanceText != null) {
                Text(distanceText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = secondaryText, maxLines = 1)
            }
            // Stage I CP2 review: every gas station shows its price state — an honest
            // grey "Price unavailable" when no quote covered it (CZ w/o key, Sydney, Tokyo).
            if (FuelStationClassifier.isFuelStation(place, model.resultsCategoryKey)) {
                val quote = model.fuelQuoteFor(place)
                val czech = SettingsText.language == AppLanguage.CS
                val current = quote?.let {
                    FuelTruthRules.currentPrice(it, AppSettings.fuelGrade, nowMillis(), model.fuelTtl(it.providerId)) != null
                } == true
                Text(
                    quote?.let {
                        FuelText.displayText(it, AppSettings.fuelGrade, nowMillis(), model.fuelTtl(it.providerId), czech)
                    } ?: FuelText.unavailable(czech),
                    fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                    color = if (current) Color(0xFF16A34A) else secondaryText,
                )
            }
            Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(if (dark) Color(0xFF1D4D80) else Color(0xFFE7F0FF))
                    .border(1.dp, Aurora.activeBorder(dark), CircleShape)
                    .clickable { model.selected = place; model.openDirections(place) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.NearMe, "Directions to ${place.name}", tint = Aurora.accent(dark), modifier = Modifier.size(20.dp))
            }
        }
    }
}
