package dev.austin.gamemaps.ui

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.austin.gamemaps.nav.NavState
import dev.austin.gamemaps.nav.Places
import dev.austin.gamemaps.nav.SearchClient
import dev.austin.gamemaps.nav.formatDistance
import dev.austin.gamemaps.offline.OfflineArea
import dev.austin.gamemaps.offline.OfflineMaps
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import org.maplibre.geojson.Point
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Offline maps: save the area around you, Home or Work, and manage what's saved. */
class OfflineActivity : ThemedScreen() {
    override val screenTitle = "Offline maps"
    override val screenSubtitle = "The map with no signal"

    private var center = "here"
    private var bar: RouteProgressView? = null
    private var status: TextView? = null
    /** Asked once before deleting. */
    private var confirmDelete: Long? = null

    override fun build() {
        bar = null; status = null
        val running = OfflineMaps.progress.value
        if (running != null) {
            header("Saving")
            val c = card()
            row(c, running.area.name, "Keeps going if you leave this screen", icon = "⬇")
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16f), 0, px(16f), px(8f)) }
            bar = RouteProgressView(this, accent, withAlpha(ink, 0x2A), ink).also { col.addView(it, LinearLayout.LayoutParams(-1, px(34f))) }
            status = TextView(this).apply { textSize = 14f; setTextColor(muted) }.also { col.addView(it) }
            c.addView(col)
            pills(c, pill("Stop") { OfflineMaps.cancel() })
            showProgress(running)
        } else {
            header("Save an area")
            val c = card()
            val spots = listOfNotNull("here" to "Around me", Places.home.value?.let { "home" to "Home" }, Places.work.value?.let { "work" to "Work" })
            if (spots.none { it.first == center }) center = "here"
            pills(c, *spots.map { (key, label) -> pill(label, strong = key == center) { center = key; render(false) } }.toTypedArray())
            OfflineArea.SIZES_MI.forEach { mi ->
                divider(c)
                val (what, mb) = when (mi) { 5 -> "Your side of town" to 10; 10 -> "Most of a city" to 20; else -> "A whole metro area" to 45 }
                row(c, "${formatDistance(mi * 1609.344).replace(".0", "")} around", "$what  ·  up to about $mb MB", icon = "⬇") { save(mi) }
            }
        }

        header("Saved")
        val s = card()
        val areas = OfflineMaps.areas.value
        if (areas.isEmpty()) row(s, "Nothing saved yet", "Use Wi-Fi if you're watching your data", icon = "🗺")
        val fmt = SimpleDateFormat("MMM d", Locale.US)
        areas.forEachIndexed { i, a ->
            if (i > 0) divider(s)
            row(s, a.name, "${formatDistance(a.radiusM).replace(".0", "")} around  ·  ${mb(a.bytes)}  ·  " +
                if (a.complete) "saved ${fmt.format(Date(a.savedAt))}" else "not finished", icon = if (a.complete) "✓" else "…")
            if (running == null) pills(s,
                if (a.complete) pill("Update") { start(a, fresh = true) } else pill("Finish", strong = true) { start(a, fresh = false) },
                pill(if (confirmDelete == a.id) "Tap again to delete" else "Delete") {
                    if (confirmDelete != a.id) { confirmDelete = a.id; render(false) }
                    else { confirmDelete = null; lifecycleScope.launch { OfflineMaps.delete(a); banner("Deleted") } }
                },
            )
        }

        header("Good to know")
        val g = card()
        row(g, "Works with no signal", "Streets, names and places, in every theme. A route you've started keeps going.", icon = "✓")
        divider(g)
        row(g, "Still needs a connection", "Finding places, new routes and reroutes, traffic and weather.", icon = "✕")
    }

    private fun mb(bytes: Long) = if (bytes < 1_000_000) "<1 MB" else "${Math.round(bytes / 1e6)} MB"

    private fun showProgress(p: OfflineMaps.Progress) {
        val f = if (p.total == 0) 0f else p.done / p.total.toFloat()
        bar?.setProgress(f, 0, animate = false)
        status?.text = "${(f * 100).toInt()}%  ·  ${mb(p.bytes)}"
    }

    private fun save(mi: Int) {
        val at: Point? = when (center) {
            "home" -> Places.home.value?.point
            "work" -> Places.work.value?.point
            else -> NavState.location.value?.let { Point.fromLngLat(it.longitude, it.latitude) }
        }
        if (at == null) { banner("Waiting for GPS. Open the map for a moment, then try again"); return }
        lifecycleScope.launch {
            val name = when (center) {
                "home" -> "Home"
                "work" -> "Work"
                // "123 Main St, Dallas" -> "Dallas"
                else -> runCatching { SearchClient.reverse(at) }.getOrNull()?.split(",")?.map { it.trim() }?.getOrNull(1)
                    ?.takeIf { n -> n.isNotBlank() && n.none { it.isDigit() } } ?: "Around here"
            }
            // Saving the same spot and size again replaces the old one.
            val radius = mi * 1609.344
            val same = OfflineMaps.areas.value.firstOrNull { it.radiusM == radius && SearchClient.distance(Point.fromLngLat(it.lon, it.lat), at) < 500 }
            start(same ?: OfflineArea(System.currentTimeMillis(), name, at.latitude(), at.longitude(), radius), fresh = same?.complete == true)
        }
    }

    private fun start(a: OfflineArea, fresh: Boolean) {
        confirmDelete = null
        OfflineMaps.download(this, a, fresh)
    }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { OfflineMaps.progress.distinctUntilChangedBy { it?.area?.id }.collect { render(false) } }
                launch { OfflineMaps.progress.collect { p -> p?.let { showProgress(it) } } }
                launch { OfflineMaps.areas.collect { render(false) } }
                launch { OfflineMaps.message.collect { m -> if (m != null) { banner(m); OfflineMaps.messageShown() } } }
            }
        }
    }
}
