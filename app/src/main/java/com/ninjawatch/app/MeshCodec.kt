package com.ninjawatch.app

import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

// NinjaMesh, the wire format the CYD boards talk over Bluetooth, ported from
// the firmware (include/squachmesh.h, include/meshmsg.h, src/meshmsg.cpp).
// Plain JVM code with no Android in it, so it is tested on a desktop against
// the firmware's own golden frames (tools/MeshCodecTest.kt).
//
// Two kinds of advert, both as manufacturer data under company 0xFFFF:
//   'S''Q''M''1'  presence: who this device is and how its ninja looks
//   'S''T'        a sealed message frame: AES-128-CCM, 8-byte tag, keyed by
//                 PBKDF2-HMAC-SHA256 over the squad's five-word phrase
// A phone (this app) marks its presence advert with FLAG_PHONE and four bytes
// of identity of its own, and seals its frames under phoneMac(id) rather than
// its Bluetooth address, which Android hides and changes.
object MeshCodec {
    const val COMPANY = 0xFFFF
    val PRESENCE_MAGIC = byteArrayOf(0x53, 0x51, 0x4D, 0x31)
    const val PRESENCE_VERSION = 1
    const val FLAG_PHONE = 0x01
    const val NAME_LEN = 12
    const val NICK_N = 10
    const val OUTFIT_N = 27
    const val SHADE_N = 4

    val SALT = "SquachWatch/msg/v1".toByteArray(Charsets.US_ASCII)   // protocol constant: keep
    const val ITERS = 20000
    const val KEY_LEN = 16
    const val NONCE_LEN = 13
    const val TAG_LEN = 8
    const val HDR_LEN = 6
    const val VERSION = 2
    const val KIND_CANNED = 1
    const val KIND_TEXT = 2
    const val KIND_EMOTE = 3
    const val KIND_HELLO = 9
    const val KIND_READ = 10
    const val KIND_HEADSUP = 11
    const val KIND_FIX = 12
    const val COUNTER_MAX = 0xFFFFFF

    const val TEXT_MAX = 48
    const val TEXT_PART_CHARS = 16
    const val TEXT_PART_BYTES = 12
    const val TEXT_END = 63
    const val CHARSET = " ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789.,?!'-"

    // ---- presence ------------------------------------------------------------------
    class Peer(
        val nick: Int, val outfit: Int, val shade: Int,
        val name: String,             // typed name, or "" for the nickname
        val aura: Boolean = false,
        val phone: Boolean = false,
        val id: ByteArray = ByteArray(4),
    )

    fun encodePresence(p: Peer): ByteArray {
        val custom = p.name.isNotEmpty()
        var word = 0
        word = word or ((p.nick and 0xF) shl 12)
        word = word or ((p.outfit and 0xF) shl 8)
        if (p.outfit and 0x10 != 0) word = word or (1 shl 4)
        word = word or ((p.shade and 0x3) shl 6)
        if (custom) word = word or (1 shl 5)
        if (p.aura) word = word or (1 shl 3)
        val out = ArrayList<Byte>()
        PRESENCE_MAGIC.forEach { out.add(it) }
        out.add(PRESENCE_VERSION.toByte())
        out.add((word and 0xFF).toByte()); out.add((word shr 8).toByte())
        out.add(if (p.phone) FLAG_PHONE.toByte() else 0)
        if (custom) {
            val nb = p.name.toByteArray(Charsets.US_ASCII)
            for (i in 0 until NAME_LEN) out.add(if (i < nb.size) nb[i] else 0)
        }
        if (p.phone) p.id.take(4).forEach { out.add(it) }
        return out.toByteArray()
    }

