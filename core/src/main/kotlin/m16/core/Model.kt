package m16.core

/**
 * Request codes and scaling for the Weber-Marelli IAW 1.6M as fitted to Ducati.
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
    const val LAST_VALID = 0x4F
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
            if (d == null) {
                out += Fault(group, "Unknown ${group.name.lowercase()} fault, bit $bit", "")
            } else {
                val detail = when {
                    group == FaultGroup.FUNCTION -> if (sign != 0) "flags ${sign.hex2()}h" else ""
                    sign shr bit and 1 == 1 -> d.whenSet
                    else -> d.whenClear
                }
                out += Fault(group, d.name, detail)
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

/** Actuator tests. Only the codes the Ducati firmware actually implements; 8Eh and 8Fh reset the ECU and are never sent. */
enum class ActuatorTest(val code: Int, val title: String, val what: String, val timeoutMs: Long) {
    FUEL_PUMP(0x80, "Fuel pump", "Runs the fuel pump for about 30 seconds.", 40_000),
    INJECTOR_HORIZ(0x81, "Horizontal injector", "Pulses the horizontal cylinder injector. It will squirt whatever pressure is left in the rail.", 20_000),
    COIL_1(0x82, "Ignition coil 1", "Fires coil 1 a few times. Keep hands and fuel vapour away from the plugs and leads.", 20_000),
    COIL_2(0x83, "Ignition coil 2", "Fires coil 2 a few times. Keep hands and fuel vapour away from the plugs and leads.", 20_000),
    TACH(0x86, "Tachometer", "Drives the tach output at 125 Hz for about 2 seconds. The fuel pump relay runs with it.", 10_000),
    INJECTOR_VERT(0x87, "Vertical injector", "Pulses the vertical cylinder injector. It will squirt whatever pressure is left in the rail.", 20_000),
    CLEAR_ERRORS(0x84, "Clear stored faults", "Erases the faults stored in the ECU's EEPROM.", 10_000),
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
        present = false; coils = false; version = 0; top = Var.LAST_STOCK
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
        log("Chip extension version $version: " + listOfNotNull(
            if (present) "mixture screw" else null, if (coils) "coil dwell" else null,
        ).joinToString(" and ").ifEmpty { "nothing this app knows" } + if (version >= 2) ", requests up to ${top.hex2()}h" else "")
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
        return present || coils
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

    /** The coils as they stand now, or null when the chip cannot report them. Twelve requests. */
    fun readCoils(): CoilReadout? {
        if (!coils) return null
        val codes = (Var.COIL1_DWELL..Var.COIL_STATUS).toList()
        val v = readMany(codes)
        return CoilReadout.from(v, base = v.getValue(Var.DWELL_BASE), adaptive = v.getValue(Var.COIL_STATUS) and 0x01 != 0)
    }
}
