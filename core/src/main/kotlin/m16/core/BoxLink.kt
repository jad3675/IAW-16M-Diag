package m16.core

/**
 * The phone's end of the link to the daughter box: a small ESP32 board on the diagnostic plug
 * that holds the conversation with the ECU itself and passes on what it reads. Described in
 * docs/link.md in the IAW-16M-Box repo; the box's end is firmware/lib/m16box there.
 *
 * The box sends raw ECU bytes, not scaled values, so [Scale] and [Faults] stay the only place
 * that says what a byte means.
 */
object BoxLink {
    const val PROTOCOL_VERSION = 1

    /** Bluetooth LE: one service, one characteristic that notifies, one that is written to. */
    const val SERVICE_UUID = "e4d29d50-f45e-4ff9-a9b4-48d164aeaef1"
    const val STREAM_UUID = "e873a841-807e-4e93-8097-3bfb1b59e83a"
    const val COMMAND_UUID = "a08bc70a-4678-4907-ae5f-c47f1f97246d"

    const val MAX_FRAME = 20
    const val MAX_VARS_PER_REQUEST = 16

    /** Tag on the values the box sends by itself each time it finds the ECU. */
    const val TAG_SWEEP = 0

    /** What to tell someone whose box has not been set up. */
    const val HOW_TO_SET_UP = "This box has not been set up yet. Join its wifi network (password 16m-setup), " +
        "open http://192.168.4.1 in a browser and choose its code. Then tap Box again."

    private const val SAMPLE = 0x01
    private const val STATUS = 0x02
    private const val VARS = 0x03
    private const val TEST = 0x04
    private const val STATS = 0x05
    private const val NAK = 0x06
    private const val ANALOG = 0x07
    private const val CAL = 0x08
    private const val SET_CAL = 0x14
    private const val HELLO = 0x10
    private const val READ_VARS = 0x11
    private const val RUN_TEST = 0x12
    private const val CANCEL_TEST = 0x13

    // ---------------------------------------------------------------- phone to box

    /** Asks for a status frame at once. */
    fun hello(): ByteArray = byteArrayOf(HELLO.toByte())

    /** Up to sixteen request codes. The answer comes back as one or two [BoxFrame.Vars] carrying [tag]. */
    fun readVars(tag: Int, codes: List<Int>): ByteArray {
        require(tag in 1..255) { "tag 0 is the box's own" }
        require(codes.size in 1..MAX_VARS_PER_REQUEST) { "1 to $MAX_VARS_PER_REQUEST codes" }
        require(codes.all { it in 1..Var.LAST_VALID }) { "request code out of range" }
        return byteArrayOf(READ_VARS.toByte(), tag.toByte()) + codes.map { it.toByte() }
    }

    /** Takes the enum and not a number, so a test the app does not list cannot be asked for from here. */
    fun runTest(test: ActuatorTest): ByteArray = byteArrayOf(RUN_TEST.toByte(), test.code.toByte())

    fun cancelTest(): ByteArray = byteArrayOf(CANCEL_TEST.toByte())

    /** The wideband calibration for channel 0 or 1; null clears it. The box answers with [BoxFrame.Calibration]. */
    fun setCal(channel: Int, cal: WidebandCal?): ByteArray {
        require(channel in 0..1)
        fun w(v: Double) = Math.round(v * 1000).toInt().coerceIn(0, 0xFFFF).let { listOf(it.toByte(), (it shr 8).toByte()) }
        val body = if (cal == null) List(8) { 0.toByte() } else w(cal.v1) + w(cal.lambda1) + w(cal.v2) + w(cal.lambda2)
        return byteArrayOf(SET_CAL.toByte(), channel.toByte()) + body
    }

    // ---------------------------------------------------------------- box to phone

