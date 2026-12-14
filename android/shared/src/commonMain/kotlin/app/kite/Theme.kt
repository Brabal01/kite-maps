@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.kite

import kotlinx.coroutines.delay
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.core.*
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Semantic Aurora visual tokens for Nova Maps Aurora on Kite.
 * Light mode anchors to R01/R02/R03/R09/R10; dark mode adapts to the deep-navy palette of R04/R05/R06/R07/R08.
 */
object Aurora {
    // Values come from core ThemeTokens (single source of truth, contrast-tested there).
    // Dark follows the A3 spec palette; the gradient start is tuned #008CFF -> #006ED6 so
    // white text clears WCAG AA (>= 4.5:1) on BOTH endpoints (core Contrast tests pin this).
    val lightCanvas = Color(ThemeTokens.LIGHT_CANVAS)
    val darkCanvas = Color(ThemeTokens.DARK_CANVAS)

    val lightPanel = Color(ThemeTokens.LIGHT_PANEL)
    val darkPanel = Color(ThemeTokens.DARK_PANEL)
    val darkPanelEnd = Color(ThemeTokens.DARK_PANEL_END)

    val lightCard = Color(ThemeTokens.LIGHT_CARD)
    val darkCard = Color(ThemeTokens.DARK_CARD)
    val darkCardElevated = Color(ThemeTokens.DARK_CARD_RAISED)

    val lightTextPrimary = Color(ThemeTokens.LIGHT_TEXT_PRIMARY)
    val darkTextPrimary = Color(ThemeTokens.DARK_TEXT_PRIMARY)

    val lightTextSecondary = Color(ThemeTokens.LIGHT_TEXT_SECONDARY)
    val darkTextSecondary = Color(ThemeTokens.DARK_TEXT_SECONDARY)

    val lightAccent = Color(ThemeTokens.LIGHT_ACCENT)
    val darkAccent = Color(ThemeTokens.DARK_ACCENT)

    val lightViolet = Color(0xFF5430EB)
    val darkViolet = Color(0xFF9D8AF8)

    val lightActionFill = Color(0xFF0648F6)
    val darkActionFill = Color(0xFF0051D9)
    val actionForeground = Color.White

    val mintLight = Color(0xFF007D65)
    val mintDark = Color(0xFF32F5D0)
    val mintBright = Color(0xFF36EE9D)
    val mintOnFill = Color(0xFF071B29)

    val pinPink = Color(0xFFFF1680)
    val favoritePinkLight = Color(0xFFE80070)
    val favoritePinkDark = Color(0xFFFF68B2)

    val cyanEdge = Color(0xFF40DAF7)
    // Primary gradient reserved for main CTAs and the maneuver hierarchy only.
    val ctaStart = Color(ThemeTokens.GRADIENT_START)
    val ctaMid = Color(0xFF1054D6)
    val ctaEnd = Color(ThemeTokens.GRADIENT_END)

    val routeBlueLight = Color(0xFF0055FF)
    val routeBlueDark = Color(0xFF00A8FF)

    val guidanceGradient = Brush.horizontalGradient(listOf(ctaStart, ctaEnd))
    val ctaGradient = Brush.horizontalGradient(listOf(ctaStart, ctaEnd))
    val mintGradient = Brush.horizontalGradient(listOf(mintBright, mintDark, cyanEdge))
    val searchDarkGradient = Brush.horizontalGradient(listOf(Color(0xF20C192E), Color(0xF3152645)))
    val transitDarkGradient = Brush.horizontalGradient(listOf(Color(0xFF0B5D6B), Color(0xFF0D7D82), Color(0xFF11A89D)))

    fun canvas(dark: Boolean) = if (dark) darkCanvas else lightCanvas
    fun panel(dark: Boolean) = if (dark) darkPanel else lightPanel
    fun card(dark: Boolean) = if (dark) darkCard else lightCard
    fun cardElevated(dark: Boolean) = if (dark) darkCardElevated else Color.White
    fun textPrimary(dark: Boolean) = if (dark) darkTextPrimary else lightTextPrimary
    fun textSecondary(dark: Boolean) = if (dark) darkTextSecondary else lightTextSecondary
    fun accent(dark: Boolean) = if (dark) darkAccent else lightAccent
    fun violet(dark: Boolean) = if (dark) darkViolet else lightViolet
    fun mint(dark: Boolean) = if (dark) mintDark else mintLight
    fun favoritePink(dark: Boolean) = if (dark) favoritePinkDark else favoritePinkLight
    fun border(dark: Boolean) = if (dark) cyanEdge.copy(alpha = 0.26f) else Color(0xFFE2E5F3)
    fun activeBorder(dark: Boolean) = if (dark) cyanEdge.copy(alpha = 0.62f) else lightAccent.copy(alpha = 0.55f)

