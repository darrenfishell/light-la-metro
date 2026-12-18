# LA Metro for the Light Phone III

A Light Phone III tool for riding LA Metro rail and the G and J busways. It is built on the [Light SDK](https://github.com/lightphone/light-sdk); the tool lives in [`tool/`](tool) and everything else in this repository is the upstream SDK.

- **Home**: pick a line (letter icons down the left, antenna above them) or open the map. Location stays off until you tap the antenna; with a fix, Home suggests the nearest station and narrows the icons to the lines that stop there.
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

- **Current setup:** Two Cloudflare Workers (`la-metro-auth` and `la-metro-query`) backed by a shared Cloudflare D1 database (`la-metro-installs`). On first request, the tool registers once via `POST /v1/register` to receive a per-install Bearer token (only a SHA-256 hash is stored in D1). Opening a station calls `GET /v1/station-departures`, which serves a normalized JSON payload with a 30-second cache and currently queries the [Transit App API](https://transitapp.com/partners/apis) (free validation tier, ~1,500 calls/month).
- **Planned API path:** A direct LA Metro / Swiftly GTFS-RT API key (`lametro-rail` and `lametro`) has been requested for production scale. Once issued, `la-metro-query` will be rewired behind the same `/v1/station-departures` contract — no APK changes will be required for installed devices.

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

- Live arrivals currently run on the Transit App API validation tier while awaiting the direct LA Metro / Swiftly GTFS-RT key; stations fall back automatically to bundled GTFS schedules when offline or unavailable.
- Transfer levels are hand-entered and unverified.

---

# light-sdk
or: a tool for building Tools

## tl;dr
This repository contains the scaffolding for building simple tools for the Light Phone III. Included are a library ([:sdk:client](./sdk/client)) and placeholder application ([:tool](./tool)) that depends on it. To create a tool that is fully compatible with LightOS, you must write your application code within the `tool` module, using the primitives provided by the sdk client library.

You can and should use current Android best practices: Kotlin for all source code, Compose for UI, Coroutines for async programming, and MVVM architecture. **Although this is appears to be a fairly standard Android dev environment, you will quickly find out that we are (gently but broadly) restricting which Android APIs and third-party libraries can be used. This is in an effort to provide a secure and distinctly _light_ experience for our users. These restrictions are _not_ set in stone and should ease up over time. If there is a stable, open-source library that you'd like us to allow, please let us know! More on this later.**

## IMPORTANT!! July 1, 2026 Update
If you're reading this, welcome! You're early! (in a cool way)
This repo is a work-in-progress and will remain so for a while. Things are going to change _fast_ in the coming weeks. If you're going to start building right away, be sure to `git pull` frequently.
Before you do, though, please be aware that **while we feel good about letting everybody start to explore and build, we are still working on the infrastructure to properly deploy your new tools.**
The currently builds of LightOS in the wild are not yet ready to "play nice" with the tools built here. If you're someone who's already comfortable working with ADB to sideload APKs on your
Light Phone III, you can totally do that with whatever you do here! But we're shooting to make these tools feel as seamless as the ones already available in LightOS, and that's going to take a bit more work. 
We're hoping to have an update on that front later this month. In the meantime, the best way to start working is to use an Android emulator running our new [LightOS Emulator](sdk/emulator). The instructions for getting that up and running
are [right here](docs/system_app).

## Quickstart

### Running your Tool
**You can test your tool on any Android device or emulator**, but certain functionality (receiving push notifications, requesting special permissions) can only be tested with:
A) Real Light Phone hardware running LightOS
B) An Android emulator (on your computer) set up to run our LightOS emulator app as a _system app_ ([see advanced instructions](docs/system_app))

