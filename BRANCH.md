# next-experimental

New features before they settle. Ride it only when you can cut the ride short.

## Worked on

- 0.29.1 (294), the Play beta, is cut from this branch: everything below is in it except the lines marked (new).
- Helmet HUD with a MotoEye: the camera screens no longer cut a DVR clip, and the live picture comes back by itself after the recording stops (checked by Josh).
- NOSFET control profiles now keep model-specific settings together. Light, speed alarm, and lock behavior stays the same.
- NOSFET Apex, Aero, Aeon and Xeno no longer show Lock/Unlock once the app identifies the wheel.
- NOSFET Xeno uses the wheel's settings command when you save a speed alarm.
- Veteran wheels with a plain name (LK13709): a NOSFET now shows as NOSFET, not LeaperKim, on the dashboard and in trip files, and every such wheel knows its cell count for the battery estimate.
- The NOSFET Page 8 settings parser now handles both frame lengths and keeps the alarm threshold and transport state the wheel reports.
- Tyre sensors: the cap scan listens at full speed while a wheel is connected. A Wicarlink cap went unheard for three whole rides: at steady pressure it speaks once every 200 seconds, for a blink, and the slower scan missed most of those. Uses a little more phone battery on a ride. Confirmed by Klaus: on a 63 minute ride the app heard 17 of the cap's 20 reports.
- Tyre sensors: Scan for sensors runs four minutes, not three, so it always holds one report of a cap that speaks every 200 seconds.
- Tyre sensors: in Service Mode the cap scan says each minute how many adverts and which caps the phone heard, and listens without its filter every other two minutes (screen on only), to tell a quiet cap from a phone that is not listening.
- Tyre sensors: the cap scan restarts every 20 minutes. Android turns a scan that has run for half an hour down to low power, so a cap could go unheard on a long ride.
- Tyre sensors: the background scan also listens for a paired cap by its family, not only its address. Service Mode notes screen on and off, since Android listens less with the screen off.
- Tyre temperature: a new dashboard tile and voice item, read from your paired cap.
- Bluetooth manager: a cap is named as in Tyre pressure (Wicarlink 318EAB), not by an address tail every Wicarlink cap shares, and a wheel shows its model before the protocol (InMotion V6 · InMotion V11+).
- Tyre sensors: each cap's last reading is kept when the app closes, so pressure, temperature and battery show (and the voice reports them) at once after a restart, for up to an hour.
- Tyre sensors: Service Mode now records when the cap scan starts, stops or fails, and where it stands the moment Service Mode turns on, to find why a cap reading can take minutes to appear or freeze on a ride.
- Tyre sensors: the "BR" valve caps (Pecham, SYTPMS) are found by Scan and show pressure, temperature and battery volts, like the Wicarlink and ZEEPIN caps. Untested with a real cap.
- iPhone: the BR caps and the cap battery work there too, and BR caps keep reading with the app in the background (Wicarlink and ZEEPIN caps only while it is open, as iOS needs a service to scan for behind the app).
- Tyre sensor battery: the cap row shows volts and a percent (2.88 V (100%)), and "Tire sensor battery" is a new dashboard tile, alarm metric, Studio and HUD item. The percent uses the same 100/75/50/25 steps as the ITPMS app, measured by Klaus on a lab power supply.
- Faster start: the first screen comes up sooner when you open the app (Flic buttons and the voice get ready just after it, not before).
- Garmin: on the black and white screens (Instinct 2, 2S, 2X, 3 Solar, Crossover, E, Descent G1) the dial shows speed, PWM and batteries again, and the horn and light buttons show their icons.
- Wear OS: the watch app is its own download from Play (the Play Store on the watch), no longer inside the phone app. Built with AGP 9 and Gradle 9.6; phone, watch and HUD behave the same.
- Languages: a review pass fixed grammar ("set your speed limits" in eight languages, spoken distances and temperature in Russian and Ukrainian), wrong meanings (Portuguese "wheel disconnected", Bulgarian watts, sleet), English left in Japanese, Danish, Indonesian and Greek, British spellings, and chip labels too long in Romanian and Bulgarian.
- Languages: a second review of the newer screens in every language (Bluetooth manager, tyre cap battery and temperature, ENGO, crews, watch). Fixed: the wheel called a bicycle in Czech, Bulgarian, Greek, Finnish, Romanian, Hungarian and Turkish; English left in Danish and Indonesian; chip labels too long; run-on sentences in Slovak, Greek and Ukrainian; British "Torch"; the iPhone Garmin permission prompt in the formal "you" like the rest.
- Amazfit: the watch app is in the Zepp app's store for the round Zepp OS 4 and 5 watches and the square Bip 6 and Active 2 Square; the README and setup guide say how to install it.
- Amazfit Bip 6 and Active 2 Square: the watch app now runs on the square watches too, the dial centred on the screen. The Cheetah 2 Ultra was built under the wrong watch ids and never reached the store; it and the Balance 2 XT are fixed too. All four are in the store now.
- Amazfit: the speed unit (km/h, mph) and the battery values ("26%", "100%") no longer run into the arc: they move inward, or get a little smaller, as on Garmin and Wear OS.
- Watches: a Clock switch in Settings, Watch (off by default) shows the time on the dial, in the watch's own 12 or 24 hour format: between the arc and the speed on round watches, in the top-right corner on square ones (Bip 6, Active 2 Square, Venu Sq). Not on the Instinct, whose lens window covers that space.
- Watches (new): each watch app tells the phone whether its dial can show the clock, and Settings, Watch says "Not available on <watch>" under the Clock switch for a paired Instinct.
- Amazfit 0.1.4 (Zepp store): carries the Clock, which the store's 0.1.3 lacked. In Zepp's review.
- Play rating: on a Play install, after ten rides of 1 km or more and no recent crash, Google's rating card may show once, when a ride ends and the app is open.
- iPhone: tapping an eucplanet.ried.no share or route link opens the app directly, as on Android.
- iPhone: EUC Planet in the share sheet: share a place from Maps, Google Maps or a web page, open EUC Planet, and the route builder has it, as Share does on Android.
- Both phones: shared Apple Maps and OpenStreetMap links land on the right place (an OpenStreetMap link went to the wrong spot).
- iPhone: opened with no storage left, it says so and waits for room instead of showing empty lists, as Android does.
- Both phones: one navigation for both apps, and one layer over every screen (the turn cue, Service mode's overlay, notices and the voice line) and one Legal Mode Lockdown. On the iPhone a screen you leave for Settings is still there when you come back (the Studio keeps its replay, the trip list its selection), and Back after a charge alert or the crew pass returns where you were.
- iPhone: on 0.27.0 with the review's fixes as Android: Stop All finishes the trip, the Amazfit buzz waits only while the watch app is open (no burst of old buzzes), the Apple Watch light button gives way to auto-lights as the dashboard's does, and a GPX file too big to plan with is refused instead of freezing the app.
- iPhone: an Apple Watch app laid out as the Wear OS one: the speed gauge with its colour band, PWM bar, the wheel, phone and watch batteries, horn and light on the dial, the details page, the turn arrow while navigating, in the phone's theme colours, and the alarms' buzz on the wrist. Now in TestFlight: it installs on your watch with the iPhone app. The Clock switch is not needed there, since the Apple Watch shows the time in its corner.
- iPhone: Settings, Watch is there now, as on Android: the paired Apple Watch or Amazfit with its Live state, update rate, batteries, speed unit and buttons. Rows the Apple Watch does not use (auto-stop, clock) are marked APPLE WATCH.
- iPhone: the Amazfit watch app works with the iPhone too (through the Zepp app), as on Android. Not tried with a real watch on an iPhone yet.
- Both phones: the watch apps get their data from one shared piece of code (Wear OS on Android, Apple Watch on the iPhone).
- iPhone: an alarm's vibration lasts the length you set (100 ms to 2 s), as on Android, instead of one fixed buzz.
- iPhone: dark and tinted home screen icons, and a clean redraw of the icon (it had green specks).
- iPhone: a review round: Service mode and the theme editor stay off under Legal Mode Lockdown; saving a GPX says "Route saved" only once you pick a folder; the voice preview plays at your voice volume; a new alarm's default voice text is in the voice's language; the lock screen ride card comes back when you open the app if iOS refused it in the background, and a stale one from a force quit goes away; the wheel reconnects in the background between scan windows; Export all no longer runs out of memory with many trips; fixes for the Studio camera, export and offline downloads.
- iPhone: picture-in-picture: with PIP mode on (Settings, General), leaving the app floats the same Simple or Dashboard window as Android.
- Both phones: the picture-in-picture window shows the Trip meter and Odometer tiles (they read "--" under a raw name before).
- iPhone: a replay export renders in the background as on Android, faster, instead of playing on screen.
- Bluetooth manager (top of Settings, Advanced, or hold the dashboard Bluetooth icon): every wheel, tyre cap and Flic button the app knows, with its details and Forget. A remembered wheel can be set to a protocol by hand when the app picks the wrong one.
- iPhone: Garmin watches: Settings, Watch has Choose Garmin watch, which opens Garmin Connect to pick it. Same dial data, buttons and alarm buzz as on Android. Not tried with a real Garmin on an iPhone yet.
- Both phones: deleting a trip, backing up an edited trip, the ride notification's text, the Amazfit watch link's requests and the "Needs attention" rules now run from one shared copy of the code. Nothing should look different; on Android the trip being recorded can no longer be deleted, as on the iPhone.
- iPhone: an upload that keeps failing (backup folder, Dropbox, leaderboard) retries twice an hour after about an hour and a half, as on Android; the leaderboard kept retrying every 5 minutes.
- iPhone: the Bluetooth manager and the dashboard icon's hold menu work there too; the in range mark comes from the iPhone's own scan while the screen is open.
- Holding the dashboard Bluetooth icon shows a menu: Disconnect or Connect to wheel (and the last wheel), Auto-connect on start, and the Bluetooth manager.
- iPhone: Music control pauses your music when you slow down and resumes it when you speed up, as on Android (media volume by speed stays Android only).
- iPhone: the same rating rule for an App Store install (never on TestFlight), with Apple's card.
- Apple Watch: the two dial buttons follow Settings, Watch, Touch buttons (tap and hold), as on Wear OS. Horn and light stay the default. A button with only a hold action says "Long press for ..." when tapped.
- Watches: the button lists offer only what the phone can do (no volume keys or Start music on the iPhone). On Wear OS a button set to Listen shows a microphone; before, it vanished.
- iPhone: Settings, Advanced has the Garmin report rate again, and the Garmin link slows down while the watch is not answering, as on Android, so the watch catches up instead of falling further behind.
- iPhone: the welcome tour's last page names the Apple Watch and Garmin instead of saying watches are not on iPhone, and the Listen hint mentions your watch.
- iPhone (TestFlight): the same app from shared code: dashboard, alarms, voice reports and commands, settings, themes, trips and trip tools, leaderboards and crew pass, Dropbox and the backup folder, navigation with offline areas, the Overlay Studio, motor sound, the MotoEye HUD, ENGO glasses, the radar, TPMS caps, GPS sensors, Flic buttons and home screen widgets, in all 31 languages.
- iPhone: left out because iOS does not allow it: volume keys, starting or skipping music, the Phone HUD window over other apps, sending the HUD its app, the watches. It never had Android Auto.
- iPhone: reconnects, records, speaks and beeps with the phone locked, and uploads when iOS gives it time. ENGO glasses are not tried with real glasses on an iPhone yet.
- iPhone: built with Xcode 27 (iOS 27 SDK), which needs the scene start-up: the app no longer closes at launch with it.
- iPhone: the same crash fixes as Android (storage, settings, resets, ENGO on a slow link), and the same crew pass screen.
- iPhone: the same optimization round as Android (dashboard pacing, live trip screen, parked GPS, engine pops, the settings reset notice), and the welcome clip as a video.
- Android: QR codes, GPX files and live group encryption use the same code as the iPhone.
- iPhone: with Service mode on, a shake opens the debug overlay (volume-up on Android).
- iPhone: the QR scanner square keeps Android's size in landscape.
- iPhone: the leaderboard picture and the map marker photo use Android's circular pinch-and-drag crop (the picture was square before).
- iPhone: a wheel that connects but sends nothing for 15 s is let go with the same notice as Android, so you can power-cycle it.
- iPhone: screens turn to landscape where your rotate settings allow (trip details split, navigator), a Listen action for Shortcuts, Siri and the Action button, offline areas keep downloading when iOS gives background time, and the preliminary wheel banner.
- iPhone: the Flic icon and the TRIP tile open their screens, a second stop no longer loses the first trip's upload, no "No backup" warning with a backup folder set, the triggered report resets the metrics when asked, alarm timeline labels show, About shows the licence and build.

## Please test

- **Bluetooth manager:** open it from Settings, Advanced: are your wheel, tyre caps and Flic buttons listed with the right names? Hold the dashboard Bluetooth icon: do the menu items do what they say?
- **NOSFET Apex, Aero, Aeon or Xeno:** connect, wait for the wheel name, and check that Lock/Unlock is hidden. Say which model connected.
- **NOSFET Xeno:** while stopped, save a speed alarm and reconnect to check that the wheel reports the new value. Restore your original setting afterward.
- **Tyre cap owners:** close and reopen the app: is the last reading there straight away? Does the wheel still connect and update as before on a ride?
- **Tyre cap owners:** add the Tire temperature tile and voice item: do they match the cap's own app?
- **BR / SYTPMS tyre cap owners:** Settings, Tyre pressure, Scan: is the cap found, and do pressure, temperature and battery match its own app? Wicarlink and ZEEPIN owners: does yours still work as before?
- **Apple Watch:** in Settings, Watch, set button 1 to Voice report and button 2 to a hold action: does the watch show the new icons, and do tap and hold do what you set? Say the watch.
- **Garmin with an iPhone:** Settings, Watch, Choose Garmin watch, pick it in Garmin Connect, then open EUC Planet on the watch with a wheel connected: does the dial show your wheel, and do horn and light work? Say the watch.
- **BR cap with an iPhone:** pair it, lock the phone and ride a few minutes: does the pressure keep moving? Does the cap row show volts with a percent?
- **BR and ZEEPIN cap owners:** does the battery percent on the cap row match the cap's own app? Say the app and both numbers.
- **Opening the app:** swipe it away, then open it: does it come up faster than before? Is anything missing right after start (Flic presses, the first voice report, the wheel reconnecting)?
- **Watch settings after updating:** before you update, note your Settings, Watch choices (batteries, clock, buttons, update rate); after the update, are they all the same, and does the watch dial follow them? Say any that changed.
- **Clock on the watch (Garmin, Amazfit, Wear OS):** turn on Settings, Watch, Clock: does the time show on the dial without touching the arc or the speed, and match the watch's 12 or 24 hour setting? Say the watch.
- **Garmin Instinct 2, 3 Solar, Crossover, E or Descent G1:** open EUC Planet with a wheel connected: do you see the speed, PWM and batteries, and do horn and light work?
- **Wear OS watch:** open the Play Store on the watch: is EUC Planet offered or updated to the same version as the phone? Say the watch.
- **Round trip:** plan Home, a stop, back Home with Bike or Car and start at home: does it guide you out and back, and say Arrived only at the end?
- **Renamed trip (both phones):** with a backup folder or Dropbox set, rename a trip: does it show backing up, then backed up, within a minute?
- **Stop right after a ride:** stop a recording and Delete it within 15 s: is it kept out of your backup folder and Dropbox?
- **Your language, Bluetooth manager and tyre cap screens:** do the labels read naturally and fit? Say any line that sounds off.
- **Your language (Russian, Ukrainian, Japanese, Portuguese, Bulgarian, Indonesian, Greek):** do the voice reports and the dashboard labels read naturally now? Say any line that still sounds off.
- **Amazfit from the Zepp store:** on a round Amazfit (Zepp OS 4 or 5), install EUC Planet from the store in the Zepp app: does the dial show your wheel and fit your screen? Say the watch.
- **Ride code now shared with the iPhone:** connect, record a trip, use voice reports, a group ride and offline maps as usual. Anything different from 0.26.0 (a dropped connection, a trip with missing rows or distance, a voice report that repeats or stays silent) is a bug: say the wheel and what happened.
- **Apple Watch:** with EUC Planet open on the iPhone and a wheel connected, open EUC Planet on the watch: does the dial show your wheel, and do horn and light work? Say the watch.
- **iPhone Settings, Watch:** with the Apple Watch or Amazfit app open, does the watch show under Devices as Live, and does changing the update rate or speed unit change the dial?
- **Amazfit with an iPhone:** with EUC Planet open and a wheel connected, open EUC Planet on the watch: does the dial show your wheel, and do horn and light work? Say the watch.
- **Amazfit with Android:** does the dial still show your wheel as before?
- **Wear OS watch:** connect a wheel: does the dial show speed, battery and PWM as before? Do horn, light and your stem buttons still work?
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
- **Amazfit Cheetah 2 Ultra, Balance 2 XT, Bip 6 or Active 2 Square:** install it from the Zepp app's store, then: does the dial fit your screen, and do horn and light work? Say the watch.
- **Amazfit:** at speed and with all three batteries shown, are the unit and the battery values clear of the arc? Say the watch.
- **Full-screen trip map:** turn the phone sideways: does the map reach the edge on the camera side?
- **"Settings were reset":** if you ever see it, tell us what happened before. Is the text right in your language?
- **Any wheel:** anything acting differently from 0.25.1 is a bug.

## Reporting back

Open an issue with your wheel model and firmware. A Service Mode log beats a
description; if it crashed, Share crash log on the About screen.
