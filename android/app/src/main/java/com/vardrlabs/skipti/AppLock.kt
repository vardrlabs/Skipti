package com.vardrlabs.skipti

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * D-163 (SPEC §2.3 A6, §3.7): the app lock, the twin of iOS's AppLock.swift.
 * SKIPTI locks when it starts and when it has been in the background longer
 * than the chosen time (two minutes unless changed), and opens with the
 * phone's biometrics or its screen lock: SPEC's A6 says "biometric or device
 * credential", and a finger that stops matching must not lock someone out of
 * their own ledger. The platform `BiometricPrompt` only (no library, as in
 * KitReveal); allowing the screen lock inside it needs Android 11, so older
 * phones are told the lock is not available rather than given a weaker one.
 * While locked on, the Recents thumbnail shows nothing (Android 13+).
 * D-269 (decisions 384 to 386): the lock is KEY-BOUND: the prompt's `CryptoObject` unwraps the vault key itself
 * (KeyLock.kt), and closing the lock zeroes it.
 */
enum class LockTimeout(val stored: String, val seconds: Long?, val label: String) {
    IMMEDIATELY("0", 0, "Immediately"),
    ONE_MINUTE("60", 60, "After 1 minute"),
    TWO_MINUTES("120", 120, "After 2 minutes"),
    FIVE_MINUTES("300", 300, "After 5 minutes"),
    FIFTEEN_MINUTES("900", 900, "After 15 minutes"),
    OFF("off", null, "Off"),
    ;

    companion object {
        val STANDARD = TWO_MINUTES

        /** Unknown or missing reads as the default: a setting this build does
         *  not know never turns the lock off. */
        fun parse(stored: String?): LockTimeout = entries.firstOrNull { it.stored == stored } ?: STANDARD
    }
}

/** The pure rules, tested on the JVM. Times are milliseconds. */
object AppLockRules {
    /** Locked at start whenever a lock is possible and on. */
    fun lockedAtLaunch(timeout: LockTimeout, available: Boolean): Boolean = available && timeout != LockTimeout.OFF

    /** Coming back to the front: locks once the time in the background
     *  reached the timeout. A clock that went backwards locks too, so changing
     *  the phone's time cannot skip the lock. */
    fun locksOnReturn(timeout: LockTimeout, available: Boolean, backgroundedAtMs: Long?, nowMs: Long): Boolean {
        val limit = timeout.seconds ?: return false
        if (!available || backgroundedAtMs == null) return false
        val away = nowMs - backgroundedAtMs
        return away < 0 || away >= limit * 1000
    }

    /** D-225 fix wave (M6): the App lock page asks before turning the lock off, and only then: choosing Off while it
     *  is already off just goes back (the twin of iOS's `AppLockPage`). */
    fun asksToTurnOff(choice: LockTimeout, current: LockTimeout): Boolean = choice == LockTimeout.OFF && current != LockTimeout.OFF

    /** D-269 fix wave (I4, decision 395; the twin of iOS's `AppLockPick.askOn`): a timeout chosen while the lock is off
     *  asks first what turning it on can cost, then binds the key. Between timeouts it just writes. */
    fun asksToTurnOn(choice: LockTimeout, current: LockTimeout): Boolean = choice != LockTimeout.OFF && current == LockTimeout.OFF

    /** D-269 fix wave (decisions 397, 398, 394's rule): "the notice was answered" counts only with its vault file. */
    fun answered(flag: Boolean, vaultExists: Boolean): Boolean = flag && vaultExists

    /** Decision 398: the lock screen shows the notice, and its Unlock binds, while the next unlock would bind the key
     *  (the lock on, the key not bound) and the notice is not answered. A key already bound shows the ordinary lock. */
    fun noticeShows(answered: Boolean, keyBound: Boolean, lockOn: Boolean): Boolean = lockOn && !keyBound && !answered

    /** D-232 final wave: the lifecycle facts the lock decides from, one transition per callback. A configuration change
     *  (rotation; since decision 78 also a light or dark change on Android 12+) stops and makes the activity again
     *  without SKIPTI leaving the front, so it neither starts the time away nor counts as a launch. Everything else
     *  locks exactly as before: a real stop (Home, the app switcher, the screen going off, another app on top, Back)
     *  starts the time away; a configuration change while already in the background keeps that time; and a new process
     *  (process death, then a restore) starts from a fresh [LockLife], so its launch locks. Confirmation C1: the launch's
     *  own decision is made once per process and is never skipped; only a re-creation after it keeps the state, so an
     *  activity made again before the vault first opened (a rotation at once, decision 78's first tell) still locks.
     *  Confirmation 2 (h1): the in-front mark carries the monotonic time of its stop, and only a create within
     *  [IN_FRONT_WINDOW_MS] of it honours the mark, so a stale one can never open a later activity. */
    data class LockLife(
        val locked: Boolean = false,
        val backgroundedAtMs: Long? = null,
        /** The last stop was a configuration change made while SKIPTI was in front, at this monotonic time
         *  (`SystemClock.elapsedRealtime`), or null. */
        val stoppedInFrontAtMs: Long? = null,
        /** This activity replaced one stopped for a configuration change in front: its launch keeps the lock as it was. */
        val recreatedInFront: Boolean = false,
        /** This process has made its launch decision (C1): until then a launch always decides. */
        val launchDecided: Boolean = false,
    )

