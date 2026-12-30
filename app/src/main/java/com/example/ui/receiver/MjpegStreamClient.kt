package com.example.ui.receiver

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.example.network.NetworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Hardened, zero-dependency MJPEG HTTP stream reader used by TV Receiver Mode.
 * Enforces LAN-only connections and reports 401/429 PIN challenges cleanly.
 */
object MjpegStreamClient {

    suspend fun streamFrames(
        streamUrl: String,
        onFrame: (Bitmap) -> Unit,
        onStateChanged: (isConnected: Boolean, statusText: String, authRequired: Boolean) -> Unit
    ) = withContext(Dispatchers.IO) {
        val parsedHost = try {
            URL(streamUrl).host
        } catch (_: Exception) {
            null
        }
        if (!NetworkUtils.isPrivateOrLoopbackHost(parsedHost)) {
            onStateChanged(false, "Blocked: only local Wi-Fi addresses are allowed.", false)
            return@withContext
        }

        val decodeOptions = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val frameBuffer = ByteArrayOutputStream(128 * 1024)
        while (currentCoroutineContext().isActive) {
            var connection: HttpURLConnection? = null
            try {
                onStateChanged(false, "Connecting…", false)
                connection = (URL(streamUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5_000
                    readTimeout = 8_000
                    useCaches = false
                    instanceFollowRedirects = false
                    setRequestProperty("Cache-Control", "no-cache")
                }
                connection.connect()
                val code = connection.responseCode
                if (code == 401 || code == 403) {
                    onStateChanged(false, "Access PIN required", true)
                    return@withContext
                }
                if (code == 429) {
                    onStateChanged(false, "Too many attempts. Wait 30 seconds.", true)
                    return@withContext
                }
                if (code !in 200..299) {
                    onStateChanged(false, "Reconnecting… (HTTP $code)", false)
                    delay(1_200L)
                    continue
                }

                onStateChanged(true, "Connected", false)
                val input = BufferedInputStream(connection.inputStream, 32 * 1024)
                var prevByte = -1
                var inFrame = false
                frameBuffer.reset()

                while (currentCoroutineContext().isActive) {
                    val b = input.read()
                    if (b == -1) break

                    if (!inFrame) {
                        if (prevByte == 0xFF && b == 0xD8) {
                            inFrame = true
                            frameBuffer.reset()
                            frameBuffer.write(0xFF)
                            frameBuffer.write(0xD8)
                        }
                    } else {
                        frameBuffer.write(b)
                        if (prevByte == 0xFF && b == 0xD9) {
                            inFrame = false
                            val bytes = frameBuffer.toByteArray()
                            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOptions)
                            if (bitmap != null) {
                                onFrame(bitmap)
                            }
                        } else if (frameBuffer.size() > MAX_FRAME_BYTES) {
                            inFrame = false
                            frameBuffer.reset()
                        }
                    }
                    prevByte = b
                }
            } catch (_: Exception) {
                if (!currentCoroutineContext().isActive) break
                onStateChanged(false, "Reconnecting…", false)
            } finally {
                try {
                    connection?.disconnect()
                } catch (_: Exception) {
                }
            }
            if (currentCoroutineContext().isActive) {
                delay(1_200L)
            }
        }
    }

    private const val MAX_FRAME_BYTES = 8 * 1024 * 1024
}
