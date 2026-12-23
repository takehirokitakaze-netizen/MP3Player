package jp.kitakaze.hisho;

import java.text.Normalizer;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.TemporalAdjusters;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 話した言葉を「会社・人・用件・期日」に分ける。Androidに依存しない（PCで試験できる）。 */
public final class Parser {
    public static final class Result {
        public String company = "", person = "", what = "";
        public LocalDateTime due;
        /** 期日を言わなかったので1週間後にした */
        public boolean assumed;
    }

    public static final int DEFAULT_DAYS = 7;
    static final LocalTime MORNING = LocalTime.of(9, 0);

    private static final String TAIL = "(?:くらい|ぐらい|ほど|頃|ごろ)?(?:に(?!ち)|までに|まで|には|で|の(?=[、。\\s\\d朝昼夕夜午]|$))?(?:は)?";
    private static final String AFTER = "(?:くらい|ぐらい|ほど)?(?:後|あと|以内|したら|たったら|経ったら|して)";
    private static final String RANGE = "(\\d+)(?:[~〜、,・-](?:\\d+))?";
    private static final String DOW = "([月火水木金土日])曜日?";

    private static final Pattern HONOR = Pattern.compile("(さん|ちゃん|くん|君|様|さま|氏|社長|専務|常務|部長|課長|係長|店長|所長|先生)");
    private static final Pattern CORP = Pattern.compile(
            "^(.*?(?:株式会社|有限会社|合同会社|商事|商店|商会|工業|建設|建築|工務店|不動産|電機|電気|製作所|製薬|銀行|信金|保険|証券|物産|興業|産業|運輸|物流|印刷|食品|クリニック|病院|事務所|ホールディングス|サービス|システムズ?|会社|組合))(.*)$");

    private Parser() {}

    public static Result parse(String raw, LocalDateTime now) {
        Result r = new Result();
        String s = normalize(raw);
        StringBuilder sb = new StringBuilder(s);
        r.due = takeDate(sb, now);
        if (r.due == null) {
            r.due = LocalDateTime.of(now.toLocalDate().plusDays(DEFAULT_DAYS), MORNING);
            r.assumed = true;
        }
        s = clean(sb.toString());
        takeWho(s, r);
        if (r.what.isEmpty()) r.what = r.person.isEmpty() && r.company.isEmpty() ? normalize(raw) : "連絡する";
        return r;
    }

    public static boolean isCancel(String raw) {
        return clean(normalize(raw)).matches("(?:今の)?(?:は)?(?:取り消し|取消し?|とりけし|キャンセル|違う|ちがう|違います|間違い|間違えた)(?:て|です|する|して)?(?:ください)?");
    }

    public static boolean isEnd(String raw) {
        return clean(normalize(raw)).matches("(?:以上|終わり|おわり|ない|なし|もうない|大丈夫|オーケー|OK|ok)(?:です|だよ)?");
    }

    // ---- 期日 ----

