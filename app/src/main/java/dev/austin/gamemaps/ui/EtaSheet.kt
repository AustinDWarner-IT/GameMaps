package dev.austin.gamemaps.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.austin.gamemaps.map.MapTheme
import dev.austin.gamemaps.nav.EtaShare
import dev.austin.gamemaps.nav.Places

/**
 * "Text my ETA" confirmation: a sheet that grows out of the button you tapped, shows the
 * message (editable) and who it goes to, and only sends when you hit Send.
 */
object EtaSheet {
    fun show(a: Activity, origin: View? = null, onDone: (String) -> Unit = {}) {
        val theme = MapTheme.current
        val h = theme.hud
        val d = a.resources.displayMetrics.density
        fun px(v: Float) = (v * d).toInt()
        val bg = h.card or 0xFF000000.toInt()
        val bold = Typeface.create(if (h.serif) Typeface.SERIF else Typeface.SANS_SERIF, Typeface.BOLD)
        val root = a.window.decorView as ViewGroup

        val scrim = FrameLayout(a).apply { setBackgroundColor(0x99000000.toInt()); alpha = 0f; isClickable = true }
        val sheet = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20f), px(18f), px(20f), px(18f))
            background = GradientDrawable().apply {
                setColor(bg); cornerRadius = (h.radiusDp + 14f) * d
                setStroke(px(1.5f), withAlpha(theme.accent, 0xAA))
            }
            elevation = 24 * d
            isClickable = true
        }
        fun close() {
            sheet.animate().alpha(0f).scaleX(0.9f).scaleY(0.9f).setDuration(180).start()
            scrim.animate().alpha(0f).setDuration(220).withEndAction { root.removeView(scrim) }.start()
        }
        scrim.setOnClickListener { close() }

        val name = Places.etaName
        sheet.addView(TextView(a).apply {
            text = if (name != null) "Text $name" else "Text my ETA"
            textSize = 22f; typeface = bold; setTextColor(theme.accent); letterSpacing = h.letterSpacing
        })
        if (name == null) {
            sheet.addView(TextView(a).apply {
                text = "Pick who gets your ETA first — it's saved for next time."
                textSize = 15f; setTextColor(h.text); setPadding(0, px(10f), 0, px(14f))
            })
            sheet.addView(button(a, "Pick a contact", true, theme) {
                close(); a.startActivity(Intent(a, PlacesActivity::class.java))
            })
        } else {
            sheet.addView(TextView(a).apply {
                text = Places.etaNumber; textSize = 13f; setTextColor(h.hint); setPadding(0, px(2f), 0, px(10f))
            })
            val field = EditText(a).apply {
                setText(EtaShare.message()); textSize = 16f; setTextColor(h.text)
                minLines = 3; gravity = Gravity.TOP
                background = GradientDrawable().apply {
                    setColor(withAlpha(if (Color.luminance(bg) > 0.5f) Color.BLACK else Color.WHITE, 0x12))
                    cornerRadius = 10 * d; setStroke(px(1f), withAlpha(theme.accent, 0x66))
                }
                setPadding(px(12f), px(10f), px(12f), px(10f))
            }
            sheet.addView(field, LinearLayout.LayoutParams(-1, -2))
            val direct = EtaShare.canSendDirectly(a)
            val row = LinearLayout(a).apply { gravity = Gravity.END; setPadding(0, px(14f), 0, 0) }
            row.addView(button(a, "Cancel", false, theme) { close() })
            row.addView(View(a), LinearLayout.LayoutParams(px(10f), 1))
            row.addView(button(a, if (direct) "Send  ›" else "Open in Messages  ›", true, theme) {
                val msg = field.text.toString()
                val tried = direct && EtaShare.send(a, msg) { fail ->
                    if (fail == null) onDone("Sent to $name")
                    else { onDone("Text didn't go through ($fail). Opening Messages…"); EtaShare.compose(a, msg) }
                }
                if (tried) onDone("Sending to $name…") else EtaShare.compose(a, msg)
                close()
            })
            sheet.addView(row)
        }

        root.addView(scrim, FrameLayout.LayoutParams(-1, -1))
        val w = minOf(root.width - px(32f), px(460f))
        scrim.addView(sheet, FrameLayout.LayoutParams(w, -2, Gravity.CENTER))
        scrim.animate().alpha(1f).setDuration(220).start()

        // Grow out of the button that opened it (origin-aware).
        sheet.alpha = 0f; sheet.scaleX = 0.4f; sheet.scaleY = 0.4f
        sheet.post {
            if (origin != null) {
                val o = IntArray(2).also { origin.getLocationInWindow(it) }
                val s = IntArray(2).also { sheet.getLocationInWindow(it) }
                sheet.pivotX = (o[0] + origin.width / 2f - s[0]).coerceIn(0f, sheet.width.toFloat())
                sheet.pivotY = (o[1] + origin.height / 2f - s[1]).coerceIn(0f, sheet.height.toFloat())
            }
            sheet.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(340)
                .setInterpolator(OvershootInterpolator(1.1f)).start()
        }
    }

    private fun button(a: Activity, label: String, strong: Boolean, theme: MapTheme, onClick: () -> Unit) = TextView(a).apply {
        val d = a.resources.displayMetrics.density
        text = label; textSize = 15f; gravity = Gravity.CENTER
        typeface = Typeface.create(if (theme.hud.serif) Typeface.SERIF else Typeface.SANS_SERIF, Typeface.BOLD)
        setTextColor(if (strong) (if (Color.luminance(theme.accent) > 0.5f) Color.BLACK else Color.WHITE) else theme.accent)
        setPadding((18 * d).toInt(), (11 * d).toInt(), (18 * d).toInt(), (11 * d).toInt())
        background = GradientDrawable().apply {
            setColor(if (strong) theme.accent else 0); cornerRadius = 24 * d
            setStroke((1.5f * d).toInt(), theme.accent)
        }
        setOnClickListener { onClick() }
        setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(80).start()
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(240).setInterpolator(DecelerateInterpolator()).start()
            }
            false
        }
    }
}
