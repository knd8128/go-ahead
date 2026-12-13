package com.liveratti.digausted.drive

import com.liveratti.digausted.recording.AudioStore
import com.liveratti.digausted.transcription.Conversation
import com.liveratti.digausted.transcription.Conversations
import com.liveratti.digausted.transcription.Export
import com.liveratti.digausted.transcription.Untranscribed
import org.json.JSONObject
import java.io.File
import java.time.ZoneId

/**
 * One file the copy wants in Drive: [name] inside the day folder [day]. [fingerprint] changes
 * when the content would change; [write] produces the content into a file.
 */
class Planned(
    val day: String,
    val name: String,
    val mime: String,
    val fingerprint: String,
    /** For audio, the stretch of the day it holds (epoch ms), kept in the ledger so its name is found again (0.9.0). */
    val startMs: Long = 0,
    val endMs: Long = 0,
    val write: (File) -> Unit,
) {
    val key get() = "$day/$name"
}

/** An audio file already in Drive and the stretch of the day it holds (0.9.0). */
data class Piece(val base: String, val startMs: Long, val endMs: Long)

/**
 * What the copy puts in Drive (ADR 0001 follow-up): inside a «Go Ahead» folder, one folder per
 * day, and per transcribed conversation its audio (`.ogg`) and its text (`.txt`, `.srt`), named
 * as the manual export names them. A conversation is copied once it is settled ([settled]): it
 * ended and then waited the user's upload wait. If one grows after all, its files are replaced
 * in place.
 */
object DrivePlan {
    /** The upload wait when nobody passes the user's own ([ConversationOptions.uploadWaitMs]). */
    const val SETTLE_MS = 5 * 60_000L

    /**
     * Whether [c] is finished and has waited [waitMs]: another conversation follows it, or
     * nothing has been added to it for [splitMs] (so it ended) plus [waitMs], and no audio
     * waiting for transcription could still join it.
     */
    fun settled(
        c: Conversation,
        next: Conversation?,
        waiting: List<Untranscribed>,
        nowMs: Long,
        splitMs: Long = Conversations.SILENCE_SPLIT_MS,
        waitMs: Long = SETTLE_MS,
    ): Boolean {
        if (next != null) return true
        if (nowMs - c.endMs < maxOf(splitMs, waitMs)) return false
        return waiting.none { it.startMs - c.endMs < splitMs }
    }

