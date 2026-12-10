using Toybox.WatchUi;
using Toybox.Graphics;
using Toybox.Lang;
using Toybox.System;
using Toybox.Timer;
using Toybox.Math;

//! Main dial. Port of the Wear OS dial (wear MainScreen.kt): speed gauge
//! centered, PWM bar, battery row (wheel / phone / watch), two touch
//! buttons on the lower half, nav overlay floating over the gauge when the
//! phone popup is active.
//!
//! Renders on the main UI thread inside `onUpdate(dc)`. State changes come
//! in from the PhoneBridge listener which calls `WatchState.update` and
//! then triggers `WatchUi.requestUpdate()` via our registered callback.
class EucPlanetView extends WatchUi.View {

    //! Redraws once a second even when no phone message arrives, so the
    //! "stale-frame" detector kicks in: if `now - lastUpdateMs > 10 s`
    //! the dial shows the disconnected placeholder.
    private var _refreshTimer as Timer.Timer? = null;

    //! Debug-only synthetic-data preload timer. Fires once 4 s after onShow
    //! and is a no-op when a real phone frame has already landed.
    private var _demoTimer as Timer.Timer? = null;

    //! Cached bitmap resources. Loaded once in onLayout to avoid hammering
    //! the resource pipeline on every onUpdate (phone frames + onTick).
    //! Drawn in drawHornLight / drawBatteryRow.
    private var _iconHorn as WatchUi.BitmapResource? = null;
    private var _iconLight as WatchUi.BitmapResource? = null;

    //! Which touch slot (1 or 2, 0 = none) was just tapped, for the ~300 ms
    //! press flash. Riding gloves and sun glare make it impossible to tell a
    //! missed tap from a dead binding without visible confirmation.
    private var _pressedSlot as Lang.Number = 0;
    private var _pressTimer as Timer.Timer? = null;

    //! Delegate calls this on a recognised touch-slot tap/hold. Flashes the
    //! button face so the rider sees the press landed (haptic covers feel,
    //! this covers sight).
    function notifyTouch(slot as Lang.Number) as Void {
        _pressedSlot = slot;
        WatchUi.requestUpdate();
        if (_pressTimer == null) { _pressTimer = new Timer.Timer(); }
        _pressTimer.stop();
        _pressTimer.start(method(:onPressFlashEnd), 300, /* repeat = */ false);
    }

    function onPressFlashEnd() as Void {
        _pressedSlot = 0;
        WatchUi.requestUpdate();
    }
    private var _iconWheel as WatchUi.BitmapResource? = null;
    private var _iconPhone as WatchUi.BitmapResource? = null;
    private var _iconWatch as WatchUi.BitmapResource? = null;

    //! True on Instinct-family displays (semi-octagon), which carry a small
    //! round sub-screen in the top-right. Detected once in onLayout; drives the
    //! Instinct dial path (PWM in the sub-circle, compact speed clear of it).
    private var _semiOctagon as Lang.Boolean = false;
    //! Battery icon size (px); the bitmaps are 24x24.
    const BATT_ICON = 24;
    //! Venu Sq and other rectangular screens: the clock goes in a corner.
    private var _rectangle as Lang.Boolean = false;

    function initialize() {
        View.initialize();
    }

    function onLayout(dc as Graphics.Dc) as Void {
        // Instinct family reports a semi-octagon screen and carries the
        // top-right sub-circle. Detect once so the per-frame draw can branch.
        _semiOctagon =
            (System.getDeviceSettings().screenShape == System.SCREEN_SHAPE_SEMI_OCTAGON);
        _rectangle =
            (System.getDeviceSettings().screenShape == System.SCREEN_SHAPE_RECTANGLE);
        // Cache bitmap resources so the per-frame redraw doesn't keep
        // re-resolving the resource handle.
        _iconHorn = WatchUi.loadResource(Rez.Drawables.IconHorn);
        _iconLight = WatchUi.loadResource(Rez.Drawables.IconLight);
        _iconWheel = WatchUi.loadResource(Rez.Drawables.IconWheel);
        _iconPhone = WatchUi.loadResource(Rez.Drawables.IconPhone);
        _iconWatch = WatchUi.loadResource(Rez.Drawables.IconWatch);
    }

