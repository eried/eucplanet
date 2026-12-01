package com.eried.eucplanet.ui.common

import androidx.compose.ui.window.DialogProperties

// The dialog pads itself with the window insets, so the platform must not
// inset it again (a double gap under the notch otherwise), as Android's
// decorFitsSystemWindows = false.
actual fun edgeToEdgeDialogProperties(): DialogProperties = DialogProperties(
    usePlatformDefaultWidth = false,
    usePlatformInsets = false,
)
