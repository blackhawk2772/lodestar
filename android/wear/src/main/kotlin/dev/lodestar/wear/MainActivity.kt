package dev.lodestar.wear

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.lifecycleScope
import androidx.wear.ambient.AmbientLifecycleObserver
import dev.lodestar.androidcore.AndroidExcursionSensorAdapter
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Standalone Wear OS entry point. Wires location/notification permissions,
 * [WearExcursionService], and Wear OS [AmbientLifecycleObserver] cleanly outside composables.
 */
class MainActivity : ComponentActivity() {
    private lateinit var stateHolder: WearExcursionStateHolder

    private val ambientObserver = AmbientLifecycleObserver(
        this,
        object : AmbientLifecycleObserver.AmbientLifecycleCallback {
            override fun onEnterAmbient(ambientDetails: AmbientLifecycleObserver.AmbientDetails) {
                if (stateHolder.uiState.value.activeExcursion != null) {
                    stateHolder.onAmbientModeChanged(true)
                }
            }

            override fun onExitAmbient() {
                stateHolder.onAmbientModeChanged(false)
            }

            override fun onUpdateAmbient() {
                stateHolder.onClockTick()
            }
        },
    )

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        if (stateHolder.uiState.value.activeExcursion != null &&
            AndroidExcursionSensorAdapter.hasLocationPermission(this)
        ) {
            WearExcursionService.start(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        stateHolder = WearExcursionRuntime.stateHolder(this)
        lifecycle.addObserver(ambientObserver)
        observeActiveExcursionForService()

        setContent {
            val uiState by stateHolder.uiState.collectAsState()
            WearLodestarApp(
                uiState = uiState,
                onDisplayNameChange = stateHolder::onDisplayNameChange,
                onJoinCodeChange = stateHolder::onJoinCodeChange,
                onJoinClick = stateHolder::onJoinExcursion,
                onCreateClick = stateHolder::onCreateExcursion,
                onNavigateToScreen = stateHolder::onNavigateToScreen,
                onSelectTarget = stateHolder::onSelectTarget,
                onTogglePause = stateHolder::onTogglePause,
                onLeaveClick = stateHolder::onLeaveExcursion,
            )
        }
    }

    private fun observeActiveExcursionForService() {
        lifecycleScope.launch {
            stateHolder.uiState
                .map { it.activeExcursion != null }
                .distinctUntilChanged()
                .collect { active ->
                    if (active) {
                        if (AndroidExcursionSensorAdapter.hasLocationPermission(this@MainActivity)) {
                            WearExcursionService.start(this@MainActivity)
                        } else {
                            requestRuntimePermissions()
                        }
                    } else {
                        WearExcursionService.stop(this@MainActivity)
                    }
                }
        }
    }

    private fun requestRuntimePermissions() {
        val perms = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        permissionLauncher.launch(perms.toTypedArray())
    }
}
