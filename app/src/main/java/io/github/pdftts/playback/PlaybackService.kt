package io.github.pdftts.playback

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.pdftts.PdfTtsApplication
import io.github.pdftts.R
import io.github.pdftts.data.DocumentRepository
import io.github.pdftts.ui.MainActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps reading while the screen is off or another app
 * is in front. It owns no playback logic; it mirrors [ReaderPlayer.state] into:
 *  - a media-style notification with previous / play-pause / next / stop,
 *  - a [MediaSession] (lock screen, Bluetooth/headset buttons, Android Auto),
 *  - a partial wake lock while audio is being produced,
 * and pauses when headphones are unplugged ("becoming noisy").
 *
 * It stops itself as soon as there is no playback session.
 */
class PlaybackService : Service() {

    private val scope = MainScope()
    private lateinit var player: ReaderPlayer
    private lateinit var documents: DocumentRepository
    private lateinit var session: MediaSession
    private lateinit var wakeLock: PowerManager.WakeLock
    private var isForeground = false
    private var idleStopJob: Job? = null

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) player.pause()
        }
    }

    override fun onCreate() {
        super.onCreate()
        val container = (application as PdfTtsApplication).container
        player = container.player
        documents = container.documents

        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) },
        )
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PdfTts:reading")
            .apply { setReferenceCounted(false) }

        session = MediaSession(this, "PdfTts").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = player.play()
                override fun onPause() = player.pause()
                override fun onStop() = player.stop()
                override fun onSkipToNext() = player.next()
                override fun onSkipToPrevious() = player.previous()
            })
            setSessionActivity(contentIntent())
        }
        ContextCompat.registerReceiver(
            this, noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        scope.launch {
            player.state.distinctUntilChanged { a, b ->
                a.status == b.status && a.index == b.index && a.segmentCount == b.segmentCount
            }.collect { state ->
                if (!state.hasSession) {
                    stopSelfCleanly()
                    return@collect
                }
                if (state.isActive) wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS) else if (wakeLock.isHeld) wakeLock.release()
                updateSession(state, documents.currentTitle)
                showNotification(buildNotification(state, documents.currentTitle))
                scheduleIdleStop(state)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Must enter the foreground promptly after startForegroundService().
        // Every startForegroundService() must be answered with startForeground(), even if we
        // are already in the foreground.
        val state = player.state.value
        showNotification(buildNotification(state, documents.currentTitle), forceStartForeground = true)
        when (intent?.action) {
            ACTION_TOGGLE -> player.togglePlayPause()
            ACTION_NEXT -> player.next()
            ACTION_PREVIOUS -> player.previous()
            ACTION_STOP -> player.stop()
        }
        if (!player.state.value.hasSession) stopSelfCleanly()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping the app away while paused ends the session; while playing, keep reading.
        if (!player.state.value.isActive) player.stop()
    }

    override fun onDestroy() {
        scope.cancel()
        unregisterReceiver(noisyReceiver)
        if (wakeLock.isHeld) wakeLock.release()
        session.release()
        super.onDestroy()
    }

    // ---------------------------------------------------------------------

    private fun showNotification(notification: Notification, forceStartForeground: Boolean = false) {
        if (!isForeground || forceStartForeground) {
            // ServiceCompat ignores the type below API 29, where it doesn't exist.
            @SuppressLint("InlinedApi")
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
            isForeground = true
        } else {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
        }
    }

    private fun stopSelfCleanly() {
        if (wakeLock.isHeld) wakeLock.release()
        session.isActive = false
        if (isForeground) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            isForeground = false
        }
        stopSelf()
    }

    /** A paused session that is forgotten about shouldn't keep a notification forever. */
    private fun scheduleIdleStop(state: PlayerState) {
        idleStopJob?.cancel()
        if (state.status == PlaybackStatus.PAUSED) {
            idleStopJob = scope.launch {
                delay(PAUSED_TIMEOUT_MS)
                player.stop()
            }
        }
    }

    private fun updateSession(state: PlayerState, title: String?) {
        val playbackState = when (state.status) {
            PlaybackStatus.PLAYING -> PlaybackState.STATE_PLAYING
            PlaybackStatus.LOADING_VOICE, PlaybackStatus.BUFFERING -> PlaybackState.STATE_BUFFERING
            PlaybackStatus.PAUSED -> PlaybackState.STATE_PAUSED
            else -> PlaybackState.STATE_STOPPED
        }
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_NEXT or
                        PlaybackState.ACTION_SKIP_TO_PREVIOUS,
                )
                .setState(playbackState, PlaybackState.PLAYBACK_POSITION_UNKNOWN, state.speed)
                .build(),
        )
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title ?: getString(R.string.app_name))
                .putString(MediaMetadata.METADATA_KEY_ARTIST, progressText(state))
                .build(),
        )
        session.isActive = true
    }

    private fun buildNotification(state: PlayerState, title: String?): Notification {
        val playing = state.isActive
        val sentence = player.segmentText(state.index)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title ?: getString(R.string.app_name))
            .setContentText(sentence ?: progressText(state))
            .setSubText(progressText(state))
            .setContentIntent(contentIntent())
            .setDeleteIntent(actionIntent(ACTION_STOP))
            .setOngoing(playing)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .addAction(action(R.drawable.ic_skip_previous, R.string.previous, ACTION_PREVIOUS))
            .addAction(
                if (playing) action(R.drawable.ic_pause, R.string.pause, ACTION_TOGGLE)
                else action(R.drawable.ic_play, R.string.play, ACTION_TOGGLE),
            )
            .addAction(action(R.drawable.ic_skip_next, R.string.next, ACTION_NEXT))
            .addAction(action(R.drawable.ic_stop, R.string.stop, ACTION_STOP))
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2),
            )
            .build()
    }

    private fun progressText(state: PlayerState): String =
        if (state.segmentCount == 0) "" else "${(state.index + 1) * 100 / state.segmentCount}%"

    private fun action(icon: Int, label: Int, action: String): Notification.Action =
        Notification.Action.Builder(Icon.createWithResource(this, icon), getString(label), actionIntent(action)).build()

    private fun actionIntent(action: String): PendingIntent =
        PendingIntent.getService(
            this, action.hashCode(), Intent(this, PlaybackService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun contentIntent(): PendingIntent =
        PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    companion object {
        private const val CHANNEL_ID = "playback"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_TOGGLE = "io.github.pdftts.TOGGLE"
        private const val ACTION_NEXT = "io.github.pdftts.NEXT"
        private const val ACTION_PREVIOUS = "io.github.pdftts.PREVIOUS"
        private const val ACTION_STOP = "io.github.pdftts.STOP"
        private const val WAKE_LOCK_TIMEOUT_MS = 30 * 60 * 1000L // re-acquired on every state change
        private const val PAUSED_TIMEOUT_MS = 30 * 60 * 1000L

        /** Call when the user starts playback (from the foreground UI). */
        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, PlaybackService::class.java))
        }
    }
}
