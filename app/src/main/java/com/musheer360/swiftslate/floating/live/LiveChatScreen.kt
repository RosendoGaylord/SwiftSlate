package com.musheer360.swiftslate.floating.live

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo

internal data class ChatTarget(val packageName: String, val windowId: Int, val header: String, val editorId: Int)
internal data class ChatScreenMeta(
    val nodeCount: Int = 0,
    val truncated: Boolean = false,
    val strictReason: String = "ok",
    val editorIdName: String = "",
    val editorTextLen: Int = 0,
    val editorHint: Boolean = false,
    val editorHintTextLen: Int = 0,
    val editorHintMatches: Boolean = false,
    val hasEnabledSend: Boolean = false,
    val listIdName: String = "",
    val listClass: String = "",
    val hasScrollDown: Boolean = false,
    val hasScrollUp: Boolean = false,
    val hasScrollFwd: Boolean = false,
    val hasScrollBack: Boolean = false,
    val hasScrollToBottomBtn: Boolean = false,
    val rowCount: Int = -1,
    val lastRowIndex: Int = -1,
    val lastMsgGapDp: Int = -1,
    val visibleTextCount: Int = 0,
    val messageNodeCount: Int = 0,
    val lastDirDetail: String = ""
)

internal data class ChatScreen(
    val target: ChatTarget,
    val windowBounds: Rect,
    val body: Rect,
    val lines: List<ChatLine>,
    val emptyEditor: Boolean,
    val strictChat: Boolean,
    val atBottom: Boolean,
    val composer: Rect,
    val meta: ChatScreenMeta = ChatScreenMeta()
) {
    val messageKey: String get() = lines.takeLast(5).joinToString("\u001e") {
        it.direction.name + ":" + it.text
    }
}

/** Bounded snapshots. Never retains AccessibilityNodeInfo across a network request. */
internal class LiveChatScreen(private val service: AccessibilityService) {
    private companion object {
        const val MAX_NODES = 1500
        const val MAX_DEPTH = 35
        val headerIds = setOf(
            "chat_title", "conversation_title", "toolbar_title", "contact_name",
            "chat_name", "thread_title", "recipient_name", "header_title",
            "action_bar_title", "title_text", "user_name", "peer_name", "name_text"
        )
        val composerIds = setOf(
            "message_input", "message_edit_text", "compose_text", "compose_edit_text",
            "chat_input", "input_message", "message", "message_field", "message_input_text",
            "composer", "entry", "edit_message", "chat_edit_text", "msg_input", "input_text"
        )
        val messageIds = setOf(
            "message_text", "message_body", "chat_message_text", "text_message",
            "message_content", "message_text_view", "message_bubble_text", "bubble_text",
            "message_label", "tv_message", "txt_message"
        )
    }

    private data class Item(
        val id: String, val hash: Int, val text: String, val hintText: String,
        val contentDesc: String, val bounds: Rect, val editable: Boolean,
        val clickable: Boolean, val focused: Boolean, val password: Boolean,
        val hint: Boolean, val visible: Boolean, val klass: String,
        val scrollDown: Boolean, val scrollUp: Boolean,
        val scrollForward: Boolean, val scrollBackward: Boolean,
        val enabled: Boolean, val rowCount: Int, val rowIndex: Int
    )

