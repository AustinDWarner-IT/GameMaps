package dev.austin.gamemaps.nav

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Whether an Android Auto session is running (the phone then shows a guidance card instead of a map). */
object CarLink {
    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected
    private var sessions = 0

    @Synchronized fun sessionStarted() { sessions++; _connected.value = true }
    @Synchronized fun sessionEnded() { sessions = (sessions - 1).coerceAtLeast(0); _connected.value = sessions > 0 }
}
