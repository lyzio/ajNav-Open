# Software Design Document (SDD): ajNav (v1.6.4)

## 1. Projektöversikt & Kärnprinciper
**ajNav** är en modulär, öppen källkods-applikation för Android och Android Auto byggd för elbilsförare. Appen kombinerar turn-by-turn-navigering med realtidsdata från bilen via OBD2 (BLE), molntelemetri, dynamisk laddstoppsplanering, kostnadskalkyl, topografi/väder samt svensk trafikdata.

### Arkitekturprinciper
1. **Zero Google Play Services:** Appen får aldrig bero på `com.google.android.gms` (t.ex. `FusedLocationProviderClient` eller Google Maps). All kart-, plats- och bilskärmslogik ska fungera på de-Googled Android (GrapheneOS, LineageOS/microG). **Enda godkända undantag (2026-11-25):** `com.google.android.gms:play-services-cronet` (med dess följdberoenden `play-services-base`, `-basement`, `-tasks`) som Mapbox Common drar in. Den används bara om Google Play Services finns på telefonen och gör inget annars. CI tillåter endast dessa; alla andra `gms`/`firebase`-beroenden stoppar bygget.
2. **BYOK (Bring Your Own Key):** Repot innehåller inga API-nycklar. Slutanvändaren matar in sina egna nycklar direkt i appens UI (med möjlighet för utvecklare att ange förval via `local.properties` vid bygge). Nyckelfria öppna API:er används som standard där det är möjligt. **Undantag (2026-11-26):** NOBIL:s villkor förbjuder direkta API-anrop från slutanvändarappar. Därför hämtar ett schemalagt GitHub Actions-jobb NOBIL-data med projektägarens nyckel (GitHub secret) och publicerar en bearbetad datafil som appen laddar ner. Nyckeln finns aldrig i appen eller repot, och användaren behöver ingen NOBIL-nyckel.
3. **100 % Read-Only & minimal OBD2:** Appen får under inga omständigheter skicka skriv-, konfigurations- eller felkodsraderingskommandon till fordonet (kritiskt för säkerhet och Stellantis SGW-kompatibilitet). Appen läser **endast** data som behövs för laddning, förbrukning och navigering – inga felkoder (DTC), ingen fordonsdiagnostik och inga övriga OBD-anrop.
4. **Hög modularitet:** Uppdelad i separata Gradle-moduler med tydliga gränssnitt så att communityt enkelt kan bidra med nya bilprofiler, laddkällor eller regionala API:er via Pull Requests.

---

## 2. Tech Stack
* **Språk:** Kotlin 2.x (100 % native Android).
* **UI (Mobil):** Jetpack Compose (Material 3) + Navigation Compose.
* **UI (Bilskärm):** Android for Cars App Library (`androidx.car.app:app`) + Mapbox Android Auto Components.
* **Karta & Navigation:** Mapbox Navigation SDK v3 (`com.mapbox.navigationcore:android`, `com.mapbox.navigationcore:android-auto-components`).
* **Bluetooth Low Energy (OBD):** Nordic Semiconductor Android BLE Library (`no.nordicsemi.android:ble-ktx`).
* **Asynkronitet & State:** Kotlin Coroutines & `StateFlow`.
* **Nätverk & Serialisering:** Ktor Client + `kotlinx.serialization` (JSON/XML).
* **Lokal lagring:** Room (SQLite) + Jetpack DataStore (krypterad lagring för API-nycklar).
* **Dependency Injection:** Hilt.
* **Bygge (CI):** GitHub Actions bygger APK vid varje push (repot är publikt). `MAPBOX_DOWNLOADS_TOKEN` läggs som GitHub-secret om Mapbox kräver det. CI kontrollerar även att inga `com.google.android.gms`-beroenden finns i appen.
  * **Versionskod (beslut 2026-11-29, v1.6.1):** En versionskod får aldrig återanvändas (Google Play nekar uppladdning: "Versionskoden 4 har redan använts"). Versionskoden sätts därför **automatiskt i CI: 1000 + körningsnumret** för arbetsflödet *Android build* (`GITHUB_RUN_NUMBER`), så varje bygge får en ny, alltid högre kod. Versionsnamnet (0.4, 0.5 …) sätts fortfarande för hand. Lokala byggen utan CI får koden 5 och laddas aldrig upp.
  * **CI bara på `master` (beslut 2026-11-29, v1.6.2):** För att spara körningar startar arbetsflödet *Android build* automatiskt bara vid push till `master`. Andra grenar byggs bara när ägaren startar körningen för hand (Actions → Android build → Run workflow → välj gren), t.ex. för att kontrollera en gren före merge. NOBIL-jobbet körs på schema från `master`.
* **Appens språk:** Engelska.
* **UI-tema (LyzLarm-paletten, från UI-mockup 2026-11-25):** Mörkt tema. Bakgrund `#1B2F33`, kort `#243D42`, kantlinjer `#2C474D`, aktiv/nästa sväng `#006266`, rutt/framsteg `#4FB3A9`, bilmarkör/CTA `#ED4C67`, text `#D3DEE0`/`#EEF3F3`, dämpad text `#A9BCC0`. Mörk kartstil, turkos ruttlinje, korallröd bilmarkör.
  * *Obs Android Auto (v0.2):* Bilskärmen tillåter endast Googles fasta mallar. Karta, rutt och bilmarkör kan stylas fritt; svängkort, ETA-fält och listor följer Android Autos egen layout.

---

## 3. Modulär Projektstruktur (Gradle Multi-Module)

```text
ajnav/
├── app/                        # Huvudapp, ForegroundService, Compose UI, CarAppService
├── core/
│   ├── model/                  # Rena Kotlin-dataklasser (VehicleState, ChargerStation, RouteStopPlan, etc.)
│   ├── security/               # ApiKeyRepository (BYOK), Encrypted DataStore
│   └── obd/                    # ObdBleManager, ReadOnlyObdGuard, VehiclePidProfile
├── feature/
│   ├── vehicles/               # Bilprofiler (Fiat500e2021Profile, MockVehicleProfile, etc.)
│   ├── charging/               # ChargingStationProvider (OCM + NOBIL-cache), NobilCacheRepository, ChainedTariffProvider (Sub + OCM + egna priser)
│   ├── telemetry-cloud/        # Enode API-klient (valfri pre-trip telemetri)
│   ├── traffic-se/             # Trafikverket Open API & SMHI Open Data (väder/störningar)
│   └── navigation/             # Mapbox Navigation v3, Photon/Mapbox Geocoding, Open-Meteo Elevation, EvRoutePlannerUseCase
├── tools/nobil-export/         # Skript för GitHub-jobbet: hämtar NOBIL datadump (SE+NO), bantar, publicerar på grenen `data`
├── local.properties.example    # Mall för MAPBOX_DOWNLOADS_TOKEN vid kompilering
└── README.md                   # Guide för BYOK, DHU-testning och att bidra med bilprofiler
```

---

## 4. Detaljerad Modulspecifikation

