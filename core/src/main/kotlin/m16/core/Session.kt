package m16.core

import java.util.ArrayDeque

/** How often a session reads a chip's coil readout: twelve requests, and dwell changes slowly. */
internal const val COIL_EVERY_NANOS = 2_000_000_000L
/** How often a polling session reads the vertical injector: two requests, a few times a second. */
internal const val VERT_EVERY_NANOS = 200_000_000L

/** One sample and when it was taken, on this machine's System.nanoTime clock. */
class Sampled(val data: LiveData, val atNanos: Long)

/**
 * A conversation with the ECU as the app sees it, whichever way it is reached: down a K-line
 * cable, where the phone does the talking ([CableSession]), or through the daughter box, which
 * talks to the ECU itself and passes on what it reads ([BoxSession]).
 */
interface EcuSession {
    val description: String
    /** Whether the line echoes. Null until connected. */
    val echo: Boolean?
    val wakeCode: ByteArray?
    val screwReadout: Boolean
    /** The mixture screw as last read, for a chip that reports it. Refreshed about once a second by [next]. */
    val screw: MixtureScrew?
    val coilReadout: Boolean
    /** The coils as last read, for a chip that reports them. Refreshed every couple of seconds by [next]. */
    val coils: CoilReadout?

    fun connect(waitForKeyMs: Long, status: (String) -> Unit, cancelled: () -> Boolean = { false })
    fun readPartNumber(): String
    fun readFaults(): FaultReport
    /** Looks for what the chip adds to the stock diagnostic table. Call after connecting and after a reconnect. */
    fun detectExtensions(): Boolean
    /** The old name, from when the screw was all a chip could add: true if the chip reports the screw. */
    fun detectScrewReadout(): Boolean = detectExtensions() && screwReadout
    fun readScrew(): MixtureScrew?
    fun readCoils(): CoilReadout?
    /** The next sample. Blocks until there is one; throws [EcuException] when the ECU has gone quiet. */
    fun next(): Sampled
    /** Call after the ECU has reset, so the next sample starts from a full picture. */
    fun resetPolling()
    fun runTest(test: ActuatorTest, progress: (String) -> Unit, cancelRequested: () -> Boolean): TestOutcome
    fun stillConnected(): Boolean
    /** True while samples come from the ECU's own stream (a chip with version 3 of the extension). */
    val streaming: Boolean get() = false
    /** Pass on a change of wideband calibration. Only the daughter box has any use for it. */
    fun recalibrate() {}
    fun close()
}

/** The phone on a K-line cable. */
class CableSession(private val transport: Transport, log: (String) -> Unit = {}) : EcuSession {
    private val ecu = Ecu16M(transport, log)
    private val poller = LivePoller(ecu)
    override var screw: MixtureScrew? = null
        private set
    private var screwReadAt = 0L
    override var coils: CoilReadout? = null
        private set
    private var coilsReadAt = 0L
    private var vert: Double? = null
    private var vertReadAt = 0L

    override val description: String get() = transport.description
    override val echo: Boolean? get() = ecu.echo
    override val wakeCode: ByteArray? get() = ecu.wakeCode
    override val screwReadout: Boolean get() = ecu.screwReadout
    override val coilReadout: Boolean get() = ecu.coilReadout

    override fun connect(waitForKeyMs: Long, status: (String) -> Unit, cancelled: () -> Boolean) =
        ecu.connect(waitForKeyMs, status, cancelled)
    override fun readPartNumber(): String = ecu.readPartNumber()
    override fun readFaults(): FaultReport = ecu.readFaults()
    /** Whether to ask a chip that can stream for it. Turn off to compare with polling. */
    @Volatile var streamWanted = true
    private var streamRefused = false
    /** True while samples come from the ECU's own stream rather than from requests. */
    override val streaming: Boolean get() = ecu.streaming

