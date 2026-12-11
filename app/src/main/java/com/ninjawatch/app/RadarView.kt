package com.ninjawatch.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

// SKY RADAR: the aircraft around you on a scope, with their flight paths.
class RadarView(ctx: Context) : View(ctx) {
    var selected: String? = null
    var onSelect: ((Sky.Aircraft?) -> Unit)? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private var cx = 0f; private var cy = 0f; private var rad = 0f
    private val green = 0xFF00FF88.toInt(); private val dim = 0xFF0A5A30.toInt()

    private fun place(dist: Double, brg: Double): FloatArray? {
        if (dist > Sky.rangeNm * 1.05) return null
        val k = (dist / Sky.rangeNm * rad).toFloat()
        val a = Math.toRadians(brg)
        return floatArrayOf(cx + (sin(a) * k).toFloat(), cy - (cos(a) * k).toFloat())
    }

    override fun onDraw(cv: Canvas) {
        cx = width / 2f; cy = height / 2f; rad = min(width, height) / 2f - 8
        p.style = Paint.Style.FILL; p.color = 0xFF000000.toInt(); cv.drawCircle(cx, cy, rad, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f
        p.color = dim
        for (k in 1..3) cv.drawCircle(cx, cy, rad * k / 3, p)
        cv.drawLine(cx - rad, cy, cx + rad, cy, p); cv.drawLine(cx, cy - rad, cx, cy + rad, p)
        p.color = green; p.strokeWidth = 3f; cv.drawCircle(cx, cy, rad, p)
        // The sweep, a fading wedge.
        val sw = (System.currentTimeMillis() % 4000) / 4000.0 * 2 * Math.PI
        for (k in 0..14) {
            val a = sw - k * 0.035
            p.color = ((0xC0 - k * 12).coerceAtLeast(10) shl 24) or 0x00FF88
            cv.drawLine(cx, cy, cx + (sin(a) * rad).toFloat(), cy - (cos(a) * rad).toFloat(), p)
        }
        t.textSize = rad / 12; t.color = green
        cv.drawText("N", cx - t.measureText("N") / 2, cy - rad + t.textSize + 4, t)
        for (k in 1..3) {
            val s = "${Sky.rangeNm * k / 3}"
            cv.drawText(s, cx + 4, cy - rad * k / 3 - 4, t.apply { textSize = rad / 18; color = dim })
        }
        // Home: a throwing star.
        p.style = Paint.Style.FILL; p.color = 0xFFFFFFFF.toInt()
        val st = Path()
        for (i in 0 until 8) {
            val a = Math.toRadians(i * 45.0); val rr = if (i % 2 == 0) rad / 22 else rad / 55
            val x = (cx + cos(a) * rr).toFloat(); val y = (cy + sin(a) * rr).toFloat()
            if (i == 0) st.moveTo(x, y) else st.lineTo(x, y)
        }
        st.close(); cv.drawPath(st, p)

        if (!Sky.hasHome()) return
        val list = Sky.snapshot()
        // Flight paths first.
        p.style = Paint.Style.STROKE; p.strokeWidth = 3f
        for (a in list) {
            if (a.trail.size < 2) continue
            p.color = (Sky.colorFor(a) and 0x00FFFFFF) or 0x90000000.toInt()
            var prev: FloatArray? = null
            for (pt in a.trail) {
                val q = place(Sky.distanceNm(Sky.homeLat, Sky.homeLon, pt[0], pt[1]), Sky.bearingDeg(Sky.homeLat, Sky.homeLon, pt[0], pt[1]))
                if (q != null && prev != null) cv.drawLine(prev[0], prev[1], q[0], q[1], p)
                prev = q
            }
        }
        var labelled = 0
        t.textSize = rad / 16
        for (a in list) {
            if (!a.hasPos) continue
            val q = place(a.dist, a.bearing) ?: continue
            val c = Sky.colorFor(a)
            val sel = a.hex == selected
            val L = rad / (if (sel) 14 else 20)
            p.style = Paint.Style.FILL; p.color = c
            if (a.track < 0) cv.drawCircle(q[0], q[1], L / 2, p) else {
                val ang = Math.toRadians(a.track.toDouble())
                val sx = sin(ang).toFloat(); val cxv = cos(ang).toFloat()
                val path = Path()
                path.moveTo(q[0] + sx * L, q[1] - cxv * L)
                path.lineTo(q[0] - sx * L * 0.6f + cxv * L * 0.6f, q[1] + cxv * L * 0.6f + sx * L * 0.6f)
                path.lineTo(q[0] - sx * L * 0.6f - cxv * L * 0.6f, q[1] + cxv * L * 0.6f - sx * L * 0.6f)
                path.close(); cv.drawPath(path, p)
            }
            if (sel) { p.style = Paint.Style.STROKE; p.color = 0xFFFFFFFF.toInt(); cv.drawCircle(q[0], q[1], L * 1.8f, p) }
            if (labelled < 6 || a.flags != 0 || sel) {
                t.color = c
                cv.drawText(a.name(), q[0] + L + 4, q[1] + t.textSize / 3, t)
                labelled++
            }
        }
        postInvalidateOnAnimation()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action != MotionEvent.ACTION_UP) return true
        var best: Sky.Aircraft? = null; var bd = (rad / 8) * (rad / 8)
        for (a in Sky.snapshot()) {
            if (!a.hasPos) continue
            val q = place(a.dist, a.bearing) ?: continue
            val d = (q[0] - e.x) * (q[0] - e.x) + (q[1] - e.y) * (q[1] - e.y)
            if (d < bd) { bd = d; best = a }
        }
        selected = best?.hex
        onSelect?.invoke(best)
        invalidate()
        return true
    }
}
