import Foundation
import AVFoundation
#if canImport(ActivityKit) && os(iOS) && !targetEnvironment(macCatalyst)
import ActivityKit
#endif

private let downloadsLiveStatusUpdatedNotification = Notification.Name("NuvioDownloadsLiveStatusUpdated")
private let downloadsLiveStatusPayloadKey = "nuvio.downloads.live_status.payload"

final class DownloadsLiveActivityManager {
    static let shared = DownloadsLiveActivityManager()

    private var observer: NSObjectProtocol?
    private var lastUpdate: Task<Void, Never>?

    private init() {}

    func start() {
        DownloadsKeepAlive.shared.start()
        guard observer == nil else { return }

        observer = NotificationCenter.default.addObserver(
            forName: downloadsLiveStatusUpdatedNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            self?.syncFromPayloadStore()
        }

        syncFromPayloadStore()
    }

    private func syncFromPayloadStore() {
#if canImport(ActivityKit) && os(iOS) && !targetEnvironment(macCatalyst)
        guard #available(iOS 16.1, *) else { return }

        // One at a time, each with what is saved by then: two at once could each start an activity,
        // and the older one could be shown last.
        let previous = lastUpdate
        lastUpdate = Task {
            await previous?.value
            await apply(loadPayload())
        }
#endif
    }

    private func loadPayload() -> DownloadsLiveStatusPayload? {
        guard let encoded = UserDefaults.standard.string(forKey: downloadsLiveStatusPayloadKey) else {
            return nil
        }
        let data = Data(encoded.utf8)
        return try? JSONDecoder().decode(DownloadsLiveStatusPayload.self, from: data)
    }

#if canImport(ActivityKit) && os(iOS) && !targetEnvironment(macCatalyst)
    @available(iOS 16.1, *)
    private func apply(_ payload: DownloadsLiveStatusPayload?) async {
        let activities = Activity<DownloadsLiveActivityAttributes>.activities
        let existing = payload == nil ? nil : activities.first
        for activity in activities where activity.id != existing?.id {
            await activity.end(dismissalPolicy: .immediate)
        }
        guard let payload else { return }

        let state = DownloadsLiveActivityAttributes.ContentState(
            status: payload.status,
            sizeText: sizeText(payload),
            title: payload.title,
            subtitle: payload.subtitle,
            moreCount: payload.moreCount ?? 0
        )

        // One activity for the whole queue: it is updated in place, which works with the app in the
        // background, while starting a new one does not.
        if let existing {
            await existing.update(using: state)
            return
        }

        let attributes = DownloadsLiveActivityAttributes(
            downloadId: payload.id,
            title: payload.title,
            subtitle: payload.subtitle
        )

        _ = try? Activity<DownloadsLiveActivityAttributes>.request(
            attributes: attributes,
            contentState: state,
            pushType: nil
        )
    }
#endif

    /// The file size, when it is known.
    private func sizeText(_ payload: DownloadsLiveStatusPayload) -> String {
        guard let total = payload.totalBytes, total > 0 else { return "" }
        return formatBytes(total)
    }

    private func formatBytes(_ bytes: Int64) -> String {
        let formatter = ByteCountFormatter()
        formatter.allowedUnits = [.useKB, .useMB, .useGB]
        formatter.countStyle = .file
        return formatter.string(fromByteCount: bytes)
    }
}

#if canImport(ActivityKit) && os(iOS) && !targetEnvironment(macCatalyst)
@available(iOS 16.1, *)
struct DownloadsLiveActivityAttributes: ActivityAttributes {
    public struct ContentState: Codable, Hashable {
        let status: String
        let sizeText: String
        let title: String
        let subtitle: String
        /// The other downloads waiting, shown as "2 more".
        let moreCount: Int

        init(status: String, sizeText: String, title: String, subtitle: String, moreCount: Int) {
            self.status = status
            self.sizeText = sizeText
            self.title = title
            self.subtitle = subtitle
            self.moreCount = moreCount
        }

        // An activity started by an earlier version has no count.
        init(from decoder: Decoder) throws {
            let values = try decoder.container(keyedBy: CodingKeys.self)
            status = try values.decode(String.self, forKey: .status)
            sizeText = try values.decode(String.self, forKey: .sizeText)
            title = try values.decode(String.self, forKey: .title)
            subtitle = try values.decode(String.self, forKey: .subtitle)
            moreCount = try values.decodeIfPresent(Int.self, forKey: .moreCount) ?? 0
        }
    }

    let downloadId: String
    let title: String
    let subtitle: String
}
#endif

private struct DownloadsLiveStatusPayload: Decodable {
    let id: String
    let title: String
    let subtitle: String
    let status: String
    let totalBytes: Int64?
    let moreCount: Int?
}

/// iOS 15 only. The system's background download service does not let the app read its finished files
/// there, so downloads run inside the app. A silent audio loop (the app already has the audio
/// background mode) stops iOS from suspending it while a download is running.
final class DownloadsKeepAlive {
    static let shared = DownloadsKeepAlive()

    private var started = false
    private var wanted = false
    private var player: AVAudioPlayer?

    private init() {}

    func start() {
        if #available(iOS 16.0, *) { return }
        guard !started else { return }
        started = true

        NotificationCenter.default.addObserver(
            forName: Notification.Name("NuvioDownloadsKeepAlive"),
            object: nil,
            queue: .main
        ) { [weak self] notification in
            self?.wanted = (notification.userInfo?["active"] as? Bool) ?? false
            self?.update()
        }
        NotificationCenter.default.addObserver(
            forName: AVAudioSession.interruptionNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            self?.update()
        }
    }

    /// Closing the player ends the audio session the silent loop plays in, so start it again.
    func playerDidEndAudioSession() {
        guard wanted else { return }
        player?.stop()
        player = nil
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .default, options: [.mixWithOthers])
        play()
    }

    private func update() {
        if wanted {
            play()
        } else {
            player?.stop()
            player = nil
        }
    }

    private func play() {
        if let player, player.isPlaying { return }
        let session = AVAudioSession.sharedInstance()
        // A video that is playing has the session set up already: leave it as it is.
        if session.category != .playback {
            try? session.setCategory(.playback, mode: .default, options: [.mixWithOthers])
        }
        try? session.setActive(true)

        guard let data = Self.silentWav,
              let created = try? AVAudioPlayer(data: data, fileTypeHint: AVFileType.wav.rawValue) else { return }
        created.numberOfLoops = -1
        created.volume = 0
        created.prepareToPlay()
        created.play()
        player = created
    }

    /// One second of silence, 8 kHz, 16-bit, mono.
    private static let silentWav: Data? = {
        let sampleRate: UInt32 = 8000
        let dataSize: UInt32 = sampleRate * 2
        var wav = Data()
        func append32(_ value: UInt32) { withUnsafeBytes(of: value.littleEndian) { wav.append(contentsOf: $0) } }
        func append16(_ value: UInt16) { withUnsafeBytes(of: value.littleEndian) { wav.append(contentsOf: $0) } }
        wav.append(contentsOf: Array("RIFF".utf8)); append32(36 + dataSize)
        wav.append(contentsOf: Array("WAVE".utf8))
        wav.append(contentsOf: Array("fmt ".utf8)); append32(16)
        append16(1); append16(1); append32(sampleRate); append32(sampleRate * 2); append16(2); append16(16)
        wav.append(contentsOf: Array("data".utf8)); append32(dataSize)
        wav.append(Data(count: Int(dataSize)))
        return wav
    }()
}
