package jp.kitakaze.player

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.Button
import android.widget.CheckBox
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import jp.kitakaze.player.Id3Writer.Field
import jp.kitakaze.player.MusicLibrary.TagRow
import java.io.FileOutputStream

/**
 * 曲のタグ（曲名・アーティスト・アルバムなど）を一覧で見て、書き換える画面。
 * 左端に曲名を固定し、ほかの情報は横にスライドして見る。
 * 左の□で複数の曲を選んで「まとめて編集」、行をタップするとその1曲を編集。
 * 入力欄では、ライブラリにすでにある値を候補から選べる。
 */
class TagEditorActivity : Activity() {

    companion object {
        const val EXTRA_SOURCE = "source"
        const val EXTRA_LABEL = "label"
        private const val REQ_WRITE = 20
        private const val REQ_DELETE = 21
        private const val MAX_ROWS = 1000
        private const val LEFT_W = 170   // 曲名の列の幅（dp）
        private const val ROW_H = 52     // 1行の高さ（dp）
    }

    /** 横に並ぶ列。field が null の列は見るだけ（編集しない） */
    private class Col(val field: Field?, val title: String, val widthDp: Int, val get: (TagRow) -> String)

    private val cols = listOf(
        Col(Field.TRACK, "No.", 52) { it.track },
        Col(Field.ARTIST, "アーティスト", 170) { it.artist },
        Col(Field.ALBUM, "アルバム", 190) { it.album },
        Col(null, "長さ", 64) { it.length },
        Col(Field.ALBUM_ARTIST, "アルバムアーティスト", 170) { it.albumArtist },
        Col(Field.GENRE, "ジャンル", 130) { it.genre },
        Col(Field.YEAR, "年", 64) { it.year },
        Col(null, "フォルダ", 220) { it.folder }
    )

    /** 編集できる項目（列の順） */
    private val editableFields: List<Field> get() = cols.mapNotNull { it.field }

    private val fieldNames = mapOf(
        Field.TITLE to "曲名", Field.TRACK to "トラック番号", Field.ARTIST to "アーティスト",
        Field.ALBUM to "アルバム", Field.ALBUM_ARTIST to "アルバムアーティスト",
        Field.GENRE to "ジャンル", Field.YEAR to "年"
    )

    private lateinit var source: String
    private lateinit var label: String
    private var rows: List<TagRow> = emptyList()
    private val selected = mutableSetOf<Int>()
    private var candidates: Map<Field, List<String>> = emptyMap()

    private lateinit var headerText: TextView
    private lateinit var selectAllButton: Button
    private lateinit var editSelectedButton: Button
    private lateinit var deleteButton: Button
    private lateinit var leftCol: LinearLayout
    private lateinit var rightCols: LinearLayout
    private lateinit var headerScroll: HorizontalScrollView
    private val checkBoxes = mutableListOf<CheckBox>()
    private val rightRows = mutableListOf<LinearLayout>()

