package com.ninjawatch.app

import android.content.Context
import android.content.SharedPreferences
import android.location.Location
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// One thing seen: a device and what it was matched as.
class Det(
    val key: String,
    val mac: String,
    var type: DType,
    var vendor: String,
    var name: String,
    var conf: Conf,
    val source: String,          // "BLE", "BT", "WIFI"
    val firstSeen: Long,
) {
    var lastSeen = firstSeen
    var rssi = -100
    var bestRssi = -100
    var hits = 1
    var owner = Owner.NONE
    var drone: RemoteId.Info? = null
    // Places it was seen, as ~500 m grid cells, for "following you".
    val cells = LinkedHashSet<Long>()
    var lat = Double.NaN
    var lon = Double.NaN
    var following = false
    // Local days it was seen on: three makes it a regular.
    val days = LinkedHashSet<Int>()
    fun regular(): String? = if (days.size >= 3) Regulars.NAMES[Math.floorMod(key.hashCode(), Regulars.NAMES.size)] else null

    fun toJson(): JSONObject = JSONObject().apply {
        put("key", key); put("mac", mac); put("type", type.name); put("vendor", vendor); put("name", name)
        put("conf", conf.name); put("source", source); put("first", firstSeen); put("last", lastSeen)
        put("rssi", rssi); put("best", bestRssi); put("hits", hits); put("owner", owner.name)
        put("following", following)
        if (!lat.isNaN()) { put("lat", lat); put("lon", lon) }
        put("cells", JSONArray(cells.toList()))
        put("days", JSONArray(days.toList()))
        drone?.let { d ->
            put("drone", JSONObject().apply {
                put("serial", d.serial); put("ua", RemoteId.uaTypeName(d.uaType))
                if (d.haveLoc) { put("lat", d.lat); put("lon", d.lon); put("altM", d.altM.toDouble()) }
                if (d.haveOperator) { put("opLat", d.opLat); put("opLon", d.opLon) }
            })
        }
    }

    companion object {
        fun fromJson(o: JSONObject): Det? = try {
            Det(o.getString("key"), o.getString("mac"), DType.valueOf(o.getString("type")), o.optString("vendor"),
                o.optString("name"), Conf.valueOf(o.optString("conf", "LOW")), o.optString("source", "BLE"),
                o.getLong("first")).also { d ->
                d.lastSeen = o.optLong("last", d.firstSeen); d.rssi = o.optInt("rssi", -100)
                d.bestRssi = o.optInt("best", -100); d.hits = o.optInt("hits", 1)
                d.owner = try { Owner.valueOf(o.optString("owner", "NONE")) } catch (e: Exception) { Owner.NONE }
                d.following = o.optBoolean("following")
                if (o.has("lat")) { d.lat = o.getDouble("lat"); d.lon = o.getDouble("lon") }
                o.optJSONArray("cells")?.let { a -> for (i in 0 until a.length()) d.cells.add(a.getLong(i)) }
                o.optJSONArray("days")?.let { a -> for (i in 0 until a.length()) d.days.add(a.getInt(i)) }
            }
        } catch (e: Exception) { null }
    }
}

// Why the ninja is shouting.
class AlertEvent(val det: Det, val head: String, val sub: String)

object Engine {
    const val MAX_LOG = 2000

    private lateinit var prefs: SharedPreferences
    private lateinit var logFile: File
    private val main = Handler(Looper.getMainLooper())
    private var loaded = false

    val dets = LinkedHashMap<String, Det>()
    var location: Location? = null
    var scanning = false
    var scansWifi = 0; var scansBle = 0L; var lastWifiScan = 0L
    @Volatile var bleState = "not started"
    @Volatile var wifiCount = 0

