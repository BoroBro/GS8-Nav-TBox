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
    private static final long KEEPALIVE_MS = 1000;   // раз в 1 с повторяем всё (раньше слали каждые 200 мс), на случай потери кадра MCU
    private int mLastTbtSent = -1, mLastDistSent = -1, mLastDestSent = -1;
    private int mLastUnitSent = -1, mLastDestUnitSent = -1;
    private long mLastFullMs = 0;

    /** Шаг квантования значения: чем ближе манёвр, тем точнее; вдали — реже. */
    private static int quant(int v) {
        if (v <= 300) return Math.round(v / 10f) * 10;
        if (v <= 1000) return Math.round(v / 50f) * 50;
        return v;   // >1 км уже округлено до 100 м в scaledDist
    }

    // близкий манёвр: ниже порога holdBelowM по данным Yango ГУ сама ведёт отсчёт — дистанцию больше не трогаем
    /** Порог, м: 0 = выкл, 200 / 1000 — ниже него шлём дистанцию один раз и ждём смены манёвра (тест). */
    public static volatile int holdBelowM = 0;   // по умолчанию выкл: при развороте на 200 м приборка сама не считала
    private boolean mNearHold = false;
    private int mHoldTbt = -1;
    private long mZeroSinceMs = 0;
    private int mIconShown = 0;   // последняя реально отправленная иконка (не сбрасывается keep-alive)

    /** Нарисовать манёвр. distMeters<0 — только статус/иконка. destMeters<0 — не трогаем.
     *  srcMeters — дистанция «как есть» от Yango (без нашей экстраполяции и поправки), для режима «ниже 200 м».
     *  Вызывается часто, но в CAN уходит только изменившееся (см. mLast*Sent). Единицы всегда уходят
     *  вместе со значением дистанции: приборка/HUD, судя по замерам, трактуют значение по последним единицам. */
    public synchronized void showManeuver(int tbt, int distMeters, int destMeters, int srcMeters) {
        if (mBus == null) return;
        try {
            long now = android.os.SystemClock.elapsedRealtime();
            boolean full = !mNavOn || (now - mLastFullMs) >= KEEPALIVE_MS;
            if (mNearHold && tbt != mHoldTbt) mNearHold = false;   // новый манёвр
            if (holdBelowM <= 0 || srcMeters > holdBelowM + 60) mNearHold = false;   // гистерезис +60 м: снова обновляем, если дистанция выросла
            if (full) {
                mSt.invoke(mBus, 3);             // навигация идёт
                mRoad.invoke(mBus, 0);
                mLastFullMs = now;
                mLastTbtSent = -1; mLastDistSent = -1; mLastDestSent = -1;
                mLastUnitSent = -1; mLastDestUnitSent = -1;
            }
            int writes = 0;
            boolean hold = holdBelowM > 0 && mNearHold && srcMeters >= 0 && srcMeters <= holdBelowM + 60;
            if (distMeters >= 0 && !hold) {
                int unit = distMeters <= 1000 ? 1 : 2;
                int val = quant(scaledDist(distMeters));
                if (unit != mLastUnitSent || val != mLastDistSent) {
                    mUnit.invoke(mBus, unit); mDist.invoke(mBus, val);   // всегда парой
                    mLastUnitSent = unit; mLastDistSent = val; writes++;
                }
                if (holdBelowM > 0 && srcMeters >= 0 && srcMeters <= holdBelowM) { mNearHold = true; mHoldTbt = tbt; }   // отправили ближнее значение — дальше ГУ считает сама
            }
            // иконка: как у штатной «Карты», неизвестный манёвр (tbt=0) тоже отправляем — иначе остаётся
            // иконка прошлого манёвра (глюк: после разворота висел разворот). Ноль от CV может мигать,
            // поэтому гасим иконку только если ноль держится больше 1,5 с.
            if (tbt > 0) mZeroSinceMs = 0;
            else if (mZeroSinceMs == 0) mZeroSinceMs = now;
            boolean sendIcon = tbt > 0 ? tbt != mLastTbtSent
                    : (mIconShown > 0 && now - mZeroSinceMs >= 1500);
            if (sendIcon) { mIcon.invoke(mBus, tbt); mLastTbtSent = tbt; mIconShown = tbt; writes++; }
            if (destMeters >= 0 && mDestDist != null) {
                int unit = destMeters <= 1000 ? 1 : 2;
                int val = quant(scaledDist(destMeters));
                if (unit != mLastDestUnitSent || val != mLastDestSent) {
                    if (mDestUnit != null) mDestUnit.invoke(mBus, unit);
                    mDestDist.invoke(mBus, val);
                    mLastDestUnitSent = unit; mLastDestSent = val; writes++;
                }
            }
            mNavOn = true;
            if (writes > 0 || full) {
                sent++;
                status = "манёвр: tbt=" + tbt + " " + distMeters + "м -> unit="
                        + (distMeters <= 1000 ? 1 : 2) + " val=" + scaledDist(distMeters)
                        + (hold ? " [ГУ считает сама]" : "") + " (отправок " + sent + ")";
            }
        } catch (Throwable t) {
            Log.w(TAG, "show", t);
            status = "ошибка show: " + t;
        }
    }

    /** Совместимость: без исходной дистанции Yango режим «ниже 200 м» не включается. */
    public synchronized void showManeuver(int tbt, int distMeters, int destMeters) {
        showManeuver(tbt, distMeters, destMeters, -1);
    }

    /** ТЕСТ шкалы: отправить конкретную пару (единицы, значение) в поле дистанции манёвра. */
    public synchronized String testDist(int unit, int val) {
        if (mBus == null) return "MapBus не готов";
        try {
            mSt.invoke(mBus, 3); mRoad.invoke(mBus, 0);
            mUnit.invoke(mBus, unit); mDist.invoke(mBus, val);
            mNavOn = true; mLastUnitSent = -1; mLastDistSent = -1; mLastFullMs = 0;
            return "тест: unit=" + unit + " val=" + val;
        } catch (Throwable t) { return "ошибка теста: " + t; }
    }

    /**
     * Значение поля дистанции для sendNaviDist / sendNaviDestDistInfo.
     * <=1000 м: единицы «метры», значение в метрах.
     * >1000 м: единицы «км». Эмпирика с приборки/HUD (отправка м/10, 2026-12-12):
     *   1,4 км -> 140 -> "1,4"; 2,9 км -> 290 -> "2,9" (верно); 3 км -> 300 -> "0,3"; 4 км -> 400 -> "0,4"; 5 км -> 500 -> "0,5"; 7 км -> 700 -> "0,7"; 12 км -> 1200 -> "1,2".
     * То есть малые значения читаются как сотые доли км, а большие (>= порога где-то между
     * 140 и 700) — как метры/1000. Поэтому: ниже KM_SWITCH_M шлём м/10 (сотые км), с KM_SWITCH_M
     * и выше — сырые метры. Точный порог не измерен: проверить 2-5 км и подвинуть KM_SWITCH_M.
     * Выше 1 км округляем до 100 м (Yango отдаёт круглые значения, лишнее даёт экстраполяция).
     */
    static final int KM_SWITCH_M = 3000;

    private static int scaledDist(int meters) {
        if (meters <= 1000) return meters;
        int rounded = Math.round(meters / 100f) * 100;
        return rounded < KM_SWITCH_M ? Math.round(rounded / 10f) : rounded;
    }

    /** Погасить вывод (ведение завершено). */
    public synchronized void clear() {
        if (mBus == null || !mNavOn) return;
        try { mSt.invoke(mBus, 4); mNavOn = false; mLastFullMs = 0; mIconShown = 0; status = "погашено"; }
        catch (Throwable t) { Log.w(TAG, "clear", t); }
    }
}
