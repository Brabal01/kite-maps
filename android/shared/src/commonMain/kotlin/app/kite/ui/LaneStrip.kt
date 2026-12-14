package app.kite.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.LocalDark
import app.kite.core.Lane
import app.kite.core.ManeuverType
import app.kite.core.LaneGuidance
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Compose counterpart of Nova's LaneGuidanceStripView. Each physical lane
 * keeps all its branches on a single stem, in travel order.
 *
 * [headerText] is the integrated split instruction inside the navy panel (no stacked pill):
 * it carries the actionable text and its distance, while the tiles stay the evidence.
 * [highlightIndices] non-null pins highlighting to exactly those lanes (split path: empty =
 * neutral arrows, no invented recommendation); null keeps the legacy maneuver-advice styling.
 */
@Composable
internal fun LaneStrip(
    lanes: List<Lane>,
    maneuver: ManeuverType?,
    highlightIndices: Set<Int>? = null,
    headerText: String? = null,
    summaryText: String? = null,
) {
    val branch = when (maneuver) {
        ManeuverType.STRAIGHT -> "straight"
        ManeuverType.TURN_LEFT -> "left"
        ManeuverType.TURN_RIGHT -> "right"
        ManeuverType.SLIGHT_LEFT, ManeuverType.RAMP_LEFT, ManeuverType.KEEP_LEFT, ManeuverType.FORK_LEFT -> "slight left"
        ManeuverType.SLIGHT_RIGHT, ManeuverType.RAMP_RIGHT, ManeuverType.KEEP_RIGHT, ManeuverType.FORK_RIGHT -> "slight right"
        ManeuverType.SHARP_LEFT -> "sharp left"
        ManeuverType.SHARP_RIGHT -> "sharp right"
        ManeuverType.UTURN -> "uturn"
        else -> null
    }
    val dark = LocalDark.current
    val glyph = when {
        lanes.size > 8 -> 18.dp
        lanes.size > 5 -> 22.dp
        else -> 28.dp
    }
    val shape = RoundedCornerShape(16.dp)
    val fill = if (dark) Color(0xFF00CCFF) else Color(0xFF007AFF)
    val edge = if (dark) Color(0x8040DAF7) else Color.White.copy(alpha = 0.22f)
    val advice = LaneGuidance.advice(lanes)
    val summary = summaryText ?: NavText.useLaneAdvice(advice) ?: NavText.pick("Počet pruhů ${lanes.size}", "${lanes.size} lanes")
    Column(
        Modifier.fillMaxWidth().semantics { contentDescription = summary }
            .shadow(8.dp, shape).background(if (dark) Color(0xFF10203C) else Color(0xFF25386F), shape)
            .border(1.1.dp, edge, shape).padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
    if (headerText != null) {
        Text(
            headerText,
            color = Color.White,
            fontSize = 14.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(bottom = 3.dp),
        )
        // Hairline separating the instruction from the lane evidence below it.
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.14f)))
    }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        lanes.forEachIndexed { index, lane ->
            if (index > 0) Canvas(Modifier.size(1.5.dp, glyph * 1.15f)) {
                drawLine(Color.White.copy(alpha = if (dark) 0.28f else 0.34f),
                    Offset(center.x, 0f), Offset(center.x, size.height), 1.25.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())))
            }
            // Split path: a provider-active lane OUTSIDE the advised set (rejected/disjoint
            // evidence) must not light up as preferred — truly neutral arrows only.
            val preferred = lane.known && lane.active && (highlightIndices == null || index in highlightIndices)
            // Split path (highlightIndices != null): exactly the advised lanes are recommended;
            // empty set = neutral arrows, no invented highlight. Legacy path unchanged.
            val recommended = if (highlightIndices != null) {
                lane.known && index in highlightIndices && !preferred
            } else {
                lane.known && (lane.recommendedDirections?.isNotEmpty()
                    ?: (lane.valid && advice != null))
            }
            val tile = RoundedCornerShape(10.dp)
            val background = when {
                preferred -> Modifier.shadow(8.dp, tile, ambientColor = fill, spotColor = fill).background(fill, tile)
                recommended -> Modifier.background(fill.copy(alpha = 0.62f), tile)
                else -> Modifier
            }
            val opacity = when {
                !lane.known || lane.indications.isEmpty() -> 0.38f
                preferred -> 1f
                recommended -> 0.96f
                highlightIndices != null && index !in highlightIndices -> 0.50f
                lane.valid -> 0.68f
                else -> 0.50f
            }
            Box(Modifier.weight(1f).padding(horizontal = if (preferred || recommended) 3.dp else 1.dp)
                .then(background).padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(glyph)) {
                    val side = size.minDimension
                    val stemInk = Color.White.copy(alpha = opacity)
                    val width = maxOf(2.2.dp.toPx(), side * 0.105f)
                    fun point(x: Float, y: Float) = center + Offset((x - 0.5f) * side, (y - 0.5f) * side)
                    val fork = point(0.5f, 0.56f)
                    drawLine(stemInk, point(0.5f, 0.88f), fork, width, StrokeCap.Round)
                    for (direction in lane.indications.distinct().ifEmpty { listOf("unknown") }) {
                        // A shared straight/right lane has one stem but two independent arrows.
                        val ink = when {
                            lane.preferredDirections?.contains(direction) == true -> Color.White
                            lane.recommendedDirections?.contains(direction) == true -> Color.White.copy(alpha = 0.96f)
                            lane.preferredDirections != null -> Color.White.copy(alpha = 0.68f)
                            branch != null && branch in lane.indications && direction != branch -> Color.White.copy(alpha = 0.50f)
                            else -> stemInk
                        }
                        val (tip, control) = when (direction) {
                            "straight", "through" -> point(0.50f, 0.14f) to null
                            "left" -> point(0.14f, 0.36f) to point(0.50f, 0.36f)
                            "right" -> point(0.86f, 0.36f) to point(0.50f, 0.36f)
                            "slight left", "merge left" -> point(0.24f, 0.18f) to point(0.50f, 0.38f)
                            "slight right", "merge right" -> point(0.76f, 0.18f) to point(0.50f, 0.38f)
                            "sharp left" -> point(0.16f, 0.62f) to point(0.36f, 0.28f)
                            "sharp right" -> point(0.84f, 0.62f) to point(0.64f, 0.28f)
                            "uturn", "reverse" -> point(0.22f, 0.68f) to point(0.22f, 0.18f)
                            else -> {
                                drawCircle(ink, maxOf(1.8.dp.toPx(), width * 0.72f), fork)
                                continue
                            }
                        }
                        val stem = Path().apply {
                            moveTo(fork.x, fork.y)
                            if (control == null) lineTo(tip.x, tip.y)
                            else quadraticTo(control.x, control.y, tip.x, tip.y)
                        }
                        drawPath(stem, ink, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
                        val delta = tip - (control ?: fork)
                        val angle = atan2(delta.y, delta.x)
                        val length = maxOf(4.2.dp.toPx(), side * 0.22f)
                        fun wing(a: Float) = tip + Offset(cos(a), sin(a)) * length
                        drawLine(ink, wing(angle + 2.45f), tip, width * 0.92f, StrokeCap.Round)
                        drawLine(ink, tip, wing(angle - 2.45f), width * 0.92f, StrokeCap.Round)
                    }
                }
            }
        }
    }
    }
}
