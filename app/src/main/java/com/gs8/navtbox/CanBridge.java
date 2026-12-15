package com.gs8.navtbox;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.SystemClock;

import java.io.File;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

import dalvik.system.DexClassLoader;

/**
 * Мост к штатному CAN-сервису (сторона ГУ). Грузит android.zhonghong.mcuservice.CanProxy
 * из ZHCanService.apk тем же приёмом DexClassLoader+reflection, что и HudOut — MapBus.
 *
 * Разобрано по декомпилированным исходникам (fw_apks/GAC_decompiled_sources.zip):
 *  - CanProxy(): публичный конструктор без аргументов (используется так же в ZhMcuServer.init()).
 *  - registCanInfoChangedListener(RegistManager.ICanInfoChangedListener) — подписка на СЫРЫЕ
 *    CAN-кадры (каждый вызов notify(byte[]) — один кадр: bytes[0..1] = head-id (LSB,MSB),
 *    payload начинается с индекса PARSER_START_INDEX=3). Разбор полей — свой (порт DataUtils),
 *    т.к. готовый ElementData-кэш из ZHCanService нам не виден.
 *  - setCanData(int moduleID, int index, int length, int what) — запись; "cmd" на стороне
 *    диспетчера (IfcSender и т.п.) равен moduleID*100+index (проверено на константах:
 *    Ifc moduleID=5, index=10 -> cmd=510=CMD_IFC_SpeedLimit). Семантика "length" в прослеженном
 *    пути (BaseSender/IfcSender) не используется явно — передаём длину поля в битах по IfcInfo,
 *    не проверено живьём.
 *  - Скорость авто: head-id 608 (VehicleSpeedConsta.PARSER_HEAD_VehicleSpeed), бит 37 len1 —
 *    флаг валидности, бит 40 len13 — значение; speed(км/ч) = raw*0.05625.
 *  - Лимит скорости на приборке/HUD (IfcInfo.TSR_SpdLimit): module=5 (Ifc), index=10 (cmd 510).
 *    Точная таблица raw->км/ч НЕ известна — нужен диагностический перебор на реальном ГУ.
 *
 * Как и HudOut: обычное /data-приложение без рута достаёт MCU-HAL (permissive SELinux),
 * рут не требуется для самого вызова (только для диагностики/логов, если понадобится).
 */
public class CanBridge {

    public static final String TAG = "GS8CanBridge";
    private static final String CAN_PKG = "com.zhonghong.can";
    private static final String CLS_CANPROXY = "android.zhonghong.mcuservice.CanProxy";
    private static final String CLS_LISTENER = "android.zhonghong.mcuservice.RegistManager$ICanInfoChangedListener";

    // IfcConst (module=5, cmd 500..599)
    public static final int MODULE_IFC = 5;
    public static final int INDEX_IFC_SPEED_LIMIT = 10;       // cmd 510 = CMD_IFC_SpeedLimit
    public static final int INDEX_IFC_SPEED_LIMIT_TYPE = 11;  // cmd 511 = CMD_IFC_SpeedLimtValueType
    public static final int INDEX_IFC_SPEED_LIMIT_UNIT = 12;  // cmd 512 = CMD_IFC_SpeedLimitUnit
    public static final int INDEX_IFC_ZONE_CODE        = 13;  // cmd 513 = CMD_IFC_ZoneCode
    public static final int INDEX_TSR_SWITCH_REQ       = 31;  // cmd 531 = CMD_TSR_SwitchReq (мастер-тумблер TSR)

    // VehicleSpeedConsta
    private static final int HEAD_VEHICLE_SPEED = 608;
    // ICM_3_B: ICM_VehInsSpd = бит 0, длина 8 (км/ч), мгновенная скорость приборки (IcmInfo.parserCanInfo3B)
    private static final int HEAD_ICM_3_B = 850;

    /** Скорость приборки из кадра 850 (-1 = нет данных). Только чтение, нужна для калибровки пути. */
    public static volatile int  icmKmh = -1;
    public static volatile long icmMs = 0;
    private static volatile float rawSpeedKmh = -1f;   // последняя скорость 608 без поправок
    private static volatile long  rawSpeedMs = 0;
    private static java.io.Writer pairLog;
    private static long pairLogFlushMs = 0;
    private static java.io.File pairFile;
    private static java.io.File traceFile;
    private static java.io.Writer traceLog;
    private static final java.util.HashMap<Integer, String> traceLast = new java.util.HashMap<>();
    private static final java.util.HashMap<Integer, Long> traceMs = new java.util.HashMap<>();

