package com.eried.eucplanet.di

import com.eried.eucplanet.amazfit.AmazfitBridge
import com.eried.eucplanet.amazfit.AmazfitInbox
import com.eried.eucplanet.garmin.GarminBridge
import com.eried.eucplanet.wear.WatchVibrator
import com.eried.eucplanet.wear.WearBridge
import com.eried.eucplanet.wear.WearMapBridge
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module

/** The watch companions: Wear OS, Garmin and Amazfit. */
val companionModule = module {
    singleOf(::WearBridge)
    singleOf(::WearMapBridge)
    // The Garmin bridge is handed over lazily: it needs Flic, Flic needs the
    // alarm engine and the alarm engine needs this vibrator, a cycle Koin
    // would recurse into at start-up.
    single { WatchVibrator(get(), get(), inject()) }
    singleOf(::GarminBridge)
    singleOf(::AmazfitBridge)
    singleOf(::AmazfitInbox)
}
