package com.liveratti.digausted.pendant

import android.content.Context
import android.content.pm.PackageManager

/**
 * The pendant choices on this phone, and the two ledgers that must survive a
 * relaunch. SharedPreferences: small, local, never backed up off the phone
 * (`android:allowBackup="false"`, ADR 0001).
 */
class PendantSettings(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** «Usar el collar». ⚠️ Off unless the user turned it on. */
    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, PendantSwitch.DEFAULT_ENABLED)
        set(value) { prefs.edit().putBoolean(KEY_ENABLED, value).apply() }

    /** «Mantener presionado: Silenciar», default on. */
    var holdMutes: Boolean
        get() = prefs.getBoolean(KEY_HOLD_MUTES, true)
        set(value) { prefs.edit().putBoolean(KEY_HOLD_MUTES, value).apply() }

    var muteCapMinutes: Int
        get() = prefs.getInt(KEY_CAP, Mute.DEFAULT_CAP).let { if (it in Mute.CAPS) it else Mute.DEFAULT_CAP }
        set(value) { prefs.edit().putInt(KEY_CAP, if (value in Mute.CAPS) value else Mute.DEFAULT_CAP).apply() }

    /** The pendant once seen, so a restart connects straight to it instead of scanning the room. */
    var address: String?
        get() = prefs.getString(KEY_ADDRESS, null)
        set(value) { prefs.edit().putString(KEY_ADDRESS, value).apply() }

    /** The pendant's advertised name when it was pinned, so the screen can say which one. */
    var deviceName: String?
        get() = prefs.getString(KEY_NAME, null)
        set(value) { prefs.edit().putString(KEY_NAME, value).apply() }

    /** The pendant's LED, 0–100; -1 leaves whatever the pendant has (2026-12-06). */
    var ledLevel: Int
        get() = prefs.getInt(KEY_LED, LED_UNTOUCHED).let { if (it in 0..100) it else LED_UNTOUCHED }
        set(value) { prefs.edit().putInt(KEY_LED, if (value in 0..100) value else LED_UNTOUCHED).apply() }

    /** A buzz on the pendant for every gesture it takes. Off unless the user turns it on. */
    var vibratePendant: Boolean
        get() = prefs.getBoolean(KEY_VIBRATE_PENDANT, false)
        set(value) { prefs.edit().putBoolean(KEY_VIBRATE_PENDANT, value).apply() }

    /** The same buzz on the phone. */
    var vibratePhone: Boolean
        get() = prefs.getBoolean(KEY_VIBRATE_PHONE, false)
        set(value) { prefs.edit().putBoolean(KEY_VIBRATE_PHONE, value).apply() }

    /** What a single tap does; nothing unless the user chose. */
    var singleTap: ButtonPolicy.SingleTap
        get() = ButtonPolicy.SingleTap.entries.firstOrNull { it.name == prefs.getString(KEY_SINGLE_TAP, null) } ?: ButtonPolicy.SingleTap.NOTHING
        set(value) { prefs.edit().putString(KEY_SINGLE_TAP, value.name).apply() }

    /** The app a single tap opens when its job is «Open an app» (0.8.0). */
    var tapPackage: String?
        get() = prefs.getString(KEY_TAP_PACKAGE, null)
        set(value) { prefs.edit().putString(KEY_TAP_PACKAGE, value).apply() }

    /**
     * «Traer lo que el collar guardó»: set the pendant's clock on every connect (its offline
     * storage records nothing without one) and bring home what it kept while no phone was near
     * (ADR 0006). Off unless the user turns it on.
     */
    var offlineSync: Boolean
        get() = prefs.getBoolean(KEY_OFFLINE_SYNC, false)
        set(value) { prefs.edit().putBoolean(KEY_OFFLINE_SYNC, value).apply() }

    /** Android's low-power connection for the pendant (0.12.0). Off until a real pendant has shown it loses nothing. */
    var bluetoothSaver: Boolean
        get() = prefs.getBoolean(KEY_BLUETOOTH_SAVER, false)
        set(value) { prefs.edit().putBoolean(KEY_BLUETOOTH_SAVER, value).apply() }

    fun loadLinks(): LinkLedger = LinkLedger.fromJson(prefs.getString(KEY_LINKS, null))
    fun saveLinks(ledger: LinkLedger) { prefs.edit().putString(KEY_LINKS, ledger.toJson()).apply() }
    fun loadMute(): Mute = Mute.fromJson(prefs.getString(KEY_MUTE, null))
    fun saveMute(mute: Mute) { prefs.edit().putString(KEY_MUTE, mute.toJson()).apply() }

    /** Whether the Bluetooth permissions are granted right now — read, never assumed. */
    fun granted(): Boolean = PendantSwitch.PERMISSIONS.all {
        app.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    fun shouldRun(): Boolean = PendantSwitch.shouldRun(enabled, granted())

    companion object {
        private const val PREFS = "digausted.pendant"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_HOLD_MUTES = "holdMutes"
        private const val KEY_CAP = "muteCapMinutes"
        private const val KEY_ADDRESS = "address"
        private const val KEY_NAME = "deviceName"
        private const val KEY_LINKS = "links"
        private const val KEY_MUTE = "mute"
        private const val KEY_LED = "ledLevel"
        private const val KEY_VIBRATE_PENDANT = "vibratePendant"
        private const val KEY_VIBRATE_PHONE = "vibratePhone"
        private const val KEY_SINGLE_TAP = "singleTap"
        private const val KEY_TAP_PACKAGE = "tapPackage"
        private const val KEY_OFFLINE_SYNC = "offlineSync"
        private const val KEY_BLUETOOTH_SAVER = "bluetoothSaver"
        const val LED_UNTOUCHED = -1
    }
}