    function onShow() as Void {
        WatchState.setListener(method(:requestRedraw));
        _refreshTimer = new Timer.Timer();
        _refreshTimer.start(method(:onTick), 1000, true);
        maybeLoadDemo();
    }

    //! Release builds (the store .iq, and any .prg built with -r) carry this
    //! empty variant, so a rider without a phone sees "waiting for phone",
    //! never invented telemetry.
    (:release)
    function maybeLoadDemo() as Void {
    }

    //! Debug builds only (simulator runs): a synthetic frame so the dial
    //! layout can be previewed without a phone attached.
    (:debug)
    function maybeLoadDemo() as Void {
        // Only fire when the dial is still waiting on the phone. As soon as
        // a real frame lands `phoneSynced` flips true and we leave the demo
        // path alone.
        if (WatchState.snapshot.phoneSynced) { return; }
        var d = {
            "k" => "state",
            "c" => true,
            "n" => "Demo V14",
            "s" => 28.5,
            "b" => 78,
            "b2" => 64,
            "v" => 95.4,
            "i" => 12.3,
            "p" => 42.0,
            "t" => 38.0,
            "tr" => 12.34,
            "tq" => 5.6,
            "l" => false,
            "ms" => 70.0,
            "ch" => true,
            "cl" => true,
            "us" => "kmh",
            "ud" => "km",
            "ut" => "C",
            "ac" => "default",
            "wko" => true,
            "wsb" => true,
            "wpb" => true,
            "wwb" => true,
            "wpd" => "BOTH",
            "wsu" => true,
            "wclk" => false,
            "wpp" => false,
            "wrot" => 0,
            "wgb" => true,
            "wgo" => 65,
            "wgr" => 85,
            "wce" => false, // demo never self-closes; layout-preview frame only
            "s1c" => "NONE",
            "s1h" => "NONE",
            "s2c" => "NONE",
            "s2h" => "NONE",
            "b1c" => "HORN",
            "b1h" => "NONE",
            "b2c" => "LIGHT_TOGGLE",
            "b2h" => "NONE",
            "hap" => false,
            "gs" => -1.0,
            "gsr" => "",
            "na" => false,
            "ng" => 0.0,
            "np" => "",
            "nd" => "",
            "nar" => false,
            "ts" => System.getTimer()
        };
        WatchState.update(d);
    }

    function onHide() as Void {
        WatchState.setListener(null);
        if (_refreshTimer != null) {
            _refreshTimer.stop();
            _refreshTimer = null;
        }
    }

    function onTick() as Void {
        maybeAutoClose();
        WatchUi.requestUpdate();
    }

    //! Self-exit fallback for "Auto-stop on watch". Fires ONLY when the rider
    //! enabled the toggle (s.closeOnExit, pushed from the phone) AND we had a
    //! live phone link (phoneSynced) that has now gone silent for well past the
    //! 10 s "Disconnected" window. If the toggle is off we never self-exit --
    //! the dial just keeps waiting for the phone to come back (unchanged
    //! behaviour). The phone normally closes us promptly via an explicit
    //! KIND_QUIT; this only matters when that QUIT never arrived (phone
    //! crashed / was killed before it could send).
    //!
    //! 60 s, not the original 20 s. A congested link can stall the phone feed
    //! for tens of seconds mid-ride, and at 20 s that stall closed the app on
    //! the rider's wrist, indistinguishable from a real quit (field report
    //! 2026-09-02). A missed QUIT is rare and closing a minute later costs
    //! nothing; closing during a ride costs the rider their dial.
    function maybeAutoClose() as Void {
        var s = WatchState.snapshot;
        if (!s.closeOnExit) { return; }
        if (!s.phoneSynced) { return; }
        if (s.lastUpdateMs <= 0) { return; }
        if ((System.getTimer() - s.lastUpdateMs) > 60000) {
            System.exit();
        }
    }

    function requestRedraw() as Void {
        WatchUi.requestUpdate();
    }

    function onUpdate(dc as Graphics.Dc) as Void {
        // A draw that throws (unexpected value, resource hiccup) would otherwise
        // crash the whole dial. Contain it: the frame is skipped and the next
        // redraw (phone frame or the 1 s tick) recovers.
        try {
            drawFrame(dc);
        } catch (e) {
        }
    }

