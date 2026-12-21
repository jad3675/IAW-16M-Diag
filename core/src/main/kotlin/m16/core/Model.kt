package m16.core

/**
 * Request codes and scaling for the Weber-Marelli IAW 1.6M. The codes are the same on every bike
 * seen so far; the comments give the Ducati meaning, and [Bike] says what differs elsewhere.
 * Each request is one byte; the ECU answers with one byte.
 */
object Var {
    const val REV_MSB = 0x01          // 16-bit: microseconds per quarter revolution
    const val REV_LSB = 0x02
    const val INJ_MSB = 0x03          // 16-bit: horizontal injector duration, 2 us steps
    const val INJ_LSB = 0x04
    const val ADVANCE = 0x05          // x 0.5 degrees
    const val BARO = 0x06             // 234 counts = 760 mmHg: see Scale.baro
    const val AIR_TEMP = 0x07         // minus 55 = deg C
    const val WATER_TEMP = 0x08       // minus 55 = deg C
    const val TPS = 0x09              // raw 8-bit ADC count of the TPS voltage
    const val BATTERY = 0x0A          // x 0.0625 V
    const val TPS_TRIM = 0x0F
    const val CUR_SENSOR_ERR = 0x10
    const val CUR_OUTPUT_ERR = 0x11
    const val CUR_FUNCTION_ERR = 0x12
    const val FGSTAT = 0x13
    const val SAVED_SENSOR_ERR = 0x14
    const val SAVED_OUTPUT_ERR = 0x15
    const val SAVED_FUNCTION_ERR = 0x16
    const val PART_NO_FIRST = 0x17    // 11 ASCII bytes, 17h..21h
    const val PART_NO_LAST = 0x21
    // 22h to 2Ah are spare in a stock chip: all nine return one and the same byte. A chip carrying
    // the screw readout patch points them at the mixture screw's values and a two-byte mark.
    const val SCREW = 0x22            // screw position as the fuel sum uses it, 80h = middle
    const val SCREW_KNEE_HI = 0x23    // high byte of the period word below which the screw fades
    const val SCREW_AT_KEY_ON = 0x24  // where the screw sat at key-on
    const val SCREW_IN_USE = 0x25     // 00 = the ECU is ignoring the screw
    const val PATCH_MARK_1 = 0x26     // 16h
    const val PATCH_MARK_2 = 0x27     // 4Dh
    const val PATCH_VERSION = 0x28
    const val SCREW_GAIN = 0x29       // 80h in every chip seen
    const val SCREW_OFF = 0x2A        // non-zero = this chip ignores the screw altogether
    const val CUR_SENSOR_SIGN = 0x2B
    const val CUR_OUTPUT_SIGN = 0x2C
    const val CUR_FUNCTION_FLAGS = 0x2D
    const val SAVED_SENSOR_SIGN = 0x2E
    const val SAVED_OUTPUT_SIGN = 0x2F
    const val SAVED_FUNCTION_FLAGS = 0x30
    /** The last request a stock chip answers. Above it a stock chip stays silent. */
    const val LAST_STOCK = 0x30
    // 31h to 4Fh answer only on a chip carrying the diagnostic extension (version 2 of the patch
    // above), which moves the request table to free space and makes it longer. Ask for them only
    // after [ChipExtension.detect] has found it: a stock chip gives no reply at all.
    const val PATCH_FEATURES = 0x31   // bit 0 screw readout, bit 1 coil readout
    const val PATCH_TOP = 0x32        // the highest request the chip answers
    const val COIL1_DWELL = 0x33      // 16-bit, 2 us steps: coil 1 (output compare 2) dwell
    const val COIL2_DWELL = 0x35      // coil 2 (output compare 4)
    const val COIL1_CHARGE = 0x37     // 16-bit, 2 us steps: coil on to the driver's current-limit signal
    const val COIL2_CHARGE = 0x39
    const val COIL1_MULT = 0x3B       // dwell multiplier, 80h..FFh; A0h gives the fixed dwell
    const val COIL2_MULT = 0x3C
    const val DWELL_BASE = 0x3D       // dwell for this battery voltage: dwell = multiplier x base / 4
    const val COIL_STATUS = 0x3E      // bit 0: the multipliers are in use
    const val INJ_VERT_MSB = 0x3F     // vertical injector time, 2 us steps; no stock request returns it
    const val INJ_VERT_LSB = 0x40
    const val LAST_VALID = 0x4F
}

