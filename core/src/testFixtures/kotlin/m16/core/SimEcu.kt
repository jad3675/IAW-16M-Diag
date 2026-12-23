package m16.core

import java.util.concurrent.LinkedBlockingDeque
import kotlin.math.sin

/**
 * A stand-in for a Ducati 1.6M on the end of a K-line cable. Follows the firmware's behaviour:
 * wake-up code at power-on, timed 0F AA CC handshake at 1200 baud, single-byte variable requests
 * at 7812 baud, AAh test mode with echoed test codes and an FFh/EEh result, warm reset on exit.
 */
class SimEcu(
    private val lineEcho: Boolean = true,
    private val testTimeScale: Double = 1.0,
    /**
     * Zero answers each request two milliseconds later, which is all the app needs. Set to 4.096
     * and the replies leave on that tick, as the real ECU's do, and each byte takes its ten bit
     * times on the wire: for anything that must keep step with the ECU.
     */
    tickMs: Double = 0.0,
) : Transport {
    private val tickNanos = (tickMs * 1_000_000).toLong()
    private val byteNanos = 1_280_000L   // ten bits at 7812.5 baud
    override val description = "Simulated 1.6M" + if (lineEcho) " (single-wire echo)" else ""

    private class Pending(val at: Long, val byte: Int, val baud: Int)

    private val rx = LinkedBlockingDeque<Pending>()
    private var hostBaud = 1200
    private var closed = false

    // ECU state
    @Volatile var powered = false
        private set
    @Volatile var engineRunning = false
    /** With the engine running, wander around the map as if the bike were being ridden. */
    @Volatile var riding = false
    /** Both temperature sensors read FFh, as they do when disconnected. */
    /** A chip carrying the screw readout patch, and the screw as that chip reports it. */
    @Volatile var screwPatch = false
    @Volatile var screw = 0x80
    @Volatile var screwAtKeyOn = 0x80
    @Volatile var screwInUse = false
    /** A chip carrying the diagnostic extension (version 2), which adds the coil readout above 30h. */
    @Volatile var coilPatch = false
    @Volatile var coilDwellTicks = intArrayOf(1560, 1640)
    @Volatile var coilChargeTicks = intArrayOf(1210, 1330)
    @Volatile var coilMultiplier = intArrayOf(0xA0, 0xA8)
    @Volatile var dwellBase = 39
    private val lastAnswered: Int get() = if (coilPatch) Var.LAST_VALID else Var.LAST_STOCK

    /** A 1.5M has no entry for 0Ch to 0Eh or for 29h and 2Ah, and says nothing when asked: seen in an emulated Monster 900 i.e. chip. */
    private fun answers(code: Int) = !is15M || (code !in 0x0C..0x0E && code != 0x29 && code != 0x2A)
    /** A chip with version 3 of the extension, which streams (see [Stream]). Implies [coilPatch]. */
    @Volatile var streamPatch = false
        set(v) { field = v; if (v) coilPatch = true }
    /** A chip with version 4 of the extension, which adds the vertical injector to the requests. Implies [streamPatch]. */
    @Volatile var vertPatch = false
        set(v) { field = v; if (v) streamPatch = true }
    /** The fastest the cable can carry: a cable that cannot hold the stream's speed garbles it. */
    @Volatile var cableMaxBaud = 1_000_000
    @Volatile var streaming = false
        private set
    /** Bytes the ECU took as a stop or keep-alive while streaming, and frames it sent. */
    @Volatile var streamFrames = 0
        private set
    private var streamStartsAt = 0L
    private var nextFrameAt = 0L
    private var keepUntil = 0L
    private var seq = 0
    private var stopping = false
    private val frameNanos = (Stream.FRAME_MS * 1_000_000).toLong()
    @Volatile var sensorsUnplugged = false
    private var ecuBaud = 1200
    private var connectIdx = 0
    private var lastCharNanos = 0L
    private var inDiag = false
    private var testStarted = false
    private var testCode = 0
    private var testEndsAt = 0L
    private var testCancelled = false
    private var bootNanos = System.nanoTime()

    var savedSensorErr = 0x10      // air temperature sensor
    var savedSensorSign = 0x00     // signal high: open circuit
    var savedOutputErr = 0x00
    var curSensorErr = 0x00
    val wakeCode = intArrayOf(0x55, 0xB0, 0x80, 0x80, 0x80, 0x85)
    private val partNo = "16M.B9 DEMO"

    private fun now() = System.nanoTime()
    private fun ms(n: Long) = n * 1_000_000

    @Synchronized
    fun powerOn() {
        powered = true
        streaming = false; stopping = false
        ecuBaud = 1200
        connectIdx = 0
        inDiag = false
        testStarted = false
        testCode = 0
        bootNanos = now()
        var at = now() + ms(300)
        for (b in wakeCode) {
            rx.add(Pending(at, b, 1200))
            at += ms(12)
        }
    }

    @Synchronized
    fun powerOff() {
        powered = false
        streaming = false
        inDiag = false
        testStarted = false
        rx.clear()
    }

    private fun ecuSend(b: Int, delayMs: Long = 2) {
        val at = if (tickNanos > 0 && ecuBaud != 1200) {
            // The request counts once its last bit is in; the reply starts on the next tick after that.
            val heard = now() + byteNanos - bootNanos
            (heard / tickNanos + 1) * tickNanos + bootNanos + byteNanos
        } else now() + ms(delayMs)
        rx.add(Pending(at, b and 0xFF, ecuBaud))
    }

    private fun variable(code: Int): Int {
        val t = (now() - bootNanos) / 1e9
        val ride = engineRunning && riding
        // throttle 0..1, squared so most of the time is spent at small openings, as on the road
        val th = if (ride) (0.45 + 0.4 * sin(t * 0.23) + 0.25 * sin(t * 0.71 + 1.0)).coerceIn(0.0, 1.0).let { it * it } else 0.0
        val rpm = when {
            !engineRunning -> 0
            ride -> 1500 + (8500 * (0.42 + 0.36 * sin(t * 0.13) + 0.14 * sin(t * 0.9)).coerceIn(0.0, 1.0)).toInt()
            else -> 1100 + (25 * sin(t * 0.6)).toInt() + (6 * sin(t * 2.3)).toInt()
        }
        val revWord = if (rpm == 0) 0xFFFF else (15_000_000 / rpm)
        val injWord = when {
            !engineRunning -> 0
            ride -> 900 + (2600 * th).toInt()
            else -> 1150 + (15 * sin(t * 0.5)).toInt()
        }
        val tpsRaw = if (ride) maxOf(8, MapGrid.rawForDeg(th * 80.0)) else 8
        val water = if (engineRunning) minOf(88.0, 22 + t * 0.6) else 22.0
        val air = 23 + if (engineRunning) minOf(9.0, t * 0.05) else 0.0
        val batt = if (engineRunning) 13.9 + 0.1 * sin(t * 0.7) else 12.5
        return when (code) {
            Var.REV_MSB -> revWord shr 8
            Var.REV_LSB -> revWord and 0xFF
            Var.INJ_MSB -> injWord shr 8
            Var.INJ_LSB -> injWord and 0xFF
            Var.ADVANCE -> when {
                !engineRunning -> 0
                ride -> (2 * minOf(36.0, 8 + rpm / 350.0)).toInt()
                else -> 16 + (1.4 * sin(t * 0.4)).toInt()
            }
            Var.BARO -> 234
            Var.AIR_TEMP -> if (sensorsUnplugged) 0xFF else air.toInt() + TEMP_OFFSET_C
            Var.WATER_TEMP -> if (sensorsUnplugged) 0xFF else water.toInt() + TEMP_OFFSET_C
            Var.TPS -> tpsRaw
            Var.BATTERY -> (batt / 0.0625).toInt()
            Var.TPS_TRIM -> 0x80
            Var.CUR_SENSOR_ERR -> curSensorErr
            Var.FGSTAT -> (if (engineRunning) 0x02 else 0) or 0x04 or (if (tpsRaw <= 8) 0x08 else 0)
            Var.SAVED_SENSOR_ERR -> savedSensorErr
            Var.SAVED_OUTPUT_ERR -> savedOutputErr
            Var.SAVED_SENSOR_SIGN -> savedSensorSign
            // a 1.5M holds ten characters of part number and then its chip's name
            in Var.PART_NO_FIRST..Var.PART_NO_LAST -> (if (is15M) "6160051100D" else partNo.padEnd(11))[code - Var.PART_NO_FIRST].code
            // the nine spare requests: one and the same byte from a stock chip, the screw from a patched one.
            // On a 1.5M the first seven carry the rest of the chip's name.
            in Var.SCREW..Var.SCREW_OFF -> if (is15M) "9903F26  "[code - Var.SCREW].code else if (!screwPatch && !coilPatch) 0x00 else when (code) {
                Var.SCREW -> screw
                Var.SCREW_KNEE_HI -> 0x20
                Var.SCREW_AT_KEY_ON -> screwAtKeyOn
                Var.SCREW_IN_USE -> if (screwInUse || kotlin.math.abs(screw - screwAtKeyOn) > MixtureScrew.ARM_COUNTS) { screwInUse = true; 0xFF } else 0
                Var.PATCH_MARK_1 -> 0x16
                Var.PATCH_MARK_2 -> 0x4D
                Var.PATCH_VERSION -> if (vertPatch) 0x04 else if (streamPatch) 0x03 else if (coilPatch) 0x02 else 0x01
                Var.SCREW_GAIN -> 0x80
                else -> 0x00
            }
            Var.PATCH_FEATURES -> (if (screwPatch) 0x01 else 0) or 0x02 or (if (streamPatch) 0x04 else 0) or (if (vertPatch) 0x08 else 0)
            Var.PATCH_TOP -> Var.LAST_VALID
            Var.COIL1_DWELL -> coilDwellTicks[0] shr 8
            Var.COIL1_DWELL + 1 -> coilDwellTicks[0] and 0xFF
            Var.COIL2_DWELL -> coilDwellTicks[1] shr 8
            Var.COIL2_DWELL + 1 -> coilDwellTicks[1] and 0xFF
            Var.COIL1_CHARGE -> coilChargeTicks[0] shr 8
            Var.COIL1_CHARGE + 1 -> coilChargeTicks[0] and 0xFF
            Var.COIL2_CHARGE -> coilChargeTicks[1] shr 8
            Var.COIL2_CHARGE + 1 -> coilChargeTicks[1] and 0xFF
            Var.COIL1_MULT -> coilMultiplier[0]
            Var.COIL2_MULT -> coilMultiplier[1]
            Var.DWELL_BASE -> dwellBase
            Var.COIL_STATUS -> 0x01
            Var.INJ_VERT_MSB -> if (vertPatch) (variable(Var.INJ_MSB) shl 8 or variable(Var.INJ_LSB)) * 103 / 100 shr 8 else 0xFF
            Var.INJ_VERT_LSB -> if (vertPatch) (variable(Var.INJ_MSB) shl 8 or variable(Var.INJ_LSB)) * 103 / 100 and 0xFF else 0xFF
            else -> 0
        } and 0xFF
    }

    /**
     * Makes this a 1.5M: the same handshake and readings, but the test codes of the 1.5M, so 81h
     * and 82h are the coils, 83h clears the faults, 84h is the purge valve, 85h the tach and 86h
     * the horizontal injector.
     */
    @Volatile var is15M = false
    /** Every test code this ECU has been asked to start, in order. */
    val testsStarted = java.util.concurrent.CopyOnWriteArrayList<Int>()

    /** The 1.6M test that does what [code] does on this ECU, or 0 for one the 1.6M has no like of. */
    private fun as16M(code: Int): Int = if (!is15M) code else when (code) {
        0x81 -> 0x82; 0x82 -> 0x83; 0x83 -> 0x84; 0x84 -> 0; 0x85 -> 0x86; 0x86 -> 0x81
        else -> code
    }

    private fun testDurationMs(code: Int): Long = (when (as16M(code)) {
        0x80 -> 30_700
        0x81, 0x87 -> 5_000
        0x82, 0x83 -> 5_000
        0x84 -> 150
        0x86 -> 2_000
        else -> 10
    } * testTimeScale).toLong()

    private fun streamValues(): Map<String, Int> {
        fun w(hi: Int) = (variable(hi) shl 8) or variable(hi + 1)
        val inj = w(Var.INJ_MSB)
        return mapOf(
            "rev" to w(Var.REV_MSB), "inj_h" to inj, "inj_v" to (inj * 103 / 100), "advance" to variable(Var.ADVANCE),
            "baro" to variable(Var.BARO), "air" to variable(Var.AIR_TEMP), "water" to variable(Var.WATER_TEMP),
            "tps" to variable(Var.TPS), "battery" to variable(Var.BATTERY), "tps_trim" to variable(Var.TPS_TRIM),
            "fgstat" to variable(Var.FGSTAT), "sensor_err" to curSensorErr, "output_err" to 0, "function_err" to 0,
            "screw" to variable(Var.SCREW), "screw_in_use" to variable(Var.SCREW_IN_USE),
            "dwell_1" to coilDwellTicks[0], "dwell_2" to coilDwellTicks[1], "charge_1" to coilChargeTicks[0],
            "charge_2" to coilChargeTicks[1], "mult_1" to coilMultiplier[0], "mult_2" to coilMultiplier[1],
            "dwell_base" to dwellBase, "coil_status" to 0x01,
        )
    }

    private fun streamTick() {
        val t = now()
        if (ecuBaud != Stream.BAUD) {
            if (t >= streamStartsAt) { ecuBaud = Stream.BAUD; nextFrameAt = t; keepUntil = t + ms(2_050) }
            return
        }
        while (t >= nextFrameAt) {
            if (stopping || t > keepUntil) {
                streaming = false; stopping = false; ecuBaud = 7812
                return
            }
            val bytes = Stream.frame(++seq, streamValues())
            val per = 40_000L    // a byte at 250,000 baud
            val garbled = cableMaxBaud < Stream.BAUD
            bytes.forEachIndexed { i, b -> rx.add(Pending(nextFrameAt + i * per, if (garbled) (b * 7 + i) and 0xFF else b, Stream.BAUD)) }
            streamFrames++
            nextFrameAt += frameNanos
        }
    }

    /** Finish a running test if its time is up. Called from the read loop. */
    @Synchronized
    private fun tick() {
        if (streaming) streamTick()
        if (testStarted && testCode != 0 && now() >= testEndsAt) {
            if (as16M(testCode) == 0x84 && !testCancelled) {
                savedSensorErr = 0; savedOutputErr = 0; savedSensorSign = 0
            }
            testCode = 0
            testCancelled = false
            ecuSend(0xFF, 1)
        }
    }

    @Synchronized
    private fun ecuReceive(b: Int) {
        if (!powered) return
        if (!inDiag) {
            val t = now()
            val gapMs = (t - lastCharNanos) / 1_000_000
            when (connectIdx) {
                0 -> if (b == 0x0F) { connectIdx = 1; lastCharNanos = t }
                1 -> if (b == 0xAA && gapMs in 85..131) { connectIdx = 2; lastCharNanos = t } else connectIdx = 0
                2 -> {
                    connectIdx = 0
                    if (b == 0xCC && gapMs in 85..131) { inDiag = true; ecuBaud = 7812 }
                }
            }
            return
        }
        if (streaming) {
            // only two bytes mean anything, and only between frames (the line is quiet then)
            if (ecuBaud != Stream.BAUD) return
            when (b) {
                Stream.KEEP -> keepUntil = now() + ms(2_050)
                Stream.STOP -> stopping = true
            }
            return
        }
        if (streamPatch && b == Stream.START && !testStarted) {
            ecuSend(Stream.ACK)
            streaming = true; stopping = false
            streamStartsAt = now() + ms(8)
            return
        }
        if (testStarted) {
            if (b == 0xFF) {
                if (testCode != 0) {            // cancel the running test
                    testCancelled = true
                    testEndsAt = now()
                } else {                        // leave test mode: echo, warm reset, stay in diag
                    ecuSend(0xFF)
                    testStarted = false
                }
                return
            }
            if (testCode == 0 && b in 0x80..0x87) {
                ecuSend(b)
                testCode = b
                testsStarted += b
                testEndsAt = now() + ms(testDurationMs(b))
                return
            }
            if (b in 1..lastAnswered && answers(b)) ecuSend(variable(b))
            return
        }
        if (b == 0xAA) {
            if (engineRunning) return
            ecuSend(0xAA)
            testStarted = true
            testCode = 0
            return
        }
        if (b in 1..lastAnswered && answers(b)) ecuSend(variable(b))
    }

    // -------------------------------------------------------------- Transport

    override fun setBaud(baud: Int) { hostBaud = baud }

    override fun write(bytes: ByteArray) {
        check(!closed) { "closed" }
        for (raw in bytes) {
            val b = raw.toInt() and 0xFF
            if (lineEcho) rx.add(Pending(now() + if (tickNanos > 0 && hostBaud != 1200) byteNanos else 0L, b, hostBaud))
            if (hostBaud == ecuBaud) ecuReceive(b)
        }
    }

    override fun read(max: Int, timeoutMs: Int): ByteArray {
        val out = ArrayList<Byte>()
        val deadline = now() + ms(timeoutMs.toLong())
        while (out.size < max) {
            tick()
            val head = rx.peekFirst()
            if (head != null && head.at <= now()) {
                rx.pollFirst()
                if (head.baud == hostBaud) out += head.byte.toByte()
                continue
            }
            if (now() >= deadline) break
            if (tickNanos > 0) java.util.concurrent.locks.LockSupport.parkNanos(50_000) else Thread.sleep(1)
        }
        return out.toByteArray()
    }

    override fun purge() {
        val t = now()
        rx.removeIf { it.at <= t }
    }

    override fun close() { closed = true }
}
