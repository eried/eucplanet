import SwiftUI
import WatchKit

/// The Wear OS app's screens on the Apple Watch (wear/.../ui/components):
/// the dial (MainScreen: speed gauge, PWM, batteries, horn and light), the
/// details page a swipe down (DetailsScreen), and the navigation turn over
/// both while a route runs. Same colours, thresholds and switches.
struct WatchRootView: View {
    @ObservedObject var model: WatchModel

    var body: some View {
        ZStack {
            TabView {
                DialView(model: model)
                DetailsView(model: model)
            }
            .tabViewStyle(.verticalPage)
            if model.navShowing {
                NavView(model: model)
                    .transition(.opacity)
            }
        }
        .animation(.easeInOut(duration: 0.25), value: model.navShowing)
    }
}

/// The phone's theme on the watch, as the Wear OS app's WatchColors: the
/// phone packs it into "thm" (ThemeAccent.packForWatch), in this order;
/// a missing or bad field keeps the Wear OS default.
struct WatchPalette {
    var background = Color.black
    var text = Color.white
    var track = Color(rgb: 0x2A2A2A)
    var fill = Color(rgb: 0x66BB6A)
    var warn = Color(rgb: 0xFFA726)
    var danger = Color(rgb: 0xEF5350)
    var battery = Color(rgb: 0x66BB6A)
    var batteryLow = Color(rgb: 0xE53935)
    var secondary = Color(rgb: 0x9AA0A6)
    var disabled = Color(rgb: 0x606060)
    var onAccent = Color.black
    var gpsExternal = Color(rgb: 0xAB47BC)
    var gpsPhone = Color(rgb: 0x4FC3F7)
    var accent = Color(rgb: 0x26C6DA)

    init() {}

    init(packed: String) {
        let f = packed.split(separator: "|", omittingEmptySubsequences: false).map(String.init)
        func c(_ i: Int, _ fallback: Color) -> Color {
            i < f.count ? (Color(argbHex: f[i]) ?? fallback) : fallback
        }
        let d = WatchPalette()
        // watchOS draws its clock and page dots in white, whatever the app's
        // background: a light phone theme keeps the dark ground, its track
        // and its greys, and still lends its accent and gauge colours.
        let bg = c(0, d.background)
        if bg.isLight {
            onAccent = c(12, d.onAccent)
        } else {
            background = bg
            text = c(9, d.text)
            track = c(3, d.track)
            secondary = c(10, d.secondary)
            disabled = c(11, d.disabled)
            onAccent = c(12, d.onAccent)
        }
        fill = c(4, d.fill)
        warn = c(5, d.warn)
        danger = c(6, d.danger)
        battery = c(7, d.battery)
        batteryLow = c(8, d.batteryLow)
        gpsExternal = c(14, d.gpsExternal)
        gpsPhone = c(15, d.gpsPhone)
        accent = c(16, d.accent)
    }
}

extension WatchModel {
    var palette: WatchPalette { WatchPalette(packed: string(WatchWire.theme)) }

    /// The phone's theme accent (its primary colour).
    var customAccent: Color? { Color(argbHex: string(WatchWire.accent)) }
    var accent: Color { customAccent ?? palette.accent }

    /// The phone sends km/h; the rider's unit converts it here, as on Wear OS.
    var speedFactor: Double {
        switch string(WatchWire.unitSpeed) {
        case "mph": return 0.621371
        case "ms": return 1 / 3.6
        case "kn": return 0.539957
        default: return 1
        }
    }

    var speedUnitLabel: String {
        switch string(WatchWire.unitSpeed) {
        case "mph": return String(localized: "watch_speed_unit_mph")
        case "ms": return "m/s"
        case "kn": return "kn"
        default: return String(localized: "watch_speed_unit")
        }
    }

    var navShowing: Bool { phoneHere && bool(WatchWire.navActive) }

    /// The speed band's colour at this share of the gauge, as SpeedGauge:
    /// with the band on its tiers win, else the custom accent, else green.
    func speedColor(_ fraction: Double) -> Color {
        if bool(WatchWire.gaugeBand, true) {
            let orange = min(max(intOr(WatchWire.gaugeOrange, 65), 5), 95)
            let red = min(max(intOr(WatchWire.gaugeRed, 85), orange + 4), 95)
            if fraction * 100 >= Double(red) { return palette.danger }
            if fraction * 100 >= Double(orange) { return palette.warn }
            return palette.fill
        }
        return customAccent ?? palette.fill
    }

