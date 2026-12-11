package app.iaw16m.diag

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import m16.core.MapGrid
import kotlin.math.cos
import kotlin.math.sin

private val heightRamp = listOf(Color(0xFF2F5FA8), Color(0xFF34C38F), Color(0xFFF2B233), Color(0xFFE5342A))

private fun heightColor(f: Float): Color {
    val x = f.coerceIn(0f, 1f) * (heightRamp.size - 1)
    val i = x.toInt().coerceAtMost(heightRamp.size - 2)
    return lerp(heightRamp[i], heightRamp[i + 1], x - i)
}

/** One thing that can be drawn as a surface over the map grid. Values are per breakpoint, NaN where unknown. */
private class Source(val label: String, val unit: String, val digits: Int, val values: FloatArray?, val about: String)

/**
 * The fuel and spark maps as surfaces that can be turned by dragging, with the engine's current
 * position marked on them. Two kinds of surface: what the chip image says, and what the ECU was
 * actually measured delivering in each cell while the engine ran.
 */
@Composable
fun SurfaceScreen(ui: Ui, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val n = MapGrid.SIZE
    val tables = remember(ui.chip, ui.preset) { MapGrid.tables }
    val sources = listOf(
        Source("Fuel map", "", 0, if (tables.hasFuel) FloatArray(n * n) { tables.fuel(it % n, it / n)!!.toFloat() } else null,
            "The chip's fuel map, raw table units."),
        Source("Spark map", "°", 1, if (tables.hasIgnition) FloatArray(n * n) { tables.ignitionDeg(it % n, it / n)!!.toFloat() } else null,
            "The chip's spark map, degrees of advance."),
        Source("Measured injection", " ms", 2, ui.injMeans,
            "Average injector time the ECU reported in each cell. Fills in as the engine runs; includes every correction the ECU applies."),
        Source("Measured spark", "°", 1, ui.advMeans,
            "Average spark advance the ECU reported in each cell. Fills in as the engine runs; includes every correction the ECU applies."),
        Source("Lambda 1", " λ", 2, ui.lam1Means,
            "Average lambda from the first wideband in each cell. Fills in as the engine runs. Needs the daughter box."),
        Source("Lambda 2", " λ", 2, ui.lam2Means,
            "Average lambda from the second wideband in each cell. Fills in as the engine runs. Needs the daughter box."),
        Source("Time", " s", 0, ui.heat?.let { h -> FloatArray(h.size) { i -> if (h[i] > 0f) h[i] else Float.NaN } },
            "Seconds spent in each cell."),
    )
    var pick by rememberSaveable { mutableIntStateOf(-1) }
    if (pick < 0 || sources[pick].values == null) pick = sources.indexOfFirst { it.values != null }.coerceAtLeast(0)
    val src = sources[pick]
    var yaw by rememberSaveable { mutableFloatStateOf(-0.65f) }
    var pitch by rememberSaveable { mutableFloatStateOf(0.6f) }
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(fontSize = 10.sp, color = Color(0xFF9AA3AB))

    val live = ui.live?.takeIf { it.engineTurning }
    val rp = live?.let { MapGrid.rpmPos(it.rpm) }
    val tp = live?.let { MapGrid.tpsPos(it.tpsRaw) }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (ui.chip != null) ui.chip else "${tables.label} grid", Modifier.weight(1f), fontSize = 13.sp, maxLines = 1)
                TextButton(onClick = { yaw = -0.65f; pitch = 0.6f }) { Text("Reset view") }
                TextButton(onClick = onClose) { Text("Close") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                sources.forEachIndexed { i, s ->
                    FilterChip(selected = pick == i, onClick = { pick = i }, enabled = s.values != null, label = { Text(s.label, fontSize = 12.sp) })
                }
            }
            Text(src.about, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = Color(0xFF9AA3AB), fontSize = 12.sp)

            val v = src.values
            val known = v?.filter { !it.isNaN() }.orEmpty()
            val lo = known.minOrNull() ?: 0f
            val hi = known.maxOrNull() ?: 1f
            val span = if (hi > lo) hi - lo else 1f

            Canvas(
                Modifier.fillMaxWidth().weight(1f).pointerInput(Unit) {
                    detectDragGestures { change, drag ->
                        change.consume()
                        yaw += drag.x * 0.008f
                        pitch = (pitch + drag.y * 0.006f).coerceIn(0.15f, 1.45f)
                    }
                },
            ) {
                val scale = minOf(size.width, size.height) * 0.62f
                val cx = size.width / 2
                val cy = size.height * 0.56f
                val cyaw = cos(yaw); val syaw = sin(yaw)
                val cp = cos(pitch); val sp = sin(pitch)
                // grid position (cells) and height (0..1) to screen; also returns depth, larger is further away
                fun project(r: Float, t: Float, z: Float): Triple<Float, Float, Float> {
                    val x = r / (n - 1) - 0.5f
                    val y = t / (n - 1) - 0.5f
                    val xr = x * cyaw - y * syaw
                    val yr = x * syaw + y * cyaw
                    return Triple(cx + xr * scale, cy - yr * sp * scale - z * 0.55f * cp * scale, yr)
                }
                fun height(i: Int): Float = v?.get(i)?.takeIf { !it.isNaN() }?.let { (it - lo) / span } ?: 0f

                // floor outline
                val floor = listOf(project(0f, 0f, 0f), project(n - 1f, 0f, 0f), project(n - 1f, n - 1f, 0f), project(0f, n - 1f, 0f))
                for (i in 0 until 4) {
                    val a = floor[i]; val b = floor[(i + 1) % 4]
                    drawLine(Color(0xFF3A4046), Offset(a.first, a.second), Offset(b.first, b.second), 1.dp.toPx())
                }

                if (v != null) {
                    class Quad(val path: Path, val depth: Float, val color: Color)
                    val quads = ArrayList<Quad>((n - 1) * (n - 1))
                    for (t in 0 until n - 1) for (r in 0 until n - 1) {
                        val idx = intArrayOf(t * n + r, t * n + r + 1, (t + 1) * n + r + 1, (t + 1) * n + r)
                        val missing = idx.any { v[it].isNaN() }
                        val pts = listOf(
                            project(r.toFloat(), t.toFloat(), height(idx[0])), project(r + 1f, t.toFloat(), height(idx[1])),
                            project(r + 1f, t + 1f, height(idx[2])), project(r.toFloat(), t + 1f, height(idx[3])),
                        )
                        val path = Path().apply {
                            moveTo(pts[0].first, pts[0].second)
                            for (k in 1..3) lineTo(pts[k].first, pts[k].second)
                            close()
                        }
                        val mean = idx.map { height(it) }.average().toFloat()
                        quads += Quad(path, pts.map { it.third }.average().toFloat(), if (missing) Color(0xFF24282C) else heightColor(mean))
                    }
                    // furthest first, so nearer faces cover the ones behind
                    quads.sortByDescending { it.depth }
                    for (q in quads) {
                        drawPath(q.path, q.color)
                        drawPath(q.path, Color(0x66000000), style = Stroke(0.7.dp.toPx()))
                    }
                }

                // where the engine is now: a post from the floor up to the surface
                if (rp != null && tp != null) {
                    val z = if (v == null) 0f else MapGrid.bilinear(rp, tp) { r, t -> height(t * n + r).toDouble() }.toFloat()
                    val foot = project(rp.toFloat(), tp.toFloat(), 0f)
                    val top = project(rp.toFloat(), tp.toFloat(), z)
                    drawLine(Color.White, Offset(foot.first, foot.second), Offset(top.first, top.second), 1.5.dp.toPx())
                    drawCircle(Color.Black, 7.dp.toPx(), Offset(top.first, top.second))
                    drawCircle(Color.White, 5.dp.toPx(), Offset(top.first, top.second))
                }

                // axis ends
                fun label(text: String, at: Triple<Float, Float, Float>) {
                    val l = measurer.measure(text, labelStyle)
                    drawText(l, topLeft = Offset(
                        (at.first - l.size.width / 2).coerceIn(0f, size.width - l.size.width),
                        (at.second + 4.dp.toPx()).coerceIn(0f, size.height - l.size.height),
                    ))
                }
                label("${tables.rpmAxis[0]} rpm", project(0f, 0f, 0f))
                label("${tables.rpmAxis[n - 1]} rpm", project(n - 1f, 0f, 0f))
                // the far corner sits behind the surface, so its label goes above the highest point instead
                label("%.0f° throttle".format(MapGrid.tpsAxisDeg(n - 1)), project(0f, n - 1f, 1.25f))
            }

            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val mono = FontFamily.Monospace
                Text("Scale  %.${src.digits}f to %.${src.digits}f%s    Drag to turn".format(lo, hi, src.unit), color = Color(0xFF9AA3AB), fontSize = 12.sp)
                if (live == null || rp == null || tp == null) {
                    Text("Engine not running: no live position", fontSize = 13.sp)
                } else {
                    Text("Now   %5d rpm   %4.1f° throttle".format(live.rpm, MapGrid.throttleDeg(live.tpsRaw)), fontFamily = mono, fontSize = 13.sp)
                    val fuel = tables.fuelAt(rp, tp)
                    val spark = tables.ignitionDegAt(rp, tp)
                    Text(
                        "Fuel  " + (if (fuel != null) "map %.0f   ".format(fuel) else "") + "injecting %.2f ms".format(live.injectorMs),
                        fontFamily = mono, fontSize = 13.sp,
                    )
                    Text(
                        "Spark " + (if (spark != null) "map %.1f°   ".format(spark) else "") + "firing at %.1f°".format(live.advanceDeg) +
                            (if (spark != null) "   (%+.1f°)".format(live.advanceDeg - spark) else ""),
                        fontFamily = mono, fontSize = 13.sp,
                    )
                    if (spark != null) Text(
                        "The bracket is how far the ECU's corrections have moved the spark from the map.",
                        color = Color(0xFF9AA3AB), fontSize = 11.sp,
                    )
                }
            }
        }
    }
}
