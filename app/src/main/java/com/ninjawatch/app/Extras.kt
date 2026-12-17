package com.ninjawatch.app

import android.app.AlertDialog
import android.content.res.Configuration
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// The MORE menu and its screens: scanner, hunt, desk clock, terminal, the
// collection book, bingo, the diary and wardriving.

fun MainActivity.morePage(): View {
    val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(12)) }
    v.addView(tv("MORE", 18f, MainActivity.CYAN, true))
    val grid = GridLayout(this).apply { columnCount = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) 4 else 2 }
    val items = listOf(
        Triple("SCANNER", 10, "Every device nearby, matched or not"),
        Triple("HUNT", 11, "Hot/cold meter to find a device"),
        Triple("DESK CLOCK", 12, "Big clock with the ninja on guard"),
        Triple("TERMINAL", 13, "Just the data, no ninja"),
        Triple("NINJA-DEX", 14, "Your collection of catches"),
        Triple("BINGO", 15, "This week's card"),
        Triple("DIARY", 16, "What each day turned up"),
        Triple("WARDRIVE", 17, "Map networks for WiGLE"),
        Triple("SDR RADIO", 18, "Tire sensors and planes from a USB stick"),
        Triple("CYD LINK", 19, "Messages and alerts with your CYD"),
        Triple("CAMERA MAP", 20, "Mapped plate cameras near you, with warnings"),
        Triple("MAP", 21, "Street map: your route, catches, cameras, tails"),
        Triple("TAIL CHECK", 22, "Anything that keeps turning up where you go"),
        Triple("HOME ZONES", 23, "Quiet your own and your neighbours' devices"),
        Triple("PI LINK", 24, "Tire sensors and planes from your NinjaWatch Pi"),
    )
    for ((name, id, about) in items) {
        val b = btn("$name\n$about", if (id == 11) MainActivity.PINK else MainActivity.CYAN) {
            if (id == 11 && huntMac.isEmpty()) toast("Pick a device first: tap one in SCANNER or LOG, then HUNT") else show(id)
        }
        b.isAllCaps = false; b.textSize = 13f; b.minHeight = dp(84)
        grid.addView(b, GridLayout.LayoutParams().apply { width = 0; columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f); setMargins(dp(4), dp(4), dp(4), dp(4)) })
    }
    v.addView(grid)
    val sc = ScrollView(this); sc.addView(v); return sc
}

fun MainActivity.extraPage(id: Int): View = when (id) {
    10 -> scannerPage()
    11 -> huntPage()
    12 -> deskPage()
    13 -> terminalPage()
    14 -> dexPage()
    15 -> bingoPage()
    16 -> diaryPage()
    17 -> wardrivePage()
    18 -> radioPage()
    19 -> linkPage()
    20 -> camPage()
    21 -> mapPage()
    22 -> tailPage()
    23 -> zonesPage()
    24 -> piPage()
    else -> morePage()
}

private fun MainActivity.backBar(title: String, v: LinearLayout) {
    val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    bar.addView(btn("◀ MORE") { show(3) })
    bar.addView(tv("  $title", 18f, MainActivity.CYAN, true))
    v.addView(bar)
}

// ---- SCANNER: everything heard -------------------------------------------------------
private fun MainActivity.scannerPage(): View {
    val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(8)) }
    backBar("SCANNER", v)
    val pc = problemCard(); v.addView(pc, lp(MATCH, WRAP)); fillProblems(pc)
    val status = tv("", 12f, MainActivity.GREEN).apply { setPadding(dp(4), dp(6), dp(4), dp(6)) }
    v.addView(status)
    v.addView(tv("Tap any device to HUNT it. Pink = matched a signature.", 12f, 0xFFBBBBBB.toInt()))
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val sc = ScrollView(this); sc.addView(list)
    v.addView(sc, lp(MATCH, 0, 1f))
    var last = 0L
    extraRefresh = {
        val now = System.currentTimeMillis()
        fillProblems(pc)
        val all = Engine.nearby()
        status.text = "Bluetooth: ${Engine.bleState} · ${all.count { it.src == "BLE" }} BLE · ${all.count { it.src == "BT" }} classic · ${all.count { it.src == "WIFI" }} WiFi"
        if (now - last > 1800) {
            last = now
            list.removeAllViews()
            for (r in all.take(80)) {
                val t = tv("${r.src}  ${if (r.name.isNotEmpty()) Engine.showName(r.name) else "(no name)"}   ${r.rssi} dBm\n${Engine.showMac(r.mac)}  ${r.what}", 13f,
                    if (r.matched) MainActivity.PINK else 0xFFCCCCCC.toInt())
                t.setPadding(dp(10), dp(6), dp(10), dp(6))
                t.background = box(MainActivity.PANEL, if (r.matched) MainActivity.PINK else 0xFF333333.toInt(), 6)
                t.setOnClickListener { startHunt(r.mac, (if (r.name.isNotEmpty()) r.name else r.mac) + " · " + r.src) }
                list.addView(t, lp(MATCH, WRAP).apply { setMargins(0, dp(2), 0, dp(2)) })
            }
        }
    }
    return v
}

// ---- HUNT ----------------------------------------------------------------------------
private fun MainActivity.huntPage(): View {
    val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(8)) }
    backBar("HUNT", v)
    v.addView(tv("Hold the tablet flat and turn slowly. Walk where the number climbs. Below about -50 dBm it is within a few metres.", 13f, 0xFFBBBBBB.toInt()))
    val h = HuntView(this).apply { mac = huntMac; label = Engine.showName(huntLabel) }
    hunt = h
    v.addView(h, lp(MATCH, 0, 1f))
    v.addView(btn("SOUND: ON") {}.also { b -> b.setOnClickListener { h.beep = !h.beep; if (!h.beep) h.stopSound(); b.text = if (h.beep) "SOUND: ON" else "SOUND: OFF" } })
    return v
}

