package jp.kitakaze.player

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 配達ログの「稼働ボタン」をスマホの浮きボタンから押すための送り役。
 * 押した瞬間にスマホの中へ控え（送信待ち）、電波があればすぐ、無ければ後で受け口へ送る。
 * 受け口は配達ログとは別の Apps Script（稼働ログの時刻だけを受け付ける）。
 */
object ShiftClient {
    private const val PREFS = "shift"
    private const val K_URL = "url"
    private const val K_KEY = "key"
    private const val K_STATE = "state"   // 最後に分かっている状態（受け口の返事＋手元の操作）
    private const val K_QUEUE = "queue"   // まだ送れていない操作

    val PARTS = listOf("朝", "昼", "夜")

    enum class Status { IDLE, RUN, PAUSED }

    data class Part(val st: String, val en: String, val bk: Int, val ps: String, val amt: Boolean = false)

    /** 今の状態。active は稼働中・中断中の部（無ければ null） */
    data class Snapshot(val d: String, val parts: Map<String, Part>, val active: String?, val status: Status)

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var lastError: String? = null
    var onChange: (() -> Unit)? = null

    private fun prefs(c: Context): SharedPreferences = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun url(c: Context) = prefs(c).getString(K_URL, "") ?: ""
    fun key(c: Context) = prefs(c).getString(K_KEY, "") ?: ""
    fun configured(c: Context) = url(c).startsWith("https://") && key(c).isNotBlank()
    fun pending(c: Context) = queue(c).length()
    fun lastError(): String? = lastError

    fun saveConfig(c: Context, url: String, key: String) {
        prefs(c).edit().putString(K_URL, url.trim()).putString(K_KEY, key.trim()).apply()
    }

    fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.JAPAN).format(Date())
    fun nowHM(): String = SimpleDateFormat("HH:mm", Locale.JAPAN).format(Date())

    fun toMin(hm: String): Int? {
        val m = Regex("^(\\d{1,2}):(\\d{2})$").find(hm) ?: return null
        return m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()
    }

    fun span(a: String, b: String): Int {
        val x = toMin(a) ?: return 0
        val y = toMin(b) ?: return 0
        return (y - x + 1440) % 1440
    }

    fun hm(min: Int): String = String.format(Locale.US, "%d:%02d", min / 60, min % 60)

    // ---- 状態 ----

    fun snapshot(c: Context): Snapshot {
        val o = try { JSONObject(prefs(c).getString(K_STATE, "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
        var d = o.optString("d", "")
        val parts = mutableMapOf<String, Part>()
        o.optJSONObject("parts")?.let { ps ->
            for (name in PARTS) ps.optJSONObject(name)?.let {
                parts[name] = Part(it.optString("st"), it.optString("en"), it.optInt("bk"), it.optString("ps"), it.optBoolean("amt"))
            }
        }
        val active = PARTS.lastOrNull { parts[it]?.let { p -> p.st.isNotEmpty() && p.en.isEmpty() } == true }
        // 日付が変わっていて、稼働中の部も無ければ、今日のまっさらな状態にする
        if (active == null && d != today()) { d = today(); parts.clear() }
        val status = when {
            active == null -> Status.IDLE
            parts[active]!!.ps.isNotEmpty() -> Status.PAUSED
            else -> Status.RUN
        }
        return Snapshot(d, parts, active, status)
    }

    private fun saveSnapshot(c: Context, d: String, parts: Map<String, Part>) {
        val ps = JSONObject()
        parts.forEach { (k, p) -> ps.put(k, JSONObject().put("st", p.st).put("en", p.en).put("bk", p.bk).put("ps", p.ps).put("amt", p.amt)) }
        prefs(c).edit().putString(K_STATE, JSONObject().put("d", d).put("parts", ps).toString()).apply()
    }

    /** 稼働時間（分）：中断した分を除く。稼働中・中断中は今まで */
    fun workedMin(p: Part): Int {
        val end = when { p.en.isNotEmpty() -> p.en; p.ps.isNotEmpty() -> p.ps; else -> nowHM() }
        return (span(p.st, end) - p.bk).coerceAtLeast(0)
    }

    // ---- 操作（押した瞬間に手元を更新して、送信待ちに積む） ----

    fun act(c: Context, op: String, part: String) {
        val s = snapshot(c)
        val t = nowHM()
        val parts = s.parts.toMutableMap()
        val cur = parts[part]
        when (op) {
            "start" -> parts[part] = Part(t, "", 0, "")
            "pause" -> if (cur != null) parts[part] = cur.copy(ps = t)
            "resume" -> if (cur != null) parts[part] = cur.copy(bk = cur.bk + span(cur.ps, t), ps = "")
            "end" -> if (cur != null) parts[part] = if (cur.ps.isNotEmpty()) cur.copy(en = cur.ps, ps = "") else cur.copy(en = t)
        }
        saveSnapshot(c, s.d, parts)
        val q = queue(c)
        q.put(JSONObject().put("op", op).put("part", part).put("d", s.d).put("t", t))
        prefs(c).edit().putString(K_QUEUE, q.toString()).apply()
        notifyChange()
        flush(c)
    }

    /** 終わった部の金額と件数。tot＝true なら「アプリの今日の合計」（前の部の分は受け口で引く） */
    fun amount(c: Context, part: String, d: String, r: Int, rt: Int, u: Int, ut: Int, tot: Boolean) {
        val s = snapshot(c)
        if (s.d == d) {
            val parts = s.parts.toMutableMap()
            parts[part]?.let { parts[part] = it.copy(amt = true) }
            saveSnapshot(c, s.d, parts)
        }
        val q = queue(c)
        q.put(JSONObject().put("op", "amount").put("part", part).put("d", d).put("t", "")
            .put("r", r).put("rt", rt).put("u", u).put("ut", ut).put("tot", if (tot) 1 else 0))
        prefs(c).edit().putString(K_QUEUE, q.toString()).putBoolean(K_TOT, tot).apply()
        notifyChange()
        flush(c)
    }

    private const val K_TOT = "tot"
    /** 前回「アプリの今日の合計」で入れたか */
    fun lastTot(c: Context) = prefs(c).getBoolean(K_TOT, true)

    /** 終わったのに金額がまだの部（無ければ null） */
    fun needAmount(s: Snapshot): String? = PARTS.lastOrNull { s.parts[it]?.let { p -> p.en.isNotEmpty() && !p.amt } == true }

    private fun queue(c: Context): JSONArray =
        try { JSONArray(prefs(c).getString(K_QUEUE, "[]") ?: "[]") } catch (_: Exception) { JSONArray() }

    private fun notifyChange() = main.post { onChange?.invoke() }

    /** 送信待ちを順に送る。送り終わったら受け口の状態に合わせる */
    fun flush(c: Context) {
        if (!configured(c)) return
        val app = c.applicationContext
        io.execute {
            try {
                while (true) {
                    val q = queue(app)
                    if (q.length() == 0) break
                    val op = q.getJSONObject(0)
                    val params = mutableMapOf(
                        "op" to op.getString("op"), "part" to op.getString("part"),
                        "d" to op.getString("d"), "t" to op.optString("t")
                    )
                    for (k in listOf("r", "rt", "u", "ut", "tot")) if (op.has(k)) params[k] = op.get(k).toString()
                    val res = call(app, params) ?: break   // 電波なし：次の機会に
                    if (!res.optBoolean("ok")) {
                        lastError = res.optString("err")
                        if (res.optString("err") == "key") break  // 合言葉違いは送り続けても無駄
                    } else lastError = null
                    // 送れた（または受け口が受け付けなかった）ものは列から外す
                    val rest = JSONArray()
                    for (i in 1 until q.length()) rest.put(q.get(i))
                    app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(K_QUEUE, rest.toString()).commit()
                    if (rest.length() == 0) res.optJSONObject("state")?.let { adopt(app, it) }
                }
            } finally { notifyChange() }
        }
    }

    /** 送信待ちが無いときだけ、受け口の最新の状態を読む（パソコンの画面で押した分も反映） */
    fun sync(c: Context) {
        if (!configured(c) || pending(c) > 0) { flush(c); return }
        val app = c.applicationContext
        val d = snapshot(app).let { if (it.active != null) it.d else today() }
        io.execute {
            val res = call(app, mapOf("op" to "state", "d" to d))
            if (res != null && res.optBoolean("ok") && pending(app) == 0) res.optJSONObject("state")?.let { adopt(app, it) }
            if (res != null) lastError = if (res.optBoolean("ok")) null else res.optString("err")
            notifyChange()
        }
    }

    private fun adopt(c: Context, st: JSONObject) {
        val parts = mutableMapOf<String, Part>()
        st.optJSONObject("parts")?.let { ps ->
            for (name in PARTS) ps.optJSONObject(name)?.let {
                parts[name] = Part(it.optString("st"), it.optString("en"), it.optInt("bk"), it.optString("ps"), it.optBoolean("amt"))
            }
        }
        saveSnapshot(c, st.optString("d", today()), parts)
    }

    /** 受け口を呼ぶ。つながらなければ null */
    fun call(c: Context, params: Map<String, String>): JSONObject? {
        return try {
            val qs = (params + ("k" to key(c))).entries.joinToString("&") {
                it.key + "=" + URLEncoder.encode(it.value, "UTF-8")
            }
            val conn = URL(url(c) + (if (url(c).contains("?")) "&" else "?") + qs).openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 20_000
            conn.instanceFollowRedirects = true
            try {
                if (conn.responseCode !in 200..299) return null
                JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            } finally { conn.disconnect() }
        } catch (_: Exception) { null }
    }
}
