package com.snakemaster

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class AutoClickService : AccessibilityService() {

    private var lastClickTime = 0L
    private val handler = Handler(Looper.getMainLooper())

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("IS_ACTIVE", true)) return
        if (System.currentTimeMillis() - lastClickTime < 2000) return

        val allRoots = mutableListOf<AccessibilityNodeInfo>()
        try {
            windows?.forEach { window ->
                window.root?.let { allRoots.add(it) }
            }
        } catch (_: Exception) {
        }
        rootInActiveWindow?.let { allRoots.add(it) }

        if (allRoots.isEmpty()) return

        // Android 14/15: "Share one app" -> "Entire screen"
        for (root in allRoots) {
            val singleAppNode = findNodeByKeywords(
                root,
                listOf("Share one app", "एक ऐप शेयर करें", "A single app")
            )
            if (singleAppNode != null) {
                lastClickTime = System.currentTimeMillis()
                tapNode(singleAppNode)
                handler.postDelayed({
                    val freshRoots = mutableListOf<AccessibilityNodeInfo>()
                    windows?.forEach { it.root?.let { r -> freshRoots.add(r) } }
                    rootInActiveWindow?.let { freshRoots.add(it) }

                    for (fr in freshRoots) {
                        val entireScreenNode =
                            findNodeByKeywords(fr, listOf("Entire screen", "पूरी स्क्रीन"))
                        if (entireScreenNode != null) {
                            tapNode(entireScreenNode)
                            break
                        }
                    }
                }, 400)
                return
            }
        }

        val rawKeywords = prefs.getString("KEYWORDS", DEFAULT_KEYWORDS) ?: ""
        val keywordList = rawKeywords.split(",").map { it.trim() }.filter { it.isNotEmpty() }

        for (root in allRoots) {
            val targetNode = findNodeByKeywords(root, keywordList)
            if (targetNode != null) {
                lastClickTime = System.currentTimeMillis()
                handler.postDelayed({
                    tapNode(targetNode)
                }, 300)
                break
            }
        }
    }

    private fun findNodeByKeywords(
        node: AccessibilityNodeInfo?,
        keywords: List<String>
    ): AccessibilityNodeInfo? {
        if (node == null) return null
        val text = node.text?.toString()?.trim() ?: ""
        val desc = node.contentDescription?.toString()?.trim() ?: ""

        for (kw in keywords) {
            if (text.equals(kw, ignoreCase = true) || desc.equals(kw, ignoreCase = true)) {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            val found = findNodeByKeywords(node.getChild(i), keywords)
            if (found != null) return found
        }
        return null
    }

    private fun tapNode(node: AccessibilityNodeInfo) {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val x = rect.exactCenterX()
        val y = rect.exactCenterY()
        if (x > 0f && y > 0f) {
            val path = Path().apply { moveTo(x, y) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 100))
                .build()
            dispatchGesture(gesture, null, null)
        }
    }

    override fun onInterrupt() = Unit

    companion object {
        const val PREFS_NAME = "AutoClickPrefs"
        const val DEFAULT_KEYWORDS =
            "Start now, Allow, Start, Accept, Share, Start recording, Start casting, Share screen, अभी शुरू करें, अनुमति दें, शुरू करें"
    }
}