/**
 * The stream, from a chip carrying version 3 of the diagnostic extension (feature bit 2). Asked
 * for with [START] at the normal speed, the ECU answers [ACK], moves to [BAUD], and from then on
 * sends a frame every fourth tick (16.4 ms) without being asked: [HEADER], the number of values,
 * a frame count, the values in [FIELDS] order, and the sum of all of it. It answers no requests
 * meanwhile. [KEEP] at least every two seconds keeps it going; [STOP] ends it, and the ECU goes
 * back to the normal speed. Both are only heard in the gap between frames, so a tester sends them
 * straight after one arrives.
 */
object Stream {
    const val START = 0x50
    const val ACK = 0x5A
    const val STOP = 0x51
    const val KEEP = 0x52
    const val BAUD = 250_000
    const val HEADER = 0xA5
    const val FRAME_MS = 16.384
    /** How often a tester says it is still there. The ECU gives up after about two seconds. */
    const val KEEP_EVERY_MS = 500L

    /** Each value in a frame: its name and how many bytes (2 = a word, high byte first). */
    val FIELDS = listOf(
        "rev" to 2, "inj_h" to 2, "inj_v" to 2, "advance" to 1, "baro" to 1, "air" to 1, "water" to 1,
        "tps" to 1, "battery" to 1, "tps_trim" to 1, "fgstat" to 1, "sensor_err" to 1, "output_err" to 1,
        "function_err" to 1, "screw" to 1, "screw_in_use" to 1, "dwell_1" to 2, "dwell_2" to 2,
        "charge_1" to 2, "charge_2" to 2, "mult_1" to 1, "mult_2" to 1, "dwell_base" to 1, "coil_status" to 1,
    )
    val VALUES = FIELDS.sumOf { it.second }

    /** The values of one frame by name. */
    fun values(bytes: List<Int>): Map<String, Int> {
        require(bytes.size == VALUES)
        val out = LinkedHashMap<String, Int>()
        var k = 0
        for ((name, n) in FIELDS) {
            out[name] = if (n == 2) (bytes[k] shl 8) or bytes[k + 1] else bytes[k]
            k += n
        }
        return out
    }

    /** The bytes of a whole frame for [values] (by name; anything missing is 0). */
    fun frame(seq: Int, values: Map<String, Int>): List<Int> {
        val body = ArrayList<Int>()
        body += HEADER; body += VALUES; body += seq and 0xFF
        for ((name, n) in FIELDS) {
            val v = values[name] ?: 0
            if (n == 2) { body += (v shr 8) and 0xFF; body += v and 0xFF } else body += v and 0xFF
        }
        return body + (body.sum() and 0xFF)
    }

    /**
     * Finds the first good frame in [buf] and removes everything up to its end. Bytes before it
     * (a partial frame, the tester's own echo) are dropped. Returns the frame count and values, or
     * null if no whole good frame is there yet.
     */
    fun take(buf: MutableList<Int>): Pair<Int, Map<String, Int>>? {
        while (buf.isNotEmpty()) {
            val i = buf.indexOf(HEADER)
            if (i < 0) { buf.clear(); return null }
            if (i > 0) repeat(i) { buf.removeAt(0) }
            if (buf.size < 2) return null
            if (buf[1] != VALUES) { buf.removeAt(0); continue }
            val len = 3 + VALUES + 1
            if (buf.size < len) return null
            if (buf.subList(0, len - 1).sum() and 0xFF != buf[len - 1]) { buf.removeAt(0); continue }
            val seq = buf[2]
            val v = values(buf.subList(3, 3 + VALUES).toList())
            repeat(len) { buf.removeAt(0) }
            return seq to v
        }
        return null
    }

