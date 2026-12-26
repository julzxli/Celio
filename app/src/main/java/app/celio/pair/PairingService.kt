package app.celio.pair

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import androidx.compose.runtime.snapshotFlow
import androidx.core.app.ServiceCompat
import app.celio.CelioApp
import app.celio.MainActivity
import app.celio.R
import app.celio.core.Discovery
import app.celio.core.Nearby
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Empareja Celio con el propio teléfono.
 *
 * Android cierra el diálogo del código en cuanto se sale de Ajustes, así que el
 * código se escribe desde una notificación.
 */
class PairingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val hub get() = (application as CelioApp).hub
    private lateinit var discovery: Discovery
    private var target: Nearby? = null

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Emparejamiento", NotificationManager.IMPORTANCE_HIGH),
        )
        discovery = Discovery(this)
        discovery.start()
        scope.launch {
            snapshotFlow { discovery.pairing.firstOrNull { it.isLocal } }.collect { found ->
                target = found
                if (found != null) publish(askForCode())
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            STOP -> stopSelf()
            CODE -> {
                val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(CODE)?.filter(Char::isDigit)?.toString().orEmpty()
                publish(note("Emparejando", "Un momento"))
                scope.launch { pair(code) }
            }
            else -> publish(waiting())
        }
        return START_NOT_STICKY
    }

    private suspend fun pair(code: String) {
        val found = target
        if (found == null || code.length != 6) {
            publish(if (found == null) waiting() else askForCode("El código tiene seis cifras"))
            return
        }
        try {
            hub.pair(found.host, found.port, code)
            // Con el emparejamiento hecho, el puerto de conexión se anuncia aparte.
            val ready = withTimeoutOrNull(10_000) {
                snapshotFlow { discovery.ready.firstOrNull { it.isLocal } }.first { it != null }
            }
            if (ready != null) hub.connectAdb(ready.host, ready.port)
            finish(if (ready != null) "Celio está conectado" else "Emparejado", "Toca para volver a Celio")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            publish(askForCode(e.message ?: "No se pudo emparejar"))
        }
    }

    private fun finish(title: String, text: String) {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).notify(2, note(title, text))
        stopSelf()
    }

    override fun onDestroy() {
        discovery.stop()
        scope.cancel()
        super.onDestroy()
    }

    private fun publish(notification: Notification) {
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        ServiceCompat.startForeground(this, 1, notification, type)
    }

    private fun builder(title: String, text: String) = Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setColor(0xFFD12468.toInt())
        .setContentTitle(title)
        .setContentText(text)
        .setOnlyAlertOnce(false)
        .setContentIntent(
            PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
        )

    private fun note(title: String, text: String) = builder(title, text).build()

    private fun action(name: String, title: String, mutable: Boolean): Notification.Action.Builder {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (!mutable) PendingIntent.FLAG_IMMUTABLE else if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val intent = PendingIntent.getService(this, name.hashCode(), Intent(this, PairingService::class.java).setAction(name), flags)
        return Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_notification), title, intent)
    }

    private fun waiting() = builder("Buscando el código", "Abre «Vincular dispositivo con código de sincronización»")
        .addAction(action(STOP, "Cancelar", mutable = false).build())
        .build()

    private fun askForCode(hint: String = "Escríbelo aquí sin cerrar la ventana de Ajustes") =
        builder("Escribe el código de seis cifras", hint)
            .addAction(
                action(CODE, "Escribir código", mutable = true)
                    .addRemoteInput(RemoteInput.Builder(CODE).setLabel("Código").build())
                    .build(),
            )
            .addAction(action(STOP, "Cancelar", mutable = false).build())
            .build()

    companion object {
        private const val CHANNEL = "pairing"
        private const val STOP = "stop"
        private const val CODE = "code"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, PairingService::class.java))
        }
    }
}
