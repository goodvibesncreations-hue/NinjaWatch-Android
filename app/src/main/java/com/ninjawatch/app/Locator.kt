package com.ninjawatch.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper

// The tablet's own location, from GPS and from the network (WiFi and cell
// towers), for the sky radar, wardriving and "following you". Used by both the
// app screen and the scanning service; whoever asks first starts it.
object Locator {
    private var users = 0
    private var active = false
    private var lm: LocationManager? = null
    var state = "off"
        private set

    private val listener = object : LocationListener {
        override fun onLocationChanged(l: Location) { take(l) }
        @Deprecated("old API") override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
        override fun onProviderEnabled(p: String) {}
        override fun onProviderDisabled(p: String) {}
    }

    private fun take(l: Location) {
        val cur = Engine.location
        // A newer fix wins; of two close in time, the more accurate.
        if (cur == null || l.time > cur.time + 20_000 || (l.time >= cur.time - 20_000 && l.accuracy <= cur.accuracy) ||
            cur.provider == "manual") {
            Engine.location = l
            Cams.onLocation(l)
            Power.onLocation(l)
            Trail.onLocation(l)
            state = "${l.provider?.uppercase() ?: "?"} fix, ±${l.accuracy.toInt()} m"
            Engine.changed()
        }
    }

    fun permitted(c: Context) =
        c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun start(c: Context) {
        users++
        if (!active) begin(c)
    }

    // Again after a permission is granted.
    fun retry(c: Context) { if (users > 0 && !active) begin(c) }

    @SuppressLint("MissingPermission")
    private fun begin(c: Context) {
        if (!permitted(c)) { state = "no location permission"; return }
        active = true
        val m = c.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        lm = m
        var any = false
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
            try {
                if (!m.allProviders.contains(p)) continue
                m.getLastKnownLocation(p)?.let { take(it) }
                if (p != LocationManager.PASSIVE_PROVIDER && !m.isProviderEnabled(p)) continue
                m.requestLocationUpdates(p, 20_000L, 25f, listener, Looper.getMainLooper())
                any = true
            } catch (e: Exception) { }
        }
        // Ask for one fresh fix now rather than waiting for the first update.
        if (Build.VERSION.SDK_INT >= 30) {
            for (p in listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)) {
                try {
                    if (m.isProviderEnabled(p)) m.getCurrentLocation(p, null, c.mainExecutor) { l -> if (l != null) take(l) }
                } catch (e: Exception) { }
            }
        }
        state = when {
            Engine.location != null -> state
            !any -> "location is off: turn on Location in quick settings"
            else -> "finding your location..."
        }
    }

    fun stop() {
        users = (users - 1).coerceAtLeast(0)
        if (users > 0 || !active) return
        try { lm?.removeUpdates(listener) } catch (e: Exception) { }
        lm = null; active = false
    }
}
