package com.eried.eucplanet.ui.recording

import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.RadioButton
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CompareArrows
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.outlined.FilterAlt
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Share
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.luminance
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.eried.eucplanet.platform.stringResource
import com.eried.eucplanet.platform.format
import com.eried.eucplanet.platform.formatLocalDate
import com.eried.eucplanet.platform.formatMediumDateShortTime
import com.eried.eucplanet.platform.rememberStringFormatter
import com.eried.eucplanet.ui.common.screenGeometry
import kotlinx.coroutines.IO
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eried.eucplanet.util.TripCsv
import com.eried.eucplanet.util.ForwardG
import com.eried.eucplanet.util.GraphScale
import com.eried.eucplanet.resources.*
import com.eried.eucplanet.data.model.TripRecord
import com.eried.eucplanet.ui.common.HintText
import com.eried.eucplanet.ui.common.TrimTimeDialog
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import com.eried.eucplanet.util.Smoothing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.eried.eucplanet.ui.theme.appColors
import com.eried.eucplanet.ui.theme.themedSwitchColors
import sh.calvin.reorderable.ReorderableColumn

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TripDetailScreen(
    trip: TripRecord,
    onBack: () -> Unit,
    onReplayTrip: ((Long) -> Unit)? = null,
    viewModel: RecordingViewModel,
    host: TripDetailHost,
) {
    // The ride as recorded. Never filtered, so the heal path and the map's
    // faded context track always see the real trip.
    var allPoints by remember { mutableStateOf<List<TripDataPoint>>(emptyList()) }
    // Elapsed-ms window into the ride, null when the full trip is shown.
    var trimRange by remember { mutableStateOf<LongRange?>(null) }
    // Handle-drag preview: where the trim WILL be when the finger lifts. The
    // bar's handles and the charts track this per frame; the heavy
    // recompute waits for the release.
    var pendingTrim by remember(trip.id) { mutableStateOf<LongRange?>(null) }
    // The exact-times dialog, now reached from the span in the trim bar rather
    // than straight off the funnel.
    var showTrim by remember { mutableStateOf(false) }
    // The funnel toggles the bar. Dragging two handles is how a rider actually
    // wants to find a stretch of ride; typing MM:SS is the fallback for when
    // they already know the moment they want.
    var showTrimBar by remember(trip.id) { mutableStateOf(false) }

    // Compare with another trip (B). Applied state, plus the pick and align
    // dialogs' draft. Like the trim, none of it outlives the screen.
    var compare by remember(trip.id) { mutableStateOf<CompareTrip?>(null) }
    var compareOffsetMs by remember(trip.id) { mutableLongStateOf(0L) }
    var compareStacked by remember(trip.id) { mutableStateOf(true) }
    var compareDeltas by remember(trip.id) { mutableStateOf(false) }
    var comparePicking by remember(trip.id) { mutableStateOf(false) }
    // The trip chosen in the picker, being read; then shown in the align dialog.
    var compareDraftTrip by remember(trip.id) { mutableStateOf<TripRecord?>(null) }
    var compareDraft by remember(trip.id) { mutableStateOf<CompareTrip?>(null) }

    // Parsed once per trip, off the main thread, as soon as the points load.
    // This used to be deferred until a trim was touched, which put the
    // 20k-row timestamp parse inside the FIRST pinch frame - a visible hitch.
    val elapsedHolder = remember(allPoints) { mutableStateOf<LongArray?>(null) }
    LaunchedEffect(allPoints) {
        if (allPoints.isNotEmpty() && elapsedHolder.value == null) {
            elapsedHolder.value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                TripTrim.elapsedOffsets(allPoints)
            }
        }
    }
    val elapsedMs = elapsedHolder.value ?: LongArray(0)
    // Everything else on this screen reads dataPoints, so filtering here trims
    // the tiles, the charts, the header and the map in one move.
    val dataPoints = remember(allPoints, elapsedMs, trimRange) {
        TripTrim.apply(allPoints, elapsedMs, trimRange)
    }
    val trimmed = trimRange != null

    // Where the trimmed slice starts in the full ride, to go between the
    // indices of the two.
    val trimOffset = remember(elapsedMs, trimRange) { TripTrim.startIndex(elapsedMs, trimRange) }
    // One timeline for every chart and the map dot. It holds ride time, not a
    // sample index, so a trim or a live refresh leaves it on the same moment.
    // Zooming it never trims: the funnel does that.
    val timelineScope = rememberCoroutineScope()
    val timeline = remember(trip.id) { TripTimelineState(timelineScope) }
    val lastTimes = remember(trip.id) { arrayOfNulls<LongArray>(1) }
    val rideTimes = remember(allPoints, elapsedMs) {
        ChartTimeline.rideTimes(elapsedMs, allPoints.size, lastTimes[0]).also { lastTimes[0] = it }
    }
    val sliceTimes = remember(rideTimes, dataPoints, trimOffset) {
        val end = trimOffset + dataPoints.size
        if (end <= rideTimes.size) rideTimes.copyOfRange(trimOffset, end)
        else ChartTimeline.rideTimes(LongArray(0), dataPoints.size, null)
    }
    // Worked out over the whole ride and then cut, so a trim never blanks the
    // rows at its edges. It needs the real times: until they are parsed, after
    // opening and after each live refresh, the last good rows stand in.
    val lastForwardG = remember(trip.id) { arrayOfNulls<List<Float>>(1) }
    val fullForwardG = remember(allPoints, elapsedMs) {
        if (elapsedMs.size == allPoints.size && elapsedMs.any { it > 0L })
            ForwardG.series(rideTimes, wheelSpeeds(allPoints)).also { lastForwardG[0] = it }
        else List(allPoints.size) { lastForwardG[0]?.getOrNull(it) ?: Float.NaN }
    }
    // Every change of trim goes through here, so the charts always open up to
    // the stretch that was just chosen.
    val applyTrim: (LongRange?) -> Unit = { r ->
        pendingTrim = null
        timeline.preview(null)
        trimRange = r
        timeline.showAll()
    }
    var showShareDialog by remember { mutableStateOf(false) }
    // Trip Details customizer sheet (pencil in the top bar). Hoisted here so the
    // top bar action and the sheet body (rendered in the content) share it.
    var showCustomize by remember { mutableStateOf(false) }
    // The in-progress trip can't be shared, its CSV isn't finalised yet.
    // null = not yet known; only once it resolves to a definite false do we let
    // the self-heal touch the stored row (so a live trip is never finalised
    // early by the detail screen).
    val liveState by viewModel.isTripLiveRecording(trip).collectAsState(initial = null)
    val isLiveTrip = liveState == true
    // Landscape split: the rider chooses whether the map docks left or right.
    val tripMapSide by viewModel.tripMapSide.collectAsState()
    // Persisted Trip-details base map pick (blank = follow the theme default).
    val savedMapType by viewModel.tripMapType.collectAsState()
    // Trip Details customizer: which stat tiles are hidden, the tile and chart
    // order, and which graphs (plus the pinned "extra" block) are hidden.
    val hiddenTiles by viewModel.tripHiddenTiles.collectAsState()
    val savedTileOrder by viewModel.tripTileOrder.collectAsState()
    val savedChartOrder by viewModel.tripChartOrder.collectAsState()
    val hiddenCharts by viewModel.tripHiddenCharts.collectAsState()
    // Opt-in extra graphs (smoothed variants, power, altitude) and the window
    // the smoothed ones average over.
    val extraCharts by viewModel.tripExtraCharts.collectAsState()
    val savedCombined by viewModel.tripCombinedCharts.collectAsState()
    // Opt-in extra stat tiles (start->end battery, energy, consumption).
    val extraTiles by viewModel.tripExtraTiles.collectAsState()
    val smoothWindow by viewModel.smoothingWindowSamples.collectAsState()

    // Render the ViewModel's messages (e.g. "Preparing the link…", share
    // failures) here too, sharing is launched straight from this screen, which
    // otherwise has no host so the snackbars went nowhere.
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(viewModel) {
        viewModel.toasts.collect { snackbar.showSnackbar(it) }
    }

    if (showTrim) {
        val full = if (elapsedMs.isEmpty()) 0L else elapsedMs.last()
        TrimTimeDialog(
            startMs = trimRange?.first ?: 0L,
            endMs = trimRange?.last ?: full,
            durationMs = full,
            // Not Overlay Studio's "Trim trip": nothing here is modified, the
            // recording is untouched and only what is on screen narrows.
            title = stringResource(Res.string.trip_trim_title),
            minPoints = TripTrim.MIN_POINTS,
            pointsInRange = { r -> TripTrim.countInRange(elapsedMs, r) },
            onConfirm = { s, e ->
                // Reset comes back as the full span, which is "no trim".
                applyTrim(if (s <= 0L && e >= full) null else s..e)
                showTrim = false
            },
            onDismiss = { showTrim = false },
        )
    }

    if (comparePicking) {
        val trips by viewModel.trips.collectAsState()
        val pickUnit by viewModel.distanceUnit.collectAsState()
        TripComparePickDialog(
            trips = trips,
            currentTripId = trip.id,
            distanceUnit = pickUnit,
            onPick = { t ->
                comparePicking = false
                compareDraft = null
                compareDraftTrip = t
            },
            onDismiss = { comparePicking = false },
        )
    }
    // Read the picked trip off the main thread, the same way this one is read.
    LaunchedEffect(compareDraftTrip) {
        val t = compareDraftTrip ?: return@LaunchedEffect
        // Already open (Edit on the applied comparison): no second read.
        compare?.takeIf { it.trip.id == t.id }?.let { compareDraft = it; return@LaunchedEffect }
        val pts = withContext(Dispatchers.IO) { viewModel.readTripData(t) }
        val ms = withContext(Dispatchers.Default) { TripTrim.elapsedOffsets(pts) }
        compareDraft = CompareTrip(t, pts, ms)
    }
    compareDraftTrip?.let { draftTrip ->
        TripCompareAlignDialog(
            aPoints = allPoints,
            aMs = elapsedMs,
            b = compareDraft,
            initialOffsetMs = if (compare?.trip?.id == draftTrip.id) compareOffsetMs else null,
            initialStacked = compareStacked,
            initialDeltas = compareDeltas,
            onChange = {
                compareDraftTrip = null
                compareDraft = null
                comparePicking = true
            },
            onStop = if (compare != null) ({
                compare = null
                compareDraftTrip = null
                compareDraft = null
            }) else null,
            onApply = { offset, stacked, deltas ->
                val b = compareDraft
                if (b != null) {
                    compare = b
                    compareOffsetMs = offset
                    compareStacked = stacked
                    compareDeltas = deltas
                    // Both trips cut to the stretch they share, as on the web.
                    // Still only a trim: Reset in the trim bar brings A back.
                    val full = elapsedMs.lastOrNull() ?: 0L
                    val shared = TripCompare.overlapMs(full, b.durationMs, offset)
                    applyTrim(when {
                        shared == null -> trimRange
                        shared.first <= 0L && shared.last >= full -> null
                        TripTrim.countInRange(elapsedMs, shared) < TripTrim.MIN_POINTS -> trimRange
                        else -> shared
                    })
                }
                compareDraftTrip = null
                compareDraft = null
            },
            onDismiss = {
                compareDraftTrip = null
                compareDraft = null
            },
        )
    }

    if (showShareDialog) {
        val dropboxLinked by viewModel.dropboxLinked.collectAsState()
        TripActionDialog(
            onShareFile = { viewModel.shareTrip(trip) },
            // Null where the overlay studio is not available: the row is left out.
            onReplay = onReplayTrip?.let { replay -> { replay(trip.id) } },
            onDismiss = { showShareDialog = false },
            dropboxLinked = dropboxLinked,
            onShareViaDropbox = { viewModel.shareViaDropbox(trip) },
            onInspectOnline = { viewModel.inspectOnline(trip) },
        )
    }

    // True until the CSV has been read. Distinguishes "still loading" from
    // "genuinely has no data", which otherwise look identical and made an
    // ordinary long ride flash an error message on open.
    var loadingTrip by remember(trip.id) { mutableStateOf(true) }
    // A short trip loads faster than the eye can register, and a skeleton that
    // appears and vanishes in a few frames reads as a glitch. Hold it back
    // briefly: below the threshold the screen simply appears, above it the
    // rider gets the placeholder instead of a stall.
    var showSkeleton by remember(trip.id) { mutableStateOf(false) }
    LaunchedEffect(trip.id) {
        loadingTrip = true
        showSkeleton = false
        val reveal = launch {
            delay(SKELETON_REVEAL_MS)
            if (loadingTrip) showSkeleton = true
        }
        // Off the main thread: LaunchedEffect runs on the composition's
        // dispatcher, which is Main, and readTripData opens the file and parses
        // every row. On a long ride that blocked the UI thread for the whole
        // read, which is what made opening a trip feel slow.
        allPoints = withContext(Dispatchers.IO) { viewModel.readTripData(trip) }
        // Without this, opening a second trip from the same screen instance
        // would carry the previous trip's window across.
        trimRange = null
        loadingTrip = false
        reveal.cancel()
    }

    // Live-recording view. When the open trip is the one currently recording,
    // keep re-reading its still-growing CSV so the charts and the map trace
    // extend as the ride goes, instead of being frozen at the snapshot taken
    // when the screen opened. This never touches loadingTrip/showSkeleton, so a
    // refresh never flashes the placeholder. `> allPoints.size` only swaps in a
    // genuinely fuller read, so a momentarily truncated tail (a row half-written
    // when we read) can't shrink the view.
    LaunchedEffect(trip.id, isLiveTrip) {
        if (isLiveTrip) {
            // The first pass reads the whole file, each one after it only the
            // rows the recorder has added since: see TripTail.
            var tail: TripTail? = null
            while (isActive) {
                delay(LIVE_REFRESH_MS)
                val next = withContext(Dispatchers.IO) { viewModel.readTripTail(trip, tail) }
                tail = next
                if (next.points.size > allPoints.size) allPoints = next.points
            }
        } else if (allPoints.isNotEmpty()) {
            // Recording just ended: pick up the final rows close() flushed after
            // the last live refresh. Guarded so the very first (pre-load) pass
            // for an ordinary completed trip doesn't clobber the initial read.
            allPoints = withContext(Dispatchers.IO) { viewModel.readTripData(trip) }
        }
    }

    val landscape = screenGeometry().landscape

    // Trip metrics and the header date range (start -> end) are hoisted so the
    // landscape top bar can show the range centred (the landscape body gives its
    // height to the permanent map + the scrollable charts, with no room for it).
    // Two metrics values, deliberately. healTripMetrics WRITES startTime,
    // endTime and distanceKm back onto the trip row, and the trip list reads
    // those stored fields rather than the CSV. Feeding it trimmed numbers would
    // overwrite the ride's real identity with whatever window happened to be
    // showing, with no way back. It gets the full trip, always.
    val metrics = remember(dataPoints) { viewModel.tripMetrics(dataPoints) }
    // Untrimmed, dataPoints IS allPoints, so computing this separately would
    // walk and re-parse the whole file a second time for an identical result.
    val fullMetricsWhenTrimmed = remember(allPoints, trimmed) {
        if (trimmed) viewModel.tripMetrics(allPoints) else null
    }
    val fullMetrics = fullMetricsWhenTrimmed ?: metrics
    LaunchedEffect(fullMetrics, liveState) {
        if (liveState == false) viewModel.healTripMetrics(trip, fullMetrics)
    }
    val startMs = if (metrics.valid) metrics.startMs else trip.startTime
    val duration = if (metrics.valid) metrics.durationMs / 1000
        else ((trip.endTime ?: trip.startTime) - trip.startTime) / 1000
    val endMs = startMs + duration * 1000
    val headerDateTime = remember(startMs, endMs) {
        // Same-day rides show just the end HH:mm; a ride crossing midnight shows
        // the full end date too.
        val endText = if (formatLocalDate("dd MMM yyyy", startMs) == formatLocalDate("dd MMM yyyy", endMs))
            formatLocalDate("HH:mm", endMs) else formatMediumDateShortTime(endMs)
        "${formatMediumDateShortTime(startMs)} → $endText"
    }
    // Rider's custom name leads the header when set (matching the trip list and
    // eucviewer's inspector); otherwise the start -> end date range stands in.
    val tripTitle = trip.customName?.takeIf { it.isNotBlank() } ?: headerDateTime

    Scaffold(
        topBar = {
            if (landscape) {
                // Landscape bar: back + title on the left, the date range centred,
                // share on the right.
                Box(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.background)
                        .height(56.dp)
                ) {
                    Row(
                        modifier = Modifier.align(Alignment.CenterStart),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.action_back))
                        }
                        Text(
                            stringResource(Res.string.recording_detail_title),
                            style = MaterialTheme.typography.titleLarge,
                        )
                    }
                    if (dataPoints.isNotEmpty()) {
                        Text(
                            tripTitle,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                    Row(
                        modifier = Modifier.align(Alignment.CenterEnd),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Visible from the start, disabled until the data
                        // lands: hiding them while loading made the bar reflow
                        // as they popped in. Hidden only for a trip that
                        // finished loading genuinely empty - there they would
                        // never work at all.
                        if (loadingTrip || dataPoints.isNotEmpty()) {
                            val ready = dataPoints.isNotEmpty()
                            IconButton(onClick = { showCustomize = true }, enabled = ready) {
                                Icon(Icons.Default.Edit, contentDescription = stringResource(Res.string.trip_customize))
                            }
                            TrimAction(trimmed = trimmed, open = showTrimBar, enabled = ready, onClick = { showTrimBar = !showTrimBar })
                            // A trip still recording keeps growing under B.
                            if (!isLiveTrip) {
                                CompareAction(active = compare != null, enabled = ready) {
                                    if (compare != null) compare = null else comparePicking = true
                                }
                            }
                        }
                        IconButton(
                            onClick = { showShareDialog = true },
                            enabled = !isLiveTrip && !loadingTrip,
                        ) {
                            Icon(Icons.Default.Share, contentDescription = stringResource(Res.string.action_share))
                        }
                    }
                }
            } else {
                TopAppBar(
                    title = { Text(stringResource(Res.string.recording_detail_title)) },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.action_back))
                        }
                    },
                    actions = {
                        // Visible from the start, disabled until the data
                        // lands: hiding them while loading made the bar reflow
                        // as they popped in. Hidden only for a trip that
                        // finished loading genuinely empty - there they would
                        // never work at all.
                        if (loadingTrip || dataPoints.isNotEmpty()) {
                            val ready = dataPoints.isNotEmpty()
                            IconButton(onClick = { showCustomize = true }, enabled = ready) {
                                Icon(Icons.Default.Edit, contentDescription = stringResource(Res.string.trip_customize))
                            }
                            TrimAction(trimmed = trimmed, open = showTrimBar, enabled = ready, onClick = { showTrimBar = !showTrimBar })
                            // A trip still recording keeps growing under B.
                            if (!isLiveTrip) {
                                CompareAction(active = compare != null, enabled = ready) {
                                    if (compare != null) compare = null else comparePicking = true
                                }
                            }
                        }
                        IconButton(
                            onClick = { showShareDialog = true },
                            enabled = !isLiveTrip && !loadingTrip
                        ) {
                            Icon(Icons.Default.Share, contentDescription = stringResource(Res.string.action_share))
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    )
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar, modifier = Modifier.imePadding()) }
    ) { padding ->
        if (loadingTrip) {
            // Reading a long ride takes a moment now that it happens off the main
            // thread, and flashing "no data" in the meantime reads as an error
            // when nothing is wrong. Show the shape of the screen instead, so the
            // layout is already there when the numbers land. Below the reveal
            // threshold this is blank for a few frames, which nobody sees.
            if (showSkeleton) {
                // The rider's own layout, which is settings and therefore known
                // before the ride is read. Charts that depend on the trip
                // carrying current or PWM are counted optimistically; being one
                // card out is invisible next to showing the wrong shape.
                val skeletonTiles = applyOrder(TILE_KEYS_DEFAULT, savedTileOrder)
                    .count { it !in hiddenTiles && (it !in EXTRA_TILE_KEYS || it in extraTiles) }
                val skeletonCharts = applyOrder(CHART_KEYS_DEFAULT, savedChartOrder)
                    .filter { it !in hiddenCharts && (it !in EXTRA_CHART_KEYS || it in extraCharts) }
                TripDetailSkeleton(
                    tileCount = skeletonTiles,
                    chartCount = skeletonCharts.size,
                    combinedAt = skeletonCharts.indexOf("combined"),
                    combinedRows = savedCombined.ifEmpty { COMBINED_DEFAULT }.size.coerceAtMost(COMBINED_MAX),
                    modifier = Modifier.padding(padding),
                )
            }
        } else if (dataPoints.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                HintText(stringResource(Res.string.recording_no_data))
            }
        } else {
            // Content-only derived values (the header metrics are hoisted above so
            // the landscape top bar can show the date range).
            // Distance: trust the stored value (wheel odometer at finalize) when
            // present; recompute from the CSV only for trips that never got one.
            //
            // Not while trimmed. The stored figure describes the whole ride, so
            // it stayed at the full distance while every other tile followed the
            // window, and a trimmed trip read as if it covered the same ground
            // in half the time.
            val distanceKm = if (!trimmed && trip.distanceKm > 0f) trip.distanceKm
                else metrics.distanceKm
            // Top speed as a SUSTAINED value, not a lone GPS/sensor spike: the
            // fastest the wheel actually held for ~2 s (see sustainedTopSpeed).
            val maxSpeedRaw = remember(dataPoints, duration) {
                val n = dataPoints.size
                val window = if (n >= 2 && duration > 0)
                    kotlin.math.ceil(SUSTAINED_TOP_SPEED_MS / (duration * 1000.0 / (n - 1)))
                        .toInt().coerceIn(2, n)
                else 1
                sustainedTopSpeed(dataPoints.map { it.speed }, window)
            }
            // Energy for the ride, integrated from the recorded voltage and
            // current with the same step the live path uses. Reads off the
            // trimmed points, so trimming a trip re-costs it rather than
            // leaving a whole-ride figure beside windowed ones.
            val rideEnergy = remember(dataPoints) {
                com.eried.eucplanet.data.repository.ChargeEnergy.rideEnergy(
                    dataPoints.mapNotNull { p ->
                        com.eried.eucplanet.util.TripCsv.parseDate(p.date)?.let { t ->
                            Triple(t, p.voltage, p.current)
                        }
                    }
                )
            }
            val avgSpeedRaw = dataPoints.map { it.speed }.average().toFloat()
            // Avg moving speed: mean over genuinely-moving samples (> 1 km/h).
            val movingSpeeds = dataPoints.map { it.speed }.filter { it > 1f }
            val avgMovingRaw = if (movingSpeeds.isNotEmpty()) movingSpeeds.average().toFloat() else 0f
            // Max temp over plausible readings only (drop empty-slot junk values).
            val maxTempRaw = dataPoints.map { it.temperature }
                .filter { com.eried.eucplanet.util.MetricSanity.isPlausibleTempC(it) }
                .maxOrNull() ?: 0f
            // Battery/voltage stats over a validity mask (drops wheel-off garbage).
            val batteryStats = remember(dataPoints) { computeBatteryStats(dataPoints) }
            val speedUnit by viewModel.speedUnit.collectAsState()
            val distanceUnit by viewModel.distanceUnit.collectAsState()
            val tempUnit by viewModel.tempUnit.collectAsState()
            val speedUnitLabel = stringResource(com.eried.eucplanet.util.Units.speedUnitRes(speedUnit))
            val distanceUnitLabel = com.eried.eucplanet.util.Units.distanceUnit(distanceUnit)
            val tempUnitLabel = com.eried.eucplanet.util.Units.tempUnit(tempUnit)
            val maxSpeed = com.eried.eucplanet.util.Units.speed(maxSpeedRaw, speedUnit)
            val avgSpeed = com.eried.eucplanet.util.Units.speed(avgSpeedRaw, speedUnit)
            val avgMoving = com.eried.eucplanet.util.Units.speed(avgMovingRaw, speedUnit)
            val tripDistance = com.eried.eucplanet.util.Units.distance(distanceKm, distanceUnit)
            val maxTemp = com.eried.eucplanet.util.Units.temperature(maxTempRaw, tempUnit)

            val gpsPoints = remember(dataPoints) {
                dataPoints.filter { it.latitude != 0.0 && it.longitude != 0.0 }
            }
            // The whole ride's fixes, for the faded context track behind a trim.
            // Untrimmed these are the same list, so the filter is skipped rather
            // than run twice over every row.
            val fullGpsWhenTrimmed = remember(allPoints, trimmed) {
                if (trimmed) allPoints.filter { it.latitude != 0.0 && it.longitude != 0.0 }
                else null
            }
            val fullGpsPoints = fullGpsWhenTrimmed ?: gpsPoints
            // Whether the ride's real start and end survived the trim. A window
            // that begins at 0:00 still contains the start, so its marker must
            // stay solid; only an endpoint the trim cut away is ghosted.
            val startIncluded = remember(gpsPoints, fullGpsPoints) {
                fullGpsPoints.isEmpty() || gpsPoints.firstOrNull() == fullGpsPoints.firstOrNull()
            }
            val endIncluded = remember(gpsPoints, fullGpsPoints) {
                fullGpsPoints.isEmpty() || gpsPoints.lastOrNull() == fullGpsPoints.lastOrNull()
            }
            // Extra-column events: shown in the Extra details section, and the
            // wheel identity blocks drive the map (start popup, a colour switch +
            // purple square at a real wheel change, a small grey one at a same-wheel
            // reconnect).
            val extraEvents = remember(dataPoints) { extractExtraEvents(dataPoints) }
            val wheelStarts = remember(extraEvents) { extraEvents.filter { it.isWheelStart } }
            // Whole-ride identity blocks. The map's start and end markers describe
            // where the RIDE began and finished, so their popups have to come from
            // the full trip, not from whatever section is currently on screen.
            // Same reuse as above: identical to extraEvents when untrimmed.
            val fullExtraWhenTrimmed = remember(allPoints, trimmed) {
                if (trimmed) extractExtraEvents(allPoints) else null
            }
            val fullExtraEvents = fullExtraWhenTrimmed ?: extraEvents
            // Localized, readable marker popups. The formatter runs inside
            // remember (the strings only change with the locale, which recreates
            // the composition anyway, so the formatter is a remember key too).
            val text = rememberStringFormatter()
            // Green start marker: the first connection = ride start.
            val startMarkerLabel = remember(fullExtraEvents, text) {
                fullExtraEvents.firstOrNull { it.isWheelStart }?.let { e ->
                    val name = e.text.substringAfter('=')
                    "${e.time} - ${text(Res.string.trip_map_ride_start, listOf(name))}"
                } ?: ""
            }
            // Red end marker: the last GPS fix of the ride.
            val endMarkerLabel = remember(fullGpsPoints, text) {
                fullGpsPoints.lastOrNull()?.let { p ->
                    "${timePartOf(p.date)} - ${text(Res.string.trip_map_ride_end, emptyList())}"
                } ?: ""
            }
            // Every identity block after the ride start becomes a map marker:
            // isChange drives whether it also switches the trace colour (a real
            // wheel swap = "New wheel") or is just a reconnect square on the
            // unbroken trace (= "Reconnected").
            val wheelSwitches = remember(wheelStarts, dataPoints, text) {
                wheelStarts.drop(1).filter { it.lat != 0.0 && it.lon != 0.0 }.map { e ->
                    // Position of the row within the GPS-bearing points: the row
                    // itself has a fix, so its slot equals the count of fixes
                    // before it. A real change cuts the trace colour here.
                    val gpsIdx = dataPoints.subList(0, e.index)
                        .count { it.latitude != 0.0 && it.longitude != 0.0 }
                    val name = e.text.substringAfter('=')
                    val label = if (e.isWheelChange)
                        text(Res.string.trip_map_new_wheel, listOf(name))
                    else
                        text(Res.string.trip_map_reconnected, listOf(name))
                    WheelSwitchMarker(gpsIdx, e.lat, e.lon, "${e.time} - $label", e.isWheelChange)
                }
            }
            // The same identity markers for the stretches a trim cut away, drawn
            // faint on the map so the section still reads in the context of the
            // whole ride. gpsIndex is unused for these: they never cut a trace
            // colour, they are context only.
            val fadedSwitches = remember(fullExtraEvents, elapsedMs, trimRange, text) {
                val r = trimRange ?: return@remember emptyList<WheelSwitchMarker>()
                fullExtraEvents
                    .filter { it.isWheelStart }
                    .drop(1)
                    .filter { it.lat != 0.0 && it.lon != 0.0 }
                    .filter { e -> elapsedMs.getOrNull(e.index)?.let { it !in r } ?: false }
                    .map { e ->
                        val name = e.text.substringAfter('=')
                        val label = if (e.isWheelChange)
                            text(Res.string.trip_map_new_wheel, listOf(name))
                        else
                            text(Res.string.trip_map_reconnected, listOf(name))
                        WheelSwitchMarker(0, e.lat, e.lon, "${e.time} - $label", e.isWheelChange)
                    }
            }
            val isLive = isLiveTrip
            val liveLocation by viewModel.liveLocation.collectAsState()
            val hasMap = gpsPoints.size >= 2 || (isLive && liveLocation != null)
            // The trace baked into the map. While this trip is still recording,
            // pin it to the snapshot from when the data first loaded so the map
            // WebView isn't rebuilt on every live refresh - a rebuild reloads
            // the page, resetting the rider's pan/zoom and flashing the tiles.
            // The live path (updateLivePoint) grows the trace smoothly instead.
            // Not recording: track gpsPoints directly, so a completed trip and
            // the final trace the moment recording stops both draw in full, one
            // clean reload.
            var pinnedTrace by remember(trip.id) { mutableStateOf<List<TripDataPoint>?>(null) }
            LaunchedEffect(isLive, gpsPoints) {
                if (isLive) {
                    if (pinnedTrace == null && gpsPoints.isNotEmpty()) pinnedTrace = gpsPoints
                } else {
                    pinnedTrace = null
                }
            }
            val mapPoints = if (isLive) (pinnedTrace ?: gpsPoints) else gpsPoints
            // Tooltip for that dot: the wall-clock time of the sample and how far
            // into the ride it is. The dot alone says where, not when, which is
            // the question being asked when a rider drags the timeline and
            // watches the map. Elapsed is computed from the two timestamps, with
            // the parser resolved once per section instead of per drag.
            val scrubParse = remember(dataPoints) {
                dataPoints.firstNotNullOfOrNull { TripCsv.parserFor(it.date) }
            }
            val scrubStartMs = remember(dataPoints, scrubParse) {
                scrubParse?.let { p -> dataPoints.firstNotNullOfOrNull { p(it.date) } }
            }
            // The whole ride's first sample, which the trimmed list no longer
            // starts at. A trimmed section that begins 14 minutes in was
            // reporting its own 0:00 as the moment's position, so the number
            // said something different from what the rest of the ride calls
            // that instant.
            val rideStartMs = remember(allPoints, scrubParse) {
                scrubParse?.let { p -> allPoints.firstNotNullOfOrNull { p(it.date) } }
            }
            fun momentLabel(p: TripDataPoint): String {
                val clock = timePartOf(p.date)
                val at = scrubParse?.invoke(p.date)
                fun since(start: Long) = com.eried.eucplanet.util.Units
                    .humanDuration(((at!! - start) / 1000).coerceAtLeast(0))
                return when {
                    at == null -> clock
                    // Trimmed: how far into the RIDE, then how far into the
                    // section in brackets, so the rider can place the moment in
                    // both the thing they cut and the thing they cut it from.
                    trimmed && rideStartMs != null && scrubStartMs != null ->
                        "$clock · ${since(rideStartMs)} (${since(scrubStartMs)})"
                    rideStartMs != null -> "$clock · ${since(rideStartMs)}"
                    else -> clock
                }
            }

            // Compared trip (B). Fitted onto A's samples over the whole ride, per
            // chart, in display units; each chart then takes the trimmed slice,
            // index for index, like the GPS overlay. Never part of dataPoints, so
            // nothing B does can reach A's stored metrics.
            val cmp = compare
            val compareColor = MaterialTheme.appColors.chartCompare
            fun cmpDisplay(key: String, v: Float): Float = when (key) {
                "speed" -> com.eried.eucplanet.util.Units.speed(v, speedUnit)
                "temp" -> com.eried.eucplanet.util.Units.temperature(v, tempUnit)
                else -> v
            }
            val compareFull: Map<String, Pair<FloatArray, List<Float>>> =
                remember(cmp, compareOffsetMs, elapsedMs, speedUnit, tempUnit) {
                    if (cmp == null || elapsedMs.size != allPoints.size) emptyMap()
                    else CompareMetric.entries.filter { it.presentIn(cmp.points) }.associate { m ->
                        val bv = FloatArray(cmp.points.size) { cmpDisplay(m.key, m.raw(cmp.points[it])) }
                        // Speed's scale stops at B's sustained top, the rule A's
                        // axis follows, so one GPS spike in B cannot squash both.
                        val scale = if (m.key != "speed") bv.toList() else {
                            val n = bv.size
                            val secs = cmp.durationMs / 1000
                            val window = if (n >= 2 && secs > 0)
                                kotlin.math.ceil(SUSTAINED_TOP_SPEED_MS / (secs * 1000.0 / (n - 1)))
                                    .toInt().coerceIn(2, n)
                            else 1
                            val top = sustainedTopSpeed(bv.toList(), window)
                            bv.map { if (it.isNaN()) it else it.coerceAtMost(top) }
                        }
                        m.key to (TripCompare.fit(elapsedMs, cmp.ms, bv, compareOffsetMs) to scale)
                    } + ForwardG.series(cmp.ms, wheelSpeeds(cmp.points)).let { g ->
                        // Needs its neighbours, so it is not a CompareMetric.
                        "forwardG" to (TripCompare.fit(elapsedMs, cmp.ms, g.toFloatArray(), compareOffsetMs) to g)
                    }
                }
            fun cmpShown(key: String): ChartOverlay? {
                val full = compareFull[key]?.first ?: return null
                val end = trimOffset + dataPoints.size
                if (end > full.size) return null
                val shown = full.copyOfRange(trimOffset, end)
                if (shown.all { it.isNaN() }) return null
                return ChartOverlay(shown.toList(), compareColor, label = "B")
            }
            fun cmpStacked(key: String): ChartOverlay? = if (compareStacked) cmpShown(key) else null
            fun cmpOverlay(key: String): List<ChartOverlay> =
                if (compareStacked) emptyList() else listOfNotNull(cmpShown(key)?.copy(dashed = true))
            fun cmpScale(key: String): List<Float>? = compareFull[key]?.second
            // B's own samples inside the stretch on screen, for its tile values.
            val compareSlice = remember(cmp, compareOffsetMs, elapsedMs, trimRange) {
                if (cmp == null) emptyList() else {
                    val full = elapsedMs.lastOrNull() ?: 0L
                    val r = trimRange ?: 0L..full
                    cmp.points.filterIndexed { i, _ -> (cmp.ms[i] + compareOffsetMs) in r }
                }
            }
            // Speed chart overlays: wheel speed (main line) vs GPS / RaceBox speed,
            // NaN where a series has no reading so the line breaks instead of zeroing.
            val gpsSpeedSeries = dataPoints.map {
                if (it.gpsSpeed <= 0f) Float.NaN
                else com.eried.eucplanet.util.Units.speed(it.gpsSpeed, speedUnit)
            }
            val extSpeedSeries = dataPoints.map {
                if (it.extGpsSpeed.isNaN()) Float.NaN
                else com.eried.eucplanet.util.Units.speed(it.extGpsSpeed, speedUnit)
            }
            val speedOverlays = buildList {
                if (gpsSpeedSeries.any { !it.isNaN() })
                    add(ChartOverlay(gpsSpeedSeries, MaterialTheme.appColors.metricPosition, label = stringResource(Res.string.trip_chart_legend_gps)))
                if (extSpeedSeries.any { !it.isNaN() })
                    add(ChartOverlay(extSpeedSeries, MaterialTheme.appColors.metricTemp, label = stringResource(Res.string.trip_chart_legend_ext)))
            }
            // The same two overlays over the whole ride, for the y-axis only:
            // scaling the speed chart to a trimmed section would defeat the
            // point of holding the main series' scale (see rememberChartSeries).
            val fullSpeedOverlays = remember(allPoints, dataPoints, speedUnit, speedOverlays.size) {
                if (dataPoints === allPoints) speedOverlays.map { it.values }
                else buildList {
                    if (gpsSpeedSeries.any { !it.isNaN() }) add(allPoints.map {
                        if (it.gpsSpeed <= 0f) Float.NaN
                        else com.eried.eucplanet.util.Units.speed(it.gpsSpeed, speedUnit)
                    })
                    if (extSpeedSeries.any { !it.isNaN() }) add(allPoints.map {
                        if (it.extGpsSpeed.isNaN()) Float.NaN
                        else com.eried.eucplanet.util.Units.speed(it.extGpsSpeed, speedUnit)
                    })
                }
            }
            val speedMinSpan = when (speedUnit) {
                "mph" -> GraphScale.SPAN_SPEED_MPH
                "ms" -> GraphScale.SPAN_SPEED_MS
                else -> GraphScale.SPAN_SPEED_KMH
            }
            // The speed chart's axis cap, over the WHOLE ride.
            // The Top Speed tile follows the trim, which is the point of
            // trimming; the chart's vertical scale does not, or zooming into a
            // slow stretch would blow it up to full height (see
            // rememberChartSeries). Duration comes from the ride's own first
            // and last timestamps rather than from the elapsed table, which is
            // still being parsed off-thread during the first frames.
            val fullSpeedCap = remember(allPoints, speedUnit) {
                val parse = allPoints.firstNotNullOfOrNull {
                    com.eried.eucplanet.util.TripCsv.parserFor(it.date)
                }
                val t0 = parse?.let { p -> allPoints.firstNotNullOfOrNull { p(it.date) } } ?: 0L
                val t1 = parse?.let { p -> allPoints.lastOrNull()?.let { p(it.date) } } ?: 0L
                val secs = ((t1 - t0) / 1000).coerceAtLeast(0L)
                val n = allPoints.size
                val window = if (n >= 2 && secs > 0)
                    kotlin.math.ceil(SUSTAINED_TOP_SPEED_MS / (secs * 1000.0 / (n - 1)))
                        .toInt().coerceIn(2, n)
                else 1
                val speeds = allPoints.map { it.speed }
                com.eried.eucplanet.util.Units.speed(sustainedTopSpeed(speeds, window), speedUnit)
            }
            val tempMinSpan = if (tempUnit == "F") GraphScale.SPAN_TEMPERATURE_F
                else GraphScale.SPAN_TEMPERATURE_C

            // Route map, reused inline (portrait) and docked on the rider's chosen
            // side (landscape).
            val routeMap: @Composable (Modifier) -> Unit = { mod ->
                // Read in here so a drag recomposes the map's dot, not the
                // screen. Null until the timeline is first moved: no dot.
                val centreIndex by remember(timeline, sliceTimes) {
                    derivedStateOf {
                        if (!timeline.touched || sliceTimes.isEmpty()) null
                        else ChartTimeline.nearest(
                            sliceTimes, timeline.view(sliceTimes.first(), sliceTimes.last()).centerMs,
                        )
                    }
                }
                // The sample under the charts' centre line, if it has a GPS fix.
                val scrubPoint = centreIndex?.let { dataPoints.getOrNull(it) }
                    ?.takeIf { it.latitude != 0.0 && it.longitude != 0.0 }
                // B on the map: its fix nearest the same moment.
                val comparePoint = if (cmp == null) null else centreIndex
                    ?.let { elapsedMs.getOrNull(it + trimOffset) }
                    ?.let { TripCompare.nearestIndex(cmp.ms, it, compareOffsetMs) }
                    ?.let { cmp.points[it] }
                    ?.takeIf { it.latitude != 0.0 && it.longitude != 0.0 }
                RouteMapView(
                    points = mapPoints,
                    fadedPoints = if (trimmed) fullGpsPoints else emptyList(),
                    fadedSwitches = fadedSwitches,
                    startIncluded = startIncluded,
                    endIncluded = endIncluded,
                    isLive = isLive,
                    liveLat = liveLocation?.latitude,
                    liveLon = liveLocation?.longitude,
                    scrubLat = scrubPoint?.latitude,
                    scrubLon = scrubPoint?.longitude,
                    scrubLabel = scrubPoint?.let { momentLabel(it) }.orEmpty(),
                    compareLat = comparePoint?.latitude,
                    compareLon = comparePoint?.longitude,
                    wheelSwitches = wheelSwitches,
                    startLabel = startMarkerLabel,
                    endLabel = endMarkerLabel,
                    savedMapType = savedMapType,
                    onPersistMapType = viewModel::setTripMapType,
                    host = host,
                    modifier = mod,
                )
            }

            // Under each tile while comparing: B's own value, or B - A with
            // Show deltas. Both sides go through the same counting.
            val aTileNumbers = remember(cmp, dataPoints, metrics, distanceKm) {
                if (cmp == null) emptyMap() else compareTileNumbers(dataPoints, metrics, distanceKm)
            }
            val bTileNumbers = remember(compareSlice) {
                if (compareSlice.isEmpty()) emptyMap() else {
                    val m = viewModel.tripMetrics(compareSlice)
                    compareTileNumbers(compareSlice, m, m.distanceKm)
                }
            }
            fun cmpTile(key: String): String? {
                if (cmp == null) return null
                val bRaw = bTileNumbers[key] ?: return "--"
                val b = compareTileDisplay(key, bRaw, speedUnit, distanceUnit, tempUnit)
                val shown = if (compareDeltas) {
                    val aRaw = aTileNumbers[key] ?: return "--"
                    b - compareTileDisplay(key, aRaw, speedUnit, distanceUnit, tempUnit)
                } else b
                return formatCompareTile(key, shown, compareDeltas, distanceUnit,
                    speedUnitLabel, distanceUnitLabel, tempUnitLabel)
            }

            // Stat tiles, as a keyed list so the customizer can hide or reorder
            // them. Order here must equal TILE_KEYS_DEFAULT.
            val allTiles: List<Pair<String, @Composable RowScope.() -> Unit>> = listOf(
                "distance" to { SummaryCard(stringResource(Res.string.recording_summary_distance), "%.1f %s".format(tripDistance, distanceUnitLabel), MaterialTheme.appColors.metricVoltage, Modifier.weight(1f), secondary = cmpTile("distance")) },
                "duration" to { SummaryCard(stringResource(Res.string.recording_summary_duration), com.eried.eucplanet.util.Units.humanDuration(duration), MaterialTheme.appColors.metricVoltage, Modifier.weight(1f), secondary = cmpTile("duration")) },
                "points" to { SummaryCard(stringResource(Res.string.recording_summary_points), "${dataPoints.size}", MaterialTheme.colorScheme.onSurface, Modifier.weight(1f), secondary = cmpTile("points")) },
                "topSpeed" to { SummaryCard(stringResource(Res.string.recording_summary_top_speed), "%.0f %s".format(maxSpeed, speedUnitLabel), MaterialTheme.appColors.metricTemp, Modifier.weight(1f), secondary = cmpTile("topSpeed")) },
                "avgSpeed" to { SummaryCard(stringResource(Res.string.recording_summary_avg_speed), "%.0f %s".format(avgSpeed, speedUnitLabel), MaterialTheme.appColors.metricBattery, Modifier.weight(1f), secondary = cmpTile("avgSpeed")) },
                "avgMoving" to { SummaryCard(stringResource(Res.string.recording_summary_avg_moving), "%.0f %s".format(avgMoving, speedUnitLabel), MaterialTheme.appColors.metricBattery, Modifier.weight(1f), secondary = cmpTile("avgMoving")) },
                "battery" to {
                    SummaryCard(
                        stringResource(Res.string.recording_summary_battery, batteryStats.batteryConsumption),
                        stringResource(Res.string.recording_summary_battery_fmt, batteryStats.batteryMax, batteryStats.batteryMin),
                        if (batteryStats.batteryMin < 20) MaterialTheme.appColors.statusDanger else MaterialTheme.appColors.statusGood,
                        Modifier.weight(1f), secondary = cmpTile("battery")
                    )
                },
                // Opt-in (EXTRA_TILE_KEYS): the session's real start -> end %, which
                // survives a mid-trip charge on a combined ride where max -> min does
                // not. Title shows total drained.
                "batteryRange" to {
                    SummaryCard(
                        stringResource(Res.string.recording_summary_battery_range, batteryStats.batteryDrained),
                        stringResource(Res.string.recording_summary_battery_fmt, batteryStats.batteryStart, batteryStats.batteryEnd),
                        if (batteryStats.batteryEnd < 20) MaterialTheme.appColors.statusDanger else MaterialTheme.appColors.statusGood,
                        Modifier.weight(1f), secondary = cmpTile("batteryRange")
                    )
                },
                "voltage" to {
                    SummaryCard(
                        stringResource(Res.string.recording_summary_voltage),
                        stringResource(Res.string.recording_summary_voltage_fmt, batteryStats.voltageMax, batteryStats.voltageMin),
                        MaterialTheme.appColors.metricPosition,
                        Modifier.weight(1f), secondary = cmpTile("voltage")
                    )
                },
                "maxTemp" to {
                    SummaryCard(stringResource(Res.string.recording_summary_max_temp),
                        "%.0f%s".format(maxTemp, tempUnitLabel),
                        if (maxTempRaw > 60) MaterialTheme.appColors.statusDanger else MaterialTheme.appColors.metricTemp, Modifier.weight(1f), secondary = cmpTile("maxTemp"))
                },
                "maxPwm" to {
                    SummaryCard(
                        stringResource(Res.string.recording_summary_max_pwm),
                        if (batteryStats.maxPwm.isNaN()) "--" else "%.0f%%".format(batteryStats.maxPwm),
                        if (!batteryStats.maxPwm.isNaN() && batteryStats.maxPwm > 80) MaterialTheme.appColors.statusDanger
                        else MaterialTheme.appColors.metricTemp,
                        Modifier.weight(1f), secondary = cmpTile("maxPwm")
                    )
                },
                "energy" to {
                    SummaryCard(
                        stringResource(Res.string.recording_summary_energy),
                        if (rideEnergy.netWh <= 0f) "--" else "%.0f Wh".format(rideEnergy.netWh),
                        MaterialTheme.appColors.metricBattery,
                        Modifier.weight(1f), secondary = cmpTile("energy")
                    )
                },
                "consumption" to {
                    SummaryCard(
                        stringResource(Res.string.recording_summary_consumption),
                        // Distance can be zero on a trip that never moved, and a
                        // ride with no usable voltage rows has no energy either.
                        if (rideEnergy.netWh <= 0f || distanceKm <= 0.05f) "--"
                        else "%.0f Wh/%s".format(
                            rideEnergy.netWh / distanceKm /
                                com.eried.eucplanet.util.Units.distance(1f, distanceUnit),
                            distanceUnitLabel,
                        ),
                        MaterialTheme.appColors.metricBattery,
                        Modifier.weight(1f), secondary = cmpTile("consumption")
                    )
                },
                "maxCurrent" to {
                    SummaryCard(
                        stringResource(Res.string.recording_summary_max_current),
                        if (batteryStats.maxCurrent.isNaN()) "--" else "%.1f A".format(batteryStats.maxCurrent),
                        MaterialTheme.appColors.metricVoltage,
                        Modifier.weight(1f), secondary = cmpTile("maxCurrent")
                    )
                },
                "maxPower" to {
                    SummaryCard(
                        stringResource(Res.string.recording_summary_max_power),
                        if (batteryStats.maxPower.isNaN()) "--" else "%.0f W".format(batteryStats.maxPower),
                        MaterialTheme.appColors.metricPosition,
                        Modifier.weight(1f), secondary = cmpTile("maxPower")
                    )
                },
                "maxTorque" to {
                    SummaryCard(
                        stringResource(Res.string.recording_summary_max_torque),
                        if (batteryStats.maxTorque.isNaN()) "--" else "%.1f Nm".format(batteryStats.maxTorque),
                        MaterialTheme.appColors.metricPosition,
                        Modifier.weight(1f), secondary = cmpTile("maxTorque")
                    )
                },
                "maxPhaseCurrent" to {
                    SummaryCard(
                        stringResource(Res.string.recording_summary_max_phase_current),
                        if (batteryStats.maxPhaseCurrent.isNaN()) "--" else "%.0f A".format(batteryStats.maxPhaseCurrent),
                        MaterialTheme.appColors.metricPosition,
                        Modifier.weight(1f), secondary = cmpTile("maxPhaseCurrent")
                    )
                },
            )

            // Effective tile order via the shared helper (see applyOrder): the
            // rider's saved order, with any newly added tile appearing at the end.
            // Keys come from the shared registry so the loading skeleton and the
            // real tiles can never disagree about what is on screen.
            val effectiveTileOrder = applyOrder(TILE_KEYS_DEFAULT, savedTileOrder)
            // Drift guard: a tile added to allTiles but not to TILE_KEYS_DEFAULT
            // would silently never render, and one removed would leave a gap in
            // the skeleton. Debug-only, since it is a developer mistake.
            if (host.isDebugBuild) {
                check(allTiles.map { it.first } == TILE_KEYS_DEFAULT) {
                    "TILE_KEYS_DEFAULT is out of sync with allTiles: " +
                        "${allTiles.map { it.first }} vs $TILE_KEYS_DEFAULT"
                }
            }
            val tilesByKey = allTiles.associateBy { it.first }
            val orderedTiles = effectiveTileOrder.mapNotNull { tilesByKey[it] }

            // The trim strip, defined once and placed by each orientation: under
            // the date line in portrait, at the head of the info column in
            // landscape where the date lives in the top bar instead.
            val trimBar: @Composable ColumnScope.() -> Unit = {
                // Explicit vertical enter/exit. The fully qualified call
                // resolves to the generic AnimatedVisibility overload, whose
                // default is fadeIn + expandIn - a clip growing from a CORNER,
                // so the trim bar appeared to wipe in from the left, sideways,
                // unlike every other reveal in the app. The ColumnScope
                // overload's vertical defaults never applied to a qualified
                // call. Same spec as the settings sections.
                androidx.compose.animation.AnimatedVisibility(
                    visible = showTrimBar && elapsedMs.isNotEmpty(),
                    enter = androidx.compose.animation.expandVertically(
                        animationSpec = androidx.compose.animation.core.tween(180),
                        expandFrom = Alignment.Top,
                    ) + androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(140)),
                    exit = androidx.compose.animation.shrinkVertically(
                        animationSpec = androidx.compose.animation.core.tween(160),
                        shrinkTowards = Alignment.Top,
                    ) + androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(90)),
                ) {
                    val full = elapsedMs.lastOrNull() ?: 0L
                    // The strip appears above wherever the rider has scrolled to,
                    // so everything below it shifts down and the control they just
                    // asked for is off-screen. Scroll it into view instead of
                    // leaving them to find it. The delay lets the strip lay out
                    // first, otherwise there are no bounds to bring into view.
                    val trimRequester = remember { BringIntoViewRequester() }
                    LaunchedEffect(Unit) {
                        delay(120)
                        runCatching { trimRequester.bringIntoView() }
                    }
                    Spacer(Modifier.height(4.dp))
                    TripTrimBar(
                        modifier = Modifier.bringIntoViewRequester(trimRequester),
                        durationMs = full,
                        startMs = (pendingTrim ?: trimRange)?.first ?: 0L,
                        endMs = (pendingTrim ?: trimRange)?.last ?: full,
                        onRange = { s, e ->
                            // Per-frame PREVIEW only: the handles and the charts
                            // follow the finger; the heavy recompute
                            // (dataPoints, tiles, map) waits for the release.
                            pendingTrim = s..e
                            timeline.preview(s..e)
                        },
                        onRangeEnd = {
                            val p = pendingTrim
                            // Back to the full span is "no trim", so the rest
                            // of the screen returns to the untrimmed path.
                            if (p != null) applyTrim(if (p.first <= 0L && p.last >= full) null else p)
                        },
                        onReset = { applyTrim(null) },
                        onEditExact = { showTrim = true },
                    )
                }
            }

            // The "vs trip B" strip, under the trim bar wherever that sits.
            val compareStrip: @Composable ColumnScope.() -> Unit = {
                cmp?.let { b ->
                    val full = elapsedMs.lastOrNull() ?: 0L
                    val shared = TripCompare.overlapMs(full, b.durationMs, compareOffsetMs)
                    val sharedS = shared?.let { (it.last - it.first) / 1000 } ?: 0L
                    Spacer(Modifier.height(8.dp))
                    TripCompareStrip(
                        title = stringResource(Res.string.trip_compare_banner, compareTripLabel(b.trip)),
                        subtitle = stringResource(
                            Res.string.trip_compare_banner_sub,
                            TripCompare.formatOffset(compareOffsetMs),
                            com.eried.eucplanet.util.Units.humanDuration(sharedS),
                        ),
                        onEdit = { compareDraftTrip = b.trip },
                    )
                }
            }

            // Render the shown tiles in the rider's order, in rows of 3, padding a
            // short final row with spacers so every tile keeps the same width.
            val summaryCards: @Composable ColumnScope.() -> Unit = {
                val visibleTiles = orderedTiles.filter {
                    it.first !in hiddenTiles && (it.first !in EXTRA_TILE_KEYS || it.first in extraTiles)
                }
                visibleTiles.chunked(3).forEachIndexed { rowIndex, rowTiles ->
                    if (rowIndex > 0) Spacer(Modifier.height(8.dp))
                    // Row height comes from its tallest tile, and every tile
                    // fills it (see SummaryCard), so cards in one row are
                    // always level.
                    Row(
                        Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        rowTiles.forEach { (_, tile) -> tile() }
                        repeat(3 - rowTiles.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }

            val shownForwardG = remember(fullForwardG, dataPoints, trimOffset) {
                List(dataPoints.size) { fullForwardG.getOrElse(trimOffset + it) { Float.NaN } }
            }
            // What the combined graph can draw of this ride, and what it does.
            val combinedKeys = remember(allPoints, fullForwardG) {
                COMBINED_KEYS.filter { key ->
                    CompareMetric.byKey(key)?.presentIn(allPoints) ?: fullForwardG.any { !it.isNaN() }
                }
            }
            val combinedOn = combinedShown(savedCombined, combinedKeys)
            val combinedPalette = with(MaterialTheme.appColors) {
                listOf(metricBattery, metricPosition, metricTemp, metricVoltage, statusDanger)
            }
            val combinedCard: @Composable ColumnScope.() -> Unit = {
                // Each metric keeps its own card's color; where two share one,
                // the later takes the first color still free.
                val taken = mutableListOf<Color>()
                val lines = combinedOn.map { key ->
                    val style = combinedStyle(key, speedUnitLabel, tempUnitLabel)
                    val color = style.color.takeIf { it !in taken } ?: combinedPalette.firstOrNull { it !in taken } ?: style.color
                    taken.add(color)
                    key(key) {
                        val metric = CompareMetric.byKey(key)
                        val (shown, scale) = if (metric == null) shownForwardG to fullForwardG
                            else rememberChartSeries(dataPoints, allPoints, speedUnit, tempUnit) { pts ->
                                pts.map { cmpDisplay(key, metric.raw(it)) }
                            }
                        val minSpan = if (key == "speed") speedMinSpan else if (key == "temp") tempMinSpan else style.minSpan
                        val cap = if (key == "speed") fullSpeedCap else null
                        val axis = remember(scale, minSpan, cap) {
                            val real = scale.filter { !it.isNaN() }
                            val lo = real.minOrNull() ?: 0f
                            ChartTimeline.axis(lo, cap?.coerceAtLeast(lo) ?: real.maxOrNull() ?: 0f, minSpan)
                        }
                        CombinedLine(key, stringResource(combinedName(key)), style.unit, color, shown, axis, style.decimals)
                    }
                }
                CombinedChartCard(
                    title = stringResource(Res.string.recording_chart_combined),
                    lines = lines,
                    choices = combinedKeys.map { it to stringResource(combinedName(it)) },
                    onToggle = { key ->
                        val now = savedCombined.ifEmpty { COMBINED_DEFAULT }
                        viewModel.setCombinedCharts(if (key in combinedOn) now - key else now + key)
                    },
                    timesMs = sliceTimes, timeline = timeline,
                )
            }

            // Charts, as a keyed list. current / pwm are only present when the
            // trip actually has that data, so those charts never render empty,
            // regardless of the saved order.
            val allCharts: List<Pair<String, @Composable ColumnScope.() -> Unit>> = buildList {
                if ("combined" in extraCharts && combinedKeys.isNotEmpty()) add("combined" to combinedCard)
                add("speed" to {
                    val (speedShown, speedScale) = rememberChartSeries(dataPoints, allPoints, speedUnit) { pts ->
                        pts.map { com.eried.eucplanet.util.Units.speed(it.speed, speedUnit) }
                    }
                    ChartCard(stringResource(Res.string.recording_chart_speed, speedUnitLabel),
                        speedShown,
                        MaterialTheme.appColors.metricBattery, unitLabel = speedUnitLabel, minSpan = speedMinSpan,
                        overlays = speedOverlays + cmpOverlay("speed"),
                        axisMax = fullSpeedCap,
                        scaleValues = speedScale, scaleOverlays = fullSpeedOverlays,
                        timesMs = sliceTimes, timeline = timeline,
                            compare = cmpStacked("speed"), compareScale = cmpScale("speed"))
                })
                // Kept while the ride's times are still being read, so the
                // charts below do not jump when it fills in.
                if ("forwardG" in extraCharts && (elapsedMs.size != allPoints.size || fullForwardG.any { !it.isNaN() })) {
                    add("forwardG" to {
                        ChartCard(stringResource(Res.string.metric_chip_forward_g),
                            shownForwardG,
                            MaterialTheme.appColors.metricPosition, unitLabel = "g", minSpan = GraphScale.SPAN_FORWARD_G,
                            scaleValues = fullForwardG, overlays = cmpOverlay("forwardG"),
                            regenColor = MaterialTheme.appColors.metricBattery, decimals = 2,
                            timesMs = sliceTimes, timeline = timeline,
                            compare = cmpStacked("forwardG"), compareScale = cmpScale("forwardG"))
                    })
                }
                add("battery" to {
                    val (batShown, batScale) = rememberChartSeries(dataPoints, allPoints) { pts ->
                        pts.map { it.battery.toFloat() }
                    }
                    ChartCard(stringResource(Res.string.recording_chart_battery), batShown,
                        MaterialTheme.appColors.metricVoltage, unitLabel = "%", minSpan = GraphScale.SPAN_BATTERY,
                        scaleValues = batScale, overlays = cmpOverlay("battery"),
                        timesMs = sliceTimes, timeline = timeline,
                            compare = cmpStacked("battery"), compareScale = cmpScale("battery"))
                })
                add("temp" to {
                    val (tempShown, tempScale) = rememberChartSeries(dataPoints, allPoints, tempUnit) { pts ->
                        pts.map { com.eried.eucplanet.util.Units.temperature(it.temperature, tempUnit) }
                    }
                    ChartCard(stringResource(Res.string.recording_chart_temp, tempUnitLabel),
                        tempShown,
                        MaterialTheme.appColors.metricTemp, unitLabel = tempUnitLabel, minSpan = tempMinSpan,
                        scaleValues = tempScale, overlays = cmpOverlay("temp"),
                        timesMs = sliceTimes, timeline = timeline,
                            compare = cmpStacked("temp"), compareScale = cmpScale("temp"))
                })
                add("voltage" to {
                    val (voltShown, voltScale) = rememberChartSeries(dataPoints, allPoints) { pts ->
                        pts.map { it.voltage }
                    }
                    ChartCard(stringResource(Res.string.recording_chart_voltage), voltShown,
                        MaterialTheme.appColors.statusDanger, unitLabel = "V", minSpan = GraphScale.SPAN_VOLTAGE,
                        scaleValues = voltScale, overlays = cmpOverlay("voltage"),
                        timesMs = sliceTimes, timeline = timeline,
                            compare = cmpStacked("voltage"), compareScale = cmpScale("voltage"))
                })
                if (dataPoints.any { !it.current.isNaN() }) {
                    add("current" to {
                        val (curShown, curScale) = rememberChartSeries(dataPoints, allPoints) { pts ->
                            pts.map { it.current }
                        }
                        ChartCard(stringResource(Res.string.recording_chart_current),
                            curShown,
                            MaterialTheme.appColors.metricVoltage, unitLabel = "A", minSpan = GraphScale.SPAN_CURRENT,
                            scaleValues = curScale, overlays = cmpOverlay("current"),
                            regenColor = MaterialTheme.appColors.metricBattery,
                            timesMs = sliceTimes, timeline = timeline,
                            compare = cmpStacked("current"), compareScale = cmpScale("current"))
                    })
                }
                if (dataPoints.any { !it.pwm.isNaN() }) {
                    add("pwm" to {
                        val (pwmShown, pwmScale) = rememberChartSeries(dataPoints, allPoints) { pts ->
                            pts.map { it.pwm }
                        }
                        ChartCard(stringResource(Res.string.recording_chart_pwm),
                            pwmShown,
                            MaterialTheme.appColors.metricTemp, unitLabel = "%", minSpan = GraphScale.SPAN_LOAD,
                            scaleValues = pwmScale, overlays = cmpOverlay("pwm"),
                            timesMs = sliceTimes, timeline = timeline,
                            compare = cmpStacked("pwm"), compareScale = cmpScale("pwm"))
                    })
                }
                // Torque and phase amps ship OFF, opt-in via the customizer
                // like every other extra graph. The data gate also skips the
                // all-zero columns from families that never report them, so
                // switching one on can never produce an empty card. Bipolar
                // like Current: positive drive, negative regen/brake.
                if ("torque" in extraCharts && dataPoints.any { !it.torque.isNaN() && it.torque != 0f }) {
                    add("torque" to {
                        val (torqueShown, torqueScale) = rememberChartSeries(dataPoints, allPoints) { pts ->
                            pts.map { it.torque }
                        }
                        ChartCard(stringResource(Res.string.recording_chart_torque),
                            torqueShown,
                            MaterialTheme.appColors.metricPosition, unitLabel = "Nm", minSpan = GraphScale.SPAN_TORQUE,
                            scaleValues = torqueScale, overlays = cmpOverlay("torque"),
                            regenColor = MaterialTheme.appColors.metricBattery,
                            timesMs = sliceTimes, timeline = timeline,
                            compare = cmpStacked("torque"), compareScale = cmpScale("torque"))
                    })
                }
                if ("phaseCurrent" in extraCharts && dataPoints.any { !it.phaseCurrent.isNaN() && it.phaseCurrent != 0f }) {
                    add("phaseCurrent" to {
                        val (phaseShown, phaseScale) = rememberChartSeries(dataPoints, allPoints) { pts ->
                            pts.map { it.phaseCurrent }
                        }
                        ChartCard(stringResource(Res.string.recording_chart_phase_current),
                            phaseShown,
                            MaterialTheme.appColors.metricPosition, unitLabel = "A", minSpan = GraphScale.SPAN_PHASE_CURRENT,
                            scaleValues = phaseScale, overlays = cmpOverlay("phaseCurrent"),
                            regenColor = MaterialTheme.appColors.metricBattery,
                            timesMs = sliceTimes, timeline = timeline,
                            compare = cmpStacked("phaseCurrent"), compareScale = cmpScale("phaseCurrent"))
                    })
                }
                // Opt-in extras. Each renders only when the rider switched it on
                // in the customizer AND the trip actually carries the data, so
                // enabling one never produces an empty card.
                if ("batterySmooth" in extraCharts) {
                    add("batterySmooth" to {
                        val (batSmShown, batSmScale) = rememberChartSeries(dataPoints, allPoints, smoothWindow) { pts ->
                            Smoothing.movingAverage(pts.map { it.battery.toFloat() }, smoothWindow)
                        }
                        ChartCard(stringResource(Res.string.recording_chart_battery_smooth),
                            batSmShown,
                            MaterialTheme.appColors.metricVoltage, unitLabel = "%", minSpan = GraphScale.SPAN_BATTERY,
                            scaleValues = batSmScale,
                            timesMs = sliceTimes, timeline = timeline)
                    })
                }
                if ("batteryEnvelope" in extraCharts && dataPoints.any { it.battery > 0 }) {
                    add("batteryEnvelope" to {
                        // Derived and deliberately stepped: one latched value
                        // per 30 s, following charge actually spent (coulomb-
                        // warped between the trip's real start and end
                        // battery) instead of load sag. Down riding, flat
                        // stopped, up on a sustained regen descent. Do not
                        // smooth it into a curve - the steps are the point.
                        val (envShown, envScale) = rememberChartSeries(dataPoints, allPoints) { pts ->
                            val tMs = TripTrim.elapsedOffsets(pts)
                            com.eried.eucplanet.util.BatteryEnvelope.compute(
                                FloatArray(tMs.size) { tMs[it] / 1000f },
                                FloatArray(pts.size) { pts[it].battery.toFloat() },
                                FloatArray(pts.size) { pts[it].current },
                            ).toList()
                        }
                        ChartCard(stringResource(Res.string.recording_chart_battery_envelope),
                            envShown,
                            MaterialTheme.appColors.chartEnvelope, unitLabel = "%", minSpan = GraphScale.SPAN_BATTERY,
                            scaleValues = envScale,
                            timesMs = sliceTimes, timeline = timeline)
                    })
                }
                if ("speedSmooth" in extraCharts) {
                    add("speedSmooth" to {
                        val (spSmShown, spSmScale) = rememberChartSeries(
                            dataPoints, allPoints, speedUnit, smoothWindow,
                        ) { pts ->
                            Smoothing.movingAverage(
                                pts.map { com.eried.eucplanet.util.Units.speed(it.speed, speedUnit) },
                                smoothWindow
                            )
                        }
                        ChartCard(stringResource(Res.string.recording_chart_speed_smooth, speedUnitLabel),
                            spSmShown,
                            MaterialTheme.appColors.metricBattery, unitLabel = speedUnitLabel, minSpan = speedMinSpan,
                            scaleValues = spSmScale,
                            timesMs = sliceTimes, timeline = timeline)
                    })
                }
                if ("currentSmooth" in extraCharts && dataPoints.any { !it.current.isNaN() }) {
                    add("currentSmooth" to {
                        val (curSmShown, curSmScale) = rememberChartSeries(dataPoints, allPoints, smoothWindow) { pts ->
                            Smoothing.movingAverage(pts.map { it.current }, smoothWindow)
                        }
                        ChartCard(stringResource(Res.string.recording_chart_current_smooth),
                            curSmShown,
                            MaterialTheme.appColors.metricVoltage, unitLabel = "A", minSpan = GraphScale.SPAN_CURRENT,
                            scaleValues = curSmScale,
                            regenColor = MaterialTheme.appColors.metricBattery,
                            timesMs = sliceTimes, timeline = timeline)
                    })
                }
                if ("pwmSmooth" in extraCharts && dataPoints.any { !it.pwm.isNaN() }) {
                    add("pwmSmooth" to {
                        val (pwmSmShown, pwmSmScale) = rememberChartSeries(dataPoints, allPoints, smoothWindow) { pts ->
                            Smoothing.movingAverage(pts.map { it.pwm }, smoothWindow)
                        }
                        ChartCard(stringResource(Res.string.recording_chart_pwm_smooth),
                            pwmSmShown,
                            MaterialTheme.appColors.metricTemp, unitLabel = "%", minSpan = GraphScale.SPAN_LOAD,
                            scaleValues = pwmSmScale,
                            timesMs = sliceTimes, timeline = timeline)
                    })
                }
                if ("power" in extraCharts && dataPoints.any { !it.current.isNaN() }) {
                    add("power" to {
                        // Derived, the CSV has no power column. NaN current
                        // stays NaN so the line breaks rather than reading 0 W.
                        val (powShown, powScale) = rememberChartSeries(dataPoints, allPoints) { pts ->
                            pts.map { if (it.current.isNaN()) Float.NaN else it.voltage * it.current }
                        }
                        ChartCard(stringResource(Res.string.recording_chart_power),
                            powShown,
                            MaterialTheme.appColors.statusDanger, unitLabel = "W", minSpan = 100f,
                            scaleValues = powScale, overlays = cmpOverlay("power"),
                            regenColor = MaterialTheme.appColors.metricBattery,
                            timesMs = sliceTimes, timeline = timeline,
                            compare = cmpStacked("power"), compareScale = cmpScale("power"))
                    })
                }
                if ("altitude" in extraCharts && dataPoints.any { it.altitude != 0f }) {
                    add("altitude" to {
                        val (altShown, altScale) = rememberChartSeries(dataPoints, allPoints) { pts ->
                            pts.map { it.altitude }
                        }
                        ChartCard(stringResource(Res.string.recording_chart_altitude),
                            altShown,
                            MaterialTheme.appColors.metricPosition, unitLabel = "m", minSpan = 20f,
                            scaleValues = altScale, overlays = cmpOverlay("altitude"),
                            timesMs = sliceTimes, timeline = timeline,
                            compare = cmpStacked("altitude"), compareScale = cmpScale("altitude"))
                    })
                }
            }

            // Effective chart order via the same shared helper (see applyOrder).
            // Every graph is listed, so the customizer shows the smoothed ones
            // sitting under the series they smooth. Whether each is switched on
            // is a separate question, answered by hiddenCharts / extraCharts.
            val effectiveChartOrder = applyOrder(CHART_KEYS_DEFAULT, savedChartOrder)

            // Scrub-synced charts, in the rider's order. A chart drops out when
            // its key is hidden, when it isn't in allCharts (absent current / pwm
            // data), preserving the old data-presence gating. TripDetailsSection
            // stays pinned at the very end, outside the reorder, and hides on the
            // "extra" key.
            val chartsByKey = allCharts.associateBy { it.first }
            val orderedCharts = effectiveChartOrder
                .filter { it !in hiddenCharts }
                .mapNotNull { chartsByKey[it] }
            val chartsContent: @Composable ColumnScope.() -> Unit = {
                orderedCharts.forEachIndexed { i, (_, chart) ->
                    if (i > 0) Spacer(Modifier.height(12.dp))
                    chart()
                }
                // Extra details always renders when enabled, even with no wheel
                // events (an imported CSV that carries no wheel identity): the
                // section then just says so, rather than silently vanishing.
                if ("extra" !in hiddenCharts) {
                    Spacer(Modifier.height(12.dp))
                    TripDetailsSection(extraEvents)
                }
            }

            // Display names for the customizer sheet, reusing the same tile and
            // chart strings the cards already use so nothing is duplicated.
            val tileLabels: Map<String, String> = mapOf(
                "distance" to stringResource(Res.string.recording_summary_distance),
                "duration" to stringResource(Res.string.recording_summary_duration),
                "points" to stringResource(Res.string.recording_summary_points),
                "topSpeed" to stringResource(Res.string.recording_summary_top_speed),
                "avgSpeed" to stringResource(Res.string.recording_summary_avg_speed),
                "avgMoving" to stringResource(Res.string.recording_summary_avg_moving),
                // Generic label for the sheet only: the real tile still shows the
                // per-trip "Battery (-X%)"; the customizer must stay value-free.
                "battery" to stringResource(Res.string.metric_chip_battery),
                "batteryRange" to stringResource(Res.string.metric_chip_battery_range),
                "voltage" to stringResource(Res.string.recording_summary_voltage),
                "maxTemp" to stringResource(Res.string.recording_summary_max_temp),
                "maxPwm" to stringResource(Res.string.recording_summary_max_pwm),
                "energy" to stringResource(Res.string.recording_summary_energy),
                "consumption" to stringResource(Res.string.recording_summary_consumption),
                "maxCurrent" to stringResource(Res.string.recording_summary_max_current),
                "maxPower" to stringResource(Res.string.recording_summary_max_power),
                "maxTorque" to stringResource(Res.string.recording_summary_max_torque),
                "maxPhaseCurrent" to stringResource(Res.string.recording_summary_max_phase_current),
            )
            val chartLabels: Map<String, String> = mapOf(
                "combined" to stringResource(Res.string.recording_chart_combined),
                "speed" to stringResource(Res.string.recording_chart_speed, speedUnitLabel),
                "forwardG" to stringResource(Res.string.metric_chip_forward_g),
                "battery" to stringResource(Res.string.recording_chart_battery),
                "batteryEnvelope" to stringResource(Res.string.recording_chart_battery_envelope),
                "temp" to stringResource(Res.string.recording_chart_temp, tempUnitLabel),
                "voltage" to stringResource(Res.string.recording_chart_voltage),
                "current" to stringResource(Res.string.recording_chart_current),
                "pwm" to stringResource(Res.string.recording_chart_pwm),
                "torque" to stringResource(Res.string.recording_chart_torque),
                "phaseCurrent" to stringResource(Res.string.recording_chart_phase_current),
                "batterySmooth" to stringResource(Res.string.recording_chart_battery_smooth),
                "speedSmooth" to stringResource(Res.string.recording_chart_speed_smooth, speedUnitLabel),
                "currentSmooth" to stringResource(Res.string.recording_chart_current_smooth),
                "pwmSmooth" to stringResource(Res.string.recording_chart_pwm_smooth),
                "power" to stringResource(Res.string.recording_chart_power),
                "altitude" to stringResource(Res.string.recording_chart_altitude),
            )

            if (showCustomize) {
                CustomizeSheet(
                    hiddenTiles = hiddenTiles,
                    tileOrder = effectiveTileOrder,
                    tileLabels = tileLabels,
                    extraTiles = extraTiles,
                    hiddenCharts = hiddenCharts,
                    chartOrder = effectiveChartOrder,
                    chartLabels = chartLabels,
                    extraCharts = extraCharts,
                    onToggleTile = { key, hidden -> viewModel.setTileHidden(key, hidden) },
                    onToggleExtraTile = { key, on -> viewModel.setExtraTile(key, on) },
                    onToggleChart = { key, hidden -> viewModel.setChartHidden(key, hidden) },
                    onToggleExtraChart = { key, on -> viewModel.setExtraChart(key, on) },
                    onReorderTiles = { viewModel.setTileOrder(it) },
                    onReorderCharts = { viewModel.setChartOrder(it) },
                    canReset = hiddenTiles.isNotEmpty() || hiddenCharts.isNotEmpty() ||
                        extraCharts.isNotEmpty() || extraTiles.isNotEmpty() || savedCombined.isNotEmpty() ||
                        savedTileOrder.isNotEmpty() || savedChartOrder.isNotEmpty(),
                    onReset = { viewModel.resetTripLayout() },
                    onDismiss = { showCustomize = false },
                )
            }

            if (landscape) {
                // Landscape: a permanent map docked on one side, everything else
                // scrollable on the other, so scrubbing a chart updates the
                // always-visible map. The rider picks which side the map sits on.
                val mapOnLeft = tripMapSide != "RIGHT"
                val mapPane: @Composable RowScope.() -> Unit = {
                    Box(
                        Modifier.weight(1f).fillMaxHeight()
                            .padding(
                                start = if (mapOnLeft) 16.dp else 0.dp,
                                end = if (mapOnLeft) 0.dp else 16.dp,
                                top = 8.dp, bottom = 16.dp,
                            )
                    ) { routeMap(Modifier.fillMaxSize()) }
                }
                val infoPane: @Composable RowScope.() -> Unit = {
                    Column(
                        (if (hasMap) Modifier.weight(1f) else Modifier.fillMaxWidth())
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp)
                    ) {
                        Spacer(Modifier.height(8.dp))
                        // Landscape keeps the date range in the top bar, so the
                        // bar leads the scrolling column instead.
                        trimBar()
                        compareStrip()
                        summaryCards()
                        Spacer(Modifier.height(16.dp))
                        chartsContent()
                        Spacer(Modifier.height(16.dp))
                    }
                }
                Row(Modifier.fillMaxSize().padding(padding)) {
                    if (hasMap && mapOnLeft) mapPane()
                    infoPane()
                    if (hasMap && !mapOnLeft) mapPane()
                }
            } else {
                Column(
                    Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .padding(horizontal = 16.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        tripTitle,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    // Directly under the trip's own header, where the date range
                    // it narrows is already on screen, rather than up with the
                    // app bar.
                    trimBar()
                    compareStrip()
                    Spacer(Modifier.height(12.dp))
                    summaryCards()
                    if (hasMap) {
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(Res.string.recording_route), style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(4.dp))
                        routeMap(Modifier.fillMaxWidth().height(250.dp))
                    }
                    Spacer(Modifier.height(16.dp))
                    chartsContent()
                }
            }
        }
    }
}