    /** Null for a frame this version does not know, or one cut short. */
    fun parse(f: ByteArray): BoxFrame? {
        fun u8(i: Int) = f[i].toInt() and 0xFF
        fun u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
        if (f.isEmpty()) return null
        return when (u8(0)) {
            SAMPLE -> if (f.size < 15) null else BoxFrame.Sample(
                seq = u16(1), boxMicros = u16(3).toLong() or (u16(5).toLong() shl 16),
                revWord = u16(7), injWord = u16(9), tpsRaw = u8(11), code = u8(12), value = u8(13), flags = u8(14),
            )
            STATUS -> if (f.size < 15) null else BoxFrame.Status(
                state = BoxState.entries.firstOrNull { it.code == u8(1) } ?: BoxState.UNKNOWN,
                wakeSeen = u8(2) and 0x01 != 0, wakeChecksumBad = u8(2) and 0x02 != 0,
                hearsItself = u8(2) and 0x04 != 0, warmBoot = u8(2) and 0x08 != 0, setUp = u8(2) and 0x10 == 0,
                protocol = u8(3), firmware = "${u8(4)}.${u8(5)}",
                wakeCode = if (u8(2) and 0x01 != 0) (6..11).map { u8(it) } else null,
                connects = u8(12), uptimeS = u16(13),
            )
            VARS -> {
                if (f.size < 3) return null
                val n = u8(2) and 0x7F
                if (f.size < 3 + 2 * n) return null
                BoxFrame.Vars(tag = u8(1), more = u8(2) and 0x80 != 0, values = (0 until n).map { u8(3 + 2 * it) to u8(4 + 2 * it) })
            }
            TEST -> if (f.size < 5) null else BoxFrame.Test(
                code = u8(1), phase = BoxTestPhase.entries.firstOrNull { it.code == u8(2) } ?: BoxTestPhase.UNKNOWN,
                reply = if (u8(4) != 0) u8(3) else null,
            )
            STATS -> if (f.size < 12) null else BoxFrame.Stats(
                requests = u16(1), meanPeriodUs = u16(3), maxPeriodUs = u16(5), timeouts = u8(7),
                rereads = u8(8), framesDropped = u8(9), samples = u16(10),
            )
            NAK -> if (f.size < 4) null else BoxFrame.Nak(
                command = u8(1), arg = u8(2), reason = BoxNak.entries.firstOrNull { it.code == u8(3) } ?: BoxNak.UNKNOWN,
            )
            ANALOG -> if (f.size < 8) null else BoxFrame.Analog(
                seq = u16(1), mv1 = u16(3).toShort().toInt(), mv2 = u16(5).toShort().toInt(), valid = u8(7),
            )
            CAL -> if (f.size < 17) null else BoxFrame.Calibration((0..1).map { ch -> (0..3).map { u16(1 + 8 * ch + 2 * it) } })
            else -> null
        }
    }
}

enum class BoxState(val code: Int) {
    BOOT(0), LISTENING(1), HANDSHAKE(2), POLLING(3), TEST(4), LOST(5),
    /** The box cannot hear its own bytes: its line driver has no 12 V, or the line is held. */
    LINE_FAULT(6),
    UNKNOWN(-1),
}

enum class BoxTestPhase(val code: Int) {
    RUNNING(1), PASSED(2), FAILED(3), CANCELLED(4),
    /** The ECU did not answer the test mode request. */
    REFUSED(5),
    NOT_ACKED(6), TIMED_OUT(7),
    /** The box did not ask, because the ECU reports the engine turning. */
    ENGINE_TURNING(8),
    UNKNOWN(-1),
}

enum class BoxNak(val code: Int) { NOT_ALLOWED(1), BUSY(2), NO_ECU(3), MALFORMED(4), NOT_SET_UP(5), UNKNOWN(-1) }

sealed class BoxFrame {
    /**
     * One pass of the box's poll: engine speed, throttle and injector time, and one more value
     * ([code], [value]) from the rotation. [boxMicros] is the box's own clock when the first
     * reply of the sample arrived, 32 bits of microseconds, so it wraps every 71 minutes.
     */
    data class Sample(
        val seq: Int, val boxMicros: Long, val revWord: Int, val injWord: Int, val tpsRaw: Int,
        val code: Int, val value: Int, val flags: Int,
    ) : BoxFrame()

