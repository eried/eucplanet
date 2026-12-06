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
        }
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
        guard WCSession.isSupported() else { return }
        let message = [WatchCommand.key: command]
        if WCSession.default.isReachable {
            WCSession.default.sendMessage(message, replyHandler: nil, errorHandler: nil)
        } else {
            // Queued; the phone app gets it when it wakes.
            WCSession.default.transferUserInfo(message)
        }
        if bool(WatchWire.hapticOnAction, true) { WKInterfaceDevice.current().play(.click) }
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
