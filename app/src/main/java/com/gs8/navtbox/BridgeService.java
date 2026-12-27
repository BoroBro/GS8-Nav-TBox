package com.gs8.navtbox;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.GnssStatus;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.DhcpInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import java.util.ArrayList;
import java.util.List;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.Locale;

/**
 * Движок моста целиком: источник (ГУ), приёмник-арбитр (бокс), подмена локации.
 * Живёт в foreground-сервисе, поэтому не умирает вместе с активностью.
 */
public class BridgeService extends Service {
    private static final String TAG = "NavTBox.Svc";
    private static final String CH_ID = "navtbox_bridge";
    private static final int NOTIF_ID = 1;

    public static final int PORT_DATA  = 50505;   // ГУ -> бокс (координаты)
    public static final int PORT_HELLO = 50506;   // бокс -> ГУ (анонс, чтобы найти друг друга)
    public static final int PORT_NAV   = 50507;   // бокс -> ГУ (манёвры для HUD)
    public static final int PORT_DIAG  = 50508;   // диаг-журнал между боксом и ГУ
    public static final int PORT_FRAME = 50509;   // бокс -> ГУ: кадры экрана (диагностика скриншот-пути), TCP

    public static final String PREFS    = "navtbox";
    public static final String K_SRC    = "src_on";
    public static final String K_SINK   = "sink_on";
    public static final String K_PEER   = "peer_ip";
    public static final String K_SPD_CORR = "spd_corr_kmh";   // поправка скорости на боксе, км/ч
    public static final String K_NEAR_COEF = "near_coef_pct"; // коэффициент пройденного пути в ближнем режиме, %
    public static final String K_DIST_OFS = "hud_dist_ofs";   // поправка дистанции на HUD, м (например -30)
    public static final String K_SMOOTH_LVL = "smooth_lvl";  // 0 выкл, 1 мягкое, 2 среднее, 3 полное
    public static final String K_OVERLAY = "overlay_on";     // плавающая плашка поверх окон
    public static final String K_OVL_X   = "overlay_x";
    public static final String K_OVL_Y   = "overlay_y";
    public static final String K_NAV_PROFILE = "nav_profile";  // AUTO/YANDEX/GENERIC
    public static final String K_ARB_MODE = "arb_mode";        // HU/BEST
    public static final String K_SRC_MODE = "src_mode";        // AUTO / CAR (только ГУ) / BOX (только бокс)
    public static final String K_NEAR_ON  = "near_on";         // ближний режим: считать дистанцию до манёвра самим
    public static final String K_NEAR_THR = "near_thr_m";      // порог входа в ближний режим, м
    // Настройки ГУ: плавный отсчёт метров в ближнем режиме; скорость в навигаторе «как на приборке» (путь всегда по реальной скорости)
    public static final String K_X_NEAR1M = "x_near1m", K_X_ICMSPD = "x_icmspd";
    public static volatile boolean X_NEAR1M = false, X_ICMSPD = false;
    public static final String K_X_SNAPDN = "x_snapdn";   // опыт: в ближнем режиме подтягивать нашу дистанцию вниз к Yango
    public static volatile boolean X_SNAPDN = false;
    public static final String K_X_SNAPMOVE = "x_snapmove";   // опыт: подтяжка к Yango и на ходу с малым порогом (3 м), вместе с x_snapdn
    public static volatile boolean X_SNAPMOVE = false;
    public static final String K_X_SNAPOFS = "x_snapofs";   // опыт: при подтяжке сравниваем и берём Yango + «Поправка дистанции»
    public static volatile boolean X_SNAPOFS = false;
    public static final String K_X_FASTSCAN = "x_fastscan";   // опыт: чаще снимать экран Yango у манёвра
    public static volatile boolean X_FASTSCAN = false;
    /** Бокс: при откате на координаты бокса скорость остаётся с машины (CAN), mock держим (по умолчанию включено). */
    public static final String K_CAN_ON_BOX = "can_on_box";
    /** Бокс, экспериментально: слать фикс ГУ по UDP 127.0.0.1:50506 демону gpsbridge (мост в x7_gps). По умолчанию выключено. */
    public static final String K_NMEA_DIRECT = "nmea_direct";   // писать в @x7_gps напрямую, когда демона gpsbridge нет (по умолчанию вкл.)
    public static final String K_NMEA_BRIDGE = "nmea_bridge";
    public static volatile boolean NMEA_BRIDGE = false;
    /** Бокс: какая скорость идёт в NMEA моста: 0 как есть, 1 истинная CAN, 2 CAN по таблице приборки. По умолчанию 0. */
    public static final String K_NMEA_SPD = "nmea_spd";
    /** Бокс: куда отдавать координаты/скорость ГУ потребителям. 0 как раньше (mock по арбитру + мост по nmea_bridge), 1 только mock (мост молчит), 2 только x7_gps (mock и GMS-mock не подаём, мост включён). */
    public static final String K_ADV = "adv_on";   // «Показывать расширенные настройки»: прячет тонкие настройки, опыты, Watchdog и отладку; у каждого устройства своё
    public static final String K_LOC_OUT = "loc_out";
    public static final int LOC_AS_IS = 0, LOC_MOCK = 1, LOC_X7 = 2, LOC_BOX = 3;   // 3: нативный провайдер, мост молчит, HAL берёт свой GNSS бокса (без mock)
    public static volatile int LOC_OUT = LOC_AS_IS;
    /** Включён ли мост NMEA с учётом режима источника. */
    static boolean bridgeWanted(int locOut, boolean nmeaBridge) { return locOut == LOC_X7 || (locOut == LOC_AS_IS && nmeaBridge); }
    /** Разрешено ли подавать mock (платформенный и GMS) в этом режиме. */
    static boolean mockAllowed(int locOut) { return locOut != LOC_X7 && locOut != LOC_BOX; }

    // --- Диагностика (только чтение): кто сейчас источник фиксов gps-провайдера бокса
    public static final int SRC_NONE = 0, SRC_MOCK = 1, SRC_BRIDGE = 2, SRC_OTHER = 3;
    public static volatile int GPS_SRC = SRC_NONE;
    public static volatile long GPS_FIX_MOCK = 0, GPS_FIX_BRIDGE = 0, GPS_FIX_OTHER = 0, GPS_SRC_RT = 0;
    public static volatile String GPS_SRC_NOTE = "фиксов gps-провайдера не было";
    /** Классификация фикса gps-провайдера: mock, наш мост (пришёл вскоре после отправки и рядом с ней) или другой (родной приёмник бокса / кто-то ещё в @x7_gps). */
    static int classifyFix(boolean isMock, long sinceBridgeSendMs, double distToSentM) {
        if (isMock) return SRC_MOCK;
        if (sinceBridgeSendMs >= 0 && sinceBridgeSendMs <= 3000 && distToSentM <= 30) return SRC_BRIDGE;
        return SRC_OTHER;
    }
    static String srcLabel(int src) {
        switch (src) { case SRC_MOCK: return "mock"; case SRC_BRIDGE: return "мост ГУ→x7_gps"; case SRC_OTHER: return "родной GNSS бокса/другой"; default: return "нет"; }
    }
    private void noteGpsFix(Location loc) {
        long now = SystemClock.elapsedRealtime();
        boolean mk = Build.VERSION.SDK_INT >= 31 ? loc.isMock() : loc.isFromMockProvider();
        long since = NmeaBridge.lastSentRt > 0 ? now - NmeaBridge.lastSentRt : -1;
        double d = NmeaBridge.lastSentRt > 0 ? distMeters(loc.getLatitude(), loc.getLongitude(), NmeaBridge.lastLat, NmeaBridge.lastLon) : 1e9;
        int src = classifyFix(mk, since, d);
        if (src == SRC_MOCK) GPS_FIX_MOCK++; else if (src == SRC_BRIDGE) GPS_FIX_BRIDGE++; else GPS_FIX_OTHER++;
        GPS_SRC_RT = now;
        if (src != GPS_SRC) {
            GPS_SRC = src;
            jr("gps-провайдер: источник фиксов -> " + srcLabel(src) + " (мост: " + NmeaBridge.state + ")");
        }
        GPS_SRC_NOTE = srcLabel(src) + String.format(Locale.US, " · фиксов: mock %d, мост %d, другой %d", GPS_FIX_MOCK, GPS_FIX_BRIDGE, GPS_FIX_OTHER);
    }
    /** Подпись источника для виджета: что реально лежит в координатах. */
    static String widgetSource(boolean mockActive, int locOut, boolean bridgeSending) {
        if (mockActive) return "МАШИНА";
        if (bridgeSending) return "ГУ·x7";
        return "БОКС";
    }
    public static volatile int NMEA_SPD = 0;
    private final NmeaBridge mNmea = new NmeaBridge();
    public static volatile boolean CAN_ON_BOX = true;
    private long mHookCfgRt = 0;
    private float mLastGoodBrg = -1f; private long mLastGoodBrgRt = 0;
    /** Сообщить хуку в Yango, что скрывать настоящий GNSS не нужно (опыт убран; сбрасывает старое значение в хуке). Раз в 10 с. */
    private void sendHookCfg(boolean force) {
        try {
            long now = SystemClock.elapsedRealtime();
            if (!force && now - mHookCfgRt < 10000) return;
            mHookCfgRt = now;
            Intent i = new Intent("com.gs8.navtbox.HOOK_CFG");
            i.setPackage("com.yango.maps.android");
            i.putExtra("gnss", false);
            sendBroadcast(i);
        } catch (Throwable ignore) {}
    }
    private volatile boolean mBoxFeed = false;      // ГУ плох, mock остаётся, подаём координаты бокса + скорость CAN
    private static final java.util.ArrayDeque<String> JOURNAL = new java.util.ArrayDeque<>();
    static synchronized void jr(String msg) {
        JOURNAL.addLast(new java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(new java.util.Date()) + " " + msg);
        while (JOURNAL.size() > 40) JOURNAL.removeFirst();
    }
    public static synchronized String journal() {
        StringBuilder b = new StringBuilder();
        for (String l : JOURNAL) b.append(l).append('\n');
        return b.length() == 0 ? "(пусто)\n" : b.toString();
    }
    private long staleMs()   { return STALE_MS; }
    private float accMax()   { return ACC_MAX; }
    private int minSats()    { return MIN_SATS; }
    private int downStreak() { return DOWN_STREAK; }
    private long extraMaxMs(){ return EXTRA_MAX_MS; }

    public static final String K_MOCK_STICKY = "mock_sticky";  // не снимать mock при потере/ухудшении фида ГУ
    public static final String K_DEBUG = "debug_on";           // режим отладки (логи, кадры, диаг-канал); по умолчанию выкл
    public static final String K_DEBUG_UNTIL = "debug_until";  // wall-clock мс автоотключения отладки (0 = до ручного выключения)
    public static final String K_THEME = "ui_theme";           // AUTO / LIGHT / DARK
    public static final String K_OVL_SIZE = "ovl_size";        // 0 минимум, 1 малый, 2 средний, 3 крупный
    public static final String K_OVL_ALPHA = "ovl_alpha";      // прозрачность виджета, 30..100 %
    public static final String K_OVL_COORD = "ovl_coord";      // показывать координаты в виджете
    public static final String K_OVL_SATS = "ovl_sats";        // показывать спутники в виджете
    public static volatile boolean DEBUG_ON = false;
    public static final String K_HUD     = "hud_out";          // вывод манёвров на HUD (ГУ)
    public static final String K_TTS     = "tts_on";           // озвучка манёвров (сторона ГУ)
    public static final String K_TTS_LEAD = "tts_lead_m";      // за сколько метров до манёвра говорить
    // Озвучка лимита скорости (3.44): сам лимит, превышение, допуск в км/ч, пауза между повторами
    public static final String K_TTS_LIM = "tts_lim_on", K_TTS_OVER = "tts_over_on", K_TTS_MARGIN = "tts_over_margin", K_TTS_OVER_GAP = "tts_over_gap_s";
    public static volatile boolean TTS_LIM = false, TTS_OVER = false;
    public static volatile int TTS_MARGIN = 0, TTS_OVER_GAP = 20;
    public static final String K_TTS_CAM = "tts_cam_only", K_TTS_CAM_WIN = "tts_cam_win";
    public static final String K_TTS_CAM_W30 = "tts_cam_w30", K_TTS_CAM_W50 = "tts_cam_w50", K_TTS_CAM_W70 = "tts_cam_w70", K_TTS_CAM_REACH = "tts_cam_reach_s";
    public static volatile boolean TTS_CAM = false;
    public static volatile int TTS_CAM_WIN = 500;
    public static volatile int BNAV_CAM = -1;          // дистанция до камеры из карточки Yango (бокс прислал в NV1), м; -1 — карточки нет
    public static volatile long BNAV_CAM_MS = 0;
    public static volatile int BNAV_LIM = 0;           // лимит скорости с экрана Yango (бокс прислал в NV1), км/ч; 0 — нет
    public static volatile long BNAV_LIM_MS = 0;
    /** Скорость для виджета, км/ч: по настройке «истинная / как на приборке»; без данных CAN — прежняя (fallbackMs, м/с); <0 — нет данных. */
    public static float widgetSpeedKmh(boolean guSide, float fallbackMs) {
        long now = SystemClock.elapsedRealtime();
        float t = -1f;
        if (guSide && CanBridge.speedKmh >= 0 && now - CanBridge.speedMs < 3000) t = CanBridge.speedKmh;
        else if (!guSide && CAR_TRUE_KMH >= 0 && CAR_TRUE_MS != 0 && now - CAR_TRUE_MS < 3000) t = CAR_TRUE_KMH;
        if (t < 0) return fallbackMs >= 0 ? fallbackMs * 3.6f : -1f;
        return "CLUSTER".equals(OVL_SPD) ? (float) Math.floor(CanBridge.clusterKmh(t)) : t;
    }

    /** Дистанция до камеры по карточке уведомления Yango на этом устройстве (бокс), м; -1 — нет. */
    public static int camDistLocal() {
        NavParsers.NavManeuver nt = NavNotificationListener.last;
        if (nt != null && NavNotificationListener.lastMs != 0 && System.currentTimeMillis() - NavNotificationListener.lastMs < 4000
                && nt.maneuverText != null && nt.maneuverText.toLowerCase(Locale.ROOT).contains("камер")) return nt.distMeters;
        return -1;
    }

    /** Строка для виджета: что поймали с Yango (лимит, камера) и какой порог превышения. Пусто, если озвучка лимита не нужна. */
    public static String limDiag(boolean guSide) {
        if (!limitWanted()) return "";
        long now = SystemClock.elapsedRealtime();
        int lim, cam; long ageS = -1;
        if (guSide) {
            boolean fl = BNAV_LIM_MS != 0 && now - BNAV_LIM_MS < 8000;
            lim = fl ? BNAV_LIM : 0; if (BNAV_LIM_MS != 0) ageS = (now - BNAV_LIM_MS) / 1000;
            cam = (BNAV_CAM_MS != 0 && now - BNAV_CAM_MS < 4000) ? BNAV_CAM : -1;
        } else {
            lim = ScreenNavReader.limitKmh(); cam = camDistLocal();
            if (ScreenNavReader.lastLimitMs != 0) ageS = (System.currentTimeMillis() - ScreenNavReader.lastLimitMs) / 1000;
        }
        String l = lim > 0 ? "лимит " + lim + (TTS_OVER ? " (порог " + (lim + TTS_MARGIN) + ")" : "") : "лимита нет" + (ageS >= 0 ? " (" + ageS + " с)" : "");
        String c = cam >= 0 ? "камера " + cam + " м" : "камеры нет";
        return l + " · " + c;
    }

