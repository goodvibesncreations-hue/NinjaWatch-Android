package com.ninjawatch.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import java.util.UUID

// ---- RING: make a tracker play its sound ---------------------------------------
// Ported from the firmware's tag_ring.cpp. The UUIDs and commands are the ones
// AirGuard (seemoo-lab) documents. Trackers only answer while they are away
// from their owner -- the anti-stalking design -- so "no sound" usually means
// its owner's phone is close by.
object Ring {
    private val AIRTAG_SVC = UUID.fromString("7DFC9000-7D1C-4951-86AA-8D9728F8D66C")
    private val AIRTAG_CHR = UUID.fromString("7DFC9001-7D1C-4951-86AA-8D9728F8D66C")
    private val DULT_SVC = UUID.fromString("15190001-12F4-C226-88ED-2AC5579F2A85")
    private val DULT_CHR = UUID.fromString("8E0C0001-1D68-FB92-BF61-48377421680E")
    private val FINDMY_SVC = UUID.fromString("0000FD44-0000-1000-8000-00805F9B34FB")
    private val FINDMY_CHR = UUID.fromString("4F860003-943B-49EF-BED4-2F730304427A")
    private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")

    private val main = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var done: ((String) -> Unit)? = null
    private var pending: Pair<BluetoothGattCharacteristic, ByteArray>? = null

    fun busy() = gatt != null

    @SuppressLint("MissingPermission")
    fun ring(ctx: Context, mac: String, result: (String) -> Unit) {
        if (gatt != null) { result("Already ringing one."); return }
        val ad = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter ?: return result("No Bluetooth.")
        val dev = try { ad.getRemoteDevice(mac) } catch (e: Exception) { return result("That address can't be dialled.") }
        done = result
        gatt = dev.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE)
        main.postDelayed({ finish("No answer: it has gone, moved out of range, or changed its address.") }, 20_000)
    }

    @SuppressLint("MissingPermission")
    private fun finish(msg: String) {
        val d = done ?: return
        done = null
        main.removeCallbacksAndMessages(null)
        try { gatt?.disconnect(); gatt?.close() } catch (e: Exception) { }
        gatt = null; pending = null
        main.post { d(msg) }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun write(g: BluetoothGatt, c: BluetoothGattCharacteristic, v: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, v, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == 0
        else { c.value = v; c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT; g.writeCharacteristic(c) }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun indicate(g: BluetoothGatt, c: BluetoothGattCharacteristic): Boolean {
        g.setCharacteristicNotification(c, true)
        val d = c.getDescriptor(CCCD) ?: return false
        val v = if (c.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        return if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, v) == 0 else { d.value = v; g.writeDescriptor(d) }
    }

    private val cb = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) g.discoverServices()
            else if (newState == BluetoothProfile.STATE_DISCONNECTED) finish(if (pending == null && done != null) "It hung up: probably near its owner, or it rang and stopped." else "Done.")
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            g.getService(AIRTAG_SVC)?.getCharacteristic(AIRTAG_CHR)?.let { c ->
                if (write(g, c, byteArrayOf(0xAF.toByte()))) { finish("RANG: listen for the AirTag's chirp."); return }
            }
            val dult = g.getService(DULT_SVC)?.getCharacteristic(DULT_CHR)
            val fm = g.getService(FINDMY_SVC)?.getCharacteristic(FINDMY_CHR)
            val (c, cmd) = when {
                dult != null -> dult to byteArrayOf(0x00, 0x03)
                fm != null -> fm to byteArrayOf(0x01, 0x00, 0x03)
                else -> { finish("Connected, but it has no sound this app knows how to play."); return }
            }
            pending = c to cmd
            if (!indicate(g, c)) { pending = null; if (write(g, c, cmd)) finish("RANG: listen for it.") else finish("It refused: most likely its owner is nearby.") }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            val p = pending ?: return
            pending = null
            if (write(g, p.first, p.second)) main.postDelayed({ finish("RANG: listen for it.") }, 1500)
            else finish("It refused: most likely its owner is nearby.")
        }
    }
}

