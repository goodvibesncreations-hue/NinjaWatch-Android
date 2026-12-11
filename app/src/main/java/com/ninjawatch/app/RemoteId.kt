package com.ninjawatch.app

// ASTM F3411 / ASD-STAN Remote ID, ported from the firmware's remote_id.cpp:
// the Bluetooth advert (service data 0xFFFA, app code 0x0D) and the WiFi
// beacon's vendor element (OUI FA:0B:BC, type 0x0D, a message pack).
object RemoteId {
    class Info {
        var serial = ""
        var uaType = 0
        var lat = 0.0; var lon = 0.0; var altM = 0f; var haveLoc = false
        var opLat = 0.0; var opLon = 0.0; var haveOperator = false
    }

    fun uaTypeName(t: Int) = when (t) {
        1 -> "PLANE"; 2 -> "QUADCOPTER"; 3 -> "HELICOPTER"; 4 -> "GYROPLANE"; 5 -> "VTOL"
        6 -> "ORNITHOPTER"; 7 -> "GLIDER"; 8 -> "KITE"; 9 -> "BALLOON"; 10 -> "BALLOON"
        11 -> "AIRSHIP"; 12 -> "PARACHUTE"; 13 -> "ROCKET"; 14 -> "TETHERED"; 15 -> "GROUND"
        else -> "UNKNOWN"
    }

    private fun u8(p: ByteArray, i: Int) = p[i].toInt() and 0xFF
    private fun rd32(p: ByteArray, i: Int) = u8(p, i) or (u8(p, i + 1) shl 8) or (u8(p, i + 2) shl 16) or (u8(p, i + 3) shl 24)
    private fun rd16(p: ByteArray, i: Int) = u8(p, i) or (u8(p, i + 1) shl 8)

    private fun message(m: ByteArray, o: Int, out: Info): Boolean {
        if (o + 25 > m.size) return false
        when ((u8(m, o) shr 4) and 0x0F) {
            0 -> {
                out.uaType = u8(m, o + 1) and 0x0F
                out.serial = String(m, o + 2, 20, Charsets.US_ASCII).trimEnd(' ', '\u0000').filter { it in ' '..'~' }
            }
            1 -> {
                val la = rd32(m, o + 5); val lo = rd32(m, o + 9)
                if (la != 0 || lo != 0) {
                    out.lat = la / 1e7; out.lon = lo / 1e7
                    out.altM = rd16(m, o + 15) * 0.5f - 1000f
                    out.haveLoc = true
                }
            }
            4 -> {
                val la = rd32(m, o + 2); val lo = rd32(m, o + 6)
                if (la != 0 || lo != 0) { out.opLat = la / 1e7; out.opLon = lo / 1e7; out.haveOperator = true }
            }
            else -> return false
        }
        return true
    }

    private fun serviceData(p: ByteArray): Int {
        var at = -1
        Sig.forEachAd(p) { t, o, n ->
            if (t == 0x16 && n >= 3 && rd16(p, o) == 0xFFFA && u8(p, o + 2) == 0x0D) { at = o; true } else false
        }
        return at
    }

    fun present(raw: ByteArray) = serviceData(raw) >= 0

    // One message per advert: uuid(2) app code(1) counter(1) message(25).
    fun merge(raw: ByteArray, out: Info): Boolean {
        val o = serviceData(raw)
        if (o < 0) return false
        return message(raw, o + 4, out)
    }

    // A WiFi beacon's information elements, as (id, body) pairs.
    fun mergeBeaconElement(id: Int, body: ByteArray, out: Info): Boolean {
        if (id != 221 || body.size < 8) return false
        if (u8(body, 0) != 0xFA || u8(body, 1) != 0x0B || u8(body, 2) != 0xBC || u8(body, 3) != 0x0D) return false
        val pack = 5
        if (((u8(body, pack) shr 4) and 0x0F) != 0xF || u8(body, pack + 1) != 25) return false
        var n = minOf(u8(body, pack + 2), 9)
        n = minOf(n, (body.size - pack - 3) / 25)
        for (k in 0 until n) message(body, pack + 3 + k * 25, out)
        return true
    }
}
