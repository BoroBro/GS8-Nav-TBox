package com.gs8.navtbox;

import android.content.SharedPreferences;

/**
 * Единая схема настроек ГУ, которыми можно управлять с бокса (канал CFG1).
 * Белый список, типы и диапазоны живут здесь и проверяются на ГУ; бокс использует ту же схему только для рисования экрана.
 * Критичное (источник GPS на ГУ, IP, CAN-тесты, отладка) сюда не входит и удалённо не меняется.
 */
public final class CfgSchema {
    private CfgSchema() {}

    public static final int B = 0, I = 1, E = 2;   // bool, int, enum

    public static final class Def {
        public final String key, group, label, sub;
        public final int type;
        public final int min, max, step;      // для I без allowed
        public final int[] allowed;           // для I: допустимые значения (если задан, min/max/step не используются)
        public final String[] enums;          // для E: допустимые значения
        public final String[] enumLabels;     // для E и I с allowed: подписи на экране бокса
        public final String dflt;
        public final boolean confirm;         // включение требует подтверждения на боксе
        Def(String key, String group, String label, String sub, int type, int min, int max, int step,
            int[] allowed, String[] enums, String[] enumLabels, String dflt, boolean confirm) {
            this.key = key; this.group = group; this.label = label; this.sub = sub; this.type = type;
            this.min = min; this.max = max; this.step = step; this.allowed = allowed;
            this.enums = enums; this.enumLabels = enumLabels; this.dflt = dflt; this.confirm = confirm;
        }
    }

    private static final String G_HUD = "Манёвры на HUD", G_LIM = "Озвучка лимита скорости", G_NEAR = "Ближний режим манёвров", G_EXP = "Опыты ближнего режима";

