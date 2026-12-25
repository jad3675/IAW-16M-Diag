package app.iaw16m.diag

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import m16.core.ActuatorTest
import m16.core.Fault
import m16.core.CoilReadout
import m16.core.History
import m16.core.LiveData
import m16.core.Trace
import m16.core.MapGrid
import m16.core.Scale
import m16.core.WidebandCal
import m16.core.hex2

private val Red = Color(0xFFE5342A)
private val Amber = Color(0xFFF2B233)
private val Green = Color(0xFF4CC38A)
private val Bg = Color(0xFF121416)
private val Panel = Color(0xFF1B1E21)
private val Dim = Color(0xFF9AA3AB)

private val colors = darkColorScheme(
    primary = Red, onPrimary = Color.White,
    secondary = Amber,
    background = Bg, onBackground = Color(0xFFE6E8EA),
    surface = Bg, onSurface = Color(0xFFE6E8EA),
    surfaceVariant = Panel, onSurfaceVariant = Dim,
    surfaceContainer = Panel, surfaceContainerHigh = Color(0xFF24282C),
    error = Red,
)

@Composable
fun App(vm: DiagViewModel, onShareLog: () -> Unit, onRecord: () -> Unit, onShareFile: (LogFile, Boolean) -> Unit, onLoadChip: () -> Unit,
        onConnectBox: () -> Unit = {}) {
    val ui by vm.ui.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var openTrace by rememberSaveable { mutableStateOf<String?>(null) }
    var settings by rememberSaveable { mutableStateOf(false) }
    MaterialTheme(colorScheme = colors) {
        Scaffold(
            bottomBar = {
                NavigationBar(containerColor = Panel) {
                    val faultCount = ui.faults?.let { it.current.size + it.stored.size } ?: 0
                    val items = listOf(
                        "Live" to Icons.Filled.Home,
                        (if (ui.rec != null) "Rec ●" else "Record") to Icons.Filled.PlayArrow,
                        (if (faultCount > 0) "Faults ($faultCount)" else "Faults") to Icons.Filled.Warning,
                        "Tests" to Icons.Filled.Build,
                        "Log" to Icons.Filled.List,
                    )
                    items.forEachIndexed { i, (label, icon) ->
                        NavigationBarItem(
                            selected = tab == i,
                            onClick = { tab = i },
                            icon = { Icon(icon, contentDescription = null) },
                            label = { Text(label, fontSize = 11.sp, maxLines = 1, softWrap = false) },
                        )
                    }
                }
            },
        ) { pad ->
            Column(Modifier.fillMaxSize().padding(pad)) {
                ConnectionBar(ui, vm, onConnectBox) { settings = true }
                ui.update?.let { UpdateBar(it, vm::skipUpdate) }
                Box(Modifier.fillMaxSize()) {
                    when (tab) {
                        0 -> LiveScreen(ui, vm.history, vm::toggleHold) { openTrace = it.name }
                        1 -> RecordScreen(ui, vm, onRecord, onShareFile, onLoadChip)
                        2 -> FaultScreen(ui, vm)
                        3 -> TestScreen(ui, vm)
                        else -> LogScreen(ui, vm, onShareLog)
                    }
                }
            }
        }
        ui.test?.let { TestDialog(it, vm) }
        ui.track?.let { TrackMap(it, vm::closeTrack) }
        if (ui.surface) SurfaceScreen(ui) { vm.showSurface(false) }
        ui.compare?.let { CompareScreen(it, vm::closeCompare) }
        if (ui.throttle) ThrottleScreen(ui, vm)
        if (settings) SettingsScreen(ui, vm) { settings = false }
        openTrace?.let { name -> Trace.entries.firstOrNull { it.name == name } }?.let { TraceScreen(it, vm.history) { openTrace = null } }
    }
}

/** Dwell and charge time for each coil, from a chip with the coil readout. */
@Composable
private fun CoilCard(co: CoilReadout) {
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Ignition coils", fontSize = 17.sp, fontWeight = FontWeight.Medium)
            for (i in 0..1) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text("Coil ${i + 1}", color = Dim, fontSize = 13.sp, modifier = Modifier.width(56.dp))
                    Text("%.2f".format(co.dwellUs[i] / 1000.0), fontSize = 24.sp, fontWeight = FontWeight.Medium, fontFamily = FontFamily.Monospace)
                    Text(" ms dwell", color = Dim, fontSize = 13.sp, modifier = Modifier.padding(bottom = 3.dp))
                    Spacer(Modifier.width(14.dp))
                    Text(if (co.chargeUs[i] == 0) "-" else "%.2f".format(co.chargeUs[i] / 1000.0), fontSize = 18.sp, fontFamily = FontFamily.Monospace)
                    Text(" ms to charge", color = Dim, fontSize = 13.sp, modifier = Modifier.padding(bottom = 2.dp))
                }
                Text(co.describe(i), fontSize = 13.sp,
                    color = if (co.adaptive && (co.atCeiling(i))) Amber else Color.Unspecified)
            }
            Text(
                "Fixed dwell at this battery voltage: %.2f ms. Charge time is how long each coil takes to reach the driver's current limit; ".format(co.fixedDwellUs / 1000.0) +
                    "the ECU stretches or shortens dwell, between 0.8 and 1.6 times the fixed value, to cover it. " +
                    "Which coil is which cylinder is not yet known.",
                color = Dim, fontSize = 12.sp,
            )
        }
    }
}

