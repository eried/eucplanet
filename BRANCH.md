# hud-camera-zoom

Two HUD changes on top of next-experimental, for MotoEye riders to try before
they go into the next build. Only the HUD app changes; the phone app can stay
on 0.28.0 or the 0.29.0 beta.

## Worked on

- **Helmet HUD, camera zoom:** on the camera screens a single click UP zooms in and DOWN zooms out (1x, 1.5x, 2x, 3x, 4x), gliding from one step to the next. Holding is still the MotoEye's volume, and a double click still your own action. The zoom shows bottom-left, and each camera keeps its own over a restart. It uses the camera's own zoom where it has one and enlarges the picture for the rest.
- **Helmet HUD, camera setup moved to OK:** UP for the next camera and DOWN to rotate the picture are now behind OK. Press OK on a camera screen, set the camera, press OK again. A line on screen says so while it is on.
- **Helmet HUD, auto start waits for the remote and Wi-Fi:** the app now opens itself only once the HUD is on Wi-Fi and its remote is connected, so the MotoEye no longer jumps back to its own screen over it and the hotspot is joined first. No new setting, and nothing to set up: a remote is recognised by itself (a Bluetooth or USB device with arrow keys), from the first start. A HUD with keys or touch of its own, or with no remote, is not kept waiting.
- **Helmet HUD, auto start, the limits:** with the remote left off the app opens after 2 minutes on Wi-Fi alone. If that happens on 3 starts in a row the remote is no longer waited for, until it shows up again. Without Wi-Fi the app stays closed and keeps looking, every 5 seconds for 10 minutes and once a minute after that, so a hotspot switched on late still opens it.
- **Helmet HUD, auto start comes back after the MotoEye's jump:** if the app did open before the remote and the MotoEye then jumps to its own screen, the app comes back about 5 seconds later, up to 3 times, and only until you press a key on the remote or leave the app. The Service Mode log lists the HUD's input devices and which one it takes for the remote.

## Please test

- **MotoEye riders (Remy):** on the camera screen press UP a few times: does the picture zoom in, and DOWN zoom back out? Does it glide smoothly from step to step, or stutter? Is it sharp enough at 2x and 3x to be useful, or only bigger? A photo at 1x and at 3x helps.
- **MotoEye riders:** press OK, then UP and DOWN: do the next camera and the rotation still work, and does OK bring zoom back? Does the zoom stay after you switch the HUD off and on?
- **MotoEye riders who record:** with the picture zoomed, does a DVR clip still start, record and stop as before?
- **MotoEye riders with auto start on:** switch the HUD on with the remote off: does the MotoEye stay on its own screen? Switch the remote on: does the app open 5 to 10 seconds later and stay in front? No key press in the app is needed before this any more.
- **MotoEye riders with auto start on:** leave the remote off for more than 2 minutes so the app opens without it, then switch the remote on: does the app come back about 5 seconds after the MotoEye's own screen?
- **MotoEye riders with auto start on:** after such a start, please send a diagnostics file from Service Mode. Its auto start lines show which device the app took for the remote.
- **Riders with another HUD, with or without a remote:** does the app still open by itself once the HUD is on Wi-Fi?
