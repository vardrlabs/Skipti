import LocalAuthentication
import SwiftUI

/// D-163 (SPEC §2.3 A6, §3.7): the app lock. SKIPTI locks when it starts and
/// when it has been in the background longer than the chosen time (two
/// minutes unless changed), and opens with Face ID, Touch ID or the phone's
/// passcode. The passcode is allowed on purpose: SPEC's A6 says "biometric
/// or device credential", and a face that stops matching must not lock
/// someone out of their own ledger. While SKIPTI is not in front, a plain
/// cover hides the ledger from the app switcher's snapshot. Android's twin
/// is AppLock.kt: same rules, same copy where the platforms allow.
///
/// No passcode on the phone means no lock is possible; Settings says so,
/// and nothing pretends otherwise.
///
/// D-269 Task 3 (decisions 384 to 386, 394, 395): the lock is KEY-BOUND: the one authentication releases the vault key
/// itself from the Keychain (KeyLock.swift), and closing the lock zeroes it. Android's twin is AppLock.kt.

/// How long SKIPTI may sit in the background before it locks.
enum LockTimeout: String, CaseIterable, Identifiable {
    case immediately = "0"
    case oneMinute = "60"
    case twoMinutes = "120"
    case fiveMinutes = "300"
    case fifteenMinutes = "900"
    case off

    static let storageKey = "applock.timeout"
    static let standard = LockTimeout.twoMinutes

    var id: String { rawValue }

    /// Unknown or missing reads as the default: a setting this build does
    /// not know never turns the lock off.
    static func parse(_ stored: String?) -> LockTimeout {
        stored.flatMap(LockTimeout.init(rawValue:)) ?? standard
    }

    var seconds: TimeInterval? { self == .off ? nil : TimeInterval(rawValue) }

    var label: String {
        switch self {
        case .immediately: return "Immediately"
        case .oneMinute: return "After 1 minute"
        case .twoMinutes: return "After 2 minutes"
        case .fiveMinutes: return "After 5 minutes"
        case .fifteenMinutes: return "After 15 minutes"
        case .off: return "Off"
        }
    }
}

/// The pure rules, tested without a device.
enum AppLockRules {
    /// Locked at start whenever a lock is possible and on.
    static func lockedAtLaunch(timeout: LockTimeout, available: Bool) -> Bool {
        available && timeout != .off
    }

    /// Coming back to the front: locks once the time in the background
    /// reached the timeout. A clock that went backwards locks too, so
    /// changing the phone's time cannot skip the lock.
    static func locksOnReturn(timeout: LockTimeout, available: Bool, backgroundedAt: Date?, now: Date) -> Bool {
        guard available, let limit = timeout.seconds, let since = backgroundedAt else { return false }
        let away = now.timeIntervalSince(since)
        return away < 0 || away >= limit
    }

    /// D-269 (decisions 384, 385, 394): whether a launch locks, decided BEFORE the vault opens (it may need the key). A
    /// key stored bound needs the person whatever the setting or the phone says (fail closed: without them the vault
    /// cannot open). Otherwise the lock must be on and possible, and the ledger launched before (`launchedBefore`).
    static func lockedAtLaunch(timeout: LockTimeout, available: Bool, keyBound: Bool, vaultExists: Bool) -> Bool {
        keyBound || (lockedAtLaunch(timeout: timeout, available: available) && launchedBefore(vaultExists: vaultExists))
    }

    /// Decision 394: the launched-before mirror counts only when its vault file exists (iOS backs up UserDefaults but
    /// not the vault, so a restore can bring the mirror back alone), and with the vault there a missing or stale mirror
    /// (an install from before the mirrors, a crash between the vault write and the mirror write) reads as launched
    /// before, never as a first launch with no lock. So the mirror can only confirm what the vault file already says,
    /// and the decision is the vault file's presence, read before anything creates the file. Android's twin is the same.
    static func launchedBefore(vaultExists: Bool) -> Bool { vaultExists }

    /// D-269 (decision 384): after SKIPTI left the front, how long until the lock closes in the background and the held
    /// key is zeroed (the return then finds it locked), or nil when this lock never closes. Immediately is now.
    static func closesAfter(timeout: LockTimeout, canLock: Bool) -> TimeInterval? {
        guard canLock, let seconds = timeout.seconds else { return nil }
        return seconds
    }

    /// D-269 fix wave (decisions 397, 398, 394's rule): "the notice was answered" counts only with its vault file.
    static func answered(flag: Bool, vaultExists: Bool) -> Bool { flag && vaultExists }

