package jp.kitakaze.hisho;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.util.Locale;

/** 読み上げ。声が使えない場合でも後の処理は必ず続ける。 */
final class Speaker {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final TextToSpeech tts;
    private boolean ready, failed;
    private int seq;
    private String waiting;
    private Runnable after;
    private final Runnable giveUp = this::finish;

    Speaker(Context c) {
        tts = new TextToSpeech(c.getApplicationContext(), st -> main.post(() -> init(st)));
    }

    private void init(int status) {
        ready = status == TextToSpeech.SUCCESS && tts.setLanguage(Locale.JAPAN) >= TextToSpeech.LANG_AVAILABLE;
        failed = !ready;
        if (ready) tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) {}
            @Override public void onDone(String id) { end(id); }
            @Override public void onError(String id) { end(id); }
        });
        if (waiting != null) { String w = waiting; waiting = null; speak(w); }
    }

    private void end(String id) { main.post(() -> { if (id.equals("u" + seq)) finish(); }); }

    void say(String text, Runnable then) {
        stop();
        after = then;
        // 読み上げが終わった合図が来なくても止まらないようにする
        main.postDelayed(giveUp, 6000 + text.length() * 300L);
        if (ready || failed) speak(text); else waiting = text;
    }

    private void speak(String text) {
        if (failed || tts.speak(text, TextToSpeech.QUEUE_FLUSH, new Bundle(), "u" + ++seq) != TextToSpeech.SUCCESS) finish();
    }

    private void finish() {
        main.removeCallbacks(giveUp);
        Runnable r = after;
        after = null;
        if (r != null) r.run();
    }

    void stop() {
        main.removeCallbacks(giveUp);
        after = null; waiting = null; seq++;
        if (ready) tts.stop();
    }

    void close() { stop(); tts.shutdown(); }
}