// ---- DESK CLOCK ------------------------------------------------------------------------
private fun MainActivity.deskPage(): View {
    val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(8)) }
    backBar("DESK CLOCK", v)
    val row = LinearLayout(this).apply { orientation = if (land) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL; gravity = Gravity.CENTER }
    val clockCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
    val clock = tv("", if (land) 96f else 72f, MainActivity.PINK, true).apply { gravity = Gravity.CENTER }
    val date = tv("", 22f, MainActivity.CYAN).apply { gravity = Gravity.CENTER }
    val card = tv("", 16f, Color.WHITE).apply { gravity = Gravity.CENTER; setPadding(dp(12), dp(10), dp(12), dp(10)) }
    clockCol.addView(clock); clockCol.addView(date); clockCol.addView(card, lp(MATCH, WRAP).apply { setMargins(0, dp(20), 0, 0) })
    val ninja = NinjaView(this).apply { clan = Ninjas.ALL[Engine.ninja.coerceIn(0, Ninjas.ALL.size - 1)] }
    row.addView(clockCol, if (land) lp(0, MATCH, 1.4f) else lp(MATCH, 0, 1f))
    row.addView(ninja, if (land) lp(0, MATCH, 1f) else lp(MATCH, 0, 1f))
    v.addView(row, lp(MATCH, 0, 1f))
    val tf = SimpleDateFormat(if (android.text.format.DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm", Locale.getDefault())
    val df = SimpleDateFormat("EEEE, MMMM d", Locale.getDefault())
    extraRefresh = {
        val now = Date()
        clock.text = tf.format(now); date.text = df.format(now)
        val d = Engine.sorted().firstOrNull()
        if (d != null && System.currentTimeMillis() - d.lastSeen < 10 * 60_000) {
            card.text = "${d.type.label} · ${d.vendor}\n${ago(d.lastSeen)}"
            card.setTextColor(d.type.color); card.background = box(MainActivity.PANEL, d.type.color, 10)
        } else { card.text = "All quiet."; card.setTextColor(0xFF888888.toInt()); card.background = null }
    }
    return v
}

// ---- TERMINAL --------------------------------------------------------------------------
private fun MainActivity.terminalPage(): View {
    val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(8)); setBackgroundColor(Color.BLACK) }
    backBar("TERMINAL", v)
    var sortBy = 0
    val sortNames = listOf("TIME", "KIND", "SIGNAL", "HITS")
    val sortBtn = btn("SORT: TIME", MainActivity.GREEN) {}
    v.addView(sortBtn)
    val text = TextView(this).apply { typeface = android.graphics.Typeface.MONOSPACE; textSize = 12f; setTextColor(MainActivity.GREEN) }
    val sc = ScrollView(this); sc.addView(text)
    v.addView(sc, lp(MATCH, 0, 1f))
    val air = ArrayList<Long>()
    var lastAdverts = Engine.scansBle; var lastT = System.currentTimeMillis()
    val f = SimpleDateFormat("HH:mm:ss", Locale.US)
    fun draw() {
        val now = System.currentTimeMillis()
        if (now - lastT >= 1000) {
            air.add((Engine.scansBle - lastAdverts) * 1000 / (now - lastT)); lastAdverts = Engine.scansBle; lastT = now
            if (air.size > 40) air.removeAt(0)
        }
        val sb = StringBuilder()
        sb.append("NINJAWATCH TERMINAL  ${f.format(Date())}  ${if (Engine.scanning) "SCANNING" else "STOPPED"}\n")
        val peak = (air.maxOrNull() ?: 1L).coerceAtLeast(1L)
        sb.append("AIR  ").append(air.joinToString("") { val k = (it * 7 / peak).toInt(); "▁▂▃▄▅▆▇█"[k.coerceIn(0, 7)].toString() })
            .append("  ${air.lastOrNull() ?: 0} adv/s\n")
        val counts = Engine.counts()
        sb.append("COUNTS ").append(counts.entries.sortedByDescending { it.value }.joinToString("  ") { "${it.key.label}:${it.value}" }).append("\n")
        sb.append("─".repeat(60)).append("\n")
        sb.append(String.format("%-8s %-13s %-14s %5s %4s %s\n", "TIME", "KIND", "MATCH", "DBM", "HITS", "ADDRESS"))
        val rows = when (sortBy) {
            1 -> Engine.sorted().sortedBy { it.type.ordinal }
            2 -> Engine.sorted().sortedByDescending { it.rssi }
            3 -> Engine.sorted().sortedByDescending { it.hits }
            else -> Engine.sorted()
        }
        for (d in rows.take(150)) sb.append(String.format("%-8s %-13.13s %-14.14s %5d %4d %s\n",
            f.format(Date(d.lastSeen)), d.type.label, d.vendor, d.rssi, d.hits, Engine.showMac(d.mac)))
        text.text = sb.toString()
    }
    sortBtn.setOnClickListener { sortBy = (sortBy + 1) % 4; sortBtn.text = "SORT: ${sortNames[sortBy]}"; draw() }
    extraRefresh = { draw() }
    return v
}

// ---- NINJA-DEX -------------------------------------------------------------------------
private fun MainActivity.dexPage(): View {
    val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(16)) }
    backBar("NINJA-DEX", v)
    val all = DType.CATALOGUE.filter { it != DType.DEAUTH }
    val got = all.count { Engine.firstCaught(it) > 0 }
    v.addView(tv("$got of ${all.size} kinds caught", 15f, MainActivity.YELLOW, true).apply { setPadding(0, dp(8), 0, dp(8)) })
    val f = SimpleDateFormat("MMM d, yyyy", Locale.getDefault())
    for ((i, t) in all.withIndex()) {
        val first = Engine.firstCaught(t)
        val txt = if (first > 0) "#${i + 1}  ${t.label}   ×${Engine.everCaught(t)}\nFirst caught ${f.format(Date(first))}\n${t.about}"
                  else "#${i + 1}  ???\nNot caught yet."
        val c = tv(txt, 13f, if (first > 0) t.color else 0xFF666666.toInt()).apply {
            setPadding(dp(12), dp(8), dp(12), dp(8)); background = box(MainActivity.PANEL, if (first > 0) t.color else 0xFF333333.toInt(), 8)
        }
        v.addView(c, lp(MATCH, WRAP).apply { setMargins(0, dp(3), 0, dp(3)) })
    }
    val sc = ScrollView(this); sc.addView(v); return sc
}

// ---- BINGO -----------------------------------------------------------------------------
private fun MainActivity.bingoPage(): View {
    val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(16)) }
    backBar("BINGO", v)
    val week = Engine.weekNumber(System.currentTimeMillis())
    // A new card every Monday: sixteen kinds, shuffled by the week number.
    val pool = DType.CATALOGUE.filter { it != DType.DEAUTH && it != DType.MINE }.toMutableList()
    pool.shuffle(java.util.Random(week.toLong() * 7919L))
    val card = (pool + pool).take(16)
    val marks = Engine.bingoMarks(week)
    val hit = BooleanArray(16) { card[it].name in marks }
    var lines = 0
    for (r in 0..3) if ((0..3).all { hit[r * 4 + it] }) lines++
    for (c in 0..3) if ((0..3).all { hit[it * 4 + c] }) lines++
    if ((0..3).all { hit[it * 5] }) lines++
    if ((0..3).all { hit[it * 4 + (3 - it)] }) lines++
    v.addView(tv("This week: ${hit.count { it }}/16 marked · $lines line${if (lines == 1) "" else "s"}${if (hit.all { it }) " · FULL CARD!" else ""}", 15f, MainActivity.YELLOW, true).apply { setPadding(0, dp(8), 0, dp(8)) })
    val grid = GridLayout(this).apply { columnCount = 4 }
    for (k in 0 until 16) {
        val t = card[k]
        val cell = tv(if (hit[k]) "★\n${t.label}" else t.label, 13f, if (hit[k]) Color.BLACK else t.color, hit[k]).apply {
            gravity = Gravity.CENTER; minHeight = dp(80)
            background = box(if (hit[k]) t.color else MainActivity.PANEL, t.color, 8)
            setOnClickListener { AlertDialog.Builder(this@bingoPage).setTitle(t.label).setMessage(t.about).setPositiveButton("OK", null).show() }
        }
        grid.addView(cell, GridLayout.LayoutParams().apply { width = 0; columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f); setMargins(dp(3), dp(3), dp(3), dp(3)) })
    }
    v.addView(grid)
    v.addView(tv("\nCatch a kind any time this week to mark its square. A new card every Monday.", 13f, 0xFFBBBBBB.toInt()))
    val sc = ScrollView(this); sc.addView(v); return sc
}

