package com.williamsfyi.powerhub

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Talks to the PowerHub watchapp through the Pebble phone app, using classic PebbleKit's
 * broadcast intents (the Core Devices Pebble app still supports them; it asks once to allow
 * PowerHub under Watch app permissions).
 *
 * Keys must match watch/package.json.
 */
object Pebble {
    val APP: UUID = UUID.fromString("dc389a53-4a2a-4e37-8c08-4b7f03c673d4")

    const val K_CMD = 0        // watch → phone: 1 refresh, 2 closed
    const val K_STATE = 1      // phone → watch: see State
    const val K_BATTERY = 2    // 0–100, -1 unknown
    const val K_CLAMPS = 3     // Clamps.code, or -2 when the clamp cable is unplugged
    const val K_TEMP = 4       // in the chosen unit; -999 unknown
    const val K_UNIT = 5       // 0 °F, 1 °C
    const val K_NAME = 6
    const val K_AGE = 7        // minutes since the reading
    const val K_DANGER = 8     // 1 when the watch should buzz

    const val CMD_REFRESH = 1
    const val CMD_CLOSED = 2

    object State {
        const val SEARCHING = 0
        const val LIVE = 1
        const val LAST = 2       // showing an older reading
        const val NOT_FOUND = 3
        const val BT_OFF = 4
        const val NO_STARTER = 5
        const val NO_PERMISSION = 6
    }

    private const val SEND = "com.getpebble.action.app.SEND"
    private const val RECEIVE = "com.getpebble.action.app.RECEIVE"
    private const val ACK = "com.getpebble.action.app.ACK"
    private var tx = 0

    fun send(ctx: Context, values: Map<Int, Any>) {
        val arr = JSONArray()
        values.forEach { (k, v) ->
            arr.put(JSONObject().apply {
                put("key", k)
                when (v) {
                    is String -> { put("type", "string"); put("length", 0); put("value", v.take(40)) }
                    else -> { put("type", "int"); put("length", 4); put("value", (v as Number).toInt()) }
                }
            })
        }
        tx = (tx + 1) % 255
        ctx.sendBroadcast(Intent(SEND).apply {
            putExtra("uuid", APP)
            putExtra("transaction_id", tx)
            putExtra("msg_data", arr.toString())
        })
    }

    /** Registers for messages from the PowerHub watchapp; returns the receiver to unregister. */
    fun listen(ctx: Context, onCommand: (Int) -> Unit): BroadcastReceiver {
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                @Suppress("DEPRECATION")
                val uuid = i.getSerializableExtra("uuid") as? UUID ?: return
                if (uuid != APP) return
                c.sendBroadcast(Intent(ACK).putExtra("transaction_id", i.getIntExtra("transaction_id", 0)))
                val arr = runCatching { JSONArray(i.getStringExtra("msg_data") ?: "[]") }.getOrNull() ?: return
                for (n in 0 until arr.length()) {
                    val o = arr.getJSONObject(n)
                    if (o.getInt("key") == K_CMD) onCommand(o.optInt("value"))
                }
            }
        }
        val f = IntentFilter(RECEIVE)
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(r, f, Context.RECEIVER_EXPORTED)
        else ctx.registerReceiver(r, f)
        return r
    }
}
