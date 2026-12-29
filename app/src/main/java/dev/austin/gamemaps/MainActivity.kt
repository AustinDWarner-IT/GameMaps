package dev.austin.gamemaps

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import android.graphics.Color
import android.text.Editable
import android.text.TextWatcher
import android.widget.LinearLayout
import dev.austin.gamemaps.nav.Favorites
import dev.austin.gamemaps.nav.Places
import dev.austin.gamemaps.map.LanesView
import dev.austin.gamemaps.map.SpeedView
import dev.austin.gamemaps.nav.Place
import dev.austin.gamemaps.nav.SearchClient
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import org.maplibre.geojson.Point
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import dev.austin.gamemaps.map.Compass
import dev.austin.gamemaps.map.CompassView
import dev.austin.gamemaps.map.MapOverlayView
import dev.austin.gamemaps.map.MapStyler
import dev.austin.gamemaps.map.MapTheme
import dev.austin.gamemaps.nav.LocationService
import dev.austin.gamemaps.nav.NavState
import dev.austin.gamemaps.nav.formatDistance
import dev.austin.gamemaps.settings.Settings
import dev.austin.gamemaps.settings.SettingsActivity
import dev.austin.gamemaps.settings.padForSystemBars
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

class MainActivity : ComponentActivity() {
    private lateinit var mapView: MapView
    /** Player marker drawn over the map, and the per-frame camera/marker/trail driver. */
    private lateinit var marker: dev.austin.gamemaps.map.VehicleMarkerView
    /** Live clouds / rain / snow on themes with live weather (Nordic). */
    private lateinit var weatherView: dev.austin.gamemaps.weather.WeatherOverlayView
    private var driver: dev.austin.gamemaps.map.MapDriver? = null
    /** Turn-by-turn card shown instead of a second map while Android Auto is connected. */
    private lateinit var companion: dev.austin.gamemaps.ui.CarCompanionView
    private var map: MapLibreMap? = null
    private var style: Style? = null
    private var locationAcquired = false

