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
import org.maplibre.android.style.sources.ImageSource
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.PropertyFactory.rasterOpacity
import org.maplibre.android.style.layers.PropertyFactory.rasterFadeDuration
import dev.austin.gamemaps.weather.Clouds
import dev.austin.gamemaps.weather.Weather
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
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.expressions.Expression.lineProgress
import org.maplibre.android.style.expressions.Expression.step
import org.maplibre.android.style.layers.PropertyFactory.lineGradient
import org.maplibre.android.style.layers.PropertyFactory.textOffset
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/** Shared map setup for phone + car: game style, purple waypoint route, player arrow, follow camera. */
object MapStyler {
    private const val ROUTE_SRC = "route-src"
    private const val TRAFFIC_SRC = "traffic-src"
    const val TRAFFIC_LAYER = "traffic"
    const val BUILDINGS_3D = "buildings-3d"
    /** Style layers holding drivable roads (queried for snap-to-road). */
    val ROAD_LAYERS = arrayOf("road-minor", "road-major", "road-motorway")
    private const val NEARBY_SRC = "nearby-src"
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
            add3dBuildings(context, style, theme)
            if (RouteClient.hasTraffic) addTraffic(style)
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
            // Line metrics let the route be "eaten" behind you with a gradient cut (no re-upload per frame).
            style.addSource(GeoJsonSource(ROUTE_SRC, GeoJsonOptions().withLineMetrics(true)))
            style.addLayer(
                LineLayer(ROUTE_CASING_LAYER, ROUTE_SRC).withProperties(
                    lineColor(theme.routeCasing), lineWidth(11f),
                    lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
                )
            )
            style.addLayer(
                LineLayer(ROUTE_LAYER, ROUTE_SRC).withProperties(
                    lineColor(theme.routeColor), lineWidth(7f),
                    lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
                )
            )
            routeColors = theme.routeColor to theme.routeCasing
            setRouteProgress(style, 0.0)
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
            // Nearby places listed on the car screen (it can't tap map icons): the highlighted one is bigger.
            style.addSource(GeoJsonSource(NEARBY_SRC))
            style.addLayer(
                SymbolLayer("nearby", NEARBY_SRC).withProperties(
                    iconImage("dest"),
                    iconSize(switchCase(get("sel"), literal(1.15f), literal(0.6f))),
                    iconAllowOverlap(true), iconIgnorePlacement(true),
                    textField(get("n")), textFont(arrayOf("Noto Sans Bold")), textSize(13f),
                    textColor(color(theme.hud.text)), textHaloColor(theme.hud.card or 0xFF000000.toInt()),
                    textHaloWidth(2f), textOffset(arrayOf(0f, 1.6f)), textAllowOverlap(true),
                )
            )
            // The player marker is a view over the map (see MapDriver), not a style layer.
            applySettings(style)
            updateParked(style)
            updateClouds(style)
            onReady(style)
        }
    }

    /** Re-apply user options that live in the style (call again when Settings.changed fires). */
    /** Extruded buildings from OpenMapTiles heights, in the theme's building color, under the labels. */
    private fun add3dBuildings(context: Context, style: Style, theme: MapTheme) {
        if (style.getLayer("building") == null) return
        val base = ThemePalette.of(context, theme).building
        val wall = android.graphics.Color.rgb(
            (android.graphics.Color.red(base) * 1.15 + 12).toInt().coerceAtMost(255),
            (android.graphics.Color.green(base) * 1.15 + 12).toInt().coerceAtMost(255),
            (android.graphics.Color.blue(base) * 1.15 + 12).toInt().coerceAtMost(255),
        )
        val layer = org.maplibre.android.style.layers.FillExtrusionLayer(BUILDINGS_3D, "omt")
            .withSourceLayer("building")
            .withProperties(
                org.maplibre.android.style.layers.PropertyFactory.fillExtrusionColor(wall),
                org.maplibre.android.style.layers.PropertyFactory.fillExtrusionHeight(
                    coalesce(get("render_height"), literal(8))),
                org.maplibre.android.style.layers.PropertyFactory.fillExtrusionBase(
                    coalesce(get("render_min_height"), literal(0))),
                org.maplibre.android.style.layers.PropertyFactory.fillExtrusionOpacity(0.85f),
                visibility(if (Settings.buildings3d.value) Property.VISIBLE else Property.NONE),
            )
        layer.minZoom = 15f
        if (style.getLayer("road-label") != null) style.addLayerBelow(layer, "road-label") else style.addLayer(layer)
    }

    fun applySettings(style: Style) {
        style.getLayer(BUILDINGS_3D)?.setProperties(
            visibility(if (Settings.buildings3d.value) Property.VISIBLE else Property.NONE)
        )
        style.getLayer(TRAFFIC_LAYER)?.setProperties(
            visibility(if (Settings.traffic.value) Property.VISIBLE else Property.NONE)
        )
        updateClouds(style)
    }

    private const val CLOUD_SRC = "clouds-src"
    private const val CLOUD_LAYER = "clouds"

    /**
     * Real satellite clouds ([Clouds]) over the land, under labels and the route. Strong when
     * zoomed out, gone by street zoom (the picture is ~2 km a pixel). Call when the picture or
     * settings change; hides itself on themes without live weather.
     */
    fun updateClouds(style: Style) {
        if (!style.isFullyLoaded) return
        val m = Clouds.mosaic.value
        if (!Weather.enabled || m == null) {
            style.getLayer(CLOUD_LAYER)?.setProperties(visibility(Property.NONE))
            return
        }
        val src = style.getSourceAs<ImageSource>(CLOUD_SRC)
        if (src == null) {
            style.addSource(ImageSource(CLOUD_SRC, m.quad, m.bitmap))
            val layer = RasterLayer(CLOUD_LAYER, CLOUD_SRC).withProperties(
                rasterOpacity(interpolate(linear(), zoom(), stop(4, 0.95f), stop(9, 0.85f), stop(11, 0.55f), stop(12.5, 0f))),
                rasterFadeDuration(0f),
            )
            if (style.getLayer("road-label") != null) style.addLayerBelow(layer, "road-label") else style.addLayer(layer)
        } else {
            src.setCoordinates(m.quad)
            src.setImage(m.bitmap)
        }
        style.getLayer(CLOUD_LAYER)?.setProperties(visibility(Property.VISIBLE))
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

    // --- route trail ---

    private const val ROUTE_LAYER = "route"
    private const val ROUTE_CASING_LAYER = "route-casing"
    private var routeColors = "#ffffff" to "#000000"

    /**
     * Hide the first [fraction] (0..1, by line length as the map measures it) of the route line:
     * the part you've already driven disappears under the vehicle.
     */
    fun setRouteProgress(style: Style, fraction: Double) {
        val (line, casing) = routeColors
        val f = fraction.coerceIn(0.0, 1.0).toFloat()
        fun cut(c: String): Expression =
            if (f <= 0f) interpolate(linear(), lineProgress(), stop(0f, color(android.graphics.Color.parseColor(c))), stop(1f, color(android.graphics.Color.parseColor(c))))
            else step(lineProgress(), color(0x00000000), stop(f, color(android.graphics.Color.parseColor(c))))
        style.getLayer(ROUTE_LAYER)?.setProperties(lineGradient(cut(line)))
        style.getLayer(ROUTE_CASING_LAYER)?.setProperties(lineGradient(cut(casing)))
    }

    /** Cumulative Web-Mercator length along a route (what the map's line-progress measures). */
    private val mercCache = java.util.WeakHashMap<Route, DoubleArray>()
    private fun mercCum(r: Route): DoubleArray = mercCache.getOrPut(r) {
        val pts = r.points
        val out = DoubleArray(pts.size)
        fun my(lat: Double) = Math.log(Math.tan(Math.PI / 4 + Math.toRadians(lat) / 2))
        for (i in 1 until pts.size) {
            val dx = Math.toRadians(pts[i].longitude() - pts[i - 1].longitude())
            val dy = my(pts[i].latitude()) - my(pts[i - 1].latitude())
            out[i] = out[i - 1] + hypot(dx, dy)
        }
        out
    }

    /** How far along [r] (0..1, Mercator length) the vehicle pose is. */
    fun routeFraction(r: Route, p: dev.austin.gamemaps.nav.Motion.Pose): Double {
        val pts = r.points
        if (pts.size < 2) return 0.0
        val cum = mercCum(r)
        val total = cum.last().takeIf { it > 0 } ?: return 0.0
        val (i, t) = if (p.routeIndex in 0 until pts.size - 1) p.routeIndex to p.routeT else {
            val pr = dev.austin.gamemaps.nav.Geo.project(p.lat, p.lon, pts) ?: return 0.0
            if (pr.distanceM > 60) return 0.0 // off the route: show all of it
            pr.index to pr.t
        }
        return (cum[i] + (cum[i + 1] - cum[i]) * t) / total
    }

    /** Places listed on the car's nearby screen; [selected] is drawn bigger. Empty list clears. */
    fun updateNearby(style: Style, places: List<dev.austin.gamemaps.nav.Place>, selected: Int) {
        val src = style.getSourceAs<GeoJsonSource>(NEARBY_SRC) ?: return
        src.setGeoJson(FeatureCollection.fromFeatures(places.mapIndexed { i, p ->
            Feature.fromGeometry(p.point).apply {
                addBooleanProperty("sel", i == selected)
                addStringProperty("n", "${i + 1}")
            }
        }))
    }

    /** Glide back onto the vehicle (the next frames follow again). */
    fun resetCamera(map: MapLibreMap) { MapDriver.of(map)?.recenter() }

    private fun angleDiff(a: Double, b: Double): Double = ((a - b + 540.0) % 360.0) - 180.0

    private fun metersBetween(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val k = cos(Math.toRadians(lat2))
        return hypot((lon2 - lon1) * k * 111_320.0, (lat2 - lat1) * 110_540.0)
    }
}
