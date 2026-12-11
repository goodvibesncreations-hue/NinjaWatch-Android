package com.ninjawatch.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

// CYD LINK: the tablet joins the NinjaWatch boards' squad over Bluetooth, the
// same way a board does. Messages both ways, heads-ups both ways, and the
// tablet's own alerts (tire sensors, planes, trackers following you) sent to
// the CYD's screen. Nothing new on the board: it already reads a phone.
//
// On the air, from one advertising set so the address stays the same:
//   advert        presence (who we are), then a frame, then presence...
//   scan response whichever of the two the advert is not carrying
// A board scanning actively gets both every time; one scanning passively (it
// does in a busy room) still gets both, a moment apart.
object Squad {
    class Board(val address: String) {
        var name = ""; var outfit = 0; var rssi = -100; var last = 0L
        var member = false          // its hello opened with our phrase
        var phone = false; var id = ByteArray(4)
    }
    class Msg(val from: String, val text: String, val at: Long, val mine: Boolean)

    val CLAN_OUTFIT = intArrayOf(0, 4, 22, 23, 24, 25, 26)   // the tablet's clans, as board outfits
    private const val DWELL_MS = 800L
    private const val HELLO_MS = 120_000L

    private val main = Handler(Looper.getMainLooper())
    private lateinit var ctx: Context
    private var ccm: MeshCodec.Ccm? = null
    var phrase = ""; private set
    val boards = LinkedHashMap<String, Board>()
    val inbox = ArrayList<Msg>()
    var status = "off"; private set
    var onMessage: ((String, String) -> Unit)? = null     // from, text: for a notification
    var onChange: (() -> Unit)? = null

    // Replay and reassembly, per sender.
    private val lastCtr = HashMap<String, Int>()
    private class Asm(val base: Int, val total: Int) { val seg = arrayOfNulls<String>(3) }
    private val asm = HashMap<String, Asm>()

    // Outgoing: groups of frames, each group on the air for its time.
    private class Out(val frames: List<ByteArray>, val ms: Long)
    private val queue = ArrayList<Out>()
    private var cur: Out? = null
    private var curUntil = 0L
    private var step = 0
    private var lastHello = 0L
    private var lastFix = 0L
    private val told = HashMap<String, Long>()

    private var set: AdvertisingSet? = null
    private var starting = false
    private var running = false
    private var noName = false

    private fun p() = Engine.prefs()
    val on get() = p().getBoolean("sq_on", false)
    val sendAlerts get() = p().getBoolean("sq_alerts", true)
    val sendSky get() = p().getBoolean("sq_sky", true)
    val shareFix get() = p().getBoolean("sq_fix", true)
    val myName get() = p().getString("sq_name", "TABLET") ?: "TABLET"

    fun init(c: Context) {
        if (::ctx.isInitialized) return
        ctx = c.applicationContext
        phrase = p().getString("sq_phrase", "") ?: ""
        p().getString("sq_key", null)?.let { ccm = MeshCodec.Ccm(Base64.decode(it, Base64.NO_WRAP)) }
        try {
            val a = JSONArray(p().getString("sq_inbox", "[]"))
            for (i in 0 until a.length()) a.getJSONObject(i).let { inbox.add(Msg(it.getString("f"), it.getString("t"), it.getLong("a"), it.getBoolean("m"))) }
        } catch (e: Exception) { }
    }

    private fun id(): ByteArray {
        val s = p().getString("sq_id", null)
        if (s != null) return Base64.decode(s, Base64.NO_WRAP)
        val b = ByteArray(4).also { SecureRandom().nextBytes(it) }
        p().edit().putString("sq_id", Base64.encodeToString(b, Base64.NO_WRAP)).apply()
        return b
    }

    // Counters never repeat under one key: the next one is saved before use.
    // A fresh tablet starts somewhere in [4M, 8M), like a fresh board.
    private fun take(n: Int): Int {
        var c = p().getInt("sq_ctr", -1)
        if (c < 0) c = 0x400000 + SecureRandom().nextInt(0x3FFFFF)
        if (c + n > MeshCodec.COUNTER_MAX) return -1
        p().edit().putInt("sq_ctr", c + n).commit()
        return c
    }

    // ---- setup ------------------------------------------------------------------------
    // Stretches the phrase off the main thread (20,000 rounds) and reports back.
    fun setPhrase(text: String, done: (String?) -> Unit) {
        val ph = MeshCodec.checkPhrase(text) ?: run { done("That isn't five words from the NinjaWatch word list. Copy them from the CYD exactly."); return }
        Thread {
            val key = MeshCodec.deriveKey(ph)
            main.post {
                p().edit().putString("sq_phrase", ph).putString("sq_key", Base64.encodeToString(key, Base64.NO_WRAP)).apply()
                phrase = ph; ccm = MeshCodec.Ccm(key)
                lastCtr.clear(); asm.clear(); for (b in boards.values) b.member = false
                lastHello = 0
                done(null); changed()
            }
        }.start()
    }

