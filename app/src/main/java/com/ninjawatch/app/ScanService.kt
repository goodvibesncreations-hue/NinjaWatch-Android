package com.ninjawatch.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator

// The scanner: Bluetooth LE all the time, classic Bluetooth and WiFi in turns,
// the tablet's location for "following you", and the sky feed. A foreground
// service, so it keeps going with the app in the background.
class ScanService : Service() {
    companion object {
        const val CH_RUN = "running"
        const val CH_ALERT = "alerts"
        const val NOTE_RUN = 1
        var instance: ScanService? = null

        fun has(ctx: Context, p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

        fun start(ctx: Context) {
            val i = Intent(ctx, ScanService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, ScanService::class.java)) }
    }

    private val main = Handler(Looper.getMainLooper())
    private var bt: BluetoothAdapter? = null
    private var wifi: WifiManager? = null
    private var locMgr: LocationManager? = null
    private var bleOn = false
    private var extended = true
    private var bleStartedAt = 0L
    private var receiversOn = false
    private var noteId = 100
    private val alertListener: (AlertEvent) -> Unit = { e -> notifyAlert(e.head, e.sub, e.det.type.color); Squad.forward(e) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        Engine.init(this)
        Wardrive.init(this)
        Squad.init(this)
        Cams.init(this)
        Tail.init(this)
        Trail.init(this)
        channels()
        bt = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        locMgr = getSystemService(Context.LOCATION_SERVICE) as LocationManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = runningNote()
        if (Build.VERSION.SDK_INT >= 29) {
            var type = 0
            if (has(this, Manifest.permission.ACCESS_FINE_LOCATION)) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            if (Build.VERSION.SDK_INT < 31 || has(this, Manifest.permission.BLUETOOTH_SCAN) || has(this, Manifest.permission.BLUETOOTH_CONNECT))
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            try { startForeground(NOTE_RUN, n, type) } catch (e: Exception) {
                try { startForeground(NOTE_RUN, n) } catch (e2: Exception) { stopSelf(); return START_NOT_STICKY }
            }
        } else startForeground(NOTE_RUN, n)
        begin()
        return START_STICKY
    }

    override fun onDestroy() {
        end()
        instance = null
        super.onDestroy()
    }

    private fun begin() {
        if (Engine.scanning) return
        Engine.scanning = true
        Engine.addAlertListener(alertListener)
        startBle()
        startReceivers()
        Locator.start(this)
        main.post(cycle)
        Squad.onMessage = { from, text -> notifyAlert("💬 $from", text, 0xFF01CDFE.toInt()) }
        Squad.start()
        PiLink.start(this)
        Tail.onAlert = { h, sub ->
            notifyAlert("👣 $h", sub, 0xFFFF71CE.toInt())
            if (Squad.on && Squad.sendAlerts) Squad.send("TAIL " + sub, log = false)
        }
        Cams.onWarn = { h, sub ->
            notifyAlert("📷 $h", sub, 0xFFFF2A6D.toInt())
            if (Squad.on && Squad.sendAlerts) Squad.send("CAMERA AHEAD " + sub, log = false)
        }
        if (Engine.prefs().getBoolean("sky_alerts", true)) {
            Sky.onAlert = { h, s -> main.post { notifyAlert("✈ $h", s, 0xFFFFA500.toInt()); Squad.forwardSky(h) } }
            Sky.start()
        }
        Engine.changed()
    }

    private fun end() {
        Engine.scanning = false
        Engine.removeAlertListener(alertListener)
        main.removeCallbacks(cycle)
        stopBle()
        if (receiversOn) { try { unregisterReceiver(receiver) } catch (e: Exception) { } ; receiversOn = false }
        Locator.stop()
        PiLink.stop(); Squad.stop(); Squad.onMessage = null; Cams.onWarn = null; Tail.onAlert = null
        Tail.save(); Trail.save()
        Sky.stop(); Sky.onAlert = null
        Engine.changed()
    }

