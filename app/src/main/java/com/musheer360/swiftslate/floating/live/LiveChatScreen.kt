package com.musheer360.swiftslate.floating.live

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo

internal data class ChatTarget(val packageName: String, val windowId: Int, val header: String, val editorId: Int)
internal data class ChatScreen(
    val target: ChatTarget,
    val windowBounds: Rect,
    val body: Rect,
    val lines: List<ChatLine>,
    val emptyEditor: Boolean,
    val strictChat: Boolean,
    val atBottom: Boolean
) {
    val messageKey: String get() = lines.takeLast(5).joinToString("\u001e") {
        it.direction.name + ":" + it.text
    }
}

/** Bounded snapshots. Never retains AccessibilityNodeInfo across a network request. */
internal class LiveChatScreen(private val service: AccessibilityService) {
    private data class Item(
        val id: String, val hash: Int, val text: String, val bounds: Rect, val editable: Boolean,
        val focused: Boolean, val password: Boolean, val hint: Boolean, val visible: Boolean,
        val klass: String, val forward: Boolean, val enabled: Boolean
    )

    private fun recycle(node: AccessibilityNodeInfo) {
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < 33) node.recycle()
    }

    private fun snapshot(root: AccessibilityNodeInfo): List<Item> {
        val out = ArrayList<Item>()
        var visited = 0
        fun visit(n: AccessibilityNodeInfo, depth: Int) {
            if (++visited > 650 || depth > 25) return
            val bounds = Rect().also(n::getBoundsInScreen)
            out += Item(
                n.viewIdResourceName.orEmpty(), n.hashCode(),
                n.text?.toString().orEmpty().take(1200), bounds,
                n.isEditable, n.isFocused, n.isPassword, n.isShowingHintText, n.isVisibleToUser,
                n.className?.toString().orEmpty(), n.actionList.any {
                    it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD.id ||
                        it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id
                }, n.isEnabled
            )
            for (i in 0 until n.childCount) {
                if (visited >= 650) break
                val child = n.getChild(i) ?: continue
                try { visit(child, depth + 1) } finally { recycle(child) }
            }
        }
        visit(root, 0)
        return out.filter { it.visible && !it.bounds.isEmpty }
    }

    fun read(): ChatScreen? {
        val root = service.rootInActiveWindow ?: return null
        try {
            val pkg = root.packageName?.toString() ?: return null
            if (pkg !in LiveChatPolicy.draftApps) return null
            val rootBounds = Rect().also(root::getBoundsInScreen)
            if (rootBounds.isEmpty) return null
            val all = snapshot(root)
            if (all.any { it.password && it.focused }) return null
            val whatsapp = pkg in LiveChatPolicy.whatsApp
            val strictEditors = all.filter { it.editable && !it.password && it.id == pkg + ":id/entry" }
            val focusedEditors = all.filter { it.editable && !it.password && it.focused }
            val editor = strictEditors.singleOrNull() ?: focusedEditors.singleOrNull() ?: return null
            if (!editor.enabled) return null
            val density = service.resources.displayMetrics.density
            val strictHeader = all.filter {
                it.id == pkg + ":id/conversation_contact_name" && it.text.isNotBlank()
            }.singleOrNull()
            val header = strictHeader ?: all.filter {
                !it.editable && it.text.isNotBlank() && it.text.length <= 120 &&
                    it.bounds.top >= rootBounds.top &&
                    it.bounds.bottom <= rootBounds.top + 120 * density &&
                    it.bounds.bottom < editor.bounds.top
            }.minByOrNull { it.bounds.top } ?: return null
            val chatArea = Rect(rootBounds.left, header.bounds.bottom, rootBounds.right, editor.bounds.top)
            if (chatArea.height() < 70 * density || chatArea.width() < 100 * density) return null

            val list = all.filter {
                (it.id == pkg + ":id/conversation_list" ||
                    it.klass.endsWith("ListView") || it.klass.endsWith("RecyclerView")) &&
                    it.bounds.height() >= chatArea.height() * 0.45 &&
                    Rect.intersects(it.bounds, chatArea)
            }.maxByOrNull { it.bounds.width().toLong() * it.bounds.height() }
            if (list != null) chatArea.intersect(list.bounds)
            if (chatArea.isEmpty) return null
            val strict = whatsapp && strictHeader != null && strictEditors.size == 1 && list != null &&
                service.resources.configuration.layoutDirection != View.LAYOUT_DIRECTION_RTL
            val visibleText = all.filter {
                !it.editable && !it.password && it.text.isNotBlank() &&
                    it.bounds.top >= chatArea.top && it.bounds.bottom <= chatArea.bottom &&
                    it.bounds.left >= chatArea.left && it.bounds.right <= chatArea.right
            }.sortedWith(compareBy<Item> { it.bounds.top }.thenBy { it.bounds.left })
            val messageNodes = if (whatsapp) visibleText.filter { it.id == pkg + ":id/message_text" }
                else emptyList()
            val lines = if (messageNodes.isNotEmpty()) {
                messageNodes.takeLast(16).map {
                    ChatLine(it.text, LiveChatPolicy.direction(
                        it.bounds.left, it.bounds.right, chatArea.left, chatArea.right
                    ))
                }
            } else {
                visibleText.filter { it.text.length >= 2 }.takeLast(16).map { ChatLine(it.text, Direction.UNKNOWN) }
            }
            return ChatScreen(
                ChatTarget(pkg, root.windowId, header.text, editor.hash), rootBounds, chatArea,
                lines, editor.text.isBlank() || editor.hint, strict, list != null && !list.forward
            )
        } finally { recycle(root) }
    }

    private inline fun <T> withEditor(target: ChatTarget, block: (AccessibilityNodeInfo) -> T): T? {
        val root = service.rootInActiveWindow ?: return null
        try {
            if (root.packageName?.toString() != target.packageName || root.windowId != target.windowId) return null
            val exact = if (target.packageName in LiveChatPolicy.whatsApp) {
                root.findAccessibilityNodeInfosByViewId(target.packageName + ":id/entry")
            } else emptyList()
            val found = if (exact.isNotEmpty()) exact else listOfNotNull(root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT))
            try {
                val editor = found.singleOrNull {
                    it.hashCode() == target.editorId && it.isEditable && !it.isPassword && it.isVisibleToUser && it.isEnabled
                } ?: return null
                return block(editor)
            } finally { found.filter { it !== root }.forEach(::recycle) }
        } finally { recycle(root) }
    }

    fun writeEmpty(target: ChatTarget, text: String): Boolean = withEditor(target) { editor ->
        if (!editor.refresh() || (!editor.text.isNullOrBlank() && !editor.isShowingHintText)) false
        else editor.performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
        )
    } ?: false

    fun editorMatches(target: ChatTarget, text: String): Boolean =
        withEditor(target) { it.refresh() && it.text?.toString() == text } ?: false

    /** The only send operation: exactly one visible enabled WhatsApp send resource in this same chat. */
    fun clickSend(target: ChatTarget, text: String, expectedMessageKey: String): Boolean {
        val fresh = read() ?: return false
        if (fresh.target != target || fresh.messageKey != expectedMessageKey || !fresh.strictChat ||
            !fresh.atBottom || !editorMatches(target, text)) return false
        val root = service.rootInActiveWindow ?: return false
        try {
            if (root.packageName?.toString() != target.packageName || root.windowId != target.windowId) return false
            val buttons = root.findAccessibilityNodeInfosByViewId(target.packageName + ":id/send")
            try {
                val send = buttons.singleOrNull { it.isVisibleToUser && it.isEnabled && it.isClickable }
                    ?: return false
                if (!send.refresh() || !send.isEnabled || !send.isVisibleToUser || !send.isClickable) return false
                return send.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            } finally { buttons.forEach(::recycle) }
        } finally { recycle(root) }
    }
}
