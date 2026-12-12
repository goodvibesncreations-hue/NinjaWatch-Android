package com.ninjawatch.app

import android.content.Context
import android.location.Location
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// TAIL CHECK, after Chasing Your Tail: does any device keep turning up in
// different places with you? Every device heard (Bluetooth, WiFi, tire
// sensors), not only trackers.
//
// A device earns an "anchor" when it is heard at a good location fix that is
// clearly somewhere else from every place it was heard before: farther than
// 400 m plus both fixes' accuracy. Places inside a home or work zone don't
// count. Then, by the evidence:
//   POSSIBLE  3 places, over 10 minutes or more, in 3 separate 5-minute windows
//   LIKELY    4 places over 20 minutes, spread across 1.5 km or more
//   STRONG    5 places over 30 minutes, 3 km apart, and it went away and came
//             back at least once (the strongest sign: it isn't just a car in
//             the next lane)
// Phones' rotating Bluetooth addresses (they change every few minutes) can't
// be followed and are skipped; WiFi hotspots, car WiFi, headphones, trackers
// and tire sensors keep theirs.
object Tail {
    const val NONE = 0; const val POSSIBLE = 1; const val LIKELY = 2; const val STRONG = 3
    val LEVEL_NAMES = arrayOf("—", "POSSIBLE", "LIKELY", "STRONG")

    class Track(val id: String) {
        var label = ""; var src = ""
        var first = 0L; var last = 0L; var lastLook = 0L
        var sessions = 1
        val anchors = ArrayList<DoubleArray>()     // lat, lon, accuracy m, time
        val windows = HashSet<Int>()               // 5-minute windows it was heard in
        var level = NONE
        var tracker = false
        var bestRssi = -127

        fun spanMin() = if (anchors.size < 2) 0 else ((anchors.last()[3] - anchors.first()[3]) / 60_000).toInt()
        fun spreadM(): Double {
            var m = 0.0
            for (i in anchors.indices) for (j in i + 1 until anchors.size) m = maxOf(m, dist(anchors[i], anchors[j]))
            return m
        }
        fun evidence(): String {
            val mi = spreadM() / 1609.34
            return "Heard at ${anchors.size} places over ${spanMin()} min, up to " +
                String.format(java.util.Locale.US, "%.1f", mi) + " mi apart" +
                (if (sessions > 1) ", left and came back ${sessions - 1}×" else "")
        }
    }

    class Zone(val name: String, val lat: Double, val lon: Double, val radiusM: Double)

    private val main = Handler(Looper.getMainLooper())
    private var file: File? = null
    val tracks = HashMap<String, Track>()
    val zones = ArrayList<Zone>()
    private val known = HashMap<String, String>()        // id -> why ("HOME", "SNAPSHOT 12/11")
    private var dirty = false
    var onAlert: ((String, String) -> Unit)? = null      // head, sub: devices with no detection behind them

    private fun p() = Engine.prefs()
    var alertLevel: Int                                    // 0 = off
        get() = p().getInt("tail_level", LIKELY)
        set(v) { p().edit().putInt("tail_level", v).apply() }