// ---- DIARY -----------------------------------------------------------------------------
private fun MainActivity.diaryPage(): View {
    val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(16)) }
    backBar("NINJA'S DIARY", v)
    val f = SimpleDateFormat("EEEE, MMMM d", Locale.getDefault())
    val byDay = Engine.sorted().groupBy { Engine.dayNumber(it.firstSeen) }.toSortedMap(compareByDescending { it })
    if (byDay.isEmpty()) v.addView(tv("\nNothing written yet. Go somewhere interesting.", 14f, Color.WHITE))
    for ((day, list) in byDay) {
        val date = f.format(Date(day.toLong() * 86_400_000L + 43_200_000L))
        val kinds = list.groupingBy { it.type }.eachCount().entries.sortedByDescending { it.value }
        val best = list.maxByOrNull { it.bestRssi }
        val notable = list.filter { it.type.serious }.size
        val sb = StringBuilder()
        sb.append("Met ${list.size} new device${if (list.size == 1) "" else "s"}")
        if (notable > 0) sb.append(", $notable worth a second look")
        sb.append(".\n").append(kinds.joinToString(", ") { "${it.value} ${it.key.label.lowercase()}" }).append(".")
        best?.let { sb.append("\nClosest call: a ${it.type.label.lowercase()} at ${it.bestRssi} dBm.") }
        list.firstOrNull { it.following }?.let { sb.append("\nA ${it.type.label.lowercase()} kept following us.") }
        v.addView(tv(date, 15f, MainActivity.CYAN, true).apply { setPadding(0, dp(12), 0, dp(2)) })
        v.addView(tv(sb.toString(), 14f, Color.WHITE).apply { setPadding(dp(12), dp(6), dp(12), dp(6)); background = box(MainActivity.PANEL) })
    }
    val sc = ScrollView(this); sc.addView(v); return sc
}

// ---- WARDRIVE --------------------------------------------------------------------------
private fun MainActivity.wardrivePage(): View {
    val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(16)) }
    backBar("WARDRIVE", v)
    v.addView(tv("Logs every WiFi network and Bluetooth device heard, with where, in WiGLE's format: put them on the public map at wigle.net, or score them in the WDGoWars game. Needs a location fix.", 13f, 0xFFBBBBBB.toInt()).apply { setPadding(0, dp(6), 0, dp(6)) })
    val status = tv("", 14f, MainActivity.GREEN)
    val toggle = btn("") {}
    fun upd() {
        toggle.text = if (Wardrive.on) "WARDRIVE: ON" else "WARDRIVE: OFF"
        status.text = "${Wardrive.rows} rows this session · location: ${Locator.state}"
    }
    toggle.setOnClickListener { Wardrive.on = !Wardrive.on; if (Wardrive.on && !Engine.scanning) toast("Press START at the top to scan"); upd() }
    v.addView(toggle); v.addView(status)
    v.addView(tv("\nWIGLE ACCOUNT (wigle.net/account → API name and token)", 14f, MainActivity.CYAN, true))
    val p = Engine.prefs()
    val name = EditText(this).apply { hint = "API name (AID...)"; setText(p.getString("wigle_name", "")); setTextColor(Color.WHITE); setHintTextColor(0xFF777777.toInt()) }
    val token = EditText(this).apply { hint = "API token"; setText(p.getString("wigle_token", "")); setTextColor(Color.WHITE); setHintTextColor(0xFF777777.toInt())
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD }
    v.addView(name); v.addView(token)
    // Saved as they are typed, and with SAVE: before this they were only kept
    // when a file was uploaded, so with no files yet they were never kept.
    fun keep() { p.edit().putString("wigle_name", name.text.toString().trim()).putString("wigle_token", token.text.toString().trim()).apply() }
    val watcher = object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: android.text.Editable?) { keep() }
    }
    name.addTextChangedListener(watcher); token.addTextChangedListener(watcher)
    v.addView(btn("SAVE WIGLE KEY", MainActivity.YELLOW) {
        keep()
        toast(if (name.text.isNotBlank() && token.text.isNotBlank()) "WiGLE key saved" else "Fill in both the API name and the token")
    })
    v.addView(tv("\nWDGOWARS GAME (wdgwars.pl → profile → Generate API key)", 14f, MainActivity.CYAN, true))
    v.addView(tv("The real-world wardriving game: your finds score for you and your gang. Uses the same files as WiGLE.", 12f, 0xFFBBBBBB.toInt()))
    val wkey = EditText(this).apply { hint = "WDGoWars API key"; setText(p.getString("wdg_key", "")); setTextColor(Color.WHITE); setHintTextColor(0xFF777777.toInt())
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD }
    wkey.addTextChangedListener(object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: android.text.Editable?) { p.edit().putString("wdg_key", wkey.text.toString().trim()).apply() }
    })
    v.addView(wkey)
    val wstat = tv(p.getString("wdg_last", "") ?: "", 13f, Color.WHITE)
    fun showMsg(m: String) { if (resumed) AlertDialog.Builder(this).setMessage(m).setPositiveButton("OK", null).show() }
    val wrow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    wrow.addView(btn("TEST KEY", MainActivity.YELLOW) {
        val k = wkey.text.toString().trim()
        Thread { val r = Wardrive.wdgMe(k); main.post { wstat.text = r.text; if (r.ok) p.edit().putString("wdg_last", r.text).apply() } }.start()
    })
    wrow.addView(btn("SEND ALL NEW", MainActivity.GREEN) {
        val k = wkey.text.toString().trim()
        if (k.isEmpty()) { toast("Paste your WDGoWars API key first"); return@btn }
        val today = java.text.SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        // Every day not sent yet, plus today's (still growing: the game skips what it already has).
        val todo = Wardrive.files().filter { it.name.contains(today) || !p.getBoolean("wdg_sent_" + it.name, false) }
        if (todo.isEmpty()) { toast("Nothing new to send"); return@btn }
        toast("Sending ${todo.size} file(s) to WDGoWars...")
        Thread {
            val before = Wardrive.wdgMe(k).badges.toSet()
            val sb = StringBuilder()
            for (f in todo) {
                val m = Wardrive.wdgUpload(f, k)
                if (m.startsWith("Sent")) p.edit().putBoolean("wdg_sent_" + f.name, true).apply()
                sb.append(m).append("\n\n")
            }
            val after = Wardrive.wdgMe(k)
            val fresh = after.badges.filter { it !in before }
            if (fresh.isNotEmpty()) sb.append("NEW BADGE: ").append(fresh.joinToString(", ")).append("\n\n")
            if (after.ok) sb.append(after.text)
            main.post { if (after.ok) { wstat.text = after.text; p.edit().putString("wdg_last", after.text).apply() }; showMsg(sb.toString().trim()) }
        }.start()
    }, lp(WRAP, WRAP).apply { setMargins(dp(6), 0, 0, 0) })
    v.addView(wrow); v.addView(wstat)

    v.addView(tv("\nFILES", 14f, MainActivity.CYAN, true))
    for (f in Wardrive.files().take(14)) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val lines = try { f.useLines { it.count() } - 2 } catch (e: Exception) { 0 }
        row.addView(tv("${f.name}\n$lines rows" + (if (p.getBoolean("wdg_sent_" + f.name, false)) " · in WDGoWars" else ""), 13f, Color.WHITE), lp(0, WRAP, 1f))
        row.addView(btn("GAME", MainActivity.GREEN) {
            val k = p.getString("wdg_key", "")?.trim() ?: ""
            if (k.isEmpty()) { toast("Paste your WDGoWars API key first"); return@btn }
            toast("Sending ${f.name} to WDGoWars...")
            Thread {
                val m = Wardrive.wdgUpload(f, k)
                if (m.startsWith("Sent")) p.edit().putBoolean("wdg_sent_" + f.name, true).apply()
                main.post { if (resumed) AlertDialog.Builder(this).setMessage(m).setPositiveButton("OK", null).show() }
            }.start()
        }, lp(WRAP, WRAP).apply { setMargins(0, 0, dp(6), 0) })
        row.addView(btn("WIGLE") {
            val n = name.text.toString().trim(); val t = token.text.toString().trim()
            if (n.isEmpty() || t.isEmpty()) { toast("Fill in your WiGLE API name and token"); return@btn }
            p.edit().putString("wigle_name", n).putString("wigle_token", t).apply()
            toast("Sending to WiGLE...")
            Thread { val msg = Wardrive.upload(f, n, t); main.post { if (resumed) AlertDialog.Builder(this).setMessage(msg).setPositiveButton("OK", null).show() } }.start()
        })
        row.addView(btn("SHARE") {
            // As a file, not text: a busy day's file is past what Android lets an intent carry.
            val uri = FilesProvider.uriFor(f)
            val i = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/csv")
                .putExtra(android.content.Intent.EXTRA_STREAM, uri).putExtra(android.content.Intent.EXTRA_SUBJECT, f.name)
                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            i.clipData = android.content.ClipData.newRawUri(f.name, uri)
            try { startActivity(android.content.Intent.createChooser(i, f.name).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
            catch (e: Exception) { toast("Couldn't share: ${e.javaClass.simpleName}") }
        }, lp(WRAP, WRAP).apply { setMargins(dp(6), 0, 0, 0) })
        v.addView(row, lp(MATCH, WRAP).apply { setMargins(0, dp(4), 0, dp(4)) })
    }
    if (Wardrive.files().isEmpty()) v.addView(tv("No files yet.", 13f, 0xFF888888.toInt()))
    extraRefresh = { upd() }
    upd()
    val sc = ScrollView(this); sc.addView(v); return sc
}

