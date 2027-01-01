package dev.lodestar.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import dev.lodestar.androidcore.AndroidExcursionSensorAdapter
import dev.lodestar.app.ui.theme.LodestarTheme
import dev.lodestar.app.ui.theme.SharedPreferencesKeyValueStore
import dev.lodestar.app.ui.theme.ThemePreferenceController
import dev.lodestar.app.ui.theme.shouldUseDarkTheme
import dev.lodestar.shared.InviteLink

class MainActivity : ComponentActivity() {
    private val themePreferences by lazy {
        ThemePreferenceController(SharedPreferencesKeyValueStore(applicationContext))
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (AndroidExcursionSensorAdapter.hasLocationPermission(this) &&
                ExcursionRuntime.stateHolder.uiState.value.activeExcursion != null
            ) {
                ExcursionService.start(this)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val stateHolder = ExcursionRuntime.stateHolder
        handleJoinIntent(intent)
        setContent {
            val uiState by stateHolder.uiState.collectAsState()
            val isActive = uiState.activeExcursion != null
            val themeMode by themePreferences.themeMode.collectAsState()
            val darkTheme = shouldUseDarkTheme(themeMode)

            LaunchedEffect(darkTheme) {
                val style = if (darkTheme) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }

            LaunchedEffect(isActive) {
                if (isActive) {
                    val hasLoc = AndroidExcursionSensorAdapter.hasLocationPermission(this@MainActivity)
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

            LodestarTheme(darkTheme = darkTheme) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    LodestarStartFlow(
                        uiState = uiState,
                        themeMode = themeMode,
                        actions = ExcursionActions(
                            onSelectMode = stateHolder::onSelectMode,
                            onDisplayNameChange = stateHolder::onDisplayNameChange,
                            onJoinCodeChange = stateHolder::onJoinCodeChange,
                            onSubmitClick = stateHolder::onSubmit,
                            onTogglePause = stateHolder::onTogglePause,
                            onRotateCode = stateHolder::onRotateJoinCode,
                            onExtendExcursion = stateHolder::onExtendExcursion,
                            onRequestEndExcursion = stateHolder::onRequestEndExcursion,
                            onDismissEndExcursionConfirmation = stateHolder::onDismissEndExcursionConfirmation,
                            onConfirmEndExcursion = stateHolder::onConfirmEndExcursion,
                            onLeaveClick = stateHolder::onLeaveExcursion,
                            onSelectTarget = stateHolder::onSelectTarget,
                            onCopyCode = { code ->
                                copyJoinCode(code)
                                stateHolder.onJoinCodeCopied()
                            },
                            onShareCode = ::shareJoinCode,
                            onCycleThemeMode = { themePreferences.cycle() },
                            onConsumeFeedback = stateHolder::onConsumeFeedback,
                        ),
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleJoinIntent(intent)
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
        if (!AndroidExcursionSensorAdapter.hasLocationPermission(this@MainActivity)) {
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

    private fun handleJoinIntent(intent: Intent?) {
        val code = InviteLink.extractJoinCodeFromUrl(intent?.dataString) ?: return
        val stateHolder = ExcursionRuntime.stateHolder
        if (stateHolder.uiState.value.activeExcursion == null) {
            stateHolder.onSelectMode(EntryMode.JOIN)
            stateHolder.onJoinCodeChange(code)
        }
    }

    private fun shareJoinCode(formattedCode: String) {
        val message = runCatching {
            InviteLink.buildShareMessage(BuildConfig.BACKEND_BASE_URL, formattedCode)
        }.getOrElse {
            "Join my Lodestar Excursion with code: $formattedCode"
        }
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, message)
        }
        startActivity(Intent.createChooser(shareIntent, "Share Join Link"))
    }
}