    /// PWM's colour: orange from 60 %, red from 80 %, as the phone dashboard.
    func pwmColor(_ pwm: Double) -> Color {
        if pwm >= 80 { return palette.danger }
        if pwm >= 60 { return palette.warn }
        return customAccent ?? palette.fill
    }

    func intOr(_ key: String, _ fallback: Int) -> Int {
        (state[key] as? NSNumber)?.intValue ?? fallback
    }
}

// MARK: - Dial

struct DialView: View {
    @ObservedObject var model: WatchModel
    private var pal: WatchPalette { model.palette }

    var body: some View {
        GeometryReader { geo in
            let w = geo.size.width
            let h = geo.size.height
            let dim = min(w, h)
            let live = model.wheelConnected
            let kmh = live ? model.float(WatchWire.speed) : 0
            let maxKmh = max(model.float(WatchWire.maxSpeed), 1)
            let fraction = min(max(kmh / maxKmh, 0), 1)
            let gps = model.state[WatchWire.gpsSpeed] as? NSNumber
            ZStack {
                SpeedArc(
                    pal: model.palette,
                    fraction: fraction,
                    color: model.phoneHere ? model.speedColor(fraction) : pal.disabled,
                    showBand: model.bool(WatchWire.gaugeBand, true),
                    orangePct: model.intOr(WatchWire.gaugeOrange, 65),
                    redPct: model.intOr(WatchWire.gaugeRed, 85),
                    gpsFraction: gps.map { min(max($0.doubleValue / maxKmh, 0), 1) },
                    gpsColor: model.string(WatchWire.gpsSource) == "EXTERNAL" ? pal.gpsExternal : pal.gpsPhone
                )
                .frame(width: dim, height: dim)
                .position(x: w / 2, y: h / 2)

                VStack(spacing: dim * 0.012) {
                    SpeedReadout(model: model, kmh: kmh, fraction: fraction, live: live, dim: dim)
                    PwmRow(model: model, live: live, dim: dim)
                    BatteryRow(model: model, live: live, dim: dim)
                    if !live {
                        Text(model.phoneHere
                             ? String(localized: "watch_disconnected")
                             : String(localized: "watch_map_phone_disconnected"))
                            .font(.system(size: dim * 0.065, weight: .medium))
                            .foregroundStyle(pal.secondary)
                            .lineLimit(1)
                            .minimumScaleFactor(0.6)
                    }
                }
                .frame(width: dim * 0.78)
                .position(x: w / 2, y: h / 2 - dim * 0.05)

                ActionButtons(model: model, dim: dim)
                    .position(x: w / 2, y: h / 2 + dim * 0.36)
            }
        }
        .background(pal.background)
        .ignoresSafeArea()
    }
}

/// The 260 degree gauge of the Wear OS dial: track, the speed arc, the thin
/// colour band outside it, the ticks and the GPS speed dot.
struct SpeedArc: View {
    let pal: WatchPalette
    let fraction: Double
    let color: Color
    let showBand: Bool
    let orangePct: Int
    let redPct: Int
    let gpsFraction: Double?
    let gpsColor: Color

    private let start = 140.0
    private let sweep = 260.0

