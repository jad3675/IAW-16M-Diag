package m16.core

import java.util.Locale

/** What the phone adds to each logged sample. Any of it can be missing. */
data class PhoneData(
    val speedKmh: Double? = null,
    /** How old the GPS fix behind [speedKmh] was when this was put together, in seconds. */
    val fixAgeS: Double? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val accuracyM: Double? = null,
    val accelX: Double? = null,
    val accelY: Double? = null,
    val accelZ: Double? = null,
    /** The phone's own barometer, where it has one. True local pressure, not corrected to sea level. */
    val pressureMmHg: Double? = null,
)

/**
 * One CSV row per ECU sample. RPM, throttle and injector time are fresh in every row; advance is
 * refreshed every other sample and the slow values (temperatures, barometer, battery) every dozen.
 */
object CsvLog {
    const val HEADER = "time_s,rpm,tps_raw,tps_deg,inj_ms,advance_deg,water_c,air_c,baro_mmhg,battery_v," +
        "fgstat_hex,rpm_cell,tps_cell,gps_kmh,rpm_per_kmh,gps_lat,gps_lon,gps_acc_m,accel_x,accel_y,accel_z,phone_baro_mmhg,mix_screw,baro_raw," +
        "lambda_1,lambda_2,wb1_v,wb2_v,coil1_dwell_ms,coil2_dwell_ms,coil1_charge_ms,coil2_charge_ms,inj_vert_ms,gear"

    /** Columns that say where the bike was. Road speed is not among them. */
    private val POSITION_COLUMNS = setOf("gps_lat", "gps_lon")

    /**
     * The same log with the position columns emptied, for sharing a ride without saying where it
     * was. The columns stay, so everything that reads the file still finds the others in place.
     */
    fun withoutPosition(lines: Sequence<String>): Sequence<String> = sequence {
        var blank: Set<Int>? = null
        for (line in lines) {
            val cut = blank
            if (cut == null) {
                blank = line.split(',').withIndex().filter { it.value.trim() in POSITION_COLUMNS }.map { it.index }.toSet()
                yield(line)
            } else if (cut.isEmpty() || line.isEmpty()) {
                yield(line)
            } else {
                yield(line.split(',').mapIndexed { i, v -> if (i in cut) "" else v }.joinToString(","))
            }
        }
    }

    private fun f(v: Double?, digits: Int): String = if (v == null) "" else String.format(Locale.US, "%.${digits}f", v)

    fun row(timeS: Double, d: LiveData, p: PhoneData, gear: Int? = null): String {
        // RPM per km/h is constant in any one gear, so it identifies the gear without a gear sensor.
        val ratio = p.speedKmh?.takeIf { it >= 10.0 && d.rpm > 0 }?.let { d.rpm / it }
        return listOf(
            f(timeS, 3), d.rpm.toString(), d.tpsRaw.toString(), f(MapGrid.throttleDeg(d.tpsRaw), 1),
            f(d.injectorMs, 3), f(d.advanceDeg, 1), d.waterTempC.toString(), d.airTempC.toString(),
            d.baroMmHg.toString(), f(d.batteryV, 2), d.fgstat.hex2(),
            MapGrid.rpmCell(d.rpm).toString(), MapGrid.tpsCell(d.tpsRaw).toString(),
            f(p.speedKmh, 1), f(ratio, 1), f(p.lat, 6), f(p.lon, 6), f(p.accuracyM, 1),
            f(p.accelX, 2), f(p.accelY, 2), f(p.accelZ, 2), f(p.pressureMmHg, 1),
            d.screw?.toString() ?: "", d.baroRaw?.toString() ?: "",
            f(d.lambda1, 3), f(d.lambda2, 3), f(d.wb1Volts, 3), f(d.wb2Volts, 3),
            f(d.coils?.dwellUs?.get(0)?.div(1000.0), 3), f(d.coils?.dwellUs?.get(1)?.div(1000.0), 3),
            f(d.coils?.chargeUs?.get(0)?.div(1000.0), 3), f(d.coils?.chargeUs?.get(1)?.div(1000.0), 3),
            f(d.injectorVertMs, 3), gear?.toString() ?: "",
        ).joinToString(",")
    }
}

/**
 * Polls for logging. A full sweep of every value takes 13 requests. Here each sample costs 8:
 * engine speed, throttle and injector time every time, plus one value from a rotation in which
 * spark advance comes up every other sample and the slow-moving values take turns in between.
 */
class LivePoller(private val ecu: Ecu16M) {
    private var last: LiveData? = null
    private var slot = 0

    private val rotation = intArrayOf(
        Var.ADVANCE, Var.WATER_TEMP, Var.ADVANCE, Var.BATTERY, Var.ADVANCE, Var.FGSTAT,
        Var.ADVANCE, Var.AIR_TEMP, Var.ADVANCE, Var.BARO, Var.ADVANCE, Var.TPS_TRIM,
    )

    /** Forget everything, so the next sample is a full sweep. Call after the ECU has reset. */
    fun reset() { last = null }

