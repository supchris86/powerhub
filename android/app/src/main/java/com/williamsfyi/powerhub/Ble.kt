package com.williamsfyi.powerhub

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first

object Ble {
    fun permissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= 31 -> arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    fun hasPermissions(ctx: Context) = permissions().all {
        ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    fun adapter(ctx: Context) = ctx.getSystemService(BluetoothManager::class.java)?.adapter
    fun isOn(ctx: Context) = adapter(ctx)?.isEnabled == true

    data class Found(val address: String, val name: String, val battery: Int?, val device: BluetoothDevice? = null, val connectable: Boolean = true)

    /**
     * Scans for jump starters for [millis] and calls [onFound] for each sighting (repeats included,
     * so callers can keep the battery fresh). Returns when the time is up or the scan fails.
     */
    @SuppressLint("MissingPermission")
    suspend fun scan(ctx: Context, millis: Long, lowPower: Boolean = false, onFound: (Found) -> Unit) {
        if (!hasPermissions(ctx) || !isOn(ctx)) return
        val scanner = adapter(ctx)?.bluetoothLeScanner ?: return
        val filters = listOf(
            ScanFilter.Builder().setManufacturerData(Protocol.MANUFACTURER_ID, ByteArray(0)).build(),
            ScanFilter.Builder().setServiceUuid(ParcelUuid(Protocol.SERVICE)).build(),
        )
        val settings = ScanSettings.Builder()
            .setScanMode(if (lowPower) ScanSettings.SCAN_MODE_BALANCED else ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, r: ScanResult) {
                val data = r.scanRecord?.getManufacturerSpecificData(Protocol.MANUFACTURER_ID)
                val name = r.scanRecord?.deviceName ?: runCatching { r.device.name }.getOrNull() ?: "Jump starter"
                onFound(Found(r.device.address, name, Protocol.advertisedBattery(data), r.device, r.isConnectable))
            }
        }
        try {
            scanner.startScan(filters, settings, cb)
            delay(millis)
        } finally {
            runCatching { scanner.stopScan(cb) }
        }
    }
}

/** The one live connection to the saved jump starter. */
@SuppressLint("MissingPermission")
class Link private constructor(private val ctx: Context) {
    enum class State { IDLE, SEARCHING, CONNECTING, CONNECTED, LOST }

    private val store = Store.get(ctx)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _state = MutableStateFlow(State.IDLE)
    val state: StateFlow<State> = _state
    private val _live = MutableStateFlow<Reading?>(null)
    /** Readings from this connection only (null until the first one arrives). */
    val live: StateFlow<Reading?> = _live
    private val _problem = MutableStateFlow<String?>(null)
    /** Why the last attempt failed, in plain words (shown under the gauge). */
    val problem: StateFlow<String?> = _problem
    private val _seenAt = MutableStateFlow(0L)
    /** When the jump starter's advertisement was last heard while trying to connect. */
    val seenAt: StateFlow<Long> = _seenAt

    private var gatt: BluetoothGatt? = null
    private var job: Job? = null
    private var wanted = false
    private var lastBytes: ByteArray? = null
    private var attempt = 0
    private var gotServices = false
    private var startedAt = 0L
    /** True from the start of an attempt until it has connected or given up. */
    private var busy = false
    private var how = ""

