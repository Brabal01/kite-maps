# Changelog

Every version of Kite Maps, newest first. The small number goes up for fixes and polish, and
the middle number for big milestones.

## Aurora navigation/transit follow-up — Stages A–H.2 (unreleased)

Follow-up fixes from the Aurora field review, verified locally at **54 suites / 599 JVM tests**. Current code HEAD: **`76fe95b`**; 12 commits ahead of remote, not yet pushed.

- **Transit coverage:** Olomouc → Brno → Vienna → Olomouc cross-city lines load through an LRU window cache with per-window backoff; Auto departure dedupe, regional bus-terminal hubs and coach map discovery are preserved.
- **Live transit:** 15 s foreground tick / 25 s cell revalidation / 45 s provider freshness gives roughly one real Oběhy refresh per stationary cell every 30 s. Revalidation never ages a provider position early; stale positions never become live. Native SF Symbols and the `.publicTransport` POI filter reduce work; tram/bus simplification runs off the main thread.
- **Waze:** faster polling is **blocked** because the existing live-map/RT paths are not a documented partner feed. The official Partner Hub feed is 2-minute, per-polygon and access-gated. Existing 90 s guided / 120 s same-area / 60 s failure windows remain; a scheduler/coalescing/Retry-After/foreground/setting contract is test-covered.
- **Route traffic:** measured spans now replace the full blue core across their interval in both Apple Maps and MapLibre, with continuous blue/traffic/gray joins, traveled clipping, Traffic-off clearing and severity/freshness-only repaint. Apple’s public basemap traffic is a clarity-preserving guidance fallback only when the accepted route has no measured spans (Valhalla/Apple Directions); plain blue is not presented as free flow.
- **Directed flow:** pure matching by source geometry, direction, spatial coverage, confidence and age rejects opposite carriageways, frontage roads and off-route ramps. No new provider was activated; an authorized flow feed/credentials remain the prerequisite for Valhalla route colours.
- **Lane guidance:** real Valhalla lane arrays now parse correctly when `valid` is omitted, and the ordered arrow strip is no longer coupled to a recommendation. straight-through and dedicated turns show ≥2 provider arrows; only provider-active lanes (or an explicit valid split) are highlighted and receive localized “Use … lane(s)”. Apple steps and textual hints never invent lanes.
- **HUD:** the upcoming-limit tile is now 56 dp wide with a 36 dp sign and tighter padding above the unchanged 66 dp current limit and speed readout. It remains centered, animated, metric/US-aware and accessible.
- **Driving/layout:** stopped follow, live panel anchoring, atomic traveled-overlay swap, 6.7 pt route width, one-tap collapsed alternatives, Photo 4 panel alignment and semantic category pins remain.
- **Ops:** device-only single-slice `ios-arm64` Fast IPA workflow retained (`macos-26-intel`, 360-minute timeout, XcodeGen Release, ad-hoc verification, `Aurora-Kite-iOS-Fast` upload).

**Verified locally:** 599 JVM tests, iOS simulator Kotlin compile, Swift `-parse`, Bash/YAML syntax, `git diff --check`, recorded Oběhy/Valhalla/Waze provider probes. **Pending:** Xcode CI for the final push, physical iPhone 14 frame times, install and the full device checklist (Olomouc Pavlovická/Aut. nádraží, Fotka 1/2/3/4, stopped-video jitter, Hodolanská/17. listopadu, cross-city lines, Branka u Opavy preview→Start traffic, Valhalla lanes in Czechia/abroad, compact speed tile, Oběhy ~30 s refresh, Waze blocked status).

## 0.8.2 (iPhone and Android)

A tidier Settings page. Every switch still works the same; only where things sit has changed.

- **Two groups:** "While driving" (Driving, Cameras, Road alerts, Live cameras) comes first, then
  "The app" (Map, Home and work, Privacy, About). Shorter names and descriptions, bigger text.
- **Driving:** the voice switch moved from the top to the bottom of the page.
- **About:** just the version, GitHub, Share diagnostics and a new **Credits and licences** page,
  where all the thanks now live. Vela is one line there, for the parts of Kite still built on its code.
- **Road alerts:** the green "is Waze working" lines moved to About › Diagnostics.

## 0.8.1 (iPhone and Android)

Fixes from long test drives on both phones (Southampton, the M27, the M3 to Heathrow, A roads to
Oxford, the M4 in Wales and the M8 in Scotland):

