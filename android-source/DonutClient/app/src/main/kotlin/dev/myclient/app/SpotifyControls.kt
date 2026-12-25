package dev.myclient.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Grants Donut Client access to active media sessions so the Spotify page can control playback. */
class SpotifyNotificationListener : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification?) = Unit
    override fun onNotificationRemoved(sbn: StatusBarNotification?) = Unit
}

object SpotifyControls {
    private const val SPOTIFY_PACKAGE = "com.spotify.music"

    private fun listener(context: Context) = ComponentName(context, SpotifyNotificationListener::class.java)

    fun hasAccess(context: Context): Boolean = runCatching {
        val enabled = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
        enabled.split(':').any { ComponentName.unflattenFromString(it) == listener(context) }
    }.getOrDefault(false)

    fun openAccessSettings(context: Context) {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun activeController(context: Context): MediaController? {
        if (!hasAccess(context)) return null
        return runCatching {
            val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            manager.getActiveSessions(listener(context)).firstOrNull { it.packageName == SPOTIFY_PACKAGE }
        }.getOrNull()
    }

    fun trackText(context: Context): String {
        if (!hasAccess(context)) return "Allow notification access to connect Spotify."
        val controller = activeController(context) ?: return "Open Spotify and start playing music."
        val metadata = controller.metadata
        val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
        return listOf(title.ifBlank { "Spotify" }, artist).filter { it.isNotBlank() }.joinToString(" — ")
    }

    /** Returns the current Spotify album artwork when the media session supplies it. */
    fun albumArt(context: Context): Bitmap? {
        val metadata = activeController(context)?.metadata ?: return null
        return runCatching {
            metadata.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
        }.getOrNull()
    }

    fun isPlaying(context: Context): Boolean =
        activeController(context)?.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING

    fun previous(context: Context) { activeController(context)?.transportControls?.skipToPrevious() }
    fun toggle(context: Context) {
        val controller = activeController(context) ?: return
        if (controller.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING) controller.transportControls.pause()
        else controller.transportControls.play()
    }
    fun next(context: Context) { activeController(context)?.transportControls?.skipToNext() }

    /** One reading of what Spotify is doing; the position keeps counting between readings (see [Snapshot.positionNow]). */
    class Snapshot(
        val title: String, val artist: String, val album: String, val durationMs: Long,
        val playing: Boolean, private val posMs: Long, private val at: Long, private val speed: Float,
    ) {
        fun positionNow(): Long {
            if (!playing) return posMs
            return posMs + ((android.os.SystemClock.elapsedRealtime() - at) * speed).toLong()
        }
    }

    fun snapshot(context: Context): Snapshot? {
        val c = activeController(context) ?: return null
        val m = c.metadata ?: return null
        val st = c.playbackState ?: return null
        return Snapshot(
            m.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty(),
            m.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
            m.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty(),
            m.getLong(MediaMetadata.METADATA_KEY_DURATION),
            st.state == android.media.session.PlaybackState.STATE_PLAYING,
            st.position,
            if (st.lastPositionUpdateTime > 0) st.lastPositionUpdateTime else android.os.SystemClock.elapsedRealtime(),
            if (st.playbackSpeed > 0f) st.playbackSpeed else 1f,
        )
    }

    /** Jumps [deltaMs] forward (or back, when negative) in the current song. */
    fun seekBy(context: Context, deltaMs: Long) {
        val c = activeController(context) ?: return
        val s = snapshot(context) ?: return
        val target = (s.positionNow() + deltaMs).coerceAtLeast(0L)
        c.transportControls.seekTo(if (s.durationMs > 0) target.coerceAtMost(s.durationMs) else target)
    }
}
