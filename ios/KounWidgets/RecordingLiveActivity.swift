import ActivityKit
import AppIntents
import SwiftUI
import WidgetKit

struct RecordingLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: RecordingActivityAttributes.self) { context in
            LockScreenView(state: context.state)
                .padding()
                .activityBackgroundTint(.black.opacity(0.6))
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    StatusIcon(state: context.state).font(.title2)
                }
                DynamicIslandExpandedRegion(.center) {
                    StatusText(state: context.state).font(.title3.monospacedDigit())
                }
                DynamicIslandExpandedRegion(.trailing) {
                    if context.state.savedAt == nil {
                        StopButton()
                    }
                }
            } compactLeading: {
                StatusIcon(state: context.state)
            } compactTrailing: {
                StatusText(state: context.state)
                    .monospacedDigit()
                    .frame(maxWidth: 44)
            } minimal: {
                StatusIcon(state: context.state)
            }
        }
    }
}

private struct LockScreenView: View {
    let state: RecordingActivityAttributes.ContentState

    var body: some View {
        HStack(spacing: 14) {
            StatusIcon(state: state).font(.title)
            VStack(alignment: .leading) {
                Text(state.savedAt == nil ? "Koun écoute…" : "Enregistré")
                    .font(.headline)
                StatusText(state: state)
                    .font(.title2.monospacedDigit())
            }
            Spacer()
            if state.savedAt == nil {
                StopButton()
            }
        }
        .foregroundStyle(.white)
    }
}

private struct StatusIcon: View {
    let state: RecordingActivityAttributes.ContentState

    var body: some View {
        Image(systemName: state.savedAt == nil ? "mic.fill" : "checkmark.circle.fill")
            .foregroundStyle(state.savedAt == nil ? .red : .green)
    }
}

private struct StatusText: View {
    let state: RecordingActivityAttributes.ContentState

    var body: some View {
        if let savedAt = state.savedAt {
            Text(Duration.seconds(savedAt.timeIntervalSince(state.startedAt)).formatted(.time(pattern: .minuteSecond)))
        } else {
            Text(timerInterval: state.startedAt...Date.distantFuture, countsDown: false)
        }
    }
}

private struct StopButton: View {
    var body: some View {
        Button(intent: StopCaptureIntent()) {
            Image(systemName: "stop.fill")
                .font(.title2)
                .padding(10)
        }
        .tint(.red)
        .buttonBorderShape(.circle)
    }
}
