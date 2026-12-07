package jp.kitakaze.player

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast

/**
 * 音楽モードの曲選び。アーティスト → アルバム → 曲 の順にたどって、曲を選ぶとそこから再生する。
 * 「戻る」（またはスマホの戻る操作）で1つ前の一覧に戻る。
 */
class LibraryActivity : Activity() {

    /** 画面に出している一覧1つ分。rows が表示する文字、onTap が押した時の動き */
    private class Page(val header: String, val rows: List<String>, val onTap: (Int) -> Unit)

    private val stack = ArrayDeque<Page>()
    private lateinit var listView: ListView
    private lateinit var headerView: TextView
    private lateinit var backButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_library)
        listView = findViewById(R.id.lib_list)
        headerView = findViewById(R.id.lib_header)
        backButton = findViewById(R.id.btn_lib_back)

        findViewById<Button>(R.id.tab_artist).setOnClickListener { showArtists() }
        findViewById<Button>(R.id.tab_album).setOnClickListener { showAlbums(null, reset = true) }
        findViewById<Button>(R.id.tab_genre).setOnClickListener { showGenres() }
        findViewById<Button>(R.id.tab_all).setOnClickListener {
            stack.clear()
            showSongs(MusicLibrary.SOURCE_ALL, "全曲")
        }
        backButton.setOnClickListener { goBack() }
        listView.setOnItemClickListener { _, _, position, _ -> stack.lastOrNull()?.onTap?.invoke(position) }

        if (!MusicLibrary.hasPermission(this)) {
            Toast.makeText(this, "音楽ファイルを読む許可がありません", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        showArtists()
    }

    private fun push(page: Page) {
        stack.addLast(page)
        render()
    }

    private fun render() {
        val page = stack.lastOrNull() ?: return
        headerView.text = page.header
        listView.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, page.rows)
        backButton.visibility = if (stack.size > 1) View.VISIBLE else View.INVISIBLE
    }

    private fun goBack() {
        if (stack.size > 1) {
            stack.removeLast()
            render()
        } else {
            finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = goBack()

    // ---- 一覧 ----

    private fun showArtists() {
        stack.clear()
        val artists = MusicLibrary.artists(this)
        if (artists.isEmpty()) {
            push(Page("曲が見つかりませんでした", emptyList()) { })
            return
        }
        push(Page("アーティスト（${artists.size}）", artists.map { "${it.name}（${it.count}曲）" }) { i ->
            showAlbums(artists[i].name, reset = false)
        })
    }

    /** ジャンル一覧 → ジャンルを選ぶと、そのジャンルの全曲再生・シャッフルと、アーティスト一覧 */
    private fun showGenres() {
        stack.clear()
        val genres = MusicLibrary.genres(this)
        if (genres.isEmpty()) {
            push(Page("曲が見つかりませんでした", emptyList()) { })
            return
        }
        push(Page("ジャンル（${genres.size}）", genres.map { "${it.name}（${it.count}曲）" }) { i ->
            showGenre(genres[i].name)
        })
    }

    private fun showGenre(genre: String) {
        val artists = MusicLibrary.artists(this, genre)
        val rows = listOf("▶ このジャンルの全曲", "🔀 このジャンルの全曲をシャッフル再生") +
            artists.map { "${it.name}（${it.count}曲）" }
        push(Page(genre, rows) { i ->
            val source = MusicLibrary.genreSource(genre)
            when (i) {
                0 -> showSongs(source, genre)
                1 -> {
                    val songs = MusicLibrary.songs(this, source)
                    if (songs.isNotEmpty()) play(source, genre, songs, 0, shuffle = true)
                }
                else -> showAlbums(artists[i - 2].name, reset = false)
            }
        })
    }

    /** artist が null なら全アルバム。アーティストから来た時は先頭に「全曲」を付ける */
    private fun showAlbums(artist: String?, reset: Boolean) {
        if (reset) stack.clear()
        val albums = MusicLibrary.albums(this, artist)
        val rows = mutableListOf<String>()
        if (artist != null) {
            rows += "▶ このアーティストの全曲"
            rows += "🔀 このアーティストの全曲をシャッフル再生"
        }
        rows += albums.map {
            if (artist == null) "${it.name}\n${it.artist}（${it.count}曲）" else "${it.name}（${it.count}曲）"
        }
        val offset = if (artist != null) 2 else 0
        push(Page(artist ?: "アルバム（${albums.size}）", rows) { i ->
            when {
                artist != null && i == 0 -> showSongs(MusicLibrary.artistSource(artist), artist)
                artist != null && i == 1 -> {
                    val source = MusicLibrary.artistSource(artist)
                    val songs = MusicLibrary.songs(this, source)
                    if (songs.isNotEmpty()) play(source, artist, songs, 0, shuffle = true)
                }
                else -> {
                    val album = albums[i - offset]
                    showSongs(album.source, album.name)
                }
            }
        })
    }

    private fun showSongs(source: String, label: String) {
        val songs = MusicLibrary.songs(this, source)
        val rows = listOf("▶ 最初から順に再生（${songs.size}曲）", "🔀 シャッフル再生") +
            songs.mapIndexed { i, t -> "${i + 1}. ${t.name}" }
        push(Page(label, rows) { i ->
            when {
                songs.isEmpty() -> Unit
                i == 0 -> play(source, label, songs, 0)
                i == 1 -> play(source, label, songs, 0, shuffle = true)
                else -> play(source, label, songs, i - 2)
            }
        })
    }

    private fun play(source: String, label: String, songs: List<Track>, index: Int, shuffle: Boolean = false) {
        val service = PlaybackService.instance
        if (service == null) {
            Toast.makeText(this, "プレーヤーが起動していません。もう一度お試しください", Toast.LENGTH_SHORT).show()
            return
        }
        service.loadMusic(source, label, songs, index, shuffle)
        if (shuffle) Toast.makeText(this, "シャッフル再生します", Toast.LENGTH_SHORT).show()
        finish()
    }
}
