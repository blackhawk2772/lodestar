package dev.lodestar.wear

import android.content.Context
import dev.lodestar.shared.ExcursionController
import dev.lodestar.shared.LodestarNetwork
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Process-scoped runtime wiring for the standalone Wear OS app.
 * Uses only the persisted display name; zero coordinates or tokens are stored on disk.
 */
object WearExcursionRuntime {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network: LodestarNetwork by lazy {
        LodestarNetwork(BuildConfig.BACKEND_BASE_URL)
    }

    internal val excursionController: ExcursionController by lazy {
        ExcursionController(
            client = network.client,
            scope = appScope,
        )
    }

    @Volatile
    private var holder: WearExcursionStateHolder? = null

    fun stateHolder(context: Context): WearExcursionStateHolder {
        holder?.let { return it }
        synchronized(this) {
            holder?.let { return it }
            val created = WearExcursionStateHolder(
                client = network.client,
                scope = appScope,
                displayNameStore = WearDisplayNamePreferences(context.applicationContext),
                controller = excursionController,
            )
            holder = created
            return created
        }
    }
}
