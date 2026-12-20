# hud-camera-zoom

One HUD change on top of next-experimental, for MotoEye riders to try before
it goes into the next build. Only the HUD app changes; the phone app can stay
on 0.28.0 or the 0.29.0 beta.

## Worked on

- **Helmet HUD, camera zoom:** on the camera screens a single click UP zooms in and DOWN zooms out (1x, 1.5x, 2x, 3x, 4x), gliding from one step to the next. Holding is still the MotoEye's volume, and a double click still your own action. The zoom shows bottom-left, and each camera keeps its own over a restart. It uses the camera's own zoom where it has one and enlarges the picture for the rest.
- **Helmet HUD, camera setup moved to OK:** UP for the next camera and DOWN to rotate the picture are now behind OK. Press OK on a camera screen, set the camera, press OK again. A line on screen says so while it is on.

## Please test

- **MotoEye riders (Remy):** on the camera screen press UP a few times: does the picture zoom in, and DOWN zoom back out? Does it glide smoothly from step to step, or stutter? Is it sharp enough at 2x and 3x to be useful, or only bigger? A photo at 1x and at 3x helps.
- **MotoEye riders:** press OK, then UP and DOWN: do the next camera and the rotation still work, and does OK bring zoom back? Does the zoom stay after you switch the HUD off and on?
- **MotoEye riders who record:** with the picture zoomed, does a DVR clip still start, record and stop as before?
