import SwiftUI
import UIKit

extension View {
    /// A sheet holding typed or picked input: swiping it down is held while `changed`, and the swipe
    /// (or 취소, by setting `asking`) asks once "변경 사항을 버릴까요?" before the input goes.
    func discardGuard(_ changed: Bool, asking: Binding<Bool>, discard: @escaping () -> Void) -> some View {
        interactiveDismissDisabled(changed)
            .background(DismissAttempt { if changed { asking.wrappedValue = true } })
            .confirmationDialog("변경 사항을 버릴까요?", isPresented: asking, titleVisibility: .visible) {
                Button("버리기", role: .destructive, action: discard)
                // Not `.cancel`: the dialog's popover would hide it, and both phones show it.
                Button("계속 쓰기") {}
            }
    }
}

/// Tells of a swipe down that a held sheet refused (`presentationControllerDidAttemptToDismiss`).
/// SwiftUI keeps its own delegate on the sheet; this one stands in front of it and passes the rest on.
private struct DismissAttempt: UIViewControllerRepresentable {
    let attempted: () -> Void

    func makeUIViewController(context: Context) -> Controller { Controller() }

    func updateUIViewController(_ controller: Controller, context: Context) {
        controller.relay.attempted = attempted
        controller.install()
    }

    final class Controller: UIViewController {
        let relay = Relay()

        override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            install()
        }

        func install() {
            guard let sheet = presentationController, sheet.delegate !== relay else { return }
            relay.original = sheet.delegate
            sheet.delegate = relay
        }
    }

    final class Relay: NSObject, UIAdaptivePresentationControllerDelegate {
        weak var original: UIAdaptivePresentationControllerDelegate?
        var attempted: (() -> Void)?

        func presentationControllerDidAttemptToDismiss(_ presentationController: UIPresentationController) {
            original?.presentationControllerDidAttemptToDismiss?(presentationController)
            attempted?()
        }

        func presentationControllerShouldDismiss(_ presentationController: UIPresentationController) -> Bool {
            original?.presentationControllerShouldDismiss?(presentationController) ?? true
        }

        func presentationControllerWillDismiss(_ presentationController: UIPresentationController) {
            original?.presentationControllerWillDismiss?(presentationController)
        }

        func presentationControllerDidDismiss(_ presentationController: UIPresentationController) {
            original?.presentationControllerDidDismiss?(presentationController)
        }

        // Everything else the sheet asks (detents, adaptive styles) goes to SwiftUI's delegate.
        override func responds(to selector: Selector!) -> Bool {
            super.responds(to: selector) || (original?.responds(to: selector) ?? false)
        }

        override func forwardingTarget(for selector: Selector!) -> Any? {
            original?.responds(to: selector) == true ? original : nil
        }
    }
}
