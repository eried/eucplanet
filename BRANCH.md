# fix/hud-dvr-cut

One HUD fix on top of the current release, for MotoEye riders to check
before it goes into the next build.

## Worked on

- **MotoEye DVR:** with the EUC Planet camera screen up, DVR clips stopped after a few seconds. The camera screen now leaves every camera alone while the MotoEye has one open, and the picture comes back when the recording stops. UP or DOWN still brings it back sooner, and that can stop a recording.

## Please test

- **MotoEye riders (Josh):** install the HUD app from this branch, open the camera screen, start a DVR clip: does it record to the end? After you stop it, does the picture come back by itself? If not, a photo of the grey line helps.