    /** A frame as the app's live data, with what the chip's features allow. */
    fun liveData(v: Map<String, Int>, screw: Boolean, coils: Boolean): LiveData = LiveData(
        rpm = Scale.rpm(v.getValue("rev")),
        injectorMs = Scale.injectorMs(v.getValue("inj_h")),
        advanceDeg = Scale.advance(v.getValue("advance")),
        baroMmHg = Scale.baro(v.getValue("baro")),
        airTempC = Scale.temp(v.getValue("air")),
        waterTempC = Scale.temp(v.getValue("water")),
        tpsRaw = v.getValue("tps"),
        batteryV = Scale.battery(v.getValue("battery")),
        tpsTrimRaw = v.getValue("tps_trim"),
        fgstat = v.getValue("fgstat"),
        screw = if (screw) v.getValue("screw") else null,
        baroRaw = v.getValue("baro"),
        coils = if (coils) CoilReadout(
            dwellUs = listOf(v.getValue("dwell_1") * 2, v.getValue("dwell_2") * 2),
            chargeUs = listOf(v.getValue("charge_1") * 2, v.getValue("charge_2") * 2),
            multiplier = listOf(v.getValue("mult_1"), v.getValue("mult_2")),
            base = v.getValue("dwell_base"), adaptive = v.getValue("coil_status") and 0x01 != 0,
        ) else null,
        injectorVertMs = Scale.injectorMs(v.getValue("inj_v")),
    )
}

const val TEMP_OFFSET_C = 55
const val ADC_VOLTS_PER_COUNT = 5.0 / 255.0

data class LiveData(
    val rpm: Int,
    val injectorMs: Double,
    val advanceDeg: Double,
    val baroMmHg: Int,
    val airTempC: Int,
    val waterTempC: Int,
    val tpsRaw: Int,
    val batteryV: Double,
    val tpsTrimRaw: Int,
    val fgstat: Int,
    /** Mixture screw position, only from a chip with the screw readout patch. */
    val screw: Int? = null,
    /** The pressure reading as the ECU sent it, before scaling. */
    val baroRaw: Int? = null,
    /** Wideband controllers on the daughter box: volts as measured, and lambda where a calibration is set. */
    val wb1Volts: Double? = null,
    val wb2Volts: Double? = null,
    val lambda1: Double? = null,
    val lambda2: Double? = null,
    /** Coil dwell and charge times, only from a chip with the coil readout. Refreshed every couple of seconds. */
    val coils: CoilReadout? = null,
    /** The vertical cylinder's injector time. Only the stream carries it: no stock request returns it. */
    val injectorVertMs: Double? = null,
) {
    val tpsVoltsApprox: Double get() = tpsRaw * ADC_VOLTS_PER_COUNT
    val baroMbar: Int get() = Math.round(baroMmHg * 1.33322).toInt()
    val engineTurning: Boolean get() = fgstat and 0x02 != 0
    val throttleAtStop: Boolean get() = fgstat and 0x08 != 0
    val crankSensorOk: Boolean get() = fgstat and 0x04 != 0
}

object Scale {
    fun rpm(word: Int): Int = if (word == 0 || word >= 0xFFFF) 0 else (15_000_000.0 / word).toInt()
    fun injectorMs(word: Int): Double = word * 2 / 1000.0
    fun advance(raw: Int): Double = raw / 2.0
    /**
     * The ECU's own stand-in for a failed pressure sensor is 234 counts, and its fuel trim for air
     * pressure is neutral there, so 234 is taken to be one standard atmosphere. (Up to 0.8 this
     * was 3 mmHg a count, which read about 55 mmHg low.)
     */
    fun baro(raw: Int): Int = Math.round(raw * 760.0 / 234.0).toInt()
    fun temp(raw: Int): Int = raw - TEMP_OFFSET_C
    fun battery(raw: Int): Double = raw * 0.0625
    fun cToF(c: Int): Int = Math.round(c * 9.0 / 5.0 + 32).toInt()
}

enum class FaultGroup { SENSOR, OUTPUT, FUNCTION }

data class Fault(val group: FaultGroup, val name: String, val detail: String)

data class FaultReport(
    val current: List<Fault>,
    val stored: List<Fault>,
    val raw: Map<Int, Int>,
)

object Faults {
    private class Def(val bit: Int, val name: String, val whenSet: String, val whenClear: String)

