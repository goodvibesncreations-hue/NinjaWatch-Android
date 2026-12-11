package com.ninjawatch.app

import android.content.Context
import android.location.Location
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

// CAMERA MAP: the plate-reader cameras people have mapped in OpenStreetMap
// (surveillance:type=ALPR, the data DeFlock collects), downloaded for the area
// around you and kept on the tablet, with a warning as you come up on one.
// Mapped cameras only: the Bluetooth scan is what catches the unmapped ones.
//
// Data use: one download of about 100-300 KB for 25 miles around you, again
// only after you move 20 miles from where it was taken, or once a week.
object Cams {
    class Cam(val id: Long, val lat: Double, val lon: Double, val maker: String, val operator: String, val dir: Int?) {
        var dist = 0.0; var bearing = 0.0
        fun label() = maker.ifEmpty { "ALPR camera" }
    }

    const val RADIUS_M = 40_000          // about 25 miles
    private const val MOVE_M = 32_000f   // about 20 miles
    private const val WEEK_MS = 7L * 24 * 3600_000
    private val SERVERS = listOf("https://overpass-api.de/api/interpreter", "https://overpass.private.coffee/api/interpreter")

    private val main = Handler(Looper.getMainLooper())
    private var worker: Handler? = null
    private var file: File? = null
    private lateinit var ctx: Context
    @Volatile var cams: List<Cam> = emptyList(); private set
    var centerLat = Double.NaN; var centerLon = Double.NaN; var fetchedAt = 0L
    var status = "No cameras downloaded yet."; private set
    private var busy = false
    private var lastTry = 0L
    private val warned = HashMap<Long, Long>()
    var onWarn: ((String, String) -> Unit)? = null      // head, sub
    var onChange: (() -> Unit)? = null

    val warnOn get() = Engine.prefs().getBoolean("cam_warn", true)
    fun setWarn(v: Boolean) = Engine.prefs().edit().putBoolean("cam_warn", v).apply()

    fun init(c: Context) {
        if (file != null) return
        ctx = c.applicationContext
        file = File(ctx.filesDir, "alpr.json")
        try {
            val o = JSONObject(file!!.readText())
            centerLat = o.getDouble("lat"); centerLon = o.getDouble("lon"); fetchedAt = o.getLong("at")
            cams = parse(o.getJSONArray("elements"))
            status = "${cams.size} mapped cameras within 25 miles of where they were downloaded."
        } catch (e: Exception) { }
    }

    // Every location fix comes through here.
    fun onLocation(l: Location) {
        if (file == null) return
        val now = System.currentTimeMillis()
        val stale = fetchedAt == 0L || now - fetchedAt > WEEK_MS || centerLat.isNaN() ||
            dist(l.latitude, l.longitude, centerLat, centerLon) > MOVE_M
        if (stale && !busy && now - lastTry > 5 * 60_000) refresh(l.latitude, l.longitude)
        warn(l)
    }

    fun refreshNow() { Engine.location?.let { refresh(it.latitude, it.longitude) } ?: run { status = "Waiting for a location fix."; changed() } }

