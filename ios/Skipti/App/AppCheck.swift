import DeviceCheck
import FirebaseAppCheck
import FirebaseCore
import Foundation

/// D-273 (decisions 270, 405; ADR-0044): Firebase App Check, in monitoring mode. A signed-in phone proves to SKIPTI's
/// cloud that it runs the genuine app on a genuine device: App Attest, or DeviceCheck where `DCAppAttestService` says
/// App Attest is unsupported (the choice D-273 recorded: DeviceCheck is weaker, but it is Apple's too and better than
/// no proof). The factory is installed by `FirebaseConfig.configure`, which only `FirebaseGate` calls, so a phone with
/// no account never contacts Apple's attestation service (GUARANTEES #5 and #6). Automatic refresh is off
/// (`FirebaseAppCheckTokenAutoRefreshEnabled` in Info.plist): a token is fetched only when the cloud is used.
/// Firestore sends the token itself; `CloudFunctions.call` adds it to every Function call. Nothing is refused for a
/// missing token until the founder turns enforcement on. Android's twin: AppCheck.kt.
enum AppCheckSetup {
    enum Kind: Equatable { case appAttest, deviceCheck, debug }

    /// The pure choice: the debug provider only when `debugAllowed` (a Debug build run against the local emulators),
    /// else App Attest where the device supports it, else DeviceCheck.
    static func kind(debugAllowed: Bool, appAttestSupported: Bool) -> Kind {
        if debugAllowed { return .debug }
        return appAttestSupported ? .appAttest : .deviceCheck
    }

    /// Debug builds against the emulators only (`--emulators`); a Release build has no debug provider at all.
    @MainActor static var debugAllowed: Bool {
        #if DEBUG
        return Cloud.emulator
        #else
        return false
        #endif
    }

    /// The factory `FirebaseConfig.configure` installs before Firebase itself is configured.
    @MainActor static func factory() -> AppCheckProviderFactory {
        Factory(kind: kind(debugAllowed: debugAllowed, appAttestSupported: DCAppAttestService.shared.isSupported))
    }

    final class Factory: NSObject, AppCheckProviderFactory {
        let kind: Kind
        init(kind: Kind) { self.kind = kind }

        func createProvider(with app: FirebaseApp) -> (any AppCheckProvider)? {
            switch kind {
            case .appAttest: return AppAttestProvider(app: app)
            case .deviceCheck: return DeviceCheckProvider(app: app)
            case .debug:
                #if DEBUG
                return AppCheckDebugProvider(app: app)
                #else
                return nil
                #endif
            }
        }
    }

    /// How long a Function call waits for a token before it goes without one (monitoring: the call is never held up
    /// for long; the first App Attest proof on a phone can take a few seconds).
    static let tokenWaitSeconds: TimeInterval = 3

    /// The token for a Function call's `X-Firebase-AppCheck` header, or nil (none in time, or attestation failed: a
    /// simulator, an unsupported device). Only after Firebase is configured.
    @MainActor static func token() async -> String? {
        guard FirebaseGate.isConfigured else { return nil }
        return await Bounded.value(seconds: tokenWaitSeconds, otherwise: nil) {
            try? await AppCheck.appCheck().token(forcingRefresh: false).token
        }
    }

    /// The header the callable protocol reads (firebase-functions' name).
    static let header = "X-Firebase-AppCheck"
}