    private val sensors = listOf(
        Def(0, "Throttle position sensor", "signal low (shorted to ground)", "signal high (shorted to supply)"),
        Def(1, "Barometric pressure sensor", "signal high (shorted to supply)", "signal low (shorted to ground)"),
        Def(2, "Lambda sensor (not fitted on Ducati)", "", ""),
        Def(3, "Water temperature sensor", "signal low (shorted to ground)", "signal high (open circuit or shorted to supply)"),
        Def(4, "Air temperature sensor", "signal low (shorted to ground)", "signal high (open circuit or shorted to supply)"),
        // The firmware sets this bit below 6.1 V and above 15.5 V alike and never records which.
        Def(5, "Battery voltage", "outside 6.1 to 15.5 V (usually a dip while cranking)", "outside 6.1 to 15.5 V (usually a dip while cranking)"),
    )
    private val outputs = listOf(
        Def(0, "Injector", "short circuit", "open circuit"),
        Def(1, "Ignition coil 1", "shorted to supply", "shorted to ground"),
        Def(2, "Ignition coil 2", "shorted to supply", "shorted to ground"),
        Def(3, "Output 3 (idle stepper on cars)", "", ""),
        Def(4, "Output 4 (canister valve on cars)", "", ""),
        Def(5, "Output 5 (A/C relay on cars)", "shorted to supply", "shorted to ground"),
        Def(6, "Fuel pump relay", "shorted to supply", "shorted to ground"),
        Def(7, "Output 7 (generic relay on cars)", "shorted to supply", "shorted to ground"),
    )
    private val functions = listOf(
        Def(1, "ECU RAM", "", ""),
        Def(2, "ECU ROM (EPROM checksum)", "", ""),
        Def(3, "ECU EEPROM", "", ""),
        Def(4, "ECU processor", "", ""),
        Def(5, "Engine speed / timing pickup", "", ""),
    )

    private fun decode(group: FaultGroup, defs: List<Def>, errors: Int, sign: Int): List<Fault> {
        val out = ArrayList<Fault>()
        for (bit in 0..7) {
            if (errors shr bit and 1 == 0) continue
            val d = defs.firstOrNull { it.bit == bit }
            val named = Bike.current.faultName(group, bit)
            if (d == null) {
                out += Fault(group, "Unknown ${group.name.lowercase()} fault, bit $bit", "")
            } else {
                val detail = when {
                    group == FaultGroup.FUNCTION -> if (sign != 0) "flags ${sign.hex2()}h" else ""
                    sign shr bit and 1 == 1 -> d.whenSet
                    else -> d.whenClear
                }
                out += Fault(group, named ?: d.name, detail)
            }
        }
        return out
    }

    fun report(raw: Map<Int, Int>): FaultReport {
        fun v(code: Int) = raw[code] ?: 0
        val current = decode(FaultGroup.SENSOR, sensors, v(Var.CUR_SENSOR_ERR), v(Var.CUR_SENSOR_SIGN)) +
            decode(FaultGroup.OUTPUT, outputs, v(Var.CUR_OUTPUT_ERR), v(Var.CUR_OUTPUT_SIGN)) +
            decode(FaultGroup.FUNCTION, functions, v(Var.CUR_FUNCTION_ERR), v(Var.CUR_FUNCTION_FLAGS))
        val stored = decode(FaultGroup.SENSOR, sensors, v(Var.SAVED_SENSOR_ERR), v(Var.SAVED_SENSOR_SIGN)) +
            decode(FaultGroup.OUTPUT, outputs, v(Var.SAVED_OUTPUT_ERR), v(Var.SAVED_OUTPUT_SIGN)) +
            decode(FaultGroup.FUNCTION, functions, v(Var.SAVED_FUNCTION_ERR), v(Var.SAVED_FUNCTION_FLAGS))
        return FaultReport(current, stored, raw)
    }

