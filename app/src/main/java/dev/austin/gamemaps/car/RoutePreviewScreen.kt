package dev.austin.gamemaps.car

import android.text.SpannableString
import android.text.Spanned
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Distance
import androidx.car.app.model.DistanceSpan
import androidx.car.app.model.DurationSpan
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.RoutePreviewNavigationTemplate
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import dev.austin.gamemaps.nav.Cameras
import dev.austin.gamemaps.nav.NavState
import dev.austin.gamemaps.nav.Place
import dev.austin.gamemaps.settings.Settings
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Route choices on the car screen: the map shows every way there, the list picks one
 * (highlighted on the map), Go starts it. Back drops the preview.
 */
class RoutePreviewScreen(carContext: CarContext, private val place: Place) : Screen(carContext) {

    init {
        lifecycleScope.launch {
            try {
                NavState.previewTo(place)
            } catch (e: Exception) {
                CarToast.makeText(carContext, e.message ?: "Routing failed", CarToast.LENGTH_LONG).show()
                screenManager.pop()
                return@launch
            }
            invalidate()
        }
        lifecycleScope.launch { NavState.preview.collect { invalidate() } }
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            // Backed out without starting: stop previewing.
            override fun onDestroy(owner: LifecycleOwner) {
                if (NavState.preview.value?.place == place) NavState.cancelPreview()
            }
        })
    }

    override fun onGetTemplate(): Template {
        val p = NavState.preview.value?.takeIf { it.place == place }
        val b = RoutePreviewNavigationTemplate.Builder().setHeaderAction(Action.BACK)
        @Suppress("DEPRECATION")
        b.setTitle(place.name)
        if (p == null) return b.setLoading(true).build()

        val fastest = p.routes.first().durationS
        val list = ItemList.Builder()
        p.routes.forEachIndexed { i, r ->
            val slower = Math.round((r.durationS - fastest) / 60.0).toInt()
            val tag = when {
                r.trafficDelayS >= 120 -> "+${Math.round(r.trafficDelayS / 60).toInt()} min traffic"
                i == 0 && p.routes.size > 1 -> "Fastest"
                slower >= 1 -> "+$slower min"
                else -> null
            }
            // The route-preview template rejects rows without a real duration or distance
            // span ("All rows must have either a distance or duration span"), so the time
            // and distance go in as spans over a placeholder and the host formats them.
            list.addItem(
                Row.Builder()
                    .setTitle(spanned(DurationSpan.create(r.durationS.toLong().coerceAtLeast(60)), tag))
                    .addText(spanned(DistanceSpan.create(carDistance(r.distanceM)), r.via?.let { "via $it" }))
                    .apply { p.cameras?.getOrNull(i)?.let { addText(Cameras.label(it.size)) } }
                    .build()
            )
        }
        list.setSelectedIndex(p.selected)
        list.setOnSelectedListener { NavState.selectPreview(it) }

        return b.setItemList(list.build())
            .setNavigateAction(
                Action.Builder()
                    .setTitle("Go")
                    .setOnClickListener {
                        NavState.startPreview()
                        screenManager.popToRoot()
                    }
                    .build()
            )
            .build()
    }
}

/** A one-character placeholder carrying [span], then "  ·  [rest]" when there is one. */
internal fun spanned(span: Any, rest: String?): CharSequence {
    val s = SpannableString(if (rest == null) " " else "   ·  $rest")
    s.setSpan(span, 0, 1, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
    return s
}

/** The same units and rounding as [dev.austin.gamemaps.nav.formatDistance], for the car host. */
internal fun carDistance(meters: Double): Distance {
    if (Settings.metric.value) {
        return if (meters < 1000) {
            Distance.create(((meters / 10).roundToInt() * 10).coerceAtLeast(10).toDouble(), Distance.UNIT_METERS)
        } else {
            Distance.create(meters / 1000, Distance.UNIT_KILOMETERS_P1)
        }
    }
    val miles = meters / 1609.344
    return if (miles < 0.1) {
        Distance.create(((meters * 3.28084 / 50.0).roundToInt() * 50).coerceAtLeast(50).toDouble(), Distance.UNIT_FEET)
    } else {
        Distance.create(miles, Distance.UNIT_MILES_P1)
    }
}
