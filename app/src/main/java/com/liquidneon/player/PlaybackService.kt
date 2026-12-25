package com.liquidneon.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.media.session.MediaButtonReceiver
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import org.json.JSONObject

class PlaybackService : Service() {
    private var session: MediaSessionCompat? = null
    private var title = "لیکویید نئون"
    private var artist = "پخش‌کننده موسیقی"
    private var album = "Liquid Neon"
    private var duration = 0L
    private var position = 0L
    private var playing = false

    override fun onCreate() {
        super.onCreate()
        createChannel()
        session = MediaSessionCompat(this, "LiquidNeonMediaSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() { WebViewHolder.dispatch("play") }
                override fun onPause() { WebViewHolder.dispatch("pause") }
                override fun onSkipToNext() { WebViewHolder.dispatch("next") }
                override fun onSkipToPrevious() { WebViewHolder.dispatch("prev") }
                override fun onSeekTo(pos: Long) { WebViewHolder.dispatch("seek", pos / 1000L) }
                override fun onStop() { WebViewHolder.dispatch("pause") }
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY -> WebViewHolder.dispatch("play")
            ACTION_PAUSE -> WebViewHolder.dispatch("pause")
            ACTION_NEXT -> WebViewHolder.dispatch("next")
            ACTION_PREVIOUS -> WebViewHolder.dispatch("prev")
        }
        intent?.getStringExtra(EXTRA_STATE)?.let { updateState(it) }
        publish()
        return START_NOT_STICKY
    }

    private fun updateState(json: String) {
        try {
            val data = JSONObject(json)
            title = data.optString("title", "آهنگ بدون نام")
            artist = data.optString("artist", "خواننده ناشناس")
            album = data.optString("album", "لیکویید نئون")
            duration = data.optLong("duration", 0L) * 1000L
            position = data.optLong("position", 0L) * 1000L
            playing = data.optBoolean("isPlaying", false)
        } catch (_: Exception) { }
    }

    private fun publish() {
        val s = session ?: return
        s.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, artist)
                .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, album)
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, duration)
                .build()
        )
        val actions = PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or PlaybackStateCompat.ACTION_SEEK_TO
        s.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(if (playing) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED, position, 1f)
                .build()
        )
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        val contentIntent = launch?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        val prev = servicePendingIntent(ACTION_PREVIOUS, 1)
        val toggle = servicePendingIntent(if (playing) ACTION_PAUSE else ACTION_PLAY, 2)
        val next = servicePendingIntent(ACTION_NEXT, 3)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(artist)
            .setSubText(album)
            .setContentIntent(contentIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(playing)
            .setShowWhen(false)
            .addAction(android.R.drawable.ic_media_previous, "Previous", prev)
            .addAction(if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play, if (playing) "Pause" else "Play", toggle)
            .addAction(android.R.drawable.ic_media_next, "Next", next)
            .setStyle(androidx.media.app.NotificationCompat.MediaStyle().setMediaSession(session?.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
    }

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, PlaybackService::class.java).setAction(action)
        return PendingIntent.getService(this, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Liquid Neon playback", NotificationManager.IMPORTANCE_LOW))
        }
    }

    override fun onDestroy() {
        session?.isActive = false
        session?.release()
        session = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "liquid_neon_playback"
        private const val NOTIFICATION_ID = 2401
        private const val EXTRA_STATE = "state"
        private const val ACTION_PLAY = "com.liquidneon.player.PLAY"
        private const val ACTION_PAUSE = "com.liquidneon.player.PAUSE"
        private const val ACTION_NEXT = "com.liquidneon.player.NEXT"
        private const val ACTION_PREVIOUS = "com.liquidneon.player.PREVIOUS"

        fun start(context: Context, json: String) {
            val intent = Intent(context, PlaybackService::class.java).putExtra(EXTRA_STATE, json)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        }
    }
}
