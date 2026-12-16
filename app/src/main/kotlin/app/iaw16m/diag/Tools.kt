package app.iaw16m.diag

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import m16.core.ADC_VOLTS_PER_COUNT
import m16.core.MapGrid
import m16.core.Throttle
import kotlin.math.abs

private val PanelC = Color(0xFF1B1E21)
private val DimC = Color(0xFF9AA3AB)
private val GreenC = Color(0xFF4CC38A)
private val AmberC = Color(0xFFF2B233)
private val RedC = Color(0xFFE5342A)
private val BlueC = Color(0xFF3B82F6)

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = PanelC), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title.uppercase(), color = DimC, fontSize = 12.sp, letterSpacing = 1.sp)
            content()
        }
    }
}

private fun mv(raw: Int) = Math.round(raw * ADC_VOLTS_PER_COUNT * 1000).toInt()

// ------------------------------------------------------------------- throttle

/**
 * Throttle sensor setup. The 1.6M's sensor is referenced to the butterfly by setting it to 150 mV
 * with the throttle fully closed; everything the ECU knows about throttle opening hangs off that.
 */
@Composable
fun ThrottleScreen(ui: Ui, vm: DiagViewModel) {
    val close = { vm.showThrottle(false) }
    BackHandler(onBack = close)
    val d = ui.live
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Throttle setup", Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.Medium)
                TextButton(onClick = close) { Text("Close") }
            }
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (d == null) {
                    Section("No data") { Text("Connect to the ECU first.") }
                    return@Column
                }
                Section("What the ECU sees") {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text("${mv(d.tpsRaw)}", fontSize = 56.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
                        Spacer(Modifier.width(6.dp))
                        Text("mV", color = DimC, fontSize = 18.sp, modifier = Modifier.padding(bottom = 10.dp))
                        Spacer(Modifier.width(18.dp))
                        Text("%.1f°".format(MapGrid.throttleDeg(d.tpsRaw)), fontSize = 34.sp, fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(bottom = 5.dp))
                    }
                    Text("Reading ${d.tpsRaw} of 255" + (if (d.throttleAtStop) ", ECU counts the throttle as closed" else "") +
                        "   ${d.rpm} rpm", color = DimC, fontSize = 13.sp)
                    Text(
                        "The ECU measures in steps of about 20 mV, so this screen tells you which step you are on, not the exact voltage. " +
                            "Use a multimeter on the sensor for the final setting.",
                        color = DimC, fontSize = 12.sp,
                    )
                }
                if (!ui.bike.throttleSetup) {
                    Section("Setting figures") {
                        Text(
                            "The baseline and idle figures this screen checks against are Ducati's, so they are not shown for the ${ui.bike.label}. " +
                                "The reading above is still what the ECU sees: set the sensor to the figure in the workshop manual and check it here.",
                            fontSize = 14.sp,
                        )
                    }
                    return@Column
                }
                Section("1  Closed-throttle baseline") {
                    Text(
                        "Engine off, ignition on. Disconnect the throttle cable and the link rod to the vertical throttle body, then back " +
                            "the horizontal idle stop screw off until the butterfly is fully shut. Turn the sensor on its slotted screws " +
                            "until it gives ${Throttle.BASELINE_MV} mV.",
                        fontSize = 14.sp,
                    )
                    val (text, colour) = when {
                        d.engineTurning -> "Stop the engine for this step" to AmberC
                        else -> when (Throttle.fit(d.tpsRaw, Throttle.BASELINE_MV)) {
                            Throttle.Fit.ON_TARGET -> "On target: the ECU reads ${mv(d.tpsRaw)} mV, a step next to ${Throttle.BASELINE_MV}" to GreenC
                            Throttle.Fit.LOW -> "Low: ${mv(d.tpsRaw)} mV. Turn the sensor to raise it." to AmberC
                            Throttle.Fit.HIGH ->
                                if (d.tpsRaw <= 12) "High: ${mv(d.tpsRaw)} mV. Turn the sensor to lower it." to AmberC
                                else "${mv(d.tpsRaw)} mV: the butterfly is not closed, or the sensor is a long way out" to RedC
                        }
                    }
                    Text(text, color = colour, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "For the exact figure, put a multimeter across ECU pins ${Throttle.METER_PINS} (back-probe the plug). " +
                            "Never use a tester's \"TPS reset\" on this sensor: that function is for later bikes.",
                        color = DimC, fontSize = 12.sp,
                    )
                }
                Section("2  Idle position") {
                    val target = Throttle.idleTargets[ui.idleModel.coerceIn(0, Throttle.idleTargets.size - 1)]
                    Text(
                        "Still with the engine off, wind the horizontal idle stop screw in until the sensor reaches the figure for your bike.",
                        fontSize = 14.sp,
                    )
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Throttle.idleTargets.forEachIndexed { i, t ->
                            FilterChip(selected = ui.idleModel == i, onClick = { vm.setIdleModel(i) }, label = { Text(t.model, fontSize = 12.sp) })
                        }
                    }
                    Text(
                        "Target for %s: %d mV, %s°".format(target.model, target.millivolts, target.degrees.toString().removeSuffix(".0")),
                        fontSize = 16.sp, fontWeight = FontWeight.Medium,
                    )
                    val steps = Throttle.stepsAround(target.millivolts)
                    val (text, colour) = when (Throttle.fit(d.tpsRaw, target.millivolts)) {
                        Throttle.Fit.ON_TARGET -> "On target: the ECU reads ${mv(d.tpsRaw)} mV" to GreenC
                        Throttle.Fit.LOW -> "Low: ${mv(d.tpsRaw)} mV. Wind the stop screw in." to AmberC
                        Throttle.Fit.HIGH -> "High: ${mv(d.tpsRaw)} mV. Back the stop screw off." to AmberC
                    }
                    Text(text, color = colour, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text("Now: %.1f° at %d rpm".format(MapGrid.throttleDeg(d.tpsRaw), d.rpm / 10 * 10), fontFamily = FontFamily.Monospace, fontSize = 15.sp)
                    Text(
                        "The ECU's nearest readings are ${mv(steps.first)} and ${mv(steps.last)} mV, so the display shows one or the other; " +
                            "the meter on pins ${Throttle.METER_PINS} gives the exact value. Then refit the link rod and cable, balance the " +
                            "cylinders with the air bleeds, and set idle speed to about 1100 to 1150 rpm with the engine hot.",
                        color = DimC, fontSize = 12.sp,
                    )
                }
                Section("3  Sweep test") {
                    Text(
                        "Checks the sensor for dead spots. Engine off, ignition on. Start, then open the throttle slowly to the stop and " +
                            "close it again, taking about five seconds each way. Stop when done.",
                        fontSize = 14.sp,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (ui.sweeping) Button(onClick = vm::stopSweep) { Text("Stop") }
                        else OutlinedButton(onClick = vm::startSweep) { Text(if (ui.sweep == null) "Start" else "Run again") }
                        if (ui.sweeping) Text("Recording, ${ui.sweep?.samples ?: 0} readings", color = AmberC, fontSize = 13.sp)
                    }
                    ui.sweep?.let { r ->
                        Text(
                            "Lowest %d mV   Highest %d mV (%.0f°)".format(mv(r.lowestRaw), mv(r.highestRaw), MapGrid.throttleDeg(r.highestRaw)),
                            fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                        )
                        if (!ui.sweeping) {
                            val (text, colour) = when {
                                !r.sweptEnough -> "Not enough movement recorded to judge. Run it again and go all the way to the stop." to AmberC
                                r.spikes > 0 -> ("${r.spikes} reading${if (r.spikes == 1) "" else "s"} jumped away from the neighbours and came back. " +
                                    "That is what a worn track or a poor connection looks like. Repeat it; if the jumps come back, suspect the sensor or its plug.") to RedC
                                !r.reachedWideOpen -> "Smooth, but the top reading is low for a fully open throttle. Check the cable lets the butterflies open all the way." to AmberC
                                else -> "Smooth all the way: no jumps in ${r.samples} readings." to GreenC
                            }
                            Text(text, color = colour, fontSize = 14.sp)
                            Text(
                                "Biggest change between two readings: ${r.biggestStep} steps. The ECU is read about 15 times a second here, " +
                                    "so a fast sweep can skip over a small dead spot. Slow is better.",
                                color = DimC, fontSize = 12.sp,
                            )
                        }
                    }
                }
            }
        }
    }
}

