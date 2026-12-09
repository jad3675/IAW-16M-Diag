package m16.core

import java.util.Locale

/** What the phone adds to each logged sample. Any of it can be missing. */
data class PhoneData(
    val speedKmh: Double? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val accuracyM: Double? = null,
    val accelX: Double? = null,
    val accelY: Double? = null,
    val accelZ: Double? = null,
)

/**
 * One CSV row per ECU sample. RPM, throttle and injector time are fresh in every row; advance is
 * refreshed every other sample and the slow values (temperatures, barometer, battery) every dozen.
 */
object CsvLog {
    const val HEADER = "time_s,rpm,tps_raw,tps_deg,inj_ms,advance_deg,water_c,air_c,baro_mmhg,battery_v," +
        "fgstat_hex,rpm_cell,tps_cell,gps_kmh,rpm_per_kmh,gps_lat,gps_lon,gps_acc_m,accel_x,accel_y,accel_z"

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

    fun row(timeS: Double, d: LiveData, p: PhoneData): String {
        // RPM per km/h is constant in any one gear, so it identifies the gear without a gear sensor.
        val ratio = p.speedKmh?.takeIf { it >= 10.0 && d.rpm > 0 }?.let { d.rpm / it }
        return listOf(
            f(timeS, 3), d.rpm.toString(), d.tpsRaw.toString(), f(MapGrid.throttleDeg(d.tpsRaw), 1),
            f(d.injectorMs, 3), f(d.advanceDeg, 1), d.waterTempC.toString(), d.airTempC.toString(),
            d.baroMmHg.toString(), f(d.batteryV, 2), d.fgstat.hex2(),
            MapGrid.rpmCell(d.rpm).toString(), MapGrid.tpsCell(d.tpsRaw).toString(),
            f(p.speedKmh, 1), f(ratio, 1), f(p.lat, 6), f(p.lon, 6), f(p.accuracyM, 1),
            f(p.accelX, 2), f(p.accelY, 2), f(p.accelZ, 2),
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
            Var.BARO -> d.copy(baroMmHg = Scale.baro(v))
            Var.TPS_TRIM -> d.copy(tpsTrimRaw = v)
            else -> d.copy(fgstat = v)
        }
        last = d
        return d
    }
}
