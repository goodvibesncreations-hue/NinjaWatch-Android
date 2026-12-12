package com.ninjawatch.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// The ninja clan: the same seven characters as the NinjaWatch board, drawn
// the same way -- hood, eye slit, headband with flying tails, sash, weapon.
class Clan(val name: String, val suit: Int, val suitLt: Int, val band: Int, val bandHi: Int, val weapon: Int, val about: String)

object Ninjas {
    const val STAR = 0; const val KATANA = 1; const val KUNAI = 2; const val FAN = 3
    private fun c(v: Int): Int {       // RGB565, as the board stores them, to ARGB
        val r = (v shr 11) and 31; val g = (v shr 5) and 63; val b = v and 31
        return (0xFF shl 24) or ((r * 255 / 31) shl 16) or ((g * 255 / 63) shl 8) or (b * 255 / 31)
    }
    val ALL = listOf(
        Clan("SHADOW", c(0x2965), c(0x4A69), c(0xD800), c(0xFB6A), STAR, "Watches the cameras that watch you."),
        Clan("STORM", c(0x212A), c(0x4A55), c(0xFEA0), c(0xFFF0), KATANA, "Hunts body cameras and plate readers."),
        Clan("BLAZE", c(0xA800), c(0xD1A6), c(0xFE60), c(0xFFB0), KUNAI, "Smokes out skimmers and hacking gear."),
        Clan("JADE", c(0x1B85), c(0x3D09), c(0xFFFF), c(0xC618), KATANA, "Finds the trackers that follow you."),
        Clan("GHOST", c(0xBDF7), c(0xE71C), c(0x2B5F), c(0x6D9F), STAR, "Sees through hidden cameras and glasses."),
        Clan("WIND", c(0x500F), c(0x7A39), c(0x07FF), c(0x9FFF), FAN, "Reads the sky: drones and aircraft."),
        Clan("GOLD", c(0xCC40), c(0xFE60), c(0x2104), c(0x4208), KATANA, "Master of the clan."),
    )
}