    var body: some View {
        Canvas { ctx, size in
            let dim = min(size.width, size.height)
            let thick = dim * 0.05
            let radius = dim / 2 - thick - dim * 0.025
            let c = CGPoint(x: size.width / 2, y: size.height / 2)

            func arc(_ r: CGFloat, _ from: Double, _ length: Double) -> Path {
                var p = Path()
                p.addArc(center: c, radius: r, startAngle: .degrees(from), endAngle: .degrees(from + length), clockwise: false)
                return p
            }
            func point(_ r: CGFloat, _ deg: Double) -> CGPoint {
                let a = deg * .pi / 180
                return CGPoint(x: c.x + r * cos(a), y: c.y + r * sin(a))
            }

            ctx.stroke(arc(radius, start, sweep), with: .color(pal.track),
                       style: StrokeStyle(lineWidth: thick, lineCap: .round))
            if showBand {
                let band = thick * 0.35
                let bandR = radius + thick * 0.55 + band * 0.5
                let o = min(max(Double(orangePct) / 100, 0.05), 0.95)
                let r = min(max(Double(redPct) / 100, o + 0.04), 0.95)
                let style = StrokeStyle(lineWidth: band, lineCap: .butt)
                ctx.stroke(arc(bandR, start, sweep * o), with: .color(pal.fill.opacity(0.65)), style: style)
                ctx.stroke(arc(bandR, start + sweep * o, sweep * (r - o)), with: .color(pal.warn.opacity(0.65)), style: style)
                ctx.stroke(arc(bandR, start + sweep * r, sweep * (1 - r)), with: .color(pal.danger.opacity(0.65)), style: style)
            }
            if fraction * sweep > 0.5 {
                ctx.stroke(arc(radius, start, sweep * fraction), with: .color(color),
                           style: StrokeStyle(lineWidth: thick, lineCap: .round))
            }
            if let g = gpsFraction {
                let p = point(radius, start + sweep * g)
                let dot = thick * 0.45
                ctx.fill(Path(ellipseIn: CGRect(x: p.x - dot * 1.45, y: p.y - dot * 1.45, width: dot * 2.9, height: dot * 2.9)), with: .color(.black))
                ctx.fill(Path(ellipseIn: CGRect(x: p.x - dot, y: p.y - dot, width: dot * 2, height: dot * 2)), with: .color(gpsColor))
            }
            for i in stride(from: 0, through: 24, by: 4) {
                let deg = start + sweep * Double(i) / 24
                let major = i % 8 == 0
                var tick = Path()
                tick.move(to: point(radius + thick * 0.1, deg))
                tick.addLine(to: point(radius + thick * 0.7, deg))
                ctx.stroke(tick, with: .color(pal.secondary.opacity(major ? 1 : 0.35)), lineWidth: major ? 1.5 : 0.8)
            }
        }
    }
}

/// The speed with its unit to the right; an invisible copy of the unit on
/// the left keeps the digits centred, as on Wear OS.
struct SpeedReadout: View {
    @ObservedObject var model: WatchModel
    private var pal: WatchPalette { model.palette }
    let kmh: Double
    let fraction: Double
    let live: Bool
    let dim: CGFloat

    var body: some View {
        let prioritize = model.bool(WatchWire.prioritizePwm)
        let size = dim * (prioritize ? 0.17 : 0.27)
        let showUnit = model.bool(WatchWire.showSpeedUnit, true)
        let unit = Text(model.speedUnitLabel)
            .font(.system(size: dim * 0.07, weight: .medium))
            .padding(.bottom, size * 0.14)
        HStack(alignment: .lastTextBaseline, spacing: dim * 0.015) {
            if showUnit { unit.hidden() }
            Text(live ? String(Int((kmh * model.speedFactor).rounded())) : "--")
                .font(.system(size: size, weight: .bold))
                .monospacedDigit()
                .foregroundStyle(model.phoneHere ? model.speedColor(fraction) : pal.disabled)
                .lineLimit(1)
                .minimumScaleFactor(0.5)
            if showUnit { unit.foregroundStyle(pal.secondary) }
        }
    }
}

/// PWM as a bar, a number or both (Settings, Watch, PWM indicator).
struct PwmRow: View {
    @ObservedObject var model: WatchModel
    private var pal: WatchPalette { model.palette }
    let live: Bool
    let dim: CGFloat

    var body: some View {
        let mode = model.string(WatchWire.pwmDisplay)
        let showBar = mode != "NUMBERS"
        let showNumber = mode != "BAR"
        let prioritize = model.bool(WatchWire.prioritizePwm)
        let pwm = live ? model.float(WatchWire.pwm) : 0
        let color = live ? model.pwmColor(pwm) : pal.disabled
        HStack(spacing: dim * 0.03) {
            if showBar {
                GeometryReader { g in
                    ZStack(alignment: .leading) {
                        Capsule().fill(pal.track)
                        Capsule().fill(color).frame(width: g.size.width * min(max(pwm / 100, 0), 1))
                    }
                }
                .frame(width: dim * (showNumber ? 0.42 : 0.56), height: dim * (prioritize ? 0.05 : 0.032))
            }
            if showNumber {
                Text(live ? "\(Int(pwm.rounded()))%" : "--%")
                    .font(.system(size: dim * (prioritize ? 0.16 : 0.075), weight: .semibold))
                    .monospacedDigit()
                    .foregroundStyle(color)
            }
        }
    }
}

