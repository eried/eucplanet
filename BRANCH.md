# hud-camera-zoom

Two HUD changes on top of next-experimental, for MotoEye riders to try before
they go into the next build. Only the HUD app changes; the phone app can stay
on 0.28.0 or the 0.29.0 beta.

## Worked on

- **Helmet HUD, camera zoom:** on the camera screens a single click UP zooms in and DOWN zooms out (1x, 1.5x, 2x, 3x, 4x), gliding from one step to the next. Holding is still the MotoEye's volume, and a double click still your own action. The zoom shows bottom-left, and each camera keeps its own over a restart. It uses the camera's own zoom where it has one and enlarges the picture for the rest.
- **Helmet HUD, camera setup moved to OK:** UP for the next camera and DOWN to rotate the picture are now behind OK. Press OK on a camera screen, set the camera, press OK again. A line on screen says so while it is on.
- **Helmet HUD, auto start waits for the remote and Wi-Fi:** the app now opens itself only once the MotoEye remote and Wi-Fi are both connected, so the MotoEye no longer jumps back to its own screen over it and the hotspot is joined first. No new setting. It learns your remote from the first key you press in the app. With the remote left off it opens after 2 minutes on Wi-Fi alone; with no Wi-Fi for 10 minutes it stays closed.
- **Helmet HUD, auto start comes back after the MotoEye's jump:** a first test showed the app opening before the remote was connected, and the MotoEye then jumping to its own screen. The app now comes back about 5 seconds after such a jump, up to 3 times, and only until you press a key on the remote or leave the app. The Service Mode log now lists the HUD's input devices, which shows whether a MotoEye reports its remote at all.

## Please test

- **MotoEye riders (Remy):** on the camera screen press UP a few times: does the picture zoom in, and DOWN zoom back out? Does it glide smoothly from step to step, or stutter? Is it sharp enough at 2x and 3x to be useful, or only bigger? A photo at 1x and at 3x helps.
- **MotoEye riders:** press OK, then UP and DOWN: do the next camera and the rotation still work, and does OK bring zoom back? Does the zoom stay after you switch the HUD off and on?
- **MotoEye riders who record:** with the picture zoomed, does a DVR clip still start, record and stop as before?
- **MotoEye riders with auto start on:** switch the HUD on with the remote off and let the app open. Then switch the remote on, once right away and once after a minute or more: does the app come back about 5 seconds after the MotoEye's own screen, and stay in front?
- **MotoEye riders with auto start on:** after such a start, please send a diagnostics file from Service Mode. It shows whether your HUD reports the remote, which decides if the app can wait for it before it opens.
- **MotoEye riders with auto start on:** the app now waits for the hotspot (confirmed). Does the phone link come up faster than before?
