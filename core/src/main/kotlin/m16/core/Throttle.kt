package m16.core

import kotlin.math.ceil
import kotlin.math.floor

/** Where the idle stop should leave the throttle sensor for one model. */
data class IdleTarget(val model: String, val millivolts: Int, val degrees: Double)

/**
 * Throttle sensor setting figures for bikes with the 1.6M and its non-linear sensor.
 *
 * The idle figures are the ones collected by Brad Black (bikeboy.org, "4V Desmoquattro Non Linear
 * TPS Baseline Adjustment"). His rule of thumb, mV = degrees x 105 + 150 below 30 degrees, agrees
 * with the lookup table in the firmware to within one ADC step.
 */
object Throttle {
    /** Sensor output with the butterfly fully shut and the idle stop backed off. */
    const val BASELINE_MV = 150

    /** ECU connector pins to put a multimeter across to read the sensor directly. */
    const val METER_PINS = "16 and 30"

    val idleTargets = listOf(
        IdleTarget("916", 318, 1.6),
        IdleTarget("748", 287, 1.3),
        IdleTarget("748 USA", 344, 1.85),
        IdleTarget("748 Swiss", 308, 1.5),
        IdleTarget("748R", 381, 2.2),
        IdleTarget("996", 423, 2.6),
        IdleTarget("ST4 Euro", 344, 1.85),
        IdleTarget("ST4 USA / Swiss", 402, 2.4),
    )

    fun millivolts(tpsRaw: Int): Double = tpsRaw * ADC_VOLTS_PER_COUNT * 1000

    /**
     * The two ECU readings either side of a target voltage. The ECU measures in steps of about
     * 20 mV, so a target nearly always falls between two of them and either one counts as "there".
     */
    fun stepsAround(targetMv: Int): IntRange {
        val exact = targetMv / (ADC_VOLTS_PER_COUNT * 1000)
        return floor(exact).toInt()..ceil(exact).toInt()
    }

    enum class Fit { LOW, ON_TARGET, HIGH }

    fun fit(tpsRaw: Int, targetMv: Int): Fit {
        val steps = stepsAround(targetMv)
        return when {
            tpsRaw < steps.first -> Fit.LOW
            tpsRaw > steps.last -> Fit.HIGH
            else -> Fit.ON_TARGET
        }
    }
}
