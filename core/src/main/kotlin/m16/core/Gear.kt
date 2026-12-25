package m16.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A gearbox as the factory lists it, enough to say what engine speed per km/h each gear should
 * give. It is only ever a starting point: tyres wear, sprockets get changed and sources disagree
 * about primary drives, so what the ride shows takes over as soon as there is some of it.
 */
data class Gearbox(
    val name: String,
    val primary: Double,
    /** Internal ratios, first gear first. */
    val gears: List<Double>,
    val front: Int,
    val rear: Int,
    /** Rolling circumference of the rear tyre in metres. */
    val tyreM: Double = 1.95,
) {
    /** Expected rpm per km/h in each gear, first gear first, with these sprockets. */
    fun ratios(front: Int = this.front, rear: Int = this.rear): List<Double> =
        gears.map { primary * it * rear / front * (1000.0 / 60.0) / tyreM }

    companion object {
        private val WIDE = listOf(37.0 / 15, 30.0 / 17, 27.0 / 20, 24.0 / 22, 23.0 / 24, 24.0 / 28)
        private val CLOSE = listOf(37.0 / 15, 30.0 / 17, 28.0 / 20, 26.0 / 22, 24.0 / 23, 23.0 / 24)
        val D916 = Gearbox("916", 62.0 / 31, WIDE, 15, 36)
        val D748 = Gearbox("748", 62.0 / 31, CLOSE, 14, 38)
        val D996 = Gearbox("996", 59.0 / 32, WIDE, 15, 36)
    }
}

/**
 * Which gear the bike is in, from engine speed and GPS road speed. The ECU cannot say: it has no
 * speed input and no gear switch. In any one gear with the clutch out, rpm per km/h is a constant,
 * so riding leaves one sharp peak per gear in a histogram of that ratio.
 *
 * With [seeds] (expected rpm per km/h, first gear first) the peaks are matched to them, which
 * gives a gear from the first second and keeps the numbering right on a ride that never sees
 * first or top. Without, every peak with enough behind it is a gear and they are numbered from
 * the lowest up, which is right once first gear has been held above walking pace.
 *
 * docs/gear.js is the same method for the log viewer.
 */
class GearModel(seeds: List<Double>? = null) {
    private val seeds: List<Double>? = seeds?.takeIf { it.isNotEmpty() }
    private val h = DoubleArray(BINS)
    var total = 0
        private set

    /** rpm per km/h of each gear known so far, first gear first. */
    var ratios: List<Double> = this.seeds ?: emptyList()
        private set

    fun add(r: Double) {
        val b = binOf(r)
        if (b !in 0 until BINS) return
        h[b] += 1.0
        total++
    }

    private fun mass(r: Double, spread: Int): Double {
        val b = binOf(r)
        var m = 0.0
        for (i in maxOf(0, b - spread)..minOf(BINS - 1, b + spread)) m += h[i]
        return m
    }

    /** The weighted centre of what lies within [spread] bins of r, or r itself if too little does. */
    private fun centre(r: Double, spread: Int, least: Double): Double {
        val b = binOf(r)
        var m = 0.0
        var s = 0.0
        for (i in maxOf(0, b - spread)..minOf(BINS - 1, b + spread)) { m += h[i]; s += h[i] * (i + 0.5) }
        return if (m >= least) exp(LO + STEP * s / m) else r
    }

    /** Works the gears out again from everything added so far. */
    fun solve(): List<Double> {
        if (total < 6) return ratios
        val seeds = seeds
        if (seeds != null) {
            // One factor covers what the seeds get wrong together: tyre size, a sprocket, the
            // primary drive. The factor that puts the most gears on a peak wins; with nothing to
            // choose between two, the one nearer to no change.
            var best = 1.0
            var bestScore = -1.0
            for (k in -32..32) {
                val s = exp(k * 0.005)
                var score = -abs(k) * 0.02
                // the square root, so an hour on the motorway in top does not outvote three other gears
                for (seed in seeds) score += sqrt(mass(seed * s, 2))
                if (score > bestScore) { bestScore = score; best = s }
            }
            ratios = seeds.map { centre(it * best, 3, 4.0) }
            return ratios
        }
        val least = maxOf(4.0, total * 0.03)
        val m = DoubleArray(BINS)
        for (i in 0 until BINS) for (j in maxOf(0, i - 2)..minOf(BINS - 1, i + 2)) m[i] += h[j]
        val found = ArrayList<Pair<Double, Double>>()
        for (i in 0 until BINS) {
            if (m[i] < least) continue
            var top = true
            for (j in maxOf(0, i - 6)..minOf(BINS - 1, i + 6)) {
                if (m[j] > m[i] || (m[j] == m[i] && j < i)) { top = false; break }
            }
            if (top) found += centre(exp(LO + STEP * (i + 0.5)), 3, 1.0) to m[i]
        }
        ratios = found.sortedByDescending { it.second }.take(MAX_GEARS).map { it.first }.sortedDescending()
        return ratios
    }