    /** How soon after an in-front configuration-change stop the replacing activity must be created (h1). The platform
     *  stops, destroys and creates in one relaunch on the main thread; D-232's lock look measured the whole relaunch,
     *  redraw included, at 0.4 to 0.6 s on API 34 and 37. Two seconds is over three times that, and a create that misses
     *  it costs only one unlock prompt (fail closed), while a shorter window leaves a stale mark less time. */
    const val IN_FRONT_WINDOW_MS = 2_000L

    /** `onStop`. [nowMs] is the wall clock (time away); [elapsedMs] the monotonic clock (the in-front mark). */
    fun stopped(life: LockLife, changingConfigurations: Boolean, nowMs: Long, elapsedMs: Long): LockLife = when {
        changingConfigurations && life.backgroundedAtMs == null -> life.copy(stoppedInFrontAtMs = elapsedMs)
        changingConfigurations -> life
        else -> life.copy(backgroundedAtMs = nowMs, stoppedInFrontAtMs = null, recreatedInFront = false)
    }

    /** `onCreate`: what the last stop said, for this activity alone, and only if it was moments ago on the monotonic
     *  clock. A difference below zero or past the window ignores the mark, so the launch decides (fail closed). */
    fun created(life: LockLife, elapsedMs: Long): LockLife {
        val at = life.stoppedInFrontAtMs
        val fresh = at != null && (elapsedMs - at) in 0..IN_FRONT_WINDOW_MS
        return life.copy(recreatedInFront = fresh, stoppedInFrontAtMs = null)
    }

    /** `onStart`. */
    fun started(life: LockLife, timeout: LockTimeout, available: Boolean, nowMs: Long): LockLife = life.copy(
        locked = life.locked || locksOnReturn(timeout, available, life.backgroundedAtMs, nowMs),
        backgroundedAtMs = null,
    )

    /** The vault opened for a ledger used before (AppRoot's `goOn`): locked at launch, unless this process already
     *  decided and this activity only replaced one SKIPTI kept in front. */
    fun launched(
        life: LockLife,
        timeout: LockTimeout,
        available: Boolean,
        keyBound: Boolean = false,
        vaultExists: Boolean = true,
    ): LockLife =
        if (life.recreatedInFront && life.launchDecided) {
            life
        } else {
            life.copy(locked = lockedAtLaunch(timeout, available, keyBound, vaultExists), launchDecided = true)
        }

    /** D-269 (decisions 384, 385, 394): whether a launch locks, decided BEFORE the vault opens (it may need the key).
     *  A key stored bound needs the person whatever the setting or the phone says (fail closed: without them the vault
     *  cannot open). Otherwise the lock must be on and possible, and the ledger launched before ([launchedBefore]). */
    fun lockedAtLaunch(timeout: LockTimeout, available: Boolean, keyBound: Boolean, vaultExists: Boolean): Boolean =
        keyBound || (lockedAtLaunch(timeout, available) && launchedBefore(vaultExists))

    /** Decision 394, on Android: the launched-before mirror counts only when its vault file exists, and with the vault
     *  there a missing or stale mirror (an install from before the mirror, a crash between the vault write and the
     *  mirror write) reads as launched before, never as a first launch with no lock. So a mirror can only ever confirm
     *  what the vault file already says, and the decision is the vault file's presence: no file is a first launch
     *  (nothing to lock), a file is a ledger to lock. The mirrors stay written, seeded and forgotten (LaunchMirror.kt) for
     *  decision 385 and the iOS twin, whose launch reads more of them. */
    fun launchedBefore(vaultExists: Boolean): Boolean = vaultExists

    /** D-269 (decision 384): after a real stop, how long until the lock closes in the background and the held key is
     *  zeroed (the return then finds it locked), or null when this lock never closes. Immediately is now. */
    fun closesAfterMs(timeout: LockTimeout, canLock: Boolean): Long? {
        val seconds = timeout.seconds ?: return null
        return if (canLock) seconds * 1000 else null
    }
}

object AppLockCopy {
    const val SECTION = "App lock"
    const val TITLE = "SKIPTI is locked"
    const val DETAIL = "Unlock with your fingerprint, face or screen lock."
    const val UNLOCK = "Unlock"
    const val FAILED = "Not unlocked. Try again."
    const val ON = "SKIPTI locks when it starts, and when it has been in the background this long."
    const val OFF_DETAIL = "App lock is off. Anyone with your unlocked phone can open SKIPTI."
    const val UNAVAILABLE =
        "App lock needs a screen lock on this phone, and Android 11 or later. Set one in the phone's Settings."
    const val CONFIRM_TITLE = "Turn off app lock?"
    const val CONFIRM_BODY = "Anyone who picks up your unlocked phone could open SKIPTI and see your ledger."
    const val CONFIRM_OFF = "Turn off"
    const val KEEP_ON = "Keep it on"