/// The wheel's, the phone's and the watch's batteries, each behind its switch.
struct BatteryRow: View {
    @ObservedObject var model: WatchModel
    private var pal: WatchPalette { model.palette }
    let live: Bool
    let dim: CGFloat

    var body: some View {
        let font = Font.system(size: dim * 0.075, weight: .semibold)
        HStack(spacing: dim * 0.045) {
            if live && model.bool(WatchWire.showWheelBattery, true) {
                item(Int(model.float(WatchWire.battery))) { WheelGlyph().frame(width: dim * 0.07, height: dim * 0.07) }
            }
            // Below 0 the phone does not know its level (no battery, as on the simulator).
            if model.phoneHere && model.bool(WatchWire.showPhoneBattery, true) && model.float(WatchWire.phoneBattery) >= 0 {
                item(Int(model.float(WatchWire.phoneBattery))) { Image(systemName: "iphone") }
            }
            if model.bool(WatchWire.showWatchBattery, true), let pct = watchBatteryPercent {
                item(pct) { Image(systemName: "applewatch") }
            }
        }
        .font(font)
        .monospacedDigit()
        .lineLimit(1)
        .minimumScaleFactor(0.7)
    }

    private func item<Icon: View>(_ pct: Int, @ViewBuilder icon: () -> Icon) -> some View {
        let color = tint(pct)
        return HStack(spacing: dim * 0.015) {
            icon()
            Text("\(pct)")
        }
        .foregroundStyle(color)
    }

    /// Wear OS's batteryTint: red under 15 %, orange under 30 %.
    func tint(_ pct: Int) -> Color {
        if pct <= 0 { return pal.disabled }
        if pct < 15 { return pal.batteryLow }
        if pct < 30 { return pal.warn }
        return pal.battery
    }

    /// The watch's own battery, read again with each second's tick; nil when watchOS does not know it.
    private var watchBatteryPercent: Int? {
        _ = model.now
        let device = WKInterfaceDevice.current()
        device.isBatteryMonitoringEnabled = true
        let level = device.batteryLevel
        return level < 0 ? nil : Int((level * 100).rounded())
    }
}

/// A small wheel: the tyre, its hub and the handle on top (Wear OS's WheelIcon).
struct WheelGlyph: View {
    var body: some View {
        Canvas { ctx, size in
            let d = min(size.width, size.height)
            let tyre = CGRect(x: (size.width - d * 0.78) / 2, y: d * 0.2, width: d * 0.78, height: d * 0.78)
            ctx.stroke(Path(ellipseIn: tyre.insetBy(dx: d * 0.07, dy: d * 0.07)), with: .foreground, lineWidth: d * 0.14)
            ctx.fill(Path(ellipseIn: CGRect(x: tyre.midX - d * 0.09, y: tyre.midY - d * 0.09, width: d * 0.18, height: d * 0.18)), with: .foreground)
            ctx.fill(Path(roundedRect: CGRect(x: tyre.midX - d * 0.2, y: 0, width: d * 0.4, height: d * 0.14), cornerRadius: d * 0.07), with: .foreground)
        }
    }
}

/// The dial's two round buttons, bound in the phone's Watch settings as the
/// Wear OS dial's: a tap runs the click action, a hold the hold action (a hold
/// with none bound counts as a tap), horn and light unless the rider changed
/// them. A button with nothing bound is left out. The first keeps the accent;
/// the light shows whether it is on. They work with the phone there and no
/// wheel (music, recording, the voice report), dimmed, as on Wear OS.
struct ActionButtons: View {
    @ObservedObject var model: WatchModel
    private var pal: WatchPalette { model.palette }
    let dim: CGFloat
    @State private var hint: String?
    @State private var hintShown = 0

