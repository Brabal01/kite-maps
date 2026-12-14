@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.kite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.*
import app.kite.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/**
 * "Share diagnostics": checks that the services Kite leans on answer, and packs the results
 * (plus, if you choose, a picture of the map) into a ZIP you can send with a bug report.
 * Adapted from Ausbloke's Kite fork (github.com/NotDiscordOfficial/kite-maps), GPL-3.0.
 * Tests use a fixed spot in central London, never your position.
 */
private data class DiagnosticResult(val preview: String, val zipPath: String)

@Composable
fun DiagnosticsSettings(model: AppModel) {
    val lang = SettingsText.language
    val scope = rememberCoroutineScope()
    var includeMap by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf(SettingsText.pick("Připraveno", "Ready", lang)) }
    var report by remember { mutableStateOf<DiagnosticResult?>(null) }
    // Each check with a tick or a cross once it's done (null while it runs).
    var checks by remember { mutableStateOf<List<Pair<String, Boolean?>>>(emptyList()) }

    SettingsGroup(footer = SettingsText.pick(
        "Ověří, že Waze a OpenStreetMap odpovídají, a uloží to spolu s verzí Kite, modelem telefonu a nastavením do malého souboru pro hlášení chyby. Nic se neodešle, dokud jej sami nesdílíte. Obrázek mapy může ukázat vaši polohu, proto jej nechte vypnutý, pokud nepomůže.",
        "Checks that Waze and OpenStreetMap answer, and puts that with your Kite version, phone model and settings into a small file " +
            "to send with a bug report. Nothing is sent until you share it. The map picture can show where you are, so leave it off unless it helps.",
        lang,
    )) {
        ToggleRow(
            SettingsText.pick("Přiložit obrázek mapy", "Include a picture of the map", lang),
            FeatureRole.MAP_LAYERS, includeMap,
        ) { includeMap = it }
        HorizontalDivider()
        SettingsActionRow(
            title = if (running) SettingsText.pick("Testuji…", "Testing…", lang)
            else SettingsText.pick("Spustit testy", "Run tests", lang),
            role = FeatureRole.DIAGNOSTICS,
            detail = if (running) SettingsText.pick("Testování může trvat minutu.", "Testing… this can take a minute.", lang) else null,
            showChevron = false,
            onClick = {
                if (running) return@SettingsActionRow
                running = true; report = null; checks = emptyList()
                status = SettingsText.pick("Testuji… může to trvat minutu.", "Testing… this can take a minute.", lang)
                scope.launch {
                    report = runDiagnostics(model, includeMap) { name, ok ->
                        checks = checks.filter { it.first != name } + (name to ok)
                    }
                    val failed = checks.count { it.second == false }
                    status = when {
                        report == null -> SettingsText.pick("Soubor se nepodařilo vytvořit.", "Couldn't make the file.", lang)
                        failed == 0 -> SettingsText.pick("Všechny testy prošly. Připraveno ke sdílení.", "All checks passed. Ready to share.", lang)
                        else -> SettingsText.pick(
                            "$failed z ${checks.size} testů selhalo. Přiložte to k hlášení chyby.",
                            "$failed of ${checks.size} checks failed. Share this with your bug report.",
                            lang,
                        )
                    }
                    running = false
                }
            },
        )
        for ((name, ok) in checks) {
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                when (ok) {
                    null -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    true -> Icon(Icons.Filled.CheckCircle, SettingsText.pick("Prošlo", "Passed", lang), tint = Vela.open, modifier = Modifier.size(20.dp))
                    false -> Icon(Icons.Filled.Cancel, SettingsText.pick("Selhalo", "Failed", lang), tint = Vela.closed, modifier = Modifier.size(20.dp))
                }
                Text(name, fontSize = KType.body, color = primaryText, modifier = Modifier.weight(1f))
            }
        }
        HorizontalDivider()
        Text(status, fontSize = KType.footnote, color = secondaryText, modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp))
        report?.let { result ->
            HorizontalDivider()
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    SettingsText.pick("Náhled v aplikaci", "In-app preview", lang),
                    fontSize = KType.headline, fontWeight = FontWeight.Bold, color = primaryText,
                )
                Text(
                    SettingsText.pick(
                        "Redigováno ve výchozím stavu: souřadnice, osobní místa, e-maily, telefony, identifikátory, odkazy a tokeny jsou odstraněny.",
                        "Redacted by default: coordinates, personal places, emails, phones, identifiers, links and tokens are removed.",
                        lang,
                    ),
                    fontSize = KType.caption, fontWeight = FontWeight.SemiBold, color = Vela.open,
                )
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 260.dp).verticalScroll(rememberScrollState())
                        .clip(RoundedCornerShape(12.dp)).background(Vela.chip(LocalDark.current))
                        .padding(10.dp),
                ) {
                    Text(result.preview, fontSize = 11.sp, color = primaryText)
                }
            }
            HorizontalDivider()
            SettingsActionRow(
                title = SettingsText.pick("Sdílet diagnostiku", "Share diagnostics", lang),
                role = FeatureRole.CREDITS,
                showChevron = false,
                onClick = {
                    Phone.shareFile(result.zipPath, "application/zip",
                        SettingsText.pick("Sdílet diagnostiku", "Share diagnostics", lang))
                },
            )
        }
    }    // Moved here from Road alerts: whether Waze is answering, for bug reports.
    if (AppSettings.wazeOn) WazeConnectionGroup()
    MapDiagnosticsGroup(model)
    CompanionGroup(model)
}

