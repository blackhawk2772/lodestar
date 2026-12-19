package dev.lodestar.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.lodestar.shared.LodestarNetwork

class MainActivity : ComponentActivity() {
    private var activeSensorController: ExcursionSensorController? = null

    private val locationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            activeSensorController?.onLocationPermissionResult()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val factory = StartExcursionViewModel.Factory(
            networkFactory = { LodestarNetwork(BuildConfig.BACKEND_BASE_URL) },
        )
        setContent {
            val viewModel: StartExcursionViewModel = viewModel(factory = factory)
            val uiState by viewModel.uiState.collectAsState()
            val isActive = uiState.activeExcursion != null

            val sensorController = remember(viewModel) {
                ExcursionSensorController(
                    context = this@MainActivity,
                    onHeadingDegrees = viewModel::onDeviceHeadingChanged,
                    onPosition = { pos, acc, heading, recordedAt ->
                        viewModel.onSelfPositionChanged(
                            position = pos,
                            accuracyMeters = acc,
                            headingDeg = heading,
                            recordedAt = recordedAt,
                        )
                    },
                )
            }

            DisposableEffect(isActive, sensorController) {
                if (isActive) {
                    activeSensorController = sensorController
                    sensorController.start {
                        locationPermissionLauncher.launch(
                            arrayOf(
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION,
                            ),
                        )
                    }
                }
                onDispose {
                    sensorController.stop()
                    if (activeSensorController === sensorController) {
                        activeSensorController = null
                    }
                }
            }

            MaterialTheme {
                Surface {
                    LodestarStartFlow(
                        uiState = uiState,
                        onSelectMode = viewModel::onSelectMode,
                        onDisplayNameChange = viewModel::onDisplayNameChange,
                        onJoinCodeChange = viewModel::onJoinCodeChange,
                        onSubmitClick = viewModel::onSubmit,
                        onLeaveClick = viewModel::onLeaveExcursion,
                        onSelectTarget = viewModel::onSelectTarget,
                        onCopyCode = ::copyJoinCode,
                        onShareCode = ::shareJoinCode,
                    )
                }
            }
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
