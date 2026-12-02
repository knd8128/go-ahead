package com.liveratti.digausted.transcription

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.PowerManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.liveratti.digausted.MainActivity
import com.liveratti.digausted.R

/**
 * «Transcribe now» (ADR 0001): a foreground service with a visible notification, so Android
 * lets it run with the screen off until the pending audio is done. Type `mediaProcessing` on
 * Android 15+, `dataSync` before it (the older type for the same kind of work).
 */
class TranscribeService : Service() {
    private val listener: (TranscriptionHost.Status) -> Unit = { s -> notify(s) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!ChargingJob.transcribeHere(this)) {
            // The user left the app as a bridge for the audio only (2026-12-02).
            stopSelf()
            return START_NOT_STICKY
        }
        channel(this)
        val type = if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        val host = TranscriptionHost.of(this)
        startForeground(ID, notification(host.status), type)
        host.listen(listener)
        host.start(sliceMs = null) { stopSelf() }
        return START_NOT_STICKY
    }

    /** Android 15's six-hour limit for this type: stop cleanly, the rest waits for the charger. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w("digausted.transcription", "foreground time limit reached")
        TranscriptionHost.of(this).cancel()
        stopSelf()
    }

    override fun onDestroy() {
        TranscriptionHost.of(this).unlisten(listener)
        super.onDestroy()
    }

    private fun notify(s: TranscriptionHost.Status) {
        getSystemService(NotificationManager::class.java).notify(ID, notification(s))
    }

    private fun notification(s: TranscriptionHost.Status): Notification {
        val text = when (s.phase) {
            TranscriptionHost.Phase.PREPARING_MODEL -> getString(R.string.preparing_model)
            else -> getString(R.string.transcribing_title)
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(1000, if (s.totalMs > 0) (s.doneMs * 1000 / s.totalMs).toInt() else 0, s.totalMs == 0L)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .build()
    }

    companion object {
        private const val CHANNEL = "transcription"
        private const val ID = 10

        fun start(context: Context) {
            context.startForegroundService(Intent(context, TranscribeService::class.java))
        }

        private fun channel(context: Context) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.channel_transcription), NotificationManager.IMPORTANCE_LOW),
            )
        }
    }
}

/**
 * The charging half of ADR 0001: while the phone charges, a job drains whatever is pending, a
 * slice of [SLICE_MS] at a time (a plain job gets about ten minutes). When the user leaves
 * «transcribe without charging» on (the default), a second schedule of the same job runs every
 * 15 minutes off the charger too. Transcription resumes where it stopped, so slices add up; the
 * job comes back every [PERIOD_MS] while there is work.
 *
 * Off the charger it stops for two things and nothing else (asked for on 2026-12-01: text
 * should not wait on a condition the user cannot see): the phone's own battery saver, and a
 * battery under [FLOOR_PERCENT], where what is left belongs to the recording rather than to
 * catching up on text.
 */
class ChargingJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        if (!mayRun(this)) {
            // Not now: the job is asked for again rather than dropped.
            jobFinished(params, true)
            return false
        }
        val host = TranscriptionHost.of(this)
        host.start(sliceMs = SLICE_MS) { _ -> jobFinished(params, false) }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        TranscriptionHost.of(this).cancel()
        return true
    }

    companion object {
        private const val ID = 2
        /** The same job without the charger, when the user chose «transcribe without charging». */
        private const val ANY_TIME_ID = 3
        const val SLICE_MS = 8 * 60_000L

        /** Off the charger, transcription leaves this much battery for the recording itself. */
        const val FLOOR_PERCENT = 10
        private const val PERIOD_MS = 30 * 60_000L
        private const val ANY_TIME_PERIOD_MS = 15 * 60_000L
        private const val PREFS = "transcription"
        private const val KEY_ANY_TIME = "any_time"
        private const val KEY_HERE = "here"

        /**
         * Whether this phone transcribes at all. On by default; off (asked for on 2026-12-02)
         * leaves the app a bridge that keeps the audio and the places and copies them where the
         * user asked, so the phone spends nothing on text it does not want. ⚠️ Nothing is lost:
         * the audio stays, and turning it back on transcribes what piled up.
         */
        fun transcribeHere(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_HERE, true)

        fun setTranscribeHere(context: Context, on: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_HERE, on).apply()
            schedule(context)
            // Off, the copy has audio to send that was waiting for text; on, it has text coming.
            com.liveratti.digausted.drive.DriveJob.soon(context)
        }

        /**
         * Whether transcription also runs off the charger. On by default: Parakeet costs about
         * 48 mAh per hour of audio (Phase 0), and the users would rather not wait for the night.
         */
        fun anyTime(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ANY_TIME, true)

        fun setAnyTime(context: Context, on: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ANY_TIME, on).apply()
            schedule(context)
        }

        /**
         * Whether a slice may run now: always while charging, otherwise unless the phone is in
         * battery saver or under [FLOOR_PERCENT].
         */
        fun mayRun(context: Context): Boolean {
            if (!transcribeHere(context)) return false
            val battery = context.getSystemService(BatteryManager::class.java)
            if (battery?.isCharging == true) return true
            val power = context.getSystemService(PowerManager::class.java)
            if (power?.isPowerSaveMode == true) return false
            val level = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            return level < 0 || level >= FLOOR_PERCENT
        }

        /** Idempotent: leaves an already scheduled job alone so its period is not reset. */
        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (!transcribeHere(context)) {
                scheduler.cancel(ID)
                scheduler.cancel(ANY_TIME_ID)
                return
            }
            if (scheduler.getPendingJob(ID) == null) {
                scheduler.schedule(
                    JobInfo.Builder(ID, ComponentName(context, ChargingJob::class.java))
                        .setRequiresCharging(true)
                        .setPersisted(true)
                        .setPeriodic(PERIOD_MS)
                        .build(),
                )
            }
            if (!anyTime(context)) {
                scheduler.cancel(ANY_TIME_ID)
            } else if (scheduler.getPendingJob(ANY_TIME_ID) == null) {
                scheduler.schedule(
                    JobInfo.Builder(ANY_TIME_ID, ComponentName(context, ChargingJob::class.java))
                        .setPersisted(true)
                        .setPeriodic(ANY_TIME_PERIOD_MS)
                        .build(),
                )
            }
        }
    }
}