/**
 * G3/G4 honest companion capability reporting: real WatchConnectivity state from the
 * phone relay, and the CarPlay entitlement gap stated plainly. No fake toggles, no
 * mock previews — this build has no watchOS target and no CarPlay entitlement.
 */
@Composable
private fun CompanionGroup(model: AppModel) {
    val lang = SettingsText.language
    val czech = lang == AppLanguage.CS
    // Live relay state (probed at launch), so this is true even before the first drive.
    val watchState = CompanionSession.watchState
    val carPlayState = model.carPlaySessionState.capability
    SettingsGroup(
        header = SettingsText.pick("Společníci", "Companions", lang),
        footer = SettingsText.pick(
            "Hodinky dostávají živé navádění jen přes skutečné spojení telefonu. CarPlay v tomto buildu chybí potřebné oprávnění Apple — navigace běží beze změny na iPhonu.",
            "The watch receives live guidance only over a real phone link. This build lacks Apple's CarPlay entitlement — navigation keeps running on iPhone unchanged.",
            lang,
        ),
    ) {
        SettingsValueRow(
            SettingsText.pick("Apple Watch", "Apple Watch", lang),
            FeatureRole.DIAGNOSTICS,
            when (watchState) {
                WatchConnectionState.UNSUPPORTED -> SettingsText.pick("Nepodporováno", "Unsupported", lang)
                WatchConnectionState.UNPAIRED -> SettingsText.pick("Není spárováno", "Not paired", lang)
                WatchConnectionState.WATCH_APP_NOT_INSTALLED -> SettingsText.pick("Aplikace na hodinkách chybí", "Watch app missing", lang)
                WatchConnectionState.REACHABLE -> SettingsText.pick("Dostupné", "Reachable", lang)
                WatchConnectionState.BACKGROUND_QUEUED -> SettingsText.pick("Ve frontě na pozadí", "Queued in background", lang)
                WatchConnectionState.DISCONNECTED -> SettingsText.pick("Odpojeno", "Disconnected", lang)
            },
        )
        HorizontalDivider()
        Text(
            SettingsText.pick(
                "Tento build nemá cíl pro watchOS: telefonní relé posílá navádění jen do již nainstalované aplikace Kite na hodinkách (není-li žádná, hodinky nic nedostanou).",
                "This build has no watchOS target: the phone relay only sends guidance to an already-installed Kite watch app (with none installed, the watch receives nothing).",
                lang,
            ),
            fontSize = KType.footnote, color = secondaryText,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        )
        HorizontalDivider()
        SettingsValueRow(
            "CarPlay",
            FeatureRole.DIAGNOSTICS,
            when (carPlayState) {
                CarPlayCapabilityState.MISSING_ENTITLEMENT -> SettingsText.pick("Chybí oprávnění Apple", "Missing Apple entitlement", lang)
                CarPlayCapabilityState.READY_IDLE -> SettingsText.pick("Připraveno", "Ready", lang)
                CarPlayCapabilityState.CONNECTED -> SettingsText.pick("Připojeno", "Connected", lang)
                CarPlayCapabilityState.DISCONNECTED_HANDSET_RESUMED -> SettingsText.pick("Navazuje iPhone", "Handset resumed", lang)
            },
        )
        HorizontalDivider()
        Text(
            CarPlayTemplateCoordinator.gapExplanation(czech),
            fontSize = KType.footnote, color = secondaryText,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        )
    }
}

/**
 * Stage B: one-tap redacted map report for bug reports. Counts and states only —
 * no coordinates, street or place names, destinations or credentials, and nothing
 * is sent anywhere until the user pastes it into a report themselves. The signal
 * counts are recomputed with the same selection calls both renderers use, so
 * "shown" is the renderer's actual input for the current camera.
 */
