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

    companion object {
        private const val TAG = "digausted.pendant"

        @Volatile private var instance: PendantHost? = null

        fun of(context: Context): PendantHost = instance ?: synchronized(this) {
            instance ?: PendantHost(context).also { instance = it }
        }
    }
}
