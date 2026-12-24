package com.liveratti.digausted.pendant

import com.liveratti.digausted.recording.AudioStore
import com.liveratti.digausted.recording.OggOpus
import com.liveratti.digausted.recording.Places
import com.liveratti.digausted.recording.Usage

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelUuid
import android.os.PowerManager
import android.util.Log

private const val TAG = "digausted.pendant"

/**
 * The Omi pendant's BLE link, ported from an earlier, unpublished Android
 * client of the author's:
 * find the pendant, confirm the codec is Opus 20 ms (21) and refuse anything else
 * loudly, subscribe to audio, battery and the button, reassemble frames, cut ~30 s
 * chunks and put each on THIS PHONE'S DISK ([AudioStore]). What was removed in the
 * port: the uploader and every network path (ADR 0001: nothing leaves the phone).
 *
 * ⚠️⚠️ **It writes to the pendant only its own subscriptions (CCCD descriptors)
 * and the two settings the user sets by hand: the LED's brightness and a buzz of
 * the haptic motor** ([OmiSettings.WRITABLE], ADR 0005) — plus, only while the user
 * has the offline sync on, the clock and the storage commands ([OfflineSync.WRITABLE],
 * ADR 0006). No mic gain, and **no OTA, DFU or update door of any kind**;
 * `PendantLinkTest` walls the source.
 *
 * When the pendant stops answering — a lost GATT callback, a discovery that
 * never returns, an audio subscription nobody confirmed — [DiscoveryWatchdog]
 * asks again, rebuilds the link (filed as OURS), then gives up on screen. A
 * connection that never came up is a FAILED record with a backoff
 * ([ReconnectPolicy]), never a «caída».
 *
 * The pendant's offline storage (the audio it keeps while no phone is near) is
 * brought home by [OfflineSync] when the user turns it on; off, what the pendant
 * hears out of range stays on the pendant.
 *
 * Threading: every GATT callback hops onto [handler]; all state lives there.
 */
