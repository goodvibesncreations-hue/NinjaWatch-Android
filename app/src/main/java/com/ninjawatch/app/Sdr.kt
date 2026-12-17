package com.ninjawatch.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

// The SDR stick (an RTL-SDR, e.g. RTL-SDR Blog V4/V4L): tire-pressure sensors
// at 315/433 MHz and aircraft at 1090 MHz, through Martin Marinov's "SDR
// driver" app, which owns the USB stick and serves its samples as rtl_tcp on
// this tablet. One stick hears one frequency at a time, so it alternates.
//
// Planes are demodulated here (ModeS). Tire sensors are decoded by rtl_433
// (github.com/merbanan/rtl_433, GPL-2.0-or-later), built for Android in the
// GitHub build and run as a program that reads the samples on its stdin.
object Sdr {
    enum class Mode(val label: String) { PLANES("PLANES"), TIRES("TIRE SENSORS"), BOTH("BOTH, TAKING TURNS") }
    const val PORT = 14423
    const val REQ = 4242
    private const val PLANE_RATE = 2_000_000
    private const val TIRE_RATE = 1_024_000

    @Volatile var connected = false
    @Volatile var status = "Not connected. Plug in the stick, then CONNECT."
    @Volatile var tuner = ""
    @Volatile var tuned: Mode? = null
    @Volatile var tpmsHeard = 0
    @Volatile var otherHeard = 0
    val recentTpms = ArrayList<String>()

    private var app: Context? = null
    private var sock: Socket? = null
    private var out: OutputStream? = null
    private var reader: Thread? = null
    private var proc: Process? = null
    private var procIn: OutputStream? = null
    private var switchAt = 0L
    private var skip = 0

    var mode: Mode
        get() = try { Mode.valueOf(Engine.prefs().getString("sdr_mode", "BOTH")!!) } catch (e: Exception) { Mode.BOTH }
        set(v) { Engine.prefs().edit().putString("sdr_mode", v.name).apply(); switchAt = 0 }
    var tireMHz: Float
        get() = Engine.prefs().getFloat("sdr_tire_mhz", 315f)
        set(v) { Engine.prefs().edit().putFloat("sdr_tire_mhz", v).apply(); stopDecoder(); switchAt = 0; if (tuned == Mode.TIRES) tuned = null }

    fun planesLive() = (connected && mode != Mode.TIRES) || PiLink.planesLive()

    // ---- connecting through the driver app -----------------------------------------
    fun start(a: Activity) {
        app = a.applicationContext
        if (connected) return
        status = "Asking the SDR driver for the stick..."
        val args = "-a 127.0.0.1 -p $PORT -s $PLANE_RATE -f 1090000000"
        try {
            a.startActivityForResult(Intent(Intent.ACTION_VIEW).setData(Uri.parse("iqsrc://$args")), REQ)
        } catch (e: ActivityNotFoundException) {
            status = "Install the free \"SDR driver\" app (Martin Marinov) from the Play Store first."
            try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=marto.rtl_tcp_andro"))) } catch (e2: Exception) { }
        }
    }

    fun onResult(resultCode: Int, data: Intent?) {
        if (resultCode != Activity.RESULT_OK) {
            val why = data?.getStringExtra("detailed_exception_message") ?: data?.getStringExtra("marto.rtl_tcp_andro.RtlTcpExceptionId.DETAILED_EXCEPTION_MESSAGE")
            status = "The driver couldn't open the stick" + (if (why != null) ": $why" else ". Is it plugged in, and did you allow USB access?")
            return
        }
        reader = Thread { run() }.apply { name = "sdr"; isDaemon = true; start() }
    }

    fun stop() {
        connected = false
        try { sock?.close() } catch (e: Exception) { }
        stopDecoder()
        tuned = null
        status = "Disconnected."
    }

