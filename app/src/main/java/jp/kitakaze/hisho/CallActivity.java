package jp.kitakaze.hisho;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/** 着信画面。「出る」と用件を読み上げ、1件ずつ片付けられる。 */
public final class CallActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable timeout = this::finish;
    private Ui ui;
    private Speaker speaker;
    private LinearLayout root;
    private long[] ids;
    private boolean answered;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Compat.overLock(this);
        ui = new Ui(this);
        speaker = new Speaker(this);
        root = ui.box(true);
        root.setPadding(ui.dp(24), ui.dp(40), ui.dp(24), ui.dp(32));
        root.setBackgroundColor(ui.bg);
        setContentView(root);
        handle(getIntent());
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        handle(i);
    }

    private void handle(Intent i) {
        ids = i.getLongArrayExtra("ids");
        main.removeCallbacks(timeout);
        if (i.getBooleanExtra("answer", false)) answer();
        else { answered = false; speaker.stop(); showRinging(); main.postDelayed(timeout, Ringer.RING_MS); }
    }

    private void showRinging() {
        root.removeAllViews();
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView name = ui.label("秘書メモ", 40, ui.text, true);
        name.setGravity(Gravity.CENTER);
        root.addView(name, ui.wide(48));
        int n = Store.byIds(this, ids).size();
        TextView sub = ui.label(ids == null || ids.length == 0 ? "着信テスト" : n + "件のお知らせ", 24, ui.sub, false);
        sub.setGravity(Gravity.CENTER);
        root.addView(sub, ui.wide(12));
        android.view.View gap = new android.view.View(this);
        root.addView(gap, new LinearLayout.LayoutParams(1, 0, 1));
        TextView yes = ui.button("出る（読み上げ）", ui.accent, ui.onAccent, v -> answer());
        yes.setTextSize(26);
        yes.setMinHeight(ui.dp(104));
        root.addView(yes, ui.wide(0));
        TextView no = ui.button("あとで", ui.card, ui.text, v -> { Ringer.stop(this); finish(); });
        no.setTextSize(22);
        no.setMinHeight(ui.dp(76));
        root.addView(no, ui.wide(16));
    }

    private void answer() {
        main.removeCallbacks(timeout);
        answered = true;
        Ringer.clear(this);
        List<Task> list = Store.byIds(this, ids);
        showList(list);
        StringBuilder s = new StringBuilder();
        if (ids == null || ids.length == 0) s.append("着信テストです。期日になると、このようにお知らせします。");
        else if (list.isEmpty()) s.append("用件は、すべて完了しています。");
        else {
            s.append(list.size()).append("件です。");
            for (Task t : list) s.append(t.speech()).append("。");
        }
        speaker.say(s.toString(), null);
    }

    private void showList(List<Task> list) {
        root.removeAllViews();
        root.addView(ui.label(list.isEmpty() ? "用件はありません" : "用件 " + list.size() + "件", 26, ui.text, true), ui.wide(8));
        ScrollView sv = new ScrollView(this);
        LinearLayout box = ui.box(true);
        for (Task t : list) {
            LinearLayout card = ui.box(true);
            card.setBackground(ui.ripple(ui.card, 16));
            card.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));
            if (!t.who().isEmpty()) card.addView(ui.label(t.who(), 18, ui.sub, true));
            card.addView(ui.label(t.what, 22, ui.text, true), ui.wide(2));
            LinearLayout row = ui.box(false);
            row.addView(ui.button("完了", ui.accent, ui.onAccent, v -> act(() -> Store.done(this, t))), ui.share(0));
            row.addView(ui.button("明日", ui.bg, ui.text, v -> act(() -> Store.postpone(this, t, 1))), ui.share(8));
            row.addView(ui.button("1週間後", ui.bg, ui.text, v -> act(() -> Store.postpone(this, t, 7))), ui.share(8));
            card.addView(row, ui.wide(12));
            box.addView(card, ui.wide(12));
        }
        sv.addView(box);
        root.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        root.addView(ui.button("閉じる", ui.card, ui.text, v -> finish()), ui.wide(12));
    }

    private void act(Runnable r) {
        speaker.stop();
        r.run();
        // 片付けた用件だけを一覧から外す
        long now = System.currentTimeMillis();
        List<Task> rest = Store.byIds(this, ids);
        for (int i = rest.size() - 1; i >= 0; i--) if (rest.get(i).due > now) rest.remove(i);
        if (rest.isEmpty()) finish(); else showList(rest);
    }

    @Override protected void onDestroy() {
        main.removeCallbacks(timeout);
        speaker.close();
        super.onDestroy();
    }
}
