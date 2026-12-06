package com.usbprint.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

class HttpResponse(val status: Int, val reason: String, val headers: Map<String, String>, val body: ByteArray) {
    fun header(name: String): String? = headers[name.lowercase()]
}

/**
 * Minimal HTTP/1.1 client that talks over a USB bulk pipe, which is how IPP-USB (USB interface protocol 4)
 * carries IPP and eSCL. Handles Content-Length, chunked and "read until close" bodies and 100-Continue.
 */
class HttpOverPipe(private val pipe: UsbPipe, private val ioTimeoutMs: Int = 30_000) {
    private var buf = ByteArray(8192)
    private var start = 0
    private var end = 0
    private val avail get() = end - start

    fun request(method: String, path: String, headers: Map<String, String> = emptyMap(), body: ByteArray? = null): HttpResponse =
        requestStream(method, path, headers, body?.inputStream(), body?.size?.toLong())

    /** [length] == null with a body means chunked transfer encoding (streaming, unknown size). */
    fun requestStream(method: String, path: String, headers: Map<String, String>, body: InputStream?, length: Long?): HttpResponse {
        val head = StringBuilder("$method $path HTTP/1.1\r\nHost: localhost\r\nUser-Agent: UsbCopierPrint/1.0\r\n")
        headers.forEach { (k, v) -> head.append(k).append(": ").append(v).append("\r\n") }
        val chunked = body != null && length == null
        when {
            chunked -> head.append("Transfer-Encoding: chunked\r\n")
            body != null -> head.append("Content-Length: ").append(length).append("\r\n")
            method == "POST" -> head.append("Content-Length: 0\r\n")
        }
        head.append("\r\n")
        pipe.write(head.toString().toByteArray(Charsets.ISO_8859_1))

        if (body != null) {
            val chunk = ByteArray(16 * 1024)
            var sent = 0L
            while (true) {
                val n = body.read(chunk)
                if (n < 0) break
                if (n == 0) continue
                if (chunked) pipe.write(Integer.toHexString(n).toByteArray() + CRLF)
                pipe.write(chunk, 0, n)
                if (chunked) pipe.write(CRLF)
                sent += n
            }
            if (chunked) pipe.write("0\r\n\r\n".toByteArray())
            else if (sent != length) throw IOException("Body length mismatch: declared $length, sent $sent")
        }
        return readResponse(method)
    }

    // ---------------------------------------------------------------- response

    private fun readResponse(method: String): HttpResponse {
        while (true) {
            val statusLine = readLine()
            val m = Regex("^HTTP/1\\.[01] (\\d{3})\\s*(.*)$").find(statusLine) ?: throw IOException("Bad HTTP status line: $statusLine")
            val status = m.groupValues[1].toInt()
            val headers = HashMap<String, String>()
            while (true) {
                val line = readLine()
                if (line.isEmpty()) break
                val i = line.indexOf(':')
                if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
            }
            if (status == 100) continue // interim response, real one follows
            val body = when {
                method == "HEAD" || status == 204 || status == 304 -> ByteArray(0)
                headers["transfer-encoding"]?.lowercase()?.contains("chunked") == true -> readChunked()
                headers["content-length"] != null -> readExactly(headers["content-length"]!!.toInt())
                else -> readUntilClose()
            }
            return HttpResponse(status, m.groupValues[2], headers, body)
        }
    }

    private fun readChunked(): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val size = readLine().substringBefore(';').trim().toInt(16)
            if (size == 0) {
                while (readLine().isNotEmpty()) { /* trailers */ }
                return out.toByteArray()
            }
            out.write(readExactly(size))
            readLine() // CRLF after the chunk
        }
    }

    private fun readExactly(n: Int): ByteArray {
        val out = ByteArray(n)
        val take = minOf(n, avail)
        System.arraycopy(buf, start, out, 0, take)
        start += take
        var pos = take
        val deadline = System.currentTimeMillis() + ioTimeoutMs
        while (pos < n) {
            val r = pipe.read(out, pos, n - pos, 1000)
            if (r < 0) throw IOException("USB device disconnected")
            if (r == 0 && System.currentTimeMillis() > deadline) throw IOException("USB read timed out")
            if (r > 0) pos += r
        }
        return out
    }

    private fun readUntilClose(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(buf, start, avail); start = end
        val tmp = ByteArray(16384)
        var idle = 0
        while (idle < 3) {
            val r = pipe.read(tmp, 0, tmp.size, 1000)
            if (r < 0) break
            if (r == 0) idle++ else { idle = 0; out.write(tmp, 0, r) }
        }
        return out.toByteArray()
    }

    private fun readLine(): String {
        val deadline = System.currentTimeMillis() + ioTimeoutMs
        while (true) {
            for (i in start until end - 1) {
                if (buf[i] == CR && buf[i + 1] == LF) {
                    val s = String(buf, start, i - start, Charsets.ISO_8859_1)
                    start = i + 2
                    return s
                }
            }
            if (end == buf.size) { // make room
                if (start > 0) { System.arraycopy(buf, start, buf, 0, avail); end -= start; start = 0 }
                else buf = buf.copyOf(buf.size * 2)
            }
            val r = pipe.read(buf, end, buf.size - end, 1000)
            if (r < 0) throw IOException("USB device disconnected")
            if (r == 0 && System.currentTimeMillis() > deadline) throw IOException("USB read timed out")
            if (r > 0) end += r
        }
    }

    private companion object {
        const val CR = '\r'.code.toByte()
        const val LF = '\n'.code.toByte()
        val CRLF = byteArrayOf(CR, LF)
    }
}
