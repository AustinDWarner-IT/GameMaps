package dev.austin.gamemaps.nav

import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.maplibre.geojson.Point
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

/**
 * Places handed to us by other apps: geo: links (Contacts, Calendar, Messages, web pages),
 * google.navigation: links, Google Maps share links, Android Auto / Assistant "navigate to",
 * and plain addresses shared as text.
 */
object ExternalNav {
    sealed class Target {
        data class Query(val text: String) : Target()
        data class Coords(val point: Point, val label: String?) : Target()
    }

    /** Null when the intent isn't something we can navigate to. */
    fun parse(intent: Intent?): Target? {
        intent ?: return null
        if (intent.action == Intent.ACTION_SEND) {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
            return if (text.isBlank()) null else Target.Query(text) // links resolved in [resolve]
        }
        return parseUri(intent.data ?: return null)
    }

    private fun parseUri(uri: Uri): Target? = when (uri.scheme) {
        "geo" -> {
            // geo:lat,lng  |  geo:lat,lng?q=address  |  geo:0,0?q=lat,lng(Label)
            val ssp = uri.schemeSpecificPart.orEmpty()
            val q = ssp.substringAfter("q=", "").substringBefore('&').let { URLDecoder.decode(it, "UTF-8") }.trim()
            coordsIn(q)?.let { (p, label) -> Target.Coords(p, label) }
                ?: q.ifBlank { null }?.let { Target.Query(it) }
                ?: coordsIn(ssp.substringBefore('?'))?.takeIf { (p, _) -> p.latitude() != 0.0 || p.longitude() != 0.0 }
                    ?.let { (p, label) -> Target.Coords(p, label) }
        }
        "google.navigation" -> {
            val q = uri.schemeSpecificPart.orEmpty().substringAfter("q=", "").substringBefore('&')
                .let { URLDecoder.decode(it, "UTF-8") }.trim()
            coordsIn(q)?.let { (p, label) -> Target.Coords(p, label) } ?: q.ifBlank { null }?.let { Target.Query(it) }
        }
        "http", "https" -> Target.Query(uri.toString())
        else -> null
    }

    /** "34.05,-118.24" or "34.05,-118.24(Label)" -> point + label. */
    private fun coordsIn(s: String): Pair<Point, String?>? {
        val m = Regex("""^\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*(?:\((.*)\))?\s*$""").find(s) ?: return null
        val lat = m.groupValues[1].toDouble(); val lng = m.groupValues[2].toDouble()
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
        return Point.fromLngLat(lng, lat) to m.groupValues[3].ifBlank { null }
    }

    /**
     * Turns shared text into something routable. Google Maps shares "Name\nAddress\nhttps://maps.app.goo.gl/…":
     * we follow the short link to its full URL and read the coordinates or place name from it,
     * falling back to the text around the link.
     */
    suspend fun resolve(t: Target): Target = withContext(Dispatchers.IO) {
        if (t !is Target.Query) return@withContext t
        val url = Regex("""https?://\S+""").find(t.text)?.value
        val rest = t.text.replace(Regex("""https?://\S+"""), " ").lines().map { it.trim() }.filter { it.isNotBlank() }
        if (url != null) {
            runCatching { fromMapsUrl(expand(url)) }.getOrNull()?.let { return@withContext it }
        }
        if (rest.isNotEmpty()) Target.Query(rest.joinToString(", ")) else t
    }

    private fun expand(url: String): String {
        var u = url
        repeat(4) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 6_000; c.readTimeout = 6_000
            try {
                val loc = c.getHeaderField("Location") ?: return u
                u = URL(URL(u), loc).toString()
            } finally { c.disconnect() }
        }
        return u
    }

    private fun fromMapsUrl(u: String): Target? {
        val dec = URLDecoder.decode(u, "UTF-8")
        val name = Regex("""/place/([^/@]+)""").find(dec)?.groupValues?.get(1)?.replace('+', ' ')
        // Exact pin (!3d lat !4d lng) beats the map center (@lat,lng).
        Regex("""!3d(-?\d+\.\d+)!4d(-?\d+\.\d+)""").find(dec)?.let {
            return Target.Coords(Point.fromLngLat(it.groupValues[2].toDouble(), it.groupValues[1].toDouble()), name)
        }
        Regex("""[?&](?:q|query|daddr|destination)=([^&]+)""").find(dec)?.groupValues?.get(1)?.replace('+', ' ')?.let { q ->
            coordsIn(q)?.let { (p, l) -> return Target.Coords(p, l ?: name) }
            return Target.Query(q)
        }
        // /maps/search/<query>  and  /maps/dir/<from>/<to>  (last stop is the destination)
        Regex("""/maps/search/([^/@?]+)""").find(dec)?.groupValues?.get(1)?.replace('+', ' ')?.let { q ->
            coordsIn(q)?.let { (p, l) -> return Target.Coords(p, l) }
            return Target.Query(q)
        }
        Regex("""/maps/dir/((?:[^/@?]*/)*[^/@?]+)""").find(dec)?.groupValues?.get(1)
            ?.split('/')?.lastOrNull { it.isNotBlank() }?.replace('+', ' ')?.let { q ->
                coordsIn(q)?.let { (p, l) -> return Target.Coords(p, l) }
                return Target.Query(q)
            }
        Regex("""[?&]ll=(-?\d+\.\d+),(-?\d+\.\d+)""").find(dec)?.let {
            return Target.Coords(Point.fromLngLat(it.groupValues[2].toDouble(), it.groupValues[1].toDouble()), name)
        }
        if (name != null) return Target.Query(name)
        Regex("""@(-?\d+\.\d+),(-?\d+\.\d+)""").find(dec)?.let {
            return Target.Coords(Point.fromLngLat(it.groupValues[2].toDouble(), it.groupValues[1].toDouble()), null)
        }
        return null
    }

    /** Route to the target from wherever we are (waits briefly for GPS). Returns the place name. */
    suspend fun go(target: Target): String {
        val t = resolve(target)
        val here = NavState.awaitFix() ?: error("Waiting for GPS")
        return when (t) {
            is Target.Coords -> {
                val name = t.label ?: runCatching { SearchClient.reverse(t.point) }.getOrNull() ?: "Dropped pin"
                NavState.navigateTo(Place(name, "", t.point, SearchClient.distance(here, t.point)))
                name
            }
            is Target.Query -> {
                if (t.text.startsWith("http")) error("Couldn't read that link")
                val best = runCatching { SearchClient.suggest(t.text, here) }.getOrNull()?.firstOrNull()
                if (best != null) { NavState.navigateTo(best); best.name } else { NavState.navigateTo(t.text); t.text }
            }
        }
    }
}
