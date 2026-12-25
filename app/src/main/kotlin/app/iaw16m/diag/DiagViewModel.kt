package app.iaw16m.diag

import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ContentValues
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import com.hoho.android.usbserial.driver.FtdiSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialProber
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import m16.core.ActuatorTest
import m16.core.Bike
import m16.core.CellDiff
import m16.core.CellMeans
import m16.core.CellUsage
import m16.core.ChipImage
import m16.core.CsvLog
import m16.core.LogCompare
import m16.core.MapGrid
import m16.core.MapTables
import m16.core.PhoneData
import m16.core.BoxChannel
import m16.core.BoxSession
import m16.core.CableSession
import m16.core.EcuException
import m16.core.EcuSession
import m16.core.CoilReadout
import m16.core.FaultReport
import m16.core.History
import m16.core.LinkLostException
import m16.core.LiveData
import m16.core.MixtureScrew
import m16.core.Track
import m16.core.TrackPoint
import m16.core.TestOutcome
import m16.core.Throttle
import m16.core.TpsSweep
import m16.core.TpsSweepResult
import m16.core.Transport
import m16.core.Updates
import m16.core.WidebandCal
import m16.core.hex
import java.io.BufferedWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

enum class Conn { DISCONNECTED, CONNECTING, CONNECTED }

data class TestUi(val test: ActuatorTest, val message: String, val finished: Boolean)

data class RecUi(val name: String, val rows: Int, val seconds: Int)

data class TrackUi(val name: String, val points: List<TrackPoint>)

data class CompareUi(val first: String, val second: String, val diff: CellDiff, val waterFirst: Double?, val waterSecond: Double?)

data class LogFile(val file: File, val name: String, val sizeKb: Long)

data class Ui(
    val conn: Conn = Conn.DISCONNECTED,
    val status: String = "Not connected",
    val adapter: String? = null,
    val adapterWarning: String? = null,
    /** Set when the ECU's part number says it is not the kind of ECU the app is set up for. */
    val ecuWarning: String? = null,
    val live: LiveData? = null,
    val pollHz: Double = 0.0,
    /** Samples are coming from the ECU's own stream rather than from requests. */
    val streaming: Boolean = false,
    val faults: FaultReport? = null,
    val partNo: String? = null,
    val wakeCode: String? = null,
    val echo: Boolean? = null,
    val test: TestUi? = null,
    val hold: Boolean = false,
    val rec: RecUi? = null,
    val gps: String? = null,
    /** The phone's own barometer in mmHg, null when it has none or has not reported yet. */
    val phoneBaro: Double? = null,
    /** The mixture screw, only when the chip in the ECU carries the screw readout patch. */
    val screw: MixtureScrew? = null,
    /** Coil dwell and charge times, only when the chip carries the coil readout. */
    val coils: CoilReadout? = null,
    val hasPhoneBaro: Boolean = false,
    val notice: String? = null,
    val heat: FloatArray? = null,
    val cell: Int? = null,
    val logs: List<LogFile> = emptyList(),
    val track: TrackUi? = null,
    /** File name of the chip image the map grid was read from, if one is loaded. */
    val chip: String? = null,
    /** Which built-in grid is in use when no chip image is loaded: an index into the bike's presets. */
    val preset: Int = 0,
    /** Which bike the ECU is on. Nothing the ECU sends says, so it is a setting. */
    val bike: Bike = Bike.DUCATI_TWIN,
    /** While recording: the gear worked out from engine speed and GPS speed, or null when there is no saying. */
    val gear: Int? = null,
    /** Front and rear sprocket teeth, for bikes whose gearbox the app knows. Null where the gears are only learned. */
    val sprockets: Pair<Int, Int>? = null,
    /** Engine speed per km/h in each gear as learned from riding, first gear first. Null until some has been. */
    val gearsLearned: List<Double>? = null,
    /** Mean injector time (ms) and spark advance (degrees) measured in each cell; NaN where not visited. */
    val injMeans: FloatArray? = null,
    val advMeans: FloatArray? = null,
    val surface: Boolean = false,
    /** Name of the log picked first for a comparison, waiting for the second. */
    val compareFirst: String? = null,
    val compare: CompareUi? = null,
    val throttle: Boolean = false,
    val sweeping: Boolean = false,
    /** Index into Throttle.idleTargets: which bike's idle figure the throttle screen checks against. */
    val idleModel: Int = 0,
    val sweep: TpsSweepResult? = null,
    /** A released version later than this one, when there is one and it has not been waved away. */
    val update: String? = null,
    /** The answer to the last "Check for updates" tap: null before one, while it runs, or once it is stale. */
    val updateCheck: UpdateCheck? = null,
    /** True when the session runs through the daughter box and not the cable. */
    val viaBox: Boolean = false,
    /** What each of the box's two wideband inputs is set to: a calibration's name, or null for off. */
    val wideband: List<String?> = listOf(null, null),
    /** Mean lambda measured in each cell by each wideband; NaN where not visited. */
    val lam1Means: FloatArray? = null,
    val lam2Means: FloatArray? = null,
)

/** What the Log tab's "Check for updates" button found. */
sealed class UpdateCheck {
    data object Checking : UpdateCheck()
    data object UpToDate : UpdateCheck()
    data class Available(val version: String) : UpdateCheck()
    data class Failed(val why: String) : UpdateCheck()
}

class DiagViewModel(app: Application) : AndroidViewModel(app) {
    private val _ui = MutableStateFlow(Ui())
    val ui: StateFlow<Ui> = _ui

    private sealed interface Cmd {
        data object ReadFaults : Cmd
        data class Run(val test: ActuatorTest) : Cmd
        data object Calibrate : Cmd
    }

