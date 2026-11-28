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
