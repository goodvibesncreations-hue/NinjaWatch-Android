package com.ninjawatch.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

// Street map tiles from OpenStreetMap, kept on the tablet once seen: an area
// you have looked at still draws with no signal. Tiles are fetched only for
// what's on screen (no bulk downloading, per OpenStreetMap's tile policy),
// with the app named in each request and the credit always on the map.
object Tiles {
    private const val UA = "NinjaWatch-Android/1.0 (personal privacy map; github.com/goodvibesncreations-hue/NinjaWatch-Android)"
    private const val FRESH_MS = 7L * 24 * 3600_000
    private const val DISK_MAX = 80L * 1024 * 1024
    private val mem = LruCache<String, Bitmap>(80)
    private val pending = HashSet<String>()
    private val pool = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private var dir: File? = null
    private var trimmed = false
    var onLoaded: (() -> Unit)? = null

    fun init(c: Context) { if (dir == null) dir = File(c.cacheDir, "tiles").apply { mkdirs() } }

    // The tile now if it's at hand; otherwise asks for it and returns null.
    fun get(z: Int, x: Int, y: Int): Bitmap? {
        val k = "$z/$x/$y"
        mem.get(k)?.let { return it }
        synchronized(pending) { if (!pending.add(k)) return null }
        pool.execute {
            val f = File(dir, "$z/$x/$y.png")
            var bmp: Bitmap? = null
            if (f.exists()) bmp = BitmapFactory.decodeFile(f.path)
            if (bmp == null || System.currentTimeMillis() - f.lastModified() > FRESH_MS) {
                try {
                    val con = URL("https://tile.openstreetmap.org/$z/$x/$y.png").openConnection() as HttpURLConnection
                    con.connectTimeout = 10_000; con.readTimeout = 15_000
                    con.setRequestProperty("User-Agent", UA)
                    if (con.responseCode == 200) {
                        val bytes = con.inputStream.readBytes()
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { b ->
                            bmp = b
                            f.parentFile?.mkdirs(); f.writeBytes(bytes)
                        }
                    }
                } catch (e: Exception) { }   // offline: keep the old one if there is one
            }
            synchronized(pending) { pending.remove(k) }
            bmp?.let { b -> main.post { mem.put(k, b); onLoaded?.invoke() } }
            if (!trimmed) { trimmed = true; trim() }
        }
        return null
    }

    // A parent tile already in memory, for something to show while loading.
    fun memOnly(z: Int, x: Int, y: Int): Bitmap? = mem.get("$z/$x/$y")

    private fun trim() {
        val all = dir?.walkTopDown()?.filter { it.isFile }?.toList() ?: return
        var size = all.sumOf { it.length() }
        if (size <= DISK_MAX) return
        for (f in all.sortedBy { it.lastModified() }) { if (size <= DISK_MAX * 3 / 4) break; size -= f.length(); f.delete() }
    }
}

class MapView(c: Context) : View(c) {
    var lat = 39.0; var lon = -77.0; var zoom = 15.0
    var follow = true
    var showRoute = true; var showCams = true; var showDets = true; var showTails = true
    var onTap: ((String) -> Unit)? = null

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tileP = Paint(Paint.FILTER_BITMAP_FLAG)
    private val path = Path()
    private var lastX = 0f; private var lastY = 0f; private var dragging = false; private var moved = 0f