    fun panelBrush(dark: Boolean): Brush = if (dark) {
        Brush.verticalGradient(listOf(Color(0xFC192C4D), Color(0xFC152643), Color(0xFD101D37)))
    } else {
        Brush.verticalGradient(listOf(Color(0xFAFFFFFF), Color(0xFAFCFBFF)))
    }

    fun glassFill(dark: Boolean, opaque: Boolean = false): Color =
        if (opaque) panel(dark) else if (dark) Color(0xF410203B) else Color(0xF2FFFFFF)

    /** Semantic state colors (always paired with text/shape elsewhere — never color alone). */
    fun success(dark: Boolean): Color = Color(if (dark) ThemeTokens.SUCCESS_DARK else ThemeTokens.SUCCESS_LIGHT)
    fun danger(dark: Boolean): Color = Color(if (dark) ThemeTokens.DANGER_DARK else ThemeTokens.DANGER_LIGHT)
    fun warning(dark: Boolean): Color = Color(if (dark) ThemeTokens.WARNING_DARK else ThemeTokens.WARNING_TEXT_LIGHT)
}

/**
 * Compatibility palette object backed by Aurora semantic tokens so every existing Kite screen
 * automatically inherits Aurora colors without breaking shared references.
 */
object Vela {
    val teal = Aurora.mintLight
    val tealLight = Aurora.mintDark
    val routeBlue = Aurora.routeBlueLight
    val open = Color(ThemeTokens.SUCCESS_LIGHT)
    val openDark = Color(ThemeTokens.SUCCESS_DARK)
    val closed = Color(ThemeTokens.DANGER_LIGHT)
    val closedDark = Color(ThemeTokens.DANGER_DARK)
    val star = Color(0xFFF9AB00)
    val camera = Color(0xFFFF8A00)
    val police = Color(0xFF0055FF)

    fun accent(dark: Boolean) = if (dark) Aurora.mintBright else Aurora.lightAccent
    fun onAccent(dark: Boolean) = if (dark) Aurora.mintOnFill else Color.White
    fun accentText(dark: Boolean) = Aurora.accent(dark)
    fun sheet(dark: Boolean) = Aurora.panel(dark)
    fun surface(dark: Boolean) = Aurora.cardElevated(dark)
    fun ground(dark: Boolean) = Aurora.canvas(dark)
    fun chip(dark: Boolean) = Aurora.card(dark)
    /** A soft amber for "worth knowing" chips, like a longer route or a road charge. */
    fun warnFill(dark: Boolean) = if (dark) Color(0xFF3A2A10) else Color(0xFFFDEFD9)
    fun warnText(dark: Boolean) = if (dark) Color(0xFFFBBF24) else Color(0xFF9A4A08)
    fun tonal(dark: Boolean) = if (dark) Color(0xFF1D3457) else Color(0xFFE9EEFF)
    fun onTonal(dark: Boolean) = if (dark) Aurora.darkTextPrimary else Aurora.lightAccent
    fun muted(dark: Boolean) = Aurora.textSecondary(dark)
    fun primary(dark: Boolean) = Aurora.textPrimary(dark)
}

/** Shared Settings geometry; one card/row rhythm across every subpage and Layers. */
object AuroraSettings {
    val groupShape = RoundedCornerShape(22.dp)
    val rowShape = RoundedCornerShape(16.dp)
    val groupGap = 8.dp
}

/** 4/8pt spacing grid (A1). Values mirror core `ThemeTokens.Space` exactly. */
object KSpace {
    val xxs = ThemeTokens.Space.XXS.dp
    val xs = ThemeTokens.Space.XS.dp
    val sm = ThemeTokens.Space.SM.dp
    val md = ThemeTokens.Space.MD.dp
    val lg = ThemeTokens.Space.LG.dp
    val xl = ThemeTokens.Space.XL.dp
}

/** Corner-radius scale (A1). Values mirror core `ThemeTokens.Radius`. */
object KRadius {
    val tile = RoundedCornerShape(ThemeTokens.Radius.TILE.dp)
    val chip = RoundedCornerShape(ThemeTokens.Radius.CHIP.dp)
    val card = RoundedCornerShape(ThemeTokens.Radius.CARD.dp)
    val panel = RoundedCornerShape(ThemeTokens.Radius.PANEL.dp)
    val sheet = RoundedCornerShape(ThemeTokens.Radius.SHEET.dp)
}