### 4.1 `:core:model`
Rena domänmodeller utan Android-beroenden:
* `VehicleState`: `socPercent: Float?`, `batteryCapacityKwh: Float`, `batteryTempCelsius: Float?`, `batteryPowerKw: Float?`, `baseConsumptionKwhPer100Km: Float`, `weightedConsumptionKwhPer100Km: Float`, `source: TelemetrySource` (`OBD_LIVE`, `ENODE_CLOUD`, `MANUAL`).
* `ChargeCurveStep`: `upToSocPercent: Int`, `maxPowerKw: Float`.
* `ChargerStation`: `id: String`, `name: String`, `operatorId: Int?`, `operatorName: String`, `latitude: Double`, `longitude: Double`, `maxPowerKw: Float`, `availablePoints: Int?`, `totalPoints: Int?`, `usageCostRaw: String?`, `estimatedPricePerKwh: Float?`, `currency: String`.
* `RouteStopPlan`: `station: ChargerStation`, `arrivalSocPercent: Float`, `targetSocPercent: Float`, `neededKwh: Float`, `estimatedChargeMinutes: Int`, `estimatedCost: Float`, `currency: String`, `isColdgateAdjusted: Boolean`.

---

### 4.2 `:core:security` (BYOK – API-nyckelhantering)
* **`ApiKeyRepository`:**
  * Läser/skriver nycklar i krypterad lokal lagring (med fallback till `BuildConfig` om angivet i `local.properties`).
  * **Obligatoriska nycklar (för full kärnfunktion):**
    * `MAPBOX_PUBLIC_TOKEN` (Kartor & Navigation)
    * `OCM_API_KEY` (Open Charge Map)
  * **Valfria nycklar (moduler aktiveras dynamiskt om nyckel finns):**
    * ~~`NAP_OCPI_API_KEY`~~ – utgår ur appen (2026-11-26). NOBIL-nyckeln ligger endast som GitHub secret `NOBIL_API_KEY` för exportjobbet (se 4.4 C). En eventuell nyckel för Enova "NOBIL Real-time" beslutas separat (D30).
    * `ENODE_CLIENT_ID` & `ENODE_CLIENT_SECRET` (Molntelemetri före avfärd)
    * `TRAFIKVERKET_API_KEY` (Vägväder & störningar i Sverige)
  * **Nyckelfria API:er (fungerar utan konfiguration):** Photon Geocoding, Open-Meteo Elevation, SMHI Open Data.
* **Gradle-konfiguration (`settings.gradle.kts`):** Läser `MAPBOX_DOWNLOADS_TOKEN` från `local.properties` eller miljövariabeln `MAPBOX_DOWNLOADS_TOKEN` för nedladdning av Mapbox SDK.

---

### 4.3 `:core:obd` & `:feature:vehicles` (OBDLink CX & Säkerhet)

#### A. BLE-kommunikation (`ObdBleManager`)
* Byggt på **Nordic Semiconductor Android BLE Library**.
* Stödjer **OBDLink CX** (BLE 5.1 / STN-chipset):
  * GATT-tjänst/characteristics: `FFF1` (Notify) och `FFF2` (Write).
  * Begär `requestMtu(512)` vid anslutning.
  * Sekventiell kö (Request-Response): Skickar aldrig nästa kommando förrän `>` mottagits eller timeout (300 ms) löpt ut. Minst 150 ms paus mellan anrop för att undvika CAN-bus flooding.

#### B. Hårdvarunära Read-Only- & minimal-spärr (`ReadOnlyObdGuard`)
Varje utgående sträng måste passera `ReadOnlyObdGuard.validateOrThrow(cmd)` direkt innan BLE-skrivning. Spärren är en **exakt vitlista** – allt som inte uttryckligen står här blockeras:
* **Tillåtna AT/ST-kommandon (endast adapter-uppsättning):** `ATZ`, `ATE0`, `ATL0`, `ATS0`, `ATH0`, `ATH1`, `ATSP6`, `ATSP7`, samt `ATSH`, `ATCP`, `ATFCSH` och `ATCRA` (endast med de exakta värden som aktiv bilprofil deklarerar). *(v1.5.8, beslut 2026-11-29: `ATH0`, `ATSP7`, `ATCP`, `ATFCSH`, `ATCRA` tillkommer för Fiat 500e:s 29-bitars CAN. Alla är adapterinställningar som aldrig når bilen som kommandon.)*
* **Tillåtna OBD2/UDS-tjänster:** Endast `01` (Live data) och `22` (UDS ReadDataByIdentifier) – och **endast de exakta kommandon som finns i aktiv bilprofils `pollingCommands`** (laddnings-, förbruknings- och navigeringsdata).
* **Uttryckligen utanför scope (blockeras):** `03`/`07`/`19` (felkoder/DTC), `09` (VIN/Fordonsinfo), `ATRV` (12V-spänning). *(v1.5.8)* Även tjänst `22` mot identifierarna `F180`–`F19F` (ECU- och fordonsidentitet, bl.a. VIN `F190`) blockeras, oavsett vad en bilprofil deklarerar.
* **Explicit blockerade tjänster:** `04` (Clear DTC), `10` (DiagnosticSessionControl – appen stannar alltid i säker Default Session `0x01`), `11` (ECUReset), `14` (ClearDiagnosticInformation), `27` (SecurityAccess), `2E`/`3D` (Write), `2F`/`31` (IO/Routine Control), `34`/`36`/`37` (Flashing).
* **Flera lås (beslut 2026-11-29, v0.4):** Vitlistan ensam räcker inte; fyra lager skyddar bilen:
  1. **Lås vid sändpunkten:** `ReadOnlyObdGuard` ligger *inuti* den enda funktion som kan skriva till adaptern (`ObdBleManager`-sändaren). Inget annat kodstycke kan skicka, och ingen anropare kan hoppa över kontrollen.
  2. **Byggbrytande tester:** CI misslyckas om ett kommando utanför vitlistan kan skapas, om någon annan kod än den skyddade sändaren pratar med adaptern, eller om en blockerad tjänst (`04`, `10`, `11`, `14`, `27`, `2E`, `3D`, `2F`, `31`, `34`, `36`, `37`, `03`, `07`, `19`, `09`, `ATRV`) någonsin accepteras.
  3. **Lyssna-först vid första anslutning:** Mot en ny bil/profil skickas bara adapterns uppsättningskommandon och första läsbegäran; appen stannar vid första oväntade svar. **Kommandologg** i Inställningar visar varje skickat kommando och svar.
  4. **Automatisk frånkoppling:** Vid felsvar från bilen eller onormalt beteende kopplar appen från och återansluter bara när användaren trycker.
