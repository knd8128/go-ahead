package com.liveratti.digausted

import com.liveratti.digausted.drive.DriveApi
import com.liveratti.digausted.drive.DriveError
import com.liveratti.digausted.drive.DriveLedger
import com.liveratti.digausted.drive.DrivePlan
import com.liveratti.digausted.drive.DriveSync
import com.liveratti.digausted.drive.HttpDrive
import com.liveratti.digausted.drive.Planned
import com.liveratti.digausted.recording.AudioStore
import com.liveratti.digausted.transcription.Conversation
import com.liveratti.digausted.transcription.Conversations
import com.liveratti.digausted.transcription.Segment
import com.liveratti.digausted.transcription.Untranscribed
import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.time.ZoneId

/** The Drive copy (ADR 0001 follow-up): what is planned, what is uploaded, and the HTTP calls. */
class DriveTest {
    private val zone = ZoneId.of("America/Mexico_City")
    private val t0 = 1_764_547_500_000L // 2025-11-30 18:05 in Mexico City
    private fun conv(start: Long, end: Long) = Conversation(listOf(Segment(start, end, "hola")))

    /** A Drive in memory: folders and files by id, and a log of every call. */
    private class FakeDrive : DriveApi {
        val items = mutableMapOf<String, Triple<String, String?, ByteArray?>>() // id -> (name, parent, content)
        val calls = mutableListOf<String>()
        private var next = 0
        override fun children(folder: String): Set<String> = emptySet()
        override fun createFolder(name: String, parent: String?): String =
            "id${next++}".also { items[it] = Triple(name, parent, null); calls += "folder $name" }
        override fun exists(id: String) = id in items
        override fun create(name: String, parent: String, mime: String, file: File): String =
            "id${next++}".also { items[it] = Triple(name, parent, file.readBytes()); calls += "create $name" }
        override fun update(id: String, mime: String, file: File) {
            val old = items[id] ?: throw DriveError(404, "gone")
            items[id] = old.copy(third = file.readBytes())
            calls += "update ${old.first}"
        }
        override fun account() = "user@example.com"
    }

    private fun tmp() = Files.createTempDirectory("drive").toFile()

    private fun planned(day: String, name: String, content: String) =
        Planned(day, name, "text/plain", content) { it.writeText(content) }

    @Test
    fun `a conversation is copied once another follows it or it has been quiet a while`() {
        val c = conv(t0, t0 + 60_000)
        val next = conv(t0 + 10 * 60_000, t0 + 11 * 60_000)
        assertTrue(DrivePlan.settled(c, next, emptyList(), t0 + 61_000))
        assertFalse("still recent", DrivePlan.settled(c, null, emptyList(), t0 + 5 * 60_000))
        assertTrue(DrivePlan.settled(c, null, emptyList(), t0 + 60_000 + DrivePlan.SETTLE_MS))
        val waitingClose = listOf(Untranscribed(t0 + 2 * 60_000, t0 + 3 * 60_000))
        assertFalse("audio waiting could still join it", DrivePlan.settled(c, null, waitingClose, t0 + 60 * 60_000))
        val waitingFar = listOf(Untranscribed(t0 + 30 * 60_000, t0 + 31 * 60_000))
        assertTrue(DrivePlan.settled(c, null, waitingFar, t0 + 60 * 60_000))
    }

    @Test
    fun `each settled conversation becomes its audio and its text, named like the export`() {
        val chunk = AudioStore.Stored(File("unused.ogg"), t0, 60_000)
        val later = AudioStore.Stored(File("unused2.ogg"), t0 + 10 * 60_000, 60_000)
        val plan = DrivePlan.day(
            "2025-11-30",
            listOf(conv(t0, t0 + 60_000), conv(t0 + 10 * 60_000, t0 + 11 * 60_000)),
            emptyList(), listOf(chunk, later), zone, nowMs = t0 + 11 * 60_000 + 1000,
        )
        assertEquals(listOf("2025-11-30_1805.ogg", "2025-11-30_1805.txt", "2025-11-30_1805.srt"), plan.map { it.name })
        assertTrue(plan.all { it.day == "2025-11-30" })
    }

    @Test
    fun `the day's place file goes up beside the audio, with text or without`() {
        val chunk = AudioStore.Stored(File("unused.ogg"), t0, 60_000)
        val csv = "hora,lat,lon\n18:05,20.588800,-100.389900\n"
        val withText = DrivePlan.day(
            "2025-11-30", listOf(conv(t0, t0 + 60_000)), emptyList(), listOf(chunk), zone,
            nowMs = t0 + 60_000 + DrivePlan.SETTLE_MS, places = csv, placesName = "ubicaciones.csv",
        )
        assertEquals(
            listOf("2025-11-30_1805.ogg", "2025-11-30_1805.txt", "2025-11-30_1805.srt", "ubicaciones.csv"),
            withText.map { it.name },
        )
        val bridge = DrivePlan.day(
            "2025-11-30", emptyList(), listOf(Untranscribed(t0, t0 + 60_000)), listOf(chunk), zone,
            nowMs = t0 + 60_000 + Conversations.SILENCE_SPLIT_MS + DrivePlan.SETTLE_MS, places = csv, placesName = "ubicaciones.csv",
            transcribe = false,
        )
        assertEquals(listOf("2025-11-30_1805.ogg", "ubicaciones.csv"), bridge.map { it.name })
        // The file is replaced when a fix is added, and left alone when it is the same.
        assertEquals(withText.last().fingerprint, bridge.last().fingerprint)
    }