    val codes = intArrayOf(
        Var.CUR_SENSOR_ERR, Var.CUR_OUTPUT_ERR, Var.CUR_FUNCTION_ERR,
        Var.CUR_SENSOR_SIGN, Var.CUR_OUTPUT_SIGN, Var.CUR_FUNCTION_FLAGS,
        Var.SAVED_SENSOR_ERR, Var.SAVED_OUTPUT_ERR, Var.SAVED_FUNCTION_ERR,
        Var.SAVED_SENSOR_SIGN, Var.SAVED_OUTPUT_SIGN, Var.SAVED_FUNCTION_FLAGS,
    )
}

/**
 * Actuator tests. Only the codes the 1.6M firmware actually implements (the MV chips seen have the
 * same eight); 8Eh and 8Fh reset the 1.6M and are never sent to anything. The codes in this table
 * are the 1.6M's: [code] is what is sent, and on a 1.5M it is a different number.
 */
enum class ActuatorTest(private val code16M: Int, private val twinTitle: String, private val twinWhat: String, val timeoutMs: Long) {
    FUEL_PUMP(0x80, "Fuel pump", "Runs the fuel pump for about 30 seconds.", 40_000),
    INJECTOR_HORIZ(0x81, "Horizontal injector", "Pulses the horizontal cylinder injector. It will squirt whatever pressure is left in the rail.", 20_000),
    // Which cylinder each coil test fires is from the ScanM16 author's table, where 82h is the front
    // (horizontal) cylinder's coil and 83h the rear (vertical) one. It could not be told from the chip.
    COIL_1(0x82, "Horizontal coil", "Fires the horizontal cylinder's coil a few times. Keep hands and fuel vapour away from the plugs and leads.", 20_000),
    COIL_2(0x83, "Vertical coil", "Fires the vertical cylinder's coil a few times. Keep hands and fuel vapour away from the plugs and leads.", 20_000),
    TACH(0x86, "Tachometer", "Drives the tach output at 125 Hz for about 2 seconds. The fuel pump relay runs with it.", 10_000),
    INJECTOR_VERT(0x87, "Vertical injector", "Pulses the vertical cylinder injector. It will squirt whatever pressure is left in the rail.", 20_000),
    CLEAR_ERRORS(0x84, "Clear stored faults", "Erases the faults stored in the ECU's EEPROM.", 10_000);

    /** The byte that starts this test on the ECU in use. */
    val code: Int get() = Bike.current.testCode(this) ?: code16M

    /** What the test is called and what it does on the bike in use. */
    val title: String get() = Bike.current.testText(this)?.first ?: twinTitle
    val what: String get() = Bike.current.testText(this)?.second ?: twinWhat
}

enum class TestOutcome { PASSED, FAILED, CANCELLED }

/**
 * The mixture (CO) screw as a chip with the screw readout patch reports it. A stock chip reads the
 * screw but no diagnostic request returns it, so this exists only for patched chips.
 *
 * What the ECU does with it, from its own code: nothing at all until it is "in use". That flag
 * comes from the ECU's EEPROM and is off from new; with it off the ECU watches for the screw to be
 * turned more than [ARM_COUNTS] from where it sat at key-on, and takes it into use when it is. Once
 * in use, below 80h adds injector time and above removes it, the same amount at every load, fading
 * above the knee in proportion to knee/rpm.
 */