    fun forget() {
        p().edit().remove("sq_phrase").remove("sq_key").apply()
        phrase = ""; ccm = null; queue.clear(); cur = null; changed()
    }

    fun setOn(v: Boolean) { p().edit().putBoolean("sq_on", v).apply(); if (v && Engine.scanning) start() else if (!v) stop() }
    fun set(key: String, v: Boolean) { p().edit().putBoolean(key, v).apply() }
    fun setName(n: String) {
        val clean = n.uppercase().filter { it.code in 0x20..0x7E }.trim().take(MeshCodec.NAME_LEN)
        p().edit().putString("sq_name", clean).apply(); noName = false
        restart()
    }

    private fun changed() { main.post { onChange?.invoke() } }

    // ---- the radio --------------------------------------------------------------------
    fun start() {
        if (!::ctx.isInitialized || !on) return
        running = true
        main.removeCallbacks(tick); main.post(tick)
    }

    fun stop() {
        running = false
        main.removeCallbacks(tick)
        stopAdv()
        status = "off"; changed()
    }

    private fun restart() { if (running) { stopAdv(); main.removeCallbacks(tick); main.post(tick) } }

    private fun canAdvertise(): Boolean =
        Build.VERSION.SDK_INT < 31 || ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun presence(): ByteArray {
        val clan = Engine.ninja.coerceIn(0, CLAN_OUTFIT.size - 1)
        return MeshCodec.encodePresence(MeshCodec.Peer(0, CLAN_OUTFIT[clan], 0, if (noName) "" else myName, phone = true, id = id()))
    }

    private fun data(payload: ByteArray?): AdvertiseData {
        val b = AdvertiseData.Builder().setIncludeDeviceName(false).setIncludeTxPowerLevel(false)
        if (payload != null) b.addManufacturerData(MeshCodec.COMPANY, payload)
        return b.build()
    }

    private val advCb = object : AdvertisingSetCallback() {
        override fun onAdvertisingSetStarted(s: AdvertisingSet?, txPower: Int, st: Int) {
            starting = false
            if (st == ADVERTISE_SUCCESS && s != null) { set = s; status = "on the air"; changed(); return }
            if (st == ADVERTISE_FAILED_DATA_TOO_LARGE && !noName) { noName = true; main.post(tick); return }
            status = "could not advertise (code $st)"; changed()
        }
        override fun onAdvertisingSetStopped(s: AdvertisingSet?) { if (s == set) set = null }
    }

