package com.gs8.navtbox.leahtts;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * Русский текст манёвра -> список имён фраз Leah. Слова, которых нет в словаре, пропускаются.
 * Токен вида «@имя» вставляет фразу напрямую (для проверки), «@pause» даёт паузу.
 */
public final class PhraseComposer {

    public static final String PAUSE = "@pause";

    private final Set<String> names;
    private final TreeSet<Integer> numbers = new TreeSet<>();

    public PhraseComposer(Set<String> clipNames) {
        this.names = clipNames;
        for (String n : clipNames) {
            if (n.matches("\\d+")) numbers.add(Integer.parseInt(n));
        }
    }

    /** Ближайшее число, для которого есть запись. */
    public int nearestNumber(int n) {
        Integer lo = numbers.floor(n), hi = numbers.ceiling(n);
        if (lo == null) return hi == null ? n : hi;
        if (hi == null) return lo;
        return (n - lo) <= (hi - n) ? lo : hi;
    }

    /** Фразы пакета Leah, записанные не по-русски (по прослушиванию 2026-12-26): в русской озвучке не используются. */
    public static boolean isForeign(String name) {
        return name.equals("hidden_camera") || name.equals("entering_controlled_speed_zone") || name.endsWith("_mph");
    }

    private void add(List<String> out, String name) {
        if (names.contains(name) && !isForeign(name)) out.add(name);
    }

    private static int ordinal(String w) {
        String[] o = {"перв", "втор", "трет", "четв", "пят", "шест", "седьм", "восьм"};
        for (int i = 0; i < o.length; i++) if (w.startsWith(o[i])) return i + 1;
        return 0;
    }

    private static final String[][] NUM_WORDS = {
            {"сто", "100"}, {"двести", "200"}, {"триста", "300"}, {"четыреста", "400"}, {"пятьсот", "500"},
            {"шестьсот", "600"}, {"семьсот", "700"}, {"восемьсот", "800"}, {"девятьсот", "900"},
            {"тысяча", "1000"}, {"тысячу", "1000"}, {"пятьдесят", "50"}, {"восемьдесят", "80"}, {"десять", "10"},
            {"один", "1"}, {"одна", "1"}, {"два", "2"}, {"две", "2"}, {"три", "3"}, {"четыре", "4"},
            {"пять", "5"}, {"шесть", "6"}, {"семь", "7"}, {"восемь", "8"}, {"девять", "9"}};

    private static boolean near(String[] raw, int i, int span, String... prefixes) {
        for (int j = Math.max(0, i - span); j <= Math.min(raw.length - 1, i + span); j++) {
            if (j == i) continue;
            for (String p : prefixes) if (raw[j].startsWith(p)) return true;
        }
        return false;
    }

    private int nearestOfSuffix(int v, String suffix) {
        int best = -1;
        for (String n : names) {
            if (!n.endsWith(suffix)) continue;
            String d = n.substring(0, n.length() - suffix.length());
            if (!d.matches("\\d+")) continue;
            int x = Integer.parseInt(d);
            if (best < 0 || Math.abs(x - v) < Math.abs(best - v)) best = x;
        }
        return best;
    }

