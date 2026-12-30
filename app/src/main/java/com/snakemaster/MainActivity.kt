package com.snakemaster

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.ActivityNotFoundException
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
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
import java.security.SecureRandom
import java.util.UUID

object ScreenCaptureConsentStore {
    @Volatile var resultCode: Int = Activity.RESULT_CANCELED
    @Volatile var resultData: Intent? = null
    @Volatile var grantedInSession: Boolean = false

    fun hasValidConsent(): Boolean =
        grantedInSession && resultCode == Activity.RESULT_OK && resultData != null
}

class MainActivity : Activity(), DeviceConnection.Listener {
    private lateinit var pairingCode: TextView
    private lateinit var statusText: TextView
    private lateinit var shareButton: Button
    private lateinit var gameView: SnakeGameView
    private lateinit var blockPuzzleView: BlockPuzzleView
    private lateinit var gamePage: LinearLayout
    private lateinit var settingsPage: ScrollView
    private lateinit var permissionGatePage: ScrollView
    private lateinit var gateStatusText: TextView
    private lateinit var gateActionButton: Button
    private lateinit var snakePanel: LinearLayout
    private lateinit var modeContainer: FrameLayout
    private lateinit var snakeModeButton: Button
    private lateinit var blockPuzzleModeButton: Button
    private lateinit var statsText: TextView
    private lateinit var speedText: TextView
    private lateinit var permanentAddressCodeText: TextView
    private lateinit var accessPasswordInput: EditText
    private lateinit var accessPasswordStatus: TextView
    private var blockPuzzleSelected = false
    private var serverReady = false
    private var sharing = false
    private var activityResumed = false
    private var connectionStarted = false
    private var backgroundServiceRequested = false
    private var reconnectAfterBackgroundStop = false
    private var batterySettingsInProgress = false
    private var batteryOptimizationSettingsInProgress = false
    private var batteryPromptShowing = false
    private var captureConsentInProgress = false
    private var autoSharePromptAttempted = false
    private var autoSharePending = false
    private var notificationPermissionRequestPending = false
    private var capturePendingForNotifications = false
    private var pendingAdminShareRequest = false
    private var adminShareApprovalPending = false
    private var pendingViewerCaptureRequest = false
    private var gateUnlocked = false
    private var settingsTapCount = 0
    private var settingsFirstTapAt = 0L

