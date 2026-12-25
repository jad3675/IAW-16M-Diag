package m16.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GearTest {
    private val real = Gearbox.D916.ratios()

    /** What the tracker said against what was so, over a made-up ride. */
    private class Tally { var inGear = 0; var said = 0; var right = 0; var out = 0; var stray = 0 }

    /**
     * Four runs up through the gears and back: slipping away from rest, a pull in each gear, a
     * few seconds held, coasting with the clutch in, stops. The GPS reports once a second,
     * [lagS] late, with a little noise. docs/test/gear.test.js rides the same road.
     */
    private fun ride(tracker: GearTracker, ratios: List<Double>, lagS: Double, top: Int = ratios.size): Tally {
        var seed = 7L
        fun rnd(): Double { seed = (seed * 1103515245 + 12345) and 0x7fffffff; return seed / 2147483647.0 - 0.5 }
        val dt = 1.0 / 15
        val tally = Tally()
        val past = ArrayList<DoubleArray>()
        var t = 0.0; var v = 0.0; var gear = 1; var clutch = true; var rpm = 1100.0; var lastFix = -1.0
        fun tick() {
            rpm = if (clutch) maxOf(1100.0, rpm - 4000 * dt) else v * ratios[gear - 1]
            past += doubleArrayOf(t, v)
            tracker.sample(t, (rpm + rnd() * 30).toInt())
            if (t - lastFix >= 1.0) {
                lastFix = t
                val was = past.last { it[0] <= t - lagS + 1e-9 || it === past.first() }[1]
                // the phone hands the fix over with its true age, and the tracker allows 0.3 s on top
                tracker.fix(t - (lagS - 0.3).coerceAtLeast(0.0), maxOf(0.0, was + rnd() * 0.8))
            }
            val truth = if (clutch || v < 1) 0 else gear
            val said = tracker.gear
            if (truth == 0) { tally.out++; if (said != null) tally.stray++ }
            else { tally.inGear++; if (said != null) { tally.said++; if (said == truth) tally.right++ } }
            t += dt
        }
        fun step(secs: Double, each: () -> Unit) { repeat(Math.round(secs / dt).toInt()) { each(); tick() } }
        fun shift(g: Int) { clutch = true; step(0.25) {}; gear = g; clutch = false }
        repeat(4) { lap ->
            clutch = true; v = 0.0; gear = 1; step(3.0) {}
            step(1.2) { v += 9 * dt }; clutch = false
            for (g in 1..top) {
                val to = if (lap % 2 == 1) 7000 else 5200
                while (v * ratios[gear - 1] < to) step(dt) { v += maxOf(4, 22 - g * 3) * dt }
                step(if (g == top) 25.0 else 6.0) { v += rnd() * 0.2 }
                if (g < top) shift(g + 1)
            }
            clutch = true; step(6.0) { v = maxOf(0.0, v - 6 * dt) }
            clutch = false
            for (g in top - 1 downTo 2) { shift(g); step(3.0) { v = maxOf(8.0, v - 9 * dt) } }
            clutch = true; step(8.0) { v = maxOf(0.0, v - 25 * dt) }
        }
        return tally
    }

    @Test fun theGearboxOnPaperGivesSensibleRoadSpeeds() {
        // a 916 on stock gearing does about 28 km/h per 1000 rpm in top and about 10 in first
        assertEquals(6, real.size)
        assertTrue(abs(1000 / real[5] - 28.4) < 0.5, "top: ${1000 / real[5]}")
        assertTrue(abs(1000 / real[0] - 9.9) < 0.3, "first: ${1000 / real[0]}")
        assertTrue(real.zipWithNext().all { (a, b) -> a > b })
        // one tooth off the front shortens every gear by the same fifteenth
        assertTrue(abs(Gearbox.D916.ratios(14, 36)[3] / real[3] - 15.0 / 14) < 1e-9)
        assertEquals(listOf("916", "748", "996"), Bike.DUCATI_TWIN.gearboxes.map { it?.name })
        assertTrue(Bike.MV_750.gearboxes.all { it == null } && Bike.MV_750.gearboxes.size == Bike.MV_750.presets.size)
    }

    @Test fun aRideWithTheGearboxKnownIsReadFromTheFirstPull() {
        for (lag in listOf(0.3, 0.8)) {
            val tracker = GearTracker(GearModel(real))
            val s = ride(tracker, real, lag)
            // What is wrong is the old gear still on show for the moment after a change, until a fix
            // from after it arrives. This ride changes gear every few seconds; a real one does not.
            assertTrue(s.right.toDouble() / s.said > 0.85, "lag $lag: right ${s.right} of ${s.said}")
            assertTrue(s.said.toDouble() / s.inGear > 0.7, "lag $lag: said ${s.said} of ${s.inGear}")
            assertTrue(s.stray.toDouble() / s.out < 0.35, "lag $lag: a gear shown ${s.stray} of ${s.out} samples out of gear")
        }
    }

    @Test fun seedsThatAreWrongTogetherAreCorrectedByOneFactor() {
        // the 996's primary drive and a rear sprocket two teeth bigger: every seed 9 % or so out
        val seeds = Gearbox.D996.ratios(15, 38)
        assertTrue(abs(seeds[5] / real[5] - 1) > 0.02)
        val model = GearModel(seeds)
        ride(GearTracker(model), real, 0.5)
        model.solve().forEachIndexed { i, r -> assertTrue(abs(r / real[i] - 1) < 0.02, "gear ${i + 1}: $r against ${real[i]}") }
    }

    @Test fun withNothingToldTheGearsAreFoundAndNumberedFromTheBottom() {
        val model = GearModel()
        assertNull(model.classify(real[2]))
        ride(GearTracker(model), real, 0.4)
        val found = model.solve()
        assertEquals(6, found.size)
        found.forEachIndexed { i, r -> assertTrue(abs(r / real[i] - 1) < 0.02, "gear ${i + 1}: $r against ${real[i]}") }
        assertEquals(3, model.classify(real[2] * 1.01))
        assertEquals(6, model.classify(real[5]))
        assertNull(model.classify((real[4] * real[5]).let(Math::sqrt)), "halfway between fifth and top is neither")
        // a ride that stays in the bottom three still numbers them 1 to 3
        val low = GearModel()
        ride(GearTracker(low), real, 0.4, top = 3)
        assertEquals(3, low.solve().size)
        assertEquals(2, low.classify(real[1]))
    }

    @Test fun noSpeedTooSlowOrAStopSaysNothing() {
        val tracker = GearTracker(GearModel(real))
        var t = 0.0
        repeat(60) { tracker.sample(t, 4000); if (it % 15 == 0) tracker.fix(t, 4000 / real[2]); t += 1.0 / 15 }
        assertEquals(3, tracker.gear)
        repeat(60) { tracker.sample(t, 4000); t += 1.0 / 15 }          // GPS gone: the gear is not kept for ever
        assertNull(tracker.gear)
        repeat(60) { tracker.sample(t, 1100); if (it % 15 == 0) tracker.fix(t, 8.0); t += 1.0 / 15 }
        assertNull(tracker.gear)
    }

    @Test fun theGearGoesInTheLogsLastColumn() {
        val d = LiveData(6000, 2.3, 28.0, 747, 24, 85, 120, 13.9, 128, 0x06)
        val cols = CsvLog.HEADER.split(",")
        assertEquals("gear", cols.last())
        assertEquals("4", CsvLog.row(1.0, d, PhoneData(speedKmh = 130.0), 4).split(",").last())
        val bare = CsvLog.row(1.0, d, PhoneData()).split(",")
        assertEquals(cols.size, bare.size)
        assertEquals("", bare.last())
    }
}
