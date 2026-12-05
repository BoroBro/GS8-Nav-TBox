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
        m.navigating = r.hasCustomView || dist != null || man != null;
        m.distMeters = parseDistance(dist);
        m.maneuverText = man == null ? "" : man;
        m.tbt = maneuverToTbt(m.maneuverText);
        m.remaining = nz(r.viewTexts.get("remainingDistanceView"));
        m.eta       = nz(r.viewTexts.get("timeOfArrivalView"));
        m.duration  = nz(r.viewTexts.get("remainingTimeView"));
    }

    private static void parseGeneric(Raw r, NavManeuver m) {
        // неизвестный навигатор: берём title как дистанцию, text как манёвр — как сможем
        m.navigating = r.hasCustomView || notEmpty(r.title) || notEmpty(r.text);
        m.distMeters = parseDistance(r.title);
        m.maneuverText = nz(r.text);
        m.tbt = maneuverToTbt(m.maneuverText);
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

        // прибытие / финиш
        if (has(s, "прибыл", "прибуд", "финиш", "назначени", "arrive", "destination", "finish"))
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

    private static boolean has(String s, String... keys) {
        for (String k : keys) if (s.contains(k)) return true;
        return false;
    }
    private static boolean notEmpty(String s) { return s != null && !s.trim().isEmpty(); }
    private static String nz(String s) { return s == null ? "" : s.trim(); }
    private static String firstNonEmpty(String a, String b) { return notEmpty(a) ? a : b; }
}
