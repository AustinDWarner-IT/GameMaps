package dev.austin.gamemaps.map

import kotlin.math.hypot
import kotlin.math.cos
import kotlin.math.abs
import android.content.Context
import android.location.Location
import dev.austin.gamemaps.BuildConfig
import dev.austin.gamemaps.nav.Route
import dev.austin.gamemaps.nav.RouteClient
import dev.austin.gamemaps.settings.Settings
import org.maplibre.android.style.layers.PropertyFactory.visibility
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.style.expressions.Expression.all
import org.maplibre.android.style.expressions.Expression.any
import org.maplibre.android.style.expressions.Expression.coalesce
import org.maplibre.android.style.expressions.Expression.color
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.has
import org.maplibre.android.style.expressions.Expression.interpolate
import org.maplibre.android.style.expressions.Expression.linear
import org.maplibre.android.style.expressions.Expression.literal
import org.maplibre.android.style.expressions.Expression.lt
import org.maplibre.android.style.expressions.Expression.match
import org.maplibre.android.style.expressions.Expression.stop
import org.maplibre.android.style.expressions.Expression.switchCase
import org.maplibre.android.style.expressions.Expression.zoom
import org.maplibre.android.style.layers.PropertyFactory.lineBlur
import org.maplibre.android.style.layers.PropertyFactory.textAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.textColor
import org.maplibre.android.style.layers.PropertyFactory.textField
import org.maplibre.android.style.layers.PropertyFactory.textFont
import org.maplibre.android.style.layers.PropertyFactory.textHaloColor
import org.maplibre.android.style.layers.PropertyFactory.textHaloWidth
import org.maplibre.android.style.layers.PropertyFactory.textIgnorePlacement
import org.maplibre.android.style.layers.PropertyFactory.textSize
import org.maplibre.android.style.layers.PropertyFactory.lineOpacity
import org.maplibre.android.style.sources.TileSet
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.iconAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.iconIgnorePlacement
import org.maplibre.android.style.layers.PropertyFactory.iconImage
import org.maplibre.android.style.layers.PropertyFactory.iconPadding
import org.maplibre.android.style.layers.PropertyFactory.iconSize
import org.maplibre.android.style.layers.PropertyFactory.iconRotate
import org.maplibre.android.style.layers.PropertyFactory.iconRotationAlignment
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/** Shared map setup for phone + car: game style, purple waypoint route, player arrow, follow camera. */
object MapStyler {
    private const val ROUTE_SRC = "route-src"
    private const val PLAYER_SRC = "player-src"
    private const val TRAFFIC_SRC = "traffic-src"
    private const val TRAFFIC_LAYER = "traffic"
    private const val DEST_SRC = "dest-src"
    private const val PARK_SRC = "park-src"
    /** Layer with the parked-car marker (tap it for the card). */
    const val PARK_LAYER = "parked"
    private const val ALT_SRC = "alt-src"
    private const val ALT_LABEL_SRC = "alt-label-src"
    /** Layer holding the other route choices (tap one to pick it). */
    const val ALT_LAYER = "route-alt"
    private const val BUILDINGS_3D = "buildings-3d"
    private const val DEST_PULSE = "dest-pulse"
    private const val SIGNAL_SRC = "signal-src"
    private const val CAMERA_SRC = "camera-src"
    private const val INCIDENT_SRC = "incident-src"
    /** Layer with construction / closure / crash markers (tap one for its details). */
    const val INCIDENT_LAYER = "incidents"

