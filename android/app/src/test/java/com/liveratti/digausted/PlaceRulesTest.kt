package com.liveratti.digausted

import android.location.LocationManager
import android.location.LocationRequest
import com.liveratti.digausted.recording.PlaceRules
import com.liveratti.digausted.recording.PlaceRules.Mode
import com.liveratti.digausted.recording.Places
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When the place is taken and how it is asked (2026-12-13): a user asked whether it goes by time
 * or by transcription, to pick how often, and for a mode that spares the battery.
 */
class PlaceRulesTest {
    private val min = 60_000L
    private val t0 = 1_796_626_080_000L

    @Test
    fun aConversationThatStartsAfterTheSplitAlwaysGetsAFix() {
        val split = 3 * min
        assertTrue("the first audio of all", PlaceRules.resumed(0L, t0, split))
        assertTrue(PlaceRules.resumed(t0, t0 + split, split))
        assertFalse(PlaceRules.resumed(t0, t0 + split - 1, split))
        // Resumed wins even if the last fix is seconds old.
        assertTrue(PlaceRules.due(resumed = true, nowMs = t0, lastSampleMs = t0 - 1_000, everyMs = 30 * min))
    }

    @Test
    fun whileAudioKeepsComingTheIntervalTheUserChoseDecides() {
        for (minutes in Places.EVERY_MINUTES) {
            val every = minutes * min
            assertFalse(PlaceRules.due(false, t0 + every - 1, t0, every))
            assertTrue(PlaceRules.due(false, t0 + every, t0, every))
        }
        assertTrue(Places.DEFAULT_EVERY_MINUTES in Places.EVERY_MINUTES)
    }

    @Test
    fun saverNeverTakesAStoredFixOlderThanTheInterval() {
        assertEquals(1 * min, PlaceRules.lastKnownWindowMs(Mode.SAVER, 1 * min))
        assertEquals(5 * min, PlaceRules.lastKnownWindowMs(Mode.SAVER, 5 * min))
        // Capped at the same freshness precise mode accepts as a fallback.
        assertEquals(Places.LAST_KNOWN_MS, PlaceRules.lastKnownWindowMs(Mode.SAVER, 30 * min))
        assertEquals(Places.LAST_KNOWN_MS, PlaceRules.lastKnownWindowMs(Mode.PRECISE, 1 * min))
    }

    @Test
    fun saverDoesNotWakeTheGpsWhileAnotherProviderExists() {
        val saver = PlaceRules.providers(Mode.SAVER)
        assertTrue(saver.indexOf(LocationManager.NETWORK_PROVIDER) < saver.indexOf(LocationManager.GPS_PROVIDER))
        val precise = PlaceRules.providers(Mode.PRECISE)
        assertTrue(precise.indexOf(LocationManager.GPS_PROVIDER) < precise.indexOf(LocationManager.NETWORK_PROVIDER))
        assertEquals(LocationRequest.QUALITY_LOW_POWER, PlaceRules.quality(Mode.SAVER))
        assertEquals(LocationRequest.QUALITY_HIGH_ACCURACY, PlaceRules.quality(Mode.PRECISE))
    }
}
