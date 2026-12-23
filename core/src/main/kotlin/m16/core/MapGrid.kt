package m16.core

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Breakpoints of the 16 x 16 fuel and ignition maps, the throttle sensor lookup, and, when they
 * were read from a chip image, the map values themselves.
 */
class MapTables(
    /** File name of the chip image these came from, or null for a built-in grid. */
    val source: String?,
    /** What to call this grid on screen. */
    val label: String,
    /** RPM breakpoints, ascending. */
    val rpmAxis: IntArray,
    /** Throttle breakpoints, ascending, in the firmware's unit of 1/409.6 degree. */
    val tpsAxisWords: IntArray,
    /** Throttle opening for each raw 8-bit TPS reading, in 1/409.6 degree. */
    val tpsLookup: IntArray,
    // Map values in ascending order of both indexes: [tpsCell * 16 + rpmCell]
    private val fuelMap: IntArray? = null,
    private val ignitionMap: IntArray? = null,
) {
    val hasFuel: Boolean get() = fuelMap != null
    val hasIgnition: Boolean get() = ignitionMap != null

    /** Fuel map value in raw table units. */
    fun fuel(rpmCell: Int, tpsCell: Int): Int? = fuelMap?.get(tpsCell * MapGrid.SIZE + rpmCell)

    fun ignitionDeg(rpmCell: Int, tpsCell: Int): Double? = ignitionMap?.get(tpsCell * MapGrid.SIZE + rpmCell)?.div(2.0)

    /** Fuel map value between breakpoints, interpolated the way the ECU does it. Positions are in cells, 0..15. */
    fun fuelAt(rpmPos: Double, tpsPos: Double): Double? =
        fuelMap?.let { m -> MapGrid.bilinear(rpmPos, tpsPos) { r, t -> m[t * MapGrid.SIZE + r].toDouble() } }

    fun ignitionDegAt(rpmPos: Double, tpsPos: Double): Double? =
        ignitionMap?.let { m -> MapGrid.bilinear(rpmPos, tpsPos) { r, t -> m[t * MapGrid.SIZE + r] / 2.0 } }

    companion object {
        const val WORDS_PER_DEGREE = 409.6

        /**
         * The 1.6M's throttle sensor characteristic: nothing below the idle stop, then two
         * straight sections, the upper one about four times as steep.
         */
        fun defaultLookup(): IntArray = IntArray(256) { raw ->
            when {
                raw <= 8 -> 0
                raw <= 171 -> ((raw - 8) * 75.36).roundToInt()
                else -> 12575 + (raw - 172) * 288
            }
        }

        /** Fuel map breakpoints of the stock 916 chip. */
        val PRESET_916 = MapTables(
            source = null, label = "916",
            rpmAxis = intArrayOf(1000, 1500, 2000, 2500, 3000, 3500, 4000, 4500, 5000, 5500, 6000, 7000, 8000, 9000, 10000, 10500),
            tpsAxisWords = intArrayOf(450, 818, 1063, 1309, 1841, 2659, 3886, 5113, 7158, 8794, 10839, 12066, 13497, 17383, 23518, 32311),
            tpsLookup = defaultLookup(),
        )

        /** Fuel map breakpoints of the 748, which revs higher. */
        val PRESET_748 = MapTables(
            source = null, label = "748",
            rpmAxis = intArrayOf(1000, 1500, 2000, 2500, 3000, 3500, 4000, 4500, 5000, 6000, 7000, 8000, 9000, 10000, 11000, 11500),
            tpsAxisWords = intArrayOf(491, 818, 1063, 1309, 1841, 2659, 3886, 5113, 7158, 8794, 10634, 12066, 13497, 17383, 23518, 32311),
            tpsLookup = defaultLookup(),
        )

        /** Fuel map breakpoints of the 996. */
        val PRESET_996 = MapTables(
            source = null, label = "996",
            rpmAxis = intArrayOf(1000, 1500, 2000, 2750, 3500, 4500, 5000, 5500, 5750, 6250, 6750, 7500, 7800, 8250, 8600, 10300),
            tpsAxisWords = intArrayOf(654, 941, 1350, 1881, 2536, 3763, 4908, 6340, 8180, 10225, 12270, 15133, 18405, 22495, 27812, 33538),
            tpsLookup = defaultLookup(),
        )

        /**
         * Fuel map breakpoints of an MV Agusta F4 750, from the one chip seen (a race chip). Its
         * throttle sensor table is the Ducati one, value for value.
         */
        val PRESET_F4_750 = MapTables(
            source = null, label = "F4 750",
            rpmAxis = intArrayOf(900, 1150, 1800, 2700, 3000, 3500, 5000, 6000, 7000, 8000, 9250, 10500, 11700, 12700, 13200, 13800),
            tpsAxisWords = intArrayOf(454, 601, 1023, 1227, 1636, 2250, 2863, 3681, 4908, 6544, 8589, 11452, 15133, 19632, 24540, 31698),
            tpsLookup = defaultLookup(),
        )

        /** Fuel map breakpoints of an MV Agusta Brutale 910 R, from the one chip seen. Same throttle sensor table again. */
        val PRESET_BRUTALE_910 = MapTables(
            source = null, label = "Brutale 910",
            rpmAxis = intArrayOf(900, 1200, 1800, 2500, 3000, 3500, 4000, 4500, 5000, 6000, 7000, 8000, 9500, 11000, 11750, 12500),
            tpsAxisWords = intArrayOf(736, 941, 1023, 1309, 1718, 2250, 2863, 3681, 4908, 6544, 8589, 11452, 15133, 19632, 24540, 31698),
            tpsLookup = defaultLookup(),
        )

        /** Fuel map breakpoints of a 2000 Monster 900 i.e. with the 1.5M, from one stock chip. Same throttle sensor table as the 1.6M. */
        val PRESET_M900IE = MapTables(
            source = null, label = "M900 i.e.",
            rpmAxis = intArrayOf(1000, 1200, 1500, 2000, 2500, 3000, 3500, 3800, 4100, 4600, 5000, 5700, 6200, 6800, 7400, 8400),
            tpsAxisWords = intArrayOf(1055, 1309, 1636, 2045, 2454, 2945, 3886, 4908, 6340, 7976, 10225, 13088, 16360, 19632, 24540, 32720),
            tpsLookup = defaultLookup(),
        )

        /** The Ducati grids. Which grids are on offer depends on the bike: see [Bike.presets]. */
        val PRESETS = listOf(PRESET_916, PRESET_748, PRESET_996)
        val DEFAULT = PRESET_916
    }
}