    // D-269 (decisions 384 to 386): the system prompt's titles, and what a key step that did not finish says. Task 4
    // reviews the lock's words on both phones; iOS's twin carries the same.
    const val PROMPT_UNLOCK = "Unlock SKIPTI"
    const val PROMPT_ON = "Turn on app lock"
    const val PROMPT_OFF = "Turn off app lock"
    const val KEY_INVALIDATED = "This phone's screen lock was removed or reset, so it can no longer release SKIPTI's key."
    const val KEY_UNREADABLE = "SKIPTI could not read its key on this phone. Try again."
    const val NOT_PROTECTED = "SKIPTI could not protect its key on this phone. Nothing was changed."
    const val NOT_TURNED_ON = "App lock was not turned on."
    const val NOT_TURNED_OFF = "App lock was not turned off."

    // D-269 Task 3 (decision 395): turning the lock on says what it can cost, in one plain sentence, and names the ways
    // to keep a copy; the recovery screen names the cause when the key went with the screen lock. The twins of iOS's
    // AppLockCopy (screen lock here, passcode there). D-269 fix wave (I4): drawn (AppLockPage's question, the recovery
    // screen's cause).
    const val CONFIRM_ON_TITLE = "Turn on app lock?"
    const val CONFIRM_ON_BODY =
        "If this phone's screen lock is ever removed, SKIPTI's ledger can no longer be opened on this phone, so keep a copy with an export or with sync."
    const val CONFIRM_ON = "Turn on"
    const val KEEP_OFF = "Keep it off"
    const val KEY_GONE =
        "This phone's screen lock was removed while SKIPTI was locked or closed, so the key that opens this ledger is gone. An export or a synced copy still has it."

    // D-269 fix wave (decisions 397, 398): until the notice is answered, the lock screen says what unlocking does before
    // the one authentication that opens AND binds. The twins of iOS's (passcode there). Task 4 owns the words.
    const val NOTICE_LEAD = "Unlocking links SKIPTI's key to this phone's screen lock."
    const val NOTICE = "$NOTICE_LEAD $CONFIRM_ON_BODY"
    const val UNLOCK_BIND = "Unlock and link to screen lock"

    fun promptTitle(purpose: Purpose): String = when (purpose) {
        Purpose.UNLOCK -> PROMPT_UNLOCK
        Purpose.TURN_ON -> PROMPT_ON
        Purpose.TURN_OFF -> PROMPT_OFF
    }

    /** What the lock screen says when the unlock did not open it (KEY_INVALIDATED goes to the recovery screen instead,
     *  with [KEY_GONE]; its line stays for the App lock page). */
    fun failed(why: LockOutcome.Why): String = when (why) {
        LockOutcome.Why.KEY_INVALIDATED -> KEY_INVALIDATED
        LockOutcome.Why.KEY_UNREADABLE -> KEY_UNREADABLE
        LockOutcome.Why.NOT_PROTECTED, LockOutcome.Why.NO_KEY -> NOT_PROTECTED
    }

    /** What the App lock page says when turning the lock on or off did not finish (a cancel says nothing). */
    fun pageFailed(outcome: LockOutcome, turningOn: Boolean): String? = when (outcome) {
        LockOutcome.Opened, LockOutcome.Refused -> null
        is LockOutcome.Failed ->
            if (outcome.why == LockOutcome.Why.KEY_INVALIDATED) KEY_INVALIDATED else if (turningOn) NOT_TURNED_ON else NOT_TURNED_OFF
    }
}

/** D-225 (L67 to L70): the Security page's rows. The safe card holds App lock, the screen-privacy switch and Your
 *  phones; the careful card ("Careful") holds Erase and Delete account, each drawn in the danger tone. [SettingsMap]
 *  keeps the order; the page partitions it by [CAREFUL]. The twin of iOS's `SecurityRows` (AppLock.swift). */
object SecurityRows {
    val CAREFUL: Set<SettingItem> = setOf(SettingItem.ERASE, SettingItem.DELETE_ACCOUNT)

    /** App lock's summary when this phone has no lock to use. */
    const val NO_PHONE_LOCK = "Needs a phone lock"

    /** The Erase row's summary (the page it opens asks before anything goes). */
    const val ERASE_SUMMARY = "Asks first. Cannot be undone."

    /** The Delete account row's summary (deletion waits 7 days, `PhonesCopy.DELETE_GRACE`). */
    const val DELETE_ACCOUNT_SUMMARY = "A week to change your mind"

    /** App lock's summary: the chosen timeout's label, or [NO_PHONE_LOCK] whatever the timeout when the phone cannot lock. */
    fun appLockLine(timeout: LockTimeout, available: Boolean): String = if (available) timeout.label else NO_PHONE_LOCK

    /** The section's items split into the two cards (safe, careful), each in [SettingsMap]'s order. */
    fun partition(items: List<SettingItem>): Pair<List<SettingItem>, List<SettingItem>> = items.partition { it !in CAREFUL }
}

