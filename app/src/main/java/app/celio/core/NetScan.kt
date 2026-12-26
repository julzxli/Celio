package app.celio.core

import android.content.Context
import android.net.ConnectivityManager
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

enum class HostKind(val label: String) {
    Self("Este teléfono"),
    Router("Router"),
    Android("Android con ADB"),
    Apple("iPhone o iPad"),
    Computer("Ordenador"),
    Printer("Impresora"),
    Tv("Tele o altavoz"),
    Server("Servidor"),
    Unknown("Dispositivo"),
}

class NetHost(
    val ip: String,
    val name: String?,
    val mac: String?,
    val millis: Int,
    val ports: List<Int>,
    val kind: HostKind,
)

class Subnet(val ip: String, val prefix: Int, val gateway: String?) {
    override fun toString() = "$ip/$prefix"
}

/** Busca quién hay en la red local: IP, nombre, MAC cuando se puede y servicios abiertos. */
object NetScan {
    val services = mapOf(
        21 to "FTP", 22 to "SSH", 23 to "Telnet", 53 to "DNS", 80 to "Web", 139 to "NetBIOS", 443 to "Web segura",
        445 to "Archivos de Windows", 515 to "Impresión", 548 to "Archivos de Mac", 554 to "Cámara", 631 to "Impresión",
        1883 to "MQTT", 3389 to "Escritorio remoto", 5000 to "AirPlay o UPnP", 5555 to "ADB", 7000 to "AirPlay",
        8008 to "Chromecast", 8009 to "Chromecast", 8080 to "Web", 8443 to "Web segura", 9100 to "Impresión",
        32400 to "Plex", 62078 to "Sincronización de iPhone",
    )

    /** La wifi, el cable o el punto de acceso; nunca los datos móviles. */
    fun subnet(context: Context): Subnet? {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val network = manager.activeNetwork
        val properties = network?.let(manager::getLinkProperties)
        val address = properties?.linkAddresses?.firstOrNull { it.address is Inet4Address && it.address.isSiteLocalAddress }
        if (address != null && properties.interfaceName?.startsWith("rmnet") != true) {
            val gateway = properties.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
            return Subnet(address.address.hostAddress!!, address.prefixLength, gateway)
        }
        return java.net.NetworkInterface.getNetworkInterfaces()?.asSequence().orEmpty()
            .filter { it.isUp && !it.isLoopback && Regex("wlan|ap|swlan|eth").containsMatchIn(it.name) }
            .flatMap { it.interfaceAddresses }
            .firstOrNull { it.address is Inet4Address }
            ?.let { Subnet(it.address.hostAddress!!, it.networkPrefixLength.toInt(), null) }
    }

    suspend fun scan(subnet: Subnet, device: Device?): List<NetHost> = closing(Native::cancelScan) {
        val lines = Native.scan(subnet.ip, subnet.prefix).lines().filter(String::isNotBlank)
        // Android oculta las MAC a las apps; `shell` sí las ve.
        val macs = if (device?.isLocal == true) macs(device) else emptyMap()
        coroutineScope {
            lines.map { line ->
                async(Dispatchers.IO) {
                    val (ip, millis, ports) = line.split(' ', limit = 3)
                    val open = ports.split(',').mapNotNull(String::toIntOrNull)
                    NetHost(ip, HostNames.lookup(ip), macs[ip], millis.toInt(), open, kind(ip, open, subnet))
                }
            }.awaitAll()
        }
    }

    private suspend fun macs(device: Device) = device.exec("ip neigh show").text.lines().mapNotNull { line ->
        val words = line.split(' ')
        val at = words.indexOf("lladdr")
        if (at > 0 && at + 1 < words.size) words[0] to words[at + 1].uppercase() else null
    }.toMap()