// ---- SDR RADIO -------------------------------------------------------------------------
private fun MainActivity.radioPage(): View {
    val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(16)) }
    backBar("SDR RADIO", v)
    v.addView(tv("An RTL-SDR stick (RTL-SDR Blog V4 / V4L) on a USB-C OTG adapter hears tire-pressure sensors and aircraft directly. It needs the free \"SDR driver\" app (Martin Marinov) installed; it asks for USB access the first time.", 13f, 0xFFBBBBBB.toInt()).apply { setPadding(0, dp(6), 0, dp(6)) })
    val status = tv("", 14f, MainActivity.GREEN)
    v.addView(status)
    val conn = btn("CONNECT", MainActivity.PINK) {}
    conn.setOnClickListener { if (Sdr.connected) Sdr.stop() else Sdr.start(this) }
    v.addView(conn)
    v.addView(tv("\nLISTEN FOR", 14f, MainActivity.CYAN, true))
    val modes = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    val modeBtns = Sdr.Mode.values().map { m -> btn(m.label) { Sdr.mode = m; show(18) }.also { modes.addView(it, lp(0, WRAP, 1f).apply { setMargins(dp(2), 0, dp(2), 0) }) } to m }
    v.addView(modes)
    v.addView(tv("\nTIRE SENSOR FREQUENCY", 14f, MainActivity.CYAN, true))
    v.addView(tv("Most US and Canadian cars use 315 MHz; European and many newer cars 433.92 MHz.", 12f, 0xFFBBBBBB.toInt()))
    val freqs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    for (f in listOf(315f, 433.92f)) freqs.addView(btn("$f MHz", if (Sdr.tireMHz == f) MainActivity.PINK else MainActivity.CYAN) { Sdr.tireMHz = f; show(18) }, lp(0, WRAP, 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
    v.addView(freqs)
    v.addView(tv("\nTIRE SENSORS HEARD", 14f, MainActivity.CYAN, true))
    val list = tv("", 13f, Color.WHITE)
    v.addView(list)
    v.addView(tv("\nA tire sensor heard in three places with you raises \"SAME CAR\". Planes heard by the stick appear on the SKY radar, with no internet and no daily limit. Tire decoding: rtl_433 (GPL).", 12f, 0xFFBBBBBB.toInt()))
    extraRefresh = {
        status.text = Sdr.status + "\nPlanes: ${ModeS.good} messages · Tire sensors: ${Sdr.tpmsHeard} · Other 315/433 devices: ${Sdr.otherHeard}"
        conn.text = if (Sdr.connected) "DISCONNECT" else "CONNECT"
        for ((b, m) in modeBtns) b.background = box(if (Sdr.mode == m) 0xFF3A1060.toInt() else MainActivity.PANEL, if (Sdr.mode == m) MainActivity.PINK else MainActivity.CYAN, 8)
        list.text = synchronized(Sdr.recentTpms) { if (Sdr.recentTpms.isEmpty()) "None yet. Tire sensors mostly transmit while the car is moving." else Sdr.recentTpms.joinToString("\n") }
    }
    val sc = ScrollView(this); sc.addView(v); return sc
}

// ---- CYD LINK: the tablet in the boards' squad, over Bluetooth --------------------------
private fun MainActivity.linkPage(): View {
    val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(16)) }
    backBar("CYD LINK", v)
    Squad.init(this)
    val grey = 0xFFBBBBBB.toInt()
    v.addView(tv("Talks to your NinjaWatch CYD over Bluetooth, no cable. Messages both ways, its heads-ups here, and this tablet's alerts (tire sensors, planes, trackers) on the CYD's screen. The CYD needs the same squad phrase.", 13f, grey).apply { setPadding(0, dp(6), 0, dp(6)) })
    val status = tv("", 14f, MainActivity.GREEN)
    val toggle = btn("") {}
    v.addView(toggle); v.addView(status)

    v.addView(tv("\nSQUAD PHRASE", 14f, MainActivity.CYAN, true))
    v.addView(tv("On the CYD: SETTINGS → NINJAMESH → PHRASE. Type its five words here.", 12f, grey))
    val phraseTv = tv("", 13f, Color.WHITE)
    v.addView(phraseTv)
    val phrase = EditText(this).apply { hint = "FIVE WORDS FROM THE CYD"; setTextColor(Color.WHITE); setHintTextColor(0xFF777777.toInt())
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS }
    v.addView(phrase)
    val prow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    prow.addView(btn("SET PHRASE", MainActivity.YELLOW) {
        toast("Checking the phrase...")
        Squad.setPhrase(phrase.text.toString()) { err ->
            if (err != null) AlertDialog.Builder(this).setMessage(err).setPositiveButton("OK", null).show()
            else { phrase.setText(""); toast("Phrase set") }
        }
    })
    prow.addView(btn("FORGET", MainActivity.PINK) { Squad.forget() }, lp(WRAP, WRAP).apply { setMargins(dp(8), 0, 0, 0) })
    v.addView(prow)

    v.addView(tv("\nTHIS TABLET'S NAME ON THE CYD", 14f, MainActivity.CYAN, true))
    val name = EditText(this).apply { setText(Squad.myName); setTextColor(Color.WHITE)
        filters = arrayOf(android.text.InputFilter.LengthFilter(12), android.text.InputFilter.AllCaps()) }
    val nrow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    nrow.addView(name, lp(0, WRAP, 1f))
    nrow.addView(btn("SAVE") { Squad.setName(name.text.toString()); toast("Name saved") })
    v.addView(nrow)

    fun opt(key: String, label: String, get: () -> Boolean): View = btn("") {}.also { b ->
        fun upd() { b.text = (if (get()) "☑ " else "☐ ") + label }
        b.setOnClickListener { Squad.set(key, !get()); upd() }; upd()
    }
    v.addView(opt("sq_alerts", "SEND MY ALERTS TO THE CYD") { Squad.sendAlerts })
    v.addView(opt("sq_sky", "SEND SKY ALERTS TO THE CYD") { Squad.sendSky })
    v.addView(opt("sq_fix", "SHARE MY LOCATION WITH THE CYD") { Squad.shareFix })

    v.addView(tv("\nBOARDS NEARBY", 14f, MainActivity.CYAN, true))
    val boards = tv("", 13f, Color.WHITE)
    v.addView(boards)

    v.addView(tv("\nMESSAGES", 14f, MainActivity.CYAN, true))
    val msgs = tv("", 14f, Color.WHITE)
    v.addView(msgs)
    val input = EditText(this).apply { hint = "MESSAGE (48 LETTERS)"; setTextColor(Color.WHITE); setHintTextColor(0xFF777777.toInt())
        filters = arrayOf(android.text.InputFilter.LengthFilter(48), android.text.InputFilter.AllCaps()) }
    v.addView(input)
    val srow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    srow.addView(btn("SEND", MainActivity.GREEN) {
        val err = Squad.send(input.text.toString())
        if (err != null) toast(err) else input.setText("")
    })
    srow.addView(btn("QUICK LINES") {
        AlertDialog.Builder(this).setItems(MeshTables.CANNED.map { it as CharSequence }.toTypedArray()) { _, i -> Squad.sendCanned(i)?.let { toast(it) } }.show()
    }, lp(WRAP, WRAP).apply { setMargins(dp(8), 0, 0, 0) })
    srow.addView(btn("CLEAR", MainActivity.PINK) { Squad.clearInbox() }, lp(WRAP, WRAP).apply { setMargins(dp(8), 0, 0, 0) })
    v.addView(srow)

    val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    fun upd() {
        toggle.text = if (Squad.on) "CYD LINK: ON" else "CYD LINK: OFF"
        status.text = when {
            !Squad.on -> "off"
            !Engine.scanning -> "press START at the top: the link runs with the scanner"
            else -> Squad.status
        }
        phraseTv.text = if (Squad.phrase.isEmpty()) "No phrase yet." else "Phrase set: " + Squad.phrase.split(" ").first() + " ••• (" + Squad.phrase.split(" ").size + " words)"
        val now = System.currentTimeMillis()
        val bl = Squad.boards.values.filter { now - it.last < 120_000 }.sortedByDescending { it.rssi }
        boards.text = if (bl.isEmpty()) "None heard yet. On the CYD: SETTINGS → NINJAMESH, turn DETECT, TRANSMIT and MESSAGES on." else bl.joinToString("\n") {
            (if (it.phone) "📱 " else "▣ ") + it.name + "  ${it.rssi} dBm  " +
                when { Squad.phrase.isEmpty() -> ""; it.member -> "✓ in your squad"; else -> "(no squad message heard yet)" }
        }
        msgs.text = if (Squad.inbox.isEmpty()) "No messages yet." else Squad.inbox.takeLast(30).joinToString("\n") {
            fmt.format(Date(it.at)) + (if (it.mine) "  › " else "  ‹ ") + it.from + ": " + it.text
        }
    }
    toggle.setOnClickListener {
        Squad.setOn(!Squad.on)
        if (Squad.on && android.os.Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(android.Manifest.permission.BLUETOOTH_ADVERTISE) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_ADVERTISE), 77)
        if (Squad.on && !Engine.scanning) toast("Press START at the top to scan")
        upd()
    }
    upd()
    extraRefresh = { upd() }
    Squad.onChange = { if (page == 19) upd() }
    val sc = ScrollView(this); sc.addView(v); return sc
}

