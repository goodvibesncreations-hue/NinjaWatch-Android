package com.ninjawatch.app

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
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import org.json.JSONObject
import java.util.UUID

// PI LINK: the NinjaWatch Pi (a Pi Zero 2 W with the SDR stick, pi/ in this
// repo) over Bluetooth LE. It sends text lines: "A *8d...;" an aircraft
// message, "T {...}" an rtl_433 line, "S {...}" its status. They go where the
// stick's own would: aircraft to ModeS, tire sensors to Sdr.rtl433Line.
object PiLink {
    val SERVICE: UUID = UUID.fromString("8f3a0001-6a1d-4c2e-9b7a-6e696e6a6150")
    private val EVENTS: UUID = UUID.fromString("8f3a0002-6a1d-4c2e-9b7a-6e696e6a6150")
    private val COMMANDS: UUID = UUID.fromString("8f3a0003-6a1d-4c2e-9b7a-6e696e6a6150")
    private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    private val main = Handler(Looper.getMainLooper())
    private var ctx: Context? = null
    private var gatt: BluetoothGatt? = null
    private var cmdChar: BluetoothGattCharacteristic? = null
    private var mtu = 23
    private var scanning = false
    private val buf = StringBuilder()

    @Volatile var connected = false; private set
    @Volatile var status = "Off."; private set
    @Volatile var pi: JSONObject? = null; private set      // its last status
    @Volatile var lastHeard = 0L; private set
    @Volatile var planeMsgs = 0; private set
    @Volatile var tireLines = 0; private set
    var onChange: (() -> Unit)? = null

    private fun p() = Engine.prefs()
    val wanted get() = p().getBoolean("pi_on", false)
    val address get() = p().getString("pi_addr", null)

    fun planesLive(): Boolean {
        if (!connected || System.currentTimeMillis() - lastHeard > 60_000) return false
        val s = pi ?: return true
        return s.optString("mode", "BOTH") != "TIRES" && s.optBoolean("ok", true)
    }

    fun setWanted(c: Context, v: Boolean) { p().edit().putBoolean("pi_on", v).apply(); if (v) start(c) else stop() }
    fun forget() { stop(); p().edit().remove("pi_addr").apply(); status = "Forgotten. CONNECT finds a Pi again."; changed() }

    private fun changed() { main.post { onChange?.invoke() } }

    private fun adapter(c: Context) = (c.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    @SuppressLint("MissingPermission")
    fun start(c: Context) {
        ctx = c.applicationContext
        if (!wanted || gatt != null || scanning) return
        val a = adapter(c) ?: run { status = "No Bluetooth on this tablet."; changed(); return }
        if (!a.isEnabled) { status = "Bluetooth is off."; changed(); retry(); return }
        val addr = address
        if (addr != null) { connect(a.getRemoteDevice(addr)); return }
        // Never paired: look for its service for 30 seconds.
        val sc = a.bluetoothLeScanner ?: run { status = "Can't scan for Bluetooth."; changed(); return }
        scanning = true
        status = "Looking for a NinjaWatch Pi... (is it powered on?)"; changed()
        try {
            sc.startScan(listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), finder)
        } catch (e: Exception) { scanning = false; status = "Couldn't scan: ${e.javaClass.simpleName}"; changed(); return }
        main.postDelayed({
            if (scanning) {
                stopScan()
                status = "No NinjaWatch Pi found. Check it's on and the setup finished, then CONNECT again."
                changed(); retry()
            }
        }, 30_000)
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        if (!scanning) return
        scanning = false
        try { ctx?.let { adapter(it)?.bluetoothLeScanner?.stopScan(finder) } } catch (e: Exception) { }
    }

