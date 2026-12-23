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

    data class Found(val address: String, val name: String, val battery: Int?)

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
                onFound(Found(r.device.address, name, Protocol.advertisedBattery(data)))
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
    enum class State { IDLE, CONNECTING, CONNECTED, LOST }

    private val store = Store.get(ctx)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _state = MutableStateFlow(State.IDLE)
    val state: StateFlow<State> = _state
    private val _live = MutableStateFlow<Reading?>(null)
    /** Readings from this connection only (null until the first one arrives). */
    val live: StateFlow<Reading?> = _live

    private var gatt: BluetoothGatt? = null
    private var retry: Job? = null
    private var wanted = false
    private var lastBytes: ByteArray? = null

    fun connect() {
        val s = store.starter.value ?: return
        wanted = true
        if (gatt != null || !Ble.hasPermissions(ctx) || !Ble.isOn(ctx)) return
        val dev: BluetoothDevice = Ble.adapter(ctx)?.getRemoteDevice(s.address) ?: return
        _state.value = State.CONNECTING
        gatt = dev.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE)
    }

    fun disconnect() {
        wanted = false
        retry?.cancel()
        gatt?.let { runCatching { it.disconnect(); it.close() } }
        gatt = null
        lastBytes = null
        _live.value = null
        _state.value = State.IDLE
    }

    private fun scheduleRetry() {
        retry?.cancel()
        retry = scope.launch {
            delay(8_000)
            if (wanted && gatt == null) connect()
        }
    }

    // GATT work has to happen one step at a time; this is the order after services are found.
    private val steps = ArrayDeque<(BluetoothGatt) -> Unit>()
    private fun next(g: BluetoothGatt) { steps.removeFirstOrNull()?.invoke(g) }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            scope.launch {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    g.discoverServices()
                } else {
                    runCatching { g.close() }
                    if (gatt === g) gatt = null
                    _live.value = null
                    lastBytes = null
                    _state.value = if (wanted) State.LOST else State.IDLE
                    if (wanted) scheduleRetry()
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            scope.launch {
                val info = g.getService(Protocol.DEVICE_INFO)
                val main = g.getService(Protocol.SERVICE)?.getCharacteristic(Protocol.NOTIFY)
                if (main == null) { _state.value = State.LOST; g.disconnect(); return@launch }
                steps.clear()
                listOf(Protocol.MODEL, Protocol.HARDWARE, Protocol.FIRMWARE).forEach { id ->
                    info?.getCharacteristic(id)?.let { c -> steps.addLast { it.readCharacteristic(c) } }
                }
                steps.addLast { gg ->
                    gg.setCharacteristicNotification(main, true)
                    val d = main.getDescriptor(Protocol.CCCD)
                    if (d == null) next(gg) else writeDescriptor(gg, d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                }
                _state.value = State.CONNECTED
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
            scope.launch { next(g) }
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
        val r = Protocol.parse(value) ?: return
        scope.launch {
            _live.value = r
            store.record(r)
        }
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
