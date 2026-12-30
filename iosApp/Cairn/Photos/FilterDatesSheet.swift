import Shared
import SwiftUI

/*
 * Screen 13, "Dates…": a half sheet with From and To, the months that hold something here, and one button that says how
 * many would show, on `IosDateFilter` as Android's `ui/FilterSheet.kt`. Nothing changes until the button is pressed.
 */
struct FilterDatesSheet: View {
    let dates: any IosDateRange
    /// The caller's: what is read here from Kotlin is drawn again when it changes.
    var watch: KotlinWatch? = nil
    @Environment(\.dismiss) private var dismiss
    @State private var from: Int32 = -1
    @State private var to: Int32 = -1
    @State private var loaded = false

    func watching(_ watch: KotlinWatch) -> FilterDatesSheet {
        var copy = self
        copy.watch = watch
        return copy
    }

    var body: some View {
        let _ = watch?.tick
        let months: [IosMonthChoice] = dates.months
        NavigationStack {
            Form {
                Section {
                    picker(dates.fromTitle, $from, months)
                    picker(dates.toTitle, $to, months)
                }
                Section {
                    MainButton(title: dates.countLine(from: from, to: to)) {
                        dates.apply(from: from, to: to)
                        dismiss()
                    }
                    .disabled(!dates.canApply(from: from, to: to))
                    .listRowInsets(EdgeInsets())
                    .listRowBackground(Color.clear)
                }
            }
            .navigationTitle(dates.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(W.CANCEL) { dismiss() }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .onAppear {
            guard !loaded else { return }
            loaded = true
            from = dates.from_
            to = dates.to_
        }
    }

    private func picker(_ title: String, _ month: Binding<Int32>, _ months: [IosMonthChoice]) -> some View {
        Picker(title, selection: month) {
            Text(dates.anyTime).tag(Int32(-1))
            ForEach(months, id: \.ordinal) { choice in
                Text(choice.label).tag(choice.ordinal)
            }
        }
    }
}