    @Test
    fun `with transcription off the audio does not wait for text, and settles the same way`() {
        val chunk = AudioStore.Stored(File("unused.ogg"), t0, 60_000)
        val later = AudioStore.Stored(File("unused2.ogg"), t0 + 10 * 60_000, 60_000)
        val waiting = listOf(Untranscribed(t0, t0 + 60_000), Untranscribed(t0 + 10 * 60_000, t0 + 11 * 60_000))
        val fresh = DrivePlan.day(
            "2025-11-30", emptyList(), waiting, listOf(chunk, later), zone,
            nowMs = t0 + 11 * 60_000 + 1000, transcribe = false,
        )
        assertEquals("the last piece is still open", listOf("2025-11-30_1805.ogg"), fresh.map { it.name })
        val quiet = DrivePlan.day(
            "2025-11-30", emptyList(), waiting, listOf(chunk, later), zone,
            nowMs = t0 + 11 * 60_000 + Conversations.SILENCE_SPLIT_MS + DrivePlan.SETTLE_MS, transcribe = false,
        )
        assertEquals(listOf("2025-11-30_1805.ogg", "2025-11-30_1815.ogg"), quiet.map { it.name })
        assertTrue("no text is planned at all", quiet.none { it.name.endsWith(".txt") || it.name.endsWith(".srt") })
    }

    @Test
    fun `renaming the top folder keeps what is in Drive and puts what follows in the new one`() {
        val drive = FakeDrive()
        val ledger = DriveLedger(File(tmp(), "ledger.json"))
        DriveSync(drive, ledger, tmp()).run(listOf(planned("d", "a.txt", "1")))
        drive.calls.clear()
        assertEquals(1, DriveSync(drive, ledger, tmp(), rootName = "Audios").run(listOf(planned("d", "b.txt", "1"))))
        assertEquals(listOf("folder Audios", "folder d", "create b.txt"), drive.calls)
        assertEquals("nothing was uploaded twice", 1, drive.items.values.count { it.first == "a.txt" })
        val root = drive.items.entries.single { it.value.first == "Audios" }.key
        assertEquals(root, drive.items.values.last { it.first == "d" }.second)
    }

    @Test
    fun `a ledger written before the folder had a name keeps its folders`() {
        val drive = FakeDrive()
        val root = drive.createFolder("Go Ahead", null)
        val day = drive.createFolder("d", root)
        val ledger = DriveLedger(File(tmp(), "ledger.json"))
        ledger.setFolder("_root", root)
        ledger.setFolder("d", day)
        drive.calls.clear()
        assertEquals(1, DriveSync(drive, ledger, tmp()).run(listOf(planned("d", "a.txt", "1"))))
        assertEquals("no folder was made again", listOf("create a.txt"), drive.calls)
    }

    @Test
    fun `first run creates the folders and uploads, a second run uploads nothing`() {
        val drive = FakeDrive()
        val ledger = DriveLedger(File(tmp(), "ledger.json"))
        val plan = listOf(planned("2025-11-30", "a.txt", "1"), planned("2025-11-30", "b.txt", "2"), planned("2025-12-01", "c.txt", "3"))
        assertEquals(3, DriveSync(drive, ledger, tmp()).run(plan))
        assertEquals(listOf("folder Go Ahead", "folder 2025-11-30", "create a.txt", "create b.txt", "folder 2025-12-01", "create c.txt"), drive.calls)
        val root = drive.items.entries.single { it.value.first == "Go Ahead" }.key
        assertEquals(root, drive.items.values.single { it.first == "2025-11-30" }.second)
        drive.calls.clear()
        assertEquals(0, DriveSync(drive, ledger, tmp()).run(plan))
        assertTrue(drive.calls.isEmpty())
    }

    @Test
    fun `a changed file is replaced in place, and the ledger survives a restart`() {
        val drive = FakeDrive()
        val file = File(tmp(), "ledger.json")
        DriveSync(drive, DriveLedger(file), tmp()).run(listOf(planned("d", "a.txt", "1")))
        drive.calls.clear()
        DriveSync(drive, DriveLedger(file), tmp()).run(listOf(planned("d", "a.txt", "2")))
        assertEquals(listOf("update a.txt"), drive.calls)
        assertEquals("2", String(drive.items.values.single { it.first == "a.txt" }.third!!))
    }