// ---- CAMERA MAP: mapped plate-reader cameras around you ------------------------------------
private class CamMapView(c: android.content.Context) : View(c) {
    var here: android.location.Location? = null
    var cams: List<Cams.Cam> = emptyList()
    var rangeM = 3_200.0                      // 2 miles
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(cv: android.graphics.Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val cx = w / 2; val cy = h / 2
        val r = minOf(w, h) / 2 - 8
        cv.drawColor(0xFF0A0418.toInt())
        p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = 2f; p.color = 0xFF3A1060.toInt()
        for (k in 1..4) cv.drawCircle(cx, cy, r * k / 4, p)
        p.style = android.graphics.Paint.Style.FILL; p.textSize = 22f; p.color = 0xFF8855CC.toInt()
        cv.drawText("N", cx - 7, cy - r + 22, p)
        cv.drawText("½ mi rings", 8f, h - 10, p)
        val l = here
        if (l == null) { p.color = Color.WHITE; cv.drawText("waiting for location", cx - 110, cy, p); return }
        for (c in cams) {
            if (c.dist > rangeM) continue
            val d = (c.dist / rangeM * r).toFloat(); val a = Math.toRadians(c.bearing)
            val x = cx + d * Math.sin(a).toFloat(); val y = cy - d * Math.cos(a).toFloat()
            p.color = 0xFFFF2A6D.toInt(); cv.drawCircle(x, y, 9f, p)
            c.dir?.let { dir ->
                val da = Math.toRadians(dir.toDouble())
                p.strokeWidth = 3f
                cv.drawLine(x, y, x + 22 * Math.sin(da).toFloat(), y - 22 * Math.cos(da).toFloat(), p)
            }
        }
        // You, pointing the way you're going.
        p.color = 0xFF05FFA1.toInt(); cv.drawCircle(cx, cy, 10f, p)
        if (l.hasBearing() && l.hasSpeed() && l.speed > 1f) {
            val a = Math.toRadians(l.bearing.toDouble()); p.strokeWidth = 4f
            cv.drawLine(cx, cy, cx + 30 * Math.sin(a).toFloat(), cy - 30 * Math.cos(a).toFloat(), p)
        }
    }
}

