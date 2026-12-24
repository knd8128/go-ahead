package com.liveratti.digausted.pendant

import android.content.Context
import android.util.Log
import com.liveratti.digausted.recording.AudioStore
import java.io.File

/**
 * The pendant bridge's owner, one per process. The bridge runs only while
 * [PendantSettings.shouldRun]: the user turned it on AND the Bluetooth
 * permissions are granted. [PendantService] keeps the process alive meanwhile.
 *
 * Audio lives in `noBackupFilesDir/audio`: app-private, excluded from every
 * backup, so it leaves the phone only through an export the user makes (ADR 0001).
 */
class PendantHost private constructor(context: Context) {
    private val app = context.applicationContext
    val settings = PendantSettings(app)
    val store = AudioStore(File(app.noBackupFilesDir, "audio"))

    private var bridge: PendantBridge? = null

    @Volatile var status: PendantBridge.Status = PendantBridge.Status()
        private set

    /** Set by the screen while it is open, and by the service for its notification. Called on the bridge's thread. */
    @Volatile var onStatus: ((PendantBridge.Status) -> Unit)? = null
    @Volatile var onServiceStatus: ((PendantBridge.Status) -> Unit)? = null

    /** Start or stop the bridge to match the switch. Returns whether it runs. */
    @Synchronized
    fun refresh(): Boolean {
        val run = settings.shouldRun()
        if (run && bridge == null) {
            bridge = PendantBridge(
                app, settings, store,
                onStatus = { s -> status = s; onStatus?.invoke(s); onServiceStatus?.invoke(s) },
                onResumedByCap = { PendantService.noticeResumed(app) },
                onAssistant = { openAssistant() },
                onOpen = { action -> openApp(action) },
                onPhoneBuzz = { pulses -> buzzPhone(pulses) },
                pauseWindows = { com.liveratti.digausted.transcription.PauseWindows.windows(app) },
                watched = { onStatus != null },
            ).also { it.start() }
            Log.i(TAG, "pendant bridge on")
        } else if (!run && bridge != null) {
            bridge?.stop()
            bridge = null
            Log.i(TAG, "pendant bridge off")
        }
        return run
    }

    /**
     * «Olvidar este collar»: stop connecting to the pinned pendant and turn «Usar el
     * collar» off. The next time it is turned on, the bridge scans the room again.
     * Audio already on the phone is untouched.
     */
    @Synchronized
    fun forget() {
        settings.enabled = false
        val running = bridge
        bridge = null
        if (running != null) {
            running.forget()
        } else {
            settings.address = null
            settings.deviceName = null
        }
        Log.i(TAG, "pendant forgotten")
    }

    fun unmute() {
        bridge?.unmute()
    }

    /** The Bluetooth saver changed in Settings. */
    fun applyPriority() {
        bridge?.applyPriority()
    }

    /** The LED level changed in Settings. */
    fun applyLed() {
        bridge?.applyLed()
    }

    /**
     * The single tap's «voice assistant» (2026-12-06): the phone's own, whichever the user set.
     * Android lets a background app open a screen only with «Mostrar sobre otras apps», which
     * Settings asks for when this job is chosen; without it the tap is a no-op, logged.
     */
    private fun openAssistant() {
        // 0.8.0: the first intent that resolves, not the first that does not throw — Android
        // refuses a background start silently, so «did not throw» proved nothing (a user saw no
        // assistant with the permission granted). VOICE_ASSIST is the phone's assistant (Gemini,
        // Google, Bixby…) listening; ACTION_ASSIST and VOICE_COMMAND are the older doors.
        val intent = listOf(
            android.content.Intent("android.intent.action.VOICE_ASSIST"),
            android.content.Intent(android.content.Intent.ACTION_ASSIST),
            android.content.Intent(android.content.Intent.ACTION_VOICE_COMMAND),
        ).firstOrNull { it.resolveActivity(app.packageManager) != null }
        if (intent == null) {
            Log.i(TAG, "no assistant on this phone")
            return
        }
        BackgroundStart.launch(app, intent)
    }

    /** «Open Go Ahead» or «Open an app» on a single tap (0.8.0). */
    private fun openApp(action: ButtonPolicy.Action) {
        val intent = when (action) {
            ButtonPolicy.Action.OPEN_SELF -> android.content.Intent(app, com.liveratti.digausted.MainActivity::class.java)
            else -> settings.tapPackage?.let { app.packageManager.getLaunchIntentForPackage(it) }
        }
        if (intent == null) {
            Log.i(TAG, "the single tap's app is not installed")
            return
        }
        BackgroundStart.launch(app, intent)
    }

    /** The gesture's pattern on the phone's own motor. */
    private fun buzzPhone(pulses: List<Int>) {
        val vibrator = app.getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator ?: return
        val timings = mutableListOf(0L)
        pulses.forEachIndexed { i, p ->
            if (i > 0) timings += Feedback.GAP_MS
            timings += Feedback.millis(p)
        }
        runCatching { vibrator.vibrate(android.os.VibrationEffect.createWaveform(timings.toLongArray(), -1)) }
    }

    companion object {
        private const val TAG = "digausted.pendant"

        @Volatile private var instance: PendantHost? = null

        fun of(context: Context): PendantHost = instance ?: synchronized(this) {
            instance ?: PendantHost(context).also { instance = it }
        }
    }
}
