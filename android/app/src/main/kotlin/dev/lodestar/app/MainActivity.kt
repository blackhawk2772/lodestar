package dev.lodestar.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (ExcursionSensorController.hasLocationPermission(this) &&
                ExcursionRuntime.stateHolder.uiState.value.activeExcursion != null
            ) {
                ExcursionService.start(this)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val stateHolder = ExcursionRuntime.stateHolder
        setContent {
            val uiState by stateHolder.uiState.collectAsState()
            val isActive = uiState.activeExcursion != null

            LaunchedEffect(isActive) {
                if (isActive) {
                    val hasLoc = ExcursionSensorController.hasLocationPermission(this@MainActivity)
                    if (hasLoc) {
                        ExcursionService.start(this@MainActivity)
                    }
                    val missingPerms = missingExcursionPermissions()
                    if (missingPerms.isNotEmpty()) {
                        permissionLauncher.launch(missingPerms.toTypedArray())
                    }
                } else {
                    ExcursionService.stop(this@MainActivity)
                }
            }

            MaterialTheme {
                Surface {
                    LodestarStartFlow(
                        uiState = uiState,
                        actions = ExcursionActions(
                            onSelectMode = stateHolder::onSelectMode,
                            onDisplayNameChange = stateHolder::onDisplayNameChange,
                            onJoinCodeChange = stateHolder::onJoinCodeChange,
                            onSubmitClick = stateHolder::onSubmit,
                            onTogglePause = stateHolder::onTogglePause,
                            onRotateCode = stateHolder::onRotateJoinCode,
                            onExtendExcursion = stateHolder::onExtendExcursion,
                            onEndExcursion = stateHolder::onEndExcursion,
                            onLeaveClick = stateHolder::onLeaveExcursion,
                            onSelectTarget = stateHolder::onSelectTarget,
                            onCopyCode = ::copyJoinCode,
                            onShareCode = ::shareJoinCode,
                        ),
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        ExcursionRuntime.stateHolder.onDevicePowerOrAppState(isBackgrounded = false)
    }

    override fun onStop() {
        ExcursionRuntime.stateHolder.onDevicePowerOrAppState(isBackgrounded = true)
        super.onStop()
    }

    private fun missingExcursionPermissions(): List<String> = buildList {
        if (!ExcursionSensorController.hasLocationPermission(this@MainActivity)) {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this@MainActivity,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun copyJoinCode(formattedCode: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Lodestar Join Code", formattedCode))
    }

    private fun shareJoinCode(formattedCode: String) {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(
                Intent.EXTRA_TEXT,
                "Join my Lodestar Excursion with code: $formattedCode",
            )
        }
        startActivity(Intent.createChooser(shareIntent, "Share Join Code"))
    }
}
