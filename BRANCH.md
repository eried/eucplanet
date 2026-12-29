# crew-pass-return

next-experimental plus one change: a Crew pass asked for by a game or a site
goes back to the browser. Android only.

## Worked on

- Crew pass: opened from a link while EUC Planet was not running, leaving the pass (Done, Close, Not me, Back) returns to the browser, or the app that opened it, instead of the dashboard. With EUC Planet already open, nothing changes.

## Please test

- **Crew pass from a game or site:** close EUC Planet, ask for a pass in the browser, open the link and press Done: are you back in the browser, and does it see the pass?
- **From another app** (a QR scanner, a chat): open the pass link there and press Close or Back: are you back in that app, not on the home screen?
- **The same with EUC Planet still in Recents, then with it open:** the browser in the first case, EUC Planet in the second.
- **No leaderboard profile:** does the button on the pass still open EUC Planet's leaderboard settings?

## Reporting back

Open an issue with your wheel model and firmware. A Service Mode log beats a
description; if it crashed, Share crash log on the About screen.
