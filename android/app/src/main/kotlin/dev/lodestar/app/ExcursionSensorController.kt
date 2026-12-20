package dev.lodestar.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import dev.lodestar.shared.DeviceSensorEvent
import dev.lodestar.shared.GeoPoint
import dev.lodestar.shared.GpsRequestProfile
import dev.lodestar.shared.MagnetometerAccuracy
import java.time.Instant

/**
 * Isolates Android [SensorManager] rotation-vector heading, magnetometer accuracy,
 * [GeomagneticField] declination, and [LocationManager] GPS streaming behind a single
 * [DeviceSensorEvent] seam outside Jetpack Compose UI.
 */
class ExcursionSensorController(
    private val context: Context,
    private val onSensorEvent: (DeviceSensorEvent) -> Unit,
) {
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    private val rotationMatrix = FloatArray(9)
    private val orientation = FloatArray(3)

    private var sensorsRegistered = false
    private var locationRegistered = false
    private var lastReportedAccuracy: MagnetometerAccuracy? = null
    private var activeProfile: GpsRequestProfile? = null

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val mappedAccuracy = mapSensorAccuracy(event.accuracy)
            if (mappedAccuracy != lastReportedAccuracy) {
                lastReportedAccuracy = mappedAccuracy
                onSensorEvent(DeviceSensorEvent.MagnetometerAccuracyChanged(mappedAccuracy))
            }

            SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
            SensorManager.getOrientation(rotationMatrix, orientation)
            onSensorEvent(
                DeviceSensorEvent.MagneticHeading(
                    magneticAzimuthDeg = Math.toDegrees(orientation[0].toDouble()),
                    elapsedRealtimeMs = SystemClock.elapsedRealtime(),
                ),
            )
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
            val mapped = mapSensorAccuracy(accuracy)
            if (mapped != lastReportedAccuracy) {
                lastReportedAccuracy = mapped
                onSensorEvent(DeviceSensorEvent.MagnetometerAccuracyChanged(mapped))
            }
        }
    }

    private val locationListener = LocationListener { loc -> emitLocation(loc) }

    fun start(profile: GpsRequestProfile? = null) {
        if (!sensorsRegistered) {
            lastReportedAccuracy = null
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

        if (!hasLocationPermission(context)) {
            return
        }

        if (locationRegistered) {
            if (profile != null) {
                updateLocationProfile(profile)
            }
            return
        }

        if (profile != null) {
            activeProfile = profile
        }
        startLocationUpdates()
    }

    fun updateLocationProfile(profile: GpsRequestProfile) {
        if (activeProfile == profile) return
        activeProfile = profile
        if (locationRegistered && hasLocationPermission(context)) {
            runCatching { locationManager.removeUpdates(locationListener) }
            locationRegistered = false
            startLocationUpdates()
        }
    }

    fun stop() {
        if (sensorsRegistered) {
            sensorManager.unregisterListener(sensorListener)
            sensorsRegistered = false
            lastReportedAccuracy = null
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

        val minIntervalMs = activeProfile?.minIntervalMs ?: 4_000L
        // Keep OS-level minDistance at 0f so stationary fixes still arrive for the
        // 30s heartbeat and moving->stationary cadence transitions; AdaptiveGpsCadence
        // enforces the >=3m displacement filter in software.
        val registeredGps = runCatching {
            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                minIntervalMs,
                0f,
                locationListener,
            )
            true
        }.getOrDefault(false)

        if (!registeredGps) {
            runCatching {
                locationManager.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER,
                    minIntervalMs.coerceAtLeast(5_000L),
                    0f,
                    locationListener,
                )
            }
        }
        locationRegistered = true
    }

    private fun emitLocation(loc: Location) {
        val fieldTimeMs = if (loc.time > 0L) loc.time else System.currentTimeMillis()
        val declination = GeomagneticField(
            loc.latitude.toFloat(),
            loc.longitude.toFloat(),
            loc.altitude.toFloat(),
            fieldTimeMs,
        ).declination.toDouble()

        val monotonicMs = if (loc.elapsedRealtimeNanos > 0L) {
            loc.elapsedRealtimeNanos / 1_000_000L
        } else {
            SystemClock.elapsedRealtime()
        }

        onSensorEvent(
            DeviceSensorEvent.PositionFix(
                position = GeoPoint(
                    latDeg = loc.latitude,
                    lngDeg = loc.longitude,
                    altMeters = if (loc.hasAltitude()) loc.altitude else null,
                ),
                accuracyMeters = if (loc.hasAccuracy()) loc.accuracy.toDouble() else null,
                courseDeg = if (loc.hasBearing()) loc.bearing.toDouble() else null,
                speedMps = if (loc.hasSpeed()) loc.speed.toDouble() else null,
                declinationDeg = declination,
                recordedAtIso = Instant.ofEpochMilli(fieldTimeMs).toString(),
                elapsedRealtimeMs = monotonicMs,
            ),
        )
    }

    companion object {
        fun hasLocationPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                ) == PackageManager.PERMISSION_GRANTED

        fun mapSensorAccuracy(androidAccuracy: Int): MagnetometerAccuracy = when (androidAccuracy) {
            SensorManager.SENSOR_STATUS_UNRELIABLE -> MagnetometerAccuracy.UNRELIABLE
            SensorManager.SENSOR_STATUS_ACCURACY_LOW -> MagnetometerAccuracy.LOW
            SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM -> MagnetometerAccuracy.MEDIUM
            SensorManager.SENSOR_STATUS_ACCURACY_HIGH -> MagnetometerAccuracy.HIGH
            else -> MagnetometerAccuracy.UNRELIABLE
        }
    }
}