// ---- HUNT: a hot/cold meter for one device ----------------------------------------
class HuntView(ctx: Context) : View(ctx) {
    var mac = ""
    var label = ""
    var beep = true
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE; textAlign = Paint.Align.CENTER }
    private val hist = ArrayList<Float>()
    private var smooth = -100f
    private var lastSample = 0L
    private var lastBeep = 0L
    private var best = -120f
    private var tone: ToneGenerator? = null
    private val r = RectF()

    fun stopSound() { try { tone?.release() } catch (e: Exception) { }; tone = null }

    override fun onDraw(cv: Canvas) {
        val now = System.currentTimeMillis()
        val raw = Engine.rawOf(mac)
        val fresh = raw != null && now - raw.last < 8000
        if (fresh && now - lastSample > 300) {
            lastSample = now
            smooth = if (smooth <= -99f) raw!!.rssi.toFloat() else smooth * 0.7f + raw!!.rssi * 0.3f
            hist.add(smooth); if (hist.size > 120) hist.removeAt(0)
            if (smooth > best) best = smooth
        }
        val w = width.toFloat(); val h = height.toFloat()
        val level = ((smooth + 100f) / 70f).coerceIn(0f, 1f)            // -100 dBm cold .. -30 dBm on top of it
        val col = when { !fresh -> 0xFF666666.toInt(); level > 0.75f -> 0xFFFF2D78.toInt(); level > 0.45f -> 0xFFFFA500.toInt(); else -> 0xFF01CDFE.toInt() }
        // The gauge.
        val cx = w / 2; val rad = minOf(w * 0.4f, h * 0.38f); val cy = h * 0.46f
        r.set(cx - rad, cy - rad, cx + rad, cy + rad)
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeWidth = rad * 0.16f
        p.color = 0xFF2A1A3A.toInt(); cv.drawArc(r, 150f, 240f, false, p)
        p.color = col; cv.drawArc(r, 150f, 240f * level, false, p)
        t.color = col; t.textSize = rad * 0.42f
        cv.drawText(if (fresh) "${smooth.toInt()}" else "--", cx, cy + rad * 0.12f, t)
        t.textSize = rad * 0.13f; t.color = 0xFFCCCCCC.toInt()
        cv.drawText("dBm", cx, cy + rad * 0.32f, t)
        val word = when {
            !fresh -> "LOST IT: keep moving"
            hist.size > 6 && smooth > hist[hist.size - 6] + 2 -> "WARMER"
            hist.size > 6 && smooth < hist[hist.size - 6] - 2 -> "COLDER"
            level > 0.75f -> "VERY CLOSE"
            else -> "HOLD STILL, THEN TURN"
        }
        t.textSize = rad * 0.2f; t.color = col
        cv.drawText(word, cx, cy + rad * 0.75f, t)
        t.textSize = rad * 0.12f; t.color = 0xFFFFFFFF.toInt()
        cv.drawText(label, cx, h * 0.06f + t.textSize, t)
        if (best > -120f) { t.color = 0xFFB967FF.toInt(); cv.drawText("closest so far: ${best.toInt()} dBm", cx, cy + rad * 0.95f, t) }
        // History along the bottom.
        if (hist.size > 1) {
            p.strokeWidth = 4f; p.color = col
            val gx = w * 0.08f; val gw = w * 0.84f; val gy = h * 0.97f; val gh = h * 0.1f
            for (i in 1 until hist.size) {
                val x0 = gx + gw * (i - 1) / 119f; val x1 = gx + gw * i / 119f
                val y0 = gy - gh * ((hist[i - 1] + 100f) / 70f).coerceIn(0f, 1f)
                val y1 = gy - gh * ((hist[i] + 100f) / 70f).coerceIn(0f, 1f)
                cv.drawLine(x0, y0, x1, y1, p)
            }
        }
        p.style = Paint.Style.FILL
        // A Geiger counter: the closer, the faster it clicks.
        if (beep && fresh) {
            val gap = (1500 - level * 1400).toLong()
            if (now - lastBeep > gap) {
                lastBeep = now
                try {
                    if (tone == null) tone = ToneGenerator(AudioManager.STREAM_MUSIC, 60)
                    tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 40)
                } catch (e: Exception) { }
            }
        }
        postInvalidateOnAnimation()
    }
}
