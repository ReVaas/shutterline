package dev.revaas.shutterline.ble

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDateTime
import kotlin.math.roundToInt

/** Byte layouts the camera expects. All multi-byte fields are little-endian. */
object FujiPackets {

    /** Shutter sequence: each action is a command write followed by a parameter write. */
    val SHUTTER_COMMAND = byteArrayOf(0x01, 0x00)
    val SHUTTER_PRESS = byteArrayOf(0x02, 0x00)
    val SHUTTER_HALF_PRESS = byteArrayOf(0x03, 0x00)
    val SHUTTER_RELEASE = byteArrayOf(0x00, 0x00)

    /** Seconds between the camera's location requests. */
    const val LOCATION_INTERVAL_SECONDS = 10

    private fun le(size: Int): ByteBuffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    /** 7 bytes: u16 year, then month, day, hour, minute, second. */
    fun dateTime(t: LocalDateTime): ByteArray = le(7).apply { putDateTime(t) }.array()

    private fun ByteBuffer.putDateTime(t: LocalDateTime) {
        putShort(t.year.toShort())
        put(t.monthValue.toByte())
        put(t.dayOfMonth.toByte())
        put(t.hour.toByte())
        put(t.minute.toByte())
        put(t.second.toByte())
    }

    /**
     * 23 bytes: latitude and longitude as int32 degrees x 1e7, altitude as int32 metres,
     * 4 zero bytes, then the fix time (UTC, as a GPS receiver reports it).
     */
    fun location(latitude: Double, longitude: Double, altitudeMetres: Double, utc: LocalDateTime): ByteArray {
        require(latitude in -90.0..90.0) { "latitude out of range" }
        require(longitude in -180.0..180.0) { "longitude out of range" }
        return le(23).apply {
            putInt((latitude * 1e7).roundToInt())
            putInt((longitude * 1e7).roundToInt())
            putInt(altitudeMetres.roundToInt())
            putInt(0)
            putDateTime(utc)
        }.array()
    }

    /** u16 interval, little-endian. */
    fun locationInterval(seconds: Int = LOCATION_INTERVAL_SECONDS): ByteArray =
        le(2).putShort(seconds.toShort()).array()

    /**
     * Reply to the identification status: the same 4 bytes with byte 3 set to 0x20.
     * Always derived from a fresh read, never from a stored value.
     */
    fun identificationAck(status: ByteArray): ByteArray {
        require(status.size == 4) { "identification status must be 4 bytes, got ${status.size}" }
        return status.copyOf().also { it[3] = 0x20 }
    }

    /** Client name: UTF-8 plus a terminating NUL, at most 30 bytes in total. */
    fun clientName(name: String): ByteArray {
        var bytes = name.toByteArray(Charsets.UTF_8)
        while (bytes.size > 29) {
            // Trim whole characters so we never cut a multi-byte sequence.
            val shorter = String(bytes, Charsets.UTF_8).dropLast(1)
            bytes = shorter.toByteArray(Charsets.UTF_8)
        }
        return bytes + 0x00
    }

    /** True if a notification on the location-request characteristic asks for a fix. */
    fun isLocationRequest(value: ByteArray): Boolean =
        value.size >= 2 && value[0] == 0x01.toByte() && value[1] == 0x00.toByte()
}
