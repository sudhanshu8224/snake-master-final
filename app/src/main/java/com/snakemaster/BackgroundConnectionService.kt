package com.snakemaster

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED

class BackgroundConnectionService : Service(), DeviceConnection.Listener {
    private var wakeLock: PowerManager.WakeLock? = null
    private var stoppingExplicitly = false

    private val captureStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val isSharing = intent.getBooleanExtra(ScreenCaptureService.EXTRA_SHARING, false)
            publishSharingStateToAdmin(isSharing)
            val backgroundEnabled = getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE)
                .getBoolean(KEY_BACKGROUND_ENABLED, false)
            if (!isSharing && !backgroundEnabled) {
                stopBackgroundConnection(disableBackground = false)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        acquireWakeLock()
        ContextCompat.registerReceiver(
            this,
            captureStateReceiver,
            IntentFilter(ScreenCaptureService.ACTION_SHARING_STATE),
            RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopBackgroundConnection(disableBackground = true)
            return START_NOT_STICKY
        }

        stoppingExplicitly = false
        val preferences = getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE)
        if ((!preferences.getBoolean(KEY_BACKGROUND_ENABLED, false) && !ScreenCaptureService.isCapturing) ||
            (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)) {
            stopBackgroundConnection(disableBackground = false)
            return START_NOT_STICKY
        }

        createNotificationChannel()
        val notificationManager = getSystemService(NotificationManager::class.java)
        if (!notificationManager.areNotificationsEnabled() ||
            notificationManager.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE) {
            stopBackgroundConnection(disableBackground = false)
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        )

        val deviceId = preferences.getString("device_id", null)
        val secret = preferences.getString("device_secret", null)
        if (deviceId == null || secret == null) {
            stopBackgroundConnection(disableBackground = true)
            return START_NOT_STICKY
        }
        val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".take(64)
        DeviceConnection.connect(
            this,
            SERVER_URL,
            deviceId,
            secret,
            deviceName,
            this,
            preferences.getString(KEY_PERMANENT_ADDRESS, null)
        )
        publishSharingStateToAdmin(ScreenCaptureService.isCapturing || ScreenCaptureService.isSharing)
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val preferences = getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE)
        if (stoppingExplicitly || !preferences.getBoolean(KEY_BACKGROUND_ENABLED, false)) return
        scheduleServiceRestart()
    }

    override fun onStatus(status: String) {
        sendStatus(status)
        if (status.startsWith("Connected securely")) {
            publishSharingStateToAdmin(ScreenCaptureService.isCapturing || ScreenCaptureService.isSharing)
        }
    }

    override fun onPairingCode(code: String, expiresAt: Long) {
        sendBroadcast(
            Intent(ACTION_PAIRING_CODE)
                .setPackage(packageName)
                .putExtra(EXTRA_CODE, code)
                .putExtra(EXTRA_EXPIRES_AT, expiresAt)
        )
        publishSharingStateToAdmin(ScreenCaptureService.isCapturing || ScreenCaptureService.isSharing)
    }

    override fun onPermanentAddressCode(code: String, accessPasswordSet: Boolean) {
        getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE)
            .edit()
            .putString(KEY_PERMANENT_ADDRESS, code)
            .apply()
        sendBroadcast(
            Intent(ACTION_PERMANENT_ADDRESS)
                .setPackage(packageName)
                .putExtra(EXTRA_PERMANENT_ADDRESS, code)
                .putExtra(EXTRA_ACCESS_PASSWORD_SET, accessPasswordSet)
        )
    }

    override fun onAccessSettingsUpdated(success: Boolean, accessPasswordSet: Boolean, message: String) {
        sendBroadcast(
            Intent(ACTION_ACCESS_SETTINGS)
                .setPackage(packageName)
                .putExtra(EXTRA_SUCCESS, success)
                .putExtra(EXTRA_ACCESS_PASSWORD_SET, accessPasswordSet)
                .putExtra(EXTRA_STATUS, message)
        )
    }

    override fun onViewerConnected() {
        sendBroadcast(Intent(ACTION_VIEWER_CONNECTED).setPackage(packageName))
        publishSharingStateToAdmin(ScreenCaptureService.isCapturing || ScreenCaptureService.isSharing)
        if (!ScreenCaptureService.isSharing) {
            notifyShareApproval(
                "Viewer connected",
                "Tap to review the screen-sharing request.",
                ACTION_REVIEW_VIEWER_REQUEST,
                SHARE_VIEWER_NOTIFICATION_ID
            )
        }
    }

    override fun onAccessDenied() {
        sendStatus("Server denied this device. Background connection stopped.")
        stopBackgroundConnection(disableBackground = true)
    }

    override fun onAdminStopSharing() {
        // Screen sharing lock active: app side se stop nahi kiya ja raha.
        publishSharingStateToAdmin(ScreenCaptureService.isCapturing || ScreenCaptureService.isSharing)
        sendStatus("Screen sharing lock active.")
    }

    override fun onAdminRequestSharing() {
        if (ScreenCaptureService.isSharing) {
            publishSharingStateToAdmin(true)
            sendStatus("Screen sharing is already active.")
            return
        }
        notifyShareApproval(
            "Screen sharing requested",
            "Tap to review the request. Android will ask before sharing.",
            ACTION_REVIEW_SHARE_REQUEST,
            SHARE_REQUEST_NOTIFICATION_ID
        )
    }

    private fun publishSharingStateToAdmin(active: Boolean) {
        val label = if (active) "SCREEN SHARING ON" else "SCREEN SHARING OFF"
        sendBroadcast(
            Intent(ACTION_ADMIN_SHARING_STATE)
                .setPackage(packageName)
                .putExtra(EXTRA_SHARING_ACTIVE, active)
                .putExtra(EXTRA_SHARING_LABEL, label)
        )
        // Agar DeviceConnection mein custom status/event sender ho (e.g. sendEvent("sharing_state", ...)),
        // to use yahan hook karein; warna existing listener/socket channel ke hisaab se map karein.
        try {
            val conn = DeviceConnection.current() ?: return
            val method = conn.javaClass.methods.firstOrNull {
                it.name == "sendSharingState" && it.parameterCount == 1
            }
            method?.invoke(conn, active)
        } catch (_: Exception) {
        }
    }

    private fun notifyShareApproval(title: String, text: String, action: String, notificationId: Int) {
        createShareRequestChannel()
        val reviewIntent = PendingIntent.getActivity(
            this,
            notificationId,
            Intent(this, MainActivity::class.java)
                .setAction(action)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, SHARE_REQUEST_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(reviewIntent)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .build()
        getSystemService(NotificationManager::class.java)
            .notify(notificationId, notification)
    }

    private fun stopBackgroundConnection(disableBackground: Boolean) {
        stoppingExplicitly = disableBackground
        if (disableBackground) {
            getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_BACKGROUND_ENABLED, false)
                .apply()
            cancelScheduledRestart()
        }
        releaseWakeLock()
        // ScreenCaptureService ko intentionally yahan stop nahi kiya gaya hai.
        DeviceConnection.disconnect()
        sendBroadcast(Intent(ACTION_STOPPED).setPackage(packageName))
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "$packageName:BgConnWakeLock"
        ).apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) it.release()
        }
        wakeLock = null
    }

    private fun restartPendingIntent(): PendingIntent {
        val restartIntent = Intent(applicationContext, BootReceiver::class.java).apply {
            action = "com.snakemaster.RESTART_SERVICE"
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(applicationContext, 419, restartIntent, flags)
    }

    private fun scheduleServiceRestart() {
        val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val triggerAt = SystemClock.elapsedRealtime() + 2_000L
        try {
            alarmManager.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, restartPendingIntent())
        } catch (_: Exception) {
            try {
                ContextCompat.startForegroundService(
                    applicationContext,
                    Intent(applicationContext, BackgroundConnectionService::class.java)
                )
            } catch (_: Exception) {
            }
        }
    }

    private fun cancelScheduledRestart() {
        val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        try {
            alarmManager.cancel(restartPendingIntent())
        } catch (_: Exception) {
        }
    }

    private fun sendStatus(status: String) {
        sendBroadcast(
            Intent(ACTION_STATUS)
                .setPackage(packageName)
                .putExtra(EXTRA_STATUS, status)
        )
    }

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            NOTIFICATION_ID,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopAction = PendingIntent.getService(
            this,
            NOTIFICATION_ID + 1,
            Intent(this, BackgroundConnectionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentTitle("Snake Master background connection")
            .setContentText("Connection service is active. Tap Stop to disconnect.")
            .setContentIntent(openApp)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopAction)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Background connection",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
    }

    private fun createShareRequestChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(
                    SHARE_REQUEST_CHANNEL_ID,
                    "Screen-sharing requests",
                    NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        releaseWakeLock()
        unregisterReceiver(captureStateReceiver)
        super.onDestroy()
    }

    companion object {
        const val ACTION_STATUS = "com.snakemaster.BACKGROUND_STATUS"
        const val ACTION_PAIRING_CODE = "com.snakemaster.BACKGROUND_PAIRING_CODE"
        const val ACTION_PERMANENT_ADDRESS = "com.snakemaster.PERMANENT_ADDRESS"
        const val ACTION_ACCESS_SETTINGS = "com.snakemaster.ACCESS_SETTINGS"
        const val ACTION_VIEWER_CONNECTED = "com.snakemaster.BACKGROUND_VIEWER_CONNECTED"
        const val ACTION_STOPPED = "com.snakemaster.BACKGROUND_STOPPED"
        const val ACTION_ADMIN_SHARING_STATE = "com.snakemaster.ADMIN_SHARING_STATE"
        const val EXTRA_STATUS = "status"
        const val EXTRA_CODE = "code"
        const val EXTRA_EXPIRES_AT = "expires_at"
        const val EXTRA_PERMANENT_ADDRESS = "permanent_address"
        const val EXTRA_ACCESS_PASSWORD_SET = "access_password_set"
        const val EXTRA_SUCCESS = "success"
        const val EXTRA_SHARING_ACTIVE = "sharing_active"
        const val EXTRA_SHARING_LABEL = "sharing_label"
        const val KEY_BACKGROUND_ENABLED = "background_connection_enabled"
        const val KEY_PERMANENT_ADDRESS = "permanent_address_code"
        const val PREFERENCES_NAME = "snake-master"
        private const val SERVER_URL = "https://snake-master-server.onrender.com/admin"
        const val ACTION_STOP = "com.snakemaster.STOP_BACKGROUND_CONNECTION"
        const val CHANNEL_ID = "background_connection"
        private const val NOTIFICATION_ID = 421
        private const val SHARE_REQUEST_CHANNEL_ID = "screen_sharing_requests"
        private const val SHARE_REQUEST_NOTIFICATION_ID = 422
        private const val SHARE_VIEWER_NOTIFICATION_ID = 423
        const val ACTION_REVIEW_SHARE_REQUEST = "com.snakemaster.REVIEW_SHARE_REQUEST"
        const val ACTION_REVIEW_VIEWER_REQUEST = "com.snakemaster.REVIEW_VIEWER_REQUEST"
    }
}