    /// Decision 398: the lock screen shows the notice, and its Unlock binds, while the next unlock would bind the key (the
    /// lock on, the key not bound) and the notice is not answered. A key already bound shows the ordinary lock.
    static func noticeShows(answered: Bool, keyBound: Bool, lockOn: Bool) -> Bool { lockOn && !keyBound && !answered }
}

enum AppLockCopy {
    static let section = "App lock"
    static let pickerLabel = "Lock SKIPTI"
    static let title = "SKIPTI is locked"
    static let detail = "Unlock with Face ID, Touch ID or your passcode."
    static let unlock = "Unlock"
    static let reason = "Unlock SKIPTI"
    static let failed = "Not unlocked. Try again."
    static let on = "SKIPTI locks when it starts, and when it has been in the background this long."
    static let offDetail = "App lock is off. Anyone with your unlocked phone can open SKIPTI."
    static let unavailable = "App lock needs a passcode on this phone. Set one in the phone's Settings."
    static let confirmTitle = "Turn off app lock?"
    static let confirmBody = "Anyone who picks up your unlocked phone could open SKIPTI and see your ledger."
    static let confirmOff = "Turn off"
    static let keepOn = "Keep it on"

    // D-269 Task 3 (decisions 384 to 386): the system prompt's reasons, and what a key step that did not finish says,
    // the twins of Android's AppLockCopy (platform words where the phones differ: passcode here, screen lock there).
    // Task 4 reviews the lock's words on both phones.
    static let promptOn = "Turn on app lock"
    static let promptOff = "Turn off app lock"
    static let keyInvalidated = "This phone's passcode was removed, so it can no longer release SKIPTI's key."
    static let keyUnreadable = "SKIPTI could not read its key on this phone. Try again."
    static let notProtected = "SKIPTI could not protect its key on this phone. Nothing was changed."
    static let notTurnedOn = "App lock was not turned on."
    static let notTurnedOff = "App lock was not turned off."

    // Decision 395: turning the lock on says what it can cost, in one plain sentence, and names the ways to keep a copy;
    // the recovery screen (D-127) names the cause when the key went with the passcode.
    static let confirmOnTitle = "Turn on app lock?"
    static let confirmOnBody =
        "If this phone's passcode is ever removed, SKIPTI's ledger can no longer be opened on this phone, so keep a copy with an export or with sync."
    static let confirmOn = "Turn on"
    static let keepOff = "Keep it off"
    static let keyGone =
        "This phone's passcode was removed while SKIPTI was locked or closed, so the key that opens this ledger is gone. An export or a synced copy still has it."

    // D-269 fix wave (decisions 397, 398): until the notice is answered, the lock screen says what unlocking does before
    // the one authentication that opens AND binds. The twins of Android's (screen lock there). Task 4 owns the words.
    static let noticeLead = "Unlocking links SKIPTI's key to this phone's passcode."
    static let notice = noticeLead + " " + confirmOnBody
    static let unlockBind = "Unlock and link to passcode"

    static func promptReason(_ purpose: LockPurpose) -> String {
        switch purpose {
        case .unlock: return reason
        case .turnOn: return promptOn
        case .turnOff: return promptOff
        }
    }

    /// What the lock screen says when the unlock did not open it (keyInvalidated goes to the recovery screen instead,
    /// with `keyGone`; its line stays for the App lock page).
    static func failed(_ why: LockOutcome.Why) -> String {
        switch why {
        case .keyInvalidated: return keyInvalidated
        case .keyUnreadable: return keyUnreadable
        case .notProtected, .noKey: return notProtected
        }
    }

    /// What the App lock page says when turning the lock on or off did not finish (a cancel says nothing).
    static func pageFailed(_ outcome: LockOutcome, turningOn: Bool) -> String? {
        guard case .failed(let why) = outcome else { return nil }
        if why == .keyInvalidated { return keyInvalidated }
        return turningOn ? notTurnedOn : notTurnedOff
    }
}

/// D-225 (L67 to L70): the Security page's rows. The safe card holds App lock, the screen-privacy switch and Your
/// phones; the careful card ("Careful") holds Erase and Delete account, each drawn in the danger tone. `SettingsMap`
/// keeps the order; the page partitions it by `careful`. Android's twin is `SecurityRows` in AppLock.kt.
enum SecurityRows {
    static let careful: Set<SettingItem> = [.erase, .deleteAccount]
    /// App lock's summary when this phone has no lock to use.
    static let noPhoneLock = "Needs a phone lock"
    /// The Erase row's summary (the page it opens asks before anything goes).
    static let eraseSummary = "Asks first. Cannot be undone."
    /// The Delete account row's summary (deletion waits 7 days, `PhonesCopy.deleteGrace`).
    static let deleteAccountSummary = "A week to change your mind"

