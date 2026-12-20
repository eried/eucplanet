import Foundation

/// The keys of the phone's state snapshot this app reads: the shared
/// WatchWire (shared/.../watch/WatchWire.kt), the Wear OS app's own keys.
/// WatchWireTest fails when one here is not one the phone sends.
enum WatchWire {
    static let connected = "c"
    static let speed = "s"
    static let battery = "b"
    static let phoneBattery = "b2"
    static let voltage = "v"
    static let current = "i"
    static let pwm = "p"
    static let temp = "t"
    static let tripKm = "tr"
    static let lightOn = "l"
    static let maxSpeed = "ms"
    static let wheelName = "n"
    static let unitSpeed = "us"
    static let unitDistance = "ud"
    static let unitTemp = "ut"
    static let accent = "ac"
    static let theme = "thm"
    static let gaugeBand = "wgb"
    static let gaugeOrange = "wgo"
    static let gaugeRed = "wgr"
    static let showWheelBattery = "wsb"
    static let showPhoneBattery = "wpb"
    static let showWatchBattery = "wwb"
    static let showSpeedUnit = "wsu"
    static let hapticOnAction = "hap"
    static let screen1Click = "b1c"
    static let screen1Hold = "b1h"
    static let screen2Click = "b2c"
    static let screen2Hold = "b2h"
    static let diag = "dg"
    static let torque = "tq"
    static let pwmDisplay = "wpd"
    static let prioritizePwm = "wpp"
    static let gpsSpeed = "gs"
    static let gpsSource = "gsr"
    static let navActive = "na"
    static let navAngle = "ng"
    static let navPrimary = "np"
    static let navDistance = "nd"
    static let navArrived = "nar"
    static let timestamp = "ts"
}

/// What the watch sends: a command under "cmd" (the shared WatchCommands),
/// and the phone's alarm buzz arrives under "vib" (IosWatchBridge).
enum WatchCommand {
    static let key = "cmd"
    static let vibrateKey = "vib"
    static let horn = "horn"
    static let lightOn = "light_on"
    static let lightOff = "light_off"
    /// An ActionCatalog key the phone runs (a button's binding).
    static let actionPrefix = "action:"
    /// An input event for Service mode's log, sent only while it records.
    static let debugPrefix = "debug:"
}