    public List<String> compose(String text) {
        List<String> out = new ArrayList<>();
        String s = text.toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll("(\\d+)-[а-я]+", "$1");
        String[] raw = s.replaceAll("([,.;:!?])(\\s|$)", " , ").split("\\s+");
        for (int i = 0; i < raw.length; i++)
            for (String[] nw : NUM_WORDS) if (raw[i].equals(nw[0])) raw[i] = nw[1];
        boolean slightly = false, sharp = false, keep = false, until = false, hidden = false, speedNext = false, exitDir = false;
        int nth = 0;
        for (int i = 0; i < raw.length; i++) {
            String w = raw[i];
            if (w.isEmpty()) continue;
            if (w.equals(",")) { if (!out.isEmpty() && !PAUSE.equals(out.get(out.size() - 1))) out.add(PAUSE); continue; }
            if (w.startsWith("@")) { out.add(w.substring(1).equals("pause") ? PAUSE : w.substring(1)); continue; }
            if (w.matches("\\d+([.,]\\d+)?")) {
                double v = Double.parseDouble(w.replace(',', '.'));
                String next = i + 1 < raw.length ? raw[i + 1] : "";
                String next2 = i + 2 < raw.length ? raw[i + 2] : "";
                if (next.startsWith("съезд") || next.startsWith("выезд")) continue;   // номер съезда читает ветка «съезд»
                boolean kph = speedNext || next.startsWith("км/ч") || next.equals("kph") || (next.startsWith("километр") && next2.equals("в"));
                boolean mph = next.startsWith("миль/ч") || next.equals("mph") || (next.startsWith("мил") && next2.equals("в"));
                boolean km = !kph && (next.startsWith("км") || next.startsWith("километр"));
                boolean mi = !mph && next.startsWith("мил");
                boolean yd = next.startsWith("ярд");
                boolean m = next.startsWith("метр") || next.equals("м");
                if (kph || mph) {
                    int x = nearestOfSuffix((int) Math.round(v), kph ? "_kph" : "_mph");
                    if (x > 0) add(out, x + (kph ? "_kph" : "_mph"));
                    boolean unit = next.startsWith("км/ч") || next.equals("kph") || next.startsWith("миль/ч") || next.equals("mph")
                            || next.startsWith("километр") || next.startsWith("мил");
                    if (unit) i++;
                    if (unit && next2.equals("в")) i += 2;
                    speedNext = false;
                } else if (km && v == Math.rint(v) && v >= 1 && v <= 9) {
                    add(out, String.valueOf((int) v)); add(out, "kilometers"); i++;
                } else if (mi || yd) {
                    add(out, String.valueOf(nearestNumber((int) Math.round(v))));
                    add(out, mi ? "miles" : "yards"); i++;
                } else if (km || m) {
                    int meters = (int) Math.round(km ? v * 1000 : v);
                    add(out, String.valueOf(nearestNumber(meters)));
                    add(out, "meters"); i++;
                } else {
                    add(out, String.valueOf(nearestNumber((int) Math.round(v))));
                }
                continue;
            }
            if (names.contains(w)) { out.add(w); continue; }
            if (w.startsWith("через")) { add(out, "after"); continue; }
            if (w.equals("до")) { until = true; continue; }
            if (w.startsWith("затем") || w.startsWith("потом")) { add(out, "then"); continue; }
            if (w.equals("и")) {
                String nx = i + 1 < raw.length ? raw[i + 1] : "";
                if (nx.startsWith("сразу")) { add(out, "and_immediately"); i++; } else add(out, "and");
                continue;
            }
            if (w.startsWith("снова") || w.startsWith("опять")) { add(out, "again"); continue; }
            if (w.startsWith("плавн") || w.startsWith("слегка") || w.startsWith("немного") || w.startsWith("сдай")) { slightly = true; continue; }
            if (w.startsWith("резк") || w.startsWith("круто")) { sharp = true; continue; }
            if (w.startsWith("держи")) { keep = true; continue; }
            if (w.startsWith("скрыт")) { hidden = true; continue; }
            if (w.startsWith("поворот")) {
                String prev = i > 0 ? raw[i - 1] : "";
                int o = ordinal(prev);
                if (o >= 1 && o <= 3) nth = o;
                continue;
            }
            boolean left = w.startsWith("налево") || w.startsWith("влево") || w.startsWith("левее") || w.startsWith("лев") || w.startsWith("слева");
            boolean right = w.startsWith("направо") || w.startsWith("вправо") || w.startsWith("правее") || w.startsWith("прав") || w.startsWith("справа");
            if ((left || right) && (w.startsWith("слева") || w.startsWith("справа"))) {
                if (!near(raw, i, 2, "съезд", "выезд")) { continue; }
                continue; // учтено при обработке слова «съезд»
            }
            if ((left || right) && exitDir) {
                add(out, left ? "exit_left_ahead" : "exit_right_ahead");
                exitDir = false; slightly = sharp = keep = false; continue;
            }
            if (left || right) {
                String d = left ? "left" : "right";
                String pick;
                if (nth > 0) pick = "turn_" + new String[]{"", "first", "second", "third"}[nth] + "_" + d;
                else if (keep) pick = "keep_" + d;
                else if (sharp) pick = "sharp_" + d;
                else if (slightly) pick = "turn_slightly_" + d;
                else pick = "turn_" + d;
                add(out, pick);
                slightly = sharp = keep = false; nth = 0; continue;
            }
            if (w.startsWith("разворот") || w.startsWith("разверн")) {
                add(out, w.startsWith("разворот") && near(raw, i, 2, "впереди") ? "uturn_ahead" : "turn_around");
                continue;
            }
            if (w.startsWith("кольц") || w.startsWith("круг")) { add(out, "enter_roundabout"); continue; }
            if (w.startsWith("прямо")) { add(out, "go_straight_on"); continue; }
            if (w.startsWith("съезд") || w.startsWith("выезд")) {
                String prev = i > 0 ? raw[i - 1] : "";
                String nxt = i + 1 < raw.length ? raw[i + 1] : "";
                boolean sl = near(raw, i, 2, "слева"), sr = near(raw, i, 2, "справа");
                int n = prev.matches("\\d") ? Integer.parseInt(prev) : ordinal(prev);
                if (n == 0 && nxt.matches("\\d")) { n = Integer.parseInt(nxt); i++; }
                if (n == 0) n = ordinal(nxt);
                boolean nextWord = prev.startsWith("следующ") || nxt.startsWith("следующ");
                if (until) {
                    add(out, nextWord || n == 0 ? "until_next_exit" : n == 2 ? "until_second_exit" : n == 3 ? "until_thrid_exit" : "until_next_exit");
                    until = false;
                } else if (sl) add(out, "exit_left_ahead");
                else if (sr) add(out, "exit_right_ahead");
                else if (n >= 1 && n <= 8) add(out, "take_" + n + "_exit");
                else if (nextWord) add(out, "take_next_exit");
                else if (prev.equals("на")) add(out, "exit_at");
                else if (near(raw, i, 2, "впереди")) add(out, "exit_ahead");
                else add(out, "take_next_exit");
                continue;
            }
            if (w.startsWith("съезжайте") && !near(raw, i, 2, "трасс", "магистрал", "автостр")) { exitDir = true; continue; }
            if (w.startsWith("покиньте") || (w.startsWith("съезжайте") && near(raw, i, 2, "трасс", "магистрал", "автостр"))) { add(out, "leave_highway"); continue; }
            if (w.startsWith("трасс") || w.startsWith("шоссе") || w.startsWith("магистрал") || w.startsWith("автостр")) {
                if (!near(raw, i, 2, "покиньте")) add(out, "take_highway");
                continue;
            }
            if (w.startsWith("паром")) { add(out, "take_ferry"); continue; }
            if (w.startsWith("платн") || w.startsWith("оплат")) { add(out, "toll_charge"); continue; }
            if (w.startsWith("прибы") || w.startsWith("прибуд") || w.startsWith("назначен")) { add(out, "reached_destination"); continue; }
            if (w.startsWith("внимание")) { add(out, "attention"); continue; }
            if (w.startsWith("камер")) { add(out, "approach_fixed_radar"); hidden = false; continue; }
            if (w.startsWith("радар")) { add(out, hidden ? "hidden_radar_zone" : "approach_fixed_radar"); hidden = false; continue; }
            if ((w.startsWith("контрол") && !w.startsWith("контрольн")) || w.startsWith("ограничен")) {
                add(out, "approaching_controlled_speed_zone");
                continue;
            }
            if (w.startsWith("превыш")) { add(out, "speed_legal_limit_warning"); speedNext = true; continue; }
            if (w.startsWith("лимит") || w.startsWith("ограничение") || w.startsWith("скорост")) { speedNext = true; continue; }
            if (w.startsWith("менее") || w.startsWith("меньше")) { add(out, "please_reduce_less_than"); continue; }
            if (w.startsWith("снизьте") || w.startsWith("сбросьте")) { add(out, "reduce_speed"); continue; }
            if (w.startsWith("переезд")) { add(out, "custom_poi_rr_crossing"); continue; }
            if (w.startsWith("контрольн") && near(raw, i, 1, "точк")) { add(out, "checkpoint_beep"); continue; }
            if (w.equals("gps") || w.equals("гпс")) {
                String nx = i + 1 < raw.length ? raw[i + 1] : "";
                add(out, nx.startsWith("выкл") || nx.startsWith("потер") ? "gps_off" : "gps_on");
                if (!nx.isEmpty() && (nx.startsWith("вкл") || nx.startsWith("выкл") || nx.startsWith("потер"))) i++;
                continue;
            }
            // остальные слова пропускаем
        }
        while (!out.isEmpty() && PAUSE.equals(out.get(out.size() - 1))) out.remove(out.size() - 1);
        return out;
    }
}