    private fun recycle(node: AccessibilityNodeInfo) {
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < 33) node.recycle()
    }

    private fun snapshot(root: AccessibilityNodeInfo): Pair<List<Item>, Pair<Int, Boolean>> {
        val out = ArrayList<Item>()
        var visited = 0
        var truncated = false
        fun visit(n: AccessibilityNodeInfo, depth: Int) {
            if (visited >= MAX_NODES) { truncated = true; return }
            if (depth > MAX_DEPTH) { truncated = true; return }
            visited++
            val bounds = Rect().also(n::getBoundsInScreen)
            val actions = n.actionList
            val hintText = if (Build.VERSION.SDK_INT >= 26) n.hintText?.toString().orEmpty() else ""
            val rowCount = n.collectionInfo?.rowCount ?: -1
            val rowIndex = n.collectionItemInfo?.rowIndex ?: -1
            out += Item(
                id = n.viewIdResourceName.orEmpty(),
                hash = n.hashCode(),
                text = n.text?.toString().orEmpty().take(1200),
                hintText = hintText.take(120),
                contentDesc = n.contentDescription?.toString().orEmpty().take(120),
                bounds = bounds,
                editable = n.isEditable,
                clickable = n.isClickable,
                focused = n.isFocused,
                password = n.isPassword,
                hint = n.isShowingHintText,
                visible = n.isVisibleToUser,
                klass = n.className?.toString().orEmpty(),
                scrollDown = actions.any { it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id },
                scrollUp = actions.any { it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id },
                scrollForward = actions.any { it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD.id },
                scrollBackward = actions.any { it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD.id },
                enabled = n.isEnabled,
                rowCount = rowCount,
                rowIndex = rowIndex
            )
            for (i in 0 until n.childCount) {
                if (visited >= MAX_NODES) { truncated = true; break }
                val child = n.getChild(i) ?: continue
                try { visit(child, depth + 1) } finally { recycle(child) }
            }
        }
        visit(root, 0)
        return out.filter { it.visible && !it.bounds.isEmpty } to (visited to truncated)
    }

    private fun isSendControl(
        pkg: String,
        id: String,
        contentDesc: String,
        text: String,
        bounds: Rect,
        composer: Rect,
        yPad: Int
    ): Boolean {
        if (bounds.isEmpty ||
            bounds.centerY() !in (composer.top - yPad)..(composer.bottom + yPad) ||
            bounds.centerX() in composer.left..composer.right) return false
        if (pkg in LiveChatPolicy.whatsApp) return id == pkg + ":id/send"
        val caption = contentDesc.takeIf { it.isNotBlank() } ?: text
        return LiveChatPolicy.isSend(id, caption)
    }

    private fun hasEnabledSendNear(
        all: List<Item>,
        pkg: String,
        composer: Rect,
        yPad: Int
    ): Boolean = all.any {
        it.clickable && it.enabled && !it.editable &&
            isSendControl(pkg, it.id, it.contentDesc, it.text, it.bounds, composer, yPad)
    }

    private fun hasEnabledSendInTree(
        root: AccessibilityNodeInfo,
        pkg: String,
        windowId: Int,
        composer: Rect,
        yPad: Int
    ): Boolean {
        var count = 0
        fun visit(node: AccessibilityNodeInfo, depth: Int): Boolean {
            if (++count > MAX_NODES || depth > MAX_DEPTH) return false
            for (i in node.childCount - 1 downTo 0) {
                if (count >= MAX_NODES) return false
                val child = node.getChild(i) ?: continue
                try {
                    if (child.isVisibleToUser && child.isClickable && child.isEnabled && !child.isEditable &&
                        child.packageName?.toString() == pkg && child.windowId == windowId) {
                        val b = Rect().also(child::getBoundsInScreen)
                        val id = child.viewIdResourceName.orEmpty()
                        val desc = child.contentDescription?.toString().orEmpty()
                        val txt = child.text?.toString().orEmpty()
                        if (isSendControl(pkg, id, desc, txt, b, composer, yPad)) return true
                    }
                    if (visit(child, depth + 1)) return true
                } finally { recycle(child) }
            }
            return false
        }
        return visit(root, 0)
    }

    fun read(): ChatScreen? {
        val root = service.rootInActiveWindow ?: return null
        try {
            val pkg = root.packageName?.toString() ?: return null
            if (pkg.isBlank() || pkg == service.packageName || pkg == "android" || pkg == "com.android.systemui") return null
            val rootBounds = Rect().also(root::getBoundsInScreen)
            if (rootBounds.isEmpty) return null
            val (all, stats) = snapshot(root)
            val (nodeCount, truncated) = stats
            if (all.any { it.password }) {
                LiveReplyDiagnostics.poll(
                    "password:$pkg",
                    "read=null reason=PASSWORD_FIELD pkg=$pkg nodes=$nodeCount trunc=$truncated"
                )
                return null
            }
            val whatsapp = pkg in LiveChatPolicy.whatsApp
            val strictEditors = if (!whatsapp) emptyList() else all.filter {
                it.editable && !it.password && it.id == pkg + ":id/entry"
            }
            val focusedEditors = all.filter { it.editable && !it.password && it.focused }
            val knownComposerEditors = all.filter {
                it.editable && !it.password && it.id.substringAfterLast('/').lowercase() in composerIds
            }
            val editor = strictEditors.singleOrNull()
                ?: focusedEditors.singleOrNull()
                ?: knownComposerEditors.singleOrNull()
                ?: run {
                    LiveReplyDiagnostics.poll(
                        "noEditor:$pkg:${strictEditors.size}:${focusedEditors.size}:${knownComposerEditors.size}",
                        "read=null reason=NO_UNIQUE_EDITOR pkg=$pkg strictEd=${strictEditors.size} focusedEd=${focusedEditors.size} knownEd=${knownComposerEditors.size} nodes=$nodeCount trunc=$truncated"
                    )
                    return null
                }
            if (!editor.enabled) {
                LiveReplyDiagnostics.poll(
                    "disabledEditor:$pkg",
                    "read=null reason=EDITOR_DISABLED pkg=$pkg id=${editor.id.substringAfterLast('/')}"
                )
                return null
            }
            val density = service.resources.displayMetrics.density
            val yPad = (16f * density).toInt()
            val strictHeader = all.filter {
                !it.editable && it.text.isNotBlank() &&
                    it.bounds.bottom <= rootBounds.top + 180 * density &&
                    it.bounds.bottom < editor.bounds.top &&
                    (it.id == pkg + ":id/conversation_contact_name" || (!whatsapp &&
                        it.id.substringAfterLast('/').lowercase() in headerIds))
            }.singleOrNull()
            val header = strictHeader ?: all.filter {
                !it.editable && it.text.isNotBlank() && it.text.length <= 120 &&
                    it.bounds.top >= rootBounds.top &&
                    it.bounds.bottom <= rootBounds.top + 140 * density &&
                    it.bounds.bottom < editor.bounds.top
            }.minByOrNull { it.bounds.top }
            val chatArea = Rect(rootBounds.left, header?.bounds?.bottom ?: rootBounds.top, rootBounds.right, editor.bounds.top)
            if (chatArea.height() < 70 * density || chatArea.width() < 100 * density) {
                LiveReplyDiagnostics.poll(
                    "smallChat:$pkg:${chatArea.height()}",
                    "read=null reason=SMALL_CHAT_AREA pkg=$pkg h=${chatArea.height()} w=${chatArea.width()}"
                )
                return null
            }

            val list = all.filter {
                (it.id == pkg + ":id/conversation_list" ||
                    it.klass.endsWith("ListView") || it.klass.endsWith("RecyclerView")) &&
                    it.bounds.height() >= chatArea.height() * 0.45 &&
                    Rect.intersects(it.bounds, chatArea)
            }.maxByOrNull { it.bounds.width().toLong() * it.bounds.height() }
            if (list != null) chatArea.intersect(list.bounds)
            if (chatArea.isEmpty) return null

            val editorStrict = if (whatsapp) {
                strictEditors.size == 1 && editor.id == pkg + ":id/entry"
            } else {
                (focusedEditors.size == 1 || knownComposerEditors.size == 1) &&
                    editor.id.substringAfterLast('/').lowercase() in composerIds
            }
            val rtl = service.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val visibleText = all.filter {
                !it.editable && !it.password && it.text.isNotBlank() &&
                    it.bounds.centerY() in chatArea.top..chatArea.bottom &&
                    it.bounds.centerX() in chatArea.left..chatArea.right
            }.sortedWith(compareBy<Item> { it.bounds.top }.thenBy { it.bounds.left })
            val messageNodes = if (whatsapp) visibleText.filter { it.id == pkg + ":id/message_text" }
                else visibleText.filter { it.id.substringAfterLast('/').lowercase() in messageIds }
            val lastMessageNode = messageNodes.lastOrNull()
            val lastDirDetail = lastMessageNode?.let {
                LiveChatPolicy.directionDebug(it.bounds.left, it.bounds.right, chatArea.left, chatArea.right)
            }.orEmpty()
            val lines = if (messageNodes.isNotEmpty()) {
                messageNodes.takeLast(16).map {
                    ChatLine(it.text, LiveChatPolicy.direction(
                        it.bounds.left, it.bounds.right, chatArea.left, chatArea.right
                    ))
                }
            } else {
                visibleText.filter { it.text.length >= 2 }.takeLast(16).map { ChatLine(it.text, Direction.UNKNOWN) }
            }
            val hasScrollToBottomBtn = all.any {
                it.clickable && it.enabled && !it.editable &&
                    it.bounds.centerY() in (chatArea.top + chatArea.height() / 2)..(editor.bounds.top + yPad) &&
                    LiveChatPolicy.isScrollToBottomControl(it.id, it.contentDesc.ifBlank { it.text })
            }
            val lastRowIndex = if (list == null) -1 else {
                all.filter {
                    it.rowIndex >= 0 &&
                        it.bounds.centerY() in chatArea.top..chatArea.bottom &&
                        it.bounds.centerX() in chatArea.left..chatArea.right
                }.maxOfOrNull { it.rowIndex } ?: -1
            }
            val lastMsgGapPx = lastMessageNode?.let { chatArea.bottom - it.bounds.bottom } ?: -1
            val maxBottomGapPx = (140f * density).toInt()
            val atBottom = LiveChatPolicy.isAtBottom(
                hasList = list != null,
                hasScrollDown = list?.scrollDown == true,
                hasScrollUp = list?.scrollUp == true,
                hasScrollForward = list?.scrollForward == true,
                hasScrollBackward = list?.scrollBackward == true,
                hasScrollToBottomControl = hasScrollToBottomBtn,
                rowCount = list?.rowCount ?: -1,
                lastVisibleRowIndex = lastRowIndex,
                lastMessageBottomGapPx = lastMsgGapPx,
                maxBottomGapPx = maxBottomGapPx
            )
            val hasEnabledSend = hasEnabledSendNear(all, pkg, editor.bounds, yPad)
            val emptyEditor = LiveChatPolicy.isEmptyEditorText(
                text = editor.text,
                isShowingHint = editor.hint,
                hintText = editor.hintText,
                hasEnabledSend = hasEnabledSend
            )
            val strictReason = when {
                strictHeader == null -> "noStrictHeader"
                list == null -> "noList"
                !editorStrict -> "editorNotStrict:${editor.id.substringAfterLast('/')}"
                rtl -> "rtl"
                messageNodes.isEmpty() -> "noMessageNodes"
                else -> "ok"
            }
            val meta = ChatScreenMeta(
                nodeCount = nodeCount,
                truncated = truncated,
                strictReason = strictReason,
                editorIdName = editor.id.substringAfterLast('/'),
                editorTextLen = editor.text.length,
                editorHint = editor.hint,
                editorHintTextLen = editor.hintText.length,
                editorHintMatches = editor.hintText.isNotBlank() && editor.text == editor.hintText,
                hasEnabledSend = hasEnabledSend,
                listIdName = list?.id?.substringAfterLast('/').orEmpty(),
                listClass = list?.klass?.substringAfterLast('.').orEmpty(),
                hasScrollDown = list?.scrollDown == true,
                hasScrollUp = list?.scrollUp == true,
                hasScrollFwd = list?.scrollForward == true,
                hasScrollBack = list?.scrollBackward == true,
                hasScrollToBottomBtn = hasScrollToBottomBtn,
                rowCount = list?.rowCount ?: -1,
                lastRowIndex = lastRowIndex,
                lastMsgGapDp = if (lastMsgGapPx >= 0) (lastMsgGapPx / density).toInt() else -1,
                visibleTextCount = visibleText.size,
                messageNodeCount = messageNodes.size,
                lastDirDetail = lastDirDetail
            )
            return ChatScreen(
                ChatTarget(pkg, root.windowId, header?.text.orEmpty(), editor.hash),
                rootBounds,
                chatArea,
                lines,
                emptyEditor,
                strictReason == "ok",
                atBottom,
                Rect(editor.bounds),
                meta
            )
        } finally { recycle(root) }
    }

    private fun findByHash(root: AccessibilityNodeInfo, targetHash: Int): AccessibilityNodeInfo? {
        var visited = 0
        fun search(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
            if (++visited > MAX_NODES || depth > MAX_DEPTH) return null
            if (node.hashCode() == targetHash && node.isEditable && !node.isPassword &&
                node.isVisibleToUser && node.isEnabled) {
                return node
            }
            for (i in node.childCount - 1 downTo 0) {
                if (visited >= MAX_NODES) break
                val child = node.getChild(i) ?: continue
                val hit = search(child, depth + 1)
                if (hit != null) {
                    if (hit !== child) recycle(child)
                    return hit
                }
                recycle(child)
            }
            return null
        }
        return search(root, 0)
    }

    private fun <T> withEditor(
        target: ChatTarget,
        op: String,
        block: (AccessibilityNodeInfo, AccessibilityNodeInfo) -> T
    ): T? {
        val root = service.rootInActiveWindow ?: run {
            LiveReplyDiagnostics.warn("EDITOR", "$op failed reason=rootNull")
            return null
        }
        try {
            val pkg = root.packageName?.toString()
            if (pkg != target.packageName || root.windowId != target.windowId) {
                LiveReplyDiagnostics.warn(
                    "EDITOR",
                    "$op failed reason=targetMismatch pkg=$pkg/${target.packageName} win=${root.windowId}/${target.windowId}"
                )
                return null
            }
            val exact = if (target.packageName in LiveChatPolicy.whatsApp) {
                root.findAccessibilityNodeInfosByViewId(target.packageName + ":id/entry")
            } else emptyList()
            val found = if (exact.isNotEmpty()) exact else listOfNotNull(root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT))
            try {
                val editor = found.singleOrNull {
                    it.hashCode() == target.editorId && it.isEditable && !it.isPassword && it.isVisibleToUser && it.isEnabled
                }
                if (editor != null) return block(root, editor)
                val fallback = findByHash(root, target.editorId)
                if (fallback != null) {
                    try {
                        return block(root, fallback)
                    } finally {
                        if (fallback !== root) recycle(fallback)
                    }
                }
                LiveReplyDiagnostics.warn(
                    "EDITOR",
                    "$op failed reason=editorNotFound exact=${exact.size} found=${found.size} targetHash=${target.editorId}"
                )
                return null
            } finally { found.filter { it !== root }.forEach(::recycle) }
        } finally { recycle(root) }
    }

    fun writeEmpty(target: ChatTarget, text: String): Boolean = withEditor(target, "writeEmpty") { root, editor ->
        if (!editor.refresh()) {
            LiveReplyDiagnostics.warn("WRITE", "failed reason=refreshFalse")
            false
        } else {
            val composerBounds = Rect().also(editor::getBoundsInScreen)
            val yPad = (16f * service.resources.displayMetrics.density).toInt()
            val hasSend = hasEnabledSendInTree(root, target.packageName, target.windowId, composerBounds, yPad)
            val hintText = if (Build.VERSION.SDK_INT >= 26) editor.hintText?.toString().orEmpty() else ""
            val currentText = editor.text?.toString().orEmpty()
            val isEmpty = LiveChatPolicy.isEmptyEditorText(
                text = currentText,
                isShowingHint = editor.isShowingHintText,
                hintText = hintText,
                hasEnabledSend = hasSend
            )
            if (!isEmpty) {
                LiveReplyDiagnostics.warn(
                    "WRITE",
                    "failed reason=editorNotEmpty len=${currentText.length} hint=${editor.isShowingHintText} hasSend=$hasSend"
                )
                false
            } else {
                val ok = editor.performAction(
                    AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                    }
                )
                LiveReplyDiagnostics.info("WRITE", "performSetText=$ok len=${text.length}")
                ok
            }
        }
    } ?: false

    fun editorMatches(target: ChatTarget, text: String): Boolean =
        withEditor(target, "editorMatches") { _, editor ->
            val refreshed = editor.refresh()
            val matches = refreshed && editor.text?.toString() == text
            if (!matches) {
                LiveReplyDiagnostics.warn(
                    "VERIFY",
                    "mismatch refreshed=$refreshed actualLen=${editor.text?.length ?: -1} expectedLen=${text.length}"
                )
            }
            matches
        } ?: false

    /** The only send operation: exactly one visible enabled send control in this same chat. */
    fun clickSend(target: ChatTarget, text: String, expectedMessageKey: String): Boolean {
        val fresh = read() ?: run {
            LiveReplyDiagnostics.warn("SEND", "aborted reason=freshReadNull")
            return false
        }
        if (fresh.target != target) {
            LiveReplyDiagnostics.warn("SEND", "aborted reason=targetMismatch")
            return false
        }
        if (fresh.messageKey != expectedMessageKey) {
            LiveReplyDiagnostics.warn("SEND", "aborted reason=messageKeyChanged")
            return false
        }
        if (!fresh.strictChat || !fresh.atBottom) {
            LiveReplyDiagnostics.warn("SEND", "aborted reason=unsafeState strict=${fresh.strictChat} reasonDetail=${fresh.meta.strictReason} atBottom=${fresh.atBottom}")
            return false
        }
        if (!editorMatches(target, text)) {
            LiveReplyDiagnostics.warn("SEND", "aborted reason=editorMismatch")
            return false
        }
        val root = service.rootInActiveWindow ?: return false
        val yPad = (16f * service.resources.displayMetrics.density).toInt()
        try {
            if (root.packageName?.toString() != target.packageName || root.windowId != target.windowId) {
                LiveReplyDiagnostics.warn("SEND", "aborted reason=rootMismatch")
                return false
            }
            val candidates = mutableListOf<AccessibilityNodeInfo>()
            var count = 0
            var capped = false
            fun matches(node: AccessibilityNodeInfo): Boolean {
                if (!node.isVisibleToUser || !node.isClickable || !node.isEnabled || node.isEditable ||
                    node.packageName?.toString() != target.packageName || node.windowId != target.windowId) return false
                val bounds = Rect().also(node::getBoundsInScreen)
                return isSendControl(
                    pkg = target.packageName,
                    id = node.viewIdResourceName.orEmpty(),
                    contentDesc = node.contentDescription?.toString().orEmpty(),
                    text = node.text?.toString().orEmpty(),
                    bounds = bounds,
                    composer = fresh.composer,
                    yPad = yPad
                )
            }
            fun visit(node: AccessibilityNodeInfo, depth: Int) {
                if (count >= MAX_NODES) { capped = true; return }
                if (depth > MAX_DEPTH) return
                count++
                // Reverse child order reaches the bottom composer row first.
                for (index in node.childCount - 1 downTo 0) {
                    if (count >= MAX_NODES) { capped = true; return }
                    val child = node.getChild(index) ?: continue
                    val keep = matches(child)
                    if (keep) candidates.add(child)
                    try { visit(child, depth + 1) } finally { if (!keep) recycle(child) }
                }
            }
            try {
                visit(root, 0)
                val send = candidates.singleOrNull() ?: run {
                    LiveReplyDiagnostics.warn("SEND", "aborted reason=candidates_${candidates.size} nodes=$count capped=$capped")
                    return false
                }
                if (capped || !send.refresh() || !matches(send)) {
                    LiveReplyDiagnostics.warn("SEND", "aborted reason=sendInvalidAfterRefresh capped=$capped")
                    return false
                }
                val latest = read() ?: return false
                if (latest.target != target || latest.messageKey != expectedMessageKey ||
                    !latest.strictChat || !latest.atBottom || !editorMatches(target, text)) {
                    LiveReplyDiagnostics.warn("SEND", "aborted reason=latestCheckFailed")
                    return false
                }
                val clicked = send.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                LiveReplyDiagnostics.info("SEND", "performClick=$clicked id=${send.viewIdResourceName.orEmpty().substringAfterLast('/')} nodes=$count")
                return clicked
            } finally { candidates.forEach(::recycle) }
        } finally { recycle(root) }
    }
}
