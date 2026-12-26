package app.celio.core

class Vitals(
    val model: String,
    val android: String,
    val battery: Int?,
    val memoryTotal: Long,
    val memoryFree: Long,
    val storageTotal: Long,
    val storageFree: Long,
    val root: Boolean,
)

enum class Speed(val scale: String, val label: String) {
    Off("0", "Ninguna"),
    Fast("0.5", "Rápidas"),
    Normal("1", "Normales"),
}

/** Lecturas y ajustes de rendimiento. Todo lo que hace se puede deshacer. */
object Tuner {
    suspend fun vitals(device: Device): Vitals {
        val text = device.exec(
            "getprop ro.product.manufacturer; getprop ro.product.model; getprop ro.build.version.release; id -u; " +
                "echo @; cat /proc/meminfo; echo @; df -k /data; echo @; dumpsys battery",
        ).text
        val parts = text.split("@\n")
        val head = parts[0].lines()
        val memory = parts.getOrElse(1) { "" }
        fun kilobytes(name: String) = Regex("$name:\\s+(\\d+)").find(memory)?.groupValues?.get(1)?.toLong()?.times(1024) ?: 0
        val disk = parts.getOrElse(2) { "" }.lines().getOrElse(1) { "" }.trim().split(Regex("\\s+"))
        val maker = head.getOrElse(0) { "" }.trim().replaceFirstChar(Char::uppercase)
        val model = head.getOrElse(1) { "" }.trim()
        return Vitals(
            model = if (model.startsWith(maker, ignoreCase = true)) model else "$maker $model".trim(),
            android = head.getOrElse(2) { "" }.trim(),
            battery = Regex("level: (\\d+)").find(parts.getOrElse(3) { "" })?.groupValues?.get(1)?.toInt(),
            memoryTotal = kilobytes("MemTotal"),
            memoryFree = kilobytes("MemAvailable"),
            storageTotal = disk.getOrNull(1)?.toLongOrNull()?.times(1024) ?: 0,
            storageFree = disk.getOrNull(3)?.toLongOrNull()?.times(1024) ?: 0,
            root = head.getOrElse(3) { "" }.trim() == "0",
        )
    }

    private suspend fun freeSpace(device: Device) =
        device.exec("df -k /data").text.lines().getOrElse(1) { "" }.trim().split(Regex("\\s+")).getOrNull(3)?.toLongOrNull()?.times(1024) ?: 0

    /** Vacía cachés y devuelve lo recuperado. */
    suspend fun trimCaches(device: Device): Long {
        val before = freeSpace(device)
        device.run("pm trim-caches 999999999999")
        return (freeSpace(device) - before).coerceAtLeast(0)
    }

    suspend fun closeBackground(device: Device) {
        device.run("am kill-all")
    }

    /** Recompila según el uso real de cada app. Puede tardar varios minutos. */
    suspend fun compile(device: Device, onApp: (Int) -> Unit) {
        var count = 0
        val tail = StringBuilder()
        val code = device.stream("cmd package compile -m speed-profile -a 2>&1") { _, data ->
            val text = String(data)
            count += text.count { it == '\n' }
            tail.append(text)
            if (tail.length > 2000) tail.delete(0, tail.length - 1000)
            onApp(count)
        }
        if (code != 0) throw java.io.IOException(explain(tail.toString()))
    }

    private val scales = listOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale")

    suspend fun speed(device: Device): Speed? {
        val value = device.exec("settings get global ${scales[0]}").text.trim()
        if (value == "null") return Speed.Normal
        return Speed.entries.firstOrNull { it.scale.toFloat() == value.toFloatOrNull() }
    }

    suspend fun setSpeed(device: Device, speed: Speed) {
        device.run(scales.joinToString(" && ") { "settings put global $it ${speed.scale}" })
    }
}
