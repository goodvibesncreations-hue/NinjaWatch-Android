// Desktop test for MeshCodec against the firmware's golden frames
// (NinjaWatch include/meshmsg_vectors.h, built by Python's `cryptography`).
//   kotlinc tools/MeshCodecTest.kt app/src/main/java/com/ninjawatch/app/MeshCodec.kt \
//     app/src/main/java/com/ninjawatch/app/MeshTables.kt -include-runtime -d /tmp/t.jar && java -jar /tmp/t.jar
import com.ninjawatch.app.MeshCodec

fun h(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
var fails = 0
fun check(what: String, ok: Boolean) { println((if (ok) "ok   " else "FAIL ") + what); if (!ok) fails++ }

fun main() {
    val key = MeshCodec.deriveKey("GIBSON MOTHMAN PHREAK NESSIE ZEROCOOL", 2)
    check("PBKDF2 key", key.contentEquals(h(0x8D, 0xAE, 0x79, 0x72, 0x37, 0xCF, 0xC2, 0x16, 0xBC, 0x46, 0x16, 0x38, 0x0D, 0xE9, 0xFF, 0x7F)))
    val mac = h(0x24, 0x0A, 0xC4, 0x12, 0x34, 0x56)
    val c = MeshCodec.Ccm(key)
    val frame = MeshCodec.sealCanned(c, mac, 0x010203, 7)!!
    check("canned frame", frame.contentEquals(h(0x53, 0x54, 0x21, 0x03, 0x02, 0x01, 0x84, 0x6C, 0xB6, 0xE2, 0xE7, 0xEC, 0xE5, 0xFF, 0xB9)))
    val text = "MEET AT THE CAR IN 5 MIN, OK?"
    val tf = MeshCodec.sealTextPart(c, mac, 0x010203 + 1, text, 1, MeshCodec.textParts(text))!!
    val want = h(0x53, 0x54, 0x22, 0x04, 0x02, 0x01, 0x29, 0xE6, 0xF8, 0x59, 0xA7, 0x6E, 0xF0, 0xE0, 0x49, 0xA9, 0x08, 0x9D, 0x06, 0xB0, 0xCE, 0xE2, 0xB4, 0x92, 0x2A, 0x69, 0x3A)
    check("text frame", tf.contentEquals(want))
    val back = MeshCodec.openTextPart(c, mac, want)
    check("text opens", back != null && back.part == 1 && back.total == 2 && back.chars == text.substring(16))
    val bad = want.copyOf(); bad[10] = (bad[10].toInt() xor 1).toByte()
    check("tampered refused", MeshCodec.openTextPart(c, mac, bad) == null)
    check("wrong sender refused", MeshCodec.openTextPart(c, h(1, 2, 3, 4, 5, 6), want) == null)
    val p = MeshCodec.Peer(2, 22, 1, "TABLET", phone = true, id = h(9, 8, 7, 6))
    val enc = MeshCodec.encodePresence(p)
    val dec = MeshCodec.decodePresence(enc)
    check("presence 24 bytes", enc.size == 24)
    check("presence round trip", dec != null && dec.outfit == 22 && dec.nick == 2 && dec.name == "TABLET" && dec.phone && dec.id.contentEquals(h(9, 8, 7, 6)))
    check("mac order", MeshCodec.macOf("56:34:12:C4:0A:24")!!.contentEquals(mac))
    check("phrase check", MeshCodec.checkPhrase("gibson, mothman phreak nessie zerocool") == "GIBSON MOTHMAN PHREAK NESSIE ZEROCOOL")
    check("phrase refuses", MeshCodec.checkPhrase("gibson mothman phreak nessie potato") == null)
    check("clean text", MeshCodec.cleanText("Tire sensor · same car: 3 places") == "TIRE SENSOR SAME CAR 3 PLACES")
    val t0 = System.currentTimeMillis(); MeshCodec.deriveKey("A B C D E"); println("full stretch ${System.currentTimeMillis() - t0} ms")
    if (fails > 0) { println("$fails FAILED"); kotlin.system.exitProcess(1) } else println("all passed")
}