    private static LocalDateTime takeDate(StringBuilder sb, LocalDateTime now) {
        LocalDate today = now.toLocalDate();
        LocalDate d = null;
        Matcher m;

        // 時間・分は「今から」なのでそのまま返す
        if ((m = take(sb, "(\\d+)時間" + "(半)?" + AFTER + TAIL)) != null)
            return now.plusMinutes(num(m, 1) * 60 + (m.group(2) != null ? 30 : 0));
        if ((m = take(sb, "(\\d+)分" + AFTER + TAIL)) != null)
            return now.plusMinutes(num(m, 1));

        if ((m = take(sb, RANGE + "日(?:間)?" + AFTER + TAIL)) != null) d = today.plusDays(num(m, 1));
        else if ((m = take(sb, RANGE + "週間" + AFTER + TAIL)) != null) d = today.plusWeeks(num(m, 1));
        else if ((m = take(sb, RANGE + "[かカヶケヵ箇]月(?:間)?" + AFTER + TAIL)) != null) d = today.plusMonths(num(m, 1));
        else if (take(sb, "半月" + AFTER + TAIL) != null) d = today.plusDays(15);
        else if (take(sb, "半年" + AFTER + TAIL) != null) d = today.plusMonths(6);
        else if (take(sb, "(?:しあさって|明々後日)" + TAIL) != null) d = today.plusDays(3);
        else if (take(sb, "(?:明後日|あさって)" + TAIL) != null) d = today.plusDays(2);
        else if (take(sb, "(?:明日|あした|あす)" + TAIL) != null) d = today.plusDays(1);
        else if ((m = take(sb, "(再来週|来週|今週)の?" + DOW + TAIL)) != null)
            d = monday(today).plusWeeks(week(m.group(1))).plusDays("月火水木金土日".indexOf(m.group(2)));
        else if ((m = take(sb, "(再来週|来週|今週)(?:中)?の?(初め|頭|末|終わり)?" + TAIL)) != null) {
            LocalDate mon = monday(today).plusWeeks(week(m.group(1)));
            String p = m.group(2);
            if (p == null) d = m.group(1).equals("今週") ? mon.plusDays(4) : today.plusWeeks(week(m.group(1)));
            else d = p.equals("初め") || p.equals("頭") ? mon : mon.plusDays(4);
        } else if ((m = take(sb, "(再来月|来月|今月)の?(\\d{1,2})日" + TAIL)) != null)
            d = dayOf(today.plusMonths(month(m.group(1))), num(m, 2));
        else if ((m = take(sb, "(再来月|来月|今月)の?(初め|頭|中旬|半ば|末|終わり)?" + TAIL)) != null) {
            LocalDate base = today.plusMonths(month(m.group(1)));
            String p = m.group(2);
            if (p == null) d = m.group(1).equals("今月") ? dayOf(base, 31) : dayOf(base, 1);
            else if (p.equals("中旬") || p.equals("半ば")) d = dayOf(base, 15);
            else d = p.equals("末") || p.equals("終わり") ? dayOf(base, 31) : dayOf(base, 1);
        } else if ((m = take(sb, "(来年)?の?(\\d{1,2})月(\\d{1,2})日" + TAIL)) != null) d = monthDay(today, m, 2, 3);
        else if ((m = take(sb, "()(?<!\\d)(\\d{1,2})/(\\d{1,2})(?!\\d)" + TAIL)) != null) d = monthDay(today, m, 2, 3);
        else if (take(sb, "(?:年が明けたら|年明け)(?:すぐ)?" + TAIL) != null) d = LocalDate.of(today.getYear() + 1, 1, 5);
        else if (take(sb, "月末" + TAIL) != null) d = dayOf(today, 31);
        else if ((m = take(sb, "(?:次の|今度の)?" + DOW + TAIL)) != null)
            d = today.with(TemporalAdjusters.next(DayOfWeek.of("月火水木金土日".indexOf(m.group(1)) + 1)));
        else if ((m = take(sb, "(?<![\\d月])(\\d{1,2})日(?:に(?!ち)|までに|まで|の(?=[、。\\s\\d朝午夕夜昼]))")) != null) {
            d = dayOf(today, num(m, 1));
            if (d.isBefore(today)) d = dayOf(today.plusMonths(1), num(m, 1));
        } else if (take(sb, "(?:今日|本日)(?:中)?" + TAIL) != null) d = today;

        LocalTime t = takeTime(sb);
        if (d == null && t == null) return null;
        if (d == null) {
            LocalDateTime x = LocalDateTime.of(today, t);
            return x.isAfter(now) ? x : x.plusDays(1);
        }
        LocalDateTime x = LocalDateTime.of(d, t == null ? MORNING : t);
        // 「今日」と言って9時を過ぎていれば1時間後
        return x.isAfter(now) ? x : now.plusHours(1);
    }

    private static LocalTime takeTime(StringBuilder sb) {
        Matcher m = take(sb, "(午前|午後|朝|昼|夕方|夜)?の?(\\d{1,2})時(?!間)(?:(\\d{1,2})分|(半))?" + TAIL);
        if (m != null) {
            int h = num(m, 2), min = m.group(3) != null ? num(m, 3) : m.group(4) != null ? 30 : 0;
            String p = m.group(1);
            boolean am = "午前".equals(p) || "朝".equals(p);
            // 「3時」のように午前・午後を言わなければ、1〜7時は午後とみなす
            if (!am && h < 12 && (p != null && !(p.equals("昼") && h >= 10) || h >= 1 && h <= 7)) h += 12;
            if (h == 24) h = 0;
            if (h > 23 || min > 59) return null;
            return LocalTime.of(h, min);
        }
        if (take(sb, "(?:夕方)" + TAIL) != null) return LocalTime.of(17, 0);
        if (take(sb, "(?:お昼|昼一|午後)" + TAIL) != null) return LocalTime.of(13, 0);
        if (take(sb, "(?:朝一|午前中|朝)" + TAIL) != null) return MORNING;
        return null;
    }

    private static LocalDate monthDay(LocalDate today, Matcher m, int a, int b) {
        int mo = num(m, a);
        if (mo < 1 || mo > 12) return null;
        LocalDate d = dayOf(LocalDate.of(today.getYear(), mo, 1), num(m, b));
        return d.isBefore(today) || "来年".equals(m.group(1)) ? dayOf(d.withDayOfMonth(1).plusYears(1), num(m, b)) : d;
    }

