# next-version

The next release, settling. Features arrive here once they have been ridden on
next-experimental and stopped changing shape. Settings stay where they are put
and a build here is meant to get you home.

This is what the Play beta is cut from. If you want to help without gambling a
ride, this is the branch.

## Worked on

- 0.26.1 (290) beta: 0.26.0 plus the trip summary fix below, the candidate for Production.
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

- **Roundabouts:** navigate through one: does it say "Take exit N at the roundabout" with the arrow your way, and no extra "Continue" after it?
- **Round trip:** plan Home, a stop, back Home with Bike or Car and start at home: does it guide you out and back, and say Arrived only at the end?
- **Stop right after a ride:** stop a recording and Delete it within 15 s: is it kept out of your backup folder and Dropbox?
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
- **Dark theme, phone in light mode:** are the clock and battery at the top visible?
- **Any wheel:** anything acting differently from 0.25.1 is a bug.

## Reporting back

Open an issue with your wheel model and firmware. A Service Mode log beats a
description; if it crashed, Share crash log on the About screen.
