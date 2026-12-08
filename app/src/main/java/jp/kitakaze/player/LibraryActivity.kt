package jp.kitakaze.player

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AlignmentSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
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

    /**
     * 画面に出している一覧1つ分。rows が表示する文字、onTap が押した時の動き。
     * rebuild はタグを書き換えた後に一覧を作り直すためのもの。
     */
    private class Page(
        val header: String, val rows: List<CharSequence>,
        val rebuild: (() -> Page)? = null, val onTap: (Int) -> Unit
    )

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
        push(artistsPage())
    }

    private fun artistsPage(): Page {
        val artists = MusicLibrary.artists(this)
        if (artists.isEmpty()) return Page("曲が見つかりませんでした", emptyList(), ::artistsPage) { }
        return Page("アーティスト（${artists.size}）", artists.map { "${it.name}（${it.count}曲）" }, ::artistsPage) { i ->
            showAlbums(artists[i].name, reset = false)
        }
    }

    /** ジャンル一覧 → ジャンルを選ぶと、そのジャンルの全曲再生・シャッフルと、アーティスト一覧 */
    private fun showGenres() {
        stack.clear()
        push(genresPage())
    }

    private fun genresPage(): Page {
        val genres = MusicLibrary.genres(this)
        if (genres.isEmpty()) return Page("曲が見つかりませんでした", emptyList(), ::genresPage) { }
        return Page("ジャンル（${genres.size}）", genres.map { "${it.name}（${it.count}曲）" }, ::genresPage) { i ->
            showGenre(genres[i].name)
        }
    }

    private fun showGenre(genre: String) = push(genrePage(genre))

    private fun genrePage(genre: String): Page {
        val artists = MusicLibrary.artists(this, genre)
        val rows = listOf("▶ このジャンルの全曲", "🔀 このジャンルの全曲をシャッフル再生") +
            artists.map { "${it.name}（${it.count}曲）" }
        return Page(genre, rows, { genrePage(genre) }) { i ->
            val source = MusicLibrary.genreSource(genre)
            when (i) {
                0 -> showSongs(source, genre)
                1 -> {
                    val songs = MusicLibrary.songs(this, source)
                    if (songs.isNotEmpty()) play(source, genre, songs, 0, shuffle = true)
                }
                else -> showAlbums(artists[i - 2].name, reset = false)
            }
        }
    }

    /** artist が null なら全アルバム。アーティストから来た時は先頭に「全曲」を付ける */
    private fun showAlbums(artist: String?, reset: Boolean) {
        if (reset) stack.clear()
        push(albumsPage(artist))
    }

    private fun albumsPage(artist: String?): Page {
        val albums = MusicLibrary.albums(this, artist)
        val rows = mutableListOf<CharSequence>()
        if (artist != null) {
            rows += "▶ このアーティストの全曲"
            rows += "🔀 このアーティストの全曲をシャッフル再生"
        }
        // 全アルバムの一覧：アーティスト名はそのアーティストの最初のアルバムにだけ出す
        var previousArtist: String? = null
        rows += albums.map {
            val label = "${it.name}（${it.count}曲）"
            when {
                artist != null -> label
                it.artist.equals(previousArtist, ignoreCase = true) -> albumRow(null, label)
                else -> {
                    previousArtist = it.artist
                    albumRow(it.artist, label)
                }
            }
        }
        val offset = if (artist != null) 2 else 0
        return Page(artist ?: "アルバム（${albums.size}）", rows, { albumsPage(artist) }) { i ->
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
        }
    }

    /** アルバム一覧の1行：上にアーティスト名（少し大きい太字）、下にアルバム名。どちらも中央寄せ。artist が null ならアルバム名だけ */
    private fun albumRow(artist: String?, album: String): CharSequence {
        val b = SpannableStringBuilder()
        if (artist != null) { // 同じアーティストの2つ目以降は名前を出さない
            b.append(artist)
            b.setSpan(StyleSpan(Typeface.BOLD), 0, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            b.setSpan(RelativeSizeSpan(1.12f), 0, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            b.append("\n")
        }
        b.append(album)
        b.setSpan(AlignmentSpan.Standard(Layout.Alignment.ALIGN_CENTER), 0, b.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        return b
    }

    private fun showSongs(source: String, label: String) = push(songsPage(source, label))

    private fun songsPage(source: String, label: String): Page {
        val songs = MusicLibrary.songs(this, source)
        // 一覧の上に並べる操作（その下に曲が続く）
        val actions = mutableListOf<Pair<String, () -> Unit>>(
            "▶ 最初から順に再生（${songs.size}曲）" to { if (songs.isNotEmpty()) play(source, label, songs, 0) },
            "🔀 シャッフル再生" to { if (songs.isNotEmpty()) play(source, label, songs, 0, shuffle = true) },
            "✏ タグを見る・編集・削除" to { openTagEditor(source, label) }
        )
        if (source == MusicLibrary.SOURCE_ALL) {
            actions += "🔍 重複している曲を探す" to { openTagEditor(MusicLibrary.SOURCE_DUPLICATES, "重複している曲") }
        }
        val rows = actions.map { it.first } + songs.mapIndexed { i, t -> "${i + 1}. ${t.name}" }
        return Page(label, rows, { songsPage(source, label) }) { i ->
            if (i < actions.size) actions[i].second() else play(source, label, songs, i - actions.size)
        }
    }

    private fun openTagEditor(source: String, label: String) {
        startActivity(
            Intent(this, TagEditorActivity::class.java)
                .putExtra(TagEditorActivity.EXTRA_SOURCE, source)
                .putExtra(TagEditorActivity.EXTRA_LABEL, label)
        )
    }

    /** タグ編集から戻ってきたら、出している一覧を全部作り直す */
    override fun onResume() {
        super.onResume()
        if (MusicLibrary.changed) {
            MusicLibrary.changed = false
            val rebuilt = stack.map { it.rebuild?.invoke() ?: it }
            stack.clear()
            stack.addAll(rebuilt)
            render()
        }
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
