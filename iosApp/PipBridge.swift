import AVKit
import CoreMedia
import Shared
import UIKit

// The iPhone's picture-in-picture (IosPip): Apple's video PiP over a sample
// buffer layer, fed frames of the shared PIP face that Kotlin draws. iOS
// floats only video, so the face arrives as frames; the layer sits under the
// app's own view, where PiP needs it to be, and floats when the rider leaves.
@available(iOS 15.0, *)
final class PipBridge: NSObject, IosPipBridge,
    AVPictureInPictureSampleBufferPlaybackDelegate, AVPictureInPictureControllerDelegate {

    private let holder = UIView()
    private let display = AVSampleBufferDisplayLayer()
    private var controller: AVPictureInPictureController?

    init(host: UIView) {
        super.init()
        holder.frame = CGRect(x: 0, y: 0, width: 32, height: 18)
        holder.isUserInteractionEnabled = false
        display.frame = holder.bounds
        display.videoGravity = .resizeAspect
        holder.layer.addSublayer(display)
        host.insertSubview(holder, at: 0)
        #if DEBUG
        // SIMCTL_CHILD_EUC_PIP_PREVIEW=1 shows the layer the window floats, over
        // the app: the simulator has no picture-in-picture, so this is how the
        // frames are seen there. Debug builds only.
        if ProcessInfo.processInfo.environment["EUC_PIP_PREVIEW"] == "1" {
            preview = true
            holder.frame = CGRect(x: 16, y: 120, width: 320, height: 180)
            display.frame = holder.bounds
            host.addSubview(holder)
        }
        #endif
        NSLog("EucPlanet PiP supported: \(AVPictureInPictureController.isPictureInPictureSupported())")
        guard AVPictureInPictureController.isPictureInPictureSupported() else { return }
        let source = AVPictureInPictureController.ContentSource(
            sampleBufferDisplayLayer: display, playbackDelegate: self)
        let pip = AVPictureInPictureController(contentSource: source)
        pip.delegate = self
        // Live readings: no seeking, no skip buttons.
        pip.requiresLinearPlayback = true
        controller = pip
        possibleWatch = pip.observe(\.isPictureInPicturePossible, options: [.initial, .new]) { c, _ in
            NSLog("EucPlanet PiP possible: \(c.isPictureInPicturePossible)")
        }
    }

    private var possibleWatch: NSKeyValueObservation?
    private var preview = false
    private var frames = 0

    // MARK: IosPipBridge

    func supported() -> Bool { controller != nil || preview }

    func setAutomatic(on: Bool) {
        NSLog("EucPlanet PiP automatic: \(on)")
        controller?.canStartPictureInPictureAutomaticallyFromInline = on
    }

    func show(bgra: Data, width: Int32, height: Int32, rowBytes: Int32) {
        let w = Int(width), h = Int(height), srcRow = Int(rowBytes)
        var made: CVPixelBuffer?
        let attrs = [kCVPixelBufferIOSurfacePropertiesKey: [:]] as CFDictionary
        guard CVPixelBufferCreate(nil, w, h, kCVPixelFormatType_32BGRA, attrs, &made) == kCVReturnSuccess,
              let buffer = made else { return }
        CVPixelBufferLockBaseAddress(buffer, [])
        if let dst = CVPixelBufferGetBaseAddress(buffer) {
            let dstRow = CVPixelBufferGetBytesPerRow(buffer)
            bgra.withUnsafeBytes { src in
                guard let base = src.baseAddress else { return }
                for y in 0..<h {
                    memcpy(dst + y * dstRow, base + y * srcRow, min(dstRow, srcRow))
                }
            }
        }
        CVPixelBufferUnlockBaseAddress(buffer, [])

        var format: CMVideoFormatDescription?
        CMVideoFormatDescriptionCreateForImageBuffer(
            allocator: nil, imageBuffer: buffer, formatDescriptionOut: &format)
        guard let fmt = format else { return }
        var timing = CMSampleTimingInfo(
            duration: .invalid,
            presentationTimeStamp: CMClockGetTime(CMClockGetHostTimeClock()),
            decodeTimeStamp: .invalid)
        var sample: CMSampleBuffer?
        CMSampleBufferCreateReadyWithImageBuffer(
            allocator: nil, imageBuffer: buffer, formatDescription: fmt,
            sampleTiming: &timing, sampleBufferOut: &sample)
        guard let s = sample else { return }
        if let attachments = CMSampleBufferGetSampleAttachmentsArray(s, createIfNecessary: true),
           CFArrayGetCount(attachments) > 0 {
            let dict = unsafeBitCast(CFArrayGetValueAtIndex(attachments, 0), to: CFMutableDictionary.self)
            CFDictionarySetValue(
                dict,
                Unmanaged.passUnretained(kCMSampleAttachmentKey_DisplayImmediately).toOpaque(),
                Unmanaged.passUnretained(kCFBooleanTrue).toOpaque())
        }
        if display.status == .failed { display.flush() }
        display.enqueue(s)
        frames += 1
        if frames == 1 || frames % 50 == 0 { NSLog("EucPlanet PiP frames: \(frames), layer status \(display.status.rawValue)") }
    }

    // MARK: AVPictureInPictureSampleBufferPlaybackDelegate (a live feed)

    func pictureInPictureController(_ c: AVPictureInPictureController, setPlaying playing: Bool) {}

    func pictureInPictureControllerTimeRangeForPlayback(_ c: AVPictureInPictureController) -> CMTimeRange {
        CMTimeRange(start: .negativeInfinity, duration: .positiveInfinity)
    }

    func pictureInPictureControllerIsPlaybackPaused(_ c: AVPictureInPictureController) -> Bool { false }

    func pictureInPictureController(
        _ c: AVPictureInPictureController, didTransitionToRenderSize newRenderSize: CMVideoDimensions) {}

    func pictureInPictureController(
        _ c: AVPictureInPictureController, skipByInterval skipInterval: CMTime,
        completion completionHandler: @escaping () -> Void) {
        completionHandler()
    }

    // MARK: AVPictureInPictureControllerDelegate

    func pictureInPictureControllerWillStartPictureInPicture(_ c: AVPictureInPictureController) {
        IosPip.shared.onFloating(active: true)
    }

    func pictureInPictureControllerDidStopPictureInPicture(_ c: AVPictureInPictureController) {
        IosPip.shared.onFloating(active: false)
    }

    func pictureInPictureController(
        _ c: AVPictureInPictureController, failedToStartPictureInPictureWithError error: Error) {
        NSLog("EucPlanet PiP failed to start: \(error.localizedDescription)")
        IosPip.shared.onFloating(active: false)
    }
}
