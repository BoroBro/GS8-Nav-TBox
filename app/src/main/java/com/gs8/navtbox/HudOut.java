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
    private Method mCurRoad, mNextRoad, mHours, mMinutes;   // опыты приборки (A–C), см. docs/icm-experiments.md

    /** Опыты вывода на экран приборки (выкл. по умолчанию, включаются только при отладке). Только штатные поля MapBus. */
    public static volatile boolean EXP_STATUS2 = false;   // A: статус навигации 2, затем 3 (как setMapStatus штатной «Карты»)
    public static volatile boolean EXP_ROAD    = false;   // B: названия текущей/следующей дороги (кадр 0x38F), тестовый текст
    public static volatile boolean EXP_ETA     = false;   // C: время до цели (0x339), оценка по дистанции при 40 км/ч
    public static volatile boolean EXP_LATIN   = false;   // D: названия дорог латиницей (проверка кириллицы); включает передачу названий
    public static volatile boolean EXP_ST1     = false;   // E: статус навигации 1 («подключено», как updateNaviConnStateChange) перед 2/3
    public static volatile boolean EXP_TRACE   = false;   // F: журнал реакции приборки (кадры ICM) в icmtrace.txt, см. CanBridge
    private int mLastEtaMin = -1;
    private long mExtrasMs = 0;

    /** Включён ли хоть один опыт, который что-то шлёт (F — только чтение, не считается). */
    public static boolean expAny() { return EXP_STATUS2 || EXP_ROAD || EXP_LATIN || EXP_ETA || EXP_ST1; }

    /**
     * Опыты БЕЗ манёвров NavTBox: настройка «манёвры на HUD» выключена, ведёт штатная «Карта» (она сама шлёт иконку,
     * дистанцию и статус). Мы не трогаем иконку/дистанцию, не гасим вывод и не останавливаем «Карту», только раз в 3 с
     * дописываем свои тестовые поля: статусы 1/2/3, названия дорог, время до цели (фиксированные 1 ч 23 мин).
     */
    public synchronized void showExtrasOnly() {
        if (mBus == null) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - mExtrasMs < 3000) return;
        mExtrasMs = now;
        try {
            if (EXP_ST1) mSt.invoke(mBus, 1);
            if (EXP_STATUS2) mSt.invoke(mBus, 2);
            if (EXP_ST1 || EXP_STATUS2) mSt.invoke(mBus, 3);
            if (EXP_ROAD || EXP_LATIN) {
                if (mCurRoad != null)  mCurRoad.invoke(mBus, EXP_LATIN ? "AB" : "ТЕ");
                if (mNextRoad != null) mNextRoad.invoke(mBus, EXP_LATIN ? "CD" : "СТ");
            }
            if (EXP_ETA && mMinutes != null && mHours != null) { mMinutes.invoke(mBus, 23); mHours.invoke(mBus, 1); }
            if (EXP_TRACE) CanBridge.traceMark("TX-EXTRAS st1=" + EXP_ST1 + " st2=" + EXP_STATUS2 + " road=" + (EXP_ROAD || EXP_LATIN)
                    + (EXP_LATIN ? "(lat)" : "") + " eta=" + EXP_ETA);
            status = "опыты без манёвров: отправлено";
        } catch (Throwable t) { Log.w(TAG, "extras", t); status = "ошибка опытов: " + t; }
    }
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
            try { mCurRoad  = mb.getMethod("sendCurrentRoadName", String.class); } catch (Throwable ignore) {}
            try { mNextRoad = mb.getMethod("sendNextRoadName", String.class); } catch (Throwable ignore) {}
            try { mMinutes  = mb.getMethod("sendNaviMinitue", int.class); } catch (Throwable ignore) {}
            try { mHours    = mb.getMethod("sendNaviHours", int.class); } catch (Throwable ignore) {}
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
    /** Опыт: в ближнем режиме отдавать дистанцию с шагом 1 м (как штатная «Карта»), а не 10 м. Ставит BridgeService. */
    public static volatile boolean exactNow = false;

    private static int quant(int v) {
        if (v <= 1000) return exactNow ? v : Math.round(v / 10f) * 10;
        return v;   // >1 км уже округлено до 10 м в scaledDist
    }

    private long mZeroSinceMs = 0;
    private int mIconShown = 0;   // последняя реально отправленная иконка (не сбрасывается keep-alive)

    /** Нарисовать манёвр. distMeters<0 — только статус/иконка. destMeters<0 — не трогаем.
     *  Вызывается часто, но в CAN уходит только изменившееся (см. mLast*Sent). Единицы всегда уходят
     *  вместе со значением дистанции: приборка/HUD, судя по замерам, трактуют значение по последним единицам. */
    public synchronized void showManeuver(int tbt, int distMeters, int destMeters) {
        if (mBus == null) return;
        try {
            long now = android.os.SystemClock.elapsedRealtime();
            boolean full = !mNavOn || (now - mLastFullMs) >= KEEPALIVE_MS;
            if (full) {
                if (EXP_ST1 && !mNavOn) mSt.invoke(mBus, 1);       // опыт E: «подключено»
                if (EXP_STATUS2 && !mNavOn) mSt.invoke(mBus, 2);   // опыт A: при старте 2, затем 3 (как MapProcessor.setMapStatus)
                mSt.invoke(mBus, 3);             // навигация идёт
                mRoad.invoke(mBus, 0);
                if (EXP_ROAD || EXP_LATIN) {     // опыт B (кириллица) / D (латиница): тестовые названия до 2 символов (ограничение штатного MapBus)
                    if (mCurRoad != null)  mCurRoad.invoke(mBus, EXP_LATIN ? "AB" : "ТЕ");
                    if (mNextRoad != null) mNextRoad.invoke(mBus, EXP_LATIN ? "CD" : "СТ");
                }
                if (EXP_TRACE) CanBridge.traceMark("TX st1=" + EXP_ST1 + " st2=" + EXP_STATUS2 + " road=" + (EXP_ROAD || EXP_LATIN)
                        + (EXP_LATIN ? "(lat)" : "") + " eta=" + EXP_ETA + " tbt=" + tbt + " dist=" + distMeters + " dest=" + destMeters);
                mLastFullMs = now;
                mLastTbtSent = -1; mLastDistSent = -1; mLastDestSent = -1;
                mLastUnitSent = -1; mLastDestUnitSent = -1;
            }
            int writes = 0;
            if (distMeters >= 0) {
                int unit = distMeters <= 1000 ? 1 : 2;
                int val = quant(scaledDist(distMeters));
                if (unit != mLastUnitSent || val != mLastDistSent) {
                    mUnit.invoke(mBus, unit); mDist.invoke(mBus, val);   // всегда парой
                    mLastUnitSent = unit; mLastDistSent = val; writes++;
                }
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
            if (EXP_ETA && destMeters >= 0 && mMinutes != null && mHours != null) {   // опыт C: оценка по 40 км/ч (~667 м/мин)
                int min = Math.round(destMeters / 667f);
                if (min != mLastEtaMin) {
                    mMinutes.invoke(mBus, min % 60); mHours.invoke(mBus, min / 60);
                    mLastEtaMin = min; writes++;
                }
            }
            mNavOn = true;
            if (writes > 0 || full) {
                sent++;
                status = "манёвр: tbt=" + tbt + " " + distMeters + "м -> unit="
                        + (distMeters <= 1000 ? 1 : 2) + " val=" + scaledDist(distMeters)
                        + " (отправок " + sent + ")";
            }
        } catch (Throwable t) {
            Log.w(TAG, "show", t);
            status = "ошибка show: " + t;
        }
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
     * Как у штатной «Карты» (MapProcessor, декомпиляция MeterController): ВСЕГДА сырые метры,
     * единицы 1 (метры) при <=1000 м и 2 (км) выше. Деление на 10 для км давало «27» вместо «2,8».
     * Значение сглаживаем только на дальних дистанциях (>1 км) до 10 м, чтобы не мигало на шуме.
     */
    private static int scaledDist(int meters) {
        return meters <= 1000 ? meters : Math.round(meters / 10f) * 10;
    }

    /** Погасить вывод (ведение завершено). */
    public synchronized void clear() {
        if (mBus == null || !mNavOn) return;
        try { mSt.invoke(mBus, 4); mNavOn = false; mLastFullMs = 0; mIconShown = 0; mLastEtaMin = -1; status = "погашено"; }
        catch (Throwable t) { Log.w(TAG, "clear", t); }
    }
}
