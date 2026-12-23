import BackgroundTasks
import ComposeApp
import UIKit
import UserNotifications

/// Keeps a transfer between the device and a drive going while the app is out of sight.
///
/// iOS 26 has a task for work the person started, which runs on in the background and shows its
/// progress. Before that an app only gets a short while, after which the copy waits until the app is
/// opened again; a notification says so.
final class StorageMoveBackground {
    static let shared = StorageMoveBackground()

    private var moving = false
    private var fraction = 0.0
    private var detail = ""
    private var title = ""
    private var pausedText = ""
    private var stoppedText = ""

    /// The system's continued processing task, while it runs one for this transfer.
    private var continuedTask: AnyObject?
    private var registered = false
    private var submitted = false
    private var shortTask = UIBackgroundTaskIdentifier.invalid

    private var identifier: String { "\(Bundle.main.bundleIdentifier ?? "").storage-move" }

    func start() {
        observe("NuvioStorageMoveStarted") { [weak self] values in self?.moveStarted(values) }
        observe("NuvioStorageMoveProgress") { [weak self] values in self?.moveProgressed(values) }
        observe("NuvioStorageMoveEnded") { [weak self] _ in self?.moveEnded() }
        observe("NuvioStorageMoveFinished") { [weak self] values in
            // With the app in front, it has already said this itself.
            guard UIApplication.shared.applicationState != .active else { return }
            self?.notify(values["message"] as? String ?? "")
        }
        observe(UIApplication.didEnterBackgroundNotification.rawValue) { [weak self] _ in self?.enteredBackground() }
        observe(UIApplication.didBecomeActiveNotification.rawValue) { [weak self] _ in self?.endShortTask() }
    }

    private func observe(_ name: String, _ handler: @escaping ([AnyHashable: Any]) -> Void) {
        NotificationCenter.default.addObserver(forName: Notification.Name(name), object: nil, queue: .main) {
            handler($0.userInfo ?? [:])
        }
    }

    private func moveStarted(_ values: [AnyHashable: Any]) {
        moving = true
        fraction = 0
        detail = ""
        title = values["title"] as? String ?? ""
        pausedText = values["paused"] as? String ?? ""
        stoppedText = values["stopped"] as? String ?? ""
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { _, _ in }
        if #available(iOS 26.0, *) { submitContinuedTask() }
    }

    private func moveProgressed(_ values: [AnyHashable: Any]) {
        fraction = values["fraction"] as? Double ?? fraction
        detail = values["detail"] as? String ?? detail
        if #available(iOS 26.0, *), let task = continuedTask as? BGContinuedProcessingTask {
            report(to: task)
        }
    }

    private func moveEnded() {
        moving = false
        if #available(iOS 26.0, *) {
            if let task = continuedTask as? BGContinuedProcessingTask {
                task.setTaskCompleted(success: true)
            } else if submitted {
                BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: identifier)
            }
        }
        continuedTask = nil
        submitted = false
        endShortTask()
    }

    @available(iOS 26.0, *)
    private func submitContinuedTask() {
        if !registered {
            // False when the identifier is not one the app declares, as after some re-signing.
            registered = BGTaskScheduler.shared.register(forTaskWithIdentifier: identifier, using: .main) { [weak self] task in
                guard let self, let task = task as? BGContinuedProcessingTask, self.moving else {
                    task.setTaskCompleted(success: true)
                    return
                }
                self.run(task)
            }
        }
        guard registered else { return }
        let request = BGContinuedProcessingTaskRequest(identifier: identifier, title: title, subtitle: " ")
        request.strategy = .fail
        submitted = (try? BGTaskScheduler.shared.submit(request)) != nil
    }

    @available(iOS 26.0, *)
    private func run(_ task: BGContinuedProcessingTask) {
        continuedTask = task
        task.progress.totalUnitCount = 1000
        report(to: task)
        // The person stopped it from the progress display, or the system needs the room.
        task.expirationHandler = { [weak self] in
            DispatchQueue.main.async {
                guard let self, self.moving else { return }
                DownloadsPlatformDownloader_iosKt.cancelStorageMoveFromSystem()
                self.notify(self.stoppedText)
                self.continuedTask = nil
                self.submitted = false
                task.setTaskCompleted(success: false)
            }
        }
    }

    @available(iOS 26.0, *)
    private func report(to task: BGContinuedProcessingTask) {
        task.progress.completedUnitCount = Int64(fraction * 1000)
        task.updateTitle(title, subtitle: detail)
    }

    private func enteredBackground() {
        guard moving, continuedTask == nil, shortTask == .invalid else { return }
        shortTask = UIApplication.shared.beginBackgroundTask(withName: "nuvio-drive-move") { [weak self] in
            guard let self else { return }
            if self.moving { self.notify(self.pausedText) }
            self.endShortTask()
        }
    }

    private func endShortTask() {
        guard shortTask != .invalid else { return }
        UIApplication.shared.endBackgroundTask(shortTask)
        shortTask = .invalid
    }

    private func notify(_ message: String) {
        guard !message.isEmpty else { return }
        let content = UNMutableNotificationContent()
        content.title = message
        content.sound = .default
        UNUserNotificationCenter.current().add(
            UNNotificationRequest(identifier: "nuvio-storage-move", content: content, trigger: nil)
        )
    }
}
