import Observation
import Shared
import SwiftUI

/*
 * P33.7: the Swift half of the bridge (Phase 33 plan §3.3). The shared models keep their state in Compose snapshot
 * state, which SwiftUI cannot watch; SwiftWatch (shared/src/iosMain/.../bridge/SwiftWatch.kt) can. A view model holds
 * one KotlinWatch per shared model: `read` reads the fields its view shows, and `tick` changes, on the main thread,
 * whenever any of them changes. A view that reads `tick` and then the model's fields is drawn again each time.
 *
 * Nothing secret passes through it: it only says that something changed (plan §3.4). Call close() when the view
 * model goes; until then the Kotlin side keeps watching.
 *
 * Build 17: reading `tick` in `body` is not enough for what is drawn in a closure SwiftUI keeps and runs itself
 * (`GeometryReader`, `ScrollViewReader`, `ForEach` over a fixed range or list, a view that stores its content closure).
 * SwiftUI compares what the closure holds, finds the same Kotlin objects, and keeps the old drawing. Put a `Watched`
 * inside such a closure.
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

/// Draws `content` again each time `watch` says Kotlin changed, wherever it stands: it reads `tick` in its own body, so it
/// does not wait for the view around it to look different (build 17: the camera's buttons, the recovery words' boxes).
struct Watched<Content: View>: View {
    private let watch: KotlinWatch
    private let also: KotlinWatch?
    private let content: () -> Content

    init(_ watch: KotlinWatch, also: KotlinWatch? = nil, @ViewBuilder content: @escaping () -> Content) {
        self.watch = watch
        self.also = also
        self.content = content
    }

    var body: some View {
        let _ = watch.tick
        let _ = also?.tick
        content()
    }
}
