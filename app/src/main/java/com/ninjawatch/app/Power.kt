package com.ninjawatch.app

import android.content.Context
import android.location.Location
import org.json.JSONArray
import java.io.File

// BATTERY SAVER: full-speed scanning while you're moving, a gentler pace when
// you've been in one place for five minutes. AUTO (the default), FULL or SAVER.
// While saving: Bluetooth in balanced mode instead of low latency, WiFi every
// 2 minutes instead of every 30 seconds, classic Bluetooth every 5 minutes.
object Power {
    val MODES = arrayOf("AUTO", "FULL", "SAVER")
    var mode: String
        get() = Engine.prefs().getString("power", "AUTO") ?: "AUTO"
        set(v) { Engine.prefs().edit().putString("power", v).apply() }

    private var lastMoved = 0L
    private var refLat = Double.NaN; private var refLon = Double.NaN

    // Every location fix (Locator).
    fun onLocation(l: Location) {
        val now = System.currentTimeMillis()
        if (lastMoved == 0L) lastMoved = now
        val r = FloatArray(1)
        if (!refLat.isNaN()) Location.distanceBetween(refLat, refLon, l.latitude, l.longitude, r)
        if (refLat.isNaN() || r[0] > 150 + l.accuracy || (l.hasSpeed() && l.speed > 2f)) {
            lastMoved = now; refLat = l.latitude; refLon = l.longitude
        }
    }

    fun still(): Boolean = lastMoved != 0L && System.currentTimeMillis() - lastMoved > 5 * 60_000

    fun saving(): Boolean = when (mode) { "FULL" -> false; "SAVER" -> true; else -> still() }

    fun describe(): String = when (mode) {
        "FULL" -> "Always full speed."
        "SAVER" -> "Always saving: slower scans, longer battery."
        else -> if (still()) "AUTO: you've been still a while, so scanning is slower." else "AUTO: moving (or no location yet), so scanning at full speed."
    }
}

// Where you've been: the route drawn on the map. A point every 30 m or every
// minute, kept for two days, on this tablet only.
object Trail {
    private var file: File? = null
    val points = ArrayList<DoubleArray>()      // lat, lon, time
    private var dirty = 0

    fun init(c: Context) {
        if (file != null) return
        file = File(c.filesDir, "trail.json")
        try {
            val a = JSONArray(file!!.readText())
            for (i in 0 until a.length()) a.getJSONArray(i).let { points.add(doubleArrayOf(it.getDouble(0), it.getDouble(1), it.getDouble(2))) }
        } catch (e: Exception) { }
    }

    @Synchronized
    fun onLocation(l: Location) {
        if (file == null || !l.hasAccuracy() || l.accuracy > 60f) return
        val now = System.currentTimeMillis().toDouble()
        val last = points.lastOrNull()
        if (last != null) {
            val r = FloatArray(1); Location.distanceBetween(last[0], last[1], l.latitude, l.longitude, r)
            if (r[0] < 30 && now - last[2] < 60_000) return
            if (r[0] < 5) return
        }
        points.add(doubleArrayOf(l.latitude, l.longitude, now))
        val cut = now - 2 * 24 * 3600_000.0
        while (points.isNotEmpty() && points[0][2] < cut) points.removeAt(0)
        if (++dirty >= 20) save()
    }

    @Synchronized
    fun snapshot(): List<DoubleArray> = ArrayList(points)

    @Synchronized
    fun save() {
        dirty = 0
        val text = JSONArray(points.map { JSONArray(it.toList()) }).toString()
        Thread { try { file?.writeText(text) } catch (e: Exception) { } }.start()
    }

    @Synchronized
    fun clear() { points.clear(); save() }
}
