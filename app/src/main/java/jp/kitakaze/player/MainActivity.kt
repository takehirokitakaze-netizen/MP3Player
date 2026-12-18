package jp.kitakaze.player

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : Activity() {

    companion object {
        const val EXTRA_SHIFT_SETTINGS = "shift_settings"
        private const val REQ_FOLDER = 10
        private const val REQ_AUDIO = 11
        private const val MIN_SPEED = 0.5f
        private const val MAX_SPEED = 3.0f
    }

    private lateinit var titleView: TextView
    private lateinit var timeView: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var playButton: Button
    private lateinit var adjustButton: Button
    // 調整の小窓を開いている間だけ使う
    private var adjustDialog: AlertDialog? = null
    private var speedView: TextView? = null
    private var keyView: TextView? = null
    private var shownKeys: List<Int>? = null
    private lateinit var listView: ListView
    private lateinit var selectionBar: View
    private lateinit var deleteButton: Button
    private var selectionMode = false

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var shownTracks: List<Track>? = null
    private var userSeeking = false
    private val handler = Handler(Looper.getMainLooper())

    private val ticker = object : Runnable {
        override fun run() {
            updatePosition()
            handler.postDelayed(this, 500)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refreshUi()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        titleView = findViewById(R.id.title)
        timeView = findViewById(R.id.time)
        seekBar = findViewById(R.id.seek)
        playButton = findViewById(R.id.btn_play)
        adjustButton = findViewById(R.id.btn_adjust)
        listView = findViewById(R.id.list)
        selectionBar = findViewById(R.id.selection_bar)
        deleteButton = findViewById(R.id.btn_sel_delete)

        // ラジオモードは「フォルダを選ぶ」、音楽モードは「曲を選ぶ」（アーティスト・アルバムから）
        findViewById<Button>(R.id.btn_folder).setOnClickListener {
            if (Prefs.isMusic(this)) openLibrary() else pickFolder()
        }
        findViewById<Button>(R.id.btn_mode).setOnClickListener { toggleMode() }
        findViewById<Button>(R.id.btn_battery).setOnClickListener { requestBatteryExemption() }
        findViewById<Button>(R.id.btn_exit).setOnClickListener {
            PlaybackService.instance?.exitApp()
            finish()
        }

        findViewById<Button>(R.id.btn_float).setOnClickListener { toggleFloating() }
        findViewById<Button>(R.id.btn_float_style).setOnClickListener { toggleFloatingStyle() }
        // 稼働ログ連携の設定は「浮きボタン」の長押しで開く（ふだんは使わないので画面に出さない）
        findViewById<Button>(R.id.btn_float).setOnLongClickListener { showShiftSettings(); true }
        if (intent?.getBooleanExtra(EXTRA_SHIFT_SETTINGS, false) == true) showShiftSettings()

        findViewById<Button>(R.id.btn_restart).setOnClickListener { controller?.seekTo(0) }
        findViewById<Button>(R.id.btn_back10).setOnClickListener { seekBy(-10_000) }
        playButton.setOnClickListener { togglePlay() }
        findViewById<Button>(R.id.btn_fwd10).setOnClickListener { seekBy(10_000) }
        findViewById<Button>(R.id.btn_next).setOnClickListener {
            val c = controller ?: return@setOnClickListener
            if (c.hasNextMediaItem()) c.seekToNextMediaItem()
            else Toast.makeText(this, "最後の曲です", Toast.LENGTH_SHORT).show()
        }

        adjustButton.setOnClickListener { showAdjustDialog() }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) timeView.text = FloatingControls.realTimeText(
                    progress.toLong(), controller?.duration ?: 0, controller?.playbackParameters?.speed ?: 1f
                )
            }
            override fun onStartTrackingTouch(bar: SeekBar) { userSeeking = true }
            override fun onStopTrackingTouch(bar: SeekBar) {
                controller?.seekTo(bar.progress.toLong())
                userSeeking = false
            }
        })

        listView.setOnItemClickListener { _, _, position, _ ->
            if (selectionMode) {
                updateSelectionCount()
            } else {
                controller?.run {
                    seekTo(position, 0L)
                    play()
                }
            }
        }
        listView.setOnItemLongClickListener { _, _, position, _ ->
            // ファイルの削除はラジオモードだけ
            if (Prefs.isMusic(this)) return@setOnItemLongClickListener false
            if (!selectionMode) enterSelection(position)
            true
        }
        findViewById<Button>(R.id.btn_sel_all).setOnClickListener { toggleSelectAll() }
        deleteButton.setOnClickListener { confirmDelete() }
        findViewById<Button>(R.id.btn_sel_cancel).setOnClickListener { exitSelection() }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            if (controllerFuture !== future) return@addListener
            val c = try { future.get() } catch (e: Exception) { return@addListener }
            controller = c
            c.addListener(playerListener)
            PlaybackService.instance?.ensureLoaded()
            refreshUi()
        }, ContextCompat.getMainExecutor(this))
        handler.post(ticker)
    }

    override fun onResume() {
        super.onResume()
        updateModeButtons()
        // 「他のアプリの上に重ねて表示」の許可から戻ってきた時もここで反映
        updateFloatingButtons()
        PlaybackService.instance?.floating?.refresh()
    }

    override fun onStop() {
        adjustDialog?.dismiss()
        handler.removeCallbacks(ticker)
        controller?.removeListener(playerListener)
        controller = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        super.onStop()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_FOLDER || resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return

        // 削除もできるように書き込み権限も受け取る（できなければ読み取りだけ）
        try {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (e: SecurityException) {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        // 以前のフォルダの権限は返しておく
        contentResolver.persistedUriPermissions
            .filter { it.uri != uri }
            .forEach {
                var f = 0
                if (it.isReadPermission) f = f or Intent.FLAG_GRANT_READ_URI_PERMISSION
                if (it.isWritePermission) f = f or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                try { contentResolver.releasePersistableUriPermission(it.uri, f) } catch (_: Exception) { }
            }

        Prefs.get(this).edit()
            .putString(Prefs.KEY_FOLDER, uri.toString())
            .apply()

        Toast.makeText(this, "読み込み中…", Toast.LENGTH_SHORT).show()
        val appContext = applicationContext
        Thread {
            val tracks = try { TrackScanner.scan(appContext, uri) } catch (e: Exception) { emptyList() }
            runOnUiThread {
                if (tracks.isEmpty()) {
                    Toast.makeText(this, "音声ファイルが見つかりませんでした", Toast.LENGTH_LONG).show()
                } else {
                    PlaybackService.instance?.loadFolder(uri, tracks)
                    Toast.makeText(this, "${tracks.size}曲を読み込みました", Toast.LENGTH_SHORT).show()
                    refreshUi()
                }
            }
        }.start()
    }

    // ---- 操作 ----

    private fun togglePlay() {
        val c = controller ?: return
        if (c.mediaItemCount == 0) {
            Toast.makeText(this, "先にフォルダを選んでください", Toast.LENGTH_SHORT).show()
            return
        }
        if (c.isPlaying) {
            c.pause()
        } else {
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            if (c.playbackState == Player.STATE_ENDED) c.seekTo(0)
            c.play()
        }
    }

    private fun seekBy(ms: Long) {
        val c = controller ?: return
        PlaybackService.seekWithin(c, ms)
    }

    private fun changeSpeed(delta: Float) {
        val c = controller ?: return
        setSpeed(c.playbackParameters.speed + delta)
    }

    private fun setSpeed(value: Float) {
        val c = controller ?: return
        // 0.05刻みに丸める（浮動小数の誤差対策）
        val rounded = ((value * 20f).roundToInt() / 20f).coerceIn(MIN_SPEED, MAX_SPEED)
        c.setPlaybackSpeed(rounded)
    }

    /** 速度とキーの調整用の小窓。「閉じる」で元の画面に戻る */
    private fun showAdjustDialog() {
        if (adjustDialog?.isShowing == true) return
        val view = layoutInflater.inflate(R.layout.dialog_adjust, null)
        // ラジオモードは速度だけ、音楽モードはキーだけ
        val music = Prefs.isMusic(this)
        view.findViewById<View>(R.id.section_speed).visibility = if (music) View.GONE else View.VISIBLE
        view.findViewById<View>(R.id.section_key).visibility = if (music) View.VISIBLE else View.GONE
        speedView = view.findViewById(R.id.speed)
        keyView = view.findViewById(R.id.key)
        view.findViewById<Button>(R.id.btn_speed_down).setOnClickListener { changeSpeed(-0.05f) }
        view.findViewById<Button>(R.id.btn_speed_up).setOnClickListener { changeSpeed(0.05f) }
        view.findViewById<Button>(R.id.btn_speed_reset).setOnClickListener { setSpeed(1.0f) }
        // キーは曲ごとに保存される（次にその曲が流れた時も同じキー）
        view.findViewById<Button>(R.id.btn_key_down).setOnClickListener { changeKey(-1) }
        view.findViewById<Button>(R.id.btn_key_up).setOnClickListener { changeKey(+1) }
        view.findViewById<Button>(R.id.btn_key_reset).setOnClickListener {
            PlaybackService.instance?.setKey(0)
            refreshUi()
        }
        adjustDialog = AlertDialog.Builder(this)
            .setView(view)
            .setPositiveButton("閉じる", null)
            .setOnDismissListener {
                adjustDialog = null
                speedView = null
                keyView = null
            }
            .show()
        refreshUi()
    }

    private fun changeKey(delta: Int) {
        val service = PlaybackService.instance ?: return
        if (service.player.mediaItemCount == 0) return
        val before = service.currentKey()
        service.changeKey(delta)
        if (service.currentKey() == before) {
            Toast.makeText(this, "キーは±12までです", Toast.LENGTH_SHORT).show()
        }
        refreshUi()
    }

    private fun keyLabel(k: Int): String = when {
        k == 0 -> "原曲キー"
        k > 0 -> "キー +$k"
        else -> "キー $k"
    }

    // ---- モード（ラジオ／音楽）----

    private fun toggleMode() {
        val service = PlaybackService.instance
        if (service == null) {
            Toast.makeText(this, "プレーヤーの起動中です。もう一度押してください", Toast.LENGTH_SHORT).show()
            return
        }
        exitSelection()
        adjustDialog?.dismiss()
        val toMusic = !Prefs.isMusic(this)
        service.switchMode(toMusic)
        shownTracks = null
        shownKeys = null
        updateModeButtons()
        refreshUi()
        Toast.makeText(this, if (toMusic) "音楽モードにしました" else "ラジオモードにしました", Toast.LENGTH_SHORT).show()
        // 音楽モードでまだ何も選んでいなければ、そのまま曲選びを開く
        if (toMusic && service.player.mediaItemCount == 0) openLibrary()
    }

    private fun updateModeButtons() {
        val music = Prefs.isMusic(this)
        findViewById<Button>(R.id.btn_mode).text = if (music) "モード：音楽" else "モード：ラジオ"
        findViewById<Button>(R.id.btn_folder).text = if (music) "曲を選ぶ" else "フォルダを選ぶ"
    }

    private fun openLibrary() {
        if (!MusicLibrary.hasPermission(this)) {
            requestPermissions(arrayOf(MusicLibrary.permission), REQ_AUDIO)
            return
        }
        startActivity(Intent(this, LibraryActivity::class.java))
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_AUDIO) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            PlaybackService.instance?.ensureLoaded()
            startActivity(Intent(this, LibraryActivity::class.java))
        } else {
            Toast.makeText(this, "音楽ファイルを読む許可がないと、曲を選べません", Toast.LENGTH_LONG).show()
        }
    }

    private fun pickFolder() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_FOLDER)
    }

    // ---- 選択モード（長押しで開始）と削除 ----

    private fun enterSelection(firstPosition: Int) {
        val tracks = shownTracks ?: return
        if (tracks.isEmpty()) return
        selectionMode = true
        listView.clearChoices()
        listView.choiceMode = ListView.CHOICE_MODE_MULTIPLE
        listView.adapter = ArrayAdapter(
            this, android.R.layout.simple_list_item_multiple_choice, tracks.map { it.name }
        )
        listView.setItemChecked(firstPosition, true)
        selectionBar.visibility = View.VISIBLE
        updateSelectionCount()
    }

    private fun exitSelection() {
        if (!selectionMode) return
        selectionMode = false
        listView.clearChoices()
        listView.choiceMode = ListView.CHOICE_MODE_SINGLE
        shownTracks = null // 一覧を作り直させる
        shownKeys = null
        selectionBar.visibility = View.GONE
        refreshUi()
    }

    private fun updateSelectionCount() {
        deleteButton.text = "削除（${listView.checkedItemCount}）"
    }

    private fun toggleSelectAll() {
        val count = listView.adapter?.count ?: return
        val selectAll = listView.checkedItemCount < count
        for (i in 0 until count) listView.setItemChecked(i, selectAll)
        updateSelectionCount()
    }

    private fun hasWritePermission(): Boolean {
        val folder = Prefs.get(this).getString(Prefs.KEY_FOLDER, null) ?: return false
        return contentResolver.persistedUriPermissions.any {
            it.uri.toString() == folder && it.isWritePermission
        }
    }

    private fun confirmDelete() {
        val tracks = shownTracks ?: return
        val checked = listView.checkedItemPositions
        val targets = tracks.filterIndexed { i, _ -> checked.get(i) }
        if (targets.isEmpty()) {
            Toast.makeText(this, "ファイルが選ばれていません", Toast.LENGTH_SHORT).show()
            return
        }
        if (!hasWritePermission()) {
            AlertDialog.Builder(this)
                .setTitle("削除の許可が必要です")
                .setMessage("削除できるようにするため、同じフォルダをもう一度選んでください（最初の1回だけです）。")
                .setPositiveButton("フォルダを選ぶ") { _, _ ->
                    exitSelection()
                    pickFolder()
                }
                .setNegativeButton("やめる", null)
                .show()
            return
        }
        val preview = targets.take(5).joinToString("\n") { "・" + it.name } +
            if (targets.size > 5) "\n…ほか${targets.size - 5}件" else ""
        AlertDialog.Builder(this)
            .setTitle("${targets.size}件を削除しますか？")
            .setMessage("スマホから完全に削除されます。元に戻せません。\n\n$preview")
            .setPositiveButton("削除する") { _, _ -> deleteFiles(targets) }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun deleteFiles(targets: List<Track>) {
        Thread {
            val deleted = mutableSetOf<String>()
            var failed = 0
            for (t in targets) {
                val ok = try {
                    DocumentsContract.deleteDocument(contentResolver, t.uri)
                } catch (e: Exception) {
                    false
                }
                if (ok) deleted += t.uri.toString() else failed++
            }
            runOnUiThread {
                PlaybackService.instance?.removeTracks(deleted)
                exitSelection()
                val msg = if (failed == 0) "${deleted.size}件削除しました"
                else "${deleted.size}件削除しました（${failed}件は削除できませんでした）"
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (selectionMode) exitSelection() else super.onBackPressed()
    }

    private fun toggleFloating() {
        val prefs = Prefs.get(this)
        val on = !prefs.getBoolean(Prefs.KEY_FLOAT_ON, false)
        prefs.edit().putBoolean(Prefs.KEY_FLOAT_ON, on).apply()
        if (on && !Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "「MP3プレーヤー」をオンにして戻ってください", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } else if (on && PlaybackService.instance?.player?.mediaItemCount == 0) {
            Toast.makeText(this, "フォルダを選ぶと浮きボタンが出ます", Toast.LENGTH_SHORT).show()
        }
        updateFloatingButtons()
        PlaybackService.instance?.floating?.refresh()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.getBooleanExtra(EXTRA_SHIFT_SETTINGS, false) == true) showShiftSettings()
    }

    /** 稼働ログ連携：受け口のURLと合言葉を入れる */
    private fun showShiftSettings() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val urlIn = android.widget.EditText(this).apply {
            hint = "受け口のURL（https://script.google.com/…/exec）"
            setText(ShiftClient.url(this@MainActivity))
            isSingleLine = true
        }
        val keyIn = android.widget.EditText(this).apply {
            hint = "合言葉"
            setText(ShiftClient.key(this@MainActivity))
            isSingleLine = true
        }
        val info = android.widget.TextView(this).apply {
            text = "浮きボタンのメニューに「稼働」ボタンが出ます。押した時刻は配達ログの「稼働ログ」シートに送られます。"
            textSize = 13f
        }
        box.addView(urlIn); box.addView(keyIn); box.addView(info)
        AlertDialog.Builder(this)
            .setTitle("稼働ログ連携")
            .setView(box)
            .setPositiveButton("保存して接続テスト") { _, _ ->
                ShiftClient.saveConfig(this, urlIn.text.toString(), keyIn.text.toString())
                PlaybackService.instance?.floating?.refresh()
                Thread {
                    val res = if (ShiftClient.configured(this)) ShiftClient.call(this, mapOf("op" to "state", "d" to ShiftClient.today())) else null
                    val msg = when {
                        !ShiftClient.configured(this) -> "URL（https://〜）と合言葉を入れてください"
                        res == null -> "つながりませんでした。URLと電波を確認してください"
                        !res.optBoolean("ok") && res.optString("err") == "key" -> "合言葉が違います"
                        !res.optBoolean("ok") -> "受け口のエラー：" + res.optString("err")
                        else -> "つながりました。浮きボタンから稼働を記録できます"
                    }
                    runOnUiThread {
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                        if (res != null && res.optBoolean("ok")) ShiftClient.sync(this)
                    }
                }.start()
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun toggleFloatingStyle() {
        val prefs = Prefs.get(this)
        val circle = prefs.getString(Prefs.KEY_FLOAT_STYLE, FloatingControls.STYLE_PANEL) == FloatingControls.STYLE_CIRCLE
        prefs.edit().putString(
            Prefs.KEY_FLOAT_STYLE,
            if (circle) FloatingControls.STYLE_PANEL else FloatingControls.STYLE_CIRCLE
        ).apply()
        PlaybackService.instance?.floating?.closeMenu()
        updateFloatingButtons()
    }

    private fun updateFloatingButtons() {
        val prefs = Prefs.get(this)
        val on = prefs.getBoolean(Prefs.KEY_FLOAT_ON, false)
        val circle = prefs.getString(Prefs.KEY_FLOAT_STYLE, FloatingControls.STYLE_PANEL) == FloatingControls.STYLE_CIRCLE
        findViewById<Button>(R.id.btn_float).text = if (on) "浮きボタン：ON" else "浮きボタン：OFF"
        findViewById<Button>(R.id.btn_float_style).text = if (circle) "形：サークル" else "形：パネル"
    }

    private fun requestBatteryExemption() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "電池の最適化はすでに解除されています", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            @Suppress("BatteryLife")
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            )
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    // ---- 表示 ----

    private fun refreshUi() {
        val c = controller ?: return
        val music = Prefs.isMusic(this)
        titleView.text = c.currentMediaItem?.mediaMetadata?.title
            ?: if (music) "「曲を選ぶ」からアーティストやアルバムを選んでください"
            else "「フォルダを選ぶ」から音声のあるフォルダを選んでください"
        playButton.text = if (c.isPlaying) "❚❚" else "▶"
        val speedText = String.format(Locale.US, "%.2f倍", c.playbackParameters.speed)
        val keyText = keyLabel(PlaybackService.instance?.currentKey() ?: 0)
        adjustButton.text = if (music) "キー調整（$keyText）" else "速度調整（$speedText）"
        speedView?.text = speedText
        keyView?.text = keyText

        if (!selectionMode) {
            val tracks = PlaybackService.instance?.tracks ?: emptyList()
            val keys = tracks.map { 0 } // キーは全曲共通なので、一覧には出さない
            if (tracks !== shownTracks || keys != shownKeys) {
                shownTracks = tracks
                shownKeys = keys
                // キーを変えてある曲は名前の後ろに［+2］のように表示
                val names = tracks.mapIndexed { i, t ->
                    val k = keys[i]
                    when {
                        k > 0 -> "${t.name}　［+$k］"
                        k < 0 -> "${t.name}　［$k］"
                        else -> t.name
                    }
                }
                listView.adapter = ArrayAdapter(
                    this, android.R.layout.simple_list_item_activated_1, names
                )
            }
            val index = c.currentMediaItemIndex
            if (index in tracks.indices) {
                listView.setItemChecked(index, true)
            }
        }
        updatePosition()
    }

    private fun updatePosition() {
        val c = controller ?: return
        if (userSeeking) return
        val duration = c.duration
        val position = c.currentPosition
        if (duration != C.TIME_UNSET && duration > 0) {
            seekBar.max = duration.toInt()
            seekBar.progress = position.toInt()
        } else {
            seekBar.max = 1
            seekBar.progress = 0
        }
        // 速度を反映した実際の時間で表示（1.30倍なら全体も残りも短くなる）
        timeView.text = FloatingControls.realTimeText(position, duration, c.playbackParameters.speed)
    }

    private fun fmt(ms: Long): String {
        if (ms == C.TIME_UNSET || ms < 0) return "--:--"
        val total = ms / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }
}
