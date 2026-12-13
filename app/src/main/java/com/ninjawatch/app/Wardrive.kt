package com.ninjawatch.app

import android.content.Context
import android.os.Build
import android.util.Base64
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

// WARDRIVE: every WiFi network and Bluetooth device heard, with where, in
// WiGLE's CSV format (the same format the NinjaWatch board writes), so it can
// go on wigle.net's map. One file per day; each device once per file.
object Wardrive {
    private var dir: File? = null
    private var file: File? = null
    private var fileDay = -1
    private val seen = HashSet<String>()
    var rows = 0
        private set

    fun init(c: Context) { if (dir == null) dir = File(c.filesDir, "wardrive").apply { mkdirs() } }

    var on: Boolean
        get() = Engine.prefs().getBoolean("wardrive", false)
        set(v) { Engine.prefs().edit().putBoolean("wardrive", v).apply() }

    fun files(): List<File> = dir?.listFiles()?.filter { it.name.endsWith(".csv") }?.sortedByDescending { it.name } ?: emptyList()

    private fun header(): String =
        "WigleWifi-1.6,appRelease=${BuildConfigLite.VERSION},model=${Build.MODEL},release=${Build.VERSION.RELEASE}," +
        "device=NinjaWatch-Android,display=NinjaWatch,board=${Build.BOARD},brand=${Build.BRAND},star=Sol,body=3,subBody=0\n" +
        "MAC,SSID,AuthMode,FirstSeen,Channel,Frequency,RSSI,CurrentLatitude,CurrentLongitude,AltitudeMeters,AccuracyMeters,RCOIs,MfgrId,Type\n"

    private fun channelOf(f: Int): Int = when {
        f in 2412..2472 -> (f - 2407) / 5
        f == 2484 -> 14
        f in 5160..5885 -> (f - 5000) / 5
        f in 5955..7115 -> (f - 5950) / 5
        else -> 0
    }

