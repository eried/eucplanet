import SwiftUI
import WatchKit

/// The dial, then the buttons and details a swipe down, as the Wear OS
/// app's main screen and details page.
struct WatchRootView: View {
    @ObservedObject var model: WatchModel

    var body: some View {
        TabView {
            DialView(model: model)
            ControlsView(model: model)
        }
        .tabViewStyle(.verticalPage)
    }
}

private extension WatchModel {
    var accent: Color { Color(argbHex: string(WatchWire.accent)) ?? Color(red: 0.15, green: 0.78, blue: 0.85) }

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
}

struct DialView: View {
    @ObservedObject var model: WatchModel

    var body: some View {
        let connected = model.wheelConnected
        let speed = model.float(WatchWire.speed) * model.speedFactor
        let maxSpeed = max(model.float(WatchWire.maxSpeed) * model.speedFactor, 1)
        let fraction = connected ? min(max(speed / maxSpeed, 0), 1) : 0
        GeometryReader { geo in
            let size = min(geo.size.width, geo.size.height)
            ZStack {
                Gauge270(fraction: 1, color: .gray.opacity(0.25), width: size * 0.07)
                Gauge270(fraction: fraction, color: gaugeColor(fraction), width: size * 0.07)
                VStack(spacing: 0) {
                    // No dial clock for the phone's Clock switch ("wclk"):
                    // watchOS shows the time in every app's top corner.
                    Text(header)
                        .font(.system(size: size * 0.08, weight: .medium))
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                    Text(connected ? String(Int(speed.rounded())) : "--")
                        .font(.system(size: size * 0.36, weight: .bold, design: .rounded))
                        .monospacedDigit()
                        .foregroundStyle(connected ? model.accent : .secondary)
                        .minimumScaleFactor(0.5)
                    if model.bool(WatchWire.showSpeedUnit, true) {
                        Text(model.speedUnitLabel)
                            .font(.system(size: size * 0.08))
                            .foregroundStyle(.secondary)
                    }
                    // The batteries as on Wear OS: the wheel's while it is
                    // connected, the phone's while it is sending, the watch's own.
                    HStack(spacing: size * 0.04) {
                        if connected && model.bool(WatchWire.showWheelBattery, true) {
                            Label("\(Int(model.float(WatchWire.battery)))%", systemImage: "battery.75percent")
                        }
                        // Below 0 the phone does not know its level (no battery, as on the simulator).
                        if model.phoneHere && model.bool(WatchWire.showPhoneBattery, true) && model.float(WatchWire.phoneBattery) >= 0 {
                            Label("\(Int(model.float(WatchWire.phoneBattery)))%", systemImage: "iphone")
                        }
                        if model.bool(WatchWire.showWatchBattery, true), let pct = watchBatteryPercent {
                            Label("\(pct)%", systemImage: "applewatch")
                        }
                    }
                    .font(.system(size: size * 0.07, weight: .semibold))
                    .labelStyle(.titleAndIcon)
                    .lineLimit(1)
                    .minimumScaleFactor(0.7)
                    .padding(.top, size * 0.02)
                    if connected {
                        Text("\(String(localized: "watch_pwm_label")) \(Int(model.float(WatchWire.pwm)))%")
                            .font(.system(size: size * 0.08, weight: .semibold))
                    }
                }
            }
            .frame(width: geo.size.width, height: geo.size.height)
        }
        .padding(4)
    }

    /// The watch's own battery, read again with each second's tick; nil when watchOS does not know it.
    private var watchBatteryPercent: Int? {
        _ = model.now
        let device = WKInterfaceDevice.current()
        device.isBatteryMonitoringEnabled = true
        let level = device.batteryLevel
        return level < 0 ? nil : Int((level * 100).rounded())
    }

    private var header: String {
        if !model.phoneHere { return String(localized: "watch_map_phone_disconnected") }
        if !model.wheelConnected { return String(localized: "watch_disconnected") }
        return model.string(WatchWire.wheelName)
    }

    /// The phone dashboard's band: orange then red past the rider's thresholds, when it is on.
    private func gaugeColor(_ fraction: Double) -> Color {
        guard model.bool(WatchWire.gaugeBand, true) else { return model.accent }
        let pct = fraction * 100
        if pct >= model.float(WatchWire.gaugeRed) && model.float(WatchWire.gaugeRed) > 0 { return .red }
        if pct >= model.float(WatchWire.gaugeOrange) && model.float(WatchWire.gaugeOrange) > 0 { return .orange }
        return model.accent
    }
}

/// A 270 degree arc open at the bottom, filled to [fraction].
struct Gauge270: View {
    let fraction: Double
    let color: Color
    let width: CGFloat

    var body: some View {
        Circle()
            .trim(from: 0, to: 0.75 * fraction)
            .stroke(color, style: StrokeStyle(lineWidth: width, lineCap: .round))
            .rotationEffect(.degrees(135))
            .padding(width / 2)
    }
}

struct ControlsView: View {
    @ObservedObject var model: WatchModel

    var body: some View {
        let enabled = model.wheelConnected
        ScrollView {
            VStack(spacing: 8) {
                HStack(spacing: 8) {
                    Button { model.send(WatchCommand.horn) } label: {
                        Label(String(localized: "watch_action_horn"), systemImage: "megaphone.fill")
                    }
                    Button {
                        model.send(model.bool(WatchWire.lightOn) ? WatchCommand.lightOff : WatchCommand.lightOn)
                    } label: {
                        Label(String(localized: "watch_action_light"),
                              systemImage: model.bool(WatchWire.lightOn) ? "lightbulb.fill" : "lightbulb")
                    }
                    .tint(model.bool(WatchWire.lightOn) ? model.accent : nil)
                }
                .labelStyle(.iconOnly)
                .font(.title3)
                .disabled(!enabled)
                if enabled {
                    Grid(alignment: .leading, horizontalSpacing: 10, verticalSpacing: 4) {
                        row("V", String(format: "%.1f", model.float(WatchWire.voltage)))
                        row("A", String(format: "%.1f", model.float(WatchWire.current)))
                        row(String(localized: "watch_temp_label"), temperature)
                        row(String(localized: "watch_trip_label"), trip)
                    }
                    .font(.footnote)
                }
            }
        }
    }

    private func row(_ label: String, _ value: String) -> some View {
        GridRow {
            Text(label).foregroundStyle(.secondary)
            Text(value).monospacedDigit()
        }
    }

    private var temperature: String {
        let c = model.float(WatchWire.temp)
        switch model.string(WatchWire.unitTemp) {
        case "F": return String(format: "%.0f °F", c * 9 / 5 + 32)
        case "K": return String(format: "%.0f K", c + 273.15)
        default: return String(format: "%.0f °C", c)
        }
    }

    private var trip: String {
        let km = model.float(WatchWire.tripKm)
        switch model.string(WatchWire.unitDistance) {
        case "mi": return String(format: "%.1f mi", km * 0.621371)
        case "m": return String(format: "%.0f m", km * 1000)
        case "ft": return String(format: "%.0f ft", km * 3280.84)
        default: return String(format: "%.1f km", km)
        }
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
}
