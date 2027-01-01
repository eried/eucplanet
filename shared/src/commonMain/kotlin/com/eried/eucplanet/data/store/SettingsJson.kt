package com.eried.eucplanet.data.store

import com.eried.eucplanet.data.model.BatteryPercentSettings
import com.eried.eucplanet.data.model.HudDisplaySettings
import com.eried.eucplanet.data.model.ProximityLockSettings
import com.eried.eucplanet.data.model.ApplyWhenIds
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.model.HudDiscoveryMode
import com.eried.eucplanet.platform.JSONArray
import com.eried.eucplanet.platform.JSONObject

/**
 * Hand-written AppSettings <-> JSON mapping used by both the on-disk settings
 * store ([SettingsStore]) and the export/restore feature ([com.eried.eucplanet.data.sync.SyncManager]).
 *
 * Includes every persistent field so [SettingsStore] round-trips them, the
 * backup writer in SyncManager scrubs device-specific fields (BLE addresses,
 * SAF folder URI, last-backup timestamp) with [stripDeviceBindings] before
 * writing the cross-device backup file.
 *
 * Read path uses [base] as the floor so unknown / older payloads just keep
 * the current default, adding a new AppSettings field never breaks restore.
 */
object SettingsJson {

    /** Marks a blob written after the reroute retune; older blobs get [retuneReroute]. */
    private const val REROUTE_RETUNED_KEY = "navRerouteRetuned"

    /**
     * Rerouting used to wait 8 s before showing off-route and 22 s before
     * asking for a new route. Every blob stores every knob, so an install
     * that never touched them would keep the slow values forever. Move the
     * old defaults to the current ones once; a value the rider changed stays.
     */
    internal fun retuneReroute(
        a: com.eried.eucplanet.data.model.AdvancedSettings,
    ): com.eried.eucplanet.data.model.AdvancedSettings {
        val defaults = com.eried.eucplanet.data.model.AdvancedSettings()
        return a.copy(
            navOffRouteGraceMs = if (a.navOffRouteGraceMs == 8000) defaults.navOffRouteGraceMs else a.navOffRouteGraceMs,
            navRerouteAfterMs = if (a.navRerouteAfterMs == 22000) defaults.navRerouteAfterMs else a.navRerouteAfterMs,
        )
    }

    /**
     * Returns a copy of [s] with every device-specific binding nulled out so
     * the resulting JSON is safe to share between phones. Used by the backup
     * file writer; the on-disk DataStore blob keeps the full object so the
     * folder picker, paired Flic addresses, etc. survive an app restart.
     */
    fun stripDeviceBindings(s: AppSettings): AppSettings = s.copy(
        share = s.share.copy(deviceSecret = ""),
        lastDeviceAddress = null,
        lastDeviceName = null,
        bluetooth = com.eried.eucplanet.data.model.BluetoothDevicesSettings(),
        flic1Address = null,
        flic2Address = null,
        flic3Address = null,
        flic4Address = null,
        externalGpsAddress = null,
        externalGpsName = null,
        externalGpsSource = null,
        radarAddress = null,
        radarName = null,
        radarVendor = null,
        // A rider's tyre caps are their hardware, like their Flics and their
        // radar. A settings file shared with someone else must not carry the
        // addresses, and a backup restored on a second phone must not pair it
        // to sensors that are not on that phone's wheel.
        tpms = s.tpms.copy(pairedAddress = null, pairedAddresses = emptyList()),
        // The paired glasses are this phone's too. Their options (the two
        // numbers, turns) travel; which pair, and whether it is linked, do not.
        engoHud = s.engoHud.copy(enabled = false, pairedAddress = null, pairedName = null),
        syncFolderUri = null,
        // Don't write the live Dropbox link into a backup / portable settings
        // file -- it's device + account state, and an access token shouldn't sit
        // in a shared file. fromJson keeps the device's current values anyway.
        dropboxAccessToken = "",
        dropboxRefreshToken = "",
        dropboxAccessTokenExpiresAt = 0L,
        dropboxAccountLabel = "",
        dropboxLastSyncAt = 0L,
        dropboxSettingsBaseHash = "",
        // Sync bookkeeping: this phone's progress, not a preference. Carried
        // across it would show another phone's warning or start a download
        // nobody asked for, and since it changes on every pass it made the
        // settings look edited when nobody touched them.
        dropboxSyncPending = false,
        dropboxPullRequested = false,
        dropboxPendingCount = 0,
        dropboxSyncTotal = 0,
        folderConflictCount = 0,
    )

