# Floating Agent (experimental)

This branch adds only the floating companion to SwiftSlate. With its accessibility service enabled, type `?agent` (or your configured prefix plus `agent`) at the end of an editable field. SwiftSlate removes the trigger and preserves the preceding draft verbatim; it opens/closes a small accessibility overlay. Password fields remain excluded. The robot can be dragged, tapped, double-tapped, or held to close. Screen off, service interruption and shutdown close the overlay. The default uses AntiGem's balanced idle/rest simulation, with wandering disabled. Existing text AI commands can animate a visible robot when processing and celebrate successful results; the robot itself sends no text, performs no external actions, and does not call an AI.

Initial scope: one robot, local speech bubbles, animation, drag and idle/sleep. No AntiGem agent, authentication, gallery, pack store, separate overlay permission, or settings panel is imported. A field must implement Android ACTION_SET_TEXT to use the trigger. The feature does not use the clipboard or auto-send messages. Test on WhatsApp, Telegram and a browser input field; device-dependent accessibility behavior must be verified. Rotation recreates the overlay at its default location.

## Source and licensing

The rendering and simulation files `PetSim.kt`, `PetArt.kt`, `PetBeep.kt` come from [AntiGem's pet-engine](https://github.com/antigem/antigem/tree/c022d149331986ab2e49b93aa700236b2270d29e/pet-engine/src/main/java/ai/antigem/ui/components/pet), commit `c022d149331986ab2e49b93aa700236b2270d29e`. The original GPL-3.0 license applies: their package names were adapted and an optional stop-celebration control was added, and SwiftSlate provides a new independent window/gesture controller and local dialogue adapter. AntiGem's copyright remains with its original contributors.

This experimental combined branch is distributed under GPL-3.0 (see LICENSE). Original SwiftSlate source retains its MIT terms and copyright notice, copied verbatim in LICENSE-SwiftSlate-MIT. The existing master branch is unchanged. Source for this combined work is available in this branch. Do not distribute binary builds without satisfying the GPL-3.0 and original MIT obligations.


## Live Chat & Reply (experimental)

Tap the robot to open its action panel. Draft Reply writes a reply into an empty composer for the user to review/send; Auto Reply explicitly asks for confirmation and can send only in a recognized WhatsApp/WhatsApp Business conversation (exact chat header, composer and Send resource, known list at the bottom, confidently incoming last bubble). Generic draft adapters for Telegram, Signal, Messenger, and Google Messages are one-shot/best-effort. Other apps and unclear selectors are not auto-send supported. An ambiguous or failed send leaves the draft untouched; never retries a click. The session stops on close, lock, a detected conversation change, or after 10 minutes/10 auto sends; it never monitors background notifications. No existing text trigger is removed.

Local OCR via Tesseract4Android 4.9.0 (Apache-2.0) uses Android accessibility screenshots (Android 11+; Android 14+ uses a window-only capture), cropped to the conversation body. The pinned Tesseract tessdata_fast English, Bengali and Hindi models (Apache-2.0; commit 88169441a5a6de8aa40939d709b3db1ab4270774) are verified and bundled at build time, not downloaded at runtime. No screenshot is stored or uploaded. At most the visible transcript and OCR text are sent to the existing configured AI provider, only after choosing a live mode. The OCR model license is included in generated assets/tessdata/LICENSE. Use a private endpoint if desired. Device/host selectors and OCR accuracy require real-chat testing before relying on Auto Reply.

### Test checklist
1. Open supported chat, type ?agent, tap robot. Verify Draft mode fills an empty composer without pressing Send.
2. Open an opted-in WhatsApp test conversation; explicitly confirm Auto Reply, receive a new message. Verify only one reply, no repeated send, then stop.
3. While AI response is pending switch contact/app, lock screen, hide robot, or type manually. Verify no write/send occurs.
4. Test Bengali/English/Hindi; OCR failure falls back to accessible text. Try an ambiguous/unsupported send button: no coordinate fallback.
5. Verify existing ?fix, ?undo, clipboard and custom commands behave as before.
