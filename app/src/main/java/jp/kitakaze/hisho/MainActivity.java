package jp.kitakaze.hisho;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.text.InputType;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 開いた瞬間に聞き取りを始める。下に相手ごとの一覧。 */
public final class MainActivity extends Activity implements RecognitionListener {
    static final String LIST = "jp.kitakaze.hisho.LIST";
    private static final String HINT = "例：山田商事の田中さんに\nサンプルを送る、10日後";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable begin = this::beginListening;
    private Ui ui;
    private Speaker speaker;
    private SpeechRecognizer rec;
    private TextView status, heard, mic;
    private LinearLayout listBox;
    private boolean listening, wantListen, visible, showDone;
    /** この聞き取りで登録した件数・やり直した回数 */
    private int added, retries;
    private long lastId;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        ui = new Ui(this);
        speaker = new Speaker(this);
        Compat.channels(this);
        Scheduler.reschedule(this);
        build();
        boolean fromRecents = (getIntent().getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0;
        wantListen = b == null && !fromRecents && !LIST.equals(getIntent().getAction());
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        wantListen = !LIST.equals(i.getAction());
    }

    @Override protected void onResume() {
        super.onResume();
        visible = true;
        refresh();
        if (wantListen) { wantListen = false; startSession(); }
    }

    @Override protected void onStop() {
        super.onStop();
        visible = false;
        stopAll("押して話す");
    }