- **Speed cameras:** a row of cameras with the same limit (the M3's smart motorway) is warned once, not
  10 times in 9 minutes.
- **Exits:** the banner no longer says "Take exit 42 onto M4" where you leave the M4.
- **Mini roundabouts:** asked for again when the map server is busy, so they don't go missing.
- **Roundabout pictures:** the small ones in "Then" and the far-turn banner go round the right way and
  out at your exit, instead of always one fixed "loop left".
- **Lanes:** "Left lane" is never broken in two; "Then" moves under the lanes on a narrow phone.
- **Spoken distances:** up to 650 yards is said in yards, "half a mile" means about half a mile, and
  the far warning at about 1000 m says "0.6 miles".
- **Voice:** a street name at the start of a sentence keeps its capital ("In 200 yards, Fazeley Street"),
  and it no longer says "onto Windhover Roundabout" when you're already on that roundabout.

## 0.8.0 (iPhone and Android): one app for both phones

A milestone: Kite is now **one app**. The iPhone and Android versions run the very same code
(Kotlin Multiplatform with Compose Multiplatform), so every screen, the map and the driving view
look and work the same on both, and every change lands on both phones at once.

- **Nothing new to learn:** the screens are the Android ones, which already matched the iPhone's.
- **Settings carry over (iPhone):** Home, Work, saved places, recent searches and all your choices
  are brought over the first time 0.8.0 opens.
- **Still iPhone's own:** the next turn on the lock screen and in the Dynamic Island, Siri
  shortcuts ("Take me home with Kite"), voice and voice search.
- **The map** is drawn by MapLibre on both phones through one shared map, so the heat map, cameras,
  lanes and route look identical.

Design ideas picked by Matteo, on both phones:

- **Tab names:** Map, Saved and Settings are written under their icons.
- **Clearer "Then":** the turn after next sits on its own line under the turn, big and bold.
- **Faster route countdown:** "switching in 5 s", so it's clear how long there is to keep yours.
- **"+2 more"** in the Also ahead pill when not every warning fits; the police risk pill sits just under it.
- **Standstill traffic** shows just under the turn banner.
- **Nearest car park first:** "Car park · 3 min walk · Free" and "Nearest of 8 near there" (a tiny unnamed lot doesn't beat a real car park).
- **Search pins:** the picked one on top and the rest faded; piled-up pins tidied away; a tap opens the pin tapped.
- **"No route" says why** when it can: too far to walk or cycle, or the sea in the way.
- **Dartford Crossing price** on the route: "£3.50 a car".
- **12 or 24 hours:** opening hours and charge times follow the phone's clock setting.
- **Cleaner route screen:** picked route bright teal, others grey; slim top bar; small panel with just the picked route and Go.

More design ideas picked by Matteo from the whole-app check, on both phones:

- **Places:** the website shows just its name (tesco.com, no tracking code); the Reviews tab's stars match the
  score at the top and show Google's top review properly; opening hours all follow the phone's clock; the
  travel time on a place follows how you last travelled (drive, cycle or walk).
- **Search:** "Tesco" frames the nearby ones on both phones; the box empties when you back out; offline
  says "No internet" once, not twice. Without Google, the nearest results come first and streets only
  show when you search for one.
- **Saved:** "Removed · Undo" for a few seconds after removing a place, Home or Work; hold Home or Work to
  remove it; Rename starts with the cursor at the end.
- **Settings:** Diagnostics shows a tick or cross per check and says it can take a minute; "motorways",
  not "highways", in the UK whatever the units.
- **Trips:** "arrive tomorrow" on trips that end the next day; walking names the street to turn onto;
  Android's drive notification opens bigger with the turn arrow; turned sideways, the map buttons and
  locate button all fit.
- **Look:** a soft band behind the clock on the satellite map; a dark iPhone keyboard in Kite's dark theme;
  bold teal countdown on the faster route card; other search pins fade more; the Dartford price in bold;
  softer grey for the tabs you're not on; a bigger "Then" arrow.

Fixed after tapping through every screen on both phones:

- Picking Walk for one trip no longer changes the default travel mode in Settings.
- Messages on the map go away by themselves; "No internet" clears once you're back online.
- The map credits, police pill and heat map key stay above the tab bar.
- Add stop shows results while you type; the same place isn't listed several times in search.
- A place card pulled all the way up stops under the search bar.
- Tapping your own route offers to avoid that road even with another route close by.
- iPhone: with location refused, the "Location is off" card shows, as on Android.
- Android: the clock and icons at the top stay readable in Kite's dark theme; Settings menus open by their value.

## 0.7.17 (iPhone and Android)

Ideas from a Kite user on GitHub, picked by Matteo:

- **Driving view by itself:** with Kite open and no route, once you're going faster than about
  15 mph for a few seconds the driving view comes up on its own: the road you're on, its speed
  limit, your speed, speed cameras and drivers' reports ahead. It goes back to the map after two
  minutes parked, or with the ✕. Settings has a switch to turn it off (handy as a passenger).
- **The road's name on the road:** the name of the road you're on is written along the road just
  ahead of the car, like a road marking, instead of in a pill under the arrow.
- **Next turn on the lock screen (iPhone):** the turn arrow, distance and arrival time show on the
  lock screen and in the Dynamic Island while you drive. Android already had this.
- **What's on the route before you go:** the police, roadworks and crash counts on the route card
  can be tapped to show each one on the map and in a list.
- **Avoid a road:** tap a road on the planned route and Kite finds a way round it, with Undo. The
  road stays avoided if Kite has to work out the way again on the drive.
- **Google reviews:** a Reviews tab on a place, with the place's top reviews and a link to all of
  them on Google.
- **Avoid tolls, checked:** with Avoid tolls on, the route card says "No tolls on this route", or
  names the toll road when there was no way round.
- **Start from anywhere:** set a different starting point to see the route and time from there.
- **Parking and the main entrance:** for big places, the route card offers the main entrance and
  nearby car parks to drive to instead.
- **Two close turns:** the Then box shows how far the second turn is after the first.
- **Traffic lights:** only the lights facing your direction are counted and shown.
- **Clean air zones:** routes into London's ULEZ, Birmingham, Bristol, Oxford's zero emission zone
  or Scotland's low emission zones say so on the route card. Settings, Routes has "My car meets
  clean air zone rules" to hide them (Oxford's zone still shows, since only electric cars are free).
  No prices, as before.
- **Detour times:** places found along the route show how much time the stop adds ("+3 min").

## 0.7.16 (iPhone and Android)

Four ideas from a Kite user on GitHub, picked by Matteo:

- **The next speed limit, before you get there:** when the limit is about to drop (say a 60 down
  to a 30), a small sign with the distance appears above your speed sign, about 15 seconds ahead.
  It counts down and goes once the new limit starts. It sits in the same column as the speed sign,
  so it never covers the arrow. It only uses the map's own limits: no limit in the map, no sign.
- **Faster route details:** the "Faster route" card now also says when the new way is longer or
  shorter (by a quarter of a mile or more), and if it adds a pay-later charge like the Dartford
  Crossing. A route that's just faster looks the same as before.
- **3D, 2D or north up in one tap:** a round button on the driving screen, above the speaker. Each
  tap goes to the next: tilted (as before), flat facing the way you go, and flat with north at the
  top (the car moves up to the middle). Directions carry on, and Kite remembers your choice. The
  same button is on the map when you're not on a route, where it replaces the compass: 3D and 2D
  follow you round, north up is the map as before. Dragging the map stops following; Centre on me
  picks it up again.
- **Map zoom while driving:** Settings, Map & display has Closer, Normal and Wider. Kite still zooms
  in for turns and out on long roads; this moves the whole thing in or out. Normal is unchanged.

## 0.7.15 (iPhone and Android)

A clearer map while you drive, picked by Matteo from six ideas (1 to 4):

- **Zoom that follows your next turn:** on a long straight road the map pulls back and tilts up
  so you see far ahead. About 300 yards before a turn it glides in and flattens, so the whole
  junction and the road you turn onto fill the screen, then eases back out after it. The faster
  you're going the further out it stays, so a motorway exit still shows the slip road.
- **A big turn arrow on the road:** the arrow drawn on the road at your next turn is now a chunky
  white arrow with a teal edge, like Waze's, and it reaches further back and further into the
  new road, so it's clear at a glance.
- **Roads that look like British roads:** motorways are a soft blue and A roads a soft green, like
  the road signs (dark and quiet at night, so the teal route still stands out). In the day the
  yellow motorways are now blue too.
- **The next road's name on the map:** the road you're about to turn onto has its name in a teal
  pill on the road itself.
- **Quieter off your route:** while driving, cameras and drivers' reports that aren't on your
  route fade back, and side streets are a little darker. Cameras on your route stay big and bright.

- **Parking is back to manual only.** Kite no longer saves where you parked by itself when a drive
  ends, and the "Save where I parked when a drive ends" switch is gone from Settings. To save your
  spot, tap the P button on the "You've arrived" card or on the map, as before 0.7.12.

## 0.7.14 (iPhone and Android)

- **Speed cameras from Waze's map too.** The free map misses cameras (Thomas Lewis Way in
  Southampton had none), so Kite now also reads the fixed speed cameras in Waze's own map, with
  their limits. A camera both maps hold shows once. Only while Waze is switched on in Settings;
  Waze's map is read in small pieces along your route and kept on the phone for a week.

Fixes from a full check of both apps:

- **Android: Kite no longer freezes for a few seconds when it opens.** Getting the voice ready
  asked the phone's speech app for its whole list of voices while the screen waited. With Google's
  speech app that took up to seven seconds, long enough for Android to call Kite "not responding"
  and sometimes close it. The voice now gets ready in the background.
- **Android: no more long freeze when planning a long drive.** Fitting the turn-by-turn steps
  onto a route of hundreds of miles, placing its speed limits and finding the live cameras along it
  all happened while the screen waited, freezing Kite for up to eight seconds. That work now
  happens in the background.
- **iPhone: the last row in Settings no longer hides under the tab bar.** "About" (and the end of
  longer pages like Road alerts) can now scroll up clear of it.
- **iPhone: Road alerts has a big title** like every other Settings page.
- **Cameras & speed says where cameras come from:** OpenStreetMap, and Waze's map too while Road
  alerts are on (iPhone and Android).

## 0.7.13 (iPhone and Android)

A new, lighter look for the map and the driving screen, picked by Matteo from three mockups
("C · Light"). Only the looks change: everything works the way it did.

- **See-through turn strip:** the big green banner is gone. The next turn sits on one slim
  see-through strip, with the arrow (or the roundabout) and your lane in teal, and the distance
  still the biggest thing on it. The lanes get a second row only when there are lanes to show.
- **Slim trip bar:** one thin pill at the bottom with the arrival time in teal, then the minutes
  and miles left. End trip and the steps list are still at either end.
- **Camera warning as one bright pill:** still orange, still pulses, still red when you're over,
  with dark words on the orange like a road sign. It's the one loud thing on the screen.
- **Speed:** the limit sign with your speed in a small tile under it. Only the tile turns red
  when you're over, instead of the whole panel.
- **Fewer shadows and glows:** the street name, "also ahead", traffic line, police risk and GPS
  notes are all smaller and see-through, and the glows around the cards are gone.
- **Quieter map at night:** near-black with soft grey roads, so the route and the warnings stand
  out. The route is one plain teal line, with no dark edge and no little arrows on it, and the
  car is just the arrow with no ring round it.
- **Home map:** a slimmer search bar, smaller map buttons, and Map, Saved and Settings as three
  icons in one small pill with a dot under the page you're on.

Speed camera fixes, after Matteo saw cameras that had been taken away:

- **Cameras marked "not working" are no longer warned about.** The free map (OpenStreetMap) keeps
  some switched-off cameras with a note saying so; Kite ignored the note. Five on the M27 near
  Southampton were like this.
- **Kite forgets a camera once the map drops it.** Kite remembers the cameras on roads you've
  driven so they show the moment a drive starts, but it never forgot one. Now a fresh answer for
  a stretch of road clears any remembered camera that is no longer there.

## 0.7.12 (iPhone and Android)

Fixes from Matteo's drive on 0.7.11 (Wide Lane, Southampton), checked on 80 junctions.

- **No "Merge" where nobody merges:** where a slip road just becomes an extra lane (the M5 at
  Almondsbury goes from 3 lanes to 4, and the same on the M25 at junctions 15 and 21 and the M8
  in Glasgow), Kite no longer says "Merge onto…". It checks how many lanes every road at the
  join has, and only says merge when a lane really ends.
- **Steps Google calls merges by mistake:** "Slight right onto the M1 slip road" and "Take the slip
  road to A463" were shown with a merge arrow. They now get the right arrow.
- **Roundabout lanes when the map server is down:** the OpenStreetMap server Kite asks for each
  roundabout's lanes was down on and off for two days, and Kite then guessed 2 lanes everywhere.
  It now gets the number of lanes from the faster server it already uses for speed limits.
- **Police heat map shows danger spots only:** it used to light up nearly every main road, so
  colour stopped meaning much. Now only the places where police are reported most often glow,
  drawn bolder so they stand out. Zoomed out, a city shows its worst roads instead of a web.
- **Calmer traffic alerts:** a traffic jam ahead no longer gets a big red card as loud as a speed
  camera. It's now a small line just above the arrival time ("Standstill traffic in 140 yd"),
  so the top of the screen stays for your next turn and cameras. Tap it to hide it. Police,
  crashes and other reports are unchanged.

Twelve improvements from an owner's review of both apps, all picked by Matteo:

- **Tunnels:** when GPS drops while you're driving on the route, Kite now carries on along it at
  the speed you went in, for up to three minutes, so the arrow, the distance and the voice keep
  going. A small "No GPS · estimated" label shows while it does. It never guesses near the end of
  the trip, and the moment GPS is back the real position takes over.
- **Carry on after the app closes:** if Kite closes in the middle of a drive (or the phone
  restarts), the home map offers "Carry on to …?" with one big button, for two hours.
- **The voice button is remembered:** "Alerts only" used to be forgotten, and every new drive
  started with full voice again. Now a drive starts on whatever you chose last.
- **Android says when it can't speak:** a phone with no text-to-speech voice installed
  (GrapheneOS can come like that) used to mean a silent drive with no explanation. Kite now shows
  "No voice on this phone" with a tap through to the phone's voice settings.
- **Faster routes ask first:** a faster route found on the way used to replace yours by itself.
  Now a card says how much it saves and which road it takes, with "Keep mine" and "Take it".
  Left alone for ten seconds, it's taken, as before.
- **Parking saved by itself:** arriving at the end of a drive saves where the car is, and the
  arrival card says so. It can be turned off in Settings under Map & display.
- **Route choices up front:** when there's more than one way, up to three routes show as big cards
  above Go, each with its road, traffic and time. Share has moved below the steps.
- **Slim banner on long stretches:** with the next turn more than 2 miles away, the big green
  banner shrinks to one line, so the map gets the room. It grows back well before the turn.
- **A clearer home map:** one label at most at the bottom left. "Police risk" shows only when it's
  medium or high, the heat map's key shows for a few seconds after you switch it on, and the
  count of live reports has moved to the Layers screen.
- **Road charges with no barrier:** a route that uses the Dartford Crossing, the Mersey Gateway
  or Silver Jubilee Bridge, the Tyne Tunnels, the Blackwall or Silvertown Tunnel, or goes into
  London's Congestion Charge zone, now says so before you press Go, with when to pay. No prices,
  since they change. Clean air zones (London's ULEZ and others) aren't included: whether you pay
  depends on the car.
- **"Closes before you arrive":** when the place you're heading to shuts before you'd get there,
  or within a quarter of an hour after, a red line above Go says so.
- **Android notification shows the next turn:** the "Driving with Kite" notification now shows the
  next turn, its distance and the arrival time, so they're on the lock screen and over other apps.

## 0.7.11 (iPhone and Android)

Another check of the basics on both phones, with the bugs it found fixed, and turn-by-turn checked
on 40 of Britain's trickiest junctions (Spaghetti Junction, both Magic Roundabouts, Hanger Lane,
Catthorpe, Almondsbury, the M27/M3 and Eastleigh roundabouts and more).

- **No more missing turns:** Kite said nothing where the A38(M) splits at Spaghetti Junction
  ("Keep right to stay on A38(M)"), skipped the second of two roundabouts close together (Six
  Ways, Erdington), and left out some merges ("Merge onto M8"). Turns the map's directions leave
  out are now filled in from Google's.
- **Lanes and signs on more routes:** on about half the test routes, one stretch where the map's
  directions went a slightly different way made Kite drop them for the whole trip, losing the
  painted lanes and road signs. Now only that stretch uses Google's directions.
- **Junction numbers:** motorway exits say the number as well as where they go, like "Take exit 4
  toward The Midlands and London", and a bare "Take the exit" gets the sign's destination
  ("towards Emsworth").
- **Two close turns said together:** when the next turn comes within about 70 m, Kite says both,
  Waze style: "Turn left, then turn right onto King Street".
- **Roundabouts Google knows about:** where the map only says "Turn right" but there's a
  roundabout (Otterbourne Hill), Kite now says "At the roundabout, take the 2nd exit".
- **Cleaner steps:** one turn is no longer told twice ("Turn right", then "Continue straight onto
  Wide Lane" 11 m later is now "Turn right onto Wide Lane"), a turn that keeps you on the same
  road says "to stay on", keep-left and keep-right steps show a keep arrow instead of a full turn,
  and a turn where the road bends away is no longer called "Continue straight".
- **Fewer wrong turns at the start:** setting off near a junction, Kite could say "Make a U-turn,
  then turn sharp right" where you just bear left (Romsey). That false U-turn is gone.
- **The way the road really goes:** where the map said "Keep right at the fork" but the road turns
  left (Castle Lane West, Bournemouth), Kite now says "Turn left".
- **Roundabout pictures match the words:** the picture could draw the 3rd exit while Kite said
  "take the 2nd exit". The picture now always counts the same exit as the voice.
- **Big arrival time:** the bar at the bottom shows three big numbers side by side, like Waze:
  when you'll get there, minutes left and miles left. The arrival time turns orange or red when
  traffic is making you late.
- **One warning at a time:** only the nearest warning gets the big card; any others wait in a small
  "Also ahead" pill under it (tap it for a quick look). A camera you're speeding towards always
  comes first. The camera card no longer shows the same limit as the sign next to it.
- **Voice: On, Alerts only, Off:** the speaker button now has a middle setting that says cameras,
  police and hazards but not the turns, and shows which one you picked for a moment.
- **Tidier map:** zoomed out over a busy town, cameras and minor reports close together join into
  one bubble with a number (tap it to zoom in). Police and crashes always keep their own icon.
- **Long drives load again:** on a long trip like Southampton to Newcastle, when the map's own
  directions server was slow (often at night), Kite could sit on "Finding routes…" for minutes.
  The step that lines its turns up with Google's route now takes a fraction of a second.
- **Roundabouts say the road:** the voice now says "take the 3rd exit onto West End Road", like the
  banner, instead of sometimes leaving the road off.
- **Not "onto M3" when you've just left it:** at motorway roundabouts like M3 junction 6, the road
  into Basingstoke still carries the M3 number on the map, so Kite said "take the 1st exit onto M3".
  It now just says "take the 1st exit".
- **One exit, said once:** leaving a motorway could be announced twice, 150 m apart ("Exit at junction
  10", then "Take the exit"), when Google's directions and the map's both had it. Now it's one line,
  keeping the junction number and any lane advice.
- **Lane advice where the map is silent:** on long motorway stretches where the map just says "stay
  on the M6", Google's "Use the lane 2nd from the left to stay on M6" and the exit after it (near M6
  junction 11) were left out. Now they're said and shown.
- **Everything fits on an iPhone SE:** with lane arrows, a camera warning and the police risk chip all
  up at once, the screen ran out of room and pushed the trip bar off the bottom. On short screens the
  police chip and the "GPS signal lost" / "Rerouting" note wait while a warning card is showing.
- **Camera tiles on the route:** "No photo right now" no longer sits on top of the "In 10 mi" label.
- **Fastest route picked first:** directions now open on the quickest route for every way of
  travelling (cycling could open on one marked "Slower route" with a faster one below it).
- **"Arrived" in the bottom bar:** once you're there it says so, instead of "1 min · 20 yd".
- **Live camera bubbles:** zoomed out over a busy city, the blue live camera dots join into numbered
  bubbles like the speed cameras; tap one to zoom in.
- **Pasted coordinates stay in the box:** searching "50.9097, -1.4044" drops the pin and keeps the
  coordinates in the search box, instead of going back to an empty "Where to?".
- **Road name above the trip bar on small phones:** on short screens (iPhone mini, small Android phones) the road you're on was
  touching or half hidden behind the bar at the bottom.
- **No made-up routes abroad:** directions to somewhere the backup map has no roads to (like
  California) no longer show a 1,280-mile drive that ends in Portugal. Kite says no route was found.
- **New police heat map look ("blue lights"):** roads where police get reported now glow blue,
  turning violet and pink at the worst spots, instead of a muddy yellow-to-red haze that looked
  like traffic jams. Quiet roads stay clear, and closer in it follows the roads sharply instead
  of going blurry.
- **Speed limits on long drives:** if the speed limit service stopped answering partway through
  a long route, the sign could stay blank after the first 25 km for the rest of the drive. Kite
  now fills in the rest from its other map source, like it does when that service is down.
- **After arriving:** a new route or "Found a faster route" that was still loading when you
  arrived no longer starts the trip up again in the car park.
- **Speed limit sign:** a car park or "walking pace" road no longer shows a "0" mph sign (or says
  "limit 0 miles per hour"); it shows 5, the lowest sign there is.

## 0.7.10 (iPhone and Android)

Live cameras, finished off after checking them against the request (GitHub #15).

- **Webcams on your route:** "Cameras on your route" now shows Windy's webcams in the towns you
  drive through, not just UK road cameras, so it works anywhere in the world.
- **Webcams when zoomed out:** the violet webcam dots now show from a whole-region view, like
  Windy. Road cameras still show from a city view, so the map stays clean.
- **Layers button:** turning Live cameras on now brings back both road cameras and webcams, even
  if one of them was switched off in Settings.

## 0.7.9 (iPhone and Android)

A check of the basics on both phones, with the bugs it found fixed. Nothing looks different.

- **Average speed checks:** Kite no longer says "Average speed check ended" and then starts the
  same check again a moment later when the road data updates. After a reroute or a faster route
  in the middle of a check, it carries on with your average so far instead of starting again.
- **"GPS signal lost" (Android):** no longer shows while GPS is working when the phone's clock
  is a few seconds out.
- **Staying on the route (Android):** Kite no longer loses its place on the route for a moment
  once the roundabout pictures have loaded, like the iPhone.
- **After arriving (Android):** the screen can go to sleep straight away, like the iPhone,
  instead of staying on for 3 more minutes.

## 0.7.8 (iPhone and Android)

Everything a full second review of both apps found, fixed and checked,
plus live cameras.

- **Live cameras (GitHub #15):** see the latest photo from traffic cameras and webcams, like the
  weather app Windy. Tap a blue camera dot on the map for a big photo with how old it is,
  refresh it, open it full screen or watch the short video or timelapse. All of the UK's public
  road cameras are there: National Highways (England's motorways and A roads), Transport for
  London, Traffic Scotland, Traffic Wales and TrafficWatch NI, plus Windy's scenic webcams
  worldwide (violet dots).
- **Cameras on your route:** before you press Go, a row of photos from the cameras you'll pass,
  in order, so you can see jams, rain or snow ahead. Tap one to look closer and step through them.
- **Easy to switch off:** Settings › Live cameras turns it all off, or just road cameras,
  webcams or the route row. There's a "Live cameras" button in Layers too. Never shown while
  driving.
- **Broken cameras hidden:** when a road camera is off, Kite says "No photo right now" instead of
  showing the "camera unavailable" picture.
- **Driving:** a trip no longer ends early when the route passes your destination, or before its
  stops are done. Lane advice is only shown for its own junction. The first turn is said with its
  distance ("In 300 yards, turn left"). "GPS signal lost" shows in tunnels instead of a frozen
  screen. Adding a stop that can't be reached is said, not silently ignored.
- **Search and places:** tapping a place no longer swaps it for the business next door. Saved
  places show today's opening times. Searching and routes right by the Greenwich line work again
  (they failed within about 70 m of it). With no location yet, the iPhone starts in London.
- **Road alerts:** a number plate camera no longer silences the speed camera right after it, and
  a crash or police report is no longer hidden by a smaller report next to it. Police aircraft
  stop showing once they're out of date.
- **Privacy:** Kite no longer asks Waze about the areas around your saved Home and Work. "Use Kite
  without Google" also stops Google photos and Waze's hidden page, and no Google traffic loads
  before you've made your choice on the welcome screen.
- **Links:** Google directions links open the destination, Apple Maps links open the right place,
  and "52, -1.5" works as coordinates. Android opens www.google.com/maps links.
- **Android:** fixed a crash when a drive ended straight after it started. Kite says when the
  phone's Location switch is off. GPS turns off when Kite is closed and you're not driving. Shortcuts
  no longer end the drive you're on. Wi-Fi to mobile data no longer looks like "No internet".
  The microphone permission is gone.

## Android 0.7.7

- **Welcome screen fixed on Pixel phones:** the "Get started" button was pushed off the bottom
  of the screen, so you couldn't get into the app. The full-screen pages (trip steps, pickers,
  photos) are fixed the same way.
- **F-Droid repo fixed:** it was stuck on "checking repo" because the repo's index was never
  made. Adding the repo now works, and new versions show up as updates.

## Android 0.7.6

- **Kite for Android, first release:** the iPhone app, screen for screen, written fresh for
  Android: the big driving screen with lanes and real roundabout pictures, speed cameras with
  their direction, your speed and the limit, live Waze police and road reports, the Highway Radar
  police heat map, Street View, transit, saved places and Home, Work and Car shortcuts.
- **No Google Play Services needed:** works on GrapheneOS. Updates come from Kite's own F-Droid
  repo (see the README).

## 0.7.6

- **Quieter about cameras on the other side of the road:** when the map says a speed camera
  checks the other way *and* it stands on the far side of the road, Kite still shows it on screen
  but doesn't chime or speak. It isn't hidden, because the map's direction is wrong for about one
  camera in six. Cameras with no direction on the map warn as before. Number plate cameras are
  unchanged.
- **Police and drivers' reports on the map all the time:** not just along a route while you
  navigate. Open the map at city zoom and Kite asks Waze about the area on screen, at most every
  2 minutes or when you move the map well away (navigating, it still asks along the route).
- **The police heat map works straight away, for the whole UK:** it now comes from Highway
  Radar's own heat map (built from its drivers' reports over time) instead of only the reports
  this phone had seen, which took a week of driving to fill. It's their private server, so it may
  stop one day. Thanks to Ausbloke's fork for finding it.
- **Waze is asked less often while you drive:** the map was asking several times a second; now
  at most every 90 seconds while navigating, and every 5 seconds while browsing.
- **The police heat map is on from the start**, on the map and while you drive (you can still
  turn it off in Settings).
- **The heat map is softer and its key matches:** close in it no longer tints whole streets
  orange in big squares, and fades further as you zoom into a busy city centre, and the little key now shows the same yellow-to-red as the map (it
  showed blue to red).
- **No "Rerouting" just before "You have arrived":** a last-second reroute right by the
  destination stays quiet.
- **Road names read out in full:** "Waterloo Brg" is said "Waterloo Bridge", and "Cowbridge Road E"
  is "Cowbridge Road East", "W Approach Road" is "West Approach Road", "Copperas Hl" is "Copperas Hill".
- **"In 250 yards, your destination is ahead"** instead of "In 250 yards, you have arrived".
- **Search puts the nearby place first:** "Covent Garden Market" came up in Canada before London,
  in the results and in the suggestions while you type.
- **The turn banner writes compass letters out:** "W Approach Rd" reads "West Approach Rd".
- **Search suggestions stay put while you type:** a row no longer moves under your finger as
  more suggestions arrive, so you open the one you tapped.
- **Places off the road end the trip properly:** a pin in a park, on a pier or under a motorway
  counts as reached when you get near it or park within 150 m, instead of sending you round the
  block again and again.
- **Quieter on phone calls:** drivers' reports, police hotspots and police aircraft show on
  screen but aren't spoken over your call. Speed cameras are still said.
- **No old turns while a new route loads:** after a wrong turn, Kite could still read out a turn
  from the route you'd just left.
- **One police warning, not two:** the same police car listed twice by Waze was said twice.
- **The drive time on a place card matches the route:** it said "23 min drive" for a 29 min
  drive, as it came from the open router without traffic. It now asks the same way the
  directions do, with traffic and your avoid settings.
- **The route line's teal-to-cyan fade works again on the newest iOS**, which refused the old way
  of writing it.
- **Sending a place to Apple Maps keeps its whole name:** "M&S" went over as "M".
- **Rerouting knows which way you're going even when the phone doesn't say:** with no compass
  course from the GPS, Kite works it out from the last few seconds of driving, so a new route
  doesn't start back the way you came.
- **Arrived card:** "You've arrived", the place name and Done are never cut short or wrapped
  ("Don / e"); on a narrow screen the buttons move under the words.
- **Cameras on the map load even when the map server is busy:** Kite tries again after 30 seconds
  instead of waiting for you to move the map.
- **A place's distance is from where you are now,** not from where you searched (it still said
  "11 mi" after arriving).
- **Surveillance cameras layer (off by default):** CCTV cameras from OpenStreetMap, switched on
  in Layers or Settings. Tap one to see who runs it. Map only, no warnings.
- **Saved places stay saved:** tapping a place on the map you'd already saved from search now shows
  it as saved, and the pin stays where you tapped instead of jumping to a nearby result.
- **Saved-place names are easier to read** on the dark map.
- **GPS warnings:** a card tells you when Precise Location is off for Kite, or when GPS is poor
  (worse than 200 m). The "police risk here" card waits for a good fix and is now called "Local
  report activity".
- **Share diagnostics** (Settings, About): a small file with your Kite version, iPhone model,
  settings and whether Waze and OpenStreetMap answer, to send with a bug report.
- Thanks to Ausbloke's fork (github.com/NotDiscordOfficial/kite-maps) for these five.

## 0.7.5

- **Slip roads show a slip road arrow, not a merge:** Google names some slip roads without saying
  which side they leave on ("Take the M3 slip road" on Leigh Road, "Exit at junction 10"), and
  Kite showed those as a merge. They now get the slip road arrow, on the side the road really
  goes (8 of 40 slip roads were wrong on 14 drives; none wrong after the fix, in two rounds of
  24 drives across England, Wales and Scotland).
- **More than one good lane at big roundabouts:** going right on a road with three lanes or more,
  the middle lane is lit as well as the right one (M27 junction 3 from the M271). Where the map
  has the painted lane arrows, or Google says which lanes to use, Kite follows those instead.

## 0.7.4

- **Police, crashes and hazards from Waze drivers, free, with no key:** while you navigate, Kite
  asks Waze's own app servers for drivers' reports along the next 25 miles every 90 seconds, the
  way the Waze app does, with an anonymous account (no name or email). They pop up, show on the
  map and fill the police heat map. Settings › Road alerts shows whether it's working. The way of
  asking comes from SABRE Plus for Highway Radar (MIT licence).
- **No more OpenWeb Ninja key:** the key box and checks counter are gone, and the saved key is wiped
  from the phone.
- **Gentler when Waze is down:** Kite waits longer after each failed ask (up to 10 minutes), and
  drops drivers' reports after 5 minutes without an answer, so it never warns about old ones.
- **Road alerts says plainly where reports come from**, with separate lines for closures and
  drivers' reports.
- **Tidy-up:** a few bits of unused code removed.
- **Roundabout picture points the right way:** a "1st exit" that goes straight on was drawn
  turning left (Chestnut Avenue, Eastleigh). The arrow now follows the way the route really
  leaves every roundabout, big ones included (checked on 64 roundabouts in Hampshire, Wales,
  London and Milton Keynes).
- **Big motorway roundabouts point the right way too:** at M27 J3 (Rownhams) and J5 (Stoneham)
  the picture pointed along the roundabout itself, not the road you leave on. It now looks at
  where the route actually leaves the circle, so the arrow matches the exit (also Bury Road).
- **Lanes match the road:** at roundabouts the lane boxes now show as many lanes as the road in
  really has (3 at J3), using the Highway Code rule for which lane to be in. On a one-lane road
  in (Bury Road) there's no lane advice, since there's nothing to choose.
- **Mini-roundabouts in the banner:** the small painted ones (Normandy Way, Marchwood) were
  skipped because neither Google nor the open map router mentions them. Kite now finds them on
  the map itself and shows which exit to take, with a picture, like the big ones.
- **Speed limit on more roads:** where the map has a limit at the start of a road but not further
  along (Normandy Way), Kite keeps showing it until you turn onto a different road, the way the
  last sign you passed still applies.
- **Fewer road numbers while driving:** M27, M3 and A27 signs are spaced much further apart, so a
  motorway junction isn't covered in them, and none sit under your arrow.
- **No more "19" speed signs:** some British roads are mapped as "30" with no unit, which the map
  treats as km/h (19 mph). In Britain Kite now reads those as the 30 mph on the sign.
- **iPhone Duo support:** Kite now fills both of the foldable's screens instead of running small
  with black bars (it's built with the newest Xcode). Opened up sideways, the search, place and
  trip cards move into a panel on the left with a big map beside it, clear of the fold, and the
  car drives in the middle of the map. Ordinary iPhones look the same, apart from pop-up sheets
  like Layers taking the newer iOS rounded style.

## 0.7.3

- **Police and crash alerts are back (with your own free key):** Settings › Road alerts › Police
  and crashes. Paste a free OpenWeb Ninja key and Kite warns you about police, mobile speed
  cameras and crashes reported by Waze drivers, shows them on the map and fills the police heat
  map. The free plan has 50 checks a month, so Kite only checks while you navigate, once every 10
  minutes, and shows how many you've used.
- **"Waze integration" is now "Road alerts":** it only shows what really works. Without a key
  that's road closures and police aircraft, since Waze's live map no longer shares anything else.
- **New map look, Waze-style in Kite's teal:** a thicker teal route with chevrons, a chunky white
  turn arrow, your arrow on a disc (white by day, navy at night), and the road you've driven
  fades out. Your location dot and buttons are teal too.
- **Arrow lower on screen:** your arrow sits about three quarters of the way down, so you see more
  road ahead. The zoom is the same as before. Sideways, it no longer sits on the trip bar.
- **Traffic lights on the map** along your route while you drive, like Waze.
- **Clearer roundabouts:** the map arrow goes all the way round to your exit, the exit number is
  in the middle of the roundabout picture, the "Then" chip shows the next roundabout's exit, and
  exit numbers now match the signs (Millbrook is the 2nd exit).
- **Bigger road names in the turn banner:** "At the end of the road, turn left" small, and
  "Burgess Road" big underneath.
- **Speed limits show much sooner,** usually within a second or two, even on roads you've never
  driven, and roads you've driven before are remembered.
- **Calmer camera warnings:** one warning per camera, no warnings for cameras on the other side
  of a dual carriageway, and a row of motorway cameras is said once.
- **Live traffic on the way:** every few minutes Kite checks the traffic again, so your arrival
  time stays right, and if a much faster way turns up it takes it and tells you.
- **Better voice:** road names said in full ("Road", not "Rd"), "a quarter of a
  mile", "Continue on M27 for 7 miles" on long stretches, motorways by their number, which side
  your destination is on, and quieter while you're on a phone call.
- **Trips end on their own:** parking a little short of the pin counts as arriving, and the trip
  closes a few minutes later so your battery isn't drained.
- **No more "Rerouting" in a car park** before you've reached the road, and asking for directions
  while driving gives routes that go the way you're facing.
- **British words:** "slip road", "car park", and search puts the place you typed first (no more
  The Body Shop above Whiteley Shopping Centre).
- **Trip list while driving** starts at your next turn, and route time bubbles are a little bigger.
- **Tidier Settings, like Waze:** a short menu of big rows (Voice & driving, Cameras & speed, Road
  alerts, Map & display, My places, Privacy, About), each opening its own page. Every setting is
  still there and works the same.

## 0.7.2

- **One speed sign:** your speed and the speed limit are now one sign in the bottom left, like
  Waze: the limit on top, your speed under it, and the whole sign turns red when you're over.
- **Right lane at roundabouts:** coming off the M271 into Redbridge roundabout for the A33, Kite
  said "Middle lanes". It was reading the lanes for a slip road just before the roundabout. Now
  it only uses lanes that really lead into the roundabout, and otherwise follows the Highway Code
  (1st exit: left lane).
- **Faster rerouting after a wrong turn:** Kite now notices within a few seconds when you've left
  the route, or when you're driving back along it the wrong way. The new route sets off the way
  you're facing, instead of telling you to turn round on the road you're on.
- **Directions that match the blue line:** Kite takes its route from Google and its turn-by-turn
  from the open map. Before, the open map's directions were used even where it drove a slightly
  different way, so Kite could call out a turn the blue line never makes (like "Make a U-turn" leaving
  Park Gate, where the line goes round the roundabout). Now they're only used when both run on the
  very same roads, checked every 50 m both ways.
- **No more "Continue on…" chatter:** when only the road's name changes, Kite stays quiet, like Waze.
- **Google's lane advice:** where the open map has no lanes, Kite shows and says Google's own
  ("Use the right lane").
- **No pointless "Merge onto…":** when a slip road joins a road and its lane carries straight on
  to your next exit (like the A33 into Redbridge Road and off again), Kite no longer tells you to
  merge, and says which lane to stay in for the exit instead.
- **Clearer lane words:** two good lanes out of three on the left now say "Left 2 lanes" instead
  of "Middle lanes" (and the same on the right).
- **Fixes from a last check of the basics:**
  - Kite no longer says "You have arrived" twice at the end of a trip.
  - The step list shows the full length of each step, now that quiet name changes are hidden.
  - The wrong-way check looks at the road over about 30 m, so a tiny kink in the line can't make
    it think you're going backwards.
- **Smaller camera warning:** the speed camera card is about half the size, Waze-style, so it no
  longer hides the road. It's still bright orange (red when you're too fast) and pulses when it appears.
- **See more road ahead:** while driving, your arrow sits lower on the screen, so most of the map
  shows what's coming instead of what you've already passed.
- **Police heat map fixes:** its key ("Police ... often") is back above the risk chip, the glow
  now sits under your route, cameras and road names instead of covering them, and reports found
  in the background show on it straight away.
- **Waze is barely working, and Kite says so:** Waze's live map has stopped sharing drivers'
  reports (police, crashes, hazards); only road closures still come through. Settings › Waze
  integration now says this, greys out the switches that can't work, and the police heat map and
  risk score stay off until Waze shares reports again.
- **See what Waze sends:** Settings › Waze integration now has a "Last answer" line, like
  "3 police · 5 hazards · 140 road closures", so it's easy to tell if Waze stops sending a kind.
- **Google's route on motorway drives:** Google folds the long motorway part of a trip ("Merge
  onto M27", 12 km) into a step with no words, and Kite missed it. Its turns then looked out of
  place, so Kite dropped Google's traffic-aware route for the open map's. Now it reads that step,
  so drives like Park Gate to Southampton on the M27 follow Google's route.
- **"Open in Google Maps" for any place:** a dropped pin, a postcode or a shared spot opened
  OpenStreetMap's website instead. It now opens Google Maps at that spot, and Share sends a Google
  Maps link too.
- **Tidier step words:** "So'ton" instead of "So&#39;ton".
- **Search results in Google's order:** results now come in the same order as Google Maps, best
  match first, instead of nearest first (which could put a fuel company's office above real petrol
  stations). Sort › Distance still lists them nearest first.

## 0.7.1

- **Waze-style driving map:** while you navigate, the map drops shop and bin icons, footpaths,
  buildings and one-way arrows, so only roads, water, parks and big road names remain.
- **Calmer night map:** slate land, soft blue-grey roads, green parks and blue water, closer to
  Waze. Marshes no longer show a bright grass pattern at night.
- **New car arrow:** a chunky 3D-style teal chevron replaces the old blue dot arrow.
- **Road name under the arrow:** the road you're on is shown just under the car.
- **Bolder route line** while driving.
- **Less on the driving screen:** the police risk chip only shows when risk is medium or high.
- **Arriving only counts on the route:** driving past close by on a parallel street no longer ends the trip.
- **Kite-style "End this trip?":** two big buttons in place of the grey iPhone pop-up.
- **Cleaner map screen:** the two big tiles under "Where to?" are gone. Home, Work and recent
  places are one tap away in "Where to?", and everything else is in Saved.
- **Releases show what's new:** each GitHub release lists its changes from this file.
- **Fixes:**
  - Ending a trip while Kite was finding a new route could make it talk again afterwards.
  - Adding a stop while rerouting could lose the stop.
  - Picking a suggestion while a search was still loading could swap the place for the results.
  - The "End this trip?" card steps aside when you arrive.
  - The road name no longer hides under the police helicopter or police risk chip.
  - The trip sheet pulled up to full height no longer slides under the from/to box.
  - Search filters that hide every result say so, instead of showing an empty list.
  - Other routes that take the same time say "Same time", not "+1 min".
  - UK postcodes typed in "Where to?" show up as you type, even without Google.
  - Opening Kite with no signal no longer leaves Google search half set up once signal is back.

## 0.7.0

The driving-first redesign: a new navy and teal look, a bottom dock with Map, Saved and
Settings, a big turn banner with real roundabout drawings and lanes, a calmer nav screen,
smooth arrow and camera movement, clearer motorway wording, and easier home and work setup.

## 0.6.1

Waze reports work again after Waze added a reCAPTCHA check.

## 0.6.0

Live Waze reports (police, crashes, hazards), a police heat map and risk score, and police
aircraft alerts.

## 0.5.3

The results list scrolls instead of pulling the sheet down on newer iOS.

## 0.5.2

The results list scrolls at full height.

## 0.5.1

The place sheet no longer shakes while dragged.

## 0.5.0

Renamed to Kite Maps, with a new kite logo, a new README and an AltStore / SideStore source.

## 0.4.1

Dropped pins stay open, bookmarks can be renamed, and pasted Google, Waze and Apple map links
open in Kite.

## Earlier

Before 0.4.1, Kite (then "Vela for iPhone") grew in a few big steps without numbered releases:
the map, search and place details came first. Then came directions, turn-by-turn and speed
cameras like Vela, then Waze-style camera and lane alerts, UK tuning and transit, and then press
and hold to copy and Street View.
