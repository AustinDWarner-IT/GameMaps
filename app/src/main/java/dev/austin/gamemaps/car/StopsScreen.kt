package dev.austin.gamemaps.car

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.lifecycleScope
import dev.austin.gamemaps.nav.NavState
import kotlinx.coroutines.launch

/** The trip's stops in order, then the destination. Tap a stop to move, remove or end there. */
class StopsScreen(carContext: CarContext) : Screen(carContext) {
    init { lifecycleScope.launch { NavState.stops.collect { invalidate() } } }

    override fun onGetTemplate(): Template {
        val stops = NavState.stops.value
        val items = ItemList.Builder().setNoItemsMessage("No stops")
        stops.take(listLimit(carContext) - 1).forEachIndexed { i, p ->
            items.addItem(Row.Builder().setTitle("${i + 1}. ${p.name}").setBrowsable(true)
                .setOnClickListener { screenManager.push(StopEditScreen(carContext, i)) }.build())
        }
        items.addItem(Row.Builder().setTitle("Then: ${NavState.destinationName ?: "Destination"}").build())
        @Suppress("DEPRECATION")
        return ListTemplate.Builder().setTitle("Stops").setHeaderAction(Action.BACK)
            .setSingleList(items.build()).build()
    }
}

class StopEditScreen(carContext: CarContext, private val index: Int) : Screen(carContext) {
    override fun onGetTemplate(): Template {
        val stops = NavState.stops.value
        val p = stops.getOrNull(index)
        val items = ItemList.Builder()
        fun act(title: String, done: String, change: suspend () -> Unit) = items.addItem(
            Row.Builder().setTitle(title).setOnClickListener {
                lifecycleScope.launch {
                    try { change(); CarToast.makeText(carContext, done, CarToast.LENGTH_SHORT).show() } catch (e: Exception) {
                        CarToast.makeText(carContext, e.message ?: "Couldn't change stops", CarToast.LENGTH_LONG).show()
                    }
                    screenManager.pop()
                }
            }.build()
        )
        if (p != null) {
            if (index > 0) act("Move earlier", "Moved ${p.name} earlier") { NavState.moveStop(index, -1) }
            if (index < stops.lastIndex) act("Move later", "Moved ${p.name} later") { NavState.moveStop(index, +1) }
            act("Go here last", "${p.name} is now the destination") { NavState.makeFinal(index) }
            act("Remove", "Removed ${p.name}") { NavState.removeStop(index) }
        }
        @Suppress("DEPRECATION")
        return ListTemplate.Builder().setTitle(p?.name ?: "Stop").setHeaderAction(Action.BACK)
            .setSingleList(items.build()).build()
    }
}