/**
 * Final key order for a customizable list (shared by the stat tiles and the
 * graphs so the two can never drift). Iterates [savedOrder], keeping only keys
 * that still exist in [defaultKeys] (a removed/renamed key is dropped), then
 * appends every current key NOT already listed, in default declaration order.
 *
 * Consequences, by design:
 *  - An empty [savedOrder] means "all keys in default order".
 *  - A key added in a future app version isn't in any saved order yet, so it
 *    appears automatically at the end. Visibility is a separate hidden-set (a
 *    key absent from the hidden set is shown), so the new key defaults to shown.
 */
internal fun applyOrder(defaultKeys: List<String>, savedOrder: List<String>): List<String> {
    val known = defaultKeys.toSet()
    val saved = savedOrder.filter { it in known }
    return saved + defaultKeys.filter { it !in saved }
}

/**
 * Tappable section header for the Customize sheet: the section title on the left
 * and a chevron on the right that reflects (and toggles) the expanded state.
 */
@Composable
private fun CustomizeSectionHeader(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onToggle)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.appColors.textSecondary,
        )
        Icon(
            if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
            contentDescription = null,
            tint = MaterialTheme.appColors.textSecondary,
        )
    }
}

/**
 * Trip Details "Customize" bottom sheet. Two collapsible reorderable sections,
 * stat tiles and graphs: each row has a drag handle (left) to set order and a
 * switch (right) to show or hide it. "Extra details" is its own single-toggle
 * section below. Edits persist immediately through the ViewModel, so the live
 * screen updates live.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CustomizeSheet(
    hiddenTiles: Set<String>,
    tileOrder: List<String>,
    tileLabels: Map<String, String>,
    extraTiles: Set<String>,
    hiddenCharts: Set<String>,
    chartOrder: List<String>,
    chartLabels: Map<String, String>,
    extraCharts: Set<String>,
    onToggleTile: (String, Boolean) -> Unit,
    onToggleExtraTile: (String, Boolean) -> Unit,
    onToggleChart: (String, Boolean) -> Unit,
    onToggleExtraChart: (String, Boolean) -> Unit,
    onReorderTiles: (List<String>) -> Unit,
    onReorderCharts: (List<String>) -> Unit,
    canReset: Boolean,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    // Sections default expanded; each header's chevron toggles its own list.
    var tilesExpanded by remember { mutableStateOf(true) }
    var chartsExpanded by remember { mutableStateOf(true) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
        ) {
            Text(
                stringResource(Res.string.trip_customize),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.appColors.textPrimary,
            )

            Spacer(Modifier.height(8.dp))
            CustomizeSectionHeader(
                title = stringResource(Res.string.trip_customize_tiles),
                expanded = tilesExpanded,
                onToggle = { tilesExpanded = !tilesExpanded },
            )
            if (tilesExpanded) {
                ReorderableColumn(
                    list = tileOrder,
                    onSettle = { from, to ->
                        onReorderTiles(tileOrder.toMutableList().apply { add(to, removeAt(from)) })
                    },
                    onMove = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                    modifier = Modifier.fillMaxWidth(),
                ) { _, tileKey, _ ->
                    key(tileKey) {
                        // Each tile row: drag handle (left), name, show/hide switch.
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Default.DragHandle,
                                contentDescription = stringResource(Res.string.action_reorder),
                                tint = MaterialTheme.appColors.textSecondary,
                                modifier = Modifier.draggableHandle().size(24.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                tileLabels[tileKey] ?: tileKey,
                                modifier = Modifier.weight(1f),
                                color = MaterialTheme.appColors.textPrimary,
                            )
                            // One list, two stores - same split as the graphs:
                            // tiles that ship on are tracked by what was HID,
                            // the opt-in ones by what was switched ON.
                            val isExtra = tileKey in EXTRA_TILE_KEYS
                            Switch(
                                checked = if (isExtra) tileKey in extraTiles
                                          else tileKey !in hiddenTiles,
                                onCheckedChange = {
                                    if (isExtra) onToggleExtraTile(tileKey, it)
                                    else onToggleTile(tileKey, !it)
                                },
                                colors = themedSwitchColors(),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            CustomizeSectionHeader(
                title = stringResource(Res.string.trip_customize_graphs),
                expanded = chartsExpanded,
                onToggle = { chartsExpanded = !chartsExpanded },
            )
            if (chartsExpanded) {
                ReorderableColumn(
                    list = chartOrder,
                    onSettle = { from, to ->
                        onReorderCharts(chartOrder.toMutableList().apply { add(to, removeAt(from)) })
                    },
                    onMove = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                    modifier = Modifier.fillMaxWidth(),
                ) { _, chartKey, _ ->
                    key(chartKey) {
                        // Each graph row: drag handle (left), name, show/hide switch.
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Default.DragHandle,
                                contentDescription = stringResource(Res.string.action_reorder),
                                tint = MaterialTheme.appColors.textSecondary,
                                modifier = Modifier.draggableHandle().size(24.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                chartLabels[chartKey] ?: chartKey,
                                modifier = Modifier.weight(1f),
                                color = MaterialTheme.appColors.textPrimary,
                            )
                            // One list, two stores. The graphs that ship on are
                            // tracked by what the rider HID; the ones that ship
                            // off by what they switched ON. The switch reads and
                            // writes the right one, so the distinction never
                            // surfaces here.
                            val isExtra = chartKey in EXTRA_CHART_KEYS
                            Switch(
                                checked = if (isExtra) chartKey in extraCharts
                                          else chartKey !in hiddenCharts,
                                onCheckedChange = {
                                    if (isExtra) onToggleExtraChart(chartKey, it)
                                    else onToggleChart(chartKey, !it)
                                },
                                colors = themedSwitchColors(),
                            )
                        }
                    }
                }
            }

            // "Extra details" is its own section: a single label + switch, so it
            // isn't collapsible (nothing to expand). It stays wired to the chart
            // hidden set under the "extra" key and renders pinned last on the trip
            // screen. The label appears exactly once, styled like a section title.
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(Res.string.recording_details_section),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.appColors.textSecondary,
                )
                Switch(
                    checked = "extra" !in hiddenCharts,
                    onCheckedChange = { onToggleChart("extra", !it) },
                    colors = themedSwitchColors(),
                )
            }

            // Restore the whole layout (all tiles and graphs shown, default
            // order). Left-aligned with the Restore icon and the app's plain
            // "Reset" verb, matching the metric-detail reset footer. Greyed out
            // when nothing differs from default.
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                TextButton(onClick = onReset, enabled = canReset, shape = RoundedCornerShape(12.dp)) {
                    Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(Res.string.action_reset))
                }
            }
        }
    }
}

@Composable
private fun SummaryCard(
    label: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier,
    // The compared trip's value (or B - A) in its own color, under the value.
    // Null when not comparing, so the tile is exactly as before.
    secondary: String? = null,
) {
    Card(
        modifier = modifier.fillMaxHeight(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(10.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            // One line, ellipsized. Reserving two label lines kept the cards
            // uniform but grew every tile; labels are written to fit one line
            // (keep copy short), and a locale that overflows ellipsizes
            // rather than growing its row.
            Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Medium, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            // A fixed-height slot rather than font styling: the arrow in
            // range values ("91→84%") pulls a taller fallback font, and
            // neither lineHeight nor LineHeightStyle.Trim reliably caps a
            // fallback's line box. The slot is the plain value's natural line
            // (19.sp for 16.sp text) so cards sit at their old height and the
            // arrow's taller line box centers inside it instead of stretching
            // the row. Sized in sp so it grows with the rider's font scale.
            val valueSlot = with(LocalDensity.current) { 19.sp.toDp() }
            Box(Modifier.height(valueSlot), contentAlignment = Alignment.Center) {
                Text(value, fontSize = 16.sp, maxLines = 1,
                    fontWeight = FontWeight.Bold, color = color)
            }
            if (secondary != null) {
                Text(secondary, fontSize = 11.sp, maxLines = 1,
                    fontWeight = FontWeight.Medium, color = MaterialTheme.appColors.chartCompare)
            }
        }
    }
}

/**
 * "Extra details" section listing every Extra-column event of the trip as
 * text: the wheel identity blocks (highlighted on their first row, which
 * matches a map marker), disconnects, and whatever future events the
 * recorder adds.
 */