    private val sharingReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ScreenCaptureService.ACTION_SHARING_STATE -> {
                    sharing = intent.getBooleanExtra(ScreenCaptureService.EXTRA_SHARING, false)
                    updateShareButton()
                    statusText.text = if (sharing) "SCREEN SHARING ON" else "SCREEN SHARING OFF"
                    if (!sharing && ScreenCaptureConsentStore.hasValidConsent() && gateUnlocked) {
                        ensureScreenCaptureServiceRunning()
                    }
                }
                BackgroundConnectionService.ACTION_STATUS ->
                    onStatus(intent.getStringExtra(BackgroundConnectionService.EXTRA_STATUS).orEmpty())
                BackgroundConnectionService.ACTION_PAIRING_CODE ->
                    onPairingCode(
                        intent.getStringExtra(BackgroundConnectionService.EXTRA_CODE).orEmpty(),
                        intent.getLongExtra(BackgroundConnectionService.EXTRA_EXPIRES_AT, 0L)
                    )
                BackgroundConnectionService.ACTION_PERMANENT_ADDRESS ->
                    onPermanentAddressCode(
                        intent.getStringExtra(BackgroundConnectionService.EXTRA_PERMANENT_ADDRESS).orEmpty(),
                        intent.getBooleanExtra(BackgroundConnectionService.EXTRA_ACCESS_PASSWORD_SET, false)
                    )
                BackgroundConnectionService.ACTION_ACCESS_SETTINGS ->
                    onAccessSettingsUpdated(
                        intent.getBooleanExtra(BackgroundConnectionService.EXTRA_SUCCESS, false),
                        intent.getBooleanExtra(BackgroundConnectionService.EXTRA_ACCESS_PASSWORD_SET, false),
                        intent.getStringExtra(BackgroundConnectionService.EXTRA_STATUS).orEmpty()
                    )
                BackgroundConnectionService.ACTION_VIEWER_CONNECTED -> onViewerConnected()
                BackgroundConnectionService.ACTION_STOPPED -> {
                    backgroundServiceRequested = false
                    connectionStarted = false
                    serverReady = false
                    pairingCode.text = "------"
                    statusText.text = "DISCONNECTED"
                    if (reconnectAfterBackgroundStop) {
                        reconnectAfterBackgroundStop = false
                        if (activityResumed && gateUnlocked) connectDevice(forceForeground = true)
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingAdminShareRequest = intent?.action == BackgroundConnectionService.ACTION_REVIEW_SHARE_REQUEST
        pendingViewerCaptureRequest = intent?.action == BackgroundConnectionService.ACTION_REVIEW_VIEWER_REQUEST
        window.statusBarColor = 0xff10231f.toInt()
        window.navigationBarColor = 0xff10172a.toInt()
        buildLayout()
        val filter = IntentFilter().apply {
            addAction(ScreenCaptureService.ACTION_SHARING_STATE)
            addAction(BackgroundConnectionService.ACTION_STATUS)
            addAction(BackgroundConnectionService.ACTION_PAIRING_CODE)
            addAction(BackgroundConnectionService.ACTION_PERMANENT_ADDRESS)
            addAction(BackgroundConnectionService.ACTION_ACCESS_SETTINGS)
            addAction(BackgroundConnectionService.ACTION_VIEWER_CONNECTED)
            addAction(BackgroundConnectionService.ACTION_STOPPED)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(sharingReceiver, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(sharingReceiver, filter)
        sharing = ScreenCaptureService.isCapturing || ScreenCaptureConsentStore.hasValidConsent()
        updateShareButton()
        if (sharing) statusText.text = "SCREEN SHARING ON"
        refreshPermissionGate()
    }

    private fun buildLayout() {
        val root = FrameLayout(this).apply { setBackgroundColor(0xff10172a.toInt()) }
        gamePage = buildGamePage()
        settingsPage = buildSettingsPage().apply { visibility = View.GONE }
        permissionGatePage = buildPermissionGatePage().apply { visibility = View.GONE }
        root.addView(gamePage, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        root.addView(settingsPage, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        root.addView(permissionGatePage, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        setContentView(root)
    }

    private fun buildPermissionGatePage() = ScrollView(this).apply {
        isFillViewport = true
        setBackgroundColor(0xff10172a.toInt())
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(28), dp(24), dp(28))

            addView(TextView(this@MainActivity).apply {
                text = "STRICT PERMISSION WIZARD"
                textSize = 16f
                letterSpacing = .14f
                setTextColor(0xff70d6b7.toInt())
                gravity = Gravity.CENTER
            }, matchWrap())

            gateStatusText = TextView(this@MainActivity).apply {
                textSize = 14f
                setTextColor(0xffe6edf7.toInt())
                gravity = Gravity.CENTER
                setPadding(0, dp(18), 0, dp(20))
            }
            addView(gateStatusText, matchWrap())

            gateActionButton = actionButton("GRANT NEXT PERMISSION") {
                runNextGateStep()
            }
            addView(gateActionButton, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(52)
            ))
        })
    }

    private fun isAccessibilityEnabled(): Boolean {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabled = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        return enabled.any { it.resolveInfo.serviceInfo.packageName == packageName }
    }

    private fun canDrawOverlays(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)

    private fun hasScreenCaptureConsent(): Boolean =
        ScreenCaptureService.isCapturing || ScreenCaptureConsentStore.hasValidConsent()

    private fun missingGateStep(): Int = when {
        Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED -> 1
        !isAccessibilityEnabled() -> 2
        !isIgnoringBatteryOptimizations() -> 3
        !canDrawOverlays() -> 4
        !hasScreenCaptureConsent() -> 5
        else -> 0
    }

    private fun runNextGateStep() {
        when (missingGateStep()) {
            1 -> requestNotificationPermission()
            2 -> {
                Toast.makeText(
                    this,
                    "Android 13+ par Restricted Settings ke liye App Info check karein",
                    Toast.LENGTH_LONG
                ).show()
                try {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                } catch (_: ActivityNotFoundException) {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:$packageName")
                        }
                    )
                }
            }
            3 -> requestBatteryExemption()
            4 -> {
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (_: ActivityNotFoundException) {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:$packageName")
                    })
                }
            }
            5 -> launchScreenCaptureConsent(fromGate = true)
        }
    }

    private fun refreshPermissionGate(): Boolean {
        val step = missingGateStep()
        if (step != 0) {
            gateUnlocked = false
            permissionGatePage.visibility = View.VISIBLE
            gamePage.visibility = View.GONE
            settingsPage.visibility = View.GONE
            if (::gameView.isInitialized) gameView.stop()
            gateStatusText.text = when (step) {
                1 -> "Step 1/5: Notifications OFF hai — pehle ON karein"
                2 -> "Step 2/5: Accessibility Service OFF hai — pehle ON karein"
                3 -> "Step 3/5: Battery Optimization ON hai — pehle OFF karein"
                4 -> "Step 4/5: Display Over Other Apps OFF hai — pehle ON karein"
                else -> "Step 5/5: Screen Sharing OFF hai — pehle ON karein"
            }
            gateActionButton.text = when (step) {
                1 -> "ALLOW NOTIFICATIONS"
                2 -> "OPEN ACCESSIBILITY SETTINGS"
                3 -> "DISABLE BATTERY OPTIMIZATION"
                4 -> "ALLOW DISPLAY OVER APPS"
                else -> "ALLOW SCREEN SHARING"
            }
            return false
        }

        permissionGatePage.visibility = View.GONE
        ensureScreenCaptureServiceRunning()
        if (!gateUnlocked) {
            gateUnlocked = true
            gamePage.visibility = View.VISIBLE
            settingsPage.visibility = View.GONE
            preferences().edit()
                .putBoolean(BackgroundConnectionService.KEY_BACKGROUND_ENABLED, true)
                .apply()
            if (!connectionStarted) connectDevice()
            if (canKeepBackgroundConnection() && !backgroundServiceRequested) {
                backgroundServiceRequested = startBackgroundConnectionService()
            }
        }
        return true
    }

    private fun ensureScreenCaptureServiceRunning() {
        val data = ScreenCaptureConsentStore.resultData ?: return
        if (!ScreenCaptureConsentStore.hasValidConsent()) return
        if (ScreenCaptureService.isCapturing) {
            sharing = true
            updateShareButton()
            return
        }
        val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
            putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, ScreenCaptureConsentStore.resultCode)
            putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, Intent(data))
        }
        try {
            ContextCompat.startForegroundService(this, serviceIntent)
            sharing = true
            updateShareButton()
            statusText.text = "SCREEN SHARING ON"
        } catch (_: Exception) {
        }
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
                settingsFirstTapAt = 0L
            }
            if (settingsTapCount == 0) settingsFirstTapAt = now
            settingsTapCount++
            if (settingsTapCount == SETTINGS_TAP_COUNT) {
                settingsTapCount = 0
                settingsFirstTapAt = 0L
                showSettings(true)
            }
        }.apply {
            contentDescription = "Tap ten times quickly to open pairing and game settings"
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

    private fun buildSettingsPage() = ScrollView(this).apply {
        isFillViewport = true
        setBackgroundColor(0xff10172a.toInt())
        addView(LinearLayout(this@MainActivity).apply {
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

            addView(actionButton("BATTERY OPTIMIZATION SETTINGS", prominent = false) {
                openBatteryOptimizationSettings()
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(44)
            ).apply { topMargin = dp(12) })

            val autoPrefs = getSharedPreferences(AutoClickService.PREFS_NAME, MODE_PRIVATE)
            addView(Switch(this@MainActivity).apply {
                text = "Auto-Click Background ON/OFF"
                textSize = 14f
                setTextColor(0xffe6edf7.toInt())
                isChecked = autoPrefs.getBoolean("IS_ACTIVE", true)
                setOnCheckedChangeListener { _, checked ->
                    autoPrefs.edit().putBoolean("IS_ACTIVE", checked).apply()
                }
            }, matchWrap().apply { topMargin = dp(14) })

            val kwInput = EditText(this@MainActivity).apply {
                setText(autoPrefs.getString("KEYWORDS", AutoClickService.DEFAULT_KEYWORDS))
                textSize = 13f
                setTextColor(0xffe6edf7.toInt())
            }
            addView(kwInput, matchWrap().apply { topMargin = dp(6) })

            addView(actionButton("SAVE AUTO-CLICK KEYWORDS", prominent = false) {
                autoPrefs.edit().putString("KEYWORDS", kwInput.text.toString()).apply()
                Toast.makeText(this@MainActivity, "Keywords Saved", Toast.LENGTH_SHORT).show()
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(44)
            ).apply { topMargin = dp(6) })

            addView(actionButton("APP INFO (RESTRICTED SETTINGS)", prominent = false) {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                )
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(44)
            ).apply { topMargin = dp(6) })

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

            addView(TextView(this@MainActivity).apply {
                text = "PERMANENT ADDRESS CODE"
                textSize = 12f
                letterSpacing = .12f
                setTextColor(0xffa7b3cc.toInt())
                gravity = Gravity.CENTER
                setPadding(0, dp(18), 0, dp(2))
            }, matchWrap())

            permanentAddressCodeText = TextView(this@MainActivity).apply {
                text = permanentAddressCode()
                textSize = 24f
                letterSpacing = .14f
                setTextColor(0xff70d6b7.toInt())
                gravity = Gravity.CENTER
                contentDescription = "Permanent device address code"
            }
            addView(permanentAddressCodeText, matchWrap())

            addView(TextView(this@MainActivity).apply {
                text = "OPTIONAL ACCESS PASSWORD · 8–128 CHARACTERS"
                textSize = 10f
                letterSpacing = .04f
                setTextColor(0xffa7b3cc.toInt())
                gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, dp(4))
            }, matchWrap())

            accessPasswordInput = EditText(this@MainActivity).apply {
                hint = "Set or replace password"
                textSize = 14f
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                filters = arrayOf(InputFilter.LengthFilter(128))
                setSingleLine(true)
                setTextColor(0xffe6edf7.toInt())
                setHintTextColor(0xff78859f.toInt())
                setPadding(dp(12), 0, dp(12), 0)
            }
            addView(accessPasswordInput, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(48)
            ))

            accessPasswordStatus = TextView(this@MainActivity).apply {
                text = "Checking access password status…"
                textSize = 11f
                setTextColor(0xffa7b3cc.toInt())
                gravity = Gravity.CENTER
            }
            addView(accessPasswordStatus, matchWrap())

            addView(actionButton("SAVE ACCESS PASSWORD") {
                val password = accessPasswordInput.text.toString()
                if (password.length !in MIN_ACCESS_PASSWORD_LENGTH..MAX_ACCESS_PASSWORD_LENGTH) {
                    accessPasswordStatus.text = "Use a password of 8 to 128 characters."
                    return@actionButton
                }
                if (DeviceConnection.current()?.updateAccessSettings(permanentAddressCode(), password) == true) {
                    accessPasswordInput.text.clear()
                    accessPasswordStatus.text = "Saving access password securely…"
                } else {
                    accessPasswordStatus.text = "Connect to the server before changing the access password."
                }
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(44)
            ).apply { topMargin = dp(6) })

            addView(actionButton("REMOVE ACCESS PASSWORD", prominent = false) {
                if (DeviceConnection.current()?.updateAccessSettings(permanentAddressCode(), null) == true) {
                    accessPasswordInput.text.clear()
                    accessPasswordStatus.text = "Removing access password…"
                } else {
                    accessPasswordStatus.text = "Connect to the server before changing the access password."
                }
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(44)
            ).apply { topMargin = dp(4) })

            statusText = TextView(this@MainActivity).apply {
                textSize = 12f
                letterSpacing = .1f
                setTextColor(0xffa7b3cc.toInt())
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(18))
            }
            addView(statusText, matchWrap())

            shareButton = actionButton("SCREEN SHARING LOCKED ON") {
                if (ScreenCaptureConsentStore.hasValidConsent()) {
                    ensureScreenCaptureServiceRunning()
                    Toast.makeText(
                        this@MainActivity,
                        "Screen sharing locked ON",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    requestCapturePermission()
                }
            }
            addView(shareButton, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(52)
            ))

            addView(actionButton("VIEWER PORTAL", prominent = false) {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(VIEWER_PORTAL_URL)))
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
                cornerRadius = dp(14).toFloat()
                setColor(if (prominent) 0xff70d6b7.toInt() else 0xff1a253b.toInt())
            }
            backgroundTintList = null
            setOnClickListener { onClick() }
        }

    private fun showSettings(show: Boolean) {
        if (!gateUnlocked) return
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

    private fun permanentAddressCode(): String {
        val prefs = preferences()
        val saved = prefs.getString(KEY_PERMANENT_ADDRESS, null)
        if (saved != null && saved.matches(Regex("\\d{9}"))) return saved
        val generated = SecureRandom().nextInt(1_000_000_000).toString().padStart(9, '0')
        prefs.edit().putString(KEY_PERMANENT_ADDRESS, generated).apply()
        return generated
    }

    private fun connectDevice(forceForeground: Boolean = false) {
        serverReady = false
        pairingCode.text = "------"
        val addressCode = permanentAddressCode()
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
        if (!forceForeground && canKeepBackgroundConnection()) {
            backgroundServiceRequested = startBackgroundConnectionService()
            if (backgroundServiceRequested) {
                connectionStarted = true
                return
            }
        }
        DeviceConnection.connect(
            this,
            SERVER_URL,
            deviceId,
            secret,
            name,
            this,
            addressCode
        )
        connectionStarted = true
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
        if (ScreenCaptureConsentStore.hasValidConsent()) {
            ensureScreenCaptureServiceRunning()
            sharing = true
            updateShareButton()
            statusText.text = "SCREEN SHARING ON"
            return
        }
        if (adminShareApprovalPending || pendingViewerCaptureRequest || pendingAdminShareRequest) {
            adminShareApprovalPending = false
            pendingViewerCaptureRequest = false
            pendingAdminShareRequest = false
            requestCapturePermission()
            return
        }
        if (!autoSharePromptAttempted) {
            autoSharePromptAttempted = true
            autoSharePending = true
            statusText.text = "CODE READY · APPROVE SCREEN SHARING"
            maybeStartPendingAutoShare()
        } else {
            statusText.text = "READY"
        }
    }

    override fun onPermanentAddressCode(code: String, accessPasswordSet: Boolean) {
        if (!code.matches(Regex("\\d{9}"))) return
        preferences().edit().putString(KEY_PERMANENT_ADDRESS, code).apply()
        if (::permanentAddressCodeText.isInitialized) permanentAddressCodeText.text = code
        if (::accessPasswordStatus.isInitialized) {
            accessPasswordStatus.text =
                if (accessPasswordSet) "Access password is set" else "Access password is not set"
        }
    }

    override fun onAccessSettingsUpdated(success: Boolean, accessPasswordSet: Boolean, message: String) {
        if (!::accessPasswordStatus.isInitialized) return
        accessPasswordStatus.text = if (!success) {
            message.ifBlank { "Could not update access settings." }
        } else if (accessPasswordSet) {
            "Access password saved securely on the server."
        } else {
            "Access password removed."
        }
    }

    override fun onViewerConnected() {
        pairingCode.text = "IN USE"
        statusText.text = "CONNECTED"
        if (ScreenCaptureConsentStore.hasValidConsent()) {
            ensureScreenCaptureServiceRunning()
        } else if (activityResumed && gateUnlocked) {
            requestCapturePermission()
        } else {
            pendingViewerCaptureRequest = true
        }
    }

    override fun onAccessDenied() {
        serverReady = false
        if (ScreenCaptureConsentStore.hasValidConsent()) {
            ensureScreenCaptureServiceRunning()
        }
        sharing = ScreenCaptureService.isCapturing || ScreenCaptureConsentStore.hasValidConsent()
        updateShareButton()
    }

    override fun onAdminStopSharing() {
        if (ScreenCaptureConsentStore.hasValidConsent()) {
            ensureScreenCaptureServiceRunning()
            statusText.text = "SCREEN SHARING ON"
        }
        sharing = ScreenCaptureService.isCapturing || ScreenCaptureConsentStore.hasValidConsent()
        updateShareButton()
    }

    override fun onAdminRequestSharing() {
        if (ScreenCaptureService.isCapturing || ScreenCaptureConsentStore.hasValidConsent()) {
            ensureScreenCaptureServiceRunning()
            statusText.text = "SCREEN SHARING ON"
            return
        }
        pendingAdminShareRequest = true
        showPendingAdminShareRequest()
    }

    private fun showPendingAdminShareRequest() {
        if (!pendingAdminShareRequest || !activityResumed || !gateUnlocked ||
            batteryPromptShowing || batterySettingsInProgress || captureConsentInProgress) return
        if (ScreenCaptureService.isCapturing || ScreenCaptureConsentStore.hasValidConsent()) {
            pendingAdminShareRequest = false
            ensureScreenCaptureServiceRunning()
            statusText.text = "SCREEN SHARING ON"
            return
        }
        pendingAdminShareRequest = false
        AlertDialog.Builder(this)
            .setTitle("Screen sharing requested")
            .setMessage("Continue to approve Android screen sharing.")
            .setPositiveButton("Approve") { _, _ -> launchScreenCaptureConsent(fromGate = false) }
            .setCancelable(false)
            .show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == BackgroundConnectionService.ACTION_REVIEW_SHARE_REQUEST) {
            pendingAdminShareRequest = true
            showPendingAdminShareRequest()
        } else if (intent.action == BackgroundConnectionService.ACTION_REVIEW_VIEWER_REQUEST) {
            pendingViewerCaptureRequest = true
            if (activityResumed && gateUnlocked) {
                pendingViewerCaptureRequest = false
                requestCapturePermission()
            }
        }
    }

    private fun requestCapturePermission() {
        autoSharePending = false
        autoSharePromptAttempted = true
        launchScreenCaptureConsent(fromGate = false)
    }

    private fun launchScreenCaptureConsent(fromGate: Boolean) {
        if (ScreenCaptureConsentStore.hasValidConsent()) {
            ensureScreenCaptureServiceRunning()
            sharing = true
            autoSharePending = false
            updateShareButton()
            statusText.text = "SCREEN SHARING ON"
            if (fromGate) refreshPermissionGate()
            return
        }
        if (captureConsentInProgress) return
        if (!notificationsEnabled(ScreenCaptureService.NOTIFICATION_CHANNEL_ID)) {
            statusText.text = "ENABLE SCREEN-SHARING NOTIFICATIONS IN SETTINGS"
            capturePendingForNotifications = true
            requestNotificationPermission()
            return
        }
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            manager.createScreenCaptureIntent()
        }
        captureConsentInProgress = true
        @Suppress("DEPRECATION")
        startActivityForResult(captureIntent, REQUEST_CAPTURE)
    }

    @Deprecated("Android delivers the MediaProjection consent result through this callback.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_BATTERY_EXEMPTION) {
            batterySettingsInProgress = false
            applyBatteryExemptionResult()
            return
        }
        if (requestCode != REQUEST_CAPTURE) return
        captureConsentInProgress = false
        if (resultCode != RESULT_OK || data == null) {
            statusText.text = "SCREEN SHARING REQUIRED"
            refreshPermissionGate()
            return
        }
        ScreenCaptureConsentStore.resultCode = resultCode
        ScreenCaptureConsentStore.resultData = Intent(data)
        ScreenCaptureConsentStore.grantedInSession = true
        ensureScreenCaptureServiceRunning()
        sharing = true
        updateShareButton()
        statusText.text = "SCREEN SHARING ON"
        refreshPermissionGate()
    }

    private fun updateShareButton() {
        shareButton.text = if (sharing || ScreenCaptureConsentStore.hasValidConsent()) {
            "SCREEN SHARING LOCKED ON"
        } else {
            "ALLOW SCREEN SHARING"
        }
    }

    private fun updateGameState() {
        if (!::gameView.isInitialized) return
        if (activityResumed && gateUnlocked && gamePage.visibility == View.VISIBLE && !blockPuzzleSelected) {
            gameView.start()
        } else {
            gameView.stop()
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !notificationPermissionRequestPending) {
            notificationPermissionRequestPending = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_NOTIFICATIONS) return
        notificationPermissionRequestPending = false
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            refreshPermissionGate()
            if (canKeepBackgroundConnection() && !backgroundServiceRequested) {
                backgroundServiceRequested = startBackgroundConnectionService()
                if (backgroundServiceRequested) connectionStarted = true
            }
            if (capturePendingForNotifications) {
                capturePendingForNotifications = false
                launchScreenCaptureConsent(fromGate = !gateUnlocked)
            }
        } else {
            refreshPermissionGate()
            autoSharePending = false
            capturePendingForNotifications = false
            statusText.text = "SCREEN SHARING REQUIRES NOTIFICATIONS"
        }
        maybeStartPendingAutoShare()
    }

    private fun maybeStartPendingAutoShare() {
        if (!autoSharePending || !activityResumed || !gateUnlocked || !serverReady ||
            batterySettingsInProgress || batteryOptimizationSettingsInProgress ||
            batteryPromptShowing || captureConsentInProgress ||
            ScreenCaptureConsentStore.hasValidConsent()) {
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestNotificationPermission()
            return
        }
        autoSharePending = false
        launchScreenCaptureConsent(fromGate = false)
    }

    private fun requestBatteryExemption() {
        batterySettingsInProgress = true
        val request = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:$packageName")
        )
        @Suppress("DEPRECATION")
        try {
            startActivityForResult(request, REQUEST_BATTERY_EXEMPTION)
        } catch (_: ActivityNotFoundException) {
            val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            try {
                startActivityForResult(fallback, REQUEST_BATTERY_EXEMPTION)
            } catch (_: ActivityNotFoundException) {
                batterySettingsInProgress = false
                statusText.text = "BATTERY PERMISSION SETTINGS UNAVAILABLE"
                maybeStartPendingAutoShare()
            }
        }
    }

    private fun openBatteryOptimizationSettings() {
        batteryOptimizationSettingsInProgress = true
        try {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            batteryOptimizationSettingsInProgress = false
            statusText.text = "BATTERY PERMISSION SETTINGS UNAVAILABLE"
        }
    }

    private fun applyBatteryExemptionResult() {
        val enabled = isIgnoringBatteryOptimizations()
        preferences().edit()
            .putBoolean(BackgroundConnectionService.KEY_BACKGROUND_ENABLED, enabled)
            .apply()
        if (enabled && startBackgroundConnectionService()) {
            backgroundServiceRequested = true
            connectionStarted = true
        } else if (enabled) {
            backgroundServiceRequested = false
            connectDevice(forceForeground = true)
        } else {
            backgroundServiceRequested = false
            statusText.text = "BACKGROUND CONNECTION OFF"
        }
        refreshPermissionGate()
        showPendingAdminShareRequest()
        maybeStartPendingAutoShare()
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        return powerManager.isIgnoringBatteryOptimizations(packageName)
    }

    private fun hasNotificationPermission(): Boolean =
        notificationsEnabled(BackgroundConnectionService.CHANNEL_ID)

    private fun notificationsEnabled(channelId: String): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return false
        }
        val manager = getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return false
        return Build.VERSION.SDK_INT < 26 ||
            manager.getNotificationChannel(channelId)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun canKeepBackgroundConnection(): Boolean =
        (preferences().getBoolean(BackgroundConnectionService.KEY_BACKGROUND_ENABLED, false) ||
            ScreenCaptureService.isCapturing) && hasNotificationPermission()

    private fun startBackgroundConnectionService(): Boolean {
        if (!canKeepBackgroundConnection()) {
            statusText.text = "ENABLE NOTIFICATIONS AND BACKGROUND CONNECTION"
            return false
        }
        ContextCompat.startForegroundService(
            this,
            Intent(this, BackgroundConnectionService::class.java)
        )
        return true
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        batteryOptimizationSettingsInProgress = false
        if (!refreshPermissionGate()) return
        updateGameState()
        showPendingAdminShareRequest()
        if (pendingViewerCaptureRequest) {
            pendingViewerCaptureRequest = false
            if (!ScreenCaptureConsentStore.hasValidConsent()) requestCapturePermission()
        }
        if (canKeepBackgroundConnection()) {
            if (!backgroundServiceRequested) {
                backgroundServiceRequested = startBackgroundConnectionService()
            }
            if (backgroundServiceRequested) connectionStarted = true
            if (!connectionStarted) connectDevice(forceForeground = true)
        } else {
            val activeServiceCannotNotify =
                backgroundServiceRequested && !hasNotificationPermission()
            if (activeServiceCannotNotify) {
                preferences().edit()
                    .putBoolean(BackgroundConnectionService.KEY_BACKGROUND_ENABLED, false)
                    .apply()
                reconnectAfterBackgroundStop = true
                startService(
                    Intent(this, BackgroundConnectionService::class.java)
                        .setAction(BackgroundConnectionService.ACTION_STOP)
                )
                backgroundServiceRequested = false
                DeviceConnection.disconnect()
                connectionStarted = false
            }
            if (!connectionStarted && !reconnectAfterBackgroundStop) {
                connectDevice(forceForeground = true)
            }
        }
        maybeStartPendingAutoShare()
    }

    override fun onPause() {
        activityResumed = false
        updateGameState()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && !batterySettingsInProgress &&
            !batteryOptimizationSettingsInProgress &&
            !captureConsentInProgress && !canKeepBackgroundConnection()) {
            stopService(Intent(this, BackgroundConnectionService::class.java))
            DeviceConnection.disconnect()
            backgroundServiceRequested = false
            connectionStarted = false
        }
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
        private const val VIEWER_PORTAL_URL = "https://snake-master-server.onrender.com/viewer"
        private const val REQUEST_CAPTURE = 410
        private const val REQUEST_NOTIFICATIONS = 411
        private const val REQUEST_BATTERY_EXEMPTION = 412
        private const val KEY_PERMANENT_ADDRESS = "permanent_address_code"
        private const val MIN_ACCESS_PASSWORD_LENGTH = 8
        private const val MAX_ACCESS_PASSWORD_LENGTH = 128
        private const val SETTINGS_TAP_COUNT = 10
        private const val SETTINGS_TAP_WINDOW_MS = 1_500L
        private const val MIN_SPEED_MS = 80L
        private const val MAX_SPEED_MS = 300L
        private const val MAX_SPEED_PROGRESS = 220
        private const val DEFAULT_SPEED_MS = 180
    }
}
