package m16.core

import kotlin.math.abs
import kotlin.math.sign

/** What a slow closed-to-open-to-closed throttle sweep showed about the sensor. */
data class TpsSweepResult(
    val samples: Int,
    val lowestRaw: Int,
    val highestRaw: Int,
    /** Single readings that jumped away from both neighbours and came straight back: a worn track or bad connection. */
    val spikes: Int,
    val biggestStep: Int,
) {
    val reachedWideOpen: Boolean get() = highestRaw >= 200
    val sweptEnough: Boolean get() = highestRaw - lowestRaw >= 60 && samples >= 30
}

/**
 * Collects throttle readings while the twistgrip is opened and closed slowly, and looks for the
 * signature of a worn sensor: a reading that leaps away and returns within one sample.
 */
class TpsSweep {
    private val raw = ArrayList<Int>()

    @Synchronized fun add(tpsRaw: Int) { raw += tpsRaw }

    @Synchronized
    fun result(): TpsSweepResult {
        if (raw.isEmpty()) return TpsSweepResult(0, 0, 0, 0, 0)
        var spikes = 0
        var biggest = 0
        val steps = ArrayList<Int>()
        for (i in 1 until raw.size) {
            val step = abs(raw[i] - raw[i - 1])
            biggest = maxOf(biggest, step)
            if (step > 0) steps += step
        }
        // A quick sweep moves a long way between readings, and turning round at the stop then looks
        // like a jump out and back. So a spike has to stand well clear of the sweep's usual step.
        val usual = if (steps.isEmpty()) 0 else steps.sorted()[steps.size / 2]
        val limit = maxOf(SPIKE, 3 * usual)
        for (i in 1 until raw.size - 1) {
            val before = raw[i] - raw[i - 1]
            val after = raw[i] - raw[i + 1]
            if (abs(before) >= limit && abs(after) >= limit && before.sign == after.sign) spikes++
        }
        return TpsSweepResult(raw.size, raw.min(), raw.max(), spikes, biggest)
    }

    companion object {
        /** Fewest counts (about 20 mV each) a reading must stand off from both neighbours to count as a spike. */
        const val SPIKE = 6
    }
}

/** What one recorded log says the ECU did in each map cell. Index is tpsCell * 16 + rpmCell. */
class LogCells(
    val rows: Int,
    val count: IntArray,
    /** Mean injector time in ms, NaN where the log never went. */
    val injMs: FloatArray,
    /** Mean spark advance in degrees, NaN where the log never went. */
    val advDeg: FloatArray,
    val meanWaterC: Double?,
)

/** Cell-by-cell difference between two logs, second minus first, only where both have enough samples. */
class CellDiff(
    /** Change in injector time, percent. NaN where the logs do not overlap. */
    val injPct: FloatArray,
    /** Change in spark advance, degrees. NaN where the logs do not overlap. */
    val advDeg: FloatArray,
    val sharedCells: Int,
    val meanInjPct: Double,
    val meanAdvDeg: Double,
)

object LogCompare {
    const val MIN_SAMPLES = 5

    /**
     * Sorts a log's rows into map cells using the grid currently in force, not the cell columns
     * stored in the file, so two logs recorded against different grids still line up.
     */
    fun cells(lines: Sequence<String>): LogCells? {
        val it = lines.iterator()
        if (!it.hasNext()) return null
        val cols = it.next().split(",")
        val cRpm = cols.indexOf("rpm"); val cTps = cols.indexOf("tps_raw")
        val cInj = cols.indexOf("inj_ms"); val cAdv = cols.indexOf("advance_deg"); val cWater = cols.indexOf("water_c")
        if (cRpm < 0 || cTps < 0 || cInj < 0 || cAdv < 0) return null
        val n = MapGrid.SIZE * MapGrid.SIZE
        val count = IntArray(n)
        val inj = DoubleArray(n)
        val adv = DoubleArray(n)
        var rows = 0
        var water = 0.0
        var waterN = 0
        while (it.hasNext()) {
            val f = it.next().split(",")
            val rpm = f.getOrNull(cRpm)?.toIntOrNull() ?: continue
            val tps = f.getOrNull(cTps)?.toIntOrNull() ?: continue
            val i = f.getOrNull(cInj)?.toDoubleOrNull() ?: continue
            val a = f.getOrNull(cAdv)?.toDoubleOrNull() ?: continue
            if (rpm <= 0) continue                                  // engine stopped
            val cell = MapGrid.tpsCell(tps) * MapGrid.SIZE + MapGrid.rpmCell(rpm)
            count[cell]++; inj[cell] += i; adv[cell] += a; rows++
            f.getOrNull(cWater)?.toDoubleOrNull()?.let { w -> water += w; waterN++ }
        }
        return LogCells(
            rows, count,
            FloatArray(n) { if (count[it] == 0) Float.NaN else (inj[it] / count[it]).toFloat() },
            FloatArray(n) { if (count[it] == 0) Float.NaN else (adv[it] / count[it]).toFloat() },
            if (waterN > 0) water / waterN else null,
        )
    }

    fun diff(a: LogCells, b: LogCells, minSamples: Int = MIN_SAMPLES): CellDiff {
        val n = a.count.size
        val injPct = FloatArray(n) { Float.NaN }
        val adv = FloatArray(n) { Float.NaN }
        var shared = 0
        var sumInj = 0.0
        var sumAdv = 0.0
        for (i in 0 until n) {
            if (a.count[i] < minSamples || b.count[i] < minSamples || a.injMs[i] <= 0f) continue
            injPct[i] = (b.injMs[i] - a.injMs[i]) / a.injMs[i] * 100f
            adv[i] = b.advDeg[i] - a.advDeg[i]
            shared++; sumInj += injPct[i]; sumAdv += adv[i]
        }
        return CellDiff(injPct, adv, shared, if (shared > 0) sumInj / shared else 0.0, if (shared > 0) sumAdv / shared else 0.0)
    }
}
