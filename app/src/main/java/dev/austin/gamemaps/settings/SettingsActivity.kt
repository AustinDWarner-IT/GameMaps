package dev.austin.gamemaps.settings

import android.content.Intent
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dev.austin.gamemaps.map.MapTheme
import dev.austin.gamemaps.nav.EtaShare
import dev.austin.gamemaps.nav.Favorites
import dev.austin.gamemaps.nav.Places
import dev.austin.gamemaps.nav.RouteClient
import dev.austin.gamemaps.nav.Stats
import dev.austin.gamemaps.nav.formatDistance
import dev.austin.gamemaps.ui.DashboardActivity
import dev.austin.gamemaps.ui.PlacesActivity
import dev.austin.gamemaps.ui.ThemePreviewView
import dev.austin.gamemaps.ui.ThemedScreen

/** Options, skinned in the current map theme. Adding a toggle is still one line. */
class SettingsActivity : ThemedScreen() {
    override val screenTitle = "Options"
    override val screenSubtitle = "Make it yours"
    private var carouselX = -1

    // Coming back from Saved places / Ride: refresh counts and names.
    override val refreshOnReturn = true

    override fun build() {
        val noKey = if (RouteClient.hasTraffic) "" else " (needs TomTom key)"

        header("Map theme")
        themeCarousel()

        header("Places & sharing")
        val pc = card()
        val home = Places.home.value?.name ?: "not set"
        val work = Places.work.value?.name ?: "not set"
        row(pc, "Saved places", "Home: $home  ·  Work: $work  ·  ${Favorites.list.value.size} favorites", icon = "⌂") {
            startActivity(Intent(this, PlacesActivity::class.java))
        }
        divider(pc)
        row(pc, "Text my ETA to", Places.etaName?.let { n ->
            "$n  ·  " + if (EtaShare.canSendDirectly(this)) "one-tap send" else "opens Messages"
        } ?: "Pick a contact", icon = "💬") {
            startActivity(Intent(this, PlacesActivity::class.java))
        }
        divider(pc)
        row(pc, "Ride dashboard", "${Stats.trips} trips  ·  ${formatDistance(Stats.meters)} all-time", icon = "🏁") {
            startActivity(Intent(this, DashboardActivity::class.java))
        }

        header("Guidance")
        val g = card()
        toggle(g, "Voice guidance", Settings.voice, "Spoken turns and traffic warnings"); divider(g)
        toggle(g, "Metric units", Settings.metric, "Kilometers instead of miles"); divider(g)
        toggle(g, "Speedometer", Settings.speedometer, "Your speed and the speed limit")

        header("Route$noKey")
        val r = card()
        toggle(r, "Compare routes first", Settings.routePreview, "See up to 3 ways there before you start"); divider(r)
        toggle(r, "Avoid tolls", Settings.avoidTolls); divider(r)
        toggle(r, "Avoid highways", Settings.avoidHighways); divider(r)
        toggle(r, "Avoid ferries", Settings.avoidFerries)

        header("Map")
        val m = card()
        toggle(m, "Show traffic$noKey", Settings.traffic); divider(m)
        toggle(m, "3D driving view", Settings.drivingView, "Tilts and zooms in on your arrow while navigating"); divider(m)
        toggle(m, "North up", Settings.northUp, "Off = map turns with you"); divider(m)
        toggle(m, "Auto-zoom with speed", Settings.autoZoom)

        header("Car screen")
        val c = card()
        toggle(c, "Keep map clear of turn card", Settings.carClearOfCard, "Centers the map in the uncovered area"); divider(c)
        toggle(c, "Arrow near bottom", Settings.carArrowLow, "See more road ahead")

        header("Phone")
        val ph = card()
        toggle(ph, "Keep screen on while navigating", Settings.keepScreenOn)

        header("About")
        val a = card()
        row(a, "Live traffic, routing & search",
            if (RouteClient.hasTraffic) "TomTom ✓  ·  map data © OpenStreetMap contributors"
            else "Free OpenStreetMap services  ·  add a TomTom key for traffic", icon = "ⓘ")
    }

    /** Swipeable row of painted previews; tapping one re-skins the whole screen. */
    private fun themeCarousel() {
        val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; clipToPadding = false }
        val strip = LinearLayout(this).apply { setPadding(px(2f), px(6f), px(18f), px(10f)) }
        scroll.addView(strip)
        MapTheme.entries.forEachIndexed { i, t ->
            val tile = ThemePreviewView(this, t).apply {
                picked = t == theme
                contentDescription = t.label
                scaleX = if (picked) 1f else 0.94f; scaleY = scaleX
                setOnClickListener { pickTheme(t, this, scroll) }
            }
            strip.addView(tile, LinearLayout.LayoutParams(px(150f), px(200f)).apply { marginEnd = px(12f) })
            // Tiles deal in from the right.
            tile.alpha = 0f; tile.translationX = 40 * dp
            tile.animate().alpha(1f).translationX(0f).setStartDelay(120L + i * 60L).setDuration(420)
                .setInterpolator(OvershootInterpolator(1.2f)).start()
        }
        content.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        scroll.post {
            // First open: bring the current theme into view; after a pick, stay where you were.
            val x = if (carouselX >= 0) carouselX
            else (MapTheme.entries.indexOf(theme) * px(162f) - (scroll.width - px(150f)) / 2).coerceAtLeast(0)
            scroll.scrollTo(x, 0)
        }
        // Caption under the carousel: full name of the current theme.
        content.addView(TextView(this).apply {
            text = theme.label; textSize = 14f; setTextColor(muted); typeface = plain
            setPadding(px(4f), 0, 0, px(4f))
        })
    }

    private fun pickTheme(t: MapTheme, tile: View, scroll: HorizontalScrollView) {
        if (t == theme) return
        carouselX = scroll.scrollX
        tile.animate().scaleX(1.06f).scaleY(1.06f).setDuration(140).withEndAction {
            Settings.theme.set(t.name)
            // Fade out, re-skin in the new theme, fade back in.
            val root = window.decorView
            root.animate().alpha(0f).setDuration(140).withEndAction {
                render(animate = false)
                root.animate().alpha(1f).setDuration(260).start()
            }.start()
        }.start()
    }
}

/** Android 15+ draws apps edge-to-edge; keep content out from under the status/nav bars. */
fun padForSystemBars(v: View) {
    ViewCompat.setOnApplyWindowInsetsListener(v) { view, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
        view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        insets
    }
    ViewCompat.requestApplyInsets(v)
}