    // Everything heard over Bluetooth LE lately, matched or not: the NEARBY
    // view, for checking that the scanner hears a device at all.
    class Raw(val mac: String) { var name = ""; var rssi = -100; var last = 0L; var what = ""; var count = 0; var src = "BLE"; var matched = false }
    val raw = LinkedHashMap<String, Raw>()
    @Synchronized
    fun heard(mac: String, name: String, rssi: Int, what: String, src: String = "BLE", matched: Boolean = false) {
        val r = raw.getOrPut(mac) { Raw(mac) }
        r.src = src; r.matched = matched
        if (name.isNotEmpty()) r.name = name
        r.rssi = rssi; r.last = System.currentTimeMillis(); r.count++
        if (what.isNotEmpty()) r.what = what
        if (what != "NinjaWatch") Tail.seen(src, mac, name.ifEmpty { what }, rssi, matched)
        if (raw.size > 400) {
            val cut = System.currentTimeMillis() - 120_000
            raw.values.removeAll { it.last < cut }
        }
    }
    @Synchronized
    fun rawOf(mac: String): Raw? = raw[mac]

    @Synchronized
    fun nearby(): List<Raw> {
        val cut = System.currentTimeMillis() - 60_000
        return raw.values.filter { it.last >= cut }.sortedByDescending { it.rssi }
    }

    private val listeners = ArrayList<() -> Unit>()
    private val alertListeners = ArrayList<(AlertEvent) -> Unit>()
    private var saveQueued = false

    fun init(ctx: Context) {
        if (loaded) return
        loaded = true
        prefs = ctx.getSharedPreferences("ninjawatch", Context.MODE_PRIVATE)
        logFile = File(ctx.filesDir, "log.json")
        try {
            if (logFile.exists()) {
                val a = JSONArray(logFile.readText())
                for (i in 0 until a.length()) Det.fromJson(a.getJSONObject(i))?.let { dets[it.key] = it }
            }
        } catch (e: Exception) { }
    }

    // ---- settings ------------------------------------------------------------
    fun typeOn(t: DType) = prefs.getBoolean("type_" + t.name, t.onByDefault)
    fun setTypeOn(t: DType, on: Boolean) { prefs.edit().putBoolean("type_" + t.name, on).apply() }
    fun alertsOn(t: DType) = prefs.getBoolean("alert_" + t.name, t.serious)
    fun setAlertsOn(t: DType, on: Boolean) { prefs.edit().putBoolean("alert_" + t.name, on).apply() }
    var ninja: Int
        get() = prefs.getInt("ninja", 0)
        set(v) { prefs.edit().putInt("ninja", v).apply() }
    var vibrate: Boolean
        get() = prefs.getBoolean("vibrate", true)
        set(v) { prefs.edit().putBoolean("vibrate", v).apply() }
    var sound: Boolean
        get() = prefs.getBoolean("sound", true)
        set(v) { prefs.edit().putBoolean("sound", v).apply() }
    var myWords: List<String>
        get() = (prefs.getString("mywords", "") ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() }
        set(v) { prefs.edit().putString("mywords", v.joinToString(",")).apply() }
    fun muted(key: String) = prefs.getStringSet("muted", emptySet())!!.contains(key)
    fun watched(key: String) = prefs.getStringSet("watched", emptySet())!!.contains(key)
    fun setMuted(key: String, on: Boolean) = editSet("muted", key, on)
    fun setWatched(key: String, on: Boolean) = editSet("watched", key, on)
    private fun editSet(name: String, key: String, on: Boolean) {
        val s = HashSet(prefs.getStringSet(name, emptySet())!!)
        if (on) s.add(key) else s.remove(key)
        prefs.edit().putStringSet(name, s).apply()
        changed()
    }
    fun prefs(): SharedPreferences = prefs
    fun ready() = ::prefs.isInitialized
    var privacy: Boolean
        get() = prefs.getBoolean("privacy", false)
        set(v) { prefs.edit().putBoolean("privacy", v).apply(); changed() }
    fun showMac(mac: String) = if (privacy && mac.length >= 8 && !mac.startsWith("twin:")) mac.substring(0, 8) + ":••:••:••" else mac
    fun showName(n: String) = if (privacy && n.isNotEmpty()) n.take(2) + "•".repeat((n.length - 2).coerceIn(1, 8)) else n

