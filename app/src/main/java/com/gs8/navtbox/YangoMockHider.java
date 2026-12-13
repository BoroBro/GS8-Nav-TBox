package com.gs8.navtbox;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Xposed/LSPosed-модуль (только бокс с root, включается в Vector/LSPosed, область: Yango).
 * В процессе Yango Location.isMock()/isFromMockProvider() возвращают false: иначе Yango через несколько секунд
 * отбрасывает наши mock-локации и показывает 0 или «скорость от вышки». Координаты и скорость не меняются.
 * Раз в 5 с (при вызове isMock) шлёт NavTBox широковещание com.gs8.navtbox.HOOK_ALIVE: так в настройках
 * видно, что хук реально работает. В процесс NavTBox модуль не заходит (область: только Yango).
 */
public class YangoMockHider implements IXposedHookLoadPackage {
    private static volatile long sLastPing = 0;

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
    }

    private static void ping() {
        try {
            long now = System.currentTimeMillis();
            if (now - sLastPing < 5000) return;
            sLastPing = now;
            Class<?> at = Class.forName("android.app.ActivityThread");
            android.app.Application app = (android.app.Application) at.getMethod("currentApplication").invoke(null);
            if (app == null) return;
            android.content.Intent i = new android.content.Intent("com.gs8.navtbox.HOOK_ALIVE");
            i.setPackage("com.gs8.navtbox");
            app.sendBroadcast(i);
        } catch (Throwable ignore) {}
    }
}