@Composable
private fun UpdateBar(version: String, onSkip: () -> Unit) {
    val uris = androidx.compose.ui.platform.LocalUriHandler.current
    Row(Modifier.fillMaxWidth().background(Panel).padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Version $version is out", fontSize = 13.sp, modifier = Modifier.weight(1f))
        TextButton(onClick = { uris.openUri(BuildInfo.LATEST_RELEASE) }) { Text("Get $version") }
        TextButton(onClick = onSkip) { Text("Skip $version", color = Dim) }
    }
}

@Composable
private fun ConnectionBar(ui: Ui, vm: DiagViewModel, onConnectBox: () -> Unit, onSettings: () -> Unit) {
    Surface(color = Panel, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val dot = when (ui.conn) {
                    Conn.CONNECTED -> Green
                    Conn.CONNECTING -> Amber
                    Conn.DISCONNECTED -> Dim
                }
                Box(Modifier.size(10.dp).clip(CircleShape).background(dot))
                Spacer(Modifier.width(10.dp))
                Text(ui.status, Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.Medium)
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (ui.conn == Conn.DISCONNECTED) {
                    Button(onClick = vm::connectUsb) { Text("Cable") }
                    Button(onClick = onConnectBox) { Text("Box") }
                } else {
                    OutlinedButton(onClick = vm::disconnect) { Text(if (ui.conn == Conn.CONNECTING) "Cancel" else "Disconnect") }
                }
                Spacer(Modifier.weight(1f))
                // Which ECU the app is set up for, always in view before Cable or Box is pressed. Amber
                // when it is not the 1.6M Ducati the app is built for. Tapping it opens Settings, as the gear does.
                Text(
                    ui.bike.label, fontSize = 13.sp, maxLines = 1,
                    color = if (ui.bike == m16.core.Bike.DUCATI_TWIN) Dim else Amber,
                    modifier = Modifier.clickable(onClickLabel = "Change the ECU in Settings", onClick = onSettings),
                )
                IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, contentDescription = "Settings", tint = Dim) }
            }
            ui.adapterWarning?.let {
                if (ui.conn != Conn.DISCONNECTED) {
                    Spacer(Modifier.height(6.dp))
                    Text(it, color = Amber, fontSize = 13.sp)
                }
            }
            ui.ecuWarning?.let {
                if (ui.conn != Conn.DISCONNECTED) {
                    Spacer(Modifier.height(6.dp))
                    Text(it, color = Red, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

// ----------------------------------------------------------------------- live

/** What a tile needs to draw its history and open the large graph: null on screens that have neither. */
private class Traces(val history: History, val tick: Int, val open: (Trace) -> Unit)

@Composable
private fun Tile(
    label: String, value: String, unit: String, modifier: Modifier = Modifier, sub: String? = null, big: Boolean = false,
    trace: Trace? = null, traces: Traces? = null,
) {
    val drawn = if (trace != null && traces != null) traces else null
    val tap = if (drawn != null) Modifier.clickable(onClickLabel = "Show $label over time") { drawn.open(trace!!) } else Modifier
    Card(modifier, colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp)) {
        Box(tap) {
            if (drawn != null) TileTrace(trace!!, drawn.history, drawn.tick, Modifier.matchParentSize())
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
                Text(label.uppercase(), color = Dim, fontSize = 12.sp, letterSpacing = 1.sp)
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(value, fontSize = if (big) 64.sp else 34.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
                    Spacer(Modifier.width(6.dp))
                    Text(unit, color = Dim, fontSize = if (big) 18.sp else 15.sp, modifier = Modifier.padding(bottom = if (big) 12.dp else 5.dp))
                }
                if (sub != null) Text(sub, color = Dim, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun LiveScreen(ui: Ui, live: History, onHold: () -> Unit, onTrace: (Trace) -> Unit) {
    val d: LiveData? = ui.live
    // Hold stops the traces along with the digits, on a copy, so what was on screen stays on screen.
    val shown = remember(ui.hold) { if (ui.hold) live.freeze() else live }
    val traces = Traces(shown, rememberTraceTick(running = !ui.hold), onTrace)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (d == null) {
            Hint(
                if (ui.conn == Conn.DISCONNECTED)
                    "Plug the K-line cable into the phone and the bike, clip it to the battery, then tap Cable. " +
                        "If the ECU does not answer straight away you will be asked to cycle the ignition.\n\n" +
                        "With a daughter box on the bike, switch the ignition on and tap Box."
                else "Waiting for the ECU"
            )
            return@Column
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (ui.hold) "Display held" else "Tap a reading to see it over time",
                Modifier.weight(1f), color = if (ui.hold) Amber else Dim, fontSize = 13.sp)
            OutlinedButton(onClick = onHold) { Text(if (ui.hold) "Resume" else "Hold") }
        }
        Tile("Engine speed", (d.rpm / 10 * 10).toString(), "rpm", Modifier.fillMaxWidth(), big = true,
            sub = if (d.engineTurning) "Engine turning" else "Engine stopped", trace = Trace.RPM, traces = traces)
        LinearProgressIndicator(
            progress = { (d.rpm / 11000f).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
            color = if (d.rpm > 9500) Red else Green, trackColor = Panel,
        )
        // Only while recording: that is when the GPS is running, and gear comes from road speed.
        if (ui.rec != null) Tile("Gear", ui.gear?.toString() ?: "–", "", Modifier.fillMaxWidth(),
            sub = if (ui.gear != null) "From engine speed and GPS speed, a second or two behind a change"
            else "No saying: needs GPS speed above 15 km/h and the clutch out")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Tile("Battery", "%.1f".format(d.batteryV), "V", Modifier.weight(1f), trace = Trace.BATTERY, traces = traces)
            Tile("Throttle", "%.2f".format(d.tpsVoltsApprox), "V", Modifier.weight(1f),
                sub = "%.1f°, raw %d".format(MapGrid.throttleDeg(d.tpsRaw), d.tpsRaw) + if (d.throttleAtStop) ", at a stop" else "",
                trace = Trace.THROTTLE, traces = traces)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Tile("Water", d.waterTempC.toString(), "°C", Modifier.weight(1f), sub = "${Scale.cToF(d.waterTempC)} °F", trace = Trace.WATER, traces = traces)
            Tile("Air", d.airTempC.toString(), "°C", Modifier.weight(1f), sub = "${Scale.cToF(d.airTempC)} °F", trace = Trace.AIR, traces = traces)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Tile("Injector", "%.2f".format(d.injectorMs), "ms", Modifier.weight(1f), sub = d.injectorVertMs?.let { "horizontal; vertical %.2f".format(it) } ?: ui.bike.injectorOf, trace = Trace.INJECTOR, traces = traces)
            Tile("Advance", "%.1f".format(d.advanceDeg), "°", Modifier.weight(1f), trace = Trace.ADVANCE, traces = traces)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Tile("Barometer", d.baroMmHg.toString(), "mmHg", Modifier.weight(1f),
                sub = ui.phoneBaro?.let { m16.core.BaroCheck.brief(d.baroMmHg, it) } ?: "${d.baroMbar} mbar", trace = Trace.BARO, traces = traces)
            Tile("Throttle offset", (d.tpsTrimRaw - 128).toString(), "", Modifier.weight(1f), sub = "raw ${d.tpsTrimRaw.hex2()}h, not the mixture screw")
        }
        if (d.wb1Volts != null || d.wb2Volts != null) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LambdaTile("Lambda 1", d.lambda1, d.wb1Volts, ui.wideband[0], Modifier.weight(1f), Trace.LAMBDA_1, traces)
            LambdaTile("Lambda 2", d.lambda2, d.wb2Volts, ui.wideband[1], Modifier.weight(1f), Trace.LAMBDA_2, traces)
        }
        Text(
            (if (ui.streaming) "ECU streaming %.1f frames/s" else "ECU polled %.1f times/s").format(ui.pollHz) +
                "   status byte %sh   crank sensor %s".format(d.fgstat.hex2(), if (d.crankSensorOk) "ok" else "not seen"),
            color = Dim, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 4.dp),
        )
        Text(
            "Throttle voltage is the ECU's 8-bit reading, so it moves in steps of about 20 mV. Use a meter for the idle TPS setting.",
            color = Dim, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

/** A wideband reading. Volts are always shown, since they are what was measured; lambda needs a calibration. */
@Composable
private fun LambdaTile(label: String, lambda: Double?, volts: Double?, calibration: String?, modifier: Modifier, trace: Trace, traces: Traces) {
    Tile(
        label, lambda?.let { "%.2f".format(it) } ?: "-", "λ", modifier,
        sub = when {
            volts == null -> "no reading"
            calibration == null -> "%.2f V, no calibration chosen".format(volts)
            lambda == null -> "%.2f V, outside the controller's range".format(volts)
            else -> "AFR %.1f, %.2f V".format(lambda * WidebandCal.AFR_STOICH, volts)
        },
        trace = if (lambda != null) trace else null, traces = traces,
    )
}

@Composable
private fun Hint(text: String) {
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Text(text, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp, lineHeight = 22.sp)
    }
}

// --------------------------------------------------------------------- record

@Composable
private fun RecordScreen(ui: Ui, vm: DiagViewModel, onRecord: () -> Unit, onShareFile: (LogFile, Boolean) -> Unit, onLoadChip: () -> Unit) {
    var deleting by remember { mutableStateOf<LogFile?>(null) }
    // A log on its way out of the app, and whether it is being saved (true) or shared (false).
    var leaving by remember { mutableStateOf<Pair<LogFile, Boolean>?>(null) }
    val on = ui.conn == Conn.CONNECTED
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val r = ui.rec
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        if (r != null) {
                            Text("%d:%02d".format(r.seconds / 60, r.seconds % 60), fontSize = 34.sp, fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace, color = Red)
                            Text("${r.rows} rows, %.1f per second".format(ui.pollHz) + if (ui.streaming) ", from the ECU's stream" else "", color = Dim, fontSize = 13.sp)
                        } else {
                            Text("Not recording", fontSize = 20.sp, fontWeight = FontWeight.Medium)
                            Text(if (on) "%.1f samples per second available".format(ui.pollHz) else "Connect first", color = Dim, fontSize = 13.sp)
                        }
                    }
                    Button(
                        onClick = onRecord, enabled = on || r != null,
                        colors = if (r != null) ButtonDefaults.buttonColors(containerColor = Color(0xFF2C3136), contentColor = Color.White)
                        else ButtonDefaults.buttonColors(),
                    ) { Text(if (r != null) "Stop" else "Record") }
                }
                if (r != null) Text(r.name, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Dim)
                ui.gps?.let { Text(it + (ui.gear?.let { g -> ", gear $g" } ?: ""), fontSize = 13.sp) }
                ui.notice?.let { Text(it, color = Amber, fontSize = 13.sp) }
            }
        }
        HeatMap(ui, vm::resetHeat, onLoadChip, vm::removeChip, vm::setPreset) { vm.showSurface(true) }
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp)) {
                Text("SAVED LOGS", color = Dim, fontSize = 12.sp, letterSpacing = 1.sp)
                if (ui.logs.isEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text("None yet", color = Dim)
                }
                ui.logs.forEachIndexed { i, f ->
                    if (i > 0) HorizontalDivider(Modifier.padding(vertical = 4.dp), color = Color(0xFF2C3136))
                    Spacer(Modifier.height(6.dp))
                    Text("${f.name}   ${f.sizeKb} kB", fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                    val busy = ui.rec?.name == f.name
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { vm.openTrack(f) }, enabled = !busy) { Text("Map") }
                        TextButton(onClick = { vm.pickCompare(f) }, enabled = !busy) {
                            Text(if (ui.compareFirst == f.name) "Cancel compare" else "Compare", color = if (ui.compareFirst == f.name) Amber else Color.Unspecified)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { leaving = f to false }, enabled = !busy) { Text("Share") }
                        if (android.os.Build.VERSION.SDK_INT >= 29)
                            TextButton(onClick = { leaving = f to true }, enabled = !busy) { Text("Save") }
                        TextButton(onClick = { deleting = f }, enabled = !busy) { Text("Delete") }
                    }
                }
            }
        }
        Text(
            "One row per ECU sample: engine speed, throttle and injector time are fresh in every row, advance in every other, " +
                "temperatures and battery about once a second. GPS speed and the phone's accelerometer are added while recording.",
            color = Dim, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
    leaving?.let { (f, saving) ->
        fun go(withPosition: Boolean) {
            leaving = null
            if (saving) vm.saveToDownloads(f, withPosition) else onShareFile(f, withPosition)
        }
        AlertDialog(
            onDismissRequest = { leaving = null },
            title = { Text(if (saving) "Save with position?" else "Share with position?") },
            text = {
                Text("A log records where the bike was, to the metre. That includes where the ride started. " +
                    "Without position the road map is lost. Road speed and everything from the ECU are kept.")
            },
            confirmButton = { TextButton(onClick = { go(false) }) { Text("Without position") } },
            dismissButton = { TextButton(onClick = { go(true) }) { Text("With position") } },
        )
    }
    deleting?.let { f ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this log?") },
            text = { Text(f.name) },
            confirmButton = { TextButton(onClick = { deleting = null; vm.deleteLog(f) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Keep") } },
        )
    }
}

private fun rpmLabel(cell: Int): String {
    val r = MapGrid.rpmAxis[cell]
    return if (r % 1000 == 0) (r / 1000).toString() else "%.1f".format(r / 1000.0)
}

private fun degLabel(cell: Int): String {
    val d = MapGrid.tpsAxisDeg(cell)
    return if (d >= 10) "%.0f".format(d) else "%.1f".format(d)
}

@Composable
private fun HeatMap(ui: Ui, onReset: () -> Unit, onLoadChip: () -> Unit, onRemoveChip: () -> Unit, onPreset: (Int) -> Unit, on3d: () -> Unit) {
    val heat = ui.heat
    val total = heat?.sum() ?: 0f
    val max = heat?.maxOrNull() ?: 0f
    val n = MapGrid.SIZE
    var overlay by rememberSaveable { mutableIntStateOf(0) }      // 0 time only, 1 fuel values, 2 spark values
    val tables = remember(ui.chip, ui.preset) { MapGrid.tables }
    val available = listOf(true, tables.hasFuel, tables.hasIgnition)
    if (!available[overlay]) overlay = 0
    val measurer = rememberTextMeasurer()
    val numberStyle = TextStyle(fontSize = 8.sp, color = Color.White)
    val numbers = remember(overlay, ui.chip, ui.preset) {
        if (overlay == 0) null else List(n * n) { i ->
            val text = if (overlay == 1) tables.fuel(i % n, i / n).toString() else "%.0f".format(tables.ignitionDeg(i % n, i / n))
            measurer.measure(text, numberStyle)
        }
    }
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("WHERE THE ENGINE RUNS", color = Dim, fontSize = 12.sp, letterSpacing = 1.sp)
                    Text(
                        if (total > 0) "%d:%02d of running time on the fuel map grid".format((total / 60).toInt(), (total % 60).toInt())
                        else "Fills in while the engine runs",
                        fontSize = 13.sp,
                    )
                }
                TextButton(onClick = on3d) { Text("3D") }
                TextButton(onClick = onReset, enabled = total > 0) { Text("Reset") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Time only", "Fuel map", "Spark map").forEachIndexed { i, label ->
                    FilterChip(selected = overlay == i, onClick = { overlay = i }, enabled = available[i],
                        label = { Text(label, fontSize = 12.sp) })
                }
            }
            // The app ships no chip data, so these two views have nothing to show until the rider's own image is in.
            if (!tables.hasFuel || !tables.hasIgnition) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        when {
                            ui.chip == null -> "Fuel map and Spark map show the numbers from your chip. They are off because no chip image is loaded."
                            !tables.hasFuel && !tables.hasIgnition -> "${ui.chip} gave the breakpoints, but its fuel and spark tables are not where this app looks."
                            !tables.hasFuel -> "${ui.chip}: the fuel table is not where this app looks."
                            else -> "${ui.chip}: the spark table is not where this app looks."
                        },
                        color = Dim, fontSize = 11.sp, modifier = Modifier.weight(1f),
                    )
                    if (ui.chip == null) TextButton(onClick = onLoadChip) { Text("Load image") }
                }
            }
            Row(Modifier.fillMaxWidth()) {
                Column(Modifier.width(30.dp)) {
                    for (row in n - 1 downTo 0) {
                        Box(Modifier.fillMaxWidth().height(18.dp), contentAlignment = Alignment.CenterEnd) {
                            Text(degLabel(row), color = Dim, fontSize = 9.sp, modifier = Modifier.padding(end = 4.dp))
                        }
                    }
                }
                Column(Modifier.weight(1f)) {
                    Canvas(Modifier.fillMaxWidth().height(18.dp * n)) {
                        val cw = size.width / n
                        val ch = size.height / n
                        val gap = 1.dp.toPx()
                        for (t in 0 until n) for (r in 0 until n) {
                            val v = heat?.get(t * n + r) ?: 0f
                            // square root so lightly used cells still show against the busiest one
                            val f = if (max > 0f) kotlin.math.sqrt(v / max) else 0f
                            val c = when {
                                v <= 0f -> Color(0xFF24282C)
                                f < 0.5f -> lerp(Color(0xFF2F4A63), Amber, f * 2)
                                else -> lerp(Amber, Red, (f - 0.5f) * 2)
                            }
                            val x = r * cw
                            val y = (n - 1 - t) * ch
                            drawRect(c, Offset(x + gap / 2, y + gap / 2), Size(cw - gap, ch - gap))
                            numbers?.get(t * n + r)?.let { layout ->
                                drawText(
                                    layout,
                                    color = if (v > 0f) Color.White else Color(0xFF8A939B),
                                    topLeft = Offset(x + (cw - layout.size.width) / 2, y + (ch - layout.size.height) / 2),
                                )
                            }
                        }
                        ui.cell?.let { cell ->
                            val x = (cell % n) * cw
                            val y = (n - 1 - cell / n) * ch
                            drawRect(Color.White, Offset(x, y), Size(cw, ch), style = Stroke(2.dp.toPx()))
                        }
                    }
                    Row(Modifier.fillMaxWidth()) {
                        for (r in 0 until n) {
                            Text(if (r % 2 == 0) rpmLabel(r) else "", Modifier.weight(1f), color = Dim, fontSize = 9.sp,
                                textAlign = TextAlign.Center, maxLines = 1)
                        }
                    }
                }
            }
            Text(
                "Across: rpm x 1000.  Up: throttle opening in degrees.  White box: where it is now." + when (overlay) {
                    1 -> "  Numbers: fuel map, raw table units."
                    2 -> "  Numbers: spark advance, degrees. The spark map has its own breakpoints, which can sit slightly off this grid."
                    else -> ""
                },
                color = Dim, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp),
            )
            if (heat != null && total > 0) {
                Spacer(Modifier.height(8.dp))
                Text("MOST USED CELLS", color = Dim, fontSize = 12.sp, letterSpacing = 1.sp)
                heat.withIndex().filter { it.value > 0f }.sortedByDescending { it.value }.take(6).forEach { (i, v) ->
                    Text(
                        "%5d rpm  %5s°   %4.1f%%".format(MapGrid.rpmAxis[i % n], degLabel(i / n), 100 * v / total),
                        fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                    )
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Color(0xFF2C3136))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (ui.chip != null) "Grid from ${ui.chip}" else "Grid: ${tables.label} breakpoints", fontSize = 13.sp)
                    Text(
                        if (ui.chip != null) "Read from the chip image on this phone."
                        else "Load an EPROM image (.bin) of the chip in the ECU to use its exact breakpoints and show its fuel and spark values.",
                        color = Dim, fontSize = 11.sp,
                    )
                    if (ui.chip == null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ui.bike.presets.forEachIndexed { i, p ->
                            FilterChip(selected = ui.preset == i, onClick = { onPreset(i) }, label = { Text(p.label, fontSize = 12.sp) })
                        }
                    }
                }
                if (ui.chip != null) TextButton(onClick = onRemoveChip) { Text("Remove") }
                else TextButton(onClick = onLoadChip) { Text("Load image") }
            }
        }
    }
}

