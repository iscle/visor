package com.macedonga.visor.presentation.battery

import android.text.format.DateUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.glasses.BatteryPoint
import com.macedonga.visor.domain.model.glasses.levelAt
import com.macedonga.visor.presentation.theme.Visor

/** The level over the last [span] milliseconds, filled brighter where it charged; a finger on it reads that moment. */
@Composable
internal fun BatteryChart(points: List<BatteryPoint>, span: Long, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val colors = Visor.colors
    val now = remember(points, span) { System.currentTimeMillis() }
    val from = now - span
    // The level at the left edge comes from the reading before it.
    val shown = remember(points, span) { listOfNotNull(points.levelAt(from)?.copy(at = from)) + points.filter { it.at in from + 1..now } }
    var touched by remember(span) { mutableStateOf<Float?>(null) }
    if (shown.isEmpty()) {
        Text(stringResource(R.string.battery_empty), modifier, style = Visor.type.body, color = colors.textSecondary)
        return
    }
    val read = touched?.let { shown.levelAt(from + (it * span).toLong()) ?: shown.first() } ?: shown.last()
    val flags = if (span > DateUtils.DAY_IN_MILLIS) DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY else DateUtils.FORMAT_SHOW_TIME
    val at = touched?.let { (from + (it * span).toLong()).coerceAtLeast(shown.first().at) } ?: now
    val words = stringResource(R.string.battery_chart, shown.minOf { it.percent }, shown.maxOf { it.percent }, shown.last().percent)

    Column(modifier) {
        Text(
            stringResource(if (read.charging) R.string.battery_at_charging else R.string.battery_at, DateUtils.formatDateTime(context, at, flags), read.percent),
            style = Visor.type.label, color = if (touched == null) colors.textSecondary else colors.textPrimary,
        )
        Canvas(
            Modifier.fillMaxWidth().padding(top = 10.dp).height(160.dp).semantics { contentDescription = words }
                .pointerInput(span) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        touched = (down.position.x / size.width).coerceIn(0f, 1f)
                        horizontalDrag(down.id) {
                            touched = (it.position.x / size.width).coerceIn(0f, 1f)
                            it.consume()
                        }
                        touched = null
                    }
                },
        ) {
            for (line in listOf(0f, 0.5f, 1f)) drawLine(colors.hairline, Offset(0f, size.height * line), Offset(size.width, size.height * line), 1.dp.toPx())
            val spots = (shown + shown.last().copy(at = now)).map { Offset((it.at - from) / span.toFloat() * size.width, size.height * (1 - it.percent / 100f)) }
            shown.indices.forEach { i -> fill(spots[i], spots[i + 1], if (shown[i].charging) 0.32f else 0.08f) }
            val line = Path().apply { spots.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) } }
            drawPath(line, colors.textPrimary, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            touched?.let { drawLine(colors.textTertiary, Offset(it * size.width, 0f), Offset(it * size.width, size.height), 1.dp.toPx()) }
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            for (part in listOf(0L, span / 2, span)) {
                val edge = if (span > DateUtils.DAY_IN_MILLIS) DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY else DateUtils.FORMAT_SHOW_TIME
                Text(DateUtils.formatDateTime(context, from + part, edge), style = Visor.type.label, color = colors.textTertiary)
            }
        }
    }
}

/** The area under the line from [a] to [b]. */
private fun DrawScope.fill(a: Offset, b: Offset, alpha: Float) {
    if (b.x <= a.x) return
    val area = Path().apply {
        moveTo(a.x, a.y)
        lineTo(b.x, b.y)
        lineTo(b.x, size.height)
        lineTo(a.x, size.height)
        close()
    }
    drawPath(area, Color.White, alpha)
}