@Composable
private fun TripDetailsSection(events: List<TripExtraEvent>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(10.dp)
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(Res.string.recording_details_section),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) {
                if (events.isEmpty()) {
                    // Imported trips (and any recording that never captured a wheel
                    // identity) have nothing to list, so state that plainly.
                    Text(
                        stringResource(Res.string.recording_details_none),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    return@Column
                }
                // The first wheel identity is the ride start (green, matching the
                // map's green start marker). A genuinely different wheel later is
                // a change (purple, matching its purple map square). The same
                // wheel simply reconnecting is muted - it is not a wheel change,
                // it only gets a small grey square on the map.
                var firstWheelSeen = false
                events.forEach { e ->
                    val isFirstWheel = e.isWheelStart && !firstWheelSeen
                    if (e.isWheelStart) firstWheelSeen = true
                    Row {
                        Text(
                            e.time,
                            fontSize = 11.sp,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            e.text,
                            fontSize = 11.sp,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            color = when {
                                isFirstWheel -> MaterialTheme.appColors.statusGood
                                e.isWheelChange -> MaterialTheme.appColors.wheelChange
                                e.isWheelStart -> MaterialTheme.appColors.textSecondary
                                else -> MaterialTheme.colorScheme.onSurface
                            },
                            modifier = Modifier.padding(start = 8.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Every Trip Details graph, in default display order.
 *
 * Each smoothed variant sits directly under the raw series it smooths, so the
 * pair reads together in the customizer and on the screen. The raw series are
 * honest but hard to read: battery sags under load and springs back, current is
 * close to noise at the ~1 Hz sample rate, and PWM peaks are momentary.
 */
internal val CHART_KEYS_DEFAULT = listOf(
    "combined",
    "speed", "speedSmooth", "forwardG",
    "battery", "batterySmooth", "batteryEnvelope",
    "temp",
    "voltage",
    "current", "currentSmooth",
    "pwm", "pwmSmooth",
    "torque", "phaseCurrent",
    "power",
    "altitude",
)

/** How the combined graph draws a metric: its own card's color, unit and
 *  smallest span. Speed and temperature take their span from the unit in use. */
private class CombinedStyle(val color: Color, val unit: String, val minSpan: Float, val decimals: Int = 1)

@Composable
private fun combinedStyle(key: String, speedUnit: String, tempUnit: String): CombinedStyle {
    val c = MaterialTheme.appColors
    return when (key) {
        "speed" -> CombinedStyle(c.metricBattery, speedUnit, GraphScale.SPAN_SPEED_KMH)
        "forwardG" -> CombinedStyle(c.metricPosition, "g", GraphScale.SPAN_FORWARD_G, decimals = 2)
        "battery" -> CombinedStyle(c.metricVoltage, "%", GraphScale.SPAN_BATTERY, decimals = 0)
        "temp" -> CombinedStyle(c.metricTemp, tempUnit, GraphScale.SPAN_TEMPERATURE_C)
        "voltage" -> CombinedStyle(c.statusDanger, "V", GraphScale.SPAN_VOLTAGE)
        "current" -> CombinedStyle(c.metricVoltage, "A", GraphScale.SPAN_CURRENT)
        "pwm" -> CombinedStyle(c.metricTemp, "%", GraphScale.SPAN_LOAD)
        "torque" -> CombinedStyle(c.metricPosition, "Nm", GraphScale.SPAN_TORQUE)
        "phaseCurrent" -> CombinedStyle(c.metricPosition, "A", GraphScale.SPAN_PHASE_CURRENT)
        "power" -> CombinedStyle(c.statusDanger, "W", 100f, decimals = 0)
        else -> CombinedStyle(c.metricPosition, "m", 20f)
    }
}

private fun combinedName(key: String) =
    CompareMetric.byKey(key)?.label ?: Res.string.metric_chip_forward_g

/** How long a trip may take to load before the skeleton is shown. */
private const val SKELETON_REVEAL_MS = 120L
// While the open trip is the one still recording, re-read its (still-open) CSV
// this often so the charts and the map trace grow as new samples land. The CSV
// flushes every 10 rows, so the visible data trails the ride by under a flush;
// the live position dot on the map comes straight from GPS and moves smoothly
// regardless of this interval.
private const val LIVE_REFRESH_MS = 3_000L

/**
 * Stat tile keys, in default display order.
 *
 * Declared here as well as built inline with their content, so the loading
 * skeleton can lay out the rider's actual tiles before any trip data exists.
 * Visibility and order come from settings, not from the ride.
 */
private val TILE_KEYS_DEFAULT = listOf(
    "distance", "duration", "points", "topSpeed", "avgSpeed", "avgMoving",
    "battery", "batteryRange", "voltage", "maxTemp", "maxPwm",
    "energy", "consumption", "maxCurrent", "maxPower",
    "maxTorque", "maxPhaseCurrent",
)

/**
 * Stat tiles that ship OFF, opt-in via the customizer. Same reasoning as
 * [EXTRA_CHART_KEYS]: the tripHiddenTiles store records only what was HIDDEN, so
 * it can't express "new and off until asked for". These live in the inverted
 * tripExtraTiles store instead. `batteryRange` is the combined-trip-friendly
 * start->end readout.
 */
private val EXTRA_TILE_KEYS = setOf(
    "batteryRange", "energy", "consumption", "maxTorque", "maxPhaseCurrent",
)

/**
 * The graphs that start switched OFF.
 *
 * They need a separate settings key from the rest, because the hidden-charts CSV
 * records only what was HIDDEN: a key absent from it shows, so listing new keys
 * there would have made every new graph appear unannounced for every rider on
 * upgrade. The rider sees one list either way, the difference is only which
 * store the switch writes to.
 */
internal val EXTRA_CHART_KEYS = setOf(
    "combined", "forwardG",
    "speedSmooth", "batterySmooth", "currentSmooth", "pwmSmooth", "power", "altitude",
    "torque", "phaseCurrent", "batteryEnvelope",
)

/**
 * Smart battery / voltage summary for a trip, computed over a validity mask.
 *
 * All values are RAW metric units (battery %, voltage V). Display-side unit
 * conversion happens in the screen, consistent with the rest of the summary.
 */
data class TripBatteryStats(
    val batteryMax: Int,
    val batteryMin: Int,
    val batteryConsumption: Int,
    /** First valid battery reading (the session's true start %). Unlike
     *  [batteryMax] this survives a mid-trip charge or regen: for a combined
     *  trip that recharged between segments, the start is the earliest
     *  segment's start, not the highest sample. */
    val batteryStart: Int,
    /** Last valid battery reading before the end-of-trip cliff (true end %). */
    val batteryEnd: Int,
    /** Total percent drained = sum of downward steps across valid samples.
     *  Equals [batteryStart] - [batteryEnd] for a monotonic ride; for a
     *  combined trip with a mid-charge it counts the real energy used
     *  instead of pretending the recharge never happened. */
    val batteryDrained: Int,
    val voltageMax: Float,
    val voltageMin: Float,
    /** Peak PWM / motor load (%) over valid non-NaN points. NaN when the trip has no PWM data. */
    val maxPwm: Float,
    /** Peak current (A) drawn while riding, over valid non-NaN points, as a
     *  positive number whatever sign the wheel family puts on it. NaN when the
     *  trip has no current data. */
    val maxCurrent: Float,
    /** Peak power drawn (W = voltage * current) over valid points with non-NaN
     *  current, oriented like [maxCurrent]. NaN when no current data. */
    val maxPower: Float,
    /** Peak torque (Nm) over valid samples; NaN when the trip has none. */
    val maxTorque: Float,
    /** Peak phase current (A) over valid samples; NaN when the trip has none. */
    val maxPhaseCurrent: Float
)

/**
 * Computes battery and voltage extremes over a validity mask, walking the
 * trip's data points in time order.
 *
 * Two filters apply:
 *
 *  1. **End-of-trip trim** ([trimEndIndex]). Anything from a voltage-cliff
 *     onward is excluded entirely. The cliff catches BLE-frozen disconnect
 *     tails (last frame echoes for minutes at a sagged voltage) AND wheel
 *     power-off capacitor discharges (controller's V rail collapses ~80 V
 *     in seconds and then sticks at a fake-low value while the pack is
 *     still healthy). Both used to poison voltage min, battery min, and
 *     peak power downward without it. Cliff = one-sample voltage drop
 *     ≥ 5 % of the prior reading while current is light (<5 A or NaN);
 *     gated to the trip's second half so a wheel still settling after
 *     boot doesn't trigger it.
 *
 *  2. **Per-sample glitch mask**. A point inside the kept range is
 *     additionally invalid when `battery <= 0` / `voltage <= 0`, or when
 *     `battery` dropped more than 10 percentage points below the last
 *     valid sample (physically impossible at ~1 Hz). Regen-driven upward
 *     jumps always accepted; `lastValidBattery` only advances on valid
 *     points.
 *
 *     The mask trusts its first sample, so a trip that opens on a stale
 *     reading (another wheel's frozen numbers logged before this wheel
 *     connected) would reject the whole real ride. When more samples are
 *     rejected than accepted, the anchor was the outlier: the walk starts
 *     again at the first rejected sample. A short sag under load stays a
 *     minority and is still ignored.
 *
 * Battery max/min, voltage max/min, and peak PWM/current/power are reduced
 * over the kept-and-valid points. NaN PWM/current samples are skipped for
 * their respective peak; when a trip has no data at all for a column the
 * corresponding peak stays NaN and the screen renders a "--" placeholder.
 * Current and power peaks are taken in the direction the ride drew power:
 * some families report motoring current as negative, and a signed max there
 * returned the small regen peak.
 *
 * Degenerate fallback: when no point survives both filters, the raw min/max
 * over all points is used so the card still shows something instead of crashing.
 */
internal fun computeBatteryStats(points: List<TripDataPoint>): TripBatteryStats {
    if (points.isEmpty()) {
        return TripBatteryStats(0, 0, 0, 0, 0, 0, 0f, 0f, Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN)
    }

    val endIdx = trimEndIndex(points)
    val ridePoints = if (endIdx in 1 until points.size) points.subList(0, endIdx) else points

    var walk = BatteryWalk.run(ridePoints, 0)
    // A stale opening anchor rejects most of the ride; restart past it. Each
    // retry starts strictly later, and a couple cover any realistic file.
    repeat(3) {
        val restartAt = walk.firstRejectedIndex
        if (walk.rejected > walk.accepted && restartAt > walk.startIndex) {
            walk = BatteryWalk.run(ridePoints, restartAt)
        }
    }
    val validBatteries = walk.validBatteries
    val validVoltages = walk.validVoltages
    val lastValidBattery = walk.lastValidBattery
    val firstValidBattery = walk.firstValidBattery
    val drained = walk.drained
    val maxPwm = walk.maxPwm
    val maxTorque = walk.maxTorque
    val maxPhaseCurrent = walk.maxPhaseCurrent
    // A ride draws more than it regenerates, so the sign the current sums to
    // is the family's motoring direction (same inference as ChargeEnergy).
    val motoringNegative = walk.currentSum < 0.0
    val maxCurrent = if (motoringNegative) -walk.minCurrent else walk.maxCurrent
    val maxPower = if (motoringNegative) -walk.minPower else walk.maxPower

    if (validBatteries.isEmpty()) {
        // Degenerate trip: fall back to raw extremes, don't crash.
        val rawBatMax = points.maxOf { it.battery }
        val rawBatMin = points.minOf { it.battery }
        val rawVoltMax = points.maxOf { it.voltage }
        val rawVoltMin = points.minOf { it.voltage }
        return TripBatteryStats(
            batteryMax = rawBatMax,
            batteryMin = rawBatMin,
            batteryConsumption = (rawBatMax - rawBatMin).coerceAtLeast(0),
            batteryStart = points.first().battery,
            batteryEnd = points.last().battery,
            batteryDrained = (points.first().battery - points.last().battery).coerceAtLeast(0),
            voltageMax = rawVoltMax,
            voltageMin = rawVoltMin,
            maxPwm = maxPwm,
            maxCurrent = maxCurrent,
            maxPower = maxPower,
            maxTorque = maxTorque,
            maxPhaseCurrent = maxPhaseCurrent
        )
    }

    val batMax = validBatteries.max()
    val batMin = validBatteries.min()
    return TripBatteryStats(
        batteryMax = batMax,
        batteryMin = batMin,
        batteryConsumption = (batMax - batMin).coerceAtLeast(0),
        batteryStart = firstValidBattery ?: batMax,
        batteryEnd = lastValidBattery ?: batMin,
        batteryDrained = drained,
        voltageMax = validVoltages.max(),
        voltageMin = validVoltages.min(),
        maxPwm = maxPwm,
        maxCurrent = maxCurrent,
        maxPower = maxPower,
        maxTorque = maxTorque,
        maxPhaseCurrent = maxPhaseCurrent
    )
}

/** One time-ordered pass of the glitch mask from [startIndex], with every
 *  running extreme [computeBatteryStats] needs. Current and power keep both
 *  ends so the caller can orient them once the motoring direction is known. */
private class BatteryWalk private constructor(val startIndex: Int) {
    val validBatteries = mutableListOf<Int>()
    val validVoltages = mutableListOf<Float>()
    var lastValidBattery: Int? = null
    // start = first valid sample, end = last valid sample (before the cliff),
    // drained = sum of downward steps so a mid-charge counts honestly.
    var firstValidBattery: Int? = null
    var drained = 0
    var maxPwm = Float.NaN
    var maxCurrent = Float.NaN
    var minCurrent = Float.NaN
    var maxPower = Float.NaN
    var minPower = Float.NaN
    var currentSum = 0.0
    var maxTorque = Float.NaN
    var maxPhaseCurrent = Float.NaN
    /** Samples with a real battery and voltage that the mask kept / dropped. */
    var accepted = 0
    var rejected = 0
    var firstRejectedIndex = -1

    companion object {
        fun run(points: List<TripDataPoint>, startIndex: Int): BatteryWalk {
            val w = BatteryWalk(startIndex)
            for (i in startIndex until points.size) w.take(points[i], i)
            return w
        }

        private fun maxNaN(a: Float, b: Float) = if (a.isNaN()) b else maxOf(a, b)
        private fun minNaN(a: Float, b: Float) = if (a.isNaN()) b else minOf(a, b)
    }

    private fun take(p: TripDataPoint, index: Int) {
        if (p.battery <= 0 || p.voltage <= 0f) return
        val anchor = lastValidBattery
        if (anchor != null && p.battery < anchor - 10) {
            rejected++
            if (firstRejectedIndex < 0) firstRejectedIndex = index
            return
        }
        accepted++
        if (firstValidBattery == null) firstValidBattery = p.battery
        if (anchor != null && p.battery < anchor) drained += anchor - p.battery
        validBatteries.add(p.battery)
        validVoltages.add(p.voltage)
        lastValidBattery = p.battery
        if (!p.pwm.isNaN()) maxPwm = maxNaN(maxPwm, p.pwm)
        if (!p.current.isNaN()) {
            maxCurrent = maxNaN(maxCurrent, p.current)
            minCurrent = minNaN(minCurrent, p.current)
            currentSum += p.current
            val power = p.voltage * p.current
            maxPower = maxNaN(maxPower, power)
            minPower = minNaN(minPower, power)
        }
        // != 0f: families that never report these write zero columns,
        // and "max 0.0 Nm" would read as data where there is none.
        if (!p.torque.isNaN() && p.torque != 0f) maxTorque = maxNaN(maxTorque, p.torque)
        if (!p.phaseCurrent.isNaN() && p.phaseCurrent != 0f) {
            maxPhaseCurrent = maxNaN(maxPhaseCurrent, p.phaseCurrent)
        }
    }
}

/** Returns the index where a trip-end voltage cliff begins, or `points.size`
 *  if no cliff was found. A cliff is a one-sample voltage drop ≥ 5 % of the
 *  prior valid voltage while current is light (|I| < 5 A or NaN). Caller
 *  excludes the cliff sample and everything after it from trip stats.
 *
 *  Two real cases this catches:
 *   - Wheel power-off: the controller's V rail capacitors discharge ~80 V
 *     to ~14 V over five seconds at zero current, then the BLE freezes its
 *     last frame for a couple of minutes while the rider walks away. The
 *     pack itself never dropped, using those frames in voltage min /
 *     battery min reports a fake catastrophic drain.
 *   - BLE-frozen disconnect tail: the last good frame echoes for many
 *     seconds with no current and an artificially-low voltage. Same
 *     symptom in stats.
 *
 *  Gated to the trip's second half so the wheel's normal post-boot voltage
 *  settling doesn't trigger it; gated to light current so a normal sag dip
 *  during an acceleration is preserved. Trips shorter than 30 samples skip
 *  the check entirely, there's not enough data for the half-gate to mean
 *  anything. */
private fun trimEndIndex(points: List<TripDataPoint>): Int {
    if (points.size < TRIM_MIN_TRIP_SAMPLES) return points.size
    val half = points.size / 2
    var lastValidV = 0f
    for (i in points.indices) {
        val v = points[i].voltage
        if (v <= 0f) continue
        if (i > half && lastValidV > 0f) {
            val dropFrac = (lastValidV - v) / lastValidV
            val current = points[i].current
            val lightCurrent = current.isNaN() || kotlin.math.abs(current) < TRIM_LIGHT_CURRENT_A
            if (dropFrac >= TRIM_CLIFF_DROP_FRAC && lightCurrent) {
                return i
            }
        }
        lastValidV = v
    }
    return points.size
}

private const val TRIM_MIN_TRIP_SAMPLES: Int = 30
private const val TRIM_CLIFF_DROP_FRAC: Float = 0.05f
private const val TRIM_LIGHT_CURRENT_A: Float = 5f

/** How long a speed must be held to count as the trip's top speed. */
private const val SUSTAINED_TOP_SPEED_MS: Double = 2000.0

/**
 * Top speed the wheel actually *held* for ~[SUSTAINED_TOP_SPEED_MS], not a lone
 * GPS/sensor spike. Slides a window of [windowSamples] across the speed series
 * and takes the window MINIMUM (every sample in the window must be at least this
 * fast to qualify), then returns the max over all windows. A one- or two-sample
 * spike can't survive, because any window covering it also covers its slower
 * neighbours. Falls back to the plain peak for trips too short to fill a window.
 * O(n) via a monotonic deque of window-minimum candidates.
 */
internal fun sustainedTopSpeed(speeds: List<Float>, windowSamples: Int): Float {
    if (speeds.isEmpty()) return 0f
    val w = windowSamples.coerceIn(1, speeds.size)
    if (w <= 1) return speeds.maxOrNull() ?: 0f
    var best = 0f
    val dq = ArrayDeque<Int>()  // indices; the speeds at them strictly increasing from front
    for (i in speeds.indices) {
        while (dq.isNotEmpty() && speeds[dq.last()] >= speeds[i]) dq.removeLast()
        dq.addLast(i)
        if (dq.first() <= i - w) dq.removeFirst()
        if (i >= w - 1) best = maxOf(best, speeds[dq.first()])
    }
    return best
}

/**
 * A chart's series, computed twice from one rule: over the visible (trimmed)
 * points for the line, and over the whole ride for the y-axis.
 *
 * The vertical scale belongs to the trip, not to the section being looked at,
 * so a trim or a zoom slides a window over the data instead of restretching
 * the chart around whatever is left. On an untrimmed trip both are the same
 * list ([TripTrim.apply] hands back the original instance), so it costs one
 * pass, not two.
 *
 * Both are remembered because the enclosing chart lambda re-runs on every
 * window change: re-mapping twenty thousand rows per pinch frame, fifteen
 * charts over, is exactly what this screen cannot afford.
 */
@Composable
private fun rememberChartSeries(
    visible: List<TripDataPoint>,
    full: List<TripDataPoint>,
    vararg keys: Any?,
    build: (List<TripDataPoint>) -> List<Float>,
): Pair<List<Float>, List<Float>> {
    val shown = remember(visible, *keys) { build(visible) }
    val scale = if (visible === full) shown else remember(full, *keys) { build(full) }
    return shown to scale
}

/**
 * Placeholder shown while a trip's CSV is being read.
 *
 * Mirrors the real portrait layout, stat tiles above a map above chart cards, so the
 * screen does not jump when the data lands. A slow shimmer travels across the
 * blocks to say "working", which a static grey layout does not.
 *
 * Deliberately not the "no data" message: that means the trip is empty, and
 * showing it while a perfectly good long ride loads reads as an error.
 */
@Composable
private fun TripDetailSkeleton(
    /** Visible stat tiles, laid out in rows of three like the real ones. */
    tileCount: Int,
    /** Visible graph cards. */
    chartCount: Int,
    /** Which of them is the taller combined graph, or -1. */
    combinedAt: Int,
    /** Metrics on the combined graph, each a row of numbers. */
    combinedRows: Int,
    modifier: Modifier = Modifier,
) {
    val shimmer = rememberInfiniteTransition(label = "trip-skeleton")
    // Travels well past 1f so there is a pause between sweeps rather than a
    // relentless strobe.
    val progress by shimmer.animateFloat(
        initialValue = -0.4f,
        targetValue = 1.8f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "trip-skeleton-sweep",
    )
    val base = MaterialTheme.appColors.textPrimary.copy(alpha = 0.07f)
    val highlight = MaterialTheme.appColors.textPrimary.copy(alpha = 0.14f)

    @Composable
    fun Block(height: Dp, modifier: Modifier = Modifier, corner: Dp = 12.dp) {
        BoxWithConstraints(modifier.height(height).clip(RoundedCornerShape(corner))) {
            val w = with(LocalDensity.current) { maxWidth.toPx() }
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(base, highlight, base),
                            startX = (progress - 0.4f) * w,
                            endX = (progress + 0.4f) * w,
                        )
                    )
            )
        }
    }

    // Same order and metrics as the real portrait body: the date line, the stat
    // tiles in rows of three, the 250dp map, then one card per graph.
    Column(
        modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(12.dp))
        Block(18.dp, Modifier.fillMaxWidth(0.55f), corner = 6.dp)   // date range
        Spacer(Modifier.height(12.dp))

        // Tiles: 10dp corners and the same 8dp gaps as SummaryCard, with a short
        // final row padded by spacers so the widths stay uniform.
        // The height is the real card's, built the same way: 10dp padding top
        // and bottom, an 11sp one-line label (a ~13sp line box), and the 19sp
        // value slot - in sp so the skeleton follows the rider's font scale
        // exactly like the cards, and the screen does not shift when the data
        // lands.
        val tileHeight = 20.dp + with(LocalDensity.current) { 32.sp.toDp() }
        val rows = (tileCount + 2) / 3
        repeat(rows) { row ->
            if (row > 0) Spacer(Modifier.height(8.dp))
            val inRow = minOf(3, tileCount - row * 3)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(inRow) { Block(tileHeight, Modifier.weight(1f), corner = 10.dp) }
                repeat(3 - inRow) { Spacer(Modifier.weight(1f)) }
            }
        }

        Spacer(Modifier.height(8.dp))
        Block(16.dp, Modifier.fillMaxWidth(0.22f), corner = 6.dp)   // "Route" caption
        Spacer(Modifier.height(4.dp))
        Block(250.dp, Modifier.fillMaxWidth())                      // map

        Spacer(Modifier.height(16.dp))
        // The real card's height, built from the card's own metrics: padding
        // top and bottom, the two rows of numbers, the gap, the plot and its
        // time strip. It was a
        // flat 150dp, which drew every graph slot taller than the graph that
        // replaced it, so the whole column shifted up as the data landed.
        val chartHeight = CHART_CARD_PADDING * 2 + CHART_TITLE_GAP + CHART_PLOT_HEIGHT + CHART_AXIS_HEIGHT + CHART_STATS_PADDING * 2 +
            with(LocalDensity.current) { CHART_VALUE_LINE.toDp() + CHART_STATS_LINE.toDp() }
        val combinedHeight = CHART_CARD_PADDING * 2 + COMBINED_TITLE_HEIGHT + CHART_TITLE_GAP + COMBINED_PLOT_HEIGHT + CHART_AXIS_HEIGHT +
            (with(LocalDensity.current) { CHART_STATS_LINE.toDp() } + CHART_STATS_PADDING * 2 + COMBINED_ROW_GAP) * combinedRows
        repeat(chartCount) { i ->
            if (i > 0) Spacer(Modifier.height(12.dp))
            Block(if (i == combinedAt) combinedHeight else chartHeight, Modifier.fillMaxWidth(), corner = 10.dp)
        }
        Spacer(Modifier.height(16.dp))
    }
}

/**
 * Top-bar funnel, carrying two states that are genuinely independent: whether
 * the trim bar is open, and whether a trim is actually applied. A trim survives
 * closing the bar, so one signal cannot stand for both.
 *
 * Open shows as a selected container behind the icon, the standard toggle
 * appearance. Applied shows as a filled glyph plus a tint, so the icon still
 * says "this trip is filtered" on its own once the bar is closed, and says it
 * by shape as well as by colour.
 *
 * Material has no funnel-with-marker glyph, and a Badge dot was tried here: at
 * top-bar size it touches the funnel's edge in the same colour and reads as a
 * lump on the glyph rather than a marker. Filled against outlined is the
 * clearer signal.
 */
@Composable
private fun TrimAction(trimmed: Boolean, open: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val appColors = MaterialTheme.appColors
    IconButton(
        onClick = onClick,
        enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = if (open) appColors.primary.copy(alpha = 0.15f) else Color.Transparent,
            contentColor = if (trimmed || open) appColors.primary else LocalContentColor.current,
            // Custom contentColor above replaces the defaults factory's
            // disabled derivation, so grey out explicitly like a stock button.
            disabledContentColor = appColors.textDisabled,
        ),
    ) {
        Icon(
            if (trimmed) Icons.Filled.FilterAlt else Icons.Outlined.FilterAlt,
            contentDescription = stringResource(Res.string.trip_trim),
        )
    }
}