    var body: some View {
        HStack(spacing: dim * 0.07) {
            button(WatchWire.screen1Click, "HORN", WatchWire.screen1Hold, primary: true)
            button(WatchWire.screen2Click, "LIGHT_TOGGLE", WatchWire.screen2Hold, primary: false)
        }
        .opacity(model.wheelConnected ? 1 : 0.45)
        .overlay(alignment: .top) {
            if let hint {
                Text(hint)
                    .font(.system(size: dim * 0.06, weight: .medium))
                    .foregroundStyle(pal.text)
                    .lineLimit(1)
                    .minimumScaleFactor(0.6)
                    .padding(.horizontal, dim * 0.04)
                    .padding(.vertical, dim * 0.015)
                    .background(Capsule().fill(pal.track))
                    .fixedSize()
                    .offset(y: -dim * 0.1)
            }
        }
    }

    @ViewBuilder
    private func button(_ clickKey: String, _ clickDefault: String, _ holdKey: String, primary: Bool) -> some View {
        let click = model.binding(clickKey, clickDefault)
        let hold = model.binding(holdKey, WatchAction.none)
        let isLight = click == "LIGHT_TOGGLE"
        let lightOn = model.bool(WatchWire.lightOn)
        if let icon = isLight ? (lightOn ? "flashlight.on.fill" : "flashlight.off.fill")
            : WatchAction.icon(click) ?? WatchAction.icon(hold) {
            RoundAction(icon: icon,
                        fill: primary || (isLight && lightOn) ? model.accent : pal.track,
                        ink: primary || (isLight && lightOn) ? pal.onAccent : pal.secondary,
                        size: dim * 0.2,
                        action: { tap(click, hold) },
                        onHold: { held(click, hold) })
                .accessibilityLabel(WatchAction.label(click) ?? WatchAction.label(hold) ?? "")
        }
    }

    private func tap(_ click: String, _ hold: String) {
        // No phone: a queued horn would sound whenever the link came back.
        guard model.phoneHere else { return }
        if click == WatchAction.none, hold != WatchAction.none {
            let label = WatchAction.label(hold) ?? hold
            show(String(format: NSLocalizedString("watch_action_long_press_hint", comment: ""), label))
        } else {
            model.debug("tapButton act=\(click)")
            model.fire(click)
        }
    }

    private func held(_ click: String, _ hold: String) {
        guard model.phoneHere else { return }
        guard hold != WatchAction.none else { return tap(click, hold) }
        model.debug("holdButton act=\(hold)")
        model.fire(hold)
        show(WatchAction.label(hold) ?? hold)
    }

    /// A short line over the buttons, as the Wear OS dial's notice.
    private func show(_ text: String) {
        hintShown += 1
        let mine = hintShown
        hint = text
        DispatchQueue.main.asyncAfter(deadline: .now() + 2) {
            if hintShown == mine { hint = nil }
        }
    }
}

/// What a dial button shows for a bound action: the Wear OS dial's table
/// (WatchActionMeta.kt), its Material icons as SF Symbols, its labels.
enum WatchAction {
    static let none = "NONE"

    private static let table: [String: (icon: String, label: String)] = [
        "HORN": ("megaphone.fill", "watch_action_horn"),
        "LIGHT_TOGGLE": ("flashlight.on.fill", "watch_action_light"),
        "LOCK_TOGGLE": ("lock.fill", "watch_action_lock"),
        "SAFETY_TOGGLE": ("shield.fill", "watch_action_safety"),
        "SAFETY_ON": ("shield.fill", "watch_action_safety_on"),
        "SAFETY_OFF": ("shield.fill", "watch_action_safety_off"),
        "VOICE_ANNOUNCE": ("person.wave.2.fill", "watch_action_voice"),
        "VOICE_LISTEN": ("mic.fill", "watch_action_listen"),
        "RECORD_TOGGLE": ("record.circle.fill", "watch_action_record"),
        "RECORD_START": ("record.circle.fill", "watch_action_record_start"),
        "RECORD_STOP": ("record.circle.fill", "watch_action_record_stop"),
        "MUSIC_START": ("music.note.list", "watch_action_music_start"),
        "MEDIA_PLAY_PAUSE": ("playpause.fill", "watch_action_media_play"),
        "MEDIA_PAUSE": ("pause.fill", "watch_action_media_pause"),
        "MEDIA_NEXT": ("forward.end.fill", "watch_action_media_next"),
        "MEDIA_PREVIOUS": ("backward.end.fill", "watch_action_media_prev"),
        "PHONE_VOLUME_UP": ("speaker.wave.3.fill", "watch_action_phone_volume_up"),
        "PHONE_VOLUME_DOWN": ("speaker.wave.1.fill", "watch_action_phone_volume_down"),
        "PHONE_MUTE_TOGGLE": ("speaker.slash.fill", "watch_action_phone_mute"),
        "PHONE_TORCH_TOGGLE": ("flashlight.off.fill", "watch_action_phone_torch"),
        "ENGINE_SOUND_TOGGLE": ("waveform", "watch_action_engine_sound"),
    ]

