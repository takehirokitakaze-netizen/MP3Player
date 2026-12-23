package jp.kitakaze.hisho;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.WindowManager;

/** 新しいAndroidにしかない機能をここに集める */
final class Compat {
    static final String CALL = "call", QUIET = "quiet";
    private Compat() {}

    static void channels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        NotificationChannel call = new NotificationChannel(CALL, "期日の着信", NotificationManager.IMPORTANCE_HIGH);
        call.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE), new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
        call.enableVibration(true);
        call.setVibrationPattern(new long[]{0, 1000, 1000, 1000, 1000});
        nm.createNotificationChannel(call);
        nm.createNotificationChannel(new NotificationChannel(QUIET, "未完了のお知らせ（音なし）", NotificationManager.IMPORTANCE_LOW));
    }

    static Notification.Builder builder(Context c, String channel) {
        Notification.Builder b = new Notification.Builder(c, channel);
        if (CALL.equals(channel)) b.setTimeoutAfter(Ringer.RING_MS);
        return b;
    }

    static void overLock(Activity a) {
        if (Build.VERSION.SDK_INT >= 27) {
            a.setShowWhenLocked(true);
            a.setTurnScreenOn(true);
        } else {
            a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
        a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    static boolean canNotify(Context c) { return c.getSystemService(NotificationManager.class).areNotificationsEnabled(); }

    static boolean canFullScreen(Context c) {
        return Build.VERSION.SDK_INT < 34 || c.getSystemService(NotificationManager.class).canUseFullScreenIntent();
    }

    static Intent notifySettings(Context c) {
        return new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.getPackageName());
    }

    static Intent fullScreenSettings(Context c) {
        return new Intent("android.settings.MANAGE_APP_USE_FULL_SCREEN_INTENT", Uri.parse("package:" + c.getPackageName()));
    }
}
