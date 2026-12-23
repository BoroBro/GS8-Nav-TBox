package com.gs8.navtbox;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;

/**
 * Прямая запись фикса ГУ в абстрактный сокет @x7_gps (sdgps HAL) без демона и без root (3.35).
 * Проба 2026-12-22: подключение к @x7_gps удаётся и под uid 2000, и под app-uid с контекстом untrusted_app (SELinux на боксе Permissive).
 * Пишет собственный таймер 1 Гц в отдельном потоке (не блокирует цикл службы): по последнему фиксу ГУ с достройкой позиции вдоль курса. Формат NMEA такой же, как у демона (NmeaBridge.buildNmea).
 */
final class NmeaDirect {
    static final String SOCKET = "x7_gps";
    static final long RETRY_MS = 5000;

    static volatile String state = "не использовался";
    static volatile long written = 0;

    /** Последний фикс ГУ, который отдал NmeaBridge.tick (поле меняется целиком, поэтому читаем без блокировок). */
    private static final class Fix {
        final double lat, lon; final float spd, brg, acc; final int sats; final long fixRt, fixUtcMs;
        Fix(double lat, double lon, float spd, float brg, float acc, int sats, long fixRt, long fixUtcMs) {
            this.lat = lat; this.lon = lon; this.spd = spd; this.brg = brg; this.acc = acc; this.sats = sats; this.fixRt = fixRt; this.fixUtcMs = fixUtcMs;
        }
    }
    private volatile Fix mFix;

    /** Свой ровный таймер 1 Гц (как у демона): шаг записи не зависит от тика службы, нет повторов и пауз. */
    private final ScheduledExecutorService mEx = Executors.newSingleThreadScheduledExecutor(new java.util.concurrent.ThreadFactory() {
        public Thread newThread(Runnable r) { Thread t = new Thread(r, "x7-direct"); t.setDaemon(true); return t; }
    });
    private boolean mStarted = false;
    private LocalSocket mSock;          // только из потока mEx
    private OutputStream mOut;
    private long mLastTryRt = 0;        // только из потока mEx

    /** Принять свежий фикс; запись ведёт собственный таймер, раз в секунду, по последнему фиксу с достройкой позиции. */
    void update(double lat, double lon, float speedMs, float bearing, float accM, int sats, long nowRt, long ageMs, long nowUtcMs) {
        mFix = new Fix(lat, lon, speedMs, bearing, accM, sats, nowRt - ageMs, nowUtcMs - ageMs);
        if (!mStarted) {
            mStarted = true;
            mEx.scheduleAtFixedRate(new Runnable() { public void run() {
                try { tickWrite(); } catch (Throwable t) { state = "ошибка таймера: " + t.getClass().getSimpleName(); }
            }}, 0, 1000, TimeUnit.MILLISECONDS);
        }
    }

    private void tickWrite() {
        Fix f = mFix;
        if (f == null) return;
        long nowRt = android.os.SystemClock.elapsedRealtime();
        long age = nowRt - f.fixRt;
        if (age < 0 || age >= NmeaBridge.STALE_MS) { state = "фикс ГУ устарел, не пишем"; return; }
        double[] p = NmeaBridge.extrapolate(f.lat, f.lon, f.spd, f.brg, age / 1000.0);
        doWrite(NmeaBridge.buildNmea(p[0], p[1], f.spd, f.brg, f.acc, f.sats, f.fixUtcMs + age), nowRt);
    }

    private void doWrite(String nmea, long nowRt) {
        try {
            if (mSock == null) {
                if (mLastTryRt != 0 && nowRt - mLastTryRt < RETRY_MS) return;
                mLastTryRt = nowRt;
                LocalSocket s = new LocalSocket(LocalSocket.SOCKET_STREAM);
                try {
                    s.connect(new LocalSocketAddress(SOCKET, LocalSocketAddress.Namespace.ABSTRACT));
                } catch (Exception e) {
                    try { s.close(); } catch (Exception ignore) {}
                    state = "нет связи с @x7_gps: " + e.getClass().getSimpleName() + ": " + e.getMessage();
                    return;
                }
                mSock = s; mOut = s.getOutputStream();
            }
            mOut.write(nmea.getBytes(StandardCharsets.US_ASCII));
            mOut.flush();
            written++; state = "пишем напрямую в @x7_gps";
        } catch (Exception e) {
            state = "ошибка записи в @x7_gps: " + e.getClass().getSimpleName();
            close();
        }
    }

    private void close() {
        try { if (mSock != null) mSock.close(); } catch (Exception ignore) {}
        mSock = null; mOut = null;
    }

    void shutdown() {
        mEx.shutdownNow();
        close();
        state = "не использовался";
    }
}
