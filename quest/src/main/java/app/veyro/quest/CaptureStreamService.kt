package app.veyro.quest

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

class CaptureStreamService : Service() {
    companion object {
        const val ACTION_START = "app.veyro.quest.START_CAPTURE"
        const val ACTION_STOP = "app.veyro.quest.STOP_CAPTURE"
        const val EXTRA_HOST = "host"
        const val EXTRA_CLIENT = "client"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "veyro_casting"
        private const val NOTIFICATION_ID = 7412
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var host: String = ""
    private var client: String = ""
    private val running = AtomicBoolean(false)
    private var lastStateCheck = 0L
    @Volatile private var receiverReady = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCapture()
            return START_NOT_STICKY
        }
        if (intent?.action != ACTION_START || running.get()) return START_NOT_STICKY

        host = intent.getStringExtra(EXTRA_HOST) ?: ""
        client = intent.getStringExtra(EXTRA_CLIENT) ?: ""
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val data = parcelableIntent(intent, EXTRA_RESULT_DATA)
        if (host.isBlank() || client.isBlank() || data == null || resultCode != Activity.RESULT_OK) {
            stopSelf()
            return START_NOT_STICKY
        }

        createNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        try {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, data)
            startCapture()
        } catch (error: Exception) {
            stopCapture()
        }
        return START_STICKY
    }

    @Suppress("DEPRECATION")
    private fun parcelableIntent(source: Intent, key: String): Intent? {
        return if (Build.VERSION.SDK_INT >= 33) source.getParcelableExtra(key, Intent::class.java)
        else source.getParcelableExtra(key)
    }

    private fun startCapture() {
        val metrics = DisplayMetrics()
        val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        // Use a 16:9 capture surface. Horizon OS fills this surface from its compositor.
        val width = 1920
        val height = 1080
        val density = metrics.densityDpi.coerceAtLeast(160)

        workerThread = HandlerThread("VeyroCapture").also { it.start() }
        workerHandler = Handler(workerThread!!.looper)
        imageReader = ImageReader.newInstance(width, height, android.graphics.PixelFormat.RGBA_8888, 2)
        imageReader!!.setOnImageAvailableListener({ reader ->
            val image = try { reader.acquireLatestImage() } catch (_: Exception) { null }
            if (image != null) {
                image.use {
                    try {
                        refreshReceiverState()
                        if (receiverReady && running.get()) {
                            val jpeg = imageToJpeg(it, width, height)
                            if (jpeg.isNotEmpty()) uploadFrame(jpeg)
                        }
                    } catch (_: Exception) {
                        // A dropped frame should not terminate the casting session.
                    }
                }
            }
        }, workerHandler)

        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopCapture()
            }
        }, workerHandler)

        virtualDisplay = projection?.createVirtualDisplay(
            "VeyroHeadsetCapture",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader!!.surface,
            null,
            workerHandler
        )
        running.set(true)
        receiverReady = false
        updateNotification("Connected to PC · Waiting for receiver")
    }

    private fun refreshReceiverState() {
        val now = System.currentTimeMillis()
        if (now - lastStateCheck < 900) return
        lastStateCheck = now
        val connection = (URL("$host/state?client=$client").openConnection() as HttpURLConnection)
        connection.connectTimeout = 1800
        connection.readTimeout = 1800
        try {
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val state = org.json.JSONObject(body).optString("state")
            receiverReady = state == "ready"
            updateNotification(if (receiverReady) "Live casting · Sending Quest view to PC" else "Paired · Waiting for PC to receive")
        } finally {
            connection.disconnect()
        }
    }

    private fun imageToJpeg(image: Image, width: Int, height: Int): ByteArray {
        val plane = image.planes[0]
        val buffer = plane.buffer
        buffer.rewind()
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val paddedWidth = rowStride / pixelStride
        val padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(buffer)
        val cropped = if (paddedWidth != width) Bitmap.createBitmap(padded, 0, 0, width, height) else padded
        val output = ByteArrayOutputStream()
        cropped.compress(Bitmap.CompressFormat.JPEG, 68, output)
        if (cropped !== padded) cropped.recycle()
        padded.recycle()
        return output.toByteArray()
    }

    private fun uploadFrame(jpeg: ByteArray) {
        val connection = (URL("$host/frame?client=$client").openConnection() as HttpURLConnection)
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.connectTimeout = 2000
        connection.readTimeout = 2000
        connection.setRequestProperty("Content-Type", "image/jpeg")
        connection.setRequestProperty("Connection", "close")
        connection.setFixedLengthStreamingMode(jpeg.size)
        try {
            connection.outputStream.use { it.write(jpeg) }
            val response = connection.responseCode
            if (response == 409) receiverReady = false
        } finally {
            connection.disconnect()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "Veyro headset casting", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, CaptureStreamService::class.java).apply { action = ACTION_STOP }
        val pendingStop = PendingIntent.getService(this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("Veyro is casting")
            .setContentText("Sending your Quest headset view to your PC")
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Stop casting", pendingStop)
            .build()
    }

    private fun updateNotification(message: String) {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("Veyro is casting")
            .setContentText(message)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Stop casting",
                PendingIntent.getService(this, 1, Intent(this, CaptureStreamService::class.java).setAction(ACTION_STOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .build()
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, notification)
    }

    private fun stopCapture() {
        running.set(false)
        receiverReady = false
        try { virtualDisplay?.release() } catch (_: Exception) { }
        virtualDisplay = null
        try { imageReader?.setOnImageAvailableListener(null, null); imageReader?.close() } catch (_: Exception) { }
        imageReader = null
        try { projection?.stop() } catch (_: Exception) { }
        projection = null
        try { workerThread?.quitSafely() } catch (_: Exception) { }
        workerThread = null
        workerHandler = null
        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    override fun onDestroy() {
        if (running.get()) stopCapture()
        super.onDestroy()
    }
}