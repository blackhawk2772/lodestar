package dev.lodestar.androidcore

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.location.OnNmeaMessageListener
import android.location.altitude.AltitudeConverter
import android.os.Build
import android.os.SystemClock
import android.view.Display
import android.view.Surface
import androidx.core.content.ContextCompat
import dev.lodestar.shared.DeviceSensorEvent
import dev.lodestar.shared.GeoPoint
import dev.lodestar.shared.Geospatial
import dev.lodestar.shared.GpsRequestProfile
import dev.lodestar.shared.PositionAccuracyGate
import dev.lodestar.shared.MagnetometerAccuracy
import dev.lodestar.shared.NmeaGgaParser
import dev.lodestar.shared.OrientationHeadingMath
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Shared Android adapter isolating [SensorManager] rotation-vector heading, magnetometer
 * accuracy, [GeomagneticField] declination, MSL altitude resolution, and [LocationManager]
 * GPS streaming behind `:shared`'s [DeviceSensorEvent] seam for both `:app` and `:wear`.
 */
class AndroidExcursionSensorAdapter(
    private val context: Context,
    private val onSensorEvent: (DeviceSensorEvent) -> Unit,
) {
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val displayManager = context.getSystemService(DisplayManager::class.java)

    private val rotationMatrix = FloatArray(9)

    private var sensorsRegistered = false
    private var locationRegistered = false
    private var nmeaRegistered = false
    private var lastReportedAccuracy: MagnetometerAccuracy? = null
    private var activeProfile: GpsRequestProfile? = null
    private val positionAccuracyGate = PositionAccuracyGate()

    @Volatile
    private var cachedGeoidSeparationMeters: Double? = null

    private val altitudeConverterWarmupStarted = AtomicBoolean(false)
    private val api34AltitudeConverter: Any? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            AltitudeConverter()
        } else {
            null
        }

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val mappedAccuracy = mapSensorAccuracy(event.accuracy)
            if (mappedAccuracy != lastReportedAccuracy) {
                lastReportedAccuracy = mappedAccuracy
                onSensorEvent(DeviceSensorEvent.MagnetometerAccuracyChanged(mappedAccuracy))
            }

            SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
            val displayRotation = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation
                ?: Surface.ROTATION_0
            val azimuthDeg = OrientationHeadingMath.azimuthDegreesFromRotationMatrix(
                rotationMatrix = rotationMatrix,
                displayRotationQuarterTurns = displayRotation,
            ) ?: return

            onSensorEvent(
                DeviceSensorEvent.MagneticHeading(
                    magneticAzimuthDeg = azimuthDeg,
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

    private val nmeaListener = OnNmeaMessageListener { message, _ ->
        val geoidSep = NmeaGgaParser.parseGeoidSeparationMeters(message)
        if (geoidSep != null) {
            cachedGeoidSeparationMeters = geoidSep
        }
    }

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

        if (!hasLocationPermission(context)) return

        if (locationRegistered) {
            if (profile != null) updateLocationProfile(profile)
            return
        }

        if (profile != null) activeProfile = profile
        startLocationUpdates(emitLastKnown = true)
    }

    fun updateLocationProfile(profile: GpsRequestProfile) {
        if (activeProfile == profile) return
        activeProfile = profile
        if (locationRegistered && hasLocationPermission(context)) {
            runCatching { locationManager.removeUpdates(locationListener) }
            locationRegistered = false
            startLocationUpdates(emitLastKnown = false)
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
        if (nmeaRegistered) {
            runCatching { locationManager.removeNmeaListener(nmeaListener) }
            nmeaRegistered = false
        }
        cachedGeoidSeparationMeters = null
        altitudeConverterWarmupStarted.set(false)
        positionAccuracyGate.reset()
    }

    @Suppress("MissingPermission")
    private fun startLocationUpdates(emitLastKnown: Boolean) {
        if (locationRegistered) return
        if (emitLastKnown) {
            val candidateProviders = buildList {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    add(LocationManager.FUSED_PROVIDER)
                }
                add(LocationManager.GPS_PROVIDER)
                add(LocationManager.NETWORK_PROVIDER)
            }
            val lastKnown = candidateProviders.firstNotNullOfOrNull { provider ->
                runCatching { locationManager.getLastKnownLocation(provider) }
                    .getOrNull()
                    ?.takeIf(::isFreshAcceptableLastKnown)
            }
            if (lastKnown != null) {
                emitLocation(lastKnown)
            }
        }

        val minIntervalMs = activeProfile?.minIntervalMs ?: 4_000L
        // Keep OS-level minDistance at 0f so stationary Positions still arrive for the
        // 30s heartbeat and moving->stationary cadence transitions; AdaptiveGpsCadence
        // enforces the >=3m displacement filter in software.
        val registeredFused = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            runCatching { locationManager.allProviders.contains(LocationManager.FUSED_PROVIDER) }
                .getOrDefault(false)
        ) {
            runCatching {
                val request = LocationRequest.Builder(minIntervalMs)
                    .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
                    .setMinUpdateDistanceMeters(0f)
                    .build()
                locationManager.requestLocationUpdates(
                    LocationManager.FUSED_PROVIDER,
                    request,
                    ContextCompat.getMainExecutor(context),
                    locationListener,
                )
                true
            }.getOrDefault(false)
        } else {
            false
        }

        if (!registeredFused) {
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
        }
        locationRegistered = true

        registerNmeaListenerIfPermitted()
    }

    @Suppress("MissingPermission")
    private fun registerNmeaListenerIfPermitted() {
        if (nmeaRegistered) return
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val registered = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                locationManager.addNmeaListener(
                    ContextCompat.getMainExecutor(context),
                    nmeaListener,
                )
            } else {
                @Suppress("DEPRECATION")
                locationManager.addNmeaListener(nmeaListener)
            }
        }.getOrDefault(false)
        if (registered) {
            nmeaRegistered = true
        }
    }

    private fun isFreshAcceptableLastKnown(loc: Location): Boolean {
        if (loc.hasAccuracy() &&
            (!loc.accuracy.isFinite() || loc.accuracy < 0f || loc.accuracy > PositionAccuracyGate.MAX_COLD_START_ACCURACY_METERS)
        ) {
            return false
        }
        if (loc.elapsedRealtimeNanos <= 0L) return false
        val ageMs = (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos) / 1_000_000L
        return ageMs in 0L..MAX_LAST_KNOWN_AGE_MS
    }

    private fun resolveMslAltitudeMeters(loc: Location): Double? {
        if (!loc.hasAltitude() || !loc.altitude.isFinite()) return null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val converter = api34AltitudeConverter as? AltitudeConverter
            if (!loc.hasMslAltitude() && converter != null) {
                val converted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    runCatching {
                        converter.tryAddMslAltitudeToLocation(loc)
                    }.getOrDefault(false)
                } else {
                    false
                }
                if (!converted && altitudeConverterWarmupStarted.compareAndSet(false, true)) {
                    val sampleCopy = Location(loc)
                    val appContext = context.applicationContext
                    Thread {
                        runCatching {
                            converter.addMslAltitudeToLocation(appContext, sampleCopy)
                            if (sampleCopy.hasMslAltitude()) {
                                val offset = sampleCopy.altitude - sampleCopy.mslAltitudeMeters
                                if (offset.isFinite()) {
                                    cachedGeoidSeparationMeters = offset
                                }
                            }
                        }.onFailure { altitudeConverterWarmupStarted.set(false) }
                    }.start()
                }
            }
            if (loc.hasMslAltitude()) {
                val msl = loc.mslAltitudeMeters
                if (msl.isFinite()) return msl
            }
        }

        val geoidSep = cachedGeoidSeparationMeters ?: return null
        val msl = loc.altitude - geoidSep
        return if (msl.isFinite()) msl else null
    }

    private fun emitLocation(loc: Location) {
        if (!loc.latitude.isFinite() || !loc.longitude.isFinite()) return
        if (loc.latitude !in -90.0..90.0 || loc.longitude !in -180.0..180.0) return

        val accuracyMeters = if (loc.hasAccuracy()) loc.accuracy.toDouble() else null
        val monotonicMs = if (loc.elapsedRealtimeNanos > 0L) {
            loc.elapsedRealtimeNanos / 1_000_000L
        } else {
            SystemClock.elapsedRealtime()
        }
        if (!positionAccuracyGate.shouldAccept(accuracyMeters, monotonicMs)) return

        val mslAltMeters = resolveMslAltitudeMeters(loc)
        val fieldTimeMs = if (loc.time > 0L) loc.time else System.currentTimeMillis()
        val declination = GeomagneticField(
            loc.latitude.toFloat(),
            loc.longitude.toFloat(),
            (mslAltMeters ?: 0.0).toFloat(),
            fieldTimeMs,
        ).declination.toDouble()

        val normalizedCourseDeg = if (loc.hasBearing() && loc.bearing.isFinite()) {
            Geospatial.normalizeDegrees360(loc.bearing.toDouble())
        } else {
            null
        }

        onSensorEvent(
            DeviceSensorEvent.PositionFix(
                position = GeoPoint(
                    latDeg = loc.latitude,
                    lngDeg = loc.longitude,
                    altMeters = mslAltMeters,
                ),
                accuracyMeters = accuracyMeters,
                courseDeg = normalizedCourseDeg,
                speedMps = if (loc.hasSpeed() && loc.speed.isFinite()) {
                    loc.speed.toDouble().coerceAtLeast(0.0)
                } else {
                    null
                },
                declinationDeg = declination,
                recordedAtIso = Instant.ofEpochMilli(fieldTimeMs).toString(),
                elapsedRealtimeMs = monotonicMs,
            ),
        )
    }

    companion object {
        private const val MAX_LAST_KNOWN_AGE_MS = 60_000L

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