// --------------------------------------------------------------------- faults

@Composable
private fun FaultScreen(ui: Ui, vm: DiagViewModel) {
    var confirmClear by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val f = ui.faults
        if (f == null) {
            Hint("Faults are read when the app connects.")
            return@Column
        }
        FaultList("Present now", f.current, "No faults present")
        FaultList("Stored in the ECU", f.stored, "No stored faults")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val on = ui.conn == Conn.CONNECTED
            OutlinedButton(onClick = vm::readFaults, enabled = on) { Text("Read again") }
            Button(onClick = { confirmClear = true }, enabled = on && f.stored.isNotEmpty()) { Text("Clear stored") }
        }
        Text(
            "The ECU ignores a single bad reading and logs a fault on the second. Clearing needs the engine stopped and briefly resets the ECU.",
            color = Dim, fontSize = 12.sp,
        )
        ui.live?.let { d ->
            val agrees = ui.phoneBaro?.let { m16.core.BaroCheck.agrees(d.baroMmHg, it) }
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp)) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("CHECKED AGAINST THE PHONE", color = Dim, fontSize = 12.sp, letterSpacing = 1.sp)
                    Text(
                        m16.core.BaroCheck.verdict(d.baroMmHg, ui.phoneBaro, ui.hasPhoneBaro),
                        fontSize = 14.sp, color = if (agrees == false) Amber else Color.Unspecified,
                    )
                    if (agrees == false) Text(
                        "Compare with the bike standing still. A phone in the airflow reads high.",
                        color = Dim, fontSize = 12.sp,
                    )
                }
            }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear stored faults?") },
            text = { Text("This erases the fault memory in the ECU. The engine must be stopped.") },
            confirmButton = { TextButton(onClick = { confirmClear = false; vm.runTest(ActuatorTest.CLEAR_ERRORS) }) { Text("Clear") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Keep") } },
        )
    }
}