    function drawFrame(dc as Graphics.Dc) as Void {
        dc.setColor(Graphics.COLOR_WHITE, Graphics.COLOR_BLACK);
        dc.clear();

        var s = WatchState.snapshot;
        var now = System.getTimer();
        // 10s tolerance: when the rider backgrounds the phone app, the
        // GarminBridge coroutine often pauses for a few seconds before
        // Android resumes it. A 3s window flagged "Disconnected" while
        // the rider was just glancing at notifications. 10s holds the
        // dial visible long enough for normal background blips.
        var stale = s.lastUpdateMs > 0 && (now - s.lastUpdateMs) > 10000;

        // Only two placeholder branches: no phone yet, or stale (phone
        // went away). When the phone IS publishing but no wheel is
        // connected, render the dial with zeroed telemetry, matches the
        // Wear OS dial, which shows the full layout with "0" speed and
        // dashes for battery / voltage rather than a placeholder text.
        // Horn / light buttons stay drawn but greyed so the rider can
        // still see the layout.
        if (!s.phoneSynced) {
            drawCenterText(dc, WatchUi.loadResource(Rez.Strings.WaitingPhone));
            return;
        }
        if (stale) {
            drawCenterText(dc, WatchUi.loadResource(Rez.Strings.Disconnected));
            return;
        }

        // Main dial. Drawn regardless of wheel-connection state; the
        // wheel telemetry naturally zeros out when disconnected.
        SpeedGauge.draw(dc, s, _semiOctagon);
        if (s.showClock && !_semiOctagon) {
            drawClock(dc);
        }

        // Order matters: PWM under speed, battery row under PWM, horn/light
        // at the bottom. All in the inner safe area so they don't clip the
        // surrounding arc. Mirrors the wear MainScreen.kt layout.
        // On Instinct (semi-octagon) PWM moves into the top-right sub-circle
        // window instead of a centre badge.
        if (_semiOctagon) {
            drawPwmSubcircle(dc, s);
        } else {
            drawPwmBadge(dc, s);
        }
        drawBatteryRow(dc, s);
        // Buttons greyed when no wheel is connected, same UX as the Wear OS
        // dial: dial stays visible, controls show but read as inactive.
        drawHornLight(dc, s, /* enabled = */ s.connected);

        if (s.navActive) {
            drawNavOverlay(dc, s);
        }
    }

    //! The watch's own time, in its own 12/24 h setting, when the rider
    //! turns the clock on. Round screens: centred between the arc's top and
    //! the speed digits, left out when there's no room. Rectangular screens
    //! (Venu Sq): too little room under the arc, so it goes in the top-right
    //! corner, clear of the dial's outer band and the rounded screen corner.
    //! The Instinct's lens window covers that space, so the caller skips it.
    private function drawClock(dc as Graphics.Dc) as Void {
        var w = dc.getWidth();
        var t = System.getClockTime();
        var hr = t.hour;
        var txt;
        if (System.getDeviceSettings().is24Hour) {
            txt = hr.format("%02d") + ":" + t.min.format("%02d");
        } else {
            hr = hr % 12;
            if (hr == 0) { hr = 12; }
            txt = hr.format("%d") + ":" + t.min.format("%02d");
        }
        dc.setColor(Palette.fg(Graphics.COLOR_WHITE), Graphics.COLOR_TRANSPARENT);

        if (_rectangle) {
            // Garmin doesn't report the corner radius; the Venu Sq 2's is
            // about 12% of the width. m keeps the box's top-right point 3 px
            // inside that rounded corner.
            var cornerR = (w * 12) / 100;
            var m = cornerR - ((cornerR - 3) * 707) / 1000;
            var outerR = SpeedGauge.lastOuterR + 4;
            var fonts = [Graphics.FONT_TINY, Graphics.FONT_XTINY];
            for (var i = 0; i < fonts.size(); i += 1) {
                var f = fonts[i];
                var x0 = w - m - dc.getTextWidthInPixels(txt, f);
                var y1 = m + Graphics.getFontHeight(f);
                // The box's point nearest the dial centre must clear the dial.
                var nx = (x0 > SpeedGauge.lastCx ? x0 : SpeedGauge.lastCx) - SpeedGauge.lastCx;
                var ny = y1 - SpeedGauge.lastCy;
                if (nx * nx + ny * ny >= outerR * outerR) {
                    dc.drawText(w - m, m, f, txt, Graphics.TEXT_JUSTIFY_RIGHT);
                    return;
                }
            }
            return;
        }

        // Centre it between the arc's inner edge (at the clock's half width)
        // and the numeral's top; a fixed 20% height touched the digits on
        // the 454 px Forerunner 965.
        var font = Graphics.FONT_XTINY;
        var halfW = dc.getTextWidthInPixels(txt, font) / 2 + 2;
        var r = SpeedGauge.lastInnerR - 2;
        var top = SpeedGauge.lastCy - Math.sqrt((r * r - halfW * halfW).toFloat()).toNumber();
        // No room: leave it out rather than touch the arc or the speed.
        var glyphH = Graphics.getFontAscent(font) - Graphics.getFontDescent(font);
        if (SpeedGauge.lastNumTop - top < glyphH + 6) { return; }
        var y = (top + SpeedGauge.lastNumTop) / 2;
        dc.drawText(w / 2, y, font, txt,
                    Graphics.TEXT_JUSTIFY_CENTER | Graphics.TEXT_JUSTIFY_VCENTER);
    }