/** Compare with another trip. Tinted while a comparison is on, like the trim funnel. */
@Composable
private fun CompareAction(active: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val appColors = MaterialTheme.appColors
    IconButton(
        onClick = onClick,
        enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(
            contentColor = if (active) appColors.primary else LocalContentColor.current,
            disabledContentColor = appColors.textDisabled,
        ),
    ) {
        // On while comparing, so a tap turns it off (the strip edits it).
        Icon(
            Icons.Default.CompareArrows,
            contentDescription = stringResource(if (active) Res.string.trip_compare_stop else Res.string.trip_compare),
        )
    }
}

/**
 * Each tile's number for a slice of a ride, in raw units, measured the way the
 * tiles measure it. Used only when comparing, to put trip B's value (or B - A)
 * under each tile, so both sides are counted by the same rules.
 */
private fun compareTileNumbers(
    points: List<TripDataPoint>,
    metrics: TripCsv.Metrics,
    distanceKm: Float,
): Map<String, Float> {
    if (points.isEmpty()) return emptyMap()
    val durationS = if (metrics.valid) metrics.durationMs / 1000 else 0L
    val n = points.size
    val window = if (n >= 2 && durationS > 0)
        kotlin.math.ceil(SUSTAINED_TOP_SPEED_MS / (durationS * 1000.0 / (n - 1))).toInt().coerceIn(2, n)
    else 1
    val speeds = points.map { it.speed }
    val moving = speeds.filter { it > 1f }
    val stats = computeBatteryStats(points)
    val energy = com.eried.eucplanet.data.repository.ChargeEnergy.rideEnergy(
        points.mapNotNull { p -> TripCsv.parseDate(p.date)?.let { Triple(it, p.voltage, p.current) } }
    ).netWh
    val maxTemp = points.map { it.temperature }
        .filter { com.eried.eucplanet.util.MetricSanity.isPlausibleTempC(it) }.maxOrNull()
    return buildMap {
        put("distance", distanceKm)
        put("duration", durationS.toFloat())
        put("points", n.toFloat())
        put("topSpeed", sustainedTopSpeed(speeds, window))
        put("avgSpeed", speeds.average().toFloat())
        if (moving.isNotEmpty()) put("avgMoving", moving.average().toFloat())
        put("battery", stats.batteryConsumption.toFloat())
        put("batteryRange", stats.batteryDrained.toFloat())
        put("voltage", stats.voltageMin)
        maxTemp?.let { put("maxTemp", it) }
        put("maxPwm", stats.maxPwm)
        if (energy > 0f) put("energy", energy)
        if (energy > 0f && distanceKm > 0.05f) put("consumption", energy / distanceKm)
        put("maxCurrent", stats.maxCurrent)
        put("maxPower", stats.maxPower)
        put("maxTorque", stats.maxTorque)
        put("maxPhaseCurrent", stats.maxPhaseCurrent)
    }.filterValues { !it.isNaN() }
}