    fun connect() {
        val s = store.starter.value ?: return
        wanted = true
        if (busy || gatt != null || job?.isActive == true || !Ble.hasPermissions(ctx) || !Ble.isOn(ctx)) return
        busy = true
        job = scope.launch {
            // Find it first: connecting to a device the phone has just heard is far more reliable
            // (Android then knows its address type), and the advertisement keeps the battery fresh.
            _state.value = State.SEARCHING
            var dev: BluetoothDevice? = null
            var connectable = true
            // Stop listening the moment we hear it, and connect straight away while it's advertising.
            val heard = kotlinx.coroutines.CompletableDeferred<Unit>()
            val listen = launch {
                Ble.scan(ctx, 12_000) { f ->
                    if (f.address.equals(s.address, true)) {
                        _seenAt.value = System.currentTimeMillis()
                        f.battery?.let { b -> if (_live.value == null) store.recordBattery(b) }
                        if (dev == null) { dev = f.device; connectable = f.connectable }
                        heard.complete(Unit)
                    }
                }
                heard.complete(Unit)
            }
            heard.await()
            listen.cancel()
            delay(300) // let the radio finish stopping the scan
            if (!wanted) { busy = false; return@launch }
            val d = dev
            if (d == null) {
                _problem.value = "Not heard nearby. Press its power button so the lights come on."
                settle(State.LOST)
                retryLater()
                return@launch
            }
            if (!connectable) _problem.value = "It's advertising as not connectable right now. Press its power button."
            attempt = 0
            open(d)
        }
    }

    private fun open(d: BluetoothDevice) {
        attempt++
        gotServices = false
        startedAt = System.currentTimeMillis()
        _state.value = State.CONNECTING
        // Vary the approach from try to try, so one of them suits this phone:
        //  1, 3: the device we just heard, LE transport, 1M PHY (what the original app's library does)
        //  2, 4: the saved address looked up directly, plain LE connect
        //  5+:   let Android connect at the next advertisement (autoConnect)
        val auto = attempt >= 5
        val direct = attempt % 2 == 0
        val target = if (direct) Ble.adapter(ctx)?.getRemoteDevice(d.address) ?: d else d
        how = when { auto -> "auto"; direct -> "direct"; else -> "scanned" }
        gatt = if (direct) target.connectGatt(ctx, auto, callback, BluetoothDevice.TRANSPORT_LE)
               else target.connectGatt(ctx, auto, callback, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK)
        if (auto) scope.launch {
            delay(20_000)
            if (wanted && !gotServices && gatt != null && _state.value == State.CONNECTING) {
                gatt?.let { runCatching { it.disconnect() }; runCatching { it.close() } }
                gatt = null
                _problem.value = "Heard it nearby but it didn't accept a connection. Retrying…"
                settle(State.LOST)
                retryLater()
            }
        }
    }

    fun disconnect() {
        wanted = false
        job?.cancel()
        gatt?.let { g -> runCatching { g.disconnect() }; runCatching { g.close() } }
        gatt = null
        lastBytes = null
        _live.value = null
        settle(State.IDLE)
    }

    private fun settle(st: State) { busy = false; _state.value = st }

    private fun retryLater() {
        job?.cancel()
        job = scope.launch {
            delay(6_000)
            if (wanted && gatt == null) { job = null; connect() }
        }
    }

