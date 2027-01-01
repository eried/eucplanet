# Trip details graphs: what changed and how to merge it

For whoever merges branch `history-ui` of slydunan/eucplanet. It starts at `f307d4d72` (next-experimental) and is a new feature, so by rule 15 it goes into `next-experimental` first and moves up from there.

| Commit | What | Take it? |
|---|---|---|
| `d9d51cd4b` | The feature: timeline, Combined graph, Forward g | Yes |
| `4ccf463a7` | `-PappIdSuffix` and `-PappName`, so a fork can install beside the official app | No, taken out again |
| The one adding this file | This guide and its screenshots | Optional |

## What the rider gets

| Combined, four metrics, zoomed in, Speed MAX tapped | Picking the metrics | The single graphs | Light theme |
|---|---|---|---|
| <img src="screenshots/trip-combined.png" width="220"> | <img src="screenshots/trip-combined-picker.png" width="220"> | <img src="screenshots/trip-graphs.png" width="220"> | <img src="screenshots/trip-combined-light.png" width="220"> |

The screenshots are the real `TripDetailScreen` drawn on a PC with a made-up ride and a stand-in for the map. They are not from a phone.

- **Timeline.** Every graph has a fixed line in the middle. Drag sideways to move the ride under it, flick to run on, two fingers to zoom around the line, double tap for the whole ride. All graphs and the map dot share one timeline. An up or down drag still scrolls the page.
- **MIN and MAX** are buttons. A tap slides that moment to the line and keeps the zoom. They cover the stretch on screen, not the whole ride.
- **Combined graph**, off until switched on in Customize, then first in the list: up to four metrics, each on its own scale in its own color. The button in its corner picks them.
- **Forward g graph**, off until switched on in Customize. Worked out from wheel speed, so it also works on old trips.

## Behavior that changed on purpose

| Before | Now |
|---|---|
| A pinch trimmed the trip, a pinch outward lifted the trim | Zoom is only a view. The funnel is the only way to trim |
| Double tap lifted the trim | Double tap shows the whole stretch again, the trim stays |
| Long press to scrub, with a vibration, a tooltip and a cursor that faded after 5 s | The line is always there. Its values are above the plot and its time below it |
| The title row showed the range, with "(peak N)" for a clipped spike | MIN, AVG and MAX of what is on screen. MAX is the true value even where the speed axis is capped |
| Plot 80 dp high | 110 dp, plus a 20 dp time strip |
| Samples evenly spaced by index | Placed by ride time, so a gap in the recording shows as its real length |

## Where things are

Under `shared/src/commonMain/kotlin/com/eried/eucplanet/`:

| File | Role |
|---|---|
| `ui/recording/ChartTimeline.kt` (new) | `ChartTimeline`: pure math for view, pan, zoom, stats, ticks and scales. `TripTimelineState`: the one shared state, with fling and the slide to a moment |
| `ui/recording/ChartCard.kt` (new) | The single graph, moved out of `TripDetailScreen.kt` and rewritten. Also the gestures, and the drawing helpers both cards use |
| `ui/recording/CombinedChartCard.kt` (new) | The Combined graph, its rows of numbers and its picker |
| `util/ForwardG.kt` (new) | Forward g from times and speeds |
| `ui/recording/TripDetailScreen.kt` | Owns the timeline, builds the `combined` and `forwardG` cards, loading skeleton heights |
| `ui/recording/TripData.kt` | `wheelSpeeds()`: speed per row, NaN where the recorder used the phone's GPS |
| `ui/recording/RecordingViewModel.kt` | `tripCombinedCharts`, `setCombinedCharts()`, and its reset |
| `data/model/AppSettings.kt`, `data/store/SettingsJson.kt` | The new setting `tripCombinedCharts` |
| `util/GraphScale.kt` | `SPAN_FORWARD_G` |

Strings: one new one, `recording_chart_combined`, in all 31 locales. The translations have not been checked by native speakers. Forward g reuses `metric_chip_forward_g`, the buttons reuse `metric_min` and `metric_max`.

## Things to keep when you change or merge this

