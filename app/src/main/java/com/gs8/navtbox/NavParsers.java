package com.gs8.navtbox;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Разбор манёвра из навигационного уведомления — провайдерная схема: каждый навигатор
 * подключается своим профилем. Профиль выбирается автоматически по пакету; в настройке
 * можно переопределить вручную.
 *
 * Пока реализован профиль семейства Яндекса (Yango — приоритет; Яндекс.Навигатор,
 * Яндекс.Карты — та же разметка уведомления, см. YaNaviPeb). Неизвестные навигаторы
 * идут через «обобщённый» профиль: тексты title/text + эвристика, плюс полный дамп в лог.
 *
 * Выход — NavManeuver в терминах нашего моста/приборки: дистанция в метрах, код иконки TBT
 * (таблица MapIcon штатного MeterController), текст манёвра, остаток пути/времени, ETA.
 */
public final class NavParsers {

    private NavParsers() {}

    /** Коды иконок приборки/HUD (из MeterController MapIcon). */
    public static final int TBT_UNKNOWN = 0;
    public static final int TBT_BACK_RIGHT = 1, TBT_SHARP_RIGHT = 2, TBT_RIGHT = 3, TBT_SOFT_RIGHT = 4;
    public static final int TBT_AHEAD = 5, TBT_SOFT_LEFT = 6, TBT_LEFT = 7, TBT_SHARP_LEFT = 8, TBT_BACK_LEFT = 9;
    public static final int TBT_RROUND_RIGHT = 19, TBT_RROUND_AHEAD = 21, TBT_RROUND_LEFT = 23;
    public static final int TBT_ENTER_RROUND = 99, TBT_ENTER_LROUND = 120;
    public static final int TBT_DESTINATION = 30;

    /** Профиль «кто и как шлёт уведомление». */
    public enum Profile { AUTO, YANDEX, GENERIC }

    /** Разобранный манёвр. distMeters<0 — не распознано. tbt==0 — иконка не определена. */
    public static final class NavManeuver {
        public boolean navigating;
        public int distMeters = -1;     // до ближайшего манёвра
        public int tbt = TBT_UNKNOWN;   // код иконки
        public String maneuverText = "";
        public String remaining = "";   // остаток пути (как есть)
        public String eta = "";         // время прибытия
        public String duration = "";    // остаток времени
        public boolean hasIcon;
        public String sourcePkg = "";
        public String profile = "";

        @Override public String toString() {
            return "nav=" + navigating + " dist=" + distMeters + "м tbt=" + tbt
                    + " «" + maneuverText + "»"
                    + (remaining.isEmpty() ? "" : " ост=" + remaining)
                    + (eta.isEmpty() ? "" : " ETA=" + eta)
                    + (duration.isEmpty() ? "" : " вр=" + duration)
                    + (hasIcon ? " [icon]" : "")
                    + " [" + profile + "/" + sourcePkg + "]";
        }
    }

    /** Сырые данные, собранные слушателем из уведомления. */
    public static final class Raw {
        public String pkg = "";
        public String title = "", text = "", sub = "";
        public boolean hasCustomView;
        public Map<String,String> viewTexts = new LinkedHashMap<>();  // resource-id -> текст
        public Map<String,String> viewIcons = new LinkedHashMap<>();  // resource-id -> размер иконки
    }

    // -------- выбор профиля --------

    public static Profile autoProfile(String pkg) {
        if (pkg == null) return Profile.GENERIC;
        // Yango и семейство Яндекса
        if (pkg.contains("yango") || pkg.contains("yandexnavi") || pkg.contains("yandexmaps")
                || pkg.startsWith("ru.yandex.yandexnavi") || pkg.startsWith("ru.yandex.yandexmaps")
                || pkg.contains("yandex.navi") || pkg.contains("yandex.maps"))
            return Profile.YANDEX;
        return Profile.GENERIC;
    }

    public static NavManeuver parse(Raw r, Profile forced) {
        Profile p = (forced == null || forced == Profile.AUTO) ? autoProfile(r.pkg) : forced;
        NavManeuver m = new NavManeuver();
        m.sourcePkg = r.pkg;
        m.profile = p.name();
        m.hasIcon = !r.viewIcons.isEmpty();
        if (p == Profile.YANDEX) parseYandex(r, m); else parseGeneric(r, m);
        return m;
    }

    // -------- профиль Яндекса (Yango/Навигатор/Карты) --------
    // Разметка уведомления: titleView=дистанция, descriptionView=манёвр,
    // remainingDistanceView, timeOfArrivalView, remainingTimeView; иконка primaryIcon*.

