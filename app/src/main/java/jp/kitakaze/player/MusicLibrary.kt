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
    /** 曲名とアーティストが同じ曲（重複の候補）だけ */
    const val SOURCE_DUPLICATES = "dups"
    private const val SEP = "\u0001"
    fun artistSource(name: String) = "artist:$name"
    fun genreSource(name: String) = "genre:$name"
    private const val NO_GENRE = "（ジャンル不明）"

    /*
     * アルバムは「アルバム名＋アーティスト」でまとめる。
     * （Androidの番号は入っているフォルダが違うと別アルバムになるため、番号は使わない）
     */
    private fun norm(s: String) = s.trim().lowercase()

    /** 重複探し用：全角・半角、大文字・小文字、空白の違いを無視して比べる */
    private fun loose(s: String) =
        java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC).lowercase().replace(Regex("\\s+"), "")

    val permission: String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    fun hasPermission(context: Context): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private data class Song(
        val id: Long, val title: String, val artist: String, val albumArtist: String,
        val albumId: Long, val album: String, val track: Int, val genre: String,
        // ここから下はタグ編集用（タグに入っているそのままの値。無ければ空）
        val rawArtist: String = "", val rawAlbum: String = "", val rawAlbumArtist: String = "",
        val rawGenre: String = "", val year: Int = 0,
        val fileName: String = "", val mime: String = "", val path: String? = null,
        val durationMs: Long = 0
    ) {
        // アルバムは「アルバム名＋アーティスト」でまとめる（アルバムアーティストは使わない）
        /** 同じ曲かどうかを比べるための文字（曲名＋アーティスト） */
        val sameSongKey get() = loose(title.replace(Regex("^\\d{1,3}[\\s._-]+"), "")) + SEP + loose(artist)

        val albumKey get() = norm(album) + SEP + norm(artist)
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
            MediaStore.Audio.Media.YEAR,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.DURATION,
            "_data", // ファイルの場所（タグ編集後に読み直してもらうため）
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
                fun str(col: String): String? {
                    val i = c.getColumnIndex(col)
                    return if (i < 0 || c.isNull(i)) null else c.getString(i)
                }
                fun int(col: String): Int {
                    val i = c.getColumnIndex(col)
                    return if (i < 0 || c.isNull(i)) 0 else c.getInt(i)
                }
                fun raw(s: String?) = if (s.isNullOrBlank() || s == MediaStore.UNKNOWN_STRING) "" else s
                while (c.moveToNext()) {
                    val id = c.getLong(c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID))
                    val fileName = str(MediaStore.Audio.Media.DISPLAY_NAME) ?: ""
                    val artist = clean(str(MediaStore.Audio.Media.ARTIST), "（アーティスト不明）")
                    val albumArtistRaw = str("album_artist")
                    val genreRaw = str("genre") ?: oldGenres[id]
                    out += Song(
                        id = id,
                        title = clean(str(MediaStore.Audio.Media.TITLE), fileName.substringBeforeLast('.')),
                        artist = artist,
                        albumArtist = clean(albumArtistRaw, artist),
                        albumId = c.getLong(c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)),
                        album = clean(str(MediaStore.Audio.Media.ALBUM), "（アルバム不明）"),
                        track = int(MediaStore.Audio.Media.TRACK),
                        genre = clean(genreRaw, NO_GENRE).trim(),
                        rawArtist = raw(str(MediaStore.Audio.Media.ARTIST)),
                        rawAlbum = raw(str(MediaStore.Audio.Media.ALBUM)),
                        rawAlbumArtist = raw(albumArtistRaw),
                        rawGenre = raw(genreRaw).trim(),
                        year = int(MediaStore.Audio.Media.YEAR),
                        fileName = fileName,
                        mime = str(MediaStore.Audio.Media.MIME_TYPE) ?: "",
                        path = str("_data"),
                        durationMs = c.getColumnIndex(MediaStore.Audio.Media.DURATION).let { i ->
                            if (i < 0 || c.isNull(i)) 0L else c.getLong(i)
                        }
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
                Album("albumkey:$key", list.first().album, list.first().artist, list.size)
            }
        } else {
            songs.filter { it.artist == artist }.groupBy { norm(it.album) }.map { (name, list) ->
                Album("artistalbum:$artist$SEP$name", list.first().album, artist, list.size)
            }
        }
        // 全アルバムの一覧はアーティスト順（同じアーティストの中ではアルバム名順）
        return if (artist == null) {
            grouped.sortedWith(compareBy<Album, String>(byName) { it.artist }.thenBy(byName) { it.name })
        } else {
            grouped.sortedWith(compareBy<Album, String>(byName) { it.name })
        }
    }

    /** source に当てはまる曲を、再生する順番で */
    fun songs(context: Context, source: String): List<Track> =
        pick(context, source).map {
            Track(
                ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, it.id),
                it.title, it.title, it.artist
            )
        }

    /** タグ編集画面の1行分（値はタグに入っているそのまま。無ければ空） */
    data class TagRow(
        val uri: android.net.Uri, val title: String, val track: String, val artist: String,
        val album: String, val albumArtist: String, val genre: String, val year: String,
        val fileName: String, val isMp3: Boolean, val path: String?,
        val length: String = "", val folder: String = "",
        /** 重複探しで、同じ曲どうしに同じ番号を振る（表の色分け用）。普段は行の番号 */
        val group: Int = 0
    )

    /** タグを書き換えたら true にする（曲選びの一覧を作り直す合図） */
    @Volatile var changed = false

    fun tagRows(context: Context, source: String): List<TagRow> {
        val picked = pick(context, source)
        var group = -1
        var previousKey: String? = null
        return picked.mapIndexed { index, song ->
            if (source == SOURCE_DUPLICATES) {
                if (song.sameSongKey != previousKey) group++
                previousKey = song.sameSongKey
            } else {
                group = index
            }
            TagRow(
                uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, song.id),
                title = song.title,
                track = if (song.track > 0) (song.track % 1000).toString() else "",
                artist = song.rawArtist, album = song.rawAlbum, albumArtist = song.rawAlbumArtist,
                genre = song.rawGenre, year = if (song.year > 0) song.year.toString() else "",
                fileName = song.fileName,
                isMp3 = song.mime == "audio/mpeg" || song.fileName.endsWith(".mp3", ignoreCase = true),
                path = song.path,
                length = formatLength(song.durationMs),
                folder = song.path?.let { p ->
                    // 「…/Music/Mr.Children/BOLERO/曲.mp3」→「Mr.Children/BOLERO」
                    p.substringBeforeLast('/').split('/').takeLast(2).joinToString("/")
                } ?: "",
                group = group
            )
        }
    }

    private fun formatLength(ms: Long): String {
        if (ms <= 0) return ""
        val sec = ms / 1000
        return "%d:%02d".format(sec / 60, sec % 60)
    }

    /** タグ編集の入力候補：今ライブラリにある値の一覧（項目ごと） */
    fun candidates(context: Context): Map<Id3Writer.Field, List<String>> {
        val all = allSongs(context)
        fun list(values: List<String>) =
            values.map { it.trim() }.filter { it.isNotEmpty() }.distinct().sortedWith(byName)
        val artists = all.map { it.rawArtist }
        return mapOf(
            Id3Writer.Field.ARTIST to list(artists),
            Id3Writer.Field.ALBUM to list(all.map { it.rawAlbum }),
            Id3Writer.Field.ALBUM_ARTIST to list(all.map { it.rawAlbumArtist } + artists),
            Id3Writer.Field.GENRE to list(all.map { it.rawGenre }),
            Id3Writer.Field.YEAR to list(all.filter { it.year > 0 }.map { it.year.toString() }).sortedDescending()
        )
    }

    private fun pick(context: Context, source: String): List<Song> {
        val all = allSongs(context)
        val inAlbumOrder = compareBy<Song>({ it.track }, { it.title })
        val picked = when {
            source.startsWith("albumkey:") -> {
                val key = source.removePrefix("albumkey:")
                val found = all.filter { it.albumKey == key }
                // 以前の保存形式（アルバムアーティストでまとめていた頃）はアルバム名だけで探す
                (found.ifEmpty { all.filter { norm(it.album) == key.substringBefore(SEP) } })
                    .sortedWith(inAlbumOrder)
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
            source == SOURCE_DUPLICATES ->
                all.groupBy { it.sameSongKey }.values.filter { it.size >= 2 }
                    .sortedWith(compareBy<List<Song>, String>(byName) { it.first().title })
                    .flatMap { group -> group.sortedWith(compareBy<Song, String>(byName) { it.album }) }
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
        return picked
    }
}
