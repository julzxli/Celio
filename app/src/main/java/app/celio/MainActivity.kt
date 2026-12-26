package app.celio

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.IntentCompat
import app.celio.ui.CelioRoot

class MainActivity : ComponentActivity() {
    private val hub get() = (application as CelioApp).hub

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) receive(intent)
        val firstLaunch = savedInstanceState == null
        setContent { CelioRoot(hub, playIntro = firstLaunch) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    override fun onResume() {
        super.onResume()
        hub.refreshShizuku()
    }

    private fun receive(intent: Intent) {
        val files = when (intent.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        // Solo contenido compartido: una ruta `file:` podría apuntar a datos de la propia app.
        val shared = files.filter { it.scheme == "content" && it.authority?.startsWith(packageName) != true }
        if (shared.isNotEmpty()) hub.incoming = shared
    }
}