    @Override protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        if (rec != null) rec.destroy();
        speaker.close();
        super.onDestroy();
    }

    // ---- 画面 ----

    private void build() {
        LinearLayout root = ui.box(true);
        root.setBackgroundColor(ui.bg);
        root.setPadding(ui.dp(18), ui.dp(14), ui.dp(18), 0);

        status = ui.label("", 24, ui.text, true);
        status.setGravity(Gravity.CENTER);
        root.addView(status, ui.wide(6));
        heard = ui.label(HINT, 18, ui.sub, false);
        heard.setGravity(Gravity.CENTER);
        heard.setMinLines(2);
        root.addView(heard, ui.wide(6));
        mic = ui.button("押して話す", ui.accent, ui.onAccent, v -> {
            if (listening) rec.stopListening(); else startSession();
        });
        mic.setTextSize(24);
        mic.setMinHeight(ui.dp(84));
        root.addView(mic, ui.wide(12));

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        listBox = ui.box(true);
        listBox.setPadding(0, 0, 0, ui.dp(28));
        sv.addView(listBox);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1);
        p.topMargin = ui.dp(8);
        root.addView(sv, p);
        setContentView(root);
    }

    private void refresh() {
        listBox.removeAllViews();
        if (!Compat.canNotify(this))
            listBox.addView(ui.button("通知がオフです。押して許可してください", ui.card, ui.late, v -> open(Compat.notifySettings(this))), ui.wide(10));
        else if (!Compat.canFullScreen(this))
            listBox.addView(ui.button("着信画面を出すには、押して許可してください", ui.card, ui.late, v -> open(Compat.fullScreenSettings(this))), ui.wide(10));

        Map<String, List<Task>> groups = new LinkedHashMap<>();
        int open = 0, done = 0;
        for (Task t : Store.all(this)) {
            if (t.open()) open++; else done++;
            if (t.open() == showDone) continue;
            String k = t.who().isEmpty() ? "相手なし" : t.who();
            if (!groups.containsKey(k)) groups.put(k, new ArrayList<>());
            groups.get(k).add(t);
        }
        listBox.addView(ui.label(showDone ? "完了済み " + done + "件" : "これからの用件 " + open + "件", 17, ui.sub, true), ui.wide(12));
        long now = System.currentTimeMillis();
        for (Map.Entry<String, List<Task>> g : groups.entrySet()) {
            LinearLayout card = ui.box(true);
            card.setBackground(ui.ripple(ui.card, 16));
            card.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(6));
            card.addView(ui.label(g.getKey(), 20, ui.text, true));
            for (Task t : g.getValue()) {
                LinearLayout row = ui.box(true);
                row.setMinimumHeight(ui.dp(56));
                row.setPadding(0, ui.dp(8), 0, ui.dp(8));
                row.addView(ui.label(t.what, 18, ui.text, false));
                boolean late = t.open() && t.due < now;
                row.addView(ui.label(Store.day(t.due, false) + (late ? "　期日を過ぎています" : ""), 16, late ? ui.late : ui.accent, true));
                row.setOnClickListener(v -> menu(t));
                card.addView(row, ui.wide(0));
            }
            listBox.addView(card, ui.wide(10));
        }
        LinearLayout foot = ui.box(false);
        foot.addView(ui.button(showDone ? "用件に戻る" : "完了済みを見る", ui.card, ui.text, v -> { showDone = !showDone; refresh(); }), ui.share(0));
        foot.addView(ui.button("着信テスト", ui.card, ui.text, v -> {
            stopAll("10秒後に着信します");
            Scheduler.test(this);
        }), ui.share(10));
        listBox.addView(foot, ui.wide(20));
    }

    private void menu(Task t) {
        stopAll("押して話す");
        String[] items = t.open()
                ? new String[]{"完了", "明日に延ばす", "1週間後に延ばす", "書き直す", "削除"}
                : new String[]{"未完了に戻す", "削除"};
        new AlertDialog.Builder(this).setTitle(t.speech()).setItems(items, (d, w) -> {
            String s = items[w];
            if (s.equals("完了")) Store.done(this, t);
            else if (s.equals("明日に延ばす")) Store.postpone(this, t, 1);
            else if (s.equals("1週間後に延ばす")) Store.postpone(this, t, 7);
            else if (s.equals("未完了に戻す")) Store.reopen(this, t);
            else if (s.equals("書き直す")) { edit(t); return; }
            else { confirmDelete(t); return; }
            refresh();
        }).show();
    }

    private void confirmDelete(Task t) {
        new AlertDialog.Builder(this).setMessage("「" + t.speech() + "」を削除しますか？")
                .setPositiveButton("削除", (d, w) -> { Store.delete(this, t.id); refresh(); })
                .setNegativeButton("やめる", null).show();
    }

    private void edit(Task t) {
        LinearLayout box = ui.box(true);
        box.setPadding(ui.dp(22), ui.dp(8), ui.dp(22), 0);
        EditText co = field(box, "会社", t.company), pe = field(box, "人", t.person), wh = field(box, "用件", t.what);
        EditText du = field(box, "期日を変える（例：3日後、1月15日の15時）", "");
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        new AlertDialog.Builder(this).setTitle("書き直す").setView(sv)
                .setPositiveButton("保存", (d, w) -> {
                    t.company = co.getText().toString().trim();
                    t.person = pe.getText().toString().trim();
                    if (!wh.getText().toString().trim().isEmpty()) t.what = wh.getText().toString().trim();
                    String s = du.getText().toString().trim();
                    Parser.Result r = s.isEmpty() ? null : Parser.parse(s, java.time.LocalDateTime.now());
                    if (r != null && !r.assumed) Store.postponeTo(this, t, Store.millis(r.due));
                    else {
                        Store.save(this, t);
                        if (r != null) status.setText("期日は読み取れず、変えていません");
                    }
                    refresh();
                }).setNegativeButton("やめる", null).show();
    }

    private EditText field(LinearLayout box, String name, String value) {
        box.addView(ui.label(name, 14, ui.sub, false), ui.wide(8));
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_TEXT);
        e.setText(value);
        e.setTextSize(18);
        box.addView(e);
        return e;
    }

    private void open(Intent i) {
        try { startActivity(i); }
        catch (RuntimeException e) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
        }
    }

    // ---- 聞き取り ----

    private void startSession() {
        List<String> need = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= 33 && !getPreferences(MODE_PRIVATE).getBoolean("asked", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("asked", true).apply();
            need.add("android.permission.POST_NOTIFICATIONS");
        }
        if (!need.isEmpty()) { requestPermissions(need.toArray(new String[0]), 1); return; }
        added = 0; retries = 0;
        speaker.stop();
        showDone = false;
        refresh();
        // 「OK Google」で起動した直後はマイクがまだ使われているので少し待つ
        listenIn(500);
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            if (visible) startSession(); else wantListen = true;
        } else {
            status.setText("マイクが許可されていません");
            heard.setText("スマホの設定から、このアプリのマイクを許可してください");
        }
        refresh();
    }

    private void listenIn(long ms) {
        main.removeCallbacks(begin);
        main.postDelayed(begin, ms);
    }

    private void beginListening() {
        if (!visible) return;
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { fail("このスマホでは音声認識が使えません"); return; }
        if (rec != null) rec.destroy();
        rec = SpeechRecognizer.createSpeechRecognizer(this);
        rec.setRecognitionListener(this);
        listening = true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        status.setText(added == 0 ? "話してください" : "続けてどうぞ");
        if (added == 0) heard.setText(HINT);
        mic.setText("話し終わった");
        rec.startListening(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ja-JP")
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName())
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L));
    }

    private void stopAll(String msg) {
        main.removeCallbacks(begin);
        speaker.stop();
        if (rec != null) { rec.destroy(); rec = null; }
        idle(msg);
    }

    private void idle(String msg) {
        listening = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        status.setText(msg);
        mic.setText("押して話す");
    }

    private void fail(String msg) {
        idle(msg);
        speaker.say(msg + "。登録していません。", null);
    }

    @Override public void onResults(Bundle b) {
        if (!listening) return;
        listening = false;
        List<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        String s = r == null || r.isEmpty() ? "" : r.get(0).trim();
        if (s.isEmpty()) { onSilence(); return; }
        if (added > 0 && Parser.isEnd(s)) { finishSession(); return; }
        if (Parser.isCancel(s)) {
            if (added > 0) { Store.delete(this, lastId); added = 0; retries = 0; refresh(); say("取り消しました。もう一度どうぞ。"); }
            else { idle("取り消すものがありません"); }
            return;
        }
        Task t = Store.add(this, s);
        lastId = t.id; added++; retries = 0;
        refresh();
        heard.setText(t.speech());
        status.setText(Store.day(t.due, false) + " にお知らせ");
        mic.setText("押して話す");
        speaker.say(t.speech() + "。" + Store.day(t.due, true) + "にお知らせします。", () -> listenIn(250));
    }

    private void say(String s) {
        status.setText(s);
        speaker.say(s, () -> listenIn(250));
    }

    private void finishSession() { idle(added == 1 ? "登録しました" : added + "件登録しました"); }

    /** 何も話さなかったとき。登録済みなら静かに終わり、まだなら1回だけ聞き直す */
    private void onSilence() {
        if (added > 0) finishSession();
        else if (retries++ == 0) say("聞き取れませんでした。もう一度どうぞ。");
        else fail("聞き取れませんでした");
    }

    @Override public void onError(int e) {
        if (!listening) return;
        listening = false;
        if (e == SpeechRecognizer.ERROR_NO_MATCH || e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) onSilence();
        else if (retries++ < 2) { status.setText("準備しています"); listenIn(900); }
        else if (e == SpeechRecognizer.ERROR_NETWORK || e == SpeechRecognizer.ERROR_NETWORK_TIMEOUT) fail("通信できません");
        else fail("音声認識が動きませんでした（番号" + e + "）");
    }

    @Override public void onPartialResults(Bundle b) {
        List<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (listening && r != null && !r.isEmpty() && !r.get(0).isEmpty()) heard.setText(r.get(0));
    }
    @Override public void onReadyForSpeech(Bundle b) {}
    @Override public void onBeginningOfSpeech() {}
    @Override public void onRmsChanged(float v) {}
    @Override public void onBufferReceived(byte[] b) {}
    @Override public void onEndOfSpeech() { if (listening) status.setText("読み取っています"); }
    @Override public void onEvent(int t, Bundle b) {}
}
