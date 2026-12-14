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
        val r = call(
            JSONObject().put("action", "upload").put("path", JSONArray(path)).put("name", name)
                .put("data", data).put("mime", "application/pdf").put("overwrite", overwrite)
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

    fun trash(path: List<String>, name: String) {
        call(JSONObject().put("action", "trash").put("path", JSONArray(path)).put("name", name))
    }
}