    private fun refresh(lat: Double, lon: Double) {
        if (busy) return
        busy = true; lastTry = System.currentTimeMillis()
        status = "Downloading mapped cameras..."; changed()
        if (worker == null) worker = Handler(HandlerThread("cams").apply { start() }.looper)
        worker!!.post {
            val q = String.format(java.util.Locale.US,
                "[out:json][timeout:60];node[\"surveillance:type\"=\"ALPR\"](around:%d,%.5f,%.5f);out body;", RADIUS_M, lat, lon)
            var body: String? = null; var why = ""
            for (s in SERVERS) {
                try {
                    val con = URL(s).openConnection() as HttpURLConnection
                    con.requestMethod = "POST"; con.doOutput = true
                    con.connectTimeout = 15_000; con.readTimeout = 70_000
                    con.setRequestProperty("User-Agent", "NinjaWatch-Android (camera warnings)")
                    con.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    con.outputStream.use { it.write(("data=" + URLEncoder.encode(q, "UTF-8")).toByteArray()) }
                    val code = con.responseCode
                    if (code == 200) { body = con.inputStream.bufferedReader().readText(); break }
                    why = if (code == 429 || code == 504) "the map server is busy" else "the map server said $code"
                } catch (e: Exception) { why = "no internet connection" }
            }
            val got = body?.let { try { parse(JSONObject(it).getJSONArray("elements")) } catch (e: Exception) { null } }
            main.post {
                busy = false
                if (got != null) {
                    cams = got; centerLat = lat; centerLon = lon; fetchedAt = System.currentTimeMillis()
                    try { file?.writeText(JSONObject().put("lat", lat).put("lon", lon).put("at", fetchedAt).put("elements", JSONObject(body!!).getJSONArray("elements")).toString()) } catch (e: Exception) { }
                    status = "${cams.size} mapped cameras within 25 miles."
                } else {
                    status = "Couldn't download cameras: ${why.ifEmpty { "unreadable answer" }}. Trying again in 5 minutes." +
                        (if (cams.isNotEmpty()) " Using the ${cams.size} saved." else "")
                }
                changed()
            }
        }
    }

    private fun parse(a: JSONArray): List<Cam> {
        val out = ArrayList<Cam>()
        for (i in 0 until a.length()) {
            val e = a.getJSONObject(i)
            if (!e.has("lat")) continue
            val t = e.optJSONObject("tags") ?: JSONObject()
            val maker = t.optString("manufacturer").ifEmpty { t.optString("brand") }
            val dirS = t.optString("camera:direction").ifEmpty { t.optString("direction") }
            out.add(Cam(e.optLong("id"), e.getDouble("lat"), e.getDouble("lon"), maker, t.optString("operator"),
                dirS.split(";").firstOrNull()?.trim()?.toDoubleOrNull()?.toInt()))
        }
        return out
    }

    private fun dist(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Float {
        val r = FloatArray(2); Location.distanceBetween(aLat, aLon, bLat, bLon, r); return r[0]
    }

    // Nearest first, with distance (m) and bearing from `l`.
    fun near(l: Location, maxM: Double = 3_000.0): List<Cam> {
        val out = ArrayList<Cam>()
        for (c in cams) {
            val r = FloatArray(2); Location.distanceBetween(l.latitude, l.longitude, c.lat, c.lon, r)
            if (r[0] <= maxM) { c.dist = r[0].toDouble(); c.bearing = ((r[1] + 360) % 360).toDouble(); out.add(c) }
        }
        return out.sortedBy { it.dist }
    }

    // Driving: a camera within 500 m roughly ahead. Walking or standing: within
    // 150 m. Each camera once in half an hour.
    private fun warn(l: Location) {
        if (!warnOn || cams.isEmpty() || onWarn == null) return
        val now = System.currentTimeMillis()
        val moving = l.hasSpeed() && l.speed > 4f && l.hasBearing()
        for (c in near(l, if (moving) 500.0 else 150.0)) {
            if (moving) {
                val off = Math.abs(((c.bearing - l.bearing + 540) % 360) - 180)
                if (off > 50) continue
            }
            if ((warned[c.id] ?: 0L) > now - 30 * 60_000) continue
            warned[c.id] = now
            val ft = c.dist * 3.28084
            val how = if (ft < 1000) "${(ft / 50).toInt() * 50 + 50} ft" else String.format(java.util.Locale.US, "%.1f mi", c.dist / 1609.34)
            onWarn?.invoke("PLATE CAMERA AHEAD", "${c.label()} · $how ${Sky.compass8(c.bearing)}" + (if (c.operator.isNotEmpty()) " · ${c.operator}" else ""))
            break
        }
    }

    private fun changed() { onChange?.invoke() }
}
