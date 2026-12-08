using Toybox.Graphics;
using Toybox.Lang;
using Toybox.Math;

//! Port of wear/.../SpeedGauge.kt. 260-degree arc with the opening at the
//! BOTTOM, optional safety band on the outside, speed numeral + unit label
//! centered inside. Layout mirrors the Wear OS dial 1:1; visual diffs flow
//! either direction.
module SpeedGauge {

    const COLOR_TRACK = 0x2A2A2A;
    const COLOR_DIM = 0x9AA0A6;
    const COLOR_SAFE = 0x2ECC40;
    const COLOR_WARN = 0xFFB400;
    const COLOR_DANGER = 0xE74C3C;

    //! Where the last draw put the dial (centre, the arc's inner edge, the
    //! outer edge of the colour band) and the numeral's top, so the view can
    //! fit the clock around them.
    var lastCx as Lang.Number = 0;
    var lastCy as Lang.Number = 0;
    var lastOuterR as Lang.Number = 0;
    var lastInnerR as Lang.Number = 0;
    var lastNumTop as Lang.Number = 0;

    //! Draws the gauge centered on the Dc. Speed text + unit are drawn last
    //! so they win over the arc.
    //! Older CIQ runtimes (3.1.6 era, Fenix 5/5s/5x) cap method arity
    //! at 9, so the snapshot is passed in whole instead of unpacked into
    //! individual params. Reads every field it needs from `s` directly.
    function draw(
        dc as Graphics.Dc,
        s as WatchSnapshot,
        isSemiOctagon as Lang.Boolean
    ) as Void {
        var speedKmh = s.speedKmh;
        var maxSpeedKmh = s.maxSpeedKmh;
        var speedUnit = s.speedUnit;
        var showColorBand = s.showGaugeBand;
        var orangeThresholdPct = s.gaugeOrangeThresholdPct;
        var redThresholdPct = s.gaugeRedThresholdPct;
        var gpsSpeedKmh = s.gpsSpeedKmh;
        var showSpeedUnit = s.showSpeedUnit;
        var prioritizePwm = s.prioritizePwm;
        var w = dc.getWidth();
        var h = dc.getHeight();
        var dim = w < h ? w : h;
        var cx = w / 2;
        var cy = (h * 50) / 100;

        var arcThickness = (dim * 6) / 100;
        var arcInset = (dim * 5) / 100;
        var arcRadius = (dim / 2) - arcThickness - arcInset;

        // Wear OS Canvas uses 0°=East, clockwise-positive, startAngle=140°,
        // sweep=260°. That traces from lower-left, UP through the top, to
        // lower-right, opening at the bottom (the 100° gap between angles
        // 40° and 140° in Wear coords).
        //
        // CIQ uses 0°=East, counter-clockwise-positive (math convention).
        // Same visual arc → start at CIQ 220° (=Wear 140°, lower-left),
        // end at CIQ 320° (=Wear 40°, lower-right), going CLOCKWISE on
        // screen which in CIQ angle terms means decreasing angle, i.e.
        // ARC_CLOCKWISE.
        var ARC_DIR = Graphics.ARC_CLOCKWISE;
        var START = 220;
        var END = 320;
        var SWEEP = 360 - (END - START); // 260°, going the long way through the top

        var maxSafe = maxSpeedKmh > 0.0 ? maxSpeedKmh : 1.0;
        var frac = speedKmh / maxSafe;
        if (frac < 0) { frac = 0.0; }
        if (frac > 1.0) { frac = 1.0; }

        var orangeFrac = clamp01(orangeThresholdPct / 100.0, 0.05, 0.95);
        var redFrac = clamp01(redThresholdPct / 100.0, orangeFrac + 0.04, 0.95);

        var speedColor;
        if (showColorBand && frac >= redFrac) {
            speedColor = COLOR_DANGER;
        } else if (showColorBand && frac >= orangeFrac) {
            speedColor = COLOR_WARN;
        } else {
            speedColor = COLOR_SAFE;
        }

        // Track arc (dark grey background).
        dc.setPenWidth(arcThickness);
        dc.setColor(Palette.fill(COLOR_TRACK), Graphics.COLOR_TRANSPARENT);
        dc.drawArc(cx, cy, arcRadius, ARC_DIR, START, END);

        // Thin safety band on the OUTSIDE of the arc. Three coloured
        // sections: safe (green) / warn (orange) / danger (red). Only drawn
        // when the rider has the band enabled in phone settings. A 1-bit
        // screen cannot tell the three apart, so it skips the band.
        if (showColorBand && !Palette.isMono()) {
            var bandThickness = (arcThickness * 25) / 100;
            if (bandThickness < 2) { bandThickness = 2; }
            var bandRadius = arcRadius + ((arcThickness * 60) / 100) + (bandThickness / 2);
            dc.setPenWidth(bandThickness);

            // Translate fractions along the sweep into CIQ angles, decreasing
            // from START down through 0°, wrapping to 360°, ending at END.
            var orangeAngle = wrapDeg(START - (SWEEP * orangeFrac).toNumber());
            var redAngle    = wrapDeg(START - (SWEEP * redFrac).toNumber());

            dc.setColor(COLOR_SAFE, Graphics.COLOR_TRANSPARENT);
            dc.drawArc(cx, cy, bandRadius, ARC_DIR, START, orangeAngle);
            dc.setColor(COLOR_WARN, Graphics.COLOR_TRANSPARENT);
            dc.drawArc(cx, cy, bandRadius, ARC_DIR, orangeAngle, redAngle);
            dc.setColor(COLOR_DANGER, Graphics.COLOR_TRANSPARENT);
            dc.drawArc(cx, cy, bandRadius, ARC_DIR, redAngle, END);
        }

        // Speed arc on top of the track.
        if (frac > 0.005) {
            dc.setPenWidth(arcThickness);
            dc.setColor(Palette.fg(speedColor), Graphics.COLOR_TRANSPARENT);
            var speedEnd = wrapDeg(START - (SWEEP * frac).toNumber());
            dc.drawArc(cx, cy, arcRadius, ARC_DIR, START, speedEnd);
        }

        // GPS extra-speed dot. Skipped when -1 (sentinel for "not present").
        if (gpsSpeedKmh >= 0.0) {
            var gpsFrac = gpsSpeedKmh / maxSafe;
            if (gpsFrac > 1.0) { gpsFrac = 1.0; }
            var gpsAngle = wrapDeg(START - (SWEEP * gpsFrac).toNumber());
            var rad = Math.toRadians(gpsAngle);
            var dotR = (arcThickness * 45) / 100;
            var dx = cx + (arcRadius * Math.cos(rad)).toNumber();
            var dy = cy - (arcRadius * Math.sin(rad)).toNumber();
            dc.setColor(Graphics.COLOR_BLACK, Graphics.COLOR_TRANSPARENT);
            dc.fillCircle(dx, dy, (dotR * 145) / 100);
            dc.setColor(Graphics.COLOR_WHITE, Graphics.COLOR_TRANSPARENT);
            dc.fillCircle(dx, dy, dotR);
        }

        // Speed numeral + unit. Speed sits with its vertical center at ~40%
        // of the gauge height; unit label hugs the speed's right side at a
        // smaller size, baseline-aligned to look anchored rather than free-
        // floating. Matches the Wear OS dial layout 1:1.
        var displaySpeed = Units.convertSpeedFromKmh(speedKmh, speedUnit).toNumber();
        var speedText = displaySpeed.format("%d");

        // Pick a font that fits the inner area. FONT_NUMBER_THAI_HOT is
        // the SDK's largest numeral font (huge) and overflows everywhere;
        // FONT_NUMBER_HOT is the right "speedometer" size on 416-px
        // watches. When the rider has [prioritizePwm] on, drop two font
        // tiers (HOT → MILD) so the speed becomes a small caption and
        // PWM becomes the focal element below, mirrors the Wear OS
        // dial's prioritize-PWM size swap.
        var speedFont = prioritizePwm
            ? Graphics.FONT_NUMBER_MILD
            : Graphics.FONT_NUMBER_HOT;
        // Instinct sub-screen layout: PWM lives in the top-right window, so
        // keep the speed numeral compact (MEDIUM) and centered so it stays
        // left of that window instead of clipping into it.
        if (isSemiOctagon) {
            speedFont = Graphics.FONT_NUMBER_MEDIUM;
        }
        var innerW = (arcRadius * 2) - arcThickness * 2;
        var textW = dc.getTextWidthInPixels(speedText, speedFont);
        if (!prioritizePwm && textW > (innerW * 70) / 100) {
            speedFont = Graphics.FONT_NUMBER_MEDIUM;
            textW = dc.getTextWidthInPixels(speedText, speedFont);
        }
        var fontH = Graphics.getFontHeight(speedFont);

        // Speed Y position. On a round watch (dim = h = w) we want it
        // around 33% of view height (matches the Wear OS dial). On a
        // rectangular bike computer (dim = w < h) we anchor to the gauge
        // center instead so the speed tracks the smaller arc rather than
        // floating near the top of the screen.
        var speedY;
        if (isSemiOctagon) {
            // 27%: as high as the numeral can sit without touching the arc's
            // top, which lifts the stacked unit off the battery row below while
            // staying clear of the top-right window.
            speedY = (h * 27) / 100;
        } else if (w == h) {
            speedY = (h * 33) / 100;
        } else {
            speedY = cy - (arcRadius * 45) / 100;
        }

        // The unit sits to the right of the numeral, baseline-aligned: "28 km/h".
        // Its spot used to be fixed, and on a small dial (Forerunner 55) or with
        // three digits it ran into the arc. So measure: the unit has to end
        // inside the arc's inner edge at its own height. If it does not, slide
        // the pair left (at most until the pair is centred), then step the
        // numeral down a font size and measure again.
        var unitText = showSpeedUnit ? Units.speedUnitLabel(speedUnit) : "";
        var unitFont = Graphics.FONT_XTINY;
        var unitW = showSpeedUnit ? dc.getTextWidthInPixels(unitText, unitFont) : 0;
        var unitH = Graphics.getFontHeight(unitFont);
        var gap = 4;
        var shift = 0;
        if (showSpeedUnit && !isSemiOctagon) {
            var innerR = arcRadius - (arcThickness / 2) - 3;
            var tiers = [Graphics.FONT_NUMBER_HOT, Graphics.FONT_NUMBER_MEDIUM,
                         Graphics.FONT_NUMBER_MILD, Graphics.FONT_SMALL];
            var i = 0;
            while (i < tiers.size() - 1 && tiers[i] != speedFont) { i++; }
            while (true) {
                var unitY = speedY + (fontH * 18) / 100 - 1;
                var unitReach = halfChord(innerR, unitY - unitH / 2, unitY + unitH / 2, cy);
                var numReach = halfChord(innerR, speedY - (fontH * 40) / 100, speedY + (fontH * 40) / 100, cy);
                var over = (textW / 2) + gap + unitW - unitReach;
                var maxShift = (gap + unitW) / 2;
                if (over <= 0) { shift = 0; break; }
                if (over <= maxShift && (textW / 2) + over <= numReach) { shift = over; break; }
                if (i >= tiers.size() - 1) { shift = maxShift; break; }
                i++;
                speedFont = tiers[i];
                textW = dc.getTextWidthInPixels(speedText, speedFont);
                fontH = Graphics.getFontHeight(speedFont);
            }
        } else if (isSemiOctagon) {
            // Instinct: the top-right window (EucPlanetView.drawPwmSubcircle,
            // centre 82% w / 18% h) sits over the numeral's right end, and a
            // three-digit speed lost its last digit under it. The lens frame
            // around the window hides the display out to about 23% of the
            // short side (40 px on the 176 px Instinct 2), well past the
            // window itself. Slide the numeral left as far as the arc allows,
            // then step the font down until it clears the frame.
            var subCx = (w * 82) / 100;
            var subCy = (h * 18) / 100;
            var subR = (dim * 23) / 100;
            var innerR = arcRadius - (arcThickness / 2) - 2;
            var tiers = [Graphics.FONT_NUMBER_MEDIUM, Graphics.FONT_NUMBER_MILD, Graphics.FONT_SMALL];
            var i = 0;
            while (true) {
                var top = speedY - (fontH * 40) / 100;
                var bottom = speedY + (fontH * 40) / 100;
                var ny = subCy < top ? top : (subCy > bottom ? bottom : subCy);
                var dy = subCy - ny;
                var need = 0;
                if (dy * dy < subR * subR) {
                    var maxRight = subCx - Math.sqrt((subR * subR - dy * dy).toFloat()).toNumber();
                    need = cx + (textW / 2) - maxRight;
                }
                var room = halfChord(innerR, top, bottom, cy) - (textW / 2);
                if (need <= 0) { shift = 0; break; }
                if (need <= room) { shift = need; break; }
                if (i >= tiers.size() - 1) { shift = room > 0 ? room : 0; break; }
                i++;
                speedFont = tiers[i];
                textW = dc.getTextWidthInPixels(speedText, speedFont);
                fontH = Graphics.getFontHeight(speedFont);
            }
        }

        // Speed text drawn with top-aligned anchor (CIQ default) plus
        // VCENTER for clean vertical centering. Anchor the right edge so the
        // unit label can sit to its right.
        var speedRightX = cx + (textW / 2) - shift;
        lastCx = cx;
        lastCy = cy;
        lastInnerR = arcRadius - arcThickness / 2;
        var bandT = (arcThickness * 25) / 100;
        if (bandT < 2) { bandT = 2; }
        lastOuterR = arcRadius + ((arcThickness * 60) / 100) + bandT;
        // VCENTER centres the font box on speedY. The digits start about a
        // descent below the box top (measured: Forerunner 965 and 55); the
        // Venu Sq 2's number font runs 7 px taller, so allow 3/4 of it.
        lastNumTop = speedY - fontH / 2 + (Graphics.getFontDescent(speedFont) * 3) / 4;
        dc.setColor(Palette.fg(speedColor), Graphics.COLOR_TRANSPARENT);
        dc.drawText(speedRightX, speedY,
                    speedFont, speedText,
                    Graphics.TEXT_JUSTIFY_RIGHT | Graphics.TEXT_JUSTIFY_VCENTER);

        // Skipped entirely when the rider has [showSpeedUnit] off.
        if (showSpeedUnit) {
            dc.setColor(Palette.fg(COLOR_DIM), Graphics.COLOR_TRANSPARENT);
            if (isSemiOctagon) {
                // Stack the unit centered under the numeral. On the Instinct
                // face the right-hand suffix ran into the arc, so this keeps
                // the big number centered and the unit fully clear of the dial.
                dc.drawText(cx - shift, speedY + (fontH / 2) + (unitH / 2),
                            unitFont, unitText,
                            Graphics.TEXT_JUSTIFY_CENTER | Graphics.TEXT_JUSTIFY_VCENTER);
            } else {
                dc.drawText(speedRightX + gap,
                            speedY + (fontH * 18) / 100 - 1,
                            unitFont, unitText,
                            Graphics.TEXT_JUSTIFY_LEFT | Graphics.TEXT_JUSTIFY_VCENTER);
            }
        }
    }

    //! Half the width of the circle of radius [r] around [cy] across the band
    //! from [top] to [bottom]: how far right of centre text in that band can
    //! reach without crossing the circle. Uses the band edge farther from [cy].
    function halfChord(r as Lang.Number, top as Lang.Number, bottom as Lang.Number, cy as Lang.Number) as Lang.Number {
        var dTop = cy - top;
        if (dTop < 0) { dTop = -dTop; }
        var dBottom = bottom - cy;
        if (dBottom < 0) { dBottom = -dBottom; }
        var d = dTop > dBottom ? dTop : dBottom;
        if (d >= r) { return 0; }
        return Math.sqrt((r * r - d * d).toFloat()).toNumber();
    }

    function clamp01(value as Lang.Float, lo as Lang.Float, hi as Lang.Float) as Lang.Float {
        if (value < lo) { return lo; }
        if (value > hi) { return hi; }
        return value;
    }

    //! Normalise a degree value into [0, 360). CIQ's drawArc tolerates
    //! out-of-range angles inconsistently across firmware versions, so
    //! everything fed to it goes through this helper.
    function wrapDeg(deg as Lang.Number) as Lang.Number {
        var d = deg % 360;
        if (d < 0) { d += 360; }
        return d;
    }
}