/** The lock's state for the whole app. */
object AppLock {
    internal const val PREFS = "skipti-applock"
    private const val KEY = "timeout"
    /** D-269 fix wave (decisions 397, 398): "the notice was answered", written only after a bound key read back. */
    internal const val NOTICE_KEY = "bind-notice"

    var timeout by mutableStateOf(LockTimeout.STANDARD)
        private set
    var locked by mutableStateOf(false)
        private set
    var failure by mutableStateOf<String?>(null)
        private set
    /** D-269 fix wave (I4, decision 395; iOS's `keyLost`): the bound key is gone for good (the screen lock was removed
     *  while SKIPTI did not hold it). The app shows the recovery screen with the cause instead of a lock that can never
     *  open; never an erase by itself. */
    var keyLost by mutableStateOf(false)
        private set
    /** Decision 398: the lock screen shows the notice and its Unlock binds ([AppLockRules.noticeShows]). */
    var noticeShows by mutableStateOf(false)
        private set
    /** The lifecycle facts; a new process starts fresh (D-232 final wave, [AppLockRules.LockLife]). D-244: volatile, as
     *  [away] is read off the main thread. */
    @Volatile private var life = AppLockRules.LockLife()

    /** D-244 (ADR-0043): SKIPTI left the front for real (a stop that was no configuration change) and has not come back
     *  ([wentToBackground] set the time away, [cameToFront] clears it). Read before [cameToFront] in onStart, it says the
     *  start is a return, never a re-creation; read anywhere else, that SKIPTI is not in front. */
    val away: Boolean get() = life.backgroundedAtMs != null
    private var prompting = false
    /** D-269 fix wave (M5): the activity paused while an unlock prompt was up (the screen lock's own page can cover
     *  SKIPTI). The resume that follows is that page going, not a new front: counting it re-asked after every cancel.
     *  A real stop clears it ([wentToBackground]), so a trip home during the prompt still asks on the return. */
    private var pausedWhilePrompting = false

    /** D-269: the activity is between onResume and onPause. An unlock brings the cloud back at once only then (onResume
     *  does it otherwise, once SKIPTI is unlocked). Each resume counts a front ([fronts]), except the one that ends a
     *  pause made while the unlock prompt was up (M5: the Unlock button is there; no prompt loop). */
    @Volatile var resumed = false
        set(value) {
            field = value
            if (!value && prompting && locked) pausedWhilePrompting = true
            if (value) {
                if (pausedWhilePrompting) pausedWhilePrompting = false else fronts++
            }
        }

    /** D-269 look: how many times SKIPTI came to the front. The lock screen's own prompt is keyed on it and asked only
     *  while resumed: a lock that closed in the background (the timer) draws its screen there, and a prompt asked from
     *  the background ends at once as "Not unlocked", so the person came back to no prompt. */
    var fronts by mutableIntStateOf(0)
        private set

    // D-269 Task 2: what closing and opening the lock reach. The JVM tests swap them; the app never does.
    internal var holder: KeyHolder = KeyHolder.shared
    internal var listenersDown: () -> Unit = { CloudSync.appIsActive(false) }
    internal var listenersUp: () -> Unit = { CloudSync.appIsActive(true) }
    internal var canLockNow: () -> Boolean = { appContext?.let { available(it) } ?: false }
    /** I2: the screen-lock rescue, run by the background timer before it closes (iOS's order). */
    internal var rescue: () -> Unit = { appContext?.let { keepIfScreenLockGone(it) } }
    /** Decisions 397, 398: the notice flag and what the lock screen decides it from, outside the vault. */
    internal var noticeFlag: () -> Boolean = {
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.getBoolean(NOTICE_KEY, false) ?: false
    }
    internal var writeNotice: () -> Unit = {
        appContext?.let {
            check(it.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(NOTICE_KEY, true).commit()) {
                "the notice flag was not written"
            }
        }
    }
    internal var clearNotice: () -> Unit = {
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.remove(NOTICE_KEY)?.commit()
    }
    internal var keyBoundNow: () -> Boolean = { appContext?.let { VaultKeys.bound(CloudSync.vaultPathOf(it)) } ?: false }
    internal var vaultExistsNow: () -> Boolean = { appContext?.let { File(CloudSync.vaultPathOf(it)).exists() } ?: true }
    internal var schedule: (Long, () -> Unit) -> (() -> Unit) = { ms, run ->
        val handler = Handler(Looper.getMainLooper())
        val task = Runnable(run)
        handler.postDelayed(task, ms)
        ({ handler.removeCallbacks(task) })
    }
    private var cancelClose: (() -> Unit)? = null
    @Volatile private var appContext: Context? = null

