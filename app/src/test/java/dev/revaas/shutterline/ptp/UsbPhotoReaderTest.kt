package dev.revaas.shutterline.ptp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

class UsbPhotoReaderTest {

    private val names = listOf("DCIM", "100_FUJI") + (7001..7020).map { "DSCF$it.${if (it % 2 == 0) "RAF" else "HEIC"}" }
    private fun reader(camera: Card) = UsbPhotoReader(UsbPtpSession(camera).also { it.open() })

    @Test fun listsTheNewestFirst() {
        val reader = reader(Card(names))
        val found = reader.handlesNewestFirst().mapNotNull(reader::photo)
        assertEquals("DSCF7020.RAF", found.first().name)
        assertEquals("20261220T120000", found.first().captured)
        assertEquals("DSCF7001.HEIC", found.last().name)
        assertEquals(20, found.size) // the folders are left out
    }

    @Test fun noticesWhenTheCameraAlreadyListsNewestFirst() {
        val reader = reader(Card(names.reversed()))
        assertEquals("DSCF7020.RAF", reader.handlesNewestFirst().firstNotNullOf(reader::photo).name)
    }

    @Test fun anEmptyCardHasNoPhotos() = assertEquals(emptyList<Int>(), reader(Card(emptyList())).handlesNewestFirst())

    /** Sizes around whole packets and transfers, with and without the zero-length packet cameras may omit. */
    @Test fun copiesFilesOfAwkwardSizes() {
        for (size in listOf(0, 1, 499, 500, 501, 1012, 1024, 100_000)) for (zeroPackets in listOf(true, false)) {
            val content = ByteArray(size) { (it * 31).toByte() }
            val reader = reader(Card(names, content, zeroPackets))
            repeat(2) { // a second copy proves the first left nothing behind
                val out = ByteArrayOutputStream()
                var last = 0L
                reader.copy(5, out) { last = it }
                assertArrayEquals("$size bytes", content, out.toByteArray())
                assertEquals(size.toLong(), last)
            }
        }
    }

    @Test fun readsPartOfAFile() {
        val content = ByteArray(5000) { (it * 31).toByte() }
        val reader = reader(Card(names, content))
        assertArrayEquals(content.copyOfRange(1000, 3000), reader.part(5, 1000, 2000))
        assertThrows(PtpException::class.java) { reader.part(5, 0xFFFFFF00L, 0x1000) }
    }

    @Test fun aFailedSaveLeavesTheConnectionUsable() {
        val reader = reader(Card(names, ByteArray(5000)))
        val full = object : OutputStream() { override fun write(b: Int) = throw IOException("No space left") }
        assertThrows(IOException::class.java) { reader.copy(5, full) {} }
        assertEquals("DSCF7001.HEIC", reader.photo(3)?.name)
    }

    @Test fun aMissingThumbnailIsNotAnError() {
        val reader = reader(Card(names))
        assertNull(reader.thumbnail(5))
        assertEquals("DSCF7001.HEIC", reader.photo(3)?.name)
    }

    @Test fun refusesOperationsThatChangeTheCard() {
        val session = UsbPtpSession(Card(names))
        for (operation in listOf(0x100B, 0x100C, 0x100D, 0x100E, 0x100F, 0x1012, 0x1016)) {
            assertThrows(IllegalArgumentException::class.java) { session.request(operation) }
        }
        assertTrue(UsbPtpSession.READ_ONLY_OPERATIONS.none { it in 0x100B..0x1014 })
    }

    /** A card whose objects have handles 1, 2, 3… in the order given. */
    private class Card(
        private val names: List<String>,
        private val content: ByteArray = ByteArray(0),
        private val zeroPackets: Boolean = true,
    ) : UsbPipe {
        private val outgoing = ArrayDeque<ByteArray>()
        override fun read(): ByteArray = outgoing.removeFirst()

        override fun write(bytes: ByteArray) {
            val op = PtpPackets.code(bytes)
            val id = PtpPackets.tid(bytes)
            val param = PtpPackets.readUInt(PtpPackets.payload(bytes))
            var code = PtpPackets.RC_OK
            val data = when (op) {
                PtpPackets.OP_GET_STORAGE_IDS -> array(listOf(0x10001))
                PtpPackets.OP_GET_OBJECT_HANDLES -> array(names.indices.map { it + 1 })
                PtpPackets.OP_GET_OBJECT_INFO -> info(names[param - 1])
                PtpPackets.OP_GET_OBJECT -> content
                UsbPtpSession.OP_GET_PARTIAL_OBJECT -> PtpPackets.payload(bytes).let { p ->
                    val from = PtpPackets.readUInt(p.copyOfRange(4, 8))
                    content.copyOfRange(from, from + PtpPackets.readUInt(p.copyOfRange(8, 12)))
                }
                UsbPtpSession.OP_GET_THUMB -> { code = 0x2010; null }
                else -> null
            }
            data?.let { send(PtpPackets.data(op, id, it)) }
            send(PtpPackets.command(code, id).also { it[4] = PtpPackets.TYPE_RESPONSE.toByte() })
        }

        private fun send(container: ByteArray) {
            container.toList().chunked(512).forEach { outgoing += it.toByteArray() }
            if (zeroPackets && container.size % 512 == 0) outgoing += ByteArray(0)
        }

        private fun array(values: List<Int>) =
            (listOf(values.size) + values).map(PtpPackets::valueBytes32).reduce(ByteArray::plus)

        private fun info(name: String) = ByteArrayOutputStream().apply {
            fun string(s: String) { write(s.length + 1); (s + "\u0000").forEach { write(PtpPackets.valueBytes16(it.code)) } }
            write(ByteArray(52))
            string(name)
            val day = name.filter(Char::isDigit).takeLast(2).takeIf { name.startsWith("DSCF") }
            string(day?.let { "202612${it}T120000" }.orEmpty())
        }.toByteArray()
    }
}
