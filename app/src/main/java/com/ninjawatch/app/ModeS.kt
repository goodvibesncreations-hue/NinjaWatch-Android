package com.ninjawatch.app

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.round
import kotlin.math.sqrt

// Mode S / ADS-B, ported from the NinjaWatch firmware's sky.cpp (itself checked
// against the reference frames in "The 1090 MHz Riddle"): the CRC, the
// identification, airborne position (CPR, global and local) and velocity.
// Decoded aircraft go into Sky's table, beside the ones from the online feed.
object ModeS {
    var good = 0L; var bad = 0L

    fun crc24(m: IntArray, len: Int): Int {
        var r = 0
        for (i in 0 until len * 8) {
            val bit = (m[i ushr 3] ushr (7 - (i and 7))) and 1
            val top = (r ushr 23) and 1
            r = ((r shl 1) or bit) and 0xFFFFFF
            if (top != 0) r = r xor 0xFFF409
        }
        return r
    }

    private fun bits(m: IntArray, off: Int, first: Int, n: Int): Int {
        var v = 0
        for (i in 0 until n) {
            val b = first + i
            v = (v shl 1) or ((m[off + (b ushr 3)] ushr (7 - (b and 7))) and 1)
        }
        return v
    }

    private fun pmod(a: Double, b: Double): Double { val r = a % b; return if (r < 0) r + b else r }

    fun nl(latIn: Double): Int {
        val lat = abs(latIn)
        if (lat < 1e-9) return 59
        if (abs(lat - 87.0) < 1e-9) return 2
        if (lat > 87.0) return 1
        val a = 1.0 - cos(Math.PI / 30.0)
        val b = cos(Math.PI / 180.0 * lat)
        return floor(2.0 * Math.PI / acos(1.0 - a / (b * b))).toInt()
    }

    fun cprGlobal(latE: Int, lonE: Int, latO: Int, lonO: Int, oddNewest: Boolean): DoubleArray? {
        val s = 131072.0
        val le = latE / s; val lo = latO / s; val ge = lonE / s; val go = lonO / s
        val j = floor(59.0 * le - 60.0 * lo + 0.5)
        var rE = 6.0 * (pmod(j, 60.0) + le)
        var rO = (360.0 / 59.0) * (pmod(j, 59.0) + lo)
        if (rE >= 270.0) rE -= 360.0
        if (rO >= 270.0) rO -= 360.0
        if (nl(rE) != nl(rO)) return null
        val r = if (oddNewest) rO else rE
        val n = nl(r)
        val ni = if (oddNewest) maxOf(n - 1, 1) else maxOf(n, 1)
        val m = floor(ge * (n - 1) - go * n + 0.5)
        var ln = (360.0 / ni) * (pmod(m, ni.toDouble()) + if (oddNewest) go else ge)
        if (ln >= 180.0) ln -= 360.0
        return if (r in -90.0..90.0) doubleArrayOf(r, ln) else null
    }

    fun cprLocal(latC: Int, lonC: Int, odd: Boolean, refLat: Double, refLon: Double): DoubleArray {
        val s = 131072.0
        val lc = latC / s; val gc = lonC / s
        val dLat = 360.0 / if (odd) 59.0 else 60.0
        val j = floor(refLat / dLat) + floor(pmod(refLat, dLat) / dLat - lc + 0.5)
        val la = dLat * (j + lc)
        val n = nl(la) - if (odd) 1 else 0
        val dLon = 360.0 / maxOf(n, 1)
        val m = floor(refLon / dLon) + floor(pmod(refLon, dLon) / dLon - gc + 0.5)
        var ln = dLon * (m + gc)
        if (ln >= 180.0) ln -= 360.0
        return doubleArrayOf(la, ln)
    }

    private const val CS = "#ABCDEFGHIJKLMNOPQRSTUVWXYZ##### ###############0123456789######"

