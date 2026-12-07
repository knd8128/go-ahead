package com.liveratti.digausted.pendant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import com.liveratti.digausted.MainActivity
import com.liveratti.digausted.R

/**
 * Keeps the process alive while the pendant streams: a foreground service of type
 * `connectedDevice`, its notification the always-visible sign that the pendant is
 * being recorded on this phone. It holds no state; [PendantHost] does.
 *
 * Started by the screen when «Usar el collar» goes on and at boot ([BootReceiver]);
 * it stops itself as soon as the switch is off or a permission is missing.
 */
class PendantService : Service() {
    private var lastText: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val host = PendantHost.of(this)
        if (intent?.action == ACTION_STOP) {
            // «Detener» in the notification: the same thing as turning the switch off, so the
            // recording does not come back by itself (not at boot either).
            stop(this)
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_REPOST) {
            // The user cleared it from the shade (Android 14+ lets an ongoing notification go):
            // it comes straight back while the recording runs (asked for on 2026-12-07).
            if (host.settings.shouldRun()) {
                lastText = null
                getSystemService(NotificationManager::class.java).notify(ONGOING_ID, notification(ongoingText(this, host.status)))
            }
            return START_STICKY
        }
        if (!host.settings.shouldRun()) {
            host.refresh()
            stopSelf()
            return START_NOT_STICKY
        }
        channels(this)
        startForeground(ONGOING_ID, notification(ongoingText(this, host.status)), types(this))
        host.onServiceStatus = { s ->
            val text = ongoingText(this, s)
            if (text != lastText) {
                lastText = text
                getSystemService(NotificationManager::class.java).notify(ONGOING_ID, notification(text))
            }
        }
        host.refresh()
        return START_STICKY
    }

    override fun onDestroy() {
        PendantHost.of(this).onServiceStatus = null
        super.onDestroy()
    }

    private fun notification(text: String): Notification = Notification.Builder(this, CHANNEL_ONGOING)
        .setSmallIcon(R.drawable.ic_stat_mic)
        .setContentTitle(getString(R.string.app_name))
        .setContentText(text)
        .setStyle(Notification.BigTextStyle().bigText(text))
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setContentIntent(openApp(this))
        .setDeleteIntent(repostIntent(this))
        .addAction(
            Notification.Action.Builder(null, getString(R.string.notification_stop), stopIntent(this)).build(),
        )
        .build()

    companion object {
        /**
         * `connectedDevice`, plus `location` while the user asked for places and granted the
         * permission: a foreground service of that type is what lets the phone say where it is
         * with the screen off, instead of asking for location «all the time».
         */
        private fun types(context: Context): Int {
            var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            if (com.liveratti.digausted.recording.Places.enabled(context)) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
            return types
        }

        /**
         * «Default» importance with no sound (0.8.0): Samsung hides the status-bar icon of
         * «silent» (low) notifications, so with the old low channel only Bluetooth's icon showed.
         * A channel's importance cannot be raised once created, hence a new id.
         */
        private const val CHANNEL_ONGOING = "pendant_visible"
        private const val CHANNEL_ONGOING_OLD = "pendant"
        private const val CHANNEL_NOTICE = "pendant_notice"
        private const val ONGOING_ID = 1
        private const val RESUMED_ID = 2

        /** Match the service to the switch: start it if the bridge should run, or let it stop itself. */
        fun sync(context: Context) {
            val host = PendantHost.of(context)
            if (host.settings.shouldRun()) {
                context.startForegroundService(Intent(context, PendantService::class.java))
            } else {
                host.refresh()
                context.stopService(Intent(context, PendantService::class.java))
            }
        }

        /** The link in one line, for the screen. */
        fun describe(context: Context, s: PendantBridge.Status): String {
            if (s.mutedUntil != null) return context.getString(R.string.status_muted)
            s.scheduledUntil?.let { until ->
                val at = java.time.format.DateTimeFormatter.ofPattern("HH:mm").withZone(java.time.ZoneId.systemDefault())
                    .format(java.time.Instant.ofEpochMilli(until))
                return context.getString(R.string.status_scheduled, at)
            }
            val link = context.getString(statusText(s))
            val battery = s.battery ?: return link
            val charging = s.charging ?: return context.getString(R.string.status_with_battery, link, battery)
            return context.getString(
                R.string.status_with_battery_charge, link, battery,
                context.getString(if (charging) R.string.charging else R.string.not_charging),
            )
        }

        /**
         * The notification says three things the user asked to see without opening the app
         * (2026-12-02): that it is running, the pendant's battery, and what is already backed
         * up — the last copy to Drive, or nothing when that copy is off.
         */
        fun ongoingText(context: Context, s: PendantBridge.Status): String {
            val line = describe(context, s)
            val drive = com.liveratti.digausted.drive.DriveCopy.state(context)
            if (!drive.on) return line
            if (drive.lastCopyMs <= 0) return context.getString(R.string.status_backup_waiting, line)
            val at = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
                .withZone(java.time.ZoneId.systemDefault())
                .format(java.time.Instant.ofEpochMilli(drive.lastCopyMs))
            return context.getString(R.string.status_backed_up, line, at)
        }

        /** Stops the recording for good: the switch goes off, the microphone with it. */
        fun stop(context: Context) {
            val host = PendantHost.of(context)
            host.settings.enabled = false
            com.liveratti.digausted.recording.MicService.stop(context)
            host.refresh()
            context.stopService(Intent(context, PendantService::class.java))
        }

        const val ACTION_STOP = "com.liveratti.digausted.STOP"
        private const val ACTION_REPOST = "com.liveratti.digausted.REPOST"

        private fun repostIntent(context: Context): PendingIntent = PendingIntent.getService(
            context, 2, Intent(context, PendantService::class.java).setAction(ACTION_REPOST),
            PendingIntent.FLAG_IMMUTABLE,
        )

        private fun stopIntent(context: Context): PendingIntent = PendingIntent.getService(
            context, 1, Intent(context, PendantService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )

        fun statusText(s: PendantBridge.Status): Int = when (s.link) {
            PendantBridge.Link.IDLE -> R.string.status_off
            PendantBridge.Link.BLUETOOTH_OFF -> R.string.status_bluetooth_off
            PendantBridge.Link.SCANNING -> R.string.status_searching
            PendantBridge.Link.CONNECTING -> R.string.status_connecting
            PendantBridge.Link.CONNECTED -> if (s.ready) R.string.status_recording else R.string.status_connecting
        }

        /** The mute ended by its cap: the one moment that owes a visible signal. */
        fun noticeResumed(context: Context) {
            channels(context)
            context.getSystemService(NotificationManager::class.java).notify(
                RESUMED_ID,
                Notification.Builder(context, CHANNEL_NOTICE)
                    .setSmallIcon(R.drawable.ic_stat_mic)
                    .setContentTitle(context.getString(R.string.app_name))
                    .setContentText(context.getString(R.string.notice_resumed))
                    .setAutoCancel(true)
                    .setContentIntent(openApp(context))
                    .build(),
            )
        }

        private fun channels(context: Context) {
            val m = context.getSystemService(NotificationManager::class.java)
            m.deleteNotificationChannel(CHANNEL_ONGOING_OLD)
            m.createNotificationChannel(
                NotificationChannel(CHANNEL_ONGOING, context.getString(R.string.channel_ongoing), NotificationManager.IMPORTANCE_DEFAULT).apply {
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                },
            )
            m.createNotificationChannel(NotificationChannel(CHANNEL_NOTICE, context.getString(R.string.channel_notices), NotificationManager.IMPORTANCE_DEFAULT))
        }

        private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

/** After a reboot, the pendant comes back on its own if the switch was on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        // A phone that died while its microphone was recording left the pendant paused.
        com.liveratti.digausted.recording.Mic.restorePendant(context)
        PendantService.sync(context)
    }
}