    /** Whether this phone can lock SKIPTI: a screen lock, and Android 11+. */
    fun available(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 30 &&
            (context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isDeviceSecure

    fun load(context: Context) {
        appContext = context.applicationContext
        timeout = LockTimeout.parse(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null))
    }

    /** A timeout chosen while the lock is already on (no key step: the key stays bound). Turning it on or off goes
     *  through [turnOn] / [turnOff]. */
    fun set(context: Context, choice: LockTimeout) {
        runCatching { store(context, choice) }
        timeout = choice
    }

    /** The setting, durable before it returns: the key steps order their deletes after it (KeyLock). D-269 fix wave
     *  (M3): a write that did not reach the disk throws, so a step's `after` stops before it deletes the old record. */
    private fun store(context: Context, choice: LockTimeout) {
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, choice.stored).commit()) {
            "the app lock setting was not written"
        }
    }

    /** Decision 398: whether the lock screen shows the notice now. */
    private fun refreshNotice(keyBound: Boolean = keyBoundNow(), vaultExists: Boolean = vaultExistsNow()) {
        noticeShows = AppLockRules.noticeShows(
            answered = AppLockRules.answered(runCatching { noticeFlag() }.getOrDefault(false), vaultExists),
            keyBound = keyBound,
            lockOn = timeout != LockTimeout.OFF,
        )
    }

    private fun moved(next: AppLockRules.LockLife) {
        val closing = next.locked && !life.locked
        val launchedBefore = life.launchDecided
        life = next
        locked = next.locked
        if (closing) {
            closeKey(listeners = launchedBefore)
            refreshNotice()
        }
    }

    /** D-269 (decisions 344, 384): the lock closed. The held key is zeroed, then the cloud listeners come down (they
     *  read the vault); the unlock brings them back from the saved cursors. Before this process's launch decision no
     *  listener ran, so only the key is zeroed. */
    private fun closeKey(listeners: Boolean) {
        holder.zero()
        if (listeners) listenersDown()
    }

    /** D-269 (decision 394): the launch decides from the vault file and the bound record, BEFORE the vault opens; called
     *  in onCreate, once per activity (C1 keeps a re-creation in front as it was). */
    fun launch(context: Context, vaultPath: String) =
        launchWith(available(context), VaultKeys.bound(vaultPath), File(vaultPath).exists())

    internal fun launchWith(available: Boolean, keyBound: Boolean, vaultExists: Boolean) {
        // Decision 398 with 394's rule: a notice answered for a ledger that is gone does not carry to the next one.
        if (!vaultExists) runCatching { clearNotice() }
        keyLost = false
        moved(AppLockRules.launched(life, timeout, available, keyBound, vaultExists))
        refreshNotice(keyBound, vaultExists)
    }

    /** I4: after the recovery screen's confirmed erase, the launch decides again (nothing bound, no vault: open). */
    fun afterErase(context: Context, vaultPath: String) = launch(context, vaultPath)

    /** I4 (decision 395): a launch whose bound key went with the screen lock goes to the recovery screen with the cause.
     *  Read off the main thread, before the vault opens, with no prompt. */
    fun lostAtLaunch(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 30 || !locked) return false
        val path = CloudSync.vaultPathOf(context)
        if (!VaultKeys.bound(path) || !File(path).exists()) return false
        return AndroidLockKeys(context, VaultKeys.platform(path)).lost()
    }

    /** The launch found the key lost ([lostAtLaunch]); or a Try again found it is not. */
    fun markLost(lost: Boolean) {
        keyLost = lost
        if (lost) failure = null
    }

    /** `onCreate`. */
    fun created(elapsedMs: Long = SystemClock.elapsedRealtime()) = moved(AppLockRules.created(life, elapsedMs))

    /** `onStop`: [changingConfigurations] is the activity's `isChangingConfigurations`. D-269: a real stop starts the
     *  background close ([AppLockRules.closesAfterMs]); a stop while the UNLOCK prompt is up (the screen lock's own page
     *  covers SKIPTI) is part of unlocking, never time away: SKIPTI is locked already, so it changes nothing. */
    fun wentToBackground(
        changingConfigurations: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        elapsedMs: Long = SystemClock.elapsedRealtime(),
    ) {
        // Verification (2): a real stop is SKIPTI leaving, not the screen lock's own page covering it, so the return is
        // a front again and the lock screen asks (as iOS's does); only a pause with no stop is that page.
        if (!changingConfigurations) pausedWhilePrompting = false
        if (prompting && locked) return
        moved(AppLockRules.stopped(life, changingConfigurations, nowMs, elapsedMs))
        if (!changingConfigurations) scheduleClose()
    }

    private fun scheduleClose() {
        cancelClose?.invoke()
        cancelClose = null
        val ms = AppLockRules.closesAfterMs(timeout, canLockNow()) ?: return
        cancelClose = schedule(ms) {
            cancelClose = null
            // I2 (iOS's order): a screen lock removed meanwhile keeps the held key first (the platform invalidated the
            // bound Keystore key with it, and this close would zero the only copy left); then the lock closes if
            // SKIPTI is still away and the phone can still lock.
            runCatching { rescue() }
            if (life.backgroundedAtMs != null && !life.locked && canLockNow()) moved(life.copy(locked = true))
        }
    }

    fun cameToFront(context: Context, nowMs: Long = System.currentTimeMillis()) = cameToFrontWith(available(context), nowMs)

    internal fun cameToFrontWith(available: Boolean, nowMs: Long = System.currentTimeMillis()) {
        cancelClose?.invoke()
        cancelClose = null
        moved(AppLockRules.started(life, timeout, available, nowMs))
    }

    /** D-269: onStart on a phone whose screen lock is gone while the key is still bound and held (removing the screen
     *  lock invalidates the bound Keystore key for good): the held key is stored as before, so the ledger is not lost
     *  with it. The lock cannot be used without a screen lock anyway. */
    fun keepIfScreenLockGone(context: Context) {
        if (Build.VERSION.SDK_INT < 30 || available(context)) return
        val path = CloudSync.vaultPathOf(context)
        if (!VaultKeys.bound(path) || !holder.isHeld) return
        KeyLock(AndroidLockKeys(context, VaultKeys.platform(path)), holder).keepWithoutScreenLock()
    }

    /** The rescue's steps over [keys] (the tests' way in): only with no screen lock and the key held. */
    internal fun keepIfScreenLockGoneWith(available: Boolean, keys: LockKeys): Boolean =
        !available && holder.isHeld && KeyLock(keys, holder).keepWithoutScreenLock()

    /** One system prompt, new every time: it releases the vault key (KeyLock). On success the waiting push token is
     *  written and the front moment runs. */
    suspend fun unlock(context: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        val path = CloudSync.vaultPathOf(context)
        if (unlockWith(AndroidLockKeys(context, VaultKeys.platform(path)))) {
            // D-269 (decision 385): a token FCM gave while locked is written now.
            withContext(Dispatchers.IO) {
                runCatching { PendingToken.flush(PendingToken.Prefs(context)) { Push.tokenChanged(it, LedgerStore(path)) } }
            }
            // D-244 (ADR-0043): opening the lock is a front moment (an icon change that arrived waited for it).
            SettingsSync.frontMoment(context)
        }
    }

    /** The unlock's steps over [keys]: the key into the holder, the lock open, the cloud back. Never an erase: a cancel
     *  or a failure leaves SKIPTI locked and says so. */
    internal suspend fun unlockWith(keys: LockKeys, vaultExists: Boolean = vaultExistsNow()): Boolean {
        if (!locked || prompting) return false
        prompting = true
        try {
            val lock = KeyLock(keys, holder, answered = writeNotice)
            return when (val outcome = lock.unlock(lockOn = timeout != LockTimeout.OFF, vaultExists = vaultExists)) {
                LockOutcome.Opened -> {
                    moved(life.copy(locked = false))
                    failure = null
                    noticeShows = false
                    // D-269 (decision 344): the listeners come back and read on from the saved cursors.
                    if (resumed) listenersUp()
                    true
                }
                LockOutcome.Refused -> {
                    failure = AppLockCopy.FAILED
                    false
                }
                is LockOutcome.Failed -> {
                    if (outcome.why == LockOutcome.Why.KEY_INVALIDATED) {
                        // I4 (decision 395): the key is gone for good; the recovery screen says why (never an erase by
                        // itself), not a line under an Unlock that can never work.
                        markLost(true)
                    } else {
                        failure = AppLockCopy.failed(outcome.why)
                    }
                    false
                }
            }
        } finally {
            prompting = false
            pausedWhilePrompting = pausedWhilePrompting && !resumed
        }
    }

    /** D-269 (decision 386): the App lock page chose [choice] while the lock was off: the key is bound after one
     *  authentication, and only then is the setting stored. */
    suspend fun turnOn(context: Context, choice: LockTimeout): LockOutcome {
        if (Build.VERSION.SDK_INT < 30) return LockOutcome.Failed(LockOutcome.Why.NOT_PROTECTED)
        val path = CloudSync.vaultPathOf(context)
        return turnOnWith(AndroidLockKeys(context, VaultKeys.platform(path)), choice) { store(context, choice) }
    }

    internal suspend fun turnOnWith(keys: LockKeys, choice: LockTimeout, write: () -> Unit): LockOutcome {
        if (prompting || choice == LockTimeout.OFF) return LockOutcome.Refused
        prompting = true
        try {
            val outcome = KeyLock(keys, holder, answered = writeNotice).turnOn {
                write()
                timeout = choice
            }
            // The lock closed while the prompt was up (a stop that ran past the timeout): the key just held goes too.
            if (locked) holder.zero()
            return outcome
        } finally {
            prompting = false
        }
    }

    /** D-269 (decision 386): the App lock page's confirmed Off: one authentication releases the key, it is stored as
     *  before, and only then is the setting stored and the bound record deleted. */
    suspend fun turnOff(context: Context): LockOutcome {
        if (Build.VERSION.SDK_INT < 30) {
            set(context, LockTimeout.OFF)
            return LockOutcome.Opened
        }
        val path = CloudSync.vaultPathOf(context)
        return turnOffWith(AndroidLockKeys(context, VaultKeys.platform(path))) { store(context, LockTimeout.OFF) }
    }

    internal suspend fun turnOffWith(keys: LockKeys, write: () -> Unit): LockOutcome {
        if (prompting) return LockOutcome.Refused
        prompting = true
        try {
            val outcome = KeyLock(keys, holder).turnOff {
                write()
                timeout = LockTimeout.OFF
            }
            // The person just authenticated and the lock is off now: a close during the prompt does not stand.
            if (outcome == LockOutcome.Opened && locked) moved(life.copy(locked = false))
            return outcome
        } finally {
            prompting = false
        }
    }

    /** The JVM tests' fresh start. */
    internal fun resetForTest(timeout: LockTimeout = LockTimeout.STANDARD) {
        cancelClose?.invoke()
        cancelClose = null
        life = AppLockRules.LockLife()
        locked = false
        failure = null
        keyLost = false
        noticeShows = false
        prompting = false
        pausedWhilePrompting = false
        resumed = false
        this.timeout = timeout
    }
}