    fun next(): LiveData {
        val prev = last ?: return ecu.readLive().also { last = it }
        var d = prev.copy(
            rpm = Scale.rpm(ecu.readWordStable(Var.REV_MSB, Var.REV_LSB)),
            tpsRaw = ecu.readVar(Var.TPS),
            injectorMs = Scale.injectorMs(ecu.readWordStable(Var.INJ_MSB, Var.INJ_LSB)),
        )
        val code = rotation[slot]
        slot = (slot + 1) % rotation.size
        val v = ecu.readVar(code)
        d = when (code) {
            Var.ADVANCE -> d.copy(advanceDeg = Scale.advance(v))
            Var.WATER_TEMP -> d.copy(waterTempC = Scale.temp(v))
            Var.AIR_TEMP -> d.copy(airTempC = Scale.temp(v))
            Var.BATTERY -> d.copy(batteryV = Scale.battery(v))
            Var.BARO -> d.copy(baroMmHg = Scale.baro(v), baroRaw = v)
            Var.TPS_TRIM -> d.copy(tpsTrimRaw = v)
            else -> d.copy(fgstat = v)
        }
        last = d
        return d
    }
}

/**
 * Keeps score of what a recording managed while the phone's screen was off, so that one look at
 * the log says whether Android let it carry on. Times are System.nanoTime values.
 */
class ScreenOffTally {
    var off = false
        private set
    private var offSince = 0L
    private var offNanos = 0L
    private var rows = 0
    private var fixes = 0
    private var accelChanges = 0
    private var longestGap = 0L
    private var lastRow = 0L
    private var lastPos: Pair<Double?, Double?>? = null
    private var lastAccel: Double? = null

    fun screen(isOff: Boolean, now: Long) {
        if (isOff == off) return
        if (isOff) { offSince = now; lastRow = now } else offNanos += now - offSince
        off = isOff
    }

    fun row(now: Long, phone: PhoneData) {
        if (off) {
            rows++
            longestGap = maxOf(longestGap, now - lastRow)
            lastRow = now
            val pos = phone.lat to phone.lon
            if (phone.lat != null && pos != lastPos) fixes++
            if (phone.accelX != null && phone.accelX != lastAccel) accelChanges++
        }
        lastPos = phone.lat to phone.lon
        lastAccel = phone.accelX
    }

    /** Null when the screen was not off for long enough to say anything. */
    fun verdict(now: Long): String? {
        val nanos = offNanos + if (off) now - offSince else 0L
        val gap = if (off) maxOf(longestGap, now - lastRow) else longestGap
        val secs = nanos / 1e9
        if (secs < 5) return null
        val rate = rows / secs
        val stalled = gap > 3_000_000_000L || rate < 2
        val span = if (secs >= 90) "%d min %02d s".format((secs / 60).toInt(), (secs % 60).toInt()) else "%.0f s".format(secs)
        return (if (stalled) "Recording stalled while the screen was off" else "Recording carried on with the screen off") +
            ": $span, $rows rows (%.1f a second), longest gap %.1f s, ".format(rate, gap / 1e9) +
            (if (fixes == 0) "no new GPS positions" else "a new GPS position every %.1f s".format(secs / fixes)) +
            (if (accelChanges == 0) ", accelerometer silent" else ", accelerometer live") + "."
    }
}

/**
 * The ECU's barometer set against the phone's. The ECU trims fuel by its own reading and never
 * flags a sensor that is wrong but still in range, so this is the only check there is. Not every
 * phone has a barometer.
 */
object BaroCheck {
    const val MMHG_PER_HPA = 0.750062
    /** The ECU reads in steps of 3 mmHg and a phone is good to a couple, so this much apart is agreement. */
    const val AGREE_WITHIN_MMHG = 12.0

    fun agrees(ecuMmHg: Int, phoneMmHg: Double): Boolean = kotlin.math.abs(ecuMmHg - phoneMmHg) <= AGREE_WITHIN_MMHG

    /** A few words for under the barometer reading. */
    fun brief(ecuMmHg: Int, phoneMmHg: Double): String {
        val d = Math.round(ecuMmHg - phoneMmHg).toInt()
        val phone = Math.round(phoneMmHg).toInt()
        return when {
            d == 0 -> "phone $phone, the same"
            d < 0 -> "phone $phone, ECU ${-d} lower"
            else -> "phone $phone, ECU $d higher"
        }
    }

    /** The whole finding in a sentence or two, for the Faults tab. */
    fun verdict(ecuMmHg: Int, phoneMmHg: Double?, phoneHasBarometer: Boolean): String {
        if (!phoneHasBarometer) return "This phone has no barometer, so the ECU's barometer cannot be checked against it."
        if (phoneMmHg == null) return "Waiting for the phone's barometer."
        val phone = Math.round(phoneMmHg).toInt()
        val d = Math.round(ecuMmHg - phoneMmHg).toInt()
        if (agrees(ecuMmHg, phoneMmHg)) return "The ECU's barometer agrees with this phone's: $ecuMmHg against $phone mmHg."
        return "The ECU's barometer reads ${kotlin.math.abs(d)} mmHg ${if (d < 0) "below" else "above"} this phone's: " +
            "$ecuMmHg against $phone mmHg. The ECU trims fuel by this reading and does not flag a sensor that is wrong " +
            "but in range. Either its sensor has drifted or this app's scaling of it is off."
    }
}
