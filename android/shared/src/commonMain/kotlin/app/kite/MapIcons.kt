package app.kite

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color as CColor
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import app.kite.core.LocationMarkerStyle
import app.kite.core.LocationMarkerStyles
import app.kite.core.MarkerBackdrop
import app.kite.core.Place
import app.kite.core.PoiCategory
import app.kite.core.WazeAlert
import app.kite.map.Color
import app.kite.map.RectF
import app.kite.map.Style

/** Drawing onto an icon, with Android Canvas's names so the icon code reads as before. */
class IconCanvas internal constructor(private val c: androidx.compose.ui.graphics.Canvas) {
    fun save() = c.save()
    fun restore() = c.restore()
    fun translate(x: Float, y: Float) = c.translate(x, y)
    fun scale(x: Float, y: Float) = c.scale(x, y)
    fun drawRoundRect(r: RectF, rx: Float, ry: Float, p: Paint) = c.drawRoundRect(r.left, r.top, r.right, r.bottom, rx, ry, p)
    fun drawCircle(x: Float, y: Float, radius: Float, p: Paint) = c.drawCircle(Offset(x, y), radius, p)
    fun drawOval(r: RectF, p: Paint) = c.drawOval(r.left, r.top, r.right, r.bottom, p)
    fun drawRect(r: RectF, p: Paint) = c.drawRect(r.left, r.top, r.right, r.bottom, p)
    fun drawLine(x0: Float, y0: Float, x1: Float, y1: Float, p: Paint) = c.drawLine(Offset(x0, y0), Offset(x1, y1), p)
    fun drawPath(path: Path, p: Paint) = c.drawPath(path, p)
}

fun Path.arcTo(r: RectF, start: Float, sweep: Float, forceMoveTo: Boolean) = arcTo(r.rect(), start, sweep, forceMoveTo)

/** The images Kite's map layers draw: category pins, the red picked pin, the puck, route bubbles. */
object MapIcons {
    data class Kind(val name: String, val icon: ImageVector, val color: Int)

    private fun c(hex: Long, a: Float = 1f) = Color.argb((a * 255).toInt(), ((hex shr 16) and 0xFF).toInt(), ((hex shr 8) and 0xFF).toInt(), (hex and 0xFF).toInt())

    /** Keyed by the shared [PoiCategory] vocabulary so Apple and MapLibre cannot drift apart. */
    val kinds = listOf(
        Kind(PoiCategory.COFFEE, Icons.Filled.LocalCafe, c(0xE8710A)),
        Kind(PoiCategory.FOOD, Icons.Filled.Restaurant, c(0xE8453C)),
        Kind(PoiCategory.GAS, Icons.Filled.LocalGasStation, c(0x1A73E8)),
        Kind(PoiCategory.GROCERIES, Icons.Filled.ShoppingCart, c(0x7B2FF7)),
        Kind(PoiCategory.HOTEL, Icons.Filled.Hotel, c(0xE81680)),
        Kind(PoiCategory.PARK, Icons.Filled.Park, c(0x009B72)),
        Kind(PoiCategory.HEALTH, Icons.Filled.MedicalServices, c(0xC5221F)),
        Kind(PoiCategory.PHARMACY, Icons.Filled.LocalPharmacy, c(0x0F9D58)),
        Kind(PoiCategory.TRANSIT, Icons.Filled.Tram, c(0x12B5A5)),
        Kind(PoiCategory.MONEY, Icons.Filled.Payments, c(0x5F6368)),
        Kind(PoiCategory.PARKING, Icons.Filled.LocalParking, c(0x0066FF)),
        Kind(PoiCategory.DEFAULT, Icons.Filled.Place, c(0x0055FF)),
    )

    /** A result pin's style key: actual category, committed chip category, then neutral. */
    fun iconName(p: Place, committedCategory: String? = null): String =
        PoiCategory.resultKey(p, committedCategory)

    /** RGB for the same key on the native Apple marker. */
    fun colorFor(key: String): Long =
        (kinds.firstOrNull { it.name == key }?.color?.toLong() ?: 0x0055FFL) and 0xFFFFFFL

