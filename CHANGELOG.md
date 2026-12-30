# Changelog — `feature/floating-agent`

## Unreleased (post Build #9)

### Improved (from OnePlus 12R Build #9 physical-device Auto Reply log)
- **Outgoing bubble classification**: Added `position >= 0.52 && rightGap < 0.24 && leftGap >= rightGap + 0.05` so multi-line outgoing bubbles with timestamp/read-tick padding (`pos=0.53, lGap=0.27, rGap=0.21`) are classified as `OUTGOING` instead of `UNKNOWN`.
- **Resilient AUTO mode on transient AI failures**: Retry transient `CommandOutcome.Failure` / timeout up to 3 consecutive attempts with a 4s backoff instead of terminating the session on a single network/rate-limit blip. Still stops immediately on `Unavailable` (e.g. missing API key) and `Refusal`.
- **Readable diagnostic labels**: Replaced R8-obfuscated `javaClass.simpleName` with explicit outcome labels (`Refusal`, `Unavailable`, `Failure`, `Timeout`) plus exact `replyRejectReason` (`SKIP`, `BLANK`, `TOO_LONG`, `AUTO_TOO_LONG`, `URL`, `CODE_FENCE`, `DIGITS_4_8`, `COMMAND_TRIGGER`).

## Build #9 (`caefb85`) — CI passed & Device-verified (WhatsApp AUTO sent 5/5 confirmed replies)

### Fixed (verified from OnePlus 12R Build #8 diagnostic log)
- **Root cause #1 — False non-empty composer (`empty=false(len=7,hint=false)`)**:
  - On WhatsApp/Android 16, an empty composer exposes the placeholder `"Message"` as `node.text` with `isShowingHintText = false`. Previously this caused AUTO mode to idle forever in Build #7 and refuse to start in Build #8 (and would also have broken send confirmation).
  - Added generic `LiveChatPolicy.isEmptyEditorText(...)` checking `isBlank()`, `isShowingHintText`, `hintText == text` (API 26+), and known localized composer placeholders **only when no enabled Send control exists** beside the composer (so a user literally typing `"Message"` is never overwritten).
  - Applied the same check inside `writeEmpty()` right before `ACTION_SET_TEXT`.
- **Root cause #2 — Static scroll flags (`scroll=D:true,U:true,F:true,B:true` at bottom)**:
  - WhatsApp's `ListView:list` keeps all four scroll actions enabled even when already at the latest message, causing `atBottom=false`.
  - Added generic `LiveChatPolicy.isAtBottom(...)` combining explicit scroll-to-bottom controls, `collectionInfo.rowCount` / `collectionItemInfo.rowIndex`, directional scroll actions, and bottom viewport gap for static-action lists.
- **Diagnostics**: Added `hLen`, `hMatch`, `send`, `btn`, `row/rowCount`, and `gapDp` metadata fields to the `START` snapshot log.
- **Unit tests**: Added tests for placeholder-vs-draft detection and static-scroll-action `atBottom` checks.

## Build #8 (`16c2932`) — CI passed (Preview APK, Unit Tests, Lint)

### Fixed
- **Lint (`RememberReturnType`)**: Replaced `remember(ctx) { PetPacks.init(ctx); PetStore.init(ctx); Unit }` with `LaunchedEffect(ctx)` in `PetsDialog.kt`.
- **Lint (`ByteOrderMark`)**: Replaced literal UTF-8 BOM characters with `\uFEFF` escapes in `PackImport.kt` and `PackManifest.kt`.
- **Live Reply idle root causes (cross-app)**:
  - Raised accessibility snapshot and send-search limits from `650` nodes / depth `25` to `1500` nodes / depth `35` so active chats do not truncate latest messages or composer fields.
  - Fixed `direction()` in `LiveChatPolicy.kt` so long multi-line incoming/outgoing bubbles anchored strongly to one edge are no longer misclassified as `UNKNOWN`; kept centered/full-width banners as `UNKNOWN`.
  - Fixed `atBottom` detection to prefer explicit `ACTION_SCROLL_DOWN` when directional scroll actions are exposed (supporting `reverseLayout = true` chat lists in Telegram/Messenger/Instagram/etc.).
  - Used center-point containment for visible chat text so 1–2 px clipping at chat bounds does not drop the latest bubble.
  - Increased strict header top bound from `140dp` to `180dp` for Android 15/16 edge-to-edge cutouts and expanded generic cross-app header/composer/message/send IDs without weakening safety checks.
  - Added non-empty composer check on `start()` so AUTO mode notifies the user instead of idling silently.
  - Added bounded fallback lookup by `target.editorId` in `withEditor()` (same package, window, visibility, enabled, non-password invariants) and reverse-order traversal with `16dp` vertical tolerance in `clickSend()`.
  - Handled transient `null` screen reads right after clicking Send before declaring send unconfirmed (never retries clicking Send).
- **Diagnostics & Observability**:
  - Added `LiveReplyDiagnostics` privacy-safe ring buffer logging metadata only (stage names, flags, counts, timings, view IDs, direction ratios — never chat text, contact names, OCR content, or replies).
  - Instrumented every stage in `LiveReplyController`, `LiveChatScreen`, and `ScreenOcr`, plus throttled `POLL` skip diagnostics.
  - Moved `Log` stripping rules to `proguard-release.pro` so `preview` builds retain `adb logcat -s LiveReply` output while `release` builds continue stripping logs.
- **Floating Pet Menu**:
  - Added **Wave** pet interaction, **Customize pet** shortcut (opens Settings → Pets), and **Diagnostics** viewer with Copy/Clear buttons.
  - Added **Live Reply diagnostics** card with Refresh/Copy/Clear inside `PetsDialog`.
  - Expanded floating speech bubble from 1 to 2 lines.
