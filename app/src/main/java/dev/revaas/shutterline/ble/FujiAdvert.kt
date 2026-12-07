package dev.revaas.shutterline.ble

/**
 * Parsed manufacturer data from a Fujifilm camera advertisement.
 *
 * Android strips the 2-byte company ID, so [data] starts at the type byte:
 * - `01` + 5 ASCII characters (a short tag the camera derives itself): secure profile.
 * - `02` + 4-byte key: basic profile in pairing registration.
 */
data class FujiAdvert(val profile: Profile, val tag: String?, val typeByte: Int = -1, val length: Int = 0) {
    enum class Profile { SECURE, BASIC, UNKNOWN }

    companion object {
        fun parse(data: ByteArray?): FujiAdvert? {
            if (data == null || data.isEmpty()) return null
            val type = data[0].toInt() and 0xFF
            return when (type) {
                0x01 -> {
                    val tagBytes = data.copyOfRange(1, minOf(data.size, 6))
                    FujiAdvert(Profile.SECURE, tagBytes.toString(Charsets.US_ASCII).takeIf { tagBytes.size == 5 }, type, data.size)
                }
                // The basic key is a credential: never keep it as a display tag.
                0x02 -> FujiAdvert(Profile.BASIC, null, type, data.size)
                else -> FujiAdvert(Profile.UNKNOWN, null, type, data.size)
            }
        }
    }
}