    /** The screen's density (pixels per dp), set by the map when it starts. */
    var density = 2.75f

    /** A bitmap [w] x [h] dp, drawn in dp units, at the screen's density. */
    private fun image(w: Float, h: Float, draw: (IconCanvas) -> Unit): ImageBitmap {
        val d = density
        val b = ImageBitmap((w * d).toInt().coerceAtLeast(1), (h * d).toInt().coerceAtLeast(1))
        val cv = IconCanvas(androidx.compose.ui.graphics.Canvas(b))
        cv.scale(d, d)
        draw(cv)
        return b
    }

    private enum class Fill { FILL, STROKE }

    private fun paint(color: Int, style: Fill = Fill.FILL, width: Float = 0f) = Paint().apply {
        isAntiAlias = true
        this.color = CColor(color); this.style = if (style == Fill.STROKE) PaintingStyle.Stroke else PaintingStyle.Fill
        strokeWidth = width; strokeJoin = StrokeJoin.Round; strokeCap = StrokeCap.Round
    }

    /** A white mode glyph for the centre of a live-vehicle disc. */
    private fun vehicleGlyph(icon: ImageVector): ImageBitmap = image(16f, 16f) { cv ->
        drawIcon(cv, icon, RectF(1f, 1f, 15f, 15f), Color.WHITE)
    }

    /** Draws a Material icon (24-unit art) filling [r]. */
    fun drawIcon(cv: IconCanvas, icon: ImageVector, r: RectF, color: Int) {
        val p = paint(color)
        cv.save()
        cv.translate(r.left, r.top)
        cv.scale(r.width() / icon.viewportWidth, r.height() / icon.viewportHeight)
        fun walk(g: VectorGroup) {
            for (n in g) when (n) {
                is VectorPath -> {
                    val path = PathParser().addPathNodes(n.pathData).toPath()
                    path.fillType = n.pathFillType
                    cv.drawPath(path, p)
                }
                is VectorGroup -> walk(n)
            }
        }
        walk(icon.root)
        cv.restore()
    }

