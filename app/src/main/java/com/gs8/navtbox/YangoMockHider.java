package com.gs8.navtbox;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Xposed/LSPosed-модуль (только бокс с root, включается в Vector/LSPosed, область: Yango).
 *  1) В процессе Yango Location.isMock()/isFromMockProvider() возвращают false: иначе Yango через несколько секунд
 *     отбрасывает наши mock-локации. Координаты и скорость не меняются.
 *  2) Опционально (переключатель в NavTBox «Скрывать от Yango настоящий GNSS бокса»): Yango не получает подписки
 *     на GnssMeasurements / GnssStatus / NMEA / GnssNavigationMessage (слабый настоящий GNSS бокса давал «шальную» скорость).
 *     Настройка приходит от NavTBox широковещанием com.gs8.navtbox.HOOK_CFG и хранится в файле files/navtbox_hook_cfg
 *     внутри данных Yango. Действует с очередного запуска Yango.
 * Раз в 5 с (при вызове isMock) шлёт NavTBox широковещание com.gs8.navtbox.HOOK_ALIVE: так в настройках видно,
 * что хук работает. В процесс NavTBox модуль не заходит (область: только Yango).
 */
public class YangoMockHider implements IXposedHookLoadPackage {
    private static final String CFG_FILE = "navtbox_hook_cfg";
    private static volatile long sLastPing = 0;
    private static volatile boolean sRxReg = false;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!"com.yango.maps.android".equals(lpparam.packageName)) return;
        for (final String m : new String[]{"isMock", "isFromMockProvider"}) {
            try {
                XposedHelpers.findAndHookMethod("android.location.Location", lpparam.classLoader, m,
                    new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            p.setResult(Boolean.FALSE);
                            ping();
                        }
                    });
            } catch (Throwable ignore) {}
        }
        for (String name : new String[]{"registerGnssMeasurementsCallback", "registerGnssStatusCallback",
                "registerGnssNavigationMessageCallback", "addNmeaListener"}) {
            hookGnss(name);
        }
    }

    /** Блокирует подписку на настоящий GNSS, если включено в NavTBox (по умолчанию выключено). */
    private static void hookGnss(final String name) {
        try {
            Class<?> c = Class.forName("android.location.LocationManager");
            for (final java.lang.reflect.Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(name)) continue;
                Class<?>[] pt = m.getParameterTypes();
                Object[] a = new Object[pt.length + 1];
                System.arraycopy(pt, 0, a, 0, pt.length);
                a[pt.length] = new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        try {
                            if (!gnssHidden()) return;
                            p.setResult(m.getReturnType() == boolean.class ? (Object) Boolean.FALSE : null);
                        } catch (Throwable ignore) {}
                    }
                };
                XposedHelpers.findAndHookMethod(c, name, a);
            }
        } catch (Throwable ignore) {}
    }

    private static android.app.Application app() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            return (android.app.Application) at.getMethod("currentApplication").invoke(null);
        } catch (Throwable t) { return null; }
    }

    private static boolean gnssHidden() {
        try {
            android.app.Application app = app();
            if (app == null) return false;
            java.io.File f = new java.io.File(app.getFilesDir(), CFG_FILE);
            if (!f.exists()) return false;
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f));
            try { return "1".equals(r.readLine()); } finally { r.close(); }
        } catch (Throwable t) { return false; }
    }

    private static void saveCfg(android.content.Context c, boolean hide) {
        try {
            java.io.FileWriter w = new java.io.FileWriter(new java.io.File(c.getFilesDir(), CFG_FILE));
            try { w.write(hide ? "1\n" : "0\n"); } finally { w.close(); }
        } catch (Throwable ignore) {}
    }

    private static void ping() {
        try {
            long now = System.currentTimeMillis();
            if (now - sLastPing < 5000) return;
            sLastPing = now;
            final android.app.Application app = app();
            if (app == null) return;
            if (!sRxReg) {
                sRxReg = true;
                android.content.BroadcastReceiver rx = new android.content.BroadcastReceiver() {
                    @Override public void onReceive(android.content.Context c, android.content.Intent i) {
                        saveCfg(c, i.getBooleanExtra("gnss", false));
                    }
                };
                android.content.IntentFilter f = new android.content.IntentFilter("com.gs8.navtbox.HOOK_CFG");
                if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(rx, f, android.content.Context.RECEIVER_EXPORTED);
                else app.registerReceiver(rx, f);
            }
            android.content.Intent i = new android.content.Intent("com.gs8.navtbox.HOOK_ALIVE");
            i.setPackage("com.gs8.navtbox");
            app.sendBroadcast(i);
        } catch (Throwable ignore) {}
    }
}