    //! Center-aligned text with line-break support. CIQ's drawText doesn't
    //! honour `\n`, so split + stack manually. Used for the disconnected /
    //! waiting-for-phone placeholders where copy comes in pre-wrapped from
    //! the shared strings.xml (matches wear/.../strings.xml).
    private function drawCenterText(dc as Graphics.Dc, text as Lang.String) as Void {
        var cx = dc.getWidth() / 2;
        var cy = dc.getHeight() / 2;
        dc.setColor(Graphics.COLOR_WHITE, Graphics.COLOR_TRANSPARENT);
        var lines = splitLines(text);
        var font = Graphics.FONT_SMALL;
        var lineH = Graphics.getFontHeight(font);
        var totalH = lineH * lines.size();
        var y = cy - (totalH / 2);
        for (var i = 0; i < lines.size(); i += 1) {
            dc.drawText(cx, y + i * lineH, font, lines[i],
                        Graphics.TEXT_JUSTIFY_CENTER);
        }
    }

    private function splitLines(text as Lang.String) as Lang.Array {
        var lines = [];
        var current = "";
        for (var i = 0; i < text.length(); i += 1) {
            var ch = text.substring(i, i + 1);
            if (ch.equals("\n")) {
                lines.add(current);
                current = "";
            } else {
                current = current + ch;
            }
        }
        lines.add(current);
        return lines;
    }

