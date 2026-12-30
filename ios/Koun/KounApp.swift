import BackgroundTasks
import KounCore
import SwiftUI

@main
struct KounApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(CaptureLibrary.shared)
                .environment(Recorder.shared)
                .environment(Uploader.shared)
                .environment(PlanStore.shared)
                .environment(AppRouter.shared)
        }
        .onChange(of: scenePhase) { _, phase in
            guard phase == .active else { return }
            Task {
                await Uploader.shared.sync(now: true)
                await CaptureLibrary.shared.refresh()
            }
        }
    }
}

final class AppDelegate: NSObject, UIApplicationDelegate {
    static let refreshTask = (Bundle.main.bundleIdentifier ?? "koun") + ".refresh"

    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        // Also runs when the system launches the app in the background (upload finished, watch file,
        // intent), so everything that must react to those starts here.
        WatchReceiver.shared.activate()
        Uploader.shared.start()
        BGTaskScheduler.shared.register(forTaskWithIdentifier: Self.refreshTask, using: .main) { task in
            MainActor.assumeIsolated { Self.handleRefresh(task) }
        }
        Self.scheduleRefresh()
        #if DEBUG
        Self.applyDebugArguments()
        #endif
        Task {
            await Recorder.shared.recoverInterrupted()
            await Uploader.shared.sync(now: false)
            CaptureLibrary.shared.store.purgeConfirmed()
            CaptureLibrary.shared.reloadLocal()
        }
        return true
    }

    func application(
        _ application: UIApplication,
        handleEventsForBackgroundURLSession identifier: String,
        completionHandler: @escaping () -> Void
    ) {
        Uploader.shared.backgroundEventsCompletion = completionHandler
    }

    #if DEBUG
    /// Development shortcuts, as launch arguments (simulator, UI-less testing):
    /// `-debug_server_url http://127.0.0.1:8090 -debug_api_key <key>` saves the server settings;
    /// `-debug_record <seconds>` records that long right after launch.
    private static func applyDebugArguments() {
        let defaults = UserDefaults.standard
        if let url = defaults.string(forKey: "debug_server_url").flatMap(ServerConfig.parseURL),
           let key = defaults.string(forKey: "debug_api_key") {
            try? ServerConfigStore().save(url: url, apiKey: key)
            CaptureLibrary.shared.reloadConfig()
        }
        let seconds = defaults.double(forKey: "debug_record")
        if seconds > 0 {
            Task {
                try? await Task.sleep(for: .seconds(1))
                do {
                    try await Recorder.shared.start(fromIntent: false)
                } catch {
                    log.error("Debug recording failed: \(error)")
                    return
                }
                try? await Task.sleep(for: .seconds(seconds))
                await Recorder.shared.stop()
            }
        }
    }
    #endif

    private static func scheduleRefresh() {
        let request = BGAppRefreshTaskRequest(identifier: refreshTask)
        request.earliestBeginDate = .now + 30 * 60
        do {
            try BGTaskScheduler.shared.submit(request)
        } catch {
            log.error("Scheduling the background refresh failed: \(error)")
        }
    }

    /// Periodic safety net: an upload task that went missing is recreated.
    private static func handleRefresh(_ task: BGTask) {
        scheduleRefresh()
        let work = Task {
            await Uploader.shared.sync(now: false)
            CaptureLibrary.shared.store.purgeConfirmed()
            task.setTaskCompleted(success: true)
        }
        task.expirationHandler = { work.cancel() }
    }
}
