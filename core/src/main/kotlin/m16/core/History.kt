package m16.core

import kotlin.math.max
import kotlin.math.min

/**
 * One reading that can be drawn against time. [lo] to [hi] is the scale a small trace is drawn on:
 * fixed, so that a steady reading looks steady. Stretching a trace to fill its box would turn one
 * count of jitter on a resting battery into a mountain range. [minSpan] is the least the scale may
 * shrink to when a large graph is fitted to what was recorded, for the same reason.
 */
enum class Trace(
    val label: String, val unit: String, val lo: Double, val hi: Double, val minSpan: Double, val decimals: Int,
    val of: (LiveData) -> Double?,
) {
    RPM("Engine speed", "rpm", 0.0, 11000.0, 2000.0, 0, { it.rpm.toDouble() }),
    BATTERY("Battery", "V", 8.0, 16.0, 2.0, 1, { it.batteryV }),
    THROTTLE("Throttle", "V", 0.0, 5.0, 1.0, 2, { it.tpsVoltsApprox }),
    WATER("Water", "°C", 0.0, 120.0, 20.0, 0, { it.waterTempC.toDouble() }),
    AIR("Air", "°C", -10.0, 60.0, 20.0, 0, { it.airTempC.toDouble() }),
    INJECTOR("Injector", "ms", 0.0, 12.0, 2.0, 2, { it.injectorMs }),
    INJECTOR_VERT("Vertical injector", "ms", 0.0, 12.0, 2.0, 2, { it.injectorVertMs }),
    ADVANCE("Advance", "°", 0.0, 50.0, 10.0, 1, { it.advanceDeg }),
    BARO("Barometer", "mmHg", 600.0, 800.0, 30.0, 0, { it.baroMmHg.toDouble() }),
    LAMBDA_1("Lambda 1", "λ", 0.7, 1.3, 0.2, 2, { it.lambda1 }),
    LAMBDA_2("Lambda 2", "λ", 0.7, 1.3, 0.2, 2, { it.lambda2 });

    fun format(v: Double): String = "%.${decimals}f".format(v)
}

/**
 * A stretch of a [Trace] cut into columns for drawing: the lowest, highest and average reading in
 * each, NaN where there was none. The average is what a line should follow: the midpoint of the
 * lowest and highest is pulled about by any single odd reading, and on a twin with uneven firing
 * gaps engine speed swings every revolution, so every column has odd readings.
 */
class Envelope(val lows: FloatArray, val highs: FloatArray, val means: FloatArray, val lo: Double, val hi: Double, val seconds: Double) {
    val columns: Int get() = lows.size
    val empty: Boolean get() = lows.all { it.isNaN() }
    /** The lowest and highest readings in the whole stretch, or null when there are none. */
    val extremes: Pair<Double, Double>? get() {
        var a = Float.NaN
        var b = Float.NaN
        for (i in lows.indices) if (!lows[i].isNaN()) {
            if (a.isNaN() || lows[i] < a) a = lows[i]
            if (b.isNaN() || highs[i] > b) b = highs[i]
        }
        return if (a.isNaN()) null else a.toDouble() to b.toDouble()
    }
    /** The average of every reading in the stretch, or null when there are none. */
    var average: Double? = null
        internal set
    /** Decimal places that show a quarter of the scale exactly, for labelling it. */
    val axisDecimals: Int get() {
        val step = (hi - lo) / 4
        for (d in 0..3) { val x = step * Math.pow(10.0, d.toDouble()); if (kotlin.math.abs(x - Math.round(x)) < 1e-6) return d }
        return 3
    }
    /** Where a reading sits on the scale: 0 at the bottom, 1 at the top. */
    fun fraction(v: Float): Float = ((v - lo) / (hi - lo)).toFloat()
}

/**
 * The last few minutes of every reading, kept whether or not a ride is being recorded, so that
 * something that has just happened can still be looked at. Every sample the ECU gives goes in
 * unsmoothed: a dip that lasts a tenth of a second is the thing worth seeing.
 */
class History(private val capacity: Int = DEFAULT_CAPACITY) {
    private val times = LongArray(capacity)
    private val values = Array(Trace.entries.size) { FloatArray(capacity) }
    private var head = 0        // where the next sample goes
    private var count = 0

    val size: Int @Synchronized get() = count

    /** When the newest sample was taken, on the clock the samples came with. Null when empty. */
    val latestNanos: Long? @Synchronized get() = if (count == 0) null else times[(head - 1 + capacity) % capacity]

