package dev.austin.gamemaps.nav

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceCommandTest {
    private fun parse(s: String, routing: Boolean = false) = VoiceCommand.parse(s, routing)

    @Test fun home() {
        assertEquals(VoiceCommand.Home, parse("Take me home"))
        assertEquals(VoiceCommand.Home, parse("navigate to my home."))
        assertEquals(VoiceCommand.Home, parse("home"))
    }

    @Test fun work() {
        assertEquals(VoiceCommand.Work, parse("go to work"))
        assertEquals(VoiceCommand.Work, parse("Drive to my work!"))
    }

    @Test fun endRoute() {
        assertEquals(VoiceCommand.EndRoute, parse("End route", routing = true))
        assertEquals(VoiceCommand.EndRoute, parse("cancel the navigation"))
        assertEquals(VoiceCommand.EndRoute, parse("stop navigating"))
    }

    @Test fun faster() {
        assertEquals(VoiceCommand.Faster, parse("is there a faster route", routing = true))
    }

    @Test fun stopCategoryWhileRouting() {
        assertEquals(VoiceCommand.AddStop("Gas", null), parse("add a stop for gas", routing = true))
        assertEquals(VoiceCommand.AddStop("Coffee", null), parse("coffee on the way", routing = true))
        assertEquals(VoiceCommand.AddStop("EV", null), parse("find a charger along my route", routing = true))
    }

    @Test fun stopByNameWhileRouting() {
        assertEquals(VoiceCommand.AddStop(null, "target"), parse("add a stop at Target", routing = true))
    }

    @Test fun stopWordsWithoutRouteAreASearch() {
        assertEquals(VoiceCommand.Search("bus stop"), parse("bus stop"))
    }

    @Test fun searchStripsFillerWords() {
        assertEquals(VoiceCommand.Search("costco"), parse("take me to the nearest Costco"))
        assertEquals(VoiceCommand.Search("union station"), parse("Navigate to Union Station"))
        assertEquals(VoiceCommand.Search("gas"), parse("find the closest gas"))
        assertEquals(VoiceCommand.Search("123 main street"), parse("123 Main Street"))
    }

    @Test fun blankStaysBlank() {
        assertEquals(VoiceCommand.Search(""), parse("navigate to"))
    }
}
