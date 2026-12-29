package com.example.gallery.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.PersistableBundle
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import com.example.gallery.android.BackupPrefs
import com.example.gallery.android.BackupScheduler
import com.example.gallery.android.CapturePrefs
import com.example.gallery.android.IdleLockPrefs
import com.example.gallery.android.UnlockHub
import com.example.gallery.android.FeaturePrefs
import com.example.gallery.android.IdlePrefs
import com.example.gallery.android.GalleryService
import com.example.gallery.android.MirrorControl
import com.example.gallery.android.MirrorHub
import com.example.gallery.android.MirrorService
import com.example.gallery.server.MirrorQuality
import com.example.gallery.android.NotificationHub
import com.example.gallery.android.Permissions
import com.example.gallery.android.PhoneFiles
import com.example.gallery.android.ServerState
import com.example.gallery.android.ServerStateHolder
import com.example.gallery.android.TrashCoordinator
import com.example.gallery.server.Feature

/** Survives rotation, but not the activity being destroyed, so every fresh launch asks for unlock again. */
class MainViewModel : ViewModel() {
    var authenticated by mutableStateOf(false)
    var authError by mutableStateOf<String?>(null)
    var promptShowing = false
    var askedPermission = false
    var askedNotifications = false
    var askedBackup = false
    var serverRequested = false
}

private enum class Screen { Checking, NeedPermission, Partial, NoLock, Unlock, Server }

class MainActivity : FragmentActivity() {
    private val vm: MainViewModel by viewModels()
    private var screen by mutableStateOf(Screen.Checking)
    private var showSettings by mutableStateOf(false)
    private var showReview by mutableStateOf(false)
    private var showPairing by mutableStateOf(false)
    private var captureBlocked by mutableStateOf(true)
    private var idleMinutes by mutableStateOf(IdlePrefs.DEFAULT_MINUTES)
    private var lockMinutes by mutableIntStateOf(5)

    /** Bumped on resume and after permission results so permission-dependent labels recompute. */
    private var refreshTick by mutableIntStateOf(0)

    private var stoppedAt = 0L
    private lateinit var features: FeaturePrefs

