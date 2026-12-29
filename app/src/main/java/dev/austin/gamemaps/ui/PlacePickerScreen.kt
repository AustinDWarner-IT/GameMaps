package dev.austin.gamemaps.ui

import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import androidx.lifecycle.lifecycleScope
import dev.austin.gamemaps.nav.NavState
import dev.austin.gamemaps.nav.Place
import dev.austin.gamemaps.nav.SearchClient
import dev.austin.gamemaps.nav.formatDistance
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.maplibre.geojson.Point

/** A themed screen that can ask for a place with an as-you-type search box. */
abstract class PlacePickerScreen : ThemedScreen() {
    /** Open search box: title + what to do with the picked place. */
    protected var picker: Pair<String, (Place) -> Unit>? = null
    private var searchJob: Job? = null

    protected fun here() = NavState.location.value?.let { Point.fromLngLat(it.longitude, it.latitude) }
    protected fun detail(p: Place): String = listOfNotNull(
        here()?.let { formatDistance(SearchClient.distance(it, p.point)) }, p.address.ifBlank { null },
    ).joinToString("  ·  ")

    protected fun openPicker(title: String, onPick: (Place) -> Unit) {
        picker = title to onPick
        render(animate = false)
    }

    /** [quick]: places offered before you type anything (icon to place). */
    protected fun searchCard(title: String, quick: List<Pair<String, Place>> = emptyList(), onPick: (Place) -> Unit) {
        header(title)
        val c = card()
        val field = editField("Search a place or address")
        val box = LinearLayout(this).apply { setPadding(px(10f), px(10f), px(10f), px(6f)) }
        box.addView(field, LinearLayout.LayoutParams(-1, -2))
        c.addView(box)
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        c.addView(results)
        fun show(p: Place, icon: String, i: Int) {
            val r = row(results, p.name, detail(p).ifBlank { null }, icon = icon) {
                hideKeyboard(field); picker = null; onPick(p); render(false)
            }
            r.alpha = 0f; r.translationY = 8 * dp
            r.animate().alpha(1f).translationY(0f).setStartDelay(i * 35L).setDuration(220).start()
        }
        fun suggestions() { results.removeAllViews(); quick.forEachIndexed { i, (icon, p) -> show(p, icon, i) } }
        suggestions()
        pills(c, pill("Cancel") { picker = null; hideKeyboard(field); render(false) })
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun afterTextChanged(e: Editable?) {
                searchJob?.cancel()
                val q = e?.toString().orEmpty()
                if (q.trim().length < 2) { suggestions(); return }
                searchJob = lifecycleScope.launch {
                    delay(300)
                    val found = runCatching { SearchClient.suggest(q, here()) }.getOrDefault(emptyList()).take(5)
                    results.removeAllViews()
                    if (found.isEmpty()) row(results, "No matches", icon = "·")
                    found.forEachIndexed { i, p -> show(p, "›", i) }
                }
            }
        })
        field.post { field.requestFocus(); showKeyboard(field) }
    }

    protected fun showKeyboard(v: EditText) { getSystemService(InputMethodManager::class.java).showSoftInput(v, 0) }
    protected fun hideKeyboard(v: View) { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(v.windowToken, 0) }
}