    fun init(c: Context) {
        if (file != null) return
        file = File(c.filesDir, "tail.json")
        try {
            val o = JSONObject(file!!.readText())
            o.optJSONArray("zones")?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let {
                zones.add(Zone(it.getString("n"), it.getDouble("lat"), it.getDouble("lon"), it.optDouble("r", 200.0))) } }
            o.optJSONObject("known")?.let { k -> for (id in k.keys()) known[id] = k.getString(id) }
            o.optJSONArray("tracks")?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { j ->
                val t = Track(j.getString("id"))
                t.label = j.optString("l"); t.src = j.optString("s"); t.first = j.getLong("f"); t.last = j.getLong("t")
                t.sessions = j.optInt("n", 1); t.level = j.optInt("v"); t.tracker = j.optBoolean("k")
                j.optJSONArray("a")?.let { aa -> for (x in 0 until aa.length()) aa.getJSONArray(x).let { q ->
                    t.anchors.add(doubleArrayOf(q.getDouble(0), q.getDouble(1), q.getDouble(2), q.getDouble(3))) } }
                j.optJSONArray("w")?.let { ww -> for (x in 0 until ww.length()) t.windows.add(ww.getInt(x)) }
                tracks[t.id] = t } }
        } catch (e: Exception) { }
        main.postDelayed(saver, 60_000)
    }

    private val saver = object : Runnable {
        override fun run() { save(); main.postDelayed(this, 60_000) }
    }

    // A rotating ("resolvable private") Bluetooth address: first byte 0x40-0x7F.
    private fun rotating(mac: String): Boolean {
        val b = mac.take(2).toIntOrNull(16) ?: return false
        return b in 0x40..0x7F
    }

    fun idOf(src: String, mac: String) = "$src:$mac"

    // ---- zones and known devices -------------------------------------------------
    fun zoneAt(l: Location?): Zone? {
        if (l == null) return null
        return zones.firstOrNull { val r = FloatArray(1); Location.distanceBetween(l.latitude, l.longitude, it.lat, it.lon, r); r[0] <= it.radiusM }
    }
    @Synchronized
    fun isKnown(id: String) = known.containsKey(id)
    @Synchronized
    fun whyKnown(id: String) = known[id]
    @Synchronized
    fun knownCount() = known.size

    @Synchronized
    fun addZone(name: String, l: Location, radiusM: Double = 200.0) {
        zones.add(Zone(name, l.latitude, l.longitude, radiusM)); dirty = true; save()
    }
    @Synchronized
    fun removeZone(z: Zone) {
        zones.remove(z)
        val tag = z.name
        known.values.removeAll { it == tag }
        dirty = true; save()
    }

    // "Ignore everything here": every device heard in the last minute, and
    // every detection of the last two, becomes known. Trackers included: the
    // person asked for it and is looking at what's around them.
    fun snapshot(): Int {
        val tag = "SNAPSHOT " + java.text.SimpleDateFormat("M/d HH:mm", java.util.Locale.US).format(java.util.Date())
        // Engine first, then this object: the same lock order as Engine.heard.
        val ids = ArrayList<String>()
        for (r in Engine.nearby()) ids.add(idOf(r.src, r.mac))
        val cut = System.currentTimeMillis() - 120_000
        for (d in Engine.sorted()) { if (d.lastSeen < cut) break; ids.add(idOf(d.source, d.mac)) }
        return synchronized(this) {
            var n = 0
            for (id in ids) if (known.put(id, tag) == null) n++
            for (id in ids) tracks[id]?.let { it.level = NONE; it.anchors.clear() }
            dirty = true; save()
            n
        }
    }

    @Synchronized
    fun markMine(id: String) { known[id] = "MINE"; tracks[id]?.let { it.level = NONE; it.anchors.clear() }; dirty = true; save() }

    @Synchronized
    fun forgetKnown() { known.clear(); dirty = true; save() }

    // ---- the evidence ---------------------------------------------------------------
    // From Engine.heard: every device, every time it's heard. Cheap when it's
    // nothing new: each device is looked at once every 20 seconds at most.
    @Synchronized
    fun seen(src: String, mac: String, label: String, rssi: Int, matched: Boolean) {
        if (file == null) return
        if (src == "BLE" && rotating(mac)) return
        if (mac.startsWith("twin:")) return
        val id = idOf(src, mac)
        val now = System.currentTimeMillis()
        var t = tracks[id]
        if (t != null && now - t.lastLook < 20_000) { t.last = now; return }
        val l = Engine.location
        val zone = zoneAt(l)
        // At home or work, ordinary devices are learned as known; detections
        // (trackers, cameras) only by a snapshot or MUTE, so a tracker
        // planted at home still counts.
        if (zone != null && !matched && !known.containsKey(id) && rssi > -85) { known[id] = zone.name; dirty = true }
        if (known.containsKey(id) || rssi < -92) return
        if (t == null) {
            if (tracks.size > 6000) prune(now)
            t = Track(id); t.src = src; t.first = now; tracks[id] = t
        }
        if (label.isNotEmpty()) t.label = label
        if (now - t.last > 5 * 60_000 && t.last != 0L && t.anchors.isNotEmpty()) t.sessions++
        t.last = now; t.lastLook = now
        if (rssi > t.bestRssi) t.bestRssi = rssi
        if (zone != null || l == null) return
        if (now - l.time > 60_000 || !l.hasAccuracy() || l.accuracy > 100f) return
        t.windows.add((now / 300_000).toInt())
        val here = doubleArrayOf(l.latitude, l.longitude, l.accuracy.toDouble(), now.toDouble())
        if (t.anchors.all { dist(it, here) > 400 + it[2] + here[2] }) {
            t.anchors.add(here)
            while (t.anchors.size > 12) t.anchors.removeAt(1)
            dirty = true
            val lv = levelOf(t)
            if (lv > t.level) {
                t.level = lv
                val al = alertLevel
                if (!t.tracker && !matched && al != 0 && lv >= al && !Engine.muted(id))
                    main.post { onAlert?.invoke("POSSIBLE TAIL: ${LEVEL_NAMES[lv]}", "${t.label.ifEmpty { mac }} · ${t.evidence()}") }
            }
        }
    }

    // Detections ask here whether their device has the evidence (Engine.report).
    @Synchronized
    fun level(src: String, mac: String, tracker: Boolean): Track? {
        val t = tracks[idOf(src, mac)] ?: return null
        if (tracker) t.tracker = true
        return t
    }

    private fun levelOf(t: Track): Int {
        val n = t.anchors.size; val span = t.spanMin()
        if (n < 3 || span < 10 || t.windows.size < 3) return NONE
        val spread = t.spreadM()
        if (n >= 5 && span >= 30 && spread >= 3000 && t.sessions >= 2) return STRONG
        if (n >= 4 && span >= 20 && spread >= 1500) return LIKELY
        return POSSIBLE
    }

    // Suspects, strongest first: copies, safe to read while scanning goes on.
    @Synchronized
    fun suspects(): List<Track> = tracks.values.filter { it.level > NONE && !known.containsKey(it.id) && !Engine.muted(it.id) }
        .sortedWith(compareByDescending<Track> { it.level }.thenByDescending { it.anchors.size }.thenByDescending { it.last })
        .map { t -> Track(t.id).also { c -> c.label = t.label; c.src = t.src; c.first = t.first; c.last = t.last
            c.sessions = t.sessions; c.level = t.level; c.tracker = t.tracker; c.bestRssi = t.bestRssi
            c.anchors.addAll(t.anchors); c.windows.addAll(t.windows) } }

    @Synchronized
    fun clearTrack(id: String) { tracks.remove(id); dirty = true }

    private fun prune(now: Long) {
        val it = tracks.values.iterator()
        while (it.hasNext()) {
            val t = it.next()
            if ((t.anchors.size <= 1 && now - t.last > 2 * 3600_000) || now - t.last > 7L * 24 * 3600_000) it.remove()
        }
        if (tracks.size > 6000) tracks.values.sortedBy { it.last }.take(tracks.size - 5000).forEach { tracks.remove(it.id) }
        dirty = true
    }

    @Synchronized
    fun save() {
        if (!dirty || file == null) return
        dirty = false
        prune(System.currentTimeMillis())
        val o = JSONObject()
        o.put("zones", JSONArray(zones.map { JSONObject().put("n", it.name).put("lat", it.lat).put("lon", it.lon).put("r", it.radiusM) }))
        o.put("known", JSONObject(known as Map<*, *>))
        o.put("tracks", JSONArray(tracks.values.filter { it.anchors.size >= 2 }.map { t ->
            JSONObject().put("id", t.id).put("l", t.label).put("s", t.src).put("f", t.first).put("t", t.last)
                .put("n", t.sessions).put("v", t.level).put("k", t.tracker)
                .put("a", JSONArray(t.anchors.map { JSONArray(it.toList()) }))
                .put("w", JSONArray(t.windows.toList()))
        }))
        val text = o.toString()
        Thread { try { file?.writeText(text) } catch (e: Exception) { } }.start()
    }

    // ---- KML: suspects' places, for Google Earth --------------------------------------
    @Synchronized
    fun kml(): String {
        val sb = StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document><name>NinjaWatch TAIL CHECK</name>\n")
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val f = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
        for (t in suspects()) {
            sb.append("<Folder><name>").append(esc("${LEVEL_NAMES[t.level]}: ${t.label.ifEmpty { t.id }}")).append("</name>")
            sb.append("<description>").append(esc(t.evidence() + " · " + t.id)).append("</description>\n")
            for (a in t.anchors) sb.append("<Placemark><name>").append(f.format(java.util.Date(a[3].toLong())))
                .append("</name><Point><coordinates>").append(a[1]).append(',').append(a[0]).append("</coordinates></Point></Placemark>\n")
            sb.append("<Placemark><name>path</name><LineString><coordinates>")
            for (a in t.anchors) sb.append(a[1]).append(',').append(a[0]).append(' ')
            sb.append("</coordinates></LineString></Placemark></Folder>\n")
        }
        return sb.append("</Document></kml>\n").toString()
    }

    fun dist(a: DoubleArray, b: DoubleArray): Double {
        val r = FloatArray(1); Location.distanceBetween(a[0], a[1], b[0], b[1], r); return r[0].toDouble()
    }
}