    fun toJson(s: AppSettings): JSONObject = JSONObject().apply {
        // Device-binding fields. Persisted locally; SyncManager nulls these
        // via [stripDeviceBindings] before writing the cross-device backup.
        put("lastDeviceAddress", s.lastDeviceAddress)
        put("lastDeviceName", s.lastDeviceName)
        // Only written when there is one, so a stripped file leaves the key
        // out and an import keeps this phone's own list.
        s.bluetooth.addedMs?.let { m ->
            put("btAddedMs", JSONObject().apply { m.forEach { (a, t) -> put(a, t) } })
        }
        if (s.bluetooth.knownWheels.isNotEmpty()) put("knownWheels", JSONArray().apply {
            s.bluetooth.knownWheels.forEach { w ->
                put(JSONObject().apply {
                    put("address", w.address)
                    w.name?.let { put("name", it) }
                    w.protocol?.let { put("protocol", it) }
                    put("lastConnectedMs", w.lastConnectedMs)
                })
            }
        })
        put("flic1Address", s.flic1Address)
        put("flic2Address", s.flic2Address)
        put("flic3Address", s.flic3Address)
        put("flic4Address", s.flic4Address)
        put("externalGpsAddress", s.externalGpsAddress)
        put("externalGpsName", s.externalGpsName)
        put("externalGpsSource", s.externalGpsSource)
        put("radarAddress", s.radarAddress)
        put("radarName", s.radarName)
        put("radarVendor", s.radarVendor)
        put("radarShowOverlay", s.radarShowOverlay)
        put("radarOverlaySide", s.radarOverlaySide)
        put("syncFolderUri", s.syncFolderUri)

        // eucstats online upload. Only the on/off toggle ships in settings.
        // The store_id lives in `eucstats_riderid.txt`; profile fields
        // (display name, flag, consent, registered-at, stats) live on the
        // server and are fetched on demand.
        put("onlineUploadEnabled", s.onlineUploadEnabled)

        put("tiltbackSpeedKmh", s.tiltbackSpeedKmh)
        put("alarmSpeedKmh", s.alarmSpeedKmh)
        put("safetyTiltbackKmh", s.safetyTiltbackKmh)
        put("safetyAlarmKmh", s.safetyAlarmKmh)
        put("speedCalibrationOffsetPct", s.speedCalibrationOffsetPct)
        put("autoConnect", s.autoConnect)
        put("wheelNameDisplay", s.wheelNameDisplay)
        put("voiceEnabled", s.voiceEnabled)
        put("voicePeriodicEnabled", s.voicePeriodicEnabled)
        put("voiceAnnounceWhen", s.voiceAnnounceWhen)
        put("voiceAnnounceRequireExternal", s.voiceAnnounceRequireExternal)
        put("voiceIntervalSeconds", s.voiceIntervalSeconds)
        put("voiceSpeechRate", s.voiceSpeechRate)
        put("voiceVolumePercent", s.voiceVolumePercent)
        put("voiceLocale", s.voiceLocale)
        put("voiceName", s.voiceName)
        put("voiceLocaleOverridden", s.voiceLocaleOverridden)
        put("voiceAudioFocus", s.voiceAudioFocus)
        put("voiceOutputChannel", s.voiceOutputChannel)
        put("voiceReportSpeed", s.voiceReportSpeed)
        put("voiceReportBattery", s.voiceReportBattery)
        put("voiceReportTemp", s.voiceReportTemp)
        put("voiceReportPwm", s.voiceReportPwm)
        put("voiceReportDistance", s.voiceReportDistance)
        put("voiceReportTime", s.voiceReportTime)
        put("voiceReportNavigation", s.voiceReportNavigation)
        put("voiceReportPhoneBattery", s.voiceReportPhoneBattery)
        put("triggerReportSpeed", s.triggerReportSpeed)
        put("triggerReportBattery", s.triggerReportBattery)
        put("triggerReportTemp", s.triggerReportTemp)
        put("triggerReportPwm", s.triggerReportPwm)
        put("triggerReportDistance", s.triggerReportDistance)
        put("triggerReportTime", s.triggerReportTime)
        put("triggerReportNavigation", s.triggerReportNavigation)
        put("triggerReportPhoneBattery", s.triggerReportPhoneBattery)
        put("voiceReportRecording", s.voiceReportRecording)
        put("triggerReportRecording", s.triggerReportRecording)
        put("voiceReportOrder", s.voiceReportOrder)
        put("accelSplit", JSONObject().apply {
            put("enabled", s.accelSplit.enabled)
            put("increment", s.accelSplit.increment)
            put("minSpeed", s.accelSplit.minSpeed)
            put("compareToPrevious", s.accelSplit.compareToPrevious)
            put("compareToBest", s.accelSplit.compareToBest)
            put("direction", s.accelSplit.direction)
        })
        put("mediaControl", JSONObject().apply {
            put("pauseEnabled", s.mediaControl.pauseEnabled)
            put("pauseBelowKmh", s.mediaControl.pauseBelowKmh)
            put("resumeEnabled", s.mediaControl.resumeEnabled)
            put("resumeAboveKmh", s.mediaControl.resumeAboveKmh)
            put("requireExternalOutput", s.mediaControl.requireExternalOutput)
        })
        put("share", JSONObject().apply {
            put("trailMinutes", s.share.trailMinutes); put("shareStatsDefault", s.share.shareStatsDefault)
            put("lastIdentityMode", s.share.lastIdentityMode); put("lastSessionName", s.share.lastSessionName)
            put("relayUrl", s.share.relayUrl)
            put("deviceSecret", s.share.deviceSecret)
        })
        put("tpms", JSONObject().apply {
            put("pairedAddress", s.tpms.pairedAddress)
            put("pairedAddresses", JSONArray(s.tpms.pairedAddresses))
            put("pressureUnit", s.tpms.pressureUnit)
        })
        put("batteryPercent", JSONObject().apply {
            put("mode", s.batteryPercent.mode)
            put("minimumCellVoltageMv", s.batteryPercent.minimumCellVoltageMv)
            put("maximumCellVoltageMv", s.batteryPercent.maximumCellVoltageMv)
            put("seriesCells", s.batteryPercent.seriesCells)
            put("capacityWh", s.batteryPercent.capacityWh)
        })
        put("horn", JSONObject().apply {
            put("mode", s.horn.mode)
            put("soundName", s.horn.soundName)
            put("headphonesOnly", s.horn.headphonesOnly)
            put("beepVolumeBySpeed", s.horn.beepVolumeBySpeed)
            put("beepVolumeStopped", s.horn.beepVolumeStopped)
            put("beepVolumeRiding", s.horn.beepVolumeRiding)
        })
        put("proximityLock", JSONObject().apply {
            put("lockEnabled", s.proximityLock.lockEnabled)
            put("lockBelowDbm", s.proximityLock.lockBelowDbm)
            put("unlockAboveDbm", s.proximityLock.unlockAboveDbm)
            put("unlockWhen", s.proximityLock.unlockWhen)
        })
        put("announceWheelLock", s.announceWheelLock)
        put("announceLights", s.announceLights)
        put("announceRecording", s.announceRecording)
        put("announceConnection", s.announceConnection)
        put("announceGps", s.announceGps)
        put("announceSafetyMode", s.announceSafetyMode)
        put("announceWelcome", s.announceWelcome)
        put("welcomeTutorialSeen", s.welcomeTutorialSeen)
        put("autoRecord", s.autoRecord)
        put("autoRecordStartInMotion", s.autoRecordStartInMotion)
        put("autoRecordStopIdleSeconds", s.autoRecordStopIdleSeconds)
        put("flic1Name", s.flic1Name)
        put("flic1Click", s.flic1Click)
        put("flic1DoubleClick", s.flic1DoubleClick)
        put("flic1Hold", s.flic1Hold)
        put("flic2Name", s.flic2Name)
        put("flic2Click", s.flic2Click)
        put("flic2DoubleClick", s.flic2DoubleClick)
        put("flic2Hold", s.flic2Hold)
        put("flic3Name", s.flic3Name)
        put("flic3Click", s.flic3Click)
        put("flic3DoubleClick", s.flic3DoubleClick)
        put("flic3Hold", s.flic3Hold)
        put("flic4Name", s.flic4Name)
        put("flic4Click", s.flic4Click)
        put("flic4DoubleClick", s.flic4DoubleClick)
        put("flic4Hold", s.flic4Hold)
        put("flicShowOnDashboard", s.flicShowOnDashboard)
        put("lights", JSONObject().apply {
            put("applyWhen", s.lights.applyWhen)
            put("onMinutesBefore", s.lights.onMinutesBefore)
            put("offMinutesAfter", s.lights.offMinutesAfter)
            put("offWhenSlow", s.lights.offWhenSlow)
            put("offBelowKmh", s.lights.offBelowKmh.toDouble())
        })
        put("autoVolumeApplyWhen", s.autoVolumeApplyWhen)
        put("autoVolumeCurve", s.autoVolumeCurve)
        put("autoVolumeBaselinePercent", s.autoVolumeBaselinePercent)
        put("alarmsMuted", s.alarmsMuted)
        put("imperialUnits", s.imperialUnits)
        put("unitSpeed", s.unitSpeed)
        put("unitDistance", s.unitDistance)
        put("unitTemp", s.unitTemp)
        put("unitAltitude", s.unitAltitude)
        put("phoneKeepScreenOn", s.phoneKeepScreenOn)
        put("phoneShowOverLockScreen", s.phoneShowOverLockScreen)
        put("rotateDashboard", s.rotateDashboard)
        put("rotateNavigator", s.rotateNavigator)
        put("rotateOtherScreens", s.rotateOtherScreens)
        put("rotateSettings", s.rotateSettings)
        put("rotateTripDetail", s.rotateTripDetail)
        put("rotateTripList", s.rotateTripList)
        put("tripMapSide", s.tripMapSide)
        put("tripMapType", s.tripMapType)
        put("tripHiddenTiles", s.tripHiddenTiles)
        put("tripTileOrder", s.tripTileOrder)
        put("tripChartOrder", s.tripChartOrder)
        put("tripHiddenCharts", s.tripHiddenCharts)
        put("tripExtraCharts", s.tripExtraCharts)
        put("tripCombinedCharts", s.tripCombinedCharts)
        put("tripExtraTiles", s.tripExtraTiles)
        put("widgetMetrics", s.widget.metrics)
        put("widgetActions", s.widget.actions)
        put("widgetStandaloneActions", s.widget.standaloneActions)
        put("androidAutoMetrics", s.androidAuto.metrics)
        put("androidAutoActions", s.androidAuto.actions)
        put("androidAutoAlarmNotifications", s.androidAuto.alarmNotifications)
        put("navigatorViewMetrics", s.navigatorView.metrics)
        put("navigatorViewNorthUp", s.navigatorView.northUp)
        // Weather group, written as flat keys.
        put("weatherEnabled", s.weather.enabled)
        put("weatherWindowHours", s.weather.windowHours)
        put("weatherOpenExpanded", s.weather.openExpanded)
        put("weatherSource", s.weather.source)
        put("weatherPrefHot", s.weather.prefHot)
        put("weatherPrefCold", s.weather.prefCold)
        put("weatherPrefRain", s.weather.prefRain)
        put("weatherPrefSnow", s.weather.prefSnow)
        put("weatherPrefWind", s.weather.prefWind)
        put("weatherPrefNight", s.weather.prefNight)
        put("weatherPrefGolden", s.weather.prefGolden)
        // Flat keys for a nested group, same as the report toggles above: the
        // file is read by hand and synced between builds, and a nested object
        // would make every older build drop the lot rather than the one key it
        // does not know.
        put("voicePromptCue", s.voiceCommands.promptCue)
        put("voiceUnknownCue", s.voiceCommands.unknownCue)
        put("voiceHeadsetButton", s.voiceCommands.headsetButton)
        put("voiceHeadsetAction", s.voiceCommands.headsetAction)
        put("voiceRecognitionLocale", s.voiceCommands.recognitionLocale)
        put("voiceMusicWhileListening", s.voiceCommands.musicWhileListening)
        put("voiceReportBatteryEst", s.voiceReports.periodicBatteryEst)
        put("triggerReportBatteryEst", s.voiceReports.triggerBatteryEst)
        put("voiceReportRange", s.voiceReports.periodicRange)
        put("triggerReportRange", s.voiceReports.triggerRange)
        put("voiceReportVoltage", s.voiceReports.periodicVoltage)
        put("triggerReportVoltage", s.voiceReports.triggerVoltage)
        put("voiceReportOdometer", s.voiceReports.periodicOdometer)
        put("triggerReportOdometer", s.voiceReports.triggerOdometer)
        put("voiceReportConsumption", s.voiceReports.periodicConsumption)
        put("triggerReportConsumption", s.voiceReports.triggerConsumption)
        put("periodicReportPills", s.voiceReports.periodicPills)
        put("triggerReportPills", s.voiceReports.triggerPills)
        put("triggerReportResetAfter", s.voiceReports.triggerResetAfter)
        put("voiceReportCurrent", s.voiceReports.periodicCurrent)
        put("voiceReportPower", s.voiceReports.periodicPower)
        put("triggerReportCurrent", s.voiceReports.triggerCurrent)
        put("triggerReportPower", s.voiceReports.triggerPower)
        put("compactModeWhen", s.compactModeWhen)
        put("coverCameraCutout", s.coverCameraCutout)
        put("compactSpeedoStyle", s.compactSpeedoStyle)
        put("landscapeSpeedoStyle", s.landscapeSpeedoStyle)
        put("landscapeMirrored", s.landscapeMirrored)
        put("blockUpsideDown", s.blockUpsideDown)
        put("ignoreSystemRotateLock", s.ignoreSystemRotateLock)
        put("navStopsSide", s.navStopsSide)
        put("volumeKeysEnabled", s.volumeKeysEnabled)
        put("volumeUpClick", s.volumeUpClick)
        put("volumeUpHold", s.volumeUpHold)
        put("volumeDownClick", s.volumeDownClick)
        put("volumeDownHold", s.volumeDownHold)
        put("volumeKeysScreenOff", s.volumeKeysScreenOff)
        put("language", s.language)
        put("themeMode", s.themeMode)
        put("accentColor", s.accentColor)
        put("activeThemeName", s.activeThemeName)
        put("themeEditorEnabled", s.themeEditorEnabled)
        put("showGaugeColorBand", s.showGaugeColorBand)
        put("gaugeOrangeThresholdPct", s.gaugeOrangeThresholdPct)
        put("gaugeRedThresholdPct", s.gaugeRedThresholdPct)
        put("hapticFeedback", s.hapticFeedback)
        put("currentDisplayMode", s.currentDisplayMode)
        put("watchKeepScreenOn", s.watchKeepScreenOn)
        put("watchAutoStart", s.watchAutoStart)
        put("watchShowWheelBattery", s.watchShowWheelBattery)
        put("watchShowPhoneBattery", s.watchShowPhoneBattery)
        put("watchShowWatchBattery", s.watchShowWatchBattery)
        put("watchPwmDisplay", s.watchPwmDisplay)
        put("watchShowSpeedUnit", s.watchShowSpeedUnit)
        put("watchShowClock", s.watchShowClock)
        put("watchEnableGpsSpeed", s.watchEnableGpsSpeed)
        put("watchStem1Click", s.watchStem1Click)
        put("watchStem1Hold", s.watchStem1Hold)
        put("watchStem2Click", s.watchStem2Click)
        put("watchStem3Click", s.watchStem3Click)
        put("watchStem2Hold", s.watchStem2Hold)
        put("watchScreen1Click", s.watchScreen1Click)
        put("watchScreen1Hold", s.watchScreen1Hold)
        put("watchScreen2Click", s.watchScreen2Click)
        put("watchScreen2Hold", s.watchScreen2Hold)
        put("watchHapticOnAction", s.watchHapticOnAction)
        put("watchUpdateRate", s.watchUpdateRate)
        // Advanced knobs, flat keys (kept stable for back-compat), registry-driven.
        com.eried.eucplanet.data.model.ADVANCED_SPECS.forEach { put(it.id, it.get(s.advanced)) }
        put(REROUTE_RETUNED_KEY, true)
        put("watchCloseOnExit", s.watchCloseOnExit)
        put("watchPrioritizePwm", s.watchPrioritizePwm)
        put("watchDialRotationDeg", s.watchDialRotationDeg)
        put("backButtonAction", s.backButtonAction)
        put("engineSoundEnabled", s.engineSoundEnabled)
        put("engineType", s.engineType)
        put("engineVolume", s.engineVolume)
        put("engineVolumeAutoEnabled", s.engineVolumeAutoEnabled)
        put("engineVolumeAutoCurve", s.engineVolumeAutoCurve)
        put("engineMuffler", s.engineMuffler)
        put("engineGearbox", s.engineGearbox)
        put("engineIdleBehavior", s.engineIdleBehavior)
        put("engineDecelChar", s.engineDecelChar)
        put("engineBrake", s.engineBrake)
        put("engineDuckOnVoice", s.engineDuckOnVoice)
        put("engineHeadphonesOnly", s.engineHeadphonesOnly)
        put("raceboxMapX", s.raceboxMapX)
        put("raceboxMapY", s.raceboxMapY)
        put("raceboxMapZ", s.raceboxMapZ)
        put("gpsPrioritizeExternal", s.gpsPrioritizeExternal)
        put("gpsShowOnDashboard", s.gpsShowOnDashboard)
        put("navVoiceEnabled", s.navVoiceEnabled)
        put("navArrivalRadiusM", s.navArrivalRadiusM)
        put("navOffRouteToleranceM", s.navOffRouteToleranceM)
        put("navHomeJson", s.navHomeJson)
        put("navWorkJson", s.navWorkJson)
        put("navDefaultTravelMode", s.navDefaultTravelMode)
        put("navGeocoderUrl", s.navGeocoderUrl)
        put("navRouterUrl", s.navRouterUrl)
        put("navValhallaUrl", s.navValhallaUrl)
        put("offlineRouting", JSONObject().apply {
            put("mode", s.offlineRouting.mode.name)
            put("serverUrl", s.offlineRouting.serverUrl)
            put("wifiAutoUpdate", s.offlineRouting.wifiAutoUpdate)
            put("remindBeforeRide", s.offlineRouting.remindBeforeRide)
        })
        put("navOverpassUrl", s.navOverpassUrl)
        put("navOcmApiKey", s.navOcmApiKey)
        put("navMapType", s.navMapType)
        put("navSolveFullPath", s.navSolveFullPath)
        put("navAdvancedMap", s.navAdvancedMap)
        put("navShowChargers", s.navShowChargers)
        put("navPlaceCategories", s.navPlaceCategories)
        put("navAvoidHighways", s.navAvoidHighways)
        put("navAvoidTolls", s.navAvoidTolls)
        put("navAvoidFerries", s.navAvoidFerries)
        put("navAvoidUnpaved", s.navAvoidUnpaved)
        put("watchShowNavigation", s.watchShowNavigation)
        put("watchMap", JSONObject().apply {
            put("enabled", s.watchMap.enabled)
            put("headingUp", s.watchMap.headingUp)
            put("keepScreenOnDuringNavigation", s.watchMap.keepScreenOnDuringNavigation)
            put("showTelemetry", s.watchMap.showTelemetry)
        })
        put("hudServerEnabled", s.hudServerEnabled)
        put("engoHud", JSONObject().apply {
            put("enabled", s.engoHud.enabled)
            put("autoConnect", s.engoHud.autoConnect)
            put("pairedAddress", s.engoHud.pairedAddress)
            put("pairedName", s.engoHud.pairedName)
            put("layout", s.engoHud.layout)
            put("elements", JSONArray().apply { s.engoHud.elements.forEach { put(engoElementJson(it)) } })
            put("font", s.engoHud.font)
            put("digitalGhost", s.engoHud.digitalGhost)
            put("navTakeover", s.engoHud.navTakeover)
        })
        put("keepAppAlive", s.keepAppAlive)
        put("notificationActionsEnabled", s.notificationActionsEnabled)
        put("notificationActions", s.notificationActions)
        put("hudActionUp", s.hudActionUp)
        put("hudActionDown", s.hudActionDown)
        put("hudActionLeft", s.hudActionLeft)
        put("hudActionRight", s.hudActionRight)
        put("hudServerPort", s.hudServerPort)
        put("hudIp", s.hudIp)
        put("hudDiscoveryMode", s.hudDiscoveryMode)
        // Downgrade hint: an older build reads only this boolean. Anything but
        // FIXED behaved like the old "auto-discover on".
        put("hudAutoDiscover", s.hudDiscoveryMode != HudDiscoveryMode.FIXED)
        put("hudCustomOverlayName", s.hudCustomOverlayName)
        put("hudCustomOverlayJson", s.hudCustomOverlayJson)
        put("phoneHudEnabled", s.phoneHudEnabled)
        put("phoneHudOverlayName", s.phoneHudOverlayName)
        put("phoneHudOverlayJson", s.phoneHudOverlayJson)
        put("phoneHudOnlyWhenAway", s.phoneHudOnlyWhenAway)
        put("pipMode", s.pipMode)
        put("hudScreensEnabled", s.hudScreensEnabled)
        put("hudScreensOrder", s.hudScreensOrder)
        put("hudMapStyle", s.hudDisplay.mapStyle)
        put("hudMapContrastPct", s.hudDisplay.mapContrastPct)
        put("hudMapBrightnessPct", s.hudDisplay.mapBrightnessPct)
        put("hudAutoStart", s.hudDisplay.autoStart)
        put("studioReplayPhotoFormat", s.studioReplayPhotoFormat)
        put("studioReplayVideoFormat", s.studioReplayVideoFormat)
        put("studioReplayChromaColor", s.studioReplayChromaColor)
        put("studioReplayForceOpaque", s.studioReplayForceOpaque)
        put("dashboardMetricsColumns", s.dashboardMetricsColumns)
        put("dashboardActionsColumns", s.dashboardActionsColumns)
        put("dashboardMetricOrder", s.dashboardMetricOrder)
        put("dashboardActionOrder", s.dashboardActionOrder)
        put("dashboardRollingWindowSeconds", s.dashboardRollingWindowSeconds)
        put("dashboardMetricStats", s.dashboardMetricStats)
        put("dashboardCompositeMetrics", s.dashboardCompositeMetrics)
        put("dashboardActionGroups", s.dashboardActionGroups)
        put("dashboardCustomTiles", s.dashboardCustomTiles)
        put("dashboardCustomBle", s.dashboardCustomBle)
        put("settingsSectionOrder", s.settingsLayout.order.joinToString(","))
        put("settingsSectionHidden", s.settingsLayout.hidden.joinToString(","))
        put("chargingEstimateToFull", s.chargingEstimateToFull)
        put("chargingNotify80", s.chargingNotify80)
        put("chargingNotifyFull", s.chargingNotifyFull)
        put("chargingNotifyCustom", s.chargingNotifyCustom)
        put("chargingNotifyCustomPct", s.chargingNotifyCustomPct)
        put("chargingAutoOpen", s.chargingAutoOpen)
        put("chargingDashboardIcon", s.chargingDashboardIcon)
        put("dropboxAccessToken", s.dropboxAccessToken)
        put("dropboxRefreshToken", s.dropboxRefreshToken)
        put("dropboxAccessTokenExpiresAt", s.dropboxAccessTokenExpiresAt)
        put("dropboxAccountLabel", s.dropboxAccountLabel)
        put("dropboxLastSyncAt", s.dropboxLastSyncAt)
        put("dropboxSettingsBaseHash", s.dropboxSettingsBaseHash)
        put("dropboxSyncPending", s.dropboxSyncPending)
        put("dropboxPullRequested", s.dropboxPullRequested)
        put("dropboxPendingCount", s.dropboxPendingCount)
        put("folderConflictCount", s.folderConflictCount)
        put("dropboxSyncTotal", s.dropboxSyncTotal)
    }

