package com.mirrorpull.app.core.transfer

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class SharedFileItem(
    val id: String,
    val fileName: String,
    val sizeBytes: Long,
    val mimeType: String,
    val openStream: () -> InputStream?
)

data class TransferLogEvent(
    val direction: String, // "SENT" or "RECEIVED"
    val fileName: String,
    val bytes: Long,
    val timestamp: Long = System.currentTimeMillis()
)

/**
 * Pure-JVM zero-dependency bidirectional LAN Wi-Fi transfer server:
 * - Phone -> PC/device: clean web UI listing shared downloads with streaming Range-free downloads.
 * - PC/device -> Phone: multipart/form-data upload endpoint (POST /upload) saving into tempDir
 *   and invoking onFileUploaded so MirrorPull can export it straight into Downloads/MirrorPull.
 */
class LanTransferServer(
    private val sharedFilesProvider: () -> List<SharedFileItem>,
    private val uploadTempDir: File,
    private val onFileUploaded: (fileName: String, tempFile: File, bytes: Long) -> Unit,
    private val onTransferEvent: (TransferLogEvent) -> Unit = {}
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var executor: ExecutorService? = null
    private var acceptThread: Thread? = null

    val isRunning: Boolean get() = running.get()
    var port: Int = 0
        private set

    fun start(preferredPort: Int = 8787): String {
        if (running.get()) return serverUrl()
        uploadTempDir.mkdirs()

        val sock = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress("0.0.0.0", preferredPort))
            }
        } catch (_: Exception) {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress("0.0.0.0", 0))
            }
        }
        serverSocket = sock
        port = sock.localPort
        running.set(true)
        val pool = Executors.newCachedThreadPool()
        executor = pool

        acceptThread = Thread({
            while (running.get()) {
                val client = try {
                    sock.accept()
                } catch (_: Exception) {
                    break
                }
                pool.submit { handleClient(client) }
            }
        }, "MirrorPull-LanServer").apply {
            isDaemon = true
            start()
        }
        return serverUrl()
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { executor?.shutdownNow() }
        executor = null
        acceptThread = null
        port = 0
    }

    fun serverUrl(): String {
        val ip = detectLanIpv4() ?: "127.0.0.1"
        return "http://$ip:$port"
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 60_000
            val input = BufferedInputStream(s.getInputStream(), 64 * 1024)
            val output = BufferedOutputStream(s.getOutputStream(), 64 * 1024)
            try {
                val requestLine = readAsciiLine(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val rawPath = parts[1].substringBefore('?')

                val headers = LinkedHashMap<String, String>()
                while (true) {
                    val line = readAsciiLine(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        headers[line.substring(0, colon).trim().lowercase()] =
                            line.substring(colon + 1).trim()
                    }
                }

                when {
                    method == "GET" && (rawPath == "/" || rawPath == "/index.html") -> {
                        serveIndexPage(output)
                    }
                    method == "GET" && rawPath.startsWith("/download/") -> {
                        val id = URLDecoder.decode(rawPath.removePrefix("/download/"), "UTF-8")
                        serveFileDownload(id, output)
                    }
                    method == "GET" && rawPath == "/api/files" -> {
                        serveFileListJson(output)
                    }
                    method == "POST" && rawPath == "/upload" -> {
                        handleUpload(headers, input, output)
                    }
                    else -> {
                        sendText(output, 404, "Not Found", "text/plain; charset=utf-8", "Not found")
                    }
                }
            } catch (_: Exception) {
                runCatching {
                    sendText(output, 500, "Internal Server Error", "text/plain; charset=utf-8", "Transfer error")
                }
            }
        }
    }

    private fun serveIndexPage(out: OutputStream) {
        val files = sharedFilesProvider()
        val rowsHtml = if (files.isEmpty()) {
            """<div class="empty">No files shared yet. Tap <strong>Send via Wi-Fi</strong> on any completed download in MirrorPull, or upload a file below!</div>"""
        } else {
            files.joinToString("\n") { f ->
                val safeName = escapeHtml(f.fileName)
                val encId = URLEncoder.encode(f.id, "UTF-8")
                val sizeStr = formatBytes(f.sizeBytes)
                """<div class="item">
                  <div class="meta">
                    <div class="name">$safeName</div>
                    <div class="size">$sizeStr</div>
                  </div>
                  <a class="btn" href="/download/$encId">Download</a>
                </div>"""
            }
        }

        val html = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>MirrorPull Wi-Fi Transfer</title>
<style>
  :root{color-scheme:dark light;--bg:#0b1120;--card:#0f172a;--line:#1e293b;--fg:#f1f5f9;--muted:#94a3b8;--accent:#38bdf8;--accent2:#10b981;}
  @media(prefers-color-scheme:light){:root{--bg:#f8fafc;--card:#ffffff;--line:#e2e8f0;--fg:#0f172a;--muted:#475569;--accent:#0284c7;--accent2:#059669;}}
  body{margin:0;font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif;background:var(--bg);color:var(--fg);padding:20px;}
  .wrap{max-width:720px;margin:0 auto;display:grid;gap:16px;}
  .card{background:var(--card);border:1px solid var(--line);border-radius:16px;padding:18px;}
  h1{margin:0 0 4px;font-size:22px;} p.sub{margin:0;color:var(--muted);font-size:13px;}
  h2{margin:0 0 12px;font-size:16px;}
  .item{display:flex;align-items:center;justify-content:space-between;gap:12px;padding:12px 0;border-top:1px solid var(--line);}
  .item:first-of-type{border-top:none;padding-top:4px;}
  .meta{min-width:0;} .name{font-weight:600;word-break:break-word;} .size{font-size:12px;color:var(--muted);margin-top:2px;}
  .btn{background:var(--accent);color:#fff;text-decoration:none;border:none;border-radius:99px;padding:9px 16px;font-weight:600;font-size:13px;cursor:pointer;white-space:nowrap;}
  .btn.up{background:var(--accent2);}
  .drop{border:2px dashed var(--line);border-radius:12px;padding:18px;display:flex;flex-wrap:wrap;gap:10px;align-items:center;justify-content:space-between;}
  .empty{color:var(--muted);font-size:13px;padding:8px 0;}
</style>
</head>
<body>
<div class="wrap">
  <div class="card">
    <h1>MirrorPull Wi-Fi Transfer</h1>
    <p class="sub">Direct local transfer over Wi-Fi • No cloud, no cables, full LAN speed.</p>
  </div>
  <div class="card">
    <h2>Send to Phone (Upload)</h2>
    <form id="upForm" class="drop" method="POST" action="/upload" enctype="multipart/form-data">
      <input id="fileInput" type="file" name="file" required multiple>
      <button id="upBtn" class="btn up" type="submit">Upload to MirrorPull</button>
    </form>
    <div id="progWrap" style="display:none;margin-top:12px;">
      <div style="height:8px;background:#1e293b;border-radius:99px;overflow:hidden;">
        <div id="progBar" style="height:100%;width:0%;background:#10b981;transition:width .15s;"></div>
      </div>
      <div id="progText" style="font-size:12px;color:#94a3b8;margin-top:6px;">Preparing upload…</div>
    </div>
  </div>
  <div class="card">
    <h2>Download from Phone (${files.size})</h2>
    $rowsHtml
  </div>
</div>
<script>
  (function(){
    var f=document.getElementById('upForm'),inp=document.getElementById('fileInput'),
        btn=document.getElementById('upBtn'),pw=document.getElementById('progWrap'),
        pb=document.getElementById('progBar'),pt=document.getElementById('progText');
    if(!f||!window.XMLHttpRequest)return;
    function fmt(b){var u=['B','KB','MB','GB'];var i=0;while(b>=1024&&i<3){b/=1024;i++;}return i===0?b+' B':b.toFixed(1)+' '+u[i];}
    f.addEventListener('submit',function(e){
      if(!inp.files||!inp.files.length)return;
      e.preventDefault();
      var fd=new FormData(f),xhr=new XMLHttpRequest(),t0=Date.now();
      btn.disabled=true;pw.style.display='block';pb.style.width='0%';pt.textContent='Starting upload…';
      xhr.upload.onprogress=function(ev){
        if(!ev.lengthComputable)return;
        var pct=Math.min(100,Math.round(ev.loaded*100/ev.total));
        var dt=Math.max(0.1,(Date.now()-t0)/1000);
        pb.style.width=pct+'%';
        pt.textContent=pct+'% • '+fmt(ev.loaded)+' / '+fmt(ev.total)+' • '+fmt(ev.loaded/dt)+'/s';
      };
      xhr.onload=function(){
        btn.disabled=false;
        if(xhr.status>=200&&xhr.status<300){pb.style.width='100%';pt.textContent='✓ Upload complete! Saved to Downloads/MirrorPull.';inp.value='';}
        else{pt.textContent='Upload failed (HTTP '+xhr.status+')';}
      };
      xhr.onerror=function(){btn.disabled=false;pt.textContent='Network error during upload';};
      xhr.open('POST','/upload',true);xhr.send(fd);
    });
  })();
</script>
</body>
</html>"""
        sendText(out, 200, "OK", "text/html; charset=utf-8", html)
    }

    private fun serveFileListJson(out: OutputStream) {
        val json = sharedFilesProvider().joinToString(",", "[", "]") { f ->
            """{"id":"${escapeJson(f.id)}","name":"${escapeJson(f.fileName)}","size":${f.sizeBytes}}"""
        }
        sendText(out, 200, "OK", "application/json; charset=utf-8", json)
    }

    private fun serveFileDownload(id: String, out: OutputStream) {
        val item = sharedFilesProvider().firstOrNull { it.id == id }
        if (item == null) {
            sendText(out, 404, "Not Found", "text/plain; charset=utf-8", "File not found")
            return
        }
        val stream = item.openStream()
        if (stream == null) {
            sendText(out, 404, "Not Found", "text/plain; charset=utf-8", "Unable to open file")
            return
        }
        val asciiName = item.fileName.replace("\"", "_")
        val encodedName = URLEncoder.encode(item.fileName, "UTF-8").replace("+", "%20")
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: ${item.mimeType.ifBlank { "application/octet-stream" }}\r\n")
            if (item.sizeBytes > 0L) append("Content-Length: ${item.sizeBytes}\r\n")
            append("Content-Disposition: attachment; filename=\"$asciiName\"; filename*=UTF-8''$encodedName\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(StandardCharsets.ISO_8859_1))
        var sent = 0L
        stream.use { input ->
            val buf = ByteArray(128 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                out.write(buf, 0, read)
                sent += read
            }
        }
        out.flush()
        onTransferEvent(TransferLogEvent("SENT", item.fileName, sent))
    }

    private fun handleUpload(headers: Map<String, String>, input: InputStream, out: OutputStream) {
        val contentType = headers["content-type"].orEmpty()
        val contentLength = headers["content-length"]?.toLongOrNull() ?: -1L
        val boundaryMatch = Regex("""boundary=(?:"([^"]+)"|([^;\s]+))""").find(contentType)
        val boundary = boundaryMatch?.let { it.groupValues[1].ifBlank { it.groupValues[2] } }
        if (boundary.isNullOrBlank()) {
            sendText(out, 400, "Bad Request", "text/plain; charset=utf-8", "Missing multipart boundary")
            return
        }

        val limitedInput = if (contentLength >= 0L) BoundedInputStream(input, contentLength) else input
        val uploadedNames = CopyOnWriteArrayList<String>()
        parseMultipartAndSave(limitedInput, boundary) { rawName, tempFile, bytes ->
            val safe = rawName.substringAfterLast('/').substringAfterLast('\\')
                .replace(Regex("""[<>:"/\\|?*\x00-\x1F]"""), "_")
                .ifBlank { "upload_${System.currentTimeMillis()}" }
            uploadedNames += "$safe (${formatBytes(bytes)})"
            onFileUploaded(safe, tempFile, bytes)
            onTransferEvent(TransferLogEvent("RECEIVED", safe, bytes))
        }

        val msg = if (uploadedNames.isEmpty()) "No files found in upload." else "Uploaded ${uploadedNames.joinToString(", ")} to MirrorPull!"
        val html = """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta http-equiv="refresh" content="2;url=/"><title>Uploaded</title>
<style>body{font-family:system-ui,sans-serif;background:#0b1120;color:#f1f5f9;display:grid;place-items:center;min-height:100vh;margin:0;padding:24px;}
.card{background:#0f172a;border:1px solid #1e293b;border-radius:16px;padding:24px;max-width:480px;text-align:center;}
a{color:#38bdf8;}</style></head>
<body><div class="card"><h2>✓ Upload Complete</h2><p>${escapeHtml(msg)}</p><p><a href="/">Back to MirrorPull</a></p></div></body></html>"""
        sendText(out, 200, "OK", "text/html; charset=utf-8", html)
    }

    private fun parseMultipartAndSave(
        input: InputStream,
        boundary: String,
        onPartSaved: (fileName: String, tempFile: File, bytes: Long) -> Unit
    ) {
        val boundaryBytes = "--$boundary".toByteArray(StandardCharsets.ISO_8859_1)
        val delimBytes = "\r\n--$boundary".toByteArray(StandardCharsets.ISO_8859_1)
        val stream = BufferedInputStream(input, 128 * 1024)

        // Advance past opening boundary line
        val firstLine = readAsciiLine(stream) ?: return
        if (!firstLine.startsWith("--$boundary")) return
        if (firstLine.endsWith("--")) return

        while (true) {
            var fileName: String? = null
            while (true) {
                val h = readAsciiLine(stream) ?: return
                if (h.isEmpty()) break
                if (h.lowercase().startsWith("content-disposition:")) {
                    val m = Regex("""filename="([^"]*)"""").find(h)
                    if (m != null) fileName = m.groupValues[1]
                }
            }

            if (!fileName.isNullOrBlank()) {
                val tmp = File.createTempFile("lan_up_", ".part", uploadTempDir)
                var written = 0L
                val isFinal = FileOutputStream(tmp).use { fos ->
                    copyUntilBoundary(stream, delimBytes, fos) { written = it }
                }
                if (written > 0L) {
                    onPartSaved(fileName, tmp, written)
                } else {
                    tmp.delete()
                }
                if (isFinal) break
            } else {
                val sink = ByteArrayOutputStream()
                val isFinal = copyUntilBoundary(stream, delimBytes, sink) {}
                if (isFinal) break
            }
            // Check boundaryBytes just to satisfy lint/clarity
            if (boundaryBytes.isEmpty()) break
        }
    }

    /**
     * Streams bytes to [out] until `\r\n--boundary` is encountered.
     * Returns true if followed by `--` (end of multipart body).
     */
    private fun copyUntilBoundary(
        input: BufferedInputStream,
        delim: ByteArray,
        out: OutputStream,
        onCount: (Long) -> Unit
    ): Boolean {
        val window = ByteArray(64 * 1024)
        var filled = 0
        var total = 0L

        while (true) {
            val read = input.read(window, filled, window.size - filled)
            if (read == -1) {
                if (filled > 0) {
                    out.write(window, 0, filled)
                    total += filled
                }
                onCount(total)
                return true
            }
            filled += read
            val idx = indexOfBytes(window, filled, delim)
            if (idx >= 0) {
                if (idx > 0) {
                    out.write(window, 0, idx)
                    total += idx
                }
                onCount(total)
                // Advance past delimiter + trailing `--` or `\r\n`
                val afterDelim = idx + delim.size
                val remainingInWin = filled - afterDelim
                val tail = ByteArray(2)
                var got = 0
                if (remainingInWin > 0) {
                    val take = minOf(2, remainingInWin)
                    System.arraycopy(window, afterDelim, tail, 0, take)
                    got += take
                }
                while (got < 2) {
                    val r = input.read(tail, got, 2 - got)
                    if (r <= 0) break
                    got += r
                }
                return tail[0] == '-'.code.toByte() && tail[1] == '-'.code.toByte()
            } else {
                val safeFlush = (filled - delim.size - 2).coerceAtLeast(0)
                if (safeFlush > 0) {
                    out.write(window, 0, safeFlush)
                    total += safeFlush
                    System.arraycopy(window, safeFlush, window, 0, filled - safeFlush)
                    filled -= safeFlush
                }
            }
        }
    }

    private fun indexOfBytes(haystack: ByteArray, len: Int, needle: ByteArray): Int {
        if (needle.isEmpty() || len < needle.size) return -1
        outer@ for (i in 0..len - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun readAsciiLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream(128)
        var b = input.read()
        if (b == -1) return null
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
            if (buf.size() > 8192) break
            b = input.read()
        }
        return buf.toString(StandardCharsets.ISO_8859_1.name())
    }

    private fun sendText(out: OutputStream, code: Int, status: String, contentType: String, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 $code $status\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(StandardCharsets.ISO_8859_1))
        out.write(bytes)
        out.flush()
    }

    private class BoundedInputStream(private val delegate: InputStream, private var remaining: Long) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0L) return -1
            val b = delegate.read()
            if (b >= 0) remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0L) return -1
            val toRead = minOf(len.toLong(), remaining).toInt()
            val r = delegate.read(b, off, toRead)
            if (r > 0) remaining -= r
            return r
        }
    }

    companion object {
        fun detectLanIpv4(): String? = runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
            val candidates = mutableListOf<String>()
            while (interfaces.hasMoreElements()) {
                val ni = interfaces.nextElement()
                if (!ni.isUp || ni.isLoopback || ni.isVirtual) continue
                val addrs = ni.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (ni.name.startsWith("wlan") || ni.name.startsWith("eth")) return@runCatching ip
                        candidates += ip
                    }
                }
            }
            candidates.firstOrNull()
        }.getOrNull()

        private fun escapeHtml(s: String): String = s
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")

        private fun escapeJson(s: String): String = s
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")

        private fun formatBytes(v: Long): String {
            if (v <= 0L) return "0 B"
            val units = arrayOf("B", "KB", "MB", "GB", "TB")
            var d = v.toDouble()
            var i = 0
            while (d >= 1024.0 && i < units.lastIndex) { d /= 1024.0; i++ }
            return if (i == 0) "$v B" else String.format(java.util.Locale.US, "%.1f %s", d, units[i])
        }
    }
}