* **Förtydliganden (beslut 2026-11-29, v1.5.8):**
  * **All återanslutning kräver tryck.** Även när bilen stängs av (bilen slutar svara, `NO DATA`, timeout) eller Bluetooth-länken bryts kopplar appen från och väntar på att användaren trycker *Anslut*. Ingen automatisk återanslutning. (Acceptanstestet i v0.4 ändras därefter: "återansluter efter ett tryck".)
  * **Första anslutningen är bara en kontroll.** Mot en ny adapter/profil skickas uppsättningskommandona och en läsning per kod. Svaren visas tillsammans med kommandologgen; appen stannar och användaren trycker en gång på *Starta livedata*. Därefter ansluter appen normalt. "Inte tillgänglig"-svar för en kod (`NO DATA`, `7F 22 31`/`12`/`11`) räknas inte som oväntade utan gör att nästa kod/variant provas.
  * **Passiv lyssning först (beslut 2026-11-29, v1.5.9):** Appen skriver aldrig till bilen; den skickar adapterns uppsättningskommandon och därefter endast läsfrågor (tjänst `22`/`01`). Ägaren vill i första hand bara lyssna. Därför börjar första-anslutningskontrollen med **30 s passiv lyssning per protokollvariant** (29-bit `ATSP7`, sedan 11-bit `ATSP6`, med `ATH1` för att se avsändar-ID): adaptern sätts i övervakningsläge `ATMA` och skickar då **inga frågor till bilen**, den registrerar bara trafik som redan finns på bussen. Övervakningen stoppas med ett tomt tecken (vagnretur) till adaptern. `ATMA` och stopptecknet tillåts av spärren **endast** i detta lyssningssteg, aldrig under polling. Resultat:
    * **Inget hört** (troligt, eftersom Stellantis säkerhetsgateway normalt inte släpper igenom batteritrafik till OBD-uttaget): kontrollen fortsätter med läsfrågorna som tidigare.
    * **Trafik hörd:** appen visar "hörde N meddelanden från M moduler", sparar ID:n och exempel i kommandologgen och **stannar**. Användaren väljer: *Fortsätt med läsfrågor* eller *Stoppa* (och skickar loggen så att batterimeddelandena kan avkodas; avkodning av passiv trafik är ett senare beslut, tidigast v0.5).
    * Ordval: dokumentation och appens texter säger "skicka läsfråga", inte "skriva", om kommandon till bilen.
  * **Modulindelning:** `:core:obd` är ren Kotlin (spärr, kommandotyper, session, kommandologg, simulerad bil) och kan testas utan Android. `:core:obd-ble` innehåller `ObdBleManager` (Nordic BLE), vars enda sändfunktion är den spärrade `send()` i basklassen `GuardedAdapterLink`.

**Fynd vid första kontrollen i Fiat 500e (2026-11-30, v1.6.4), åtgärdas i v0.5:**
* 30 s lyssning på 29-bitars CAN hörde 244 meddelanden från en avsändare, alla `18DAF140 03 7F 22 31` (modul 0x40, "request out of range"; ingen batteridata). Adapterns buffert blev full. Bara ajNav var anslutet; vad modulen svarar på är okänt.
* **Fel:** svaret på nästa kommando (`ATZ`) var kvarvarande trafik som slutade med `BUFFER FULL >`.
* **Trolig orsak (utläst ur koden, inte återskapad):** `listen` skickar alltid en ensam vagnretur för att stoppa lyssningen. Efter BUFFER FULL är adaptern redan vilande, och då upprepar en vagnretur senaste kommandot (`ATMA`).
* **Åtgärd:** skicka stopp bara om ingen prompt har kommit; töm kvarvarande data tills adaptern är tyst före nästa kommando; test med simulerad adapter vars buffert blir full. Biltestet av datakoderna är inte tillförlitligt förrän detta är rättat.

#### C. Utbytbara Bilprofiler (`VehiclePidProfile`)
```kotlin
interface VehiclePidProfile {
    val profileId: String
    val displayName: String
    val vehicleMassKg: Float
    val defaultBatteryCapacityKwh: Float
    val optimalBatteryTempCelsius: Float
    val coldgateThresholdCelsius: Float    // Under denna temp skalas laddeffekten ner
    val chargeCurve: List<ChargeCurveStep> // Icke-linjär laddkurva
    val pollingCommands: List<ObdCommand>
    fun parseTelemetry(commandId: String, rawHex: String): PartialVehicleTelemetry?
}
```
* **Standardprofil 1: `Fiat500e2021Profile`**
  * Massa: `1465f` kg (inkl. förare). Kapacitet: `37.3f` kWh netto (`42.0f` kWh brutto). Optimal batteritemp: `20.0f` °C. Coldgate-tröskel: `15.0f` °C.
  * **3-stegs laddkurva:** `0–50 % -> 85 kW`, `50–80 % -> 55 kW`, `80–100 % -> 20 kW`.
  * **Två kodvarianter (beslut 2026-11-29, v1.5.8):** Ägare av Fiat 500e (2020+) rapporterar att bilen använder 29-bitars CAN med andra koder än nedanstående variant B. Variant A provas först, variant B är reserv ("alt."). Båda verifieras i bilen (D4); formlerna är obekräftade.
  * **Variant A (community, provas först):** `ATSP7` (ISO 15765-4 CAN 29/500), `ATH0`, `ATCP18`, `ATSHDA44F1`, `ATFCSH18DA44F1`, `ATCRA18DAF144`. Polling (UDS `22`): SoC `22 A0 10`, batteritemp `22 A0 09`, HV-spänning `22 A0 11`, HV-ström `22 A0 0A`.
  * **Variant B (designens ursprungliga, "alt."):** Protokoll `ATSP6` (ISO 15765-4 CAN 11/500), `ATH1`.
  * Polling (UDS Service `22` mot BECM `ATSH 7E4`):
    * Display SoC (%): `22 20 02` (alt. `22 01 01`)
    * HV Battery Temp (°C): `22 20 05`
    * HV Voltage & Current (för kW och förbrukning): `22 20 03` & `22 20 04`
* **Standardprofil 2: `MockVehicleProfile`**
  * Simulerar körning, gradvis SoC-minskning, batteritemperatur och effekt för utveckling utan bil.

---

### 4.4 `:feature:charging` (Laddstationer & Priskedja)

#### A. Laddstationssökning (`OpenChargeMapProvider`)
* Cachning av OCM-operatörer (`GET /v3/referencedata/`) i Room för att låta användaren bocka i **Föredragna operatörer** och välja läge: *Endast valda* eller *Föredra valda*.
* Sökning längs rutt:
  `GET https://api.openchargemap.io/v3/poi/?polyline={SIMPLIFIED_POLYLINE}&distance=3&distanceunit=km&connectiontypeid=33&levelid=3&statustypeid=50&compact=true&verbose=false&maxresults=100`
  *(Inkluderar `operatorid=...` om läge = "Endast valda").*
* Alla hämtade laddstationer längs aktiv rutt sparas i Room som **offline-cache** ifall mobiltäckning försvinner under resan.

#### B. Pris- och Statuskedja (`ChainedTariffProvider`)
Beräknar pris per kWh och synkar lediga stolpar i följande strikta prioritetsordning:
1. **User Subscription Override (Valfritt):** Om användaren registrerat ett eget medlemskap/avtal för en operatör (t.ex. Tesla-medlemskap eller Ionity Passport med eget kr/kWh-pris) används detta i första hand.
2. **NOBIL (Sverige + Norge, via cache):** Ger stationsdata (läge, uttag, effekt, ägare, öppettider, antal laddpunkter) men **inga priser** i API v3. Sverige rapporterar AFIR ad hoc-priser till NOBIL, men de exponeras inte i API:t i dag; Norge inför AFIR i lag först nu (Prop. 71 LS 2025–2026). Prissteget aktiveras om NOBIL/Energimyndigheten börjar lämna ut priser. Live-status (lediga/upptagna) kommer från Enovas separata tjänst "NOBIL Real-time" och är ett eget beslut (D30).
3. **Sekundär källa (`OcmUsageCostParser`):** Extraherar numeriska kWh-priser ur OCM:s `UsageCost`-sträng om inget annat pris finns.
4. **Fallback (`DefaultOperatorTariffProvider`):** Använder användarens manuella standardpriser per operatör eller global default (`5.50 SEK/kWh`).