    // ---- listeners -------------------------------------------------------------
    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    fun addAlertListener(l: (AlertEvent) -> Unit) { alertListeners.add(l) }
    fun removeAlertListener(l: (AlertEvent) -> Unit) { alertListeners.remove(l) }
    fun changed() { main.post { for (l in ArrayList(listeners)) l() } }
    private fun alert(e: AlertEvent) { main.post { for (l in ArrayList(alertListeners)) l(e) } }

    // ---- reporting -------------------------------------------------------------
    private fun cellOf(l: Location): Long {
        // ~500 m cells: latitude and longitude in steps of 0.005 degrees.
        val a = Math.floor(l.latitude / 0.005).toLong()
        val b = Math.floor(l.longitude / 0.005).toLong()
        return (a shl 32) xor (b and 0xFFFFFFFFL)
    }

    private val trackerTypes = setOf(DType.AIRTAG, DType.SAMSUNG_TAG, DType.GOOGLE_TAG, DType.TILE, DType.TPMS)

    // Called from the scanners (any thread). Returns the entry, or null when
    // the type is switched off or the device is muted.
    @Synchronized
    fun report(mac: String, source: String, m: Match, rssi: Int): Det? {
        if (!typeOn(m.type)) return null
        // Trackers and phones rotate their addresses; one key per address is
        // still the honest unit, as on the board.
        val key = m.type.name + "|" + mac
        if (muted(key)) return null
        val now = System.currentTimeMillis()
        var d = dets[key]
        val isNew = d == null
        val wasAway = d != null && now - d.lastSeen > 5 * 60_000
        if (d == null) {
            d = Det(key, mac, m.type, m.vendor, m.name, m.conf, source, now)
            dets[key] = d
            noteNewDevice(m.type)
            if (dets.size > MAX_LOG) dets.remove(dets.keys.first())
        } else {
            d.hits++
            d.lastSeen = now
            if (m.name.isNotEmpty()) d.name = m.name
        }
        d.rssi = rssi
        if (rssi > d.bestRssi) d.bestRssi = rssi
        val today = dayNumber(now)
        val wasRegular = d.regular() != null
        d.days.add(today)
        if (!wasRegular && d.regular() != null && !Tail.isKnown(Tail.idOf(source, mac)))
            alert(AlertEvent(d, "NEW REGULAR", "${d.type.label} ${d.vendor} is now ${d.regular()}, a neighbour: seen on ${d.days.size} days"))
        noteCollected(d.type, now)
        if (m.owner != Owner.NONE) d.owner = m.owner
        if (m.drone != null) {
            val old = d.drone
            if (old == null) d.drone = m.drone else {
                if (m.drone.serial.isNotEmpty()) old.serial = m.drone.serial
                if (m.drone.haveLoc) { old.lat = m.drone.lat; old.lon = m.drone.lon; old.altM = m.drone.altM; old.haveLoc = true }
                if (m.drone.haveOperator) { old.opLat = m.drone.opLat; old.opLon = m.drone.opLon; old.haveOperator = true }
                if (m.drone.uaType != 0) old.uaType = m.drone.uaType
            }
        }
        location?.let { l ->
            d.lat = l.latitude; d.lon = l.longitude
            d.cells.add(cellOf(l))
        }
        // TAIL CHECK's evidence: trackers alert at POSSIBLE, anything else at
        // the level set on the TAIL CHECK page.
        val known = Tail.isKnown(Tail.idOf(source, mac))
        val tracker = d.type in trackerTypes
        Tail.level(source, mac, tracker)?.let { t ->
            val need = if (tracker) Tail.POSSIBLE else Tail.alertLevel
            if (!known && !d.following && d.owner != Owner.WITH && need != 0 && t.level >= need) {
                d.following = true
                alert(AlertEvent(d, if (d.type == DType.TPMS) "SAME CAR, ${t.anchors.size} PLACES" else "MAY BE FOLLOWING YOU",
                    (if (d.type == DType.TPMS) "Tire sensor ${d.name}" else "${d.type.label} ${d.vendor}") + " · " + Tail.LEVEL_NAMES[t.level] + ": " + t.evidence()))
            }
        }
        if (known) { queueSave(); changed(); return d }
        if (isNew && alertsOn(d.type) && !quietHours()) alert(AlertEvent(d, d.type.label, d.vendor + if (d.name.isNotEmpty() && d.name != d.vendor) " · " + d.name else ""))
        else if (wasAway && watched(key)) alert(AlertEvent(d, "WATCHED DEVICE IS BACK", d.type.label + " · " + d.vendor))
        queueSave()
        changed()
        return d
    }