/** Surface elevation shadow scale (A1): cards < floating panels < sheets. */
object KElevation {
    val card = 8.dp
    val panel = 14.dp
    val raised = 18.dp
}

/** Reduce Transparency accessibility state: frosted surfaces go opaque when true. */
val LocalReduceTransparency = staticCompositionLocalOf { false }

/** Whether the screen is in dark colors right now. */
val LocalDark = staticCompositionLocalOf { true }

/** System font family (San Francisco on iOS, Roboto on Android) per Aurora spec. */
val Rounded: FontFamily
    @Composable get() = FontFamily.Default

/** Text sizes matching iOS Dynamic Type roles while keeping driving legibility. */
object KType {
    val largeTitle = 32.sp
    val title = 28.sp
    val title2 = 22.sp
    val title3 = 20.sp
    val headline = 18.sp
    val body = 17.sp
    val callout = 16.sp
    val subheadline = 15.sp
    val footnote = 14.sp
    val caption = 13.sp
    val caption2 = 12.sp

    // Line-height rhythm paired with the sizes above (A1 baseline alignment).
    val largeTitleLine = 40.sp
    val titleLine = 34.sp
    val title2Line = 27.sp
    val title3Line = 25.sp
    val headlineLine = 22.sp
    val bodyLine = 22.sp
    val calloutLine = 20.sp
    val subheadlineLine = 19.sp
    val footnoteLine = 18.sp
    val captionLine = 16.sp
    val caption2Line = 15.sp
}

/** Sun-up state for the Sunrise/Sunset appearance, or null when location/time is unavailable. */
private fun computeSolarDaytime(): Boolean? {
    val fix = LocationService.last ?: return null
    val utc = kotlin.time.Clock.System.now().toLocalDateTime(TimeZone.UTC)
    return SolarTimes.isDaytime(fix.lat, fix.lng, (utc.hour * 60 + utc.minute).toDouble(), utc.dayOfYear)
}

/** The dark Material scheme, shared by KiteTheme and the high-contrast daytime navigation stack. */
fun auroraDarkColorScheme(): ColorScheme = darkColorScheme(
    primary = Aurora.darkAccent, onPrimary = Aurora.mintOnFill, background = Aurora.darkCanvas,
    surface = Aurora.darkPanel, onSurface = Aurora.darkTextPrimary, onBackground = Aurora.darkTextPrimary,
    surfaceVariant = Aurora.darkCard, onSurfaceVariant = Aurora.darkTextSecondary,
    secondaryContainer = Vela.tonal(true), onSecondaryContainer = Vela.onTonal(true),
    outline = Aurora.border(true), outlineVariant = Aurora.border(true),
    secondary = Aurora.mintDark, onSecondary = Aurora.mintOnFill,
    surfaceContainer = Aurora.darkCard, surfaceContainerHigh = Aurora.darkCardElevated,
    surfaceContainerLow = Aurora.darkPanel, error = Color(0xFFFF8892),
)

@Composable
fun KiteTheme(content: @Composable () -> Unit) {
    val systemDark = isSystemInDarkTheme()
    val themeMode = AppSettings.theme
    // Sunrise/Sunset: recompute on a slow tick so the switch lands without a relaunch;
    // any unavailable location/time falls back to the system appearance (AppearancePolicy).
    var solarDaytime by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(themeMode, LocationService.last != null) {
        if (themeMode == ThemeMode.SUNRISE_SUNSET) {
            while (true) {
                solarDaytime = computeSolarDaytime()
                delay(5 * 60 * 1000L)
            }
        } else {
            solarDaytime = null
        }
    }
    val dark = AppearancePolicy.isDark(
        AppearancePolicy.modeNamed(themeMode.name), systemDark, solarDaytime,
    )
    val scheme = if (dark) auroraDarkColorScheme() else lightColorScheme(
        primary = Aurora.lightAccent, onPrimary = Color.White, background = Aurora.lightCanvas,
        surface = Aurora.lightPanel, onSurface = Aurora.lightTextPrimary, onBackground = Aurora.lightTextPrimary,
        surfaceVariant = Aurora.lightCard, onSurfaceVariant = Aurora.lightTextSecondary,
        secondaryContainer = Vela.tonal(false), onSecondaryContainer = Vela.onTonal(false),
        outline = Aurora.border(false), outlineVariant = Aurora.border(false),
        secondary = Aurora.mintLight, onSecondary = Color.White,
        surfaceContainer = Aurora.lightCard, surfaceContainerHigh = Color.White,
        surfaceContainerLow = Aurora.lightPanel,
    )
    val base = Typography()
    val sys = FontFamily.Default
    val type = Typography(
        displayLarge = base.displayLarge.copy(fontFamily = sys),
        headlineLarge = base.headlineLarge.copy(fontFamily = sys),
        headlineMedium = base.headlineMedium.copy(fontFamily = sys),
        titleLarge = base.titleLarge.copy(fontFamily = sys, fontSize = KType.title3, fontWeight = FontWeight.Bold),
        titleMedium = base.titleMedium.copy(fontFamily = sys, fontSize = KType.headline, fontWeight = FontWeight.SemiBold),
        titleSmall = base.titleSmall.copy(fontFamily = sys),
        bodyLarge = base.bodyLarge.copy(fontFamily = sys, fontSize = KType.body),
        bodyMedium = base.bodyMedium.copy(fontFamily = sys, fontSize = KType.subheadline),
        bodySmall = base.bodySmall.copy(fontFamily = sys, fontSize = KType.footnote),
        labelLarge = base.labelLarge.copy(fontFamily = sys, fontSize = KType.callout, fontWeight = FontWeight.SemiBold),
        labelMedium = base.labelMedium.copy(fontFamily = sys),
        labelSmall = base.labelSmall.copy(fontFamily = sys),
    )
    CompositionLocalProvider(
        LocalDark provides dark,
        LocalReduceTransparency provides reduceTransparencyEnabled(),
    ) {
        MaterialTheme(colorScheme = scheme, typography = type) {
            CompositionLocalProvider(LocalTextStyle provides TextStyle(fontFamily = sys, fontSize = KType.body, color = Aurora.textPrimary(dark))) {
                content()
            }
        }
    }
}