You can quickly [create an emulator](https://developer.android.com/studio/run/managing-avds) that generally feels like an LPIII by using the following settings:
* 1080 X 1240, 3.92" display
* Android API 34
* NO Google Play Services installed

### Start Building
1. Fork and/or clone this repository into your local dev environment.
2. Install Android Studio and open this project within it. (IntelliJ IDEA should also work)
   - Set your tool's `id` in [`tool/lighttool.toml`](tool/lighttool.toml) to a package name you own (e.g. `com.yourname.mytool`). Ids in the `lightphone` and `thelightphone` namespaces (e.g. `com.lightphone.*`, `org.thelightphone.*`) are reserved for Light. See [tool metadata](docs/tool_metadata).

3. Edit the code in `HomeScreen` and `HomeScreenViewModel` to get started. `Homescreen` surfaces a `@Composable` method named `Content`. This is the UI that is shown when the tool first boots. You'll notice this UI sources data from it's `viewModel` field, which is an instance of `HomeScreenViewModel`. Edit that class with your screen's logic and expose the data to the UI using either Compose `State` or Coroutine `Flow`s. If you want to create a new screen, create a new Screen/ViewModel pair: your screen should extend from `LightScreen` and your VM from `LightScreenViewModel`. Your screen implementation will need:
   1. A direct reference to your ViewModel's class type
   2. A factory method for creating a new instance of your ViewModel.

Look at `HomeScreen` as an example for how this is done. To navigate to your new screen, use the `navigateTo` function built into `LightScreen` - just pass it a lambda to create an instance of your new screen. Note that the `LightScreen` constructor takes in a `SealedLightActivity`. The lambda is provided an instance of this as a default parameter.

Since LightOS does not use Android system navigation, we provide a back button for you. As long as you use `navigateTo` to move between screens, our back button should work great. If need be, you can override the `onBackPressed` method in your `LightViewModel`.

### Submitting Your Tool
Given our relatively limited resources and desire to keep our users safe, we're requiring that all community tools be open source (including our own!). 
Tools are built and signed directly from a publicly available git commit, and we'll be archiving the source at build time.
You're free to build and share privately, but LightOS won't let you install tools that are not signed by us without acknowledging privacy and performance risks.
We won't block users from performing these "dangerous" sideloads, but we're not going to encourage it either. 
Using the Dashboard, developers are able to queue up a build of your tool on our servers, and if it follows our guidelines and compiles cleanly, we will hand you back a signed, shareable APK.

1. Review the [Tool Guidelines](TOOL_GUIDELINES.md) to get a sense of the kind of tools we're hoping to showcase.
2. Ensure your tool is built with the latest Light SDK version and is accessible via a public Github repo.
  - Keep the [files the build server requires](docs/repo/README.md#required-files) when trimming the repo down to your tool.
3. Enable developer mode on the [dashboard](https://dashboard.thelightphone.com/): Settings -> Account -> Developer Account.
4. From there, you can create your tool: Settings -> Account -> Developer Account -> Manage Custom Tools -> Submit New Tool:
  - The package name is unique for all tools and can't be changed later. It is pulled from the default branch of the Github repo submitted upon registering the tool.
  - You'll then have the opportunity to add images. You can add them later on as well, but we'll require at least one for a tool to be approved.
5. Now go in the tool detail page and press "submit build":
  - Enter the git ref of the version of the tool to be built and a small description of the changelog.
  - If your tool already has an active build, you won't be able to submit another.
  - The `versionCode` of the submitted build should be higher than the one of the last version listed in the Tool page.
6. Wait for the build to finish:
  - In case of an error, use the "view details" button on the "Builds" section of the Tool page to check the error message. The "retry build" can be used to re-attempt building from the same git ref if necessary.
  - If you believe the build error is due to an issue on our end (e.g. with light-sdk or our infrastructure), please feel free to open an Issue on this repo!
  - In case of success, the "download apk" button should appear. A new "Version" entry will be created with "pending approval" status.
7. Our team will review the builds and reach out to you via e-mail if we have any feedback regarding the approval process.
8. If you have any questions, please e-mail us at tools@thelightphone.com

### Sharing Your Tool
Once we release a version of LightOS that supports community tools, users will have an option to choose what kind of tools they want to be able to run on their device:
- **Light-approved tools**: These include tools that are either built internally by the Light team, or built by the community and officially tested/signed-off by the Light team. We don't know _exactly_ what that sign-off process is going to look like, but as a heads-up: we're going to be looking pretty hard at whether a submitted tool matches the Light ethos both functionally and aesthetically. We've included a UX/UI library to make this as easy as possible! From a technical standpoint, these approved tools are both signed by us _and_ added to an "allow-list" within LightOS. Phones with this option selected will only install and display tools that meet both criteria.
- **SDK-built tools**: This is a slightly more permissive choice. Phones with this option selected will install and launch any tool that was built and signed by Light. These don't require any manual approval by us (although we can block them in extreme cases). If a user wants to be able to install a tool that was shared locally or somewhere outside of Light's dashboard, but they still want to be confident that it will run well and integrate nicely with LightOS, they might choose this option.
- **Any tools**: A user will have the option to make any APK launchable from LightOS, but they will own the responsibility of getting them installed/uninstalled. When a user selects this option, we will warn them that they are potentially opening their device up to security risks, and that doing so will limit our ability to support them if something goes wrong.

## [Complete Documentation](./docs)
