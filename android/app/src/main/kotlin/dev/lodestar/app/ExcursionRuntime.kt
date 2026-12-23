package dev.lodestar.app

import dev.lodestar.shared.ExcursionController
import dev.lodestar.shared.LodestarNetwork
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Process-scoped Excursion coordinator shared by [MainActivity] and [ExcursionService]
 * so locking the screen or backgrounding the UI keeps GPS and the HTTPS sync loop alive.
 */
object ExcursionRuntime {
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

    val stateHolder: StartExcursionStateHolder by lazy {
        StartExcursionStateHolder(
            client = network.client,
            scope = appScope,
            controller = excursionController,
        )
    }
}
