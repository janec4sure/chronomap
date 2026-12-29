# ChronoMap

ChronoMap is a Kotlin Multiplatform / Compose Multiplatform starter for exploring European public-transport reachability. Android and iOS share the same UI and offline route engine. Search and route calculations do not need a network connection.

## Run

- Install Gradle 8.14 and JDK 17 or newer. Run `gradle :composeApp:assembleDebug` for Android, or open `iosApp/iosApp.xcodeproj` on macOS with Xcode to build the iOS app. The iOS target embeds the `ComposeApp` framework from Gradle.

This checkout environment did not include a Java runtime or full Xcode, so the native targets could not be compiled here.

## Bundled graph

`composeApp/src/commonMain/composeResources/files/` contains the graph shipped in the app:

- `stations.csv`: station id, display name, country, longitude, latitude
- `rail_edges.csv`: from/to ids, estimated minutes, night-service flag, transit mode, and whether a curated edge is bidirectional

The bundled snapshot is compiled from twenty-nine public GTFS sources covering Germany, Finland, Ireland, the Netherlands, Sweden, the Czech Republic, Belgium, Poland, Spain, the United Kingdom, France, Austria, Switzerland, Italy, Portugal, Norway, Denmark, Romania, Slovenia, Slovakia, Serbia, Montenegro, Bulgaria, Croatia, Greece, and the Europe-wide FlixBus/FlixTrain network. The mobile graph ships rail, ferry, and cable transit: **40,398 stations and 193,634 deduplicated directed edges** for the 2026-12-29 snapshot. This rail-first bundle keeps the app usable on phones while the raw source archives remain available for future regional bus bundles. The graph is embedded in `composeResources/files`, so the app works without network access. Multi-leg search adds a 20 minute interchange allowance; Direct mode restricts results to one edge; Night mode uses links marked as overnight services.

The map renders reachable travel time as a bounded 180 × 108 scalar grid and
generates hourly isochrone lines with marching squares. It does not draw one
visual element per station or use a density heatmap. The grid and GeoJSON
generation run off the draw loop, so the rendering budget stays fixed even when
a country feed contributes tens of thousands of stops.
The map surface supports pinch-to-zoom and drag-to-pan without changing the
underlying grid budget.

## Build a bundled graph from GTFS

`tools/build_time_graph.py` compiles local GTFS Schedule archives into the same app resources. It merges platform stops into parent stations, filters out inactive service calendars for each feed's declared validity window, derives adjacent-stop travel times from scheduled trips, and writes deduplicated directional station-to-station edges. It excludes flights and non-transit route types. GTFS route type mapping follows the [GTFS extended route types](https://developers.google.com/transit/gtfs/reference/extended-route-types). The app then runs reachability entirely from these packaged files.

To refresh the data, download approved GTFS archives under `data/feeds`, record each provider, local path, source URL, SPDX license, explicit redistribution permission, and validity dates in `tools/feeds.json`, then run `python3 tools/build_time_graph.py`. The generator accepts `CC0-1.0`, `CC-BY-4.0`, `CC-BY-SA-4.0`, `CC-BY-SA-3.0`, and `ODbL-1.0`; source-specific attribution is emitted to the bundled `DATA_SOURCES.md`.

The manifest can also download its approved archives reproducibly:

```bash
python3 tools/sync_feeds.py --country France --country Italy
python3 tools/build_time_graph.py
```

Use `--force` to refresh existing archives, or `--provider` to select a provider substring. Downloaded ZIPs remain ignored by git; only the generated mobile resources are committed.

## Build

The repository includes the Gradle wrapper. With a JDK 17+ and Android SDK installed:

```bash
./gradlew :composeApp:assembleDebug
```

### Visual validation requirement

Every visual or interaction change to the map must be validated on the Android
emulator before it is considered complete. Build and install the debug APK,
launch the app, and capture the screen for inspection:

```bash
./gradlew :composeApp:assembleDebug
adb install -r composeApp/build/outputs/apk/debug/composeApp-debug.apk
adb shell am force-stop eu.chronomap.app
adb shell am start -n eu.chronomap.app/.MainActivity
sleep 10
adb exec-out screencap -p > /tmp/chronomap-emulator.png
```

The validation should include the live basemap, edge-to-edge layout, map drag
and pinch gestures, controls around the system bars, and any changed heatmap or
isochrone styling. A screenshot alone is not sufficient when the change affects
gesture handling; perform the relevant gesture in the emulator as well.

### APK signing and Releases

Debug APKs use the repository's stable debug certificate (`signing/chronomap-debug.keystore`) so local builds and CI builds can update the same installed app. It is intentionally a public debug key and must not be used for a production Play/App Store release. APKs are published to a GitHub Release whenever a version tag is pushed:

```bash
git tag v0.1.0
git push origin v0.1.0
```

The existing APK from before stable signing used GitHub's ephemeral debug key; uninstall that one once before installing the stable-signed build.

Open `iosApp/iosApp.xcodeproj` in Xcode for the iOS application. The Kotlin iOS simulator target is compiled with:

```bash
./gradlew :composeApp:compileKotlinIosSimulatorArm64
```

The generated graph stores the minimum scheduled duration for each adjacent station pair over the feed validity window. It is an offline reachability estimate, not a date-and-departure-time journey planner; every transfer adds a 20 minute allowance. A complete Europe-wide graph still requires assembling and licensing feeds for all desired countries and operators, then regenerating and shipping those output files with the app.

## Data sourcing

The Chronotrains reference says its graph uses Deutsche Bahn data through Direkt Bahn Guru and prohibits redistribution and automated extraction ([about page](https://www.chronotrains.com/uk/about), [project README](https://github.com/benjamintd/chronotrains)). ChronoMap does not copy that graph. The available [European feed catalog](https://eu.data.public-transport.earth/) lists national and regional GTFS sources, but it has coverage gaps and reports unknown licenses for some feeds. A full Europe-wide offline graph therefore depends on supplying a complete feed set whose terms explicitly permit this app to bundle the derived database.
