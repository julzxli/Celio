package app.celio.core

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ParsingTest {
    @Test
    fun mdnsPointerWithCompression() {
        val packet = ByteArrayOutputStream()
        packet.write(byteArrayOf(0, 1, 0x84.toByte(), 0, 0, 1, 0, 1, 0, 0, 0, 0))
        fun label(text: String) { packet.write(text.length); packet.write(text.toByteArray()) }
        listOf("20", "1", "168", "192", "in-addr", "arpa").forEach(::label)
        packet.write(byteArrayOf(0, 0, 12, 0, 1))
        packet.write(byteArrayOf(0xC0.toByte(), 12, 0, 12, 0, 1, 0, 0, 0, 10, 0, 13))
        label("Salon"); label("local"); packet.write(0)
        assertEquals("Salon.local", HostNames.parsePointer(packet.toByteArray()))
    }

    @Test
    fun entries() {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).run {
            writeInt(0x41ED); writeLong(4096); writeLong(1_700_000_000)
            val name = "Música".toByteArray()
            writeShort(name.size); write(name)
        }
        val entry = readEntries(bytes.toByteArray().inputStream()).single()
        assertEquals("Música", entry.name)
        assertTrue(entry.isDirectory)
    }

    @Test
    fun rootListing() {
        val (folder, file) = parseStat("41ed 4096 1700000000 /sdcard/./a b\nresto de un nombre\n81a4 7 1700000001 /sdcard/./ñ 1.txt\n")
        assertEquals("a b", folder.name)
        assertTrue(folder.isDirectory)
        assertEquals("ñ 1.txt", file.name)
        assertEquals(7L, file.size)
    }

    @Test
    fun quoting() = assertEquals("'it'\\''s'", quote("it's"))

    @Test
    fun knownFailures() {
        assertEquals("No queda espacio en el dispositivo", explain("Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE: x]"))
        assertEquals("El dispositivo no dio motivos", explain("  \n"))
    }
}
