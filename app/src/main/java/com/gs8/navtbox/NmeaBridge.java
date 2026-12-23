package com.gs8.navtbox;

import java.util.Locale;

/**
 * Мост «GPS ГУ → x7_gps» на боксе. Раз в секунду собирает NMEA (GGA+RMC) из свежего фикса ГУ и пишет
 * его прямо в абстрактный сокет @x7_gps (sdgps HAL) через NmeaDirect. Root и отдельный демон не нужны.
 * (До 3.41 был ещё путь через root-демон gpsbridge по UDP 127.0.0.1:50506, убран.)
 * Схема: docs/nmea-bridge.md.
 */
public final class NmeaBridge {
    public static final long STALE_MS = 3000;
    public static final float MAX_ACC_M = 25f;
    public static final int MIN_SATS = 4;

    /** Какую скорость класть в RMC (настройка nmea_spd). По умолчанию как раньше. */
    public static final int SPD_AS_IS = 0;     // скорость пакета ГУ после сглаживания и поправок (CAR_SPD)
    public static final int SPD_CAN = 1;       // истинная скорость CAN (608), без сглаживания; нет свежей CAN: как AS_IS
    public static final int SPD_CLUSTER = 2;   // CAN по таблице приборки (20->24, 60->66, 100->107), целые км/ч
    public static final long CAN_FRESH_MS = 2000;

    // статус для UI
    public static volatile long sent = 0;
    public static volatile long lastSentRt = 0;     // elapsedRealtime последней отправки
    public static volatile String state = "выключен";
    public static volatile double lastLat = 0, lastLon = 0;   // что ушло последним (для диагностики источника gps-провайдера)
    public static volatile String spdNote = "";      // какая скорость ушла последней (для статуса)

    /**
     * Скорость (м/с) для датаграммы. canMs, canAgeMs: последняя скорость, которую ГУ пометил как CAN (-1: не было).
     * Курс не трогаем: на скорость он не влияет. Если ГУ уже применило «как на приборке» (x_icmspd на ГУ),
     * режим CLUSTER применять нельзя, иначе поправка удвоится.
     */
    public static float pickSpeed(int mode, float carSpd, float canMs, long canAgeMs) {
        if (mode != SPD_CAN && mode != SPD_CLUSTER) return carSpd;
        if (canMs < 0 || canAgeMs < 0 || canAgeMs >= CAN_FRESH_MS) return carSpd;
        if (mode == SPD_CAN) return canMs;
        return (int) CanBridge.clusterKmh(canMs * 3.6f) / 3.6f;
    }

    /** Годен ли фикс ГУ для моста: свежий, точный, достаточно спутников (число должно быть известно). */
    public static boolean eligible(long ageMs, float accM, int sats) {
        return ageMs >= 0 && ageMs < STALE_MS && accM > 0 && accM <= MAX_ACC_M && sats >= MIN_SATS;
    }

    /** Причина, по которой фикс не годен (для статуса); null, если годен. */
    public static String reject(long ageMs, float accM, int sats) {
        if (ageMs < 0) return "ГУ ещё не слал координат";
        if (ageMs >= STALE_MS) return "данные ГУ устарели, молчим";
        if (!(accM > 0) || accM > MAX_ACC_M) return "точность ГУ хуже " + (int) MAX_ACC_M + " м, молчим";
        if (sats < MIN_SATS) return "мало спутников ГУ, молчим";
        return null;
    }

    /** Пара GGA+RMC (формат как у прежнего демона gpsbridge). */
    public static String buildNmea(double lat, double lon, float speedMs, float bearing, float accM, int sats, long utcMs) {
        java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"), Locale.US);
        c.setTimeInMillis(utcMs);
        int cs = (int) ((utcMs % 1000) / 10);
        String la = ddmm(lat, true), lo = ddmm(lon, false);
        char nh = lat >= 0 ? 'N' : 'S', eh = lon >= 0 ? 'E' : 'W';
        double hdop = Math.min(9.9, Math.max(0.8, accM / 5.0));
        int sv = Math.min(99, sats);
        float brg = bearing % 360f; if (brg < 0) brg += 360f;
        String t = String.format(Locale.US, "%02d%02d%02d.%02d", c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE), c.get(java.util.Calendar.SECOND), cs);
        String gga = String.format(Locale.US, "$GPGGA,%s,%s,%c,%s,%c,1,%02d,%.1f,0.0,M,0.0,M,,*", t, la, nh, lo, eh, sv, hdop);
        String rmc = String.format(Locale.US, "$GPRMC,%s,A,%s,%c,%s,%c,%.1f,%.1f,%02d%02d%02d,,,A*", t, la, nh, lo, eh,
            Math.max(0f, speedMs) * 1.943844, brg, c.get(java.util.Calendar.DAY_OF_MONTH), c.get(java.util.Calendar.MONTH) + 1, c.get(java.util.Calendar.YEAR) % 100);
        return gga + String.format(Locale.US, "%02X", checksum(gga)) + "\r\n" + rmc + String.format(Locale.US, "%02X", checksum(rmc)) + "\r\n";
    }
    static int checksum(String s) { int c = 0; for (int i = 1; i < s.length() && s.charAt(i) != '*'; i++) c ^= s.charAt(i); return c; }
    private static String ddmm(double v, boolean lat) {
        v = Math.abs(v);
        int deg = (int) v; double min = (v - deg) * 60.0;
        if (min >= 59.99999) { min = 0; deg++; }
        return String.format(Locale.US, lat ? "%02d%08.5f" : "%03d%08.5f", deg, min);
    }

    private NmeaDirect mDirect;
    public static volatile String route = "—";

    /** Вызывать раз в секунду. Возвращает true, если датаграмма отправлена. */
    public boolean tick(boolean enabled, double lat, double lon, float speedMs, float bearing,
                        float accM, int sats, long ageMs, long nowRt, long nowUtcMs) {
        if (!enabled) { state = "выключен"; route = "—"; close(); return false; }
        String why = reject(ageMs, accM, sats);
        if (why != null) { state = why; return false; }
        if (mDirect == null) mDirect = new NmeaDirect();
        mDirect.write(buildNmea(lat, lon, speedMs, bearing, accM, sats, nowUtcMs - ageMs), nowRt);
        sent++; lastSentRt = nowRt; lastLat = lat; lastLon = lon;
        route = "напрямую в @x7_gps: " + NmeaDirect.state;
        state = "шлём фикс ГУ в @x7_gps";
        return true;
    }

    public void close() {
        if (mDirect != null) { mDirect.shutdown(); mDirect = null; }
    }
}
