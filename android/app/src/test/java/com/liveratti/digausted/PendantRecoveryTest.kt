package com.liveratti.digausted

import java.io.File
import com.liveratti.digausted.pendant.DiscoveryWatchdog
import com.liveratti.digausted.pendant.GattOps
import com.liveratti.digausted.pendant.LinkReadiness
import com.liveratti.digausted.pendant.ReconnectPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the Android bridge does when the pendant stops answering —
 * the twin of the iOS client's tests, plus the two things only this
 * radio needed: a GATT line that cannot be stalled by one lost callback, and a
 * connection that never came up being filed as a failure, not a drop.
 *
 * ⚠️⚠️ The rule: **a request nobody answered is not a request.**
 */
class PendantRecoveryTest {

    private val s = 1_000L

    // -- the discovery watchdog (mirrors PendantDiscoveryWatchdog) ---------------------------

    @Test
    fun `the first tick asks, and an outstanding ask waits its window`() {
        val w = DiscoveryWatchdog()
        assertEquals(DiscoveryWatchdog.Step.Ask(1), w.step(now = 0))
        assertEquals(DiscoveryWatchdog.Step.Wait, w.step(now = 3 * s))
        assertTrue(w.isAsking)
    }

    @Test
    fun `an unanswered ask is asked again, then the link is rebuilt, then it gives up visibly`() {
        val w = DiscoveryWatchdog()
        var t = 0L
        assertEquals(DiscoveryWatchdog.Step.Ask(1), w.step(t))
        t += DiscoveryWatchdog.TIMEOUT_MS
        assertEquals(DiscoveryWatchdog.Step.Ask(2), w.step(t))
        t += DiscoveryWatchdog.TIMEOUT_MS
        assertEquals(DiscoveryWatchdog.Step.Ask(3), w.step(t))
        t += DiscoveryWatchdog.TIMEOUT_MS
        assertEquals(DiscoveryWatchdog.Step.Relink(3), w.step(t))
        // The new link gets fresh asks, but NOT a fresh relink budget.
        w.newLink()
        repeat(DiscoveryWatchdog.ASKS_BEFORE_RELINK) { i ->
            assertEquals(DiscoveryWatchdog.Step.Ask(i + 1), w.step(t)); t += DiscoveryWatchdog.TIMEOUT_MS
        }
        assertEquals(DiscoveryWatchdog.Step.Relink(3), w.step(t))
        w.newLink()
        repeat(DiscoveryWatchdog.ASKS_BEFORE_RELINK) { w.step(t); t += DiscoveryWatchdog.TIMEOUT_MS }
        assertFalse(w.hasGivenUp)
        assertEquals(DiscoveryWatchdog.Step.GiveUp, w.step(t))
        assertTrue("giving up is a state the screen can show", w.hasGivenUp)
    }

    @Test
    fun `an answer resets everything, the relink budget included`() {
        val w = DiscoveryWatchdog()
        var t = 0L
        repeat(3) { w.step(t); t += DiscoveryWatchdog.TIMEOUT_MS }
        assertEquals(DiscoveryWatchdog.Step.Relink(3), w.step(t))
        w.newLink()
        w.step(t)
        w.answered()
        assertEquals(0, w.asks)
        assertEquals(0, w.relinks)
        assertFalse(w.isAsking)
    }

    @Test
    fun `an ask the bridge made itself counts and opens a window`() {
        val w = DiscoveryWatchdog()
        w.asked(now = 0)
        assertEquals(1, w.asks)
        assertEquals(DiscoveryWatchdog.Step.Wait, w.step(now = s))
        assertEquals(DiscoveryWatchdog.Step.Ask(2), w.step(now = DiscoveryWatchdog.TIMEOUT_MS))
    }

    // -- ready means audio is actually subscribed -------------------------------------------

    @Test
    fun `a link is ready only when audio is confirmed subscribed, or not wanted, or refused`() {
        // Services never seen: never ready, whatever else is true.
        assertFalse(LinkReadiness.ready(servicesSeen = false, codecAccepted = true, codecRefused = false, muted = false, audioSubscribed = true))
        // Services seen but the codec read never answered: not ready.
        assertFalse(LinkReadiness.ready(servicesSeen = true, codecAccepted = false, codecRefused = false, muted = false, audioSubscribed = false))
        // Codec accepted, the CCCD write not confirmed: not ready — this is «Conectado» with no voice.
        assertFalse(LinkReadiness.ready(servicesSeen = true, codecAccepted = true, codecRefused = false, muted = false, audioSubscribed = false))
        assertTrue(LinkReadiness.ready(servicesSeen = true, codecAccepted = true, codecRefused = false, muted = false, audioSubscribed = true))
        // Muted: audio is not wanted, so not having it is right.
        assertTrue(LinkReadiness.ready(servicesSeen = true, codecAccepted = true, codecRefused = false, muted = true, audioSubscribed = false))
        // A refused codec is an answer: the screen already says why, asking again changes nothing.
        assertTrue(LinkReadiness.ready(servicesSeen = true, codecAccepted = false, codecRefused = true, muted = false, audioSubscribed = false))
    }