    private val commands = LinkedBlockingQueue<Cmd>()
    private var worker: Thread? = null
    @Volatile private var stop = false
    @Volatile private var cancelTest = false
    // True while talking to a real cable. Only the tests ever connect to anything else.
    @Volatile private var usbSession = false
    private var testPositions: ((rpm: Int, dtSeconds: Double) -> PhoneData)? = null

    private class Rec(val file: File, val out: BufferedWriter, val t0: Long) {
        var rows = 0
        var lastFlush = t0
        var lastRow = t0
        val screen = m16.core.ScreenOffTally()
        var gears: m16.core.GearTracker? = null
    }

    // Everything the init block below touches has to be declared above it: Kotlin runs
    // property initialisers and init blocks in the order they appear in the file.
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val recLock = Any()
    private var rec: Rec? = null
    private val sensors = PhoneSensors(app)
    /** The last few minutes of every reading, for the traces behind the Live tiles. Kept whether or not a ride is being recorded. */
    val history = History()
    private val usage = CellUsage()
    private val injMeans = CellMeans()
    private val advMeans = CellMeans()
    private val lam1Means = CellMeans()
    private val lam2Means = CellMeans()
    @Volatile private var sweep: TpsSweep? = null

    private val logLines = ArrayDeque<String>()
    private val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private val permissionAction = "app.iaw16m.diag.USB_PERMISSION"
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                permissionAction ->
                    if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) connectUsb()
                    else setStatus("USB permission denied")
                Intent.ACTION_SCREEN_OFF, Intent.ACTION_SCREEN_ON -> {
                    val off = i.action == Intent.ACTION_SCREEN_OFF
                    val recording = synchronized(recLock) { rec?.also { it.screen.screen(off, System.nanoTime()) } != null }
                    if (recording) log(if (off) "Screen off, recording continues" else "Screen on")
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED ->
                    if (_ui.value.conn != Conn.DISCONNECTED && usbSession) {
                        log("USB device detached")
                        disconnect()
                    }
            }
        }
    }

    init {
        val f = IntentFilter(permissionAction).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(app, receiver, f, ContextCompat.RECEIVER_NOT_EXPORTED)
        log("16M Diag ${BuildInfo.VERSION}")
        _ui.update { it.copy(hasPhoneBaro = sensors.hasBarometer, wideband = calibrations().map { c -> c?.label }) }
        LogService.onNote = { note -> log(note); _ui.update { it.copy(notice = note) } }
        refreshLogs()
        restoreChip()
    }

    override fun onCleared() {
        stopRecording()
        LogService.onNote = null
        disconnect()
        runCatching { getApplication<Application>().unregisterReceiver(receiver) }
    }

    // -------------------------------------------------------------------- log

    fun log(line: String) {
        synchronized(logLines) {
            logLines.addLast("${stamp.format(Date())}  $line")
            while (logLines.size > 1500) logLines.removeFirst()
        }
    }

    /**
     * Asks GitHub, at most once a day, what the latest release is. The request carries nothing
     * about the phone, the bike or the logs. No network, no release yet, or an answer that makes
     * no sense all end the same way: nothing is shown and the next try is tomorrow.
     */
    fun checkForUpdate(now: Long = System.currentTimeMillis()) {
        showUpdate(prefs.getString("updateSeen", null))
        val last = prefs.getLong("updateChecked", 0L)
        if (now - last in 0 until Updates.CHECK_EVERY_MS) return
        Thread({
            val json = (fetchLatest() as? Fetched.Ok)?.json ?: return@Thread   // offline or refused: try again next launch
            prefs.edit().putLong("updateChecked", now).apply()
            noteLatest(json)
        }, "update-check").apply { isDaemon = true }.start()
    }

    /**
     * The Log tab's button: ask now, whatever the daily timer says, and answer in place. A version
     * skipped from the bar is still reported, since tapping the button is asking.
     */
    fun checkForUpdateNow() {
        if (_ui.value.updateCheck == UpdateCheck.Checking) return
        _ui.update { it.copy(updateCheck = UpdateCheck.Checking) }
        Thread({ answerCheck(fetchLatest()) }, "update-check-now").apply { isDaemon = true }.start()
    }

    @VisibleForTesting
    internal fun answerCheck(got: Fetched, now: Long = System.currentTimeMillis()) {
        val result = when (got) {
            is Fetched.Ok -> {
                prefs.edit().putLong("updateChecked", now).apply()
                noteLatest(got.json)
                Updates.newerIn(got.json, BuildInfo.VERSION)?.let { UpdateCheck.Available(it) } ?: UpdateCheck.UpToDate
            }
            is Fetched.Failed -> UpdateCheck.Failed(got.why)
        }
        if (result is UpdateCheck.Failed) log("Update check: ${result.why}")
        _ui.update { it.copy(updateCheck = result) }
    }

    /** One request for GitHub's latest release. No release yet comes back as an empty answer, not a failure. */
    private fun fetchLatest(): Fetched = runCatching {
        val c = java.net.URL(BuildInfo.LATEST_RELEASE_API).openConnection() as java.net.HttpURLConnection
        try {
            c.connectTimeout = 8_000
            c.readTimeout = 8_000
            c.instanceFollowRedirects = false
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("User-Agent", "app.iaw16m.diag/${BuildInfo.VERSION}")
            when (val code = c.responseCode) {
                200 -> Fetched.Ok(c.inputStream.use { String(it.readNBytesCompat(200_000), Charsets.UTF_8) })
                404 -> Fetched.Ok("")
                403, 429 -> Fetched.Failed("GitHub is refusing for now (too many checks from this network); try again in an hour")
                else -> Fetched.Failed("GitHub answered $code")
            }
        } finally { c.disconnect() }
    }.getOrElse { Fetched.Failed("couldn't reach GitHub") }

    internal sealed class Fetched {
        data class Ok(val json: String) : Fetched()
        data class Failed(val why: String) : Fetched()
    }

    @VisibleForTesting
    fun noteLatest(json: String) {
        val newer = Updates.newerIn(json, BuildInfo.VERSION)
        prefs.edit().apply { if (newer == null) remove("updateSeen") else putString("updateSeen", newer) }.apply()
        if (newer != null) log("Version $newer has been released: ${BuildInfo.LATEST_RELEASE}")
        showUpdate(newer)
    }

    private fun showUpdate(seen: String?) {
        val show = seen?.takeIf { Updates.isNewer(it, BuildInfo.VERSION) && it != prefs.getString("updateSkipped", null) }
        _ui.update { it.copy(update = show) }
    }

    /** Stop mentioning this particular version. A later one will be mentioned again. */
    fun skipUpdate() {
        _ui.value.update?.let { prefs.edit().putString("updateSkipped", it).apply() }
        _ui.update { it.copy(update = null) }
    }

    fun logSnapshot(): List<String> = synchronized(logLines) { logLines.toList() }
    fun clearLog() = synchronized(logLines) { logLines.clear() }

    private fun setStatus(s: String) {
        log(s)
        _ui.update { it.copy(status = s) }
    }

    // ---------------------------------------------------------------- connect

    fun connectUsb() {
        if (_ui.value.conn != Conn.DISCONNECTED) return
        val app = getApplication<Application>()
        val mgr = app.getSystemService(Context.USB_SERVICE) as UsbManager
        val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(mgr)
        if (drivers.isEmpty()) {
            setStatus("No USB serial adapter found. Plug the K-line cable into the phone first.")
            return
        }
        val driver = drivers.firstOrNull { it is FtdiSerialDriver } ?: drivers.first()
        if (!mgr.hasPermission(driver.device)) {
            setStatus("Waiting for USB permission")
            val pi = PendingIntent.getBroadcast(
                app, 0, Intent(permissionAction).setPackage(app.packageName),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            mgr.requestPermission(driver.device, pi)
            return
        }
        val connection = mgr.openDevice(driver.device)
        if (connection == null) {
            setStatus("Could not open the USB adapter")
            return
        }
        val transport = try {
            UsbTransport(driver, connection) { err -> log("USB error: $err") }
        } catch (e: Exception) {
            setStatus("Could not open the adapter's serial port: ${e.message}")
            return
        }
        val warning = if (transport.isFtdi) null
        else "This adapter is not FTDI-based. Many non-FTDI chips cannot produce 7812 baud, so it may connect and then return garbage."
        testPositions = null
        start(CableSession(transport, ::log), usb = true, warning = warning)
    }

    /**
     * Looks for a daughter box over Bluetooth and starts a session through it. [open] does the
     * looking, off the main thread, and may take a while: the first time, the phone asks for the
     * passkey written on the box.
     */
    fun connectBox(open: (status: (String) -> Unit, cancelled: () -> Boolean) -> BoxChannel) {
        if (_ui.value.conn != Conn.DISCONNECTED) return
        stop = false
        _ui.update { it.copy(conn = Conn.CONNECTING, status = "Looking for a box", adapter = null, adapterWarning = null) }
        log("Looking for a daughter box")
        thread(name = "box-open") {
            val channel = try {
                open({ s -> setStatus(s) }, { stop })
            } catch (e: Exception) {
                val why = if (stop) "Not connected" else (e.message ?: e.javaClass.simpleName)
                log(why)
                _ui.update { it.copy(conn = Conn.DISCONNECTED, status = why) }
                return@thread
            }
            if (stop) {
                runCatching { channel.close() }
                _ui.update { it.copy(conn = Conn.DISCONNECTED, status = "Not connected") }
                return@thread
            }
            testPositions = null
            // If the radio link drops mid-session, the same way in is tried again: a recording carries on with a gap.
            start(BoxSession(channel, ::log, ::calibrations) { status, cancelled -> open(status, cancelled) }, usb = false, warning = null)
        }
    }

    /** The Bluetooth way in, for the screen's Box button. */
    fun connectBluetoothBox() {
        val app = getApplication<Application>()
        connectBox { status, cancelled ->
            BleBoxChannel.find(app, prefs.getString("boxAddress", null), ::log,
                { address -> prefs.edit().putString("boxAddress", address).apply() }, status, cancelled)
        }
    }

    // --------------------------------------------------------------- wideband

    /** The calibration chosen for each of the box's two wideband inputs, null for one that is off. */
    fun calibrations(): List<WidebandCal?> = (0..1).map { parseWideband(prefs.getString("wideband$it", null)) }

    private fun parseWideband(spec: String?): WidebandCal? = when {
        spec == null || spec == "off" -> null
        spec.startsWith("preset:") -> WidebandCal.PRESETS.getOrNull(spec.substring(7).toIntOrNull() ?: -1)
        spec.startsWith("custom:") -> spec.substring(7).split(",").mapNotNull { it.toDoubleOrNull() }
            .takeIf { it.size == 4 && it[0] != it[2] }?.let { WidebandCal.custom(it[0], it[1], it[2], it[3]) }
        else -> null
    }

    /** [preset] is an index into WidebandCal.PRESETS, or null to switch the input off. */
    fun setWidebandPreset(channel: Int, preset: Int?) = saveWideband(channel, if (preset == null) "off" else "preset:$preset")

    /** A controller that is not in the list: two points on its line, volts and lambda. */
    fun setWidebandCustom(channel: Int, v1: Double, lambda1: Double, v2: Double, lambda2: Double) {
        if (v1 == v2 || lambda1 <= 0 || lambda2 <= 0) {
            _ui.update { it.copy(notice = "That calibration was not kept: the two voltages must differ and lambda must be above zero.") }
            return
        }
        saveWideband(channel, "custom:$v1,$lambda1,$v2,$lambda2")
    }

    private fun saveWideband(channel: Int, spec: String) {
        prefs.edit().putString("wideband$channel", spec).apply()
        _ui.update { it.copy(wideband = calibrations().map { c -> c?.label }) }
        if (_ui.value.conn == Conn.CONNECTED) commands.offer(Cmd.Calibrate)
    }

    /**
     * For the automated tests only: runs a session over any transport, such as a simulated ECU,
     * optionally with made-up GPS positions. Nothing in the app's screens leads here.
     */
    @VisibleForTesting
    internal fun connectForTest(transport: Transport, positions: ((rpm: Int, dtSeconds: Double) -> PhoneData)? = null) {
        if (_ui.value.conn != Conn.DISCONNECTED) return
        testPositions = positions
        start(CableSession(transport, ::log), usb = false, warning = null)
    }

    /** For the automated tests only: a session through a daughter box reached some other way than Bluetooth. */
    @VisibleForTesting
    internal fun connectBoxForTest(channel: BoxChannel, positions: ((rpm: Int, dtSeconds: Double) -> PhoneData)? = null) {
        if (_ui.value.conn != Conn.DISCONNECTED) return
        testPositions = positions
        start(BoxSession(channel, ::log, ::calibrations), usb = false, warning = null)
    }

    // -------------------------------------------------------------- recording

    private fun logDir(): File {
        val app = getApplication<Application>()
        return File(app.getExternalFilesDir(null) ?: app.filesDir, "logs")
    }

    fun refreshLogs() {
        val files = logDir().listFiles { f -> f.isFile && f.name.endsWith(".csv") }.orEmpty()
            .sortedByDescending { it.name }
            .map { LogFile(it, it.name, (it.length() + 1023) / 1024) }
        _ui.update { it.copy(logs = files) }
    }

    fun startRecording() {
        if (_ui.value.conn != Conn.CONNECTED) return
        val app = getApplication<Application>()
        val name = "16M_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".csv"
        try {
            synchronized(recLock) {
                if (rec != null) return
                val dir = logDir().apply { mkdirs() }
                val f = File(dir, name)
                val out = f.bufferedWriter()
                out.write(CsvLog.HEADER)
                out.newLine()
                rec = Rec(f, out, System.nanoTime()).also { it.gears = m16.core.GearTracker(m16.core.GearModel(gearSeeds())) }
            }
        } catch (e: Exception) {
            val msg = "Could not create the log file: ${e.message}"
            log(msg)
            _ui.update { it.copy(notice = msg) }
            return
        }
        sensors.start()
        runCatching {
            app.startService(
                Intent(app, LogService::class.java)
                    .putExtra(LogService.EXTRA_USB, usbSession)
                    .putExtra(LogService.EXTRA_LOCATION, sensors.hasLocationPermission())
            )
        }.onFailure { log("Background service not started: ${it.message}") }
        log("Recording to $name")
        _ui.update { it.copy(rec = RecUi(name, 0, 0), notice = null, gps = gpsStatus()) }
    }

    fun stopRecording() {
        val done = synchronized(recLock) {
            val r = rec ?: return
            rec = null
            runCatching { r.out.close() }
            r
        }
        sensors.stop()
        done.gears?.model?.let(::keepGears)
        val app = getApplication<Application>()
        runCatching { app.stopService(Intent(app, LogService::class.java)) }
        log("Recording stopped: ${done.file.name}, ${done.rows} rows")
        val screenOff = done.screen.verdict(System.nanoTime())
        if (screenOff != null) log(screenOff)
        refreshLogs()
        _ui.update { it.copy(rec = null, gps = null, gear = null, notice = "Saved ${done.file.name}, ${done.rows} rows" + (screenOff?.let { s -> ". $s" } ?: "")) }
    }

    /** Called from the session thread for every sample. */
    private fun writeRow(d: LiveData, now: Long) {
        val failed = synchronized(recLock) {
            val r = rec ?: return
            try {
                var phone = sensors.take()
                testPositions?.let { positions ->
                    val fake = positions(d.rpm, (now - r.lastRow) / 1e9)
                    phone = fake.copy(accelX = phone.accelX, accelY = phone.accelY, accelZ = phone.accelZ)
                }
                r.lastRow = now
                r.screen.row(now, phone)
                val t = (now - r.t0) / 1e9
                val gears = r.gears
                if (gears != null) {
                    gears.sample(t, d.rpm)
                    phone.speedKmh?.let { gears.fix(t - (phone.fixAgeS ?: 0.0), it) }
                }
                gearNow = gears?.gear
                r.out.write(CsvLog.row(t, d, phone, gearNow))
                r.out.newLine()
                r.rows++
                if (now - r.lastFlush > 1_000_000_000L) {
                    r.out.flush()
                    r.lastFlush = now
                }
                null
            } catch (e: Exception) {
                e.message ?: "write failed"
            }
        }
        if (failed != null) {
            log("Log write failed: $failed")
            stopRecording()
        }
    }

    // ------------------------------------------------------------------ gear

    @Volatile private var gearNow: Int? = null

    private fun gearbox(): m16.core.Gearbox? = _ui.value.let { it.bike.gearboxes.getOrNull(it.preset) }
    private fun gearKey(): String = _ui.value.let { "${it.bike.id}.${it.preset}" }

    private fun sprocketsOf(box: m16.core.Gearbox?): Pair<Int, Int>? = box?.let {
        prefs.getInt("gear.front.${gearKey()}", it.front).coerceIn(SPROCKET_FRONT) to
            prefs.getInt("gear.rear.${gearKey()}", it.rear).coerceIn(SPROCKET_REAR)
    }

    private fun learnedGears(): List<Double>? =
        prefs.getString("gear.learned.${gearKey()}", null)?.split(',')?.mapNotNull { it.toDoubleOrNull() }
            ?.takeIf { it.size in 2..m16.core.GearModel.MAX_GEARS && it.all { r -> r > 0 } }

    /** What a new recording starts from: what earlier rides showed, else the gearbox on paper, else nothing. */
    private fun gearSeeds(): List<Double>? = learnedGears() ?: gearbox()?.let { box ->
        val (front, rear) = sprocketsOf(box)!!
        box.ratios(front, rear)
    }

    /**
     * Keeps what a ride showed for the next one. A ride that started from nothing only counts once
     * it has found a full set, or the next would be held to the three gears a trip to the shops used.
     */
    private fun keepGears(model: m16.core.GearModel) {
        if (model.total < 30) return
        val ratios = model.solve()
        if (gearSeeds() == null && ratios.size < m16.core.GearModel.MAX_GEARS) return
        prefs.edit().putString("gear.learned.${gearKey()}", ratios.joinToString(",") { "%.2f".format(Locale.US, it) }).apply()
        log("Gears from this ride, rpm per km/h: " + ratios.joinToString(", ") { "%.1f".format(Locale.US, it) })
        refreshGears()
    }

    private fun refreshGears() = _ui.update { it.copy(sprockets = sprocketsOf(gearbox()), gearsLearned = learnedGears()) }

    /** Sprocket teeth. Changing them throws away what was learned, which belonged to the old ones. */
    fun setSprockets(front: Int, rear: Int) {
        if (gearbox() == null) return
        prefs.edit().putInt("gear.front.${gearKey()}", front.coerceIn(SPROCKET_FRONT))
            .putInt("gear.rear.${gearKey()}", rear.coerceIn(SPROCKET_REAR)).remove("gear.learned.${gearKey()}").apply()
        refreshGears()
    }

    fun forgetGears() {
        prefs.edit().remove("gear.learned.${gearKey()}").apply()
        refreshGears()
    }

    private fun recSnapshot(now: Long): RecUi? = synchronized(recLock) {
        rec?.let { RecUi(it.file.name, it.rows, ((now - it.t0) / 1_000_000_000L).toInt()) }
    }

    private fun gpsStatus() = sensors.gpsStatus()

    /** Reads the positions out of a saved log for the map view. */
    fun openTrack(f: LogFile) {
        thread(name = "track-load") {
            val points = runCatching { f.file.useLines { Track.parse(it) } }.getOrDefault(emptyList())
            if (points.size < 2) _ui.update { it.copy(notice = "${f.name} has no GPS positions to draw") }
            else _ui.update { it.copy(track = TrackUi(f.name, points), notice = null) }
        }
    }

    fun closeTrack() { _ui.update { it.copy(track = null) } }

    /** First call remembers a log; the second, on a different log, compares the two cell by cell. */
    fun pickCompare(f: LogFile) {
        val firstName = _ui.value.compareFirst
        if (firstName == null) {
            _ui.update { it.copy(compareFirst = f.name, notice = "Now tap Compare on the log to set against ${f.name}") }
            return
        }
        if (firstName == f.name) {
            _ui.update { it.copy(compareFirst = null, notice = null) }
            return
        }
        val first = _ui.value.logs.firstOrNull { it.name == firstName }
        _ui.update { it.copy(compareFirst = null) }
        if (first == null) return
        thread(name = "log-compare") {
            val a = runCatching { first.file.useLines { LogCompare.cells(it) } }.getOrNull()
            val b = runCatching { f.file.useLines { LogCompare.cells(it) } }.getOrNull()
            if (a == null || b == null) {
                _ui.update { it.copy(notice = "One of those logs could not be read") }
            } else {
                val d = LogCompare.diff(a, b)
                if (d.sharedCells == 0) _ui.update { it.copy(notice = "Those two logs never ran in the same part of the map, so there is nothing to compare") }
                else _ui.update { it.copy(compare = CompareUi(first.name, f.name, d, a.meanWaterC, b.meanWaterC), notice = null) }
            }
        }
    }

    fun closeCompare() { _ui.update { it.copy(compare = null) } }

    // ---------------------------------------------------------------- throttle

    fun showThrottle(show: Boolean) {
        if (!show) sweep = null
        _ui.update { it.copy(throttle = show, sweeping = if (show) it.sweeping else false) }
    }

    fun setIdleModel(i: Int) {
        val n = i.coerceIn(0, Throttle.idleTargets.size - 1)
        prefs.edit().putInt("idleModel", n).apply()
        _ui.update { it.copy(idleModel = n) }
    }

    fun startSweep() {
        sweep = TpsSweep()
        _ui.update { it.copy(sweeping = true, sweep = null) }
    }

    fun stopSweep() {
        val result = sweep?.result()
        sweep = null
        _ui.update { it.copy(sweeping = false, sweep = result) }
    }

    fun deleteLog(f: LogFile) {
        if (synchronized(recLock) { rec?.file == f.file }) return
        runCatching { f.file.delete() }
        refreshLogs()
    }

    /** Name for a copy of a log that has had the position taken out, so the two cannot be mixed up. */
    private fun noPositionName(name: String) = name.removeSuffix(".csv") + "_no_position.csv"

    private fun writeLog(f: LogFile, withPosition: Boolean, out: java.io.OutputStream) {
        if (withPosition) {
            f.file.inputStream().use { it.copyTo(out) }
        } else {
            f.file.bufferedReader().useLines { lines ->
                val w = out.bufferedWriter()
                for (line in CsvLog.withoutPosition(lines)) { w.write(line); w.write("\n") }
                w.flush()
            }
        }
    }

    /**
     * The file to hand to another app. With the position left out that is a copy in the cache,
     * which Android is free to clear; the recording itself is never altered.
     */
    fun fileToShare(f: LogFile, withPosition: Boolean): File {
        if (withPosition) return f.file
        val dir = File(getApplication<Application>().cacheDir, "shared").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        return File(dir, noPositionName(f.name)).also { copy -> copy.outputStream().use { writeLog(f, false, it) } }
    }

    /** Copies a log into the phone's Downloads folder, where a file manager or a PC over USB can see it. */
    fun saveToDownloads(f: LogFile, withPosition: Boolean = true) {
        if (Build.VERSION.SDK_INT < 29) return
        val app = getApplication<Application>()
        val name = if (withPosition) f.name else noPositionName(f.name)
        val msg = try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                put(MediaStore.Downloads.RELATIVE_PATH, "Download/16M Diag")
            }
            val uri = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("the phone refused the file")
            app.contentResolver.openOutputStream(uri)!!.use { out -> writeLog(f, withPosition, out) }
            "Copied $name to Download/16M Diag"
        } catch (e: Exception) {
            "Could not copy to Downloads: ${e.message}"
        }
        log(msg)
        _ui.update { it.copy(notice = msg) }
    }

    // ------------------------------------------------------------- chip image

    private fun chipFile() = File(getApplication<Application>().filesDir, "chip.bin")
    private fun chipNameFile() = File(getApplication<Application>().filesDir, "chip.name")

    private fun useTables(t: MapTables) {
        MapGrid.tables = t
        clearCells()        // what has been collected belongs to the old grid's cells
        _ui.update { it.copy(chip = t.source, heat = usage.snapshot(), injMeans = null, advMeans = null) }
    }

    /** Picks the built-in grid. It applies straight away unless a chip image is loaded, which takes precedence. */
    fun setPreset(i: Int) {
        val bike = _ui.value.bike
        val n = i.coerceIn(0, bike.presets.size - 1)
        prefs.edit().putInt(presetKey(bike), n).apply()
        _ui.update { it.copy(preset = n) }
        refreshGears()
        if (_ui.value.chip == null) useTables(bike.presets[n])
    }

    // The Ducati grid keeps the key it had before there was a choice of bike.
    private fun presetKey(bike: Bike) = if (bike == Bike.DUCATI_TWIN) "preset" else "preset.${bike.id}"

    /**
     * Says which bike the ECU is on. It changes what readings, tests and faults are called and which
     * map grids are on offer; what is sent to the ECU is the same either way.
     */
    fun setBike(bike: Bike) {
        if (bike == _ui.value.bike) return
        prefs.edit().putString("bike", bike.id).apply()
        Bike.current = bike
        val n = prefs.getInt(presetKey(bike), 0).coerceIn(0, bike.presets.size - 1)
        // faults already read were named for the other bike
        _ui.update { it.copy(bike = bike, preset = n, faults = null) }
        refreshGears()
        if (_ui.value.chip == null) useTables(bike.presets[n])
        log("Bike: ${bike.label} (${bike.detail})")
    }

    private fun restoreChip() {
        val bike = Bike.of(prefs.getString("bike", null))
        Bike.current = bike
        val n = prefs.getInt(presetKey(bike), 0).coerceIn(0, bike.presets.size - 1)
        val idle = prefs.getInt("idleModel", 0).coerceIn(0, Throttle.idleTargets.size - 1)
        _ui.update { it.copy(bike = bike, preset = n, idleModel = idle) }
        refreshGears()
        MapGrid.tables = bike.presets[n]
        runCatching {
            if (!chipFile().exists()) return
            val name = chipNameFile().takeIf { it.exists() }?.readText()?.trim().orEmpty().ifEmpty { "chip image" }
            ChipImage.parse(chipFile().readBytes(), name)?.let(::useTables)
        }
    }

    /** Reads map breakpoints and values from an EPROM image the user picked. The file never leaves the phone. */
    fun loadChip(uri: Uri, displayName: String) {
        thread(name = "chip-load") {
            val app = getApplication<Application>()
            val msg = try {
                val bytes = app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                val problem = ChipImage.problem(bytes)
                val tables = if (problem == null) ChipImage.parse(bytes, displayName) else null
                if (problem != null) {
                    "$displayName was not loaded: $problem"
                } else if (tables == null) {
                    "$displayName does not look like a 1.6M chip image: the map breakpoints are not where this firmware keeps them."
                } else {
                    chipFile().writeBytes(bytes)
                    chipNameFile().writeText(displayName)
                    useTables(tables)
                    "Map grid now comes from $displayName" + when {
                        tables.hasFuel && tables.hasIgnition -> ", with its fuel and spark values"
                        tables.hasFuel -> ", with its fuel values. Its spark map was not found."
                        tables.hasIgnition -> ", with its spark values. Its fuel map was not found."
                        else -> ". Its fuel and spark maps were not found, so no values are shown."
                    }
                }
            } catch (e: Exception) {
                "Could not read $displayName: ${e.message}"
            }
            log(msg)
            _ui.update { it.copy(notice = msg) }
        }
    }

    fun removeChip() {
        runCatching { chipFile().delete(); chipNameFile().delete() }
        val preset = _ui.value.bike.presets[_ui.value.preset.coerceIn(0, _ui.value.bike.presets.size - 1)]
        useTables(preset)
        _ui.update { it.copy(notice = "Chip image removed. Back to the ${preset.label} grid.") }
    }

    private fun clearCells() {
        usage.clear()
        injMeans.clear()
        advMeans.clear()
        lam1Means.clear()
        lam2Means.clear()
    }

    fun showSurface(show: Boolean) { _ui.update { it.copy(surface = show) } }

    fun resetHeat() {
        clearCells()
        _ui.update { it.copy(heat = usage.snapshot(), injMeans = null, advMeans = null, lam1Means = null, lam2Means = null) }
    }

    fun disconnect() {
        stop = true
        cancelTest = true
        worker?.interrupt()
    }

    fun readFaults() { commands.offer(Cmd.ReadFaults) }
    fun runTest(t: ActuatorTest) {
        if (_ui.value.test == null) {
            cancelTest = false
            _ui.update { it.copy(test = TestUi(t, "Starting", false)) }
            commands.offer(Cmd.Run(t))
        }
    }
    fun cancelTest() { cancelTest = true }
    fun toggleHold() { _ui.update { it.copy(hold = !it.hold) } }
    fun dismissTest() { _ui.update { if (it.test?.finished == true) it.copy(test = null) else it } }

    // ----------------------------------------------------------------- worker

    private fun start(session: EcuSession, usb: Boolean, warning: String?) {
        usbSession = usb
        stop = false
        commands.clear()
        val viaBox = session is BoxSession
        history.clear()     // a new link may count time on a different clock
        _ui.update {
            Ui(conn = Conn.CONNECTING, status = "Connecting", adapter = session.description,
                adapterWarning = warning, viaBox = viaBox, wideband = it.wideband,
                heat = it.heat, logs = it.logs, track = it.track, chip = it.chip, preset = it.preset, bike = it.bike,
                injMeans = it.injMeans, advMeans = it.advMeans, lam1Means = it.lam1Means, lam2Means = it.lam2Means, surface = it.surface,
                compareFirst = it.compareFirst, compare = it.compare, throttle = it.throttle, idleModel = it.idleModel,
                hasPhoneBaro = it.hasPhoneBaro, update = it.update, sprockets = it.sprockets, gearsLearned = it.gearsLearned)
        }
        log("16M Diag ${BuildInfo.VERSION}")
        log("Adapter: ${session.description}")
        worker = thread(name = "ecu-session") {
            var endStatus = "Disconnected"
            try {
                session.connect(120_000, { s -> setStatus(s) }, { stop })
                _ui.update { it.copy(echo = session.echo, wakeCode = session.wakeCode?.hex()) }
                runCatching { session.readPartNumber() }.onSuccess { read ->
                    val bike = _ui.value.bike
                    val pn = read.take(bike.partNumberLength)
                    log("ECU part number: $pn")
                    log("Set up for ${bike.label}. That is the setting, not something the ECU said: a 1.6M's part number does not say what it is bolted to")
                    // The 1.5M does give itself away, and it takes different test codes, so say so loudly.
                    val wrong = Bike.mismatch(read, bike)
                    if (wrong != null) log(wrong)
                    _ui.update { it.copy(partNo = pn, ecuWarning = wrong) }
                }
                runCatching { session.readFaults() }.onSuccess { f -> _ui.update { it.copy(faults = f) } }
                runCatching { session.detectExtensions() }
                _ui.update { it.copy(conn = Conn.CONNECTED, status = "Connected", screw = null, coils = null) }

                var fails = 0
                var firstLogged = false
                var hz = 0.0
                var smooth: LiveData? = null
                var lastShown = 0L
                var lastSample = 0L
                sensors.startBarometer()
                if (!sensors.hasBarometer) log("This phone has no barometer: nothing to check the ECU's against")
                while (!stop) {
                    when (val cmd = commands.poll()) {
                        is Cmd.ReadFaults -> runCatching { session.readFaults() }
                            .onSuccess { f -> _ui.update { it.copy(faults = f) } }
                            .onFailure { log("Fault read failed: ${it.message}") }
                        is Cmd.Run -> {
                            doTest(session, cmd.test)
                            session.resetPolling()      // the ECU has just reset, so start from a full sweep
                            runCatching { session.detectExtensions() }   // and has noted afresh where the screw sits
                            lastSample = 0L
                        }
                        is Cmd.Calibrate -> runCatching { session.recalibrate() }.onFailure { log("Calibration not sent: ${it.message}") }
                        null -> {}
                    }
                    try {
                        val got = session.next()
                        val sampled = got.atNanos
                        val d = got.data
                        val screw = session.screw
                        val coils = session.coils
                        val cell = if (d.engineTurning) {
                            val rc = MapGrid.rpmCell(d.rpm)
                            val tc = MapGrid.tpsCell(d.tpsRaw)
                            if (lastSample != 0L) usage.add(rc, tc, (sampled - lastSample) / 1e9)
                            injMeans.add(rc, tc, d.injectorMs)
                            advMeans.add(rc, tc, d.advanceDeg)
                            d.lambda1?.let { lam1Means.add(rc, tc, it) }
                            d.lambda2?.let { lam2Means.add(rc, tc, it) }
                            tc * MapGrid.SIZE + rc
                        } else null
                        // The rate is the spacing of the samples themselves. Through the box that is
                        // the box's own clock, whatever the radio did to them on the way.
                        if (lastSample != 0L && sampled > lastSample) {
                            val dt = (sampled - lastSample) / 1e9
                            hz = if (hz == 0.0) 1 / dt else hz * 0.8 + 0.2 / dt
                        }
                        lastSample = sampled
                        history.add(d, sampled)
                        writeRow(d, sampled)
                        sweep?.add(d.tpsRaw)
                        fails = 0
                        if (!firstLogged) {
                            firstLogged = true
                            log("First live read: $d")
                        }
                        // The ECU is polled as fast as it answers, but the screen only gets a
                        // smoothed reading a few times a second so the digits can be read.
                        smooth = smooth?.blend(d) ?: d
                        val now = System.nanoTime()
                        if (now - lastShown >= DISPLAY_INTERVAL_NS) {
                            lastShown = now
                            val rate = hz
                            val shown = smooth!!
                            val recNow = recSnapshot(now)
                            val gps = if (recNow != null) gpsStatus() else null
                            val heat = usage.snapshot()
                            val lam1 = if (d.lambda1 != null || _ui.value.lam1Means != null) lam1Means.snapshot() else null
                            val lam2 = if (d.lambda2 != null || _ui.value.lam2Means != null) lam2Means.snapshot() else null
                            _ui.update {
                                val base = it.copy(pollHz = rate, streaming = session.streaming, rec = recNow, gps = gps, gear = if (recNow != null) gearNow else null, heat = heat, cell = cell,
                                    phoneBaro = sensors.pressureMmHg(), screw = screw, coils = coils,
                                    injMeans = injMeans.snapshot(), advMeans = advMeans.snapshot(), lam1Means = lam1, lam2Means = lam2,
                                    sweep = sweep?.result() ?: it.sweep)
                                if (it.hold) base else base.copy(live = shown)
                            }
                        }
                    } catch (e: EcuException) {
                        // Through the box one failure is the whole story: the box has already said the ECU is gone.
                        fails += if (viaBox) 5 else 1
                        log("Live read failed ($fails): ${e.message}")
                        if (fails >= 5) {
                            // Usually the starter pulling the battery down far enough to reset the
                            // ECU, or the key going off. Either way, try to get the session back:
                            // a recording in progress carries on with a gap in it.
                            log("Lost contact with the ECU. Trying to reconnect")
                            _ui.update { it.copy(conn = Conn.CONNECTING, status = "Reconnecting", pollHz = 0.0, streaming = false, cell = null) }
                            try {
                                session.connect(RECONNECT_WINDOW_MS, { s -> setStatus("Reconnecting. $s") }, { stop })
                            } catch (e: EcuException) {
                                throw EcuException(when {
                                    stop -> "Disconnected"
                                    e is LinkLostException -> e.message ?: "The link to the box dropped"
                                    else -> "Lost contact with the ECU and could not reconnect"
                                })
                            }
                            log("Reconnected")
                            runCatching { session.detectExtensions() }
                            runCatching { session.readFaults() }.onSuccess { f -> _ui.update { it.copy(faults = f) } }
                            _ui.update { it.copy(conn = Conn.CONNECTED, status = "Connected", echo = session.echo) }
                            session.resetPolling()
                            lastSample = 0L
                            fails = 0
                            firstLogged = false
                        }
                    }
                }
            } catch (e: InterruptedException) {
                endStatus = "Disconnected"
            } catch (e: Exception) {
                endStatus = if (stop) "Disconnected" else (e.message ?: e.javaClass.simpleName)
            } finally {
                stopRecording()
                sensors.stopBarometer()
                runCatching { session.close() }
                log(endStatus)
                _ui.update { it.copy(conn = Conn.DISCONNECTED, status = endStatus, test = null, pollHz = 0.0, streaming = false, cell = null) }
            }
        }
    }

    private fun doTest(session: EcuSession, test: ActuatorTest) {
        fun show(msg: String, finished: Boolean = false) {
            log("Test ${test.title}: $msg")
            _ui.update { it.copy(test = TestUi(test, msg, finished)) }
        }
        try {
            val outcome = session.runTest(test, { show(it) }, { cancelTest })
            if (!session.stillConnected()) {
                show("Re-establishing the link after the ECU reset")
                session.connect(20_000, { s -> log(s) }, { stop })
            }
            if (test == ActuatorTest.CLEAR_ERRORS) {
                runCatching { session.readFaults() }.onSuccess { f -> _ui.update { it.copy(faults = f) } }
            }
            show(
                when (outcome) {
                    TestOutcome.PASSED -> "Completed. The ECU reported no fault during the test."
                    TestOutcome.FAILED -> "The ECU reported a fault on this circuit during the test."
                    TestOutcome.CANCELLED -> "Cancelled."
                },
                finished = true,
            )
        } catch (e: EcuException) {
            show(e.message ?: "Failed", finished = true)
        }
    }
}

