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
        if (!host.settings.shouldRun()) {
            host.refresh()
            stopSelf()
            return START_NOT_STICKY
        }
        channels(this)
        startForeground(ONGOING_ID, notification(describe(host.status)), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        host.onServiceStatus = { s ->
            val text = describe(s)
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
        .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
        .setContentTitle(getString(R.string.app_name))
        .setContentText(text)
        .setOngoing(true)
        .setContentIntent(openApp(this))
        .build()

    companion object {
        private const val CHANNEL_ONGOING = "pendant"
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

        fun describe(s: PendantBridge.Status): String {
            if (s.mutedUntil != null) return "Silenciado"
            val link = when (s.link) {
                PendantBridge.Link.IDLE -> "Apagado"
                PendantBridge.Link.BLUETOOTH_OFF -> "El Bluetooth está apagado"
                PendantBridge.Link.SCANNING -> "Buscando el collar"
                PendantBridge.Link.CONNECTING -> "Conectando con el collar"
                PendantBridge.Link.CONNECTED -> if (s.ready) "Grabando del collar" else "Conectando con el collar"
            }
            return link + (s.battery?.let { " · batería $it %" } ?: "")
        }

        /** The mute ended by its cap: the one moment that owes a visible signal. */
        fun noticeResumed(context: Context) {
            channels(context)
            context.getSystemService(NotificationManager::class.java).notify(
                RESUMED_ID,
                Notification.Builder(context, CHANNEL_NOTICE)
                    .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                    .setContentTitle(context.getString(R.string.app_name))
                    .setContentText("El collar vuelve a grabar.")
                    .setAutoCancel(true)
                    .setContentIntent(openApp(context))
                    .build(),
            )
        }

        private fun channels(context: Context) {
            val m = context.getSystemService(NotificationManager::class.java)
            m.createNotificationChannel(NotificationChannel(CHANNEL_ONGOING, "Collar conectado", NotificationManager.IMPORTANCE_LOW))
            m.createNotificationChannel(NotificationChannel(CHANNEL_NOTICE, "Avisos del collar", NotificationManager.IMPORTANCE_DEFAULT))
        }

        private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

/** After a reboot, the pendant comes back on its own if the switch was on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) PendantService.sync(context)
    }
}
