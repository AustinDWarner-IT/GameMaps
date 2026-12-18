# Game Maps (personal)

GTA-style navigation for phone + Android Auto. MapLibre + OpenFreeMap tiles, Nominatim geocoding, OSRM routing. No API keys, $0.

## Build
1. Open the `GameMaps` folder in Android Studio (Ladybug or newer). Let it sync; if it asks about the Gradle wrapper, accept.
2. Plug in your phone (USB debugging on) → Run.
3. Grant location + notifications. Type a destination → GO.

## Live traffic (TomTom, free)
1. Sign up at developer.tomtom.com (no card) → copy your API key.
2. In the project root, open `local.properties` (Android Studio creates it) and add:
   `tomtom.key=YOUR_KEY`
3. Rebuild. With a key you get: traffic overlay (slow = orange→red glow, closed = dark red),
   traffic-aware routing + ETA with delay, and a re-check every 5 min that swaps to a
   faster route and tells you how much it saves.
   No key = OSRM routing, no traffic.

## Menu & screens
Phone: **☰ Menu** (bottom right) unfolds from the button: **Ride**, **Text my ETA** (during a route), **Saved places**, **Options**. Each screen is skinned in the current map theme, opens with a reveal from what you tapped, and its cards slide in one after another.

- **Saved places:** change, rename or clear Home and Work (search for the new address right there); rename, reorder or remove favorites, or make one your Home/Work; add a favorite by search; clear recents. Also reachable from **✎ Edit** next to the Home/Work chips under the search bar.
- **Text my ETA:** pick a contact once in Saved places. During a route, **Menu › Text my ETA** (or **Text ETA** on the Ride screen) shows the message, e.g. "On my way to Target 🚗 Should be there around 6:42 PM — 14 min, 6.2 mi away", which you can edit, and only sends when you tap **Send**. Allow "Send without opening Messages" once for one-tap sending; otherwise it opens Messages with the text filled in. Car: **More › Text … my ETA** shows the text and asks Send / Cancel.
- **Ride dashboard:** while navigating, a big arrival time, time and distance left, a progress bar with your stops, and live tiles (speed, average, top speed, time driving, distance driven, traffic delay, next stop) updating every second. Always: all-time totals and your last 50 trips. Tap the ETA line on the turn card to jump here. Car: **More** shows the same trip numbers.
- **Landscape:** turn the phone sideways and the search, results and turn card move to a left column, the speedometer to the right, and the map re-centers. Nothing reloads.

## Options
Phone: **☰ Menu › Options**. Car: **Options** in the action strip (**More › Options** during a route).