    private val scaler = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            zoom = (zoom + Math.log(d.scaleFactor.toDouble()) / Math.log(2.0)).coerceIn(3.0, 19.0)
            invalidate(); return true
        }
    })

    init { Tiles.init(c); Tiles.onLoaded = { invalidate() } }

    // ---- Web Mercator: world pixels at zoom z ------------------------------------------
    private fun wx(lon: Double, z: Double) = (lon + 180) / 360 * 256 * Math.pow(2.0, z)
    private fun wy(lat: Double, z: Double): Double {
        val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
        return (1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2 * 256 * Math.pow(2.0, z)
    }
    private fun lonOf(x: Double, z: Double) = x / (256 * Math.pow(2.0, z)) * 360 - 180
    private fun latOf(y: Double, z: Double): Double {
        val n = Math.PI - 2 * Math.PI * y / (256 * Math.pow(2.0, z))
        return Math.toDegrees(Math.atan(Math.sinh(n)))
    }
    private fun sx(lon: Double) = (wx(lon, zoom) - wx(this.lon, zoom) + width / 2).toFloat()
    private fun sy(lat: Double) = (wy(lat, zoom) - wy(this.lat, zoom) + height / 2).toFloat()

    fun centerOn(la: Double, lo: Double, z: Double? = null) { lat = la; lon = lo; if (z != null) zoom = z; invalidate() }

    override fun onDraw(cv: Canvas) {
        cv.drawColor(0xFF1A1426.toInt())
        if (follow) Engine.location?.let { lat = it.latitude; lon = it.longitude }
        drawTiles(cv)
        cv.drawColor(0x33000000)   // a touch darker, so the overlays stand out
        if (showRoute) drawRoute(cv)
        if (showTails) drawTails(cv)
        if (showDets) drawDets(cv)
        if (showCams) drawCams(cv)
        drawMe(cv)
        p.style = Paint.Style.FILL; p.textSize = 22f
        val credit = "© OpenStreetMap contributors"
        val w = p.measureText(credit)
        p.color = 0xCCFFFFFF.toInt(); cv.drawRect(width - w - 16, height - 34f, width.toFloat(), height.toFloat(), p)
        p.color = Color.BLACK; cv.drawText(credit, width - w - 8, height - 10f, p)
    }

    private fun drawTiles(cv: Canvas) {
        val z = Math.floor(zoom).toInt().coerceIn(3, 19)
        val scale = Math.pow(2.0, zoom - z)
        val cx = wx(lon, z.toDouble()); val cy = wy(lat, z.toDouble())
        val ts = 256 * scale
        val left = cx - width / 2 / scale; val top = cy - height / 2 / scale
        val n = 1 shl z
        val x0 = Math.floor(left / 256).toInt(); val y0 = Math.floor(top / 256).toInt()
        val x1 = Math.floor((left + width / scale) / 256).toInt(); val y1 = Math.floor((top + height / scale) / 256).toInt()
        val dst = RectF()
        for (ty in y0..y1) for (tx in x0..x1) {
            if (ty < 0 || ty >= n) continue
            val xx = Math.floorMod(tx, n)
            val px = ((tx * 256 - left) * scale).toFloat(); val py = ((ty * 256 - top) * scale).toFloat()
            dst.set(px, py, px + ts.toFloat() + 1, py + ts.toFloat() + 1)
            val b = Tiles.get(z, xx, ty)
            if (b != null) { cv.drawBitmap(b, null, dst, tileP); continue }
            // Still loading: stretch a parent tile if one is in memory.
            for (up in 1..3) {
                val pz = z - up; if (pz < 0) break
                val pb = Tiles.memOnly(pz, xx shr up, ty shr up) ?: continue
                val part = 256 shr up
                val sxp = (xx and ((1 shl up) - 1)) * part; val syp = (ty and ((1 shl up) - 1)) * part
                cv.drawBitmap(pb, Rect(sxp, syp, sxp + part, syp + part), dst, tileP); break
            }
        }
    }

    private fun drawRoute(cv: Canvas) {
        val pts = Trail.snapshot()
        if (pts.size < 2) return
        path.reset()
        pts.forEachIndexed { i, q -> val x = sx(q[1]); val y = sy(q[0]); if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
        p.style = Paint.Style.STROKE; p.strokeWidth = 6f; p.color = 0xCC05FFA1.toInt()
        cv.drawPath(path, p)
    }

    private fun drawTails(cv: Canvas) {
        for (t in Tail.suspects()) {
            path.reset()
            t.anchors.forEachIndexed { i, a -> val x = sx(a[1]); val y = sy(a[0]); if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
            p.style = Paint.Style.STROKE; p.strokeWidth = 4f; p.color = 0xFFFF71CE.toInt()
            cv.drawPath(path, p)
            p.style = Paint.Style.FILL
            for (a in t.anchors) cv.drawCircle(sx(a[1]), sy(a[0]), 9f, p)
        }
    }

    private fun drawDets(cv: Canvas) {
        p.style = Paint.Style.FILL
        val cut = System.currentTimeMillis() - 24 * 3600_000L
        for (d in Engine.sorted()) {
            if (d.lastSeen < cut) break
            if (d.lat.isNaN()) continue
            val x = sx(d.lon); val y = sy(d.lat)
            if (x < -20 || y < -20 || x > width + 20 || y > height + 20) continue
            p.color = Color.BLACK; cv.drawCircle(x, y, 11f, p)
            p.color = d.type.color; cv.drawCircle(x, y, 8f, p)
        }
    }

    private fun drawCams(cv: Canvas) {
        for (c in Cams.cams) {
            val x = sx(c.lon); val y = sy(c.lat)
            if (x < -30 || y < -30 || x > width + 30 || y > height + 30) continue
            c.dir?.let { d ->
                val a = Math.toRadians(d.toDouble())
                p.style = Paint.Style.STROKE; p.strokeWidth = 4f; p.color = 0xFFFF2A6D.toInt()
                cv.drawLine(x, y, x + 34 * Math.sin(a).toFloat(), y - 34 * Math.cos(a).toFloat(), p)
            }
            p.style = Paint.Style.FILL; p.color = Color.BLACK; cv.drawRect(x - 12, y - 12, x + 12, y + 12, p)
            p.color = 0xFFFF2A6D.toInt(); cv.drawRect(x - 9, y - 9, x + 9, y + 9, p)
            p.color = Color.WHITE; cv.drawCircle(x, y, 4f, p)
        }
    }

    private fun drawMe(cv: Canvas) {
        val l = Engine.location ?: return
        val x = sx(l.longitude); val y = sy(l.latitude)
        val mpp = 156543.03 * Math.cos(Math.toRadians(l.latitude)) / Math.pow(2.0, zoom)
        p.style = Paint.Style.FILL; p.color = 0x3305FFA1
        cv.drawCircle(x, y, (l.accuracy / mpp).toFloat().coerceAtMost(2000f), p)
        p.color = Color.BLACK; cv.drawCircle(x, y, 15f, p)
        p.color = 0xFF05FFA1.toInt(); cv.drawCircle(x, y, 11f, p)
        if (l.hasBearing() && l.hasSpeed() && l.speed > 1f) {
            val a = Math.toRadians(l.bearing.toDouble())
            p.style = Paint.Style.STROKE; p.strokeWidth = 6f
            cv.drawLine(x, y, x + 42 * Math.sin(a).toFloat(), y - 42 * Math.cos(a).toFloat(), p)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaler.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { lastX = e.x; lastY = e.y; dragging = true; moved = 0f }
            MotionEvent.ACTION_POINTER_DOWN -> moved += 100f
            MotionEvent.ACTION_MOVE -> if (dragging && e.pointerCount == 1 && !scaler.isInProgress) {
                val dx = e.x - lastX; val dy = e.y - lastY
                moved += Math.abs(dx) + Math.abs(dy)
                if (moved > 12) {
                    follow = false
                    lon = lonOf(wx(lon, zoom) - dx, zoom); lat = latOf(wy(lat, zoom) - dy, zoom)
                    invalidate()
                }
                lastX = e.x; lastY = e.y
            }
            MotionEvent.ACTION_UP -> { dragging = false; if (moved < 12) tap(e.x, e.y) }
        }
        return true
    }

    // What's under a tap: the nearest thing within reach.
    private fun tap(x: Float, y: Float) {
        var best = 40f * 40f; var what: String? = null
        fun consider(px: Float, py: Float, s: () -> String) {
            val d = (px - x) * (px - x) + (py - y) * (py - y); if (d < best) { best = d; what = s() }
        }
        val f = java.text.SimpleDateFormat("MMM d HH:mm", java.util.Locale.US)
        if (showCams) for (c in Cams.cams) consider(sx(c.lon), sy(c.lat)) {
            "MAPPED CAMERA: ${c.label()}" + (if (c.operator.isNotEmpty()) " · ${c.operator}" else "") + (c.dir?.let { " · faces ${it}°" } ?: "")
        }
        if (showDets) { val cut = System.currentTimeMillis() - 24 * 3600_000L
            for (d in Engine.sorted()) { if (d.lastSeen < cut) break; if (d.lat.isNaN()) continue
                consider(sx(d.lon), sy(d.lat)) { "${d.type.label} · ${d.vendor}${if (d.name.isNotEmpty()) " · " + d.name else ""} · last ${f.format(java.util.Date(d.lastSeen))}" } } }
        if (showTails) for (t in Tail.suspects()) for (a in t.anchors) consider(sx(a[1]), sy(a[0])) {
            "TAIL ${Tail.LEVEL_NAMES[t.level]}: ${t.label.ifEmpty { t.id }} · here ${f.format(java.util.Date(a[3].toLong()))} · ${t.evidence()}"
        }
        onTap?.invoke(what ?: "")
    }
}
