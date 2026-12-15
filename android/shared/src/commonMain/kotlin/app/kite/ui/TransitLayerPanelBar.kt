package app.kite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AltRoute
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DirectionsBus
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.AppModel
import app.kite.AppSettings
import app.kite.LocalDark
import app.kite.Vela
import app.kite.core.TransitControl
import app.kite.core.TransitControlStatus
import app.kite.core.TransitFilterMode
import app.kite.core.TransitLayerPanelState
import app.kite.core.TransitLineColorMode
import app.kite.core.LiveVehicleSourcePref
import app.kite.core.TransitMapLayer
import app.kite.core.TransitProvider
import app.kite.glass
import app.kite.primaryText
import app.kite.secondaryText

/**
 * B2: the compact transit layer panel. Layout adapts to width (tabs share the first row;
 * the mode row scrolls rather than clips). All three tabs are always present; highlight
 * shows the edit target, a check shows enabled — two independent facts. Off disables only
 * the current target; X hides only the panel.
 */
@Composable
fun TransitLayerPanelBar(model: AppModel) {
    val s = AppSettings
    val dark = LocalDark.current
    val lang = SettingsText.language
    val panel: TransitLayerPanelState = model.transitPanel
    val target = panel.editTarget

    fun layerLabel(layer: TransitMapLayer): String = when (layer) {
        TransitMapLayer.LIVE_VEHICLES -> SettingsText.pick("Živá vozidla", "Live vehicles", lang)
        TransitMapLayer.LINES -> SettingsText.pick("Linky", "Lines", lang)
        TransitMapLayer.STOPS -> SettingsText.pick("Zastávky", "Stops", lang)
    }
    fun layerIcon(layer: TransitMapLayer): ImageVector = when (layer) {
        TransitMapLayer.LIVE_VEHICLES -> Icons.Filled.DirectionsBus
        TransitMapLayer.LINES -> Icons.Filled.AltRoute
        TransitMapLayer.STOPS -> Icons.Filled.Place
    }
    // VoiceOver names the exact action this tap performs.
    fun tabActionLabel(layer: TransitMapLayer): String {
        val name = layerLabel(layer)
        return if (layer in panel.enabledLayers) {
            SettingsText.pick("Zobrazit filtry: $name", "Show filters: $name", lang)
        } else {
            SettingsText.pick("Zapnout: $name", "Turn on $name", lang)
        }
    }

    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp)
            .glass(RoundedCornerShape(16.dp)).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Local chip builders shared by the wide and narrow header layouts.
        @Composable
        fun OffChip() {
            Box(
                Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(16.dp))
                    .background(Vela.chip(dark))
                    .tap { model.turnOffTransitTarget() }
                    .semantics {
                        contentDescription = SettingsText.pick(
                            "Vypnout: ${layerLabel(target)}",
                            "Turn off ${layerLabel(target)}",
                            lang,
                        )
                    }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Filled.PowerSettingsNew, null, tint = primaryText, modifier = Modifier.size(17.dp))
                    Text(
                        SettingsText.pick("Vypnout", "Off", lang),
                        color = primaryText, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                        maxLines = 1,
                    )
                }
            }
        }

        @Composable
        fun CloseChip() {
            // X hides ONLY the panel — never a layer, feed, vehicle, or filter.
            Box(
                Modifier.size(44.dp).clip(CircleShape).background(Vela.chip(dark))
                    .tap { model.closeTransitPanel() }
                    .semantics {
                        contentDescription = SettingsText.pick("Skrýt panel vrstev", "Hide layers panel", lang)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Close, null, tint = primaryText, modifier = Modifier.size(19.dp))
            }
        }

        @Composable
        fun TabChip(layer: TransitMapLayer, modifier: Modifier = Modifier) {
            val enabled = layer in panel.enabledLayers
            val isTarget = target == layer
            val selectedColor = if (layer == TransitMapLayer.LIVE_VEHICLES) Color(0xFF007369) else Color(0xFF2456CE)
            Row(
                modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(16.dp))
                    .background(if (isTarget) selectedColor else Vela.chip(dark))
                    .tap { model.tapTransitTab(layer) }
                    .semantics {
                        contentDescription = tabActionLabel(layer)
                        selected = isTarget
                    }
                    .padding(horizontal = 4.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            ) {
                Icon(layerIcon(layer), null, tint = if (isTarget) Color.White else primaryText, modifier = Modifier.size(17.dp))
                Text(
                    layerLabel(layer), color = if (isTarget) Color.White else primaryText,
                    fontWeight = FontWeight.Bold, fontSize = 13.sp, lineHeight = 16.sp,
                    textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (enabled) {
                    Icon(Icons.Filled.Check, null, tint = if (isTarget) Color.White else primaryText, modifier = Modifier.size(13.dp))
                }
            }
        }

        // B2 review: narrow widths (320-375pt) and large text wrap to two rows instead of
        // clipping — Off stays immediately left of Live vehicles, X stays upper right.
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val narrow = maxWidth < 370.dp || LocalDensity.current.fontScale > 1.15f
            if (!narrow) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    OffChip()
                    for (layer in TransitMapLayer.ORDER) {
                        TabChip(layer, Modifier.weight(1f))
                    }
                    CloseChip()
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        OffChip()
                        TabChip(TransitMapLayer.LIVE_VEHICLES, Modifier.weight(1f))
                        CloseChip()
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        TabChip(TransitMapLayer.LINES, Modifier.weight(1f))
                        TabChip(TransitMapLayer.STOPS, Modifier.weight(1f))
                    }
                }
            }
        }

        // Second row: source/color summary for the edit target + that layer's OWN mode filter.
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (target == TransitMapLayer.LIVE_VEHICLES) {
                // C3: the vehicle-only source selector (independent of routing/boards source).
                var sourceMenuOpen by remember { mutableStateOf(false) }
                Box {
                    Box(
                        Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(16.dp))
                            .background(Vela.chip(dark))
                            .tap { sourceMenuOpen = true }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                when (s.transitVehicleSource) {
                                    LiveVehicleSourcePref.AUTO -> SettingsText.pick("Automaticky", "Auto", lang)
                                    LiveVehicleSourcePref.OBEHY -> "Oběhy"
                                    LiveVehicleSourcePref.TRANSITOUS -> "Transitous"
                                },
                                color = primaryText, fontWeight = FontWeight.Bold, fontSize = 12.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Icon(Icons.Filled.ArrowDropDown, null, tint = primaryText, modifier = Modifier.size(16.dp))
                        }
                    }
                    DropdownMenu(expanded = sourceMenuOpen, onDismissRequest = { sourceMenuOpen = false }) {
                        for (pref in LiveVehicleSourcePref.entries) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        when (pref) {
                                            LiveVehicleSourcePref.AUTO -> SettingsText.pick("Automaticky", "Auto", lang)
                                            LiveVehicleSourcePref.OBEHY -> "Oběhy"
                                            LiveVehicleSourcePref.TRANSITOUS -> "Transitous"
                                        },
                                    )
                                },
                                onClick = {
                                    sourceMenuOpen = false
                                    if (s.transitVehicleSource != pref) {
                                        s.transitVehicleSource = pref
                                        model.onTransitVehicleSourceChanged()
                                    }
                                },
                            )
                        }
                    }
                }
            } else {
                Box(
                    Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(16.dp))
                        .background(Vela.chip(dark))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        when (target) {
                            TransitMapLayer.LINES -> SettingsText.pick("Automaticky", "Auto", lang)
                            TransitMapLayer.LIVE_VEHICLES -> SettingsText.pick("Automaticky", "Auto", lang)
                            TransitMapLayer.STOPS -> SettingsText.pick("Režimy", "Modes", lang)
                        },
                        color = primaryText, fontWeight = FontWeight.Bold, fontSize = 12.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Box(Modifier.weight(1f)) {
                when (target) {
                    TransitMapLayer.LIVE_VEHICLES -> TransitModeChipRow(
                        selected = s.transitVehicleModes,
                        colorMode = TransitLineColorMode.BY_TRANSPORT_TYPE,
                        onChange = { s.transitVehicleModes = it },
                    )
                    TransitMapLayer.LINES -> TransitModeChipRow(
                        selected = s.transitFilterModes,
                        colorMode = s.transitLineColorMode,
                        onChange = { model.setTransitFilterModes(it) },
                        onIsolate = { mode -> model.isolateTransitMode(mode) },
                        isolatedMode = model.transitIsolatedMode,
                        onRestoreSelection = { model.restoreTransitModes() },
                    )
                    TransitMapLayer.STOPS -> TransitModeChipRow(
                        selected = s.transitStopModes,
                        onChange = { s.transitStopModes = it },
                    )
                }
            }
        }

        if (target == TransitMapLayer.LINES) {
            TransitLineColorModeSwitch(model)
            if (model.transitFocusedLineKey != null) {
                Row(
                    Modifier.heightIn(min = 44.dp).clip(CircleShape).background(Vela.chip(dark))
                        .tap { model.clearTransitLineFocus() }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(Icons.Filled.Close, null, tint = secondaryText, modifier = Modifier.size(16.dp))
                    Text(
                        SettingsText.pick("Zrušit zaměření linky", "Clear line focus"),
                        fontSize = 13.sp, fontWeight = FontWeight.Medium, color = primaryText,
                    )
                }
            }
        }

        if (target == TransitMapLayer.LIVE_VEHICLES) {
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
            Text(statusText, fontSize = 12.sp, color = secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