    override fun detectExtensions(): Boolean {
        screwReadAt = 0L; screw = null; coilsReadAt = 0L; coils = null; vertReadAt = 0L; vert = null
        streamRefused = false
        return ecu.detectExtensions()
    }
    override fun readScrew(): MixtureScrew? = if (ecu.streaming) screw else ecu.readScrew()
    override fun readCoils(): CoilReadout? = if (ecu.streaming) coils else ecu.readCoils()

    override fun next(): Sampled {
        if (ecu.canStream && streamWanted && !streamRefused && !ecu.streaming) {
            if (!ecu.startStream()) streamRefused = true
        }
        if (ecu.streaming && !streamWanted) ecu.stopStream()
        if (ecu.streaming) {
            val v = ecu.readFrame()
            val at = System.nanoTime()
            val d = Stream.liveData(v, screw = ecu.screwReadout, coils = ecu.coilReadout)
            if (ecu.screwReadout) screw = ecu.screwFromStream(v)
            if (ecu.coilReadout) coils = d.coils
            return Sampled(d, at)
        }
        val polled = poller.next()
        val at = System.nanoTime()
        // the screw only moves when someone turns it: once a second is plenty
        if (ecu.screwReadout && at - screwReadAt >= 1_000_000_000L) {
            screw = ecu.readScrew()
            screwReadAt = System.nanoTime()
        }
        // twelve requests, so less often: dwell follows battery voltage and coil temperature, both slow
        if (ecu.coilReadout && at - coilsReadAt >= COIL_EVERY_NANOS) {
            coils = ecu.readCoils()
            coilsReadAt = System.nanoTime()
        }
        // the stock table has no vertical injector; a chip that adds it is read a few times a second
        if (ecu.vertInjectorReadout && at - vertReadAt >= VERT_EVERY_NANOS) {
            vert = ecu.readVertInjector()
            vertReadAt = System.nanoTime()
        }
        var d = polled
        if (ecu.vertInjectorReadout) d = d.copy(injectorVertMs = vert)
        if (ecu.screwReadout) d = d.copy(screw = screw?.position)
        if (ecu.coilReadout) d = d.copy(coils = coils)
        return Sampled(d, at)
    }

    override fun resetPolling() { ecu.forgetStream(); poller.reset() }
    override fun runTest(test: ActuatorTest, progress: (String) -> Unit, cancelRequested: () -> Boolean): TestOutcome =
        ecu.runTest(test, progress, cancelRequested)
    override fun stillConnected(): Boolean = ecu.stillConnected()
    override fun close() { runCatching { ecu.stopStream() }; transport.close() }
}

/** The radio link to a daughter box, one frame at a time. Bluetooth on a phone, a pipe in the tests. */
interface BoxChannel {
    val description: String
    /** The next frame from the box, or null if none arrives in time. Throws [LinkLostException] once the link is gone. */
    fun receive(timeoutMs: Long): ByteArray?
    fun send(command: ByteArray)
    fun close()
}

/**
 * The ECU by way of the daughter box. The box polls by itself and stamps each sample with its own
 * clock, so nothing here is in the timing path: this only turns frames into the calls the app makes.
 *
 * [calibration] gives the wideband calibration for each of the box's two channels, null for a
 * channel that is not in use. It is sent to the box on connecting.
 *
 * [reopen] makes a new link to the same box after the old one has dropped. With it, a radio
 * dropout is one more thing [connect] recovers from; without it, a dropout ends the session.
 */
