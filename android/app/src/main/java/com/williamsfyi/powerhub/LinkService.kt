package com.williamsfyi.powerhub

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Keeps the Bluetooth connection while someone is looking (the app on screen, or the watchapp
 * open), raises safety warnings, and — when the watch link is on — stays around quietly so the
 * Pebble can ask for the jump starter's status at any time.
 */
class LinkService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var store: Store
    private lateinit var link: Link
    private var pebble: BroadcastReceiver? = null
    private var watchUntil = 0L
    private var watchTimer: Job? = null
    private var idleTimer: Job? = null
    private var lastDanger: Clamps? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        store = Store.get(this)
        link = Link.get(this)
        Alerts.channels(this)
        goForeground()
        pebble = Pebble.listen(this) { cmd ->
            when (cmd) {
                Pebble.CMD_REFRESH -> watchOpened()
                Pebble.CMD_CLOSED -> { watchUntil = 0; release() }
            }
        }
        scope.launch {
            link.live.collect { r -> if (r != null) onReading(r) }
        }
        scope.launch {
            combine(link.state, link.live, store.settings) { _, _, _ -> }.collect { pushToWatch() }
        }
    }

    private fun goForeground() {
        val n = NotificationCompat.Builder(this, Alerts.CH_LINK)
            .setSmallIcon(R.drawable.ic_bolt)
            .setContentTitle("PowerHub")
            .setContentText("Ready for your watch")
            .setContentIntent(Alerts.open(this))
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        runCatching { ServiceCompat.startForeground(this, 1, n, type) }
            .onFailure { stopSelf() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_UI_ON -> { uiVisible = true; hold() }
            ACTION_UI_OFF -> { uiVisible = false; release() }
            ACTION_STOP_IF_IDLE -> release()
        }
        return START_STICKY
    }

    private fun watchActive() = System.currentTimeMillis() < watchUntil

    private fun watchOpened() {
        // The watch asks again every 30 s while it's open; give it a minute before letting go.
        watchUntil = System.currentTimeMillis() + 70_000
        watchTimer?.cancel()
        watchTimer = scope.launch { delay(71_000); release() }
        pushToWatch()
        hold()
    }

    private fun hold() {
        idleTimer?.cancel()
        if (store.starter.value != null) link.connect()
    }

    /** Lets go of the jump starter shortly after nobody is looking. */
    private fun release() {
        if (uiVisible || watchActive()) return
        idleTimer?.cancel()
        idleTimer = scope.launch {
            delay(20_000)
            if (uiVisible || watchActive()) return@launch
            link.disconnect()
            if (!store.settings.value.watchLink) stopSelf()
        }
    }

    private fun onReading(r: Reading) {
        Alerts.battery(this, r.battery)
        val danger = if (r.isDanger()) r.clamps else null
        if (danger != lastDanger) {
            lastDanger = danger
            if (danger == null) Alerts.clearSafety(this)
            else if (store.settings.value.safetyAlerts && !uiVisible) Alerts.safety(this, r)
        }
    }

    private fun pushToWatch() {
        if (!watchActive()) return
        val s = store.settings.value
        val starter = store.starter.value
        val live = link.live.value
        val last = store.last.value
        val state = when {
            starter == null -> Pebble.State.NO_STARTER
            !Ble.hasPermissions(this) -> Pebble.State.NO_PERMISSION
            !Ble.isOn(this) -> Pebble.State.BT_OFF
            live != null -> Pebble.State.LIVE
            link.state.value == Link.State.LOST -> if (last != null) Pebble.State.LAST else Pebble.State.NOT_FOUND
            else -> Pebble.State.SEARCHING
        }
        val r = live ?: last
        val msg = mutableMapOf<Int, Any>(
            Pebble.K_STATE to state,
            Pebble.K_UNIT to if (s.fahrenheit) 0 else 1,
            Pebble.K_NAME to (starter?.name ?: "PowerHub"),
            Pebble.K_BATTERY to (r?.battery ?: -1),
            Pebble.K_AGE to (r?.let { ((System.currentTimeMillis() - it.at) / 60_000).toInt().coerceAtLeast(0) } ?: 0),
            // Clamp state and temperature only mean something on a live connection.
            Pebble.K_CLAMPS to when {
                live == null -> -3
                !live.plugged -> -2
                else -> live.clamps.code
            },
            Pebble.K_TEMP to when {
                live == null || live.tempC == Int.MIN_VALUE -> -999
                s.fahrenheit -> cToF(live.tempC)
                else -> live.tempC
            },
            Pebble.K_DANGER to if (live?.isDanger() == true) 1 else 0,
        )
        Pebble.send(this, msg)
    }

    override fun onDestroy() {
        pebble?.let { runCatching { unregisterReceiver(it) } }
        link.disconnect()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_UI_ON = "ui_on"
        const val ACTION_UI_OFF = "ui_off"
        const val ACTION_STOP_IF_IDLE = "stop_if_idle"
        @Volatile var uiVisible = false

        fun send(ctx: Context, action: String) {
            if (!Ble.hasPermissions(ctx)) return
            val i = Intent(ctx, LinkService::class.java).setAction(action)
            runCatching { ctx.startForegroundService(i) }
        }

        /** Starts the quiet watch-link service if it should be running. */
        fun ensure(ctx: Context) {
            val s = Store.get(ctx)
            if (s.settings.value.watchLink && s.starter.value != null) send(ctx, ACTION_STOP_IF_IDLE)
        }
    }
}
