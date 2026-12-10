package ai.sillygirl.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

data class UiBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
}

data class UiElement(
    val id: Int,
    val className: String,
    val text: String?,
    val contentDescription: String?,
    val attrs: List<String>,
    val bounds: UiBounds,
    val depth: Int,
) {
    val centerX: Int get() = bounds.centerX
    val centerY: Int get() = bounds.centerY
    val isClickableOrEditable: Boolean
        get() = attrs.any { it == "clickable" || it == "editable" || it == "checked" || it == "unchecked" }
}

data class ViewTreeSnapshot(
    val text: String,
    val elements: List<UiElement>,
)

data class EditableTargetResult(
    val imeAlreadyVisible: Boolean = false,
    val targetX: Int? = null,
    val targetY: Int? = null,
)

class VdAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "VdA11yService"
        private const val MAX_DEPTH = 15
        private const val MAX_NODES = 200

        @Volatile
        var instance: VdAccessibilityService? = null
            private set

        fun isAccessibilityServiceEnabled(context: Context): Boolean {
            return try {
                val enabled = Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                ) ?: return false
                val fullName = "${context.packageName}/${VdAccessibilityService::class.java.name}"
                val shortName = "${context.packageName}/.accessibility.VdAccessibilityService"
                enabled.split(':').any { entry ->
                    entry.equals(fullName, ignoreCase = true) ||
                        entry.equals(shortName, ignoreCase = true)
                }
            } catch (_: Exception) {
                false
            }
        }

        fun captureViewTree(displayId: Int, displayWidth: Int, displayHeight: Int): String? {
            return captureViewTreeSnapshot(displayId, displayWidth, displayHeight)?.text
        }

        fun captureViewTreeSnapshot(
            displayId: Int,
            displayWidth: Int,
            displayHeight: Int,
        ): ViewTreeSnapshot? {
            return instance?.captureViewTreeInternal(displayId, displayWidth, displayHeight)
        }

        fun prepareAndFindEditableTarget(
            displayId: Int,
            displayWidth: Int,
            displayHeight: Int,
        ): EditableTargetResult {
            return instance?.prepareAndFindEditableTargetInternal(
                displayId,
                displayWidth,
                displayHeight,
            ) ?: EditableTargetResult()
        }

        fun getTopPackageOnDisplay(displayId: Int): String? {
            val service = instance ?: return null
            return try {
                val windowList = if (displayId == 0) {
                    service.windows
                } else {
                    try {
                        @Suppress("UNCHECKED_CAST")
                        val allWindows = service.javaClass.getMethod("getWindowsOnAllDisplays")
                            .invoke(service) as? android.util.SparseArray<List<android.view.accessibility.AccessibilityWindowInfo>>
                        allWindows?.get(displayId)
                    } catch (e: Exception) {
                        service.windows
                    }
                }
                windowList?.firstNotNullOfOrNull { window ->
                    val root = window.getRoot(0) ?: return@firstNotNullOfOrNull null
                    val pkg = root.packageName?.toString()
                    root.recycle()
                    pkg?.takeIf { it != "com.android.systemui" }
                }
            } catch (e: Exception) {
                Log.w(TAG, "getTopPackageOnDisplay failed", e)
                null
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        serviceInfo = serviceInfo.apply {
            flags = flags or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        }
        Log.i(TAG, "AccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // We only use on-demand tree queries, not event-driven
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    private fun captureViewTreeInternal(
        displayId: Int,
        displayWidth: Int,
        displayHeight: Int,
    ): ViewTreeSnapshot? {
        return try {
            val windowsMap = windows?.takeIf { displayId == 0 }
                ?: try {
                    @Suppress("UNCHECKED_CAST")
                    val allWindows = javaClass.getMethod("getWindowsOnAllDisplays").invoke(this)
                        as? android.util.SparseArray<List<android.view.accessibility.AccessibilityWindowInfo>>
                    allWindows?.get(displayId)
                } catch (e: Exception) {
                    Log.w(TAG, "getWindowsOnAllDisplays failed, falling back to getWindows()", e)
                    windows
                }

            if (windowsMap.isNullOrEmpty()) {
                Log.w(TAG, "No windows found for displayId=$displayId")
                return null
            }

            val sb = StringBuilder()
            val elements = mutableListOf<UiElement>()
            var nodeCount = 0

            for (window in windowsMap) {
                val root = window.getRoot(AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID)
                    ?: continue

                val packageName = root.packageName?.toString() ?: ""
                if (packageName == "com.android.systemui") {
                    root.recycle()
                    continue
                }

                traverseNode(
                    node = root,
                    depth = 0,
                    sb = sb,
                    elements = elements,
                    displayWidth = displayWidth,
                    displayHeight = displayHeight,
                    nodeCount = { nodeCount },
                    incCount = { nodeCount++ },
                )
                root.recycle()
            }

            if (sb.isEmpty()) null else ViewTreeSnapshot(sb.toString().trimEnd(), elements)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to capture view tree", e)
            null
        }
    }

    private fun traverseNode(
        node: AccessibilityNodeInfo,
        depth: Int,
        sb: StringBuilder,
        elements: MutableList<UiElement>,
        displayWidth: Int,
        displayHeight: Int,
        nodeCount: () -> Int,
        incCount: () -> Unit,
    ) {
        if (depth > MAX_DEPTH || nodeCount() >= MAX_NODES) return
        if (!node.isVisibleToUser) return

        val text = node.text?.toString()?.take(50)
        val desc = node.contentDescription?.toString()?.take(50)
        val className = node.className?.toString()?.substringAfterLast('.') ?: ""

        val isClickable = node.isClickable
        val isEditable = node.isEditable
        val isScrollable = node.isScrollable
        val isCheckable = node.isCheckable
        val isChecked = node.isChecked

        val hasContent = !text.isNullOrBlank() || !desc.isNullOrBlank()
        val isInteractive = isClickable || isEditable || isScrollable || isCheckable

        // Skip leaf nodes with no content and no interactivity
        val childCount = node.childCount
        if (!hasContent && !isInteractive && childCount == 0) return

        incCount()

        val bounds = Rect()
        node.getBoundsInScreen(bounds)

        // Emit absolute device-pixel bounds. The model taps in this same
        // coordinate space, so no normalized 0-1000 conversion is applied.
        val x1 = bounds.left.coerceIn(0, (displayWidth - 1).coerceAtLeast(0))
        val y1 = bounds.top.coerceIn(0, (displayHeight - 1).coerceAtLeast(0))
        val x2 = bounds.right.coerceIn(0, (displayWidth - 1).coerceAtLeast(0))
        val y2 = bounds.bottom.coerceIn(0, (displayHeight - 1).coerceAtLeast(0))

        // Only emit line if this node has content or is interactive and has valid bounds
        if ((hasContent || isInteractive) && x2 > x1 && y2 > y1) {
            val attrs = mutableListOf<String>()
            if (isEditable) attrs.add("editable")
            if (isScrollable) attrs.add("scrollable")
            if (isCheckable) attrs.add(if (isChecked) "checked" else "unchecked")
            if (isClickable && !isEditable) attrs.add("clickable")

            val elementId = elements.size + 1
            val clampedBounds = UiBounds(x1, y1, x2, y2)
            val element = UiElement(
                id = elementId,
                className = className,
                text = text?.takeIf { it.isNotBlank() },
                contentDescription = desc?.takeIf { it.isNotBlank() && it != text },
                attrs = attrs,
                bounds = clampedBounds,
                depth = depth,
            )
            elements.add(element)

            val indent = "  ".repeat(depth)
            sb.append("[$elementId] ").append(indent).append(className)

            if (!text.isNullOrBlank()) sb.append(" \"$text\"")
            if (!desc.isNullOrBlank() && desc != text) sb.append(" ($desc)")
            if (attrs.isNotEmpty()) sb.append(" ").append(attrs.joinToString(","))

            sb.append(" center=(${element.centerX},${element.centerY})")
            sb.append(" ($x1,$y1)-($x2,$y2)")
            sb.append('\n')
        }

        // Recurse children
        for (i in 0 until childCount) {
            val child = node.getChild(i) ?: continue
            traverseNode(
                node = child,
                depth = depth + 1,
                sb = sb,
                elements = elements,
                displayWidth = displayWidth,
                displayHeight = displayHeight,
                nodeCount = nodeCount,
                incCount = incCount,
            )
            child.recycle()
        }
    }

    private fun prepareAndFindEditableTargetInternal(
        displayId: Int,
        displayWidth: Int,
        displayHeight: Int,
    ): EditableTargetResult {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                softKeyboardController.setShowMode(SHOW_MODE_IGNORE_HARD_KEYBOARD)
            }.onFailure { e ->
                Log.w(TAG, "Failed to set soft keyboard show mode: ${e.message}")
            }
        }

        val windowList = try {
            if (displayId == 0) {
                windows
            } else {
                @Suppress("UNCHECKED_CAST")
                val allWindows = javaClass.getMethod("getWindowsOnAllDisplays").invoke(this)
                    as? android.util.SparseArray<List<AccessibilityWindowInfo>>
                allWindows?.get(displayId)
            }
        } catch (e: Exception) {
            Log.w(TAG, "getWindowsOnAllDisplays failed in prepareAndFindEditableTarget: ${e.message}")
            windows
        }

        if (windowList.isNullOrEmpty()) {
            return EditableTargetResult()
        }

        val imeVisible = windowList.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        if (imeVisible) {
            return EditableTargetResult(imeAlreadyVisible = true)
        }

        var focusedEditableBounds: Rect? = null
        var firstEditableBounds: Rect? = null

        for (window in windowList) {
            if (window.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
            val root = window.getRoot(AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID)
                ?: continue
            val packageName = root.packageName?.toString() ?: ""
            if (packageName == "com.android.systemui") {
                root.recycle()
                continue
            }

            try {
                val inputFocused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                if (inputFocused != null) {
                    try {
                        if (inputFocused.isVisibleToUser && inputFocused.isEditable) {
                            val b = validBounds(inputFocused, displayWidth, displayHeight)
                            if (b != null) {
                                inputFocused.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                                focusedEditableBounds = b
                            }
                        }
                    } finally {
                        inputFocused.recycle()
                    }
                }
                if (focusedEditableBounds != null) break

                val foundFocused = findEditableNode(root, requireFocused = true, depth = 0, displayWidth = displayWidth, displayHeight = displayHeight)
                if (foundFocused != null) {
                    focusedEditableBounds = foundFocused
                    break
                }

                if (firstEditableBounds == null) {
                    firstEditableBounds = findEditableNode(root, requireFocused = false, depth = 0, displayWidth = displayWidth, displayHeight = displayHeight)
                }
            } finally {
                root.recycle()
            }
        }

        val chosen = focusedEditableBounds ?: firstEditableBounds ?: return EditableTargetResult()
        return EditableTargetResult(
            imeAlreadyVisible = false,
            targetX = ((chosen.left + chosen.right) / 2).coerceIn(0, (displayWidth - 1).coerceAtLeast(0)),
            targetY = ((chosen.top + chosen.bottom) / 2).coerceIn(0, (displayHeight - 1).coerceAtLeast(0)),
        )
    }

    private fun validBounds(node: AccessibilityNodeInfo, displayWidth: Int, displayHeight: Int): Rect? {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val x1 = rect.left.coerceIn(0, (displayWidth - 1).coerceAtLeast(0))
        val y1 = rect.top.coerceIn(0, (displayHeight - 1).coerceAtLeast(0))
        val x2 = rect.right.coerceIn(0, (displayWidth - 1).coerceAtLeast(0))
        val y2 = rect.bottom.coerceIn(0, (displayHeight - 1).coerceAtLeast(0))
        return if (x2 > x1 && y2 > y1) Rect(x1, y1, x2, y2) else null
    }

    private fun findEditableNode(
        node: AccessibilityNodeInfo,
        requireFocused: Boolean,
        depth: Int,
        displayWidth: Int,
        displayHeight: Int,
    ): Rect? {
        if (depth > MAX_DEPTH || !node.isVisibleToUser) return null

        if (node.isEditable && (!requireFocused || node.isFocused)) {
            val bounds = validBounds(node, displayWidth, displayHeight)
            if (bounds != null) {
                node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                return bounds
            }
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try {
                val found = findEditableNode(child, requireFocused, depth + 1, displayWidth, displayHeight)
                if (found != null) return found
            } finally {
                child.recycle()
            }
        }
        return null
    }
}
