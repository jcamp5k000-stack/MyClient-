package dev.myclient.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import androidx.annotation.RequiresApi

/** Holds one finger on the middle of the screen while AutoMine is on and Minecraft is in front. */
@RequiresApi(26)
class AutoMineService : AccessibilityService() {

    private val ui = Handler(Looper.getMainLooper())
    private var inGame = false
    private var stroke: GestureDescription.StrokeDescription? = null

    private fun wanted() = inGame && !OverlayService.panelOpen &&
        Host.manager.get("AutoMine")?.enabled == true

    private val idle = Runnable { step() }

    /** Sends the next half second of the same press; the last piece lifts the finger. */
    private fun step() {
        val prev = stroke
        val keep = wanted()
        if (prev == null && !keep) { ui.postDelayed(idle, 300); return }
        val m = resources.displayMetrics
        val x = m.widthPixels / 2f
        val y = m.heightPixels / 2f
        // continued strokes must start where the last one ended
        val path = Path().apply { moveTo(x, y); lineTo(x, y) }
        val next = prev?.continueStroke(path, 0, 500, keep)
            ?: GestureDescription.StrokeDescription(path, 0, 500, true)
        stroke = if (keep) next else null
        val sent = dispatchGesture(GestureDescription.Builder().addStroke(next).build(), object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { step() }
            override fun onCancelled(g: GestureDescription?) { stroke = null; ui.postDelayed(idle, 600) }
        }, ui)
        if (!sent) { stroke = null; ui.postDelayed(idle, 600) }
    }

    override fun onServiceConnected() { ui.post(idle) }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return
        if (pkg != packageName) inGame = pkg == "com.mojang.minecraftpe"
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
