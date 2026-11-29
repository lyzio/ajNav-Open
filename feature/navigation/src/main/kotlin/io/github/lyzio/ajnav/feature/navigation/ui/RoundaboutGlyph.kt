package io.github.lyzio.ajnav.feature.navigation.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import io.github.lyzio.ajnav.feature.navigation.session.RoundaboutGeometry
import kotlin.math.cos
import kotlin.math.sin

/**
 * T3: the roundabout drawn by ajNav (phone). The arrow leaves at the real exit angle, earlier
 * exits are short stubs and the exit number sits in the middle. Same geometry as the car icon.
 */
@Composable
internal fun RoundaboutGlyph(degrees: Double, exit: Int?, leftHand: Boolean, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val s = size.minDimension
        val c = Offset(size.width / 2, size.height * 0.52f)
        val r = s * 0.19f
        val stroke = s * 0.10f
        val arms = RoundaboutGeometry.arms(degrees, exit, leftHand)
        fun dir(deg: Double) = Offset(sin(Math.toRadians(deg)).toFloat(), -cos(Math.toRadians(deg)).toFloat())

        drawCircle(color.copy(alpha = 0.55f), radius = r, center = c, style = Stroke(width = stroke * 0.7f))
        // Entry from the bottom.
        drawLine(color, Offset(c.x, size.height * 0.98f), Offset(c.x, c.y + r), strokeWidth = stroke, cap = StrokeCap.Round)
        // Earlier exits.
        arms.stubsDeg.forEach { a ->
            val d = dir(a)
            drawLine(color.copy(alpha = 0.55f), c + d * r, c + d * (r + s * 0.12f), strokeWidth = stroke * 0.6f, cap = StrokeCap.Round)
        }
        // Our exit with an arrow head.
        val d = dir(arms.exitDeg)
        val start = c + d * r
        val end = c + d * (r + s * 0.22f)
        drawLine(color, start, end, strokeWidth = stroke, cap = StrokeCap.Round)
        val n = Offset(-d.y, d.x)
        val head = Path().apply {
            moveTo((end + d * (s * 0.13f)).x, (end + d * (s * 0.13f)).y)
            lineTo((end + n * (s * 0.11f)).x, (end + n * (s * 0.11f)).y)
            lineTo((end - n * (s * 0.11f)).x, (end - n * (s * 0.11f)).y)
            close()
        }
        drawPath(head, color)
        // Exit number in the middle.
        exit?.let { e ->
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                this.color = android.graphics.Color.argb((color.alpha * 255).toInt(), (color.red * 255).toInt(), (color.green * 255).toInt(), (color.blue * 255).toInt())
                textAlign = android.graphics.Paint.Align.CENTER
                textSize = r * 1.25f
                isFakeBoldText = true
            }
            drawContext.canvas.nativeCanvas.drawText(e.toString(), c.x, c.y + paint.textSize * 0.36f, paint)
        }
    }
}