    public static final Def[] ALL = new Def[]{
        new Def(BridgeService.K_HUD, G_HUD, "Показывать манёвры на HUD", "Вывод на приборную панель", B, 0, 0, 0, null, null, null, "0", true),
        new Def(BridgeService.K_TTS, G_HUD, "Голосовые подсказки поворотов", null, B, 0, 0, 0, null, null, null, "0", false),
        new Def(BridgeService.K_TTS_LEAD, G_HUD, "За сколько до манёвра говорить", "Одна фраза «Через N метров…» на манёвр, без повторов", I, 0, 0, 0,
            new int[]{100, 150, 200, 300, 500, 700, 1000}, null, new String[]{"100 м", "150 м", "200 м", "300 м", "500 м", "700 м", "1 км"}, "300", false),
        new Def(BridgeService.K_TTS_SEL, G_HUD, "Говорить только о выбранных манёврах", "Выключено — озвучиваются все манёвры", B, 0, 0, 0, null, null, null, "1", false),
        new Def(BridgeService.K_TTS_M_UTURN, G_HUD, "Развороты", null, B, 0, 0, 0, null, null, null, "1", false),
        new Def(BridgeService.K_TTS_M_ROUND, G_HUD, "Кольца", null, B, 0, 0, 0, null, null, null, "1", false),
        new Def(BridgeService.K_TTS_M_SHARP, G_HUD, "Резкие повороты", null, B, 0, 0, 0, null, null, null, "1", false),
        new Def(BridgeService.K_TTS_M_TURN, G_HUD, "Повороты налево и направо", null, B, 0, 0, 0, null, null, null, "0", false),
        new Def(BridgeService.K_TTS_M_SOFT, G_HUD, "Плавные повороты и перестроения", null, B, 0, 0, 0, null, null, null, "0", false),
        new Def(BridgeService.K_TTS_M_AHEAD, G_HUD, "«Прямо», съезды и развилки", "Yango часто так обозначает съезды", B, 0, 0, 0, null, null, null, "0", false),
        new Def(BridgeService.K_TTS_M_FINISH, G_HUD, "«Вы прибыли»", null, B, 0, 0, 0, null, null, null, "1", false),
        new Def(BridgeService.K_TTS_M_FAST, G_HUD, "Любые повороты на скорости выше порога", "Чтобы успеть среагировать на ходу", B, 0, 0, 0, null, null, null, "1", false),
        new Def(BridgeService.K_TTS_M_FASTKMH, G_HUD, "Порог скорости", "км/ч", I, 30, 130, 10, null, null, null, "60", false),
        new Def(BridgeService.K_TTS_CH, G_HUD, "Канал озвучки", "Навигация ГУ (GIS) — отдельная громкость навигации", E, 0, 0, 0, null,
            new String[]{"MEDIA", "GIS", "GIS11"}, new String[]{"Медиа", "Навигация ГУ", "Навигация (поток 11)"}, "GIS", false),
        new Def(BridgeService.K_TTS_VOL, G_HUD, "Громкость озвучки", "%; мягкая регулировка поверх громкости канала, если даже минимум на ГУ слишком громко", I, 10, 100, 10, null, null, null, "100", false),
        new Def(BridgeService.K_FINISH_HOLD_S, G_HUD, "Сколько держать «Вы прибыли»", null, I, 0, 0, 0,
            new int[]{0, 3, 5, 7, 10, 15}, null, new String[]{"Нет", "3 с", "5 с", "7 с", "10 с", "15 с"}, "7", false),
        new Def(BridgeService.K_SPEED_SOURCE, G_HUD, "Откуда брать скорость", "GPS или шина CAN машины", E, 0, 0, 0, null,
            new String[]{"GPS", "AUTO_CAN"}, new String[]{"GPS", "С машины (CAN)"}, "GPS", false),
        new Def(BridgeService.K_X_ICMSPD, G_HUD, "Скорость в навигаторе как на приборке", "Yango и «Стрелка» показывают скорость как стрелка приборки", B, 0, 0, 0, null, null, null, "0", false),
        new Def(BridgeService.K_TTS_LIM, G_LIM, "Озвучивать лимит скорости", "Говорит «Лимит 60 км/ч» при смене знака на карте Yango", B, 0, 0, 0, null, null, null, "0", false),
        new Def(BridgeService.K_TTS_OVER, G_LIM, "Озвучивать превышение скорости", "«Внимание. Снизьте скорость. Лимит 60 км/ч»", B, 0, 0, 0, null, null, null, "0", false),
        new Def(BridgeService.K_TTS_ALERT, G_LIM, "Как предупреждать о превышении", "Сигнал есть только у голоса Leah; у других движков говорится фраза", E, 0, 0, 0, null,
            new String[]{"WORD", "CHIME", "CHIME_ONLY", "SHORT"}, new String[]{"Слова: «Внимание, снизьте скорость, лимит N»", "Сигнал и «N км/ч»", "Только сигнал", "Только «N км/ч»"}, "WORD", false),
        new Def(BridgeService.K_TTS_MARGIN, G_LIM, "Допуск превышения", "км/ч; говорить, когда скорость больше лимита плюс допуск", I, 0, 30, 1, null, null, null, "0", false),
        new Def(BridgeService.K_TTS_OVER_GAP, G_LIM, "Повторять не чаще, чем раз в", null, I, 0, 0, 0,
            new int[]{5, 10, 20, 30, 60}, null, new String[]{"5 с", "10 с", "20 с", "30 с", "60 с"}, "20", false),
        new Def(BridgeService.K_TTS_CAM, G_LIM, "Превышение только в зоне камер", "Вне камер превышение молчит; зона — пока Yango показывает «Камера контроля скорости»", B, 0, 0, 0, null, null, null, "0", false),
        new Def(BridgeService.K_TTS_CAM_WIN, G_LIM, "Окно зоны камеры для лимитов 80+", "За сколько метров до камеры следить при лимите 80 и скорости выше 80; для 60–70: 300 м, 40–50: 200 м, 20–30: 120 м", I, 0, 0, 0,
            new int[]{300, 500, 700}, null, new String[]{"300 м", "500 м", "700 м"}, "500", false),
        new Def(BridgeService.K_TTS_CAM_W30, G_LIM, "Окно камеры при лимите 20–30", "м до камеры", I, 50, 500, 10, null, null, null, "120", false),
        new Def(BridgeService.K_TTS_CAM_W50, G_LIM, "Окно камеры при лимите 40–50", "м до камеры", I, 50, 500, 10, null, null, null, "200", false),
        new Def(BridgeService.K_TTS_CAM_W70, G_LIM, "Окно камеры при лимите 60–70", "м до камеры", I, 50, 800, 10, null, null, null, "300", false),
        new Def(BridgeService.K_TTS_CAM_REACH, G_LIM, "Запас времени до камеры", "с; окно не меньше пути за это время на текущей скорости", I, 0, 15, 1, null, null, null, "5", false),
        new Def(BridgeService.K_NEAR_ON, G_NEAR, "Считать дистанцию до манёвра самим", "Вблизи манёвра точнее, чем данные Yango", B, 0, 0, 0, null, null, null, "1", false),
        new Def(BridgeService.K_DIST_OFS, G_NEAR, "Поправка дистанции", "м; к дистанции при входе в ближний режим", I, -150, 100, 10, null, null, null, "0", false),
        new Def(BridgeService.K_NEAR_THR, G_NEAR, "Включать, когда до манёвра меньше", "м, 50–350 с шагом 50", I, 50, 350, 50, null, null, null, "200", false),
        new Def(BridgeService.K_NEAR_ZERO_S, G_NEAR, "Сколько держать «0 м» после манёвра", "потом HUD гаснет до нового манёвра", I, 0, 0, 0,
            new int[]{2, 3, 5, 7, 10}, null, new String[]{"2 с", "3 с", "5 с", "7 с", "10 с"}, "5", false),
        new Def(BridgeService.K_NEAR_COEF, G_NEAR, "Коэффициент пути", "%, −6: считать на 6 % меньше пройденного", I, -30, 30, 1, null, null, null, "0", false),
        new Def(BridgeService.K_X_NEAR1M, G_NEAR, "Плавный отсчёт метров до манёвра", "Вблизи манёвра дистанция на HUD уменьшается по метру, а не скачками по 10 м", B, 0, 0, 0, null, null, null, "0", false),
        new Def(BridgeService.K_X_SNAPDN, G_EXP, "Подтягивать дистанцию к Yango (опыт)", "Если Yango показывает меньше нашей оценки, приравниваем вниз", B, 0, 0, 0, null, null, null, "0", false),
        new Def(BridgeService.K_X_SNAPMOVE, G_EXP, "Подтяжка к Yango и на ходу (опыт)", "Нужна и «Подтягивать»: на ходу порог 3 м, держим 0,5 с", B, 0, 0, 0, null, null, null, "0", false),
        new Def(BridgeService.K_X_SNAPOFS, G_EXP, "Подтяжка с поправкой дистанции (опыт)", "Нужна «Подтягивать»: цель = Yango плюс «Поправка дистанции»", B, 0, 0, 0, null, null, null, "0", false),
        new Def(BridgeService.K_X_FASTSCAN, G_EXP, "Чаще снимать экран у манёвра (опыт)", "≤250 м: снимок без паузы, на стоянке не реже 1 с", B, 0, 0, 0, null, null, null, "0", false),
    };