    fun register(style: Style, dark: Boolean, markerStyle: LocationMarkerStyle = AppSettings.locationMarkerStyle, satellite: Boolean = false) {
        for (k in kinds) style.addImage(k.name, dot(k.icon, k.color))
        style.addImage("pin-selected", selectedPin())
        style.addImage("transit-boarding-ring", boardingRing())
        style.addImage("pin-origin", originDot())
        val backdrop = markerBackdrop(dark, satellite)
        style.addImage("puck", puck(dark, markerStyle, backdrop))
        style.addImage("me-dot", userMarker(dark, markerStyle, backdrop))
        style.addImage("me-heading", meHeading())
        style.addImage("me-cone", meCone())
        // Aurora route time bubbles: blue gradient tone for selected, deep navy for alternatives.
        style.addImage("bubble-sel", bubble(c(0x0055FF), c(0x40DAF7)))
        style.addImage("bubble-alt", bubble(c(0x14233F), c(0x40DAF7)))
        style.addImage("road-pill", bubble(c(0x0055FF), c(0x009FF5)))
        style.addImage("cam-speed", speedCamera())
        style.addImage("cam-plate", plateCamera())
        style.addImage("cam-surveillance", badge(c(0x22863A)) { cv, _ -> drawIcon(cv, Icons.Filled.Videocam, RectF(12f, 12f, 34f, 34f), Color.WHITE) })
        style.addImage("traffic-light", trafficLight())
        // Every signal kind keeps a distinct symbol; a crossing is never just the rail line.
        style.addImage("signal-traffic", trafficLight())
        style.addImage("signal-stop", stopSign())
        style.addImage("signal-pedestrian", dot(Icons.Filled.DirectionsWalk, c(0x0F766E)))
        style.addImage("signal-level-crossing", levelCrossing())
        style.addImage("signal-railway-crossing", railwayCrossing())
        style.addImage("signal-railway", railwaySignal())
        // Live camera photos: sky blue for road cameras, violet for Windy's scenic webcams.
        style.addImage("livecam-road", dot(Icons.Filled.Videocam, c(0x0284C7)))
        style.addImage("livecam-web", dot(Icons.Filled.Landscape, c(0x7C3AED)))
        for (k in WazeAlert.Kind.entries) style.addImage("waze-${k.key}", waze(k))
        style.addImage("turn-head", turnHead())
        style.addImage("route-chevron", routeChevron())
        style.addImage("pin-stop", dot(Icons.Filled.RadioButtonChecked, c(0x5F6368)))
        // Numbered stop pins share the name and order used by the Apple native markers.
        val stopDigits = listOf(
            Icons.Filled.LooksOne, Icons.Filled.LooksTwo, Icons.Filled.Looks3, Icons.Filled.Looks4,
            Icons.Filled.Looks5, Icons.Filled.Looks6, Icons.Filled.Filter7, Icons.Filled.Filter8,
        )
        stopDigits.forEachIndexed { i, icon ->
            style.addImage("pin-stop-${i + 1}", dot(icon, c(0x5430EB)))
        }
        // One readable mode glyph per physical stop; a multi-mode station gets its own compact hub.
        style.addImage("transit-stop", dot(Icons.Filled.DirectionsTransit, c(0x0F766E)))
        style.addImage("transit-stop-tram", dot(Icons.Filled.Tram, c(0xC2410C)))
        style.addImage("transit-stop-bus", dot(Icons.Filled.DirectionsBus, c(0x1F6FEB)))
        style.addImage("transit-stop-trolleybus", dot(Icons.Filled.DirectionsBus, c(0x7C3AED)))
        style.addImage("transit-stop-metro", dot(Icons.Filled.Subway, c(0x0F766E)))
        style.addImage("transit-stop-train", dot(Icons.Filled.Train, c(0x475569)))
        style.addImage("transit-stop-coach", dot(Icons.Filled.DirectionsBus, c(0x0369A1)))
        style.addImage("transit-stop-ferry", dot(Icons.Filled.DirectionsBoat, c(0x0369A1)))
        style.addImage("transit-stop-mixed", dot(Icons.Filled.Hub, c(0x0F766E)))
        style.addImage("transit-stop-other", dot(Icons.Filled.DirectionsTransit, c(0x0F766E)))
        // Live-vehicle glyphs are white so the provider colour stays on the underlying disc.
        style.addImage("vehicle-bus", vehicleGlyph(Icons.Filled.DirectionsBus))
        style.addImage("vehicle-tram", vehicleGlyph(Icons.Filled.Tram))
        style.addImage("vehicle-trolleybus", vehicleGlyph(Icons.Filled.Bolt))
        style.addImage("vehicle-metro", vehicleGlyph(Icons.Filled.Subway))
        style.addImage("vehicle-train", vehicleGlyph(Icons.Filled.Train))
        style.addImage("vehicle-coach", vehicleGlyph(Icons.Filled.Luggage))
        style.addImage("vehicle-ferry", vehicleGlyph(Icons.Filled.DirectionsBoat))
        style.addImage("vehicle-other", vehicleGlyph(Icons.Filled.DirectionsTransit))
        style.addImage("mine-home", dot(Icons.Filled.Home, c(0x1A73E8)))
        style.addImage("mine-work", dot(Icons.Filled.Work, c(0x8D6E63)))
        style.addImage("mine-parking", dot(Icons.Filled.LocalParking, c(0x1967D2)))
        style.addImage("mine-saved", dot(Icons.Filled.Bookmark, c(0x0F9D58)))
    }

    /** The head of the turn arrow drawn on the road: big and white with a teal edge, pointing up. */
    fun turnHead() = image(64f, 60f) { cv ->
        val p = Path().apply { moveTo(32f, 7f); lineTo(57f, 46f); lineTo(7f, 46f); close() }
        // A soft shadow drawn by hand (a paint's own shadow comes out wrong on some phones' maps).
        cv.save(); cv.translate(0f, 2f)
        cv.drawPath(p, paint(c(0x000000, 0.18f), Fill.STROKE, 14f))
        cv.restore()
        cv.drawPath(p, paint(c(0x0055FF), Fill.STROKE, 8f))
        cv.drawPath(p, paint(Color.WHITE))
    }

