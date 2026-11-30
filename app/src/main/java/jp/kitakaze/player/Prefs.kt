package jp.kitakaze.player

import android.content.Context
import android.content.SharedPreferences

/** 前回の続きから再生するための保存領域 */
object Prefs {
    const val KEY_FOLDER = "folder"
    const val KEY_CURRENT = "current_uri"
    const val KEY_TITLE = "current_title"
    const val KEY_POSITION = "position"
    const val KEY_SPEED = "speed"
    const val KEY_FLOAT_ON = "float_on"
    const val KEY_FLOAT_STYLE = "float_style"
    const val KEY_FLOAT_X = "float_x"
    const val KEY_FLOAT_Y = "float_y"

    // ---- モード（ラジオ／音楽）----
    // 「今の曲・位置」はモードごとに別々に保存する（音楽モードは頭に m_ を付ける）
    const val KEY_MODE = "mode"
    const val MODE_RADIO = "radio"
    const val MODE_MUSIC = "music"
    const val KEY_MUSIC_SOURCE = "m_source"        // 音楽モードで選んだ範囲（全曲／アーティスト／アルバム）
    const val KEY_MUSIC_SOURCE_NAME = "m_source_name"
    const val KEY_MUSIC_SHUFFLE = "m_shuffle"      // 音楽モードでシャッフル再生中か
    const val KEY_MUSIC_KEY = "m_key"              // 音楽モードのキー（半音）。全曲共通

    fun isMusic(context: Context): Boolean =
        get(context).getString(KEY_MODE, MODE_RADIO) == MODE_MUSIC

    private fun byMode(context: Context, base: String) = if (isMusic(context)) "m_$base" else base
    fun keyCurrent(context: Context) = byMode(context, KEY_CURRENT)
    fun keyTitle(context: Context) = byMode(context, KEY_TITLE)
    fun keyPosition(context: Context) = byMode(context, KEY_POSITION)

    /** 曲ごとの再生位置（ミリ秒）。途中で別の曲に移っても、戻った時に続きから再生する */
    private const val SONG_POS_PREFIX = "pos_"

    fun getSongPosition(context: Context, mediaId: String): Long =
        get(context).getLong(SONG_POS_PREFIX + mediaId, 0L)

    fun setSongPosition(context: Context, mediaId: String, ms: Long) {
        val e = get(context).edit()
        if (ms <= 0L) e.remove(SONG_POS_PREFIX + mediaId) else e.putLong(SONG_POS_PREFIX + mediaId, ms)
        e.apply()
    }

    /** 曲ごとのキー（半音単位）。曲のURIごとに別々に保存する */
    private const val KEY_PITCH_PREFIX = "key_"

    fun getSongKey(context: Context, mediaId: String?): Int =
        if (mediaId == null) 0 else get(context).getInt(KEY_PITCH_PREFIX + mediaId, 0)

    fun setSongKey(context: Context, mediaId: String, semitones: Int) {
        val e = get(context).edit()
        if (semitones == 0) e.remove(KEY_PITCH_PREFIX + mediaId) else e.putInt(KEY_PITCH_PREFIX + mediaId, semitones)
        e.apply()
    }

    fun get(context: Context): SharedPreferences =
        context.getSharedPreferences("player", Context.MODE_PRIVATE)
}
