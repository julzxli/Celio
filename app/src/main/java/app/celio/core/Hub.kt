package app.celio.core

import android.content.Context
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import java.io.File
import java.net.InetAddress
import java.net.NetworkInterface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

/** Lo que se ve en la isla superior. */
class Notice(val title: String) {
    var detail by mutableStateOf<String?>(null)
    var progress by mutableStateOf<Float?>(null)
    var state by mutableStateOf(State.Running)

    enum class State { Running, Done, Failed }
}

data class Nearby(val name: String, val host: String, val port: Int, val isLocal: Boolean)

/** Estado compartido por toda la app. Se modifica solo desde el hilo principal. */
class Hub(val context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = context.getSharedPreferences("celio", Context.MODE_PRIVATE)

    var device by mutableStateOf<Device?>(null)
        private set
    var vitals by mutableStateOf<Vitals?>(null)
        private set

    /** Cómo llamar al dispositivo conectado en los textos. */
    val deviceName get() = vitals?.model ?: device?.let { if (it.isLocal) "este teléfono" else it.address }.orEmpty()

    var connecting by mutableStateOf(false)
        private set
    var shizuku by mutableStateOf(ShizukuState.Missing)
        private set
    var notice by mutableStateOf<Notice?>(null)
        private set

    /** Sube con cada instalación, para que la lista de apps se recargue. */
    var appsChanged by mutableIntStateOf(0)

    /** Archivos recibidos desde otra app para instalar. */
    var incoming by mutableStateOf<List<Uri>>(emptyList())

    /** Apps que Celio mantiene dormidas. */
    var sleeping by mutableStateOf(prefs.getStringSet("sleeping", emptySet()).orEmpty().toSet())
        private set

    init {
        Shizuku.addBinderReceivedListenerSticky { refreshShizuku() }
        Shizuku.addBinderDeadListener {
            refreshShizuku()
            scope.launch { if (device?.link == Link.Shizuku) lost() }
        }
        refreshShizuku()
        scope.launch {
            // Una red que se cae no avisa: se comprueba cada poco.
            while (true) {
                delay(3000)
                if (device?.alive == false) lost()
            }
        }
    }

    fun refreshShizuku() {
        scope.launch { shizuku = ShizukuDevice.state(context) }
    }

    private fun lost() {
        val old = device ?: return
        device = null
        vitals = null
        old.close()
        show("Se perdió la conexión", old.address, Notice.State.Failed)
    }

    // Identidad ADB

    private val keyMutex = Mutex()

    suspend fun key(): ByteArray = keyMutex.withLock {
        withContext(Dispatchers.IO) {
            val file = File(context.noBackupFilesDir, "adb.key")
            if (file.exists()) {
                file.readBytes()
            } else {
                Native.generateKey().also { key ->
                    val draft = File(file.path + ".tmp")
                    draft.writeBytes(key)
                    draft.renameTo(file)
                }
            }
        }
    }

    // Conexión

    private suspend fun attach(open: suspend () -> Device) {
        if (connecting) return
        connecting = true
        try {
            val next = open()
            device?.close()
            device = next
            vitals = null
            loadVitals()
        } finally {
            connecting = false
        }
    }

    suspend fun loadVitals() {
        val current = device ?: return
        val read = try {
            Tuner.vitals(current)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        if (device === current) vitals = read
    }

    suspend fun connectShizuku() = attach {
        if (ShizukuDevice.state(context) == ShizukuState.NeedsPermission) {
            val granted = ShizukuDevice.requestPermission()
            refreshShizuku()
            if (!granted) throw java.io.IOException("Autoriza a Celio dentro de Shizuku")
        }
        ShizukuDevice.connect(context) { scope.launch { if (device?.link == Link.Shizuku) lost() } }
    }

    suspend fun connectRoot() = attach { RootDevice.connect() }

    suspend fun connectAdb(host: String, port: Int) = attach {
        AdbDevice.connect(host, port, key(), isOwnAddress(host)).also {
            prefs.edit { putString("last", "$host:$port") }
        }
    }

    val lastAddress: String? get() = prefs.getString("last", null)

    suspend fun pair(host: String, port: Int, code: String) = key().let { key ->
        withContext(Dispatchers.IO) { Native.pair(host, port, code, key) }
    }

    fun disconnect() {
        device?.close()
        device = null
        vitals = null
    }

    private suspend fun isOwnAddress(host: String) = withContext(Dispatchers.IO) {
        runCatching {
            val address = InetAddress.getByName(host)
            address.isLoopbackAddress || NetworkInterface.getByInetAddress(address) != null
        }.getOrDefault(false)
    }

    // Actividad visible

    private val busy = Mutex()
    private var hide: Job? = null

    fun show(title: String, detail: String? = null, state: Notice.State = Notice.State.Done) {
        finish(Notice(title).also { it.detail = detail }, state)
    }

    private fun finish(target: Notice, state: Notice.State) {
        target.state = state
        target.progress = null
        notice = target
        hide?.cancel()
        hide = scope.launch {
            delay(if (state == Notice.State.Failed) 7000 else 3500)
            if (notice === target) notice = null
        }
    }

    fun dismiss() {
        if (notice?.state != Notice.State.Running) notice = null
    }

    private var running: Job? = null

    fun cancelRunning() {
        running?.cancel()
    }

    /** Ejecuta un trabajo de uno en uno, mostrando su avance. [work] devuelve el mensaje final. */
    fun launch(title: String, work: suspend (Notice) -> String) = scope.launch {
        busy.withLock {
            val current = Notice(title)
            hide?.cancel()
            notice = current
            running = coroutineContext[Job]
            try {
                val message = work(current)
                current.detail = message
                finish(current, Notice.State.Done)
            } catch (e: CancellationException) {
                current.detail = "Cancelado"
                finish(current, Notice.State.Failed)
                throw e
            } catch (e: Exception) {
                current.detail = e.message ?: "Algo falló"
                finish(current, Notice.State.Failed)
            }
        }
    }

    // Apps dormidas

    fun remember(id: String, asleep: Boolean) {
        sleeping = if (asleep) sleeping + id else sleeping - id
        prefs.edit { putStringSet("sleeping", sleeping) }
    }
}

/** Dispositivos anunciados por mDNS. Vive mientras la pantalla los muestre. */
class Discovery(private val context: Context) {
    val ready = mutableStateListOf<Nearby>()
    val pairing = mutableStateListOf<Nearby>()

    private val manager = context.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val listeners = ArrayList<NsdManager.DiscoveryListener>()
    private val queue = ArrayDeque<Pair<NsdServiceInfo, MutableList<Nearby>>>()
    private var resolving = false

    fun start() {
        if (listeners.isNotEmpty()) return
        listen("_adb-tls-connect._tcp", ready)
        listen("_adb-tls-pairing._tcp", pairing)
    }

    fun stop() {
        listeners.forEach { runCatching { manager.stopServiceDiscovery(it) } }
        listeners.clear()
        queue.clear()
        ready.clear()
        pairing.clear()
    }

    private fun listen(type: String, target: MutableList<Nearby>) {
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                main.post {
                    queue += info to target
                    resolveNext()
                }
            }

            override fun onServiceLost(info: NsdServiceInfo) {
                main.post { target.removeAll { it.name == info.serviceName } }
            }

            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) = Unit
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
        }
        listeners += listener
        manager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    // NsdManager solo resuelve un servicio a la vez en las versiones antiguas.
    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (resolving) return
        val (info, target) = queue.removeFirstOrNull() ?: return
        resolving = true
        fun next(found: Nearby?) = main.post {
            resolving = false
            if (found != null && listeners.isNotEmpty()) {
                target.removeAll { it.name == found.name }
                target += found
            }
            resolveNext()
        }
        manager.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, error: Int) {
                next(null)
            }

            override fun onServiceResolved(info: NsdServiceInfo) {
                val host = info.host ?: return next(null).let { }
                val own = runCatching { NetworkInterface.getByInetAddress(host) != null }.getOrDefault(false)
                next(Nearby(info.serviceName, host.hostAddress.orEmpty(), info.port, own))
            }
        })
    }
}