    private fun cmd(c: Int, v: Int) {
        val o = out ?: return
        val b = byteArrayOf(c.toByte(), (v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
        try { synchronized(o) { o.write(b); o.flush() } } catch (e: Exception) { }
    }

    private fun readFully(i: InputStream, b: ByteArray): Boolean {
        var k = 0
        while (k < b.size) { val r = i.read(b, k, b.size - k); if (r < 0) return false; k += r }
        return true
    }

    private fun run() {
        var s: Socket? = null
        for (attempt in 0 until 20) {
            try { s = Socket().apply { connect(InetSocketAddress("127.0.0.1", PORT), 1000); tcpNoDelay = true }; break }
            catch (e: Exception) { Thread.sleep(300) }
        }
        if (s == null) { status = "The driver started but would not take a connection."; return }
        sock = s; out = s.getOutputStream()
        val input = s.getInputStream()
        val head = ByteArray(12)
        if (!readFully(input, head) || String(head, 0, 4) != "RTL0") { status = "That isn't an rtl_tcp stream."; s.close(); return }
        tuner = when (((head[4].toInt() and 255) shl 24) or ((head[5].toInt() and 255) shl 16) or ((head[6].toInt() and 255) shl 8) or (head[7].toInt() and 255)) {
            1 -> "E4000"; 2 -> "FC0012"; 3 -> "FC0013"; 4 -> "FC2580"; 5 -> "R820T/R860"; 6 -> "R828D"; else -> "unknown tuner"
        }
        connected = true
        cmd(0x03, 1)          // manual gain
        cmd(0x04, 402)        // 40.2 dB: strong enough for both, without overload in town
        cmd(0x08, 0)          // RTL AGC off
        val buf = ByteArray(65536)
        var lastExpire = 0L
        try {
            while (connected) {
                schedule()
                val n = input.read(buf)
                if (n < 0) break
                if (skip > 0) { skip--; continue }       // settling after a retune
                when (tuned) {
                    Mode.PLANES -> ModeS.samples(buf, n)
                    Mode.TIRES -> feedDecoder(buf, n)
                    else -> {}
                }
                val now = System.currentTimeMillis()
                if (now - lastExpire > 5000) { lastExpire = now; Sky.expire(); Sky.onUpdate?.invoke() }
            }
        } catch (e: Exception) { }
        connected = false
        tuned = null
        stopDecoder()
        status = "The stick disconnected. CONNECT again to resume."
        try { s.close() } catch (e: Exception) { }
    }

    // Which band now: the chosen one, or taking turns (planes 30 s, tires 60 s:
    // a moving car's sensors send about once a minute).
    private fun schedule() {
        val now = System.currentTimeMillis()
        val want = when (mode) {
            Mode.PLANES -> Mode.PLANES
            Mode.TIRES -> Mode.TIRES
            Mode.BOTH -> if (tuned == null || now >= switchAt) (if (tuned == Mode.PLANES) Mode.TIRES else Mode.PLANES) else tuned!!
        }
        if (want == tuned) return
        if (want == Mode.PLANES) {
            cmd(0x02, PLANE_RATE); cmd(0x01, 1_090_000_000); ModeS.reset()
            switchAt = now + 30_000
        } else {
            startDecoder()
            cmd(0x02, TIRE_RATE); cmd(0x01, (tireMHz * 1_000_000).toInt())
            switchAt = now + 60_000
        }
        tuned = want
        skip = 3
        status = "Connected ($tuner) · listening for ${if (want == Mode.PLANES) "planes at 1090 MHz" else "tire sensors at ${tireMHz} MHz"}"
    }

    // ---- rtl_433 ---------------------------------------------------------------------
    private fun startDecoder() {
        if (proc != null) return
        val ctx = app ?: return
        val exe = File(ctx.applicationInfo.nativeLibraryDir, "librtl433.so")
        if (!exe.exists()) { status = "This build has no tire decoder for this tablet's processor."; return }
        try {
            val p = ProcessBuilder(exe.path, "-r", "cu8:-", "-s", "${TIRE_RATE / 1000}k", "-f", "${tireMHz}M",
                "-F", "json", "-M", "level", "-M", "time:unix")
                .redirectError(File(ctx.cacheDir, "rtl433.log"))
                .start()
            proc = p; procIn = p.outputStream
            Thread { readDecoder(p.inputStream) }.apply { name = "rtl433"; isDaemon = true; start() }
        } catch (e: Exception) { status = "Couldn't start the tire decoder: ${e.message}" }
    }

    private fun stopDecoder() {
        try { procIn?.close() } catch (e: Exception) { }
        proc?.destroy()
        proc = null; procIn = null
    }

    private fun feedDecoder(b: ByteArray, n: Int) {
        val o = procIn ?: return
        try { o.write(b, 0, n) } catch (e: Exception) { stopDecoder() }
    }

    private fun readDecoder(i: InputStream) {
        i.bufferedReader().forEachLine { line -> rtl433Line(line) }
    }

    // One rtl_433 JSON line, from the stick here or from the NinjaWatch Pi.
    fun rtl433Line(line: String) {
        run {
            val j = try { JSONObject(line) } catch (e: Exception) { return }
            val model = j.optString("model", "device")
            val id = j.opt("id")?.toString() ?: ""
            val rssi = j.optDouble("rssi", -60.0).toInt()
            val isTire = j.optString("type") == "TPMS" || model.contains("TPMS", ignoreCase = true)
            if (isTire && id.isNotEmpty()) {
                tpmsHeard++
                val psi = when {
                    j.has("pressure_PSI") -> String.format("%.0f psi", j.getDouble("pressure_PSI"))
                    j.has("pressure_kPa") -> String.format("%.0f psi", j.getDouble("pressure_kPa") * 0.145038)
                    j.has("pressure_bar") -> String.format("%.0f psi", j.getDouble("pressure_bar") * 14.5038)
                    else -> ""
                }
                val temp = if (j.has("temperature_C")) String.format(" %.0f°C", j.getDouble("temperature_C")) else ""
                val key = "tpms:$model:$id"
                val desc = "ID $id" + (if (psi.isNotEmpty()) " · $psi" else "") + temp
                Engine.heard(key, "$model $desc", rssi, "TIRE SENSOR $model", "SDR", true)
                Engine.report(key, "SDR", Match(DType.TPMS, model, Conf.HIGH, desc), rssi)
                synchronized(recentTpms) {
                    recentTpms.add(0, "$model · $desc")
                    while (recentTpms.size > 30) recentTpms.removeAt(recentTpms.size - 1)
                }
            } else {
                otherHeard++
                Engine.heard("rf:$model:$id", model + if (id.isNotEmpty()) " $id" else "", rssi, "RF $model", "SDR", false)
            }
        }
    }
}