@SuppressLint("MissingPermission") // The host checks both permissions before start().
class PendantBridge(
    context: Context,
    private val settings: PendantSettings,
    private val store: AudioStore,
    private val onStatus: (Status) -> Unit,
    private val onResumedByCap: () -> Unit,
    /** The single tap's «voice assistant»: the host opens it, the bridge only asks. */
    private val onAssistant: () -> Unit = {},
    private val onOpen: (ButtonPolicy.Action) -> Unit = {},
    /** The buzz on the phone, when the user asked for it. */
    private val onPhoneBuzz: (List<Int>) -> Unit = {},
    /** The hours in which nothing is recorded, read again on every tick. */
    private val pauseWindows: () -> List<com.liveratti.digausted.transcription.TimeWindow> = { emptyList() },
    /** Whether a screen shows the status now; without one the counters are pushed far less. */
    private val watched: () -> Boolean = { true },
) {
    enum class Link { IDLE, BLUETOOTH_OFF, SCANNING, CONNECTING, CONNECTED }

    data class Status(
        val link: Link = Link.IDLE,
        val battery: Int? = null,
        val codecRefusal: CodecVerdict.Refused? = null,
        val mutedUntil: Long? = null,
        val framesForwarded: Int = 0,
        val lostNotifications: Int = 0,
        val lastAudioAt: Long? = null,
        val hasButton: Boolean = false,
        val dropsThisWeek: Int = 0,
        val absence: Absence = Absence.STOPPED,
        /** Audio confirmed subscribed (or not wanted, or the codec refused): [LinkReadiness]. */
        val ready: Boolean = false,
        /** This link's unanswered asks for discovery, on screen like the iPhone's. */
        val discoveryAttempts: Int = 0,
        /** Asked and relinked as often as allowed: the screen says it stopped insisting. */
        val discoveryGaveUp: Boolean = false,
        /** The pendant on its charger: true, false, or null when it does not say. */
        val charging: Boolean? = null,
        /** A pause by schedule in force (2026-12-06): when it ends, epoch ms. */
        val scheduledUntil: Long? = null,
        /** The offline sync's last word (ADR 0006); null when it never ran in this process. */
        val offline: OfflineView? = null,
    )

    private val app = context.applicationContext
    private val thread = HandlerThread("digausted.pendant").apply { start() }
    private val handler = Handler(thread.looper)
    private val adapter: BluetoothAdapter? = app.getSystemService(BluetoothManager::class.java)?.adapter

    // -- state, on `handler` only ------------------------------------------------
    private var running = false
    /** Set before this bridge closes the link on purpose, so the edge is filed as the USER's. */
    private var stopping = false
    private var bluetoothOff = false
    private var relinking = false
    private var gatt: BluetoothGatt? = null
    private var scanning: ScanCallback? = null
    private var audio: BluetoothGattCharacteristic? = null
    private var led: BluetoothGattCharacteristic? = null
    private var haptic: BluetoothGattCharacteristic? = null
    /** Whether a pause by schedule holds the audio now; decided on every tick. */
    private var scheduled = false
    private var scheduledUntil: Long? = null
    private var codecAccepted = false
    private var assembler = PacketAssembler()
    private val cutter = ChunkCutter()
    private val links = settings.loadLinks()
    private val mute = settings.loadMute()
    private var status = Status()

    /** GATT allows one operation in flight; this is the line they wait in, with a timeout. */
    private val ops = GattOps { System.currentTimeMillis() }
    private val discovery = DiscoveryWatchdog()
    private val reconnect = ReconnectPolicy()
    /** Whether the current gatt ever reached STATE_CONNECTED: a down without it is a FAILED attempt, never a drop. */
    private var everUp = false
    private var servicesSeen = false
    /** The audio CCCD as its own callback confirmed it — not as we asked for it. */
    private var audioSubscribed = false
    /** The audio subscription last written (on/off), so its confirmation can be read. */
    private var audioWant: Boolean? = null
    private var retryViaScan = false
    /** When the current link came up, to tell a link that held from one that keeps falling. */
    private var upAt = 0L

    /**
     * Held only while a short reconnect wait or one 30 s scan runs ([ReconnectPolicy]), with a timeout: a handler's
     * clock stops when the phone sleeps, and 5 s would become the minutes until something else wakes it.
     */
    private val waitLock: PowerManager.WakeLock? = app.getSystemService(PowerManager::class.java)
        ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "digausted:reconnect")?.apply { setReferenceCounted(false) }

    private var storageControl: BluetoothGattCharacteristic? = null
    /** Lazy: [com.liveratti.digausted.transcription.TranscriptionHost] reaches back into the host that builds this bridge. */
    private val offline by lazy {
        OfflineSync(
            app,
            store,
            com.liveratti.digausted.transcription.TranscriptionHost.of(app).transcripts,
            send = { bytes -> storageControl?.let { writeSetting(it, bytes) } },
            onView = { view -> publish(status.copy(offline = view)) },
        )
    }
    private val offlineTick = object : Runnable {
        override fun run() {
            offline.tick(silenced(System.currentTimeMillis()))
            if (offline.active) handler.postDelayed(this, OfflineSync.TICK_MS)
        }
    }

    private val retry = Runnable { connectOrScan(viaScan = retryViaScan) }
    private val scanTimeout = Runnable { onScanTimeout() }
    private val lookAround = Runnable { onLookAround() }
    private val readinessCheck = Runnable { checkReadiness() }

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            onTick()
            handler.postDelayed(this, TICK_MS)
        }
    }

    private val bluetoothState = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            handler.post {
                when (state) {
                    BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> radioOff()
                    BluetoothAdapter.STATE_ON -> { bluetoothOff = false; connectOrScan() }
                }
            }
        }
    }

    // -- the user's switch ----------------------------------------------------------------

    fun start() = handler.post {
        if (running) return@post
        running = true
        stopping = false
        app.registerReceiver(bluetoothState, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        checkSchedule(System.currentTimeMillis(), quiet = true)
        handler.postDelayed(tick, TICK_MS)
        connectOrScan()
    }

    /** «Usar el collar» off, or the service going away on the user's word. Nothing in hand is lost. */
    fun stop() = handler.post { stopNow() }

    /**
     * «Olvidar este collar»: stop, then let go of the pinned address, so the next
     * «Usar el collar» scans the room again. Done on this thread, after the stop,
     * so no scan result in flight can pin it back.
     */
    fun forget() = handler.post {
        stopNow()
        settings.address = null
        settings.deviceName = null
    }

    private fun stopNow() {
        if (!running) return
        stopping = true
        running = false
        handler.removeCallbacks(tick)
        cancelWait()
        handler.removeCallbacks(readinessCheck)
        try { app.unregisterReceiver(bluetoothState) } catch (_: Exception) {}
        stopScan()
        flushAndCut()
        if (status.link == Link.CONNECTED) {
            recordDown(LinkLedger.Cause.HIS_SWITCH, "stopped on the phone")
        }
        gatt?.disconnect()
        gatt?.close()
        clearLink()
        publish(status.copy(link = Link.IDLE))
    }

    /** The user moved the LED slider: written now when connected, and on every connect after. */
    fun applyLed() = handler.post { writeLed() }

    /** «Volver a grabar» from the user's screen. ⚠️ The screen can only END a mute, never start one. */
    fun unmute() = handler.post {
        if (mute.unmute(System.currentTimeMillis())) {
            settings.saveMute(mute)
            if (!scheduled) resumeAudio()
        }
    }

    // -- connection -------------------------------------------------------------------

    /**
     * Tries again in [delayMs]. [awake] keeps the phone awake so the wait is really that short:
     * only after a link that was up has just fallen, never while looking for an absent pendant.
     */
    private fun retryIn(delayMs: Long, viaScan: Boolean, awake: Boolean = false) {
        retryViaScan = viaScan
        handler.removeCallbacks(retry)
        handler.postDelayed(retry, delayMs)
        if (awake) runCatching { waitLock?.acquire(delayMs + 1_000L) }
    }

    private fun cancelWait() {
        handler.removeCallbacks(retry)
        if (waitLock?.isHeld == true) runCatching { waitLock?.release() }
    }

    private fun connectOrScan(viaScan: Boolean = false) {
        cancelWait()
        if (!running || gatt != null || scanning != null) return
        val adapter = adapter
        if (adapter == null || !adapter.isEnabled) {
            bluetoothOff = true
            publish(status.copy(link = Link.BLUETOOTH_OFF))
            return
        }
        val known = settings.address?.takeIf { BluetoothAdapter.checkBluetoothAddress(it) }
        if (known != null && !viaScan) {
            connect(adapter.getRemoteDevice(known), background = true)
            handler.removeCallbacks(lookAround)
            handler.postDelayed(lookAround, reconnect.passiveMs())
            return
        }
        val scanner = adapter.bluetoothLeScanner ?: return retryIn(reconnect.failed().delayMs, viaScan)
        // ⚠️ A scan after repeated failures looks for the SAME pendant (address
        // filter); only «Olvidar este collar» lets it pick another one.
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(Omi.AUDIO_SERVICE))
        if (known != null) filter.setDeviceAddress(known)
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handler.post {
                    if (scanning == null || gatt != null) return@post
                    stopScan()
                    if (known == null) {
                        settings.address = result.device.address
                        settings.deviceName = result.device.name
                    }
                    connect(result.device, background = false)
                }
            }
            override fun onScanFailed(errorCode: Int) {
                handler.post {
                    Log.i(TAG, "scan failed: $errorCode")
                    if (scanning == null) return@post
                    scanning = null
                    handler.removeCallbacks(scanTimeout)
                    // It used to stay here, looking like a search and searching nothing (0.12.0).
                    if (running && gatt == null) retryIn(reconnect.failed().delayMs, viaScan = false)
                }
            }
        }
        scanning = callback
        scanner.startScan(
            listOf(filter.build()),
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build(),
            callback,
        )
        handler.removeCallbacks(scanTimeout)
        handler.postDelayed(scanTimeout, SCAN_MS)
        // Awake for these 30 s, or the scan would stay on for as long as the phone sleeps. Only
        // with a pendant already known: these looks are minutes apart ([ReconnectPolicy.passiveMs]).
        if (settings.address != null) runCatching { waitLock?.acquire(SCAN_MS + 1_000L) }
        Usage.add(app, Usage.SCANS)
        publish(status.copy(link = Link.SCANNING))
    }

    /**
     * A scan is a short look, never a state (0.12.0): it used to run until the pendant came
     * back, hours of radio for a pendant left at home, and Android stops listening to a scan
     * that long anyway. A known pendant goes back to the passive wait; an unknown one is looked
     * for again after a pause.
     */
    private fun onScanTimeout() {
        if (scanning == null || gatt != null) return
        stopScan()
        if (settings.address != null) connectOrScan() else retryIn(SCAN_PAUSE_MS, viaScan = false)
    }

    /**
     * The passive wait has lasted a while without the pendant. Once in a while it is worth one
     * short scan: a pendant another phone has just let go of answered a scan in 3 s after minutes
     * of silence on the passive wait (seen 2026-12-13).
     */
    private fun onLookAround() {
        if (!running || everUp || gatt == null || status.link != Link.CONNECTING) return
        gatt?.close()
        clearLink()
        connectOrScan(viaScan = true)
    }

    private fun stopScan() {
        handler.removeCallbacks(scanTimeout)
        val callback = scanning ?: return
        scanning = null
        if (waitLock?.isHeld == true) runCatching { waitLock?.release() }
        try { adapter?.bluetoothLeScanner?.stopScan(callback) } catch (_: Exception) {}
    }

    /**
     * `autoConnect = true` for a pendant already known: the system completes the
     * connection whenever it comes back into range — the Android twin of iOS's
     * pending `connect`, and the whole background story.
     */
    private fun connect(device: BluetoothDevice, background: Boolean) {
        publish(status.copy(link = Link.CONNECTING))
        everUp = false
        gatt = device.connectGatt(app, background, callback, BluetoothDevice.TRANSPORT_LE)
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, gattStatus: Int, newState: Int) {
            handler.post {
                if (g !== gatt) return@post
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> onUp(g)
                    BluetoothProfile.STATE_DISCONNECTED -> onDown(g, gattStatus)
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, gattStatus: Int) {
            handler.post { if (g === gatt) g.discoverServices() }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, gattStatus: Int) {
            handler.post {
                if (g !== gatt) return@post
                // A failed discovery is not an answer: the watchdog's window runs out and it asks again.
                if (gattStatus != BluetoothGatt.GATT_SUCCESS) {
                    Log.i(TAG, "discovery failed: GATT $gattStatus")
                    return@post
                }
                servicesSeen = true
                onServices(g)
            }
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, gattStatus: Int,
        ) {
            handler.post {
                if (g !== gatt) return@post
                ops.done("read:${c.uuid}")
                if (gattStatus == BluetoothGatt.GATT_SUCCESS) {
                    onRead(c, value)
                } else {
                    // ⚠️ A failed READ is not a refused codec: nothing is claimed, and
                    // the watchdog asks again.
                    Log.i(TAG, "read ${c.uuid} failed: GATT $gattStatus")
                    if (c.uuid == OfflineSync.FIRMWARE_REVISION) offline.firmware(null)
                }
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, gattStatus: Int) {
            handler.post {
                if (g !== gatt) return@post
                ops.done("write:${c.uuid}")
                if (gattStatus != BluetoothGatt.GATT_SUCCESS) Log.i(TAG, "write ${c.uuid} failed: GATT $gattStatus")
                if (c.uuid == OmiStorage.TIME_WRITE && gattStatus == BluetoothGatt.GATT_SUCCESS) {
                    offline.clockWritten()
                    kickOffline()
                }
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, gattStatus: Int) {
            handler.post {
                if (g !== gatt) return@post
                val uuid = d.characteristic.uuid
                ops.done("cccd:$uuid")
                if (uuid == Omi.AUDIO_DATA) {
                    // Only the stack's own answer says the audio is subscribed.
                    audioSubscribed = gattStatus == BluetoothGatt.GATT_SUCCESS && audioWant == true
                    if (gattStatus != BluetoothGatt.GATT_SUCCESS) Log.w(TAG, "audio subscription failed: GATT $gattStatus")
                    else askPriority(g)
                    publish(status)
                }
                if (uuid == OmiStorage.CONTROL && gattStatus == BluetoothGatt.GATT_SUCCESS) {
                    offline.controlSubscribed()
                    kickOffline()
                }
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            // ⚠️ Copied before the hop: the stack may reuse the array.
            val bytes = value.copyOf()
            handler.post {
                if (g !== gatt) return@post
                when (c.uuid) {
                    Omi.AUDIO_DATA -> onAudio(bytes)
                    Omi.BATTERY_LEVEL -> bytes.firstOrNull()?.let { publish(status.copy(battery = it.toInt() and 0xFF)) }
                    OmiButton.EVENT -> onButton(bytes)
                    OmiSettings.CHARGING -> publish(status.copy(charging = OmiSettings.charging(bytes)))
                    OmiStorage.CONTROL -> {
                        offline.handle(bytes)
                        kickOffline()
                    }
                }
            }
        }
    }

    private fun onUp(g: BluetoothGatt) {
        everUp = true
        upAt = System.currentTimeMillis()
        handler.removeCallbacks(lookAround)
        reconnect.up()
        Usage.add(app, Usage.CONNECTS)
        links.up(upAt)
        settings.saveLinks(links)
        // A reconnect starts a fresh counter history: the firmware may have
        // rebooted, and a «gap» spanning a disconnect means nothing.
        assembler = PacketAssembler()
        discovery.newLink()
        publish(status.copy(link = Link.CONNECTED, discoveryAttempts = 0))
        // Every ask goes through the watchdog, the first one included: one door, one count.
        checkReadiness()
    }

    private fun onDown(g: BluetoothGatt, gattStatus: Int) {
        val wasUp = everUp
        val ours = relinking
        handler.removeCallbacks(readinessCheck)
        flushAndCut()
        val reason = if (bluetoothOff) "Bluetooth off on the phone" else "GATT $gattStatus"
        if (wasUp) {
            recordDown(LinkLedger.classify(stopping, relinking, bluetoothOff), reason)
        } else {
            // ⚠️⚠️ An attempt that never came up (Android's 133) is a FAILED
            // record, never a «caída»: «Caídas esta semana» counts links that
            // existed and were lost, nothing else.
            links.failed(System.currentTimeMillis(), reason)
            settings.saveLinks(links)
        }
        relinking = false
        g.close()
        clearLink()
        publish(status.copy(link = Link.CONNECTING))
        if (!running || bluetoothOff) return
        if (wasUp) {
            val wait = if (ours) 0L else reconnect.dropped(System.currentTimeMillis() - upAt)
            if (wait == 0L) connectOrScan() else retryIn(wait, viaScan = false, awake = true)
        } else {
            val plan = reconnect.failed()
            retryIn(plan.delayMs, plan.viaScan)
        }
    }

    /**
     * The discovery watchdog's turn (port of iOS `tickDiscovery`): on a connected
     * link that is not [LinkReadiness.ready], ask again, rebuild the link, or
     * give up — each one on screen.
     */
    private fun checkReadiness() {
        handler.removeCallbacks(readinessCheck)
        val g = gatt ?: return
        ops.expire()
        if (!running || stopping || status.link != Link.CONNECTED) return
        val now = System.currentTimeMillis()
        if (isReady(now)) {
            discovery.answered()
            if (!status.ready || status.discoveryGaveUp) publish(status.copy(discoveryGaveUp = false))
            return
        }
        when (val step = discovery.step(now)) {
            DiscoveryWatchdog.Step.Wait -> Unit
            is DiscoveryWatchdog.Step.Ask -> {
                publish(status.copy(discoveryAttempts = step.attempt, discoveryGaveUp = false))
                ask(g, step.attempt)
            }
            is DiscoveryWatchdog.Step.Relink -> {
                // Alive for the pendant, dead for us: rebuild it, filed as OURS.
                Log.i(TAG, "relink after ${step.afterAsks} unanswered asks")
                relinking = true
                g.disconnect()
                return
            }
            DiscoveryWatchdog.Step.GiveUp -> {
                if (!status.discoveryGaveUp) publish(status.copy(discoveryGaveUp = true))
                return
            }
        }
        handler.postDelayed(readinessCheck, CHECK_MS)
    }

    private fun isReady(now: Long): Boolean = LinkReadiness.ready(
        servicesSeen = servicesSeen,
        codecAccepted = codecAccepted,
        codecRefused = status.codecRefusal != null,
        muted = silenced(now),
        audioSubscribed = audioSubscribed,
    )

    /** The user's hold or a pause by schedule: either way no audio is wanted. */
    private fun silenced(now: Long): Boolean = mute.isMuted(now) || scheduled

    /** Rerun the whole chain: services, codec read, subscriptions. A stalled line goes with it. */
    private fun ask(g: BluetoothGatt, attempt: Int) {
        ops.clear()
        servicesSeen = false
        if (attempt == 1 && g.requestMtu(Omi.MTU)) return
        if (!g.discoverServices()) Log.i(TAG, "discoverServices refused to start")
    }

    private fun radioOff() {
        bluetoothOff = true
        cancelWait()
        handler.removeCallbacks(readinessCheck)
        stopScan()
        if (gatt != null) {
            flushAndCut()
            if (status.link == Link.CONNECTED) recordDown(LinkLedger.Cause.BLUETOOTH_OFF, "Bluetooth off on the phone")
            gatt?.close()
            clearLink()
        }
        publish(status.copy(link = Link.BLUETOOTH_OFF))
    }

    private fun recordDown(cause: LinkLedger.Cause, reason: String) {
        links.down(System.currentTimeMillis(), cause, reason)
        settings.saveLinks(links)
    }

    private fun clearLink() {
        offline.linkDropped()
        handler.removeCallbacks(offlineTick)
        handler.removeCallbacks(lookAround)
        storageControl = null
        gatt = null
        audio = null
        led = null
        haptic = null
        codecAccepted = false
        servicesSeen = false
        audioSubscribed = false
        audioWant = null
        ops.clear()
        status = status.copy(battery = null, hasButton = false, discoveryAttempts = 0, charging = null)
    }

    // -- discovery: reads and subscriptions, one at a time ----------------------------------

    private fun onServices(g: BluetoothGatt) {
        val audioService = g.getService(Omi.AUDIO_SERVICE)
        audio = audioService?.getCharacteristic(Omi.AUDIO_DATA)
        val codec = audioService?.getCharacteristic(Omi.CODEC)
        if (codec == null) {
            refuse(CodecVerdict.of(null) as CodecVerdict.Refused)
        } else {
            ops.enqueue("read:${codec.uuid}") { g.readCharacteristic(codec) }
        }
        g.getService(Omi.BATTERY_SERVICE)?.getCharacteristic(Omi.BATTERY_LEVEL)?.let { level ->
            ops.enqueue("read:${level.uuid}") { g.readCharacteristic(level) }
            subscribe(g, level, true)
        }
        g.getService(OmiButton.SERVICE)?.getCharacteristic(OmiButton.EVENT)?.let { event ->
            // ⚠️ Subscribed, never READ: a read returns the LAST event, and a
            // double tap from an hour ago would act on the talk the user is having now.
            subscribe(g, event, true)
            publish(status.copy(hasButton = true))
        }
        g.getService(OmiSettings.SERVICE)?.let { settingsService ->
            led = settingsService.getCharacteristic(OmiSettings.LED_DIM)
            settingsService.getCharacteristic(OmiSettings.CHARGING)?.let { charging ->
                ops.enqueue("read:${charging.uuid}") { g.readCharacteristic(charging) }
                subscribe(g, charging, true)
            }
        }
        haptic = g.getService(OmiSettings.HAPTIC_SERVICE)?.getCharacteristic(OmiSettings.HAPTIC)
        writeLed()
        if (settings.offlineSync) prepareOffline(g)
    }

    /**
     * ADR 0006, only with the user's switch on: read the firmware revision (it picks the dialect),
     * set the pendant's clock (its storage records nothing without one) and subscribe to the
     * storage control. The run starts once all three answered and the audio is not paused.
     */
    private fun prepareOffline(g: BluetoothGatt) {
        val revision = g.getService(OfflineSync.DEVICE_INFO)?.getCharacteristic(OfflineSync.FIRMWARE_REVISION)
        if (revision != null) ops.enqueue("read:${revision.uuid}") { g.readCharacteristic(revision) } else offline.firmware(null)
        g.getService(OmiStorage.TIME_SERVICE)?.getCharacteristic(OmiStorage.TIME_WRITE)?.let {
            writeSetting(it, OmiStorage.timeSyncValue(System.currentTimeMillis() / 1000.0))
        }
        storageControl = g.getService(OmiStorage.SERVICE)?.getCharacteristic(OmiStorage.CONTROL)
        storageControl?.let { subscribe(g, it, true) }
    }

    private fun kickOffline() {
        handler.removeCallbacks(offlineTick)
        handler.post(offlineTick)
    }

    /** The user flipped the Bluetooth saver: asked of the link in use now. */
    fun applyPriority() = handler.post { gatt?.let { if (audioSubscribed) askPriority(it, undo = true) } }

    /**
     * With the user's Bluetooth saver on (off by default, 0.12.0), asks Android for its low-power
     * connection: the radio meets the pendant about 10 times a second instead of 20–30 and takes
     * several audio packets each time. A request between the two radios, nothing is written to
     * the pendant, which may refuse it. Not while the offline sync wants the speed.
     */
    private fun askPriority(g: BluetoothGatt, undo: Boolean = false) {
        if (settings.bluetoothSaver && !settings.offlineSync) {
            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER)
        } else if (undo) {
            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED)
        }
    }

    // -- the two settings the user writes by hand (ADR 0005) ---------------------------------

    private fun writeLed() {
        val level = settings.ledLevel
        if (level == PendantSettings.LED_UNTOUCHED) return
        led?.let { writeSetting(it, OmiSettings.led(level)) }
    }

    /** The answer to a gesture: on the pendant and/or the phone, as the user chose. */
    private fun buzz(kind: Feedback.Kind) {
        val pulses = Feedback.pulses(kind)
        if (settings.vibratePhone) onPhoneBuzz(pulses)
        if (!settings.vibratePendant) return
        val c = haptic ?: return
        var at = 0L
        for (p in pulses) {
            handler.postDelayed({ if (haptic === c) writeSetting(c, OmiSettings.pulse(p)) }, at)
            at += Feedback.millis(p) + Feedback.GAP_MS
        }
    }

    /**
     * ⚠️ The ONE door for a characteristic write: only to [OmiSettings.WRITABLE], and to
     * [OfflineSync.WRITABLE] only while the user has the offline sync on.
     */
    private fun writeSetting(c: BluetoothGattCharacteristic, value: ByteArray) {
        if (c.uuid !in OmiSettings.WRITABLE && !(settings.offlineSync && c.uuid in OfflineSync.WRITABLE)) return
        val g = gatt ?: return
        ops.enqueue("write:${c.uuid}") {
            g.writeCharacteristic(c, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothGatt.GATT_SUCCESS
        }
    }

    private fun onRead(c: BluetoothGattCharacteristic, value: ByteArray?) {
        when (c.uuid) {
            OfflineSync.FIRMWARE_REVISION -> {
                offline.firmware(value?.toString(Charsets.UTF_8))
                kickOffline()
            }
            Omi.CODEC -> when (val verdict = CodecVerdict.of(value)) {
                CodecVerdict.Accepted -> {
                    codecAccepted = true
                    publish(status.copy(codecRefusal = null))
                    subscribeAudioIfWanted()
                }
                is CodecVerdict.Refused -> refuse(verdict)
            }
            Omi.BATTERY_LEVEL -> value?.firstOrNull()?.let { publish(status.copy(battery = it.toInt() and 0xFF)) }
            OmiSettings.CHARGING -> publish(status.copy(charging = OmiSettings.charging(value)))
        }
    }

    private fun refuse(verdict: CodecVerdict.Refused) {
        codecAccepted = false
        Log.w(TAG, "codec refused: ${verdict.reason}")
        publish(status.copy(codecRefusal = verdict))
    }

    /** Returns whether a subscription was put in line. */
    private fun subscribeAudioIfWanted(): Boolean {
        val g = gatt ?: return false
        val c = audio ?: return false
        if (!codecAccepted || silenced(System.currentTimeMillis())) return false
        subscribe(g, c, true)
        return true
    }

    /** The ONE kind of write this bridge makes: its own subscription, on or off. */
    private fun subscribe(g: BluetoothGatt, c: BluetoothGattCharacteristic, on: Boolean) {
        ops.enqueue("cccd:${c.uuid}") {
            g.setCharacteristicNotification(c, on)
            if (c.uuid == Omi.AUDIO_DATA) { audioWant = on; audioSubscribed = false }
            val cccd = c.getDescriptor(Omi.CCCD) ?: return@enqueue false
            val value = if (on) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            g.writeDescriptor(cccd, value) == BluetoothGatt.GATT_SUCCESS
        }
    }

    // -- audio -------------------------------------------------------------------------------

    private fun onAudio(notification: ByteArray) {
        // In-flight notifications after the user's hold are dropped, never forwarded: a
        // mute that leaks its first second is not a mute.
        if (silenced(System.currentTimeMillis())) return
        val now = System.currentTimeMillis()
        for (frame in assembler.ingest(notification)) {
            cutter.append(frame, now / 1000.0)?.let(::file)
        }
        status = status.copy(
            framesForwarded = assembler.framesCompleted,
            lostNotifications = assembler.lostNotifications,
            lastAudioAt = now,
        )
        // 50 notifications a second: the counters are pushed at most once a second, and with no
        // screen showing them only the 10 s tick speaks (0.12.0).
        if (now - lastAudioPush >= (if (watched()) 1_000L else TICK_MS)) {
            lastAudioPush = now
            publish(status)
        }
    }

    private var lastAudioPush = 0L

    private fun flushAndCut() {
        assembler.flushPending()?.let { cutter.append(it, System.currentTimeMillis() / 1000.0)?.let(::file) }
        cutter.cut()?.let(::file)
    }

    /** On disk, durably, before anything else may look at it. */
    private fun file(chunk: ChunkCutter.Chunk) {
        val ok = synchronized(store) { store.file(chunk) }
        if (!ok) Log.w(TAG, "a chunk did not reach the disk whole")
        val startMs = Math.round(chunk.startedAt * 1000)
        val heardMs = chunk.packets.sumOf { OggOpus.samples48k(it).toLong() } / 48
        Places.of(app).onChunk(startMs, startMs + heardMs)
        com.liveratti.digausted.transcription.SpeechMarker.onChunk(app)
        com.liveratti.digausted.drive.DriveJob.afterAudio(app)
    }

    private fun onTick() {
        val now = System.currentTimeMillis()
        Usage.cpu(app)
        cutter.cutIfStale(now / 1000.0)?.let(::file)
        checkReadiness()
        if (mute.expireIfDue(now) == Mute.EndedBy.CAP) {
            settings.saveMute(mute)
            if (!scheduled) resumeAudio()
            // ⚠️ The one moment that owes the user a signal the user can see: a resume nobody
            // was told about is the failure the design forbids.
            onResumedByCap()
        }
        checkSchedule(now)
        if (settings.offlineSync && status.link == Link.CONNECTED) kickOffline()
        publish(status)
    }

    /** A pause by schedule begins or ends on the tick after its minute (≤ 10 s late). */
    private fun checkSchedule(now: Long, quiet: Boolean = false) {
        val windows = pauseWindows()
        val inside = com.liveratti.digausted.transcription.PauseWindows.active(windows, now) != null
        scheduledUntil = if (inside) com.liveratti.digausted.transcription.PauseWindows.endOf(windows, now) else null
        if (inside == scheduled) return
        if (quiet) {
            scheduled = inside
            return
        }
        if (inside) {
            // What was heard before the pause is on disk before the pause is anything.
            flushAndCut()
            scheduled = true
            pauseAudio()
            buzz(Feedback.Kind.PAUSED_BY_SCHEDULE)
        } else {
            scheduled = false
            if (!mute.isMuted(now)) {
                resumeAudio()
                buzz(Feedback.Kind.RESUMED)
            }
        }
    }

    // -- the button ----------------------------------------------------------------------------

    private fun onButton(data: ByteArray) {
        val event = OmiButton.decode(data) ?: run {
            Log.i(TAG, "unknown button payload (${data.size} bytes)")
            return
        }
        when (ButtonPolicy.action(event, settings.holdMutes, settings.singleTap)) {
            ButtonPolicy.Action.TOGGLE_MUTE -> {
                val now = System.currentTimeMillis()
                // Everything before the hold is kept (not retroactive).
                if (!mute.isMuted(now)) flushAndCut()
                val muted = mute.hold(now, settings.muteCapMinutes)
                settings.saveMute(mute)
                if (muted) pauseAudio() else if (!scheduled) resumeAudio()
                buzz(if (muted) Feedback.Kind.MUTED else Feedback.Kind.RESUMED)
            }
            ButtonPolicy.Action.END_CONVERSATION -> {
                // The words before the tap are on disk before the tap is anything.
                cutter.cut()?.let(::file)
                synchronized(store) { store.endConversation(System.currentTimeMillis()) }
                buzz(Feedback.Kind.CONVERSATION_ENDED)
            }
            ButtonPolicy.Action.ASSISTANT -> {
                buzz(Feedback.Kind.SINGLE)
                onAssistant()
            }
            ButtonPolicy.Action.OPEN_SELF, ButtonPolicy.Action.OPEN_APP -> {
                buzz(Feedback.Kind.SINGLE)
                onOpen(ButtonPolicy.action(event, settings.holdMutes, settings.singleTap))
            }
            ButtonPolicy.Action.NOTHING -> Unit
        }
    }

    private fun pauseAudio() {
        val g = gatt
        val c = audio
        if (g != null && c != null) subscribe(g, c, false)
        if (settings.offlineSync) kickOffline() // nothing is read from the pendant during a pause
        publish(status)
    }

    private fun resumeAudio() {
        // The counter jump across a stretch we did not listen to is not loss.
        assembler.resync()
        if (subscribeAudioIfWanted() && status.link == Link.CONNECTED) {
            // The resubscribe is an ask the watchdog holds: if its answer is
            // lost, the link is asked again instead of staying silent.
            discovery.asked(System.currentTimeMillis())
            handler.postDelayed(readinessCheck, CHECK_MS)
        }
        publish(status)
    }

    private fun publish(next: Status) {
        val now = System.currentTimeMillis()
        val n = next.copy(
            mutedUntil = mute.until?.takeIf { mute.isMuted(now) },
            dropsThisWeek = links.drops(now),
            absence = Absence.at(now, links, mute),
        )
        status = n.copy(
            scheduledUntil = if (scheduled) scheduledUntil ?: now else null,
            ready = n.link == Link.CONNECTED && LinkReadiness.ready(
                servicesSeen = servicesSeen,
                codecAccepted = codecAccepted,
                codecRefused = n.codecRefusal != null,
                muted = silenced(now),
                audioSubscribed = audioSubscribed,
            ),
        )
        onStatus(status)
    }

    companion object {
        private const val TICK_MS = 10_000L
        /** How often the watchdog looks while a link is not ready (its window is 8 s). */
        private const val CHECK_MS = 2_000L
        /** One look around for the pendant, and the pause between two when none is known yet. */
        private const val SCAN_MS = 30_000L
        private const val SCAN_PAUSE_MS = 30_000L
    }
}