    private fun kind(ip: String, ports: List<Int>, subnet: Subnet) = when {
        ip == subnet.ip -> HostKind.Self
        ip == subnet.gateway -> HostKind.Router
        5555 in ports -> HostKind.Android
        62078 in ports -> HostKind.Apple
        ports.any { it in setOf(515, 631, 9100) } -> HostKind.Printer
        ports.any { it in setOf(8008, 8009, 7000) } -> HostKind.Tv
        ports.any { it in setOf(139, 445, 548, 3389) } -> HostKind.Computer
        ports.any { it in setOf(22, 32400, 1883) } -> HostKind.Server
        else -> HostKind.Unknown
    }
}

/** Pregunta el nombre al propio equipo (mDNS y NetBIOS) y, si no, al router. */
internal object HostNames {
    suspend fun lookup(ip: String): String? = withContext(Dispatchers.IO) {
        mdns(ip) ?: netbios(ip) ?: InetAddress.getByName(ip).canonicalHostName.takeIf { it != ip }?.removeSuffix(".lan")?.removeSuffix(".home")
    }

    private fun ask(ip: String, port: Int, query: ByteArray): ByteArray? = try {
        DatagramSocket().use { socket ->
            socket.soTimeout = 500
            socket.send(DatagramPacket(query, query.size, InetAddress.getByName(ip), port))
            val reply = DatagramPacket(ByteArray(1500), 1500)
            socket.receive(reply)
            reply.data.copyOf(reply.length)
        }
    } catch (_: IOException) {
        null
    }

    private fun mdns(ip: String): String? {
        val query = ByteArrayOutputStream()
        query.write(byteArrayOf(0, 1, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        for (label in ip.split('.').reversed() + listOf("in-addr", "arpa")) {
            query.write(label.length)
            query.write(label.toByteArray())
        }
        query.write(byteArrayOf(0, 0, 12, 0, 1)) // PTR, IN
        val reply = ask(ip, 5353, query.toByteArray()) ?: return null
        return runCatching { parsePointer(reply) }.getOrNull()?.removeSuffix(".local")?.takeIf(String::isNotBlank)
    }

    private fun short(data: ByteArray, at: Int) = (data[at].toInt() and 0xFF shl 8) or (data[at + 1].toInt() and 0xFF)

    internal fun parsePointer(data: ByteArray): String? {
        var at = 12
        repeat(short(data, 4)) { at = skipName(data, at) + 4 }
        repeat(short(data, 6)) {
            at = skipName(data, at)
            val type = short(data, at)
            val length = short(data, at + 8)
            at += 10
            if (type == 12) return readName(data, at)
            at += length
        }
        return null
    }

    private fun skipName(data: ByteArray, start: Int): Int {
        var at = start
        while (true) {
            val length = data[at].toInt() and 0xFF
            if (length == 0) return at + 1
            if (length >= 0xC0) return at + 2
            at += length + 1
        }
    }

    private fun readName(data: ByteArray, start: Int): String {
        val labels = ArrayList<String>()
        var at = start
        // El límite corta los punteros en bucle.
        repeat(64) {
            val length = data[at].toInt() and 0xFF
            when {
                length == 0 -> return labels.joinToString(".")
                length >= 0xC0 -> at = short(data, at) and 0x3FFF
                else -> {
                    labels += String(data, at + 1, length)
                    at += length + 1
                }
            }
        }
        throw IOException("Nombre mDNS no válido")
    }

    private fun netbios(ip: String): String? {
        // NBSTAT para «*», rellenado y codificado como manda el RFC 1002.
        val query = ByteArrayOutputStream()
        query.write(byteArrayOf(0, 1, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 32))
        query.write("CK".toByteArray())
        query.write(ByteArray(30) { 'A'.code.toByte() })
        query.write(byteArrayOf(0, 0, 0x21, 0, 1))
        val reply = ask(ip, 137, query.toByteArray()) ?: return null
        return runCatching {
            val start = 57
            val count = reply[56].toInt() and 0xFF
            (0 until count).firstNotNullOfOrNull { i ->
                val at = start + i * 18
                val group = reply[at + 16].toInt() and 0x80 != 0
                String(reply, at, 15).trim().takeIf { reply[at + 15].toInt() == 0 && !group && it.isNotEmpty() }
            }
        }.getOrNull()
    }
}