    /// App lock's summary: the chosen timeout's label, or `noPhoneLock` whatever the timeout when the phone cannot lock.
    static func appLockLine(timeout: LockTimeout, available: Bool) -> String {
        available ? timeout.label : noPhoneLock
    }

    /// The section's items split into the two cards, each in `SettingsMap`'s order.
    static func partition(_ items: [SettingItem]) -> (safe: [SettingItem], careful: [SettingItem]) {
        (items.filter { !careful.contains($0) }, items.filter { careful.contains($0) })
    }
}

/// The lock's state for the whole app.
@MainActor
final class AppLock: ObservableObject {
    static let shared = AppLock()

    @Published private(set) var locked = false {
        didSet { if !locked { openWaiters.forEach { $0.resume() }; openWaiters = [] } }
    }
    @Published private(set) var failure: String?
    private var openWaiters: [CheckedContinuation<Void, Never>] = []
    /// D-269 (decision 395): the bound key is gone for good (the passcode was removed while SKIPTI did not hold it).
    /// The app shows the recovery screen (D-127) with the cause instead of a lock that can never open.
    @Published private(set) var keyLost = false
    /// D-269 (Android's 8b0f6f8e fix): how many times SKIPTI came to the front from the background (and its first
    /// activation). The lock screen asks on each, and only while active: a lock the timer closed in the background draws
    /// its screen there, and a prompt asked from the background ends at once as "Not unlocked".
    @Published private(set) var fronts = 0
    /// Decision 398: the lock screen shows the notice and its Unlock binds (`AppLockRules.noticeShows`).
    @Published private(set) var noticeShows = false
    /// D-269 fix wave (M5): SKIPTI went to the background while the unlock prompt was up (the person left; iOS's own
    /// prompt never backgrounds the app). The return counts as a front, so the lock screen asks again.
    private var leftDuringPrompt = false
    /// The scene is active (the prompt asks only then).
    private(set) var active = false
    private var everActive = false
    private var backgroundedAt: Date?
    private var prompting = false
    /// This process has made its launch decision (no listener ran before it).
    private(set) var launchDecided = false
    private var cancelClose: (() -> Void)?

    // D-269 Task 3: what closing and opening the lock reach. The tests swap them; the app never does.
    var holder: KeyHolder = .shared
    var listenersDown: () -> Void = { if LaunchWork.startsCloud() { CloudSync.shared.appIsActive(false) } }
    var listenersUp: () -> Void = { if LaunchWork.startsCloud() { CloudSync.shared.appIsActive(true) } }
    var canLockNow: () -> Bool = { AppLock.available }
    var schedule: (TimeInterval, @escaping @MainActor () -> Void) -> (() -> Void) = { seconds, run in
        let item = DispatchWorkItem { MainActor.assumeIsolated { run() } }
        DispatchQueue.main.asyncAfter(deadline: .now() + seconds, execute: item)
        return { item.cancel() }
    }
    var keys: () -> LockKeys = { KeychainLockKeys.app() }
    var defaults: UserDefaults = .standard
    /// D-269 (decision 385): at the unlock, the FCM token that waited is written.
    var flushToken: () -> Void = {
        // M7: the token is cleared only when Push took it (a cold launch's unlock runs before Push starts).
        if LaunchWork.startsCloud() { PendingToken.flush(PendingToken.Defaults()) { Push.shared.tokenArrived($0) } }
    }
    /// Decisions 397, 398: what the lock screen decides the notice from, outside the vault.
    var keyBoundNow: () -> Bool = { VaultKeys.bound(AppearanceDefault.defaultVaultPath()) }
    var vaultExistsNow: () -> Bool = { FileManager.default.fileExists(atPath: AppearanceDefault.defaultVaultPath()) }

    /// D-269 fix wave (decisions 397, 398): "the notice was answered", written only after a bound key read back.
    nonisolated static let noticeKey = "applock.bind-notice"

    var timeout: LockTimeout {
        LockTimeout.parse(defaults.string(forKey: LockTimeout.storageKey))
    }

    /// Whether this phone can lock SKIPTI at all: it needs a passcode.
    nonisolated static var available: Bool {
        LAContext().canEvaluatePolicy(.deviceOwnerAuthentication, error: nil)
    }