private const val DISPLAY_INTERVAL_NS = 400_000_000L
internal val SPROCKET_FRONT = 11..19
internal val SPROCKET_REAR = 30..52

/** How long to keep trying after contact is lost before giving the session up. */
private const val RECONNECT_WINDOW_MS = 90_000L

/** Exponential smoothing for the fast-moving values; slow ones pass straight through. */
private fun LiveData.blend(next: LiveData, a: Double = 0.25): LiveData = next.copy(
    rpm = if (next.rpm == 0 || rpm == 0) next.rpm else (rpm + a * (next.rpm - rpm)).toInt(),
    injectorMs = injectorMs + a * (next.injectorMs - injectorMs),
    advanceDeg = advanceDeg + a * (next.advanceDeg - advanceDeg),
    batteryV = batteryV + a * (next.batteryV - batteryV),
)

object BuildInfo {
    const val VERSION = "0.19.0"
    const val REPO = "https://github.com/jad3675/IAW-16M-Diag"
    const val LATEST_RELEASE = "$REPO/releases/latest"
    const val LATEST_RELEASE_API = "https://api.github.com/repos/jad3675/IAW-16M-Diag/releases/latest"
}

/** InputStream.readNBytes without needing Android 13. */
private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (out.size() < limit) {
        val n = read(buf, 0, minOf(buf.size, limit - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}
