package jp.kitakaze.player

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore

/**
 * 音楽モード用：スマホに入っている曲を、曲の情報（タグ）のアーティスト・アルバムで振り分けて読む。
 * 選んだ範囲は「source」という文字列で保存する（all / artist:名前 / album:番号）。
 */
object MusicLibrary {

    data class Artist(val name: String, val count: Int)
    data class Album(val id: Long, val name: String, val artist: String, val count: Int)

    const val SOURCE_ALL = "all"
    fun artistSource(name: String) = "artist:$name"
    fun albumSource(id: Long) = "album:$id"

    val permission: String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    fun hasPermission(context: Context): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private data class Song(
        val id: Long, val title: String, val artist: String,
        val albumId: Long, val album: String, val track: Int
    )

    private fun clean(s: String?, fallback: String): String =
        if (s.isNullOrBlank() || s == MediaStore.UNKNOWN_STRING) fallback else s

    private fun allSongs(context: Context): List<Song> {
        if (!hasPermission(context)) return emptyList()
        val out = mutableListOf<Song>()
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.DISPLAY_NAME
        )
        try {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, projection,
                "${MediaStore.Audio.Media.IS_MUSIC} != 0", null, null
            )?.use { c ->
                while (c.moveToNext()) {
                    val fileName = c.getString(6) ?: ""
                    out += Song(
                        id = c.getLong(0),
                        title = clean(c.getString(1), fileName.substringBeforeLast('.')),
                        artist = clean(c.getString(2), "（アーティスト不明）"),
                        albumId = c.getLong(3),
                        album = clean(c.getString(4), "（アルバム不明）"),
                        track = c.getInt(5)
                    )
                }
            }
        } catch (e: Exception) {
            return emptyList()
        }
        return out
    }

    private val byName: Comparator<String> = String.CASE_INSENSITIVE_ORDER

    fun artists(context: Context): List<Artist> =
        allSongs(context).groupBy { it.artist }
            .map { (name, songs) -> Artist(name, songs.size) }
            .sortedWith(compareBy<Artist, String>(byName) { it.name })

    /** artist を指定すると、そのアーティストの曲が入っているアルバムだけ */
    fun albums(context: Context, artist: String? = null): List<Album> {
        val songs = allSongs(context)
        val wanted = if (artist == null) null else songs.filter { it.artist == artist }.map { it.albumId }.toSet()
        return songs.filter { wanted == null || it.albumId in wanted }
            .groupBy { it.albumId }
            .map { (id, list) ->
                val artists = list.map { it.artist }.distinct()
                Album(id, list.first().album, if (artists.size == 1) artists[0] else "いろいろなアーティスト", list.size)
            }
            .sortedWith(compareBy<Album, String>(byName) { it.name })
    }

    /** source に当てはまる曲を、再生する順番で */
    fun songs(context: Context, source: String): List<Track> {
        val all = allSongs(context)
        val picked = when {
            source.startsWith("album:") -> {
                val id = source.removePrefix("album:").toLongOrNull()
                all.filter { it.albumId == id }.sortedWith(compareBy<Song>({ it.track }, { it.title }))
            }
            source.startsWith("artist:") -> {
                val name = source.removePrefix("artist:")
                all.filter { it.artist == name }
                    .sortedWith(compareBy<Song, String>(byName) { it.album }.thenBy { it.track }.thenBy { it.title })
            }
            else -> all.sortedWith(compareBy<Song, String>(byName) { it.title })
        }
        return picked.map {
            Track(
                ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, it.id),
                it.title, it.title, it.artist
            )
        }
    }
}