data class MixtureScrew(
    val position: Int,
    val atKeyOn: Int,
    val inUse: Boolean,
    val gain: Int,
    val allowedByChip: Boolean,
    val kneeHi: Int,
) {
    val kneeRpm: Int get() = if (kneeHi == 0) 0 else 15_000_000 / (kneeHi shl 8)
    val movedSinceKeyOn: Int get() = kotlin.math.abs(position - atKeyOn)

    /** Injector time the screw would add (+) or remove (-) at [rpm] if in use, in milliseconds. */
    fun trimMsIfInUse(rpm: Int = 0): Double {
        val d = 0x80 - position
        val m = (((kotlin.math.abs(d) * gain) shr 8) * 2).coerceAtMost(0xFF)   // the ECU's own rounding: mul, high byte, doubled
        var us = m * 4.0                                                        // doubled again into 2 us fuel counts
        if (kneeRpm in 1 until rpm) us *= kneeRpm.toDouble() / rpm
        return (if (d >= 0) us else -us) / 1000.0
    }

    /** What the screw is doing to the mixture right now. */
    fun trimMs(rpm: Int = 0): Double = if (allowedByChip && inUse) trimMsIfInUse(rpm) else 0.0

    fun describe(rpm: Int = 0): String {
        if (!allowedByChip) return "This chip has the screw switched off. Turning it does nothing."
        val ms = trimMsIfInUse(rpm)
        val at = if (kneeRpm in 1 until rpm) " at this engine speed" else ""
        val effect = when {
            ms > 0 -> "adds %.3f ms of injector time$at (richer)".format(ms)
            ms < 0 -> "removes %.3f ms of injector time$at (leaner)".format(-ms)
            else -> "is at the middle and changes nothing"
        }
        return if (inUse) "In use. At this position it $effect." + (if (kneeRpm > 0) " Full effect up to $kneeRpm rpm, fading above." else "")
        else "Ignored by the ECU. It takes the screw into use once it has been turned more than $ARM_COUNTS from where it sat " +
            "at key-on; it is $movedSinceKeyOn away now. In use, this position would " +
            (if (ms == 0.0) "change nothing." else effect.replace("adds", "add").replace("removes", "remove") + ".")
    }

    companion object {
        const val ARM_COUNTS = 16
    }
}

/**
 * A wideband controller's analogue output as a straight line through two points. Lambda is only
 * given inside the span the points cover (with a little slack): controllers park their output
 * outside it to say the sensor is not ready.
 */
data class WidebandCal(val label: String, val v1: Double, val lambda1: Double, val v2: Double, val lambda2: Double) {
    fun lambda(volts: Double): Double? {
        if (v1 == v2) return null
        if (volts < minOf(v1, v2) - SLACK_V || volts > maxOf(v1, v2) + SLACK_V) return null
        return (lambda1 + (volts - v1) * (lambda2 - lambda1) / (v2 - v1)).takeIf { it > 0 }
    }

    companion object {
        const val SLACK_V = 0.025
        /** Petrol's stoichiometric ratio, for showing lambda as AFR. */
        const val AFR_STOICH = 14.7

        /** AEM X-Series (30-0300, 30-0310, 30-0350): lambda = 0.1621 V + 0.4990, valid from 0.5 to 4.5 V. */
        val AEM_X = WidebandCal("AEM X-Series", 0.5, 0.1621 * 0.5 + 0.4990, 4.5, 0.1621 * 4.5 + 0.4990)
        /** Innovate LC-1, LC-2 and LM-2 as shipped: 0 V is 7.35 AFR, 5 V is 22.39 AFR. */
        val INNOVATE = WidebandCal("Innovate, factory setting", 0.0, 7.35 / AFR_STOICH, 5.0, 22.39 / AFR_STOICH)
        val PRESETS = listOf(AEM_X, INNOVATE)

        fun custom(v1: Double, lambda1: Double, v2: Double, lambda2: Double) =
            WidebandCal("%.2f V = %.3f, %.2f V = %.3f".format(java.util.Locale.US, v1, lambda1, v2, lambda2), v1, lambda1, v2, lambda2)
    }
}

/**
 * How the ECU is treating its two ignition coils, from a chip with the coil readout (diagnostic
 * extension, feature bit 1). Times are in microseconds.
 *
 * What the program does, read from its code: a fixed dwell from battery voltage (a table from 8 to
 * 15 V, times 40, in 2 us steps) to start with. The coil drivers then signal the processor when a
 * coil reaches its current limit, and the time from switching the coil on is kept for each coil.
 * Each coil's multiplier moves a step at a time between 80h and FFh so the dwell covers that time:
 * A0h is the fixed dwell, 80h is 0.8 of it, FFh 1.6. The same timing raises the coil faults: a
 * coil that charges too fast is shorted, one that takes too long is not charging.
 */