    @Test
    fun `what the user deleted in Drive stays deleted unless it changes`() {
        val drive = FakeDrive()
        val ledger = DriveLedger(File(tmp(), "ledger.json"))
        DriveSync(drive, ledger, tmp()).run(listOf(planned("d", "a.txt", "1"), planned("e", "b.txt", "1")))
        // The user deletes the day folder «d» with its file, and the file in «e» alone.
        drive.items.entries.removeIf { it.value.first in setOf("d", "a.txt", "b.txt") }
        drive.calls.clear()
        assertEquals(0, DriveSync(drive, ledger, tmp()).run(listOf(planned("d", "a.txt", "1"), planned("e", "b.txt", "1"))))
        assertTrue(drive.calls.isEmpty())
        // Both conversations grow: their files come back, in a new «d» and in the existing «e».
        assertEquals(2, DriveSync(drive, ledger, tmp()).run(listOf(planned("d", "a.txt", "2"), planned("e", "b.txt", "2"))))
        assertEquals(listOf("folder d", "create a.txt", "create b.txt"), drive.calls)
    }

    @Test
    fun `a deleted Go Ahead folder is created again, with what changes after`() {
        val drive = FakeDrive()
        val ledger = DriveLedger(File(tmp(), "ledger.json"))
        DriveSync(drive, ledger, tmp()).run(listOf(planned("d", "a.txt", "1")))
        drive.items.clear()
        drive.calls.clear()
        DriveSync(drive, ledger, tmp()).run(listOf(planned("d", "a.txt", "1"), planned("d", "b.txt", "1")))
        // The ledger was cleared with the top folder, so the whole day goes again.
        assertEquals(listOf("folder Go Ahead", "folder d", "create a.txt", "create b.txt"), drive.calls)
    }

    @Test
    fun `a stop between files keeps what was uploaded`() {
        val drive = FakeDrive()
        val ledger = DriveLedger(File(tmp(), "ledger.json"))
        var n = 0
        val plan = (1..3).map { i -> Planned("d", "$i.txt", "text/plain", "x") { n++; it.writeText("x") } }
        assertEquals(1, DriveSync(drive, ledger, tmp()) { n >= 1 }.run(plan))
        assertEquals(2, DriveSync(drive, ledger, tmp()).run(plan))
        assertEquals(3, ledger.copied)
    }

    @Test
    fun `HttpDrive uploads in pieces and resumes from what Drive received`() {
        val received = ByteArrayOutputStream()
        val methods = mutableListOf<String>()
        var failOnce = true
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val path = ex.requestURI.toString()
            methods += "${ex.requestMethod} ${ex.requestHeaders.getFirst("X-HTTP-Method-Override") ?: ""} ${path.substringBefore('?')}".trim()
            val body = ex.requestBody.readBytes()
            assertEquals("Bearer t", ex.requestHeaders.getFirst("Authorization"))
            fun reply(code: Int, text: String = "") {
                val b = text.toByteArray()
                ex.sendResponseHeaders(code, if (b.isEmpty()) -1 else b.size.toLong())
                if (b.isNotEmpty()) ex.responseBody.use { it.write(b) } else ex.close()
            }
            when {
                path.startsWith("/drive/v3/files?") -> {
                    assertEquals("folder", JSONObject(String(body)).getString("name"))
                    reply(200, """{"id":"F"}""")
                }
                path.startsWith("/upload/") -> {
                    assertEquals("9", ex.requestHeaders.getFirst("X-Upload-Content-Length"))
                    ex.responseHeaders.add("Location", "http://127.0.0.1:${server.address.port}/session")
                    reply(200)
                }
                path == "/session" -> {
                    val range = ex.requestHeaders.getFirst("Content-Range")
                    if (range == "bytes */9") {
                        ex.responseHeaders.add("Range", "bytes=0-${received.size() - 1}")
                        reply(308)
                    } else if (failOnce && received.size() == 4) {
                        failOnce = false
                        reply(503)
                    } else {
                        received.write(body)
                        if (received.size() < 9) {
                            ex.responseHeaders.add("Range", "bytes=0-${received.size() - 1}")
                            reply(308)
                        } else reply(200, """{"id":"X"}""")
                    }
                }
                else -> reply(404)
            }
        }
        server.start()
        try {
            val drive = HttpDrive("t", base = "http://127.0.0.1:${server.address.port}", piece = 4)
            assertEquals("F", drive.createFolder("folder", null))
            val f = File(tmp(), "a.ogg").apply { writeText("123456789") }
            assertEquals("X", drive.create("a.ogg", "F", "audio/ogg", f))
            assertEquals("123456789", received.toString())
            received.reset()
            failOnce = false
            drive.update("X", "audio/ogg", f)
            assertTrue(methods.contains("POST PATCH /upload/drive/v3/files/X"))
        } finally {
            server.stop(0)
        }
    }
}
