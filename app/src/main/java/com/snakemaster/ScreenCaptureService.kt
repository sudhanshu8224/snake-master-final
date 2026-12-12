package com.snakemaster

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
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
import androidx.core.app.ServiceCompat
import java.io.ByteArrayOutputStream

class ScreenCaptureService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var imageThread: HandlerThread? = null
    private var lastFrameAt = 0L
    private var captureActive = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (projection != null && captureActive) {
            return START_STICKY
        }
        if (intent == null) {
            // MediaProjection consent cannot be restored after the service process is recreated.
            stopSelf()
            return START_NOT_STICKY
        }
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        @Suppress("DEPRECATION")
        val resultData = intent?.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        if (resultCode == 0 || resultData == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        createNotificationChannel()
        val notificationManager = getSystemService(NotificationManager::class.java)
        if ((Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) ||
            !notificationManager.areNotificationsEnabled() ||
            notificationManager.getNotificationChannel(NOTIFICATION_CHANNEL_ID)?.importance ==
                NotificationManager.IMPORTANCE_NONE) {
            stopSelf()
            return START_NOT_STICKY
        }
        val notification = NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Snake Master screen sharing")
            .setContentText("Your screen is being shared. Tap Stop to end sharing.")
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(
                android.R.drawable.ic_media_pause,
                "Stop sharing",
                PendingIntent.getService(
                    this,
                    NOTIFICATION_ID,
                    Intent(this, ScreenCaptureService::class.java).setAction(ACTION_STOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
        )
        try {
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, resultData)
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopCapture(stopProjection = false)
                    stopSelf()
                }
            }, Handler(mainLooper))
            beginCapture()
            check(projection != null && display != null) {
                "MediaProjection did not create an active display"
            }
        } catch (error: Exception) {
            stopCapture()
            stopSelf()
            android.util.Log.e("SnakeMaster", "Could not start screen capture", error)
            return START_NOT_STICKY
        }
        captureActive = true
        isCapturing = true
        isSharing = true
        notifySharingState(true)
        return START_STICKY
    }

    private fun beginCapture() {
        val metrics = DisplayMetrics()
        val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        val scale = minOf(1f, 1280f / maxOf(metrics.widthPixels, metrics.heightPixels))
        val width = (metrics.widthPixels * scale).toInt().coerceAtLeast(1)
        val height = (metrics.heightPixels * scale).toInt().coerceAtLeast(1)
        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageThread = HandlerThread("SnakeMasterCapture").also { it.start() }
        imageReader?.setOnImageAvailableListener({ reader ->
            val now = System.currentTimeMillis()
            if (now - lastFrameAt < 250L) {
                reader.acquireLatestImage()?.close()
                return@setOnImageAvailableListener
            }
            val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
            lastFrameAt = now
            try {
                val jpeg = imageToJpeg(image)
                DeviceConnection.current()?.sendFrame(jpeg)
            } catch (error: Exception) {
                android.util.Log.e("SnakeMaster", "Could not encode screen frame", error)
            } finally {
                image.close()
            }
        }, Handler(imageThread!!.looper))
        display = projection?.createVirtualDisplay(
            "Snake Master screen",
            width,
            height,
            resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            Handler(imageThread!!.looper)
        )
    }

    private fun imageToJpeg(image: Image): ByteArray {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowPadding = plane.rowStride - pixelStride * image.width
        val paddedWidth = image.width + rowPadding / pixelStride
        val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(buffer)
        val frame = if (paddedWidth == image.width) padded else Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
        val output = ByteArrayOutputStream()
        frame.compress(Bitmap.CompressFormat.JPEG, 55, output)
        if (frame !== padded) frame.recycle()
        padded.recycle()
        return output.toByteArray()
    }

    private fun stopCapture(stopProjection: Boolean = true) {
        if (captureActive) {
            DeviceConnection.current()?.let {
                it.sendControl("""{"type":"sharing_stopped"}""")
            }
            captureActive = false
        }
        isCapturing = false
        isSharing = false
        display?.release()
        display = null
        imageReader?.setOnImageAvailableListener(null, null)
        imageReader?.close()
        imageReader = null
        imageThread?.quitSafely()
        imageThread = null
        if (stopProjection) projection?.stop()
        projection = null
    }

    private fun notifySharingState(active: Boolean) {
        sendBroadcast(Intent(ACTION_SHARING_STATE).setPackage(packageName).putExtra(EXTRA_SHARING, active))
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(NOTIFICATION_CHANNEL_ID, "Screen sharing", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    override fun onDestroy() {
        stopCapture()
        notifySharingState(false)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_SHARING_STATE = "com.snakemaster.SHARING_STATE"
        const val EXTRA_SHARING = "sharing"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        @Volatile
        var isSharing = false
            private set
        @Volatile
        var isCapturing = false
            private set
        private const val ACTION_STOP = "com.snakemaster.STOP_SHARING"
        const val NOTIFICATION_CHANNEL_ID = "screen_sharing"
        private const val NOTIFICATION_ID = 420
    }
}
