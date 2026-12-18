package dev.austin.gamemaps.ui

import android.Manifest
import android.content.Intent
import android.provider.ContactsContract
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import dev.austin.gamemaps.nav.EtaShare
import dev.austin.gamemaps.nav.Favorites
import dev.austin.gamemaps.nav.NavState
import dev.austin.gamemaps.nav.Place
import dev.austin.gamemaps.nav.Places
import dev.austin.gamemaps.nav.SearchClient
import dev.austin.gamemaps.nav.formatDistance
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.maplibre.geojson.Point

/** Saved places: Home, Work, favorites, recents, and who gets your ETA texts. */
class PlacesActivity : ThemedScreen() {
    override val screenTitle = "Saved places"
    override val screenSubtitle = "Tap a place to change, rename or remove it"
    override val refreshOnReturn = true

    /** Open search box: title + what to do with the picked place. */
    private var picker: Pair<String, (Place) -> Unit>? = null
    private var searchJob: Job? = null

    private val pickContact = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val uri = res.data?.data ?: return@registerForActivityResult
        contentResolver.query(uri, arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER,
        ), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                Places.setEtaContact(c.getString(0) ?: "Contact", c.getString(1) ?: return@use)
                banner("ETA texts go to ${c.getString(0)}")
                render(animate = false)
            }
        }
    }

    private val smsPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) banner("Texts will send with one tap")
        else if (!shouldShowRequestPermissionRationale(Manifest.permission.SEND_SMS)) smsBlockedHelp()
        else banner("OK — texts will open in Messages instead")
        render(animate = false)
    }

    /**
     * Android (and Samsung on top) treats SMS as a "restricted setting" for apps that didn't come
     * from an app store, so the request is refused without asking. The fix is a switch in App info.
     */
    private fun smsBlockedHelp() {
        android.app.AlertDialog.Builder(this)
            .setTitle("Android blocked texting")
            .setMessage("Android blocks texting for apps installed outside the Play Store, so it refused without asking.\n\n" +
                "To allow it:\n1. Tap Open App info below.\n2. Tap ⋮ (top right) › Allow restricted settings, and confirm with your PIN or fingerprint.\n" +
                "3. Go to Permissions › SMS › Allow.\n4. Come back here.\n\n" +
                "If you don't see \"Allow restricted settings\", go to Permissions › SMS and tap it once. That makes the option appear.\n\n" +
                "On Samsung, also check Settings › Security and privacy › Auto Blocker. If it's on, it can block this too.\n\n" +
                "Until then, texts open in Messages and you tap send.")
            .setPositiveButton("Open App info") { _, _ ->
                startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", packageName, null)))
            }
            .setNegativeButton("Not now", null)
            .show()
    }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        // "Set home" etc. can be asked for directly from the map screen.
        when (intent.getStringExtra(EXTRA_PICK)) {
            "home" -> picker = "New home" to { p: Place -> Places.setHome(p); banner("Home set: ${p.name}") }
            "work" -> picker = "New work" to { p: Place -> Places.setWork(p); banner("Work set: ${p.name}") }
        }
        super.onCreate(savedInstanceState)
    }

    private fun here() = NavState.location.value?.let { Point.fromLngLat(it.longitude, it.latitude) }
    private fun detail(p: Place): String = listOfNotNull(
        here()?.let { formatDistance(SearchClient.distance(it, p.point)) }, p.address.ifBlank { null },
    ).joinToString("  ·  ")

    override fun build() {
        picker?.let { (title, onPick) -> searchCard(title, onPick) }

        header("Home & Work")
        val hw = card()
        savedRow(hw, "⌂", "Home", Places.home.value, "home",
            onRename = { Places.renameHome(it) }, onClear = { Places.clearHome() })
        divider(hw)
        savedRow(hw, "◆", "Work", Places.work.value, "work",
            onRename = { Places.renameWork(it) }, onClear = { Places.clearWork() })

        header("Favorites")
        val fc = card()
        val favs = Favorites.list.value
        if (favs.isEmpty()) row(fc, "No favorites yet", "Tap ☆ on any search result, or add one here", icon = "☆")
        favs.forEachIndexed { i, p ->
            if (i > 0) divider(fc)
            favoriteRow(fc, p, i, favs.size)
        }
        divider(fc)
        row(fc, "Add a favorite", icon = "+") { openPicker("New favorite") { p -> if (!Favorites.contains(p)) Favorites.toggle(p); banner("Saved ${p.name}") } }

        header("Text my ETA to")
        val ec = card()
        val name = Places.etaName
        if (name == null) {
            row(ec, "Pick a contact", "One tap sends them when you'll arrive", icon = "💬") { chooseContact() }
        } else {
            val actions = actionBox()
            row(ec, name, Places.etaNumber, icon = "💬") { expand(actions, actions.visibility != View.VISIBLE) }
            ec.addView(actions)
            pills(actions, pill("Change") { chooseContact() }, pill("Remove") { Places.clearEtaContact(); render(false) })
            divider(ec)
            val direct = EtaShare.canSendDirectly(this)
            row(ec, if (direct) "Sends with one tap" else "Send without opening Messages",
                if (direct) "Texts go straight out after you confirm" else "Allow Game Maps to send the text itself",
                icon = if (direct) "✓" else "⚡") {
                if (!direct) smsPermission.launch(Manifest.permission.SEND_SMS)
            }
        }

        header("Recent")
        val rc = card()
        val recents = Places.recents.value
        if (recents.isEmpty()) row(rc, "No recent places", icon = "↺")
        recents.take(8).forEachIndexed { i, p ->
            if (i > 0) divider(rc)
            row(rc, p.name, detail(p).ifBlank { null }, icon = "↺", trailing = TextView(this).apply {
                text = "✕"; textSize = 18f; setTextColor(muted); setPadding(px(14f), px(6f), px(6f), px(6f))
                background = pressBg(); setOnClickListener { Places.removeRecent(p); render(false) }
            }) {
                if (!Favorites.contains(p)) Favorites.toggle(p)
                banner("Saved ${p.name} to favorites"); render(false)
            }
        }
        if (recents.isNotEmpty()) pills(rc, pill("Clear recents") { Places.clearRecents(); render(false) })
    }

    // --- Rows -----------------------------------------------------------------------------

    private fun actionBox() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; visibility = View.GONE
    }

    private fun savedRow(
        into: LinearLayout, icon: String, label: String, p: Place?, key: String,
        onRename: (String) -> Unit, onClear: () -> Unit,
    ) {
        if (p == null) {
            row(into, "Set $label", "Search for the address", icon = icon) {
                openPicker("New ${label.lowercase()}") { np ->
                    if (key == "home") Places.setHome(np) else Places.setWork(np); banner("$label set: ${np.name}")
                }
            }
            return
        }
        val actions = actionBox()
        row(into, "$label  ·  ${p.name}", detail(p).ifBlank { null }, icon = icon) {
            expand(actions, actions.visibility != View.VISIBLE)
        }
        into.addView(actions)
        pills(actions,
            pill("Change", strong = true) {
                openPicker("New ${label.lowercase()}") { np ->
                    if (key == "home") Places.setHome(np) else Places.setWork(np); banner("$label set: ${np.name}")
                }
            },
            pill("Rename") { renameIn(actions, p.name) { onRename(it) } },
            pill("Clear") { onClear(); banner("$label cleared"); render(false) },
        )
    }

    private fun favoriteRow(into: LinearLayout, p: Place, index: Int, count: Int) {
        val actions = actionBox()
        row(into, p.name, detail(p).ifBlank { null }, icon = "★") { expand(actions, actions.visibility != View.VISIBLE) }
        into.addView(actions)
        val scroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        actions.addView(scroll)
        val holder = LinearLayout(this)
        scroll.addView(holder)
        pills(holder,
            pill("Rename") { renameIn(actions, p.name) { Favorites.rename(p, it) } },
            pill("↑") { Favorites.move(p, -1); render(false) }.apply { isEnabled = index > 0; alpha = if (index > 0) 1f else 0.4f },
            pill("↓") { Favorites.move(p, +1); render(false) }.apply { isEnabled = index < count - 1; alpha = if (index < count - 1) 1f else 0.4f },
            pill("Make Home") { Places.setHome(p); banner("Home set: ${p.name}"); render(false) },
            pill("Make Work") { Places.setWork(p); banner("Work set: ${p.name}"); render(false) },
            pill("Remove") { Favorites.remove(p); banner("Removed ${p.name}"); render(false) },
        )
    }

    /** Swap a row's action pills for a name field + Save. */
    private fun renameIn(box: LinearLayout, current: String, onSave: (String) -> Unit) {
        box.removeAllViews()
        val field = editField("Name", current)
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(px(10f), px(4f), px(10f), px(10f))
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        wrap.addView(field, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(8f) })
        wrap.addView(pill("Save", strong = true) {
            onSave(field.text.toString()); hideKeyboard(field); banner("Renamed"); render(false)
        })
        box.addView(wrap)
        field.requestFocus(); field.selectAll(); showKeyboard(field)
    }

    // --- Search box for picking a place ---------------------------------------------------

    private fun openPicker(title: String, onPick: (Place) -> Unit) {
        picker = title to onPick
        render(animate = false)
    }

    private fun searchCard(title: String, onPick: (Place) -> Unit) {
        header(title)
        val c = card()
        val field = editField("Search a place or address")
        val box = LinearLayout(this).apply { setPadding(px(10f), px(10f), px(10f), px(6f)) }
        box.addView(field, LinearLayout.LayoutParams(-1, -2))
        c.addView(box)
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        c.addView(results)
        pills(c, pill("Cancel") { picker = null; hideKeyboard(field); render(false) })
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun afterTextChanged(e: Editable?) {
                searchJob?.cancel()
                val q = e?.toString().orEmpty()
                if (q.trim().length < 2) { results.removeAllViews(); return }
                searchJob = lifecycleScope.launch {
                    delay(300)
                    val found = runCatching { SearchClient.suggest(q, here()) }.getOrDefault(emptyList()).take(5)
                    results.removeAllViews()
                    if (found.isEmpty()) row(results, "No matches", icon = "·")
                    found.forEachIndexed { i, p ->
                        val r = row(results, p.name, detail(p).ifBlank { null }, icon = "›") {
                            hideKeyboard(field); picker = null; onPick(p); render(false)
                        }
                        r.alpha = 0f; r.translationY = 8 * dp
                        r.animate().alpha(1f).translationY(0f).setStartDelay(i * 35L).setDuration(220).start()
                    }
                }
            }
        })
        field.post { field.requestFocus(); showKeyboard(field) }
    }

    private fun chooseContact() {
        runCatching {
            pickContact.launch(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI))
        }.onFailure { banner("No contacts app found") }
    }

    private fun showKeyboard(v: EditText) = getSystemService(InputMethodManager::class.java).showSoftInput(v, 0)
    private fun hideKeyboard(v: View) = getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(v.windowToken, 0)

    companion object {
        /** "home" / "work": open straight into picking that place. */
        const val EXTRA_PICK = "pick"
    }
}