/**
 * Places a sample in the map cell the ECU was working from. Uses [tables], which is one of the
 * built-in grids until a chip image is loaded.
 */
object MapGrid {
    const val SIZE = 16

    @Volatile var tables: MapTables = MapTables.DEFAULT

    val rpmAxis: IntArray get() = tables.rpmAxis

    fun throttleDeg(tpsRaw: Int): Double = tables.tpsLookup[tpsRaw.coerceIn(0, 255)] / MapTables.WORDS_PER_DEGREE

    fun tpsAxisDeg(cell: Int): Double = tables.tpsAxisWords[cell] / MapTables.WORDS_PER_DEGREE

    /** Lowest raw TPS reading whose lookup value reaches [deg]. */
    fun rawForDeg(deg: Double): Int {
        val w = deg * MapTables.WORDS_PER_DEGREE
        val i = tables.tpsLookup.indexOfFirst { it >= w }
        return if (i < 0) 255 else i
    }

    private fun nearest(axis: IntArray, v: Double): Int {
        var best = 0
        for (i in axis.indices) if (abs(axis[i] - v) < abs(axis[best] - v)) best = i
        return best
    }

    private fun position(axis: IntArray, v: Double): Double {
        if (v <= axis[0]) return 0.0
        for (i in 0 until axis.size - 1) {
            if (v < axis[i + 1]) return i + (v - axis[i]) / (axis[i + 1] - axis[i])
        }
        return (axis.size - 1).toDouble()
    }

    /** Where [rpm] sits along the RPM breakpoints, in cells: 3.5 is halfway between the fourth and fifth. */
    fun rpmPos(rpm: Int): Double = position(tables.rpmAxis, rpm.toDouble())

