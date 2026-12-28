package dev.myclient.app

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import dev.myclient.core.Category
import dev.myclient.core.EspSource
import dev.myclient.core.ItemSeen
import dev.myclient.core.Module
import dev.myclient.core.Official
import dev.myclient.core.Setting
import dev.myclient.core.modules.Esp

/**
 * Floating round button + menu drawn over Minecraft (needs "display over other apps").
 * Also draws the ESP layer, optional screen effects (snow / garland) and floating "bind" buttons.
 */
class OverlayService : Service() {

    companion object {
        @Volatile var running = false
        @Volatile var panelOpen = false

        /**
         * Android 12+ blocks touches from reaching the game when the overlay windows on top of it add up to more than
         * 80% opacity. ALL non-touchable drawing (ESP, snow, garland) therefore lives in ONE window at this alpha.
         */
        const val ESP_ALPHA = 0.78f
    }

    private lateinit var wm: WindowManager
    private val ui = Handler(Looper.getMainLooper())

    private var bubble: TextView? = null
    private var bubbleBg: GradientDrawable? = null
    private var titleView: TextView? = null
    private var panelBgDrawable: GradientDrawable? = null
    private var bubbleLp: WindowManager.LayoutParams? = null
    private var bubbleX = -1
    private var bubbleY = -1

    private var overlayRoot: FrameLayout? = null   // the single full-screen, non-touchable drawing window
    private var fxView: SnowView? = null           // snow / garland, a child of overlayRoot
    private var lastBindRestore = 0L
    private val bindViews = LinkedHashMap<String, TextView>()
    private val bindLps = HashMap<String, WindowManager.LayoutParams>()

    private var panel: FrameLayout? = null
    private var panelLp: WindowManager.LayoutParams? = null
    private var scroll: ScrollView? = null
    private var scrollLp: LinearLayout.LayoutParams? = null
    private var tabsRow: LinearLayout? = null
    private var listBox: LinearLayout? = null
    private var tab = "COMBAT"
    private var panelX = -1
    private var panelY = -1
    private var passThrough = false
    private var seenVersion = -1

    private val accent get() = UiTheme.accent
    private val dim get() = UiTheme.dimColor
    private val cardBg get() = UiTheme.cardBg

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate() {
        super.onCreate()
        Host.init(this)
        UiTheme.init(this)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        goForeground()
        if (!Host.keyless && !License.isValid(this)) { Host.addLog("Overlay stopped: no valid key."); stopSelf(); return }
        running = true
        val bp = UiTheme.bubblePos(); bubbleX = bp.first; bubbleY = bp.second
        Online.start(this)
        runCatching { showEsp() }.onFailure { Host.addLog("Overlay: ESP layer failed: ${it.message}") }
        runCatching { showBubble() }.onFailure { Host.addLog("Overlay: bubble failed: ${it.message}") }
        runCatching { restoreBinds() }.onFailure { Host.addLog("Overlay: bind buttons failed: ${it.message}") }
        runCatching { syncFx() }
        seenVersion = UiTheme.version
        ui.postDelayed(tick, 400)
        ui.postDelayed(rgbTick, 500)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            "toggle" -> toggleMenu()
            "show" -> {
                if (panel == null) showPanel()
                else if (passThrough) setPassThrough(false)
            }
            "stop" -> stopSelf()
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // The screen rotated: pull everything back on screen once Android reports the new size.
        ui.postDelayed({ clampAll() }, 350)
    }

    override fun onDestroy() {
        running = false
        panelOpen = false
        ui.removeCallbacksAndMessages(null)
        Host.save()
        panel?.let { runCatching { wm.removeView(it) } }; panel = null
        bubble?.let { runCatching { wm.removeView(it) } }; bubble = null
        bindViews.values.forEach { runCatching { wm.removeView(it) } }; bindViews.clear()
        fxView = null
        overlayRoot?.let { runCatching { wm.removeView(it) } }; overlayRoot = null
        super.onDestroy()
    }