#### C. NOBIL-cache (`NobilCacheRepository` + GitHub-jobb)
* **Exportjobb (GitHub Actions, schemalagt 1 gång/månad, kan även startas för hand):** Anropar `https://nobil.no/api/server/datadump.php` med `countrycode=SWE` och `NOR`, `format=json`, `file=false`. Behåller bara fält som appen behöver: id (`International_id`), namn, position, adress/ort, ägare, antal laddpunkter, öppet dygnet runt, tillgänglighet (publik), samt per laddpunkt: kontakttyp, effekt och laddläge. Publiceras som en komprimerad fil med datum och attribution ("NOBIL.no, CC BY 4.0") på en separat gren **`data`** (beslut 2026-11-26), så att `master` slipper bot-commits (beslut 2026-11-29: månadsvis räcker, eftersom NOBIL-datan är statisk). Misslyckas hämtningen behålls föregående fil.
* **Appen:** Kontrollerar filen högst 1 gång/dygn och laddar bara ner den om den är ny, sparar i Room bredvid OCM-cachen och fungerar offline. Ingen NOBIL-nyckel i appen.
* **Sammanslagning med OCM:** I Sverige och Norge vinner NOBIL. En OCM-station och en NOBIL-station räknas som samma om de ligger inom ca 50 m och har liknande ägare/operatör; pris-text från OCM behålls då på den sammanslagna stationen. Utanför SE/NO används bara OCM.
* **Attribution:** "Laddstationsdata: NOBIL.no (CC BY 4.0)" i laddarvyn och under Om/Inställningar.
* **Integritet:** Appen hämtar filen från GitHub; inga användardata skickas. Integritetspolicyn nämner GitHub som nedladdningskälla.

---

### 4.5 `:feature:telemetry-cloud` & `:feature:traffic-se` (Moln, Väder & Trafik)
* **`EnodeClient` (`:feature:telemetry-cloud`, valfri):**
  * OAuth2 REST-klient som hämtar `chargeState.batteryLevel` och `isPluggedIn` när OBDLink CX är frånkopplad (för ruttplanering hemifrån).
* **`SmhiWeatherClient` (`:feature:traffic-se`, nyckelfri):**
  * Anropar SMHI Open Data (`https://opendata-download-metfcst.smhi.se/api/category/snow1g/version/1/geotype/point/lon/{lon}/lat/{lat}/data.json`) för ruttens mittpunkt och destination för att få temperatur, vind och nederbörd i hela Norden utan API-nyckel. *(SMHI avvecklade det gamla `pmp3g/version/2` den 31 mars 2026; `snow1g/version/1` är ersättaren.)*
* **`TrafikverketClient` (`:feature:traffic-se`, valfri med nyckel):**
  * Skickar kombinerat XML-anrop (`POST https://api.trafikverket.se/v2/data.json`) var 10:e minut under aktiv rutt med en WKT-polygon buffrad 2 km runt rutten:
    * `Situation` (schemaversion 1.5): Olyckor, vägarbeten och avstängningar (varnar om störning finns inom 30 km framför bilen).
    * `WeatherMeasurepoint` (schemaversion 2.1): Vägbanetemp, lufttemp, vind och nederbörd längs statliga vägar.

---

### 4.6 `:feature:navigation` (Mapbox, Geokodning, Topografi & Räckviddsmotor)

#### A. Utbytbar Geokodning (`GeocodingProvider`)
* **Standard (`PhotonGeocodingProvider` – nyckelfri):** `GET https://photon.komoot.io/api/?q={query}&lat={currentLat}&lon={currentLon}&limit=6`.
* **Valbart alternativ (`MapboxGeocodingProvider`):** Återanvänder `MAPBOX_PUBLIC_TOKEN` för förbättrad POI-/företagssökning.

#### B. Topografi / Höjdprofil (`OpenMeteoElevationProvider` – nyckelfri)
* Samplar punkter längs rutten (var 5:e km) och anropar `GET https://api.open-meteo.com/v1/elevation?latitude=...&longitude=...`.
* Beräknar energipåverkan från stigningar och utförsbackar: $\Delta E = \frac{m \cdot g \cdot \Delta h}{\eta}$ (där $\eta \approx 0.85$ vid stigning och $\eta \approx 0.65$ för regenerering vid utförsbacke).

#### C. Räckvidds-, Laddtids- & Coldgate-motor (`EvRoutePlannerUseCase`)
1. **Stabil förbrukningsmodell (Kallstartsskydd):** För att hindra att kupévärmaren under de första 10 minuterna triggar falska laddstopp beräknas förbrukningen som ett viktat värde: `70 % basförbrukning + 30 % rullande 15-minuterssnitt`, justerat med väderfaktor (`+10 %` till `+25 %` vid `< 2°C`, nederbörd eller motvind `> 10 m/s`) samt höjdprofilens $\Delta E$.
2. **Stationär urval & poängsättning:** Identifierar fönstret där beräknad SoC faller mellan **10 % och 25 %** och rankar laddare baserat på operatörspreferens (`+100p`), pris via `ChainedTariffProvider`, effekt (`+50p` om `>= 150 kW`), avstånd från rutt (`+30p` om `< 1 km`) och live-tillgänglighet (`-200p` om 0 lediga uttag).
3. **Realistisk laddtid (Laddkurva + Coldgate):**
   * Integrerar laddtiden stegvis över bilprofilens `chargeCurve` (inte bara toppeffekten).
   * **Coldgate-justering:** Om `VehicleState.batteryTempCelsius` understiger bilprofilens `coldgateThresholdCelsius` (`15 °C` för Fiat 500e) skalas beräknad laddeffekt ner linjärt från 100 % vid `15 °C` till 50 % vid `0 °C` (50 % även under `0 °C`) och stoppet flaggas som `isColdgateAdjusted = true`.
5. **v0.3-beslut (utan bilkoppling, 2026-11-26):** Basförbrukning standard **16 kWh/100 km** för Fiat 500e 42 kWh, ändringsbar i Inställningar (rullande snitt kommer med OBD i v0.4). Mål: **ankomst ≥ 10 %**, **ladda till 80 %** (båda ändringsbara). Föreslagna laddstopp visas i ruttförhandsvisningen; användaren trycker *Lägg till* för att lägga stoppet som delmål i rutten. Utan batteritemperatur används SMHI:s utetemperatur som ersättning för Coldgate och stoppet märks *uppskattad*. Batteri-% matas in manuellt vid planering.
4. **Live-övervakning under körning:** Om faktisk förbrukning gör att beräknad ankomst-SoC sjunker under **8 %**, triggas en automatisk omsökning och användaren får en prompt att lägga till ett tidigare laddstopp.

---

### 4.7 `:app` (Bakgrundstjänst, Mobil-UI & Android Auto)

#### A. Bakgrundstjänst, WakeLock & Behörigheter (`VehicleTelemetryService`)
* `ForegroundService` (`foregroundServiceType="connectedDevice|location"`) som håller en partiell `PowerManager.WakeLock` under aktiv körning så att GrapheneOS/LineageOS Doze-läge inte dödar BLE-pollingen när telefonskärmen är släckt.
* Runtime-hantering av Android 12+ BLE-behörigheter (`BLUETOOTH_SCAN` med `neverForLocation`, `BLUETOOTH_CONNECT`), `ACCESS_FINE_LOCATION`, `POST_NOTIFICATIONS` samt prompt för `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`.

