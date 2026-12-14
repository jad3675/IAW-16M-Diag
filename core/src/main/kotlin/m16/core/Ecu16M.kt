package m16.core

/**
 * Diagnostic session with an IAW 1.6M.
 *
 * Handshake: the ECU announces itself at power-on with a 6-byte code at 1200 baud (55h, four key
 * bytes, checksum). The tester answers 0F AA CC at 1200 baud with roughly 110 ms between bytes
 * (the ECU rejects gaps outside about 85..131 ms), after which the ECU moves to 7812.5 baud.
 * From then on a request is one byte (01h..30h) and the reply is one byte.
 *
 * On a single-wire K-line every byte the tester sends is also read back by the tester. Whether
 * that echo is present is detected straight after the handshake, from how the first requests behave.
 */
class Ecu16M(
    private val t: Transport,
    private val log: (String) -> Unit = {},
) {
    var echo: Boolean = false
        private set
    var wakeCode: ByteArray? = null
        private set

    /**
     * Whether the adapter read back the handshake bytes it sent. A K-line adapter always does,
     * because sending and receiving share one wire, so false means its line driver has no power
     * or is not connected. Null until a handshake has been tried.
     */
    var heardOwnBytes: Boolean? = null
        private set

    private var lastRxNanos = 0L

    companion object {
        const val BAUD_INIT = 1200
        const val BAUD_DIAG = 7812
        val INIT_BYTES = byteArrayOf(0x0F, 0xAA.toByte(), 0xCC.toByte())
        const val INIT_GAP_MS = 108L
        const val REPLY_TIMEOUT_MS = 300
        /**
         * Pause between a reply and the next request. The ECU does not need one: it receives on an
         * interrupt and sends its reply from a 4.096 ms tick, so every millisecond spent here risks
         * missing a tick and costing a whole one.
         */
        const val MIN_GAP_AFTER_REPLY_MS = 0L
        /** The ECU answers from its real time interrupt, so a request costs a whole number of these. */
        const val ECU_TICK_MS = 4.096
        private const val TIMING_REPORT_EVERY = 1000
    }

    private fun sleep(ms: Long) {
        if (ms > 0) Thread.sleep(ms)
    }

    private fun sleepUntil(nanos: Long) {
        val ms = (nanos - System.nanoTime()) / 1_000_000
        sleep(ms)
        while (System.nanoTime() < nanos) Thread.onSpinWait()
    }

    // ---------------------------------------------------------------- connect

    /**
     * Tries, in order: an ECU already in diagnostic mode, an ECU that is powered but idle, and
     * finally waits for the power-on wake-up code while the user cycles the key.
     */
    fun connect(waitForKeyMs: Long, status: (String) -> Unit, cancelled: () -> Boolean = { false }) {
        streaming = false
        frameBuf.clear()
        status("Checking for an ECU already in diagnostic mode")
        t.setBaud(BAUD_DIAG)
        sleep(40)
        t.purge()
        if (probeUnknownEcho() && believable()) {
            log("ECU answered at $BAUD_DIAG baud without a handshake")
            status("Connected")
            return
        }

        status("Trying handshake")
        if (handshake()) {
            status("Connected")
            return
        }

        status(
            if (heardOwnBytes == false) "The adapter cannot hear itself. Check its 12 V and ground clips, then the ignition"
            else "Turn the ignition off, wait five seconds, then on (kill switch to RUN)"
        )
        // The wake-up code is only sent once, at power-on, and is easy to miss. So alternate:
        // listen for it for a few seconds, and if nothing came, try the handshake anyway.
        val deadline = System.nanoTime() + waitForKeyMs * 1_000_000
        var sawWake = false
        while (System.nanoTime() < deadline && !cancelled()) {
            t.setBaud(BAUD_INIT)
            sleep(40)
            t.purge()
            val left = (deadline - System.nanoTime()) / 1_000_000
            val code = waitForWakeCode(minOf(3_000, maxOf(left, 1)), cancelled)
            if (cancelled()) break
            if (code != null) {
                wakeCode = code
                sawWake = true
                log("Wake-up code: ${code.hex()}")
                sleep(600)
                status("Wake-up received, sending handshake")
            }
            if (handshake()) {
                status("Connected")
                return
            }
            if (code != null) status("Handshake not accepted, retrying. Cycle the ignition again if this persists")
        }
        throw EcuException(
            when {
                cancelled() -> "Cancelled"
                sawWake -> "ECU sent its wake-up code but did not accept the handshake"
                heardOwnBytes == false ->
                    "The adapter cannot hear its own bytes, so nothing is reaching the diagnostic line. " +
                        "A K-line adapter's line driver runs from the bike's battery: check its 12 V and ground clips."
                else ->
                    "No answer from the ECU. The adapter itself is working. Check the ignition is on with the kill " +
                        "switch at RUN, the 3-pin plug is fully home, and that the fuel pump primes at key-on. " +
                        "If it does not prime, the ECU is not running."
            }
        )
    }

    private fun waitForWakeCode(timeoutMs: Long, cancelled: () -> Boolean): ByteArray? {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        val buf = ArrayList<Byte>()
        while (System.nanoTime() < deadline && !cancelled()) {
            val got = t.read(1, 100)
            if (got.isEmpty()) continue
            buf += got.toList()
            // collect whatever else is in flight; the six bytes can be spread over a while
            val more = t.read(16, 400)
            buf += more.toList()
            log("RX @1200: ${buf.toByteArray().hex()}")
            val start = buf.indexOf(0x55.toByte())
            if (start >= 0 && buf.size - start >= 6) {
                val code = buf.subList(start, start + 6).toByteArray()
                val sum = code.take(5).sumOf { it.toInt() and 0xFF } and 0xFF
                if (sum != (code[5].toInt() and 0xFF)) log("Wake-up checksum mismatch (expected ${sum.hex2()}), carrying on")
                return code
            }
            if (buf.size > 64) buf.clear()
        }
        return null
    }

    private fun handshake(): Boolean {
        t.setBaud(BAUD_INIT)
        sleep(40)
        t.purge()
        val t0 = System.nanoTime()
        for ((i, b) in INIT_BYTES.withIndex()) {
            sleepUntil(t0 + i * INIT_GAP_MS * 1_000_000)
            t.write(byteArrayOf(b))
        }
        log("TX @1200: ${INIT_BYTES.hex()}")
        sleep(150)
        val back = t.read(16, 20)
        // The three bytes should be in what came back, in order, whatever else the ECU mixed in.
        var want = 0
        for (b in back) if (want < INIT_BYTES.size && b == INIT_BYTES[want]) want++
        heardOwnBytes = want == INIT_BYTES.size
        log("Handshake readback: ${if (back.isEmpty()) "nothing" else back.hex()}" +
            if (heardOwnBytes == true) "" else " (the adapter did not hear its own bytes)")
        t.setBaud(BAUD_DIAG)
        sleep(40)
        t.purge()
        // What came back during the handshake cannot be trusted to show whether the line echoes:
        // if the ignition was switched on a moment ago, the ECU's own power-on bytes are mixed in
        // with it. So the question is settled afterwards, by watching how real requests behave.
        val ok = probeUnknownEcho() && believable()
        if (ok) log("Line echo ${if (echo) "present" else "absent"}")
        return ok
    }

    private fun probe(): Boolean {
        repeat(3) {
            try {
                readVarOnce(Var.BATTERY)
                return true
            } catch (e: EcuException) {
                sleep(60)
                t.purge()
            }
        }
        return false
    }

    /**
     * A dead or unpowered line does not read as silence. Stray pulses come back as FFh, or FFh with
     * one bit knocked out, and they come back once per byte sent, which looks just like an ECU
     * answering. A running ECU never answers everything that way: battery voltage, throttle and
     * spark advance alone rule it out. So a handful of values are read and the session is refused
     * if they are all of that kind.
     */
    private fun believable(): Boolean {
        val codes = intArrayOf(Var.BATTERY, Var.WATER_TEMP, Var.AIR_TEMP, Var.TPS, Var.BARO, Var.ADVANCE)
        val got = try {
            codes.map { readVarOnce(it) }
        } catch (e: EcuException) {
            log("The answers stopped straight away (${e.message}); not treating that as an ECU")
            return false
        }
        val noise = got.count { Integer.bitCount(it xor 0xFF) <= 1 }
        if (noise >= codes.size - 1) {
            log("Replies ${got.joinToString(" ") { it.hex2() }} are line noise, not an ECU: " +
                "the adapter has no 12 V supply or the diagnostic line is not connected")
            return false
        }
        return true
    }

    /** Used before any handshake, when it is not yet known whether the line echoes. */
    private fun probeUnknownEcho(): Boolean {
        val seen = ArrayList<String>()
        val ok = probeUnknownEcho(seen)
        if (!ok && seen.any { !it.endsWith("nothing") }) log("No usable answer at $BAUD_DIAG baud: ${seen.joinToString(", ")}")
        return ok
    }

    private fun probeUnknownEcho(seen: MutableList<String>): Boolean {
        fun ask(code: Int): ByteArray {
            t.purge()
            t.write(byteArrayOf(code.toByte()))
            val r = t.read(2, 150)
            seen += "${code.hex2()}h got ${if (r.isEmpty()) "nothing" else r.hex()}"
            sleep(MIN_GAP_AFTER_REPLY_MS)
            return r
        }
        val a = ask(Var.BATTERY)
        if (a.size == 2 && (a[0].toInt() and 0xFF) == Var.BATTERY) {
            val b = ask(Var.WATER_TEMP)
            if (b.size == 2 && (b[0].toInt() and 0xFF) == Var.WATER_TEMP) {
                echo = true
                return true
            }
            return false
        }
        if (a.size == 1) {
            val b = ask(Var.WATER_TEMP)
            val onlyEchoes = (a[0].toInt() and 0xFF) == Var.BATTERY && b.size == 1 && (b[0].toInt() and 0xFF) == Var.WATER_TEMP
            if (b.size == 1 && !onlyEchoes) {
                val c = ask(Var.BATTERY)
                // the same value asked for twice should come back the same, give or take a count of drift
                if (c.size == 1 && kotlin.math.abs((c[0].toInt() and 0xFF) - (a[0].toInt() and 0xFF)) <= 2) {
                    echo = false
                    return true
                }
            }
        }
        return false
    }

    // ------------------------------------------------------------------ reads

    private fun gapAfterReply() {
        val since = (System.nanoTime() - lastRxNanos) / 1_000_000
        sleep(MIN_GAP_AFTER_REPLY_MS - since)
    }

    private var timedRequests = 0
    private var turnaroundNanos = 0L
    private var answerNanos = 0L

    /**
     * Keeps a running account of where each request's time goes and writes it to the log now and
     * then: [turnaround] is ours (reply in hand to next request sent), [answer] is the wire and the ECU.
     */
    private fun noteTiming(turnaround: Long, answer: Long) {
        if (turnaround > 50_000_000L) return   // a pause between samples, not part of a burst
        turnaroundNanos += turnaround; answerNanos += answer
        if (++timedRequests < TIMING_REPORT_EVERY) return
        val ours = turnaroundNanos / 1e6 / timedRequests
        val theirs = answerNanos / 1e6 / timedRequests
        log("Timing over $timedRequests requests: %.1f ms each (%.1f ticks of the ECU): %.1f ms from reply to next request, %.1f ms from request to reply"
            .format(ours + theirs, (ours + theirs) / ECU_TICK_MS, ours, theirs))
        timedRequests = 0; turnaroundNanos = 0; answerNanos = 0
    }

    private fun readVarOnce(code: Int): Int {
        require(code in 1..Var.LAST_VALID) { "request code out of range" }
        check(!streaming) { "the ECU answers no requests while it streams" }
        gapAfterReply()
        val sent = System.nanoTime()
        t.write(byteArrayOf(code.toByte()))
        val need = if (echo) 2 else 1
        val r = t.read(need, REPLY_TIMEOUT_MS)
        val got = System.nanoTime()
        if (lastRxNanos != 0L && r.size == need) noteTiming(sent - lastRxNanos, got - sent)
        lastRxNanos = got
        if (r.size < need) throw EcuException("No reply to request ${code.hex2()}h")
        if (echo && (r[0].toInt() and 0xFF) != code) throw EcuException("Garbled echo for request ${code.hex2()}h: ${r.hex()}")
        return r[need - 1].toInt() and 0xFF
    }

    @Synchronized
    fun readVar(code: Int): Int {
        try {
            return readVarOnce(code)
        } catch (e: EcuException) {
            sleep(30)
            t.purge()
            return readVarOnce(code)
        }
    }

    fun readWord(msbCode: Int, lsbCode: Int): Int = (readVar(msbCode) shl 8) or readVar(lsbCode)

    /**
     * The ECU serves each half of a 16-bit value straight from RAM on separate requests, so the
     * value can change in between and the halves no longer belong together. Reading the high byte
     * again afterwards shows whether that happened; if it did, the low byte is fetched again.
     */
    fun readWordStable(msbCode: Int, lsbCode: Int): Int {
        val h1 = readVar(msbCode)
        val l = readVar(lsbCode)
        val h2 = readVar(msbCode)
        return if (h1 == h2) (h1 shl 8) or l else (h2 shl 8) or readVar(lsbCode)
    }

    fun readLive(): LiveData = LiveData(
        rpm = Scale.rpm(readWordStable(Var.REV_MSB, Var.REV_LSB)),
        injectorMs = Scale.injectorMs(readWordStable(Var.INJ_MSB, Var.INJ_LSB)),
        advanceDeg = Scale.advance(readVar(Var.ADVANCE)),
        baroMmHg = Scale.baro(readVar(Var.BARO).also { baroCounts = it }), baroRaw = baroCounts,
        airTempC = Scale.temp(readVar(Var.AIR_TEMP)),
        waterTempC = Scale.temp(readVar(Var.WATER_TEMP)),
        tpsRaw = readVar(Var.TPS),
        batteryV = Scale.battery(readVar(Var.BATTERY)),
        tpsTrimRaw = readVar(Var.TPS_TRIM),
        fgstat = readVar(Var.FGSTAT),
    )

    fun readFaults(): FaultReport {
        stopStream()
        val raw = LinkedHashMap<Int, Int>()
        for (c in Faults.codes) raw[c] = readVar(c)
        log("Fault bytes: " + raw.entries.joinToString(" ") { "${it.key.hex2()}=${it.value.hex2()}" })
        return Faults.report(raw)
    }

    private var baroCounts = 0

    private val extension = ChipExtension({ codes -> codes.associateWith { readVar(it) } }, log)

    /** True once [detectExtensions] has found a chip that reports the mixture screw. */
    val screwReadout: Boolean get() = extension.present

    /** True once [detectExtensions] has found a chip that reports the coils. */
    val coilReadout: Boolean get() = extension.coils

    /** See [ChipExtension.detect]. */
    fun detectExtensions(): Boolean { stopStream(); return extension.detect() }

    /** The old name, from when the screw was all a chip could add. */
    fun detectScrewReadout(): Boolean = detectExtensions() && screwReadout

    /** The screw as it stands now, or null when the chip cannot report it. Two requests. */
    fun readScrew(): MixtureScrew? = extension.read()

    /** The coils as they stand now, or null when the chip cannot report them. */
    fun readCoils(): CoilReadout? = extension.readCoils()
    /** True if the chip reports the vertical injector (the stock table only has the horizontal one). */
    val vertInjectorReadout: Boolean get() = extension.vertInjector
    fun readVertInjector(): Double? = extension.readVertInjector()

    /** The screw from a stream frame, with what was learned about it when the chip was detected. */
    fun screwFromStream(v: Map<String, Int>): MixtureScrew? = extension.screwFrom(v.getValue("screw"), v.getValue("screw_in_use"))

    // ---------------------------------------------------------------- stream

    /** True once [detectExtensions] has found a chip that can stream. */
    val canStream: Boolean get() = extension.stream

    /** True while the ECU is streaming and the line is at [Stream.BAUD]. No requests then. */
    var streaming = false
        private set
    private val frameBuf = ArrayList<Int>()
    private var lastKeepNanos = 0L
    private var lastSeq = -1
    /** Frames that went missing between ones that arrived, since the stream started. */
    var framesMissed = 0
        private set

    /**
     * Asks a chip that can stream to start. True once a good frame has arrived at the fast speed;
     * false, with the line back at the normal speed and requests working, if anything about it
     * does not work (the cable cannot hold 250,000 baud, say).
     */
    @Synchronized
    fun startStream(): Boolean {
        if (streaming) return true
        t.purge()
        val ack = sendForReply(Stream.START, REPLY_TIMEOUT_MS)
        if (ack != Stream.ACK) {
            log("No stream: the ECU answered ${ack?.let { it.hex2() + "h" } ?: "nothing"} to 50h")
            return false
        }
        // The ECU changes speed on the tick after its 5Ah has gone, so within about 8 ms.
        sleep(15)
        t.setBaud(Stream.BAUD)
        t.purge()
        frameBuf.clear(); lastSeq = -1; framesMissed = 0
        streaming = true
        lastKeepNanos = System.nanoTime()
        val first = runCatching { readFrame(400) }.getOrNull()
        if (first != null) {
            log("Streaming at 250,000 baud: a frame every %.1f ms".format(Stream.FRAME_MS))
            return true
        }
        log("The chip agreed to stream but no good frame arrived at 250,000 baud (the cable may not manage that speed); polling instead")
        stopStream()
        return false
    }

    /**
     * The next frame, as values by name. Says the tester is still there every half second, just
     * after a frame, when the ECU is listening. Throws [EcuException] if none arrives in time.
     */
    @Synchronized
    fun readFrame(timeoutMs: Int = 300): Map<String, Int> {
        check(streaming)
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            Stream.take(frameBuf)?.let { (seq, v) ->
                if (lastSeq >= 0) framesMissed += ((seq - lastSeq - 1) and 0xFF)
                lastSeq = seq
                val now = System.nanoTime()
                if (now - lastKeepNanos >= Stream.KEEP_EVERY_MS * 1_000_000) {
                    t.write(byteArrayOf(Stream.KEEP.toByte()))
                    lastKeepNanos = now
                }
                return v
            }
            val left = ((deadline - System.nanoTime()) / 1_000_000).toInt()
            if (left <= 0) throw EcuException("No stream frame for $timeoutMs ms")
            val got = t.read(64, minOf(left, 20))
            for (b in got) frameBuf += b.toInt() and 0xFF
            if (frameBuf.size > 4096) frameBuf.subList(0, frameBuf.size - 256).clear()
        }
    }

    /**
     * Ends the stream and puts the line back at the normal speed. The ECU only hears the stop in
     * the gap after a frame, so it is sent straight after one, a few times if need be. If it never
     * takes, the ECU stops by itself two seconds after the last keep-alive.
     */
    @Synchronized
    fun stopStream() {
        if (!streaming) return
        var stopped = false
        for (attempt in 1..8) {
            runCatching { readFrame(100) }
            t.write(byteArrayOf(Stream.STOP.toByte()))
            sleep(25)
            t.purge(); frameBuf.clear()
            if (t.read(1, 45).isEmpty()) { stopped = true; break }
        }
        streaming = false
        t.setBaud(BAUD_DIAG)
        sleep(10)
        t.purge()
        if (!stopped) {
            log("The ECU did not take the stop; waiting for it to stop by itself")
            sleep(2_300)
            t.purge()
        }
        if (framesMissed > 0) log("Stream ended; $framesMissed frames went missing")
        lastRxNanos = 0L
    }

    /** Forget a stream without asking the ECU anything: after it has reset, it is not streaming. */
    fun forgetStream() {
        if (!streaming) return
        streaming = false
        frameBuf.clear()
        t.setBaud(BAUD_DIAG)
        t.purge()
    }

    fun readPartNumber(): String {
        stopStream()
        val sb = StringBuilder()
        for (c in Var.PART_NO_FIRST..Var.PART_NO_LAST) {
            val v = readVar(c)
            sb.append(if (v in 0x20..0x7E) v.toChar() else '.')
        }
        return sb.toString().trim()
    }

    // ------------------------------------------------------------------ tests

    private fun readEcuByte(timeoutMs: Int): Int? {
        val r = t.read(1, timeoutMs)
        return if (r.isEmpty()) null else r[0].toInt() and 0xFF
    }

    /** Sends one byte, swallows the line echo if there is one, then returns the ECU's own reply. */
    private fun sendForReply(b: Int, timeoutMs: Int): Int? {
        t.write(byteArrayOf(b.toByte()))
        if (echo) {
            val e = readEcuByte(REPLY_TIMEOUT_MS) ?: return null
            if (e != b) log("Unexpected line echo ${e.hex2()} for ${b.hex2()}")
        }
        return readEcuByte(timeoutMs)
    }

    /**
     * Runs one actuator test. The ECU refuses test mode while the engine is turning, shuts its
     * outputs down for the duration, and warm-resets when test mode is left.
     */
    @Synchronized
    fun runTest(test: ActuatorTest, progress: (String) -> Unit, cancelRequested: () -> Boolean): TestOutcome {
        stopStream()
        gapAfterReply()
        t.purge()
        progress("Entering test mode")
        val a = sendForReply(0xAA, 600)
        log("Test mode request: reply ${a?.hex2() ?: "none"}")
        if (a == null) throw EcuException("No answer to the test mode request. The ECU ignores it while the engine is turning: stop the engine and try again.")
        if (a != 0xAA) throw EcuException("ECU did not accept test mode (it answered ${a.hex2()}h). It refuses while the engine is turning.")

        val c = sendForReply(test.code, 600)
        log("Test ${test.code.hex2()}h: reply ${c?.hex2() ?: "none"}")
        if (c != test.code) {
            leaveTestMode()
            throw EcuException("ECU did not acknowledge test ${test.code.hex2()}h")
        }

        progress("${test.title}: running")
        val deadline = System.nanoTime() + test.timeoutMs * 1_000_000
        var cancelSent = false
        var outcome: TestOutcome? = null
        while (System.nanoTime() < deadline) {
            if (!cancelSent && cancelRequested()) {
                t.write(byteArrayOf(0xFF.toByte()))
                if (echo) readEcuByte(REPLY_TIMEOUT_MS)
                cancelSent = true
                progress("${test.title}: cancelling")
            }
            val r = readEcuByte(150) ?: continue
            log("Test result byte: ${r.hex2()}")
            outcome = when {
                cancelSent -> TestOutcome.CANCELLED
                r == 0xFF -> TestOutcome.PASSED
                r == 0xEE -> TestOutcome.FAILED
                else -> null
            }
            if (outcome != null) break
        }
        leaveTestMode()
        if (outcome == null) throw EcuException("${test.title}: no result from the ECU before the timeout")
        return outcome
    }

    private fun leaveTestMode() {
        val r = sendForReply(0xFF, 600)
        log("Leave test mode: reply ${r?.hex2() ?: "none"}")
        sleep(900) // the ECU warm-resets here
        t.purge()
        lastRxNanos = System.nanoTime()
    }

    /** True if the ECU still answers after a test. If not, the caller should run [connect] again. */
    fun stillConnected(): Boolean = if (streaming) runCatching { readFrame(300) }.isSuccess else probe()
}
