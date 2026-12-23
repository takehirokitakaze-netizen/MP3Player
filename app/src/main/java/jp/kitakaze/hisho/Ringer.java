package jp.kitakaze.hisho;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

/** 電話の着信のように鳴らす通知と、出なかったときに残る静かな通知 */
final class Ringer {
    static final int CALL_ID = 10, MISSED_ID = 11;
    static final long RING_MS = 40_000;

    private Ringer() {}

    static void ring(Context c, long[] ids, int count) {
        Compat.channels(c);
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        String title = "秘書メモから" + count + "件のお知らせ";

        // お客様の名前は、出るまで画面に出さない
        Notification call = Compat.builder(c, Compat.CALL)
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle(title)
                .setContentText("押すと読み上げます")
                .setCategory(Notification.CATEGORY_CALL)
                .setPriority(Notification.PRIORITY_MAX)
                .setOngoing(true)
                .setContentIntent(open(c, ids, true, 20))
                .setFullScreenIntent(open(c, ids, false, 21), true)
                .addAction(new Notification.Action.Builder(null, "出る", open(c, ids, true, 20)).build())
                .build();
        call.flags |= Notification.FLAG_INSISTENT;
        nm.notify(CALL_ID, call);

        nm.notify(MISSED_ID, Compat.builder(c, Compat.QUIET)
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle(title)
                .setContentText("完了にするまで、9時・13時・17時にまたお知らせします")
                .setContentIntent(open(c, ids, true, 20))
                .setAutoCancel(true)
                .build());
    }

    static void stop(Context c) { c.getSystemService(NotificationManager.class).cancel(CALL_ID); }

    static void clear(Context c) {
        stop(c);
        c.getSystemService(NotificationManager.class).cancel(MISSED_ID);
    }

    private static PendingIntent open(Context c, long[] ids, boolean answer, int code) {
        Intent i = new Intent(c, CallActivity.class).setAction(answer ? "answer" : "ring")
                .putExtra("ids", ids).putExtra("answer", answer)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(c, code, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