/** Primary and secondary text colors for the current look. */
val primaryText: Color @Composable get() = Aurora.textPrimary(LocalDark.current)
val secondaryText: Color @Composable get() = Aurora.textSecondary(LocalDark.current)

/** Folded kite with four contrasting facets. */
@Composable
fun KiteEmblem(size: Dp = 26.dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size).clearAndSetSemantics {}) {
        val w = this.size.width
        val h = this.size.height
        fun facet(a: Offset, b: Offset, c: Offset, color: Color) {
            drawPath(Path().apply {
                moveTo(a.x, a.y)
                lineTo(b.x, b.y)
                lineTo(c.x, c.y)
                close()
            }, color)
        }
        val north = Offset(w * 0.79f, 0f)
        val west = Offset(w * 0.04f, h * 0.34f)
        val east = Offset(w * 0.98f, h * 0.60f)
        val south = Offset(w * 0.27f, h)
        val hub = Offset(w * 0.54f, h * 0.47f)
        facet(north, west, hub, Color(0xFF52E7FF))
        facet(north, hub, east, Color(0xFF19A3FF))
        facet(west, hub, south, Color(0xFF1660F6))
        facet(hub, east, south, Color(0xFF805CFF))
    }
}

@Composable
fun KiteBrandHeader(
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    val dark = LocalDark.current
    val fontSize = if (compact) 19.sp else 23.sp
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        KiteEmblem(size = if (compact) 22.dp else 26.dp)
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Kite", fontSize = fontSize, fontWeight = FontWeight.Bold, color = Aurora.textPrimary(dark), maxLines = 1)
            Text(
                "Maps",
                fontSize = fontSize,
                fontWeight = FontWeight.Normal,
                color = if (dark) Color(0xFFA6C4FC) else Aurora.textSecondary(false),
                maxLines = 1,
            )
        }
        trailing?.invoke()
    }
}

/** Static 3-layer Aurora top veil (soft rose/violet + turquoise atmospheric glow) without intercepting touches. */
@Composable
fun AuroraTopVeil(height: Dp = 164.dp, modifier: Modifier = Modifier) {
    val dark = LocalDark.current
    Canvas(modifier.fillMaxWidth().height(height).clearAndSetSemantics {}) {
        val w = size.width
        val h = size.height
        if (dark) {
            drawRect(
                Brush.verticalGradient(
                    0f to Color(0xF20A1327),
                    0.58f to Color(0xBA0A1327),
                    1f to Color.Transparent,
                )
            )
            drawRect(
                Brush.radialGradient(
                    colors = listOf(Color(0x61702EF2), Color.Transparent),
                    center = Offset(w * 0.68f, 0f),
                    radius = max(w * 0.52f, h * 0.95f),
                )
            )
            drawRect(
                Brush.radialGradient(
                    colors = listOf(Color(0x5200C7F0), Color.Transparent),
                    center = Offset(w * 0.96f, h * 0.32f),
                    radius = max(w * 0.40f, h * 0.78f),
                )
            )
        } else {
            drawRect(
                Brush.verticalGradient(
                    0f to Color(0xF5F8F7FC),
                    0.56f to Color(0xB8F8F7FC),
                    1f to Color.Transparent,
                )
            )
            drawRect(
                Brush.radialGradient(
                    colors = listOf(Color(0x61F5B8E6), Color.Transparent),
                    center = Offset(w * 0.66f, 0f),
                    radius = max(w * 0.54f, h * 0.95f),
                )
            )
            drawRect(
                Brush.radialGradient(
                    colors = listOf(Color(0x5A8CE0FF), Color.Transparent),
                    center = Offset(w * 0.96f, h * 0.34f),
                    radius = max(w * 0.42f, h * 0.78f),
                )
            )
        }
    }
}