- **Map theme:** pick from painted preview cards (each one shows that theme's roads, river, route, arrow and markers); the Options screen itself re-skins as you tap. City (GTA-style), Frontier (RDR2-style parchment), Nordic (Skyrim-style stone & snow), plus three new originals: **Neon** (glowing synthwave streets, scanlines, hex markers), **Wasteland** (rust and dust, hazard-plate markers) and **Tactical** (night-vision green grid, bracket markers, amber reticle destination). Switches live on phone and car. Each theme has its own map colors, HUD (card, fonts, accent), texture over the map (dark vignette / paper grain with burnt edges / frosted edges), POI markers (round blips / inked stamps / gold diamonds), destination marker and arrow. Frontier adds a compass rose; Nordic adds a compass strip that points toward your destination. All art is drawn in code (`map/ThemeArt.kt`, `map/MapDecor.kt`), nothing is taken from the games. To add a theme, drop a style JSON in `app/src/main/assets/styles/` and add an entry to `map/MapTheme.kt`.
  - The phone HUD has no boxes: text floats over themed gradient shading at the screen edges. The turn card, route buttons and alerts fade and slide in and out, instructions slide when they change, buttons squish when pressed, and the map cross-fades when you switch themes (`HudAnim.kt`, Android's built-in animators, no extra libraries).
  - Debug builds include an icon sheet for reviewing the art: `adb shell am start -n dev.austin.gamemaps/.ArtPreviewActivity`.
- **Search:** type a place, chain, address or category ("gas", "coffee", "ev") and matches appear as you type, nearest first. Typos are fine. Uses TomTom search with a key, free OpenStreetMap search (Photon + Nominatim) without.
- **Favorites:** tap ☆ on a search result or on the turn card to save a place. Tap the empty search bar to see them; tap one to go, long-press to remove. On the car screen, **Favorites** appears when no route is active.
- **Home & Work + recents:** tap the empty search bar for one-tap **⌂ Home** / **◆ Work** (tap "Set Home" the first time, long-press to change), your favorites, and recent places (long-press to remove). On the car screen it's **Places**.
- **Stops:** during a route, **+ Stop** lists gas, food, coffee, EV charging, parking or groceries *along your route*, each with how many minutes it adds (TomTom). Any search result also gets **+ STOP**. Stops are kept in driving order, ticked off as you reach them, and the next one can be skipped. Car screen: **+ Stop**.
- **Speedometer:** your speed with the posted limit beside it (themed sign); the number turns red when you're 5+ over. Limits come from the route, or a light TomTom lookup every ~15 s while free-driving. Toggle in Options.
- **Lane guidance:** before a junction where lane choice matters, arrows under the turn instruction show which lanes to use (TomTom routes). Also drawn on the car map.
- **Traffic-ahead warnings:** with a TomTom key, slowdowns on your route are shown and spoken about a mile ahead (two on the highway): "Heavy traffic ahead in half a mile, adds 4 min", road work, closures.
- **Voice search:** tap 🎤 and say a place ("take me to the nearest Costco"), "take me home", "go to work", "add a stop for gas", "faster route" or "end route".
- **Open from other apps:** tap an address in Contacts, Calendar, Messages or a web page and pick Game Maps, or **Share** an address / Google Maps place to Game Maps. In the car, "Hey Google, navigate to …" works when Game Maps is your car's nav app.
- **Motion:** tapping the search bar sweeps its underline out from your finger and lifts the bar; the places list bursts open from where you tapped, **+ Stop** results grow out of the button, and a tapped map icon's card grows out of the icon.
- **Arrival:** a themed card with trip time, distance, top and average speed, plus all-time totals. Tap to dismiss (or it fades after 7 s) and the route ends.
- **Route choices:** pick a place and the map zooms out to show up to 3 ways there, with travel times on the lines. The panel lists each one (time, distance, main roads, "Fastest" / "+4 min" / traffic delay); tap a row or a faded line on the map to pick it, then **▶ START**. ✕ or Back cancels. Car: picking a place in **Places** opens the same choices in Android Auto's route-preview screen with **Go**. Turn off **Compare routes first** in Options to start straight away. (Voice and "open from other apps" always start straight away.)
- **Driving view:** while navigating, the camera tilts to look down the road, zooms in closer on your arrow (closer still for the last ~150 m before a turn), sits the arrow low on screen, and glides continuously as you move and turn. Turn off **3D driving view** for the flat top-down radar.
- **Look around:** pan or pinch the map and it stops following you; **Re-center** brings it back. During a route it snaps back on its own 12 s after you stop touching the map (starting a new route also re-centers).
- **Ending a route:** one tap on the red **✕ End** pill (bottom row), the red **✕** on the turn card, **Menu › End route**, or **End route** on the navigation notification (works from the lock screen). The banner then offers **↩ UNDO** for a few seconds, which brings the route and its trip numbers straight back. Pressing Back while navigating asks once, then ends on the second press. Voice: "end route". Car: **End**.
- **Parked car:** your spot is saved by itself when you arrive, or when the phone leaves Android Auto (more exact). A **P** marker shows it on the map. Tap the marker, **Menu › Find my car**, or the **🅿 Car** chip under the search bar for how long ago and how far, then **🚶 WALK TO MY CAR** for walking directions back (TomTom's pedestrian routing with a key, the OpenStreetMap foot router without). **Menu › Save parking spot** saves it by hand. The spot clears when you get back to the car, reconnect to Android Auto, or drive off from it.
- **Commute heads-up:** on work days, a notification about 25 minutes before you need to leave: "Work: 23 min · leave by 8:10 AM", with live traffic, and another when it's time to go. In the evening, "Home: 31 min" at the time you usually leave. Tap either to see the routes. Set your arrive-by time, leave time and work days in **Options › Commute heads-up**; **Preview** sends one right away. Needs Home and Work saved. Times are measured Home ↔ Work. Alarms are inexact, so it can land a few minutes late; if Samsung puts the app to sleep, set Game Maps to "Unrestricted" battery use.
- **During a route:** **Faster route?** re-plans from where you are and tells you how much time it saves (live traffic only with a TomTom key). On the car screen it is the **Faster?** action.
- **Guidance:** voice prompts (on), metric units
- **Route:** compare routes first (on); avoid tolls / highways / ferries — TomTom key only (the free OSRM server rejects these). Changing one mid-trip re-routes.
- **Map:** 3D driving view (on), traffic overlay, north-up vs heading-up, auto-zoom with speed
- **Car screen:** keep map clear of the turn card (centers the arrow in the uncovered area), arrow near bottom (more road ahead)
- **Phone:** keep screen on while a route is active

Voice: each turn is called out when it appears, ~20 s before ("In a quarter mile, turn left onto…"), and ~5 s before. Music ducks under it.

## Android Auto (sideload)
The car screen adapts to the head unit: the map and HUD rebuild for whatever size and density the truck reports (800x480 up to wide 1920x720 panels), the speedometer and lane arrows scale to the screen, and they stay inside the part the turn card doesn't cover.

Android Auto only lists a Car App Library app that Android records as installed by Google Play. Its **Unknown sources** developer setting does not cover these apps, and an install from Android Studio or `adb install` (even with `-i com.android.vending`) is recorded as requested by the shell, which Android Auto refuses. [UnknownAuto](https://github.com/GitMag/UnknownAuto) (open source, free) installs the APK through the phone's own installer with Google Play as the installer, which Android Auto accepts.

One-time setup:
1. Build UnknownAuto from its repo (`./build.sh`, with `JAVA_HOME` and `ANDROID_HOME` pointing at your JDK 17 and SDK) and `adb install` it. It doesn't need the Play label itself.
2. Don't start Shizuku. On Samsung, the label sticks only when UnknownAuto opens the installer itself; Samsung's installer drops it when the shell (Shizuku) does.

Every time you install a new build:
1. Build Game Maps, then put the APK where UnknownAuto picks it up:
   `adb push app/build/outputs/apk/debug/app-debug.apk /sdcard/Android/data/com.mag.unknownauto/files/pending.apk`
   (or copy it to the phone and use **Load APK or XAPK…** in UnknownAuto).
2. Open UnknownAuto → **Install Game Maps for Android Auto**. The first time, allow **Install unknown apps** for UnknownAuto, go back and tap Install again. Confirm **Update**.
3. UnknownAuto shows "✔ Game Maps installed — Android Auto will accept it". To check by hand:
   `adb shell dumpsys package dev.austin.gamemaps | grep -E 'installerPackageName|initiatingPackageName'`
   should show `installerPackageName=com.android.vending` and `initiatingPackageName=com.google.android.packageinstaller`.
4. Plug into the truck. "Game Maps" shows in the launcher (also listed in Android Auto settings → **Customize launcher**).
5. Set the destination on the phone; the car screen follows.

A plain Android Studio / `adb install -r` update drops the label again, and Android Auto hides the app until you reinstall through UnknownAuto. Keep the same signing key and don't lower `versionCode`, or the install fails.

If Android Auto still hides it, its own verdict is in `adb shell dumpsys activity service com.google.android.projection.gearhead | grep -E 'CAR.VALIDATOR.*gamemaps'` (open **Customize launcher** first so it re-checks). No line for Game Maps means it was accepted.

Tested on a Samsung Galaxy with Android 17 and Android Auto 18.2.

Test without the truck: install the **Desktop Head Unit** (SDK Manager → SDK Tools → Android Auto Desktop Head Unit Emulator), start head unit server in AA developer settings, then `adb forward tcp:5277 tcp:5277` and run `desktop-head-unit`.

## Layout
- `assets/styles/gta.json` — the look. Copy it to make RDR/Cyberpunk/etc., pass the filename to `MapStyler.load`.
- `nav/NavState.kt` — step tracking, off-route detection, reroute.
- `nav/RouteClient.kt` — Nominatim + OSRM.
- `car/` — CarAppService, NavigationTemplate screen, map-on-car-surface renderer, Places / Add stop / Trip (More) / Text ETA screens.
- `ui/` — the themed phone screens (`ThemedScreen` base: cards, pills, toggles, staggered entrance), Saved places, Ride dashboard, Text ETA sheet, theme preview cards.
- `tools/make_theme_styles.py` — generates the Neon / Wasteland / Tactical map styles from `gta.json`.

## Known gaps / next
- No destination search on the car screen (phone only).
- OSRM demo server is best-effort; self-host OSRM/Valhalla if it gets flaky.
