# Development Status — `feature/floating-agent`

Last updated: 2026-12-30  
Reference AntiGem commit: `c022d149331986ab2e49b93aa700236b2270d29e`  
Target test device: OnePlus 12R, Android 16, 16 GB RAM

Status legend:
- **Implemented**: code present on `feature/floating-agent`
- **CI-tested**: verified by GitHub Actions (Preview APK, Unit Tests, Lint)
- **Device-tested**: verified on physical OnePlus 12R

## Build #8 Summary (Commit `16c2932`)
- Preview APK: **Passed**
- Unit Tests: **Passed**
- Lint: **Passed**
- Physical device test (OnePlus 12R, Android 16): Diagnostics pinpointed both exact blockers in WhatsApp:
  1. `empty=false(len=7,hint=false)` — empty composer exposes `"Message"` with `isShowingHintText = false`.
  2. `atBottom=false` — `ListView:list` reports `scroll=D:true,U:true,F:true,B:true` even at the latest message.
  - Meanwhile `strict=true(ok)`, `last=INCOMING pos=0.08 lGap=0.07 rGap=0.90`, `nodes=42 trunc=false` all succeeded cleanly.
- Both root causes are now fixed generically in `LiveChatPolicy.kt` + `LiveChatScreen.kt` (awaiting Build #9 CI & physical retest).

## Build #7 Summary
- Preview APK: **Passed** (`SwiftSlate-preview-pr1`)
- Unit Tests: **Passed**
- Lint: **Failed** (4 errors: `RememberReturnType` in `PetsDialog.kt:93`, 3x `ByteOrderMark` in `PackImport.kt:59,140` and `PackManifest.kt:293`)
- Physical device test: Floating pet works and AUTO mode activates; WhatsApp incoming messages stayed idle with no reply generated.

## Floating Pet System (vs AntiGem)
| Feature | Implemented | CI-tested | Device-tested | Notes |
| --- | :---: | :---: | :---: | --- |
| 8 built-in animated pets (Gemmy, Kitsu, Frost, Beep, Mochi, Cinder, Mist, Lotl) | Yes | Pending | Partial (Beep) | Ported from AntiGem pet-engine (GPL-3.0) |
| Individual colors, nicknames, accessories (Kitsu tails, Frost axe, Mochi bell) | Yes | Pending | No | Persisted in `floating_pets` prefs |
| Drag, velocity throw, bounce, momentum & friction | Yes | Unit-tested | Partial | `PetThrowTest` covers rebound & gentle release |
| Tap, double-tap spin, long-press special, shake/dizzy | Yes | Pending | No | `PetSim` + `FloatingAgentOverlay` |
| Dance, Feed, Nap, Wave menu actions | Yes | Pending | No | Wave button added in this update |
| Customize shortcut from floating menu | Yes | Pending | No | Opens `MainActivity` → Settings → Pets |
| Speech bubbles, duration, effects, haptics | Yes | Pending | No | Bubble expanded to 2 lines in overlay |
| Hide while typing / show over other apps | Yes | Pending | No | Stays visible during active Live Reply |
| Battery presets (Saver, Balanced, Lively, Always On) + FPS + rest delay + picture work animation | Yes | Pending | No | Configurable in Settings → Pets |
| Pet Store (browse, install, update, replace local) | Yes | Pending | No | `PetStore.kt` |
| Picture pet ZIP import + review dialog | Yes | Pending | No | BOM lint errors fixed |
| AI pixel pet creation | Yes | Pending | No | Uses configured SwiftSlate AI provider |
| Persistent settings + Restore defaults | Yes | Pending | No | `PetSettings.kt` + `PetsDialog.kt` |

## Live Chat & Reply Pipeline
| Stage / Safeguard | Implemented | CI-tested | Device-tested | Changes in this update |
| --- | :---: | :---: | :---: | --- |
| `?agent` trigger | Yes | Pending | Partial (ChatGPT ok; WhatsApp had earlier issues) | Preserved |
| Local Tesseract OCR (`eng+ben+hin`) | Yes | Pending | No | Added capture/crop/init/timing diagnostics (no OCR text logged) |
| Generic cross-app screen reading | Yes | Pending | Needs retest | Raised node cap 650→1500, depth 25→35, reverse child order for `clickSend`, relaxed 1-2px text clipping, top header height 140→180dp, cross-app header/composer/message/send IDs |
| Bottom detection (`atBottom`) | Yes | Pending | Needs retest | Uses `ACTION_SCROLL_DOWN` when directional scroll actions exist (supports `reverseLayout=true`) |
| Incoming/outgoing bubble direction | Yes | Pending | Needs retest | Fixed long/multi-line edge-anchored bubbles and short outgoing bubbles with ticks; centered banners stay `UNKNOWN` |
| Non-empty editor guard on start | Yes | Pending | Needs retest | Notifies user instead of silently idling in AUTO mode |
| Privacy-safe diagnostics | Yes | Pending | Needs retest | `LiveReplyDiagnostics` ring buffer + Diagnostics view/Copy in floating menu & Pets dialog; `preview` keeps `Log` while `release` strips `Log` |
| Conversation change / password / OTP / link / cooldown safeguards | Yes | Pending | Needs retest | All safety checks preserved; never bypassed |
