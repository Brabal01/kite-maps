package app.kite.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** H3: user-location marker choices shared by both map engines. */
enum class LocationMarkerStyle(val key: String) {
    CLASSIC("classic"),
    ARROW_3D("arrow_3d"),
    CAR("car"),
    WALKING_COMPASS("walking_compass");

    fun label(czech: Boolean): String = when (this) {
        CLASSIC -> if (czech) "Klasická šipka" else "Classic arrow"
        ARROW_3D -> if (czech) "3D šipka" else "3D arrow"
        CAR -> if (czech) "Auto" else "Car"
        WALKING_COMPASS -> if (czech) "Pěší kompas" else "Walking compass"
    }

    companion object {
        fun of(value: String?): LocationMarkerStyle =
            entries.firstOrNull { it.key.equals(value?.trim(), ignoreCase = true) } ?: CLASSIC
    }
}

/** The three map backdrops the marker must stay legible against. */
enum class MarkerBackdrop(val color: Long) {
    LIGHT(0xF5F6F8),
    DARK(0x131B2E),
    SATELLITE(0x2A3B2C),
}

/**
 * One resolved marker palette. The outer rim is the contrast carrier on every backdrop:
 * a dark rim on the light map and a white rim on dark/satellite maps.
 */
data class LocationMarkerSpec(
    val style: LocationMarkerStyle,
    val backdrop: MarkerBackdrop,
    val fill: Long,
    val rim: Long,
    val shadow: Long,
    /** The glyph/body colour that sits on [fill] and meets 4.5:1. */
    val glyph: Long,
    val anchorX: Float = 0.5f,
    val anchorY: Float = 0.5f,
)

object LocationMarkerStyles {
    fun spec(style: LocationMarkerStyle, backdrop: MarkerBackdrop): LocationMarkerSpec {
        val rim = if (backdrop == MarkerBackdrop.LIGHT) 0x0B1526L else 0xFFFFFFL
        val light = backdrop == MarkerBackdrop.LIGHT
        val fill = when (style) {
            LocationMarkerStyle.CLASSIC -> if (light) 0x0B3D91L else 0x8AB4F8L
            LocationMarkerStyle.ARROW_3D -> if (light) 0x5B21B6L else 0xC4B5FDL
            LocationMarkerStyle.CAR -> if (light) 0x92400EL else 0xFFD180L
            LocationMarkerStyle.WALKING_COMPASS -> if (light) 0x065F46L else 0x86EFACL
        }
        return LocationMarkerSpec(
            style = style,
            backdrop = backdrop,
            fill = fill,
            rim = rim,
            shadow = rim,
            // White reads on the deep light-mode fills; the dark navy glyph reads on the bright
            // pastel dark/satellite fills.
            glyph = if (light) 0xFFFFFFL else 0x0B1526L,
            anchorX = 0.5f,
            anchorY = 0.5f,
        )
    }

    /** WCAG relative luminance of a `0xRRGGBB` colour. */
    fun luminance(hex: Long): Double {
        fun channel(v: Int): Double {
            val s = v / 255.0
            return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        val r = ((hex shr 16) and 0xFF).toInt()
        val g = ((hex shr 8) and 0xFF).toInt()
        val b = (hex and 0xFF).toInt()
        return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b)
    }

    /** WCAG contrast ratio between two `0xRRGGBB` colours, always >= 1.0. */
    fun contrastRatio(a: Long, b: Long): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    fun contrastAgainst(style: LocationMarkerStyle, backdrop: MarkerBackdrop): Double {
        val spec = spec(style, backdrop)
        return min(contrastRatio(spec.fill, backdrop.color), contrastRatio(spec.rim, backdrop.color))
    }
}