    /**
     * A day's files. With [transcribe] off (2026-12-02) the audio of what has no text is copied
     * as it settles and no text is planned at all, so the copy is a bridge for the recording;
     * with it on, a conversation waits for its text the way it always has. [places] is the day's
     * own `hora,lat,lon` file, which goes up either way and is named [placesName].
     */
    fun day(
        day: String,
        conversations: List<Conversation>,
        waiting: List<Untranscribed>,
        chunks: List<AudioStore.Stored>,
        zone: ZoneId,
        nowMs: Long,
        places: String? = null,
        placesName: String = PLACES_NAME,
        transcribe: Boolean = true,
        splitMs: Long = Conversations.SILENCE_SPLIT_MS,
        waitMs: Long = SETTLE_MS,
        early: List<Piece> = emptyList(),
    ): List<Planned> {
        val out = mutableListOf<Planned>()
        if (transcribe) {
            val sorted = conversations.sortedBy { it.startMs }
            val names = names(sorted, early, zone)
            sorted.forEachIndexed { i, c ->
                if (!settled(c, sorted.getOrNull(i + 1), waiting, nowMs, splitMs, waitMs)) return@forEachIndexed
                val base = names[i]
                val groups = audio(day, base, c.startMs, c.endMs, chunks, out) ?: return@forEachIndexed
                val txt = Export.txt(c, zone)
                val srt = Export.srt(listOf(c), Export.layout(groups))
                out += Planned(day, "$base.txt", "text/plain", print(txt)) { it.writeText(txt) }
                out += Planned(day, "$base.srt", "application/x-subrip", print(srt)) { it.writeText(srt) }
            }
            // The audio does not wait for its text (0.9.0): a finished stretch the transcriber has
            // not reached goes up as it settles, and its text follows under the same name. A stretch
            // that continues a conversation already transcribed waits for it, so no file is split.
            val ws = waiting.sortedBy { it.startMs }
            ws.forEachIndexed { i, w ->
                if (sorted.any { w.startMs >= it.startMs && w.startMs - it.endMs < splitMs }) return@forEachIndexed
                if (ws.getOrNull(i + 1) == null && nowMs - w.endMs < splitMs + waitMs) return@forEachIndexed
                val base = early.firstOrNull { it.startMs < w.endMs && it.endMs > w.startMs }?.base
                    ?: Export.baseName(w.startMs, zone)
                audio(day, base, w.startMs, w.endMs, chunks, out)
            }
        } else {
            val pieces = (conversations.map { it.startMs to it.endMs } + waiting.map { it.startMs to it.endMs })
                .sortedBy { it.first }
            // A piece is over once [splitMs] of silence followed it; then it waits [waitMs].
            pieces.forEachIndexed { i, (start, end) ->
                val next = pieces.getOrNull(i + 1)
                if (next == null && nowMs - end < splitMs + waitMs) return@forEachIndexed
                audio(day, Export.baseName(start, zone), start, end, chunks, out)
            }
        }
        if (places != null) out += Planned(day, placesName, "text/csv", print(places)) { it.writeText(places) }
        return out
    }

    /**
     * The name of each of [sorted]'s files: the name its audio already has in Drive when it went
     * up before its text ([early], 0.9.0), otherwise the minute it started. Each piece in Drive
     * names one conversation at most.
     */
    fun names(sorted: List<Conversation>, early: List<Piece>, zone: ZoneId): List<String> {
        val taken = mutableSetOf<Piece>()
        return sorted.map { c ->
            val p = early.firstOrNull { it !in taken && it.startMs < c.endMs && it.endMs > c.startMs }
            if (p != null) {
                taken += p
                p.base
            } else {
                Export.baseName(c, zone)
            }
        }
    }

    /** One piece of audio as its own file, or null when no chunk of it is left on the phone. */
    private fun audio(
        day: String,
        base: String,
        startMs: Long,
        endMs: Long,
        chunks: List<AudioStore.Stored>,
        out: MutableList<Planned>,
    ): List<List<AudioStore.Stored>>? {
        val own = Export.chunksOf(startMs, endMs, chunks)
        if (own.isEmpty()) return null
        val groups = Export.groups(listOf(startMs to endMs), chunks)
        val fingerprint = own.joinToString(",") { "${it.startedAtMs}+${it.durationMs}" }
        out += Planned(day, "$base.ogg", "audio/ogg", fingerprint, startMs, endMs) { f ->
            f.outputStream().buffered().use { Export.joinOgg(groups, it) }
        }
        return groups
    }

    /** The default name of the day's place file; the screen passes the user's own language in. */
    const val PLACES_NAME = "places.csv"

    private fun print(s: String): String = "${s.length}:${s.hashCode()}"
}

/**
 * What is already in Drive: folder ids by name and, per copied file, its id and the
 * fingerprint it was uploaded with. Written after every file, so an interrupted run resumes
 * where it stopped and nothing is uploaded twice.
 */
class DriveLedger(private val file: File) {
    private val json: JSONObject = try {
        JSONObject(file.readText())
    } catch (e: Exception) {
        JSONObject()
    }
    private val folders get() = json.optJSONObject("folders") ?: JSONObject().also { json.put("folders", it) }
    private val files get() = json.optJSONObject("files") ?: JSONObject().also { json.put("files", it) }

