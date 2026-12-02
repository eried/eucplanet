package com.eried.eucplanet.platform

import androidx.compose.ui.text.PlatformTextStyle

/**
 * Text without the padding Android reserves above and below a font's glyphs
 * (includeFontPadding = false), where a couple of pixels decide whether a
 * small label fits. Other platforms add no such padding: null.
 */
expect val tightPlatformTextStyle: PlatformTextStyle?
