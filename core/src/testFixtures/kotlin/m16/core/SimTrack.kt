package m16.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * A made-up closed loop for the tests, so the map view has something to draw without a real ride.
 * Roughly 2.4 km round, centred on the Mugello circuit. It is not the circuit's real layout.
 */
class SimTrack {
    private var u = 0.0                     // position round the loop, 0..1
    private val lat0 = 43.9975
    private val lon0 = 11.3719
    private val lengthM = 2400.0

    /** Moves along the loop at the speed the simulated engine implies and returns the new position. */
    fun advance(rpm: Int, dtSeconds: Double): PhoneData {
        val kmh = rpm / 50.0
        u = (u + kmh / 3.6 * dtSeconds.coerceIn(0.0, 1.0) / lengthM) % 1.0
        val a = 2 * PI * u
        val r = 1.0 + 0.28 * sin(3 * a) + 0.12 * cos(5 * a)
        val northM = 300.0 * r * sin(a)
        val eastM = 420.0 * r * cos(a)
        return PhoneData(
            speedKmh = kmh,
            lat = lat0 + northM / 111_320.0,
            lon = lon0 + eastM / (111_320.0 * cos(lat0 * PI / 180)),
            accuracyM = 3.0,
        )
    }
}
