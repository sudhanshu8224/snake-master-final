package com.snakemaster

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.animation.Animation
import android.view.animation.TranslateAnimation
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ViewFlipper
import androidx.core.content.ContextCompat
import androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
import java.util.UUID

class MainActivity : Activity(), DeviceConnection.Listener {
    private lateinit var pairingCode: TextView
    private lateinit var statusText: TextView
    private lateinit var shareButton: Button
    private lateinit var gameView: SnakeGameView
    private lateinit var pages: SwipeViewFlipper
    private var serverReady = false
    private var sharing = false
    private var activityResumed = false

    private val sharingReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            sharing = intent.getBooleanExtra(ScreenCaptureService.EXTRA_SHARING, false)
            updateShareButton()
            statusText.text = if (sharing) "SHARING" else ""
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
        pages = SwipeViewFlipper(this).apply {
            setBackgroundColor(0xff10172a.toInt())
            onSwipe = { direction ->
                showPage(displayedChild + direction)
            }
        }
        pages.addView(buildGamePage())
        pages.addView(buildPairingPage())
        setContentView(pages)
    }

    private fun buildGamePage(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(20), dp(12), dp(20), dp(16))
        setBackgroundColor(0xff10172a.toInt())

        addView(TextView(this@MainActivity).apply {
            text = "SNAKE MASTER"
            textSize = 14f
            letterSpacing = .18f
            setTextColor(0xff70d6b7.toInt())
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(36)))

        gameView = SnakeGameView(this@MainActivity)
        addView(gameView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        addView(actionButton("PAIR DEVICE") {
            showPage(1)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(54)))
    }

    private fun buildPairingPage(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(24), dp(20), dp(24), dp(18))
        setBackgroundColor(0xff10172a.toInt())

        addView(TextView(this@MainActivity).apply {
            text = "PAIRING CODE"
            textSize = 13f
            letterSpacing = .18f
            setTextColor(0xffa7b3cc.toInt())
            gravity = Gravity.CENTER
        }, matchWrap())

        pairingCode = TextView(this@MainActivity).apply {
            text = "------"
            textSize = 42f
            letterSpacing = .2f
            setTextColor(0xff70d6b7.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(8))
        }
        addView(pairingCode, matchWrap())

        statusText = TextView(this@MainActivity).apply {
            textSize = 12f
            letterSpacing = .12f
            setTextColor(0xffa7b3cc.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(26))
        }
        addView(statusText, matchWrap())

        shareButton = actionButton("START SCREEN SHARING") {
            if (sharing) stopSharing() else requestCapturePermission()
        }
        addView(shareButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(54)))

        addView(actionButton("ADMIN PORTAL", prominent = false) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ADMIN_PORTAL_URL)))
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)).apply {
            topMargin = dp(12)
        })

        addView(actionButton("BACK TO GAME", prominent = false) {
            showPage(0)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)).apply {
            topMargin = dp(8)
        })
    }

    private fun actionButton(label: String, prominent: Boolean = true, onClick: () -> Unit) =
        Button(this).apply {
            text = label
            textSize = 13f
            letterSpacing = .04f
            isAllCaps = false
            setTextColor(if (prominent) 0xff10231f.toInt() else 0xffdce5f4.toInt())
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(if (prominent) 0xff70d6b7.toInt() else 0xff1a253b.toInt())
            }
            backgroundTintList = null
            setOnClickListener { onClick() }
        }

    private fun preferences() = getSharedPreferences("snake-master", MODE_PRIVATE)

    private fun connectDevice() {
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
        val name = "${Build.MANUFACTURER} ${Build.MODEL}".take(64)
        DeviceConnection.connect(SERVER_URL, deviceId, secret, name, this)
    }

    override fun onStatus(status: String) {
        if (status.startsWith("Connecting") || status.startsWith("Connection lost")) serverReady = false
        statusText.text = when {
            status.startsWith("Connected securely") -> "CONNECTED"
            status.startsWith("Connecting") -> "CONNECTING"
            status.startsWith("Connection lost") -> "RECONNECTING"
            status.startsWith("Server denied") || status.startsWith("Server rejected") -> "ACCESS BLOCKED"
            else -> status.uppercase()
        }
    }

    override fun onPairingCode(code: String, expiresAt: Long) {
        serverReady = true
        pairingCode.text = code
        statusText.text = "READY"
    }

    override fun onViewerConnected() {
        pairingCode.text = "IN USE"
        statusText.text = "CONNECTED"
    }

    override fun onAccessDenied() {
        serverReady = false
        if (sharing) stopService(Intent(this, ScreenCaptureService::class.java))
        sharing = false
        updateShareButton()
    }

    private fun requestCapturePermission() {
        if (!serverReady) {
            statusText.text = "CONNECTING"
            return
        }
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            manager.createScreenCaptureIntent()
        }
        @Suppress("DEPRECATION")
        startActivityForResult(captureIntent, REQUEST_CAPTURE)
    }

    @Deprecated("Android delivers the MediaProjection consent result through this callback.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CAPTURE) return
        if (resultCode != RESULT_OK || data == null) {
            statusText.text = "NOT SHARING"
            return
        }
        val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
            putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
            putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data)
        }
        ContextCompat.startForegroundService(this, serviceIntent)
        sharing = true
        updateShareButton()
        statusText.text = "SHARING"
    }

    private fun stopSharing() {
        stopService(Intent(this, ScreenCaptureService::class.java))
        sharing = false
        updateShareButton()
        statusText.text = ""
    }

    private fun updateShareButton() {
        shareButton.text = if (sharing) "STOP SCREEN SHARING" else "START SCREEN SHARING"
    }

    private fun showPage(targetPage: Int) {
        val nextPage = targetPage.coerceIn(0, pages.childCount - 1)
        if (nextPage == pages.displayedChild) return
        val direction = if (nextPage > pages.displayedChild) 1f else -1f
        pages.inAnimation = TranslateAnimation(
            Animation.RELATIVE_TO_PARENT, direction,
            Animation.RELATIVE_TO_PARENT, 0f,
            Animation.ABSOLUTE, 0f,
            Animation.ABSOLUTE, 0f
        ).apply { duration = 180 }
        pages.outAnimation = TranslateAnimation(
            Animation.RELATIVE_TO_PARENT, 0f,
            Animation.RELATIVE_TO_PARENT, -direction,
            Animation.ABSOLUTE, 0f,
            Animation.ABSOLUTE, 0f
        ).apply { duration = 180 }
        pages.displayedChild = nextPage
        updateGameState()
    }

    private fun updateGameState() {
        if (!::gameView.isInitialized) return
        if (activityResumed && pages.displayedChild == 0) gameView.start() else gameView.stop()
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
        }
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        updateGameState()
    }

    override fun onPause() {
        activityResumed = false
        updateGameState()
        super.onPause()
    }

    override fun onDestroy() {
        unregisterReceiver(sharingReceiver)
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun matchWrap() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    )

    private inner class SwipeViewFlipper(context: Context) : ViewFlipper(context) {
        var onSwipe: ((Int) -> Unit)? = null
        private var downX = 0f
        private var downY = 0f
        private var interceptingSwipe = false

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    interceptingSwipe = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    if (kotlin.math.abs(dx) > dp(48) && kotlin.math.abs(dx) > kotlin.math.abs(dy)) {
                        interceptingSwipe = true
                        return true
                    }
                }
            }
            return super.onInterceptTouchEvent(event)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_UP && interceptingSwipe) {
                val direction = if (event.x < downX) 1 else -1
                onSwipe?.invoke(direction)
                interceptingSwipe = false
                return true
            }
            if (event.action == MotionEvent.ACTION_CANCEL) interceptingSwipe = false
            return true
        }
    }

    companion object {
        private const val SERVER_URL = "https://snake-master-server.onrender.com/admin"
        private const val ADMIN_PORTAL_URL = SERVER_URL
        private const val REQUEST_CAPTURE = 410
        private const val REQUEST_NOTIFICATIONS = 411
    }
}
