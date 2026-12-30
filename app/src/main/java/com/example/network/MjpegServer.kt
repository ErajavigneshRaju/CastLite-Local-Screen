package com.example.network

import android.os.Build
import android.util.Log
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Hardened, zero-dependency embedded HTTP MJPEG server built on java.net.ServerSocket.
 *
 * Security protections:
 *  - Accepts connections ONLY from local/private LAN IPv4 peers
 *  - Optional 4-digit Access PIN (ON by default) checked in constant time
 *  - HttpOnly SameSite=Strict session cookie issued after PIN verification
 *  - Per-IP brute-force lockout after 5 failed PIN attempts
 *  - Concurrent viewer cap (max 4) and bounded HTTP request header parsing
 *  - Strict CSP, X-Frame-Options: DENY, X-Content-Type-Options: nosniff, Referrer-Policy
 *  - No wildcard CORS headers and never logs PINs or session tokens
 */
class MjpegServer(
    private val preferredPorts: IntRange = 8080..8089,
    initialRequirePin: Boolean = true,
    initialPin: String = generatePin(),
    private val onViewerCountChanged: (Int) -> Unit = {}
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val clientSockets = Collections.synchronizedSet(mutableSetOf<Socket>())
    private val activeViewers = AtomicInteger(0)
    private val executor = Executors.newCachedThreadPool()
    private val htmlBytes: ByteArray = ViewerHtml.buildViewer().toByteArray(Charsets.UTF_8)

    private val frameLock = Object()
    @Volatile
    private var latestFrame: ByteArray? = null
    private val frameVersion = AtomicLong(0L)

    @Volatile
    var requirePin: Boolean = initialRequirePin
        private set

    @Volatile
    private var activePin: String = initialPin

    @Volatile
    private var sessionToken: String = generateSessionToken()

    private data class FailureRecord(val count: Int, val lockoutUntilMs: Long)
    private val failedAttempts = ConcurrentHashMap<String, FailureRecord>()

    var boundPort: Int = preferredPorts.first
        private set

    var usedFallbackPort: Boolean = false
        private set

    @Volatile
    private var currentFpsHint: Int = 0

    fun updateSecurity(requirePin: Boolean, newPin: String? = null) {
        val pinChanged = newPin != null && newPin != activePin
        this.requirePin = requirePin
        if (!newPin.isNullOrBlank()) {
            this.activePin = newPin
        }
        if (pinChanged) {
            this.sessionToken = generateSessionToken()
            failedAttempts.clear()
            disconnectAllClients()
        }
    }

    @Throws(IOException::class)
    fun start(): Int {
        if (running.get()) return boundPort

        var lastError: IOException? = null
        var socket: ServerSocket? = null
        for (port in preferredPorts) {
            try {
                socket = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(port), 16)
                }
                boundPort = port
                usedFallbackPort = port != preferredPorts.first
                break
            } catch (e: IOException) {
                lastError = e
                Log.w(TAG, "Port $port unavailable, trying next port")
            }
        }

        val activeServer = socket ?: throw (lastError ?: IOException("No free port in $preferredPorts"))
        serverSocket = activeServer
        running.set(true)

        executor.execute { acceptLoop(activeServer) }
        Log.i(TAG, "MJPEG server started on port $boundPort (pinRequired=$requirePin)")
        return boundPort
    }

    /** Publishes a newly encoded JPEG frame to all authenticated streaming clients. */
    fun pushFrame(jpegBytes: ByteArray, measuredFps: Int) {
        currentFpsHint = measuredFps
        synchronized(frameLock) {
            latestFrame = jpegBytes
            frameVersion.incrementAndGet()
            frameLock.notifyAll()
        }
    }

    fun getViewerCount(): Int = activeViewers.get()

    fun stop() {
        if (!running.compareAndSet(true, false)) return

        synchronized(frameLock) {
            frameLock.notifyAll()
        }
        try {
            serverSocket?.close()
        } catch (_: IOException) {
        }
        serverSocket = null

        disconnectAllClients()
        failedAttempts.clear()
        executor.shutdownNow()
        Log.i(TAG, "MJPEG server stopped")
    }

    private fun disconnectAllClients() {
        val socketsSnapshot = synchronized(clientSockets) { clientSockets.toList() }
        socketsSnapshot.forEach { sock ->
            try {
                sock.close()
            } catch (_: IOException) {
            }
        }
        clientSockets.clear()
        if (activeViewers.getAndSet(0) != 0) {
            onViewerCountChanged(0)
        }
    }

    private fun acceptLoop(server: ServerSocket) {
        while (running.get() && !server.isClosed) {
            try {
                val client = server.accept()
                // Reject non-LAN / public IP peers immediately.
                if (!NetworkUtils.isLocalPeer(client.inetAddress)) {
                    try {
                        client.close()
                    } catch (_: IOException) {
                    }
                    continue
                }
                client.tcpNoDelay = true
                client.soTimeout = CLIENT_SO_TIMEOUT_MS
                clientSockets.add(client)
                executor.execute { handleClient(client) }
            } catch (_: SocketException) {
                break
            } catch (e: IOException) {
                if (running.get()) {
                    Log.w(TAG, "Accept error", e)
                }
            }
        }
    }

    private fun handleClient(socket: Socket) {
        try {
            val remoteIp = socket.inetAddress?.hostAddress.orEmpty()
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.ISO_8859_1))
            val requestLine = readBoundedLine(reader) ?: return

            var cookieHeader: String? = null
            var headerCount = 0
            while (headerCount < MAX_HEADERS) {
                val line = readBoundedLine(reader) ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Cookie:", ignoreCase = true)) {
                    cookieHeader = line.substringAfter(':').trim()
                }
                headerCount++
            }

            val parsed = parseRequest(requestLine)
            val output = BufferedOutputStream(socket.getOutputStream(), STREAM_BUFFER_BYTES)

            // Only allow read-only GET / HEAD requests.
            if (parsed.method != "GET" && parsed.method != "HEAD") {
                serveSimpleStatus(output, "405 Method Not Allowed", "Method not allowed")
                return
            }

            val providedPin = NetworkUtils.extractQueryParam(parsed.rawQuery, "pin")
            val hasValidCookie = isSessionCookieValid(cookieHeader, sessionToken)
            val isLockedOut = isIpLockedOut(remoteIp)

            if (requirePin) {
                val authorized = when {
                    hasValidCookie -> true
                    !providedPin.isNullOrBlank() && !isLockedOut -> {
                        val match = constantTimeEquals(providedPin.trim(), activePin)
                        if (match) {
                            failedAttempts.remove(remoteIp)
                        } else {
                            recordFailedAttempt(remoteIp)
                        }
                        match
                    }
                    else -> false
                }

                if (!authorized) {
                    if (parsed.path == "/" || parsed.path == "/index.html") {
                        val msg = when {
                            isLockedOut -> "Too many attempts. Try again in 30 seconds."
                            !providedPin.isNullOrBlank() -> "Incorrect PIN. Check the phone screen."
                            else -> ""
                        }
                        servePinGate(output, msg, statusCode = if (isLockedOut) "429 Too Many Requests" else "401 Unauthorized")
                    } else {
                        serveSimpleStatus(
                            output,
                            if (isLockedOut) "429 Too Many Requests" else "401 Unauthorized",
                            if (isLockedOut) "Too many attempts" else "Access PIN required"
                        )
                    }
                    return
                }
            }

            val issueCookie = requirePin && !hasValidCookie && !providedPin.isNullOrBlank()

            when (parsed.path) {
                "/", "/index.html" -> serveHtml(output, issueCookie)
                "/stream.mjpg", "/stream" -> serveMjpegStream(socket, output)
                "/snapshot.jpg" -> serveSnapshot(output)
                "/status" -> serveStatus(output)
                "/favicon.ico" -> serveNoContent(output)
                else -> serveSimpleStatus(output, "404 Not Found", "Not found")
            }
        } catch (_: IOException) {
            // Client disconnected or timed out.
        } finally {
            clientSockets.remove(socket)
            try {
                socket.close()
            } catch (_: IOException) {
            }
        }
    }

    private fun readBoundedLine(reader: BufferedReader): String? {
        val sb = StringBuilder(128)
        while (sb.length < MAX_HEADER_LINE_LEN) {
            val ch = reader.read()
            if (ch == -1) return if (sb.isEmpty()) null else sb.toString()
            if (ch == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(ch.toChar())
        }
        return null
    }

    private fun isIpLockedOut(ip: String): Boolean {
        val record = failedAttempts[ip] ?: return false
        if (record.lockoutUntilMs == 0L) return false
        if (System.currentTimeMillis() >= record.lockoutUntilMs) {
            failedAttempts.remove(ip)
            return false
        }
        return true
    }

    private fun recordFailedAttempt(ip: String) {
        if (ip.isBlank()) return
        val now = System.currentTimeMillis()
        val prev = failedAttempts[ip]
        val nextCount = if (prev != null && now < prev.lockoutUntilMs) prev.count else (prev?.count ?: 0) + 1
        val lockout = if (nextCount >= MAX_PIN_ATTEMPTS) now + LOCKOUT_DURATION_MS else 0L
        failedAttempts[ip] = FailureRecord(nextCount, lockout)
    }

    private fun appendSecurityHeaders(sb: StringBuilder, includeCsp: Boolean = false) {
        sb.append("X-Content-Type-Options: nosniff\r\n")
        sb.append("X-Frame-Options: DENY\r\n")
        sb.append("Referrer-Policy: no-referrer\r\n")
        if (includeCsp) {
            sb.append(
                "Content-Security-Policy: default-src 'self'; img-src 'self' data:; " +
                    "style-src 'self' 'unsafe-inline'; script-src 'self' 'unsafe-inline'; " +
                    "frame-ancestors 'none'; form-action 'self'\r\n"
            )
        }
    }

    private fun servePinGate(out: BufferedOutputStream, errorMessage: String, statusCode: String) {
        val body = ViewerHtml.buildPinGate(errorMessage).toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 ").append(statusCode).append("\r\n")
            append("Content-Type: text/html; charset=utf-8\r\n")
            append("Cache-Control: no-store, no-cache, must-revalidate\r\n")
            appendSecurityHeaders(this, includeCsp = true)
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.ISO_8859_1)
        out.write(header)
        out.write(body)
        out.flush()
    }

    private fun serveHtml(out: BufferedOutputStream, issueCookie: Boolean) {
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: text/html; charset=utf-8\r\n")
            append("Cache-Control: no-store, no-cache, must-revalidate\r\n")
            if (issueCookie) {
                append("Set-Cookie: ").append(SESSION_COOKIE_NAME).append('=').append(sessionToken)
                    .append("; Path=/; HttpOnly; SameSite=Strict\r\n")
            }
            appendSecurityHeaders(this, includeCsp = true)
            append("Content-Length: ").append(htmlBytes.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.ISO_8859_1)
        out.write(header)
        out.write(htmlBytes)
        out.flush()
    }

    private fun serveSnapshot(out: BufferedOutputStream) {
        val frame = latestFrame
        if (frame == null) {
            serveSimpleStatus(out, "503 Service Unavailable", "Waiting for frame")
            return
        }
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: image/jpeg\r\n")
            append("Cache-Control: no-store\r\n")
            appendSecurityHeaders(this)
            append("Content-Length: ").append(frame.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.ISO_8859_1)
        out.write(header)
        out.write(frame)
        out.flush()
    }

    private fun serveStatus(out: BufferedOutputStream) {
        val device = "${Build.MANUFACTURER} ${Build.MODEL}".replace("\"", "")
        val body = """{"running":${running.get()},"viewers":${activeViewers.get()},"fps":$currentFpsHint,"port":$boundPort,"device":"$device"}"""
            .toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Cache-Control: no-store\r\n")
            appendSecurityHeaders(this)
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.ISO_8859_1)
        out.write(header)
        out.write(body)
        out.flush()
    }

    private fun serveSimpleStatus(out: BufferedOutputStream, status: String, message: String) {
        val body = message.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 ").append(status).append("\r\n")
            append("Content-Type: text/plain; charset=utf-8\r\n")
            append("Cache-Control: no-store\r\n")
            appendSecurityHeaders(this)
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.ISO_8859_1)
        out.write(header)
        out.write(body)
        out.flush()
    }

    private fun serveNoContent(out: BufferedOutputStream) {
        out.write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
        out.flush()
    }

    private fun serveMjpegStream(socket: Socket, out: BufferedOutputStream) {
        if (activeViewers.get() >= MAX_CONCURRENT_VIEWERS) {
            serveSimpleStatus(out, "503 Service Unavailable", "Viewer limit reached")
            return
        }

        socket.soTimeout = 0
        val count = activeViewers.incrementAndGet()
        onViewerCountChanged(count)

        try {
            val streamHeader = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: multipart/x-mixed-replace; boundary=").append(BOUNDARY).append("\r\n")
                append("Cache-Control: no-store, no-cache, must-revalidate, pre-check=0, post-check=0, max-age=0\r\n")
                append("Pragma: no-cache\r\n")
                appendSecurityHeaders(this)
                append("Connection: close\r\n\r\n")
            }.toByteArray(Charsets.ISO_8859_1)
            out.write(streamHeader)
            out.flush()

            var lastSentVersion = -1L
            while (running.get() && !socket.isClosed) {
                var frameToSend: ByteArray? = null
                synchronized(frameLock) {
                    if (frameVersion.get() == lastSentVersion || latestFrame == null) {
                        try {
                            frameLock.wait(KEEPALIVE_WAIT_MS)
                        } catch (_: InterruptedException) {
                            return
                        }
                    }
                    val currentVer = frameVersion.get()
                    if (latestFrame != null && currentVer != lastSentVersion) {
                        frameToSend = latestFrame
                        lastSentVersion = currentVer
                    }
                }

                val bytes = frameToSend ?: continue
                val partHeader = (
                    "--$BOUNDARY\r\n" +
                        "Content-Type: image/jpeg\r\n" +
                        "Content-Length: ${bytes.size}\r\n\r\n"
                    ).toByteArray(Charsets.ISO_8859_1)
                out.write(partHeader)
                out.write(bytes)
                out.write(CRLF)
                out.flush()
            }
        } finally {
            val remaining = activeViewers.decrementAndGet().coerceAtLeast(0)
            onViewerCountChanged(remaining)
        }
    }

    internal data class ParsedRequest(
        val method: String,
        val path: String,
        val rawQuery: String?
    )

    companion object {
        private const val TAG = "MjpegServer"
        const val BOUNDARY = "castlocalframe"
        const val SESSION_COOKIE_NAME = "castlocal_session"
        private const val MAX_CONCURRENT_VIEWERS = 4
        private const val MAX_PIN_ATTEMPTS = 5
        private const val LOCKOUT_DURATION_MS = 30_000L
        private val CRLF = "\r\n".toByteArray(Charsets.ISO_8859_1)
        private const val CLIENT_SO_TIMEOUT_MS = 6_000
        private const val KEEPALIVE_WAIT_MS = 2_000L
        private const val STREAM_BUFFER_BYTES = 32 * 1024
        private const val MAX_HEADERS = 64
        private const val MAX_HEADER_LINE_LEN = 2048
        private val secureRandom = SecureRandom()

        fun generatePin(): String =
            (1000 + secureRandom.nextInt(9000)).toString()

        private fun generateSessionToken(): String {
            val bytes = ByteArray(16)
            secureRandom.nextBytes(bytes)
            val hex = StringBuilder(32)
            for (b in bytes) {
                hex.append(String.format("%02x", b))
            }
            return hex.toString()
        }

        internal fun constantTimeEquals(a: String, b: String): Boolean =
            MessageDigest.isEqual(
                a.toByteArray(Charsets.UTF_8),
                b.toByteArray(Charsets.UTF_8)
            )

        internal fun isSessionCookieValid(cookieHeader: String?, expectedToken: String): Boolean {
            if (cookieHeader.isNullOrBlank()) return false
            for (part in cookieHeader.split(';')) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val key = part.substring(0, eq).trim()
                val value = part.substring(eq + 1).trim()
                if (key == SESSION_COOKIE_NAME) {
                    return constantTimeEquals(value, expectedToken)
                }
            }
            return false
        }

        internal fun parseRequest(requestLine: String): ParsedRequest {
            val parts = requestLine.trim().split(" ")
            val method = parts.firstOrNull()?.uppercase() ?: "GET"
            if (parts.size < 2) return ParsedRequest(method, "/", null)
            val rawTarget = parts[1]
            val qIndex = rawTarget.indexOf('?')
            return if (qIndex >= 0) {
                ParsedRequest(method, rawTarget.substring(0, qIndex), rawTarget.substring(qIndex + 1))
            } else {
                ParsedRequest(method, rawTarget, null)
            }
        }

        internal fun parseRequestPath(requestLine: String): String =
            parseRequest(requestLine).path
    }
}