    //! PWM bar + percentage. When the rider has Prioritize PWM enabled,
    //! the bar grows ~2x in width and height, the percentage scales up to
    //! a real number font, and the speed numeral above shrinks (handled
    //! in SpeedGauge.draw) so PWM becomes the focal element. Mirrors the
    //! Wear OS dial's prioritize-PWM size hierarchy.
    private function drawPwmBadge(dc as Graphics.Dc, s as WatchSnapshot) as Void {
        var w = dc.getWidth();
        var h = dc.getHeight();
        var cx = w / 2;
        var pct = s.pwmPercent;
        var color = Palette.fg(pct >= 90 ? SpeedGauge.COLOR_DANGER
                  : pct >= 70 ? SpeedGauge.COLOR_WARN
                  : SpeedGauge.COLOR_SAFE);

        var showBar = s.pwmDisplay.equals("BAR") || s.pwmDisplay.equals("BOTH");
        var showNum = s.pwmDisplay.equals("NUMBERS") || s.pwmDisplay.equals("BOTH");
        var priority = s.prioritizePwm;

        if (priority) {
            // Priority layout: number centered above a wider centered bar,
            // sitting at the dial's vertical midpoint so it reads as the
            // focal element rather than a caption sitting beside the bar.
            var barW = (w * 55) / 100;
            var barH = (h * 4)  / 100;
            if (barH < 6) { barH = 6; }
            var pctFont = Graphics.FONT_TINY;
            var pctH = Graphics.getFontHeight(pctFont);
            var gap = 2;

            // showNum-only and showBar-only fall back to the centered
            // single-element rendering at the same vertical center (50%).
            var totalH = (showNum ? pctH : 0)
                       + (showNum && showBar ? gap : 0)
                       + (showBar ? barH : 0);
            var top = (h * 50) / 100 - (totalH / 2);
            var floorY = pwmFloor(h, s);
            if (top + totalH > floorY) { top = floorY - totalH; }

            if (showNum) {
                dc.setColor(color, Graphics.COLOR_TRANSPARENT);
                dc.drawText(cx, top, pctFont,
                            pct.format("%d") + "%",
                            Graphics.TEXT_JUSTIFY_CENTER);
                top += pctH + gap;
            }
            if (showBar) {
                var barX = cx - (barW / 2);
                dc.setColor(Palette.fill(SpeedGauge.COLOR_TRACK), Graphics.COLOR_TRANSPARENT);
                dc.fillRoundedRectangle(barX, top, barW, barH, barH / 2);
                var fillW = (barW * pct.toNumber()) / 100;
                if (fillW > barW) { fillW = barW; }
                if (fillW > 0) {
                    dc.setColor(color, Graphics.COLOR_TRANSPARENT);
                    dc.fillRoundedRectangle(barX, top, fillW, barH, barH / 2);
                }
            }
            return;
        }

        // Default (non-priority) layout: thin bar with the % anchored to
        // its right, vertically centered. Both pieces hug y=50%.
        var y = (h * 50) / 100;
        var barW = (w * 32) / 100;
        var barH = (h * 18) / 1000;
        if (barH < 6) { barH = 6; }
        var pctFont = Graphics.FONT_XTINY;
        var pctOffset = (w * 3) / 100;
        var pctWReserve = (w * 14) / 100;

        // The number is centred on the thin bar, so its digits hang below it.
        // On small screens (Forerunner 55) they landed on the battery icons:
        // lift the row until the digits' baseline and the bar both end above
        // the icons.
        var pctFontH = Graphics.getFontHeight(pctFont);
        var digitsBottom = showNum
            ? (barH / 2) - (pctFontH / 2) + Graphics.getFontAscent(pctFont)
            : 0;
        var rowBottom = digitsBottom > barH ? digitsBottom : barH;
        var floorY = pwmFloor(h, s);
        if (y + rowBottom > floorY) { y = floorY - rowBottom; }

        var groupW = showBar && showNum ? (barW + pctWReserve) : (showBar ? barW : pctWReserve);
        var groupX = cx - (groupW / 2);

        if (showBar) {
            dc.setColor(Palette.fill(SpeedGauge.COLOR_TRACK), Graphics.COLOR_TRANSPARENT);
            dc.fillRoundedRectangle(groupX, y, barW, barH, barH / 2);
            var fillW = (barW * pct.toNumber()) / 100;
            if (fillW > barW) { fillW = barW; }
            if (fillW > 0) {
                dc.setColor(color, Graphics.COLOR_TRANSPARENT);
                dc.fillRoundedRectangle(groupX, y, fillW, barH, barH / 2);
            }
        }
        if (showNum) {
            dc.setColor(color, Graphics.COLOR_TRANSPARENT);
            var textX = showBar ? (groupX + barW + pctOffset) : cx;
            var justify = showBar ? Graphics.TEXT_JUSTIFY_LEFT : Graphics.TEXT_JUSTIFY_CENTER;
            var pctH = Graphics.getFontHeight(pctFont);
            dc.drawText(textX, y + (barH / 2) - (pctH / 2),
                        pctFont, pct.format("%d") + "%", justify);
        }
    }