/** [compareTileNumbers] in the rider's units, as the tile text, optionally signed. */
private fun formatCompareTile(
    key: String,
    raw: Float,
    signed: Boolean,
    distanceUnit: String,
    speedUnitLabel: String,
    distanceUnitLabel: String,
    tempUnitLabel: String,
): String {
    val u = com.eried.eucplanet.util.Units
    fun f(pattern: String, v: Float, vararg rest: Any) =
        (if (signed) pattern.replaceFirst("%.", "%+.") else pattern).format(v, *rest)
    return when (key) {
        "distance" -> f("%.1f %s", raw, distanceUnitLabel)
        "duration" -> (if (signed) (if (raw < 0) "-" else "+") else "") +
            u.humanDuration(kotlin.math.abs(raw).toLong())
        "points" -> f("%.0f", raw)
        "topSpeed", "avgSpeed", "avgMoving" -> f("%.0f %s", raw, speedUnitLabel)
        "battery", "batteryRange", "maxPwm" -> f("%.0f%%", raw)
        "voltage" -> f("%.1f V", raw)
        "maxTemp" -> f("%.0f%s", raw, tempUnitLabel)
        "energy" -> f("%.0f Wh", raw)
        "consumption" -> f("%.0f Wh/%s", raw / u.distance(1f, distanceUnit), distanceUnitLabel)
        "maxCurrent", "maxTorque" -> f("%.1f %s", raw, if (key == "maxTorque") "Nm" else "A")
        "maxPower" -> f("%.0f W", raw)
        "maxPhaseCurrent" -> f("%.0f A", raw)
        else -> f("%.1f", raw)
    }
}

/** Converts a raw tile number to display units before A and B are compared. */
private fun compareTileDisplay(key: String, raw: Float, speedUnit: String, distanceUnit: String, tempUnit: String): Float {
    val u = com.eried.eucplanet.util.Units
    return when (key) {
        "distance" -> u.distance(raw, distanceUnit)
        "topSpeed", "avgSpeed", "avgMoving" -> u.speed(raw, speedUnit)
        "maxTemp" -> u.temperature(raw, tempUnit)
        else -> raw
    }
}
