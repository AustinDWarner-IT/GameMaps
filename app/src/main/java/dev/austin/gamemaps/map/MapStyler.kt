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
            ThemeArt.poiIcons(theme, density).forEach { (name, bmp) -> style.addImage(name, bmp) }
            addPois(style)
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
            src.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(route.points)))
            // Destination plus any stops on the way share the destination marker.
            val marks = (dev.austin.gamemaps.nav.NavState.stops.value.map { it.point } + route.points.last())
                .map { Feature.fromGeometry(it) }
            dest?.setGeoJson(FeatureCollection.fromFeatures(marks))
        }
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
        var fresh = true
        var lat = 0.0; var lon = 0.0
        var padding: DoubleArray? = null
        var arrowLat = 0.0; var arrowLon = 0.0; var arrowHeading = Float.NaN
    }
    private val cams = java.util.WeakHashMap<MapLibreMap, CamState>()

    fun updatePlayer(
        style: Style, map: MapLibreMap, loc: Location, heading: Float,
        zoomBias: Double = 0.0, padding: DoubleArray? = null,
        moveCamera: Boolean = true,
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
        }
        if (!moveCamera) return  // user is looking around; just move the arrow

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
            else -> 15.4            // highway; kept off 15.0 where place icons switch on/off
        }
        // Driving view: closer and tilted to look down the road, and closer still coming up on a turn.
        val driving = Settings.drivingView.value && dev.austin.gamemaps.nav.NavState.route.value != null
        val toTurn = dev.austin.gamemaps.nav.NavState.distanceToNext.value
        c.nearTurn = driving && toTurn != null && if (c.nearTurn) toTurn < 260.0 else toTurn < 160.0 && sp < 25f
        val zoom = baseZoom + zoomBias + (if (driving) 0.6 else 0.0) + (if (c.nearTurn) 0.5 else 0.0)
        val tilt = if (driving) 50.0 else 0.0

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
        map.easeCamera(CameraUpdateFactory.newCameraPosition(cam.build()), if (jump) 900 else 1050, jump)
    }

    /** Forget the camera state so the next update always moves (e.g. Re-center). */
    fun resetCamera(map: MapLibreMap) { cams.remove(map) }

    private fun angleDiff(a: Double, b: Double): Double = ((a - b + 540.0) % 360.0) - 180.0

    private fun metersBetween(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val k = cos(Math.toRadians(lat2))
        return hypot((lon2 - lon1) * k * 111_320.0, (lat2 - lat1) * 110_540.0)
    }
}
