package jp.kitakaze.hisho;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

import java.time.LocalDateTime;

/** 次の着信を1つだけ予約する。目覚まし時計と同じ仕組みなので省電力中でも時刻どおり動く。 */
final class Scheduler {
    static final String RING = "jp.kitakaze.hisho.RING";
    static final String TEST = "jp.kitakaze.hisho.TEST";
    private static final int[] SLOTS = {9, 13, 17};

    private Scheduler() {}

    static long nextSlot(long now) {
        LocalDateTime n = Store.date(now + 30 * 60_000L);
        for (int h : SLOTS) {
            LocalDateTime s = n.toLocalDate().atTime(h, 0);
            if (s.isAfter(n)) return Store.millis(s);
        }
        return Store.millis(n.toLocalDate().plusDays(1).atTime(SLOTS[0], 0));
    }

    static void reschedule(Context c) {
        long first = Long.MAX_VALUE;
        for (Task t : Store.all(c)) if (t.open()) first = Math.min(first, t.next);
        PendingIntent p = pending(c, RING, 1);
        AlarmManager am = c.getSystemService(AlarmManager.class);
        if (first == Long.MAX_VALUE) am.cancel(p);
        else set(c, am, Math.max(first, System.currentTimeMillis() + 2000), p);
    }

    static void test(Context c) {
        set(c, c.getSystemService(AlarmManager.class), System.currentTimeMillis() + 10_000, pending(c, TEST, 2));
    }

    private static void set(Context c, AlarmManager am, long at, PendingIntent p) {
        PendingIntent show = PendingIntent.getActivity(c, 3, new Intent(c, MainActivity.class).setAction(MainActivity.LIST),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        try {
            am.setAlarmClock(new AlarmManager.AlarmClockInfo(at, show), p);
        } catch (SecurityException e) {
            // 正確な時刻の許可がない機種では、多少遅れても必ず知らせる
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p);
        }
    }

    private static PendingIntent pending(Context c, String action, int code) {
        return PendingIntent.getBroadcast(c, code, new Intent(c, RingReceiver.class).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
