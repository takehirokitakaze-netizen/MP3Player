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
    data class Genre(val name: String, val count: Int)
    /** source：このアルバムを再生する時に使う文字列 */
    data class Album(val source: String, val name: String, val artist: String, val count: Int)

    const val SOURCE_ALL = "all"
    private const val SEP = "\u0001"
    fun artistSource(name: String) = "artist:$name"
    fun genreSource(name: String) = "genre:$name"
    private const val NO_GENRE = "（ジャンル不明）"

    /*
     * アルバムは「アルバム名＋アーティスト」でまとめる。
     * （Androidの番号は入っているフォルダが違うと別アルバムになるため、番号は使わない）
     */
    private fun norm(s: String) = s.trim().lowercase()

    val permission: String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    fun hasPermission(context: Context): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private data class Song(
        val id: Long, val title: String, val artist: String, val albumArtist: String,
        val albumId: Long, val album: String, val track: Int, val genre: String
    ) {
        val albumKey get() = norm(album) + SEP + norm(albumArtist)
    }

    private fun clean(s: String?, fallback: String): String =
        if (s.isNullOrBlank() || s == MediaStore.UNKNOWN_STRING) fallback else s

    private fun allSongs(context: Context): List<Song> {
        if (!hasPermission(context)) return emptyList()
        val out = mutableListOf<Song>()
        val projection = listOfNotNull(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.DISPLAY_NAME,
            // アルバムアーティストとジャンル（Android 11以上。無い曲はアーティストで代用）
            if (Build.VERSION.SDK_INT >= 30) MediaStore.Audio.Media.ALBUM_ARTIST else null,
            if (Build.VERSION.SDK_INT >= 30) MediaStore.Audio.Media.GENRE else null
        ).toTypedArray()
        // Android 10以下はジャンルが別の表にあるので、先に「曲の番号 → ジャンル」を作っておく
        val oldGenres = if (Build.VERSION.SDK_INT >= 30) emptyMap() else genresBeforeAndroid11(context)
        try {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, projection,
                "${MediaStore.Audio.Media.IS_MUSIC} != 0", null, null
            )?.use { c ->
                while (c.moveToNext()) {
                    val fileName = c.getString(6) ?: ""
                    val artist = clean(c.getString(2), "（アーティスト不明）")
                    out += Song(
                        id = c.getLong(0),
                        title = clean(c.getString(1), fileName.substringBeforeLast('.')),
                        artist = artist,
                        albumArtist = clean(if (c.columnCount > 7) c.getString(7) else null, artist),
                        albumId = c.getLong(3),
                        album = clean(c.getString(4), "（アルバム不明）"),
                        track = c.getInt(5),
                        genre = clean(
                            if (c.columnCount > 8) c.getString(8) else oldGenres[c.getLong(0)],
                            NO_GENRE
                        ).trim()
                    )
                }
            }
        } catch (e: Exception) {
            return emptyList()
        }
        return out
    }

    @Suppress("DEPRECATION")
    private fun genresBeforeAndroid11(context: Context): Map<Long, String> {
        val map = mutableMapOf<Long, String>()
        try {
            context.contentResolver.query(
                MediaStore.Audio.Genres.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Audio.Genres._ID, MediaStore.Audio.Genres.NAME), null, null, null
            )?.use { g ->
                while (g.moveToNext()) {
                    val genreId = g.getLong(0)
                    val name = g.getString(1) ?: continue
                    context.contentResolver.query(
                        MediaStore.Audio.Genres.Members.getContentUri("external", genreId),
                        arrayOf(MediaStore.Audio.Genres.Members.AUDIO_ID), null, null, null
                    )?.use { m ->
                        while (m.moveToNext()) map.putIfAbsent(m.getLong(0), name)
                    }
                }
            }
        } catch (_: Exception) { }
        return map
    }

    private val byName: Comparator<String> = String.CASE_INSENSITIVE_ORDER

    /** 曲が登録されているジャンル（大文字・小文字の違いはまとめる） */
    fun genres(context: Context): List<Genre> =
        allSongs(context).groupBy { norm(it.genre) }
            .map { (_, songs) -> Genre(songs.first().genre, songs.size) }
            .sortedWith(compareBy<Genre, String>(byName) { it.name })

    /** genre を指定すると、そのジャンルの曲があるアーティストだけ（曲数もそのジャンルの分） */
    fun artists(context: Context, genre: String? = null): List<Artist> =
        allSongs(context).filter { genre == null || norm(it.genre) == norm(genre) }
            .groupBy { it.artist }
            .map { (name, songs) -> Artist(name, songs.size) }
            .sortedWith(compareBy<Artist, String>(byName) { it.name })

    /**
     * artist が null なら全アルバム（アルバム名＋アルバムアーティストでまとめる）。
     * artist を指定すると、そのアーティストの曲をアルバム名だけでまとめる。
     */
    fun albums(context: Context, artist: String? = null): List<Album> {
        val songs = allSongs(context)
        val grouped = if (artist == null) {
            songs.groupBy { it.albumKey }.map { (key, list) ->
                Album("albumkey:$key", list.first().album, list.first().albumArtist, list.size)
            }
        } else {
            songs.filter { it.artist == artist }.groupBy { norm(it.album) }.map { (name, list) ->
                Album("artistalbum:$artist$SEP$name", list.first().album, artist, list.size)
            }
        }
        return grouped.sortedWith(compareBy<Album, String>(byName) { it.name })
    }

    /** source に当てはまる曲を、再生する順番で */
    fun songs(context: Context, source: String): List<Track> {
        val all = allSongs(context)
        val inAlbumOrder = compareBy<Song>({ it.track }, { it.title })
        val picked = when {
            source.startsWith("albumkey:") -> {
                val key = source.removePrefix("albumkey:")
                all.filter { it.albumKey == key }.sortedWith(inAlbumOrder)
            }
            source.startsWith("artistalbum:") -> {
                val (artist, name) = source.removePrefix("artistalbum:").split(SEP, limit = 2)
                    .let { it[0] to it.getOrElse(1) { "" } }
                all.filter { it.artist == artist && norm(it.album) == name }.sortedWith(inAlbumOrder)
            }
            source.startsWith("album:") -> { // 以前の保存形式（番号）
                val id = source.removePrefix("album:").toLongOrNull()
                all.filter { it.albumId == id }.sortedWith(inAlbumOrder)
            }
            source.startsWith("genre:") -> {
                val name = norm(source.removePrefix("genre:"))
                all.filter { norm(it.genre) == name }
                    .sortedWith(
                        compareBy<Song, String>(byName) { it.artist }
                            .thenBy(byName) { it.album }.thenBy { it.track }.thenBy { it.title }
                    )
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
