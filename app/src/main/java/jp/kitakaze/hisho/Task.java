package jp.kitakaze.hisho;

import org.json.JSONException;
import org.json.JSONObject;

final class Task {
    long id, due, next, doneAt;
    String company = "", person = "", what = "", raw = "";

    boolean open() { return doneAt == 0; }

    String who() {
        if (company.isEmpty()) return person;
        return person.isEmpty() ? company : company + " " + person;
    }

    /** 読み上げ用 */
    String speech() { return (who().isEmpty() ? "" : who() + "、") + what; }

    JSONObject json() throws JSONException {
        return new JSONObject().put("id", id).put("due", due).put("next", next).put("doneAt", doneAt)
                .put("company", company).put("person", person).put("what", what).put("raw", raw);
    }

    static Task from(JSONObject o) {
        Task t = new Task();
        t.id = o.optLong("id"); t.due = o.optLong("due"); t.next = o.optLong("next"); t.doneAt = o.optLong("doneAt");
        t.company = o.optString("company"); t.person = o.optString("person");
        t.what = o.optString("what"); t.raw = o.optString("raw");
        return t;
    }
}