    //! PWM % + coloured ring drawn inside the Instinct top-right sub-circle
    //! window. An opaque backing covers the gauge arc that passes behind the
    //! window; colour follows the same thresholds as the centre badge.
    private function drawPwmSubcircle(dc as Graphics.Dc, s as WatchSnapshot) as Void {
        var w = dc.getWidth();
        var h = dc.getHeight();
        var dim = w < h ? w : h;
        // instinct2 profile: 62x62 window at display x113,y0 on 176 px ->
        // centre ~82% w, ~18% h, radius ~16% of the shorter side. Fractions
        // hold across the Instinct family (all have a top-right sub-circle).
        var cx = (w * 82) / 100;
        var cy = (h * 18) / 100;
        var r  = (dim * 16) / 100;

        var pct = s.pwmPercent;
        var connected = s.connected;
        var color = Palette.fg(pct >= 90 ? SpeedGauge.COLOR_DANGER
                  : pct >= 70 ? SpeedGauge.COLOR_WARN
                  : SpeedGauge.COLOR_SAFE);

        // Follow the rider's PWM display choice, same vocabulary as the centre
        // badge: BAR -> ring only, NUMBERS -> number only, BOTH -> ring + number.
        var showBar = s.pwmDisplay.equals("BAR") || s.pwmDisplay.equals("BOTH");
        var showNum = s.pwmDisplay.equals("NUMBERS") || s.pwmDisplay.equals("BOTH");
        if (!showBar && !showNum) { showNum = true; } // never leave the window blank

        var ringW = (dim * 5) / 100;
        if (ringW < 4) { ringW = 4; }
        var outerR = r;
        var innerR = r - ringW;

        // Opaque backing so the gauge arc behind never bleeds into the window.
        dc.setColor(Graphics.COLOR_BLACK, Graphics.COLOR_TRANSPARENT);
        dc.fillCircle(cx, cy, outerR + (dim * 2) / 100);

        if (showBar) {
            // Track ring (outer disc minus inner disc), then the coloured fill
            // arc from the top, clockwise, proportional to PWM.
            dc.setColor(Palette.fill(SpeedGauge.COLOR_TRACK), Graphics.COLOR_TRANSPARENT);
            dc.fillCircle(cx, cy, outerR);
            dc.setColor(Graphics.COLOR_BLACK, Graphics.COLOR_TRANSPARENT);
            dc.fillCircle(cx, cy, innerR);
            if (connected && pct > 0) {
                var frac = pct / 100.0;
                if (frac > 0.999) { frac = 0.999; }
                var endA = SpeedGauge.wrapDeg(90 - (360 * frac).toNumber());
                dc.setPenWidth(ringW);
                dc.setColor(color, Graphics.COLOR_TRANSPARENT);
                dc.drawArc(cx, cy, (outerR + innerR) / 2, Graphics.ARC_CLOCKWISE, 90, endA);
            }
        }

        if (showNum) {
            // Bigger numeral when no ring shares the window, bigger again when
            // the rider prioritises PWM (mirrors the centre badge's size bump).
            var pctFont;
            if (!showBar) {
                pctFont = s.prioritizePwm ? Graphics.FONT_SMALL : Graphics.FONT_TINY;
            } else {
                pctFont = s.prioritizePwm ? Graphics.FONT_TINY : Graphics.FONT_XTINY;
            }
            dc.setColor(connected ? color : Palette.fg(SpeedGauge.COLOR_DIM), Graphics.COLOR_TRANSPARENT);
            var label = connected ? pct.format("%d") : "--";
            dc.drawText(cx, cy, pctFont, label,
                        Graphics.TEXT_JUSTIFY_CENTER | Graphics.TEXT_JUSTIFY_VCENTER);
        }
    }

    //! Three battery readouts in a row, stacked vertically per cell:
    //! icon on top, percentage below. This packs more horizontal room
    //! per cell than the side-by-side layout, so on narrower watches the
    //! values stop crowding the safety band and each other. The block
    //! centers vertically around y=64%.
    //! Top of the battery block (icons), shared by the row and the PWM
    //! badge above it so the two can't overlap.
    private function batteryBlockTop(h as Lang.Number) as Lang.Number {
        var blockH = BATT_ICON + 1 + Graphics.getFontHeight(Graphics.FONT_XTINY);
        return (h * 64) / 100 - (blockH / 2);
    }

    //! Lowest y the PWM badge may reach: 3 px above the battery icons, or
    //! unlimited when no battery is shown.
    private function pwmFloor(h as Lang.Number, s as WatchSnapshot) as Lang.Number {
        if (!s.showWheelBattery && !s.showPhoneBattery && !s.showWatchBattery) {
            return h;
        }
        return batteryBlockTop(h) - 3;
    }

