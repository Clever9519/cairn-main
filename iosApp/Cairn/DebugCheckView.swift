#if DEBUG
import Foundation
import Observation
import Shared
import SwiftUI

/*
 * P33.0b: the debug check page, compiled only in Debug builds (plan §1.B and §1.C). It says whether the Keychain, the
 * Secure Enclave and Face ID work on this phone, through IosDebugCheck (shared/src/iosMain/.../IosDebugCheck.kt).
 * Names and numbers only: nothing secret reaches the page or the log (rule 2).
 *
 * Started with the argument -autoCheck (the Codemagic simulator run), it runs the key checks by itself, prints one line
 * per check and the Face ID line, then "AUTO DONE". It never asks for a face by itself.
 *
 * P33.7: the last line checks the Swift bridge: a KotlinWatch on a BridgeProbe, bumped once as the checks start, must
 * have seen exactly one change by the time the key checks answer (they run on the vault's worker, so much later).
 */

/** One line of the page. Plain Swift values, so it can cross to the main actor. */
struct CheckLine: Identifiable, Sendable {
    let id: Int
    let text: String
    let passed: Bool
}

@MainActor
@Observable
final class DebugCheckModel {
    var lines: [CheckLine] = []
    var running = false
    var biometry = ""
    var faceAnswer = ""
    private var started = false
    @ObservationIgnored private var bridgeProbe: BridgeProbe?
    @ObservationIgnored private var bridgeWatch: KotlinWatch?

    /** From the page's first appearance: the Face ID line, and the automatic run when asked for. */
    func start() {
        guard !started else { return }
        started = true
        biometry = IosDebugCheck.shared.biometry()
        if ProcessInfo.processInfo.arguments.contains("-autoCheck") {
            runChecks(printing: true)
        }
    }

    func runChecks(printing: Bool = false) {
        guard !running else { return }
        running = true
        startBridgeCheck()
        // Kotlin answers on the main thread (IosDebugCheck); the lines are copied into Swift values first.
        IosDebugCheck.shared.runKeyChecks { results in
            let lines = results.enumerated().map { index, result in
                CheckLine(id: index, text: result.line, passed: result.passed)
            }
            MainActor.assumeIsolated {
                self.show(lines + [self.finishBridgeCheck(id: lines.count)], printing: printing)
            }
        }
    }

    /** P33.7: a watch on a fresh probe, then one change to it. */
    private func startBridgeCheck() {
        bridgeWatch?.close()
        let probe = BridgeProbe()
        bridgeProbe = probe
        bridgeWatch = KotlinWatch { probe.count }
        probe.bump()
    }

    /** P33.7: the watch must have seen that one change, and no other. */
    private func finishBridgeCheck(id: Int) -> CheckLine {
        guard let probe = bridgeProbe, let watch = bridgeWatch else {
            return CheckLine(id: id, text: "Swift watch: failed (-1)", passed: false)
        }
        let result = probe.result(ticks: Int32(watch.tick))
        watch.close()
        bridgeWatch = nil
        bridgeProbe = nil
        return CheckLine(id: id, text: result.line, passed: result.passed)
    }

    func askForFace() {
        faceAnswer = "Asking…"
        IosDebugCheck.shared.askForFace { answer in
            MainActor.assumeIsolated {
                self.faceAnswer = answer
            }
        }
    }

    private func show(_ newLines: [CheckLine], printing: Bool) {
        lines = newLines
        running = false
        guard printing else { return }
        for line in newLines {
            DebugCheckModel.say("CHECK \(line.text)")
        }
        DebugCheckModel.say("FACEID \(biometry)")
        DebugCheckModel.say("AUTO DONE")
    }

    /** One line to standard output, unbuffered, for the simulator's console log. */
    private static func say(_ line: String) {
        try? FileHandle.standardOutput.write(contentsOf: Data((line + "\n").utf8))
    }
}

struct DebugCheckView: View {
    @State private var model = DebugCheckModel()

    var body: some View {
        NavigationStack {
            List {
                Section("Keychain and Secure Enclave") {
                    Button(model.running ? "Running…" : "Run checks") {
                        model.runChecks()
                    }
                    .disabled(model.running)
                    ForEach(model.lines) { line in
                        Text(line.text)
                            .font(.body.monospaced())
                            .foregroundStyle(line.passed ? Color.primary : Color.red)
                    }
                }
                Section("Face ID") {
                    Text(model.biometry)
                    Button("Ask for a face") {
                        model.askForFace()
                    }
                    if !model.faceAnswer.isEmpty {
                        Text(model.faceAnswer)
                    }
                }
            }
            .navigationTitle("Cairn Dev checks")
        }
        .onAppear {
            model.start()
        }
    }
}
#endif