    /**
     * Зависимости настроек: {дочерняя, родительская (булева)}. Дочерняя строка на экране показывается серой и недоступной,
     * пока родитель выключен (с учётом цепочки: подтяжка на ходу зависит от подтяжки, та от ближнего режима).
     * Используется и на ГУ, и на боксе (панель «ГУ»), чтобы правило было одно. Родитель обязан быть булевым ключом.
     */
    public static final String[][] DEPS = {
        {BridgeService.K_TTS_LEAD, BridgeService.K_TTS},
        {BridgeService.K_TTS_SEL, BridgeService.K_TTS},
        {BridgeService.K_TTS_M_UTURN, BridgeService.K_TTS_SEL}, {BridgeService.K_TTS_M_ROUND, BridgeService.K_TTS_SEL},
        {BridgeService.K_TTS_M_SHARP, BridgeService.K_TTS_SEL}, {BridgeService.K_TTS_M_TURN, BridgeService.K_TTS_SEL},
        {BridgeService.K_TTS_M_SOFT, BridgeService.K_TTS_SEL}, {BridgeService.K_TTS_M_AHEAD, BridgeService.K_TTS_SEL},
        {BridgeService.K_TTS_M_FINISH, BridgeService.K_TTS_SEL}, {BridgeService.K_TTS_M_FAST, BridgeService.K_TTS_SEL},
        {BridgeService.K_TTS_M_FASTKMH, BridgeService.K_TTS_M_FAST},
        {BridgeService.K_TTS_ALERT, BridgeService.K_TTS_OVER},
        {BridgeService.K_TTS_CAM, BridgeService.K_TTS_OVER},
        {BridgeService.K_TTS_CAM_WIN, BridgeService.K_TTS_CAM},
        {BridgeService.K_TTS_CAM_W30, BridgeService.K_TTS_CAM},
        {BridgeService.K_TTS_CAM_W50, BridgeService.K_TTS_CAM},
        {BridgeService.K_TTS_CAM_W70, BridgeService.K_TTS_CAM},
        {BridgeService.K_TTS_CAM_REACH, BridgeService.K_TTS_CAM},
        {BridgeService.K_TTS_MARGIN, BridgeService.K_TTS_OVER},
        {BridgeService.K_TTS_OVER_GAP, BridgeService.K_TTS_OVER},
        {BridgeService.K_DIST_OFS, BridgeService.K_NEAR_ON},
        {BridgeService.K_NEAR_THR, BridgeService.K_NEAR_ON},
        {BridgeService.K_NEAR_ZERO_S, BridgeService.K_NEAR_ON},
        {BridgeService.K_NEAR_COEF, BridgeService.K_NEAR_ON},
        {BridgeService.K_X_NEAR1M, BridgeService.K_NEAR_ON},
        {BridgeService.K_X_SNAPDN, BridgeService.K_NEAR_ON},
        {BridgeService.K_X_SNAPMOVE, BridgeService.K_X_SNAPDN},
        {BridgeService.K_X_SNAPOFS, BridgeService.K_X_SNAPDN},
        {BridgeService.K_OVL_SIZE, BridgeService.K_OVERLAY},
        {BridgeService.K_OVL_ALPHA, BridgeService.K_OVERLAY},
        {BridgeService.K_OVL_SATS, BridgeService.K_OVERLAY},
        {BridgeService.K_OVL_COORD, BridgeService.K_OVERLAY},
        {BridgeService.K_OVL_SPD, BridgeService.K_OVERLAY},
    };

