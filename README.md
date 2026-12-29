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
Phone: **☰ Menu** (bottom right) unfolds from the button: **Ride**, **Text my ETA** (during a route), **Saved places**, **Trip planner**, **Offline maps**, **Options**. Each screen is skinned in the current map theme, opens with a reveal from what you tapped, and its cards slide in one after another.

- **Saved places:** change, rename or clear Home and Work (search for the new address right there); rename, reorder or remove favorites, or make one your Home/Work; add a favorite by search; clear recents. Also reachable from **✎ Edit** next to the Home/Work chips under the search bar.
- **Text my ETA:** pick a contact once in Saved places. During a route, **Menu › Text my ETA** (or **Text ETA** on the Ride screen) shows the message, e.g. "On my way to Target 🚗 Should be there around 6:42 PM — 14 min, 6.2 mi away", which you can edit, and only sends when you tap **Send**. Allow "Send without opening Messages" once for one-tap sending; otherwise it opens Messages with the text filled in. Car: **More › Text … my ETA** shows the text and asks Send / Cancel.
- **Ride dashboard:** while navigating, a big arrival time, time and distance left, a progress bar with your stops, and live tiles (speed, average, top speed, time driving, distance driven, traffic delay, next stop) updating every second. Always: all-time totals and your last 50 trips. Tap the ETA line on the turn card to jump here. Car: **More** shows the same trip numbers.
- **Offline maps:** save 5, 10 or 20 miles around you, Home or Work (up to about 10, 20 or 45 MB around a big city). Inside a saved area the streets, names and places come straight off the phone, on the phone and car maps, in every theme, with no signal needed. Each area can be updated, finished if it was interrupted, or deleted. Finding places, new routes, traffic and weather still need a connection; a route you've already started keeps going, and missed turns are covered (next point).
- **Missed a turn with no signal:** the app works out the way back to your route from the streets saved on the phone, with the usual turn-by-turn, and never skips a stop. When signal returns it gets a fresh route by itself. For this it saves the map along each route as you start it (about the next 60 miles, topped up as you drive; kept 30 days, 80 MB at most). Turn that off with **Options › Save the map along your route**. If signal is there but too weak to answer within 7 seconds, it goes by the saved map too. Saved maps don't know "no left turn" signs or live traffic, so go by the signs.
  - Downloads follow OpenFreeMap's terms: at most 3,000 squares and 50 MB each, 4 requests at a time, only when you start one.
- **Trip planner:** pick where you're going, up to 8 stops with how long you'll be at each, and when you need to be there. It shows when to leave and when you'd reach each stop, with 10 minutes to spare (adjustable). You get a reminder about an hour before, another if you now need to leave 5+ minutes sooner, and "Time to go" 5 minutes ahead, with **Start trip** right on it. Trips due within a day are also at the top of **Places** in the car. With a TomTom key the drive times expect the usual traffic for that day and time; without one they don't include traffic. Time at stops counts toward when to leave, but the arrival time on the map is driving only.
- **Trip replay:** every drive that ends at its destination is recorded on the phone. When you arrive, tap **▶ Watch the drive** on the arrival card (it also plays by itself once the card fades, if you're parked and Android Auto isn't connected): the map pulls back and your drive draws itself out, blue where you were slow, red where you were fastest, with your top speed marked where you hit it. The last 30 drives can be replayed from **Ride › Recent trips**. Drives never leave the phone, aren't part of Android's cloud backup, and are erased with **Clear history**. Toggle in Options.
- **Landscape:** turn the phone sideways and the search, results and turn card move to a left column, the speedometer to the right, and the map re-centers. Nothing reloads.

## Options
Phone: **☰ Menu › Options**. Car: **Options** in the action strip (**More › Options** during a route).

