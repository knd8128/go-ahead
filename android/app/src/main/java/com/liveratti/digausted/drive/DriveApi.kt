package com.liveratti.digausted.drive

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

/**
 * The few Drive calls the copy needs (ADR 0001 follow-up). With the `drive.file` scope the app
 * sees only what it created, so every id it uses comes from its own ledger.
 */
interface DriveApi {
    /** A new folder named [name] inside [parent] (null: the root of My Drive). Returns its id. */
    fun createFolder(name: String, parent: String?): String

    /** Whether [id] still exists and is not in the trash. */
    fun exists(id: String): Boolean

    /** The ids of the files inside [folder] that are not in the trash; none when the folder is gone. */
    fun children(folder: String): Set<String>

    /** Uploads [file] as a new file [name] inside [parent]. Returns its id. */
    fun create(name: String, parent: String, mime: String, file: File): String

    /** Replaces the content of [id] with [file]. Throws [DriveError] 404 when it is gone. */
    fun update(id: String, mime: String, file: File)

    /** The signed-in account's address, when Drive tells it; null otherwise. */
    fun account(): String?
}

/** A Drive answer other than success. 401: the token expired; 404: the file is gone. */
class DriveError(val code: Int, message: String) : IOException("Drive $code: $message")

/**
 * Drive REST v3 over plain HTTPS. Uploads are resumable: the file goes in pieces of [piece]
 * bytes, and a piece cut by the network resumes from what Drive says it received.
 */
class HttpDrive(
    private val token: String,
    private val base: String = "https://www.googleapis.com",
    private val piece: Int = 4 shl 20,
    private val stop: () -> Boolean = { false },
) : DriveApi {

    override fun createFolder(name: String, parent: String?): String {
        val meta = JSONObject().put("name", name).put("mimeType", FOLDER)
        if (parent != null) meta.put("parents", JSONArray().put(parent))
        val c = open("POST", "$base/drive/v3/files?fields=id")
        c.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        send(c, meta.toString().toByteArray())
        return JSONObject(body(c)).getString("id")
    }

    override fun exists(id: String): Boolean {
        val c = open("GET", "$base/drive/v3/files/$id?fields=id,trashed")
        return try {
            !JSONObject(body(c)).optBoolean("trashed", false)
        } catch (e: DriveError) {
            if (e.code == 404) false else throw e
        }
    }

    override fun children(folder: String): Set<String> {
        val out = mutableSetOf<String>()
        val q = java.net.URLEncoder.encode("'$folder' in parents and trashed = false", "UTF-8").replace("+", "%20")
        var page = ""
        while (true) {
            val url = "$base/drive/v3/files?q=$q&pageSize=1000&fields=nextPageToken,files(id)" +
                if (page.isEmpty()) "" else "&pageToken=" + java.net.URLEncoder.encode(page, "UTF-8")
            // A folder deleted for good answers 404, and holds nothing.
            val answer = try {
                JSONObject(body(open("GET", url)))
            } catch (e: DriveError) {
                if (e.code == 404) return emptySet() else throw e
            }
            answer.optJSONArray("files")?.let { a -> for (i in 0 until a.length()) out += a.getJSONObject(i).getString("id") }
            page = answer.optString("nextPageToken")
            if (page.isEmpty()) return out
        }
    }

    override fun create(name: String, parent: String, mime: String, file: File): String {
        val meta = JSONObject().put("name", name).put("parents", JSONArray().put(parent))
        return upload("POST", "$base/upload/drive/v3/files?uploadType=resumable&fields=id", meta, mime, file)
    }

    override fun update(id: String, mime: String, file: File) {
        upload("PATCH", "$base/upload/drive/v3/files/$id?uploadType=resumable&fields=id", JSONObject(), mime, file)
    }

    override fun account(): String? = try {
        JSONObject(body(open("GET", "$base/drive/v3/about?fields=user(emailAddress)")))
            .optJSONObject("user")?.optString("emailAddress")?.takeIf { it.isNotEmpty() }
    } catch (e: IOException) {
        null
    }

    /** Opens a resumable session, then sends [file] piece by piece. Returns the file's id. */
    private fun upload(method: String, url: String, meta: JSONObject, mime: String, file: File): String {
        val size = file.length()
        val start = open(method, url)
        start.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        start.setRequestProperty("X-Upload-Content-Type", mime)
        start.setRequestProperty("X-Upload-Content-Length", size.toString())
        send(start, meta.toString().toByteArray())
        val session = start.getHeaderField("Location") ?: throw DriveError(start.responseCode, "no upload session")
        body(start)

        var sent = 0L
        var retries = 0
        RandomAccessFile(file, "r").use { raf ->
            while (true) {
                if (stop()) throw IOException("stopped")
                val n = minOf(piece.toLong(), size - sent).toInt()
                val bytes = ByteArray(n)
                raf.seek(sent)
                raf.readFully(bytes)
                val c = open("PUT", session)
                val range = if (size == 0L) "bytes */0" else "bytes $sent-${sent + n - 1}/$size"
                c.setRequestProperty("Content-Range", range)
                try {
                    send(c, bytes)
                    when (c.responseCode) {
                        200, 201 -> return JSONObject(body(c)).getString("id")
                        308 -> {
                            sent = received(c)
                            retries = 0
                        }
                        else -> body(c)
                    }
                } catch (e: IOException) {
                    if (e is DriveError && e.code in 400..499) throw e
                    if (++retries > MAX_RETRIES) throw e
                    sent = status(session, size) ?: return JSONObject(body(c)).getString("id")
                }
            }
        }
    }

    /** Asks the session how much it has; null means the upload is already complete. */
    private fun status(session: String, size: Long): Long? {
        val c = open("PUT", session)
        c.setRequestProperty("Content-Range", "bytes */$size")
        send(c, ByteArray(0))
        return if (c.responseCode == 308) received(c) else null
    }

    /** From a 308's `Range: bytes=0-N`, the next byte to send. */
    private fun received(c: HttpURLConnection): Long =
        c.getHeaderField("Range")?.substringAfterLast('-')?.toLongOrNull()?.plus(1) ?: 0L

    private fun open(method: String, url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        // HttpURLConnection has no PATCH; Google APIs accept the override header.
        if (method == "PATCH") {
            c.requestMethod = "POST"
            c.setRequestProperty("X-HTTP-Method-Override", "PATCH")
        } else {
            c.requestMethod = method
        }
        c.connectTimeout = 20_000
        c.readTimeout = 60_000
        c.instanceFollowRedirects = false
        c.setRequestProperty("Authorization", "Bearer $token")
        return c
    }

    private fun send(c: HttpURLConnection, bytes: ByteArray) {
        c.doOutput = true
        c.setFixedLengthStreamingMode(bytes.size)
        c.outputStream.use { it.write(bytes) }
    }

    /** The answer's body, or [DriveError] when it is not a success (308 counts as one). */
    private fun body(c: HttpURLConnection): String {
        val code = c.responseCode
        if (code in 200..299 || code == 308) return c.inputStream.use { it.readBytes().decodeToString() }
        val err = c.errorStream?.use { it.readBytes().decodeToString() }.orEmpty()
        throw DriveError(code, err.take(300))
    }

    companion object {
        const val FOLDER = "application/vnd.google-apps.folder"
        private const val MAX_RETRIES = 3
    }
}