@Composable
private fun FaultList(title: String, faults: List<Fault>, empty: String) {
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Text(title.uppercase(), color = Dim, fontSize = 12.sp, letterSpacing = 1.sp)
            Spacer(Modifier.height(6.dp))
            if (faults.isEmpty()) {
                Text(empty, color = Green, fontSize = 16.sp)
            } else {
                faults.forEachIndexed { i, fault ->
                    if (i > 0) HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Color(0xFF2C3136))
                    Text(fault.name, fontSize = 17.sp, fontWeight = FontWeight.Medium, color = Amber)
                    if (fault.detail.isNotEmpty()) Text(fault.detail, color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------- tests

@Composable
private fun TestScreen(ui: Ui, vm: DiagViewModel) {
    var pending by remember { mutableStateOf<ActuatorTest?>(null) }
    val on = ui.conn == Conn.CONNECTED
    val turning = ui.live?.engineTurning == true
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Throttle setup", fontSize = 17.sp, fontWeight = FontWeight.Medium)
                        Text("Closed-throttle baseline, idle position, and a sweep test for a worn sensor.", color = Dim, fontSize = 13.sp)
                    }
                    Spacer(Modifier.width(10.dp))
                    Button(
                        onClick = { vm.showThrottle(true) }, enabled = on,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2C3136), contentColor = Color.White),
                    ) { Text("Open") }
                }
            }
        }
        ui.screw?.let { sc ->
            item {
                val rpm = ui.live?.rpm ?: 0
                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text("Mixture screw", fontSize = 17.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                            Text((sc.position - 128).let { if (it > 0) "+$it" else it.toString() }, fontSize = 28.sp, fontWeight = FontWeight.Medium,
                                color = if (sc.inUse && sc.allowedByChip) Color.Unspecified else Dim)
                        }
                        Text("Position from the middle, on a scale of 128 either way. Minus is richer.", color = Dim, fontSize = 12.sp)
                        Text(sc.describe(rpm), fontSize = 14.sp, color = if (sc.inUse && sc.allowedByChip) Color.Unspecified else Amber)
                    }
                }
            }
        }
        ui.coils?.let { co -> item { CoilCard(co) } }
        item {
            Hint(
                "Actuator tests only run with the engine stopped. The ECU shuts its outputs down for the test and resets itself afterwards, " +
                    "so expect the fuel pump to prime again when a test ends."
            )
        }
        items(ActuatorTest.entries.filter { it != ActuatorTest.CLEAR_ERRORS }) { t ->
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(t.title, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                        Text(t.what, color = Dim, fontSize = 13.sp)
                    }
                    Spacer(Modifier.width(10.dp))
                    Button(
                        onClick = { pending = t }, enabled = on && !turning,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2C3136), contentColor = Color.White),
                    ) { Text("Run") }
                }
            }
        }
        if (on && turning) item { Text("Engine is turning. Stop it to enable the tests.", color = Amber, fontSize = 14.sp) }
        item { WidebandCard(ui, vm) }
    }
    pending?.let { t ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(t.title) },
            text = { Text(t.what + "\n\nEngine stopped, bike in neutral, nobody touching the ignition leads.") },
            confirmButton = { TextButton(onClick = { pending = null; vm.runTest(t) }) { Text("Run test") } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Back") } },
        )
    }
}