    private val photoPermission =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }

    private val screenCapture =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            if (result.resultCode == RESULT_OK && data != null) {
                MirrorService.start(this, result.resultCode, data)
            } else {
                Toast.makeText(this, "Screen sharing wasn’t allowed", Toast.LENGTH_SHORT).show()
            }
        }

    private val smsPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refreshTick++ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        features = FeaturePrefs(this)
        lockMinutes = IdleLockPrefs(this).minutes
        applyE2eHooks()
        blockCapture()
        enableEdgeToEdge()
        setContent {
            GalleryTheme { Root() }
        }
    }

    /**
     * Screenshots, screen recording and screen sharing show a black window for this app, and the recent-apps
     * preview is blank. Release builds only: the documentation screenshots are taken from debug builds in CI.
     */
    private fun blockCapture() {
        captureBlocked = CapturePrefs(this).blocked
        idleMinutes = IdlePrefs(this).minutes
        applyCaptureBlock()
    }

    private fun applyCaptureBlock() {
        if (com.example.gallery.BuildConfig.DEBUG) return
        if (captureBlocked) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    /**
     * Debug builds only (BuildConfig.DEBUG is false in releases): lets the emulator smoke test skip the
     * biometric prompt and switch every feature on, through an intent extra.
     */
    private fun applyE2eHooks() {
        if (!com.example.gallery.BuildConfig.DEBUG) return
        if (!intent.hasExtra("e2e_passcode")) return
        Feature.values().forEach { features.set(it, true) }
        vm.authenticated = true
    }

    override fun onStop() {
        super.onStop()
        // Remember when the app left the screen, so coming back after a while asks for the phone lock again.
        if (!isChangingConfigurations && !vm.promptShowing) stoppedAt = SystemClock.elapsedRealtime()
    }

    override fun onStart() {
        super.onStart()
        if (stoppedAt != 0L && SystemClock.elapsedRealtime() - stoppedAt > RELOCK_AFTER_MS) {
            vm.authenticated = false
            vm.authError = null
        }
        stoppedAt = 0L
    }

    override fun onResume() {
        super.onResume()
        refreshTick++
        refresh()
        NotificationHub.ensureBound(this) // access just granted in settings, or left unbound after an update
        BackupScheduler.sync(this) // picks up a permission or switch change made in Android settings
        // A trash request is waiting for the user's answer (e.g. the heads-up notification was missed or
        // notifications are off): surface the system dialog now that the app is in front.
        if (TrashCoordinator.pending != null) {
            startActivity(Intent(this, TrashConfirmActivity::class.java))
        }
        maybePromptUnlock() // opened from the "Unlock request from your browser" notification
    }

    // ------------------------------------------------------------ UI

    @Composable
    private fun Root() {
        // A browser asked to be unlocked: show the phone-lock prompt as soon as the app is in front.
        LaunchedEffect(UnlockHub.pending, screen) { maybePromptUnlock() }
        when (screen) {
            Screen.Checking -> StartingScreen()
            Screen.NeedPermission -> PermissionScreen(
                onGrant = { photoPermission.launch(Permissions.toRequest()) },
                onSettings = ::openAppSettings,
            )
            Screen.Partial -> PartialAccessScreen(onSettings = ::openAppSettings)
            Screen.NoLock -> NoScreenLockScreen(onSettings = ::openSecuritySettings)
            Screen.Unlock -> UnlockScreen(
                message = vm.authError,
                onUnlock = {
                    vm.authError = null
                    showPrompt()
                },
            )
            Screen.Server -> when {
                showPairing -> PairingFlow(onClose = { showPairing = false })
                showReview -> SwipeReviewFlow(onClose = { showReview = false })
                showSettings -> SettingsContent()
                else -> ServerContent()
            }
        }
    }

    @Composable
    private fun ServerContent() {
        when (val s = ServerStateHolder.state) {
            is ServerState.Running -> RunningScreen(
                s,
                onCopy = { copyLink(s.url) },
                onSettings = { showSettings = true },
                onStop = { GalleryService.stop(this) },
                mirrorEnabled = features.isEnabled(Feature.MIRROR),
                mirrorActive = MirrorHub.active,
                onMirror = ::toggleMirror,
                mirrorQuality = MirrorHub.level.key,
                onMirrorQuality = { level -> MirrorQuality.parse(level)?.let { MirrorHub.setQuality(it) } },
                onReview = { confirmIdentity("Open swipe review", "Confirm it’s you before you start deleting photos") { showReview = true } },
                onPair = { showPairing = true },
            )
            ServerState.Starting -> StartingScreen()
            ServerState.NoWifi -> NoWifiScreen()
            ServerState.Stopped -> if (vm.serverRequested) StoppedScreen(onRestart = ::restartServer) else StartingScreen()
            is ServerState.Failed -> FailedScreen(s.message)
        }
    }

    @Composable
    private fun SettingsContent() {
        @Suppress("UNUSED_VARIABLE") val tick = refreshTick // recompute rows after returning from Settings
        val rows = listOf(
            row(Feature.PHOTOS, "Photos", "Browse, download and trash photos", null, null),
            row(Feature.STATUS, "Phone status", "Battery, storage and device name", null, null),
            row(
                Feature.NOTIFICATIONS, "Notifications", "See, dismiss and reply to notifications",
                if (NotificationHub.isAccessGranted(this)) null else "Needs Notification access in Android settings",
                "Open settings",
            ),
            row(
                Feature.MESSAGES, "Messages", "Read and send text messages",
                if (smsGranted()) null else "Needs permission to read and send SMS and read contacts",
                "Grant permission",
            ),
            row(
                Feature.CONTACTS, "Contacts", "Look up names and numbers",
                if (contactsGranted()) null else "Needs permission to read contacts",
                "Grant permission",
            ),
            row(Feature.FILES, "Files and clipboard", "Send files and text between phone and computer", null, null),
            row(
                Feature.MEDIA, "Media",
                "Play the music and videos on this phone in the browser. Nothing is copied: it streams from the phone",
                if (Permissions.mediaToRequest(this).isEmpty()) null else "Needs permission to read music and videos",
                "Grant permission",
            ),
            row(Feature.MIRROR, "Screen mirror", "Show this phone’s screen in the browser. You start it from this app each time", null, null),
            row(
                Feature.BROWSE, "Browse phone files",
                "Your computer will be able to see, rename, move and delete files on this phone (deleted items go to a Trash folder first). Needs All files access",
                if (PhoneFiles.hasAccess()) null else "Needs “All files access” in Android settings",
                "Open settings",
            ),
            row(
                Feature.CONTROL, "Computer control",
                "Your computer can tap, swipe and type on this phone, only while screen mirror is on. Some secure screens and password fields can’t be controlled",
                if (MirrorControl.isConnected()) null else "Needs ATD Link switched on under Accessibility in Android settings",
                "Open settings",
            ),
            row(Feature.FIND, "Find my phone and open on phone", "Ring this phone, or open a link, number or map on it", null, null),
            row(Feature.AUTO_DISCONNECT, "Auto-disconnect", "End a browser session after it has been idle, so it must log in again", null, null),
            row(
                Feature.IDLE_LOCK, "Lock idle browsers",
                "A browser that sits idle shows a Locked screen. Unlocking it needs your fingerprint, face or screen lock on this phone",
                null, null,
            ),
        )
        SettingsScreen(
            rows = rows,
            ringing = false,
            onToggle = { r, on ->
                if (r.feature == Feature.BROWSE && on) {
                    // Seeing and deleting every file is the most powerful switch: ask for the phone lock first.
                    confirmIdentity(
                        "Allow browsing phone files",
                        "Confirm it’s you: your computer will be able to see, rename, move and delete files on this phone",
                    ) {
                        features.set(r.feature, true)
                        onFeatureEnabled(r.feature)
                        refreshTick++
                    }
                } else if (on && r.feature == Feature.CONTROL) {
                    confirmIdentity("Allow computer control", "Confirm it’s you before your computer can tap and type on this phone") {
                        features.set(Feature.CONTROL, true)
                        onFeatureEnabled(Feature.CONTROL)
                        refreshTick++
                    }
                } else {
                    features.set(r.feature, on)
                    if (on) onFeatureEnabled(r.feature)
                    refreshTick++
                }
            },
            onFix = { r -> onFeatureEnabled(r.feature, force = true) },
            onStopRinging = {},
            onBack = { showSettings = false },
            idleMinutes = idleMinutes,
            onIdleMinutes = { m ->
                IdlePrefs(this).minutes = m
                idleMinutes = m
            },
            lockMinutes = lockMinutes,
            onLockMinutes = { m ->
                IdleLockPrefs(this).minutes = m
                lockMinutes = m
            },
            blockCapture = captureBlocked,
            onBlockCapture = { on ->
                CapturePrefs(this).blocked = on
                captureBlocked = on
                applyCaptureBlock()
            },
        )
    }

    private fun row(feature: Feature, title: String, subtitle: String, problem: String?, fix: String?) =
        FeatureRow(feature, title, subtitle, features.isEnabled(feature), problem, fix)

    private fun smsGranted(): Boolean = listOf(
        Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS, Manifest.permission.READ_CONTACTS,
    ).all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

    private fun contactsGranted(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    private fun onFeatureEnabled(feature: Feature, force: Boolean = false) {
        when (feature) {
            Feature.NOTIFICATIONS ->
                if (force || !NotificationHub.isAccessGranted(this)) {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }
            Feature.MESSAGES ->
                if (!smsGranted()) {
                    smsPermissions.launch(
                        arrayOf(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS, Manifest.permission.READ_CONTACTS),
                    )
                }
            Feature.CONTROL ->
                if (force || !MirrorControl.isConnected()) startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            Feature.MEDIA ->
                Permissions.mediaToRequest(this).let { if (it.isNotEmpty()) smsPermissions.launch(it) }
            Feature.CONTACTS ->
                if (!contactsGranted()) smsPermissions.launch(arrayOf(Manifest.permission.READ_CONTACTS))
            Feature.BROWSE ->
                if (force || !PhoneFiles.hasAccess()) {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")),
                    )
                }
            else -> Unit
        }
    }

    // ------------------------------------------------------------ flow

    /**
     * Permission -> screen lock -> unlock prompt -> start server. Re-evaluated on every
     * resume so that fixing something in Settings (or revoking access) is picked up immediately.
     */
    private fun refresh() {
        val next = when {
            Permissions.partialOnly(this) -> Screen.Partial
            !Permissions.fullAccess(this) -> Screen.NeedPermission
            Permissions.hasNoScreenLock(this) -> Screen.NoLock
            !vm.authenticated -> Screen.Unlock
            else -> Screen.Server
        }
        screen = next

        when (next) {
            Screen.NeedPermission -> if (!vm.askedPermission) {
                vm.askedPermission = true
                photoPermission.launch(Permissions.toRequest())
            }
            Screen.Unlock -> if (!vm.promptShowing && vm.authError == null) showPrompt()
            Screen.Server -> startServerOnce()
            else -> Unit
        }
    }

    private fun showPrompt() {
        if (vm.promptShowing) return
        vm.promptShowing = true
        askPhoneLock(
            title = "Unlock ATD Link",
            subtitle = "Confirm it’s you to start sharing your phone",
            onSuccess = {
                vm.promptShowing = false
                vm.authError = null
                vm.authenticated = true
                refresh()
            },
            onError = { message ->
                vm.promptShowing = false
                vm.authError = message
                screen = Screen.Unlock
            },
        )
    }

    /**
     * A locked browser is waiting. Uses the same fingerprint / face / screen-lock prompt as the app's own lock.
     * Success unlocks that one browser; failure or cancel leaves it locked.
     */
    private fun maybePromptUnlock() {
        val id = UnlockHub.currentPending() ?: return
        if (vm.promptShowing || screen != Screen.Server) return
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        vm.promptShowing = true
        askPhoneLock(
            title = "Unlock your browser",
            subtitle = "Confirm it\u2019s you to unlock ATD Link in your computer\u2019s browser",
            onSuccess = {
                vm.promptShowing = false
                UnlockHub.approve(id)
            },
            onError = {
                vm.promptShowing = false
                UnlockHub.deny(id)
            },
        )
    }

    /** Asks for the phone's own lock (fingerprint, face or screen lock PIN) before a sensitive action. */
    private fun confirmIdentity(title: String, subtitle: String, onConfirmed: () -> Unit) {
        if (vm.promptShowing) return
        vm.promptShowing = true
        askPhoneLock(
            title = title,
            subtitle = subtitle,
            onSuccess = {
                vm.promptShowing = false
                onConfirmed()
            },
            onError = { message ->
                vm.promptShowing = false
                if (message.isNotBlank()) Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            },
        )
    }

    private fun askPhoneLock(title: String, subtitle: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        val authenticators = BIOMETRIC_STRONG or DEVICE_CREDENTIAL
        if (BiometricManager.from(this).canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            onError("This phone can’t verify you with a fingerprint, face, or passcode right now.")
            return
        }
        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = onError(errString.toString())
            },
        )
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle(title)
                .setSubtitle(subtitle)
                .setAllowedAuthenticators(authenticators)
                .build(),
        )
    }

    private fun toggleMirror() {
        if (MirrorHub.active) {
            MirrorService.stop(this)
            return
        }
        confirmIdentity("Share your screen", "Confirm it’s you before your computer can see this phone’s screen") {
            screenCapture.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
        }
    }

    private fun restartServer() {
        vm.serverRequested = false
        startServerOnce()
    }

    private fun startServerOnce() {
        if (vm.serverRequested) return
        // Ask for notification permission (Android 13+) once, so the trash confirmation heads-up can appear.
        if (Permissions.needsNotificationPermission(this) && !vm.askedNotifications) {
            vm.askedNotifications = true
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        // Backup runs by itself. It only needs to read videos and photo locations, so ask once, here.
        if (BackupPrefs(this).configured() && !vm.askedBackup) {
            vm.askedBackup = true
            val missing = Permissions.backupToRequest(this)
            if (missing.isNotEmpty()) smsPermissions.launch(missing)
        }
        vm.serverRequested = true
        ServerStateHolder.state = ServerState.Starting
        GalleryService.start(this)
    }

    // ------------------------------------------------------------ helpers

    private fun copyLink(url: String) {
        val clip = ClipData.newPlainText("ATD Link address", url).apply {
            description.extras = PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
        }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        Toast.makeText(this, "Link copied", Toast.LENGTH_SHORT).show()
    }

    private fun openAppSettings() {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
        )
    }

    private fun openSecuritySettings() {
        startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
    }

    private companion object {
        /** Coming back to the app after longer than this asks for the phone lock again. */
        const val RELOCK_AFTER_MS = 10_000L
    }
}
