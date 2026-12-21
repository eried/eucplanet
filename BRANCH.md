# next-version

The next release, settling. Features arrive here once they have been ridden on
next-experimental and stopped changing shape. Settings stay where they are put
and a build here is meant to get you home.

This is what the Play beta is cut from. If you want to help without gambling a
ride, this is the branch.

## Worked on

- 0.29.1 (294) beta: the lines marked 0.29.1 and 0.29.0. The rest came with 0.28.0 or before.
- Languages (0.29.1): a second review of the newer screens in every language (Bluetooth manager, tyre caps, ENGO, crews, watch). The wheel is no longer called a bicycle in Czech, Bulgarian, Greek, Finnish, Romanian, Hungarian and Turkish; no English left in Danish and Indonesian; shorter chip labels; clearer sentences in Slovak, Greek and Ukrainian.
- Wear OS (0.29.1): a watch button set to Listen shows a microphone; before, it vanished. The button lists offer only what the phone can do.
- iPhone (0.29.1, TestFlight): the Apple Watch buttons follow Settings, Watch (tap and hold), the Garmin report rate is back in Advanced, and the welcome tour names the Apple Watch and Garmin.
- Tyre sensors (0.29.0): a cap keeps reporting during a ride. The scan listens at full speed while a wheel is connected and restarts every 20 minutes. A Wicarlink cap at steady pressure reports every 3 minutes 20 seconds; on Klaus's 63 minute ride the app heard 17 of its 20 reports. Uses a little more phone battery on a ride.
- Tyre sensors (0.29.0): each cap's last reading is kept when the app closes, so it shows (and the voice reports it) at once after a restart, for up to an hour. Scan for sensors runs four minutes, not three.
- Tyre temperature (0.29.0): a new dashboard tile and voice item, read from your paired cap.
- Bluetooth manager (0.29.0), at the top of Settings, Advanced: every wheel, tyre cap and Flic button the app knows, with its details and Forget. A remembered wheel can be set to a protocol by hand when the app picks the wrong one.
- Dashboard Bluetooth icon (0.29.0): holding it shows a menu: Disconnect or Connect to wheel (and the last wheel), Auto-connect on start, and the Bluetooth manager.
- NOSFET (0.29.0): Apex, Aero, Aeon and Xeno no longer show Lock/Unlock once the app identifies the wheel. The Xeno uses the wheel's settings command when you save a speed alarm. The Page 8 settings readback handles both frame lengths.
- Service Mode (0.29.0): records the tyre cap scan's life: start, stop, failures, screen on and off, and each minute how many adverts and which caps the phone heard.
- Watch settings (0.29.0): stored in a new shape. Your choices carry over.
- Both phones (0.29.0): deleting a trip, backing up an edited trip, the ride notification's text, the Amazfit watch link's requests and the "Needs attention" rules run from one shared copy of the code. Nothing should look different; on Android the trip being recorded can no longer be deleted.
- iPhone (0.29.0, TestFlight): Garmin watches (Settings, Watch, Choose Garmin watch), the Bluetooth manager and the hold menu, and BR caps keep reading with the app in the background.
- Tyre sensors (0.28.0): the "BR" valve caps (Pecham, SYTPMS) are found by Scan and show pressure, temperature and battery volts, like the Wicarlink and ZEEPIN caps. Untested with a real BR cap.
- Tyre sensor battery (0.28.0): the cap row shows volts and a percent (2.88 V (100%)), and "Tire battery" is a new dashboard tile, alarm metric, Studio and HUD item. The percent uses the same 100/75/50/25 steps as the ITPMS app, measured by Klaus on a lab power supply.
- Helmet HUD with a MotoEye: the camera screens no longer cut a DVR clip, and the live picture comes back by itself after the recording stops (checked by Josh).
- Faster start (0.28.0): the first screen comes up sooner (Flic buttons and the voice get ready just after it, not before).
- Watches (0.28.0): a Clock switch in Settings, Watch (off by default) shows the time on the dial, in the watch's own 12 or 24 hour format. Not on the Instinct, whose lens window covers that space.
- Amazfit 0.1.4 (Zepp store): carries the Clock, which the store's 0.1.3 lacked. In Zepp's review.
- Veteran wheels with a plain name (LK13709): a NOSFET now shows as NOSFET, not LeaperKim, on the dashboard and in trip files, and every such wheel knows its cell count for the battery estimate.
- Watches (0.28.0): PWM shows its % on Amazfit and Garmin, as on Wear OS; on Garmin the PWM number stays clear of the battery icons. On Amazfit the speed unit and the battery values stay inside the arc.
- Amazfit (0.28.0): the square Bip 6 and Active 2 Square run the watch app, dial centred; the Cheetah 2 Ultra and Balance 2 XT ids are fixed.
- Garmin: on the black and white screens (Instinct 2, 2S, 2X, 3 Solar, Crossover, E, Descent G1) the dial shows speed, PWM and batteries again, and the horn and light buttons show their icons (after 0.27.0).
- Wear OS: the watch app is its own download from Play (the Play Store on the watch), no longer inside the phone app. Built with AGP 9 and Gradle 9.6; phone, watch and HUD behave the same.
- Wear OS details page: long names like "Drehmoment" stay on one line; torque sits in the middle row, PWM below temperature.
- Watches: the speed unit (km/h, mph, km/t) no longer runs into the arc on small dials or at three-digit speeds: it slides left, or the number gets a little smaller (Garmin and Wear OS). On the Instinct a three-digit speed stays clear of the top-right window.
- Languages: a review pass fixed grammar ("set your speed limits" in eight languages, spoken distances and temperature in Russian and Ukrainian), wrong meanings (Portuguese "wheel disconnected", Bulgarian watts, sleet), English left in Japanese, Danish, Indonesian and Greek, British spellings, and chip labels too long in Romanian and Bulgarian.
- Text that was cut off or broke mid-word now fits: the Disconnected status (Hungarian, Dutch, Russian, Turkish, Ukrainian), the trip recording settings, the Units and dashboard view choices. A watch set to Norwegian bokmal shows Norwegian, not English.
- Clearer words in Settings: Units third button reads Mezcla / Misto (Spanish, Portuguese), Horn mode Mi sonido / Meu som, "When not understood" has a real "nothing" choice in every language (Spanish Nada), and Off reads Apagado, Spento, Kapalı. Labels that broke mid-word in Finnish, Ukrainian, Turkish, Japanese, Greek and Bulgarian are shorter.
- Amazfit: the watch app is in the Zepp app's store for the Balance and T-Rex 3; the README and setup guide say how to install it. Version 0.1.2, for the other round Zepp OS 4 and 5 watches, is in Zepp's review.
- Play rating: on a Play install, after ten rides of 1 km or more and no recent crash, Google's rating card may show once, when a ride ends and the app is open.
- Both phones: shared Apple Maps and OpenStreetMap links land on the right place (an OpenStreetMap link went to the wrong spot).
- Both phones: one navigation for both apps, and one layer over every screen (the turn cue, Service mode's overlay, notices and the voice line) and one Legal Mode Lockdown. On the iPhone a screen you leave for Settings is still there when you come back (the Studio keeps its replay, the trip list its selection), and Back after a charge alert or the crew pass returns where you were.
- Both phones: the watch apps get their data from one shared piece of code (Wear OS on Android, Apple Watch on the iPhone).
- Both phones: the picture-in-picture window shows the Trip meter and Odometer tiles (they read "--" under a raw name before).
- Android: QR codes, GPX files and live group encryption use the same code as the iPhone.
- iPhone (TestFlight, from this code): the same app from shared code as Android, with an Apple Watch app (not in TestFlight yet) and the Amazfit watch through the Zepp app. Riding, trips, alarms, voice, navigation and the watch dials now run on code both phones share.
- Review fixes (after 0.26.1): no crash switching the weather forecast to the destination; Back closes the weather panel and steps the welcome tour back; a P6 or Ninebot Z no longer freezes on the Veteran decoder; alarms keep firing if the phone's clock steps back; other apps can no longer send wheel commands through the Amazfit link; a trip discarded right after Stop never reaches a backup, Stop All saves the trip, and a Bluetooth drop no longer loses the GPS kilometres; a round trip no longer arrives at its start; leaving picture-in-picture returns to the screen you were on.
- More review fixes (after 0.26.1): the light from a watch, the HUD or Garmin is no longer switched back by auto-lights; alarms buzz a Garmin; no burst of Amazfit buzzes; HUD presses made without a link are dropped; roundabouts say which exit; no "continue" cue in front of the real turn; an address shared to the app is searched, not pinned; big GPX files load without freezing; alarm restores and settings toggles cannot be half done or undone; voice retries if it fails to start; engine previews play one at a time; the KingSong limit tile and Begode current no longer flip.
- Crash fixes: full phone storage ends the recording with a warning, damaged settings start from defaults, background starts keep the wheel link.
- Full phone: opening the app no longer wipes alarms and wheel profiles, and saving a setting or an alarm no longer closes the app. It says the storage is full and reopens by itself once there is room.
- Damaged settings file: the app says the settings were reset and points to Backups.
- Crew pass: plain approval screen that shows who is asking and for what access.
- Smaller crash fixes: KingSong speed setting, a damaged saved wheel address, chart and Battery Reset, long group rides with the map closed.
- Resets: Reset metrics, the trip meter Reset and radar Disconnect can no longer close the app or be undone by an update in progress.
- ENGO: the glasses should no longer fall behind or freeze on a slow link.
- Lighter on the battery: half the dashboard drawing while riding, less work per wheel frame, no background upload checks when no backup or leaderboard is set up.
- Parked or charging: GPS slows down after two minutes, full rate at the first movement (Advanced, Parked GPS delay).
- Voice keeps speaking when the app is swiped away mid-ride.
- Helmet HUD: the custom overlay is sent when it changes, not in every frame.
- Backups: a folder with many trips is checked much faster. The background check runs every six hours.
- Engine pops: letting off sharply gives one pop on every wheel, a little louder on the V8, V-twin, inline-4, V12 and small dirt bike. A preview no longer silences the engine sound of a connected wheel.
- Engine list: some recorded engines are gone; a rider who had one gets the closest engine.
- No more silent work when Android starts the app in the background: no map warm-up, no watch app opening by itself.
- Fixes: alarm tone after a disconnect, navigation after Stop, a leaderboard rename undone by an upload, a quick reconnect dropped, P6 and V6 lock right after connecting, chart axis labels.
- The newest strings (storage full, crew pass, offline updates) reread in every language.
- Amazfit 0.1.1: more round watches (Balance 2 and 3, T-Rex 3 Pro, Active 2 round, Cheetah 2 and more), and the Scandinavian mil shows the right distance.
- A little smaller to download (phone, watch and HUD apps). The full-screen trip map follows the Android 15 rules for the camera notch.
- Trip summary: a trip started before the wheel connected no longer shows empty battery, PWM and current tiles, and Begode trips show their real max current.
- Status bar: with a dark theme on a phone in light mode (or the other way round), the clock and icons show again (after 0.26.1).

## Please test

- **Your language (0.29.1):** open the Bluetooth manager, the tyre cap screens and Settings, Watch: do the labels read naturally and fit? Say any line that sounds off.
- **Wear OS watch (0.29.1):** in Settings, Watch, set a button to Listen: does the watch show a microphone, and does a tap start listening on the phone? Say the watch.
- **Tyre cap owners (0.29.0):** ride 20 minutes with the wheel connected: do pressure and temperature keep updating every few minutes? A Wicarlink cap reports every 3 minutes 20 seconds. If the reading freezes, ride with Service Mode on and send the file.
- **Tyre cap owners (0.29.0):** close and reopen the app: is the last reading there straight away? Add the Tire temperature tile and voice item: do they match the cap's own app?
- **Bluetooth manager (0.29.0):** open it from Settings, Advanced: are your wheel, tyre caps and Flic buttons listed with the right names? Hold the dashboard Bluetooth icon: do the menu items do what they say?
- **NOSFET Apex, Aero, Aeon or Xeno (0.29.0):** connect, wait for the wheel name, and check that Lock/Unlock is hidden. Say which model connected.
- **NOSFET Xeno (0.29.0):** while stopped, save a speed alarm and reconnect to check that the wheel reports the new value. Restore your original setting afterward.
- **Watch settings after updating (0.29.0):** before you update, note your Settings, Watch choices (batteries, clock, buttons, update rate); after the update, are they all the same, and does the watch dial follow them? Say any that changed.
- **Renamed trip (0.29.0):** with a backup folder or Dropbox set, rename a trip: does it show backing up, then backed up, within a minute?
- **Tyre cap owners (BR / SYTPMS, Wicarlink, ZEEPIN):** Settings, Tyre pressure, Scan: is the cap found, and do pressure, temperature and battery percent match its own app? Say the app and both numbers.
- **Opening the app:** swipe it away, then open it: does it come up faster? Is anything missing right after start (Flic presses, the first voice report, the wheel reconnecting)?
- **Clock on the watch (Garmin, Amazfit, Wear OS):** turn on Settings, Watch, Clock: does the time show on the dial without touching the arc or the speed? Say the watch.
- **Amazfit Bip 6, Active 2 Square, Cheetah 2 Ultra or Balance 2 XT:** install it from the Zepp app's store: does the dial fit your screen? Say the watch.
- **Garmin Instinct 2, 3 Solar, Crossover, E or Descent G1:** open EUC Planet with a wheel connected: do you see the speed, PWM and batteries, and do horn and light work?
- **Wear OS watch:** open the Play Store on the watch: is EUC Planet offered or updated to the same version as the phone? Say the watch.
- **Norwegian Wear OS watch:** is the watch app in Norwegian now?
- **Spanish, Portuguese, Turkish, Japanese, Finnish:** Settings, Units, Horn and Voice: does every button read naturally, with no word split in two?
- **Wear OS details page, round watch:** swipe to the second page in your language: does every name fit on one line? Say the watch.
- **Small watch (Forerunner 55, Venu Sq, Instinct) or a long unit (Thai, Ukrainian):** at speed, is the unit clear of the arc? Say the watch.
- **Round trip:** plan Home, a stop, back Home with Bike or Car and start at home: does it guide you out and back, and say Arrived only at the end?
- **Stop right after a ride:** stop a recording and Delete it within 15 s: is it kept out of your backup folder and Dropbox?
- **Your language (Russian, Ukrainian, Japanese, Portuguese, Bulgarian, Indonesian, Greek):** do the voice reports and the dashboard labels read naturally now? Say any line that still sounds off.
- **Amazfit from the Zepp store:** on a Balance or T-Rex 3, install EUC Planet from the store in the Zepp app: does the dial show your wheel?
- **Ride code now shared with the iPhone:** connect, record a trip, use voice reports, a group ride and offline maps as usual. Anything different from 0.26.0 (a dropped connection, a trip with missing rows or distance, a voice report that repeats or stays silent) is a bug: say the wheel and what happened.
- **Amazfit with an iPhone:** with EUC Planet open and a wheel connected, open EUC Planet on the watch: does the dial show your wheel, and do horn and light work? Say the watch.
- **Amazfit with Android:** does the dial still show your wheel as before?
- **Moving between screens (both phones):** dashboard, trips, a trip, Settings and back, the Studio, the charging monitor, the navigator: does Back always land where you came from? Any screen that opens twice or blank? On the iPhone, swipe from the left edge as Back.
- **iPhone alarm vibration:** set an alarm's vibration to 2000 ms and trigger it with the app open, then locked: a long buzz, or several short ones locked?
- **iPhone reconnect, phone in the pocket:** ride, switch the wheel off for two minutes with the phone locked, switch it back on: does it reconnect without opening the app?
- **iPhone picture-in-picture:** set Settings, General, Picture-in-picture to Dashboard, connect, swipe home: does the window float and keep updating? (On Android, does it still look the same?)
- **Share a place to EUC Planet (iPhone and Android):** from Apple Maps, Google Maps or OpenStreetMap: does the route builder get the right spot and name? Say the app you shared from.
- **Phone nearly full:** does the app say "Phone storage is full" in your language, and carry on once you free space?
- **Engine pops:** decel on Standard or Backfire, let off sharply: one clean pop? Loud enough? Say the engine.
- **Crew pass:** scan a code from eucstats: does the screen read clearly in your language?
- **Reset metrics, trip meter Reset:** do the numbers go to zero and stay there?
- **Backups and leaderboards:** does a trip still upload by itself after a ride, with the app closed?
- **Dashboard:** does the speed dial still feel smooth? Any tile that lags behind?
- **Trip summary:** start a trip, then connect the wheel: do battery, PWM, max current and max power look right? Begode riders: is max current positive?
- **After a long stop or a charge:** does the trip record your position from the first metres?
- **Voice:** swipe the app away mid-ride: do alarms and announcements still speak?
- **Helmet HUD, custom overlay:** does it show, and follow a change of preset?
- **P6, V6:** tap Lock right after connecting.
- **Amazfit, not a T-Rex 3:** ask for the install QR, then: does the dial fit your screen? Say the watch.
- **Full-screen trip map:** turn the phone sideways: does the map reach the edge on the camera side?
- **"Settings were reset":** if you ever see it, tell us what happened before. Is the text right in your language?
- **Any wheel:** anything acting differently from 0.25.1 is a bug.
- **Roundabouts:** navigate through one: does it say "Take exit N at the roundabout" with the arrow your way, and no extra "Continue" after it?
- **Dark theme, phone in light mode:** are the clock and battery at the top visible?

## Reporting back

Open an issue with your wheel model and firmware. A Service Mode log beats a
description; if it crashed, Share crash log on the About screen.
