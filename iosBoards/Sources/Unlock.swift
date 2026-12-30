import SwiftUI

struct UnlockView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.verticalSizeClass) private var height
    private let least = 6
    /// A short screen (iPhone SE) gets smaller keys and cat, so Face ID or Touch ID stays in view.
    @State private var short = false
    private var key: CGFloat { short ? 64 : 78 }

    var body: some View {
        GeometryReader { space in
            ScrollView {
                Group {
                    if height == .compact {
                        HStack(spacing: 48) { VStack(spacing: 16) { mark; others }; pad }
                    } else {
                        VStack(spacing: 0) {
                            Spacer(minLength: 12)
                            mark
                            Spacer(minLength: short ? 12 : 24)
                            pad
                            Spacer(minLength: short ? 10 : 20)
                            others
                        }
                    }
                }
                .padding(.vertical, short ? 4 : 12)
                .frame(maxWidth: .infinity, minHeight: space.size.height)
            }
            .scrollBounceBehavior(.basedOnSize)
        }
        .background(Palette.page)
        .onGeometryChange(for: Bool.self) { $0.size.height < 700 } action: { short = $0 }
    }

    private var mark: some View {
        VStack(spacing: short ? 5 : 10) {
            Cat(pose: .face(covering: model.digits > 0)).frame(width: short ? 68 : 104, height: short ? 68 : 104)
            Text("Cairn").font(.title.bold()).accessibilityAddTraits(.isHeader)
            Text(model.wrong ? "Wrong PIN. 4 more tries before a wait." : "Enter your PIN")
                .foregroundStyle(model.wrong ? Palette.rose : Palette.muted)
                .multilineTextAlignment(.center)
            HStack(spacing: 16) {
                ForEach(0..<max(least, model.digits), id: \.self) { i in
                    Circle().strokeBorder(.primary, lineWidth: 1.5)
                        .background(Circle().fill(i < model.digits ? AnyShapeStyle(.primary) : AnyShapeStyle(.clear)))
                        .frame(width: 13, height: 13)
                }
            }
            .padding(.top, 12)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("\(model.digits) digits entered")
        }
        .padding(.horizontal, 24)
    }

    private var pad: some View {
        Grid(horizontalSpacing: 24, verticalSpacing: short ? 9 : 14) {
            ForEach(0..<3, id: \.self) { row in
                GridRow { ForEach(1..<4, id: \.self) { digit("\(row * 3 + $0)") } }
            }
            GridRow {
                Button { model.digits = max(0, model.digits - 1) } label: { Image(systemName: "delete.left").font(.title2).frame(width: key, height: key).contentShape(.circle) }
                    .buttonStyle(StillButtonStyle()).accessibilityLabel("Delete").opacity(model.digits > 0 ? 1 : 0.3).disabled(model.digits == 0)
                digit("0")
                Button { model.unlocked = true; model.digits = 0 } label: {
                    Image(systemName: "checkmark").font(.title2.bold())
                        .foregroundStyle(ready ? AnyShapeStyle(Palette.onEmber) : AnyShapeStyle(.tertiary))
                        .frame(width: key, height: key)
                        .background(ready ? AnyShapeStyle(Palette.emberFill) : AnyShapeStyle(.clear), in: .circle)
                }
                .buttonStyle(StillButtonStyle()).accessibilityLabel("OK").disabled(!ready)
            }
        }
    }

    private var ready: Bool { model.digits >= least }

    private func digit(_ d: String) -> some View {
        Button { if model.digits < 12 { model.digits += 1; model.wrong = false } } label: {
            Text(d).font(.system(size: 34)).frame(width: key, height: key).background(Color(.secondarySystemFill), in: .circle)
        }
        .buttonStyle(StillButtonStyle())
    }

    private var pattern: some View { Button(label("Use Pattern", "Use pattern")) {}.frame(minHeight: 44) }
    private var forgot: some View { Button(label("Forgot PIN?", "Forgot PIN?")) {}.frame(minHeight: 44) }

    private var others: some View {
        VStack(spacing: 4) {
            Button { model.unlocked = true } label: { Label(label("Use Face ID", "Use Face ID"), systemImage: "faceid").padding(.horizontal, 8) }
                .buttonStyle(.bordered).controlSize(.large)
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 24) { pattern; forgot }
                VStack(spacing: 4) { pattern; forgot }
            }
            .font(.subheadline)
            .padding(.horizontal, 24)
        }
    }
}

