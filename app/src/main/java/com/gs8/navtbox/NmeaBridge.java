package com.gs8.navtbox;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Экспериментальный мост «GPS ГУ → x7_gps» на боксе (только отправитель, v3.23).
 * NavTBox шлёт раз в секунду UDP-строку на 127.0.0.1:50506:
 *   lat,lon,speed_ms,bearing_deg,acc_m,sats,utc_ms
 * Два пути: (1) без root, по умолчанию: приложение само пишет NMEA в @x7_gps (NmeaDirect); (2) если на боксе стоит необязательный root-демон gpsbridge
 * (держит UDP 50506), фикс уходит ему, он главный и пишет ровным 1 Гц. Автоопределение по занятому порту. Приложение root не использует.
 * Схема: docs/nmea-bridge.md.
 */
public final class NmeaBridge {
    public static final int PORT = 50506;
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

    private DatagramSocket mSock;
    private InetAddress mAddr;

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

    /** Строка датаграммы (без перевода строки). Десятичная точка всегда «.». */
    public static String format(double lat, double lon, float speedMs, float bearing, float accM, int sats, long utcMs) {
        return String.format(Locale.US, "%.6f,%.6f,%.2f,%.1f,%.1f,%d,%d", lat, lon, Math.max(0f, speedMs), bearing, accM, sats, utcMs);
    }

    /** Позиция через dtSec секунд движения с постоянной скоростью вдоль курса (плоская модель, для dt до нескольких секунд). */
    public static double[] extrapolate(double lat, double lon, float speedMs, float bearing, double dtSec) {
        if (!(speedMs > 0.5f) || !(dtSec > 0)) return new double[]{lat, lon};
        double d = speedMs * Math.min(dtSec, 3.0), br = Math.toRadians(bearing);
        double dLat = d * Math.cos(br) / 111320.0;
        double dLon = d * Math.sin(br) / (111320.0 * Math.max(0.01, Math.cos(Math.toRadians(lat))));
        return new double[]{lat + dLat, lon + dLon};
    }

    /** Пара GGA+RMC по тому же правилу, что в демоне gpsbridge.c (build_nmea). */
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

    /** Есть ли на этом устройстве демон gpsbridge: он держит UDP 127.0.0.1:50506. Если порт свободен, демона нет. Проверка раз в 5 с. */
    private boolean daemonPresent(long nowRt) {
        if (nowRt - mDaemonChkRt < 5000 && mDaemonChkRt != 0) return mDaemon;
        mDaemonChkRt = nowRt;
        try {
            java.net.DatagramSocket probe = new java.net.DatagramSocket(new java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT));
            probe.close();
            mDaemon = false;
        } catch (java.net.BindException e) { mDaemon = true; }
        catch (Exception e) { mDaemon = true; }
        return mDaemon;
    }
    private long mDaemonChkRt = 0;
    private boolean mDaemon = false;
    private NmeaDirect mDirect;
    /** Писать в x7_gps напрямую, когда демона нет (настройка nmea_direct, по умолчанию вкл.). Статус: NmeaBridge.route. */
    public static volatile boolean DIRECT = true;
    public static volatile String route = "—";

    /** Вызывать раз в секунду. Возвращает true, если датаграмма отправлена. */
    public boolean tick(boolean enabled, double lat, double lon, float speedMs, float bearing,
                        float accM, int sats, long ageMs, long nowRt, long nowUtcMs) {
        if (!enabled) { state = "выключен"; route = "—"; close(); return false; }
        String why = reject(ageMs, accM, sats);
        if (why != null) { state = why; return false; }
        if (DIRECT && !daemonPresent(nowRt)) {
            // демона нет: пишем в @x7_gps сами, без root
            if (mDirect == null) mDirect = new NmeaDirect();
            mDirect.update(lat, lon, speedMs, bearing, accM, sats, nowRt, ageMs, nowUtcMs);
            sent++; lastSentRt = nowRt; lastLat = lat; lastLon = lon;
            route = "напрямую в @x7_gps, без root (демона нет): " + NmeaDirect.state;
            state = "шлём фикс ГУ напрямую в @x7_gps";
            return true;
        }
        route = mDaemon ? "через root-демон gpsbridge (UDP, он главный)" : "через UDP (прямая запись выключена)";
        try {
            if (mSock == null) { mSock = new DatagramSocket(); mAddr = InetAddress.getByName("127.0.0.1"); }
            byte[] b = format(lat, lon, speedMs, bearing, accM, sats, nowUtcMs - ageMs).getBytes(StandardCharsets.US_ASCII);
            mSock.send(new DatagramPacket(b, b.length, mAddr, PORT));
            sent++; lastSentRt = nowRt; lastLat = lat; lastLon = lon; state = "шлём фикс ГУ на 127.0.0.1:" + PORT;
            return true;
        } catch (Exception e) {
            state = "ошибка отправки: " + e.getClass().getSimpleName();
            close();
            return false;
        }
    }

    public void close() {
        if (mSock != null) { try { mSock.close(); } catch (Exception ignore) {} mSock = null; }
        if (mDirect != null) { mDirect.shutdown(); mDirect = null; }
    }
}
