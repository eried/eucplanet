# fix/hud-dvr-cut

One HUD fix on top of the current release, for MotoEye riders to check
before it goes into the next build.

## Worked on

- **MotoEye DVR:** with the EUC Planet camera screen up, DVR clips stopped after a few seconds. While a clip records, the camera screens now keep the picture off and UP or DOWN no longer bring it back; a short press of the camera button shows the MotoEye's own rear view.
- **MotoEye DVR, picture after the stop:** it came back only on UP, because the idle MotoEye keeps its cameras open. It now comes back by itself a few seconds after the stop hold, once the MotoEye's sound recording has also ended, so a clip the HUD did not see start is never cut.

## Please test

- **MotoEye riders (Josh):** on the camera screen, hold the camera button to record: does the clip run to the end? Hold again to stop: does the picture come back by itself within about 5 seconds, without UP? Then record a second clip: does it start and record normally? If the picture stays off, a photo of the grey line helps.