/**
 * Coordinated press feedback (A5): subtle scale-down with a light haptic on press, snapping
 * instantly under Reduce Motion. Animations are interruptible: releasing mid-spring simply
 * animates back from the current value (animateFloatAsState owns the interpolation).
 */
@Composable
private fun pressScale(interaction: MutableInteractionSource): Float {
    val pressed by interaction.collectIsPressedAsState()
    val reduce = reduceMotionEnabled()
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(pressed) {
        if (pressed) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    return animateFloatAsState(
        if (pressed && !reduce) 0.97f else 1f,
        if (reduce) snap() else spring(dampingRatio = 0.8f, stiffness = 600f),
        label = "press",
    ).value
}

/** High-contrast primary action. */
@Composable
fun AuroraPrimaryButton(
    title: String,
    icon: ImageVector? = null,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    height: Dp = 54.dp,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val scale = pressScale(interaction)
    Row(
        modifier
            .heightIn(min = height)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .shadow(8.dp, CircleShape, ambientColor = Aurora.ctaMid.copy(alpha = 0.35f), spotColor = Aurora.ctaEnd.copy(alpha = 0.35f))
            .clip(CircleShape)
            .background(Aurora.ctaGradient)
            .clickable(interactionSource = interaction, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Icon(icon, null, tint = Color.White, modifier = Modifier.size(22.dp))
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(subtitle, color = Color.White.copy(alpha = 0.88f), fontWeight = FontWeight.Medium, fontSize = 13.sp, maxLines = 1)
            }
        }
    }
}

/** High-contrast mint/cyan CTA used on dark Place Detail & Transit accents (R06/R04). */
@Composable
fun AuroraMintButton(
    title: String,
    icon: ImageVector? = null,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    height: Dp = 54.dp,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val scale = pressScale(interaction)
    Row(
        modifier
            .heightIn(min = height)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .shadow(8.dp, CircleShape, ambientColor = Aurora.mintDark.copy(alpha = 0.3f), spotColor = Aurora.cyanEdge.copy(alpha = 0.3f))
            .clip(CircleShape)
            .background(Aurora.mintGradient)
            .clickable(interactionSource = interaction, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Icon(icon, null, tint = Aurora.mintOnFill, modifier = Modifier.size(22.dp))
        // Icon + label are centred as one group (matching AuroraPrimaryButton): the label
        // column centres under its own width instead of hugging the icon.
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, color = Aurora.mintOnFill, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(subtitle, color = Aurora.mintOnFill.copy(alpha = 0.82f), fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1)
            }
        }
    }
}

object Fmt {
    /** The phone's 12/24-hour setting, read again each time Kite comes back, so open screens redraw with it. */
    var h24 by mutableStateOf(LocalFormat.is24Hour)

    private val country: String get() = systemCountry()
    private val autoImperial: Boolean get() = country in setOf("US", "GB", "LR", "MM", "UK")

    /** G19: hysteresis-stable imperial flag (override wins over raw country detection). */
    val imperialEffective: Boolean get() = AppSettings.travelImperialOverride ?: autoImperial

    val metric: Boolean
        get() = when (AppSettings.travelMode) {
            TravelModeSetting.MANUAL_METRIC -> true
            TravelModeSetting.MANUAL_IMPERIAL -> false
            TravelModeSetting.AUTO -> !imperialEffective
            TravelModeSetting.OFF -> when (AppSettings.units) {
                UnitsMode.METRIC -> true
                UnitsMode.IMPERIAL, UnitsMode.YARDS -> false
                UnitsMode.AUTO -> !autoImperial
            }
        }

    /** G19: effective 24-hour clock (travel mode wins; OFF keeps the device setting). */
    val hour24: Boolean
        get() = when (AppSettings.travelMode) {
            TravelModeSetting.MANUAL_METRIC -> true
            TravelModeSetting.MANUAL_IMPERIAL -> false
            TravelModeSetting.AUTO -> !imperialEffective
            TravelModeSetting.OFF -> h24
        }