    /** 許可待ちの書き換え（曲と、変える項目） */
    private var pending: List<Pair<TagRow, Map<Field, String>>> = emptyList()
    private val handler = Handler(Looper.getMainLooper())

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        source = intent.getStringExtra(EXTRA_SOURCE) ?: MusicLibrary.SOURCE_ALL
        label = intent.getStringExtra(EXTRA_LABEL) ?: ""
        setContentView(buildLayout())
        reload()
    }

    // ---- 画面づくり ----

    private fun buildLayout(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(4))
        }
        headerText = TextView(this).apply {
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        root.addView(headerText)

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun button(text: String, onClick: () -> Unit) = Button(this).apply {
            this.text = text
            isAllCaps = false
            textSize = 13f
            setOnClickListener { onClick() }
            buttons.addView(this, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        selectAllButton = button("全て選択") { toggleSelectAll() }
        editSelectedButton = button("まとめて編集") { editSelected() }
        deleteButton = button("削除") { deleteSelected() }
        button("閉じる") { finish() }
        root.addView(buttons)

        // 列の見出し（横スライドは表の本体と連動）
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0x33FFFFFF)
        }
        header.addView(cell("曲名", LEFT_W, bold = true))
        headerScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val headerCols = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        cols.forEach { headerCols.addView(cell(it.title, it.widthDp, bold = true)) }
        headerScroll.addView(headerCols)
        header.addView(headerScroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })

        // 表の本体：縦スクロールの中に「曲名の列」と「横スライドする情報の列」
        val vertical = ScrollView(this)
        val table = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        leftCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        table.addView(leftCol, LinearLayout.LayoutParams(dp(LEFT_W), ViewGroup.LayoutParams.WRAP_CONTENT))
        val bodyScroll = HorizontalScrollView(this)
        rightCols = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bodyScroll.addView(rightCols)
        table.addView(bodyScroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        vertical.addView(table)
        root.addView(vertical, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        bodyScroll.setOnScrollChangeListener { _, x, _, _, _ -> if (headerScroll.scrollX != x) headerScroll.scrollTo(x, 0) }
        headerScroll.setOnScrollChangeListener { _, x, _, _, _ -> if (bodyScroll.scrollX != x) bodyScroll.scrollTo(x, 0) }

        root.addView(TextView(this).apply {
            text = "左の□で複数選んで「まとめて編集」／行をタップするとその曲を編集"
            textSize = 12f
            setPadding(0, dp(4), 0, 0)
        })
        return root
    }

    private fun cell(text: String, widthDp: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = 14f
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(6), dp(6), dp(6), dp(6))
        layoutParams = LinearLayout.LayoutParams(dp(widthDp), if (bold) ViewGroup.LayoutParams.WRAP_CONTENT else dp(ROW_H))
    }

    /** 曲の一覧を読み直して、表を作り直す */
    private fun reload() {
        val all = MusicLibrary.tagRows(this, source)
        rows = all.take(MAX_ROWS)
        candidates = MusicLibrary.candidates(this)
        selected.clear()
        leftCol.removeAllViews()
        rightCols.removeAllViews()
        checkBoxes.clear()
        rightRows.clear()

        rows.forEachIndexed { i, row ->
            val check = CheckBox(this).apply {
                text = "${i + 1}. ${row.title}"
                textSize = 14f
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                setOnClickListener {
                    if (isChecked) selected += i else selected -= i
                    paintRow(i)
                    updateButtons()
                }
            }
            leftCol.addView(check, LinearLayout.LayoutParams(dp(LEFT_W), dp(ROW_H)))
            checkBoxes += check

            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setOnClickListener { editOne(i) }
            }
            cols.forEach { line.addView(cell(it.get(row), it.widthDp)) }
            rightCols.addView(line)
            rightRows += line
            paintRow(i)
        }

        val more = if (all.size > MAX_ROWS) "（多いので先頭${MAX_ROWS}曲だけ表示）" else ""
        headerText.text = if (source == MusicLibrary.SOURCE_DUPLICATES) {
            if (all.isEmpty()) "重複している曲は見つかりませんでした"
            else "重複の候補：${all.lastOrNull()?.group?.plus(1) ?: 0}組（${all.size}曲）$more\n同じ色の並びが同じ曲。長さやフォルダを見比べて、要らない方を選んで「削除」"
        } else {
            "タグ編集：$label（${all.size}曲）$more"
        }
        updateButtons()
    }

    private fun paintRow(i: Int) {
        // 1行ごと（重複探しの時は同じ曲のまとまりごと）に色を交互に変える
        val color = when {
            i in selected -> 0x553399FF
            rows[i].group % 2 == 1 -> 0x1EFFFFFF
            else -> Color.TRANSPARENT
        }
        checkBoxes[i].setBackgroundColor(color)
        rightRows[i].setBackgroundColor(color)
    }

    private fun updateButtons() {
        editSelectedButton.text = if (selected.isEmpty()) "まとめて編集" else "まとめて編集（${selected.size}曲）"
        deleteButton.text = if (selected.isEmpty()) "削除" else "削除（${selected.size}曲）"
        selectAllButton.text = if (selected.size == rows.size && rows.isNotEmpty()) "選択を解除" else "全て選択"
    }

    private fun toggleSelectAll() {
        if (selected.size == rows.size) selected.clear() else selected.addAll(rows.indices)
        rows.indices.forEach {
            checkBoxes[it].isChecked = it in selected
            paintRow(it)
        }
        updateButtons()
    }

    // ---- 編集の入力 ----

    /** 1項目分の入力欄。候補がある項目は「▼」で一覧から選べる */
    private class Input(val field: Field, val edit: AutoCompleteTextView)

    private fun buildInputs(fields: List<Field>, initial: (Field) -> String, hint: String?): Pair<View, List<Input>> {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
        }
        val inputs = mutableListOf<Input>()
        for (f in fields) {
            box.addView(TextView(this).apply {
                text = fieldNames[f]
                textSize = 13f
                setPadding(0, dp(8), 0, 0)
            })
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val edit = AutoCompleteTextView(this).apply {
                setText(initial(f))
                this.hint = hint
                isSingleLine = true
                threshold = 1
                if (f == Field.TRACK || f == Field.YEAR) {
                    inputType = android.text.InputType.TYPE_CLASS_NUMBER
                }
            }
            line.addView(edit, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val list = candidates[f].orEmpty()
            if (list.isNotEmpty()) {
                // 文字を打つと、その文字を含む候補が下に出る
                val adapter = ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, list)
                edit.setAdapter(adapter)
                // 空の欄をタップした時も、候補を全部出す
                edit.setOnClickListener {
                    if (edit.text.isEmpty()) adapter.filter.filter(null) { edit.showDropDown() }
                }
                edit.setOnFocusChangeListener { _, hasFocus ->
                    if (hasFocus && edit.text.isEmpty()) adapter.filter.filter(null) { edit.showDropDown() }
                }
                // 「▼」は、欄が空でも入力中でも、候補の一覧を小窓で出して選ばせる
                line.addView(Button(this).apply {
                    text = "▼"
                    setOnClickListener { pickFrom(fieldNames[f] ?: "", list, edit) }
                }, LinearLayout.LayoutParams(dp(52), ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            box.addView(line)
            inputs += Input(f, edit)
        }
        return ScrollView(this).apply { addView(box) } to inputs
    }

    /** 候補の一覧を小窓で出し、選んだ値を入力欄に入れる */
    private fun pickFrom(title: String, list: List<String>, edit: AutoCompleteTextView) {
        AlertDialog.Builder(this)
            .setTitle("$title を選ぶ")
            .setItems(list.toTypedArray()) { _, which ->
                edit.setText(list[which])
                edit.setSelection(edit.text.length)
                edit.dismissDropDown()
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun valueOf(row: TagRow, f: Field): String = when (f) {
        Field.TITLE -> row.title
        else -> cols.first { it.field == f }.get(row)
    }

    /** 1曲だけ編集：今の値が入った状態で開く。消すとその項目は空になる */
    private fun editOne(i: Int) {
        val row = rows[i]
        if (!row.isMp3) {
            Toast.makeText(this, "MP3以外のファイルは編集できません", Toast.LENGTH_SHORT).show()
            return
        }
        val fields = listOf(Field.TITLE) + editableFields
        val (view, inputs) = buildInputs(fields, { valueOf(row, it) }, null)
        AlertDialog.Builder(this)
            .setTitle("${i + 1}. ${row.title}")
            .setView(view)
            .setPositiveButton("保存") { _, _ ->
                val changes = inputs
                    .filter { it.edit.text.toString().trim() != valueOf(row, it.field) }
                    .associate { it.field to it.edit.text.toString().trim() }
                if (changes.isEmpty()) {
                    Toast.makeText(this, "変更はありません", Toast.LENGTH_SHORT).show()
                } else {
                    startSave(listOf(row to changes))
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    /** 選んだ曲をまとめて編集：入力した項目だけを、選んだ全部の曲に書き込む */
    private fun editSelected() {
        if (selected.isEmpty()) {
            Toast.makeText(this, "左の□で曲を選んでください", Toast.LENGTH_SHORT).show()
            return
        }
        val targets = selected.sorted().map { rows[it] }
        val fields = editableFields
        // 選んだ曲で値が全部同じ項目は、その値を最初から入れておく
        val (view, inputs) = buildInputs(fields, { f ->
            val values = targets.map { valueOf(it, f) }.distinct()
            if (values.size == 1 && f != Field.TRACK) values[0] else ""
        }, "（空欄なら変更しない）")
        AlertDialog.Builder(this)
            .setTitle("${targets.size}曲をまとめて編集")
            .setView(view)
            .setPositiveButton("保存") { _, _ ->
                val changes = inputs
                    .filter { it.edit.text.toString().isNotBlank() }
                    .associate { it.field to it.edit.text.toString().trim() }
                val edits = targets.map { row ->
                    row to changes.filter { (f, v) -> v != valueOf(row, f) }
                }.filter { it.second.isNotEmpty() }
                if (edits.isEmpty()) {
                    Toast.makeText(this, "変更はありません", Toast.LENGTH_SHORT).show()
                } else {
                    startSave(edits)
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    // ---- 削除 ----

    /** 選んだ曲のファイルを削除する。Androidの確認画面で許可すると消える */
    private fun deleteSelected() {
        if (selected.isEmpty()) {
            Toast.makeText(this, "左の□で削除する曲を選んでください", Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT < 30) {
            Toast.makeText(this, "削除は Android 11 以上で使えます", Toast.LENGTH_LONG).show()
            return
        }
        val targets = selected.sorted().map { rows[it] }
        // 再生中の曲を消す場合は止めておく
        val service = PlaybackService.instance
        val currentId = service?.player?.currentMediaItem?.mediaId
        if (currentId != null && targets.any { it.uri.toString() == currentId }) service?.player?.pause()
        val request = MediaStore.createDeleteRequest(contentResolver, targets.map { it.uri })
        try {
            startIntentSenderForResult(request.intentSender, REQ_DELETE, null, 0, 0, 0)
        } catch (e: Exception) {
            Toast.makeText(this, "削除の確認を出せませんでした", Toast.LENGTH_LONG).show()
        }
    }

    private fun afterDelete() {
        val count = selected.size
        MusicLibrary.changed = true
        PlaybackService.instance?.refreshMusicAfterTagEdit()
        // Androidの一覧から消えるまで少し待ってから表を作り直す
        handler.postDelayed({
            if (!isFinishing && !isDestroyed) {
                reload()
                Toast.makeText(this, "${count}曲を削除しました", Toast.LENGTH_SHORT).show()
            }
        }, 800)
    }

    // ---- 保存 ----

    private fun startSave(edits: List<Pair<TagRow, Map<Field, String>>>) {
        val skipped = edits.count { !it.first.isMp3 }
        val ok = edits.filter { it.first.isMp3 }
        if (skipped > 0) Toast.makeText(this, "MP3以外の${skipped}曲は変更しません", Toast.LENGTH_SHORT).show()
        if (ok.isEmpty()) return
        if (Build.VERSION.SDK_INT < 30) {
            Toast.makeText(this, "タグの書き換えは Android 11 以上で使えます", Toast.LENGTH_LONG).show()
            return
        }
        pending = ok
        // ほかのアプリが保存したファイルを書き換えるため、Androidの確認画面で許可をもらう
        val request = MediaStore.createWriteRequest(contentResolver, ok.map { it.first.uri })
        try {
            startIntentSenderForResult(request.intentSender, REQ_WRITE, null, 0, 0, 0)
        } catch (e: Exception) {
            Toast.makeText(this, "書き換えの許可を求められませんでした", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_DELETE) {
            if (resultCode == RESULT_OK) afterDelete()
            else Toast.makeText(this, "削除を取りやめました", Toast.LENGTH_SHORT).show()
            return
        }
        if (requestCode != REQ_WRITE) return
        if (resultCode == RESULT_OK) {
            doSave(pending)
        } else {
            Toast.makeText(this, "書き換えを取りやめました", Toast.LENGTH_SHORT).show()
        }
        pending = emptyList()
    }

    private fun doSave(edits: List<Pair<TagRow, Map<Field, String>>>) {
        // 再生中の曲を書き換える場合は、いったん止める（書き換え中に読むと音が乱れるため）
        val service = PlaybackService.instance
        val uris = edits.map { it.first.uri.toString() }.toSet()
        val currentId = service?.player?.currentMediaItem?.mediaId
        val affectsCurrent = currentId != null && currentId in uris
        val wasPlaying = affectsCurrent && service?.player?.isPlaying == true
        if (affectsCurrent) service?.player?.pause()

        val progress = AlertDialog.Builder(this)
            .setMessage("保存中… 0 / ${edits.size}")
            .setCancelable(false)
            .show()

        Thread {
            val failures = mutableListOf<String>()
            val paths = mutableListOf<String>()
            var done = 0
            for ((row, changes) in edits) {
                try {
                    val original = contentResolver.openInputStream(row.uri)!!.use { it.readBytes() }
                    val rewritten = Id3Writer.rewrite(original, changes)
                    try {
                        writeAll(row, rewritten)
                    } catch (e: Exception) {
                        // 途中で失敗したら元に戻す
                        try { writeAll(row, original) } catch (_: Exception) { }
                        throw e
                    }
                    row.path?.let { paths += it }
                } catch (e: Id3Writer.Unsupported) {
                    failures += "${row.fileName}：${e.message}"
                } catch (e: Exception) {
                    failures += "${row.fileName}：書き込めませんでした"
                }
                done++
                runOnUiThread { progress.setMessage("保存中… $done / ${edits.size}") }
            }
            runOnUiThread { rescan(paths) { finishSave(progress, edits.size - failures.size, failures, wasPlaying) } }
        }.start()
    }

    private fun writeAll(row: TagRow, bytes: ByteArray) {
        contentResolver.openFileDescriptor(row.uri, "rwt")!!.use { pfd ->
            FileOutputStream(pfd.fileDescriptor).use { out ->
                out.write(bytes)
                out.flush()
            }
        }
    }

    /** 書き換えたファイルの情報を、Androidに読み直してもらう */
    private fun rescan(paths: List<String>, then: () -> Unit) {
        var finished = false
        val finish = Runnable {
            if (!finished) {
                finished = true
                then()
            }
        }
        if (paths.isEmpty()) {
            handler.postDelayed(finish, 1500)
            return
        }
        var left = paths.size
        MediaScannerConnection.scanFile(this, paths.toTypedArray(), null) { _, _ ->
            handler.post {
                left--
                if (left <= 0) finish.run()
            }
        }
        handler.postDelayed(finish, 10_000) // 読み直しが終わらなくても10秒で先に進む
    }

    private fun finishSave(progress: AlertDialog, saved: Int, failures: List<String>, wasPlaying: Boolean) {
        if (isFinishing || isDestroyed) return
        progress.dismiss()
        MusicLibrary.changed = true
        PlaybackService.instance?.let { service ->
            service.refreshMusicAfterTagEdit()
            if (wasPlaying) service.player.play()
        }
        reload()
        val message = buildString {
            append("${saved}曲のタグを書き換えました。")
            if (failures.isNotEmpty()) {
                append("\n\n書き換えられなかった曲（${failures.size}）：\n")
                append(failures.joinToString("\n"))
            }
        }
        AlertDialog.Builder(this).setMessage(message).setPositiveButton("OK", null).show()
    }
}
