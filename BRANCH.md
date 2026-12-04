# agp-9

next-experimental built with the new Android build tools (AGP 9). The app
itself should not change; the watch app now comes from Play as its own download
instead of riding inside the phone app.

## Worked on

- Build tools: AGP 9 and Gradle 9.6. Phone, watch and HUD apps are the same size and behave the same.
- Watch app on Play: its own download on the Wear OS track, version 0.26.0 (100289).
- Up to date with next-experimental (iPhone shared code included): the shared code builds with AGP 9's own multiplatform plugin. Phone, watch and HUD show a virtual wheel the same as before.

## Please test

- **Wear OS watch, joined the Play beta:** open Play Store on the watch: is EUC Planet 0.26.0 offered or updated? Say the watch.
- **Anything:** anything acting differently from next-experimental is a bug.

## Reporting back

Open an issue with your wheel model and firmware. A Service Mode log beats a
description; if it crashed, Share crash log on the About screen.