    /** The UK word for the big roads: "motorways" in Britain and Ireland whatever the units, else "highways". */
    val motorways: String get() = if (yards || country in setOf("GB", "UK", "IE")) "motorways" else "highways"

    val yards: Boolean
        get() = when (AppSettings.units) {
            UnitsMode.YARDS -> true
            UnitsMode.AUTO -> country == "GB" || country == "UK"
            else -> false
        }

    private fun r(x: Double) = x.roundToInt()

    fun distance(m: Double): String {
        if (metric) {
            if (m < 950) return "${r(m / 10) * 10} m"
            return if (m < 9_950) fmt("%.1f km", m / 1000) else "${r(m / 1000)} km"
        }
        if (yards) {
            val yd = m * 1.09361
            if (yd < 500) return "${max(r(yd / 10) * 10, 10)} yd"
        } else {
            val ft = m * 3.28084
            if (ft < 1000) return "${max(r(ft / 50) * 50, 50)} ft"
        }
        val mi = m / 1609.344
        return if (mi < 9.95) fmt("%.1f mi", mi) else "${r(mi)} mi"
    }

    /** Words for the voice: "400 feet", "1.2 miles". */
    fun spokenDistance(m: Double): String {
        if (metric) {
            if (m < 950) return "${r(m / 50) * 50} meters"
            val km = m / 1000
            return if (km < 1.05) "1 kilometer" else fmt("%.1f kilometers", km)
        }
        if (yards) {
            val yd = m * 1.09361
            if (yd < 650) return "${max(r(yd / 50) * 50, 50)} yards"
        } else {
            val ft = m * 3.28084
            if (ft < 1000) return "${max(r(ft / 100) * 100, 100)} feet"
        }
        val mi = m / 1609.344
        if (mi < 0.375) return if (yards) "a quarter of a mile" else "a quarter mile"
        if (mi < 0.55) return "half a mile"
        if (mi < 0.68) return "0.6 miles"
        if (mi < 0.9) return "three quarters of a mile"
        return if (mi < 1.05) "1 mile" else fmt("%.1f miles", mi)
    }

    /** A limit for the voice: "30 miles per hour" (to the posted 5), "50 kilometers per hour". */
    fun spokenSpeed(kmh: Double): String =
        if (metric) "${max(5, r(kmh / 5) * 5)} kilometers per hour" else "${postedMph(kmh)} miles per hour"

    fun postedMph(kmh: Double): Int = max(5, r(kmh / 1.609344 / 5) * 5)

    fun speed(kmh: Double): Int = r(if (metric) kmh else kmh / 1.609344)

    val speedUnit: String get() = if (metric) "km/h" else "mph"

    fun duration(s: Double): String {
        val mins = max(1, r(s / 60))
        if (mins < 60) return "$mins min"
        val h = mins / 60; val m = mins % 60
        return if (m == 0) "$h h" else "$h h $m min"
    }

    fun shortDuration(s: Double): String {
        val mins = max(1, r(s / 60))
        if (mins < 60) return "$mins min"
        val h = mins / 60; val m = mins % 60
        return if (m == 0) "${h}h" else "${h}h ${m}m"
    }

    fun walkMinutes(meters: Double): String = "${maxOf(1, (meters / 70).roundToInt())} min"

    fun arrival(s: Double): String = arrivalDay(s).let { d -> if (d.isEmpty()) arrivalTime(s) else "$d ${arrivalTime(s)}" }

    fun arrivalTime(s: Double): String = time(nowMillis() + (s * 1000).toLong())

    fun arrivalDay(s: Double): String {
        val tz = kotlinx.datetime.TimeZone.currentSystemDefault()
        fun day(ms: Long) = kotlin.time.Instant.fromEpochMilliseconds(ms).toLocalDateTime(tz).date
        val now = nowMillis()
        val today = day(now)
        val then = day(now + (s * 1000).toLong())
        val days = (then.toEpochDays() - today.toEpochDays()).toLong()
        return when {
            days <= 0L -> ""
            days == 1L -> "tomorrow"
            else -> then.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() }
        }
    }

    fun time(epochMillis: Long): String = LocalFormat.time(epochMillis)

    fun clock(text: String): String {
        if (!hour24) {
            return Regex("""(?<![\d:.])(\d{1,2}):(\d{2})(?![\d:])(?![\s\u202F\u00A0]?(?:[AaPp]\.?[Mm]))""").replace(text) { m ->
                val h = m.groupValues[1].toInt()
                val min = m.groupValues[2]
                if (h > 23 || min.toInt() > 59) return@replace m.value
                val h12 = if (h % 12 == 0) 12 else h % 12
                (if (min == "00") "$h12" else "$h12:$min") + if (h < 12) " am" else " pm"
            }
        }
        return Regex("""\b(\d{1,2})(?::(\d{2}))?[\s\u202F\u00A0]?([AaPp])(?:\.[Mm]\.|[Mm])(?![A-Za-z])""").replace(text) { m ->
            val h = m.groupValues[1].toInt()
            if (h !in 1..12) return@replace m.value
            val pm = m.groupValues[3].lowercase() == "p"
            val h24 = (h % 12) + if (pm) 12 else 0
            fmt("%02d:%s", h24, m.groupValues[2].ifEmpty { "00" })
        }
    }

    fun count(n: Int): String = LocalFormat.count(n)
}