    /// D-269 (decision 394): the launch decides from the bound key and the vault file, BEFORE the vault opens.
    /// D-269 fix wave (M10): the listeners are brought down by a later launch's close too; only this process's FIRST
    /// decision skips them (no listener ran before it).
    func launch(keyBound: Bool, vaultExists: Bool, available: Bool = AppLock.available) {
        keyLost = false
        // Decision 398 with 394's rule: a notice answered for a ledger that is gone does not carry to the next one.
        if !vaultExists { defaults.removeObject(forKey: Self.noticeKey) }
        let next = AppLockRules.lockedAtLaunch(timeout: timeout, available: available, keyBound: keyBound,
                                               vaultExists: vaultExists)
        if next { close() } else { locked = false }
        launchDecided = true
        refreshNotice(keyBound: keyBound, vaultExists: vaultExists)
    }

    /// Decision 398: whether the lock screen shows the notice now.
    private func refreshNotice(keyBound: Bool? = nil, vaultExists: Bool? = nil) {
        let exists = vaultExists ?? vaultExistsNow()
        noticeShows = AppLockRules.noticeShows(
            answered: AppLockRules.answered(flag: defaults.bool(forKey: Self.noticeKey), vaultExists: exists),
            keyBound: keyBound ?? keyBoundNow(), lockOn: timeout != .off)
    }

    private func markAnswered() { defaults.set(true, forKey: Self.noticeKey) }

    /// D-269: returns once the lock is open (at once when it is). The launch's vault open waits here.
    func whenOpen() async {
        guard locked else { return }
        await withCheckedContinuation { openWaiters.append($0) }
    }

    /// The scene became active or stopped being active (inactive or background).
    func setActive(_ isActive: Bool) {
        active = isActive
    }

    /// D-269: SKIPTI went to the background: the close is scheduled at the timeout (Immediately closes now). A move to
    /// the background while the UNLOCK prompt is up is part of unlocking, never time away: SKIPTI is locked already.
    func wentToBackground(_ now: Date = Date()) {
        if prompting && locked {
            leftDuringPrompt = true
            return
        }
        backgroundedAt = now
        scheduleClose()
    }

    private func scheduleClose() {
        cancelClose?()
        cancelClose = nil
        guard let seconds = AppLockRules.closesAfter(timeout: timeout, canLock: canLockNow()) else { return }
        if seconds <= 0 {
            closeIfAway()
            return
        }
        cancelClose = schedule(seconds) { [weak self] in
            self?.cancelClose = nil
            self?.closeIfAway()
        }
    }

    /// The timer fired: a passcode removed meanwhile keeps the held key first (iOS has already deleted the bound item),
    /// then the lock closes if SKIPTI is still away and can lock.
    private func closeIfAway() {
        keepIfScreenLockGone(available: canLockNow())
        guard backgroundedAt != nil, !locked, canLockNow() else { return }
        close()
    }

    func cameToFront(_ now: Date = Date(), available: Bool = AppLock.available) {
        cancelClose?()
        cancelClose = nil
        let returning = backgroundedAt != nil || !everActive || (leftDuringPrompt && !prompting)
        if !prompting { leftDuringPrompt = false }
        everActive = true
        if AppLockRules.locksOnReturn(timeout: timeout, available: available, backgroundedAt: backgroundedAt, now: now),
           !locked {
            close()
        }
        backgroundedAt = nil
        if returning { fronts += 1 }
    }

    /// D-269 (decisions 344, 384): the lock closed. The held key is zeroed, then the cloud listeners come down (they read
    /// the vault); the unlock brings them back from the saved cursors. Before this process's launch decision no listener
    /// ran, so only the key is zeroed.
    private func close() {
        locked = true
        holder.zero()
        if launchDecided { listenersDown() }
        refreshNotice()
    }

    /// D-269 (decision 395, the implementer's rescue): SKIPTI came back, or its timer fired, on a phone whose passcode is
    /// gone while the key is still held (iOS deleted the bound item with the passcode): the held key is stored as
    /// before, so the ledger is not lost with it. The lock cannot be used without a passcode anyway.
    func keepIfScreenLockGone(available: Bool = AppLock.available) {
        guard !available, holder.isHeld else { return }
        _ = KeyLock(keys: keys(), holder: holder).keepWithoutScreenLock()
    }

    /// A timeout chosen while the lock is already on (no key step: the key stays bound). Turning it on or off goes
    /// through `turnOn` / `turnOff`.
    func set(_ timeout: LockTimeout) {
        defaults.set(timeout.rawValue, forKey: LockTimeout.storageKey)
    }

