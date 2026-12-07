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
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
import java.util.UUID

class MainActivity : Activity(), DeviceConnection.Listener {
    private lateinit var pairingCode: TextView
    private lateinit var statusText: TextView
    private lateinit var shareButton: Button
    private lateinit var gameView: SnakeGameView
    private lateinit var blockPuzzleView: BlockPuzzleView
    private lateinit var gamePage: LinearLayout
    private lateinit var settingsPage: LinearLayout
    private lateinit var snakePanel: LinearLayout
    private lateinit var modeContainer: FrameLayout
    private lateinit var snakeModeButton: Button
    private lateinit var blockPuzzleModeButton: Button
    private lateinit var statsText: TextView
    private lateinit var speedText: TextView
    private var blockPuzzleSelected = false
    private var serverReady = false
    private var sharing = false
    private var activityResumed = false
    private var settingsTapCount = 0
    private var settingsFirstTapAt = 0L

    private val sharingReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            sharing = intent.getBooleanExtra(ScreenCaptureService.EXTRA_SHARING, false)
            updateShareButton()
            statusText.text = if (sharing) "SCREEN SHARING ACTIVE" else ""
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
        val root = FrameLayout(this).apply { setBackgroundColor(0xff10172a.toInt()) }
        gamePage = buildGamePage()
        settingsPage = buildSettingsPage().apply { visibility = View.GONE }
        root.addView(gamePage, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        root.addView(settingsPage, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        setContentView(root)
    }

    private fun buildGamePage() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(16), dp(10), dp(16), dp(12))
        setBackgroundColor(0xff10172a.toInt())

