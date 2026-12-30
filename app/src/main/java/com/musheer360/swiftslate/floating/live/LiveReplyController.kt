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

    private fun describeTargetDiff(expected: ChatTarget, actual: ChatTarget): String = buildString {
        if (expected.packageName != actual.packageName) append("pkg:${expected.packageName}->${actual.packageName} ")
        if (expected.windowId != actual.windowId) append("win:${expected.windowId}->${actual.windowId} ")
        if (expected.header != actual.header) append("headerChanged ")
        if (expected.editorId != actual.editorId) append("editor:${expected.editorId}->${actual.editorId}")
    }.trim()

    fun start(mode: LiveReplyMode) {
        stop()
        val token = ++epoch
        LiveReplyDiagnostics.resetPollThrottle()
        LiveReplyDiagnostics.info("START", "requested mode=${mode.name}")
        showMode(mode)
        job = scope.launch(Dispatchers.Main) {
            try {
                delay(350) // let the non-focusable robot menu detach
                val first = settledScreen()
                if (first == null) {
                    LiveReplyDiagnostics.warn("START", "failed reason=firstScreenNull")
                    notify("Focus an empty message field with visible conversation text first.")
                    return@launch
                }
                val firstMeta = first.meta
                LiveReplyDiagnostics.info(
                    "START",
                    "snapshot pkg=${first.target.packageName} win=${first.target.windowId} strict=${first.strictChat}(${firstMeta.strictReason}) atBottom=${first.atBottom}(btn=${firstMeta.hasScrollToBottomBtn},row=${firstMeta.lastRowIndex}/${firstMeta.rowCount},gapDp=${firstMeta.lastMsgGapDp}) empty=${first.emptyEditor}(len=${firstMeta.editorTextLen},hint=${firstMeta.editorHint},hLen=${firstMeta.editorHintTextLen},hMatch=${firstMeta.editorHintMatches},send=${firstMeta.hasEnabledSend}) ed=${firstMeta.editorIdName} list=${firstMeta.listClass}:${firstMeta.listIdName} scroll=D:${firstMeta.hasScrollDown},U:${firstMeta.hasScrollUp},F:${firstMeta.hasScrollFwd},B:${firstMeta.hasScrollBack} lines=${first.lines.size}(msg=${firstMeta.messageNodeCount},vis=${firstMeta.visibleTextCount}) last=${first.lines.lastOrNull()?.direction} ${firstMeta.lastDirDetail} nodes=${firstMeta.nodeCount} trunc=${firstMeta.truncated}"
                )
                if (mode == LiveReplyMode.AUTO && !first.strictChat) {
                    LiveReplyDiagnostics.warn("START", "failed reason=notStrictChat(${firstMeta.strictReason})")
                    notify("Could not verify the chat and message list. Try Draft Reply.")
                    return@launch
                }
                if (!first.emptyEditor) {
                    LiveReplyDiagnostics.warn("START", "failed reason=editorNotEmpty len=${firstMeta.editorTextLen} hint=${firstMeta.editorHint}")
                    notify("Clear the message field first, then start Live Reply.")
                    return@launch
                }
                val target = first.target
                activeTarget = target
                val deadline = SystemClock.elapsedRealtime() + LiveChatPolicy.SESSION_MS
                val seen = LinkedHashSet<String>()
                var previousKey: String? = null
                var lastSent = 0L
                var sentCount = 0
                var consecutiveFailures = 0
                // Unclassified drafts are one-shot to avoid replying to one's own text.
                val oneShot = mode == LiveReplyMode.DRAFT && !first.strictChat
                while (isActive && token == epoch && SystemClock.elapsedRealtime() < deadline) {
                    if (service.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) {
                        LiveReplyDiagnostics.info("STOP", "reason=keyguardLocked")
                        break
                    }
                    val current = settledScreen() ?: run {
                        LiveReplyDiagnostics.warn("STOP", "reason=currentScreenNull")
                        notify("Live Reply stopped: reopen the chat and start again.")
                        return@launch
                    }
                    if (current.target != target) {
                        LiveReplyDiagnostics.warn("STOP", "reason=targetChanged ${describeTargetDiff(target, current.target)}")
                        notify("Live Reply stopped: conversation changed.")
                        break
                    }
                    val last = current.lines.lastOrNull()
                    val m = current.meta
                    val autoEligible = LiveChatPolicy.canAuto(
                        target.packageName, current.strictChat, current.atBottom, last
                    )
                    val draftEligible = mode == LiveReplyMode.DRAFT &&
                        (oneShot || (last?.direction != Direction.OUTGOING && current.atBottom))
                    val inCooldown = mode == LiveReplyMode.AUTO && lastSent > 0L &&
                        SystemClock.elapsedRealtime() - lastSent < LiveChatPolicy.SEND_COOLDOWN_MS
                    if (busy() || !current.emptyEditor || !(autoEligible || draftEligible) || inCooldown) {
                        val reason = when {
                            busy() -> "BUSY"
                            !current.emptyEditor -> "EDITOR_NOT_EMPTY(len=${m.editorTextLen},hint=${m.editorHint})"
                            inCooldown -> "COOLDOWN"
                            !current.strictChat && mode == LiveReplyMode.AUTO -> "NOT_STRICT(${m.strictReason})"
                            !current.atBottom -> "NOT_AT_BOTTOM(D=${m.hasScrollDown},U=${m.hasScrollUp},F=${m.hasScrollFwd},B=${m.hasScrollBack})"
                            last == null -> "NO_MESSAGES(msg=${m.messageNodeCount},vis=${m.visibleTextCount},trunc=${m.truncated})"
                            last.direction != Direction.INCOMING -> "LAST_${last.direction}(${m.lastDirDetail})"
                            else -> "NOT_ELIGIBLE"
                        }
                        LiveReplyDiagnostics.poll(
                            "$reason:${current.lines.size}:${m.messageNodeCount}",
                            "skip=$reason lines=${current.lines.size} msg=${m.messageNodeCount} nodes=${m.nodeCount} trunc=${m.truncated} last=${last?.direction} ${m.lastDirDetail}"
                        )
                        previousKey = null
                        delay(1500)
                        continue
                    }
                    // Two stable reads avoid treating layout changes or partial loading as a new message.
                    if (previousKey != current.messageKey) {
                        previousKey = current.messageKey
                        LiveReplyDiagnostics.info(
                            "STABLE",
                            "awaitingConfirm mode=${mode.name} lines=${current.lines.size} last=${last?.direction} keyLen=${current.messageKey.length} ${m.lastDirDetail}"
                        )
                        delay(1400)
                        continue
                    }
                    val key = current.messageKey
                    if (key.isNotBlank() && key in seen) {
                        LiveReplyDiagnostics.poll(
                            "SEEN:${key.hashCode()}",
                            "skip=ALREADY_SEEN lines=${current.lines.size} last=${last?.direction} seenCount=${seen.size}"
                        )
                        delay(1800)
                        continue
                    }

                    LiveReplyDiagnostics.resetPollThrottle()
                    LiveReplyDiagnostics.info("PIPELINE", "trigger mode=${mode.name} lines=${current.lines.size} last=${last?.direction} ${m.lastDirDetail}")
                    working(true, false)
                    // Captured only while a mode is active and the same conversation remains foreground.
                    val ocrText = withTimeoutOrNull(6_000) { ocr.read(current) }.orEmpty()
                    ensureActive()
                    val afterOcr = settledScreen()
                    if (afterOcr == null || afterOcr.target != target || afterOcr.messageKey != key || !afterOcr.emptyEditor) {
                        val diff = when {
                            afterOcr == null -> "afterOcrNull"
                            afterOcr.target != target -> "target:${describeTargetDiff(target, afterOcr.target)}"
                            afterOcr.messageKey != key -> "messageKeyChanged"
                            else -> "editorNotEmpty"
                        }
                        LiveReplyDiagnostics.warn("AFTER_OCR", "aborted reason=$diff")
                        working(false, false)
                        previousKey = null
                        delay(1000)
                        continue
                    }
                    val context = LiveChatPolicy.transcript(current.lines, ocrText)
                    if (context.isBlank()) {
                        LiveReplyDiagnostics.warn("CONTEXT", "empty ocrChars=${ocrText.length} lines=${current.lines.size}")
                        working(false, false)
                        if (mode == LiveReplyMode.DRAFT) { notify("No readable chat text."); break }
                        delay(1800)
                        continue
                    }
                    LiveReplyDiagnostics.info("CONTEXT", "ready chars=${context.length} lines=${current.lines.size} ocrChars=${ocrText.length}")
                    // Use the existing provider; do not log the transcript, screenshots, or response.
                    if (key.isNotBlank()) seen.add(key)
                    val aiStart = SystemClock.elapsedRealtime()
                    val outcome = withContext(Dispatchers.IO) {
                        withTimeoutOrNull(75_000) { generate(LiveChatPolicy.PROMPT, context) }
                    }
                    val aiMs = SystemClock.elapsedRealtime() - aiStart
                    ensureActive()
                    val reply = (outcome as? CommandOutcome.Success)?.text?.trim().orEmpty()
                    if (outcome !is CommandOutcome.Success) {
                        val kind = when (outcome) {
                            is CommandOutcome.Refusal -> "Refusal"
                            is CommandOutcome.Unavailable -> "Unavailable"
                            is CommandOutcome.Failure -> "Failure"
                            null -> "Timeout"
                        }
                        val transient = outcome == null || outcome is CommandOutcome.Failure
                        val canRetry = mode == LiveReplyMode.AUTO && transient && consecutiveFailures < 2
                        consecutiveFailures++
                        val errHint = when (outcome) {
                            is CommandOutcome.Failure -> outcome.message.take(60)
                            is CommandOutcome.Unavailable -> outcome.message.take(60)
                            else -> ""
                        }
                        LiveReplyDiagnostics.warn(
                            "AI",
                            "failed outcome=$kind ms=$aiMs retry=$canRetry failCount=$consecutiveFailures${if (errHint.isNotBlank()) " msg=$errHint" else ""}"
                        )
                        working(false, false)
                        if (canRetry) {
                            if (key.isNotBlank()) seen.remove(key)
                            previousKey = null
                            delay(4_000)
                            continue
                        }
                        notify(
                            if (outcome is CommandOutcome.Unavailable) outcome.message
                            else "Live Reply could not generate an answer. Check your AI provider."
                        )
                        break
                    }
                    consecutiveFailures = 0
                    val rejectReason = LiveChatPolicy.replyRejectReason(reply, mode)
                    val policyOk = rejectReason == null
                    val safeOk = policyOk && safeOutput(reply)
                    val finalReject = rejectReason ?: if (!safeOk) "COMMAND_TRIGGER" else "ok"
                    LiveReplyDiagnostics.info("AI", "outcome=Success len=${reply.length} ms=$aiMs policy=$finalReject")
                    if (!policyOk || !safeOk) {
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
                        val why = when {
                            fresh == null -> "freshNull"
                            fresh.target != target -> "target:${describeTargetDiff(target, fresh.target)}"
                            fresh.messageKey != key -> "messageKeyChanged"
                            !fresh.emptyEditor -> "editorNotEmpty"
                            busy() -> "busy"
                            else -> "canAutoFalse(strict=${fresh.strictChat},atBottom=${fresh.atBottom},last=${fresh.lines.lastOrNull()?.direction})"
                        }
                        LiveReplyDiagnostics.warn("FRESH_CHECK", "aborted reason=$why")
                        working(false, false)
                        notify("Chat changed while generating; reply not inserted.")
                        break
                    }
                    // OCR-only draft: recheck the visible pixels before writing; never auto-send it.
                    if (current.lines.isEmpty()) {
                        val verifyOcr = withTimeoutOrNull(6_000) { ocr.read(fresh) }.orEmpty()
                        if (verifyOcr.isBlank() || verifyOcr != ocrText) {
                            LiveReplyDiagnostics.warn("OCR_RECHECK", "changed ocrBlank=${verifyOcr.isBlank()}")
                            working(false, false)
                            notify("Screen changed; draft not inserted.")
                            break
                        }
                    }
                    ensureActive()
                    val beforeWrite = settledScreen()
                    if (beforeWrite == null || beforeWrite.target != target || beforeWrite.messageKey != key ||
                        !beforeWrite.emptyEditor || !acquireInput()) {
                        LiveReplyDiagnostics.warn(
                            "WRITE",
                            "preCheckFailed null=${beforeWrite == null} sameTarget=${beforeWrite?.target == target} sameKey=${beforeWrite?.messageKey == key} empty=${beforeWrite?.emptyEditor}"
                        )
                        working(false, false)
                        break
                    }
                    var delivered = false
                    try {
                        if (!screen.writeEmpty(target, reply)) {
                            LiveReplyDiagnostics.warn("WRITE", "rejectedByField")
                            notify("Chat field rejected the reply.")
                            break
                        }
                        delay(250)
                        if (!screen.editorMatches(target, reply)) {
                            LiveReplyDiagnostics.warn("VERIFY", "editorTextDidNotMatch")
                            notify("Could not verify the reply in the chat field.")
                            break
                        }
                        LiveReplyDiagnostics.info("VERIFY", "ok=true mode=${mode.name}")
                        if (mode == LiveReplyMode.AUTO) {
                            // No send in Draft mode, on uncertain selectors, on a switched chat,
                            // or if the user edited the generated reply. Never retries a click.
                            ensureActive()
                            if (!screen.clickSend(target, reply, key)) {
                                LiveReplyDiagnostics.warn("SEND", "clickSendReturnedFalse")
                                notify("Could not safely send. Reply left as a draft.")
                                break
                            }
                            delay(450)
                            val sentScreen = screen.read() ?: run {
                                delay(250)
                                settledScreen()
                            }
                            if (sentScreen == null || sentScreen.target != target || !sentScreen.emptyEditor) {
                                LiveReplyDiagnostics.warn(
                                    "SEND_CONFIRM",
                                    "failed null=${sentScreen == null} sameTarget=${sentScreen?.target == target} empty=${sentScreen?.emptyEditor}"
                                )
                                notify("Send could not be confirmed. Check the chat; no retry.")
                                break
                            }
                            sentCount++
                            lastSent = SystemClock.elapsedRealtime()
                            LiveReplyDiagnostics.info("SEND_CONFIRM", "ok=true sentCount=$sentCount")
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
                        LiveReplyDiagnostics.info("STOP", "reason=maxAutoSends")
                        notify("Auto Reply session limit reached.")
                        break
                    }
                    previousKey = null
                    delay(1800)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                LiveReplyDiagnostics.warn("ERROR", "exception=${e.javaClass.simpleName}")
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
                LiveReplyDiagnostics.warn("WINDOW", "changed eventPkg=$packageName ${describeTargetDiff(target, snapshot.target)}")
                stop()
                notify("Live Reply stopped: conversation changed.")
            }
            return
        }
        if (windowCheck?.isActive == true) return
        LiveReplyDiagnostics.info("WINDOW", "transientNull eventPkg=$packageName checking=true")
        val token = epoch
        windowCheck = scope.launch(Dispatchers.Main) {
            val restored = try {
                settledScreen()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { null }
            if (token == epoch && activeTarget == target && restored?.target != target) {
                LiveReplyDiagnostics.warn(
                    "WINDOW",
                    "stoppedAfterWait restoredNull=${restored == null} ${restored?.let { describeTargetDiff(target, it.target) }.orEmpty()}"
                )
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