    @Synchronized fun add(d: LiveData, atNanos: Long) {
        times[head] = atNanos
        for (t in Trace.entries) values[t.ordinal][head] = t.of(d)?.toFloat() ?: Float.NaN
        head = (head + 1) % capacity
        if (count < capacity) count++
    }

    @Synchronized fun clear() { head = 0; count = 0 }

    /** A copy that no longer changes, for a display that has been frozen. */
    @Synchronized fun freeze(): History = History(capacity).also { h ->
        System.arraycopy(times, 0, h.times, 0, capacity)
        for (i in values.indices) System.arraycopy(values[i], 0, h.values[i], 0, capacity)
        h.head = head
        h.count = count
    }

    /** True if [trace] has had any reading at all: lambda has none on a cable. */
    @Synchronized fun has(trace: Trace): Boolean {
        val v = values[trace.ordinal]
        for (k in 0 until count) if (!v[(head - 1 - k + 2 * capacity) % capacity].isNaN()) return true
        return false
    }

    /**
     * The [seconds] up to the newest sample, in [columns] columns, oldest first. With [fit] the
     * scale closes in on what was recorded, though never tighter than the trace's least span;
     * without it the trace's fixed scale is used, widened only if a reading falls outside it.
     */
    @Synchronized fun envelope(trace: Trace, seconds: Double, columns: Int, fit: Boolean = false): Envelope {
        val lows = FloatArray(columns) { Float.NaN }
        val highs = FloatArray(columns) { Float.NaN }
        val sums = DoubleArray(columns)
        val counts = IntArray(columns)
        var dataLo = Double.NaN
        var dataHi = Double.NaN
        if (count > 0) {
            val end = times[(head - 1 + capacity) % capacity]
            val spanNanos = seconds * 1e9
            val v = values[trace.ordinal]
            for (k in 0 until count) {
                val i = (head - 1 - k + 2 * capacity) % capacity
                val age = end - times[i]
                if (age < 0) continue               // a clock that stepped back: not part of this stretch
                if (age >= spanNanos) break
                val x = v[i]
                if (x.isNaN()) continue
                val c = (columns - 1 - (age / spanNanos * columns).toInt()).coerceIn(0, columns - 1)
                if (lows[c].isNaN() || x < lows[c]) lows[c] = x
                if (highs[c].isNaN() || x > highs[c]) highs[c] = x
                sums[c] += x
                counts[c]++
                if (dataLo.isNaN() || x < dataLo) dataLo = x.toDouble()
                if (dataHi.isNaN() || x > dataHi) dataHi = x.toDouble()
            }
        }
        var lo = trace.lo
        var hi = trace.hi
        if (!dataLo.isNaN()) {
            if (fit) {
                // Four equal steps of a round size, so the scale reads 12, 13, 14 and not 12.7, 13.3, 13.8.
                var step = niceStep(max(dataHi - dataLo, trace.minSpan) * 1.1 / 4)
                while (true) {
                    lo = kotlin.math.floor(((dataHi + dataLo) / 2 - 2 * step) / step + 1e-9) * step
                    if (lo > dataLo) lo -= step
                    // Centred on the readings, but not reaching below the usual scale for nothing: no negative rpm.
                    val floor = min(kotlin.math.floor(trace.lo / step) * step, kotlin.math.floor(dataLo / step + 1e-9) * step)
                    if (lo < floor) lo = floor
                    hi = lo + 4 * step
                    if (hi >= dataHi) break
                    step = niceStep(step * 1.01)
                }
            } else {
                lo = min(lo, dataLo)
                hi = max(hi, dataHi)
            }
        }
        val means = FloatArray(columns) { if (counts[it] == 0) Float.NaN else (sums[it] / counts[it]).toFloat() }
        val n = counts.sum()
        return Envelope(lows, highs, means, lo, hi, seconds).also { if (n > 0) it.average = sums.sum() / n }
    }

    companion object {
        /** The next of 1, 2, 2.5, 3, 4, 5 times a power of ten at or above [x]. */
        internal fun niceStep(x: Double): Double {
            val p = Math.pow(10.0, kotlin.math.floor(kotlin.math.log10(x)))
            for (m in doubleArrayOf(1.0, 2.0, 2.5, 3.0, 4.0, 5.0, 10.0)) if (m * p >= x * (1 - 1e-9)) return m * p
            return 10 * p
        }

        /** Five minutes at the fastest the ECU answers, with room to spare. */
        const val DEFAULT_CAPACITY = 30_000
        const val TILE_SECONDS = 60.0
        const val FULL_SECONDS = 300.0
    }
}