    private static void parseYandex(Raw r, NavManeuver m) {
        String dist = firstNonEmpty(r.viewTexts.get("titleView"), r.title);
        String man  = firstNonEmpty(r.viewTexts.get("descriptionView"), r.text);
        m.distMeters = parseDistance(dist);
        m.maneuverText = man == null ? "" : man;
        m.tbt = maneuverToTbt(m.maneuverText);
        // 3.20+: «ведёт» только если в уведомлении реально есть дистанция или манёвр. Раньше firstNonEmpty
        // возвращал "" (не null), и ЛЮБОЕ уведомление yandex/maps/navi считалось ведением -> фантомный манёвр.
        m.navigating = m.distMeters >= 0 || m.tbt != TBT_UNKNOWN;
        m.remaining = nz(r.viewTexts.get("remainingDistanceView"));
        m.eta       = nz(r.viewTexts.get("timeOfArrivalView"));
        m.duration  = nz(r.viewTexts.get("remainingTimeView"));
    }

    private static void parseGeneric(Raw r, NavManeuver m) {
        // неизвестный навигатор: берём title как дистанцию, text как манёвр — как сможем
        m.distMeters = parseDistance(r.title);
        m.maneuverText = nz(r.text);
        m.tbt = maneuverToTbt(m.maneuverText);
        m.navigating = m.distMeters >= 0 || m.tbt != TBT_UNKNOWN;
    }

    // -------- дистанция: "200 м", "1,2 км", "350 m", "1.2 km" -> метры --------

    public static int parseDistance(String s) {
        if (s == null) return -1;
        String t = s.toLowerCase(java.util.Locale.ROOT).replace(' ', ' ').trim();
        java.util.regex.Matcher km = java.util.regex.Pattern
                .compile("([0-9]+[.,]?[0-9]*)\\s*(км|km)").matcher(t);
        if (km.find()) {
            double v = Double.parseDouble(km.group(1).replace(',', '.'));
            return (int) Math.round(v * 1000);
        }
        java.util.regex.Matcher me = java.util.regex.Pattern
                .compile("([0-9]+)\\s*(м|m)\\b").matcher(t);
        if (me.find()) return Integer.parseInt(me.group(1));
        return -1;
    }

    // -------- текст манёвра -> код иконки TBT --------
    // порядок важен: сначала более специфичные фразы.

    public static int maneuverToTbt(String raw) {
        if (raw == null) return TBT_UNKNOWN;
        String s = raw.toLowerCase(java.util.Locale.ROOT);

        // прибытие / финиш (расширено: Yango не всегда использует одни и те же формулировки)
        if (has(s, "прибыл", "прибуд", "финиш", "назначени", "конечн", "конец маршрут",
                "вы на месте", "точка маршрута", "arrive", "destination", "finish", "endpoint", "you have arrived"))
            return TBT_DESTINATION;

        // разворот
        if (has(s, "разворот", "развернит", "u-turn", "uturn", "make a u"))
            return s.contains("прав") || s.contains("right") ? TBT_BACK_RIGHT : TBT_BACK_LEFT;

        // кольцо / круговое
        if (has(s, "кольц", "кругов", "roundabout", "круг")) {
            if (has(s, "1-й", "1 съезд", "перв", "1st", "first")) return TBT_RROUND_RIGHT;
            if (has(s, "прямо", "ahead", "straight")) return TBT_RROUND_AHEAD;
            if (has(s, "налев", "left")) return TBT_RROUND_LEFT;
            return TBT_ENTER_RROUND;
        }

        // резко
        if (has(s, "резко")) return s.contains("прав") ? TBT_SHARP_RIGHT : TBT_SHARP_LEFT;
        if (has(s, "sharp")) return s.contains("right") ? TBT_SHARP_RIGHT : TBT_SHARP_LEFT;

        // плавно / держитесь
        if (has(s, "плавно", "держит", "примкн", "slight", "keep", "bear"))
            return (s.contains("прав") || s.contains("right")) ? TBT_SOFT_RIGHT : TBT_SOFT_LEFT;

        // обычный поворот
        if (has(s, "направо", "right", "вправо")) return TBT_RIGHT;
        if (has(s, "налево", "left", "влево"))    return TBT_LEFT;

        // прямо
        if (has(s, "прямо", "ahead", "straight", "продолж", "continue")) return TBT_AHEAD;

        return TBT_UNKNOWN;
    }

    // -------- общий признак навигатора по пакету (слушатель + accessibility) --------

    public static boolean isNavPackage(String pkg) {
        if (pkg == null) return false;
        String p = pkg.toLowerCase(java.util.Locale.ROOT);
        return p.contains("yango") || p.contains("yandex")
                || p.contains("navi") || p.contains("maps")
                || p.contains("2gis") || p.contains("dublgis") || p.contains("gis")
                || p.contains("navitel") || p.contains("sygic");
    }