    fun decodePresence(b: ByteArray): Peer? {
        if (b.size !in setOf(8, 20, 12, 24)) return null
        for (i in 0..3) if (b[i] != PRESENCE_MAGIC[i]) return null
        if (b[4].toInt() != PRESENCE_VERSION) return null
        val flags = b[7].toInt() and 0xFF
        if (flags != 0 && flags != FLAG_PHONE) return null
        val phone = flags == FLAG_PHONE
        val word = (b[5].toInt() and 0xFF) or ((b[6].toInt() and 0xFF) shl 8)
        val custom = word and (1 shl 5) != 0
        if (b.size != (if (custom) 20 else 8) + (if (phone) 4 else 0)) return null
        var name = ""
        if (custom) {
            val sb = StringBuilder()
            var i = 0
            while (i < NAME_LEN && b[8 + i].toInt() != 0) {
                val c = b[8 + i].toInt() and 0xFF
                if (c < 0x20 || c > 0x7E) return null
                sb.append(c.toChar()); i++
            }
            if (sb.isEmpty()) return null
            for (j in i until NAME_LEN) if (b[8 + j].toInt() != 0) return null
            name = sb.toString()
        }
        var outfit = (word shr 8) and 0xF
        if (word and (1 shl 4) != 0) outfit = outfit or 0x10
        return Peer((word shr 12 and 0xF) % NICK_N, outfit % OUTFIT_N, (word shr 6 and 3) % SHADE_N, name,
            word and (1 shl 3) != 0, phone, if (phone) b.copyOfRange(b.size - 4, b.size) else ByteArray(4))
    }

    fun phoneMac(id: ByteArray): ByteArray = byteArrayOf(0x02, 'P'.code.toByte(), id[0], id[1], id[2], id[3])

    // "AA:BB:CC:DD:EE:FF" as the board holds it: least significant byte first.
    fun macOf(address: String): ByteArray? {
        val p = address.split(":")
        if (p.size != 6) return null
        return try { ByteArray(6) { p[5 - it].toInt(16).toByte() } } catch (e: Exception) { null }
    }

    // ---- the key --------------------------------------------------------------------
    fun normalizePhrase(s: String): String = s.uppercase().split(Regex("[^A-Z]+")).filter { it.isNotEmpty() }.joinToString(" ")

    // Null when it is not five words from the list.
    fun checkPhrase(s: String): String? {
        val w = normalizePhrase(s).split(" ")
        if (w.size != 5 || w.any { it !in MeshTables.WORDS }) return null
        return w.joinToString(" ")
    }

