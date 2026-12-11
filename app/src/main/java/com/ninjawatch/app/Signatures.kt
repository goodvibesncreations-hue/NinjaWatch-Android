package com.ninjawatch.app

// The matching rules, ported from the firmware's signatures.cpp and
// detection.cpp so the tablet calls things what the board calls them. The
// tables themselves are generated (SignatureTables.kt).

data class Oui(val prefix: Int, val name: String, val type: DType, val conf: Conf)
data class Uuid(val uuid: Int, val name: String, val type: DType)
data class NameRow(val name: String, val type: DType)
data class Ssid(val prefix: String, val name: String, val type: DType)
data class Mfg(val id: Int, val name: String, val type: DType)

enum class Owner { NONE, WITH, AWAY }

data class Match(
    val type: DType,
    val vendor: String,
    val conf: Conf,
    val name: String = "",
    val owner: Owner = Owner.NONE,
    val drone: RemoteId.Info? = null,
)

object Sig {
    private val ouiMap: Map<Int, Oui> = HashMap<Int, Oui>().also { m ->
        for (o in SignatureTables.OUI) m.putIfAbsent(o.prefix, o)      // first row wins, as in the firmware
    }
    private val uuidMap: Map<Int, Uuid> = SignatureTables.UUID.associateBy { it.uuid }
    private val mfgMap: Map<Int, Mfg> = SignatureTables.MFG.associateBy { it.id }

    // "AA:BB:CC:DD:EE:FF" -> 0xAABBCC, or -1.
    fun ouiOf(mac: String): Int {
        if (mac.length < 8) return -1
        return try {
            (mac.substring(0, 2).toInt(16) shl 16) or (mac.substring(3, 5).toInt(16) shl 8) or mac.substring(6, 8).toInt(16)
        } catch (e: NumberFormatException) { -1 }
    }

    fun oui(mac: String): Oui? = ouiMap[ouiOf(mac)]

    // ---- AD structures -----------------------------------------------------
    // Walks a raw advertisement: length, type, data. Stops at a zero length,
    // which is also where Android's zero padding begins.
    inline fun forEachAd(p: ByteArray, f: (type: Int, off: Int, len: Int) -> Boolean): Boolean {
        var i = 0
        while (i + 1 < p.size) {
            val l = p[i].toInt() and 0xFF
            if (l == 0 || i + 1 + l > p.size) break
            if (f(p[i + 1].toInt() and 0xFF, i + 2, l - 1)) return true
            i += 1 + l
        }
        return false
    }

    private fun u8(p: ByteArray, i: Int) = p[i].toInt() and 0xFF

    fun manufacturerData(p: ByteArray): ByteArray? {
        var out: ByteArray? = null
        forEachAd(p) { t, o, n -> if (t == 0xFF && n >= 2) { out = p.copyOfRange(o, o + n); true } else false }
        return out
    }

    fun name(p: ByteArray): String {
        var out = ""
        forEachAd(p) { t, o, n ->
            if ((t == 0x09 || t == 0x08) && n > 0) {
                out = String(p, o, n, Charsets.UTF_8).trimEnd('\u0000').filter { it >= ' ' }
                t == 0x09
            } else false
        }
        return out
    }

    fun uuids16(p: ByteArray): List<Int> {
        val out = ArrayList<Int>()
        forEachAd(p) { t, o, n ->
            if (t == 0x02 || t == 0x03) {
                var k = 0
                while (k + 1 < n) { out.add(u8(p, o + k) or (u8(p, o + k + 1) shl 8)); k += 2 }
            }
            false
        }
        return out
    }

    // 128-bit UUIDs as lowercase "xxxxxxxx-xxxx-..." strings.
    fun uuids128(p: ByteArray): List<String> {
        val out = ArrayList<String>()
        forEachAd(p) { t, o, n ->
            if (t == 0x06 || t == 0x07) {
                var k = 0
                while (k + 15 < n) {
                    val sb = StringBuilder()
                    for (j in 15 downTo 0) {
                        sb.append(String.format("%02x", u8(p, o + k + j)))
                        if (j == 12 || j == 10 || j == 8 || j == 6) sb.append('-')
                    }
                    out.add(sb.toString()); k += 16
                }
            }
            false
        }
        return out
    }

    // ---- the firmware's raw-advert checks ------------------------------------
    private fun isAirTagPairing(p: ByteArray, i: Int): Boolean =
        p.size - i >= 7 && u8(p, i) == 0x4C && u8(p, i + 1) == 0x00 && u8(p, i + 2) == 0x07 &&
            u8(p, i + 3) == 0x19 && u8(p, i + 5) == 0x00 && u8(p, i + 6) == 0x55

