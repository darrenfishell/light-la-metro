# LA Metro for the Light Phone III

A Light Phone III tool for riding LA Metro rail and the G and J busways. It is built on the [Light SDK](https://github.com/lightphone/light-sdk). The tool lives in [`tool/`](tool); live arrivals go through [`proxy/`](proxy).

- **Home**: pick a line (letter icons down the left) or open the map. The antenna sits in the title bar beside LA Metro. Location stays off until you tap the antenna; with a fix, Home suggests the nearest station and narrows the icons to the lines that stop there.
- **Line**: stations top to bottom with compass captions (north/south or east/west). Flip the list with the reverse icon in the top bar. With location on, the nearest stop on that line is marked. The A Line turns at Union — east/west above, north/south below.
- **Station**: platforms listed by level, each track shows where it goes ("toward Pico"), and the next trains — live arrivals fetched on demand with automatic fallback to the bundled GTFS schedule when offline or unavailable. Tap the status line at the bottom to refresh. Transfers say whether to go up or down.
- **Map**: a schematic diagram of the system, or a geographic map with coastline, OSM roads and stable places (airports, campuses, hospitals, parks…). Pinch or double-tap to zoom; streets and places densify as you zoom in; tap a station to open its arrivals.
- **Service**: how current the bundled schedule is, plus about / privacy.

| Home | Nearby | A Line · east | A Line · Union | Station | Map |
| --- | --- | --- | --- | --- | --- |
| ![](docs/screens/home.png) | ![](docs/screens/home-nearby.png) | ![](docs/screens/line-a-east.png) | ![](docs/screens/line-a-union.png) | ![](docs/screens/station-7th-metro-center.png) | ![](docs/screens/map-diagram-zoomed.png) |

Stations, schedules and map geometry are bundled in `tool/src/main/assets/metro.json`, so the tool works without a connection. When you open a station, live arrivals are requested on demand over HTTPS using an anonymous per-install token; only the station you open is queried, and your phone's GPS location never leaves the device.

## Live arrivals proxy & API roadmap

Live predictions are served through a small open-source proxy in [`proxy/`](proxy) (provisioned with Terraform in [`infrastructure/cloudflare/`](infrastructure/cloudflare)) so API keys never ship inside the APK and the upstream feed can be swapped without rebuilding the tool:

- **Current setup:** Two Cloudflare Workers (`la-metro-auth` and `la-metro-query`) backed by a shared Cloudflare D1 database (`la-metro-installs`). On first request, the tool registers once via `POST /v1/register` to receive a per-install Bearer token (only a SHA-256 hash is stored in D1). Opening a station calls `GET /v1/station-departures`, which serves a normalized JSON payload from a proxy-side snapshot.
- **Live upstream:** a one-minute Cron Trigger on `la-metro-query` pulls the full-system [Swiftly GTFS-RT trip-updates](https://docs.goswift.ly/docs/realtime-standalone/613d1d7f1eae3-gtfs-rt-trip-updates) feed for `lametro-rail` and stores that snapshot in D1. Station requests only read that snapshot and never call Swiftly. The `/v1/station-departures` contract is unchanged, so installed tools keep working. G and J stations keep using the bundled schedule until a bus feed is added.

## Build and run

You need JDK 17 and the Android command-line tools.

```sh
export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home   # any JDK 17

# build LightOS APKs (serverPackage = "com.lightos")
./gradlew :tool:assembleRelease
./gradlew :tool:assembleDebug

# upload to a Light Phone III via Tool Manager (Wi-Fi)
./gradlew :tool:uploadTool -Pdevice.ip=<PHONE_IP> -Pdevice.token=<HEX_KEY>
```

To run in the LightOS Android emulator ([setup guide](docs/system_app)), temporarily set `serverPackage = "com.thelightphone.sdk.emulator"` in `tool/lighttool.toml` and build with `-DlightSdk.allowAltServerPackage=true`:

```sh
./gradlew :tool:installDebug -DlightSdk.allowAltServerPackage=true
adb shell am start -n io.github.darrenfishell.lametro/com.thelightphone.sdk.LightActivity
```

Location is opt-in from the antenna on Home. In the emulator, after tapping it and accepting the permission prompt, give the emulator a fix (this one is 7th Street / Metro Center). Forward the emulator’s HTTP port first; `/location/current` only sticks while the tool is actively locating (antenna on). Set a default too so a later antenna tap still has something to use:

```sh
adb forward tcp:8090 tcp:8090
curl -X POST "http://localhost:8090/location/default?latitude=34.0486&longitude=-118.2587"
curl -X POST "http://localhost:8090/location/current?latitude=34.0486&longitude=-118.2587&accuracyMeters=10"
```

Without a fix the line list stays complete; tap a letter to start from that line.

## Checks

```sh
./gradlew :tool:check   # lint, SDK source rules, unit tests
```

The unit tests cover station layouts (single line, shared trunk, split, crossing with transfers), the A Line compass turn at Union, schedule clocks, and proxy live-arrival parsing/merging.

## Refreshing the Metro data

```sh
python3 scripts/metro_data/build.py            # uses cached downloads in scripts/metro_data/.cache
python3 scripts/metro_data/build.py --refresh  # re-downloads Metro GTFS and Natural Earth
```

The script needs only the Python 3 standard library. It reads Metro's [rail](https://gitlab.com/LACMTA/gtfs_rail) and [bus](https://gitlab.com/LACMTA/gtfs_bus) GTFS feeds, [Natural Earth](https://www.naturalearthdata.com/) coastline, and OpenStreetMap via Overpass mirrors (freeways region-wide, primary arterials near stations, plus stable places: airports, universities, hospitals, stadiums, museums, notable parks, malls). OSM extracts are cached under `scripts/metro_data/.cache/`. Also two hand-maintained files:

- `scripts/metro_data/levels.json`: which level each platform is on at transfer stations, used for the up/down hints. These are marked unverified until checked against Metro's station maps.
- `scripts/metro_data/schematic.json`: anchor positions for the diagram.

The bus GTFS feed has an end date (shown on the Service screen), so the busway schedule needs a rebuild and new release when Metro publishes a new feed.

## Known limits

- Live arrivals come from the proxy’s cached Swiftly rail snapshot; G and J busway stations, and any station that is offline or unavailable, fall back automatically to bundled GTFS schedules.
- Transfer levels are hand-entered and unverified.

Built with the [Light SDK](https://github.com/lightphone/light-sdk).