    /** Настройки схемы (ALL), которые прячутся, пока выключено «Показывать расширенные настройки». Зависимая от расширенной тоже расширенная. */
    public static final String[] ADV = {
        BridgeService.K_TTS_CAM_WIN, BridgeService.K_TTS_CAM_W30, BridgeService.K_TTS_CAM_W50, BridgeService.K_TTS_CAM_W70, BridgeService.K_TTS_CAM_REACH,
        BridgeService.K_NEAR_THR, BridgeService.K_NEAR_ZERO_S, BridgeService.K_NEAR_COEF,
        BridgeService.K_X_SNAPDN, BridgeService.K_X_SNAPMOVE, BridgeService.K_X_SNAPOFS, BridgeService.K_X_FASTSCAN,
    };
    public static boolean isAdv(String key) {
        for (String k : ADV) if (k.equals(key)) return true;
        return false;
    }

    /** Значение булевой настройки по ключу; null — неизвестно (нет данных). */
    public interface BoolVals { Boolean on(String key); }

    public static String parentOf(String key) {
        for (String[] d : DEPS) if (d[0].equals(key)) return d[1];
        return null;
    }

    /** Доступна ли настройка: все родители по цепочке включены. Неизвестное значение родителя не блокирует. */
    public static boolean enabled(String key, BoolVals v) {
        String p = parentOf(key);
        int guard = 0;
        while (p != null && guard++ < 10) {
            Boolean b = v.on(p);
            if (b != null && !b) return false;
            p = parentOf(p);
        }
        return true;
    }

    /** Значение родителя по умолчанию (для ГУ, пока в SharedPreferences ничего нет). */
    public static boolean boolDefault(String key) {
        for (Def d : ALL) if (d.key.equals(key)) return "1".equals(d.dflt);
        return false;
    }