    private function drawBatteryRow(dc as Graphics.Dc, s as WatchSnapshot) as Void {
        var w = dc.getWidth();
        var h = dc.getHeight();
        var fields = [];
        if (s.showWheelBattery) { fields.add({:icon => _iconWheel, :pct => s.batteryPercent}); }
        if (s.showPhoneBattery) { fields.add({:icon => _iconPhone, :pct => s.phoneBatteryPercent}); }
        if (s.showWatchBattery) { fields.add({:icon => _iconWatch, :pct => readWatchBatteryPercent()}); }
        if (fields.size() == 0) { return; }

        var rowW = (w * 55) / 100;
        var rowLeft = (w / 2) - (rowW / 2);
        var step = rowW / fields.size();
        var font = Graphics.FONT_XTINY;
        var iconW = BATT_ICON;
        var iconH = BATT_ICON;
        var stackGap = 1;
        // Center the icon+text block vertically around 64%. On Instinct
        // (semi-octagon) this clears the stacked "km/h" above because the
        // buttons below sit lower and smaller there (drawHornLight).
        var blockTop = batteryBlockTop(h);
        var iconY = blockTop;
        var textY = blockTop + iconH + stackGap;

        for (var i = 0; i < fields.size(); i += 1) {
            var f = fields[i];
            var cx = rowLeft + (step / 2) + (step * i);
            var pctText = f[:pct].format("%d");
            if (f[:icon] != null) {
                dc.drawBitmap(cx - (iconW / 2), iconY, f[:icon]);
            }
            dc.setColor(Palette.fg(batteryColor(f[:pct])), Graphics.COLOR_TRANSPARENT);
            dc.drawText(cx, textY, font, pctText, Graphics.TEXT_JUSTIFY_CENTER);
        }
    }

    //! Horn + light buttons drawn as filled circles near the bottom of the
    //! safe area, with 24x24 megaphone/flashlight icons centred
    //! inside each circle. Tap targets handled in the Delegate via `onTap`
    //! over the same fractional regions; keep both in sync.
    //!
    //! Button radius is 10% of width - 7% is ~3 mm on a Fenix,
    //! unusable with riding gloves. Centred at 84% height so the circle
    //! stays on the round glass on small MIP faces (Fenix 8 Solar 240x240)
    //! while clearing the battery row above.
    private function drawHornLight(dc as Graphics.Dc, s as WatchSnapshot, enabled as Lang.Boolean) as Void {
        var w = dc.getWidth();
        var h = dc.getHeight();
        // Instinct: a little lower, so the battery numbers above keep clear
        // of the button rings (both were hidden on 1-bit screens before).
        var btnY = (h * (_semiOctagon ? 88 : 84)) / 100;
        var btnR = (w * (_semiOctagon ? 9 : 10)) / 100;
        var leftX = (w * 36) / 100;
        var rightX = (w * 64) / 100;

        // A button shows whenever its slot is bound, and its face follows the
        // BINDING: horn / light keep their icons, anything else shows the
        // slot's numeral - the same "Button 1 / Button 2" the phone Settings
        // names. The old fixed horn+light faces made a rebound slot invisible:
        // a Fenix 8 rider bound Lock to touch Button 1, saw only a horn, and
        // concluded touch didn't work at all.
        drawTouchButton(dc, s, enabled, leftX, btnY, btnR, s.screen1Click, s.screen1Hold, 1);
        drawTouchButton(dc, s, enabled, rightX, btnY, btnR, s.screen2Click, s.screen2Hold, 2);
    }

