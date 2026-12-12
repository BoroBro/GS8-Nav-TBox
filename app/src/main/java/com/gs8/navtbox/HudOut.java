package com.gs8.navtbox;

import android.content.Context;
import android.util.Log;

import java.lang.reflect.Method;

import dalvik.system.DexClassLoader;

/**
 * Вывод манёвра на приборку/HUD (сторона ГУ). Грузит родные классы штатного
 * MeterController и вызывает его MapBus — кадр строит заводской код, формат гарантирован.
 * Проверено: обычное /data-приложение без рута доходит до MCU-HAL (permissive SELinux).
 *
 * Цепочка: new MapBus() -> MeterCanBus.getCanBus() -> CanProxy.sendCanDataToMcu -> MCU.
 * Значения полей — см. docs/cluster-hud.md (sendNaviSt/IconTBT/Dist/DistUnit, таблица MapIcon).
 */
public class HudOut {

    public static final String TAG = "GS8HudOut";
    private static final String MC_PKG  = "com.zhonghong.meter";
    private static final String MC_APK  = "/system/priv-app/MeterController/MeterController.apk";
    private static final String CLS_MAPBUS = "com.zhonghong.meter.bridge.MapBus";

    public static volatile boolean available = false;   // MeterController есть и MapBus поднялся
    public static volatile String  status = "не инициализирован";
    public static volatile int     sent = 0;

    private Object mBus;
    private Method mSt, mRoad, mUnit, mDist, mIcon, mDestUnit, mDestDist;
    private boolean mNavOn = false;

    /** Есть ли на этом устройстве штатный MeterController (то есть это ГУ). */
    public static boolean hasMeter(Context ctx) {
        try { ctx.getPackageManager().getPackageInfo(MC_PKG, 0); return true; }
        catch (Exception e) { return false; }
    }

    /** Ленивая инициализация MapBus. true — готов выводить. */
    public synchronized boolean init(Context ctx) {
        if (mBus != null) return true;
        try {
            DexClassLoader dcl = new DexClassLoader(MC_APK,
                    ctx.getApplicationContext().getCodeCacheDir().getAbsolutePath(), null,
                    HudOut.class.getClassLoader());
            Class<?> mb = dcl.loadClass(CLS_MAPBUS);
            mBus = mb.getConstructor().newInstance();
            mSt       = mb.getMethod("sendNaviSt", int.class);
            mRoad     = mb.getMethod("sendRoadChangeFlag", int.class);
            mUnit     = mb.getMethod("sendNaviDistUnit", int.class);
            mDist     = mb.getMethod("sendNaviDist", int.class);
            mIcon     = mb.getMethod("sendNaviIconTBT", int.class);
            try { mDestUnit = mb.getMethod("sendMaviDestDistUnit", int.class); } catch (Throwable ignore) {}
            try { mDestDist = mb.getMethod("sendNaviDestDistInfo", int.class); } catch (Throwable ignore) {}
            available = true;
            status = "MapBus готов";
            Log.i(TAG, "MapBus инициализирован");
            return true;
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            available = false;
            status = "ошибка init: " + c;
            Log.w(TAG, "init", t);
            return false;
        }
    }

    // --- отправка только при изменении (приборка сама ведёт отсчёт между кадрами) ---
    private static final long KEEPALIVE_MS = 5000;   // раз в 5 с повторяем всё, на случай потери кадра MCU
    private int mLastTbtSent = -1, mLastDistSent = -1, mLastDestSent = -1;
    private int mLastUnitSent = -1, mLastDestUnitSent = -1;
    private long mLastFullMs = 0;

    /** Шаг квантования значения: чем ближе манёвр, тем точнее; вдали — реже. */
    private static int quant(int v) {
        if (v <= 300) return Math.round(v / 10f) * 10;
        if (v <= 1000) return Math.round(v / 50f) * 50;
        return v;   // >1 км уже округлено до 100 м в scaledDist
    }

    /** Нарисовать манёвр. distMeters<0 — только статус/иконка. destMeters<0 — не трогаем.
     *  Вызывается часто, но в CAN уходит только изменившееся (см. mLast*Sent). */
    public synchronized void showManeuver(int tbt, int distMeters, int destMeters) {
        if (mBus == null) return;
        try {
            long now = android.os.SystemClock.elapsedRealtime();
            boolean full = !mNavOn || (now - mLastFullMs) >= KEEPALIVE_MS;
            if (full) {
                mSt.invoke(mBus, 3);             // навигация идёт
                mRoad.invoke(mBus, 0);
                mLastFullMs = now;
                mLastTbtSent = -1; mLastDistSent = -1; mLastDestSent = -1;
                mLastUnitSent = -1; mLastDestUnitSent = -1;
            }
            int writes = 0;
            if (distMeters >= 0) {
                int unit = distMeters <= 1000 ? 1 : 2;
                int val = quant(scaledDist(distMeters));
                if (unit != mLastUnitSent) { mUnit.invoke(mBus, unit); mLastUnitSent = unit; writes++; }
                if (val != mLastDistSent)  { mDist.invoke(mBus, val);  mLastDistSent = val;  writes++; }
            }
            if (tbt > 0 && tbt != mLastTbtSent) { mIcon.invoke(mBus, tbt); mLastTbtSent = tbt; writes++; }
            if (destMeters >= 0 && mDestDist != null) {
                int unit = destMeters <= 1000 ? 1 : 2;
                int val = quant(scaledDist(destMeters));
                if (mDestUnit != null && unit != mLastDestUnitSent) { mDestUnit.invoke(mBus, unit); mLastDestUnitSent = unit; writes++; }
                if (val != mLastDestSent) { mDestDist.invoke(mBus, val); mLastDestSent = val; writes++; }
            }
            mNavOn = true;
            if (writes > 0 || full) {
                sent++;
                status = "манёвр: tbt=" + tbt + " " + distMeters + "м -> unit="
                        + (distMeters <= 1000 ? 1 : 2) + " val=" + scaledDist(distMeters) + " (отправок " + sent + ")";
            }
        } catch (Throwable t) {
            Log.w(TAG, "show", t);
            status = "ошибка show: " + t;
        }
    }

    /**
     * Значение поля дистанции для sendNaviDist / sendNaviDestDistInfo.
     * <=1000 м: единицы «метры», значение в метрах.
     * >1000 м: единицы «км», значение в метрах (HUD сам делит на 1000: 12000 -> "12,0 км").
     * Наблюдение 2026-12-12 на HUD: отправка meters/10 давала 6 км -> "0,6", 12 км -> "1,2",
     * т.е. делить на 10 для км не нужно. Множитель вынесен в KM_DIV на случай, если приборка
     * и HUD читают поле по-разному (ранее на приборке сырые метры дали x10: "1290" -> "12,9").
     */
    static final int KM_DIV = 1;

    private static int scaledDist(int meters) {
        if (meters <= 1000) return meters;
        // источник отдаёт не круглые значения (11998 вместо 12000) — для км округляем до 100 м
        int rounded = Math.round(meters / 100f) * 100;
        return Math.round(rounded / (float) KM_DIV);
    }

    /** Погасить вывод (ведение завершено). */
    public synchronized void clear() {
        if (mBus == null || !mNavOn) return;
        try { mSt.invoke(mBus, 4); mNavOn = false; mLastFullMs = 0; status = "погашено"; }
        catch (Throwable t) { Log.w(TAG, "clear", t); }
    }
}