    data class Status(
        val state: BoxState, val wakeSeen: Boolean, val wakeChecksumBad: Boolean, val hearsItself: Boolean,
        val warmBoot: Boolean, val protocol: Int, val firmware: String, val wakeCode: List<Int>?,
        val connects: Int, val uptimeS: Int,
        /** False for a box whose owner has not chosen its code yet. It shows readings and takes no commands. */
        val setUp: Boolean = true,
    ) : BoxFrame()

    /** Request code and raw reply, in the order asked. [more] means the rest follows in another frame. */
    data class Vars(val tag: Int, val more: Boolean, val values: List<Pair<Int, Int>>) : BoxFrame()

    data class Test(val code: Int, val phase: BoxTestPhase, val reply: Int?) : BoxFrame()

    /** How the box's polling went over its last thousand requests. One request should cost one ECU tick, 4096 us. */
    data class Stats(
        val requests: Int, val meanPeriodUs: Int, val maxPeriodUs: Int, val timeouts: Int,
        val rereads: Int, val framesDropped: Int, val samples: Int,
    ) : BoxFrame()

    data class Nak(val command: Int, val arg: Int, val reason: BoxNak) : BoxFrame()

    /**
     * The wideband controllers' outputs in millivolts, sent just ahead of the [Sample] with the
     * same [seq]. Bit 0 and bit 1 of [valid] say which channels have a fresh reading.
     */
    data class Analog(val seq: Int, val mv1: Int, val mv2: Int, val valid: Int) : BoxFrame() {
        fun volts(channel: Int): Double? = if (valid shr channel and 1 == 0) null else (if (channel == 0) mv1 else mv2) / 1000.0
    }

    /** The calibration the box holds for each channel: mV, lambda x 1000, mV, lambda x 1000. All zero is none. */
    data class Calibration(val channels: List<List<Int>>) : BoxFrame()
}

/**
 * Turns the box's frames into the same [LiveData] the cable gives. Feed it every [BoxFrame.Vars]
 * and [BoxFrame.Sample]; it answers once it has seen every value at least once, which the box's
 * sweep on connecting provides.
 */
class BoxLive {
    private val raw = HashMap<Int, Int>()
    private val needed = intArrayOf(Var.ADVANCE, Var.BARO, Var.AIR_TEMP, Var.WATER_TEMP, Var.BATTERY, Var.TPS_TRIM, Var.FGSTAT)

    /** Forget everything. Call when the box reports that it has lost the ECU. */
    fun reset() = raw.clear()

    fun vars(v: BoxFrame.Vars) { for ((code, value) in v.values) raw[code] = value }

    fun sample(s: BoxFrame.Sample): LiveData? {
        raw[s.code] = s.value
        if (needed.any { it !in raw }) return null
        val baro = raw.getValue(Var.BARO)
        return LiveData(
            rpm = Scale.rpm(s.revWord), injectorMs = Scale.injectorMs(s.injWord),
            advanceDeg = Scale.advance(raw.getValue(Var.ADVANCE)),
            baroMmHg = Scale.baro(baro), baroRaw = baro,
            airTempC = Scale.temp(raw.getValue(Var.AIR_TEMP)), waterTempC = Scale.temp(raw.getValue(Var.WATER_TEMP)),
            tpsRaw = s.tpsRaw, batteryV = Scale.battery(raw.getValue(Var.BATTERY)),
            tpsTrimRaw = raw.getValue(Var.TPS_TRIM), fgstat = raw.getValue(Var.FGSTAT),
        )
    }
}

/**
 * The box's 32-bit microsecond clock as seconds since the first sample seen, across wraps.
 * The box's clock starts again from zero if the box restarts (its status frame's uptime goes
 * backwards): call [reset] then.
 */
class BoxClock {
    private var first = -1L
    private var last = 0L
    private var wraps = 0L

    fun reset() { first = -1L; wraps = 0L }

    fun seconds(boxMicros: Long): Double {
        if (first < 0) { first = boxMicros; last = boxMicros }
        // Going backwards by more than half the range means the counter went round.
        if (boxMicros < last && last - boxMicros > 0x8000_0000L) wraps++
        last = boxMicros
        return (wraps * 0x1_0000_0000L + boxMicros - first) / 1e6
    }
}
