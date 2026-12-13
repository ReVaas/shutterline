package dev.revaas.shutterline.ble

import java.util.UUID

/**
 * Bluetooth LE services and characteristics used by Fujifilm X-series bodies.
 *
 * UUIDs are interface facts, collected from public documentation: furble (MIT),
 * libfuji (MIT) and FujiKit's protocol notes (MIT). See docs/PROTOCOL.md.
 */
object FujiGatt {
    /** Bluetooth SIG company identifier in the camera's manufacturer data. */
    const val COMPANY_ID = 0x04D8

    private fun uuid(s: String): UUID = UUID.fromString(s)

    // Pairing and identification (secure profile, firmware 1.30 and later).
    val SVC_PAIRING = uuid("123d8f06-62a1-4935-9322-833c531ee225")
    /** 4-byte identification status: read, then write back with byte 3 = 0x20. */
    val CHR_IDENTIFICATION = uuid("f557d96b-8284-4667-8793-b971c1deca2a")
    /** Client name shown on the camera, UTF-8 plus one NUL, at most 30 bytes. */
    val CHR_CLIENT_NAME = uuid("85b9163e-62d1-49ff-a6f5-054b4630d4a1")

    // Basic profile (older firmware). Kept for detection and as a fallback.
    val SVC_PAIRING_BASIC = uuid("91f1de68-dff6-466e-8b65-ff13b0f16fb8")
    val CHR_PAIRING_KEY_BASIC = uuid("aba356eb-9633-4e60-b73f-f52516dbd671")

    // Camera state: the camera asks for things through these.
    val SVC_STATE = uuid("4c0020fe-f3b6-40de-acc9-77d129067b14")
    val CHR_STATE_IND_1 = uuid("a68e3f66-0fcc-4395-8d4c-aa980b5877fa")
    val CHR_STATE_IND_2 = uuid("bd17ba04-b76b-4892-a545-b73ba1f74dae")
    /** Notifies when the camera wants the date and time. */
    val CHR_TIME_REQUEST = uuid("f9150137-5d40-4801-a8dc-f7fc5b01da50")
    /** Notifies `01 00` when the camera wants a location. */
    val CHR_LOCATION_REQUEST = uuid("ad06c7b7-f41a-46f4-a29a-712055319122")
    val CHR_STATE_NOT_6 = uuid("e6692c5c-b7cd-44f4-95fc-eda07ce32560")

    // Camera settings service: notifications the secure profile expects us to enable.
    val SVC_SETTINGS = uuid("4e941240-d01d-46b9-a5ea-67636806830b")
    val CHR_SETTINGS_NOTIFY = listOf(
        uuid("bf6dc9cf-3606-4ec9-a4c8-d77576e93ea4"),
        uuid("75823784-fbb7-4b71-abae-cd9a34072e3c"),
        uuid("aab609c4-94dd-4d89-bc60-665d5090b828"),
        uuid("2a125640-706d-4dd1-b420-c0f4ab93c361"),
        uuid("82a9f452-c5ce-4ef5-8203-3fc9a47f8171"),
        uuid("deef7187-3f43-4364-9e22-11a8c8a15951"),
    )
    /** Location sync interval (u16, seconds). Must be subscribed, then written. */
    val CHR_LOCATION_INTERVAL = uuid("c95d91ae-b247-4d6d-8661-7dd5d6a0f85b")

    // Camera control.
    val SVC_CONTROL = uuid("6514eb81-4e8f-458d-aa2a-e691336cdfac")
    val CHR_SHUTTER = uuid("7fcf49c6-4ff0-4777-a03d-1a79166af7a8")
    /** Function launch: u16 code (1 import, 3 in-camera viewing / Wi-Fi import, 4 remote). */
    val CHR_FUNCTION_LAUNCH = uuid("600655e6-3637-42f1-8fb2-44efc5c63b13")

    // Wi-Fi hand-off. The camera's access-point state notifies on the state service; the
    // SSID and passphrase live in the camera-setting service and are read after the AP is up.
    /** Access-point state (same characteristic as CHR_STATE_IND_1). */
    val CHR_AP_STATE = CHR_STATE_IND_1
    val CHR_WIFI_SSID = uuid("bf6dc9cf-3606-4ec9-a4c8-d77576e93ea4")
    val CHR_WIFI_PASSPHRASE = uuid("e809256a-915c-4967-92e8-53b7d4cad213")

    // Date and time.
    val SVC_TIME = uuid("e872b11f-d526-4ae1-9bb4-89a99d48fa59")
    val CHR_DATE_TIME = uuid("b9bfd37f-ccad-4d36-a1ee-018e792b3edf")

    /** UTC time and time zone, 12 bytes, in the time service (see FujiPackets.utcTimeAndZone). */
    val CHR_UTC_TIME_ZONE = uuid("c52edbce-1fe2-4ecc-9483-907e6592be9e")

    /** Subscriptions the X-T50 (firmware 1.32) does not have; failures are expected. */
    val KNOWN_ABSENT_ON_XT50 = setOf(
        uuid("2a125640-706d-4dd1-b420-c0f4ab93c361"),
        uuid("deef7187-3f43-4364-9e22-11a8c8a15951"),
    )

    // Location.
    val SVC_LOCATION = uuid("3b46ec2b-48ba-41fd-b1b8-ed860b60d22b")
    val CHR_LOCATION = uuid("0f36ec14-29e5-411a-a1b6-64ee8383f090")

    // Standard Device Information service.
    val SVC_DEVICE_INFO = uuid("0000180a-0000-1000-8000-00805f9b34fb")
    val CHR_MODEL = uuid("00002a24-0000-1000-8000-00805f9b34fb")
    val CHR_FIRMWARE = uuid("00002a26-0000-1000-8000-00805f9b34fb")

    /** Client Characteristic Configuration descriptor. */
    val DESC_CCC = uuid("00002902-0000-1000-8000-00805f9b34fb")
}
