package app.celio.core

/** Núcleo en Rust (`core/`). Todo bloquea y lanza `IOException`: llamar fuera del hilo principal. */
object Native {
    init {
        System.loadLibrary("celio")
    }

    external fun generateKey(): ByteArray
    external fun pair(host: String, port: Int, code: String, key: ByteArray): String
    external fun connect(host: String, port: Int, key: ByteArray): Long
    external fun banner(id: Long): String
    external fun isAlive(id: Long): Boolean
    external fun disconnect(id: Long)

    external fun shellOpen(id: Long, command: String): Long
    external fun shellRead(id: Long): ByteArray?
    external fun shellClose(id: Long)

    external fun pushBegin(id: Long, path: String, mode: Int): Long
    external fun pushChunk(id: Long, data: ByteArray, len: Int)
    external fun pushEnd(id: Long, mtime: Int, commit: Boolean)

    external fun pullBegin(id: Long, path: String): Long
    external fun pullChunk(id: Long): ByteArray?
    external fun pullEnd(id: Long)

    external fun list(id: Long, path: String): ByteArray
    external fun scan(ip: String, prefix: Int): String
    external fun cancelScan()
}