/** Instead of everything while locked. */
@Composable
fun AppLockScreen() {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // D-269 look: asked on each front while resumed, never from the background (where the timer can close the lock).
    // Decision 398: never by itself while the notice shows: the person reads it and taps the binding Unlock (a face or a
    // finger would otherwise bind the key before a word was read).
    LaunchedEffect(AppLock.fronts) { if (AppLock.resumed && !AppLock.noticeShows) AppLock.unlock(context) }
    Column(
        Modifier
            .fillMaxSize()
            .auroraBackground(dark)
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.weight(1f))
        // D-225 (Design 13; art.py 44): Lucide's lock at `lockGlyph` in textDim above the title at the lock title's size,
        // on the art ground (iOS's SF lock went for the same drawing).
        Icon(TabIcons.Lock, contentDescription = null, tint = Tok.textDim(dark), modifier = Modifier.size(ThemeArt.m("lockGlyph").dp))
        Text(AppLockCopy.TITLE, style = Type.display(dark).copy(fontSize = TypeScale.lockTitle.sp), textAlign = TextAlign.Center)
        // Decision 398: until the notice is answered, what unlocking does (the key linked to the screen lock, what a
        // removed screen lock costs, export and sync named) stands in for the detail, and the button says it binds.
        Text(if (AppLock.noticeShows) AppLockCopy.NOTICE else AppLockCopy.DETAIL, style = Type.bodyDim(dark), textAlign = TextAlign.Center)
        AppLock.failure?.let { ErrorLine(it, dark) }
        Spacer(Modifier.weight(1f))
        PrimaryAction(if (AppLock.noticeShows) AppLockCopy.UNLOCK_BIND else AppLockCopy.UNLOCK, dark) {
            scope.launch { AppLock.unlock(context) }
        }
    }
}

