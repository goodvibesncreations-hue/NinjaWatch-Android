package com.ninjawatch.app

import android.os.Handler
import android.os.HandlerThread
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

// SKY: the aircraft around you, from ADSB.lol's open feed (ODbL), the same
// rules as the NinjaWatch board's sky.cpp: military, special, helicopters,
// emergencies and low passes are flagged, each flight keeps a short path.
object Sky {
    const val F_MIL = 1; const val F_HELI = 2; const val F_EMERG = 4; const val F_LOW = 8; const val F_GOV = 16
    const val LOW_FT = 2500; const val LOW_NM = 3.0
    const val TRAIL_N = 20

    class Aircraft(val hex: String) {
        var call = ""; var type = ""; var reg = ""; var cat = ""
        var lat = 0.0; var lon = 0.0; var hasPos = false
        var altFt: Int? = null; var ground = false
        var gs = 0; var track = -1; var vr = 0; var squawk = ""
        var dbFlags = 0; var flags = 0
        var seen = 0L
        var dist = 0.0; var bearing = 0.0
        val trail = ArrayList<DoubleArray>()
        // From the SDR stick: heard directly, and its CPR halves waiting for a partner.
        var local = false
        val cprLat = IntArray(2); val cprLon = IntArray(2); val cprMs = LongArray(2)
        fun name() = if (call.isNotEmpty()) call else if (reg.isNotEmpty()) reg else hex.uppercase()
    }

    val aircraft = LinkedHashMap<String, Aircraft>()
    var rangeNm = 25
    var status = "Starting..."
    var lastOk = 0L
    var homeLat = Double.NaN; var homeLon = Double.NaN
    private val said = HashMap<String, Int>()
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var running = false
    var onUpdate: (() -> Unit)? = null
    var onAlert: ((String, String) -> Unit)? = null
    var feed = "https://api.adsb.lol"

    fun hasHome() = !homeLat.isNaN()

    fun start() {
        if (running) return
        running = true
        val t = HandlerThread("sky"); t.start(); thread = t
        handler = Handler(t.looper).also { it.post(tick) }
    }

    fun stop() {
        running = false
        thread?.quitSafely(); thread = null; handler = null
    }

