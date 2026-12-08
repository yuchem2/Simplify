#if DEBUG && targetEnvironment(simulator)
import SwiftUI
import WidgetKit
import SimplifyKit

/// The widgets' views at iPhone sizes, read from the shared stores the way the widget extension
/// reads them (`WidgetStore.load`), for screenshot runs (`SIMPLIFY_SHOT=widgets|widgets2`). The
/// simulator cannot place widgets on its home screen from the command line, so this stands in.
struct WidgetBoard: View {
    let page: Int

    var body: some View {
        let moment = WidgetMoment(data: WidgetStore.load(), date: .now)
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                if page == 1 {
                    HStack(spacing: 14) {
                        frame(170, 170) { PhoneNextView(moment) }
                        frame(170, 170) { PhoneTodoView(moment) }
                    }
                    frame(354, 170) { PhoneTodayView(moment) }
                    frame(354, 170) { PhoneMemoView(moment) }
                    HStack(spacing: 14) {
                        frame(170, 170, tinted: true) { PhoneTodoView(moment, renderingMode: .accented) }
                        VStack(alignment: .leading, spacing: 10) {
                            lock(76, 76, round: true) { PhoneLockDateView(moment) }
                            Text("한 색 모드 · 잠금 화면").font(.system(size: 11)).foregroundStyle(.inkSoft)
                        }
                    }
                    lock(170, 72) { PhoneLockEventView(moment) }
                    lock(170, 72) { PhoneLockTodoView(moment) }
                } else {
                    frame(354, 376) { PhoneMonthView(moment, look: .withEvents, linksDays: false) }
                    frame(354, 376) { PhoneMonthView(moment, look: .calendarOnly, linksDays: false) }
                }
            }
            .padding(20)
        }
        .background(Color.wall)
    }

    private func frame<V: View>(_ width: CGFloat, _ height: CGFloat, tinted: Bool = false, @ViewBuilder _ content: () -> V) -> some View {
        content()
            .frame(width: width, height: height)
            .background(tinted ? Tokens.blueInk.mix(with: .widgetSurface, by: 0.84) : Color.widgetSurface)
            .clipShape(RoundedRectangle(cornerRadius: 22, style: .continuous))
    }

    private func lock<V: View>(_ width: CGFloat, _ height: CGFloat, round: Bool = false, @ViewBuilder _ content: () -> V) -> some View {
        content()
            .padding(.horizontal, round ? 0 : 10).padding(.vertical, round ? 0 : 8)
            .frame(width: width, height: height)
            .foregroundStyle(Color.ink)
            .background(Color.ink.opacity(0.1), in: round ? AnyShape(Circle()) : AnyShape(RoundedRectangle(cornerRadius: 14)))
    }
}
#endif
