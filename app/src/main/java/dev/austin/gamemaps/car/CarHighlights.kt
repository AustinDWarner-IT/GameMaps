package dev.austin.gamemaps.car

import dev.austin.gamemaps.nav.Place
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Places the car's Nearby list is showing, drawn as numbered markers on the car map.
 * Android Auto can't tap map icons, so a row tap highlights its marker instead.
 */
object CarHighlights {
    val places = MutableStateFlow<List<Place>>(emptyList())
    /** Index into [places] of the highlighted one, -1 for none (camera follows the vehicle). */
    val selected = MutableStateFlow(-1)

    fun clear() { places.value = emptyList(); selected.value = -1 }
}