    /** Keeps the menu alive while Minecraft is in front, and gives you a notification button to toggle it. */
    private fun goForeground() {
        try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(NotificationChannel("jcamptyz", "Donut Client menu", NotificationManager.IMPORTANCE_LOW))
            fun pi(action: String) = PendingIntent.getService(
                this, action.hashCode(), Intent(this, OverlayService::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            @Suppress("DEPRECATION")
            val n = Notification.Builder(this, "jcamptyz")
                .setSmallIcon(R.drawable.ic_tile)
                .setContentTitle("Donut Client")
                .setContentText("Tap Toggle to show/hide the menu")
                .setOngoing(true)
                .addAction(android.R.drawable.ic_menu_view, "Toggle", pi("toggle"))
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Close", pi("stop"))
                .build()
            if (Build.VERSION.SDK_INT >= 34) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(7, n)
        } catch (t: Throwable) {
            Host.addLog("Overlay: foreground service failed: ${t.message}")
        }
    }

    /** Runs twice a second: redraws when the theme was edited in the app, keeps bind buttons in sync. */
    /** One poll for every module card (instead of one timer per card): keeps the on/off dots in sync. */
    private val cardSyncs = ArrayList<() -> Unit>()

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            if (UiTheme.version != seenVersion) { seenVersion = UiTheme.version; applyTheme() }
            ensureBinds()
            refreshBinds()
            if (tab == "KEYS" && panel != null && !passThrough) {
                Online.refreshIfStale(this@OverlayService) { ui.post { if (panel != null && tab == "KEYS") render() } }
            }
            if (panel != null) for (s in cardSyncs) s()
            ui.postDelayed(this, 400)
        }
    }

    /** Animates the rainbow colour (only when GUI RGB is on). Cheap: touches three drawables. */
    private val rgbTick = object : Runnable {
        override fun run() {
            if (!running) return
            if (UiTheme.animated) {
                val c = UiTheme.rgbNow()
                runCatching {
                    titleView?.setTextColor(c)
                    bubbleBg?.let { it.setColor(c); it.setStroke(dp(2), 0x99FFFFFF.toInt()) }
                    panelBgDrawable?.setStroke(if (UiTheme.outlineW == 0) 0 else dp(UiTheme.outlineW + 1), c)
                }
                ui.postDelayed(this, 100)
            } else {
                ui.postDelayed(this, 500)
            }
        }
    }

    private fun applyTheme() {
        runCatching { rebuildBubble() }
        runCatching { restoreBinds() }
        runCatching { syncFx() }
        if (panel != null) runCatching { rebuildPanel() }
    }

    /** Called after the OVERLAY itself changed a theme value, so the tick does not redo it. */
    private fun afterThemeChange() {
        seenVersion = UiTheme.version
        applyTheme()
    }

    // ---------------------------------------------------------------- helpers

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun screen(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds
            return Pair(b.width(), b.height())
        }
        val m = DisplayMetrics()
        @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m)
        return Pair(m.widthPixels, m.heightPixels)
    }

    private fun appVersion(): String = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (_: Throwable) { "" }

    private fun rounded(color: Int, radiusDp: Int, oval: Boolean = false) = GradientDrawable().apply {
        setColor(color)
        if (oval) shape = GradientDrawable.OVAL else cornerRadius = dp(radiusDp).toFloat()
    }

    /**
     * Overlay window params. The window that cannot be touched (ESP + effects) gets [ESP_ALPHA]: Android 12+ blocks
     * touches that pass through another app's overlays when their COMBINED opacity is above 0.8, which would stop
     * Minecraft from receiving taps. That is why there is only one such window.
     */
    private fun params(w: Int, h: Int, touchable: Boolean = true): WindowManager.LayoutParams {
        // FLAG_HARDWARE_ACCELERATED on EVERY window: without it Android draws the menu, buttons and snow on the CPU
        // (software canvas), which is the main reason the menu felt laggy and cost Minecraft frames.
        // FLAG_SPLIT_TOUCH lets the buttons get their own finger while another finger is already on the game.
        @Suppress("DEPRECATION")
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            WindowManager.LayoutParams.FLAG_SPLIT_TOUCH
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        return WindowManager.LayoutParams(
            w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            if (!touchable) alpha = ESP_ALPHA
        }
    }

    private fun label(text: String, sizeSp: Float, color: Int = UiTheme.textColor) = TextView(this).apply {
        this.text = text
        textSize = sizeSp * UiTheme.textPct / 100f
        setTextColor(color)
        if (UiTheme.fontStyle == 1) typeface = Typeface.MONOSPACE
        if (UiTheme.fontStyle == 2) typeface = Typeface.SERIF
    }

    private fun tint(sw: Switch) {
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        sw.thumbTintList = ColorStateList(states, intArrayOf(accent, dim))
        sw.trackTintList = ColorStateList(states, intArrayOf(UiTheme.withAlpha(accent, 45), UiTheme.withAlpha(dim, 30)))
    }

    private fun tint(bar: SeekBar) {
        bar.progressTintList = ColorStateList.valueOf(accent)
        bar.thumbTintList = ColorStateList.valueOf(accent)
        // While a finger is on a slider, the menu's scroll views must not take the drag over (that slid the whole menu sideways).
        bar.setOnTouchListener { v, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) v.parent?.requestDisallowInterceptTouchEvent(true)
            false
        }
    }

    // ---------------------------------------------------------------- ESP + effects layers

    private fun showEsp() {
        val root = FrameLayout(this)
        val espModule = Host.manager.get("ESP") as? Esp
        val espSources = Host.manager.modules.filterIsInstance<EspSource>()   // the module list never changes: build once
        root.addView(
            EspView(
                this,
                { espModule },
                { espSources }
            ),
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
        // Spotify lyrics in the sky + now-playing corner (draws nothing unless switched on in the Spotify page)
        root.addView(
            SkyLyricsView(this) { espModule },
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
        // HUD (module list, watermark, toggle messages) lives in the same non-touchable window as the ESP
        root.addView(
            HudView(this) { Host.manager.modules },
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
        wm.addView(root, params(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, touchable = false))
        overlayRoot = root
    }

    /** Snow / garland over the game are drawn INSIDE the ESP window (a second full-screen window would block taps). */
    private fun syncFx() {
        val root = overlayRoot ?: return
        val want = UiTheme.snowScreen || UiTheme.lightsScreen
        if (want && fxView == null) {
            val v = SnowView(this, SnowView.SCREEN)
            root.addView(v, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            fxView = v
        } else if (!want) {
            fxView?.let { root.removeView(it) }
            fxView = null
        }
    }

    // ---------------------------------------------------------------- dragging

    private fun drag(
        view: View,
        lp: WindowManager.LayoutParams,
        snap: Boolean = false,
        pressScale: Boolean = true,
        target: View = view,
        onEnd: (() -> Unit)? = null,
        onClick: () -> Unit
    ) {
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
        val slop = maxOf(ViewConfiguration.get(this).scaledTouchSlop, dp(8))
        view.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; moved = false
                    if (pressScale) view.animate().scaleX(0.9f).scaleY(0.9f).setDuration(80).start()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - sx; val dy = e.rawY - sy
                    if (Math.abs(dx) > slop || Math.abs(dy) > slop) moved = true
                    if (moved) {
                        val (sw, sh) = screen()
                        val vw = if (lp.width > 0) lp.width else view.width
                        lp.x = (ox + dx).toInt().coerceIn(-(vw - dp(60)).coerceAtLeast(0), (sw - dp(60)).coerceAtLeast(0))
                        lp.y = (oy + dy).toInt().coerceIn(0, (sh - dp(60)).coerceAtLeast(0))
                        runCatching { wm.updateViewLayout(target, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (pressScale) view.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                    if (e.actionMasked == MotionEvent.ACTION_UP) {
                        if (!moved) onClick()
                        else if (snap) snapToEdge(view, lp) { onEnd?.invoke() }
                        else onEnd?.invoke()
                    }
                    true
                }
                else -> true
            }
        }
    }

    /** Glides the bubble to the nearest screen edge so it never sits in the middle of the game. */
    private fun snapToEdge(view: View, lp: WindowManager.LayoutParams, done: () -> Unit) {
        val sw = screen().first
        val w = if (lp.width > 0) lp.width else view.width
        val target = if (lp.x + w / 2 < sw / 2) dp(6) else sw - w - dp(6)
        ValueAnimator.ofInt(lp.x, target).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                lp.x = it.animatedValue as Int
                runCatching { wm.updateViewLayout(view, lp) }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) { done() }
            })
            start()
        }
    }

    private fun clampAll() {
        if (!running) return
        val (sw, sh) = screen()
        bubbleLp?.let { lp ->
            bubble?.let { v ->
                lp.x = lp.x.coerceIn(0, (sw - lp.width).coerceAtLeast(0))
                lp.y = lp.y.coerceIn(0, (sh - lp.height).coerceAtLeast(0))
                bubbleX = lp.x; bubbleY = lp.y
                runCatching { wm.updateViewLayout(v, lp) }
            }
        }
        for ((n, v) in bindViews) bindLps[n]?.let { lp ->
            lp.x = lp.x.coerceIn(0, (sw - lp.width).coerceAtLeast(0))
            lp.y = lp.y.coerceIn(0, (sh - lp.height).coerceAtLeast(0))
            runCatching { wm.updateViewLayout(v, lp) }
        }
        if (panel != null) runCatching { rebuildPanel() }
    }

    // ---------------------------------------------------------------- round button

    private fun toggleMenu() {
        if (passThrough) setPassThrough(false)
        else if (panel == null) showPanel() else hidePanel()
    }

    private fun showBubble() {
        val size = dp(UiTheme.bubbleSize)
        val (sw, sh) = screen()
        val logoBubble = UiTheme.bubbleIcon == UiTheme.BUBBLE_LOGO
        val v = TextView(this).apply {
            text = UiTheme.bubbleIcons.getOrElse(UiTheme.bubbleIcon) { "\uD83C\uDF69" }
            textSize = UiTheme.bubbleSize * 0.34f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            val disc = GradientDrawable().apply {
                if (UiTheme.bubbleShape == 0) shape = GradientDrawable.OVAL else cornerRadius = dp(if (UiTheme.bubbleShape == 1) 16 else 2).toFloat()
                setColor(UiTheme.bubbleColor)
                setStroke(dp(2), 0x66FFFFFF)
            }.also { bubbleBg = it }
            // "Christmas donut": the app icon sits on the disc (the disc still changes colour with RGB mode)
            background = if (logoBubble) android.graphics.drawable.LayerDrawable(arrayOf(
                disc, android.graphics.drawable.InsetDrawable(getDrawable(R.drawable.ic_logo), dp(UiTheme.bubbleSize / 8))
            )) else disc
        }
        val lp = params(size, size)
        lp.x = if (bubbleX >= 0) bubbleX.coerceIn(0, (sw - size).coerceAtLeast(0)) else dp(6)
        lp.y = if (bubbleY >= 0) bubbleY.coerceIn(0, (sh - size).coerceAtLeast(0)) else sh / 3
        bubbleLp = lp
        drag(v, lp, snap = true, onEnd = {
            bubbleX = lp.x; bubbleY = lp.y
            UiTheme.saveBubblePos(lp.x, lp.y)
        }) { toggleMenu() }
        v.alpha = 0f; v.scaleX = 0.4f; v.scaleY = 0.4f
        wm.addView(v, lp)
        v.animate().alpha(UiTheme.bubbleOpacity / 100f).scaleX(1f).scaleY(1f)
            .setDuration(260).setInterpolator(OvershootInterpolator()).start()
        bubble = v
    }

    private fun rebuildBubble() {
        bubble?.let { runCatching { wm.removeView(it) } }
        bubble = null
        showBubble()
    }

    // ---------------------------------------------------------------- bind buttons (floating hotkeys)

    private fun abbr(name: String): String {
        val caps = name.filter { it.isUpperCase() }
        return (if (caps.length >= 2) caps.take(3) else name.take(3)).uppercase()
    }

    private fun styleBind(v: TextView, m: Module) {
        v.tag = m.enabled
        v.setTextColor(Color.WHITE)
        v.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (m.enabled) accent else UiTheme.withAlpha(cardBg, 92))
            setStroke(dp(2), if (m.enabled) 0xAAFFFFFF.toInt() else accent)
        }
    }

    /** Makes sure every bound module has a live floating button, whatever removed it. */
    private fun ensureBinds() {
        if (android.os.SystemClock.uptimeMillis() - lastBindRestore < 1500) return
        val want = UiTheme.bindMap().keys.filter { Host.manager.get(it) != null }
        val ok = want.size == bindViews.size && want.all { n -> bindViews[n]?.isAttachedToWindow == true }
        if (!ok) runCatching { restoreBinds() }.onFailure { Host.addLog("Overlay: bind buttons failed: ${it.message}") }
    }

    private fun restoreBinds() {
        lastBindRestore = android.os.SystemClock.uptimeMillis()
        bindViews.values.forEach { runCatching { wm.removeView(it) } }
        bindViews.clear(); bindLps.clear()
        var i = 0
        for ((name, pos) in UiTheme.bindMap()) {
            val m = Host.manager.get(name) ?: continue
            addBindView(m, pos.first, pos.second, i++)
        }
    }

    private fun addBindView(m: Module, x: Int, y: Int, index: Int) {
        val size = dp((UiTheme.bubbleSize * 0.8f).toInt())
        val (sw, sh) = screen()
        val v = TextView(this).apply {
            text = abbr(m.name)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        styleBind(v, m)
        val lp = params(size, size)
        lp.x = if (x >= 0) x.coerceIn(0, (sw - size).coerceAtLeast(0)) else (sw - size - dp(10)).coerceAtLeast(0)
        lp.y = if (y >= 0) y.coerceIn(0, (sh - size).coerceAtLeast(0)) else (dp(70) + index * (size + dp(8))).coerceAtMost((sh - size).coerceAtLeast(0))
        drag(v, lp, onEnd = { UiTheme.setBind(m.name, lp.x, lp.y, notify = false) }) {
            m.toggle(); styleBind(v, m); Host.save()
        }
        wm.addView(v, lp)
        bindViews[m.name] = v
        bindLps[m.name] = lp
    }

    private fun refreshBinds() {
        for ((name, v) in bindViews) {
            val m = Host.manager.get(name) ?: continue
            if (v.tag != m.enabled) styleBind(v, m)
        }
    }

    private fun setBound(m: Module, on: Boolean) {
        if (on) UiTheme.setBind(m.name, -1, -1, notify = false) else UiTheme.removeBind(m.name, notify = false)
        restoreBinds()
    }

    // ---------------------------------------------------------------- menu panel

    private val idleTask = Runnable { if (panel != null && !passThrough) setPassThrough(true) }

    private fun resetIdle() {
        ui.removeCallbacks(idleTask)
        val s = UiTheme.idleSeconds
        if (s > 0 && panel != null && !passThrough) ui.postDelayed(idleTask, s * 1000L)
    }

    private fun showPanel(animate: Boolean = true) {
        if (UiTheme.wareGui) { showWarePanel(animate); return }
        val (sw, sh) = screen()
        val meteor = UiTheme.meteorGui
        // Auto-fit: about 60% of the screen width (94% for the Meteor windows) and whatever height is left under the header (never off-screen).
        val w = if (UiTheme.autoFit) (sw * (if (meteor) 0.94f else if (UiTheme.columns) 0.92f else 0.6f)).toInt().coerceIn(dp(300), dp(if (meteor) 1000 else if (UiTheme.columns) 900 else 520)).coerceAtMost(sw - dp(16))
                else minOf(dp(UiTheme.panelW), sw - dp(16))
        val listH = if (UiTheme.autoFit) (sh - dp(if (meteor) 150 else 170)).coerceIn(dp(120), dp(if (meteor) 560 else 460))
                    else minOf(dp(UiTheme.panelH), (sh - dp(120)).coerceAtLeast(dp(140)))

        val anim = animate && UiTheme.menuAnim
        val root = object : FrameLayout(this) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean { resetIdle(); return super.dispatchTouchEvent(ev) }
        }.apply {
            if (meteor) {
                panelBgDrawable = null           // Meteor look: no big panel, every category is its own floating window
            } else {
                background = rounded(UiTheme.withAlpha(UiTheme.panelBg, UiTheme.panelOpacity), UiTheme.corner).also {
                    it.setStroke(dp(UiTheme.outlineW), UiTheme.withAlpha(accent, 110)); panelBgDrawable = it
                }
                clipToOutline = true
            }
        }
        if (UiTheme.menuFx && !meteor) {
            root.addView(SnowView(this, SnowView.MENU), FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (meteor) setPadding(dp(6), dp(6), dp(6), dp(4))
            else setPadding(dp(14), dp(if (UiTheme.lights && UiTheme.ornaments) 42 else if (UiTheme.lights) 26 else 12), dp(14), dp(if (UiTheme.candyCane || UiTheme.snowPile) 14 else 10))
        }

        val lp = params(w, WindowManager.LayoutParams.WRAP_CONTENT)
        lp.x = if (panelX >= 0) panelX.coerceIn(0, (sw - w).coerceAtLeast(0)) else ((sw - w) / 2).coerceAtLeast(0)
        lp.y = if (panelY >= 0) panelY.coerceIn(0, (sh - dp(120)).coerceAtLeast(0)) else dp(8)
        panelLp = lp

        if (UiTheme.sprinkles) content.addView(if (UiTheme.festive) FestiveView(this) else GlazeView(this, accent),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(2) })
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            if (meteor) {
                setPadding(dp(10), dp(6), dp(6), dp(6))
                background = GradientDrawable().apply {
                    cornerRadius = dp(5).toFloat()
                    setColor(UiTheme.withAlpha(UiTheme.panelBg, UiTheme.panelOpacity))
                    setStroke(dp(1), UiTheme.withAlpha(0xFFFFFFFF.toInt(), 18))
                }
            } else setPadding(0, 0, 0, dp(6))
        }
        header.addView(android.widget.ImageView(this).apply { setImageResource(R.drawable.ic_logo) },
            LinearLayout.LayoutParams(dp(26), dp(26)).apply { rightMargin = dp(8) })
        header.addView(label("Donut Client", 16f, UiTheme.textColor).apply {
            titleView = this
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.04f
        })
        if (UiTheme.showVersion) header.addView(label("v" + appVersion(), 10f, accent).apply {
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(7), dp(2), dp(7), dp(2))
            background = rounded(UiTheme.withAlpha(accent, 34), 8)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { leftMargin = dp(8) }
        })
        header.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        header.addView(label("\u23FB", 18f, 0xFFFF6B6B.toInt()).apply {      // panic: every module off
            setPadding(dp(12), dp(2), dp(4), dp(2))
            setOnClickListener {
                val n = Host.manager.panic()
                Host.save()
                Host.addLog("Panic: $n module(s) switched off")
                if (panel != null) render()
            }
        })
        header.addView(label("\u25D0", 20f, dim).apply {
            setPadding(dp(12), dp(2), dp(8), dp(2))
            setOnClickListener { setPassThrough(true) }
        })
        header.addView(label("\u2715", 20f, dim).apply {
            setPadding(dp(12), dp(2), dp(4), dp(2))
            setOnClickListener { hidePanel() }
        })
        if (meteor) content.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = dp(8) })
        else content.addView(header)
        if (UiTheme.accentLine && !meteor) content.addView(View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(accent, UiTheme.withAlpha(accent, 40), Color.TRANSPARENT))
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(2)).apply { bottomMargin = dp(10) })

        // category chips across the top, one wide module list underneath
        val bar = LinearLayout(this)
        tabsRow = bar
        content.addView(android.widget.HorizontalScrollView(this).apply {
            addView(bar)
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = dp(10) })

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        listBox = box
        val sv = ScrollView(this).apply { addView(box); isVerticalScrollBarEnabled = false }
        scroll = sv
        val slp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, listH)
        scrollLp = slp
        content.addView(sv, slp)

        // resize grip (bottom-right corner)
        val gripRow = LinearLayout(this).apply { gravity = Gravity.END }
        val grip = label("\u25E2", 18f, dim).apply { setPadding(dp(24), dp(2), dp(2), dp(2)) }
        resizeGrip(grip, lp)
        gripRow.addView(grip)
        content.addView(gripRow)

        root.addView(content, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))

        passThrough = false
        resetIdle()
        drag(header, lp, pressScale = false, target = root, onEnd = { panelX = lp.x; panelY = lp.y }) { }
        if (anim) { root.alpha = 0f; root.scaleX = 0.92f; root.scaleY = 0.92f }
        wm.addView(root, lp)
        if (anim) root.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(UiTheme.animMs.toLong()).setInterpolator(DecelerateInterpolator()).start()
        panel = root
        panelOpen = true
        render()
    }

    private fun resizeGrip(grip: View, lp: WindowManager.LayoutParams) {
        var sx = 0f; var sy = 0f; var w0 = 0; var h0 = 0
        grip.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.rawX; sy = e.rawY; w0 = lp.width; h0 = scrollLp?.height ?: 0
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val (sw, sh) = screen()
                    val nw = (w0 + (e.rawX - sx)).toInt().coerceIn(dp(300), minOf(dp(if (UiTheme.meteorGui) 1000 else 560), sw - dp(8)))
                    val nh = (h0 + (e.rawY - sy)).toInt().coerceIn(dp(140), minOf(dp(620), (sh - dp(80)).coerceAtLeast(dp(140))))
                    lp.width = nw
                    scrollLp?.let { it.height = nh; scroll?.layoutParams = it }
                    panel?.let { runCatching { wm.updateViewLayout(it, lp) } }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dens = resources.displayMetrics.density
                    UiTheme.autoFit = false   // you resized it by hand, so keep your size
                    UiTheme.panelW = (lp.width / dens).toInt().coerceIn(300, 1000)
                    UiTheme.panelH = ((scrollLp?.height ?: 0) / dens).toInt().coerceIn(140, 620)
                    seenVersion = UiTheme.version
                    true
                }
                else -> true
            }
        }
    }

    private fun hidePanel() {
        val p = panel ?: return
        panel = null; tabsRow = null; listBox = null; scroll = null; scrollLp = null; panelLp = null
        wareSide = null; wareVer = null; wareTitle = null; wareSub = null; wareSearchHolder = null
        passThrough = false; panelOpen = false
        ui.removeCallbacks(idleTask)
        Host.save()
        p.animate().alpha(0f).scaleX(0.92f).scaleY(0.92f).setDuration(140).withEndAction {
            runCatching { wm.removeView(p) }
        }.start()
    }

    private fun rebuildPanel() {
        val old = panel ?: return
        val y = scroll?.scrollY ?: 0
        val wasPass = passThrough
        ui.removeCallbacks(idleTask)
        panel = null; tabsRow = null; listBox = null; scroll = null; scrollLp = null; panelLp = null
        wareSide = null; wareVer = null; wareTitle = null; wareSub = null; wareSearchHolder = null
        runCatching { wm.removeView(old) }
        showPanel(animate = false)
        scroll?.post { scroll?.scrollTo(0, y) }
        if (wasPass) setPassThrough(true)
    }

    /** Click-through mode: the menu hides (it keeps its state) so nothing covers the game; tap the round button to get it back. */
    private fun setPassThrough(on: Boolean) {
        val p = panel ?: return
        val lp = panelLp ?: return
        passThrough = on
        lp.flags = if (on) lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                   else lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        // Click-through = the menu is hidden (window alpha 0 never counts as blocking) until you tap the round button.
        lp.alpha = if (on) 0f else 1f
        runCatching { wm.updateViewLayout(p, lp) }
        if (on) ui.removeCallbacks(idleTask) else resetIdle()
    }

    private fun render() {
        if (UiTheme.wareGui && wareSide != null) { renderWare(); return }
        val tabsBar = tabsRow ?: return
        val box = listBox ?: return
        setPanelFocusable(false)
        tabsBar.removeAllViews()
        val owner = License.isOwner(this)
        if (tab == "KEYS" && !owner) tab = "MODS"   // the Keys tab only ever exists for the owner key
        val names = (if (UiTheme.columns || UiTheme.meteorGui) listOf("MODS") else Category.values().map { it.name }) +
            (if (owner) listOf("KEYS") else emptyList()) + listOf("HUD", "CFG", "STYLE", "SPOTIFY")
        for (n in names) {
            val selected = n == tab
            val mt = UiTheme.meteorGui
            tabsBar.addView(label(tabGlyph(n) + "  " + tabTitle(n), 12f, if (selected) (if (mt) onAccent() else Color.BLACK) else dim).apply {
                setPadding(dp(14), dp(8), dp(14), dp(8))
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                background = if (mt) rounded(if (selected) accent else UiTheme.withAlpha(UiTheme.panelBg, UiTheme.panelOpacity), 5)
                             else rounded(if (selected) accent else UiTheme.withAlpha(cardBg, 255), 18)
                setOnClickListener { tab = n; render(); scroll?.scrollTo(0, 0) }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(6) }
            })
        }
        if (tab !in names) tab = names.first()
        cardSyncs.clear()
        box.removeAllViews()
        if (tab == "STYLE") {
            buildStyle(box)
        } else if (tab == "HUD") {
            buildHud(box)
        } else if (tab == "CFG") {
            buildCfg(box)
        } else if (tab == "KEYS") {
            buildKeys(box)
        } else if (tab == "SPOTIFY") {
            buildSpotify(box)
        } else if (tab == "MODS") {
            buildColumns(box)
        } else {
            val mods = Host.manager.modules.filter { it.category.name == tab }.sortedBy { it.name.lowercase() }
            if (mods.isEmpty()) box.addView(label("No modules in this category yet.", 13f, dim))
            box.addView(label(tabHint(tab), 11f, dim).apply { setPadding(dp(2), 0, 0, dp(8)) })
            mods.sortedByDescending { UiTheme.isFav(it.name) }.forEach { box.addView(moduleRow(it)) }
        }
        box.alpha = 0f
        box.animate().alpha(1f).setDuration(150).start()
    }

    private fun tabGlyph(n: String): String = when (n) {
        "MODS" -> "\u25A6"
        "RENDER" -> "\u25C9"
        "STORAGE" -> "\u25A3"
        "COMBAT" -> "\u2694"
        "DONUT" -> "\u25CE"
        "PLAYER" -> "\u263A"
        "CHAT" -> "\u2709"
        "PERF" -> "\u26A1"
        "SPOTIFY" -> "\u266B"
        "KEYS" -> "\u26BF"
        "HUD" -> "\u25A4"
        "CFG" -> "\u2630"
        else -> "\u2726"
    }


    // ---------------------------------------------------------------- Ware layout (sidebar + list)

    private var wareSide: LinearLayout? = null
    private var wareVer: TextView? = null
    private var wareTitle: TextView? = null
    private var wareSub: TextView? = null
    private var wareSearchHolder: LinearLayout? = null
    private var wareSearching = false
    private val wareSearchRefresh = Runnable { fillWareList() }

    private fun wareName(n: String): String = when (n) {
        "RENDER" -> "Visuals"
        "HUD" -> "Hud"
        "BINDS" -> "Binds"
        "CFG" -> "Configs"
        "STYLE" -> "Settings"
        else -> tabTitle(n)
    }

    private fun wareGlyph(n: String): String = when (n) {
        "BINDS" -> "\u2318"
        "STYLE" -> "\u2699"
        else -> tabGlyph(n)
    }

    private fun wareHint(n: String): String = when (n) {
        "RENDER" -> "ESP, X-ray, Freecam and visual tweaks"
        "STORAGE" -> "Chests, barrels, shulkers and spawners"
        "COMBAT" -> "Crystals, totems, aim and hit tuning"
        "DONUT" -> "DonutSMP tools: anchors, chunks, digging, pearls"
        "PLAYER" -> "Readouts and warnings about you"
        "CHAT" -> "Chat tools, alerts and sound filters"
        "PERF" -> "FPS boosters and lag finders"
        "HUD" -> "Module list, watermark and quick actions"
        "BINDS" -> "Floating on-screen buttons for your modules"
        "CFG" -> "Backups and saved configs"
        "STYLE" -> "Theme, layout and colors"
        "KEYS" -> "Keys and devices"
        "SPOTIFY" -> "Now playing and Spotify playback controls"
        else -> ""
    }

    private fun showWarePanel(animate: Boolean) {
        wareSearching = true
        search = ""
        val (sw, sh) = screen()
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        val match = LinearLayout.LayoutParams.MATCH_PARENT
        val w = (sw * 0.86f).toInt().coerceIn(dp(520), dp(940)).coerceAtMost(sw - dp(16))
        val bodyH = (sh - dp(84)).coerceIn(dp(190), dp(560))
        val sideW = if (w < dp(560)) dp(120) else dp(176)
        val anim = animate && UiTheme.menuAnim
        val line = UiTheme.withAlpha(0xFFFFFFFF.toInt(), 16)

        val root = object : FrameLayout(this) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean { resetIdle(); return super.dispatchTouchEvent(ev) }
        }.apply {
            background = rounded(UiTheme.withAlpha(UiTheme.panelBg, UiTheme.panelOpacity), UiTheme.corner).also {
                it.setStroke(dp(1), UiTheme.withAlpha(0xFFFFFFFF.toInt(), 22)); panelBgDrawable = it
            }
            clipToOutline = true
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val lp = params(w, WindowManager.LayoutParams.WRAP_CONTENT)
        lp.x = if (panelX >= 0) panelX.coerceIn(0, (sw - w).coerceAtLeast(0)) else ((sw - w) / 2).coerceAtLeast(0)
        lp.y = if (panelY >= 0) panelY.coerceIn(0, (sh - dp(120)).coerceAtLeast(0)) else dp(8)
        panelLp = lp

        // ---- header: logo + name, config pill, panic, click-through, search, close
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(8), dp(6), dp(8)) }
        header.addView(android.widget.ImageView(this).apply { setImageResource(R.drawable.ic_logo) },
            LinearLayout.LayoutParams(dp(28), dp(28)).apply { rightMargin = dp(9) })
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(label("ONYX CLIENT", 13f, UiTheme.textColor).apply {
            titleView = this; typeface = Typeface.DEFAULT_BOLD; letterSpacing = 0.08f
        })
        titles.addView(label("v" + appVersion(), 10f, dim).also { wareVer = it })
        header.addView(titles)
        header.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val cfgName = UiTheme.activeConfig
        header.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(5), dp(12), dp(5))
            background = rounded(UiTheme.withAlpha(cardBg, 255), 14)
            addView(View(this@OverlayService).apply {
                background = rounded(if (cfgName.isEmpty()) UiTheme.withAlpha(dim, 120) else 0xFF3DDC84.toInt(), 4, oval = true)
            }, LinearLayout.LayoutParams(dp(7), dp(7)).apply { rightMargin = dp(7) })
            addView(label(if (cfgName.isEmpty()) "No config" else cfgName, 11f, UiTheme.textColor))
            setOnClickListener { tab = "CFG"; wareSearching = false; search = ""; render() }
        }, LinearLayout.LayoutParams(wrap, wrap).apply { rightMargin = dp(4) })
        fun hdrIcon(glyph: String, color: Int, onClick: () -> Unit) = label(glyph, 17f, color).apply {
            setPadding(dp(9), dp(3), dp(9), dp(3)); setOnClickListener { onClick() }
        }
        header.addView(hdrIcon("\u23FB", 0xFFFF6B6B.toInt()) {
            val n = Host.manager.panic(); Host.save(); Host.addLog("Panic: $n module(s) switched off"); if (panel != null) render()
        })
        header.addView(hdrIcon("\u25D0", dim) { setPassThrough(true) })
        header.addView(hdrIcon("\uD83D\uDD0D", dim) {
            wareSearching = !wareSearching
            if (!wareSearching) search = ""
            render()
        })
        header.addView(hdrIcon("\u2715", dim) { hidePanel() })
        content.addView(header, LinearLayout.LayoutParams(match, wrap))
        content.addView(View(this).apply { setBackgroundColor(line) }, LinearLayout.LayoutParams(match, dp(1)))

        // ---- body: sidebar | list
        val body = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val side = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(8)) }
        wareSide = side
        body.addView(android.widget.ScrollView(this).apply { addView(side); isVerticalScrollBarEnabled = false },
            LinearLayout.LayoutParams(sideW, match))
        body.addView(View(this).apply { setBackgroundColor(line) }, LinearLayout.LayoutParams(dp(1), match))

        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(10), dp(12), dp(6)) }
        wareTitle = label("", 18f, UiTheme.textColor).apply { typeface = Typeface.DEFAULT_BOLD }
        wareSub = label("", 11f, dim).apply { setPadding(0, 0, 0, dp(8)) }
        right.addView(wareTitle); right.addView(wareSub)
        val searchHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wareSearchHolder = searchHolder
        right.addView(searchHolder)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        listBox = box
        val sv = android.widget.ScrollView(this).apply { addView(box); isVerticalScrollBarEnabled = false }
        scroll = sv
        right.addView(sv, LinearLayout.LayoutParams(match, 0, 1f))
        body.addView(right, LinearLayout.LayoutParams(0, match, 1f))
        content.addView(body, LinearLayout.LayoutParams(match, bodyH))

        root.addView(content, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))

        passThrough = false
        resetIdle()
        drag(header, lp, pressScale = false, target = root, onEnd = { panelX = lp.x; panelY = lp.y }) { }
        if (anim) { root.alpha = 0f; root.scaleX = 0.94f; root.scaleY = 0.94f }
        wm.addView(root, lp)
        if (anim) root.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(UiTheme.animMs.toLong()).setInterpolator(DecelerateInterpolator()).start()
        panel = root
        panelOpen = true
        render()
    }

    /** Sidebar, search box and list for the current page. */
    private fun renderWare() {
        if (wareSide == null) return
        setPanelFocusable(false)
        val owner = License.isOwner(this)
        val pages = listOf("HUD", "CFG", "STYLE") + (if (owner) listOf("KEYS") else emptyList())
        val settingsChildren = listOf("BINDS", "SPOTIFY")
        if (tab == "KEYS" && !owner) tab = Category.COMBAT.name
        if (tab !in pages && tab !in settingsChildren && Category.values().none { it.name == tab }) tab = Category.COMBAT.name

        if (Official.active && Category.values().firstOrNull { it.name == tab }?.let { c -> Host.manager.modules.none { it.category == c && vis(it) } } == true) tab = Category.PERF.name
        fillWareSide(pages)

        wareSearchHolder?.let { h ->
            h.removeAllViews()
            if (wareSearching) h.addView(searchBar(wareSearchRefresh))
        }
        fillWareList()
    }

    /** Rebuilds only the sidebar (page buttons + on-counts + header line). Called when a module is switched. */
    private fun fillWareSide(pagesIn: List<String>? = null) {
        val side = wareSide ?: return
        val pages = pagesIn ?: (listOf("HUD", "CFG", "STYLE") + (if (License.isOwner(this)) listOf("KEYS") else emptyList()))
        side.removeAllViews()
        side.addView(wareSection("FEATURES"))
        for (c in Category.values()) if (Host.manager.modules.any { it.category == c && vis(it) }) side.addView(wareNav(c.name))
        side.addView(wareSection("CLIENT"))
        for (p in pages) {
            side.addView(wareNav(p))
            if (p == "STYLE") {
                side.addView(wareSubNav("BINDS"))
                side.addView(wareSubNav("SPOTIFY"))
            }
        }
        val on = Host.manager.modules.count { it.enabled }
        wareVer?.text = "v" + appVersion() + "  \u00B7  " + on + " on"
    }

    /** In Official mode only the FPS modules are shown. */
    private fun vis(m: Module) = !Official.active || Official.allowed(m)

    private fun wareSection(text: String) = label(text, 10f, dim).apply {
        letterSpacing = 0.12f
        setPadding(dp(8), dp(6), 0, dp(4))
    }

    private fun wareNav(n: String): View {
        val searchingNow = wareSearching && search.isNotBlank()
        val sel = n == tab && !searchingNow
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = if (sel) GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(UiTheme.withAlpha(accent, 38))
                setStroke(dp(1), UiTheme.withAlpha(accent, 110))
            } else null
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(2) }
            setOnClickListener {
                tab = n; wareSearching = false; search = ""
                render(); scroll?.scrollTo(0, 0)
            }
        }
        row.addView(label(wareGlyph(n), 14f, if (sel) accent else dim).apply { minWidth = dp(22) })
        row.addView(label(wareName(n), 12.5f, if (sel) accent else dim).apply {
            typeface = if (sel) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val cat = Category.values().firstOrNull { it.name == n }
        val inCat = if (cat == null) emptyList() else Host.manager.modules.filter { it.category == cat && vis(it) }
        val count = inCat.count { it.enabled }
        if (inCat.isNotEmpty()) row.addView(label(if (count > 0) "$count/${inCat.size}" else inCat.size.toString(), 10f, if (count > 0) UiTheme.textColor else dim).apply {
            typeface = if (count > 0) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            setPadding(dp(6), dp(1), dp(6), dp(1))
            background = if (count > 0) rounded(UiTheme.withAlpha(accent, 70), 6) else null
        })
        return row
    }

    /** Nested Settings destinations for Spotify controls and mobile touch binds. */
    private fun wareSubNav(n: String): View = label(
        (if (n == "SPOTIFY") "\u266B  " else "\u2318  ") + wareName(n),
        11f, if (tab == n) accent else dim
    ).apply {
        setPadding(dp(34), dp(7), dp(6), dp(7))
        background = if (tab == n) rounded(UiTheme.withAlpha(accent, 24), 7) else null
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = dp(1) }
        setOnClickListener { tab = n; wareSearching = false; search = ""; render(); scroll?.scrollTo(0, 0) }
    }

    /** Title, subtitle and the list of the current page (also called while you type in the search box). */
    private fun fillWareList() {
        val box = listBox ?: return
        cardSyncs.clear()
        box.removeAllViews()
        val q = search.trim().lowercase()
        if (wareSearching && q.isNotEmpty()) {
            val hits = Host.manager.modules.filter { vis(it) && it.name.lowercase().contains(q) }.sortedBy { it.name.lowercase() }
            wareTitle?.text = "Search"
            wareSub?.text = "${hits.size} result(s) for \"${search.trim()}\""
            if (hits.isEmpty()) box.addView(label("No module matches.", 13f, dim))
            hits.forEach { box.addView(wareRow(it)) }
            return
        }
        wareTitle?.text = wareName(tab)
        wareSub?.text = wareHint(tab)
        val cat = Category.values().firstOrNull { it.name == tab }
        when {
            cat != null -> {
                val mods = Host.manager.modules.filter { it.category == cat && vis(it) }
                    .sortedWith(compareByDescending<Module> { UiTheme.isFav(it.name) }.thenBy { it.name.lowercase() })
                if (mods.isEmpty()) box.addView(label("No modules in this category yet.", 13f, dim))
                mods.forEach { box.addView(wareRow(it)) }
            }
            tab == "HUD" -> buildHud(box)
            tab == "BINDS" -> buildBinds(box)
            tab == "CFG" -> buildCfg(box)
            tab == "STYLE" -> buildStyle(box)
            tab == "KEYS" -> buildKeys(box)
            tab == "SPOTIFY" -> buildSpotify(box)
        }
        box.alpha = 0f
        box.animate().alpha(1f).setDuration(140).start()
    }

    /** Mobile-first binds: assign a draggable on-screen touch button to any module. */
    private fun buildBinds(box: LinearLayout) {
        val intro = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(11), dp(12), dp(11))
            background = rounded(UiTheme.withAlpha(accent, 22), 11)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(10) }
        }
        intro.addView(label("MOBILE QUICK BINDS", 11f, accent).apply { typeface = Typeface.DEFAULT_BOLD; letterSpacing = 0.08f })
        intro.addView(label("Add touch buttons for Minecraft mobile. Turn a module on here to create its floating button, then drag the button anywhere on your screen. Tap it in-game to toggle that module.", 11f, dim).apply { setPadding(0, dp(5), 0, 0) })
        box.addView(intro)
        Host.manager.modules.filter { vis(it) }
            .sortedWith(compareByDescending<Module> { UiTheme.isBound(it.name) }.thenBy { it.name.lowercase() })
            .forEach { m ->
                val row = LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(8), dp(10), dp(8))
                    background = rounded(cardBg, 10)
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                        .apply { bottomMargin = dp(5) }
                }
                val copy = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                copy.addView(label(m.name, 13f, UiTheme.textColor).apply { typeface = Typeface.DEFAULT_BOLD })
                copy.addView(label(if (UiTheme.isBound(m.name)) "Touch button added" else "No touch button", 10f, dim))
                row.addView(copy)
                row.addView(Switch(this).apply {
                    isChecked = UiTheme.isBound(m.name)
                    tint(this)
                    setOnCheckedChangeListener { _, on ->
                        setBound(m, on)
                        (copy.getChildAt(1) as? TextView)?.text = if (on) "Touch button added" else "No touch button"
                    }
                })
                box.addView(row)
            }
    }


    /** Standalone Spotify page with artwork and transport controls. */
    private fun buildSpotify(box: LinearLayout) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(cardBg, 12)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(14); bottomMargin = dp(8) }
        }
        card.addView(label("SPOTIFY", 12f, accent).apply { typeface = Typeface.DEFAULT_BOLD })
        val artwork = android.widget.ImageView(this).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            background = rounded(UiTheme.withAlpha(accent, 30), 10)
            layoutParams = LinearLayout.LayoutParams(dp(144), dp(144)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(10); bottomMargin = dp(10)
            }
        }
        card.addView(artwork)
        val track = label("Checking Spotify…", 13f, UiTheme.textColor).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(10))
        }
        card.addView(track)

        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        var playPauseButton: TextView? = null
        fun actionButton(caption: String, action: () -> Unit): TextView = label(caption, 18f, UiTheme.textColor).apply {
            gravity = Gravity.CENTER
            background = rounded(UiTheme.withAlpha(accent, 35), 9)
            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(6) }
            isClickable = true
            isFocusable = true
            setOnClickListener { action(); track.text = SpotifyControls.trackText(this@OverlayService); playPauseButton?.text = if (SpotifyControls.isPlaying(this@OverlayService)) "Ⅱ" else "▶" }
        }
        controls.addView(actionButton("|◀") { SpotifyControls.previous(this) })
        val playPauseView = actionButton("▶") { SpotifyControls.toggle(this) }
        playPauseButton = playPauseView
        controls.addView(playPauseView)
        controls.addView(actionButton("▶|") { SpotifyControls.next(this) }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = 0
        })
        card.addView(controls)

        // jump inside the song + how far along it is
        val clock = label("", 12f, dim).apply { gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(4)) }
        card.addView(clock)
        val seekRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun seekButton(caption: String, deltaMs: Long, last: Boolean = false): TextView = label(caption, 14f, UiTheme.textColor).apply {
            gravity = Gravity.CENTER
            background = rounded(UiTheme.withAlpha(accent, 25), 9)
            layoutParams = LinearLayout.LayoutParams(0, dp(34), 1f).apply { if (!last) marginEnd = dp(6) }
            isClickable = true
            isFocusable = true
            setOnClickListener { SpotifyControls.seekBy(this@OverlayService, deltaMs) }
        }
        seekRow.addView(seekButton("\u221210s", -10_000L))
        seekRow.addView(seekButton("+10s", 10_000L, last = true))
        card.addView(seekRow)

        val access = label("Enable Spotify access", 12f, accent).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(2))
            isClickable = true
            isFocusable = true
            setOnClickListener { SpotifyControls.openAccessSettings(this@OverlayService) }
        }
        card.addView(access)

        val refresh = object : Runnable {
            override fun run() {
                if (!card.isAttachedToWindow) return
                track.text = SpotifyControls.trackText(this@OverlayService)
                artwork.setImageBitmap(SpotifyControls.albumArt(this@OverlayService))
                playPauseButton?.text = if (SpotifyControls.isPlaying(this@OverlayService)) "Ⅱ" else "▶"
                access.visibility = if (SpotifyControls.hasAccess(this@OverlayService)) View.GONE else View.VISIBLE
                SpotifyControls.snapshot(this@OverlayService)?.let { sn ->
                    fun t(ms: Long) = "%d:%02d".format((ms / 1000) / 60, (ms / 1000) % 60)
                    clock.text = if (sn.durationMs > 0) "${t(sn.positionNow())} / ${t(sn.durationMs)}" else t(sn.positionNow())
                } ?: run { clock.text = "" }
                card.postDelayed(this, 1800)
            }
        }
        card.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { v.post(refresh) }
            override fun onViewDetachedFromWindow(v: View) { v.removeCallbacks(refresh) }
        })
        box.addView(card)

        // ---- Spotify in the game ----
        val opts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(12))
            background = rounded(cardBg, 12)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(8) }
        }
        opts.addView(label("LYRICS IN THE SKY", 12f, accent).apply { typeface = Typeface.DEFAULT_BOLD })
        opts.addView(label("Synced lyrics, built up word by word. Sky: a board high in the sky that shows while you look up. Around you: each word appears as it is sung and stays where it appeared while you turn. Screen: subtitles at the bottom. Drawn over the game, so it works with any sky. Needs internet (lyrics come from lrclib.net) and the ESP \"fov\" set to your game's FOV. Word timing is estimated from each line's time.", 11f, dim).apply { setPadding(0, dp(4), 0, dp(2)) })
        opts.addView(styleSwitch("Show lyrics", { UiTheme.skyLyrics }, { UiTheme.skyLyrics = it }))
        opts.addView(label("Mode", 13f, dim).apply { setPadding(0, dp(8), 0, 0) })
        opts.addView(chipRow(SkyLyricsView.MODE_NAMES, UiTheme.skyMode) { UiTheme.skyMode = it })
        opts.addView(label("Colours", 13f, dim).apply { setPadding(0, dp(8), 0, 0) })
        opts.addView(chipRow(SkyLyricsView.PALETTE_NAMES, UiTheme.skyPalette) { UiTheme.skyPalette = it })
        opts.addView(label("Font", 13f, dim).apply { setPadding(0, dp(8), 0, 0) })
        opts.addView(chipRow(SkyLyricsView.FONT_NAMES, UiTheme.skyFont) { UiTheme.skyFont = it })
        opts.addView(styleSwitch("Build up word by word", { UiTheme.skyWordByWord }, { UiTheme.skyWordByWord = it }))
        opts.addView(styleSlider("Look up at least (Sky mode)", 5, 80, { UiTheme.skyLookAngle }, { UiTheme.skyLookAngle = it }, "\u00B0"))
        opts.addView(styleSlider("Height in the sky (Around you floats at about half)", 20, 85, { UiTheme.skyElevation }, { UiTheme.skyElevation = it }, "\u00B0"))
        opts.addView(styleSlider("Text size", 10, 48, { UiTheme.skyTextSize }, { UiTheme.skyTextSize = it }))
        opts.addView(styleSlider("Lyrics timing (\u2212 earlier, + later)", -2000, 2000, { UiTheme.skyOffsetMs }, { UiTheme.skyOffsetMs = it }, " ms"))
        opts.addView(styleSwitch("Stay where it appeared (Sky mode; off = follows your view)", { UiTheme.skyPinned }, { UiTheme.skyPinned = it }))
        opts.addView(styleSwitch("Show previous and next line (Sky and Screen)", { UiTheme.skyNextLine }, { UiTheme.skyNextLine = it }))
        opts.addView(styleSwitch("Dark outline (easier to read on a bright sky)", { UiTheme.skyShadow }, { UiTheme.skyShadow = it }))
        opts.addView(label("SKYBOX", 12f, accent).apply { typeface = Typeface.DEFAULT_BOLD; setPadding(0, dp(14), 0, 0) })
        opts.addView(label("The real sky is changed by a texture pack, not by this overlay: open the Texture packs page and install one of the Sky packs (Night, Sunset, Aurora, Nebula, Void), then switch it on in Minecraft's Settings > Global Resources. It replaces the Overworld sky for the whole game, so the lyrics hang in front of it.", 11f, dim).apply { setPadding(0, dp(4), 0, dp(2)) })
        opts.addView(label("ON SCREEN", 12f, accent).apply { typeface = Typeface.DEFAULT_BOLD; setPadding(0, dp(14), 0, 0) })
        opts.addView(styleSwitch("Now playing in the corner (title, artist, time)", { UiTheme.nowPlayingHud }, { UiTheme.nowPlayingHud = it }))
        box.addView(opts)
    }

    /** One module: name + description, a favourite star, a chevron for its settings and the on/off switch. */
    private fun wareRow(m: Module): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(5) }
        }
        val details = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(14), 0, dp(14), dp(10))
        }
        val statusView = label("", 12f, dim).apply { setPadding(0, dp(6), 0, 0) }
        val refresh = { statusView.text = m.status().joinToString("\n") }
        val tickStatus = object : Runnable {
            override fun run() {
                if (details.visibility == View.VISIBLE && details.isAttachedToWindow) {
                    refresh()
                    details.postDelayed(this, 1000)
                }
            }
        }

        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(13), dp(8), dp(13)) }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(label(m.name, 16f, UiTheme.textColor).apply { typeface = Typeface.DEFAULT_BOLD })
        texts.addView(label(ModuleInfo.describe(m.name, m.settings.size), 11f, dim))

        val star = label(if (UiTheme.isFav(m.name)) "\u2605" else "\u2606", 16f, if (UiTheme.isFav(m.name)) accent else dim).apply {
            setPadding(dp(8), dp(2), dp(8), dp(2))
        }
        // Dedicated per-module settings button; opens the module's real setting controls below.
        val settingsButton = label("\u2699", 18f, accent).apply {
            setPadding(dp(8), dp(2), dp(8), dp(2))
            contentDescription = "Settings for ${m.name}"
            background = rounded(UiTheme.withAlpha(accent, 24), 7)
        }

        val knob = View(this).apply {
            layoutParams = FrameLayout.LayoutParams(dp(16), dp(16)).apply { gravity = Gravity.CENTER_VERTICAL; leftMargin = dp(2) }
        }
        val track = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(dp(38), dp(20)).apply { gravity = Gravity.CENTER }
            addView(knob)
        }
        val trackBox = FrameLayout(this).apply {
            setPadding(dp(6), dp(8), dp(6), dp(8))
            addView(track)
        }

        var shown = !m.enabled
        val style = {
            val on = m.enabled
            shown = on
            card.background = (if (on) GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(UiTheme.withAlpha(accent, 52), UiTheme.withAlpha(cardBg, 255))) else GradientDrawable()).apply {
                cornerRadius = dp(10).toFloat()
                if (!on) setColor(UiTheme.withAlpha(cardBg, 255))
                setStroke(dp(1), if (on) UiTheme.withAlpha(accent, 120) else UiTheme.withAlpha(0xFFFFFFFF.toInt(), 10))
            }
            track.background = rounded(if (on) accent else UiTheme.withAlpha(dim, 70), 10)
            knob.background = rounded(if (on) onAccent() else Color.WHITE, 8, oval = true)
            knob.animate().translationX(if (on) dp(18).toFloat() else 0f).setDuration(120).start()
        }
        style()

        fun toggleDetails() {
            val opening = details.visibility == View.GONE
            details.animate().cancel()
            if (opening) {
                details.visibility = View.VISIBLE
                details.alpha = 0f
                details.translationY = -dp(5).toFloat()
                details.animate().alpha(1f).translationY(0f).setDuration(190)
                    .setInterpolator(DecelerateInterpolator()).start()
                settingsButton.animate().rotation(90f).setDuration(190).start()
                refresh()
                details.postDelayed(tickStatus, 1000)
            } else {
                details.animate().alpha(0f).translationY(-dp(4).toFloat()).setDuration(150)
                    .withEndAction {
                        details.visibility = View.GONE
                        details.alpha = 1f
                        details.translationY = 0f
                    }.start()
                settingsButton.animate().rotation(0f).setDuration(170).start()
                details.removeCallbacks(tickStatus)
            }
        }
        trackBox.setOnClickListener { m.toggle(); Host.save(); style(); fillWareSide() }
        texts.setOnClickListener { toggleDetails() }
        settingsButton.setOnClickListener { toggleDetails() }
        star.setOnClickListener {
            UiTheme.toggleFav(m.name)
            val fav = UiTheme.isFav(m.name)
            star.text = if (fav) "\u2605" else "\u2606"
            star.setTextColor(if (fav) accent else dim)
        }

        // keeps the row in sync when the module is toggled from a floating bind button or a chat command
        cardSyncs += { if (card.isAttachedToWindow && m.enabled != shown) style() }

        top.addView(texts)
        top.addView(star)
        top.addView(settingsButton)
        top.addView(trackBox)
        card.addView(top)
        moduleDetails(m, details, statusView)
        card.addView(details)
        return card
    }

    // ---------------------------------------------------------------- Krypton-style columns

    /** Every category as its own column, side by side (scroll sideways). Tap a row = on/off, tap the dots = settings. */
    private var search = ""
    private val searchRefresh = Runnable {
        (listBox?.getChildAt(1) as? LinearLayout)?.let { cardSyncs.clear(); it.removeAllViews(); fillModules(it) }
    }

    private fun buildColumns(box: LinearLayout) {
        box.addView(searchBar())
        val holder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(holder)
        fillModules(holder)
    }

    private fun fillModules(holder: LinearLayout) { if (UiTheme.meteorGui) fillMeteor(holder) else fillColumns(holder) }

    /** Search box above the module columns. The menu window is normally not focusable, so it becomes focusable only while you type. */
    private fun searchBar(refresh: Runnable = searchRefresh): View {
        val edit = android.widget.EditText(this).apply {
            setText(search)
            hint = "Search modules"
            setHintTextColor(UiTheme.withAlpha(dim, 160))
            setTextColor(UiTheme.textColor)
            textSize = 12f * UiTheme.textPct / 100f
            isSingleLine = true
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = rounded(UiTheme.withAlpha(cardBg, 235), 8)
        }
        edit.setOnTouchListener { v, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) setPanelFocusable(true)
            if (e.actionMasked == MotionEvent.ACTION_UP) {
                v.requestFocus()
                (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .showSoftInput(v, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }
            false
        }
        edit.setOnFocusChangeListener { _, has -> if (!has) setPanelFocusable(false) }
        edit.setOnEditorActionListener { v, _, _ ->
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .hideSoftInputFromWindow(v.windowToken, 0)
            v.clearFocus()
            setPanelFocusable(false)
            true
        }
        edit.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) {
                search = e?.toString() ?: ""
                ui.removeCallbacks(refresh)
                ui.postDelayed(refresh, 150)   // rebuild once you pause, not on every letter
            }
        })
        return LinearLayout(this).apply {
            setPadding(0, 0, 0, dp(6))
            addView(edit, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun setPanelFocusable(on: Boolean) {
        val p = panel ?: return
        val lp = panelLp ?: return
        val isFocusable = (lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0
        if (isFocusable == on) return
        lp.flags = if (on) lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
                   else lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        runCatching { wm.updateViewLayout(p, lp) }
    }

    /** The columns (or a single result list while searching). */
    private fun fillColumns(holder: LinearLayout) {
        // Small columns that always fit the menu: as many per row as the width allows, the rest wrap to the next row.
        // Nothing here scrolls sideways any more (the list scrolls up/down as before).
        val (sw, _) = screen()
        val panelW = (panelLp?.width ?: 0).let { if (it > 0) it else sw - dp(16) }
        val avail = (panelW - dp(28) - dp(66) - dp(4)).coerceAtLeast(dp(110))
        val gap = dp(6)
        val minCol = dp(UiTheme.colMin)
        val perRow = ((avail + gap) / (minCol + gap)).coerceIn(1, 8)
        val q = search.trim().lowercase()
        val all = Host.manager.modules
        val groups = ArrayList<Pair<String, List<Module>>>()
        if (q.isNotEmpty()) {
            val hits = all.filter { it.name.lowercase().contains(q) }.sortedBy { it.name.lowercase() }
            groups += "\u2315 RESULTS" to hits
        } else {
            val favs = UiTheme.favs()
            val fm = all.filter { it.name in favs }.sortedBy { it.name.lowercase() }
            if (fm.isNotEmpty()) groups += "\u2605 FAVORITES" to fm
            for (c in Category.values()) {
                val mods = all.filter { it.category == c }.sortedBy { it.name.lowercase() }
                if (mods.isNotEmpty()) groups += (tabGlyph(c.name) + " " + tabTitle(c.name).uppercase()) to mods
            }
        }
        if (groups.isEmpty() || groups.all { it.second.isEmpty() }) {
            holder.addView(label("No module matches \"$search\".", 12f, dim))
            return
        }
        for (chunk in groups.chunked(perRow)) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
            for ((n, g) in chunk.withIndex()) {
                row.addView(column(g.first, g.second), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { rightMargin = if (n < perRow - 1) gap else 0 })
            }
            for (n in chunk.size until perRow) {   // keep the last row's columns the same width as the others
                row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { rightMargin = if (n < perRow - 1) gap else 0 })
            }
            holder.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = gap })
        }
    }

    // ---------------------------------------------------------------- Meteor-style windows

    /** One category = one dark window with a centred title, side by side (scroll sideways). Tap = on/off, + = settings. */
    private fun fillMeteor(holder: LinearLayout) {
        val q = search.trim().lowercase()
        val all = Host.manager.modules
        val groups = ArrayList<Pair<String, List<Module>>>()
        if (q.isNotEmpty()) {
            groups += "Search" to all.filter { it.name.lowercase().contains(q) }.sortedBy { it.name.lowercase() }
        } else {
            val favs = UiTheme.favs()
            val fm = all.filter { it.name in favs }.sortedBy { it.name.lowercase() }
            if (fm.isNotEmpty()) groups += "Favorites" to fm
            for (c in Category.values()) {
                val mods = all.filter { it.category == c }.sortedBy { it.name.lowercase() }
                if (mods.isNotEmpty()) groups += tabTitle(c.name) to mods
            }
        }
        if (groups.isEmpty() || groups.all { it.second.isEmpty() }) {
            holder.addView(label("No module matches \"$search\".", 12f, dim))
            return
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
        for ((title, mods) in groups) {
            row.addView(meteorWindow(title, mods),
                LinearLayout.LayoutParams(dp(176), LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8) })
        }
        holder.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(row)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    /** Same colour, every channel multiplied by [f] (keeps the alpha). */
    private fun shade(c: Int, f: Float): Int = Color.argb(
        Color.alpha(c),
        (Color.red(c) * f).toInt().coerceIn(0, 255),
        (Color.green(c) * f).toInt().coerceIn(0, 255),
        (Color.blue(c) * f).toInt().coerceIn(0, 255),
    )

    /** "undergroundBelowY" -> "Underground Below Y" (setting names are shown to people, not to the code). */
    private fun prettyName(n: String): String {
        val sb = StringBuilder()
        for ((i, ch) in n.withIndex()) {
            if (i == 0) sb.append(ch.uppercaseChar())
            else {
                if (ch.isUpperCase() && !n[i - 1].isUpperCase()) sb.append(' ')
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun meteorWindow(title: String, mods: List<Module>): View {
        val key = "m:$title"
        val win = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(5).toFloat()
                setColor(UiTheme.withAlpha(UiTheme.panelBg, UiTheme.panelOpacity))
                setStroke(dp(1), UiTheme.withAlpha(0xFFFFFFFF.toInt(), 18))
            }
            clipToOutline = true
        }
        val headText = {
            val on = mods.count { it.enabled }
            title + (if (UiTheme.showCounts) "  $on/${mods.size}" else "")
        }
        val head = label(headText(), 13f, UiTheme.textColor).apply {
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(9), dp(8), dp(9))
            setBackgroundColor(shade(UiTheme.panelBg, 0.55f))
        }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.visibility = if (UiTheme.collapsible && key in collapsed) View.GONE else View.VISIBLE
        head.setOnClickListener {
            if (UiTheme.collapsible) {
                if (!collapsed.add(key)) collapsed.remove(key)
                body.visibility = if (key in collapsed) View.GONE else View.VISIBLE
            }
        }
        cardSyncs += {
            if (head.isAttachedToWindow) {
                val t = headText()
                if (head.text.toString() != t) head.text = t
            }
        }
        win.addView(head, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        win.addView(View(this).apply { setBackgroundColor(UiTheme.withAlpha(accent, 200)) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(2)))
        win.addView(body)
        mods.forEach { body.addView(meteorModule(it)) }
        return win
    }

    /** A module button like Meteor's: tap = on/off (accent fill), "+" = its settings open right underneath, long-press = favourite. */
    private fun meteorModule(m: Module): View {
        val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(UiTheme.rowPad + 2), dp(2), dp(UiTheme.rowPad + 2))
        }
        val title = label(if (UiTheme.upperNames) m.name.uppercase() else m.name, 12.5f).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val plus = label("+", 15f, dim).apply {
            setPadding(dp(12), dp(0), dp(12), dp(0))
            typeface = Typeface.DEFAULT_BOLD
        }

        val details = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(4), dp(10), dp(8))
            setBackgroundColor(shade(UiTheme.panelBg, 0.6f))
        }
        val detailsWrap = LinearLayout(this).apply { visibility = View.GONE }
        detailsWrap.addView(View(this).apply { setBackgroundColor(UiTheme.withAlpha(accent, 200)) },
            LinearLayout.LayoutParams(dp(2), LinearLayout.LayoutParams.MATCH_PARENT))
        detailsWrap.addView(details, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val statusView = label("", 10f, dim).apply { setPadding(0, dp(4), 0, 0) }
        val refresh = { statusView.text = m.status().joinToString("\n") }
        val tickStatus = object : Runnable {
            override fun run() {
                if (detailsWrap.visibility == View.VISIBLE && detailsWrap.isAttachedToWindow) { refresh(); detailsWrap.postDelayed(this, 1000) }
            }
        }

        var shown = !m.enabled
        val style = {
            val on = m.enabled
            shown = on
            top.background = if (on) GradientDrawable().apply { setColor(UiTheme.withAlpha(accent, 85)) } else null
            title.setTextColor(if (on) onAccent() else UiTheme.withAlpha(UiTheme.textColor, 82))
            plus.setTextColor(if (on) onAccent() else dim)
        }
        style()

        top.setOnClickListener { m.toggle(); Host.save(); style() }
        top.setOnLongClickListener { UiTheme.toggleFav(m.name); true }
        plus.setOnClickListener {
            if (detailsWrap.visibility == View.GONE) {
                detailsWrap.visibility = View.VISIBLE
                plus.text = "\u2212"
                refresh()
                detailsWrap.postDelayed(tickStatus, 1000)
            } else {
                detailsWrap.visibility = View.GONE
                plus.text = "+"
            }
        }
        cardSyncs += { if (cell.isAttachedToWindow && m.enabled != shown) style() }

        top.addView(title)
        top.addView(plus)
        cell.addView(top)

        details.addView(checkRow("Floating button", UiTheme.isBound(m.name)) { setBound(m, it) })
        details.addView(checkRow("Favorite", UiTheme.isFav(m.name)) { UiTheme.toggleFav(m.name) })
        for (st in m.settings) {
            if (st is Setting.Bool) details.addView(checkRow(st.name, st.value) { st.value = it })
            else details.addView(settingRow(st))
        }
        if (m.settings.isNotEmpty()) details.addView(smallButton("Reset settings") {
            m.resetSettings(); Host.save(); rebuildPanel()
        }.apply { (layoutParams as LinearLayout.LayoutParams).topMargin = dp(8) })
        details.addView(statusView)
        cell.addView(detailsWrap)
        return cell
    }

    /** Meteor's checkbox row: name on the left, a small square on the right. */
    private fun checkRow(name: String, initial: Boolean, onChange: (Boolean) -> Unit): View {
        var on = initial
        val line = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(5), 0, dp(5))
        }
        line.addView(label(prettyName(name), 12f, UiTheme.withAlpha(UiTheme.textColor, 88)).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val box = label("", 11f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
        }
        val paint = {
            box.text = if (on) "\u2713" else ""
            box.setTextColor(onAccent())
            box.background = GradientDrawable().apply {
                cornerRadius = dp(3).toFloat()
                if (on) setColor(accent) else { setColor(Color.TRANSPARENT); setStroke(dp(1), UiTheme.withAlpha(dim, 65)) }
            }
        }
        paint()
        line.setOnClickListener { on = !on; paint(); onChange(on) }
        line.addView(box)
        return line
    }

    /** Folded columns (tap a column title). Kept while the menu is rebuilt. */
    private val collapsed = HashSet<String>()

    /** Readable text colour on top of the accent colour (black on light accents, white on dark ones). */
    private fun onAccent(): Int {
        val c = accent
        val lum = 0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)
        return if (lum > 150) Color.BLACK else Color.WHITE
    }

    private fun column(title: String, mods: List<Module>): View {
        val model = UiTheme.guiModel
        val white = 0xFFFFFFFF.toInt()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(UiTheme.colCorner).toFloat()
                when (model) {
                    1 -> { setColor(Color.TRANSPARENT); setStroke(dp(1), UiTheme.withAlpha(accent, 70)) }                  // Outline
                    2 -> { setColor(UiTheme.withAlpha(white, 9)); setStroke(dp(1), UiTheme.withAlpha(white, 16)) }          // Glass
                    3 -> { setColor(UiTheme.withAlpha(0xFF000000.toInt(), 55)); setStroke(dp(2), UiTheme.withAlpha(accent, 85)) } // Neon
                    4 -> { setColor(cardBg) }                                                                              // Solid
                    5 -> { setColor(Color.TRANSPARENT) }                                                                   // Minimal
                    else -> { setColor(UiTheme.withAlpha(cardBg, 235)); setStroke(dp(1), UiTheme.withAlpha(dim, 28)) }    // Flat
                }
            }
        }
        val head = label("", 10f, accent).apply {
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.08f
            setPadding(dp(8), dp(7), dp(6), dp(6))
        }
        val headText = {
            val on = mods.count { it.enabled }
            title + (if (UiTheme.showCounts) "  $on/${mods.size}" else "") +
                (if (UiTheme.collapsible) (if (title in collapsed) "  \u25B8" else "  \u25BE") else "")
        }
        head.text = headText()
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.visibility = if (UiTheme.collapsible && title in collapsed) View.GONE else View.VISIBLE
        head.setOnClickListener {
            if (UiTheme.collapsible) {
                if (!collapsed.add(title)) collapsed.remove(title)
                body.visibility = if (title in collapsed) View.GONE else View.VISIBLE
                head.text = headText()
            }
        }
        cardSyncs += {
            if (head.isAttachedToWindow) {
                val t = headText()
                if (head.text.toString() != t) { head.text = t }
            }
        }
        col.addView(head)
        col.addView(View(this).apply { setBackgroundColor(UiTheme.withAlpha(accent, if (model == 5) 40 else 90)) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(if (model == 3) 2 else 1)))
        col.addView(body)
        mods.forEachIndexed { i, m ->
            body.addView(moduleCell(m))
            if (UiTheme.dividers && i < mods.size - 1) {
                body.addView(View(this).apply { setBackgroundColor(UiTheme.withAlpha(dim, 14)) },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)))
            }
        }
        return col
    }

    /** Compact row: name + square toggle. The dots open settings right under the row. */
    private fun moduleCell(m: Module): View {
        val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val details = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(8), 0, dp(8), dp(6))
        }
        val statusView = label("", 10f, dim).apply { setPadding(0, dp(4), 0, 0) }
        val refresh = { statusView.text = m.status().joinToString("\n") }
        val tickStatus = object : Runnable {
            override fun run() {
                if (details.visibility == View.VISIBLE && details.isAttachedToWindow) { refresh(); details.postDelayed(this, 1000) }
            }
        }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(UiTheme.rowPad), dp(1), dp(UiTheme.rowPad)) }
        val title = label(if (UiTheme.upperNames) m.name.uppercase() else m.name, 10.5f).apply {
            if (UiTheme.boldNames) typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val more = label("\u22EE", 13f, dim).apply { setPadding(dp(6), dp(2), dp(6), dp(2)) }
        val sq = View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(6) } }
        val sqLp = { w: Int, h: Int -> LinearLayout.LayoutParams(dp(w), dp(h)).apply { rightMargin = dp(6) } }

        var shown = !m.enabled
        val style = {
            val on = m.enabled
            shown = on
            val model = UiTheme.guiModel
            top.background = when (model) {
                1 -> if (on) GradientDrawable().apply { cornerRadius = dp(6).toFloat(); setColor(Color.TRANSPARENT); setStroke(dp(1), UiTheme.withAlpha(accent, 90)) } else null
                2 -> if (on) rounded(UiTheme.withAlpha(0xFFFFFFFF.toInt(), 14), 6) else null
                3 -> if (on) rounded(UiTheme.withAlpha(accent, 40), 6) else null
                4 -> if (on) rounded(accent, 6) else null
                5 -> null
                else -> if (on) rounded(UiTheme.withAlpha(accent, 34), 6) else null
            }
            val mark = if (model == 4) onAccent() else accent
            val shape = GradientDrawable()
            when (UiTheme.toggleStyle) {
                1 -> { shape.shape = GradientDrawable.OVAL; sq.layoutParams = sqLp(10, 10) }                 // Dot
                2 -> { shape.cornerRadius = dp(6).toFloat(); sq.layoutParams = sqLp(20, 10) }                // Pill
                3 -> { shape.cornerRadius = dp(2).toFloat(); sq.layoutParams = sqLp(3, 14) }                 // Bar
                else -> { shape.cornerRadius = dp(3).toFloat(); sq.layoutParams = sqLp(10, 10) }             // Square
            }
            if (on) shape.setColor(mark) else { shape.setColor(Color.TRANSPARENT); shape.setStroke(dp(1), UiTheme.withAlpha(dim, 150)) }
            sq.background = shape
            title.setTextColor(if (on) (if (model == 4) onAccent() else if (model == 3) accent else UiTheme.textColor) else dim)
        }
        style()
        top.setOnClickListener { m.toggle(); Host.save(); style() }
        top.setOnLongClickListener { UiTheme.toggleFav(m.name); true }      // long-press = favourite
        more.setOnClickListener {
            if (details.visibility == View.GONE) {
                details.visibility = View.VISIBLE
                refresh()
                details.postDelayed(tickStatus, 1000)
            } else details.visibility = View.GONE
        }
        cardSyncs += { if (cell.isAttachedToWindow && m.enabled != shown) style() }

        top.addView(title)
        top.addView(more)
        top.addView(sq)
        cell.addView(top)
        details.addView(switchRow("Floating button", UiTheme.isBound(m.name)) { setBound(m, it) })
        details.addView(switchRow("\u2605 Favorite", UiTheme.isFav(m.name)) { UiTheme.toggleFav(m.name) })
        m.settings.forEach { details.addView(settingRow(it)) }
        if (m.settings.isNotEmpty()) details.addView(smallButton("Reset settings") {
            m.resetSettings(); Host.save(); rebuildPanel()
        }.apply { (layoutParams as LinearLayout.LayoutParams).topMargin = dp(8) })
        details.addView(statusView)
        cell.addView(details)
        return cell
    }

    private fun tabHint(n: String): String = when (n) {
        "RENDER" -> "ESP, X-ray, Freecam and visual tweaks."
        "STORAGE" -> "Storage ESP: chests, barrels, shulkers, spawners, with its own lines and range."
        "COMBAT" -> "PvP helpers. Some send real packets and can be detected."
        "DONUT" -> "DonutSMP tools: anchor ESP, sus chunks, digging, pearls."
        "PLAYER" -> "HUD readouts and warnings about you."
        "CHAT" -> "Chat tools, alerts and sound filters."
        "PERF" -> "FPS boosters and lag finders."
        else -> ""
    } + " Tap a row to switch on, \u2699 for settings."

    private fun tabTitle(n: String): String = when (n) {
        "MODS" -> "Modules"
        "PERF" -> "Performance"
        "DONUT" -> "Donut"
        "KEYS" -> "Keys"
        "SPOTIFY" -> "Spotify"
        "HUD" -> "HUD"
        "CFG" -> "Config"
        else -> n.lowercase().replaceFirstChar { it.uppercase() }
    }

    // ---------------------------------------------------------------- module cards

    /** Flat card: tap the row to switch the module on/off, tap the gear for its settings. */
    private fun moduleRow(m: Module): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        val details = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(14), 0, dp(14), dp(10))
        }
        val statusView = label("", 12f, dim).apply { setPadding(0, dp(6), 0, 0) }
        val refresh = { statusView.text = m.status().joinToString("\n") }
        val tickStatus = object : Runnable {
            override fun run() {
                if (details.visibility == View.VISIBLE && details.isAttachedToWindow) {
                    refresh()
                    details.postDelayed(this, 1000)
                }
            }
        }

        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(13), dp(8), dp(13)) }
        val knob = View(this).apply {
            background = rounded(Color.WHITE, 6, oval = true)
            layoutParams = FrameLayout.LayoutParams(dp(12), dp(12)).apply { gravity = Gravity.CENTER_VERTICAL; leftMargin = dp(2) }
        }
        val track = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(16)).apply { leftMargin = dp(2); rightMargin = dp(8) }
            addView(knob)
        }
        val title = label(m.name, 14f).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val gear = label("\u2699", 17f, dim).apply { setPadding(dp(12), dp(2), dp(12), dp(2)) }

        var shown = !m.enabled
        val style = {
            val on = m.enabled
            shown = on
            card.background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(if (on) UiTheme.withAlpha(accent, 30) else UiTheme.withAlpha(cardBg, 215))
                setStroke(dp(1), if (on) UiTheme.withAlpha(accent, 150) else UiTheme.withAlpha(dim, 22))
            }
            track.background = rounded(if (on) accent else UiTheme.withAlpha(dim, 55), 8)
            knob.animate().translationX(if (on) dp(16).toFloat() else 0f).setDuration(120).start()
            title.setTextColor(if (on) UiTheme.textColor else dim)
        }
        style()

        top.setOnClickListener { m.toggle(); Host.save(); style() }
        top.setOnLongClickListener { UiTheme.toggleFav(m.name); true }
        gear.setOnClickListener {
            if (details.visibility == View.GONE) {
                details.alpha = 0f
                details.visibility = View.VISIBLE
                details.animate().alpha(1f).setDuration(160).start()
                refresh()
                details.postDelayed(tickStatus, 1000)
            } else {
                details.visibility = View.GONE
            }
        }

        // keeps the card in sync when the module is toggled from a floating bind button or a chat command
        cardSyncs += { if (card.isAttachedToWindow && m.enabled != shown) style() }

        top.addView(title)
        top.addView(gear)
        top.addView(track)
        card.addView(top)

        moduleDetails(m, details, statusView)
        card.addView(details)
        return card
    }

    /** Classic inline module settings, refined with clean grouping and gentle transitions. */
    private fun moduleDetails(m: Module, details: LinearLayout, statusView: TextView) {
        val quick = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = rounded(UiTheme.withAlpha(0xFFFFFFFF.toInt(), 8), 10)
        }
        quick.addView(switchRow("Floating mobile button", UiTheme.isBound(m.name)) { setBound(m, it) })
        quick.addView(switchRow("Favorite", UiTheme.isFav(m.name)) { UiTheme.toggleFav(m.name) })
        details.addView(quick)

        val (basic, extra) = m.settings.partition { it is Setting.Bool || it is Setting.Text }
        if (basic.isNotEmpty()) {
            details.addView(label("SETTINGS", 10f, accent).apply {
                typeface = Typeface.DEFAULT_BOLD
                letterSpacing = 0.10f
                setPadding(0, dp(10), 0, dp(4))
            })
            basic.forEach { setting ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10), dp(5), dp(10), dp(5))
                    background = rounded(UiTheme.withAlpha(0xFFFFFFFF.toInt(), 7), 9)
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                        .apply { bottomMargin = dp(4) }
                }
                card.addView(settingRow(setting))
                details.addView(card)
            }
        }
        if (extra.isNotEmpty()) {
            val advanced = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                setPadding(dp(10), dp(5), dp(10), dp(7))
                background = rounded(UiTheme.withAlpha(0xFFFFFFFF.toInt(), 7), 9)
            }
            extra.forEach { setting ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(8), dp(5), dp(8), dp(5))
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                        .apply { bottomMargin = dp(4) }
                }
                card.addView(settingRow(setting))
                advanced.addView(card)
            }
            val advancedHeader = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(9), dp(10), dp(9))
                background = rounded(UiTheme.withAlpha(accent, 20), 9)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(5) }
            }
            advancedHeader.addView(label("ADVANCED OPTIONS", 10f, accent).apply {
                typeface = Typeface.DEFAULT_BOLD
                letterSpacing = 0.08f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            val arrow = label("\u2304", 17f, accent)
            advancedHeader.addView(arrow)
            advancedHeader.setOnClickListener {
                val opening = advanced.visibility == View.GONE
                if (opening) {
                    advanced.visibility = View.VISIBLE
                    advanced.alpha = 0f
                    advanced.translationY = -dp(4).toFloat()
                    advanced.animate().alpha(1f).translationY(0f).setDuration(180)
                        .setInterpolator(DecelerateInterpolator()).start()
                } else {
                    advanced.animate().alpha(0f).translationY(-dp(3).toFloat()).setDuration(140)
                        .withEndAction { advanced.visibility = View.GONE; advanced.alpha = 1f; advanced.translationY = 0f }.start()
                }
                arrow.animate().rotation(if (opening) 180f else 0f).setDuration(170).start()
            }
            details.addView(advancedHeader)
            details.addView(advanced)
        }
        if (m.settings.isNotEmpty()) details.addView(smallButton("Reset settings") {
            m.resetSettings(); Host.save(); rebuildPanel()
        }.apply { (layoutParams as LinearLayout.LayoutParams).topMargin = dp(8) })
        statusView.setPadding(0, dp(8), 0, 0)
        details.addView(statusView)
    }

    private fun switchRow(name: String, initial: Boolean, onChange: (Boolean) -> Unit): View {
        val line = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        line.addView(label(name, 13f, dim).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        line.addView(Switch(this).apply {
            isChecked = initial
            tint(this)
            setOnCheckedChangeListener { _, on -> onChange(on) }
        })
        return line
    }

    private fun settingRow(s: Setting<*>): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        when (s) {
            is Setting.Bool -> row.addView(switchRow(prettyName(s.name), s.value) { s.value = it })
            is Setting.Int -> if (s.labels.isNotEmpty() && s.labels.size == s.range.last - s.range.first + 1) {
                // a few named choices (e.g. Barrier / Glass / Air): tappable chips instead of a slider
                row.addView(label(prettyName(s.name), 13f, dim))
                row.addView(modeChips(s))
            } else {
                val text = label("${prettyName(s.name)}: ${s.value}", 13f, dim)
                row.addView(text)
                row.addView(SeekBar(this).apply {
                    max = s.range.last - s.range.first
                    progress = s.value - s.range.first
                    tint(this)
                    setOnSeekBarChangeListener(seek { p ->
                        s.value = s.range.first + p
                        text.text = "${prettyName(s.name)}: ${s.value}"
                    })
                })
            }
            is Setting.Text -> textRows(row, s)
            is Setting.Float -> {
                val lo = s.range.start
                val hi = s.range.endInclusive
                val text = label("${prettyName(s.name)}: ${"%.2f".format(s.value)}", 13f, dim)
                row.addView(text)
                row.addView(SeekBar(this).apply {
                    max = 100
                    progress = (((s.value - lo) / (hi - lo)) * 100f).toInt()
                    tint(this)
                    setOnSeekBarChangeListener(seek { p ->
                        s.value = lo + (p / 100f) * (hi - lo)
                        text.text = "${prettyName(s.name)}: ${"%.2f".format(s.value)}"
                    })
                })
            }
        }
        return row
    }

    /** A text box right in the module, plus tappable item ids for settings that take them. */
    private fun textRows(row: LinearLayout, s: Setting.Text) {
        val keyboard = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        row.addView(label(prettyName(s.name), 13f, dim))
        val edit = android.widget.EditText(this).apply {
            setText(s.value)
            hint = if (s.pick == 2) "ids, separated by commas" else if (s.pick == 1) "item id" else "type here"
            setHintTextColor(UiTheme.withAlpha(dim, 160))
            setTextColor(UiTheme.textColor)
            textSize = 12f * UiTheme.textPct / 100f
            isSingleLine = true
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = rounded(UiTheme.withAlpha(cardBg, 235), 8)
        }
        edit.setOnTouchListener { v, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) setPanelFocusable(true)
            if (e.actionMasked == MotionEvent.ACTION_UP) {
                v.requestFocus()
                v.post { keyboard.showSoftInput(v, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT) }
            }
            false
        }
        edit.setOnFocusChangeListener { _, has -> if (!has) { setPanelFocusable(false); Host.save() } }
        edit.setOnEditorActionListener { v, _, _ ->
            keyboard.hideSoftInputFromWindow(v.windowToken, 0)
            v.clearFocus()
            setPanelFocusable(false)
            Host.save()
            true
        }
        edit.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) {
                s.load(e?.toString() ?: "")
                resetIdle()   // typing must not let the menu hide itself
            }
        })
        row.addView(edit, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        if (s.pick == 0) return

        val chips = LinearLayout(this)
        fun fill() {
            chips.removeAllViews()
            val ids = ItemSeen.choices()
            if (ids.isEmpty()) chips.addView(label("No items seen yet. Join and open your inventory.", 11f, dim))
            for (full in ids) {
                val id = full.removePrefix("minecraft:")
                val chip = label(id, 12f, Color.WHITE).apply {
                    setPadding(dp(10), dp(5), dp(10), dp(5))
                    background = rounded(UiTheme.withAlpha(dim, 70), 10)
                    setOnClickListener {
                        val next = if (s.pick == 1) id else {
                            val have = s.value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                            (if (id in have) have - id else have + id).joinToString(", ")   // tap again to remove
                        }
                        edit.setText(next)
                        Host.save()
                    }
                }
                chips.addView(chip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { rightMargin = dp(5) })
            }
        }
        fill()
        row.addView(label("Tap an id to use it  \u21BB refresh", 11f, accent).apply {
            setPadding(0, dp(4), 0, dp(4))
            setOnClickListener { fill() }
        })
        row.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
    }

    private fun modeChips(s: Setting.Int): View {
        val chips = LinearLayout(this).apply { setPadding(0, dp(4), 0, 0) }
        val views = ArrayList<TextView>()
        fun paint() {
            views.forEachIndexed { i, v ->
                val sel = s.range.first + i == s.value
                v.setTextColor(if (sel) Color.WHITE else dim)
                v.background = rounded(if (sel) accent else UiTheme.withAlpha(dim, 40), 10)
            }
        }
        s.labels.forEachIndexed { i, n ->
            val v = label(n, 12f, dim).apply {
                setPadding(dp(10), dp(5), dp(10), dp(5))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { rightMargin = dp(5) }
                setOnClickListener { s.value = s.range.first + i; paint(); Host.save() }
            }
            views += v
            chips.addView(v)
        }
        paint()
        return HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) }
    }

    private fun seek(onChange: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
            if (fromUser) onChange(progress)
        }
        override fun onStartTrackingTouch(bar: SeekBar?) {}
        override fun onStopTrackingTouch(bar: SeekBar?) {}
    }

    // ---------------------------------------------------------------- STYLE tab

    private fun section(text: String) = label(text.uppercase(), 12f, accent).apply {
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(14), 0, dp(2))
    }

    private fun styleSlider(name: String, lo: Int, hi: Int, get: () -> Int, set: (Int) -> Unit, unit: String = ""): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, 0) }
        val text = label("$name: ${get()}$unit", 13f, dim)
        row.addView(text)
        row.addView(SeekBar(this).apply {
            max = hi - lo
            progress = (get() - lo).coerceIn(0, hi - lo)
            tint(this)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) { set(lo + p); text.text = "$name: ${lo + p}$unit" }
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) { afterThemeChange() }
            })
        })
        return row
    }

    private fun styleSwitch(name: String, get: () -> Boolean, set: (Boolean) -> Unit): View =
        switchRow(name, get()) { on -> set(on); ui.post { afterThemeChange() } }

    private fun colorRow(name: String, get: () -> Int, set: (Int) -> Unit): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, 0) }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val swatch = View(this).apply {
            background = rounded(get() or 0xFF000000.toInt(), 6)
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(22)).apply { rightMargin = dp(10) }
        }
        head.addView(swatch)
        head.addView(label("$name  \u25BE", 13f, dim))
        val sliders = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        head.setOnClickListener { sliders.visibility = if (sliders.visibility == View.GONE) View.VISIBLE else View.GONE }
        for ((chan, shift) in listOf("Red" to 16, "Green" to 8, "Blue" to 0)) {
            sliders.addView(label(chan, 11f, dim))
            sliders.addView(SeekBar(this).apply {
                max = 255
                progress = (get() shr shift) and 0xFF
                tint(this)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar?, p: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        val nc = ((get() and (0xFF shl shift).inv()) or (p shl shift)) or 0xFF000000.toInt()
                        set(nc)
                        swatch.background = rounded(nc, 6)
                    }
                    override fun onStartTrackingTouch(bar: SeekBar?) {}
                    override fun onStopTrackingTouch(bar: SeekBar?) { afterThemeChange() }
                })
            })
        }
        col.addView(head)
        col.addView(sliders)
        return col
    }

    private fun smallButton(text: String, onClick: () -> Unit) = label(text, 12f, Color.WHITE).apply {
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(7), dp(12), dp(7))
        background = rounded(accent, 10)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { rightMargin = dp(6) }
        setOnClickListener { onClick() }
    }

    /** GUI RGB, ESP look and saved configs (all editable from inside the game). */
    private fun buildExtras(box: LinearLayout) {
        box.addView(section("GUI RGB"))
        box.addView(styleSwitch("Rainbow colors (button, title, outline)", { UiTheme.rgbMode }, { UiTheme.rgbMode = it }))
        box.addView(styleSlider("RGB speed", 1, 10, { UiTheme.rgbSpeed }, { UiTheme.rgbSpeed = it }))

        box.addView(section("ESP look"))
        box.addView(styleSlider("Line thickness", 1, 6, { UiTheme.espLine }, { UiTheme.espLine = it }))
        box.addView(styleSlider("Label size", 8, 20, { UiTheme.espText }, { UiTheme.espText = it }))
        box.addView(colorRow("Players", { UiTheme.espPlayer }, { UiTheme.espPlayer = it }))
        box.addView(colorRow("Storage", { UiTheme.espStorage }, { UiTheme.espStorage = it }))
        box.addView(colorRow("Spawners", { UiTheme.espSpawner }, { UiTheme.espSpawner = it }))
        box.addView(colorRow("Shulkers", { UiTheme.espShulker }, { UiTheme.espShulker = it }))
        box.addView(colorRow("Dropped items", { UiTheme.espDrop }, { UiTheme.espDrop = it }))
        box.addView(colorRow("Mobs", { UiTheme.espMob }, { UiTheme.espMob = it }))
        box.addView(colorRow("Sus chunks", { UiTheme.espChunk }, { UiTheme.espChunk = it }))
        box.addView(colorRow("Anchors", { UiTheme.espAnchor }, { UiTheme.espAnchor = it }))
        box.addView(colorRow("Waypoints", { UiTheme.espWaypoint }, { UiTheme.espWaypoint = it }))
    }

    // ---------------------------------------------------------------- HUD tab

    /** On-screen extras like other cheat clients: module list, watermark, toggle messages. */
    private fun buildHud(box: LinearLayout) {
        box.addView(section("Module list"))
        box.addView(label("Shows the modules that are switched on, in a corner of the game screen.", 11f, dim))
        box.addView(styleSwitch("Show module list", { UiTheme.hudList }, { UiTheme.hudList = it }))
        box.addView(label("Corner", 12f, dim).apply { setPadding(0, dp(8), 0, 0) })
        box.addView(chipRow(UiTheme.hudCornerNames, UiTheme.hudCorner) { UiTheme.hudCorner = it })
        box.addView(label("Order", 12f, dim).apply { setPadding(0, dp(8), 0, 0) })
        box.addView(chipRow(UiTheme.hudSortNames, UiTheme.hudSort) { UiTheme.hudSort = it })
        box.addView(label("Color", 12f, dim).apply { setPadding(0, dp(8), 0, 0) })
        box.addView(chipRow(UiTheme.hudColorNames, UiTheme.hudColor) { UiTheme.hudColor = it })
        box.addView(styleSlider("Size", 60, 160, { UiTheme.hudScale }, { UiTheme.hudScale = it }, "%"))
        box.addView(styleSwitch("Dark strip behind each entry", { UiTheme.hudBg }, { UiTheme.hudBg = it }))
        box.addView(styleSwitch("Rounded strips", { UiTheme.hudRound }, { UiTheme.hudRound = it }))
        box.addView(styleSwitch("Colored bar on the edge", { UiTheme.hudBar }, { UiTheme.hudBar = it }))
        box.addView(styleSwitch("UPPERCASE entries", { UiTheme.hudUpper }, { UiTheme.hudUpper = it }))
        box.addView(styleSlider("Gap to the screen edge", 0, 40, { UiTheme.hudOffset }, { UiTheme.hudOffset = it }, " dp"))

        box.addView(section("Extras"))
        box.addView(styleSwitch("Watermark (top left)", { UiTheme.watermark }, { UiTheme.watermark = it }))
        box.addView(styleSwitch("Toggle messages (\"ESP ON\" / \"ESP OFF\")", { UiTheme.toggleToasts }, { UiTheme.toggleToasts = it }))

        box.addView(section("Quick actions"))
        val row = LinearLayout(this).apply { setPadding(0, dp(6), 0, 0) }
        row.addView(smallButton("Panic: all off") {
            val n = Host.manager.panic(); Host.save(); Host.addLog("Panic: $n module(s) switched off"); render()
        })
        row.addView(smallButton("Reset all module settings") {
            Host.manager.resetAllSettings(); Host.save(); Host.addLog("All module settings reset"); render()
        })
        box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) })
        box.addView(label("Tips: long-press a module to make it a favorite (\u2605 column on top). The \u23FB button in the menu header is the panic button; in chat type .panic. Search modules with the box at the top of the Modules page.", 11f, dim).apply { setPadding(0, dp(8), 0, 0) })
    }

    // ---------------------------------------------------------------- CONFIG tab

    private fun buildCfg(box: LinearLayout) {
        val mm = Host.manager
        box.addView(section("Protection"))
        val ok = ConfigStore.hasAccess(this)
        box.addView(label(ConfigStore.statusLine(this), 12f, if (ok) 0xFF66E08A.toInt() else 0xFFFFC857.toInt()))
        box.addView(label("Your settings are copied to ${ConfigStore.dir().path}. A new version restores them from there automatically (it needs storage access once).", 11f, dim).apply { setPadding(0, dp(2), 0, dp(4)) })
        val row = LinearLayout(this).apply { setPadding(0, dp(4), 0, 0) }
        if (!ok) {
            row.addView(smallButton("Give storage access") {
                val i = ConfigStore.accessIntent(this)
                    ?: Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)   // Android 9-10: ask inside the app
                runCatching { startActivity(i) }
                if (ConfigStore.accessIntent(this) == null) Host.addLog("Open the Donut Client app > Config backup > Give storage access.")
            })
        } else {
            row.addView(smallButton("Back up now") {
                Thread { ConfigStore.backupNow(this); ui.post { Host.addLog(ConfigStore.lastMessage); if (panel != null && tab == "CFG") render() } }.start()
            })
            row.addView(smallButton("Restore from backup") {
                Thread {
                    val done = ConfigStore.restoreNow(this)
                    ui.post { Host.addLog(ConfigStore.lastMessage); if (done) afterThemeChange() else if (panel != null && tab == "CFG") render() }
                }.start()
            })
        }
        box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) })

        box.addView(section("Saved configs"))
        box.addView(label("A config stores every module switch and setting. In chat: .config save|load|delete <name>", 11f, dim))
        val names = mm.configNames()
        if (names.isEmpty()) box.addView(label("No saved configs yet.", 12f, dim).apply { setPadding(0, dp(6), 0, 0) })
        for (n in names) {
            val line = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, 0) }
            line.addView(label(n, 13f).apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) })
            line.addView(smallButton("Load") { mm.loadNamed(n); UiTheme.activeConfig = n; Host.save(); Host.addLog("Loaded config $n"); render() })
            line.addView(smallButton("Save") { mm.saveNamed(n); UiTheme.activeConfig = n; Host.save(); Host.addLog("Saved config $n") })
            line.addView(smallButton("\u2715") { mm.deleteNamed(n); if (UiTheme.activeConfig == n) UiTheme.activeConfig = ""; Host.save(); render() })
            box.addView(line)
        }
        box.addView(smallButton("+ Save current as new config") {
            var i = 1
            while ("config$i" in names) i++
            mm.saveNamed("config$i"); UiTheme.activeConfig = "config$i"; Host.save(); Host.addLog("Saved config config$i"); render()
        }.apply { (layoutParams as LinearLayout.LayoutParams).topMargin = dp(8) })
        box.addView(label("To move everything to another phone, or to keep a copy in Downloads, use Export / Import in the Donut Client app (Config backup card).", 11f, dim).apply { setPadding(0, dp(8), 0, 0) })
    }

    // ---------------------------------------------------------------- KEYS tab (owner key only)

    /** Every key (made here or seen by the key server) with live status. Only built when the saved key is the owner key. */
    private fun buildKeys(box: LinearLayout) {
        if (!License.isOwner(this)) { box.addView(label("Owner key required.", 13f, dim)); return }
        Online.refreshIfStale(this) { ui.post { if (panel != null && tab == "KEYS") render() } }
        val rows = Online.rows(this).sortedWith(compareByDescending<KeyRow> { it.online() }.thenByDescending { it.good() })
        val canManage = Online.enabled && KeyMaker.hasPrivateKey(this)
        box.addView(section("Keys"))
        box.addView(label("Online: ${rows.count { it.online() }}   Active: ${rows.count { it.good() }}   Expired: ${rows.count { it.expired() }}   Revoked: ${rows.count { it.revoked() }}", 13f))
        box.addView(label("Only the owner key can see this tab.", 11f, dim).apply { setPadding(0, dp(2), 0, dp(4)) })
        if (!Online.enabled) {
            box.addView(label("Offline mode: no server is used. Keys made on this phone are listed here.", 11f, 0xFFFFC857.toInt()))
        } else if (Online.error.isNotEmpty()) {
            box.addView(label(Online.error, 11f, 0xFFFF6B6B.toInt()))
        }
        if (rows.isEmpty()) box.addView(label("No keys yet.", 13f, dim))
        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        for (r in rows) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(9), dp(12), dp(9))
                background = GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(if (r.good()) UiTheme.withAlpha(accent, 24) else cardBg)
                    setStroke(dp(1), if (r.online()) 0x9966E08A.toInt() else if (r.good()) UiTheme.withAlpha(accent, 110) else Color.TRANSPARENT)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
            }
            val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            head.addView(label(r.name, 14f).apply {
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            head.addView(label(r.status(), 11f, r.statusColor()).apply { typeface = Typeface.DEFAULT_BOLD })
            card.addView(head)
            card.addView(label("${r.expiryText()}  \u00B7  ${r.deviceText()}", 11f, dim))
            val live = r.live
            if (Online.enabled && Online.error.isEmpty()) {
                if (live == null) card.addView(label("never used", 11f, dim))
                else card.addView(label("last seen ${Online.ago(live.lastSeen)}  \u00B7  ${live.devices.size} phone(s)", 11f, dim))
            }
            val btns = LinearLayout(this).apply { setPadding(0, dp(6), 0, 0) }
            val key = r.key
            if (key != null) btns.addView(smallButton("Copy") {
                cm.setPrimaryClip(android.content.ClipData.newPlainText("key", key))
                Host.addLog("Copied key for ${r.name}")
            })
            if (canManage && r.name != "owner") btns.addView(smallButton(if (r.revoked()) "Restore" else "Revoke") {
                Online.setRevoked(this, r.id, !r.revoked()) { _ -> ui.post { if (panel != null && tab == "KEYS") render() } }
            })
            if (key != null) btns.addView(smallButton("Forget") { KeyMaker.forget(this, key); render() })
            if (btns.childCount > 0) card.addView(btns)
            box.addView(card)
        }
    }

    private fun chipRow(options: List<String>, selected: Int, onPick: (Int) -> Unit): View {
        val chips = LinearLayout(this).apply { setPadding(0, dp(6), 0, 0) }
        options.forEachIndexed { i, n ->
            val sel = i == selected
            chips.addView(label(n, 13f, if (sel) Color.WHITE else dim).apply {
                setPadding(dp(14), dp(7), dp(14), dp(7))
                background = rounded(if (sel) accent else cardBg, 12)
                setOnClickListener { onPick(i); ui.post { afterThemeChange() } }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(6) }
            })
        }
        return HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) }
    }

    private fun buildStyle(box: LinearLayout) {
        box.addView(section("Presets"))
        val chips = LinearLayout(this).apply { setPadding(0, dp(6), 0, 0) }
        for (n in UiTheme.presetNames) {
            val sel = UiTheme.preset == n
            chips.addView(label(n, 13f, if (sel) Color.WHITE else dim).apply {
                setPadding(dp(14), dp(7), dp(14), dp(7))
                background = rounded(if (sel) accent else cardBg, 12)
                setOnClickListener { UiTheme.applyPreset(n); ui.post { afterThemeChange() } }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(6) }
            })
        }
        box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })

        box.addView(section("Layout"))
        box.addView(styleSwitch("Meteor-style windows (one window per category)", { UiTheme.meteorGui }, { UiTheme.meteorGui = it }))
        box.addView(section("GUI model"))
        box.addView(label("How the module columns and rows look. Presets pick a model too; change it any time.", 11f, dim))
        box.addView(chipRow(UiTheme.guiModelNames, UiTheme.guiModel) { UiTheme.guiModel = it })
        box.addView(label("On / off marker", 12f, dim).apply { setPadding(0, dp(8), 0, 0) })
        box.addView(chipRow(UiTheme.toggleStyleNames, UiTheme.toggleStyle) { UiTheme.toggleStyle = it })

        box.addView(section("Colors"))
        box.addView(colorRow("Accent", { UiTheme.accent }, { UiTheme.accent = it }))
        box.addView(colorRow("Menu background", { UiTheme.panelBg }, { UiTheme.panelBg = it }))
        box.addView(colorRow("Cards", { UiTheme.cardBg }, { UiTheme.cardBg = it }))
        box.addView(colorRow("Text", { UiTheme.textColor }, { UiTheme.textColor = it }))
        box.addView(colorRow("Secondary text", { UiTheme.dimColor }, { UiTheme.dimColor = it }))
        box.addView(colorRow("Round button", { UiTheme.bubbleColor }, { UiTheme.bubbleColor = it }))

        box.addView(section("Menu"))
        box.addView(styleSwitch("Column layout (Krypton style)", { UiTheme.columns }, { UiTheme.columns = it }))
        box.addView(styleSwitch("Auto-fit menu to my screen", { UiTheme.autoFit }, { UiTheme.autoFit = it }))
        box.addView(styleSlider("Width", 300, 560, { UiTheme.panelW }, { UiTheme.panelW = it }, " dp"))
        box.addView(styleSlider("List height", 140, 620, { UiTheme.panelH }, { UiTheme.panelH = it }, " dp"))
        box.addView(styleSlider("Text size", 80, 160, { UiTheme.textPct }, { UiTheme.textPct = it }, "%"))
        box.addView(styleSlider("Opacity", 30, 100, { UiTheme.panelOpacity }, { UiTheme.panelOpacity = it }, "%"))
        box.addView(styleSlider("Corner roundness", 0, 32, { UiTheme.corner }, { UiTheme.corner = it }))
        box.addView(styleSlider("Round button size", 36, 90, { UiTheme.bubbleSize }, { UiTheme.bubbleSize = it }, " dp"))
        box.addView(styleSlider("Round button opacity", 30, 100, { UiTheme.bubbleOpacity }, { UiTheme.bubbleOpacity = it }, "%"))
        box.addView(styleSlider("Auto click-through after (0 = never)", 0, 30, { UiTheme.idleSeconds }, { UiTheme.idleSeconds = it }, " s"))
        box.addView(label("Tip: drag the \u25E2 corner to resize the menu.", 11f, dim).apply { setPadding(0, dp(6), 0, 0) })

        box.addView(label("Font", 12f, dim))
        box.addView(chipRow(listOf("Default", "Mono", "Serif"), UiTheme.fontStyle) { UiTheme.fontStyle = it })
        box.addView(label("Round button shape", 12f, dim))
        box.addView(chipRow(listOf("Circle", "Rounded", "Square"), UiTheme.bubbleShape) { UiTheme.bubbleShape = it })
        box.addView(styleSlider("Pop-in speed (lower = faster)", 60, 500, { UiTheme.animMs }, { UiTheme.animMs = it }, " ms"))

        box.addView(section("Module list"))
        box.addView(styleSwitch("Fold columns (tap a column title)", { UiTheme.collapsible }, { UiTheme.collapsible = it }))
        box.addView(styleSwitch("Show on / total count in titles", { UiTheme.showCounts }, { UiTheme.showCounts = it }))
        box.addView(styleSwitch("Bold module names", { UiTheme.boldNames }, { UiTheme.boldNames = it }))
        box.addView(styleSwitch("UPPERCASE module names", { UiTheme.upperNames }, { UiTheme.upperNames = it }))
        box.addView(styleSwitch("Divider lines between rows", { UiTheme.dividers }, { UiTheme.dividers = it }))
        box.addView(styleSlider("Row height", 2, 12, { UiTheme.rowPad }, { UiTheme.rowPad = it }, " dp"))
        box.addView(styleSlider("Column roundness", 0, 20, { UiTheme.colCorner }, { UiTheme.colCorner = it }, " dp"))
        box.addView(styleSlider("Column width (smaller = more columns)", 70, 160, { UiTheme.colMin }, { UiTheme.colMin = it }, " dp"))
        box.addView(styleSlider("Menu outline thickness (0 = none)", 0, 4, { UiTheme.outlineW }, { UiTheme.outlineW = it }, " dp"))

        box.addView(section("Header"))
        box.addView(styleSwitch("Show version tag", { UiTheme.showVersion }, { UiTheme.showVersion = it }))
        box.addView(styleSwitch("Icing + sprinkles on top", { UiTheme.sprinkles }, { UiTheme.sprinkles = it }))
        box.addView(styleSwitch("Gradient line under the header", { UiTheme.accentLine }, { UiTheme.accentLine = it }))
        box.addView(styleSwitch("Pop-in animation when the menu opens", { UiTheme.menuAnim }, { UiTheme.menuAnim = it }))

        buildExtras(box)

        box.addView(section("Gold"))
        box.addView(styleSwitch("Animated gold (button, title, outline)", { UiTheme.goldMode }, { UiTheme.goldMode = it }))
        box.addView(styleSwitch("Shiny light sweep", { UiTheme.shimmer }, { UiTheme.shimmer = it }))

        box.addView(section("Round button symbol"))
        box.addView(chipRow(UiTheme.bubbleIconNames, UiTheme.bubbleIcon) { UiTheme.bubbleIcon = it })

        box.addView(section("Particles"))
        box.addView(chipRow(UiTheme.particleNames, UiTheme.particleStyle) { UiTheme.particleStyle = it })

        box.addView(section("Christmas"))
        box.addView(styleSwitch("Hanging baubles on the garland", { UiTheme.ornaments }, { UiTheme.ornaments = it }))
        box.addView(styleSwitch("Candy-cane stripe", { UiTheme.candyCane }, { UiTheme.candyCane = it }))
        box.addView(styleSwitch("Snow drift at the bottom", { UiTheme.snowPile }, { UiTheme.snowPile = it }))
        box.addView(styleSwitch("Particles in menu", { UiTheme.snowPanel }, { UiTheme.snowPanel = it }))
        box.addView(styleSwitch("Particles over the game screen", { UiTheme.snowScreen }, { UiTheme.snowScreen = it }))
        box.addView(styleSwitch("Garland lights in menu", { UiTheme.lights }, { UiTheme.lights = it }))
        box.addView(styleSwitch("Garland lights over the game screen", { UiTheme.lightsScreen }, { UiTheme.lightsScreen = it }))
        box.addView(styleSlider("Particle amount", 10, 200, { UiTheme.snowCount }, { UiTheme.snowCount = it }))
        box.addView(styleSlider("Particle speed", 1, 10, { UiTheme.snowSpeed }, { UiTheme.snowSpeed = it }))
        box.addView(styleSlider("Particle size", 1, 10, { UiTheme.snowSize }, { UiTheme.snowSize = it }))
        box.addView(colorRow("Particle color", { UiTheme.snowColor }, { UiTheme.snowColor = it }))

        box.addView(label("Reset all style options", 13f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = rounded(accent, 12)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(16); bottomMargin = dp(8) }
            setOnClickListener { UiTheme.reset(); ui.post { afterThemeChange() } }
        })
    }
}