    /// One system prompt, new every time: it releases the vault key (KeyLock). Never an erase: a cancel or a failure
    /// leaves SKIPTI locked and says so.
    func unlock() async {
        guard locked, !prompting else { return }
        prompting = true
        defer { prompting = false }
        let lock = KeyLock(keys: keys(), holder: holder) { [weak self] in self?.markAnswered() }
        switch await lock.unlock(lockOn: timeout != .off, vaultExists: vaultExistsNow()) {
        case .opened:
            locked = false
            failure = nil
            noticeShows = false
            // D-269 (decision 344): the listeners come back and read on from the saved cursors.
            if active { listenersUp() }
            flushToken()
        case .refused:
            // Cancelled or failed: stay locked, say so plainly.
            failure = AppLockCopy.failed
        case .failed(let why):
            // Decision 395: the key is gone for good; the recovery screen says why (never an erase by itself), not a line
            // under an Unlock that can never work.
            if why == .keyInvalidated {
                keyLost = true
                failure = nil
            } else {
                failure = AppLockCopy.failed(why)
            }
        }
    }

    /// D-269 (decision 386): the App lock page chose `choice` while the lock was off (after its confirmation): the key is
    /// bound after one authentication, and only then is the setting stored.
    func turnOn(_ choice: LockTimeout) async -> LockOutcome {
        guard !prompting, choice != .off else { return .refused }
        prompting = true
        defer { prompting = false }
        let lock = KeyLock(keys: keys(), holder: holder) { [weak self] in self?.markAnswered() }
        let outcome = await lock.turnOn { [weak self] in self?.set(choice) }
        // The lock closed while the prompt was up: the key just held goes too.
        if locked { holder.zero() }
        return outcome
    }

    /// D-269 (decision 386): the App lock page's confirmed Off: one authentication releases the key, it is stored as
    /// before, and only then is the setting stored and the bound item deleted.
    func turnOff() async -> LockOutcome {
        guard !prompting else { return .refused }
        prompting = true
        defer { prompting = false }
        let outcome = await KeyLock(keys: keys(), holder: holder).turnOff { set(.off) }
        // The person just authenticated and the lock is off now: a close during the prompt does not stand.
        if outcome == .opened, locked { locked = false }
        return outcome
    }

    #if DEBUG
    /// The tests' fresh start.
    func resetForTest() {
        cancelClose?()
        cancelClose = nil
        locked = false
        failure = nil
        keyLost = false
        active = false
        everActive = false
        backgroundedAt = nil
        prompting = false
        launchDecided = false
        leftDuringPrompt = false
        noticeShows = false
    }
    #endif
}

/// Over everything while locked.
struct AppLockScreen: View {
    @ObservedObject var lock: AppLock

    var body: some View {
        VStack(spacing: 16) {
            Spacer()
            // D-225 (Design 13; art.py 44): Lucide's lock at `lockGlyph` in textDim above the title at the lock title's
            // size, on the art ground (Android draws the same).
            LucideIcon(glyph: .lock, size: ThemeArt.m("lockGlyph"))
                .foregroundStyle(Tokens.textDim)
                .accessibilityHidden(true)
            Text(verbatim: AppLockCopy.title)
                .font(TypeRole.display(TypeScale.lockTitle))
                .foregroundStyle(Tokens.text)
            // Decision 398: until the notice is answered, what unlocking does (the key linked to the passcode, what a
            // removed passcode costs, export and sync named) stands in for the detail, and the button says it binds.
            Text(verbatim: lock.noticeShows ? AppLockCopy.notice : AppLockCopy.detail)
                .font(TypeRole.body())
                .foregroundStyle(Tokens.textDim)
                .multilineTextAlignment(.center)
            if let failure = lock.failure {
                Text(verbatim: failure).font(TypeRole.body(14)).foregroundStyle(Tokens.owed)
            }
            Spacer()
            Button { Task { await lock.unlock() } } label: {
                Text(verbatim: lock.noticeShows ? AppLockCopy.unlockBind : AppLockCopy.unlock)
            }
                .buttonStyle(PrimaryButtonStyle())
        }
        .padding(24)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .auroraBackground()
        // D-269 (Android's look fix): asked on each front while active, never from the background (where the timer can
        // close the lock). Decision 398: never by itself while the notice shows: the person reads it and taps the binding
        // Unlock (Face ID would otherwise bind the key before a word was read).
        .task(id: lock.fronts) { if lock.active, !lock.noticeShows { await lock.unlock() } }
    }
}

/// What the app switcher sees while SKIPTI is not in front: no ledger.
struct PrivacyCover: View {
    var body: some View {
        Text(verbatim: "SKIPTI")
            .font(TypeRole.display(28))
            .foregroundStyle(Tokens.textDim)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(Tokens.bg)
            .accessibilityHidden(true)
    }
}

/// D-225 fix wave (review M6): what a pick on the App lock page does. A timeout is written at once; Off from a
/// timeout asks first; Off while already Off asks nothing and returns (it used to raise the question again).
/// D-269 Task 3 (decision 395): a timeout chosen while the lock is off asks first too (`askOn`: what turning it on
/// can cost), then binds the key with one authentication.
enum AppLockPick: Equatable {
    case write, ask, askOn, close