    /** System speech-to-text (Google's recognizer); no mic permission needed by us. */
    private val voiceLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            val text = res.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (res.resultCode == RESULT_OK && !text.isNullOrBlank()) onVoice(text)
        }

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
            if (res[Manifest.permission.ACCESS_FINE_LOCATION] == true) startLocation()
            else Toast.makeText(this, "Location permission is required", Toast.LENGTH_LONG).show()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // Map runs edge-to-edge under the system bars; only the HUD is inset.
        padForSystemBars(findViewById(R.id.hud))

        mapView = MapView(this)
        findViewById<FrameLayout>(R.id.map_container).addView(mapView)
        // Marker above the map and its theme texture (so no layer can hide it), below the HUD.
        marker = dev.austin.gamemaps.map.VehicleMarkerView(this).apply {
            setLook(MapTheme.current, dev.austin.gamemaps.map.Vehicle.current)
        }
        val root = findViewById<FrameLayout>(R.id.root)
        root.addView(marker, root.indexOfChild(findViewById(R.id.map_overlay)) + 1,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        // Weather sits over the theme texture, under the vehicle marker.
        weatherView = dev.austin.gamemaps.weather.WeatherOverlayView(this)
        root.addView(weatherView, root.indexOfChild(findViewById(R.id.map_overlay)) + 1,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        companion = dev.austin.gamemaps.ui.CarCompanionView(this, onEnd = { endRoute() }, onShowMap = { companionDismissed = true; showCompanion(false) })
        root.addView(companion, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        companion.visibility = View.GONE
        mapView.onCreate(savedInstanceState)
        mapView.getMapAsync { m ->
            map = m
            weatherView.map = m
            m.addOnCameraMoveListener { weatherView.invalidate() }
            driver = dev.austin.gamemaps.map.MapDriver(m, marker, padding = { camPadding() }, following = { following })
                .also { if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) it.start() }
            // Any pan/zoom/fling by your finger pauses follow mode until Re-center.
            m.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                    setFollowing(false)
                    mapView.removeCallbacks(autoRecenter)
                }
            }
            // While navigating, snap back to your arrow a few seconds after you stop looking around.
            m.addOnCameraIdleListener {
                mapView.removeCallbacks(autoRecenter)
                if (!following && NavState.route.value != null && NavState.preview.value == null) {
                    mapView.postDelayed(autoRecenter, 12_000)
                }
            }
            // Tap a place icon to see what it is; tap empty map to dismiss.
            m.addOnMapClickListener { latLng -> onMapTap(m, latLng) }
            loadStyle()
        }
        findViewById<TextView>(R.id.save_dest).setOnClickListener { v ->
            val p = currentPlace ?: return@setOnClickListener
            val on = Favorites.toggle(p)
            refreshSaveStar()
            v.scaleX = 0.6f; v.scaleY = 0.6f
            v.animate().scaleX(1f).scaleY(1f).setDuration(320)
                .setInterpolator(android.view.animation.OvershootInterpolator(4f)).start()
            banner(if (on) "Saved ${p.name}" else "Removed ${p.name}")
        }
        val recenter = findViewById<View>(R.id.recenter)
        recenter.setOnClickListener { setFollowing(true) }
        HudAnim.pressable(recenter)

        val search = findViewById<EditText>(R.id.search)
        val go = findViewById<Button>(R.id.go)
        val instruction = findViewById<TextView>(R.id.instruction)
        val distance = findViewById<TextView>(R.id.distance)
        val turnCard = findViewById<View>(R.id.turn_card)
        val clear = findViewById<Button>(R.id.clear)
        val faster = findViewById<Button>(R.id.faster)

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: Editable?) {
                if (!settingText) onQueryChanged(e?.toString().orEmpty())
            }
        })
        search.setOnFocusChangeListener { _, has ->
            if (has) NavState.cancelPreview()
            if (!has) { closePanel(); if (pickingFor != null && shownPlaces.isEmpty()) stopPicking() }
            else if (search.text.isNullOrBlank()) {
                if (touchX >= 0) panelOrigin = originOf(findViewById(R.id.search_bar)).apply { x = touchX + findViewById<View>(R.id.search_bar).left }
                showPlacesPanel()
            }
        }
        search.setOnClickListener { if (search.text.isNullOrBlank()) showPlacesPanel() }

        fun submit() {
            val q = search.text.toString().trim()
            if (q.isEmpty()) return
            // Enter/GO takes the top suggestion when there is one.
            shownPlaces.firstOrNull()?.let { pick(it); return }
            if (pickingFor != null) { banner("Pick an address from the list"); return }
            getSystemService(InputMethodManager::class.java)
                .hideSoftInputFromWindow(search.windowToken, 0)
            lifecycleScope.launch {
                try {
                    currentPlace = null
                    if (Settings.routePreview.value) NavState.previewTo(q) else NavState.navigateTo(q)
                } catch (e: Exception) {
                    banner(e.message ?: "Routing failed")
                }
            }
        }
        go.setOnClickListener { submit() }
        search.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_GO) { submit(); true } else false
        }
        clear.setOnClickListener { endRoute() }
        findViewById<View>(R.id.cancel).setOnClickListener { endRoute() }
        findViewById<View>(R.id.banner).setOnClickListener { undoEndRoute() }
        faster.setOnClickListener {
            faster.isEnabled = false
            faster.text = "Checking…"
            val pulse = HudAnim.pulse(faster)
            lifecycleScope.launch {
                try {
                    NavState.checkFaster() // result comes back as a banner + voice via NavState.alerts
                } catch (e: Exception) {
                    banner(e.message ?: "Couldn't check routes")
                } finally {
                    pulse.cancel(); faster.alpha = 1f
                    faster.isEnabled = true
                    faster.text = "Faster?"
                }
            }
        }
        val addStopBtn = findViewById<Button>(R.id.add_stop)
        addStopBtn.setOnClickListener {
            panelOrigin = originOf(addStopBtn)
            alongCategory = null; alongResults = emptyList()
            showStopPanel()
        }
        HudAnim.pressable(go, clear, faster, addStopBtn, findViewById(R.id.options), findViewById(R.id.cancel))
        findViewById<Button>(R.id.options).setOnClickListener { showMenu(it) }
        // Tap the ETA line on the turn card for the ride dashboard.
        distance.setOnClickListener { openFrom(it, dev.austin.gamemaps.ui.DashboardActivity::class.java) }
        setupSearchExpand(search)
        applyOrientation()
        onBackPressedDispatcher.addCallback(this, routeBack)
        onBackPressedDispatcher.addCallback(this, previewBack)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    NavState.location.collect {
                        updateCompass()
                        refreshSpeed()
                    }
                }
                launch { NavState.speedLimitKmh.collect { refreshSpeed() } }
                launch { Settings.speedometer.flow.collect { refreshSpeed() } }
                launch {
                    val lanes = findViewById<LanesView>(R.id.lanes)
                    NavState.lanes.collect { l ->
                        if (l != null) lanes.setLanes(l)
                        HudAnim.setShown(lanes, l != null, dy = -8f)
                    }
                }
                launch {
                    // New trip: the line draws itself out and the camera swoops down behind you.
                    NavState.tripStarted.collect { r ->
                        val s = style; val m = map
                        if (s == null || m == null) return@collect
                        MapStyler.revealRoute(s, r)
                        MapStyler.playIntro(m)
                        setFollowing(true)
                    }
                }
                launch {
                    // Construction, closures, crashes on the road ahead.
                    NavState.incidents.collect { list -> style?.let { MapStyler.updateIncidents(it, list) } }
                }
                launch { NavState.signals.collect { list -> style?.let { MapStyler.updateSignals(it, list) } } }
                launch { NavState.cameras.collect { list -> style?.let { MapStyler.updateCameras(it, list) } } }
                launch { NavState.weather.collect { list -> style?.let { MapStyler.updateWeather(it, list) } } }
                launch {
                    // Stop reached/added: refresh markers (route may be unchanged).
                    NavState.stops.collect { style?.let { s -> MapStyler.updateRoute(s, NavState.route.value) } }
                }
                launch {
                    NavState.route.collect { r ->
                        if (r != null && r !== shownRoute && NavState.preview.value == null) setFollowing(true) // new route: snap back to you
                        if (r == null) currentPlace = null
                        refreshSaveStar()
                        shownRoute = r
                        style?.let { MapStyler.updateRoute(it, r) }
                        // Route buttons pop in one after another (and leave in reverse).
                        HudAnim.setShown(clear, r != null, dy = 14f, delay = if (r != null) 60 else 0)
                        // On foot (walking back to the car) there's no traffic to beat and no stops.
                        val driving = r != null && !NavState.walking
                        HudAnim.setShown(faster, driving, dy = 14f, delay = if (r != null) 120 else 40)
                        HudAnim.setShown(addStopBtn, driving, dy = 14f, delay = if (r != null) 180 else 80)
                        routeBack.isEnabled = r != null
                        if (r == null && alongCategory != null) { alongCategory = null; closePanel() }
                        updateCompass()
                    }
                }
                launch {
                    // Parked car: marker on the map, and keep its card fresh (address arrives late).
                    dev.austin.gamemaps.nav.Parking.spot.collect { spot ->
                        style?.let { MapStyler.updateParked(it) }
                        if (parkedOpen) { if (spot != null) showParkedCard(animate = false) else closePanel() }
                    }
                }
                launch {
                    NavState.preview.collect { p ->
                        previewBack.isEnabled = p != null
                        style?.let { MapStyler.updateRoute(it, NavState.route.value) }
                        if (p != null) {
                            val fresh = p.place !== previewFor
                            previewFor = p.place
                            if (fresh) mapView.removeCallbacks(autoRecenter)
                            showRoutePreview(p, animate = fresh)
                        } else if (previewFor != null) {
                            previewFor = null
                            closePanel()
                            setFollowing(true)
                        }
                    }
                }
                launch {
                    // Map theme picked in Options: reload the style if it changed.
                    Settings.theme.flow.collect {
                        if (map != null && MapTheme.current != loadedTheme) loadStyle()
                    }
                }
                launch {
                    NavState.guidance.collect {
                        if (it != null) HudAnim.swapText(instruction, it)
                        HudAnim.setShown(turnCard, it != null, dy = -16f)
                        HudAnim.fadeTo(findViewById(R.id.top_scrim), if (it != null || hasCompass()) 1f else 0f)
                    }
                }
                launch {
                    combine(NavState.distanceToNext, NavState.eta, Settings.metric.flow) { d, e, _ ->
                        listOfNotNull(d?.let(::formatDistance), e).joinToString("  ·  ")
                    }.collect { distance.text = it }  // ticks every fix; no animation
                }
                launch {
                    Settings.changed.collect {
                        style?.let { MapStyler.applySettings(it) }
                    }
                }
                launch {
                    combine(dev.austin.gamemaps.weather.Weather.now, Settings.changed) { w, _ -> w }.collect { w ->
                        weatherView.refresh()
                        findViewById<CompassView>(R.id.compass).setWeather(
                            if (dev.austin.gamemaps.weather.Weather.enabled) w?.chip(Settings.metric.value) else null)
                    }
                }
                launch {
                    dev.austin.gamemaps.weather.Clouds.mosaic.collect { style?.let { MapStyler.updateClouds(it) } }
                }
                launch {
                    Settings.vehicle.flow.collect { marker.setLook(MapTheme.current, dev.austin.gamemaps.map.Vehicle.current) }
                }
                launch {
                    // Off route: new route from the road you're on, in the direction you're going.
                    NavState.rerouting.collect { if (it) banner("Rerouting…") }
                }
                launch {
                    // Android Auto connected: next turn + ETA card instead of a second map.
                    dev.austin.gamemaps.nav.CarLink.connected.collect { on ->
                        if (!on) companionDismissed = false
                        showCompanion(on && !companionDismissed)
                    }
                }
                launch {
                    // A new route while connected brings the card back.
                    NavState.route.collect { r ->
                        if (r != null && dev.austin.gamemaps.nav.CarLink.connected.value) { companionDismissed = false; showCompanion(true) }
                    }
                }
                launch {
                    combine(Settings.keepScreenOn.flow, NavState.route) { on, r -> on && r != null }
                        .collect { keep ->
                            if (keep) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                }
                launch {
                    NavState.alerts.collect { banner(it) }
                }
                launch {
                    NavState.arrived.collect { trip ->
                        // Circle the destination while the arrival card is up.
                        val s = style; val m = map; val dest = NavState.route.value?.points?.lastOrNull()
                        if (s != null && m != null && dest != null && following) MapStyler.playArrival(m, dest)
                        showArrival(trip)
                    }
                }
            }
        }

        requestPermsOrStart()

        findViewById<View>(R.id.mic).setOnClickListener {
            val i = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT,
                    if (NavState.route.value != null) "Where to? Or \"add a stop for gas\"" else "Where to?")
            try { voiceLauncher.launch(i) } catch (_: android.content.ActivityNotFoundException) {
                banner("Voice typing isn't available on this phone")
            }
        }
        HudAnim.pressable(findViewById(R.id.mic))
        findViewById<View>(R.id.arrival).setOnClickListener { dismissArrival() }

        handleExternal(intent)
        replayFromIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleExternal(intent)
        replayFromIntent(intent)
    }

    /** An address/place handed over by another app (Contacts, Messages, a share, a geo: link). */
    private fun handleExternal(intent: Intent?) {
        // "Start trip" on a planned trip's reminder or in the planner.
        if (intent?.action == dev.austin.gamemaps.nav.Commute.ACTION_GO && intent.hasExtra(dev.austin.gamemaps.nav.TripPlans.EXTRA_PLAN)) {
            val plan = dev.austin.gamemaps.nav.TripPlans.get(intent.getLongExtra(dev.austin.gamemaps.nav.TripPlans.EXTRA_PLAN, 0))
            intent.action = null
            if (plan == null) banner("That trip was deleted")
            else lifecycleScope.launch {
                if (NavState.awaitFix() == null) { banner("Waiting for GPS…"); return@launch }
                try {
                    currentPlace = null
                    dev.austin.gamemaps.nav.TripPlans.start(applicationContext, plan)
                    banner("Heading to ${plan.to.name}")
                } catch (e: Exception) { banner(e.message ?: "Couldn't start the trip") }
            }
            return
        }
        // Tapped a commute heads-up: show the routes to Work / Home.
        if (intent?.action == dev.austin.gamemaps.nav.Commute.ACTION_GO) {
            val place = if (intent.getStringExtra(dev.austin.gamemaps.nav.Commute.EXTRA_PLACE) == "home") Places.home.value else Places.work.value
            intent.action = null
            if (place != null) lifecycleScope.launch {
                if (NavState.awaitFix() == null) { banner("Waiting for GPS…"); return@launch }
                pick(place, setTarget = false)
            }
            return
        }
        val target = dev.austin.gamemaps.nav.ExternalNav.parse(intent) ?: return
        intent?.action = null; intent?.data = null // don't re-run on rotation/recreate
        banner("Finding it…")
        lifecycleScope.launch {
            try {
                val name = dev.austin.gamemaps.nav.ExternalNav.go(target)
                currentPlace = null
                banner("Heading to $name")
            } catch (e: Exception) {
                banner(e.message ?: "Couldn't find that place")
            }
        }
    }

    // --- Voice commands ---

    private fun onVoice(raw: String) {
        val routing = NavState.route.value != null
        fun goSaved(p: Place?, key: String) {
            if (p != null) pick(p, setTarget = false) else { banner("Set your $key first"); startPicking(key) }
        }
        when (val c = dev.austin.gamemaps.nav.VoiceCommand.parse(raw, routing)) {
            dev.austin.gamemaps.nav.VoiceCommand.Home -> goSaved(Places.home.value, "home")
            dev.austin.gamemaps.nav.VoiceCommand.Work -> goSaved(Places.work.value, "work")
            dev.austin.gamemaps.nav.VoiceCommand.EndRoute -> { NavState.clear(); banner("Route ended") }
            dev.austin.gamemaps.nav.VoiceCommand.Faster -> findViewById<Button>(R.id.faster).takeIf { routing }?.performClick()
            is dev.austin.gamemaps.nav.VoiceCommand.AddStop ->
                if (c.category != null) { alongCategory = null; showStopPanel(); searchAlong(c.category) }
                else searchFor(c.query.orEmpty())
            is dev.austin.gamemaps.nav.VoiceCommand.Search -> searchFor(c.query)
        }
    }

    /** Put spoken words in the search bar so the usual as-you-type results appear. */
    private fun searchFor(q: String) {
        val search = findViewById<EditText>(R.id.search)
        search.requestFocus()
        search.setText(q.trim())
        search.setSelection(search.text.length)
    }

    // --- Arrival card ---

    private val dismissArrivalRunnable = Runnable {
        dismissArrival()
        // Parked, phone showing the map and nothing else going on: play the drive back.
        val drive = dev.austin.gamemaps.nav.Replays.latest
        if (Settings.tripReplay.value && drive != null && System.currentTimeMillis() - drive.endedAt < 30_000 &&
            following && !panelOpen && !NavState.moving.value && companion.visibility != View.VISIBLE &&
            NavState.route.value == null && NavState.preview.value == null &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        ) startReplay(drive)
    }

    // --- Trip replay ---

    private var replay: dev.austin.gamemaps.map.ReplayPlayer? = null
    private var openingReplay = false

    /** Pull back over a finished drive and play it: the line draws out colored by speed, top speed marked. */
    private fun startReplay(r: dev.austin.gamemaps.nav.Replay) {
        val s = style; val m = map
        if (s == null || m == null || !s.isFullyLoaded || NavState.route.value != null || NavState.preview.value != null) {
            banner(if (NavState.route.value != null) "End the route to watch a drive" else "The map is still loading")
            return
        }
        endReplay(follow = false)
        val unit = if (Settings.metric.value) "km/h" else "mph"
        val top = r.top?.let { "${dev.austin.gamemaps.nav.displaySpeed(it.speedMs)} $unit" }
        val player = dev.austin.gamemaps.map.ReplayPlayer(s, r, MapTheme.current, top)
        replay = player
        companionDismissed = true; showCompanion(false)
        driver?.hold(0)
        following = false
        HudAnim.setShown(findViewById(R.id.recenter), false, dy = 12f) // the panel's X brings you back
        mapView.removeCallbacks(autoRecenter)
        val mins = (r.durationMs / 60_000).toInt().coerceAtLeast(1)
        openingReplay = true
        panelOrigin = null
        showPanel(listOfNotNull(
            Item.Header((r.destination?.let { "THE DRIVE TO $it" } ?: "YOUR DRIVE").uppercase(), onClose = { endReplay() }),
            Item.Hint(listOfNotNull(
                if (mins < 60) "$mins min" else "${mins / 60} h ${mins % 60} min",
                formatDistance(r.distanceM), top?.let { "top $it" },
            ).joinToString("  ·  ") + "\nBlue is slow, red is your fastest"),
            Item.Action("↻  PLAY AGAIN") { player.play {} },
        ))
        openingReplay = false
        findViewById<View>(R.id.bottom_controls).post {
            if (replay !== player) return@post
            frame(r.points.map { it.point })
            player.play {}
        }
    }

    private fun endReplay(follow: Boolean = true) {
        val p = replay ?: return
        replay = null
        runCatching { p.stop() }
        if (follow) { closePanel(); if (NavState.preview.value == null) setFollowing(true) }
    }

    /** Opened from Menu › Ride: play the drive that was tapped, once the map is up. */
    private fun replayFromIntent(intent: Intent?) {
        val at = intent?.getLongExtra(EXTRA_REPLAY, 0L)?.takeIf { it != 0L } ?: return
        intent.removeExtra(EXTRA_REPLAY)
        lifecycleScope.launch {
            val r = dev.austin.gamemaps.nav.Replays.load(at)
            var waited = 0
            while (style?.isFullyLoaded != true && waited < 10_000) { kotlinx.coroutines.delay(100); waited += 100 }
            if (r == null) banner("That drive wasn't saved") else startReplay(r)
        }
    }

    private fun showArrival(trip: dev.austin.gamemaps.nav.TripSummary) {
        val theme = MapTheme.current
        val h = theme.hud
        val dp = resources.displayMetrics.density
        fun withAlpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)
        val face = Typeface.create(if (h.serif) Typeface.SERIF else Typeface.SANS_SERIF, Typeface.BOLD)
        val plain = Typeface.create(if (h.serif) Typeface.SERIF else Typeface.SANS_SERIF, Typeface.NORMAL)
        val shadow = if (Color.luminance(h.text) > 0.5f) 0xE6000000.toInt() else 0xE6F3E7C9.toInt()
        val card = findViewById<View>(R.id.arrival)
        // A band that fades out at the edges, like the banner.
        card.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0, withAlpha(h.card, 0xF0), withAlpha(h.card, 0xF0), 0),
        )
        val title = findViewById<TextView>(R.id.arrival_title)
        title.text = theme.arrivalTitle
        title.typeface = face; title.setTextColor(theme.accent); title.letterSpacing = maxOf(h.letterSpacing, 0.06f)
        title.setShadowLayer(10 * dp, 0f, 2 * dp, shadow)
        findViewById<View>(R.id.arrival_line).background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0, theme.accent, 0),
        )
        findViewById<TextView>(R.id.arrival_name).apply {
            text = "Arrived at " + (trip.destination ?: "your destination")
            visibility = View.VISIBLE
            typeface = face; setTextColor(h.text); setShadowLayer(6 * dp, 0f, 1 * dp, shadow)
        }
        val mins = (trip.durationMs / 60_000).toInt()
        val dur = if (mins >= 60) "${mins / 60} H ${"%02d".format(mins % 60)} MIN" else "${mins.coerceAtLeast(1)} MIN"
        val unit = if (Settings.metric.value) "KM/H" else "MPH"
        val avgMs = if (trip.durationMs > 0) trip.distanceM / (trip.durationMs / 1000.0) else 0.0
        findViewById<TextView>(R.id.arrival_stats).apply {
            text = listOf(dur, formatDistance(trip.distanceM).uppercase(),
                "TOP ${dev.austin.gamemaps.nav.displaySpeed(trip.topSpeedMs)} $unit",
                "AVG ${dev.austin.gamemaps.nav.displaySpeed(avgMs)} $unit").joinToString("   ·   ")
            typeface = face; setTextColor(h.text); letterSpacing = 0.05f; setShadowLayer(6 * dp, 0f, 1 * dp, shadow)
        }
        val st = dev.austin.gamemaps.nav.Stats
        findViewById<TextView>(R.id.arrival_total).apply {
            val cams = trip.cameras?.let { dev.austin.gamemaps.nav.Cameras.label(it).replace("No plate", "No mapped plate") + " passed\n" }.orEmpty()
            text = cams + "🅿 Parking spot saved\nAll-time   ·   ${formatDistance(st.meters)}   ·   ${st.trips} trip${if (st.trips == 1) "" else "s"}   ·   " +
                "top ${dev.austin.gamemaps.nav.displaySpeed(st.topSpeedMs)} ${unit.lowercase()}"
            typeface = plain; setTextColor(h.hint)
        }

        findViewById<TextView>(R.id.arrival_replay).apply {
            val drive = dev.austin.gamemaps.nav.Replays.latest?.takeIf { it.endedAt == trip.endedAt }
            visibility = if (drive == null) View.GONE else View.VISIBLE
            typeface = face; setTextColor(theme.accent)
            background = GradientDrawable().apply { cornerRadius = 24 * dp; setStroke((1.5f * dp).toInt(), theme.accent) }
            setOnClickListener { dismissArrival(); drive?.let { r -> startReplay(r) } }
        }
        // Entrance: band fades in, title punches in, the accent line sweeps open, stats follow.
        card.animate().cancel()
        card.bringToFront() // above the Android Auto guidance card too
        card.alpha = 0f; card.visibility = View.VISIBLE
        card.animate().alpha(1f).setDuration(300).start()
        title.scaleX = 1.5f; title.scaleY = 1.5f; title.alpha = 0f
        title.animate().scaleX(1f).scaleY(1f).alpha(1f).setStartDelay(120).setDuration(520)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.6f)).start()
        val line = findViewById<View>(R.id.arrival_line)
        line.scaleX = 0f
        line.animate().scaleX(1f).setStartDelay(380).setDuration(480)
            .setInterpolator(android.view.animation.DecelerateInterpolator(2f)).start()
        listOf(R.id.arrival_name, R.id.arrival_stats, R.id.arrival_total, R.id.arrival_replay).forEachIndexed { i, id ->
            val v = findViewById<View>(id)
            v.alpha = 0f; v.translationY = 12 * dp
            v.animate().alpha(1f).translationY(0f).setStartDelay(560L + i * 140).setDuration(360).start()
        }
        card.removeCallbacks(dismissArrivalRunnable)
        card.postDelayed(dismissArrivalRunnable, 15_000)
    }

    /** Fade the card away and end the finished route. */
    private fun dismissArrival() {
        val card = findViewById<View>(R.id.arrival)
        card.removeCallbacks(dismissArrivalRunnable)
        if (card.visibility != View.VISIBLE) return
        card.animate().cancel()
        card.animate().alpha(0f).setStartDelay(0).setDuration(350).withEndAction { card.visibility = View.GONE }.start()
        if (NavState.justArrived) NavState.finishArrival()
    }

    private var loadedTheme: MapTheme? = null

    /** True = camera follows you; false = you're panning/zooming around freely. */
    private var following = true
    private var shownRoute: dev.austin.gamemaps.nav.Route? = null

    private fun setFollowing(on: Boolean) {
        if (following == on) return
        following = on
        if (on) endReplay()
        HudAnim.setShown(findViewById(R.id.recenter), !on, dy = 12f)
        if (on) map?.let { MapStyler.resetCamera(it) }
    }

    private fun loadStyle() {
        val m = map ?: return
        val theme = MapTheme.current
        loadedTheme = theme
        endReplay()
        applyHud(theme)
        style = null
        // Fade a solid curtain over the map while the new theme loads, then lift it.
        val curtain = findViewById<View>(R.id.map_curtain)
        curtain.setBackgroundColor(theme.hud.card or 0xFF000000.toInt())
        curtain.animate().cancel()
        curtain.visibility = View.VISIBLE
        curtain.animate().alpha(1f).setStartDelay(0).setDuration(150).withEndAction(null).start()
        // Never leave the map covered if the style is slow or fails to load.
        curtain.postDelayed({
            if (curtain.visibility == View.VISIBLE) curtain.animate().alpha(0f).setDuration(400)
                .withEndAction { curtain.visibility = View.GONE }.start()
        }, 3000)
        marker.setLook(theme, dev.austin.gamemaps.map.Vehicle.current)
        MapStyler.load(this, m, theme) { s ->
            style = s
            driver?.style = s
            MapStyler.resetCamera(m)
            curtain.animate().cancel()
            curtain.animate().alpha(0f).setStartDelay(150).setDuration(500)
                .withEndAction { curtain.visibility = View.GONE }.start()
            MapStyler.updateRoute(s, NavState.route.value)
            MapStyler.updateIncidents(s, NavState.incidents.value)
            MapStyler.updateSignals(s, NavState.signals.value)
            MapStyler.updateCameras(s, NavState.cameras.value)
            MapStyler.updateWeather(s, NavState.weather.value)
        }
    }

    /** Skin the borderless HUD to match the map theme. */
    private fun applyHud(theme: MapTheme) {
        val h = theme.hud
        val dp = resources.displayMetrics.density
        fun withAlpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)
        val base = h.card

        // Dark clock and battery over the paper themes, light ones over the rest.
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars =
            android.graphics.Color.luminance(base or 0xFF000000.toInt()) > 0.5f

        findViewById<View>(R.id.top_scrim).background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(withAlpha(base, 0xF0), withAlpha(base, 0xB0), withAlpha(base, 0x40), 0),
        )
        findViewById<View>(R.id.bottom_scrim).background = GradientDrawable(
            GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(withAlpha(base, 0xF5), withAlpha(base, 0xC0), withAlpha(base, 0x50), 0),
        )
        HudAnim.fadeTo(findViewById(R.id.top_scrim),
            if (NavState.instruction.value != null || theme.compass != Compass.NONE) 1f else 0f)

        findViewById<View>(R.id.accent_bar).background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(theme.accent, withAlpha(theme.accent, 0x30)),
        ).apply { cornerRadius = 2 * dp }
        findViewById<View>(R.id.search_line).background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(theme.accent, withAlpha(theme.accent, 0x80), 0),
        )
        // Notification strip: fades out at both ends instead of a box.
        findViewById<TextView>(R.id.banner).background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(0, withAlpha(base, 0xE6), withAlpha(base, 0xE6), 0),
        )

        // Buttons: just text; a soft accent glow only while pressed.
        fun pressGlow() = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), GradientDrawable().apply {
                setColor(withAlpha(theme.accent, 0x38)); cornerRadius = 22 * dp
            })
            addState(intArrayOf(), ColorDrawable(0))
        }
        for (id in listOf(R.id.faster, R.id.clear, R.id.options, R.id.go, R.id.add_stop)) {
            findViewById<View>(id).background = pressGlow()
        }

        val face = Typeface.create(if (h.serif) Typeface.SERIF else Typeface.SANS_SERIF, Typeface.BOLD)
        // Dark halo behind light text, light halo behind dark (parchment) text.
        val lightText = Color.luminance(h.text) > 0.5f
        val shadow = if (lightText) 0xE6000000.toInt() else 0xE6F3E7C9.toInt()
        val accentIds = setOf(R.id.distance, R.id.faster, R.id.go, R.id.banner, R.id.add_stop)
        refreshSaveStar()
        for (id in listOf(R.id.instruction, R.id.distance, R.id.cancel, R.id.faster, R.id.clear, R.id.add_stop,
            R.id.options, R.id.go, R.id.search, R.id.banner)) {
            findViewById<TextView>(id).apply {
                typeface = face
                val isButton = this is android.widget.Button
                letterSpacing = if (isButton) minOf(h.letterSpacing, 0.04f) else h.letterSpacing
                if (isButton) maxLines = 1
                setTextColor(if (id in accentIds) theme.accent else h.text)
                setShadowLayer(6 * dp, 0f, 1 * dp, shadow)
            }
        }
        // Ending a route is always one obvious tap: a red pill in the button row and a red ✕ on the turn card.
        val danger = dangerColor(base)
        findViewById<TextView>(R.id.clear).apply {
            text = "✕  End"
            setTextColor(danger)
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), GradientDrawable().apply {
                    setColor(withAlpha(danger, 0x55)); cornerRadius = 22 * dp
                })
                addState(intArrayOf(), android.graphics.drawable.InsetDrawable(GradientDrawable().apply {
                    setColor(withAlpha(base, 0xC8)); cornerRadius = 22 * dp
                    setStroke((1.5f * dp).toInt(), withAlpha(danger, 0xCC))
                }, 0, (6 * dp).toInt(), 0, (6 * dp).toInt()))
            }
        }
        findViewById<TextView>(R.id.cancel).apply {
            setTextColor(danger)
            background = android.graphics.drawable.InsetDrawable(StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setColor(withAlpha(danger, 0x66))
                })
                addState(intArrayOf(), GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setColor(withAlpha(danger, 0x24))
                    setStroke((1.5f * dp).toInt(), withAlpha(danger, 0xB0))
                })
            }, (5 * dp).toInt())
        }
        findViewById<EditText>(R.id.search).setHintTextColor(h.hint)
        findViewById<android.widget.ImageView>(R.id.mic).setColorFilter(theme.accent)
        // Re-center floats over the open map, so it gets a soft pill to stay readable.
        findViewById<TextView>(R.id.recenter).apply {
            background = GradientDrawable().apply {
                setColor(withAlpha(base, 0xE0)); cornerRadius = 24 * dp
                setStroke((1.5f * dp).toInt(), withAlpha(theme.accent, 0xAA))
            }
            typeface = face
            letterSpacing = minOf(h.letterSpacing, 0.06f)
            setTextColor(theme.accent)
        }
        findViewById<MapOverlayView>(R.id.map_overlay).setTheme(theme)
        findViewById<SpeedView>(R.id.speed).setTheme(theme)
        findViewById<LanesView>(R.id.lanes).setTheme(theme)
        findViewById<CompassView>(R.id.compass).setTheme(theme)
        updateCompass()
    }

    // --- Bottom panel: search results, Home/Work/recents, add-a-stop ---------------------

    private var suggestJob: Job? = null
    private var shownPlaces: List<Place> = emptyList()
    private var settingText = false
    private var panelOpen = false

    /** Set while choosing a place for "home" or "work" instead of routing to it. */
    private var pickingFor: String? = null

    /** The place you're routing to (null when routed by typed text with no pick). */
    private var currentPlace: Place? = null

    private sealed class Item {
        class Header(val text: String, val onClose: (() -> Unit)? = null) : Item()
        class Hint(val text: String) : Item()
        class Chip(val label: String, val strong: Boolean = false, val onLong: (() -> Unit)? = null, val onTap: () -> Unit)
        class Chips(val chips: List<Chip>) : Item()
        /** One way to get there in the route preview. */
        class RouteChoice(val route: dev.austin.gamemaps.nav.Route, val selected: Boolean, val note: String?,
            val cameras: Int?, val onTap: () -> Unit) : Item()
        /** Full-width button (e.g. Start). */
        class Action(val label: String, val onTap: () -> Unit) : Item()
        class Row(
            val place: Place,
            val onTap: () -> Unit,
            val onLong: (() -> Unit)? = null,
            val stopChip: Boolean = false,
            val top: Boolean = false,
            val showStar: Boolean = true,
        ) : Item()
    }

    private fun here() = NavState.location.value?.let { Point.fromLngLat(it.longitude, it.latitude) }

    private fun onQueryChanged(q: String) {
        suggestJob?.cancel()
        if (q.trim().length < 2) {
            if (q.isBlank() && findViewById<EditText>(R.id.search).hasFocus()) showPlacesPanel()
            else closePanel()
            return
        }
        suggestJob = lifecycleScope.launch {
            delay(300) // wait for a pause in typing
            val places = try { SearchClient.suggest(q, here()) } catch (e: Exception) { emptyList() }
            showSearchResults(places.take(5), q)
        }
    }

    private fun showSearchResults(places: List<Place>, query: String) {
        shownPlaces = places
        val routing = NavState.route.value != null && pickingFor == null
        val items = mutableListOf<Item>()
        pickingFor?.let { items += Item.Header("SET ${it.uppercase()}") }
        val asStop = addingStop && NavState.route.value != null
        if (asStop) items += Item.Header("+  ADD A STOP", onClose = { stopStopSearch(); closePanel() })
        if (places.isEmpty()) {
            if (query.trim().length >= 3) items += Item.Hint("No matches for \"${query.trim()}\"")
        } else places.forEachIndexed { i, p ->
            items += if (asStop) Item.Row(p, onTap = { addStop(p) }, top = i == 0)
            else Item.Row(p, onTap = { pick(p) }, stopChip = routing, top = i == 0)
        }
        showPanel(items)
    }

    /** Empty search bar: Home / Work, favorites, then recent places. */
    private fun showPlacesPanel() {
        shownPlaces = emptyList()
        if (pickingFor != null) { showPanel(listOf(Item.Header("SET ${pickingFor!!.uppercase()}"),
            Item.Hint("Search for the address, then tap it"))); return }
        val here = here()
        val home = Places.withDistance(Places.home.value, here)
        val work = Places.withDistance(Places.work.value, here)
        val routing = NavState.route.value != null
        fun shortcut(label: String, key: String, p: Place?) = Item.Chip(
            if (p != null) "$label  ${p.distanceM?.let(::formatDistance) ?: ""}".trim() else "Set $label",
            strong = p != null,
            onLong = { startPicking(key) },
        ) { if (p != null) pick(p, setTarget = false) else startPicking(key) }
        val items = mutableListOf<Item>(Item.Chips(listOf(
            shortcut("⌂ Home", "home", home), shortcut("◆ Work", "work", work),
            Item.Chip("✎ Edit") { openFrom(findViewById(R.id.search_bar), dev.austin.gamemaps.ui.PlacesActivity::class.java) },
        ) + listOfNotNull(dev.austin.gamemaps.nav.Parking.spot.value?.let { spot ->
            val d = here?.let { h -> formatDistance(SearchClient.distance(h, spot.point)) }.orEmpty()
            Item.Chip("🅿 Car  $d".trim(), strong = true) {
                findViewById<EditText>(R.id.search).clearFocus()
                showParkedCard()
            }
        })))
        val favs = Favorites.withDistance(here)
        if (favs.isNotEmpty()) {
            items += Item.Header("★  FAVORITES")
            favs.take(4).forEach { p ->
                items += Item.Row(p, onTap = { pick(p, setTarget = false) }, stopChip = routing,
                    onLong = { Favorites.remove(p); banner("Removed ${p.name}"); showPlacesPanel() })
            }
        }
        val recents = Places.recentsFor(here, favs + listOfNotNull(home, work)).take(4)
        if (recents.isNotEmpty()) {
            items += Item.Header("↺  RECENT")
            recents.forEach { p ->
                items += Item.Row(p, onTap = { pick(p, setTarget = false) }, stopChip = routing,
                    onLong = { Places.removeRecent(p); banner("Removed ${p.name}"); showPlacesPanel() })
            }
        }
        if (favs.isEmpty() && recents.isEmpty()) items += Item.Hint("Tap ☆ on a search result to save it here")
        showPanel(items)
    }

    private fun startPicking(key: String) {
        pickingFor = key
        val search = findViewById<EditText>(R.id.search)
        search.hint = "Search for your $key address"
        search.requestFocus()
        getSystemService(InputMethodManager::class.java).showSoftInput(search, 0)
        showPlacesPanel()
    }

    private fun stopPicking() {
        pickingFor = null
        findViewById<EditText>(R.id.search).hint = "Where to?"
    }

    // --- Add a stop ---

    private val stopCategories = listOf("Gas", "Food", "Coffee", "EV", "Parking", "Grocery")
    private var alongCategory: String? = null
    private var alongResults: List<Place> = emptyList()

    /** Typing in the search bar adds a stop instead of changing the destination. */
    private var addingStop = false

    private fun showStopPanel() {
        val items = mutableListOf<Item>(Item.Header("+  ADD A STOP", onClose = { alongCategory = null; closePanel() }))
        items += Item.Chips(listOf(Item.Chip("🔍  Search any place", strong = true) { startStopSearch() }) +
            stopCategories.map { c -> Item.Chip(c, strong = c == alongCategory) { searchAlong(c) } })
        when {
            alongCategory == null -> {}
            alongResults.isEmpty() -> items += Item.Hint("Looking along your route…")
            else -> alongResults.take(4).forEachIndexed { i, p ->
                items += Item.Row(p, onTap = { addStop(p) }, top = i == 0)
            }
        }
        // Your stops, in the order you'll make them: move them around, remove one, or make one the end.
        val stops = NavState.stops.value
        if (stops.isNotEmpty()) {
            items += Item.Header("YOUR STOPS, IN ORDER")
            stops.forEachIndexed { i, p ->
                val chips = mutableListOf(Item.Chip("${i + 1}.  ${p.name}", strong = true) {})
                if (i > 0) chips += Item.Chip("↑ Earlier") { editStops("Moved ${p.name} earlier") { NavState.moveStop(i, -1) } }
                if (i < stops.lastIndex) chips += Item.Chip("↓ Later") { editStops("Moved ${p.name} later") { NavState.moveStop(i, +1) } }
                chips += Item.Chip("⚑ Go here last") { editStops("${p.name} is now the destination") { NavState.makeFinal(i) } }
                chips += Item.Chip("✕ Remove") { editStops("Removed ${p.name}") { NavState.removeStop(i) } }
                items += Item.Chips(chips)
            }
            items += Item.Hint("Then ${NavState.destinationName ?: "your destination"}")
        }
        showPanel(items)
    }

    /** Run a stop change (it re-routes), report it, and refresh the panel. */
    private fun editStops(done: String, change: suspend () -> Unit) {
        lifecycleScope.launch {
            try { change(); banner(done) } catch (e: Exception) { banner(e.message ?: "Couldn't change stops") }
            if (panelOpen) showStopPanel()
        }
    }

    /** Search bar in "add a stop" mode: results add a stop when tapped. */
    private fun startStopSearch() {
        addingStop = true
        alongCategory = null
        val search = findViewById<EditText>(R.id.search)
        search.hint = "Search for a stop"
        search.requestFocus()
        getSystemService(InputMethodManager::class.java).showSoftInput(search, 0)
        showPanel(listOf(Item.Header("+  ADD A STOP", onClose = { stopStopSearch(); closePanel() }),
            Item.Hint("Type a place, address or chain")))
    }

    private fun stopStopSearch() {
        if (!addingStop) return
        addingStop = false
        findViewById<EditText>(R.id.search).hint = "Where to?"
    }

    private fun searchAlong(category: String) {
        alongCategory = category
        alongResults = emptyList()
        showStopPanel()
        suggestJob?.cancel()
        suggestJob = lifecycleScope.launch {
            val q = if (category == "EV") "ev" else category.lowercase()
            val res = try { SearchClient.alongRoute(q, NavState.routeAhead(), here()) } catch (e: Exception) {
                banner(e.message ?: "Search failed"); emptyList()
            }
            if (alongCategory != category) return@launch
            alongResults = res
            if (res.isEmpty()) { banner("No $category along your route"); alongCategory = null }
            showStopPanel()
        }
    }

    private fun addStop(place: Place) {
        val search = findViewById<EditText>(R.id.search)
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(search.windowToken, 0)
        settingText = true; search.setText(""); settingText = false
        search.clearFocus()
        stopStopSearch()
        alongCategory = null
        closePanel()
        lifecycleScope.launch {
            try {
                val added = NavState.addStop(place)
                banner(if (added >= 1) "Stop added: ${place.name} · +$added min" else "Stop added: ${place.name}")
            } catch (e: Exception) {
                banner(e.message ?: "Couldn't add stop")
            }
        }
    }

    private fun pick(place: Place, setTarget: Boolean = true) {
        suggestJob?.cancel()
        val search = findViewById<EditText>(R.id.search)
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(search.windowToken, 0)
        val target = pickingFor
        settingText = true
        search.setText(if (target != null || !setTarget) "" else place.name)
        search.setSelection(search.text.length)
        settingText = false
        search.clearFocus()
        closePanel()
        if (target != null) {
            if (target == "home") Places.setHome(place) else Places.setWork(place)
            stopPicking()
            banner("${target.replaceFirstChar { it.uppercase() }} set: ${place.name}")
            return
        }
        lifecycleScope.launch {
            try {
                if (Settings.routePreview.value) {
                    NavState.previewTo(place)
                } else {
                    NavState.navigateTo(place)
                    currentPlace = place
                    refreshSaveStar()
                    banner("Heading to ${place.name}")
                }
            } catch (e: Exception) {
                banner(e.message ?: "Routing failed")
            }
        }
    }

    // --- Ending a route ----------------------------------------------------------------------

    /** Red that reads on this theme's card color (softer on dark, deeper on parchment). */
    private fun dangerColor(card: Int) =
        if (Color.luminance(card or 0xFF000000.toInt()) > 0.5f) 0xFFB3261E.toInt() else 0xFFFF6B5E.toInt()

    /** One tap ends the route; the banner offers Undo for a few seconds in case it was a slip. */
    private fun endRoute() {
        if (NavState.route.value == null) return
        val name = NavState.destinationName
        NavState.clear()
        val msg = android.text.SpannableStringBuilder(if (name != null) "Route to $name ended" else "Route ended")
        msg.setSpan(android.text.style.ForegroundColorSpan(MapTheme.current.hud.text), 0, msg.length, 0)
        msg.append("     ↩ UNDO")
        HudAnim.flash(findViewById(R.id.banner), msg, holdMs = 7000)
    }

    private fun undoEndRoute() {
        if (!NavState.canUndoEnd) return
        if (NavState.undoEnd()) banner("Route restored")
    }

    private var backArmedAt = 0L
    /** Back while navigating: ask once, end on the second press (so a stray Back can't kill the trip). */
    private val routeBack = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (menuView != null) { closeMenu(); return }
            if (panelOpen) { findViewById<EditText>(R.id.search).clearFocus(); closePanel(); return }
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - backArmedAt < 3500) { backArmedAt = 0; endRoute() }
            else { backArmedAt = now; banner("Press back again to end the route") }
        }
    }

    // --- Parked car --------------------------------------------------------------------------

    private var parkedOpen = false

    private fun parkHere() {
        val h = here() ?: run { banner("No GPS fix yet"); return }
        dev.austin.gamemaps.nav.Parking.save(h, auto = false)
        banner("🅿 Parking spot saved")
    }

    /** Where the car is, how long ago, and one tap to walk back to it. */
    private fun showParkedCard(animate: Boolean = true) {
        val spot = dev.austin.gamemaps.nav.Parking.spot.value ?: return
        val dist = here()?.let { formatDistance(SearchClient.distance(it, spot.point)) + " away" }
        val items = mutableListOf<Item>(Item.Header("🅿  YOUR CAR", onClose = { closePanel() }))
        items += Item.Hint(listOfNotNull(
            listOfNotNull("Parked ${spot.ago()}", dist).joinToString("  ·  "),
            spot.address.ifBlank { null },
        ).joinToString("\n"))
        items += Item.Action("🚶  WALK TO MY CAR") { walkToCar() }
        items += Item.Chips(listOf(
            Item.Chip("Show on map") {
                map?.let { m -> following = false; HudAnim.setShown(findViewById(R.id.recenter), true, dy = 12f); MapStyler.lookAt(m, spot.point) }
            },
            Item.Chip("Parked here instead") { parkHere() },
            Item.Chip("Forget") { dev.austin.gamemaps.nav.Parking.clear(); banner("Parking spot cleared") },
        ))
        showPanel(items, animate)
        parkedOpen = true
    }

    private fun walkToCar() {
        val spot = dev.austin.gamemaps.nav.Parking.spot.value ?: return
        closePanel()
        banner("Finding the way back…")
        lifecycleScope.launch {
            try {
                NavState.walkTo(spot.asPlace(here()))
                currentPlace = null; refreshSaveStar()
                val mins = NavState.route.value?.let { Math.ceil(it.durationS / 60.0).toInt() }
                banner("Walking to your car" + (mins?.let { " · $it min" } ?: ""))
            } catch (e: Exception) {
                banner(e.message ?: "Couldn't find a way back")
            }
        }
    }

    // --- Route preview -----------------------------------------------------------------------

    private var previewFor: Place? = null
    private val previewBack = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = NavState.cancelPreview()
    }
    private val autoRecenter = Runnable { if (NavState.route.value != null) setFollowing(true) }

    /** Route choices: fastest first, tap one (here or its line on the map), then Start. */
    private fun showRoutePreview(p: dev.austin.gamemaps.nav.RoutePreview, animate: Boolean) {
        val fastest = p.routes.first()
        val items = mutableListOf<Item>(Item.Header(
            (if (p.routes.size > 1) "${p.routes.size} ROUTES TO " else "ROUTE TO ") + p.place.name.uppercase(),
            onClose = { NavState.cancelPreview() },
        ))
        p.routes.forEachIndexed { i, r ->
            val slower = Math.round((r.durationS - fastest.durationS) / 60.0).toInt()
            val note = when {
                r.trafficDelayS >= 120 -> "+${Math.round(r.trafficDelayS / 60).toInt()} min traffic"
                i == 0 && p.routes.size > 1 -> "FASTEST"
                slower >= 1 -> "+$slower min"
                else -> null
            }
            items += Item.RouteChoice(r, i == p.selected, note, p.cameras?.getOrNull(i)?.size) { NavState.selectPreview(i) }
        }
        if (p.routes.size == 1) items += Item.Hint("Only one sensible way there")
        dev.austin.gamemaps.weather.RouteWeather.headline(p.weather[p.selected].orEmpty(), System.currentTimeMillis(), Settings.metric.value)
            ?.let { items += Item.Hint(it) }
        items += Item.Action("▶  START") { startPreview() }
        if (animate) panelOrigin = null
        showPanel(items, animate)
        if (animate) findViewById<View>(R.id.bottom_controls).post { frameRoutes(p) }
    }

    private fun startPreview() {
        val place = NavState.preview.value?.place ?: return
        NavState.startPreview() ?: return
        currentPlace = place
        refreshSaveStar()
        banner("Heading to ${place.name}")
    }

    /** Zoom out to show every choice in the part of the map the panel doesn't cover. */
    private fun frameRoutes(p: dev.austin.gamemaps.nav.RoutePreview) {
        if (map == null || NavState.preview.value?.place !== p.place) return
        following = false
        HudAnim.setShown(findViewById(R.id.recenter), true, dy = 12f)
        frame(p.routes.flatMap { it.points } + listOfNotNull(here()))
    }

    /** Fit [points] into the part of the map the bottom controls don't cover. */
    private fun frame(points: List<Point>) {
        val m = map ?: return
        val dp = resources.displayMetrics.density
        val controls = findViewById<View>(R.id.bottom_controls)
        val loc = IntArray(2).also { controls.getLocationInWindow(it) }
        val mapLoc = IntArray(2).also { mapView.getLocationInWindow(it) }
        val side = controls.width < mapView.width * 0.7f   // landscape: controls are a left column
        val edge = (36 * dp).toInt()
        val left = if (side) (loc[0] - mapLoc[0] + controls.width + edge) else edge
        val bottom = if (side) edge else (mapView.height - (loc[1] - mapLoc[1]) + edge).coerceAtLeast(edge)
        val top = (findViewById<View>(R.id.top_hud).bottom + edge).coerceAtMost(mapView.height / 3)
        MapStyler.showOverview(m, points,
            intArrayOf(left, top, edge, bottom.coerceAtMost(mapView.height * 2 / 3)))
    }

    private fun closePanel() {
        if (!findViewById<EditText>(R.id.search).hasFocus()) stopStopSearch()
        poiOpen = null
        parkedOpen = false
        shownPlaces = emptyList()
        showPanel(emptyList())
    }

    /** Draws the panel rows; an empty list hides it and brings the buttons back. */
    private fun showPanel(items: List<Item>, animate: Boolean = true) {
        if (!openingReplay) endReplay(follow = false) // something else took the panel
        val panel = findViewById<LinearLayout>(R.id.suggestions)
        val buttons = findViewById<View>(R.id.button_row)
        parkedOpen = false
        panelOpen = items.isNotEmpty()
        refreshSpeed()
        if (items.isEmpty()) {
            HudAnim.hide(panel, toDy = 10f)
            HudAnim.show(buttons, fromDy = 10f)
            return
        }
        val theme = MapTheme.current
        val h = theme.hud
        val dp = resources.displayMetrics.density
        fun withAlpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)
        fun px(v: Float) = (v * dp).toInt()
        val face = Typeface.create(if (h.serif) Typeface.SERIF else Typeface.SANS_SERIF, Typeface.BOLD)
        val plain = Typeface.create(if (h.serif) Typeface.SERIF else Typeface.SANS_SERIF, Typeface.NORMAL)
        val shadow = if (Color.luminance(h.text) > 0.5f) 0xE6000000.toInt() else 0xE6F3E7C9.toInt()
        fun pressBg() = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), ColorDrawable(withAlpha(theme.accent, 0x40)))
            addState(intArrayOf(), ColorDrawable(0))
        }
        fun pop(v: View) {
            v.scaleX = 0.6f; v.scaleY = 0.6f
            v.animate().scaleX(1f).scaleY(1f).setDuration(320)
                .setInterpolator(android.view.animation.OvershootInterpolator(4f)).start()
        }

        panel.removeAllViews()
        // Fades to the right instead of a hard box.
        panel.background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(withAlpha(h.card, 0xF2), withAlpha(h.card, 0xE0), withAlpha(h.card, 0x00)),
        )
        var rowIndex = 0
        for (item in items) {
            val v: View = when (item) {
                is Item.Header -> LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    addView(TextView(this@MainActivity).apply {
                        text = item.text
                        setTextColor(theme.accent); typeface = face; textSize = 12.5f; letterSpacing = 0.15f
                        setPadding(px(14f), px(10f), 0, px(2f))
                    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    item.onClose?.let { close ->
                        addView(TextView(this@MainActivity).apply {
                            text = "✕"; setTextColor(h.text); textSize = 18f
                            setPadding(px(14f), px(6f), px(14f), 0)
                            background = pressBg(); setOnClickListener { close() }
                        })
                    }
                }
                is Item.Hint -> TextView(this).apply {
                    text = item.text
                    setTextColor(h.hint); typeface = plain; textSize = 15f
                    setPadding(px(14f), px(10f), 0, px(12f))
                }
                is Item.Chips -> android.widget.HorizontalScrollView(this).apply {
                    isHorizontalScrollBarEnabled = false
                    addView(LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(px(10f), px(8f), px(10f), px(6f))
                        item.chips.forEach { chip ->
                            addView(TextView(this@MainActivity).apply {
                                text = chip.label
                                typeface = face; textSize = 15f; maxLines = 1
                                setTextColor(if (chip.strong) theme.accent else h.text)
                                setPadding(px(14f), px(8f), px(14f), px(8f))
                                background = StateListDrawable().apply {
                                    addState(intArrayOf(android.R.attr.state_pressed), GradientDrawable().apply {
                                        setColor(withAlpha(theme.accent, 0x50)); cornerRadius = 20 * dp
                                    })
                                    addState(intArrayOf(), GradientDrawable().apply {
                                        setColor(withAlpha(h.card, 0x90)); cornerRadius = 20 * dp
                                        setStroke(px(1.5f), withAlpha(theme.accent, if (chip.strong) 0xFF else 0x80))
                                    })
                                }
                                setOnClickListener { pop(this); chip.onTap() }
                                chip.onLong?.let { l -> setOnLongClickListener { l(); true } }
                            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = px(8f) })
                        }
                    })
                }
                is Item.RouteChoice -> {
                    val r = item.route
                    LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = android.view.Gravity.CENTER_VERTICAL
                        setPadding(px(10f), px(8f), px(12f), px(8f))
                        background = if (item.selected) GradientDrawable().apply {
                            setColor(withAlpha(theme.accent, 0x26)); cornerRadius = (h.radiusDp + 6f) * dp
                        } else pressBg()
                        setOnClickListener { item.onTap() }
                        // Thick accent bar on the chosen route, thin faded one on the others.
                        addView(View(this@MainActivity).apply {
                            setBackgroundColor(if (item.selected) theme.accent else withAlpha(theme.accent, 0x60))
                            layoutParams = LinearLayout.LayoutParams(px(if (item.selected) 5f else 3f), px(40f)).apply { marginEnd = px(12f) }
                        })
                        val col = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
                        val mins = Math.round(r.durationS / 60.0).toInt().coerceAtLeast(1)
                        col.addView(TextView(this@MainActivity).apply {
                            text = if (mins < 60) "$mins min" else "${mins / 60} h ${mins % 60} min"
                            setTextColor(if (item.selected) theme.accent else h.text); typeface = face; textSize = 20f
                            letterSpacing = minOf(h.letterSpacing, 0.04f)
                            setShadowLayer(4 * dp, 0f, 1 * dp, shadow)
                        })
                        col.addView(TextView(this@MainActivity).apply {
                            text = listOfNotNull(formatDistance(r.distanceM), r.via?.let { "via $it" }).joinToString("  ·  ")
                            setTextColor(h.hint); typeface = plain; textSize = 13.5f; maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                        })
                        item.cameras?.let { n ->
                            col.addView(TextView(this@MainActivity).apply {
                                text = dev.austin.gamemaps.nav.Cameras.label(n)
                                setTextColor(h.hint); typeface = plain; textSize = 13.5f; maxLines = 1
                            })
                        }
                        addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                        item.note?.let { note ->
                            addView(TextView(this@MainActivity).apply {
                                text = note; typeface = face; textSize = 12f; letterSpacing = 0.06f
                                val warn = note.contains("traffic")
                                setTextColor(if (warn) 0xFFFF8A3D.toInt() else theme.accent)
                                setPadding(px(9f), px(5f), px(9f), px(5f))
                                background = GradientDrawable().apply {
                                    cornerRadius = 14 * dp
                                    setStroke(px(1.2f), withAlpha(if (warn) 0xFFFF8A3D.toInt() else theme.accent, 0xB0))
                                }
                            })
                        }
                    }
                }
                is Item.Action -> TextView(this).apply {
                    text = item.label
                    gravity = android.view.Gravity.CENTER
                    typeface = face; textSize = 18f; letterSpacing = minOf(h.letterSpacing + 0.04f, 0.12f)
                    setTextColor(if (Color.luminance(theme.accent) > 0.5f) Color.BLACK else Color.WHITE)
                    setPadding(px(14f), px(13f), px(14f), px(13f))
                    background = StateListDrawable().apply {
                        addState(intArrayOf(android.R.attr.state_pressed), GradientDrawable().apply {
                            setColor(withAlpha(theme.accent, 0xB0)); cornerRadius = 26 * dp
                        })
                        addState(intArrayOf(), GradientDrawable().apply {
                            setColor(theme.accent); cornerRadius = 26 * dp
                        })
                    }
                    setOnClickListener { pop(this); item.onTap() }
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                        setMargins(px(10f), px(8f), px(10f), px(10f))
                    }
                }
                is Item.Row -> {
                    val place = item.place
                    val i = rowIndex++
                    LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = android.view.Gravity.CENTER_VERTICAL
                        setPadding(px(10f), px(9f), px(6f), px(9f))
                        background = pressBg()
                        setOnClickListener { item.onTap() }
                        item.onLong?.let { l -> setOnLongClickListener { l(); true } }
                        // Accent tick on the left of each result.
                        addView(View(this@MainActivity).apply {
                            setBackgroundColor(if (item.top) theme.accent else withAlpha(theme.accent, 0x70))
                            layoutParams = LinearLayout.LayoutParams(px(3f), px(30f)).apply { marginEnd = px(12f) }
                        })
                        val col = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
                        col.addView(TextView(this@MainActivity).apply {
                            text = place.name
                            setTextColor(h.text); typeface = face; textSize = 17f; maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            letterSpacing = minOf(h.letterSpacing, 0.04f)
                            setShadowLayer(4 * dp, 0f, 1 * dp, shadow)
                        })
                        val detour = place.detourS?.let { "+${Math.ceil(it / 60.0).toInt()} min" }
                        val detail = listOfNotNull(detour, place.distanceM?.let(::formatDistance), place.address.ifBlank { null })
                            .joinToString("  ·  ")
                        if (detail.isNotBlank()) col.addView(TextView(this@MainActivity).apply {
                            text = detail
                            setTextColor(h.hint); typeface = plain; textSize = 13.5f; maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                        })
                        addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                        if (item.stopChip) addView(TextView(this@MainActivity).apply {
                            text = "+ STOP"; typeface = face; textSize = 12.5f; letterSpacing = 0.08f
                            setTextColor(theme.accent)
                            setPadding(px(10f), px(8f), px(10f), px(8f))
                            background = GradientDrawable().apply {
                                cornerRadius = 16 * dp; setStroke(px(1.5f), withAlpha(theme.accent, 0xB0))
                            }
                            setOnClickListener { pop(this); addStop(place) }
                        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = px(6f) })
                        // Star: tap to save / unsave; pops when toggled.
                        if (item.showStar) addView(TextView(this@MainActivity).apply {
                            fun paint() {
                                val on = Favorites.contains(place)
                                text = if (on) "★" else "☆"
                                setTextColor(if (on) theme.accent else h.hint)
                            }
                            paint()
                            textSize = 22f
                            gravity = android.view.Gravity.CENTER
                            setPadding(px(10f), 0, px(8f), 0)
                            setOnClickListener {
                                val on = Favorites.toggle(place)
                                paint(); pop(this)
                                banner(if (on) "Saved ${place.name}" else "Removed ${place.name}")
                            }
                        })
                        if (item.top && item.showStar && !item.stopChip && place.detourS == null) addView(TextView(this@MainActivity).apply {
                            text = "↵"; setTextColor(theme.accent); textSize = 18f; typeface = face
                            setPadding(px(4f), 0, px(4f), 0)
                        })
                    }
                }
            }
            panel.addView(v)
            if (!animate) continue
            // Rows ripple in one after another.
            val order = panel.childCount - 1
            v.alpha = 0f
            v.translationY = 10 * dp
            v.animate().alpha(1f).translationY(0f).setStartDelay(order * 35L).setDuration(220)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f)).start()
        }
        HudAnim.hide(buttons, toDy = 10f)
        val origin = panelOrigin
        panelOrigin = null
        val hidden = panel.visibility != View.VISIBLE || panel.getTag(R.id.hud_anim_target) == false
        if (hidden && origin != null && animate) revealFrom(panel, origin) else HudAnim.show(panel, fromDy = 10f)
    }

    // --- Origin-aware motion --------------------------------------------------------------

    /** Window point the next panel should grow out of (button, tap point, map icon). */
    private var panelOrigin: android.graphics.PointF? = null

    private fun originOf(v: View): android.graphics.PointF {
        val o = IntArray(2).also { v.getLocationInWindow(it) }
        return android.graphics.PointF(o[0] + v.width / 2f, o[1] + v.height / 2f)
    }

    /** Circular reveal centered on [origin] (window coords), like the panel bursts out of it. */
    private fun revealFrom(panel: View, origin: android.graphics.PointF) {
        panel.animate().cancel()
        panel.setTag(R.id.hud_anim_target, true)
        panel.alpha = 1f; panel.translationY = 0f
        panel.visibility = View.VISIBLE
        panel.post {
            val loc = IntArray(2).also { panel.getLocationInWindow(it) }
            val cx = (origin.x - loc[0]).toInt().coerceIn(0, panel.width)
            val cy = (origin.y - loc[1]).toInt().coerceIn(0, panel.height)
            val r = kotlin.math.hypot(maxOf(cx, panel.width - cx).toDouble(), maxOf(cy, panel.height - cy).toDouble()).toFloat()
            runCatching {
                android.view.ViewAnimationUtils.createCircularReveal(panel, cx, cy, 0f, r).apply {
                    duration = 420; interpolator = android.view.animation.DecelerateInterpolator(1.6f)
                }.start()
            }
        }
    }

    /** Open a screen with a clip-reveal that starts from the view you tapped. */
    private fun openFrom(v: View, cls: Class<*>, extra: (Intent.() -> Unit)? = null) {
        val opts = android.app.ActivityOptions.makeClipRevealAnimation(v, 0, 0, v.width, v.height)
        startActivity(Intent(this, cls).apply { extra?.invoke(this) }, opts.toBundle())
    }

    // --- Menu ---------------------------------------------------------------------------

    private var menuView: View? = null

    /** Pop-up menu that unfolds from the Menu button's corner; items cascade in. */
    private fun showMenu(anchor: View) {
        if (menuView != null) { closeMenu(); return }
        val theme = MapTheme.current
        val h = theme.hud
        val dp = resources.displayMetrics.density
        fun px(v: Float) = (v * dp).toInt()
        fun withAlpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)
        val face = Typeface.create(if (h.serif) Typeface.SERIF else Typeface.SANS_SERIF, Typeface.BOLD)
        val root = findViewById<FrameLayout>(R.id.root)
        val routing = NavState.route.value != null

        val scrim = FrameLayout(this).apply { isClickable = true; setOnClickListener { closeMenu() } }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(6f), px(6f), px(6f), px(6f))
            background = GradientDrawable().apply {
                setColor(h.card or 0xFF000000.toInt()); cornerRadius = (h.radiusDp + 10f) * dp
                setStroke(px(1.2f), withAlpha(theme.accent, 0x99))
            }
            elevation = 18 * dp
            isClickable = true
        }
        data class M(val icon: String, val label: String, val sub: String?, val danger: Boolean = false, val go: (View) -> Unit)
        val danger = dangerColor(h.card)
        val parked = dev.austin.gamemaps.nav.Parking.spot.value
        val items = buildList {
            if (routing) add(M("✕", "End route", NavState.destinationName?.let { "Stop heading to $it" }, danger = true) { endRoute() })
            add(M("🏁", "Ride", if (routing) "Live trip details" else "Trip history & totals") {
                openFrom(it, dev.austin.gamemaps.ui.DashboardActivity::class.java) })
            if (routing) add(M("💬", "Text my ETA", Places.etaName?.let { "to $it" } ?: "Pick who gets it") {
                dev.austin.gamemaps.ui.EtaSheet.show(this@MainActivity, anchor) { m -> banner(m) } })
            if (parked != null) add(M("🅿", "Find my car", "Parked ${parked.ago()}") { showParkedCard() })
            else add(M("🅿", "Save parking spot", "Remember where the car is") { parkHere() })
            add(M("⌂", "Saved places", "Home, work, favorites") {
                openFrom(it, dev.austin.gamemaps.ui.PlacesActivity::class.java) })
            add(M("🗓", "Trip planner", dev.austin.gamemaps.nav.TripPlans.list.value.firstOrNull { !it.started }
                ?.let { p -> p.leaveBy?.let { "${p.to.name}: leave by ${dev.austin.gamemaps.nav.TripPlans.day(it)}" } } ?: "Stops, and when to leave") {
                openFrom(it, dev.austin.gamemaps.ui.TripPlannerActivity::class.java) })
            add(M("⬇", "Offline maps", "The map with no signal") {
                openFrom(it, dev.austin.gamemaps.ui.OfflineActivity::class.java) })
            add(M("⚙", "Options", "Themes, voice, units, route") {
                openFrom(it, SettingsActivity::class.java) })
        }
        items.forEachIndexed { i, m ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(px(12f), px(10f), px(18f), px(10f))
                background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_pressed), GradientDrawable().apply {
                        setColor(withAlpha(theme.accent, 0x40)); cornerRadius = (h.radiusDp + 6f) * dp
                    })
                    addState(intArrayOf(), ColorDrawable(0))
                }
                setOnClickListener { v -> closeMenu(); m.go(v) }
            }
            row.addView(TextView(this).apply {
                text = m.icon; textSize = 19f; setTextColor(if (m.danger) danger else theme.accent); gravity = android.view.Gravity.CENTER
            }, LinearLayout.LayoutParams(px(34f), -2).apply { marginEnd = px(10f) })
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(this).apply { text = m.label; textSize = 17f; typeface = face; setTextColor(if (m.danger) danger else h.text) })
            m.sub?.let { col.addView(TextView(this).apply { text = it; textSize = 12.5f; setTextColor(h.hint) }) }
            row.addView(col)
            card.addView(row)
            row.alpha = 0f; row.translationX = 24 * dp
            row.animate().alpha(1f).translationX(0f).setStartDelay(90L + i * 50L).setDuration(260)
                .setInterpolator(android.view.animation.DecelerateInterpolator(2f)).start()
        }
        // Sit just above the button, right-aligned with it.
        val a = IntArray(2).also { anchor.getLocationInWindow(it) }
        val r = IntArray(2).also { root.getLocationInWindow(it) }
        val lp = FrameLayout.LayoutParams(-2, -2, android.view.Gravity.BOTTOM or android.view.Gravity.END).apply {
            rightMargin = (root.width - (a[0] - r[0] + anchor.width)).coerceAtLeast(px(8f))
            bottomMargin = (root.height - (a[1] - r[1])) + px(6f)
        }
        scrim.addView(card, lp)
        root.addView(scrim, FrameLayout.LayoutParams(-1, -1))
        menuView = scrim
        card.alpha = 0f; card.scaleX = 0.5f; card.scaleY = 0.5f
        card.post {
            card.pivotX = card.width.toFloat(); card.pivotY = card.height.toFloat() // the button's corner
            card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(300)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.3f)).start()
        }
    }

    private fun closeMenu() {
        val m = menuView ?: return
        menuView = null
        val card = (m as FrameLayout).getChildAt(0)
        card.animate().alpha(0f).scaleX(0.7f).scaleY(0.7f).setDuration(160)
            .withEndAction { findViewById<FrameLayout>(R.id.root).removeView(m) }.start()
    }

    // --- Search bar expand --------------------------------------------------------------

    private var touchX = -1f

    /** Focusing search: the underline sweeps out from your finger, the bar lifts, the scrim deepens. */
    private fun setupSearchExpand(search: EditText) {
        val line = findViewById<View>(R.id.search_line)
        val bar = findViewById<View>(R.id.search_bar)
        val scrim = findViewById<View>(R.id.bottom_scrim)
        val dp = resources.displayMetrics.density
        @android.annotation.SuppressLint("ClickableViewAccessibility")
        search.setOnTouchListener { v, e ->
            if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) touchX = e.x + v.left
            false
        }
        val focusChange = search.onFocusChangeListener
        search.setOnFocusChangeListener { v, has ->
            focusChange?.onFocusChange(v, has)
            line.pivotX = if (has && touchX >= 0) touchX.coerceIn(0f, line.width.toFloat()) else 0f
            line.animate().cancel()
            if (has) {
                line.scaleX = 0.05f
                line.animate().scaleX(1f).scaleY(1.8f).setDuration(420)
                    .setInterpolator(android.view.animation.DecelerateInterpolator(2.2f)).start()
                bar.animate().translationY(-3 * dp).setDuration(260).start()
                scrim.pivotY = scrim.height.toFloat()
                scrim.animate().scaleY(1.35f).setDuration(320).start()
                search.hint = if (pickingFor != null) search.hint else "Place, address, or category"
            } else {
                line.animate().scaleY(1f).setDuration(220).start()
                bar.animate().translationY(0f).setDuration(220).start()
                scrim.animate().scaleY(1f).setDuration(260).start()
                if (pickingFor == null) search.hint = "Where to?"
            }
            touchX = -1f
        }
    }

    // --- Landscape ----------------------------------------------------------------------

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        applyOrientation()
        // Map view resized: re-frame the camera on you.
        findViewById<View>(R.id.root).post {
            val m = map
            if (m != null && following) MapStyler.resetCamera(m)
        }
    }

    /** Sideways: search + results take the left column; speedometer moves to the right. */
    private fun applyOrientation() {
        val land = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val dp = resources.displayMetrics.density
        val sideW = (420 * dp).toInt()
        findViewById<View>(R.id.bottom_controls).layoutParams =
            (findViewById<View>(R.id.bottom_controls).layoutParams as FrameLayout.LayoutParams).apply {
                width = if (land) sideW else FrameLayout.LayoutParams.MATCH_PARENT
                gravity = android.view.Gravity.BOTTOM or android.view.Gravity.START
            }
        findViewById<View>(R.id.top_hud).layoutParams =
            (findViewById<View>(R.id.top_hud).layoutParams as FrameLayout.LayoutParams).apply {
                width = if (land) (480 * dp).toInt() else FrameLayout.LayoutParams.MATCH_PARENT
            }
        findViewById<View>(R.id.speed).layoutParams =
            (findViewById<View>(R.id.speed).layoutParams as FrameLayout.LayoutParams).apply {
                gravity = android.view.Gravity.BOTTOM or (if (land) android.view.Gravity.END else android.view.Gravity.START)
                bottomMargin = (if (land) 12 * dp else 140 * dp).toInt()
            }
        findViewById<View>(R.id.recenter).layoutParams =
            (findViewById<View>(R.id.recenter).layoutParams as FrameLayout.LayoutParams).apply {
                bottomMargin = (if (land) 100 * dp else 150 * dp).toInt()
            }
        // The arrival card stays centered; cap its width so it doesn't stretch across a wide screen.
        findViewById<View>(R.id.arrival).layoutParams =
            (findViewById<View>(R.id.arrival).layoutParams as FrameLayout.LayoutParams).apply {
                width = if (land) (560 * dp).toInt() else FrameLayout.LayoutParams.MATCH_PARENT
                gravity = android.view.Gravity.CENTER
            }
        findViewById<View>(R.id.root).requestLayout()
    }

    // --- Tap a map icon ---

    /** What each icon class is, in words. */
    private val poiLabels = mapOf(
        "fuel" to "⛽  Gas station", "restaurant" to "🍴  Restaurant", "fast_food" to "🍔  Fast food",
        "cafe" to "☕  Café", "bakery" to "🥐  Bakery", "ice_cream" to "🍦  Ice cream", "bar" to "🍸  Bar",
        "beer" to "🍺  Pub / brewery", "grocery" to "🛒  Grocery", "shop" to "🛍  Shop",
        "clothing_store" to "👕  Clothing store", "alcohol_shop" to "🍾  Liquor store", "lodging" to "🛏  Hotel",
        "bank" to "🏦  Bank", "atm" to "🏧  ATM", "hospital" to "🏥  Hospital", "pharmacy" to "💊  Pharmacy",
        "police" to "🚓  Police", "museum" to "🏛  Museum", "attraction" to "📍  Attraction",
        "monument" to "🗿  Monument", "theatre" to "🎭  Theater", "railway" to "🚆  Train station",
        "parking" to "🅿  Parking",
    )
    private var poiOpen: Place? = null

    private fun onMapTap(m: MapLibreMap, latLng: org.maplibre.android.geometry.LatLng): Boolean {
        val pt = m.projection.toScreenLocation(latLng)
        val r = 22 * resources.displayMetrics.density
        // The parked-car marker opens its card.
        if (dev.austin.gamemaps.nav.Parking.spot.value != null && m.queryRenderedFeatures(
                android.graphics.RectF(pt.x - r, pt.y - r, pt.x + r, pt.y + r), MapStyler.PARK_LAYER).isNotEmpty()) {
            panelOrigin = android.graphics.PointF(pt.x, pt.y)
            showParkedCard()
            return true
        }
        // A road incident shows what TomTom knows about it.
        m.queryRenderedFeatures(
            android.graphics.RectF(pt.x - r, pt.y - r, pt.x + r, pt.y + r), MapStyler.INCIDENT_LAYER,
        ).firstOrNull()?.getStringProperty("id")?.let { id ->
            val ri = NavState.incidents.value.firstOrNull { it.incident.id == id } ?: return@let
            panelOrigin = android.graphics.PointF(pt.x, pt.y)
            showIncidentCard(ri)
            return true
        }
        // Previewing routes: tap one of the faded lines to pick it.
        if (NavState.preview.value != null) {
            val hit = m.queryRenderedFeatures(
                android.graphics.RectF(pt.x - r, pt.y - r, pt.x + r, pt.y + r), MapStyler.ALT_LAYER,
            ).firstOrNull { it.hasProperty("i") }
            if (hit != null) { NavState.selectPreview(hit.getNumberProperty("i").toInt()); return true }
        }
        val feature = m.queryRenderedFeatures(
            android.graphics.RectF(pt.x - r, pt.y - r, pt.x + r, pt.y + r), "poi-icons", "poi-parking",
        ).minByOrNull { f ->
            val g = f.geometry() as? Point ?: return@minByOrNull Float.MAX_VALUE
            val sp = m.projection.toScreenLocation(org.maplibre.android.geometry.LatLng(g.latitude(), g.longitude()))
            (sp.x - pt.x) * (sp.x - pt.x) + (sp.y - pt.y) * (sp.y - pt.y)
        }
        val point = feature?.geometry() as? Point
        if (feature == null || point == null) {
            if (poiOpen != null) { poiOpen = null; closePanel() }
            return false
        }
        val cls = feature.getStringProperty("class").orEmpty()
        val label = poiLabels[cls] ?: cls.replace('_', ' ').replaceFirstChar { it.uppercase() }
        val name = listOf("name:en", "name_en", "name").firstNotNullOfOrNull { k ->
            if (feature.hasProperty(k)) feature.getStringProperty(k)?.ifBlank { null } else null
        } ?: label.substringAfter("  ")
        val place = Place(name, "", point, here()?.let { SearchClient.distance(it, point) })
        panelOrigin = android.graphics.PointF(pt.x, pt.y) // grows out of the icon you tapped
        showPoiCard(place, label)
        // Fill in the street address once it's looked up.
        lifecycleScope.launch {
            val addr = try { SearchClient.reverse(point) } catch (_: Exception) { null } ?: return@launch
            if (poiOpen == place) showPoiCard(place.copy(address = addr), label, animate = false)
        }
        return true
    }

    /** Details for a tapped construction / closure / crash marker. */
    private fun showIncidentCard(ri: dev.austin.gamemaps.nav.RouteIncident) {
        poiOpen = null
        val inc = ri.incident
        val lines = mutableListOf<Item>(Item.Header("${inc.kind.glyph}  ${inc.kind.label.uppercase()}", onClose = { closePanel() }))
        inc.description.takeIf { it.isNotBlank() && !it.equals(inc.kind.label, ignoreCase = true) }?.let { lines += Item.Hint(it) }
        when {
            inc.from.isNotBlank() && inc.to.isNotBlank() -> lines += Item.Hint("${inc.from} → ${inc.to}")
            inc.from.isNotBlank() -> lines += Item.Hint(inc.from)
        }
        val facts = listOfNotNull(
            NavState.route.value?.cumulativeM?.let { cum ->
                val here = NavState.location.value?.let { l ->
                    cum.getOrNull(nearestRouteIndex(Point.fromLngLat(l.longitude, l.latitude)))
                } ?: 0.0
                (ri.atM - here).takeIf { it > 0 }?.let { "${formatDistance(it)} ahead" }
            },
            (inc.delayS / 60).takeIf { it >= 1 }?.let { "adds $it min" },
            inc.endTime?.let { t ->
                runCatching {
                    val end = java.time.Instant.parse(t).atZone(java.time.ZoneId.systemDefault())
                    "until " + end.format(java.time.format.DateTimeFormatter.ofPattern(
                        if (end.toLocalDate() == java.time.LocalDate.now()) "h:mm a" else "MMM d, h:mm a", java.util.Locale.US))
                }.getOrNull()
            },
        )
        if (facts.isNotEmpty()) lines += Item.Hint(facts.joinToString(" · ").replaceFirstChar { it.uppercase() })
        showPanel(lines)
    }

    /** Index of the route point nearest [p] (for "how far ahead" on cards). */
    private fun nearestRouteIndex(p: Point): Int {
        val pts = NavState.route.value?.points ?: return 0
        return pts.indices.minByOrNull { SearchClient.distance(pts[it], p) } ?: 0
    }

    private fun showPoiCard(place: Place, label: String, animate: Boolean = true) {
        poiOpen = if (animate) place else poiOpen
        val routing = NavState.route.value != null
        val chips = mutableListOf(Item.Chip("Go  ›", strong = true) { poiOpen = null; pick(place, setTarget = false) })
        if (routing) chips += Item.Chip("+ Add stop") { poiOpen = null; addStop(place) }
        chips += Item.Chip(if (Favorites.contains(place)) "★ Saved" else "☆ Save") {
            val on = Favorites.toggle(place)
            banner(if (on) "Saved ${place.name}" else "Removed ${place.name}")
            showPoiCard(place, label, animate = false)
        }
        showPanel(listOf(
            Item.Header(label.uppercase(), onClose = { poiOpen = null; closePanel() }),
            Item.Row(place, onTap = { poiOpen = null; pick(place, setTarget = false) }, top = true, showStar = false),
            Item.Chips(chips),
        ), animate = animate)
    }

    /** Speedometer: shown with a GPS fix, hidden behind the panel or when turned off. */
    private fun refreshSpeed() {
        val v = findViewById<SpeedView>(R.id.speed)
        val loc = NavState.location.value
        v.update(loc?.takeIf { it.hasSpeed() }?.speed?.toDouble() ?: loc?.let { 0.0 }, NavState.speedLimitKmh.value)
        HudAnim.setShown(v, Settings.speedometer.value && loc != null && !panelOpen, dy = 12f)
    }

    /** ☆/★ on the turn card for the place you're heading to. */
    private fun refreshSaveStar() {
        val star = findViewById<TextView>(R.id.save_dest)
        val p = currentPlace
        star.visibility = if (p != null && NavState.route.value != null) View.VISIBLE else View.GONE
        if (p != null) {
            val on = Favorites.contains(p)
            star.text = if (on) "★" else "☆"
            star.setTextColor(if (on) MapTheme.current.accent else MapTheme.current.hud.text)
        }
    }

    private fun hasCompass() = MapTheme.current.compass != Compass.NONE

    private fun banner(text: String) = HudAnim.flash(findViewById(R.id.banner), text)

    private fun updateCompass() {
        val compass = findViewById<CompassView>(R.id.compass)
        if (compass.visibility != View.VISIBLE) return
        val here = NavState.location.value
        val dest = NavState.route.value?.points?.lastOrNull()
        val destBearing = if (here != null && dest != null) {
            val to = android.location.Location("").apply { latitude = dest.latitude(); longitude = dest.longitude() }
            (here.bearingTo(to) + 360f) % 360f
        } else null
        val heading = NavState.heading
        compass.update(heading, if (Settings.northUp.value) 0f else heading, destBearing)
    }

    /** Push the player arrow below center so you see more road ahead (and clear the turn card). */
    /** Arrow a bit below center; lower still in the driving view so you see more road ahead. */
    private fun camPadding(): DoubleArray? = mapView.height.takeIf { it > 0 }?.let {
        val driving = driver?.driving ?: (Settings.drivingView.value && NavState.route.value != null)
        doubleArrayOf(0.0, it * (if (driving) 0.42 else 0.25), 0.0, 0.0)
    }

    private fun requestPermsOrStart() {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
        if (fine == PackageManager.PERMISSION_GRANTED) {
            startLocation()
            askMicOnce()
            return
        }
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        if (!micAsked()) { perms += Manifest.permission.RECORD_AUDIO; markMicAsked() }
        permLauncher.launch(perms.toTypedArray())
    }

    private val micLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private fun micAsked() = getSharedPreferences("perms", MODE_PRIVATE).getBoolean("askedMic", false)
    private fun markMicAsked() = getSharedPreferences("perms", MODE_PRIVATE).edit().putBoolean("askedMic", true).apply()

    /** The car's 🎤 records through this app, so ask for the microphone here (once) rather than mid-drive. */
    private fun askMicOnce() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) return
        if (micAsked()) return
        markMicAsked()
        micLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    /**
     * GPS runs while the app is on screen. In the background it keeps running only while a route
     * is active or Android Auto is connected (those hold the service themselves).
     */
    private fun startLocation() {
        if (locationAcquired) return
        locationAcquired = true
        LocationService.acquire(this)
    }

    private fun stopLocation() {
        if (!locationAcquired) return
        locationAcquired = false
        LocationService.release(this)
    }

    /** Swapped "Show map" off the companion card for this connection. */
    private var companionDismissed = false

    private fun showCompanion(show: Boolean) {
        companion.setTheme(MapTheme.current)
        HudAnim.setShown(companion, show, dy = 0f)
        // No point drawing a second map under the card.
        if (show) driver?.stop() else if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) driver?.start()
    }

    override fun onStart() {
        super.onStart(); mapView.onStart()
        if (companion.visibility != View.VISIBLE) driver?.start()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            startLocation()
        }
    }
    override fun onResume() { super.onResume(); mapView.onResume() }
    override fun onPause() { mapView.onPause(); super.onPause() }
    override fun onStop() {
        driver?.stop()
        stopLocation()
        mapView.onStop(); super.onStop()
    }
    override fun onLowMemory() { super.onLowMemory(); mapView.onLowMemory() }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState); mapView.onSaveInstanceState(outState)
    }
    override fun onDestroy() {
        mapView.onDestroy()
        stopLocation()
        super.onDestroy()
    }

    companion object {
        /** When the drive to play back ended (see nav/Replays). */
        const val EXTRA_REPLAY = "replay"
    }
}