    fun tpsPos(tpsRaw: Int): Double {
        val t = tables
        return position(t.tpsAxisWords, t.tpsLookup[tpsRaw.coerceIn(0, 255)].toDouble())
    }

    /** Weighted mean of the four breakpoints around a position. */
    fun bilinear(rpmPos: Double, tpsPos: Double, at: (rpmCell: Int, tpsCell: Int) -> Double): Double {
        val r0 = rpmPos.toInt().coerceIn(0, SIZE - 2)
        val t0 = tpsPos.toInt().coerceIn(0, SIZE - 2)
        val fr = (rpmPos - r0).coerceIn(0.0, 1.0)
        val ft = (tpsPos - t0).coerceIn(0.0, 1.0)
        val low = at(r0, t0) * (1 - fr) + at(r0 + 1, t0) * fr
        val high = at(r0, t0 + 1) * (1 - fr) + at(r0 + 1, t0 + 1) * fr
        return low * (1 - ft) + high * ft
    }

    /** Index of the RPM breakpoint closest to [rpm]. The ECU interpolates, so this is the cell carrying most of the weight. */
    fun rpmCell(rpm: Int): Int = nearest(tables.rpmAxis, rpm.toDouble())

    fun tpsCell(tpsRaw: Int): Int {
        val t = tables
        return nearest(t.tpsAxisWords, t.tpsLookup[tpsRaw.coerceIn(0, 255)].toDouble())
    }
}

/**
 * Reads the map breakpoints and values out of a 1.6M EPROM image (27C256 or 27C512 dump).
 *
 * Different firmware builds keep the tables a few bytes apart, so the breakpoints are looked for
 * near where the stock firmware has them and accepted only if they look like breakpoints: sixteen
 * strictly falling values in a believable range. The throttle lookup moves around more, so it is
 * found by its shape instead. Map values are only returned when they pass a sanity check, so an
 * unfamiliar firmware gives breakpoints without values, never nonsense.
 */
object ChipImage {
    private const val TPS_AXIS = 0xF07E
    private const val RPM_AXIS = 0xF0BE
    private const val FUEL_MAP = 0xF15E
    private const val IGNITION_MAP = 0xF49D
    private const val SHIFT_RANGE = 16
    private const val N = MapGrid.SIZE

    /**
     * Says what is wrong with a file that cannot be a usable chip image, or null if nothing obvious is.
     * Catches the two ways dumps usually go bad: a blank chip, and a binary that passed through
     * something that treated it as text.
     */
    fun problem(image: ByteArray): String? = when {
        image.size != 0x8000 && image.size != 0x10000 ->
            "it is ${image.size} bytes; a 1.6M chip image is exactly 32768 or 65536"
        image.all { it == 0xFF.toByte() } || image.all { it == 0.toByte() } ->
            "it is blank: every byte is the same"
        // real firmware is full of zero bytes; none at all means they were turned into something else on the way
        image.none { it == 0.toByte() } ->
            "it has no zero bytes at all, which means it was damaged by being saved or copied as text. Download it again as a binary file."
        else -> null
    }

    fun parse(image: ByteArray, name: String): MapTables? {
        if (problem(image) != null) return null
        val base = 0x10000 - image.size                    // the chip sits at the top of the address space
        fun u8(addr: Int) = image[addr - base].toInt() and 0xFF
        fun word(addr: Int) = (u8(addr) shl 8) or u8(addr + 1)
        fun falling(addr: Int): IntArray? {
            if (addr < base || addr + 2 * N > 0x10000) return null
            val v = IntArray(N) { word(addr + 2 * it) }
            return if ((0 until N - 1).all { v[it] > v[it + 1] }) v else null
        }

        val shift = (0..SHIFT_RANGE).flatMap { listOf(it, -it) }.distinct().firstOrNull { s ->
            val rpm = falling(RPM_AXIS + s)
            val tps = falling(TPS_AXIS + s)
            rpm != null && tps != null && rpm.last() >= 1200 && rpm.first() <= 80_000 && tps.first() <= 37_000
        } ?: return null

        // stored highest first; the app counts cells upwards
        val rpmStored = falling(RPM_AXIS + shift)!!
        val tpsStored = falling(TPS_AXIS + shift)!!
        fun map(addr: Int): IntArray? {
            if (addr < base || addr + N * N > 0x10000) return null
            // rows are RPM, columns are throttle, both highest first
            return IntArray(N * N) { i -> u8(addr + (N - 1 - i % N) * N + (N - 1 - i / N)) }
        }
        return MapTables(
            source = name, label = name,
            rpmAxis = IntArray(N) { rpmStored[N - 1 - it] / 4 },
            tpsAxisWords = IntArray(N) { tpsStored[N - 1 - it] },
            tpsLookup = findLookup(image) ?: MapTables.defaultLookup(),
            fuelMap = map(FUEL_MAP + shift)?.takeIf(::looksLikeFuel),
            ignitionMap = map(IGNITION_MAP + shift)?.takeIf(::looksLikeIgnition),
        )
    }