    fun folder(name: String): String? = folders.optString(name).takeIf { it.isNotEmpty() }
    fun setFolder(name: String, id: String?) {
        if (id == null) folders.remove(name) else folders.put(name, id)
        save()
    }

    fun fileId(key: String): String? = files.optJSONObject(key)?.optString("id")?.takeIf { it.isNotEmpty() }
    fun fingerprint(key: String): String? = files.optJSONObject(key)?.optString("fp")
    /** When [key] last reached Drive, or 0 for an upload made before 0.8.0 kept the time. */
    fun uploadedAt(key: String): Long = files.optJSONObject(key)?.optLong("at", 0L) ?: 0L

    fun setFile(key: String, id: String, fingerprint: String, at: Long = System.currentTimeMillis(), startMs: Long = 0, endMs: Long = 0) {
        val o = JSONObject().put("id", id).put("fp", fingerprint).put("at", at)
        if (endMs > startMs) o.put("s", startMs).put("e", endMs)
        files.put(key, o)
        cleared(key)
        save()
    }

    /** The audio files of [day] in Drive whose stretch is known (uploaded from 0.9.0 on). */
    fun pieces(day: String): List<Piece> = files.keys().asSequence()
        .filter { it.startsWith("$day/") && it.endsWith(".ogg") }
        .mapNotNull { key ->
            val o = files.optJSONObject(key) ?: return@mapNotNull null
            val s = o.optLong("s", 0L)
            val e = o.optLong("e", 0L)
            if (e <= s) null else Piece(key.removePrefix("$day/").removeSuffix(".ogg"), s, e)
        }
        .sortedBy { it.startMs }
        .toList()

    /** Forgets every file of [day] (its folder was deleted in Drive). */
    fun forgetDay(day: String, folderKey: String = day) {
        files.keys().asSequence().toList().filter { it.startsWith("$day/") }.forEach { files.remove(it) }
        failures.keys().asSequence().toList().filter { it.startsWith("$day/") }.forEach { failures.remove(it) }
        done.remove(day)
        setFolder(folderKey, null)
    }

    /** Forgets everything (the user turned the copy off, or the top folder is gone). */
    fun clear() {
        json.remove("folders")
        json.remove("files")
        json.remove("failed")
        json.remove("done")
        save()
    }

    private val failures get() = json.optJSONObject("failed") ?: JSONObject().also { json.put("failed", it) }

    /**
     * A file whose last upload failed, so the day's list can show it in red (2026-12-06), and
     * why: Drive's HTTP [code], or 0 when no answer came (no network, timeout) (0.9.0).
     */
    fun failed(key: String, at: Long, code: Int = 0) {
        failures.put(key, JSONObject().put("at", at).put("code", code))
        save()
    }

    fun hasFailed(key: String): Boolean = failures.has(key)

    /** Drive's answer to the last failed upload of [key]; 0 for no answer or a ledger before 0.9.0. */
    fun failureCode(key: String): Int = failures.optJSONObject(key)?.optInt("code", 0) ?: 0

    /** The user asked to try [key] again: its red mark goes until the next attempt says otherwise. */
    fun clearFailure(key: String) {
        cleared(key)
        save()
    }

    private fun cleared(key: String) {
        if (failures.has(key)) failures.remove(key)
    }

    private val done get() = json.optJSONObject("done") ?: JSONObject().also { json.put("done", it) }

    /**
     * A past day whose every file is in Drive as planned: the next runs skip it instead of
     * listing its ~2 900 chunks every few minutes. Keyed by the top folder's name, since a
     * renamed folder starts empty.
     */
    fun isDone(day: String, root: String): Boolean = done.optString(day) == root
    fun setDone(day: String, root: String) {
        done.put(day, root)
        save()
    }

    val copied: Int get() = files.length()

    private fun save() {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, ".${file.name}.tmp")
        tmp.writeText(json.toString())
        tmp.renameTo(file)
    }
}

