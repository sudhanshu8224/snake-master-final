package com.snakemaster

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
import java.util.UUID

class MainActivity : Activity(), DeviceConnection.Listener {
    private lateinit var serverInput: EditText
    private lateinit var pairingCode: TextView
    private lateinit var statusText: TextView
    private lateinit var shareButton: Button
    private lateinit var gameView: SnakeGameView
    private var connection: DeviceConnection? = null
    private var connectedServer: String? = null
    private var serverReady = false
    private var sharing = false

    private val sharingReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            sharing = intent.getBooleanExtra(ScreenCaptureService.EXTRA_SHARING, false)
            updateShareButton()
            statusText.text = if (sharing) "Screen sharing is active. Tap Stop to end it." else "Screen sharing stopped."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xff10231f.toInt()
        window.navigationBarColor = 0xff10172a.toInt()
        buildLayout()
        val filter = IntentFilter(ScreenCaptureService.ACTION_SHARING_STATE)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(sharingReceiver, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(sharingReceiver, filter)
        connectDevice()
        requestNotificationPermission()
    }

    private fun buildLayout() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(18), dp(20), dp(20))
            setBackgroundColor(0xff10172a.toInt())
        }
        val heading = TextView(this).apply {
            text = "Snake Master"
            textSize = 26f
            setTextColor(0xff70d6b7.toInt())
            gravity = Gravity.CENTER
        }
        root.addView(heading, matchWrap())
        val subheading = TextView(this).apply {
            text = "Play Snake or securely share your phone screen"
            textSize = 14f
            setTextColor(0xffc7d0e3.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(12))
        }
        root.addView(subheading, matchWrap())

        serverInput = EditText(this).apply {
            hint = "Server URL (https://your-domain)"
            isSingleLine = true
            textSize = 14f
            setTextColor(0xffffffff.toInt())
            setHintTextColor(0xff8a97b0.toInt())
            setBackgroundColor(0xff1a253b.toInt())
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setText(preferences().getString("server", ""))
        }
        root.addView(serverInput, matchWrap())
        root.addView(Button(this).apply {
            text = "Connect / refresh pairing code"
            setOnClickListener { connectDevice(force = true) }
        }, matchWrap())

        val codeTitle = TextView(this).apply {
            text = "YOUR PAIRING CODE"
            textSize = 12f
            setTextColor(0xff9baac5.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, dp(2))
        }
        root.addView(codeTitle, matchWrap())
        pairingCode = TextView(this).apply {
            text = "------"
            textSize = 34f
            letterSpacing = .16f
            setTextColor(0xff70d6b7.toInt())
            gravity = Gravity.CENTER
        }
        root.addView(pairingCode, matchWrap())
        statusText = TextView(this).apply {
            text = "Connecting…"
            textSize = 13f
            setTextColor(0xffbac4d8.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(8))
        }
        root.addView(statusText, matchWrap())

        shareButton = Button(this).apply {
            text = "Start screen sharing"
            setOnClickListener {
                if (sharing) stopSharing() else requestCapturePermission()
            }
        }
        root.addView(shareButton, matchWrap())

        val consent = TextView(this).apply {
            text = "Sharing is off until you tap Start and approve Android's screen-capture prompt. A persistent notification appears while sharing; use Stop here or in the notification to end it."
            textSize = 12f
            setTextColor(0xffa7b3cc.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, dp(12))
        }
        root.addView(consent, matchWrap())

        root.addView(TextView(this).apply {
            text = "SNAKE"
            textSize = 12f
            setTextColor(0xff9baac5.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, dp(6))
        }, matchWrap())
        gameView = SnakeGameView(this)
        root.addView(gameView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun preferences() = getSharedPreferences("snake-master", MODE_PRIVATE)

    private fun connectDevice(force: Boolean = false): Boolean {
        val server = serverInput.text.toString().trim()
        if (server.isEmpty()) {
            statusText.text = "Enter your HTTPS server URL to get a pairing code."
            return false
        }
        if (!force && connectedServer == server && connection != null) return true
        serverReady = false
        pairingCode.text = "------"
        val prefs = preferences()
        val deviceId = prefs.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString("device_id", it).apply()
        }
        val secret = prefs.getString("device_secret", null) ?: run {
            val generated = UUID.randomUUID().toString().replace("-", "") +
                UUID.randomUUID().toString().replace("-", "")
            prefs.edit().putString("device_secret", generated).apply()
            generated
        }
        prefs.edit().putString("server", server).apply()
        val name = "${Build.MANUFACTURER} ${Build.MODEL}".take(64)
        try {
            connection = DeviceConnection.connect(server, deviceId, secret, name, this)
            connectedServer = server
            pairingCode.text = "------"
            return true
        } catch (error: IllegalArgumentException) {
            statusText.text = error.message ?: "Invalid server URL."
            return false
        }
    }

    override fun onStatus(status: String) {
        if (status.startsWith("Connecting") || status.startsWith("Connection lost")) serverReady = false
        statusText.text = status
    }

    override fun onPairingCode(code: String, expiresAt: Long) {
        serverReady = true
        pairingCode.text = code
        statusText.text = "Code expires in 5 minutes. Admin can view it while signed in."
    }

    override fun onViewerConnected() {
        pairingCode.text = "IN USE"
        statusText.text = "Laptop connected; approve screen sharing with Start."
    }

    override fun onAccessDenied() {
        serverReady = false
        if (sharing) stopService(Intent(this, ScreenCaptureService::class.java))
        sharing = false
        updateShareButton()
    }

    private fun requestCapturePermission() {
        val server = serverInput.text.toString().trim()
        if (server.isEmpty()) {
            statusText.text = "Enter the HTTPS server URL first."
            return
        }
        if (!connectDevice()) return
        if (!serverReady) {
            statusText.text = "Waiting for a secure server connection and pairing code."
            return
        }
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(manager.createScreenCaptureIntent(), REQUEST_CAPTURE)
    }

    @Deprecated("Android delivers the MediaProjection consent result through this callback.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CAPTURE) return
        if (resultCode != RESULT_OK || data == null) {
            statusText.text = "Screen sharing was not started; Android permission was not granted."
            return
        }
        val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
            putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
            putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data)
        }
        ContextCompat.startForegroundService(this, serviceIntent)
        sharing = true
        updateShareButton()
        statusText.text = "Screen sharing is active."
    }

    private fun stopSharing() {
        stopService(Intent(this, ScreenCaptureService::class.java))
        sharing = false
        updateShareButton()
        statusText.text = "Screen sharing stopped."
    }

    private fun updateShareButton() {
        shareButton.text = if (sharing) "Stop screen sharing" else "Start screen sharing"
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::gameView.isInitialized) gameView.start()
    }

    override fun onPause() {
        if (::gameView.isInitialized) gameView.stop()
        super.onPause()
    }

    override fun onDestroy() {
        unregisterReceiver(sharingReceiver)
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun matchWrap() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

    companion object {
        private const val REQUEST_CAPTURE = 410
        private const val REQUEST_NOTIFICATIONS = 411
    }
}