    /** Нужно ли читать знак лимита с экрана Yango: локально включена озвучка лимита/превышения, либо с бокса так настроен ГУ. */
    public static boolean limitWanted() {
        if (TTS_LIM || TTS_OVER) return true;
        return "1".equals(RemoteCfg.boxValue(K_TTS_LIM)) || "1".equals(RemoteCfg.boxValue(K_TTS_OVER));
    }
    // Какие манёвры озвучивать (3.48): «только выбранные» и типы
    public static final String K_TTS_SEL = "tts_sel";
    public static final String K_TTS_M_UTURN = "tts_m_uturn", K_TTS_M_ROUND = "tts_m_round", K_TTS_M_SHARP = "tts_m_sharp", K_TTS_M_TURN = "tts_m_turn",
            K_TTS_M_SOFT = "tts_m_soft", K_TTS_M_AHEAD = "tts_m_ahead", K_TTS_M_FINISH = "tts_m_finish", K_TTS_M_FAST = "tts_m_fast", K_TTS_M_FASTKMH = "tts_m_fast_kmh";
    /** Текущая скорость, км/ч (истинная CAN, иначе скорость из пакета бокса); <0 — нет данных. */
    public static float currentKmh() {
        long now = SystemClock.elapsedRealtime();
        if (CanBridge.speedKmh >= 0 && now - CanBridge.speedMs < 3000) return CanBridge.speedKmh;
        if (BNAV_SPD >= 0f && BNAV_MS != 0 && now - BNAV_MS < 4000) return BNAV_SPD * 3.6f;
        return -1f;
    }
    public static final String K_TTS_VOL = "tts_vol";          // громкость озвучки, % (мягкая, поверх громкости канала)
    public static final String K_TTS_ALERT = "tts_alert";      // стиль предупреждения о превышении: WORD / CHIME / CHIME_ONLY / SHORT
    public static final String K_OVL_SPD = "ovl_spd";          // какая скорость в виджете: TRUE (истинная с машины) / CLUSTER (как на приборке)
    public static volatile String OVL_SPD = "TRUE";
    public static volatile float CAR_TRUE_KMH = -1f;   // истинная скорость с CAN из пакета ГУ (поле 12), -1 нет
    public static volatile long  CAR_TRUE_MS = 0;
    public static final String K_TTS_CH  = "tts_channel";      // канал озвучки: MEDIA / NAV / ACC
    public static final String K_NEAR_ZERO_S = "near_zero_hold_s"; // сколько держать «0 м» после манёвра, сек
    public static final String K_FINISH_HOLD_S = "finish_hold_s"; // удержание финиша на HUD, сек
    public static final String K_EXP_TRACE = "exp_trace";      // опыт F: журнал кадров ICM (только чтение)
    public static final String K_SCAP    = "scap_on";          // сбор кадров экрана (бокс), диагностика
    public static final String K_SCREEN  = "screen_cv_on";     // манёвры по скриншоту (CV), бокс
    public static final String K_SPEED_SOURCE = "speed_source"; // GPS / AUTO_CAN — источник скорости (ГУ)

    // пороги арбитра
    private static final long  STALE_MS    = 3000;
    private static final float ACC_MAX     = 25f;
    private static final int   MIN_SATS    = 4;
    private static final long  EVAL_MS     = 1000;
    private static final long  NAV_TICK_MS  = 200;   // период отрисовки HUD (экстраполяция) + досылки CAN-скорости
    private static final int   UP_STREAK   = 2;
    private static final int   DOWN_STREAK = 3;
    private static final long  EXTRA_MS     = 200;   // шаг подстановки (5 Гц)
    private static final long  EXTRA_MAX_MS = 1200;  // дальше не достраиваем
    private static final double EXTRA_GAIN  = 0.75;  // демпфирование прогноза
    private static final float  TURN_MAX    = 30f;   // град/с, ограничение угловой скорости
    private static final long  FIX_STALE_MS = 15000; // был фикс и пропал дольше -> пнуть GNSS
    private static final long  WATCH_MS     = 4000;  // период watchdog
    private static final long  STATUS_DEAD_MS = 20000; // GnssStatus не приходил -> HAL завис
    private static final long  KICK_GAP_MS  = 90000; // не пинать GNSS чаще
    private static final long  COLD_KICK_MS  = 300000; // холодный старт без фикса: после одного форса ждём 5 мин, потом кик редко
    private static final long  COLD_FORCE_MS = 20000;  // через столько после старта GNSS один раз просим время и XTRA (без переподписки)
    private static final long  HEAL_MS       = 10000; // нет пакетов дольше -> пересоздать приёмник
    private static final long  REBIND_GAP_MS = 8000;  // не пересоздавать приёмник чаще
    private static final float STOP_DIST_M  = 2.0f;  // смещение между фиксами меньше -> стоим
    private static final int   SAT_MARGIN   = 3;     // BEST: на сколько у бокса должно быть больше