class BoxSession(
    channel: BoxChannel,
    private val log: (String) -> Unit = {},
    private val calibration: () -> List<WidebandCal?> = { listOf(null, null) },
    private val reopen: ((status: (String) -> Unit, cancelled: () -> Boolean) -> BoxChannel)? = null,
) : EcuSession {
    private var channel: BoxChannel = channel
    private var linkLost = false
    private val live = BoxLive()
    private val clock = BoxClock()
    private val ready = ArrayDeque<Sampled>()
    private val vars = ArrayList<BoxFrame.Vars>()
    private val tests = ArrayDeque<BoxFrame.Test>()
    private val naks = ArrayDeque<BoxFrame.Nak>()
    private var status: BoxFrame.Status? = null
    private var analog: BoxFrame.Analog? = null
    private var boxCal: BoxFrame.Calibration? = null
    private var lost = false
    private var tag = 0
    private var lastSeq = -1
    private var missed = 0
    private var cal: List<WidebandCal?> = listOf(null, null)
    private val screwReader = ChipExtension({ codes -> readVars(codes) }, log)
    private var screwNow: MixtureScrew? = null
    private var screwReadAt = 0L
    private var coilsNow: CoilReadout? = null
    private var coilsReadAt = 0L
    private var vertNow: Double? = null
    private var vertReadAt = 0L

    // The box's clock set against this machine's: the smallest (arrival - box time) seen lately.
    // Radio delay only ever makes a frame late, so the smallest is the nearest to the truth; the
    // two halves let it follow the clocks as they drift apart.
    private var offsetNow = Long.MAX_VALUE
    private var offsetBefore = Long.MAX_VALUE
    private var offsetSince = 0L
    private var lastUptime = -1

    /** The most recent report of how the box's polling is going. One request should cost 4096 us. */
    var stats: BoxFrame.Stats? = null
        private set

    override val description: String get() = channel.description
    /** How many times the link to the box has had to be made again. */
    var linkDrops = 0
        private set
    override val echo: Boolean? get() = status?.hearsItself
    override val wakeCode: ByteArray? get() = status?.wakeCode?.map { it.toByte() }?.toByteArray()
    override val screwReadout: Boolean get() = screwReader.present
    override val screw: MixtureScrew? get() = screwNow
    override val coilReadout: Boolean get() = screwReader.coils
    override val coils: CoilReadout? get() = coilsNow

    // ----------------------------------------------------------------- frames

    private fun resetClock() {
        clock.reset()
        offsetNow = Long.MAX_VALUE; offsetBefore = Long.MAX_VALUE; offsetSince = 0L
    }

    private fun place(boxMicros: Long, arrived: Long): Long {
        val boxNanos = (clock.seconds(boxMicros) * 1e9).toLong()
        if (offsetSince == 0L) offsetSince = arrived
        if (arrived - offsetSince > 15_000_000_000L) { offsetBefore = offsetNow; offsetNow = Long.MAX_VALUE; offsetSince = arrived }
        offsetNow = minOf(offsetNow, arrived - boxNanos)
        return boxNanos + minOf(offsetNow, offsetBefore)
    }

    /** Takes one frame off the link and files it. False if nothing came. */
    private fun pump(timeoutMs: Long): Boolean {
        val raw = try {
            channel.receive(timeoutMs)
        } catch (e: LinkLostException) {
            linkLost = true
            lost = true
            throw e
        } ?: return false
        val arrived = System.nanoTime()
        when (val f = BoxLink.parse(raw)) {
            is BoxFrame.Status -> {
                if (f.uptimeS < lastUptime - 2) {           // the box itself restarted
                    log("The box restarted")
                    resetClock()
                }
                lastUptime = f.uptimeS
                val was = status?.state
                status = f
                if (f.state != was) log("Box: ${describe(f)}")
                if (f.state == BoxState.POLLING) { if (was != BoxState.POLLING && was != BoxState.TEST) live.reset() }
                else if (f.state != BoxState.TEST && was == BoxState.POLLING) lost = true
            }
            is BoxFrame.Vars -> { if (f.tag == BoxLink.TAG_SWEEP) live.vars(f) else vars += f }
            is BoxFrame.Analog -> analog = f
            is BoxFrame.Sample -> {
                if (lastSeq >= 0) missed += ((f.seq - lastSeq - 1) and 0xFFFF).coerceAtMost(1000)
                lastSeq = f.seq
                val d = live.sample(f)
                if (d != null) {
                    val a = analog?.takeIf { it.seq == f.seq }
                    val full = if (a == null) d else {
                        val v = listOf(a.volts(0), a.volts(1))
                        d.copy(wb1Volts = v[0], wb2Volts = v[1],
                            lambda1 = v[0]?.let { cal[0]?.lambda(it) }, lambda2 = v[1]?.let { cal[1]?.lambda(it) })
                    }
                    if (ready.size >= 600) ready.pollFirst()          // nobody is reading: keep the newest
                    ready += Sampled(full, place(f.boxMicros, arrived))
                }
            }
            is BoxFrame.Test -> tests += f
            is BoxFrame.Nak -> naks += f
            is BoxFrame.Stats -> {
                stats = f
                log("Box timing over ${f.requests} requests: ${f.meanPeriodUs} us each (%.2f ticks of the ECU), longest ${f.maxPeriodUs} us, ".format(f.meanPeriodUs / 4096.0) +
                    "${f.timeouts} unanswered, ${f.framesDropped} frames dropped by the box, $missed lost on the way")
                missed = 0
            }
            is BoxFrame.Calibration -> boxCal = f
            null -> log("Frame not understood: ${raw.hex()}")
        }
        return true
    }

    private fun describe(s: BoxFrame.Status): String = when (s.state) {
        BoxState.BOOT -> "starting"
        BoxState.LISTENING -> "waiting for the ECU"
        BoxState.HANDSHAKE -> "handshake"
        BoxState.POLLING -> "polling" + (s.wakeCode?.let { c -> ", wake-up code " + c.joinToString(" ") { it.hex2() } } ?: "")
        BoxState.TEST -> "running a test"
        BoxState.LOST -> "lost the ECU"
        BoxState.LINE_FAULT -> "cannot hear its own bytes"
        BoxState.UNKNOWN -> "in a state this app does not know"
    }

    private fun awaitFrames(timeoutMs: Long, done: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (!done()) {
            val left = (deadline - System.nanoTime()) / 1_000_000
            if (left <= 0) return false
            pump(minOf(left, 200))
        }
        return true
    }

    // ---------------------------------------------------------------- session

    override fun connect(waitForKeyMs: Long, status: (String) -> Unit, cancelled: () -> Boolean) {
        val deadline = System.nanoTime() + waitForKeyMs * 1_000_000
        if (linkLost) {
            val again = reopen ?: throw LinkLostException("The link to the box dropped")
            log("The link to the box dropped. Looking for it again")
            status("Looking for the box again")
            runCatching { channel.close() }
            while (true) {
                if (cancelled()) throw EcuException("Cancelled")
                try {
                    channel = again(status, cancelled)
                    break
                } catch (e: EcuException) {
                    if (cancelled()) throw EcuException("Cancelled")
                    if (System.nanoTime() > deadline) throw LinkLostException("The link to the box dropped and it could not be found again")
                    Thread.sleep(1_000)
                }
            }
            linkLost = false
            linkDrops++
            lastSeq = -1
            resetClock()
            log("Link to the box is back")
        }
        lost = false
        ready.clear()
        this.status = null
        channel.send(BoxLink.hello())
        var said: BoxState? = null
        var helloAt = System.nanoTime()
        while (true) {
            if (cancelled()) throw EcuException("Cancelled")
            if (System.nanoTime() > deadline) throw EcuException(
                when (this.status?.state) {
                    null -> "The box did not answer"
                    BoxState.LINE_FAULT -> "The box cannot hear its own bytes, so nothing is reaching the diagnostic line. " +
                        "Check the box's 12 V supply and its K-line wire."
                    else -> "The box is working but the ECU does not answer it. Check the ignition is on with the kill " +
                        "switch at RUN and that the fuel pump primes at key-on. If it does not prime, the ECU is not running."
                }
            )
            pump(200)
            val s = this.status
            if (s == null) {
                if (System.nanoTime() - helloAt > 1_000_000_000L) { channel.send(BoxLink.hello()); helloAt = System.nanoTime() }
                continue
            }
            if (s.protocol != BoxLink.PROTOCOL_VERSION) log("The box speaks link version ${s.protocol}; this app knows ${BoxLink.PROTOCOL_VERSION}")
            if (s.state == BoxState.POLLING) break
            if (s.state != said) {
                said = s.state
                status(when (s.state) {
                    BoxState.LINE_FAULT -> "The box cannot hear itself on the K-line. Check its 12 V supply"
                    BoxState.LISTENING, BoxState.LOST, BoxState.HANDSHAKE -> "Box found. Waiting for the ECU: ignition on, kill switch to RUN"
                    else -> "Box found"
                })
            }
        }
        lost = false
        log("Box firmware ${this.status?.firmware}, link version ${this.status?.protocol}" +
            if (this.status?.warmBoot == true) ". It restarted by itself since power-on" else "")
        if (this.status?.setUp == false) log("The box has not been set up: it shows readings and takes no tests or settings")
        else sendCalibration()
        status("Connected")
    }

    /** Tells the box the calibration in use here, so its wifi page and AiM output agree with the app. */
    private fun sendCalibration() {
        cal = calibration().let { listOf(it.getOrNull(0), it.getOrNull(1)) }
        for (ch in 0..1) {
            boxCal = null
            channel.send(BoxLink.setCal(ch, cal[ch]))
            if (!awaitFrames(2_000) { boxCal != null }) { log("The box did not confirm the wideband calibration"); return }
        }
        cal.forEachIndexed { i, c -> if (c != null) log("Wideband ${i + 1}: ${c.label}") }
    }

    /** One or more requests through the box. The samples that arrive meanwhile are kept for [next]. */
    fun readVars(codes: List<Int>): Map<Int, Int> {
        val out = LinkedHashMap<Int, Int>()
        for (chunk in codes.chunked(BoxLink.MAX_VARS_PER_REQUEST)) {
            tag = tag % 255 + 1
            val t = tag
            vars.clear(); naks.clear()
            channel.send(BoxLink.readVars(t, chunk))
            val ok = awaitFrames(3_000) {
                naks.any { it.command == 0x11 && it.arg == t } || vars.lastOrNull { it.tag == t }?.more == false
            }
            naks.firstOrNull { it.command == 0x11 && it.arg == t }?.let {
                throw EcuException("The box could not read from the ECU (${it.reason.name.lowercase().replace('_', ' ')})")
            }
            if (!ok) throw EcuException("No answer from the box")
            for (v in vars.filter { it.tag == t }) for ((code, value) in v.values) out[code] = value
        }
        return out
    }

    override fun readPartNumber(): String {
        val got = readVars((Var.PART_NO_FIRST..Var.PART_NO_LAST).toList())
        return (Var.PART_NO_FIRST..Var.PART_NO_LAST).map { got[it] ?: 0 }
            .joinToString("") { if (it in 0x20..0x7E) it.toChar().toString() else "." }.trim()
    }

    override fun readFaults(): FaultReport {
        val raw = readVars(Faults.codes.toList())
        log("Fault bytes: " + raw.entries.joinToString(" ") { "${it.key.hex2()}=${it.value.hex2()}" })
        return Faults.report(raw)
    }

    override fun detectExtensions(): Boolean {
        screwReadAt = 0L; screwNow = null; coilsReadAt = 0L; coilsNow = null; vertReadAt = 0L; vertNow = null
        return screwReader.detect()
    }
    override fun readScrew(): MixtureScrew? = screwReader.read()
    override fun readCoils(): CoilReadout? = screwReader.readCoils()

    override fun next(): Sampled {
        while (ready.isEmpty()) {
            if (lost) throw EcuException("The box lost contact with the ECU")
            if (!awaitFrames(1_500) { ready.isNotEmpty() || lost }) throw EcuException("Nothing from the box")
        }
        // the screw only moves when someone turns it: once a second is plenty
        if (screwReader.present && System.nanoTime() - screwReadAt >= 1_000_000_000L) {
            screwReadAt = System.nanoTime()
            screwNow = screwReader.read()
        }
        if (screwReader.coils && System.nanoTime() - coilsReadAt >= COIL_EVERY_NANOS) {
            coilsReadAt = System.nanoTime()
            coilsNow = screwReader.readCoils()
        }
        if (screwReader.vertInjector && System.nanoTime() - vertReadAt >= VERT_EVERY_NANOS) {
            vertReadAt = System.nanoTime()
            vertNow = screwReader.readVertInjector()
        }
        val s = ready.pollFirst()
        var d = s.data
        if (screwReader.vertInjector && d.injectorVertMs == null) d = d.copy(injectorVertMs = vertNow)
        if (screwReader.present) d = d.copy(screw = screwNow?.position)
        if (screwReader.coils) d = d.copy(coils = coilsNow)
        return if (d === s.data) s else Sampled(d, s.atNanos)
    }

    override fun resetPolling() { ready.clear() }

    override fun runTest(test: ActuatorTest, progress: (String) -> Unit, cancelRequested: () -> Boolean): TestOutcome {
        tests.clear(); naks.clear()
        progress("Entering test mode")
        channel.send(BoxLink.runTest(test))
        var cancelSent = false
        var running = false
        val deadline = System.nanoTime() + (test.timeoutMs + 8_000) * 1_000_000
        var result: BoxFrame.Test? = null
        while (result == null) {
            if (System.nanoTime() > deadline) throw EcuException("${test.title}: no result from the box before the timeout")
            if (!cancelSent && cancelRequested()) {
                channel.send(BoxLink.cancelTest())
                cancelSent = true
                progress("${test.title}: cancelling")
            }
            pump(150)
            naks.pollFirst()?.let { n ->
                if (n.command == 0x12) throw EcuException(when (n.reason) {
                    BoxNak.NOT_ALLOWED -> "The box does not run test ${test.code.hex2()}h"
                    BoxNak.NO_ECU -> "The box has no contact with the ECU"
                    BoxNak.BUSY -> "The box is busy with another test"
                    BoxNak.NOT_SET_UP -> BoxLink.HOW_TO_SET_UP
                    else -> "The box refused the test"
                })
            }
            while (true) {
                val t = tests.pollFirst() ?: break
                if (t.code != test.code) continue
                if (t.phase == BoxTestPhase.RUNNING) {
                    if (!running) progress("${test.title}: running")
                    running = true
                } else result = t
            }
        }
        // The ECU warm-resets after a test and the box finds it again by itself. Wait for that,
        // so that whatever is asked next has an ECU to answer it.
        lost = false
        awaitFrames(20_000) { status?.state == BoxState.POLLING || status?.state == BoxState.LINE_FAULT }
        lost = status?.state != BoxState.POLLING
        ready.clear()
        return when (result.phase) {
            BoxTestPhase.PASSED -> TestOutcome.PASSED
            BoxTestPhase.FAILED -> TestOutcome.FAILED
            BoxTestPhase.CANCELLED -> TestOutcome.CANCELLED
            BoxTestPhase.ENGINE_TURNING -> throw EcuException("The engine is turning, and the ECU ignores test mode while it is. Stop the engine and try again.")
            BoxTestPhase.REFUSED -> throw EcuException(
                if (result.reply == null) "No answer to the test mode request. The ECU ignores it while the engine is turning: stop the engine and try again."
                else "ECU did not accept test mode (it answered ${result.reply.hex2()}h). It refuses while the engine is turning.")
            BoxTestPhase.NOT_ACKED -> throw EcuException("ECU did not acknowledge test ${test.code.hex2()}h")
            else -> throw EcuException("${test.title}: no result from the ECU before the timeout")
        }
    }

    override fun stillConnected(): Boolean = !lost && status?.state == BoxState.POLLING

    override fun recalibrate() = sendCalibration()

    override fun close() = channel.close()
}