    fun isAirTagPayload(p: ByteArray): Boolean {
        if (p.size < 4) return false
        for (i in 0 until p.size - 3) {
            if (u8(p, i) == 0x1E && u8(p, i + 1) == 0xFF && u8(p, i + 2) == 0x4C && u8(p, i + 3) == 0x00) {
                if (i + 4 < p.size && u8(p, i + 4) == 0x07) return isAirTagPairing(p, i + 2)
                return true
            }
            if (u8(p, i) == 0x4C && u8(p, i + 1) == 0x00 && u8(p, i + 2) == 0x12 &&
                (u8(p, i + 3) == 0x19 || u8(p, i + 3) == 0x02)) return true
            if (isAirTagPairing(p, i)) return true
        }
        return false
    }

    // 0x02 near its owner, 0x19 away from its owner, 0x07 not set up, 0 none.
    fun airTagFrame(p: ByteArray): Int {
        if (p.size < 4) return 0
        for (i in 0 until p.size - 3) {
            if (u8(p, i) == 0x4C && u8(p, i + 1) == 0x00 && u8(p, i + 2) == 0x12 &&
                (u8(p, i + 3) == 0x19 || u8(p, i + 3) == 0x02)) return u8(p, i + 3)
            if (isAirTagPairing(p, i)) return 0x07
        }
        return 0
    }

    fun isIBeacon(mfg: ByteArray): Boolean =
        mfg.size >= 25 && u8(mfg, 0) == 0x4C && u8(mfg, 1) == 0x00 && u8(mfg, 2) == 0x02 && u8(mfg, 3) == 0x15

    fun isHomePodSiri(mfg: ByteArray): Boolean {
        if (mfg.size < 4 || u8(mfg, 0) != 0x4C || u8(mfg, 1) != 0x00) return false
        var i = 2
        while (i + 1 < mfg.size) {
            val type = u8(mfg, i); val l = u8(mfg, i + 1)
            if (i + 2 + l > mfg.size) return false
            if (type == 0x08 && l == 7) {
                val v = i + 2
                return (u8(mfg, v + 4) == 0 && u8(mfg, v + 5) == 7) || (u8(mfg, v + 4) == 7 && u8(mfg, v + 5) == 0)
            }
            i += 2 + l
        }
        return false
    }

    fun isAxonBwcPayload(p: ByteArray): Boolean {
        val f = "BWCDEVICE".toByteArray()
        val n = f.size
        if (p.size < n) return false
        for (i in 0..p.size - n) {
            var fw = true; var bw = true
            for (k in 0 until n) {
                if (p[i + k] != f[k]) fw = false
                if (p[i + k] != f[n - 1 - k]) bw = false
                if (!fw && !bw) break
            }
            if (fw || bw) return true
        }
        return false
    }

    fun fmdnFrameType(p: ByteArray): Int {
        var ft = 0
        forEachAd(p) { t, o, n ->
            if (t == 0x16 && n >= 3 && u8(p, o) == 0xAA && u8(p, o + 1) == 0xFE &&
                (u8(p, o + 2) == 0x40 || u8(p, o + 2) == 0x41)) { ft = u8(p, o + 2); true } else false
        }
        return ft
    }

    fun serviceDataUuid(p: ByteArray): Int {
        var found = 0
        forEachAd(p) { t, o, n ->
            if (t != 0x16 || n < 2) false
            else {
                val u = u8(p, o) or (u8(p, o + 1) shl 8)
                if (u != 0xFEAA && u != 0xFFFA && uuidMap.containsKey(u)) { found = u; true } else false
            }
        }
        return found
    }

    private fun isBareSerialName(n: String) = n.length == 10 && n.all { it in '0'..'9' }
    private fun isFlockFsName(n: String): Boolean {
        if (!n.startsWith("FS-")) return false
        val s = n.substring(3)
        return s.length in 4..12 && s.all { it in '0'..'9' || it in 'A'..'F' || it in 'a'..'f' }
    }

    fun btName(name: String): DType {
        for (r in SignatureTables.BT_NAMES) if (name.equals(r.name, ignoreCase = true)) return r.type
        val l = name.lowercase()
        return when {
            "flock" in l || "penguin" in l || "pigvision" in l -> DType.FLOCK
            isBareSerialName(name) || isFlockFsName(name) -> DType.FLOCK
            "axon" in l || "bodyworn" in l -> DType.AXON
            "flipper" in l -> DType.HACKER
            else -> DType.UNKNOWN
        }
    }

