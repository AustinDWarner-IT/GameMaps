package dev.austin.gamemaps.weather

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.geojson.Point

class RouteWeatherTest {
    private val now = 1_798_560_000_000L
    // Straight north, ~110.5 m a point.
    private val pts = List(1001) { Point.fromLngLat(-96.8, 32.0 + it * 0.001) }
    private val cum = DoubleArray(pts.size).also { for (i in 1 until it.size) it[i] = it[i - 1] + 110.54 }

    private fun at(min: Int, code: Int, chance: Int = 80, tempC: Double = 16.0) =
        WeatherAt(min * 1000.0, pts[0], now + min * 60_000L, code, tempC, chance)

    @Test fun samplesSpreadFromYouToTheDestination() {
        val s = RouteWeather.samples(pts, cum, 3600.0, 0.0, now)
        assertEquals(5, s.size) // now, 15, 30, 45, 60 min
        assertEquals(32.0, s.first().point.latitude(), 1e-9)
        assertEquals(33.0, s.last().point.latitude(), 1e-9)
        assertEquals(now + 3_600_000, s.last().etaMs)
        assertEquals(32.5, s[2].point.latitude(), 0.001)
    }

    @Test fun halfwayThereOnlyAsksAboutTheRest() {
        val s = RouteWeather.samples(pts, cum, 3600.0, cum.last() / 2, now)
        assertEquals(3, s.size)
        assertEquals(32.5, s.first().point.latitude(), 0.001)
        assertEquals(now + 1_800_000, s.last().etaMs)
    }

    @Test fun longTripsStayWithinTenSpots() {
        assertEquals(10, RouteWeather.samples(pts, cum, 12 * 3600.0, 0.0, now).size)
        assertTrue(RouteWeather.samples(emptyList(), DoubleArray(0), 100.0, 0.0, now).isEmpty())
    }

    @Test fun urlRoundsPositionsAndCoversTheTrip() {
        val s = RouteWeather.samples(pts, cum, 3600.0 * 3, 0.0, now)
        val u = RouteWeather.url(s, now)
        assertTrue(u, u.contains("latitude=32.00,") && u.contains("forecast_hours=5"))
        assertTrue(u, !Regex("""\d+\.\d{3,}""").containsMatchIn(u))
    }

    @Test fun picksTheHourYouGetThere() {
        val s = listOf(
            RouteWeather.Sample(0.0, pts[0], now + 5 * 60_000), RouteWeather.Sample(9.0, pts[9], now + 100 * 60_000),
        )
        val h = """{"hourly":{"time":[${now / 1000},${now / 1000 + 3600},${now / 1000 + 7200}],
            "temperature_2m":[10,11,12],"weather_code":[0,3,65],"precipitation_probability":[0,10,90]}}"""
        val w = RouteWeather.parse("[$h,$h]", s)
        assertNull(w[0].kind); assertEquals(10.0, w[0].tempC, 0.0)
        assertEquals(WeatherKind.HEAVY_RAIN, w[1].kind); assertEquals(12.0, w[1].tempC, 0.0)
    }

    @Test fun unlikelyRainDoesNotCount() {
        assertNull(at(0, 61, chance = 10).kind)
        assertEquals(WeatherKind.RAIN, at(0, 61, chance = 60).kind)
        assertNull(at(0, 51).kind) // light drizzle
        assertEquals(WeatherKind.FOG, at(0, 45, chance = 0).kind)
    }

    @Test fun headlines() {
        val dry = listOf(at(0, 0), at(60, 1, tempC = 22.0))
        assertEquals("Clear roads  ·  72° when you arrive", RouteWeather.headline(dry, now, false))
        assertEquals("Clear roads  ·  22° when you arrive", RouteWeather.headline(dry, now, true))
        assertNull(RouteWeather.spoken(dry, now))

        val later = listOf(at(0, 0), at(42, 65), at(60, 65))
        assertEquals("Heavy rain in 40 min  ·  61° when you arrive", RouteWeather.headline(later, now, false))
        assertEquals("Heads up: heavy rain in about 40 minutes", RouteWeather.spoken(later, now))

        assertTrue(RouteWeather.headline(listOf(at(0, 63), at(30, 0)), now, false)!!.startsWith("Rain for the next 30 min"))
        assertTrue(RouteWeather.headline(listOf(at(0, 73), at(30, 73)), now, false)!!.startsWith("Snow all the way"))
        assertEquals("Heads up: thunderstorms in about 1 hour and 30 minutes", RouteWeather.spoken(listOf(at(0, 0), at(90, 95)), now))
        assertNull(RouteWeather.headline(emptyList(), now, false))
    }

    @Test fun rainYouAreInStaysRainNowAsYouDrive() {
        val list = listOf(at(0, 63), at(15, 63), at(30, 0), at(45, 0))
        val left = RouteWeather.remaining(list, 16_000.0)
        assertEquals(3, left.size)
        assertTrue(RouteWeather.headline(left, now + 16 * 60_000, false)!!.startsWith("Rain for the next 15 min"))
        assertEquals(list, RouteWeather.remaining(list, 0.0))
    }

    @Test fun iconsAreOnlyDrawnAheadOfYouAndOnlyForBadWeather() {
        val list = listOf(at(0, 63), at(15, 63), at(30, 0), at(45, 73))
        assertEquals(listOf(list[1], list[3]), RouteWeather.toDraw(list, 0.0))
        assertEquals(listOf(list[3]), RouteWeather.toDraw(list, 14_900.0))
    }

    @Test fun movesToANewRouteAndDropsSpotsItSkips() {
        val here = WeatherAt(0.0, pts[500], now, 63, 10.0, 90)
        val faraway = here.copy(point = Point.fromLngLat(-97.5, 32.5))
        val moved = RouteWeather.replace(listOf(faraway, here), pts, cum)
        assertEquals(1, moved.size)
        assertEquals(cum[500], moved[0].atM, 1.0)
    }
}
