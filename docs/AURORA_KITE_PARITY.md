# Aurora Kite iOS — 80-screen parity catalogue

Status in this fork after the navigation work. **Nova** is the original catalogue status (I = implemented, Č = partial, N = missing, B = blocked). **Fork** uses:

- **F** = the Kite code path exists and is reachable in this build; not re-verified on a physical iPhone in this round.
- **I** = implemented or materially fixed by this work.
- **O** = automatically verified locally/CI (compile or unit test), not a device test.
- **Č** = present but incomplete or dependent on an authorized source/device check.
- **N** = not present in this build.
- **B** = blocked by a concrete platform/data/access dependency.

| ID | Item | Nova | Fork | Note |
|---|---|---|---|---|
| 01 | Active driving navigation | I | F | Aurora HUD, NavGlide, route/TTS/progress; camera ownership and Apple line fixed. Apple zoom now uses the real 30° MapKit aperture; follow anchor is pitch-exact. |
| 02 | Roundabout guidance | I | F | Roundabout diagram/exit; Valhalla `roundabout_exit_count` decoded. |
| 03 | Motorway & signboards | Č | Č | Road shields from instructions; Valhalla `sign`/exit numbers not fully mapped to structured shields. |
| 04 | Lane guidance incl. straight | Č | I | Valhalla lanes with active/valid separated; OSRM valid-only fallback. |
| 05 | Radar, signals & rail crossing | Č | I | Apple camera pins reuse the OSM/Waze store; live Overpass sample confirmed outside the app. Apple traffic lights now reuse `Navigator.routeSignals` with stable ids and a three-lamp symbol; MapLibre keys on the full set revision. |
| 06 | Congestion & faster route | Č | Č | Google traffic/faster offer kept; comparable remaining-ETA alternatives with a 15 s band are offered for all modes; Valhalla has no live traffic spans. |
| 07 | Active waypoints / stops | I | F | Add/remove stops and reroute. |
| 08 | Free Drive | I | F | Kite `Cruise` mode. |
| 09 | Arrival & parking | Č | F | Arrived card and save-parking action. |
| 10 | Maneuver preview | I | I | Swipe preview with measured header/sheet camera fit, roundabout entry–exit and stale-fit generation. Local `Geo.projectNear` prevents parallel/self-crossing branch theft; Apple applies the rect natively with insets once. |
| 11 | Transit search & alternatives | I | F | Transitous v1 trips; provider trip/route/direction ids retained. |
| 12 | Full transit journey timeline | I | F | Trip sheet/legs with scheduled vs live times, ordered stops and full-line detail. |
| 13 | Walk to transit stop | I | F | Transit trip legs and walking route. |
| 14 | Stop board & departures | I | F | Stop board in Place details; each departure keeps trip/route/direction/stop id and opens the whole service. |
| 15 | Live vehicle positions | B | B | No authorized live-vehicle feed. |
| 16 | Vehicle & trip detail | Č | Č | Kite trip/leg details only where the source supplies them. |
| 17 | Active transit ride | Č | Č | Transit guidance exists; live ride state is source-limited. |
| 18 | Transfers, disruptions & alternatives | Č | Č | Source-dependent. |
| 19 | Metro, platforms & exits | Č | Č | Source-dependent; no fabricated platform data. |
| 20 | Alighting & completion | Č | Č | Basic arrival/completion; full transit alighting not separately modelled. |
| 21 | Walking route preview | I | F | Kite walk route preview. |
| 22 | Active walking navigation | I | F | Solid walk line and neutral/walking arrow. |
| 23 | Compass & heading cone | I | F | Map heading/compass button; cone visual not re-checked. |
| 24 | Pedestrian zones & parks | Č | Č | Comes from map data, no dedicated routing layer. |
| 25 | Step-free / stairs alternatives | N | N | No step-free routing data contract in Kite. |
| 26 | Specific building entrance | N | N | No entrance dataset. |
| 27 | Cycling route preview | I | F | OSRM bicycle profile. |
| 28 | Active cycling navigation | I | F | Solid line, no car-only lane/limit HUD. |
| 29 | Elevation profile & surface | N | N | No elevation/surface provider in the route model. |
| 30 | Pedestrian/cycling arrival | Č | Č | Arrived card; mode-specific summary limited. |
| 31 | Default search (R10/R05) | I | F | Aurora search. |
| 32 | Address & place autocomplete | I | F | Google/Photon fallback. |
| 33 | Results list & map batch | I | F | Results and map pins. |
| 34 | POI categories (single commit) | I | F | Category sheet commits one query. |
| 35 | Restaurant / business detail | I | F | Place detail. |
| 36 | Address / landmark detail | I | F | Place detail. |
| 37 | Photos, reviews & hours | Č | Č | Authorized Google data only; open-data fallback has less. |
| 38 | Search along route | I | F | Along-route search. |
| 39 | Search in area & filters | I | F | Visible-area search and filters. |
| 40 | Apple Look Around | I | Č | Kite has a panorama/Street View surface; Apple Look Around coverage not re-verified. |
| 41 | Main Settings (R07) | I | F | Aurora settings. |
| 42 | Theme & appearance | I | F | System/light/dark. |
| 43 | Map style & layers | I | F | Layers sheet; Waze no longer hidden by open-data; Apple Places/Google Places passive-place preference with an explicit Google-layer block. |
| 44 | Data providers | I | I | Route provider Automatic/Valhalla/OSRM with visible source. |
| 45 | Driving preferences | I | F | Avoid tolls/highways, clean air, zoom. |
| 46 | Walking & cycling settings | Č | Č | Mode defaults; no new walking/cycling-specific dataset. |
| 47 | Transit preferences | Č | Č | Basic leave-now/at/arrive-by. |
| 48 | Voice guidance & audio | I | F | Voice/mute/alerts only. |
| 49 | Radars, limits & alerts | I | I | Apple camera pins, zoom state, layer switches and detail. |
| 50 | Privacy, permissions, backup & info | I | F | Kite privacy/backup pages. |
| 51 | Main Library / Saved Places | I | F | Saved places. |
| 52 | Home & Work shortcuts | I | F | Settings and shortcuts. |
| 53 | Favorites | I | F | Saved places. |
| 54 | Custom place collections | I | F | Collections. |
| 55 | Collection map view | I | F | Collection view on map. |
| 56 | Add / edit place | I | F | Saved place editor. |
| 57 | Search & visited place history | I | F | Recents/history. |
| 58 | Saved & recent routes | I | Č | Last trip resume; a general saved-route library is not present. |
| 59 | Import & export | I | F | Place codec import/export. |
| 60 | Backup & restore | I | F | Kite backup paths. |
| 61 | Live Activity driving | B | F | `LiveTurn` + `NavLiveActivity`; signing/entitlement is real in the candidate. |
| 62 | Live Activity walking | B | Č | Same Live Activity surface; walking-specific content not separately designed. |
| 63 | Live Activity transit | B | N | No transit Live Activity. |
| 64 | Dynamic Island compact | B | F | Implemented in `NavWidget.swift`. |
| 65 | Dynamic Island expanded | B | F | Implemented. |
| 66 | Lock screen navigation | Č | F | Lock-screen turn view. |
| 67 | Quick destinations widget | B | N | Not implemented. |
| 68 | Transit departures widget | B | N | Not implemented. |
| 69 | CarPlay navigation | B | B | No CarPlay entitlement/approval. |
| 70 | CarPlay dashboard | B | B | Same entitlement block. |
| 71 | Splash / launch screen | I | F | Launch screen configuration. |
| 72 | First launch (map immediate) | I | F | Welcome then map. |
| 73 | Optional quick guide / onboarding | I | F | Welcome/Waze intro. |
| 74 | Location permission flow | I | I | Denied/reduced/system-off/waiting/hardware failure; one-shot pending plan. Cached fix is published once; recenter waits for a <=30 s fix and a real laid-out map. |
| 75 | Map & search loading skeletons | I | F | Existing loading states. |
| 76 | Offline mode | I | F | Cached style and offline messages; map tiles still require download. |
| 77 | Lost / inaccurate GPS | I | F | `gpsLost`, estimating, hardware error and rejected route fixes; impossible jumps and one-off degraded drifts are filtered without rejecting the opposite pavement. Stale samples no longer drag the displayed puck. |
| 78 | Route recalculation | I | F | Navigator reroute, transactional route adoption. |
| 79 | Provider / route failure | I | I | Valhalla explicit failure + Automatic fallback source visible. |
| 80 | Trip completion & summary | I | F | Arrived card and end-trip summary. |

## Summary

- **Automatically verified in this round:** IDs 04, 10, 44, 49, 74, 79 (unit/compile evidence); the rest are code-path inspections, not device tests.
- **Concrete blocks:** 15 (authorized live vehicle feed), 25/26/29 (missing datasets), 63/67/68 (out of scope), 69/70 (CarPlay entitlement).
- **Not claimed as finished:** 03, 06, 37, 40, 46, 47, 58, 62, 76 — they depend on a source, entitlement or a physical iPhone check.