    //! One touch button face. [click]/[hold] are the slot's bindings; the
    //! button is hidden only when both are NONE (slot fully unbound).
    //! (Max 9 params on older CIQ targets - the numeral derives from [slot].)
    private function drawTouchButton(
        dc as Graphics.Dc, s as WatchSnapshot, enabled as Lang.Boolean,
        x as Lang.Number, y as Lang.Number, r as Lang.Number,
        click as Lang.String, hold as Lang.String, slot as Lang.Number
    ) as Void {
        var bound = !(click.equals("NONE") && hold.equals("NONE"));
        if (!bound) { return; }
        var iconOffset = 24 / 2;

        var bg;
        var icon = null;
        if (click.equals("LIGHT_TOGGLE")) {
            bg = (s.lightOn && enabled) ? 0xFFB400 : (enabled ? 0x444444 : 0x1A1A1A);
            icon = _iconLight;
        } else if (click.equals("HORN")) {
            bg = enabled ? 0x29B6F6 : 0x1A1A1A;
            icon = _iconHorn;
        } else {
            bg = enabled ? 0x29B6F6 : 0x1A1A1A;
        }
        // Press flash: invert to white for ~300 ms so the rider SEES the tap
        // landed. Gloves mute the haptic and glare hides subtle changes.
        var pressed = _pressedSlot == slot;
        if (pressed) { bg = 0xFFFFFF; }
        if (Palette.isMono() && !pressed) {
            // 1-bit screen: the colour fills round to white and hide the white
            // icon. Draw a black disc with a white ring instead: thin when
            // usable, thick while the light is on, none while disabled.
            var lit = click.equals("LIGHT_TOGGLE") && s.lightOn && enabled;
            dc.setColor(Graphics.COLOR_BLACK, Graphics.COLOR_TRANSPARENT);
            dc.fillCircle(x, y, r);
            if (enabled) {
                dc.setColor(Graphics.COLOR_WHITE, Graphics.COLOR_TRANSPARENT);
                dc.setPenWidth(lit ? 4 : 2);
                dc.drawCircle(x, y, r - (lit ? 2 : 1));
                dc.setPenWidth(1);
            }
        } else {
            dc.setColor(bg, Graphics.COLOR_TRANSPARENT);
            dc.fillCircle(x, y, r);
        }
        if (icon != null && !pressed) {
            dc.drawBitmap(x - iconOffset, y - iconOffset, icon);
        } else {
            dc.setColor(pressed ? Graphics.COLOR_BLACK : Graphics.COLOR_WHITE,
                        Graphics.COLOR_TRANSPARENT);
            dc.drawText(x, y, Graphics.FONT_TINY, slot.toString(),
                        Graphics.TEXT_JUSTIFY_CENTER | Graphics.TEXT_JUSTIFY_VCENTER);
        }
    }

    //! Navigation arrow + distance line, mirroring the Wear OS nav popup.
    private function drawNavOverlay(dc as Graphics.Dc, s as WatchSnapshot) as Void {
        var cx = dc.getWidth() / 2;
        var cy = dc.getHeight() / 2;
        var r = (dc.getWidth() * 22) / 100;

        dc.setColor(Graphics.COLOR_BLACK, Graphics.COLOR_TRANSPARENT);
        dc.fillCircle(cx, cy, r);
        dc.setColor(Graphics.COLOR_WHITE, Graphics.COLOR_TRANSPARENT);
        dc.drawCircle(cx, cy, r);

        if (s.navArrived) {
            dc.drawText(cx, cy, Graphics.FONT_TINY, "Arrived",
                        Graphics.TEXT_JUSTIFY_CENTER | Graphics.TEXT_JUSTIFY_VCENTER);
            return;
        }
        // Arrow as a triangle rotated by s.navAngle (degrees, 0 = up).
        // CIQ doesn't have transform matrices on Dc; draw three points by hand.
        var rad = (s.navAngle - 90) * 3.14159265 / 180.0;
        var ax = cx + (r * 0.55 * Math.cos(rad)).toNumber();
        var ay = cy + (r * 0.55 * Math.sin(rad)).toNumber();
        var bx = cx + (r * 0.4 * Math.cos(rad + 2.4)).toNumber();
        var by = cy + (r * 0.4 * Math.sin(rad + 2.4)).toNumber();
        var ccx = cx + (r * 0.4 * Math.cos(rad - 2.4)).toNumber();
        var ccy = cy + (r * 0.4 * Math.sin(rad - 2.4)).toNumber();
        dc.fillPolygon([[ax, ay], [bx, by], [ccx, ccy]]);

        dc.drawText(cx, cy + r + 4, Graphics.FONT_XTINY, s.navDistance,
                    Graphics.TEXT_JUSTIFY_CENTER);
    }

    //! Watch's own battery percent. CIQ exposes this on System.Stats.
    private function readWatchBatteryPercent() as Lang.Number {
        var stats = System.getSystemStats();
        if (stats has :battery) {
            return stats.battery.toNumber();
        }
        return 0;
    }

    //! Battery-row colour rule. Reds at <=15%, ambers at <=30%, otherwise green.
    private function batteryColor(pct as Lang.Number) as Lang.Number {
        if (pct <= 15) { return SpeedGauge.COLOR_DANGER; }
        if (pct <= 30) { return SpeedGauge.COLOR_WARN; }
        return SpeedGauge.COLOR_SAFE;
    }
}