    /** Loads [theme] (default: the one picked in Options). Call again to switch themes live. */
    fun load(
        context: Context, map: MapLibreMap, theme: MapTheme = MapTheme.current, onReady: (Style) -> Unit,
    ) {
        val json = context.assets.open(theme.asset).bufferedReader().use { it.readText() }
        map.uiSettings.apply {
            isCompassEnabled = false
            isRotateGesturesEnabled = false
            isTiltGesturesEnabled = false
            isLogoEnabled = false
        }
        val density = context.resources.displayMetrics.density
        map.setStyle(Style.Builder().fromJson(json)) { style ->
            if (RouteClient.hasTraffic) addTraffic(style)
            style.addImage("player", ThemeArt.playerArrow(theme, density))
            style.addImage("dest", ThemeArt.destination(theme, density))
            style.addImage("parked", ThemeArt.parked(theme, density))
            style.addImage("plate-camera", ThemeArt.plateCamera(density))
            style.addImage(dev.austin.gamemaps.nav.SignalKind.LIGHT.icon, ThemeArt.trafficLight(density))
            style.addImage(dev.austin.gamemaps.nav.SignalKind.STOP.icon, ThemeArt.stopSign(density))
            dev.austin.gamemaps.nav.IncidentKind.entries.forEach { style.addImage(it.icon, ThemeArt.incident(theme, it, density)) }
            ThemeArt.poiIcons(theme, density).forEach { (name, bmp) -> style.addImage(name, bmp) }
            addPois(style)
            addBuildings3d(style)
            // Other route choices while previewing: same colors, faded, under the chosen one.
            style.addSource(GeoJsonSource(ALT_SRC))
            style.addLayer(
                LineLayer("route-alt-casing", ALT_SRC).withProperties(
                    lineColor(theme.routeCasing), lineWidth(10f), lineOpacity(0.55f),
                    lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
                )
            )
            style.addLayer(
                LineLayer(ALT_LAYER, ALT_SRC).withProperties(
                    lineColor(theme.routeColor), lineWidth(6f), lineOpacity(0.45f),
                    lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
                )
            )
            style.addSource(GeoJsonSource(ROUTE_SRC))
            style.addLayer(
                LineLayer("route-casing", ROUTE_SRC).withProperties(
                    lineColor(theme.routeCasing), lineWidth(11f),
                    lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
                )
            )
            style.addLayer(
                LineLayer("route", ROUTE_SRC).withProperties(
                    lineColor(theme.routeColor), lineWidth(7f),
                    lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
                )
            )
            style.addSource(GeoJsonSource(DEST_SRC))
            // Soft ring that keeps pulsing out from the destination (and stops) while a route is up.
            style.addLayer(
                org.maplibre.android.style.layers.CircleLayer(DEST_PULSE, DEST_SRC).withProperties(
                    org.maplibre.android.style.layers.PropertyFactory.circleColor(theme.accent),
                    org.maplibre.android.style.layers.PropertyFactory.circleRadius(6f),
                    org.maplibre.android.style.layers.PropertyFactory.circleOpacity(0f),
                    org.maplibre.android.style.layers.PropertyFactory.circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_MAP),
                )
            )
            startPulse(style)
            style.addLayer(
                SymbolLayer("dest", DEST_SRC).withProperties(
                    iconImage("dest"), iconAllowOverlap(true), iconIgnorePlacement(true),
                )
            )
            style.addSource(GeoJsonSource(PARK_SRC))
            style.addLayer(
                SymbolLayer(PARK_LAYER, PARK_SRC).withProperties(
                    iconImage("parked"), iconAllowOverlap(true), iconIgnorePlacement(true),
                )
            )
            // Travel time bubbles on each choice ("18 min").
            style.addSource(GeoJsonSource(ALT_LABEL_SRC))
            style.addLayer(
                SymbolLayer("route-labels", ALT_LABEL_SRC).withProperties(
                    textField(get("label")), textFont(arrayOf("Noto Sans Bold")), textSize(15f),
                    textColor(switchCase(get("sel"), color(theme.accent), color(theme.hud.text))),
                    textHaloColor(theme.hud.card or 0xFF000000.toInt()), textHaloWidth(2.5f),
                    textAllowOverlap(true), textIgnorePlacement(true),
                )
            )
            // Plate cameras where they stand beside the road; small in the route-choice overview.
            style.addSource(GeoJsonSource(CAMERA_SRC))
            style.addLayer(
                SymbolLayer("cameras", CAMERA_SRC).withProperties(
                    iconImage("plate-camera"), iconAllowOverlap(true), iconIgnorePlacement(true),
                    org.maplibre.android.style.layers.PropertyFactory.iconSize(
                        interpolate(linear(), zoom(), stop(9, 0.35f), stop(14, 0.65f), stop(17, 1f))
                    ),
                )
            )
            // Lights and stop signs stand up at their intersections; hidden in zoomed-out views.
            style.addSource(GeoJsonSource(SIGNAL_SRC))
            style.addLayer(
                SymbolLayer("signals", SIGNAL_SRC).withProperties(
                    iconImage(get("icon")), iconAllowOverlap(true), iconIgnorePlacement(true),
                    org.maplibre.android.style.layers.PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                    org.maplibre.android.style.layers.PropertyFactory.iconSize(
                        interpolate(linear(), zoom(), stop(14.5f, 0.6f), stop(17, 1f))
                    ),
                ).apply { minZoom = 14.5f }
            )
            // Road incidents on the route: above the line, under the arrow. They shrink away when far off.
            style.addSource(GeoJsonSource(INCIDENT_SRC))
            style.addLayer(
                SymbolLayer(INCIDENT_LAYER, INCIDENT_SRC).withProperties(
                    iconImage(get("icon")), iconAllowOverlap(true), iconIgnorePlacement(true),
                    org.maplibre.android.style.layers.PropertyFactory.iconSize(
                        interpolate(linear(), zoom(), stop(11, 0.55f), stop(15, 0.85f), stop(17, 1f))
                    ),
                )
            )
            style.addSource(GeoJsonSource(PLAYER_SRC))
            style.addLayer(
                SymbolLayer("player", PLAYER_SRC).withProperties(
                    iconImage("player"),
                    iconRotate(Expression.get("bearing")),
                    iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(true),
                )
            )
            applySettings(style)
            updateParked(style)
            onReady(style)
        }
    }

    /** Re-apply user options that live in the style (call again when Settings.changed fires). */
    /**
     * Buildings that rise up in the eye-level turn view (hidden the rest of the time).
     * Same color as the theme's flat buildings, a touch lighter so dark themes still show them.
     */
    private fun addBuildings3d(style: Style) {
        val flat = style.getLayerAs<org.maplibre.android.style.layers.FillLayer>("building") ?: return
        val base = runCatching { android.graphics.Color.parseColor(flat.fillColor.value) }.getOrDefault(0xFF808080.toInt())
        val lift = { ch: Int -> ch + ((255 - ch) * 0.18).toInt() }
        val color = android.graphics.Color.rgb(
            lift(android.graphics.Color.red(base)), lift(android.graphics.Color.green(base)), lift(android.graphics.Color.blue(base)),
        )
        val layer = org.maplibre.android.style.layers.FillExtrusionLayer(BUILDINGS_3D, flat.sourceId).apply {
            sourceLayer = flat.sourceLayer
            minZoom = 15f
            setProperties(
                org.maplibre.android.style.layers.PropertyFactory.fillExtrusionColor(color),
                org.maplibre.android.style.layers.PropertyFactory.fillExtrusionHeight(coalesce(get("render_height"), literal(8))),
                org.maplibre.android.style.layers.PropertyFactory.fillExtrusionBase(coalesce(get("render_min_height"), literal(0))),
                org.maplibre.android.style.layers.PropertyFactory.fillExtrusionOpacity(0f),
                visibility(Property.NONE),
            )
            fillExtrusionOpacityTransition = org.maplibre.android.style.layers.TransitionOptions(700, 0)
        }
        // Under the street names, above the roads (so buildings stand up out of the map).
        if (style.getLayer("road-label") != null) style.addLayerBelow(layer, "road-label") else style.addLayer(layer)
    }

    /** Raise (0..1 of the way) or flatten the 3D buildings. */
    private fun setBuildings3d(style: Style, amount: Double) {
        val layer = style.getLayer(BUILDINGS_3D) ?: return
        layer.setProperties(
            org.maplibre.android.style.layers.PropertyFactory.fillExtrusionOpacity((0.9 * amount).toFloat()),
            visibility(if (amount > 0.0) Property.VISIBLE else Property.NONE),
        )
    }

    fun applySettings(style: Style) {
        style.getLayer(TRAFFIC_LAYER)?.setProperties(
            visibility(if (Settings.traffic.value) Property.VISIBLE else Property.NONE)
        )
    }

    /**
     * TomTom live flow tiles, GTA-style: only slow/jammed major roads glow orange->red,
     * closures dark red. Free-flowing roads stay untouched.
     *
     * maxZoom 14 = tiles get overzoomed at street level -> far fewer requests.
     * MapLibre re-fetches visible tiles on its own when TomTom's Cache-Control expires,
     * so the overlay stays live with no manual refresh.
     */
    private fun addTraffic(style: Style) {
        val url = "https://api.tomtom.com/maps/orbis/traffic/flow/vector/tile/{z}/{x}/{y}" +
            "?apiVersion=2&key=${BuildConfig.TOMTOM_KEY}"
        val tiles = TileSet("2.2.0", url).apply {
            setMinZoom(5f)
            setMaxZoom(14f)
        }
        style.addSource(VectorSource(TRAFFIC_SRC, tiles))

        val speed = coalesce(get("relative_speed"), literal(1.0))
        val majorRoad = match(
            get("road_category"), literal(false),
            stop("motorway", true), stop("motorway_link", true),
            stop("trunk", true), stop("trunk_link", true),
            stop("primary", true), stop("primary_link", true),
            stop("secondary", true), stop("secondary_link", true),
            stop("tertiary", true),
        )
        val layer = LineLayer(TRAFFIC_LAYER, TRAFFIC_SRC)
            .withSourceLayer("Traffic flow")
            .withFilter(all(majorRoad, any(has("road_closure"), lt(speed, literal(0.6)))))
            .withProperties(
                lineColor(
                    switchCase(
                        has("road_closure"), color(0xFF6E0000.toInt()),
                        interpolate(
                            linear(), speed,
                            stop(0.0, color(0xFFFF1A1A.toInt())),
                            stop(0.35, color(0xFFFF3B30.toInt())),
                            stop(0.6, color(0xFFFF9F1C.toInt())),
                        ),
                    )
                ),
                lineWidth(interpolate(linear(), zoom(), stop(10, 2.5f), stop(16, 7f), stop(18, 12f))),
                lineBlur(1.5f),
                lineOpacity(0.85f),
                lineCap(Property.LINE_CAP_ROUND),
                lineJoin(Property.LINE_JOIN_ROUND),
            )
        // Above roads, below street names.
        style.addLayerBelow(layer, "road-label")
    }

    fun updateRoute(style: Style, route: Route?) {
        val src = style.getSourceAs<GeoJsonSource>(ROUTE_SRC) ?: return
        val dest = style.getSourceAs<GeoJsonSource>(DEST_SRC)
        val alt = style.getSourceAs<GeoJsonSource>(ALT_SRC)
        val labels = style.getSourceAs<GeoJsonSource>(ALT_LABEL_SRC)
        val empty = FeatureCollection.fromFeatures(emptyList())
        // Previewing choices: draw those instead of the route being driven.
        val preview = dev.austin.gamemaps.nav.NavState.preview.value
        if (preview != null) {
            src.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(preview.route.points)))
            alt?.setGeoJson(FeatureCollection.fromFeatures(preview.routes.mapIndexedNotNull { i, r ->
                if (i == preview.selected) null
                else Feature.fromGeometry(LineString.fromLngLats(r.points)).apply { addNumberProperty("i", i) }
            }))
            labels?.setGeoJson(FeatureCollection.fromFeatures(
                if (preview.routes.size < 2) emptyList()
                else preview.routes.mapIndexed { i, r ->
                    Feature.fromGeometry(labelPoint(r, preview.routes - r)).apply {
                        addStringProperty("label", formatMinutes(r.durationS))
                        addBooleanProperty("sel", i == preview.selected)
                    }
                }
            ))
            dest?.setGeoJson(Feature.fromGeometry(preview.place.point))
            return
        }
        alt?.setGeoJson(empty); labels?.setGeoJson(empty)
        if (route == null || route.points.isEmpty()) {
            src.setGeoJson(empty); dest?.setGeoJson(empty)
        } else {
            val loc = dev.austin.gamemaps.nav.NavState.location.value
            drawDriven(style, route, loc?.latitude, loc?.longitude)
            // Destination plus any stops on the way share the destination marker.
            val marks = (dev.austin.gamemaps.nav.NavState.stops.value.map { it.point } + route.points.last())
                .map { Feature.fromGeometry(it) }
            dest?.setGeoJson(FeatureCollection.fromFeatures(marks))
        }
    }

    /** Per map style: the route the line was last cut on, and where (keeps the next search local). */
    private class Trim(var route: Route? = null, var hint: Int = -1) {
        /** While a new route draws itself out: how many meters of it to show (infinite = all). */
        var reveal = Double.POSITIVE_INFINITY
        var anim: android.animation.ValueAnimator? = null
        var lat: Double? = null; var lon: Double? = null
    }
    private val trims = java.util.WeakHashMap<Style, Trim>()

    /**
     * Draws the route being driven from the arrow onward, so the line starts right under it and the
     * part behind you disappears as you go. Called on every arrow move and whenever the route changes.
     */
    private fun drawDriven(style: Style, route: Route, lat: Double?, lon: Double?) {
        val src = style.getSourceAs<GeoJsonSource>(ROUTE_SRC) ?: return
        val t = trims.getOrPut(style) { Trim() }
        if (t.route !== route) { t.route = route; t.hint = -1 }
        t.lat = lat; t.lon = lon
        var line = if (lat == null || lon == null) route.points else {
            val here = Point.fromLngLat(lon, lat)
            val cut = RouteTrim.locate(route.points, here, t.hint)
            if (cut == null) route.points else { t.hint = cut.segment; RouteTrim.ahead(route.points, here, cut) }
        }
        if (t.reveal.isFinite()) line = RouteTrim.prefix(line, t.reveal)
        if (line.size < 2) src.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        else src.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(line)))
    }

    /** Draw the license plate cameras along the route (empty list clears them). */
    fun updateCameras(style: Style, list: List<dev.austin.gamemaps.nav.RouteCamera>) {
        val src = style.getSourceAs<GeoJsonSource>(CAMERA_SRC) ?: return
        src.setGeoJson(FeatureCollection.fromFeatures(list.map { Feature.fromGeometry(it.point) }))
    }

    /** Draw the traffic lights and stop signs still ahead on the route (empty list clears them). */
    fun updateSignals(style: Style, list: List<dev.austin.gamemaps.nav.RouteSignal>) {
        val src = style.getSourceAs<GeoJsonSource>(SIGNAL_SRC) ?: return
        src.setGeoJson(FeatureCollection.fromFeatures(list.map { s ->
            Feature.fromGeometry(s.point).apply { addStringProperty("icon", s.kind.icon) }
        }))
    }

    /** Draw the incidents still ahead on the route (empty list clears them). */
    fun updateIncidents(style: Style, list: List<dev.austin.gamemaps.nav.RouteIncident>) {
        val src = style.getSourceAs<GeoJsonSource>(INCIDENT_SRC) ?: return
        src.setGeoJson(FeatureCollection.fromFeatures(list.map { ri ->
            Feature.fromGeometry(ri.point).apply {
                addStringProperty("icon", ri.incident.kind.icon)
                addStringProperty("id", ri.incident.id)
            }
        }))
    }

    /**
     * A new trip: the line shoots out from the car to the destination. It starts slow near you and
     * speeds up exponentially, so it reads well both zoomed in and zoomed out on a long trip.
     */
    fun revealRoute(style: Style, route: Route, ms: Long = 1400) {
        val t = trims.getOrPut(style) { Trim() }
        t.anim?.cancel()
        val total = route.cumulativeM.lastOrNull()?.takeIf { it > 0 } ?: return
        t.reveal = 0.0
        t.anim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { a ->
                if (dev.austin.gamemaps.nav.NavState.route.value !== route || !style.isFullyLoaded) {
                    t.reveal = Double.POSITIVE_INFINITY; a.cancel(); return@addUpdateListener
                }
                t.reveal = Math.pow(total + 1.0, (a.animatedValue as Float).toDouble()) - 1.0
                runCatching { drawDriven(style, route, t.lat, t.lon) }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) {
                    t.reveal = Double.POSITIVE_INFINITY
                    if (dev.austin.gamemaps.nav.NavState.route.value === route && style.isFullyLoaded) {
                        runCatching { drawDriven(style, route, t.lat, t.lon) }
                    }
                }
            })
            start()
        }
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * Pulses the destination ring: snap small and bright, then grow and fade over ~1.3 s, repeat.
     * Uses MapLibre's own paint transitions, so it's a property change every ~1.6 s, not every frame.
     * Stops by itself once this style is replaced (theme change, car screen closed).
     */
    private fun startPulse(style: Style) {
        main.post(object : Runnable {
            var expand = false
            override fun run() {
                val layer = runCatching {
                    if (style.isFullyLoaded) style.getLayerAs<org.maplibre.android.style.layers.CircleLayer>(DEST_PULSE) else null
                }.getOrNull() ?: return
                val nav = dev.austin.gamemaps.nav.NavState
                if (nav.route.value == null && nav.preview.value == null) { main.postDelayed(this, 2000); return }
                val ms = if (expand) 1300L else 0L
                layer.circleRadiusTransition = org.maplibre.android.style.layers.TransitionOptions(ms, 0)
                layer.circleOpacityTransition = org.maplibre.android.style.layers.TransitionOptions(ms, 0)
                layer.setProperties(
                    org.maplibre.android.style.layers.PropertyFactory.circleRadius(if (expand) 30f else 7f),
                    org.maplibre.android.style.layers.PropertyFactory.circleOpacity(if (expand) 0f else 0.5f),
                )
                expand = !expand
                main.postDelayed(this, if (expand) 80 else 1500)
            }
        })
    }

    /** Show (or remove) the parked-car marker. */
    fun updateParked(style: Style) {
        val src = style.getSourceAs<GeoJsonSource>(PARK_SRC) ?: return
        val spot = dev.austin.gamemaps.nav.Parking.spot.value
        if (spot == null) src.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        else src.setGeoJson(Feature.fromGeometry(spot.point))
    }

    /** Glide to a point, flat and north-up (e.g. "show my car"). */
    fun lookAt(map: MapLibreMap, p: Point, zoom: Double = 16.5) {
        cams.remove(map)
        map.animateCamera(CameraUpdateFactory.newCameraPosition(
            CameraPosition.Builder().target(LatLng(p.latitude(), p.longitude())).zoom(zoom).bearing(0.0).tilt(0.0).build()
        ), 900)
    }

    /** Where to put a route's time label: the point farthest from the other choices. */
    private fun labelPoint(r: Route, others: List<Route>): Point {
        val pts = r.points
        if (pts.size < 3 || others.isEmpty()) return pts[pts.size / 2]
        val otherPts = others.flatMap { o -> o.points.filterIndexed { i, _ -> i % maxOf(1, o.points.size / 300) == 0 } }
        var best = pts[pts.size / 2]; var bestD = -1.0
        val stepN = maxOf(1, pts.size / 60)
        // Stay off the very ends, where all choices meet.
        for (i in (pts.size / 10) until (pts.size * 9 / 10) step stepN) {
            val p = pts[i]
            val d = otherPts.minOf { metersBetween(p.latitude(), p.longitude(), it.latitude(), it.longitude()) }
            if (d > bestD) { bestD = d; best = p }
        }
        return best
    }

    private fun formatMinutes(s: Double): String {
        val m = Math.round(s / 60.0).toInt().coerceAtLeast(1)
        return if (m < 60) "$m min" else "${m / 60} h ${m % 60}"
    }

    /** Frame every route choice, flat and north-up (route preview). [padding] = l, t, r, b px. */
    fun showOverview(map: MapLibreMap, points: List<Point>, padding: IntArray) {
        if (points.size < 2) return
        cams.remove(map)
        val b = org.maplibre.android.geometry.LatLngBounds.Builder()
        points.forEach { b.include(LatLng(it.latitude(), it.longitude())) }
        val bounds = runCatching { b.build() }.getOrNull() ?: return
        map.animateCamera(
            CameraUpdateFactory.newLatLngBounds(bounds, 0.0, 0.0, padding[0], padding[1], padding[2], padding[3]),
            900,
        )
    }

    /**
     * Themed POI markers from the base tiles' `poi` layer. Parking is everywhere downtown,
     * so it only shows when zoomed right in.
     */
    private fun addPois(style: Style) {
        if (style.getSource("omt") == null) return
        val byClass = ThemeArt.POI_CATEGORIES.flatMap { (cat, classes) -> classes.map { it to "poi-$cat" } }
        val image = match(
            get("class"), literal(""),
            *byClass.map { (cls, img) -> stop(cls, img) }.toTypedArray(),
        )
        fun classFilter(include: (String) -> Boolean) = match(
            get("class"), literal(false),
            *byClass.filter { include(it.first) }.map { stop(it.first, true) }.toTypedArray(),
        )
        fun layer(id: String, minZoom: Float, filter: Expression) =
            SymbolLayer(id, "omt").withSourceLayer("poi").withFilter(filter).withProperties(
                iconImage(image),
                iconSize(interpolate(linear(), zoom(), stop(15, 0.75f), stop(18, 1.1f))),
                iconPadding(6f),
            ).also { it.minZoom = minZoom }
        style.addLayer(layer("poi-icons", 15f, classFilter { it != "parking" }))
        style.addLayer(layer("poi-parking", 17f, classFilter { it == "parking" }))
    }

    /**
     * Follow cam: heading-up (or north-up), zooming out with speed like the GTA radar.
     * [padding] = left, top, right, bottom in px; the player sits centered in what's left.
     */
    /** Last camera/arrow state per map (phone and car each have one), to skip jittery updates. */
    private class CamState {
        var level = 17
        var bearing = Double.NaN
        var zoom = Double.NaN
        var tilt = 0.0
        var nearTurn = false
        /** Eye-level turn view: where it began (latched), last distance seen, current amount 0..1. */
        var turnStart = Double.NaN
        var lastToTurn = Double.NaN
        var eye = 0.0
        var fresh = true
        var lat = 0.0; var lon = 0.0
        var padding: DoubleArray? = null
        var arrowLat = 0.0; var arrowLon = 0.0; var arrowHeading = Float.NaN
        /** Play the start-of-trip swoop on the next update. */
        var intro = false
        /** A camera move (swoop, arrival orbit) is playing: leave the camera alone until then. */
        var holdUntil = 0L
    }
    private val cams = java.util.WeakHashMap<MapLibreMap, CamState>()

    fun updatePlayer(
        style: Style, map: MapLibreMap, loc: Location, heading: Float,
        zoomBias: Double = 0.0, padding: DoubleArray? = null,
        moveCamera: Boolean = true,
        /** Auto-zoom level at highway speed (the car screen stays a little closer than the phone). */
        highwayZoom: Double = 15.4,
    ) {
        val c = cams.getOrPut(map) { CamState() }
        // Arrow: only touch the source when it actually moved/turned (each update re-runs label placement).
        if (metersBetween(c.arrowLat, c.arrowLon, loc.latitude, loc.longitude) > 0.3 ||
            c.arrowHeading.isNaN() || abs(angleDiff(heading.toDouble(), c.arrowHeading.toDouble())) >= 1.0
        ) {
            val f = Feature.fromGeometry(Point.fromLngLat(loc.longitude, loc.latitude))
            f.addNumberProperty("bearing", heading)
            style.getSourceAs<GeoJsonSource>(PLAYER_SRC)?.setGeoJson(f)
            c.arrowLat = loc.latitude; c.arrowLon = loc.longitude; c.arrowHeading = heading
            // Keep the route line starting right under the arrow.
            val nav = dev.austin.gamemaps.nav.NavState
            val r = nav.route.value
            if (r != null && nav.preview.value == null) drawDriven(style, r, loc.latitude, loc.longitude)
        }
        if (!moveCamera) return  // user is looking around; just move the arrow
        if (System.currentTimeMillis() < c.holdUntil && dev.austin.gamemaps.nav.NavState.route.value != null) return

        // Auto-zoom with hysteresis so speed hovering near a threshold doesn't bounce the zoom
        // (every zoom change reshuffles which street names fit).
        val sp = loc.speed
        c.level = when (c.level) {
            17 -> if (sp > 9f) 16 else 17
            16 -> if (sp < 6f) 17 else if (sp > 22f) 15 else 16
            else -> if (sp < 17f) 16 else 15
        }
        val baseZoom = when {
            !Settings.autoZoom.value -> 16.0
            c.level == 17 -> 17.0   // city speeds
            c.level == 16 -> 16.0   // ~20-50 mph
            else -> highwayZoom     // highway; kept off 15.0 where place icons switch on/off
        }
        // Driving view: closer and tilted to look down the road, and closer still coming up on a turn.
        val driving = Settings.drivingView.value && dev.austin.gamemaps.nav.NavState.route.value != null
        val toTurn = dev.austin.gamemaps.nav.NavState.distanceToNext.value
        val instruction = dev.austin.gamemaps.nav.NavState.instruction.value
        // Eye-level turn view: starts ~14 s out, tilts all the way and swoops in, eases back after.
        // A jump in distance means a new step (turn done) or a reroute: start over.
        if (toTurn == null || (!c.lastToTurn.isNaN() && toTurn > c.lastToTurn + 60.0)) c.turnStart = Double.NaN
        c.lastToTurn = toTurn ?: Double.NaN
        val turnView = driving && Settings.turnView.value
        if (turnView && c.turnStart.isNaN() && toTurn != null && TurnView.isTurn(instruction) &&
            toTurn < TurnView.startM(sp.toDouble())
        ) c.turnStart = TurnView.startM(sp.toDouble())
        val eye = if (turnView) TurnView.amount(toTurn, c.turnStart, instruction) else 0.0
        if (eye != c.eye) { setBuildings3d(style, eye); c.eye = eye }
        // Without the eye-level view: the older, smaller nudge in for the last stretch before a turn.
        c.nearTurn = driving && !turnView && toTurn != null && if (c.nearTurn) toTurn < 260.0 else toTurn < 160.0 && sp < 25f
        val zoom = baseZoom + zoomBias + (if (driving) 0.6 else 0.0) + (if (c.nearTurn) 0.5 else 0.0) +
            TurnView.EXTRA_ZOOM * eye
        val tilt = if (driving) 50.0 + TurnView.EXTRA_TILT * eye else 0.0

        // Ignore tiny heading wobbles: rotating the map re-places every label.
        var bearing = if (Settings.northUp.value) 0.0 else heading.toDouble()
        if (!c.bearing.isNaN() && abs(angleDiff(bearing, c.bearing)) < (if (driving) 2.5 else 4.0)) bearing = c.bearing

        // Parked or GPS jitter: nothing meaningful changed, leave the camera alone.
        val moved = metersBetween(c.lat, c.lon, loc.latitude, loc.longitude)
        if (moved < 1.5 && bearing == c.bearing && zoom == c.zoom && tilt == c.tilt &&
            (padding?.contentEquals(c.padding) ?: (c.padding == null))
        ) return
        c.bearing = bearing; c.zoom = zoom; c.tilt = tilt; c.lat = loc.latitude; c.lon = loc.longitude; c.padding = padding?.copyOf()

        val cam = CameraPosition.Builder()
            .target(LatLng(loc.latitude, loc.longitude))
            .bearing(bearing)
            .zoom(zoom)
            .tilt(tilt)
        padding?.let { cam.padding(it) }
        // Linear glide lasting about one GPS fix, so the map moves and turns continuously with you
        // instead of easing in and out every second. Big jumps (re-center) get a softer ease.
        val jump = moved > 120 || c.fresh
        c.fresh = false
        if (c.intro) { c.intro = false; swoop(map, cam.build(), c); return }
        map.easeCamera(CameraUpdateFactory.newCameraPosition(cam.build()), if (jump) 900 else 1050, jump)
    }

    /** Forget the camera state so the next update always moves (e.g. Re-center). A pending swoop survives. */
    fun resetCamera(map: MapLibreMap) {
        val intro = cams[map]?.intro == true
        cams.remove(map)
        if (intro) cams[map] = CamState().also { it.intro = true }
    }

    /** The next camera update plays the start-of-trip swoop instead of a plain glide. */
    fun playIntro(map: MapLibreMap) {
        cams[map] = CamState().also { it.intro = true }
    }

    /**
     * Start of a trip: rise up over your spot (flat, turned a little off your heading), then swoop down
     * behind the arrow into the driving view. Coming from the route overview it's one long swoop down.
     */
    private fun swoop(map: MapLibreMap, target: CameraPosition, c: CamState) {
        val now = map.cameraPosition
        val swoopMs = 2100
        val rise = now.zoom > target.zoom - 2.0
        val riseMs = if (rise) 750 else 0
        c.holdUntil = System.currentTimeMillis() + riseMs + swoopMs + 150
        val down = { map.animateCamera(CameraUpdateFactory.newCameraPosition(target), swoopMs) }
        if (!rise) { down(); return }
        val high = CameraPosition.Builder()
            .target(target.target)
            .zoom(target.zoom - 2.6)
            .tilt(0.0)
            .bearing(target.bearing - 45.0)
        target.padding?.let { high.padding(it) }
        map.easeCamera(CameraUpdateFactory.newCameraPosition(high.build()), riseMs, true, object : MapLibreMap.CancelableCallback {
            override fun onFinish() = down()
            override fun onCancel() {}
        })
    }

    /**
     * You've arrived: glide in over the destination with the 3D buildings up, then slowly circle it
     * while the arrival card is showing. Normal following resumes when the route ends.
     */
    fun playArrival(style: Style, map: MapLibreMap, p: Point) {
        val c = cams.getOrPut(map) { CamState() }
        c.holdUntil = System.currentTimeMillis() + 9000
        setBuildings3d(style, 1.0); c.eye = 1.0
        val now = map.cameraPosition
        val over = CameraPosition.Builder()
            .target(LatLng(p.latitude(), p.longitude()))
            .zoom(kotlin.math.max(now.zoom, 17.0))
            .tilt(55.0)
            .bearing(now.bearing)
        now.padding?.let { over.padding(it) }
        val first = over.build()
        map.easeCamera(CameraUpdateFactory.newCameraPosition(first), 1300, true, object : MapLibreMap.CancelableCallback {
            override fun onFinish() {
                val around = CameraPosition.Builder(first).bearing(first.bearing + 75.0).build()
                map.easeCamera(CameraUpdateFactory.newCameraPosition(around), 7000, false)
            }
            override fun onCancel() {}
        })
    }

    private fun angleDiff(a: Double, b: Double): Double = ((a - b + 540.0) % 360.0) - 180.0

    private fun metersBetween(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val k = cos(Math.toRadians(lat2))
        return hypot((lon2 - lon1) * k * 111_320.0, (lat2 - lat1) * 110_540.0)
    }
}