    /**
     * Реестр настроек, которые удалённо НЕ управляются (осознанно). Вместе с {@link #ALL} это полный список ключей
     * SharedPreferences приложения: тест SettingsRegistryTest ломает сборку, если в коде появился ключ K_*,
     * которого нет ни там, ни там. Новая настройка ГУ → либо строка в ALL (бокс сам нарисует её и ГУ сам проверит),
     * либо строка здесь с причиной. См. docs/settings-registry.md.
     */
    public static final String[][] LOCAL = {
        // ключ, где живёт (GU/BOX/BOTH), почему не управляется с бокса
        {BridgeService.K_SRC, "GU", "критично: роль источника GPS, меняется только на ГУ"},
        {BridgeService.K_SINK, "BOX", "роль бокса, у бокса своя"},
        {BridgeService.K_PEER, "BOTH", "IP пира: локальная сеть, при ошибке связь пропадёт"},
        {BridgeService.K_SRC_MODE, "BOX", "режим подмены координат, настройка бокса"},
        {BridgeService.K_ARB_MODE, "BOX", "арбитр координат, настройка бокса"},
        {BridgeService.K_SMOOTH_LVL, "BOX", "плавное движение, настройка бокса"},
        {BridgeService.K_MOCK_STICKY, "BOX", "подмена координат, настройка бокса"},
        {BridgeService.K_SPD_CORR, "BOX", "поправка скорости на боксе"},
        {BridgeService.K_NAV_PROFILE, "BOX", "чтение навигатора, на боксе"},
        {BridgeService.K_SCREEN, "BOX", "CV по скриншоту, на боксе (нужен root)"},
        {BridgeService.K_SCAP, "BOTH", "диагностика, только при отладке"},
        {BridgeService.K_DEBUG, "BOTH", "отладка: на ходу блокируется, удалённо не включаем"},
        {BridgeService.K_DEBUG_UNTIL, "BOTH", "таймер автоотключения отладки"},
        {BridgeService.K_NMEA_DIRECT, "BOX", "прямая запись в @x7_gps без демона, настройка бокса, удалённо не меняем"},
        {BridgeService.K_NMEA_BRIDGE, "BOX", "экспериментальный мост NMEA на боксе (нужен root-демон), удалённо не включаем"},
        {BridgeService.K_LOC_OUT, "BOX", "источник координат для потребителей: mock или x7_gps, зависит от root-демона, удалённо не меняем"},
        {BridgeService.K_NMEA_SPD, "BOX", "какая скорость идёт в мост NMEA, зависит от root-демона, удалённо не меняем"},
        {BridgeService.K_CAN_ON_BOX, "BOX", "скорость машины при откате на бокс (настройка бокса, на экране обычных настроек бокса)"},
        {BridgeService.K_EXP_TRACE, "GU", "журнал реакции приборки (только отладка)"},
        {BridgeService.K_OVERLAY, "BOTH", "виджет: нужно системное разрешение на ГУ, не включить удалённо (кандидат на перенос в ALL)"},
        {BridgeService.K_OVL_X, "BOTH", "положение виджета (служебное)"},
        {BridgeService.K_OVL_Y, "BOTH", "положение виджета (служебное)"},
        {BridgeService.K_OVL_SIZE, "BOTH", "виджет, косметика (кандидат на перенос в ALL)"},
        {BridgeService.K_OVL_ALPHA, "BOTH", "виджет, косметика (кандидат на перенос в ALL)"},
        {BridgeService.K_OVL_SPD, "BOTH", "виджет, косметика (кандидат на перенос в ALL)"},
        {BridgeService.K_OVL_COORD, "BOTH", "виджет, косметика (кандидат на перенос в ALL)"},
        {BridgeService.K_OVL_SATS, "BOTH", "виджет, косметика (кандидат на перенос в ALL)"},
        {BridgeService.K_THEME, "BOTH", "тема интерфейса, у каждого устройства своя"},
        {BridgeService.K_ADV, "BOTH", "показывать расширенные настройки: вид экрана, у каждого устройства свой"},
        // служебное самого канала CFG1
        {RemoteCfg.K_REMOTE_ON, "GU", "сам переключатель «Управлять с бокса»"},
        {RemoteCfg.K_BOX_USE, "BOX", "служебное канала CFG1"},
        {RemoteCfg.K_REV, "GU", "служебное канала CFG1"},
        {RemoteCfg.K_SNAP, "BOX", "служебное канала CFG1"},
        {RemoteCfg.K_CACHE, "BOX", "служебное канала CFG1"},
        {RemoteCfg.K_QUEUE, "BOX", "служебное канала CFG1"},
        {RemoteCfg.K_QUEUE_TS, "BOX", "служебное канала CFG1"},
    };

    public static Def find(String key) {
        for (Def d : ALL) if (d.key.equals(key)) return d;
        return null;
    }

    /** null — значение допустимо, иначе причина отказа. */
    public static String validate(Def d, String v) {
        if (v == null) return "range";
        try {
            switch (d.type) {
                case B: return ("0".equals(v) || "1".equals(v)) ? null : "range";
                case E: for (String e : d.enums) if (e.equals(v)) return null; return "range";
                default:
                    int n = Integer.parseInt(v);
                    if (d.allowed != null) { for (int a : d.allowed) if (a == n) return null; return "range"; }
                    if (n < d.min || n > d.max || (n - d.min) % d.step != 0) return "range";
                    return null;
            }
        } catch (NumberFormatException e) { return "range"; }
    }

    public static String read(SharedPreferences p, Def d) {
        switch (d.type) {
            case B: return p.getBoolean(d.key, "1".equals(d.dflt)) ? "1" : "0";
            case E: return p.getString(d.key, d.dflt);
            default: return String.valueOf(p.getInt(d.key, Integer.parseInt(d.dflt)));
        }
    }

    public static void write(SharedPreferences.Editor e, Def d, String v) {
        switch (d.type) {
            case B: e.putBoolean(d.key, "1".equals(v)); break;
            case E: e.putString(d.key, v); break;
            default: e.putInt(d.key, Integer.parseInt(v));
        }
    }

    /** Снимок k=v;k=v по всем ключам схемы. */
    public static String snapshot(SharedPreferences p) {
        StringBuilder sb = new StringBuilder();
        for (Def d : ALL) { if (sb.length() > 0) sb.append(';'); sb.append(d.key).append('=').append(read(p, d)); }
        return sb.toString();
    }
}