    /**
     * Показание приборки по истинной скорости (608). Таблица из MCU приборки DIC803A (ветка A,
     * подтверждена парами 608/850 на машине: 94 % точных совпадений, остальные в пределах 1 км/ч):
     * 0->0, 20->24, 40->45, 60->66, 80->86,5, 100->107, 120->127, 140->148,5, 160->168,5, 180->190,
     * 200->210, 220->231,5, 240->251,5; между точками линейно, выше крайних значение крайнее.
     * Приборка отбрасывает дробную часть (целые км/ч).
     */
    private static final float[] CL_X = {0, 20, 40, 60, 80, 100, 120, 140, 160, 180, 200, 220, 240};
    private static final float[] CL_Y = {0, 24, 45, 66, 86.5f, 107, 127, 148.5f, 168.5f, 190, 210, 231.5f, 251.5f};

    public static float clusterKmh(float trueKmh) {
        if (trueKmh <= 0f) return 0f;
        for (int i = 0; i < CL_X.length - 1; i++) {
            if (trueKmh <= CL_X[i + 1])
                return CL_Y[i] + (trueKmh - CL_X[i]) * (CL_Y[i + 1] - CL_Y[i]) / (CL_X[i + 1] - CL_X[i]);
        }
        return CL_Y[CL_Y.length - 1];
    }

    public static volatile boolean available = false;     // CanProxy поднялся
    public static volatile String  status = "не инициализирован";
    public static volatile boolean listening = false;

    public static volatile int   rxFrames = 0;             // всего CAN-кадров принято (notify)
    public static volatile int   rxSpeedFrames = 0;        // из них — валидных кадров VehicleSpeed
    public static volatile float speedKmh = -1f;           // -1 = нет данных
    public static volatile long  speedMs = 0;              // SystemClock.elapsedRealtime() последнего валидного

    public static volatile int    txCount = 0;
    public static volatile String lastTxStatus = "";

    private Object mProxy;
    private Method mRegist, mUnregist;
    private Class<?> mListenerIface;
    private ClassLoader mClassLoader;
    private Object mListenerObj;

    /** Есть ли на этом устройстве штатный ZHCanService (то есть это ГУ и CAN-доступ в принципе возможен). */
    public static boolean hasCanService(Context ctx) {
        try { ctx.getPackageManager().getPackageInfo(CAN_PKG, 0); return true; }
        catch (Exception e) { return false; }
    }

    private static String resolveApkPath(Context ctx) {
        try {
            ApplicationInfo ai = ctx.getPackageManager().getApplicationInfo(CAN_PKG, 0);
            if (ai.sourceDir != null && new File(ai.sourceDir).exists()) return ai.sourceDir;
        } catch (Exception ignore) {}
        String[] guesses = {
                "/system/priv-app/ZHCanService/ZHCanService.apk",
                "/system/app/ZHCanService/ZHCanService.apk",
        };
        for (String g : guesses) if (new File(g).exists()) return g;
        return guesses[0];
    }

    /** Ленивая инициализация CanProxy. true — готов читать/писать. */
    public synchronized boolean init(Context ctx) {
        if (mProxy != null) return true;
        try {
            String apk = resolveApkPath(ctx);
            DexClassLoader dcl = new DexClassLoader(apk,
                    ctx.getApplicationContext().getCodeCacheDir().getAbsolutePath(), null,
                    CanBridge.class.getClassLoader());
            Class<?> cp = dcl.loadClass(CLS_CANPROXY);
            mProxy = cp.getConstructor().newInstance();
            mListenerIface = dcl.loadClass(CLS_LISTENER);
            mRegist = cp.getMethod("registCanInfoChangedListener", mListenerIface);
            mUnregist = cp.getMethod("unregistCanInfoChangeListener", mListenerIface);
            mClassLoader = dcl;
            available = true;
            status = "CanProxy готов (apk: " + apk + ")";
            Dbg.log(TAG, status);
            return true;
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            available = false;
            status = "ошибка init: " + c;
            Dbg.log(TAG, status);
            return false;
        }
    }