    static func icon(_ action: String) -> String? { table[action]?.icon }

    static func label(_ action: String) -> String? {
        table[action].map { NSLocalizedString($0.label, comment: "") }
    }
}

struct RoundAction: View {
    let icon: String
    let fill: Color
    let ink: Color
    let size: CGFloat
    let action: () -> Void
    var onHold: (() -> Void)? = nil

    var body: some View {
        Image(systemName: icon)
            .font(.system(size: size * 0.4, weight: .semibold))
            .foregroundStyle(ink)
            .frame(width: size, height: size)
            .background(Circle().fill(fill))
            .contentShape(Circle())
            .onTapGesture(perform: action)
            .onLongPressGesture(minimumDuration: 0.5) { (onHold ?? action)() }
            .accessibilityAddTraits(.isButton)
    }
}

// MARK: - Details

/// The Wear OS details page: the wheel and its speed, then the live values.
struct DetailsView: View {
    @ObservedObject var model: WatchModel
    private var pal: WatchPalette { model.palette }

    var body: some View {
        let live = model.wheelConnected
        let v = model.float(WatchWire.voltage)
        let a = model.float(WatchWire.current)
        let pwm = model.float(WatchWire.pwm)
        let tempC = model.float(WatchWire.temp)
        let value = model.customAccent ?? pal.accent
        let speedFraction = min(max(model.float(WatchWire.speed) / max(model.float(WatchWire.maxSpeed), 1), 0), 1)
        ScrollView {
            VStack(spacing: 6) {
                Text(live ? model.string(WatchWire.wheelName) : String(localized: "watch_disconnected"))
                    .font(.system(size: 15, weight: .bold))
                    .foregroundStyle(pal.text)
                    .lineLimit(1)
                    .minimumScaleFactor(0.6)
                HStack(alignment: .lastTextBaseline, spacing: 4) {
                    Text(live ? String(Int((model.float(WatchWire.speed) * model.speedFactor).rounded())) : "--")
                        .font(.system(size: 26, weight: .bold))
                        .monospacedDigit()
                        .foregroundStyle(live ? model.speedColor(speedFraction) : pal.disabled)
                    Text(model.speedUnitLabel)
                        .font(.system(size: 13, weight: .medium))
                        .foregroundStyle(pal.secondary)
                }
                Grid(horizontalSpacing: 8, verticalSpacing: 3) {
                    row("watch_voltage_label", live ? String(format: "%.1f V", v) : "--", value)
                    row("watch_current_label", live ? String(format: "%.1f A", a) : "--", value)
                    row("watch_power_label", live ? String(format: "%.0f W", v * a) : "--", value)
                    row("watch_torque_label", live ? String(format: "%.1f", model.float(WatchWire.torque)) : "--", value)
                    row("watch_temp_label", live ? temperature(tempC) : "--", live ? tempColor(tempC) : pal.fill)
                    row("watch_pwm_label", live ? String(format: "%.0f %%", pwm) : "--", live ? model.pwmColor(pwm) : pal.fill)
                    row("watch_trip_label", live ? trip : "--", value)
                }
                .font(.system(size: 14))
            }
            .frame(maxWidth: .infinity)
        }
        .background(pal.background.ignoresSafeArea())
    }

    private func row(_ key: String.LocalizationValue, _ text: String, _ color: Color) -> some View {
        GridRow {
            Text(String(localized: key))
                .foregroundStyle(pal.secondary)
                .gridColumnAlignment(.trailing)
                .lineLimit(1)
                .minimumScaleFactor(0.7)
            Text(text)
                .foregroundStyle(color)
                .monospacedDigit()
                .gridColumnAlignment(.leading)
                .lineLimit(1)
        }
    }

