package jp.kitakaze.hisho;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.util.List;

/** 期日の着信と、再起動・更新・時刻変更のあとの予約し直し */
public final class RingReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        String a = i.getAction();
        if (Scheduler.TEST.equals(a)) {
            Ringer.ring(c, new long[0], 1);
        } else if (Scheduler.RING.equals(a)) {
            List<Task> due = Store.dueNow(c);
            if (due.isEmpty()) { Scheduler.reschedule(c); return; }
            long[] ids = new long[due.size()];
            for (int k = 0; k < ids.length; k++) ids[k] = due.get(k).id;
            Store.markRung(c, due);
            Ringer.ring(c, ids, ids.length);
        } else {
            Scheduler.reschedule(c);
        }
    }
}
