import Observation
import Shared

/*
 * P33.7: the Swift half of the bridge (Phase 33 plan §3.3). The shared models keep their state in Compose snapshot
 * state, which SwiftUI cannot watch; SwiftWatch (shared/src/iosMain/.../bridge/SwiftWatch.kt) can. A view model holds
 * one KotlinWatch per shared model: `read` reads the fields its view shows, and `tick` changes, on the main thread,
 * whenever any of them changes. A view that reads `tick` and then the model's fields is drawn again each time.
 *
 * Nothing secret passes through it: it only says that something changed (plan §3.4). Call close() when the view
 * model goes; until then the Kotlin side keeps watching.
 */
@MainActor
@Observable
final class KotlinWatch {
    /** Bumped once per change to what `read` reads. */
    private(set) var tick = 0
    @ObservationIgnored private var watch: SwiftWatch?

    init(_ read: @escaping () -> Any?) {
        watch = SwiftWatch(read: read, changed: { [weak self] in
            // Kotlin calls this on the main thread (SwiftWatch posts to the main queue).
            MainActor.assumeIsolated {
                guard let self else { return }
                self.tick += 1
            }
        })
    }

    func close() {
        watch?.close()
        watch = nil
    }
}