@Composable
fun statusColor(p: Place): Color {
    val dark = LocalDark.current
    if (p.permanentlyClosed) return if (dark) Vela.closedDark else Vela.closed
    return when (p.openNow) {
        true -> if (dark) Vela.openDark else Vela.open
        false -> if (dark) Vela.closedDark else Vela.closed
        null -> secondaryText
    }
}

/** "Open" in green, then "· Closes 9:30 PM" in gray. */
@Composable
fun StatusText(place: Place, fontSize: androidx.compose.ui.unit.TextUnit = KType.subheadline) {
    val c = statusColor(place)
    val gray = secondaryText
    if (place.permanentlyClosed) {
        Text("Permanently closed", color = c, fontSize = fontSize, fontWeight = FontWeight.Medium)
    } else place.statusText?.let { s ->
        val parts = Fmt.clock(s).split(" · ")
        Text(buildAnnotatedString {
            withStyle(SpanStyle(color = c, fontWeight = FontWeight.SemiBold)) { append(parts[0]) }
            if (parts.size > 1) withStyle(SpanStyle(color = gray)) { append(" · " + parts.drop(1).joinToString(" · ")) }
        }, fontSize = fontSize)
    }
}

@Composable
fun Stars(rating: Double, size: Dp = 14.dp) {
    Row(horizontalArrangement = Arrangement.spacedBy(1.dp)) {
        for (i in 0 until 5) {
            val fill = rating - i
            Icon(
                when { fill >= 0.75 -> Icons.Filled.Star; fill >= 0.25 -> Icons.AutoMirrored.Filled.StarHalf; else -> Icons.Outlined.StarOutline },
                null, tint = Vela.star, modifier = Modifier.size(size),
            )
        }
    }
}