        val header = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this@MainActivity).apply {
            text = "SNAKE MASTER"
            textSize = 15f
            letterSpacing = .12f
            setTextColor(0xff70d6b7.toInt())
            gravity = Gravity.CENTER_VERTICAL
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        header.addView(actionButton("⚙", prominent = false) {
            val now = SystemClock.elapsedRealtime()
            if (now - settingsFirstTapAt > SETTINGS_TAP_WINDOW_MS) {
                settingsTapCount = 0
            }
            if (settingsTapCount == 0) settingsFirstTapAt = now
            settingsTapCount++
            if (settingsTapCount == SETTINGS_TAP_COUNT) {
                settingsTapCount = 0
                showSettings(true)
            }
        }.apply {
            contentDescription = "Tap three times quickly to open pairing and game settings"
            textSize = 24f
        }, LinearLayout.LayoutParams(dp(52), dp(48)))
        addView(header, matchWrap())

        val modeSwitcher = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(4))
        }
        snakeModeButton = actionButton("SNAKE") {
            setGameMode(blockPuzzle = false)
        }
        blockPuzzleModeButton = actionButton("BLOCK PUZZLE") {
            setGameMode(blockPuzzle = true)
        }
        modeSwitcher.addView(snakeModeButton, LinearLayout.LayoutParams(0, dp(42), 1f).apply {
            marginEnd = dp(6)
        })
        modeSwitcher.addView(blockPuzzleModeButton, LinearLayout.LayoutParams(0, dp(42), 1f).apply {
            marginStart = dp(6)
        })
        addView(modeSwitcher, matchWrap())

        statsText = TextView(this@MainActivity).apply {
            textSize = 14f
            letterSpacing = .04f
            setTextColor(0xffe6edf7.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(4))
        }
        addView(statsText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(32)
        ))

        val prefs = preferences()
        val initialHighScore = prefs.getInt("snake_high_score", 0)
        val initialSpeed = prefs.getInt("snake_speed_ms", DEFAULT_SPEED_MS).toLong()
        snakePanel = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            gameView = SnakeGameView(this@MainActivity, initialHighScore, initialSpeed) { score, best ->
                statsText.text = "SCORE  $score       BEST  $best"
                if (best > prefs.getInt("snake_high_score", 0)) {
                    prefs.edit().putInt("snake_high_score", best).apply()
                }
            }
            addView(gameView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            ))
            addView(buildDirectionPad(), matchWrap())
        }
        statsText.text = "SCORE  0       BEST  $initialHighScore"
        blockPuzzleView = BlockPuzzleView(
            this@MainActivity,
            prefs.getInt("block_puzzle_high_score", 0)
        ) { best ->
            if (best > prefs.getInt("block_puzzle_high_score", 0)) {
                prefs.edit().putInt("block_puzzle_high_score", best).apply()
            }
        }
        modeContainer = FrameLayout(this@MainActivity)
        modeContainer.addView(snakePanel, FrameLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.MATCH_PARENT
        ))
        modeContainer.addView(blockPuzzleView, FrameLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.MATCH_PARENT
        ))
        addView(modeContainer, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f
        ))
        setGameMode(blockPuzzle = false)
    }

    private fun buildDirectionPad(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        fun buttonSize() = LinearLayout.LayoutParams(dp(64), dp(44))
        fun rowParams() = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(48)
        )

        val upRow = LinearLayout(this@MainActivity).apply {
            gravity = Gravity.CENTER
            addView(directionButton("↑", "Move up", 0, -1), buttonSize())
        }
        addView(upRow, rowParams())
        val middleRow = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(directionButton("←", "Move left", -1, 0), buttonSize())
            addView(View(this@MainActivity), buttonSize())
            addView(directionButton("→", "Move right", 1, 0), buttonSize())
        }
        addView(middleRow, rowParams())
        val downRow = LinearLayout(this@MainActivity).apply {
            gravity = Gravity.CENTER
            addView(directionButton("↓", "Move down", 0, 1), buttonSize())
        }
        addView(downRow, rowParams())
    }

    private fun directionButton(label: String, description: String, x: Int, y: Int) =
        actionButton(label, prominent = false) {
            gameView.changeDirection(x, y)
        }.apply {
            contentDescription = description
            textSize = 22f
            setPadding(0, 0, 0, 0)
        }

    private fun buildSettingsPage() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(24), dp(20), dp(24), dp(20))
        setBackgroundColor(0xff10172a.toInt())

        addView(TextView(this@MainActivity).apply {
            text = "SETTINGS & PAIRING"
            textSize = 14f
            letterSpacing = .16f
            setTextColor(0xff70d6b7.toInt())
            gravity = Gravity.CENTER
        }, matchWrap())

        addView(TextView(this@MainActivity).apply {
            text = "GAME SPEED"
            textSize = 12f
            letterSpacing = .12f
            setTextColor(0xffa7b3cc.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(28), 0, dp(4))
        }, matchWrap())

        speedText = TextView(this@MainActivity).apply {
            textSize = 15f
            setTextColor(0xffe6edf7.toInt())
            gravity = Gravity.CENTER
        }
        addView(speedText, matchWrap())

        val speedBar = SeekBar(this@MainActivity).apply {
            max = MAX_SPEED_PROGRESS
            progress = speedToProgress(gameView.speedMs)
            contentDescription = "Snake game speed"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    val speedMs = progressToSpeed(progress)
                    gameView.setSpeed(speedMs)
                    preferences().edit().putInt("snake_speed_ms", speedMs.toInt()).apply()
                    speedText.text = speedLabel(speedMs)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
            })
        }
        addView(speedBar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(52)
        ))
        speedText.text = speedLabel(gameView.speedMs)

        addView(TextView(this@MainActivity).apply {
            text = "PAIRING CODE"
            textSize = 12f
            letterSpacing = .16f
            setTextColor(0xffa7b3cc.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(24), 0, dp(4))
        }, matchWrap())

        pairingCode = TextView(this@MainActivity).apply {
            text = "------"
            textSize = 40f
            letterSpacing = .2f
            setTextColor(0xff70d6b7.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(4))
        }
        addView(pairingCode, matchWrap())

        statusText = TextView(this@MainActivity).apply {
            textSize = 12f
            letterSpacing = .1f
            setTextColor(0xffa7b3cc.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(18))
        }
        addView(statusText, matchWrap())

        shareButton = actionButton("START SCREEN SHARING") {
            if (sharing) stopSharing() else requestCapturePermission()
        }
        addView(shareButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(52)
        ))

        addView(actionButton("ADMIN PORTAL", prominent = false) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ADMIN_PORTAL_URL)))
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(48)
        ).apply { topMargin = dp(10) })

        addView(actionButton("BACK TO GAME", prominent = false) {
            showSettings(false)
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(48)
        ).apply { topMargin = dp(8) })
    }

    private fun actionButton(label: String, prominent: Boolean = true, onClick: () -> Unit) =
        Button(this).apply {
            text = label
            textSize = 13f
            letterSpacing = .04f
            isAllCaps = false
            setTextColor(if (prominent) 0xff10231f.toInt() else 0xffdce5f4.toInt())
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(if (prominent) 0xff70d6b7.toInt() else 0xff1a253b.toInt())
            }
            backgroundTintList = null
            setOnClickListener { onClick() }
        }

    private fun showSettings(show: Boolean) {
        gamePage.visibility = if (show) View.GONE else View.VISIBLE
        settingsPage.visibility = if (show) View.VISIBLE else View.GONE
        updateGameState()
    }

    private fun setGameMode(blockPuzzle: Boolean) {
        blockPuzzleSelected = blockPuzzle
        snakePanel.visibility = if (blockPuzzle) View.GONE else View.VISIBLE
        blockPuzzleView.visibility = if (blockPuzzle) View.VISIBLE else View.GONE
        statsText.visibility = if (blockPuzzle) View.GONE else View.VISIBLE
        styleModeButton(snakeModeButton, selected = !blockPuzzle)
        styleModeButton(blockPuzzleModeButton, selected = blockPuzzle)
        updateGameState()
    }

    private fun styleModeButton(button: Button, selected: Boolean) {
        button.background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(if (selected) 0xff70d6b7.toInt() else 0xff1a253b.toInt())
        }
        button.setTextColor(if (selected) 0xff10231f.toInt() else 0xffdce5f4.toInt())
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

     fun onAdminStopSharing() {
        stopService(Intent(this, ScreenCaptureService::class.java))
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

    private fun updateGameState() {
        if (!::gameView.isInitialized) return
        if (activityResumed && gamePage.visibility == View.VISIBLE && !blockPuzzleSelected) {
            gameView.start()
        } else {
            gameView.stop()
        }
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
        if (::blockPuzzleView.isInitialized) blockPuzzleView.release()
        unregisterReceiver(sharingReceiver)
        super.onDestroy()
    }

    private fun speedToProgress(speedMs: Long): Int =
        ((MAX_SPEED_MS - speedMs) * MAX_SPEED_PROGRESS / (MAX_SPEED_MS - MIN_SPEED_MS))
            .toInt().coerceIn(0, MAX_SPEED_PROGRESS)

    private fun progressToSpeed(progress: Int): Long =
        MAX_SPEED_MS - (MAX_SPEED_MS - MIN_SPEED_MS) * progress / MAX_SPEED_PROGRESS

    private fun speedLabel(speedMs: Long): String {
        val level = when {
            speedMs <= 120 -> "Fast"
            speedMs >= 240 -> "Slow"
            else -> "Normal"
        }
        return "$level · $speedMs ms"
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun matchWrap() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    )

    companion object {
        private const val SERVER_URL = "https://snake-master-server.onrender.com/admin"
        private const val ADMIN_PORTAL_URL = SERVER_URL
        private const val REQUEST_CAPTURE = 410
        private const val REQUEST_NOTIFICATIONS = 411
        private const val SETTINGS_TAP_COUNT = 3
        private const val SETTINGS_TAP_WINDOW_MS = 1_500L
        private const val MIN_SPEED_MS = 80L
        private const val MAX_SPEED_MS = 300L
        private const val MAX_SPEED_PROGRESS = 220
        private const val DEFAULT_SPEED_MS = 180
    }
}
