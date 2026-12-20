import Foundation
import SwiftUI
import WatchConnectivity
import WatchKit

/// The phone's last snapshot and the link to it, as the Wear OS app's
/// WatchStateRepository: live messages while both apps are up, the
/// application context otherwise, and "no phone" when nothing came for
/// [staleAfter] seconds (the Wear app's window).
final class WatchModel: NSObject, ObservableObject, WCSessionDelegate {
    static let staleAfter: TimeInterval = 3

    @Published private(set) var state: [String: Any] = [:]
    @Published private(set) var lastUpdate: Date?
    @Published private(set) var now = Date()

    private var ticker: Timer?

    override init() {
        super.init()
        if WCSession.isSupported() {
            WCSession.default.delegate = self
            WCSession.default.activate()
        }
        // Re-evaluates the "no phone" window once a second.
        ticker = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in
            self?.now = Date()
            self?.scriptedSnapshot()
        }
    }

    /// SIMCTL_CHILD_EUC_WATCH_NAV="angle|instruction|distance" (or "arrived|text")
    /// shows that turn cue as if the phone sent it, for scripted runs on the
    /// watch simulator, where the phone link comes and goes. Never on a watch.
    /// SIMCTL_CHILD_EUC_WATCH_STATE='{"c":true,"s":27.4,...}' (WatchWire keys, the
    /// phone's own snapshot format) shows that snapshot as if the phone sent
    /// it, for the store screenshots when the simulator's phone link is down.
    private func scriptedSnapshot() {
        #if targetEnvironment(simulator)
        if let json = ProcessInfo.processInfo.environment["EUC_WATCH_STATE"],
           let data = json.data(using: .utf8),
           let snap = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] {
            state = state.merging(snap) { _, new in new }
            lastUpdate = Date()
        }
        guard let nav = ProcessInfo.processInfo.environment["EUC_WATCH_NAV"] else { return }
        let parts = nav.split(separator: "|", omittingEmptySubsequences: false).map(String.init)
        let arrived = parts.first == "arrived"
        var snap = state
        snap[WatchWire.navActive] = true
        snap[WatchWire.navArrived] = arrived
        snap[WatchWire.navAngle] = arrived ? 0 : (Double(parts.first ?? "") ?? 0)
        snap[WatchWire.navPrimary] = parts.count > 1 ? parts[1] : ""
        snap[WatchWire.navDistance] = parts.count > 2 ? parts[2] : ""
        state = snap
        lastUpdate = Date()
        #endif
    }

    var phoneHere: Bool {
        guard let last = lastUpdate else { return false }
        return now.timeIntervalSince(last) < Self.staleAfter
    }

    var wheelConnected: Bool { phoneHere && bool(WatchWire.connected) }

    func float(_ key: String) -> Double {
        (state[key] as? NSNumber)?.doubleValue ?? 0
    }

    func bool(_ key: String, _ fallback: Bool = false) -> Bool {
        (state[key] as? NSNumber)?.boolValue ?? fallback
    }

    func string(_ key: String) -> String { state[key] as? String ?? "" }

    func send(_ command: String) {
        deliver(command)
        if bool(WatchWire.hapticOnAction, true) { WKInterfaceDevice.current().play(.click) }
    }

    /// The action a dial button is bound to in the phone's Watch settings, or [fallback].
    func binding(_ key: String, _ fallback: String) -> String {
        let bound = string(key)
        return bound.isEmpty ? fallback : bound
    }

    /// Runs a dial button's [action], as the Wear OS dial's fireAction: horn
    /// and light keep their own commands, the rest go as "action:<key>".
    func fire(_ action: String) {
        switch action {
        case WatchAction.none: return
        case "HORN": send(WatchCommand.horn)
        case "LIGHT_TOGGLE": send(bool(WatchWire.lightOn) ? WatchCommand.lightOff : WatchCommand.lightOn)
        default: send(WatchCommand.actionPrefix + action)
        }
    }

    /// An input event for Service mode's log, sent only while the phone records one.
    func debug(_ event: String) {
        if bool(WatchWire.diag) { deliver(WatchCommand.debugPrefix + event) }
    }

    private func deliver(_ command: String) {
        guard WCSession.isSupported() else { return }
        let message = [WatchCommand.key: command]
        if WCSession.default.isReachable {
            WCSession.default.sendMessage(message, replyHandler: nil, errorHandler: nil)
        } else {
            // Queued; the phone app gets it when it wakes.
            WCSession.default.transferUserInfo(message)
        }
    }

    private func take(_ dict: [String: Any]) {
        if let ms = (dict[WatchCommand.vibrateKey] as? NSNumber)?.intValue {
            buzz(ms)
            return
        }
        // The phone's own time of the snapshot: a context read at launch can be
        // old, and must not look fresh. Never later than now.
        let sent = (dict[WatchWire.timestamp] as? NSNumber).map { Date(timeIntervalSince1970: $0.doubleValue / 1000) }
        DispatchQueue.main.async {
            self.state = dict
            self.lastUpdate = min(sent ?? Date(), Date())
            self.now = Date()
        }
    }

    /// The alarm's buzz: the watch's haptic has a fixed length, so a long
    /// one is several, half a second apart, as the iPhone does in the background.
    private func buzz(_ ms: Int) {
        let count = max(1, (ms + 250) / 500)
        for i in 0..<count {
            DispatchQueue.main.asyncAfter(deadline: .now() + .milliseconds(i * 500)) {
                WKInterfaceDevice.current().play(.notification)
            }
        }
    }

    // MARK: WCSessionDelegate

    func session(_ session: WCSession, activationDidCompleteWith state: WCSessionActivationState, error: Error?) {
        let context = session.receivedApplicationContext
        if !context.isEmpty { take(context) }
    }

    func session(_ session: WCSession, didReceiveMessage message: [String: Any]) { take(message) }

    func session(_ session: WCSession, didReceiveApplicationContext applicationContext: [String: Any]) {
        take(applicationContext)
    }
}
