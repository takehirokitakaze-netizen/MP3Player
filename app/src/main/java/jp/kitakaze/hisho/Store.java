package jp.kitakaze.hisho;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 用件の保存。すべてメインスレッドから使う。変更したら必ず次の着信を予約し直す。 */
final class Store {
    private static final String KEY = "tasks";
    private Store() {}

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("hisho", Context.MODE_PRIVATE); }

    static List<Task> all(Context c) {
        List<Task> list = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs(c).getString(KEY, "[]"));
            for (int i = 0; i < a.length(); i++) list.add(Task.from(a.getJSONObject(i)));
        } catch (JSONException e) {
            // 壊れたデータは上書きで消さずに別名で残す
            prefs(c).edit().putString("broken", prefs(c).getString(KEY, "")).commit();
        }
        Collections.sort(list, (x, y) -> Long.compare(x.due, y.due));
        return list;
    }

    private static void write(Context c, List<Task> list) {
        JSONArray a = new JSONArray();
        try {
            for (Task t : list) a.put(t.json());
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        prefs(c).edit().putString(KEY, a.toString()).commit();
        Scheduler.reschedule(c);
    }

    static Task add(Context c, String raw) {
        Parser.Result r = Parser.parse(raw, LocalDateTime.now());
        List<Task> list = all(c);
        Task t = new Task();
        t.id = System.currentTimeMillis();
        for (Task x : list) if (x.id >= t.id) t.id = x.id + 1;
        t.company = r.company; t.person = r.person; t.what = r.what; t.raw = raw;
        t.due = t.next = millis(r.due);
        list.add(t);
        write(c, list);
        return t;
    }

    static void save(Context c, Task t) {
        List<Task> list = all(c);
        for (int i = 0; i < list.size(); i++) if (list.get(i).id == t.id) list.set(i, t);
        write(c, list);
    }

    static void delete(Context c, long id) {
        List<Task> list = all(c);
        for (int i = list.size() - 1; i >= 0; i--) if (list.get(i).id == id) list.remove(i);
        write(c, list);
    }

    static void done(Context c, Task t) { t.doneAt = System.currentTimeMillis(); save(c, t); }

    static void reopen(Context c, Task t) {
        t.doneAt = 0;
        t.next = Math.max(t.due, Scheduler.nextSlot(System.currentTimeMillis()));
        save(c, t);
    }

    /** 今日から数えて days 日後の朝9時に延ばす */
    static void postpone(Context c, Task t, int days) {
        t.due = t.next = millis(LocalDate.now().plusDays(days).atTime(9, 0));
        save(c, t);
    }

    static void postponeTo(Context c, Task t, long when) { t.due = t.next = when; save(c, t); }

    /** いま知らせるべき用件 */
    static List<Task> dueNow(Context c) {
        List<Task> r = new ArrayList<>();
        long now = System.currentTimeMillis() + 30_000;
        for (Task t : all(c)) if (t.open() && t.next <= now) r.add(t);
        return r;
    }

    static List<Task> byIds(Context c, long[] ids) {
        List<Task> r = new ArrayList<>();
        if (ids != null) for (Task t : all(c)) for (long id : ids) if (t.id == id && t.open()) r.add(t);
        return r;
    }

    /** 着信したら、完了するまで次の時刻（9時・13時・17時）にまた知らせる */
    static void markRung(Context c, List<Task> rung) {
        List<Task> list = all(c);
        long next = Scheduler.nextSlot(System.currentTimeMillis());
        for (Task t : list) for (Task r : rung) if (t.id == r.id) t.next = next;
        write(c, list);
    }

    static long millis(LocalDateTime d) { return d.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(); }
    static LocalDateTime date(long ms) { return LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault()); }

    /** 「1月2日（土）」。9時ちょうど以外は時刻も付ける */
    static String day(long ms, boolean speech) {
        LocalDateTime d = date(ms);
        String w = "月火水木金土日".substring(d.getDayOfWeek().getValue() - 1, d.getDayOfWeek().getValue());
        String s = d.getMonthValue() + "月" + d.getDayOfMonth() + "日" + (speech ? "、" + w + "曜日" : "（" + w + "）");
        if (d.getHour() == 9 && d.getMinute() == 0) return s;
        return s + (speech ? "、" : " ") + d.getHour() + (speech ? "時" : ":") + (speech
                ? (d.getMinute() == 0 ? "" : d.getMinute() + "分") : String.format(java.util.Locale.US, "%02d", d.getMinute()));
    }
}