    fun deriveKey(phrase: String, iters: Int = ITERS): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(phrase.toByteArray(Charsets.US_ASCII), "HmacSHA256"))
        // PBKDF2, one block: 32 bytes is plenty for a 16-byte key.
        mac.update(SALT); mac.update(byteArrayOf(0, 0, 0, 1))
        var u = mac.doFinal()
        val t = u.copyOf()
        for (i in 1 until iters) {
            u = mac.doFinal(u)
            for (j in t.indices) t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
        }
        return t.copyOf(KEY_LEN)
    }

    // ---- AES-CCM (RFC 3610), M = 8, L = 2 ------------------------------------------------
    class Ccm(key: ByteArray) {
        private val aes = Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES")) }
        private fun e(b: ByteArray): ByteArray = aes.doFinal(b)

        private fun ctrBlock(nonce: ByteArray, i: Int): ByteArray {
            val a = ByteArray(16); a[0] = 0x01
            System.arraycopy(nonce, 0, a, 1, NONCE_LEN)
            a[14] = (i shr 8).toByte(); a[15] = i.toByte()
            return a
        }

        private fun mac(nonce: ByteArray, aad: ByteArray, pt: ByteArray): ByteArray {
            val b0 = ByteArray(16)
            b0[0] = ((if (aad.isNotEmpty()) 0x40 else 0) or (((TAG_LEN - 2) / 2) shl 3) or 1).toByte()
            System.arraycopy(nonce, 0, b0, 1, NONCE_LEN)
            b0[14] = (pt.size shr 8).toByte(); b0[15] = pt.size.toByte()
            var x = e(b0)
            fun absorb(data: ByteArray) {
                var o = 0
                while (o < data.size) {
                    val blk = ByteArray(16)
                    System.arraycopy(data, o, blk, 0, minOf(16, data.size - o))
                    for (k in 0 until 16) blk[k] = (blk[k].toInt() xor x[k].toInt()).toByte()
                    x = e(blk); o += 16
                }
            }
            if (aad.isNotEmpty()) absorb(byteArrayOf((aad.size shr 8).toByte(), aad.size.toByte()) + aad)
            absorb(pt)
            return x.copyOf(TAG_LEN)
        }

        private fun ctr(nonce: ByteArray, data: ByteArray): ByteArray {
            val out = ByteArray(data.size)
            var i = 0
            while (i * 16 < data.size) {
                val s = e(ctrBlock(nonce, i + 1))
                for (k in 0 until minOf(16, data.size - i * 16)) out[i * 16 + k] = (data[i * 16 + k].toInt() xor s[k].toInt()).toByte()
                i++
            }
            return out
        }

        fun seal(nonce: ByteArray, aad: ByteArray, pt: ByteArray): ByteArray {
            val t = mac(nonce, aad, pt)
            val s0 = e(ctrBlock(nonce, 0))
            for (k in 0 until TAG_LEN) t[k] = (t[k].toInt() xor s0[k].toInt()).toByte()
            return ctr(nonce, pt) + t
        }

        // Null on any failure, a wrong tag included.
        fun open(nonce: ByteArray, aad: ByteArray, ct: ByteArray, tag: ByteArray): ByteArray? {
            val pt = ctr(nonce, ct)
            val t = mac(nonce, aad, pt)
            val s0 = e(ctrBlock(nonce, 0))
            var diff = 0
            for (k in 0 until TAG_LEN) diff = diff or ((t[k].toInt() xor s0[k].toInt()) xor tag[k].toInt())
            return if (diff == 0) pt else null
        }
    }

    // ---- frames -----------------------------------------------------------------------
    fun nonceFor(mac: ByteArray, counter: Int): ByteArray {
        val n = ByteArray(NONCE_LEN)
        System.arraycopy(mac, 0, n, 0, 6)
        n[6] = counter.toByte(); n[7] = (counter shr 8).toByte(); n[8] = (counter shr 16).toByte()
        return n
    }

    fun isFrame(b: ByteArray) = b.size >= 2 && b[0] == 'S'.code.toByte() && b[1] == 'T'.code.toByte()

    class Header(val kind: Int, val counter: Int)

    fun header(b: ByteArray): Header? {
        if (!isFrame(b) || b.size < HDR_LEN) return null
        if ((b[2].toInt() and 0xFF) shr 4 != VERSION) return null
        return Header(b[2].toInt() and 0x0F,
            (b[3].toInt() and 0xFF) or ((b[4].toInt() and 0xFF) shl 8) or ((b[5].toInt() and 0xFF) shl 16))
    }

    fun seal(c: Ccm, mac: ByteArray, counter: Int, kind: Int, pt: ByteArray): ByteArray? {
        if (counter < 0 || counter > COUNTER_MAX) return null
        val h = byteArrayOf('S'.code.toByte(), 'T'.code.toByte(), ((VERSION shl 4) or (kind and 0xF)).toByte(),
            counter.toByte(), (counter shr 8).toByte(), (counter shr 16).toByte())
        return h + c.seal(nonceFor(mac, counter), h, pt)
    }

    // The plaintext of a frame of `kind` whose plaintext is `ptLen` bytes, or null.
    fun open(c: Ccm, mac: ByteArray, b: ByteArray, kind: Int, ptLen: Int): ByteArray? {
        val h = header(b) ?: return null
        if (h.kind != kind || b.size != HDR_LEN + ptLen + TAG_LEN) return null
        return c.open(nonceFor(mac, h.counter), b.copyOfRange(0, HDR_LEN),
            b.copyOfRange(HDR_LEN, HDR_LEN + ptLen), b.copyOfRange(HDR_LEN + ptLen, b.size))
    }

    // ---- text ---------------------------------------------------------------------------
    // What the board's alphabet can carry: uppercase, digits, a little punctuation.
    fun cleanText(s: String): String {
        val sb = StringBuilder()
        for (ch in s.uppercase()) {
            val c = when (ch) { '/', '|', '—', '–', '_' -> '-'; '·', ':', ';' -> ' '; '"' -> '\''; '\n', '\t' -> ' '; else -> ch }
            if (c in CHARSET) sb.append(c)
        }
        return sb.toString().replace(Regex(" +"), " ").trim().take(TEXT_MAX)
    }

    fun textParts(s: String): Int =
        if (s.isEmpty() || s.length > TEXT_MAX || s.any { it !in CHARSET }) 0 else (s.length + TEXT_PART_CHARS - 1) / TEXT_PART_CHARS

    fun sealTextPart(c: Ccm, mac: ByteArray, counter: Int, text: String, part: Int, total: Int): ByteArray? {
        if (textParts(text) != total || part !in 0 until total) return null
        val pt = ByteArray(1 + TEXT_PART_BYTES)
        pt[0] = ((part shl 4) or total).toByte()
        for (i in 0 until TEXT_PART_CHARS) {
            val at = part * TEXT_PART_CHARS + i
            val code = if (at < text.length) CHARSET.indexOf(text[at]) else TEXT_END
            for (b in 0 until 6) if (code and (0x20 shr b) != 0) {
                val bit = i * 6 + b
                pt[1 + bit / 8] = (pt[1 + bit / 8].toInt() or (0x80 shr (bit % 8))).toByte()
            }
        }
        return seal(c, mac, counter, KIND_TEXT, pt)
    }

    class TextPart(val counter: Int, val part: Int, val total: Int, val chars: String)

    fun openTextPart(c: Ccm, mac: ByteArray, b: ByteArray): TextPart? {
        val h = header(b) ?: return null
        val pt = open(c, mac, b, KIND_TEXT, 1 + TEXT_PART_BYTES) ?: return null
        val part = (pt[0].toInt() and 0xFF) shr 4
        val total = pt[0].toInt() and 0x0F
        if (total == 0 || total > 3 || part >= total || h.counter < part) return null
        val sb = StringBuilder()
        for (i in 0 until TEXT_PART_CHARS) {
            var v = 0
            for (bb in 0 until 6) {
                val bit = i * 6 + bb
                v = (v shl 1) or (((pt[1 + bit / 8].toInt() and 0xFF) shr (7 - bit % 8)) and 1)
            }
            if (v == TEXT_END) break
            sb.append(if (v < CHARSET.length) CHARSET[v] else '?')
        }
        return TextPart(h.counter, part, total, sb.toString())
    }

    fun sealCanned(c: Ccm, mac: ByteArray, counter: Int, line: Int) = seal(c, mac, counter, KIND_CANNED, byteArrayOf(line.toByte()))

    fun sealHeadsUp(c: Ccm, mac: ByteArray, counter: Int, type: Int, rssi: Int, tail: ByteArray) =
        seal(c, mac, counter, KIND_HEADSUP, byteArrayOf(type.toByte(), rssi.coerceIn(-128, 127).toByte(), tail[0], tail[1], tail[2]))

    fun sealFix(c: Ccm, mac: ByteArray, counter: Int, lat: Double, lon: Double, accM: Int): ByteArray? {
        val la = Math.round(lat * 1e7).toInt(); val lo = Math.round(lon * 1e7).toInt()
        return seal(c, mac, counter, KIND_FIX, le32(la) + le32(lo) + byteArrayOf(accM.coerceIn(0, 255).toByte()))
    }

    // Hello with the version (0.0.0: an app, not a board) and the clock, so a
    // board that has no time of day yet takes the tablet's.
    fun sealHello(c: Ccm, mac: ByteArray, counter: Int, epoch: Long) =
        seal(c, mac, counter, KIND_HELLO, byteArrayOf(1, 0, 0, 0) + le32(epoch.toInt()) + byteArrayOf(0))

    fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    fun rd32(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
        ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

    // ---- reading adverts ------------------------------------------------------------------
    // Every 0xFFFF manufacturer payload in a scan record (advert and scan
    // response both: Android hands them over as one record, and the two can
    // each carry one -- which getManufacturerSpecificData would fold into one).
    fun payloads(raw: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var i = 0
        while (i < raw.size) {
            val len = raw[i].toInt() and 0xFF
            if (len == 0 || i + 1 + len > raw.size) break
            val type = raw[i + 1].toInt() and 0xFF
            if (type == 0xFF && len >= 3) {
                val cid = (raw[i + 2].toInt() and 0xFF) or ((raw[i + 3].toInt() and 0xFF) shl 8)
                if (cid == COMPANY) out.add(raw.copyOfRange(i + 4, i + 1 + len))
            }
            i += 1 + len
        }
        return out
    }
}
