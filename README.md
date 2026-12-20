# EUC Planet

[![Latest release](https://img.shields.io/github/v/release/eried/eucplanet)](https://github.com/eried/eucplanet/releases)
[![License: MIT](https://img.shields.io/github/license/eried/eucplanet)](LICENSE)
[![Google Play](https://img.shields.io/badge/Google_Play-EUC_Planet-3DDC84?logo=googleplay&logoColor=white)](https://play.google.com/store/apps/details?id=com.eried.eucplanet)
[![iPhone Beta](https://img.shields.io/badge/TestFlight-iPhone_beta-0D96F6?logo=apple&logoColor=white)](https://testflight.apple.com/join/8VrhGCrm)
[![Garmin Connect IQ](https://img.shields.io/badge/Connect_IQ-EUC_Planet-007CC3?logo=garmin&logoColor=white)](https://apps.garmin.com/apps/14c2d086-fcb5-4042-bd5b-034519d18a71)
[![Amazfit Zepp store](https://img.shields.io/badge/Zepp_store-EUC_Planet-FF6D00?logo=amazfit&logoColor=white)](docs/AMAZFIT_SETUP.md#install)
[![EUC Viewer](https://img.shields.io/badge/Web-EUC_Viewer-39d98a)](https://eucviewer.ried.no)
[![EUC Stats](https://img.shields.io/badge/Web-EUC_Stats-39d98a)](https://github.com/eried/eucstats)
[![Telegram](https://img.shields.io/badge/Telegram-EUCPlanetApp-26A5E4?logo=telegram&logoColor=white)](https://t.me/EUCPlanetApp)
[![Donate](https://img.shields.io/badge/Donate-PayPal-00457C?logo=paypal&logoColor=white)](https://www.paypal.com/donate/?hosted_button_id=AEB2RPZHNRTKG)
[![Downloads](https://img.shields.io/github/downloads/eried/eucplanet/total)](https://github.com/eried/eucplanet/releases)

Open-source app for electric unicycles: live telemetry, turn-by-turn navigation, an on-screen overlay for video recording, and many other integrations.

I like modern looking apps, quick development (not waiting years for a fix, everyone can contribute here) and I don't want to pay to just enjoy **MY** wheel. No ads, no in-app tracking, no monthly subscriptions, no upselling, no features behind a paywall, no telemetry phoned home.

<img width=200 src=https://eucplanet.ried.no/screenshots/dashboard.png /> <img width=200 src=https://eucplanet.ried.no/screenshots/navigator.png /> <img width=200 src=https://eucplanet.ried.no/screenshots/studio.png />

## Wheels

I only had Inmotion wheel, [before a V12](https://s.click.aliexpress.com/e/_c4XsBTJF) and now: V14. Everything else gets done thanks to other riders.

| Status | Wheels |
|---|---|
| **Verified** | InMotion V14 (50GB / 50S), P6 |
| **Rider-tested** | InMotion V6, V8S · LeaperKim Lynx S, Oryx · NOSFET Aeon · Begode/Gotway Mten3, EX30, E20, Master · KingSong KS-16X, KS-18XL |
| **In test** | InMotion X1 · Begode/Gotway Master Pro, T3, T4, RS, RS-HT, EX, EX.N, EX2, MSP, MSX, Hero, XWay, Mten4, Mten5, MCM5 · LeaperKim Sherman, Sherman S, Sherman Max, Patton, Lynx, Abrams · NOSFET Apex, Aero, Xeno · KingSong S22, S20, S19, S18, S16, KS-14/16/18, F18P, F22P |
| **Waiting to be tested** | InMotion V12 HS / HT / Pro, and the rest of the V1 family: V5, V8, V8F, V10, V10F, V10S, V10T, V10FT, L6, Lively, Glide 3 · Ninebot Z6, Z10, plus legacy One E / E+ / S2 / Mini (read-only) |
| **Experimental** | InMotion V9, V11, V13 |

- Help with **YOUR** wheel 👉 check [BLE capture guide](docs/BLE_CAPTURE_GUIDE.md)
- Connects but something looks wrong? 👉 check [in-app diagnostics guide](docs/DIAGNOSTICS_GUIDE.md)

## Download

### Android (Phone + Watch)

[Google Play](https://play.google.com/store/apps/details?id=com.eried.eucplanet) has a small symbolic price OR get it free from [releases](../../releases) OR build it:

```bash
./gradlew assembleDebug
adb install app/build/outputs/apk/debug/phone-debug.apk
```
*Needs Android 10 (API 29) or newer*

### iPhone

On an iPhone, the app is in beta: join it on [TestFlight](https://testflight.apple.com/join/8VrhGCrm)

*Needs iOS 15 or newer on an iPhone*

### Others

- **Garmin watch or Edge**: install the EUC Planet app straight from the [Connect IQ Store](https://apps.garmin.com/apps/14c2d086-fcb5-4042-bd5b-034519d18a71).
- **Amazfit watch**: open the store in the Zepp app on your phone and search for EUC Planet. Setup is in [docs/AMAZFIT_SETUP.md](docs/AMAZFIT_SETUP.md#install).
- Android based **external HUD**: [https://eucplanet.ried.no/hud/](https://eucplanet.ried.no/hud/)

## Acknowledgements

Thanks to the people that helped, also on the app (tap version number → **Thanks**):

| Who | For |
| --- | --- |
| [Gio (Wheel In Motion)](https://www.youtube.com/@RealWheelInMotion) | Promotion, suggestions and P6 testing |
| FlyboyEUC (Adam) | Mten3, E20 and EX30 testing |
| Soolek | KS-16X testing |
| Jonathan Wiesner | LeaperKim Lynx S testing |
| Felix K | LeaperKim Oryx testing |
| Bearkat713 | Motoeye E6 testing |
| [PhilDaintree](https://github.com/PhilDaintree) | KS-18XL testing and the BLE captures behind the KingSong lock and horn |
| [elektro-NIK](https://github.com/elektro-NIK) | Garmin watch testing across nine builds, with the logs that pinned the pacing bug |
| [jeronimo701](https://github.com/jeronimo701) | KingSong S22 report and patch that led to battery percent from voltage |
| [jforssblad](https://github.com/jforssblad) | NOSFET Aeon cell-voltage testing |
| [Dubardo](https://github.com/Dubardo) | Odometer-in-trip bug report |
| [Amoenus](https://github.com/Amoenus) | NOSFET Aeon alarm-speed mapping and headlight level readback, decoded from his own BLE captures and contributed with tests and protocol notes. The first code contributed from outside. |
| [Reimus](https://github.com/Reimus) | Sherman Max compatibility |
| [ZiraiMode](https://github.com/ZiraiMode) | The Wear OS map: tile streaming from the phone and the watch-side drawing, tested on a Galaxy Watch 5 Pro with a Lynx S |
| Klaus | InMotion V6 testing: tilt-back and the bigger watch layout, on a TicWatch 3 Pro and a Fenix 5S. TPMS research: a valve cap on a lab power supply, which confirmed the battery reading and gave us the percent steps its own app shows, and the ride logs that found why a cap went quiet during a ride |
| Ilya Shkolnik | Advice and help. Maintains DarknessBot. |
| [InMotion](https://inmotion-store.com/product/inmotion-v14/) | For making a great V14 |
| [WheelLog community](https://github.com/Wheellog/wheellog.android) | Open-source (GPLv3) reverse-engineering of the EUC BLE protocols, used as the reference for every wheel adapter (KingSong, Begode, Veteran, Ninebot, InMotion). No WheelLog code is reused. |
| [OpenStreetMap contributors](https://www.openstreetmap.org/copyright) | The map data under every layer in the app (ODbL) |
| [CyclOSM](https://www.cyclosm.org/) | Cycle and trail style, tiles served by OpenStreetMap France |
| [OpenTopoMap](https://opentopomap.org/) | Topographic style with contours (CC-BY-SA) |
| [Humanitarian OSM Team](https://www.hotosm.org/) | HOT style, tiles served by OpenStreetMap France |
| [Esri](https://www.esri.com/) | World Imagery satellite tiles (Esri, Maxar, Earthstar Geographics), the Light and Dark gray basemaps, and the road and place labels of Satellite hybrid |
| [Leaflet](https://leafletjs.com/) | The map component every in-app map is drawn with (BSD-2) |
| [FOSSGIS](https://www.fossgis.de/) | The public Valhalla and OSRM routing servers |
| [BRouter](https://brouter.de/) | Offline routing (MIT) |
| [Protomaps](https://protomaps.com/) | The OpenStreetMap build the offline maps come from |