- **Map theme:** pick from painted preview cards (each one shows that theme's roads, river, route, arrow and markers); the Options screen itself re-skins as you tap. City (GTA-style), Frontier (RDR2-style parchment), Nordic (Skyrim-style stone & snow), plus five originals: **Neon** (glowing synthwave streets, scanlines, hex markers), **Wasteland** (rust and dust, hazard-plate markers) **Tactical** (night-vision green grid, bracket markers, amber reticle destination), **Space** (starship console: thin glowing blue roads on deep black, orange course, orbit-ring markers, star specks) and **Samurai** (black ink roads on rice paper, red seal markers, blossom-pink parks and petals). Switches live on phone and car. Each theme has its own map colors, HUD (card, fonts, accent), texture over the map (dark vignette / paper grain with burnt edges / frosted edges), POI markers (round blips / inked stamps / gold diamonds), destination marker and arrow. Frontier adds a compass rose; Nordic adds a compass strip that points toward your destination. All art is drawn in code (`map/ThemeArt.kt`, `map/MapDecor.kt`), nothing is taken from the games. To add a theme, drop a style JSON in `app/src/main/assets/styles/` and add an entry to `map/MapTheme.kt`.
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
- **Weather on your route:** the forecast for each stretch at the time you'll be there (Open-Meteo, free, no key). Rain, heavy rain, snow, ice, thunderstorms and fog show as blue-ringed icons where you'll meet them, on the phone and car maps. "Heavy rain in 40 min · 61° when you arrive" shows in the route choices, on **Ride** and on the car's **Trip** screen, and bad weather is spoken once at the start. Looked up again every 15 minutes. About ten positions along the route, rounded to roughly a kilometer, are sent to Open-Meteo. Toggle in Options.
- **License plate cameras:** Flock and other plate-reading cameras beside your route show on the phone and car maps (violet ring), with how many each route choice has ("6 plate cameras") and how many you've passed ("2 of 6") on the **Ride** dashboard and the car's **More** screen; the arrival card gives the final number. They're never announced. The count covers the whole route, a reroute or traffic refresh keeps what you've already passed, and a camera you go by twice counts once. Locations are the ones volunteers have mapped in OpenStreetMap (what DeFlock shows; free, no key), so there can be more than it knows about. Only ~10 km map squares are requested, not your exact route. Turn off **License plate cameras** in Options (phone or car).
- **Voice search:** tap 🎤 and say a place ("take me to the nearest Costco"), "take me home", "go to work", "add a stop for gas", "faster route" or "end route".
  - **In the car:** tap the 🎤 on the map (beside zoom; it's there with or without a route) or **Places › 🎤 Search by voice**, and say the same things. It listens through the car's microphone (Android Auto car API 5+, Android 13+ phone; otherwise the phone's own recognizer). A place or category opens a results list (nearest first) with what you said in the search box; tap one for the usual route choices. When parked you can also type in that box (Android Auto blocks the keyboard while driving). The phone asks once for microphone access so the car never has to.
- **Open from other apps:** tap an address in Contacts, Calendar, Messages or a web page and pick Game Maps (`geo:` and `google.navigation:` links), tap a Google Maps link (`maps.google.com`, `google.com/maps/…`, `goo.gl/maps`, `maps.app.goo.gl`), or **Share** an address / Google Maps place to Game Maps. The address is looked up and the route starts right away. Google owns those web domains, so Android can't make Game Maps their default by itself: the first time, pick Game Maps in the "Open with" sheet, or turn it on under App info › **Open by default** › **Add links**. In the car, "Hey Google, navigate to …" works when Game Maps is your car's nav app.
- **Motion:** tapping the search bar sweeps its underline out from your finger and lifts the bar; the places list bursts open from where you tapped, **+ Stop** results grow out of the button, and a tapped map icon's card grows out of the icon.
  - **Starting a route:** the camera rises over your spot, then swoops down behind the arrow into the driving view (from the route choices it's one long swoop down), while the route line shoots out from the car to the destination. A soft ring keeps pulsing out from the destination (and any stops) while a route is up.
  - **Arriving:** the camera glides in over the destination, 3D buildings rise, and it slowly circles while the arrival card is up.
- **Arrival:** counts as arrived within ~30 m of the destination, or once you've driven past it and are slowing or stopped (a parking lot behind the pin). "Arrived" shows for 4 s, then the route, its line and guidance clear on their own and the camera goes back to free drive. The navigation hold on GPS is released, so the foreground service stops unless the phone app is open or Android Auto is connected. The themed card with trip time, distance, top and average speed and all-time totals still shows on the phone.
- **Route choices:** pick a place and the map zooms out to show up to 3 ways there, with travel times on the lines. The panel lists each one (time, distance, main roads, "Fastest" / "+4 min" / traffic delay); tap a row or a faded line on the map to pick it, then **▶ START**. ✕ or Back cancels. Car: picking a place in **Places** opens the same choices in Android Auto's route-preview screen with **Go**. Turn off **Compare routes first** in Options to start straight away. (Voice and "open from other apps" always start straight away.)
- **Driving view:** while navigating, or free-driving above ~10 mph, the camera goes heading-up and tilted (55°) to look down the road, with the vehicle low on screen. Zoom follows speed like Google Maps: close in town (zoom 18 when crawling, 17 at 30 mph), pulled back on the highway (16 at 60, 15.6 at 75+) (the car screen stays closer: never past 16.8). Zoom, tilt and rotation ease toward their targets, so nothing snaps. Turn off **3D driving view** for the flat top-down radar.
  - **Eye-level view at turns:** coming up on a turn or exit (from ~250–700 m out, further at speed), the camera swoops lower and closer and 3D buildings rise, fully in by ~40 m before the turn, then eases back after. "Continue", "keep straight", merges and arrival don't trigger it. Turn off **Eye-level view at turns** in Options (phone or car) to go back to the small zoom-in before turns.
  - **Time left (car):** a badge above the speedometer shows the time and distance left: green when the road ahead is clear, yellow when traffic is slowing you down (about 8%+ longer than normal, or 10+ minutes), red when it's heavy (30%+ longer, or 20+ minutes). Under 2 minutes of delay is always green, and traffic you've already passed doesn't count. Without a TomTom key there's no live traffic, so the badge keeps the theme's own colors.
  - **Car screen:** sits a bit closer than the phone (including on highways); the zoom button toggles between that and a wider view.
- **Smooth movement:** GPS is asked for a fix every 100 ms at high accuracy (most phones deliver 1-10 a second). Between fixes the vehicle is dead-reckoned every frame (60 fps) from its speed and heading, following the route line's curves while on the route. A new fix doesn't make the marker jump: the difference is eased out over ~300 ms. Heading is low-pass filtered and held while stopped, and GPS wander while parked is ignored. The camera follows the interpolated position every frame (`nav/Motion.kt`, `map/MapDriver.kt`).
- **Your vehicle:** pick the marker you drive around as: the theme's arrow, pickup truck, sedan, SUV, sports car or motorcycle (**Options › Your vehicle** on the phone, or in the car while parked). Drawn in the current theme's colors and saved.
- **The route gets eaten:** the line starts right under your vehicle and the part behind you disappears as you drive. The first couple of kilometers are redrawn about 12 times a second; the long rest only now and then, so it stays exact on long trips too.
- **Snap to road:** the marker always sits on a road: the nearest one whose direction matches yours within ~30°. Candidates come from the route itself (already matched by the router), the road shapes in the map tiles on screen (free, no network), or OSRM's map-matching service when no map is drawing.
- **Off route and rerouting:** you're off route after 3 checks in a row (about a second apart) more than ~40 m from the line, when driving against the route's direction, or after settling on a parallel road the route doesn't use. A **Rerouting…** banner shows and the new route starts from the road you're on in the direction you're going (TomTom `vehicleHeading` / OSRM `bearings`), so it never sends you back to the turn you missed. Reroutes are at least 10 s apart.
- **Dallas freeways:**
  - *TEXpress / toll lanes vs general lanes* (LBJ/635, 35E, the Tollway, Bush): the map tiles mark toll lanes. When the general lanes are jammed (live traffic) and you're doing 45+ you're placed in the express lanes, and in the general lanes when you're crawling with traffic. Switching between them only counts after passing a ramp, or after 8 s of consistent evidence.
  - *Frontage roads vs main lanes:* 65+ mph is never the frontage road. Stopped with the freeway flowing freely leans toward the frontage road. Changing between them also needs a ramp.
  - *Stacked interchanges* (High Five, Mixmaster, 35E/30): when the GPS drops out, gets inaccurate or you're among multi-level bridges, the vehicle coasts on its last speed and heading (up to 45 s), wild fixes are ignored, and off-route / arrival decisions wait until GPS is good again for a few seconds.
  - *Avoid tolls:* if you end up on a toll road anyway, the reroute keeps going forward and takes the next exit ("On a toll road: exiting at the next exit") instead of turning around. Avoiding tolls needs a TomTom key.
- **Phone while on Android Auto:** the car screen has the map, so the phone shows a big guidance card instead of a second map: next turn, distance to it, lane arrows, arrival time, time and distance left (with traffic delay), speed and limit, and **✕ End route**. **Show map** switches the phone back to the map until the next route or the next time you connect.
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
**Car screen controls.** Android Auto doesn't let you tap icons on the map, so the map has four buttons instead:
- **Zoom / Re-center:** zooms out for an overview. Re-center (shown when zoomed out or a place is highlighted) goes back to following you.
- **Search:** a list of nearby places (gas first; the top button cycles Food, Coffee, Parking, EV charging, Groceries). Each one is a numbered marker on the map. Tap a row to highlight it on the map, tap it again for the route choices, then **Go**. **Search** with the keyboard works while parked.
- **Mute / unmute** voice guidance.
- **🎤 Voice search:** say a place or a command (see Voice search above).

While moving, Options, the vehicle picker and keyboard search show "Available when parked", and Android Auto shortens lists on its own. The car app is a NAVIGATION category Car App Library app (`androidx.car.app` 1.8.0 + `app-projected`). It draws the map on the car's surface (`SurfaceCallback`) under a `NavigationTemplate`, and the Nearby list is a `PlaceListNavigationTemplate`. Debug builds accept any Android Auto host (`ALLOW_ALL_HOSTS_VALIDATOR`). Release builds only accept the hosts Google signs.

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
5. Set the destination on the phone, or use **Search** / **Places** on the car screen.

### 2026 GMC Sierra, step by step
The gas and diesel 2026 Sierra 1500 / HD with the 13.4" screen supports Android Auto wired and wireless. The **Sierra EV does not**: GM removed Android Auto from its EVs, so Game Maps can't show on that truck's screen.

On the phone (Samsung, Android 17), once:
1. **Android Auto developer mode:** Settings → Connected devices → **Android Auto** → scroll to **Version** at the bottom and tap it about 10 times → OK. Then ⋮ (top right) → **Developer settings**.
2. In Developer settings, turn on **Unknown sources**. This only covers older apps; Game Maps still needs the UnknownAuto install above. Leave **Application mode** on Release.
3. Install the build through UnknownAuto (above) and check the two installer lines.
4. Battery: Settings → Apps → Game Maps → Battery → **Unrestricted**, so Samsung doesn't stop navigation in the background.

In the truck, once:
5. Truck screen: **Settings → Apps → Phone projection** (some builds: Settings → **Android Auto**) and make sure Android Auto is on.
6. Wired: use a data USB-C cable in the **front** USB-C port by the dash (the console's rear ports are charge-only on many trims). Wireless: on the truck, **Phone → Add phone**, pair over Bluetooth, and accept "Use Android Auto wirelessly" on the phone.
7. On the phone: Android Auto settings → **Customize launcher** → check **Game Maps** and drag it near the top. If it isn't listed, Android Auto refused the install: reinstall through UnknownAuto.
8. On the truck: Android Auto → launcher (grid icon) → **Game Maps**. If the truck asks, set it as the navigation app.

After every new build, repeat step 3 only (unplug first, then reconnect).

A plain Android Studio / `adb install -r` update drops the label again, and Android Auto hides the app until you reinstall through UnknownAuto. Keep the same signing key and don't lower `versionCode`, or the install fails.

If Android Auto still hides it, its own verdict is in `adb shell dumpsys activity service com.google.android.projection.gearhead | grep -E 'CAR.VALIDATOR.*gamemaps'` (open **Customize launcher** first so it re-checks). No line for Game Maps means it was accepted.

Tested on a Samsung Galaxy with Android 17 and Android Auto 18.2.

Test without the truck: install the **Desktop Head Unit** (SDK Manager → SDK Tools → Android Auto Desktop Head Unit Emulator), start head unit server in AA developer settings, then `adb forward tcp:5277 tcp:5277` and run `desktop-head-unit`.

## Layout
- `assets/styles/gta.json` — the look. Copy it to make RDR/Cyberpunk/etc., pass the filename to `MapStyler.load`.
- `nav/NavState.kt` — step tracking, off-route detection, reroute, arrival.
- `nav/Motion.kt` — 60 fps dead reckoning between fixes; `nav/RoadSnap.kt` — snap-to-road and parallel-road (express / frontage) logic; `nav/Geo.kt` — geometry.
- `map/MapDriver.kt` — per-frame follow camera, vehicle marker, route trail; `map/Vehicle.kt` — vehicle art.
- `nav/RouteClient.kt` — Nominatim + OSRM.
- `car/` — CarAppService, NavigationTemplate screen, map-on-car-surface renderer, Places / Add stop / Trip (More) / Text ETA screens, voice search (`VoiceSearchScreen`, `CarSpeech`, `SearchResultsScreen`).
- `nav/VoiceCommand.kt` — what a spoken phrase means; shared by phone and car, unit-tested (`./gradlew testDebugUnitTest`).
- `ui/` — the themed phone screens (`ThemedScreen` base: cards, pills, toggles, staggered entrance), Saved places, Ride dashboard, Text ETA sheet, theme preview cards.
- `weather/RouteWeather.kt` — forecast along the route; `nav/TripTrail.kt` + `map/ReplayPlayer.kt` — recorded drives and their replay.
- `offline/` — saved map areas: what to download, where it's kept, and answering the map's requests from it. `RoadTiles.kt` + `RoadGraph.kt` + `Rejoin.kt` read the streets out of saved squares and find the way back to a route.
- `nav/TripPlan.kt` + `nav/TripPlans.kt` — planned trips: when to leave, re-checks and reminders; `ui/TripPlannerActivity.kt` is the screen.
- `tools/make_theme_styles.py` — generates the Neon / Wasteland / Tactical / Space / Samurai map styles from `gta.json`.

## Known gaps / next
- Lane-set and frontage-road decisions are heuristics on speed, live traffic and the tile data. They should be checked on the actual Dallas corridors and tuned (thresholds in `nav/RoadSnap.kt`).
- The car map can't be panned by dragging: Android Auto only sends drag events with a Pan button, and the map's four button slots are in use.
- OSRM demo server is best-effort; self-host OSRM/Valhalla if it gets flaky.