    @SuppressLint("MissingPermission")
    private fun startAdv() {
        if (set != null || starting) return
        val a = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter ?: run { status = "no Bluetooth"; return }
        if (!a.isEnabled) { status = "Bluetooth is off"; return }
        if (!canAdvertise()) { status = "needs the Nearby devices permission"; return }
        val adv = a.bluetoothLeAdvertiser ?: run { status = "this tablet can't send Bluetooth adverts"; return }
        val params = AdvertisingSetParameters.Builder()
            .setLegacyMode(true).setConnectable(false).setScannable(true)
            .setInterval(AdvertisingSetParameters.INTERVAL_LOW)
            .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH).build()
        try { starting = true; adv.startAdvertisingSet(params, data(presence()), data(null), null, null, advCb); status = "starting" }
        catch (e: Exception) { starting = false; status = "could not advertise: ${e.javaClass.simpleName}" }
    }

    @SuppressLint("MissingPermission")
    private fun stopAdv() {
        try {
            val a = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
            a?.bluetoothLeAdvertiser?.stopAdvertisingSet(advCb)
        } catch (e: Exception) { }
        set = null; starting = false
    }

    private val tick = object : Runnable {
        @SuppressLint("MissingPermission")
        override fun run() {
            if (!running) return
            val now = System.currentTimeMillis()
            startAdv()
            for (k in boards.keys.toList()) if (now - boards[k]!!.last > 10 * 60_000) boards.remove(k)
            val c = ccm
            // Something to say? Housekeeping first when the queue is empty.
            if (cur != null && now > curUntil) cur = null
            if (cur == null && queue.isEmpty() && c != null) {
                if (now - lastHello > HELLO_MS) { lastHello = now; frame { ctr -> MeshCodec.sealHello(c, MeshCodec.phoneMac(id()), ctr, now / 1000) }?.let { queue.add(Out(listOf(it), 6_000)) } }
                else if (shareFix && now - lastFix > HELLO_MS) {
                    lastFix = now
                    Engine.location?.let { l -> if (now - l.time < 5 * 60_000)
                        frame { ctr -> MeshCodec.sealFix(c, MeshCodec.phoneMac(id()), ctr, l.latitude, l.longitude, l.accuracy.toInt()) }?.let { queue.add(Out(listOf(it), 6_000)) } }
                }
            }
            if (cur == null && queue.isNotEmpty()) { cur = queue.removeAt(0); curUntil = now + cur!!.ms; step = 0 }
            val s = set
            if (s != null) {
                val pres = presence()
                val o = cur
                try {
                    if (o == null) { s.setAdvertisingData(data(pres)); s.setScanResponseData(data(null)) }
                    else {
                        val f = o.frames[(step / 2) % o.frames.size]
                        if (step % 2 == 0) { s.setAdvertisingData(data(pres)); s.setScanResponseData(data(f)) }
                        else { s.setAdvertisingData(data(f)); s.setScanResponseData(data(pres)) }
                        step++
                    }
                } catch (e: Exception) { }
            }
            main.postDelayed(this, DWELL_MS)
        }
    }

    private fun frame(f: (Int) -> ByteArray?): ByteArray? { val c = take(1); return if (c < 0) null else f(c) }

    // ---- sending ------------------------------------------------------------------------
    // Null when sent, otherwise why not.
    fun send(text: String, log: Boolean = true): String? {
        val c = ccm ?: return "Set the squad phrase first"
        if (!on) return "Turn the CYD link on first"
        val t = MeshCodec.cleanText(text)
        val n = MeshCodec.textParts(t)
        if (n == 0) return "Nothing to send"
        val base = take(n)
        if (base < 0) return "Out of message numbers: set a new phrase"
        val frames = (0 until n).mapNotNull { MeshCodec.sealTextPart(c, MeshCodec.phoneMac(id()), base + it, t, it, n) }
        queue.add(Out(frames, if (n == 1) 12_000L else 20_000L))
        if (queue.size > 6) queue.removeAt(0)
        if (log) addMsg(Msg(myName, t, System.currentTimeMillis(), true))
        return null
    }

    fun sendCanned(i: Int): String? {
        val c = ccm ?: return "Set the squad phrase first"
        if (!on) return "Turn the CYD link on first"
        val f = frame { ctr -> MeshCodec.sealCanned(c, MeshCodec.phoneMac(id()), ctr, i) } ?: return "Could not send"
        queue.add(Out(listOf(f), 12_000L))
        addMsg(Msg(myName, MeshTables.CANNED[i], System.currentTimeMillis(), true))
        return null
    }

    // The board raises these as heads-ups; the rest go as a short text.
    private val headsUpTypes = setOf(DType.FLOCK, DType.AXON, DType.SKIMMER, DType.RAVEN, DType.ALPR, DType.DEAUTH, DType.EVILTWIN, DType.HACKER)

    // The tablet caught something: tell the CYD. Each device once in ten minutes.
    fun forward(e: AlertEvent) {
        if (!on || !sendAlerts || ccm == null) return
        if (e.head == "NEW REGULAR") return
        val now = System.currentTimeMillis()
        val key = e.det.key + "|" + e.head
        if ((told[key] ?: 0L) > now - 10 * 60_000) return
        told[key] = now
        val c = ccm!!
        if (e.head == e.det.type.label && e.det.type in headsUpTypes) {
            val mac = MeshCodec.macOf(e.det.mac) ?: ByteArray(6)
            frame { ctr -> MeshCodec.sealHeadsUp(c, MeshCodec.phoneMac(id()), ctr, e.det.type.ordinal, e.det.rssi, mac.copyOfRange(3, 6)) }
                ?.let { queue.add(Out(listOf(it), 9_000L)) }
            return
        }
        val text = if (e.head == e.det.type.label) e.det.type.label + " " + e.det.vendor else e.head + " " + e.det.type.label
        send(text, log = false)
    }

    fun forwardSky(head: String) { if (on && sendSky && ccm != null) send("SKY $head", log = false) }

    // ---- receiving ----------------------------------------------------------------------
    // Every Bluetooth scan result passes through here. True when it was one of ours.
    fun onAdvert(address: String, raw: ByteArray, rssi: Int): Boolean {
        val ps = MeshCodec.payloads(raw)
        if (ps.isEmpty()) return false
        var ours = false
        for (pl in ps) {
            val peer = MeshCodec.decodePresence(pl) ?: continue
            ours = true
            val b = boards.getOrPut(address) { Board(address) }
            b.name = peer.name.ifEmpty { NICKS.getOrElse(peer.nick) { "NINJA" } }
            b.outfit = peer.outfit; b.rssi = rssi; b.last = System.currentTimeMillis()
            b.phone = peer.phone; b.id = peer.id
        }
        val c = ccm
        for (pl in ps) {
            if (!MeshCodec.isFrame(pl)) continue
            ours = true
            if (c != null) openFrame(c, address, pl)
        }
        if (ours) changed()
        return ours
    }

    // The board's own nickname table (squachy.cpp NICKNAMES), by index.
    private val NICKS = listOf("NINJA", "BIGSY", "FOOTS", "STOMPER", "SHADOW", "TRACKER", "CHONK", "KAGE", "SHINOBI", "SASSY")

    private fun openFrame(c: MeshCodec.Ccm, address: String, f: ByteArray) {
        val h = MeshCodec.header(f) ?: return
        val b = boards[address]
        // A board seals under its address; another phone under its identity.
        val mac = if (b != null && b.phone) MeshCodec.phoneMac(b.id) else (MeshCodec.macOf(address) ?: return)
        val who = mac.joinToString("") { String.format("%02X", it) }
        if (h.counter <= (lastCtr[who] ?: -1)) return
        val from = b?.name?.ifEmpty { null } ?: "CYD"
        val now = System.currentTimeMillis()
        when (h.kind) {
            MeshCodec.KIND_TEXT -> {
                val tp = MeshCodec.openTextPart(c, mac, f) ?: return
                b?.member = true
                val base = tp.counter - tp.part
                var a = asm[who]
                if (a == null || a.base != base || a.total != tp.total) { a = Asm(base, tp.total); asm[who] = a }
                a.seg[tp.part] = tp.chars
                if ((0 until a.total).all { a.seg[it] != null }) {
                    asm.remove(who)
                    lastCtr[who] = base + a.total - 1
                    val text = (0 until a.total).joinToString("") { a.seg[it]!! }
                    addMsg(Msg(from, text, now, false)); main.post { onMessage?.invoke(from, text) }
                }
            }
            MeshCodec.KIND_CANNED -> {
                val pt = MeshCodec.open(c, mac, f, MeshCodec.KIND_CANNED, 1) ?: return
                b?.member = true; lastCtr[who] = h.counter
                val i = pt[0].toInt() and 0xFF
                val text = MeshTables.CANNED.getOrElse(i) { "(a line this app doesn't have yet)" }
                addMsg(Msg(from, text, now, false)); main.post { onMessage?.invoke(from, text) }
            }
            MeshCodec.KIND_HEADSUP -> {
                val pt = MeshCodec.open(c, mac, f, MeshCodec.KIND_HEADSUP, 5) ?: return
                b?.member = true; lastCtr[who] = h.counter
                val t = DType.values().getOrNull(pt[0].toInt() and 0xFF)
                val text = "HEADS-UP: ${t?.label ?: "SOMETHING"} at ${pt[1].toInt()} dBm"
                addMsg(Msg(from, text, now, false)); main.post { onMessage?.invoke(from, text) }
            }
            MeshCodec.KIND_HELLO -> {
                val len = f.size - MeshCodec.HDR_LEN - MeshCodec.TAG_LEN
                if (len < 1 || len > 9) return
                MeshCodec.open(c, mac, f, MeshCodec.KIND_HELLO, len) ?: return
                b?.member = true; lastCtr[who] = h.counter
            }
            MeshCodec.KIND_EMOTE -> {
                val pt = MeshCodec.open(c, mac, f, MeshCodec.KIND_EMOTE, 2) ?: return
                b?.member = true; lastCtr[who] = h.counter
                val names = listOf("waves", "high-fives you", "dances", "plays rock-paper-scissors", "throws a snowball", "says BOO")
                addMsg(Msg(from, "* " + (names.getOrNull(pt[0].toInt()) ?: "does something") + " *", now, false))
            }
            else -> { }   // reads, positions, invites, updates: not for the tablet
        }
    }

    private fun addMsg(m: Msg) {
        inbox.add(m)
        while (inbox.size > 100) inbox.removeAt(0)
        val a = JSONArray()
        for (x in inbox.takeLast(50)) a.put(JSONObject().put("f", x.from).put("t", x.text).put("a", x.at).put("m", x.mine))
        p().edit().putString("sq_inbox", a.toString()).apply()
        changed()
    }

    fun clearInbox() { inbox.clear(); p().edit().remove("sq_inbox").apply(); changed() }
}