    // ---- Bluetooth LE ------------------------------------------------------------
    private val bleCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, r: ScanResult) { handleBle(r) }
        override fun onBatchScanResults(results: MutableList<ScanResult>) { for (r in results) handleBle(r) }
        override fun onScanFailed(errorCode: Int) {
            bleOn = false
            Engine.bleState = "failed (code $errorCode)" + if (extended) ", retrying in basic mode" else ""
            // Some tablets' radios refuse the extended-advert scan: fall back.
            extended = false
            main.postDelayed({ startBle() }, 3_000)
        }
    }

    private fun handleBle(r: ScanResult) {
        Engine.scansBle++
        val raw = r.scanRecord?.bytes ?: return
        // A NinjaWatch board (or another tablet) in the squad: not a detection.
        if (Squad.onAdvert(r.device.address, raw, r.rssi)) { Engine.heard(r.device.address, "", r.rssi, "NinjaWatch", "BLE", false); return }
        val m = Sig.matchBle(raw)
        val u = Sig.uuids16(raw)
        val what = m?.let { it.type.label + " " + it.vendor }
            ?: if (u.isNotEmpty()) u.joinToString(" ") { String.format("%04X", it) } else ""
        val nm = Sig.name(raw)
        Engine.heard(r.device.address, nm, r.rssi, what, "BLE", m != null)
        Wardrive.record(r.device.address, nm, "Misc [LE]", 0, r.rssi, "BLE")
        if (m != null) Engine.report(r.device.address, "BLE", m, r.rssi)
    }

    private var saverOn = false

    @SuppressLint("MissingPermission")
    private fun startBle() {
        if (bleOn) return
        val a = bt ?: run { Engine.bleState = "no Bluetooth on this device"; return }
        if (!a.isEnabled) { Engine.bleState = "Bluetooth is off"; return }
        if (Build.VERSION.SDK_INT >= 31 && !has(this, Manifest.permission.BLUETOOTH_SCAN)) { Engine.bleState = "no Nearby devices permission"; return }
        val s = a.bluetoothLeScanner ?: run { Engine.bleState = "scanner not ready"; return }
        val b = ScanSettings.Builder().setScanMode(if (saverOn) ScanSettings.SCAN_MODE_BALANCED else ScanSettings.SCAN_MODE_LOW_LATENCY)
        // Extended adverts and the long-range PHY where the radio has them: Remote ID
        // drones broadcast on both.
        if (extended && a.isLeExtendedAdvertisingSupported) b.setLegacy(false).setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
        try {
            s.startScan(null, b.build(), bleCallback); bleOn = true; bleStartedAt = System.currentTimeMillis()
            Engine.bleState = if (extended && a.isLeExtendedAdvertisingSupported) "scanning (extended)" else "scanning"
        } catch (e: Exception) { Engine.bleState = "could not start: ${e.javaClass.simpleName}" }
    }

    @SuppressLint("MissingPermission")
    private fun stopBle() {
        if (!bleOn) return
        try { bt?.bluetoothLeScanner?.stopScan(bleCallback) } catch (e: Exception) { }
        bleOn = false
    }

    // ---- classic Bluetooth and WiFi, in turns ------------------------------------
    private var tickN = 0
    private val cycle = object : Runnable {
        @SuppressLint("MissingPermission")
        override fun run() {
            if (!Engine.scanning) return
            tickN++
            // Battery saver: switch the Bluetooth scan's pace when it changes.
            val sv = Power.saving()
            if (sv != saverOn) { saverOn = sv; if (bleOn) { stopBle(); startBle() } }
            if (!bleOn) startBle()
            // Some radios accept the extended scan and then report nothing: after
            // 20 silent seconds, start again in basic mode.
            if (bleOn && extended && Engine.scansBle == 0L && System.currentTimeMillis() - bleStartedAt > 20_000) {
                stopBle(); extended = false; startBle()
            }
            // WiFi: Android lets an app scan four times in two minutes, so every
            // 30 seconds -- faster with scan throttling off in Developer options.
            if ((if (saverOn) tickN % 12 == 1 else (tickN % 3 == 1 || !throttled())) && has(this@ScanService, Manifest.permission.ACCESS_FINE_LOCATION)) {
                wifiScanNow()
            }
            // Classic discovery for skimmers once a minute; it pauses BLE results
            // for about twelve seconds while it runs.
            if (if (saverOn) tickN % 30 == 3 else tickN % 6 == 3) {
                val a = bt
                if (a != null && a.isEnabled && (Build.VERSION.SDK_INT < 31 || has(this@ScanService, Manifest.permission.BLUETOOTH_SCAN))) {
                    try { if (!a.isDiscovering) a.startDiscovery() } catch (e: Exception) { }
                }
            }
            main.postDelayed(this, 10_000)
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val d = deviceOf(i)
                    val name = i.getStringExtra(BluetoothDevice.EXTRA_NAME)
                    val rssi = i.getShortExtra(BluetoothDevice.EXTRA_RSSI, (-100).toShort()).toInt()
                    if (d != null) {
                        val m = Sig.matchClassic(name, d.address)
                        Engine.heard(d.address, name ?: "", rssi, m?.let { it.type.label + " " + it.vendor } ?: "Classic BT", "BT", m != null)
                        Wardrive.record(d.address, name ?: "", "Misc [BT]", 0, rssi, "BT")
                        m?.let { Engine.report(d.address, "BT", it, rssi) }
                    }
                }
                WifiManager.SCAN_RESULTS_AVAILABLE_ACTION -> wifiResults()
                BluetoothAdapter.ACTION_STATE_CHANGED -> { stopBle(); main.postDelayed({ startBle() }, 1500) }
            }
        }
    }

    // Developer options > Wi-Fi scan throttling. Off: a scan every 10 seconds.
    private fun throttled(): Boolean = try {
        android.provider.Settings.Global.getInt(contentResolver, "wifi_scan_throttle_enabled", 1) != 0
    } catch (e: Exception) { true }

    @Suppress("DEPRECATION")
    private fun deviceOf(i: Intent): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        else i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)

    @Suppress("DEPRECATION")
    private fun wifiScanNow() { try { wifi?.startScan(); Engine.lastWifiScan = System.currentTimeMillis() } catch (e: Exception) { } }

    private fun startReceivers() {
        if (receiversOn) return
        val f = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, f, Context.RECEIVER_EXPORTED) else registerReceiver(receiver, f)
        receiversOn = true
    }

    @Suppress("DEPRECATION")
    private fun ssidOf(r: android.net.wifi.ScanResult): String = (r.SSID ?: "").trim('"')

    private fun security(caps: String): String = when {
        "SAE" in caps -> "WPA3"; "OWE" in caps -> "OWE"; "WPA2" in caps || "RSN" in caps -> "WPA2"
        "WPA" in caps -> "WPA"; "WEP" in caps -> "WEP"; else -> "OPEN"
    }

    @SuppressLint("MissingPermission")
    private fun wifiResults() {
        val results = try { wifi?.scanResults } catch (e: Exception) { null } ?: return
        Engine.scansWifi++
        Engine.wifiCount = results.size
        val words = Engine.myWords.map { it.lowercase() }
        val bySsid = HashMap<String, HashSet<String>>()
        for (r in results) {
            val ssid = ssidOf(r)
            val bssid = (r.BSSID ?: continue).uppercase()
            val sec = security(r.capabilities ?: "")
            if (ssid.isNotEmpty()) bySsid.getOrPut(ssid) { HashSet() }.add(sec)
            Wardrive.record(bssid, ssid, r.capabilities ?: "", r.frequency, r.level, "WIFI")
            val wm = Sig.matchWifi(bssid, ssid)
            Engine.heard(bssid, ssid, r.level, wm?.let { it.type.label + " " + it.vendor } ?: "WiFi $sec", "WIFI", wm != null)
            var matched = false
            // Remote ID and Pwnagotchi ride in the beacon's own elements.
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    val info = RemoteId.Info()
                    var drone = false
                    for (ie in r.informationElements) {
                        val buf = ie.bytes
                        val body = ByteArray(buf.remaining()); buf.get(body)
                        if (RemoteId.mergeBeaconElement(ie.id, body, info)) drone = true
                        if (ie.id == 222 && body.isNotEmpty() && body[0] == '{'.code.toByte()) {
                            val js = String(body, Charsets.UTF_8)
                            val nm = Regex("\"name\"\\s*:\\s*\"([^\"]{1,32})\"").find(js)?.groupValues?.get(1) ?: "pwnagotchi"
                            Engine.report(bssid, "WIFI", Match(DType.HACKER, "Pwnagotchi", Conf.HIGH, nm), r.level); matched = true
                        }
                    }
                    if (drone) {
                        Engine.report(bssid, "WIFI", Match(DType.DRONE, "DroneID", Conf.MED, if (info.serial.isNotEmpty()) info.serial else ssid, drone = info), r.level)
                        matched = true
                    }
                } catch (e: Exception) { }
            }
            if (!matched) Sig.matchWifi(bssid, ssid)?.let { Engine.report(bssid, "WIFI", it, r.level); matched = true }
            if (!matched && ssid.isNotEmpty() && words.any { ssid.lowercase().contains(it) })
                Engine.report(bssid, "WIFI", Match(DType.MINE, "My alert", Conf.HIGH, ssid), r.level)
        }
        // One name, two kinds of security: a possible fake access point.
        for ((ssid, secs) in bySsid) {
            if (secs.size > 1 && ("OPEN" in secs || "WEP" in secs))
                Engine.report("twin:$ssid", "WIFI", Match(DType.EVILTWIN, secs.sorted().joinToString("/"), Conf.HIGH, ssid), -60)
        }
        Engine.changed()
    }

    // ---- notifications -------------------------------------------------------------
    private fun channels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_RUN, "Scanning", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_ALERT, "Alerts", NotificationManager.IMPORTANCE_HIGH).apply {
            enableVibration(true)
        })
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun runningNote(): Notification = Notification.Builder(this, CH_RUN)
        .setSmallIcon(R.drawable.ic_stat)
        .setContentTitle("NinjaWatch is on guard")
        .setContentText("Scanning Bluetooth and WiFi around you")
        .setContentIntent(openApp())
        .setOngoing(true)
        .build()

    private fun notifyAlert(head: String, sub: String, color: Int) {
        if (Build.VERSION.SDK_INT >= 33 && !has(this, Manifest.permission.POST_NOTIFICATIONS)) return
        val n = Notification.Builder(this, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(head)
            .setContentText(sub)
            .setColor(color)
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(noteId++, n)
        if (noteId > 400) noteId = 100
        if (Engine.vibrate) {
            val v = getSystemService(Vibrator::class.java)
            try { v?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 120, 80, 120), -1)) } catch (e: Exception) { }
        }
    }
}
