package m16.core


/** One GPS position from a log, with what the engine was doing there. */
data class TrackPoint(val timeS: Double, val lat: Double, val lon: Double, val rpm: Int, val tpsDeg: Double, val kmh: Double?)

object Track {
    /**
     * Pulls the positions out of a recorded CSV. The ECU is sampled far more often than the GPS
     * reports, so runs of rows carrying the same position collapse into their first row.
     */
    fun parse(lines: Sequence<String>): List<TrackPoint> {
        val it = lines.iterator()
        if (!it.hasNext()) return emptyList()
        val cols = it.next().split(",")
        fun col(name: String) = cols.indexOf(name)
        val cT = col("time_s"); val cLat = col("gps_lat"); val cLon = col("gps_lon")
        val cRpm = col("rpm"); val cDeg = col("tps_deg"); val cKmh = col("gps_kmh")
        if (cT < 0 || cLat < 0 || cLon < 0) return emptyList()
        val out = ArrayList<TrackPoint>()
        while (it.hasNext()) {
            val f = it.next().split(",")
            val lat = f.getOrNull(cLat)?.toDoubleOrNull() ?: continue
            val lon = f.getOrNull(cLon)?.toDoubleOrNull() ?: continue
            val last = out.lastOrNull()
            if (last != null && last.lat == lat && last.lon == lon) continue
            out += TrackPoint(
                timeS = f.getOrNull(cT)?.toDoubleOrNull() ?: continue,
                lat = lat, lon = lon,
                rpm = f.getOrNull(cRpm)?.toIntOrNull() ?: 0,
                tpsDeg = f.getOrNull(cDeg)?.toDoubleOrNull() ?: 0.0,
                kmh = f.getOrNull(cKmh)?.toDoubleOrNull(),
            )
        }
        return out
    }

    /** Splits the track wherever the GPS dropped out, so a gap is not drawn as a straight line. */
    fun segments(points: List<TrackPoint>, maxGapS: Double = 5.0): List<List<TrackPoint>> {
        val out = ArrayList<MutableList<TrackPoint>>()
        for (p in points) {
            val cur = out.lastOrNull()
            if (cur == null || p.timeS - cur.last().timeS > maxGapS) out += mutableListOf(p) else cur += p
        }
        return out.filter { it.size >= 2 }
    }
}
