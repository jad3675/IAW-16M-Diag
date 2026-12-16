package app.iaw16m.diag

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import m16.core.Bike
import m16.core.Envelope
import m16.core.History
import m16.core.Trace

private val TraceBg = Color(0xFF121416)
private val TraceDim = Color(0xFF9AA3AB)
private val TraceLine = Color(0xFFE8ECEF)
private val TraceGrid = Color(0xFF2A2F34)
private val TraceRpm = Color(0xFFF2B233)
private val TraceVert = Color(0xFF6CC4E8)

/** A counter that goes up a few times a second, for anything that should redraw as readings arrive. */
@Composable
internal fun rememberTraceTick(running: Boolean): Int {
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(running) {
        while (running) {
            delay(250)
            tick++
        }
    }
    return tick
}

/**
 * Draws [e] inside [area]: a line through the average of each column and, unless [band] is null,
 * a band from the lowest to the highest reading, so a dip too brief to move the average still
 * shows. A column with no readings breaks the line.
 */
internal fun DrawScope.drawEnvelope(e: Envelope, area: Rect, line: Color, band: Color?, strokePx: Float) {
    if (e.columns < 2) return
    val dx = area.width / (e.columns - 1)
    fun y(v: Float) = area.bottom - e.fraction(v).coerceIn(0f, 1f) * area.height
    val mid = Path()
    var open = false
    var run = 0
    var lastX = 0f
    var lastY = 0f
    for (i in 0 until e.columns) {
        val lo = e.lows[i]
        if (lo.isNaN()) {
            if (open && run == 1) drawCircle(line, strokePx * 0.8f, Offset(lastX, lastY))   // a lone sample is a dot
            open = false
            run = 0
            continue
        }
        val hi = e.highs[i]
        val x = area.left + i * dx
        val yLo = y(lo)
        val yHi = y(hi)
        if (band != null && yLo - yHi > strokePx) drawLine(band, Offset(x, yHi), Offset(x, yLo), strokeWidth = maxOf(dx, strokePx), cap = StrokeCap.Butt)
        val ym = y(e.means[i])
        if (open) mid.lineTo(x, ym) else mid.moveTo(x, ym)
        open = true
        run++
        lastX = x
        lastY = ym
    }
    if (open && run == 1) drawCircle(line, strokePx * 0.8f, Offset(lastX, lastY))
    drawPath(mid, line, style = Stroke(strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** The faint minute of history that sits behind a reading on the Live tab. */
@Composable
internal fun TileTrace(trace: Trace, history: History, tick: Int, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        @Suppress("UNUSED_EXPRESSION") tick       // read here so each tick redraws
        val columns = (size.width / 3.dp.toPx()).toInt().coerceIn(24, 240)
        val e = history.envelope(trace, History.TILE_SECONDS, columns)
        if (e.empty) return@Canvas
        val pad = 6.dp.toPx()
        drawEnvelope(e, Rect(0f, pad, size.width, size.height - pad),
            line = TraceLine.copy(alpha = 0.13f), band = TraceLine.copy(alpha = 0.05f), strokePx = 1.25.dp.toPx())
    }
}

private fun ago(seconds: Double): String = when {
    seconds < 0.5 -> "now"
    seconds < 60 -> "-${Math.round(seconds)} s"
    else -> Math.round(seconds).let { "-%d:%02d".format(it / 60, it % 60) }
}

private fun span(seconds: Double): String = if (seconds % 60.0 == 0.0) "${(seconds / 60).toInt()} minute${if (seconds == 60.0) "" else "s"}" else "${seconds.toInt()} seconds"

/**
 * One reading large, over the last minute or five, with engine speed faint behind it because
 * nearly every question about a trace is what the engine was doing at the time.
 */
@Composable
fun TraceScreen(trace: Trace, live: History, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    var frozen by remember { mutableStateOf<History?>(null) }
    var seconds by rememberSaveable { mutableStateOf(History.TILE_SECONDS) }
    var spread by rememberSaveable { mutableStateOf(true) }
    val history = frozen ?: live
    val tick = rememberTraceTick(running = frozen == null)
    val measurer = rememberTextMeasurer()
    val label = TextStyle(fontSize = 11.sp, color = TraceDim)

    // The numbers above the graph come from the same stretch the graph shows.
    val summary = remember(tick, frozen, seconds, trace) { history.envelope(trace, seconds, 300, fit = true) }
    // The big number: the average of the last second, which does not flicker with every revolution.
    val newest = remember(tick, frozen, trace) { history.envelope(trace, 1.0, 1).average }
    val vertical = trace == Trace.INJECTOR && history.has(Trace.INJECTOR_VERT)
    val bike = Bike.current
    val extremes = summary.extremes

    Column(Modifier.fillMaxSize().background(TraceBg).systemBarsPadding().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(trace.label.uppercase(), color = TraceDim, fontSize = 12.sp, letterSpacing = 1.sp)
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(newest?.let { trace.format(it) } ?: "-", fontSize = 44.sp,
                        fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, color = TraceLine)
                    Spacer(Modifier.width(6.dp))
                    Text(trace.unit, color = TraceDim, fontSize = 16.sp, modifier = Modifier.padding(bottom = 8.dp))
                }
            }
            OutlinedButton(onClick = onClose) { Text("Close") }
        }
        Text(
            if (extremes == null) "Nothing recorded in this stretch yet"
            else "Lowest ${trace.format(extremes.first)}, average ${trace.format(summary.average ?: 0.0)}, " +
                "highest ${trace.format(extremes.second)} ${trace.unit} in this stretch" +
                if (frozen != null) ". Frozen." else "",
            color = if (frozen != null) TraceRpm else TraceDim, fontSize = 13.sp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(selected = seconds == History.TILE_SECONDS, onClick = { seconds = History.TILE_SECONDS }, label = { Text("1 minute") })
            FilterChip(selected = seconds == History.FULL_SECONDS, onClick = { seconds = History.FULL_SECONDS }, label = { Text("5 minutes") })
            FilterChip(selected = spread, onClick = { spread = !spread }, label = { Text("Spread") })
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = { frozen = if (frozen == null) live.freeze() else null }) { Text(if (frozen == null) "Freeze" else "Resume") }
        }
        Canvas(
            Modifier.fillMaxWidth().weight(1f).semantics {
                contentDescription = "${trace.label} over the last ${span(seconds)}"
            },
        ) {
            @Suppress("UNUSED_EXPRESSION") tick
            val left = 46.dp.toPx()
            val bottom = 22.dp.toPx()
            val top = 8.dp.toPx()
            val area = Rect(left, top, size.width - 4.dp.toPx(), size.height - bottom)
            val columns = (area.width / 2.dp.toPx()).toInt().coerceIn(30, 600)
            val e = history.envelope(trace, seconds, columns, fit = true)

            // Value scale: five lines, labelled on the left.
            for (k in 0..4) {
                val f = k / 4f
                val y = area.bottom - f * area.height
                drawLine(TraceGrid, Offset(area.left, y), Offset(area.right, y), strokeWidth = 1f)
                val text = measurer.measure("%.${e.axisDecimals}f".format(e.lo + (e.hi - e.lo) * f), label)
                drawText(text, topLeft = Offset(area.left - text.size.width - 6.dp.toPx(), y - text.size.height / 2f))
            }
            // Time scale: oldest on the left, now on the right. A label that would run into the one
            // before it is left out rather than printed over it.
            val gap = 8.dp.toPx()
            var clear = Float.NEGATIVE_INFINITY
            for (k in 0..4) {
                val f = k / 4f
                val x = area.left + f * area.width
                drawLine(TraceGrid, Offset(x, area.top), Offset(x, area.bottom), strokeWidth = 1f)
                val text = measurer.measure(ago(seconds * (1 - f)), label)
                val tx = (x - text.size.width / 2f).coerceIn(area.left, area.right - text.size.width)
                if (tx < clear && k < 4) continue
                drawText(text, topLeft = Offset(tx, area.bottom + 5.dp.toPx()))
                clear = tx + text.size.width + gap
            }
            if (trace != Trace.RPM) {
                val rpm = history.envelope(Trace.RPM, seconds, columns)
                drawEnvelope(rpm, area, line = TraceRpm.copy(alpha = 0.22f), band = TraceRpm.copy(alpha = 0.06f), strokePx = 1.dp.toPx())
            }
            if (vertical) {
                // Drawn on the horizontal cylinder's scale, so the two can be compared directly.
                val v = history.envelope(Trace.INJECTOR_VERT, seconds, columns, fit = true)
                val same = Envelope(v.lows, v.highs, v.means, e.lo, e.hi, seconds)
                drawEnvelope(same, area, line = TraceVert, band = null, strokePx = 1.5.dp.toPx())
            }
            drawEnvelope(e, area, line = TraceLine, band = if (spread) TraceLine.copy(alpha = 0.28f) else null, strokePx = 2.dp.toPx())
        }
        Text(
            listOfNotNull(
                "The line is the average of the readings in each sliver of time; the band, with Spread on, " +
                    "runs from the lowest to the highest, so a dip too brief to move the line still shows.",
                if (trace != Trace.RPM) "Amber, faint: engine speed on its own scale of 0 to 11,000 rpm."
                else if (bike == Bike.DUCATI_TWIN) "A twin with 90 degree firing speeds up and slows down every revolution, so engine speed always has a band."
                else null,
                if (vertical) "Blue: the vertical cylinder, on the same scale."
                else if (trace != Trace.INJECTOR) null
                else if (bike == Bike.DUCATI_TWIN) "Horizontal cylinder only: a stock chip has no request for the vertical one."
                else "This is ${bike.injectorOf}: the ECU has no request for the other one.",
            ).joinToString(" "),
            color = TraceDim, fontSize = 12.sp,
        )
    }
}