    // GATT work has to happen one step at a time; this is the order after services are found.
    private val steps = ArrayDeque<(BluetoothGatt) -> Unit>()
    private fun next(g: BluetoothGatt) { steps.removeFirstOrNull()?.invoke(g) }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            scope.launch {
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    _problem.value = null
                    // Some phones drop service discovery that starts the instant the link comes up.
                    delay(600)
                    if (!g.discoverServices()) _problem.value = "Couldn't ask it for its services."
                    return@launch
                }
                if (status != BluetoothGatt.GATT_SUCCESS) refresh(g)
                runCatching { g.close() }
                if (gatt === g) gatt = null
                _live.value = null
                lastBytes = null
                if (!wanted) { settle(State.IDLE); return@launch }
                val dev = g.device
                val secs = (System.currentTimeMillis() - startedAt) / 1000
                if (!gotServices && attempt < 6) {
                    // Status 133 and friends are usually a busy radio; try again quickly, like the original app.
                    _problem.value = if (dev.bondState != BluetoothDevice.BOND_BONDED && status == 133) "Not accepted yet. Hold the Bluetooth button on the jump starter for 3 seconds until the blue light blinks."
                        else "Connecting… (try ${attempt + 1}; last one ($how) failed with code $status after ${secs}s)"
                    delay(if (status == 133) 1_000L else 400L * attempt)
                    if (wanted && gatt == null) open(dev)
                    return@launch
                }
                _problem.value = if (gotServices) "Connection dropped (code $status). Reconnecting…"
                    else if (dev.bondState != BluetoothDevice.BOND_BONDED) "It isn't accepting this phone yet. Hold the Bluetooth button on the jump starter for 3 seconds until the blue light blinks."
                    else "Heard it nearby but couldn't connect (code $status after ${secs}s, $attempt tries). Retrying…"
                settle(State.LOST)
                retryLater()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            scope.launch {
                gotServices = true
                // Pair, like the original app, so the jump starter remembers this phone and accepts it
                // next time without pairing mode. Android may ask once to confirm.
                if (g.device.bondState == BluetoothDevice.BOND_NONE) runCatching { g.device.createBond() }
                val info = g.getService(Protocol.DEVICE_INFO)
                val main = g.getService(Protocol.SERVICE)?.getCharacteristic(Protocol.NOTIFY)
                if (main == null) {
                    val ids = g.services.joinToString { it.uuid.toString().take(8) }
                    _problem.value = "Connected, but it doesn't have the PowerHub status service (found: ${ids.ifBlank { "none" }})."
                    settle(State.LOST)
                    return@launch
                }
                steps.clear()
                listOf(Protocol.MODEL, Protocol.HARDWARE, Protocol.FIRMWARE).forEach { id ->
                    info?.getCharacteristic(id)?.let { c -> steps.addLast { it.readCharacteristic(c) } }
                }
                steps.addLast { gg ->
                    gg.setCharacteristicNotification(main, true)
                    val d = main.getDescriptor(Protocol.CCCD)
                    if (d == null) next(gg) else writeDescriptor(gg, d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                }
                settle(State.CONNECTED)
                next(g)
            }
        }

        @Deprecated("Android 12 and older")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            @Suppress("DEPRECATION") onRead(g, c, c.value ?: ByteArray(0))
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) =
            onRead(g, c, value)

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            scope.launch {
                if (status != BluetoothGatt.GATT_SUCCESS) _problem.value = "Connected, but it refused live updates (code $status)."
                next(g)
            }
        }

        @Deprecated("Android 12 and older")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION") onNotify(c.value)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) =
            onNotify(value)
    }

    private fun onRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
        val text = value.toString(Charsets.UTF_8).trim { it <= ' ' || it == '\u0000' }
        scope.launch {
            store.starter.value?.let { s ->
                val upd = when (c.uuid) {
                    Protocol.MODEL -> s.copy(model = text)
                    Protocol.HARDWARE -> s.copy(hardware = text)
                    Protocol.FIRMWARE -> s.copy(firmware = text)
                    else -> s
                }
                if (upd != s) store.saveStarter(upd)
            }
            next(g)
        }
    }

    private fun onNotify(value: ByteArray?) {
        if (value == null || value.contentEquals(lastBytes)) return
        lastBytes = value.copyOf()
        val r = Protocol.parse(value)
        scope.launch {
            if (r == null) {
                _problem.value = "Connected, but its status message was ${value.size} bytes; expected 10 or more."
                return@launch
            }
            _problem.value = null
            _live.value = r
            store.record(r)
        }
    }

    /** Android's hidden cache refresh; clears a stale copy of the device's services. */
    private fun refresh(g: BluetoothGatt) {
        runCatching { g.javaClass.getMethod("refresh").invoke(g) }
    }

    @Suppress("DEPRECATION")
    private fun writeDescriptor(g: BluetoothGatt, d: BluetoothGattDescriptor, v: ByteArray) {
        if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, v)
        else { d.value = v; g.writeDescriptor(d) }
    }

    companion object {
        @Volatile private var instance: Link? = null
        fun get(ctx: Context): Link =
            instance ?: synchronized(this) { instance ?: Link(ctx.applicationContext).also { instance = it } }
    }
}

/** Suspends until [flow] has a non-null value, or [millis] passes. */
suspend fun <T> awaitValue(flow: StateFlow<T?>, millis: Long): T? =
    kotlinx.coroutines.withTimeoutOrNull(millis) { flow.first { it != null } } ?: flow.value