    // One 14-byte frame. True when it was an intact DF17/18 squitter.
    fun frame(m: IntArray): Boolean {
        val df = m[0] ushr 3
        if (df != 17 && df != 18) return false
        if (crc24(m, 14) != 0) { bad++; return false }
        good++
        val hex = String.format("%02x%02x%02x", m[1], m[2], m[3])
        val now = System.currentTimeMillis()
        val tc = m[4] ushr 3
        synchronized(Sky) {
            val a = Sky.aircraft.getOrPut(hex) { Sky.Aircraft(hex) }
            a.seen = now; a.local = true
            when (tc) {
                in 1..4 -> {
                    val sb = StringBuilder()
                    for (i in 0 until 8) { val c = CS[bits(m, 4, 8 + i * 6, 6)]; sb.append(if (c == '#') ' ' else c) }
                    a.call = sb.toString().trim()
                    val ca = m[4] and 7
                    if (ca != 0) a.cat = "${'A' + (4 - tc)}$ca"
                }
                in 9..18 -> {
                    val alt = bits(m, 4, 8, 12)
                    if (alt and 0x10 != 0) { a.altFt = (((alt and 0xFE0) ushr 1) or (alt and 0x0F)) * 25 - 1000; a.ground = false }
                    val odd = bits(m, 4, 21, 1) == 1
                    val k = if (odd) 1 else 0
                    a.cprLat[k] = bits(m, 4, 22, 17); a.cprLon[k] = bits(m, 4, 39, 17); a.cprMs[k] = now
                    var pos: DoubleArray? = null
                    if (a.cprMs[0] > 0 && a.cprMs[1] > 0 && abs(a.cprMs[0] - a.cprMs[1]) < 10_000)
                        pos = cprGlobal(a.cprLat[0], a.cprLon[0], a.cprLat[1], a.cprLon[1], odd)
                    if (pos == null && a.hasPos) pos = cprLocal(a.cprLat[k], a.cprLon[k], odd, a.lat, a.lon)
                    else if (pos == null && Sky.hasHome()) pos = cprLocal(a.cprLat[k], a.cprLon[k], odd, Sky.homeLat, Sky.homeLon)
                    if (pos != null && a.hasPos && Sky.distanceNm(a.lat, a.lon, pos[0], pos[1]) > 20) pos = null
                    if (pos != null) Sky.place(a, pos[0], pos[1])
                }
                19 -> {
                    val st = bits(m, 4, 5, 3)
                    if (st == 1 || st == 2) {
                        val sEw = bits(m, 4, 13, 1); val vEw = bits(m, 4, 14, 10)
                        val sNs = bits(m, 4, 24, 1); val vNs = bits(m, 4, 25, 10)
                        if (vEw != 0 && vNs != 0) {
                            val mul = if (st == 2) 4 else 1
                            val ew = (if (sEw == 1) -1.0 else 1.0) * (vEw - 1) * mul
                            val ns = (if (sNs == 1) -1.0 else 1.0) * (vNs - 1) * mul
                            a.gs = round(sqrt(ew * ew + ns * ns)).toInt()
                            a.track = (round(pmod(Math.toDegrees(atan2(ew, ns)), 360.0)).toInt()) % 360
                        }
                        val sVr = bits(m, 4, 36, 1); val vr = bits(m, 4, 37, 9)
                        if (vr != 0) a.vr = (if (sVr == 1) -1 else 1) * (vr - 1) * 64
                    }
                }
            }
            Sky.reclassify(a)
        }
        return true
    }

    // ---- the 2 MS/s demodulator (dump1090's classic preamble test) ------------------
    private val MAG = IntArray(65536).also { t ->
        for (i in 0 until 256) for (q in 0 until 256) {
            val x = i - 127.5; val y = q - 127.5
            t[(i shl 8) or q] = round(sqrt(x * x + y * y) * 360.0).toInt()
        }
    }
    private var mag = IntArray(0)
    private val tail = IntArray(512)
    private var tailN = 0
    private val msg = IntArray(14)

    // Unsigned 8-bit I/Q pairs from rtl_tcp at 2 MS/s.
    fun samples(buf: ByteArray, n: Int) {
        val count = n / 2 + tailN
        if (mag.size < count) mag = IntArray(count + 1024)
        System.arraycopy(tail, 0, mag, 0, tailN)
        var k = tailN
        var i = 0
        while (i + 1 < n) { mag[k++] = MAG[((buf[i].toInt() and 255) shl 8) or (buf[i + 1].toInt() and 255)]; i += 2 }
        val total = k
        val need = 16 + 112 * 2
        var j = 0
        while (j < total - need) {
            val m = mag
            if (!(m[j] > m[j + 1] && m[j + 1] < m[j + 2] && m[j + 2] > m[j + 3] && m[j + 3] < m[j] &&
                  m[j + 4] < m[j] && m[j + 5] < m[j] && m[j + 6] < m[j] && m[j + 7] > m[j + 8] &&
                  m[j + 8] < m[j + 9] && m[j + 9] > m[j + 6])) { j++; continue }
            val high = (m[j] + m[j + 2] + m[j + 7] + m[j + 9]) / 6
            if (m[j + 4] >= high || m[j + 5] >= high || m[j + 11] >= high || m[j + 12] >= high ||
                m[j + 13] >= high || m[j + 14] >= high) { j++; continue }
            var weak = 0
            for (b in 0 until 112) {
                val lo = m[j + 16 + b * 2]; val hi = m[j + 17 + b * 2]
                if (abs(lo - hi) < 64) weak++
                val bit = if (lo > hi) 1 else 0
                val byte = b ushr 3
                if (b and 7 == 0) msg[byte] = 0
                msg[byte] = msg[byte] or (bit shl (7 - (b and 7)))
            }
            if (weak < 12 && frame(msg)) j += need else j++
        }
        // Keep the last samples: a frame may straddle two reads.
        tailN = minOf(total, need)
        System.arraycopy(mag, total - tailN, tail, 0, tailN)
    }

    fun reset() { tailN = 0 }
}
