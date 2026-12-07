package com.liveratti.digausted

import com.liveratti.digausted.drive.DriveLedger
import com.liveratti.digausted.pendant.ButtonPolicy
import com.liveratti.digausted.pendant.OmiButton
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 0.8.0: the single tap opens apps, and the ledger keeps when a file reached Drive. */
class ReleaseEightTest {
    @Test
    fun singleTapOpensThisAppOrAnother() {
        assertEquals(ButtonPolicy.Action.OPEN_SELF, ButtonPolicy.action(OmiButton.Event.SINGLE_TAP, true, ButtonPolicy.SingleTap.OPEN_SELF))
        assertEquals(ButtonPolicy.Action.OPEN_APP, ButtonPolicy.action(OmiButton.Event.SINGLE_TAP, true, ButtonPolicy.SingleTap.OPEN_APP))
        // The double tap keeps its job whatever the single tap does.
        assertEquals(ButtonPolicy.Action.END_CONVERSATION, ButtonPolicy.action(OmiButton.Event.DOUBLE_TAP, true, ButtonPolicy.SingleTap.OPEN_APP))
    }

    @Test
    fun ledgerKeepsTheUploadTimeAcrossReads() {
        val file = File(Files.createTempDirectory("eight").toFile(), "ledger.json")
        val ledger = DriveLedger(file)
        assertEquals(0L, ledger.uploadedAt("2026-12-07/places.csv"))
        ledger.setFile("2026-12-07/places.csv", "id1", "fp1", at = 1_765_000_000_000L)
        assertEquals(1_765_000_000_000L, DriveLedger(file).uploadedAt("2026-12-07/places.csv"))
    }
}
