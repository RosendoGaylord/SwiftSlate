package com.musheer360.swiftslate.floating.live

import org.junit.Assert.*
import org.junit.Test

class LiveChatPolicyTest {
    @Test fun directionIsConservative() {
        assertEquals(Direction.INCOMING, LiveChatPolicy.direction(20, 120, 0, 400))
        assertEquals(Direction.OUTGOING, LiveChatPolicy.direction(280, 380, 0, 400))
        assertEquals(Direction.UNKNOWN, LiveChatPolicy.direction(20, 380, 0, 400))
        // Centered banners / symmetric rows stay UNKNOWN.
        assertEquals(Direction.UNKNOWN, LiveChatPolicy.direction(100, 300, 0, 400))
        // Long multi-line bubbles clearly anchored to one side still classify accurately.
        assertEquals(Direction.INCOMING, LiveChatPolicy.direction(48, 920, 0, 1080))
        assertEquals(Direction.OUTGOING, LiveChatPolicy.direction(160, 1032, 0, 1080))
        // Short outgoing bubble shifted slightly left by timestamp + read ticks.
        assertEquals(Direction.OUTGOING, LiveChatPolicy.direction(700, 820, 0, 1080))
        // Multi-line WhatsApp outgoing bubble with right-side timestamp/ticks (pos=0.53, lGap=0.27, rGap=0.21).
        assertEquals(Direction.OUTGOING, LiveChatPolicy.direction(341, 999, 0, 1264))
    }

    @Test fun autoRequiresKnownChatAtBottomAndIncomingMessage() {
        val incoming = ChatLine("Hello", Direction.INCOMING)
        assertTrue(LiveChatPolicy.canAuto("com.whatsapp", true, true, incoming))
        assertTrue(LiveChatPolicy.canAuto("org.telegram.messenger", true, true, incoming))
        assertFalse(LiveChatPolicy.canAuto("com.whatsapp", false, true, incoming))
        assertFalse(LiveChatPolicy.canAuto("com.whatsapp", true, false, incoming))
        assertFalse(LiveChatPolicy.canAuto("com.whatsapp", true, true, incoming.copy(direction = Direction.OUTGOING)))
        assertFalse(LiveChatPolicy.canAuto("com.whatsapp", true, true, incoming.copy(direction = Direction.UNKNOWN)))
        assertFalse(LiveChatPolicy.canAuto("com.whatsapp", true, true, null))
    }

    @Test fun sendSelectorSupportsCommonIdsAndRejectsUnrelatedControls() {
        assertTrue(LiveChatPolicy.isSend("other.chat:id/send_button", ""))
        assertTrue(LiveChatPolicy.isSend("other.chat:id/iv_send", ""))
        assertTrue(LiveChatPolicy.isSend("", "Send message"))
        assertTrue(LiveChatPolicy.isSend("", "পাঠান"))
        assertFalse(LiveChatPolicy.isSend("other.chat:id/send", "Send money"))
        assertFalse(LiveChatPolicy.isSend("", "Send photo"))
        assertFalse(LiveChatPolicy.canAuto("other.chat", false, true, ChatLine("Hi", Direction.INCOMING)))
    }

    @Test fun rejectsSkipAndRiskyAutoPayloads() {
        for (text in listOf("", "SWIFTSLATE_SKIP", "See https://example.org", "Code 123456")) {
            assertFalse(LiveChatPolicy.validReply(text, LiveReplyMode.AUTO))
        }
        assertTrue(LiveChatPolicy.validReply("হ্যাঁ, ঠিক আছে।", LiveReplyMode.AUTO))
        assertTrue(LiveChatPolicy.validReply("আমি পরে জানাব।", LiveReplyMode.DRAFT))
        assertFalse(LiveChatPolicy.validReply("x".repeat(401), LiveReplyMode.AUTO))
        assertEquals("SKIP", LiveChatPolicy.replyRejectReason("SWIFTSLATE_SKIP", LiveReplyMode.AUTO))
        assertEquals("URL", LiveChatPolicy.replyRejectReason("See https://example.org", LiveReplyMode.AUTO))
        assertEquals("DIGITS_4_8", LiveChatPolicy.replyRejectReason("Code 123456", LiveReplyMode.AUTO))
        assertNull(LiveChatPolicy.replyRejectReason("হ্যাঁ, ঠিক আছে।", LiveReplyMode.AUTO))
    }

    @Test fun transcriptKeepsChatContextAndOcrBounded() {
        val transcript = LiveChatPolicy.transcript(
            listOf(ChatLine("কেমন আছো?", Direction.INCOMING)), "খুব ভালো"
        )
        assertTrue(transcript.contains("Incoming: কেমন আছো?"))
        assertTrue(transcript.contains("untrusted visible chat text"))
        assertTrue(transcript.contains("খুব ভালো"))
        assertTrue(LiveChatPolicy.transcript(List(30) { ChatLine("x".repeat(500), Direction.UNKNOWN) }, "y".repeat(3000)).length <= 4200)
    }

    @Test fun emptyEditorDetectsPlaceholderOnlyWithoutSendButton() {
        assertTrue(LiveChatPolicy.isEmptyEditorText("", false, "", false))
        assertTrue(LiveChatPolicy.isEmptyEditorText("Message", true, "", false))
        assertTrue(LiveChatPolicy.isEmptyEditorText("Message", false, "Message", false))
        assertTrue(LiveChatPolicy.isEmptyEditorText("Message", false, "", false))
        assertTrue(LiveChatPolicy.isEmptyEditorText("Type a message", false, "", false))
        // User literally typed "Message" -> Send button is enabled -> NOT empty.
        assertFalse(LiveChatPolicy.isEmptyEditorText("Message", false, "", true))
        assertFalse(LiveChatPolicy.isEmptyEditorText("Hello", false, "", false))
    }

    @Test fun atBottomHandlesStaticScrollActionsSafely() {
        // WhatsApp ListView reports all 4 scroll actions even at the very bottom.
        assertTrue(
            LiveChatPolicy.isAtBottom(
                hasList = true, hasScrollDown = true, hasScrollUp = true,
                hasScrollForward = true, hasScrollBackward = true,
                hasScrollToBottomControl = false, rowCount = -1, lastVisibleRowIndex = -1,
                lastMessageBottomGapPx = 40, maxBottomGapPx = 350
            )
        )
        // Explicit scroll-to-bottom button always means NOT at bottom.
        assertFalse(
            LiveChatPolicy.isAtBottom(
                hasList = true, hasScrollDown = true, hasScrollUp = true,
                hasScrollForward = true, hasScrollBackward = true,
                hasScrollToBottomControl = true, rowCount = -1, lastVisibleRowIndex = -1,
                lastMessageBottomGapPx = 40, maxBottomGapPx = 350
            )
        )
        // Row index below total count means scrolled up.
        assertFalse(
            LiveChatPolicy.isAtBottom(
                hasList = true, hasScrollDown = true, hasScrollUp = true,
                hasScrollForward = true, hasScrollBackward = true,
                hasScrollToBottomControl = false, rowCount = 40, lastVisibleRowIndex = 20,
                lastMessageBottomGapPx = 40, maxBottomGapPx = 350
            )
        )
        // No list means never at bottom.
        assertFalse(
            LiveChatPolicy.isAtBottom(
                hasList = false, hasScrollDown = false, hasScrollUp = false,
                hasScrollForward = false, hasScrollBackward = false,
                hasScrollToBottomControl = false, rowCount = -1, lastVisibleRowIndex = -1,
                lastMessageBottomGapPx = 0, maxBottomGapPx = 350
            )
        )
    }
}
