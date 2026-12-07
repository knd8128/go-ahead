package com.liveratti.digausted.recording

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.util.Log
import com.liveratti.digausted.MainActivity
import com.liveratti.digausted.R
import com.liveratti.digausted.pendant.PendantHost
import com.liveratti.digausted.pendant.PendantService

/**
 * Recording from this phone's microphone, in the open: a foreground service of type
 * `microphone` whose notification is the always-visible sign that the phone is listening. The
 * audio lands in the same store as the pendant's (ADR 0003), so the day reads as one record.
 *
 * ⚠️ One source at a time. The pendant and the phone would write overlapping audio for the same
 * minutes and a joined export would play them one after the other, so starting the phone's
 * microphone pauses the pendant and stopping it puts the pendant back exactly as it was.
 */
class MicService : Service() {
    private var recorder: MicRecorder? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopRecording()
            stopSelf()
            return START_NOT_STICKY
        }
        if (recorder?.running == true) return START_STICKY
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Mic.publish(Mic.State(failed = true))
            stopSelf()
            return START_NOT_STICKY
        }
        channel(this)
        startForeground(ID, notification(0), types())
        val host = PendantHost.of(this)
        val store = host.store
        val places = Places.of(this)
        // The pendant steps aside while the phone listens, and comes back on when it stops.
        if (host.settings.enabled) {
            host.settings.enabled = false
            Mic.markPendantPaused(this, true)
            PendantService.sync(this)
        }
        val mic = MicRecorder { chunk ->
            // Inside a pause by schedule nothing is filed (2026-12-06), from either microphone.
            val chunkStart = Math.round(chunk.startedAt * 1000)
            if (com.liveratti.digausted.transcription.PauseWindows.active(
                    com.liveratti.digausted.transcription.PauseWindows.windows(this), chunkStart) != null) {
                Mic.publish(Mic.State(recording = true, heardMs = recorder?.heardMs ?: 0))
                return@MicRecorder
            }
            val ok = synchronized(store) { store.file(chunk, AudioStore.PHONE) }
            if (!ok) Log.w(TAG, "a chunk from the phone did not reach the disk whole")
            val startMs = Math.round(chunk.startedAt * 1000)
            places.onChunk(startMs, startMs + chunk.packets.sumOf { OggOpus.samples48k(it).toLong() } / 48)
            com.liveratti.digausted.transcription.SpeechMarker.onChunk(this)
            com.liveratti.digausted.drive.DriveJob.afterAudio(this)
            Mic.publish(Mic.State(recording = true, heardMs = recorder?.heardMs ?: 0))
        }
        recorder = mic
        if (!mic.start()) {
            recorder = null
            Mic.publish(Mic.State(failed = true))
            restorePendant()
            stopSelf()
            return START_NOT_STICKY
        }
        places.sample()
        Mic.publish(Mic.State(recording = true))
        ticker()
        return START_STICKY
    }

    /** Keeps the notification's and the screen's clock moving while it records. */
    private fun ticker() {
        val handler = android.os.Handler(mainLooper)
        handler.post(object : Runnable {
            override fun run() {
                val mic = recorder ?: return
                if (!mic.running) return
                Mic.publish(Mic.State(recording = true, heardMs = mic.heardMs))
                getSystemService(NotificationManager::class.java).notify(ID, notification(mic.heardMs))
                handler.postDelayed(this, 1_000)
            }
        })
    }

    private fun stopRecording() {
        recorder?.stop()
        recorder = null
        Mic.publish(Mic.State())
        restorePendant()
    }

    private fun restorePendant() {
        Mic.restorePendant(this)
    }

    /**
     * `microphone`, plus `location` while the user asked for places and granted the permission:
     * a foreground service of that type is what lets the phone say where it is with the screen
     * off, instead of asking for location «all the time».
     */
    private fun types(): Int {
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (Places.enabled(this)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        return types
    }

    override fun onDestroy() {
        stopRecording()
        super.onDestroy()
    }

    private fun notification(heardMs: Long): Notification {
        val stop = PendingIntent.getService(
            this, 1, Intent(this, MicService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val minutes = heardMs / 60_000
        val seconds = heardMs / 1000 % 60
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(
                com.liveratti.digausted.transcription.PauseWindows.endOf(
                    com.liveratti.digausted.transcription.PauseWindows.windows(this), System.currentTimeMillis(), java.time.ZoneId.systemDefault(),
                )?.let { until ->
                    getString(R.string.status_scheduled, java.time.Instant.ofEpochMilli(until).atZone(java.time.ZoneId.systemDefault()).toLocalTime().toString().take(5))
                } ?: getString(R.string.mic_recording_for, String.format(java.util.Locale.US, "%d:%02d", minutes, seconds)),
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .addAction(Notification.Action.Builder(null, getString(R.string.mic_stop), stop).build())
            .build()
    }

    companion object {
        private const val TAG = "digausted.mic"
        private const val CHANNEL = "microphone"
        private const val ID = 11
        private const val ACTION_STOP = "com.liveratti.digausted.MIC_STOP"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, MicService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, MicService::class.java).setAction(ACTION_STOP))
        }

        private fun channel(context: Context) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.channel_microphone), NotificationManager.IMPORTANCE_LOW),
            )
        }
    }
}

/** What the screen knows about the phone's microphone, published the way the Drive copy is. */
object Mic {
    data class State(val recording: Boolean = false, val heardMs: Long = 0, val failed: Boolean = false)

    @Volatile var state: State = State()
        private set

    private val listeners = mutableSetOf<(State) -> Unit>()

    fun listen(l: (State) -> Unit) = synchronized(listeners) { listeners += l }
    fun unlisten(l: (State) -> Unit) = synchronized(listeners) { listeners -= l }

    private const val PREFS = "microphone"
    private const val KEY_PENDANT_PAUSED = "pendant_paused"

    /** The pendant was on and the phone's microphone took over; remembered across a process death. */
    internal fun markPendantPaused(context: Context, paused: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_PENDANT_PAUSED, paused).apply()
    }

    fun pendantPaused(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_PENDANT_PAUSED, false)

    /**
     * Puts the pendant back on if the phone's microphone had paused it. Called when recording
     * stops, and when the screen opens or the phone boots, in case the process died in between:
     * a pendant left off without the user asking is the one failure this must not have.
     */
    fun restorePendant(context: Context) {
        if (!pendantPaused(context)) return
        markPendantPaused(context, false)
        PendantHost.of(context).settings.enabled = true
        PendantService.sync(context)
    }

    internal fun publish(s: State) {
        state = s
        synchronized(listeners) { listeners.toList() }.forEach { it(s) }
    }
}
