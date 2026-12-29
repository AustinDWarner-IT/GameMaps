package dev.austin.gamemaps.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.austin.gamemaps.MainActivity
import dev.austin.gamemaps.nav.Commute
import dev.austin.gamemaps.nav.Favorites
import dev.austin.gamemaps.nav.Place
import dev.austin.gamemaps.nav.PlanStop
import dev.austin.gamemaps.nav.Places
import dev.austin.gamemaps.nav.RouteClient
import dev.austin.gamemaps.nav.SearchClient
import dev.austin.gamemaps.nav.TimeLeft
import dev.austin.gamemaps.nav.TripPlan
import dev.austin.gamemaps.nav.TripPlan.Companion.MIN
import dev.austin.gamemaps.nav.TripPlans
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar

/** Trip planner: stops, how long at each, when you need to be there → when to leave. */
class TripPlannerActivity : PlacePickerScreen() {
    override val screenTitle get() = if (editing) (if (id == 0L) "New trip" else "Edit trip") else "Trip planner"
    override val screenSubtitle get() = if (editing) null else "When to leave, with stops on the way"

    // The trip being put together.
    private var editing = false
    private var id = 0L
    private var from: Place? = null
    private var to: Place? = null
    private val stops = ArrayList<PlanStop>()
    private var arriveBy = 0L
    private var spare = 10

    /** The last answer, and what's going on when there isn't one. */
    private var result: TripPlan? = null
    private var status: String? = null
    private var checkJob: Job? = null
    private var confirmDelete = 0L