    // -------- манёвр из карточки на экране (accessibility): тексты + contentDescription --------
    // наименьшая дистанция — до ближайшего манёвра, наибольшая — остаток до цели;
    // tbt — по всем строкам (вкл. contentDescription стрелки, если навигатор его задаёт).

    public static NavManeuver fromScreen(java.util.List<String> texts, java.util.List<String> descs,
                                         String pkg, Profile forced) {
        Profile p = (forced == null || forced == Profile.AUTO) ? autoProfile(pkg) : forced;
        NavManeuver m = new NavManeuver();
        m.sourcePkg = pkg;
        m.profile = p.name() + "/scr";
        java.util.List<String> all = new java.util.ArrayList<>();
        if (texts != null) all.addAll(texts);
        if (descs != null) all.addAll(descs);
        int min = -1, max = -1;
        for (String s : all) {
            int d = parseDistance(s);
            if (d < 0) continue;
            if (min < 0 || d < min) min = d;
            if (d > max) max = d;
        }
        m.distMeters = min;
        if (max > 0 && max != min) m.remaining = max >= 1000
                ? String.format(java.util.Locale.US, "%.1f", max / 1000.0).replace('.', ',') + " км"
                : max + " м";
        StringBuilder join = new StringBuilder();
        for (String s : all) join.append(s).append(' ');
        m.tbt = maneuverToTbt(join.toString());
        m.maneuverText = pickManeuverText(all);
        m.eta = findTime(all);
        m.navigating = (m.distMeters >= 0) || (m.tbt != TBT_UNKNOWN);
        m.hasIcon = false;
        return m;
    }

    private static String pickManeuverText(java.util.List<String> all) {
        for (String s : all) if (maneuverToTbt(s) != TBT_UNKNOWN) return s;
        return "";
    }

    private static String findTime(java.util.List<String> all) {
        java.util.regex.Pattern pt = java.util.regex.Pattern.compile("\\b([01]?[0-9]|2[0-3]):[0-5][0-9]\\b");
        for (String s : all) { java.util.regex.Matcher mm = pt.matcher(s); if (mm.find()) return mm.group(); }
        return "";
    }

    // -------- озвучка: код манёвра -> фраза по-русски --------

    /** Код типа манёвра androidx.car.app Maneuver -> наш код иконки TBT (MeterController). */
    public static int carAppTypeToTbt(int type) {
        switch (type) {
            case 1: case 2: case 36: return TBT_AHEAD;                 // depart/name-change/straight
            case 3: case 5: case 13: case 21: case 25: case 27: return TBT_SOFT_LEFT;
            case 4: case 6: case 14: case 22: case 26: case 28: return TBT_SOFT_RIGHT;
            case 7: case 15: case 23: return TBT_LEFT;
            case 8: case 16: case 24: return TBT_RIGHT;
            case 9: case 17: return TBT_SHARP_LEFT;
            case 10: case 18: return TBT_SHARP_RIGHT;
            case 11: case 19: return TBT_BACK_LEFT;                    // u-turn left
            case 12: case 20: return TBT_BACK_RIGHT;                   // u-turn right
            case 29: return TBT_AHEAD;                                 // merge unspecified
            case 32: case 33: case 34: case 35: case 43: case 45: return TBT_ENTER_RROUND; // кольцо
            case 44: case 46: return TBT_AHEAD;                        // выезд с кольца
            case 37: case 38: case 47: case 48: case 49: case 50: return TBT_AHEAD; // паром
            case 39: case 40: case 41: case 42: return TBT_DESTINATION; // прибытие
            default: return TBT_AHEAD;
        }
    }

    public static String tbtToPhraseRu(int tbt) {
        switch (tbt) {
            case TBT_AHEAD: return "прямо";
            case TBT_RIGHT: return "направо";
            case TBT_LEFT: return "налево";
            case TBT_SOFT_RIGHT: return "плавно направо";
            case TBT_SOFT_LEFT: return "плавно налево";
            case TBT_SHARP_RIGHT: return "резко направо";
            case TBT_SHARP_LEFT: return "резко налево";
            case TBT_BACK_RIGHT:
            case TBT_BACK_LEFT: return "разворот";
            case TBT_RROUND_RIGHT:
            case TBT_RROUND_AHEAD:
            case TBT_RROUND_LEFT:
            case TBT_ENTER_RROUND:
            case TBT_ENTER_LROUND: return "на кольцо";
            case TBT_DESTINATION: return "вы прибыли";
            default: return "";
        }
    }

    private static boolean has(String s, String... keys) {
        for (String k : keys) if (s.contains(k)) return true;
        return false;
    }
    private static boolean notEmpty(String s) { return s != null && !s.trim().isEmpty(); }
    private static String nz(String s) { return s == null ? "" : s.trim(); }
    private static String firstNonEmpty(String a, String b) { return notEmpty(a) ? a : b; }
}