class NinjaView(ctx: Context) : View(ctx) {
    var clan: Clan = Ninjas.ALL[0]
        set(v) { field = v; invalidate() }
    var line: String? = null
    private var lineUntil = 0L
    private var jumpAt = 0L
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF000000.toInt() }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF000000.toInt(); typeface = Typeface.MONOSPACE }
    private val skin = 0xFFF4C07A.toInt()
    private val r = RectF()

    fun say(s: String, ms: Long = 5000) { line = s; lineUntil = System.currentTimeMillis() + ms; invalidate() }
    fun jump() { jumpAt = System.currentTimeMillis(); invalidate() }

    override fun onDraw(cv: Canvas) {
        val now = System.currentTimeMillis()
        val w = width.toFloat(); val h = height.toFloat()
        // The ninja is 60 units tall (hood to feet) and 50 wide with his arms.
        val bubbleRoom = if (line != null && now < lineUntil) 0.30f else 0.08f
        val s = min(w / 70f, h * (1 - bubbleRoom) / 66f)
        val cx = w / 2
        val ground = h - 4 * s
        val breathe = sin(now / 600.0).toFloat() * 0.6f * s
        val jt = (now - jumpAt) / 600f
        val jump = if (jt in 0f..1f) -sin(jt * Math.PI).toFloat() * 10f * s else 0f
        val hy = ground - 60 * s + jump + breathe            // top of the hood
        Look.drawBackground(cv, w, h, now, resources.displayMetrics.density)
        ink.strokeWidth = max(2f, s * 0.9f)

        // Shadow.
        p.color = 0x55000000
        val sh = 1f - min(1f, abs(jump) / (12 * s))
        cv.drawOval(cx - 18 * s * sh, ground - 2 * s, cx + 18 * s * sh, ground + 2 * s, p)

        fun box(l: Float, t: Float, rr: Float, b: Float, rad: Float, col: Int) {
            r.set(l, t, rr, b)
            p.color = col; cv.drawRoundRect(r, rad, rad, p)
            cv.drawRoundRect(r, rad, rad, ink)
        }
        val suit = clan.suit; val lt = clan.suitLt
        // Legs and feet.
        val legTop = hy + 40 * s
        box(cx - 11 * s, legTop, cx - 2 * s, ground, 3 * s, suit)
        box(cx + 2 * s, legTop, cx + 11 * s, ground, 3 * s, suit)
        box(cx - 13 * s, ground - 4 * s, cx - 1 * s, ground, 2 * s, lt)
        box(cx + 1 * s, ground - 4 * s, cx + 13 * s, ground, 2 * s, lt)
        // Katana behind him, hilt over the shoulder.
        if (clan.weapon == Ninjas.KATANA) {
            p.color = 0xFF333333.toInt(); p.strokeWidth = 3.2f * s; p.style = Paint.Style.STROKE
            cv.drawLine(cx + 14 * s, legTop + 2 * s, cx - 20 * s, hy + 8 * s, p)
            p.color = 0xFFC0C0C0.toInt(); p.strokeWidth = 1.2f * s
            cv.drawLine(cx - 15 * s, hy + 14 * s, cx - 21 * s, hy + 7 * s, p)
            p.style = Paint.Style.FILL
            p.color = 0xFFFFCC00.toInt(); cv.drawCircle(cx - 14.5f * s, hy + 15 * s, 2.4f * s, p)
        }
        // Torso.
        box(cx - 13 * s, hy + 22 * s, cx + 13 * s, legTop + 3 * s, 5 * s, suit)
        // Arms: a sway at rest, both up in a jump.
        val armUp = jump < -2 * s
        val sway = sin(now / 900.0).toFloat() * 2 * s
        for (sg in intArrayOf(-1, 1)) {
            val x0 = cx + sg * 13 * s
            val x1 = cx + sg * 20 * s
            if (armUp) {
                box(min(x0, x1), hy + 6 * s, max(x0, x1), hy + 26 * s, 3 * s, lt)
            } else {
                box(min(x0, x1), hy + 24 * s + sway * sg, max(x0, x1), hy + 42 * s + sway * sg, 3 * s, lt)
            }
        }
        // Sash, one end hanging.
        box(cx - 13 * s, hy + 33 * s, cx + 13 * s, hy + 37 * s, 1 * s, clan.band)
        val tail = Path().apply { moveTo(cx + 5 * s, hy + 36 * s); lineTo(cx + 9 * s, hy + 36 * s); lineTo(cx + 8 * s, hy + 43 * s); close() }
        p.color = clan.band; cv.drawPath(tail, p); cv.drawPath(tail, ink)
        // Weapon in the sash.
        when (clan.weapon) {
            Ninjas.STAR -> star(cv, cx - 6 * s, hy + 35 * s, 3.2f * s, now)
            Ninjas.KUNAI -> for (k in 0..1) {
                val x = cx - 9 * s + k * 5 * s
                p.color = 0xFF333333.toInt(); cv.drawRect(x - 0.8f * s, hy + 30 * s, x + 0.8f * s, hy + 34 * s, p)
                p.color = 0xFFC0C0C0.toInt()
                val b = Path().apply { moveTo(x - 1.6f * s, hy + 34 * s); lineTo(x + 1.6f * s, hy + 34 * s); lineTo(x, hy + 41 * s); close() }
                cv.drawPath(b, p); cv.drawPath(b, ink)
            }
            Ninjas.FAN -> {
                p.color = clan.bandHi
                r.set(cx - 12 * s, hy + 31 * s, cx, hy + 43 * s)
                cv.drawArc(r, 180f, 180f, true, p); cv.drawArc(r, 180f, 180f, true, ink)
                for (k in 0..4) {
                    val a = Math.toRadians(180.0 + k * 45.0)
                    cv.drawLine(cx - 6 * s, hy + 37 * s, (cx - 6 * s + Math.cos(a) * 6 * s).toFloat(), (hy + 37 * s + Math.sin(a) * 6 * s).toFloat(), ink)
                }
            }
        }
        // Head: the hood, rounder at the top, with hood bumps for ears.
        p.color = suit
        cv.drawCircle(cx - 15 * s, hy + 13 * s, 3 * s, p); cv.drawCircle(cx - 15 * s, hy + 13 * s, 3 * s, ink)
        cv.drawCircle(cx + 15 * s, hy + 13 * s, 3 * s, p); cv.drawCircle(cx + 15 * s, hy + 13 * s, 3 * s, ink)
        box(cx - 15 * s, hy, cx + 15 * s, hy + 24 * s, 8 * s, lt)
        r.set(cx - 12 * s, hy + 2 * s, cx + 12 * s, hy + 21 * s); p.color = suit; cv.drawRoundRect(r, 5 * s, 5 * s, p)
        // The eye slit.
        box(cx - 11 * s, hy + 6 * s, cx + 11 * s, hy + 13 * s, 2 * s, skin)
        // Eyes: narrowed, brows slanting in; a blink now and then.
        val blink = (now / 140) % 25 == 0L
        for (sg in intArrayOf(-1, 1)) {
            val ex = cx + sg * 5 * s; val ey = hy + 9.5f * s
            if (blink) {
                ink.strokeWidth = s; cv.drawLine(ex - 3 * s, ey, ex + 3 * s, ey, ink); ink.strokeWidth = max(2f, s * 0.9f)
            } else {
                p.color = 0xFFFFFFFF.toInt(); cv.drawOval(ex - 3 * s, ey - 2 * s, ex + 3 * s, ey + 2 * s, p)
                p.color = 0xFF000000.toInt(); cv.drawCircle(ex - sg * 0.5f * s, ey, 1.3f * s, p)
                p.color = 0xFFFFFFFF.toInt(); cv.drawCircle(ex - sg * 0.5f * s - 0.5f * s, ey - 0.5f * s, 0.4f * s, p)
            }
            p.color = 0xFF000000.toInt(); p.strokeWidth = 1.3f * s; p.style = Paint.Style.STROKE
            cv.drawLine(cx + sg * 9 * s, hy + 6 * s, cx + sg * 2 * s, hy + 7.5f * s, p)
            p.style = Paint.Style.FILL
        }
        // Folds in the face wrap.
        p.color = lt; p.strokeWidth = 0.8f * s; p.style = Paint.Style.STROKE
        cv.drawLine(cx - 8 * s, hy + 16 * s, cx + 8 * s, hy + 16 * s, p)
        cv.drawLine(cx - 6 * s, hy + 19 * s, cx + 6 * s, hy + 19 * s, p)
        p.style = Paint.Style.FILL
        // Headband tails, a travelling wave off the knot.
        val ph = (now % 900) / 900.0 * 2 * Math.PI
        val kx = cx + 14 * s; val ky = hy + 4 * s
        for (k in 0..1) {
            val path = Path(); path.moveTo(kx, ky)
            for (i in 1..4) {
                val nx = kx + 4.5f * s * i
                val ny = ky + (2 + k * 3) * s * i / 2 + (sin(ph - i * 1.3 + k) * s * i / 2).toFloat()
                path.lineTo(nx, ny)
            }
            p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
            p.color = 0xFF000000.toInt(); p.strokeWidth = 3.2f * s; cv.drawPath(path, p)
            p.color = clan.band; p.strokeWidth = 2f * s; cv.drawPath(path, p)
            p.style = Paint.Style.FILL
        }
        box(cx - 15 * s, hy + 2 * s, cx + 15 * s, hy + 6 * s, 1 * s, clan.band)
        p.color = clan.band; cv.drawCircle(kx, ky, 2.4f * s, p); cv.drawCircle(kx, ky, 2.4f * s, ink)
        // The clan mark on the band.
        val m = Path().apply { moveTo(cx, hy + 2.6f * s); lineTo(cx + 1.6f * s, hy + 4 * s); lineTo(cx, hy + 5.4f * s); lineTo(cx - 1.6f * s, hy + 4 * s); close() }
        p.color = suit; cv.drawPath(m, p)

        // The pet: the ninja cat patrols the floor; the others are Look's.
        val kind = Look.pet
        if (kind == "NINJA CAT") cat(cv, cx, ground, s, now)
        else if (kind != "OFF") Look.drawPet(cv, kind, cx, ground, s, now, clan.band, cx + 6 * s)

        // The speech bubble.
        val ln = line
        if (ln != null && now < lineUntil) bubble(cv, ln, cx, hy - 6 * s, w)
        postInvalidateOnAnimation()
    }


    private fun cat(cv: Canvas, cx: Float, ground: Float, s: Float, now: Long) {
        val t = now / 4000.0
        val x = cx + 27 * s * sin(t).toFloat() + (if (sin(t) > 0) 4 * s else -4 * s)
        val dir = if (kotlin.math.cos(t) >= 0) 1f else -1f      // facing where it walks
        val step = if ((now / 180) % 2 == 0L) 0.6f * s else 0f
        val k = 0.55f * s
        val y = ground
        p.color = 0xFF151515.toInt()
        // Tail, curling up behind.
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f * k; p.strokeCap = Paint.Cap.ROUND
        val tail = Path().apply { moveTo(x - dir * 7 * k, y - 6 * k); quadTo(x - dir * 13 * k, y - 8 * k, x - dir * 11 * k, y - 15 * k) }
        cv.drawPath(tail, p)
        p.style = Paint.Style.FILL
        // Legs, body, head, ears.
        cv.drawRect(x - 6 * k, y - 4 * k, x - 4 * k, y - step, p)
        cv.drawRect(x + 4 * k, y - 4 * k, x + 6 * k, y - (0.6f * s - step), p)
        cv.drawOval(x - 8 * k, y - 10 * k, x + 8 * k, y - 3 * k, p)
        val hx = x + dir * 8 * k; val hy = y - 11 * k
        cv.drawCircle(hx, hy, 4.2f * k, p)
        val ear = Path().apply {
            moveTo(hx - 3.6f * k, hy - 2 * k); lineTo(hx - 2.6f * k, hy - 7 * k); lineTo(hx - 0.6f * k, hy - 3.4f * k); close()
            moveTo(hx + 3.6f * k, hy - 2 * k); lineTo(hx + 2.6f * k, hy - 7 * k); lineTo(hx + 0.6f * k, hy - 3.4f * k); close()
        }
        cv.drawPath(ear, p)
        // A scarf in the clan's colour, and green eyes.
        p.color = clan.band; cv.drawRect(hx - 3.4f * k, hy + 2.6f * k, hx + 3.4f * k, hy + 4.2f * k, p)
        p.color = 0xFF7CFC00.toInt()
        cv.drawCircle(hx - 1.6f * k + dir * 0.6f * k, hy - 0.6f * k, 0.9f * k, p)
        cv.drawCircle(hx + 1.6f * k + dir * 0.6f * k, hy - 0.6f * k, 0.9f * k, p)
    }

    private fun star(cv: Canvas, x: Float, y: Float, rr: Float, now: Long) {
        cv.save(); cv.rotate((now / 8 % 360).toFloat() * 0f, x, y)
        val path = Path()
        for (i in 0 until 8) {
            val a = Math.toRadians(i * 45.0)
            val rad = if (i % 2 == 0) rr else rr * 0.4f
            val px = (x + Math.cos(a) * rad).toFloat(); val py = (y + Math.sin(a) * rad).toFloat()
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()
        p.color = 0xFFC8C8C8.toInt(); cv.drawPath(path, p); cv.drawPath(path, ink)
        p.color = 0xFF000000.toInt(); cv.drawCircle(x, y, rr * 0.2f, p)
        cv.restore()
    }

    private fun bubble(cv: Canvas, s: String, cx: Float, bottom: Float, w: Float) {
        val maxW = min(w * 0.9f, 900f)
        text.textSize = max(28f, min(48f, w / 22f))
        val words = s.split(' ')
        val lines = ArrayList<String>()
        var cur = ""
        for (wd in words) {
            val t = if (cur.isEmpty()) wd else "$cur $wd"
            if (text.measureText(t) > maxW - 40 && cur.isNotEmpty()) { lines.add(cur); cur = wd } else cur = t
        }
        if (cur.isNotEmpty()) lines.add(cur)
        val lh = text.textSize * 1.2f
        val bw = (lines.maxOfOrNull { text.measureText(it) } ?: 0f) + 40
        val bh = lines.size * lh + 24
        val left = (cx - bw / 2).coerceIn(8f, w - bw - 8)
        val top = max(8f, bottom - bh - 16)
        r.set(left, top, left + bw, top + bh)
        p.color = 0xFFFFFFFF.toInt(); cv.drawRoundRect(r, 18f, 18f, p)
        ink.strokeWidth = 4f; cv.drawRoundRect(r, 18f, 18f, ink)
        val tail = Path().apply { moveTo(cx - 14, top + bh - 2); lineTo(cx + 14, top + bh - 2); lineTo(cx, top + bh + 18); close() }
        cv.drawPath(tail, p)
        lines.forEachIndexed { i, l -> cv.drawText(l, left + 20, top + 12 + lh * (i + 0.8f), text) }
    }
}
