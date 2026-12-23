package dev.lodestar.androidcore

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.lodestar.shared.ConnectionPhase
import dev.lodestar.shared.ExcursionController
import dev.lodestar.shared.ExcursionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Minimal per-platform notification identity passed once from `:app` or `:wear`
 * to [BaseExcursionForegroundService].
 */
data class NotificationIdentity(
    val channelId: String,
    val notificationId: Int,
    val mainActivityClass: Class<*>,
)

/**
 * Shared Location Foreground Service (`foregroundServiceType="location"`) owning GPS,
 * adaptive cadence, dead-zone network recovery, battery monitoring, staleness ticking,
 * and persistent notification actions for both Android phone (`:app`) and Wear OS (`:wear`).
 */
abstract class BaseExcursionForegroundService : Service() {
    private data class NotificationState(
        val active: Boolean,
        val formattedJoinCode: String,
        val isPaused: Boolean,
        val connectionPhase: ConnectionPhase,
        val participantCount: Int,
    )

    protected abstract fun resolveExcursionController(): ExcursionController
    protected abstract fun notificationIdentity(): NotificationIdentity

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var controller: ExcursionController
    private lateinit var identity: NotificationIdentity
    private lateinit var sensorAdapter: AndroidExcursionSensorAdapter
    private var notificationJob: Job? = null
    private var cadenceJob: Job? = null
    private var tickerJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var batteryReceiverRegistered = false

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
            val powerSave = powerManager?.isPowerSaveMode == true
            val lowBattery = when (intent?.action) {
                Intent.ACTION_BATTERY_LOW -> true
                Intent.ACTION_BATTERY_OKAY -> powerSave
                PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> powerSave
                else -> powerSave
            }
            controller.onDevicePowerOrAppState(isLowBattery = lowBattery)
        }
    }

    override fun onCreate() {
        super.onCreate()
        controller = resolveExcursionController()
        identity = notificationIdentity()
        createNotificationChannel()
        sensorAdapter = AndroidExcursionSensorAdapter(
            context = this,
            onSensorEvent = controller::onSensorEvent,
        )
        registerNetworkCallback()
        registerBatteryReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE_PAUSE -> {
                if (controller.state.value.activeExcursion == null) {
                    stopSelfCleanly()
                    return START_NOT_STICKY
                }
                controller.togglePause()
                return START_STICKY
            }
            ACTION_LEAVE -> {
                controller.leaveExcursion()
                stopSelfCleanly()
                return START_NOT_STICKY
            }
        }

        val current = controller.state.value
        if (current.activeExcursion == null || !AndroidExcursionSensorAdapter.hasLocationPermission(this)) {
            stopSelfCleanly()
            return START_NOT_STICKY
        }

        val notification = buildNotification(current.toNotificationState())
        val startedForeground = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    identity.notificationId,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
                )
            } else {
                startForeground(identity.notificationId, notification)
            }
            true
        }.getOrDefault(false)

        if (!startedForeground) {
            stopSelfCleanly()
            return START_NOT_STICKY
        }

        if (!current.isPaused) {
            sensorAdapter.start(profile = current.gpsRequestProfile)
        }
        startStateObservers()
        startStalenessTicker()

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        notificationJob?.cancel()
        cadenceJob?.cancel()
        tickerJob?.cancel()
        sensorAdapter.stop()
        unregisterNetworkCallback()
        unregisterBatteryReceiver()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startStateObservers() {
        if (notificationJob == null) {
            notificationJob = serviceScope.launch {
                controller.state
                    .map { it.toNotificationState() }
                    .distinctUntilChanged()
                    .collect { notifState ->
                        if (!notifState.active) {
                            stopSelfCleanly()
                            return@collect
                        }
                        updateNotification(notifState)
                    }
            }
        }
        if (cadenceJob == null) {
            cadenceJob = serviceScope.launch {
                controller.state
                    .map { it.isPaused to it.gpsRequestProfile }
                    .distinctUntilChanged()
                    .collect { (paused, profile) ->
                        if (paused) {
                            sensorAdapter.stop()
                        } else {
                            sensorAdapter.start(profile = profile)
                        }
                    }
            }
        }
    }

    private fun startStalenessTicker() {
        if (tickerJob != null) return
        tickerJob = serviceScope.launch {
            while (isActive) {
                delay(STALENESS_TICK_MS)
                controller.onClockTick()
            }
        }
    }

    private fun registerNetworkCallback() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                controller.onNetworkAvailable()
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching {
            cm.registerNetworkCallback(request, callback)
            networkCallback = callback
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    private fun registerBatteryReceiver() {
        if (batteryReceiverRegistered) return
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        controller.onDevicePowerOrAppState(
            isLowBattery = powerManager?.isPowerSaveMode == true,
        )
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_LOW)
            addAction(Intent.ACTION_BATTERY_OKAY)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        ContextCompat.registerReceiver(
            this,
            batteryReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        batteryReceiverRegistered = true
    }

    private fun unregisterBatteryReceiver() {
        if (!batteryReceiverRegistered) return
        batteryReceiverRegistered = false
        runCatching { unregisterReceiver(batteryReceiver) }
    }

    private fun stopSelfCleanly() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            identity.channelId,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notification_channel_description)
        }
        manager.createNotificationChannel(channel)
    }

    private fun updateNotification(state: NotificationState) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(identity.notificationId, buildNotification(state))
    }

    private fun buildNotification(state: NotificationState): Notification {
        val statusText = when {
            state.isPaused -> getString(R.string.notification_status_paused, state.formattedJoinCode)
            state.connectionPhase == ConnectionPhase.RECONNECTING ->
                getString(R.string.notification_status_reconnecting, state.formattedJoinCode)
            else -> resources.getQuantityString(
                R.plurals.notification_status_active,
                state.participantCount,
                state.formattedJoinCode,
                state.participantCount,
            )
        }

        val openIntent = Intent(this, identity.mainActivityClass).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            REQ_OPEN,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val pauseIntent = Intent(this, javaClass).apply {
            action = ACTION_TOGGLE_PAUSE
        }
        val pausePending = PendingIntent.getService(
            this,
            REQ_PAUSE,
            pauseIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val leaveIntent = Intent(this, javaClass).apply {
            action = ACTION_LEAVE
        }
        val leavePending = PendingIntent.getService(
            this,
            REQ_LEAVE,
            leaveIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val pauseLabel = getString(
            if (state.isPaused) R.string.notification_action_resume else R.string.notification_action_pause,
        )

        return NotificationCompat.Builder(this, identity.channelId)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(0, getString(R.string.notification_action_open), openPending)
            .addAction(0, pauseLabel, pausePending)
            .addAction(0, getString(R.string.notification_action_leave), leavePending)
            .build()
    }

    private fun ExcursionState.toNotificationState(): NotificationState = NotificationState(
        active = activeExcursion != null,
        formattedJoinCode = activeExcursion?.formattedJoinCode.orEmpty(),
        isPaused = isPaused,
        connectionPhase = connectionPhase,
        participantCount = participants.size,
    )

    companion object {
        const val ACTION_START: String = "dev.lodestar.androidcore.action.START_EXCURSION"
        const val ACTION_TOGGLE_PAUSE: String = "dev.lodestar.androidcore.action.TOGGLE_PAUSE"
        const val ACTION_LEAVE: String = "dev.lodestar.androidcore.action.LEAVE_EXCURSION"

        private const val REQ_OPEN = 101
        private const val REQ_PAUSE = 102
        private const val REQ_LEAVE = 103
        private const val STALENESS_TICK_MS = 15_000L

        fun start(context: Context, serviceClass: Class<out BaseExcursionForegroundService>) {
            val intent = Intent(context, serviceClass).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context, serviceClass: Class<out BaseExcursionForegroundService>) {
            context.stopService(Intent(context, serviceClass))
        }
    }
}