    // состояние для UI
    public static volatile boolean RUNNING = false;
    /** v3.21: экран NavTBox открыт на ГУ — держим свой GNSS (статус и скорость) даже при всех выключенных переключателях. */
    public static volatile boolean UI_KEEP = false;
    public static volatile boolean SRC_ON = false, SINK_ON = false;
    public static final String ACT_HOOK_ALIVE = "com.gs8.navtbox.HOOK_ALIVE";
    public static volatile long HOOK_SEEN_MS = 0;   // когда в последний раз хук внутри Yango подал признак жизни
    private final BroadcastReceiver mHookRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { HOOK_SEEN_MS = System.currentTimeMillis(); sendHookCfg(false); }
    };
    public static volatile boolean MOCK_ACTIVE = false, MOCK_DENIED = false;
    public static volatile String  MOCK_ERR = "", REASON = "—", PEER = "";
    public static volatile int     SRC_SENT = 0, SINK_RECV = 0;
    public static volatile int     HB_SENT = 0;        // служебные пакеты GS1 (heartbeat ГУ), уходят и без фикса
    public static volatile int     SINK_REBINDS = 0;  // пересозданий приёмника (самолечение)
    public static volatile int     CAR_SATS = -1, CAR_VIEW = -1, OWN_VIEW = 0, OWN_USED = 0;
    public static volatile float   CAR_ACC = -1f, OWN_CN0 = 0f;
    public static volatile boolean HYBRID_SPD = false; // AUTO: ГУ потерял GPS, координаты свои (бокс), скорость остаётся с CAN машины
    private volatile long  mCanSpdRtMs = 0;            // когда последний раз пришла скорость от CAN (флаг пакета GB2)
    private volatile float mCanSpdMs = -1f;
    public static volatile float   CAR_SPD = -1f;   // скорость из пакета ГУ, м/с
    public static volatile float   RAW_SPD = -1f;   // сырая скорость из пакета ГУ (до модели), м/с
    public static volatile double  CAR_LAT = 0, CAR_LON = 0;
    public static volatile long    LAST_PKT_MS = 0;
    public static volatile int     SPD_CORR_KMH = 0;   // км/ч, прибавляется к скорости от ГУ (виджет и Yango), только при движении
    public static volatile int     NEAR_COEF_PCT = 0;  // % к пройденному пути ближнего режима (напр. -6: приборка завышает скорость)
    public static volatile boolean NEAR_ON = true;     // false: HUD показывает дистанцию Yango как есть
    public static volatile int     NEAR_THR_M = 200;   // порог входа в ближний режим, м (50–350, шаг 50)
    public static volatile int     HUD_DIST_OFS = 0;   // м; прибавляется к дистанции при входе в ближний режим (<=200 м до манёвра)
    public static volatile boolean SMOOTH = true;      // экстраполяция между фиксами
    public static volatile int     SMOOTH_LVL = 2;     // уровень сглаживания 0..3
    public static volatile int     INJECTED = 0;        // сколько подстановок сделано
    public static volatile String  LAST_FIX = "";
    public static volatile int     GNSS_KICKS = 0;     // сколько раз watchdog перезапускал GNSS
    // ---- состояние Watchdog/GNSS для экрана (v3.6) ----
    public static volatile long    OWN_STATUS_RT = 0;  // когда последний раз пришёл GnssStatus (elapsedRealtime)
    public static volatile long    OWN_FIX_RT = 0;     // когда последний раз был свой фикс (elapsedRealtime), 0 = не было
    public static volatile long    WD_KICK_RT = 0;     // время последнего перезапуска GNSS
    public static volatile String  WD_ACTION = "ещё не срабатывал"; // что сделал watchdog в последний раз и почему
    public static volatile String  WD_EXTRA = "—";     // итог команд force_time/xtra
    public static volatile boolean GPS_PROV_ON = true; // GPS-провайдер включён в системе
    public static volatile long    REASON_AT = 0;      // когда сменилась причина переключения (wall clock)
    // состояние GNSS ГУ, пришедшее на бокс служебным пакетом GS1 (приходит и когда у ГУ нет фикса)
    public static volatile long    GU_ST_RT = 0;       // когда пришёл последний GS1 (elapsedRealtime)
    public static volatile int     GU_USED = -1, GU_VIEW = -1, GU_KICKS = 0;
    public static volatile int     GU_FIX_AGE_S = -1;  // сколько секунд у ГУ нет фикса (-1: фикса не было)
    public static volatile boolean GU_PROV_ON = true;
    public static volatile int     PKT_LOSS = 0;       // оценка потерянных пакетов (по seq)
    public static volatile String  SRC_MODE = "AUTO";  // источник координат и скорости на боксе: AUTO / CAR / BOX
    public static volatile String  ARB_MODE = "HU";    // режим арбитра
    public static volatile boolean MOCK_STICKY = false; // по умолчанию mock снимается при потере фида ГУ -> откат на GPS бокса (Google fused теперь тоже получает mock, прежняя причина «держать» не актуальна)
    public static volatile boolean HUD_OUT = false;    // рисуем манёвры на HUD (сторона ГУ)
    public static volatile boolean TTS_ON = false;     // озвучивать манёвры (сторона ГУ)
    public static volatile int     NEAR_ZERO_S = 5;    // держать «0 м» после манёвра столько секунд, затем HUD гасим до нового манёвра
    public static volatile int     FINISH_HOLD_S = 7;  // держать «финиш» на HUD столько секунд
    public static volatile int     BNAV_TX = 0, BNAV_RX_CNT = 0;   // счётчики манёвров моста
    public static volatile int     BNAV_TBT = 0, BNAV_DIST = -1, BNAV_DEST = -1;
    public static volatile float   BNAV_SPD = 0f;     // скорость из пакета (экстраполяция)
    public static volatile BridgeService INSTANCE;    // для событийного пуша манёвра из хоста
    public static volatile String  SPEED_SOURCE = "GPS"; // GPS / AUTO_CAN
    public static final CanBridge CAN = new CanBridge(); // мост к штатному CAN (сторона ГУ)
    public static volatile long    BNAV_MS = 0;        // когда ГУ принял манёвр (elapsedRealtime)
    public static volatile String  HU_ADDR = "";       // адрес ГУ (для unicast манёвров)
    public static volatile long    DIAG_RX_MS = 0;
    public static volatile int     DIAG_RX_CNT = 0;
    public static volatile String  DIAG_FILE = "";     // куда записан принятый журнал
    public static volatile boolean SCAP_ON = false;    // сбор кадров экрана (бокс)
    public static volatile boolean SCREEN_ON = false;  // манёвры по скриншоту (CV), бокс
    public static volatile int     FRAMES_SENT = 0;    // кадров отправлено (бокс)
    public static volatile int     FRAMES_RECV = 0;    // кадров принято (ГУ)
    public static volatile String  SCAP_ERR = "";      // последняя ошибка кадрового канала
    public static volatile String  FRAMES_DIR = "";    // куда ГУ пишет кадры

    // действующий фикс на GPS_PROVIDER — то, что реально видят приложения бокса
    // (в режиме МАШИНА это подставленные данные ГУ, в режиме БОКС — свой приёмник)
    public static volatile double  EFF_LAT = 0, EFF_LON = 0;
    public static volatile float   EFF_ACC = -1f, EFF_SPD = -1f;

    public static volatile boolean OVERLAY_ON = false;

    // ---- манёвры из HUR (NAVIGATION_UPDATE) ----
    public static final String ACT_NAV = "com.andrerinas.headunitrevived.NAVIGATION_UPDATE";
    public static volatile int    NAV_DIST = -1, NAV_TIME = -1, NAV_EVENT = -1;
    public static volatile int    NAV_SIDE = -1, NAV_NUM = -1, NAV_ANGLE = -1;
    public static volatile int    NAV_TOTAL_DIST = -1;
    public static volatile long   NAV_TOTAL_TIME = -1;
    public static volatile String NAV_ROAD = "", NAV_CUR_ROAD = "", NAV_ACTION = "", NAV_ETA = "";
    public static volatile long   NAV_RX_MS = 0;
    public static volatile int    NAV_COUNT = 0;

    private LocationManager mLm;
    private SharedPreferences mPrefs;
    private OverlayWidget mOverlay;
    private PowerManager.WakeLock mWake;
    private WifiManager.MulticastLock mMcLock;

    private boolean mGnssOn = false, mProviderAdded = false;
    private volatile boolean mSinkRun = false, mHelloRun = false;
    private Thread mSinkThread, mHelloRxThread, mHelloTxThread;
    private DatagramSocket mSinkSock, mHelloSock;
    private Location mCarLoc;
    private long mCarLocRtMs = 0;
    private float mTurnRate = 0f;   // град/с, оценка по двум последним фиксам
    private int mUpCnt = 0, mDownCnt = 0;
    private long mLastSendMs = 0;
    private int mWatchTick = 0;
    private long mGnssStartRt = 0; private boolean mColdFirstStatusLogged, mColdFirstFixLogged;
    private volatile long mLastOwnFixRtMs = 0;  // когда свой приёмник последний раз дал фикс
    private long mLastKickRtMs = 0;
    private float mOwnAcc = -1f;                 // точность своего фикса
    private int mSeqOut = 0;                     // счётчик исходящих пакетов
    private int mSeqIn = -1;                     // последний принятый seq
    private boolean mWatchOn = false;
    private long mLastRebindRt = 0;  // когда последний раз пересоздавали приёмник
    private float mLastGoodSpd = -1f; private long mLastGoodSpdRt = 0;  // последняя достоверная скорость
    private float mSpdEma = -1f;      // сглаживание скорости
    private final List<String> mAddedProv = new ArrayList<>();
    private boolean mNavTickOn = false, mNavRxOn = false;
    private boolean mDiagOn = false; private Thread mDiagRxThread; private DatagramSocket mDiagRxSock;
    private int mDiagTickN = 0;
    private Thread mNavRxThread; private DatagramSocket mNavRxSock;
    private volatile java.net.InetAddress mHuAddr;   // адрес ГУ, узнаём из входящих GPS-пакетов
    private volatile boolean mFrameOn = false;
    private Thread mFrameThread;
    private java.net.ServerSocket mFrameSrv;
    private java.util.concurrent.ExecutorService mFrameTx;
    private HudOut mHudOut;
    private volatile Location mLastSrcLoc;   // последний фикс источника (ГУ), для частой пересылки CAN-скорости
    private TtsAnnouncer mTts;
    private long mFinishLatchUntil = 0;
    private int  mLastTbt = 0, mLastDist = -1, mLastDest = -1;
    private StockNavGuard mStockGuard;
    private Handler mH;
    private HandlerThread mHt;

    /** Манёвры от HUR: поток пошаговой навигации из Android Auto. */
    private final BroadcastReceiver mNavRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (i == null) return;
            try {
                NAV_DIST       = i.getIntExtra("distance_meters", -1);
                NAV_TIME       = i.getIntExtra("time_seconds", -1);
                NAV_EVENT      = i.getIntExtra("next_event_type", -1);
                NAV_SIDE       = i.getIntExtra("turn_side", -1);
                NAV_NUM        = i.getIntExtra("turn_number", -1);
                NAV_ANGLE      = i.getIntExtra("turn_angle", -1);
                NAV_TOTAL_DIST = i.getIntExtra("total_distance_meters", -1);
                NAV_TOTAL_TIME = i.getLongExtra("total_time_seconds", -1);
                NAV_ROAD       = str(i.getStringExtra("road"));
                NAV_CUR_ROAD   = str(i.getStringExtra("current_road"));
                NAV_ACTION     = str(i.getStringExtra("action_text"));
                NAV_ETA        = str(i.getStringExtra("estimated_arrival"));
                NAV_RX_MS      = SystemClock.elapsedRealtime();
                NAV_COUNT++;
                Log.i(TAG, "NAV: dist=" + NAV_DIST + " ev=" + NAV_EVENT + " side=" + NAV_SIDE
                        + " ang=" + NAV_ANGLE + " road=" + NAV_ROAD + " act=" + NAV_ACTION);
            } catch (Exception e) { Log.w(TAG, "nav rx: " + e); }
        }
    };

    private static String str(String v) { return v == null ? "" : v; }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        INSTANCE = this;
        mLm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        mPrefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        mHt = new HandlerThread("navtbox-engine"); mHt.start();
        mH = new Handler(mHt.getLooper());
        createChannel();
        try {
            IntentFilter navF = new IntentFilter(ACT_NAV);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // HUR broadcasts come from another app, so this receiver must be exported
                // on Android 13+ or registerReceiver() throws SecurityException.
                registerReceiver(mNavRx, navF, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(mNavRx, navF);
            }
        } catch (Exception e) { Log.w(TAG, "reg nav: " + e); }
        try {
            IntentFilter hf = new IntentFilter(ACT_HOOK_ALIVE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) registerReceiver(mHookRx, hf, Context.RECEIVER_EXPORTED);
            else registerReceiver(mHookRx, hf);
        } catch (Exception e) { Log.w(TAG, "reg hook: " + e); }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        try { startForeground(NOTIF_ID, buildNotif()); } catch (Exception e) { Log.w(TAG, "fg: " + e); }
        loadPrefs();
        RUNNING = true;
        apply();
        return START_STICKY;
    }

    /** Прочитать настройки из prefs в статические поля (при старте и при удалённой правке с бокса). */
    private void loadPrefs() {
        SRC_ON      = mPrefs.getBoolean(K_SRC, false);
        SINK_ON     = mPrefs.getBoolean(K_SINK, false);
        // Защита по роли железа: источник GPS — только на ГУ, приёмник/арбитр — только на боксе.
        // Действует независимо от UI/настроек (в т.ч. старый APK, ручное переключение вкладки не того устройства).
        final boolean isGu = HudOut.hasMeter(this);
        if (!isGu && SRC_ON)  { SRC_ON  = false; mPrefs.edit().putBoolean(K_SRC, false).apply(); Log.w(TAG, "SRC_ON forced off: this is BOX, not GU"); }
        if (isGu  && SINK_ON) { SINK_ON = false; mPrefs.edit().putBoolean(K_SINK, false).apply(); Log.w(TAG, "SINK_ON forced off: this is GU, not BOX"); }
        PEER        = mPrefs.getString(K_PEER, "");
        autoDetectPeerFromGateway(); // на ГУ сразу подставляем реальный IP бокса (он же gateway), без ручного ввода
        DEBUG_ON      = mPrefs.getBoolean(K_DEBUG, false);
        // все эмуляции и экспериментальное работают только при включённой отладке; иначе принудительно выключены
        if (!DEBUG_ON) mPrefs.edit().putBoolean(K_SCAP, false).putBoolean(K_EXP_TRACE, false).apply();
        HUD_DIST_OFS = mPrefs.getInt(K_DIST_OFS, 0);
        SPD_CORR_KMH = mPrefs.getInt(K_SPD_CORR, 0);
        NEAR_COEF_PCT = mPrefs.getInt(K_NEAR_COEF, 0);
        NEAR_ON = mPrefs.getBoolean(K_NEAR_ON, true);
        NEAR_THR_M = Math.max(50, Math.min(350, mPrefs.getInt(K_NEAR_THR, 200)));
        SMOOTH_LVL  = mPrefs.getInt(K_SMOOTH_LVL, 2);
        SMOOTH      = SMOOTH_LVL > 0;
        OVERLAY_ON  = mPrefs.getBoolean(K_OVERLAY, false);
        ARB_MODE    = mPrefs.getString(K_ARB_MODE, "HU");
        SRC_MODE    = mPrefs.getString(K_SRC_MODE, "AUTO");
        MOCK_STICKY = mPrefs.getBoolean(K_MOCK_STICKY, false);
        CAN_ON_BOX = mPrefs.getBoolean(K_CAN_ON_BOX, true);
        NMEA_BRIDGE = mPrefs.getBoolean(K_NMEA_BRIDGE, false);
        NmeaBridge.DIRECT = mPrefs.getBoolean(K_NMEA_DIRECT, true);
        NMEA_SPD = Math.max(0, Math.min(2, mPrefs.getInt(K_NMEA_SPD, 0)));
        LOC_OUT = Math.max(0, Math.min(3, mPrefs.getInt(K_LOC_OUT, LOC_AS_IS)));
        X_NEAR1M = mPrefs.getBoolean(K_X_NEAR1M, false); X_ICMSPD = mPrefs.getBoolean(K_X_ICMSPD, false);
        X_SNAPDN = mPrefs.getBoolean(K_X_SNAPDN, false); X_SNAPMOVE = mPrefs.getBoolean(K_X_SNAPMOVE, false); X_SNAPOFS = mPrefs.getBoolean(K_X_SNAPOFS, false);
        X_FASTSCAN = mPrefs.getBoolean(K_X_FASTSCAN, false);
        sendHookCfg(true);
        TTS_ON        = mPrefs.getBoolean(K_TTS, false);
        String ch = mPrefs.getString(K_TTS_CH, "GIS");
        TtsAnnouncer.channel = ("MEDIA".equals(ch) || "GIS11".equals(ch)) ? ch : "GIS";   // старые NAV/ACC из v3.5 -> GIS
        TTS_LIM = mPrefs.getBoolean(K_TTS_LIM, false); TTS_OVER = mPrefs.getBoolean(K_TTS_OVER, false);
        TtsAnnouncer.selOnly = mPrefs.getBoolean(K_TTS_SEL, true);
        int mm = 0;
        if (mPrefs.getBoolean(K_TTS_M_UTURN, true)) mm |= TtsAnnouncer.M_UTURN;
        if (mPrefs.getBoolean(K_TTS_M_ROUND, true)) mm |= TtsAnnouncer.M_ROUND;
        if (mPrefs.getBoolean(K_TTS_M_SHARP, true)) mm |= TtsAnnouncer.M_SHARP;
        if (mPrefs.getBoolean(K_TTS_M_TURN, false)) mm |= TtsAnnouncer.M_TURN;
        if (mPrefs.getBoolean(K_TTS_M_SOFT, false)) mm |= TtsAnnouncer.M_SOFT;
        if (mPrefs.getBoolean(K_TTS_M_AHEAD, false)) mm |= TtsAnnouncer.M_AHEAD;
        if (mPrefs.getBoolean(K_TTS_M_FINISH, true)) mm |= TtsAnnouncer.M_FINISH;
        TtsAnnouncer.maneuverMask = mm;
        TtsAnnouncer.fastOn = mPrefs.getBoolean(K_TTS_M_FAST, true);
        TtsAnnouncer.fastKmh = Math.max(30, Math.min(130, mPrefs.getInt(K_TTS_M_FASTKMH, 60)));
        OVL_SPD = "CLUSTER".equals(mPrefs.getString(K_OVL_SPD, "TRUE")) ? "CLUSTER" : "TRUE";
        TtsAnnouncer.volume = Math.max(10, Math.min(100, mPrefs.getInt(K_TTS_VOL, 100)));
        String al = mPrefs.getString(K_TTS_ALERT, "WORD");
        TtsAnnouncer.alertStyle = ("CHIME".equals(al) || "CHIME_ONLY".equals(al) || "SHORT".equals(al)) ? al : "WORD";
        TTS_CAM = mPrefs.getBoolean(K_TTS_CAM, false);
        TTS_CAM_WIN = mPrefs.getInt(K_TTS_CAM_WIN, 500);
        TtsAnnouncer.camW30 = Math.max(50, Math.min(500, mPrefs.getInt(K_TTS_CAM_W30, 120)));
        TtsAnnouncer.camW50 = Math.max(50, Math.min(500, mPrefs.getInt(K_TTS_CAM_W50, 200)));
        TtsAnnouncer.camW70 = Math.max(50, Math.min(800, mPrefs.getInt(K_TTS_CAM_W70, 300)));
        TtsAnnouncer.camReachS = Math.max(0, Math.min(15, mPrefs.getInt(K_TTS_CAM_REACH, 5)));
        TTS_MARGIN = Math.max(0, Math.min(30, mPrefs.getInt(K_TTS_MARGIN, 0)));
        TTS_OVER_GAP = Math.max(5, Math.min(60, mPrefs.getInt(K_TTS_OVER_GAP, 20)));
        TtsAnnouncer.leadM = Math.max(80, Math.min(1000, mPrefs.getInt(K_TTS_LEAD, 300)));
        FINISH_HOLD_S = mPrefs.getInt(K_FINISH_HOLD_S, 7);
        NEAR_ZERO_S = Math.max(1, Math.min(15, mPrefs.getInt(K_NEAR_ZERO_S, 5)));
        Dbg.enabled   = DEBUG_ON;
        SCAP_ON       = DEBUG_ON && mPrefs.getBoolean(K_SCAP, false);
        HudOut.EXP_TRACE   = DEBUG_ON && mPrefs.getBoolean(K_EXP_TRACE, false);
        SCREEN_ON     = mPrefs.getBoolean(K_SCREEN, false);
        SPEED_SOURCE  = mPrefs.getString(K_SPEED_SOURCE, "GPS");
    }

    /** Применить настройки, изменённые каналом CFG1, без перезапуска сервиса. */
    void reloadFromRemote() {
        mH.post(new Runnable() { public void run() { loadPrefs(); apply(); } });
    }

    private void apply() {
        final boolean gu = HudOut.hasMeter(this);
        RemoteCfg.start(this, mPrefs, gu, new Runnable() { public void run() { reloadFromRemote(); } });
        if (!UI_KEEP && !SRC_ON && !SINK_ON && !OVERLAY_ON && !SCREEN_ON && !RemoteCfg.wantRun(mPrefs, gu)) { stopAll(); stopSelf(); RUNNING = false; return; }
        acquireLocks();
        startGnss();                         // нужен и источнику (отдаём), и приёмнику (запасной GPS «тёплый»)
        if (SINK_ON) startSink(); else stopSink();
        if (SRC_ON)  startHelloRx(); else stopHelloRx();
        if (SINK_ON) startHelloTx(); else stopHelloTx();
        applyOverlay();
        applyNav();
        if (SCREEN_ON) ScreenNavReader.start(this); else ScreenNavReader.stop();
        notifyUpdate();
    }

    // ---------------------------------------------------------------- GNSS
    private final LocationListener mLoc = new LocationListener() {
        @Override public void onLocationChanged(Location loc) {
            LAST_FIX = String.format(Locale.US, "%s %.6f, %.6f  точн %.1f м",
                    loc.getProvider(), loc.getLatitude(), loc.getLongitude(),
                    loc.hasAccuracy() ? loc.getAccuracy() : -1f);
            EFF_LAT = loc.getLatitude();
            EFF_LON = loc.getLongitude();
            EFF_ACC = loc.hasAccuracy() ? loc.getAccuracy() : -1f;
            EFF_SPD = loc.hasSpeed() ? loc.getSpeed() : -1f;
            try { noteGpsFix(loc); } catch (Throwable ignore) {}
            mLastOwnFixRtMs = SystemClock.elapsedRealtime();
            OWN_FIX_RT = mLastOwnFixRtMs;
            if (!mColdFirstFixLogged) {
                mColdFirstFixLogged = true;
                Log.i(TAG, "coldstart: первый фикс через " + (mLastOwnFixRtMs - mGnssStartRt) / 1000 + " с после старта GNSS (с загрузки " + mLastOwnFixRtMs / 1000 + " с), перезапусков " + GNSS_KICKS + ", в фиксе " + OWN_USED + " из " + OWN_VIEW);
            }
            mOwnAcc = loc.hasAccuracy() ? loc.getAccuracy() : -1f;
            if (mBoxFeed && MOCK_ACTIVE && mProviderAdded) {   // FULLHYB: свой фикс бокса + скорость машины -> во все mock-провайдеры
                try {
                    Location h = new Location(loc);
                    if (canSpeedFresh()) h.setSpeed(mCanSpdMs);
                    injectAll(h);
                } catch (Throwable ignore) {}
            }
            if (HYBRID_SPD && !MOCK_ACTIVE) {          // гибрид: свои координаты + скорость машины -> в GMS fused
                try {
                    Location h = new Location(loc);
                    if (canSpeedFresh()) { h.setSpeed(mCanSpdMs); }
                    gmsInject(h);
                } catch (Throwable ignore) {}
            }
            if (SRC_ON) { mLastSendMs = SystemClock.elapsedRealtime(); mLastSrcLoc = loc; sendUdp(loc); }
        }
        @Override public void onStatusChanged(String p, int s, Bundle e) {}
        @Override public void onProviderEnabled(String p) { if (LocationManager.GPS_PROVIDER.equals(p)) GPS_PROV_ON = true; }
        @Override public void onProviderDisabled(String p) { if (LocationManager.GPS_PROVIDER.equals(p)) GPS_PROV_ON = false; }
    };

    private final GnssStatus.Callback mGnss = new GnssStatus.Callback() {
        @Override public void onSatelliteStatusChanged(GnssStatus st) {
            int view = st.getSatelliteCount(), used = 0; float mx = 0f;
            for (int i = 0; i < view; i++) {
                if (st.usedInFix(i)) used++;
                if (st.getCn0DbHz(i) > mx) mx = st.getCn0DbHz(i);
            }
            OWN_VIEW = view; OWN_USED = used; OWN_CN0 = mx;
            OWN_STATUS_RT = SystemClock.elapsedRealtime();
            if (!mColdFirstStatusLogged && view > 0) {
                mColdFirstStatusLogged = true;
                Log.i(TAG, "coldstart: первые спутники через " + (OWN_STATUS_RT - mGnssStartRt) / 1000 + " с после старта GNSS (с загрузки " + OWN_STATUS_RT / 1000 + " с), видно " + view + ", CN0 макс " + (int) mx);
            }
        }
    };

    private void startGnss() {
        if (mGnssOn) return;
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) { REASON = "нет разрешения на геолокацию"; return; }
        try {
            mLm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0, 0, mLoc, mHt.getLooper());
            mLm.registerGnssStatusCallback(mGnss, mH);
            mGnssOn = true;
            mLastKickRtMs = SystemClock.elapsedRealtime();   // холодному старту даём сойтись, не дёргаем
            mGnssStartRt = mLastKickRtMs; mColdFirstStatusLogged = false; mColdFirstFixLogged = false;
            Log.i(TAG, "coldstart: GNSS запущен, с загрузки " + mLastKickRtMs / 1000 + " с");
            mH.postDelayed(new Runnable() { public void run() { forceGnssAssist("после старта"); } }, COLD_FORCE_MS);
            if (!mWatchOn) { mWatchOn = true; mH.postDelayed(mGnssWatch, WATCH_MS); }
        } catch (Exception e) { Log.w(TAG, "gnss: " + e); }
    }

    // Watchdog: если свой приёмник давно не даёт фикс (тоннель/заснул), перезапускаем
    // подписку на GNSS, чтобы HAL «проснулся» и поток возобновился (пункты 1 и 6).
    // v3.6: тот же кик теперь срабатывает и когда GnssStatus перестал приходить (HAL завис, на экране
    // застрявшее «0 из 23»), плюс при каждом кике просим систему подать время и XTRA (без root).
    private final Runnable mGnssWatch = new Runnable() { public void run() {
        try {
            long now = SystemClock.elapsedRealtime();
            try { GPS_PROV_ON = mLm.isProviderEnabled(LocationManager.GPS_PROVIDER); } catch (Exception ignore) {}
            if (mGnssOn) {
                boolean everFixed = mLastOwnFixRtMs != 0;
                long sinceKick = now - mLastKickRtMs;
                boolean statusDead = OWN_STATUS_RT != 0 && (now - OWN_STATUS_RT) > STATUS_DEAD_MS;
                String why;
                if (everFixed && (now - mLastOwnFixRtMs) > FIX_STALE_MS && sinceKick > KICK_GAP_MS) {
                    why = "нет фикса " + (now - mLastOwnFixRtMs) / 1000 + " с";
                } else if (statusDead && sinceKick > KICK_GAP_MS) {
                    why = "GnssStatus молчит " + (now - OWN_STATUS_RT) / 1000 + " с";
                } else if (!everFixed && sinceKick > COLD_KICK_MS) {
                    // холодный старт: часто дёргать нельзя — сбивает сходимость; редкий кик на случай зависания
                    why = "нет первого фикса " + sinceKick / 1000 + " с";
                } else why = null;
                if (why != null) {
                    doGnssKick(why, now);
                } else if (!GPS_PROV_ON && WD_ACTION != null && !WD_ACTION.startsWith("GPS выключен")) {
                    WD_ACTION = "GPS выключен в настройках локации — перезапуск бесполезен";
                }
            }
            if (SRC_ON) {
                if ((mWatchTick++ & 3) == 0) autoDetectPeerFromGateway();   // шлюз перепроверяем каждые ~16 с (чтение DHCP-данных из памяти, радио не трогает): бокс мог сменить подсеть
                sendGnssState(now);
            }
        } catch (Exception ignore) {}
        if (mWatchOn) mH.postDelayed(this, WATCH_MS);
    }};

    /** Перезапуск подписки на GNSS + запрос времени/XTRA. Без root. Вызывается watchdog'ом и кнопкой. */
    private void doGnssKick(String why, long now) {
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) { WD_ACTION = "нет разрешения на геолокацию"; return; }
        try { mLm.removeUpdates(mLoc); } catch (Exception ignore) {}
        try { mLm.unregisterGnssStatusCallback(mGnss); } catch (Exception ignore) {}
        try {
            mLm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0, 0, mLoc, mHt.getLooper());
            mLm.registerGnssStatusCallback(mGnss, mH);
            GNSS_KICKS++; mLastKickRtMs = now; WD_KICK_RT = now;
            WD_ACTION = "перезапуск GNSS: " + why;
            Log.i(TAG, "watchdog: перезапуск GNSS (" + why + ")");
        } catch (Exception e) { WD_ACTION = "перезапуск не удался: " + e.getMessage(); Log.w(TAG, "watchdog rereg: " + e); }
        StringBuilder x = new StringBuilder();
        for (String cmd : new String[]{"force_time_injection", "force_xtra_injection"}) {
            try {
                boolean ok = mLm.sendExtraCommand(LocationManager.GPS_PROVIDER, cmd, null);
                x.append(cmd.replace("force_", "").replace("_injection", "")).append(ok ? " ок " : " отказ ");
            } catch (SecurityException e) { x.append(cmd.replace("force_", "").replace("_injection", "")).append(" нет прав "); }
            catch (Exception e) { x.append(cmd.replace("force_", "").replace("_injection", "")).append(" ошибка "); }
        }
        WD_EXTRA = x.toString().trim();
    }

    /** Один раз просим систему подать время и XTRA, подписку не трогаем (сбивала бы поиск спутников). Без root. */
    private void forceGnssAssist(String why) {
        if (!mGnssOn || mLastOwnFixRtMs != 0) return;
        StringBuilder x = new StringBuilder();
        for (String cmd : new String[]{"force_time_injection", "force_xtra_injection"}) {
            try { x.append(cmd.replace("force_", "").replace("_injection", "")).append(mLm.sendExtraCommand(LocationManager.GPS_PROVIDER, cmd, null) ? " ок " : " отказ "); }
            catch (SecurityException e) { x.append(cmd.replace("force_", "").replace("_injection", "")).append(" нет прав "); }
            catch (Exception e) { x.append(cmd.replace("force_", "").replace("_injection", "")).append(" ошибка "); }
        }
        WD_EXTRA = x.toString().trim();
        WD_ACTION = "форс времени/XTRA (" + why + "), дальше ждём";
        Log.i(TAG, "coldstart: форс времени/XTRA (" + why + "): " + WD_EXTRA);
    }

    /** Кнопка «Перезапустить GNSS» (на этом устройстве). Безопасно: только переподписка и запрос времени. */
    public static boolean forceGnssNow() {
        final BridgeService b = INSTANCE;
        if (b == null || !b.mGnssOn) return false;
        b.mH.post(new Runnable() { public void run() { b.doGnssKick("вручную (кнопка)", SystemClock.elapsedRealtime()); } });
        return true;
    }

    /** ГУ -> бокс: служебный пакет с состоянием GNSS; идёт и без фикса, когда пакеты GB2 не уходят. */
    private void sendGnssState(long now) {
        long fixAge = mLastOwnFixRtMs == 0 ? -1 : (now - mLastOwnFixRtMs) / 1000;
        if (sendRaw(String.format(Locale.US, "GS1,%d,%d,%d,%d,%d", OWN_USED, OWN_VIEW, fixAge, GNSS_KICKS, GPS_PROV_ON ? 1 : 0))) HB_SENT++;
    }

    /** Секунд без своего фикса, -1 если фикса ещё не было. */
    public static long ownFixAgeS() {
        return OWN_FIX_RT == 0 ? -1 : (SystemClock.elapsedRealtime() - OWN_FIX_RT) / 1000;
    }

    private void stopGnss() {
        if (!mGnssOn) return;
        try { mLm.removeUpdates(mLoc); } catch (Exception ignore) {}
        try { mLm.unregisterGnssStatusCallback(mGnss); } catch (Exception ignore) {}
        mGnssOn = false;
    }

    // ---------------------------------------------------------------- источник
    private void sendUdp(Location loc) {
        final double lat = loc.getLatitude();
        final double lon = loc.getLongitude();
        final float  acc = loc.hasAccuracy() ? loc.getAccuracy() : 5f;
        final double alt = loc.hasAltitude() ? loc.getAltitude() : 0.0;
        final float  brg = loc.hasBearing() ? loc.getBearing() : 0f;
        final boolean canSpdOk = "AUTO_CAN".equals(SPEED_SOURCE) && CanBridge.speedKmh >= 0
                && (SystemClock.elapsedRealtime() - CanBridge.speedMs) < 3000;
        final float  spd = canSpdOk ? ((X_ICMSPD ? (int) CanBridge.clusterKmh(CanBridge.speedKmh) : CanBridge.speedKmh) / 3.6f) : (loc.hasSpeed() ? loc.getSpeed() : 0f);
        final long   t   = loc.getTime();
        final int    su  = OWN_USED, sv = OWN_VIEW;
        int seq = mSeqOut++;
        final boolean canFresh = CanBridge.speedKmh >= 0 && (SystemClock.elapsedRealtime() - CanBridge.speedMs) < 3000;
        String msg = String.format(Locale.US, "GB2,%.7f,%.7f,%.2f,%.1f,%.2f,%.3f,%d,%d,%d,%d,%d,%.1f",
                lat, lon, acc, alt, brg, spd, t, su, sv, seq, canSpdOk ? 1 : 0, canFresh ? CanBridge.speedKmh : -1f);
        if (sendRaw(msg)) SRC_SENT++;
    }

    private boolean sendRaw(String msg) {
        final String peer = PEER;
        try {
            byte[] data = msg.getBytes("UTF-8");
            DatagramSocket s = new DatagramSocket();
            s.setBroadcast(true);
            InetAddress b = broadcastAddr();
            if (b != null) s.send(new DatagramPacket(data, data.length, b, PORT_DATA));
            if (peer != null && !peer.isEmpty()) {
                try { s.send(new DatagramPacket(data, data.length, InetAddress.getByName(peer), PORT_DATA)); }
                catch (Exception ignore) {}
            }
            s.close();
            return true;
        } catch (Exception e) { Log.w(TAG, "send: " + e); return false; }
    }

    // ГУ слушает анонсы бокса, чтобы узнать его адрес
    private void startHelloRx() {
        if (mHelloRun) return;
        mHelloRun = true;
        mHelloRxThread = new Thread(new Runnable() { public void run() {
            try {
                mHelloSock = openDatagram(PORT_HELLO);
                mHelloSock.setSoTimeout(2000);
                byte[] buf = new byte[64];
                while (mHelloRun) {
                    try {
                        DatagramPacket pk = new DatagramPacket(buf, buf.length);
                        mHelloSock.receive(pk);
                        String s = new String(pk.getData(), 0, pk.getLength(), "UTF-8");
                        if (s.startsWith("NAVTBOX-HELLO")) {
                            String ip = pk.getAddress().getHostAddress();
                            if (ip != null && !ip.equals(PEER)) {
                                PEER = ip;
                                mPrefs.edit().putString(K_PEER, ip).apply();
                                notifyUpdate();
                            }
                        }
                    } catch (java.net.SocketTimeoutException te) { /* ждём */ }
                }
            } catch (Exception e) { Log.w(TAG, "hello rx: " + e); }
            finally { if (mHelloSock != null) { try { mHelloSock.close(); } catch (Exception ignore) {} } }
        }}, "navtbox-hello-rx");
        mHelloRxThread.start();
    }

    private void stopHelloRx() {
        mHelloRun = false;
        if (mHelloSock != null) { try { mHelloSock.close(); } catch (Exception ignore) {} }
    }

    // бокс анонсирует себя, чтобы ГУ его нашёл
    private void startHelloTx() {
        if (mHelloTxThread != null && mHelloTxThread.isAlive()) return;
        mHelloTxThread = new Thread(new Runnable() { public void run() {
            while (mSinkRun) {
                try {
                    byte[] d = "NAVTBOX-HELLO".getBytes("UTF-8");
                    DatagramSocket s = new DatagramSocket();
                    s.setBroadcast(true);
                    InetAddress b = broadcastAddr();
                    if (b != null) s.send(new DatagramPacket(d, d.length, b, PORT_HELLO));
                    s.close();
                } catch (Exception ignore) {}
                try { Thread.sleep(5000); } catch (InterruptedException e) { return; }
            }
        }}, "navtbox-hello-tx");
        mHelloTxThread.start();
    }

    private void stopHelloTx() { /* поток сам выйдет по mSinkRun */ }

    // ---------------------------------------------------------------- приёмник-арбитр
    /** DatagramSocket с SO_REUSEADDR — чтобы пересоздание/тумблер не падали на «порт занят». */
    private DatagramSocket openDatagram(int port) throws Exception {
        DatagramSocket s = new DatagramSocket(null);
        s.setReuseAddress(true);
        s.bind(new java.net.InetSocketAddress(port));
        return s;
    }

    /** Немедленно переанонсировать себя ГУ (broadcast + unicast по известному адресу). */
    private void sendHelloBurst() {
        try {
            byte[] d = "NAVTBOX-HELLO".getBytes("UTF-8");
            DatagramSocket s = new DatagramSocket();
            s.setBroadcast(true);
            InetAddress b = broadcastAddr();
            if (b != null) { try { s.send(new DatagramPacket(d, d.length, b, PORT_HELLO)); } catch (Exception ignore) {} }
            java.net.InetAddress hu = mHuAddr;
            if (hu != null) { try { s.send(new DatagramPacket(d, d.length, hu, PORT_HELLO)); } catch (Exception ignore) {} }
            s.close();
        } catch (Exception ignore) {}
    }

    private void startSink() {
        if (mSinkRun) return;
        mSinkRun = true;
        mUpCnt = 0; mDownCnt = 0; MOCK_ACTIVE = false; mProviderAdded = false; REASON = "старт (PASS)";
        mSinkThread = new Thread(new Runnable() { public void run() {
            // внешний цикл = самовосстановление: при ошибке сокета или долгой тишине
            // пересоздаём приёмный сокет, а не умираем до перезапуска бокса.
            while (mSinkRun) {
                DatagramSocket sock = null;
                try {
                    sock = openDatagram(PORT_DATA);
                    sock.setSoTimeout(2000);
                    mSinkSock = sock;
                    sendHelloBurst();                       // сразу переанонсируем себя ГУ
                    byte[] buf = new byte[256];
                    while (mSinkRun) {
                        try {
                            DatagramPacket pk = new DatagramPacket(buf, buf.length);
                            sock.receive(pk);
                            java.net.InetAddress from = pk.getAddress();
                            if (from != null) { mHuAddr = from; HU_ADDR = from.getHostAddress(); }
                            final String s = new String(pk.getData(), 0, pk.getLength(), "UTF-8");
                            mH.post(new Runnable() { public void run() { onPacket(s); } });
                        } catch (java.net.SocketTimeoutException te) {
                            // связь была и пропала дольше HEAL_MS -> пересоздать приёмник
                            long now = SystemClock.elapsedRealtime();
                            long age = (LAST_PKT_MS == 0) ? -1 : (now - LAST_PKT_MS);
                            if (age > HEAL_MS && (now - mLastRebindRt) > REBIND_GAP_MS) {
                                mLastRebindRt = now; SINK_REBINDS++;
                                REASON = "связь пропала -> пересоздаю приём (" + SINK_REBINDS + ")";
                                break;                      // во внешний цикл -> rebind
                            }
                        }
                    }
                } catch (Exception e) {
                    if (mSinkRun) Log.w(TAG, "sink: " + e);
                } finally {
                    if (sock != null) { try { sock.close(); } catch (Exception ignore) {} }
                }
                if (mSinkRun) { try { Thread.sleep(500); } catch (InterruptedException ie) { return; } }
            }
        }}, "navtbox-sink");
        mSinkThread.start();
        mH.postDelayed(mEval, EVAL_MS);
        mH.postDelayed(mExtrap, EXTRA_MS);
    }

    /** Показывает или убирает плавающую плашку по текущей настройке. */
    void applyOverlay() {
        if (mOverlay == null) mOverlay = new OverlayWidget(this);
        if (OVERLAY_ON && RUNNING) {
            if (!mOverlay.isShown()) mOverlay.show();
        } else {
            if (mOverlay.isShown()) mOverlay.hide();
        }
    }

    private void stopSink() {
        if (!mSinkRun) return;
        mSinkRun = false;
        CAR_SPD = -1f;
        if (mSinkSock != null) { try { mSinkSock.close(); } catch (Exception ignore) {} }
        setMock(false);
    }

    private void onPacket(String s) {
        try {
            if (s.startsWith("GS1,")) {     // служебное состояние GNSS ГУ (v3.6), координат в нём нет
                String[] g = s.trim().split(",");
                GU_USED = Integer.parseInt(g[1]); GU_VIEW = Integer.parseInt(g[2]);
                GU_FIX_AGE_S = Integer.parseInt(g[3]); GU_KICKS = Integer.parseInt(g[4]);
                GU_PROV_ON = g.length < 6 || "1".equals(g[5]);
                GU_ST_RT = SystemClock.elapsedRealtime();
                return;
            }
            if (!s.startsWith("GB1,") && !s.startsWith("GB2,")) return;
            String[] f = s.split(",");
            Location loc = new Location(LocationManager.GPS_PROVIDER);
            loc.setLatitude(Double.parseDouble(f[1]));
            loc.setLongitude(Double.parseDouble(f[2]));
            CAR_ACC = Float.parseFloat(f[3]);
            loc.setAccuracy(CAR_ACC);
            loc.setAltitude(Double.parseDouble(f[4]));
            loc.setBearing(Float.parseFloat(f[5]));
            float rawSpd = Float.parseFloat(f[6]);
            RAW_SPD = rawSpd;
            // поле 11: 1 = скорость в пакете от CAN машины (достоверна, в т.ч. ноль на светофоре)
            final boolean spdFromCan = f.length > 11 && "1".equals(f[11].trim());
            if (f.length > 12) { try { float tk = Float.parseFloat(f[12].trim()); CAR_TRUE_KMH = tk; CAR_TRUE_MS = tk >= 0 ? SystemClock.elapsedRealtime() : 0; } catch (Exception ignore) {} }
            if (spdFromCan) { mCanSpdMs = rawSpd; mCanSpdRtMs = SystemClock.elapsedRealtime(); }
            CAR_SATS = (f.length > 8) ? Integer.parseInt(f[8]) : -1;
            CAR_VIEW = (f.length > 9) ? Integer.parseInt(f[9].trim()) : -1;
            loc.setTime(System.currentTimeMillis());
            loc.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
            CAR_LAT = loc.getLatitude(); CAR_LON = loc.getLongitude();
            long nowRt = SystemClock.elapsedRealtime();

            // --- оценка потерь по номеру пакета (поле 10) ---
            if (f.length > 10) {
                try {
                    int seq = Integer.parseInt(f[10]);
                    if (mSeqIn >= 0 && seq > mSeqIn + 1) PKT_LOSS += (seq - mSeqIn - 1);
                    mSeqIn = seq;
                } catch (Exception ignore) {}
            }

            // --- скорость: надёжный вывод ---
            // Многие ГУ отдают speed=0 даже на ходу; если GPS-скорости нет — считаем её
            // по смещению позиции (vPos). Стоп-детектор — по скорости, а не по абсолютному
            // смещению (иначе на частых пакетах ложно обнуляется на ходу).
            float dtPrev = (mCarLoc != null && mCarLocRtMs > 0) ? (nowRt - mCarLocRtMs) / 1000f : -1f;
            double disp = (mCarLoc != null)
                    ? distMeters(mCarLoc.getLatitude(), mCarLoc.getLongitude(), loc.getLatitude(), loc.getLongitude())
                    : -1.0;
            float vPos = (dtPrev > 0.2f && dtPrev < 5f && disp >= 0) ? (float) (disp / dtPrev) : -1f;
            float effSpd;
            if (spdFromCan) {
                effSpd = rawSpd;                                  // CAN: верим как есть, 0 на светофоре = 0 (иначе шум GPS давал ~3 км/ч)
            } else if (rawSpd >= 0.8f) {
                effSpd = rawSpd;                                  // GPS даёт вменяемую скорость
            } else if (vPos >= 0f && vPos < 0.8f) {
                effSpd = 0f;                                      // реально стоим/ползём -> ноль
            } else if (vPos >= 0.8f) {
                effSpd = vPos;                                    // GPS молчит, но едем -> по смещению
            } else if (mLastGoodSpd >= 0 && (nowRt - mLastGoodSpdRt) < 3000) {
                effSpd = mLastGoodSpd;                            // короткий провал данных -> держим прошлое
            } else {
                effSpd = Math.max(rawSpd, 0f);
            }
            if (!SMOOTH) {
                // пользователь явно выключил сглаживание (smooth_lvl=0) — раньше это не распространялось
                // на скорость, идущую в Yango (отдельный жёстко зашитый EMA ниже), что и давало запаздывание
                // манёвров при выключенном тумблере. Теперь отключаем полностью, без компромиссов.
                mSpdEma = effSpd;
            } else if (mSpdEma < 0f) mSpdEma = effSpd;
            else mSpdEma = (effSpd <= 0f) ? effSpd : (0.5f * mSpdEma + 0.5f * effSpd); // сглаживание
            effSpd = mSpdEma;
            if (effSpd > 0.5f && SPD_CORR_KMH != 0) effSpd = Math.max(0f, effSpd + SPD_CORR_KMH / 3.6f);   // поправка пользователя
            if (effSpd > 0.5f) { mLastGoodSpd = effSpd; mLastGoodSpdRt = nowRt; }
            CAR_SPD = effSpd;
            loc.setSpeed(effSpd);

            // Курс: ГУ иногда шлёт пустой курс 0,0 (нет курса). Достраивание и Yango используют его как настоящий:
            // позиция уезжает на север, сбивается привязка к дороге и перестройка маршрута. Берём курс из смещения позиции
            // (движемся) или держим последний хороший курс (до 5 с).
            if (Math.abs(loc.getBearing()) < 0.001f) {
                float fixB = -1f;
                if (effSpd > 1.0f && mCarLoc != null && disp >= 3.0 && dtPrev > 0.2f && dtPrev < 5f) {
                    double dLa = loc.getLatitude() - mCarLoc.getLatitude();
                    double dLo = (loc.getLongitude() - mCarLoc.getLongitude()) * Math.cos(Math.toRadians(loc.getLatitude()));
                    double bb = Math.toDegrees(Math.atan2(dLo, dLa));
                    if (bb < 0) bb += 360.0;
                    fixB = (float) bb;
                } else if (mLastGoodBrg >= 0f && (nowRt - mLastGoodBrgRt) < 5000) fixB = mLastGoodBrg;
                if (fixB >= 0f) loc.setBearing(fixB);
            } else { mLastGoodBrg = loc.getBearing(); mLastGoodBrgRt = nowRt; }
            if (Math.abs(loc.getBearing()) > 0.001f) { mLastGoodBrg = loc.getBearing(); mLastGoodBrgRt = nowRt; }

            // --- оценка угловой скорости (для экстраполяции) ---
            if (mCarLoc != null && mCarLocRtMs > 0) {
                boolean moving = effSpd > 1f && mCarLoc.getSpeed() > 1f;
                if (dtPrev > 0.2f && dtPrev < 3f && moving) {
                    float db = loc.getBearing() - mCarLoc.getBearing();
                    while (db > 180f) db -= 360f;
                    while (db < -180f) db += 360f;
                    float tr = db / dtPrev;
                    if (tr >  TURN_MAX) tr =  TURN_MAX;
                    if (tr < -TURN_MAX) tr = -TURN_MAX;
                    mTurnRate = tr;
                } else mTurnRate = 0f;
            }
            mCarLoc = loc;
            mCarLocRtMs = SystemClock.elapsedRealtime();
            LAST_PKT_MS = mCarLocRtMs;
            SINK_RECV++;
            if (MOCK_ACTIVE && mProviderAdded && !mBoxFeed) injectAll(loc);
        } catch (Exception e) { Log.w(TAG, "parse: " + e); }
    }

    private final Runnable mEval = new Runnable() { public void run() {
        if (!mSinkRun) return;
        evaluate();
        nmeaTick();
        mH.postDelayed(this, EVAL_MS);
    }};

    /** Мост NMEA (экспериментально): раз в секунду отдаём последний фикс ГУ демону на боксе. */
    private void nmeaTick() {
        Location l = mCarLoc;
        long now = SystemClock.elapsedRealtime();
        long age = (LAST_PKT_MS == 0 || l == null) ? -1 : now - LAST_PKT_MS;
        if (l == null) { mNmea.tick(bridgeWanted(LOC_OUT, NMEA_BRIDGE), 0, 0, 0, 0, 0, 0, -1, now, System.currentTimeMillis()); return; }
        long canAge = mCanSpdRtMs > 0 ? now - mCanSpdRtMs : -1;
        float spd = NmeaBridge.pickSpeed(NMEA_SPD, CAR_SPD, mCanSpdMs, canAge);
        NmeaBridge.spdNote = (spd == CAR_SPD ? "скорость пакета ГУ " : (NMEA_SPD == NmeaBridge.SPD_CLUSTER ? "CAN по приборке " : "CAN "))
                + String.format(Locale.US, "%.1f км/ч", spd * 3.6f);
        mNmea.tick(bridgeWanted(LOC_OUT, NMEA_BRIDGE), l.getLatitude(), l.getLongitude(), spd, l.getBearing(), CAR_ACC, CAR_SATS,
                age, now, System.currentTimeMillis());
    }

    private void evaluate() {
        long now = SystemClock.elapsedRealtime();
        long age = (LAST_PKT_MS == 0) ? Long.MAX_VALUE : (now - LAST_PKT_MS);
        if (!mockAllowed(LOC_OUT)) {             // режим «x7_gps»: mock не подаём, потребители читают нативный gps-провайдер (его кормит мост)
            mUpCnt = 0; mDownCnt = 0;
            if (MOCK_ACTIVE || mProviderAdded || HYBRID_SPD) { mBoxFeed = false; setMock(false); notifyUpdate(); }
            String rs = LOC_OUT == LOC_BOX ? "нативный GNSS бокса" : "x7_gps";
            if (!rs.equals(REASON)) { REASON = rs; notifyUpdate(); }
            return;
        }
        // Жёсткие режимы выбора источника (AUTO ниже — прежняя логика арбитра)
        if ("BOX".equals(SRC_MODE)) {            // только бокс: mock не нужен, всегда свой GPS
            mUpCnt = 0; mDownCnt = 0;
            setHybrid(false);
            if (MOCK_ACTIVE) { setMock(false); REASON = "режим «Только бокс» -> PASS (свой GPS)"; notifyUpdate(); }
            return;
        }
        if ("CAR".equals(SRC_MODE)) {            // только ГУ: mock всегда, без отката на свой GPS
            mUpCnt = 0; mDownCnt = 0;
            setHybrid(false);
            if (!MOCK_ACTIVE) {
                setMock(true);
                REASON_AT = System.currentTimeMillis();
                REASON = MOCK_ACTIVE ? "режим «Только ГУ» -> MOCK"
                        : (MOCK_DENIED ? "MOCK ЗАПРЕЩЁН: назначьте приложение mock-провайдером"
                                       : "MOCK не включился: " + MOCK_ERR);
                notifyUpdate();
            }
            return;
        }
        boolean fresh  = age < staleMs();
        boolean accOk  = CAR_ACC > 0 && CAR_ACC <= accMax();
        boolean satsOk = (CAR_SATS < 0) || (CAR_SATS >= minSats());
        boolean healthy = fresh && accOk && satsOk;   // фид ГУ пригоден в принципе

        // кого предпочесть. HU: как раньше. BEST: если у бокса ощутимо больше спутников
        // в фиксе и свой фикс свежий — остаёмся на боксе (PASS), иначе берём ГУ.
        boolean preferHU;
        if ("BEST".equals(ARB_MODE)) {
            long ownAge = (mLastOwnFixRtMs == 0) ? Long.MAX_VALUE : (now - mLastOwnFixRtMs);
            boolean ownFresh = ownAge < staleMs();
            int huSats  = CAR_SATS < 0 ? 0 : CAR_SATS;
            int boxSats = OWN_USED;
            boolean boxBetter = ownFresh && (boxSats > huSats + SAT_MARGIN);
            preferHU = healthy && !boxBetter;
        } else {
            preferHU = healthy;
        }

        if (preferHU) { mUpCnt++; mDownCnt = 0; } else { mDownCnt++; mUpCnt = 0; }

        // Скорость с машины на боксе: ГУ как источник координат негоден, но скорость CAN идёт — держим mock
        // и подаём координаты бокса со скоростью машины (иначе Yango берёт доплеровскую скорость слабого GNSS бокса).
        final boolean boxCan = CAN_ON_BOX && canSpeedFresh() && (now - mLastOwnFixRtMs) < staleMs();
        final boolean keepMock = boxCan;

        if (!MOCK_ACTIVE && preferHU && mUpCnt >= UP_STREAK) {
            setMock(true);
            REASON_AT = System.currentTimeMillis();
            REASON = MOCK_ACTIVE ? "ГУ лучше -> MOCK"
                    : (MOCK_DENIED ? "MOCK ЗАПРЕЩЁН: назначьте приложение mock-провайдером"
                                   : "MOCK не включился: " + MOCK_ERR);
            jr(REASON);
            notifyUpdate();
        } else if (MOCK_ACTIVE && !preferHU && mDownCnt >= downStreak() && !MOCK_STICKY && !keepMock) {
            setMock(false);
            REASON_AT = System.currentTimeMillis();
            REASON = !fresh ? "фид ГУ пропал -> PASS (свой GPS), ждём ГУ"
                    : (!accOk ? "точность ГУ плохая -> PASS"
                    : (!satsOk ? "мало спутников ГУ -> PASS" : "у бокса спутников больше -> PASS"));
            jr(REASON);
            notifyUpdate();
        }
        // Из режима PASS: ГУ плох, но скорость CAN свежая и бокс имеет фикс -> включаем mock с координатами бокса
        if (!MOCK_ACTIVE && !preferHU && boxCan && mDownCnt >= downStreak()) {
            setMock(true);
            if (MOCK_ACTIVE) { mBoxFeed = true; REASON_AT = System.currentTimeMillis();
                REASON = "ГУ плох -> mock: координаты бокса + скорость машины (CAN)"; jr(REASON); notifyUpdate(); }
        }
        // FULLHYB / «скорость с машины на боксе»: при плохом ГУ mock не снимаем, подаём координаты бокса + скорость CAN во все mock-провайдеры
        if (keepMock && MOCK_ACTIVE) {
            if (!preferHU && mDownCnt >= downStreak()) {
                if (!mBoxFeed) { mBoxFeed = true; REASON = "ГУ плох -> mock остаётся, координаты бокса + скорость CAN"; jr(REASON); notifyUpdate(); }
            } else if (preferHU && mBoxFeed) { mBoxFeed = false; jr("ГУ снова годен -> координаты ГУ"); }
        } else if (mBoxFeed) mBoxFeed = false;
        // Скорость «с машины» (CAN) не должна пропадать при откате координат на бокс: если ГУ слал скорость от CAN
        // и она свежая, а координаты уже свои (PASS) — подаём в GMS fused фикс бокса со скоростью машины.
        boolean wantHybrid = !MOCK_ACTIVE && canSpeedFresh();
        if (wantHybrid != HYBRID_SPD) {
            setHybrid(wantHybrid);
            if (wantHybrid) REASON = "координаты бокса, скорость с машины (CAN)";
            notifyUpdate();
        }
    }

    /** Расстояние между точками (эквидистантная аппроксимация), метры. */
    private static double distMeters(double la1, double lo1, double la2, double lo2) {
        double dLat = Math.toRadians(la2 - la1);
        double dLon = Math.toRadians(lo2 - lo1);
        double mLatk = 111320.0;
        double x = dLat * mLatk;
        double y = dLon * mLatk * Math.cos(Math.toRadians((la1 + la2) / 2.0));
        return Math.sqrt(x * x + y * y);
    }


    /** Достраиваем положение между реальными фиксами: курс + скорость. */
    private final Runnable mExtrap = new Runnable() { public void run() {
        if (!mSinkRun) return;
        try {
            if (SMOOTH && MOCK_ACTIVE && mProviderAdded && mCarLoc != null
                    && !(mBoxFeed && (SystemClock.elapsedRealtime() - mLastOwnFixRtMs) < 3000)) {
                long dt = SystemClock.elapsedRealtime() - mCarLocRtMs;
                if (dt > 0 && dt <= extraMaxMs()) {
                    injectAll(predict(mCarLoc, dt / 1000.0));
                    INJECTED++;
                }
            }
        } catch (Exception ignore) {}
        mH.postDelayed(this, EXTRA_MS);
    }};

    /** Коэффициент прогноза по выбранному уровню сглаживания. */
    private double gain() {
        switch (SMOOTH_LVL) {
            case 1:  return 0.55;   // мягкое
            case 3:  return 0.90;   // полное
            case 2:
            default: return EXTRA_GAIN; // среднее (0.75)
        }
    }

    public static String smoothName(int lvl) {
        switch (lvl) {
            case 0:  return "выкл";
            case 1:  return "мягкое";
            case 3:  return "полное";
            default: return "среднее";
        }
    }

    private Location predict(Location base, double dtSec) {
        double t = dtSec * gain();                           // демпфируем горизонт по уровню
        float spd = base.hasSpeed() ? base.getSpeed() : 0f;
        float brg = base.hasBearing() ? base.getBearing() : 0f;
        double dist = (spd > 1f) ? spd * t : 0.0;            // на околонулевой скорости не двигаем
        // модель постоянного поворота: идём по дуге, а не по касательной
        double dHead = mTurnRate * t;                        // доворот за интервал, град
        double headAvg = Math.toRadians(brg + dHead / 2.0);   // средний курс на участке
        double dLat = (dist * Math.cos(headAvg)) / 111320.0;
        double cosLat = Math.cos(Math.toRadians(base.getLatitude()));
        double dLon = (Math.abs(cosLat) < 1e-6) ? 0.0 : (dist * Math.sin(headAvg)) / (111320.0 * cosLat);
        Location p = new Location(LocationManager.GPS_PROVIDER);
        p.setLatitude(base.getLatitude() + dLat);
        p.setLongitude(base.getLongitude() + dLon);
        p.setAltitude(base.getAltitude());
        float nb = (float) (brg + dHead);
        while (nb < 0f) nb += 360f;
        while (nb >= 360f) nb -= 360f;
        p.setBearing(nb);
        p.setSpeed(spd);
        p.setAccuracy((base.hasAccuracy() ? base.getAccuracy() : 5f) + (float) (dist * 0.1));
        p.setTime(System.currentTimeMillis());
        p.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
        return p;
    }

    private boolean canSpeedFresh() {
        return mCanSpdRtMs > 0 && mCanSpdMs >= 0 && (SystemClock.elapsedRealtime() - mCanSpdRtMs) < staleMs();
    }

    private void setHybrid(boolean on) {
        if (on && !mockAllowed(LOC_OUT)) return;
        if (HYBRID_SPD == on) return;
        HYBRID_SPD = on;
        gmsMockMode(on);
    }

    private void setMock(boolean on) {
        if (on && !mockAllowed(LOC_OUT)) return;    // режим «x7_gps»: mock запрещён
        if (HYBRID_SPD) { HYBRID_SPD = false; if (!on) gmsMockMode(false); }   // при включении mock режим GMS не мигаем (он включится ниже)
        if (on == MOCK_ACTIVE && on == mProviderAdded) return;
        if (on) {
            // Подменяем сразу несколько провайдеров: GPS, NETWORK и (Android 12+) fused.
            // Разные приложения читают разные провайдеры: «Карты» берут GPS, а «Стрелка»
            // и часть приложений — network/fused. Подмена только GPS их не покрывала (п.2).
            List<String> want = new ArrayList<>();
            want.add(LocationManager.GPS_PROVIDER);
            want.add(LocationManager.NETWORK_PROVIDER);
            if (Build.VERSION.SDK_INT >= 31) want.add("fused");
            mAddedProv.clear();
            MOCK_DENIED = false; MOCK_ERR = "";
            for (String prov : want) {
                try {
                    try { mLm.removeTestProvider(prov); } catch (Exception ignore) {}
                    // powerRequirement 1..3 (POWER_LOW), accuracy 1=FINE 2=COARSE
                    mLm.addTestProvider(prov, false, false, false, false, true, true, true, 1, 1);
                    mLm.setTestProviderEnabled(prov, true);
                    mAddedProv.add(prov);
                } catch (SecurityException e) {
                    if (LocationManager.GPS_PROVIDER.equals(prov)) {
                        MOCK_DENIED = true; MOCK_ERR = "SEC: " + e.getMessage();
                    }
                } catch (Exception e) {
                    // этот провайдер недоступен для подмены — пропускаем
                }
            }
            mProviderAdded = !mAddedProv.isEmpty();
            MOCK_ACTIVE = mAddedProv.contains(LocationManager.GPS_PROVIDER);
            gmsMockMode(MOCK_ACTIVE);
            if (MOCK_ACTIVE && mCarLoc != null) injectAll(mCarLoc);
        } else {
            gmsMockMode(false);
            mBoxFeed = false;
            MOCK_ACTIVE = false;
            for (String prov : mAddedProv) {
                try { mLm.setTestProviderEnabled(prov, false); } catch (Exception ignore) {}
                try { mLm.removeTestProvider(prov); } catch (Exception ignore) {}
            }
            mAddedProv.clear();
            mProviderAdded = false;
        }
    }

    // --- Google Play Services fused: GMS не отдаёт приложениям (Yango) mock платформенных провайдеров,
    // поэтому Yango видел настоящий fused по Wi-Fi/вышкам (acc ~60 м, скорость ~0). Подаём фикс и в GMS.
    private com.google.android.gms.location.FusedLocationProviderClient mGms;
    private boolean mGmsMock = false;

    private void gmsMockMode(boolean on) {
        try {
            if (mGms == null) mGms = com.google.android.gms.location.LocationServices.getFusedLocationProviderClient(this);
            mGms.setMockMode(on);
            mGmsMock = on;
        } catch (Throwable t) { mGmsMock = false; }
    }

    private void gmsInject(Location base) {
        if (!mGmsMock || mGms == null) return;
        try { mGms.setMockLocation(cloneFor(LocationManager.GPS_PROVIDER, base)); }
        catch (Throwable ignore) {}
    }

    /** Отдаёт фикс во все подменённые провайдеры (у каждого — своё имя провайдера). */
    private void injectAll(Location base) {
        gmsInject(base);
        for (String prov : mAddedProv) {
            try { mLm.setTestProviderLocation(prov, cloneFor(prov, base)); }
            catch (Exception e) { /* отдельный провайдер мог отвалиться — не критично */ }
        }
    }

    private Location cloneFor(String prov, Location b) {
        Location c = new Location(prov);
        c.setLatitude(b.getLatitude());
        c.setLongitude(b.getLongitude());
        if (b.hasAltitude()) c.setAltitude(b.getAltitude());
        boolean coarse = LocationManager.NETWORK_PROVIDER.equals(prov);   // network ведёт себя как настоящие вышки
        // Настоящий network-фикс (вышки/Wi-Fi) не несёт скорости и курса и грубый (десятки-сотни метров).
        // Если отдавать в network такой же точный фикс со скоростью, Yango начинает считать его «скоростью
        // от вышек» и после первых секунд бросает GPS-скорость. Поэтому network делаем грубым и без скорости.
        if (!coarse && b.hasBearing())  c.setBearing(b.getBearing());
        if (!coarse && b.hasSpeed())    c.setSpeed(b.getSpeed());
        float accOut = b.hasAccuracy() ? b.getAccuracy() : 5f;
        c.setAccuracy(coarse ? Math.max(accOut, 60f) : accOut);
        c.setTime(System.currentTimeMillis());
        c.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
        // Настоящий GNSS-фикс всегда несёт точность скорости/курса и число спутников. Часть приложений
        // (и GMS fused) считает скорость недостоверной и отбрасывает её, если этих полей нет.
        if (Build.VERSION.SDK_INT >= 26) {
            if (!coarse && b.hasSpeed())   c.setSpeedAccuracyMetersPerSecond(0.5f);   // скорость от CAN/ГУ — точная
            if (!coarse && b.hasBearing()) c.setBearingAccuracyDegrees(5f);
            if (b.hasAltitude()) c.setVerticalAccuracyMeters(5f);
        }
        Bundle ex = new Bundle();
        ex.putInt("satellites", CAR_SATS > 0 ? CAR_SATS : 12);
        c.setExtras(ex);
        return c;
    }

    // ---------------------------------------------------------------- служебное
    // Бокс всегда точка доступа WiFi для ГУ => его IP = IP шлюза (gateway) в DHCP-инфо ГУ.
    // Это надёжнее ручного ввода и HELLO-широковещания: не зависит от подсети/адресов.
    private String gatewayIp() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            DhcpInfo d = wm.getDhcpInfo();
            if (d != null && d.gateway != 0) {
                int gw = d.gateway;
                return String.format(Locale.US, "%d.%d.%d.%d",
                        (gw & 0xff), (gw >> 8 & 0xff), (gw >> 16 & 0xff), (gw >> 24 & 0xff));
            }
        } catch (Exception ignore) {}
        return null;
    }

    // Вызывается на ГУ: если шлюз известен и отличается от текущего PEER — обновляем и сохраняем.
    private void autoDetectPeerFromGateway() {
        if (!HudOut.hasMeter(this)) return; // имеет смысл только на ГУ (бокс — не клиент своей же точки доступа)
        String gw = gatewayIp();
        if (gw != null && !gw.isEmpty() && !gw.equals(PEER)) {
            PEER = gw;
            mPrefs.edit().putString(K_PEER, gw).apply();
            Log.i(TAG, "PEER автоопределён по gateway: " + gw);
            notifyUpdate();
        }
    }

    private InetAddress broadcastAddr() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            DhcpInfo d = wm.getDhcpInfo();
            if (d != null && d.ipAddress != 0 && d.netmask != 0) {
                int bc = (d.ipAddress & d.netmask) | ~d.netmask;
                byte[] q = new byte[]{ (byte)(bc & 0xff), (byte)(bc >> 8 & 0xff), (byte)(bc >> 16 & 0xff), (byte)(bc >> 24 & 0xff) };
                return InetAddress.getByAddress(q);
            }
        } catch (Exception ignore) {}
        try { return InetAddress.getByName("255.255.255.255"); } catch (Exception e) { return null; }
    }

    private void acquireLocks() {
        try {
            if (mWake == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                mWake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "navtbox:bridge");
                mWake.setReferenceCounted(false);
            }
            if (!mWake.isHeld()) mWake.acquire();
        } catch (Exception ignore) {}
        try {
            if (mMcLock == null) {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                mMcLock = wm.createMulticastLock("navtbox");
                mMcLock.setReferenceCounted(false);
            }
            if (!mMcLock.isHeld()) mMcLock.acquire();
        } catch (Exception ignore) {}
    }

    private void releaseLocks() {
        try { if (mWake != null && mWake.isHeld()) mWake.release(); } catch (Exception ignore) {}
        try { if (mMcLock != null && mMcLock.isHeld()) mMcLock.release(); } catch (Exception ignore) {}
    }

    // Манёвры: бокс (SINK) читает уведомление и шлёт на ГУ; ГУ (где есть MeterController)
    // принимает и рисует на HUD через MapBus. Разбор уведомления — NavNotificationListener.
    private void applyNav() {
        startNavRx();                               // слушаем манёвры (ГУ использует, бокс игнорит)
        startDiagRx();                              // диаг-журнал от второго устройства
        startFrameRx();                             // приём кадров экрана (ГУ пишет в files/frames)
        HUD_OUT = mPrefs.getBoolean(K_HUD, false);
        if (HUD_OUT && mHudOut == null && HudOut.hasMeter(this)) {
            mHudOut = new HudOut();
            mHudOut.init(this);
        }
        if (mTts == null && HudOut.hasMeter(this)) {   // ГУ: TTS для статуса и озвучки
            mTts = new TtsAnnouncer();
            mTts.init(getApplicationContext());
        }
        // ГУ: слушаем CAN-скорость, только если выбран источник Авто(CAN)
        boolean wantCan = HudOut.hasMeter(this) && ("AUTO_CAN".equals(SPEED_SOURCE) || HudOut.EXP_TRACE) && CanBridge.hasCanService(this);
        if (wantCan && !CanBridge.listening) CAN.startListening(this);
        else if (!wantCan && CanBridge.listening) CAN.stopListening();
        if (!mNavTickOn) { mNavTickOn = true; mH.postDelayed(mNavTick, NAV_TICK_MS); }
    }

    // ---- ближний режим (<=200 м до манёвра): дистанцию на HUD считаем сами по скорости машины ----
    // вход: Yango показал <= NEAR_THR_M (по умолчанию 200 м); выход: Yango снова показывает > порог + 60 м (новый манёвр)
    private boolean mNear = false;
    private int     mNearTbt = 0;
    private float   mNearEst = 0f;                   // наша оценка дистанции до манёвра, м (с поправкой)
    private long    mNearLastMs = 0;
    private long    mNearDiffSince = 0;
    private long    mSnapSince = 0;                  // с какого момента Yango стабильно ниже нашей оценки (опыт x_snapdn)
    private int     mNearPrevSrc = -1;           // прошлое значение Yango (для определения нового манёвра и «пересечения» 200 м)
    private int     mNearLastSrc = -1;           // Yango в ближнем режиме: рост = новый манёвр
    public static volatile String NEAR_DBG = "—";   // для экрана статуса
    private long    mZeroSince = 0;              // с какого момента наша оценка дошла до нуля (0 — не в нуле)
    private boolean mDone = false;               // манёвр пройден, ноль выдержан, HUD погашен до НОВОГО манёвра
    private int     mDoneSrc = -1, mDoneTbt = 0; // что показывал Yango в момент гашения (устаревшее значение не должно включать режим снова)
    private long    mDoneDiffSince = 0;
    private static final int HUD_BLANK = -2;     // hudDistance: гасить HUD

    /** Скорость машины, м/с: CAN ГУ (свежая) или скорость из пакета бокса; <0 — нет данных. */
    private float nearSpeedMs() {
        long now = SystemClock.elapsedRealtime();
        if (CanBridge.speedKmh >= 0 && (now - CanBridge.speedMs) < 1500) return CanBridge.speedKmh / 3.6f;
        if (BNAV_SPD >= 0f) return BNAV_SPD;
        return -1f;
    }

    /**
     * Дистанция для HUD. Дальше 200 м — ровно то, что даёт Yango. Ближе 200 м — своё уменьшение по скорости:
     * при входе берём Yango + поправка из настроек (например 200 − 30 = 170), дальше вычитаем пройденный путь
     * (на светофоре скорость 0 — дистанция стоит), следим у Yango только за сменой манёвра (без подстраховок: считаем сами).
     */
    private int hudDistance(int srcD, int tbt, long now) {
        final int NEAR_ENTER_M = NEAR_THR_M;
        final int NEAR_EXIT_M  = NEAR_THR_M + 60;
        if (srcD < 0 || !NEAR_ON) {   // нет дистанции или механизм выключен: отдаём как пришло из Yango
            mNear = false; mNearPrevSrc = -1; mNearLastSrc = -1; mNearDiffSince = 0; mZeroSince = 0; mDone = false;
            if (!NEAR_ON) NEAR_DBG = "выключен (дистанция Yango как есть)";
            return srcD;
        }
        if (mDone) {   // манёвр пройден и ноль выдержан: ждём НОВЫЙ манёвр, устаревший остаток Yango игнорируем
            if (tbt > 0 && mDoneTbt > 0 && tbt != mDoneTbt) { if (mDoneDiffSince == 0) mDoneDiffSince = now; }
            else mDoneDiffSince = 0;
            boolean fresh = srcD > mDoneSrc + 5 || srcD > NEAR_EXIT_M
                    || (mDoneDiffSince != 0 && now - mDoneDiffSince > 1500);
            if (!fresh) { NEAR_DBG = "погашено после манёвра (ждём новый) src=" + srcD; mNearPrevSrc = srcD; return HUD_BLANK; }
            mDone = false; mDoneDiffSince = 0; mNearPrevSrc = -1;
            Log.i(TAG, "near: новый манёвр после гашения src=" + srcD + " tbt=" + tbt);
        }
        if (mNear) {
            float dt = (now - mNearLastMs) / 1000f; mNearLastMs = now;
            float v = nearSpeedMs();
            if (v > 0.3f && dt > 0f && dt < 2f) mNearEst = Math.max(0f, mNearEst - v * dt * (1f + NEAR_COEF_PCT / 100f));
            // смена иконки считается новым манёвром, только если держится >1,5 с (CV может мигать стрелкой)
            if (tbt > 0 && mNearTbt > 0 && tbt != mNearTbt) { if (mNearDiffSince == 0) mNearDiffSince = now; }
            else mNearDiffSince = 0;
            // у Yango в рамках одного манёвра дистанция только убывает: рост >30 м = уже новый манёвр (даже с той же иконкой и <200 м)
            // чем ближе мы к нулю, тем меньший рост считаем новым манёвром: после нуля Yango уже не убывает, и «10/20/50 м» — это следующий манёвр
            boolean zero = mNearEst <= 0.5f;
            int growThr = zero ? 5 : (mNearEst < 30f ? 12 : 30);
            boolean grew = mNearLastSrc >= 0 && srcD > mNearLastSrc + growThr;
            mNearLastSrc = srcD;
            boolean newManeuver = (mNearDiffSince != 0 && now - mNearDiffSince > 1500) || srcD > NEAR_EXIT_M || grew;
            if (newManeuver) { mNear = false; mNearDiffSince = 0; mNearPrevSrc = -1; mZeroSince = 0; Log.i(TAG, "near: выход (новый манёвр) src=" + srcD + " tbt=" + tbt); }
            else if (X_SNAPDN && !zero) {
                // Опыт: Yango уже показывает меньше нашей оценки (ошибка координат/пути) — приравниваемся ВНИЗ, никогда не вверх.
                // Стоим (v<0.3 м/с): Yango выровнялся по GPS, берём при разнице >=3 м; едем: >=8 м (округление Yango, запаздывание экрана
                // даёт только завышенное значение, поэтому безопасно). Должно держаться 0,7 с (защита от ошибки CV), в ноль не подтягиваем (srcD>=5).
                // x_snapmove: на ходу тот же малый порог (3 м) и держим 0,5 с; наша оценка <= Yango — не трогаем
                float vs = nearSpeedMs();
                boolean stopped = NearSnap.stopped(vs);
                int snapOfs = X_SNAPOFS ? HUD_DIST_OFS : 0;   // x_snapofs: цель = Yango + поправка дистанции
                if (NearSnap.candidate(mNearEst, srcD, vs, X_SNAPMOVE, snapOfs)) {
                    if (mSnapSince == 0) mSnapSince = now;
                    if (now - mSnapSince >= NearSnap.holdMs(stopped, X_SNAPMOVE)) {
                        Log.i(TAG, "near: подтяжка к Yango " + Math.round(mNearEst) + " -> " + Math.round(NearSnap.target(srcD, snapOfs)) + " (Yango " + srcD + ")" + (stopped ? " (стоим)" : " (на ходу)"));
                        mNearEst = NearSnap.target(srcD, snapOfs); mSnapSince = 0;
                    }
                } else mSnapSince = 0;
            }
            if (!newManeuver && zero) {
                if (mZeroSince == 0) mZeroSince = now;
                // ноль выдержан, нового манёвра нет: гасим HUD (финиш держит свой «замок», его не трогаем)
                int curTbt = tbt > 0 ? tbt : mNearTbt;
                if (now - mZeroSince >= NEAR_ZERO_S * 1000L && curTbt != NavParsers.TBT_DESTINATION) {
                    mNear = false; mZeroSince = 0; mDone = true; mDoneSrc = srcD; mDoneTbt = curTbt; mDoneDiffSince = 0;
                    Log.i(TAG, "near: ноль выдержан " + NEAR_ZERO_S + " с, гасим HUD src=" + srcD + " tbt=" + curTbt);
                    NEAR_DBG = "погашено после манёвра (ждём новый) src=" + srcD; mNearPrevSrc = srcD;
                    return HUD_BLANK;
                }
            } else if (!newManeuver) mZeroSince = 0;
        }
        if (!mNear && srcD <= NEAR_ENTER_M) {
            mNear = true; mNearTbt = tbt; mNearLastMs = now; mNearDiffSince = 0; mSnapSince = 0; mZeroSince = 0;
            mNearLastSrc = srcD;
            // поправку применяем только если дистанцию вели сверху через 200 м; новый манёвр, уже показанный <=200 м, берём как есть
            boolean crossed = mNearPrevSrc > NEAR_ENTER_M;
            int ofsUsed = crossed ? HUD_DIST_OFS : 0;
            float est = srcD + ofsUsed;
            if (est < 10f) est = Math.min(srcD, 10f);   // поправка не должна обнулять близкий манёвр
            mNearEst = Math.max(0f, est);
            Log.i(TAG, "near: вход src=" + srcD + (crossed ? " поправка=" + HUD_DIST_OFS : " новый манёвр, без поправки") + " -> " + Math.round(mNearEst) + " tbt=" + tbt);
        }
        NEAR_DBG = (mNear ? "ВКЛ" : "выкл") + " src=" + srcD + " оценка=" + Math.round(mNearEst)
                + " v=" + String.format(Locale.US, "%.1f", Math.max(0f, nearSpeedMs()) * 3.6f) + " км/ч поправка=" + HUD_DIST_OFS;
        if (mNear && mNearTbt == 0 && tbt > 0) mNearTbt = tbt;
        mNearPrevSrc = srcD;
        return mNear ? Math.round(mNearEst) : srcD;
    }

    private final Runnable mNavTick = new Runnable() { public void run() {
        try {
            // БОКС: свежайший манёвр из любого источника (уведомление/экран) -> на ГУ
            NavParsers.NavManeuver m = freshestManeuver();
            if (SINK_ON && m != null && m.navigating) sendNav(m);

            // ГУ: скорость от CAN обновляется быстрее фикса GPS — досылаем её на боксе чаще
            if (SRC_ON && "AUTO_CAN".equals(SPEED_SOURCE) && mLastSrcLoc != null
                    && CanBridge.speedKmh >= 0
                    && (SystemClock.elapsedRealtime() - CanBridge.speedMs) < 3000) {
                sendUdp(mLastSrcLoc);
            }

            // ГУ: рисуем / держим финиш / гасим
            if (HUD_OUT && mHudOut != null) {
                // подавляем штатное ведение, чтобы «Карта» не конфликтовала за приборку
                if (mStockGuard == null) { mStockGuard = new StockNavGuard(); mStockGuard.bind(BridgeService.this); }
                if (mStockGuard.isRunning()) mStockGuard.stop(BridgeService.this);

                long now = SystemClock.elapsedRealtime();
                long age = (BNAV_MS == 0) ? Long.MAX_VALUE : (now - BNAV_MS);
                if (age < 4000) {
                    int d = hudDistance(BNAV_DIST, BNAV_TBT, now);
                    if (d == HUD_BLANK) {   // манёвр пройден: пустой экран до нового манёвра
                        mHudOut.clear(); if (mTts != null) mTts.reset();
                        mLastTbt = 0; mLastDist = -1; mLastDest = -1; mFinishLatchUntil = 0;
                    } else {
                    int dest = BNAV_DEST;
                    HudOut.exactNow = X_NEAR1M && mNear;
                    mHudOut.showManeuver(BNAV_TBT, d, dest);
                    mLastTbt = BNAV_TBT; mLastDist = d; mLastDest = dest;
                    mFinishLatchUntil = 0;
                    // «Замок финиша» взводим ТОЛЬКО по явному типу манёвра «вы прибыли» от навигатора,
                    // а не по дистанции до следующего поворота (та регулярно бывает <60м на любом повороте
                    // и ложно срабатывала на кратковременных провалах CV/UDP — баг с миганием «финиш»).
                    if (BNAV_TBT == NavParsers.TBT_DESTINATION)
                        mFinishLatchUntil = now + FINISH_HOLD_S * 1000L;
                    if (TTS_ON && mTts != null) mTts.announce(BNAV_TBT, d);
                    }
                } else {
                    boolean arrived = (mLastTbt == NavParsers.TBT_DESTINATION);
                    if (arrived && mFinishLatchUntil == 0)
                        mFinishLatchUntil = now + FINISH_HOLD_S * 1000L;
                    if (mFinishLatchUntil > now) {
                        mHudOut.showManeuver(NavParsers.TBT_DESTINATION, 0, mLastDest);
                        if (TTS_ON && mTts != null) mTts.announce(NavParsers.TBT_DESTINATION, 0);
                    } else {
                        mHudOut.clear(); mNear = false; mDone = false; mZeroSince = 0; if (mTts != null) mTts.reset();
                        mFinishLatchUntil = 0; mLastTbt = 0; mLastDist = -1; mLastDest = -1;
                    }
                }
            }
            if (mTts != null && (TTS_LIM || TTS_OVER)) {   // лимит/превышение не зависят от озвучки поворотов
                long nowL = SystemClock.elapsedRealtime();
                int lim = (BNAV_LIM_MS != 0 && nowL - BNAV_LIM_MS < 8000) ? BNAV_LIM : 0;
                float kmh = -1f;
                if (CanBridge.speedKmh >= 0 && (nowL - CanBridge.speedMs) < 1500) kmh = CanBridge.speedKmh;   // реальная скорость, без формулы приборки
                else if (BNAV_SPD >= 0f && BNAV_MS != 0 && nowL - BNAV_MS < 4000) kmh = BNAV_SPD * 3.6f;
                int cam = (BNAV_CAM_MS != 0 && nowL - BNAV_CAM_MS < 4000) ? BNAV_CAM : -1;
                mTts.announceLimit(lim, kmh, TTS_LIM, TTS_OVER, TTS_MARGIN, TTS_OVER_GAP, TTS_CAM, cam, TTS_CAM_WIN);
            }
        } catch (Exception ignore) {}
        if (mDiagTickN % 25 == 0 && DEBUG_ON) {   // автоотключение отладки по таймеру работает и при закрытом окне
            long until = mPrefs.getLong(K_DEBUG_UNTIL, 0);
            if (until > 0 && System.currentTimeMillis() > until) disableDebugAll();
        }
        if (++mDiagTickN % 10 == 0 && DEBUG_ON) sendDiag();       // каждые ~2с шлём свой журнал второму устройству (тик теперь 200мс)
        if (mNavTickOn) mH.postDelayed(this, NAV_TICK_MS);
    }};

    private boolean mFinishFixLogged = false;

    /**
     * CV иногда принимает значок финиша за поворот (шаблон финиша схож с другими при дистанции до цели).
     * Перепроверяем по текстовым источникам (хост Car App / уведомление / экранная карточка):
     *  1) источник явно говорит «финиш» (TBT_DESTINATION) -> ставим финиш;
     *  2) остаток пути до цели почти равен дистанции до манёвра (в пределах 60 м, манёвр ближе 500 м) ->
     *     это последний «манёвр» маршрута, т.е. финиш.
     * Возвращает копию: общий ScreenNavReader.last не меняем. Остаток от текстового источника подставляем в копию.
     */
    private NavParsers.NavManeuver fixFinishFromAux(NavParsers.NavManeuver scr, long now) {
        NavParsers.NavManeuver aux = null;
        NavParsers.NavManeuver hst = YangoHost.lastManeuver;
        if (hst != null && hst.navigating && YangoHost.lastManeuverMs != 0 && (now - YangoHost.lastManeuverMs) < 6000) aux = hst;
        NavParsers.NavManeuver ntf = NavNotificationListener.last;
        if (aux == null && ntf != null && ntf.navigating && NavNotificationListener.lastMs != 0 && (now - NavNotificationListener.lastMs) < 6000) aux = ntf;
        NavParsers.NavManeuver acc = NavAccessibilityReader.last;
        if (aux == null && acc != null && acc.navigating && NavAccessibilityReader.lastMs != 0 && (now - NavAccessibilityReader.lastMs) < 6000) aux = acc;
        if (aux == null) return scr;

        int remM = NavParsers.parseDistance(aux.remaining);
        boolean auxFinish = aux.tbt == NavParsers.TBT_DESTINATION;
        boolean lastLeg = scr.distMeters >= 0 && scr.distMeters <= 500 && remM >= 0
                && Math.abs(remM - scr.distMeters) <= 60;
        // CV по полосам: значок мог не определиться (tbt=0) или выбраться неверно (на панели есть и «налево», и «направо») —
        // тогда берём направление из текстового источника, если он его знает
        boolean laneAmbig = scr.tbt == NavParsers.TBT_UNKNOWN
                || (scr.maneuverText != null && scr.maneuverText.startsWith("lane_"));
        boolean borrowTbt = laneAmbig && aux.tbt > 0 && aux.tbt != NavParsers.TBT_DESTINATION;
        if (scr.tbt == NavParsers.TBT_DESTINATION || (!auxFinish && !lastLeg && remM < 0 && !borrowTbt)) return scr;

        NavParsers.NavManeuver c = new NavParsers.NavManeuver();
        c.navigating = scr.navigating; c.distMeters = scr.distMeters; c.tbt = scr.tbt;
        c.maneuverText = scr.maneuverText; c.remaining = !scr.remaining.isEmpty() ? scr.remaining : aux.remaining;
        c.eta = scr.eta; c.duration = scr.duration; c.hasIcon = scr.hasIcon;
        c.sourcePkg = scr.sourcePkg; c.profile = scr.profile + "+aux";
        if (auxFinish || lastLeg) {
            if (!mFinishFixLogged) Log.i(TAG, "finishFix: CV tbt=" + scr.tbt + " -> финиш (aux finish=" + auxFinish
                    + ", остаток=" + remM + " м, до манёвра=" + scr.distMeters + " м, src=" + aux.profile + ")");
            mFinishFixLogged = true;
            c.tbt = NavParsers.TBT_DESTINATION;
        } else {
            mFinishFixLogged = false;
            if (borrowTbt) c.tbt = aux.tbt;
        }
        return c;
    }

    /** Свежайший манёвр из двух источников на боксе: уведомление (фон) + экран (перед. план). */
    /** Выключить отладку и все эксперименты (сбор кадров, журнал приборки). */
    public void disableDebugAll() {
        mPrefs.edit().putBoolean(K_DEBUG, false).putBoolean(K_SCAP, false).putBoolean(K_EXP_TRACE, false)
             .putLong(K_DEBUG_UNTIL, 0).apply();
        HudOut.EXP_TRACE = false;
        DEBUG_ON = false; Dbg.enabled = false; SCAP_ON = false;
        apply();
    }

    private NavParsers.NavManeuver freshestManeuver() {
        long now = System.currentTimeMillis();
        // CV по скриншоту — основной источник, когда панель Yango видна на экране.
        // Если панель свёрнута/перекрыта, last протухает (<3с) и падаем на фоновые ридеры ниже.
        NavParsers.NavManeuver scr = ScreenNavReader.last;
        long scrMs = ScreenNavReader.lastMs;
        if (scr != null && scr.navigating && scrMs != 0 && (now - scrMs) < 3000) return fixFinishFromAux(scr, now);
        NavParsers.NavManeuver ntf = NavNotificationListener.last;
        long ntfMs = NavNotificationListener.lastMs;
        NavParsers.NavManeuver acc = NavAccessibilityReader.last;
        long accMs = NavAccessibilityReader.lastMs;
        boolean ntfOk = ntf != null && ntf.navigating && ntfMs != 0 && (now - ntfMs) < 6000;
        boolean accOk = acc != null && acc.navigating && accMs != 0 && (now - accMs) < 6000;
        NavParsers.NavManeuver hst = YangoHost.lastManeuver;
        long hstMs = YangoHost.lastManeuverMs;
        boolean hstOk = hst != null && hst.navigating && hstMs != 0 && (now - hstMs) < 6000;
        if (hstOk) return carryCvIcon(hst, scr, scrMs, now);   // хост Car App — самый надёжный источник
        if (!ntfOk && !accOk) return null;
        NavParsers.NavManeuver chosen, other; long otherMs;
        if (accOk && (!ntfOk || accMs >= ntfMs)) { chosen = acc; other = ntf; otherMs = ntfMs; }
        else { chosen = ntf; other = acc; otherMs = accMs; }
        // экранная карточка часто без стрелки (направление — иконка): одолжим свежий tbt
        if (chosen.tbt == NavParsers.TBT_UNKNOWN && other != null
                && other.tbt != NavParsers.TBT_UNKNOWN && otherMs != 0 && (now - otherMs) < 15000)
            chosen.tbt = other.tbt;
        return carryCvIcon(chosen, scr, scrMs, now);
    }

    /**
     * Пока поверх Yango открыто окно NavTBox (или любое другое), screencap панель не видит, и манёвр идёт
     * из фоновых источников, у которых нет иконки (tbt=0) — на HUD пропадает стрелка. Если иконки нет, а CV
     * видел панель недавно (<120 с) и дистанция фона не больше последней CV (+30 м допуск на округление,
     * т.е. манёвр тот же, а не новый) — берём стрелку из последнего кадра CV. Возвращает копию.
     */
    private long mCarryBlockedScrMs = -1;   // кадр CV, чья стрелка уже относится к прошлому манёвру
    private int mCarryPrevDist = -1;        // дальность фона на прошлом вызове

    private NavParsers.NavManeuver carryCvIcon(NavParsers.NavManeuver m, NavParsers.NavManeuver scr, long scrMs, long now) {
        if (m == null || m.tbt != NavParsers.TBT_UNKNOWN) { mCarryPrevDist = -1; return m; }
        // дальность фона выросла — начался новый манёвр: стрелка от CV-кадра, снятого до этого, уже чужая
        if (mCarryPrevDist >= 0 && m.distMeters > mCarryPrevDist + 30 && scrMs != 0) {
            mCarryBlockedScrMs = scrMs;
            Log.i(TAG, "cvicon: новый манёвр (" + mCarryPrevDist + " -> " + m.distMeters + " м), старая стрелка сброшена");
        }
        mCarryPrevDist = m.distMeters;
        if (scr == null || !scr.navigating || scrMs == 0) return m;
        if (scrMs == mCarryBlockedScrMs) return m;
        if (now - scrMs > 600000 || scr.tbt <= 0) return m;
        if (m.distMeters < 0 || scr.distMeters < 0 || m.distMeters > scr.distMeters + 30) return m;
        if (m.maneuverText != null && m.maneuverText.toLowerCase(java.util.Locale.ROOT).contains("камер")) return m;
        NavParsers.NavManeuver c = new NavParsers.NavManeuver();
        c.navigating = m.navigating; c.distMeters = m.distMeters; c.tbt = scr.tbt;
        c.maneuverText = m.maneuverText; c.remaining = m.remaining; c.eta = m.eta; c.duration = m.duration;
        c.hasIcon = true; c.sourcePkg = m.sourcePkg; c.profile = m.profile + "+cvicon";
        return c;
    }

    // --- диаг-канал: шлём свой журнал второму устройству, принятое пишем в файл ---
    /** Бокс: отправить кадр экрана на ГУ по TCP (магия JPEG, seq, w, h, len, байты). */
    public void sendFrame(final byte[] jpg, final int seq, final int w, final int h) {
        final java.net.InetAddress hu = mHuAddr;
        if (hu == null || jpg == null) return;
        if (mFrameTx == null) mFrameTx = java.util.concurrent.Executors.newSingleThreadExecutor();
        mFrameTx.execute(new Runnable() { public void run() {
            java.net.Socket sk = null;
            try {
                sk = new java.net.Socket();
                sk.connect(new java.net.InetSocketAddress(hu, PORT_FRAME), 2000);
                java.io.DataOutputStream out = new java.io.DataOutputStream(
                        new java.io.BufferedOutputStream(sk.getOutputStream()));
                out.writeInt(0x4A504547); // 'JPEG'
                out.writeInt(seq); out.writeInt(w); out.writeInt(h); out.writeInt(jpg.length);
                out.write(jpg); out.flush();
                FRAMES_SENT++;
            } catch (Throwable t) {
                SCAP_ERR = "send: " + t;
            } finally { if (sk != null) try { sk.close(); } catch (Throwable ignore) {} }
        }});
    }

    /** ГУ: TCP-приёмник кадров экрана; пишет в files/frames/frameNNNN.jpg (кольцо из 200). */
    private void startFrameRx() {
        if (mFrameOn) return; mFrameOn = true;
        mFrameThread = new Thread(new Runnable() { public void run() {
            try {
                java.io.File dir = new java.io.File(getExternalFilesDir(null), "frames");
                dir.mkdirs(); FRAMES_DIR = dir.getAbsolutePath();
                java.net.ServerSocket srv = new java.net.ServerSocket();
                srv.setReuseAddress(true);
                srv.bind(new java.net.InetSocketAddress(PORT_FRAME));
                mFrameSrv = srv;
                while (mFrameOn) {
                    java.net.Socket c = null;
                    try {
                        c = srv.accept();
                        c.setSoTimeout(5000);
                        java.io.DataInputStream in = new java.io.DataInputStream(
                                new java.io.BufferedInputStream(c.getInputStream()));
                        int magic = in.readInt();
                        if (magic != 0x4A504547) { c.close(); continue; }
                        int seq = in.readInt(); int w = in.readInt(); int h = in.readInt();
                        int len = in.readInt();
                        if (len <= 0 || len > 4000000) { c.close(); continue; }
                        byte[] buf = new byte[len];
                        in.readFully(buf);
                        int idx = FRAMES_RECV % 200;
                        java.io.File f = new java.io.File(dir, String.format(java.util.Locale.US, "frame%04d.jpg", idx));
                        java.io.FileOutputStream fo = new java.io.FileOutputStream(f);
                        fo.write(buf); fo.close();
                        FRAMES_RECV++;
                    } catch (Throwable t) {
                        SCAP_ERR = "recv: " + t;
                    } finally { if (c != null) try { c.close(); } catch (Throwable ignore) {} }
                }
            } catch (Throwable t) { SCAP_ERR = "srv: " + t; mFrameOn = false; }
        }}, "gs8-frame-rx");
        mFrameThread.setDaemon(true);
        mFrameThread.start();
    }

    private void sendDiag() {
        try {
            StringBuilder h = new StringBuilder();
            h.append("=== DIAG ").append(new java.util.Date()).append(" ===\n");
            h.append("роль: ").append(SRC_ON ? "ГУ-источник " : "").append(SINK_ON ? "бокс-приёмник " : "")
             .append("meter=").append(HudOut.hasMeter(this) ? "да" : "нет").append('\n');
            h.append("ХОСТ: ").append(YangoHost.state).append(" perm=").append(YangoHost.permHeld)
             .append(" bound=").append(YangoHost.bound).append(" hs=").append(YangoHost.handshakeOk)
             .append(" nav=").append(YangoHost.navStarted).append(" trips=").append(YangoHost.tripCount).append('\n');
            if (!YangoHost.lastErr.isEmpty()) h.append("ХОСТ err: ").append(YangoHost.lastErr).append('\n');
            h.append(Dbg.tail(120));
            byte[] data = h.toString().getBytes("UTF-8");
            DatagramSocket s = new DatagramSocket();
            java.net.InetAddress hu = mHuAddr;
            if (hu != null) { try { s.send(new DatagramPacket(data, data.length, hu, PORT_DIAG)); } catch (Exception ignore) {} }
            if (PEER != null && !PEER.isEmpty()) { try { s.send(new DatagramPacket(data, data.length, InetAddress.getByName(PEER), PORT_DIAG)); } catch (Exception ignore) {} }
            s.close();
        } catch (Exception ignore) {}
    }

    private void startDiagRx() {
        if (mDiagOn) return; mDiagOn = true;
        mDiagRxThread = new Thread(new Runnable() { public void run() {
            DatagramSocket sock = null;
            try {
                sock = openDatagram(PORT_DIAG); sock.setSoTimeout(2000); mDiagRxSock = sock;
                byte[] buf = new byte[16384];
                while (mDiagOn) {
                    try {
                        DatagramPacket pk = new DatagramPacket(buf, buf.length);
                        sock.receive(pk);
                        writeDiagFile(new String(pk.getData(), 0, pk.getLength(), "UTF-8"));
                        DIAG_RX_CNT++; DIAG_RX_MS = SystemClock.elapsedRealtime();
                    } catch (java.net.SocketTimeoutException te) { /* ждём */ }
                    catch (Exception e) { /* кривой пакет */ }
                }
            } catch (Exception e) { Log.w(TAG, "diagrx: " + e); }
            finally { if (sock != null) { try { sock.close(); } catch (Exception ignore) {} } }
        }}, "navtbox-diagrx");
        mDiagRxThread.start();
    }

    private void writeDiagFile(String s) {
        try {
            java.io.File dir = getExternalFilesDir(null);
            if (dir == null) return;
            java.io.File f = new java.io.File(dir, "remote-diag.txt");
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            w.write(s); w.close();
            DIAG_FILE = f.getAbsolutePath();
        } catch (Exception ignore) {}
    }

    /** Событийный пуш манёвра на ГУ: хост зовёт сразу по приходу Trip. */
    public void pushNavNow() {
        try {
            if (mH == null) return;
            mH.post(new Runnable() { public void run() {
                NavParsers.NavManeuver m = freshestManeuver();
                if (SINK_ON && m != null && m.navigating) sendNav(m);
            }});
        } catch (Exception ignore) {}
    }

    private int mLastLogTbt = Integer.MIN_VALUE;
    private int mLastLogDist = Integer.MIN_VALUE;

    /**
     * Диагностика по просьбе: логируем сырой манёвр (как его реально отдал источник —
     * CV/уведомление/хост) только при смене типа манёвра или заметном скачке дистанции,
     * чтобы поймать несовпадения вида "Yango: финиш 20м" / "HUD: налево 20м" и разобраться
     * с задержкой обновления BNAV_DIST, не заливая logcat на каждый тик.
     */
    private void logManeuverIfChanged(NavParsers.NavManeuver m) {
        boolean tbtChanged = m.tbt != mLastLogTbt;
        boolean distJumped = mLastLogDist == Integer.MIN_VALUE
                || Math.abs(m.distMeters - mLastLogDist) >= 30;
        if (tbtChanged || distJumped) {
            Log.i(TAG, "manRaw: src=" + m.sourcePkg + "/" + m.profile
                    + " tbt=" + m.tbt + " dist=" + m.distMeters
                    + " remain=" + m.remaining + " text=\"" + m.maneuverText + "\"");
            mLastLogTbt = m.tbt;
            mLastLogDist = m.distMeters;
        }
    }

    private void sendNav(NavParsers.NavManeuver m) {
        try {
            logManeuverIfChanged(m);
            int dest = NavParsers.parseDistance(m.remaining);
            int lim = ScreenNavReader.limitKmh();
            int cam = camDistLocal();   // карточка «Камера контроля скорости» в уведомлении Yango: дистанция до камеры
            String msg = String.format(Locale.US, "NV1,%d,%d,%d,%d,%.1f,%d,%d",
                    m.tbt, m.distMeters, dest, m.navigating ? 1 : 0, CAR_SPD > 0 ? CAR_SPD : 0f, lim, cam);
            byte[] data = msg.getBytes("UTF-8");
            DatagramSocket s = new DatagramSocket();
            s.setBroadcast(true);
            // главный путь: напрямую на ГУ (его адрес знаем из входящих GPS-пакетов) —
            // броадкаст бокс->ГУ не доходит, когда бокс сам раздаёт точку доступа
            java.net.InetAddress hu = mHuAddr;
            if (hu != null) {
                try { s.send(new DatagramPacket(data, data.length, hu, PORT_NAV)); } catch (Exception ignore) {}
            }
            // запасные пути
            InetAddress b = broadcastAddr();
            if (b != null) s.send(new DatagramPacket(data, data.length, b, PORT_NAV));
            if (PEER != null && !PEER.isEmpty()) {
                try { s.send(new DatagramPacket(data, data.length, InetAddress.getByName(PEER), PORT_NAV)); }
                catch (Exception ignore) {}
            }
            s.close();
            BNAV_TX++;
        } catch (Exception e) { Log.w(TAG, "navtx: " + e); }
    }

    private void startNavRx() {
        if (mNavRxOn) return;
        mNavRxOn = true;
        mNavRxThread = new Thread(new Runnable() { public void run() {
            DatagramSocket sock = null;
            try {
                sock = openDatagram(PORT_NAV);
                sock.setSoTimeout(2000);
                mNavRxSock = sock;
                byte[] buf = new byte[256];
                while (mNavRxOn) {
                    try {
                        DatagramPacket pk = new DatagramPacket(buf, buf.length);
                        sock.receive(pk);
                        String s = new String(pk.getData(), 0, pk.getLength(), "UTF-8");
                        if (s.startsWith("NV1,")) {
                            String[] f = s.split(",");
                            int nav = (f.length > 4) ? Integer.parseInt(f[4]) : 1;
                            if (nav == 1) {
                                BNAV_TBT  = Integer.parseInt(f[1]);
                                BNAV_DIST = Integer.parseInt(f[2]);
                                BNAV_DEST = Integer.parseInt(f[3]);
                                BNAV_SPD  = (f.length > 5) ? Float.parseFloat(f[5]) : 0f;
                                BNAV_MS   = SystemClock.elapsedRealtime();
                                int lim = (f.length > 6) ? Integer.parseInt(f[6].trim()) : 0;
                                BNAV_LIM = lim; if (lim > 0) BNAV_LIM_MS = BNAV_MS;
                                int cam = (f.length > 7) ? Integer.parseInt(f[7].trim()) : -1;
                                BNAV_CAM = cam; if (cam >= 0) BNAV_CAM_MS = BNAV_MS;
                                BNAV_RX_CNT++;
                            } else {
                                BNAV_MS = 0;   // ведение кончилось -> дадим HUD погаснуть
                            }
                        }
                    } catch (java.net.SocketTimeoutException te) { /* ждём */ }
                    catch (Exception e) { /* кривой пакет — пропускаем */ }
                }
            } catch (Exception e) { Log.w(TAG, "navrx: " + e); }
            finally { if (sock != null) { try { sock.close(); } catch (Exception ignore) {} } }
        }}, "navtbox-navrx");
        mNavRxThread.start();
    }

    private void stopNavRx() {
        mNavRxOn = false;
        if (mNavRxSock != null) { try { mNavRxSock.close(); } catch (Exception ignore) {} }
    }

    private void stopAll() {
        RemoteCfg.stop();
        stopSink(); stopHelloRx(); stopGnss(); releaseLocks();
        mNavTickOn = false; stopNavRx();
        mDiagOn = false; if (mDiagRxSock != null) { try { mDiagRxSock.close(); } catch (Exception ignore) {} }
        if (mHudOut != null) { try { mHudOut.clear(); } catch (Exception ignore) {} }
        if (mStockGuard != null) { try { mStockGuard.unbind(); } catch (Exception ignore) {} mStockGuard = null; }
        if (mTts != null) { try { mTts.shutdown(); } catch (Exception ignore) {} mTts = null; }
        if (CanBridge.listening) { try { CAN.stopListening(); } catch (Exception ignore) {} }
        try { ScreenNavReader.stop(); } catch (Throwable ignore) {}
        mFinishLatchUntil = 0; mLastTbt = 0; mLastDist = -1; mLastDest = -1;
    }

    @Override public void onDestroy() {
        INSTANCE = null;
        try { unregisterReceiver(mNavRx); } catch (Exception ignore) {}
        try { unregisterReceiver(mHookRx); } catch (Exception ignore) {}
        mWatchOn = false;
        if (mOverlay != null) mOverlay.hide();
        stopAll();
        RUNNING = false;
        if (mHt != null) mHt.quitSafely();
        super.onDestroy();
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        // активность убрали из «недавних» — сервис продолжает работать
        super.onTaskRemoved(rootIntent);
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(CH_ID, "GPS мост", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotif() {
        String txt;
        if (SINK_ON) txt = MOCK_ACTIVE ? "Приёмник: MOCK (координаты ГУ)" : "Приёмник: PASS (свой GPS)";
        else if (SRC_ON) txt = "Источник: отдаём GPS" + (PEER.isEmpty() ? " (broadcast)" : " -> " + PEER);
        else txt = "Ожидание";
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? new Notification.Builder(this, CH_ID) : new Notification.Builder(this);
        return b.setContentTitle("GS8-Nav-TBox")
                .setContentText(txt)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    private void notifyUpdate() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotif());
        } catch (Exception ignore) {}
    }
}