    private static LocalDate monday(LocalDate d) { return d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)); }
    private static int week(String s) { return s.equals("再来週") ? 2 : s.equals("来週") ? 1 : 0; }
    private static int month(String s) { return s.equals("再来月") ? 2 : s.equals("来月") ? 1 : 0; }
    private static LocalDate dayOf(LocalDate base, int day) {
        return base.withDayOfMonth(Math.max(1, Math.min(day, base.lengthOfMonth())));
    }
    private static int num(Matcher m, int g) {
        String v = m.group(g);
        return v.length() > 4 ? 9999 : Integer.parseInt(v);
    }

    /** 見つけた部分を文から抜き取る */
    private static Matcher take(StringBuilder sb, String regex) {
        Matcher m = Pattern.compile(regex).matcher(sb.toString());
        if (!m.find()) return null;
        sb.replace(m.start(), m.end(), "、");
        return m;
    }

    // ---- 相手 ----

    private static void takeWho(String s, Result r) {
        Matcher m = HONOR.matcher(s);
        while (m.find()) {
            int e = m.start(), b = e;
            while (b > 0 && isName(s.charAt(b - 1))) b--;
            if (b == e) while (b > 0 && isHira(s.charAt(b - 1)) && "のをにはがへも".indexOf(s.charAt(b - 1)) < 0) b--;
            String name = s.substring(b, e);
            if (name.isEmpty() || name.matches("お客|客|皆|みな|奥|お母|お父|母|父|息子|娘|仕|同|多|模|神|王")) continue;
            String title = m.group(1);
            Matcher c = CORP.matcher(name);
            if (c.matches()) { r.company = c.group(1); name = c.group(2); }
            r.person = name.isEmpty() ? title : name + title;

            int from = b;
            String before = s.substring(0, b);
            Matcher co = Pattern.compile("(?:^|[、。\\s])([^、。\\sをにへ]{1,20})[の、]$").matcher(before);
            if (r.company.isEmpty() && co.find()) { r.company = co.group(1); from = co.start(1); }
            String head = s.substring(0, from), tail = s.substring(m.end());
            tail = tail.replaceFirst("^(?:のところに|のところへ|のとこに|に対して|について|には|とは|から|の件で|の件|に|へ|と|は|の|が|を)?[、。\\s]*", keep(tail));
            r.what = clean(head + tail);
            return;
        }
        // 「山田商事に請求書」「山田商事、請求書」
        Matcher c = Pattern.compile("^([^、。\\sをにへ]{2,20})(?:に|へ|、)(.+)$").matcher(s);
        if (c.matches()) {
            Matcher k = CORP.matcher(c.group(1));
            if (k.matches() && k.group(2).isEmpty()) { r.company = c.group(1); r.what = clean(c.group(2)); return; }
        }
        r.what = s;
    }

    /** 「田中さんから折り返し」「田中さんと打ち合わせ」は意味が変わるので助詞を残す */
    private static String keep(String tail) {
        return tail.startsWith("から") ? "から" : tail.startsWith("と") && !tail.startsWith("とは") ? "と" : "";
    }

    private static boolean isName(char c) {
        Character.UnicodeBlock u = Character.UnicodeBlock.of(c);
        return u == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS || c == '々' || c == 'ー'
                || u == Character.UnicodeBlock.KATAKANA && c != '・' || c < 128 && Character.isLetter(c);
    }
    private static boolean isHira(char c) { return c >= 'ぁ' && c <= 'ん'; }

    // ---- 文字の整え ----

    static String normalize(String raw) {
        String s = Normalizer.normalize(raw, Normalizer.Form.NFKC).replace("ひと月", "1か月").replace("一昨日", "おととい");
        s = s.replaceAll("(?<=[\\p{InCJKUnifiedIdeographs}ぁ-んァ-ヶー0-9]) (?=[\\p{InCJKUnifiedIdeographs}ぁ-んァ-ヶ0-9])", "、");
        // 「十日後」「二週間」などの漢数字だけを数字に直す（人名の「三田」等は触らない）
        Matcher m = Pattern.compile("(?<![\\p{InCJKUnifiedIdeographs}&&[^月週年日一二三四五六七八九十朝夜後前]])([一二三四五六七八九十]+)(?=[〜~、・]?[一二三四五六七八九十]*(?:日(?![本市町野])|週間|[かカヶケヵ箇]月|月[一二三四五六七八九十\\d]|時|分後))").matcher(s);
        StringBuffer b = new StringBuffer();
        while (m.find()) m.appendReplacement(b, String.valueOf(kanji(m.group(1))));
        m.appendTail(b);
        return b.toString().trim();
    }

    private static int kanji(String k) {
        int total = 0, cur = 0;
        for (char c : k.toCharArray()) {
            if (c == '十') { total += (cur == 0 ? 1 : cur) * 10; cur = 0; }
            else cur = "一二三四五六七八九".indexOf(c) + 1;
        }
        return total + cur;
    }

    static String clean(String s) {
        String p;
        do {
            p = s;
            s = s.replaceAll("[、。,\\s]{2,}", "、").replaceAll("(?<=[をにへが])、", "")
                 .replaceAll("^[、。,\\s]+|[、。,\\s]+$", "")
                 .replaceFirst("^(?:えーっと|えーと|えっと|ええと|あのー|あの(?=、)|えー|そうだ(?=、)|あと(?=、)|に(?=、)|を(?=、))", "")
                 .replaceFirst("(?:、|って|と|を|ように)?(?:リマインド|通知|お知らせ|知らせ|教え|アラート)(?:して|て)?(?:ください|ちょうだい|くれ|ね)?$", "");
        } while (!p.equals(s));
        return s;
    }
}
