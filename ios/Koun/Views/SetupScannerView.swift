import KounCore
import SwiftUI
import VisionKit

/// Scans the dashboard's QR code (`/connect`) and hands over the server it describes.
struct SetupScannerView: View {
    let onConfig: (ServerConfig) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var hint = "Visez le code affiché par « Connecter l'iPhone » sur le tableau de bord."

    var body: some View {
        NavigationStack {
            Group {
                if DataScannerViewController.isSupported {
                    QRScanner(onPayload: read, onUnavailable: unavailable)
                        .ignoresSafeArea()
                } else {
                    ContentUnavailableView("Scanner indisponible", systemImage: "camera", description: Text("Cet appareil ne peut pas lire les QR codes."))
                }
            }
            .safeAreaInset(edge: .bottom) {
                Text(hint)
                    .multilineTextAlignment(.center)
                    .padding()
                    .frame(maxWidth: .infinity)
                    .background(.regularMaterial)
            }
            .navigationTitle("Connecter au serveur")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Annuler") { dismiss() }
                }
            }
        }
    }

    private func read(_ payload: String) {
        guard let link = URL(string: payload), let config = ServerConfig(setupLink: link) else {
            hint = "Ce n'est pas un code Koun. Visez celui de « Connecter l'iPhone »."
            return
        }
        dismiss()
        onConfig(config)
    }

    private func unavailable(_ error: DataScannerViewController.ScanningUnavailable) {
        hint = switch error {
        case .cameraRestricted: "Koun n'a pas accès à l'appareil photo. Autorisez-le dans Réglages > Koun."
        default: "Le scanner n'est pas disponible."
        }
    }
}

private struct QRScanner: UIViewControllerRepresentable {
    let onPayload: (String) -> Void
    let onUnavailable: (DataScannerViewController.ScanningUnavailable) -> Void

    func makeUIViewController(context: Context) -> DataScannerViewController {
        let scanner = DataScannerViewController(
            recognizedDataTypes: [.barcode(symbologies: [.qr])],
            isHighlightingEnabled: true
        )
        scanner.delegate = context.coordinator
        return scanner
    }

    func updateUIViewController(_ scanner: DataScannerViewController, context: Context) {
        context.coordinator.parent = self
        guard !scanner.isScanning else { return }
        do {
            // Asks for the camera permission the first time.
            try scanner.startScanning()
        } catch {
            // Not during the view update: the handler changes SwiftUI state.
            let reason = error as? DataScannerViewController.ScanningUnavailable ?? .unsupported
            Task { onUnavailable(reason) }
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator(parent: self) }

    @MainActor
    final class Coordinator: NSObject, DataScannerViewControllerDelegate {
        var parent: QRScanner

        init(parent: QRScanner) {
            self.parent = parent
        }

        func dataScanner(_ dataScanner: DataScannerViewController, didAdd addedItems: [RecognizedItem], allItems: [RecognizedItem]) {
            for case .barcode(let barcode) in addedItems {
                if let payload = barcode.payloadStringValue { parent.onPayload(payload) }
            }
        }

        func dataScanner(_ dataScanner: DataScannerViewController, becameUnavailableWithError error: DataScannerViewController.ScanningUnavailable) {
            parent.onUnavailable(error)
        }
    }
}
