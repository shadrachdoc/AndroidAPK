package uk.co.corpv3.receipts

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Talks to the small Google Apps Script web app deployed from the shared
 * CorpV3 Google account. Everything lives in that account's Drive under
 * "CorpV3 Receipts/...", so every phone that has the link + key sees the same files.
 */
class DriveClient(private val url: String, private val key: String) {

    data class RemoteFile(val id: String, val name: String)

    private fun open(u: String): HttpURLConnection =
        (URL(u).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 20_000
            readTimeout = 180_000
        }

    private fun call(body: JSONObject): JSONObject {
        body.put("key", key)
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        var conn = open(url).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setFixedLengthStreamingMode(bytes.size)
        }
        conn.outputStream.use { it.write(bytes) }
        var code = conn.responseCode
        var hops = 0
        // Apps Script answers a POST with a 302 to a one-time GET URL holding the result.
        while (code in 300..399 && hops < 5) {
            val loc = conn.getHeaderField("Location") ?: break
            conn.disconnect()
            conn = open(loc)
            code = conn.responseCode
            hops++
        }
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
        conn.disconnect()
        if (code !in 200..299) throw IOException("Google Drive link returned error $code")
        val json = try { JSONObject(text) } catch (e: Exception) {
            throw IOException("The Drive link didn't answer properly. Check the link, and that the script is deployed with access 'Anyone'.")
        }
        if (!json.optBoolean("ok")) throw IOException(json.optString("error", "Google Drive error"))
        return json
    }

    /** Returns the Google account the files are stored in. */
    fun ping(): String = call(JSONObject().put("action", "ping")).optString("account", "")

    /** Returns the name the file got in Drive (may get _2 if the other phone used the same name). */
    fun upload(path: List<String>, name: String, file: File, overwrite: Boolean = false): String {
        val data = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
        val mime = if (name.endsWith(".json")) "application/json" else "application/pdf"
        val r = call(
            JSONObject().put("action", "upload").put("path", JSONArray(path)).put("name", name)
                .put("data", data).put("mime", mime).put("overwrite", overwrite)
        )
        return r.optString("name", name)
    }

    fun list(path: List<String>): List<RemoteFile> {
        val r = call(JSONObject().put("action", "list").put("path", JSONArray(path)))
        val arr = r.optJSONArray("files") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i); RemoteFile(o.getString("id"), o.getString("name"))
        }
    }

    fun download(id: String, dest: File) {
        val r = call(JSONObject().put("action", "get").put("id", id))
        dest.parentFile?.mkdirs()
        dest.writeBytes(Base64.decode(r.getString("data"), Base64.DEFAULT))
    }

    /** Light sync: every file path in the shared folder (card details come with their text). */
    fun tree(): List<RemoteEntry> {
        val arr = call(JSONObject().put("action", "tree")).optJSONArray("files") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            RemoteEntry(o.getString("p"), o.getString("id"), o.optLong("size"),
                if (o.has("text")) o.getString("text") else null)
        }
    }

    data class AppInfo(val code: Int, val version: String, val id: String, val name: String, val size: Long)

    /** Newest app version saved in Drive › CorpV3 Receipts › App, or null. */
    fun appInfo(): AppInfo? {
        val r = call(JSONObject().put("action", "appinfo"))
        if (!r.optBoolean("found")) return null
        return AppInfo(r.getInt("code"), r.getString("version"), r.getString("id"), r.getString("name"), r.optLong("size"))
    }

    fun trash(path: List<String>, name: String) {
        call(JSONObject().put("action", "trash").put("path", JSONArray(path)).put("name", name))
    }

    companion object {
        /** Big files (app updates) come straight from Drive's download link, with progress 0..1. */
        fun downloadShared(id: String, dest: File, expectedSize: Long, progress: (Float) -> Unit) {
            val urls = listOf(
                "https://drive.usercontent.google.com/download?id=$id&export=download&confirm=t",
                "https://drive.google.com/uc?export=download&confirm=t&id=$id",
            )
            var last: Exception? = null
            for (u in urls) {
                try {
                    var conn = URL(u).openConnection() as HttpURLConnection
                    conn.connectTimeout = 20_000; conn.readTimeout = 60_000
                    var hops = 0
                    while (conn.responseCode in 300..399 && hops < 6) {
                        val loc = conn.getHeaderField("Location") ?: break
                        conn.disconnect()
                        conn = URL(URL(u), loc).openConnection() as HttpURLConnection
                        conn.connectTimeout = 20_000; conn.readTimeout = 60_000
                        hops++
                    }
                    if (conn.responseCode != 200) throw IOException("Download failed (${conn.responseCode})")
                    if (conn.contentType?.startsWith("text/html") == true) throw IOException("Drive didn't allow the download")
                    dest.parentFile?.mkdirs()
                    var got = 0L
                    conn.inputStream.use { inp ->
                        dest.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = inp.read(buf); if (n < 0) break
                                out.write(buf, 0, n); got += n
                                if (expectedSize > 0) progress((got.toFloat() / expectedSize).coerceAtMost(1f))
                            }
                        }
                    }
                    conn.disconnect()
                    if (expectedSize > 0 && got != expectedSize) throw IOException("Download incomplete ($got of $expectedSize bytes)")
                    return
                } catch (e: Exception) { last = e; dest.delete() }
            }
            throw IOException(last?.message ?: "Download failed")
        }
    }
}
