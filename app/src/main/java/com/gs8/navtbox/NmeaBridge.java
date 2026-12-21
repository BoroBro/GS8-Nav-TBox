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
 * Демон gpsbridge (root, ставится отдельно и вручную) превращает её в NMEA GGA+RMC в /dev/socket/x7_gps.
 * Само приложение ничего не пишет в систему и root не использует. Пока демона нет, датаграммы просто уходят в пустоту.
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

    /** Вызывать раз в секунду. Возвращает true, если датаграмма отправлена. */
    public boolean tick(boolean enabled, double lat, double lon, float speedMs, float bearing,
                        float accM, int sats, long ageMs, long nowRt, long nowUtcMs) {
        if (!enabled) { state = "выключен"; close(); return false; }
        String why = reject(ageMs, accM, sats);
        if (why != null) { state = why; return false; }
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
    }
}
