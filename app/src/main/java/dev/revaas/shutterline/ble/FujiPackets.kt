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

    /**
     * 12 bytes: 7-byte **UTC** date/time (same layout as [dateTime]), then an int32 time-zone
     * code, then a 1-byte daylight-saving flag. All little-endian.
     *
     * The code is the zone's STANDARD offset (daylight saving excluded) as hours*100 plus a
     * quarter-hour part: :15 -> 25, :30 -> 50, :45 -> 75, carrying the offset's sign. For
     * example UTC+9:00 -> 900, UTC+5:30 -> 550, UTC-3:30 -> -350. The camera applies the
     * daylight-saving flag itself. The camera must be set to Home for this to take effect.
     */
    fun utcTimeAndZone(
        utc: LocalDateTime,
        standardOffsetSeconds: Int,
        inDaylightSaving: Boolean,
    ): ByteArray = le(12).apply {
        putDateTime(utc)
        putInt(zoneCode(standardOffsetSeconds))
        put(if (inDaylightSaving) 1 else 0)
    }.array()

    /** Fujifilm's time-zone code from a standard UTC offset in seconds. */
    fun zoneCode(standardOffsetSeconds: Int): Int {
        val hours = standardOffsetSeconds / 3600
        val minutes = kotlin.math.abs(standardOffsetSeconds % 3600) / 60
        val sign = if (hours < 0) -1 else 1
        val fraction = when (minutes) {
            15 -> sign * 25
            30 -> sign * 50
            45 -> sign * 75
            else -> 0
        }
        return hours * 100 + fraction
    }

    /** u16 interval, little-endian. */
    fun locationInterval(seconds: Int = LOCATION_INTERVAL_SECONDS): ByteArray =
        le(2).putShort(seconds.toShort()).array()

    // ---- Wi-Fi hand-off ----------------------------------------------------------

    /** Function-launch codes written to the camera-control service. */
    const val FUNCTION_IN_CAMERA_VIEWING = 3   // used for Wi-Fi image import, as XApp does
    const val FUNCTION_REMOTE_SHOOTING = 4

    /** u16 function-launch code, little-endian. */
    fun functionLaunch(code: Int): ByteArray = le(2).putShort(code.toShort()).array()

    /**
     * True if an access-point-state value means the Wi-Fi is up. The u16 values are
     * NotLaunched 0x8000, Launched 0x8001, Launching 0x8002, LaunchedForReservedImageTransfer
     * 0x8003 (little-endian, so the high byte 0x80 is second).
     */
    fun isApUp(value: ByteArray): Boolean {
        if (value.size < 2) return false
        val v = (value[0].toInt() and 0xFF) or ((value[1].toInt() and 0xFF) shl 8)
        return v == 0x8001 || v == 0x8003
    }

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

/** Convenience alias: Wi-Fi remote-shooting function code (for reading/writing settings). */
val FujiPacketsRemoteShooting = FujiPackets.FUNCTION_REMOTE_SHOOTING