private fun MainActivity.camPage(): View {
    Cams.init(this)
    val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(16)) }
    backBar("CAMERA MAP", v)
    v.addView(tv("License plate cameras (Flock and others) that people have mapped in OpenStreetMap, the same data DeFlock collects. Saved on this tablet; refreshed when you travel 20 miles or once a week (about 100-300 KB). Cameras nobody has mapped yet only show up through the Bluetooth scan.", 13f, 0xFFBBBBBB.toInt()).apply { setPadding(0, dp(6), 0, dp(6)) })
    val status = tv("", 14f, MainActivity.GREEN)
    val warn = btn("") {}
    fun updWarn() { warn.text = if (Cams.warnOn) "☑ WARN ME WHEN I'M CLOSE" else "☐ WARN ME WHEN I'M CLOSE" }
    warn.setOnClickListener { Cams.setWarn(!Cams.warnOn); updWarn() }; updWarn()
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    row.addView(warn, lp(0, WRAP, 1f))
    row.addView(btn("DOWNLOAD NOW", MainActivity.YELLOW) { Cams.refreshNow() }, lp(WRAP, WRAP).apply { setMargins(dp(8), 0, 0, 0) })
    v.addView(row); v.addView(status)
    v.addView(tv("Warnings sound while NinjaWatch is scanning (START at the top).", 12f, 0xFF888888.toInt()))
    val map = CamMapView(this)
    v.addView(map, lp(MATCH, dp(320)).apply { setMargins(0, dp(8), 0, dp(8)) })
    v.addView(tv("NEAREST", 14f, MainActivity.CYAN, true))
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    v.addView(list)
    v.addView(tv("\nCamera locations © OpenStreetMap contributors, ODbL", 10f, MainActivity.PURPLE))
    fun upd() {
        status.text = Cams.status
        val l = Engine.location
        map.here = l
        val near = if (l != null) Cams.near(l, 16_000.0) else emptyList()
        map.cams = near; map.invalidate()
        list.removeAllViews()
        if (l == null) list.addView(tv("Waiting for a location fix.", 13f, Color.WHITE))
        else if (near.isEmpty()) list.addView(tv(if (Cams.cams.isEmpty()) "None downloaded yet." else "No mapped cameras within 10 miles.", 13f, Color.WHITE))
        for (c in near.take(25)) {
            val mi = c.dist / 1609.34
            val t = tv(String.format(java.util.Locale.US, "%.1f mi %-3s  %s%s", mi, Sky.compass8(c.bearing), c.label(),
                if (c.operator.isNotEmpty()) " · " + c.operator else ""), 14f, Color.WHITE).apply { setPadding(0, dp(5), 0, dp(5)) }
            t.setOnClickListener {
                try { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse("geo:${c.lat},${c.lon}?q=${c.lat},${c.lon}(Plate camera)"))) } catch (e: Exception) { toast("No map app") }
            }
            list.addView(t)
        }
    }
    upd()
    extraRefresh = { upd() }
    Cams.onChange = { if (page == 20) upd() }
    if (Engine.location != null && (Cams.fetchedAt == 0L)) Cams.refreshNow()
    val sc = ScrollView(this); sc.addView(v); return sc
}

// Where the MAP page opens next: set by ON MAP buttons.
internal var mapFocus: DoubleArray? = null

