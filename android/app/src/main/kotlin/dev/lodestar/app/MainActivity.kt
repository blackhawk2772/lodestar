package dev.lodestar.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.lodestar.shared.LodestarClient
import dev.lodestar.shared.UrlConnectionTransport

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val factory = StartExcursionViewModel.Factory {
            LodestarClient(UrlConnectionTransport(BuildConfig.BACKEND_BASE_URL))
        }
        setContent {
            val viewModel: StartExcursionViewModel = viewModel(factory = factory)
            val uiState by viewModel.uiState.collectAsState()
            MaterialTheme {
                Surface {
                    LodestarStartFlow(
                        uiState = uiState,
                        onDisplayNameChange = viewModel::onDisplayNameChange,
                        onStartClick = viewModel::onStartExcursion,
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