@Composable
private fun TestDialog(t: TestUi, vm: DiagViewModel) {
    AlertDialog(
        onDismissRequest = { if (t.finished) vm.dismissTest() },
        title = { Text(t.test.title) },
        text = { Text(t.message) },
        confirmButton = {
            if (t.finished) TextButton(onClick = vm::dismissTest) { Text("OK") }
            else TextButton(onClick = vm::cancelTest) { Text("Stop test") }
        },
    )
}

// ------------------------------------------------------------------------ log

@Composable
private fun LogScreen(ui: Ui, vm: DiagViewModel, onShare: () -> Unit) {
    var lines by remember { mutableStateOf(vm.logSnapshot()) }
    LaunchedEffect(Unit) {
        while (true) {
            lines = vm.logSnapshot()
            delay(500)
        }
    }
    val state = rememberLazyListState()
    LaunchedEffect(lines.size) { if (lines.isNotEmpty()) state.scrollToItem(lines.size - 1) }
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Info("Adapter", ui.adapter ?: "none")
                Info("Bike", ui.bike.label)
                Info("ECU part number", ui.partNo ?: "not read")
                Info("Wake-up code", ui.wakeCode ?: "not seen")
                Info("Line echo", when (ui.echo) { true -> "yes (single-wire K-line)"; false -> "no"; null -> "unknown" })
                Info("App version", BuildInfo.VERSION)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onShare) { Text("Share log") }
            OutlinedButton(onClick = { vm.clearLog(); lines = emptyList() }) { Text("Clear") }
        }
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)).background(Color(0xFF0C0D0F)), state = state, contentPadding = PaddingValues(10.dp)) {
            items(lines) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp, color = Color(0xFFC9D1D9)) }
        }
    }
}