    private val finder = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) {
            if (!scanning) return
            stopScan()
            p().edit().putString("pi_addr", r.device.address).apply()
            main.post { connect(r.device) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun connect(d: BluetoothDevice) {
        val c = ctx ?: return
        status = "Connecting to the Pi..."; changed()
        gatt = try { d.connectGatt(c, false, cb, BluetoothDevice.TRANSPORT_LE) } catch (e: Exception) { null }
        if (gatt == null) { status = "Couldn't connect."; changed(); retry() }
        main.postDelayed({ if (gatt != null && !connected) { status = "The Pi didn't answer: is it in range and powered?"; close(); retry() } }, 25_000)
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        main.removeCallbacksAndMessages(null)
        stopScan(); close()
        status = "Off."; changed()
    }

    @SuppressLint("MissingPermission")
    private fun close() {
        try { gatt?.disconnect(); gatt?.close() } catch (e: Exception) { }
        gatt = null; cmdChar = null; connected = false; mtu = 23
        synchronized(buf) { buf.setLength(0) }
    }

    private fun retry() {
        if (!wanted) return
        main.postDelayed({ ctx?.let { if (wanted && gatt == null && !scanning) start(it) } }, 10_000)
    }

    // Tell the Pi what to listen for: the SDR RADIO page's own choices.
    fun sendSettings() {
        val m = when (Sdr.mode) { Sdr.Mode.PLANES -> "PLANES"; Sdr.Mode.TIRES -> "TIRES"; else -> "BOTH" }
        send("MODE $m\nFREQ ${Sdr.tireMHz}\n")
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun send(text: String) {
        val g = gatt ?: return; val ch = cmdChar ?: return
        val bytes = text.toByteArray()
        val size = maxOf(20, mtu - 3)
        // One write at a time: queue the pieces on the main thread a moment apart.
        var delay = 0L
        var i = 0
        while (i < bytes.size) {
            val piece = bytes.copyOfRange(i, minOf(bytes.size, i + size))
            main.postDelayed({
                try { ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT; ch.value = piece; g.writeCharacteristic(ch) } catch (e: Exception) { }
            }, delay)
            delay += 150; i += size
        }
    }

    private val cb = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, st: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                status = "Connected: setting up..."; changed()
                main.post { try { g.requestMtu(247) } catch (e: Exception) { g.discoverServices() } }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val was = connected
                main.post {
                    if (g == gatt) close()
                    status = if (was) "Lost the Pi: reconnecting..." else "Couldn't connect to the Pi (code $st)."
                    changed(); retry()
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(g: BluetoothGatt, m: Int, st: Int) {
            mtu = if (st == BluetoothGatt.GATT_SUCCESS) m else 23
            main.post { g.discoverServices() }
        }

        @Suppress("DEPRECATION")
        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, st: Int) {
            val svc = g.getService(SERVICE)
            if (svc == null) { status = "That device isn't a NinjaWatch Pi. Tap FORGET PI."; changed(); return }
            val ev = svc.getCharacteristic(EVENTS); cmdChar = svc.getCharacteristic(COMMANDS)
            if (ev == null || cmdChar == null) { status = "The Pi's software is too old: run its install again."; changed(); return }
            g.setCharacteristicNotification(ev, true)
            val d = ev.getDescriptor(CCCD)
            if (d != null) { d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(d) }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, st: Int) {
            connected = true; lastHeard = System.currentTimeMillis()
            status = "Connected to the NinjaWatch Pi."; changed()
            main.postDelayed({ send("MTU $mtu\n"); main.postDelayed({ sendSettings() }, 400) }, 200)
        }

        @Deprecated("Android 12 and older call this one")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            if (ch.uuid == EVENTS) take(ch.value ?: return)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            if (ch.uuid == EVENTS) take(value)
        }
    }

    // Bytes arrive in pieces; lines end with '\n'.
    private fun take(bytes: ByteArray) {
        lastHeard = System.currentTimeMillis()
        val lines = ArrayList<String>()
        synchronized(buf) {
            buf.append(String(bytes, Charsets.UTF_8))
            var nl = buf.indexOf("\n")
            while (nl >= 0) { lines.add(buf.substring(0, nl)); buf.delete(0, nl + 1); nl = buf.indexOf("\n") }
            if (buf.length > 8192) buf.setLength(0)
        }
        for (l in lines) line(l)
    }

    private fun line(l: String) {
        when {
            l.startsWith("A ") -> {
                val hex = l.substring(2).trim().removePrefix("*").removeSuffix(";")
                if (hex.length != 28) return
                val m = IntArray(14)
                for (i in 0 until 14) m[i] = hex.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return
                planeMsgs++
                ModeS.frame(m)
            }
            l.startsWith("T ") -> { tireLines++; Sdr.rtl433Line(l.substring(2)) }
            l.startsWith("S ") -> { pi = try { JSONObject(l.substring(2)) } catch (e: Exception) { pi }; changed() }
        }
    }

    // For the PI LINK page: one line on what the Pi is doing.
    fun describe(): String {
        val s = pi ?: return ""
        val tuned = when (s.optString("tuned")) { "PLANES" -> "listening for planes"; "TIRES" -> "listening for tire sensors on ${s.optDouble("freq")} MHz"; else -> "starting" }
        val up = s.optLong("up") / 60
        return (if (s.optBoolean("ok", true)) tuned.replaceFirstChar { it.uppercase() } else "SDR: " + s.optString("why")) +
            "\nMode ${s.optString("mode")} · Pi ${if (s.isNull("temp")) "?" else s.optInt("temp").toString() + "°C"}" +
            (if (s.optBoolean("lowv", false)) " · ⚠ LOW POWER: use a stronger supply" else "") +
            " · ${s.optLong("freeMB") / 1024} GB free · up ${up / 60}h ${up % 60}m" +
            "\nSince the Pi started: ${s.optInt("planes")} plane messages · ${s.optInt("tires")} tire sensors · ${s.optInt("other")} other 315/433 devices"
    }
}
