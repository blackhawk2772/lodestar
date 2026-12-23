package dev.lodestar.wear

import android.content.Context
import dev.lodestar.androidcore.BaseExcursionForegroundService
import dev.lodestar.androidcore.NotificationIdentity
import dev.lodestar.shared.ExcursionController

/**
 * Wear OS Location Foreground Service backed by `:android-core`'s
 * [BaseExcursionForegroundService] (zero Activity Recording).
 */
class WearExcursionService : BaseExcursionForegroundService() {
    override fun resolveExcursionController(): ExcursionController = WearExcursionRuntime.excursionController

    override fun notificationIdentity(): NotificationIdentity = NotificationIdentity(
        channelId = CHANNEL_ID,
        notificationId = NOTIFICATION_ID,
        mainActivityClass = MainActivity::class.java,
    )

    companion object {
        const val CHANNEL_ID: String = "lodestar_wear_excursion"
        const val NOTIFICATION_ID: Int = 2001

        fun start(context: Context) = BaseExcursionForegroundService.start(context, WearExcursionService::class.java)

        fun stop(context: Context) = BaseExcursionForegroundService.stop(context, WearExcursionService::class.java)
    }
}
