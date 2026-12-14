package uk.co.corpv3.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import kotlin.concurrent.thread

/** Apps Script answers a POST with 302 -> GET on another URL. Make sure we follow it the same way. */
class DriveClientTest {

    /** Tiny HTTP server: handler gets (requestLine, body) and returns the raw response. */
    private fun serve(requests: Int, handler: (String, String, Int) -> String): Int {
        val ss = ServerSocket(0)
        thread(isDaemon = true) {
            repeat(requests) {
                ss.accept().use { s ->
                    val inp = s.getInputStream().bufferedReader()
                    val reqLine = inp.readLine()
                    var len = 0
                    while (true) {
                        val h = inp.readLine() ?: break
                        if (h.isEmpty()) break
                        if (h.startsWith("Content-Length:", true)) len = h.substringAfter(':').trim().toInt()
                    }
                    val body = CharArray(len).also { var r = 0; while (r < len) r += inp.read(it, r, len - r) }
                    s.getOutputStream().write(handler(reqLine, String(body), ss.localPort).toByteArray())
                    s.getOutputStream().flush()
                }
            }
            ss.close()
        }
        return ss.localPort
    }

    private fun ok(json: String) = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${json.toByteArray().size}\r\nConnection: close\r\n\r\n$json"

    @Test fun followsAppsScriptRedirect() {
        val seen = mutableListOf<String>()
        var postBody = ""
        val port = serve(2) { line, body, p ->
            seen += line
            if (line.startsWith("POST")) {
                postBody = body
                "HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:$p/echo?k=abc\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            } else ok("""{"ok":true,"account":"corpv3@gmail.com"}""")
        }
        val c = DriveClient("http://127.0.0.1:$port/exec", "secret")
        assertEquals("corpv3@gmail.com", c.ping())
        assertTrue(seen[1].startsWith("GET /echo"))
        assertTrue(postBody.contains("\"key\":\"secret\"") && postBody.contains("\"action\":\"ping\""))
    }

    @Test fun reportsScriptErrors() {
        val port = serve(1) { _, _, _ -> ok("""{"ok":false,"error":"Wrong secret key."}""") }
        val e = runCatching { DriveClient("http://127.0.0.1:$port/exec", "x").ping() }.exceptionOrNull()
        assertEquals("Wrong secret key.", e?.message)
    }
}