// -------------------------------------------------------------------- compare

/** Two logs set against each other cell by cell: how much more or less fuel and spark the second one shows. */
@Composable
fun CompareScreen(c: CompareUi, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    var mode by rememberSaveable { mutableIntStateOf(0) }        // 0 injection %, 1 spark degrees
    val n = MapGrid.SIZE
    val values = if (mode == 0) c.diff.injPct else c.diff.advDeg
    val full = if (mode == 0) 15f else 6f                         // change that earns the strongest colour
    val measurer = rememberTextMeasurer()
    val style = TextStyle(fontSize = 8.sp, color = Color.White)
    val numbers = remember(mode, c) {
        List(n * n) { i -> values[i].takeIf { !it.isNaN() }?.let { measurer.measure("%+.0f".format(it), style) } }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Compare logs", Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.Medium)
                TextButton(onClick = onClose) { Text("Close") }
            }
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Section("Change from first to second") {
                    Text("First   ${c.first}", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    Text("Second  ${c.second}", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = mode == 0, onClick = { mode = 0 }, label = { Text("Injection, %", fontSize = 12.sp) })
                        FilterChip(selected = mode == 1, onClick = { mode = 1 }, label = { Text("Spark, degrees", fontSize = 12.sp) })
                    }
                    Row(Modifier.fillMaxWidth()) {
                        Column(Modifier.width(30.dp)) {
                            for (row in n - 1 downTo 0) {
                                Box(Modifier.fillMaxWidth().height(18.dp), contentAlignment = Alignment.CenterEnd) {
                                    val deg = MapGrid.tpsAxisDeg(row)
                                    Text(if (deg >= 10) "%.0f".format(deg) else "%.1f".format(deg), color = DimC, fontSize = 9.sp,
                                        modifier = Modifier.padding(end = 4.dp))
                                }
                            }
                        }
                        Column(Modifier.weight(1f)) {
                            Canvas(Modifier.fillMaxWidth().height(18.dp * n)) {
                                val cw = size.width / n
                                val ch = size.height / n
                                val gap = 1.dp.toPx()
                                for (t in 0 until n) for (r in 0 until n) {
                                    val v = values[t * n + r]
                                    val colour = if (v.isNaN()) Color(0xFF24282C)
                                    else lerp(Color(0xFF3A4046), if (v >= 0) RedC else BlueC, (abs(v) / full).coerceIn(0f, 1f))
                                    val x = r * cw
                                    val y = (n - 1 - t) * ch
                                    drawRect(colour, Offset(x + gap / 2, y + gap / 2), Size(cw - gap, ch - gap))
                                    numbers[t * n + r]?.let { l ->
                                        drawText(l, topLeft = Offset(x + (cw - l.size.width) / 2, y + (ch - l.size.height) / 2))
                                    }
                                }
                            }
                            Row(Modifier.fillMaxWidth()) {
                                for (r in 0 until n) {
                                    val rpm = MapGrid.rpmAxis[r]
                                    Text(
                                        if (r % 2 != 0) "" else if (rpm % 1000 == 0) "${rpm / 1000}" else "%.1f".format(rpm / 1000.0),
                                        Modifier.weight(1f), color = DimC, fontSize = 9.sp, textAlign = TextAlign.Center, maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                    Text("Across: rpm x 1000.  Up: throttle opening in degrees.  Red: more in the second log.  Blue: less.  Grey: not in both.",
                        color = DimC, fontSize = 11.sp)
                }
                Section("Summary") {
                    Text("${c.diff.sharedCells} cells appear in both logs", fontSize = 14.sp)
                    Text("Injector time  %+.1f%% on average".format(c.diff.meanInjPct), fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                    Text("Spark advance  %+.1f° on average".format(c.diff.meanAdvDeg), fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                    val wa = c.waterFirst
                    val wb = c.waterSecond
                    if (wa != null && wb != null) {
                        Text("Average water temperature  %.0f °C then %.0f °C".format(wa, wb), fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                        if (abs(wa - wb) > 10) Text(
                            "The engine was at quite different temperatures in the two logs. The ECU adds fuel and changes the spark when cold, " +
                                "so some of the difference above is warm-up, not the change you made.",
                            color = AmberC, fontSize = 13.sp,
                        )
                    }
                    Text(
                        "A cell counts only if each log has at least five samples in it. Injector time is that of the ${m16.core.Bike.current.injectorOf}.",
                        color = DimC, fontSize = 12.sp,
                    )
                }
                val biggest = values.withIndex().filter { !it.value.isNaN() }.sortedByDescending { abs(it.value) }.take(6)
                if (biggest.isNotEmpty()) Section("Biggest changes") {
                    biggest.forEach { (i, v) ->
                        Text(
                            "%5d rpm  %5.1f°   %+.1f%s".format(MapGrid.rpmAxis[i % n], MapGrid.tpsAxisDeg(i / n), v, if (mode == 0) "%" else "°"),
                            fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                        )
                    }
                }
            }
        }
    }
}