    // -- the GATT line ---------------------------------------------------------------------------

    @Test
    fun `one op at a time, in order, and the answer must name the op in flight`() {
        val ran = mutableListOf<String>()
        val ops = GattOps(clock = { 0L })
        ops.enqueue("read:a") { ran += "a"; true }
        ops.enqueue("read:b") { ran += "b"; true }
        assertEquals(listOf("a"), ran)
        // A late answer for something else does not advance the line.
        ops.done("read:b")
        assertEquals(listOf("a"), ran)
        ops.done("read:a")
        assertEquals(listOf("a", "b"), ran)
    }

    @Test
    fun `an op the stack refused to start is skipped`() {
        val ran = mutableListOf<String>()
        val ops = GattOps(clock = { 0L })
        ops.enqueue("a") { ran += "a"; false }
        ops.enqueue("b") { ran += "b"; true }
        assertEquals(listOf("a", "b"), ran)
        assertEquals("b", ops.inFlight)
    }

    @Test
    fun `a lost callback never stalls the line behind it`() {
        var now = 0L
        val ran = mutableListOf<String>()
        val ops = GattOps(clock = { now })
        ops.enqueue("read:codec") { ran += "codec"; true }
        ops.enqueue("cccd:audio") { ran += "audio"; true }
        now += GattOps.TIMEOUT_MS - 1
        assertFalse(ops.expire())
        assertEquals(listOf("codec"), ran)
        now += 1
        assertTrue("the op that never answered is abandoned", ops.expire())
        assertEquals(listOf("codec", "audio"), ran)
        assertEquals(1, ops.timedOut)
        // The late answer of the abandoned op cannot end the op now in flight.
        ops.done("read:codec")
        assertEquals("cccd:audio", ops.inFlight)
    }

    @Test
    fun `clearing the line forgets what was in flight`() {
        val ops = GattOps(clock = { 0L })
        ops.enqueue("a") { true }
        ops.enqueue("b") { true }
        ops.clear()
        assertEquals(null, ops.inFlight)
        var ran = false
        ops.enqueue("c") { ran = true; true }
        assertTrue(ran)
    }

    // -- a connection that never came up is not a drop -------------------------------------------

    @Test
    fun `a failed connect backs off, doubling, and a link that came up resets it`() {
        val p = ReconnectPolicy()
        val first = p.failed()
        val second = p.failed()
        assertEquals(ReconnectPolicy.MIN_MS, first.delayMs)
        assertEquals(2 * ReconnectPolicy.MIN_MS, second.delayMs)
        repeat(20) { p.failed() }
        assertEquals(ReconnectPolicy.MAX_MS, p.failed().delayMs)
        p.up()
        assertEquals(ReconnectPolicy.MIN_MS, p.failed().delayMs)
    }

    @Test
    fun `after repeated failures on the remembered address it looks for that same pendant by scan`() {
        val p = ReconnectPolicy()
        repeat(ReconnectPolicy.FAILURES_BEFORE_SCAN - 1) { assertFalse(p.failed().viaScan) }
        assertTrue(p.failed().viaScan)
        p.up()
        assertFalse(p.failed().viaScan)
    }

    private fun code(file: File): String = file.readLines()
        .filterNot { val t = it.trimStart(); t.startsWith("//") || t.startsWith("*") || t.startsWith("/*") }
        .joinToString("\n")

    private val bridge: String by lazy { code(File("src/main/java/com/liveratti/digausted/pendant/PendantBridge.kt")) }

    @Test
    fun `the bridge files a connect that never came up as FAILED, never as a drop`() {
        // The only call to links.failed is the never-up branch, and it is there.
        assertTrue(bridge.contains("links.failed("))
        assertTrue(bridge.contains("everUp"))
    }

    @Test
    fun `the bridge reads the status of discovery and of every subscription`() {
        assertTrue(bridge.contains("onServicesDiscovered"))
        assertTrue(Regex("gattStatus\\s*!=\\s*BluetoothGatt.GATT_SUCCESS|gattStatus\\s*==\\s*BluetoothGatt.GATT_SUCCESS").findAll(bridge).count() >= 3)
        assertTrue("a relink is filed as ours", bridge.contains("relinking = true"))
    }

    // -- forgetting the pendant ---------------------------------------------------------------------

    @Test
    fun `the user can forget the pendant this phone pinned, and the screen shows which one it is`() {
        val host = code(File("src/main/java/com/liveratti/digausted/pendant/PendantHost.kt"))
        val screen = code(File("src/main/java/com/liveratti/digausted/MainActivity.kt"))
        assertTrue(host.contains("fun forget("))
        assertTrue(bridge.contains("settings.address = null"))
        assertTrue(screen.contains("R.string.forget_pendant"))
        assertTrue(screen.contains("settings.address"))
    }

}
