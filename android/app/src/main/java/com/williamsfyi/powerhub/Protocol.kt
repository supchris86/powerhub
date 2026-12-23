package com.williamsfyi.powerhub

import java.util.UUID

/**
 * What the Duracell / PowerHub jump starters say over Bluetooth LE.
 *
 * Worked out for compatibility with the user's own jump starter, from how the original
 * PowerHub app (com.guarana.powerhub 1.0.3) talks to it:
 *  - Advertises manufacturer ID 1978 (0x07BA); byte 6 of that data is the battery %.
 *  - Nordic-UART-style service 6e400001-b5a3-f393-e0a9-d40124dc5631 with a notify
 *    characteristic 6e400003-… that streams the live state:
 *      [4] clamp cable plugged in (1 = yes)  [5] clamp status  [6] battery %  [9] cell temperature
 *  - Standard Device Information service: model (0x2A24), hardware (0x2A27), firmware (0x2A28).
 * Nothing is ever written to the jump starter; it only reports.
 */
object Protocol {
    const val MANUFACTURER_ID = 1978
    val SERVICE: UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-d40124dc5631")
    val NOTIFY: UUID = UUID.fromString("6e400003-b5a3-f393-e0a9-d40124dc5631")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    val DEVICE_INFO: UUID = sig(0x180A)
    val MODEL: UUID = sig(0x2A24)
    val HARDWARE: UUID = sig(0x2A27)
    val FIRMWARE: UUID = sig(0x2A28)

    private fun sig(short: Int): UUID =
        UUID.fromString(String.format("%08x-0000-1000-8000-00805f9b34fb", short))

    /** Battery % from an advertisement's manufacturer data, or null. */
    fun advertisedBattery(data: ByteArray?): Int? =
        data?.takeIf { it.size > 6 }?.let { (it[6].toInt() and 0xFF).takeIf { b -> b in 0..100 } }

    fun parse(value: ByteArray?): Reading? {
        if (value == null || value.size <= 9) return null
        return Reading(
            plugged = value[4].toInt() == 1,
            clamps = Clamps.of(value[5].toInt()),
            battery = (value[6].toInt() and 0xFF).coerceIn(0, 100),
            tempC = value[9].toInt(), // signed byte, °C
            at = System.currentTimeMillis(),
        )
    }
}

data class Reading(
    val plugged: Boolean,
    val clamps: Clamps,
    val battery: Int,
    val tempC: Int,
    val at: Long,
)

enum class Clamps(val code: Int, val title: String, val advice: String, val danger: Boolean) {
    NOT_CONNECTED(0, "Clamps not on a battery", "Clamp red to + and black to − or bare metal.", false),
    CONNECTED(1, "Ready to jump", "Clamps are on correctly. Start the vehicle.", false),
    REVERSED(2, "Clamps reversed", "Take the clamps off and swap them: red to +, black to −.", true),
    SHORT(3, "Short circuit", "Take the clamps off and make sure they aren't touching each other.", true),
    LOW_VOLTAGE(4, "Low jump starter battery", "Recharge the jump starter fully before jumping.", true),
    CHARGE_BACK(5, "Charging back", "The vehicle is feeding the jump starter. Remove the clamps once it's started.", false),
    OVER_TEMP(6, "Too hot", "Let the jump starter cool down before trying again.", true),
    UNKNOWN(-1, "Unknown status", "Check the jump starter's lights.", false);

    companion object {
        fun of(code: Int) = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

fun Reading.headline(): String = if (!plugged) "Clamp cable unplugged" else clamps.title
fun Reading.detail(): String =
    if (!plugged) "Plug the clamp cable into the jump starter to start." else clamps.advice
fun Reading.isDanger(): Boolean = plugged && clamps.danger

fun cToF(c: Int): Int = Math.round(c * 9f / 5f + 32f)