    /** Подписаться на сырые CAN-кадры (для чтения скорости и прочей диагностики). */
    public synchronized boolean startListening(Context ctx) {
        if (!init(ctx)) return false;
        if (listening) return true;
        try {
            java.io.File dir = ctx.getApplicationContext().getExternalFilesDir(null);
            if (dir != null) { pairFile = new java.io.File(dir, "speedpairs.csv"); traceFile = new java.io.File(dir, "icmtrace.txt"); }
        } catch (Throwable ignore) {}
        try {
            Object proxy = Proxy.newProxyInstance(mClassLoader, new Class<?>[]{mListenerIface},
                    new InvocationHandler() {
                        @Override public Object invoke(Object p, Method m, Object[] args) {
                            if (args != null && args.length == 1 && args[0] instanceof byte[]
                                    && "notify".equals(m.getName())) {
                                onFrame((byte[]) args[0]);
                            }
                            return null;
                        }
                    });
            mListenerObj = proxy;
            mRegist.invoke(mProxy, proxy);
            listening = true;
            status = "слушаю CAN";
            Dbg.log(TAG, status);
            return true;
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            status = "ошибка regist: " + c;
            Dbg.log(TAG, status);
            return false;
        }
    }

    public synchronized void stopListening() {
        if (!listening || mProxy == null) return;
        try { mUnregist.invoke(mProxy, mListenerObj); } catch (Throwable ignore) {}
        listening = false;
        status = "подписка остановлена";
        Dbg.log(TAG, status);
    }

    private void onFrame(byte[] bytes) {
        rxFrames++;
        try {
            if (bytes == null || bytes.length < 2) return;
            int head = headId(bytes[0], bytes[1]);
            if (HudOut.EXP_TRACE && (head == 662 || head == 843 || head == 851 || head == 798 || head == HEAD_ICM_3_B)) traceFrame(head, bytes);
            if (head == HEAD_VEHICLE_SPEED) {
                int vd = getIntByBit(bytes, 37, 1);
                if (vd == 1) {
                    int raw = getIntByBit(bytes, 40, 13);
                    speedKmh = raw * 0.05625f;
                    speedMs = SystemClock.elapsedRealtime();
                    rawSpeedKmh = speedKmh;
                    rawSpeedMs = speedMs;
                    rxSpeedFrames++;
                }
            }
            else if (head == HEAD_ICM_3_B) {
                int v = getIntByBit(bytes, 0, 8);
                long now = SystemClock.elapsedRealtime();
                icmKmh = v;
                icmMs = now;
                logPair(now, v);
            }
        } catch (Throwable t) {
            status = "ошибка парсинга кадра: " + t;
        }
    }

    /**
     * Пассивный лог пар «скорость CAN 608 -> показание приборки 850» для подбора поправки.
     * Файл: Android/data/пакет/files/speedpairs.csv (adb pull). Пишем только при движении,
     * при размере больше 4 МБ файл начинается заново. В шину ничего не пишется.
     */
    private static synchronized void logPair(long now, int icm) {
        try {
            if (rawSpeedKmh < 0 || now - rawSpeedMs > 500) return;   // нет свежей 608
            if (icm == 0 && rawSpeedKmh < 0.5f) return;                // стоим
            if (pairLog == null) {
                if (pairFile == null) return;
                boolean fresh = !pairFile.exists() || pairFile.length() > 4L * 1024 * 1024;
                pairLog = new java.io.BufferedWriter(new java.io.OutputStreamWriter(
                        new java.io.FileOutputStream(pairFile, !fresh), "UTF-8"));
                if (fresh) pairLog.write("wall_ms,can608_kmh,icm850_kmh\n");
            }
            pairLog.write(System.currentTimeMillis() + "," + String.format(java.util.Locale.US, "%.2f", rawSpeedKmh)
                    + "," + icm + "\n");
            if (now - pairLogFlushMs > 5000) { pairLog.flush(); pairLogFlushMs = now; }
        } catch (Throwable t) {
            pairLog = null;
        }
    }