/**
 * Brings Drive up to [planned]: creates the «Go Ahead» folder and the day folders it lacks,
 * uploads new files, replaces those whose fingerprint changed, and leaves the rest alone.
 * What the user deleted in Drive stays deleted until its conversation changes; only a deleted
 * «Go Ahead» folder brings everything back, since then nothing of the copy is left. [stop] is
 * checked between files. Returns how many files were uploaded.
 */
class DriveSync(
    private val drive: DriveApi,
    private val ledger: DriveLedger,
    private val scratch: File,
    private val rootName: String = ROOT_NAME,
    private val stop: () -> Boolean = { false },
) {
    fun run(planned: List<Planned>): Int {
        val pending = { planned.filter { !inDrive(it) } }
        if (pending().isEmpty()) return 0
        // Checking the top folder can clear the ledger (the user deleted it), so plan after it.
        val root = root()
        val todo = pending()
        var uploaded = 0
        val checked = mutableSetOf<String>()
        for ((day, files) in todo.groupBy { it.day }) {
            if (stop()) break
            val folder = dayFolder(day, root, checked)
            for (p in files) {
                if (stop()) break
                upload(p, folder)
                uploaded++
            }
        }
        return uploaded
    }

    fun inDrive(p: Planned): Boolean = ledger.fingerprint(p.key) == p.fingerprint && ledger.fileId(p.key) != null

    /**
     * The top folder the user asked for. Its key carries the name, so renaming it (2026-12-02)
     * sends what comes next to a new folder and leaves what is already in Drive where it is;
     * only a folder the user deleted in Drive clears the ledger and copies that folder again.
     */
    private fun root(): String {
        val key = "$ROOT:$rootName"
        adopt()
        ledger.folder(key)?.let { if (drive.exists(it)) return it }
        if (ledger.folder(key) != null) ledger.clear()
        return drive.createFolder(rootName, null).also { ledger.setFolder(key, it) }
    }

    private fun dayFolder(day: String, root: String, checked: MutableSet<String>): String {
        val key = "$rootName/$day"
        if (rootName == ROOT_NAME && ledger.folder(key) == null) {
            // A ledger written before the folder could be renamed keyed the day on its own.
            ledger.folder(day)?.let {
                ledger.setFolder(key, it)
                ledger.setFolder(day, null)
            }
        }
        ledger.folder(key)?.let { id ->
            if (id in checked || drive.exists(id)) return id.also { checked += it }
            ledger.forgetDay(day, key)
        }
        return drive.createFolder(day, root).also {
            ledger.setFolder(key, it)
            checked += it
        }
    }

    /** A ledger from before the folder had a name keeps its folders, under the default name. */
    private fun adopt() {
        if (rootName != ROOT_NAME) return
        val key = "$ROOT:$rootName"
        if (ledger.folder(key) != null) return
        ledger.folder(ROOT)?.let {
            ledger.setFolder(key, it)
            ledger.setFolder(ROOT, null)
        }
    }

    private fun upload(p: Planned, folder: String) {
        scratch.mkdirs()
        val f = File(scratch, p.name)
        try {
            p.write(f)
            val known = ledger.fileId(p.key)
            val id = if (known != null) {
                try {
                    drive.update(known, p.mime, f)
                    known
                } catch (e: DriveError) {
                    if (e.code != 404) throw e
                    drive.create(p.name, folder, p.mime, f)
                }
            } else {
                drive.create(p.name, folder, p.mime, f)
            }
            ledger.setFile(p.key, id, p.fingerprint, startMs = p.startMs, endMs = p.endMs)
        } catch (e: Exception) {
            // Said in the day's list as a red mark on this file, until an upload of it works.
            if (!stop()) ledger.failed(p.key, System.currentTimeMillis(), (e as? DriveError)?.code ?: 0)
            throw e
        } finally {
            f.delete()
        }
    }

    companion object {
        private const val ROOT = "_root"
        const val ROOT_NAME = "Go Ahead"
    }
}