data class CoilReadout(
    val dwellUs: List<Int>,
    val chargeUs: List<Int>,
    val multiplier: List<Int>,
    val base: Int,
    val adaptive: Boolean,
) {
    /** The fixed dwell for the present battery voltage, the one a multiplier of A0h gives. */
    val fixedDwellUs: Int get() = base * 40 * 2
    /** A multiplier as a share of the fixed dwell: 1.0 at A0h. */
    fun share(coil: Int): Double = multiplier[coil] / 160.0
    /** True if the coil has reached its current limit with time to spare: the multiplier sits at its floor. */
    fun atFloor(coil: Int): Boolean = multiplier[coil] <= 0x80
    /** True if the dwell has gone as long as the program allows it. */
    fun atCeiling(coil: Int): Boolean = multiplier[coil] >= 0xFF

    fun describe(coil: Int): String = when {
        !adaptive -> "Fixed dwell from battery voltage; the program is not adjusting it."
        chargeUs[coil] == 0 -> "No charge time measured yet."
        atCeiling(coil) -> "Dwell is at the longest the program allows. The coil is slow to reach its current limit."
        atFloor(coil) -> "Dwell is at the shortest the program allows. The coil reaches its current limit with time to spare."
        multiplier[coil] == 0xA0 -> "Dwell at the fixed value: this coil needs neither more nor less."
        else -> "Dwell set to %.0f%% of the fixed value to suit this coil.".format(share(coil) * 100)
    }

    companion object {
        /** From the request values, two bytes high first for the words. */
        fun from(v: Map<Int, Int>, base: Int, adaptive: Boolean): CoilReadout {
            fun w(hi: Int) = ((v[hi] ?: 0) shl 8) or (v[hi + 1] ?: 0)
            return CoilReadout(
                dwellUs = listOf(w(Var.COIL1_DWELL) * 2, w(Var.COIL2_DWELL) * 2),
                chargeUs = listOf(w(Var.COIL1_CHARGE) * 2, w(Var.COIL2_CHARGE) * 2),
                multiplier = listOf(v[Var.COIL1_MULT] ?: 0, v[Var.COIL2_MULT] ?: 0),
                base = base, adaptive = adaptive,
            )
        }
    }
}

/**
 * What a chip adds to the stock diagnostic table, and the means to read it. Nothing here is ever
 * needed: a stock chip reports everything the app relies on, and the extra cards only appear when
 * [detect] finds the chip's mark. [readMany] fetches request codes in the order given, however the
 * ECU is reached.
 *
 *  * Version 1 (screw readout): requests 22h to 2Ah carry the mixture screw.
 *  * Version 2 (diagnostic extension): the same, plus requests 31h to 4Fh, with a features byte
 *    at 31h saying what the chip reports there.
 */
class ChipExtension(private val readMany: (List<Int>) -> Map<Int, Int>, private val log: (String) -> Unit = {}) {
    /** The version of the chip's extension, 0 for a stock chip or before [detect]. */
    var version = 0
        private set
    /** The highest request the chip answers. */
    var top = Var.LAST_STOCK
        private set
    /** True once [detect] has found a chip that reports the mixture screw. */
    var present = false
        private set
    /** True once [detect] has found a chip that reports the coils. */
    var coils = false
        private set
    /** True once [detect] has found a chip that can stream (version 3, feature bit 2). */
    var stream = false
        private set
    /** True once [detect] has found a chip that reports the vertical injector (version 4, feature bit 3). */
    var vertInjector = false
        private set
    private var atKeyOn = 0
    private var gain = 0x80
    private var allowed = true
    private var kneeHi = 0