@Composable
private fun MapDiagnosticsGroup(model: AppModel) {
    val lang = SettingsText.language
    var copied by remember { mutableStateOf(false) }
    SettingsGroup(
        header = SettingsText.pick("Diagnostika mapy", "Map diagnostics", lang),
        footer = SettingsText.pick(
            "Zkopíruje krátký souhrn o aktuální trase, šipce a signálech pro hlášení chyby. Souřadnice, názvy ulic ani cíle se do něj nedostanou a nikam se sám neodesílá.",
            "Copies a short summary of the current route, arrow and signals for a bug report. No coordinates, street names or destinations are included, and nothing is sent anywhere by itself.",
            lang,
        ),
    ) {
        SettingsActionRow(
            title = SettingsText.pick("Kopírovat souhrn mapy", "Copy map summary", lang),
            role = FeatureRole.DIAGNOSTICS,
            detail = if (copied) SettingsText.pick("Zkopírováno.", "Copied.") else null,
            showChevron = false,
            onClick = {
                Phone.copy(DiagnosticRedactor.redact(buildMapDiagnosticsReport(model), diagnosticRedactionContext()))
                copied = true
            },
        )
    }
}

/** Redacted, coordinate-free map state for a bug report (see [MapDiagnosticsGroup]). */
internal fun buildMapDiagnosticsReport(model: AppModel): String {
    val s = AppSettings
    val nav = model.nav
    val route = nav?.route ?: model.directions?.route
    val line = route?.polyline.orEmpty()
    val map = model.map
    val zoom = map?.cameraPosition?.zoom ?: 0.0
    val bounds = map?.visibleBounds?.let {
        SignalBounds(it.latitudeNorth, it.longitudeEast, it.latitudeSouth, it.longitudeWest)
    }
    val center = map?.cameraPosition?.target
    val puck = model.glide.displayedCoord
    val alongShown = model.glide.displayedAlong
    val gapText = if (line.size >= 2 && puck != null) {
        val atAlong = alongShown?.let { Geo.point(line, it) }
        val gap = atAlong?.distanceTo(puck)
        val offset = Geo.project(puck, line).offset
        "along=${alongShown?.toInt()} gapAtAlong=${gap?.let { fmt("%.1f", it) } ?: "?"}m projectOffset=${fmt("%.1f", offset)}m"
    } else "none"
    val held = nav?.routeSignals.orEmpty()
    val kindCounts = held.groupingBy { it.kind.key }.eachCount().entries.sortedBy { it.key }
        .joinToString(",") { "${it.key}=${it.value}" }.ifEmpty { "none" }
    val selection = if (nav != null) {
        val sel = Signals.guidance(
            active = Signals.guidanceActive(nav.signalsActive, nav.itinerary != null),
            route = held,
            viewport = model.kiteMap?.knownSignals().orEmpty(),
            bounds = bounds,
            zoom = zoom,
            center = center,
            traveledMeters = nav.progress?.alongMeters ?: 0.0,
        )
        val shown = Signals.forMode(
            Signals.withoutNavigationOverlap(sel.signals, puck, nav.nextManeuver?.location),
            nav.route.mode,
        )
        "total=${sel.total} inViewport=${sel.inViewport} shown=${shown.size} dropped=${sel.dropped}"
    } else if (model.directions?.route != null) {
        val sel = Signals.planningLights(
            route = RouteSignalPrefetch.peek(model.directions?.route?.id ?: "").orEmpty(),
            bounds = bounds,
            zoom = zoom,
            center = center,
        )
        "total=${sel.total} inViewport=${sel.inViewport} shown=${sel.signals.size} dropped=${sel.dropped}"
    } else "no route"
    return listOf(
        "Kite map diagnostics (redacted)",
        "Build: ${Phone.appVersion}",
        "Renderer: ${s.mapEngine.name} look=${s.driveLook.name} navigating=${nav != null} " +
            "following=${nav?.following} routeGeneration=${nav?.routeGeneration}",
        "Route: source=${route?.source} guidance=${route?.guidanceSource} bundle=${route?.guidanceBundle} " +
            "fallback=${route?.guidanceFallbackReason} vertices=${line.size}",
        "Arrow gap: $gapText",
        "Camera zoom: ${fmt("%.1f", zoom)} bounds=${bounds != null}",
        "Signals prefetch: ${RouteSignalPrefetch.diagnostics()}",
        "Route signals held: ${held.size} kinds=$kindCounts",
        "Renderer selection: $selection",
    ).joinToString("\n")
}

/** One redaction context for every diagnostics export (never prints personal names). */
private fun diagnosticRedactionContext(): RedactionContext {
    val s = AppSettings
    return RedactionContext(
        home = s.home?.name,
        work = s.work?.name,
        savedPlaceNames = s.saved.map { it.name },
        tripHistoryPlaceNames = s.tripHistory.flatMap { listOf(it.originName, it.destinationName) },
        customStrings = listOfNotNull(s.parking?.name, s.trip?.destination?.name),
    )
}

