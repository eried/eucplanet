package com.eried.eucplanet.hud.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** A planned look or open from [HudAutoStart]. */
class HudRetryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        HudAutoStart.onAlarm(context, intent)
    }
}