- **Do not read `timeline.view()` in the body of the screen.** It changes every frame of a drag. Read it while drawing or inside `derivedStateOf`, as the cards and the map dot do, or the whole screen recomposes per frame.
- **The timeline holds ride time, not a sample index**, so a trim or a live refresh stays on the same moment.
- **Every change of trim goes through `applyTrim`**, which also opens the graphs up to the new stretch. Do not set `trimRange` directly. The one place that does is the reset when another trip loads, where the timeline is new anyway.
- **`ChartTimeline.rideTimes` covers the frames where the timestamps are still being parsed**, on opening and after each live refresh.
- **Combined scales all have five equal steps**, so one set of gridlines is a round number on each of them. That is why they come from `ChartTimeline.axis` and not from `GraphScale.pad`.
- **Forward g** takes, for each row, the two wheel reports around it whose distance is closest to 0.5 s. Repeated rows count once. It is NaN over a gap of more than 2 s and where there is no wheel speed. A trip with one report a second gets a 1 s window. It is computed over the whole ride and then cut, so a trim does not blank its edges. A lone bad speed report is put on the line between its neighbors, and anything over 3 g is left blank, or one bad reading flattens the whole graph.
- **Charts draw only while they are on screen** (`whileOnScreen`) and keep their labels laid out (`CHART_LABEL_CACHE`). The page is one layer, so otherwise every chart redraws on every frame of a drag.
- **Forward g is not a `CompareMetric`**, because it needs the neighboring rows. That is why the compare code adds it separately.
- `COMBINED_KEYS` comes from `CompareMetric`, so a new metric there also shows up in the picker. Give it a line in `combinedStyle`, or it is drawn as altitude.

## Likely conflicts

- **`AppSettings` slots.** This adds one: `AppSettingsArgLimitTest` goes from 228 to 229. If next-experimental added one too, set the number to the real count, do not take either side.
- **`TripDetailScreen.kt`** loses about 560 lines because `ChartCard` moved out. An upstream change inside the old `ChartCard` has to be redone in `ChartCard.kt`. A new graph card needs `timesMs = sliceTimes, timeline = timeline` in place of the old `scrubIndex`, `onScrub`, `window`, `onWindow`, `onWindowCommit` and `onResetView`.
- **`CHART_KEYS_DEFAULT`** has two new keys, `combined` and `forwardG`. A rider with a saved graph order gets them at the end, as `applyOrder` does for any new key.
- **`strings.xml`** in 31 locales: one added line each.

## Deleted lines (rule 16)

| Removed | Where it went |
|---|---|
| `ChartWindow.kt`, `ChartWindowTest.kt` | Replaced by `ChartTimeline` and `ChartTimelineTest`: a view in ride time instead of a fraction of the trim |
| `ChartCard`, `ChartOverlay`, `CHART_PLOT_HEIGHT`, `CHART_CARD_PADDING`, `CHART_TITLE_GAP` in `TripDetailScreen.kt` | `ChartCard.kt`. Overlays, the two-color split at zero, the capped axis, both compare views and the whole-ride scale are all kept |
| `CHART_TITLE_SIZE` | `CHART_VALUE_LINE` and `CHART_STATS_LINE`, which the loading skeleton uses |
| `SCRUB_HOLD_MS`, `SCRUB_FADE_MS`, `scrubAnchor`, `scrubActivity`, `scrubFading`, `scrubAlpha`, `keepScrubAlive`, `onScrub` | Gone. The line never fades, so there is nothing to time out |
| `chartWindow`, `onWindow`, `onWindowCommit`, `onResetView` | `TripTimelineState`. The live preview while a trim handle is dragged is `timeline.preview()` |
| The tooltip and the long press vibration | Gone. The values are printed above the plot, including the difference to GPS and to the compared trip |
| `peak` and the second half of `fullSpeedAxis` | Gone. MAX shows the true value. The axis cap is now `fullSpeedCap` |
| `scrubPoint`, `comparePoint`, `scrubLabel` in the screen body | Inside the map composable, so a drag redraws only the map. The label is `momentLabel()` |
| The old cases in `ChartCardGestureTest` | Rewritten for the new gestures |

## What was checked

- `:shared:testAndroidHostTest`: 1476 tests, 0 failed, 7 skipped. `:app:testDebugUnitTest`: 1533 tests, 0 failed. Run on `d9d51cd4b`'s code.
- `:app:assembleDebug` and `:app:assembleBranch` build.
- New tests: `ChartTimelineTest`, `CombinedChartTest`, `ForwardGTest`.
- Drag, hold, pinch and the MIN and MAX taps, on the real screen on a PC, with a recorded ride of 5421 rows.

## What was not checked

- **On a phone.** Smoothness on a long ride, and how easy the buttons are to hit, are still open. Both are under *Please test* in `BRANCH.md`.
- **`ChartCardGestureTest`** only compiles so far. It needs a device: `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.eried.eucplanet.ui.recording.ChartCardGestureTest`
- **The iPhone app.** The code is all in `commonMain`, but it has never been compiled for iOS.
- **The watch and HUD apps** were not run. Nothing of theirs is touched.

## Known limits

- Combined does not draw the compared trip. The single graphs do.
- Zoom stops at 10 seconds across the graph.