    /** 1 for first gear and so on, or null if r is not close enough to any gear to say. */
    fun classify(r: Double): Int? {
        val g = ratios
        var best = -1
        var bestD = Double.MAX_VALUE
        for (i in g.indices) {
            val d = abs(ln(r / g[i]))
            if (d < bestD) { bestD = d; best = i }
        }
        if (best < 0) return null
        var tol = 0.06
        if (best > 0) tol = min(tol, 0.45 * abs(ln(g[best - 1] / g[best])))
        if (best < g.size - 1) tol = min(tol, 0.45 * abs(ln(g[best] / g[best + 1])))
        return if (bestD <= tol) best + 1 else null
    }

    companion object {
        private val LO = ln(10.0)
        private val STEP = ln(1.01)          // 10 to 535 rpm per km/h in 1 % steps
        private const val BINS = 400
        const val MAX_GEARS = 6
        private fun binOf(r: Double): Int = if (r > 0) floor((ln(r) - LO) / STEP).toInt() else -1
    }
}

/**
 * The gear as the ride goes. Fed every ECU sample and every GPS fix; a fix is compared with the
 * engine speed of the moment it describes, which is [lagS] before it arrived on top of its own
 * age. Two fixes in a row must agree before a gear is believed, so a slipping clutch and the
 * moment of a gear change say nothing. A gear is dropped as soon as a fix does not fit it, and
 * when nothing has agreed with it for a while. So after a change the reading goes blank and comes
 * back a second or two later: the log viewer, with the whole ride to look at, places changes better.
 */
class GearTracker(val model: GearModel, private val lagS: Double = 0.3) {
    private val times = DoubleArray(RING)
    private val rpms = IntArray(RING)
    private var head = 0
    private var count = 0
    private var lastFixAt = Double.NEGATIVE_INFINITY
    private var lastRatio = Double.NaN
    private var agreedAt = Double.NEGATIVE_INFINITY
    private var sinceSolve = 0
    private var now = 0.0

    /** The gear, or null when there is no saying: no speed, too slow, clutch in, between gears. */
    var gear: Int? = null
        private set

    fun sample(timeS: Double, rpm: Int) {
        now = timeS
        times[head] = timeS; rpms[head] = rpm
        head = (head + 1) % RING
        if (count < RING) count++
        if (gear != null && timeS - agreedAt > HOLD_S) gear = null
    }

    private fun rpmAt(t: Double): Double? {
        if (count == 0) return null
        var prevT = Double.NaN
        var prevR = 0
        for (k in 0 until count) {                       // oldest first
            val i = (head - count + k + RING) % RING
            if (times[i] >= t) {
                if (prevT.isNaN()) return rpms[i].toDouble()
                val f = (t - prevT) / (times[i] - prevT).coerceAtLeast(1e-6)
                return prevR + (rpms[i] - prevR) * f
            }
            prevT = times[i]; prevR = rpms[i]
        }
        return prevR.toDouble()
    }

    /** A new GPS fix: when it was taken, on the same clock as [sample], and the speed it gave. */
    fun fix(fixTimeS: Double, kmh: Double) {
        if (fixTimeS - lastFixAt < 0.2) return           // the same fix seen again
        val gap = fixTimeS - lastFixAt
        lastFixAt = fixTimeS
        val rpm = rpmAt(fixTimeS - lagS)
        if (rpm == null || kmh < MIN_KMH || rpm <= 0) {
            lastRatio = Double.NaN
            gear = null                                   // nothing is held over a stop
            return
        }
        val r = rpm / kmh
        val steady = !lastRatio.isNaN() && gap < HOLD_S && abs(ln(r / lastRatio)) < STEADY
        lastRatio = r
        if (steady && rpm >= MIN_RPM) {
            model.add(r)
            if (++sinceSolve >= 5) { sinceSolve = 0; model.solve() }
        }
        val g = model.classify(r)
        if (steady && g != null) {
            gear = g
            agreedAt = now
        } else if (g != gear) {
            gear = null                                   // this fix does not fit the gear on show: mid-change, or slipping
        }
    }

    companion object {
        private const val RING = 1024                     // several seconds of samples even when the chip streams
        const val MIN_KMH = 15.0                          // below this GPS speed is mostly noise
        const val MIN_RPM = 1800.0                        // below this the clutch is probably in and the engine idling
        private const val STEADY = 0.04
        private const val HOLD_S = 2.5
    }
}
