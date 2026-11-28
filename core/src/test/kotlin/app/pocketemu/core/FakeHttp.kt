package app.pocketemu.core

import app.pocketemu.core.net.HttpClient
import java.io.IOException
import java.io.InputStream

class FakeHttp(private val responses: Map<String, String>) : HttpClient {
    val requested = mutableListOf<String>()
    override fun getText(url: String): String {
        requested += url
        return responses[url] ?: throw IOException("404 $url")
    }
    override fun download(url: String, sink: (InputStream) -> Unit) = sink(getText(url).byteInputStream())
}
