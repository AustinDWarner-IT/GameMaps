package dev.austin.gamemaps.map

import dev.austin.gamemaps.settings.Settings

/** How the floating HUD (turn card, buttons, search bar) looks for a theme. */
data class HudStyle(
    val card: Int,
    val cardStroke: Int,
    val strokeDp: Float,
    val text: Int,
    val hint: Int,
    val radiusDp: Float,
    val serif: Boolean,
    val letterSpacing: Float = 0f,
)

/** Map decoration drawn over the tiles. */
enum class Overlay { VIGNETTE, PARCHMENT, FROST, SCANLINES, DUST, GRID, STARS, RICE_PAPER }

/** Heading widget: none, a compass rose, or a horizontal compass strip. */
enum class Compass { NONE, ROSE, BAR }

/** POI marker frame drawn around each category glyph. */
enum class IconFrame { BLIP, STAMP, DIAMOND, HEX, PLATE, BRACKET, ORBIT, SEAL }

/**
 * A map look: the style JSON in assets/styles/ plus everything drawn on top of it.
 * Add a theme = drop a JSON in assets/styles/ and add an entry here.
 * All art is drawn in code (ThemeArt.kt); nothing is taken from the games.
 */
enum class MapTheme(
    val label: String,
    val asset: String,
    val routeColor: String,
    val routeCasing: String,
    val arrowFill: Int,
    val arrowStroke: Int,
    val accent: Int,
    val hud: HudStyle,
    val overlay: Overlay,
    val compass: Compass,
    val iconFrame: IconFrame,
    /** Fill / glyph / outline colors for POI markers (BLIP uses per-category fills). */
    val iconFill: Int,
    val iconGlyph: Int,
    val iconOutline: Int,
    /** Real clouds, rain and snow from where you are drawn over the map (weather/). */
    val liveWeather: Boolean = false,
) {
    CITY(
        label = "City (GTA-style)", asset = "styles/gta.json",
        routeColor = "#b65cf0", routeCasing = "#2a0d3d",
        arrowFill = 0xFFFFFFFF.toInt(), arrowStroke = 0xFF111111.toInt(),
        accent = 0xFFC77DFF.toInt(),
        hud = HudStyle(
            card = 0xE0101214.toInt(), cardStroke = 0x33FFFFFF, strokeDp = 1f,
            text = 0xFFFFFFFF.toInt(), hint = 0x80FFFFFF.toInt(), radiusDp = 10f, serif = false,
        ),
        overlay = Overlay.VIGNETTE, compass = Compass.NONE, iconFrame = IconFrame.BLIP,
        iconFill = 0, iconGlyph = 0xFFFFFFFF.toInt(), iconOutline = 0xFF111111.toInt(),
    ),
    FRONTIER(
        label = "Frontier (RDR2-style)", asset = "styles/frontier.json",
        routeColor = "#a3201b", routeCasing = "#f3e7c9",
        arrowFill = 0xFF2b1d10.toInt(), arrowStroke = 0xFFf3e7c9.toInt(),
        accent = 0xFF9B1C17.toInt(),
        hud = HudStyle(
            card = 0xF2EFE1BF.toInt(), cardStroke = 0xFF4A321C.toInt(), strokeDp = 2f,
            text = 0xFF2B1D10.toInt(), hint = 0x992B1D10.toInt(), radiusDp = 3f, serif = true,
        ),
        overlay = Overlay.PARCHMENT, compass = Compass.ROSE, iconFrame = IconFrame.STAMP,
        iconFill = 0xFFEFE1BF.toInt(), iconGlyph = 0xFF3A2915.toInt(), iconOutline = 0xFF3A2915.toInt(),
    ),
    NORDIC(
        label = "Nordic (Skyrim-style)", asset = "styles/nordic.json",
        routeColor = "#d4a62a", routeCasing = "#2a2618",
        arrowFill = 0xFF1d2226.toInt(), arrowStroke = 0xFFe9ece6.toInt(),
        accent = 0xFFE8C14A.toInt(),
        hud = HudStyle(
            card = 0xE61A1D21.toInt(), cardStroke = 0x99C9A54A.toInt(), strokeDp = 1f,
            text = 0xFFECEFE9.toInt(), hint = 0x99ECEFE9.toInt(), radiusDp = 2f, serif = true,
            letterSpacing = 0.08f,
        ),
        overlay = Overlay.FROST, compass = Compass.BAR, iconFrame = IconFrame.DIAMOND,
        iconFill = 0xE61A1D21.toInt(), iconGlyph = 0xFFE8D9A8.toInt(), iconOutline = 0xFFC9A54A.toInt(),
        liveWeather = true,
    ),
    NEON(
        label = "Neon (cyberpunk-style)", asset = "styles/neon.json",
        routeColor = "#fff35c", routeCasing = "#3a0a35",
        arrowFill = 0xFF3EF2FF.toInt(), arrowStroke = 0xFF07081A.toInt(),
        accent = 0xFFFF4FD8.toInt(),
        hud = HudStyle(
            card = 0xE60A0B1F.toInt(), cardStroke = 0x9900E5FF.toInt(), strokeDp = 1f,
            text = 0xFFE6FBFF.toInt(), hint = 0x99BEEFFF.toInt(), radiusDp = 4f, serif = false,
            letterSpacing = 0.06f,
        ),
        overlay = Overlay.SCANLINES, compass = Compass.NONE, iconFrame = IconFrame.HEX,
        iconFill = 0xF00F1030.toInt(), iconGlyph = 0xFFD6F8FF.toInt(), iconOutline = 0xFF3EF2FF.toInt(),
    ),
    WASTELAND(
        label = "Wasteland (post-apocalyptic)", asset = "styles/wasteland.json",
        routeColor = "#ff7a1a", routeCasing = "#1f1710",
        arrowFill = 0xFFFFB35C.toInt(), arrowStroke = 0xFF1F1710.toInt(),
        accent = 0xFFFF8A1F.toInt(),
        hud = HudStyle(
            card = 0xEB231A12.toInt(), cardStroke = 0xCC8A5A2B.toInt(), strokeDp = 2f,
            text = 0xFFF2DCAE.toInt(), hint = 0x99F2DCAE.toInt(), radiusDp = 0f, serif = false,
            letterSpacing = 0.1f,
        ),
        overlay = Overlay.DUST, compass = Compass.BAR, iconFrame = IconFrame.PLATE,
        iconFill = 0xFF3A2C1F.toInt(), iconGlyph = 0xFFF2DCAE.toInt(), iconOutline = 0xFFFF8A1F.toInt(),
    ),
    TACTICAL(
        label = "Tactical (military-sim)", asset = "styles/tactical.json",
        routeColor = "#ffd23f", routeCasing = "#1a1405",
        arrowFill = 0xFF0A110C.toInt(), arrowStroke = 0xFF8FF0A0.toInt(),
        accent = 0xFF8FF0A0.toInt(),
        hud = HudStyle(
            card = 0xE6070D09.toInt(), cardStroke = 0x998FF0A0.toInt(), strokeDp = 1f,
            text = 0xFFD8FFE0.toInt(), hint = 0x998FF0A0.toInt(), radiusDp = 0f, serif = false,
            letterSpacing = 0.12f,
        ),
        overlay = Overlay.GRID, compass = Compass.BAR, iconFrame = IconFrame.BRACKET,
        iconFill = 0xCC070D09.toInt(), iconGlyph = 0xFFB8FFC4.toInt(), iconOutline = 0xFF8FF0A0.toInt(),
    ),
    SPACE(
        label = "Space (starship console)", asset = "styles/space.json",
        routeColor = "#ff9f45", routeCasing = "#2b1503",
        arrowFill = 0xFFEAF4FF.toInt(), arrowStroke = 0xFF0B1E3A.toInt(),
        accent = 0xFF5FB8FF.toInt(),
        hud = HudStyle(
            card = 0xE605080F.toInt(), cardStroke = 0x995FB8FF.toInt(), strokeDp = 1f,
            text = 0xFFE6F1FF.toInt(), hint = 0x99A9CBEF.toInt(), radiusDp = 14f, serif = false,
            letterSpacing = 0.1f,
        ),
        overlay = Overlay.STARS, compass = Compass.BAR, iconFrame = IconFrame.ORBIT,
        iconFill = 0xF0070D1A.toInt(), iconGlyph = 0xFFDCEEFF.toInt(), iconOutline = 0xFF5FB8FF.toInt(),
    ),
    SAMURAI(
        label = "Samurai (ink on rice paper)", asset = "styles/samurai.json",
        routeColor = "#c4242b", routeCasing = "#fbf6ea",
        arrowFill = 0xFF1D1A17.toInt(), arrowStroke = 0xFFFBF6EA.toInt(),
        accent = 0xFFB81F27.toInt(),
        hud = HudStyle(
            card = 0xF2F7F1E4.toInt(), cardStroke = 0xFF1D1A17.toInt(), strokeDp = 1.5f,
            text = 0xFF1D1A17.toInt(), hint = 0x991D1A17.toInt(), radiusDp = 2f, serif = true,
        ),
        overlay = Overlay.RICE_PAPER, compass = Compass.ROSE, iconFrame = IconFrame.SEAL,
        iconFill = 0xFFB81F27.toInt(), iconGlyph = 0xFFFBF6EA.toInt(), iconOutline = 0xFFFBF6EA.toInt(),
    );

    /** Title on the arrival card. */
    val arrivalTitle: String get() = when (this) {
        CITY -> "Destination reached"
        FRONTIER -> "Journey's end"
        NORDIC -> "Journey complete"
        NEON -> "Run complete"
        WASTELAND -> "Made it in one piece"
        TACTICAL -> "Objective reached"
        SPACE -> "Docking complete"
        SAMURAI -> "The path is complete"
    }

    companion object {
        val current: MapTheme
            get() = entries.firstOrNull { it.name == Settings.theme.value } ?: CITY

        fun next(after: MapTheme): MapTheme = entries[(after.ordinal + 1) % entries.size]
    }
}