    /**
     * Журнал реакции приборки (опыт F, только чтение): кадры ICM 662/843/851/798/850 и отметки наших передач.
     * Файл Android/data/пакет/files/icmtrace.txt (adb pull). Кадр пишется при изменении (850 не чаще 1 раза в 2 с),
     * размер ограничен 6 МБ, после чего файл начинается заново. В шину ничего не пишется.
     */
    private static synchronized void traceWrite(String line) {
        try {
            if (traceLog == null) {
                if (traceFile == null) return;
                boolean fresh = !traceFile.exists() || traceFile.length() > 6L * 1024 * 1024;
                traceLog = new java.io.BufferedWriter(new java.io.OutputStreamWriter(
                        new java.io.FileOutputStream(traceFile, !fresh), "UTF-8"));
            }
            traceLog.write(System.currentTimeMillis() + " " + line + "\n");
            traceLog.flush();
        } catch (Throwable t) { traceLog = null; }
    }

    public static void traceMark(String s) {
        long now = SystemClock.elapsedRealtime();
        Long last = traceMs.get(-1);
        if (last != null && now - last < 5000) return;   // отметки раз в 5 с
        traceMs.put(-1, now);
        traceWrite("MARK " + s);
    }

    private static void traceFrame(int head, byte[] bytes) {
        long now = SystemClock.elapsedRealtime();
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format("%02x", b & 255));
        String hex = sb.toString();
        Long last = traceMs.get(head);
        if (head == HEAD_ICM_3_B) { if (last != null && now - last < 2000) return; }
        else if (hex.equals(traceLast.get(head)) || (last != null && now - last < 300)) return;
        traceLast.put(head, hex); traceMs.put(head, now);
        traceWrite("head " + head + " " + hex);
    }

    // Запись в CAN (setCanData) из NavTBox удалена намеренно: единственный опыт (TSR) выключал TSR камеры
    // и мог менять соседние настройки ADAS. Здесь только чтение скорости.

    // ------------------------------------------------------------------ DataUtils (порт один в один)

    private static int headId(byte lowByte, byte highByte) {
        return ((lowByte & 255) << 8) | (highByte & 255);
    }

    private static short toUnsigned(byte b) {
        return (short) (b & 255);
    }

    private static short getShortByBits(byte b, int start, int len) {
        if (start + len > 8 || len < 0) return (short) -1;
        return (short) ((toUnsigned(b) >> start) & ((1 << len) - 1));
    }

    /** DataUtils.getLSB_BCAN_MatrixIntByBit — порт без изменений (лог убран). */
    private static int getLSB_BCAN_MatrixIntByBit(byte[] bytes, int startByteOffset, int startByteIndex,
                                                   int startBit, int len) {
        int startByteIndex2 = startByteIndex + startByteOffset;
        int startBit2 = startBit + (startByteOffset * 8);
        int lastLen = ((startByteIndex2 + 1) * 8) - startBit2 - len;
        if (lastLen > 0) {
            int startBit3 = startBit2 - (startByteIndex2 * 8);
            return getShortByBits(bytes[startByteIndex2], startBit3, len);
        }
        int firstBitStart = startBit2 - (startByteIndex2 * 8);
        int firstByteLen = 8 - firstBitStart;
        int firstByte = getShortByBits(bytes[startByteIndex2], firstBitStart, firstByteLen);
        int value = 0 | firstByte;
        int midByteCount = Math.abs(lastLen / 8);
        int lastByteBitCount = Math.abs(lastLen % 8);
        if (midByteCount > 0) {
            for (int i = 0; i < midByteCount; i++) {
                int midByteIndex = (startByteIndex2 - i) - 1;
                int midByte = toUnsigned(bytes[midByteIndex]);
                int off = (((midByteCount - 1) - i) * 8) + firstByteLen;
                value |= midByte << off;
            }
        }
        if (lastByteBitCount > 0) {
            int lastByteIndex = (startByteIndex2 - midByteCount) - 1;
            int lastOffset = (midByteCount * 8) + firstByteLen;
            int lastByte = getShortByBits(bytes[lastByteIndex], 0, lastByteBitCount);
            return value | (lastByte << lastOffset);
        }
        return value;
    }

    /** VehicleSpeedInfo.getIntByBit(bytes, startBit, len) — тот же порт, startByteOffset=PARSER_START_INDEX=3. */
    private static int getIntByBit(byte[] bytes, int startBit, int len) {
        int startByteIndex = startBit / 8;
        return getLSB_BCAN_MatrixIntByBit(bytes, 3, startByteIndex, startBit, len);
    }
}
