package com.ninjawatch.app

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

// Where a flight is coming from and going to. ADS-B doesn't carry it, so it is
// looked up by callsign in adsbdb.com's free route database: the usual route
// flown under that flight number, which an airline now and then changes. When
// the plane is nowhere near the line between the two airports, it says so.
object Routes {
    class Airport(val code: String, val city: String, val name: String, val lat: Double, val lon: Double)
    class Route(val from: Airport, val to: Airport, val via: Airport?, val airline: String)

    private val main = Handler(Looper.getMainLooper())
    private var worker: Handler? = null
    private val cache = HashMap<String, Pair<Route?, Long>>()   // callsign -> route (null: none known), when
    private val pending = LinkedHashSet<String>()
    private var busy = false
    private var file: File? = null
    private var backoffUntil = 0L
    var onFound: (() -> Unit)? = null

    private const val FOUND_MS = 3L * 24 * 3600_000
    private const val NONE_MS = 12L * 3600_000

    // Airline-style callsigns only (three letters and a flight number):
    // private planes fly under their registration and have no route on file.
    private val AIRLINE = Regex("^[A-Z]{3}[0-9][0-9A-Z]{0,3}$")

    fun init(c: Context) {
        if (file != null) return
        file = File(c.filesDir, "routes.json")
        try {
            val o = JSONObject(file!!.readText())
            val now = System.currentTimeMillis()
            for (k in o.keys()) {
                val e = o.getJSONObject(k)
                val at = e.getLong("at")
                val r = if (e.has("r")) parse(e.getJSONObject("r")) else null
                if (now - at < (if (r != null) FOUND_MS else NONE_MS)) cache[k] = Pair(r, at)
            }
        } catch (e: Exception) { }
    }

    // The route if known; otherwise asks for it and returns null for now.
    fun get(call: String): Route? {
        val c = call.trim().uppercase()
        if (!AIRLINE.matches(c)) return null
        val hit = cache[c]
        if (hit != null) {
            val ttl = if (hit.first != null) FOUND_MS else NONE_MS
            if (System.currentTimeMillis() - hit.second < ttl) return hit.first
        }
        if (pending.size < 40) pending.add(c)
        kick()
        return null
    }

    private fun kick() {
        if (busy || pending.isEmpty()) return
        if (worker == null) worker = Handler(HandlerThread("routes").apply { start() }.looper)
        val wait = maxOf(0L, backoffUntil - System.currentTimeMillis())
        val c = pending.first(); pending.remove(c)
        busy = true
        worker!!.postDelayed({
            val r = fetch(c)
            main.post {
                busy = false
                if (r != null) { cache[c] = Pair(r.getOrNull(), System.currentTimeMillis()); save(); onFound?.invoke() }
                else { backoffUntil = maxOf(backoffUntil, System.currentTimeMillis() + 30_000); if (pending.size < 40) pending.add(c) }
                main.postDelayed({ kick() }, 1200)
            }
        }, wait)
    }

    // Success with a route or with none on file; null when it couldn't ask.
    private fun fetch(call: String): Result<Route?>? {
        return try {
            val con = URL("https://api.adsbdb.com/v0/callsign/$call").openConnection() as HttpURLConnection
            con.connectTimeout = 8000; con.readTimeout = 8000
            con.setRequestProperty("User-Agent", "NinjaWatch-Android")
            val code = con.responseCode
            when {
                code == 404 -> Result.success(null)
                code == 429 -> { backoffUntil = System.currentTimeMillis() + 120_000; null }
                code != 200 -> null
                else -> {
                    val o = JSONObject(con.inputStream.bufferedReader().readText())
                    val fr = o.optJSONObject("response")?.optJSONObject("flightroute") ?: return Result.success(null)
                    Result.success(parse(fr))
                }
            }
        } catch (e: Exception) { null }
    }

    private fun airport(o: JSONObject?): Airport? {
        if (o == null) return null
        val code = o.optString("iata_code").ifEmpty { o.optString("icao_code") }
        if (code.isEmpty()) return null
        return Airport(code, o.optString("municipality"), o.optString("name"), o.optDouble("latitude", Double.NaN), o.optDouble("longitude", Double.NaN))
    }

    private fun parse(fr: JSONObject): Route? {
        val from = airport(fr.optJSONObject("origin")) ?: return null
        val to = airport(fr.optJSONObject("destination")) ?: return null
        return Route(from, to, airport(fr.optJSONObject("midpoint")), fr.optJSONObject("airline")?.optString("name") ?: "")
    }

    private fun save() {
        val o = JSONObject()
        for ((k, v) in cache.entries.sortedByDescending { it.value.second }.take(800)) {
            val e = JSONObject().put("at", v.second)
            v.first?.let { r ->
                fun ap(a: Airport) = JSONObject().put("iata_code", a.code).put("municipality", a.city).put("name", a.name).put("latitude", a.lat).put("longitude", a.lon)
                val j = JSONObject().put("origin", ap(r.from)).put("destination", ap(r.to)).put("airline", JSONObject().put("name", r.airline))
                r.via?.let { j.put("midpoint", ap(it)) }
                e.put("r", j)
            }
            o.put(k, e)
        }
        try { file?.writeText(o.toString()) } catch (e: Exception) { }
    }

    private fun nm(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val r = Math.PI / 180
        val d = Math.sin((bLat - aLat) * r / 2).let { it * it } +
            Math.cos(aLat * r) * Math.cos(bLat * r) * Math.sin((bLon - aLon) * r / 2).let { it * it }
        return 2 * 3440.1 * Math.asin(Math.sqrt(d.coerceIn(0.0, 1.0)))
    }

    // Is the plane anywhere near the line it should be flying? False when it
    // is far off it (the route on file is likely out of date); true when it
    // can't tell.
    fun plausible(r: Route, a: Sky.Aircraft): Boolean {
        if (!a.hasPos || r.from.lat.isNaN() || r.to.lat.isNaN()) return true
        val legs = if (r.via != null && !r.via.lat.isNaN()) listOf(r.from to r.via, r.via to r.to) else listOf(r.from to r.to)
        return legs.any { (x, y) ->
            val direct = nm(x.lat, x.lon, y.lat, y.lon)
            nm(x.lat, x.lon, a.lat, a.lon) + nm(a.lat, a.lon, y.lat, y.lon) <= direct * 1.25 + 60
        }
    }

    fun short(r: Route) = r.from.code + "›" + (r.via?.let { it.code + "›" } ?: "") + r.to.code
}