    // ---- Bluetooth LE: the firmware's order, first match wins ------------------
    fun matchBle(raw: ByteArray): Match? {
        val name = name(raw)
        var type = DType.UNKNOWN
        var label: String? = null
        var shown = name
        val mfg = manufacturerData(raw)
        if (mfg != null && mfg.size >= 2) {
            val id = u8(mfg, 0) or (u8(mfg, 1) shl 8)
            mfgMap[id]?.let { type = it.type; label = it.name }
            if (type == DType.AIRTAG && !isAirTagPayload(raw)) {
                type = DType.UNKNOWN; label = null
                if (isIBeacon(mfg)) {
                    type = DType.IBEACON
                    val major = (u8(mfg, 20) shl 8) or u8(mfg, 21)
                    val minor = (u8(mfg, 22) shl 8) or u8(mfg, 23)
                    shown = String.format("%02X%02X%02X %d.%d", u8(mfg, 4), u8(mfg, 5), u8(mfg, 6), major, minor)
                } else if (isHomePodSiri(mfg)) {
                    type = DType.LISTENER; label = "HomePod"
                }
            }
        }
        if (type == DType.UNKNOWN && isAirTagPayload(raw)) type = DType.AIRTAG
        var drone: RemoteId.Info? = null
        if (type == DType.UNKNOWN && RemoteId.present(raw)) {
            type = DType.DRONE; label = "DroneID"
            drone = RemoteId.Info().also { RemoteId.merge(raw, it) }
        }
        if (type == DType.UNKNOWN && isAxonBwcPayload(raw)) { type = DType.AXON; label = "Axon-BWC" }
        if (type == DType.UNKNOWN && fmdnFrameType(raw) != 0) { type = DType.GOOGLE_TAG; label = "FindHub" }
        if (type == DType.UNKNOWN) {
            val u = serviceDataUuid(raw)
            if (u != 0) uuidMap[u]?.let { type = it.type; label = it.name }
        }
        if (type == DType.UNKNOWN) {
            for (u in uuids16(raw)) {
                if (u == 0xFEAA) continue
                val r = uuidMap[u] ?: continue
                type = r.type; label = r.name; break
            }
        }
        if (type == DType.UNKNOWN) {
            for (u in uuids128(raw)) {
                if (u == "e8ccbb38-9532-46a8-9fe5-1814df172e6f") { type = DType.FLOCK; break }
                if (u == "7905fff0-b5ce-4e99-a40f-4b1e122d00d0") { type = DType.META; label = "HeyCyan"; break }
            }
        }
        var byName = false
        if (type == DType.UNKNOWN && name.isNotEmpty()) {
            type = btName(name); byName = type != DType.UNKNOWN; label = null
        }
        if (type == DType.UNKNOWN) return null

        var conf = confidenceFor(type)
        if (type == DType.HACKER) conf = if (byName) Conf.MED else Conf.HIGH
        if (type == DType.LISTENER && label == "HomePod") conf = Conf.HIGH
        if (type == DType.FLOCK && byName && isBareSerialName(name)) conf = Conf.LOW
        var owner = Owner.NONE
        val vendor = when (type) {
            DType.AIRTAG -> {
                owner = when (airTagFrame(raw)) { 0x02 -> Owner.WITH; 0x19 -> Owner.AWAY; else -> Owner.NONE }
                "Apple"
            }
            DType.GOOGLE_TAG -> {
                val ft = fmdnFrameType(raw)
                if (ft != 0) owner = if (ft == 0x41) Owner.AWAY else Owner.WITH
                label ?: "Google"
            }
            DType.FLOCK -> "Flock-BLE"
            DType.SAMSUNG_TAG -> "Samsung"
            DType.RAVEN -> "Raven"
            else -> label ?: (if (byName) name else type.label)
        }
        if (type == DType.DRONE && drone != null && drone.serial.isNotEmpty()) shown = drone.serial
        return Match(type, vendor, conf, shown, owner, drone)
    }

    // ---- Bluetooth classic: a device name is all there is ---------------------
    fun matchClassic(name: String?, mac: String): Match? {
        if (name.isNullOrEmpty()) {
            val o = oui(mac) ?: return null
            if (o.type != DType.SKIMMER) return null
            return Match(o.type, o.name, o.conf)
        }
        val t = btName(name)
        if (t == DType.UNKNOWN) return null
        return Match(t, name, confidenceFor(t), name)
    }

    // ---- WiFi: an access point's address and its network name ----------------
    private val P2P_CAM = Regex("^[A-Z]{3,4}-[0-9]{6}-[A-Z]{5}$")
    private val V380 = Regex("^MV[0-9]{6,}$")
    private fun isP2pCam(s: String) = P2P_CAM.matches(s)
    private fun isV380(s: String) = V380.matches(s)

    fun matchSsid(ssid: String): Pair<DType, String>? {
        if (ssid.isEmpty()) return null
        if (ssid.equals("Flock", ignoreCase = true)) return DType.FLOCK to "Flock"
        for (r in SignatureTables.SSID) if (ssid.regionMatches(0, r.prefix, 0, r.prefix.length, ignoreCase = true)) return r.type to r.name
        if (isP2pCam(ssid)) return DType.CAMERA to "P2P-Cam"
        if (isV380(ssid)) return DType.CAMERA to "V380"
        if (ssid.contains("_VANTRUE_", ignoreCase = true)) return DType.CAMERA to "Vantrue"
        return null
    }

    fun matchWifi(bssid: String, ssid: String): Match? {
        oui(bssid)?.let { return Match(it.type, it.name, it.conf, ssid) }
        matchSsid(ssid)?.let { (t, v) -> return Match(t, v, confidenceFor(t), ssid) }
        return null
    }
}
