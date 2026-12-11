package com.ninjawatch.app

import android.app.AlertDialog
import android.graphics.Color
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.security.MessageDigest

// PIN LOCK: the log says where you have been, so it can be locked. Asked for
// when the app is opened, and when it comes back after half a minute away.
object Lock {
    private var unlocked = false
    private var pausedAt = 0L
    private var showing: View? = null

    private fun hash(pin: String): String {
        val salt = Engine.prefs().getString("pin_salt", null) ?: java.util.UUID.randomUUID().toString().also {
            Engine.prefs().edit().putString("pin_salt", it).apply()
        }
        val d = MessageDigest.getInstance("SHA-256").digest((salt + pin).toByteArray())
        return d.joinToString("") { String.format("%02x", it) }
    }

    fun hasPin() = Engine.prefs().contains("pin_hash")
    fun clearPin() { Engine.prefs().edit().remove("pin_hash").apply(); unlocked = true }
    fun paused() { pausedAt = System.currentTimeMillis() }
    fun needed(a: MainActivity): Boolean {
        if (!hasPin() || showing != null) return false
        if (!unlocked) return true
        return pausedAt > 0 && System.currentTimeMillis() - pausedAt > 30_000
    }

    fun setPin(a: MainActivity, done: () -> Unit) {
        val e = EditText(a).apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD; hint = "4 to 8 digits" }
        AlertDialog.Builder(a).setTitle("New PIN").setView(e).setPositiveButton("SET") { _, _ ->
            val p = e.text.toString()
            if (p.length in 4..8 && p.all { it.isDigit() }) {
                Engine.prefs().edit().putString("pin_hash", hash(p)).apply(); unlocked = true
                a.toast("PIN set"); done()
            } else a.toast("Use 4 to 8 digits")
        }.setNegativeButton("Cancel", null).show()
    }

    fun show(a: MainActivity, root: FrameLayout) {
        val shield = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setBackgroundColor(MainActivity.BG); isClickable = true
        }
        val entered = StringBuilder()
        val title = a.tv("NINJAWATCH IS LOCKED", 22f, MainActivity.PINK, true).apply { gravity = Gravity.CENTER }
        val dots = a.tv("", 32f, MainActivity.CYAN, true).apply { gravity = Gravity.CENTER; setPadding(0, a.dp(12), 0, a.dp(12)) }
        shield.addView(title); shield.addView(dots)
        val pad = GridLayout(a).apply { columnCount = 3 }
        fun key(label: String, f: () -> Unit) {
            pad.addView(a.btn(label, MainActivity.CYAN) { f() }, GridLayout.LayoutParams().apply {
                width = a.dp(96); height = a.dp(72); setMargins(a.dp(6), a.dp(6), a.dp(6), a.dp(6)) })
        }
        fun check() {
            if (entered.length >= 4 && hash(entered.toString()) == Engine.prefs().getString("pin_hash", "")) {
                unlocked = true; pausedAt = 0
                root.removeView(shield); showing = null
            } else if (entered.length >= 8) {
                entered.setLength(0); dots.text = ""; title.text = "WRONG PIN"; title.setTextColor(Color.RED)
            }
        }
        for (k in listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "OK")) key(k) {
            when (k) {
                "⌫" -> if (entered.isNotEmpty()) entered.setLength(entered.length - 1)
                "OK" -> { check(); if (showing != null) { entered.setLength(0); title.text = "WRONG PIN"; title.setTextColor(Color.RED) } }
                else -> { entered.append(k); check() }
            }
            dots.text = "●".repeat(entered.length)
        }
        shield.addView(pad)
        root.addView(shield, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        showing = shield
    }
}