/** D-225 (Design 4): Security → App lock, a choice page of the six timeouts (the stored one checked) with the on or off
 *  caption under the card. Every choice but Off writes at once and returns; Off stays on the page and asks first (D-224's
 *  warning as the question opens), writing only from "Turn off", then returns. A phone that cannot lock shows only the
 *  unavailable caption. The twin of iOS's `AppLockPage`. */
@Composable
fun AppLockPage(dark: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    val available = remember { AppLock.available(context) }
    var confirmingOff by remember { mutableStateOf(false) }
    // D-269 fix wave (I4, decision 395): the timeout waiting on the turn-on question.
    var askingOn by remember { mutableStateOf<LockTimeout?>(null) }
    // D-269 (decision 386): turning the lock on or off asks for one authentication; the page stays while it is asked and
    // says so when it did not finish (a cancel says nothing).
    val scope = rememberCoroutineScope()
    var pageFailure by remember { mutableStateOf<String?>(null) }
    if (!available) {
        PushedWindow(AppLockCopy.SECTION, dark, onClose) { CardCaption(AppLockCopy.UNAVAILABLE, dark) }
        return
    }
    ChoicePage(
        title = AppLockCopy.SECTION,
        options = LockTimeout.entries.map { ChoiceOption(it, it.label) },
        chosen = AppLock.timeout,
        dark = dark,
        onPick = { choice ->
            when {
                AppLockRules.asksToTurnOff(choice, AppLock.timeout) -> confirmingOff = true
                choice == LockTimeout.OFF -> onClose()
                AppLockRules.asksToTurnOn(choice, AppLock.timeout) -> askingOn = choice
                else -> AppLock.set(context, choice)
            }
        },
        onClose = onClose,
        caption = pageFailure ?: if (AppLock.timeout == LockTimeout.OFF) AppLockCopy.OFF_DETAIL else AppLockCopy.ON,
        stays = { it == LockTimeout.OFF || AppLock.timeout == LockTimeout.OFF },
    )
    // D-269 fix wave (I4, decision 395): turning the lock on says what it can cost first, then binds the key (one
    // authentication); the page stays while it is asked and says so when it did not finish.
    askingOn?.let { choice ->
        SkiptiAlertDialog(
            onDismissRequest = { askingOn = null },
            title = { Text(AppLockCopy.CONFIRM_ON_TITLE) },
            text = { Text(AppLockCopy.CONFIRM_ON_BODY) },
            confirmButton = {
                TextButton(onClick = {
                    askingOn = null
                    scope.launch {
                        val outcome = AppLock.turnOn(context, choice)
                        pageFailure = AppLockCopy.pageFailed(outcome, turningOn = true)
                        if (outcome == LockOutcome.Opened) onClose()
                    }
                }) { Text(AppLockCopy.CONFIRM_ON) }
            },
            dismissButton = {
                TextButton(onClick = { askingOn = null }) { Text(AppLockCopy.KEEP_OFF) }
            },
        )
    }
    // D-224 (Design 3): turning the lock off asks first; the question warns as it opens.
    HapticWarning(confirmingOff)
    if (confirmingOff) {
        SkiptiAlertDialog(
            onDismissRequest = { confirmingOff = false },
            title = { Text(AppLockCopy.CONFIRM_TITLE) },
            text = { Text(AppLockCopy.CONFIRM_BODY) },
            confirmButton = {
                TextButton(onClick = {
                    confirmingOff = false
                    scope.launch {
                        val outcome = AppLock.turnOff(context)
                        pageFailure = AppLockCopy.pageFailed(outcome, turningOn = false)
                        if (outcome == LockOutcome.Opened) onClose()
                    }
                }) { Text(AppLockCopy.CONFIRM_OFF, color = Tok.owed(dark)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmingOff = false }) { Text(AppLockCopy.KEEP_ON) }
            },
        )
    }
}