    @Synchronized
    fun record(mac: String, ssid: String, auth: String, freq: Int, rssi: Int, type: String) {
        if (!on) return
        val d = dir ?: return
        val l = Engine.location ?: return
        if (l.provider == "manual" || System.currentTimeMillis() - l.time > 60_000) return
        val now = System.currentTimeMillis()
        val day = Engine.dayNumber(now)
        if (day != fileDay || file == null) {
            fileDay = day; seen.clear()
            val name = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(now))
            file = File(d, "wardrive-$name.csv").also { if (!it.exists()) it.writeText(header()) }
        }
        if (!seen.add(type + mac)) return
        val utc = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        fun q(s: String) = if (s.contains(',') || s.contains('"')) "\"" + s.replace("\"", "\"\"") + "\"" else s
        val line = listOf(mac, q(ssid), q(auth), utc.format(Date(now)), if (type == "WIFI") channelOf(freq).toString() else "0",
            freq.toString(), rssi.toString(), "%.7f".format(Locale.US, l.latitude), "%.7f".format(Locale.US, l.longitude),
            "%.1f".format(Locale.US, l.altitude), "%.1f".format(Locale.US, l.accuracy), "", "", type).joinToString(",")
        try { file?.appendText(line + "\n"); rows++ } catch (e: Exception) { }
    }

    // Upload to WiGLE with the account's API name and token (wigle.net/account).
    fun upload(f: File, apiName: String, apiToken: String): String {
        val boundary = "----ninjawatch" + System.currentTimeMillis()
        return try {
            val c = URL("https://api.wigle.net/api/v2/file/upload").openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 15000; c.readTimeout = 60000
            val auth = Base64.encodeToString("$apiName:$apiToken".toByteArray(), Base64.NO_WRAP)
            c.setRequestProperty("Authorization", "Basic $auth")
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            c.outputStream.use { o ->
                o.write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"${f.name}\"\r\nContent-Type: text/csv\r\n\r\n".toByteArray())
                o.write(f.readBytes())
                o.write("\r\n--$boundary--\r\n".toByteArray())
            }
            val code = c.responseCode
            val body = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            c.disconnect()
            when {
                code == 401 || code == 403 -> "WiGLE refused the API name and token. Copy them again from wigle.net/account."
                code in 200..299 && body.contains("\"success\":true") -> "Sent ${f.name} to WiGLE. It appears at wigle.net/uploads once processed."
                else -> "WiGLE answered $code: ${body.take(120)}"
            }
        } catch (e: Exception) { "Couldn't reach WiGLE: ${e.message}" }
    }

    // ---- WDGoWars (wdgwars.pl): the wardriving game ------------------------------------
    // Same WiGLE 1.6 files; the key comes from wdgwars.pl/profile, "Generate API key".
    // Endpoints as the game's own Pineapple Pager payload uses them:
    //   GET  /api/me          X-API-Key   who you are, your counts, gang, badges
    //   POST /api/upload-csv  X-API-Key   multipart field "file"
    private const val WDG = "https://wdgwars.pl/api"

    class WdgMe(val ok: Boolean, val text: String, val badges: List<String>)

    fun wdgMe(key: String): WdgMe {
        if (key.isBlank()) return WdgMe(false, "Paste your WDGoWars API key first.", emptyList())
        return try {
            val c = URL("$WDG/me").openConnection() as HttpURLConnection
            c.connectTimeout = 15000; c.readTimeout = 20000
            c.setRequestProperty("X-API-Key", key); c.setRequestProperty("User-Agent", "NinjaWatch-Android")
            val code = c.responseCode
            val body = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code == 401 || code == 403) return WdgMe(false, "WDGoWars refused that key. Generate a new one at wdgwars.pl/profile.", emptyList())
            if (code !in 200..299) return WdgMe(false, "WDGoWars answered $code.", emptyList())
            val o = org.json.JSONObject(body)
            val badges = ArrayList<String>()
            o.optJSONArray("badges")?.let { for (i in 0 until it.length()) badges.add(it.optString(i)) }
            val text = "Signed in as ${if (o.isNull("username")) "?" else o.optString("username", "?")}" + (if (o.isNull("gang") || o.optString("gang").isEmpty()) " · no gang yet" else " · gang ${o.optString("gang")}") +
                "\nWiFi ${o.optInt("wifi")} · Bluetooth ${o.optInt("ble")}" +
                (if (o.has("aircraft")) " · aircraft ${o.optInt("aircraft")}" else "") +
                (if (o.has("total")) " · total ${o.optInt("total")}" else "") +
                (if (badges.isNotEmpty()) "\nBadges: " + badges.joinToString(", ") else "")
            WdgMe(true, text, badges)
        } catch (e: Exception) { WdgMe(false, "Couldn't reach WDGoWars: ${e.message}", emptyList()) }
    }

    fun wdgUpload(f: File, key: String): String {
        val boundary = "----ninjawatch" + System.currentTimeMillis()
        return try {
            val c = URL("$WDG/upload-csv").openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 15000; c.readTimeout = 120000
            c.setRequestProperty("X-API-Key", key); c.setRequestProperty("User-Agent", "NinjaWatch-Android")
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            c.outputStream.use { o ->
                o.write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"${f.name}\"\r\nContent-Type: text/csv\r\n\r\n".toByteArray())
                o.write(f.readBytes())
                o.write("\r\n--$boundary--\r\n".toByteArray())
            }
            val code = c.responseCode
            val body = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            c.disconnect()
            when {
                code == 401 || code == 403 -> "WDGoWars refused the key. Generate a new one at wdgwars.pl/profile."
                code == 413 -> "${f.name} is too big for one upload."
                code == 429 -> "WDGoWars says slow down: try again in a few minutes."
                code in 200..299 -> {
                    val o = try { org.json.JSONObject(body) } catch (e: Exception) { org.json.JSONObject() }
                    val bits = listOf("imported", "captured", "updated", "duplicates", "no_gps", "bad_rows", "cooldown")
                        .filter { o.optInt(it, 0) != 0 }.joinToString("  ") { "${it.replace('_', ' ')} ${o.optInt(it)}" }
                    "Sent ${f.name} to WDGoWars." + (if (bits.isNotEmpty()) "\n$bits" else "")
                }
                else -> "WDGoWars answered $code: ${body.take(120)}"
            }
        } catch (e: Exception) { "Couldn't reach WDGoWars: ${e.message}" }
    }
}
