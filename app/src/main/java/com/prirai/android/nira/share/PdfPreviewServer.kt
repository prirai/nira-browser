package com.prirai.android.nira.share

import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.concurrent.thread

/**
 * Serves generated PDFs from the app cache over loopback so Gecko (pdf.js) can open them in a normal tab;
 * Gecko does not render app-private `file://` paths.
 */
object PdfPreviewServer {
    private var server: ServerSocket? = null
    private var root: File? = null

    @Synchronized
    fun urlFor(file: File): String {
        root = file.parentFile
        val socket = server ?: ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).also {
            server = it
            thread(isDaemon = true, name = "pdf-preview-server") { acceptLoop(it) }
        }
        return "http://127.0.0.1:${socket.localPort}/" + URLEncoder.encode(file.name, "UTF-8").replace("+", "%20")
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = try { socket.accept() } catch (e: Exception) { return }
            thread(isDaemon = true) {
                client.use {
                    val request = it.getInputStream().bufferedReader().readLine().orEmpty()
                    val name = request.split(" ").getOrNull(1)?.removePrefix("/")
                        ?.let { n -> URLDecoder.decode(n, "UTF-8") }.orEmpty()
                    val file = root?.let { dir -> File(dir, name) }
                    val out = it.getOutputStream()
                    if (file == null || name.contains('/') || !file.isFile) {
                        out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    } else {
                        out.write(
                            ("HTTP/1.1 200 OK\r\nContent-Type: application/pdf\r\nContent-Length: ${file.length()}\r\n" +
                                "Content-Disposition: inline\r\nConnection: close\r\n\r\n").toByteArray(),
                        )
                        file.inputStream().use { input -> input.copyTo(out) }
                    }
                    out.flush()
                }
            }
        }
    }
}