    fun speedCamera() = badge(c(0xEF6C00)) { cv, amber ->
        cv.drawRoundRect(RectF(15f, 12f, 31f, 32f), 3f, 3f, paint(Color.WHITE))
        cv.drawCircle(23f, 20f, 4.6f, paint(amber))
        cv.drawCircle(23f, 20f, 2f, paint(Color.WHITE))
        cv.drawRect(RectF(18f, 26.5f, 28f, 29.5f), paint(amber))
    }

    /** A red octagon with a white STOP bar: a mapped stop sign, never a signal state. */
    private fun stopSign() = image(30f, 30f) { cv ->
        val path = Path()
        val cx = 15f
        val cy = 15f
        val r = 13f
        for (i in 0..7) {
            val angle = (kotlin.math.PI / 8.0) + i * (kotlin.math.PI / 4.0)
            val x = cx + r * kotlin.math.cos(angle).toFloat()
            val y = cy + r * kotlin.math.sin(angle).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        cv.drawPath(path, paint(c(0xB91C1C)))
        cv.drawPath(path, paint(Color.WHITE, Fill.STROKE, 1.8f))
        cv.drawRect(RectF(8.5f, 13.2f, 21.5f, 16.8f), paint(Color.WHITE))
    }

    fun trafficLight() = image(14f, 30f) { cv ->
        cv.drawRoundRect(RectF(0f, 0f, 14f, 30f), 5f, 5f, paint(Color.WHITE))
        cv.drawRoundRect(RectF(1.5f, 1.5f, 12.5f, 28.5f), 4f, 4f, paint(c(0x263238)))
        listOf(0xFF3B30L, 0xFFB300L, 0x34C759L).forEachIndexed { i, col -> cv.drawOval(RectF(3.5f, 3.5f + i * 8, 10.5f, 10.5f + i * 8), paint(c(col))) }
    }

    /** A road level crossing: the familiar red-and-white saltire, not a live barrier or light. */
    fun levelCrossing() = image(22f, 22f) { cv ->
        cv.drawRoundRect(RectF(0f, 0f, 22f, 22f), 6f, 6f, paint(Color.WHITE))
        cv.drawRoundRect(RectF(1.5f, 1.5f, 20.5f, 20.5f), 5f, 5f, paint(c(0xB91C1C)))
        val mark = paint(Color.WHITE, Fill.STROKE, 2.8f)
        cv.drawLine(5f, 5f, 17f, 17f, mark)
        cv.drawLine(17f, 5f, 5f, 17f, mark)
    }

    /**
     * A mapped pedestrian rail crossing shares the same red-and-white crossing saltire as a level
     * crossing. It is a crossing badge, never the walking figure (and only shown on foot/bike).
     */
    fun railwayCrossing() = levelCrossing()

    /** A railway signal: a mast with two neutral lamps, never a claimed red/green aspect. */
    fun railwaySignal() = image(18f, 28f) { cv ->
        cv.drawRoundRect(RectF(7f, 2f, 11f, 26f), 2f, 2f, paint(c(0x334155)))
        cv.drawRoundRect(RectF(2f, 2f, 16f, 18f), 5f, 5f, paint(Color.WHITE))
        cv.drawRoundRect(RectF(3.5f, 3.5f, 14.5f, 16.5f), 4f, 4f, paint(c(0x1E293B)))
        cv.drawCircle(9f, 7f, 2.7f, paint(c(0xE2E8F0)))
        cv.drawCircle(9f, 13f, 2.7f, paint(c(0xE2E8F0)))
    }

    fun plateCamera() = badge(c(0x7B1FA2)) { cv, purple ->
        val w = paint(Color.WHITE)
        cv.drawRoundRect(RectF(12f, 18f, 30f, 27f), 2f, 2f, w)
        cv.drawCircle(31f, 22.5f, 4.2f, w)
        cv.drawCircle(31f, 22.5f, 2f, paint(purple))
        val arm = paint(Color.WHITE, Fill.STROKE, 2.4f).apply { strokeCap = StrokeCap.Butt }
        cv.drawLine(17f, 18f, 17f, 12f, arm)
        cv.drawLine(12f, 12f, 24f, 12f, arm)
    }

    fun wazeIcon(k: WazeAlert.Kind): ImageVector = when (k) {
        WazeAlert.Kind.POLICE -> Icons.Filled.Shield
        WazeAlert.Kind.ACCIDENT -> Icons.Filled.CarCrash
        WazeAlert.Kind.HAZARD -> Icons.Filled.Warning
        WazeAlert.Kind.WEATHER -> Icons.Filled.Cloud
        WazeAlert.Kind.ROADWORKS -> Icons.Filled.Construction
        WazeAlert.Kind.CLOSURE -> Icons.Filled.Block
        WazeAlert.Kind.JAM -> Icons.Filled.Traffic
    }

    fun wazeColor(k: WazeAlert.Kind): Long = when (k) {
        WazeAlert.Kind.POLICE -> 0x1E88E5
        WazeAlert.Kind.ACCIDENT, WazeAlert.Kind.JAM -> 0xD93025
        WazeAlert.Kind.HAZARD -> 0xF29900
        WazeAlert.Kind.WEATHER -> 0x00897B
        WazeAlert.Kind.ROADWORKS -> 0xE8710A
        WazeAlert.Kind.CLOSURE -> 0xB71C1C
    }

    fun waze(k: WazeAlert.Kind) = badge(c(wazeColor(k))) { cv, _ -> drawIcon(cv, wazeIcon(k), RectF(12f, 12f, 34f, 34f), Color.WHITE) }

    /** A 46-unit badge drawn at 34.5 dp: white rim, colored field, then the glyph. */
    private fun badge(color: Int, glyph: (IconCanvas, Int) -> Unit) = image(34.5f, 34.5f) { cv ->
        cv.scale(0.75f, 0.75f)
        cv.drawRoundRect(RectF(2f, 2f, 44f, 44f), 11f, 11f, paint(Color.WHITE))
        cv.drawRoundRect(RectF(4.5f, 4.5f, 41.5f, 41.5f), 9f, 9f, paint(color))
        glyph(cv, color)
    }

    private fun dot(icon: ImageVector, color: Int) = image(28f, 28f) { cv ->
        val r = RectF(1.5f, 1.5f, 26.5f, 26.5f)
        cv.drawOval(r, paint(color))
        cv.drawOval(r, paint(Color.WHITE, Fill.STROKE, 2f))
        drawIcon(cv, icon, RectF(7.5f, 7.5f, 20.5f, 20.5f), Color.WHITE)
    }

    private fun selectedPin() = image(34f, 46f) { cv ->
        val p = Path().apply {
            moveTo(17f, 44f)
            cubicTo(13f, 37f, 6f, 29f, 3.5f, 23f)
            arcTo(RectF(2f, 2f, 32f, 32f), 154.8f, 230.4f, false)
            cubicTo(28f, 29f, 21f, 37f, 17f, 44f)
            close()
        }
        cv.drawPath(p, paint(c(0xFF1680)))
        cv.drawPath(p, paint(c(0xB8005B), Fill.STROKE, 1.5f))
        cv.drawOval(RectF(12f, 12f, 22f, 22f), paint(Color.WHITE))
    }

    /** F2 prominent boarding ring: white halo, accent ring, solid centre (anchor centre). */
    private fun boardingRing() = image(36f, 36f) { cv ->
        cv.drawOval(RectF(1f, 1f, 35f, 35f), paint(Color.WHITE))
        cv.drawOval(RectF(3.5f, 3.5f, 32.5f, 32.5f), paint(c(0xE80070), Fill.STROKE, 5f))
        cv.drawOval(RectF(12f, 12f, 24f, 24f), paint(c(0xE80070)))
    }

    private fun originDot() = image(22f, 22f) { cv ->
        cv.drawOval(RectF(1f, 1f, 21f, 21f), paint(Color.WHITE))
        cv.drawOval(RectF(4f, 4f, 18f, 18f), paint(c(0x0055FF), Fill.STROKE, 4f))
    }

    fun markerBackdrop(dark: Boolean, satellite: Boolean): MarkerBackdrop = when {
        satellite -> MarkerBackdrop.SATELLITE
        dark -> MarkerBackdrop.DARK
        else -> MarkerBackdrop.LIGHT
    }

    /** H3: style-aware navigation puck, strictly centred at (w/2, h/2). */
    fun puck(
        @Suppress("UNUSED_PARAMETER") dark: Boolean,
        style: LocationMarkerStyle = AppSettings.locationMarkerStyle,
        backdrop: MarkerBackdrop = MarkerBackdrop.LIGHT,
    ) = image(76f, 76f) { cv ->
        val spec = LocationMarkerStyles.spec(style, backdrop)
        val cx = 38f
        val cy = 38f
        when (style) {
            LocationMarkerStyle.CLASSIC, LocationMarkerStyle.ARROW_3D -> {
                val outline = Path().apply {
                    moveTo(cx, cy - 28f); lineTo(cx + 22f, cy + 24f)
                    lineTo(cx, cy + 14f); lineTo(cx - 22f, cy + 24f); close()
                }
                val shadow = Path().apply {
                    moveTo(cx, cy - 26f); lineTo(cx + 22f, cy + 26f)
                    lineTo(cx, cy + 16f); lineTo(cx - 22f, cy + 26f); close()
                }
                cv.drawPath(shadow, paint(c(spec.shadow, 0.35f)))
                cv.drawPath(outline, paint(c(spec.rim), Fill.STROKE, 6f))
                if (style == LocationMarkerStyle.CLASSIC) {
                    cv.drawPath(outline, paint(c(spec.fill)))
                } else {
                    cv.drawPath(outline, paint(c(spec.fill)))
                    val shade = Path().apply {
                        moveTo(cx, cy - 28f); lineTo(cx + 22f, cy + 24f)
                        lineTo(cx, cy + 14f); close()
                    }
                    cv.drawPath(shade, paint(c(spec.glyph, 0.28f)))
                }
            }
            LocationMarkerStyle.CAR -> {
                cv.drawCircle(cx, cy, 25f, paint(c(spec.shadow, 0.35f)))
                cv.drawCircle(cx, cy, 23f, paint(c(spec.rim)))
                cv.drawCircle(cx, cy, 18.5f, paint(c(spec.fill)))
                drawIcon(cv, Icons.Filled.DirectionsCar, RectF(cx - 12f, cy - 12f, cx + 12f, cy + 12f), c(spec.glyph))
            }
            LocationMarkerStyle.WALKING_COMPASS -> {
                cv.drawCircle(cx, cy, 26f, paint(c(spec.shadow, 0.35f)))
                cv.drawCircle(cx, cy, 24f, paint(c(spec.rim)))
                cv.drawCircle(cx, cy, 19.5f, paint(c(spec.fill)))
                cv.drawCircle(cx, cy, 15f, paint(c(spec.glyph), Fill.STROKE, 1.8f))
                drawIcon(cv, Icons.Filled.DirectionsWalk, RectF(cx - 11f, cy - 11f, cx + 11f, cy + 11f), c(spec.glyph))
            }
        }
    }

    /** H3: browse user marker in all four styles, centred at (w/2, h/2). */
    fun userMarker(
        @Suppress("UNUSED_PARAMETER") dark: Boolean,
        style: LocationMarkerStyle = AppSettings.locationMarkerStyle,
        backdrop: MarkerBackdrop = MarkerBackdrop.LIGHT,
    ) = image(38f, 38f) { cv ->
        val spec = LocationMarkerStyles.spec(style, backdrop)
        val cx = 19f
        val cy = 19f
        when (style) {
            LocationMarkerStyle.CLASSIC -> {
                cv.drawCircle(cx, cy + 1.2f, 13f, paint(c(spec.shadow, 0.28f)))
                cv.drawCircle(cx, cy, 13f, paint(c(spec.rim)))
                cv.drawCircle(cx, cy, 9f, paint(c(spec.fill)))
            }
            LocationMarkerStyle.ARROW_3D -> {
                val p = Path().apply {
                    moveTo(cx, cy - 13f); lineTo(cx + 10f, cy + 12f)
                    lineTo(cx, cy + 7f); lineTo(cx - 10f, cy + 12f); close()
                }
                cv.drawPath(p, paint(c(spec.rim), Fill.STROKE, 4f))
                cv.drawPath(p, paint(c(spec.fill)))
            }
            LocationMarkerStyle.CAR -> {
                cv.drawCircle(cx, cy, 14f, paint(c(spec.rim)))
                cv.drawCircle(cx, cy, 11f, paint(c(spec.fill)))
                drawIcon(cv, Icons.Filled.DirectionsCar, RectF(cx - 7.5f, cy - 7.5f, cx + 7.5f, cy + 7.5f), c(spec.glyph))
            }
            LocationMarkerStyle.WALKING_COMPASS -> {
                cv.drawCircle(cx, cy, 14f, paint(c(spec.rim)))
                cv.drawCircle(cx, cy, 11f, paint(c(spec.fill)))
                cv.drawCircle(cx, cy, 8f, paint(c(spec.glyph), Fill.STROKE, 1.4f))
                drawIcon(cv, Icons.Filled.DirectionsWalk, RectF(cx - 7f, cy - 7f, cx + 7f, cy + 7f), c(spec.glyph))
            }
        }
    }

    /** Backwards name kept for existing map layers. */
    fun meDot(): ImageBitmap = userMarker(false)

    /** The pointer round your dot, the way you're going (drawn pointing up, the map turns it). */
    fun meHeading() = image(48f, 48f) { cv ->
        val p = Path().apply { moveTo(24f, 2f); lineTo(32f, 14f); quadraticTo(24f, 10f, 16f, 14f); close() }
        cv.drawPath(p, paint(c(0x009FF5)))
    }

    /** A soft Aurora cone showing which way the phone points while browsing. */
    fun meCone() = image(120f, 120f) { cv ->
        val p = Path().apply {
            moveTo(60f, 60f)
            lineTo(80f, 18f)
            quadraticTo(60f, 8f, 40f, 18f)
            close()
        }
        cv.drawPath(p, paint(c(0x009FF5, 0.16f)))
    }

    /** A chevron along the route line, pointing the way you go. */
    fun routeChevron() = image(14f, 16f) { cv ->
        val p = Path().apply { moveTo(4f, 3f); lineTo(10f, 8f); lineTo(4f, 13f) }
        cv.drawPath(p, paint(c(0x0B3B36), Fill.STROKE, 3f))
    }

    /** A pill for the route time bubbles; MapLibre stretches its middle to fit the text. */
    private fun bubble(fill: Int, stroke: Int) = image(30f, 26f) { cv ->
        val r = RectF(1f, 1f, 29f, 25f)
        cv.drawRoundRect(r, 12f, 12f, paint(fill))
        cv.drawRoundRect(r, 12f, 12f, paint(stroke, Fill.STROKE, 1.5f))
    }

    /** Redraw the marker bitmaps for a dark/satellite/style change. */
    fun swapLocationMarker(style: Style, dark: Boolean, markerStyle: LocationMarkerStyle, satellite: Boolean) {
        val backdrop = markerBackdrop(dark, satellite)
        style.addImage("puck", puck(dark, markerStyle, backdrop))
        style.addImage("me-dot", userMarker(dark, markerStyle, backdrop))
    }

    fun swapPuck(style: Style, dark: Boolean) {
        swapLocationMarker(style, dark, AppSettings.locationMarkerStyle, AppSettings.satellite)
    }
}