    private val askNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) banner("Saved, but notifications are off, so there won't be a reminder")
    }

    override fun build() {
        picker?.let { (title, onPick) -> searchCard(title, quick(), onPick); return }
        if (editing) edit() else list()
    }

    private fun quick(): List<Pair<String, Place>> {
        val fixed = listOfNotNull(Places.home.value?.let { "⌂" to it.copy(name = "Home", address = it.address.ifBlank { it.name }) },
            Places.work.value?.let { "◆" to it.copy(name = "Work", address = it.address.ifBlank { it.name }) })
        return fixed + Favorites.list.value.take(4).map { "★" to it } + Places.recentsFor(null, Favorites.list.value + fixed.map { it.second }).take(4).map { "↺" to it }
    }

    // --- Your trips ---

    private fun list() {
        val now = System.currentTimeMillis()
        val plans = TripPlans.list.value
        if (plans.isNotEmpty()) header("Planned")
        plans.forEach { p ->
            val c = card()
            val leave = p.leaveBy
            row(c, p.to.name, listOfNotNull("Be there ${TripPlans.day(p.arriveBy)}", p.stopsText, "from ${p.from.name}").joinToString("  ·  "),
                icon = if (p.started) "✓" else "🗓") { open(p) }
            big(c, when {
                p.started -> "On your way"
                leave == null -> "Checking the drive…"
                now > leave + MIN -> "Leave now"
                else -> "Leave by ${TripPlans.day(leave)}"
            })
            pills(c, pill("Start", strong = true) { start(p) }, pill("Edit") { open(p) },
                pill(if (confirmDelete == p.id) "Tap again to delete" else "Delete") {
                    if (confirmDelete != p.id) confirmDelete = p.id else { confirmDelete = 0; TripPlans.delete(this, p); banner("Deleted") }
                    render(false)
                })
        }
        header(if (plans.isEmpty()) "Plan a trip" else "Another one")
        val n = card()
        row(n, "New trip", "Pick a place, a time, and any stops", icon = "+") { open(null) }
        header("Good to know")
        val g = card()
        row(g, "You'll get a reminder", "About an hour before, again if traffic means leaving sooner, and when it's time to go.", icon = "⏰")
        divider(g)
        if (RouteClient.hasTraffic) row(g, "Drive times expect traffic", "They use the usual traffic for that day and time.", icon = "✓")
        else row(g, "Drive times don't include traffic", "Add a TomTom key for that. Until then, leave some extra time.", icon = "!")
        divider(g)
        row(g, "Time at stops", "It counts toward when to leave. The arrival time on the map is driving only.", icon = "ⓘ")
    }

    private fun big(into: LinearLayout, s: String) = into.addView(TextView(this).apply {
        text = s; textSize = 24f; typeface = bold; setTextColor(accent)
        setPadding(px(16f), 0, px(16f), px(10f))
    })

    private fun open(p: TripPlan?) {
        confirmDelete = 0
        editing = true; id = p?.id ?: 0
        stops.clear(); p?.stops?.let(stops::addAll)
        to = p?.to; spare = p?.spareMin ?: 10
        from = p?.from ?: Places.home.value?.copy(name = "Home")
        // Two hours from now, on the quarter hour.
        arriveBy = p?.arriveBy ?: ((System.currentTimeMillis() + 120 * MIN) / (15 * MIN) + 1) * 15 * MIN
        result = p?.takeIf { it.timed }; status = null
        if (p == null) openPicker("Where to?") { to = it; changed() } else { render(false); changed() }
        if (from == null) useHere()
    }

    /** Start from where you are now, by its street address. */
    private fun useHere() {
        val at = here() ?: return
        from = Place("Where you are now", "", at, null)
        lifecycleScope.launch {
            val name = runCatching { SearchClient.reverse(at) }.getOrNull()?.substringBefore(",")?.ifBlank { null } ?: return@launch
            if (from?.point == at) { from = Place(name, "", at, null); if (picker == null) render(false) }
        }
    }

    private fun start(p: TripPlan) {
        startActivity(Intent(this, MainActivity::class.java).setAction(Commute.ACTION_GO).putExtra(TripPlans.EXTRA_PLAN, p.id)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    // --- Putting one together ---

    private fun edit() {
        header("When to leave")
        val a = card()
        val r = result
        val leave = r?.leaveBy
        val now = System.currentTimeMillis()
        if (r != null && leave != null) {
            val late = now > leave + spare * MIN
            big(a.also { it.setPadding(px(4f), px(12f), px(4f), px(4f)) }, if (late) "Leave now" else "Leave by ${TripPlans.day(leave)}")
            val go = if (late) now else leave
            line(a, TripPlans.time(go), "Leave ${r.from.name}")
            r.arrivals(go).forEachIndexed { i, at ->
                val s = r.stops.getOrNull(i)
                if (s != null) line(a, TripPlans.time(at), s.place.name + if (s.stayMin > 0) "  ·  ${stay(s.stayMin)} there" else "")
                else line(a, TripPlans.time(at), r.to.name)
            }
            if (late) line(a, "", "Too late to be there by ${TripPlans.time(r.arriveBy)}")
            line(a, "", "${TimeLeft.format(Math.ceil(r.driveS / 60).toInt())} driving" + if (RouteClient.hasTraffic) ", with usual traffic" else ", not counting traffic")
        } else row(a, status ?: "Pick where you're going", if (status == null) "Then you'll see when to leave" else null, icon = "⏰")

        header("Trip")
        val c = card()
        row(c, from?.name ?: "Where from?", "Start", icon = "○") { openPicker("Start from") { from = it; changed() } }
        pills(c, pill("Where I am now") { useHere(); if (from == null) banner("Waiting for GPS"); render(false); changed() })
        stops.forEachIndexed { i, s ->
            divider(c)
            row(c, s.place.name, s.place.address.ifBlank { "Stop ${i + 1}" }, icon = "●")
            pills(c, *listOfNotNull(
                pill(if (s.stayMin == 0) "Just passing" else "${stay(s.stayMin)} there") {
                    stops[i] = s.copy(stayMin = STAYS[(STAYS.indexOf(s.stayMin) + 1) % STAYS.size]); render(false); changed()
                },
                if (i > 0) pill("↑ Earlier") { stops.add(i - 1, stops.removeAt(i)); render(false); changed() } else null,
                pill("Remove") { stops.removeAt(i); render(false); changed() },
            ).toTypedArray())
        }
        divider(c)
        if (stops.size < TripPlans.MAX_STOPS) {
            row(c, "Add a stop", icon = "+") { openPicker("Stop at") { stops += PlanStop(it, 10); changed() } }
            divider(c)
        }
        row(c, to?.name ?: "Where to?", to?.address?.ifBlank { null } ?: "Destination", icon = "◎") { openPicker("Where to?") { to = it; changed() } }

        header("Be there by")
        val t = card()
        val cal = Calendar.getInstance().apply { timeInMillis = arriveBy }
        row(t, "Day", trailing = chip(android.text.format.DateFormat.format("EEE, MMM d", cal).toString()), icon = "🗓") {
            DatePickerDialog(this, { _, y, m, d -> cal.set(y, m, d); arriveBy = cal.timeInMillis; render(false); changed() },
                cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).apply { datePicker.minDate = System.currentTimeMillis() - 1000 }.show()
        }
        divider(t)
        row(t, "Time", trailing = chip(TripPlans.time(arriveBy)), icon = "⏰") {
            TimePickerDialog(this, { _, h, m ->
                cal.set(Calendar.HOUR_OF_DAY, h); cal.set(Calendar.MINUTE, m); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
                arriveBy = cal.timeInMillis; render(false); changed()
            }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), false).show()
        }
        divider(t)
        row(t, "Extra time", "In case something slows you down", icon = "+")
        pills(t, *listOf(0, 10, 20, 30).map { m -> pill(if (m == 0) "None" else "$m min", strong = m == spare) { spare = m; render(false); changed() } }.toTypedArray())

        val b = card()
        b.setPadding(px(4f), px(12f), px(4f), px(4f))
        pills(b, pill("Save & remind me", strong = true) { save() }, pill("Cancel") { close() })
    }

    private fun stay(m: Int) = TimeLeft.format(m)

    private fun chip(s: String) = TextView(this).apply {
        text = s; textSize = 17f; typeface = bold; setTextColor(accent); setPadding(px(12f), px(6f), px(12f), px(6f))
        background = GradientDrawable().apply { setColor(withAlpha(accent, 0x1A)); cornerRadius = 18 * dp }
    }

    private fun line(into: LinearLayout, left: String, right: String) {
        val l = LinearLayout(this).apply { setPadding(px(16f), px(3f), px(16f), px(3f)) }
        l.addView(TextView(this).apply { text = left; textSize = 15f; typeface = bold; setTextColor(ink) }, LinearLayout.LayoutParams(px(86f), -2))
        l.addView(TextView(this).apply { text = right; textSize = 15f; typeface = plain; setTextColor(if (left.isEmpty()) muted else ink) }, LinearLayout.LayoutParams(0, -2, 1f))
        into.addView(l)
    }

    private fun draft(): TripPlan? {
        val f = from ?: return null; val t = to ?: return null
        return TripPlan(if (id == 0L) System.currentTimeMillis() else id, f, stops.toList(), t, arriveBy, spare)
    }

    /** Something about the trip changed: work the times out again once you've stopped tapping. */
    private fun changed() {
        checkJob?.cancel()
        val p = draft()
        // Same places: the old drive times still hold until fresh ones come in.
        val old = result
        result = if (p != null && old != null && old.points == p.points) p.copy(legsS = old.legsS) else null
        status = when { to == null -> null; from == null -> "Pick where you're starting from"; else -> "Checking the drive…" }
        if (picker == null) render(false)
        if (p == null) return
        checkJob = lifecycleScope.launch {
            delay(500)
            val fresh = try { TripPlans.check(p) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { null }
            if (fresh != null) result = fresh else if (result == null) status = "Couldn't check the drive. Are you online?"
            if (picker == null) render(false)
        }
    }

    private fun save() {
        val p = draft() ?: run { banner(if (to == null) "Pick where you're going" else "Pick where you're starting from"); return }
        val ready = result?.takeIf { it.points == p.points }?.let { p.copy(legsS = it.legsS, checkedAt = it.checkedAt) } ?: p
        if (p.arriveBy < System.currentTimeMillis()) { banner("That time has already passed"); return }
        TripPlans.save(this, ready)
        close()
        banner(ready.leaveBy?.let { "Saved. Leave by ${TripPlans.day(it)}" } ?: "Saved")
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            askNotify.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun close() { checkJob?.cancel(); editing = false; picker = null; render(false) }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (picker != null) { picker = null; if (to == null && id == 0L) close() else render(false) } else if (editing) close() else finish()
            }
        })
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { TripPlans.list.collect { if (!editing) render(false) } }
        }
    }

    private companion object { val STAYS = listOf(0, 5, 10, 15, 30, 45, 60, 90, 120) }
}
