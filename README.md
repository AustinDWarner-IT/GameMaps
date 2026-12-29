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
- **Traffic-ahead warnings:** with a TomTom key, slowdowns on your route are shown and spoken about a mile ahead (two on the highway): "Heavy traffic ahead in half a mile, adds 4 min".
  - **Road incidents:** construction, lane and road closures, crashes, stalled vehicles, hazards (objects on the road), flooding, ice and fog on your route show as icons on the phone and car maps (red ring = closures, crashes, hazards, bad weather; amber = work zones, stalled cars). Each is spoken once about half a mile ahead (a mile on the highway), in TomTom's words when they're specific: "Right lane closed ahead in half a mile". Only incidents on your side of the road count; ones you've passed disappear. Tap an icon on the phone for details (which stretch, how long it adds, until when). Refreshed with the traffic every 5 minutes. Needs the TomTom key; police reports aren't available from any free source.
- **Traffic lights & stop signs:** the ones on your route stand at their intersections on the phone and car maps, and disappear as you pass them. Only signs facing you are shown: side-street and oncoming stop signs, and lights on roads that cross over or under you, are left out. When the light (or stop sign) you turn at is the next one coming up, directions say so on both screens and out loud: "At the light, turn left onto Main Street". Comes from OpenStreetMap (free, no key), so a few may be missing or out of date; it's loaded a few miles at a time while you drive. Turn off **Traffic lights & stop signs** in Options (phone or car).
- **License plate cameras:** Flock and other plate-reading cameras beside your route show on the phone and car maps (violet ring), with how many each route choice has ("6 plate cameras") and how many you've passed ("2 of 6") on the **Ride** dashboard and the car's **More** screen; the arrival card gives the final number. They're never announced. The count covers the whole route, a reroute or traffic refresh keeps what you've already passed, and a camera you go by twice counts once. Locations are the ones volunteers have mapped in OpenStreetMap (what DeFlock shows; free, no key), so there can be more than it knows about. Only ~10 km map squares are requested, not your exact route. Turn off **License plate cameras** in Options (phone or car).
- **Voice search:** tap 🎤 and say a place ("take me to the nearest Costco"), "take me home", "go to work", "add a stop for gas", "faster route" or "end route".
  - **In the car:** tap the 🎤 on the map (beside zoom; it's there with or without a route) or **Places › 🎤 Search by voice**, and say the same things. It listens through the car's microphone (Android Auto car API 5+, Android 13+ phone; otherwise the phone's own recognizer). A place or category opens a results list (nearest first) with what you said in the search box; tap one for the usual route choices. When parked you can also type in that box (Android Auto blocks the keyboard while driving). The phone asks once for microphone access so the car never has to.
- **Open from other apps:** tap an address in Contacts, Calendar, Messages or a web page and pick Game Maps, or **Share** an address / Google Maps place to Game Maps. In the car, "Hey Google, navigate to …" works when Game Maps is your car's nav app.
- **Motion:** tapping the search bar sweeps its underline out from your finger and lifts the bar; the places list bursts open from where you tapped, **+ Stop** results grow out of the button, and a tapped map icon's card grows out of the icon.
  - **Starting a route:** the camera rises over your spot, then swoops down behind the arrow into the driving view (from the route choices it's one long swoop down), while the route line shoots out from the car to the destination. A soft ring keeps pulsing out from the destination (and any stops) while a route is up.
  - **Arriving:** the camera glides in over the destination, 3D buildings rise, and it slowly circles while the arrival card is up.
- **Arrival:** a themed card with trip time, distance, top and average speed, plus all-time totals. Tap to dismiss (or it fades after 7 s) and the route ends.
- **Route choices:** pick a place and the map zooms out to show up to 3 ways there, with travel times on the lines. The panel lists each one (time, distance, main roads, "Fastest" / "+4 min" / traffic delay); tap a row or a faded line on the map to pick it, then **▶ START**. ✕ or Back cancels. Car: picking a place in **Places** opens the same choices in Android Auto's route-preview screen with **Go**. Turn off **Compare routes first** in Options to start straight away. (Voice and "open from other apps" always start straight away.)
- **Driving view:** while navigating, the camera tilts to look down the road, zooms in closer on your arrow, sits the arrow low on screen, and glides continuously as you move and turn. The route line starts right under the arrow and the part behind you disappears as you drive (a fresh route that starts a little ahead, after a reroute or traffic refresh, is joined back to the arrow). Turn off **3D driving view** for the flat top-down radar.
  - **Eye-level view at turns:** coming up on a turn or exit (from ~250–700 m out, further at speed), the camera swoops lower and closer and 3D buildings rise, fully in by ~40 m before the turn, then eases back after. "Continue", "keep straight", merges and arrival don't trigger it. Turn off **Eye-level view at turns** in Options (phone or car) to go back to the small zoom-in before turns.
  - **Time left (car):** a badge above the speedometer shows the time and distance left: green when the road ahead is clear, yellow when traffic is slowing you down (about 8%+ longer than normal, or 10+ minutes), red when it's heavy (30%+ longer, or 20+ minutes). Under 2 minutes of delay is always green, and traffic you've already passed doesn't count. Without a TomTom key there's no live traffic, so the badge keeps the theme's own colors.
  - **Car screen:** sits a bit closer than the phone (including on highways); the zoom button toggles between that and a wider view.
- **Look around:** pan or pinch the map and it stops following you; **Re-center** brings it back. During a route it snaps back on its own 12 s after you stop touching the map (starting a new route also re-centers).
- **Ending a route:** one tap on the red **✕ End** pill (bottom row), the red **✕** on the turn card, **Menu › End route**, or **End route** on the navigation notification (works from the lock screen). The banner then offers **↩ UNDO** for a few seconds, which brings the route and its trip numbers straight back. Pressing Back while navigating asks once, then ends on the second press. Voice: "end route". Car: **End**.
- **Parked car:** your spot is saved by itself when you arrive, or when the phone leaves Android Auto (more exact). A **P** marker shows it on the map. Tap the marker, **Menu › Find my car**, or the **🅿 Car** chip under the search bar for how long ago and how far, then **🚶 WALK TO MY CAR** for walking directions back (TomTom's pedestrian routing with a key, the OpenStreetMap foot router without). **Menu › Save parking spot** saves it by hand. The spot clears when you get back to the car, reconnect to Android Auto, or drive off from it.
- **Commute heads-up:** on work days, a notification about 25 minutes before you need to leave: "Work: 23 min · leave by 8:10 AM", with live traffic, and another when it's time to go. In the evening, "Home: 31 min" at the time you usually leave. Tap either to see the routes. Set your arrive-by time, leave time and work days in **Options › Commute heads-up**; **Preview** sends one right away. Needs Home and Work saved. Times are measured Home ↔ Work. Alarms are inexact, so it can land a few minutes late; if Samsung puts the app to sleep, set Game Maps to "Unrestricted" battery use.
- **During a route:** **Faster route?** re-plans from where you are and tells you how much time it saves (live traffic only with a TomTom key). On the car screen it is the **Faster?** action.
- **Guidance:** voice prompts (on), metric units
- **Route:** compare routes first (on); avoid tolls / highways / ferries — TomTom key only (the free OSRM server rejects these). Changing one mid-trip re-routes.
- **Map:** traffic lights & stop signs (on), license plate cameras (on), 3D driving view (on), eye-level view at turns (on), traffic overlay, north-up vs heading-up, auto-zoom with speed
- **Car screen:** keep map clear of the turn card (centers the arrow in the uncovered area), arrow near bottom (more road ahead)
- **Phone:** keep screen on while a route is active

Voice: each turn is called out when it appears, ~20 s before ("In a quarter mile, turn left onto…"), and ~5 s before. Music ducks under it.

## Android Auto (sideload)
The car screen adapts to the head unit: the map and HUD rebuild for whatever size and density the truck reports (800x480 up to wide 1920x720 panels), the speedometer and lane arrows scale to the screen, and they stay inside the part the turn card doesn't cover.

1. Android Auto settings on phone → tap **Version** ~10x → developer settings unlocked.
2. ⋮ menu → **Developer settings** → enable **Unknown sources**.
3. Plug into the truck. "Game Maps" shows in the launcher.
4. Set the destination on the phone; the car screen follows.

Test without the truck: install the **Desktop Head Unit** (SDK Manager → SDK Tools → Android Auto Desktop Head Unit Emulator), start head unit server in AA developer settings, then `adb forward tcp:5277 tcp:5277` and run `desktop-head-unit`.

## Layout
- `assets/styles/gta.json` — the look. Copy it to make RDR/Cyberpunk/etc., pass the filename to `MapStyler.load`.
- `nav/NavState.kt` — step tracking, off-route detection, reroute.
- `nav/RouteClient.kt` — Nominatim + OSRM.
- `car/` — CarAppService, NavigationTemplate screen, map-on-car-surface renderer, Places / Add stop / Trip (More) / Text ETA screens, voice search (`VoiceSearchScreen`, `CarSpeech`, `SearchResultsScreen`).
- `nav/VoiceCommand.kt` — what a spoken phrase means; shared by phone and car, unit-tested (`./gradlew testDebugUnitTest`).
- `ui/` — the themed phone screens (`ThemedScreen` base: cards, pills, toggles, staggered entrance), Saved places, Ride dashboard, Text ETA sheet, theme preview cards.
- `tools/make_theme_styles.py` — generates the Neon / Wasteland / Tactical map styles from `gta.json`.

## Known gaps / next
- OSRM demo server is best-effort; self-host OSRM/Valhalla if it gets flaky.