    fun fromJson(j: JSONObject, base: AppSettings = AppSettings()): AppSettings = base.copy(
        lastDeviceAddress = j.optStringOrNull("lastDeviceAddress", base.lastDeviceAddress),
        lastDeviceName = j.optStringOrNull("lastDeviceName", base.lastDeviceName),
        bluetooth = com.eried.eucplanet.data.model.BluetoothDevicesSettings(
        knownWheels = j.optJSONArray("knownWheels")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val address = o.optString("address", "")
                if (address.isBlank()) return@mapNotNull null
                com.eried.eucplanet.data.model.KnownWheel(
                    address = address,
                    name = o.optStringOrNull("name"),
                    protocol = o.optStringOrNull("protocol"),
                    lastConnectedMs = o.optLong("lastConnectedMs", 0L),
                )
            }
        } ?: base.bluetooth.knownWheels,
        addedMs = j.optJSONObject("btAddedMs")?.let { o ->
            o.keys().asSequence().associateWith { k -> o.optLong(k, 0L) }
        } ?: base.bluetooth.addedMs,
        ),
        flic1Address = j.optStringOrNull("flic1Address", base.flic1Address),
        flic2Address = j.optStringOrNull("flic2Address", base.flic2Address),
        flic3Address = j.optStringOrNull("flic3Address", base.flic3Address),
        flic4Address = j.optStringOrNull("flic4Address", base.flic4Address),
        externalGpsAddress = j.optStringOrNull("externalGpsAddress", base.externalGpsAddress),
        externalGpsName = j.optStringOrNull("externalGpsName", base.externalGpsName),
        externalGpsSource = j.optStringOrNull("externalGpsSource", base.externalGpsSource),
        radarAddress = j.optStringOrNull("radarAddress", base.radarAddress),
        radarName = j.optStringOrNull("radarName", base.radarName),
        radarVendor = j.optStringOrNull("radarVendor", base.radarVendor),
        radarShowOverlay = j.optBoolean("radarShowOverlay", base.radarShowOverlay),
        radarOverlaySide = j.optString("radarOverlaySide", base.radarOverlaySide),
        syncFolderUri = j.optStringOrNull("syncFolderUri", base.syncFolderUri),
        onlineUploadEnabled = j.optBoolean("onlineUploadEnabled", base.onlineUploadEnabled),
        tiltbackSpeedKmh = j.optDouble("tiltbackSpeedKmh", base.tiltbackSpeedKmh.toDouble()).toFloat(),
        alarmSpeedKmh = j.optDouble("alarmSpeedKmh", base.alarmSpeedKmh.toDouble()).toFloat(),
        safetyTiltbackKmh = j.optDouble("safetyTiltbackKmh", base.safetyTiltbackKmh.toDouble()).toFloat(),
        safetyAlarmKmh = j.optDouble("safetyAlarmKmh", base.safetyAlarmKmh.toDouble()).toFloat(),
        speedCalibrationOffsetPct = j.optDouble("speedCalibrationOffsetPct", base.speedCalibrationOffsetPct.toDouble()).toFloat(),
        autoConnect = j.optBoolean("autoConnect", base.autoConnect),
        wheelNameDisplay = j.optString("wheelNameDisplay", base.wheelNameDisplay),
        voiceEnabled = j.optBoolean("voiceEnabled", base.voiceEnabled),
        voicePeriodicEnabled = j.optBoolean("voicePeriodicEnabled", base.voicePeriodicEnabled),
        voiceAnnounceWhen = j.optString(
            "voiceAnnounceWhen",
            // Migrate the old boolean only when an existing install actually has
            // it (true → CONNECTED, false → ALWAYS). Brand-new installs have
            // neither key and fall through to the model default (RIDING).
            if (j.has("voiceOnlyWhenConnected"))
                (if (j.optBoolean("voiceOnlyWhenConnected", true)) "CONNECTED" else "ALWAYS")
            else base.voiceAnnounceWhen
        ),
        voiceAnnounceRequireExternal = j.optBoolean(
            "voiceAnnounceRequireExternal", base.voiceAnnounceRequireExternal
        ),
        voiceIntervalSeconds = j.optInt("voiceIntervalSeconds", base.voiceIntervalSeconds),
        voiceSpeechRate = j.optDouble("voiceSpeechRate", base.voiceSpeechRate.toDouble()).toFloat(),
        voiceVolumePercent = j.optInt("voiceVolumePercent", base.voiceVolumePercent),
        voiceLocale = j.optString("voiceLocale", base.voiceLocale),
        voiceName = j.optString("voiceName", base.voiceName),
        voiceLocaleOverridden = j.optBoolean("voiceLocaleOverridden", base.voiceLocaleOverridden),
        voiceAudioFocus = j.optString("voiceAudioFocus", base.voiceAudioFocus),
        voiceOutputChannel = j.optString("voiceOutputChannel", base.voiceOutputChannel),
        // Flat JSON keys preserved for back-compat; the fields now live nested.
        weather = com.eried.eucplanet.data.model.WeatherSettings(
            enabled = j.optBoolean("weatherEnabled", base.weather.enabled),
            windowHours = j.optInt("weatherWindowHours", base.weather.windowHours),
            openExpanded = j.optBoolean("weatherOpenExpanded", base.weather.openExpanded),
            source = j.optString("weatherSource", base.weather.source),
            prefHot = j.optString("weatherPrefHot", base.weather.prefHot),
            prefCold = j.optString("weatherPrefCold", base.weather.prefCold),
            prefRain = j.optString("weatherPrefRain", base.weather.prefRain),
            prefSnow = j.optString("weatherPrefSnow", base.weather.prefSnow),
            prefWind = j.optString("weatherPrefWind", base.weather.prefWind),
            prefNight = j.optString("weatherPrefNight", base.weather.prefNight),
            prefGolden = j.optString("weatherPrefGolden", base.weather.prefGolden),
        ),
        voiceCommands = com.eried.eucplanet.data.model.VoiceCommandSettings(
            promptCue = j.optString("voicePromptCue", base.voiceCommands.promptCue),
            unknownCue = j.optString("voiceUnknownCue", base.voiceCommands.unknownCue),
            headsetButton = j.optBoolean("voiceHeadsetButton", base.voiceCommands.headsetButton),
            headsetAction = j.optString("voiceHeadsetAction", base.voiceCommands.headsetAction),
            recognitionLocale = j.optString("voiceRecognitionLocale", base.voiceCommands.recognitionLocale),
            musicWhileListening = j.optString("voiceMusicWhileListening", base.voiceCommands.musicWhileListening),
        ),
        voiceReports = com.eried.eucplanet.data.model.VoiceReportSettings(
            periodicSpeed = j.optBoolean("voiceReportSpeed", base.voiceReports.periodicSpeed),
            periodicBatteryEst = j.optBoolean("voiceReportBatteryEst", base.voiceReports.periodicBatteryEst),
            triggerBatteryEst = j.optBoolean("triggerReportBatteryEst", base.voiceReports.triggerBatteryEst),
            periodicRange = j.optBoolean("voiceReportRange", base.voiceReports.periodicRange),
            triggerRange = j.optBoolean("triggerReportRange", base.voiceReports.triggerRange),
            periodicVoltage = j.optBoolean("voiceReportVoltage", base.voiceReports.periodicVoltage),
            triggerVoltage = j.optBoolean("triggerReportVoltage", base.voiceReports.triggerVoltage),
            periodicOdometer = j.optBoolean("voiceReportOdometer", base.voiceReports.periodicOdometer),
            triggerOdometer = j.optBoolean("triggerReportOdometer", base.voiceReports.triggerOdometer),
            periodicConsumption = j.optBoolean("voiceReportConsumption", base.voiceReports.periodicConsumption),
            triggerConsumption = j.optBoolean("triggerReportConsumption", base.voiceReports.triggerConsumption),
            periodicPills = j.optString("periodicReportPills", base.voiceReports.periodicPills),
            triggerPills = j.optString("triggerReportPills", base.voiceReports.triggerPills),
            triggerResetAfter = j.optBoolean("triggerReportResetAfter", base.voiceReports.triggerResetAfter),
            periodicBattery = j.optBoolean("voiceReportBattery", base.voiceReports.periodicBattery),
            periodicTemp = j.optBoolean("voiceReportTemp", base.voiceReports.periodicTemp),
            periodicPwm = j.optBoolean("voiceReportPwm", base.voiceReports.periodicPwm),
            periodicDistance = j.optBoolean("voiceReportDistance", base.voiceReports.periodicDistance),
            periodicTime = j.optBoolean("voiceReportTime", base.voiceReports.periodicTime),
            periodicNavigation = j.optBoolean("voiceReportNavigation", base.voiceReports.periodicNavigation),
            periodicPhoneBattery = j.optBoolean("voiceReportPhoneBattery", base.voiceReports.periodicPhoneBattery),
            periodicRecording = j.optBoolean("voiceReportRecording", base.voiceReports.periodicRecording),
            triggerSpeed = j.optBoolean("triggerReportSpeed", base.voiceReports.triggerSpeed),
            triggerBattery = j.optBoolean("triggerReportBattery", base.voiceReports.triggerBattery),
            triggerTemp = j.optBoolean("triggerReportTemp", base.voiceReports.triggerTemp),
            triggerPwm = j.optBoolean("triggerReportPwm", base.voiceReports.triggerPwm),
            triggerDistance = j.optBoolean("triggerReportDistance", base.voiceReports.triggerDistance),
            triggerTime = j.optBoolean("triggerReportTime", base.voiceReports.triggerTime),
            triggerNavigation = j.optBoolean("triggerReportNavigation", base.voiceReports.triggerNavigation),
            triggerPhoneBattery = j.optBoolean("triggerReportPhoneBattery", base.voiceReports.triggerPhoneBattery),
            triggerRecording = j.optBoolean("triggerReportRecording", base.voiceReports.triggerRecording),
            periodicCurrent = j.optBoolean("voiceReportCurrent", base.voiceReports.periodicCurrent),
            periodicPower = j.optBoolean("voiceReportPower", base.voiceReports.periodicPower),
            triggerCurrent = j.optBoolean("triggerReportCurrent", base.voiceReports.triggerCurrent),
            triggerPower = j.optBoolean("triggerReportPower", base.voiceReports.triggerPower),
        ),
        voiceReportOrder = j.optString("voiceReportOrder", base.voiceReportOrder),
        accelSplit = j.optJSONObject("accelSplit")?.let { a ->
            base.accelSplit.copy(
                enabled = a.optBoolean("enabled", base.accelSplit.enabled),
                increment = a.optInt("increment", base.accelSplit.increment),
                minSpeed = a.optInt("minSpeed", base.accelSplit.minSpeed),
                compareToPrevious = a.optBoolean("compareToPrevious", base.accelSplit.compareToPrevious),
                compareToBest = a.optBoolean("compareToBest", base.accelSplit.compareToBest),
                // Migrate the pre-selector boolean: announceDecel=true meant
                // acceleration + braking, i.e. BOTH.
                direction = a.optString(
                    "direction",
                    if (a.optBoolean("announceDecel", false)) "BOTH" else base.accelSplit.direction
                ),
            )
        } ?: base.accelSplit,
        mediaControl = j.optJSONObject("mediaControl")?.let { m ->
            base.mediaControl.copy(
                pauseEnabled = m.optBoolean("pauseEnabled", base.mediaControl.pauseEnabled),
                pauseBelowKmh = m.optInt("pauseBelowKmh", base.mediaControl.pauseBelowKmh),
                resumeEnabled = m.optBoolean("resumeEnabled", base.mediaControl.resumeEnabled),
                resumeAboveKmh = m.optInt("resumeAboveKmh", base.mediaControl.resumeAboveKmh),
                requireExternalOutput = m.optBoolean(
                    "requireExternalOutput", base.mediaControl.requireExternalOutput
                ),
            )
        } ?: base.mediaControl,
        share = j.optJSONObject("share")?.let { m -> base.share.copy(
            trailMinutes = m.optInt("trailMinutes", base.share.trailMinutes).coerceIn(1, 30),
            shareStatsDefault = m.optBoolean("shareStatsDefault", base.share.shareStatsDefault),
            lastIdentityMode = m.optString("lastIdentityMode", base.share.lastIdentityMode),
            lastSessionName = m.optString("lastSessionName", base.share.lastSessionName),
            relayUrl = m.optString("relayUrl", base.share.relayUrl),
            deviceSecret = m.optString("deviceSecret", base.share.deviceSecret),
        ) } ?: base.share,
        tpms = j.optJSONObject("tpms")?.let { t ->
            base.tpms.copy(
                // optString turns a JSON null into the string "null", which
                // would pair the rider to a sensor at address "null".
                pairedAddress = t.optString("pairedAddress", "").ifBlank { null }
                    ?.takeIf { it != "null" },
                pairedAddresses = t.optJSONArray("pairedAddresses")?.let { arr ->
                    (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
                } ?: base.tpms.pairedAddresses,
                pressureUnit = t.optString("pressureUnit", base.tpms.pressureUnit),
            )
        } ?: base.tpms,
        batteryPercent = j.optJSONObject("batteryPercent")?.let { b ->
            base.batteryPercent.copy(
                // A file written before the two switches became one choice
                // still restores: the custom floor was the one that won when
                // both were set.
                mode = b.optStringOrNull("mode") ?: when {
                    b.optBoolean("useCustomMinimumVoltage", false) ->
                        BatteryPercentSettings.MODE_CUSTOM
                    b.optBoolean("useWheelLogEnhanced", false) ->
                        BatteryPercentSettings.MODE_CURVE
                    else -> base.batteryPercent.mode
                },
                minimumCellVoltageMv =
                    b.optInt("minimumCellVoltageMv", base.batteryPercent.minimumCellVoltageMv),
                maximumCellVoltageMv =
                    b.optInt("maximumCellVoltageMv", base.batteryPercent.maximumCellVoltageMv),
                seriesCells = b.optInt("seriesCells", base.batteryPercent.seriesCells),
                capacityWh = b.optInt("capacityWh", base.batteryPercent.capacityWh),
            )
        } ?: base.batteryPercent,
        horn = j.optJSONObject("horn")?.let { h ->
            base.horn.copy(
                mode = h.optString("mode", base.horn.mode),
                soundName = h.optString("soundName", base.horn.soundName),
                headphonesOnly = h.optBoolean("headphonesOnly", base.horn.headphonesOnly),
                beepVolumeBySpeed = h.optBoolean("beepVolumeBySpeed", base.horn.beepVolumeBySpeed),
                beepVolumeStopped = h.optInt("beepVolumeStopped", base.horn.beepVolumeStopped),
                beepVolumeRiding = h.optInt("beepVolumeRiding", base.horn.beepVolumeRiding),
            )
        } ?: base.horn,
        proximityLock = j.optJSONObject("proximityLock")?.let { p ->
            base.proximityLock.copy(
                lockEnabled = p.optBoolean("lockEnabled", base.proximityLock.lockEnabled),
                lockBelowDbm = p.optInt("lockBelowDbm", base.proximityLock.lockBelowDbm),
                unlockAboveDbm = p.optInt("unlockAboveDbm", base.proximityLock.unlockAboveDbm),
                // Settings written before the unlock became a three-way carry
                // a boolean instead. Read it so an existing rider - or a
                // restored backup - keeps the auto-unlock they had rather than
                // silently losing it to the new default of never.
                unlockWhen = p.optString(
                    "unlockWhen",
                    if (p.optBoolean("unlockEnabled", false)) {
                        ProximityLockSettings.UNLOCK_WHEN_RETURN
                    } else {
                        base.proximityLock.unlockWhen
                    }
                ),
            )
        } ?: base.proximityLock,
        announceWheelLock = j.optBoolean("announceWheelLock", base.announceWheelLock),
        announceLights = j.optBoolean("announceLights", base.announceLights),
        announceRecording = j.optBoolean("announceRecording", base.announceRecording),
        announceConnection = j.optBoolean("announceConnection", base.announceConnection),
        announceGps = j.optBoolean("announceGps", base.announceGps),
        announceSafetyMode = j.optBoolean("announceSafetyMode", base.announceSafetyMode),
        announceWelcome = j.optBoolean("announceWelcome", base.announceWelcome),
        welcomeTutorialSeen = j.optBoolean("welcomeTutorialSeen", base.welcomeTutorialSeen),
        autoRecord = j.optBoolean("autoRecord", base.autoRecord),
        autoRecordStartInMotion = j.optBoolean(
            "autoRecordStartInMotion",
            j.optBoolean("autoRecordOnlyInMotion", base.autoRecordStartInMotion)
        ),
        autoRecordStopIdleSeconds = j.optInt("autoRecordStopIdleSeconds", base.autoRecordStopIdleSeconds),
        flic1Name = j.optString("flic1Name", base.flic1Name),
        flic1Click = j.optString("flic1Click", base.flic1Click),
        flic1DoubleClick = j.optString("flic1DoubleClick", base.flic1DoubleClick),
        flic1Hold = j.optString("flic1Hold", base.flic1Hold),
        flic2Name = j.optString("flic2Name", base.flic2Name),
        flic2Click = j.optString("flic2Click", base.flic2Click),
        flic2DoubleClick = j.optString("flic2DoubleClick", base.flic2DoubleClick),
        flic2Hold = j.optString("flic2Hold", base.flic2Hold),
        flic3Name = j.optString("flic3Name", base.flic3Name),
        flic3Click = j.optString("flic3Click", base.flic3Click),
        flic3DoubleClick = j.optString("flic3DoubleClick", base.flic3DoubleClick),
        flic3Hold = j.optString("flic3Hold", base.flic3Hold),
        flic4Name = j.optString("flic4Name", base.flic4Name),
        flic4Click = j.optString("flic4Click", base.flic4Click),
        flic4DoubleClick = j.optString("flic4DoubleClick", base.flic4DoubleClick),
        flic4Hold = j.optString("flic4Hold", base.flic4Hold),
        flicShowOnDashboard = j.optBoolean("flicShowOnDashboard", base.flicShowOnDashboard),
        // Nested now, but a backup written before that is three flat keys.
        // Read the group when it is there, else fold the old keys in: the
        // enable switch decides off or on, and on means Connected, which is
        // what it always was (the light lives on the wheel).
        lights = j.optJSONObject("lights")?.let { l ->
            base.lights.copy(
                applyWhen = l.optString("applyWhen", base.lights.applyWhen),
                onMinutesBefore = l.optInt("onMinutesBefore", base.lights.onMinutesBefore),
                offMinutesAfter = l.optInt("offMinutesAfter", base.lights.offMinutesAfter),
                offWhenSlow = l.optBoolean("offWhenSlow", base.lights.offWhenSlow),
                offBelowKmh = l.optDouble("offBelowKmh", base.lights.offBelowKmh.toDouble()).toFloat(),
            )
        } ?: base.lights.copy(
            applyWhen = if (j.has("autoLightsEnabled")) {
                if (j.optBoolean("autoLightsEnabled", false)) ApplyWhenIds.CONNECTED
                else ApplyWhenIds.NEVER
            } else base.lights.applyWhen,
            onMinutesBefore = j.optInt("autoLightsOnMinutesBefore", base.lights.onMinutesBefore),
            offMinutesAfter = j.optInt("autoLightsOffMinutesAfter", base.lights.offMinutesAfter),
        ),
        // Migrated, not defaulted. Two old keys fold into one: the feature
        // switch decides off or on, and the connected-only boolean decided
        // the condition. A rider who had it on keeps it on, gated the way it
        // was; a rider who had it off stays off. Nobody is moved to Riding
        // behind their back, and nobody's volume starts moving on its own.
        autoVolumeApplyWhen = j.optString(
            "autoVolumeApplyWhen",
            if (j.has("autoVolumeEnabled")) {
                if (!j.optBoolean("autoVolumeEnabled", false)) ApplyWhenIds.NEVER
                else ApplyWhenIds.CONNECTED
            } else base.autoVolumeApplyWhen
        ),
        autoVolumeCurve = j.optString("autoVolumeCurve", base.autoVolumeCurve),
        autoVolumeBaselinePercent = j.optInt("autoVolumeBaselinePercent", base.autoVolumeBaselinePercent),
        alarmsMuted = j.optBoolean("alarmsMuted", base.alarmsMuted),
        imperialUnits = j.optBoolean("imperialUnits", base.imperialUnits),
        unitSpeed = j.optString("unitSpeed", base.unitSpeed),
        unitDistance = j.optString("unitDistance", base.unitDistance),
        unitTemp = j.optString("unitTemp", base.unitTemp),
        unitAltitude = j.optString("unitAltitude", base.unitAltitude),
        phoneKeepScreenOn = j.optBoolean("phoneKeepScreenOn", base.phoneKeepScreenOn),
        phoneShowOverLockScreen = j.optBoolean("phoneShowOverLockScreen", base.phoneShowOverLockScreen),
        rotateDashboard = j.optBoolean("rotateDashboard", base.rotateDashboard),
        rotateNavigator = j.optBoolean("rotateNavigator", base.rotateNavigator),
        rotateOtherScreens = j.optBoolean("rotateOtherScreens", base.rotateOtherScreens),
        rotateSettings = j.optBoolean("rotateSettings", base.rotateSettings),
        rotateTripDetail = j.optBoolean("rotateTripDetail", base.rotateTripDetail),
        rotateTripList = j.optBoolean("rotateTripList", base.rotateTripList),
        tripMapSide = j.optString("tripMapSide", base.tripMapSide),
        tripMapType = j.optString("tripMapType", base.tripMapType),
        tripHiddenTiles = j.optString("tripHiddenTiles", base.tripHiddenTiles),
        tripTileOrder = j.optString("tripTileOrder", base.tripTileOrder),
        tripChartOrder = j.optString("tripChartOrder", base.tripChartOrder),
        tripHiddenCharts = j.optString("tripHiddenCharts", base.tripHiddenCharts),
        tripExtraCharts = j.optString("tripExtraCharts", base.tripExtraCharts),
        tripCombinedCharts = j.optString("tripCombinedCharts", base.tripCombinedCharts),
        tripExtraTiles = j.optString("tripExtraTiles", base.tripExtraTiles),
        widget = com.eried.eucplanet.data.model.WidgetSettings(
            metrics = j.optString("widgetMetrics", base.widget.metrics),
            actions = j.optString("widgetActions", base.widget.actions),
            standaloneActions = j.optString("widgetStandaloneActions", base.widget.standaloneActions),
        ),
        androidAuto = com.eried.eucplanet.data.model.AndroidAutoSettings(
            metrics = j.optString("androidAutoMetrics", base.androidAuto.metrics),
            actions = j.optString("androidAutoActions", base.androidAuto.actions),
            alarmNotifications = j.optBoolean("androidAutoAlarmNotifications", base.androidAuto.alarmNotifications),
        ),
        navigatorView = com.eried.eucplanet.data.model.NavigatorViewSettings(
            metrics = j.optString("navigatorViewMetrics", base.navigatorView.metrics),
            northUp = j.optBoolean("navigatorViewNorthUp", base.navigatorView.northUp),
        ),
        compactModeWhen = j.optString("compactModeWhen", base.compactModeWhen),
        coverCameraCutout = j.optString("coverCameraCutout", base.coverCameraCutout),
        compactSpeedoStyle = j.optString("compactSpeedoStyle", base.compactSpeedoStyle),
        landscapeSpeedoStyle = j.optString("landscapeSpeedoStyle", base.landscapeSpeedoStyle),
        landscapeMirrored = j.optBoolean("landscapeMirrored", base.landscapeMirrored),
        blockUpsideDown = j.optBoolean("blockUpsideDown", base.blockUpsideDown),
        ignoreSystemRotateLock = j.optBoolean("ignoreSystemRotateLock", base.ignoreSystemRotateLock),
        navStopsSide = j.optString("navStopsSide", base.navStopsSide),
        volumeKeysEnabled = j.optBoolean("volumeKeysEnabled", base.volumeKeysEnabled),
        volumeUpClick = j.optString("volumeUpClick", base.volumeUpClick),
        volumeUpHold = j.optString("volumeUpHold", base.volumeUpHold),
        volumeDownClick = j.optString("volumeDownClick", base.volumeDownClick),
        volumeDownHold = j.optString("volumeDownHold", base.volumeDownHold),
        volumeKeysScreenOff = j.optBoolean("volumeKeysScreenOff", base.volumeKeysScreenOff),
        language = j.optString("language", base.language),
        themeMode = j.optString("themeMode", base.themeMode),
        accentColor = j.optString("accentColor", base.accentColor),
        activeThemeName = j.optString("activeThemeName", base.activeThemeName),
        themeEditorEnabled = j.optBoolean("themeEditorEnabled", base.themeEditorEnabled),
        showGaugeColorBand = j.optBoolean("showGaugeColorBand", base.showGaugeColorBand),
        gaugeOrangeThresholdPct = j.optInt("gaugeOrangeThresholdPct", base.gaugeOrangeThresholdPct),
        gaugeRedThresholdPct = j.optInt("gaugeRedThresholdPct", base.gaugeRedThresholdPct),
        hapticFeedback = j.optBoolean("hapticFeedback", base.hapticFeedback),
        currentDisplayMode = j.optString("currentDisplayMode", base.currentDisplayMode),
        // Flat watch* keys, read into the nested group so stored settings and
        // older backups load unchanged.
        watch = base.watch.copy(
            keepScreenOn = j.optBoolean("watchKeepScreenOn", base.watchKeepScreenOn),
            autoStart = j.optBoolean("watchAutoStart", base.watchAutoStart),
            closeOnExit = j.optBoolean("watchCloseOnExit", base.watchCloseOnExit),
            showWheelBattery = j.optBoolean("watchShowWheelBattery", base.watchShowWheelBattery),
            showPhoneBattery = j.optBoolean("watchShowPhoneBattery", base.watchShowPhoneBattery),
            showWatchBattery = j.optBoolean("watchShowWatchBattery", base.watchShowWatchBattery),
            pwmDisplay = j.optString("watchPwmDisplay", base.watchPwmDisplay),
            showSpeedUnit = j.optBoolean("watchShowSpeedUnit", base.watchShowSpeedUnit),
            showClock = j.optBoolean("watchShowClock", base.watchShowClock),
            enableGpsSpeed = j.optBoolean("watchEnableGpsSpeed", base.watchEnableGpsSpeed),
            prioritizePwm = j.optBoolean("watchPrioritizePwm", base.watchPrioritizePwm),
            dialRotationDeg = j.optInt("watchDialRotationDeg", base.watchDialRotationDeg),
            stem1Click = j.optString("watchStem1Click", base.watchStem1Click),
            stem1Hold = j.optString("watchStem1Hold", base.watchStem1Hold),
            stem2Click = j.optString("watchStem2Click", base.watchStem2Click),
            stem3Click = j.optString("watchStem3Click", base.watchStem3Click),
            stem2Hold = j.optString("watchStem2Hold", base.watchStem2Hold),
            screen1Click = j.optString("watchScreen1Click", base.watchScreen1Click),
            screen1Hold = j.optString("watchScreen1Hold", base.watchScreen1Hold),
            screen2Click = j.optString("watchScreen2Click", base.watchScreen2Click),
            screen2Hold = j.optString("watchScreen2Hold", base.watchScreen2Hold),
            hapticOnAction = j.optBoolean("watchHapticOnAction", base.watchHapticOnAction),
            updateRate = when {
                j.has("watchUpdateRate") -> j.optString("watchUpdateRate", base.watchUpdateRate)
                // Migrate the legacy boolean: ON was the 150 ms fast poll, OFF the
                // 250 ms default. CONSERVATIVE (750 ms) is opt-in only.
                j.has("fasterRefresh") -> if (j.optBoolean("fasterRefresh", false)) "FAST" else "NORMAL"
                else -> base.watchUpdateRate
            },
            showNavigation = j.optBoolean("watchShowNavigation", base.watchShowNavigation),
        ),
        // Advanced knobs, fold each spec's flat key over the defaults (registry-driven).
        advanced = com.eried.eucplanet.data.model.ADVANCED_SPECS.fold(base.advanced) { a, sp ->
            sp.set(a, j.optInt(sp.id, sp.get(a)))
        }.let { a -> if (j.has(REROUTE_RETUNED_KEY)) a else retuneReroute(a) },
        backButtonAction = j.optString("backButtonAction", base.backButtonAction),
        // Flat engine* keys, read into the nested group so older backups load.
        engineSound = base.engineSound.copy(
            enabled = j.optBoolean("engineSoundEnabled", base.engineSoundEnabled),
            type = j.optString("engineType", base.engineType),
            volume = j.optDouble("engineVolume", base.engineVolume.toDouble()).toFloat(),
            volumeAutoEnabled = j.optBoolean("engineVolumeAutoEnabled", base.engineVolumeAutoEnabled),
            volumeAutoCurve = j.optString("engineVolumeAutoCurve", base.engineVolumeAutoCurve),
            muffler = j.optString("engineMuffler", base.engineMuffler),
            gearbox = j.optString("engineGearbox", base.engineGearbox),
            idleBehavior = j.optString("engineIdleBehavior", base.engineIdleBehavior),
            decelChar = j.optString("engineDecelChar", base.engineDecelChar),
            brake = j.optString("engineBrake", base.engineBrake),
            duckOnVoice = j.optString("engineDuckOnVoice", base.engineDuckOnVoice),
            headphonesOnly = j.optBoolean("engineHeadphonesOnly", base.engineHeadphonesOnly),
        ),
        raceboxMapX = j.optString("raceboxMapX", base.raceboxMapX),
        raceboxMapY = j.optString("raceboxMapY", base.raceboxMapY),
        raceboxMapZ = j.optString("raceboxMapZ", base.raceboxMapZ),
        gpsPrioritizeExternal = j.optBoolean("gpsPrioritizeExternal", base.gpsPrioritizeExternal),
        gpsShowOnDashboard = j.optBoolean("gpsShowOnDashboard", base.gpsShowOnDashboard),
        navVoiceEnabled = j.optBoolean("navVoiceEnabled", base.navVoiceEnabled),
        navArrivalRadiusM = j.optInt("navArrivalRadiusM", base.navArrivalRadiusM),
        navOffRouteToleranceM = j.optInt("navOffRouteToleranceM", base.navOffRouteToleranceM),
        navHomeJson = j.optString("navHomeJson", base.navHomeJson),
        navWorkJson = j.optString("navWorkJson", base.navWorkJson),
        navDefaultTravelMode = j.optString("navDefaultTravelMode", base.navDefaultTravelMode),
        navGeocoderUrl = j.optString("navGeocoderUrl", base.navGeocoderUrl),
        navRouterUrl = j.optString("navRouterUrl", base.navRouterUrl),
        navValhallaUrl = j.optString("navValhallaUrl", base.navValhallaUrl),
        offlineRouting = j.optJSONObject("offlineRouting")?.let { o ->
            com.eried.eucplanet.data.model.OfflineRoutingSettings(
                mode = com.eried.eucplanet.data.model.OfflineRoutingMode.fromName(o.optString("mode")),
                serverUrl = o.optString("serverUrl", base.offlineRouting.serverUrl),
                wifiAutoUpdate = o.optBoolean("wifiAutoUpdate", base.offlineRouting.wifiAutoUpdate),
                remindBeforeRide = o.optBoolean("remindBeforeRide", base.offlineRouting.remindBeforeRide),
            )
        } ?: base.offlineRouting,
        navOverpassUrl = j.optString("navOverpassUrl", base.navOverpassUrl),
        navOcmApiKey = j.optString("navOcmApiKey", base.navOcmApiKey),
        navMapType = j.optString("navMapType", base.navMapType),
        navSolveFullPath = j.optBoolean("navSolveFullPath", base.navSolveFullPath),
        navAdvancedMap = j.optBoolean("navAdvancedMap", base.navAdvancedMap),
        navShowChargers = j.optBoolean("navShowChargers", base.navShowChargers),
        navPlaceCategories = j.optString("navPlaceCategories", base.navPlaceCategories),
        navAvoidHighways = j.optBoolean("navAvoidHighways", base.navAvoidHighways),
        navAvoidTolls = j.optBoolean("navAvoidTolls", base.navAvoidTolls),
        navAvoidFerries = j.optBoolean("navAvoidFerries", base.navAvoidFerries),
        navAvoidUnpaved = j.optBoolean("navAvoidUnpaved", base.navAvoidUnpaved),
        watchMap = j.optJSONObject("watchMap")?.let { w ->
            base.watchMap.copy(
                enabled = w.optBoolean("enabled", base.watchMap.enabled),
                headingUp = w.optBoolean("headingUp", base.watchMap.headingUp),
                keepScreenOnDuringNavigation = w.optBoolean(
                    "keepScreenOnDuringNavigation",
                    base.watchMap.keepScreenOnDuringNavigation,
                ),
                showTelemetry = w.optBoolean("showTelemetry", base.watchMap.showTelemetry),
            )
        } ?: base.watchMap,
        hudServerEnabled = j.optBoolean("hudServerEnabled", base.hudServerEnabled),
        engoHud = j.optJSONObject("engoHud")?.let { e ->
            base.engoHud.copy(
                enabled = e.optBoolean("enabled", base.engoHud.enabled),
                autoConnect = e.optBoolean("autoConnect", base.engoHud.autoConnect),
                pairedAddress = e.optStringOrNull("pairedAddress", base.engoHud.pairedAddress),
                pairedName = e.optStringOrNull("pairedName", base.engoHud.pairedName),
                layout = e.optString("layout", base.engoHud.layout),
                elements = e.optJSONArray("elements")?.let { arr ->
                    base.engoHud.elements.indices.map { i ->
                        arr.optJSONObject(i)?.let { engoElementOf(it) } ?: base.engoHud.elements[i]
                    }
                } ?: base.engoHud.elements,
                font = e.optString("font", base.engoHud.font),
                digitalGhost = e.optBoolean("digitalGhost", base.engoHud.digitalGhost),
                navTakeover = e.optBoolean("navTakeover", base.engoHud.navTakeover),
            )
        } ?: base.engoHud,
        keepAppAlive = j.optBoolean("keepAppAlive", base.keepAppAlive),
        notificationActionsEnabled = j.optBoolean("notificationActionsEnabled", base.notificationActionsEnabled),
        notificationActions = j.optString("notificationActions", base.notificationActions),
        hudActionUp = j.optString("hudActionUp", base.hudActionUp),
        hudActionDown = j.optString("hudActionDown", base.hudActionDown),
        hudActionLeft = j.optString("hudActionLeft", base.hudActionLeft),
        hudActionRight = j.optString("hudActionRight", base.hudActionRight),
        hudServerPort = j.optInt("hudServerPort", base.hudServerPort),
        hudIp = j.optString("hudIp", base.hudIp),
        // Migrate the old boolean: on (auto, saved IP not used) -> AUTO, off
        // (manual only) -> FIXED. BOTH is a new opt-in that nothing migrates
        // to. A file with neither key keeps the default. An earlier build's
        // "HYBRID" value is normalised to BOTH (same mode, renamed).
        hudDiscoveryMode = j.optStringOrNull("hudDiscoveryMode")?.takeIf { it.isNotBlank() }
            ?.let { if (it == "HYBRID") HudDiscoveryMode.BOTH else it }
            ?: when {
                !j.has("hudAutoDiscover") -> base.hudDiscoveryMode
                j.optBoolean("hudAutoDiscover", true) -> HudDiscoveryMode.AUTO
                else -> HudDiscoveryMode.FIXED
            },
        hudCustomOverlayName = j.optString("hudCustomOverlayName", base.hudCustomOverlayName),
        hudCustomOverlayJson = j.optString("hudCustomOverlayJson", base.hudCustomOverlayJson),
        phoneHudEnabled = j.optBoolean("phoneHudEnabled", base.phoneHudEnabled),
        phoneHudOverlayName = j.optString("phoneHudOverlayName", base.phoneHudOverlayName),
        phoneHudOverlayJson = j.optString("phoneHudOverlayJson", base.phoneHudOverlayJson),
        phoneHudOnlyWhenAway = j.optBoolean("phoneHudOnlyWhenAway", base.phoneHudOnlyWhenAway),
        pipMode = j.optString("pipMode", base.pipMode),
        hudScreensEnabled = j.optString("hudScreensEnabled", base.hudScreensEnabled),
        hudScreensOrder = j.optString("hudScreensOrder", base.hudScreensOrder),
        hudDisplay = HudDisplaySettings(
            mapStyle = j.optString("hudMapStyle", base.hudDisplay.mapStyle),
            mapContrastPct = j.optInt("hudMapContrastPct", base.hudDisplay.mapContrastPct),
            mapBrightnessPct = j.optInt("hudMapBrightnessPct", base.hudDisplay.mapBrightnessPct),
            autoStart = j.optBoolean("hudAutoStart", base.hudDisplay.autoStart),
        ),
        studioReplayPhotoFormat = j.optString("studioReplayPhotoFormat", base.studioReplayPhotoFormat),
        studioReplayVideoFormat = j.optString("studioReplayVideoFormat", base.studioReplayVideoFormat),
        studioReplayChromaColor = j.optLong("studioReplayChromaColor", base.studioReplayChromaColor),
        studioReplayForceOpaque = j.optBoolean("studioReplayForceOpaque", base.studioReplayForceOpaque),
        dashboardMetricsColumns = j.optInt("dashboardMetricsColumns", base.dashboardMetricsColumns),
        dashboardActionsColumns = j.optInt("dashboardActionsColumns", base.dashboardActionsColumns),
        dashboardMetricOrder = j.optString("dashboardMetricOrder", base.dashboardMetricOrder),
        dashboardActionOrder = j.optString("dashboardActionOrder", base.dashboardActionOrder),
        dashboardRollingWindowSeconds = j.optInt(
            "dashboardRollingWindowSeconds",
            // Migrate older builds that stored the window in minutes.
            j.optInt("dashboardRollingWindowMinutes", -1)
                .let { if (it > 0) it * 60 else base.dashboardRollingWindowSeconds }
        ),
        dashboardMetricStats = j.optString("dashboardMetricStats", base.dashboardMetricStats),
        dashboardCompositeMetrics = j.optString("dashboardCompositeMetrics", base.dashboardCompositeMetrics),
        dashboardActionGroups = j.optString("dashboardActionGroups", base.dashboardActionGroups),
        dashboardCustomTiles = j.optString("dashboardCustomTiles", base.dashboardCustomTiles),
        dashboardCustomBle = j.optString("dashboardCustomBle", base.dashboardCustomBle),
        settingsLayout = com.eried.eucplanet.data.model.SettingsLayout(
            order = j.optString("settingsSectionOrder", base.settingsLayout.order.joinToString(","))
                .split(",").filter { it.isNotBlank() },
            hidden = j.optString("settingsSectionHidden", base.settingsLayout.hidden.joinToString(","))
                .split(",").filter { it.isNotBlank() },
        ),
        chargingEstimateToFull = j.optBoolean("chargingEstimateToFull", base.chargingEstimateToFull),
        chargingNotify80 = j.optBoolean("chargingNotify80", base.chargingNotify80),
        chargingNotifyFull = j.optBoolean("chargingNotifyFull", base.chargingNotifyFull),
        chargingNotifyCustom = j.optBoolean("chargingNotifyCustom", base.chargingNotifyCustom),
        chargingNotifyCustomPct = j.optInt("chargingNotifyCustomPct", base.chargingNotifyCustomPct),
        chargingAutoOpen = j.optBoolean("chargingAutoOpen", base.chargingAutoOpen),
        chargingDashboardIcon = j.optBoolean("chargingDashboardIcon", base.chargingDashboardIcon),
        // Dropbox link + sync state is device-bound, but it still has to round-
        // trip through THIS function on every normal settings load (SettingsStore
        // calls fromJson with the default blank base), so it must be read from
        // the JSON like any other field -- otherwise the token persisted by
        // toJson is silently dropped on the next read and the link never "takes".
        // The restore / factory paths keep the live link instead of a backup's
        // stale token by re-copying the current values AFTER this merge (see
        // SyncManager.restoreSettingsFrom / restoreFactoryDefaults); backups
        // also have these stripped to blank by stripDeviceBindings anyway.
        dropboxAccessToken = j.optString("dropboxAccessToken", base.dropboxAccessToken),
        dropboxRefreshToken = j.optString("dropboxRefreshToken", base.dropboxRefreshToken),
        dropboxAccessTokenExpiresAt = j.optLong("dropboxAccessTokenExpiresAt", base.dropboxAccessTokenExpiresAt),
        dropboxAccountLabel = j.optString("dropboxAccountLabel", base.dropboxAccountLabel),
        dropboxLastSyncAt = j.optLong("dropboxLastSyncAt", base.dropboxLastSyncAt),
        dropboxSettingsBaseHash = j.optString("dropboxSettingsBaseHash", base.dropboxSettingsBaseHash),
        dropboxSyncPending = j.optBoolean("dropboxSyncPending", base.dropboxSyncPending),
        dropboxPullRequested = j.optBoolean("dropboxPullRequested", base.dropboxPullRequested),
        dropboxPendingCount = j.optInt("dropboxPendingCount", base.dropboxPendingCount),
        folderConflictCount = j.optInt("folderConflictCount", base.folderConflictCount),
        dropboxSyncTotal = j.optInt("dropboxSyncTotal", base.dropboxSyncTotal)
    )

    /**
     * Merge a portable settings JSON onto [current], keeping THIS device's own
     * bindings. Does not rely on the payload being stripped: every field
     * [stripDeviceBindings] nulls (BLE/Flic/GPS/radar addresses, the sync
     * folder URI, last-backup bookkeeping) and the Dropbox link + sync
     * baseline are force-copied from [current] here, so even a legacy RAW
     * settings.json (uploaded by pre-two-way-sync code, still carrying
     * another phone's device bindings) cannot repoint this phone's pairings
     * or sync folder. Pure; SyncManager does the IO.
     */
    fun applyPortable(json: JSONObject, current: AppSettings): AppSettings =
        fromJson(json, current).let { parsed ->
          parsed.copy(
            share = parsed.share.copy(deviceSecret = current.share.deviceSecret),
            tpms = parsed.tpms.copy(
                pairedAddress = current.tpms.pairedAddress,
                pairedAddresses = current.tpms.pairedAddresses,
            ),
            engoHud = parsed.engoHud.copy(
                enabled = current.engoHud.enabled,
                pairedAddress = current.engoHud.pairedAddress,
                pairedName = current.engoHud.pairedName,
            ),
            lastDeviceAddress = current.lastDeviceAddress,
            lastDeviceName = current.lastDeviceName,
            bluetooth = current.bluetooth,
            flic1Address = current.flic1Address,
            flic2Address = current.flic2Address,
            flic3Address = current.flic3Address,
            flic4Address = current.flic4Address,
            externalGpsAddress = current.externalGpsAddress,
            externalGpsName = current.externalGpsName,
            externalGpsSource = current.externalGpsSource,
            radarAddress = current.radarAddress,
            radarName = current.radarName,
            radarVendor = current.radarVendor,
            syncFolderUri = current.syncFolderUri,
            dropboxAccessToken = current.dropboxAccessToken,
            dropboxRefreshToken = current.dropboxRefreshToken,
            dropboxAccessTokenExpiresAt = current.dropboxAccessTokenExpiresAt,
            dropboxAccountLabel = current.dropboxAccountLabel,
            dropboxLastSyncAt = current.dropboxLastSyncAt,
            dropboxSettingsBaseHash = current.dropboxSettingsBaseHash,
            dropboxSyncPending = current.dropboxSyncPending,
            dropboxPullRequested = current.dropboxPullRequested,
            dropboxPendingCount = current.dropboxPendingCount,
            dropboxSyncTotal = current.dropboxSyncTotal,
            folderConflictCount = current.folderConflictCount,
          )
        }

    /**
     * Factory defaults merged onto [current]: every preference reverts, while
     * the rider's pairings, sync folder, backup history, live Dropbox link and
     * share identity stay. Most bindings survive because a null leaves no key
     * in the factory JSON, so [fromJson] falls back to [current]. The ones the
     * JSON does carry (blank tokens, an empty sensor list) are copied back
     * here. Pure; SyncManager does the IO.
     */
    fun factoryReset(current: AppSettings): AppSettings {
        val parsed = fromJson(toJson(stripDeviceBindings(AppSettings())), current)
        return parsed.copy(
            dropboxAccessToken = current.dropboxAccessToken,
            dropboxRefreshToken = current.dropboxRefreshToken,
            dropboxAccessTokenExpiresAt = current.dropboxAccessTokenExpiresAt,
            dropboxAccountLabel = current.dropboxAccountLabel,
            dropboxLastSyncAt = current.dropboxLastSyncAt,
            share = parsed.share.copy(deviceSecret = current.share.deviceSecret),
            tpms = parsed.tpms.copy(
                pairedAddress = current.tpms.pairedAddress,
                pairedAddresses = current.tpms.pairedAddresses,
            ),
        )
    }

    /** `optString` returns `""` for null and absent keys, which we cannot
     *  distinguish from a legitimate empty-string value. This helper keeps
     *  null vs explicit value vs absent semantics intact for nullable fields. */
    /** `optString(key, null)`: null only when the key is absent. */
    private fun JSONObject.optStringOrNull(key: String): String? = opt(key)?.let { optString(key) }

    private fun JSONObject.optStringOrNull(key: String, fallback: String?): String? = when {
        !has(key) -> fallback
        isNull(key) -> null
        else -> optString(key, fallback ?: "")
    }

    private fun engoElementJson(el: com.eried.eucplanet.data.model.EngoElement) = JSONObject().apply {
        put("key", el.key)
        put("stat", el.stat)
        put("style", el.style)
        put("windowDiv", el.windowDiv)
    }

    private fun engoElementOf(j: JSONObject) = com.eried.eucplanet.data.model.EngoElement(
        key = j.optString("key", ""),
        stat = j.optString("stat", "CURRENT"),
        style = j.optString("style", "BLOCKS"),
        // Only the shares the picker offers, so a stray value cannot ask for a graph nobody can set.
        // The old "window" in seconds is left behind: such a graph starts at the whole length.
        windowDiv = j.optInt("windowDiv", 1).takeIf { it in com.eried.eucplanet.data.model.ENGO_WINDOW_DIVS } ?: 1,
    )
}