#### B. Mobil-UI (Jetpack Compose – 4 flikar)
1. **Dashboard:** Live SoC %, batteritemp (med indikator när batteriet nått optimal snabbladdningstemp), aktuell effekt (kW), aktuell förbrukning, OBD-anslutningsstatus samt snabbknapp för Mock-läge.
2. **Navigering:** Sök destination (Photon/Mapbox), visa rutt + föreslagna laddstopp (med kWh, laddtid inkl. ev. Coldgate-varning, operatör och uppskattad kostnad i kr) samt knapp för att starta navigering.
3. **Operatörer & Priser:** Lista över OCM-operatörer för val av favoriter samt inmatning av egna abonnemangspriser (kr/kWh).
4. **Inställningar & API-nycklar:** Val av bilprofil (`Fiat500e2021Profile`, etc.), val av geokodningsmotor (Photon/Mapbox), säkerhetsmarginaler och BYOK-formulär för API-nycklar.

**Fynd från v0.4-test på telefon, åtgärdas i v0.5 (beslut 2026-11-29, v1.6.3):**
* **Karttemaknappen (Auto/Dag/Natt):** endast ikon, uppe till höger under sökfältet, tillsammans med kompassen. Återcentreringsknappen ligger kvar. Bilskärmen ändras inte.
* **Inga överlapp:** kompassen får inte överlappa sökfältet, och Mapbox-logotypen och ⓘ-knappen ska alltid vara helt synliga (Mapbox-krav), inte täckta av Hem-/Jobb-korten.
* **Bilpilens position:** fynd: inomhus och stillastående placerades pilen på närmaste väg, medan en annan kartapp på samma telefon visade rätt plats. Beslut: **pilen snäpps till väg endast under körning**; stillastående eller till fots visas den verkliga GPS-positionen. Orsaken är inte verifierad i koden (vägsnäppning är en gissning): den kontrolleras först, och är det något annat tas det upp med ägaren.
* **Integritet:** den verkliga adressen i Lantmäteriet-texten under Inställningar tas bort i v0.5 och försvinner när hela Lantmäteriet-avsnittet tas bort. Verkliga privatpersoners adresser skrivs aldrig i appen, koden eller dokumenten.

#### C. Android Auto (`EvCarAppService` & `MainNavigationScreen`)
* **Manifest & Deklaration:** Inkluderar `res/xml/automotive_app_desc.xml` (`<uses name="template" />`) samt `<category android:name="androidx.car.app.category.NAVIGATION" />` i `AndroidManifest.xml`.
* **Strikta Car App Templates:** Följer Android Auto UX-riktlinjer (inga fria Compose-vyer på bilskärmen, max 6 listobjekt per skärm under körning):
  * `MainNavigationScreen` (Mapbox `NavigationScreen` / `NavigationTemplate`): Visar karta, svänginstruktioner och en anpassad info-overlay / ActionStrip med **Live SoC %**, **Beräknad ankomst-SoC %**, **Batteritemp (°C)** samt snabbknapp för *"Sök laddare längs rutt"*.
  * `ChargerListScreen` (`PlaceListNavigationTemplate`): Visar de närmaste/bästa laddarna längs rutten (max 6 st) med avstånd, kW, pris och lediga stolpar.
  * `DestinationSearchScreen` (`SearchTemplate`): Röst- och textbaserad destinationssökning via `GeocodingProvider` när bilen står parkerad.
  * **v0.2-anpassning (beslut D12, 2026-11-25):** Mobilens fria kort ersätts på bilskärmen av standardmallar. Karta, rutt och bilmarkör stylas fritt (LyzLarm: mörk karta, teal rutt, korall markör); hastighet + hastighetsgräns ritas på kartytan. v0.2 omfattar:
    * `MainNavigationScreen` (`NavigationTemplate`): karta, nästa sväng med filpilar, ankomsttid, återstående sträcka/tid, röst via bilens högtalare. Batterivärden och laddarknapp tillkommer i v0.3–v0.5.
    * `DestinationSearchScreen` (`SearchTemplate`): röst alltid, tangentbord endast parkerad; max 6 träffar (Photon).
    * `QuickDestinationsScreen` (`PlaceListNavigationTemplate`/`ListTemplate`): Hem, Jobb och senaste destinationer.
    * `RoutePreviewScreen` (`RoutePreviewNavigationTemplate`): tid, sträcka och Start-knapp.
    * **Synk telefon ↔ bil:** en gemensam navigeringssession; resa startad på ena skärmen fortsätter på den andra.
    * Mapbox-token anges endast på telefonen; saknas den visar bilskärmen "Set up ajNav on your phone".
    * Om Mapbox Android Auto Components drar in Google-beroenden (CI-spärren) byggs skärmarna direkt på Car App Library i stället.
  * **Karttema (beslut 2026-11-26):** Kartan färgsätts om i appen (ingen Mapbox Studio-stil, så det fungerar med allas egen nyckel). *Mörk* = LyzLarm-grön mörk ton (ersätter Mapbox standard-mörk), *Ljus* = ljus LyzLarm-variant. Inställning i appen: **Auto / Mörk / Ljus**; Auto följer bilens dag/natt-signal i Android Auto och telefonens mörkt läge på telefonen. Gäller både telefon och bil.
  * **Röst (beslut 2026-11-26):** Inställningar för **röstmotor** (Mapbox onlineröst / telefonens egen röst, Android TTS) och **röstspråk** (Telefonens språk / Svenska / English). Bakgrund: Mapbox svenska röst uttalade "Hemsögatan" som "Hemsgatan" trots korrekt text.
  * **Vägnummer i tal (beslut 2026-11-26, v0.4):** Före uppläsning skrivs vägnummer om så att talsyntesen inte tolkar dem som datum eller decimaltal, t.ex. "E6.01" → "E sex noll ett", "E6" → "E sex", "väg 108" → "väg hundraåtta". Gäller både Mapbox-rösten (texten/SSML justeras innan den skickas) och telefonens röst. Bakgrund: vid E6.01 i Malmö (55.6398, 13.0589) lästes "6.01" som "sjätte januari".
  * **Kort instruktionstext (beslut 2026-11-26, v0.4):** Banderollen på telefon och i bil visar en kort text i stället för Mapbox hela mening (den hela meningen används bara för rösten). Rondell: "3:e avfarten · Centrum". Övriga manövrar: vägnamn eller mål ("Inre Ringvägen", "mot Lund"). Saknas namn visas den korta manövertexten ("Sväng höger").
  * **Rondellikon med rätt avfart (beslut 2026-11-26, v0.4):** Ikonen ritas av appen (telefon och bil) utifrån Mapbox avfartsvinkel (`degrees`) och avfartsnummer: pilen lämnar rondellen i verklig vinkel, övriga avfarter visas som korta stumpar och avfartsnumret står i mitten. Körriktning (högertrafik/vänstertrafik) följer `drivingSide`.
  * **Närmare, hastighetsstyrd kartzoom med 3D-lutning (beslut 2026-11-26, v0.4):** Under körning (telefon och bil) ersätts Mapbox automatiska inramning, som zoomar ut för att visa hela sträckan till nästa sväng (t.ex. 5 km), med en egen zoom: nära i tätort, något längre ut i högre fart, och inzoomning inför varje manöver. Kartan visas aldrig så långt ut att en hel lång raksträcka ryms. Kartan lutas (3D-vy framåt) med bilpilen i nedre delen av skärmen. Översiktsläge och ruttförhandsvisning är oförändrade.
  * **Banderollfärg efter vägtyp (beslut 2026-11-26, v0.4):** När Mapbox ger vägtyp för nästa manöver färgas banderollen (telefon och bil) efter svensk skyltning: **grön** = motorväg/motortrafikled, **blå** = övrig allmän väg, med en **gul** avfartsnummer-ruta när avfartsnummer finns. Saknas data behålls dagens färg. Mapbox täcker inte alla vägar, så täckningen verifieras vid provkörning.
  * **Dark/light följer bilen (beslut 2026-11-26, v0.4):** Läget "Auto" följer bilens dag/natt-signal, även på telefonen medan den är ansluten till bilen (annars telefonens). Fynd: bilen stod i dagläge men hela kartan blev mörk, eftersom bilens kartvy inte följde bilens signal (orsak oklar; värdet loggas och kontrolleras). Under pågående rutt kan temat ändras utan att avsluta rutten: knapp i bilens åtgärdsrad (Auto/Dag/Natt) och snabbknapp på telefonens navigeringsskärm.
  * **Adresssökning (beslut 2026-11-26, v0.4):** En gårdsadress på landsbygden (ingen gata) hittades inte alls i Photon (OpenStreetMap saknar ofta landsbygdsadresser). Tre åtgärder, **sökordning (beslut 2026-11-26): Photon → Lantmäteriet → Mapbox.** (1) **reservkällor:** hittar Photon inget frågas Lantmäteriet (punkt 3, bara om användaren har lagt in nyckel och sökningen gäller Sverige), därefter Mapbox Geocoding (befintlig token; täcker även Norge och övriga världen) via `GeocodingProvider`. Saknas Lantmäteriet-nyckel går sökningen direkt till Mapbox; (2) **placera nål:** långt tryck på kartan väljer destination; (3) **svensk officiell adressdata (Lantmäteriet)** som ytterligare källa, **BYOK** (användaren registrerar och matar in sin egen nyckel i appen, ny valfri nyckel `LANTMATERIET_API_KEY` i 4.2). **API:** *Belägenhetsadress Direkt* v4.2 (`https://api.lantmateriet.se/distribution/produkter/belagenhetsadress/v4.2`, REST/JSON): fritextsökning/`autocomplete/adress` för adresser, samt `punkt` (närmaste adress till koordinat). Avgiftsfri, men kräver ansökan och juridisk prövning hos Lantmäteriet; nyckeln hanteras i Lantmäteriets API-portal. Valfri komplettering: *Ortnamn Direkt* (ortnamn som t.ex. byar) kräver egen åtkomst och egen nyckel. **Erfarenhet (ägaren, 2026-11-26):** åtkomst till Lantmäteriets dataportal beviljades åt en privatperson, men handläggningen tog från två dagar till några veckor. Därför är punkt 3 valfri och fungerar bara för användare som har (eller väntar på) egen nyckel; punkt 1–2 fungerar direkt för alla. Appen förklarar detta i inställningen för nyckeln. Före bygget bekräftas att ägarens åtkomst omfattar *Belägenhetsadress Direkt*. Mapbox-träffar kontrolleras mot samma adress vid test.
  * **Logoskärm i bilen (beslut 2026-11-26):** Knapp i bilens åtgärdsrad, *Dölj karta* / *Visa karta*, endast i fri körning (ingen aktiv rutt). Kartan ersätts av en mörk yta med ajNav-logotypen och hastighetsmärket (hastighet + gräns). Framtid: aktuell batterinivå och beräknad räckvidd (v0.4–v0.5). Startas en rutt (från bil eller telefon) visas kartan automatiskt igen.
  * **Notiser (`CarToast`):** Varning vid trafikstörning framåt (Trafikverket) eller om batteriet beräknas nå `< 8 %` före planerat stopp.

