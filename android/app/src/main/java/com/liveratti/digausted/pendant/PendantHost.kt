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
                onPhoneBuzz = { pulses -> buzzPhone(pulses) },
                pauseWindows = { com.liveratti.digausted.transcription.PauseWindows.windows(app) },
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
        val flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
        val tries = listOf(
            android.content.Intent(android.content.Intent.ACTION_VOICE_COMMAND),
            android.content.Intent(android.content.Intent.ACTION_ASSIST),
        )
        for (intent in tries) {
            if (runCatching { app.startActivity(intent.addFlags(flags)) }.isSuccess) return
        }
        Log.i(TAG, "no assistant could be opened")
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
