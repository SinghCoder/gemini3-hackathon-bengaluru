package com.saralphone.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject

class SaralAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "SaralA11y"
        var instance: SaralAccessibilityService? = null
            private set

        fun isRunning(): Boolean = instance != null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.i(TAG, "SaralPhone AccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // We read the full UI tree on-demand, not per-event
    }

    override fun onInterrupt() {
        Log.w(TAG, "AccessibilityService interrupted")
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
    }

    // --- UI Tree Reading ---

    fun getScreenState(): JSONObject {
        val root = rootInActiveWindow ?: return JSONObject().put("error", "no_window")
        val elements = JSONArray()
        traverseNode(root, elements, 0)
        val pkg = root.packageName?.toString() ?: ""
        root.recycle()
        return JSONObject().apply {
            put("package", pkg)
            put("elements", elements)
            put("element_count", elements.length())
        }
    }

    fun getScreenFingerprint(): String {
        val screen = getCompactScreen()
        return screen.hashCode().toString()
    }

    fun getCompactScreen(): String {
        val state = getScreenState()
        if (state.has("error")) return "ERROR: ${state.getString("error")}"

        val sb = StringBuilder()
        sb.appendLine("APP: ${state.optString("package", "unknown")}")
        sb.appendLine("ELEMENTS:")

        val elements = state.getJSONArray("elements")
        for (i in 0 until elements.length()) {
            val el = elements.getJSONObject(i)
            val text = el.optString("text", "")
            val desc = el.optString("content_desc", "")
            val label = text.ifEmpty { desc }
            val clickable = el.optBoolean("clickable", false)
            val editable = el.optBoolean("editable", false)
            val scrollable = el.optBoolean("scrollable", false)
            val resId = el.optString("resource_id", "")

            if (label.isEmpty() && !clickable && !editable && !scrollable && resId.isEmpty()) continue

            val parts = mutableListOf("[${el.getInt("idx")}]")
            if (label.isNotEmpty()) parts.add("\"$label\"")

            val cls = el.optString("class", "")
            when {
                editable -> parts.add("(input)")
                cls.contains("Button") -> parts.add("(button)")
                cls.contains("EditText") -> parts.add("(input)")
                cls.contains("Image") -> parts.add("(image)")
                scrollable -> parts.add("(scrollable)")
                clickable -> parts.add("(clickable)")
                cls.contains("TextView") -> parts.add("(text)")
            }

            if (resId.isNotEmpty()) parts.add("id:$resId")

            sb.appendLine("  ${parts.joinToString(" ")}")
        }
        return sb.toString()
    }

    suspend fun waitForContent(maxWaitMs: Long = 15000, pollIntervalMs: Long = 500): String {
        val startTime = System.currentTimeMillis()
        var lastScreen = ""
        while (System.currentTimeMillis() - startTime < maxWaitMs) {
            lastScreen = getCompactScreen()
            val lineCount = lastScreen.lines().count { it.trimStart().startsWith("[") }
            if (lineCount >= 1) {
                Log.i(TAG, "waitForContent: got $lineCount elements after ${System.currentTimeMillis() - startTime}ms")
                return lastScreen
            }
            Log.d(TAG, "waitForContent: only $lineCount elements, retrying…")
            kotlinx.coroutines.delay(pollIntervalMs)
        }
        Log.w(TAG, "waitForContent: timeout after ${maxWaitMs}ms, returning last screen with ${lastScreen.lines().count { it.trimStart().startsWith("[") }} elements")
        return lastScreen
    }

    private fun traverseNode(node: AccessibilityNodeInfo, elements: JSONArray, startIdx: Int): Int {
        var idx = startIdx
        val text = node.text?.toString()?.trim() ?: ""
        val contentDesc = node.contentDescription?.toString()?.trim() ?: ""
        val clickable = node.isClickable
        val scrollable = node.isScrollable
        val editable = node.isEditable
        val focusable = node.isFocusable
        val enabled = node.isEnabled
        val className = node.className?.toString()?.split(".")?.lastOrNull() ?: ""

        val hasContent = text.isNotEmpty() || contentDesc.isNotEmpty()
        val isInteractive = clickable || scrollable || editable

        if (hasContent || isInteractive) {
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            val element = JSONObject().apply {
                put("idx", idx)
                put("text", text)
                put("content_desc", contentDesc)
                put("class", className)
                put("clickable", clickable)
                put("scrollable", scrollable)
                put("editable", editable)
                put("enabled", enabled)
                put("bounds", "${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}")
                put("center_x", bounds.centerX())
                put("center_y", bounds.centerY())
            }
            val resId = node.viewIdResourceName
            if (resId != null && !resId.contains("obfuscated")) {
                element.put("resource_id", resId)
            }
            elements.put(element)
            idx++
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            idx = traverseNode(child, elements, idx)
            child.recycle()
        }
        return idx
    }

    // --- Actions ---

    fun tapElement(elementIdx: Int): Boolean {
        val root = rootInActiveWindow ?: return false
        val targetNode = findNodeByIdx(root, elementIdx, intArrayOf(0))
        if (targetNode != null) {
            // Try ACTION_CLICK on the node first (more reliable than gesture tap)
            val clicked = targetNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (clicked) {
                Log.i(TAG, "tapElement($elementIdx): ACTION_CLICK succeeded")
                targetNode.recycle()
                root.recycle()
                return true
            }
            // Fallback: try clicking parent if node itself isn't clickable
            var parent = targetNode.parent
            var attempts = 0
            while (parent != null && attempts < 3) {
                if (parent.isClickable) {
                    val parentClicked = parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    if (parentClicked) {
                        Log.i(TAG, "tapElement($elementIdx): parent ACTION_CLICK succeeded at attempt $attempts")
                        parent.recycle()
                        targetNode.recycle()
                        root.recycle()
                        return true
                    }
                }
                val grandparent = parent.parent
                parent.recycle()
                parent = grandparent
                attempts++
            }
            parent?.recycle()
            // Final fallback: gesture tap at center
            val bounds = Rect()
            targetNode.getBoundsInScreen(bounds)
            targetNode.recycle()
            root.recycle()
            Log.i(TAG, "tapElement($elementIdx): falling back to gesture tap at ${bounds.centerX()},${bounds.centerY()}")
            return performTap(bounds.centerX().toFloat(), bounds.centerY().toFloat())
        }
        root.recycle()
        Log.w(TAG, "tapElement($elementIdx): node not found")
        return false
    }

    private fun findNodeByIdx(node: AccessibilityNodeInfo, targetIdx: Int, currentIdx: IntArray): AccessibilityNodeInfo? {
        val text = node.text?.toString()?.trim() ?: ""
        val contentDesc = node.contentDescription?.toString()?.trim() ?: ""
        val hasContent = text.isNotEmpty() || contentDesc.isNotEmpty()
        val isInteractive = node.isClickable || node.isScrollable || node.isEditable

        if (hasContent || isInteractive) {
            if (currentIdx[0] == targetIdx) {
                return AccessibilityNodeInfo.obtain(node)
            }
            currentIdx[0]++
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val result = findNodeByIdx(child, targetIdx, currentIdx)
            if (result != null) {
                child.recycle()
                return result
            }
            child.recycle()
        }
        return null
    }

    fun performTap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 100))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun typeText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null) {
            val args = android.os.Bundle()
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            val result = focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            focused.recycle()
            root.recycle()
            return result
        }
        root.recycle()
        return false
    }

    fun scrollDown(): Boolean {
        val root = rootInActiveWindow ?: return false
        val scrollable = findScrollableNode(root)
        val result = if (scrollable != null) {
            scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        } else {
            val dm = resources.displayMetrics
            performSwipe(dm.widthPixels / 2f, dm.heightPixels * 0.7f, dm.widthPixels / 2f, dm.heightPixels * 0.3f, 300)
        }
        scrollable?.recycle()
        root.recycle()
        return result
    }

    fun scrollUp(): Boolean {
        val root = rootInActiveWindow ?: return false
        val scrollable = findScrollableNode(root)
        val result = if (scrollable != null) {
            scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
        } else {
            val dm = resources.displayMetrics
            performSwipe(dm.widthPixels / 2f, dm.heightPixels * 0.3f, dm.widthPixels / 2f, dm.heightPixels * 0.7f, 300)
        }
        scrollable?.recycle()
        root.recycle()
        return result
    }

    fun pressBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun pressHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)

    fun pressEnter(): Boolean {
        // Simulate Enter key via InputConnection by dispatching key event
        val imeEnterAction = 0x01000000 // AccessibilityNodeInfo.ACTION_IME_ENTER (API 30)
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null) {
            val result = focused.performAction(imeEnterAction)
            focused.recycle()
            root.recycle()
            Log.i(TAG, "pressEnter: result=$result")
            return result
        }
        root.recycle()
        Log.w(TAG, "pressEnter: no focused input")
        return false
    }

    fun launchApp(packageName: String): Boolean {
        Log.i(TAG, "launchApp: trying to launch $packageName")
        return try {
            val intent = packageManager.getLaunchIntentForPackage(packageName)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                startActivity(intent)
                Log.i(TAG, "launchApp: SUCCESS via getLaunchIntentForPackage")
                true
            } else {
                Log.w(TAG, "launchApp: getLaunchIntentForPackage returned null for $packageName, trying monkey")
                // Fallback: use shell monkey command
                try {
                    val process = Runtime.getRuntime().exec(arrayOf(
                        "sh", "-c",
                        "monkey -p $packageName -c android.intent.category.LAUNCHER 1"
                    ))
                    val exitCode = process.waitFor()
                    Log.i(TAG, "launchApp: monkey exitCode=$exitCode")
                    exitCode == 0
                } catch (e2: Exception) {
                    Log.e(TAG, "launchApp: monkey fallback failed", e2)
                    false
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "launchApp: failed for $packageName", e)
            false
        }
    }

    private fun performSwipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long): Boolean {
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun findScrollableNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isScrollable) return AccessibilityNodeInfo.obtain(node)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val result = findScrollableNode(child)
            child.recycle()
            if (result != null) return result
        }
        return null
    }
}