**Fynd till v0.5 (beslut 2026-11-30, v1.6.4):**
* **Förkortningar i tal:** rösten läste "N Hamnen" som "nhamnen". Förkortningar läses ut i sin helhet, **endast i rösten**; banderollen behåller kortformen. Gäller båda röstmotorerna, telefon och bil. N/S/V/Ö följer röstspråket (Norra/Södra/Västra/Östra resp. North/South/West/East; namnet ändras inte). Övriga läses på svenska oavsett röstspråk.
  * L./L:a → Lilla; St./St:a → Stora; S:t → Sankt; N. → Norra; S. → Södra; Ö. → Östra; V. → Västra; M. → Mellersta; Y. → Yttre; Öv. → Övre; N:a/S:a/Ö:a/V:a → Norra/Södra/Östra/Västra
  * ky/k:a → Kyrka; k:gård → Kyrkogård; g:a → Gamla; n:a → Nya; st:n/stn → Station; hpl → Hållplats; fpl → Flygplats; sjh → Sjukhus; vårdc. → Vårdcentral; ind.omr. → Industriområde; idrottspl./ip → Idrottsplats; bpl → Badplats
  * C → Centrum; GC-väg → Gång- och cykelväg; LGF → Långsamtgående fordon; P → Parkering; Tpl → Trafikplats
  * Matcha med och utan punkt. Versaler spelar roll ("n:a" = Nya, "N:a" = Norra). Bokstäver i vägnummer (t.ex. "väg N 765") och andra initialer expanderas inte.
