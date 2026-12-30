package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.example.MainActivity
import com.example.R
import com.example.model.CastStatus
import com.example.model.FpsPreset
import com.example.model.QualityPreset
import com.example.model.ResolutionPreset
import com.example.network.DiscoveryBeacon
import com.example.network.MjpegServer
import com.example.network.NetworkUtils
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Foreground service that owns the MediaProjection session, VirtualDisplay,
 * ImageReader JPEG encoder pipeline, hardened MJPEG HTTP server, and UDP beacon.
 *
 * Compatible with Android 5.0 (API 21) through Android 17+ (including Samsung One UI).
 */
class ScreenCastService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null
    private var mjpegServer: MjpegServer? = null
    private var discoveryBroadcaster: DiscoveryBeacon.Broadcaster? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var rawBufferBitmap: Bitmap? = null
    private var croppedBitmap: Bitmap? = null
    private var croppedCanvas: Canvas? = null
    private val srcRect = Rect()
    private val dstRect = Rect()
    private var jpegStream = ByteArrayOutputStream(128 * 1024)

    @Volatile
    private var activeResolution: ResolutionPreset = ResolutionPreset.DEFAULT

    @Volatile
    private var activeFpsCap: FpsPreset = FpsPreset.DEFAULT

    @Volatile
    private var activeQuality: QualityPreset = QualityPreset.DEFAULT

    @Volatile
    private var activeRequirePin: Boolean = true

    @Volatile
    private var activePin: String = MjpegServer.generatePin()

    @Volatile
    private var currentWidth: Int = 720

    @Volatile
    private var currentHeight: Int = 1280

    @Volatile
    private var isCapturing: Boolean = false

    private val lastFrameEncodeMs = AtomicLong(0L)
    private val fpsWindowStartMs = AtomicLong(0L)
    private val fpsFrameCounter = AtomicInteger(0)

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "MediaProjection stopped by system")
            stopMirroringAndSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val resultData = IntentCompat.getParcelableExtra(intent, EXTRA_RESULT_DATA, Intent::class.java)
                val resolution = ResolutionPreset.fromId(intent.getStringExtra(EXTRA_RESOLUTION))
                val fpsCap = FpsPreset.fromFps(intent.getIntExtra(EXTRA_FPS, FpsPreset.DEFAULT.fps))
                val quality = QualityPreset.fromPercent(intent.getIntExtra(EXTRA_QUALITY, QualityPreset.DEFAULT.percent))
                val requirePin = intent.getBooleanExtra(EXTRA_REQUIRE_PIN, true)
                val pin = intent.getStringExtra(EXTRA_ACCESS_PIN)?.takeIf { it.isNotBlank() }
                    ?: MjpegServer.generatePin()

                activeResolution = resolution
                activeFpsCap = fpsCap
                activeQuality = quality
                activeRequirePin = requirePin
                activePin = pin
                CastStateHolder.setSettings(
                    resolution = resolution,
                    fpsCap = fpsCap,
                    jpegQuality = quality,
                    requirePin = requirePin,
                    accessPin = pin
                )

                // Promote to foreground IMMEDIATELY before getMediaProjection() (mandatory on Android 14+).
                promoteToForeground(getString(R.string.status_starting))

                if (resultData == null) {
                    CastStateHolder.setStatus(CastStatus.Error("Missing screen capture permission token."))
                    stopSelf()
                    return START_NOT_STICKY
                }
                startMirroring(resultCode, resultData)
            }

            ACTION_UPDATE_SETTINGS -> {
                intent.getStringExtra(EXTRA_RESOLUTION)?.let { id ->
                    val newRes = ResolutionPreset.fromId(id)
                    val changed = newRes != activeResolution
                    activeResolution = newRes
                    CastStateHolder.setSettings(resolution = newRes)
                    if (changed && isCapturing) {
                        backgroundHandler?.post { reconfigureVirtualDisplay() }
                    }
                }
                if (intent.hasExtra(EXTRA_FPS)) {
                    val newFps = FpsPreset.fromFps(intent.getIntExtra(EXTRA_FPS, activeFpsCap.fps))
                    activeFpsCap = newFps
                    CastStateHolder.setSettings(fpsCap = newFps)
                }
                if (intent.hasExtra(EXTRA_QUALITY)) {
                    val newQ = QualityPreset.fromPercent(intent.getIntExtra(EXTRA_QUALITY, activeQuality.percent))
                    activeQuality = newQ
                    CastStateHolder.setSettings(jpegQuality = newQ)
                }
                if (intent.hasExtra(EXTRA_REQUIRE_PIN) || intent.hasExtra(EXTRA_ACCESS_PIN)) {
                    val reqPin = intent.getBooleanExtra(EXTRA_REQUIRE_PIN, activeRequirePin)
                    val newPin = intent.getStringExtra(EXTRA_ACCESS_PIN)?.takeIf { it.isNotBlank() }
                    activeRequirePin = reqPin
                    if (newPin != null) activePin = newPin
                    CastStateHolder.setSettings(requirePin = reqPin, accessPin = newPin)
                    mjpegServer?.updateSecurity(requirePin = reqPin, newPin = newPin)
                }
            }

            ACTION_STOP -> stopMirroringAndSelf()
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (isCapturing) {
            backgroundHandler?.postDelayed({
                if (isCapturing) reconfigureVirtualDisplay()
            }, 250L)
        }
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun startMirroring(resultCode: Int, resultData: Intent) {
        if (isCapturing) return
        CastStateHolder.setStatus(CastStatus.Starting)

        try {
            val network = NetworkUtils.getActiveLocalNetwork()
            val server = MjpegServer(
                preferredPorts = 8080..8089,
                initialRequirePin = activeRequirePin,
                initialPin = activePin,
                onViewerCountChanged = { viewers ->
                    val status = if (viewers > 0) {
                        CastStatus.Connected(viewers)
                    } else {
                        CastStatus.WaitingForViewer
                    }
                    CastStateHolder.update {
                        it.copy(
                            status = status,
                            viewerCount = viewers,
                            localIp = NetworkUtils.getActiveLocalNetwork().ipAddress
                        )
                    }
                    val urlText = CastStateHolder.state.value.streamUrl
                    val notifBody = if (viewers > 0) {
                        "${resources.getQuantityOrFallback(viewers)} · $urlText"
                    } else if (urlText.isNotBlank()) {
                        "Open $urlText on your TV"
                    } else {
                        getString(R.string.status_waiting)
                    }
                    updateNotification(notifBody)
                }
            )
            val boundPort = server.start()
            mjpegServer = server

            val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = projectionManager.getMediaProjection(resultCode, resultData)
                ?: throw IllegalStateException("System returned null MediaProjection.")
            mediaProjection = projection

            val thread = HandlerThread("CastLocalEncoder").apply { start() }
            val handler = Handler(thread.looper)
            handlerThread = thread
            backgroundHandler = handler

            // Register callback BEFORE createVirtualDisplay (required on Android 14 / API 34+).
            projection.registerCallback(projectionCallback, handler)

            acquireWakeLock()
            setupCaptureSurface(projection, handler)
            isCapturing = true

            val beacon = DiscoveryBeacon.Broadcaster()
            beacon.start(
                httpPort = boundPort,
                resolutionProvider = { activeResolution.label },
                pinRequiredProvider = { activeRequirePin }
            )
            discoveryBroadcaster = beacon

            val activeIp = network.ipAddress
            CastStateHolder.update {
                it.copy(
                    status = CastStatus.WaitingForViewer,
                    port = boundPort,
                    usedFallbackPort = server.usedFallbackPort,
                    localIp = activeIp,
                    viewerCount = 0,
                    currentFps = 0,
                    lastFrameBytes = 0
                )
            }
            val notifText = if (!activeIp.isNullOrBlank()) {
                "Open http://$activeIp:$boundPort on your TV"
            } else {
                getString(R.string.status_waiting)
            }
            updateNotification(notifText)
            Log.i(TAG, "Mirroring started on port $boundPort ($currentWidth x $currentHeight)")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start screen mirroring", e)
            CastStateHolder.setStatus(
                CastStatus.Error(e.localizedMessage ?: "Failed to start mirroring server.")
            )
            cleanup()
            stopSelf()
        }
    }

    private fun setupCaptureSurface(projection: MediaProjection, handler: Handler) {
        val (targetWidth, targetHeight, densityDpi) = computeCaptureDimensions(activeResolution)
        currentWidth = targetWidth
        currentHeight = targetHeight

        val reader = ImageReader.newInstance(
            targetWidth,
            targetHeight,
            PixelFormat.RGBA_8888,
            2
        )
        reader.setOnImageAvailableListener({ ir -> processNextImage(ir) }, handler)
        imageReader = reader

        virtualDisplay = projection.createVirtualDisplay(
            VIRTUAL_DISPLAY_NAME,
            targetWidth,
            targetHeight,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler
        )
    }

    private fun reconfigureVirtualDisplay() {
        val display = virtualDisplay ?: return
        val handler = backgroundHandler ?: return
        val (newWidth, newHeight, densityDpi) = computeCaptureDimensions(activeResolution)
        if (newWidth == currentWidth && newHeight == currentHeight) return

        try {
            val oldReader = imageReader
            val newReader = ImageReader.newInstance(
                newWidth,
                newHeight,
                PixelFormat.RGBA_8888,
                2
            )
            newReader.setOnImageAvailableListener({ ir -> processNextImage(ir) }, handler)
            display.resize(newWidth, newHeight, densityDpi)
            display.surface = newReader.surface

            imageReader = newReader
            currentWidth = newWidth
            currentHeight = newHeight

            oldReader?.setOnImageAvailableListener(null, null)
            oldReader?.close()

            rawBufferBitmap?.recycle()
            rawBufferBitmap = null
            croppedBitmap?.recycle()
            croppedBitmap = null
            croppedCanvas = null
            Log.i(TAG, "Resized VirtualDisplay to $newWidth x $newHeight")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to resize VirtualDisplay", e)
        }
    }

    private fun processNextImage(reader: ImageReader) {
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Exception) {
            null
        } ?: return

        try {
            if (!isCapturing) return
            val server = mjpegServer ?: return

            val now = SystemClock.elapsedRealtime()
            val minInterval = activeFpsCap.minFrameIntervalMs
            if (now - lastFrameEncodeMs.get() < minInterval) {
                return
            }

            if (server.getViewerCount() <= 0) {
                if (CastStateHolder.state.value.currentFps != 0) {
                    CastStateHolder.update { it.copy(currentFps = 0) }
                }
                return
            }

            lastFrameEncodeMs.set(now)

            val plane = image.planes.firstOrNull() ?: return
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val width = image.width
            val height = image.height
            val rowPadding = rowStride - pixelStride * width
            val paddedWidth = width + if (pixelStride > 0) rowPadding / pixelStride else 0

            val bufferBitmap = rawBufferBitmap?.takeIf {
                !it.isRecycled && it.width == paddedWidth && it.height == height
            } ?: run {
                rawBufferBitmap?.recycle()
                Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888).also {
                    rawBufferBitmap = it
                }
            }

            buffer.rewind()
            bufferBitmap.copyPixelsFromBuffer(buffer)

            val frameBitmap = if (paddedWidth > width) {
                val dst = croppedBitmap?.takeIf {
                    !it.isRecycled && it.width == width && it.height == height
                } ?: run {
                    croppedBitmap?.recycle()
                    Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                        croppedBitmap = it
                        croppedCanvas = Canvas(it)
                    }
                }
                srcRect.set(0, 0, width, height)
                dstRect.set(0, 0, width, height)
                croppedCanvas?.drawBitmap(bufferBitmap, srcRect, dstRect, null)
                dst
            } else {
                bufferBitmap
            }

            jpegStream.reset()
            frameBitmap.compress(Bitmap.CompressFormat.JPEG, activeQuality.percent, jpegStream)
            val jpegBytes = jpegStream.toByteArray()

            val measuredFps = recordEncodedFrame(now)
            server.pushFrame(jpegBytes, measuredFps)

            if (measuredFps >= 0) {
                CastStateHolder.update {
                    it.copy(
                        currentFps = measuredFps,
                        lastFrameBytes = jpegBytes.size
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Frame encode skipped", e)
        } finally {
            image.close()
        }
    }

    private fun recordEncodedFrame(nowMs: Long): Int {
        val windowStart = fpsWindowStartMs.get()
        if (windowStart == 0L) {
            fpsWindowStartMs.set(nowMs)
            fpsFrameCounter.set(1)
            return 1
        }
        val count = fpsFrameCounter.incrementAndGet()
        val elapsed = nowMs - windowStart
        return if (elapsed >= 1000L) {
            val fps = ((count * 1000f) / elapsed).roundToInt().coerceAtLeast(1)
            fpsWindowStartMs.set(nowMs)
            fpsFrameCounter.set(0)
            fps
        } else {
            CastStateHolder.state.value.currentFps
        }
    }

    private data class CaptureSpec(val width: Int, val height: Int, val densityDpi: Int)

    private fun computeCaptureDimensions(preset: ResolutionPreset): CaptureSpec {
        // ContextCompat.getSystemService works cleanly on API 21+ (unlike API 23 typed overload).
        val displayManager = ContextCompat.getSystemService(this, DisplayManager::class.java)
        val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
        val metrics = DisplayMetrics()

        val (rawWidth, rawHeight, densityDpi) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val windowManager = ContextCompat.getSystemService(this, WindowManager::class.java)
            val bounds = windowManager?.currentWindowMetrics?.bounds
            val dpi = resources.configuration.densityDpi.coerceAtLeast(DisplayMetrics.DENSITY_DEFAULT)
            if (bounds != null) {
                Triple(bounds.width(), bounds.height(), dpi)
            } else {
                val dm = resources.displayMetrics
                Triple(dm.widthPixels, dm.heightPixels, dm.densityDpi)
            }
        } else if (display != null) {
            @Suppress("DEPRECATION")
            display.getRealMetrics(metrics)
            Triple(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
        } else {
            val dm = resources.displayMetrics
            Triple(dm.widthPixels, dm.heightPixels, dm.densityDpi)
        }

        val safeW = rawWidth.coerceAtLeast(320)
        val safeH = rawHeight.coerceAtLeast(320)
        val longEdge = max(safeW, safeH).toFloat()
        val scale = min(1f, preset.longEdgePx.toFloat() / longEdge)

        val outW = ((safeW * scale).roundToInt() / 2 * 2).coerceAtLeast(240)
        val outH = ((safeH * scale).roundToInt() / 2 * 2).coerceAtLeast(240)
        return CaptureSpec(outW, outH, densityDpi.coerceAtLeast(120))
    }

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:MirrorWakeLock")
                .apply {
                    setReferenceCounted(false)
                    acquire(4 * 60 * 60 * 1000L)
                }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to acquire wake lock", e)
        }
    }

    private fun stopMirroringAndSelf() {
        cleanup()
        stopForegroundCompat()
        stopSelf()
    }

    private fun cleanup() {
        if (!isCapturing && mjpegServer == null && mediaProjection == null) return
        isCapturing = false

        discoveryBroadcaster?.stop()
        discoveryBroadcaster = null

        mjpegServer?.stop()
        mjpegServer = null

        try {
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
        } catch (_: Exception) {
        }
        imageReader = null

        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        }
        virtualDisplay = null

        try {
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
        } catch (_: Exception) {
        }
        mediaProjection = null

        rawBufferBitmap?.recycle()
        rawBufferBitmap = null
        croppedBitmap?.recycle()
        croppedBitmap = null
        croppedCanvas = null

        handlerThread?.quitSafely()
        handlerThread = null
        backgroundHandler = null

        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        wakeLock = null

        fpsWindowStartMs.set(0L)
        fpsFrameCounter.set(0)
        lastFrameEncodeMs.set(0L)

        CastStateHolder.resetToStopped(NetworkUtils.getActiveLocalNetwork().ipAddress)
        Log.i(TAG, "ScreenCastService resources released")
    }

    private fun promoteToForeground(contentText: String) {
        val notification = buildNotification(contentText)
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
    }

    private fun updateNotification(contentText: String) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID, buildNotification(contentText))
        } catch (_: Exception) {
        }
    }

    private fun pendingIntentFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            pendingIntentFlags()
        )

        val stopIntent = Intent(this, ScreenCastService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            pendingIntentFlags()
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openPendingIntent)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.notif_stop_action),
                stopPendingIntent
            )
            .build()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val existing = nm.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notif_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = getString(R.string.notif_channel_desc)
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun android.content.res.Resources.getQuantityOrFallback(viewers: Int): String =
        if (viewers == 1) getString(R.string.status_connected_one)
        else getString(R.string.status_connected_many, viewers)

    companion object {
        private const val TAG = "ScreenCastService"
        private const val CHANNEL_ID = "castlocal_mirroring_channel"
        private const val NOTIFICATION_ID = 1001
        private const val VIRTUAL_DISPLAY_NAME = "CastLocalVirtualDisplay"

        const val ACTION_START = "com.example.castlocal.ACTION_START"
        const val ACTION_STOP = "com.example.castlocal.ACTION_STOP"
        const val ACTION_UPDATE_SETTINGS = "com.example.castlocal.ACTION_UPDATE_SETTINGS"

        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val EXTRA_RESOLUTION = "extra_resolution"
        const val EXTRA_FPS = "extra_fps"
        const val EXTRA_QUALITY = "extra_quality"
        const val EXTRA_REQUIRE_PIN = "extra_require_pin"
        const val EXTRA_ACCESS_PIN = "extra_access_pin"

        fun start(
            context: Context,
            resultCode: Int,
            resultData: Intent,
            resolution: ResolutionPreset,
            fpsCap: FpsPreset,
            quality: QualityPreset,
            requirePin: Boolean,
            accessPin: String
        ) {
            val intent = Intent(context, ScreenCastService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, resultData)
                putExtra(EXTRA_RESOLUTION, resolution.id)
                putExtra(EXTRA_FPS, fpsCap.fps)
                putExtra(EXTRA_QUALITY, quality.percent)
                putExtra(EXTRA_REQUIRE_PIN, requirePin)
                putExtra(EXTRA_ACCESS_PIN, accessPin)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun updateSettings(
            context: Context,
            resolution: ResolutionPreset? = null,
            fpsCap: FpsPreset? = null,
            quality: QualityPreset? = null,
            requirePin: Boolean? = null,
            accessPin: String? = null
        ) {
            if (!CastStateHolder.state.value.isRunning) return
            val intent = Intent(context, ScreenCastService::class.java).apply {
                action = ACTION_UPDATE_SETTINGS
                resolution?.let { putExtra(EXTRA_RESOLUTION, it.id) }
                fpsCap?.let { putExtra(EXTRA_FPS, it.fps) }
                quality?.let { putExtra(EXTRA_QUALITY, it.percent) }
                requirePin?.let { putExtra(EXTRA_REQUIRE_PIN, it) }
                accessPin?.let { putExtra(EXTRA_ACCESS_PIN, it) }
            }
            context.startService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, ScreenCastService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