    /**
     * Looks for the chip's mark. In a stock chip requests 26h and 27h return the same byte, so the
     * two-byte mark cannot turn up by accident. Call once after connecting, and again after a
     * reconnect: the screw's key-on position is new after every power cycle, and the chip may
     * have been changed.
     */
    fun detect(): Boolean {
        present = false; coils = false; stream = false; vertInjector = false; version = 0; top = Var.LAST_STOCK
        val mark = readMany(listOf(Var.PATCH_MARK_1, Var.PATCH_MARK_2))
        if (mark[Var.PATCH_MARK_1] != 0x16 || mark[Var.PATCH_MARK_2] != 0x4D) {
            log("Stock diagnostic table: no screw or coil readout in this chip")
            return false
        }
        val v = readMany(listOf(Var.PATCH_VERSION, Var.SCREW_AT_KEY_ON, Var.SCREW_GAIN, Var.SCREW_OFF, Var.SCREW_KNEE_HI))
        version = v.getValue(Var.PATCH_VERSION)
        var features = 0x01
        if (version >= 2) {
            val x = readMany(listOf(Var.PATCH_FEATURES, Var.PATCH_TOP))
            features = x.getValue(Var.PATCH_FEATURES)
            top = x.getValue(Var.PATCH_TOP).coerceIn(Var.LAST_STOCK, Var.LAST_VALID)
        }
        atKeyOn = v.getValue(Var.SCREW_AT_KEY_ON)
        gain = v.getValue(Var.SCREW_GAIN)
        allowed = v.getValue(Var.SCREW_OFF) == 0
        kneeHi = v.getValue(Var.SCREW_KNEE_HI)
        present = features and 0x01 != 0
        coils = features and 0x02 != 0 && top >= Var.COIL_STATUS
        stream = version >= 3 && features and 0x04 != 0
        vertInjector = version >= 4 && features and 0x08 != 0 && top >= Var.INJ_VERT_LSB
        log("Chip extension version $version: " + listOfNotNull(
            if (present) "mixture screw" else null, if (coils) "coil dwell" else null, if (stream) "stream" else null,
            if (vertInjector) "vertical injector" else null,
        ).joinToString(", ").ifEmpty { "nothing this app knows" } + if (version >= 2) ", requests up to ${top.hex2()}h" else "")
        if (present) {
            val now = read()
            log("Mixture screw: position ${now?.position?.hex2()}h, ${atKeyOn.hex2()}h at key-on, " +
                "${if (now?.inUse == true) "in use" else "ignored by the ECU"}, gain ${gain.hex2()}h, knee ${now?.kneeRpm} rpm" +
                if (allowed) "" else ", switched off in this chip")
        }
        if (coils) readCoils()?.let { c ->
            log("Coils: dwell %.2f and %.2f ms, charge %.2f and %.2f ms, multipliers %s and %s, fixed dwell %.2f ms%s".format(
                c.dwellUs[0] / 1000.0, c.dwellUs[1] / 1000.0, c.chargeUs[0] / 1000.0, c.chargeUs[1] / 1000.0,
                c.multiplier[0].hex2() + "h", c.multiplier[1].hex2() + "h", c.fixedDwellUs / 1000.0,
                if (c.adaptive) "" else ", adjustment not in use"))
        }
        return present || coils || stream || vertInjector
    }

    /** The vertical cylinder's injector time in ms, or null when the chip cannot report it. Two requests. */
    fun readVertInjector(): Double? {
        if (!vertInjector) return null
        val v = readMany(listOf(Var.INJ_VERT_MSB, Var.INJ_VERT_LSB))
        return Scale.injectorMs(v.getValue(Var.INJ_VERT_MSB) shl 8 or v.getValue(Var.INJ_VERT_LSB))
    }

    /** The screw as it stands now, or null when the chip cannot report it. Two requests. */
    fun read(): MixtureScrew? {
        if (!present) return null
        val v = readMany(listOf(Var.SCREW, Var.SCREW_IN_USE))
        return MixtureScrew(
            position = v.getValue(Var.SCREW), atKeyOn = atKeyOn, inUse = v.getValue(Var.SCREW_IN_USE) != 0,
            gain = gain, allowedByChip = allowed, kneeHi = kneeHi,
        )
    }

    /** The screw from values already in hand (a stream frame), or null when the chip cannot report it. */
    fun screwFrom(position: Int, inUse: Int): MixtureScrew? = if (!present) null else MixtureScrew(
        position = position, atKeyOn = atKeyOn, inUse = inUse != 0, gain = gain, allowedByChip = allowed, kneeHi = kneeHi,
    )

    /** The coils as they stand now, or null when the chip cannot report them. Twelve requests. */
    fun readCoils(): CoilReadout? {
        if (!coils) return null
        val codes = (Var.COIL1_DWELL..Var.COIL_STATUS).toList()
        val v = readMany(codes)
        return CoilReadout.from(v, base = v.getValue(Var.DWELL_BASE), adaptive = v.getValue(Var.COIL_STATUS) and 0x01 != 0)
    }
}