* **Vägdelning eller förbi en avfart:** vid en verklig delning (t.ex. 55°39'01.5"N 13°05'32.1"E) sägs "Keep left/right". Fortsätter vägen förbi en avfart (t.ex. 55°38'42.8"N 13°06'48.6"E) sägs aldrig "Keep left/right", utan **"Continue straight"** (på röstspråket). Alla vägar, telefon och bil. Tolkning att bekräfta i build brief: ersätter en missvisande "Keep"-instruktion, läggs inte till vid varje sidoväg. Vad Mapbox skickar vid punkterna kontrolleras först.
* **Lantmäteriet tas bort:** produkten är avgiftsfri men kräver juridisk prövning per användare. Sökordningen blir **Photon → Mapbox**, plus placera nål. Inställningsavsnittet, nyckeln, klientkoden och omnämnanden i integritetspolicy, Play Data safety och webbplats tas bort. Ersätter punkt 3 under Adresssökning ovan och den tidigare planen att bara ändra texten. Avvägning: vissa landsbygdsadresser nås kanske bara med nål.

### 4.8 Reseläge (`TravelModeController`, v0.5, beslut 2026-11-29)
Inspirerat av ett annat elbilsnavigeringsprojekt. **Utan rutt och utan att skriva något** visar appen platserna framför bilen och laddmöjligheterna vid var och en.
* **Vägar:** motorvägar **och** större vägar (E-vägar, riksvägar; Mapbox vägklass `motorway`, `trunk` och större `primary`). Inte mindre vägar.
* **Var bilen är och vart den är på väg:** Mapbox kartmatchning över flera GPS-positioner (inte en enskild punkt) och Mapbox **Electronic Horizon** i fri körning, som räknar fram den mest sannolika vägen framåt. Electronic Horizon är en publik beta vars prissättning kan ändras och körs på användarens egen Mapbox-nyckel: **används med reserv**, dvs. är den otillgänglig eller börjar kosta stängs Reseläget av utan att något annat påverkas. Aktuella villkor kontrolleras före build brief.
* **Platser framåt:** på motorväg avfarter och rastplatser/serviceområden (Electronic Horizons vägobjekt: trafikplatser, rastplatser, service). På större vägar orter och större korsningar. Framförhållning ca 100 km på motorväg, ca 30–50 km på större vägar (vägen framåt är osäkrare).
* **Per plats:** närmaste snabbladdare (OCM + NOBIL, fungerar offline), **extra minuter** för stoppet (riktig rutt från vägen till laddaren och tillbaka i samma riktning, inte fågelvägen; antalet ruttanrop begränsas och cachas eftersom de räknas mot användarens Mapbox-kvot), **ankomst-SoC** och vilken laddare som är **den sista som nås**. Batterinivån tas från bilkopplingen när den är ansluten (live-SoC), annars från inskriven %.
* **Inom gångavstånd** (ca 7 min) från laddaren: mat, toaletter, butik. Källa: **OpenStreetMap via Overpass** (nyckelfri).
* **Tryck på en plats:** röstvägledning till laddaren och därefter tillbaka upp på vägen i rätt riktning (rutt via laddaren till en punkt på vägen efter platsen).
* **Skärmar:** telefon och Android Auto (bilen: max 6 rader under körning).
* **Integritet:** positioner längs vägen framåt skickas till Mapbox (ruttanrop) och laddarens position till Overpass; integritetspolicyn uppdateras före v0.5.

---

## 5. Leveransordning (versionsplan)
GPS-navigering först, bildata (OBD) i senare versioner. Varje version ska vara körbar och testbar i verkligheten innan nästa påbörjas. Varje version byggs först efter ägarens "Let's build version …" och föregås av en build brief med acceptanskriterier.

1. **v0.1 – Mobilnavigering (endast telefon):** `settings.gradle.kts`, `libs.versions.toml`, `local.properties.example`, `README.md`, Hilt-uppsättning, `:core:model`, `:core:security` (BYOK, `MAPBOX_PUBLIC_TOKEN`), samt `:feature:navigation` (Mapbox Navigation v3, `PhotonGeocodingProvider`) med destinationssökning, karta, rutt och röststyrd turn-by-turn via telefonens egen GPS (utan Google Play Services). Minimal `:app` med Navigering- och Inställningar-flikarna. Även: favoriter Hem/Jobb, senaste destinationer (lagras lokalt i DataStore; Room tillkommer i v0.3), aktuell hastighet + hastighetsgräns (från Mapbox), filvägledning (lane guidance) samt LyzLarm-temat. *Test: kör en verklig rutt med telefonen.*
2. **v0.2 – Android Auto:** `EvCarAppService`, `automotive_app_desc.xml`, `MainNavigationScreen`, `DestinationSearchScreen`, `QuickDestinationsScreen` (Hem/Jobb/senaste), `RoutePreviewScreen` samt synk telefon ↔ bil (se 4.7 C). *Test: direkt i den riktiga bilen (stock Android-telefon).*
3. **v0.3 – Laddstopp utan bilkoppling:** `:feature:vehicles` (`Fiat500e2021Profile` med kapacitet och laddkurva), `:feature:charging` (`OpenChargeMapProvider`, `ChainedTariffProvider`, Room offline-cache), Open-Meteo Elevation, SMHI-väder samt `EvRoutePlannerUseCase` med **manuellt inmatad SoC %** (`TelemetrySource.MANUAL`). Flikarna Operatörer & Priser, `ChargerListScreen` i Android Auto. Dessutom från v0.2-testerna: bilpilen ritas ovanför ruttlinjen, kartteman (grön mörk + ljus, Auto/Mörk/Ljus), logoskärm i bilen samt val av röstmotor och röstspråk (se 4.7 C). Webbplatsen (GitHub Pages) flyttas till `docs/` på `master` och utökas med Hem (funktioner + skärmbilder), Färdplan/status och FAQ/support, på engelska; integritetspolicyns adress behålls. *Test: planera en verklig resa och jämför med utfallet.*
4. **v0.4 – OBD-anslutning + NOBIL-data:** NOBIL-stationsdata för Sverige och Norge via GitHub-cache (se 4.4 C), sammanslagen med OCM och använd i laddarrankningen. Live-status via Enova flyttas till v0.5 (beslut 2026-11-29; villkoren granskas först, D30). Lantmäteriet-steget i adresssökningen är med bara om användaren har lagt in nyckel. **OBD:** `:core:obd` (`ObdBleManager`, `ReadOnlyObdGuard`), Fiat-profilens `pollingCommands`, `MockVehicleProfile`, `VehicleTelemetryService` (ForegroundService, WakeLock, BLE-behörigheter) och Dashboard-fliken med live-data. Manuell SoC finns kvar som reserv. Dessutom från v0.3-testerna: vägnummer i tal, kort instruktionstext rondellikon med rätt avfart närmare, hastighetsstyrd kartzoom med 3D-lutning, banderollfärg efter vägtyp, dark/light efter bilen med växling under rutt, samt bättre adresssökning (reservkälla, nål på kartan, utredning av Lantmäteriets adressdata) (se 4.7 C). *Test: anslut till Fiat 500e och verifiera avläsningar (inkl. PID:ar markerade "alt.").*
5. **v0.5 – Live-planering + Reseläge:** Reseläge utan rutt på motorvägar och större vägar (se 4.8). NOBIL live-status via Enova "NOBIL Real-time" (efter granskning av villkoren). Live-data matar `EvRoutePlannerUseCase` (viktad förbrukning, omplanering vid < 8 %, Coldgate-justering), live-värden i Android Auto, `TrafikverketClient` samt valfri `EnodeClient`. Dessutom från v0.4-testerna: karttemaknappens placering, överlapp på navigeringsskärmen och bilpilens position (se 4.7 B), rättning av lyssningsfelet i bilkopplingen (4.3 B), förkortningar i tal, "Continue straight" förbi avfarter och borttagning av Lantmäteriet (4.7 C). *Test: verkliga resor.*
6. **v1.0 – Release** efter verifierade tester i bil.

---

## 6. Ändringslogg
* **v1.6.4 (2026-11-30):** Fynd till v0.5: lyssningsfelet i bilkopplingen (4.3 B), förkortningar i tal, vägdelning/avfart och borttagning av Lantmäteriet (4.7 C).
* **v1.6.3 (2026-11-29):** Fynd från v0.4-test till v0.5: karttemaknappen flyttas upp till höger, inga överlapp (kompass, Mapbox-logotyp/ⓘ) och vägsnäppning endast under körning (4.7 B). En privat adress tas bort ur designdokumentet nu och ur appens text i v0.5.
* **v1.6.2 (2026-11-29):** CI körs automatiskt bara på `master`; andra grenar för hand (2 Tech stack, Bygge).
* **v1.6.1 (2026-11-29):** Versionskoden sätts automatiskt i CI (1000 + körningsnummer) så att samma kod aldrig återanvänds (2 Tech stack, Bygge).
* **v1.6 (2026-11-29):** Nytt Reseläge (4.8) i v0.5: platser framåt utan rutt (motorvägar + större vägar), närmaste laddare, extra minuter, ankomst-SoC, sista nåbara laddare, gångavstånd via OpenStreetMap, tryck för vägledning och tillbaka på vägen; telefon + Android Auto; Mapbox Electronic Horizon med reserv.
* **v1.5.9 (2026-11-29):** Första-anslutningskontrollen börjar med 30 s passiv lyssning (`ATMA`, inga frågor till bilen) per protokollvariant; hörs trafik stannar appen och användaren väljer om läsfrågor ska skickas. `ATMA` + stopptecken tillåts bara i lyssningssteget. Ordval "läsfråga" i stället för "skriva" (4.3 B).
* **v1.5.8 (2026-11-29, bygget av v0.4):** Fiat 500e: två kodvarianter, community-koderna (29-bitars CAN, `DA44F1`, `22A0xx`) provas först, designens koder blir reserv (4.3 C). Vitlistan utökas med `ATH0`, `ATSP7`, `ATCP`, `ATFCSH`, `ATCRA` (endast profilens värden). All återanslutning kräver tryck, även efter avstängd bil. Första anslutningen är bara en kontroll som avslutas med ett tryck på *Starta livedata*. `:core:obd` delas i ren Kotlin + `:core:obd-ble` (4.3 B). Spärren blockerar även `22 F180`–`F19F` (VIN m.m.).
* **v1.5.6 (2026-11-29):** Fyra lås för bilkopplingen (se 4.3 B).
* **v1.5.7 (2026-11-29):** NOBIL-exporten körs månadsvis i stället för dagligen (4.4 C).
* **v1.5.5 (2026-11-29):** Enova live-status flyttas från v0.4 till v0.5. Testresa för NOBIL/laddare i v0.4: Malmö–Stockholm.
* **v1.5.4 (2026-11-26):** Adresssökning: beslut om tre åtgärder, Lantmäteriet som BYOK (se 4.7 C). Sökordning Photon → Lantmäteriet → Mapbox. Se v1.5.3 för övrigt.
* **v1.5.3 (2026-11-26):** Fler v0.3-fynd till v0.4: banderollfärg efter vägtyp (grön motorväg, blå allmän väg, gul avfartsruta), Auto-tema efter bilens dag/natt med växling under pågående rutt, samt bättre adresssökning efter en gårdsadress som inte hittades (reservkälla Mapbox, nål på kartan, utredning av Lantmäteriet).
* **v1.5.2 (2026-11-26):** Ytterligare v0.3-fynd till v0.4: kartan zoomade för långt ut under körning; ersätts med närmare, hastighetsstyrd zoom med 3D-lutning på telefon och i bil.
* **v1.5.1 (2026-11-26):** Fynd från v0.3-provkörning läggs i v0.4: vägnummer skrivs om före uppläsning (E6.01 lästes som "sjätte januari"), kort instruktionstext i banderollen ("3:e avfarten · Centrum") och egenritad rondellikon med verklig avfartsvinkel och avfartsnummer.
* **v1.5 (2026-11-26):** NOBIL-genomgång (API v3, rev. 2026-08-16): inga priser i API:t, live-status är en separat Enova-tjänst och villkoren förbjuder direktanrop från appar. Beslut: NOBIL via schemalagd GitHub-cache på grenen `data` (ny 4.4 C), `NAP_OCPI_API_KEY` utgår ur appen, prissteg 2 vilande tills priser exponeras, live-status beslutas efter granskning av Enovas villkor.
* **v1.4.4 (2026-11-26, bygget av v0.3):** SMHI-adressen byts till `snow1g/version/1` (gamla `pmp3g` avvecklad 2026-03-31). Tekniska detaljer från bygget: (1) OCM hämtas utan `operatorid`; "Endast valda" filtreras i appen, så byte av läge kräver ingen ny hämtning. Rutten förenklas och delas i bitar om ca 100 km så att varje anrop håller sig under 100 träffar. (2) Väderpåslag: kyla under 2 °C +10 % (upp till +15 % vid −10 °C), nederbörd +5 %, motvind > 10 m/s +5 %, max +25 %. (3) Utförsbacke: återvunnen energi = m·g·Δh·0,65 (multiplicerat, inte dividerat). (4) Laddkostnad räknas på batteri-kWh (inga laddförluster). (5) Laddare utan angiven effekt räknas som 50 kW. (6) Höjder (Open-Meteo) ligger i `:feature:charging`, eftersom planeraren behöver dem; `:feature:navigation` beror på `:feature:charging`.
* **v1.4.3 (2026-11-26):** NOBIL live-tillgänglighet flyttas till v0.4 (v0.3 använder OCM + egna priser).
* **v1.4.2 (2026-11-26):** v0.3-planerare: 16 kWh/100 km standard, ankomst ≥ 10 %, ladda till 80 %, stopp läggs till av användaren, Coldgate uppskattas från SMHI-temperatur.
* **v1.4.1 (2026-11-26):** Webbplats: flyttas från grenen `gh-pages` till `docs/` på `master` (en gren); nya sidor Hem, Färdplan/status, FAQ/support (engelska). Planerat i v0.3.
* **v1.4 (2026-11-26):** Kartteman (grön mörk + ljus, Auto/Mörk/Ljus), logoskärm i bilen (fri körning, logotyp + hastighetsmärke) samt val av röstmotor och röstspråk. Planerat i v0.3 tillsammans med testfynd (inga delversioner: endast 0.2, 0.3 osv.).
* **v1.3.1 (2026-11-26):** (Ingår i v0.2.) Distribution för test i bil: Googles Android Auto visar bara mallappar installerade från Google Play. Testversioner distribueras därför via Play Console (intern testning) som signerad release-AAB byggd i CI (uppladdningsnyckel i GitHub Secrets). Appen förblir fri från Google Play Services. Publik distribution (Play/F-Droid/AARE) beslutas före v1.0.
* **v1.3 (2026-11-25):** v0.2-omfång för Android Auto fastställt (D12): standardmallar för karta/turn-by-turn, sök, snabbdestinationer och ruttförhandsvisning, synk telefon ↔ bil. Test direkt i bilen.
* **v1.2 (2026-11-25):** Godkänt undantag för Mapbox play-services-cronet. v0.1-omfång utökat (favoriter, senaste, hastighet/gräns, filvägledning), UI-tema (LyzLarm), engelskt UI, CI via GitHub Actions. Ny versionsplan: GPS-navigering först (v0.1 telefon, v0.2 Android Auto, v0.3 laddstopp med manuell SoC), OBD i v0.4 och live-planering i v0.5. Dependency Injection fastställd till Hilt. Coldgate-tröskel fastställd till 15 °C (ny profilegenskap `coldgateThresholdCelsius`; `optimalBatteryTempCelsius` = 20 °C används endast för Dashboard-indikatorn). Namnbyte OpenEV Nav → ajNav. Felkodsläsning (DTC) och fordonsdiagnostik borttagen ur scope (`DtcScanner`, `DtcRecord`, `dtc_descriptions.json`, Diagnostik-fliken, DTC-/12V-notiser). OBD begränsat till minimal vitlista: endast data för laddning, förbrukning och navigering (inga `03`/`07`/`19`/`09`/`ATRV`). En utvecklarkonsol för att verifiera nya PID:ar kan övervägas senare.
* **v1.1:** Ursprunglig version.