/** "4.7 ★★★★★ (1,341) · 0.2 mi · Sushi restaurant · $10–20" */
@Composable
fun PlaceMetaLine(place: Place, showStars: Boolean = true, here: LatLng? = null) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        place.rating?.let { r ->
            Text(fmt("%.1f", r), color = primaryText, fontSize = KType.subheadline, fontWeight = FontWeight.SemiBold)
            if (showStars) Stars(r) else Icon(Icons.Filled.Star, null, tint = Vela.star, modifier = Modifier.size(13.dp))
            place.reviewCount?.let { Text("(${Fmt.count(it)})", color = secondaryText, fontSize = KType.subheadline) }
        }
        val meters = here?.distanceTo(place.location) ?: place.distanceMeters
        val rest = listOfNotNull(meters?.let { Fmt.distance(it) }, place.category, place.priceText)
        if (rest.isNotEmpty()) {
            Text((if (place.rating != null) "· " else "") + rest.joinToString(" · "), color = secondaryText,
                fontSize = KType.subheadline, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Arrow for a maneuver. */
fun maneuverIcon(t: ManeuverType): ImageVector = when (t) {
    ManeuverType.DEPART, ManeuverType.STRAIGHT, ManeuverType.UNKNOWN -> Icons.Filled.ArrowUpward
    ManeuverType.ARRIVE -> Icons.Filled.Place
    ManeuverType.TURN_LEFT -> Icons.Filled.TurnLeft
    ManeuverType.TURN_RIGHT -> Icons.Filled.TurnRight
    ManeuverType.SLIGHT_LEFT, ManeuverType.KEEP_LEFT, ManeuverType.RAMP_LEFT, ManeuverType.FORK_LEFT -> Icons.Filled.TurnSlightLeft
    ManeuverType.SLIGHT_RIGHT, ManeuverType.KEEP_RIGHT, ManeuverType.RAMP_RIGHT, ManeuverType.FORK_RIGHT -> Icons.Filled.TurnSlightRight
    ManeuverType.SHARP_LEFT -> Icons.Filled.TurnSharpLeft
    ManeuverType.SHARP_RIGHT -> Icons.Filled.TurnSharpRight
    ManeuverType.UTURN -> Icons.Filled.UTurnLeft
    ManeuverType.MERGE -> Icons.Filled.Merge
    ManeuverType.ROUNDABOUT -> Icons.Filled.RoundaboutLeft
}

/** Frosted Aurora floating surface with crisp light/dark rim. */
@Composable
fun Modifier.glass(shape: Shape): Modifier {
    val dark = LocalDark.current
    val reduceTransparency = LocalReduceTransparency.current
    return this
        .clip(shape)
        .background(Aurora.glassFill(dark, opaque = reduceTransparency))
        .border(1.dp, Aurora.border(dark), shape)
}

/** Rounded inner Aurora card surface (16-20 pt radius). */
@Composable
fun Modifier.auroraCard(shape: Shape = RoundedCornerShape(18.dp), selected: Boolean = false): Modifier {
    val dark = LocalDark.current
    return this
        .clip(shape)
        .background(when {
            selected -> if (dark) Color(0xFF163959) else Color(0xFFE6F1FF)
            dark -> Aurora.darkCard
            else -> Color.White
        })
        .border(if (selected) 1.5.dp else 1.dp, if (selected) Aurora.activeBorder(dark) else Aurora.border(dark), shape)
}

/** Translucent Aurora sheet panel with subtle vertical navy gradient in dark mode. */
@Composable
fun Modifier.auroraPanel(shape: Shape = RoundedCornerShape(28.dp)): Modifier {
    val dark = LocalDark.current
    // Reduce Transparency: a fully opaque panel instead of the translucent gradient.
    val reduceTransparency = LocalReduceTransparency.current
    val fill = if (reduceTransparency) Modifier.background(Aurora.panel(dark))
    else Modifier.background(Aurora.panelBrush(dark))
    return this
        .clip(shape)
        .then(fill)
        .border(1.dp, Aurora.border(dark), shape)
}

@Composable
fun SheetDoneButton(title: String = "Done", onClick: () -> Unit) {
    val dark = LocalDark.current
    Box(Modifier.heightIn(min = 44.dp).clip(CircleShape).background(Aurora.cardElevated(dark))
        .border(1.dp, Aurora.border(dark), CircleShape).clickable(onClick = onClick)
        .padding(horizontal = 16.dp, vertical = 7.dp), contentAlignment = Alignment.Center) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Aurora.accent(dark))
    }
}

@Composable
fun KiteSwitch(checked: Boolean, enabled: Boolean = true) {
    val dark = LocalDark.current
    Switch(checked = checked, onCheckedChange = null, enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedTrackColor = Aurora.mint(dark), checkedThumbColor = Color.White,
            uncheckedTrackColor = if (dark) Color(0xFF465A77) else Color(0xFF889AB0),
            uncheckedThumbColor = Color.White, uncheckedBorderColor = Color.Transparent,
        ))
}

/** Round buttons floating on the map (layers, location, compass) — >=48dp hit target. */
@Composable
fun MapFab(icon: ImageVector, tint: Color? = null, size: Dp = 48.dp, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val dark = LocalDark.current
    Box(
        modifier
            .size(size)
            .shadow(if (dark) 8.dp else 6.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.25f))
            .glass(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = tint ?: primaryText, modifier = Modifier.size(size * 0.46f))
    }
}

/** Pill buttons in sheets: Aurora gradient for filled primary, tonal Aurora pill for secondary. */
@Composable
fun PillButton(title: String, icon: ImageVector, filled: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val dark = LocalDark.current
    val interaction = remember { MutableInteractionSource() }
    val scale = pressScale(interaction)
    val base = modifier.heightIn(min = 46.dp).graphicsLayer { scaleX = scale; scaleY = scale }.clip(RoundedCornerShape(18.dp))
    Row(
        if (filled) base.background(Aurora.ctaGradient).clickable(interactionSource = interaction, onClick = onClick).padding(horizontal = 18.dp)
        else base.background(Vela.tonal(dark)).border(1.dp, Aurora.border(dark), RoundedCornerShape(18.dp)).clickable(interactionSource = interaction, onClick = onClick).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        val c = if (filled) Color.White else Vela.onTonal(dark)
        Icon(icon, null, tint = c, modifier = Modifier.size(19.dp))
        Text(title, color = c, fontWeight = FontWeight.Bold, fontSize = KType.callout, maxLines = 1)
    }
}

@Composable
fun CircleIconButton(icon: ImageVector, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val dark = LocalDark.current
    Box(
        modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(Aurora.card(dark))
            .border(1.dp, Aurora.border(dark), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = primaryText, modifier = Modifier.size(20.dp))
    }
}