// ---- MAP: a street map with everything on it -----------------------------------------------
private fun MainActivity.mapPage(): View {
    Cams.init(this); Tail.init(this); Trail.init(this)
    val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(6), dp(8), dp(8)) }
    backBar("MAP", v)
    val map = MapView(this)
    val prefs = Engine.prefs()
    map.showRoute = prefs.getBoolean("map_route", true); map.showCams = prefs.getBoolean("map_cams", true)
    map.showDets = prefs.getBoolean("map_dets", true); map.showTails = prefs.getBoolean("map_tails", true)
    map.zoom = prefs.getFloat("map_zoom", 15f).toDouble()
    mapFocus?.let { map.follow = false; map.centerOn(it[0], it[1], 17.0); mapFocus = null }
        ?: Engine.location?.let { map.centerOn(it.latitude, it.longitude) }
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    fun chip(label: String, key: String, get: () -> Boolean, set: (Boolean) -> Unit) {
        val b = btn("") {}
        fun upd() { b.text = (if (get()) "● " else "○ ") + label }
        b.setOnClickListener { set(!get()); prefs.edit().putBoolean(key, get()).apply(); upd(); map.invalidate() }
        upd(); row.addView(b, lp(0, WRAP, 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
    }
    row.addView(btn("◎ ME", MainActivity.GREEN) { map.follow = true; map.invalidate() }, lp(0, WRAP, 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
    chip("ROUTE", "map_route", { map.showRoute }) { map.showRoute = it }
    chip("CAMS", "map_cams", { map.showCams }) { map.showCams = it }
    chip("FINDS", "map_dets", { map.showDets }) { map.showDets = it }
    chip("TAILS", "map_tails", { map.showTails }) { map.showTails = it }
    v.addView(row)
    v.addView(map, lp(MATCH, 0, 1f).apply { setMargins(0, dp(6), 0, dp(6)) })
    val info = tv("Tap a dot. Green: you and your route (2 days). Red squares: mapped cameras. Coloured dots: today's catches. Pink: possible tails.", 13f, 0xFFBBBBBB.toInt())
    v.addView(info)
    map.onTap = { s -> if (s.isNotEmpty()) { info.text = s; info.setTextColor(Color.WHITE) } }
    extraRefresh = { map.invalidate(); prefs.edit().putFloat("map_zoom", map.zoom.toFloat()).apply() }
    if (Engine.location != null && Cams.fetchedAt == 0L) Cams.refreshNow()
    return v
}

// ---- TAIL CHECK -------------------------------------------------------------------------
private fun MainActivity.tailPage(): View {
    Tail.init(this)
    val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(16)) }
    backBar("TAIL CHECK", v)
    val grey = 0xFFBBBBBB.toInt()
    v.addView(tv("Watches every device that keeps its address (WiFi hotspots, car WiFi, headphones, trackers, tire sensors) for one that turns up in different places with you. Phones that change their Bluetooth address can't be followed and are skipped. Places inside your HOME ZONES don't count.", 13f, grey).apply { setPadding(0, dp(6), 0, dp(6)) })
    v.addView(tv("POSSIBLE: 3 places over 10+ minutes.  LIKELY: 4 places over 20+ minutes, 1 mile apart.  STRONG: 5 places over 30+ minutes, 2 miles apart, and it left and came back.", 12f, grey))
    v.addView(tv("\nALERT ME AT", 14f, MainActivity.CYAN, true))
    val lrow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    v.addView(lrow)
    fun levels() {
        lrow.removeAllViews()
        listOf("OFF" to 0, "POSSIBLE" to 1, "LIKELY" to 2, "STRONG" to 3).forEach { (n, lv) ->
            lrow.addView(btn(n, if (Tail.alertLevel == lv) MainActivity.PINK else MainActivity.CYAN) { Tail.alertLevel = lv; levels() },
                lp(0, WRAP, 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
        }
    }
    levels()
    v.addView(tv("Trackers and tire sensors always alert at POSSIBLE. Your own things (your car's WiFi, your headphones) will show up here: tap IT'S MINE.", 12f, grey))
    val brow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    brow.addView(btn("IGNORE EVERYTHING HERE NOW", MainActivity.YELLOW) {
        AlertDialog.Builder(this).setMessage("Mark every device heard in the last minute as known? They won't count for TAIL CHECK or sound alerts. Good for your own car, your house, your office. Trackers near you now are included.")
            .setPositiveButton("IGNORE THEM") { _, _ -> toast("${Tail.snapshot()} devices marked as known") }.setNegativeButton("CANCEL", null).show()
    }, lp(0, WRAP, 1f))
    brow.addView(btn("EXPORT KML") { this.export(MainActivity.REQ_EXPORT_KML, "ninjawatch-tails.kml", "application/vnd.google-earth.kml+xml") }, lp(WRAP, WRAP).apply { setMargins(dp(6), 0, 0, 0) })
    v.addView(brow)
    val status = tv("", 13f, MainActivity.GREEN)
    v.addView(status)
    v.addView(tv("\nSUSPECTS", 14f, MainActivity.CYAN, true))
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    v.addView(list)
    val f = SimpleDateFormat("MMM d HH:mm", Locale.getDefault())
    fun upd() {
        val sus = Tail.suspects()
        val two = synchronized(Tail) { Tail.tracks.values.count { it.anchors.size >= 2 } }
        status.text = "Watching ${synchronized(Tail) { Tail.tracks.size }} devices; $two heard in 2+ places. ${Tail.knownCount()} known." +
            (Tail.zoneAt(Engine.location)?.let { "\nYou're in zone ${it.name}: nothing here counts." } ?: "") +
            (if (Engine.location == null) "\nNo location yet: TAIL CHECK needs it." else "")
        list.removeAllViews()
        if (sus.isEmpty()) list.addView(tv("Nothing has followed you. It takes at least 10 minutes and three places to see one.", 13f, Color.WHITE))
        for (t in sus.take(40)) {
            val col = when (t.level) { 3 -> 0xFFFF2A6D.toInt(); 2 -> 0xFFFF71CE.toInt(); else -> MainActivity.YELLOW }
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(6), dp(8), dp(6)) }
            box.addView(tv("${Tail.LEVEL_NAMES[t.level]}  ${Engine.showName(t.label.ifEmpty { "(no name)" })}", 15f, col, true))
            box.addView(tv("${t.src} ${Engine.showMac(t.id.substringAfter(':'))} · ${t.evidence()} · last ${f.format(Date(t.last))}", 12f, Color.WHITE))
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            r.addView(btn("ON MAP") { t.anchors.lastOrNull()?.let { mapFocus = doubleArrayOf(it[0], it[1]) }; show(21) })
            r.addView(btn("IT'S MINE", 0xFF888888.toInt()) { Tail.markMine(t.id); upd() }, lp(WRAP, WRAP).apply { setMargins(dp(6), 0, 0, 0) })
            r.addView(btn("CLEAR", 0xFF888888.toInt()) { Tail.clearTrack(t.id); upd() }, lp(WRAP, WRAP).apply { setMargins(dp(6), 0, 0, 0) })
            box.addView(r)
            list.addView(box, lp(MATCH, WRAP).apply { setMargins(0, dp(4), 0, dp(4)) })
        }
    }
    upd()
    var n = 0
    extraRefresh = { if (++n % 5 == 0) upd() }
    val sc = ScrollView(this); sc.addView(v); return sc
}

// ---- HOME ZONES -------------------------------------------------------------------------
private fun MainActivity.zonesPage(): View {
    Tail.init(this)
    val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(16)) }
    backBar("HOME ZONES", v)
    val grey = 0xFFBBBBBB.toInt()
    v.addView(tv("Places like home and work, about 650 ft across. Inside one, ordinary devices you hear (your neighbours' WiFi, your TV, your speakers) are learned as known: no alerts about them anywhere, and they never count as a tail. Detections like trackers and cameras are NOT learned automatically, so a tracker planted at home still gets caught; use IGNORE EVERYTHING HERE NOW on TAIL CHECK, or IT'S MINE, for your own.", 13f, grey).apply { setPadding(0, dp(6), 0, dp(6)) })
    val here = tv("", 14f, MainActivity.GREEN)
    v.addView(here)
    val arow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    fun add(name: String) {
        val l = Engine.location ?: run { toast("No location yet"); return }
        if (l.accuracy > 100) { toast("Location is rough (±${l.accuracy.toInt()} m): wait for a better fix"); return }
        Tail.addZone(name, l); toast("$name zone added"); show(23)
    }
    for (n in listOf("HOME", "WORK", "OTHER")) arow.addView(btn("ADD $n HERE", MainActivity.YELLOW) {
        if (n == "OTHER") {
            val e = EditText(this).apply { hint = "NAME"; setTextColor(Color.WHITE); filters = arrayOf(android.text.InputFilter.LengthFilter(12), android.text.InputFilter.AllCaps()) }
            AlertDialog.Builder(this).setTitle("Zone name").setView(e).setPositiveButton("ADD") { _, _ -> add(e.text.toString().trim().ifEmpty { "ZONE" }) }.setNegativeButton("CANCEL", null).show()
        } else add(n)
    }, lp(0, WRAP, 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
    v.addView(arow)
    v.addView(tv("\nYOUR ZONES", 14f, MainActivity.CYAN, true))
    if (Tail.zones.isEmpty()) v.addView(tv("None yet. Stand at home and tap ADD HOME HERE.", 13f, Color.WHITE))
    for (z in ArrayList(Tail.zones)) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        r.addView(tv(String.format(Locale.US, "%s  (%.4f, %.4f)", z.name, z.lat, z.lon), 14f, Color.WHITE), lp(0, WRAP, 1f))
        r.addView(btn("MAP") { mapFocus = doubleArrayOf(z.lat, z.lon); show(21) })
        r.addView(btn("REMOVE", MainActivity.PINK) { Tail.removeZone(z); show(23) }, lp(WRAP, WRAP).apply { setMargins(dp(6), 0, 0, 0) })
        v.addView(r)
    }
    val known = tv("", 13f, Color.WHITE)
    v.addView(tv("\nKNOWN DEVICES", 14f, MainActivity.CYAN, true))
    v.addView(known)
    v.addView(btn("FORGET ALL KNOWN DEVICES", MainActivity.PINK) {
        AlertDialog.Builder(this).setMessage("Forget every known device? Zones stay; they'll learn again.")
            .setPositiveButton("FORGET") { _, _ -> Tail.forgetKnown(); toast("Forgotten") }.setNegativeButton("CANCEL", null).show()
    })
    fun upd() {
        here.text = Tail.zoneAt(Engine.location)?.let { "You're in ${it.name} now: learning the devices around you." }
            ?: if (Engine.location == null) "Waiting for a location fix." else "You're not in a zone."
        known.text = "${Tail.knownCount()} devices known (learned in zones, snapshots, or marked yours)."
    }
    upd(); extraRefresh = { upd() }
    val sc = ScrollView(this); sc.addView(v); return sc
}

