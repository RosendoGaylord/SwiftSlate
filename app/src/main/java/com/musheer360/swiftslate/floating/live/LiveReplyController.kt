package com.musheer360.swiftslate.floating.live

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.os.SystemClock
import com.musheer360.swiftslate.service.CommandOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * User-started, foreground, single-conversation sessions. All state belongs to this controller;
 * the existing command runner is reused only to generate text. Screenshot and chat data stay
 * ephemeral. No accessibility nodes survive a suspension.
 */
internal class LiveReplyController(
    private val service: AccessibilityService,
    private val scope: CoroutineScope,
    private val generate: suspend (String, String) -> CommandOutcome,
    private val busy: () -> Boolean,
    private val acquireInput: () -> Boolean,
    private val releaseInput: () -> Unit,
    private val safeOutput: (String) -> Boolean,
    private val showMode: (LiveReplyMode?) -> Unit,
    private val working: (Boolean, Boolean) -> Unit,
    private val notify: (String) -> Unit
) {
    private val screen = LiveChatScreen(service)
    private val ocr = ScreenOcr(service)
    private var epoch = 0L
    private var job: Job? = null
    private var activeTarget: ChatTarget? = null
    private var windowCheck: Job? = null

    // IME transitions can briefly remove the focused input from the accessibility tree.
    // Only retry a missing snapshot. A positively identified different target never qualifies.
    private suspend fun settledScreen(): ChatScreen? {
        repeat(4) {
            val snapshot = runCatching { screen.read() }.getOrNull()
            if (snapshot != null) return snapshot
            delay(120)
        }
        return screen.read()
    }

    fun start(mode: LiveReplyMode) {
        stop()
        val token = ++epoch
        showMode(mode)
        job = scope.launch(Dispatchers.Main) {
            try {
                delay(350) // let the non-focusable robot menu detach
                val first = settledScreen()
                if (first == null) {
                    notify("Open a supported chat and its message field first.")
                    return@launch
                }
                if (mode == LiveReplyMode.AUTO && !first.strictChat) {
                    notify("Auto send requires a verified WhatsApp conversation. Use Draft Reply here.")
                    return@launch
                }
                val target = first.target
                activeTarget = target
                val deadline = SystemClock.elapsedRealtime() + LiveChatPolicy.SESSION_MS
                val seen = LinkedHashSet<String>()
                var previousKey: String? = null
                var lastSent = 0L
                var sentCount = 0
                // Non-WhatsApp / unclassified drafts are one-shot to avoid replying to one's own text.
                val oneShot = mode == LiveReplyMode.DRAFT && !first.strictChat
                while (isActive && token == epoch && SystemClock.elapsedRealtime() < deadline) {
                    if (service.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) break
                    val current = settledScreen() ?: run {
                        notify("Live Reply stopped: reopen the chat and start again.")
                        return@launch
                    }
                    if (current.target != target) {
                        notify("Live Reply stopped: conversation changed.")
                        break
                    }
                    val last = current.lines.lastOrNull()
                    val autoEligible = LiveChatPolicy.canAuto(
                        target.packageName, current.strictChat, current.atBottom, last
                    )
                    val draftEligible = mode == LiveReplyMode.DRAFT &&
                        (oneShot || (last?.direction != Direction.OUTGOING && current.atBottom))
                    if (busy() || !current.emptyEditor || !(autoEligible || draftEligible) ||
                        (mode == LiveReplyMode.AUTO && SystemClock.elapsedRealtime() - lastSent < LiveChatPolicy.SEND_COOLDOWN_MS)) {
                        previousKey = null
                        delay(1500)
                        continue
                    }
                    // Two stable reads avoid treating layout changes or partial loading as a new message.
                    if (previousKey != current.messageKey) {
                        previousKey = current.messageKey
                        delay(1400)
                        continue
                    }
                    val key = current.messageKey
                    if (key.isNotBlank() && key in seen) {
                        delay(1800)
                        continue
                    }

                    working(true, false)
                    // Captured only while a mode is active and the same conversation remains foreground.
                    val ocrText = withTimeoutOrNull(6_000) { ocr.read(current) }.orEmpty()
                    ensureActive()
                    val afterOcr = settledScreen()
                    if (afterOcr == null || afterOcr.target != target || afterOcr.messageKey != key || !afterOcr.emptyEditor) {
                        working(false, false)
                        previousKey = null
                        delay(1000)
                        continue
                    }
                    val context = LiveChatPolicy.transcript(current.lines, ocrText)
                    if (context.isBlank()) {
                        working(false, false)
                        if (mode == LiveReplyMode.DRAFT) { notify("No readable chat text."); break }
                        delay(1800)
                        continue
                    }
                    // Use the existing provider; do not log the transcript, screenshots, or response.
                    if (key.isNotBlank()) seen.add(key)
                    val outcome = withContext(Dispatchers.IO) {
                        withTimeoutOrNull(75_000) { generate(LiveChatPolicy.PROMPT, context) }
                    }
                    ensureActive()
                    val reply = (outcome as? CommandOutcome.Success)?.text?.trim().orEmpty()
                    if (outcome !is CommandOutcome.Success) {
                        working(false, false)
                        notify("Live Reply could not generate an answer. Check your AI provider.")
                        break
                    }
                    if (!LiveChatPolicy.validReply(reply, mode) || !safeOutput(reply)) {
                        working(false, false)
                        if (mode == LiveReplyMode.DRAFT && (oneShot || key.isBlank())) {
                            notify("No suitable reply was generated.")
                            break
                        }
                        delay(1800)
                        continue
                    }

                    val fresh = settledScreen()
                    if (fresh == null || fresh.target != target || fresh.messageKey != key || !fresh.emptyEditor ||
                        busy() || (mode == LiveReplyMode.AUTO && !LiveChatPolicy.canAuto(
                            target.packageName, fresh.strictChat, fresh.atBottom, fresh.lines.lastOrNull()
                        ))) {
                        working(false, false)
                        notify("Chat changed while generating; reply not inserted.")
                        break
                    }
                    // OCR-only draft: recheck the visible pixels before writing; never auto-send it.
                    if (current.lines.isEmpty()) {
                        val verifyOcr = withTimeoutOrNull(6_000) { ocr.read(fresh) }.orEmpty()
                        if (verifyOcr.isBlank() || verifyOcr != ocrText) {
                            working(false, false)
                            notify("Screen changed; draft not inserted.")
                            break
                        }
                    }
                    ensureActive()
                    val beforeWrite = settledScreen()
                    if (beforeWrite == null || beforeWrite.target != target || beforeWrite.messageKey != key ||
                        !beforeWrite.emptyEditor || !acquireInput()) {
                        working(false, false)
                        break
                    }
                    var delivered = false
                    try {
                        if (!screen.writeEmpty(target, reply)) {
                            notify("Chat field rejected the reply.")
                            break
                        }
                        delay(250)
                        if (!screen.editorMatches(target, reply)) {
                            notify("Could not verify the reply in the chat field.")
                            break
                        }
                        if (mode == LiveReplyMode.AUTO) {
                            // No send in Draft mode, on uncertain selectors, on a switched chat,
                            // or if the user edited the generated reply. Never retries a click.
                            ensureActive()
                            if (!screen.clickSend(target, reply, key)) {
                                notify("Could not safely send. Reply left as a draft.")
                                break
                            }
                            delay(450)
                            val sentScreen = screen.read()
                            if (sentScreen == null || sentScreen.target != target || !sentScreen.emptyEditor) {
                                notify("Send could not be confirmed. Check the chat; no retry.")
                                break
                            }
                            sentCount++
                            lastSent = SystemClock.elapsedRealtime()
                        }
                        delivered = true
                    } finally {
                        releaseInput()
                        working(false, delivered)
                    }
                    if (mode == LiveReplyMode.DRAFT) {
                        notify("Draft ready. Review it and press Send.")
                        if (oneShot || last?.direction == Direction.UNKNOWN || key.isBlank()) break
                    } else if (sentCount >= LiveChatPolicy.MAX_AUTO_SENDS) {
                        notify("Auto Reply session limit reached.")
                        break
                    }
                    previousKey = null
                    delay(1800)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notify("Live Reply stopped because the chat no longer could be read safely.")
            } finally {
                if (epoch == token) {
                    windowCheck?.cancel()
                    windowCheck = null
                    job = null
                    activeTarget = null
                    working(false, false)
                    showMode(null)
                }
            }
        }
    }

    fun onWindowChanged(packageName: String?) {
        val target = activeTarget ?: return
        if (packageName == null || packageName == service.packageName) return
        // An event's package can belong to a keyboard or a toast. Use the actual
        // foreground chat instead. Never adopt a new chat, even within WhatsApp.
        val snapshot = runCatching { screen.read() }.getOrNull()
        if (snapshot != null) {
            windowCheck?.cancel()
            windowCheck = null
            if (snapshot.target != target) {
                stop()
                notify("Live Reply stopped: conversation changed.")
            }
            return
        }
        if (windowCheck?.isActive == true) return
        val token = epoch
        windowCheck = scope.launch(Dispatchers.Main) {
            val restored = try {
                settledScreen()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { null }
            if (token == epoch && activeTarget == target && restored?.target != target) {
                windowCheck = null
                stop()
                notify("Live Reply stopped: chat no longer visible.")
            }
        }
    }

    fun stop() {
        epoch++
        windowCheck?.cancel()
        windowCheck = null
        job?.cancel()
        job = null
        activeTarget = null
        working(false, false)
        showMode(null)
    }
}
