package app.iaw16m.diag

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import m16.core.PhoneData

/** GPS speed and position plus the phone's accelerometer, for the columns the ECU cannot supply. */
class PhoneSensors(private val ctx: Context) : SensorEventListener, LocationListener {
    private val sensors = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val locations = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    private val lock = Any()
    private var sx = 0.0
    private var sy = 0.0
    private var sz = 0.0
    private var n = 0
    @Volatile private var fix: Location? = null
    @Volatile private var gpsListening = false
    @Volatile private var running = false

    fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun start() {
        if (running) return
        running = true
        // Linear acceleration has gravity already removed. Not every phone has it.
        val accel = sensors.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        if (accel != null) sensors.registerListener(this, accel, SensorManager.SENSOR_DELAY_GAME)
        if (hasLocationPermission()) runCatching {
            if (locations.allProviders.contains(LocationManager.GPS_PROVIDER)) {
                locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 250L, 0f, this, Looper.getMainLooper())
                gpsListening = true
            }
        }
    }

    fun stop() {
        if (!running) return
        running = false
        sensors.unregisterListener(this)
        runCatching { locations.removeUpdates(this) }
        gpsListening = false
        fix = null
        synchronized(lock) { sx = 0.0; sy = 0.0; sz = 0.0; n = 0 }
    }

    private fun freshFix(): Location? {
        val f = fix ?: return null
        val ageMs = (SystemClock.elapsedRealtimeNanos() - f.elapsedRealtimeNanos) / 1_000_000
        return if (ageMs <= 3_000) f else null
    }

    /** Latest GPS fix (if younger than three seconds) and the mean acceleration since the previous call. */
    fun take(): PhoneData {
        val f = freshFix()
        var ax: Double? = null
        var ay: Double? = null
        var az: Double? = null
        synchronized(lock) {
            if (n > 0) {
                ax = sx / n; ay = sy / n; az = sz / n
                sx = 0.0; sy = 0.0; sz = 0.0; n = 0
            }
        }
        return PhoneData(
            speedKmh = f?.takeIf { it.hasSpeed() }?.let { it.speed * 3.6 },
            lat = f?.latitude, lon = f?.longitude,
            accuracyM = f?.takeIf { it.hasAccuracy() }?.accuracy?.toDouble(),
            accelX = ax, accelY = ay, accelZ = az,
        )
    }

    fun gpsStatus(): String {
        if (!hasLocationPermission()) return "GPS: no location permission, so no speed in the log"
        if (!gpsListening) return "GPS: not available"
        if (!runCatching { locations.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false))
            return "GPS: location is switched off on the phone"
        val f = freshFix() ?: return "GPS: waiting for a fix"
        val speed = if (f.hasSpeed()) "%.0f km/h".format(f.speed * 3.6) else "no speed yet"
        return "GPS: $speed" + if (f.hasAccuracy()) ", position within %.0f m".format(f.accuracy) else ""
    }

    override fun onSensorChanged(e: SensorEvent) {
        synchronized(lock) { sx += e.values[0]; sy += e.values[1]; sz += e.values[2]; n++ }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    override fun onLocationChanged(location: Location) { fix = location }
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}
    @Deprecated("Needed on Android 9 and earlier") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
}
