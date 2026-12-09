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
    const val BARO = 0x06             // x 3 mmHg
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
    const val CUR_SENSOR_SIGN = 0x2B
    const val CUR_OUTPUT_SIGN = 0x2C
    const val CUR_FUNCTION_FLAGS = 0x2D
    const val SAVED_SENSOR_SIGN = 0x2E
    const val SAVED_OUTPUT_SIGN = 0x2F
    const val SAVED_FUNCTION_FLAGS = 0x30
    const val LAST_VALID = 0x30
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
    fun baro(raw: Int): Int = raw * 3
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
