package com.gs8.navtbox;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Прямая запись фикса ГУ в абстрактный сокет @x7_gps (sdgps HAL) без root и без демона (3.35; единственный путь с 3.41).
 * Проба 2026-12-22: подключение к @x7_gps удаётся и под uid 2000, и под app-uid с контекстом untrusted_app (SELinux на боксе Permissive).
 * Пишем из отдельного потока, чтобы не блокировать цикл службы. Формат NMEA: NmeaBridge.buildNmea.
 */
final class NmeaDirect {
    static final String SOCKET = "x7_gps";
    static final long RETRY_MS = 5000;

    static volatile String state = "не использовался";
    static volatile long written = 0;

    private final ExecutorService mEx = Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
        public Thread newThread(Runnable r) { Thread t = new Thread(r, "x7-direct"); t.setDaemon(true); return t; }
    });
    private LocalSocket mSock;          // только из потока mEx
    private OutputStream mOut;
    private long mLastTryRt = 0;        // только из потока mEx
    private volatile boolean mBusy = false;

    /** Поставить запись в очередь; если предыдущая ещё не закончилась, эту пропускаем (фикс устареет через секунду). */
    void write(final String nmea, final long nowRt) {
        if (mBusy) return;
        mBusy = true;
        mEx.execute(new Runnable() { public void run() {
            try { doWrite(nmea, nowRt); } finally { mBusy = false; }
        }});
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
        mEx.execute(new Runnable() { public void run() { close(); } });
        state = "не использовался";
    }
}
