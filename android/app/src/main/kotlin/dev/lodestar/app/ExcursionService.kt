package dev.lodestar.app

import android.content.Context
import dev.lodestar.androidcore.BaseExcursionForegroundService
import dev.lodestar.androidcore.NotificationIdentity
import dev.lodestar.shared.ExcursionController

/**
 * Android phone Location Foreground Service backed by `:android-core`'s
 * [BaseExcursionForegroundService].
 */
class ExcursionService : BaseExcursionForegroundService() {
    override fun resolveExcursionController(): ExcursionController = ExcursionRuntime.excursionController

    override fun notificationIdentity(): NotificationIdentity = NotificationIdentity(
        channelId = CHANNEL_ID,
        notificationId = NOTIFICATION_ID,
        mainActivityClass = MainActivity::class.java,
    )

    companion object {
        const val CHANNEL_ID: String = "lodestar_excursion"
        const val NOTIFICATION_ID: Int = 1001

        fun start(context: Context) = BaseExcursionForegroundService.start(context, ExcursionService::class.java)

        fun stop(context: Context) = BaseExcursionForegroundService.stop(context, ExcursionService::class.java)
    }
}
