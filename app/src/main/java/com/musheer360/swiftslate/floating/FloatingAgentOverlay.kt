package com.musheer360.swiftslate.floating

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.musheer360.swiftslate.floating.engine.PetArt
import com.musheer360.swiftslate.floating.engine.PetLines
import com.musheer360.swiftslate.floating.engine.pack.*
import android.view.VelocityTracker
import com.musheer360.swiftslate.floating.engine.PetSim
import com.musheer360.swiftslate.floating.engine.PetTuning
import com.musheer360.swiftslate.floating.engine.drawPet
import com.musheer360.swiftslate.floating.engine.petLoop
import com.musheer360.swiftslate.MainActivity
import com.musheer360.swiftslate.floating.live.LiveReplyDiagnostics
import com.musheer360.swiftslate.floating.live.LiveReplyMode
import kotlinx.coroutines.flow.collect
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * An opt-in, bounded, non-focusable overlay owned by the existing accessibility service.
 * No app content, network access, extra overlay permission, or agent execution lives here.
 * All methods are called on the main thread; the Compose window owns its simulation loop.
 */
internal class FloatingAgentOverlay(
    private val service: AccessibilityService,
    private val onModeSelected: (LiveReplyMode) -> Unit = {},
    private val onStopLive: () -> Unit = {}
) {
    private val handler = Handler(Looper.getMainLooper())
    private val wm get() = service.getSystemService(WindowManager::class.java)
    private var session: Session? = null
    private var receiverRegistered = false
    private var menu: LinearLayout? = null
    private var activeLiveMode by mutableStateOf<LiveReplyMode?>(null)
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) hide()
        }
    }

    private class WindowOwner : LifecycleOwner, SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val state = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = state.savedStateRegistry

        fun start() {
            state.performAttach()
            state.performRestore(null)
            registry.currentState = Lifecycle.State.RESUMED
        }

        fun stop() { registry.currentState = Lifecycle.State.DESTROYED }
    }

    private data class Area(val width: Int, val height: Int, val left: Int, val top: Int)
    private class Session(
        val root: FrameLayout, val view: ComposeView, val owner: WindowOwner,
        val sim: PetSim, val art: PetArt, val frame: FloatArray,
        val params: WindowManager.LayoutParams, val area: Area
    )

    fun toggle(): Boolean {
        if (session != null) {
            hide()
            return true
        }
        return show()
    }

    private fun screenArea(manager: WindowManager): Area {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = manager.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            return Area(
                metrics.bounds.width() - insets.left - insets.right,
                metrics.bounds.height() - insets.top - insets.bottom,
                insets.left, insets.top
            )
        }
        @Suppress("DEPRECATION")
        val display = manager.defaultDisplay
        val size = android.graphics.Point()
        @Suppress("DEPRECATION")
        display.getSize(size)
        return Area(size.x, size.y, 0, 0)
    }

    @SuppressLint("RtlHardcoded") // Window coordinates are physical screen coordinates, not text direction.
    private fun show(): Boolean {
        if (service.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) return false
        val manager = wm ?: return false
        return try {
            val area = screenArea(manager)
            if (area.width <= 0 || area.height <= 0) return false
            val profile = service.petProfile()
            if (!profile.optBoolean("outside",true) && service.rootInActiveWindow?.packageName?.toString() != service.packageName) return false
            PetPacks.init(service)
            PackPower.start(service)
            val density = service.resources.displayMetrics.density * profile.optInt("size",100)/100f
            val sim = PetSim(density)
            val id = profile.optString("pet","Beep")
            val art = profile.petArt(density,id,true)
            sim.lines = PetLines(profile.optString("name$id").ifBlank { PetPacks.info(id.removePrefix("pack:"))?.name ?: id })
            sim.tuning = profile.tune()
            sim.art = art
            sim.boundsW = area.width.toFloat()
            sim.boundsH = area.height.toFloat()
            val frame = FloatArray(4).also { art.windowFrame(sim, it) }
            val width = (frame[2] - frame[0]).roundToInt().coerceAtLeast(1)
            val height = (frame[3] - frame[1]).roundToInt().coerceAtLeast(1)
            if (width > area.width || height > area.height) return false
            sim.step(1f / 60f)
            val lp = WindowManager.LayoutParams(
                width, height,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.TOP or Gravity.LEFT }
            val owner = WindowOwner()
            val root = object : FrameLayout(service) {
                override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true
            }
            root.alpha = profile.optInt("alpha",100)/100f
            if (profile.optBoolean("typing") && Build.VERSION.SDK_INT >= 30) {
                root.setOnApplyWindowInsetsListener { _, insets ->
                    val hidden = insets.isVisible(WindowInsets.Type.ime()) && activeLiveMode == null
                    root.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
                    insets
                }
            }
            root.setViewTreeLifecycleOwner(owner)
            root.setViewTreeSavedStateRegistryOwner(owner)
            val view = ComposeView(service)
            root.addView(view, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
            ))
            view.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            val ses = Session(root, view, owner, sim, art, frame, lp, area)
            session = ses
            snapPosition(ses)
            sim.hapticLight = { view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
            sim.hapticStrong = { view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
            root.contentDescription = "Floating robot. Tap for Live Chat and Reply; drag to move; hold for special move."
            root.isClickable = true
            installTouch(ses)
            view.setContent {
                Box(Modifier.fillMaxSize()) {
                    Canvas(Modifier.fillMaxSize()) {
                        // Only draw and placement observe the simulation's frame signal.
                        @Suppress("UNUSED_VARIABLE")
                        val frameTick = sim.frame
                        translate(
                            left = -frame[0] - size.width / 2f,
                            top = -frame[1] - size.height / 2f
                        ) { drawPet(sim, art) }
                    }
                    activeLiveMode?.let { mode ->
                        Text(
                            text = if (mode == LiveReplyMode.AUTO) "AUTO" else "DRAFT",
                            modifier = Modifier.align(Alignment.BottomCenter)
                                .padding(2.dp)
                                .background(
                                    if (mode == LiveReplyMode.AUTO) Color(0xFFE15A36) else Color(0xFF356B92),
                                    RoundedCornerShape(8.dp)
                                )
                                .padding(horizontal = 5.dp, vertical = 2.dp),
                            color = Color.White, fontSize = 9.sp, maxLines = 1
                        )
                    }
                    if (sim.speechVisible && sim.speechText.isNotBlank()) {
                        Text(
                            text = sim.speechText,
                            modifier = Modifier.align(Alignment.TopCenter)
                                .padding(2.dp)
                                .background(Color(0xDC19283B), RoundedCornerShape(8.dp))
                                .padding(horizontal = 5.dp, vertical = 2.dp),
                            color = Color(0xFFF0F6FF),
                            textAlign = TextAlign.Center,
                            fontSize = 10.sp,
                            maxLines = 2
                        )
                    }
                }
                LaunchedEffect(sim) { petLoop(sim) }
                LaunchedEffect(sim) {
                    snapshotFlow { sim.frame }.collect {
                        if (session === ses && snapPosition(ses) && view.isAttachedToWindow) {
                            try {
                                manager.updateViewLayout(root, lp)
                            } catch (e: RuntimeException) {
                                Log.w(TAG, "Overlay lost its window", e)
                                handler.post { if (session === ses) hide() }
                            }
                        }
                    }
                }
            }
            owner.start()
            manager.addView(root, lp)
            registerScreenOff()
            true
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not show floating robot", e)
            hide()
            false
        }
    }

    /** Clamp the entire touch window, including animation headroom, to usable screen bounds. */
    private fun snapPosition(ses: Session): Boolean {
        val p = ses.params
        val f = ses.frame
        val area = ses.area
        // Clamp window placement independently of the sim's smaller body bounds.
        val x = (ses.sim.x + f[0]).roundToInt().coerceIn(0, (area.width - p.width).coerceAtLeast(0))
        val y = (ses.sim.y + f[1]).roundToInt().coerceIn(0, (area.height - p.height).coerceAtLeast(0))
        val px = x + area.left
        val py = y + area.top
        val changed = p.x != px || p.y != py
        p.x = px
        p.y = py
        return changed
    }

    @SuppressLint("ClickableViewAccessibility") // The same draggable surface exposes a click and description.
    private fun installTouch(ses: Session) {
        val view = ses.root
        val sim = ses.sim
        val slop = ViewConfiguration.get(service).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var lastX = 0f
        var lastY = 0f
        var dragging = false
        var held = false
        var lastTap = 0L
        var tracker: VelocityTracker? = null
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) { tracker?.recycle(); tracker = null }
        })
        val openMenu = Runnable { if (session === ses) toggleMenu(ses) }
        val close = Runnable {
            handler.removeCallbacks(openMenu)
            held = true
            if (session === ses && !dragging) sim.special()
        }
        view.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                tracker?.recycle()
                tracker = VelocityTracker.obtain()
            }
            tracker?.let {
                val sample = MotionEvent.obtain(event)
                sample.setLocation(event.rawX,event.rawY)
                it.addMovement(sample)
                sample.recycle()
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    lastX = downX
                    lastY = downY
                    dragging = false
                    held = false
                    sim.onPress(if (event.x + ses.frame[0] < 0) -1 else 1)
                    handler.postDelayed(close, ViewConfiguration.getLongPressTimeout().toLong())
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val x = event.rawX
                    val y = event.rawY
                    if (!dragging && hypot(x - downX, y - downY) > slop) {
                        dragging = true
                        handler.removeCallbacks(close)
                        handler.removeCallbacks(openMenu)
                        closeMenu()
                        sim.onDragStart()
                    }
                    if (dragging) {
                        sim.onDrag(x - lastX, y - lastY)
                    }
                    lastX = x
                    lastY = y
                    true
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(close)
                    val speed = tracker
                    tracker = null
                    speed?.computeCurrentVelocity(1000)
                    val vx = speed?.xVelocity ?: 0f
                    val vy = speed?.yVelocity ?: 0f
                    speed?.recycle()
                    if (dragging) sim.onDragEnd(vx,vy)
                    else if (!held) {
                        if (lastTap != 0L && event.eventTime - lastTap < ViewConfiguration.getDoubleTapTimeout()) {
                            lastTap = 0L
                            handler.removeCallbacks(openMenu)
                            sim.onDoubleTap()
                        } else {
                            lastTap = event.eventTime
                            sim.onTap()
                            handler.postDelayed(openMenu, ViewConfiguration.getDoubleTapTimeout().toLong())
                        }
                        view.performClick()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                    handler.removeCallbacks(close)
                    tracker?.recycle()
                    tracker = null
                    if (dragging) sim.onDragEnd(0f, 0f)
                    dragging = false
                    held = true
                    true
                }
                else -> true
            }
        }
    }

    /** A small, non-focusable action panel. It does not capture or read chat content. */
    @SuppressLint("RtlHardcoded")
    private fun toggleMenu(ses: Session) {
        if (menu != null) { closeMenu(); return }
        val manager = wm ?: return
        val density = service.resources.displayMetrics.density
        fun dp(n: Int) = (n * density).roundToInt()
        val panel = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = GradientDrawable().apply {
                setColor(0xFF152638.toInt())
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), 0xFF426582.toInt())
            }
            elevation = dp(10).toFloat()
        }
        fun label(text: String, size: Float) {
            panel.addView(TextView(service).apply {
                setText(text)
                textSize = size
                setTextColor(android.graphics.Color.WHITE)
                setPadding(0, dp(5), 0, dp(5))
            })
        }
        fun button(text: String, action: () -> Unit) {
            panel.addView(Button(service).apply {
                setText(text)
                isAllCaps = false
                minHeight = dp(46)
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        }
        label("Live Chat & Reply", 18f)
        if (activeLiveMode != null) {
            label(if (activeLiveMode == LiveReplyMode.AUTO) "Auto send is active for this chat." else "Draft reply is active.", 13f)
            button("Stop Live Reply") {
                closeMenu()
                onStopLive()
            }
        } else {
            label("Reads visible text above the focused field with accessibility and local OCR. This text goes to your configured AI provider.", 13f)
            button("Draft Reply · Write only") {
                closeMenu()
                onModeSelected(LiveReplyMode.DRAFT)
            }
            button("Auto Reply · Send automatically") {
                // Separate explicit confirmation: do not enable merely by opening the menu.
                panel.removeAllViews()
                label("Enable automatic sending?", 18f)
                label("Replies will be sent without your review in the active chat. Stop at any time by tapping the robot. The session ends after 10 minutes or 10 sends.", 13f)
                button("Enable Auto Reply for this chat") {
                    closeMenu()
                    onModeSelected(LiveReplyMode.AUTO)
                }
                button("Cancel") { closeMenu() }
            }
        }
        val actions = LinearLayout(service)
        fun play(title: String, action: () -> Unit) {
            actions.addView(Button(service).apply {
                text = title
                isAllCaps = false
                setOnClickListener { closeMenu(); action() }
            },LinearLayout.LayoutParams(0, -2, 1f))
        }
        play("Wave") { ses.sim.waveHello() }
        play("Dance") { ses.sim.dance() }
        play("Feed") { ses.sim.treat() }
        play("Nap") { ses.sim.nap() }
        panel.addView(actions)
        button("Customize pet") {
            closeMenu()
            runCatching {
                service.startActivity(Intent(service, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra("open_pets", true)
                })
            }.onFailure { Log.w(TAG, "Could not open pet settings", it) }
        }
        button("Diagnostics") {
            panel.removeAllViews()
            label("Live Reply diagnostics", 16f)
            label("Metadata only (no chat text or OCR content).", 11f)
            val scroll = ScrollView(service)
            val logView = TextView(service).apply {
                text = LiveReplyDiagnostics.latest(24)
                textSize = 10f
                typeface = android.graphics.Typeface.MONOSPACE
                setTextColor(0xFFDDEEFF.toInt())
                setPadding(dp(4), dp(4), dp(4), dp(4))
            }
            scroll.addView(logView)
            panel.addView(scroll, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(220)
            ))
            val diagActions = LinearLayout(service)
            diagActions.addView(Button(service).apply {
                text = "Copy"
                isAllCaps = false
                setOnClickListener {
                    val clip = ClipData.newPlainText("SwiftSlate LiveReply log", LiveReplyDiagnostics.snapshot())
                    service.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
                    logView.text = "Copied full diagnostic log.\n\n" + LiveReplyDiagnostics.latest(20)
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            diagActions.addView(Button(service).apply {
                text = "Clear"
                isAllCaps = false
                setOnClickListener {
                    LiveReplyDiagnostics.clear()
                    logView.text = LiveReplyDiagnostics.latest(24)
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            panel.addView(diagActions)
            button("Close menu") { closeMenu() }
        }
        button("Hide pet") { hide() }
        button("Close menu") { closeMenu() }
        val width = dp(320).coerceAtMost(ses.area.width)
        val lp = WindowManager.LayoutParams(
            width, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = ses.area.left + ((ses.area.width - width) / 2)
            y = ses.area.top + dp(24)
        }
        try {
            manager.addView(panel, lp)
            menu = panel
        } catch (e: RuntimeException) { Log.w(TAG, "Could not open robot menu", e) }
    }

    private fun closeMenu() {
        val panel = menu ?: return
        menu = null
        runCatching { wm?.removeViewImmediate(panel) }
    }

    fun setLiveMode(mode: LiveReplyMode?) {
        activeLiveMode = mode
        if (mode == null) closeMenu()
    }

    /** Visual state only; the live-reply controller stays separate from the overlay. */
    fun setWorking(working: Boolean, succeeded: Boolean = false) {
        val sim = session?.sim ?: return
        if (working) {
            sim.setAgentWorking(true)
        } else if (succeeded) {
            if (sim.agentWorking) {
                sim.setAgentWorking(false, celebrateOnStop = false)
                if (sim.tuning.agentReact) sim.celebrate()
            }
        } else {
            // Avoid celebrating a failure or cancellation.
            sim.setAgentWorking(false, celebrateOnStop = false)
        }
    }

    fun checkForeground() {
        if (session != null && !service.petProfile().optBoolean("outside",true) &&
            service.rootInActiveWindow?.packageName?.toString() != service.packageName) hide()
    }

    fun onConfigurationChanged() {
        if (session != null) {
            hide()
            show()
        }
    }

    private fun registerScreenOff() {
        if (receiverRegistered) return
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        ContextCompat.registerReceiver(service, screenOff, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true
    }

    fun hide() {
        handler.removeCallbacksAndMessages(null)
        closeMenu()
        onStopLive()
        val ses = session
        session = null
        if (receiverRegistered) {
            receiverRegistered = false
            runCatching { service.unregisterReceiver(screenOff) }
        }
        if (ses == null) return
        ses.sim.art = null
        runCatching { wm?.removeViewImmediate(ses.root) }
        runCatching { ses.view.disposeComposition() }
        runCatching { ses.owner.stop() }
    }

    private companion object { const val TAG = "FloatingAgent" }
}
