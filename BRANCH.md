# hud-camera-zoom

Two HUD changes on top of next-experimental, for MotoEye riders to try before
they go into the next build. Only the HUD app changes; the phone app can stay
on 0.28.0 or the 0.29.0 beta.

## Worked on

- **Helmet HUD, camera zoom:** on the camera screens a single click UP zooms in and DOWN zooms out (1x, 1.5x, 2x, 3x, 4x), gliding from one step to the next. Holding is still the MotoEye's volume, and a double click still your own action. The zoom shows bottom-left, and each camera keeps its own over a restart. It uses the camera's own zoom where it has one and enlarges the picture for the rest.
- **Helmet HUD, camera setup moved to OK:** UP for the next camera and DOWN to rotate the picture are now behind OK. Press OK on a camera screen, set the camera, press OK again. A line on screen says so while it is on.
- **Helmet HUD, auto start waits for the remote and Wi-Fi:** the app now opens itself only once the MotoEye remote and Wi-Fi are both connected, so the MotoEye no longer jumps back to its own screen over it and the hotspot is joined first. No new setting. It learns your remote from the first key you press in the app. With the remote left off it opens after 2 minutes on Wi-Fi alone; with no Wi-Fi for 10 minutes it stays closed.

## Please test

- **MotoEye riders (Remy):** on the camera screen press UP a few times: does the picture zoom in, and DOWN zoom back out? Does it glide smoothly from step to step, or stutter? Is it sharp enough at 2x and 3x to be useful, or only bigger? A photo at 1x and at 3x helps.
- **MotoEye riders:** press OK, then UP and DOWN: do the next camera and the rotation still work, and does OK bring zoom back? Does the zoom stay after you switch the HUD off and on?
- **MotoEye riders who record:** with the picture zoomed, does a DVR clip still start, record and stop as before?
- **MotoEye riders with auto start on:** open the app by hand once and press a key on the remote. Then switch the HUD off and on with the remote off: does the MotoEye stay on its own screen? Switch the remote on: does the app open 5 to 10 seconds later and stay in front?
- **MotoEye riders with auto start on:** start the HUD before the hotspot is on, then switch the hotspot on: does the app open by itself, and does the phone link come up faster than before? A diagnostics file from Service Mode after such a start lists each step.