    // Firmware families do not all keep their maps in the same place. Rather than print whatever
    // bytes happen to be at the expected address, a map is only used if it behaves like one.

    /** More throttle means more fuel, at practically every engine speed. */
    private fun looksLikeFuel(m: IntArray): Boolean =
        (0 until N).count { r -> m[(N - 1) * N + r] > m[r] } >= N - 2

    /** Nothing beyond 65 degrees, and more advance at the top of the rev range than at the bottom. */
    private fun looksLikeIgnition(m: IntArray): Boolean {
        if (m.any { it > 130 }) return false
        val lowRpm = (0 until N).sumOf { t -> m[t * N] }
        val highRpm = (0 until N).sumOf { t -> m[t * N + N - 1] }
        return highRpm > lowRpm
    }

    /** 256 words that start at zero, never fall, and end somewhere near full throttle. */
    private fun findLookup(image: ByteArray): IntArray? {
        fun word(off: Int) = ((image[off].toInt() and 0xFF) shl 8) or (image[off + 1].toInt() and 0xFF)
        for (off in 0..image.size - 512) {
            if (image[off].toInt() != 0 || image[off + 1].toInt() != 0) continue
            val end = word(off + 510)
            if (end !in 20_000..41_000 || word(off + 256) == 0) continue
            var prev = 0
            var ok = true
            for (i in 1 until 256) {
                val w = word(off + 2 * i)
                if (w < prev) { ok = false; break }
                prev = w
            }
            if (ok) return IntArray(256) { word(off + 2 * it) }
        }
        return null
    }
}

/**
 * Running mean of a measured value in each map cell, for building a picture of what the ECU
 * actually delivers across the map from live data alone. Index is tpsCell * 16 + rpmCell.
 */
class CellMeans {
    private val sums = DoubleArray(MapGrid.SIZE * MapGrid.SIZE)
    private val counts = IntArray(MapGrid.SIZE * MapGrid.SIZE)

    @Synchronized
    fun add(rpmCell: Int, tpsCell: Int, value: Double) {
        val i = tpsCell * MapGrid.SIZE + rpmCell
        sums[i] += value
        counts[i]++
    }

    /** Mean per cell, NaN where nothing has been measured yet. */
    @Synchronized fun snapshot(): FloatArray = FloatArray(sums.size) { if (counts[it] == 0) Float.NaN else (sums[it] / counts[it]).toFloat() }

    @Synchronized fun clear() { sums.fill(0.0); counts.fill(0) }
}

/** Seconds spent in each map cell. Index is tpsCell * 16 + rpmCell. */
class CellUsage {
    private val seconds = FloatArray(MapGrid.SIZE * MapGrid.SIZE)

    @Synchronized
    fun add(rpmCell: Int, tpsCell: Int, dtSeconds: Double) {
        if (dtSeconds <= 0 || dtSeconds > 1.0) return   // a gap that long is a dropout, not riding
        seconds[tpsCell * MapGrid.SIZE + rpmCell] += dtSeconds.toFloat()
    }

    @Synchronized fun snapshot(): FloatArray = seconds.copyOf()
    @Synchronized fun clear() = seconds.fill(0f)
}