/**
 * The things that are set once and left: which ECU the app is talking to, and the app's own
 * version and updates. Opened from the gear in the connection bar; the Log tab keeps what
 * describes the connection.
 */
@Composable
private fun SettingsScreen(ui: Ui, vm: DiagViewModel, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
    Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Settings", Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.Medium)
        TextButton(onClick = onClose) { Text("Close") }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("ECU", fontSize = 17.sp, fontWeight = FontWeight.Medium)
                Text(
                    "This app is built and tested on the 1.6M Ducatis. The others are here for anyone who wants to try them: " +
                        "the ECU gives the same answers at power-on whatever it is bolted to, so it has to be told.",
                    color = Dim, fontSize = 13.sp,
                )
                val locked = ui.conn != Conn.DISCONNECTED
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    m16.core.Bike.entries.forEach { b ->
                        FilterChip(selected = ui.bike == b, enabled = !locked || ui.bike == b, onClick = { if (!locked) vm.setBike(b) },
                            label = { Text(b.label, fontSize = 13.sp) })
                    }
                }
                Text(ui.bike.detail.replaceFirstChar { it.uppercase() } + ".", fontSize = 13.sp)
                if (locked) Text("Disconnect to change it.", color = Dim, fontSize = 12.sp)
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Gear", fontSize = 17.sp, fontWeight = FontWeight.Medium)
                Text(
                    "The ECU does not know the gear. While recording, the app works it out from engine speed and GPS speed, " +
                        "shows it on Live and writes it to the log. It learns the bike's gearing from the riding.",
                    color = Dim, fontSize = 13.sp,
                )
                val teeth = ui.sprockets
                val box = ui.bike.gearboxes.getOrNull(ui.preset)
                if (teeth != null && box != null) {
                    Text("Starting point: the ${box.name} gearbox, from the model picked on the Record tab, with these sprockets.", fontSize = 13.sp)
                    Stepper("Front sprocket", teeth.first, SPROCKET_FRONT) { vm.setSprockets(it, teeth.second) }
                    Stepper("Rear sprocket", teeth.second, SPROCKET_REAR) { vm.setSprockets(teeth.first, it) }
                } else {
                    Text("No gearbox is on file for this bike, so there is nothing to set: gears are numbered from the lowest one seen, " +
                        "and kept for next time once a ride has used all six.", fontSize = 13.sp)
                }
                val learned = ui.gearsLearned
                if (learned != null) {
                    Text("Learned, rpm per km/h: " + learned.mapIndexed { i, r -> "${i + 1}: %.1f".format(r) }.joinToString("   "), fontSize = 13.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Changing a sprocket forgets this.", color = Dim, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = vm::forgetGears) { Text("Forget") }
                    }
                } else Text("Nothing learned yet.", color = Dim, fontSize = 12.sp)
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("App", fontSize = 17.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                Info("Version", BuildInfo.VERSION)
                val uris = androidx.compose.ui.platform.LocalUriHandler.current
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Updates", color = Dim, fontSize = 13.sp, modifier = Modifier.width(130.dp))
                    val check = ui.updateCheck
                    val newer = (check as? UpdateCheck.Available)?.version ?: ui.update
                    when {
                        check == UpdateCheck.Checking -> Text("Checking…", fontSize = 13.sp, color = Dim)
                        newer != null -> {
                            Text("$newer is out", fontSize = 13.sp, color = Amber, modifier = Modifier.weight(1f, fill = false))
                            TextButton(onClick = { uris.openUri(BuildInfo.LATEST_RELEASE) }) { Text("Get $newer") }
                        }
                        check == UpdateCheck.UpToDate -> Text("Up to date", fontSize = 13.sp, color = Green)
                        check is UpdateCheck.Failed -> Text(check.why.replaceFirstChar { it.uppercase() }, fontSize = 13.sp, color = Dim,
                            modifier = Modifier.weight(1f, fill = false))
                    }
                    if (check != UpdateCheck.Checking && newer == null) {
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = vm::checkForUpdateNow) { Text("Check for updates") }
                    }
                }
                Row {
                    Text("Source", color = Dim, fontSize = 13.sp, modifier = Modifier.width(130.dp))
                    Text(BuildInfo.REPO.removePrefix("https://"), fontSize = 13.sp, color = Red,
                        textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline,
                        modifier = Modifier.clickable(onClickLabel = "Open the source repository") { uris.openUri(BuildInfo.REPO) })
                }
            }
        }
    }
    }
    }
}

