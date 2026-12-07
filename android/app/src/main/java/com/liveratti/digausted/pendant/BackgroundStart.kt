package com.liveratti.digausted.pendant

import android.app.Activity
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.liveratti.digausted.R

/**
 * Brings a screen up from the background when the pendant is tapped (0.8.0): the assistant,
 * this app or the one the user chose. Android blocks a background start without a word, so a
 * plain `startActivity` from the bridge did nothing on a user's phone even with «Display over
 * other apps» granted — since Android 15 that permission only counts while the app shows an
 * overlay window. Two ways in, by the screen's state:
 *
 * - Screen on and the overlay permission granted: a 1×1 invisible, untouchable overlay window is
 *   shown for a moment, which is what makes the start allowed, and the screen is started.
 * - Otherwise: a full-screen notification on a silent high-importance channel. With the screen
 *   off Android turns it on and opens [TapActivity] at once, which starts the screen asked for and
 *   closes; with the screen on and no overlay permission it shows as a banner the user can tap.
 */
object BackgroundStart {
    private const val TAG = "digausted.tap"
    private const val CHANNEL = "pendant_tap"
    private const val NOTICE_ID = 3
    private const val SETTLE_MS = 300L
    private const val OVERLAY_MS = 2_000L
    private val main = Handler(Looper.getMainLooper())

    fun launch(context: Context, target: Intent) {
        val app = context.applicationContext
        target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        main.post {
            val screenOn = app.getSystemService(PowerManager::class.java)?.isInteractive == true
            val locked = app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
            if (screenOn && !locked && Settings.canDrawOverlays(app) && withOverlay(app, target)) return@post
            fullScreen(app, target)
        }
    }

    private fun withOverlay(app: Context, target: Intent): Boolean {
        val wm = app.getSystemService(WindowManager::class.java) ?: return false
        val view = View(app)
        val params = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START }
        if (runCatching { wm.addView(view, params) }.isFailure) return false
        main.postDelayed({
            runCatching { app.startActivity(target) }.onFailure { Log.i(TAG, "start refused: ${it.message}") }
        }, SETTLE_MS)
        main.postDelayed({ runCatching { wm.removeView(view) } }, OVERLAY_MS)
        return true
    }

    private fun fullScreen(app: Context, target: Intent) {
        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, app.getString(R.string.channel_tap), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                enableVibration(false)
            },
        )
        val open = PendingIntent.getActivity(
            app, 7,
            Intent(app, TapActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                .putExtra(TapActivity.EXTRA_TARGET, target),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        nm.notify(
            NOTICE_ID,
            Notification.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_mic)
                .setContentTitle(app.getString(R.string.app_name))
                .setContentText(app.getString(R.string.tap_notice))
                .setCategory(Notification.CATEGORY_CALL)
                .setFullScreenIntent(open, true)
                .setContentIntent(open)
                .setAutoCancel(true)
                .setTimeoutAfter(15_000)
                .build(),
        )
    }

    fun clearNotice(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(NOTICE_ID)
    }
}

/**
 * Opened by [BackgroundStart]'s full-screen notification: over the lock screen, turning the
 * screen on, it asks to dismiss the keyguard, starts the screen the tap asked for and closes.
 */
class TapActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        BackgroundStart.clearNotice(this)
        @Suppress("DEPRECATION")
        val target = intent.getParcelableExtra<Intent>(EXTRA_TARGET)
        if (target == null) {
            finish()
            return
        }
        val keyguard = getSystemService(KeyguardManager::class.java)
        val go = {
            runCatching { startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            finish()
        }
        // The assistant shows over the lock screen by itself; another app needs the phone unlocked.
        val assistant = target.action in setOf("android.intent.action.VOICE_ASSIST", Intent.ACTION_ASSIST, Intent.ACTION_VOICE_COMMAND)
        if (!assistant && keyguard != null && keyguard.isKeyguardLocked) {
            keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = go()
                override fun onDismissCancelled() = finish()
                override fun onDismissError() = go()
            })
        } else {
            go()
        }
    }

    companion object {
        const val EXTRA_TARGET = "target"
    }
}
