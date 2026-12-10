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
import m16.core.CellDiff
import m16.core.CellMeans
import m16.core.CellUsage
import m16.core.ChipImage
import m16.core.CsvLog
import m16.core.LivePoller
import m16.core.LogCompare
import m16.core.MapGrid
import m16.core.MapTables
import m16.core.PhoneData
import m16.core.Ecu16M
import m16.core.EcuException
import m16.core.FaultReport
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
    val live: LiveData? = null,
    val pollHz: Double = 0.0,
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
    val hasPhoneBaro: Boolean = false,
    val notice: String? = null,
    val heat: FloatArray? = null,
    val cell: Int? = null,
    val logs: List<LogFile> = emptyList(),
    val track: TrackUi? = null,
    /** File name of the chip image the map grid was read from, if one is loaded. */
    val chip: String? = null,
    /** Which built-in grid is in use when no chip image is loaded. */
    val preset: Int = 0,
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
)

class DiagViewModel(app: Application) : AndroidViewModel(app) {
    private val _ui = MutableStateFlow(Ui())
    val ui: StateFlow<Ui> = _ui

    private sealed interface Cmd {
        data object ReadFaults : Cmd
        data class Run(val test: ActuatorTest) : Cmd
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
    }

    // Everything the init block below touches has to be declared above it: Kotlin runs
    // property initialisers and init blocks in the order they appear in the file.
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val recLock = Any()
    private var rec: Rec? = null
    private val sensors = PhoneSensors(app)
    private val usage = CellUsage()
    private val injMeans = CellMeans()
    private val advMeans = CellMeans()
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
        _ui.update { it.copy(hasPhoneBaro = sensors.hasBarometer) }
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
            val json = runCatching {
                val c = java.net.URL(BuildInfo.LATEST_RELEASE_API).openConnection() as java.net.HttpURLConnection
                try {
                    c.connectTimeout = 8_000
                    c.readTimeout = 8_000
                    c.instanceFollowRedirects = false
                    c.setRequestProperty("Accept", "application/vnd.github+json")
                    c.setRequestProperty("User-Agent", "app.iaw16m.diag/${BuildInfo.VERSION}")
                    if (c.responseCode == 404) "" else if (c.responseCode != 200) null
                    else c.inputStream.use { String(it.readNBytesCompat(200_000), Charsets.UTF_8) }
                } finally { c.disconnect() }
            }.getOrNull() ?: return@Thread          // offline or refused: try again next launch
            prefs.edit().putLong("updateChecked", now).apply()
            noteLatest(json)
        }, "update-check").apply { isDaemon = true }.start()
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
        start(transport, usb = true, warning = warning)
    }

    /**
     * For the automated tests only: runs a session over any transport, such as a simulated ECU,
     * optionally with made-up GPS positions. Nothing in the app's screens leads here.
     */
    @VisibleForTesting
    internal fun connectForTest(transport: Transport, positions: ((rpm: Int, dtSeconds: Double) -> PhoneData)? = null) {
        if (_ui.value.conn != Conn.DISCONNECTED) return
        testPositions = positions
        start(transport, usb = false, warning = null)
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
                rec = Rec(f, out, System.nanoTime())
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
        val app = getApplication<Application>()
        runCatching { app.stopService(Intent(app, LogService::class.java)) }
        log("Recording stopped: ${done.file.name}, ${done.rows} rows")
        val screenOff = done.screen.verdict(System.nanoTime())
        if (screenOff != null) log(screenOff)
        refreshLogs()
        _ui.update { it.copy(rec = null, gps = null, notice = "Saved ${done.file.name}, ${done.rows} rows" + (screenOff?.let { s -> ". $s" } ?: "")) }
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
                r.out.write(CsvLog.row((now - r.t0) / 1e9, d, phone))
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
        val n = i.coerceIn(0, MapTables.PRESETS.size - 1)
        prefs.edit().putInt("preset", n).apply()
        _ui.update { it.copy(preset = n) }
        if (_ui.value.chip == null) useTables(MapTables.PRESETS[n])
    }

    private fun restoreChip() {
        val n = prefs.getInt("preset", 0).coerceIn(0, MapTables.PRESETS.size - 1)
        val idle = prefs.getInt("idleModel", 0).coerceIn(0, Throttle.idleTargets.size - 1)
        _ui.update { it.copy(preset = n, idleModel = idle) }
        MapGrid.tables = MapTables.PRESETS[n]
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
        val preset = MapTables.PRESETS[_ui.value.preset]
        useTables(preset)
        _ui.update { it.copy(notice = "Chip image removed. Back to the ${preset.label} grid.") }
    }

    private fun clearCells() {
        usage.clear()
        injMeans.clear()
        advMeans.clear()
    }

    fun showSurface(show: Boolean) { _ui.update { it.copy(surface = show) } }

    fun resetHeat() {
        clearCells()
        _ui.update { it.copy(heat = usage.snapshot(), injMeans = null, advMeans = null) }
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

    private fun start(transport: Transport, usb: Boolean, warning: String?) {
        usbSession = usb
        stop = false
        commands.clear()
        _ui.update {
            Ui(conn = Conn.CONNECTING, status = "Connecting", adapter = transport.description,
                adapterWarning = warning,
                heat = it.heat, logs = it.logs, track = it.track, chip = it.chip, preset = it.preset,
                injMeans = it.injMeans, advMeans = it.advMeans, surface = it.surface,
                compareFirst = it.compareFirst, compare = it.compare, throttle = it.throttle, idleModel = it.idleModel)
        }
        log("16M Diag ${BuildInfo.VERSION}")
        log("Adapter: ${transport.description}")
        worker = thread(name = "ecu-session") {
            var endStatus = "Disconnected"
            try {
                val ecu = Ecu16M(transport, ::log)
                ecu.connect(120_000, { s -> setStatus(s) }, { stop })
                _ui.update { it.copy(echo = ecu.echo, wakeCode = ecu.wakeCode?.hex()) }
                runCatching { ecu.readPartNumber() }.onSuccess { pn ->
                    log("ECU part number: $pn")
                    _ui.update { it.copy(partNo = pn) }
                }
                runCatching { ecu.readFaults() }.onSuccess { f -> _ui.update { it.copy(faults = f) } }
                runCatching { ecu.detectScrewReadout() }
                var screw: MixtureScrew? = null
                var screwReadAt = 0L
                _ui.update { it.copy(conn = Conn.CONNECTED, status = "Connected", screw = null) }

                var fails = 0
                var firstLogged = false
                var hz = 0.0
                var smooth: LiveData? = null
                var lastShown = 0L
                val poller = LivePoller(ecu)
                var lastSample = 0L
                sensors.startBarometer()
                if (!sensors.hasBarometer) log("This phone has no barometer: nothing to check the ECU's against")
                while (!stop) {
                    when (val cmd = commands.poll()) {
                        is Cmd.ReadFaults -> runCatching { ecu.readFaults() }
                            .onSuccess { f -> _ui.update { it.copy(faults = f) } }
                            .onFailure { log("Fault read failed: ${it.message}") }
                        is Cmd.Run -> {
                            doTest(ecu, cmd.test)
                            poller.reset()      // the ECU has just reset, so start from a full sweep
                            runCatching { ecu.detectScrewReadout() }   // and has noted afresh where the screw sits
                            lastSample = 0L
                        }
                        null -> {}
                    }
                    try {
                        val t0 = System.nanoTime()
                        val polled = poller.next()
                        val sampled = System.nanoTime()
                        // the screw only moves when someone turns it: once a second is plenty
                        if (ecu.screwReadout && sampled - screwReadAt >= 1_000_000_000L) {
                            screw = ecu.readScrew()
                            screwReadAt = System.nanoTime()
                        }
                        val d = if (ecu.screwReadout) polled.copy(screw = screw?.position) else polled
                        val dt = (sampled - t0) / 1e9
                        val cell = if (d.engineTurning) {
                            val rc = MapGrid.rpmCell(d.rpm)
                            val tc = MapGrid.tpsCell(d.tpsRaw)
                            if (lastSample != 0L) usage.add(rc, tc, (sampled - lastSample) / 1e9)
                            injMeans.add(rc, tc, d.injectorMs)
                            advMeans.add(rc, tc, d.advanceDeg)
                            tc * MapGrid.SIZE + rc
                        } else null
                        lastSample = sampled
                        writeRow(d, sampled)
                        sweep?.add(d.tpsRaw)
                        hz = if (hz == 0.0) 1 / dt else hz * 0.8 + 0.2 / dt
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
                            _ui.update {
                                val base = it.copy(pollHz = rate, rec = recNow, gps = gps, heat = heat, cell = cell,
                                    phoneBaro = sensors.pressureMmHg(), screw = screw,
                                    injMeans = injMeans.snapshot(), advMeans = advMeans.snapshot(),
                                    sweep = sweep?.result() ?: it.sweep)
                                if (it.hold) base else base.copy(live = shown)
                            }
                        }
                    } catch (e: EcuException) {
                        fails++
                        log("Live read failed ($fails): ${e.message}")
                        if (fails >= 5) {
                            // Usually the starter pulling the battery down far enough to reset the
                            // ECU, or the key going off. Either way, try to get the session back:
                            // a recording in progress carries on with a gap in it.
                            log("Lost contact with the ECU. Trying to reconnect")
                            _ui.update { it.copy(conn = Conn.CONNECTING, status = "Reconnecting", pollHz = 0.0, cell = null) }
                            try {
                                ecu.connect(RECONNECT_WINDOW_MS, { s -> setStatus("Reconnecting. $s") }, { stop })
                            } catch (e: EcuException) {
                                throw EcuException(if (stop) "Disconnected" else "Lost contact with the ECU and could not reconnect")
                            }
                            log("Reconnected")
                            runCatching { ecu.detectScrewReadout() }
                            screwReadAt = 0L
                            runCatching { ecu.readFaults() }.onSuccess { f -> _ui.update { it.copy(faults = f) } }
                            _ui.update { it.copy(conn = Conn.CONNECTED, status = "Connected", echo = ecu.echo) }
                            poller.reset()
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
                runCatching { transport.close() }
                log(endStatus)
                _ui.update { it.copy(conn = Conn.DISCONNECTED, status = endStatus, test = null, pollHz = 0.0, cell = null) }
            }
        }
    }

    private fun doTest(ecu: Ecu16M, test: ActuatorTest) {
        fun show(msg: String, finished: Boolean = false) {
            log("Test ${test.title}: $msg")
            _ui.update { it.copy(test = TestUi(test, msg, finished)) }
        }
        try {
            val outcome = ecu.runTest(test, { show(it) }, { cancelTest })
            if (!ecu.stillConnected()) {
                show("Re-establishing the link after the ECU reset")
                ecu.connect(20_000, { s -> log(s) }, { stop })
            }
            if (test == ActuatorTest.CLEAR_ERRORS) {
                runCatching { ecu.readFaults() }.onSuccess { f -> _ui.update { it.copy(faults = f) } }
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
    const val VERSION = "0.9.1"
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
