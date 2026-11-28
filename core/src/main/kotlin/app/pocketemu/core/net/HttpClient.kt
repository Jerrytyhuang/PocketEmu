package app.pocketemu.core.net

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection

/** 抽象化網路存取，讓金手指 / 驅動清單的邏輯可以離線測試 */
interface HttpClient {
    fun getText(url: String): String
    fun download(url: String, sink: (InputStream) -> Unit)
}

class UrlConnectionHttpClient(
    private val userAgent: String = "PocketEmu",
    private val timeoutMs: Int = 15_000,
) : HttpClient {
    private fun open(url: String): HttpURLConnection {
        val conn = java.net.URI(url).toURL().openConnection() as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.setRequestProperty("User-Agent", userAgent)
        if (url.startsWith("https://api.github.com/")) conn.setRequestProperty("Accept", "application/vnd.github+json")
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            throw IOException("HTTP $code：$url")
        }
        return conn
    }

    override fun getText(url: String): String {
        val conn = open(url)
        return try { conn.inputStream.bufferedReader().readText() } finally { conn.disconnect() }
    }

    override fun download(url: String, sink: (InputStream) -> Unit) {
        val conn = open(url)
        try { conn.inputStream.use(sink) } finally { conn.disconnect() }
    }
}

/** 給 GitHub raw / API 用的路徑編碼（空白、括號、逗號等） */
fun encodePath(path: String): String =
    path.split('/').joinToString("/") { seg ->
        java.net.URLEncoder.encode(seg, Charsets.UTF_8).replace("+", "%20")
    }