    // ---- days, the dex, bingo ------------------------------------------------------
    fun dayNumber(t: Long): Int {
        val tz = java.util.TimeZone.getDefault()
        return ((t + tz.getOffset(t)) / 86_400_000L).toInt()
    }
    fun weekNumber(t: Long): Int = Math.floorDiv(dayNumber(t) + 3, 7)   // weeks start on Monday

    // The first time each kind was ever caught: kept apart from the log, so
    // clearing the log does not empty the collection.
    fun firstCaught(t: DType): Long = prefs.getLong("dex_" + t.name, 0L)
    fun everCaught(t: DType): Int = prefs.getInt("dexn_" + t.name, 0)
    fun bingoMarks(week: Int): Set<String> = prefs.getStringSet("bingo_$week", emptySet())!!
    private fun noteCollected(t: DType, now: Long) {
        val e = prefs.edit()
        if (prefs.getLong("dex_" + t.name, 0L) == 0L) e.putLong("dex_" + t.name, now)
        val wk = weekNumber(now)
        val marks = bingoMarks(wk)
        if (t.name !in marks) e.putStringSet("bingo_$wk", HashSet(marks).apply { add(t.name) })
        e.apply()
    }
    private fun noteNewDevice(t: DType) { prefs.edit().putInt("dexn_" + t.name, everCaught(t) + 1).apply() }

    // Quiet hours: no alert sounds between these hours (still logged).
    fun quietHours(): Boolean {
        if (!prefs.getBoolean("quiet", false)) return false
        val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val from = prefs.getInt("quiet_from", 22); val to = prefs.getInt("quiet_to", 7)
        return if (from <= to) h in from until to else h >= from || h < to
    }

    fun clear() {
        synchronized(this) { dets.clear() }
        queueSave(); changed()
    }

    fun sorted(): List<Det> = synchronized(this) { dets.values.sortedByDescending { it.lastSeen } }

    fun counts(): Map<DType, Int> = synchronized(this) { dets.values.groupingBy { it.type }.eachCount() }

    private fun queueSave() {
        if (saveQueued) return
        saveQueued = true
        main.postDelayed({
            saveQueued = false
            val text = synchronized(this) { JSONArray(dets.values.map { it.toJson() }).toString() }
            Thread { try { logFile.writeText(text) } catch (e: Exception) { } }.start()
        }, 3000)
    }

    // ---- export ----------------------------------------------------------------
    fun exportJson(): String = synchronized(this) {
        JSONObject().apply {
            put("app", "NinjaWatch for Android"); put("exported", System.currentTimeMillis())
            put("detections", JSONArray(dets.values.map { it.toJson() }))
        }.toString(2)
    }

    fun exportCsv(): String = synchronized(this) {
        val f = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val sb = StringBuilder("type,vendor,name,address,source,confidence,first_seen,last_seen,hits,rssi,best_rssi,lat,lon,following\n")
        fun q(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
        for (d in dets.values) {
            sb.append(d.type.label).append(',').append(q(d.vendor)).append(',').append(q(d.name)).append(',')
                .append(d.mac).append(',').append(d.source).append(',').append(d.conf.label).append(',')
                .append(f.format(Date(d.firstSeen))).append(',').append(f.format(Date(d.lastSeen))).append(',')
                .append(d.hits).append(',').append(d.rssi).append(',').append(d.bestRssi).append(',')
                .append(if (d.lat.isNaN()) "" else "%.5f".format(Locale.US, d.lat)).append(',')
                .append(if (d.lon.isNaN()) "" else "%.5f".format(Locale.US, d.lon)).append(',')
                .append(d.following).append('\n')
        }
        sb.toString()
    }
}
