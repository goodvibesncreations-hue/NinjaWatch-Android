package com.ninjawatch.app

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

// Themes, backgrounds and pets, after the NinjaWatch CYD's own. The colour
// themes are the board's palettes, value for value; the backgrounds and pets
// are drawn fresh for the tablet's screen.
object Look {
    class Theme(val name: String, val bg: Int, val panel: Int, val cyan: Int, val pink: Int, val purple: Int, val yellow: Int, val green: Int)

    private fun c(v: Int): Int {
        val r = (v shr 11) and 31; val g = (v shr 5) and 63; val b = v and 31
        return (0xFF shl 24) or ((r * 255 / 31) shl 16) or ((g * 255 / 63) shl 8) or (b * 255 / 31)
    }
    private fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(x: Int, s: Int) = (x shr s) and 0xFF
        fun m(s: Int) = (ch(a, s) + (ch(b, s) - ch(a, s)) * t).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (m(16) shl 16) or (m(8) shl 8) or m(0)
    }
    // A board palette: bg, purple, cyan, pink, vapor yellow, green.
    private fun board(name: String, bg: Int, purple: Int, cyan: Int, pink: Int, yellow: Int, green: Int): Theme {
        val b = c(bg); val pu = c(purple)
        return Theme(name, b, mix(b, pu, 0.14f), c(cyan), c(pink), pu, c(yellow), c(green))
    }

    val THEMES = listOf(
        Theme("NINJA", 0xFF0A000F.toInt(), 0xFF1A0A2A.toInt(), 0xFF00FFF5.toInt(), 0xFFFF2D78.toInt(), 0xFFB967FF.toInt(), 0xFFFFFB96.toInt(), 0xFF00FF88.toInt()),
        board("VAPRW4VE", 0x0801, 0xAC1F, 0x07FF, 0xF96F, 0xFFD2, 0x07E0),
        board("CYB3RGR33N", 0x0000, 0x07E0, 0x2FE6, 0x8FE8, 0xCFEA, 0x07E0),
        board("AMB3RTERM", 0x0800, 0xFD20, 0xFEA0, 0xFCC0, 0xFFE0, 0xFEA0),
        board("BUBBL3GUM", 0x1002, 0xF81F, 0xFB9D, 0xF96F, 0xFFF0, 0xFB56),
        board("GH0ST", 0x0000, 0xFFFF, 0xF79E, 0xC638, 0xFFFF, 0xFFFF),
        board("BL00D", 0x1000, 0xF800, 0xFB2C, 0xFAEB, 0xFC60, 0xF800),
        board("DU5K", 0x200A, 0x4935, 0x6EDF, 0xDB75, 0xFECA, 0x6ED5),
    )
    val theme: Theme get() = if (!Engine.ready()) THEMES[0] else THEMES[Engine.prefs().getInt("theme", 0).coerceIn(0, THEMES.size - 1)]

    val BACKGROUNDS = listOf("NONE", "DIGITAL", "STARFIELD", "SHURIKEN", "AQUARIUM", "TERMINAL", "FIREFLIES", "FIRE", "SNOWFALL", "SPECTRUM", "SYNTHWAVE", "BLACK")
    val background: String get() = if (!Engine.ready()) "NONE" else Engine.prefs().getString("bg", "NONE") ?: "NONE"

    val PETS = listOf("OFF", "NINJA CAT", "YETI", "MEATY", "MOTHMAN", "BALL & CHAIN")
    val pet: String get() {
        if (!Engine.ready()) return "NINJA CAT"
        val p = Engine.prefs()
        return p.getString("pet_kind", null) ?: if (p.getBoolean("pet", true)) "NINJA CAT" else "OFF"
    }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mono = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }

    // A fixed pseudo-random number in [0, 1) for (i, salt): particles need no stored state.
    private fun rnd(i: Int, salt: Int): Float {
        var x = i * 374761393 + salt * 668265263
        x = (x xor (x ushr 13)) * 1274126177
        return ((x xor (x ushr 16)) and 0xFFFFFF) / 16777216f
    }
    private fun alpha(col: Int, a: Float) = (((a.coerceIn(0f, 1f) * 255).toInt()) shl 24) or (col and 0xFFFFFF)

    // ---- backgrounds -------------------------------------------------------------------
    fun drawBackground(cv: Canvas, w: Float, h: Float, now: Long, d: Float) {
        val t = theme
        p.style = Paint.Style.FILL; p.shader = null
        when (background) {
            "BLACK" -> cv.drawColor(0xFF000000.toInt())
            "DIGITAL" -> {
                cv.drawColor(0xFF000000.toInt())
                val cs = 16 * d; mono.textSize = cs
                val cols = (w / cs).toInt() + 1
                val glyphs = "01アイウエオカキクケコサシスセソ0123456789ABCDEF<>{}#$%"
                for (i in 0 until cols) {
                    val speed = 0.08f + rnd(i, 1) * 0.16f
                    val len = 8 + (rnd(i, 2) * 14).toInt()
                    val head = ((now * speed + rnd(i, 3) * 4000) % (h + len * cs)).toFloat()
                    for (k in 0 until len) {
                        val y = head - k * cs; if (y < 0 || y > h + cs) continue
                        val g = glyphs[((rnd(i * 31 + k, (now / 160).toInt()) * glyphs.length).toInt()) % glyphs.length]
                        mono.color = if (k == 0) 0xFFEFFFEF.toInt() else alpha(t.green, 1f - k / len.toFloat())
                        cv.drawText(g.toString(), i * cs, y, mono)
                    }
                }
            }
            "STARFIELD" -> {
                cv.drawColor(0xFF02000A.toInt())
                val cx = w / 2; val cy = h / 2
                for (i in 0 until 160) {
                    val z = 1f - ((now / 6000f + rnd(i, 7)) % 1f)
                    val x = cx + (rnd(i, 8) - 0.5f) * w / z * 0.5f; val y = cy + (rnd(i, 9) - 0.5f) * h / z * 0.5f
                    if (x < 0 || x > w || y < 0 || y > h) continue
                    p.color = alpha(if (i % 7 == 0) t.cyan else 0xFFFFFFFF.toInt(), (1 - z) * 1.4f)
                    cv.drawCircle(x, y, (1.6f - z) * 1.6f * d, p)
                }
            }
            "SHURIKEN" -> {   // throwing stars spinning across a night sky
                cv.drawColor(0xFF06020F.toInt())
                for (i in 0 until 14) {
                    val sp = 0.03f + rnd(i, 11) * 0.05f
                    val x = ((now * sp * d + rnd(i, 12) * w * 2) % (w + 120 * d)) - 60 * d
                    val y = h * (0.06f + rnd(i, 13) * 0.6f) + sin(now / 900.0 + i).toFloat() * 10 * d
                    val sz = (8 + rnd(i, 14) * 14) * d
                    val ang = now / (90f + rnd(i, 15) * 120f)
                    p.color = alpha(if (i % 3 == 0) t.pink else 0xFFB8C0D0.toInt(), 0.55f + rnd(i, 16) * 0.4f)
                    star(cv, x, y, sz, ang)
                }
            }
            "AQUARIUM" -> {
                p.shader = LinearGradient(0f, 0f, 0f, h, 0xFF023047.toInt(), 0xFF01121F.toInt(), Shader.TileMode.CLAMP)
                cv.drawRect(0f, 0f, w, h, p); p.shader = null
                for (i in 0 until 30) {     // bubbles
                    val y = h - ((now * (0.03f + rnd(i, 21) * 0.04f) * d + rnd(i, 22) * h) % (h + 20))
                    val x = rnd(i, 23) * w + sin(now / 500.0 + i).toFloat() * 4 * d
                    p.style = Paint.Style.STROKE; p.strokeWidth = 1.2f * d; p.color = 0x88BFEFFF.toInt()
                    cv.drawCircle(x, y, (2 + rnd(i, 24) * 4) * d, p)
                }
                p.style = Paint.Style.FILL
                val fishCols = intArrayOf(t.pink, t.yellow, t.cyan, 0xFFFF8C1A.toInt(), t.purple)
                for (i in 0 until 6) {
                    val sp = 0.025f + rnd(i, 25) * 0.03f
                    val span = w + 80 * d
                    val pos = (now * sp * d + rnd(i, 26) * span) % (2 * span)
                    val dir = if (pos < span) 1f else -1f
                    val x = if (dir > 0) pos - 40 * d else 2 * span - pos - 40 * d
                    val y = h * (0.15f + rnd(i, 27) * 0.55f) + sin(now / 700.0 + i).toFloat() * 6 * d
                    val L = (14 + rnd(i, 28) * 12) * d
                    p.color = fishCols[i % fishCols.size]
                    cv.drawOval(x - L / 2, y - L / 4, x + L / 2, y + L / 4, p)
                    val tail = Path().apply { moveTo(x - dir * L / 2, y); lineTo(x - dir * L * 0.85f, y - L / 4); lineTo(x - dir * L * 0.85f, y + L / 4); close() }
                    cv.drawPath(tail, p)
                    p.color = 0xFF000000.toInt(); cv.drawCircle(x + dir * L * 0.28f, y - L * 0.05f, 1.6f * d, p)
                }
                p.color = 0xFF3B2A14.toInt(); cv.drawRect(0f, h - 10 * d, w, h, p)
            }
            "TERMINAL" -> {
                cv.drawColor(0xFF000000.toInt())
                val ls = 15 * d; mono.textSize = ls * 0.8f
                val rows = (h / ls).toInt() + 1
                val tick = (now / 350).toInt()
                val verbs = arrayOf("INIT", "PROBE", "SCAN", "MOUNT", "AUTH", "PARSE", "TRACE", "PING", "SYNC", "LOAD")
                val tails = arrayOf("OK", "DONE", "READY", "--", "FAIL", "...")
                for (r in 0 until rows) {
                    val n = tick - rows + r
                    val line = "[" + String.format("%05d", (n * 37) and 0xFFFF) + "] " + verbs[(rnd(n, 31) * verbs.size).toInt() % verbs.size] +
                        " 0x" + Integer.toHexString((rnd(n, 32) * 0xFFFF).toInt()).uppercase() + " " + tails[(rnd(n, 33) * tails.size).toInt() % tails.size]
                    mono.color = if (line.endsWith("FAIL")) alpha(t.pink, 0.8f) else alpha(t.green, 0.25f + 0.6f * r / rows)
                    cv.drawText(line, 6 * d, (r + 1) * ls, mono)
                }
            }
            "FIREFLIES" -> {
                cv.drawColor(0xFF020804.toInt())
                for (i in 0 until 34) {
                    val x = w * (rnd(i, 41) + 0.12f * sin(now / (2600.0 + i * 50) + i).toFloat())
                    val y = h * (rnd(i, 42) * 0.8f + 0.08f * cos(now / (3100.0 + i * 40) + i * 2).toFloat())
                    val glow = (0.5f + 0.5f * sin(now / (500.0 + rnd(i, 43) * 700) + i).toFloat())
                    p.color = alpha(0xFFFFF7A0.toInt(), glow * 0.35f); cv.drawCircle(x, y, 7 * d, p)
                    p.color = alpha(0xFFFFFFC0.toInt(), glow); cv.drawCircle(x, y, 2 * d, p)
                }
            }
            "FIRE" -> {
                cv.drawColor(0xFF0A0200.toInt())
                for (i in 0 until 140) {
                    val life = ((now / (900f + rnd(i, 51) * 700f)) + rnd(i, 52)) % 1f
                    val x = rnd(i, 53) * w + sin(now / 200.0 + i).toFloat() * 6 * d * life
                    val y = h - life * h * (0.35f + rnd(i, 54) * 0.25f)
                    val col = when { life < 0.3f -> 0xFFFFF0A0.toInt(); life < 0.6f -> 0xFFFF9020.toInt(); else -> 0xFFC01810.toInt() }
                    p.color = alpha(col, (1 - life) * 0.8f)
                    cv.drawCircle(x, y, (1 - life) * 12 * d + 2 * d, p)
                }
            }
            "SNOWFALL" -> {
                p.shader = LinearGradient(0f, 0f, 0f, h, 0xFF0B1630.toInt(), 0xFF1E2C4F.toInt(), Shader.TileMode.CLAMP)
                cv.drawRect(0f, 0f, w, h, p); p.shader = null
                for (i in 0 until 110) {
                    val sp = 0.02f + rnd(i, 61) * 0.04f
                    val y = (now * sp * d + rnd(i, 62) * h) % (h + 10)
                    val x = rnd(i, 63) * w + sin(now / 1200.0 + i).toFloat() * 12 * d
                    p.color = 0xDDFFFFFF.toInt(); cv.drawCircle(x, y, (1 + rnd(i, 64) * 2.4f) * d, p)
                }
                p.color = 0xFFE8F0FF.toInt()
                val pile = Path().apply { moveTo(0f, h); lineTo(0f, h - 8 * d)
                    var x = 0f; while (x <= w) { lineTo(x, h - (8 + 4 * sin(x / (40 * d))) * d); x += 10 * d }; lineTo(w, h); close() }
                cv.drawPath(pile, p)
            }
            "SPECTRUM" -> {
                cv.drawColor(0xFF05000A.toInt())
                val n = 28; val bw = w / n
                for (i in 0 until n) {
                    val v = (0.5f + 0.25f * sin(now / 230.0 + i * 0.7).toFloat() + 0.25f * sin(now / 410.0 + i * 1.9).toFloat()).coerceIn(0.05f, 1f)
                    val segs = (v * 18).toInt()
                    for (s in 0 until segs) {
                        p.color = when { s > 14 -> t.pink; s > 10 -> t.yellow; else -> t.cyan }
                        val y = h - (s + 1) * (h * 0.6f / 18)
                        cv.drawRect(i * bw + 2 * d, y, (i + 1) * bw - 2 * d, y + h * 0.6f / 18 - 2 * d, p)
                    }
                }
            }
            "SYNTHWAVE" -> {
                val hz = h * 0.55f
                p.shader = LinearGradient(0f, 0f, 0f, hz, 0xFF12002A.toInt(), 0xFF7A1C6E.toInt(), Shader.TileMode.CLAMP)
                cv.drawRect(0f, 0f, w, hz, p); p.shader = null
                // The sun, striped near the bottom.
                val sr = minOf(w, h) * 0.22f
                p.shader = LinearGradient(0f, hz - 2 * sr, 0f, hz, t.yellow, t.pink, Shader.TileMode.CLAMP)
                cv.save(); cv.clipRect(0f, 0f, w, hz)
                cv.drawCircle(w / 2, hz - sr * 0.35f, sr, p); p.shader = null
                p.color = 0xFF3A0A4A.toInt()
                for (k in 0 until 5) { val y = hz - sr * 0.35f + k * sr * 0.16f; cv.drawRect(0f, y, w, y + sr * 0.04f * (k + 1), p) }
                cv.restore()
                p.color = 0xFF0C0018.toInt(); cv.drawRect(0f, hz, w, h, p)
                p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f * d; p.color = t.cyan
                for (k in -12..12) cv.drawLine(w / 2 + k * w * 0.02f, hz, w / 2 + k * w * 0.18f, h, p)
                val off = (now / 1400f) % 1f
                for (k in 0 until 9) { val f = (k + off) / 9f; val y = hz + (h - hz) * f * f; cv.drawLine(0f, y, w, y, p) }
                p.style = Paint.Style.FILL
            }
            else -> { }
        }
    }

    private fun star(cv: Canvas, x: Float, y: Float, r: Float, ang: Float) {
        val path = Path()
        for (k in 0 until 8) {
            val a = ang + k * Math.PI.toFloat() / 4
            val rr = if (k % 2 == 0) r else r * 0.35f
            val px = x + rr * cos(a); val py = y + rr * sin(a)
            if (k == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close(); cv.drawPath(path, p)
        val c = p.color; p.color = 0xFF000000.toInt(); cv.drawCircle(x, y, r * 0.18f, p); p.color = c
    }

    // ---- pets (the ninja cat is NinjaView's own) -----------------------------------------
    // cx: the ninja's centre; ground: the floor line; s: the ninja's scale; band: clan colour.
    fun drawPet(cv: Canvas, kind: String, cx: Float, ground: Float, s: Float, now: Long, band: Int, feetX: Float) {
        p.shader = null; p.style = Paint.Style.FILL
        when (kind) {
            "YETI" -> yeti(cv, cx, ground, s, now)
            "MEATY" -> meaty(cv, cx, ground, s, now)
            "MOTHMAN" -> mothman(cv, cx, ground, s, now)
            "BALL & CHAIN" -> ballChain(cv, feetX, ground, s, now)
        }
    }

    // A small shaggy yeti who strolls, and every so often stops for a disco point.
    private fun yeti(cv: Canvas, cx: Float, ground: Float, s: Float, now: Long) {
        val k = 0.6f * s
        val cyc = now % 20_000
        val dancing = cyc > 16_000
        val t = now / 4200.0
        val x = if (dancing) cx - 30 * s else cx - 30 * s + 8 * s * sin(t).toFloat()
        val bob = if (dancing) abs(sin(now / 160.0)).toFloat() * 2 * k else abs(sin(now / 250.0)).toFloat() * k
        val y = ground - bob
        val fur = 0xFFF2F6FF.toInt(); val shade = 0xFFC9D3E8.toInt()
        p.color = shade
        cv.drawRect(x - 7 * k, y - 6 * k, x - 3 * k, y, p); cv.drawRect(x + 3 * k, y - 6 * k, x + 7 * k, y, p)
        p.color = fur
        cv.drawOval(x - 10 * k, y - 26 * k, x + 10 * k, y - 4 * k, p)
        // shaggy fringe
        for (i in -4..4) cv.drawCircle(x + i * 2.4f * k, y - 25 * k + abs(i) * 0.5f * k, 2.4f * k, p)
        // arms: one up when dancing
        val armUp = dancing && (now / 640) % 2 == 0L
        p.color = shade
        if (armUp) cv.drawRect(x + 8 * k, y - 34 * k, x + 11 * k, y - 18 * k, p) else cv.drawRect(x + 8 * k, y - 19 * k, x + 11 * k, y - 8 * k, p)
        cv.drawRect(x - 11 * k, y - 19 * k, x - 8 * k, y - 8 * k, p)
        // face
        p.color = 0xFF6F8FD8.toInt(); cv.drawOval(x - 6 * k, y - 21 * k, x + 6 * k, y - 11 * k, p)
        p.color = 0xFF101020.toInt()
        cv.drawCircle(x - 2.4f * k, y - 17 * k, 1.1f * k, p); cv.drawCircle(x + 2.4f * k, y - 17 * k, 1.1f * k, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 0.9f * k
        cv.drawArc(x - 2.4f * k, y - 16 * k, x + 2.4f * k, y - 12.5f * k, 20f, 140f, false, p)
        p.style = Paint.Style.FILL
        if (dancing) {   // the lit floor under him
            val cols = intArrayOf(0xFFFF71CE.toInt(), 0xFF01CDFE.toInt(), 0xFFFFFB96.toInt())
            for (i in 0..2) { p.color = alpha(cols[(i + (now / 400).toInt()) % 3], 0.7f); cv.drawRect(x - 12 * k + i * 8 * k, ground, x - 5 * k + i * 8 * k, ground + 2 * k, p) }
        }
    }

    // A rolling meatball with a grumpy little face.
    private fun meaty(cv: Canvas, cx: Float, ground: Float, s: Float, now: Long) {
        val k = 0.55f * s
        val t = now / 3800.0
        val x = cx + 30 * s * sin(t).toFloat()
        val r = 9 * k; val y = ground - r
        val roll = (x / r) * 57.3f
        cv.save(); cv.rotate(roll, x, y)
        val lump = Path()
        for (i in 0 until 18) {
            val a = i * Math.PI / 9
            val rr = r * (1 + 0.08f * sin(i * 2.7).toFloat())
            val px = x + rr * cos(a).toFloat(); val py = y + rr * sin(a).toFloat()
            if (i == 0) lump.moveTo(px, py) else lump.lineTo(px, py)
        }
        lump.close()
        p.color = 0xFF8A3B1E.toInt(); cv.drawPath(lump, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.2f * k; p.color = 0xFF000000.toInt(); cv.drawPath(lump, p); p.style = Paint.Style.FILL
        p.color = 0xFFE8C9A0.toInt()
        for (i in 0 until 7) cv.drawCircle(x + r * 0.7f * (rnd(i, 71) - 0.5f) * 2, y + r * 0.7f * (rnd(i, 72) - 0.5f) * 2, 0.8f * k, p)
        cv.restore()
        // His face stays upright while the meat turns under it.
        p.color = 0xFF000000.toInt()
        cv.drawRect(x - 3.5f * k, y + 0.5f * k, x - 1 * k, y + 1.4f * k, p); cv.drawRect(x + 2 * k, y + 0.5f * k, x + 4.5f * k, y + 1.4f * k, p)
        cv.drawCircle(x - 2.2f * k, y + 2.2f * k, 0.9f * k, p); cv.drawCircle(x + 3.2f * k, y + 2.2f * k, 0.9f * k, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 0.9f * k
        cv.drawArc(x - 1 * k, y + 4 * k, x + 3 * k, y + 7 * k, 200f, 140f, false, p)
        p.style = Paint.Style.FILL; p.color = 0xFFFFFFFF.toInt(); cv.drawRect(x + 0.6f * k, y + 4.6f * k, x + 1.4f * k, y + 5.6f * k, p)
    }

    // The winged cryptid, hovering above with glowing red eyes.
    private fun mothman(cv: Canvas, cx: Float, ground: Float, s: Float, now: Long) {
        val k = 0.6f * s
        val x = cx + 26 * s + 6 * s * sin(now / 3000.0).toFloat()
        val y = ground - 58 * s + 4 * s * sin(now / 700.0).toFloat()
        val flap = 0.6f + 0.4f * sin(now / 140.0).toFloat()
        p.color = 0xFF1A1420.toInt()
        for (side in intArrayOf(-1, 1)) {
            val wing = Path().apply {
                moveTo(x, y - 6 * k)
                quadTo(x + side * 16 * k, y - 18 * k * flap, x + side * 22 * k, y - 4 * k * flap)
                quadTo(x + side * 14 * k, y + 2 * k, x + side * 18 * k, y + 10 * k * flap)
                quadTo(x + side * 8 * k, y + 6 * k, x, y + 8 * k)
                close()
            }
            cv.drawPath(wing, p)
        }
        cv.drawOval(x - 4 * k, y - 10 * k, x + 4 * k, y + 12 * k, p)
        val glow = 0.6f + 0.4f * sin(now / 400.0).toFloat()
        p.color = alpha(0xFFFF2020.toInt(), glow * 0.4f)
        cv.drawCircle(x - 1.8f * k, y - 6 * k, 2.6f * k, p); cv.drawCircle(x + 1.8f * k, y - 6 * k, 2.6f * k, p)
        p.color = alpha(0xFFFF3030.toInt(), glow)
        cv.drawCircle(x - 1.8f * k, y - 6 * k, 1.2f * k, p); cv.drawCircle(x + 1.8f * k, y - 6 * k, 1.2f * k, p)
    }

    // An iron ball chained to the ninja's ankle. Now and then he kicks it.
    private fun ballChain(cv: Canvas, feetX: Float, ground: Float, s: Float, now: Long) {
        val k = 0.6f * s
        val kick = (now % 9000) / 9000f
        val hop = if (kick > 0.9f) sin((kick - 0.9f) / 0.1 * Math.PI).toFloat() * 10 * k else 0f
        val bx = feetX + 22 * s; val r = 7 * k; val by = ground - r - hop
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.1f * k; p.color = 0xFF8A8F98.toInt()
        val links = 7
        for (i in 0 until links) {
            val f = (i + 0.5f) / links
            val lx = feetX + (bx - r - feetX) * f
            val ly = ground - 1.5f * k - sin(f * Math.PI).toFloat() * (-2 * k) - hop * f
            if (i % 2 == 0) cv.drawOval(lx - 1.6f * k, ly - 1 * k, lx + 1.6f * k, ly + 1 * k, p)
            else cv.drawOval(lx - 0.6f * k, ly - 1.4f * k, lx + 0.6f * k, ly + 1.4f * k, p)
        }
        p.style = Paint.Style.FILL; p.color = 0xFF2A2D33.toInt(); cv.drawCircle(bx, by, r, p)
        p.color = 0xFF5A606A.toInt(); cv.drawCircle(bx - r * 0.35f, by - r * 0.35f, r * 0.3f, p)
    }
}
