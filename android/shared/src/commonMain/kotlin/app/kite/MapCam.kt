package app.kite

import app.kite.core.Geo
import app.kite.core.LatLng
import app.kite.map.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.*

/** Camera helpers: the iPhone app thinks in "meters across the screen"; MapLibre in zoom levels. */
object MapCam {
    /** The zoom at which [meters] fill [widthDp] of screen at latitude [lat]. */
    fun zoomFor(meters: Double, lat: Double, widthDp: Float): Double {
        val z = log2(40_075_016.686 * cos(lat * PI / 180) * widthDp / (512.0 * max(meters, 1.0)))
        return z.coerceIn(1.0, 20.0)
    }

    /** [padding] is left, top, right, bottom in dp. */
    fun animate(m: MapHandle, pos: CameraPosition, padding: IntArray? = null, ms: Int = 500) {
        val p = if (padding != null) CameraPosition.Builder(pos).padding(padding[0].toDouble(), padding[1].toDouble(), padding[2].toDouble(), padding[3].toDouble()).build()
            else CameraPosition.Builder(pos).padding(0.0, 0.0, 0.0, 0.0).build()
        if (ms <= 0) m.moveCamera(CameraUpdateFactory.newCameraPosition(p))
        else m.animateCamera(CameraUpdateFactory.newCameraPosition(p), ms)
    }

    fun fit(m: MapHandle, scope: CoroutineScope, b: LatLngBounds, padding: IntArray, ms: Int = 600,
            widthDp: Float = 400f, heightDp: Float = 800f, valid: () -> Boolean = { true }) {
        // A route crossing the antimeridian: use the short arc instead of the 358° min/max box.
        val span = b.longitudeEast - b.longitudeWest
        if (span > 180.0) {
            val shortSpan = 360.0 - span
            val midLat = (b.latitudeNorth + b.latitudeSouth) / 2
            val w = (widthDp - padding[0] - padding[2]).coerceAtLeast(120f)
            val h = (heightDp - padding[1] - padding[3]).coerceAtLeast(160f)
            val zx = zoomFor(shortSpan * 111_320.0 * kotlin.math.cos(midLat * kotlin.math.PI / 180), midLat, w)
            val zy = zoomFor((b.latitudeNorth - b.latitudeSouth) * 111_320.0, midLat, h)
            val center = LatLng(midLat, Geo.norm(b.longitudeWest - shortSpan / 2))
            if (!valid()) return
            m.animateCamera(CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder().target(center).zoom(max(1.0, min(zx, zy) - 0.35)).tilt(0.0).bearing(0.0).build()), ms)
            return
        }
        scope.launch {
            if (!valid()) return@launch
            // Apple applies the computed rect natively with the real insets exactly once. The old
            // cameraFor -> zoom -> new MKMapCamera conversion could lose the asymmetric fit.
            if (m.isReady && m.fitBounds(b, padding, ms)) return@launch
            val pos = m.cameraFor(b, padding) ?: return@launch
            // A newer swipe, reroute, rotation or user gesture owns the map now.
            if (!valid()) return@launch
            val z = min(pos.zoom, 17.5)
            m.animateCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder(pos).zoom(z).tilt(0.0).bearing(0.0).padding(0.0, 0.0, 0.0, 0.0).build()), ms)
        }
    }
}
