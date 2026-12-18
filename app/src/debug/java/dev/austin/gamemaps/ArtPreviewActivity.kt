package dev.austin.gamemaps

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.austin.gamemaps.map.MapTheme
import dev.austin.gamemaps.map.ThemeArt
import dev.austin.gamemaps.settings.padForSystemBars

/** Debug-only sheet of every theme's code-drawn icons, so they can be reviewed without driving. */
class ArtPreviewActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding((16 * d).toInt(), 0, 0, 0) }
        for (theme in MapTheme.entries) {
            col.addView(TextView(this).apply {
                text = theme.label; setTextColor(Color.WHITE); textSize = 18f
                setPadding(0, (16 * d).toInt(), 0, (6 * d).toInt())
            })
            val icons = ThemeArt.poiIcons(theme, d * 1.6f).values.toList() +
                ThemeArt.destination(theme, d * 1.2f) + ThemeArt.playerArrow(theme, d * 1.8f)
            icons.chunked(5).forEach { rowIcons ->
                val row = LinearLayout(this).apply {
                    setBackgroundColor(dev.austin.gamemaps.map.ThemePalette.of(this@ArtPreviewActivity, theme).bg or 0xFF000000.toInt())
                    setPadding((6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
                }
                rowIcons.forEach { bmp ->
                    row.addView(ImageView(this).apply {
                        setImageBitmap(bmp)
                        setPadding((6 * d).toInt(), 0, (6 * d).toInt(), 0)
                    })
                }
                col.addView(row)
            }
        }
        val scroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#111315")); addView(col) }
        setContentView(scroll)
        padForSystemBars(scroll)
    }
}
