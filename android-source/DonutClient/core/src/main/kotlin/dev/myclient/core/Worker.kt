package dev.myclient.core

import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory

/**
 * One low-priority background thread for heavy parsing (chunk scans), so the network thread that
 * forwards your game's packets never stalls. Tasks run in order.
 */
object Worker {
    private val exec = Executors.newSingleThreadExecutor(ThreadFactory { r ->
        Thread(r, "jc-worker").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 2 }
    })

    fun post(task: () -> Unit) {
        try { exec.execute { try { task() } catch (_: Throwable) { } } } catch (_: Throwable) { }
    }
}