// ---- REPORT CAMERA: help put an unmapped camera on OpenStreetMap ------------------------------
internal fun MainActivity.reportCamera(d: Det) {
    Cams.init(this)
    val r = FloatArray(1)
    val near = Cams.cams.map { c -> android.location.Location.distanceBetween(d.lat, d.lon, c.lat, c.lon, r); c to r[0] }.minByOrNull { it.second }
    if (near != null && near.second < 150) {
        AlertDialog.Builder(this).setTitle("Already mapped")
            .setMessage("There's a mapped camera ${near.second.toInt()} m from where this was heard (${near.first.label()}). It's probably this one, so there's nothing to report.")
            .setPositiveButton("SHOW ON MAP") { _, _ -> mapFocus = doubleArrayOf(near.first.lat, near.first.lon); show(21) }
            .setNegativeButton("OK", null).show()
        return
    }
    val maker = if (d.type == DType.FLOCK || d.vendor.contains("Flock", true)) "Flock Safety" else d.vendor
    val tags = buildString {
        append("man_made=surveillance\nsurveillance:type=ALPR\nsurveillance=public\nsurveillance:zone=traffic\ncamera:mount=pole\ncamera:type=fixed\n")
        append("manufacturer=").append(maker).append('\n')
        if (maker == "Flock Safety") append("manufacturer:wikidata=Q108485435\n")
        append("camera:direction=")
    }
    AlertDialog.Builder(this).setTitle("Report this camera")
        .setMessage("Bluetooth says a camera is close, not exactly where it is. Only report one you can actually see: OpenStreetMap volunteers remove cameras nobody saw, and fake reports hurt everyone using the map.\n\n" +
            "1. Find it: usually on a pole facing the road, often with a small solar panel.\n" +
            "2. Tap OPEN MAP EDITOR. OpenStreetMap opens at this spot and the camera's tags are copied.\n" +
            "3. Add a point on the pole, switch the tag editor to text view, paste, and fill in camera:direction (the compass direction it faces, like 90 for east).\n\n" +
            "You need a free OpenStreetMap account. The DeFlock app does the same with fewer steps.")
        .setPositiveButton("OPEN MAP EDITOR") { _, _ ->
            val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("ALPR tags", tags))
            toast("Tags copied")
            try { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse(String.format(Locale.US, "https://www.openstreetmap.org/edit?editor=id#map=19/%.6f/%.6f", d.lat, d.lon)))) }
            catch (e: Exception) { toast("No browser") }
        }
        .setNeutralButton("GET DEFLOCK") { _, _ ->
            try { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("market://search?q=DeFlock"))) }
            catch (e: Exception) { try { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://deflock.org"))) } catch (e2: Exception) { } }
        }
        .setNegativeButton("CANCEL", null).show()
}

// ---- PI LINK: the NinjaWatch Pi over Bluetooth -----------------------------------------------
private fun MainActivity.piPage(): View {
    val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(16)) }
    backBar("PI LINK", v)
    val grey = 0xFFBBBBBB.toInt()
    v.addView(tv("Your Pi Zero 2 W with the SDR stick: it decodes tire sensors and planes, logs everything to its SD card, and sends it here over Bluetooth (about 30 ft). They show in LOG, the SAME CAR alerts and the SKY radar, as if the stick were plugged in here.", 13f, grey).apply { setPadding(0, dp(6), 0, dp(6)) })
    val conn = btn("") {}
    val status = tv("", 15f, MainActivity.GREEN, true)
    v.addView(conn); v.addView(status)

    v.addView(tv("\nLIVE", 14f, MainActivity.CYAN, true))
    val hud = tv("", 14f, Color.WHITE)
    v.addView(hud)

    v.addView(tv("\nLISTEN FOR", 14f, MainActivity.CYAN, true))
    val modes = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    val modeBtns = Sdr.Mode.values().map { m -> btn(m.label) { Sdr.mode = m; PiLink.sendSettings(); show(24) }.also { modes.addView(it, lp(0, WRAP, 1f).apply { setMargins(dp(2), 0, dp(2), 0) }) } to m }
    v.addView(modes)
    v.addView(tv("BOTH takes turns: planes 30 seconds, tires 60. A second SDR stick isn't used yet.", 12f, grey))
    val freqs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    for (f in listOf(315f, 433.92f)) freqs.addView(btn("$f MHz", if (Sdr.tireMHz == f) MainActivity.PINK else MainActivity.CYAN) { Sdr.tireMHz = f; PiLink.sendSettings(); show(24) },
        lp(0, WRAP, 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
    v.addView(freqs)
    v.addView(tv("315 MHz for most US cars, 433.92 MHz for European and many Asian ones.", 12f, grey))

    v.addView(tv("\nTIRE SENSORS JUST HEARD", 14f, MainActivity.CYAN, true))
    val list = tv("", 13f, Color.WHITE)
    v.addView(list)

    v.addView(tv("\nSETTING UP THE PI", 14f, MainActivity.CYAN, true))
    v.addView(tv("1. Flash Raspberry Pi OS Lite (64-bit) to the SD card with Raspberry Pi Imager. In its settings, turn on SSH and enter your home WiFi.\n" +
        "2. Plug the SDR stick into the Pi's USB hub (the port marked USB, not PWR IN). Power it up and wait 2 minutes.\n" +
        "3. From a computer or phone SSH app, log in to the Pi and run:\n" +
        "curl -fsSL https://raw.githubusercontent.com/goodvibesncreations-hue/NinjaWatch-Android/main/pi/install.sh | sudo bash\n" +
        "4. When it says Done, tap CONNECT above. After that it works anywhere, no WiFi needed.", 13f, Color.WHITE))
    v.addView(btn("COPY THE INSTALL COMMAND", MainActivity.YELLOW) {
        val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("NinjaWatch Pi install",
            "curl -fsSL https://raw.githubusercontent.com/goodvibesncreations-hue/NinjaWatch-Android/main/pi/install.sh | sudo bash"))
        toast("Copied")
    })
    v.addView(btn("FORGET PI", 0xFF888888.toInt()) { PiLink.forget(); show(24) })

    fun upd() {
        conn.text = if (PiLink.wanted) "PI LINK: ON (tap to turn off)" else "PI LINK: OFF (tap to connect)"
        status.text = PiLink.status
        status.setTextColor(if (PiLink.connected) MainActivity.GREEN else MainActivity.YELLOW)
        val planes = synchronized(Sky) { Sky.aircraft.values.count { it.local } }
        hud.text = if (!PiLink.connected) "Not connected." else
            PiLink.describe().ifEmpty { "Waiting for the Pi's first report..." } +
            "\nThis session: ${PiLink.planeMsgs} plane messages ($planes aircraft on SKY) · ${PiLink.tireLines} sensor reports"
        for ((b, m) in modeBtns) b.background = box(if (Sdr.mode == m) 0xFF3A1060.toInt() else MainActivity.PANEL, if (Sdr.mode == m) MainActivity.PINK else MainActivity.CYAN, 8)
        list.text = synchronized(Sdr.recentTpms) { if (Sdr.recentTpms.isEmpty()) "None yet. Tire sensors mostly transmit while cars are moving." else Sdr.recentTpms.take(15).joinToString("\n") }
    }
    conn.setOnClickListener {
        PiLink.setWanted(this, !PiLink.wanted)
        if (PiLink.wanted && !Engine.scanning) toast("Tip: press START at the top so alerts work in the background")
        upd()
    }
    upd()
    extraRefresh = { upd() }
    PiLink.onChange = { if (page == 24) upd() }
    val sc = ScrollView(this); sc.addView(v); return sc
}
