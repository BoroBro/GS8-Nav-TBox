package com.gs8.navtbox;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Xposed/LSPosed-модуль (работает только при включении в Vector/LSPosed, на боксе с root):
 *  - в процессе Yango Location.isMock()/isFromMockProvider() возвращают false: иначе Yango через несколько
 *    секунд отбрасывает наши mock-локации и показывает 0 или «скорость от вышки»;
 *  - в процессе самого NavTBox отвечает «хук активен» для индикатора в настройках.
 * Ничего не пишет в лог, значения координат и скорости не меняет.
 */
public class YangoMockHider implements IXposedHookLoadPackage {
    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if ("com.gs8.navtbox".equals(lpparam.packageName)) {
            try {
                XposedHelpers.findAndHookMethod("com.gs8.navtbox.YangoMockHider", lpparam.classLoader, "isActive",
                    new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam p) { p.setResult(Boolean.TRUE); }
                    });
            } catch (Throwable ignore) {}
            return;
        }
        if (!"com.yango.maps.android".equals(lpparam.packageName)) return;
        for (final String m : new String[]{"isMock", "isFromMockProvider"}) {
            try {
                XposedHelpers.findAndHookMethod("android.location.Location", lpparam.classLoader, m,
                    new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam p) { p.setResult(Boolean.FALSE); }
                    });
            } catch (Throwable ignore) {}
        }
    }

    /** Заглушка: внутри NavTBox при включённом модуле хук подменяет результат на true. */
    public static boolean isActive() { return false; }
}