    static func of(_ choice: LockTimeout, chosen: LockTimeout) -> AppLockPick {
        guard choice == .off else { return chosen == .off ? .askOn : .write }
        return chosen == .off ? .close : .ask
    }
}

/// D-225 (Design 4): Security → App lock, a choice page of the six timeouts (the stored one checked) with the on or off
/// caption under the card. Every choice but Off writes at once and returns; Off stays on the page and asks first (D-224's
/// warning as the question opens), writing only from "Turn off", then returns. A phone that cannot lock shows only the
/// unavailable caption. Android's twin is `AppLockPage` in AppLock.kt.
struct AppLockPage: View {
    @AppStorage(LockTimeout.storageKey) private var stored = LockTimeout.standard.rawValue
    @State private var confirmingOff = false
    /// D-269 Task 3 (decision 395): the timeout waiting on the turn-on question.
    @State private var askingOn: LockTimeout?
    /// D-269 Task 3: what the last turn-on or turn-off that did not finish said (a cancel says nothing).
    @State private var pageFailure: String?
    @Environment(\.dismiss) private var dismiss
    private let available = AppLock.available

    var body: some View {
        let chosen = LockTimeout.parse(stored)
        ChoicePage(
            title: AppLockCopy.section,
            options: available ? LockTimeout.allCases.map { ChoiceOption(value: $0, label: $0.label) } : [],
            chosen: chosen,
            caption: available
                ? (pageFailure ?? (chosen == .off ? AppLockCopy.offDetail : AppLockCopy.on)) : AppLockCopy.unavailable,
            stays: { $0 == .off || chosen == .off },
            onPick: { choice in
                switch AppLockPick.of(choice, chosen: chosen) {
                case .write: AppLock.shared.set(choice)
                case .ask: confirmingOff = true
                case .askOn: askingOn = choice
                case .close: dismiss()
                }
            }
        )
        .alert(AppLockCopy.confirmTitle, isPresented: $confirmingOff) {
            // D-269 (decision 386): one authentication releases the key, stored as before, then the setting.
            Button(AppLockCopy.confirmOff, role: .destructive) {
                Task {
                    let outcome = await AppLock.shared.turnOff()
                    pageFailure = AppLockCopy.pageFailed(outcome, turningOn: false)
                    if outcome == .opened { dismiss() }
                }
            }
            Button(AppLockCopy.keepOn, role: .cancel) {}
        } message: {
            Text(verbatim: AppLockCopy.confirmBody)
        }
        // D-269 Task 3 (decision 395): turning the lock on says what it can cost first, then binds the key.
        .alert(AppLockCopy.confirmOnTitle, isPresented: Binding(
            get: { askingOn != nil }, set: { if !$0 { askingOn = nil } }
        )) {
            Button(AppLockCopy.confirmOn) {
                guard let choice = askingOn else { return }
                askingOn = nil
                Task {
                    let outcome = await AppLock.shared.turnOn(choice)
                    pageFailure = AppLockCopy.pageFailed(outcome, turningOn: true)
                    if outcome == .opened { dismiss() }
                }
            }
            Button(AppLockCopy.keepOff, role: .cancel) {}
        } message: {
            Text(verbatim: AppLockCopy.confirmOnBody)
        }
        // D-224 (Design 3): the warning as the question opens.
        .hapticWarning(when: confirmingOff)
    }
}

// MARK: - D-164: the rest of SPEC §3.7

/// Screen privacy (the founder, 2026-09-25: a setting, off by default, so a
/// balance can still be screenshotted and sent to the group). iPhone gives
/// apps no way to block a screenshot, so on iOS the setting hides the
/// ledger while the screen is recorded, mirrored or shared, which iOS does
/// report, and says plainly what it cannot do.
enum ScreenPrivacy {
    static let storageKey = "privacy.hide-when-captured"

    /// Cover the ledger: only with the setting on, only while captured.
    static func covers(enabled: Bool, captured: Bool) -> Bool { enabled && captured }
}

enum PrivacyCopy {
    static let section = "Privacy"
    static let captureToggle = "Hide during screen recording"
    static let captureDetail =
        "Your ledger is hidden while the screen is recorded, mirrored or shared. iPhone does not let apps block screenshots."
    static func modified(_ kind: String) -> String {
        "This phone looks \(kind). Other apps may be able to read what SKIPTI stores and shows. SKIPTI still works; this is a warning, not a block."
    }
}

