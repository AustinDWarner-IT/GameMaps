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
import org.maplibre.android.style.layers.PropertyFactory.textOffset
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/** Shared map setup for phone + car: game style, purple waypoint route, player arrow, follow camera. */
object MapStyler {
    private const val ROUTE_SRC = "route-src"
    private const val ROUTE_FAR_SRC = "route-far-src"
    private const val TRAFFIC_SRC = "traffic-src"
    const val TRAFFIC_LAYER = "traffic"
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
    private const val BUILDINGS_3D = "buildings-3d"
    private const val DEST_PULSE = "dest-pulse"
    private const val SIGNAL_SRC = "signal-src"
    private const val CAMERA_SRC = "camera-src"
    private const val INCIDENT_SRC = "incident-src"
    private const val WEATHER_SRC = "route-weather-src"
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
            style.addImage("dest", ThemeArt.destination(theme, density))
            style.addImage("parked", ThemeArt.parked(theme, density))
            style.addImage("plate-camera", ThemeArt.plateCamera(density))
            style.addImage(dev.austin.gamemaps.nav.SignalKind.LIGHT.icon, ThemeArt.trafficLight(density))
            style.addImage(dev.austin.gamemaps.nav.SignalKind.STOP.icon, ThemeArt.stopSign(density))
            dev.austin.gamemaps.nav.IncidentKind.entries.forEach { style.addImage(it.icon, ThemeArt.incident(theme, it, density)) }
            dev.austin.gamemaps.weather.WeatherKind.entries.forEach { style.addImage(it.icon, ThemeArt.weather(theme, it, density)) }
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
            // Two pieces: a short one starting under the vehicle, redrawn as you move, and the long rest,
            // redrawn only every couple of kilometers. (Cutting one line with a gradient instead is only
            // accurate to 1/256 of the trip: ~125 m on a 20 mile route.)
            style.addSource(GeoJsonSource(ROUTE_FAR_SRC))
            style.addSource(GeoJsonSource(ROUTE_SRC))
            for ((id, src) in listOf("route-casing-far" to ROUTE_FAR_SRC, "route-casing" to ROUTE_SRC)) style.addLayer(
                LineLayer(id, src).withProperties(
                    lineColor(theme.routeCasing), lineWidth(11f),
                    lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
                )
            )
            for ((id, src) in listOf("route-far" to ROUTE_FAR_SRC, "route" to ROUTE_SRC)) style.addLayer(
                LineLayer(id, src).withProperties(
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
            // Bad weather ahead, at the spots you'll meet it.
            style.addSource(GeoJsonSource(WEATHER_SRC))
            style.addLayer(
                SymbolLayer("route-weather", WEATHER_SRC).withProperties(
                    iconImage(get("icon")), iconAllowOverlap(true), iconIgnorePlacement(true),
                    org.maplibre.android.style.layers.PropertyFactory.iconSize(
                        interpolate(linear(), zoom(), stop(6, 0.7f), stop(15, 0.9f), stop(17, 1f))
                    ),
                )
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

    /**
     * Buildings that rise up in the eye-level turn view (hidden the rest of the time, unless
     * "3D buildings" is on).
     * Same color as the theme's flat buildings, a touch lighter so dark themes still show them.
     */
    private fun addBuildings3d(style: Style) {
        val flat = style.getLayerAs<org.maplibre.android.style.layers.FillLayer>("building") ?: return
        val base = runCatching { flat.fillColorAsInt }.getOrDefault(0xFF808080.toInt())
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

    /** Raise (0..1 of the way) or flatten the 3D buildings. Always up when the option is on. */
    internal fun setBuildings3d(style: Style, turn: Double) {
        val amount = if (Settings.buildings3d.value) 1.0 else turn
        val layer = style.getLayer(BUILDINGS_3D) ?: return
        layer.setProperties(
            org.maplibre.android.style.layers.PropertyFactory.fillExtrusionOpacity((0.9 * amount).toFloat()),
            visibility(if (amount > 0.0) Property.VISIBLE else Property.NONE),
        )
    }

    /** Re-apply user options that live in the style (call again when Settings.changed fires). */
    fun applySettings(style: Style) {
        setBuildings3d(style, 0.0)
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
        val far = style.getSourceAs<GeoJsonSource>(ROUTE_FAR_SRC)
        val dest = style.getSourceAs<GeoJsonSource>(DEST_SRC)
        val alt = style.getSourceAs<GeoJsonSource>(ALT_SRC)
        val labels = style.getSourceAs<GeoJsonSource>(ALT_LABEL_SRC)
        val empty = FeatureCollection.fromFeatures(emptyList())
        // Previewing choices: draw those instead of the route being driven.
        val preview = dev.austin.gamemaps.nav.NavState.preview.value
        trims[style]?.split = -1
        if (preview != null) {
            far?.setGeoJson(empty)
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
            src.setGeoJson(empty); far?.setGeoJson(empty); dest?.setGeoJson(empty)
        } else {
            val pose = dev.austin.gamemaps.nav.Motion.pose
            val loc = dev.austin.gamemaps.nav.NavState.location.value
            drawDriven(style, route, pose?.lat ?: loc?.latitude, pose?.lon ?: loc?.longitude)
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
        /** Point where the near piece ends and the far piece begins (-1 = redraw both). */
        var split: Int = -1
    }
    private val trims = java.util.WeakHashMap<Style, Trim>()

    /**
     * Draws the route being driven from the vehicle onward, so the line starts right under it and the
     * part behind you disappears as you go. Called as the vehicle glides and whenever the route changes.
     */
    internal fun drawDriven(style: Style, route: Route, lat: Double?, lon: Double?) {
        val near = style.getSourceAs<GeoJsonSource>(ROUTE_SRC) ?: return
        val far = style.getSourceAs<GeoJsonSource>(ROUTE_FAR_SRC) ?: return
        val t = trims.getOrPut(style) { Trim() }
        if (t.route !== route) { t.route = route; t.hint = -1; t.split = -1 }
        t.lat = lat; t.lon = lon
        val pts = route.points
        val here = if (lat == null || lon == null) null else Point.fromLngLat(lon, lat)
        val cut = here?.let { RouteTrim.locate(pts, it, t.hint) }
        if (cut != null) t.hint = cut.segment
        fun GeoJsonSource.draw(line: List<Point>) {
            if (line.size < 2) setGeoJson(FeatureCollection.fromFeatures(emptyList()))
            else setGeoJson(Feature.fromGeometry(LineString.fromLngLats(line)))
        }
        if (t.reveal.isFinite()) {
            // Still shooting out from the car: one piece, up to the part revealed so far.
            val line = if (cut == null) pts else RouteTrim.ahead(pts, here, cut)
            near.draw(RouteTrim.prefix(line, t.reveal))
            if (t.split != -1) { far.draw(emptyList()); t.split = -1 }
            return
        }
        val split = RouteTrim.split(route.cumulativeM, pts.size, cut, t.split)
        val head = pts.subList(0, split + 1)
        near.draw(if (cut == null) head else RouteTrim.ahead(head, here, cut))
        if (split != t.split) { far.draw(pts.subList(split, pts.size)); t.split = split }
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

    /** Draw the bad weather along the route (clear spots aren't drawn; an empty list clears them). */
    fun updateWeather(style: Style, list: List<dev.austin.gamemaps.weather.WeatherAt>) {
        val src = style.getSourceAs<GeoJsonSource>(WEATHER_SRC) ?: return
        src.setGeoJson(FeatureCollection.fromFeatures(list.mapNotNull { w ->
            w.kind?.let { k -> Feature.fromGeometry(w.point).apply { addStringProperty("icon", k.icon) } }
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

    /** Start of a trip: rise up over your spot, then swoop down behind the vehicle. */
    fun playIntro(map: MapLibreMap) { MapDriver.of(map)?.playIntro() }

    /** You've arrived: glide in over the destination with the 3D buildings up and slowly circle it. */
    fun playArrival(map: MapLibreMap, p: Point) { MapDriver.of(map)?.playArrival(p) }

    private fun angleDiff(a: Double, b: Double): Double = ((a - b + 540.0) % 360.0) - 180.0

    private fun metersBetween(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val k = cos(Math.toRadians(lat2))
        return hypot((lon2 - lon1) * k * 111_320.0, (lat2 - lat1) * 110_540.0)
    }
}