    /// Wear OS's temperature tiers: orange over 45 °C, red over 60 °C.
    private func tempColor(_ c: Double) -> Color {
        if let accent = model.customAccent { return accent }
        if c > 60 { return pal.danger }
        if c > 45 { return pal.warn }
        return pal.fill
    }

    private func temperature(_ c: Double) -> String {
        switch model.string(WatchWire.unitTemp) {
        case "F": return String(format: "%.0f °F", c * 9 / 5 + 32)
        case "K": return String(format: "%.0f K", c + 273.15)
        default: return String(format: "%.0f °C", c)
        }
    }

    private var trip: String {
        let km = model.float(WatchWire.tripKm)
        switch model.string(WatchWire.unitDistance) {
        case "mi": return String(format: "%.2f mi", km * 0.621371)
        case "m": return String(format: "%.0f m", km * 1000)
        case "ft": return String(format: "%.0f ft", km * 3280.84)
        default: return String(format: "%.2f km", km)
        }
    }
}

// MARK: - Navigation

/// The phone's turn cue on the wrist (Wear OS's navigation overlay): the
/// arrow turned to the next manoeuvre, its instruction and the distance,
/// or the flag once arrived.
struct NavView: View {
    @ObservedObject var model: WatchModel

    var body: some View {
        GeometryReader { geo in
            let dim = min(geo.size.width, geo.size.height)
            let arrived = model.bool(WatchWire.navArrived)
            VStack(spacing: dim * 0.04) {
                Group {
                    if arrived {
                        Image(systemName: "flag.fill")
                            .font(.system(size: dim * 0.3))
                    } else {
                        NavArrow()
                            .frame(width: dim * 0.32, height: dim * 0.36)
                            .rotationEffect(.degrees(model.float(WatchWire.navAngle)))
                    }
                }
                .foregroundStyle(model.accent)
                .frame(height: dim * 0.4)
                Text(model.string(WatchWire.navPrimary))
                    .font(.system(size: dim * 0.09, weight: .bold))
                    .foregroundStyle(model.palette.text)
                    .multilineTextAlignment(.center)
                    .lineLimit(2)
                    .minimumScaleFactor(0.6)
                if !arrived {
                    Text(model.string(WatchWire.navDistance))
                        .font(.system(size: dim * 0.13, weight: .bold))
                        .foregroundStyle(model.accent)
                        .lineLimit(1)
                        .minimumScaleFactor(0.6)
                }
            }
            .frame(width: geo.size.width, height: geo.size.height)
            .background(model.palette.background)
        }
        .ignoresSafeArea()
    }
}

/// The navigation arrowhead: a point on top, a notch in the base.
struct NavArrow: Shape {
    func path(in r: CGRect) -> Path {
        var p = Path()
        p.move(to: CGPoint(x: r.midX, y: r.minY))
        p.addLine(to: CGPoint(x: r.maxX, y: r.maxY))
        p.addLine(to: CGPoint(x: r.midX, y: r.maxY - r.height * 0.18))
        p.addLine(to: CGPoint(x: r.minX, y: r.maxY))
        p.closeSubpath()
        return p
    }
}

extension Color {
    /// "#AARRGGBB" (or "#RRGGBB"), as the phone sends its theme accent.
    init?(argbHex: String) {
        var hex = argbHex.trimmingCharacters(in: .whitespaces)
        if hex.hasPrefix("#") { hex.removeFirst() }
        guard let v = UInt64(hex, radix: 16), hex.count == 8 || hex.count == 6 else { return nil }
        let a = hex.count == 8 ? Double((v >> 24) & 0xFF) / 255 : 1
        self.init(.sRGB,
                  red: Double((v >> 16) & 0xFF) / 255,
                  green: Double((v >> 8) & 0xFF) / 255,
                  blue: Double(v & 0xFF) / 255,
                  opacity: a)
    }

    /// True for a light colour (relative luminance over one half).
    var isLight: Bool {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        UIColor(self).getRed(&r, green: &g, blue: &b, alpha: &a)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b > 0.5
    }

    init(rgb: UInt32) {
        self.init(.sRGB,
                  red: Double((rgb >> 16) & 0xFF) / 255,
                  green: Double((rgb >> 8) & 0xFF) / 255,
                  blue: Double(rgb & 0xFF) / 255,
                  opacity: 1)
    }
}
