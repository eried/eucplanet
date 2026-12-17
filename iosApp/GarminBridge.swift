import Foundation
import UIKit
import Shared
import ConnectIQ

// Garmin's ConnectIQ SDK behind the shared GarminSdk interface, as FlicBridge
// is for Flic. IosGarmin (shared) builds the frames, paces them and routes
// the watch's buttons; this only talks to Garmin Connect Mobile.
//
// Off until the rider picks a watch: the SDK is not started before, so a
// rider without a Garmin never sees Garmin Connect open. The picked watches
// are kept, and the link comes back with them on every start.
final class GarminBridge: NSObject, GarminSdk, IQUIOverrideDelegate, IQDeviceEventDelegate, IQAppMessageDelegate {

    /// Garmin Connect Mobile answers the device selection here (Info.plist CFBundleURLTypes).
    static let urlScheme = "eucplanet-ciq"
    private static let savedKey = "garmin.watches"
    /// The Connect IQ app in garmin-watch-app/manifest.xml, as Android's GARMIN_APP_UUID.
    private static let appId = UUID(uuidString: "67a42836-76c6-4415-a35c-f02edea339f1")!

    private var started = false
    private var apps: [String: IQApp] = [:]

    func start() {
        IosGarmin.shared.sdk = self
        let saved = Self.loadSaved()
        guard !saved.isEmpty else { return }
        startSdk()
        use(saved)
    }

    /// Garmin Connect's answer to the device selection; false for any other link.
    func handle(_ url: URL) -> Bool {
        guard url.scheme == Self.urlScheme else { return false }
        startSdk()
        let devices = (ConnectIQ.sharedInstance().parseDeviceSelectionResponse(from: url) ?? [])
            .compactMap { $0 as? IQDevice }
        Self.save(devices)
        use(devices)
        return true
    }

    private func startSdk() {
        guard !started else { return }
        started = true
        ConnectIQ.sharedInstance().initialize(withUrlScheme: Self.urlScheme, uiOverrideDelegate: self)
    }

    /// Garmin Connect's latest list replaces the earlier one, as its guide asks.
    private func use(_ devices: [IQDevice]) {
        let ciq = ConnectIQ.sharedInstance()!
        ciq.unregister(forAllDeviceEvents: self)
        ciq.unregister(forAllAppMessages: self)
        apps = [:]
        for device in devices {
            let id = device.uuid.uuidString
            let app = IQApp(uuid: Self.appId, store: Self.appId, device: device)!
            apps[id] = app
            ciq.register(forDeviceEvents: device, delegate: self)
            ciq.register(forAppMessages: app, delegate: self)
        }
        IosGarmin.shared.onWatches(list: devices.map {
            GarminWatch(id: $0.uuid.uuidString, name: $0.friendlyName ?? $0.modelName ?? "Garmin")
        })
        for device in devices {
            IosGarmin.shared.onWatchStatus(
                id: device.uuid.uuidString,
                isConnected: ciq.getDeviceStatus(device) == .connected)
        }
    }

    // MARK: GarminSdk

    func pickWatches() {
        startSdk()
        ConnectIQ.sharedInstance().showDeviceSelection()
    }

    func send(watchId: String, payload: [String: Any], done: @escaping (KotlinBoolean) -> Void) {
        guard let app = apps[watchId] else { done(KotlinBoolean(bool: false)); return }
        ConnectIQ.sharedInstance().sendMessage(payload, to: app, progress: nil) { result in
            DispatchQueue.main.async { done(KotlinBoolean(bool: result == .success)) }
        }
    }

    func openApp(watchId: String) {
        guard let app = apps[watchId] else { return }
        ConnectIQ.sharedInstance().openAppRequest(app) { _ in }
    }

    // MARK: ConnectIQ delegates

    func needsToInstallConnectMobile() {
        // Garmin Connect is what talks to the watch; without it there is nothing to pick.
        ConnectIQ.sharedInstance().showAppStoreForConnectMobile()
    }

    func deviceStatusChanged(_ device: IQDevice!, status: IQDeviceStatus) {
        guard let device = device else { return }
        let id = device.uuid.uuidString
        DispatchQueue.main.async {
            IosGarmin.shared.onWatchStatus(id: id, isConnected: status == .connected)
        }
    }

    func receivedMessage(_ message: Any!, from app: IQApp!) {
        guard let id = app?.device?.uuid.uuidString else { return }
        DispatchQueue.main.async {
            IosGarmin.shared.onMessage(id: id, message: message)
        }
    }

    // MARK: The picked watches, kept across starts

    private static func save(_ devices: [IQDevice]) {
        let data = try? NSKeyedArchiver.archivedData(withRootObject: devices, requiringSecureCoding: true)
        UserDefaults.standard.set(data, forKey: savedKey)
    }

    private static func loadSaved() -> [IQDevice] {
        guard let data = UserDefaults.standard.data(forKey: savedKey) else { return [] }
        let list = try? NSKeyedUnarchiver.unarchivedObject(ofClasses: [NSArray.self, IQDevice.self], from: data)
        return (list as? [IQDevice]) ?? []
    }
}
