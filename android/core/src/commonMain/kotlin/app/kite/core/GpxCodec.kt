package app.kite.core

/** G16 one parsed GPX point (elevation/time only when the file carries them). */
data class GpxPoint(
    val point: LatLng,
    val elevationMeters: Double? = null,
    val timeMillis: Long? = null,
    val name: String? = null,
)

/**
 * G16 parsed document. Track segments stay distinct lists — segment breaks are real
 * pauses/jumps in the recording and are NEVER joined with a synthetic connector.
 */
data class GpxDocument(
    val name: String?,
    val segments: List<List<GpxPoint>>,
    val routePoints: List<GpxPoint> = emptyList(),
    val waypoints: List<GpxPoint> = emptyList(),
) {
    val pointCount: Int get() = segments.sumOf { it.size } + routePoints.size + waypoints.size

    /** Everything a map can draw: track segments plus a route-only `<rte>` line (2+ points). */
    val drawableSegments: List<List<GpxPoint>>
        get() = segments + listOfNotNull(routePoints.takeIf { it.size >= 2 })

    /** Sum of per-segment travel only (no cross-segment connectors). */
    val totalDistanceMeters: Double
        get() = segments.sumOf { segment ->
            segment.zipWithNext().sumOf { (a, b) -> a.point.distanceTo(b.point) }
        } + routePoints.zipWithNext().sumOf { (a, b) -> a.point.distanceTo(b.point) }

    val segmentCount: Int get() = segments.size

    val waypointCount: Int get() = waypoints.size

    val bounds: SignalBounds?
        get() {
            val all = segments.flatten().map { it.point } + routePoints.map { it.point } + waypoints.map { it.point }
            if (all.isEmpty()) return null
            return SignalBounds(
                north = all.maxOf { it.lat }, east = all.maxOf { it.lng },
                south = all.minOf { it.lat }, west = all.minOf { it.lng },
            )
        }

    /** Total positive elevation gain where `<ele>` data exists; null when none does. */
    val elevationGainMeters: Double?
        get() {
            var any = false
            var gain = 0.0
            for (segment in segments + listOf(routePoints)) {
                val elevations = segment.mapNotNull { it.elevationMeters }
                if (elevations.size < 2) continue
                any = true
                elevations.zipWithNext().forEach { (a, b) -> if (b > a) gain += b - a }
            }
            return if (any) gain else null
        }

    val allPoints: List<LatLng>
        get() = segments.flatten().map { it.point } + routePoints.map { it.point }
}

enum class GpxErrorKind { TOO_LARGE, TOO_MANY_POINTS, MALFORMED, EMPTY }

sealed class GpxParseResult {
    data class Ok(val document: GpxDocument) : GpxParseResult()
    data class Error(val kind: GpxErrorKind) : GpxParseResult()
}

/**
 * G16 strict GPX parser: size/point caps enforced before parsing, segment breaks
 * preserved, malformed or empty input rejected with a typed reason (localized by UI).
 */
object GpxParser {
    const val MAX_BYTES = 5_000_000
    const val MAX_POINTS = 50_000

    fun parseBytes(bytes: ByteArray): GpxParseResult {
        if (bytes.size > MAX_BYTES) return GpxParseResult.Error(GpxErrorKind.TOO_LARGE)
        return parse(bytes.decodeToString())
    }