/// Whether the screen is being recorded, mirrored or shared right now.
@MainActor
final class CaptureWatch: ObservableObject {
    static let shared = CaptureWatch()
    @Published private(set) var captured = false
    private var observer: NSObjectProtocol?

    private init() {
        update()
        observer = NotificationCenter.default.addObserver(
            forName: UIScreen.capturedDidChangeNotification, object: nil, queue: .main
        ) { [weak self] _ in
            Task { @MainActor in self?.update() }
        }
    }

    private func update() {
        captured = UIApplication.shared.connectedScenes
            .compactMap { ($0 as? UIWindowScene)?.screen.isCaptured }
            .contains(true)
    }
}

/// SPEC §3.7: "Detect and warn, never block." Nothing is logged or sent.
/// A simulator runs on a Mac, where these paths exist, so it never reports.
enum DeviceIntegrity {
    static let jailbreakPaths = [
        "/Applications/Cydia.app", "/Applications/Sileo.app", "/Applications/Zebra.app",
        "/var/jb", "/private/var/lib/apt", "/usr/sbin/sshd", "/etc/apt", "/bin/bash",
    ]

    static func looksJailbroken(exists: (String) -> Bool) -> Bool {
        jailbreakPaths.contains(where: exists)
    }

    static var looksJailbroken: Bool {
        #if targetEnvironment(simulator)
        return false
        #else
        return looksJailbroken { FileManager.default.fileExists(atPath: $0) }
        #endif
    }
}

/// D-164: what goes on the clipboard from SKIPTI stays on this phone (no
/// Universal Clipboard) and expires. An invite link is a secret until it is
/// used, so it lasts two minutes: long enough to paste into a message.
enum Clipboard {
    static let lifetime: TimeInterval = 120

    static func copySecret(_ text: String, now: Date = Date()) {
        UIPasteboard.general.setItems(
            [[UIPasteboard.typeAutomatic: text]],
            options: [.localOnly: true, .expirationDate: now.addingTimeInterval(lifetime)]
        )
    }
}

/// D-225 (Design 4; L-D217-9): the screen-privacy row of Security's first card: the platform's true title, its honest
/// limit as the summary on as many lines as it needs, and the drawn switch a row gap clear of the words; the whole row
/// toggles it (one switch to VoiceOver). Android's twin is `PrivacyRow` in AppLock.kt.
struct PrivacyRow: View {
    @AppStorage(ScreenPrivacy.storageKey) private var hideWhenCaptured = false

    var body: some View {
        ListRow(title: PrivacyCopy.captureToggle, parts: [PrivacyCopy.captureDetail], summaryLines: 0,
                trailing: .toggle($hideWhenCaptured))
    }
}

/// D-225 (Design 4): on a phone that looks jailbroken, SPEC §3.7's warning in `watch`, in its own glass card at the top
/// of Security (art.py 41: 4.5 on every card ground). Security draws it only on such a phone. Android's twin is
/// `ModifiedPhoneWarning` in AppLock.kt.
struct ModifiedPhoneWarning: View {
    var body: some View {
        Text(verbatim: PrivacyCopy.modified("jailbroken"))
            .font(TypeRole.body(TypeScale.detail))
            .foregroundStyle(Tokens.watch)
            .fixedSize(horizontal: false, vertical: true)
            .glassCard()
    }
}

// MARK: - D-235 (C1, decision 106): the lock and the privacy cover in their own window

/// What the curtain shows: the lock screen while locked; the plain cover while SKIPTI is not in front (the app
/// switcher's snapshot) or while the screen is captured with the setting on; else nothing.
enum CurtainContent: Equatable {
    case lock, cover
}

/// The pure rules of the curtain (iOS audit H1). D-163 drew the lock and the cover as an overlay on the root view,
/// and every sheet, alert and full-screen cover the app presents sits ABOVE the root view: an open Add expense or an
/// expense's page stayed usable over the lock, the app switcher's snapshot showed it, an invite link opened while
/// locked presented its Join page over the lock, and VoiceOver could still reach the ledger under the overlay.
/// Android draws `AppLockScreen` instead of everything (AppRoot.kt). Here the curtain is its own window, above every
/// level the app presents at, and the app's other windows are hidden from accessibility while it is up.
enum LockCurtainRules {
    /// Above alerts: every presentation of the app (sheets, alerts, full-screen covers) lives in the main window at
    /// `.normal`, so nothing the person left open can sit over the curtain.
    static let level = UIWindow.Level.alert + 1

    /// `enabled`: the ledger exists and this is not a proof launch (they skip both, as D-163's overlay did).
    static func content(enabled: Bool, locked: Bool, active: Bool, captureCovers: Bool) -> CurtainContent? {
        guard enabled else { return nil }
        if locked { return .lock }
        if !active || captureCovers { return .cover }
        return nil
    }

