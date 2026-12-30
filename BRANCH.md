# tpms-scan-restart

The 0.29.1 beta plus two tyre cap fixes, for riders whose cap goes quiet during
a ride. Install the phone APK; the watch and HUD apps are unchanged.

If Android refuses to install it over your EUC Planet, yours came from the Play
Store: make a backup first (Settings, Backups & Leaderboards), uninstall, then install this one
and restore.

## Worked on

- **Tyre caps, listening for the whole ride:** Android turns a Bluetooth scan down after 10 minutes, and the app restarted its scan only every 20, so for up to half of a ride it could miss most of a cap's reports. It now restarts every 8 minutes. This may not be the only reason a cap goes quiet with the phone in a pocket; the test below is to find out.
- **Voice, no more old tyre readings:** a Wicarlink cap reports every 3 minutes 20 seconds. When nothing arrives for 10 minutes the voice now leaves out tyre pressure, tyre temperature and tyre battery until the cap is heard again, instead of repeating the old number. The dashboard tiles and the alarms still keep the last reading for an hour. Other caps, which may speak only when the pressure changes, are announced as before.

## Please test

- **Wicarlink cap owners, two rides of 20 minutes or more:** Service Mode on, wheel connected, phone in the same pocket both times. Ride 1 with the screen on and EUC Planet open in front (screen facing outwards, no power button). Ride 2 with the screen off. Send the diagnostics file of each ride.
- **Wicarlink cap owners:** does the voice give a new pressure and temperature every few minutes, and leave them out when the cap is not heard for 10 minutes?
- **Owners of other caps (ZEEPIN, BR):** does the voice still report the tyre as before?
