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
import androidx.lifecycle.lifecycleScope
import dev.austin.gamemaps.nav.Commute
import dev.austin.gamemaps.nav.EtaShare
import dev.austin.gamemaps.ui.withAlpha
import kotlinx.coroutines.launch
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

        header("Your vehicle")
        vehiclePicker()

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

        commuteSection()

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
        toggle(m, "Traffic lights & stop signs", Settings.signals, "Along your route, and \"at the light\" in turn directions"); divider(m)
        toggle(m, "License plate cameras", Settings.cameras, "Flock and other mapped cameras on your route, and how many. No warnings"); divider(m)
        toggle(m, "Weather on your route", Settings.routeWeather, "Rain, snow, ice, storms and fog where you'll be when you get there"); divider(m)
        toggle(m, "3D driving view", Settings.drivingView, "Tilts and zooms in on your arrow while navigating"); divider(m)
        toggle(m, "Eye-level view at turns", Settings.turnView, "Swoops down with 3D buildings coming up on a turn or exit"); divider(m)
        toggle(m, "3D buildings all the time", Settings.buildings3d, "Off = they only rise at turns and when you arrive"); divider(m)
        toggle(m, "North up", Settings.northUp, "Off = map turns with you"); divider(m)
        toggle(m, "Live weather", Settings.liveWeather, "Nordic: real clouds, rain and snow drawn over the map where you are"); divider(m)
        toggle(m, "Auto-zoom with speed", Settings.autoZoom)

        divider(m)
        toggle(m, "Save the map along your route", Settings.saveRouteMap, "Gets you back on route with no signal. A few MB for each new route")

        val saved = dev.austin.gamemaps.offline.OfflineMaps.areas.value
        divider(m)
        row(m, "Offline maps", if (saved.isEmpty()) "Save an area so the map works with no signal"
            else saved.joinToString("  ·  ") { it.name }, icon = "⬇") {
            startActivity(Intent(this, dev.austin.gamemaps.ui.OfflineActivity::class.java))
        }

        header("Car screen")
        val c = card()
        toggle(c, "Keep map clear of turn card", Settings.carClearOfCard, "Centers the map in the uncovered area"); divider(c)
        toggle(c, "Arrow near bottom", Settings.carArrowLow, "See more road ahead"); divider(c)
        row(c, "Arrow position: ${Settings.carCenterLabel()}", "Tap to cycle. Use this if the map looks off-center on your car's screen", icon = "↔") {
            Settings.cycleCarCenter(); render(animate = false)
        }

        header("Phone")
        val ph = card()
        toggle(ph, "Keep screen on while navigating", Settings.keepScreenOn); divider(ph)
        toggle(ph, "Trip replay when you arrive", Settings.tripReplay, "Plays your drive back on the map. Past drives: Menu › Ride")

        header("About")
        val a = card()
        row(a, "Live traffic, routing & search",
            if (RouteClient.hasTraffic) "TomTom ✓  ·  map data © OpenStreetMap contributors"
            else "Free OpenStreetMap services  ·  add a TomTom key for traffic", icon = "ⓘ")
    }

    // --- Commute heads-up ---------------------------------------------------------------------

    private val askNotify = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
        banner(if (ok) "Notifications on — tap Preview again" else "Notifications are off for Game Maps")
    }

    private fun commuteSection() {
        header("Commute heads-up")
        val c = card()
        if (Places.home.value == null || Places.work.value == null) {
            row(c, "Set Home and Work first", "The heads-up times the drive between them", icon = "⌂") {
                startActivity(Intent(this, PlacesActivity::class.java))
            }
            divider(c)
        }
        toggle(c, "Morning: when to leave for Work", Settings.commuteMorning,
            "Around ${Commute.formatTime(Commute.morningCheckAt())}: drive time, traffic and when to leave. Again when it's time to go.")
        divider(c)
        row(c, "Be at work by", "Tap to change", trailing = timeChip(Commute.arriveBy), icon = "⏰") {
            pickTime(Commute.arriveBy) { Commute.arriveBy = it }
        }
        divider(c)
        dayRow(c)
        divider(c)
        toggle(c, "Evening: the drive home", Settings.commuteEvening, "Drive time and traffic when you leave work")
        divider(c)
        row(c, "I leave work around", "Tap to change", trailing = timeChip(Commute.leaveAt), icon = "🏠") {
            pickTime(Commute.leaveAt) { Commute.leaveAt = it }
        }
        pills(c,
            pill("Preview morning") { preview(Commute.ACTION_MORNING) },
            pill("Preview evening") { preview(Commute.ACTION_EVENING) },
        )
    }

    private fun timeChip(minOfDay: Int) = TextView(this).apply {
        text = Commute.formatTime(minOfDay); textSize = 17f; typeface = bold; setTextColor(accent)
        setPadding(px(12f), px(6f), px(12f), px(6f))
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(withAlpha(accent, 0x1A)); cornerRadius = 18 * dp
        }
    }

    private fun pickTime(current: Int, save: (Int) -> Unit) {
        android.app.TimePickerDialog(this, { _, h, m ->
            save(h * 60 + m)
            Commute.schedule(this)
            render(animate = false)
        }, current / 60, current % 60, false).show()
    }

    /** Work days: seven round switches, Monday first. */
    private fun dayRow(into: LinearLayout) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(px(12f), px(10f), px(12f), px(12f))
        }
        box.addView(TextView(this).apply {
            text = "WORK DAYS"; textSize = 11f; letterSpacing = 0.16f; typeface = bold; setTextColor(muted)
            setPadding(px(2f), 0, 0, px(8f))
        })
        val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        // Calendar.DAY_OF_WEEK: Sunday = 1 ... Saturday = 7.
        listOf("M" to 2, "T" to 3, "W" to 4, "T" to 5, "F" to 6, "S" to 7, "S" to 1).forEach { (label, day) ->
            val chip = TextView(this).apply { text = label; textSize = 15f; typeface = bold; gravity = android.view.Gravity.CENTER }
            fun paint() {
                val on = day in Commute.days
                chip.setTextColor(if (on) (if (android.graphics.Color.luminance(accent) > 0.5f) android.graphics.Color.BLACK else android.graphics.Color.WHITE) else muted)
                chip.background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(if (on) accent else 0); setStroke(px(1.5f), withAlpha(accent, if (on) 0xFF else 0x55))
                }
            }
            paint()
            chip.setOnClickListener {
                Commute.days = Commute.days.let { d -> if (day in d) d - day else d + day }
                Commute.schedule(this)
                paint()
                chip.scaleX = 0.8f; chip.scaleY = 0.8f
                chip.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(OvershootInterpolator(3f)).start()
            }
            line.addView(chip, LinearLayout.LayoutParams(px(38f), px(38f)).apply { marginEnd = px(8f) })
        }
        box.addView(line)
        into.addView(box)
    }

    /** Send the real notification right now, so you can see what you'll get. */
    private fun preview(action: String) {
        if (android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(
                this, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            askNotify.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        banner("Checking the drive…")
        lifecycleScope.launch { banner(Commute.fire(applicationContext, action, force = true)) }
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

    /** Player marker: tiles showing each vehicle in the current theme's colors. Saved like every option. */
    private fun vehiclePicker() {
        val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; clipToPadding = false }
        val strip = LinearLayout(this).apply { setPadding(px(2f), px(6f), px(18f), px(10f)) }
        scroll.addView(strip)
        val current = dev.austin.gamemaps.map.Vehicle.current
        dev.austin.gamemaps.map.Vehicle.entries.forEach { v ->
            val picked = v == current
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER
                setPadding(px(10f), px(12f), px(10f), px(10f))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = px(14f).toFloat()
                    setColor(withAlpha(theme.hud.text, if (picked) 0x26 else 0x10))
                    setStroke(px(if (picked) 2f else 1f), if (picked) theme.accent else withAlpha(theme.hud.text, 0x30))
                }
                contentDescription = v.label
                addView(android.widget.ImageView(this@SettingsActivity).apply {
                    setImageBitmap(dev.austin.gamemaps.map.VehicleArt.bitmap(this@SettingsActivity, v, theme, dp))
                    scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
                }, LinearLayout.LayoutParams(px(56f), px(56f)))
                addView(TextView(this@SettingsActivity).apply {
                    text = v.label; textSize = 12f; typeface = plain
                    setTextColor(if (picked) theme.accent else muted)
                    gravity = android.view.Gravity.CENTER
                }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(6f) })
                setOnClickListener {
                    if (v == dev.austin.gamemaps.map.Vehicle.current) return@setOnClickListener
                    Settings.vehicle.set(v.name)
                    vehicleX = scroll.scrollX
                    render(animate = false)
                }
            }
            pressable(tile)
            strip.addView(tile, LinearLayout.LayoutParams(px(96f), -2).apply { marginEnd = px(10f) })
        }
        content.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        if (vehicleX >= 0) scroll.post { scroll.scrollTo(vehicleX, 0) }
    }
    private var vehicleX = -1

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
