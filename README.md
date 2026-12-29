<h1 align="center">ESMER-TRAFFIC2</h1>
<h3 align="center">Speed camera, school zone and police alerts for NSW drivers, on Android</h3>

<p align="center">
  A driving-focused fork of <a href="https://github.com/CIS-C0/RFSentinel">RF Sentinel</a>: a full-screen map that warns
  you about speed and red-light cameras, school zones, Waze police reports and going over the speed limit,
  with the NSW data built in so it works offline from the first launch.
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-7.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 7.0+" />
  <img src="https://img.shields.io/badge/Kotlin-100%25-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/region-NSW%2C%20Australia-00843D" alt="NSW, Australia" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-blue" alt="License: GPL-3.0" /></a>
</p>

---

## Contents

- [What it does](#what-it-does)
- [Alerts](#alerts)
  - [Speed and red-light cameras](#speed-and-red-light-cameras)
  - [Cameras and police off your road stay quiet](#cameras-and-police-off-your-road-stay-quiet)
  - [Over the speed limit](#over-the-speed-limit)
  - [The loud "Slow down!" warning](#the-loud-slow-down-warning)
  - [School zones](#school-zones)
  - [Centre alert box](#centre-alert-box)
- [Settings](#settings)
- [What was removed or hidden](#what-was-removed-or-hidden)
- [Built-in data](#built-in-data)
- [Building from source](#building-from-source)
- [Differences from RF Sentinel](#differences-from-rf-sentinel)
- [License and credits](#license-and-credits)

## What it does

ESMER-TRAFFIC2 is a map you keep on screen while you drive. It:

- shows **speed and red-light cameras across Australia**, built in: every fixed, red-light and tunnel camera in NSW
  (Transport for NSW), the ACT's fixed, red-light and point-to-point cameras (ACT Government), and OpenStreetMap's
  cameras for the other states, all updated monthly
- knows the **posted speed limit on every NSW road** and warns when you're over it
- knows **NSW school zones** with their hours and the school term dates, so there are no warnings in the holidays
- shows **Waze police reports** and other Waze hazards
- speaks only about what is **on the road you are driving on**, so cameras on a cross street don't interrupt you
- flashes a big **centre alert box** that you can read at a glance, with the distance counting down live

The cameras, NSW speed limits and school zones are built into the app, so they work with no signal from the first
launch; nothing is downloaded at setup. Waze reports need a data connection.

## Alerts

Each alert can come in several forms at once:

- **voice:** calm sounds and a spoken warning, for example "Speed camera ahead, limit 60"
- **map:** the camera or report on the map, with **yellow rings rippling out from it** until you pass it
- **banner:** the warning across the top of the map
- **centre box:** see [Centre alert box](#centre-alert-box)

### Speed and red-light cameras

You're warned about a camera ahead of you, on your road, within the camera alert distance. A camera that has a known
direction only counts when it faces your direction of travel.

### Cameras and police off your road stay quiet

On a straight road, a camera or police report that sits on a cross street 100 to 200 m away isn't on your way.
ESMER-TRAFFIC2 follows the road you are on, using OpenFreeMap road data, and checks whether the camera or report
lies on it:

- **On your road:** you get the full alert, with voice.
- **Off your road:** the yellow rings, the map marker and a silent banner still show, with *"Not on your road"* in the
  centre box. Nothing is said aloud.
- **Moving onto it:** if a quiet camera or report later turns out to be on your road (you turned towards it), it is
  spoken then, and the close warning watches it too.
- **Red-light cameras:** a red-light camera with no known direction, at an intersection on your own road, is still
  spoken.
- **School zones:** these are not affected.

Two settings control this. *Voice only for alerts on my road* switches it on or off; it's on by default.
*Counts as on my road within* sets how far beside your road, from 20 to 150 m, still counts as on it. The default
is 40 m.

### Over the speed limit

The over-speed warning works like this:

- The limit comes from Transport for NSW's speed zones, built into the app. A school zone's lower limit applies
  during its hours.
- You're warned when you stay more than a set margin over the limit for a moment, so a brief spike doesn't count.
- It then repeats only after a cool-down while you stay over, and warns again at once if the limit drops.
- You can set a speed below which there is no warning at all.

### The loud "Slow down!" warning

If you are still over the limit about 5 seconds before a camera or police report that has already warned, a louder
second warning sounds, and the centre box flashes red with a red edge around the whole screen.
*Settings → Test loud warning* plays it.

*Settings → Slow down siren for* chooses which spots sound it: speed cameras, red-light cameras and Waze police are on by
default, school zones are off. A spot that is turned off still gets its normal alert, just not the siren.

### School zones

You're warned when you drive into, or are about to drive into, a NSW school zone that is running now. That means
inside its morning or afternoon window, on a school day: not in the school holidays, on a weekend or on a public
holiday. Staff development days count as school days, as school zones run on them. The term dates are the NSW Department
of Education's, built in to the end of 2030; after that a zone counts as running every weekday. The zones are refreshed
from Transport for NSW once a month when online.

### Centre alert box

A big, rounded box appears in the middle of the screen for every alert, on top of the voice, banner and notification.
It shows:

- **a title**, for example *Speed camera ahead*
- **the distance**, counting down live as you get closer. For over-speed it shows your speed against the limit,
  such as *72 km/h · limit 60*.
- **a detail line**, for example *Limit 60 km/h* or *Not on your road*

It has its own colour for each kind of alert:

| Alert | Default colour |
|---|---|
| Speed & red-light cameras | Red |
| Waze police & mobile cameras | Blue |
| Other Waze reports | Purple |
| Over the speed limit | Orange |
| School zones | Yellow |
| Loud "Slow down!" warning | Red, flashing, with a red screen edge |

Other behaviour:

- It shows only while ESMER-TRAFFIC2 is on screen.
- It needs no "display over other apps" permission.
- Tap it to close it. Taps anywhere else go through to the map.

## Settings

The alert settings are in **Settings**, next to *Test loud warning*. Search Settings for "box" or "road" to find them.

| Setting | Range | Default |
|---|---|---|
| Voice only for alerts on my road | on / off | on |
| Counts as on my road within | 20–150 m | 40 m |
| Centre alert box | on / off | on |
| Box shows for | 2–15 s | 5 s |
| Box width | 40–100% of the screen | 86% |
| Box height | fit the text, or 15–90% of the screen | fit |
| Box text size | 60–300% | 100% |
| Box colour | one per alert kind: red, orange, yellow, green, blue, purple, black | see above |
| Test centre box | shows a sample box | |

Letting go of a size slider shows a sample box straight away.

A fresh install starts with ESMER-TRAFFIC2's own set-up already applied (`util/DefaultSettings.kt`). It has a dark theme,
camera alerts within 200 km, Waze police reports and navigation-volume alerts.
An existing install keeps whatever was already chosen.

## What was removed or hidden

ESMER-TRAFFIC2 is about driving, so RF Sentinel's nearby-radio scanning is removed, and its cell tower, SDR/hardware
and aircraft screens are hidden and switched off by default. The result:

- The app opens straight to the **map**.
- **Stop** is in the title bar.
- Nothing scans for radios in the background, which saves battery and CPU on a long drive.
- There are **no GPS traces**: nothing records your route, and the Recorded traces screen and the map's Record and
  Traces buttons are gone. *Settings → Location & traces* and *Auto-start → Record a trace in the car* are gone too.
- **Matches and alerts are saved without a position**, and the map doesn't remember where it last looked. Matches
  saved by older versions keep theirs.
- There is **no intro sound** when a scan starts. The radar-detector start beep (*Settings → Start beep when a scan
  starts*) is still there.
- There is **no battery optimisation button** (*Settings → Scanning → Allow background scanning*), and the app never
  asks about it.

The cell tower, SDR and aircraft code is still there, so it can be brought back.

## Built-in data

| File | What | Source |
|---|---|---|
| `app/src/main/assets/tfnsw/speed_cameras_data.csv`, `speed_camera_tunnels.txt` | NSW fixed, red-light and tunnel cameras | Transport for NSW (CC BY 4.0) |
| `app/src/main/assets/cameras/act_cameras.json` | ACT fixed, red-light-and-speed and point-to-point cameras (mobile sites and decommissioned cameras left out) | ACT Government, data.act.gov.au (CC BY 4.0) |
| `app/src/main/assets/cameras/osm_australia.json` | Fixed, red-light and average-speed cameras across Australia | © OpenStreetMap contributors (ODbL) |
| `app/src/main/assets/speed_limits_nsw.bin` | Every posted speed limit in NSW, in 0.05° tiles, mapped straight from the APK | Transport for NSW speed zones, via ESMERTRAFFIC |
| `app/src/main/assets/school_zones_nsw.csv` | NSW school zones, hours and term dates | Transport for NSW, via ESMERTRAFFIC |

The other states publish their cameras only as street addresses, or not as data at all, so OpenStreetMap covers them.
Where an official list and OpenStreetMap have the same camera (within 150 m), the official position and type are
kept and OpenStreetMap lends the speed limit and facing when the official list has none. The same goes for cameras
downloaded with *Download cameras around me*: an official camera wins and takes their limit and facing.

**Monthly update:** once a month, when online, the app fetches the three camera lists again
(`alpr/CameraUpdate.kt`) and uses the new copy. A list that fails, or comes back with far fewer cameras, keeps the
previous copy. Settings shows how many built-in cameras there are and when they were last updated. The 200 km
download radius, *Download cameras around me* and the automatic download for the area the map shows are unchanged.

Road shapes for following the road come from OpenFreeMap, and police reports from Waze. Both are fetched while you drive.

## Building from source

You need Android Studio, or JDK 17+ with the Android SDK.

```bash
./gradlew assembleFullDebug          # with the optional Mapbox map
./gradlew assembleFossDebug          # free software only, OpenFreeMap map
./gradlew testFullDebugUnitTest      # unit tests
```

For the Mapbox map in the **full** flavor, put your own public token in `local.properties` (git-ignored, never
commit it):

```properties
MAPBOX_ACCESS_TOKEN=pk...
```

Without a token the app builds and runs on OpenFreeMap only. Debug APKs are written to
`app/build/outputs/apk/<flavor>/debug/`.

The app ID is still `com.rfsentinel.app`, so ESMER-TRAFFIC2 replaces an installed RF Sentinel. The app is
labelled ESMER-TRAFFIC2 on the phone.

## Differences from RF Sentinel

| Area | Code |
|---|---|
| Built-in Australian cameras and their monthly update | `alpr/BundledCameras.kt`, `alpr/AustraliaCameras.kt`, `alpr/CameraUpdate.kt` |
| Upcoming alerts and yellow rings | `alpr/UpcomingAlerts.kt`, `ui/Ripple.kt`, `car/RippleOverlay.kt` |
| NSW speed limits, over-speed, close warning | `limits/NswSpeedLimits.kt`, `limits/RoadLimits.kt`, `limits/OverSpeed.kt`, `limits/CloseWarning.kt` |
| NSW school zones | `limits/SchoolZones.kt`, `limits/SchoolZoneWatch.kt` |
| On-road check for cameras and police | `online/RoadMatch.kt`, `online/AheadOnRoad.kt`, `online/WazePolice.kt`, `online/WazeWatch.kt`, `service/ScanForegroundService.kt` |
| Centre alert box | `ui/CenterAlert.kt` |
| Calm sounds | `util/Beeper.kt`, `util/AlertPlayer.kt` |
| Default settings | `util/DefaultSettings.kt` |
| Map-only interface | `MainActivity.kt`, `ui/MapFragment.kt`, `ui/RfMap.kt` |

RF Sentinel's original README, which covers the scanner features, Android Auto, external hardware and more, is kept in
[UPSTREAM-README.md](UPSTREAM-README.md).

## License and credits

ESMER-TRAFFIC2 is a modified version of **RF Sentinel**, © 2026 CIS-C0, and like it is free software under the
**GNU General Public License v3.0** ([LICENSE](LICENSE)), without any warranty. The source of every build that is
shared must stay public under GPL-3.0. This is not the official RF Sentinel app and isn't endorsed by its author. The
official builds are on [RF Sentinel's releases page](https://github.com/CIS-C0/RFSentinel/releases).

The NSW cameras, speed limits, school zones and the over-speed rule come from the ESMERTRAFFIC project.
Data: Transport for NSW (CC BY 4.0), ACT Government (CC BY 4.0), © OpenStreetMap contributors (ODbL), OpenFreeMap, Waze.

**Disclaimer:** ESMER-TRAFFIC2 is a driving aid, not a guarantee. Camera, limit and school-zone data can be out of
date or wrong, and a missed warning is no defence. Watch the road and the signs, and keep to the posted limit.
