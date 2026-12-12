package com.ninjawatch.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    companion object {
        // The colour theme's (Look): read each time a screen is built.
        val BG: Int get() = Look.theme.bg
        val PANEL: Int get() = Look.theme.panel
        val CYAN: Int get() = Look.theme.cyan
        val PINK: Int get() = Look.theme.pink
        val PURPLE: Int get() = Look.theme.purple
        val YELLOW: Int get() = Look.theme.yellow
        val GREEN: Int get() = Look.theme.green
        const val REQ_PERMS = 1
        const val REQ_EXPORT_CSV = 2
        const val REQ_EXPORT_JSON = 3
        const val REQ_EXPORT_KML = 5
    }

    internal val main = Handler(Looper.getMainLooper())
    internal lateinit var root: FrameLayout
    private lateinit var content: FrameLayout
    private lateinit var statusText: TextView
    private lateinit var powerBtn: Button
    private val navButtons = ArrayList<Button>()
    internal var page = 0
    internal var resumed = false
    internal var extraRefresh: (() -> Unit)? = null
    internal var hunt: HuntView? = null

    // Home
    private lateinit var ninja: NinjaView
    private lateinit var countGrid: GridLayout
    private lateinit var latestText: TextView
    private var homeProblems: LinearLayout? = null
    // Log
    private lateinit var logAdapter: LogAdapter
    private var logStatus: TextView? = null
    private var showNearby = false
    // Sky
    private var radar: RadarView? = null
    private var skyStatus: TextView? = null
    private var skyDetail: TextView? = null
    private var skyAdapter: SkyAdapter? = null
    private var skyRangeBtn: Button? = null
    // Alert overlay
    private lateinit var overlay: LinearLayout
    private lateinit var overlayHead: TextView
    private lateinit var overlaySub: TextView

    private val idleLines = listOf(
        "All quiet. Too quiet.", "Watching the watchers.", "Silent. Unseen. Scanning.",
        "Nothing gets past the clan.", "Tap the log to see everything I've found.",
        "Look up: the sky tab shows what's flying.", "I sense no cameras. For now.")

    private val onChange: () -> Unit = { refresh() }
    private val onAlert: (AlertEvent) -> Unit = { e -> showAlert(e.head, e.sub, e.det.type.color, lineFor(e)) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Engine.init(this)
        Tail.init(this); Trail.init(this); Cams.init(this)
        try { BuildConfigLite.VERSION = packageManager.getPackageInfo(packageName, 0).versionName ?: "1" } catch (e: Exception) { }
        window.statusBarColor = BG
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        askPermissions()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        Engine.addListener(onChange)
        Engine.addAlertListener(onAlert)
        Sky.onUpdate = { main.post { refreshSky() } }
        if (page == 2) { Sky.screenOpen = true; Sky.start(); Sky.refreshNow() }
        Locator.start(this)
        refresh()
        main.post(ticker)
        if (Lock.needed(this)) Lock.show(this, root)
    }

    // The LOG's status line and NEARBY list move without a catch to prompt them.
    private val ticker = object : Runnable {
        override fun run() {
            if (!resumed) return
            refresh()
            main.postDelayed(this, 2000)
        }
    }

    override fun onPause() {
        resumed = false
        Sky.screenOpen = false
        Locator.stop()
        Lock.paused()
        hunt?.stopSound()
        main.removeCallbacks(ticker)
        Engine.removeListener(onChange)
        Engine.removeAlertListener(onAlert)
        Sky.onUpdate = null
        if (!Engine.scanning || !Engine.prefs().getBoolean("sky_alerts", true)) Sky.stop()
        super.onPause()
    }

    // ---- building blocks ---------------------------------------------------------
    internal fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    internal fun tv(s: String, size: Float = 16f, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); typeface = if (bold) Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) else Typeface.MONOSPACE
    }
    internal fun box(color: Int, stroke: Int = PURPLE, r: Int = 10) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(r).toFloat(); setStroke(dp(2), stroke)
    }
    internal fun btn(s: String, color: Int = CYAN, onClick: () -> Unit) = Button(this).apply {
        text = s; setTextColor(color); textSize = 14f; typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        background = box(PANEL, color, 8); isAllCaps = true
        setPadding(dp(12), dp(6), dp(12), dp(6))
        setOnClickListener { onClick() }
    }
    internal fun lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)
    internal val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    internal val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(BG) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // Top bar.
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8)); setBackgroundColor(PANEL)
        }
        top.addView(tv("NINJAWATCH", 22f, PINK, true))
        statusText = tv("", 12f, GREEN).apply { setPadding(dp(12), 0, dp(8), 0) }
        top.addView(statusText, lp(0, WRAP, 1f))
        powerBtn = btn("STOP", PINK) { togglePower() }
        top.addView(powerBtn)
        col.addView(top, lp(MATCH, WRAP))
        content = FrameLayout(this)
        col.addView(content, lp(MATCH, 0, 1f))
        // Bottom navigation.
        val nav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(PANEL); setPadding(dp(4), dp(4), dp(4), dp(4)) }
        listOf("HOME", "LOG", "SKY", "MORE", "SETTINGS").forEachIndexed { i, s ->
            val b = btn(s) { show(i) }
            navButtons.add(b)
            nav.addView(b, lp(0, WRAP, 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
        }
        col.addView(nav, lp(MATCH, WRAP))
        root.addView(col)
        buildOverlay()
        setContentView(root)
        // Android 15 draws apps edge to edge, under the status bar and the
        // navigation buttons: keep everything clear of them.
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                v.setPadding(i.left, i.top, i.right, i.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        root.requestApplyInsets()
        // After a theme change the screen is rebuilt in its new colours, back on SETTINGS.
        show(if (Engine.prefs().getBoolean("reopen_settings", false)) 4 else 0)
        Engine.prefs().edit().putBoolean("reopen_settings", false).apply()
    }

    private fun buildOverlay() {
        overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(24), dp(20), dp(24), dp(20)); visibility = View.GONE
            setOnClickListener { visibility = View.GONE }
        }
        overlayHead = tv("", 30f, PINK, true).apply { gravity = Gravity.CENTER }
        overlaySub = tv("", 18f, Color.WHITE).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(8)) }
        overlay.addView(tv("! ALERT !", 16f, YELLOW, true).apply { gravity = Gravity.CENTER })
        overlay.addView(overlayHead)
        overlay.addView(overlaySub)
        overlay.addView(tv("tap to close", 12f, PURPLE).apply { gravity = Gravity.CENTER })
        root.addView(overlay, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP).apply { setMargins(dp(16), dp(70), dp(16), 0) })
    }

    internal fun show(i: Int) {
        page = i
        val navIdx = if (i >= 10) 3 else i
        navButtons.forEachIndexed { k, b -> b.background = box(if (k == navIdx) 0xFF3A1060.toInt() else PANEL, if (k == navIdx) PINK else CYAN, 8) }
        content.removeAllViews()
        radar = null; skyStatus = null; skyDetail = null; skyAdapter = null; logStatus = null; shownPlane = null
        extraRefresh = null
        hunt?.stopSound(); hunt = null
        when (i) {
            0 -> content.addView(homePage())
            1 -> content.addView(logPage())
            2 -> { content.addView(skyPage()); Sky.screenOpen = true; Sky.start(); Sky.refreshNow() }
            3 -> content.addView(morePage())
            4 -> content.addView(settingsPage())
            else -> content.addView(extraPage(i))
        }
        if (i != 2) Sky.screenOpen = false
        if (i != 2 && !(Engine.scanning && Engine.prefs().getBoolean("sky_alerts", true))) Sky.stop()
        refresh()
    }

    // ---- HOME ------------------------------------------------------------------------
    private fun homePage(): View {
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val v = LinearLayout(this).apply { orientation = if (land) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(8)) }
        ninja = NinjaView(this).apply { clan = Ninjas.ALL[Engine.ninja.coerceIn(0, Ninjas.ALL.size - 1)]; }
        ninja.setOnClickListener { ninja.jump(); ninja.say(idleLines.random()) }
        v.addView(ninja, if (land) lp(0, MATCH, 1f) else lp(MATCH, 0, 1.1f))
        val side = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(4), dp(8), dp(4)) }
        val pc = problemCard(); homeProblems = pc
        side.addView(pc, lp(MATCH, WRAP).apply { setMargins(0, 0, 0, dp(8)) })
        fillProblems(pc)
        side.addView(tv("CAUGHT SO FAR", 14f, CYAN, true))
        countGrid = GridLayout(this).apply { columnCount = if (land) 3 else 4 }
        side.addView(countGrid, lp(MATCH, WRAP))
        side.addView(tv("LATEST", 14f, CYAN, true).apply { setPadding(0, dp(12), 0, dp(4)) })
        latestText = tv("Nothing yet.", 15f, Color.WHITE).apply { background = box(PANEL); setPadding(dp(12), dp(10), dp(12), dp(10)) }
        latestText.setOnClickListener { Engine.sorted().firstOrNull()?.let { detail(it) } }
        side.addView(latestText, lp(MATCH, WRAP))
        val sc = ScrollView(this); sc.addView(side)
        v.addView(sc, if (land) lp(0, MATCH, 1f) else lp(MATCH, 0, 1f))
        main.postDelayed({ if (page == 0) ninja.say("The ${ninja.clan.name} ninja is on guard. ${ninja.clan.about}", 6000) }, 400)
        return v
    }

    private fun refreshHome() {
        if (!::countGrid.isInitialized || page != 0) return
        homeProblems?.let { fillProblems(it) }
        val counts = Engine.counts()
        countGrid.removeAllViews()
        for (t in DType.CATALOGUE) {
            if (!Engine.typeOn(t)) continue
            val n = counts[t] ?: 0
            val chip = tv("${t.label}\n$n", 13f, if (n > 0) t.color else 0xFF666666.toInt(), n > 0).apply {
                gravity = Gravity.CENTER; background = box(PANEL, if (n > 0) t.color else 0xFF333333.toInt(), 8)
                setPadding(dp(6), dp(6), dp(6), dp(6))
            }
            countGrid.addView(chip, GridLayout.LayoutParams().apply {
                width = 0; columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f); setMargins(dp(3), dp(3), dp(3), dp(3))
            })
        }
        val d = Engine.sorted().firstOrNull()
        latestText.text = if (d == null) "Nothing yet. Keep the app open and walk around." else
            "${d.type.label}  ·  ${d.vendor}\n${if (d.name.isNotEmpty()) d.name + "\n" else ""}${ago(d.lastSeen)} · ${d.rssi} dBm${if (d.following) "\n⚠ MAY BE FOLLOWING YOU" else ""}"
        latestText.setTextColor(d?.type?.color ?: Color.WHITE)
    }

    // ---- LOG -------------------------------------------------------------------------
    private fun logPage(): View {
        val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(8)) }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bar.addView(btn("EXPORT CSV") { export(REQ_EXPORT_CSV, "ninjawatch-log.csv", "text/csv") }, lp(0, WRAP, 1f))
        bar.addView(btn("EXPORT JSON") { export(REQ_EXPORT_JSON, "ninjawatch-log.json", "application/json") }, lp(0, WRAP, 1f).apply { setMargins(dp(6), 0, dp(6), 0) })
        bar.addView(btn("CLEAR", PINK) {
            AlertDialog.Builder(this).setTitle("Clear the log?").setMessage("Everything found so far is deleted from this tablet.")
                .setPositiveButton("CLEAR") { _, _ -> Engine.clear() }.setNegativeButton("Cancel", null).show()
        }, lp(0, WRAP, 1f))
        v.addView(bar, lp(MATCH, WRAP))
        // What the scanners are doing, and a switch to everything heard nearby.
        logStatus = tv("", 12f, GREEN).apply { setPadding(dp(4), dp(8), dp(4), dp(4)) }
        v.addView(logStatus)
        val toggle = btn(if (showNearby) "SHOW CATCHES" else "SHOW ALL NEARBY (TEST)", YELLOW) {}
        toggle.setOnClickListener { showNearby = !showNearby; show(1) }
        v.addView(toggle, lp(MATCH, WRAP))
        val list = ListView(this).apply { divider = null; dividerHeight = dp(4) }
        logAdapter = LogAdapter()
        list.adapter = logAdapter
        list.setOnItemClickListener { _, _, pos, _ ->
            if (!showNearby) detail(logAdapter.items[pos])
            else logAdapter.raw.getOrNull(pos)?.let { r -> startHunt(r.mac, (if (r.name.isNotEmpty()) r.name else r.mac) + " · " + r.src) }
        }
        v.addView(list, lp(MATCH, 0, 1f))
        return v
    }

    inner class LogAdapter : BaseAdapter() {
        var items: List<Det> = emptyList()
        var raw: List<Engine.Raw> = emptyList()
        fun update() {
            if (showNearby) raw = Engine.nearby() else items = Engine.sorted()
            notifyDataSetChanged()
        }
        override fun getCount() = if (showNearby) raw.size else items.size
        override fun getItem(p: Int): Any = if (showNearby) raw[p] else items[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
            val t = (cv as? TextView) ?: tv("", 14f).apply { setPadding(dp(12), dp(8), dp(12), dp(8)) }
            if (showNearby) {
                val r = raw[p]
                t.text = "${r.src}  ${if (r.name.isNotEmpty()) Engine.showName(r.name) else "(no name)"}  ${r.rssi} dBm\n${Engine.showMac(r.mac)} · ${r.count}x · ${ago(r.last)}" +
                    if (r.what.isNotEmpty()) "\n${r.what}" else ""
                val matched = r.matched
                t.setTextColor(if (matched) PINK else 0xFFCCCCCC.toInt())
                t.background = box(PANEL, if (matched) PINK else 0xFF333333.toInt(), 8)
                return t
            }
            val d = items[p]
            val flags = (if (Engine.watched(d.key)) " ★WATCH" else "") + (if (d.following) " ⚠FOLLOWING" else "") +
                (d.regular()?.let { " · regular: $it" } ?: "") +
                (if (d.owner == Owner.AWAY) " AWAY FROM OWNER" else if (d.owner == Owner.WITH) " WITH OWNER" else "")
            t.text = "${d.type.label}$flags\n${d.vendor}${if (d.name.isNotEmpty() && d.name != d.vendor) " · " + Engine.showName(d.name) else ""}\n" +
                "${d.source} ${Engine.showMac(d.mac.take(17))} · ${d.rssi} dBm · ${d.hits}x · ${ago(d.lastSeen)}"
            t.setTextColor(d.type.color)
            t.background = box(PANEL, d.type.color, 8)
            return t
        }
    }

    internal fun detail(d: Det) {
        val dr = d.drone
        val sb = StringBuilder()
        sb.append(d.type.about).append("\n\n")
        d.regular()?.let { sb.append("A REGULAR: \"$it\", seen on ${d.days.size} different days.\n") }
        sb.append("Maker / match: ${d.vendor}\n")
        if (d.name.isNotEmpty()) sb.append("Name: ${Engine.showName(d.name)}\n")
        sb.append("Address: ${Engine.showMac(d.mac)}\nHeard over: ${d.source}\nConfidence: ${d.conf.label} (~${d.conf.pct}%)\n")
        sb.append("Signal: ${d.rssi} dBm now, ${d.bestRssi} dBm closest\nSeen ${d.hits} times, first ${ago(d.firstSeen)}, last ${ago(d.lastSeen)}\n")
        if (d.cells.size > 1) sb.append("Seen in ${d.cells.size} different places\n")
        Tail.level(d.source, d.mac, false)?.let { t -> if (t.anchors.size >= 2) sb.append("TAIL CHECK: ${Tail.LEVEL_NAMES[t.level]} · ${t.evidence()}\n") }
        Tail.whyKnown(Tail.idOf(d.source, d.mac))?.let { sb.append("Known device ($it): no alerts.\n") }
        if (d.owner == Owner.AWAY) sb.append("This tracker says it is AWAY from its owner.\n")
        if (d.owner == Owner.WITH) sb.append("This tracker says its owner is nearby.\n")
        if (dr != null) {
            sb.append("\nDRONE: ${RemoteId.uaTypeName(dr.uaType)}${if (dr.serial.isNotEmpty()) "  serial ${dr.serial}" else ""}\n")
            if (dr.haveLoc) sb.append(String.format(java.util.Locale.US, "Aircraft at %.5f, %.5f, %.0f m\n", dr.lat, dr.lon, dr.altM))
            if (dr.haveOperator) sb.append(String.format(java.util.Locale.US, "Pilot at %.5f, %.5f\n", dr.opLat, dr.opLon))
        }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), dp(8)) }
        body.addView(tv(sb.toString(), 14f, Color.WHITE))
        val grid = GridLayout(this).apply { columnCount = 3; setPadding(0, dp(10), 0, 0) }
        body.addView(grid)
        val sc = ScrollView(this); sc.addView(body)
        val dlg = AlertDialog.Builder(this).setTitle(d.type.label).setView(sc).setNegativeButton("CLOSE", null).create()
        fun act(label: String, color: Int, f: () -> Unit) {
            grid.addView(btn(label, color) { dlg.dismiss(); f() }, GridLayout.LayoutParams().apply {
                width = 0; columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f); setMargins(dp(3), dp(3), dp(3), dp(3)) })
        }
        val watched = Engine.watched(d.key)
        act(if (watched) "UNWATCH" else "WATCH", YELLOW) { Engine.setWatched(d.key, !watched) }
        if (!d.mac.startsWith("twin:")) act("HUNT", PINK) { startHunt(d.mac, "${d.type.label} · ${d.vendor}") }
        if (d.type in setOf(DType.AIRTAG, DType.SAMSUNG_TAG, DType.GOOGLE_TAG, DType.TILE) && d.source == "BLE")
            act("RING IT", GREEN) { toast("Calling the tracker..."); Ring.ring(this, d.mac) { msg -> toast(msg); if (resumed) AlertDialog.Builder(this).setMessage(msg).setPositiveButton("OK", null).show() } }
        if (dr != null && (dr.haveLoc || dr.haveOperator)) act("MAP", CYAN) {
            val la = if (dr.haveLoc) dr.lat else dr.opLat; val lo = if (dr.haveLoc) dr.lon else dr.opLon
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$la,$lo?q=$la,$lo(Drone)"))) } catch (e: Exception) { }
        }
        if (!d.lat.isNaN()) act("ON MAP", CYAN) { mapFocus = doubleArrayOf(d.lat, d.lon); show(21) }
        if ((d.type == DType.FLOCK || d.type == DType.ALPR) && !d.lat.isNaN()) act("REPORT CAMERA", PINK) { reportCamera(d) }
        if (Tail.whyKnown(Tail.idOf(d.source, d.mac)) == null) act("IT'S MINE", 0xFF888888.toInt()) { Tail.markMine(Tail.idOf(d.source, d.mac)); toast("Marked as yours: no more alerts for it") }
        act("MUTE", 0xFF888888.toInt()) { Engine.setMuted(d.key, true); synchronized(Engine) { Engine.dets.remove(d.key) }; Engine.changed() }
        dlg.show()
    }

    internal fun startHunt(mac: String, label: String) {
        huntMac = mac; huntLabel = label
        show(11)
    }
    internal var huntMac = ""
    internal var huntLabel = ""

    // ---- SKY -----------------------------------------------------------------------
    private fun skyPage(): View {
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val v = LinearLayout(this).apply { orientation = if (land) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(8)) }
        val r = RadarView(this)
        radar = r
        v.addView(r, if (land) lp(0, MATCH, 1.2f) else lp(MATCH, 0, 1.2f))
        val side = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(4), dp(4), dp(4)) }
        skyStatus = tv(Sky.status, 13f, GREEN)
        side.addView(skyStatus)
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, dp(6)) }
        skyRangeBtn = btn("${Sky.rangeNm} NM") {
            Sky.rangeNm = when (Sky.rangeNm) { 10 -> 25; 25 -> 50; 50 -> 100; else -> 10 }
            skyRangeBtn?.text = "${Sky.rangeNm} NM"; Sky.refreshNow()
        }
        bar.addView(skyRangeBtn, lp(0, WRAP, 1f))
        bar.addView(btn("REFRESH") { Sky.refreshNow() }, lp(0, WRAP, 1f).apply { setMargins(dp(6), 0, 0, 0) })
        side.addView(bar)
        skyDetail = tv("Tap a plane on the radar or in the list.", 14f, Color.WHITE).apply { background = box(PANEL); setPadding(dp(10), dp(8), dp(10), dp(8)) }
        side.addView(skyDetail, lp(MATCH, WRAP))
        val list = ListView(this).apply { divider = null; dividerHeight = dp(3) }
        val ad = SkyAdapter(); skyAdapter = ad; list.adapter = ad
        list.setOnItemClickListener { _, _, pos, _ -> val a = ad.items[pos]; r.selected = a.hex; showPlane(a) }
        side.addView(list, lp(MATCH, 0, 1f))
        side.addView(tv("Aircraft data: ADSB.lol, ODbL · routes: adsbdb.com", 10f, PURPLE))
        Routes.init(this)
        Routes.onFound = { if (page == 2) { skyAdapter?.notifyDataSetChanged(); shownPlane?.let { showPlane(it) } } }
        r.onSelect = { a -> showPlane(a) }
        v.addView(side, if (land) lp(0, MATCH, 1f) else lp(MATCH, 0, 1f))
        return v
    }

    private var shownPlane: Sky.Aircraft? = null

    private fun routeText(a: Sky.Aircraft): String {
        if (a.call.isEmpty()) return ""
        val r = Routes.get(a.call) ?: return ""
        fun ap(x: Routes.Airport) = (if (x.city.isNotEmpty()) x.city else x.name) + " (" + x.code + ")"
        return (if (r.airline.isNotEmpty()) "\n" + r.airline else "") +
            "\nFrom " + ap(r.from) + (r.via?.let { "\nVia " + ap(it) } ?: "") + "\nTo " + ap(r.to) +
            (if (!Routes.plausible(r, a)) "\n(the route on file for ${a.call} may be out of date: it's off that path)" else "")
    }

    private fun showPlane(a: Sky.Aircraft?) {
        shownPlane = a
        val t = skyDetail ?: return
        if (a == null) { t.text = "Tap a plane on the radar or in the list."; t.setTextColor(Color.WHITE); return }
        val alt = when { a.ground -> "on the ground"; a.altFt != null -> "${a.altFt} ft"; else -> "altitude unknown" }
        t.text = "${a.name()}  ${a.type}${if (a.reg.isNotEmpty() && a.reg != a.call) "  " + a.reg else ""}\n" +
            "$alt${if (a.vr != 0) (if (a.vr > 0) ", climbing " else ", descending ") + Math.abs(a.vr) + " fpm" else ""}\n" +
            "${a.gs} kt, heading ${if (a.track >= 0) a.track else 0}°" + routeText(a) +
            (if (a.hasPos) String.format(java.util.Locale.US, "\n%.1f nm %s of you", a.dist, Sky.compass8(a.bearing)) else "") +
            (if (a.squawk.isNotEmpty()) "\nSquawk ${a.squawk}" else "") +
            (if (a.flags != 0) "\n" + Sky.flagWords(a) else "") + "\nHex ${a.hex.uppercase()}"
        t.setTextColor(Sky.colorFor(a))
    }

    inner class SkyAdapter : BaseAdapter() {
        var items: List<Sky.Aircraft> = emptyList()
        fun update() { items = Sky.snapshot(); notifyDataSetChanged() }
        override fun getCount() = items.size
        override fun getItem(p: Int) = items[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
            val a = items[p]
            val t = (cv as? TextView) ?: tv("", 14f).apply { setPadding(dp(8), dp(4), dp(8), dp(4)) }
            val alt = when { a.ground -> "GND"; a.altFt != null -> if (a.altFt!! >= 18000) "FL${a.altFt!! / 100}" else "${a.altFt}"; else -> "---" }
            val dist = if (a.hasPos) String.format(java.util.Locale.US, "%.0f%s", a.dist, Sky.compass8(a.bearing)) else "--"
            val route = if (a.call.isNotEmpty()) Routes.get(a.call)?.let { Routes.short(it) } else null
            t.text = String.format(java.util.Locale.US, "%-9s %6s %5s %s", a.name(), alt, dist,
                if (a.flags != 0) Sky.flagWords(a) else if (route != null) route + " " + a.type else a.type)
            t.setTextColor(Sky.colorFor(a))
            return t
        }
    }

    private fun refreshSky() {
        skyStatus?.text = if (Engine.location == null) "Location: ${Locator.state}" else Sky.status
        skyAdapter?.update()
    }

    // ---- SETTINGS ------------------------------------------------------------------
    private fun settingsPage(): View {
        val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(24)) }
        fun head(s: String) = v.addView(tv(s, 16f, CYAN, true).apply { setPadding(0, dp(18), 0, dp(6)) })
        fun note(s: String) = v.addView(tv(s, 13f, 0xFFBBBBBB.toInt()).apply { setPadding(0, 0, 0, dp(6)) })

        head("YOUR NINJA")
        val grid = GridLayout(this).apply { columnCount = 4 }
        Ninjas.ALL.forEachIndexed { i, c ->
            val b = btn(c.name, if (i == Engine.ninja) PINK else c.band) {
                Engine.ninja = i; show(4)
            }
            grid.addView(b, GridLayout.LayoutParams().apply { width = 0; columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f); setMargins(dp(3), dp(3), dp(3), dp(3)) })
        }
        v.addView(grid)
        note(Ninjas.ALL[Engine.ninja.coerceIn(0, 6)].let { "${it.name}: ${it.about}" })

        head("BATTERY SAVER")
        note("AUTO scans at full speed while you're moving and slows down after 5 minutes in one place. Slower: Bluetooth in balanced mode, WiFi every 2 minutes, classic Bluetooth every 5.")
        val prow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (m in Power.MODES) prow.addView(btn(m, if (Power.mode == m) PINK else CYAN) { Power.mode = m; show(4) }, lp(0, WRAP, 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
        v.addView(prow)
        note(Power.describe())

        head("ALERTS")
        v.addView(CheckBox(this).apply { text = "Vibrate on alerts"; setTextColor(Color.WHITE); isChecked = Engine.vibrate; setOnCheckedChangeListener { _, c -> Engine.vibrate = c } })
        v.addView(CheckBox(this).apply {
            text = "Aircraft alerts in the background (military, police, helicopters, emergencies, low passes)"
            setTextColor(Color.WHITE); isChecked = Engine.prefs().getBoolean("sky_alerts", true)
            setOnCheckedChangeListener { _, c -> Engine.prefs().edit().putBoolean("sky_alerts", c).apply() }
        })
        note("Each kind: the first box shows it at all, the second sounds an alert when a new one turns up.")
        for (t in DType.CATALOGUE) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(CheckBox(this).apply { text = t.label; setTextColor(t.color); isChecked = Engine.typeOn(t); setOnCheckedChangeListener { _, c -> Engine.setTypeOn(t, c) } }, lp(0, WRAP, 1f))
            row.addView(CheckBox(this).apply { text = "alert"; setTextColor(Color.WHITE); isChecked = Engine.alertsOn(t); setOnCheckedChangeListener { _, c -> Engine.setAlertsOn(t, c) } })
            v.addView(row)
        }

        head("MY ALERTS")
        note("WiFi network names to alert on, separated by commas (for example: police, unit, surveillance).")
        val words = EditText(this).apply { setText(Engine.myWords.joinToString(", ")); setTextColor(Color.WHITE); setHintTextColor(0xFF777777.toInt()); hint = "words, comma separated" }
        v.addView(words)
        v.addView(btn("SAVE WORDS") { Engine.myWords = words.text.toString().split(','); toast("Saved") })

        head("LOCATION")
        note("The sky radar, wardriving and \"following you\" use this tablet's own location. Now: ${if (Engine.location != null) Locator.state else Locator.state}")
        v.addView(btn("OPEN LOCATION SETTINGS") {
            try { startActivity(Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)) } catch (e: Exception) { }
        })

        head("SKY RADAR FEED")
        note("Aircraft come from ADSB.lol, which allows 500 requests a day without a key: the radar refreshes every 30 s while open, and checks every 5 min in the background. A free key (adsb.lol → API) raises the limit.")
        val akey = EditText(this).apply { hint = "ADSB.lol API key (optional)"; setText(Engine.prefs().getString("adsb_key", "")); setTextColor(Color.WHITE); setHintTextColor(0xFF777777.toInt()) }
        akey.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { Engine.prefs().edit().putString("adsb_key", s?.toString()?.trim() ?: "").apply() }
        })
        v.addView(akey)

        head("LOOK AND FEEL")
        val styles = listOf("NEON", "CLASSIC", "RETRO 95")
        v.addView(btn("ALERT CARD: ${styles[Engine.prefs().getInt("alert_style", 0) % 3]}", YELLOW) {
            Engine.prefs().edit().putInt("alert_style", (Engine.prefs().getInt("alert_style", 0) + 1) % 3).apply(); show(4)
            showAlert("PREVIEW", "This is how alerts will look", PINK, "Like this!")
        })
        fun pickGrid(items: List<String>, current: String, cols: Int, pick: (String) -> Unit) {
            val g = GridLayout(this).apply { columnCount = cols }
            for (it in items) g.addView(btn(it, if (it == current) PINK else CYAN) { pick(it) },
                GridLayout.LayoutParams().apply { width = 0; columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f); setMargins(dp(3), dp(3), dp(3), dp(3)) })
            v.addView(g)
        }
        head("THEME")
        note("The NinjaWatch CYD's colour themes.")
        pickGrid(Look.THEMES.map { it.name }, Look.theme.name, 4) { n ->
            Engine.prefs().edit().putInt("theme", Look.THEMES.indexOfFirst { it.name == n }).apply()
            Engine.prefs().edit().putBoolean("reopen_settings", true).apply(); recreate()
        }
        head("BACKGROUND")
        note("Behind your ninja on HOME and the desk clock.")
        pickGrid(Look.BACKGROUNDS, Look.background, 4) { n -> Engine.prefs().edit().putString("bg", n).apply(); show(4) }
        head("PET")
        pickGrid(Look.PETS, Look.pet, 3) { n -> Engine.prefs().edit().putString("pet_kind", n).apply(); show(4) }
        v.addView(CheckBox(this).apply { text = "Privacy mode: hide addresses and names on screen (for screenshots)"; setTextColor(Color.WHITE); isChecked = Engine.privacy
            setOnCheckedChangeListener { _, c -> Engine.privacy = c } })

        head("QUIET HOURS")
        v.addView(CheckBox(this).apply { text = "No alerts from 22:00 to 07:00 (everything is still logged)"; setTextColor(Color.WHITE); isChecked = Engine.prefs().getBoolean("quiet", false)
            setOnCheckedChangeListener { _, c -> Engine.prefs().edit().putBoolean("quiet", c).apply() } })

        head("PIN LOCK")
        note(if (Lock.hasPin()) "A PIN is set: the app asks for it when you come back to it." else "Lock the app behind a PIN, so nobody can read the log.")
        val pinRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        pinRow.addView(btn(if (Lock.hasPin()) "CHANGE PIN" else "SET PIN", PINK) { Lock.setPin(this) { show(4) } }, lp(0, WRAP, 1f))
        if (Lock.hasPin()) pinRow.addView(btn("REMOVE PIN") { Lock.clearPin(); show(4) }, lp(0, WRAP, 1f).apply { setMargins(dp(6), 0, 0, 0) })
        v.addView(pinRow)

        head("BETTER WIFI SCANNING")
        note("Android lets apps scan WiFi only 4 times in 2 minutes. To scan more often: Settings > About tablet > tap Build number 7 times, then Settings > System > Developer options > turn OFF \"Wi-Fi scan throttling\".")

        head("ABOUT")
        note("NinjaWatch for Android ${BuildConfigLite.VERSION}. Detection lists from the NinjaWatch firmware, which is built on SquachWatch-CYD (GPL-3.0). Aircraft data from ADSB.lol (ODbL). A match says what a device's radio is, not proof of what it is doing.")
        note("Wi-Fi scans: ${Engine.scansWifi} · Bluetooth adverts heard: ${Engine.scansBle}")
        val sc = ScrollView(this); sc.addView(v)
        return sc
    }

    // ---- refresh, alerts -------------------------------------------------------------
    internal fun refresh() {
        if (!::statusText.isInitialized) return
        val n = Engine.dets.size
        statusText.text = if (Engine.scanning) "● SCANNING · $n found" else "○ STOPPED · $n found"
        statusText.setTextColor(if (Engine.scanning) GREEN else PINK)
        powerBtn.text = if (Engine.scanning) "STOP" else "START"
        extraRefresh?.invoke()
        when (page) {
            0 -> refreshHome()
            1 -> {
                if (::logAdapter.isInitialized) logAdapter.update()
                val w = if (Engine.lastWifiScan > 0) "${Engine.wifiCount} networks, scanned ${ago(Engine.lastWifiScan)}" else "not scanned yet"
                logStatus?.text = "Bluetooth: ${Engine.bleState} · ${Engine.scansBle} adverts · ${Engine.nearby().size} devices nearby\nWi-Fi: $w"
            }
            2 -> refreshSky()
        }
    }

    private fun lineFor(e: AlertEvent): String = when (e.det.type) {
        DType.FLOCK, DType.ALPR -> "Plate camera! Every car that passes gets logged."
        DType.AXON -> "Body camera nearby. It may be recording."
        DType.META -> "Camera glasses. Someone may be filming."
        DType.SKIMMER -> "Possible card skimmer! Check the card reader."
        DType.RAVEN -> "A gunshot sensor is listening here."
        DType.AIRTAG, DType.SAMSUNG_TAG, DType.GOOGLE_TAG, DType.TILE ->
            if (e.det.following) "This tracker keeps turning up with you. Check your bags and car." else "A tracker nearby. Probably someone's keys."
        DType.DRONE -> "A drone! Look up."
        DType.HACKER -> "Hacking gear in range. Stay sharp."
        DType.EVILTWIN -> "A fake hotspot? Don't join that network."
        DType.MINE -> "One of your alert words!"
        else -> "Spotted: ${e.head}"
    }

    internal fun showAlert(head: String, sub: String, color: Int, say: String) {
        if (!resumed) return
        overlayHead.text = head
        overlaySub.text = sub
        when (Engine.prefs().getInt("alert_style", 0) % 3) {
            1 -> {   // CLASSIC: a white card
                overlay.background = box(0xFFF5F5F5.toInt(), color, 6)
                overlayHead.setTextColor(color); overlaySub.setTextColor(0xFF111111.toInt())
            }
            2 -> {   // RETRO 95: a grey dialog with a bevel
                overlay.background = GradientDrawable().apply { setColor(0xFFC0C0C0.toInt()); setStroke(dp(3), 0xFF808080.toInt()) }
                overlayHead.setTextColor(0xFF000080.toInt()); overlaySub.setTextColor(0xFF000000.toInt())
            }
            else -> {
                overlay.background = box(0xF0100018.toInt(), color, 14)
                overlayHead.setTextColor(color); overlaySub.setTextColor(Color.WHITE)
            }
        }
        overlay.visibility = View.VISIBLE
        main.removeCallbacksAndMessages("overlay")
        main.postAtTime({ overlay.visibility = View.GONE }, "overlay", android.os.SystemClock.uptimeMillis() + 7000)
        if (page == 0 && ::ninja.isInitialized) { ninja.jump(); ninja.say(say) }
    }

    internal fun ago(t: Long): String {
        val s = (System.currentTimeMillis() - t) / 1000
        return when { s < 60 -> "${s}s ago"; s < 3600 -> "${s / 60}m ago"; s < 86400 -> "${s / 3600}h ago"; else -> "${s / 86400}d ago" }
    }

    internal fun toast(s: String) = android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show()

    // ---- power, permissions, export ----------------------------------------------------
    private fun togglePower() {
        if (Engine.scanning) { ScanService.stop(this); Engine.scanning = false; refresh() }
        else askPermissions()
    }

    private fun neededPermissions(): Array<String> {
        val l = ArrayList<String>()
        l.add(Manifest.permission.ACCESS_FINE_LOCATION); l.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) { l.add(Manifest.permission.BLUETOOTH_SCAN); l.add(Manifest.permission.BLUETOOTH_CONNECT); l.add(Manifest.permission.BLUETOOTH_ADVERTISE) }
        if (Build.VERSION.SDK_INT >= 33) { l.add(Manifest.permission.POST_NOTIFICATIONS); l.add(Manifest.permission.NEARBY_WIFI_DEVICES) }
        return l.filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }.toTypedArray()
    }

    private fun askPermissions() {
        val need = neededPermissions()
        if (need.isEmpty()) { startScanning(); return }
        AlertDialog.Builder(this).setTitle("NinjaWatch needs a few permissions")
            .setMessage("• Nearby devices / Bluetooth: to hear trackers, cameras, drones and skimmers.\n" +
                "• Location: Android requires it for WiFi and Bluetooth scanning, and it powers the sky radar and \"following you\". It stays on this tablet.\n" +
                "• Notifications: to alert you when something turns up.")
            .setPositiveButton("CONTINUE") { _, _ -> requestPermissions(need, REQ_PERMS) }
            .setCancelable(false).show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMS) { Locator.retry(this); startScanning() }
    }

    private fun startScanning() {
        val a = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (a != null && !a.isEnabled && (Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == android.content.pm.PackageManager.PERMISSION_GRANTED)) {
            try { startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) } catch (e: Exception) { }
        }
        ScanService.start(this)
        main.postDelayed({ refresh() }, 800)
    }

    internal fun export(req: Int, name: String, mime: String) {
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_TITLE, name)
        try { startActivityForResult(i, req) } catch (e: Exception) { toast("No file app to save with") }
    }

    @Deprecated("Activity result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == Sdr.REQ) { Sdr.onResult(resultCode, data); return }
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        val text = when (requestCode) { REQ_EXPORT_CSV -> Engine.exportCsv(); REQ_EXPORT_KML -> Tail.kml(); else -> Engine.exportJson() }
        try {
            contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
            toast("Saved")
        } catch (e: Exception) { toast("Couldn't save: ${e.message}") }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        show(page)
    }
}
