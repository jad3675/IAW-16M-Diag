package m16.core

import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HistoryTest {
    private fun sample(rpm: Int = 1200, battery: Double = 12.6, water: Int = 60, lambda: Double? = null) = LiveData(
        rpm = rpm, injectorMs = 3.0, advanceDeg = 9.5, baroMmHg = 737, airTempC = 20, waterTempC = water,
        tpsRaw = 30, batteryV = battery, tpsTrimRaw = 128, fgstat = 0x0E, lambda1 = lambda,
    )

    private val s = 1_000_000_000L

    @Test fun aSteadyBatteryDrawsAsAFlatLineNotAMountainRange() {
        val h = History()
        // A resting battery flickering by one count of the ECU's converter, 80 times a second for a minute.
        for (i in 0 until 4800) h.add(sample(battery = if (i % 3 == 0) 12.5625 else 12.625), i * s / 80)
        val e = h.envelope(Trace.BATTERY, History.TILE_SECONDS, 120)
        assertEquals(8.0, e.lo)
        assertEquals(16.0, e.hi)
        val (lo, hi) = assertNotNull(e.extremes)
        assertTrue(e.fraction(hi.toFloat()) - e.fraction(lo.toFloat()) < 0.01f, "one count must stay under 1% of the height")
        // Fitted for the large graph it still may not close in tighter than two volts.
        val f = h.envelope(Trace.BATTERY, History.FULL_SECONDS, 300, fit = true)
        assertTrue(f.hi - f.lo >= 2.0)
        assertTrue(f.fraction(hi.toFloat()) - f.fraction(lo.toFloat()) < 0.05f)
    }

    @Test fun aBriefDipSurvivesBeingSquashedIntoColumns() {
        val h = History()
        // A minute at 80 a second with the starter pulling the battery to 9.1 V for a tenth of a second.
        for (i in 0 until 4800) h.add(sample(battery = if (i in 2400 until 2408) 9.1 else 12.6), i * s / 80)
        val e = h.envelope(Trace.BATTERY, History.TILE_SECONDS, 60)     // 80 samples to a column
        val (lo, hi) = assertNotNull(e.extremes)
        assertEquals(9.1, lo, 0.01)
        assertEquals(12.6, hi, 0.01)
        val dipped = e.lows.indices.filter { e.lows[it] < 10f }
        assertEquals(1, dipped.size, "the dip belongs to one column")
        assertTrue(dipped[0] in 28..31, "and that column is half way along, where it happened: ${dipped[0]}")
        assertEquals(12.6f, e.highs[dipped[0]], 0.01f)
    }

    @Test fun theLineFollowsTheAverageNotTheMiddleOfTheOddReadings() {
        val h = History()
        // Idle on a 90 degree twin: mostly 1100 rpm, one revolution in ten read at 1400.
        for (i in 0 until 4800) h.add(sample(rpm = if (i % 10 == 0) 1400 else 1100), i * s / 80)
        val e = h.envelope(Trace.RPM, History.TILE_SECONDS, 60)
        for (c in 0 until 60) {
            assertEquals(1400f, e.highs[c]); assertEquals(1100f, e.lows[c])
            assertEquals(1130f, e.means[c], 1f)                  // the midpoint would say 1250
        }
        assertEquals(1130.0, e.average!!, 0.5)
        assertNull(History().envelope(Trace.RPM, 60.0, 10).average)
    }

    @Test fun theWindowEndsAtTheNewestSampleAndOldReadingsFallOutOfIt() {
        val h = History()
        for (i in 0 until 200) h.add(sample(rpm = 1000 + i * 10), i * s)      // one a second for 200 s
        val e = h.envelope(Trace.RPM, 60.0, 60)
        assertEquals(2990f, e.highs[59])                 // newest on the right
        assertEquals(2400f, e.lows[0])                   // 59 s earlier on the left
        assertEquals(2400.0, e.extremes!!.first)
        assertEquals(0.0, e.lo); assertEquals(11000.0, e.hi)
    }

    @Test fun aGapInTheReadingsIsLeftEmpty() {
        val h = History()
        for (i in 0 until 20) h.add(sample(), i * s)
        for (i in 40 until 60) h.add(sample(), i * s)    // the ECU reset and was away for 20 s
        val e = h.envelope(Trace.WATER, 60.0, 60)
        assertTrue(e.lows[59 - 25].isNaN(), "nothing was read 25 s ago")
        assertFalse(e.lows[59 - 5].isNaN())
        assertFalse(e.lows[59 - 45].isNaN())
    }

    @Test fun onlyTheLastOfTooManySamplesAreKept() {
        val h = History(capacity = 100)
        for (i in 0 until 250) h.add(sample(rpm = i), i * s)
        assertEquals(100, h.size)
        assertEquals(249 * s, h.latestNanos)
        val e = h.envelope(Trace.RPM, 1000.0, 1000)
        assertEquals(150.0, e.extremes!!.first)
        assertEquals(249.0, e.extremes!!.second)
    }

    @Test fun aReadingOffTheFixedScaleWidensItRatherThanVanishing() {
        val h = History()
        h.add(sample(battery = 6.5, water = 131), 0)
        assertEquals(6.5, h.envelope(Trace.BATTERY, 60.0, 10).lo)
        assertEquals(131.0, h.envelope(Trace.WATER, 60.0, 10).hi)
    }

    @Test fun aFrozenCopyStopsWhileTheOriginalCarriesOn() {
        val h = History()
        for (i in 0 until 10) h.add(sample(rpm = 1000), i * s)
        val frozen = h.freeze()
        for (i in 10 until 20) h.add(sample(rpm = 5000), i * s)
        assertEquals(1000.0, frozen.envelope(Trace.RPM, 60.0, 60).extremes!!.second)
        assertEquals(9 * s, frozen.latestNanos)
        assertEquals(5000.0, h.envelope(Trace.RPM, 60.0, 60).extremes!!.second)
    }

    @Test fun aReadingTheLinkCannotGiveHasNoTrace() {
        val h = History()
        assertNull(h.envelope(Trace.RPM, 60.0, 10).extremes)
        h.add(sample(), 0)
        assertFalse(h.has(Trace.LAMBDA_1))
        assertTrue(h.envelope(Trace.LAMBDA_1, 60.0, 10).empty)
        h.add(sample(lambda = 0.92), s)
        assertTrue(h.has(Trace.LAMBDA_1))
        h.clear()
        assertFalse(h.has(Trace.RPM))
    }

    @Test fun aFittedScaleReadsInRoundNumbersAndHoldsEveryReading() {
        assertEquals(1.0, History.niceStep(0.55)); assertEquals(0.5, History.niceStep(0.5)); assertEquals(2.5, History.niceStep(2.1))
        assertEquals(300.0, History.niceStep(260.0)); assertEquals(0.05, History.niceStep(0.05), 1e-12)
        val cases = listOf(
            Triple(Trace.BATTERY, 13.8125, 13.875), Triple(Trace.BATTERY, 9.1, 14.4), Triple(Trace.WATER, 18.0, 96.0),
            Triple(Trace.RPM, 1180.0, 10650.0), Triple(Trace.THROTTLE, 0.55, 0.57), Triple(Trace.ADVANCE, -4.0, 41.5),
            Triple(Trace.BARO, 736.0, 738.0), Triple(Trace.INJECTOR, 2.9, 3.1),
        )
        for ((trace, a, b) in cases) {
            val h = History()
            h.add(of(trace, a), 0); h.add(of(trace, b), s)
            val e = h.envelope(trace, 60.0, 60, fit = true)
            val (lo, hi) = e.extremes!!
            assertTrue(e.lo <= lo && e.hi >= hi, "$trace: $lo..$hi must sit inside ${e.lo}..${e.hi}")
            assertTrue(e.hi - e.lo >= trace.minSpan, "$trace: no tighter than its least span")
            assertTrue(e.hi - e.lo <= max((hi - lo) * 2.6, trace.minSpan * 2.6), "$trace: and not so loose the trace is lost: ${e.lo}..${e.hi}")
            val step = (e.hi - e.lo) / 4
            assertEquals(History.niceStep(step), step, step * 1e-6, "$trace: round steps")
            assertEquals(0.0, Math.IEEEremainder(e.lo, step), step * 1e-6, "$trace: starting on one")
            assertTrue(e.axisDecimals <= 2)
            if (trace.lo >= 0 && lo >= 0) assertTrue(e.lo >= 0, "$trace: nothing below zero for a reading that cannot be")
        }
    }

    private fun of(trace: Trace, v: Double): LiveData = when (trace) {
        Trace.BATTERY -> sample(battery = v)
        Trace.WATER -> sample(water = v.toInt())
        Trace.RPM -> sample(rpm = v.toInt())
        Trace.THROTTLE -> sample().copy(tpsRaw = Math.round(v / (5.0 / 255)).toInt())
        Trace.ADVANCE -> sample().copy(advanceDeg = v)
        Trace.BARO -> sample().copy(baroMmHg = v.toInt())
        Trace.INJECTOR -> sample().copy(injectorMs = v)
        else -> sample(lambda = v)
    }
}
