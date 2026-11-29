# ajNav

Open-source navigation for electric cars on Android and Android Auto. No Google Play Services, and you bring your own API keys.

**Status: v0.4 — car link, NOBIL data and the v0.3 drive fixes.** Search a destination, preview the route, then drive with turn-by-turn voice guidance, lane arrows, and your speed against the speed limit — on the phone or on the car screen via Android Auto. Phone and car share one trip.

New in v0.4: a read-only **car link** over Bluetooth LE (OBDLink CX) shows live charge, battery temperature, power and energy use from the Fiat 500e on the new **Dashboard** tab (or a simulated car in **Mock mode**). Four locks keep it read-only (see below). Chargers in Sweden and Norway now also come from **NOBIL** (monthly file, no key needed). Fixes from the v0.3 drives: road numbers spoken correctly ("E sex noll ett"), short turn banners, roundabout icons with the real exit, a closer 3D map while driving, Swedish sign colours on the banner, day/night that follows the car (switchable mid-route), and address search Photon → Lantmäteriet (your own key) → Mapbox plus long-press to drop a pin. The planner still uses the battery % you type; live planning comes in v0.5.

From v0.3: type your battery % in the route preview and ajNav suggests fast chargers along the route (Open Charge Map) with charging time and cost; tap **Add** to drive via one. Energy use is adjusted for weather (SMHI) and hills (Open-Meteo). The **Operators & Prices** tab sets preferred networks and your own prices. Map themes (green dark / light / auto), voice engine and language, and a logo screen in the car. See [`design.md`](design.md) §5 and the website at [lyzio.github.io/ajNav-Open](https://lyzio.github.io/ajNav-Open/).

## Principles
1. **Zero Google Play Services:** works on GrapheneOS, LineageOS and microG. CI fails if a `com.google.android.gms` dependency appears.
2. **BYOK:** the repo contains no keys. Users enter their own in the app.
3. **Read-only, minimal OBD2:** only charge, battery temperature, voltage and current. ajNav never writes to the car: it sends the adapter its setup messages (adapter settings only) and then only read requests. Four locks: (1) `ReadOnlyObdGuard`'s exact whitelist runs inside the only two functions that send anything to the adapter (`send` for read requests, `listen` for monitor mode); (2) build-breaking tests (`:core:obd:test`) check the whitelist, every car profile and that no other code can talk to the adapter; (3) the first connection to a new car/adapter starts with 30 s of pure listening per network type (nothing sent to the car); if traffic is heard it stops and you choose; then one read request per code; plus a command log in Settings; (4) automatic disconnect on any error reply, reconnect only when you tap.
4. **Modular:** Gradle modules that contributors can extend.

## Install (testers)
1. Open the latest successful run under **Actions → Android build** (runs on `master`; other branches only when started by hand).
2. Download the `ajnav-debug-apk` artifact, unzip it and install the APK. You may need to allow "install unknown apps".
3. In the app, go to **Settings** and paste your **Mapbox public token** (`pk.…`) from [console.mapbox.com](https://console.mapbox.com/account/access-tokens/).
4. For charging stops, also paste your free **Open Charge Map API key** ([openchargemap.org](https://openchargemap.org) → My Profile → My Apps → Register an application). In Sweden and Norway NOBIL chargers appear even without it.
5. Optional: your own **Lantmäteriet** key for Swedish addresses that OpenStreetMap lacks.
6. Car link: plug in an OBDLink CX, open **Dashboard → Connect** and pick the adapter. The first connection listens for 30 s per network type (nothing sent to the car), then checks the codes with one read request each; tap **Start live data** once the values look right. Or tap **Mock mode** to try it without a car.

## Android Auto (testers)
Google's Android Auto app only shows car-template apps like ajNav when they are installed from Google Play. Its "Unknown sources" developer setting covers self-installed music and messaging apps, not navigation apps built with the Car App Library. Two ways to test on the car screen:

**A. Google Play internal testing (used by the project owner)**
1. Download the `ajnav-release-aab` artifact from a green CI run and unzip it (`app-release.aab`, signed with the project's upload key).
2. In Play Console: *Test and release → Testing → Internal testing → Testers*, create an email list with your Google account. Then *Create new release*, upload the `.aab`, and roll it out.
3. Open the tester link (on the *Testers* tab) on the phone, accept, and install ajNav from the Play Store. Uninstall any self-installed ajNav first; the Play copy has a different signature. The first link can take a few hours to become active.
4. Connect to the car. ajNav appears in Android Auto's app launcher. New versions arrive as normal Play updates after each new internal release.

**B. [AARE](https://github.com/prototux/AARE)** — an open-source replacement for the phone side of Android Auto (no root, no Google). ajNav's test builds accept it as a host. Some factory head units refuse it, and Play Protect may warn when installing it.

On the car screen: **Search** (keyboard only while parked), **Places** (Home, Work, recent destinations), **Hide map** (logo screen in free drive), route preview with **Charging** (battery %, suggested stops) and **Start**, and turn-by-turn with **Chargers**, **Mute** and **End**. A trip started on the phone continues on the car screen, and the other way round. Do not turn on AARE's *Passenger mode*.

## Build locally
Requirements: JDK 17 and the Android SDK (API 36).

```bash
cp local.properties.example local.properties   # optional, see comments inside
./gradlew assembleDebug
```

- `MAPBOX_DOWNLOADS_TOKEN` (secret `sk.` token with `DOWNLOADS:READ`) is only needed if Mapbox requires authentication to download its SDK. In CI it is the GitHub secret of the same name.
- `MAPBOX_PUBLIC_TOKEN`, `OCM_API_KEY` and `LANTMATERIET_API_KEY` in `local.properties` optionally pre-fill the in-app keys for developers.
- Car-safety tests (break the build on failure): `./gradlew :core:obd:test :feature:vehicles:test`.
- CI runs by itself only on `master`. To build another branch: **Actions → Android build → Run workflow** and choose the branch. The version code is set automatically (1000 + run number), so a code is never reused.
- Other unit tests (planner, prices, NOBIL merge, weather parser, spoken road numbers, banner text): `./gradlew testDebugUnitTest`.
- NOBIL export script tests: `python3 -m unittest discover tools/nobil-export`.

## Modules
| Module | Purpose |
|---|---|
| `:app` | Activity, tabs, Settings, Mapbox start-up, Android Auto screens (`car/`) |
| `:core:model` | Pure Kotlin domain models |
| `:core:security` | Encrypted API-key storage (Android Keystore) |
| `:core:obd` | Car link core (pure Kotlin): `ReadOnlyObdGuard`, command types, `ObdSession` (first check, polling, disconnect), command log, simulated adapter |
| `:core:obd-ble` | `ObdBleManager` (Nordic BLE): the only code that sends anything to the adapter (read requests, or listening) |
| `:feature:vehicles` | Car profiles (pure Kotlin) with planner values and OBD codes: `Fiat500e2021Profile`, `MockVehicleProfile`, `MockCar`. Add new cars here |
| `:feature:charging` | Open Charge Map, NOBIL cache and merge, price chain, offline charger cache (Room), heights (Open-Meteo), charging planner |
| `:feature:traffic-se` | SMHI weather (Trafikverket from v0.5) |
| `:feature:navigation` | Shared trip (`TripController`), map drawing and themes (`MapRenderer`, `DisplayTheme`), search (Photon → Lantmäteriet → Mapbox), route preview with charging, turn-by-turn, voice, favourites, recents |
| `tools/nobil-export` | Monthly GitHub job script: NOBIL export (SE + NO) → `data` branch |

## Licence
GNU AGPL-3.0. Map data © Mapbox © OpenStreetMap contributors. Search by [Photon](https://photon.komoot.io). Charger data © [Open Charge Map](https://openchargemap.org) contributors (CC BY 4.0) and [NOBIL.no](https://nobil.no) (CC BY 4.0). Weather © [SMHI](https://www.smhi.se) (CC BY 4.0). Heights by [Open-Meteo](https://open-meteo.com).

## Website
The website lives in [`docs/`](docs/) (Home, Roadmap, FAQ, Privacy) and is served by GitHub Pages from `master` / `docs`.
