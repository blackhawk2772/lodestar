package dev.lodestar.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import dev.lodestar.shared.LodestarClient
import dev.lodestar.shared.UrlConnectionTransport

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val client = LodestarClient(UrlConnectionTransport(BuildConfig.BACKEND_BASE_URL))
        setContent {
            MaterialTheme {
                Surface {
                    LodestarStartFlow(client = client)
                }
            }
        }
    }
}