    /// D-235 round 4 (shells review M1): a window made on a scene iOS has since disconnected (it may, in the background,
    /// and connect a new one) would never be drawn again: the curtain is made afresh on the scene in front.
    @MainActor
    static func needsNewWindow(_ current: UIWindow?, scene: UIWindowScene) -> Bool {
        guard let current else { return true }
        return current.windowScene !== scene
    }

    /// Puts `curtain` up or down over `others` (the app's other windows). Up: above every presentation, the only
    /// window VoiceOver can reach (`accessibilityViewIsModal` on it and its root, the others' elements hidden), and,
    /// for the lock, the key window with any typing in the others ended (a field left open under the lock must not
    /// keep the keyboard). Down: hidden, the others reachable again, and the main window key again.
    @MainActor
    static func apply(_ content: CurtainContent?, curtain: UIWindow, others: [UIWindow]) {
        let up = content != nil
        curtain.windowLevel = level
        curtain.accessibilityViewIsModal = up
        curtain.rootViewController?.view.accessibilityViewIsModal = up
        for window in others { window.accessibilityElementsHidden = up }
        // D-235 round 4 (shells review M10): for the cover too, so the app switcher's snapshot shows no keyboard or
        // QuickType bar (the price: a field left open loses its keyboard when SKIPTI leaves the front).
        if up { others.forEach { $0.endEditing(true) } }
        if up {
            curtain.isHidden = false
            if content == .lock { curtain.makeKey() }
        } else {
            curtain.isHidden = true
            if curtain.isKeyWindow { others.first { !$0.isHidden && $0.windowLevel == .normal }?.makeKey() }
        }
    }
}

/// The curtain window itself: made once, on the app's window scene, and shown or hidden by `update`. SkiptiApp drives
/// it from the lock, the scene phase and screen capture; the scene's own will-deactivate notice raises the cover at
/// once too, so the app switcher's snapshot never waits for SwiftUI's next update.
@MainActor
final class LockCurtain: ObservableObject {
    static let shared = LockCurtain()

    @Published private(set) var content: CurtainContent?
    /// A new identity each time the lock goes up, so the lock screen's automatic prompt runs again.
    @Published private(set) var raised = 0
    private var window: UIWindow?
    private var enabled = false
    private var observer: NSObjectProtocol?

    private init() {
        observer = NotificationCenter.default.addObserver(
            forName: UIScene.willDeactivateNotification, object: nil, queue: .main
        ) { _ in
            MainActor.assumeIsolated {
                let curtain = LockCurtain.shared
                if curtain.enabled, curtain.content == nil { curtain.show(.cover) }
            }
        }
    }

    func update(enabled: Bool, locked: Bool, active: Bool, captureCovers: Bool) {
        self.enabled = enabled
        show(LockCurtainRules.content(enabled: enabled, locked: locked, active: active, captureCovers: captureCovers))
    }

    private func show(_ next: CurtainContent?) {
        if next == .lock, content != .lock { raised += 1 }
        let changed = next != content
        content = next
        guard let scene = Self.scene() else { return }
        let curtain: UIWindow
        if LockCurtainRules.needsNewWindow(window, scene: scene) {
            window?.isHidden = true
            curtain = makeWindow(scene)
        } else {
            curtain = window!
        }
        guard changed || curtain.isHidden != (next == nil) else { return }
        LockCurtainRules.apply(next, curtain: curtain, others: scene.windows.filter { $0 !== curtain })
        UIAccessibility.post(notification: .screenChanged, argument: nil)
    }

    private static func scene() -> UIWindowScene? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        return scenes.first { $0.activationState == .foregroundActive } ?? scenes.first
    }

    private func makeWindow(_ scene: UIWindowScene) -> UIWindow {
        let curtain = UIWindow(windowScene: scene)
        let host = UIHostingController(rootView: CurtainRoot())
        host.view.backgroundColor = .clear
        curtain.rootViewController = host
        curtain.windowLevel = LockCurtainRules.level
        curtain.isHidden = true
        Appearance.apply(AppearanceState.shared, to: curtain)
        window = curtain
        return curtain
    }
}

/// The curtain window's content: the lock screen or the cover, in the person's appearance.
private struct CurtainRoot: View {
    @ObservedObject private var curtain = LockCurtain.shared
    @ObservedObject private var lock = AppLock.shared

    var body: some View {
        Group {
            switch curtain.content {
            case .lock?: AppLockScreen(lock: lock).id(curtain.raised)
            case .cover?: PrivacyCover()
            case nil: Color.clear
            }
        }
        .appliesStoredAppearance()
    }
}