@Composable
private fun Stepper(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Dim, fontSize = 13.sp, modifier = Modifier.width(130.dp))
        OutlinedButton(onClick = { onChange(value - 1) }, enabled = value > range.first, contentPadding = PaddingValues(horizontal = 14.dp)) { Text("−") }
        Text("$value", fontSize = 16.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(horizontal = 14.dp))
        OutlinedButton(onClick = { onChange(value + 1) }, enabled = value < range.last, contentPadding = PaddingValues(horizontal = 14.dp)) { Text("+") }
        Text("teeth", color = Dim, fontSize = 13.sp, modifier = Modifier.padding(start = 10.dp))
    }
}

@Composable
private fun Info(k: String, v: String) {
    Row {
        Text(k, color = Dim, fontSize = 13.sp, modifier = Modifier.width(130.dp))
        Text(v, fontSize = 13.sp)
    }
}

// ------------------------------------------------------------------- wideband

/** Which controller is on each of the daughter box's two wideband inputs. */
@Composable
private fun WidebandCard(ui: Ui, vm: DiagViewModel) {
    var custom by remember { mutableStateOf<Int?>(null) }
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Wideband", fontSize = 17.sp, fontWeight = FontWeight.Medium)
            Text(
                "For a daughter box with a wideband controller wired to it. The readings are logged beside the ECU's; " +
                    "nothing is sent to the ECU. Lambda only shows for an input with a controller chosen.",
                color = Dim, fontSize = 13.sp,
            )
            for (ch in 0..1) {
                Text("Input ${ch + 1}: ${ui.wideband[ch] ?: "off"}", fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { vm.setWidebandPreset(ch, null) }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("Off", fontSize = 13.sp) }
                    WidebandCal.PRESETS.forEachIndexed { i, p ->
                        OutlinedButton(onClick = { vm.setWidebandPreset(ch, i) }, contentPadding = PaddingValues(horizontal = 10.dp)) {
                            Text(p.label.substringBefore(','), fontSize = 13.sp, maxLines = 1)
                        }
                    }
                    OutlinedButton(onClick = { custom = ch }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("Other", fontSize = 13.sp) }
                }
            }
        }
    }
    custom?.let { ch ->
        var v1 by remember { mutableStateOf("0") }
        var l1 by remember { mutableStateOf("") }
        var v2 by remember { mutableStateOf("5") }
        var l2 by remember { mutableStateOf("") }
        val numbers = listOf(v1, l1, v2, l2).map { it.replace(',', '.').toDoubleOrNull() }
        AlertDialog(
            onDismissRequest = { custom = null },
            title = { Text("Wideband input ${ch + 1}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Two points on the controller's analogue output, from its manual. Lambda, not AFR: divide a petrol AFR by 14.7.", fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(v1, { v1 = it }, Modifier.weight(1f), label = { Text("Volts") }, singleLine = true)
                        OutlinedTextField(l1, { l1 = it }, Modifier.weight(1f), label = { Text("Lambda") }, singleLine = true)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(v2, { v2 = it }, Modifier.weight(1f), label = { Text("Volts") }, singleLine = true)
                        OutlinedTextField(l2, { l2 = it }, Modifier.weight(1f), label = { Text("Lambda") }, singleLine = true)
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = numbers.none { it == null }, onClick = {
                    vm.setWidebandCustom(ch, numbers[0]!!, numbers[1]!!, numbers[2]!!, numbers[3]!!)
                    custom = null
                }) { Text("Use") }
            },
            dismissButton = { TextButton(onClick = { custom = null }) { Text("Back") } },
        )
    }
}
