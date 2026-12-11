package com.ninjawatch.app

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout

// What stands between the app and a working scan, each with a way to fix it.
// Android hides every Bluetooth and WiFi result from an app while the
// tablet's Location is off, permissions or not -- the usual culprit.
class Problem(val what: String, val fixLabel: String, val fix: () -> Unit)

fun MainActivity.problems(): List<Problem> {
    val out = ArrayList<Problem>()
    fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    fun appSettings() {
        try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) } catch (e: Exception) { }
    }
    val bt = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    if (bt == null) out.add(Problem("This device has no Bluetooth.", "OK") {})
    else if (!bt.isEnabled) out.add(Problem("Bluetooth is OFF.", "TURN ON") {
        try { startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) } catch (e: Exception) { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
    })
    val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
    val locOn = if (Build.VERSION.SDK_INT >= 28) lm.isLocationEnabled else
        lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    if (!locOn) out.add(Problem("Location is OFF. Android hides all Bluetooth and WiFi scan results while it is off.", "TURN ON") {
        try { startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) } catch (e: Exception) { }
    })
    if (!granted(Manifest.permission.ACCESS_FINE_LOCATION))
        out.add(Problem("Location permission is not allowed (needs \"Precise\", \"While using the app\").", "ALLOW") { appSettings() })
    if (Build.VERSION.SDK_INT >= 31 && !granted(Manifest.permission.BLUETOOTH_SCAN))
        out.add(Problem("\"Nearby devices\" permission is not allowed.", "ALLOW") { appSettings() })
    if (Build.VERSION.SDK_INT >= 31 && !granted(Manifest.permission.BLUETOOTH_CONNECT))
        out.add(Problem("\"Nearby devices\" (connect) is not allowed: RING won't work.", "ALLOW") { appSettings() })
    if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS))
        out.add(Problem("Notifications are off: no alerts in the background.", "ALLOW") { appSettings() })
    if (!Engine.scanning) out.add(Problem("Scanning is stopped.", "START") { ScanService.start(this) })
    else if (!Engine.bleState.startsWith("scanning")) out.add(Problem("Bluetooth scanner: ${Engine.bleState}.", "RESTART") {
        ScanService.stop(this); Engine.scanning = false; main.postDelayed({ ScanService.start(this) }, 800)
    })
    return out
}

// A red card listing what is wrong, with a FIX button each. Hidden when all is well.
fun MainActivity.problemCard(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(10), dp(8), dp(10), dp(8))
    background = box(0xFF2A0010.toInt(), 0xFFFF3030.toInt(), 8)
}

fun MainActivity.fillProblems(card: LinearLayout) {
    val ps = problems()
    val key = ps.joinToString("|") { it.what }
    if (card.tag == key) return
    card.tag = key
    card.removeAllViews()
    card.visibility = if (ps.isEmpty()) View.GONE else View.VISIBLE
    if (ps.isEmpty()) return
    card.addView(tv("SCANNING CAN'T WORK YET", 15f, 0xFFFF5050.toInt(), true))
    for (p in ps) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        row.addView(tv(p.what, 13f, android.graphics.Color.WHITE), lp(0, WRAP, 1f))
        row.addView(btn(p.fixLabel, MainActivity.YELLOW) { p.fix(); card.tag = null })
        card.addView(row, lp(MATCH, WRAP).apply { setMargins(0, dp(4), 0, dp(4)) })
    }
}
