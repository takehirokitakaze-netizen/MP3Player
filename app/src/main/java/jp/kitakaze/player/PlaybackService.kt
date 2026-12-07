package jp.kitakaze.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * 再生の本体。画面を消しても・アプリを閉じても再生を続けるサービス。
 * 一時停止中もフォアグラウンドのまま残すことで、システムに止められにくくしている。
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    companion object {
        var instance: PlaybackService? = null
            private set

        const val ACTION_WIDGET_PLAY = "jp.kitakaze.player.action.WIDGET_PLAY"
        private const val NOTIFICATION_ID = 1001 // Media3の通知と同じID
        private const val CHANNEL_ID = "playback_start"
        const val MIN_KEY = -12
        const val MAX_KEY = 12

        /** 半音 n 個分の音の高さの倍率（テンポは変えない） */
        fun pitchOf(semitones: Int): Float = Math.pow(2.0, semitones / 12.0).toFloat()

        /** 現在位置から ms だけ移動（曲の範囲内に収める） */
        fun seekWithin(player: Player, ms: Long) {
            var target = player.currentPosition + ms
            val duration = player.duration
            if (duration != C.TIME_UNSET && target > duration) target = (duration - 500).coerceAtLeast(0)
            if (target < 0) target = 0
            player.seekTo(target)
        }
    }

    private var session: MediaSession? = null
    lateinit var player: ExoPlayer
        private set
    var tracks: List<Track> = emptyList()
        private set
    var floating: FloatingControls? = null
        private set
    private var exiting = false
    private val handler = Handler(Looper.getMainLooper())

    private val periodicSave = object : Runnable {
        override fun run() {
            saveState()
            handler.postDelayed(this, 5_000)
        }
    }

    // 再生中はウィジェットのシークバーを5秒ごとに進める
    private val widgetTicker = object : Runnable {
        override fun run() {
            PlayerWidget.updateAll(this@PlaybackService)
            handler.postDelayed(this, 5_000)
        }
    }

    private val listener = object : Player.Listener {
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int
        ) {
            handleSongChange(oldPosition, newPosition, reason)
            saveState()
            PlayerWidget.updateAll(this@PlaybackService)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            PlayerWidget.updateAll(this@PlaybackService)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            handler.removeCallbacks(periodicSave)
            handler.removeCallbacks(widgetTicker)
            if (isPlaying) {
                handler.postDelayed(periodicSave, 5_000)
                handler.postDelayed(widgetTicker, 5_000)
            } else {
                saveState(sync = true)
            }
            PlayerWidget.updateAll(this@PlaybackService)
            floating?.onStateChanged()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            applyModeParams()
            saveState()
            PlayerWidget.updateAll(this@PlaybackService)
            floating?.onStateChanged()
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            // 速度はラジオモードの時だけ記憶（音楽モードは常に等速）
            if (!Prefs.isMusic(this@PlaybackService)) {
                Prefs.get(this@PlaybackService).edit()
                    .putFloat(Prefs.KEY_SPEED, playbackParameters.speed).apply()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            // 読めないファイルは飛ばして次へ
            if (player.hasNextMediaItem()) {
                player.seekToNextMediaItem()
                player.prepare()
                player.play()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true // 電話中は止まり、終われば再開。ナビ音声中は音量を下げる
            )
            .setHandleAudioBecomingNoisy(true) // イヤホンが外れたら一時停止
            .setWakeMode(C.WAKE_MODE_LOCAL)     // 画面オフ中もCPUを止めさせない
            .build()
        player.addListener(listener)

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        session = MediaSession.Builder(this, player).setSessionActivity(openApp).build()

        restoreState()
        PlayerWidget.updateAll(this)
        floating = FloatingControls(this).also { it.refresh() }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** 曲が読み込まれている間は、一時停止中もフォアグラウンドを維持する */
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        val keep = !exiting && player.mediaItemCount > 0
        super.onUpdateNotification(session, startInForegroundRequired || keep)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_WIDGET_PLAY) {
            // アプリが完全に終了していた時に、ウィジェットの再生ボタンから起動された場合
            startForegroundPlaceholder()
            if (player.mediaItemCount == 0) restoreState()
            if (player.mediaItemCount > 0) {
                player.prepare()
                player.play()
            } else {
                stopForeground(Service.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return START_NOT_STICKY
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 履歴からアプリを消しても再生は止めない（終了はアプリ内の「終了」ボタンで）
        saveState(sync = true)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        floating?.hideAll()
        floating = null
        saveState(sync = true)
        session?.run {
            player.release()
            release()
        }
        session = null
        instance = null
        PlayerWidget.updateAll(this)
        super.onDestroy()
    }

    // ---- 操作 ----

    fun loadFolder(folder: Uri, newTracks: List<Track>) {
        // フォルダを選び直しても（新しいファイルを足した時など）、今の曲があればその位置から続ける
        val prefs = Prefs.get(this)
        val currentId = player.currentMediaItem?.mediaId ?: prefs.getString(Prefs.keyCurrent(this), null)
        val currentPos = if (player.currentMediaItem != null) player.currentPosition
            else prefs.getLong(Prefs.keyPosition(this), 0L)
        val index = newTracks.indexOfFirst { it.uri.toString() == currentId }
        tracks = newTracks
        prefs.edit().putString(Prefs.KEY_FOLDER, folder.toString()).apply()
        player.setMediaItems(
            newTracks.map { it.toMediaItem() },
            index.coerceAtLeast(0),
            if (index >= 0) currentPos.coerceAtLeast(0) else 0L
        )
        applyModeParams()
        player.prepare()
        saveState()
        PlayerWidget.updateAll(this)
        floating?.refresh()
    }

    /**
     * 音楽モード：選んだアルバムなどを読み込み、index の曲から再生する（途中まで聴いた曲は続きから）。
     * shuffle = true の時は、ランダムな曲から始めて、以降もランダムな順番で再生する。
     */
    fun loadMusic(source: String, label: String, newTracks: List<Track>, index: Int, shuffle: Boolean = false) {
        if (newTracks.isEmpty()) return
        tracks = newTracks
        Prefs.get(this).edit()
            .putString(Prefs.KEY_MUSIC_SOURCE, source)
            .putString(Prefs.KEY_MUSIC_SOURCE_NAME, label)
            .putBoolean(Prefs.KEY_MUSIC_SHUFFLE, shuffle)
            .apply()
        player.shuffleModeEnabled = shuffle
        val i = if (shuffle) newTracks.indices.random() else index.coerceIn(0, newTracks.size - 1)
        val start = Prefs.getSongPosition(this, newTracks[i].uri.toString())
        player.setMediaItems(newTracks.map { it.toMediaItem() }, i, start)
        applyModeParams()
        player.prepare()
        player.play()
        saveState()
        PlayerWidget.updateAll(this)
        floating?.refresh()
    }

    /**
     * タグを書き換えた後に、今の曲の一覧を読み直す（曲名の表示を新しくし、書き換えたファイルを開き直す）。
     * 今の曲と位置はそのまま。
     */
    fun refreshMusicAfterTagEdit() {
        if (!Prefs.isMusic(this)) return
        val source = Prefs.get(this).getString(Prefs.KEY_MUSIC_SOURCE, null) ?: return
        val list = MusicLibrary.songs(this, source)
        if (list.isEmpty()) return
        val currentId = player.currentMediaItem?.mediaId
        val position = player.currentPosition
        val index = list.indexOfFirst { it.uri.toString() == currentId }
        tracks = list
        player.setMediaItems(
            list.map { it.toMediaItem() }, index.coerceAtLeast(0), if (index >= 0) position else 0L
        )
        applyModeParams()
        player.prepare()
        saveState()
        PlayerWidget.updateAll(this)
        floating?.refresh()
    }

    /** ラジオ ⇄ 音楽 の切り替え。今のモードの曲・位置を保存してから、もう一方の続きを読み込む */
    fun switchMode(toMusic: Boolean) {
        if (Prefs.isMusic(this) == toMusic) return
        saveState(sync = true)
        player.pause()
        Prefs.get(this).edit()
            .putString(Prefs.KEY_MODE, if (toMusic) Prefs.MODE_MUSIC else Prefs.MODE_RADIO)
            .commit()
        tracks = emptyList()
        player.shuffleModeEnabled = false
        player.clearMediaItems()
        restoreState()
        applyModeParams()
        PlayerWidget.updateAll(this)
        floating?.refresh()
        floating?.onStateChanged()
    }

    /** 削除したファイルを再生リストから外す */
    fun removeTracks(uris: Set<String>) {
        if (uris.isEmpty()) return
        for (i in player.mediaItemCount - 1 downTo 0) {
            if (player.getMediaItemAt(i).mediaId in uris) player.removeMediaItem(i)
        }
        tracks = tracks.filter { it.uri.toString() !in uris }
        uris.forEach { Prefs.setSongPosition(this, it, 0L) }
        if (player.mediaItemCount == 0) {
            Prefs.get(this).edit().remove(Prefs.keyCurrent(this)).remove(Prefs.keyTitle(this)).apply()
        } else {
            saveState()
        }
        PlayerWidget.updateAll(this)
        floating?.refresh()
        floating?.onStateChanged()
    }

    fun togglePlay() {
        if (player.isPlaying) {
            player.pause()
        } else {
            if (player.mediaItemCount == 0) return
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            player.play()
        }
    }

    fun seekBy(ms: Long) = seekWithin(player, ms)

    /** 曲全体の割合（0.0〜1.0）の位置へ移動 */
    fun seekToFraction(fraction: Float) {
        val duration = player.duration
        if (duration == C.TIME_UNSET || duration <= 0) return
        player.seekTo((duration * fraction.coerceIn(0f, 1f)).toLong())
    }

    // ---- 曲ごとの再生位置 ----

    /** 曲の終わりからこの時間以内で離れた場合は「聴き終わった」として、次は最初から */
    private val END_MARGIN_MS = 5_000L

    /**
     * 別の曲に移った時：前の曲の位置を保存し、移った先の曲に保存位置があればそこから再生する。
     * 最後まで聴き終わって次の曲に進んだ場合は、前の曲の保存位置を消す（次は最初から）。
     */
    private fun handleSongChange(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
        if (old.mediaItemIndex == new.mediaItemIndex) return // 同じ曲の中でのシーク
        val oldId = old.mediaItem?.mediaId
        if (oldId != null) {
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                Prefs.setSongPosition(this, oldId, 0L)
            } else {
                Prefs.setSongPosition(this, oldId, old.positionMs)
            }
        }
        val newId = new.mediaItem?.mediaId ?: return
        if (new.positionMs > 1_000L) return // 位置を指定して移った場合はそのまま
        val saved = Prefs.getSongPosition(this, newId)
        if (saved > 0L) player.seekTo(saved)
    }

    /** 今の曲の位置を曲ごとの記録にも残す（終わり際なら消す） */
    private fun saveSongPosition(item: MediaItem) {
        val pos = player.currentPosition
        val duration = player.duration
        val nearEnd = duration != C.TIME_UNSET && duration > 0 && pos >= duration - END_MARGIN_MS
        Prefs.setSongPosition(this, item.mediaId, if (nearEnd) 0L else pos)
    }

    // ---- キー（音楽モード・全曲共通） ----

    /** 今のキー（半音）。原曲キーなら 0。ラジオモードは常に 0 */
    fun currentKey(): Int =
        if (!Prefs.isMusic(this)) 0 else Prefs.get(this).getInt(Prefs.KEY_MUSIC_KEY, 0)

    /** キーを半音単位で上げ下げする。一度決めたら以後の曲もすべて同じキー */
    fun changeKey(delta: Int) = setKey(currentKey() + delta)

    fun setKey(semitones: Int) {
        if (!Prefs.isMusic(this)) return
        Prefs.get(this).edit().putInt(Prefs.KEY_MUSIC_KEY, semitones.coerceIn(MIN_KEY, MAX_KEY)).apply()
        applyModeParams()
    }

    /**
     * モードに合わせて速度とキーを反映する。
     * ラジオ：保存した速度・原曲キー ／ 音楽：等速・曲ごとのキー
     */
    private fun applyModeParams() {
        val music = Prefs.isMusic(this)
        val speed = if (music) 1f else Prefs.get(this).getFloat(Prefs.KEY_SPEED, 1f)
        val pitch = pitchOf(currentKey())
        val now = player.playbackParameters
        if (now.speed != speed || now.pitch != pitch) player.playbackParameters = PlaybackParameters(speed, pitch)
    }

    fun currentTitle(): String? = player.currentMediaItem?.mediaMetadata?.title?.toString()

    fun exitApp() {
        saveState(sync = true)
        floating?.hideAll()
        exiting = true
        player.pause()
        player.stop()
        stopForeground(Service.STOP_FOREGROUND_REMOVE)
        stopSelf()
        PlayerWidget.updateAll(this)
    }

    // ---- 状態の保存・復元 ----

    /** sync = true の時は、その場でディスクに書き終えてから戻る（直後に止められても消えない） */
    private fun saveState(sync: Boolean = false) {
        if (!::player.isInitialized) return
        val item = player.currentMediaItem ?: return
        saveSongPosition(item)
        val e = Prefs.get(this).edit()
            .putString(Prefs.keyCurrent(this), item.mediaId)
            .putString(Prefs.keyTitle(this), item.mediaMetadata.title?.toString())
            .putLong(Prefs.keyPosition(this), player.currentPosition.coerceAtLeast(0))
        if (sync) e.commit() else e.apply()
    }

    /** 起動時にフォルダが読めなかった場合など、曲が空なら読み込み直す */
    fun ensureLoaded() {
        if (player.mediaItemCount == 0) {
            restoreState()
            PlayerWidget.updateAll(this)
            floating?.refresh()
        }
    }

    private fun restoreState() {
        val prefs = Prefs.get(this)
        applyModeParams()
        val found = try {
            if (Prefs.isMusic(this)) {
                val source = prefs.getString(Prefs.KEY_MUSIC_SOURCE, null) ?: return
                MusicLibrary.songs(this, source)
            } else {
                val folder = prefs.getString(Prefs.KEY_FOLDER, null) ?: return
                TrackScanner.scan(this, Uri.parse(folder))
            }
        } catch (e: Exception) {
            emptyList()
        }
        if (found.isEmpty()) return
        tracks = found
        val current = prefs.getString(Prefs.keyCurrent(this), null)
        val index = found.indexOfFirst { it.uri.toString() == current }
        val position = if (index >= 0) prefs.getLong(Prefs.keyPosition(this), 0L) else 0L
        // シャッフルは音楽モードの時だけ
        player.shuffleModeEnabled = Prefs.isMusic(this) && prefs.getBoolean(Prefs.KEY_MUSIC_SHUFFLE, false)
        player.setMediaItems(found.map { it.toMediaItem() }, index.coerceAtLeast(0), position)
        applyModeParams()
        player.prepare()
    }

    private fun startForegroundPlaceholder() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "再生の開始", NotificationManager.IMPORTANCE_LOW)
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("再生を準備しています")
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }
}