private suspend fun runDiagnostics(model: AppModel, includeMap: Boolean, progress: (String, Boolean?) -> Unit): DiagnosticResult? {
    val s = AppSettings
    val map = if (includeMap) model.mapPicture() else null
    val lines = mutableListOf(
        "Kite diagnostics",
        "Created (UTC): ${Clock.System.now()}",
        "Kite: ${Phone.appVersion}",
        "App ID: ${Phone.appId}",
        "Phone: ${Phone.deviceName}",
        "Location allowed: ${LocationService.authorized}, precise: ${!model.location.reducedAccuracy}",
        "GPS accuracy now: ${model.location.last?.let { "${it.accuracy.toInt()} m" } ?: "no fix"}",
        "GPS last rejection: ${model.location.lastRejection?.name ?: "none"}",
        "Road alerts: ${s.wazeOn}, on map: ${s.wazeOnMap}, heat map: ${s.wazeHeatmap}, no Google: ${s.noGoogle}",
        "Speed cameras: ${s.speedCameras}, plate cameras: ${s.plateCameras}, surveillance: ${s.surveillanceCameras}",
        "Live cameras: ${s.liveCams} (road ${s.liveRoadCams}, webcams ${s.liveWebcams}, route ${s.liveCamsOnRoute}), list: ${LiveCamStore.status ?: "not loaded"}",
        "Navigating: ${model.nav != null}",
        "Map picture included: ${map != null} (it can show where you are).",
        "No GPS position, searches, saved places or accounts are in this file.",
        "",
        model.coldStartSnapshot.summary(czech = AppSettings.appLanguage == AppLanguage.CS),
        PerformanceProfiler.summarize(),
        "",
        "Service tests (fixed box in central London):",
    )
    suspend fun <T> timed(name: String, work: suspend () -> T?, describe: (T) -> String) {
        progress(name, null)
        val t0 = elapsedRealtime()
        val result = runCatching { work() }.getOrNull()
        val ms = elapsedRealtime() - t0
        progress(name, result != null)
        lines += "$name: " + (result?.let(describe) ?: "FAILED") + ", $ms ms"
    }
    timed("Waze live map", { Waze.alerts(51.49, -0.15, 51.53, -0.08) }) { "${it.size} reports" }
    timed("Speed cameras (OpenStreetMap)", { Overpass.cameras(51.49, -0.15, 51.53, -0.08, speed = true, plate = true) }) { "${it.size} cameras" }

    return withContext(Dispatchers.IO) {
        // I7: preview and packaged text are the SAME redacted string.
        val redacted = DiagnosticRedactor.redact(lines.joinToString("\n"), diagnosticRedactionContext())
        val files = listOf("diagnostics.txt" to redacted.encodeToByteArray()) +
            listOfNotNull(map?.let { "map.png" to it })
        val path = cacheDir() + "/shared/Kite-diagnostics.zip"
        val written = path.takeIf { Disk.write(it, storedZip(files)) }
        written?.let { DiagnosticResult(redacted, it) }
    }
}

/** A ZIP with the files kept as they are (not squeezed): the report is tiny and the PNG is already packed. */
internal fun storedZip(files: List<Pair<String, ByteArray>>): ByteArray {
    val out = Bytes(files.sumOf { it.second.size } + 256)
    val central = Bytes()
    fun Bytes.u16(v: Int) { write(v and 0xff); write((v shr 8) and 0xff) }
    fun Bytes.u32(v: Long) { u16((v and 0xffff).toInt()); u16(((v shr 16) and 0xffff).toInt()) }
    for ((name, data) in files) {
        val offset = out.size.toLong()
        val crc = crc32(data)
        val nameBytes = name.encodeToByteArray()
        out.u32(0x04034b50); out.u16(20); out.u16(0x0800); out.u16(0); out.u16(0); out.u16(0x21)
        out.u32(crc); out.u32(data.size.toLong()); out.u32(data.size.toLong()); out.u16(nameBytes.size); out.u16(0)
        out.write(nameBytes); out.write(data)
        central.u32(0x02014b50); central.u16(20); central.u16(20); central.u16(0x0800); central.u16(0); central.u16(0); central.u16(0x21)
        central.u32(crc); central.u32(data.size.toLong()); central.u32(data.size.toLong()); central.u16(nameBytes.size)
        central.u16(0); central.u16(0); central.u16(0); central.u16(0); central.u32(0); central.u32(offset)
        central.write(nameBytes)
    }
    val start = out.size.toLong()
    val dir = central.toByteArray()
    out.write(dir)
    out.u32(0x06054b50); out.u16(0); out.u16(0); out.u16(files.size); out.u16(files.size)
    out.u32(dir.size.toLong()); out.u32(start); out.u16(0)
    return out.toByteArray()
}
