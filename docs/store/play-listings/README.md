# Play listing copy

A read-only copy of the Google Play store listing (title, short and full
description) in every language, taken from Play Console on 2026-12-20. It is
here so the App Store listing can be written from the same reviewed text.

Play Console stays the source of truth: edit the listing there, not here, and
refresh this copy when it changes. These files live outside
`app/src/main/play` on purpose, so the Play publish task never uploads them.