    // ADSB.lol allows 500 requests a day without a key (HTTP 429 after that),
    // so: every 30 s while the SKY screen is open, every 5 min in the
    // background for alerts. A key (SETTINGS) raises the allowance.
    @Volatile var screenOpen = false
    private var lastFetch = 0L
    private var blockedUntil = 0L
    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val gap = if (screenOpen) 30_000L else 300_000L
            if (System.currentTimeMillis() - lastFetch >= gap - 500) fetch()
            handler?.postDelayed(this, 5_000)
        }
    }

    fun refreshNow() { handler?.post { if (System.currentTimeMillis() - lastFetch > 10_000) fetch() } }

    private fun fetch() {
        Engine.location?.let { homeLat = it.latitude; homeLon = it.longitude }
        if (Sdr.planesLive()) {
            // The SDR stick is hearing planes directly: no need for the feed.
            expire()
            status = "${aircraft.size} aircraft · heard by your SDR stick (${ModeS.good} messages)"
            onUpdate?.invoke(); return
        }
        if (!hasHome()) { status = "Waiting for your location..."; onUpdate?.invoke(); return }
        val nowMs = System.currentTimeMillis()
        if (nowMs < blockedUntil) {
            status = "ADSB.lol's daily limit is used up. Back in ${((blockedUntil - nowMs) / 60_000) + 1} min (or add a free key in SETTINGS)."
            onUpdate?.invoke(); return
        }
        lastFetch = nowMs
        val url = String.format(java.util.Locale.US, "%s/v2/point/%.4f/%.4f/%d", feed, homeLat, homeLon, rangeNm)
        try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 10000
            c.setRequestProperty("User-Agent", "NinjaWatch-Android/" + BuildConfigLite.VERSION)
            c.setRequestProperty("Accept", "application/json")
            val key = try { Engine.prefs().getString("adsb_key", "") ?: "" } catch (e: Exception) { "" }
            if (key.isNotBlank()) c.setRequestProperty("x-api-key", key.trim())
            val code = c.responseCode
            if (code == 429) {
                val wait = (c.getHeaderField("Retry-After")?.trim()?.toLongOrNull() ?: 3600L).coerceIn(60L, 86_400L)
                blockedUntil = System.currentTimeMillis() + wait * 1000
                status = "ADSB.lol's daily limit is used up. Back in ${wait / 60 + 1} min (or add a free key in SETTINGS)."
                c.disconnect(); onUpdate?.invoke(); return
            }
            if (code != 200) { status = "Feed said HTTP $code"; c.disconnect(); onUpdate?.invoke(); return }
            val body = c.inputStream.bufferedReader().use { it.readText() }
            c.disconnect()
            parse(JSONObject(body))
            lastOk = System.currentTimeMillis()
            status = "${aircraft.size} aircraft · ADSB.lol"
        } catch (e: Exception) {
            status = "No answer from the feed (${e.javaClass.simpleName})"
        }
        onUpdate?.invoke()
    }

    @Synchronized
    private fun parse(o: JSONObject) {
        val now = System.currentTimeMillis()
        val ac = o.optJSONArray("ac") ?: o.optJSONArray("aircraft") ?: return
        for (i in 0 until ac.length()) {
            val j = ac.optJSONObject(i) ?: continue
            val hex = j.optString("hex").removePrefix("~").lowercase()
            if (hex.length != 6) continue
            val a = aircraft.getOrPut(hex) { Aircraft(hex) }
            a.seen = now
            a.call = j.optString("flight").trim()
            a.type = j.optString("t"); a.reg = j.optString("r"); a.cat = j.optString("category")
            val alt = j.opt("alt_baro")
            if (alt is String) { a.ground = alt == "ground" } else if (alt is Number) { a.altFt = alt.toInt(); a.ground = false }
            a.gs = j.optDouble("gs", 0.0).toInt()
            a.track = if (j.has("track")) j.optDouble("track").toInt() % 360 else -1
            a.vr = j.optInt("baro_rate", 0)
            a.squawk = j.optString("squawk")
            a.dbFlags = j.optInt("dbFlags", 0)
            if (j.has("lat") && j.has("lon")) place(a, j.getDouble("lat"), j.getDouble("lon"))
            if (j.optString("emergency").let { it.isNotEmpty() && it != "none" } && a.squawk.isEmpty()) a.squawk = "7700"
            derive(a)
        }
        aircraft.values.removeAll { now - it.seen > 45_000 }
        checkAlerts()
    }

    // A new position: the aircraft's own, and a dot on its path when it has moved.
    fun place(a: Aircraft, la: Double, lo: Double) {
        a.lat = la; a.lon = lo; a.hasPos = true
        val last = a.trail.lastOrNull()
        if (last == null || distanceNm(last[0], last[1], la, lo) >= 0.15) {
            a.trail.add(doubleArrayOf(la, lo))
            if (a.trail.size > TRAIL_N) a.trail.removeAt(0)
        }
        derive(a)
    }

    @Synchronized
    fun reclassify(a: Aircraft) { derive(a); checkAlerts() }

    @Synchronized
    fun expire() { val now = System.currentTimeMillis(); aircraft.values.removeAll { now - it.seen > 60_000 } }

    private fun derive(a: Aircraft) {
        if (a.hasPos && hasHome()) { a.dist = distanceNm(homeLat, homeLon, a.lat, a.lon); a.bearing = bearingDeg(homeLat, homeLon, a.lat, a.lon) }
        var f = 0
        val icao = a.hex.toIntOrNull(16) ?: 0
        if (a.dbFlags and 1 != 0 || icao in 0xAE0000..0xAFFFFF) f = f or F_MIL
        if (a.dbFlags and 2 != 0) f = f or F_GOV
        if (a.cat == "A7") f = f or F_HELI
        if (a.squawk == "7500" || a.squawk == "7600" || a.squawk == "7700") f = f or F_EMERG
        val alt = a.altFt
        if (a.hasPos && !a.ground && alt != null && alt < LOW_FT && a.dist <= LOW_NM) f = f or F_LOW
        a.flags = f
    }

    private fun checkAlerts() {
        for (a in aircraft.values) {
            if (a.flags == 0) continue
            val before = said[a.hex] ?: 0
            val fresh = a.flags and before.inv()
            if (fresh == 0) continue
            said[a.hex] = before or a.flags
            val head = when {
                fresh and F_EMERG != 0 -> "EMERGENCY"; fresh and F_MIL != 0 -> "MILITARY"
                fresh and F_GOV != 0 -> "SPECIAL"; fresh and F_HELI != 0 -> "HELICOPTER"; else -> "LOW PASS"
            }
            onAlert?.invoke(head, describe(a))
        }
        if (said.size > 300) said.clear()
    }

    fun describe(a: Aircraft): String {
        val alt = when { a.ground -> "on the ground"; a.altFt != null -> "${a.altFt} ft"; else -> "" }
        val where = if (a.hasPos && hasHome()) String.format(java.util.Locale.US, "%.1f nm %s", a.dist, compass8(a.bearing)) else ""
        return listOf(a.name(), a.type, alt, where).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    @Synchronized
    fun snapshot(): List<Aircraft> = aircraft.values.sortedBy { if (it.hasPos) it.dist else 1e9 }

    fun colorFor(a: Aircraft): Int = when {
        a.flags and F_EMERG != 0 -> 0xFFFF3030.toInt()
        a.flags and F_MIL != 0 -> 0xFFFFA500.toInt()
        a.flags and F_GOV != 0 -> 0xFFFF71CE.toInt()
        a.flags and F_HELI != 0 -> 0xFFFFFB96.toInt()
        a.flags and F_LOW != 0 -> 0xFFFFFFFF.toInt()
        else -> 0xFF00FFF5.toInt()
    }

    fun flagWords(a: Aircraft): String = listOfNotNull(
        if (a.flags and F_EMERG != 0) "EMERGENCY" else null, if (a.flags and F_MIL != 0) "MILITARY" else null,
        if (a.flags and F_GOV != 0) "SPECIAL" else null, if (a.flags and F_HELI != 0) "HELICOPTER" else null,
        if (a.flags and F_LOW != 0) "LOW" else null).joinToString(" ")

    // ---- geometry ----------------------------------------------------------------
    fun distanceNm(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val p1 = Math.toRadians(la1); val p2 = Math.toRadians(la2)
        val dp = Math.toRadians(la2 - la1); val dl = Math.toRadians(lo2 - lo1)
        val h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * 3440.065 * atan2(sqrt(h), sqrt(1 - h))
    }

    fun bearingDeg(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val p1 = Math.toRadians(la1); val p2 = Math.toRadians(la2); val dl = Math.toRadians(lo2 - lo1)
        val y = sin(dl) * cos(p2); val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }

    fun compass8(d: Double): String = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[(floor(((d + 22.5) % 360) / 45)).toInt() and 7]
}

object BuildConfigLite { var VERSION = "1" }
