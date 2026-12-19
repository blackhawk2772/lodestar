package dev.lodestar.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import androidx.core.content.ContextCompat
import dev.lodestar.shared.GeoPoint
import java.time.Instant

/**
 * Isolates Android [SensorManager] rotation-vector heading and [LocationManager] GPS streaming
 * outside Jetpack Compose UI code.
 */
class ExcursionSensorController(
    private val context: Context,
    private val onHeadingDegrees: (Double) -> Unit,
    private val onPosition: (
        position: GeoPoint,
        accuracyMeters: Double?,
        headingDeg: Double?,
        recordedAtIso: String,
    ) -> Unit,
) {
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    private val rotationMatrix = FloatArray(9)
    private val orientation = FloatArray(3)

    private var sensorsRegistered = false
    private var locationRegistered = false

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
            SensorManager.getOrientation(rotationMatrix, orientation)
            onHeadingDegrees(Math.toDegrees(orientation[0].toDouble()))
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val locationListener = LocationListener { loc -> emitLocation(loc) }

    fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED

    fun start(requestPermissionIfMissing: () -> Unit) {
        if (!sensorsRegistered) {
            val rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            if (rotationSensor != null) {
                sensorManager.registerListener(
                    sensorListener,
                    rotationSensor,
                    SensorManager.SENSOR_DELAY_UI,
                )
                sensorsRegistered = true
            }
        }

        if (!hasLocationPermission()) {
            requestPermissionIfMissing()
            return
        }

        startLocationUpdates()
    }

    fun onLocationPermissionResult() {
        if (sensorsRegistered && hasLocationPermission() && !locationRegistered) {
            startLocationUpdates()
        }
    }

    fun stop() {
        if (sensorsRegistered) {
            sensorManager.unregisterListener(sensorListener)
            sensorsRegistered = false
        }
        if (locationRegistered) {
            runCatching { locationManager.removeUpdates(locationListener) }
            locationRegistered = false
        }
    }

    @Suppress("MissingPermission")
    private fun startLocationUpdates() {
        if (locationRegistered) return
        val lastKnown = runCatching {
            locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        }.getOrNull()
        if (lastKnown != null) {
            emitLocation(lastKnown)
        }

        val registeredGps = runCatching {
            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                3_000L,
                3f,
                locationListener,
            )
            true
        }.getOrDefault(false)

        if (!registeredGps) {
            runCatching {
                locationManager.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER,
                    5_000L,
                    5f,
                    locationListener,
                )
            }
        }
        locationRegistered = true
    }

    private fun emitLocation(loc: Location) {
        onPosition(
            GeoPoint(
                latDeg = loc.latitude,
                lngDeg = loc.longitude,
                altMeters = if (loc.hasAltitude()) loc.altitude else null,
            ),
            if (loc.hasAccuracy()) loc.accuracy.toDouble() else null,
            if (loc.hasBearing()) loc.bearing.toDouble() else null,
            Instant.ofEpochMilli(loc.time).toString(),
        )
    }
}