    fun parse(xml: String): GpxParseResult {
        if (xml.isBlank()) return GpxParseResult.Error(GpxErrorKind.EMPTY)
        if (xml.length > MAX_BYTES) return GpxParseResult.Error(GpxErrorKind.TOO_LARGE)
        if (!xml.contains("<gpx", ignoreCase = true)) return GpxParseResult.Error(GpxErrorKind.MALFORMED)

        val segmentMatches = Regex("<trkseg[^>]*>(.*?)</trkseg>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .findAll(xml).toList()
        val segments = mutableListOf<List<GpxPoint>>()
        for (match in segmentMatches) {
            val parsed = parsePoints(match.groupValues[1], "trkpt")
                ?: return GpxParseResult.Error(GpxErrorKind.MALFORMED)
            if (parsed.isNotEmpty()) segments += parsed
        }
        val routePoints = parsePoints(xml, "rtept") ?: return GpxParseResult.Error(GpxErrorKind.MALFORMED)
        val waypoints = parsePoints(xml, "wpt") ?: return GpxParseResult.Error(GpxErrorKind.MALFORMED)
        val total = segments.sumOf { it.size } + routePoints.size + waypoints.size
        if (total > MAX_POINTS) return GpxParseResult.Error(GpxErrorKind.TOO_MANY_POINTS)
        if (segments.isEmpty() && routePoints.isEmpty() && waypoints.isEmpty()) {
            return GpxParseResult.Error(GpxErrorKind.EMPTY)
        }
        val name = documentName(xml)
        return GpxParseResult.Ok(GpxDocument(name, segments, routePoints, waypoints))
    }

    private fun documentName(xml: String): String? {
        // Prefer the track name, then the document metadata name.
        val trkStart = xml.indexOf("<trk", ignoreCase = true)
        val scope = if (trkStart >= 0) xml.substring(trkStart) else xml
        return Regex("<name>([^<]*)</name>", RegexOption.IGNORE_CASE)
            .find(scope)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** Points of [tag] inside [scope]; null when any point tag is malformed. */
    private fun parsePoints(scope: String, tag: String): List<GpxPoint>? {
        val pointRe = Regex("<$tag\\s+[^>]*>", RegexOption.IGNORE_CASE)
        val matches = pointRe.findAll(scope).toList()
        if (matches.isEmpty()) return emptyList()
        val out = mutableListOf<GpxPoint>()
        for (match in matches) {
            val openTag = match.value
            val lat = Regex("""lat="([^"]+)"""").find(openTag)?.groupValues?.get(1)?.toDoubleOrNull()
            val lon = Regex("""lon="([^"]+)"""").find(openTag)?.groupValues?.get(1)?.toDoubleOrNull()
            if (lat == null || lon == null || lat !in -90.0..90.0 || lngValid(lon).not()) {
                return null
            }
            // A self-closing point has no body. Searching for the next closing tag would read
            // into the following point and steal its elevation/time.
            val selfClosing = openTag.trimEnd().endsWith("/>")
            val body = if (selfClosing) {
                ""
            } else {
                // Search the original scope directly: no full-tail substring copy per point.
                val closeIndex = scope.indexOf("</$tag>", startIndex = match.range.last + 1, ignoreCase = true)
                if (closeIndex >= 0) scope.substring(match.range.last + 1, closeIndex) else ""
            }
            out += GpxPoint(
                point = LatLng(lat, lon),
                elevationMeters = Regex("<ele>([^<]*)</ele>", RegexOption.IGNORE_CASE)
                    .find(body)?.groupValues?.get(1)?.toDoubleOrNull(),
                timeMillis = Regex("<time>([^<]*)</time>", RegexOption.IGNORE_CASE)
                    .find(body)?.groupValues?.get(1)?.let(::isoToEpochMillis),
                name = Regex("<name>([^<]*)</name>", RegexOption.IGNORE_CASE)
                    .find(body)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() },
            )
            if (out.size > MAX_POINTS) return out
        }
        return out
    }

    private fun lngValid(lon: Double): Boolean = lon in -180.0..180.0

    internal fun isoToEpochMillis(text: String): Long? {
        val datePart = text.substringBefore('T')
        val timePart = text.substringAfter('T', "").substringBefore('Z').substringBefore('+')
        val d = datePart.split('-').mapNotNull { it.toLongOrNull() }
        if (d.size != 3) return null
        val t = timePart.split(':').map { it.toLongOrNull() ?: 0L }
        val days = TripStatisticsCalculator.daysFromCivil(d[0], d[1], d[2])
        return days * 86_400_000L +
            t.getOrElse(0) { 0L } * 3_600_000L +
            t.getOrElse(1) { 0L } * 60_000L +
            t.getOrElse(2) { 0L } * 1000L
    }

    fun errorText(kind: GpxErrorKind, czech: Boolean): String = when (kind) {
        GpxErrorKind.TOO_LARGE -> if (czech) {
            "Soubor je příliš velký (limit 5 MB)."
        } else {
            "File is too large (5 MB limit)."
        }
        GpxErrorKind.TOO_MANY_POINTS -> if (czech) {
            "Soubor obsahuje příliš mnoho bodů (limit 50 000)."
        } else {
            "File has too many points (50,000 limit)."
        }
        GpxErrorKind.MALFORMED -> if (czech) {
            "Soubor není platný GPX."
        } else {
            "Not a valid GPX file."
        }
        GpxErrorKind.EMPTY -> if (czech) {
            "GPX neobsahuje žádné body trasy."
        } else {
            "GPX contains no track points."
        }
    }
}

/**
 * G17 GPX 1.1 exporter. Sensitive metadata (personal place names, raw timestamps,
 * device info) is stripped BY DEFAULT: the exported name is generic and no times
 * are written unless the user explicitly opts in.
 */
object GpxExporter {

    fun exportRoute(
        route: Route,
        stripSensitiveMetadata: Boolean = true,
        exportName: String? = null,
    ): String {
        val name = when {
            !stripSensitiveMetadata && !exportName.isNullOrBlank() -> exportName
            !stripSensitiveMetadata && !route.summary.isNullOrBlank() -> route.summary!!
            else -> "Kite route"
        }
        val body = route.polyline.joinToString("") { point ->
            "        <trkpt lat=\"${fmtLatLon(point.lat)}\" lon=\"${fmtLatLon(point.lng)}\"></trkpt>\n"
        }
        return document(name, segments = listOf(body))
    }

    fun exportTrip(
        entry: TripHistoryEntry,
        stripSensitiveMetadata: Boolean = true,
    ): String {
        val name = if (stripSensitiveMetadata) {
            "Kite trip"
        } else {
            listOfNotNull(
                entry.originName.takeIf { it.isNotBlank() },
                entry.destinationName.takeIf { it.isNotBlank() },
            ).joinToString(" to ").ifBlank { "Kite trip" }
        }
        // No route geometry means no track points. Never invent a Null Island point to fill a segment.
        val points = entry.routeSample
        val body = points.mapIndexed { index, point ->
            val time = if (stripSensitiveMetadata) {
                ""
            } else {
                val fraction = if (points.size == 1) 0.0 else index.toDouble() / (points.size - 1)
                val at = entry.startedAtMillis + (entry.durationSeconds * fraction * 1000).toLong()
                "        <time>${isoText(at)}</time>\n"
            }
            "        <trkpt lat=\"${fmtLatLon(point.lat)}\" lon=\"${fmtLatLon(point.lng)}\">\n" +
                time +
                "        </trkpt>\n"
        }.joinToString("")
        return document(name, segments = listOf(body))
    }

    private fun document(name: String, segments: List<String>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<gpx version=\"1.1\" creator=\"Kite Maps\" ")
        append("xmlns=\"http://www.topografix.com/GPX/1/1\" ")
        append("xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" ")
        append("xsi:schemaLocation=\"http://www.topografix.com/GPX/1/1 http://www.topografix.com/GPX/1/1/gpx.xsd\">\n")
        append("  <metadata><name>${escapeXml(name)}</name></metadata>\n")
        append("  <trk>\n")
        append("    <name>${escapeXml(name)}</name>\n")
        for (segment in segments) {
            append("    <trkseg>\n")
            append(segment)
            append("    </trkseg>\n")
        }
        append("  </trk>\n")
        append("</gpx>\n")
    }

    private fun fmtLatLon(value: Double): String = fmt("%.6f", value)

    internal fun isoText(epochMillis: Long): String {
        val days = TripStatisticsCalculator.floorDiv(epochMillis, 86_400_000L)
        val msOfDay = epochMillis - days * 86_400_000L
        val (year, month, day) = TripStatisticsCalculator.civilFromDays(days)
        val hours = msOfDay / 3_600_000L
        val minutes = (msOfDay % 3_600_000L) / 60_000L
        val seconds = (msOfDay % 60_000L) / 1000L
        return fmt(
            "%04d-%02d-%02dT%02d:%02d:%02dZ",
            year.toInt(), month.toInt(), day.toInt(),
            hours.toInt(), minutes.toInt(), seconds.toInt(),
        )
    }

    private fun escapeXml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
}