// ---- D-164: the rest of SPEC §3.7 ----

/**
 * Screen privacy (the founder, 2026-09-25: a setting, off by default, so a
 * balance can still be screenshotted and sent to the group). On, the whole
 * window is FLAG_SECURE: no screenshots, no screen recording, and a blank
 * Recents card on every Android version. iOS cannot block screenshots and
 * hides the ledger during recording instead; the copy on each says which.
 */
object ScreenPrivacy {
    private const val PREFS = "skipti-privacy"
    private const val KEY = "block-capture"

    var enabled by mutableStateOf(false)
        private set

    fun load(context: Context) {
        enabled = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)
    }

    fun set(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
        enabled = on
        (context as? android.app.Activity)?.window?.let { apply(it) }
    }

    fun apply(window: android.view.Window) {
        if (enabled) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
}

object PrivacyCopy {
    const val SECTION = "Privacy"
    const val CAPTURE_TOGGLE = "Block screenshots and screen recording"
    const val CAPTURE_DETAIL =
        "Your ledger stays out of screenshots, screen recordings and the Recents preview. Leave this off to screenshot a balance for your group."
    fun modified(kind: String) =
        "This phone looks $kind. Other apps may be able to read what SKIPTI stores and shows. SKIPTI still works; this is a warning, not a block."
}

/** SPEC §3.7: "Detect and warn, never block." Nothing is logged or sent. */
object DeviceIntegrity {
    val ROOT_PATHS = listOf(
        "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su", "/system/app/Superuser.apk",
        "/data/adb/magisk", "/system/sd/xbin/su", "/data/local/xbin/su", "/data/local/bin/su",
    )

    fun looksRooted(exists: (String) -> Boolean, buildTags: String?): Boolean =
        buildTags?.contains("test-keys") == true || ROOT_PATHS.any(exists)

    fun looksRooted(): Boolean = looksRooted({ java.io.File(it).exists() }, Build.TAGS)
}

/** D-164: what SKIPTI copies is marked sensitive, so the system keyboard's
 *  and clipboard's previews hide it (Android 13+). An invite link is a
 *  secret until it is used. */
fun copySecret(context: Context, text: String) {
    val clip = android.content.ClipData.newPlainText("SKIPTI", text)
    clip.description.extras = android.os.PersistableBundle().apply {
        putBoolean("android.content.extra.IS_SENSITIVE", true)
    }
    (context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(clip)
}

/** D-225 (Design 4; L-D217-9): the screen-privacy row of Security's first card: the platform's true title, its honest
 *  limit as the summary on as many lines as it needs, and the drawn switch a row gap clear of the words; the whole row
 *  toggles (a Switch to TalkBack). */
@Composable
fun PrivacyRow(dark: Boolean) {
    val context = LocalContext.current
    ListRow(
        PrivacyCopy.CAPTURE_TOGGLE,
        dark,
        parts = listOf(PrivacyCopy.CAPTURE_DETAIL),
        trailing = RowTrailing.Toggle(ScreenPrivacy.enabled) { ScreenPrivacy.set(context, it) },
        summaryLines = 0,
    )
}

/** D-225 (Design 4): on a phone that looks rooted, SPEC §3.7's warning in `watch`, in its own glass card at the top of
 *  Security (art.py 41: 4.5 on every card ground). Draws nothing on any other phone. */
@Composable
fun ModifiedPhoneWarning(dark: Boolean) {
    val rooted = remember { DeviceIntegrity.looksRooted() }
    if (rooted) {
        Text(
            PrivacyCopy.modified("rooted"),
            style = Type.bodyDim(dark).copy(color = Tok.watch(dark), fontSize = TypeScale.detail.sp),
            modifier = Modifier.fillMaxWidth().glassCard(dark),
        )
    }
}
